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
package com.android.tools.idea.streaming.core

import com.android.SdkConstants.PRIMARY_DISPLAY_ID
import com.android.mockito.kotlin.whenever
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.tools.adtui.swing.FakeKeyboardFocusManager
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.HiDpiRule
import com.android.tools.adtui.swing.replaceKeyboardFocusManager
import com.android.tools.adtui.util.scaled
import com.android.tools.idea.streaming.xr.AbstractXrInputController
import com.android.tools.idea.testing.mockStatic
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics2D
import java.awt.KeyboardFocusManager
import java.awt.MouseInfo
import java.awt.Point
import java.awt.PointerInfo
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.InputEvent.BUTTON1_DOWN_MASK
import java.awt.event.InputEvent.CTRL_DOWN_MASK
import java.awt.event.InputEvent.SHIFT_DOWN_MASK
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.KeyEvent.CHAR_UNDEFINED
import java.awt.event.KeyEvent.KEY_PRESSED
import java.awt.event.KeyEvent.VK_A
import java.awt.event.KeyEvent.VK_ALT
import java.awt.event.KeyEvent.VK_CONTROL
import java.awt.event.KeyEvent.VK_SHIFT
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import javax.swing.JButton
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Tests for shared multi-touch custom-pivot logic in [AbstractDisplayView]. */
@RunsInEdt
class AbstractDisplayViewTest {

  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()
  private val hiDpiRule = HiDpiRule()

  @get:Rule val ruleChain = RuleChain(projectRule, disposableRule, hiDpiRule, EdtRule())

  private lateinit var focusManager: FakeKeyboardFocusManager
  private lateinit var view: TestDisplayView
  private lateinit var fakeUi: FakeUi
  private val mousePosition = Point(20, 40)
  private var pointerInfo: PointerInfo? = null

  private val testRootDisposable
    get() = disposableRule.disposable

  @Before
  fun setUp() {
    focusManager = FakeKeyboardFocusManager(testRootDisposable)
    replaceKeyboardFocusManager(focusManager, testRootDisposable)
    pointerInfo = mock<PointerInfo>().also { whenever(it.location).thenAnswer { Point(mousePosition) } }
    val mouseInfoMock = mockStatic<MouseInfo>(testRootDisposable)
    mouseInfoMock.whenever<Any?> { MouseInfo.getPointerInfo() }.thenAnswer { pointerInfo }
  }

  private fun createView(width: Int = 50, height: Int = 100, displayRect: Rectangle = Rectangle(4, 0, 92, 200), scale: Float = 2.0f) {
    hiDpiRule.setJreHiDpi(scale != 1.0f)
    hiDpiRule.setSysScale(scale)
    view = TestDisplayView(projectRule.project, testRootDisposable)
    view.size = Dimension(width, height)
    view.setDisplayRect(displayRect)
    fakeUi = FakeUi(view, parentDisposable = testRootDisposable)
    focusManager.focusOwner = view
    fakeUi.keyboard.setFocus(view)
  }

  private fun setPointer(x: Int, y: Int) {
    mousePosition.setLocation(x, y)
    view.updatePointer(Point(x, y))
  }

  @Test
  fun testCustomPivotModifierTransitions() {
    createView()

    // 1. Ctrl->Shift anchors custom pivot at (30, 30) -> (663, 707); Shift auto-repeat does not re-anchor.
    setPointer(30, 30)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    setPointer(20, 40)
    assertThat(view.isMultiTouchMode).isTrue()
    assertThat(view.hasCustomPivot).isTrue()
    assertThat(view.mirror(428, 941)).isEqualTo(Point(898, 473))

    dispatchShiftAutoRepeat(view)
    assertThat(view.mirror(428, 941)).isEqualTo(Point(898, 473))

    // Hovering with only Finger 1 inside keeps multiTouchMode active; hovering with both outside hides it while preserving pivot.
    setPointer(49, 40)
    assertThat(view.isMultiTouchMode).isTrue()
    assertThat(view.hasCustomPivot).isTrue()
    setPointer(0, 10)
    assertThat(view.isMultiTouchMode).isFalse()
    assertThat(view.hasCustomPivot).isTrue()
    setPointer(20, 40)
    assertThat(view.isMultiTouchMode).isTrue()
    assertThat(view.mirror(428, 941)).isEqualTo(Point(898, 473))

    // Releasing Shift while hovering resets to center pivot.
    fakeUi.keyboard.release(VK_SHIFT)
    assertThat(view.hasCustomPivot).isFalse()
    assertThat(view.mirror(428, 941)).isEqualTo(Point(651, 1398))
    fakeUi.keyboard.release(VK_CONTROL)

    // 2. Entering display with Ctrl+Shift already held suppresses anchoring (including Shift auto-repeat) until Shift is released.
    setPointer(0, 10)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    setPointer(30, 30)
    dispatchShiftAutoRepeat(view)
    assertThat(view.isMultiTouchMode).isTrue()
    assertThat(view.hasCustomPivot).isFalse()
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)

