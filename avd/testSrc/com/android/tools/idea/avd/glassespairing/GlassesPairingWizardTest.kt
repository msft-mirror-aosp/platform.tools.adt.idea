/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.avd.glassespairing

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.android.adblib.ConnectedDevice
import com.android.adblib.DeviceInfo
import com.android.adblib.DeviceList
import com.android.adblib.DeviceSelector
import com.android.adblib.DeviceState as AdbDeviceState
import com.android.adblib.connectedDevicesTracker
import com.android.adblib.serialNumber
import com.android.adblib.testing.FakeAdbSession
import com.android.adblib.testingutils.CoroutineTestUtils.runBlockingWithTimeout
import com.android.adblib.testingutils.CoroutineTestUtils.yieldUntil
import com.android.adblib.tools.aiglasses.AiGlassesPairing
import com.android.adblib.utils.createChildScope
import com.android.adblib.waitForDevice
import com.android.sdklib.AndroidTargetHash
import com.android.sdklib.AndroidVersion
import com.android.sdklib.SystemImageTags
import com.android.sdklib.deviceprovisioner.AbstractAvdScanner
import com.android.sdklib.deviceprovisioner.ActivationAction
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceProperties
import com.android.sdklib.deviceprovisioner.DeviceProvisioner
import com.android.sdklib.deviceprovisioner.DeviceState
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.sdklib.deviceprovisioner.EmptyIcon
import com.android.sdklib.deviceprovisioner.FakeAvdManager
import com.android.sdklib.deviceprovisioner.FakeAvdScanner
import com.android.sdklib.deviceprovisioner.LocalEmulatorDeviceHandle
import com.android.sdklib.deviceprovisioner.LocalEmulatorProperties
import com.android.sdklib.deviceprovisioner.LocalEmulatorProvisionerPlugin
import com.android.sdklib.deviceprovisioner.PairedGlassesInfo
import com.android.sdklib.deviceprovisioner.makeAvdInfo
import com.android.sdklib.deviceprovisioner.testContext
import com.android.sdklib.deviceprovisioner.testing.FakeDeviceProvisionerPlugin
import com.android.sdklib.internal.avd.AvdInfo
import com.android.sdklib.internal.avd.ConfigKey
import com.android.sdklib.internal.avd.QuickBoot
import com.android.sdklib.internal.avd.UserSettingsKey
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.adtui.compose.TestComposeWizard
import com.android.tools.adtui.compose.utils.StudioComposeTestRule.Companion.createStudioComposeTestRule
import com.android.tools.analytics.UsageTracker
import com.android.tools.analytics.UsageTrackerWriter
import com.android.tools.idea.avd.AvdBundle
import com.android.tools.idea.avd.LocalEmulatorProvisionerFactory
import com.android.tools.idea.avd.StudioLocalEmulatorDeviceHandle
import com.android.tools.idea.avd.StudioLocalEmulatorProvisionerPlugin
import com.android.tools.idea.avd.glassespairing.LaunchState.Booting
import com.android.tools.idea.avd.glassespairing.LaunchState.Launching
import com.android.tools.idea.avd.glassespairing.LaunchState.Ready
import com.android.tools.idea.avdmanager.AvdManagerConnection
import com.android.tools.idea.deviceprovisioner.GlassesInteractivePairableDeviceHandle
import com.android.tools.idea.sdk.AndroidSdks
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.protobuf.Message.Builder
import com.google.wireless.android.play.playlog.proto.ClientAnalytics
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.GlassesPairingEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.TemporaryDirectory
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.measureTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class GlassesPairingWizardTest {
  @get:Rule val temporaryDirectoryRule = TemporaryDirectory()
  @get:Rule val composeTestRule = createStudioComposeTestRule()
  @get:Rule val applicationRule = ApplicationRule()
  @get:Rule val disposableRule = DisposableRule()

  /** [GlassesPairingWizard.showCore] is @UiThread and production calls it on the EDT, so run the test body there. */
  private fun runTestOnEdt(testBody: suspend TestScope.() -> Unit) = runInEdtAndWait { runTest(testBody = testBody) }

  @Before
  fun setUp() {
    AiGlassesPairing.setDelaysForTest(
      foregroundDelay = Duration.ZERO,
      pairingCommandDelay = Duration.ZERO,
      pollingInterval = Duration.ZERO,
      pollingTimeout = 5.seconds,
    )
  }

  @After
  fun tearDown() {
    AiGlassesPairing.setDelaysForTest()
    GlassesPairingWizard.resetForTesting()
  }

  @Test
  fun testGlassesPairingWizard() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val mediumPhone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p0",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Medium Phone"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = true,
            isReady = false,
            status = "Online",
          ),
        )
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 9"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = true,
            isReady = false,
            status = "Online",
          ),
        )
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = true,
            isReady = false,
            status = "Online",
          ),
        )
      val devicesFlow = MutableStateFlow(listOf(mediumPhone, phone, glasses))

      val pairingFlow = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            assertThat(g).isSameAs(glasses)
            assertThat(p).isSameAs(phone)
            return pairingFlow
          }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      composeTestRule.onNodeWithText("Select a phone to pair").assertIsDisplayed()
      assertThat(glassesWizard.phoneHandle).isEqualTo(mediumPhone)
      composeTestRule.onNodeWithText("Next").assertIsEnabled()
      assertThat(tracker.events).doesNotContain(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()

      // Verify selection event
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)
      assertThat(glassesWizard.phoneHandle).isEqualTo(phone)
      assertThat(glassesWizard.glassesHandle).isEqualTo(glasses)

      composeTestRule.onNodeWithText("Next").performClick()

      // Verify initiated event
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.PAIRING_INITIATED)

      pairingFlow.value = PairingState.Launching("Pixel 9", Booting, "Audio glasses", Booting)

      composeTestRule.onNodeWithText("Starting Pixel 9 and Audio glasses...").assertIsDisplayed()
      composeTestRule.onNodeWithText("Booting Audio glasses system image...").assertIsDisplayed()

      pairingFlow.value = PairingState.Pairing("Initiating pairing with Pixel 9 and Audio glasses...")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Establishing pairing...").assertIsDisplayed()
      composeTestRule.onNodeWithText("Initiating pairing with Pixel 9 and Audio glasses...").assertIsDisplayed()

      pairingFlow.value = PairingState.AwaitingAuthorization("Pixel 9")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Accept Companion app Permissions on Pixel 9").assertIsDisplayed()
      composeTestRule.onNodeWithText("Grant Companion app permissions on Google Pixel 9 to continue...").assertIsDisplayed()

      pairingFlow.value = PairingState.GlassesCoreConnecting("Pixel 9")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Accept XR Services Permissions on Pixel 9").assertIsDisplayed()
      composeTestRule.onNodeWithText("Allow XR Services permissions on Google Pixel 9 to complete pairing").assertIsDisplayed()

      pairingFlow.value = PairingState.GlassesCoreConnected("Pixel 9")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Finishing pairing with Pixel 9...").assertIsDisplayed()

      pairingFlow.value = PairingState.Complete("Pixel 9", "Audio glasses")

      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Successfully paired Pixel 9 with Audio glasses").assertIsDisplayed()

      // Verify success event
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.SHOW_SUCCESSFUL_PAIRING)

      composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Finish").assertIsEnabled().performClick()

      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testLaunchAvds(): Unit = runTest {
    val glasses = TestDeviceHandle(this@runTest, "G", activationDelay = 8.seconds, bootDelay = 5.seconds)
    val phone = TestDeviceHandle(this@runTest, "P", activationDelay = 8.seconds, bootDelay = 5.seconds)

    val states = launchGlassesAndPhone(glasses, phone).toList()

    assertThat(states)
      .containsExactly(
        createLaunchingState(phone = Launching, glasses = Launching),
        createLaunchingState(phone = Booting, glasses = Booting),
        createLaunchingState(phone = Ready, glasses = Ready),
      )
      .inOrder()
  }

  @OptIn(ExperimentalTime::class)
  @Test
  fun testLaunchAvds_glassesAlreadyRunning(): Unit = runTest {
    val glasses = TestDeviceHandle(this@runTest, "G", activationDelay = 0.seconds)
    val phone = TestDeviceHandle(this@runTest, "P", activationDelay = 4.seconds, bootDelay = 4.seconds)

    glasses.activationAction!!.activate()

    val duration = testTimeSource.measureTime {
      val states = launchGlassesAndPhone(glasses, phone).toList()

      assertThat(states)
        .containsExactly(
          createLaunchingState(phone = Launching, glasses = Ready),
          createLaunchingState(phone = Booting, glasses = Ready),
          createLaunchingState(phone = Ready, glasses = Ready),
        )
        .inOrder()
    }

    assertThat(duration).isLessThan(9.seconds)
  }

  @OptIn(ExperimentalTime::class)
  @Test
  fun testPairingTimeout() = runTest {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Audio glasses"
              deviceType = DeviceType.AI_GLASSES
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val devicesFlow = MutableStateFlow(listOf(phone, glasses))

      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> =
            flow {
              delay(Long.MAX_VALUE)
            }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      // Disable auto advance so we can control it explicitly
      composeTestRule.mainClock.autoAdvance = false

      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()

      // Give it time to start the flow
      composeTestRule.mainClock.advanceTimeBy(1000)
      testScheduler.advanceTimeBy(1000)

      // Now advance by 15 minutes to trigger the timeout
      testScheduler.advanceTimeBy(15.minutes.inWholeMilliseconds + 1000)
      composeTestRule.mainClock.advanceTimeBy(15.minutes.inWholeMilliseconds + 1000)
      composeTestRule.mainClock.advanceTimeByFrame()

      composeTestRule.onNodeWithText("Pairing timed out").assertIsDisplayed()
      composeTestRule.onNodeWithText("The pairing process timed out.").assertIsDisplayed()

      composeTestRule.onNodeWithText("Cancel").performClick()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testPairingErrors() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Audio glasses"
              deviceType = DeviceType.AI_GLASSES
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val devicesFlow = MutableStateFlow(listOf(phone, glasses))

      val pairingFlow = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            return pairingFlow
          }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      // Select device and start
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()

      // 1. Test UI_CDM_ASSOCIATION_FAILED
      pairingFlow.value =
        PairingState.Error(
          heading = "Error pairing Audio glasses",
          detailText = "Failed to create companion device association between Pixel 9 and Audio glasses.",
        )
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Error pairing Audio glasses").assertIsDisplayed()
      composeTestRule.onNodeWithText("Failed to create companion device association between Pixel 9 and Audio glasses.").assertIsDisplayed()
      tracker.events.clear()

      // 2. Test WORKER_GLASSES_CORE_CONNECTION_FAILED
      pairingFlow.value =
        PairingState.Error(
          heading = "Error pairing Audio glasses",
          detailText = "Failed to connect Audio glasses to XR Services on Pixel 9. Please make sure to accept all permissions on Pixel 9.",
        )
      composeTestRule.waitForIdle()
      composeTestRule
        .onNodeWithText("Failed to connect Audio glasses to XR Services on Pixel 9. Please make sure to accept all permissions on Pixel 9.")
        .assertIsDisplayed()
      tracker.events.clear()

      // 3. Test WORKER_BOND_FAILED
      pairingFlow.value =
        PairingState.Error(
          heading = "Error pairing Audio glasses",
          detailText = "Failed to create a Bluetooth bond between Pixel 9 and Audio glasses.",
        )
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Failed to create a Bluetooth bond between Pixel 9 and Audio glasses.").assertIsDisplayed()
      composeTestRule.onNodeWithText("Unpair and Retry").assertDoesNotExist()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()

      // Already paired, but the glasses handle is a plain DeviceHandle, so no Unpair and Retry shortcut is offered
      pairingFlow.value =
        PairingState.Error(
          heading = "Audio glasses is already paired",
          detailText = "Wipe data on Audio glasses to pair a new phone device.",
          offerUnpairAndRetry = true,
        )
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Audio glasses is already paired").assertIsDisplayed()
      composeTestRule.onNodeWithText("Unpair and Retry").assertDoesNotExist()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()

      composeTestRule.onNodeWithText("Cancel").performClick()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun testPairPage_alreadyPairedError_unpairsGlassesAndRetries() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val events = CopyOnWriteArrayList<String>()
      val unpairGate = CompletableDeferred<Unit>()
      val glasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g1",
            coroutineScope,
            DeviceState.Disconnected(
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
              }
            ),
          )
        ) {
          events.add("unpair started")
          unpairGate.await()
          events.add("unpaired")
        }
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, glasses))

      // A fresh flow per pair() call so the retry is observable through distinctUntilChanged, as in production.
      val pairingFlows = CopyOnWriteArrayList<MutableStateFlow<PairingState>>()
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            assertThat(g).isSameAs(glasses)
            assertThat(p).isSameAs(phone)
            events.add("pair")
            return MutableStateFlow<PairingState>(PairingState.NotStarted).also { pairingFlows.add(it) }
          }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntil(10_000) { pairingFlows.size == 1 }

      // Other errors never offer the shortcut, even though these glasses support unpairing.
      pairingFlows[0].value = PairingState.Error("Pixel 9 does not have support for Intelligent Eyewear.")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Pixel 9 does not have support for Intelligent Eyewear.").assertIsDisplayed()
      composeTestRule.onNodeWithText("Unpair and Retry").assertDoesNotExist()

      pairingFlows[0].value =
        PairingState.Error(
          heading = "Audio glasses is already paired",
          detailText = "Wipe data on Audio glasses to pair a new phone device.",
          offerUnpairAndRetry = true,
        )
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Audio glasses is already paired").assertIsDisplayed()
      composeTestRule.onNodeWithText("Wipe data on Audio glasses to pair a new phone device.").assertIsDisplayed()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Previous").assertIsEnabled()
      composeTestRule.onNodeWithText("Unpair and Retry").assertIsDisplayed().performClick()

      composeTestRule.waitUntilAtLeastOneExists(hasText("Unpairing..."), 10_000)
      composeTestRule.onNodeWithText("Unpair and Retry").assertDoesNotExist()
      composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
      assertThat(pairingFlows).hasSize(1)

      unpairGate.complete(Unit)
      // Wait for the second attempt's first state on the page before asserting counters.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Preparing", substring = true), 10_000)
      assertThat(pairingFlows).hasSize(2)
      assertThat(events).containsExactly("pair", "unpair started", "unpaired", "pair").inOrder()
      assertThat(tracker.events.count { it == GlassesPairingEvent.EventKind.PAIRING_INITIATED }).isEqualTo(2)
      composeTestRule.onNodeWithText("Unpairing...").assertDoesNotExist()
      composeTestRule.onNodeWithText("Unpair and Retry").assertDoesNotExist()
      composeTestRule.onNodeWithText("Previous").assertIsEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()

      pairingFlows[1].value = PairingState.Complete("Pixel 9", "Audio glasses")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Successfully paired Pixel 9 with Audio glasses").assertIsDisplayed()
      composeTestRule.onNodeWithText("Finish").assertIsEnabled().performClick()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun testPairPage_alreadyPairedError_unpairFailureKeepsErrorPage() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val events = CopyOnWriteArrayList<String>()
      val glasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g1",
            coroutineScope,
            DeviceState.Disconnected(
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
              }
            ),
          )
        ) {
          events.add("unpair")
          throw IOException("adb connection lost")
        }
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, glasses))

      val pairingFlow = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            events.add("pair")
            return pairingFlow
          }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntil(10_000) { "pair" in events }

      pairingFlow.value =
        PairingState.Error(
          heading = "Audio glasses is already paired",
          detailText = "Wipe data on Audio glasses to pair a new phone device.",
          offerUnpairAndRetry = true,
        )
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Unpair and Retry").assertIsDisplayed().performClick()

      // The failure is logged and shown as an error that offers the retry again; pairing is not started again.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Failed to unpair Google Audio glasses"), 10_000)
      composeTestRule.onNodeWithText("Google Audio glasses may already be wiped. See idea.log for details.").assertIsDisplayed()
      composeTestRule.onNodeWithText("Unpair and Retry").assertIsDisplayed()
      assertThat(events).containsExactly("pair", "unpair").inOrder()
      assertThat(tracker.events.count { it == GlassesPairingEvent.EventKind.PAIRING_INITIATED }).isEqualTo(2)
      composeTestRule.onNodeWithText("Unpairing...").assertDoesNotExist()
      composeTestRule.onNodeWithText("Previous").assertIsEnabled()

      composeTestRule.onNodeWithText("Cancel").performClick()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testPairGlassesToPhone_alreadyPaired_offersUnpairAndRetry() = runBlockingWithTimeout {
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)
    val adbSession = FakeAdbSession()
    try {
      val (glasses, phone) = connectPairingDevices(adbSession, glassesBluetoothAddress = "$GLASSES_MAC\n")
      val glassesSelector = DeviceSelector.fromSerialNumber(GLASSES_SERIAL)
      adbSession.deviceServices.configureShellCommand(
        glassesSelector,
        "dumpsys bluetooth_manager | grep 'Bonded devices:'",
        "Bonded devices: 1\n",
      )

      var retrievedMac: String? = null
      val states = pairGlassesToPhone(glasses, phone, launchFlow = { emptyFlow() }, onMacRetrieved = { retrievedMac = it }).toList()

      assertThat(retrievedMac).isNull()
      assertThat(states)
        .containsExactly(
          PairingState.Error(
            heading = "Google Audio glasses is already paired",
            detailText = "Wipe data on Google Audio glasses to pair a new phone device.",
            offerUnpairAndRetry = true,
          )
        )
      assertThat(tracker.events)
        .containsExactly(
          GlassesPairingEvent.EventKind.PAIRING_LAUNCH_STARTED,
          GlassesPairingEvent.EventKind.PAIRING_ERROR_ALREADY_PAIRED,
        )
        .inOrder()
      assertThat(adbSession.shellCommandsSentTo(GLASSES_SERIAL))
        .containsExactly(
          "cmd location set-location-enabled true",
          "cmd bluetooth_manager enable",
          "cmd bluetooth_manager wait-for-state:STATE_ON",
          "dumpsys bluetooth_manager | grep 'Bonded devices:'",
        )
        .inOrder()
      assertThat(adbSession.shellCommandsSentTo(PHONE_SERIAL)).isEmpty()
      val pairedProps = makePickerPhone(adbSession.scope, "p1", "Pixel 9", true, listOf(glasses.id)).state.properties
      (phone as FakeDeviceProvisionerPlugin.FakeDeviceHandle).stateFlow.value =
        DeviceState.Connected(pairedProps, false, true, "Connected", checkNotNull(phone.state.connectedDevice))
      val glassesDev = checkNotNull(glasses.state.connectedDevice)
      (glasses as FakeDeviceProvisionerPlugin.FakeDeviceHandle).stateFlow.value =
        DeviceState.Connected(makeGlassesState(DeviceId("Test", false, "other")).properties, false, true, "Connected", glassesDev)
      assertThat(pairGlassesToPhone(glasses, phone, { emptyFlow() }, {}).toList().last()).isEqualTo(states.single())
      glasses.stateFlow.value = DeviceState.Connected(makeGlassesState().properties, false, true, "Connected", glassesDev)
      assertThat(pairGlassesToPhone(glasses, phone, { emptyFlow() }, {}).toList().last())
        .isEqualTo(PairingState.Complete("Google Pixel 9", "Google Audio glasses"))
    } finally {
      adbSession.closeAndJoin()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testShowEnforcesSingleInstance() = runTestOnEdt {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val devicesFlow = MutableStateFlow(emptyList<DeviceHandle>())
    val glasses =
      FakeDeviceProvisionerPlugin.FakeDeviceHandle(
        "g1",
        coroutineScope,
        DeviceState.Disconnected(
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Audio glasses"
            deviceType = DeviceType.AI_GLASSES
            androidVersion = AndroidVersion(36, 1)
          }
        ),
      )

    val controller1 = TestWizardController()
    val controller2 = TestWizardController()
    val controllers = mutableListOf(controller1, controller2)

    val job1 = launch { GlassesPairingWizard.showCore(null, null, devicesFlow, glasses) { _, _, _, _, _, _ -> controllers.removeAt(0) } }

    // Wait for first wizard to be active
    yieldUntil { controller1.showCalled }
    assertThat(controller1.showCalled).isTrue()

    // Try to show again for same glasses
    val result2 = GlassesPairingWizard.showCore(null, null, devicesFlow, glasses) { _, _, _, _, _, _ -> controllers.removeAt(0) }

    assertThat(result2).isNull()
    assertThat(controller2.showCalled).isFalse()

    // Close first wizard
    controller1.close(false)
    job1.join()
  }

  @Test
  fun testShowRejectsMultipleDevices() = runTestOnEdt {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val devicesFlow = MutableStateFlow(emptyList<DeviceHandle>())
    val glasses1 =
      FakeDeviceProvisionerPlugin.FakeDeviceHandle(
        "g1",
        coroutineScope,
        DeviceState.Disconnected(
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Audio glasses 1"
            deviceType = DeviceType.AI_GLASSES
            androidVersion = AndroidVersion(36, 1)
          }
        ),
      )
    val glasses2 =
      FakeDeviceProvisionerPlugin.FakeDeviceHandle(
        "g2",
        coroutineScope,
        DeviceState.Disconnected(
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Audio glasses 2"
            deviceType = DeviceType.AI_GLASSES
            androidVersion = AndroidVersion(36, 1)
          }
        ),
      )

    val controller1 = TestWizardController()
    val controller2 = TestWizardController()
    val controllers = mutableListOf(controller1, controller2)

    val job1 = launch { GlassesPairingWizard.showCore(null, null, devicesFlow, glasses1) { _, _, _, _, _, _ -> controllers.removeAt(0) } }

    yieldUntil { controller1.showCalled }
    assertThat(controller1.showCalled).isTrue()

    // Second launch should return null immediately
    val result2 = GlassesPairingWizard.showCore(null, null, devicesFlow, glasses2) { _, _, _, _, _, _ -> controllers.removeAt(0) }

    assertThat(result2).isNull()
    assertThat(controller2.showCalled).isFalse()

    controller1.close(false)
    job1.join()
  }

  @Test
  fun testIsAnyWizardOpen() = runTestOnEdt {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val devicesFlow = MutableStateFlow(emptyList<DeviceHandle>())
    val glasses =
      FakeDeviceProvisionerPlugin.FakeDeviceHandle(
        "g1",
        coroutineScope,
        DeviceState.Disconnected(
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Audio glasses"
            deviceType = DeviceType.AI_GLASSES
            androidVersion = AndroidVersion(36, 1)
          }
        ),
      )

    val controller = TestWizardController()
    val controllers = mutableListOf(controller)
    val lockService = ApplicationManager.getApplication().getService(GlassesPairingLockService::class.java)

    assertThat(lockService.isWizardOpen.value).isFalse()

    val job = launch { GlassesPairingWizard.showCore(null, null, devicesFlow, glasses) { _, _, _, _, _, _ -> controllers.removeAt(0) } }

    yieldUntil { lockService.isWizardOpen.value }
    assertThat(lockService.isWizardOpen.value).isTrue()

    controller.close(false)
    job.join()

    assertThat(lockService.isWizardOpen.value).isFalse()
  }

  @Test
  fun testCreateDeviceButton() = runTest {
    val wizardScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    val avdRoot = temporaryDirectoryRule.newPath()
    try {
      val phoneAvd =
        AvdInfo(
          iniFile = avdRoot.resolve("Pixel_9.ini"),
          dataFolderPath = avdRoot.resolve("Pixel_9.avd"),
          systemImage = null,
          properties =
            mapOf(ConfigKey.DISPLAY_NAME to "Pixel 9", ConfigKey.TARGET to AndroidTargetHash.getPlatformHashString(AndroidVersion(36))),
        )

      val phoneProps =
        LocalEmulatorProperties.build(phoneAvd) {
          icon = EmptyIcon.DEFAULT
          isAiGlassesCompatible = true
        }

      val phone = FakeDeviceProvisionerPlugin.FakeDeviceHandle("p1", this, DeviceState.Disconnected(phoneProps))
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          wizardScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Audio glasses"
              deviceType = DeviceType.AI_GLASSES
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val devicesFlow = MutableStateFlow(listOf(phone, glasses))

      val newAvd =
        AvdInfo(
          iniFile = avdRoot.resolve("New_Phone.ini"),
          dataFolderPath = avdRoot.resolve("New_Phone.avd"),
          systemImage = null,
          properties =
            mapOf(ConfigKey.DISPLAY_NAME to "New Phone", ConfigKey.TARGET to AndroidTargetHash.getPlatformHashString(AndroidVersion(36))),
        )

      val newPhoneProps =
        LocalEmulatorProperties.build(newAvd) {
          icon = EmptyIcon.DEFAULT
          isAiGlassesCompatible = true
        }

      val newPhone = FakeDeviceProvisionerPlugin.FakeDeviceHandle("New_Phone", this, DeviceState.Disconnected(newPhoneProps))

      val addDeviceDialog = AddDeviceDialog { _, _, _, _ ->
        // Update devicesFlow when dialog "finishes"
        devicesFlow.value = listOf(phone, glasses, newPhone)
        newAvd
      }

      val glassesWizard =
        GlassesPairingWizard(
          null,
          wizardScope,
          devicesFlow,
          glasses,
          addDeviceDialog = addDeviceDialog,
          avdScanner = { mock<AbstractAvdScanner>() },
        )
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      composeTestRule.onNodeWithText("Create a new compatible device").performClick()

      // The onClick handler is running in 'coroutineScope' (which is 'this').
      // Since it's StandardTestDispatcher, it needs help to progress.
      composeTestRule.waitUntil(10000) {
        testScheduler.runCurrent()
        try {
          composeTestRule.onNodeWithText("New Phone").assertIsDisplayed()
          composeTestRule.onNodeWithText("Next").assertIsEnabled()
          assertThat(glassesWizard.phoneHandle).isEqualTo(newPhone)
          true
        } catch (e: AssertionError) {
          false
        }
      }
      assertThat(tracker.events).doesNotContain(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)
    } finally {
      wizardScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testSelectGlassesPage_greysOutAlreadyPairedGlasses() = runTest {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 9"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )

      val pairedGlasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g1",
            coroutineScope,
            DeviceState.Connected(
              properties =
                DeviceProperties.buildForTest {
                  icon = EmptyIcon.DEFAULT
                  manufacturer = "Google"
                  model = "Paired Glasses"
                  deviceType = DeviceType.AI_GLASSES
                  androidVersion = AndroidVersion(36, 1)
                  pairedPhoneId = phone.id // Paired to the initiating phone
                },
              connectedDevice = mock<ConnectedDevice>(),
              isTransitioning = false,
              isReady = true,
              status = "Online",
            ),
          )
        )

      val otherPairedGlasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g2",
            coroutineScope,
            DeviceState.Connected(
              properties =
                DeviceProperties.buildForTest {
                  icon = EmptyIcon.DEFAULT
                  manufacturer = "Google"
                  model = "Other Paired Glasses"
                  deviceType = DeviceType.AI_GLASSES
                  androidVersion = AndroidVersion(36, 1)
                  pairedPhoneId = DeviceId("Test", false, "other_phone") // Paired to a different phone
                },
              connectedDevice = mock<ConnectedDevice>(),
              isTransitioning = false,
              isReady = true,
              status = "Online",
            ),
          )
        )

      val unpairedGlasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g3",
            coroutineScope,
            DeviceState.Connected(
              properties =
                DeviceProperties.buildForTest {
                  icon = EmptyIcon.DEFAULT
                  manufacturer = "Google"
                  model = "Unpaired Glasses"
                  deviceType = DeviceType.AI_GLASSES
                  androidVersion = AndroidVersion(36, 1)
                  pairedPhoneId = null // Unpaired
                },
              connectedDevice = mock<ConnectedDevice>(),
              isTransitioning = false,
              isReady = true,
              status = "Online",
            ),
          )
        )

      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, pairedGlasses))

      val glassesWizard =
        GlassesPairingWizard(
          project = null,
          coroutineScope = coroutineScope,
          devicesFlow = devicesFlow,
          initialGlassesHandle = null, // Phone-First flow
          initialPhoneHandle = phone, // Initiating phone is 'phone'
          pairer = mock<GlassesPairer>(),
          isCompatible = { true },
        )
      val wizard = TestComposeWizard { with(glassesWizard) { SelectGlassesPage() } }

      composeTestRule.setContent { wizard.Content() }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithText("Already paired to this phone").assertIsDisplayed()
      composeTestRule.onNodeWithText("Google Paired Glasses").performClick()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
      assertThat(glassesWizard.glassesHandle).isNull()

      val onlineUnpairedState = unpairedGlasses.state
      (unpairedGlasses.delegate as FakeDeviceProvisionerPlugin.FakeDeviceHandle).stateFlow.value =
        DeviceState.Disconnected(onlineUnpairedState.properties)
      devicesFlow.value = listOf(phone, pairedGlasses, otherPairedGlasses, unpairedGlasses)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.glassesHandle).isEqualTo(otherPairedGlasses)

      devicesFlow.value = listOf(phone, pairedGlasses)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.glassesHandle).isNull()

      (unpairedGlasses.delegate as FakeDeviceProvisionerPlugin.FakeDeviceHandle).stateFlow.value = onlineUnpairedState
      devicesFlow.value = listOf(phone, pairedGlasses, otherPairedGlasses, unpairedGlasses)
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Already paired").assertIsDisplayed()
      composeTestRule.onNodeWithText("Next").assertIsEnabled()
      assertThat(glassesWizard.glassesHandle).isEqualTo(unpairedGlasses)
      assertThat(tracker.events).doesNotContain(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)

      composeTestRule.onNodeWithText("Google Paired Glasses").performClick()
      assertThat(glassesWizard.glassesHandle).isEqualTo(unpairedGlasses)

      composeTestRule.onNodeWithText("Google Other Paired Glasses").performClick()
      composeTestRule.onNodeWithText("Next").assertIsEnabled()
      assertThat(glassesWizard.glassesHandle).isEqualTo(otherPairedGlasses)
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)

      composeTestRule.onNodeWithText("Google Unpaired Glasses").performClick()
      composeTestRule.onNodeWithText("Next").assertIsEnabled()
      assertThat(glassesWizard.phoneHandle).isEqualTo(phone)
      assertThat(glassesWizard.glassesHandle).isEqualTo(unpairedGlasses)

      wizard.close()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testSelectDevicePage_pairedGlasses_unpairsAfterPhoneIsChosen() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)
    val events = CopyOnWriteArrayList<String>()
    val dialogAnswers = ArrayDeque(listOf(Messages.NO, Messages.YES))
    val prevDialog =
      TestDialogManager.setTestDialog(
        TestDialog {
          events.add("asked")
          dialogAnswers.removeFirst()
        }
      )
    var toClose: TestComposeWizard? = null

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val unpairGate = CompletableDeferred<Unit>()
      val glasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g1",
            coroutineScope,
            DeviceState.Disconnected(
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
                pairedPhoneId = DeviceId("Test", false, "old_phone")
              }
            ),
          )
        ) {
          events.add("unpair started")
          unpairGate.await()
          events.add("unpaired")
        }
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, glasses))
      val pairingFlow = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            events.add("pair")
            return pairingFlow
          }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }.also { toClose = it }

      composeTestRule.setContent { wizard.Content() }

      // Nothing is wiped until a phone is chosen and confirmed, so declining the warning leaves the glasses untouched.
      composeTestRule.onNodeWithText("Select a phone to pair").assertIsDisplayed()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()
      assertThat(events).isEmpty()

      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntil(10_000) { "asked" in events }
      runInEdtAndWait {}
      composeTestRule.waitForIdle()
      assertThat(events).containsExactly("asked")
      composeTestRule.onNodeWithText("Select a phone to pair").assertIsDisplayed()

      composeTestRule.onNodeWithText("Next").performClick()
      // Pairing states reach the page asynchronously, so wait for the UI, not for the fake's events.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Unpairing..."), 10_000)
      composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()

      unpairGate.complete(Unit)
      composeTestRule.waitUntilDoesNotExist(hasText("Unpairing..."), 10_000)
      assertThat(events).containsExactly("asked", "asked", "unpair started", "unpaired", "pair").inOrder()
      assertThat(tracker.events.count { it == GlassesPairingEvent.EventKind.PAIRING_INITIATED }).isEqualTo(1)
      composeTestRule.onNodeWithText("Preparing").assertIsDisplayed()
      composeTestRule.onNodeWithText("Previous").assertIsEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()

      pairingFlow.value = PairingState.Complete("Pixel 9", "Audio glasses")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Finish").assertIsEnabled().performClick()
      wizard.awaitClose()
    } finally {
      toClose?.close()
      TestDialogManager.setTestDialog(prevDialog)
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun testSelectGlassesPage_glassesPairedToAnotherPhone_unpairsAfterConfirmation() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)
    val events = CopyOnWriteArrayList<String>()
    val dialogAnswers = ArrayDeque(listOf(Messages.NO, Messages.YES))
    TestDialogManager.setTestDialog(
      TestDialog {
        events.add("asked")
        dialogAnswers.removeFirst()
      }
    )

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val unpairGate = CompletableDeferred<Unit>()
      val glasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g1",
            coroutineScope,
            DeviceState.Disconnected(
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
                pairedPhoneId = DeviceId("Test", false, "other_phone")
              }
            ),
          )
        ) {
          events.add("unpair started")
          unpairGate.await()
          events.add("unpaired")
        }
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, glasses))
      val pairingFlow = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            assertThat(g).isSameAs(glasses)
            assertThat(p).isSameAs(phone)
            events.add("pair")
            return pairingFlow
          }
        }

      val glassesWizard =
        GlassesPairingWizard(
          project = null,
          coroutineScope = coroutineScope,
          devicesFlow = devicesFlow,
          initialGlassesHandle = null,
          pairer = pairer,
          isCompatible = { true },
          initialPhoneHandle = phone,
        )
      val wizard = TestComposeWizard { with(glassesWizard) { SelectGlassesPage() } }

      composeTestRule.setContent { wizard.Content() }

      // Declining the warning leaves the glasses alone and keeps the user on the selection page.
      composeTestRule.onNodeWithText("Google Audio glasses").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntil(10_000) { "asked" in events }
      runInEdtAndWait {}
      composeTestRule.waitForIdle()
      assertThat(events).containsExactly("asked")
      composeTestRule.onNodeWithText("Select a Glasses device to pair").assertIsDisplayed()

      // Accepting it replaces the list with the pair page, which unpairs first with Previous and Next disabled; Cancel stays available.
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntilAtLeastOneExists(hasText("Unpairing..."), 10_000)
      composeTestRule.onNodeWithText("Select a Glasses device to pair").assertDoesNotExist()
      composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
      assertThat(events).doesNotContain("pair")

      unpairGate.complete(Unit)
      composeTestRule.waitUntilDoesNotExist(hasText("Unpairing..."), 10_000)
      assertThat(events).containsExactly("asked", "asked", "unpair started", "unpaired", "pair").inOrder()
      assertThat(tracker.events.count { it == GlassesPairingEvent.EventKind.PAIRING_INITIATED }).isEqualTo(1)
      composeTestRule.onNodeWithText("Preparing").assertIsDisplayed()
      composeTestRule.onNodeWithText("Previous").assertIsEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()

      pairingFlow.value = PairingState.Complete("Pixel 9", "Audio glasses")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Finish").assertIsEnabled().performClick()
      wizard.awaitClose()
    } finally {
      TestDialogManager.setTestDialog(null)
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testPairPage_unpairTimesOut_showsErrorAndEnablesPrevious() = runTest {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)
    val prevDialog = TestDialogManager.setTestDialog(TestDialog { Messages.YES })
    var toClose: TestComposeWizard? = null

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val events = CopyOnWriteArrayList<String>()
      val glasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g1",
            coroutineScope,
            DeviceState.Disconnected(
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
                pairedPhoneId = DeviceId("Test", false, "old_phone")
              }
            ),
          )
        ) {
          events.add("unpair started")
          // Never returns, like an adb command sent to an emulator that stopped responding.
          CompletableDeferred<Unit>().await()
        }
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, glasses))
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            events.add("pair")
            return MutableStateFlow<PairingState>(PairingState.NotStarted)
          }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }.also { toClose = it }

      composeTestRule.setContent { wizard.Content() }

      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      // The fake runs inside the timeout, so once it has started the timeout is scheduled and virtual time can move.
      composeTestRule.waitUntil(10_000) { "unpair started" in events }
      composeTestRule.waitUntilAtLeastOneExists(hasText("Unpairing..."), 10_000)
      composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()

      // Previous is disabled while unpairing, so a stuck unpair must end on its own, but not before 2 minutes.
      testScheduler.advanceTimeBy(2.minutes.inWholeMilliseconds - 1)
      testScheduler.runCurrent()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Unpairing...").assertIsDisplayed()
      composeTestRule.onNodeWithText("Failed to unpair Google Audio glasses").assertDoesNotExist()
      composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()

      testScheduler.advanceTimeBy(2)
      composeTestRule.waitUntilAtLeastOneExists(hasText("Failed to unpair Google Audio glasses"), 10_000)
      composeTestRule.onNodeWithText("Google Audio glasses may already be wiped. See idea.log for details.").assertIsDisplayed()
      assertThat(events).containsExactly("unpair started")
      composeTestRule.onNodeWithText("Previous").assertIsEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled().performClick()
      wizard.awaitClose()
    } finally {
      toClose?.close()
      TestDialogManager.setTestDialog(prevDialog)
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testShowCore_cancelWhileUnpairing_stopsUnpairAndReturnsNull() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)
    val events = CopyOnWriteArrayList<String>()
    // Selecting Next asks before re-pairing glasses that are still paired to another phone.
    val prevDialog = TestDialogManager.setTestDialog(TestDialog { Messages.YES })
    var toClose: TestComposeWizard? = null

    try {
      val phone = connectedTestDevice("p1", "emulator-5554", "Pixel 9", DeviceType.HANDHELD, coroutineScope)
      val glasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g1",
            coroutineScope,
            DeviceState.Disconnected(
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
                pairedPhoneId = DeviceId("Test", false, "old_phone")
              }
            ),
          )
        ) {
          events.add("unpair started")
          try {
            // Suspends like an adb command or the wait for the glasses to stop, until the wizard's scope is cancelled.
            CompletableDeferred<Unit>().await()
          } finally {
            events.add("unpair stopped")
          }
        }
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, glasses))
      val pairer =
        object : GlassesPairer {
          override fun pair(
            glasses: DeviceHandle,
            phone: DeviceHandle,
            project: Project?,
            onMacRetrieved: (String) -> Unit,
          ): Flow<PairingState> {
            events.add("pair")
            return MutableStateFlow<PairingState>(PairingState.NotStarted)
          }
        }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      val resultDeferred =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(
            parent = null,
            project = null,
            devicesFlow = devicesFlow,
            glassesHandle = glasses,
            pairer = pairer,
            isCompatible = { true },
          ) { _, _, _, _, _, content ->
            TestComposeWizard { content() }
              .also {
                toClose = it
                testWizard.complete(it)
              }
            controller
          }
        }
      val wizard = testWizard.await()
      composeTestRule.setContent { wizard.Content() }

      composeTestRule.waitUntilAtLeastOneExists(hasText("Google Pixel 9"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntil(10_000) { "unpair started" in events }
      composeTestRule.waitUntilAtLeastOneExists(hasText("Unpairing..."), 10_000)

      // Cancel stays available during the unpair, so the wizard can always be closed. The dialog then returns false to showCore, as
      // ComposeWizard does after Cancel.
      composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled().performClick()
      wizard.awaitClose()
      controller.close(false)
      assertThat(resultDeferred.await()).isNull()

      // Closing cancels the wizard's scope, which stops the unpair where it is suspended without logging failure telemetry.
      composeTestRule.waitUntil(10_000) { "unpair stopped" in events }
      composeTestRule.waitUntil(10_000) { !service<GlassesPairingLockService>().isWizardOpen.value }
      assertThat(events).containsExactly("unpair started", "unpair stopped").inOrder()
      assertThat(service<GlassesPairingLockService>().isWizardOpen.value).isFalse()
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.PAIRING_ASSISTANT_LAUNCHED)
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.PAIRING_INITIATED)
      assertThat(tracker.events)
        .containsNoneOf(
          GlassesPairingEvent.EventKind.SHOW_FAILED_PAIRING,
          GlassesPairingEvent.EventKind.UNSPECIFIED,
        )
    } finally {
      toClose?.close()
      TestDialogManager.setTestDialog(prevDialog)
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testPairPage_previousAfterFailedUnpair_doesNotUnpairAgain() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)
    val prevDialog = TestDialogManager.setTestDialog(TestDialog { Messages.YES })
    var toClose: TestComposeWizard? = null

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val events = CopyOnWriteArrayList<String>()
      // Like the provisioner after a failed stop or wipe: it shows a dialog, returns normally and keeps pairedPhoneId set.
      val glasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g1",
            coroutineScope,
            DeviceState.Disconnected(
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
                pairedPhoneId = DeviceId("Test", false, "old_phone")
              }
            ),
          )
        ) {
          events.add("unpair")
        }
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, glasses))
      val pairingFlow = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            events.add("pair")
            return pairingFlow
          }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }.also { toClose = it }

      composeTestRule.setContent { wizard.Content() }

      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntil(10_000) { "pair" in events }

      // The bond survived the failed wipe, so pairing stops at the "already paired" check, where Previous is enabled.
      pairingFlow.value =
        PairingState.Error(
          heading = "Audio glasses is already paired",
          detailText = "Wipe data on Audio glasses to pair a new phone device.",
        )
      composeTestRule.waitUntilAtLeastOneExists(hasText("Audio glasses is already paired"), 10_000)
      composeTestRule.onNodeWithText("Previous").assertIsEnabled().performClick()

      // Going back shows the phone list again without unpairing or wiping the glasses a second time.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Select a phone to pair"), 10_000)
      assertThat(events).containsExactly("unpair", "pair").inOrder()
      assertThat(tracker.events.count { it == GlassesPairingEvent.EventKind.PAIRING_INITIATED }).isEqualTo(1)
      composeTestRule.onNodeWithText("Unpairing...").assertDoesNotExist()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled().performClick()
      wizard.awaitClose()
    } finally {
      toClose?.close()
      TestDialogManager.setTestDialog(prevDialog)
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun testPairPage_attemptCompletesAfterPrevious_nextAttemptTurnsFinishOff() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phoneA =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val phoneB =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p2",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 8"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Audio glasses"
              deviceType = DeviceType.AI_GLASSES
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phoneA, phoneB, glasses))
      val firstAttempt = MutableStateFlow<PairingState>(PairingState.NotStarted)
      // The second attempt reports nothing until the test opens these gates, like an attempt that has only just started.
      val secondAttemptPairing = CompletableDeferred<Unit>()
      val secondAttemptComplete = CompletableDeferred<Unit>()
      val attempts = CopyOnWriteArrayList<DeviceHandle>()
      val pairer =
        object : GlassesPairer {
          override fun pair(
            glasses: DeviceHandle,
            phone: DeviceHandle,
            project: Project?,
            onMacRetrieved: (String) -> Unit,
          ): Flow<PairingState> {
            onMacRetrieved("00:11:22:33:44:55")
            attempts.add(phone)
            if (attempts.size == 1) return firstAttempt
            return flow {
              secondAttemptPairing.await()
              emit(PairingState.Pairing("Pairing in progress..."))
              secondAttemptComplete.await()
              emit(PairingState.Complete("Pixel 8", "Audio glasses"))
            }
          }
        }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      val resultDeferred =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(
            parent = null,
            project = null,
            devicesFlow = devicesFlow,
            glassesHandle = glasses,
            pairer = pairer,
            isCompatible = { true },
          ) { _, _, _, _, _, content ->
            testWizard.complete(TestComposeWizard { content() })
            controller
          }
        }
      val wizard = testWizard.await()
      composeTestRule.setContent { wizard.Content() }

      composeTestRule.waitUntilAtLeastOneExists(hasText("Google Pixel 9"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      firstAttempt.value = PairingState.Pairing("Pairing in progress...")
      composeTestRule.waitUntilAtLeastOneExists(hasText("Establishing pairing..."), 10_000)
      composeTestRule.onNodeWithText("Previous").assertIsEnabled().performClick()

      // Previous does not stop the first attempt, which completes while the phone list shows.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Select a phone to pair"), 10_000)
      firstAttempt.value = PairingState.Complete("Pixel 9", "Audio glasses")
      composeTestRule.waitUntil(10_000) { GlassesPairingEvent.EventKind.SHOW_SUCCESSFUL_PAIRING in tracker.events }
      composeTestRule.onNodeWithText("Google Pixel 8").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntil(10_000) { attempts.size == 2 }

      // Until the second attempt reports a state, its page shows the first attempt's Complete, which turns Next into Finish.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Pixel 9 with Audio glasses"), 10_000)
      secondAttemptPairing.complete(Unit)
      composeTestRule.waitUntilAtLeastOneExists(hasText("Establishing pairing..."), 10_000)
      composeTestRule.onNodeWithText("Finish").assertDoesNotExist()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Previous").assertIsEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsEnabled()

      secondAttemptComplete.complete(Unit)
      composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Pixel 8 with Audio glasses"), 10_000)
      composeTestRule.onNodeWithText("Finish").assertIsEnabled().performClick()
      wizard.awaitClose()
      controller.close(true)
      val result = resultDeferred.await()
      assertThat(result).isEqualTo(GlassesPairingResult(glasses = glasses, phone = phoneB, glassesMacAddress = "00:11:22:33:44:55"))
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun testShowCore_attemptCompletesAfterPrevious_returnsThatAttempt() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone = connectedTestDevice("p1", "emulator-5554", "Pixel 9", DeviceType.HANDHELD, coroutineScope)
      val audioGlasses =
        FakeGlassesInteractivePairableDeviceHandle(
          connectedTestDevice("g1", "emulator-5556", "Audio glasses", DeviceType.AI_GLASSES, coroutineScope)
        )
      val displayGlasses =
        FakeGlassesInteractivePairableDeviceHandle(
          connectedTestDevice("g2", "emulator-5558", "Display glasses", DeviceType.AI_GLASSES, coroutineScope)
        )
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, audioGlasses, displayGlasses))
      val firstAttempt = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val attempts = CopyOnWriteArrayList<DeviceHandle>()
      val splitViewPairs = CopyOnWriteArrayList<Pair<String, String>>()
      val pairer =
        object : GlassesPairer {
          override fun pair(
            glasses: DeviceHandle,
            phone: DeviceHandle,
            project: Project?,
            onMacRetrieved: (String) -> Unit,
          ): Flow<PairingState> {
            onMacRetrieved(if (glasses === audioGlasses) "00:11:22:33:44:01" else "00:11:22:33:44:02")
            attempts.add(glasses)
            // The second attempt never reports a state, so the first attempt's Complete stays the current state.
            return if (glasses === audioGlasses) firstAttempt else flow { CompletableDeferred<Unit>().await() }
          }
        }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      val resultDeferred =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(
            parent = null,
            project = projectRecordingSplitView(splitViewPairs),
            devicesFlow = devicesFlow,
            glassesHandle = null,
            phoneHandle = phone,
            pairer = pairer,
            isCompatible = { true },
          ) { _, _, _, _, _, content ->
            testWizard.complete(TestComposeWizard { content() })
            controller
          }
        }
      val wizard = testWizard.await()
      composeTestRule.setContent { wizard.Content() }

      composeTestRule.waitUntilAtLeastOneExists(hasText("Google Audio glasses"), 10_000)
      composeTestRule.onNodeWithText("Google Audio glasses").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      firstAttempt.value = PairingState.Pairing("Pairing in progress...")
      composeTestRule.waitUntilAtLeastOneExists(hasText("Establishing pairing..."), 10_000)
      composeTestRule.onNodeWithText("Previous").assertIsEnabled().performClick()

      // After Previous the user picks other glasses; the first attempt completes, then Next starts pairing them with their own MAC address.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Select a Glasses device to pair"), 10_000)
      composeTestRule.onNodeWithText("Google Display glasses").performClick()
      composeTestRule.waitForIdle()
      firstAttempt.value = PairingState.Complete("Pixel 9", "Audio glasses")
      composeTestRule.waitUntil(10_000) {
        GlassesPairingEvent.EventKind.SHOW_SUCCESSFUL_PAIRING in tracker.events && splitViewPairs.isNotEmpty()
      }
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntil(10_000) { attempts.size == 2 }

      // Closing the window while that Complete is current returns what the first attempt paired, not the current selection.
      controller.close(false)
      val result = resultDeferred.await()
      assertThat(result).isEqualTo(GlassesPairingResult(glasses = audioGlasses, phone = phone, glassesMacAddress = "00:11:22:33:44:01"))
      assertThat(splitViewPairs).containsExactly("emulator-5556" to "emulator-5554")
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun testShowCore_windowClosedOnPhoneListAfterAttemptCompletes_returnsThatAttempt() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phoneA = connectedTestDevice("p1", "emulator-5554", "Pixel 9", DeviceType.HANDHELD, coroutineScope)
      val phoneB = connectedTestDevice("p2", "emulator-5558", "Pixel 8", DeviceType.HANDHELD, coroutineScope)
      val glasses = connectedTestDevice("g1", "emulator-5556", "Audio glasses", DeviceType.AI_GLASSES, coroutineScope)
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phoneA, phoneB, glasses))
      val attempt = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val attempts = CopyOnWriteArrayList<DeviceHandle>()
      val splitViewPairs = CopyOnWriteArrayList<Pair<String, String>>()
      val pairer =
        object : GlassesPairer {
          override fun pair(
            glasses: DeviceHandle,
            phone: DeviceHandle,
            project: Project?,
            onMacRetrieved: (String) -> Unit,
          ): Flow<PairingState> {
            onMacRetrieved("00:11:22:33:44:55")
            attempts.add(phone)
            return attempt
          }
        }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      val resultDeferred =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(
            parent = null,
            project = projectRecordingSplitView(splitViewPairs),
            devicesFlow = devicesFlow,
            glassesHandle = glasses,
            pairer = pairer,
            isCompatible = { true },
          ) { _, _, _, _, _, content ->
            testWizard.complete(TestComposeWizard { content() })
            controller
          }
        }
      val wizard = testWizard.await()
      composeTestRule.setContent { wizard.Content() }

      composeTestRule.waitUntilAtLeastOneExists(hasText("Google Pixel 9"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      attempt.value = PairingState.Pairing("Pairing in progress...")
      composeTestRule.waitUntilAtLeastOneExists(hasText("Establishing pairing..."), 10_000)
      composeTestRule.onNodeWithText("Previous").assertIsEnabled().performClick()

      // After Previous the user selects phone B while phone A's attempt still runs; it completes, and the window is closed without Next.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Select a phone to pair"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel 8").performClick()
      composeTestRule.waitForIdle()
      attempt.value = PairingState.Complete("Pixel 9", "Audio glasses")
      composeTestRule.waitUntil(10_000) {
        GlassesPairingEvent.EventKind.SHOW_SUCCESSFUL_PAIRING in tracker.events && splitViewPairs.isNotEmpty()
      }
      composeTestRule.waitForIdle()
      controller.close(false)

      // The result and split-view notification name phone A, which paired, not the selected phone B.
      val result = resultDeferred.await()
      assertThat(attempts).containsExactly(phoneA)
      assertThat(result).isEqualTo(GlassesPairingResult(glasses = glasses, phone = phoneA, glassesMacAddress = "00:11:22:33:44:55"))
      assertThat(splitViewPairs).containsExactly("emulator-5556" to "emulator-5554")
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun testShowCore_attemptAwaitsAuthorizationAfterPrevious_bringsUpItsOwnPhone() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phoneA = connectedTestDevice("p1", "emulator-5554", "Pixel 9", DeviceType.HANDHELD, coroutineScope)
      val phoneB = connectedTestDevice("p2", "emulator-5558", "Pixel 8", DeviceType.HANDHELD, coroutineScope)
      val glasses = connectedTestDevice("g1", "emulator-5556", "Audio glasses", DeviceType.AI_GLASSES, coroutineScope)
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phoneA, phoneB, glasses))
      val attempt = MutableSharedFlow<PairingState>(replay = 1, extraBufferCapacity = 2)
      val attempts = CopyOnWriteArrayList<DeviceHandle>()
      val headsUps = CopyOnWriteArrayList<String>()
      val pairer =
        object : GlassesPairer {
          override fun pair(
            glasses: DeviceHandle,
            phone: DeviceHandle,
            project: Project?,
            onMacRetrieved: (String) -> Unit,
          ): Flow<PairingState> {
            onMacRetrieved("00:11:22:33:44:55")
            attempts.add(phone)
            return attempt
          }
        }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      val resultDeferred =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(
            parent = null,
            project = projectRecordingSplitView(CopyOnWriteArrayList(), headsUps),
            devicesFlow = devicesFlow,
            glassesHandle = glasses,
            pairer = pairer,
            isCompatible = { true },
          ) { _, _, _, _, _, content ->
            testWizard.complete(TestComposeWizard { content() })
            controller
          }
        }
      val wizard = testWizard.await()
      composeTestRule.setContent { wizard.Content() }

      composeTestRule.waitUntilAtLeastOneExists(hasText("Google Pixel 9"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      attempt.emit(PairingState.Pairing("Pairing in progress..."))
      composeTestRule.waitUntilAtLeastOneExists(hasText("Establishing pairing..."), 10_000)
      composeTestRule.onNodeWithText("Previous").assertIsEnabled().performClick()

      // After Previous the user selects phone B while phone A's attempt still runs; that attempt then waits for authorization on phone A.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Select a phone to pair"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel 8").performClick()
      composeTestRule.waitForIdle()
      repeat(2) { attempt.emit(PairingState.AwaitingAuthorization("Pixel 9")) }
      composeTestRule.waitUntil(10_000) { headsUps.isNotEmpty() }
      composeTestRule.waitForIdle()

      // The heads-up brings up phone A once, where the Companion app asks for authorization, not the selected phone B.
      assertThat(headsUps).containsExactly("emulator-5554")
      assertThat(attempts).containsExactly(phoneA)
      controller.close(false)
      assertThat(resultDeferred.await()).isNull()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
  @Test
  fun testShowCore_attemptWaitsForXrServicesPermissions_bringsUpItsPhone() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phoneA = connectedTestDevice("p1", "emulator-5554", "Pixel 9", DeviceType.HANDHELD, coroutineScope)
      val phoneB = connectedTestDevice("p2", "emulator-5558", "Pixel 8", DeviceType.HANDHELD, coroutineScope)
      val glasses = connectedTestDevice("g1", "emulator-5556", "Audio glasses", DeviceType.AI_GLASSES, coroutineScope)
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phoneA, phoneB, glasses))
      val attempt = MutableSharedFlow<PairingState>(replay = 1, extraBufferCapacity = 4)
      val attempts = CopyOnWriteArrayList<DeviceHandle>()
      val headsUps = CopyOnWriteArrayList<String>()
      val pairer =
        object : GlassesPairer {
          override fun pair(
            glasses: DeviceHandle,
            phone: DeviceHandle,
            project: Project?,
            onMacRetrieved: (String) -> Unit,
          ): Flow<PairingState> {
            onMacRetrieved("00:11:22:33:44:55")
            attempts.add(phone)
            return attempt
          }
        }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      val resultDeferred =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(
            parent = null,
            project = projectRecordingSplitView(CopyOnWriteArrayList(), headsUps),
            devicesFlow = devicesFlow,
            glassesHandle = glasses,
            pairer = pairer,
            isCompatible = { true },
          ) { _, _, _, _, _, content ->
            testWizard.complete(TestComposeWizard { content() })
            controller
          }
        }
      val wizard = testWizard.await()
      composeTestRule.setContent { wizard.Content() }

      composeTestRule.waitUntilAtLeastOneExists(hasText("Google Pixel 9"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      // Pre-creating the Companion CDM association lets pairing skip AwaitingAuthorization, so neither AwaitingForeground nor Pairing
      // raises Running Devices before the XR Services prompt arrives.
      attempt.emit(PairingState.AwaitingForeground("Pixel 9"))
      composeTestRule.waitUntilAtLeastOneExists(hasText("Waiting for Companion app to move to the foreground on Pixel 9"), 10_000)
      attempt.emit(PairingState.Pairing("Pairing in progress..."))
      composeTestRule.waitUntilAtLeastOneExists(hasText("Establishing pairing..."), 10_000)
      assertThat(headsUps).isEmpty()

      // Even if the user navigates back and selects phone B on the list, repeated GlassesCoreConnecting polls bring up phone A once.
      composeTestRule.onNodeWithText("Previous").assertIsEnabled().performClick()
      composeTestRule.waitUntilAtLeastOneExists(hasText("Select a phone to pair"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel 8").performClick()
      composeTestRule.waitForIdle()
      repeat(2) { attempt.emit(PairingState.GlassesCoreConnecting("Pixel 9")) }
      attempt.emit(
        PairingState.Error(
          heading = "Error pairing Audio glasses",
          detailText = "Failed to connect Audio glasses to XR Services on Pixel 9.",
          logDetail = "WORKER_CONNECTION_FAILED",
        )
      )
      // Waiting for the trailing error guarantees both GlassesCoreConnecting polls traversed the collector on Dispatchers.Default.
      composeTestRule.waitUntil(10_000) { GlassesPairingEvent.EventKind.SHOW_FAILED_PAIRING in tracker.events }

      assertThat(headsUps).containsExactly("emulator-5554")
      assertThat(attempts).containsExactly(phoneA)
      controller.close(false)
      assertThat(resultDeferred.await()).isNull()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
  @Test
  fun testShowCore_bothPermissionPrompts_bringsUpPhoneAtEachPrompt() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone = connectedTestDevice("p1", "emulator-5554", "Pixel 9", DeviceType.HANDHELD, coroutineScope)
      val glasses = connectedTestDevice("g1", "emulator-5556", "Audio glasses", DeviceType.AI_GLASSES, coroutineScope)
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, glasses))
      val attempt = MutableSharedFlow<PairingState>(replay = 1, extraBufferCapacity = 4)
      val headsUps = CopyOnWriteArrayList<String>()
      val pairer =
        object : GlassesPairer {
          override fun pair(
            glasses: DeviceHandle,
            phone: DeviceHandle,
            project: Project?,
            onMacRetrieved: (String) -> Unit,
          ): Flow<PairingState> {
            onMacRetrieved("00:11:22:33:44:55")
            return attempt
          }
        }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      val resultDeferred =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(
            parent = null,
            project = projectRecordingSplitView(CopyOnWriteArrayList(), headsUps),
            devicesFlow = devicesFlow,
            glassesHandle = glasses,
            pairer = pairer,
            isCompatible = { true },
          ) { _, _, _, _, _, content ->
            testWizard.complete(TestComposeWizard { content() })
            controller
          }
        }
      val wizard = testWizard.await()
      composeTestRule.setContent { wizard.Content() }

      composeTestRule.waitUntilAtLeastOneExists(hasText("Google Pixel 9"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      attempt.emit(PairingState.AwaitingForeground("Pixel 9"))
      composeTestRule.waitUntilAtLeastOneExists(hasText("Waiting for Companion app to move to the foreground on Pixel 9"), 10_000)
      assertThat(headsUps).isEmpty()

      // When Stage 1 CDM pre-association does not short-circuit, both permission steps raise Running Devices once each.
      repeat(2) { attempt.emit(PairingState.AwaitingAuthorization("Pixel 9")) }
      attempt.emit(PairingState.Pairing("Pairing in progress..."))
      composeTestRule.waitUntilAtLeastOneExists(hasText("Establishing pairing..."), 10_000)
      assertThat(headsUps).containsExactly("emulator-5554")

      repeat(2) { attempt.emit(PairingState.GlassesCoreConnecting("Pixel 9")) }
      attempt.emit(PairingState.Complete("Pixel 9", "Audio glasses"))
      composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Pixel 9 with Audio glasses"), 10_000)
      assertThat(headsUps).containsExactly("emulator-5554", "emulator-5554")

      composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Finish").assertIsEnabled().performClick()
      wizard.awaitClose()
      controller.close(true)
      assertThat(resultDeferred.await())
        .isEqualTo(GlassesPairingResult(glasses = glasses, phone = phone, glassesMacAddress = "00:11:22:33:44:55"))
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  private fun connectedTestDevice(
    id: String,
    serial: String,
    deviceModel: String,
    type: DeviceType,
    scope: CoroutineScope,
  ): FakeDeviceProvisionerPlugin.FakeDeviceHandle =
    FakeDeviceProvisionerPlugin.FakeDeviceHandle(
      id,
      scope,
      DeviceState.Connected(
        properties =
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = deviceModel
            deviceType = type
            androidVersion = AndroidVersion(36, 1)
          },
        connectedDevice =
          mock<ConnectedDevice>().also { device ->
            org.mockito.kotlin
              .whenever(device.deviceInfoFlow)
              .thenReturn(MutableStateFlow(com.android.adblib.DeviceInfo(serial, com.android.adblib.DeviceState.ONLINE)))
          },
        isTransitioning = false,
        isReady = true,
        status = "Online",
      ),
    )

  /** A project that records each split view in [events] and each single device brought up in [headsUps], by serial number. */
  private fun projectRecordingSplitView(
    events: MutableList<Pair<String, String>>,
    headsUps: MutableList<String> = mutableListOf(),
  ): Project {
    val bus = mock<com.intellij.util.messages.MessageBus>()
    val mockProject = mock<Project>()
    org.mockito.kotlin.whenever(mockProject.messageBus).thenReturn(bus)
    val listener =
      object : com.android.tools.idea.run.DeviceHeadsUpListener {
        override fun userInvolvementRequired(deviceSerialNumber: String, project: Project) {
          assertThat(project === mockProject).isTrue()
          headsUps.add(deviceSerialNumber)
        }

        override fun userInvolvementRequired(device1SerialNumber: String, device2SerialNumber: String, project: Project) {
          assertThat(project === mockProject).isTrue()
          events.add(device1SerialNumber to device2SerialNumber)
        }

        override fun launchingApp(deviceSerialNumber: String, project: Project) {}

        override fun launchingTest(deviceSerialNumber: String, project: Project) {}
      }
    org.mockito.kotlin.whenever(bus.syncPublisher(com.android.tools.idea.run.DeviceHeadsUpListener.TOPIC)).thenReturn(listener)
    return mockProject
  }

  @Test
  fun testSelectGlassesPage_pairedGlasses_repairWarningMentionsDataWipe() = runTest {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val shownMessages = CopyOnWriteArrayList<String>()
    val previousDialog =
      TestDialogManager.setTestDialog(
        TestDialog { msg ->
          shownMessages.add(msg)
          Messages.NO
        }
      )
    var wizard: TestComposeWizard? = null
    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 9"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )
      val pairedGlasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g2",
            coroutineScope,
            DeviceState.Connected(
              properties =
                DeviceProperties.buildForTest {
                  icon = EmptyIcon.DEFAULT
                  manufacturer = "Google"
                  model = "Other Paired Glasses"
                  deviceType = DeviceType.AI_GLASSES
                  androidVersion = AndroidVersion(36, 1)
                  pairedPhoneId = DeviceId("Test", false, "other_phone")
                },
              connectedDevice = mock<ConnectedDevice>(),
              isTransitioning = false,
              isReady = true,
              status = "Online",
            ),
          )
        )
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, pairedGlasses))
      val glassesWizard =
        GlassesPairingWizard(
          project = null,
          coroutineScope = coroutineScope,
          devicesFlow = devicesFlow,
          initialGlassesHandle = null,
          initialPhoneHandle = phone,
          pairer = mock<GlassesPairer>(),
          isCompatible = { true },
        )
      wizard = TestComposeWizard { with(glassesWizard) { SelectGlassesPage() } }
      composeTestRule.setContent { wizard.Content() }
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Next").assertIsEnabled().performClick()
      composeTestRule.waitUntil(10_000) { shownMessages.isNotEmpty() }
      assertThat(shownMessages)
        .containsExactly(
          "Pairing these glasses with a different phone will unpair them from the original phone and wipe their data. Do you want to proceed?"
        )
    } finally {
      wizard?.close()
      TestDialogManager.setTestDialog(previousDialog)
      coroutineScope.cancel()
    }
  }

  @Test
  fun testPairingIllustrationsHaveDarkVariants() {
    for (name in listOf("glasses_pairing_bridge", "glasses_pairing_success", "glasses_pairing_error")) {
      for (path in listOf("/screens/$name.svg", "/screens/${name}_dark.svg")) {
        assertWithMessage(path).that(GlassesPairingWizard::class.java.getResource(path)).isNotNull()
      }
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun testShowCoreReturnsResultWhenWindowClosedInCompleteState() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    var wizard: TestComposeWizard? = null
    try {
      val phone = makePickerPhone(coroutineScope, "phone_1", "Pixel Phone", connected = true)
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "glasses_1",
          coroutineScope,
          makeGlassesState(model = "Display Glasses", connected = true),
        )
      val devicesFlow = MutableStateFlow(listOf<DeviceHandle>(phone, glasses))
      val pairer = pairerEmitting { _, _, onMacRetrieved ->
        onMacRetrieved("00:11:22:33:44:55")
        PairingState.Complete("Pixel Phone", "Display Glasses")
      }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      // showCore is @UiThread (production calls it on the EDT); the compose test rule is still driven from the test thread.
      val resultDeferred =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(
            parent = null,
            project = null,
            devicesFlow = devicesFlow,
            glassesHandle = glasses,
            pairer = pairer,
            isCompatible = { true },
          ) { _, _, _, _, _, content ->
            TestComposeWizard { content() }
              .also {
                wizard = it
                testWizard.complete(it)
              }
            controller
          }
        }
      val createdWizard = testWizard.await()
      composeTestRule.setContent { createdWizard.Content() }
      composeTestRule.waitUntilAtLeastOneExists(hasText("Google Pixel Phone"), 10_000)
      composeTestRule.onNodeWithText("Google Pixel Phone").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Pixel Phone with Display Glasses"), 10_000)
      // Simulate closing the wizard window via the titlebar X button (controller.show() returns false)
      controller.close(false)
      val result = resultDeferred.await()
      assertThat(result).isEqualTo(GlassesPairingResult(glasses = glasses, phone = phone, glassesMacAddress = "00:11:22:33:44:55"))
    } finally {
      wizard?.close()
      coroutineScope.cancel()
    }
  }

  @Test
  fun testSelectDevicePage_defaultSelectionPrioritizesOnlineAndIgnoresIncompatible() = runTest {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )
      val incompatiblePhone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p_incompat",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 8"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )
      val offlinePhoneA =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p_offline_a",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Medium Phone"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val offlinePhoneB =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p_offline_b",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9 Pro"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val onlinePhoneB =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p_online_b",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 9 Pro"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )

      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(glasses, incompatiblePhone))
      val glassesWizard =
        GlassesPairingWizard(
          project = null,
          coroutineScope = coroutineScope,
          devicesFlow = devicesFlow,
          initialGlassesHandle = glasses,
          pairer = mock<GlassesPairer>(),
          isCompatible = { it != incompatiblePhone },
        )
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithText("No compatible AVDs found.").assertIsDisplayed()
      assertThat(glassesWizard.phoneHandle).isNull()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()

      devicesFlow.value = listOf(glasses, incompatiblePhone, offlinePhoneB, offlinePhoneA)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isEqualTo(offlinePhoneA)
      composeTestRule.onNodeWithText("Next").assertIsEnabled()

      devicesFlow.value = listOf(glasses, incompatiblePhone, offlinePhoneA, onlinePhoneB)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isEqualTo(offlinePhoneA)

      devicesFlow.value = listOf(glasses, incompatiblePhone, onlinePhoneB)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isEqualTo(onlinePhoneB)

      devicesFlow.value = listOf(glasses, incompatiblePhone)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isNull()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()

      devicesFlow.value = listOf(glasses, incompatiblePhone, offlinePhoneA, onlinePhoneB)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isEqualTo(onlinePhoneB)
      composeTestRule.onNodeWithText("Next").assertIsEnabled()

      assertThat(tracker.events).doesNotContain(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)

      wizard.close()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testPairGlassesToPhone_enablesGlassesBluetoothAndWaitsForAddress() = runBlockingWithTimeout {
    AiGlassesPairing.setPollingIntervalForTest(10.milliseconds)
    UsageTracker.setWriterForTest(TestTracker())
    val adbSession = FakeAdbSession()
    try {
      val (glasses, phone) = connectPairingDevices(adbSession, glassesBluetoothAddress = "null\n")
      val glassesSelector = DeviceSelector.fromSerialNumber(GLASSES_SERIAL)

      var retrievedMac: String? = null
      val statesDeferred = async {
        pairGlassesToPhone(glasses, phone, launchFlow = { emptyFlow() }, onMacRetrieved = { retrievedMac = it }).toList()
      }

      yieldUntil { adbSession.shellCommandsSentTo(GLASSES_SERIAL).contains("settings get secure bluetooth_address") }
      adbSession.deviceServices.configureShellCommand(glassesSelector, "settings get secure bluetooth_address", "$GLASSES_MAC\n")

      val states = statesDeferred.await()

      assertThat(retrievedMac).isEqualTo(GLASSES_MAC)
      assertThat(states.last()).isEqualTo(PairingState.Complete("Google Pixel 9", "Google Audio glasses"))
      val glassesCommands = adbSession.shellCommandsSentTo(GLASSES_SERIAL)
      assertThat(glassesCommands.take(4))
        .containsExactly(
          "cmd location set-location-enabled true",
          "cmd bluetooth_manager enable",
          "cmd bluetooth_manager wait-for-state:STATE_ON",
          "dumpsys bluetooth_manager | grep 'Bonded devices:'",
        )
        .inOrder()
      assertThat(glassesCommands.drop(4).toSet()).containsExactly("settings get secure bluetooth_address")
      assertThat(glassesCommands.count { it == "settings get secure bluetooth_address" }).isAtLeast(2)
    } finally {
      adbSession.closeAndJoin()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testPairGlassesToPhone_reportsErrorWhenGlassesBluetoothAddressTimesOut() = runBlockingWithTimeout {
    AiGlassesPairing.setPollingTimeoutForTest(Duration.ZERO)
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)
    val adbSession = FakeAdbSession()
    try {
      val (glasses, phone) = connectPairingDevices(adbSession, glassesBluetoothAddress = "null\n")

      val states = pairGlassesToPhone(glasses, phone, launchFlow = { emptyFlow() }, onMacRetrieved = {}).toList()

      assertThat(states.last()).isEqualTo(PairingState.Error("Failed to retrieve Bluetooth address of Google Audio glasses."))
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.PAIRING_ERROR_BLUETOOTH_ADDRESS)
      assertThat(adbSession.shellCommandsSentTo(GLASSES_SERIAL))
        .containsExactly(
          "cmd location set-location-enabled true",
          "cmd bluetooth_manager enable",
          "cmd bluetooth_manager wait-for-state:STATE_ON",
          "dumpsys bluetooth_manager | grep 'Bonded devices:'",
          "settings get secure bluetooth_address",
        )
        .inOrder()
    } finally {
      adbSession.closeAndJoin()
      UsageTracker.cleanAfterTesting()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun testShowCore_holdsWizardLockUntilScopeFinishesOrTimesOut() = runTestOnEdt {
    val lockService = service<GlassesPairingLockService>()
    val handleScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val phone = connectedTestDevice("p1", "emulator-5554", "Pixel 9", DeviceType.HANDHELD, handleScope)

    fun flowWithNonCancellableCleanup(
      subscribed: CountDownLatch,
      enteredCleanup: CountDownLatch,
      releaseCleanup: CompletableDeferred<Unit>,
    ): Flow<List<DeviceHandle>> = flow {
      emit(listOf(phone))
      subscribed.countDown()
      try {
        awaitCancellation()
      } finally {
        withContext(NonCancellable) {
          enteredCleanup.countDown()
          releaseCleanup.await()
        }
      }
    }

    val gateNormal = CompletableDeferred<Unit>()
    val gateStuck = CompletableDeferred<Unit>()
    try {
      // Normal NonCancellable cleanup holds lock until cleanup finishes, then releases before timeout.
      val sub0 = CountDownLatch(1)
      val entered0 = CountDownLatch(1)
      val controller0 = TestWizardController()
      val job0 = launch {
        GlassesPairingWizard.showCore(
          null,
          null,
          flowWithNonCancellableCleanup(sub0, entered0, gateNormal),
          null,
          phone,
          scopeJoinTimeout = 15.seconds,
        ) { _, _, _, _, _, _ ->
          controller0
        }
      }
      testScheduler.runCurrent()
      assertThat(sub0.await(5, TimeUnit.SECONDS)).isTrue()
      controller0.close(false)
      testScheduler.runCurrent()
      assertThat(entered0.await(5, TimeUnit.SECONDS)).isTrue()

      testScheduler.advanceTimeBy(5_000)
      testScheduler.runCurrent()
      assertThat(lockService.isWizardOpen.value).isTrue()
      gateNormal.complete(Unit)
      job0.join()
      assertThat(lockService.isWizardOpen.value).isFalse()

      // Stuck NonCancellable child holds lock through 14,999ms (rejecting second wizard), then releases at 15,000ms.
      val sub1 = CountDownLatch(1)
      val entered1 = CountDownLatch(1)
      val controller1 = TestWizardController()
      var showCoreReturned = false
      val job1 = launch {
        GlassesPairingWizard.showCore(
          null,
          null,
          flowWithNonCancellableCleanup(sub1, entered1, gateStuck),
          null,
          phone,
          scopeJoinTimeout = 15.seconds,
        ) { _, _, _, _, _, _ ->
          controller1
        }
        showCoreReturned = true
      }
      testScheduler.runCurrent()
      assertThat(sub1.await(5, TimeUnit.SECONDS)).isTrue()
      controller1.close(false)
      testScheduler.runCurrent()
      assertThat(entered1.await(5, TimeUnit.SECONDS)).isTrue()

      testScheduler.advanceTimeBy(14_999)
      testScheduler.runCurrent()
      assertThat(showCoreReturned).isFalse()
      assertThat(lockService.isWizardOpen.value).isTrue()
      val rejected = TestWizardController()
      assertThat(GlassesPairingWizard.showCore(null, null, MutableStateFlow(emptyList()), null, phone) { _, _, _, _, _, _ -> rejected })
        .isNull()
      assertThat(rejected.showCalled).isFalse()

      testScheduler.advanceTimeBy(2)
      testScheduler.runCurrent()
      assertThat(showCoreReturned).isTrue()
      assertThat(lockService.isWizardOpen.value).isFalse()
      gateStuck.complete(Unit)
      job1.join()
    } finally {
      gateNormal.complete(Unit)
      gateStuck.complete(Unit)
      handleScope.cancel()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun testShowCore_releasesWizardLockAndCancelsScopeOnFailureOrCancellation() = runTestOnEdt {
    val lockService = service<GlassesPairingLockService>()
    val handleScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val phone = connectedTestDevice("p1", "emulator-5554", "Pixel 9", DeviceType.HANDHELD, handleScope)
    try {
      // Factory exception cancels the created wizard scope and releases the lock.
      val subscribed = CountDownLatch(1)
      val scopeCancelled = CountDownLatch(1)
      val cancellableFlow = flow {
        emit(listOf(phone))
        subscribed.countDown()
        try {
          awaitCancellation()
        } finally {
          scopeCancelled.countDown()
        }
      }
      assertFailsWith<IllegalStateException> {
        GlassesPairingWizard.showCore(null, null, cancellableFlow, null, phone) { _, _, _, _, _, _ ->
          assertThat(subscribed.await(5, TimeUnit.SECONDS)).isTrue()
          error("factory boom")
        }
      }
      assertThat(scopeCancelled.await(5, TimeUnit.SECONDS)).isTrue()
      assertThat(lockService.isWizardOpen.value).isFalse()

      // Controller.show() exception releases lock cleanly.
      assertFailsWith<IllegalStateException> {
        GlassesPairingWizard.showCore(null, null, MutableStateFlow(emptyList()), null, phone) { _, _, _, _, _, _ ->
          object : WizardController {
            override suspend fun show(): Boolean = error("boom")
          }
        }
      }
      assertThat(lockService.isWizardOpen.value).isFalse()

      // Caller cancellation also releases lock cleanly.
      val cancelController = TestWizardController()
      val cancelledJob = launch {
        GlassesPairingWizard.showCore(null, null, MutableStateFlow(emptyList()), null, phone) { _, _, _, _, _, _ -> cancelController }
      }
      testScheduler.runCurrent()
      assertThat(cancelController.showCalled).isTrue()
      cancelledJob.cancel()
      cancelledJob.join()
      assertThat(lockService.isWizardOpen.value).isFalse()
    } finally {
      handleScope.cancel()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
  @Test
  fun testSelectGlassesPage_wipeFailureSurfacesRetryAndRecovers() = runTest {
    val prevDialog = TestDialogManager.setTestDialog(TestDialog { Messages.YES })
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val avdRoot = temporaryDirectoryRule.newPath()
    val (oldPhoneInfo, glassesInfo, newPhoneInfo) = createRepairAvdInfos(avdRoot)
    val fixture = createProvisionerHandlesFixture(avdRoot, Dispatchers.IO, oldPhoneInfo, glassesInfo, newPhoneInfo)
    var ui: TestComposeWizard? = null
    try {
      val mockConn = mock<AvdManagerConnection>().apply { whenever(wipeUserData(any())).thenReturn(false, true) }
      AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }

      val pairInvocations = AtomicInteger(0)
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> =
            flow {
              pairInvocations.incrementAndGet()
              onMacRetrieved("00:11:22:33:44:55")
              emit(PairingState.Complete(p.state.properties.title, g.state.properties.title))
            }
        }
      val newPhone = fixture.handles[2]
      val wizard = GlassesPairingWizard(null, coroutineScope, fixture.devicesFlow, null, pairer, { true }, initialPhoneHandle = newPhone)
      val createdUi = TestComposeWizard { with(wizard) { SelectGlassesPage() } }.also { ui = it }
      composeTestRule.setContent { createdUi.Content() }

      // Wipe failure surfaces "Failed to unpair ..." with "Unpair and Retry" without calling pairer, then recovers once fixed.
      composeTestRule.onNodeWithText("Fake Device 2").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntilAtLeastOneExists(hasText("Failed to unpair Fake Device 2"), 10_000)
      assertThat(pairInvocations.get()).isEqualTo(0)
      assertThat(
          Files.readAllLines(oldPhoneInfo.dataFolderPath.resolve("user-settings.ini")).any {
            it.startsWith(UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)
          }
        )
        .isTrue()

      composeTestRule.onNodeWithText("Unpair and Retry").assertIsEnabled().performClick()
      composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Fake Device 3 with Fake Device 2"), 10_000)
      assertThat(pairInvocations.get()).isEqualTo(1)
    } finally {
      ui?.close()
      fixture.close()
      AvdManagerConnection.resetConnectionFactory()
      TestDialogManager.setTestDialog(prevDialog)
      coroutineScope.cancel()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
  @Test
  fun testShowCore_cancelMidUnpairCommit_holdsLockUntilIniCleaned() = runTest {
    val prevDialog = TestDialogManager.setTestDialog(TestDialog { Messages.YES })
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val avdRoot = temporaryDirectoryRule.newPath()
    val (oldPhoneInfo, glassesInfo, newPhoneInfo) = createRepairAvdInfos(avdRoot)
    val commitQueued = CompletableDeferred<Unit>()
    val ioScheduler = TestCoroutineScheduler()
    val gatedIo =
      object : CoroutineDispatcher() {
        private val delegate = StandardTestDispatcher(ioScheduler)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
          commitQueued.complete(Unit)
          delegate.dispatch(context, block)
        }
      }
    val fixture = createProvisionerHandlesFixture(avdRoot, gatedIo, oldPhoneInfo, glassesInfo, newPhoneInfo)
    var ui: TestComposeWizard? = null
    try {
      val mockConn = mock<AvdManagerConnection> { on { wipeUserData(any()) } doReturn true }
      AvdManagerConnection.setConnectionFactory { _, _ -> mockConn }

      val lockService = service<GlassesPairingLockService>()
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> =
            emptyFlow()
        }
      val showJob =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(null, null, fixture.devicesFlow, null, fixture.handles[2], pairer, { true }) {
            _,
            _,
            _,
            _,
            _,
            content ->
            TestComposeWizard { content() }
              .also {
                ui = it
                testWizard.complete(it)
              }
            controller
          }
        }
      val createdUi = testWizard.await()
      composeTestRule.setContent { createdUi.Content() }
      composeTestRule.onNodeWithText("Fake Device 2").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      commitQueued.await()

      // Closing showCore while NonCancellable commit is queued holds the wizard lock until commit finishes cleaning both .ini files.
      controller.close(false)
      // Flush the EDT so showCore enters its finally block and suspends on job.join() before releasing gatedIo.
      withContext(Dispatchers.EDT) {}
      assertThat(showJob.isCompleted).isFalse()
      assertThat(lockService.isWizardOpen.value).isTrue()
      ioScheduler.runCurrent()
      assertThat(showJob.await()).isNull()
      assertThat(lockService.isWizardOpen.value).isFalse()
      assertThat(
          Files.readAllLines(oldPhoneInfo.dataFolderPath.resolve("user-settings.ini")).any {
            it.startsWith(UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX)
          }
        )
        .isFalse()
      assertThat(
          Files.readAllLines(glassesInfo.dataFolderPath.resolve("user-settings.ini")).any {
            it.startsWith(UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX)
          }
        )
        .isFalse()
    } finally {
      ui?.close()
      fixture.close()
      AvdManagerConnection.resetConnectionFactory()
      TestDialogManager.setTestDialog(prevDialog)
      coroutineScope.cancel()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
  @Test
  fun testPairPage_unpairAndRetry_tier3TrulyBondedLookupUnpairsOnlyBondedPhone() = runBlockingWithTimeout {
    val adbSession = FakeAdbSession()
    val avdRoot = temporaryDirectoryRule.newPath()
    val avdManager = FakeAvdManager(adbSession, avdRoot)
    val wizardScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
    mockAndroidSdks(avdRoot)
    var ui: TestComposeWizard? = null

    try {
      val infos =
        (1..3).map { i ->
          makeAvdInfo(avdRoot, i, tag = if (i == 3) SystemImageTags.AI_GLASSES_TAG else SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
        }
      for (info in infos) {
        Files.createDirectories(info.dataFolderPath)
        Files.write(info.dataFolderPath.resolve("user-settings.ini"), emptyList())
        avdManager.createAvd(info)
        avdManager.startAvd(info, QuickBoot)
      }
      val plugin =
        LocalEmulatorProvisionerFactory()
          .create(adbSession.scope, adbSession, null, avdScanner = FakeAvdScanner(avdManager, adbSession.scope))
          as StudioLocalEmulatorProvisionerPlugin
      DeviceProvisioner.create(adbSession.scope, adbSession, listOf(plugin))
      plugin.refreshDevices()
      yieldUntil { plugin.devices.value.size == 3 && plugin.devices.value.all { it.state.isReady } }
      val (phone1, phone2, glasses) = (1..3).map { i -> plugin.devices.value.first { it.state.properties.title.endsWith("$i") } }
      val phone1Serial = checkNotNull(phone1.state.connectedDevice).serialNumber
      val phone2Serial = checkNotNull(phone2.state.connectedDevice).serialNumber
      val initialGlassesSerial = checkNotNull(glasses.state.connectedDevice).serialNumber

      fun configureGlasses(serial: String, bondedCount: Int) {
        val sel = DeviceSelector.fromSerialNumber(serial)
        listOf(
            "cmd location set-location-enabled true" to "",
            "cmd bluetooth_manager enable" to "",
            "cmd bluetooth_manager wait-for-state:STATE_ON" to "",
            "dumpsys bluetooth_manager | grep 'Bonded devices:'" to "Bonded devices: $bondedCount\n",
            "settings get secure bluetooth_address" to "$GLASSES_MAC\n",
          )
          .forEach { (cmd, out) -> adbSession.deviceServices.configureShellCommand(sel, cmd, out) }
      }
      configureGlasses(initialGlassesSerial, bondedCount = 1)
      val checkCmd = "am broadcast -a $COMPANION_PKG.CHECK_BOND_STATE --es address \"$GLASSES_MAC\" -p $COMPANION_PKG"
      val phone1Sel = DeviceSelector.fromSerialNumber(phone1Serial)
      adbSession.deviceServices.configureShellCommand(phone1Sel, checkCmd, "Broadcast completed: result=-1, data=\"TRULY_BONDED\"\n")
      adbSession.deviceServices.configureShellCommand(phone1Sel, UNPAIR_COMMAND, "")
      val phone2Sel = DeviceSelector.fromSerialNumber(phone2Serial)
      listOf(
          checkCmd to "Broadcast completed: result=-1, data=\"NOT_TRULY_BONDED\"\n",
          UNPAIR_COMMAND to "",
          "pm list packages com.google.android.glasses" to "package:$COMPANION_PKG\npackage:com.google.android.glasses.core\n",
          "settings get secure bluetooth_address" to "11:22:33:44:55:66\n",
          "pm grant $COMPANION_PKG android.permission.NEARBY_WIFI_DEVICES" to "",
          "pm grant $COMPANION_PKG android.permission.BLUETOOTH_CONNECT" to "",
          "pm grant com.google.android.glasses.core android.permission.ACCESS_FINE_LOCATION" to "",
          "cmd location set-location-enabled true" to "",
          "cmd bluetooth_manager enable" to "",
          "cmd bluetooth_manager wait-for-state:STATE_ON" to "",
          "monkey -p $COMPANION_PKG -c android.intent.category.LAUNCHER 1" to "",
          "cmd companiondevice disassociate 0 $COMPANION_PKG --mac-address $GLASSES_MAC" to "",
          "cmd companiondevice associate 0 $COMPANION_PKG --mac-address $GLASSES_MAC --profile android.app.role.COMPANION_DEVICE_GLASSES" to
            "",
          ASSISTED_PAIR_COMMAND to "",
          "dumpsys window displays" to "  mCurrentFocus=Window{1 u0 $COMPANION_PKG/$COMPANION_PKG.MainActivity}\n",
          "am broadcast -a $COMPANION_PKG.GET_PAIRING_STATE -p $COMPANION_PKG" to "Broadcast completed: result=-1, data=\"state=PAIRED\"\n",
        )
        .forEach { (cmd, out) -> adbSession.deviceServices.configureShellCommand(phone2Sel, cmd, out) }

      val postUnpairPhone1Cmds = AtomicReference<List<String>>(emptyList())
      val postUnpairPhone2Cmds = AtomicReference<List<String>>(emptyList())
      val fakeProcess = mock<Process> { on { onExit() } doReturn CompletableFuture<Process>() }
      val fakeConn =
        mock<AvdManagerConnection> {
          on { wipeUserData(any()) } doReturn true
          onBlocking { startAvdProcess(anyOrNull(), any(), any(), any()) } doAnswer
            { inv ->
              postUnpairPhone1Cmds.set(adbSession.shellCommandsSentTo(phone1Serial))
              postUnpairPhone2Cmds.set(adbSession.shellCommandsSentTo(phone2Serial))
              avdManager.startAvd(inv.getArgument(1), inv.getArgument(3))
              configureGlasses("emulator-${avdManager.runningDevices.last().port}", bondedCount = 0)
              fakeProcess
            }
        }
      AvdManagerConnection.setConnectionFactory { _, _ -> fakeConn }

      val wizard = GlassesPairingWizard(null, wizardScope, plugin.devices, null, DefaultGlassesPairer, initialPhoneHandle = phone2)
      val createdUi = TestComposeWizard { with(wizard) { SelectGlassesPage() } }.also { ui = it }
      composeTestRule.setContent { createdUi.Content() }

      composeTestRule.onNodeWithText("Fake Device 3").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntilAtLeastOneExists(hasText("Fake Device 3 is already paired"), 10_000)

      composeTestRule.onNodeWithText("Unpair and Retry").assertIsEnabled().performClick()
      composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Fake Device 2 with Fake Device 3"), 15_000)
      assertThat(postUnpairPhone1Cmds.get()).contains(UNPAIR_COMMAND)
      assertThat(postUnpairPhone2Cmds.get()).contains(checkCmd)
      assertThat(postUnpairPhone2Cmds.get()).doesNotContain(UNPAIR_COMMAND)
    } finally {
      ui?.close()
      AvdManagerConnection.resetConnectionFactory()
      avdManager.close()
      adbSession.closeAndJoin()
      wizardScope.cancel()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun testWizardAndShowCore_requireExactlyOneDeviceHandle() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val lockService = service<GlassesPairingLockService>()
    try {
      val phone = connectedTestDevice("p1", "emulator-5554", "Pixel 9", DeviceType.HANDHELD, coroutineScope)
      val glasses = connectedTestDevice("g1", "emulator-5556", "Audio glasses", DeviceType.AI_GLASSES, coroutineScope)
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, glasses))

      for ((g, p) in listOf(glasses to phone, null to null)) {
        assertFailsWith<IllegalArgumentException> {
          GlassesPairingWizard(null, coroutineScope, devicesFlow, initialGlassesHandle = g, initialPhoneHandle = p)
        }
        var factoryCalled = false
        withContext(Dispatchers.EDT) {
          assertFailsWith<IllegalArgumentException> {
            GlassesPairingWizard.showCore(null, null, devicesFlow, g, p) { _, _, _, _, _, _ ->
              factoryCalled = true
              TestWizardController()
            }
          }
        }
        assertThat(factoryCalled).isFalse()
        assertThat(lockService.isWizardOpen.value).isFalse()
      }
    } finally {
      coroutineScope.cancel()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
  @Test
  fun testPairGlasses_singleHandleFlowClosedOnComplete_writesBothIniFiles() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val avdRoot = temporaryDirectoryRule.newPath()
    val phoneInfo = makeAvdInfo(avdRoot, 1, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
    val glassesInfo = makeAvdInfo(avdRoot, 2, tag = SystemImageTags.AI_GLASSES_TAG)
    val fixture = createProvisionerHandlesFixture(avdRoot, Dispatchers.IO, phoneInfo, glassesInfo)
    var ui: TestComposeWizard? = null
    try {
      val (phone, glasses) = fixture.handles
      val pairer = pairerEmitting { g, p, onMacRetrieved ->
        onMacRetrieved("00:11:22:33:44:55")
        PairingState.Complete(p.state.properties.title, g.state.properties.title)
      }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      glasses.wizardProvider = { parent, proj, devices, g, p ->
        GlassesPairingWizard.showCore(parent, proj, devices, g, p, pairer, { true }) { _, _, _, _, _, content ->
          TestComposeWizard { content() }
            .also {
              ui = it
              testWizard.complete(it)
            }
          controller
        }
      }
      val pairJob = coroutineScope.async { glasses.pairGlasses(null, null) }
      val createdUi = testWizard.await()
      composeTestRule.setContent { createdUi.Content() }

      // Single-handle launch via pairGlasses + selecting phone + closing window [x] in Complete writes both .ini files.
      composeTestRule.waitUntilAtLeastOneExists(hasText("Fake Device 1"), 10_000)
      composeTestRule.onNodeWithText("Fake Device 1").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Fake Device 1 with Fake Device 2"), 10_000)
      controller.close(false)

      assertThat(pairJob.await()).isTrue()
      assertThat(Files.readAllLines(phoneInfo.dataFolderPath.resolve("user-settings.ini")))
        .contains("${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}1=00:11:22:33:44:55")
      assertThat(Files.readAllLines(glassesInfo.dataFolderPath.resolve("user-settings.ini")))
        .contains("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1=${phone.id}")
    } finally {
      ui?.close()
      fixture.close()
      coroutineScope.cancel()
    }
  }

  @Test
  fun testSelectDevicePage_resolvesAllPickerStringsFromAvdBundle() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    var wizard: TestComposeWizard? = null
    try {
      val phone = makePickerPhone(coroutineScope, "p1", "Pixel 9", connected = false)
      val glasses = FakeDeviceProvisionerPlugin.FakeDeviceHandle("g1", coroutineScope, makeGlassesState())
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(glasses))
      val glassesWizard =
        GlassesPairingWizard(
          project = null,
          coroutineScope = coroutineScope,
          devicesFlow = devicesFlow,
          initialGlassesHandle = glasses,
          pairer = mock<GlassesPairer>(),
          isCompatible = { true },
        )
      val createdWizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }.also { wizard = it }

      composeTestRule.setContent { createdWizard.Content() }

      composeTestRule.onNodeWithText(AvdBundle.message("glasses.pairing.no.phones.title")).assertIsDisplayed()
      composeTestRule.onNodeWithText(AvdBundle.message("glasses.pairing.no.phones.message")).assertIsDisplayed()
      composeTestRule.onNodeWithText(AvdBundle.message("glasses.pairing.create.phone.link")).assertIsDisplayed()

      devicesFlow.value = listOf(phone, glasses)
      composeTestRule.waitForIdle()

      assertThat(AvdBundle.message("glasses.pairing.select.phone.title")).isEqualTo("Select a phone to pair")
      composeTestRule.onNodeWithText("Select a phone to pair").assertIsDisplayed()
      composeTestRule.onNodeWithText("Select a device to pair").assertDoesNotExist()
      composeTestRule.onNodeWithText(AvdBundle.message("glasses.pairing.create.phone.new.link")).assertIsDisplayed()
    } finally {
      wizard?.close()
      coroutineScope.cancel()
    }
  }

  @Test
  fun testSelectGlassesPage_resolvesAllPickerStringsFromAvdBundle() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    var wizard: TestComposeWizard? = null
    try {
      val phone = makePickerPhone(coroutineScope, "p1", "Pixel 9", connected = false)
      val glasses =
        FakeGlassesInteractivePairableDeviceHandle(FakeDeviceProvisionerPlugin.FakeDeviceHandle("g1", coroutineScope, makeGlassesState()))
      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone))
      val glassesWizard =
        GlassesPairingWizard(
          project = null,
          coroutineScope = coroutineScope,
          devicesFlow = devicesFlow,
          initialGlassesHandle = null,
          pairer = mock<GlassesPairer>(),
          isCompatible = { true },
          initialPhoneHandle = phone,
        )
      val createdWizard = TestComposeWizard { with(glassesWizard) { SelectGlassesPage() } }.also { wizard = it }

      composeTestRule.setContent { createdWizard.Content() }

      composeTestRule.onNodeWithText(AvdBundle.message("glasses.pairing.no.glasses.title")).assertIsDisplayed()
      composeTestRule.onNodeWithText(AvdBundle.message("glasses.pairing.no.glasses.message")).assertIsDisplayed()
      composeTestRule.onNodeWithText(AvdBundle.message("glasses.pairing.create.glasses.link")).assertIsDisplayed()

      devicesFlow.value = listOf(phone, glasses)
      composeTestRule.waitForIdle()

      val createNewGlassesLink = AvdBundle.message("glasses.pairing.create.glasses.new.link")
      assertThat(createNewGlassesLink).isEqualTo("Create a new compatible Glasses device")
      composeTestRule.onNodeWithText(AvdBundle.message("glasses.pairing.select.glasses.title")).assertIsDisplayed()
      composeTestRule.onNodeWithText(createNewGlassesLink).assertIsDisplayed()

      val props = Properties()
      checkNotNull(AvdBundle::class.java.getResourceAsStream("/messages/AvdBundle.properties")) {
          "AvdBundle.properties resource must be packaged in module resources"
        }
        .use { props.load(it) }
      val expectedPickerKeys =
        listOf(
          "glasses.pairing.select.phone.title",
          "glasses.pairing.no.phones.title",
          "glasses.pairing.no.phones.message",
          "glasses.pairing.create.phone.link",
          "glasses.pairing.create.phone.new.link",
          "glasses.pairing.select.glasses.title",
          "glasses.pairing.no.glasses.title",
          "glasses.pairing.no.glasses.message",
          "glasses.pairing.create.glasses.link",
          "glasses.pairing.create.glasses.new.link",
        )
      assertThat(props.stringPropertyNames()).containsAllIn(expectedPickerKeys)
    } finally {
      wizard?.close()
      coroutineScope.cancel()
    }
  }

  private inner class PickerTestEnv(val testScope: TestScope, val scope: CoroutineScope) {
    private val dialogCountRef = AtomicInteger(0)
    private val unpairCountRef = AtomicInteger(0)

    val dialogCount: Int
      get() = dialogCountRef.get()

    val unpairCount: Int
      get() = unpairCountRef.get()

    @Volatile var onDialog: () -> Unit = {}
    val dialogAnswers = ArrayDeque<Int>()
    val wizards = mutableListOf<TestComposeWizard>()
    val completePairer = pairerEmitting { g, p, onMac ->
      onMac("AA:BB:CC:DD:EE:FF")
      PairingState.Complete(p.state.properties.title, g.state.properties.title)
    }

    fun nextDialog(): Int {
      dialogCountRef.incrementAndGet()
      onDialog()
      return dialogAnswers.removeFirstOrNull() ?: Messages.NO
    }

    fun phone(id: String, model: String, connected: Boolean = true, paired: List<DeviceId> = emptyList()) =
      makePickerPhone(scope, id, model, connected, paired)

    fun rawGlasses(id: String, paired: DeviceId? = null, model: String = "Audio glasses") =
      FakeDeviceProvisionerPlugin.FakeDeviceHandle(id, scope, makeGlassesState(paired, model))

    fun glasses(raw: DeviceHandle) = FakeGlassesInteractivePairableDeviceHandle(raw) { unpairCountRef.incrementAndGet() }

    fun glasses(id: String, paired: DeviceId? = null, model: String = "Audio glasses") = glasses(rawGlasses(id, paired, model))

    fun wizard(d: Flow<List<DeviceHandle>>, g: DeviceHandle? = null, p: DeviceHandle? = null, pairer: GlassesPairer = completePairer) =
      GlassesPairingWizard(null, scope, d, g, pairer, { true }, initialPhoneHandle = p)

    fun showPicker(w: GlassesPairingWizard, glassesPage: Boolean = false): TestComposeWizard {
      val ui = TestComposeWizard { with(w) { if (glassesPage) SelectGlassesPage() else SelectDevicePage() } }
      wizards.add(ui)
      composeTestRule.setContent { ui.Content() }
      return ui
    }
  }

  private fun runPickerTest(block: suspend PickerTestEnv.() -> Unit) = runTest {
    val env = PickerTestEnv(this, CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler)))
    val prev = TestDialogManager.setTestDialog(TestDialog { env.nextDialog() })
    try {
      env.block()
    } finally {
      env.wizards.forEach { it.close() }
      TestDialogManager.setTestDialog(prev)
      env.scope.cancel()
    }
  }

  @Test
  fun testSelectDevicePage_reactivePairedSubtitleAndUnpairedSkipsWarning() = runPickerTest {
    // Current companion phone is disabled until pairedPhoneId clears; unpaired glasses then pair with another phone without warning.
    val pairedPhone = phone("p_paired", "Pixel Alpha")
    val busyPhone = phone("p_busy", "Pixel Beta", paired = listOf(DeviceId("Test", false, "id=other_g")))
    val raw = rawGlasses("g1", pairedPhone.id)
    val interactive = glasses(raw)
    val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(pairedPhone, interactive))
    showPicker(wizard(devicesFlow, interactive))
    composeTestRule.waitUntilAtLeastOneExists(hasText("Already paired to these glasses"), 10_000)
    composeTestRule.onNodeWithText("Google Pixel Alpha").performClick()
    composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
    raw.stateFlow.value = makeGlassesState()
    composeTestRule.waitUntilDoesNotExist(hasText("Already paired to these glasses"), 10_000)
    composeTestRule.onNodeWithText("Next").assertIsEnabled()
    devicesFlow.value = listOf(busyPhone, interactive)
    composeTestRule.waitUntilAtLeastOneExists(hasText("Google Pixel Beta"), 10_000)
    composeTestRule.onNodeWithText("Google Pixel Beta").performClick()
    composeTestRule.onNodeWithText("Next").performClick()
    composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Google Pixel Beta with Google Audio glasses"), 10_000)
    assertThat(dialogCount).isEqualTo(0)
    assertThat(unpairCount).isEqualTo(0)
  }

  @Test
  fun testSelectDevicePage_pairedNonInteractiveGlasses_skipsWarningAndHidesRetry() = runPickerTest {
    // Non-interactive paired glasses cannot be wiped by Studio, so Next skips the pre-wipe prompt and PairPage hides Unpair and Retry.
    val nonInteractive = rawGlasses("g2", DeviceId("Test", false, "p_old"))
    val errPairer = pairerEmitting { g, _, _ ->
      PairingState.Error("${g.state.properties.title} is already paired", "Wipe data first.", offerUnpairAndRetry = true)
    }
    showPicker(wizard(MutableStateFlow(listOf(phone("p1", "Pixel Beta"), nonInteractive)), nonInteractive, pairer = errPairer))
    composeTestRule.onNodeWithText("Google Pixel Beta").performClick()
    composeTestRule.onNodeWithText("Next").performClick()
    composeTestRule.waitUntilAtLeastOneExists(hasText("Google Audio glasses is already paired"), 10_000)
    assertThat(dialogCount).isEqualTo(0)
    composeTestRule.onNodeWithText("Unpair and Retry").assertDoesNotExist()
  }

  @Test
  fun testSelectDevicePage_defaultSelectionAndRepairConfirmationReentrancy() = runPickerTest {
    // Default selection prefers connected unpaired phones; double-Next shows one dialog, page change aborts unpair, confirm unpairs once.
    val pairedPhone = phone("p_paired", "Pixel Alpha")
    val busyPhone = phone("p_busy", "Pixel Beta", paired = listOf(DeviceId("Test", false, "id=other_g")))
    val freeConnected = phone("p_free", "Pixel Gamma")
    val pairedGlasses = glasses("g1", pairedPhone.id)
    val devices = listOf(pairedPhone, busyPhone, freeConnected, phone("p_off", "Pixel Delta", connected = false), pairedGlasses)
    val w = wizard(MutableStateFlow(devices), pairedGlasses)
    val ui = showPicker(w)
    composeTestRule.waitForIdle()
    assertThat(w.phoneHandle).isEqualTo(freeConnected)

    dialogAnswers.addAll(listOf(Messages.NO, Messages.YES, Messages.YES))
    composeTestRule.onNodeWithText("Google Pixel Beta").performClick()
    composeTestRule.waitForIdle()
    withContext(Dispatchers.EDT) {
      ui.performAction(ui.nextAction)
      ui.performAction(ui.nextAction)
    }
    composeTestRule.waitUntil(10_000) { dialogCount >= 1 }
    withContext(Dispatchers.EDT) {}
    assertThat(dialogCount).isEqualTo(1)
    assertThat(unpairCount).isEqualTo(0)

    onDialog = { ui.pushPage {} }
    withContext(Dispatchers.EDT) { ui.performAction(ui.nextAction) }
    composeTestRule.waitUntil(10_000) { dialogCount >= 2 }
    withContext(Dispatchers.EDT) {}
    assertThat(unpairCount).isEqualTo(0)
    assertThat(ui.pageStackSize()).isEqualTo(2)

    withContext(Dispatchers.EDT) { ui.popPage() }
    onDialog = {}
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Next").performClick()
    composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Google Pixel Beta with Google Audio glasses"), 10_000)
    assertThat(dialogCount).isEqualTo(3)
    assertThat(unpairCount).isEqualTo(1)

    // Closing the wizard while the confirmation dialog is open cancels the pending unpair even if the user clicks YES.
    dialogAnswers.addLast(Messages.YES)
    val closingWizard = showPicker(wizard(MutableStateFlow(devices), pairedGlasses))
    composeTestRule.waitForIdle()
    onDialog = { closingWizard.close() }
    withContext(Dispatchers.EDT) { closingWizard.performAction(closingWizard.nextAction) }
    composeTestRule.waitUntil(10_000) { dialogCount >= 4 }
    withContext(Dispatchers.EDT) {}
    assertThat(unpairCount).isEqualTo(1)
    assertThat(closingWizard.pageStackSize()).isEqualTo(1)
  }

  @Test
  fun testSelectDevicePage_phoneOnlyPairing_disablesOwnerReactsAndUnpairsOnSwitch() = runPickerTest {
    // When only phoneA's pairedGlassesInfos lists glasses, SelectDevicePage disables phoneA, reacts to state updates, and warns.
    dialogAnswers.addLast(Messages.YES)
    val asymGlasses = glasses("g_asym")
    val phoneA = phone("p_a", "Pixel Alpha", paired = listOf(asymGlasses.id))
    val phoneB = phone("p_b", "Pixel Beta")
    val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phoneA, asymGlasses))
    val w = wizard(devicesFlow, asymGlasses).also(::showPicker)
    composeTestRule.waitUntilAtLeastOneExists(hasText("Already paired to these glasses"), 10_000)
    composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
    phoneA.stateFlow.value = phone("p_a", "Pixel Alpha").state
    composeTestRule.waitUntilDoesNotExist(hasText("Already paired to these glasses"), 10_000)
    composeTestRule.onNodeWithText("Next").assertIsEnabled()
    phoneA.stateFlow.value = phone("p_a", "Pixel Alpha", paired = listOf(asymGlasses.id)).state
    devicesFlow.value = listOf(phoneA, phoneB, asymGlasses)
    composeTestRule.waitUntilAtLeastOneExists(hasText("Google Pixel Beta"), 10_000)
    assertThat(w.phoneHandle).isEqualTo(phoneB)
    composeTestRule.onNodeWithText("Next").performClick()
    composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Google Pixel Beta with Google Audio glasses"), 10_000)
    assertThat(dialogCount).isEqualTo(1)
    assertThat(unpairCount).isEqualTo(1)
  }

  @Test
  fun testSelectGlassesPage_phoneOnlyPairing_disablesSamePhoneReactsAndWarnsOtherPhone() = runPickerTest {
    // When only phoneA's pairedGlassesInfos lists glasses, SelectGlassesPage disables them, reacts to updates, and shows the owner title.
    dialogAnswers.addLast(Messages.YES)
    val rawAsym = rawGlasses("g_asym")
    val asymGlasses = glasses(rawAsym)
    val freeGlasses = glasses("g_free", model = "Display glasses")
    val phoneA = phone("p_a", "Pixel Alpha", paired = listOf(asymGlasses.id))
    val phoneB = phone("p_b", "Pixel Beta")
    showPicker(wizard(MutableStateFlow(listOf(asymGlasses, phoneA)), p = phoneA), glassesPage = true)
    composeTestRule.waitUntilAtLeastOneExists(hasText("Already paired to this phone"), 10_000)
    composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
    phoneA.stateFlow.value = phone("p_a", "Pixel Alpha").state
    composeTestRule.waitUntilDoesNotExist(hasText("Already paired to this phone"), 10_000)
    composeTestRule.onNodeWithText("Next").assertIsEnabled()
    phoneA.stateFlow.value = phone("p_a", "Pixel Alpha", paired = listOf(asymGlasses.id)).state
    rawAsym.stateFlow.value = makeGlassesState(DeviceId("Test", false, "deleted_phone"))
    val otherWizard =
      wizard(MutableStateFlow(listOf(asymGlasses, freeGlasses, phoneA, phoneB)), p = phoneB).also { showPicker(it, glassesPage = true) }
    composeTestRule.waitUntilAtLeastOneExists(hasText("Paired to Google Pixel Alpha"), 10_000)
    assertThat(otherWizard.glassesHandle).isEqualTo(freeGlasses)
    composeTestRule.onNodeWithText("Google Audio glasses").performClick()
    composeTestRule.onNodeWithText("Next").performClick()
    composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Google Pixel Beta with Google Audio glasses"), 10_000)
    assertThat(dialogCount).isEqualTo(1)
    assertThat(unpairCount).isEqualTo(1)
  }

  @Test
  fun testSelectDevicePage_glassesOnlyPairingOnSibling_deprioritizesPhoneAndReactsToState() = runPickerTest {
    // Phones paired only via a sibling glasses' pairedPhoneId have isPaired = true and react to sibling stateFlow updates.
    val phoneAlpha = phone("p_alpha", "Pixel Alpha")
    val phoneBeta = phone("p_beta", "Pixel Beta")
    val phoneGamma = phone("p_gamma", "Pixel Gamma")
    val rawTarget = rawGlasses("g_target")
    val targetGlasses = glasses(rawTarget)
    val rawSibling1 = rawGlasses("g_sib1", model = "Display glasses")
    val sibling1 = glasses(rawSibling1)
    val rawSibling2 = rawGlasses("g_sib2", paired = phoneBeta.id, model = "Pro glasses")
    val sibling2 = glasses(rawSibling2)
    val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phoneBeta, phoneGamma, targetGlasses, sibling1, sibling2))
    val w = wizard(devicesFlow, targetGlasses).also(::showPicker)
    composeTestRule.waitForIdle()
    assertThat(w.phoneHandle).isEqualTo(phoneGamma)

    // Sibling1 pairs to Alpha (false -> true), sibling2 clears Beta (true -> false), and targetGlasses pairs to Gamma.
    rawSibling1.stateFlow.value = makeGlassesState(paired = phoneAlpha.id, model = "Display glasses")
    rawSibling2.stateFlow.value = makeGlassesState(paired = null, model = "Pro glasses")
    rawTarget.stateFlow.value = makeGlassesState(paired = phoneGamma.id)
    devicesFlow.value = listOf(phoneAlpha, phoneBeta, phoneGamma, targetGlasses, sibling1, sibling2)
    composeTestRule.waitForIdle()
    assertThat(w.phoneHandle).isEqualTo(phoneBeta)
  }

  @Test
  fun testSelectGlassesPage_phoneOnlyPairingOnOtherPhone_deprioritizesGlassesAndReactsToState() = runPickerTest {
    // Glasses paired only via another phone's pairedGlassesInfos have isPaired = true and react to phone stateFlow updates.
    val glassesAlpha = glasses("g_alpha", model = "Audio glasses")
    val glassesBeta = glasses("g_beta", model = "Display glasses")
    val glassesGamma = glasses("g_gamma", model = "Pro glasses")
    val targetPhone = phone("p_target", "Pixel Target")
    val otherPhone1 = phone("p_other1", "Pixel 1")
    val otherPhone2 = phone("p_other2", "Pixel 2", paired = listOf(glassesBeta.id))
    val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(glassesBeta, glassesGamma, targetPhone, otherPhone1, otherPhone2))
    val w = wizard(devicesFlow, p = targetPhone).also { showPicker(it, glassesPage = true) }
    composeTestRule.waitForIdle()
    assertThat(w.glassesHandle).isEqualTo(glassesGamma)

    otherPhone1.stateFlow.value = phone("p_other1", "Pixel 1", paired = listOf(glassesAlpha.id)).state
    otherPhone2.stateFlow.value = phone("p_other2", "Pixel 2").state
    targetPhone.stateFlow.value = phone("p_target", "Pixel Target", paired = listOf(glassesGamma.id)).state
    devicesFlow.value = listOf(glassesAlpha, glassesBeta, glassesGamma, targetPhone, otherPhone1, otherPhone2)
    composeTestRule.waitForIdle()
    assertThat(w.glassesHandle).isEqualTo(glassesBeta)
  }

  @Test
  fun testGlassesFirstEndToEndRepair_updatesNewPhoneAndClearsOldPhoneIni() = runPickerTest {
    dialogAnswers.addLast(Messages.YES)
    val avdRoot = temporaryDirectoryRule.newPath()
    val siblingIdStr = DeviceId(LocalEmulatorProvisionerPlugin.PLUGIN_ID, false, "path=${avdRoot.resolve("fake_avd_4.avd")}").toString()
    val idKey2 = "${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}2"
    val macKey2 = "${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}2"
    val (oldPhoneInfo, glassesInfo, newPhoneInfo) =
      createRepairAvdInfos(avdRoot, mapOf(idKey2 to siblingIdStr, macKey2 to "11:22:33:44:55:66"))
    val fixture = testScope.createProvisionerHandlesFixture(avdRoot, Dispatchers.IO, oldPhoneInfo, glassesInfo, newPhoneInfo)
    try {
      AvdManagerConnection.setConnectionFactory { _, _ -> mock { on { wipeUserData(any()) } doReturn true } }
      val (_, glasses, newPhone) = fixture.handles
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      glasses.wizardProvider = { parent, proj, devices, g, p ->
        GlassesPairingWizard.showCore(parent, proj, devices, g, p, completePairer, { true }) { _, _, _, _, _, content ->
          TestComposeWizard { content() }.also(wizards::add).also(testWizard::complete)
          controller
        }
      }
      val pairJob = scope.async { glasses.pairGlasses(null, null) }
      val createdUi = testWizard.await()
      composeTestRule.setContent { createdUi.Content() }
      composeTestRule.waitUntilAtLeastOneExists(hasText("Already paired to these glasses"), 10_000)
      assertThat(dialogCount).isEqualTo(0)
      composeTestRule.onNodeWithText("Fake Device 3").performClick()
      composeTestRule.onNodeWithText("Next").performClick()
      composeTestRule.waitUntilAtLeastOneExists(hasText("Successfully paired Fake Device 3 with Fake Device 2"), 10_000)
      assertThat(dialogCount).isEqualTo(1)
      composeTestRule.onNodeWithText("Finish").assertIsEnabled().performClick()
      wizards.single().awaitClose()
      controller.close(true)
      assertThat(pairJob.await()).isTrue()
      fun iniLines(info: AvdInfo) = Files.readAllLines(info.dataFolderPath.resolve("user-settings.ini"))
      assertThat(iniLines(oldPhoneInfo).none { it.contains(glasses.id.toString()) }).isTrue()
      assertThat(iniLines(oldPhoneInfo)).contains("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1=$siblingIdStr")
      assertThat(iniLines(oldPhoneInfo)).contains("${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}1=11:22:33:44:55:66")
      assertThat(iniLines(newPhoneInfo)).contains("${UserSettingsKey.PAIRED_GLASSES_AVD_MAC_PREFIX}1=AA:BB:CC:DD:EE:FF")
      assertThat(iniLines(glassesInfo)).contains("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1=${newPhone.id}")
    } finally {
      fixture.close()
      AvdManagerConnection.resetConnectionFactory()
    }
  }

  private fun createRepairAvdInfos(
    avdRoot: Path,
    extraOldPhoneSettings: Map<String, String> = emptyMap(),
  ): Triple<AvdInfo, AvdInfo, AvdInfo> {
    fun idStr(index: Int) =
      DeviceId(LocalEmulatorProvisionerPlugin.PLUGIN_ID, false, "path=${avdRoot.resolve("fake_avd_$index.avd")}").toString()
    val oldPhoneInfo =
      makeAvdInfo(
        avdRoot,
        1,
        tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_GLASSES_AVD_ID_PREFIX}1" to idStr(2)) + extraOldPhoneSettings,
      )
    val glassesInfo =
      makeAvdInfo(
        avdRoot,
        2,
        tag = SystemImageTags.AI_GLASSES_TAG,
        userSettings = mapOf("${UserSettingsKey.PAIRED_PHONE_AVD_ID_PREFIX}1" to idStr(1)),
      )
    val newPhoneInfo = makeAvdInfo(avdRoot, 3, tag = SystemImageTags.AI_GLASSES_COMPATIBLE_TAG)
    return Triple(oldPhoneInfo, glassesInfo, newPhoneInfo)
  }

  private fun makePickerPhone(
    scope: CoroutineScope,
    id: String,
    model: String,
    connected: Boolean,
    pairedGlassesIds: List<DeviceId> = emptyList(),
  ): FakeDeviceProvisionerPlugin.FakeDeviceHandle {
    val props = DeviceProperties.buildForTest {
      icon = EmptyIcon.DEFAULT
      manufacturer = "Google"
      this.model = model
      deviceType = DeviceType.HANDHELD
      androidVersion = AndroidVersion(36, 1)
      pairedGlassesInfos = pairedGlassesIds.map { PairedGlassesInfo(it, null) }
    }
    val state =
      if (connected) DeviceState.Connected(props, isTransitioning = false, isReady = true, status = "Online", connectedDevice = mock())
      else DeviceState.Disconnected(props)
    return FakeDeviceProvisionerPlugin.FakeDeviceHandle(id, scope, state)
  }

  private fun makeGlassesState(paired: DeviceId? = null, model: String = "Audio glasses", connected: Boolean = false): DeviceState {
    val props = DeviceProperties.buildForTest {
      icon = EmptyIcon.DEFAULT
      manufacturer = "Google"
      this.model = model
      deviceType = DeviceType.AI_GLASSES
      androidVersion = AndroidVersion(36, 1)
      pairedPhoneId = paired
    }
    return if (connected) DeviceState.Connected(props, isTransitioning = false, isReady = true, status = "Online", connectedDevice = mock())
    else DeviceState.Disconnected(props)
  }

  private fun pairerEmitting(stateFor: (DeviceHandle, DeviceHandle, (String) -> Unit) -> PairingState): GlassesPairer =
    object : GlassesPairer {
      override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMac: (String) -> Unit) = flow { emit(stateFor(g, p, onMac)) }
    }

  private fun mockAndroidSdks(avdRoot: Path) {
    val mockSdkHandler = mock<AndroidSdkHandler> { on { location } doReturn avdRoot }
    val mockSdks = mock<AndroidSdks> { on { tryToChooseSdkHandler() } doReturn mockSdkHandler }
    ApplicationManager.getApplication().replaceService(AndroidSdks::class.java, mockSdks, disposableRule.disposable)
  }

  private fun TestScope.createProvisionerHandlesFixture(
    avdRoot: Path = temporaryDirectoryRule.newPath(),
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    vararg infos: AvdInfo,
  ): ProvisionerHandlesFixture {
    mockAndroidSdks(avdRoot)
    for (info in infos) {
      Files.createDirectories(info.dataFolderPath)
      Files.write(info.dataFolderPath.resolve("user-settings.ini"), info.userSettings.map { "${it.key}=${it.value}" })
    }
    val handleScope = backgroundScope.createChildScope()
    val handlesFlow = MutableStateFlow<List<StudioLocalEmulatorDeviceHandle>>(emptyList())
    val scanner =
      object : AbstractAvdScanner(handleScope) {
        override fun scanAvds(): List<AvdInfo> = emptyList()

        override fun logError(message: String, exception: Throwable) = throw exception
      }
    val handles = infos.map { info ->
      StudioLocalEmulatorDeviceHandle(
        null,
        LocalEmulatorDeviceHandle(testContext(this), scanner, handleScope, info),
        handlesFlow,
        MutableStateFlow(emptySet()),
        ioDispatcher,
        Dispatchers.EDT,
      )
    }
    handlesFlow.value = handles
    return ProvisionerHandlesFixture(handleScope, handles, handlesFlow, MutableStateFlow(handles))
  }
}

