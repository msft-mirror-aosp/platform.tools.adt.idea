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
package com.android.tools.idea.streaming.emulator

import com.android.SdkConstants.PRIMARY_DISPLAY_ID
import com.android.emulator.control.DisplayConfiguration
import com.android.emulator.control.DisplayPowerModeNotification
import com.android.emulator.control.LedIndicator
import com.android.emulator.control.Posture.PostureValue
import com.android.emulator.control.ThemingStyle
import com.android.mockito.kotlin.whenever
import com.android.sdklib.AndroidVersion
import com.android.sdklib.util.ProcessHandleProvider
import com.android.testutils.GoldenImageRule
import com.android.testutils.ProcessHandleProviderRule
import com.android.testutils.waitForCondition
import com.android.tools.adtui.ImageUtils
import com.android.tools.adtui.actions.createTestEvent
import com.android.tools.adtui.actions.executeAction
import com.android.tools.adtui.actions.updateAndGetActionPresentation
import com.android.tools.adtui.common.AdtUiCursorType
import com.android.tools.adtui.common.AdtUiCursorsProvider
import com.android.tools.adtui.common.TestAdtUiCursorsProvider
import com.android.tools.adtui.common.replaceAdtUiCursorWithPredefinedCursor
import com.android.tools.adtui.swing.DataManagerRule
import com.android.tools.adtui.swing.FakeKeyboardFocusManager
import com.android.tools.adtui.swing.FakeMouse
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.HeadlessDialogRule
import com.android.tools.adtui.swing.HeadlessRootPaneContainer
import com.android.tools.adtui.swing.IconLoaderRule
import com.android.tools.adtui.swing.PortableUiFontRule
import com.android.tools.adtui.swing.findModelessDialog
import com.android.tools.adtui.swing.getDescendant
import com.android.tools.adtui.swing.popup.ActionPopupMenuRule
import com.android.tools.adtui.swing.popup.JBPopupRule
import com.android.tools.idea.avdmanager.AvdManagerConnection
import com.android.tools.idea.avdmanager.EmulatorLogListener
import com.android.tools.idea.editors.liveedit.ui.LiveEditNotificationGroup
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.protobuf.TextFormat.shortDebugString
import com.android.tools.idea.streaming.EmulatorSettings
import com.android.tools.idea.streaming.actions.FloatingXrToolbarState
import com.android.tools.idea.streaming.actions.PanAction
import com.android.tools.idea.streaming.actions.ToggleFloatingXrToolbarAction
import com.android.tools.idea.streaming.actions.ZoomAction
import com.android.tools.idea.streaming.core.ClipboardSynchronizationDisablementRule
import com.android.tools.idea.streaming.core.FloatingToolbarContainer
import com.android.tools.idea.streaming.core.STREAMING_CONTENT_PANEL_KEY
import com.android.tools.idea.streaming.core.SplitPanel
import com.android.tools.idea.streaming.core.ZoomType
import com.android.tools.idea.streaming.core.expandFloatingToolbar
import com.android.tools.idea.streaming.emulator.EmulatorConfiguration.PostureDescriptor
import com.android.tools.idea.streaming.emulator.EmulatorToolWindowPanel.MultiDisplayStateStorage
import com.android.tools.idea.streaming.emulator.FakeEmulator.Companion.IGNORE_SCREENSHOT_CALL_FILTER
import com.android.tools.idea.streaming.emulator.FakeEmulator.GrpcCallRecord
import com.android.tools.idea.streaming.emulator.actions.EmulatorFoldingAction
import com.android.tools.idea.streaming.emulator.actions.EmulatorShowVirtualSensorsAction
import com.android.tools.idea.streaming.emulator.xr.EmulatorXrInputController
import com.android.tools.idea.streaming.xr.AbstractXrInputController.Companion.UNKNOWN_PASSTHROUGH_COEFFICIENT
import com.android.tools.idea.streaming.xr.XrInputMode
import com.android.tools.idea.testing.flags.overrideForTest
import com.android.tools.idea.testing.mockStatic
import com.android.tools.idea.testing.override
import com.android.tools.idea.testing.registerServiceInstance
import com.android.tools.idea.ui.screenrecording.ScreenRecordingSupportedCache
import com.google.common.truth.Truth.assertThat
import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.ide.ActivityTracker
import com.intellij.ide.DataManager
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.laf.UIThemeLookAndFeelInfoImpl
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.replaceService
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.LayeredIcon
import com.intellij.ui.components.JBLabel
import com.intellij.ui.popup.PopupFactoryImpl
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.components.BorderLayoutPanel
import icons.StudioIcons
import icons.StudioIcons.LayoutEditor.Toolbar.PAN_TOOL
import icons.StudioIcons.LayoutEditor.Toolbar.PAN_TOOL_SELECTED
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.MouseInfo
import java.awt.Point
import java.awt.PointerInfo
import java.awt.event.FocusEvent
import java.awt.event.InputEvent.BUTTON3_DOWN_MASK
import java.awt.event.InputEvent.CTRL_DOWN_MASK
import java.awt.event.InputEvent.SHIFT_DOWN_MASK
import java.awt.event.KeyEvent.VK_A
import java.awt.event.KeyEvent.VK_CONTROL
import java.awt.event.KeyEvent.VK_D
import java.awt.event.KeyEvent.VK_DOWN
import java.awt.event.KeyEvent.VK_E
import java.awt.event.KeyEvent.VK_END
import java.awt.event.KeyEvent.VK_ENTER
import java.awt.event.KeyEvent.VK_HOME
import java.awt.event.KeyEvent.VK_LEFT
import java.awt.event.KeyEvent.VK_PAGE_DOWN
import java.awt.event.KeyEvent.VK_PAGE_UP
import java.awt.event.KeyEvent.VK_Q
import java.awt.event.KeyEvent.VK_RIGHT
import java.awt.event.KeyEvent.VK_S
import java.awt.event.KeyEvent.VK_SHIFT
import java.awt.event.KeyEvent.VK_UP
import java.awt.event.KeyEvent.VK_W
import java.awt.event.MouseEvent
import java.awt.event.MouseEvent.MOUSE_MOVED
import java.nio.file.Path
import java.util.concurrent.TimeoutException
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.JViewport
import javax.swing.SwingUtilities
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Tests for [EmulatorToolWindowPanel] and some of its toolbar actions. */
@Suppress("OPT_IN_USAGE")
@RunsInEdt
class EmulatorToolWindowPanelTest {

  companion object {
    @JvmField @ClassRule val iconRule = IconLoaderRule()
  }

  private val projectRule = ProjectRule()
  private val emulatorRule = FakeEmulatorRule()
  private val goldenImageRule = GoldenImageRule("tools/adt/idea/streaming/testData/EmulatorToolWindowPanelTest/golden")
  private val popupRule = JBPopupRule()
  private val actionPopupRule = ActionPopupMenuRule()
  private val disposableRule = DisposableRule()
  @get:Rule
  val ruleChain =
    RuleChain(
      projectRule,
      DataManagerRule(projectRule),
      ClipboardSynchronizationDisablementRule(),
      emulatorRule,
      ProcessHandleProviderRule(),
      PortableUiFontRule(),
      goldenImageRule,
      popupRule,
      actionPopupRule,
      EdtRule(),
      HeadlessDialogRule(),
      disposableRule,
    )

  private var nullableEmulator: FakeEmulator? = null

  private var emulator: FakeEmulator
    get() = nullableEmulator ?: throw IllegalStateException()
    set(value) {
      nullableEmulator = value
    }

  private lateinit var panel: EmulatorToolWindowPanel
  private lateinit var fakeUi: FakeUi
  private val project
    get() = projectRule.project

  private val testRootDisposable
    get() = disposableRule.disposable

  private val popupFactory
    get() = popupRule.fakePopupFactory

  @Before
  fun setUp() {
    StudioFlags.EMBEDDED_EMULATOR_XR_HAND_AND_EYE_CURSORS.overrideForTest(true, testRootDisposable)
    val mockScreenRecordingCache = mock<ScreenRecordingSupportedCache>()
    whenever(mockScreenRecordingCache.isScreenRecordingSupported(any())).thenReturn(true)
    projectRule.project.registerServiceInstance(ScreenRecordingSupportedCache::class.java, mockScreenRecordingCache, testRootDisposable)
  }

  @Test
  fun testAppearanceAndToolbarActions() {
    panel = createWindowPanelForPhone()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_PHONE)

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(400, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 363 height: 515")
    assertAppearance("AppearanceAndToolbarActions1", maxPercentDifferentMac = 0.03, maxPercentDifferentWindows = 0.3)

    // Check push button actions.
    val pushButtonCases =
      listOf(
        Pair("Power", "Power"),
        Pair("Volume Up", "AudioVolumeUp"),
        Pair("Volume Down", "AudioVolumeDown"),
        Pair("Back", "GoBack"),
        Pair("Home", "GoHome"),
        Pair("Overview", "AppSwitch"),
      )
    var streamInputCall: GrpcCallRecord? = null
    for ((buttonName, keyName) in pushButtonCases) {
      val button = fakeUi.getComponent<ActionButton> { it.action.templateText == buttonName }
      fakeUi.mousePressOn(button)
      if (streamInputCall == null) {
        streamInputCall = getNextGrpcCallIgnoringStreamScreenshot()
        assertThat(streamInputCall.methodName).isEqualTo("android.emulation.control.EmulatorController/streamInputEvent")
      }
      assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { key: \"$keyName\" }")
      fakeUi.mouseRelease()
      assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { eventType: keyup key: \"$keyName\" }")
    }

    streamInputCall as GrpcCallRecord
    // Check EmulatorPowerButtonAction invoked by a keyboard shortcut.
    executeAction("android.device.power.button", emulatorView, project, place = ActionPlaces.KEYBOARD_SHORTCUT)
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { eventType: keypress key: \"Power\" }")

    // Check EmulatorPowerAndVolumeUpButtonAction invoked by a keyboard shortcut.
    executeAction(
      "android.device.power.and.volume.up.button",
      emulatorView,
      project,
      place = ActionPlaces.KEYBOARD_SHORTCUT,
      modifiers = CTRL_DOWN_MASK or SHIFT_DOWN_MASK,
    )
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { key: \"VolumeUp\" }")
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { eventType: keypress key: \"Power\" }")
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { eventType: keyup key: \"VolumeUp\" }")

    // Check that the Fold/Unfold action is hidden because the device is not foldable.
    assertThat(updateAndGetActionPresentation("android.device.postures", emulatorView, project).isVisible).isFalse()

    // Ensures that LiveEditAction starts off hidden since it's disconnected.
    assertThat(fakeUi.findComponent<LiveEditNotificationGroup>()).isNull()

    assertThat(streamScreenshotCall.completion.isCancelled).isFalse()

    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testWearToolbarActionsApi30() {
    val avdFolder = FakeEmulator.createWatchAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(30, 0))
    panel = createWindowPanel(avdFolder)

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_WEAR)

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(430, 578)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 320 height: 320")
    assertAppearance("WearToolbarActions1", maxPercentDifferentMac = 0.04, maxPercentDifferentWindows = 0.15)