    // 3. Shift-before-Ctrl anchors at cursor; releasing and re-pressing Ctrl while Shift stays held re-anchors at new cursor.
    setPointer(30, 30)
    fakeUi.keyboard.press(VK_SHIFT)
    fakeUi.keyboard.press(VK_CONTROL)
    assertThat(view.hasCustomPivot).isTrue()
    assertThat(view.mirror(428, 941)).isEqualTo(Point(898, 473))
    setPointer(20, 40)
    fakeUi.keyboard.release(VK_CONTROL)
    fakeUi.keyboard.press(VK_CONTROL)
    assertThat(view.mirror(663, 707)).isEqualTo(Point(428 * 2 - 663, 941 * 2 - 707))
    fakeUi.keyboard.release(VK_SHIFT)

    // 4. Pressing Shift + auto-repeat mid center-pivot drag is ignored and stays suppressed after drag ends,
    // including across Ctrl release + Shift auto-repeat without Ctrl until Shift is actually released.
    view.beginDrag()
    fakeUi.keyboard.press(VK_SHIFT)
    dispatchShiftAutoRepeat(view, CTRL_DOWN_MASK or SHIFT_DOWN_MASK or BUTTON1_DOWN_MASK)
    assertThat(view.hasCustomPivot).isFalse()
    view.endDrag()
    assertThat(view.hasCustomPivot).isFalse()
    fakeUi.keyboard.release(VK_CONTROL)
    dispatchShiftAutoRepeat(view, SHIFT_DOWN_MASK)
    fakeUi.keyboard.press(VK_CONTROL)
    assertThat(view.hasCustomPivot).isFalse()
    fakeUi.keyboard.release(VK_SHIFT)

    // Releasing Shift mid custom-pivot drag keeps pivot locked while dragging and clears multiTouchDragCanResume.
    setPointer(30, 30)
    fakeUi.keyboard.press(VK_SHIFT)
    setPointer(20, 40)
    view.beginDrag()
    assertThat(view.canResumeDrag).isTrue()
    fakeUi.keyboard.release(VK_SHIFT)
    assertThat(view.hasCustomPivot).isTrue()
    assertThat(view.canResumeDrag).isFalse()
    view.endDrag()
    assertThat(view.hasCustomPivot).isFalse()