private class ProvisionerHandlesFixture(
  private val handleScope: CoroutineScope,
  val handles: List<StudioLocalEmulatorDeviceHandle>,
  val handlesFlow: MutableStateFlow<List<StudioLocalEmulatorDeviceHandle>>,
  val devicesFlow: MutableStateFlow<List<DeviceHandle>>,
) {
  fun close() = handleScope.cancel()
}

private class TestWizardController : WizardController {
  val completion = CompletableDeferred<Boolean>()
  var showCalled = false

  override suspend fun show(): Boolean {
    showCalled = true
    return completion.await()
  }

  fun close(result: Boolean) {
    completion.complete(result)
  }
}

private class TestTracker : UsageTrackerWriter() {
  val events = CopyOnWriteArrayList<GlassesPairingEvent.EventKind>()

  override fun logDetails(logEvent: ClientAnalytics.LogEvent.Builder) {}

  override fun processEvent(studioEvent: AndroidStudioEvent.Builder): Builder {
    if (studioEvent.kind == AndroidStudioEvent.EventKind.GLASSES_PAIRING_EVENT) {
      events.add(studioEvent.glassesPairingEvent.kind)
    }

    return studioEvent
  }

  override fun close() {}

  override fun flush() {}
}

private class TestDeviceHandle(
  scope: CoroutineScope,
  val name: String,
  val activationDelay: Duration,
  val bootDelay: Duration = 0.seconds,
) :
  FakeDeviceProvisionerPlugin.FakeDeviceHandle(
    name,
    scope,
    initialState =
      DeviceState.Disconnected(
        DeviceProperties.buildForTest {
          model = name
          icon = EmptyIcon.DEFAULT
        }
      ),
  ) {
  override var activationAction: ActivationAction? =
    object : FakeDeviceProvisionerPlugin.FakeActivationAction() {
      override suspend fun activate() {
        delay(activationDelay)
        stateFlow.value =
          DeviceState.Connected(
            properties = state.properties,
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = true,
            isReady = false,
            status = "Online",
          )
        scope.launch {
          delay(bootDelay)
          stateFlow.value =
            DeviceState.Connected(
              properties = state.properties,
              connectedDevice = mock<ConnectedDevice>(),
              isTransitioning = false,
              isReady = true,
              status = "Online",
            )
        }
      }
    }
}

