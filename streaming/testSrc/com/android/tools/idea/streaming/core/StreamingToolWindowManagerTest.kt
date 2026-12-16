/*
 * Copyright (C) 2020 The Android Open Source Project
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

import com.android.adblib.DevicePropertyNames
import com.android.emulator.control.PaneEntry
import com.android.emulator.control.PaneEntry.PaneIndex
import com.android.sdklib.deviceprovisioner.DeactivationAction
import com.android.sdklib.deviceprovisioner.DeviceAction
import com.android.sdklib.deviceprovisioner.DeviceActionCanceledException
import com.android.sdklib.deviceprovisioner.DeviceActionDisabledException
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceProperties
import com.android.sdklib.deviceprovisioner.DeviceProvisioner
import com.android.sdklib.deviceprovisioner.DeviceState
import com.android.sdklib.deviceprovisioner.DeviceTemplate
import com.android.sdklib.deviceprovisioner.EditTemplateAction
import com.android.sdklib.deviceprovisioner.Reservation
import com.android.sdklib.deviceprovisioner.ReservationState
import com.android.sdklib.deviceprovisioner.TemplateActivationAction
import com.android.sdklib.deviceprovisioner.testing.LightweightDeviceProvisionerRule
import com.android.sdklib.internal.avd.ColdBoot
import com.android.sdklib.internal.avd.QuickBoot
import com.android.testutils.waitForCondition
import com.android.tools.adtui.actions.createTestEvent
import com.android.tools.adtui.actions.executeAction
import com.android.tools.adtui.actions.updateAndGetActionPresentation
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.HeadlessDialogRule
import com.android.tools.adtui.swing.PortableUiFontRule
import com.android.tools.adtui.swing.createModalDialogAndInteractWithIt
import com.android.tools.adtui.swing.findModelessDialog
import com.android.tools.adtui.swing.popup.FakeJBPopup
import com.android.tools.adtui.swing.popup.JBPopupRule
import com.android.tools.idea.adblib.AdbLibApplicationService
import com.android.tools.idea.avdmanager.AvdManagerConnection
import com.android.tools.idea.avdmanager.AvdScannerService
import com.android.tools.idea.avdmanager.RunningAvdTracker
import com.android.tools.idea.concurrency.AndroidExecutors
import com.android.tools.idea.deviceprovisioner.DeviceProvisionerService
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.protobuf.TextFormat
import com.android.tools.idea.run.DeviceHeadsUpListener
import com.android.tools.idea.streaming.DeviceMirroringSettings
import com.android.tools.idea.streaming.EmulatorSettings
import com.android.tools.idea.streaming.MirroringManager
import com.android.tools.idea.streaming.MirroringState
import com.android.tools.idea.streaming.RUNNING_DEVICES_TOOL_WINDOW_ID
import com.android.tools.idea.streaming.device.DeviceToolWindowPanel
import com.android.tools.idea.streaming.device.FakeScreenSharingAgentRule
import com.android.tools.idea.streaming.emulator.EmulatorController
import com.android.tools.idea.streaming.emulator.EmulatorToolWindowPanel
import com.android.tools.idea.streaming.emulator.EmulatorView
import com.android.tools.idea.streaming.emulator.FakeEmulator
import com.android.tools.idea.streaming.emulator.FakeEmulatorRule
import com.android.tools.idea.streaming.emulator.RunningEmulatorCatalog
import com.android.tools.idea.streaming.emulator.dialogs.BatteryDialog
import com.android.tools.idea.streaming.emulator.getEmptyObserver
import com.android.tools.idea.streaming.emulator.sendKeyEvent
import com.android.tools.idea.testing.AndroidExecutorsRule
import com.android.tools.idea.testing.DisposerExplorer
import com.android.tools.idea.testing.flags.overrideForTest
import com.android.tools.idea.testing.override
import com.android.tools.idea.testing.ui.FakeToolWindow
import com.android.tools.idea.testing.ui.createFakeToolWindow
import com.google.common.truth.Truth.assertThat
import com.intellij.icons.AllIcons
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.laf.UIThemeLookAndFeelInfoImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent.createEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSnapshotProvider
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.StackingPopupDispatcher
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.impl.InternalDecorator
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.IndexingTestUtil.Companion.waitUntilIndexesAreReady
import com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.replaceService
import com.intellij.ui.ExpandedItemListCellRendererWrapper
import com.intellij.ui.ExpandedItemRendererComponentWrapper
import com.intellij.ui.ListActions
import com.intellij.ui.UiInterceptors
import com.intellij.ui.content.ContentManager
import com.intellij.ui.popup.AbstractPopup
import com.intellij.ui.popup.PopupFactoryImpl
import com.intellij.ui.popup.list.ListPopupImpl
import com.intellij.ui.popup.list.buttonWidth
import com.intellij.util.ConcurrencyUtil.awaitQuiescence
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.UIUtil.dispatchAllInvocationEvents
import icons.StudioIcons
import java.awt.BorderLayout
import java.awt.Container
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ActionEvent
import java.awt.event.MouseEvent
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JViewport
import javax.swing.ListCellRenderer
import javax.swing.SwingConstants
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Tests for [StreamingToolWindowManager] and [StreamingToolWindowFactory]. */
@RunsInEdt
class StreamingToolWindowManagerTest {

  private val agentRule = FakeScreenSharingAgentRule()
  private val emulatorRule = FakeEmulatorRule()
  private val androidExecutorsRule = AndroidExecutorsRule(workerThreadExecutor = Executors.newCachedThreadPool())
  private val popupRule = JBPopupRule()
  private val provisionerRule = LightweightDeviceProvisionerRule(agentRule.fakeDeviceCreator) { AdbLibApplicationService.instance.session }

  @get:Rule
  val ruleChain =
    RuleChain(
      ApplicationRule(),
      ClipboardSynchronizationDisablementRule(),
      agentRule,
      provisionerRule,
      emulatorRule,
      androidExecutorsRule,
      EdtRule(),
      PortableUiFontRule(),
      HeadlessDialogRule(),
      popupRule,
    )

  private val windowFactory: StreamingToolWindowFactory by lazy { StreamingToolWindowFactory() }
  private val toolWindow: FakeToolWindow by lazy {
    createFakeToolWindow(project, testRootDisposable, RUNNING_DEVICES_TOOL_WINDOW_ID, StudioIcons.Shell.ToolWindows.EMULATOR, windowFactory)
  }

  private val contentManager: ContentManager
    get() = toolWindow.contentManager

  private val deviceMirroringSettings: DeviceMirroringSettings by lazy { DeviceMirroringSettings.getInstance() }

  private val project
    get() = agentRule.project

  private val testRootDisposable
    get() = agentRule.disposable

  private val dataContext: DataContext by lazy {
    SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(PlatformDataKeys.TOOL_WINDOW, toolWindow).build()
  }

  @Before
  fun setUp() {
    val mockUIThemeLookAndFeelInfo = mock<UIThemeLookAndFeelInfoImpl>()
    whenever(mockUIThemeLookAndFeelInfo.name).thenReturn("IntelliJ Light")
    val mockLafManager = mock<LafManager>()
    whenever(mockLafManager.currentUIThemeLookAndFeel).thenReturn(mockUIThemeLookAndFeelInfo)
    ApplicationManager.getApplication().replaceService(LafManager::class.java, mockLafManager, testRootDisposable)
    deviceMirroringSettings.confirmationDialogShown = true
    PairedDevicesLayoutStorage.getInstance().clear()
  }

  @After
  fun tearDown() {
    Disposer.dispose(toolWindow.disposable)
    dispatchAllEventsInIdeEventQueue() // Finish asynchronous processing triggered by hiding the tool window.
    deviceMirroringSettings.loadState(DeviceMirroringSettings()) // Reset device mirroring settings to defaults.
    service<DeviceClientRegistry>().clear()
    PairedDevicesLayoutStorage.getInstance().clear()
    waitUntilIndexesAreReady(project) // Wait for indexing activity to finish to avoid leaking threads.
  }

  @Test
  fun testTabManagement() {
    assertThat(contentManager.contents).isEmpty()

    val tempFolder = emulatorRule.avdRoot
    val tablet = emulatorRule.newEmulator(FakeEmulator.createTabletAvd(tempFolder))
    val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(tempFolder))
    val watch = emulatorRule.newEmulator(FakeEmulator.createWatchAvd(tempFolder))

    // The Running Devices tool window is closed.
    assertThat(toolWindow.isVisible).isFalse()

    // Start the tablet AVD in standalone mode.
    tablet.start(standalone = true)

    val runningEmulatorCatalog = RunningEmulatorCatalog.getInstance()
    runBlocking { runningEmulatorCatalog.updateNow().await() }
    assertThat(runningEmulatorCatalog.emulators.size).isEqualTo(1)
    dispatchAllInvocationEvents()
    assertThat(toolWindow.isVisible).isFalse() // Launching an AVD in standalone mode doesn't affect the Running Devices tool window.
    assertThat(toolWindow.icon).isEqualTo(INACTIVE_ICON) // Liveness indicator is off.

    // Start the watch AVD in embedded mode.
    watch.start(standalone = false)
    runBlocking { runningEmulatorCatalog.updateNow().await() }
    assertThat(runningEmulatorCatalog.emulators.size).isEqualTo(2)
    waitForCondition(2.seconds) { toolWindow.icon == LIVE_ICON } // Wait for liveness indicator to turn on.
    assertThat(toolWindow.isVisible).isFalse() // The Running Devices tool window is still closed.
    assertThat(contentManager.contents).isEmpty()