    // 5. Horizontal MouseWheelEvent synthetic SHIFT_DOWN_MASK (external and on view), Alt, and VK_A do not anchor or suppress Shift.
    val otherComponent = JButton()
    setPointer(30, 30)
    dispatchHorizontalWheelWithFakeShift(otherComponent, 30, 30)
    dispatchHorizontalWheelWithFakeShift(view, 30, 30)
    assertThat(view.hasCustomPivot).isFalse()
    fakeUi.keyboard.press(VK_SHIFT)
    fakeUi.keyboard.press(VK_ALT)
    fakeUi.keyboard.release(VK_ALT)
    fakeUi.keyboard.press(VK_A)
    fakeUi.keyboard.release(VK_A)
    assertThat(view.hasCustomPivot).isTrue()
    assertThat(view.mirror(428, 941)).isEqualTo(Point(898, 473))
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)

    // 6. External component focused: Ctrl->Shift and Shift->Ctrl anchor without moving the mouse.
    focusManager.focusOwner = otherComponent
    fakeUi.keyboard.setFocus(otherComponent)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    assertThat(view.isMultiTouchMode).isTrue()
    assertThat(view.mirror(428, 941)).isEqualTo(Point(898, 473))
    fakeUi.keyboard.release(VK_SHIFT)
    assertThat(view.hasCustomPivot).isFalse()
    fakeUi.keyboard.release(VK_CONTROL)
    assertThat(view.isMultiTouchMode).isFalse()

    fakeUi.keyboard.press(VK_SHIFT)
    fakeUi.keyboard.press(VK_CONTROL)
    assertThat(view.isMultiTouchMode).isTrue()
    assertThat(view.mirror(428, 941)).isEqualTo(Point(898, 473))
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)
  }

  @Test
  fun testCustomPivotFocusWindowAndInvalidation() {
    createView()
    val otherComponent = JButton()

    // 1. Focus loss mid-drag terminates multi-touch BEFORE clearing custom pivot, and keeps Shift suppressed across focus round-trip.
    setPointer(30, 30)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    setPointer(20, 40)
    view.beginDrag()
    view.multiTouchModeEvents.clear()

    focusManager.focusOwner = otherComponent
    fakeUi.keyboard.setFocus(otherComponent)
    assertThat(view.multiTouchModeEvents).containsExactly(false to Point(898, 473))
    assertThat(view.hasCustomPivot).isFalse()
    assertThat(view.canResumeDrag).isFalse()
    view.endDrag()

    dispatchShiftAutoRepeat(otherComponent, SHIFT_DOWN_MASK)
    focusManager.focusOwner = view
    fakeUi.keyboard.setFocus(view)
    dispatchShiftAutoRepeat(view, SHIFT_DOWN_MASK)
    dispatchShiftAutoRepeat(view)
    assertThat(view.hasCustomPivot).isFalse()

    // Releasing Shift while unfocused clears suppression so returning focus and pressing Shift anchors normally.
    focusManager.focusOwner = otherComponent
    fakeUi.keyboard.setFocus(otherComponent)
    fakeUi.keyboard.release(VK_SHIFT)
    focusManager.focusOwner = view
    fakeUi.keyboard.setFocus(view)
    setPointer(30, 30)
    fakeUi.keyboard.press(VK_SHIFT)
    assertThat(view.hasCustomPivot).isTrue()
    assertThat(view.mirror(428, 941)).isEqualTo(Point(898, 473))

    // 2. WINDOW_DEACTIVATED terminates active drag with custom pivot intact and suppresses Shift even after events in another window.
    setPointer(20, 40)
    view.beginDrag()
    view.multiTouchModeEvents.clear()
    val viewWindow = SwingUtilities.getWindowAncestor(view)
    Toolkit.getDefaultToolkit().getAWTEventListeners(AWTEvent.WINDOW_EVENT_MASK).forEach {
      it.eventDispatched(WindowEvent(viewWindow, WindowEvent.WINDOW_DEACTIVATED))
    }
    assertThat(view.multiTouchModeEvents).containsExactly(false to Point(898, 473))
    assertThat(view.hasCustomPivot).isFalse()
    assertThat(view.canResumeDrag).isFalse()
    view.endDrag()

    // A Shift KEY_PRESSED without Ctrl (in another window or the same window) must not prematurely clear shiftAnchorSuppressed.
    val otherWindow = mock<Window>()
    val otherWindowEvent = KeyEvent(otherWindow, KEY_PRESSED, System.currentTimeMillis(), SHIFT_DOWN_MASK, VK_SHIFT, CHAR_UNDEFINED)
    Toolkit.getDefaultToolkit().getAWTEventListeners(AWTEvent.KEY_EVENT_MASK).forEach { it.eventDispatched(otherWindowEvent) }
    dispatchShiftAutoRepeat(view, SHIFT_DOWN_MASK)
    dispatchShiftAutoRepeat(view)
    assertThat(view.hasCustomPivot).isFalse()
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)

    // 3. invalidateMultiTouchPivot clears pivot + drag resumability and suppresses Shift while Ctrl+Shift stays held.
    setPointer(30, 30)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    view.beginDrag()
    view.invalidatePivot()
    assertThat(view.hasCustomPivot).isFalse()
    assertThat(view.canResumeDrag).isFalse()
    view.endDrag()
    dispatchShiftAutoRepeat(view)
    assertThat(view.hasCustomPivot).isFalse()
    fakeUi.keyboard.release(VK_SHIFT)

    // 4. Null mousePoint falls back to mouseLocation(); null PointerInfo suppresses Shift until released.
    mousePosition.setLocation(30, 30)
    view.updatePointer(null, inside = true)
    fakeUi.keyboard.press(VK_SHIFT)
    assertThat(view.hasCustomPivot).isTrue()
    assertThat(view.mirror(428, 941)).isEqualTo(Point(898, 473))
    fakeUi.keyboard.release(VK_SHIFT)

    val savedPointerInfo = pointerInfo
    pointerInfo = null
    fakeUi.keyboard.press(VK_SHIFT)
    pointerInfo = savedPointerInfo
    dispatchShiftAutoRepeat(view)
    assertThat(view.hasCustomPivot).isFalse()
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)
  }

  @Test
  fun testCustomPivotFractionalScaleEdge() {
    val displayRect = Rectangle(100, 0, 103, 225)
    createView(width = 202, height = 150, displayRect = displayRect, scale = 1.5f)

    val edgeX = ((displayRect.x + displayRect.width) - 2) * 2 / 3 + 1
    val centerY = (displayRect.centerY / 1.5).roundToInt()
    val edgePoint = Point(edgeX, centerY)
    assertThat(displayRect.contains(edgePoint.x * 1.5, edgePoint.y * 1.5)).isTrue()
    assertThat(displayRect.contains(edgePoint.scaled(1.5))).isFalse()

    setPointer(edgeX, centerY)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    assertThat(view.hasCustomPivot).isTrue()

    // Reflecting an inward point across the right-edge pivot (deviceX = 1079) returns unclamped > 1079 by default and clamps on request.
    val inward = Point(800, 1170)
    assertThat(view.mirror(inward.x, inward.y).x).isGreaterThan(1079)
    assertThat(view.mirror(inward.x, inward.y, clampBounds = view.deviceDisplaySize).x).isEqualTo(1079)
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)
  }

  @Test
  fun testDrawMultiTouchFeedbackPreservesIncomingClip() {
    val displayRect = Rectangle(0, 0, 100, 200)
    createView(width = 100, height = 200, displayRect = displayRect, scale = 1.0f)
    val viewportClip = Rectangle(0, 0, 50, 100)

    // 1. Both fingers inside: mirrored finger at (75, 150) and connecting line must not paint outside viewportClip.
    setPointer(25, 50)
    fakeUi.keyboard.press(VK_CONTROL)
    val bothInsideImage = BufferedImage(100, 200, BufferedImage.TYPE_INT_ARGB)
    val g1 = bothInsideImage.createGraphics()
    try {
      g1.clip = viewportClip
      view.drawFeedback(g1, displayRect, dragging = true)
    } finally {
      g1.dispose()
    }
    assertThat(hasNonTransparentPixelOutside(bothInsideImage, viewportClip)).isFalse()
    assertThat(bothInsideImage.getRGB(25, 50)).isNotEqualTo(0)

    // 2. Single-finger branch: pivot at (75, 150) and connecting line must not paint outside viewportClip.
    setPointer(75, 150)
    fakeUi.keyboard.press(VK_SHIFT)
    setPointer(10, 10)
    val partialImage = BufferedImage(100, 200, BufferedImage.TYPE_INT_ARGB)
    val g2 = partialImage.createGraphics()
    try {
      g2.clip = viewportClip
      view.drawFeedback(g2, displayRect, dragging = false)
    } finally {
      g2.dispose()
      fakeUi.keyboard.release(VK_SHIFT)
      fakeUi.keyboard.release(VK_CONTROL)
    }
    assertThat(hasNonTransparentPixelOutside(partialImage, viewportClip)).isFalse()
    assertThat(partialImage.getRGB(10, 10)).isNotEqualTo(0)
  }

  @Test
  fun testToDeviceDisplayCoordinatesWithOrientationCorrection() {
    createView()
    val probe = Point(15, 25)

    // displayOrientationCorrectionQuadrants is already applied when rendering the display image, so toDeviceDisplayCoordinates
    // depends only on displayOrientationQuadrants for all orientations and corrections.
    for (orientation in 0..3) {
      view.displayOrientationQuadrants = orientation
      view.setOrientationCorrection(0)
      val expected = view.toDeviceDisplayCoordinates(probe)
      for (correction in 1..3) {
        view.setOrientationCorrection(correction)
        assertThat(view.toDeviceDisplayCoordinates(probe)).isEqualTo(expected)
      }
    }
  }

  @Test
  fun testParallelSwipeCoordinatesAndRotation() {
    createView()
    setPointer(30, 30)
    fakeUi.keyboard.press(VK_CONTROL)
    view.beginDrag(parallelSwipe = true)
    assertThat(view.isParallelSwipe).isTrue()

    // Rotation 0: offset along +X / -X by 10% of width (108 px).
    view.displayOrientationQuadrants = 0
    assertThat(view.multiTouchPoints(540, 1000)).isEqualTo(Point(648, 1000) to Point(432, 1000))
    // Unclamped near edges when clampBounds is null; clamped when clampBounds is provided.
    assertThat(view.multiTouchPoints(40, 1000)).isEqualTo(Point(148, 1000) to Point(-68, 1000))
    assertThat(view.multiTouchPoints(40, 1000, clampBounds = view.deviceDisplaySize)).isEqualTo(Point(148, 1000) to Point(0, 1000))
    assertThat(view.multiTouchPoints(1040, 1000)).isEqualTo(Point(1148, 1000) to Point(932, 1000))
    assertThat(view.multiTouchPoints(1040, 1000, clampBounds = view.deviceDisplaySize)).isEqualTo(Point(1079, 1000) to Point(932, 1000))

    // Rotation 1 (90° CCW): visual horizontal maps to device +Y / -Y by 10% of height (234 px).
    view.displayOrientationQuadrants = 1
    assertThat(view.multiTouchPoints(540, 1000)).isEqualTo(Point(540, 1234) to Point(540, 766))
    assertThat(view.multiTouchPoints(540, 100, clampBounds = view.deviceDisplaySize)).isEqualTo(Point(540, 334) to Point(540, 0))

    // Rotation 2 (180°): visual horizontal maps to device -X / +X, regardless of orientation correction.
    view.displayOrientationQuadrants = 2
    assertThat(view.multiTouchPoints(540, 1000)).isEqualTo(Point(432, 1000) to Point(648, 1000))
    view.setOrientationCorrection(2)
    assertThat(view.multiTouchPoints(540, 1000)).isEqualTo(Point(432, 1000) to Point(648, 1000))
    view.setOrientationCorrection(0)

    // Rotation 3 (270° CCW): visual horizontal maps to device -Y / +Y, including with correction = 2 (180° orientation-locked app).
    view.displayOrientationQuadrants = 3
    assertThat(view.multiTouchPoints(540, 1000)).isEqualTo(Point(540, 766) to Point(540, 1234))
    view.setOrientationCorrection(2)
    assertThat(view.multiTouchPoints(540, 1000)).isEqualTo(Point(540, 766) to Point(540, 1234))
    view.setOrientationCorrection(0)

    view.endDrag()
    assertThat(view.isParallelSwipe).isFalse()
    fakeUi.keyboard.release(VK_CONTROL)
  }

  @Test
  fun testDrawMultiTouchFeedbackParallelSwipe() {
    val displayRect = Rectangle(0, 0, 100, 200)
    createView(width = 100, height = 200, displayRect = displayRect, scale = 1.0f)

    // Cursor at (50, 80) -> parallel swipe fingers at (60, 80) and (40, 80); no center pivot at (50, 100) and no connector line at (50,
    // 80).
    setPointer(50, 80)
    fakeUi.keyboard.press(VK_CONTROL)
    view.beginDrag(parallelSwipe = true)

    val swipeImage = BufferedImage(100, 200, BufferedImage.TYPE_INT_ARGB)
    val g1 = swipeImage.createGraphics()
    try {
      view.drawFeedback(g1, displayRect, dragging = true)
    } finally {
      g1.dispose()
    }
    assertThat(swipeImage.getRGB(60, 80)).isNotEqualTo(0)
    assertThat(swipeImage.getRGB(40, 80)).isNotEqualTo(0)
    assertThat(swipeImage.getRGB(50, 80)).isEqualTo(0) // No connecting line between the two fingers.
    assertThat(swipeImage.getRGB(50, 100)).isEqualTo(0) // No center pivot.

    // Preserves incoming clip.
    val viewportClip = Rectangle(0, 0, 50, 100)
    val clippedImage = BufferedImage(100, 200, BufferedImage.TYPE_INT_ARGB)
    val g2 = clippedImage.createGraphics()
    try {
      g2.clip = viewportClip
      view.drawFeedback(g2, displayRect, dragging = true)
    } finally {
      g2.dispose()
    }
    assertThat(hasNonTransparentPixelOutside(clippedImage, viewportClip)).isFalse()
    assertThat(clippedImage.getRGB(40, 80)).isNotEqualTo(0)

    // Draws nothing when either finger is outside the display (cursor at x = 5 is within 10% of the left edge).
    setPointer(5, 80)
    val edgeImage = BufferedImage(100, 200, BufferedImage.TYPE_INT_ARGB)
    val g3 = edgeImage.createGraphics()
    try {
      view.drawFeedback(g3, displayRect, dragging = false)
    } finally {
      g3.dispose()
    }
    assertThat(hasNonTransparentPixelOutside(edgeImage, Rectangle(0, 0, 0, 0))).isFalse()

    // Draws nothing when cursor is outside the display.
    setPointer(110, 80)
    val outsideImage = BufferedImage(100, 200, BufferedImage.TYPE_INT_ARGB)
    val g4 = outsideImage.createGraphics()
    try {
      view.drawFeedback(g4, displayRect, dragging = false)
    } finally {
      g4.dispose()
      view.endDrag()
      fakeUi.keyboard.release(VK_CONTROL)
    }
    assertThat(hasNonTransparentPixelOutside(outsideImage, Rectangle(0, 0, 0, 0))).isFalse()
  }

  @Test
  fun testEmptyProjectionRectangleReturnsNullCoordinates() {
    createView()
    setPointer(30, 30)
    fakeUi.keyboard.press(VK_CONTROL)
    fakeUi.keyboard.press(VK_SHIFT)
    assertThat(view.hasCustomPivot).isTrue()

    for (emptyRect in listOf(Rectangle(0, 0, 0, 200), Rectangle(0, 0, 100, 0))) {
      view.setDisplayRect(emptyRect)
      assertThat(view.toDeviceDisplayCoordinates(Point(10, 10))).isNull()
      setPointer(10, 10)
      assertThat(view.isMultiTouchMode).isFalse()
    }
    fakeUi.keyboard.release(VK_SHIFT)
    fakeUi.keyboard.release(VK_CONTROL)
  }

  private class TestDisplayView(project: Project, parentDisposable: Disposable) :
    AbstractDisplayView(project, PRIMARY_DISPLAY_ID, "TestContextMenu") {

    override val deviceId: StreamingDeviceId = StreamingDeviceId.ofPhysicalDevice("test-serial")
    override val deviceType: DeviceType = DeviceType.HANDHELD
    override val apiLevel: Int = 34
    override val deviceDisplaySize: Dimension = Dimension(1080, 2340)
    override var displayOrientationQuadrants: Int = 0
    override val hardwareInput: HardwareInput = HardwareInput()
    override val xrInputController: AbstractXrInputController? = null
    override val isConnected: Boolean = true

    val isMultiTouchMode: Boolean
      get() = multiTouchMode

    val hasCustomPivot: Boolean
      get() = hasMultiTouchPivot

    val canResumeDrag: Boolean
      get() = multiTouchDragCanResume

    val isParallelSwipe: Boolean
      get() = multiTouchParallelSwipe

    val multiTouchModeEvents = mutableListOf<Pair<Boolean, Point>>()

    private var mousePoint: Point? = null
    private var insideDisplay: Boolean = false
    private var dragging: Boolean = false

    init {
      Disposer.register(parentDisposable, this)
      addKeyListener(
        object : KeyAdapter() {
          override fun keyPressed(event: KeyEvent) {
            updateMultiTouch(event.modifiersEx, anchorAllowed = isMultiTouchPivotAnchorKeyPress(event))
          }

          override fun keyReleased(event: KeyEvent) {
            updateMultiTouch(event.modifiersEx, anchorAllowed = false)
          }
        }
      )
    }

    fun setDisplayRect(rect: Rectangle) {
      projectionRectangle = rect
    }

    fun setOrientationCorrection(quadrants: Int) {
      displayOrientationCorrectionQuadrants = quadrants
    }

    fun updatePointer(point: Point?, inside: Boolean = point != null && isMultiTouchPointerInsideDisplay(point)) {
      mousePoint = point
      insideDisplay = inside
      updateMultiTouch(lastModifiers, anchorAllowed = false)
    }

    fun beginDrag(parallelSwipe: Boolean = false) {
      dragging = true
      startMultiTouchDrag(if (parallelSwipe) MultiTouchDragMode.PARALLEL_SWIPE else MultiTouchDragMode.PINCH)
      updateMultiTouch(lastModifiers, anchorAllowed = false)
    }

    fun endDrag() {
      dragging = false
      clearMultiTouchDrag()
      updateMultiTouch(lastModifiers, anchorAllowed = false)
    }

    fun invalidatePivot() {
      invalidateMultiTouchPivot()
    }

    fun mirror(x: Int, y: Int, clampBounds: Dimension? = null): Point =
      computeMirroredTouchPoint(x, y, deviceDisplaySize.width, deviceDisplaySize.height, clampBounds)

    fun multiTouchPoints(x: Int, y: Int, clampBounds: Dimension? = null): Pair<Point, Point> =
      computeMultiTouchPoints(x, y, deviceDisplaySize.width, deviceDisplaySize.height, clampBounds)

    fun drawFeedback(graphics: Graphics2D, displayRectangle: Rectangle, dragging: Boolean) {
      drawMultiTouchFeedback(graphics, displayRectangle, dragging)
    }

    override fun sendTypedText(text: String) {}

    override fun computeActualSize(framing: Framing): Dimension = deviceDisplaySize

    override fun canZoom(): Boolean = true

    override fun onFocusLost() {
      updateMultiTouch(0, anchorAllowed = false)
    }

    override fun onExternalModifiersChanged(changedModifiers: Int, anchorAllowed: Boolean) {
      if ((multiTouchMode || hasMultiTouchPivot || insideDisplay) && (changedModifiers and CTRL_SHIFT_DOWN_MASK) != 0) {
        updateMultiTouch(lastModifiers, anchorAllowed = anchorAllowed)
      }
    }

    override fun onMultiTouchModeChanged(enabled: Boolean) {
      multiTouchModeEvents.add(enabled to mirror(428, 941))
    }

    override fun isMirroredMultiTouchPointerInsideDisplay(point: Point): Boolean {
      val first = toDeviceDisplayCoordinates(point) ?: return false
      return computeMirroredTouchPoint(first.x, first.y, deviceDisplaySize.width, deviceDisplaySize.height) in deviceDisplaySize
    }

    override fun areBothMultiTouchPointersInsideDisplay(point: Point): Boolean {
      if (!isMultiTouchPointerInsideDisplay(point)) {
        return false
      }
      val center = toDeviceDisplayCoordinates(point) ?: return false
      if (center !in deviceDisplaySize) {
        return false
      }
      val (first, second) = computeMultiTouchPoints(center.x, center.y, deviceDisplaySize.width, deviceDisplaySize.height)
      return first in deviceDisplaySize && second in deviceDisplaySize
    }

    private fun updateMultiTouch(modifiers: Int, anchorAllowed: Boolean) {
      lastModifiers = modifiers
      applyMultiTouchModeAndPivot(
        eligible = isConnected && (modifiers and CTRL_DOWN_MASK) != 0 && !isPanning && !isHardwareInputEnabled(),
        insideDisplay = insideDisplay,
        dragging = dragging,
        modifiers = modifiers,
        mousePoint = mousePoint,
        anchorAllowed = anchorAllowed,
      )
    }
  }
}

