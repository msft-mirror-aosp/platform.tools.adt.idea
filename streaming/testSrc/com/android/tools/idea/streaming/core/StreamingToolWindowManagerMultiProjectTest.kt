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
package com.android.tools.idea.streaming.core

import com.android.sdklib.deviceprovisioner.DeactivationAction
import com.android.sdklib.deviceprovisioner.DeviceAction
import com.android.sdklib.deviceprovisioner.DeviceActionDisabledException
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceProvisioner
import com.android.testutils.waitForCondition
import com.android.tools.idea.deviceprovisioner.DeviceProvisionerService
import com.android.tools.idea.streaming.DeviceMirroringSettings
import com.android.tools.idea.streaming.MirroringManager
import com.android.tools.idea.streaming.MirroringState
import com.android.tools.idea.streaming.RUNNING_DEVICES_TOOL_WINDOW_ID
import com.android.tools.idea.streaming.device.FakeScreenSharingAgentRule
import com.android.tools.idea.testing.AndroidExecutorsRule
import com.android.tools.idea.testing.DisposerExplorer
import com.android.tools.idea.testing.override
import com.android.tools.idea.testing.ui.createFakeToolWindow
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.replaceService
import com.intellij.ui.content.ContentManager
import icons.StudioIcons
import java.awt.Dimension
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Tests for [StreamingToolWindowManager] involving two projects. */
@RunsInEdt
class StreamingToolWindowManagerMultiProjectTest {

  private val agentRule = FakeScreenSharingAgentRule()
  private val project2Rule = ProjectRule()
  private val androidExecutorsRule = AndroidExecutorsRule(workerThreadExecutor = Executors.newCachedThreadPool())
  @get:Rule val ruleChain = RuleChain(agentRule, project2Rule, androidExecutorsRule, EdtRule())

  private val windowFactory: StreamingToolWindowFactory by lazy { StreamingToolWindowFactory() }
  private val toolWindow1: ToolWindow by lazy { createToolWindow(project1) }
  private val toolWindow2: ToolWindow by lazy { createToolWindow(project2) }
  private val contentManager1: ContentManager by lazy { toolWindow1.contentManager }
  private val contentManager2: ContentManager by lazy { toolWindow2.contentManager }

  private val deviceMirroringSettings: DeviceMirroringSettings by lazy { DeviceMirroringSettings.getInstance() }

  private val project1: Project
    get() = agentRule.project

  private val project2: Project
    get() = project2Rule.project

  private val mirroringManager1
    get() = project1.service<MirroringManager>()

  private val mirroringManager2
    get() = project2.service<MirroringManager>()

  private val deviceProvisioner1
    get() = project1.service<DeviceProvisionerService>().deviceProvisioner

  private val deviceProvisioner2
    get() = project2.service<DeviceProvisionerService>().deviceProvisioner

  private val testRootDisposable
    get() = agentRule.disposable

  @Before
  fun setUp() {
    deviceMirroringSettings.confirmationDialogShown = true
  }

  @After
  fun tearDown() {
    Disposer.dispose(toolWindow1.disposable)
    Disposer.dispose(toolWindow2.disposable)
    dispatchAllEventsInIdeEventQueue() // Finish asynchronous processing triggered by hiding the tool window.
    deviceMirroringSettings.loadState(DeviceMirroringSettings()) // Reset device mirroring settings to defaults.
    service<DeviceClientRegistry>().clear()
  }

