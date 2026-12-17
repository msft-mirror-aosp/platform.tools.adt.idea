/*
 * Copyright (C) 2022 The Android Open Source Project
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
import com.android.mockito.kotlin.whenever
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.testutils.GoldenImageRule
import com.android.testutils.ImageDiffUtil
import com.android.testutils.truth.PathSubject.assertThat
import com.android.testutils.waitForCondition
import com.android.tools.adtui.ImageUtils
import com.android.tools.adtui.actions.executeAction
import com.android.tools.adtui.common.AdtUiCursorType
import com.android.tools.adtui.common.AdtUiCursorsProvider
import com.android.tools.adtui.common.TestAdtUiCursorsProvider
import com.android.tools.adtui.common.replaceAdtUiCursorWithPredefinedCursor
import com.android.tools.adtui.swing.DataManagerRule
import com.android.tools.adtui.swing.FakeKeyboardFocusManager
import com.android.tools.adtui.swing.FakeMouse
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.HiDpiRule
import com.android.tools.adtui.swing.IconLoaderRule
import com.android.tools.adtui.swing.PortableUiFontRule
import com.android.tools.adtui.swing.popup.ActionPopupMenuRule
import com.android.tools.adtui.swing.replaceKeyboardFocusManager
import com.android.tools.adtui.util.scaled
import com.android.tools.analytics.UsageTrackerRule
import com.android.tools.analytics.crash.CrashReport
import com.android.tools.idea.concurrency.AndroidExecutors
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.DeviceMirroringSettings
import com.android.tools.idea.streaming.core.ANDROID_SCROLL_ADJUSTMENT_FACTOR
import com.android.tools.idea.streaming.core.AbstractDisplayView
import com.android.tools.idea.streaming.core.ClipboardSynchronizationDisablementRule
import com.android.tools.idea.streaming.core.DisplayType
import com.android.tools.idea.streaming.core.StreamingLoadingPanel
import com.android.tools.idea.streaming.core.ZoomType
import com.android.tools.idea.streaming.core.extractText
import com.android.tools.idea.streaming.core.mouseLocation
import com.android.tools.idea.streaming.device.AndroidKeyEventActionType.ACTION_DOWN
import com.android.tools.idea.streaming.device.AndroidKeyEventActionType.ACTION_DOWN_AND_UP
import com.android.tools.idea.streaming.device.AndroidKeyEventActionType.ACTION_UP
import com.android.tools.idea.streaming.xr.TRANSLATION_STEP_SIZE
import com.android.tools.idea.testing.AndroidExecutorsRule
import com.android.tools.idea.testing.CrashReporterRule
import com.android.tools.idea.testing.NotificationRule
import com.android.tools.idea.testing.executeCapturingLoggedWarnings
import com.android.tools.idea.testing.flags.overrideForTest
import com.android.tools.idea.testing.mockStatic
import com.android.tools.idea.testing.override
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.EventKind.DEVICE_MIRRORING_ABNORMAL_AGENT_TERMINATION
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.EventKind.DEVICE_MIRRORING_SESSION
import com.intellij.ide.ClipboardSynchronizer
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext.EMPTY_CONTEXT
import com.intellij.openapi.actionSystem.IdeActions.ACTION_COPY
import com.intellij.openapi.actionSystem.IdeActions.ACTION_CUT
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_LEFT_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_PAGE_DOWN_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_PAGE_UP_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_RIGHT_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_UP_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_LINE_END_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_LINE_START_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_NEXT_WORD
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_NEXT_WORD_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_PREVIOUS_WORD
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_PREVIOUS_WORD_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_TEXT_END
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_TEXT_END_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_TEXT_START
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_TEXT_START_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_PASTE
import com.intellij.openapi.actionSystem.IdeActions.ACTION_REDO
import com.intellij.openapi.actionSystem.IdeActions.ACTION_SELECT_ALL
import com.intellij.openapi.actionSystem.IdeActions.ACTION_UNDO
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.assertInstanceOf
import com.intellij.testFramework.replaceService
import com.intellij.util.ConcurrencyUtil
import com.intellij.util.ui.UIUtil
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap
import java.awt.AWTEvent
import java.awt.Cursor
import java.awt.Dimension
import java.awt.MouseInfo
import java.awt.Point
import java.awt.PointerInfo
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.FocusEvent
import java.awt.event.InputEvent.BUTTON1_DOWN_MASK
import java.awt.event.InputEvent.BUTTON2_DOWN_MASK
import java.awt.event.InputEvent.BUTTON3_DOWN_MASK
import java.awt.event.InputMethodEvent
import java.awt.event.KeyEvent
import java.awt.event.KeyEvent.ALT_DOWN_MASK
import java.awt.event.KeyEvent.CHAR_UNDEFINED
import java.awt.event.KeyEvent.CTRL_DOWN_MASK
import java.awt.event.KeyEvent.KEY_PRESSED
import java.awt.event.KeyEvent.SHIFT_DOWN_MASK
import java.awt.event.KeyEvent.VK_BACK_SPACE
import java.awt.event.KeyEvent.VK_CONTROL
import java.awt.event.KeyEvent.VK_DELETE
import java.awt.event.KeyEvent.VK_DOWN
import java.awt.event.KeyEvent.VK_END
import java.awt.event.KeyEvent.VK_ENTER
import java.awt.event.KeyEvent.VK_ESCAPE
import java.awt.event.KeyEvent.VK_HOME
import java.awt.event.KeyEvent.VK_J
import java.awt.event.KeyEvent.VK_KP_DOWN
import java.awt.event.KeyEvent.VK_KP_LEFT
import java.awt.event.KeyEvent.VK_KP_RIGHT
import java.awt.event.KeyEvent.VK_KP_UP
import java.awt.event.KeyEvent.VK_LEFT
import java.awt.event.KeyEvent.VK_M
import java.awt.event.KeyEvent.VK_PAGE_DOWN
import java.awt.event.KeyEvent.VK_PAGE_UP
import java.awt.event.KeyEvent.VK_RIGHT
import java.awt.event.KeyEvent.VK_SHIFT
import java.awt.event.KeyEvent.VK_TAB
import java.awt.event.KeyEvent.VK_UP
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.text.AttributedString
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit.SECONDS
import javax.swing.JButton
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JViewport
import javax.swing.SwingUtilities
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.apache.http.entity.mime.MultipartEntityBuilder
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.atLeast
import org.mockito.Mockito.spy
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Tests for [DeviceView], [DeviceDisplayPanel] and [DeviceClient]. */
@RunsInEdt
internal class DeviceViewTest {

  companion object {
    @JvmField @ClassRule val iconRule = IconLoaderRule() // Enable icon loading in a headless test environment.
  }

  private val agentRule = FakeScreenSharingAgentRule()
  private val androidExecutorsRule = AndroidExecutorsRule(workerThreadExecutor = Executors.newCachedThreadPool())
  private val crashReporterRule = CrashReporterRule()
  private val notificationRule = NotificationRule()
  private val goldenImageRule = GoldenImageRule("tools/adt/idea/streaming/testData/DeviceViewTest/golden")
  private val hiDpiRule = HiDpiRule()
  private val actionPopupMenuRule = ActionPopupMenuRule()
  @get:Rule
  val ruleChain =
    RuleChain(
      ApplicationRule(),
      ClipboardSynchronizationDisablementRule(),
      agentRule,
      DataManagerRule(agentRule::project),
      actionPopupMenuRule,
      crashReporterRule,
      androidExecutorsRule,
      notificationRule,
      goldenImageRule,
      PortableUiFontRule(),
      EdtRule(),
      hiDpiRule,
    )
  @get:Rule val usageTrackerRule = UsageTrackerRule()
  private lateinit var device: FakeScreenSharingAgentRule.FakeDevice
  private lateinit var view: DeviceView
  private lateinit var fakeUi: FakeUi
  private lateinit var focusManager: FakeKeyboardFocusManager

  private val testRootDisposable
    get() = agentRule.disposable

  private val project
    get() = agentRule.project

  private val agent
    get() = device.agent

  @Before
  fun setUp() {
    ApplicationManager.getApplication().replaceService(AdtUiCursorsProvider::class.java, TestAdtUiCursorsProvider(), testRootDisposable)
    replaceAdtUiCursorWithPredefinedCursor(AdtUiCursorType.GRAB, Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
    replaceAdtUiCursorWithPredefinedCursor(AdtUiCursorType.GRABBING, Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR))
    StudioFlags.DEVICE_MIRRORING_GLASSES_DISPLAY.overrideForTest(true, testRootDisposable)
    BitRateManager.getInstance().clear()
    device = agentRule.connectDevice("Pixel 5", 32, Dimension(1080, 2340))
    focusManager = FakeKeyboardFocusManager(testRootDisposable)
    ActionManager.getInstance() // Instantiate ActionManager to trigger loading of keyboard shortcuts.
  }

  @After
  fun tearDown() {
    BitRateManager.getInstance().clear()
  }

  @Test
  fun testFrameListener() {
    createDeviceView(200, 300, retinaMode = true)
    var frameListenerCalls = 0u

    val frameListener = AbstractDisplayView.FrameListener { _, _, _, _ -> ++frameListenerCalls }

    view.addFrameListener(frameListener)
    waitForCondition(2.seconds) {
      fakeUi.render()
      view.frameNumber > 0u && view.frameNumber == agent.getFrameNumber(PRIMARY_DISPLAY_ID)
    }

    assertThat(frameListenerCalls).isGreaterThan(0u)
    assertThat(frameListenerCalls).isEqualTo(view.frameNumber)
    val framesBeforeRemoving = view.frameNumber
    view.removeFrameListener(frameListener)

    runBlocking { agent.renderDisplay(PRIMARY_DISPLAY_ID, 1) }
    waitForCondition(2.seconds) {
      fakeUi.render()
      view.frameNumber == agent.getFrameNumber(PRIMARY_DISPLAY_ID)
    }

    // If removal didn't work, the frame number part would fail here.
    assertThat(view.frameNumber).isGreaterThan(framesBeforeRemoving)
    assertThat(frameListenerCalls).isEqualTo(framesBeforeRemoving)
  }

  @Test
  fun testResizingRotationAndMouseInput() {
    createDeviceView(200, 300, retinaMode = true)
    assertThat(agent.commandLine)
      .matches(
        "CLASSPATH=$DEVICE_PATH_BASE/$SCREEN_SHARING_AGENT_JAR_NAME app_process" +
          " $DEVICE_PATH_BASE com.android.tools.screensharing.Main" +
          " --socket=screen-sharing-agent-\\d+ --max_size=400,600 --flags=\\d+"
      )
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(62, 0, 276, 599))
    assertThat(view.displayOrientationQuadrants).isEqualTo(0)

