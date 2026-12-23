/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.tools.idea.streaming.device

import com.android.SdkConstants.PRIMARY_DISPLAY_ID
import com.android.adblib.AdbFailResponseException
import com.android.adblib.AdbSession
import com.android.adblib.DeviceSelector
import com.android.adblib.DeviceState
import com.android.adblib.ShellCommandOutput
import com.android.adblib.deviceProperties
import com.android.adblib.packageManagerServices
import com.android.adblib.shellAsText
import com.android.adblib.tools.install
import com.android.adblib.withErrorTimeout
import com.android.sdklib.AndroidApiLevel
import com.android.sdklib.AndroidVersion
import com.android.sdklib.AndroidVersionUtil
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceProperties
import com.android.testutils.TestUtils.getBinPath
import com.android.testutils.waitForCondition
import com.android.tools.adblib.testutils.InitAdbLibApplicationServiceRule
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.asdriver.tests.AndroidSystem
import com.android.tools.asdriver.tests.Workspace
import com.android.tools.idea.adblib.AdbLibApplicationService
import com.android.tools.idea.concurrency.createCoroutineScope
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.ADB_SERVER_PORT
import com.android.tools.idea.streaming.PIXEL_10_PRO_XL_AVD_CONFIG
import com.android.tools.idea.streaming.core.DisplayType
import com.android.tools.idea.streaming.isAdbPortListening
import com.android.tools.idea.streaming.startAdbAndWait
import com.android.tools.idea.streaming.startEmulator
import com.android.tools.idea.testing.flags.overrideForTest
import com.android.tools.testlib.Adb
import com.android.tools.testlib.Emulator
import com.android.utils.executeWithRetries
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.replaceService
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.EDT
import icons.StudioIcons
import java.awt.Component
import java.awt.Dimension
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.SourceDataLine
import javax.swing.JScrollPane
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toJavaDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.android.sdk.AndroidSdkUtils
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

private val DEFAULT_SYSTEM_IMAGE = Emulator.SystemImage.API_37_2
private const val APK_INSTALLATION_MAX_RETRIES = 3
private val PHYSICAL_APK_INSTALLATION_TIMEOUT = 3.minutes
private const val EVENT_LOGGER_PACKAGE = "com.android.tools.eventlogger"
private val MUTATED_GLOBAL_SETTINGS =
  listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale", "hide_error_dialogs")
private val AGENT_PROCESS_REGEX = Regex("""^\s*(\d+)\s+((?:\S*/)?app_process(?:32|64)?\s.*com\.android\.tools\.screensharing\.Main.*)$""")

private fun String.shellQuote(): String = "'${replace("'", "'\\''")}'"

internal fun runAdbShellCommand(
  deviceSerial: String,
  command: String,
  timeout: Duration = SHORT_DEVICE_OPERATION_TIMEOUT,
): ShellCommandOutput {
  val session = AdbLibApplicationService.instance.session
  val device = DeviceSelector.fromSerialNumber(deviceSerial)
  val javaTimeout = timeout.toJavaDuration()
  return runBlocking {
    session.withErrorTimeout(javaTimeout) { session.deviceServices.shellAsText(device, command, commandTimeout = javaTimeout) }
  }
}

internal fun runCheckedAdbShellCommand(
  deviceSerial: String,
  command: String,
  timeout: Duration = SHORT_DEVICE_OPERATION_TIMEOUT,
): String {
  val output = runAdbShellCommand(deviceSerial, command, timeout)
  check(output.exitCode == 0) {
    val detail = output.stderr.ifBlank { output.stdout }.trim()
    "Command '$command' failed on $deviceSerial (exit ${output.exitCode}): $detail"
  }
  return output.stdout
}

private fun createNoOpSourceDataLine(): SourceDataLine {
  var open = false
  var format: AudioFormat? = null
  return Proxy.newProxyInstance(SourceDataLine::class.java.classLoader, arrayOf(SourceDataLine::class.java)) { proxy, method, args ->
    when (method.name) {
      "open" -> {
        format = args?.firstOrNull() as? AudioFormat
        open = true
        null
      }
      "write" -> args[2] as Int
      "close" -> {
        open = false
        null
      }
      "isOpen" -> open
      "getFormat" -> format
      "start",
      "stop",
      "flush",
      "drain" -> null
      "toString" -> "NoOpSourceDataLine"
      "hashCode" -> System.identityHashCode(proxy)
      "equals" -> proxy === args[0]
      else -> throw UnsupportedOperationException("Unexpected SourceDataLine call: ${method.name}")
    }
  } as SourceDataLine
}