private fun createLaunchingState(phone: LaunchState, glasses: LaunchState) =
  PairingState.Launching(phoneName = "P", phoneLaunchState = phone, glassesName = "G", glassesLaunchState = glasses)

private class FakeGlassesInteractivePairableDeviceHandle(
  val delegate: DeviceHandle,
  pairEnabled: Boolean = true,
  unpairEnabled: Boolean = true,
  private val onUnpair: suspend () -> Unit = {},
) : GlassesInteractivePairableDeviceHandle, DeviceHandle by delegate {
  override val isPairGlassesEnabled = MutableStateFlow(pairEnabled)

  override suspend fun pairGlasses(parent: java.awt.Component?, project: com.intellij.openapi.project.Project?) = true

  override val isUnpairGlassesEnabled = MutableStateFlow(unpairEnabled)

  override suspend fun unpairGlasses(parent: java.awt.Component?) {
    onUnpair()
  }
}

private const val PHONE_SERIAL = "emulator-5554"
private const val GLASSES_SERIAL = "emulator-5556"
private const val GLASSES_MAC = "AA:BB:CC:DD:EE:FF"
private const val COMPANION_PKG = "com.google.android.glasses.companion"
private const val UNPAIR_COMMAND = "am broadcast -a $COMPANION_PKG.UNPAIR --es address \"$GLASSES_MAC\" -p $COMPANION_PKG"
private const val ASSISTED_PAIR_COMMAND =
  "am broadcast -a $COMPANION_PKG.ASSISTED_PAIR --es address \"$GLASSES_MAC\" --ez auto_cdm true --ez force true -p $COMPANION_PKG"