    // Check resizing.
    fakeUi.resizeRoot(100, 90)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(view.displayId, Dimension(200, 180)))
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(58, 0, 83, 181))

    // Check mouse input in various orientations.
    val expectedCoordinates =
      listOf(
        MotionEventMessage.Pointer(292, 782, 0),
        MotionEventMessage.Pointer(813, 1428, 0),
        MotionEventMessage.Pointer(898, 941, 0),
        MotionEventMessage.Pointer(311, 1409, 0),
        MotionEventMessage.Pointer(800, 1570, 0),
        MotionEventMessage.Pointer(279, 924, 0),
        MotionEventMessage.Pointer(193, 1409, 0),
        MotionEventMessage.Pointer(780, 941, 0),
      )
    for (i in 0 until 4) {
      assertAppearance("Rotation${i * 90}")
      // Check mouse input.
      fakeUi.mouse.moveTo(40, 30)
      assertThat(getNextControlMessageAndWaitForFrame())
        .isEqualTo(MotionEventMessage(listOf(expectedCoordinates[i * 2]), MotionEventMessage.ACTION_HOVER_ENTER, 0, 0, 0, true))
      assertThat(getNextControlMessageAndWaitForFrame())
        .isEqualTo(MotionEventMessage(listOf(expectedCoordinates[i * 2]), MotionEventMessage.ACTION_HOVER_MOVE, 0, 0, 0, true))

      fakeUi.mouse.press(40, 30)
      assertThat(getNextControlMessageAndWaitForFrame())
        .isEqualTo(MotionEventMessage(listOf(expectedCoordinates[i * 2]), MotionEventMessage.ACTION_HOVER_EXIT, 0, 0, 0, true))
      assertThat(getNextControlMessageAndWaitForFrame())
        .isEqualTo(MotionEventMessage(listOf(expectedCoordinates[i * 2]), MotionEventMessage.ACTION_DOWN, 0, 0, 0, false))

      fakeUi.mouse.dragTo(60, 55)
      assertThat(getNextControlMessageAndWaitForFrame())
        .isEqualTo(MotionEventMessage(listOf(expectedCoordinates[i * 2 + 1]), MotionEventMessage.ACTION_MOVE, 0, 0, 0, false))

      fakeUi.mouse.release()
      assertThat(getNextControlMessageAndWaitForFrame())
        .isEqualTo(MotionEventMessage(listOf(expectedCoordinates[i * 2 + 1]), MotionEventMessage.ACTION_UP, 0, 0, 0, false))

      fakeUi.mouse.wheel(60, 55, -1) // Vertical scrolling is backward on Android
      val verticalAxisValues =
        Int2FloatOpenHashMap(1).apply { put(MotionEventMessage.AXIS_VSCROLL, ANDROID_SCROLL_ADJUSTMENT_FACTOR.toFloat()) }
      val verticalScrollPointer = expectedCoordinates[i * 2 + 1].copy(axisValues = verticalAxisValues)
      assertThat(getNextControlMessageAndWaitForFrame())
        .isEqualTo(MotionEventMessage(listOf(verticalScrollPointer), MotionEventMessage.ACTION_SCROLL, 0, 0, 0, false))

      // Java fakes horizontal scrolling by pretending shift was held down during the scroll.
      fakeUi.keyboard.press(VK_SHIFT)
      fakeUi.mouse.wheel(60, 55, 1)
      fakeUi.keyboard.release(VK_SHIFT)
      val horizontalAxisValues =
        Int2FloatOpenHashMap(1).apply { put(MotionEventMessage.AXIS_HSCROLL, ANDROID_SCROLL_ADJUSTMENT_FACTOR.toFloat()) }
      val horizontalScrollPointer = expectedCoordinates[i * 2 + 1].copy(axisValues = horizontalAxisValues)
      assertThat(getNextControlMessageAndWaitForFrame())
        .isEqualTo(MotionEventMessage(listOf(horizontalScrollPointer), MotionEventMessage.ACTION_SCROLL, 0, 0, 0, false))

      executeAction("android.device.rotate.left", view, project)
      assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage((i + 1) % 4))
    }

    // Check dragging over the edge of the device screen.
    fakeUi.mouse.press(40, 50)
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(292, 1299, 0)), MotionEventMessage.ACTION_DOWN, 0, 0, 0, false))
    fakeUi.mouse.dragTo(90, 60)
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(1079, 1557, 0)), MotionEventMessage.ACTION_MOVE, 0, 0, 0, false))
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(1079, 1557, 0)), MotionEventMessage.ACTION_UP, 0, 0, 0, false))
    fakeUi.mouse.release()

    // Check mouse leaving the device view while dragging.
    fakeUi.mouse.press(50, 40)
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(553, 1040, 0)), MotionEventMessage.ACTION_DOWN, 0, 0, 0, false))
    fakeUi.mouse.dragTo(55, 10)
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(683, 265, 0)), MotionEventMessage.ACTION_MOVE, 0, 0, 0, false))
    fakeUi.mouse.dragTo(60, -10)
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(813, 0, 0)), MotionEventMessage.ACTION_MOVE, 0, 0, 0, false))
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(813, 0, 0)), MotionEventMessage.ACTION_UP, 0, 0, 0, false))
    fakeUi.mouse.release()

    // Check mouse leaving the device view while hovering.
    fakeUi.mouse.moveTo(55, 10)
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(683, 265, 0)), MotionEventMessage.ACTION_HOVER_ENTER, 0, 0, 0, true))
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(683, 265, 0)), MotionEventMessage.ACTION_HOVER_MOVE, 0, 0, 0, true))
    fakeUi.mouse.moveTo(60, -10)
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(813, 0, 0)), MotionEventMessage.ACTION_HOVER_EXIT, 0, 0, 0, true))
  }

  @Test
  fun testUpsideDownMouseInput() {
    createDeviceView(200, 300, retinaMode = true)
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(62, 0, 276, 599))
    assertThat(view.displayOrientationQuadrants).isEqualTo(0)

    executeAction("android.device.rotate.right", view, project)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage(3))
    executeAction("android.device.rotate.right", view, project)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage(2))
    assertThat(view.displayOrientationQuadrants).isEqualTo(2)
    assertThat(view.displayOrientationCorrectionQuadrants).isEqualTo(0)

    fakeUi.mouse.press(40, 30)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(1011, 2107, 0)), MotionEventMessage.ACTION_DOWN, 0, 0, 0, false))
    fakeUi.mouse.release()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(1011, 2107, 0)), MotionEventMessage.ACTION_UP, 0, 0, 0, false))

    runBlocking { agent.setDisplayOrientationCorrection(PRIMARY_DISPLAY_ID, 2) }
    waitForFrame()
    assertThat(view.displayOrientationQuadrants).isEqualTo(2)
    assertThat(view.displayOrientationCorrectionQuadrants).isEqualTo(2)
    fakeUi.mouse.press(40, 30)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(1011, 2107, 0)), MotionEventMessage.ACTION_DOWN, 0, 0, 0, false))
    fakeUi.mouse.release()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(1011, 2107, 0)), MotionEventMessage.ACTION_UP, 0, 0, 0, false))
  }

  @Test
  fun testRightClick() {
    StudioFlags.RUNNING_DEVICES_CONTEXT_MENU.overrideForTest(true, testRootDisposable)
    createDeviceView(200, 300, retinaMode = true)
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(62, 0, 276, 599))
    assertThat(view.displayOrientationQuadrants).isEqualTo(0)

    view.rightClicksAreSentToDevice = true
    fakeUi.mouse.press(40, 30, button = FakeMouse.Button.RIGHT)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(72, 236, 0)), MotionEventMessage.ACTION_DOWN, 2, 2, 0, false))
    fakeUi.mouse.release()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(72, 236, 0)), MotionEventMessage.ACTION_UP, 0, 2, 0, false))

    // On Windows (isPopupTrigger == false on MOUSE_PRESSED and true on MOUSE_RELEASED), releasing BUTTON3 sends ACTION_UP
    // in addition to opening the context menu when rightClicksAreSentToDevice is false.
    val now = System.currentTimeMillis()
    view.rightClicksAreSentToDevice = false
    val viewPoint = SwingUtilities.convertPoint(fakeUi.root, Point(40, 30), view)
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON3_DOWN_MASK, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON3)
    )
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(72, 236, 0)), MotionEventMessage.ACTION_DOWN, 2, 2, 0, false))
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, 0, viewPoint.x, viewPoint.y, 1, true, MouseEvent.BUTTON3))
    assertThat(actionPopupMenuRule.popup?.isVisible).isTrue()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(72, 236, 0)), MotionEventMessage.ACTION_UP, 0, 2, 0, false))
    actionPopupMenuRule.popup?.isVisible = false

    // In Pan mode, a macOS-style Ctrl+Button1 popup-trigger press opens the context menu and does not pan on subsequent drag events.
    view.zoom(ZoomType.ACTUAL)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(0, Dimension(1080, 2340)))
    val viewport = view.parent as JViewport
    viewport.viewPosition = Point(50, 50)
    view.isPanning = true
    val grabCursor = AdtUiCursorsProvider.getInstance().getCursor(AdtUiCursorType.GRAB)
    val grabbingCursor = AdtUiCursorsProvider.getInstance().getCursor(AdtUiCursorType.GRABBING)
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, CTRL_DOWN_MASK or BUTTON1_DOWN_MASK, 100, 100, 1, true, MouseEvent.BUTTON1)
    )
    assertThat(actionPopupMenuRule.popup?.isVisible).isTrue()
    assertThat(view.cursor).isEqualTo(grabCursor)
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_DRAGGED, now, CTRL_DOWN_MASK or BUTTON1_DOWN_MASK, 60, 40, 1, false, MouseEvent.NOBUTTON)
    )
    assertThat(view.cursor).isEqualTo(grabCursor)
    assertThat(viewport.viewPosition).isEqualTo(Point(50, 50))
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, CTRL_DOWN_MASK, 60, 40, 1, false, MouseEvent.BUTTON1))

    // Triggering a popup mid-drag ends the active pan gesture so subsequent drag events do not continue panning.
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, 100, 100, 1, false, MouseEvent.BUTTON1))
    assertThat(view.cursor).isEqualTo(grabbingCursor)
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK or BUTTON3_DOWN_MASK, 100, 100, 1, true, MouseEvent.BUTTON3)
    )
    assertThat(view.cursor).isEqualTo(grabCursor)
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_DRAGGED, now, BUTTON1_DOWN_MASK, 60, 40, 1, false, MouseEvent.NOBUTTON))
    assertThat(viewport.viewPosition).isEqualTo(Point(50, 50))
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, 0, 60, 40, 1, false, MouseEvent.BUTTON1))
  }

  @Test
  fun testRoundWatch() {
    device =
      agentRule.connectDevice(
        "Pixel Watch",
        30,
        Dimension(384, 384),
        roundDisplay = true,
        abi = "armeabi-v7a",
        deviceType = DeviceType.WEAR,
      )

    createDeviceView(100, 150, retinaMode = true)
    assertThat(agent.commandLine)
      .matches(
        "CLASSPATH=$DEVICE_PATH_BASE/$SCREEN_SHARING_AGENT_JAR_NAME app_process" +
          " $DEVICE_PATH_BASE com.android.tools.screensharing.Main" +
          " --socket=screen-sharing-agent-\\d+ --max_size=200,300 --flags=\\d+"
      )
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(0, 50, 200, 200))
    assertThat(view.displayOrientationQuadrants).isEqualTo(0)
    assertAppearance("RoundWatch1")
  }

  @Test
  fun testMultiTouch() {
    createDeviceView(50, 100, retinaMode = true)
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(4, 0, 92, 200))

    val mousePosition = Point(30, 30)
    val pointerInfo = mock<PointerInfo>()
    whenever(pointerInfo.location).thenAnswer { Point(mousePosition) }
    val mouseInfoMock = mockStatic<MouseInfo>(testRootDisposable)
    mouseInfoMock.whenever<Any?> { MouseInfo.getPointerInfo() }.thenReturn(pointerInfo)

    fakeUi.keyboard.setFocus(view)
    fakeUi.mouse.moveTo(mousePosition)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(663, 707, 0)), MotionEventMessage.ACTION_HOVER_ENTER, 0, 0, 0, true))
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(663, 707, 0)), MotionEventMessage.ACTION_HOVER_MOVE, 0, 0, 0, true))
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.layoutAndDispatchEvents()
    assertAppearance("MultiTouch1")

    fakeUi.mouse.press(mousePosition)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(663, 707, 0)), MotionEventMessage.ACTION_HOVER_EXIT, 0, 0, 0, true))
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(663, 707, 0), MotionEventMessage.Pointer(416, 1632, 1)),
          MotionEventMessage.ACTION_DOWN,
          0,
          0,
          0,
          false,
        )
      )
    assertAppearance("MultiTouch2")

    mousePosition.x -= 10
    mousePosition.y += 10
    fakeUi.mouse.dragTo(mousePosition)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(428, 941, 0), MotionEventMessage.Pointer(651, 1398, 1)),
          MotionEventMessage.ACTION_MOVE,
          0,
          0,
          0,
          false,
        )
      )
    assertAppearance("MultiTouch3")

    fakeUi.mouse.release()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(428, 941, 0), MotionEventMessage.Pointer(651, 1398, 1)),
          MotionEventMessage.ACTION_UP,
          0,
          0,
          0,
          false,
        )
      )

    fakeUi.keyboard.release(VK_CONTROL)
    assertAppearance("MultiTouch4")

    // Exiting Pan mode refreshes wasInsideDisplay before evaluating multi-touch mode.
    view.zoom(ZoomType.ACTUAL)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(0, Dimension(1080, 2340)))
    assertThat(view.isPannable).isTrue()
    val cleanImage = renderAndScaleDown()

    // Pointer leaves the display during Pan mode: pressing Ctrl after exiting Pan mode must not enter multi-touch.
    mousePosition.setLocation(25, 40)
    fakeUi.mouse.moveTo(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_ENTER)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_MOVE)
    view.isPanning = true
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_EXIT)
    mousePosition.setLocation(-500, -500)
    view.isPanning = false
    fakeUi.keyboard.press(VK_CONTROL)
    mousePosition.setLocation(25, 40)
    ImageDiffUtil.assertImageSimilar("NoMultiTouch", cleanImage, renderAndScaleDown(), 0.0)
    fakeUi.keyboard.release(VK_CONTROL)

    // Pointer outside the visible viewport (within scrolled view's virtual bounds) must not enter multi-touch on Pan exit.
    view.isPanning = true
    mousePosition.setLocation(25, 150)
    fakeUi.keyboard.press(VK_CONTROL)
    view.isPanning = false
    mousePosition.setLocation(25, 40)
    ImageDiffUtil.assertImageSimilar("NoOffViewportMultiTouch", cleanImage, renderAndScaleDown(), 0.0)
    fakeUi.keyboard.release(VK_CONTROL)

    // Pointer moves inside the display during Pan mode while Ctrl is held: exiting Pan mode enters multi-touch immediately.
    view.isPanning = true
    mousePosition.setLocation(25, 40)
    fakeUi.keyboard.press(VK_CONTROL)
    // Releasing Ctrl while focus is on another component must not leave multi-touch stuck on when exiting Pan mode.
    val otherComponent = JButton()
    fakeUi.keyboard.setFocus(otherComponent)
    fakeUi.keyboard.release(VK_CONTROL)
    view.isPanning = false
    ImageDiffUtil.assertImageSimilar("NoStaleMultiTouch", cleanImage, renderAndScaleDown(), 0.0)
    fakeUi.keyboard.setFocus(view)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.mouse.moveTo(mousePosition)
    val expectedMultiTouch = renderAndScaleDown()
    assertThat(expectedMultiTouch.getRGB(0, 0, expectedMultiTouch.width, expectedMultiTouch.height, null, 0, expectedMultiTouch.width))
      .isNotEqualTo(cleanImage.getRGB(0, 0, cleanImage.width, cleanImage.height, null, 0, cleanImage.width))
    fakeUi.keyboard.release(VK_CONTROL)
    mousePosition.setLocation(-500, -500)
    view.isPanning = true
    mousePosition.setLocation(25, 40)
    fakeUi.keyboard.press(VK_CONTROL)
    view.isPanning = false
    ImageDiffUtil.assertImageSimilar("MultiTouchOnPanExit", expectedMultiTouch, renderAndScaleDown(), 0.0)

    // Releasing Ctrl while another component has focus clears the active multi-touch overlay immediately without mouse movement.
    fakeUi.keyboard.setFocus(otherComponent)
    fakeUi.keyboard.release(VK_CONTROL)
    ImageDiffUtil.assertImageSimilar("ClearedUnfocusedMultiTouch", cleanImage, renderAndScaleDown(), 0.0)

    // Deactivating the window while another component has focus clears lastModifiers and active multi-touch overlay.
    fakeUi.keyboard.press(VK_CONTROL)
    view.isPanning = true
    view.isPanning = false
    ImageDiffUtil.assertImageSimilar("MultiTouchBeforeDeactivate", expectedMultiTouch, renderAndScaleDown(), 0.0)
    val viewWindow = SwingUtilities.getWindowAncestor(view)
    Toolkit.getDefaultToolkit().getAWTEventListeners(AWTEvent.WINDOW_EVENT_MASK).forEach {
      it.eventDispatched(WindowEvent(viewWindow, WindowEvent.WINDOW_DEACTIVATED))
    }
    ImageDiffUtil.assertImageSimilar("ClearedOnWindowDeactivated", cleanImage, renderAndScaleDown(), 0.0)
    fakeUi.keyboard.release(VK_CONTROL)

    // Holding Ctrl in a different window must not enter multi-touch on Pan exit.
    val otherWindowButton = JButton()
    val otherWindowUi = FakeUi(otherWindowButton, parentDisposable = testRootDisposable)
    otherWindowUi.keyboard.setFocus(otherWindowButton)
    otherWindowUi.keyboard.press(VK_CONTROL)
    view.isPanning = true
    view.isPanning = false
    ImageDiffUtil.assertImageSimilar("NoCrossWindowCtrlMultiTouch", cleanImage, renderAndScaleDown(), 0.0)
    otherWindowUi.keyboard.release(VK_CONTROL)

    // When viewWindow is a floating window owned by activeWindow, activeWindow itself and normal sibling dialogs do not occlude it,
    // whereas sibling popup or always-on-top windows owned by activeWindow (or an intermediate owner) do occlude it.
    val otherWindow = SwingUtilities.getWindowAncestor(otherWindowButton)!!
    otherWindow.setSize(100, 100)
    focusManager.setActiveWindow(otherWindow)
    val midOwner = mock<Window>()
    whenever(midOwner.owner).thenReturn(otherWindow)
    whenever(midOwner.isShowing).thenReturn(true)
    whenever(midOwner.locationOnScreen).thenReturn(Point(0, 0))
    whenever(midOwner.width).thenReturn(100)
    whenever(midOwner.height).thenReturn(100)
    whenever(viewWindow.owner).thenReturn(midOwner)
    val siblingDialog = mock<Window>()
    whenever(siblingDialog.type).thenReturn(Window.Type.NORMAL)
    whenever(siblingDialog.isShowing).thenReturn(true)
    whenever(siblingDialog.locationOnScreen).thenReturn(Point(0, 0))
    whenever(siblingDialog.width).thenReturn(100)
    whenever(siblingDialog.height).thenReturn(100)
    whenever(siblingDialog.ownedWindows).thenReturn(emptyArray())
    whenever(midOwner.ownedWindows).thenReturn(arrayOf(viewWindow))
    whenever(otherWindow.ownedWindows).thenReturn(arrayOf(midOwner, siblingDialog))
    assertThat(view.mouseLocation()).isNotNull()

    val siblingPopup = mock<Window>()
    whenever(siblingPopup.type).thenReturn(Window.Type.POPUP)
    whenever(siblingPopup.isShowing).thenReturn(true)
    whenever(siblingPopup.locationOnScreen).thenReturn(Point(0, 0))
    whenever(siblingPopup.width).thenReturn(100)
    whenever(siblingPopup.height).thenReturn(100)
    whenever(siblingPopup.ownedWindows).thenReturn(emptyArray())
    whenever(otherWindow.ownedWindows).thenReturn(arrayOf(midOwner, siblingDialog, siblingPopup))
    assertThat(view.mouseLocation()).isNull()

    whenever(siblingPopup.type).thenReturn(Window.Type.NORMAL)
    whenever(siblingPopup.isAlwaysOnTop).thenReturn(true)
    assertThat(view.mouseLocation()).isNull()

    whenever(otherWindow.ownedWindows).thenReturn(arrayOf(midOwner))
    whenever(midOwner.ownedWindows).thenReturn(arrayOf(viewWindow, siblingPopup))
    assertThat(view.mouseLocation()).isNull()

    whenever(viewWindow.owner).thenReturn(null)
    whenever(otherWindow.ownedWindows).thenReturn(emptyArray())

    // A JComponent overriding contains(x, y) to return false must return null from mouseLocation() even inside visibleRect.
    val transparentOverlay =
      object : JPanel() {
        override fun contains(x: Int, y: Int): Boolean = false
      }
    transparentOverlay.size = Dimension(100, 100)
    val transparentUi = FakeUi(transparentOverlay, parentDisposable = testRootDisposable)
    focusManager.setActiveWindow(SwingUtilities.getWindowAncestor(transparentUi.root)!!)
    assertThat(transparentOverlay.visibleRect.contains(mousePosition)).isTrue()
    assertThat(transparentOverlay.mouseLocation()).isNull()

    focusManager.setActiveWindow(viewWindow)

    // StreamingLoadingPanel's mouse-transparent LoadingLayer must not occlude view.mouseLocation() after startDelayMs elapses,
    // and hideLongRunningOperationIndicator() (stopLoading) must hide the LoadingLayer in headless/unit-test mode.
    val loadingPanel = fakeUi.getComponent<StreamingLoadingPanel>()
    view.showLongRunningOperationIndicator("Loading...")
    waitForCondition(1.seconds) {
      UIUtil.findComponentsOfType(loadingPanel, JLabel::class.java).any {
        it.text == "Loading..." && it.parent?.parent?.parent?.isVisible == true
      }
    }
    assertThat(view.mouseLocation()).isNotNull()
    view.hideLongRunningOperationIndicator()
    assertThat(
        UIUtil.findComponentsOfType(loadingPanel, JLabel::class.java).any {
          it.text == "Loading..." && it.parent?.parent?.parent?.isVisible == true
        }
      )
      .isFalse()

    // Owned dialog/popup window covering the pointer on screen must prevent entering multi-touch on Pan exit.
    val ownedDialog = mock<Window>()
    whenever(ownedDialog.isShowing).thenReturn(true)
    whenever(ownedDialog.locationOnScreen).thenReturn(Point(0, 0))
    whenever(ownedDialog.width).thenReturn(100)
    whenever(ownedDialog.height).thenReturn(100)
    whenever(ownedDialog.ownedWindows).thenReturn(emptyArray())
    whenever(viewWindow.ownedWindows).thenReturn(arrayOf(ownedDialog))
    fakeUi.keyboard.setFocus(view)
    fakeUi.keyboard.press(VK_CONTROL)
    view.isPanning = true
    view.isPanning = false
    ImageDiffUtil.assertImageSimilar("NoOccludedWindowMultiTouch", cleanImage, renderAndScaleDown(), 0.0)
    whenever(viewWindow.ownedWindows).thenReturn(emptyArray())
    // Re-enter Pan mode and exit once unoccluded to restore expected state for subsequent checks.
    view.isPanning = true
    view.isPanning = false
    ImageDiffUtil.assertImageSimilar("MultiTouchAfterUnoccluded", expectedMultiTouch, renderAndScaleDown(), 0.0)

    // Non-primary mouse buttons are ignored in multi-touch mode and are not resurrected if Ctrl is released while held.
    val viewPoint = SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)
    val now = System.currentTimeMillis()
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        CTRL_DOWN_MASK or BUTTON2_DOWN_MASK,
        viewPoint.x,
        viewPoint.y,
        1,
        false,
        MouseEvent.BUTTON2,
      )
    )
    fakeUi.keyboard.release(VK_CONTROL)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        BUTTON1_DOWN_MASK or BUTTON2_DOWN_MASK,
        viewPoint.x,
        viewPoint.y,
        1,
        false,
        MouseEvent.BUTTON1,
      )
    )
    val primaryDownAfterIgnoredMiddle = getNextControlMessageAndWaitForFrame() as MotionEventMessage
    assertThat(primaryDownAfterIgnoredMiddle.action).isEqualTo(MotionEventMessage.ACTION_DOWN)
    assertThat(primaryDownAfterIgnoredMiddle.pointers).hasSize(1)
    assertThat(primaryDownAfterIgnoredMiddle.buttonState).isEqualTo(0)
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, BUTTON2_DOWN_MASK, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON1)
    )
    val primaryUpAfterIgnoredMiddle = getNextControlMessageAndWaitForFrame() as MotionEventMessage
    assertThat(primaryUpAfterIgnoredMiddle.action).isEqualTo(MotionEventMessage.ACTION_UP)
    assertThat(primaryUpAfterIgnoredMiddle.buttonState).isEqualTo(0)
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, 0, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON2))
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.mouse.press(mousePosition, FakeMouse.Button.MIDDLE)
    view.isPanning = true
    fakeUi.mouse.release()
    view.isPanning = false

    // Primary button multi-touch gesture sends ACTION_POINTER_UP and ACTION_UP when entering Pan mode.
    fakeUi.mouse.press(mousePosition)
    val downMsg = getNextControlMessageAndWaitForFrame() as MotionEventMessage
    assertThat(downMsg.action).isEqualTo(MotionEventMessage.ACTION_DOWN)
    assertThat(downMsg.pointers).hasSize(2)
    view.isPanning = true
    val pointerUpMsg = getNextControlMessageAndWaitForFrame() as MotionEventMessage
    assertThat(pointerUpMsg.action).isEqualTo(MotionEventMessage.ACTION_POINTER_UP or (1 shl MotionEventMessage.ACTION_POINTER_INDEX_SHIFT))
    assertThat(pointerUpMsg.pointers).hasSize(2)
    val upMsg = getNextControlMessageAndWaitForFrame() as MotionEventMessage
    assertThat(upMsg.action).isEqualTo(MotionEventMessage.ACTION_UP)
    assertThat(upMsg.pointers).hasSize(1)
    fakeUi.mouse.release()
    view.isPanning = false
    fakeUi.keyboard.release(VK_CONTROL)

    // Missed MOUSE_RELEASED is synchronized with ACTION_UP and clears lastTouchCoordinates on subsequent mouseMoved,
    // mouseEntered (even outside display bounds), and mousePressed without emitting spurious ACTION_POINTER_DOWN.
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON1)
    )
    val downBeforeMissedRelease = getNextControlMessageAndWaitForFrame() as MotionEventMessage
    assertThat(downBeforeMissedRelease.action).isEqualTo(MotionEventMessage.ACTION_DOWN)
    assertThat(downBeforeMissedRelease.pointers).hasSize(1)
    // Simulate missed release followed by mouseMoved with Ctrl held: sends single-pointer ACTION_UP, no spurious ACTION_POINTER_DOWN,
    // and renders non-dragging multi-touch feedback.
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_MOVED, now, CTRL_DOWN_MASK, viewPoint.x, viewPoint.y, 0, false, MouseEvent.NOBUTTON)
    )
    val upOnMove = getNextControlMessageAndWaitForFrame() as MotionEventMessage
    assertThat(upOnMove.action).isEqualTo(MotionEventMessage.ACTION_UP)
    assertThat(upOnMove.pointers).hasSize(1)
    ImageDiffUtil.assertImageSimilar("MultiTouchIdleAfterMissedRelease", expectedMultiTouch, renderAndScaleDown(), 0.0)
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_MOVED, now, 0, viewPoint.x, viewPoint.y, 0, false, MouseEvent.NOBUTTON))
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_ENTER)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_MOVE)

    // Missed release followed by mouseEntered outside display bounds still sends ACTION_UP using last inside-display coordinates.
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON1)
    )
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_EXIT)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_DOWN)
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_ENTERED, now, 0, -10, -10, 0, false, MouseEvent.NOBUTTON))
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_UP)

    // Missed release followed by an immediate new mousePressed on the same button sends ACTION_UP before the new ACTION_DOWN.
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON1)
    )
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_DOWN)
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON1)
    )
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_UP)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_DOWN)
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, 0, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON1))
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_UP)

    // Out-of-bounds mouseReleased while wasButtonDown is true clamps coordinates and still sends ACTION_UP.
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON1)
    )
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_DOWN)
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, 0, -10, -10, 1, false, MouseEvent.BUTTON1))
    val clampedRelease = getNextControlMessageAndWaitForFrame() as MotionEventMessage
    assertThat(clampedRelease.action).isEqualTo(MotionEventMessage.ACTION_UP)
    assertThat(clampedRelease.pointers).containsExactly(MotionEventMessage.Pointer(0, 0, 0))

    // mouseReleased when wasButtonDown is false still refreshes wasInsideDisplay and multiTouchMode.
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, -10, -10, 1, false, MouseEvent.BUTTON1))
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, CTRL_DOWN_MASK, viewPoint.x, viewPoint.y, 1, false, MouseEvent.BUTTON1)
    )
    ImageDiffUtil.assertImageSimilar("MultiTouchOnUnpressedRelease", expectedMultiTouch, renderAndScaleDown(), 0.0)
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_MOVED, now, 0, viewPoint.x, viewPoint.y, 0, false, MouseEvent.NOBUTTON))
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_ENTER)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_MOVE)

    // Disconnecting while panning with Ctrl held over the display clears projectionRectangle and does not enable multiTouchMode.
    mousePosition.setLocation(25, 40)
    fakeUi.keyboard.setFocus(view)
    fakeUi.keyboard.press(VK_CONTROL)
    view.isPanning = true
    runBlocking { agent.stop() }
    waitForCondition(2.seconds) { !view.isConnected }
    assertThat(view.isPanning).isFalse()
    assertThat(view.projectionRectangle).isNull()
    fakeUi.layoutAndDispatchEvents()
    fakeUi.getComponent<JButton> { it.text == "Reconnect" }.doClick()
    waitForFrame()
    assertThat(view.projectionRectangle).isNotNull()
    val imageWithCtrlHeldAfterReconnect = renderAndScaleDown()
    fakeUi.keyboard.release(VK_CONTROL)
    ImageDiffUtil.assertImageSimilar("NoMultiTouchAfterReconnect", renderAndScaleDown(), imageWithCtrlHeldAfterReconnect, 0.0)
    view.zoom(ZoomType.ACTUAL)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(0, Dimension(1080, 2340)))

    // Assigning panOverlay is idempotent, detaches any previously attached overlay on replacement, ends active pan drags,
    // and cleans up on dispose.
    val grabCursor = AdtUiCursorsProvider.getInstance().getCursor(AdtUiCursorType.GRAB)
    val grabbingCursor = AdtUiCursorsProvider.getInstance().getCursor(AdtUiCursorType.GRABBING)
    val overlay1 = JPanel().apply { isVisible = false }
    val overlay2 = JPanel().apply { isVisible = false }
    val wheelListenerCountBeforePanning = view.mouseWheelListeners.size
    view.isPanning = true
    assertThat(view.mouseWheelListeners).hasLength(wheelListenerCountBeforePanning + 1)
    view.panOverlay = overlay1
    val listenerCount = overlay1.mouseListeners.size
    assertThat(listenerCount).isGreaterThan(0)
    assertThat(overlay1.isVisible).isTrue()
    assertThat(overlay1.cursor).isEqualTo(grabCursor)
    view.panOverlay = overlay1
    assertThat(overlay1.mouseListeners).hasLength(listenerCount)

    // Replacing panOverlay mid-drag clears panDragState and resets cursors to GRAB.
    overlay1.dispatchEvent(MouseEvent(overlay1, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, 10, 10, 1, false, MouseEvent.BUTTON1))
    assertThat(view.cursor).isEqualTo(grabbingCursor)
    assertThat(overlay1.cursor).isEqualTo(grabbingCursor)
    view.panOverlay = overlay2
    assertThat(overlay1.mouseListeners).isEmpty()
    assertThat(overlay1.mouseMotionListeners).isEmpty()
    assertThat(overlay1.mouseWheelListeners).isEmpty()
    assertThat(overlay1.isVisible).isFalse()
    assertThat(overlay1.isCursorSet).isFalse()
    assertThat(overlay2.mouseListeners).hasLength(listenerCount)
    assertThat(overlay2.isVisible).isTrue()
    assertThat(view.cursor).isEqualTo(grabCursor)
    assertThat(overlay2.cursor).isEqualTo(grabCursor)

    // Clearing panOverlay mid-drag also resets view.cursor from GRABBING to GRAB.
    overlay2.dispatchEvent(MouseEvent(overlay2, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, 10, 10, 1, false, MouseEvent.BUTTON1))
    assertThat(view.cursor).isEqualTo(grabbingCursor)
    view.panOverlay = null
    assertThat(view.cursor).isEqualTo(grabCursor)

    // Focus loss and window deactivation mid-drag also terminate grabbing and restore GRAB cursor.
    view.panOverlay = overlay2
    overlay2.dispatchEvent(MouseEvent(overlay2, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, 10, 10, 1, false, MouseEvent.BUTTON1))
    assertThat(overlay2.cursor).isEqualTo(grabbingCursor)
    view.focusListeners.forEach { it.focusLost(FocusEvent(view, FocusEvent.FOCUS_LOST)) }
    assertThat(view.cursor).isEqualTo(grabCursor)
    assertThat(overlay2.cursor).isEqualTo(grabCursor)

    overlay2.dispatchEvent(MouseEvent(overlay2, MouseEvent.MOUSE_PRESSED, now, BUTTON1_DOWN_MASK, 10, 10, 1, false, MouseEvent.BUTTON1))
    assertThat(overlay2.cursor).isEqualTo(grabbingCursor)
    Toolkit.getDefaultToolkit().getAWTEventListeners(AWTEvent.WINDOW_EVENT_MASK).forEach {
      it.eventDispatched(WindowEvent(viewWindow, WindowEvent.WINDOW_DEACTIVATED))
    }
    assertThat(view.cursor).isEqualTo(grabCursor)
    assertThat(overlay2.cursor).isEqualTo(grabCursor)

    Disposer.dispose(view)
    assertThat(view.isPannable).isFalse()
    assertThat(view.isPanning).isFalse()
    assertThat(view.mouseWheelListeners).hasLength(wheelListenerCountBeforePanning)
    assertThat(view.panOverlay).isNull()
    assertThat(overlay2.mouseListeners).isEmpty()
    assertThat(overlay2.mouseMotionListeners).isEmpty()
    assertThat(overlay2.mouseWheelListeners).isEmpty()
    assertThat(overlay2.isVisible).isFalse()
    assertThat(overlay2.isCursorSet).isFalse()
    view.isPanning = true
    assertThat(view.isPanning).isFalse()
    assertThat(view.mouseWheelListeners).hasLength(wheelListenerCountBeforePanning)
    view.panOverlay = overlay1
    assertThat(view.panOverlay).isNull()
    assertThat(overlay1.mouseListeners).isEmpty()
  }

  @Test
  fun testMultiTouchMidDragTransitionsAndDisplayChanges() {
    createDeviceView(50, 100, retinaMode = true)
    waitForFrame()

    val mousePosition = Point(20, 40)
    var pointerInfo: PointerInfo? = mock<PointerInfo>().also { whenever(it.location).thenAnswer { Point(mousePosition) } }
    val mouseInfoMock = mockStatic<MouseInfo>(testRootDisposable)
    mouseInfoMock.whenever<Any?> { MouseInfo.getPointerInfo() }.thenAnswer { pointerInfo }

    val cleanScaled = renderAndScaleDown()
    fakeUi.keyboard.setFocus(view)

    // 1. Pressing and releasing Ctrl mid single-touch drag sends ACTION_POINTER_DOWN(1) and ACTION_POINTER_UP(1).
    fakeUi.mouse.moveTo(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_ENTER)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_MOVE)
    fakeUi.mouse.press(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_EXIT)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(428, 941, 0)), MotionEventMessage.ACTION_DOWN, 0, 0, 0, false))
    fakeUi.keyboard.press(VK_CONTROL)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(428, 941, 0), MotionEventMessage.Pointer(651, 1398, 1)),
          MotionEventMessage.ACTION_POINTER_DOWN or (1 shl MotionEventMessage.ACTION_POINTER_INDEX_SHIFT),
          0,
          0,
          0,
          false,
        )
      )
    fakeUi.keyboard.release(VK_CONTROL)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(428, 941, 0), MotionEventMessage.Pointer(651, 1398, 1)),
          MotionEventMessage.ACTION_POINTER_UP or (1 shl MotionEventMessage.ACTION_POINTER_INDEX_SHIFT),
          0,
          0,
          0,
          false,
        )
      )
    fakeUi.keyboard.press(VK_CONTROL)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(428, 941, 0), MotionEventMessage.Pointer(651, 1398, 1)),
          MotionEventMessage.ACTION_POINTER_DOWN or (1 shl MotionEventMessage.ACTION_POINTER_INDEX_SHIFT),
          0,
          0,
          0,
          false,
        )
      )
    fakeUi.mouse.release()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(428, 941, 0), MotionEventMessage.Pointer(651, 1398, 1)),
          MotionEventMessage.ACTION_UP,
          0,
          0,
          0,
          false,
        )
      )

    // 2. Null PointerInfo while rendering multi-touch feedback and programmatic hardwareInputStateChanged (null inputEvent) are safe.
    val multiTouchOverlay = renderAndScaleDown()
    val savedPointerInfo = pointerInfo
    pointerInfo = null
    ImageDiffUtil.assertImageSimilar("NullPointerInfoSkipsOverlay", cleanScaled, renderAndScaleDown(), 0.0)
    pointerInfo = savedPointerInfo
    val actionEventWithoutInput = AnActionEvent.createEvent(EMPTY_CONTEXT, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null)
    view.hardwareInputStateChanged(actionEventWithoutInput, true)
    view.hardwareInputStateChanged(actionEventWithoutInput, false)
    ImageDiffUtil.assertImageSimilar("HardwareInputNullEventPreservesModifiers", multiTouchOverlay, renderAndScaleDown(), 0.0)
    fakeUi.keyboard.release(VK_CONTROL)

    // 3. Display rotation while multi-touch dragging immediately terminates the drag strictly before a subsequent press's ACTION_DOWN.
    mousePosition.setLocation(20, 50)
    executeAction("android.device.rotate.left", view, project)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage(1))
    fakeUi.layoutAndDispatchEvents()
    assertThat(view.displayOrientationQuadrants).isEqualTo(1)

    fakeUi.mouse.moveTo(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_ENTER)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_MOVE)
    fakeUi.keyboard.press(VK_CONTROL)
    mousePosition.setLocation(30, 55)
    fakeUi.mouse.moveTo(mousePosition)
    val landscapeTouch = checkNotNull(view.toDeviceDisplayCoordinates(SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)))
    fakeUi.mouse.press(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_EXIT)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(
            MotionEventMessage.Pointer(landscapeTouch.x, landscapeTouch.y, 0),
            MotionEventMessage.Pointer(1079 - landscapeTouch.x, 2339 - landscapeTouch.y, 1),
          ),
          MotionEventMessage.ACTION_DOWN,
          0,
          0,
          0,
          false,
        )
      )

    executeAction("android.device.rotate.left", view, project)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage(2))
    fakeUi.mouse.release()
    mousePosition.setLocation(20, 40)
    fakeUi.mouse.moveTo(mousePosition)
    val upsideDownTouch = checkNotNull(view.toDeviceDisplayCoordinates(SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)))
    fakeUi.mouse.press(mousePosition)
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(
        MotionEventMessage(
          listOf(
            MotionEventMessage.Pointer(landscapeTouch.x, landscapeTouch.y, 0),
            MotionEventMessage.Pointer(1079 - landscapeTouch.x, 2339 - landscapeTouch.y, 1),
          ),
          MotionEventMessage.ACTION_UP,
          0,
          0,
          0,
          false,
        )
      )
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(
            MotionEventMessage.Pointer(upsideDownTouch.x, upsideDownTouch.y, 0),
            MotionEventMessage.Pointer(1079 - upsideDownTouch.x, 2339 - upsideDownTouch.y, 1),
          ),
          MotionEventMessage.ACTION_DOWN,
          0,
          0,
          0,
          false,
        )
      )
    fakeUi.mouse.release()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(
            MotionEventMessage.Pointer(upsideDownTouch.x, upsideDownTouch.y, 0),
            MotionEventMessage.Pointer(1079 - upsideDownTouch.x, 2339 - upsideDownTouch.y, 1),
          ),
          MotionEventMessage.ACTION_UP,
          0,
          0,
          0,
          false,
        )
      )

    // 4. displayOrientationCorrectionQuadrants change terminates active multi-touch drag immediately.
    runBlocking { agent.setDisplayOrientationCorrection(PRIMARY_DISPLAY_ID, 2) }
    waitForFrame()
    assertThat(view.displayOrientationCorrectionQuadrants).isEqualTo(2)
    mousePosition.setLocation(20, 40)
    fakeUi.mouse.moveTo(mousePosition)
    val correctedTouch = checkNotNull(view.toDeviceDisplayCoordinates(SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)))
    fakeUi.mouse.press(mousePosition)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(
            MotionEventMessage.Pointer(correctedTouch.x, correctedTouch.y, 0),
            MotionEventMessage.Pointer(1079 - correctedTouch.x, 2339 - correctedTouch.y, 1),
          ),
          MotionEventMessage.ACTION_DOWN,
          0,
          0,
          0,
          false,
        )
      )
    runBlocking { agent.setDisplayOrientationCorrection(PRIMARY_DISPLAY_ID, 0) }
    waitForFrame()
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(
        MotionEventMessage(
          listOf(
            MotionEventMessage.Pointer(correctedTouch.x, correctedTouch.y, 0),
            MotionEventMessage.Pointer(1079 - correctedTouch.x, 2339 - correctedTouch.y, 1),
          ),
          MotionEventMessage.ACTION_UP,
          0,
          0,
          0,
          false,
        )
      )
    fakeUi.mouse.release()
    fakeUi.keyboard.release(VK_CONTROL)

    // 5. Pure single-touch drag across display rotation is unaffected by multi-touch display-change handling.
    mousePosition.setLocation(25, 50)
    fakeUi.mouse.moveTo(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_ENTER)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_MOVE)
    val singleDown = checkNotNull(view.toDeviceDisplayCoordinates(SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)))
    fakeUi.mouse.press(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_EXIT)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(singleDown.x, singleDown.y, 0)),
          MotionEventMessage.ACTION_DOWN,
          0,
          0,
          0,
          false,
        )
      )
    executeAction("android.device.rotate.right", view, project)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage(1))
    val singleUp = checkNotNull(view.toDeviceDisplayCoordinates(SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)))
    fakeUi.mouse.release()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(listOf(MotionEventMessage.Pointer(singleUp.x, singleUp.y, 0)), MotionEventMessage.ACTION_UP, 0, 0, 0, false)
      )

    // 6. When MouseInfo.getPointerInfo() is null (e.g. Wayland/headless or occluded pointer), projectionRectangle changes must
    // preserve lastMouseCoordinates so entering Pan mode still sends ACTION_HOVER_EXIT and rotation preserves multi-touch mode.
    fakeUi.mouse.moveTo(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_ENTER)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_MOVE)
    pointerInfo = null
    view.zoom(ZoomType.ACTUAL)
    fakeUi.layoutAndDispatchEvents()
    assertInstanceOf<SetMaxVideoResolutionMessage>(getNextControlMessageAndWaitForFrame())
    fakeUi.layoutAndDispatchEvents()
    view.isPanning = true
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_EXIT)
    view.isPanning = false
    view.zoom(ZoomType.FIT)
    fakeUi.layoutAndDispatchEvents()
    assertInstanceOf<SetMaxVideoResolutionMessage>(getNextControlMessageAndWaitForFrame())
    fakeUi.layoutAndDispatchEvents()

    fakeUi.mouse.moveTo(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_ENTER)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_MOVE)
    fakeUi.keyboard.press(VK_CONTROL)
    executeAction("android.device.rotate.right", view, project)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage(0))
    fakeUi.layoutAndDispatchEvents()
    pointerInfo = savedPointerInfo
    val multiTouchAfterRotation = renderAndScaleDown()
    fakeUi.keyboard.release(VK_CONTROL)
    val cleanAfterRotation = renderAndScaleDown()
    assertThat(
        multiTouchAfterRotation.getRGB(
          0,
          0,
          multiTouchAfterRotation.width,
          multiTouchAfterRotation.height,
          null,
          0,
          multiTouchAfterRotation.width,
        )
      )
      .isNotEqualTo(cleanAfterRotation.getRGB(0, 0, cleanAfterRotation.width, cleanAfterRotation.height, null, 0, cleanAfterRotation.width))
  }

  @Test
  fun testMultiTouchDisplayResizeClampsRelease() {
    device = agentRule.connectDevice("Pixel Fold", 33, Dimension(2208, 1840), foldedSize = Dimension(1080, 2092))
    createDeviceView(200, 200, retinaMode = true)
    waitForFrame()
    assertThat(view.deviceDisplaySize).isEqualTo(Dimension(2208, 1840))

    val mousePosition = Point(155, 100)
    val pointerInfo = mock<PointerInfo>()
    whenever(pointerInfo.location).thenAnswer { Point(mousePosition) }
    val mouseInfoMock = mockStatic<MouseInfo>(testRootDisposable)
    mouseInfoMock.whenever<Any?> { MouseInfo.getPointerInfo() }.thenReturn(pointerInfo)

    fakeUi.keyboard.setFocus(view)
    fakeUi.mouse.moveTo(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_ENTER)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_MOVE)

    fakeUi.keyboard.press(VK_CONTROL)
    val unfoldedTouch = checkNotNull(view.toDeviceDisplayCoordinates(SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)))
    val unfoldedMirrorX = 2207 - unfoldedTouch.x
    val unfoldedMirrorY = 1839 - unfoldedTouch.y
    assertThat(unfoldedTouch.x).isGreaterThan(1079)

    fakeUi.mouse.press(mousePosition)
    assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(MotionEventMessage.ACTION_HOVER_EXIT)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(
            MotionEventMessage.Pointer(unfoldedTouch.x, unfoldedTouch.y, 0),
            MotionEventMessage.Pointer(unfoldedMirrorX, unfoldedMirrorY, 1),
          ),
          MotionEventMessage.ACTION_DOWN,
          0,
          0,
          0,
          false,
        )
      )

    view.deviceController!!.sendControlMessage(RequestDeviceStateMessage(0))
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(RequestDeviceStateMessage(0))
    waitForCondition(2.seconds) {
      fakeUi.render()
      view.deviceDisplaySize == Dimension(1080, 2092)
    }
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(
        MotionEventMessage(
          listOf(
            MotionEventMessage.Pointer(1079, unfoldedTouch.y.coerceIn(0, 2091), 0),
            MotionEventMessage.Pointer(unfoldedMirrorX.coerceIn(0, 1079), unfoldedMirrorY.coerceIn(0, 2091), 1),
          ),
          MotionEventMessage.ACTION_UP,
          0,
          0,
          0,
          false,
        )
      )
    fakeUi.mouse.release()
    fakeUi.keyboard.release(VK_CONTROL)
  }

  @Test
  fun testMultiTouchCustomPivot() {
    createDeviceView(50, 100, retinaMode = true)
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(4, 0, 92, 200))

    val mousePosition = Point(20, 40)
    mockMouseInfo(mousePosition)
    val cleanScaled = renderAndScaleDown()

    focusManager.focusOwner = view
    fakeUi.keyboard.setFocus(view)
    fakeUi.mouse.moveTo(mousePosition)
    assertSingleTouchEvent(MotionEventMessage.ACTION_HOVER_ENTER, 428, 941, isMouse = true)
    assertSingleTouchEvent(MotionEventMessage.ACTION_HOVER_MOVE, 428, 941, isMouse = true)

    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.layoutAndDispatchEvents()
    val centerPivotOverlay = renderAndScaleDown()

    // 1. Anchor custom pivot at (30, 30) -> (663, 707); moving to (20, 40) mirrors Finger 1 to (898, 473).
    mousePosition.moveTo(30, 30)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(20, 40)
    assertAppearance("MultiTouchCustomPivot1")
    val customPivotOverlay = renderAndScaleDown()

    // Zooming in and back to fit preserves the anchored custom pivot.
    view.zoom(ZoomType.IN)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame()).isInstanceOf(SetMaxVideoResolutionMessage::class.java)
    view.zoom(ZoomType.FIT)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(0, Dimension(100, 200)))
    fakeUi.mouse.moveTo(mousePosition)
    ImageDiffUtil.assertImageSimilar("ZoomPreservesCustomPivot", customPivotOverlay, renderAndScaleDown(), 0.0)

    fakeUi.mouse.press(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 898, 473)
    assertAppearance("MultiTouchCustomPivot2")

    // 2. Any finger leaving the display terminates the drag and shows pivot + connecting line; re-entering resumes it.
    mousePosition.dragTo(10, 85)
    val dragOutSecond = deviceCoordinates(mousePosition)
    assertMultiTouchEvent(MotionEventMessage.ACTION_MOVE, dragOutSecond.x, dragOutSecond.y, 1079, 0)
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, dragOutSecond.x, dragOutSecond.y, 1079, 0)
    assertAppearance("MultiTouchCustomPivot3")

    mousePosition.dragTo(0, 10)
    assertAppearance("MultiTouchCustomPivot4")

    mousePosition.dragTo(20, 40)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 898, 473)

    // Finger 0 leaving into the right margin while Finger 1 stays inside also terminates and resumes on re-entry.
    mousePosition.dragTo(49, 40)
    val dragOutFirst = deviceCoordinates(mousePosition)
    val mirrorIn = Point(663 * 2 - dragOutFirst.x, 707 * 2 - dragOutFirst.y)
    assertMultiTouchEvent(MotionEventMessage.ACTION_MOVE, 1079, dragOutFirst.y, mirrorIn.x, mirrorIn.y)
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, 1079, dragOutFirst.y, mirrorIn.x, mirrorIn.y)
    assertAppearance("MultiTouchCustomPivot5")

    mousePosition.dragTo(20, 40)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 898, 473)
    fakeUi.mouse.release()
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, 428, 941, 898, 473)
    ImageDiffUtil.assertImageSimilar("CustomPivotKeptWhileShiftStillHeld", customPivotOverlay, renderAndScaleDown(), 0.0)

    // Hovering with only Finger 1 inside shows pivot + line and pressing there starts a drag on re-entry;
    // when both fingers are outside, hovering and pressing keep the overlay hidden and do not start a drag.
    mousePosition.moveTo(49, 40)
    assertAppearance("MultiTouchCustomPivot5")
    fakeUi.mouse.press(mousePosition)
    mousePosition.dragTo(20, 40)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 898, 473)
    fakeUi.mouse.release()
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, 428, 941, 898, 473)

    mousePosition.moveTo(0, 10)
    ImageDiffUtil.assertImageSimilar("HoverBothOutsideHidesPivot", cleanScaled, renderAndScaleDown(), 0.0)
    fakeUi.mouse.press(mousePosition)
    ImageDiffUtil.assertImageSimilar("PressBothOutsideKeepsOverlayHidden", cleanScaled, renderAndScaleDown(), 0.0)
    mousePosition.dragTo(20, 40)
    fakeUi.mouse.release()
    fakeUi.keyboard.release(VK_SHIFT)
    ImageDiffUtil.assertImageSimilar("CenterPivotRestoredOnShiftRelease", centerPivotOverlay, renderAndScaleDown(), 0.0)

    // Center-pivot drag leaving the display shows center pivot + line while resumable, resumes on re-entry, and hides on release.
    fakeUi.mouse.press(mousePosition)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 651, 1398)
    mousePosition.dragTo(0, 10)
    val centerOut = deviceCoordinates(mousePosition)
    assertMultiTouchEvent(MotionEventMessage.ACTION_MOVE, 0, centerOut.y, 1079, 2339 - centerOut.y)
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, 0, centerOut.y, 1079, 2339 - centerOut.y)
    assertAppearance("MultiTouch5")
    mousePosition.dragTo(20, 40)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 651, 1398)
    mousePosition.dragTo(0, 10)
    assertMotionActions(MotionEventMessage.ACTION_MOVE, MotionEventMessage.ACTION_UP)
    fakeUi.mouse.release()
    ImageDiffUtil.assertImageSimilar("CenterPivotHiddenAfterReleaseOutside", cleanScaled, renderAndScaleDown(), 0.0)

    // 3. Releasing Shift mid-drag locks pivot while inside and prevents resume on exit.
    mousePosition.moveTo(30, 30)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(20, 40)
    fakeUi.mouse.press(mousePosition)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 898, 473)
    fakeUi.keyboard.release(VK_SHIFT)
    mousePosition.dragTo(25, 35)
    val midPoint = deviceCoordinates(mousePosition)
    assertMultiTouchEvent(MotionEventMessage.ACTION_MOVE, midPoint.x, midPoint.y, 663 * 2 - midPoint.x, 707 * 2 - midPoint.y)
    mousePosition.dragTo(10, 85)
    assertMultiTouchEvent(MotionEventMessage.ACTION_MOVE, dragOutSecond.x, dragOutSecond.y, 1079, 0)
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, dragOutSecond.x, dragOutSecond.y, 1079, 0)
    mousePosition.dragTo(20, 40)
    fakeUi.mouse.release()
    ImageDiffUtil.assertImageSimilar("DeviceResetPivotAfterMidDragShiftRelease", centerPivotOverlay, renderAndScaleDown(), 0.0)

    // 4. Pressing with Finger 1 outside stays paused until dragged inside; releasing Ctrl mid-drag sends ACTION_POINTER_UP(1).
    mousePosition.moveTo(30, 30)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(10, 85)
    fakeUi.mouse.press(mousePosition)
    mousePosition.dragTo(20, 40)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 898, 473)
    fakeUi.keyboard.release(VK_CONTROL)
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_POINTER_UP or (1 shl MotionEventMessage.ACTION_POINTER_INDEX_SHIFT),
      428,
      941,
      898,
      473,
    )
    fakeUi.mouse.release()
    assertSingleTouchEvent(MotionEventMessage.ACTION_UP, 428, 941)
    fakeUi.keyboard.release(VK_SHIFT)

    // 5. DeviceView-specific transitions: Ctrl+Shift mid single-touch drag, middle-click, hardware input, focus loss, and Pan mode.
    fakeUi.mouse.moveTo(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_ENTER, MotionEventMessage.ACTION_HOVER_MOVE)
    fakeUi.mouse.press(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT)
    assertSingleTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941)
    fakeUi.keyboard.press(VK_SHIFT)
    fakeUi.keyboard.press(VK_CONTROL)
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_POINTER_DOWN or (1 shl MotionEventMessage.ACTION_POINTER_INDEX_SHIFT),
      428,
      941,
      651,
      1398,
    )
    fakeUi.mouse.release()
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, 428, 941, 651, 1398)
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)

    fakeUi.mouse.moveTo(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_ENTER, MotionEventMessage.ACTION_HOVER_MOVE)
    fakeUi.mouse.press(mousePosition, FakeMouse.Button.MIDDLE)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT, MotionEventMessage.ACTION_DOWN)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    fakeUi.mouse.release()
    assertMotionActions(MotionEventMessage.ACTION_UP)
    ImageDiffUtil.assertImageSimilar("DeviceMiddleButtonSuppressesCustomPivot", centerPivotOverlay, renderAndScaleDown(), 0.0)
    fakeUi.keyboard.release(VK_SHIFT)

    mousePosition.moveTo(30, 30)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(20, 40)
    fakeUi.mouse.press(mousePosition, FakeMouse.Button.MIDDLE)
    fakeUi.mouse.release()
    ImageDiffUtil.assertImageSimilar("DeviceMiddleClickIgnoredDuringCustomPivot", customPivotOverlay, renderAndScaleDown(), 0.0)

    executeAction("android.streaming.hardware.input", view, project, modifiers = CTRL_DOWN_MASK or SHIFT_DOWN_MASK)
    ImageDiffUtil.assertImageSimilar("DeviceHardwareInputClearsOverlay", cleanScaled, renderAndScaleDown(), 0.0)
    fakeUi.mouse.moveTo(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_ENTER, MotionEventMessage.ACTION_HOVER_MOVE)
    executeAction("android.streaming.hardware.input", view, project, modifiers = CTRL_DOWN_MASK or SHIFT_DOWN_MASK)
    ImageDiffUtil.assertImageSimilar("DeviceHardwareInputDisableUsesCenterPivot", centerPivotOverlay, renderAndScaleDown(), 0.0)
    fakeUi.keyboard.release(VK_SHIFT)

    mousePosition.moveTo(30, 30)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(20, 40)
    fakeUi.mouse.press(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 898, 473)
    val otherComponent = JButton()
    focusManager.focusOwner = otherComponent
    fakeUi.keyboard.setFocus(otherComponent)
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_POINTER_UP or (1 shl MotionEventMessage.ACTION_POINTER_INDEX_SHIFT),
      428,
      941,
      898,
      473,
    )
    ImageDiffUtil.assertImageSimilar("DeviceFocusLostClearsPivot", cleanScaled, renderAndScaleDown(), 0.0)
    fakeUi.mouse.release()
    assertSingleTouchEvent(MotionEventMessage.ACTION_UP, 428, 941)
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)
    focusManager.focusOwner = view
    fakeUi.keyboard.setFocus(view)

    // Zooming without moving the mouse refreshes pointer state so pressing Shift anchors at the post-zoom cursor coordinates.
    mousePosition.moveTo(1, 40)
    fakeUi.keyboard.press(VK_CONTROL)
    view.zoom(ZoomType.ACTUAL)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(0, Dimension(1080, 2340)))
    fakeUi.layoutAndDispatchEvents()
    val zoomedPivot = deviceCoordinates(mousePosition)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(11, 50)
    val zoomedTouch = deviceCoordinates(mousePosition)
    fakeUi.mouse.press(mousePosition)
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_DOWN,
      zoomedTouch.x,
      zoomedTouch.y,
      zoomedPivot.x * 2 - zoomedTouch.x,
      zoomedPivot.y * 2 - zoomedTouch.y,
    )
    fakeUi.mouse.release()
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_UP,
      zoomedTouch.x,
      zoomedTouch.y,
      zoomedPivot.x * 2 - zoomedTouch.x,
      zoomedPivot.y * 2 - zoomedTouch.y,
    )
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)

    mousePosition.moveTo(25, 40)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_ENTER, MotionEventMessage.ACTION_HOVER_MOVE)
    fakeUi.keyboard.press(VK_CONTROL)
    val zoomedCenterOverlay = renderAndScaleDown()
    mousePosition.moveTo(20, 35)
    fakeUi.keyboard.press(VK_SHIFT)
    view.isPanning = true
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT)
    view.isPanning = false
    mousePosition.moveTo(25, 40)
    ImageDiffUtil.assertImageSimilar("DevicePanResetsCustomPivot", zoomedCenterOverlay, renderAndScaleDown(), 0.0)
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)
  }

  @Test
  fun testMultiTouchCustomPivotDisplayChanges() {
    createDeviceView(50, 100, retinaMode = true)
    waitForFrame()

    val mousePosition = Point(20, 50)
    mockMouseInfo(mousePosition)
    fakeUi.keyboard.setFocus(view)

    // 1. Landscape custom pivot + rotation terminating active multi-touch drag strictly before a subsequent press.
    rotateDisplay("android.device.rotate.left", 1)
    fakeUi.layoutAndDispatchEvents()
    assertThat(view.displayOrientationQuadrants).isEqualTo(1)

    fakeUi.mouse.moveTo(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_ENTER, MotionEventMessage.ACTION_HOVER_MOVE)
    val landscapePivot = deviceCoordinates(mousePosition)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(30, 55)
    assertAppearance("MultiTouchCustomPivotLandscape")
    val landscapeTouch = deviceCoordinates(mousePosition)
    val landscapeMirrorX = (landscapePivot.x * 2 - landscapeTouch.x).coerceIn(0, 1079)
    val landscapeMirrorY = (landscapePivot.y * 2 - landscapeTouch.y).coerceIn(0, 2339)
    fakeUi.mouse.press(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, landscapeTouch.x, landscapeTouch.y, landscapeMirrorX, landscapeMirrorY)

    rotateDisplay("android.device.rotate.left", 2)
    fakeUi.mouse.release()
    mousePosition.moveTo(20, 40)
    val upsideDownTouch = deviceCoordinates(mousePosition)
    fakeUi.mouse.press(mousePosition)
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_UP,
      landscapeTouch.x,
      landscapeTouch.y,
      landscapeMirrorX,
      landscapeMirrorY,
      waitForFrame = false,
    )
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_DOWN,
      upsideDownTouch.x,
      upsideDownTouch.y,
      1079 - upsideDownTouch.x,
      2339 - upsideDownTouch.y,
    )
    fakeUi.mouse.release()
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_UP,
      upsideDownTouch.x,
      upsideDownTouch.y,
      1079 - upsideDownTouch.x,
      2339 - upsideDownTouch.y,
    )

    // 2. Non-zero displayOrientationCorrectionQuadrants custom pivot + correction change terminating drag.
    fakeUi.keyboard.release(VK_SHIFT)
    runBlocking { agent.setDisplayOrientationCorrection(PRIMARY_DISPLAY_ID, 2) }
    waitForFrame()
    assertThat(view.displayOrientationCorrectionQuadrants).isEqualTo(2)
    mousePosition.moveTo(30, 30)
    val correctedPivot = deviceCoordinates(mousePosition)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(20, 40)
    val correctedTouch = deviceCoordinates(mousePosition)
    val correctedMirrorX = (correctedPivot.x * 2 - correctedTouch.x).coerceIn(0, 1079)
    val correctedMirrorY = (correctedPivot.y * 2 - correctedTouch.y).coerceIn(0, 2339)
    fakeUi.mouse.press(mousePosition)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, correctedTouch.x, correctedTouch.y, correctedMirrorX, correctedMirrorY)

    runBlocking { agent.setDisplayOrientationCorrection(PRIMARY_DISPLAY_ID, 0) }
    waitForFrame()
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_UP,
      correctedTouch.x,
      correctedTouch.y,
      correctedMirrorX,
      correctedMirrorY,
      waitForFrame = false,
    )
    fakeUi.mouse.release()
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)

    // 3. Single-touch drag across display rotation is not terminated by multi-touch display-change handling.
    mousePosition.moveTo(25, 50)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_ENTER, MotionEventMessage.ACTION_HOVER_MOVE)
    val singleDown = deviceCoordinates(mousePosition)
    fakeUi.mouse.press(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT)
    assertSingleTouchEvent(MotionEventMessage.ACTION_DOWN, singleDown.x, singleDown.y)
    rotateDisplay("android.device.rotate.right", 1)
    val singleUp = deviceCoordinates(mousePosition)
    fakeUi.mouse.release()
    assertSingleTouchEvent(MotionEventMessage.ACTION_UP, singleUp.x, singleUp.y)

    // 4. Rotation while a custom pivot is preserved with the pointer outside invalidates the preserved pivot.
    mousePosition.moveTo(20, 50)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_ENTER, MotionEventMessage.ACTION_HOVER_MOVE)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(2, 5)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT)
    rotateDisplay("android.device.rotate.right", 0)
    fakeUi.layoutAndDispatchEvents()
    mousePosition.moveTo(20, 40)
    fakeUi.mouse.press(mousePosition)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, 428, 941, 651, 1398)
    fakeUi.mouse.release()
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, 428, 941, 651, 1398)
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)
  }

  @Test
  fun testMultiTouchCustomPivotDisplayResize() {
    device = agentRule.connectDevice("Pixel Fold", 33, Dimension(2208, 1840), foldedSize = Dimension(1080, 2092))
    createDeviceView(200, 200, retinaMode = true)
    waitForFrame()
    assertThat(view.deviceDisplaySize).isEqualTo(Dimension(2208, 1840))

    val mousePosition = Point(100, 100)
    mockMouseInfo(mousePosition)
    fakeUi.keyboard.setFocus(view)
    fakeUi.mouse.moveTo(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_ENTER, MotionEventMessage.ACTION_HOVER_MOVE)

    val unfoldedPivot = deviceCoordinates(mousePosition)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(135, 100)
    val unfoldedTouch = deviceCoordinates(mousePosition)
    val unfoldedMirrorX = (unfoldedPivot.x * 2 - unfoldedTouch.x).coerceIn(0, 2207)
    val unfoldedMirrorY = (unfoldedPivot.y * 2 - unfoldedTouch.y).coerceIn(0, 1839)
    assertThat(unfoldedTouch.x).isGreaterThan(1079)
    assertThat(unfoldedMirrorX).isLessThan(1079)

    fakeUi.mouse.press(mousePosition)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, unfoldedTouch.x, unfoldedTouch.y, unfoldedMirrorX, unfoldedMirrorY)

    // Folding shrinks displaySize to 1080x2092: pointer 0 clamps to 1079 while pointer 1 preserves its distinct X, and Shift stays
    // suppressed.
    view.deviceController!!.sendControlMessage(RequestDeviceStateMessage(0))
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(RequestDeviceStateMessage(0))
    waitForCondition(2.seconds) {
      fakeUi.render()
      view.deviceDisplaySize == Dimension(1080, 2092)
    }
    assertMultiTouchEvent(
      MotionEventMessage.ACTION_UP,
      1079,
      unfoldedTouch.y.coerceIn(0, 2091),
      unfoldedMirrorX,
      unfoldedMirrorY.coerceIn(0, 2091),
      waitForFrame = false,
    )
    fakeUi.mouse.release()
    UIUtil.dispatchAllInvocationEvents()

    mousePosition.moveTo(110, 100)
    val foldedTouch = deviceCoordinates(mousePosition)
    fakeUi.mouse.press(mousePosition)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, foldedTouch.x, foldedTouch.y, 1079 - foldedTouch.x, 2091 - foldedTouch.y)
    fakeUi.mouse.release()
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, foldedTouch.x, foldedTouch.y, 1079 - foldedTouch.x, 2091 - foldedTouch.y)
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)
  }

  @Test
  fun testMultiTouchCustomPivotFractionalScaleEdge() {
    hiDpiRule.setJreHiDpi(true)
    hiDpiRule.setSysScale(1.5f)
    createDeviceView(202, 150)
    waitForFrame()
    val displayRect = checkNotNull(view.projectionRectangle)
    assertThat((displayRect.x + displayRect.width) % 3).isEqualTo(2)

    val edgeX = ((displayRect.x + displayRect.width) - 2) * 2 / 3 + 1
    val centerY = (displayRect.centerY / 1.5).roundToInt()
    val edgePoint = Point(edgeX, centerY)
    assertThat(displayRect.contains(edgePoint.x * 1.5, edgePoint.y * 1.5)).isTrue()
    assertThat(displayRect.contains(edgePoint.scaled(1.5))).isFalse()

    val mousePosition = Point(edgePoint)
    mockMouseInfo(mousePosition)
    fakeUi.keyboard.setFocus(view)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.mouse.moveTo(mousePosition)
    fakeUi.keyboard.press(VK_SHIFT)
    mousePosition.moveTo(edgeX - 15, centerY + 15)
    val inwardTouch = deviceCoordinates(mousePosition)
    assertAppearance("MultiTouchCustomPivotEdge")

    // Pressing at (edgeX - 15, centerY + 15) reflects Finger 1 past the right edge (x > 1079), so no multi-touch event is emitted.
    fakeUi.mouse.press(mousePosition)
    fakeUi.mouse.release()
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)

    fakeUi.mouse.press(mousePosition)
    assertSingleTouchEvent(MotionEventMessage.ACTION_DOWN, inwardTouch.x, inwardTouch.y)
    fakeUi.mouse.release()
    assertMotionActions(MotionEventMessage.ACTION_UP)
  }

  @Test
  fun testMultiTouchParallelSwipe() {
    StudioFlags.RUNNING_DEVICES_CONTEXT_MENU.overrideForTest(true, testRootDisposable)
    createDeviceView(50, 100, retinaMode = true)
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(4, 0, 92, 200))

    val mousePosition = Point(25, 40)
    mockMouseInfo(mousePosition)
    focusManager.focusOwner = view
    fakeUi.keyboard.setFocus(view)
    fakeUi.mouse.moveTo(mousePosition)
    val startDevice = deviceCoordinates(mousePosition)
    assertSingleTouchEvent(MotionEventMessage.ACTION_HOVER_ENTER, startDevice.x, startDevice.y, isMouse = true)
    assertSingleTouchEvent(MotionEventMessage.ACTION_HOVER_MOVE, startDevice.x, startDevice.y, isMouse = true)

    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.layoutAndDispatchEvents()
    val pinchPreview = renderAndScaleDown()

    // 1. Ctrl+Right-Click (even with Linux/macOS isPopupTrigger=true on press) starts parallel swipe without opening context menu.
    val now = System.currentTimeMillis()
    val startViewPoint = SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        1,
        true,
        MouseEvent.BUTTON3,
      )
    )
    assertThat(actionPopupMenuRule.popup?.isVisible).isNotEqualTo(true)
    assertMotionActions(MotionEventMessage.ACTION_HOVER_EXIT)
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, startDevice.x + 108, startDevice.y, startDevice.x - 108, startDevice.y)
    assertAppearance("MultiTouchParallelSwipe1")

    // Drag vertically: both fingers move in parallel keeping +/- 10% horizontal offset.
    mousePosition.setLocation(25, 70)
    val endDevice = deviceCoordinates(mousePosition)
    val endViewPoint = SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_DRAGGED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        endViewPoint.x,
        endViewPoint.y,
        0,
        false,
        MouseEvent.NOBUTTON,
      )
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_MOVE, endDevice.x + 108, endDevice.y, endDevice.x - 108, endDevice.y)

    // Drag within 10% of left edge: second finger leaves display, terminating the swipe at boundary; dragging back inside resumes it.
    mousePosition.setLocation(3, 70)
    val leftEdgeDevice = deviceCoordinates(mousePosition)
    val leftEdgeViewPoint = SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_DRAGGED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        leftEdgeViewPoint.x,
        leftEdgeViewPoint.y,
        0,
        false,
        MouseEvent.NOBUTTON,
      )
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_MOVE, leftEdgeDevice.x + 108, leftEdgeDevice.y, 0, leftEdgeDevice.y)
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, leftEdgeDevice.x + 108, leftEdgeDevice.y, 0, leftEdgeDevice.y)

    mousePosition.setLocation(25, 40)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_DRAGGED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        0,
        false,
        MouseEvent.NOBUTTON,
      )
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, startDevice.x + 108, startDevice.y, startDevice.x - 108, startDevice.y)

    // Drag within 10% of right edge: first finger leaves display, terminating the swipe; dragging back inside resumes it.
    mousePosition.setLocation(46, 70)
    val rightEdgeDevice = deviceCoordinates(mousePosition)
    val rightEdgeViewPoint = SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_DRAGGED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        rightEdgeViewPoint.x,
        rightEdgeViewPoint.y,
        0,
        false,
        MouseEvent.NOBUTTON,
      )
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_MOVE, 1079, rightEdgeDevice.y, rightEdgeDevice.x - 108, rightEdgeDevice.y)
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, 1079, rightEdgeDevice.y, rightEdgeDevice.x - 108, rightEdgeDevice.y)

    mousePosition.setLocation(25, 40)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_DRAGGED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        0,
        false,
        MouseEvent.NOBUTTON,
      )
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, startDevice.x + 108, startDevice.y, startDevice.x - 108, startDevice.y)

    // Release Right-Click (with Windows-style isPopupTrigger=true on release): emits 2-finger ACTION_UP, no popup, restores pinch preview.
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_RELEASED,
        now,
        CTRL_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        1,
        true,
        MouseEvent.BUTTON3,
      )
    )
    assertThat(actionPopupMenuRule.popup?.isVisible).isNotEqualTo(true)
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, startDevice.x + 108, startDevice.y, startDevice.x - 108, startDevice.y)
    ImageDiffUtil.assertImageSimilar("PinchPreviewRestoredAfterParallelSwipe", pinchPreview, renderAndScaleDown(), 0.0)

    // 2. Releasing Ctrl mid-swipe terminates both fingers cleanly and suppresses subsequent BUTTON3 drag and Windows release popup.
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        1,
        false,
        MouseEvent.BUTTON3,
      )
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, startDevice.x + 108, startDevice.y, startDevice.x - 108, startDevice.y)
    fakeUi.keyboard.release(VK_CONTROL)
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, startDevice.x + 108, startDevice.y, startDevice.x - 108, startDevice.y)

    // Subsequent drag and release of BUTTON3 without Ctrl must not emit mouse events or open context menu.
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_DRAGGED, now, BUTTON3_DOWN_MASK, endViewPoint.x, endViewPoint.y, 0, false, MouseEvent.NOBUTTON)
    )
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, 0, endViewPoint.x, endViewPoint.y, 1, true, MouseEvent.BUTTON3))
    assertThat(actionPopupMenuRule.popup?.isVisible).isNotEqualTo(true)
    assertThat(runCatching { agent.getNextControlMessage(0.1.seconds) }.isFailure).isTrue()

    // 3. Lost BUTTON3 release after early termination does not suppress a subsequent plain right-click popup on Windows.
    fakeUi.keyboard.press(VK_CONTROL)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        1,
        false,
        MouseEvent.BUTTON3,
      )
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, startDevice.x + 108, startDevice.y, startDevice.x - 108, startDevice.y)
    fakeUi.keyboard.release(VK_CONTROL)
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, startDevice.x + 108, startDevice.y, startDevice.x - 108, startDevice.y)
    // Simulate plain right-click without Ctrl after missed release.
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_PRESSED, now, BUTTON3_DOWN_MASK, startViewPoint.x, startViewPoint.y, 1, false, MouseEvent.BUTTON3)
    )
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(startDevice.x, startDevice.y, 0)),
          MotionEventMessage.ACTION_DOWN,
          2,
          2,
          0,
          false,
        )
      )
    view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, 0, startViewPoint.x, startViewPoint.y, 1, true, MouseEvent.BUTTON3))
    assertThat(actionPopupMenuRule.popup?.isVisible).isTrue()
    actionPopupMenuRule.popup?.isVisible = false
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(startDevice.x, startDevice.y, 0)),
          MotionEventMessage.ACTION_UP,
          0,
          2,
          0,
          false,
        )
      )

    // 4. Chorded Ctrl+Right-Click during an active BUTTON1 pinch suppresses context menu on both press and release (Windows/Linux/macOS).
    fakeUi.keyboard.press(VK_CONTROL)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        CTRL_DOWN_MASK or BUTTON1_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        1,
        false,
        MouseEvent.BUTTON1,
      )
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, startDevice.x, startDevice.y, 1079 - startDevice.x, 2339 - startDevice.y)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        CTRL_DOWN_MASK or BUTTON1_DOWN_MASK or BUTTON3_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        1,
        true,
        MouseEvent.BUTTON3,
      )
    )
    assertThat(actionPopupMenuRule.popup?.isVisible).isNotEqualTo(true)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_RELEASED,
        now,
        CTRL_DOWN_MASK or BUTTON1_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        1,
        true,
        MouseEvent.BUTTON3,
      )
    )
    assertThat(actionPopupMenuRule.popup?.isVisible).isNotEqualTo(true)
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, CTRL_DOWN_MASK, startViewPoint.x, startViewPoint.y, 1, false, MouseEvent.BUTTON1)
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, startDevice.x, startDevice.y, 1079 - startDevice.x, 2339 - startDevice.y)

    // 5. Parallel swipe is disabled when rightClicksAreSentToDevice is true.
    view.rightClicksAreSentToDevice = true
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        startViewPoint.x,
        startViewPoint.y,
        1,
        true,
        MouseEvent.BUTTON3,
      )
    )
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, CTRL_DOWN_MASK, startViewPoint.x, startViewPoint.y, 1, false, MouseEvent.BUTTON3)
    )
    assertThat(runCatching { agent.getNextControlMessage(0.1.seconds) }.isFailure).isTrue()
    view.rightClicksAreSentToDevice = false

    // 6. Ctrl+Right-Click outside display opens context menu and does not start swipe.
    val outViewPoint = SwingUtilities.convertPoint(fakeUi.root, Point(0, 70), view)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        outViewPoint.x,
        outViewPoint.y,
        1,
        true,
        MouseEvent.BUTTON3,
      )
    )
    assertThat(actionPopupMenuRule.popup?.isVisible).isTrue()
    actionPopupMenuRule.popup?.isVisible = false
    fakeUi.keyboard.release(VK_CONTROL)

    // 7. Rotated 90° CCW: visual horizontal offset maps to +/- 10% of device height (234 px) along device Y.
    rotateDisplay("android.device.rotate.left", 1)
    fakeUi.layoutAndDispatchEvents()
    assertThat(view.displayOrientationQuadrants).isEqualTo(1)
    mousePosition.setLocation(25, 50)
    val rotDevice = deviceCoordinates(mousePosition)
    val rotViewPoint = SwingUtilities.convertPoint(fakeUi.root, mousePosition, view)
    fakeUi.keyboard.press(VK_CONTROL)
    view.dispatchEvent(
      MouseEvent(
        view,
        MouseEvent.MOUSE_PRESSED,
        now,
        CTRL_DOWN_MASK or BUTTON3_DOWN_MASK,
        rotViewPoint.x,
        rotViewPoint.y,
        1,
        true,
        MouseEvent.BUTTON3,
      )
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_DOWN, rotDevice.x, rotDevice.y + 234, rotDevice.x, rotDevice.y - 234)
    view.dispatchEvent(
      MouseEvent(view, MouseEvent.MOUSE_RELEASED, now, CTRL_DOWN_MASK, rotViewPoint.x, rotViewPoint.y, 1, false, MouseEvent.BUTTON3)
    )
    assertMultiTouchEvent(MotionEventMessage.ACTION_UP, rotDevice.x, rotDevice.y + 234, rotDevice.x, rotDevice.y - 234)
    fakeUi.keyboard.release(VK_CONTROL)
  }

  @Test
  fun testKeyboardInput() {
    createDeviceView(150, 250, retinaMode = true)
    waitForFrame()

    // Check keyboard input.
    fakeUi.keyboard.setFocus(view)
    for (c in ' '..'~') {
      fakeUi.keyboard.type(c.code)
      assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(TextInputMessage(c.toString()))
    }

    val trivialKeyStrokeCases =
      mapOf(
        VK_ENTER to AKEYCODE_ENTER,
        VK_TAB to AKEYCODE_TAB,
        VK_ESCAPE to AKEYCODE_ESCAPE,
        VK_BACK_SPACE to AKEYCODE_DEL,
        VK_DELETE to if (SystemInfo.isMac) AKEYCODE_DEL else AKEYCODE_FORWARD_DEL,
        VK_LEFT to AKEYCODE_DPAD_LEFT,
        VK_KP_LEFT to AKEYCODE_DPAD_LEFT,
        VK_RIGHT to AKEYCODE_DPAD_RIGHT,
        VK_KP_RIGHT to AKEYCODE_DPAD_RIGHT,
        VK_DOWN to AKEYCODE_DPAD_DOWN,
        VK_KP_DOWN to AKEYCODE_DPAD_DOWN,
        VK_UP to AKEYCODE_DPAD_UP,
        VK_KP_UP to AKEYCODE_DPAD_UP,
        VK_HOME to AKEYCODE_MOVE_HOME,
        VK_END to AKEYCODE_MOVE_END,
        VK_PAGE_DOWN to AKEYCODE_PAGE_DOWN,
        VK_PAGE_UP to AKEYCODE_PAGE_UP,
      )
    for ((hostKeyStroke, androidKeyCode) in trivialKeyStrokeCases) {
      fakeUi.keyboard.pressAndRelease(hostKeyStroke)
      assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_DOWN_AND_UP, androidKeyCode, 0))
    }

    val action = ACTION_CUT
    val keyStrokeCases =
      listOf(
        Triple(getKeyStroke(action), AKEYCODE_CUT, 0),
        Triple(getKeyStroke(ACTION_COPY), AKEYCODE_COPY, 0),
        Triple(getKeyStroke(ACTION_PASTE), AKEYCODE_PASTE, 0),
        Triple(getKeyStroke(ACTION_SELECT_ALL), AKEYCODE_A, AMETA_CTRL_ON),
        Triple(getKeyStroke(ACTION_EDITOR_MOVE_CARET_LEFT_WITH_SELECTION), AKEYCODE_DPAD_LEFT, AMETA_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_MOVE_CARET_RIGHT_WITH_SELECTION), AKEYCODE_DPAD_RIGHT, AMETA_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_MOVE_CARET_DOWN_WITH_SELECTION), AKEYCODE_DPAD_DOWN, AMETA_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_MOVE_CARET_UP_WITH_SELECTION), AKEYCODE_DPAD_UP, AMETA_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_PREVIOUS_WORD), AKEYCODE_DPAD_LEFT, AMETA_CTRL_ON),
        Triple(getKeyStroke(ACTION_EDITOR_NEXT_WORD), AKEYCODE_DPAD_RIGHT, AMETA_CTRL_ON),
        Triple(getKeyStroke(ACTION_EDITOR_PREVIOUS_WORD_WITH_SELECTION), AKEYCODE_DPAD_LEFT, AMETA_CTRL_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_NEXT_WORD_WITH_SELECTION), AKEYCODE_DPAD_RIGHT, AMETA_CTRL_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_MOVE_LINE_START_WITH_SELECTION), AKEYCODE_MOVE_HOME, AMETA_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_MOVE_LINE_END_WITH_SELECTION), AKEYCODE_MOVE_END, AMETA_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_MOVE_CARET_PAGE_DOWN_WITH_SELECTION), AKEYCODE_PAGE_DOWN, AMETA_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_MOVE_CARET_PAGE_UP_WITH_SELECTION), AKEYCODE_PAGE_UP, AMETA_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_TEXT_START), AKEYCODE_MOVE_HOME, AMETA_CTRL_ON),
        Triple(getKeyStroke(ACTION_EDITOR_TEXT_END), AKEYCODE_MOVE_END, AMETA_CTRL_ON),
        Triple(getKeyStroke(ACTION_EDITOR_TEXT_START_WITH_SELECTION), AKEYCODE_MOVE_HOME, AMETA_CTRL_SHIFT_ON),
        Triple(getKeyStroke(ACTION_EDITOR_TEXT_END_WITH_SELECTION), AKEYCODE_MOVE_END, AMETA_CTRL_SHIFT_ON),
        Triple(getKeyStroke(ACTION_UNDO), AKEYCODE_Z, AMETA_CTRL_ON),
        Triple(getKeyStroke(ACTION_REDO), AKEYCODE_Z, AMETA_CTRL_SHIFT_ON),
      )
    for ((hostKeyStroke, androidKeyCode, androidMetaState) in keyStrokeCases) {
      fakeUi.keyboard.hit(hostKeyStroke)
      when (androidMetaState) {
        AMETA_SHIFT_ON -> {
          assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_DOWN, AKEYCODE_SHIFT_LEFT, AMETA_SHIFT_ON))
        }
        AMETA_CTRL_ON -> {
          assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_DOWN, AKEYCODE_CTRL_LEFT, AMETA_CTRL_ON))
        }
        AMETA_CTRL_SHIFT_ON -> {
          assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_DOWN, AKEYCODE_SHIFT_LEFT, AMETA_SHIFT_ON))
          assertThat(agent.getNextControlMessage(2.seconds))
            .isEqualTo(KeyEventMessage(ACTION_DOWN, AKEYCODE_CTRL_LEFT, AMETA_CTRL_SHIFT_ON))
        }
        else -> {}
      }

      assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_DOWN_AND_UP, androidKeyCode, androidMetaState))

      when (androidMetaState) {
        AMETA_SHIFT_ON -> {
          assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_UP, AKEYCODE_SHIFT_LEFT, 0))
        }
        AMETA_CTRL_ON -> {
          assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_UP, AKEYCODE_CTRL_LEFT, 0))
        }
        AMETA_CTRL_SHIFT_ON -> {
          assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_UP, AKEYCODE_CTRL_LEFT, AMETA_SHIFT_ON))
          assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_UP, AKEYCODE_SHIFT_LEFT, 0))
        }
        else -> {}
      }
    }

    focusManager = spy(focusManager)
    replaceKeyboardFocusManager(focusManager, testRootDisposable)
    focusManager.focusOwner = view
    focusManager.processKeyEvent(view, KeyEvent(view, KEY_PRESSED, System.currentTimeMillis(), SHIFT_DOWN_MASK, VK_TAB, VK_TAB.toChar()))
    verify(focusManager, atLeast(1)).focusNextComponent(eq(view))
  }

  @Test
  fun testInputMethodInput() {
    createDeviceView(150, 250, retinaMode = true)
    waitForFrame()

    assertThat(view.inputMethodRequests).isNotNull()

    fakeUi.keyboard.setFocus(view)

    // Fully committed text
    val textString1 = "committed text"
    val attributedString1 = AttributedString(textString1)
    val event1 =
      InputMethodEvent(view, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, attributedString1.iterator, textString1.length, null, null)
    view.dispatchEvent(event1)
    assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(TextInputMessage(textString1))

    // Partially committed text (e.g. during composition)
    val textString2 = "committed partcomposed part"
    val attributedString2 = AttributedString(textString2)
    val event2 = InputMethodEvent(view, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, attributedString2.iterator, 14, null, null)
    view.dispatchEvent(event2)
    assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(TextInputMessage("committed part"))
  }

  @Test
  fun testZoom() {
    createDeviceView(100, 200, retinaMode = true)
    waitForFrame()

    // Check zoom.
    assertThat(view.scale).isWithin(1e-4).of(fakeUi.screenScalingFactor * fakeUi.root.height / device.displaySize.height)
    assertThat(view.canZoom(ZoomType.IN)).isTrue()
    assertThat(view.canZoom(ZoomType.OUT)).isFalse()
    assertThat(view.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(view.canZoom(ZoomType.FIT)).isFalse()

    view.zoom(ZoomType.IN)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(view.displayId, Dimension(270, 586)))
    assertThat(view.canZoom(ZoomType.IN)).isTrue()
    assertThat(view.canZoom(ZoomType.OUT)).isTrue()
    assertThat(view.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(view.canZoom(ZoomType.FIT)).isTrue()

    view.zoom(ZoomType.ACTUAL)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(view.displayId, device.displaySize))
    assertThat(view.canZoom(ZoomType.IN)).isTrue()
    assertThat(view.canZoom(ZoomType.OUT)).isTrue()
    assertThat(view.canZoom(ZoomType.ACTUAL)).isFalse()
    assertThat(view.canZoom(ZoomType.FIT)).isTrue()
    val image = ImageUtils.scale(fakeUi.render(view), 0.125)
    goldenImageRule.assertImageSimilar("Zoom1", image, 0.0)

    view.zoom(ZoomType.OUT)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(SetMaxVideoResolutionMessage(view.displayId, Dimension(device.displaySize.width / 2, device.displaySize.height / 2)))
    assertThat(view.canZoom(ZoomType.IN)).isTrue()
    assertThat(view.canZoom(ZoomType.OUT)).isTrue()
    assertThat(view.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(view.canZoom(ZoomType.FIT)).isTrue()

    view.zoom(ZoomType.FIT)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(view.displayId, Dimension(200, 400)))
    assertThat(view.canZoom(ZoomType.IN)).isTrue()
    assertThat(view.canZoom(ZoomType.OUT)).isFalse()
    assertThat(view.canZoom(ZoomType.ACTUAL)).isTrue()
    assertThat(view.canZoom(ZoomType.FIT)).isFalse()

    // Check clockwise rotation in zoomed-in state.
    for (i in 0 until 4) {
      view.zoom(ZoomType.IN)
      fakeUi.layoutAndDispatchEvents()
      val expected =
        when {
          view.displayOrientationQuadrants % 2 == 0 -> SetMaxVideoResolutionMessage(view.displayId, Dimension(270, 586))
          SystemInfo.isMac && !isRunningInBazelTest() -> SetMaxVideoResolutionMessage(view.displayId, Dimension(294, 372))
          else -> SetMaxVideoResolutionMessage(view.displayId, Dimension(294, 380))
        }
      assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(expected)
      executeAction("android.device.rotate.right", view, project)
      assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage(3 - i))
      fakeUi.layoutAndDispatchEvents()
      assertThat(view.canZoom(ZoomType.OUT)).isFalse() // zoom-in mode cancelled by the rotation.
      assertThat(view.canZoom(ZoomType.FIT)).isFalse()
      assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetMaxVideoResolutionMessage(view.displayId, Dimension(200, 400)))
    }
  }

  @Test
  fun testClipboardSynchronization() {
    createDeviceView(100, 200, retinaMode = true)
    waitForFrame()
    assertThat(extractAgentFlags(agent.commandLine!!) and CLIPBOARD_SYNC_GENERATION).isEqualTo(CLIPBOARD_SYNC_GENERATION)

    val settings = DeviceMirroringSettings.getInstance()
    val receivedHostClips = mutableListOf<String>()
    CopyPasteManager.getInstance()
      .addContentChangedListener(
        { _, newTransferable ->
          if (newTransferable?.isDataFlavorSupported(DataFlavor.stringFlavor) == true) {
            (newTransferable.getTransferData(DataFlavor.stringFlavor) as? String)?.let(receivedHostClips::add)
          }
        },
        testRootDisposable,
      )
    settings.synchronizeClipboard = true
    assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(StartClipboardSyncMessage(settings.maxSyncedClipboardLength, "", 1))
    CopyPasteManager.getInstance().setContents(StringSelection("host clipboard"))
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(StartClipboardSyncMessage(settings.maxSyncedClipboardLength, "host clipboard", 2))
    agent.sendClipboardChanged("stale before update", 1)
    agent.clipboard = "device clipboard"
    waitForCondition(2.seconds) { ClipboardSynchronizer.getInstance().getData(DataFlavor.stringFlavor) == "device clipboard" }
    settings.synchronizeClipboard = false
    assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(StopClipboardSyncMessage.instance)

    // Re-enabling advances the generation across synchronizer instances so stale notifications from the prior session are ignored.
    settings.synchronizeClipboard = true
    assertThat(agent.getNextControlMessage(2.seconds))
      .isEqualTo(StartClipboardSyncMessage(settings.maxSyncedClipboardLength, "device clipboard", 3))
    agent.sendClipboardChanged("stale from old session", 2)
    agent.clipboard = "after toggle"
    waitForCondition(2.seconds) { ClipboardSynchronizer.getInstance().getData(DataFlavor.stringFlavor) == "after toggle" }
    assertThat(receivedHostClips).doesNotContain("stale before update")
    assertThat(receivedHostClips).doesNotContain("stale from old session")
    settings.synchronizeClipboard = false
    assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(StopClipboardSyncMessage.instance)
  }

  @Test
  fun testBitRateReduction() {
    createDeviceView(500, 1000)
    waitForFrame()

    agent.bitRate = 2000000
    runBlocking { agent.renderDisplay(PRIMARY_DISPLAY_ID, 1) }
    waitForFrame()
    assertThat(BitRateManager.getInstance().toXmlString())
      .isEqualTo(
        "<BitRateManager>\n" +
          "  <option name=\"bitRateTrackers\">\n" +
          "    <map>\n" +
          "      <entry key=\"Google|Pixel 5|arm64-v8a|32\">\n" +
          "        <value>\n" +
          "          <BitRateTracker>\n" +
          "            <candidates>\n" +
          "              <CandidateBitRate>\n" +
          "                <option name=\"bitRate\" value=\"2000000\" />\n" +
          "                <option name=\"score\" value=\"334\" />\n" +
          "              </CandidateBitRate>\n" +
          "            </candidates>\n" +
          "          </BitRateTracker>\n" +
          "        </value>\n" +
          "      </entry>\n" +
          "    </map>\n" +
          "  </option>\n" +
          "</BitRateManager>"
      )

    ::BIT_RATE_STABILITY_FRAME_COUNT.override(3, testRootDisposable) // Replace with a smaller value to speed up test.
    agent.bitRate = 5000000
    for (i in 0 until BIT_RATE_STABILITY_FRAME_COUNT) {
      runBlocking { agent.renderDisplay(PRIMARY_DISPLAY_ID, 1) }
      waitForFrame()
    }
    assertThat(BitRateManager.getInstance().toXmlString())
      .isEqualTo(
        "<BitRateManager>\n" +
          "  <option name=\"bitRateTrackers\">\n" +
          "    <map>\n" +
          "      <entry key=\"Google|Pixel 5|arm64-v8a|32\">\n" +
          "        <value>\n" +
          "          <BitRateTracker>\n" +
          "            <candidates>\n" +
          "              <CandidateBitRate>\n" +
          "                <option name=\"bitRate\" value=\"2000000\" />\n" +
          "                <option name=\"score\" value=\"318\" />\n" +
          "              </CandidateBitRate>\n" +
          "            </candidates>\n" +
          "          </BitRateTracker>\n" +
          "        </value>\n" +
          "      </entry>\n" +
          "    </map>\n" +
          "  </option>\n" +
          "</BitRateManager>"
      )
  }

  @Test
  fun testAgentCrashAndReconnect() {
    createDeviceView(500, 1000)
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(20, 2, 460, 996))
    assertThat(view.displayOrientationQuadrants).isEqualTo(0)

    // Simulate crash of the screen sharing agent.
    runBlocking {
      agent.writeToStderr("Crash is near\n")
      agent.writeToStderr("Kaput\n")
      agent.crash()
    }
    val errorMessage = fakeUi.getComponent<JEditorPane>()
    waitForCondition(2.seconds) { fakeUi.isShowing(errorMessage) }
    assertThat(extractText(errorMessage.text)).isEqualTo("Lost connection to the device. See log for details.")
    var mirroringSessions = usageTrackerRule.deviceMirroringSessions()
    assertThat(mirroringSessions.size).isEqualTo(1)
    var mirroringSessionPattern =
      Regex(
        "kind: DEVICE_MIRRORING_SESSION\n" +
          "studio_session_id: \".+\"\n" +
          "product_details \\{\n" +
          "\\s*version: \".*\"\n" +
          "}\n" +
          "device_info \\{\n" +
          "\\s*anonymized_serial_number: \"\\w+\"\n" +
          "\\s*build_tags: \"\"\n" +
          "\\s*build_type: \"\"\n" +
          "\\s*build_version_release: \"Sweet dessert\"\n" +
          "\\s*cpu_abi: ARM64_V8A_ABI\n" +
          "\\s*manufacturer: \"Google\"\n" +
          "\\s*model: \"Pixel 5\"\n" +
          "\\s*device_type: LOCAL_PHYSICAL\n" +
          "\\s*build_api_level_full: \"32\"\n" +
          "\\s*mdns_connection_type: MDNS_NONE\n" +
          "\\s*device_provisioner_id: \"FakeDevicePlugin\"\n" +
          "\\s*connection_id: \"fakeConnectionId\"\n" +
          "}\n" +
          "ide_brand: ANDROID_STUDIO\n" +
          "idea_is_internal: \\w+\n" +
          "device_mirroring_session \\{\n" +
          "\\s*device_kind: PHYSICAL\n" +
          "\\s*duration_sec: \\d+\n" +
          "\\s*agent_push_time_millis: \\d+\n" +
          "\\s*first_frame_delay_millis: \\d+\n" +
          "}\n"
      )
    assertThat(mirroringSessionPattern.matches(mirroringSessions[0].toString())).isTrue()

    var agentTerminations = usageTrackerRule.agentTerminationEvents()
    assertThat(agentTerminations.size).isEqualTo(1)
    val agentTerminationPattern =
      Regex(
        "kind: DEVICE_MIRRORING_ABNORMAL_AGENT_TERMINATION\n" +
          "studio_session_id: \".+\"\n" +
          "product_details \\{\n" +
          "\\s*version: \".*\"\n" +
          "}\n" +
          "device_info \\{\n" +
          "\\s*anonymized_serial_number: \"\\w+\"\n" +
          "\\s*build_tags: \"\"\n" +
          "\\s*build_type: \"\"\n" +
          "\\s*build_version_release: \"Sweet dessert\"\n" +
          "\\s*cpu_abi: ARM64_V8A_ABI\n" +
          "\\s*manufacturer: \"Google\"\n" +
          "\\s*model: \"Pixel 5\"\n" +
          "\\s*device_type: LOCAL_PHYSICAL\n" +
          "\\s*build_api_level_full: \"32\"\n" +
          "\\s*mdns_connection_type: MDNS_NONE\n" +
          "\\s*device_provisioner_id: \"FakeDevicePlugin\"\n" +
          "\\s*connection_id: \"fakeConnectionId\"\n" +
          "}\n" +
          "ide_brand: ANDROID_STUDIO\n" +
          "idea_is_internal: \\w+\n" +
          "device_mirroring_abnormal_agent_termination \\{\n" +
          "\\s*exit_code: 139\n" +
          "\\s*run_duration_millis: \\d+\n" +
          "}\n"
      )
    assertThat(agentTerminationPattern.matches(agentTerminations[0].toString())).isTrue()
    var crashReports = crashReporterRule.reports
    assertThat(crashReports.size).isEqualTo(1)
    val crashReportPattern1 =
      Regex("\\{exitCode=\"139\", runDurationMillis=\"\\d+\", agentMessages=\"Crash is near\nKaput\", device=\"Pixel 5 API 32\"}")
    assertThat(crashReportPattern1.matches(crashReports[0].toPartMap().toString())).isTrue()
    waitForCondition(2.seconds) { AgentLogSaver.logFile.exists() && AgentLogSaver.logFile.fileSize() > 0 }
    assertThat(AgentLogSaver.logFile)
      .hasContents(
        "--------- beginning of crash",
        "06-20 17:54:11.642 14782 14782 F libc: Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR)",
        "",
      )

    fakeUi.layoutAndDispatchEvents()
    val button = fakeUi.getComponent<JButton>()
    assertThat(fakeUi.isShowing(button)).isTrue()
    assertThat(button.text).isEqualTo("Reconnect")

    // Check handling of the agent crash on startup.
    agent.crashOnStart = true
    errorMessage.text = ""
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue() // Let all ongoing activity finish before attempting to reconnect.
    val loggedWarnings = executeCapturingLoggedWarnings {
      fakeUi.clickOn(button)
      waitForCondition(5, SECONDS) { extractText(errorMessage.text).isNotEmpty() }
      for (i in 1 until 3) {
        ConcurrencyUtil.awaitQuiescence(AndroidExecutors.getInstance().workerThreadExecutor as ThreadPoolExecutor, 5, SECONDS)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      }
    }
    assertThat(extractText(errorMessage.text)).isEqualTo("Failed to initialize the device agent. See log for details.")
    assertThat(button.text).isEqualTo("Retry")
    assertThat(loggedWarnings).containsExactly("terminated with code 139", "Failed to initialize the screen sharing agent")

    mirroringSessions = usageTrackerRule.deviceMirroringSessions()
    assertThat(mirroringSessions.size).isEqualTo(2)
    mirroringSessionPattern =
      Regex(
        "kind: DEVICE_MIRRORING_SESSION\n" +
          "studio_session_id: \".+\"\n" +
          "product_details \\{\n" +
          "\\s*version: \".*\"\n" +
          "}\n" +
          "device_info \\{\n" +
          "\\s*anonymized_serial_number: \"\\w+\"\n" +
          "\\s*build_tags: \"\"\n" +
          "\\s*build_type: \"\"\n" +
          "\\s*build_version_release: \"Sweet dessert\"\n" +
          "\\s*cpu_abi: ARM64_V8A_ABI\n" +
          "\\s*manufacturer: \"Google\"\n" +
          "\\s*model: \"Pixel 5\"\n" +
          "\\s*device_type: LOCAL_PHYSICAL\n" +
          "\\s*build_api_level_full: \"32\"\n" +
          "\\s*mdns_connection_type: MDNS_NONE\n" +
          "\\s*device_provisioner_id: \"FakeDevicePlugin\"\n" +
          "\\s*connection_id: \"fakeConnectionId\"\n" +
          "}\n" +
          "ide_brand: ANDROID_STUDIO\n" +
          "idea_is_internal: \\w+\n" +
          "device_mirroring_session \\{\n" +
          "\\s*device_kind: PHYSICAL\n" +
          "\\s*duration_sec: \\d+\n" +
          "\\s*agent_push_time_millis: \\d+\n" +
          "}\n"
      )
    assertThat(mirroringSessionPattern.matches(mirroringSessions[1].toString())).isTrue()

    agentTerminations = usageTrackerRule.agentTerminationEvents()
    assertThat(agentTerminations.size).isEqualTo(2)
    assertThat(agentTerminationPattern.matches(agentTerminations[1].toString())).isTrue()

    crashReports = crashReporterRule.reports
    assertThat(crashReports.size).isEqualTo(2)
    val crashReportPattern2 = Regex("\\{exitCode=\"139\", runDurationMillis=\"\\d+\", agentMessages=\"\", device=\"Pixel 5 API 32\"}")
    assertThat(crashReportPattern2.matches(crashReports[1].toPartMap().toString())).isTrue()

    // Check reconnection.
    agent.crashOnStart = false
    fakeUi.clickOn(button)
    waitForCondition(15, SECONDS) { agent.isRunning }
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(20, 2, 460, 996))
    assertThat(view.displayOrientationQuadrants).isEqualTo(0)
  }

  @Test
  fun testEmptyFrame() {
    createDeviceView(200, 300, retinaMode = true)
    waitForFrame()

    runBlocking { agent.produceEmptyVideoFrame(PRIMARY_DISPLAY_ID) }
    waitForFrame()
    assertAppearance("EmptyFrame")
  }

  @Test
  fun testInvalidFrameRecovery() {
    createDeviceView(200, 300, retinaMode = true)
    waitForFrame()

    val loggedErrors = executeCapturingLoggedWarnings {
      runBlocking { agent.produceInvalidVideoFrame(PRIMARY_DISPLAY_ID) }
      assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(StopVideoStreamMessage(PRIMARY_DISPLAY_ID))
      assertThat(getNextControlMessageAndWaitForFrame(PRIMARY_DISPLAY_ID))
        .isEqualTo(StartVideoStreamMessage(PRIMARY_DISPLAY_ID, Dimension(400, 600)))
    }
    assertThat(loggedErrors).hasSize(1)
    assertThat(loggedErrors.first()).startsWith("Display 0: video packet was rejected by the decoder: ")
  }

  @Test
  fun testMetricsCollection() {
    createDeviceView(200, 300, retinaMode = true)
    waitForFrame()
    Disposer.dispose(view)
    val mirroringSessions = usageTrackerRule.deviceMirroringSessions()
    assertThat(mirroringSessions.size).isEqualTo(1)
    val mirroringSessionPattern =
      Regex(
        "kind: DEVICE_MIRRORING_SESSION\n" +
          "studio_session_id: \".+\"\n" +
          "product_details \\{\n" +
          "\\s*version: \".*\"\n" +
          "}\n" +
          "device_info \\{\n" +
          "\\s*anonymized_serial_number: \"\\w+\"\n" +
          "\\s*build_tags: \"\"\n" +
          "\\s*build_type: \"\"\n" +
          "\\s*build_version_release: \"Sweet dessert\"\n" +
          "\\s*cpu_abi: ARM64_V8A_ABI\n" +
          "\\s*manufacturer: \"Google\"\n" +
          "\\s*model: \"Pixel 5\"\n" +
          "\\s*device_type: LOCAL_PHYSICAL\n" +
          "\\s*build_api_level_full: \"32\"\n" +
          "\\s*mdns_connection_type: MDNS_NONE\n" +
          "\\s*device_provisioner_id: \"FakeDevicePlugin\"\n" +
          "\\s*connection_id: \"fakeConnectionId\"\n" +
          "}\n" +
          "ide_brand: ANDROID_STUDIO\n" +
          "idea_is_internal: \\w+\n" +
          "device_mirroring_session \\{\n" +
          "\\s*device_kind: PHYSICAL\n" +
          "\\s*duration_sec: \\d+\n" +
          "\\s*agent_push_time_millis: \\d+\n" +
          "\\s*first_frame_delay_millis: \\d+\n" +
          "}\n"
      )
    assertThat(mirroringSessionPattern.matches(mirroringSessions[0].toString())).isTrue()
  }

  @Test
  fun testConnectionTimeout() {
    StudioFlags.DEVICE_MIRRORING_CONNECTION_TIMEOUT_MILLIS.overrideForTest(200, testRootDisposable)
    agent.startDelay = 500.milliseconds
    val loggedWarnings = executeCapturingLoggedWarnings {
      createDeviceViewWithoutWaitingForAgent(500, 1000)
      val errorMessage = fakeUi.getComponent<JEditorPane>()
      waitForCondition(2.seconds) { fakeUi.isShowing(errorMessage) }
      assertThat(extractText(errorMessage.text)).isEqualTo("Device agent is not responding")
    }
    assertThat(loggedWarnings).containsExactly("Failed to initialize the screen sharing agent")
  }

  @Test
  fun testDeviceDisconnection() {
    createDeviceView(500, 1000)
    waitForFrame()

    agentRule.disconnectDevice(device)
    waitForCondition(15, SECONDS) { !view.isConnected }
  }

  @Test
  fun testKeysForMnemonicsShouldNotBeConsumed() {
    createDeviceView(500, 1000)
    waitForFrame()

    val altMPressedEvent = KeyEvent(view, KEY_PRESSED, System.currentTimeMillis(), ALT_DOWN_MASK, VK_M, VK_M.toChar())
    focusManager.redispatchEvent(view, altMPressedEvent)
    assertThat(altMPressedEvent.isConsumed).isFalse()

    val altMReleasedEvent = KeyEvent(view, KeyEvent.KEY_RELEASED, System.currentTimeMillis(), ALT_DOWN_MASK, VK_M, VK_M.toChar())
    focusManager.redispatchEvent(view, altMReleasedEvent)
    assertThat(altMReleasedEvent.isConsumed).isFalse()
  }

  @Test
  fun testKeyPreprocessingSkippedWhenHardwareInputEnabled() {
    createDeviceView(250, 500)
    waitForFrame()

    executeAction("android.streaming.hardware.input", view, agentRule.project)

    assertThat(view.skipKeyEventDispatcher(KeyEvent(view, KEY_PRESSED, System.currentTimeMillis(), 0, VK_M, VK_M.toChar()))).isTrue()
  }

  @Test
  fun testKeyPreprocessingNotSkippedForActionTogglingHardwareInput() {
    createDeviceView(250, 500)
    waitForFrame()

    executeAction("android.streaming.hardware.input", view, project)
    val keymapManager = KeymapManager.getInstance()
    keymapManager.activeKeymap.addShortcut("android.streaming.hardware.input", KeyboardShortcut.fromString("control shift J"))

    val event = KeyEvent(view, KEY_PRESSED, System.currentTimeMillis(), SHIFT_DOWN_MASK or CTRL_DOWN_MASK, VK_J, CHAR_UNDEFINED)
    assertThat(view.skipKeyEventDispatcher(event)).isFalse()
  }

  @Test
  fun testCtrlAndAlphabeticalKeysSentWhenHardwareInputEnabled() {
    createDeviceView(250, 500)
    waitForFrame()

    executeAction("android.streaming.hardware.input", view, agentRule.project)
    fakeUi.keyboard.setFocus(view)

    fakeUi.keyboard.press(VK_CONTROL)
    assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_DOWN, AKEYCODE_CTRL_LEFT, AMETA_CTRL_ON))

    fakeUi.keyboard.press(KeyEvent.VK_S)
    assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_DOWN, AKEYCODE_S, AMETA_CTRL_ON))

    fakeUi.keyboard.release(KeyEvent.VK_S)
    assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_UP, AKEYCODE_S, AMETA_CTRL_ON))

    fakeUi.keyboard.release(VK_CONTROL)
    assertThat(agent.getNextControlMessage(2.seconds)).isEqualTo(KeyEventMessage(ACTION_UP, AKEYCODE_CTRL_LEFT, 0))
  }

  @Test
  fun testButtonsDuringHardwareInput() {
    createDeviceView(250, 500)
    waitForFrame()

    executeAction("android.streaming.hardware.input", view, agentRule.project)

    val mousePosition = Point(97, 141)
    fakeUi.mouse.press(mousePosition)
    fakeUi.mouse.release()
    fakeUi.mouse.press(mousePosition.x, mousePosition.y, FakeMouse.Button.RIGHT)
    fakeUi.mouse.release()
    fakeUi.mouse.press(mousePosition.x, mousePosition.y, FakeMouse.Button.MIDDLE)
    fakeUi.mouse.release()

    assertInstanceOf<MotionEventMessage>(agent.getNextControlMessage(2.seconds)).apply {
      assertThat(action).isEqualTo(MotionEventMessage.ACTION_DOWN)
      assertThat(buttonState).isEqualTo(MotionEventMessage.BUTTON_PRIMARY)
      assertThat(actionButton).isEqualTo(MotionEventMessage.BUTTON_PRIMARY)
    }
    assertInstanceOf<MotionEventMessage>(agent.getNextControlMessage(2.seconds)).apply {
      assertThat(action).isEqualTo(MotionEventMessage.ACTION_UP)
      assertThat(buttonState).isEqualTo(0)
      assertThat(actionButton).isEqualTo(MotionEventMessage.BUTTON_PRIMARY)
    }
    assertInstanceOf<MotionEventMessage>(agent.getNextControlMessage(2.seconds)).apply {
      assertThat(action).isEqualTo(MotionEventMessage.ACTION_DOWN)
      assertThat(buttonState).isEqualTo(MotionEventMessage.BUTTON_SECONDARY)
      assertThat(actionButton).isEqualTo(MotionEventMessage.BUTTON_SECONDARY)
    }
    assertInstanceOf<MotionEventMessage>(agent.getNextControlMessage(2.seconds)).apply {
      assertThat(action).isEqualTo(MotionEventMessage.ACTION_UP)
      assertThat(buttonState).isEqualTo(0)
      assertThat(actionButton).isEqualTo(MotionEventMessage.BUTTON_SECONDARY)
    }
    assertInstanceOf<MotionEventMessage>(agent.getNextControlMessage(2.seconds)).apply {
      assertThat(action).isEqualTo(MotionEventMessage.ACTION_DOWN)
      assertThat(buttonState).isEqualTo(MotionEventMessage.BUTTON_TERTIARY)
      assertThat(actionButton).isEqualTo(MotionEventMessage.BUTTON_TERTIARY)
    }
    assertInstanceOf<MotionEventMessage>(agent.getNextControlMessage(2.seconds)).apply {
      assertThat(action).isEqualTo(MotionEventMessage.ACTION_UP)
      assertThat(buttonState).isEqualTo(0)
      assertThat(actionButton).isEqualTo(MotionEventMessage.BUTTON_TERTIARY)
    }
  }

  @Test
  fun testDisableMultiTouchDuringHardwareInput() {
    createDeviceView(50, 100, retinaMode = true)
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(4, 0, 92, 200))

    val mousePosition = Point(30, 30)
    val pointerInfo = mock<PointerInfo>()
    whenever(pointerInfo.location).thenAnswer { Point(mousePosition) }
    val mouseInfoMock = mockStatic<MouseInfo>(testRootDisposable)
    mouseInfoMock.whenever<Any?> { MouseInfo.getPointerInfo() }.thenReturn(pointerInfo)

    // Start multi-touch.
    fakeUi.keyboard.setFocus(view)
    fakeUi.mouse.moveTo(mousePosition)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(663, 707, 0)), MotionEventMessage.ACTION_HOVER_ENTER, 0, 0, 0, true))
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(663, 707, 0)), MotionEventMessage.ACTION_HOVER_MOVE, 0, 0, 0, true))
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.layoutAndDispatchEvents()
    assertAppearance("MultiTouch1")

    // Enable hardware input
    executeAction("android.streaming.hardware.input", view, agentRule.project)

    // Pressing mouse should generate mouse events instead of touch.
    fakeUi.mouse.press(mousePosition)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(663, 707, 0)), MotionEventMessage.ACTION_HOVER_EXIT, 0, 0, 0, true))
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(663, 707, 0)), MotionEventMessage.ACTION_DOWN, 1, 1, 0, true))

    // Check if multitouch indicator is hidden.
    fakeUi.layoutAndDispatchEvents()
    assertAppearance("MultiTouch4")

    // Disable hardware input.
    executeAction("android.streaming.hardware.input", view, agentRule.project, modifiers = CTRL_DOWN_MASK)

    // Check if multitouch indicator is shown again.
    fakeUi.layoutAndDispatchEvents()
    assertAppearance("MultiTouch2")
  }

  @Test
  fun testMetaKeysReleasedWhenHardwareInputDisabled() {
    createDeviceView(50, 100)
    waitForFrame()

    // Enable hardware input.
    executeAction("android.streaming.hardware.input", view, agentRule.project)

    // Press Ctrl.
    focusManager.focusOwner = view
    fakeUi.keyboard.press(VK_CONTROL)

    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(KeyEventMessage(ACTION_DOWN, AKEYCODE_CTRL_LEFT, AMETA_CTRL_ON))

    // Disable hardware input.
    executeAction("android.streaming.hardware.input", view, agentRule.project)

    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(KeyEventMessage(ACTION_UP, AKEYCODE_CTRL_LEFT, 0))
  }

  @Test
  fun testMetaKeysReleasedWhenLostFocusDuringHardwareInput() {
    createDeviceView(50, 100)
    waitForFrame()

    // Enable hardware input.
    executeAction("android.streaming.hardware.input", view, agentRule.project)

    // Press Ctrl.
    focusManager.focusOwner = view
    fakeUi.keyboard.press(VK_CONTROL)

    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(KeyEventMessage(ACTION_DOWN, AKEYCODE_CTRL_LEFT, AMETA_CTRL_ON))

    // Lose focus.
    focusManager.focusOwner = null

    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(KeyEventMessage(ACTION_UP, AKEYCODE_CTRL_LEFT, 0))
  }

  @Test
  fun testXrMouseInput() {
    device = agentRule.connectDevice("XR Headset", 34, Dimension(2560, 2558), deviceType = DeviceType.XR_HEADSET)
    createDeviceView(200, 300, retinaMode = true)
    waitForFrame()

    fakeUi.mouse.moveTo(50, 100)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(643, 642, 0)), MotionEventMessage.ACTION_HOVER_ENTER, 0, 0, 0, true))
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(643, 642, 0)), MotionEventMessage.ACTION_HOVER_MOVE, 0, 0, 0, true))

    fakeUi.mouse.press(50, 100)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(643, 642, 0)), MotionEventMessage.ACTION_HOVER_EXIT, 0, 0, 0, true))
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(643, 642, 0)), MotionEventMessage.ACTION_DOWN, 1, 1, 0, true))

    fakeUi.mouse.dragTo(60, 150)
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(771, 1282, 0)), MotionEventMessage.ACTION_MOVE, 1, 0, 0, true))

    fakeUi.mouse.release()
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(771, 1282, 0)), MotionEventMessage.ACTION_UP, 0, 1, 0, true))
  }

  @Test
  fun testXrZoom() {
    device = agentRule.connectDevice("XR Headset", 34, Dimension(2560, 2558), deviceType = DeviceType.XR_HEADSET)
    createDeviceView(200, 300)
    waitForFrame()
    assertThat(view.isPannable).isFalse()
    view.isPanning = true
    assertThat(view.isPanning).isFalse()

    view.zoom(ZoomType.IN)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(XrTranslationMessage(0F, 0F, -TRANSLATION_STEP_SIZE))
    assertThat(view.isPannable).isFalse()
    view.isPanning = true
    assertThat(view.isPanning).isFalse()
    view.zoom(ZoomType.OUT)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(XrTranslationMessage(0F, 0F, TRANSLATION_STEP_SIZE))
  }

  @Test
  fun testDisplayGlasses() {
    val displayId = 48
    val displaySize = Dimension(480, 480)
    agent.addDisplay(displayId, displaySize, DisplayType.GLASSES_PROJECTION)
    createDeviceView(300, 400, displayId, displaySize, displayType = DisplayType.GLASSES_PROJECTION, retinaMode = true)
    assertThat(getNextControlMessageAndWaitForFrame(displayId)).isEqualTo(StartVideoStreamMessage(displayId, Dimension(600, 694)))
    assertThat(getNextControlMessageAndWaitForFrame(displayId)).isEqualTo(SetMaxVideoResolutionMessage(displayId, Dimension(480, 480)))
    fakeUi.updateToolbarsIfNecessary()
    assertAppearance("DisplayGlasses1", maxPercentDifferent = 0.02)
    assertThat(view.displayRectangle).isEqualTo(Rectangle2D.Double(60.0, 107.0, 480.0, 480.0))

    executeAction("android.streaming.zoom.fit", view, project)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame(displayId)).isEqualTo(SetMaxVideoResolutionMessage(view.displayId, Dimension(240, 370)))
    assertAppearance("DisplayGlasses2", maxPercentDifferent = 0.2) // TODO: Investigate why the image is nondeterministic.
    assertThat(view.displayRectangle).isEqualTo(Rectangle2D.Double(180.0, 227.0, 240.0, 240.0))

    executeAction("android.streaming.zoom.in", view, project)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame(displayId)).isEqualTo(SetMaxVideoResolutionMessage(view.displayId, Dimension(480, 480)))
    assertAppearance("DisplayGlasses3", maxPercentDifferent = 0.2) // TODO: Investigate why the image is nondeterministic.

    executeAction("android.streaming.zoom.out", view, project)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame(displayId)).isEqualTo(SetMaxVideoResolutionMessage(view.displayId, Dimension(240, 370)))

    executeAction("android.streaming.zoom.fit.inner", view, project)
    fakeUi.root.size = Dimension(320, 420)
    fakeUi.layoutAndDispatchEvents()
    assertThat(getNextControlMessageAndWaitForFrame(displayId)).isEqualTo(SetMaxVideoResolutionMessage(view.displayId, Dimension(480, 480)))
    assertAppearance("DisplayGlasses4", maxPercentDifferent = 0.02)

    val displayPanel = fakeUi.getComponent<DeviceDisplayPanel>()
    val glassesInputPanel = fakeUi.getComponent<DeviceGlassesInputPanel>()
    assertThat(glassesInputPanel.parent).isSameAs(displayPanel)

    val keyEventFilter: (ControlMessage) -> Boolean = { it is KeyEventMessage }
    executeAction("android.streaming.glasses.display.button", view, project)
    assertThat(agent.getNextControlMessage(2.seconds, filter = keyEventFilter))
      .isEqualTo(KeyEventMessage(ACTION_DOWN_AND_UP, AKEYCODE_STEM_2, 0, displayId))

    executeAction("android.streaming.glasses.camera.button", view, project)
    assertThat(agent.getNextControlMessage(2.seconds, filter = keyEventFilter))
      .isEqualTo(KeyEventMessage(ACTION_DOWN_AND_UP, AKEYCODE_STEM_1, 0, displayId))

    // Zoom in so scrollbars appear and verify mouse wheel scrolls the viewport both outside and inside Pan mode.
    executeAction("android.streaming.zoom.in", view, project)
    executeAction("android.streaming.zoom.in", view, project)
    fakeUi.layoutAndDispatchEvents()
    assertThat(view.isPannable).isTrue()
    val viewport = view.parent as JViewport
    viewport.viewPosition = Point(0, 0)
    assertThat(viewport.viewPosition).isEqualTo(Point(0, 0))
    fakeUi.mouse.wheel(150, 200, 3)
    waitForCondition(1.seconds) { viewport.viewPosition.y > 0 }

    val posBeforePan = viewport.viewPosition
    view.isPanning = true
    fakeUi.mouse.wheel(150, 200, 3)
    waitForCondition(1.seconds) { viewport.viewPosition.y > posBeforePan.y }

    val posAfterPan = viewport.viewPosition
    view.isPanning = false
    fakeUi.mouse.wheel(150, 200, 3)
    waitForCondition(1.seconds) { viewport.viewPosition.y > posAfterPan.y }
  }

  @Test
  fun testTurnOffDisplayWhileMirroring() {
    DeviceMirroringSettings.getInstance()::turnOffDisplayWhileMirroring.override(true, testRootDisposable)

    // API 32: TURN_OFF_DISPLAY_WHILE_MIRRORING set, no LD_PRELOAD.
    createDeviceView(200, 300)
    assertThat(agent.commandLine).startsWith("CLASSPATH=$DEVICE_PATH_BASE/$SCREEN_SHARING_AGENT_JAR_NAME ")
    assertThat(extractAgentFlags(agent.commandLine!!) and TURN_OFF_DISPLAY_WHILE_MIRRORING).isEqualTo(TURN_OFF_DISPLAY_WHILE_MIRRORING)

    // API 34: TURN_OFF_DISPLAY_WHILE_MIRRORING set, LD_PRELOAD set for libandroid_servers.so and its dependencies.
    device = agentRule.connectDevice("Pixel 8", 34, Dimension(1080, 2400))
    createDeviceView(200, 300)
    assertThat(agent.commandLine)
      .startsWith(
        "LD_PRELOAD=\"/apex/com.android.adbd/lib64/libadb_pairing_server.so " +
          "/apex/com.android.adbd/lib64/libadb_pairing_connection.so " +
          "/apex/com.android.os.statsd/lib64/libstatspull.so " +
          "/apex/com.android.os.statsd/lib64/libstatssocket.so " +
          "/apex/com.android.runtime/lib64/bionic/libdl_android.so " +
          "/apex/com.android.i18n/lib64/libandroidicu.so " +
          "/system/lib64/libandroid_servers.so\" " +
          "CLASSPATH=$DEVICE_PATH_BASE/$SCREEN_SHARING_AGENT_JAR_NAME "
      )
    assertThat(extractAgentFlags(agent.commandLine!!) and TURN_OFF_DISPLAY_WHILE_MIRRORING).isEqualTo(TURN_OFF_DISPLAY_WHILE_MIRRORING)

    // API 35+: TURN_OFF_DISPLAY_WHILE_MIRRORING set, no LD_PRELOAD.
    for (apiLevel in listOf(35, 37)) {
      device = agentRule.connectDevice("Pixel 9", apiLevel, Dimension(1080, 2424))
      createDeviceView(200, 300)
      assertThat(agent.commandLine).startsWith("CLASSPATH=$DEVICE_PATH_BASE/$SCREEN_SHARING_AGENT_JAR_NAME ")
      assertThat(extractAgentFlags(agent.commandLine!!) and TURN_OFF_DISPLAY_WHILE_MIRRORING).isEqualTo(TURN_OFF_DISPLAY_WHILE_MIRRORING)
    }

    // Remote device (even on API 34): neither TURN_OFF_DISPLAY_WHILE_MIRRORING nor LD_PRELOAD should be set.
    device = agentRule.connectDevice("Remote Pixel 8", 34, Dimension(1080, 2400), isRemote = true)
    createDeviceView(200, 300)
    assertThat(agent.commandLine).startsWith("CLASSPATH=$DEVICE_PATH_BASE/$SCREEN_SHARING_AGENT_JAR_NAME ")
    assertThat(extractAgentFlags(agent.commandLine!!) and TURN_OFF_DISPLAY_WHILE_MIRRORING).isEqualTo(0)
  }

  private fun extractAgentFlags(commandLine: String): Int = Regex("--flags=(\\d+)").find(commandLine)?.groupValues?.get(1)?.toInt() ?: 0

  @Test
  fun testErrorNotification() {
    createDeviceView(200, 300, retinaMode = true)
    waitForFrame()
    runBlocking { agent.writeToStderr("NOTIFICATION Notification to be shown to the user\n") }
    waitForCondition(2.seconds) { notificationRule.notifications.isNotEmpty() }
    val notification = notificationRule.notifications[0]
    assertThat(notification.content).isEqualTo("Notification to be shown to the user")
    assertThat(notification.title).isEqualTo("Pixel 5 API 32")
    assertThat(notification.type).isEqualTo(NotificationType.WARNING)
  }

  @Test
  fun testAv01Encoding() {
    checkEncoding("av01")
  }

  @Test
  fun testAvcEncoding() {
    checkEncoding("avc")
  }

  @Test
  fun testHevcEncoding() {
    assumeTrue(!SystemInfo.isLinux) // Bundled FFmpeg on Linux lacks a software HEVC encoder for FakeScreenSharingAgent.
    checkEncoding("hevc")
  }

  @Test
  fun testVp9Encoding() {
    checkEncoding("vp9")
  }

  private fun checkEncoding(codec: String) {
    assumeTrue(OsVideoDecoder.isSupported(codec))
    StudioFlags.DEVICE_MIRRORING_VIDEO_CODEC.overrideForTest(codec, testRootDisposable)
    createDeviceView(100, 90, retinaMode = true)
    assertThat(agent.commandLine)
      .matches(
        "CLASSPATH=$DEVICE_PATH_BASE/$SCREEN_SHARING_AGENT_JAR_NAME app_process" +
          " $DEVICE_PATH_BASE com.android.tools.screensharing.Main" +
          " --socket=screen-sharing-agent-\\d+ --max_size=200,180 --flags=\\d+ --codec=$codec"
      )
    waitForFrame()
    assertThat(view.projectionRectangle).isEqualTo(Rectangle(58, 0, 83, 181))
    assertThat(view.displayOrientationQuadrants).isEqualTo(0)

    for (i in 0 until 4) {
      assertAppearance("Rotation${i * 90}", maxPercentDifferent = 1.0)
      executeAction("android.device.rotate.left", view, project)
      assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage((i + 1) % 4))
    }
  }

  private fun createDeviceView(
    width: Int,
    height: Int,
    displayId: Int = PRIMARY_DISPLAY_ID,
    displaySize: Dimension = device.displaySize,
    displayType: DisplayType = DisplayType.INTERNAL,
    retinaMode: Boolean = false,
  ) {
    if (retinaMode) {
      hiDpiRule.setRetinaMode()
    }
    createDeviceViewWithoutWaitingForAgent(width, height, displayId, displaySize, displayType)
    waitForCondition(15, SECONDS) { agent.isRunning }
  }

  private fun createDeviceViewWithoutWaitingForAgent(
    width: Int,
    height: Int,
    displayId: Int = PRIMARY_DISPLAY_ID,
    displaySize: Dimension = device.displaySize,
    displayType: DisplayType = DisplayType.INTERNAL,
  ) {
    val deviceClient = DeviceClient(device.handle.id, device.serialNumber, device.configuration, device.deviceState.cpuAbi)
    Disposer.register(testRootDisposable, deviceClient)
    // DeviceView has to be disposed before DeviceClient.
    val disposable = Disposer.newDisposable()
    Disposer.register(testRootDisposable, disposable)
    if (displayId != PRIMARY_DISPLAY_ID) {
      deviceClient.establishAgentConnectionWithoutVideoStreamAsync(project)
    }
    val displayPanel =
      DeviceDisplayPanel(
        disposable,
        deviceClient,
        displayId,
        displayType,
        displaySize = displaySize,
        initialDisplayOrientation = UNKNOWN_ORIENTATION,
        project = project,
        zoomToolbarVisible = false,
      )
    displayPanel.size = Dimension(width, height)
    view = displayPanel.displayView
    fakeUi = FakeUi(displayPanel, parentDisposable = testRootDisposable)
  }

  private fun assertAppearance(goldenImageName: String, maxPercentDifferent: Double = 0.0) {
    // First rendering may be low quality.
    goldenImageRule.assertImageSimilar(goldenImageName, renderAndScaleDown(), max(0.5, maxPercentDifferent), ignoreMissingGoldenFile = true)
    // Second rendering is guaranteed to be high quality.
    goldenImageRule.assertImageSimilar(goldenImageName, renderAndScaleDown(), maxPercentDifferent)
  }

  private fun renderAndScaleDown(): BufferedImage = ImageUtils.scale(fakeUi.render(), 0.5)

  private fun mockMouseInfo(mousePosition: Point) {
    val pointerInfo = mock<PointerInfo>()
    whenever(pointerInfo.location).thenAnswer { Point(mousePosition) }
    mockStatic<MouseInfo>(testRootDisposable).whenever<Any?> { MouseInfo.getPointerInfo() }.thenReturn(pointerInfo)
  }

  private fun Point.moveTo(x: Int, y: Int) {
    setLocation(x, y)
    fakeUi.mouse.moveTo(this)
  }

  private fun Point.dragTo(x: Int, y: Int) {
    setLocation(x, y)
    fakeUi.mouse.dragTo(this)
  }

  private fun rotateDisplay(action: String, expectedOrientation: Int) {
    executeAction(action, view, project)
    assertThat(getNextControlMessageAndWaitForFrame()).isEqualTo(SetDeviceOrientationMessage(expectedOrientation))
  }

  private fun deviceCoordinates(point: Point): Point =
    checkNotNull(view.toDeviceDisplayCoordinates(SwingUtilities.convertPoint(fakeUi.root, point, view)))

  private fun assertMultiTouchEvent(action: Int, x0: Int, y0: Int, x1: Int, y1: Int, waitForFrame: Boolean = true) {
    val message = if (waitForFrame) getNextControlMessageAndWaitForFrame() else agent.getNextControlMessage(2.seconds)
    assertThat(message)
      .isEqualTo(
        MotionEventMessage(
          listOf(MotionEventMessage.Pointer(x0, y0, 0), MotionEventMessage.Pointer(x1, y1, 1)),
          action,
          0,
          0,
          0,
          false,
        )
      )
  }

  private fun assertSingleTouchEvent(action: Int, x: Int, y: Int, isMouse: Boolean = false) {
    assertThat(getNextControlMessageAndWaitForFrame())
      .isEqualTo(MotionEventMessage(listOf(MotionEventMessage.Pointer(x, y, 0)), action, 0, 0, 0, isMouse))
  }

  private fun assertMotionActions(vararg actions: Int) {
    for (action in actions) {
      assertThat((getNextControlMessageAndWaitForFrame() as MotionEventMessage).action).isEqualTo(action)
    }
  }

  private fun getNextControlMessageAndWaitForFrame(displayId: Int = PRIMARY_DISPLAY_ID): ControlMessage {
    val message = agent.getNextControlMessage(5.seconds)
    waitForFrame(displayId)
    return message
  }

  /** Waits for all video frames to be received. */
  private fun waitForFrame(displayId: Int = PRIMARY_DISPLAY_ID) {
    waitForCondition(2.seconds) {
      if (!view.isConnected) return@waitForCondition false
      val expectedDisplayFrameNumber = agent.getFrameNumber(displayId)
      if (expectedDisplayFrameNumber == 0u) return@waitForCondition false
      if (agent.hasAssociatedCamera(displayId)) {
        val expectedCameraFrameNumber = agent.getCameraFrameNumber(displayId)
        if (expectedCameraFrameNumber == 0u) return@waitForCondition false
        renderAndGetFrameNumber()
        view.frameNumber == expectedDisplayFrameNumber && view.environmentFrameNumber == expectedCameraFrameNumber
      } else {
        renderAndGetFrameNumber() == expectedDisplayFrameNumber
      }
    }
  }

  private fun renderAndGetFrameNumber(): UInt {
    fakeUi.render() // The frame number may get updated as a result of rendering.
    return view.frameNumber
  }

  private fun FakeUi.resizeRoot(width: Int, height: Int) {
    root.size = Dimension(width, height)
    layoutAndDispatchEvents()
  }

  private fun isRunningInBazelTest(): Boolean {
    return System.getenv().containsKey("TEST_WORKSPACE")
  }
}