/**
 * Starts an emulator (or connects to an already-authorized physical device via the host ADB server when [physicalDeviceSerial] is set, or
 * reserves/connects a remote physical device via `android device remote` when [remoteDeviceSpec] is set), creates a [DeviceView] that
 * starts screen sharing on it, and installs the event logger app. Intended to be used as a class rule since starting an emulator or
 * reserving a remote device is expensive. The test class using this rule has to be annotated with `@RunsInEdt`.
 */
class ScreenSharingAgentRule(
  private val systemImage: Emulator.SystemImage = DEFAULT_SYSTEM_IMAGE,
  private val avdConfigOverrides: Map<String, String> = PIXEL_10_PRO_XL_AVD_CONFIG,
  private val deviceModel: String = "Pixel 10 Pro XL",
  private val physicalDeviceSerial: String? = null,
  private val remoteDeviceSpec: RemoteDeviceSpec? = null,
) : TestRule {
  init {
    require(physicalDeviceSerial == null || remoteDeviceSpec == null) {
      "Specify either physicalDeviceSerial or remoteDeviceSpec, not both."
    }
  }

  val isRemoteDevice: Boolean = remoteDeviceSpec != null
  val isPhysicalDevice: Boolean = physicalDeviceSerial != null || isRemoteDevice

  lateinit var androidVersion: AndroidVersion
    private set

  var hasRoot: Boolean = false
    private set

  // Omit AndroidSystem for physical devices because AndroidSystem.close() runs `adb kill-server`, which would stop the host ADB daemon.
  private val system: AndroidSystem? = if (isPhysicalDevice) null else AndroidSystem.basic()
  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()
  private val ruleChain =
    if (system != null) {
      RuleChain(projectRule, disposableRule, InitAdbLibApplicationServiceRule(), system, EdtRule())
    } else {
      RuleChain(projectRule, disposableRule, InitAdbLibApplicationServiceRule(), EdtRule())
    }

  lateinit var deviceSerial: String
    private set

  internal lateinit var deviceView: DeviceView
    private set

  lateinit var fakeUi: FakeUi
    private set

  val project: Project
    get() = projectRule.project

  private val adbSession: AdbSession
    get() = AdbLibApplicationService.instance.session

  private val deviceSelector: DeviceSelector
    get() = DeviceSelector.fromSerialNumber(deviceSerial)

  private var adb: Adb? = null
  private var emulator: Emulator? = null
  private var remoteDeviceConnection: RemoteDeviceConnection? = null
  private val installedPackages = linkedSetOf<String>()
  private val savedGlobalSettings = mutableMapOf<String, String>()
  private lateinit var deviceAbi: String
  private lateinit var emptyDeviceConfiguration: DeviceConfiguration
  private var distinctFramesRendered = 0
  private var lastRenderedFrameNumber = 0u
  private var flagDisposable: Disposable? = null
  private var audioServiceDisposable: Disposable? = null
  private var uinputFlagDisposable: Disposable? = null
  private var sessionDisposable: Disposable? = null
  private var sessionDeviceClient: DeviceClient? = null
  private var refCount = 0

  private val isAgentRunning: Boolean
    get() = sessionDisposable != null

  override fun apply(base: Statement, description: Description): Statement {
    return object : Statement() {
      override fun evaluate() {
        if (refCount > 0) {
          check(EDT.isCurrentThreadEdt()) {
            "ScreenSharingAgentRule requires the test class ${description.className} to be annotated with @RunsInEdt"
          }
          refCount++
          try {
            base.evaluate()
          } finally {
            refCount--
          }
          return
        }
        val statement =
          object : Statement() {
            override fun evaluate() {
              // EdtRule does nothing unless the test class is annotated with @RunsInEdt.
              check(EDT.isCurrentThreadEdt()) {
                "ScreenSharingAgentRule requires the test class ${description.className} to be annotated with @RunsInEdt"
              }
              var primaryFailure: Throwable? = null
              try {
                setUp()
                refCount = 1
                base.evaluate()
              } catch (t: Throwable) {
                primaryFailure = t
                throw t
              } finally {
                refCount = 0
                val tearDownFailure = runCatching { tearDown() }.exceptionOrNull()
                if (tearDownFailure != null) {
                  if (primaryFailure == null) {
                    throw tearDownFailure
                  }
                  primaryFailure.addSuppressed(tearDownFailure)
                }
              }
            }
          }
        if (physicalDeviceSerial != null) {
          check(isAdbPortListening()) {
            "No ADB server is listening on port $ADB_SERVER_PORT. Start the host ADB server and ensure device '$physicalDeviceSerial' is " +
              "connected and authorized."
          }
        }
        ruleChain.apply(statement, description).evaluate()
      }
    }
  }

  /** Waits until the [deviceView] renders its first video frame. Returns immediately if a video frame has already been rendered. */
  fun waitForFirstFrame() {
    waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
      fakeUi.render()
      deviceView.frameNumber != 0u
    }
  }

  /**
   * Waits until [numFrames] more distinct video frames are rendered by the [deviceView]. Keep in mind that the device sends new video
   * frames only when the contents of its display change, and a few more times shortly after that.
   */
  fun waitFrames(numFrames: Int) {
    val framesToWaitFor = distinctFramesRendered + numFrames
    waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
      fakeUi.render()
      distinctFramesRendered >= framesToWaitFor
    }
  }

  /**
   * Starts a new [DeviceClient] and [DeviceView] session, applying any [StudioFlags] overrides in [overrideFlags] for the lifetime of the
   * session, and waits until the agent connects.
   */
  fun startAgent(overrideFlags: (Disposable) -> Unit = {}) {
    startAgentOrReturnExitCode(overrideFlags)?.let { exitCode ->
      error("Screen sharing agent terminated with code $exitCode before connecting")
    }
  }

  /**
   * Stops the current agent session (if running) and tries to start a new one with [overrideFlags]. Returns `null` if the agent connected,
   * or the agent's exit code if it terminated before connecting (leaving no active session).
   */
  fun tryRestartAgent(overrideFlags: (Disposable) -> Unit = {}): Int? {
    stopAgent()
    return startAgentOrReturnExitCode(overrideFlags)
  }

  private fun startAgentOrReturnExitCode(overrideFlags: (Disposable) -> Unit): Int? {
    check(sessionDisposable == null) { "An agent session is already running; call stopAgent() first" }
    val disposable = Disposer.newDisposable("ScreenSharingAgentSession")
    Disposer.register(disposableRule.disposable, disposable)
    sessionDisposable = disposable
    try {
      overrideFlags(disposable)
      distinctFramesRendered = 0
      lastRenderedFrameNumber = 0u

      val exitCodeRef = AtomicReference<Int>()
      val disconnected = AtomicBoolean(false)
      val deviceClient = createDeviceClient(disposable)
      sessionDeviceClient = deviceClient
      deviceClient.addAgentTerminationListener(
        object : DeviceClient.AgentTerminationListener {
          override fun agentTerminated(exitCode: Int) {
            exitCodeRef.compareAndSet(null, exitCode)
          }

          override fun deviceDisconnected() {
            disconnected.set(true)
          }
        }
      )
      deviceView = DeviceView(disposable, deviceClient, projectRule.project, PRIMARY_DISPLAY_ID, DisplayType.INTERNAL, Dimension(), 0)

      fakeUi = FakeUi(deviceView.wrapInScrollPane(200, 300))
      fakeUi.render()

      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { deviceView.isConnected || exitCodeRef.get() != null || disconnected.get() }
      if (!deviceView.isConnected) {
        val exitCode = checkNotNull(exitCodeRef.get()) { "Device disconnected before screen sharing agent connected" }
        stopAgent()
        return exitCode
      }

      // The frame listener is called every time the view is painted, even when the video frame hasn't changed.
      deviceView.addFrameListener { frameNumber, _, _, _ ->
        if (frameNumber != lastRenderedFrameNumber) {
          lastRenderedFrameNumber = frameNumber
          distinctFramesRendered++
        }
      }
      return null
    } catch (t: Throwable) {
      runCatching { stopAgent() }.onFailure(t::addSuppressed)
      throw t
    }
  }

  /** Disposes the current agent session (if running) and waits until the agent process exits on the device. */
  fun stopAgent() {
    val disposable = sessionDisposable ?: return
    val deviceClient = sessionDeviceClient
    sessionDisposable = null
    sessionDeviceClient = null
    disposeSession(disposable, deviceClient)
  }

  /** Stops the current agent session (if running) and starts a new one with the given [overrideFlags]. */
  fun restartAgent(overrideFlags: (Disposable) -> Unit = {}) {
    stopAgent()
    startAgent(overrideFlags)
  }

  /**
   * Ensures `DEVICE_MIRRORING_USE_UINPUT` is overridden to [enabled] across subsequent agent sessions (until changed again or [tearDown]
   * runs), restarting the agent if it is not running or its current mode differs.
   *
   * Kept on its own disposable rather than [sessionDisposable] so per-session restarts in [stopAgent]/[restartAgent] do not revert the flag
   * to its default, and because [overrideForTest] calls `clearOverride()` on disposal rather than restoring a prior override.
   *
   * @return `true` if the agent was restarted
   */
  fun setUInputEnabled(enabled: Boolean): Boolean {
    val flagChanged = StudioFlags.DEVICE_MIRRORING_USE_UINPUT.get() != enabled
    if (uinputFlagDisposable == null || flagChanged) {
      uinputFlagDisposable?.let {
        uinputFlagDisposable = null
        Disposer.dispose(it)
      }
      val disposable = Disposer.newDisposable("ScreenSharingAgentUInputFlag").also { uinputFlagDisposable = it }
      StudioFlags.DEVICE_MIRRORING_USE_UINPUT.overrideForTest(enabled, disposable)
    }
    if (!isAgentRunning || flagChanged) {
      restartAgent()
      return true
    }
    return false
  }

  /**
   * Starts a [DeviceClient] without an active video stream using [overrideFlags] and waits for the agent process to terminate, returning
   * its exit code.
   */
  fun startAgentAndAwaitExit(overrideFlags: (Disposable) -> Unit = {}): Int {
    check(sessionDisposable == null) { "An agent session is already running; call stopAgent() first" }
    val disposable = Disposer.newDisposable("ScreenSharingAgentExit")
    Disposer.register(disposableRule.disposable, disposable)
    val exitCodeRef = AtomicReference<Int>()
    val disconnected = AtomicBoolean(false)
    val connectionFailure = AtomicReference<Throwable>()
    var deviceClient: DeviceClient? = null
    val exitCode =
      try {
        overrideFlags(disposable)
        val client = createDeviceClient(disposable)
        deviceClient = client
        client.addAgentTerminationListener(
          object : DeviceClient.AgentTerminationListener {
            override fun agentTerminated(exitCode: Int) {
              exitCodeRef.set(exitCode)
            }

            override fun deviceDisconnected() {
              disconnected.set(true)
            }
          }
        )
        disposable.createCoroutineScope().launch {
          try {
            client.establishAgentConnection(Dimension(), 0, false, projectRule.project)
          } catch (e: CancellationException) {
            throw e
          } catch (_: IOException) {
            // Expected when the agent exits before finishing the socket handshake.
          } catch (t: Throwable) {
            connectionFailure.compareAndSet(null, t)
          }
        }
        waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          if (exitCodeRef.get() != null) return@waitForCondition true
          connectionFailure.get()?.let { throw it }
          check(!disconnected.get()) { "Device disconnected while waiting for agent termination" }
          false
        }
        checkNotNull(exitCodeRef.get())
      } catch (t: Throwable) {
        runCatching { disposeSession(disposable, deviceClient) }.onFailure(t::addSuppressed)
        throw t
      }
    disposeSession(disposable, deviceClient)
    return exitCode
  }

  private fun disposeSession(disposable: Disposable, deviceClient: DeviceClient?) {
    Disposer.dispose(disposable)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    try {
      deviceClient?.let { client -> runBlocking { withTimeout(SHORT_DEVICE_OPERATION_TIMEOUT) { client.awaitTermination() } } }
    } catch (t: Throwable) {
      runCatching { waitForAgentExit() }.onFailure(t::addSuppressed)
      throw t
    }
    waitForAgentExit()
  }

  internal fun runShellCommand(command: String, timeout: Duration = SHORT_DEVICE_OPERATION_TIMEOUT): ShellCommandOutput =
    runAdbShellCommand(deviceSerial, command, timeout)

  internal fun runCheckedShellCommand(command: String, timeout: Duration = SHORT_DEVICE_OPERATION_TIMEOUT): String =
    runCheckedAdbShellCommand(deviceSerial, command, timeout)

  internal fun installApk(apk: Path, packageName: String) {
    if (Files.notExists(apk)) {
      fail("$apk does not exist.")
    }
    if (isPhysicalDevice) {
      // Record before installing so tearDown() still cleans up if a streamed install times out after committing on the device.
      installedPackages.add(packageName)
    }
    // Physical devices may run package verification during streamed installs; cancelling early leaves an orphaned PackageInstaller
    // session committing on the device after the test finishes or uninstalls the package.
    val timeout = if (isPhysicalDevice) PHYSICAL_APK_INSTALLATION_TIMEOUT else LONG_DEVICE_OPERATION_TIMEOUT
    val maxRetries = if (isPhysicalDevice) 0 else APK_INSTALLATION_MAX_RETRIES
    executeWithRetries<TimeoutException>(maxRetries) {
      runBlocking { adbSession.deviceServices.install(deviceSelector, listOf(apk), listOf("-r"), timeout.toJavaDuration()) }
    }
  }

  internal fun uninstallPackage(packageName: String) {
    val output = runShellCommand("pm path ${packageName.shellQuote()}", LONG_DEVICE_OPERATION_TIMEOUT)
    if (output.exitCode == 0 && output.stdout.isNotBlank()) {
      runBlocking {
        adbSession.withErrorTimeout(LONG_DEVICE_OPERATION_TIMEOUT.toJavaDuration()) {
          adbSession.packageManagerServices.uninstall(deviceSelector, packageName)
        }
      }
    }
    installedPackages.remove(packageName)
  }

  internal fun getSetting(namespace: String, key: String): String = runCheckedShellCommand("settings get $namespace $key").trim()

  internal fun putSetting(namespace: String, key: String, value: String, timeout: Duration = SHORT_DEVICE_OPERATION_TIMEOUT) {
    runCheckedShellCommand("settings put $namespace $key ${value.shellQuote()}", timeout)
  }

  internal fun restoreSetting(namespace: String, key: String, value: String, timeout: Duration = SHORT_DEVICE_OPERATION_TIMEOUT) {
    if (value == "null") {
      runCheckedShellCommand("settings delete $namespace $key", timeout)
    } else {
      putSetting(namespace, key, value, timeout)
    }
  }

  private fun createDeviceClient(disposable: Disposable): DeviceClient {
    return DeviceClient(
        DeviceId("PhysicalDevice", isRemoteDevice, "serial=$deviceSerial"),
        deviceSerial,
        emptyDeviceConfiguration,
        deviceAbi,
      )
      .also { Disposer.register(disposable, it) }
  }

  /** Returns the `(pid, args)` of the running screen-sharing agent process, or null if none is running. */
  fun getAgentProcess(): Pair<Int, String>? {
    return runCheckedShellCommand("COLUMNS=4096 ps -A -o PID,ARGS").lineSequence().firstNotNullOfOrNull { line ->
      AGENT_PROCESS_REGEX.matchEntire(line.trimEnd('\r'))?.let { it.groupValues[1].toInt() to it.groupValues[2].trimEnd() }
    }
  }

  /** Waits until no `com.android.tools.screensharing.Main` process is running on the device. */
  fun waitForAgentExit() {
    runCheckedShellCommand(
      "until ! COLUMNS=4096 ps -A -o ARGS | grep -q '[c]om.android.tools.screensharing.Main'; do sleep 0.1; done",
      LONG_DEVICE_OPERATION_TIMEOUT,
    )
  }

  private fun setUp() {
    ActionManager.getInstance() // Instantiate ActionManager to trigger loading of keyboard shortcuts.

    val disposable = Disposer.newDisposable("ScreenSharingAgentRule").also { flagDisposable = it }
    StudioFlags.DEVICE_MIRRORING_AGENT_LOG_LEVEL.overrideForTest("debug", disposable)
    StudioFlags.DEVICE_MIRRORING_TRACE_CLIPBOARD_SYNCHRONIZATION.overrideForTest(true, disposable)

    if (isRemoteDevice) {
      // Remote devices start audio streaming unconditionally on connect; replace AudioSystemService with a no-op sink so headless hosts do
      // not fail opening a hardware output line (audioStreaming() temporarily overrides it with its own recording sink).
      val audioDisposable = Disposer.newDisposable("ScreenSharingAgentAudioService").also { audioServiceDisposable = it }
      ApplicationManager.getApplication()
        .replaceService(
          AudioSystemService::class.java,
          object : AudioSystemService() {
            override fun getSourceDataLine(audioFormat: AudioFormat): SourceDataLine = createNoOpSourceDataLine()
          },
          audioDisposable,
        )
    }

    when {
      physicalDeviceSerial != null -> setUpPhysicalDevice(physicalDeviceSerial)
      remoteDeviceSpec != null -> setUpRemoteDevice(remoteDeviceSpec)
      else -> setUpEmulator()
    }

    // Disable window/transition animations and error/ANR dialogs, and dismiss any system dialog
    // (e.g. a System UI ANR dialog from cold boot) that could steal window focus from the test app.
    runCheckedShellCommand(
      "settings put global window_animation_scale 0 && settings put global transition_animation_scale 0 && " +
        "settings put global animator_duration_scale 0 && settings put global hide_error_dialogs 1 && " +
        "am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS"
    )

    if (!isPhysicalDevice) {
      // Disable input resampling on the emulator, because it may change our inputs and make them impossible to verify.
      // Skipped on physical devices because ro.* properties cannot be cleared until reboot and EventLoggingActivity requests unbuffered
      // dispatch (and user builds lack su).
      runCheckedShellCommand("su root setprop ro.input.resampling 0")

      // Don't bother starting the test if input resampling is still on.
      val resampling = runCheckedShellCommand("su root getprop ro.input.resampling").trim()
      check(resampling == "0") { "Failed to disable ro.input.resampling on $deviceSerial (got '$resampling')" }
    }

    startAgent()

    // Install the event logger app.
    installApk(getBinPath("tools/adt/idea/streaming/integration/event-logger/event-logger.apk"), EVENT_LOGGER_PACKAGE)
    System.clearProperty(AndroidSdkUtils.ADB_PATH_PROPERTY)
  }

  private fun setUpEmulator() {
    val androidSystem = checkNotNull(system)
    val startedAdb = androidSystem.startAdbAndWait(LONG_DEVICE_OPERATION_TIMEOUT).also { adb = it }
    val startedEmulator =
      androidSystem.startEmulator(
        startedAdb,
        systemImage,
        adbTimeout = LONG_DEVICE_OPERATION_TIMEOUT,
        avdConfigOverrides = avdConfigOverrides,
      )
    emulator = startedEmulator
    deviceSerial = startedEmulator.serialNumber
    deviceAbi = "x86_64"
    androidVersion = systemImage.androidVersion()
    emptyDeviceConfiguration = createDeviceConfiguration(androidVersion, "Google", deviceModel)
    hasRoot = true

    // Wait for post-boot broadcasts and resource overlays (e.g. device cutout overlay) to finish applying
    // so EventLoggingActivity isn't relaunched mid-test.
    val broadcastOutput = runCheckedShellCommand("am wait-for-broadcast-idle", 2.minutes)
    check("All broadcast queues are idle!" in broadcastOutput) {
      "Unexpected output from 'am wait-for-broadcast-idle' on $deviceSerial: ${broadcastOutput.trim()}"
    }
  }

  private fun setUpRemoteDevice(spec: RemoteDeviceSpec) {
    val connection = RemoteDeviceConnection(spec).also { remoteDeviceConnection = it }
    val serial = connection.connect()
    check(isAdbPortListening()) { "No ADB server is listening on port $ADB_SERVER_PORT after connecting remote device '$serial'." }
    setUpPhysicalDevice(serial, waitForOnline = true)
  }

  private fun setUpPhysicalDevice(serial: String, waitForOnline: Boolean = false) {
    deviceSerial = serial
    if (waitForOnline) {
      waitForDeviceOnline(serial)
    } else {
      val state =
        try {
          queryDeviceState()
        } catch (e: AdbFailResponseException) {
          throw IllegalStateException("Device '$serial' is not connected or not in 'device' state (check 'adb devices'): ${e.message}", e)
        }
      check(state == DeviceState.ONLINE) { "Device '$serial' is in state '${state.state}'; expected 'device' (connected and authorized)." }
    }
    check(getAgentProcess() == null) {
      "Screen sharing agent is already running on '$serial'; stop mirroring before running the test."
    }

    val props = runBlocking {
      adbSession.withErrorTimeout(SHORT_DEVICE_OPERATION_TIMEOUT.toJavaDuration()) {
        adbSession.deviceServices.deviceProperties(deviceSelector).all()
      }
    }
      .associate { it.name to it.value }
    deviceAbi = props["ro.product.cpu.abi"]?.takeIf { it.isNotEmpty() } ?: error("Failed to read ro.product.cpu.abi from '$serial'.")
    val versionProps =
      listOf("ro.build.version.sdk", "ro.build.version.sdk_full", "ro.build.version.preview_sdk", "ro.build.version.codename")
        .mapNotNull { key -> props[key]?.takeIf { it.isNotEmpty() }?.let { key to it } }
        .toMap()
    androidVersion =
      AndroidVersionUtil.androidVersionFromDeviceProperties(versionProps)
        ?: error("Failed to determine AndroidVersion from '$serial' properties: $versionProps")
    val manufacturer = props["ro.product.manufacturer"]?.ifEmpty { "Unknown" } ?: "Unknown"
    val model = props["ro.product.model"]?.ifEmpty { serial } ?: serial
    emptyDeviceConfiguration = createDeviceConfiguration(androidVersion, manufacturer, model, isRemote = isRemoteDevice)
    hasRoot = probeRootAccess()

    savedGlobalSettings.clear()
    for (key in MUTATED_GLOBAL_SETTINGS) {
      savedGlobalSettings[key] = getSetting("global", key)
    }
  }

  private fun queryDeviceState(): DeviceState = runBlocking {
    adbSession.withErrorTimeout(SHORT_DEVICE_OPERATION_TIMEOUT.toJavaDuration()) { adbSession.hostServices.getState(deviceSelector) }
  }

  private fun waitForDeviceOnline(serial: String) {
    var lastStatus = "unknown"
    try {
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        try {
          val state = queryDeviceState()
          lastStatus = "state '${state.state}'"
          state == DeviceState.ONLINE
        } catch (e: IOException) {
          lastStatus = e.message ?: e.javaClass.simpleName
          false
        } catch (e: TimeoutException) {
          lastStatus = e.message ?: e.javaClass.simpleName
          false
        }
      }
    } catch (e: TimeoutException) {
      throw IllegalStateException(
        "Remote device '$serial' did not reach 'device' state within $LONG_DEVICE_OPERATION_TIMEOUT (last: $lastStatus).",
        e,
      )
    }
  }

  private fun probeRootAccess(): Boolean {
    val output = runShellCommand("su 0 id")
    return output.exitCode == 0 && "uid=0" in output.stdout
  }

  private fun tearDown() {
    val failures = mutableListOf<Throwable>()
    runCatching {
        uinputFlagDisposable?.let {
          uinputFlagDisposable = null
          Disposer.dispose(it)
        }
      }
      .onFailure(failures::add)
    runCatching {
        flagDisposable?.let {
          Disposer.dispose(it)
          flagDisposable = null
        }
      }
      .onFailure(failures::add)
    if (isPhysicalDevice) {
      if (::deviceSerial.isInitialized) {
        runCatching { stopAgent() }.onFailure(failures::add)
        for (packageName in installedPackages.toList().asReversed()) {
          runCatching { uninstallPackage(packageName) }.onFailure(failures::add)
        }
        installedPackages.clear()
        for ((key, value) in savedGlobalSettings.entries.toList()) {
          runCatching { restoreSetting("global", key, value) }.onFailure(failures::add)
        }
        savedGlobalSettings.clear()
      }
      runCatching {
          audioServiceDisposable?.let {
            audioServiceDisposable = null
            Disposer.dispose(it)
          }
        }
        .onFailure(failures::add)
      remoteDeviceConnection?.let {
        remoteDeviceConnection = null
        runCatching { it.close() }.onFailure(failures::add)
      }
    } else {
      emulator?.let {
        emulator = null
        runCatching { it.close() }.onFailure(failures::add)
      }
      // Don't tear this down if setup failed because it will create distracting stacks in the test failure.
      if (::deviceView.isInitialized && !deviceView.isDisposed) {
        runCatching { waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { !deviceView.isConnected } }.onFailure(failures::add)
      }
      adb?.let {
        adb = null
        runCatching { it.close() }.onFailure(failures::add)
      }
    }
    if (failures.isNotEmpty()) {
      val first = failures.first()
      failures.drop(1).forEach(first::addSuppressed)
      throw first
    }
  }

  private fun Component.wrapInScrollPane(width: Int, height: Int): JScrollPane {
    return JBScrollPane(this).apply {
      border = null
      isFocusable = true
      size = Dimension(width, height)
    }
  }

  companion object {
    /**
     * Shared rule instance so multiple test classes in [ScreenSharingAgentTestSuite] reuse one emulator (or connected physical device when
     * `screen.sharing.agent.test.device.serial` / `SCREEN_SHARING_AGENT_TEST_DEVICE_SERIAL` is set, or remote device via `android device
     * remote` when `screen.sharing.agent.test.remote.device` / `SCREEN_SHARING_AGENT_TEST_REMOTE_DEVICE` or
     * `screen.sharing.agent.test.remote.reservation` / `SCREEN_SHARING_AGENT_TEST_REMOTE_RESERVATION` is set) while remaining runnable
     * standalone.
     */
    val shared: ScreenSharingAgentRule by lazy {
      val serial = readConfig(DEVICE_SERIAL_PROPERTY, DEVICE_SERIAL_ENV)
      val remoteDevice = readConfig(REMOTE_DEVICE_PROPERTY, REMOTE_DEVICE_ENV)
      val remoteReservation = readConfig(REMOTE_RESERVATION_PROPERTY, REMOTE_RESERVATION_ENV)
      val remoteProject = readConfig(REMOTE_PROJECT_PROPERTY, REMOTE_PROJECT_ENV)
      val androidCli = readConfig(ANDROID_CLI_PROPERTY, ANDROID_CLI_ENV)
      val selectedTargets = listOfNotNull(serial, remoteDevice, remoteReservation)
      check(selectedTargets.size <= 1) {
        "Specify at most one of $DEVICE_SERIAL_ENV, $REMOTE_DEVICE_ENV, or $REMOTE_RESERVATION_ENV."
      }
      val hasRemoteTarget = remoteDevice != null || remoteReservation != null
      check(hasRemoteTarget || (remoteProject == null && androidCli == null)) {
        "$REMOTE_PROJECT_ENV and $ANDROID_CLI_ENV require $REMOTE_DEVICE_ENV or $REMOTE_RESERVATION_ENV."
      }
      when {
        serial != null -> ScreenSharingAgentRule(physicalDeviceSerial = serial)
        hasRemoteTarget ->
          ScreenSharingAgentRule(
            remoteDeviceSpec =
              RemoteDeviceSpec(
                device = remoteDevice,
                reservationId = remoteReservation,
                project = remoteProject,
                androidCliPath = androidCli ?: "android",
              )
          )
        else -> {
          check(!java.lang.Boolean.getBoolean(DEVICE_REQUIRED_PROPERTY)) {
            "Specify a device via --test_env=$DEVICE_SERIAL_ENV=<serial>, --test_env=$REMOTE_DEVICE_ENV=<codename>/<api>, or " +
              "--test_env=$REMOTE_RESERVATION_ENV=<id> (or the matching -D$DEVICE_SERIAL_PROPERTY / -D$REMOTE_DEVICE_PROPERTY / " +
              "-D$REMOTE_RESERVATION_PROPERTY JVM flags)."
          }
          val image = System.getProperty(SYSTEM_IMAGE_PROPERTY)?.let(Emulator.SystemImage::valueOf) ?: DEFAULT_SYSTEM_IMAGE
          ScreenSharingAgentRule(image)
        }
      }
    }

    private const val DEVICE_REQUIRED_PROPERTY = "screen.sharing.agent.test.device.required"
    private const val DEVICE_SERIAL_ENV = "SCREEN_SHARING_AGENT_TEST_DEVICE_SERIAL"
    private const val DEVICE_SERIAL_PROPERTY = "screen.sharing.agent.test.device.serial"
    private const val REMOTE_DEVICE_ENV = "SCREEN_SHARING_AGENT_TEST_REMOTE_DEVICE"
    private const val REMOTE_DEVICE_PROPERTY = "screen.sharing.agent.test.remote.device"
    private const val REMOTE_RESERVATION_ENV = "SCREEN_SHARING_AGENT_TEST_REMOTE_RESERVATION"
    private const val REMOTE_RESERVATION_PROPERTY = "screen.sharing.agent.test.remote.reservation"
    private const val REMOTE_PROJECT_ENV = "SCREEN_SHARING_AGENT_TEST_REMOTE_PROJECT"
    private const val REMOTE_PROJECT_PROPERTY = "screen.sharing.agent.test.remote.project"
    private const val ANDROID_CLI_ENV = "SCREEN_SHARING_AGENT_TEST_ANDROID_CLI"
    private const val ANDROID_CLI_PROPERTY = "screen.sharing.agent.test.android.cli"
    private const val SYSTEM_IMAGE_PROPERTY = "screen.sharing.agent.test.system.image"

    private fun readConfig(property: String, env: String): String? =
      System.getProperty(property)?.trim()?.takeIf { it.isNotEmpty() } ?: System.getenv(env)?.trim()?.takeIf { it.isNotEmpty() }

    private fun createDeviceConfiguration(
      androidVersion: AndroidVersion,
      manufacturer: String,
      model: String,
      isRemote: Boolean = false,
    ): DeviceConfiguration =
      DeviceConfiguration(
        DeviceProperties.buildForTest {
          icon = StudioIcons.DeviceExplorer.PHYSICAL_DEVICE_PHONE
          this.androidVersion = androidVersion
          this.manufacturer = manufacturer
          this.model = model
          this.isRemote = isRemote
        }
      )

    private fun Emulator.SystemImage.androidVersion(): AndroidVersion {
      val sourceProperties = Workspace.getRoot(path).resolve("source.properties")
      val properties = Properties().apply { Files.newBufferedReader(sourceProperties).use(::load) }
      val apiString = properties.getProperty("AndroidVersion.ApiLevel") ?: error("Missing AndroidVersion.ApiLevel in $sourceProperties")
      val apiLevel = AndroidApiLevel.fromString(apiString) ?: error("Invalid AndroidVersion.ApiLevel '$apiString' in $sourceProperties")
      val codeName = properties.getProperty("AndroidVersion.CodeName")?.ifEmpty { null }
      return AndroidVersion(apiLevel, codeName, null, true)
    }
  }
}