private fun FakeAdbSession.shellCommandsSentTo(serialNumber: String): List<String> {
  val selector = DeviceSelector.fromSerialNumber(serialNumber).toString()
  return (deviceServices.shellRequests + deviceServices.shellV2Requests).filter { it.deviceSelector == selector }.map { it.command }
}

private data class PairingDevices(val glasses: DeviceHandle, val phone: DeviceHandle)

private suspend fun connectPairingDevices(adbSession: FakeAdbSession, glassesBluetoothAddress: String): PairingDevices {
  adbSession.hostServices.devices =
    DeviceList(listOf(DeviceInfo(PHONE_SERIAL, AdbDeviceState.ONLINE), DeviceInfo(GLASSES_SERIAL, AdbDeviceState.ONLINE)), emptyList())
  val glassesSelector = DeviceSelector.fromSerialNumber(GLASSES_SERIAL)
  val phoneSelector = DeviceSelector.fromSerialNumber(PHONE_SERIAL)

  adbSession.deviceServices.configureShellCommand(glassesSelector, "cmd location set-location-enabled true", "")
  adbSession.deviceServices.configureShellCommand(glassesSelector, "cmd bluetooth_manager enable", "")
  adbSession.deviceServices.configureShellCommand(glassesSelector, "cmd bluetooth_manager wait-for-state:STATE_ON", "")
  adbSession.deviceServices.configureShellCommand(
    glassesSelector,
    "dumpsys bluetooth_manager | grep 'Bonded devices:'",
    "Bonded devices: 0\n",
  )
  adbSession.deviceServices.configureShellCommand(glassesSelector, "settings get secure bluetooth_address", glassesBluetoothAddress)

  adbSession.deviceServices.configureShellCommand(
    phoneSelector,
    "pm list packages com.google.android.glasses",
    "package:$COMPANION_PKG\npackage:com.google.android.glasses.core\n",
  )
  adbSession.deviceServices.configureShellCommand(phoneSelector, "settings get secure bluetooth_address", "11:22:33:44:55:66\n")
  listOf(
      "pm grant $COMPANION_PKG android.permission.NEARBY_WIFI_DEVICES",
      "pm grant $COMPANION_PKG android.permission.BLUETOOTH_CONNECT",
      "pm grant com.google.android.glasses.core android.permission.ACCESS_FINE_LOCATION",
      "cmd location set-location-enabled true",
      "cmd bluetooth_manager enable",
      "cmd bluetooth_manager wait-for-state:STATE_ON",
      "monkey -p $COMPANION_PKG -c android.intent.category.LAUNCHER 1",
      UNPAIR_COMMAND,
      ASSISTED_PAIR_COMMAND,
    )
    .forEach { adbSession.deviceServices.configureShellCommand(phoneSelector, it, "") }
  adbSession.deviceServices.configureShellCommand(
    phoneSelector,
    "dumpsys window displays",
    "  mCurrentFocus=Window{1 u0 $COMPANION_PKG/$COMPANION_PKG.MainActivity}\n",
  )
  adbSession.deviceServices.configureShellCommand(
    phoneSelector,
    "am broadcast -a $COMPANION_PKG.GET_PAIRING_STATE -p $COMPANION_PKG",
    "Broadcast completed: result=-1, data=\"state=PAIRED\"\n",
  )

  val phone =
    FakeDeviceProvisionerPlugin.FakeDeviceHandle(
      "p1",
      adbSession.scope,
      DeviceState.Connected(
        properties =
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Pixel 9"
            deviceType = DeviceType.HANDHELD
            androidVersion = AndroidVersion(36, 1)
          },
        isTransitioning = false,
        isReady = true,
        status = "Connected",
        connectedDevice = adbSession.connectedDevicesTracker.waitForDevice(PHONE_SERIAL),
      ),
    )
  val glasses =
    FakeDeviceProvisionerPlugin.FakeDeviceHandle(
      "g1",
      adbSession.scope,
      DeviceState.Connected(
        properties =
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Audio glasses"
            deviceType = DeviceType.AI_GLASSES
            androidVersion = AndroidVersion(36, 1)
          },
        isTransitioning = false,
        isReady = true,
        status = "Connected",
        connectedDevice = adbSession.connectedDevicesTracker.waitForDevice(GLASSES_SERIAL),
      ),
    )
  return PairingDevices(glasses = glasses, phone = phone)
}
