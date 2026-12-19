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
import com.android.sdklib.AndroidApiLevel
import com.android.sdklib.AndroidVersion
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceProperties
import com.android.testutils.TestUtils.getBinPath
import com.android.testutils.waitForCondition
import com.android.tools.adblib.testutils.InitAdbLibApplicationServiceRule
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.asdriver.tests.AndroidSystem
import com.android.tools.asdriver.tests.Workspace
import com.android.tools.idea.concurrency.createCoroutineScope
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.PIXEL_10_PRO_XL_AVD_CONFIG
import com.android.tools.idea.streaming.core.DisplayType
import com.android.tools.idea.streaming.startAdbAndWait
import com.android.tools.idea.streaming.startEmulator
import com.android.tools.idea.testing.flags.overrideForTest
import com.android.tools.testlib.Adb
import com.android.tools.testlib.Emulator
import com.android.utils.executeWithRetries
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.EDT
import icons.StudioIcons
import java.awt.Component
import java.awt.Dimension
import java.io.IOException
import java.nio.file.Files
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JScrollPane
import kotlin.test.fail
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.android.sdk.AndroidSdkUtils
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

private val DEFAULT_SYSTEM_IMAGE = Emulator.SystemImage.API_37_2
private const val EVENT_LOGGER_INSTALLATION_MAX_RETRIES = 3

/**
 * Starts an emulator, creates a [DeviceView] that starts screen sharing on the emulator, and installs the event logger app. Intended to be
 * used as a class rule since starting an emulator is expensive. The test class using this rule has to be annotated with `@RunsInEdt`.
 */