private fun hasNonTransparentPixelOutside(image: BufferedImage, allowed: Rectangle): Boolean {
  for (y in 0 until image.height) {
    for (x in 0 until image.width) {
      if (!allowed.contains(x, y) && image.getRGB(x, y) != 0) {
        return true
      }
    }
  }
  return false
}

private fun dispatchShiftAutoRepeat(target: Component, modifiers: Int = CTRL_DOWN_MASK or SHIFT_DOWN_MASK) {
  val event = KeyEvent(target, KEY_PRESSED, System.currentTimeMillis(), modifiers, VK_SHIFT, CHAR_UNDEFINED)
  Toolkit.getDefaultToolkit().getAWTEventListeners(AWTEvent.KEY_EVENT_MASK).forEach { it.eventDispatched(event) }
  KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(target, event)
}

private fun dispatchHorizontalWheelWithFakeShift(target: Component, x: Int = 10, y: Int = 10) {
  val event =
    MouseWheelEvent(
      target,
      MouseEvent.MOUSE_WHEEL,
      System.currentTimeMillis(),
      CTRL_DOWN_MASK or SHIFT_DOWN_MASK,
      x,
      y,
      0,
      false,
      WHEEL_UNIT_SCROLL,
      1,
      1,
    )
  target.dispatchEvent(event)
}