    // Check Wear1ButtonAction.
    var button = fakeUi.getComponent<ActionButton> { it.action.templateText == "Button 1" }
    fakeUi.mouseClickOn(button)
    val streamInputCall = emulator.getNextGrpcCall(2.seconds)
    assertThat(streamInputCall.methodName).isEqualTo("android.emulation.control.EmulatorController/streamInputEvent")
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { key: \"GoHome\" }")
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { eventType: keyup key: \"GoHome\" }")

    // Check Wear2ButtonAction.
    button = fakeUi.getComponent { it.action.templateText == "Button 2" }
    fakeUi.mousePressOn(button)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { key: \"Power\" }")
    fakeUi.mouseRelease()
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { eventType: keyup key: \"Power\" }")

    // Check PalmAction.
    button = fakeUi.getComponent { it.action.templateText == "Palm" }
    fakeUi.mouseClickOn(button)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { eventType: keypress key: \"Standby\" }")

    // Check TiltAction.
    button = fakeUi.getComponent { it.action.templateText == "Tilt" }
    fakeUi.mouseClickOn(button)
    val call = emulator.getNextGrpcCall(2.seconds)
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setPhysicalModel")
    assertThat(shortDebugString(call.request)).isEqualTo("target: WRIST_TILT value { data: 1.0 }")

    // Check that the buttons not applicable to Wear OS 3 are hidden.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Power" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Up" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Down" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Left" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Right" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Home" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Overview" }).isNull()

    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testWearToolbarActionsApi28() {
    val avdFolder = FakeEmulator.createWatchAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(28, 0))
    panel = createWindowPanel(avdFolder)

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    panel.size = Dimension(430, 450)
    fakeUi.layoutAndDispatchEvents()

    // Check toolbar buttons.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Button 1" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Button 2" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Palm" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Tilt" }).isNotNull()

    // Check that the buttons not applicable to Wear OS are hidden.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Power" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Up" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Down" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Left" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Right" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Home" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Overview" }).isNull()

    val streamScreenshotCall = emulator.getNextGrpcCall(2.seconds)
    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testWearToolbarActionsApi26() {
    val avdFolder = FakeEmulator.createWatchAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(26, 0))
    panel = createWindowPanel(avdFolder)

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    panel.size = Dimension(430, 450)
    fakeUi.layoutAndDispatchEvents()

    // Check that the buttons specific to API 30 and API 28 are hidden.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Button 1" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Button 2" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Palm" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Tilt" }).isNull()

    // Check that the generic Android buttons are visible on API 26.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Power" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Home" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Overview" }).isNotNull()

    // Check that the buttons not applicable to Wear OS are hidden.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Up" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Down" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Left" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Right" }).isNull()

    val streamScreenshotCall = emulator.getNextGrpcCall(2.seconds)
    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testXrHeadsetToolbarActions() {
    // Move XR buttons to the Running Devices toolbar to check its appearance.
    service<FloatingXrToolbarState>()::floatingXrToolbarEnabled.override(false, testRootDisposable)
    panel = createWindowPanelForXrHeadset()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_HEADSET)

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(600, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 600 height: 565")
    assertThat(emulatorView.isPannable).isFalse()
    emulatorView.isPanning = true
    assertThat(emulatorView.isPanning).isFalse()

    // Check that the buttons not applicable to XR devices are hidden.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Power" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Up" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Down" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Left" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Right" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Back" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Home" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Overview" }).isNotNull()

    // Check XR-specific actions.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Reset View" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Toggle Passthrough" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Environment Visibility" }).isNull()

    val xrInputController = EmulatorXrInputController.getInstance(project, emulatorView.emulator)
    waitForCondition(2.seconds) { xrInputController.passthroughCoefficient != UNKNOWN_PASSTHROUGH_COEFFICIENT }
    assertAppearance("XrHeadsetToolbarActions1", maxPercentDifferentMac = 0.04, maxPercentDifferentWindows = 0.15)

    assertThat(xrInputController.inputMode).isEqualTo(XrInputMode.HAND)
    val modes =
      mapOf(
        "View Direction" to XrInputMode.VIEW_DIRECTION,
        "Move Right/Left and Up/Down" to XrInputMode.LOCATION_IN_SPACE_XY,
        "Move Forward/Backward" to XrInputMode.LOCATION_IN_SPACE_Z,
      )
    for ((actionName, mode) in modes) {
      fakeUi.mouseClickOn(fakeUi.getComponent<ActionButton> { it.action.templateText == actionName })
      assertThat(xrInputController.inputMode).isEqualTo(mode)
    }

    val interactButton = fakeUi.getComponent<ActionButton> { it.action.templateText == "Interact with Apps" }
    ActivityTracker.getInstance().inc()
    fakeUi.updateToolbarsIfNecessary()
    assertThat(interactButton.isSelected).isFalse()
    assertThat(interactButton.presentation.icon).isEqualTo(StudioIcons.Emulator.XR.HAND_TRACKING)

    val actionTextsModesAndIcons =
      listOf(
        Triple("Hand Tracking", XrInputMode.HAND, StudioIcons.Emulator.XR.HAND_TRACKING),
        Triple("Eye Tracking", XrInputMode.EYE, StudioIcons.Emulator.XR.EYE_GAZE),
        Triple("Connected Mouse and Keyboard", XrInputMode.MOUSE, StudioIcons.Emulator.Toolbar.HARDWARE_INPUT),
      )
    var previousAppInteractionMode = XrInputMode.HAND
    for ((actionText, mode, expectedIcon) in actionTextsModesAndIcons) {
      fakeUi.mouseClickOn(interactButton)
      assertThat(xrInputController.inputMode).isEqualTo(previousAppInteractionMode)
      fakeUi.mouseClickOn(interactButton)
      val popup = popupFactory.getNextListPopup<Any>(2.seconds)
      val index = popup.actions.indexOfFirst { it.templateText == actionText }
      assertThat(index).isAtLeast(0)
      executeAction(popup.actions[index], emulatorView, project)
      popup.cancel()
      assertThat(xrInputController.inputMode).isEqualTo(mode)
      ActivityTracker.getInstance().inc()
      fakeUi.updateToolbarsIfNecessary()
      assertThat(interactButton.isSelected).isTrue()
      assertThat(interactButton.presentation.icon).isEqualTo(expectedIcon)
      previousAppInteractionMode = mode
      fakeUi.mouseClickOn(fakeUi.getComponent<ActionButton> { it.action.templateText == "View Direction" })
    }

    xrInputController.inputMode = XrInputMode.MOUSE
    ActivityTracker.getInstance().inc()
    fakeUi.updateToolbarsIfNecessary()

    // Clear focus and hover states from toolbar buttons to match golden image.
    fakeUi.mouse.moveTo(0, 0)
    fakeUi.keyboard.setFocus(emulatorView)

    val button = fakeUi.getComponent<ActionButton> { it.action.templateText == "Home" }
    fakeUi.mousePressOn(button)
    val streamInputCall = getNextGrpcCallIgnoringStreamScreenshot()
    assertThat(streamInputCall.methodName).isEqualTo("android.emulation.control.EmulatorController/streamInputEvent")
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { key: \"AllApps\" }")
    fakeUi.mouseRelease()
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { eventType: keyup key: \"AllApps\" }")

    fakeUi.mouseClickOn(fakeUi.getComponent<ActionButton> { it.action.templateText == "Reset View" })
    assertThat(streamInputCall.methodName).isEqualTo("android.emulation.control.EmulatorController/streamInputEvent")
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("xr_command { }")

    assertThat(xrInputController.passthroughCoefficient).isEqualTo(0f)
    val togglePassthroughButton = fakeUi.getComponent<ActionButton> { it.action.templateText == "Toggle Passthrough" }
    assertThat(togglePassthroughButton.isSelected).isFalse()
    fakeUi.mouseClickOn(togglePassthroughButton)
    val call = getNextGrpcCallIgnoringStreamScreenshot()
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setXrOptions")
    assertThat(shortDebugString(call.request)).isEqualTo("passthrough_coefficient: 1.0")
    waitForCondition(2.seconds) { xrInputController.passthroughCoefficient != 0f }
    assertThat(xrInputController.passthroughCoefficient).isEqualTo(1f)
    fakeUi.updateToolbarsIfNecessary()
    assertThat(togglePassthroughButton.isSelected).isTrue()

    val toggleAction = ToggleFloatingXrToolbarAction()
    executeAction(toggleAction, emulatorView, project, ActionPlaces.TOOLWINDOW_POPUP)
    assertAppearance("XrHeadsetToolbarActions2", maxPercentDifferentMac = 0.04, maxPercentDifferentWindows = 0.15)

    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testXrGlassesToolbarActions() {
    // Move XR buttons to the Running Devices toolbar to check its appearance.
    service<FloatingXrToolbarState>()::floatingXrToolbarEnabled.override(false, testRootDisposable)
    panel = createWindowPanelForXrGlasses()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_HEADSET)

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(600, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 600 height: 565")
    assertThat(emulatorView.isPannable).isFalse()
    emulatorView.isPanning = true
    assertThat(emulatorView.isPanning).isFalse()

    // Check that the buttons not applicable to XR devices are hidden.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Power" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Up" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Down" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Left" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Right" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Back" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Home" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Overview" }).isNotNull()

    // Check XR-specific actions.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Reset View" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Toggle Passthrough" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Environment Visibility" }).isNotNull()

    val xrInputController = EmulatorXrInputController.getInstance(project, emulatorView.emulator)
    waitForCondition(2.seconds) { xrInputController.passthroughCoefficient != UNKNOWN_PASSTHROUGH_COEFFICIENT }
    assertAppearance("XrGlassesToolbarActions1", maxPercentDifferentMac = 0.04, maxPercentDifferentWindows = 0.15)

    assertThat(xrInputController.inputMode).isEqualTo(XrInputMode.HAND)
    val modes =
      mapOf(
        "View Direction" to XrInputMode.VIEW_DIRECTION,
        "Move Right/Left and Up/Down" to XrInputMode.LOCATION_IN_SPACE_XY,
        "Move Forward/Backward" to XrInputMode.LOCATION_IN_SPACE_Z,
      )
    for ((actionName, mode) in modes) {
      fakeUi.mouseClickOn(fakeUi.getComponent<ActionButton> { it.action.templateText == actionName })
      assertThat(xrInputController.inputMode).isEqualTo(mode)
    }

    val actionIdsAndModes =
      mapOf("android.streaming.xr.interaction.hand" to XrInputMode.HAND, "android.streaming.xr.interaction.eye" to XrInputMode.EYE)
    for ((actionId, mode) in actionIdsAndModes) {
      executeAction(actionId, emulatorView, project)
      assertThat(xrInputController.inputMode).isEqualTo(mode)
    }

    val button = fakeUi.getComponent<ActionButton> { it.action.templateText == "Home" }
    fakeUi.mousePressOn(button)
    val streamInputCall = getNextGrpcCallIgnoringStreamScreenshot()
    assertThat(streamInputCall.methodName).isEqualTo("android.emulation.control.EmulatorController/streamInputEvent")
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { key: \"AllApps\" }")
    fakeUi.mouseRelease()
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("key_event { eventType: keyup key: \"AllApps\" }")

    fakeUi.mouseClickOn(fakeUi.getComponent<ActionButton> { it.action.templateText == "Reset View" })
    assertThat(streamInputCall.methodName).isEqualTo("android.emulation.control.EmulatorController/streamInputEvent")
    assertThat(shortDebugString(streamInputCall.request)).isEqualTo("xr_command { }")

    assertThat(xrInputController.passthroughCoefficient).isEqualTo(0f)
    assertThat(xrInputController.dimmingCoefficient).isEqualTo(0f)
    val environmentVisibilityButton = fakeUi.getComponent<ActionButton> { it.action.templateText == "Environment Visibility" }
    fakeUi.mouseClickOn(environmentVisibilityButton)
    val popup = popupFactory.getNextPopup(2.seconds)
    val ui = FakeUi(popup.component)
    val slider = ui.getComponent<JSlider>()
    assertThat(slider.value).isEqualTo(0)
    assertThat(slider.isEnabled).isTrue()
    ui.layoutAndDispatchEvents()
    slider.value = 3
    ui.layoutAndDispatchEvents()
    val call = getNextGrpcCallIgnoringStreamScreenshot()
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setXrOptions")
    assertThat(shortDebugString(call.request)).isEqualTo("passthrough_coefficient: 1.0 dimming_value: 0.75")
    waitForCondition(2.seconds) { xrInputController.dimmingCoefficient != 0f }
    assertThat(xrInputController.dimmingCoefficient).isEqualTo(0.75f)

    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testDisplayGlassesToolbarActions() {
    val avdFolder = FakeEmulator.createDisplayGlassesAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(36, 0))
    panel = createWindowPanel(avdFolder)

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_GLASS)

    // Check appearance.
    emulator.setLedState(LedIndicator.Facing.INSIDE, Color.GREEN)
    emulator.setLedState(LedIndicator.Facing.OUTSIDE, Color.RED)
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(430, 450)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 1146 height: 724")
    assertAppearance("DisplayGlassesToolbarActions1", maxPercentDifferentMac = 0.04, maxPercentDifferentWindows = 0.15)
    emulator.clearGrpcCallLog()

    var button = fakeUi.getComponent<ActionButton> { it.action.templateText == "Connect/Disconnect Microphone" }
    assertThat(button.isSelected).isFalse()
    fakeUi.mouseClickOn(button)
    var call = emulator.getNextGrpcCall(2.seconds)
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setMicrophoneState")
    assertThat(shortDebugString(call.request)).isEqualTo("realAudioEnabled: true")
    fakeUi.layoutAndDispatchEvents()
    fakeUi.mouseClickOn(button)
    call = emulator.getNextGrpcCall(2.seconds)
    assertThat(shortDebugString(call.request)).isEqualTo("")
    fakeUi.layoutAndDispatchEvents()
    assertThat(button.isSelected).isFalse()

    button = fakeUi.getComponent<ActionButton> { it.action.templateText == "Camera" }
    fakeUi.mouseClickOn(button)
    val streamInputCall = emulator.getNextGrpcCall(2.seconds)
    assertThat(streamInputCall.methodName).isEqualTo("android.emulation.control.EmulatorController/streamInputEvent")
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { key: \"Stem1\" }")
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { eventType: keyup key: \"Stem1\" }")

    button = fakeUi.getComponent<ActionButton> { it.action.templateText == "Display" }
    fakeUi.mouseClickOn(button)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { key: \"Stem2\" }")
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { eventType: keyup key: \"Stem2\" }")

    // Check that the buttons not applicable to AI Glasses are hidden.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Power" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Left" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Right" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Home" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Overview" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Hardware Input" }).isNull()

    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testDisplayGlassesDisplayOffIndicator() {
    val avdFolder = FakeEmulator.createDisplayGlassesAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(36, 0))
    panel = createWindowPanel(avdFolder)

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()

    emulator.setLedState(LedIndicator.Facing.INSIDE, Color.GREEN)
    emulator.setLedState(LedIndicator.Facing.OUTSIDE, Color.RED)
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(430, 450)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)

