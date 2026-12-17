/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.idea.avd

import com.android.adblib.AdbDeviceServices
import com.android.adblib.AdbInputChannel
import com.android.adblib.AdbSession
import com.android.adblib.CoroutineScopeCache
import com.android.adblib.DeviceSelector
import com.android.adblib.ShellOptions
import com.android.adblib.ShellV2Collector
import com.android.adblib.ShellWindowSize
import com.android.adblib.connectedDevicesTracker
import com.android.adblib.serialNumber
import com.android.adblib.testing.FakeAdbSession
import com.android.adblib.testingutils.CoroutineTestUtils.runBlockingWithTimeout
import com.android.adblib.testingutils.CoroutineTestUtils.yieldUntil
import com.android.adblib.tools.EmulatorConsole
import com.android.adblib.utils.createChildScope
import com.android.repository.api.PackageOperation
import com.android.repository.impl.meta.RepositoryPackages
import com.android.repository.testframework.FakePackage.FakeLocalPackage
import com.android.repository.testframework.FakePackage.FakeRemotePackage
import com.android.repository.testframework.FakePackageOperation
import com.android.repository.testframework.FakeRepoManager
import com.android.sdklib.SystemImageTags
import com.android.sdklib.deviceprovisioner.AbstractAvdScanner
import com.android.sdklib.deviceprovisioner.AvdDeviceError
import com.android.sdklib.deviceprovisioner.DeviceAction
import com.android.sdklib.deviceprovisioner.DeviceActionDisabledException
import com.android.sdklib.deviceprovisioner.DeviceActionException
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceProperties
import com.android.sdklib.deviceprovisioner.DeviceProvisioner
import com.android.sdklib.deviceprovisioner.DeviceState
import com.android.sdklib.deviceprovisioner.DeviceState.Disconnected
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.sdklib.deviceprovisioner.EmptyIcon
import com.android.sdklib.deviceprovisioner.FakeAvdManager
import com.android.sdklib.deviceprovisioner.FakeAvdScanner
import com.android.sdklib.deviceprovisioner.LocalEmulatorContext
import com.android.sdklib.deviceprovisioner.LocalEmulatorDeviceHandle
import com.android.sdklib.deviceprovisioner.LocalEmulatorProperties
import com.android.sdklib.deviceprovisioner.LocalEmulatorProvisionerPlugin
import com.android.sdklib.deviceprovisioner.PairedGlassesInfo
import com.android.sdklib.deviceprovisioner.RunningAvd
import com.android.sdklib.deviceprovisioner.emptyDeviceIcons
import com.android.sdklib.deviceprovisioner.makeAvdInfo
import com.android.sdklib.deviceprovisioner.testContext
import com.android.sdklib.internal.avd.AvdInfo
import com.android.sdklib.internal.avd.AvdInfo.AvdStatus
import com.android.sdklib.internal.avd.ColdBoot
import com.android.sdklib.internal.avd.ConfigKey
import com.android.sdklib.internal.avd.QuickBoot
import com.android.sdklib.internal.avd.UserSettingsKey
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.testutils.file.createInMemoryFileSystemAndFolder
import com.android.tools.analytics.UsageTracker
import com.android.tools.analytics.UsageTrackerWriter
import com.android.tools.idea.avd.glassespairing.AdbProber
import com.android.tools.idea.avd.glassespairing.DeviceTrulyBonded
import com.android.tools.idea.avd.glassespairing.GlassesPairingLockService
import com.android.tools.idea.avd.glassespairing.GlassesPairingResult
import com.android.tools.idea.avd.glassespairing.GlassesPairingStateManager
import com.android.tools.idea.avd.glassespairing.GlassesPairingWizard
import com.android.tools.idea.avd.glassespairing.WizardController
import com.android.tools.idea.avdmanager.AccelerationErrorCode
import com.android.tools.idea.avdmanager.AvdManagerConnection
import com.android.tools.idea.avdmanager.RunningAvdTracker
import com.android.tools.idea.deviceprovisioner.DeviceProvisionerService
import com.android.tools.idea.deviceprovisioner.NotificationBannersExtension
import com.android.tools.idea.deviceprovisioner.runCatchingDeviceActionException
import com.android.tools.idea.sdk.AndroidSdks
import com.android.tools.idea.sdk.SdkDownloadState
import com.android.tools.idea.sdk.SdkDownloadTracker
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.protobuf.Message.Builder
import com.google.wireless.android.play.playlog.proto.ClientAnalytics
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.GlassesPairingEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.TemporaryDirectory
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import icons.StudioIcons
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration as JavaDuration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.Icon
import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KClass
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.memberProperties
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class StudioLocalEmulatorProvisionerPluginTest {
  @get:Rule val projectRule = ProjectRule()
  @get:Rule val temporaryDirectoryRule = TemporaryDirectory()

  private val session = FakeAdbSession()
  private var onShellCommand: suspend (DeviceSelector, String) -> Unit = { _, _ -> }
  private val adbSession = SuspendingAdbSession(session) { dev, cmd -> onShellCommand(dev, cmd) }
  private val tracker = UnpairUsageTracker()
  private lateinit var avdManager: FakeAvdManager
  private lateinit var plugin: StudioLocalEmulatorProvisionerPlugin
  private lateinit var provisioner: DeviceProvisioner

  private fun localEmulatorContext() =
    LocalEmulatorContext(
      adbSession.host.loggerFactory.createLogger(StudioLocalEmulatorProvisionerPluginTest::class.java),
      emptyDeviceIcons,
      Clock.System,
    )

  private fun createDeviceHandle(
    baseDeviceHandle: LocalEmulatorDeviceHandle,
    project: Project? = null,
    deviceHandleFlow: StateFlow<List<StudioLocalEmulatorDeviceHandle>> = MutableStateFlow(emptyList()),
    pairedGlassesIdsFlow: StateFlow<Set<DeviceId>> = MutableStateFlow(emptySet()),
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    edtDispatcher: CoroutineContext = Dispatchers.EDT,
  ) =
    StudioLocalEmulatorDeviceHandle(
      project = project,
      baseDeviceHandle = baseDeviceHandle,
      deviceHandleFlow = deviceHandleFlow,
      pairedGlassesIdsFlow = pairedGlassesIdsFlow,
      ioDispatcher = ioDispatcher,
      edtDispatcher = edtDispatcher,
    )

  @Before
  fun setUp() {
    UsageTracker.setWriterForTest(tracker)
    setupMockAndroidSdks()
    avdManager = FakeAvdManager(session, temporaryDirectoryRule.newPath())
    plugin =
      LocalEmulatorProvisionerFactory()
        .create(session.scope, adbSession, projectRule.project, avdScanner = FakeAvdScanner(avdManager, session.scope))
        as StudioLocalEmulatorProvisionerPlugin
    provisioner = DeviceProvisioner.create(session.scope, adbSession, listOf(plugin))

    val mockService: DeviceProvisionerService = mock()
    whenever(mockService.deviceProvisioner).thenReturn(provisioner)
    projectRule.project.replaceService(DeviceProvisionerService::class.java, mockService, projectRule.project)
  }

  // Setup to facilitate AvdManagerConnection.setConnectionFactory during testing.
  private fun setupMockAndroidSdks() {
    val mockAndroidSdks = mock<AndroidSdks>()
    val sdkLocation = temporaryDirectoryRule.newPath()
    val sdkHandler = AndroidSdkHandler(sdkLocation, null, FakeRepoManager(sdkLocation, RepositoryPackages()))
    whenever(mockAndroidSdks.tryToChooseSdkHandler()).thenReturn(sdkHandler)
    ApplicationManager.getApplication().replaceService(AndroidSdks::class.java, mockAndroidSdks, projectRule.project)
  }

  @After
  fun tearDown() {
    UsageTracker.cleanAfterTesting()
    avdManager.close()
    adbSession.close()
    runBlockingWithTimeout { session.closeAndJoin() }
    runInEdtAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }
    AvdManagerConnection.resetConnectionFactory()
    GlassesPairingWizard.resetForTesting()
  }

  @Test
  fun testIcons(): Unit = runBlockingWithTimeout {
    suspend fun validateIcon(avdInfo: AvdInfo, icon: Icon) {
      avdManager.createAvd(avdInfo)
      plugin.refreshDevices()
      yieldUntil { provisioner.devices.value.size == 1 }

      val handle = provisioner.devices.value[0]
      assertThat(handle.state.properties.icon).isEqualTo(icon)

      avdManager.deleteAvd(avdInfo)
      plugin.refreshDevices()
      yieldUntil { provisioner.devices.value.size == 0 }
    }
    validateIcon(avdManager.makeAvdInfo(1), StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_PHONE)
    validateIcon(avdManager.makeAvdInfo(2, tag = SystemImageTags.GOOGLE_TV_TAG), StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_TV)
    validateIcon(avdManager.makeAvdInfo(3, tag = SystemImageTags.WEAR_TAG), StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_WEAR)
    validateIcon(avdManager.makeAvdInfo(4, tag = SystemImageTags.AUTOMOTIVE_TAG), StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_CAR)
    validateIcon(avdManager.makeAvdInfo(5, tag = SystemImageTags.XR_HEADSET_TAG), StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_HEADSET)
  }

  @Test
  fun accelerationBannerRefreshesOnLocalSdkPackageChange(): Unit = runBlockingWithTimeout {
    val sdkFixture = SdkFixture()
    val pluginScope = session.scope.createChildScope()
    try {
      val scanner = FakeAvdScanner(avdManager, pluginScope)
      val basePlugin = LocalEmulatorProvisionerPlugin(pluginScope, adbSession, scanner, emptyDeviceIcons, MutableStateFlow(emptyMap()))
      val currentError = AtomicReference(AccelerationErrorCode.NO_EMULATOR_INSTALLED)
      val checkCount = AtomicInteger(0)
      val localPlugin =
        StudioLocalEmulatorProvisionerPlugin(
          pluginScope,
          basePlugin,
          projectRule.project,
          scanner,
          sdkHandlerProvider = { sdkFixture.sdkHandler },
          accelerationCheck = {
            checkCount.incrementAndGet()
            currentError.get()
          },
          sdkChanges = MutableStateFlow(0L),
        )
      val banners = localPlugin.extension(NotificationBannersExtension::class.java)!!.notificationBanners

      yieldUntil { checkCount.get() == 1 }
      assertThat(banners.value).isEmpty()

      avdManager.createAvd(avdManager.makeAvdInfo(1))
      localPlugin.refreshDevices()
      yieldUntil { banners.value.size == 1 }
      assertThat(checkCount.get()).isEqualTo(1)
      val bannerPanel = withContext(Dispatchers.EDT) { banners.value.single().createPanel() }
      assertThat(bannerPanel.text).contains(AccelerationErrorCode.NO_EMULATOR_INSTALLED.problem)

      currentError.set(AccelerationErrorCode.ALREADY_INSTALLED)
      sdkFixture.setLocalPackages(FakeLocalPackage("emulators;latest"))
      yieldUntil { banners.value.isEmpty() }
      assertThat(checkCount.get()).isEqualTo(2)

      // Removing the emulator brings the banner back.
      currentError.set(AccelerationErrorCode.NO_EMULATOR_INSTALLED)
      sdkFixture.setLocalPackages()
      yieldUntil { banners.value.size == 1 }
      assertThat(checkCount.get()).isEqualTo(3)
    } finally {
      pluginScope.cancel()
    }
  }

  /** Verify that DeviceActions are implemented as fields rather than via getters. */
  @Test
  fun actionPresentationIdentity() = runTest {
    val handleScope = this.createChildScope()
    val handle =
      createDeviceHandle(
        baseDeviceHandle =
          LocalEmulatorDeviceHandle(
            context = testContext(this),
            avdScanner = NullAvdScanner(handleScope),
            scope = handleScope,
            initialAvdInfo = makeAvdInfo(createInMemoryFileSystemAndFolder("avds"), 1),
          ),
        edtDispatcher = UnconfinedTestDispatcher(testScheduler),
      )

    for (property in StudioLocalEmulatorDeviceHandle::class.memberProperties) {
      val classType = property.returnType.classifier as? KClass<*> ?: continue
      if (classType.isSubclassOf(DeviceAction::class)) {
        val action = property.getter.call(handle) as? DeviceAction
        assertWithMessage(property.name).that(action).isSameAs(property.getter.call(handle))
        if (action != null) {
          assertWithMessage("${property.name}.presentation").that(action.presentation).isSameAs(action.presentation)
        }
      }
    }

    handle.scope.cancel()
  }

  @Test
  fun testPairGlassesDisabledWhenWizardOpen() = runTestOnEdt {
    val handleScope = this.createChildScope()
    val handle =
      createDeviceHandle(
        baseDeviceHandle =
          LocalEmulatorDeviceHandle(
            context = testContext(this),
            avdScanner = NullAvdScanner(handleScope),
            scope = handleScope,
            initialAvdInfo = makeAvdInfo(createInMemoryFileSystemAndFolder("avds"), 1, tag = SystemImageTags.AI_GLASSES_TAG),
          ),
        edtDispatcher = UnconfinedTestDispatcher(testScheduler),
      )

    // Wait for it to become enabled
    yieldUntil { handle.isPairGlassesEnabled.value }

    val completion = CompletableDeferred<Boolean>()
    val job = launch {
      GlassesPairingWizard.showCore(null, null, MutableStateFlow(emptyList<DeviceHandle>()), handle) { _, _, _, _, _, _ ->
        object : WizardController {
          override suspend fun show(): Boolean = completion.await()
        }
      }
    }

    val lockService = ApplicationManager.getApplication().getService(GlassesPairingLockService::class.java)
    yieldUntil { lockService.isWizardOpen.value }
    yieldUntil { !handle.isPairGlassesEnabled.value }

    completion.complete(false)
    job.join()

    yieldUntil { handle.isPairGlassesEnabled.value }

    handleScope.cancel()
  }

  /** [GlassesPairingWizard.showCore] is @UiThread and production calls it on the EDT, so run the test body there. */
  private fun runTestOnEdt(testBody: suspend TestScope.() -> Unit) = runInEdtAndWait { runTest(testBody = testBody) }

  @Test
  fun deviceWrapping(): Unit = runBlockingWithTimeout {
    avdManager.createAvd()

    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 1 }
    val handle = provisioner.devices.value[0]

    avdManager.createAvd()

    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 2 }
    val handles = provisioner.devices.value

    // We shouldn't re-wrap the original handle
    assertThat(handles).contains(handle)

    avdManager.deleteAvd(avdManager.avds[0])

    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 1 }

    assertThat(provisioner.devices.value).containsExactlyElementsIn(handles - handle)
  }

  @Test
  fun isActivatable() = runBlockingWithTimeout {
    avdManager.createAvd()
    plugin.refreshDevices()

    yieldUntil { provisioner.devices.value.size == 1 }

    val handle = provisioner.devices.value[0] as StudioLocalEmulatorDeviceHandle
    val activationAction = handle.activationAction

    activationAction.presentation.first { it.enabled }
    assertThat(activationAction.presentation.value.detail).isNull()

    avdManager.avds[0] = avdManager.makeAvdInfo(1, avdStatus = AvdStatus.ERROR_IMAGE_MISSING)
    plugin.refreshDevices()

    // The action should become disabled with the error message as detail.
    yieldUntil { !activationAction.presentation.value.enabled }
    assertThat(activationAction.presentation.value.detail).isEqualTo("System image missing in configuration")

    val errorException = assertFailsWith<DeviceActionException> { handle.activate() }
    assertThat(errorException.message).isEqualTo("Unable to launch Fake Device 1: System image missing in configuration")

    // Restore OK status and start the AVD; activation should be disabled with no detail.
    val okAvdInfo = avdManager.makeAvdInfo(1, avdStatus = AvdStatus.OK)
    avdManager.avds[0] = okAvdInfo
    plugin.refreshDevices()
    yieldUntil { activationAction.presentation.value.enabled }
    assertThat(activationAction.presentation.value.detail).isNull()

    avdManager.startAvd(okAvdInfo, QuickBoot)
    yieldUntil { !activationAction.presentation.value.enabled }
    assertThat(activationAction.presentation.value.detail).isNull()

    val runningException = assertFailsWith<DeviceActionException> { handle.activate() }
    assertThat(runningException.message).isEqualTo("Unable to launch Fake Device 1.")
  }

  @Test
  fun testWipeDataUnpairsCompanions() = runBlockingWithTimeout {
    val avdRoot = temporaryDirectoryRule.newPath()
    val phonePath = avdRoot.resolve("fake_avd_1.avd").toString()
    val glassesPath = avdRoot.resolve("fake_avd_2.avd").toString()

    val phoneInfo = makeAvdInfo(avdRoot, 1, userSettings = mapOf("paired.glasses.avd.id.1" to deviceId(glassesPath).toString()))
    val glassesInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to deviceId(phonePath).toString()),
      )

    avdManager.createAvd(phoneInfo)
    avdManager.createAvd(glassesInfo)

    val mockConnection = mock<AvdManagerConnection>().apply { whenever(wipeUserData(any())).thenReturn(true) }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConnection }
    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 2 }

    val phoneHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD } as StudioLocalEmulatorDeviceHandle
    val glassesHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES } as StudioLocalEmulatorDeviceHandle

    Files.createDirectories((phoneHandle.state.properties as LocalEmulatorProperties).avdPath)
    Files.createDirectories((glassesHandle.state.properties as LocalEmulatorProperties).avdPath)

    val phoneAvdPath = (phoneHandle.state.properties as LocalEmulatorProperties).avdPath
    val glassesAvdPath = (glassesHandle.state.properties as LocalEmulatorProperties).avdPath

    // Ensure memory property is resolved
    yieldUntil { getPairedGlassesInfos(phoneHandle).isNotEmpty() }

    phoneHandle.wipeData()

    // The mock avdManager ignores refreshDevices disk updates, so we check disk files directly
    yieldUntil {
      val settings = Files.readAllLines(phoneAvdPath.resolve("user-settings.ini"))
      !settings.any { it.startsWith(UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX) }
    }
    yieldUntil {
      val settings = Files.readAllLines(glassesAvdPath.resolve("user-settings.ini"))
      !settings.any { it.startsWith(UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX) }
    }
  }

  @Test
  fun testDeleteActionUnpairsCompanions() = runBlockingWithTimeout {
    val avdRoot = temporaryDirectoryRule.newPath()
    val phonePath = avdRoot.resolve("fake_avd_1.avd").toString()
    val glassesPath = avdRoot.resolve("fake_avd_2.avd").toString()

    val phoneInfo = makeAvdInfo(avdRoot, 1, userSettings = mapOf("paired.glasses.avd.id.1" to deviceId(glassesPath).toString()))
    val glassesInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to deviceId(phonePath).toString()),
      )

    avdManager.createAvd(phoneInfo)
    avdManager.createAvd(glassesInfo)

    val mockDeleteConnection = mock<AvdManagerConnection>().apply { whenever(deleteAvd(any())).thenReturn(true) }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockDeleteConnection }
    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 2 }

    val phoneHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD } as StudioLocalEmulatorDeviceHandle
    val glassesHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES } as StudioLocalEmulatorDeviceHandle

    Files.createDirectories((phoneHandle.state.properties as LocalEmulatorProperties).avdPath)
    Files.createDirectories((glassesHandle.state.properties as LocalEmulatorProperties).avdPath)

    val glassesAvdPath = (glassesHandle.state.properties as LocalEmulatorProperties).avdPath

    yieldUntil { getPairedGlassesInfos(phoneHandle).isNotEmpty() }

    phoneHandle.delete()

    // Check disk file to verify glasses was unpaired
    yieldUntil {
      val settings = Files.readAllLines(glassesAvdPath.resolve("user-settings.ini"))
      !settings.any { it.startsWith(UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX) }
    }
  }

  @Test
  fun testDeleteActionContinuesOnUnpairFailure() =
    runBlockingWithTimeout<Unit> {
      val avdRoot = temporaryDirectoryRule.newPath()
      val phonePath = avdRoot.resolve("fake_avd_1.avd").toString()
      val glassesPath = avdRoot.resolve("fake_avd_2.avd").toString()

      val phoneInfo = makeAvdInfo(avdRoot, 1, userSettings = mapOf("paired.glasses.avd.id.1" to deviceId(glassesPath).toString()))
      val glassesInfo =
        makeAvdInfo(
          avdRoot,
          2,
          tag = SystemImageTags.AI_GLASSES_TAG,
          userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to deviceId(phonePath).toString()),
        )

      avdManager.createAvd(phoneInfo)
      avdManager.createAvd(glassesInfo)

      val mockDeleteConnection = mock<AvdManagerConnection>()
      whenever(mockDeleteConnection.deleteAvd(any())).thenReturn(true)
      AvdManagerConnection.setConnectionFactory { _, _ -> mockDeleteConnection }
      plugin.refreshDevices()
      yieldUntil { provisioner.devices.value.size == 2 }

      val phoneHandle =
        provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD } as StudioLocalEmulatorDeviceHandle
      val glassesHandle =
        provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES } as StudioLocalEmulatorDeviceHandle

      Files.createDirectories((phoneHandle.state.properties as LocalEmulatorProperties).avdPath)
      Files.createDirectories((glassesHandle.state.properties as LocalEmulatorProperties).avdPath)

      val glassesAvdPath = (glassesHandle.state.properties as LocalEmulatorProperties).avdPath
      Files.write(glassesAvdPath.resolve("user-settings.ini"), listOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1=${phoneHandle.id}"))

      // Ensure memory property is resolved
      yieldUntil { getPairedGlassesInfos(phoneHandle).isNotEmpty() }

      // Make companion file non-writable to simulate IOException on update
      glassesAvdPath.resolve("user-settings.ini").toFile().setWritable(false)

      try {
        phoneHandle.delete()

        // The mock avdManager ignores refreshDevices disk updates, so we check disk files directly
        // Glasses should STILL HAVE the phone reference because the write failed
        val settings = Files.readAllLines(glassesAvdPath.resolve("user-settings.ini"))
        assertThat(settings.any { it.startsWith(UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX) }).isTrue()
      } finally {
        // Clean up: make it writable again so tearDown can delete the folder
        glassesAvdPath.resolve("user-settings.ini").toFile().setWritable(true)
      }
    }

  @Test
  fun testActionFailureIgnoresCompanions() = runBlockingWithTimeout {
    val avdRoot = temporaryDirectoryRule.newPath()
    val phonePath = avdRoot.resolve("fake_avd_1.avd").toString()
    val glassesPath = avdRoot.resolve("fake_avd_2.avd").toString()

    val phoneInfo = makeAvdInfo(avdRoot, 1, userSettings = mapOf("paired.glasses.avd.id.1" to deviceId(glassesPath).toString()))
    val glassesInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to deviceId(phonePath).toString()),
      )

    avdManager.createAvd(phoneInfo)
    avdManager.createAvd(glassesInfo)

    val mockConnection = mock<AvdManagerConnection>().apply { whenever(wipeUserData(any())).thenReturn(false) }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConnection }

    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 2 }

    val phoneHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD } as StudioLocalEmulatorDeviceHandle
    val glassesHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES } as StudioLocalEmulatorDeviceHandle

    Files.createDirectories((phoneHandle.state.properties as LocalEmulatorProperties).avdPath)
    Files.createDirectories((glassesHandle.state.properties as LocalEmulatorProperties).avdPath)

    val phoneAvdPath = (phoneHandle.state.properties as LocalEmulatorProperties).avdPath
    Files.write(phoneAvdPath.resolve("user-settings.ini"), listOf("paired.glasses.avd.id.1=${glassesHandle.id}"))

    yieldUntil { getPairedGlassesInfos(phoneHandle).isNotEmpty() }

    val previousDialog = TestDialogManager.setTestDialog(TestDialog.OK)
    try {
      phoneHandle.wipeData()
    } finally {
      TestDialogManager.setTestDialog(previousDialog)
    }

    // Assert still paired
    val phoneSettings = Files.readAllLines(phoneAvdPath.resolve("user-settings.ini"))
    assertThat(phoneSettings.any { it.startsWith(UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX) }).isTrue()
    assertThat(glassesHandle.state.properties.pairedPhoneId).isEqualTo(phoneHandle.id)
  }

  private fun deviceId(avdPath: String) = DeviceId(LocalEmulatorProvisionerPlugin.PLUGIN_ID, false, "path=$avdPath")

  @Test
  fun testPairedDevicesLaunchedAutomatically(): Unit = runBlockingWithTimeout {
    val avdRoot = temporaryDirectoryRule.newPath()
    val phonePath = avdRoot.resolve("fake_avd_1.avd").toString()
    val glassesPath = avdRoot.resolve("fake_avd_2.avd").toString()
    val phoneInfo = makeAvdInfo(avdRoot, 1, userSettings = mapOf("paired.glasses.avd.id.1" to deviceId(glassesPath).toString()))
    val glassesInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to deviceId(phonePath).toString()),
      )
    avdManager.createAvd(phoneInfo)
    avdManager.createAvd(glassesInfo)

    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 2 }

    val phoneHandle =
      provisioner.devices.value.find { it.state.properties.deviceType == DeviceType.HANDHELD } as StudioLocalEmulatorDeviceHandle
    val glassesHandle =
      provisioner.devices.value.find { it.state.properties.deviceType == DeviceType.AI_GLASSES } as StudioLocalEmulatorDeviceHandle

    glassesHandle.activationAction.presentation.first { it.enabled }
    phoneHandle.activationAction.presentation.first { it.enabled }

    // Verify that the glasses device is correctly paired to the phone device
    yieldUntil { (glassesHandle.state.properties as LocalEmulatorProperties).pairedPhoneId != null }
    assertThat((glassesHandle.state.properties as LocalEmulatorProperties).pairedPhoneId).isEqualTo(phoneHandle.id)

    // Actually invoke the activation action and verify that the paired connection triggers
    val mockConnection = mock<AvdManagerConnection>()
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConnection }

    // Note that activation will not actually complete because we don't implement the fake ADB connection, so just verify that
    // startAvdProcess was called.
    val activationJob = launch { glassesHandle.activate(projectRule.project, forceLaunchInToolWindow = true, bootMode = ColdBoot) }
    yieldUntil {
      runCatching {
        verify(mockConnection).checkAvdPreLaunch(projectRule.project, glassesInfo)
        verify(mockConnection).startAvdProcess(projectRule.project, glassesInfo, forceLaunchInToolWindow = true, bootMode = ColdBoot)
        verify(mockConnection).checkAvdPreLaunch(projectRule.project, phoneInfo)
        verify(mockConnection).startAvdProcess(projectRule.project, phoneInfo, forceLaunchInToolWindow = true)
      }
        .isSuccess && glassesHandle.state.isTransitioning && phoneHandle.state.isTransitioning
    }

    activationJob.cancel()
  }

  @Test
  fun testPairGlassesFetchesMacAddress() = runBlockingWithTimeout {
    val phoneAvdPath = temporaryDirectoryRule.newPath()
    Files.createDirectories(phoneAvdPath.resolve("fake_avd_1.avd"))
    avdManager.createAvd(makeAvdInfo(phoneAvdPath, 1))

    val glassesAvdPath = temporaryDirectoryRule.newPath()
    Files.createDirectories(glassesAvdPath.resolve("fake_avd_2.avd"))
    avdManager.createAvd(makeAvdInfo(glassesAvdPath, 2, tag = SystemImageTags.AI_GLASSES_TAG))

    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 2 }

    val phoneHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD } as StudioLocalEmulatorDeviceHandle
    val glassesHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES } as StudioLocalEmulatorDeviceHandle

    // Mock wizard to return the phone
    glassesHandle.wizardProvider = { _, _, _, _, _ -> GlassesPairingResult(glassesHandle, phoneHandle, "00:11:22:33:44:55") }
    val expectedMac = "00:11:22:33:44:55"

    glassesHandle.pairGlasses(null, projectRule.project)

    // Verify MAC was saved
    yieldUntil {
      val phoneAvdPath = (phoneHandle.state.properties as LocalEmulatorProperties).avdPath
      val settings = Files.readAllLines(phoneAvdPath.resolve("user-settings.ini"))
      settings.any { it.contains("paired.glasses.avd.mac.1=$expectedMac") }
    }
  }

  @Test
  fun testPhoneInitiatedPairGlassesSavesBidirectionalSettings() = runBlockingWithTimeout {
    val phoneAvdPath = temporaryDirectoryRule.newPath()
    Files.createDirectories(phoneAvdPath.resolve("fake_avd_1.avd"))
    avdManager.createAvd(makeAvdInfo(phoneAvdPath, 1, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG))

    val glassesAvdPath = temporaryDirectoryRule.newPath()
    Files.createDirectories(glassesAvdPath.resolve("fake_avd_2.avd"))
    avdManager.createAvd(makeAvdInfo(glassesAvdPath, 2, tag = SystemImageTags.AI_GLASSES_TAG))

    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 2 }

    val phoneHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD } as StudioLocalEmulatorDeviceHandle
    val glassesHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES } as StudioLocalEmulatorDeviceHandle

    val expectedMac = "00:11:22:33:44:55"
    phoneHandle.wizardProvider = { _, _, _, glassesParam, phoneParam ->
      assertThat(glassesParam).isNull()
      assertThat(phoneParam).isEqualTo(phoneHandle)
      GlassesPairingResult(glassesHandle, phoneHandle, expectedMac)
    }

    phoneHandle.pairGlasses(null, projectRule.project)

    yieldUntil {
      val phoneAvd = (phoneHandle.state.properties as LocalEmulatorProperties).avdPath
      val phoneSettings = Files.readAllLines(phoneAvd.resolve("user-settings.ini"))
      val glassesAvd = (glassesHandle.state.properties as LocalEmulatorProperties).avdPath
      val glassesSettings = Files.readAllLines(glassesAvd.resolve("user-settings.ini"))
      phoneSettings.any { it.contains("paired.glasses.avd.mac.1=$expectedMac") } &&
        glassesSettings.any { it.contains("paired.phone.avd.id.1=${phoneHandle.id}") }
    }
  }

  @Test
  fun testPhoneHandleIsPairGlassesEnabled() = runBlockingWithTimeout {
    val compatiblePhonePath = temporaryDirectoryRule.newPath()
    Files.createDirectories(compatiblePhonePath.resolve("fake_avd_1.avd"))
    avdManager.createAvd(makeAvdInfo(compatiblePhonePath, 1, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG))

    val standardPhonePath = temporaryDirectoryRule.newPath()
    Files.createDirectories(standardPhonePath.resolve("fake_avd_2.avd"))
    avdManager.createAvd(makeAvdInfo(standardPhonePath, 2))

    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 2 }

    val compatibleHandle =
      provisioner.devices.value.first { (it.state.properties as? LocalEmulatorProperties)?.isAiGlassesCompatible == true }
        as StudioLocalEmulatorDeviceHandle
    val standardHandle =
      provisioner.devices.value.first { (it.state.properties as? LocalEmulatorProperties)?.isAiGlassesCompatible == false }
        as StudioLocalEmulatorDeviceHandle

    assertThat(compatibleHandle.isPairGlassesEnabled.value).isTrue()
    assertThat(standardHandle.isPairGlassesEnabled.value).isFalse()

    val lockService = ApplicationManager.getApplication().getService(GlassesPairingLockService::class.java)
    lockService.setWizardOpen(true)
    try {
      yieldUntil { !compatibleHandle.isPairGlassesEnabled.value }
    } finally {
      lockService.setWizardOpen(false)
    }
    yieldUntil { compatibleHandle.isPairGlassesEnabled.value }
  }

  @Test
  fun testUnpairGlassesActionStopsAndWipesGlassesAndClearsSettings(): Unit = runBlockingWithTimeout {
    val avdRoot = temporaryDirectoryRule.newPath()
    val phonePath = avdRoot.resolve("fake_avd_1.avd").toString()
    val glassesPath = avdRoot.resolve("fake_avd_2.avd").toString()

    val phoneInfo =
      makeAvdInfo(avdRoot, 1, userSettings = mapOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to deviceId(glassesPath).toString()))
    val glassesInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to deviceId(phonePath).toString()),
      )

    avdManager.createAvd(phoneInfo)
    avdManager.createAvd(glassesInfo)

    // Mock the connections, deactivation, and wipe actions
    val mockConnection = mock<AvdManagerConnection>().apply { whenever(wipeUserData(any())).thenReturn(true) }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConnection }

    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 2 }

    val phoneHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD } as StudioLocalEmulatorDeviceHandle
    val glassesHandle =
      provisioner.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES } as StudioLocalEmulatorDeviceHandle

    // Setup the directory and write initial settings to disk
    val phoneAvdPath = (phoneHandle.state.properties as LocalEmulatorProperties).avdPath
    val glassesAvdPath = (glassesHandle.state.properties as LocalEmulatorProperties).avdPath
    Files.createDirectories(phoneAvdPath)
    Files.createDirectories(glassesAvdPath)

    Files.write(phoneAvdPath.resolve("user-settings.ini"), listOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1=${glassesHandle.id}"))
    Files.write(glassesAvdPath.resolve("user-settings.ini"), listOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1=${phoneHandle.id}"))

    // Verify the initial state is paired in memory
    yieldUntil { getPairedGlassesInfos(phoneHandle).isNotEmpty() }
    assertThat((glassesHandle.state.properties as LocalEmulatorProperties).pairedPhoneId).isEqualTo(phoneHandle.id)

    // Verify the unpair action is enabled on glasses, disabled on phone handles, and gated by isWizardOpen
    yieldUntil { glassesHandle.isUnpairGlassesEnabled.value }
    assertThat(phoneHandle.isUnpairGlassesEnabled.value).isFalse()
    val lockService = service<GlassesPairingLockService>()
    lockService.setWizardOpen(true)
    try {
      yieldUntil { !glassesHandle.isUnpairGlassesEnabled.value }
    } finally {
      lockService.setWizardOpen(false)
    }
    yieldUntil { glassesHandle.isUnpairGlassesEnabled.value }

    // Invoke unpair
    glassesHandle.unpairGlasses(null)

    // Verify the persistent files are updated to clear the pairing records on disk
    yieldUntil {
      val settings = Files.readAllLines(phoneAvdPath.resolve("user-settings.ini"))
      !settings.any { it.startsWith(UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX) }
    }
    yieldUntil {
      val settings = Files.readAllLines(glassesAvdPath.resolve("user-settings.ini"))
      !settings.any { it.startsWith(UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX) }
    }

    // Verify wipe AVD connections were called on the glasses AVD
    verify(mockConnection).wipeUserData(glassesInfo)
  }

  @Test
  fun studioLocalEmulatorDeviceHandle_isDuplicateEnabled(): Unit = runBlockingWithTimeout {
    avdManager.createAvd()
    val avdInfo = avdManager.avds[0]
    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 1 }

    val handle = provisioner.devices.value[0] as StudioLocalEmulatorDeviceHandle
    assertThat(handle.isDuplicateEnabled()).isTrue()

    avdManager.startAvd(avdInfo, QuickBoot)
    yieldUntil { !handle.isDuplicateEnabled() }
    assertThat(handle.isDuplicateEnabled()).isFalse()

    avdManager.stopAvd(avdInfo)
    yieldUntil { handle.isDuplicateEnabled() }
    assertThat(handle.isDuplicateEnabled()).isTrue()
  }

  @Test
  fun runningAvdTrackerShutdownAndExit(): Unit = runBlockingWithTimeout {
    avdManager.createAvd()
    val avdInfo = avdManager.avds[0]
    plugin.refreshDevices()
    yieldUntil { provisioner.devices.value.size == 1 }

    val handle = provisioner.devices.value[0] as StudioLocalEmulatorDeviceHandle
    val onExitFuture = CompletableFuture<ProcessHandle>()
    val processHandle =
      mock<ProcessHandle>().apply {
        whenever(onExit()).thenReturn(onExitFuture)
        whenever(isAlive).thenAnswer { !onExitFuture.isDone }
      }

    try {
      avdManager.startAvd(avdInfo, QuickBoot)
      RunningAvdTracker.getInstance()
        .started(avdInfo.dataFolderPath, processHandle, RunningAvd.RunType.EMBEDDED, isLaunchedByThisProcess = true)

      yieldUntil { handle.state.isReady && handle.deactivationAction.presentation.value.enabled }

      // Simulate Running Devices closing the emulator tab, which notifies RunningAvdTracker.shuttingDown().
      RunningAvdTracker.getInstance().shuttingDown(avdInfo.dataFolderPath)

      yieldUntil { handle.state.status == "Shutting down" }
      assertThat(handle.state.isTransitioning).isTrue()
      assertThat(handle.state.isReady).isFalse()
      yieldUntil { !handle.deactivationAction.presentation.value.enabled }
      assertThat(handle.activationAction.presentation.value.enabled).isFalse()

      // Simulate process exit before ADB notices disconnection.
      onExitFuture.complete(processHandle)

      yieldUntil { handle.state is DeviceState.Disconnected && !handle.state.isTransitioning }
      assertThat(handle.state.status).isEqualTo("Offline")
      yieldUntil { handle.activationAction.presentation.value.enabled }
    } finally {
      onExitFuture.complete(processHandle)
    }
  }

  /**
   * A backgrounded SDK Quickfix install keeps running after the wizard closes, so the device stays in progress from the start of the
   * download until the image is installed, reporting which of the two it's doing.
   */
  @Test
  fun testDeviceWithBackgroundDownloadThatFinishesDownloading() =
    runTest(UnconfinedTestDispatcher()) {
      val avdRoot = temporaryDirectoryRule.newPath()
      val packagePath = "system-images;android-34;google_apis;x86_64"

      val downloadTracker = SdkDownloadTracker()
      ApplicationManager.getApplication().replaceService(SdkDownloadTracker::class.java, downloadTracker, projectRule.project)

      val handleScope = createChildScope()
      val baseHandle =
        LocalEmulatorDeviceHandle(
          context = testContext(this),
          avdScanner = NullAvdScanner(handleScope),
          scope = handleScope,
          initialAvdInfo = missingImageAvdInfo(avdRoot, AvdStatus.ERROR_IMAGE_MISSING),
        )
      val handle =
        createDeviceHandle(
          baseDeviceHandle = baseHandle,
          project = projectRule.project,
          edtDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

      // Before the download starts, the image is missing and the device can be repaired.
      assertThat(handle.state.isTransitioning).isFalse()
      assertThat((handle.state.error as? AvdDeviceError)?.status).isEqualTo(AvdStatus.ERROR_IMAGE_MISSING)
      assertThat(handle.repairPresentation.value.enabled).isTrue()

      // Simulate an SDK Quickfix install that the user sent to the background.
      val sdkFixture = SdkFixture()
      val operation = FakePackageOperation(FakeRemotePackage(packagePath), sdkFixture.repoManager)
      operation.setInstallStatus(PackageOperation.InstallStatus.PREPARING)
      downloadTracker.track(operation)

      assertThat(handle.state.isTransitioning).isTrue()
      assertThat(handle.state.status).isEqualTo("Downloading system image...")
      assertThat(handle.repairPresentation.value.enabled).isFalse()

      // The download finishes and the image starts being installed into the SDK.
      operation.setInstallStatus(PackageOperation.InstallStatus.PREPARED)

      assertThat(handle.state.isTransitioning).isTrue()
      assertThat(handle.state.status).isEqualTo("Installing system image...")
      assertThat(handle.repairPresentation.value.enabled).isFalse()

      // The install finishes without any further action from the user, and the device picks up its new image.
      sdkFixture.repoManager.setLocalPackages(FakeLocalPackage(packagePath))
      assertThat(downloadTracker.downloadStates.value[packagePath]).isEqualTo(SdkDownloadState.Completed)

      // AvdScannerService rescans on the same local package change; feed the updated AvdInfo to the handle.
      baseHandle.updateAvdInfo(missingImageAvdInfo(avdRoot, AvdStatus.OK))

      assertThat(handle.state.error).isNull()
      assertThat(handle.state.isTransitioning).isFalse()

      handleScope.cancel()
    }

  @Test
  fun activateWaitsForBackgroundSystemImageDownload(): Unit = runBlockingWithTimeout {
    val packagePath = "system-images;android-34;google_apis;x86_64"
    val disposable = Disposer.newDisposable()
    try {
      val downloadTracker = SdkDownloadTracker()
      ApplicationManager.getApplication().replaceService(SdkDownloadTracker::class.java, downloadTracker, disposable)

      val avdInfo = missingImageAvdInfo(avdManager.avdRoot, AvdStatus.ERROR_IMAGE_MISSING)
      avdManager.createAvd(avdInfo)
      plugin.refreshDevices()
      yieldUntil { provisioner.devices.value.size == 1 }
      val handle = provisioner.devices.value[0] as StudioLocalEmulatorDeviceHandle

      val sdkFixture = SdkFixture()
      sdkFixture.repoManager.addLocalChangeListener { avdManager.downloadAvdSystemImage(avdInfo) }
      val operation = FakePackageOperation(FakeRemotePackage(packagePath), sdkFixture.repoManager)
      operation.setInstallStatus(PackageOperation.InstallStatus.PREPARING)
      downloadTracker.track(operation)

      yieldUntil { handle.state.status == "Downloading system image..." }

      val mockProcess = mock<Process>().apply { whenever(onExit()).thenReturn(CompletableFuture()) }
      val mockConnection =
        mock<AvdManagerConnection>().apply {
          whenever(startAvdProcess(anyOrNull(), any(), any(), any())).thenAnswer { invocation ->
            val launchedAvd = invocation.getArgument<AvdInfo>(1)
            avdManager.startAvd(launchedAvd, QuickBoot)
            mockProcess
          }
        }
      AvdManagerConnection.setConnectionFactory { _, _ -> mockConnection }

      val activateJob = async(start = CoroutineStart.UNDISPATCHED) { handle.activate(projectRule.project) }

      // While activate() is waiting for the download, a second concurrent call should be rejected.
      assertFailsWith<DeviceActionDisabledException> { handle.activate(projectRule.project) }
      verify(mockConnection, never()).startAvdProcess(anyOrNull(), any(), any(), any())

      // Complete the background download and SDK reload; activate() should rescan and launch the AVD.
      sdkFixture.repoManager.setLocalPackages(FakeLocalPackage(packagePath))

      activateJob.await()
      assertThat(handle.state).isInstanceOf(DeviceState.Connected::class.java)
      verify(mockConnection).startAvdProcess(anyOrNull(), any(), any(), any())
    } finally {
      Disposer.dispose(disposable)
    }
  }

  @Test
  fun activateFailsWhenBackgroundSystemImageDownloadFails(): Unit = runBlockingWithTimeout {
    val packagePath = "system-images;android-34;google_apis;x86_64"
    val disposable = Disposer.newDisposable()
    try {
      val downloadTracker = SdkDownloadTracker()
      ApplicationManager.getApplication().replaceService(SdkDownloadTracker::class.java, downloadTracker, disposable)

      val avdInfo = missingImageAvdInfo(avdManager.avdRoot, AvdStatus.ERROR_IMAGE_MISSING)
      avdManager.createAvd(avdInfo)
      plugin.refreshDevices()
      yieldUntil { provisioner.devices.value.size == 1 }
      val handle = provisioner.devices.value[0] as StudioLocalEmulatorDeviceHandle

      val sdkFixture = SdkFixture()
      val operation = FakePackageOperation(FakeRemotePackage(packagePath), sdkFixture.repoManager)
      operation.setInstallStatus(PackageOperation.InstallStatus.PREPARING)
      downloadTracker.track(operation)

      yieldUntil { handle.state.status == "Downloading system image..." }

      val mockConnection = mock<AvdManagerConnection>()
      AvdManagerConnection.setConnectionFactory { _, _ -> mockConnection }

      val activateResult = async(start = CoroutineStart.UNDISPATCHED) { runCatching { handle.activate(projectRule.project) } }
      assertFailsWith<DeviceActionDisabledException> { handle.activate(projectRule.project) }

      operation.setInstallStatus(PackageOperation.InstallStatus.FAILED)

      val exception = activateResult.await().exceptionOrNull()
      assertThat(exception).isInstanceOf(DeviceActionException::class.java)
      assertThat(exception?.message).isEqualTo("Failed to download system image for Missing Image Device.")
      verify(mockConnection, never()).startAvdProcess(anyOrNull(), any(), any(), any())
    } finally {
      Disposer.dispose(disposable)
    }
  }

  private fun missingImageAvdInfo(avdRoot: Path, status: AvdStatus) =
    AvdInfo(
      iniFile = avdRoot.resolve("missing_avd.ini"),
      dataFolderPath = avdRoot.resolve("missing_avd.avd"),
      systemImage = null,
      properties =
        mapOf(
          ConfigKey.DEVICE_MANUFACTURER to "Google",
          ConfigKey.DEVICE_NAME to "Pixel",
          ConfigKey.DISPLAY_NAME to "Missing Image Device",
          ConfigKey.IMAGES_1 to "system-images/android-34/google_apis/x86_64/".replace('/', java.io.File.separatorChar),
        ),
      status = status,
    )

  private fun getPairedGlassesInfos(handle: StudioLocalEmulatorDeviceHandle) =
    (handle.state.properties as LocalEmulatorProperties).pairedGlassesInfos

  @Test
  fun testUnpairGlasses_cancelDuringPrepare_abortsWithoutMutations(): Unit = runBlockingWithTimeout {
    val macProbeStarted = CompletableDeferred<Unit>()
    onShellCommand = { _, cmd ->
      if (cmd == "settings get secure bluetooth_address") {
        macProbeStarted.complete(Unit)
        awaitCancellation()
      }
    }
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phone, glasses) = setupPairedAvds(includePhoneMac = false, startGlasses = true)

    val job = launch { glasses.unpairGlasses(null) }
    macProbeStarted.await()
    job.cancel()
    job.join()

    verify(mockConn, never()).wipeUserData(any())
    val phoneSel = phone.selector().toString()
    val phoneCmds = session.deviceServices.shellV2Requests.filter { it.deviceSelector == phoneSel }.map { it.command }
    assertThat(phoneCmds.any { it.contains(".UNPAIR") }).isFalse()
    assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isTrue()
    assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isTrue()
    assertThat(tracker.events).containsExactly(GlassesPairingEvent.EventKind.UNPAIR_ACTION_CLICKED)
  }

  @Test
  fun testUnpairGlasses_wedgedMacRead_timesOutAndCompletesUnpair(): Unit = runBlockingWithTimeout {
    onShellCommand = { _, cmd -> if (cmd == "settings get secure bluetooth_address") awaitCancellation() }
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (_, glasses) = setupPairedAvds(includePhoneMac = false, startGlasses = true, fastTimeouts = true)

    glasses.unpairGlasses(null)
    verify(mockConn).wipeUserData(any())
    assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.UNPAIR_SUCCESSFUL)
  }

  @Test
  fun testUnpairGlasses_stopTimeout_throwsDeviceActionExceptionWithoutModalDialog(): Unit = runBlockingWithTimeout {
    val stuckInfo = missingImageAvdInfo(avdManager.avdRoot, AvdStatus.OK)
    val stuckBase = LocalEmulatorDeviceHandle(localEmulatorContext(), NullAvdScanner(session.scope), session.scope, stuckInfo)
    val stuckActivate = launch { stuckBase.activate { awaitCancellation() } }
    val stuckHandle =
      createDeviceHandle(baseDeviceHandle = stuckBase, project = projectRule.project, deviceHandleFlow = plugin.devices).apply {
        setUnpairTimeoutsForTest(stopWaitTimeout = 200.milliseconds)
      }
    yieldUntil { stuckHandle.state.isTransitioning }

    val shownDialogs = AtomicInteger(0)
    val prevDialog = TestDialogManager.setTestDialog(TestDialog { shownDialogs.incrementAndGet().let { Messages.OK } })
    try {
      var cancelCaught: Throwable? = null
      val cancelJob = launch { runCatching { stuckHandle.unpairGlasses(null) }.onFailure { cancelCaught = it } }
      yield()
      cancelJob.cancel()
      cancelJob.join()
      assertThat(cancelCaught).isInstanceOf(CancellationException::class.java)
      assertThat(shownDialogs.get()).isEqualTo(0)
      assertThat(tracker.events).doesNotContain(GlassesPairingEvent.EventKind.UNPAIR_FAILED)

      assertFailsWith<DeviceActionException> { stuckHandle.unpairGlasses(null) }
      assertThat(shownDialogs.get()).isEqualTo(0)
      runCatchingDeviceActionException(projectRule.project, "Unpair") { stuckHandle.unpairGlasses(null) }
      assertThat(shownDialogs.get()).isEqualTo(1)
      assertThat(tracker.events.count { it == GlassesPairingEvent.EventKind.UNPAIR_FAILED }).isEqualTo(2)
    } finally {
      stuckActivate.cancel()
      TestDialogManager.setTestDialog(prevDialog)
    }
  }

  @Test
  fun testUnpairGlasses_midActivationTransition_awaitsBootOrAbortThenWipes(): Unit = runBlockingWithTimeout {
    assertMidActivationUnpairWipes { throw DeviceActionException("boot aborted") }
  }

  @Test
  fun testUnpairGlasses_midActivationBoot_deactivatesAndWipes(): Unit = runBlockingWithTimeout {
    assertMidActivationUnpairWipes { info -> avdManager.startAvd(info, QuickBoot) }
  }

  private suspend fun CoroutineScope.assertMidActivationUnpairWipes(onBoot: suspend (AvdInfo) -> Unit) {
    val activating = CompletableDeferred<Unit>()
    val releaseBoot = CompletableDeferred<Unit>()
    val fakeProcess = mock<Process> { on { onExit() } doReturn CompletableFuture<Process>() }
    val mockConn =
      mock<AvdManagerConnection> {
        on { wipeUserData(any()) } doReturn true
        onBlocking { startAvdProcess(anyOrNull(), any(), any(), any()) } doSuspendableAnswer
          { inv ->
            activating.complete(Unit)
            releaseBoot.await()
            onBoot(inv.getArgument(1))
            fakeProcess
          }
      }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phone, glasses) = setupPairedAvds(includePhoneMac = true, startGlasses = false, fastTimeouts = true)

    val activateJob = launch { runCatching { glasses.activationAction.activate() } }
    activating.await()
    yieldUntil { glasses.state is Disconnected && glasses.state.isTransitioning }

    val unpairJob = async { glasses.unpairGlasses(null) }
    yield()
    releaseBoot.complete(Unit)
    activateJob.join()
    unpairJob.await()

    yieldUntil { glasses.state is Disconnected && !glasses.state.isTransitioning }
    verify(mockConn).wipeUserData(any())
    assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
    assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
  }

  @Test
  fun testUnpairGlasses_cancelMidCommit_finishesCommitAndRethrowsCancellation() {
    for (shareDispatcher in listOf(true, false)) {
      for (wipeSucceeds in listOf(true, false)) {
        runTest {
          val callerDispatcher = StandardTestDispatcher(testScheduler)
          val commitDispatcher = if (shareDispatcher) callerDispatcher else UnconfinedTestDispatcher(testScheduler)
          val (phoneInfo, glassesInfo) = createPairedAvdFiles(temporaryDirectoryRule.newPath(), includePhoneMac = false)
          val handleScope = backgroundScope.createChildScope()
          val handlesFlow = MutableStateFlow<List<StudioLocalEmulatorDeviceHandle>>(emptyList())
          val ctx = testContext(this)
          fun wrap(info: AvdInfo) =
            createDeviceHandle(
              baseDeviceHandle = LocalEmulatorDeviceHandle(ctx, NullAvdScanner(handleScope), handleScope, info),
              deviceHandleFlow = handlesFlow,
              ioDispatcher = commitDispatcher,
              edtDispatcher = UnconfinedTestDispatcher(testScheduler),
            )
          val phone = wrap(phoneInfo)
          val glasses = wrap(glassesInfo)
          handlesFlow.value = listOf(phone, glasses)

          lateinit var callerJob: Job
          val mockConn =
            mock<AvdManagerConnection>().apply {
              whenever(wipeUserData(any())).thenAnswer {
                callerJob.cancel()
                wipeSucceeds
              }
            }
          AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }

          var caught: Throwable? = null
          callerJob = launch(callerDispatcher) { runCatching { glasses.unpairGlasses(null) }.onFailure { caught = it } }
          testScheduler.advanceUntilIdle()
          callerJob.join()

          assertThat(caught).isInstanceOf(CancellationException::class.java)
          assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isEqualTo(!wipeSucceeds)
          assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isEqualTo(!wipeSucceeds)
        }
      }
    }
  }

  @Test
  fun testUnpairGlasses_wipeFailurePreservesStateForRetryAndRunsWipeFirst(): Unit = runBlockingWithTimeout {
    val steps = CopyOnWriteArrayList<String>()
    onShellCommand = { _, cmd -> if (cmd.contains(".UNPAIR")) steps.add("unpair_broadcast") }
    var attempt = 0
    val mockConn =
      mock<AvdManagerConnection>().apply {
        whenever(wipeUserData(any())).thenAnswer {
          steps.add("wipe_${++attempt}")
          when (attempt) {
            1 -> throw IllegalStateException("sdk missing")
            2 -> false
            else -> true
          }
        }
      }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phone, glasses) = setupPairedAvds(includePhoneMac = true, startGlasses = true)

    assertFailsWith<DeviceActionException> { glasses.unpairGlasses(null) }
    assertFailsWith<DeviceActionException> { glasses.unpairGlasses(null) }
    assertThat(steps).containsExactly("wipe_1", "wipe_2").inOrder()
    assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isTrue()
    assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isTrue()

    steps.clear()
    glasses.unpairGlasses(null)
    assertThat(steps).containsExactly("wipe_3", "unpair_broadcast").inOrder()
    assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
    assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
    assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.UNPAIR_SUCCESSFUL)
  }

  @Test
  fun testUnpairGlasses_nonWritablePhoneIni_cleansGlassesIniAndThrows(): Unit = runBlockingWithTimeout {
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phone, glasses) = setupPairedAvds(includePhoneMac = true, startGlasses = false, fastTimeouts = true)
    val phoneIni = (phone.state.properties as LocalEmulatorProperties).avdPath.resolve("user-settings.ini").toFile()
    phoneIni.setWritable(false)
    try {
      val ex = assertFailsWith<DeviceActionException> { glasses.unpairGlasses(null) }
      assertThat(ex.message).contains(phone.state.properties.title)
      assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.UNPAIR_FAILED)
    } finally {
      phoneIni.setWritable(true)
    }
  }

  @Test
  fun testUnpairGlasses_nonWritableGlassesIni_cleansPhoneIniAndThrows(): Unit = runBlockingWithTimeout {
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phone, glasses) = setupPairedAvds(includePhoneMac = true, startGlasses = false, fastTimeouts = true)
    val glassesIni = (glasses.state.properties as LocalEmulatorProperties).avdPath.resolve("user-settings.ini").toFile()
    glassesIni.setWritable(false)
    try {
      val ex = assertFailsWith<DeviceActionException> { glasses.unpairGlasses(null) }
      assertThat(ex.message).contains(glasses.state.properties.title)
      assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.UNPAIR_FAILED)
    } finally {
      glassesIni.setWritable(true)
    }
  }

  @Test
  fun testUnpairGlasses_inFlightExclusion_blocksActionsAndAllowsImmediateActivateAfter(): Unit = runBlockingWithTimeout {
    val broadcastStarted = CompletableDeferred<Unit>()
    val releaseBroadcast = CompletableDeferred<Unit>()
    onShellCommand = { _, cmd ->
      if (cmd.contains(".UNPAIR")) {
        broadcastStarted.complete(Unit)
        releaseBroadcast.await()
      }
    }
    val fakeProcess = mock<Process> { on { onExit() } doReturn CompletableFuture<Process>() }
    val mockConn =
      mock<AvdManagerConnection> {
        on { wipeUserData(any()) } doReturn true
        onBlocking { startAvdProcess(anyOrNull(), any(), any(), any()) } doSuspendableAnswer
          { inv ->
            avdManager.startAvd(inv.getArgument(1), QuickBoot)
            fakeProcess
          }
      }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phone, glasses) = setupPairedAvds(includePhoneMac = true, startGlasses = false)
    var wizardLaunched = false
    glasses.wizardProvider = { _, _, _, _, _ ->
      wizardLaunched = true
      null
    }
    yieldUntil { glasses.isUnpairGlassesEnabled.value }

    val unpairJob = launch { glasses.unpairGlasses(null) }
    broadcastStarted.await()
    yieldUntil { glasses.state.isTransitioning && glasses.state.status == "Unpairing..." }
    yieldUntil { !glasses.isWipeDataEnabled() && !glasses.activationAction.presentation.value.enabled }
    yieldUntil { !glasses.isUnpairGlassesEnabled.value && !glasses.isPairGlassesEnabled.value }
    assertThat(glasses.pairGlasses(null, null)).isFalse()
    assertThat(wizardLaunched).isFalse()
    assertThat(glasses.isDeleteEnabled()).isFalse()
    assertThat(glasses.isDuplicateEnabled()).isFalse()
    assertFailsWith<DeviceActionException> { glasses.unpairGlasses(null) }
    assertFailsWith<DeviceActionException> { glasses.activate() }
    assertFailsWith<DeviceActionException> { glasses.wipeData() }
    assertFailsWith<DeviceActionException> { glasses.delete(null) }

    releaseBroadcast.complete(Unit)
    unpairJob.join()
    // Calling activate() immediately after unpairGlasses() returns must not fail on stale stateIn presentation.
    glasses.activate(projectRule.project)
    yieldUntil { glasses.state is DeviceState.Connected }
    assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
    assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
    assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.UNPAIR_SUCCESSFUL)
  }

  @Test
  fun testUnpairGlasses_crossProjectStateFlowAndMidUnpairHandle_blocksDeactivateAndWipe(): Unit = runBlockingWithTimeout {
    val probeEntered = CompletableDeferred<Unit>()
    val releaseProbe = CompletableDeferred<Unit>()
    onShellCommand = { _, cmd ->
      if (cmd == "settings get secure bluetooth_address") {
        probeEntered.complete(Unit)
        releaseProbe.await()
      }
    }
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phoneA, glassesA) = setupPairedAvds(includePhoneMac = false, startGlasses = true)

    // Second independent handle simulates another open project observing the same AVD.
    val projectBScope = session.scope.createChildScope()
    val glassesAvdInfo = avdManager.avds.first { deviceId(it.dataFolderPath.toString()) == glassesA.id }
    val ctx = localEmulatorContext()
    val baseGlassesB =
      LocalEmulatorDeviceHandle(
        context = ctx,
        avdScanner = NullAvdScanner(projectBScope),
        scope = projectBScope,
        initialAvdInfo = glassesAvdInfo,
      )
    val glassesB =
      createDeviceHandle(
        baseDeviceHandle = baseGlassesB,
        project = projectRule.project,
        pairedGlassesIdsFlow = MutableStateFlow(setOf(glassesA.id)),
      )
    var consoleBKilled = false
    val consoleB = mock<EmulatorConsole> { onBlocking { kill() } doSuspendableAnswer { consoleBKilled = true } }
    try {
      baseGlassesB.updateConnectedDevice(checkNotNull(glassesA.state.connectedDevice), consoleB, 5554)
      yieldUntil {
        glassesB.state.isReady && glassesB.deactivationAction.presentation.value.enabled && glassesB.isUnpairGlassesEnabled.value
      }

      val unpairJob = async { glassesA.unpairGlasses(null) }
      try {
        probeEntered.await()
        yieldUntil { glassesB.state.status == "Unpairing..." }
        assertThat(glassesB.state).isInstanceOf(DeviceState.Connected::class.java)
        assertThat(glassesB.state.isTransitioning).isTrue()
        assertThat(glassesB.state.isReady).isFalse()
        yieldUntil {
          !glassesB.deactivationAction.presentation.value.enabled &&
            !glassesB.isWipeDataEnabled() &&
            !glassesB.activationAction.presentation.value.enabled
        }
        // Unrelated AVDs must not inherit the unpairing state; the lock service tracks devices independently.
        assertThat(phoneA.state.status).isNotEqualTo("Unpairing...")
        assertThat(phoneA.state.isTransitioning).isFalse()
        val lockService = service<GlassesPairingLockService>()
        assertThat(lockService.unpairingDevices.value).containsExactly(glassesA.id)
        assertThat(lockService.tryStartUnpair(glassesA.id)).isFalse()
        val unrelatedId = deviceId("unrelated-glasses")
        assertThat(lockService.tryStartUnpair(unrelatedId)).isTrue()
        assertThat(lockService.unpairingDevices.value).containsExactly(glassesA.id, unrelatedId)
        lockService.finishUnpair(unrelatedId)
        assertThat(lockService.unpairingDevices.value).containsExactly(glassesA.id)

        yieldUntil { !glassesB.isUnpairGlassesEnabled.value && !glassesB.isPairGlassesEnabled.value }
        assertThat(glassesB.isDeleteEnabled()).isFalse()
        assertThat(glassesB.isDuplicateEnabled()).isFalse()
        assertFailsWith<DeviceActionException> { glassesB.deactivationAction.deactivate() }
        assertFailsWith<DeviceActionException> { glassesB.wipeData() }
        assertFailsWith<DeviceActionException> { glassesB.activate() }
        // Project B's blocked deactivate() must not invoke emulator shutdown while Project A is still probing it.
        assertThat(consoleBKilled).isFalse()
        verify(mockConn, never()).stopAvd(any(), any())
        assertThat(glassesA.state).isInstanceOf(DeviceState.Connected::class.java)

        // Handles created mid-unpair (e.g. a newly opened project) must initialize as unpairing
        // with disabled actions even before their stateIn coroutines run, whether Disconnected or Connected.
        val pausedDispatcher = StandardTestDispatcher()
        val pausedScope = CoroutineScope(Job() + pausedDispatcher)
        try {
          val glassesCDisconnected =
            createDeviceHandle(
              baseDeviceHandle =
                LocalEmulatorDeviceHandle(
                  context = ctx,
                  avdScanner = NullAvdScanner(pausedScope),
                  scope = pausedScope,
                  initialAvdInfo = glassesAvdInfo,
                ),
              project = projectRule.project,
              pairedGlassesIdsFlow = MutableStateFlow(setOf(glassesA.id)),
            )
          assertThat(glassesCDisconnected.state).isInstanceOf(Disconnected::class.java)
          assertThat(glassesCDisconnected.state.isTransitioning).isTrue()
          assertThat(glassesCDisconnected.state.status).isEqualTo("Unpairing...")
          assertThat(glassesCDisconnected.deactivationAction.presentation.value.enabled).isFalse()
          assertThat(glassesCDisconnected.isWipeDataEnabled()).isFalse()
          assertThat(glassesCDisconnected.activationAction.presentation.value.enabled).isFalse()
          assertThat(glassesCDisconnected.coldBootAction.presentation.value.enabled).isFalse()
          assertThat(glassesCDisconnected.bootSnapshotAction.presentation.value.enabled).isFalse()
          assertThat(glassesCDisconnected.isPairGlassesEnabled.value).isFalse()
          assertThat(glassesCDisconnected.isUnpairGlassesEnabled.value).isFalse()

          val connectedBaseState = baseGlassesB.state
          assertThat(connectedBaseState).isInstanceOf(DeviceState.Connected::class.java)
          assertThat(connectedBaseState.isTransitioning).isFalse()
          val baseConnectedC =
            mock<LocalEmulatorDeviceHandle> {
              on { id } doReturn glassesA.id
              on { scope } doReturn pausedScope
              on { avdInfo } doReturn glassesAvdInfo
              on { stateFlow } doReturn MutableStateFlow(connectedBaseState)
              on { state } doReturn connectedBaseState
            }
          val glassesCConnected =
            createDeviceHandle(
              baseDeviceHandle = baseConnectedC,
              project = projectRule.project,
              pairedGlassesIdsFlow = MutableStateFlow(setOf(glassesA.id)),
            )
          assertThat(glassesCConnected.state).isInstanceOf(DeviceState.Connected::class.java)
          assertThat(glassesCConnected.state.isTransitioning).isTrue()
          assertThat(glassesCConnected.state.isReady).isFalse()
          assertThat(glassesCConnected.state.status).isEqualTo("Unpairing...")
          assertThat(glassesCConnected.deactivationAction.presentation.value.enabled).isFalse()
          assertThat(glassesCConnected.isWipeDataEnabled()).isFalse()
          assertThat(glassesCConnected.activationAction.presentation.value.enabled).isFalse()
          assertThat(glassesCConnected.isPairGlassesEnabled.value).isFalse()
          assertThat(glassesCConnected.isUnpairGlassesEnabled.value).isFalse()
        } finally {
          pausedScope.cancel()
          pausedDispatcher.scheduler.advanceUntilIdle()
        }

        releaseProbe.complete(Unit)
        unpairJob.await()
      } finally {
        unpairJob.cancel()
        releaseProbe.complete(Unit)
      }

      yieldUntil {
        glassesB.state is Disconnected &&
          !glassesB.state.isTransitioning &&
          glassesB.activationAction.presentation.value.enabled &&
          glassesB.isWipeDataEnabled()
      }
      assertThat(service<GlassesPairingLockService>().unpairingDevices.value).isEmpty()
    } finally {
      projectBScope.cancel()
    }
  }

  @Test
  fun testActivate_usesCurrentStatePropertiesWhenStateFlowIsStale(): Unit = runBlockingWithTimeout {
    val (phoneInfo, glassesInfo) = createPairedAvdFiles(avdManager.avdRoot, includePhoneMac = false)
    val unpairedGlassesInfo = makeAvdInfo(avdManager.avdRoot, 2, tag = SystemImageTags.AI_GLASSES_TAG)
    val phoneScope = session.scope.createChildScope()
    val pausedDispatcher = StandardTestDispatcher()
    val pausedScope = CoroutineScope(Job() + pausedDispatcher)
    val ctx = localEmulatorContext()
    val handlesFlow = MutableStateFlow<List<StudioLocalEmulatorDeviceHandle>>(emptyList())
    val basePhone = LocalEmulatorDeviceHandle(ctx, NullAvdScanner(phoneScope), phoneScope, phoneInfo)
    val phone = createDeviceHandle(baseDeviceHandle = basePhone, deviceHandleFlow = handlesFlow, edtDispatcher = Dispatchers.Unconfined)

    avdManager.startAvd(unpairedGlassesInfo, QuickBoot)
    val connectedDevice = adbSession.connectedDevicesTracker.connectedDevices.first { it.isNotEmpty() }.first()
    session.deviceServices.configureShellCommand(
      DeviceSelector.fromSerialNumber(connectedDevice.serialNumber),
      "dumpsys bluetooth_manager | grep 'Bonded devices:'",
      "Bonded devices: 0\n",
    )

    val pairedGlassesProps = ctx.disconnectedDeviceProperties(glassesInfo)
    val unpairedGlassesProps = ctx.disconnectedDeviceProperties(unpairedGlassesInfo)
    val baseGlassesStateFlow = MutableStateFlow<DeviceState>(Disconnected(pairedGlassesProps))
    var currentAvdInfo = glassesInfo
    val baseGlasses =
      mock<LocalEmulatorDeviceHandle> {
        on { id } doReturn deviceId(glassesInfo.dataFolderPath.toString())
        on { scope } doReturn pausedScope
        on { stateFlow } doReturn baseGlassesStateFlow
        onBlocking { activate(any()) } doSuspendableAnswer
          { inv ->
            inv.getArgument<suspend () -> Unit>(0)()
            baseGlassesStateFlow.value =
              DeviceState.Connected(
                unpairedGlassesProps,
                isTransitioning = false,
                isReady = true,
                status = "Connected",
                connectedDevice = connectedDevice,
              )
          }
      }
    whenever(baseGlasses.avdInfo).thenAnswer { currentAvdInfo }
    whenever(baseGlasses.state).thenAnswer { baseGlassesStateFlow.value }

    val glasses = createDeviceHandle(baseDeviceHandle = baseGlasses, deviceHandleFlow = handlesFlow, edtDispatcher = Dispatchers.Unconfined)
    handlesFlow.value = listOf(phone, glasses)
    assertThat(glasses.state.properties.pairedPhoneId).isEqualTo(phone.id)
    assertThat(phone.activationAction.presentation.value.enabled).isTrue()

    val launchedAvdPaths = CopyOnWriteArrayList<Path>()
    val wizardLaunched = CompletableDeferred<Unit>()
    val fakeProcess = mock<Process> { on { onExit() } doReturn CompletableFuture<Process>() }
    val mockConn =
      mock<AvdManagerConnection> {
        onBlocking { startAvdProcess(anyOrNull(), any(), any(), any()) } doSuspendableAnswer
          { inv ->
            launchedAvdPaths.add(inv.getArgument<AvdInfo>(1).dataFolderPath)
            fakeProcess
          }
      }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    glasses.wizardProvider = { _, _, _, _, _ ->
      wizardLaunched.complete(Unit)
      null
    }
    val prevDialog = TestDialogManager.setTestDialog(TestDialog { Messages.OK })

    try {
      // Advance baseDeviceHandle.state to unpaired without pumping pausedDispatcher so glasses.stateFlow stays stale.
      currentAvdInfo = unpairedGlassesInfo
      baseGlassesStateFlow.value = Disconnected(unpairedGlassesProps)
      assertThat(baseGlasses.state.properties.pairedPhoneId).isNull()
      assertThat(glasses.state.properties.pairedPhoneId).isEqualTo(phone.id)

      glasses.activate(project = null)

      // glasses.stateFlow is still stale after activate() returns, proving both the companion-launch check
      // and the post-activate auto-pairing check read currentState.properties rather than state.properties.
      assertThat(glasses.state.properties.pairedPhoneId).isEqualTo(phone.id)
      assertThat(launchedAvdPaths).containsExactly(unpairedGlassesInfo.dataFolderPath)

      // Pumping pausedDispatcher lets glasses.stateFlow reach Connected(isReady=true) and run the scheduled auto-pairing check.
      yieldUntil {
        pausedDispatcher.scheduler.runCurrent()
        wizardLaunched.isCompleted
      }
      assertThat(launchedAvdPaths).containsExactly(unpairedGlassesInfo.dataFolderPath)
    } finally {
      phoneScope.cancel()
      pausedScope.cancel()
      pausedDispatcher.scheduler.advanceUntilIdle()
      TestDialogManager.setTestDialog(prevDialog)
    }
  }

  @Test
  fun testUnpairGlasses_foreignCancellationDuringMacProbe_proceedsToWipe(): Unit = runBlockingWithTimeout {
    onShellCommand = { _, cmd ->
      if (cmd == "settings get secure bluetooth_address") throw CancellationException("glasses closed")
    }
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phone, glasses) = setupPairedAvds(includePhoneMac = false, startGlasses = true, fastTimeouts = true)

    val warnings = assertNoControlFlowWarnThrowables { glasses.unpairGlasses(null) }
    assertThat(warnings.any { it.contains("Failed to read Bluetooth address") && it.contains("glasses closed") }).isTrue()
    assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
    assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
    assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.UNPAIR_SUCCESSFUL)
  }

  @Test
  fun testUnpairGlasses_hungUnpairBroadcastWithTeardownCancellation_timesOutAndCleansIni(): Unit = runBlockingWithTimeout {
    onShellCommand = { _, cmd ->
      if (cmd.contains(".UNPAIR")) {
        try {
          awaitCancellation()
        } catch (_: CancellationException) {
          throw CancellationException("phone closed during timeout")
        }
      }
    }
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phone, glasses) = setupPairedAvds(includePhoneMac = true, startGlasses = false, fastTimeouts = true)

    assertNoControlFlowWarnThrowables { glasses.unpairGlasses(null) }
    assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
    assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
    assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.UNPAIR_SUCCESSFUL)
  }

  @Test
  fun testUnpairGlasses_unpairingStateSkipsReconciliation(): Unit = runBlockingWithTimeout {
    val probeEntered = CompletableDeferred<Unit>()
    val releaseProbe = CompletableDeferred<Unit>()
    onShellCommand = { _, cmd ->
      if (cmd == "settings get secure bluetooth_address") {
        probeEntered.complete(Unit)
        releaseProbe.await()
      }
    }
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn false }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    val (phone, glasses) = setupPairedAvds(includePhoneMac = false, startGlasses = true)
    assertThat(glasses.state.isReady).isTrue()

    val proberCalls = AtomicInteger(0)
    val stateManagerScope = CoroutineScope(Dispatchers.IO)
    val stateManager =
      GlassesPairingStateManager(
        project = projectRule.project,
        scope = stateManagerScope,
        ioDispatcher = Dispatchers.IO,
        adbProber =
          object : AdbProber {
            override suspend fun getBluetoothAddress(glasses: DeviceHandle): String? {
              proberCalls.incrementAndGet()
              return null
            }

            override suspend fun checkBondState(phone: DeviceHandle, mac: String): DeviceTrulyBonded {
              proberCalls.incrementAndGet()
              return DeviceTrulyBonded.NOT_TRULY_BONDED
            }

            override suspend fun getPairedDeviceCount(device: DeviceHandle): Int {
              proberCalls.incrementAndGet()
              return 0
            }
          },
      )

    val unpairResult = async { runCatching { glasses.unpairGlasses(null) } }
    try {
      probeEntered.await()
      yieldUntil { glasses.state.status == "Unpairing..." }

      // Connected glasses during unpair report isReady = false and isTransitioning = true so reconciliation skips probes.
      assertThat(glasses.state).isInstanceOf(DeviceState.Connected::class.java)
      assertThat(glasses.state.isTransitioning).isTrue()
      assertThat(glasses.state.isReady).isFalse()
      assertThat(stateManager.reconcileState()).isFalse()
      assertThat(proberCalls.get()).isEqualTo(0)

      releaseProbe.complete(Unit)
      assertThat(unpairResult.await().exceptionOrNull()).isInstanceOf(DeviceActionException::class.java)
      // Wipe failed, so host pairing records stay intact for retry.
      assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isTrue()
      assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isTrue()
    } finally {
      unpairResult.cancel()
      releaseProbe.complete(Unit)
      stateManagerScope.cancel()
    }
  }

  @Test
  fun testCompanionPhoneWipeAndDelete_skipsActivelyUnpairingGlasses(): Unit = runBlockingWithTimeout {
    val avdRoot = avdManager.avdRoot
    fun createTriple(baseIndex: Int): Triple<AvdInfo, AvdInfo, AvdInfo> {
      val phoneId = deviceId(avdRoot.resolve("fake_avd_$baseIndex.avd").toString()).toString()
      val unpairingId = deviceId(avdRoot.resolve("fake_avd_${baseIndex + 1}.avd").toString()).toString()
      val idleId = deviceId(avdRoot.resolve("fake_avd_${baseIndex + 2}.avd").toString()).toString()
      val phoneInfo =
        makeAvdInfo(
          avdRoot,
          baseIndex,
          tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG,
          userSettings =
            mapOf(
              "${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to unpairingId,
              "${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}2" to idleId,
            ),
        )
      val unpairingInfo =
        makeAvdInfo(
          avdRoot,
          baseIndex + 1,
          tag = SystemImageTags.AI_GLASSES_TAG,
          userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to phoneId),
        )
      val idleInfo =
        makeAvdInfo(
          avdRoot,
          baseIndex + 2,
          tag = SystemImageTags.AI_GLASSES_TAG,
          userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to phoneId),
        )
      writeAndCreateAvds(avdManager, phoneInfo, unpairingInfo, idleInfo)
      return Triple(phoneInfo, unpairingInfo, idleInfo)
    }

    val (wipePhoneInfo, wipeUnpairingInfo, wipeIdleInfo) = createTriple(1)
    val (deletePhoneInfo, deleteUnpairingInfo, deleteIdleInfo) = createTriple(4)
    avdManager.startAvd(wipeUnpairingInfo, QuickBoot)

    val probeEntered = CompletableDeferred<Unit>()
    val releaseProbe = CompletableDeferred<Unit>()
    onShellCommand = { _, cmd ->
      if (cmd == "settings get secure bluetooth_address") {
        probeEntered.complete(Unit)
        releaseProbe.await()
      }
    }
    val mockConn =
      mock<AvdManagerConnection>().apply {
        whenever(wipeUserData(any())).thenAnswer { inv -> inv.getArgument<AvdInfo>(0).dataFolderPath != wipeUnpairingInfo.dataFolderPath }
        whenever(deleteAvd(any())).thenReturn(true)
      }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }

    plugin.refreshDevices()
    yieldUntil {
      plugin.devices.value.size == 6 &&
        plugin.devices.value.first { it.id == deviceId(wipeUnpairingInfo.dataFolderPath.toString()) }.state.isReady
    }
    fun handleFor(info: AvdInfo) = plugin.devices.value.first { it.id == deviceId(info.dataFolderPath.toString()) }
    val wipePhone = handleFor(wipePhoneInfo)
    val wipeUnpairing = handleFor(wipeUnpairingInfo)
    val wipeIdle = handleFor(wipeIdleInfo)
    val deletePhone = handleFor(deletePhoneInfo)
    val deleteUnpairing = handleFor(deleteUnpairingInfo)
    val deleteIdle = handleFor(deleteIdleInfo)
    session.deviceServices.configureShellCommand(wipeUnpairing.selector(), "settings get secure bluetooth_address", "AA:BB:CC:DD:EE:FF\n")

    // 1. Companion phone wipe during an active unpairGlasses() clears idle glasses and phone INI,
    //    while leaving the unpairing glasses' pairing record intact if its wipe fails.
    val unpairResult = async { runCatching { wipeUnpairing.unpairGlasses(null) } }
    try {
      probeEntered.await()
      yieldUntil { wipeUnpairing.state.status == "Unpairing..." }

      wipePhone.wipeData()
      assertThat(hasIniKey(wipePhone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
      assertThat(hasIniKey(wipeIdle, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
      assertThat(hasIniKey(wipeUnpairing, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isTrue()

      releaseProbe.complete(Unit)
      assertThat(unpairResult.await().exceptionOrNull()).isInstanceOf(DeviceActionException::class.java)
      assertThat(hasIniKey(wipeUnpairing, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isTrue()
    } finally {
      unpairResult.cancel()
      releaseProbe.complete(Unit)
    }

    // 2. Companion phone delete on a fresh paired phone clears idle glasses while skipping glasses
    //    marked unpairing in the application-scoped lock service (e.g. from another project).
    val lockService = service<GlassesPairingLockService>()
    assertThat(lockService.tryStartUnpair(deleteUnpairing.id)).isTrue()
    try {
      deletePhone.delete(null)
      assertThat(hasIniKey(deleteIdle, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
      assertThat(hasIniKey(deleteUnpairing, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isTrue()
    } finally {
      lockService.finishUnpair(deleteUnpairing.id)
    }
  }

  @Test
  fun testPhoneInitiatedPairGlasses_skipsWritesWhenGlassesOrPhoneIsUnpairing(): Unit = runBlockingWithTimeout {
    val avdRoot = avdManager.avdRoot
    val phoneInfo = makeAvdInfo(avdRoot, 1, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
    val glassesInfo = makeAvdInfo(avdRoot, 2, tag = SystemImageTags.AI_GLASSES_TAG)
    writeAndCreateAvds(avdManager, phoneInfo, glassesInfo)

    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 2 }
    val phone = plugin.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD }
    val glasses = plugin.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES }
    val lockService = service<GlassesPairingLockService>()

    // 1. Pairing initiated from the phone must not persist settings if the selected glasses is already unpairing.
    phone.wizardProvider = { _, _, _, _, _ -> GlassesPairingResult(glasses, phone, "AA:BB:CC:DD:EE:FF") }
    assertThat(lockService.tryStartUnpair(glasses.id)).isTrue()
    try {
      assertThat(phone.pairGlasses(null, projectRule.project)).isFalse()
      assertThat(lockService.isWizardOpen.value).isFalse()
      assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
      assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
    } finally {
      lockService.finishUnpair(glasses.id)
    }

    // 2. Skip persistence if the selected glasses enters unpairing while the phone-initiated wizard is open.
    phone.wizardProvider = { _, _, _, _, _ ->
      assertThat(lockService.tryStartUnpair(glasses.id)).isTrue()
      GlassesPairingResult(glasses, phone, "AA:BB:CC:DD:EE:FF")
    }
    try {
      assertThat(phone.pairGlasses(null, projectRule.project)).isFalse()
      assertThat(lockService.isWizardOpen.value).isFalse()
      assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
      assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
    } finally {
      lockService.finishUnpair(glasses.id)
    }

    // 3. Also skip persistence if the phone itself enters unpairing while the wizard is open.
    phone.wizardProvider = { _, _, _, _, _ ->
      assertThat(lockService.tryStartUnpair(phone.id)).isTrue()
      GlassesPairingResult(glasses, phone, "AA:BB:CC:DD:EE:FF")
    }
    try {
      assertThat(phone.pairGlasses(null, projectRule.project)).isFalse()
      assertThat(lockService.isWizardOpen.value).isFalse()
      assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
      assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
    } finally {
      lockService.finishUnpair(phone.id)
    }
  }

  private suspend fun setupMultiPhonePairedAvds(startPhone1: Boolean): List<StudioLocalEmulatorDeviceHandle> {
    val avdRoot = avdManager.avdRoot
    val glassesIdStr = deviceId(avdRoot.resolve("fake_avd_3.avd").toString()).toString()
    val otherGlassesIdStr = deviceId(avdRoot.resolve("fake_avd_4.avd").toString()).toString()
    val compatTag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG
    val phone1Settings =
      mapOf(
        "${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to glassesIdStr,
        "${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}1" to "AA:BB:CC:DD:EE:FF",
        "${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}2" to otherGlassesIdStr,
        "${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}2" to "11:22:33:44:55:66",
      )
    val phone1Info = makeAvdInfo(avdRoot, 1, tag = compatTag, userSettings = phone1Settings)
    val phone2Info =
      makeAvdInfo(avdRoot, 2, tag = compatTag, userSettings = mapOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to glassesIdStr))
    val phone1Id = deviceId(phone1Info.dataFolderPath.toString()).toString()
    val glassesInfo =
      makeAvdInfo(
        avdRoot,
        3,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to phone1Id),
      )
    writeAndCreateAvds(avdManager, phone1Info, phone2Info, glassesInfo)
    if (startPhone1) avdManager.startAvd(phone1Info, QuickBoot)
    AvdManagerConnection.setConnectionFactory { _, _ -> mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true } }
    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 3 && (!startPhone1 || plugin.devices.value.any { it.state.isReady }) }
    val handles = (1..3).map { i -> plugin.devices.value.first { it.state.properties.title.endsWith("$i") } }
    yieldUntil { getPairedGlassesInfos(handles[1]).isNotEmpty() }
    return handles
  }

  @Test
  fun testUnpairGlasses_tier1AndTier2NonWritableFirstIni_cleansRemainingIniFilesAndThrows(): Unit = runBlockingWithTimeout {
    val (phone1, phone2, glasses) = setupMultiPhonePairedAvds(startPhone1 = false)
    val phone1Ini = (phone1.state.properties as LocalEmulatorProperties).avdPath.resolve("user-settings.ini").toFile()
    phone1Ini.setWritable(false)
    try {
      assertFailsWith<DeviceActionException> { glasses.unpairGlasses(null) }
      assertThat(hasIniKey(phone1, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isTrue()
      assertThat(hasIniKey(phone2, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
      assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
    } finally {
      phone1Ini.setWritable(true)
    }
  }

  @Test
  fun testUnpairGlasses_tier1AndTier2OnlineCompanion_isolatesTargetMacAndPreservesSiblingGlasses(): Unit = runBlockingWithTimeout {
    val (phone1, _, glasses) = setupMultiPhonePairedAvds(startPhone1 = true)
    val otherGlassesIdStr = deviceId(avdManager.avdRoot.resolve("fake_avd_4.avd").toString()).toString()
    val phone1Sel = phone1.selector()
    val pkg = "com.google.android.glasses.companion"
    val unpairTargetCmd = """am broadcast -a $pkg.UNPAIR --es address "AA:BB:CC:DD:EE:FF" -p $pkg"""
    session.deviceServices.configureShellCommand(phone1Sel, unpairTargetCmd, "")

    glasses.unpairGlasses(null)
    val unpairCmds = session.deviceServices.shellV2Requests.map { it.command }.filter { it.contains(".UNPAIR") }
    assertThat(unpairCmds).containsExactly(unpairTargetCmd)
    val phone1Remaining = Files.readAllLines((phone1.state.properties as LocalEmulatorProperties).avdPath.resolve("user-settings.ini"))
    assertThat(phone1Remaining.none { it.contains(glasses.id.toString()) }).isTrue()
    assertThat(phone1Remaining).contains("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1=$otherGlassesIdStr")
    assertThat(phone1Remaining).contains("${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}1=11:22:33:44:55:66")
  }

  @Test
  fun testGlassesWithPhoneOnlyPairing_enablesUnpairAndCascadesWipeAndDelete(): Unit = runBlockingWithTimeout {
    val avdRoot = avdManager.avdRoot
    val glassesIdStr = deviceId(avdRoot.resolve("fake_avd_2.avd").toString()).toString()
    val phoneInfo =
      makeAvdInfo(
        avdRoot,
        1,
        tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to glassesIdStr),
      )
    val glassesInfo = makeAvdInfo(avdRoot, 2, tag = SystemImageTags.AI_GLASSES_TAG)
    writeAndCreateAvds(avdManager, phoneInfo, glassesInfo)
    val mockConn =
      mock<AvdManagerConnection> {
        on { wipeUserData(any()) } doReturn true
        on { deleteAvd(any()) } doReturn true
      }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 2 }
    val phone = plugin.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD }
    val glasses = plugin.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES }

    // Asymmetric phone-only pairing enables isUnpairGlassesEnabled and cascades wipeData/delete with zero ADB broadcasts.
    for (isDelete in listOf(false, true)) {
      Files.write(
        phoneInfo.dataFolderPath.resolve("user-settings.ini"),
        listOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1=$glassesIdStr"),
      )
      avdManager.avds[0] = phoneInfo
      plugin.refreshDevices()
      yieldUntil { getPairedGlassesInfos(phone).isNotEmpty() }
      assertThat(glasses.state.properties.pairedPhoneId).isNull()
      yieldUntil { glasses.isUnpairGlassesEnabled.value }
      tracker.events.clear()
      if (isDelete) glasses.delete(null) else glasses.wipeData()
      assertThat(hasIniKey(phone, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.CASCADING_WIPE_INITIATED)
    }
    avdManager.avds[0] = phoneInfo.copy(userSettings = emptyMap())
    plugin.refreshDevices()
    yieldUntil { getPairedGlassesInfos(phone).isEmpty() }
    yieldUntil { !glasses.isUnpairGlassesEnabled.value }

    // Adding or removing a phone handle paired with these glasses updates isUnpairGlassesEnabled reactively.
    val secondPhoneInfo =
      makeAvdInfo(
        avdRoot,
        3,
        tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to glassesIdStr),
      )
    avdManager.createAvd(secondPhoneInfo)
    plugin.refreshDevices()
    yieldUntil { glasses.isUnpairGlassesEnabled.value }
    avdManager.avds.removeIf { it.name == secondPhoneInfo.name }
    plugin.refreshDevices()
    yieldUntil { !glasses.isUnpairGlassesEnabled.value }
    assertThat(session.deviceServices.shellV2Requests.map { it.command }.any { it.contains(".UNPAIR") || it.contains(".CHECK_BOND_STATE") })
      .isFalse()
  }

  @Test
  fun testPhoneWithGlassesOnlyPairing_cascadesWipeAndDeleteAndSkipsUnpairingGlasses(): Unit = runBlockingWithTimeout {
    val avdRoot = avdManager.avdRoot
    val phoneInfo = makeAvdInfo(avdRoot, 1, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
    val phoneIdStr = deviceId(phoneInfo.dataFolderPath.toString()).toString()
    val idleGlassesInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to phoneIdStr),
      )
    val unpairingGlassesInfo =
      makeAvdInfo(
        avdRoot,
        3,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to phoneIdStr),
      )
    writeAndCreateAvds(avdManager, phoneInfo, idleGlassesInfo, unpairingGlassesInfo)
    val mockConn =
      mock<AvdManagerConnection> {
        on { wipeUserData(any()) } doReturn true
        on { deleteAvd(any()) } doReturn true
      }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 3 }
    fun handleFor(info: AvdInfo) = plugin.devices.value.first { it.id == deviceId(info.dataFolderPath.toString()) }
    val phone = handleFor(phoneInfo)
    val idleGlasses = handleFor(idleGlassesInfo)
    val unpairingGlasses = handleFor(unpairingGlassesInfo)
    assertThat(getPairedGlassesInfos(phone)).isEmpty()
    assertThat(idleGlasses.state.properties.pairedPhoneId).isEqualTo(phone.id)
    assertThat(unpairingGlasses.state.properties.pairedPhoneId).isEqualTo(phone.id)

    val lockService = service<GlassesPairingLockService>()
    assertThat(lockService.tryStartUnpair(unpairingGlasses.id)).isTrue()
    try {
      for (isDelete in listOf(false, true)) {
        for (glassesInfo in listOf(idleGlassesInfo, unpairingGlassesInfo)) {
          Files.write(
            glassesInfo.dataFolderPath.resolve("user-settings.ini"),
            listOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1=$phoneIdStr"),
          )
        }
        tracker.events.clear()
        if (isDelete) phone.delete(null) else phone.wipeData()
        assertThat(hasIniKey(idleGlasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
        assertThat(hasIniKey(unpairingGlasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isTrue()
        assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.CASCADING_WIPE_INITIATED)
      }
    } finally {
      lockService.finishUnpair(unpairingGlasses.id)
    }
    verify(mockConn).wipeUserData(phoneInfo)
    verify(mockConn).deleteAvd(phoneInfo)
  }

  @Test
  fun testPhoneWithStalePairedGlasses_wipeAndDeletePreserveOtherPhonesPairing(): Unit = runBlockingWithTimeout {
    val avdRoot = avdManager.avdRoot
    val glassesIdStr = deviceId(avdRoot.resolve("fake_avd_3.avd").toString()).toString()
    val phoneAInfo =
      makeAvdInfo(
        avdRoot,
        1,
        tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to glassesIdStr),
      )
    val phoneBInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to glassesIdStr),
      )
    val phoneBIdStr = deviceId(phoneBInfo.dataFolderPath.toString()).toString()
    val glassesInfo =
      makeAvdInfo(
        avdRoot,
        3,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to phoneBIdStr),
      )
    writeAndCreateAvds(avdManager, phoneAInfo, phoneBInfo, glassesInfo)
    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 3 }
    fun handleFor(info: AvdInfo) = plugin.devices.value.first { it.id == deviceId(info.dataFolderPath.toString()) }
    val phoneA = handleFor(phoneAInfo)
    val phoneB = handleFor(phoneBInfo)
    val glasses = handleFor(glassesInfo)
    yieldUntil { getPairedGlassesInfos(phoneA).isNotEmpty() && glasses.state.properties.pairedPhoneId == phoneB.id }

    val phoneAIni = phoneAInfo.dataFolderPath.resolve("user-settings.ini")
    val glassesIni = glassesInfo.dataFolderPath.resolve("user-settings.ini")
    val expectedPhoneBEntry = "${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1=$phoneBIdStr"

    // Cover both glasses paired to phoneB in memory and the clobber race where glasses.stateFlow
    // still shows pairedPhoneId == null while phoneB's pairing is already persisted on disk.
    for (glassesPairedInMemory in listOf(true, false)) {
      if (!glassesPairedInMemory) {
        avdManager.avds[2] = glassesInfo.copy(userSettings = emptyMap())
        plugin.refreshDevices()
        yieldUntil { glasses.state.properties.pairedPhoneId == null }
      }
      val mockConn =
        mock<AvdManagerConnection> {
          on { wipeUserData(any()) } doReturn true
          on { deleteAvd(any()) } doReturn true
        }
      AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }

      Files.write(phoneAIni, listOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1=$glassesIdStr"))
      Files.write(glassesIni, listOf(expectedPhoneBEntry))
      phoneA.wipeData()
      assertThat(hasIniKey(phoneA, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isFalse()
      assertThat(Files.readAllLines(glassesIni)).contains(expectedPhoneBEntry)

      Files.write(phoneAIni, listOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1=$glassesIdStr"))
      Files.write(glassesIni, listOf(expectedPhoneBEntry))
      phoneA.delete(null)
      verify(mockConn).deleteAvd(phoneAInfo)
      assertThat(Files.readAllLines(glassesIni)).contains(expectedPhoneBEntry)
    }
  }

  @Test
  fun testPairedGlassesIds_extractsForwardAndReversePairingsAndIgnoresSelfReference() {
    val deviceA = deviceId("device-a")
    val deviceB = deviceId("device-b")
    val deviceC = deviceId("device-c")

    fun props(pairedPhoneId: DeviceId? = null, pairedGlassesInfos: List<PairedGlassesInfo> = emptyList()) = DeviceProperties.buildForTest {
      icon = EmptyIcon.DEFAULT
      this.pairedPhoneId = pairedPhoneId
      this.pairedGlassesInfos = pairedGlassesInfos
    }

    assertThat(StudioLocalEmulatorProvisionerPlugin.pairedGlassesIds(deviceA, props())).isEmpty()
    // Forward pairedPhoneId marks this device as paired even for a dangling or self-referencing ID.
    assertThat(StudioLocalEmulatorProvisionerPlugin.pairedGlassesIds(deviceA, props(pairedPhoneId = deviceB))).containsExactly(deviceA)
    assertThat(StudioLocalEmulatorProvisionerPlugin.pairedGlassesIds(deviceA, props(pairedPhoneId = deviceA))).containsExactly(deviceA)
    // Reverse pairedGlassesInfos collects all non-self glasses IDs and ignores corrupted self-references.
    assertThat(
        StudioLocalEmulatorProvisionerPlugin.pairedGlassesIds(
          deviceA,
          props(
            pairedGlassesInfos =
              listOf(
                PairedGlassesInfo(deviceA, "00:00:00:00:00:00"),
                PairedGlassesInfo(deviceB, "AA:BB:CC:DD:EE:FF"),
                PairedGlassesInfo(deviceC, null),
              )
          ),
        )
      )
      .containsExactly(deviceB, deviceC)
    // Combining both sides returns this device plus all non-self reverse-paired glasses IDs.
    assertThat(
        StudioLocalEmulatorProvisionerPlugin.pairedGlassesIds(
          deviceA,
          props(
            pairedPhoneId = deviceB,
            pairedGlassesInfos = listOf(PairedGlassesInfo(deviceA, null), PairedGlassesInfo(deviceC, "11:22:33:44:55:66")),
          ),
        )
      )
      .containsExactly(deviceA, deviceC)
  }

  @Test
  fun testUnpairGlasses_selfReferencingSettings_skipsSelfUnpairAndClearsOwnPairedPhone(): Unit = runBlockingWithTimeout {
    val avdRoot = avdManager.avdRoot
    val glassesIdStr = deviceId(avdRoot.resolve("fake_avd_1.avd").toString()).toString()
    val reverseOnlySelfIdStr = deviceId(avdRoot.resolve("fake_avd_2.avd").toString()).toString()
    val selfRefSettings =
      mapOf(
        "${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to glassesIdStr,
        "${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to glassesIdStr,
        "${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}1" to "AA:BB:CC:DD:EE:FF",
      )
    val glassesInfo = makeAvdInfo(avdRoot, 1, tag = SystemImageTags.AI_GLASSES_TAG, userSettings = selfRefSettings)
    val reverseOnlySelfInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to reverseOnlySelfIdStr),
      )
    writeAndCreateAvds(avdManager, glassesInfo, reverseOnlySelfInfo)
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 2 }
    val glasses = plugin.devices.value.first { it.state.properties.title.endsWith("1") }
    val reverseOnlySelfGlasses = plugin.devices.value.first { it.state.properties.title.endsWith("2") }
    yieldUntil { glasses.isUnpairGlassesEnabled.value }
    assertThat(plugin.pairedGlassesIdsFlow.value).containsExactly(glasses.id)
    assertThat(reverseOnlySelfGlasses.isUnpairGlassesEnabled.value).isFalse()

    glasses.unpairGlasses(null)

    assertThat(session.deviceServices.shellV2Requests.map { it.command }.any { it.contains(".UNPAIR") }).isFalse()
    assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)).isFalse()
    // pairedPhones() excludes glasses itself so removeGlassesFromPhones() does not target the glasses AVD.
    assertThat(hasIniKey(glasses, UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)).isTrue()
    assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.UNPAIR_SUCCESSFUL)
  }

  @Test
  fun testPairedGlassesIdsFlow_tracksPairingChangesAndDoesNotDropAcrossBootAndStop(): Unit = runBlockingWithTimeout {
    val avdRoot = avdManager.avdRoot
    val phone1Info = makeAvdInfo(avdRoot, 1, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
    val glassesInfo = makeAvdInfo(avdRoot, 2, tag = SystemImageTags.AI_GLASSES_TAG)
    val phone1IdStr = deviceId(phone1Info.dataFolderPath.toString()).toString()
    val glassesIdStr = deviceId(glassesInfo.dataFolderPath.toString()).toString()
    writeAndCreateAvds(avdManager, phone1Info, glassesInfo)
    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 2 }
    val phone1 = plugin.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD }
    val glasses = plugin.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES }
    assertThat(plugin.pairedGlassesIdsFlow.value).isEmpty()

    // Forward pairing on glasses enables membership in pairedGlassesIdsFlow; clearing removes it.
    val forwardGlassesInfo = glassesInfo.copy(userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to phone1IdStr))
    avdManager.avds[1] = forwardGlassesInfo
    plugin.refreshDevices()
    yieldUntil { plugin.pairedGlassesIdsFlow.value == setOf(glasses.id) }

    avdManager.avds[1] = glassesInfo
    plugin.refreshDevices()
    yieldUntil { plugin.pairedGlassesIdsFlow.value.isEmpty() }

    // Adding and removing a phone with reverse pairing updates pairedGlassesIdsFlow reactively.
    val secondPhoneInfo =
      makeAvdInfo(
        avdRoot,
        3,
        tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to glassesIdStr),
      )
    avdManager.createAvd(secondPhoneInfo)
    plugin.refreshDevices()
    yieldUntil { plugin.pairedGlassesIdsFlow.value == setOf(glasses.id) }

    avdManager.avds.removeIf { it.name == secondPhoneInfo.name }
    plugin.refreshDevices()
    yieldUntil { plugin.pairedGlassesIdsFlow.value.isEmpty() }

    // Booting and stopping both a paired phone (reverse entry) and paired glasses (forward entry)
    // must not emit a spurious drop on either side.
    val otherGlassesId = deviceId(avdRoot.resolve("fake_avd_4.avd").toString())
    val pairedPhone1Info =
      phone1Info.copy(
        userSettings =
          mapOf(
            "${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to otherGlassesId.toString(),
            "${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}1" to "AA:BB:CC:DD:EE:FF",
          )
      )
    avdManager.avds[0] = pairedPhone1Info
    avdManager.avds[1] = forwardGlassesInfo
    plugin.refreshDevices()
    val expectedPairedIds = setOf(glasses.id, otherGlassesId)
    yieldUntil { plugin.pairedGlassesIdsFlow.value == expectedPairedIds }

    val emissions = CopyOnWriteArrayList<Set<DeviceId>>()
    val collectorJob = launch(Dispatchers.Unconfined) { plugin.pairedGlassesIdsFlow.collect { emissions.add(it) } }
    try {
      avdManager.startAvd(pairedPhone1Info, QuickBoot)
      avdManager.startAvd(forwardGlassesInfo, QuickBoot)
      yieldUntil { phone1.state.isReady && glasses.state.isReady }

      avdManager.stopAvd(forwardGlassesInfo)
      avdManager.stopAvd(pairedPhone1Info)
      yieldUntil {
        phone1.state is Disconnected && !phone1.state.isTransitioning && glasses.state is Disconnected && !glasses.state.isTransitioning
      }

      // Clear each side one at a time, waiting for the collector to observe each transition.
      avdManager.avds[0] = phone1Info
      plugin.refreshDevices()
      yieldUntil { emissions.lastOrNull() == setOf(glasses.id) }

      avdManager.avds[1] = glassesInfo
      plugin.refreshDevices()
      yieldUntil { emissions.lastOrNull() == emptySet<DeviceId>() }
    } finally {
      collectorJob.cancelAndJoin()
    }
    assertThat(emissions).containsExactly(expectedPairedIds, setOf(glasses.id), emptySet<DeviceId>()).inOrder()
  }

  @Test
  fun testUnpairGlasses_tier3ConcurrentBondProbe_unpairsOnlyTrulyBondedAndRespectsOrder(): Unit = runBlockingWithTimeout {
    val steps = CopyOnWriteArrayList<String>()
    val probedSels = CopyOnWriteArrayList<String>()
    val avdRoot = avdManager.avdRoot
    // 1=TRULY_BONDED, 2=NOT_TRULY_BONDED, 3=hung1, 4=hung2, 5=incompatible, 6=offline, 7=IOException, 8=UNKNOWN, 9=glasses.
    val infos =
      (1..8).map { i ->
        if (i == 5) makeAvdInfo(avdRoot, i) else makeAvdInfo(avdRoot, i, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
      } + makeAvdInfo(avdRoot, 9, tag = SystemImageTags.AI_GLASSES_TAG)
    writeAndCreateAvds(avdManager, *infos.toTypedArray())
    infos.filterNot { it.name.endsWith("6") }.forEach { avdManager.startAvd(it, QuickBoot) }
    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 9 && plugin.devices.value.count { it.state.isReady } == 8 }

    fun handleFor(index: Int) = plugin.devices.value.first { it.state.properties.title.endsWith("$index") }
    fun selFor(index: Int) = handleFor(index).selector()
    val pkg = "com.google.android.glasses.companion"
    val checkCmd = """am broadcast -a $pkg.CHECK_BOND_STATE --es address "AA:BB:CC:DD:EE:FF" -p $pkg"""
    val unpairCmd = """am broadcast -a $pkg.UNPAIR --es address "AA:BB:CC:DD:EE:FF" -p $pkg"""

    session.deviceServices.configureShellCommand(selFor(9), "settings get secure bluetooth_address", "AA:BB:CC:DD:EE:FF\n")
    for ((idx, status) in listOf(1 to "TRULY_BONDED", 2 to "NOT_TRULY_BONDED", 8 to "UNKNOWN")) {
      session.deviceServices.configureShellCommand(selFor(idx), checkCmd, "Broadcast completed: result=-1, data=\"$status\"\n")
      session.deviceServices.configureShellCommand(selFor(idx), unpairCmd, "")
    }
    val hungSels = setOf(selFor(3).toString(), selFor(4).toString())
    val ioErrSel = selFor(7).toString()
    val inFlightHung = AtomicInteger(0)
    val bothHungConcurrent = CompletableDeferred<Unit>()
    val ioErrThrown = AtomicBoolean(false)
    onShellCommand = { dev, cmd ->
      val sel = dev.toString()
      if (cmd == checkCmd) {
        steps.add("probe")
        probedSels.add(sel)
        if (sel in hungSels) {
          if (inFlightHung.incrementAndGet() == 2) bothHungConcurrent.complete(Unit)
          try {
            awaitCancellation()
          } finally {
            inFlightHung.decrementAndGet()
          }
        }
        if (sel == ioErrSel) {
          ioErrThrown.set(true)
          throw IOException("transient adb glitch")
        }
      }
      if (cmd == unpairCmd) steps.add("unpair:$sel")
    }
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doAnswer { steps.add("wipe").let { true } } }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }

    val glasses = handleFor(9)
    glasses.setUnpairTimeoutsForTest(bondProbeTimeout = 100.milliseconds)
    val bondedSel = selFor(1).toString()
    glasses.unpairGlasses(null)

    assertThat(bothHungConcurrent.isCompleted).isTrue()
    assertThat(ioErrThrown.get()).isTrue()
    assertThat(probedSels).containsExactlyElementsIn(listOf(1, 2, 3, 4, 7, 8).map { selFor(it).toString() })
    assertThat(steps.first()).isEqualTo("probe")
    assertThat(steps.takeLast(2)).containsExactly("wipe", "unpair:$bondedSel").inOrder()
  }

  @Test
  fun testUnpairGlasses_tier3BondProbeCancelAndUnreadableMac(): Unit = runBlockingWithTimeout {
    val avdRoot = avdManager.avdRoot
    val phoneInfo = makeAvdInfo(avdRoot, 1, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
    val glassesInfo = makeAvdInfo(avdRoot, 2, tag = SystemImageTags.AI_GLASSES_TAG)
    writeAndCreateAvds(avdManager, phoneInfo, glassesInfo)
    avdManager.startAvd(phoneInfo, QuickBoot)
    avdManager.startAvd(glassesInfo, QuickBoot)
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 2 && plugin.devices.value.all { it.state.isReady } }
    val glasses = plugin.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES }
    val glassesSel = glasses.selector()
    session.deviceServices.configureShellCommand(glassesSel, "settings get secure bluetooth_address", "AA:BB:CC:DD:EE:FF\n")

    // Cancelling while CHECK_BOND_STATE is in flight aborts before deactivating or wiping the glasses AVD.
    val probeEntered = CompletableDeferred<Unit>()
    onShellCommand = { _, cmd ->
      if (cmd.contains(".CHECK_BOND_STATE")) {
        probeEntered.complete(Unit)
        try {
          awaitCancellation()
        } catch (_: CancellationException) {
          throw IOException("teardown error during cancel")
        }
      }
    }
    val cancelJob = launch { glasses.unpairGlasses(null) }
    probeEntered.await()
    yieldUntil { glasses.state.status == "Unpairing..." }
    cancelJob.cancel()
    cancelJob.join()
    verify(mockConn, never()).wipeUserData(any())
    yieldUntil { !glasses.state.isTransitioning }
    assertThat(glasses.state.isReady).isTrue()

    // Unreadable Bluetooth MAC skips CHECK_BOND_STATE completely and still wipes.
    session.deviceServices.shellV2Requests.clear()
    session.deviceServices.configureShellCommand(glassesSel, "settings get secure bluetooth_address", "null\n")
    onShellCommand = { _, _ -> }
    glasses.unpairGlasses(null)
    verify(mockConn).wipeUserData(any())
    assertThat(session.deviceServices.shellV2Requests.map { it.command }.any { it.contains(".CHECK_BOND_STATE") }).isFalse()
  }

  @Test
  fun testUnpairGlasses_tier3BondProbeForeignCancellation_logsWithoutThrowableAndProceeds(): Unit = runBlockingWithTimeout {
    val avdRoot = avdManager.avdRoot
    val phone1Info = makeAvdInfo(avdRoot, 1, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
    val phone2Info = makeAvdInfo(avdRoot, 2, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
    val glassesInfo = makeAvdInfo(avdRoot, 3, tag = SystemImageTags.AI_GLASSES_TAG)
    writeAndCreateAvds(avdManager, phone1Info, phone2Info, glassesInfo)
    avdManager.startAvd(phone1Info, QuickBoot)
    avdManager.startAvd(phone2Info, QuickBoot)
    avdManager.startAvd(glassesInfo, QuickBoot)
    val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
    AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }
    plugin.refreshDevices()
    yieldUntil { plugin.devices.value.size == 3 && plugin.devices.value.all { it.state.isReady } }
    val phone1 = plugin.devices.value.first { it.state.properties.title.endsWith("1") }
    val phone2 = plugin.devices.value.first { it.state.properties.title.endsWith("2") }
    val glasses = plugin.devices.value.first { it.state.properties.title.endsWith("3") }
    val pkg = "com.google.android.glasses.companion"
    val checkCmd = """am broadcast -a $pkg.CHECK_BOND_STATE --es address "AA:BB:CC:DD:EE:FF" -p $pkg"""
    val unpairCmd = """am broadcast -a $pkg.UNPAIR --es address "AA:BB:CC:DD:EE:FF" -p $pkg"""
    val phone1Sel = phone1.selector()
    val phone2Sel = phone2.selector()
    val glassesSel = glasses.selector()
    session.deviceServices.configureShellCommand(glassesSel, "settings get secure bluetooth_address", "AA:BB:CC:DD:EE:FF\n")
    session.deviceServices.configureShellCommand(phone2Sel, checkCmd, "Broadcast completed: result=-1, data=\"TRULY_BONDED\"\n")
    session.deviceServices.configureShellCommand(phone2Sel, unpairCmd, "")
    onShellCommand = { dev, cmd ->
      if (dev.toString() == phone1Sel.toString() && cmd == checkCmd) throw CancellationException("phone1 disconnected")
    }

    val warnings = assertNoControlFlowWarnThrowables { glasses.unpairGlasses(null) }
    assertThat(warnings.any { it.contains("Failed to probe bond state") && it.contains("phone1 disconnected") }).isTrue()
    verify(mockConn).wipeUserData(any())
    val unpairTargets = session.deviceServices.shellV2Requests.filter { it.command == unpairCmd }.map { it.deviceSelector }
    assertThat(unpairTargets).containsExactly(phone2Sel.toString())
    assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.UNPAIR_SUCCESSFUL)
  }

  private fun hasIniKey(handle: StudioLocalEmulatorDeviceHandle, prefix: String): Boolean {
    val settingsFile = (handle.state.properties as LocalEmulatorProperties).avdPath.resolve("user-settings.ini")
    return Files.exists(settingsFile) && Files.readAllLines(settingsFile).any { it.startsWith(prefix) }
  }

  private fun writeAndCreateAvds(mgr: FakeAvdManager, vararg infos: AvdInfo) {
    for (info in infos) {
      Files.createDirectories(info.dataFolderPath)
      Files.write(info.dataFolderPath.resolve("user-settings.ini"), info.userSettings.map { "${it.key}=${it.value}" })
      mgr.createAvd(info)
    }
  }

  private fun createPairedAvdFiles(avdRoot: Path, includePhoneMac: Boolean): Pair<AvdInfo, AvdInfo> {
    val glassesIdStr = deviceId(avdRoot.resolve("fake_avd_2.avd").toString()).toString()
    val phoneSettings = buildMap {
      put("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1", glassesIdStr)
      if (includePhoneMac) put("${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}1", "AA:BB:CC:DD:EE:FF")
    }
    val phoneInfo = makeAvdInfo(avdRoot, 1, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG, userSettings = phoneSettings)
    val glassesInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to deviceId(phoneInfo.dataFolderPath.toString()).toString()),
      )
    for (info in listOf(phoneInfo, glassesInfo)) {
      Files.createDirectories(info.dataFolderPath)
      Files.write(info.dataFolderPath.resolve("user-settings.ini"), info.userSettings.map { "${it.key}=${it.value}" })
    }
    return phoneInfo to glassesInfo
  }

  private suspend fun setupPairedAvds(
    includePhoneMac: Boolean,
    startGlasses: Boolean,
    fastTimeouts: Boolean = false,
  ): Pair<StudioLocalEmulatorDeviceHandle, StudioLocalEmulatorDeviceHandle> {
    val (phoneInfo, glassesInfo) = createPairedAvdFiles(avdManager.avdRoot, includePhoneMac)
    writeAndCreateAvds(avdManager, phoneInfo, glassesInfo)
    avdManager.startAvd(phoneInfo, QuickBoot)
    if (startGlasses) avdManager.startAvd(glassesInfo, QuickBoot)
    plugin.refreshDevices()
    yieldUntil {
      plugin.devices.value.size == 2 &&
        plugin.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD }.state.isReady &&
        (!startGlasses || plugin.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES }.state.isReady)
    }
    val phone = plugin.devices.value.first { it.state.properties.deviceType == DeviceType.HANDHELD }
    val glasses = plugin.devices.value.first { it.state.properties.deviceType == DeviceType.AI_GLASSES }
    if (fastTimeouts) {
      glasses.setUnpairTimeoutsForTest(bondProbeTimeout = 50.milliseconds, phoneUnpairTimeout = 50.milliseconds)
    }
    val unpairCmd =
      """am broadcast -a com.google.android.glasses.companion.UNPAIR --es address "AA:BB:CC:DD:EE:FF" -p com.google.android.glasses.companion"""
    session.deviceServices.configureShellCommand(phone.selector(), unpairCmd, "")
    if (startGlasses) {
      session.deviceServices.configureShellCommand(glasses.selector(), "settings get secure bluetooth_address", "AA:BB:CC:DD:EE:FF\n")
    }
    return phone to glasses
  }

  private fun DeviceHandle.selector(): DeviceSelector = DeviceSelector.fromSerialNumber(checkNotNull(state.connectedDevice).serialNumber)

  private inline fun assertNoControlFlowWarnThrowables(block: () -> Any?): List<String> {
    val warnings = CopyOnWriteArrayList<String>()
    val controlFlowWarnings = CopyOnWriteArrayList<Pair<String, Throwable>>()
    val processor =
      object : LoggedErrorProcessor() {
        override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
          if (category.removePrefix("#").startsWith("com.android.tools.idea.avd.")) {
            warnings.add(message)
            if (t is CancellationException || t is ControlFlowException) {
              controlFlowWarnings.add(message to t)
            }
          }
          return super.processWarn(category, message, t)
        }
      }
    val outcome = LoggedErrorProcessor.executeWith(processor).use { runCatching { block() } }
    assertWithMessage("Unexpected control-flow throwable passed to logger.warn").that(controlFlowWarnings).isEmpty()
    outcome.getOrThrow()
    return warnings
  }
}