private fun getKeyStroke(action: String) = KeymapUtil.getKeyStroke(KeymapUtil.getActiveKeymapShortcuts(action))!!

private fun UsageTrackerRule.agentTerminationEvents(): List<AndroidStudioEvent> {
  return usages.filter { it.studioEvent.kind == DEVICE_MIRRORING_ABNORMAL_AGENT_TERMINATION }.map { it.studioEvent }
}

private fun UsageTrackerRule.deviceMirroringSessions(): List<AndroidStudioEvent> {
  return usages.filter { it.studioEvent.kind == DEVICE_MIRRORING_SESSION }.map { it.studioEvent }
}

private fun CrashReport.toPartMap(): Map<String, String> {
  val parts = linkedMapOf<String, String>()
  val mockBuilder: MultipartEntityBuilder = mock()
  serialize(mockBuilder)
  val keyCaptor = ArgumentCaptor.forClass(String::class.java)
  val valueCaptor = ArgumentCaptor.forClass(String::class.java)
  verify(mockBuilder, atLeast(1)).addTextBody(keyCaptor.capture(), valueCaptor.capture(), any())
  val keys = keyCaptor.allValues
  val values = valueCaptor.allValues
  for ((i, key) in keys.withIndex()) {
    parts[key] = "\"${values[i]}\""
  }
  return parts
}