    // Start the phone AVD by using the pull down menu action.
    toolWindow.show()
    val startPhoneAction = getAddDeviceAction(phone.avdName)
    assertThat(startPhoneAction.templatePresentation.icon).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_PHONE)
    executeAction(startPhoneAction, toolWindow.component, project)
    waitForCondition(2.seconds) { contentManager.contents.size == 2 && toolWindow.isActive }

    // The Running Devices tool window is opened and activated when an embedded emulator is launched by a direct request.
    assertThat(toolWindow.isActive).isTrue()
    assertThat(contentManager.contents[0].displayName).isEqualTo(watch.avdName)
    assertThat(contentManager.contents[0].description).isEqualTo("${watch.avdName} <font color=808080>(${watch.serialNumber})</font>")
    assertThat(contentManager.contents[1].displayName).isEqualTo(phone.avdName)
    assertThat(contentManager.contents[1].description).isEqualTo("${phone.avdName} <font color=808080>(${phone.serialNumber})</font>")
    assertThat(contentManager.contents[1].isSelected).isTrue() // The phone tab is selected.

    // Close the watch tab.
    contentManager.removeContent(contentManager.contents[0], true)
    var call =
      watch.getNextGrpcCall(2.seconds, FakeEmulator.DEFAULT_CALL_FILTER.or("android.emulation.control.UiController/closeExtendedControls"))
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setVmState")
    assertThat(TextFormat.shortDebugString(call.request)).isEqualTo("state: SHUTDOWN")
    waitForCondition(2.seconds) { !watch.isRunning }
    assertThat(runBlocking { runningEmulatorCatalog.updateNow().await() }).hasSize(2)

    // Start the watch AVD again.
    watch.start(standalone = false)
    @Suppress("DeferredResultUnused") runningEmulatorCatalog.updateNow()
    waitForCondition(2.seconds) { contentManager.contents.size == 2 }

    // The watch tab is added but the phone one is still selected.
    assertThat(contentManager.contents[0].displayName).isEqualTo(phone.avdName)
    assertThat(contentManager.contents[0].isSelected).isTrue() // The phone tab is still selected.
    assertThat(contentManager.contents[1].displayName).isEqualTo(watch.avdName) // The watch tab is added.

    // Deploying an app activates the corresponding tab.
    for (emulator in listOf(tablet, watch)) {
      project.messageBus.syncPublisher(DeviceHeadsUpListener.TOPIC).userInvolvementRequired(emulator.serialNumber, project)
    }
    waitForCondition(2.seconds) { contentManager.contents[1].isSelected }

    // Stop the watch AVD.
    watch.stop()

    waitForCondition(5.seconds) { contentManager.contents.size == 1 } // Wait for the watch tab to close.
    assertThat(contentManager.contents[0].displayName).isEqualTo(phone.avdName)
    assertThat(contentManager.contents[0].isSelected).isTrue()

    // Close the phone tab.
    contentManager.removeContent(contentManager.contents[0], true)
    call =
      phone.getNextGrpcCall(2.seconds, FakeEmulator.DEFAULT_CALL_FILTER.or("android.emulation.control.UiController/closeExtendedControls"))
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setVmState")
    assertThat(TextFormat.shortDebugString(call.request)).isEqualTo("state: SHUTDOWN")

    // The phone tab is closed and replaced by the empty state panel.
    assertThat(contentManager.contents.size).isEqualTo(1)
    assertThat(contentManager.contents[0].component).isInstanceOf(EmptyStatePanel::class.java)
    assertThat(contentManager.contents[0].displayName).isNull()
    assertThat(toolWindow.icon).isEqualTo(INACTIVE_ICON) // Liveness indicator is off.
  }

  @Test
  fun testEmulatorCrash() {
    val tempFolder = emulatorRule.avdRoot
    val emulator = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(tempFolder))

    toolWindow.show()

    // Start the emulator.
    emulator.start()

    val controllers = runBlocking { RunningEmulatorCatalog.getInstance().updateNow().await() }
    waitForCondition(3.seconds) { contentManager.contents.isNotEmpty() }
    assertThat(contentManager.contents[0].displayName).isEqualTo(emulator.avdName)
    assertThat(controllers).isNotEmpty()
    waitForCondition(5.seconds) { controllers.first().connectionState == EmulatorController.ConnectionState.CONNECTED }

    // Simulate an emulator crash.
    emulator.crash()
    controllers.first().sendKeyEvent("a")
    waitForCondition(5.seconds) { contentManager.contents[0].displayName == null }
    assertThat(contentManager.contents[0].component).isInstanceOf(EmptyStatePanel::class.java)
  }

  @Test fun testUiStatePreservation() = doTestUiStatePreservation(extendedControlsInStudio = true)

  @Test fun testUiStatePreservationWithNativeExtendedControls() = doTestUiStatePreservation(extendedControlsInStudio = false)

  private fun doTestUiStatePreservation(extendedControlsInStudio: Boolean) {
    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(extendedControlsInStudio, testRootDisposable)
    val tempFolder = emulatorRule.avdRoot
    val emulator = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(tempFolder))

    toolWindow.show()

    // Start the emulator.
    emulator.start()

    waitForCondition(2.seconds) { contentManager.contents.isNotEmpty() }
    assertThat(contentManager.contents).hasLength(1)
    waitForCondition(2.seconds) { RunningEmulatorCatalog.getInstance().emulators.isNotEmpty() }
    val emulatorController = RunningEmulatorCatalog.getInstance().emulators.first()
    waitForCondition(4.seconds) { emulatorController.connectionState == EmulatorController.ConnectionState.CONNECTED }
    waitForCondition(2.seconds) { contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo(emulator.avdName)

    assertThat(emulator.extendedControlsVisible).isFalse()
    if (!extendedControlsInStudio) {
      emulatorController.showExtendedControls(PaneEntry.newBuilder().setIndex(PaneIndex.KEEP_CURRENT).build(), getEmptyObserver())
      // Wait for the native extended controls to show.
      waitForCondition(2.seconds) { emulator.extendedControlsVisible }
    }

    val batteryDialog = BatteryDialog(emulatorController).show(project)
    assertThat(batteryDialog.isShowing).isTrue()

    val panel = contentManager.contents[0].component as EmulatorToolWindowPanel

    toolWindow.hide()
    // Wait for the native extended controls and the extended controls dialog to close.
    waitForCondition(4.seconds) { !emulator.extendedControlsVisible && !batteryDialog.isShowing }
    if (extendedControlsInStudio) {
      // The native extended controls are not used, so their visibility state is not preserved.
      dispatchAllEventsInIdeEventQueue()
      assertThat(panel.lastUiState?.extendedControlsShown).isFalse()
    } else {
      // Wait for the prior visibility state of the native extended controls to propagate to Studio.
      waitForCondition(2.seconds) { panel.lastUiState?.extendedControlsShown ?: false }
    }

    toolWindow.show()
    // Wait for the native extended controls and the extended controls dialog to show.
    waitForCondition(2.seconds) {
      emulator.extendedControlsVisible == !extendedControlsInStudio && findModelessDialog<DialogWrapper>() != null
    }
    val restoredDialog = findModelessDialog<DialogWrapper>()!!
    assertThat(restoredDialog.title).isEqualTo("Battery (${emulator.avdName})")
    assertThat(emulator.extendedControlsVisible).isEqualTo(!extendedControlsInStudio)
  }

  @Test
  fun testZoomStatePreservation() {
    val tempFolder = emulatorRule.avdRoot
    val avdFolder = FakeEmulator.createDisplayGlassesAvd(tempFolder)
    val emulator = emulatorRule.newEmulator(avdFolder)

    toolWindow.show()

    // Start the emulator.
    emulator.start()

    waitForCondition(2.seconds) { contentManager.contents.isNotEmpty() }
    assertThat(contentManager.contents).hasLength(1)
    waitForCondition(2.seconds) { RunningEmulatorCatalog.getInstance().emulators.isNotEmpty() }
    val emulatorController = RunningEmulatorCatalog.getInstance().emulators.first()
    waitForCondition(4.seconds) { emulatorController.connectionState == EmulatorController.ConnectionState.CONNECTED }
    waitForCondition(2.seconds) { contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).startsWith(emulator.avdName)

    val panel = contentManager.contents[0].component as EmulatorToolWindowPanel
    panel.setSize(250, 500)
    val ui = FakeUi(panel)
    var emulatorView = ui.getComponent<EmulatorView>()
    waitForCondition(2.seconds) { renderAndGetFrameNumber(ui, emulatorView) > 0u }

    // Verify FIT_INNER framing restoration.
    assertThat(emulatorView.hasInnerPart).isTrue()
    emulatorView.zoom(ZoomType.FIT_INNER)
    ui.layoutAndDispatchEvents()
    assertThat(emulatorView.zoomScrollState.framing).isEqualTo(ZoomablePanel.Framing.INNER)
    val fitInnerScale = emulatorView.scale

    toolWindow.hide()
    dispatchAllEventsInIdeEventQueue() // Allow the tool window hidden event to propagate and destroy the content.
    toolWindow.show()
    dispatchAllEventsInIdeEventQueue() // Allow the tool window shown event to propagate and reconstruct the content.
    ui.layoutAndDispatchEvents()

    emulatorView = ui.getComponent<EmulatorView>()
    assertThat(emulatorView.zoomScrollState.framing).isEqualTo(ZoomablePanel.Framing.INNER)
    assertThat(emulatorView.scale).isWithin(0.0001).of(fitInnerScale)

    // Verify zoom and scroll position restoration (uses Framing.OUTER).
    var viewport = emulatorView.parent as JViewport
    while (viewport.viewSize.height <= viewport.height) {
      emulatorView.zoom(ZoomType.IN)
      ui.layoutAndDispatchEvents()
      viewport = emulatorView.parent as JViewport
    }
    assertThat(emulatorView.zoomScrollState.framing).isEqualTo(ZoomablePanel.Framing.OUTER)
    val zoomedScale = emulatorView.scale
    val viewportSize = viewport.viewSize

    // Scroll the viewport. Use an offset (30) that doesn't reach the edge to avoid clamping.
    val scrollPosition = Point(viewport.viewPosition.x, 30)
    viewport.viewPosition = scrollPosition

    toolWindow.hide()
    dispatchAllEventsInIdeEventQueue() // Allow the tool window hidden event to propagate and destroy the content.
    toolWindow.show()
    dispatchAllEventsInIdeEventQueue() // Allow the tool window shown event to propagate and reconstruct the content.
    ui.layoutAndDispatchEvents()

    val newEmulatorView = ui.getComponent<EmulatorView>()
    val newViewport = newEmulatorView.parent as JViewport
    assertThat(newEmulatorView.zoomScrollState.framing).isEqualTo(ZoomablePanel.Framing.OUTER)
    assertThat(newEmulatorView.scale).isWithin(0.0001).of(zoomedScale)
    assertThat(newViewport.viewSize).isEqualTo(viewportSize)
    assertThat(newViewport.viewPosition).isEqualTo(scrollPosition)
  }

  @Test
  fun testPhysicalDevice() {
    deviceMirroringSettings::activateOnConnection.override(true, testRootDisposable)
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    val device = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    toolWindow.show()

    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo("Pixel 4 API 30")
    assertThat(contentManager.contents[0].description).isEqualTo("Google Pixel 4 API 30 <font color=808080>(${device.serialNumber})</font>")
    assertThat(contentManager.contents[0].isCloseable).isTrue()

    agentRule.disconnectDevice(device)
    waitForCondition(5.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == null }
    waitForCondition(2.seconds) { !device.agent.isRunning }

    // Check that PhysicalDeviceWatcher gets disposed after disabling device mirroring.
    // DisposerExplorer is used because alternative ways of testing this are pretty slow.
    assertThat(DisposerExplorer.findAll { it.javaClass.name.endsWith($$"$PhysicalDeviceWatcher") }).hasSize(1)
  }

  @Test
  fun testSplitWindow() {
    val tempFolder = emulatorRule.avdRoot
    val emulator1 = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(tempFolder))
    val emulator2 = emulatorRule.newEmulator(FakeEmulator.createFoldableAvd(tempFolder))
    val device1 = agentRule.connectDevice("Pixel 8 Pro", 34, Dimension(1080, 2400))
    val device2 = agentRule.connectDevice("Pixel Watch 2", 33, Dimension(450, 450))

    toolWindow.show()

    // Start the emulator.
    emulator1.start()
    waitForCondition(15.seconds) { contentManager.contents[0].displayName != null }
    project.messageBus.syncPublisher(DeviceHeadsUpListener.TOPIC).userInvolvementRequired(device1.serialNumber, project)
    waitForCondition(15.seconds) { contentManager.contents.size == 2 }

    val topContent = contentManager.contents[0]
    val bottomContent = contentManager.contents[1]
    FakeToolWindow.split(bottomContent, SwingConstants.BOTTOM)
    val topContentManager = topContent.manager!!
    assertThat(topContentManager.contents).hasLength(1)
    val bottomContentManager = bottomContent.manager!!
    assertThat(bottomContentManager.contents).hasLength(1)

    var action = getAddDeviceAction(emulator2.avdName)
    executeAction(
      action,
      toolWindow.component,
      project,
      extra = DataSnapshotProvider { it[PlatformDataKeys.CONTENT_MANAGER] = bottomContentManager },
    )
    waitForCondition(15.seconds) { bottomContentManager.contents.size == 2 }
    assertThat(bottomContentManager.contents[1].displayName).isEqualTo(emulator2.avdName)

    val device2Name = "${device2.deviceState.model} API ${device2.deviceState.buildVersionSdk}"
    action = getAddDeviceAction(device2Name)
    executeAction(
      action,
      toolWindow.component,
      project,
      extra = DataSnapshotProvider { it[PlatformDataKeys.CONTENT_MANAGER] = topContentManager },
    )
    waitForCondition(15.seconds) { topContentManager.contents.size == 2 }
    assertThat(topContentManager.contents[1].displayName).isEqualTo(device2Name)
  }

  @Test
  fun testRemoteDevice() {
    val properties = DeviceProperties.buildForTest {
      icon = StudioIcons.DeviceExplorer.FIREBASE_DEVICE_CAR
      model = "Pixel 9000"
    }
    val device = provisionerRule.deviceProvisionerPlugin.newDevice(properties = properties)
    device.sourceTemplate =
      object : DeviceTemplate {
        override val id = DeviceId("TEST", true, "")
        override val properties = properties
        override val activationAction: TemplateActivationAction = mock()
        override val editAction = null
      }
    device.stateFlow.value =
      DeviceState.Disconnected(properties, false, "offline", Reservation(ReservationState.ACTIVE, "active", null, null, null))
    provisionerRule.deviceProvisionerPlugin.addDevice(device)

    val provisionerService: DeviceProvisionerService = mock()
    whenever(provisionerService.deviceProvisioner).thenReturn(provisionerRule.deviceProvisioner)
    project.replaceService(DeviceProvisionerService::class.java, provisionerService, agentRule.disposable)
    waitForCondition(2.seconds) { provisionerService.deviceProvisioner.devices.value.isNotEmpty() }

    toolWindow.show()
    waitForCondition(2.seconds) { toolWindow.tabActions.isNotEmpty() }
    val newTabAction = toolWindow.tabActions[0]
    executeAction(newTabAction, createTestEvent(toolWindow.component, project))
    val popup = popupRule.fakePopupFactory.getNextListPopup<Any>(2.seconds)

    assertThat(popup.actions.toString())
      .isEqualTo(
        "[Separator (Reserved Remote Devices), Pixel 9000 (null), Separator (null), " +
          "Pair Devices Using Wi-Fi (Open the Device Pairing dialog which allows connecting devices over Wi-Fi)]"
      )
    assertThat(popup.actions[1].templatePresentation.icon).isEqualTo(StudioIcons.DeviceExplorer.FIREBASE_DEVICE_CAR)
  }

  @Test
  fun testReservableRemoteDevice() {
    val templateProperties = DeviceProperties.buildForTest {
      icon = StudioIcons.DeviceExplorer.FIREBASE_DEVICE_PHONE
      model = "Pixel Reservable"
      isRemote = true
    }
    val deviceProperties = DeviceProperties.buildForTest {
      icon = StudioIcons.DeviceExplorer.FIREBASE_DEVICE_WEAR
      model = "Pixel Reserved"
    }
    val template =
      object : DeviceTemplate {
        override val id = DeviceId("TEST", true, "")
        override val properties = templateProperties
        override val activationAction: TemplateActivationAction =
          mock<TemplateActivationAction>().apply {
            val stateFlow = MutableStateFlow(DeviceAction.Presentation("", templateProperties.icon, true)).asStateFlow()
            whenever(this.presentation).thenReturn(stateFlow)
          }
        override val editAction: EditTemplateAction? = null
      }
    val device = provisionerRule.deviceProvisionerPlugin.newDevice(properties = deviceProperties)
    device.sourceTemplate =
      object : DeviceTemplate {
        override val id = DeviceId("TEST2", true, "")
        override val properties = deviceProperties
        override val activationAction: TemplateActivationAction = mock()
        override val editAction: EditTemplateAction? = null
      }
    device.stateFlow.value =
      DeviceState.Disconnected(deviceProperties, false, "offline", Reservation(ReservationState.ACTIVE, "active", null, null, null))
    provisionerRule.deviceProvisionerPlugin.addTemplate(template)
    provisionerRule.deviceProvisionerPlugin.addDevice(device)

    val provisionerService: DeviceProvisionerService = mock()
    whenever(provisionerService.deviceProvisioner).thenReturn(provisionerRule.deviceProvisioner)
    project.replaceService(DeviceProvisionerService::class.java, provisionerService, agentRule.disposable)

    toolWindow.show()
    waitForCondition(2.seconds) { toolWindow.tabActions.isNotEmpty() }
    val newTabAction = toolWindow.tabActions[0]
    executeAction(newTabAction, createTestEvent(toolWindow.component, project))
    val popup = popupRule.fakePopupFactory.getNextListPopup<Any>(2.seconds)

    assertThat(popup.actions.toString())
      .isEqualTo(
        "[Separator (Reserved Remote Devices), Pixel Reserved (null), Separator (Remote Devices), Pixel Reservable (null), Separator (null), Pair Devices Using Wi-Fi (Open the Device Pairing dialog which allows connecting devices over Wi-Fi)]"
      )
    assertThat(popup.actions[1].templatePresentation.icon).isEqualTo(StudioIcons.DeviceExplorer.FIREBASE_DEVICE_WEAR)
    assertThat(popup.actions[3].templatePresentation.icon).isEqualTo(StudioIcons.DeviceExplorer.FIREBASE_DEVICE_PHONE)
  }

  @Test
  fun testPhysicalDeviceActivateOnConnection() {
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    deviceMirroringSettings.activateOnConnection = true
    val device = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))

    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo("Pixel 4 API 30")

    agentRule.disconnectDevice(device)
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == null }
    waitForCondition(2.seconds) { !device.agent.isRunning }
  }

  @Test
  fun testPhysicalDeviceRequestsAttention() {
    deviceMirroringSettings::activateOnAppLaunch.override(true, testRootDisposable)
    deviceMirroringSettings::activateOnTestLaunch.override(true, testRootDisposable)
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()
    assertThat(toolWindow.isActive).isFalse()

    val device1 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    val device2 = agentRule.connectDevice("Pixel 6", 32, Dimension(1080, 2400))
    project.messageBus.syncPublisher(DeviceHeadsUpListener.TOPIC).launchingApp(device2.serialNumber, project)

    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo("Pixel 6 API 32")
    assertThat(contentManager.selectedContent?.displayName).isEqualTo("Pixel 6 API 32")
    assertThat(toolWindow.isVisible).isTrue()
    assertThat(toolWindow.isActive).isFalse()

    project.messageBus.syncPublisher(DeviceHeadsUpListener.TOPIC).launchingTest(device1.serialNumber, project)
    waitForCondition(15.seconds) { contentManager.contents.size == 2 }
    assertThat(contentManager.contents[1].displayName).isEqualTo("Pixel 4 API 30")
    assertThat(contentManager.selectedContent?.displayName).isEqualTo("Pixel 4 API 30")

    deviceMirroringSettings.activateOnAppLaunch = false
    project.messageBus.syncPublisher(DeviceHeadsUpListener.TOPIC).launchingApp(device2.serialNumber, project)
    assertThat(contentManager.selectedContent?.displayName).isEqualTo("Pixel 4 API 30")

    agentRule.disconnectDevice(device1)
    agentRule.disconnectDevice(device2)
    waitForCondition(10.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == null }
  }

  @Test
  fun testMirroringStoppingStarting() {
    deviceMirroringSettings::activateOnConnection.override(true, testRootDisposable)
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo("Pixel 4 API 30")
    assertThat(contentManager.contents[0].isCloseable).isTrue()

    agentRule.connectDevice("Pixel 7", 33, Dimension(1080, 2400))
    waitForCondition(15.seconds) { contentManager.contents.size == 2 }
    assertThat(contentManager.contents[1].displayName).isEqualTo("Pixel 7 API 33")
    assertThat(contentManager.contents[1].isCloseable).isTrue()

    assertThat(toolWindow.tabActions).isNotEmpty()
    val newTabAction = toolWindow.tabActions[0]
    assertThat(newTabAction.templateText).isEqualTo("Add Device")
    assertThat(newTabAction.templatePresentation.icon).isEqualTo(AllIcons.General.Add)

    executeAction(newTabAction, createTestEvent(toolWindow.component, project))
    var popup = popupRule.fakePopupFactory.getNextListPopup<Any>(2.seconds)
    assertThat(popup.actions.toString().htmlToPlainText())
      .isEqualTo("[Pair Devices Using Wi-Fi (Open the Device Pairing dialog which allows connecting devices over Wi-Fi)]")

    contentManager.removeContent(contentManager.contents[0], true)
    contentManager.removeContent(contentManager.contents[0], true)

    executeAction(newTabAction, toolWindow.component, project)
    popup = popupRule.fakePopupFactory.getNextListPopup(2.seconds)
    assertThat(popup.actions.toString().htmlToPlainText())
      .isEqualTo(
        "[Separator (Connected Devices), Pixel 4 API 30 (1) (null), Pixel 7 API 33 (2) (null), " +
          "Separator (null), Pair Devices Using Wi-Fi (Open the Device Pairing dialog which allows connecting devices over Wi-Fi)]"
      )
    assertThat(popup.actions[1].templatePresentation.icon).isEqualTo(StudioIcons.DeviceExplorer.PHYSICAL_DEVICE_PHONE)
    assertThat(popup.actions[2].templatePresentation.icon).isEqualTo(StudioIcons.DeviceExplorer.PHYSICAL_DEVICE_PHONE)

    // Activate mirroring of Pixel 7 API 33.
    executeAction(popup.actions[2], toolWindow.component, project)
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo("Pixel 7 API 33")
    assertThat(contentManager.selectedContent?.displayName).isEqualTo("Pixel 7 API 33")

    executeAction(newTabAction, toolWindow.component, project)
    popup = popupRule.fakePopupFactory.getNextListPopup(2.seconds)
    assertThat(popup.actions.toString().htmlToPlainText())
      .isEqualTo(
        "[Separator (Connected Devices), Pixel 4 API 30 (1) (null), " +
          "Separator (null), Pair Devices Using Wi-Fi (Open the Device Pairing dialog which allows connecting devices over Wi-Fi)]"
      )

    // Activate mirroring of Pixel 4 API 30.
    executeAction(popup.actions[1], toolWindow.component, project)
    waitForCondition(2.seconds) { contentManager.contents.size == 2 }
    assertThat(contentManager.contents[1].displayName).isEqualTo("Pixel 4 API 30")
    assertThat(contentManager.selectedContent?.displayName).isEqualTo("Pixel 4 API 30")

    executeAction(newTabAction, toolWindow.component, project)
    popup = popupRule.fakePopupFactory.getNextListPopup(2.seconds)
    assertThat(popup.actions.toString().htmlToPlainText())
      .isEqualTo("[Pair Devices Using Wi-Fi (Open the Device Pairing dialog which allows connecting devices over Wi-Fi)]")
  }

  @Test
  fun testMirroringManager() {
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    val mirroringManager = project.service<MirroringManager>()
    val deviceProvisioner = project.service<DeviceProvisionerService>().deviceProvisioner
    assertThat(mirroringManager.mirroringHandles.value).isEmpty()

    agentRule.connectDevice("Pixel 2", 25, Dimension(1080, 1920)) // API too low for mirroring.
    val pixel4 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    val pixel7 = agentRule.connectDevice("Pixel 7", 33, Dimension(1080, 2400))
    dispatchAllEventsInIdeEventQueue()
    waitForCondition(2.seconds) { deviceProvisioner.devices.value.size == 3 }
    val pixel4Handle = deviceProvisioner.devices.value[1]
    assertThat(pixel4Handle.state.properties.model).isEqualTo("Pixel 4")
    val pixel7Handle = deviceProvisioner.devices.value[2]
    assertThat(pixel7Handle.state.properties.model).isEqualTo("Pixel 7")
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value.size == 2 }
    assertThat(mirroringManager.mirroringHandles.value[pixel4Handle]?.mirroringState).isEqualTo(MirroringState.INACTIVE)
    assertThat(mirroringManager.mirroringHandles.value[pixel7Handle]?.mirroringState).isEqualTo(MirroringState.INACTIVE)

    runBlocking { mirroringManager.mirroringHandles.value[pixel4Handle]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).contains(pixel4Handle.state.properties.model)
    assertThat(contentManager.selectedContent?.displayName).contains(pixel4Handle.state.properties.model)
    assertThat(mirroringManager.mirroringHandles.value[pixel4Handle]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
    assertThat(mirroringManager.mirroringHandles.value[pixel7Handle]?.mirroringState).isEqualTo(MirroringState.INACTIVE)

    runBlocking { mirroringManager.mirroringHandles.value[pixel4Handle]?.toggleMirroring() }
    waitForCondition(1.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == null }
    assertThat(mirroringManager.mirroringHandles.value[pixel4Handle]?.mirroringState).isEqualTo(MirroringState.INACTIVE)
    assertThat(mirroringManager.mirroringHandles.value[pixel7Handle]?.mirroringState).isEqualTo(MirroringState.INACTIVE)

    agentRule.disconnectDevice(pixel7)
    waitForCondition(1.seconds) { mirroringManager.mirroringHandles.value[pixel7Handle] == null }
    // Check that mirroring handles are updated when the tool window is hidden.
    toolWindow.hide()
    waitForCondition(1.seconds) { !toolWindow.isVisible }
    agentRule.disconnectDevice(pixel4)
    waitForCondition(1.seconds) { mirroringManager.mirroringHandles.value[pixel4Handle] == null }
  }

  @Test
  fun testLivenessIndicator() {
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    val mirroringManager = project.service<MirroringManager>()
    val deviceProvisioner = project.service<DeviceProvisionerService>().deviceProvisioner
    assertThat(mirroringManager.mirroringHandles.value).isEmpty()

    agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    waitForCondition(2.seconds) { deviceProvisioner.devices.value.size == 1 }
    val device = deviceProvisioner.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value.size == 1 }
    assertThat(toolWindow.icon).isEqualTo(INACTIVE_ICON) // Liveness indicator is off.

    runBlocking { mirroringManager.mirroringHandles.value[device]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(toolWindow.icon).isEqualTo(LIVE_ICON) // Liveness indicator is on.

    toolWindow.hide()
    runBlocking { mirroringManager.mirroringHandles.value[device]?.toggleMirroring() }
    waitForCondition(2.seconds) { toolWindow.icon == INACTIVE_ICON } // Liveness indicator is off.
    assertThat(mirroringManager.mirroringHandles.value[device]?.mirroringState).isEqualTo(MirroringState.INACTIVE)
  }

  @Test
  fun testDisconnectWhileHidden() {
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    val mirroringManager = project.service<MirroringManager>()
    val deviceProvisioner = project.service<DeviceProvisionerService>().deviceProvisioner
    val deviceClientRegistry = service<DeviceClientRegistry>()

    val pixel4 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    waitForCondition(2.seconds) { deviceProvisioner.devices.value.size == 1 }
    val deviceHandle = deviceProvisioner.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value.size == 1 }

    runBlocking { mirroringManager.mirroringHandles.value[deviceHandle]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(toolWindow.icon).isEqualTo(LIVE_ICON)
    assertThat(deviceClientRegistry.containsClientFor(pixel4.serialNumber)).isTrue()

    toolWindow.hide()
    waitForCondition(2.seconds) { !toolWindow.isVisible }

    agentRule.disconnectDevice(pixel4)
    waitForCondition(2.seconds) { deviceClientRegistry.isEmpty() }
    waitForCondition(2.seconds) { toolWindow.icon == INACTIVE_ICON }
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value.isEmpty() }

    toolWindow.show()
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == null }
  }

  @Test
  fun testReconnectAfterDisconnectWhileHidden() {
    assertThat(toolWindow.isVisible).isFalse()

    val mirroringManager = project.service<MirroringManager>()
    val deviceProvisioner = project.service<DeviceProvisionerService>().deviceProvisioner
    val deviceClientRegistry = service<DeviceClientRegistry>()

    val serial = "pixel4-hidden-reconnect"
    val pixel4 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280), serialNumber = serial)
    waitForCondition(2.seconds) { deviceProvisioner.devices.value.size == 1 }
    val handle1 = deviceProvisioner.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value.size == 1 }

    runBlocking { mirroringManager.mirroringHandles.value[handle1]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val client1 = deviceClientRegistry.getDeviceClient(serial)!!
    val panel1 = contentManager.contents[0].component as DeviceToolWindowPanel
    assertThat(panel1.deviceClient).isSameAs(client1)
    waitForCondition(5.seconds) { pixel4.agent.isRunning }

    toolWindow.hide()
    waitForCondition(2.seconds) { !toolWindow.isVisible }

    agentRule.disconnectDevice(pixel4)
    waitForCondition(2.seconds) { deviceClientRegistry.isEmpty() }
    assertThat(Disposer.isDisposed(client1)).isTrue()
    waitForCondition(2.seconds) { !pixel4.agent.isRunning }
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value.isEmpty() }

    // Reconnect the same device while the tool window is still hidden and re-activate mirroring.
    val pixel4Reconnected = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280), serialNumber = serial)
    waitForCondition(2.seconds) { deviceProvisioner.devices.value.size == 1 }
    val handle2 = deviceProvisioner.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle2]?.mirroringState == MirroringState.INACTIVE }

    runBlocking { mirroringManager.mirroringHandles.value[handle2]?.toggleMirroring() }
    waitForCondition(2.seconds) { toolWindow.isVisible }
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val client2 = deviceClientRegistry.getDeviceClient(serial)!!
    val panel2 = contentManager.contents[0].component as DeviceToolWindowPanel
    assertThat(client2).isNotSameAs(client1)
    assertThat(Disposer.isDisposed(client2)).isFalse()
    assertThat(panel2.deviceClient).isSameAs(client2)
    assertThat(panel2.hasContent).isTrue()
    waitForCondition(5.seconds) { pixel4Reconnected.agent.isRunning }
  }

  @Test
  fun testCrossProjectDisconnectIgnoresStaleOnlineDevices() {
    assertThat(toolWindow.isVisible).isFalse()

    val mirroringManager = project.service<MirroringManager>()
    val deviceProvisioner = project.service<DeviceProvisionerService>().deviceProvisioner
    val deviceClientRegistry = service<DeviceClientRegistry>()

    val serial = "pixel4-stale-disconnect"
    val pixel4 = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280), serialNumber = serial)
    waitForCondition(2.seconds) { deviceProvisioner.devices.value.size == 1 }
    val pixel4Handle = deviceProvisioner.devices.value[0]
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value.size == 1 }

    runBlocking { mirroringManager.mirroringHandles.value[pixel4Handle]?.toggleMirroring() }
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val client1 = deviceClientRegistry.getDeviceClient(serial)!!

    // Simulate another project observing the disconnect first while this project's DeviceProvisioner still reports pixel4 online.
    deviceClientRegistry.removeDeviceClient(serial, requester = Any(), disconnected = true)
    assertThat(Disposer.isDisposed(client1)).isTrue()
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == null }

    // Trigger an unrelated DeviceProvisioner emission while pixel4's stale ConnectedDevice is still online in this project.
    agentRule.connectDevice("Pixel 7", 33, Dimension(1080, 2400))
    waitForCondition(2.seconds) { deviceProvisioner.devices.value.size == 2 }
    val pixel7Handle = deviceProvisioner.devices.value.find { it.state.properties.model == "Pixel 7" }!!
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[pixel7Handle]?.mirroringState == MirroringState.INACTIVE }
    dispatchAllEventsInIdeEventQueue()

    // The stale pixel4 entry must not recreate a DeviceClient or consume recentDisconnections.
    assertThat(deviceClientRegistry.isEmpty()).isTrue()
    assertThat(contentManager.contents).hasLength(1)
    assertThat(contentManager.contents[0].displayName).isNull()

    // Now actually disconnect and reconnect pixel4 with the same serial; recentDisconnections should restore mirroring.
    agentRule.disconnectDevice(pixel4)
    waitForCondition(2.seconds) { deviceProvisioner.devices.value.size == 1 }
    agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280), serialNumber = serial)
    waitForCondition(5.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == "Pixel 4 API 30" }
    val client2 = deviceClientRegistry.getDeviceClient(serial)!!
    assertThat(client2).isNotSameAs(client1)
    assertThat(Disposer.isDisposed(client2)).isFalse()
  }

  @Test
  fun testAvdStarting() {
    EmulatorSettings.getInstance()::launchInToolWindow.override(false, testRootDisposable)
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()
    toolWindow.show()

    val avdRoot = emulatorRule.avdRoot
    val tablet = emulatorRule.newEmulator(FakeEmulator.createTabletAvd(avdRoot))
    val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(avdRoot))
    tablet.start(standalone = true)
    runBlocking { RunningEmulatorCatalog.getInstance().updateNow().await() }

    lateinit var popup: FakeJBPopup<Any>
    waitForCondition(2.seconds) {
      popup = triggerAddDevicePopup()
      popup.actions.size > 1
    }
    assertThat(popup.actions.toString())
      .isEqualTo(
        "[Separator (Virtual Devices), ${phone.avdName} (null), " +
          "Separator (null), Pair Devices Using Wi-Fi (Open the Device Pairing dialog which allows connecting devices over Wi-Fi)]"
      )
    assertThat(popup.actions[1].templatePresentation.icon).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_PHONE)

    executeAction(popup.actions[1], toolWindow.component, project)
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo(phone.avdName)
    assertThat(contentManager.selectedContent?.displayName).isEqualTo(phone.avdName)
    assertThat(phone.lastBootMode).isEqualTo(QuickBoot)

    // Already running AVD is not present in the popup.
    assertThat(triggerAddDevicePopup().actions.find { it.templateText == phone.avdName }).isNull()

    // Check that it is possible to start the phone AVD while it is running but is shutting down.
    val emulatorController = (contentManager.contents[0].component as EmulatorToolWindowPanel).emulator
    waitForCondition(2.seconds) { emulatorController.connectionState == EmulatorController.ConnectionState.CONNECTED }
    phone.pauseGrpc() // Don't allow the phone AVD to terminate quickly.
    contentManager.removeContent(contentManager.contents[0], true)
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == null }
    assertThat(RunningAvdTracker.getInstance().runningAvds[phone.avdFolder]?.isShuttingDown).isTrue()
    val startAction = waitForAddDeviceAction(2.seconds, phone.avdName)
    executeAction(startAction, toolWindow.component, project)
    assertThat(phone.isRunning)
    phone.resumeGrpc() // Allow the phone AVD to finish its shutdown sequence and terminate.
    waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo(phone.avdName)
    assertThat(contentManager.selectedContent?.displayName).isEqualTo(phone.avdName)
  }

  @Test
  fun testAddDevicePopupDoesNotUseAvdManagerConnectionOnEdt() {
    val avdRoot = emulatorRule.avdRoot
    val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(avdRoot))
    toolWindow.show()
    refreshAvds()

    val existingConnection = AvdManagerConnection.getDefaultAvdManagerConnection()
    AvdManagerConnection.setConnectionFactory { _, _ ->
      if (EventQueue.isDispatchThread()) {
        throw AssertionError("AvdManagerConnection must not be accessed on the EDT")
      }
      existingConnection
    }
    try {
      val newTabAction = toolWindow.tabActions[0]
      executeAction(newTabAction, createTestEvent(toolWindow.component, project))
      val popup = popupRule.fakePopupFactory.getNextListPopup<Any>(2.seconds)
      val startPhoneAction = popup.actions.find { it.templateText?.startsWith(phone.avdName) == true }
      assertThat(startPhoneAction).isNotNull()
      assertThat(startPhoneAction!!.templatePresentation.icon).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_PHONE)
    } finally {
      AvdManagerConnection.setConnectionFactory { _, _ -> existingConnection }
    }
  }

  @Test
  fun testAvdColdBootSubmenu() {
    val factoryDisposable = Disposer.newDisposable(testRootDisposable)
    try {
      ApplicationManager.getApplication().replaceService(JBPopupFactory::class.java, PopupFactoryImpl(), factoryDisposable)
      toolWindow.show()

      val avdRoot = emulatorRule.avdRoot
      val tablet = emulatorRule.newEmulator(FakeEmulator.createTabletAvd(avdRoot))
      val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(avdRoot))

      // Verify that clicking just left of the submenu button boundary starts the AVD normally (QuickBoot) and closes the popup.
      val popup1 = openRealAddDevicePopup(factoryDisposable)
      try {
        val list1 = popup1.list
        list1.size = list1.preferredSize
        val tabletIndex = findItemIndex(list1, tablet.avdName)
        val tabletBounds = list1.getCellBounds(tabletIndex, tabletIndex)
        val tabletSepHeight = getRenderedSeparatorHeight(list1, tabletIndex)
        val tabletRowCenterY = tabletBounds.y + tabletSepHeight + (tabletBounds.height - tabletSepHeight) / 2
        val tabletSubmenuBoundaryX = getSubmenuButtonBoundaryX(tabletBounds)
        dispatchMouseMove(list1, tabletSubmenuBoundaryX, tabletRowCenterY)
        assertThat(list1.selectedIndex).isEqualTo(tabletIndex)
        dispatchMouseClick(list1, tabletSubmenuBoundaryX, tabletRowCenterY, MouseEvent.BUTTON1)
        assertThat(popup1.isDisposed).isTrue()

        waitForCondition(2.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
        assertThat(contentManager.contents[0].displayName).isEqualTo(tablet.avdName)
        assertThat(tablet.lastBootMode).isEqualTo(QuickBoot)
      } finally {
        if (!popup1.isDisposed) {
          Disposer.dispose(popup1)
        }
      }

      // Verify that expanding the AVD row's submenu via Right Arrow opens "Cold Boot" with alignByParentBounds disabled and closes both
      // popups on selection.
      val popup2 = openRealAddDevicePopup(factoryDisposable)
      var childPopup: ListPopupImpl? = null
      try {
        val list2 = popup2.list
        list2.selectedIndex = findItemIndex(list2, phone.avdName)

        UiInterceptors.registerPossible(
          factoryDisposable,
          object : UiInterceptors.UiInterceptor<ListPopupImpl>(ListPopupImpl::class.java) {
            override fun doIntercept(component: ListPopupImpl) {
              childPopup = component
            }
          },
        )
        @Suppress("UnstableApiUsage")
        list2.actionMap[ListActions.Right.ID].actionPerformed(ActionEvent(list2, ActionEvent.ACTION_PERFORMED, "right"))
        val submenu = checkNotNull(childPopup)
        assertThat(submenu.isAlignByParentBounds).isFalse()
        assertThat(submenu.listStep.values.map { (it as PopupFactoryImpl.ActionItem).text }).containsExactly("Cold Boot")

        submenu.handleSelect(true)
        assertThat(submenu.isDisposed).isTrue()
        assertThat(popup2.isDisposed).isTrue()

        waitForCondition(2.seconds) { contentManager.contents.size == 2 }
        assertThat(contentManager.contents[1].displayName).isEqualTo(phone.avdName)
        assertThat(phone.lastBootMode).isEqualTo(ColdBoot)
      } finally {
        childPopup?.let { if (!it.isDisposed) Disposer.dispose(it) }
        if (!popup2.isDisposed) {
          Disposer.dispose(popup2)
        }
      }
    } finally {
      Disposer.dispose(factoryDisposable)
    }
  }

  @Test
  fun testAvdColdBootInlineButton() {
    val factoryDisposable = Disposer.newDisposable(testRootDisposable)
    try {
      ApplicationManager.getApplication().replaceService(JBPopupFactory::class.java, PopupFactoryImpl(), factoryDisposable)
      toolWindow.show()

      val avdRoot = emulatorRule.avdRoot
      val tablet = emulatorRule.newEmulator(FakeEmulator.createTabletAvd(avdRoot))
      val watch = emulatorRule.newEmulator(FakeEmulator.createWatchAvd(avdRoot))
      val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(avdRoot))

      // Start two emulators and split the tool window so we can verify CONTENT_MANAGER propagation through the Cold Boot submenu.
      tablet.start()
      watch.start()
      runBlocking { RunningEmulatorCatalog.getInstance().updateNow().await() }
      waitForCondition(5.seconds) { contentManager.contents.size == 2 }
      val topContent = contentManager.contents[0]
      val bottomContent = contentManager.contents[1]
      FakeToolWindow.split(bottomContent, SwingConstants.BOTTOM)
      val topContentManager = topContent.manager!!
      val bottomContentManager = bottomContent.manager!!
      assertThat(topContentManager.contents).hasLength(1)
      assertThat(bottomContentManager.contents).hasLength(1)

      val popup = openRealAddDevicePopup(factoryDisposable, bottomContentManager)
      var childPopup: ListPopupImpl? = null
      try {
        val list = popup.list
        assertThat(list.selectedIndex).isEqualTo(-1)
        list.size = list.preferredSize

        val phoneIndex = findItemIndex(list, phone.avdName)
        val phoneBounds = list.getCellBounds(phoneIndex, phoneIndex)
        val phoneSepHeight = getRenderedSeparatorHeight(list, phoneIndex)
        val phoneMoreButtonX = phoneBounds.x + phoneBounds.width - 10
        val phoneRowCenterY = phoneBounds.y + phoneSepHeight + (phoneBounds.height - phoneSepHeight) / 2
        val pairWifiIndex = findItemIndex(list, "Pair Devices Using Wi-Fi")
        val pairWifiBounds = list.getCellBounds(pairWifiIndex, pairWifiIndex)
        val pairWifiCenterX = pairWifiBounds.x + pairWifiBounds.width / 2
        val pairWifiCenterY = pairWifiBounds.y + pairWifiBounds.height / 2

        UiInterceptors.registerPossible(
          factoryDisposable,
          object : UiInterceptors.UiInterceptor<ListPopupImpl>(ListPopupImpl::class.java) {
            override fun doIntercept(component: ListPopupImpl) {
              childPopup = component
            }
          },
        )

        // Left-clicking the inline ⋮ button opens the Cold Boot child ListPopup with alignByParentBounds disabled.
        dispatchMouseMove(list, phoneMoreButtonX, phoneRowCenterY)
        assertThat(list.selectedIndex).isEqualTo(phoneIndex)
        dispatchMouseClick(list, phoneMoreButtonX, phoneRowCenterY, MouseEvent.BUTTON1)
        val firstSubmenu = checkNotNull(childPopup)
        assertThat(firstSubmenu.isAlignByParentBounds).isFalse()
        assertThat(firstSubmenu.listStep.values.map { (it as PopupFactoryImpl.ActionItem).text }).containsExactly("Cold Boot")
        assertThat(phone.isRunning).isFalse()
        assertThat(popup.isDisposed).isFalse()

        // Moving the highlight to another row hides the child popup while keeping the parent popup open.
        dispatchMouseMove(list, pairWifiCenterX, pairWifiCenterY)
        assertThat(list.selectedIndex).isEqualTo(pairWifiIndex)
        assertThat(firstSubmenu.isDisposed).isTrue()
        assertThat(popup.isDisposed).isFalse()

        // Re-opening the Cold Boot submenu and selecting "Cold Boot" routes the new tab to bottomContentManager and closes both popups.
        childPopup = null
        UiInterceptors.registerPossible(
          factoryDisposable,
          object : UiInterceptors.UiInterceptor<ListPopupImpl>(ListPopupImpl::class.java) {
            override fun doIntercept(component: ListPopupImpl) {
              childPopup = component
            }
          },
        )
        dispatchMouseMove(list, phoneMoreButtonX, phoneRowCenterY)
        assertThat(list.selectedIndex).isEqualTo(phoneIndex)
        dispatchMouseClick(list, phoneMoreButtonX, phoneRowCenterY, MouseEvent.BUTTON1)
        val submenu = checkNotNull(childPopup)
        submenu.handleSelect(true)
        assertThat(submenu.isDisposed).isTrue()
        assertThat(popup.isDisposed).isTrue()

        waitForCondition(5.seconds) { bottomContentManager.contents.size == 2 }
        assertThat(topContentManager.contents).hasLength(1)
        assertThat(bottomContentManager.contents[1].displayName).isEqualTo(phone.avdName)
        assertThat(phone.lastBootMode).isEqualTo(ColdBoot)
      } finally {
        childPopup?.let { if (!it.isDisposed) Disposer.dispose(it) }
        if (!popup.isDisposed) {
          Disposer.dispose(popup)
        }
      }
    } finally {
      Disposer.dispose(factoryDisposable)
    }
  }

  @Test
  fun testPairedAvdStarting() {
    toolWindow.show()

    val avdRoot = emulatorRule.avdRoot
    val glasses = emulatorRule.newEmulator(FakeEmulator.createDisplayGlassesAvd(avdRoot))
    val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(avdRoot))
    glasses.pairedDevice = phone
    createMockDeviceProvisioner(glasses.deviceHandle, phone.deviceHandle)

    val startAction = getAddDeviceAction(glasses.avdName)
    executeAction(startAction, toolWindow.component, project)

    waitForCondition(5.seconds) { contentManager.contentsRecursively.size >= 2 }
    val contents = contentManager.contentsRecursively
    assertThat(contents).hasSize(2)
    assertThat(contents.any { it.displayName.startsWith(phone.avdName) }).isTrue()
    assertThat(contents.any { it.displayName.startsWith(glasses.avdName) }).isTrue()
  }

  @Test
  fun testMirroringUserInvolvementRequired() {
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()
    deviceMirroringSettings::activateOnConnection.override(true, testRootDisposable)

    agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo("Pixel 4 API 30")

    // Calling userInvolvementRequired should trigger device selection even if it is done before the device is connected.
    val nextSerialNumber = "2"
    project.messageBus.syncPublisher(DeviceHeadsUpListener.TOPIC).userInvolvementRequired(nextSerialNumber, project)
    val device = agentRule.connectDevice("Pixel 7", 33, Dimension(1080, 2400))
    assertThat(device.serialNumber).isEqualTo(nextSerialNumber)
    waitForCondition(15.seconds) { contentManager.contents.size == 2 }
    assertThat(contentManager.contents[1].displayName).isEqualTo("Pixel 7 API 33")
    assertThat(contentManager.selectedContent?.displayName).isEqualTo("Pixel 7 API 33")
  }

  @Test
  fun testMirroringConfirmationDialogAccept() {
    deviceMirroringSettings::activateOnConnection.override(true, testRootDisposable)
    assertThat(toolWindow.isVisible).isFalse()

    deviceMirroringSettings.confirmationDialogShown = false

    val device = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))

    createModalDialogAndInteractWithIt(toolWindow::show) { dlg ->
      val ui = FakeUi(dlg.rootPane)
      ui.clickOn(ui.getComponent<JButton> { it.text == "Acknowledge" })
    }

    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    assertThat(contentManager.contents[0].displayName).isEqualTo("Pixel 4 API 30")

    agentRule.disconnectDevice(device)
    waitForCondition(10.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == null }

    assertThat(deviceMirroringSettings.confirmationDialogShown).isTrue()
  }

  @Test
  fun testMirroringConfirmationDialogReject() {
    deviceMirroringSettings::activateOnConnection.override(true, testRootDisposable)
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    deviceMirroringSettings.confirmationDialogShown = false

    createModalDialogAndInteractWithIt({ agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280)) }) { dlg ->
      val ui = FakeUi(dlg.rootPane)
      ui.clickOn(ui.getComponent<JButton> { it.text == "Cancel" })
    }

    assertThat(deviceMirroringSettings.confirmationDialogShown).isFalse()
  }

  @Test
  fun testUnsupportedPhysicalPhone() {
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    agentRule.connectDevice("Pixel", 25, Dimension(1080, 1920), abi = "armeabi-v7a")
    toolWindow.show()

    dispatchAllEventsInIdeEventQueue()
    awaitQuiescence(AndroidExecutors.getInstance().workerThreadExecutor as ThreadPoolExecutor, 5, SECONDS)
    dispatchAllEventsInIdeEventQueue()
    assertThat(contentManager.contents.size == 1).isTrue()
    assertThat(contentManager.contents[0].displayName).isNull()
  }

  @Test
  fun testUnsupportedPhysicalWatch() {
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    agentRule.connectDevice(
      "LG Watch Sport",
      29,
      Dimension(480, 480),
      abi = "armeabi-v7a",
      additionalDeviceProperties = mapOf(DevicePropertyNames.RO_BUILD_CHARACTERISTICS to "nosdcard,watch"),
    )
    toolWindow.show()

    dispatchAllEventsInIdeEventQueue()
    awaitQuiescence(AndroidExecutors.getInstance().workerThreadExecutor as ThreadPoolExecutor, 5, SECONDS)
    dispatchAllEventsInIdeEventQueue()
    assertThat(contentManager.contents.size == 1).isTrue()
    assertThat(contentManager.contents[0].displayName).isNull()
  }

  @Test
  fun testWindowViewModeActionSetTypeWhenPerformed() {
    toolWindow.setType(ToolWindowType.DOCKED) {}

    windowFactory.createToolWindowContent(project, toolWindow)
    val windowAction = toolWindow.titleActions.find { it.templateText == "Window" }!!
    executeAction(windowAction, createEvent(windowAction, dataContext, null, "", ActionUiKind.NONE, null))

    assertThat(toolWindow.type).isEqualTo(ToolWindowType.WINDOWED)
  }

  @Test
  fun testWindowViewModeActionUnavailableWhenTypeIsWindowedOrFloat() {
    windowFactory.createToolWindowContent(project, toolWindow)
    val windowAction = toolWindow.titleActions.find { it.templateText == "Window" }!!

    toolWindow.setType(ToolWindowType.FLOATING) {}
    updateAndGetActionPresentation(windowAction, createEvent(windowAction, dataContext, null, "", ActionUiKind.NONE, null)).let {
      assertThat(it.isVisible).isFalse()
      assertThat(it.isEnabled).isFalse()
    }

    toolWindow.setType(ToolWindowType.WINDOWED) {}
    updateAndGetActionPresentation(windowAction, createEvent(windowAction, dataContext, null, "", ActionUiKind.NONE, null)).let {
      assertThat(it.isVisible).isFalse()
      assertThat(it.isEnabled).isFalse()
    }
  }

  @Test
  fun testUserInvolvementRequiredTwoDevices() {
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    val tempFolder = emulatorRule.avdRoot
    val emulator1 = emulatorRule.newEmulator(FakeEmulator.createDisplayGlassesAvd(tempFolder))
    val emulator2 = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(tempFolder))

    toolWindow.show()
    emulator1.start(standalone = false)
    emulator2.start(standalone = false)

    val runningEmulatorCatalog = RunningEmulatorCatalog.getInstance()
    runBlocking { runningEmulatorCatalog.updateNow().await() }

    waitForCondition(2.seconds) { contentManager.contents.size == 2 }
    val content1 = contentManager.contents[0]
    val content2 = contentManager.contents[1]
    assertThat(content1.isSelected xor content2.isSelected).isTrue()
    assertThat(content1.manager == content2.manager).isTrue()

    project.messageBus
      .syncPublisher(DeviceHeadsUpListener.TOPIC)
      .userInvolvementRequired(emulator1.serialNumber, emulator2.serialNumber, project)
    dispatchAllInvocationEvents()

    assertThat(content1.isSelected).isTrue()
    assertThat(content2.isSelected).isTrue()
    assertThat(content1.manager == content2.manager).isFalse()

    val contentForEmulator2 = contentManager.contentsRecursively.find { it.displayName == emulator2.avdName }!!
    contentForEmulator2.manager?.removeContent(contentForEmulator2, true)
    waitForCondition(5.seconds) { !emulator2.isRunning }
  }

  @Test
  fun testUserInvolvementRequiredTwoDevicesInitializesToolWindowAndPersistsSplitLayout() {
    assertThat(contentManager.contents).isEmpty()
    assertThat(toolWindow.isVisible).isFalse()

    val tempFolder = emulatorRule.avdRoot
    val glasses = emulatorRule.newEmulator(FakeEmulator.createDisplayGlassesAvd(tempFolder))
    val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(tempFolder))
    glasses.pairedDevice = phone
    createMockDeviceProvisioner(glasses.deviceHandle, phone.deviceHandle)

    glasses.start(standalone = false)
    phone.start(standalone = false)
    runBlocking { RunningEmulatorCatalog.getInstance().updateNow().await() }

    project.messageBus.syncPublisher(DeviceHeadsUpListener.TOPIC).userInvolvementRequired(glasses.serialNumber, phone.serialNumber, project)
    dispatchAllInvocationEvents()

    waitForCondition(5.seconds) {
      val contents = contentManager.contentsRecursively
      contents.size == 2 && contents[0].manager != contents[1].manager
    }
    assertThat(toolWindow.isVisible).isTrue()

    val contentGlasses = contentManager.contentsRecursively.find { it.displayName.startsWith(glasses.avdName) }!!
    val contentPhone = contentManager.contentsRecursively.find { it.displayName == phone.avdName }!!
    assertThat(contentGlasses.manager == contentPhone.manager).isFalse()

    val layoutStorage = PairedDevicesLayoutStorage.getInstance()
    waitForCondition(2.seconds) {
      layoutStorage.getLayout(glasses.deviceId)?.side !in listOf(null, PairLayout.FIRST_ONLY, PairLayout.SECOND_ONLY)
    }
    val savedLayout = layoutStorage.getLayout(glasses.deviceId)!!
    assertThat(savedLayout.side).isNotEqualTo(PairLayout.FIRST_ONLY)
    assertThat(savedLayout.side).isNotEqualTo(PairLayout.SECOND_ONLY)

    // Verify calling userInvolvementRequired when already split still persists the split layout.
    layoutStorage.clear()
    assertThat(layoutStorage.getLayout(glasses.deviceId)).isNull()
    project.messageBus.syncPublisher(DeviceHeadsUpListener.TOPIC).userInvolvementRequired(glasses.serialNumber, phone.serialNumber, project)
    dispatchAllInvocationEvents()
    waitForCondition(2.seconds) {
      layoutStorage.getLayout(glasses.deviceId)?.side !in listOf(null, PairLayout.FIRST_ONLY, PairLayout.SECOND_ONLY)
    }
    assertThat(layoutStorage.getLayout(glasses.deviceId)!!.side).isEqualTo(savedLayout.side)
  }

  @Test
  fun testSplitLayoutSaving() {
    assertThat(contentManager.contents).isEmpty()

    val tempFolder = emulatorRule.avdRoot
    val glasses = emulatorRule.newEmulator(FakeEmulator.createDisplayGlassesAvd(tempFolder))
    val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(tempFolder))
    glasses.pairedDevice = phone
    createMockDeviceProvisioner(glasses.deviceHandle, phone.deviceHandle)

    toolWindow.show()
    glasses.start()
    phone.start()
    runBlocking { RunningEmulatorCatalog.getInstance().updateNow().await() }
    waitForCondition(5.seconds) { contentManager.contents.size == 2 }

    val contentGlasses = contentManager.contents.find { it.displayName?.startsWith("Display Glasses") == true }!!
    val contentPhone = contentManager.contents.find { it.displayName?.startsWith("Pixel") == true }!!
    val layoutStorage = PairedDevicesLayoutStorage.getInstance()
    waitForCondition(2.seconds) { layoutStorage.getLayout(glasses.deviceId) != null }
    val initialSide = if (contentGlasses.isSelected) PairLayout.FIRST_ONLY else PairLayout.SECOND_ONLY
    assertThat(layoutStorage.getLayout(glasses.deviceId)?.side).isEqualTo(initialSide)

    // Split the window.
    FakeToolWindow.split(contentPhone, SwingConstants.BOTTOM)
    var layout: PairLayout? = null
    waitForCondition(2.seconds) { layoutStorage.getLayout(glasses.deviceId)?.also { layout = it }?.side != initialSide }
    assertThat(layout!!.side).isEqualTo(PairLayout.TOP)
    assertThat(layout.splitRatio).isWithin(0.01f).of(0.5f)
    val splitRatio = layout.splitRatio

    // Set proportion.
    (contentGlasses.component.findAncestor<InternalDecorator>()!!.parent as Splitter).proportion = 0.3f

    waitForCondition(2.seconds) { layoutStorage.getLayout(glasses.deviceId)?.also { layout = it }?.splitRatio != splitRatio }
    assertThat(layout.side).isEqualTo(PairLayout.TOP)
    assertThat(layout.splitRatio).isWithin(0.01f).of(0.3f)
  }

  @Test fun testSplitLayoutRestorationLeft() = doTestSplitLayoutRestoration(PairLayout.LEFT, startGlassesFirst = true)

  @Test fun testSplitLayoutRestorationLeftPhoneFirst() = doTestSplitLayoutRestoration(PairLayout.LEFT, startGlassesFirst = false)

  @Test fun testSplitLayoutRestorationRight() = doTestSplitLayoutRestoration(PairLayout.RIGHT, startGlassesFirst = true)

  @Test fun testSplitLayoutRestorationRightPhoneFirst() = doTestSplitLayoutRestoration(PairLayout.RIGHT, startGlassesFirst = false)

  @Test fun testSplitLayoutRestorationTop() = doTestSplitLayoutRestoration(PairLayout.TOP, startGlassesFirst = true)

  @Test fun testSplitLayoutRestorationTopPhoneFirst() = doTestSplitLayoutRestoration(PairLayout.TOP, startGlassesFirst = false)

  @Test fun testSplitLayoutRestorationBottom() = doTestSplitLayoutRestoration(PairLayout.BOTTOM, startGlassesFirst = true)

  @Test fun testSplitLayoutRestorationBottomPhoneFirst() = doTestSplitLayoutRestoration(PairLayout.BOTTOM, startGlassesFirst = false)

  @Test fun testSplitLayoutRestorationFirstOnly() = doTestSplitLayoutRestoration(PairLayout.FIRST_ONLY, startGlassesFirst = true)

  @Test fun testSplitLayoutRestorationFirstOnlyPhoneFirst() = doTestSplitLayoutRestoration(PairLayout.FIRST_ONLY, startGlassesFirst = false)

  @Test fun testSplitLayoutRestorationSecondOnly() = doTestSplitLayoutRestoration(PairLayout.SECOND_ONLY, startGlassesFirst = true)

  @Test
  fun testSplitLayoutRestorationSecondOnlyPhoneFirst() = doTestSplitLayoutRestoration(PairLayout.SECOND_ONLY, startGlassesFirst = false)

  private fun doTestSplitLayoutRestoration(side: Int, startGlassesFirst: Boolean) {
    val isSplit = side != PairLayout.FIRST_ONLY && side != PairLayout.SECOND_ONLY
    val isVertical = side == PairLayout.TOP || side == PairLayout.BOTTOM
    val firstIsGlasses = side == PairLayout.LEFT || side == PairLayout.TOP

    assertThat(contentManager.contentsRecursively).isEmpty()

    val tempFolder = emulatorRule.avdRoot
    val glasses = emulatorRule.newEmulator(FakeEmulator.createDisplayGlassesAvd(tempFolder))
    val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(tempFolder))
    glasses.pairedDevice = phone
    createMockDeviceProvisioner(glasses.deviceHandle, phone.deviceHandle)

    val layoutStorage = PairedDevicesLayoutStorage.getInstance()
    layoutStorage.setLayout(glasses.deviceId, side, 0.35f)

    toolWindow.show()
    if (startGlassesFirst) {
      glasses.start()
      runBlocking { RunningEmulatorCatalog.getInstance().updateNow().await() }
      waitForCondition(5.seconds) { contentManager.contents.any { it.displayName?.startsWith("Display Glasses") == true } }
      phone.start()
    } else {
      phone.start()
      runBlocking { RunningEmulatorCatalog.getInstance().updateNow().await() }
      waitForCondition(5.seconds) { contentManager.contents.any { it.displayName?.startsWith("Pixel") == true } }
      glasses.start()
    }
    runBlocking { RunningEmulatorCatalog.getInstance().updateNow().await() }
    waitForCondition(10.seconds) { contentManager.contentsRecursively.size == 2 }

    val contentGlasses = contentManager.contentsRecursively.find { it.displayName?.startsWith("Display Glasses") == true }!!
    val contentPhone = contentManager.contentsRecursively.find { it.displayName?.startsWith("Pixel") == true }!!

    if (isSplit) {
      val splitter = contentGlasses.component.findAncestor<InternalDecorator>()?.parent as Splitter
      assertThat(splitter.isVertical).isEqualTo(isVertical)

      if (firstIsGlasses) {
        assertThat(splitter.firstComponent.isAncestorOf(contentGlasses.component)).isTrue()
        assertThat(splitter.secondComponent.isAncestorOf(contentPhone.component)).isTrue()
      } else {
        assertThat(splitter.firstComponent.isAncestorOf(contentPhone.component)).isTrue()
        assertThat(splitter.secondComponent.isAncestorOf(contentGlasses.component)).isTrue()
      }
      assertThat(splitter.proportion).isWithin(0.01f).of(0.35f)
    } else {
      assertThat(contentGlasses.manager == contentPhone.manager).isTrue()
      if (side == PairLayout.FIRST_ONLY) {
        assertThat(contentGlasses.isSelected).isTrue()
        assertThat(contentPhone.isSelected).isFalse()
      } else {
        assertThat(contentGlasses.isSelected).isFalse()
        assertThat(contentPhone.isSelected).isTrue()
      }
    }
  }

  @Test
  fun testToolbarPlacementOption() {
    toolWindow.show()
    waitForCondition(2.seconds) { toolWindow.additionalGearActions != null }
    val gearActions = (toolWindow.additionalGearActions as DefaultActionGroup).getChildren(null)
    val placementGroupIndex = gearActions.indexOfFirst { it.templateText == "Toolbar Placement" }
    val zoomControlsIndex = gearActions.indexOfFirst { it.templateText == "Show Zoom Controls" }
    assertThat(placementGroupIndex).isAtLeast(0)
    assertThat(zoomControlsIndex).isGreaterThan(placementGroupIndex) // Toolbar Placement is shown above Show Zoom Controls

    val placementGroup = gearActions[placementGroupIndex] as DefaultActionGroup
    assertThat(placementGroup.isPopup).isTrue()
    val placementActions = placementGroup.getChildren(null)
    assertThat(placementActions.map { it.templateText }).containsExactly("Horizontal", "Vertical", "No Toolbar").inOrder()

    val horizontalAction = placementActions[0] as ToggleAction
    val verticalAction = placementActions[1] as ToggleAction
    val noToolbarAction = placementActions[2] as ToggleAction

    val event = createTestEvent(toolWindow.component, project)
    assertThat(horizontalAction.isSelected(event)).isTrue()
    assertThat(verticalAction.isSelected(event)).isFalse()
    assertThat(noToolbarAction.isSelected(event)).isFalse()

    // Start phone AVD and verify toolbar placement
    val tempFolder = emulatorRule.avdRoot
    val phone = emulatorRule.newEmulator(FakeEmulator.createPhoneAvd(tempFolder))
    phone.start(standalone = false)
    @Suppress("DeferredResultUnused") RunningEmulatorCatalog.getInstance().updateNow()
    waitForCondition(5.seconds) { contentManager.contents.firstOrNull()?.component is EmulatorToolWindowPanel }
    val panel = contentManager.contents[0].component as EmulatorToolWindowPanel
    assertThat(panel.toolbarPlacement).isEqualTo(ToolbarPlacement.HORIZONTAL)
    assertThat(panel.mainToolbar.orientation).isEqualTo(SwingConstants.HORIZONTAL)
    assertThat(panel.secondaryToolbar.orientation).isEqualTo(SwingConstants.HORIZONTAL)
    assertThat(panel.toolbarPanel.isVisible).isTrue()

    // Switch to Vertical
    verticalAction.setSelected(event, true)
    assertThat(horizontalAction.isSelected(event)).isFalse()
    assertThat(verticalAction.isSelected(event)).isTrue()
    assertThat(noToolbarAction.isSelected(event)).isFalse()
    assertThat(panel.toolbarPlacement).isEqualTo(ToolbarPlacement.VERTICAL)
    assertThat(panel.mainToolbar.orientation).isEqualTo(SwingConstants.VERTICAL)
    assertThat(panel.secondaryToolbar.orientation).isEqualTo(SwingConstants.VERTICAL)
    assertThat(panel.toolbarPanel.isVisible).isTrue()

    // Switch to No Toolbar
    noToolbarAction.setSelected(event, true)
    assertThat(horizontalAction.isSelected(event)).isFalse()
    assertThat(verticalAction.isSelected(event)).isFalse()
    assertThat(noToolbarAction.isSelected(event)).isTrue()
    assertThat(panel.toolbarPlacement).isEqualTo(ToolbarPlacement.NONE)
    assertThat(panel.toolbarPanel.isVisible).isFalse()

    // Switch back to Horizontal
    horizontalAction.setSelected(event, true)
    assertThat(horizontalAction.isSelected(event)).isTrue()
    assertThat(verticalAction.isSelected(event)).isFalse()
    assertThat(noToolbarAction.isSelected(event)).isFalse()
    assertThat(panel.toolbarPlacement).isEqualTo(ToolbarPlacement.HORIZONTAL)
    assertThat(panel.mainToolbar.orientation).isEqualTo(SwingConstants.HORIZONTAL)
    assertThat(panel.secondaryToolbar.orientation).isEqualTo(SwingConstants.HORIZONTAL)
    assertThat(panel.toolbarPanel.isVisible).isTrue()
  }

  @Test
  fun testPanelClosedWithDisabledDeactivationActionStopsMirroring() {
    deviceMirroringSettings::activateOnConnection.override(true, testRootDisposable)
    val device = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    val deactivateCalls = AtomicInteger()
    val handle =
      object : DeviceHandle by device.handle {
        override val deactivationAction =
          object : DeactivationAction {
            override val presentation = MutableStateFlow(DeviceAction.Presentation("Stop", StudioIcons.Avd.STOP, enabled = false))

            override suspend fun deactivate() {
              deactivateCalls.incrementAndGet()
              throw DeviceActionDisabledException("Stop is disabled")
            }
          }
      }
    createMockDeviceProvisioner(handle)

    toolWindow.show()
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val mirroringManager = project.service<MirroringManager>()
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }

    contentManager.removeContent(contentManager.contents[0], true)

    assertThat(deactivateCalls.get()).isEqualTo(0)
    assertThat(mirroringManager.mirroringHandles.value[handle]?.mirroringState).isEqualTo(MirroringState.INACTIVE)
    assertThat(service<DeviceClientRegistry>().containsClientFor(device.serialNumber)).isFalse()

    // The device can be re-mirrored via the Add Device popup.
    val addDeviceAction = getAddDeviceAction("Pixel 4 API 30")
    executeAction(addDeviceAction, toolWindow.component, project)
    waitForCondition(5.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == "Pixel 4 API 30" }
  }

  @Test
  fun testPanelClosedWhenDeactivationThrowsDisabledExceptionStopsMirroring() {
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
              throw DeviceActionDisabledException("Stop became disabled")
            }
          }
      }
    createMockDeviceProvisioner(handle)

    toolWindow.show()
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val mirroringManager = project.service<MirroringManager>()
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }

    contentManager.removeContent(contentManager.contents[0], true)

    waitForCondition(2.seconds) { deactivateCalls.get() == 1 }
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.INACTIVE }
    assertThat(service<DeviceClientRegistry>().containsClientFor(device.serialNumber)).isFalse()

    // The device can be re-mirrored via the Add Device popup.
    val addDeviceAction = getAddDeviceAction("Pixel 4 API 30")
    executeAction(addDeviceAction, toolWindow.component, project)
    waitForCondition(5.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == "Pixel 4 API 30" }
  }

  @Test
  fun testPanelClosedWhenDeactivationThrowsUnexpectedExceptionStopsMirroring() {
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
              throw IOException("Connection lost")
            }
          }
      }
    createMockDeviceProvisioner(handle)

    toolWindow.show()
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val mirroringManager = project.service<MirroringManager>()
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }

    contentManager.removeContent(contentManager.contents[0], true)

    waitForCondition(2.seconds) { deactivateCalls.get() == 1 }
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.INACTIVE }
    assertThat(service<DeviceClientRegistry>().containsClientFor(device.serialNumber)).isFalse()

    // The device can be re-mirrored via the Add Device popup.
    val addDeviceAction = getAddDeviceAction("Pixel 4 API 30")
    executeAction(addDeviceAction, toolWindow.component, project)
    waitForCondition(5.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == "Pixel 4 API 30" }
  }

  @Test
  fun testPanelClosedHidingAndShowingToolWindowDoesNotResurrectDeactivatingTab() {
    deviceMirroringSettings::activateOnConnection.override(true, testRootDisposable)
    val device = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    val deactivateStarted = CompletableDeferred<Unit>()
    val finishDeactivate = CompletableDeferred<Unit>()
    val handle =
      object : DeviceHandle by device.handle {
        override val deactivationAction =
          object : DeactivationAction {
            override val presentation = MutableStateFlow(DeviceAction.Presentation("Stop", StudioIcons.Avd.STOP, enabled = true))

            override suspend fun deactivate() {
              deactivateStarted.complete(Unit)
              finishDeactivate.await()
              throw DeviceActionCanceledException("Stop failed")
            }
          }
      }
    createMockDeviceProvisioner(handle)

    toolWindow.show()
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val mirroringManager = project.service<MirroringManager>()
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }

    // Close the tab; deactivate() starts and suspends.
    contentManager.removeContent(contentManager.contents[0], true)
    waitForCondition(2.seconds) { deactivateStarted.isCompleted }

    // Hiding and re-showing the tool window while deactivation is in flight must not recreate the closed tab.
    toolWindow.hide()
    dispatchAllEventsInIdeEventQueue() // Allow the tool window hidden event to propagate.
    toolWindow.show()
    dispatchAllEventsInIdeEventQueue() // Allow the tool window shown event to propagate.
    assertThat(contentManager.contents).hasLength(1)
    assertThat(contentManager.contents[0].displayName).isNull()

    // Once deactivation fails, mirroring stops cleanly and the device can be re-mirrored.
    finishDeactivate.complete(Unit)
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.INACTIVE }
    assertThat(service<DeviceClientRegistry>().containsClientFor(device.serialNumber)).isFalse()

    val addDeviceAction = getAddDeviceAction("Pixel 4 API 30")
    executeAction(addDeviceAction, toolWindow.component, project)
    waitForCondition(5.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == "Pixel 4 API 30" }
  }

  @Test
  fun testPanelClosedWhenDeactivationThrowsCancellationExceptionStopsMirroring() {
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
              throw CancellationException("Deactivation cancelled")
            }
          }
      }
    createMockDeviceProvisioner(handle)

    toolWindow.show()
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val mirroringManager = project.service<MirroringManager>()
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }

    contentManager.removeContent(contentManager.contents[0], true)

    waitForCondition(2.seconds) { deactivateCalls.get() == 1 }
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.INACTIVE }
    assertThat(service<DeviceClientRegistry>().containsClientFor(device.serialNumber)).isFalse()

    // The device can be re-mirrored via the Add Device popup.
    val addDeviceAction = getAddDeviceAction("Pixel 4 API 30")
    executeAction(addDeviceAction, toolWindow.component, project)
    waitForCondition(5.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == "Pixel 4 API 30" }
  }

  @Test
  fun testPanelClosedWhenDeactivationCompletesWithoutDisconnectStopsMirroring() {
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
            }
          }
      }
    createMockDeviceProvisioner(handle)

    toolWindow.show()
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val mirroringManager = project.service<MirroringManager>()
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }

    contentManager.removeContent(contentManager.contents[0], true)

    waitForCondition(2.seconds) { deactivateCalls.get() == 1 }
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.INACTIVE }
    assertThat(service<DeviceClientRegistry>().containsClientFor(device.serialNumber)).isFalse()

    // Hiding and re-showing the tool window after deactivate() returns must not resurrect the closed tab.
    toolWindow.hide()
    dispatchAllEventsInIdeEventQueue()
    toolWindow.show()
    dispatchAllEventsInIdeEventQueue()
    assertThat(contentManager.contents).hasLength(1)
    assertThat(contentManager.contents[0].displayName).isNull()
  }

  @Test
  fun testPanelClosedLateDeactivationFailureDoesNotStopReopenedTab() {
    deviceMirroringSettings::activateOnConnection.override(true, testRootDisposable)
    val device = agentRule.connectDevice("Pixel 4", 30, Dimension(1080, 2280))
    val connectedState = device.handle.stateFlow.value
    val handleStateFlow = MutableStateFlow<DeviceState>(connectedState)
    val deactivateStarted = CompletableDeferred<Unit>()
    val finishDeactivate = CompletableDeferred<Unit>()
    val handle =
      object : DeviceHandle by device.handle {
        override val stateFlow = handleStateFlow
        override val deactivationAction =
          object : DeactivationAction {
            override val presentation = MutableStateFlow(DeviceAction.Presentation("Stop", StudioIcons.Avd.STOP, enabled = true))

            override suspend fun deactivate() {
              deactivateStarted.complete(Unit)
              finishDeactivate.await()
              throw DeviceActionCanceledException("Late deactivation failure")
            }
          }
      }
    createMockDeviceProvisioner(handle)

    toolWindow.show()
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName != null }
    val manager = DisposerExplorer.findAll { it is StreamingToolWindowManager }.single() as StreamingToolWindowManager
    val mirroringManager = project.service<MirroringManager>()
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }

    // Close the tab; deactivate() starts and suspends.
    contentManager.removeContent(contentManager.contents[0], true)
    waitForCondition(2.seconds) { deactivateStarted.isCompleted }
    assertThat(manager.deactivatingClients).hasSize(1)

    // Device disconnects and reconnects before deactivate() fails, creating a new client and tab.
    handleStateFlow.value = DeviceState.Disconnected(device.configuration.deviceProperties)
    waitForCondition(2.seconds) { !service<DeviceClientRegistry>().containsClientFor(device.serialNumber) }
    handleStateFlow.value = connectedState
    waitForCondition(15.seconds) { contentManager.contents.size == 1 && contentManager.contents[0].displayName == "Pixel 4 API 30" }
    waitForCondition(2.seconds) { mirroringManager.mirroringHandles.value[handle]?.mirroringState == MirroringState.ACTIVE }

    // Complete the stale deactivate() with an exception and wait for its EDT finally block to run.
    finishDeactivate.complete(Unit)
    waitForCondition(2.seconds) { manager.deactivatingClients.isEmpty() }

    assertThat(contentManager.contents).hasLength(1)
    assertThat(contentManager.contents[0].displayName).isEqualTo("Pixel 4 API 30")
    assertThat(mirroringManager.mirroringHandles.value[handle]?.mirroringState).isEqualTo(MirroringState.ACTIVE)
    assertThat(service<DeviceClientRegistry>().containsClientFor(device.serialNumber)).isTrue()
  }

  private fun renderAndGetFrameNumber(fakeUi: FakeUi, displayView: AbstractDisplayView): UInt {
    fakeUi.render() // The frame number may get updated as a result of rendering.
    return displayView.frameNumber
  }

  private fun createMockDeviceProvisioner(vararg deviceHandles: DeviceHandle) {
    val provisioner = mock<DeviceProvisioner>()
    whenever(provisioner.devices).thenReturn(MutableStateFlow(deviceHandles.toList()))
    whenever(provisioner.templates).thenReturn(MutableStateFlow(emptyList()))
    val provisionerService = mock<DeviceProvisionerService>()
    whenever(provisionerService.deviceProvisioner).thenReturn(provisioner)
    project.replaceService(DeviceProvisionerService::class.java, provisionerService, testRootDisposable)
  }

  private fun getAddDeviceAction(deviceNameName: String): AnAction = waitForAddDeviceAction(2.seconds, deviceNameName)

  private fun waitForAddDeviceAction(timeout: Duration, deviceName: String): AnAction {
    var action: AnAction? = null
    waitForCondition(timeout) {
      action = triggerAddDevicePopup().actions.find { it.templateText?.htmlToPlainText()?.startsWith(deviceName) == true }
      action != null
    }
    return action!!
  }

  private fun refreshAvds() {
    waitForCondition(2.seconds) { toolWindow.tabActions.isNotEmpty() }
    val avds = runBlocking { AvdScannerService.instance.rescan() }
    waitForCondition(2.seconds) { AvdScannerService.instance.avdFlow.replayCache.firstOrNull() == avds }
  }

  private fun triggerAddDevicePopup(): FakeJBPopup<Any> {
    refreshAvds()
    val newTabAction = toolWindow.tabActions[0]
    val testEvent = createTestEvent(toolWindow.component, project)
    executeAction(newTabAction, testEvent)
    return popupRule.fakePopupFactory.getNextListPopup(2.seconds)
  }

  private fun openRealAddDevicePopup(
    parentDisposable: Disposable,
    targetContentManager: ContentManager = contentManager,
  ): ListPopupImpl {
    refreshAvds()
    val newTabAction = toolWindow.tabActions[0]
    val actionButton =
      ActionButton(
        newTabAction,
        newTabAction.templatePresentation.clone(),
        ActionPlaces.TOOLWINDOW_TITLE,
        ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE,
      )
    actionButton.bounds = Rectangle(0, 0, 16, 16)
    val rootPanel =
      JPanel(null).apply {
        size = Dimension(800, 800)
        add(actionButton)
      }
    FakeUi(rootPanel, parentDisposable)

    var interceptedPopup: ListPopupImpl? = null
    val interceptorDisposable = Disposer.newDisposable(parentDisposable)
    UiInterceptors.registerPossible(
      interceptorDisposable,
      object : UiInterceptors.UiInterceptor<ListPopupImpl>(ListPopupImpl::class.java) {
        override fun doIntercept(component: ListPopupImpl) {
          interceptedPopup = component
        }
      },
    )
    try {
      executeAction(
        newTabAction,
        createTestEvent(
          actionButton,
          project,
          extra =
            DataSnapshotProvider {
              it[PlatformCoreDataKeys.CONTEXT_COMPONENT] = actionButton
              it[PlatformDataKeys.CONTENT_MANAGER] = targetContentManager
            },
        ),
      )
    } finally {
      Disposer.dispose(interceptorDisposable)
    }
    val popup = checkNotNull(interceptedPopup)
    // AbstractPopup.showImpl returns early before calling beforeShow() when intercepted or in headless environments;
    // invoke beforeShow() explicitly so ListPopupImpl attaches its mouse and motion listeners, then remove from
    // StackingPopupDispatcher since no popup window is shown in headless mode.
    AbstractPopup::class.java.getDeclaredMethod("beforeShow").apply { isAccessible = true }.invoke(popup)
    StackingPopupDispatcher.getInstance().onPopupHidden(popup)
    return popup
  }

  private fun findItemIndex(list: JList<*>, textPrefix: String): Int {
    for (i in 0 until list.model.size) {
      val item = list.model.getElementAt(i) as? PopupFactoryImpl.ActionItem ?: continue
      if (item.text.htmlToPlainText().startsWith(textPrefix)) {
        return i
      }
    }
    throw AssertionError("No popup item starting with '$textPrefix'")
  }

  private fun getRenderedSeparatorHeight(list: JList<*>, index: Int): Int {
    val item = list.model.getElementAt(index)
    @Suppress("UNCHECKED_CAST") val cellRenderer = ExpandedItemListCellRendererWrapper.unwrap(list.cellRenderer) as ListCellRenderer<Any>
    val renderer = ExpandedItemRendererComponentWrapper.unwrap(cellRenderer.getListCellRendererComponent(list, item, index, false, false))
    val north = ((renderer as? Container)?.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.NORTH)
    return north?.takeIf { it.isVisible }?.preferredSize?.height ?: 0
  }

  private fun getSubmenuButtonBoundaryX(cellBounds: Rectangle): Int {
    val nextStepBounds = Rectangle(cellBounds)
    JBInsets.removeFrom(nextStepBounds, UIUtil.getListCellPadding())
    val nextStepBoundaryX = nextStepBounds.x + nextStepBounds.width - 20
    val inlineBounds = Rectangle(cellBounds)
    val leftRightInset = JBUI.CurrentTheme.Popup.Selection.LEFT_RIGHT_INSET.get()
    JBInsets.removeFrom(inlineBounds, JBUI.insets(0, leftRightInset, 0, leftRightInset))
    @Suppress("UnstableApiUsage") val inlineBoundaryX = inlineBounds.x + inlineBounds.width - buttonWidth()
    return minOf(nextStepBoundaryX, inlineBoundaryX)
  }

  private fun dispatchMouseClick(component: JComponent, x: Int, y: Int, button: Int) {
    dispatchMousePress(component, x, y, button)
    dispatchMouseRelease(component, x, y, button)
  }

  private fun dispatchMousePress(component: JComponent, x: Int, y: Int, button: Int) {
    // Dispatch directly to mouse listeners (skipping BasicListUI$Handler on BUTTON1) because both
    // ListPopupImpl.MyList.processMouseEvent and BasicListUI$Handler.adjustSelection query
    // HeadlessToolkit.getMenuShortcutKeyMask*(), which throws HeadlessException in headless test environments.
    val event = MouseEvent(component, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(), 0, x, y, x, y, 1, false, button)
    for (listener in component.mouseListeners) {
      if (button == MouseEvent.BUTTON1 && listener.javaClass.name.startsWith("javax.swing.plaf.basic.BasicListUI")) {
        continue
      }
      listener.mousePressed(event)
    }
    dispatchAllEventsInIdeEventQueue()
  }

  private fun dispatchMouseRelease(component: JComponent, x: Int, y: Int, button: Int) {
    val event = MouseEvent(component, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0, x, y, x, y, 1, false, button)
    for (listener in component.mouseListeners) {
      listener.mouseReleased(event)
    }
    dispatchAllEventsInIdeEventQueue()
  }

  private fun dispatchMouseMove(component: JComponent, x: Int, y: Int) {
    // ListPopupImpl.MyMouseMotionListener ignores the very first mouseMoved event while initializing myLastMouseLocation,
    // so send an initial move at a distinct coordinate first.
    val initEvent =
      MouseEvent(
        component,
        MouseEvent.MOUSE_MOVED,
        System.currentTimeMillis(),
        0,
        x - 1,
        y,
        x - 1,
        y,
        0,
        false,
        MouseEvent.NOBUTTON,
      )
    val moveEvent = MouseEvent(component, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, x, y, x, y, 0, false, MouseEvent.NOBUTTON)
    for (listener in component.mouseMotionListeners) {
      listener.mouseMoved(initEvent)
      listener.mouseMoved(moveEvent)
    }
    dispatchAllEventsInIdeEventQueue()
  }
}

private fun String.htmlToPlainText(): String =
  replace(Regex("<[^>]+>"), "").trim().replace("&gt;", ">").replace("&lt;", "<").replace("&nbsp;", " ").replace(Regex("\\s+"), " ")