private class SuspendingAdbSession(
  private val delegate: FakeAdbSession,
  private val onShellCommand: suspend (DeviceSelector, String) -> Unit,
) : AdbSession by delegate {
  override val cache: CoroutineScopeCache = CoroutineScopeCache.create(delegate.scope, "suspending-session")
  override val deviceServices: AdbDeviceServices =
    object : AdbDeviceServices by delegate.deviceServices {
      override val session: AdbSession
        get() = this@SuspendingAdbSession

      override fun <T> shellV2(
        device: DeviceSelector,
        command: String,
        s: ShellV2Collector<T>,
        o: ShellOptions?,
        i: AdbInputChannel?,
        w: Flow<ShellWindowSize>?,
        t: JavaDuration,
        b: Int,
      ): Flow<T> = flow {
        onShellCommand(device, command)
        emitAll(delegate.deviceServices.shellV2(device, command, s, o, i, w, t, b))
      }
    }

  override fun close() = cache.close()
}

private class UnpairUsageTracker : UsageTrackerWriter() {
  val events = CopyOnWriteArrayList<GlassesPairingEvent.EventKind>()

  override fun logDetails(logEvent: ClientAnalytics.LogEvent.Builder) {}

  override fun processEvent(studioEvent: AndroidStudioEvent.Builder): Builder {
    if (studioEvent.kind == AndroidStudioEvent.EventKind.GLASSES_PAIRING_EVENT) events.add(studioEvent.glassesPairingEvent.kind)
    return studioEvent
  }

  override fun close() {}

  override fun flush() {}
}

private class NullAvdScanner(coroutineScope: CoroutineScope) : AbstractAvdScanner(coroutineScope) {
  override fun scanAvds(): List<AvdInfo> = emptyList()

  override fun logError(message: String, exception: Throwable) = throw exception
}