    val displayOffIndicator = fakeUi.getComponent<JBLabel> { it.text == "Display off" }.parent
    assertThat(displayOffIndicator.isVisible).isFalse()

    emulator.setDisplayPowerMode(PRIMARY_DISPLAY_ID, DisplayPowerModeNotification.PowerMode.OFF)
    panel.waitForFrame(++frameNumber, 2.seconds)
    waitForCondition(2.seconds) { displayOffIndicator.isVisible }
    assertAppearance(
      "DisplayGlassesDisplayOff1",
      maxPercentDifferentLinux = 0.002,
      maxPercentDifferentMac = 0.04,
      maxPercentDifferentWindows = 0.15,
    )

    emulator.setDisplayPowerMode(PRIMARY_DISPLAY_ID, DisplayPowerModeNotification.PowerMode.ON)
    panel.waitForFrame(++frameNumber, 2.seconds)
    waitForCondition(2.seconds) { !displayOffIndicator.isVisible }

    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testAudioGlassesToolbarActions() {
    val avdFolder = FakeEmulator.createAudioGlassesAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(36, 0))
    panel = createWindowPanel(avdFolder)

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()

    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_GLASS)

    // Check appearance.
    val noDisplayIndicator = fakeUi.getComponent<JBLabel> { it.text == "No display" }.parent
    assertThat(noDisplayIndicator.isVisible).isTrue()

    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(430, 450)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 430 height: 362")
    assertAppearance(
      "AudioGlassesToolbarActions1",
      maxPercentDifferentLinux = 0.002,
      maxPercentDifferentMac = 0.04,
      maxPercentDifferentWindows = 0.15,
    )
    emulator.clearGrpcCallLog()

    var button = fakeUi.getComponent<ActionButton> { it.action.templateText == "Connect/Disconnect Microphone" }
    assertThat(button.isSelected).isFalse()
    fakeUi.mouseClickOn(button)
    var call = emulator.getNextGrpcCall(2.seconds)
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setMicrophoneState")
    assertThat(shortDebugString(call.request)).isEqualTo("realAudioEnabled: true")
    fakeUi.layoutAndDispatchEvents()
    fakeUi.mouseClickOn(button)
    call = emulator.getNextGrpcCall(2.seconds)
    assertThat(shortDebugString(call.request)).isEqualTo("")
    fakeUi.layoutAndDispatchEvents()
    assertThat(button.isSelected).isFalse()

    button = fakeUi.getComponent<ActionButton> { it.action.templateText == "Camera" }
    fakeUi.mouseClickOn(button)
    val streamInputCall = emulator.getNextGrpcCall(2.seconds)
    assertThat(streamInputCall.methodName).isEqualTo("android.emulation.control.EmulatorController/streamInputEvent")
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { key: \"Stem1\" }")
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { eventType: keyup key: \"Stem1\" }")

    // Check that the buttons not applicable to displayless AI Glasses are hidden.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Display" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Power" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Left" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Right" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Home" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Overview" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Hardware Input" }).isNull()

    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testXrMouseInput() {
    panel = createWindowPanelForXrHeadset()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_HEADSET)

    ApplicationManager.getApplication().replaceService(AdtUiCursorsProvider::class.java, TestAdtUiCursorsProvider(), testRootDisposable)
    val handCursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    val handPressedCursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
    val eyeCursor = Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR)
    val eyePressedCursor = Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR)
    replaceAdtUiCursorWithPredefinedCursor(AdtUiCursorType.XR_HAND_INPUT, handCursor)
    replaceAdtUiCursorWithPredefinedCursor(AdtUiCursorType.XR_HAND_INPUT_PRESSED, handPressedCursor)
    replaceAdtUiCursorWithPredefinedCursor(AdtUiCursorType.XR_EYE_INPUT, eyeCursor)
    replaceAdtUiCursorWithPredefinedCursor(AdtUiCursorType.XR_EYE_INPUT_PRESSED, eyePressedCursor)

    val pointerInfo = mock<PointerInfo>()
    whenever(pointerInfo.location).thenAnswer { Point(100, 100) }
    val mouseInfoMock = mockStatic<MouseInfo>(testRootDisposable)
    mouseInfoMock.whenever<Any?> { MouseInfo.getPointerInfo() }.thenReturn(pointerInfo)

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(600, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 600 height: 565")

    val xrInputController = EmulatorXrInputController.getInstance(project, emulatorView.emulator)
    val testCases =
      listOf(
        Triple(XrInputMode.HAND, "xr_hand_event", handCursor to handPressedCursor),
        Triple(XrInputMode.EYE, "xr_eye_event", eyeCursor to eyePressedCursor),
        Triple(XrInputMode.MOUSE, "mouse_event", Cursor.getDefaultCursor() to Cursor.getDefaultCursor()),
      )
    var streamInputCall: GrpcCallRecord? = null
    for ((inputMode, expectedEvent, cursors) in testCases) {
      val (defaultCursor, pressedCursor) = cursors
      xrInputController.inputMode = inputMode
      assertThat(panel.findComponentAt(100, 100)?.cursor).isEqualTo(defaultCursor)
      fakeUi.mouse.moveTo(100, 100)
      assertThat(panel.findComponentAt(100, 100)?.cursor).isEqualTo(defaultCursor)
      val call = streamInputCall ?: getNextGrpcCallIgnoringStreamScreenshot().also { streamInputCall = it }
      assertThat(shortDebugString(call.getNextRequest(1.seconds))).isEqualTo("$expectedEvent { x: 378 y: 296 }")
      fakeUi.mouse.press(100, 100)
      assertThat(panel.findComponentAt(100, 100)?.cursor).isEqualTo(pressedCursor)
      assertThat(shortDebugString(call.getNextRequest(1.seconds))).isEqualTo("$expectedEvent { x: 378 y: 296 buttons: 1 }")
      fakeUi.mouse.dragTo(500, 200)
      assertThat(panel.findComponentAt(500, 200)?.cursor).isEqualTo(pressedCursor)
      assertThat(shortDebugString(call.getNextRequest(1.seconds))).isEqualTo("$expectedEvent { x: 2190 y: 749 buttons: 1 }")
      fakeUi.mouse.release()
      assertThat(panel.findComponentAt(500, 200)?.cursor).isEqualTo(defaultCursor)
      assertThat(shortDebugString(call.getNextRequest(1.seconds))).isEqualTo("$expectedEvent { x: 2190 y: 749 }")
    }
  }

  @Test
  fun testXrKeyboardNavigation() {
    panel = createWindowPanelForXrHeadset()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_HEADSET)

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(600, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 600 height: 565")

    val xrInputController = EmulatorXrInputController.getInstance(project, emulatorView.emulator)
    xrInputController.inputMode = XrInputMode.VIEW_DIRECTION
    ActivityTracker.getInstance().inc()
    fakeUi.updateToolbarsIfNecessary()
    fakeUi.keyboard.setFocus(emulatorView)
    fakeUi.keyboard.press(VK_ENTER)
    val streamInputCall = getNextGrpcCallIgnoringStreamScreenshot()
    // Keys that are not used for navigation produce keypress events.
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("key_event { eventType: keypress key: \"Enter\" }")
    fakeUi.keyboard.release(VK_ENTER)

    val velocityKeys =
      mapOf(
        VK_W to "xr_head_velocity_event { z: -1.0 }",
        VK_A to "xr_head_velocity_event { x: -1.0 }",
        VK_S to "xr_head_velocity_event { z: 1.0 }",
        VK_D to "xr_head_velocity_event { x: 1.0 }",
        VK_Q to "xr_head_velocity_event { y: -1.0 }",
        VK_E to "xr_head_velocity_event { y: 1.0 }",
      )
    for ((k, event) in velocityKeys) {
      fakeUi.keyboard.press(k)
      assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo(event)
      fakeUi.keyboard.release(k)
      assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_velocity_event { }")
    }

    val angularVelocityKeys =
      mapOf(
        VK_RIGHT to "xr_head_angular_velocity_event { omega_y: -0.5235988 }",
        VK_LEFT to "xr_head_angular_velocity_event { omega_y: 0.5235988 }",
        VK_UP to "xr_head_angular_velocity_event { omega_x: 0.5235988 }",
        VK_DOWN to "xr_head_angular_velocity_event { omega_x: -0.5235988 }",
        VK_PAGE_UP to "xr_head_angular_velocity_event { omega_x: 0.5235988 omega_y: -0.5235988 }",
        VK_PAGE_DOWN to "xr_head_angular_velocity_event { omega_x: -0.5235988 omega_y: -0.5235988 }",
        VK_HOME to "xr_head_angular_velocity_event { omega_x: 0.5235988 omega_y: 0.5235988 }",
        VK_END to "xr_head_angular_velocity_event { omega_x: -0.5235988 omega_y: 0.5235988 }",
      )
    for ((k, event) in angularVelocityKeys) {
      fakeUi.keyboard.press(k)
      assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo(event)
      fakeUi.keyboard.release(k)
      assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_angular_velocity_event { }")
    }

    // Two keys pressed together.
    fakeUi.keyboard.press(VK_D)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_velocity_event { x: 1.0 }")
    fakeUi.keyboard.press(VK_E)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_velocity_event { x: 1.0 y: 1.0 }")
    fakeUi.keyboard.press(VK_A)
    // D and A cancel each other out.
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_velocity_event { y: 1.0 }")
    fakeUi.keyboard.release(VK_D)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_velocity_event { x: -1.0 y: 1.0 }")
    fakeUi.keyboard.press(VK_Q)
    // E and Q cancel each other out.
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_velocity_event { x: -1.0 }")
    fakeUi.keyboard.release(VK_E)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_velocity_event { x: -1.0 y: -1.0 }")

    fakeUi.expandFloatingToolbar()
    xrInputController.inputMode = XrInputMode.MOUSE
    // Switching to Interact with Apps resets state of the navigation keys.
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_velocity_event { }")
    fakeUi.keyboard.release(VK_A)
    fakeUi.keyboard.release(VK_Q)
  }

  @Test
  fun testXrMouseViewRotation() {
    panel = createWindowPanelForXrHeadset()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_HEADSET)

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(600, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 600 height: 565")

    val xrInputController = EmulatorXrInputController.getInstance(project, emulatorView.emulator)
    xrInputController.inputMode = XrInputMode.VIEW_DIRECTION
    fakeUi.mouse.press(100, 100)
    fakeUi.mouse.dragTo(500, 100)
    val streamInputCall = getNextGrpcCallIgnoringStreamScreenshot()
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_rotation_event { y: -2.2241366 }")
    fakeUi.mouse.dragTo(500, 500)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_rotation_event { x: -2.2241366 }")
    fakeUi.mouse.dragTo(500, 10) // Exit the EmulatorView component.
    fakeUi.mouse.dragTo(300, 35) // Enter the EmulatorView component in a different location.
    fakeUi.mouse.dragTo(100, 435)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds)))
      .isEqualTo("xr_head_rotation_event { x: -2.2241366 y: 1.1120683 }")
  }

  @Test
  fun testXrMouseMovementInSpace() {
    panel = createWindowPanelForXrHeadset()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_HEADSET)

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(600, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 600 height: 565")

    val xrInputController = EmulatorXrInputController.getInstance(project, emulatorView.emulator)
    // Moving in the view plane dragging the mouse.
    xrInputController.inputMode = XrInputMode.LOCATION_IN_SPACE_XY
    fakeUi.mouse.press(100, 100)
    fakeUi.mouse.dragTo(500, 100)
    val streamInputCall = getNextGrpcCallIgnoringStreamScreenshot()
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_movement_event { delta_x: -2.8318584 }")
    fakeUi.mouse.dragTo(500, 500)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_movement_event { delta_y: 2.8318584 }")
    fakeUi.mouse.dragTo(500, 10) // Exit the EmulatorView component.
    fakeUi.mouse.dragTo(300, 35) // Enter the EmulatorView component in a different location.
    fakeUi.mouse.dragTo(100, 435)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds)))
      .isEqualTo("xr_head_movement_event { delta_x: 1.4159292 delta_y: 2.8318584 }")
    fakeUi.mouse.release()

    // Moving forward and backward by rotating the mouse wheel.
    fakeUi.mouse.wheel(10, 100, 1)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_movement_event { delta_z: 0.083333336 }")
    fakeUi.mouse.wheel(10, 100, -3)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_movement_event { delta_z: -0.25 }")

    // Moving forward by dragging the mouse.
    xrInputController.inputMode = XrInputMode.LOCATION_IN_SPACE_Z
    fakeUi.mouse.press(100, 100)
    fakeUi.mouse.dragTo(500, 500)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).isEqualTo("xr_head_movement_event { delta_z: -2.8318584 }")
    fakeUi.mouse.release()
  }

  @Test
  fun testAutomotiveToolbarActions() {
    val avdFolder = FakeEmulator.createAutomotiveAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(32, 0))
    panel = createWindowPanel(avdFolder)

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_CAR)

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(400, 300)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 400 height: 265")
    assertAppearance("AutomotiveToolbarActions1", maxPercentDifferentMac = 0.04, maxPercentDifferentWindows = 0.15)

    // Check that the buttons not applicable to Automotive devices are hidden.
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Power" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Up" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Volume Down" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Left" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Rotate Right" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Back" }).isNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Home" }).isNotNull()
    assertThat(fakeUi.findComponent<ActionButton> { it.action.templateText == "Overview" }).isNull()

    panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)
  }

  @Test
  fun testSidePanelHiddenWhenLayoutInspectorActive() {
    val avdFolder = FakeEmulator.createTvAvd(emulatorRule.avdRoot)
    panel = createWindowPanel(avdFolder)
    panel.createContent(true)
    panel.size = Dimension(400, 600)
    fakeUi.layoutAndDispatchEvents()

    val tvRemotePanel = panel.getDescendant<TvRemotePanel>()
    assertThat(panel.isLayoutInspectorActive).isFalse()
    assertThat(tvRemotePanel.isVisible).isTrue()
    assertThat(tvRemotePanel.height).isGreaterThan(0)

    // Simulate Embedded Layout Inspector wrapping the streaming content panel.
    val streamingContentPanel = DataManager.getInstance().getDataContext(panel).getData(STREAMING_CONTENT_PANEL_KEY)!!
    val originalParent = streamingContentPanel.parent
    val wrapper = JPanel(BorderLayout())
    originalParent.remove(streamingContentPanel)
    wrapper.add(streamingContentPanel, BorderLayout.CENTER)
    originalParent.add(wrapper, BorderLayout.CENTER)
    fakeUi.layoutAndDispatchEvents()

    assertThat(panel.isLayoutInspectorActive).isTrue()
    assertThat(tvRemotePanel.isVisible).isFalse()

    // Unwrap the content panel simulating disabling of Layout Inspector.
    originalParent.remove(wrapper)
    originalParent.add(streamingContentPanel, BorderLayout.CENTER)
    fakeUi.layoutAndDispatchEvents()

    assertThat(panel.isLayoutInspectorActive).isFalse()
    assertThat(tvRemotePanel.isVisible).isTrue()
    assertThat(tvRemotePanel.height).isGreaterThan(0)
  }

  @Test
  fun testDisplayModes() {
    val avdFolder = FakeEmulator.createResizableAvd(emulatorRule.avdRoot)
    panel = createWindowPanel(avdFolder)
    panel.zoomToolbarVisible = false

    val project = projectRule.project

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()

    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(500, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 500 height: 565")
    assertAppearance("DisplayModesPhone", maxPercentDifferentMac = 0.002, maxPercentDifferentWindows = 0.05)

    // Set the foldable display mode.
    executeAction("android.emulator.display.mode.foldable", emulatorView, project)
    val setDisplayModeCall = emulator.getNextGrpcCall(2.seconds)
    assertThat(setDisplayModeCall.methodName).isEqualTo("android.emulation.control.EmulatorController/setDisplayMode")
    assertThat(shortDebugString(setDisplayModeCall.request)).isEqualTo("value: FOLDABLE")

    panel.waitForFrame(++frameNumber, 2.seconds)
    assertAppearance("DisplayModesFoldable", maxPercentDifferentMac = 0.002, maxPercentDifferentWindows = 0.05)

    val foldingGroup = ActionManager.getInstance().getAction("android.device.postures") as ActionGroup
    val event = createTestEvent(emulatorView, project, ActionPlaces.TOOLBAR)
    waitForCondition(2.seconds) { updateAndGetActionPresentation(foldingGroup, event).isVisible }
    assertThat(event.presentation.isEnabled).isTrue()
    assertThat(event.presentation.text).isEqualTo("Fold/Unfold (currently Open)")
    val foldingActions = foldingGroup.getChildren(event)
    assertThat(foldingActions)
      .asList()
      .containsExactly(
        EmulatorFoldingAction(PostureDescriptor(PostureValue.POSTURE_CLOSED, PostureDescriptor.ValueType.HINGE_ANGLE, 0.0, 30.0)),
        EmulatorFoldingAction(PostureDescriptor(PostureValue.POSTURE_HALF_OPENED, PostureDescriptor.ValueType.HINGE_ANGLE, 30.0, 150.0)),
        EmulatorFoldingAction(PostureDescriptor(PostureValue.POSTURE_OPENED, PostureDescriptor.ValueType.HINGE_ANGLE, 150.0, 180.0)),
        Separator.getInstance(),
        ActionManager.getInstance().getAction("android.emulator.device.pose"),
      )
    for (action in foldingActions) {
      updateAndGetActionPresentation(action, event)
      assertThat(event.presentation.isEnabled).isTrue()
      assertThat(event.presentation.isVisible).isTrue()
    }
  }

  @Test
  fun testFolding() {
    val avdFolder = FakeEmulator.createFoldableAvd(emulatorRule.avdRoot)
    panel = createWindowPanel(avdFolder)

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(200, 400)
    fakeUi.layoutAndDispatchEvents()
    var call = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(call.request)).isEqualTo("format: RGB888 width: 186 height: 321")

    val foldingGroup = ActionManager.getInstance().getAction("android.device.postures") as ActionGroup
    val event = createTestEvent(emulatorView, project, ActionPlaces.TOOLBAR)
    waitForCondition(2.seconds) { updateAndGetActionPresentation(foldingGroup, event).isVisible }
    assertThat(event.presentation.isEnabled).isTrue()
    assertThat(event.presentation.text).isEqualTo("Fold/Unfold (currently Open)")
    val foldingActions = foldingGroup.getChildren(event)
    assertThat(foldingActions)
      .asList()
      .containsExactly(
        EmulatorFoldingAction(PostureDescriptor(PostureValue.POSTURE_CLOSED, PostureDescriptor.ValueType.HINGE_ANGLE, 0.0, 30.0)),
        EmulatorFoldingAction(PostureDescriptor(PostureValue.POSTURE_HALF_OPENED, PostureDescriptor.ValueType.HINGE_ANGLE, 30.0, 150.0)),
        EmulatorFoldingAction(PostureDescriptor(PostureValue.POSTURE_OPENED, PostureDescriptor.ValueType.HINGE_ANGLE, 150.0, 180.0)),
        Separator.getInstance(),
        ActionManager.getInstance().getAction("android.emulator.device.pose"),
      )
    for (action in foldingActions) {
      updateAndGetActionPresentation(action, event)
      assertThat(event.presentation.isEnabled).isTrue()
      assertThat(event.presentation.isVisible).isTrue()
    }
    assertThat(emulatorView.deviceDisplaySize).isEqualTo(Dimension(2208, 1840))

    executeAction(foldingActions.first(), event)
    call = emulator.getNextGrpcCall(2.seconds)
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setPhysicalModel")
    assertThat(shortDebugString(call.request)).isEqualTo("target: HINGE_ANGLE0 value { data: 0.0 }")
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 170 height: 341")
    waitForCondition(2.seconds) { updateAndGetActionPresentation(foldingGroup, event).text == "Fold/Unfold (currently Closed)" }
    panel.waitForFrame(++frameNumber, 2.seconds)
    assertThat(emulatorView.deviceDisplaySize).isEqualTo(Dimension(1080, 2092))

    // Check EmulatorShowVirtualSensorsAction when EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO is disabled.
    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(false, testRootDisposable)
    val legacyFoldingActions = foldingGroup.getChildren(event)
    assertThat(legacyFoldingActions.last()).isEqualTo(ActionManager.getInstance().getAction(EmulatorShowVirtualSensorsAction.ID))
    val mockUIThemeLookAndFeelInfo = mock<UIThemeLookAndFeelInfoImpl>()
    whenever(mockUIThemeLookAndFeelInfo.name).thenReturn("Darcula")
    val mockLafManager = mock<LafManager>()
    whenever(mockLafManager.currentUIThemeLookAndFeel).thenReturn(mockUIThemeLookAndFeelInfo)
    ApplicationManager.getApplication().replaceService(LafManager::class.java, mockLafManager, testRootDisposable)

    executeAction(legacyFoldingActions.last(), event)
    call = emulator.getNextGrpcCall(2.seconds)
    assertThat(call.methodName).isEqualTo("android.emulation.control.UiController/setUiTheme")
    assertThat(call.request).isEqualTo(ThemingStyle.newBuilder().setStyle(ThemingStyle.Style.DARK).build())
    call = emulator.getNextGrpcCall(2.seconds)
    assertThat(call.methodName).isEqualTo("android.emulation.control.UiController/showExtendedControls")
    assertThat(shortDebugString(call.request)).isEqualTo("index: VIRT_SENSORS")

    // Check EmulatorDevicePoseAction when EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO is enabled.
    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(true, testRootDisposable)
    executeAction(foldingActions.last(), event)
    val devicePoseDialog = findModelessDialog<DialogWrapper>()!!
    assertThat(devicePoseDialog.title).isEqualTo("Device Pose (${emulatorView.emulator.emulatorId.avdName})")
    devicePoseDialog.close(DialogWrapper.CLOSE_EXIT_CODE)
  }

  @Test
  fun testZoom() {
    panel = createWindowPanelForPhone()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    var emulatorView = panel.primaryDisplayView ?: fail()

    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(400, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 363 height: 515")

    // Zoom in.
    emulatorView.zoom(ZoomType.IN)
    fakeUi.layoutAndDispatchEvents()
    assertThat(emulatorView.scale).isWithin(0.0001).of(0.25)
    assertThat(emulatorView.preferredSize).isEqualTo(Dimension(396, 811))
    val viewport = emulatorView.parent as JViewport
    assertThat(viewport.viewSize).isEqualTo(Dimension(396, 811))
    // Scroll to the bottom.
    val scrollPosition = Point(viewport.viewPosition.x, viewport.viewSize.height - viewport.height)
    viewport.viewPosition = scrollPosition

    // Recreate panel content.
    val uiState = panel.destroyContent()
    panel.createContent(true, uiState)
    emulatorView = panel.primaryDisplayView ?: fail()
    fakeUi.layoutAndDispatchEvents()

    // Check that zoom level and scroll position are restored.
    assertThat(emulatorView.scale).isWithin(0.0001).of(0.25)
    assertThat(viewport.viewSize).isEqualTo(Dimension(396, 811))
    assertThat(viewport.viewPosition).isEqualTo(scrollPosition)

    panel.destroyContent()
  }

  /** Checks a large container size resulting in a scale greater than 1:1. */
  @Test
  fun testZoomLargeScale() {
    val avdFolder = FakeEmulator.createWatchAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(30, 0))
    panel = createWindowPanel(avdFolder)

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()

    // Check appearance.
    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(200, 527)
    fakeUi.layoutAndDispatchEvents()
    val call1 = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(call1.request)).isEqualTo("format: RGB888 width: 181 height: 320")
    assertThat(emulatorView.projectionRectangle?.width).isEqualTo(181)
    assertThat(emulatorView.canZoom(ZoomType.IN)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.OUT)).isFalse()
    assertThat(emulatorView.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.FIT)).isFalse()

    emulatorView.zoom(ZoomType.IN)
    fakeUi.layoutAndDispatchEvents()
    val call2 = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    assertThat(shortDebugString(call2.request)).isEqualTo("format: RGB888 width: 320 height: 320")
    assertThat(call1.completion.isCancelled).isTrue() // The previous call has been canceled.
    assertThat(call1.completion.isDone).isTrue() // The previous call is no longer active.
    assertThat(emulatorView.projectionRectangle?.width).isEqualTo(320)
    assertThat(emulatorView.canZoom(ZoomType.IN)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.OUT)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.ACTUAL)).isFalse()
    assertThat(emulatorView.canZoom(ZoomType.FIT)).isTrue()

    emulatorView.zoom(ZoomType.IN)
    fakeUi.layoutAndDispatchEvents()
    assertThat(call2.completion.isCancelled).isFalse() // The latest call has not been canceled.
    assertThat(call2.completion.isDone).isFalse() // The latest call is still ongoing.
    fakeUi.render() // Trigger displayRectangle update.
    assertThat(emulatorView.projectionRectangle?.width).isEqualTo(640)
    assertThat(emulatorView.canZoom(ZoomType.IN)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.OUT)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.FIT)).isTrue()

    panel.size = Dimension(800, 1200)
    fakeUi.layoutAndDispatchEvents()
    assertThat(call2.completion.isCancelled).isFalse() // The latest call has not been canceled.
    assertThat(call2.completion.isDone).isFalse() // The latest call is still ongoing.
    fakeUi.render() // Trigger displayRectangle update.
    assertThat(emulatorView.projectionRectangle?.width).isEqualTo(640)
    assertThat(emulatorView.canZoom(ZoomType.IN)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.OUT)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.FIT)).isTrue()

    emulatorView.zoom(ZoomType.FIT)
    fakeUi.layoutAndDispatchEvents()
    assertThat(call2.completion.isCancelled).isFalse() // The latest call has not been canceled.
    assertThat(call2.completion.isDone).isFalse() // The latest call is still ongoing.
    fakeUi.render() // Trigger displayRectangle update.
    assertThat(emulatorView.projectionRectangle?.width).isEqualTo(723)
    assertThat(emulatorView.canZoom(ZoomType.IN)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.OUT)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.FIT)).isFalse()

    panel.size = Dimension(850, 1200)
    fakeUi.layoutAndDispatchEvents()
    assertThat(call2.completion.isCancelled).isFalse() // The latest call has not been canceled.
    assertThat(call2.completion.isDone).isFalse() // The latest call is still ongoing.
    fakeUi.render() // Trigger displayRectangle update.
    assertThat(emulatorView.projectionRectangle?.width).isEqualTo(768)
    assertThat(emulatorView.canZoom(ZoomType.IN)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.OUT)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.FIT)).isFalse()

    panel.size = Dimension(1200, 1327)
    fakeUi.layoutAndDispatchEvents()
    assertThat(call2.completion.isCancelled).isFalse() // The latest call has not been canceled.
    assertThat(call2.completion.isDone).isFalse() // The latest call is still ongoing.
    fakeUi.render() // Trigger displayRectangle update.
    assertThat(emulatorView.projectionRectangle?.width).isEqualTo(960)
    assertThat(emulatorView.canZoom(ZoomType.IN)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.OUT)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.FIT)).isTrue()

    emulatorView.zoom(ZoomType.OUT)
    fakeUi.layoutAndDispatchEvents()
    assertThat(call2.completion.isCancelled).isFalse() // The latest call has not been canceled.
    assertThat(call2.completion.isDone).isFalse() // The latest call is still ongoing.
    fakeUi.render() // Trigger displayRectangle update.
    assertThat(emulatorView.projectionRectangle?.width).isEqualTo(640)
    assertThat(emulatorView.canZoom(ZoomType.IN)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.OUT)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.FIT)).isTrue()

    emulatorView.zoom(ZoomType.ACTUAL)
    fakeUi.layoutAndDispatchEvents()
    assertThat(call2.completion.isCancelled).isFalse() // The latest call has not been canceled.
    assertThat(call2.completion.isDone).isFalse() // The latest call is still ongoing.
    fakeUi.render() // Trigger displayRectangle update.
    assertThat(emulatorView.projectionRectangle?.width).isEqualTo(320)
    assertThat(emulatorView.canZoom(ZoomType.IN)).isTrue()
    assertThat(emulatorView.canZoom(ZoomType.OUT)).isFalse()
    assertThat(emulatorView.canZoom(ZoomType.ACTUAL)).isFalse()
    assertThat(emulatorView.canZoom(ZoomType.FIT)).isTrue()
  }

  @Test
  fun testMultipleDisplays() {
    panel = createWindowPanelForPhone()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()

    // Check appearance.
    val frameNumbers = uintArrayOf(emulatorView.frameNumber, 0u, 0u)
    assertThat(frameNumbers[PRIMARY_DISPLAY_ID]).isEqualTo(0u)
    panel.size = Dimension(400, 600)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall = getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumbers[PRIMARY_DISPLAY_ID])
    assertThat(shortDebugString(streamScreenshotCall.request)).isEqualTo("format: RGB888 width: 363 height: 515")

    runBlocking {
      emulator.changeSecondaryDisplays(
        listOf(
          DisplayConfiguration.newBuilder().setDisplay(1).setWidth(1080).setHeight(2340).build(),
          DisplayConfiguration.newBuilder().setDisplay(2).setWidth(3840).setHeight(2160).build(),
        )
      )
    }

    waitForCondition(2.seconds) { fakeUi.findAllComponents<EmulatorView>().size == 3 }
    fakeUi.layoutAndDispatchEvents()
    waitForNextFrameInAllDisplays(frameNumbers)
    assertAppearance("MultipleDisplays1", maxPercentDifferentMac = 0.09, maxPercentDifferentWindows = 0.25)

    // Check that the largest display view can be zoomed 1:1.
    fakeUi.expandFloatingToolbar()
    emulator.clearGrpcCallLog()
    val largestDisplayPanel = fakeUi.getComponent<EmulatorDisplayPanel> { it.displayId == 2 }
    var frameNumber = largestDisplayPanel.displayView.frameNumber
    val zoomToActualButton = largestDisplayPanel.getDescendant<ActionButton> { it.action is ZoomAction.Actual }
    fakeUi.mouseClickOn(zoomToActualButton)
    fakeUi.layoutAndDispatchEvents()
    val streamScreenshotCall4k = emulator.getNextGrpcCall(2.seconds)
    assertThat(streamScreenshotCall4k.methodName).isEqualTo("android.emulation.control.EmulatorController/streamScreenshot")
    largestDisplayPanel.waitForFrame(++frameNumber, 2.seconds)
    assertThat(shortDebugString(streamScreenshotCall4k.request)).isEqualTo("format: RGB888 width: 3840 height: 2160 display: 2")

    // Resize emulator display panels.
    fakeUi.findAllComponents<SplitPanel>().forEach { it.proportion /= 2 }
    fakeUi.layoutAndDispatchEvents()
    val displayViewSizes = fakeUi.findAllComponents<EmulatorView>().map { it.size }

    val uiState = panel.destroyContent()
    assertThat(panel.primaryDisplayView).isNull()
    streamScreenshotCall.waitForCancellation(2.seconds)

    // Check serialization and deserialization of MultiDisplayStateStorage.
    val state = MultiDisplayStateStorage.getInstance(projectRule.project)
    val deserializedState = serialize(state)?.deserialize(MultiDisplayStateStorage::class.java)
    assertThat(deserializedState?.displayStateByAvdFolder).isEqualTo(state.displayStateByAvdFolder)

    // Check that the panel layout is recreated when the panel content is created again.
    panel.createContent(true, uiState)
    fakeUi.layoutAndDispatchEvents()
    waitForCondition(2.seconds) { fakeUi.findAllComponents<EmulatorView>().size == 3 }
    assertThat(fakeUi.findAllComponents<EmulatorView>().map { it.size }).isEqualTo(displayViewSizes)
  }

  @Test
  fun testVirtualSceneCamera() {
    panel = createWindowPanelForPhone()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    panel.size = Dimension(400, 600)
    fakeUi.layoutAndDispatchEvents()

    val container = HeadlessRootPaneContainer(panel)
    fakeUi = FakeUi(container.rootPane, parentDisposable = testRootDisposable)
    val glassPane = container.glassPane

    val initialMousePosition = Point(glassPane.x + glassPane.width / 2, glassPane.y + glassPane.height / 2)
    val pointerInfo = mock<PointerInfo>()
    whenever(pointerInfo.location).thenAnswer { Point(initialMousePosition) }
    val mouseInfoMock = mockStatic<MouseInfo>(testRootDisposable)
    mouseInfoMock.whenever<Any?> { MouseInfo.getPointerInfo() }.thenReturn(pointerInfo)

    val focusManager = FakeKeyboardFocusManager(testRootDisposable)
    focusManager.focusOwner = emulatorView

    assertThat(fakeUi.findComponent<EditorNotificationPanel>()).isNull()

    // Activate the camera and check that a notification is displayed.
    emulator.virtualSceneCameraActive = true
    waitForCondition(2.seconds) { fakeUi.findComponent<EditorNotificationPanel>() != null }
    assertThat(fakeUi.findComponent<EditorNotificationPanel>()?.text).isEqualTo("Hold Shift to control camera")

    // Check that the notification is removed when the emulator view loses focus.
    focusManager.focusOwner = null
    val focusLostEvent = FocusEvent(emulatorView, FocusEvent.FOCUS_LOST, false, null)
    for (listener in emulatorView.focusListeners) {
      listener.focusLost(focusLostEvent)
    }
    assertThat(fakeUi.findComponent<EditorNotificationPanel>()).isNull()

    // Check that the notification is displayed again when the emulator view gains focus.
    focusManager.focusOwner = emulatorView
    val focusGainedEvent = FocusEvent(emulatorView, FocusEvent.FOCUS_GAINED, false, null)
    for (listener in emulatorView.focusListeners) {
      listener.focusGained(focusGainedEvent)
    }
    assertThat(fakeUi.findComponent<EditorNotificationPanel>()?.text).isEqualTo("Hold Shift to control camera")

    // Check that the notification changes when Shift is pressed.
    fakeUi.keyboard.press(VK_SHIFT)
    assertThat(fakeUi.findComponent<EditorNotificationPanel>()?.text)
      .isEqualTo("Move camera with WASDQE keys, rotate with mouse or arrow keys")

    // Check camera movement.
    val velocityExpectations =
      mapOf('W' to "z: -1.0", 'A' to "x: -1.0", 'S' to "z: 1.0", 'D' to "x: 1.0", 'Q' to "y: -1.0", 'E' to "y: 1.0")
    val callFilter =
      FakeEmulator.DEFAULT_CALL_FILTER.or(
        "android.emulation.control.EmulatorController/streamClipboard",
        "android.emulation.control.EmulatorController/streamScreenshot",
      )
    for ((key, expected) in velocityExpectations) {
      fakeUi.keyboard.press(key.code)

      var call = emulator.getNextGrpcCall(2.seconds, callFilter)
      assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setVirtualSceneCameraVelocity")
      assertThat(shortDebugString(call.request)).isEqualTo(expected)
      fakeUi.keyboard.release(key.code)
      call = emulator.getNextGrpcCall(2.seconds, callFilter)
      assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/setVirtualSceneCameraVelocity")
      assertThat(shortDebugString(call.request)).isEqualTo("")
    }

    // Check camera rotation.
    val x = initialMousePosition.x + 5
    val y = initialMousePosition.y + 10
    val event = MouseEvent(glassPane, MOUSE_MOVED, System.currentTimeMillis(), fakeUi.keyboard.toModifiersCode(), x, y, x, y, 0, false, 0)
    glassPane.dispatch(event)
    var call = emulator.getNextGrpcCall(2.seconds, callFilter)
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/rotateVirtualSceneCamera")
    assertThat(shortDebugString(call.request)).isEqualTo("x: -0.07853982 y: -0.03926991")

    val rotationExpectations =
      mapOf(
        VK_LEFT to "y: 0.08726646",
        VK_RIGHT to "y: -0.08726646",
        VK_UP to "x: 0.08726646",
        VK_DOWN to "x: -0.08726646",
        VK_HOME to "x: 0.08726646 y: 0.08726646",
        VK_END to "x: -0.08726646 y: 0.08726646",
        VK_PAGE_UP to "x: 0.08726646 y: -0.08726646",
        VK_PAGE_DOWN to "x: -0.08726646 y: -0.08726646",
      )
    for ((key, expected) in rotationExpectations) {
      fakeUi.keyboard.pressAndRelease(key)
      call = emulator.getNextGrpcCall(2.seconds, callFilter)
      assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/rotateVirtualSceneCamera")
      assertThat(shortDebugString(call.request)).isEqualTo(expected)
    }

    // Check that the notification changes when Shift is released.
    fakeUi.keyboard.release(VK_SHIFT)
    assertThat(fakeUi.findComponent<EditorNotificationPanel>()?.text).isEqualTo("Hold Shift to control camera")

    // Deactivate the camera and check that the notification is removed.
    emulator.virtualSceneCameraActive = false
    waitForCondition(2.seconds) { fakeUi.findComponent<EditorNotificationPanel>() == null }

    panel.destroyContent()
  }

  private fun FakeUi.mousePressOn(component: Component) {
    val location: Point = getPosition(component)
    mouse.press(location.x + component.width / 2, location.y + component.height / 2)
    // Allow events to propagate.
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
  }

  private fun FakeUi.mouseRelease() {
    mouse.release()
    // Allow events to propagate.
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
  }

  private fun FakeUi.mouseClickOn(component: Component) {
    val location: Point = getPosition(component)
    mouse.click(location.x + component.width / 2, location.y + component.height / 2)
    // Allow events to propagate.
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
  }

  private fun getStreamScreenshotCallAndWaitForFrame(panel: EmulatorToolWindowPanel, frameNumber: UInt): GrpcCallRecord {
    val call = emulator.getNextGrpcCall(2.seconds)
    assertThat(call.methodName).isEqualTo("android.emulation.control.EmulatorController/streamScreenshot")
    panel.waitForFrame(frameNumber, 2.seconds)
    return call
  }

  @Test
  fun testLogNotifications() {
    panel = createWindowPanelForPhone()

    assertThat(panel.primaryDisplayView).isNull()

    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()

    var frameNumber = emulatorView.frameNumber
    assertThat(frameNumber).isEqualTo(0u)
    panel.size = Dimension(400, 600)
    fakeUi.layoutAndDispatchEvents()
    getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)

    val messageBus = ApplicationManager.getApplication().messageBus
    val emulator = emulatorView.emulator
    val avdFolder = emulator.emulatorConfig.avdFolder

    val processHandle = ProcessHandleProvider.getProcessHandle(emulator.emulatorId.pid)!!
    messageBus
      .syncPublisher(EmulatorLogListener.TOPIC)
      .messageLogged(processHandle, avdFolder, EmulatorLogListener.Severity.WARNING, true, "Attention!")
    waitForCondition(2.seconds) { fakeUi.findComponent<EditorNotificationPanel>() != null }
    var notificationPanel = fakeUi.getComponent<EditorNotificationPanel>()
    assertThat(notificationPanel.text).isEqualTo("Attention!")
    assertThat(notificationPanel.background).isEqualTo(JBUI.CurrentTheme.Banner.WARNING_BACKGROUND)

    messageBus
      .syncPublisher(EmulatorLogListener.TOPIC)
      .messageLogged(processHandle, avdFolder, EmulatorLogListener.Severity.ERROR, true, "Crashed!")
    waitForCondition(2.seconds) {
      val p = fakeUi.findComponent<EditorNotificationPanel>()
      p != null && p.text == "Crashed!"
    }
    notificationPanel = fakeUi.getComponent<EditorNotificationPanel>()
    assertThat(notificationPanel.text).isEqualTo("Crashed!")
    assertThat(notificationPanel.background).isEqualTo(JBUI.CurrentTheme.Banner.ERROR_BACKGROUND)
  }

  @Test
  fun testPanMode() {
    StudioFlags.RUNNING_DEVICES_CONTEXT_MENU.overrideForTest(true, testRootDisposable)
    EmulatorSettings.getInstance()::contextMenuAdvertisementShown.override(true, testRootDisposable)
    panel = createWindowPanelForPhone()
    panel.createContent(true)
    val emulatorView = panel.primaryDisplayView ?: fail()
    // Before the first layout pass, isPannable must be false even though the emulator is already connected.
    assertThat(emulatorView.isConnected).isTrue()
    assertThat(emulatorView.isPannable).isFalse()

    ApplicationManager.getApplication().replaceService(AdtUiCursorsProvider::class.java, TestAdtUiCursorsProvider(), testRootDisposable)
    val grabCursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    val grabbingCursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
    replaceAdtUiCursorWithPredefinedCursor(AdtUiCursorType.GRAB, grabCursor)
    replaceAdtUiCursorWithPredefinedCursor(AdtUiCursorType.GRABBING, grabbingCursor)

    var frameNumber = emulatorView.frameNumber
    panel.size = Dimension(400, 600)
    fakeUi.layoutAndDispatchEvents()
    getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)

    // Initially no scrollbars are visible and Pan button is hidden.
    assertThat(emulatorView.isPannable).isFalse()
    fakeUi.expandFloatingToolbar()
    fakeUi.updateToolbarsIfNecessary()
    assertThat(fakeUi.findComponent<ActionButton> { it.action is PanAction }).isNull()

    // Zoom to actual size so scrollbars appear.
    emulatorView.zoom(ZoomType.ACTUAL)
    fakeUi.layoutAndDispatchEvents()
    getStreamScreenshotCallAndWaitForFrame(panel, ++frameNumber)
    fakeUi.updateToolbarsIfNecessary()
    fakeUi.layoutAndDispatchEvents()
    assertThat(emulatorView.isPannable).isTrue()

    val zoomToolbar = fakeUi.getComponent<FloatingToolbarContainer>()
    val panToolbarPanel = zoomToolbar.getComponent(0)
    val zoomToolbarPanel = zoomToolbar.getComponent(1)
    val panButton = fakeUi.getComponent<ActionButton> { it.action is PanAction }
    assertThat(panButton.presentation.icon).isEqualTo(PAN_TOOL)
    assertThat(zoomToolbarPanel.y - (panToolbarPanel.y + panToolbarPanel.height)).isGreaterThan(0)

    // Enable Pan mode.
    val buttonPos = fakeUi.getPosition(panButton)
    fakeUi.mouse.click(buttonPos.x + panButton.width / 2, buttonPos.y + panButton.height / 2)
    fakeUi.updateToolbarsIfNecessary()
    fakeUi.layoutAndDispatchEvents()
    assertThat(emulatorView.isPanning).isTrue()
    assertThat(panButton.presentation.icon).isEqualTo(PAN_TOOL_SELECTED)
    assertThat(panel.findComponentAt(200, 300)?.cursor).isEqualTo(grabCursor)

    // Clear any prior non-screenshot gRPC calls before testing pan interactions.
    emulator.clearGrpcCallLog()

    // Drag to pan the viewport and use mouse wheel; verify no input events are sent to the emulator.
    val viewport = emulatorView.parent as JViewport
    val initialPosition = viewport.viewPosition
    fakeUi.mouse.press(200, 300)
    assertThat(panel.findComponentAt(200, 300)?.cursor).isEqualTo(grabbingCursor)
    fakeUi.mouse.dragTo(150, 220)
    assertThat(viewport.viewPosition).isEqualTo(Point(initialPosition.x + 50, initialPosition.y + 80))
    fakeUi.mouse.release()
    assertThat(panel.findComponentAt(150, 220)?.cursor).isEqualTo(grabCursor)

    val posAfterDrag = viewport.viewPosition
    fakeUi.mouse.wheel(150, 220, 3)
    waitForCondition(1.seconds) { viewport.viewPosition.y > posAfterDrag.y }

    // Right-clicking in Pan mode invokes the IDE context menu even when rightClicksAreSentToDevice is true.
    emulatorView.rightClicksAreSentToDevice = true
    fakeUi.mouse.rightClick(150, 220)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertThat(actionPopupRule.lastPopupActions).isNotEmpty()
    emulatorView.rightClicksAreSentToDevice = false

    // Disable Pan mode and click inside display: the click should be the very first input event sent since clearGrpcCallLog().
    val updatedButtonPos = fakeUi.getPosition(panButton)
    fakeUi.mouse.click(updatedButtonPos.x + panButton.width / 2, updatedButtonPos.y + panButton.height / 2)
    fakeUi.updateToolbarsIfNecessary()
    fakeUi.layoutAndDispatchEvents()
    assertThat(emulatorView.isPanning).isFalse()
    assertThat(panel.findComponentAt(200, 300)?.cursor).isEqualTo(Cursor.getDefaultCursor())

    fakeUi.mouse.press(200, 300)
    val streamInputCall = getNextGrpcCallIgnoringStreamScreenshot()
    assertThat(streamInputCall.methodName).isEqualTo("android.emulation.control.EmulatorController/streamInputEvent")
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).contains("buttons: 1")
    fakeUi.mouse.release()
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).doesNotContain("buttons: 1")

    // Windows-style right-click (popup trigger on release) clears BUTTON3 state so Ctrl multi-touch is not blocked afterward.
    val rightClickViewPt = SwingUtilities.convertPoint(panel, Point(200, 300), emulatorView)
    val rightClickTime = System.currentTimeMillis()
    emulatorView.dispatchEvent(
      MouseEvent(
        emulatorView,
        MouseEvent.MOUSE_PRESSED,
        rightClickTime,
        BUTTON3_DOWN_MASK,
        rightClickViewPt.x,
        rightClickViewPt.y,
        1,
        false,
        MouseEvent.BUTTON3,
      )
    )
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).contains("buttons: 2")
    emulatorView.dispatchEvent(
      MouseEvent(
        emulatorView,
        MouseEvent.MOUSE_RELEASED,
        rightClickTime,
        0,
        rightClickViewPt.x,
        rightClickViewPt.y,
        1,
        true,
        MouseEvent.BUTTON3,
      )
    )
    val rightClickRelease = shortDebugString(streamInputCall.getNextRequest(1.seconds))
    assertThat(rightClickRelease).startsWith("mouse_event {")
    assertThat(rightClickRelease).doesNotContain("buttons:")
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertThat(actionPopupRule.lastPopupActions).isNotEmpty()
    fakeUi.keyboard.setFocus(emulatorView)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.mouse.press(200, 300)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).contains("touch_event")
    fakeUi.mouse.release()
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).doesNotContain("pressure:")
    fakeUi.keyboard.release(VK_CONTROL)

    // Entering Pan mode while holding middle mouse button releases the held button on the emulator.
    fakeUi.mouse.press(200, 300, FakeMouse.Button.MIDDLE)
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).contains("buttons: 4")
    emulatorView.isPanning = true
    assertThat(shortDebugString(streamInputCall.getNextRequest(1.seconds))).doesNotContain("buttons:")
    fakeUi.mouse.release()
    emulatorView.isPanning = false

    // Re-enable Pan mode and zoom to fit: Pan mode resets automatically.
    emulatorView.isPanning = true
    assertThat(emulatorView.isPanning).isTrue()
    emulatorView.zoom(ZoomType.FIT)
    fakeUi.layoutAndDispatchEvents()
    fakeUi.updateToolbarsIfNecessary()
    assertThat(emulatorView.isPannable).isFalse()
    assertThat(emulatorView.isPanning).isFalse()

    // Disconnecting from the emulator clears Pan mode.
    emulatorView.zoom(ZoomType.ACTUAL)
    fakeUi.layoutAndDispatchEvents()
    emulatorView.isPanning = true
    assertThat(emulatorView.isPanning).isTrue()
    emulator.stop()
    waitForCondition(5.seconds) { !emulatorView.isConnected && emulatorView.displayRectangle == null }
    assertThat(emulatorView.isPanning).isFalse()

    panel.destroyContent()
  }

  @Test
  fun testContextMenuAdvertisementWithOverflowedToolbar() {
    StudioFlags.RUNNING_DEVICES_CONTEXT_MENU.overrideForTest(true, testRootDisposable)
    EmulatorSettings.getInstance()::contextMenuAdvertisementShown.override(false, testRootDisposable)
    ApplicationManager.getApplication().replaceService(JBPopupFactory::class.java, PopupFactoryImpl(), testRootDisposable)

    panel = createWindowPanelForPhone()
    panel.preferredSize = Dimension(150, 600)
    val ideRoot =
      BorderLayoutPanel().apply {
        size = Dimension(800, 600)
        addToRight(panel)
      }
    fakeUi = FakeUi(ideRoot, parentDisposable = testRootDisposable)
    fakeUi.layoutAndDispatchEvents()

    panel.createContent(true)
    fakeUi.updateToolbarsIfNecessary()
    fakeUi.layoutAndDispatchEvents()
    getStreamScreenshotCallAndWaitForFrame(panel, 1u)

    val toolbarComponent = panel.mainToolbar.component
    assertThat(toolbarComponent.components.any { it.isVisible && it.x == Int.MAX_VALUE }).isTrue()

    val layeredPane = UIUtil.getRootPane(ideRoot)!!.layeredPane
    val label =
      UIUtil.findComponentsOfType(layeredPane, JLabel::class.java).single {
        it.text.startsWith("Some toolbar buttons have been moved")
      }
    val labelBoundsInRoot = SwingUtilities.convertRectangle(label.parent, label.bounds, ideRoot)
    // Balloon must be anchored below the right-docked toolbar, not clamped to the top-left of ideRoot due to Int overflow.
    val buttonBottom = toolbarComponent.components.first { it.isVisible && it.height > 0 }.let { it.y + it.height }
    assertThat(labelBoundsInRoot.maxX.toInt()).isGreaterThan(panel.x)
    assertThat(labelBoundsInRoot.y).isGreaterThan(buttonBottom)
    assertThat(labelBoundsInRoot.y).isLessThan(toolbarComponent.height + 50)

    // Widen so no buttons overflow, then narrow so all buttons overflow, then restore partial overflow.
    for (width in listOf(500, 30, 150)) {
      panel.preferredSize = Dimension(width, 600)
      ideRoot.revalidate()
      fakeUi.layoutAndDispatchEvents()
      val bounds = SwingUtilities.convertRectangle(label.parent, label.bounds, ideRoot)
      assertThat(bounds.maxX.toInt()).isGreaterThan(ideRoot.width / 2)
      assertThat(bounds.y).isGreaterThan(buttonBottom)
      assertThat(bounds.y).isLessThan(toolbarComponent.height + 50)
    }

    // Clicking the advertisement closes it and records that it was shown.
    val balloonUi = FakeUi(layeredPane)
    val clickPoint = SwingUtilities.convertPoint(label, Point(label.width / 2, label.height / 2), layeredPane)
    balloonUi.mouse.click(clickPoint.x, clickPoint.y)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertThat(EmulatorSettings.getInstance().contextMenuAdvertisementShown).isTrue()
    assertThat(UIUtil.findComponentsOfType(layeredPane, JLabel::class.java).filter { it === label }).isEmpty()

    panel.destroyContent()
  }

  @Test
  fun testIconDoesNotUseAvdManagerConnection() {
    val avdFolder = FakeEmulator.createWatchAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(30, 0))
    panel = createWindowPanel(avdFolder)
    val existingConnection = AvdManagerConnection.getDefaultAvdManagerConnection()
    AvdManagerConnection.setConnectionFactory { _, _ ->
      if (EventQueue.isDispatchThread()) {
        throw AssertionError("AvdManagerConnection must not be accessed when resolving panel icon")
      }
      existingConnection
    }
    try {
      assertThat((panel.icon as LayeredIcon).getIcon(0)).isEqualTo(StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_WEAR)
    } finally {
      AvdManagerConnection.setConnectionFactory { _, _ -> existingConnection }
    }
  }

  private fun createWindowPanelForPhone(): EmulatorToolWindowPanel {
    val avdFolder = FakeEmulator.createPhoneAvd(emulatorRule.avdRoot, androidVersion = AndroidVersion(32, 0))
    return createWindowPanel(avdFolder)
  }

  private fun createWindowPanelForXrHeadset(): EmulatorToolWindowPanel {
    val avdFolder = FakeEmulator.createXrHeadsetAvd(emulatorRule.avdRoot)
    return createWindowPanel(avdFolder)
  }

  private fun createWindowPanelForXrGlasses(): EmulatorToolWindowPanel {
    val avdFolder = FakeEmulator.createXrGlassesAvd(emulatorRule.avdRoot)
    return createWindowPanel(avdFolder)
  }

  private fun createWindowPanel(avdFolder: Path): EmulatorToolWindowPanel {
    emulator = emulatorRule.newEmulator(avdFolder)
    emulator.start()
    val catalog = RunningEmulatorCatalog.getInstance()
    val emulators = runBlocking { catalog.updateNow().await() }
    assertThat(emulators).hasSize(1)
    val emulatorController = emulators.first()
    panel = EmulatorToolWindowPanel(testRootDisposable, projectRule.project, emulatorController)
    panel.zoomToolbarVisible = true
    waitForCondition(5.seconds) { emulatorController.connectionState == EmulatorController.ConnectionState.CONNECTED }
    // Fake window is necessary for the toolbars to be rendered.
    fakeUi = FakeUi(panel, parentDisposable = testRootDisposable)
    return panel
  }

  @Throws(TimeoutException::class)
  private fun EmulatorToolWindowPanel.waitForFrame(frame: UInt, timeout: Duration) {
    waitForCondition(timeout) { renderAndGetFrameNumber(primaryDisplayView!!) >= frame }
  }

  @Throws(TimeoutException::class)
  private fun EmulatorDisplayPanel.waitForFrame(frame: UInt, timeout: Duration) {
    waitForCondition(timeout) { renderAndGetFrameNumber(displayView) >= frame }
  }

  @Throws(TimeoutException::class)
  private fun waitForNextFrameInAllDisplays(frameNumbers: UIntArray) {
    val displayViews = fakeUi.findAllComponents<EmulatorView>()
    assertThat(displayViews.size).isEqualTo(frameNumbers.size)
    waitForCondition(2.seconds) {
      fakeUi.render()
      for (view in displayViews) {
        if (view.frameNumber <= frameNumbers[view.displayId]) {
          return@waitForCondition false
        }
      }
      for (view in displayViews) {
        frameNumbers[view.displayId] = view.frameNumber
      }
      return@waitForCondition true
    }
  }

  private fun renderAndGetFrameNumber(emulatorView: EmulatorView): UInt {
    fakeUi.render() // The frame number may get updated as a result of rendering.
    return emulatorView.frameNumber
  }

  private fun getNextGrpcCallIgnoringStreamScreenshot(): GrpcCallRecord = emulator.getNextGrpcCall(2.seconds, IGNORE_SCREENSHOT_CALL_FILTER)

  private fun assertAppearance(
    goldenImageName: String,
    maxPercentDifferentLinux: Double = 0.0005,
    maxPercentDifferentMac: Double = 0.0005,
    maxPercentDifferentWindows: Double = 0.0005,
  ) {
    fakeUi.updateToolbarsIfNecessary()
    fakeUi.layoutAndDispatchEvents()
    val image = fakeUi.render()
    val scaledImage = ImageUtils.scale(image, 0.5)
    val maxPercentDifferent =
      when {
        SystemInfo.isMac -> maxPercentDifferentMac
        SystemInfo.isWindows -> maxPercentDifferentWindows
        else -> maxPercentDifferentLinux
      }
    goldenImageRule.assertImageSimilar(goldenImageName, scaledImage, maxPercentDifferent)
  }
}