  @Test
  fun testCrossProjectMirroringSynchronization() {
    assertThat(toolWindow1.isVisible).isFalse()
    assertThat(contentManager1.contents).isEmpty()

    assertThat(mirroringManager1.mirroringHandles.value).isEmpty()

    agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    agentRule.connectDevice("Pixel 7", 33, Dimension(1080, 2400))
    waitForCondition(5.seconds) { deviceProvisioner1.devices.value.size == 2 }
    val pixel4Handle1 = deviceProvisioner1.devices.value.find { it.state.properties.model == "Pixel 4" }!!
    val pixel7Handle1 = deviceProvisioner1.devices.value.find { it.state.properties.model == "Pixel 7" }!!
    waitForCondition(2.seconds) { mirroringManager1.mirroringHandles.value.size == 2 }
    assertThat(mirroringManager1.mirroringHandles.value[pixel4Handle1]?.mirroringState).isEqualTo(MirroringState.INACTIVE)
    assertThat(mirroringManager1.mirroringHandles.value[pixel7Handle1]?.mirroringState).isEqualTo(MirroringState.INACTIVE)

    runBlocking { mirroringManager1.mirroringHandles.value[pixel4Handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName != null }
    assertThat(contentManager1.contents[0].displayName).contains(pixel4Handle1.state.properties.model)
    assertThat(contentManager1.selectedContent?.displayName).contains(pixel4Handle1.state.properties.model)
    assertThat(mirroringManager1.mirroringHandles.value[pixel4Handle1]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
    assertThat(mirroringManager1.mirroringHandles.value[pixel7Handle1]?.mirroringState).isEqualTo(MirroringState.INACTIVE)
    assertThat(toolWindow1.isVisible).isTrue()

    runBlocking { mirroringManager1.mirroringHandles.value[pixel7Handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager1.contents.size == 2 }
    assertThat(contentManager1.contents[1].displayName).contains(pixel7Handle1.state.properties.model)
    assertThat(contentManager1.selectedContent?.displayName).contains(pixel7Handle1.state.properties.model)
    assertThat(mirroringManager1.mirroringHandles.value[pixel7Handle1]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
    assertThat(mirroringManager1.mirroringHandles.value[pixel4Handle1]?.mirroringState).isEqualTo(MirroringState.ACTIVE)

    assertThat(toolWindow2.isVisible).isFalse()
    assertThat(contentManager2.contents).isEmpty()

    toolWindow2.show()
    // The same devices are shown in the second tool window.
    waitForCondition(5.seconds) { deviceProvisioner2.devices.value.size == 2 }
    val pixel4Handle2 = deviceProvisioner2.devices.value.find { it.state.properties.model == "Pixel 4" }!!
    val pixel7Handle2 = deviceProvisioner2.devices.value.find { it.state.properties.model == "Pixel 7" }!!
    waitForCondition(2.seconds) { contentManager2.contents.size == 2 }
    assertThat(contentManager2.contents.map { it.displayName }).containsExactly("Pixel 4 API 30", "Pixel 7 API 33")
    waitForCondition(1.seconds) { mirroringManager2.mirroringHandles.value.size == 2 }
    assertThat(mirroringManager2.mirroringHandles.value[pixel7Handle2]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
    assertThat(mirroringManager2.mirroringHandles.value[pixel4Handle2]?.mirroringState).isEqualTo(MirroringState.ACTIVE)

    // Stop mirroring of Pixel 4 from the second project and check that it is reflected in both projects.
    runBlocking { mirroringManager2.mirroringHandles.value[pixel4Handle2]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager2.contents.size == 1 }
    assertThat(mirroringManager2.mirroringHandles.value[pixel4Handle2]?.mirroringState).isEqualTo(MirroringState.INACTIVE)
    assertThat(mirroringManager2.mirroringHandles.value[pixel7Handle2]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 }
    assertThat(mirroringManager1.mirroringHandles.value[pixel4Handle1]?.mirroringState).isEqualTo(MirroringState.INACTIVE)
    assertThat(mirroringManager1.mirroringHandles.value[pixel7Handle1]?.mirroringState).isEqualTo(MirroringState.ACTIVE)

    // Start mirroring of Pixel 4 from the first project and check that it is reflected in both projects.
    runBlocking { mirroringManager1.mirroringHandles.value[pixel4Handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager1.contents.size == 2 } // The same devices are shown in the second tool window.
    assertThat(mirroringManager1.mirroringHandles.value[pixel4Handle1]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
    assertThat(mirroringManager1.mirroringHandles.value[pixel7Handle1]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
    waitForCondition(2.seconds) { contentManager2.contents.size == 2 } // The same devices are shown in the second tool window.
    assertThat(mirroringManager2.mirroringHandles.value[pixel4Handle2]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
    assertThat(mirroringManager2.mirroringHandles.value[pixel7Handle2]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
  }

  @Test
  fun testDeviceClientRegistryCleanupOnProjectClose() {
    val deviceClientRegistry = service<DeviceClientRegistry>()
    assertThat(toolWindow1.isVisible).isFalse()

    val pixel4 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    waitForCondition(5.seconds) { deviceProvisioner1.devices.value.size == 1 }
    val pixel4Handle1 = deviceProvisioner1.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager1.mirroringHandles.value.size == 1 }

    runBlocking { mirroringManager1.mirroringHandles.value[pixel4Handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName != null }
    val client = deviceClientRegistry.getDeviceClient(pixel4.serialNumber)!!
    assertThat(Disposer.isDisposed(client)).isFalse()

    // Initialize the second project's tool window without showing it and verify it adopts the active client.
    assertThat(toolWindow2.isVisible).isFalse()
    waitForCondition(5.seconds) { deviceProvisioner2.devices.value.size == 1 }
    val pixel4Handle2 = deviceProvisioner2.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager2.mirroringHandles.value[pixel4Handle2]?.mirroringState == MirroringState.ACTIVE }

    // Closing the first project keeps the device client alive while the second project is still open.
    Disposer.dispose(toolWindow1.disposable)
    dispatchAllEventsInIdeEventQueue()
    assertThat(deviceClientRegistry.containsClientFor(pixel4.serialNumber)).isTrue()
    assertThat(Disposer.isDisposed(client)).isFalse()

    toolWindow2.show()
    waitForCondition(2.seconds) { contentManager2.contents.size == 1 && contentManager2.contents[0].displayName != null }
    assertThat(contentManager2.contents[0].displayName).contains("Pixel 4")

    // Closing the last project disposes all device clients in the registry.
    Disposer.dispose(toolWindow2.disposable)
    dispatchAllEventsInIdeEventQueue()
    assertThat(deviceClientRegistry.isEmpty()).isTrue()
    assertThat(Disposer.isDisposed(client)).isTrue()
  }

  @Test
  fun testDisconnectWithHiddenSecondProject() {
    val deviceClientRegistry = service<DeviceClientRegistry>()
    assertThat(toolWindow1.isVisible).isFalse()
    assertThat(toolWindow2.isVisible).isFalse()

    val pixel4 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    waitForCondition(5.seconds) { deviceProvisioner1.devices.value.size == 1 && deviceProvisioner2.devices.value.size == 1 }
    val pixel4Handle1 = deviceProvisioner1.devices.value[0]
    val pixel4Handle2 = deviceProvisioner2.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager1.mirroringHandles.value.size == 1 && mirroringManager2.mirroringHandles.value.size == 1 }

    runBlocking { mirroringManager1.mirroringHandles.value[pixel4Handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName != null }
    waitForCondition(2.seconds) { mirroringManager2.mirroringHandles.value[pixel4Handle2]?.mirroringState == MirroringState.ACTIVE }
    assertThat(deviceClientRegistry.containsClientFor(pixel4.serialNumber)).isTrue()

    // Hide the first project's tool window too, then disconnect the device while both tool windows are hidden.
    toolWindow1.hide()
    waitForCondition(2.seconds) { !toolWindow1.isVisible }

    agentRule.disconnectDevice(pixel4)
    waitForCondition(2.seconds) { deviceClientRegistry.isEmpty() }
    waitForCondition(2.seconds) {
      mirroringManager1.mirroringHandles.value.isEmpty() && mirroringManager2.mirroringHandles.value.isEmpty()
    }
    waitForCondition(2.seconds) { toolWindow1.icon == INACTIVE_ICON && toolWindow2.icon == INACTIVE_ICON }

    // Showing the first tool window should display the empty state panel rather than a stale device tab.
    toolWindow1.show()
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName == null }
  }

  @Test
  fun testDisconnectWhileBothProjectsVisibleAndReconnect() {
    val deviceClientRegistry = service<DeviceClientRegistry>()
    assertThat(toolWindow1.isVisible).isFalse()
    toolWindow2.show()

    val serial = "pixel4-mp-visible"
    val pixel4 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280), serialNumber = serial)
    waitForCondition(5.seconds) { deviceProvisioner1.devices.value.size == 1 && deviceProvisioner2.devices.value.size == 1 }
    val pixel4Handle1 = deviceProvisioner1.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager1.mirroringHandles.value.size == 1 }

    runBlocking { mirroringManager1.mirroringHandles.value[pixel4Handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName != null }
    waitForCondition(2.seconds) { contentManager2.contents.size == 1 && contentManager2.contents[0].displayName != null }
    val client1 = deviceClientRegistry.getDeviceClient(serial)!!

    agentRule.disconnectDevice(pixel4)
    waitForCondition(2.seconds) { deviceClientRegistry.isEmpty() }
    assertThat(Disposer.isDisposed(client1)).isTrue()
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName == null }
    waitForCondition(2.seconds) { contentManager2.contents.size == 1 && contentManager2.contents[0].displayName == null }

    // Reconnecting promptly restores mirroring in both visible projects via recentDisconnections.
    agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280), serialNumber = serial)
    waitForCondition(5.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName != null }
    waitForCondition(5.seconds) { contentManager2.contents.size == 1 && contentManager2.contents[0].displayName != null }
    val client2 = deviceClientRegistry.getDeviceClient(serial)!!
    assertThat(client2).isNotSameAs(client1)
    assertThat(Disposer.isDisposed(client2)).isFalse()
  }

  @Test
  fun testDisconnectWithMixedVisibility() {
    val deviceClientRegistry = service<DeviceClientRegistry>()
    assertThat(toolWindow1.isVisible).isFalse()
    assertThat(toolWindow2.isVisible).isFalse()

    val pixel4 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    waitForCondition(5.seconds) { deviceProvisioner1.devices.value.size == 1 && deviceProvisioner2.devices.value.size == 1 }
    val pixel4Handle1 = deviceProvisioner1.devices.value[0]
    val pixel4Handle2 = deviceProvisioner2.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager1.mirroringHandles.value.size == 1 && mirroringManager2.mirroringHandles.value.size == 1 }

    // Start mirroring in project 1 (visible) while project 2 remains hidden.
    runBlocking { mirroringManager1.mirroringHandles.value[pixel4Handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName != null }
    waitForCondition(2.seconds) { mirroringManager2.mirroringHandles.value[pixel4Handle2]?.mirroringState == MirroringState.ACTIVE }

    agentRule.disconnectDevice(pixel4)
    waitForCondition(2.seconds) { deviceClientRegistry.isEmpty() }
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName == null }
    waitForCondition(2.seconds) {
      mirroringManager1.mirroringHandles.value.isEmpty() && mirroringManager2.mirroringHandles.value.isEmpty()
    }
    waitForCondition(2.seconds) { toolWindow1.icon == INACTIVE_ICON && toolWindow2.icon == INACTIVE_ICON }
  }

  @Test
  fun testExplicitStopAfterHiddenAdoption() {
    val deviceClientRegistry = service<DeviceClientRegistry>()
    assertThat(toolWindow1.isVisible).isFalse()

    val pixel4 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    waitForCondition(5.seconds) { deviceProvisioner1.devices.value.size == 1 }
    val pixel4Handle1 = deviceProvisioner1.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager1.mirroringHandles.value.size == 1 }

    runBlocking { mirroringManager1.mirroringHandles.value[pixel4Handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName != null }

    // Initialize project 2's tool window while hidden so it adopts the existing client via deviceConnected().
    assertThat(toolWindow2.isVisible).isFalse()
    waitForCondition(5.seconds) { deviceProvisioner2.devices.value.size == 1 }
    val pixel4Handle2 = deviceProvisioner2.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager2.mirroringHandles.value[pixel4Handle2]?.mirroringState == MirroringState.ACTIVE }

    // Explicitly stopping mirroring from project 1 deactivates project 2 and clears its live indicator.
    runBlocking { mirroringManager1.mirroringHandles.value[pixel4Handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { deviceClientRegistry.isEmpty() }
    waitForCondition(2.seconds) { mirroringManager2.mirroringHandles.value[pixel4Handle2]?.mirroringState == MirroringState.INACTIVE }
    waitForCondition(2.seconds) { toolWindow2.icon == INACTIVE_ICON }
  }

  @Test
  fun testPanelClosedInOneProjectDoesNotTriggerDuplicateDeactivationInOtherProject() {
    deviceMirroringSettings::activateOnConnection.override(true, testRootDisposable)
    val device = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    val deactivateCalls = AtomicInteger()
    val handle =
      object : DeviceHandle by device.handle {
        override val deactivationAction =
          object : DeactivationAction {
            override val presentation = MutableStateFlow(DeviceAction.Presentation("Stop", StudioIcons.Avd.STOP, enabled = true))

            override suspend fun deactivate() {
              deactivateCalls.incrementAndGet()
              throw DeviceActionDisabledException("Stop disabled")
            }
          }
      }
    replaceDeviceProvisioner(project1, handle)
    replaceDeviceProvisioner(project2, handle)

    toolWindow1.show()
    toolWindow2.show()
    waitForCondition(15.seconds) { contentManager1.contents.size == 1 && contentManager1.contents[0].displayName != null }
    waitForCondition(15.seconds) { contentManager2.contents.size == 1 && contentManager2.contents[0].displayName != null }
    waitForCondition(2.seconds) { mirroringManager1.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }
    waitForCondition(2.seconds) { mirroringManager2.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }

    // Closing the tab in project1 triggers deactivate() once, falls back to stopMirroring(), and closes project2's tab
    // without triggering a duplicate deactivate() call.
    contentManager1.removeContent(contentManager1.contents[0], true)

    waitForCondition(2.seconds) { mirroringManager1.mirroringHandles.value[handle]?.mirroringState == MirroringState.INACTIVE }
    waitForCondition(2.seconds) { mirroringManager2.mirroringHandles.value[handle]?.mirroringState == MirroringState.INACTIVE }
    waitForCondition(2.seconds) { contentManager2.contents.size == 1 && contentManager2.contents[0].displayName == null }
    val managers = DisposerExplorer.findAll { it is StreamingToolWindowManager }.map { it as StreamingToolWindowManager }
    waitForCondition(2.seconds) { managers.all { it.deactivatingClients.isEmpty() } }
    assertThat(deactivateCalls.get()).isEqualTo(1)
    assertThat(service<DeviceClientRegistry>().containsClientFor(device.serialNumber)).isFalse()
  }

  private fun replaceDeviceProvisioner(project: Project, vararg deviceHandles: DeviceHandle) {
    val provisioner = mock<DeviceProvisioner>()
    whenever(provisioner.devices).thenReturn(MutableStateFlow(deviceHandles.toList()))
    whenever(provisioner.templates).thenReturn(MutableStateFlow(emptyList()))
    val provisionerService = mock<DeviceProvisionerService>()
    whenever(provisionerService.deviceProvisioner).thenReturn(provisioner)
    project.replaceService(DeviceProvisionerService::class.java, provisionerService, testRootDisposable)
  }

  private fun createToolWindow(project: Project): ToolWindow =
    createFakeToolWindow(project, testRootDisposable, RUNNING_DEVICES_TOOL_WINDOW_ID, StudioIcons.Shell.ToolWindows.EMULATOR, windowFactory)
}