class ScreenSharingAgentRule(
  private val systemImage: Emulator.SystemImage = DEFAULT_SYSTEM_IMAGE,
  private val avdConfigOverrides: Map<String, String> = PIXEL_10_PRO_XL_AVD_CONFIG,
  private val deviceModel: String = "Pixel 10 Pro XL",
) : TestRule {
  val androidVersion: AndroidVersion by lazy { systemImage.androidVersion() }

  private val system: AndroidSystem = AndroidSystem.basic()
  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()
  private val ruleChain = RuleChain(projectRule, disposableRule, InitAdbLibApplicationServiceRule(), system, EdtRule())

  lateinit var adb: Adb
    private set

  lateinit var emulator: Emulator
    private set

  internal lateinit var deviceView: DeviceView
    private set

  lateinit var fakeUi: FakeUi
    private set

  val project: Project
    get() = projectRule.project

  private var distinctFramesRendered = 0
  private var lastRenderedFrameNumber = 0u
  private var flagDisposable: Disposable? = null
  private var uinputFlagDisposable: Disposable? = null
  private var sessionDisposable: Disposable? = null
  private var refCount = 0

  private val isAgentRunning: Boolean
    get() = sessionDisposable != null

  private val emptyDeviceConfiguration by lazy {
    DeviceConfiguration(
      DeviceProperties.buildForTest {
        icon = StudioIcons.DeviceExplorer.PHYSICAL_DEVICE_PHONE
        androidVersion = this@ScreenSharingAgentRule.androidVersion
        manufacturer = "Google"
        model = deviceModel
        isRemote = false
      }
    )
  }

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
    check(sessionDisposable == null) { "An agent session is already running; call stopAgent() first" }
    val disposable = Disposer.newDisposable("ScreenSharingAgentSession")
    Disposer.register(disposableRule.disposable, disposable)
    sessionDisposable = disposable
    try {
      overrideFlags(disposable)
      distinctFramesRendered = 0
      lastRenderedFrameNumber = 0u

      val deviceClient = createDeviceClient(disposable)
      deviceView = DeviceView(disposable, deviceClient, projectRule.project, PRIMARY_DISPLAY_ID, DisplayType.INTERNAL, Dimension(), 0)

      fakeUi = FakeUi(deviceView.wrapInScrollPane(200, 300))
      fakeUi.render()

      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { deviceView.isConnected }

      // The frame listener is called every time the view is painted, even when the video frame hasn't changed.
      deviceView.addFrameListener { frameNumber, _, _, _ ->
        if (frameNumber != lastRenderedFrameNumber) {
          lastRenderedFrameNumber = frameNumber
          distinctFramesRendered++
        }
      }
    } catch (t: Throwable) {
      runCatching { stopAgent() }.onFailure(t::addSuppressed)
      throw t
    }
  }

  /** Disposes the current agent session (if running) and waits until the agent process exits on the device. */
  fun stopAgent() {
    val disposable = sessionDisposable ?: return
    sessionDisposable = null
    disposeSession(disposable)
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
    val exitCode =
      try {
        overrideFlags(disposable)
        val deviceClient = createDeviceClient(disposable)
        deviceClient.addAgentTerminationListener(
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
            deviceClient.establishAgentConnection(Dimension(), 0, false, projectRule.project)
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
        runCatching { disposeSession(disposable) }.onFailure(t::addSuppressed)
        throw t
      }
    disposeSession(disposable)
    return exitCode
  }

  private fun disposeSession(disposable: Disposable) {
    Disposer.dispose(disposable)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    waitForAgentExit()
  }

  private fun createDeviceClient(disposable: Disposable): DeviceClient {
    return DeviceClient(
        DeviceId("PhysicalDevice", false, "serial=${emulator.serialNumber}"),
        emulator.serialNumber,
        emptyDeviceConfiguration,
        "x86_64",
      )
      .also { Disposer.register(disposable, it) }
  }

  /** Returns the `(pid, args)` of the running screen-sharing agent process, or null if none is running. */
  fun getAgentProcess(): Pair<Int, String>? {
    var result: Pair<Int, String>? = null
    adb.runCommand(
      "shell",
      "line=$(COLUMNS=4096 ps -A -o PID,ARGS | grep -m 1 '[c]om.android.tools.screensharing.Main'); " +
        $$"if [ -n \"$line\" ]; then echo \"AGENT:$line\"; else echo 'AGENT:NONE'; fi",
      emulator = emulator,
    ) {
      val value = waitForLog("AGENT:(.*)", SHORT_DEVICE_OPERATION_TIMEOUT).group(1).trim()
      if (value != "NONE") {
        val parts = value.split(Regex("\\s+"), limit = 2)
        result = parts[0].toInt() to parts[1]
      }
    }
    return result
  }

  /** Waits until no `com.android.tools.screensharing.Main` process is running on the emulator. */
  fun waitForAgentExit() {
    adb.runCommand(
      "shell",
      "until ! COLUMNS=4096 ps -A -o ARGS | grep -q '[c]om.android.tools.screensharing.Main'; do sleep 0.1; done && echo EXITED",
      emulator = emulator,
    ) {
      waitForLog("EXITED", LONG_DEVICE_OPERATION_TIMEOUT)
    }
  }

  private fun setUp() {
    ActionManager.getInstance() // Instantiate ActionManager to trigger loading of keyboard shortcuts.

    val disposable = Disposer.newDisposable("ScreenSharingAgentRule").also { flagDisposable = it }
    StudioFlags.DEVICE_MIRRORING_AGENT_LOG_LEVEL.overrideForTest("debug", disposable)
    StudioFlags.DEVICE_MIRRORING_TRACE_CLIPBOARD_SYNCHRONIZATION.overrideForTest(true, disposable)

    adb = system.startAdbAndWait(LONG_DEVICE_OPERATION_TIMEOUT)
    emulator = system.startEmulator(adb, systemImage, adbTimeout = LONG_DEVICE_OPERATION_TIMEOUT, avdConfigOverrides = avdConfigOverrides)

    // Wait for post-boot broadcasts and resource overlays (e.g. device cutout overlay) to finish applying
    // so EventLoggingActivity isn't relaunched mid-test.
    adb.runCommand("shell", "am wait-for-broadcast-idle", emulator = emulator) { waitForLog("All broadcast queues are idle!", 2.minutes) }

    // Disable window/transition animations and error/ANR dialogs, and dismiss any system dialog
    // (e.g. a System UI ANR dialog from cold boot) that could steal window focus from the test app.
    adb.runCommand(
      "shell",
      "settings put global window_animation_scale 0 && settings put global transition_animation_scale 0 && settings put global animator_duration_scale 0 && settings put global hide_error_dialogs 1 && am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS",
      emulator = emulator,
    ) {
      waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
    }

    // Disable input resampling on the emulator, because it may change our inputs and make them impossible to verify.
    adb.runCommand("shell", "su root setprop ro.input.resampling 0", emulator = emulator) { waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT) }

    // Don't bother starting the test if input resampling is still on.
    adb.runCommand("shell", "su root getprop ro.input.resampling", emulator = emulator) { waitForLog("0", SHORT_DEVICE_OPERATION_TIMEOUT) }

    startAgent()

    // Install the event logger app
    val eventLoggerApk = getBinPath("tools/adt/idea/streaming/integration/event-logger/event-logger.apk")
    if (Files.notExists(eventLoggerApk)) {
      fail("$eventLoggerApk does not exist.")
    }
    executeWithRetries<InterruptedException>(EVENT_LOGGER_INSTALLATION_MAX_RETRIES) {
      adb.runCommand("install", eventLoggerApk.toString(), emulator = emulator) { waitForLog("Success", LONG_DEVICE_OPERATION_TIMEOUT) }
    }
    System.clearProperty(AndroidSdkUtils.ADB_PATH_PROPERTY)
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
    if (::emulator.isInitialized) {
      runCatching { emulator.close() }.onFailure(failures::add)
    }
    // Don't tear this down if setup failed because it will create distracting stacks in the test failure.
    if (::deviceView.isInitialized && !deviceView.isDisposed) {
      runCatching { waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { !deviceView.isConnected } }.onFailure(failures::add)
    }
    if (::adb.isInitialized) {
      runCatching { adb.close() }.onFailure(failures::add)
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
     * Shared rule instance so multiple test classes in [ScreenSharingAgentTestSuite] reuse one emulator while remaining runnable
     * standalone.
     */
    val shared: ScreenSharingAgentRule by lazy {
      val image = System.getProperty(SYSTEM_IMAGE_PROPERTY)?.let(Emulator.SystemImage::valueOf) ?: DEFAULT_SYSTEM_IMAGE
      ScreenSharingAgentRule(image)
    }

    private const val SYSTEM_IMAGE_PROPERTY = "screen.sharing.agent.test.system.image"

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
