/*
 * Copyright (C) 2017 The Android Open Source Project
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
package com.android.tools.adtui.chart.hchart

import com.android.tools.adtui.model.DefaultHNode
import com.android.tools.adtui.model.Range
import com.android.tools.adtui.swing.FakeUi
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.SystemInfo.isMac
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.FontMetrics
import java.awt.event.InputEvent.SHIFT_DOWN_MASK
import java.awt.event.KeyEvent.VK_CONTROL
import java.awt.event.KeyEvent.VK_META
import java.awt.event.KeyEvent.VK_SHIFT
import java.awt.event.MouseWheelEvent
import java.awt.geom.Rectangle2D
import kotlin.math.max
import org.junit.Before
import org.junit.Test

class HTreeChartTest {
  private lateinit var myUi: FakeUi
  private lateinit var myChart: HTreeChart<DefaultHNode<String>>
  private lateinit var myRange: Range

  // Height is calulated in setup. It is based off the font metrics. With JDK 11 the font metrics
  // return slightly different sizes on windows
  // vs linux or mac.
  // The total height is the height of the content plus the height of the padding.
  private var myTotalHeight = 0
  private val myViewHeight = 50

  // Y axis' initial position, which is the north/south boundary of a top-down/bottom-up chart.
  private val myInitialYPosition = 0

  @Before
  fun setUp() {
    setUp(HTreeChart.Orientation.BOTTOM_UP)
  }

  private fun setUp(orientation: HTreeChart.Orientation) {
    myRange = Range(0.0, 100.0)
    myChart =
      HTreeChart.Builder(HNodeTree(0, TREE_HEIGHT, 2), myRange, FakeRenderer())
        .setGlobalXRange(Range(0.0, 100.0))
        .setOrientation(orientation)
        .build()
    myTotalHeight = expectedMaximumHeight(myChart.font)

    myChart.size = Dimension(100, myViewHeight)
    myUi = FakeUi(myChart)
    myChart.yRange.set(10.0, 10.0)
    // Set a root pointing to a tree with more than one nodes, to perform some meaningful drags.
    assertThat(myChart.maximumHeight).isEqualTo(myTotalHeight)
  }

  /** Returns the chart's expected maximum height, i.e. the height of its content plus padding, when its nodes are sized for [font]. */
  private fun expectedMaximumHeight(font: Font): Int {
    val contentHeight = (HTreeChart.getDefaultNodeHeight(myChart.getFontMetrics(font).height) + HTreeChart.PADDING) * TREE_HEIGHT
    return contentHeight + HTreeChart.HEIGHT_PADDING
  }

  /**
   * Returns the root of a complete tree of DefaultHNode<String>. The root is at the given depth, and the subtree has the given height and
   * branch factor.
   */
  private fun HNodeTree(depth: Int, height: Int, branch: Int): DefaultHNode<String> {
    val subroot = DefaultHNode("")
    subroot.depth = depth
    if (height > 1) {
      for (i in 1..branch) {
        subroot.addChild(HNodeTree(depth + 1, height - 1, branch))
      }
    }
    return subroot
  }

  private fun getFakeActionKey() =
    when (isMac) {
      true -> VK_META
      false -> VK_CONTROL
    }

  @Test
  fun testMouseDragToEast() {
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    // Zoom in by 2X. Only zoomed-in chart supports horizontal drag.
    myRange.set(10.0, 60.0)
    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(10, 5)
    assertThat(myRange.min).isWithin(EPSILON).of(7.5)
    assertThat(myRange.max).isWithin(EPSILON).of(57.5)
  }

  @Test
  fun testMouseOverDragToEast() {
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    // Zoom in by 2X. Only zoomed-in chart supports horizontal drag.
    myRange.set(10.0, 60.0)
    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(90, 5)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(50.0)
  }

  @Test
  fun testMouseDragToWest() {
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    // Zoom in by 2X. Only zoomed-in chart supports horizontal drag.
    myRange.set(10.0, 60.0)
    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(3, 5)
    assertThat(myRange.min).isWithin(EPSILON).of(11.0)
    assertThat(myRange.max).isWithin(EPSILON).of(61.0)
  }

  @Test
  fun testMouseOverDragToWest() {
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    // Zoom in by 2X. Only zoomed-in chart supports horizontal drag.
    myRange.set(10.0, 60.0)
    myUi.mouse.press(95, 5)
    myUi.mouse.dragTo(5, 5)
    assertThat(myRange.min).isWithin(EPSILON).of(50.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
  }

  @Test
  fun testMouseDragToSouth() {
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)

    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(5, 7)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(12.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(12.0)
  }

  @Test
  fun testMouseOverDragToSouth() {
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)

    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(5, 45)

    assertThat(myChart.yRange.min.toInt()).isEqualTo(myTotalHeight - myViewHeight)
    assertThat(myChart.yRange.max.toInt()).isEqualTo(myTotalHeight - myViewHeight)
  }

  @Test
  fun testMouseDragToNorth() {
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)

    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(5, 1)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(6.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(6.0)
  }

  @Test
  fun testMouseOverDragToNorth() {
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)

    myUi.mouse.press(5, 45)
    myUi.mouse.dragTo(5, 5)

    assertThat(myChart.yRange.min.toInt()).isEqualTo(myInitialYPosition)
    assertThat(myChart.yRange.max.toInt()).isEqualTo(myInitialYPosition)
  }

  @Test
  fun testMouseDragSouthWhenChartTallerThanTree() {
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)

    // Resize the chart so the view's height is larger than the content's.
    // The drag should be no-op.
    myChart.size = Dimension(100, myTotalHeight + 20)
    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(5, 7)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)
  }

  @Test
  fun testMouseDragEastSouth() {
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)

    // Zoom in by 2X. Only zoomed-in chart supports horizontal drag.
    myRange.set(10.0, 60.0)
    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(7, 10)

    assertThat(myRange.min).isWithin(EPSILON).of(9.0)
    assertThat(myRange.max).isWithin(EPSILON).of(59.0)
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(15.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(15.0)
  }

  @Test
  fun testTopDownChartDragToSouth() {
    setUp(HTreeChart.Orientation.TOP_DOWN)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)
    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(5, 10)
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(5.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(5.0)
  }

  @Test
  fun testTopDownChartOverDragToSouth() {
    setUp(HTreeChart.Orientation.TOP_DOWN)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)
    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(5, 40)
    assertThat(myChart.yRange.min.toInt()).isEqualTo(myInitialYPosition)
    assertThat(myChart.yRange.max.toInt()).isEqualTo(myInitialYPosition)
  }

  @Test
  fun testTopDownChartDragToNorth() {
    setUp(HTreeChart.Orientation.TOP_DOWN)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)
    myUi.mouse.press(5, 5)
    myUi.mouse.dragTo(5, 0)
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(15.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(15.0)
  }

  @Test
  fun testTopDownChartOverDragToNorth() {
    setUp(HTreeChart.Orientation.TOP_DOWN)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)
    myUi.mouse.press(5, 45)
    myUi.mouse.dragTo(5, 0)
    assertThat(myChart.yRange.min.toInt()).isEqualTo(myTotalHeight - myViewHeight)
    assertThat(myChart.yRange.max.toInt()).isEqualTo(myTotalHeight - myViewHeight)
  }

  @Test
  fun testChartMouseWheelZoomIn() {
    setUp(HTreeChart.Orientation.TOP_DOWN)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    myUi.keyboard.press(getFakeActionKey())
    myUi.mouse.wheel(40, 20, -1)
    assertThat(myRange.min).isWithin(EPSILON).of(2.0)
    assertThat(myRange.max).isWithin(EPSILON).of(97.0)
  }

  @Test
  fun testChartMouseWheelZoomOut() {
    setUp(HTreeChart.Orientation.TOP_DOWN)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    // Zoom in by 2X. Only zoomed-in chart supports horizontal drag.
    myRange.set(10.0, 60.0)
    myUi.keyboard.press(getFakeActionKey())
    myUi.mouse.wheel(40, 20, 5)
    assertThat(myRange.min).isWithin(EPSILON).of(5.0)
    assertThat(myRange.max).isWithin(EPSILON).of(67.5)
  }

  @Test
  fun testChartMouseWheelOverZoomOutLeft() {
    setUp(HTreeChart.Orientation.TOP_DOWN)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    // Zoom in by 2X. Only zoomed-in chart supports horizontal drag.
    myRange.set(1.0, 51.0)
    myUi.keyboard.press(getFakeActionKey())
    myUi.mouse.wheel(80, 20, 5)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(62.5)
  }

  @Test
  fun testChartMouseWheelOverZoomOutRight() {
    setUp(HTreeChart.Orientation.TOP_DOWN)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    // Zoom in by 2X. Only zoomed-in chart supports horizontal drag.
    myRange.set(49.0, 99.0)
    myUi.keyboard.press(getFakeActionKey())
    myUi.mouse.wheel(20, 20, 5)
    assertThat(myRange.min).isWithin(EPSILON).of(37.5)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
  }

  @Test
  fun testChartMouseWheelOverZoomOutBothSides() {
    setUp(HTreeChart.Orientation.TOP_DOWN)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
    // Zoom in by 2X. Only zoomed-in chart supports horizontal drag.
    myRange.set(10.0, 90.0)
    myUi.keyboard.press(getFakeActionKey())
    myUi.mouse.wheel(25, 20, 15)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
  }

  @Test
  fun testChartMouseWheelOverZoomInClampsToMinLength() {
    setUp(HTreeChart.Orientation.TOP_DOWN)
    myUi.keyboard.press(getFakeActionKey())
    myUi.mouse.wheel(40, 20, -20)
    assertThat(myRange.length).isWithin(EPSILON).of(HTreeChart.MIN_ZOOM_RANGE_LENGTH)
    assertThat(myRange.min).isWithin(EPSILON).of(39.6)
    assertThat(myRange.max).isWithin(EPSILON).of(40.6)

    // Even larger negative rotation from full range clamps to MIN_ZOOM_RANGE_LENGTH without collapsing or inverting xRange.
    myRange.set(0.0, 100.0)
    myUi.mouse.wheel(40, 20, -25)
    assertThat(myRange.length).isWithin(EPSILON).of(HTreeChart.MIN_ZOOM_RANGE_LENGTH)
    assertThat(myRange.min).isWithin(EPSILON).of(39.6)
    assertThat(myRange.max).isWithin(EPSILON).of(40.6)
  }

  @Test
  fun testChartMouseWheelScrollUp() {
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)
    val step = if (isMac) 8.0 else 10.0

    myUi.mouse.wheel(25, 25, 1)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0 - step)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0 - step)
  }

  @Test
  fun testChartMouseWheelScrollDown() {
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)
    val step = if (isMac) 8.0 else 10.0

    myUi.mouse.wheel(25, 25, -1)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0 + step)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0 + step)
  }

  @Test
  fun testChartHorizontalMouseWheelPansWithoutScrolling() {
    // Zoom in by 2X. Only zoomed-in chart supports horizontal panning.
    myRange.set(10.0, 60.0)
    myUi.keyboard.press(VK_SHIFT) // Shift+wheel == horizontal wheel
    val step = if (isMac) 4.0 else 5.0

    myUi.mouse.wheel(25, 25, 1)
    assertThat(myRange.min).isWithin(EPSILON).of(10.0 + step)
    assertThat(myRange.max).isWithin(EPSILON).of(60.0 + step)

    myUi.mouse.wheel(25, 25, -2)
    assertThat(myRange.min).isWithin(EPSILON).of(10.0 - step)
    assertThat(myRange.max).isWithin(EPSILON).of(60.0 - step)

    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)
  }

  @Test
  fun testChartHorizontalMouseWheelDoesNotZoom() {
    myUi.keyboard.press(getFakeActionKey())
    myUi.keyboard.press(VK_SHIFT) // Shift+wheel == horizontal wheel

    myUi.mouse.wheel(40, 20, -1)

    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
  }

  private fun wheelEvent(
    modifiers: Int = 0,
    scrollType: Int = MouseWheelEvent.WHEEL_UNIT_SCROLL,
    scrollAmount: Int = 3,
    wheelRotation: Int = 1,
    preciseWheelRotation: Double = 1.0,
  ) =
    MouseWheelEvent(
      myChart,
      MouseWheelEvent.MOUSE_WHEEL,
      0L,
      modifiers,
      25,
      25,
      0,
      0,
      0,
      false,
      scrollType,
      scrollAmount,
      wheelRotation,
      preciseWheelRotation,
    )

  @Test
  fun testChartMouseWheelScalingByPlatform() {
    myRange.set(10.0, 60.0)
    val unitEvent = wheelEvent(modifiers = SHIFT_DOWN_MASK, scrollAmount = 3, wheelRotation = 1, preciseWheelRotation = 1.0)
    assertThat(HTreeChart.wheelScrollDeltaPx(unitEvent, isMac = false)).isWithin(EPSILON).of(30.0)
    assertThat(HTreeChart.wheelScrollDeltaPx(unitEvent, isMac = true)).isWithin(EPSILON).of(8.0)

    // Fractional preciseWheelRotation (e.g. smooth touchpad with wheelRotation == 0) is preserved.
    val fractionalEvent = wheelEvent(modifiers = SHIFT_DOWN_MASK, scrollAmount = 1, wheelRotation = 0, preciseWheelRotation = 0.25)
    assertThat(HTreeChart.wheelScrollDeltaPx(fractionalEvent, isMac = false)).isWithin(EPSILON).of(2.5)
    assertThat(HTreeChart.wheelScrollDeltaPx(fractionalEvent, isMac = true)).isWithin(EPSILON).of(2.0)

    // scrollAmount is ignored when scrollType is not WHEEL_UNIT_SCROLL.
    val blockEvent = wheelEvent(modifiers = SHIFT_DOWN_MASK, scrollType = MouseWheelEvent.WHEEL_BLOCK_SCROLL, scrollAmount = 3)
    assertThat(HTreeChart.wheelScrollDeltaPx(blockEvent, isMac = false)).isWithin(EPSILON).of(10.0)

    // Horizontal pan scales by platform without scrolling vertically.
    myChart.dispatchEvent(unitEvent)
    val expectedXShift = if (isMac) 4.0 else 15.0
    assertThat(myRange.min).isWithin(EPSILON).of(10.0 + expectedXShift)
    assertThat(myRange.max).isWithin(EPSILON).of(60.0 + expectedXShift)
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(10.0)

    // Vertical scroll uses the same platform scaling without panning horizontally.
    myChart.size = Dimension(100, 20)
    myChart.yRange.set(0.0, 0.0)
    myChart.dispatchEvent(wheelEvent(scrollAmount = 3, wheelRotation = -1, preciseWheelRotation = -1.0))
    val expectedYShift = if (isMac) 8.0 else 30.0
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(expectedYShift)
    assertThat(myChart.yRange.max).isWithin(EPSILON).of(expectedYShift)
    assertThat(myRange.min).isWithin(EPSILON).of(10.0 + expectedXShift)
    assertThat(myRange.max).isWithin(EPSILON).of(60.0 + expectedXShift)
  }

  @Test
  fun testUpdateUIResetsCanvas() {
    // Render once to populate canvas
    myUi.render()
    myChart.updateUI()
    // Verify render succeeds after updateUI without error
    myUi.render()
  }

  @Test
  fun testNodeHeightFollowsFont() {
    val largerFont = myChart.font.deriveFont(myChart.font.size2D * 2)

    myChart.font = largerFont

    assertThat(myChart.maximumHeight).isEqualTo(expectedMaximumHeight(largerFont))
    assertThat(myChart.maximumHeight).isGreaterThan(myTotalHeight)
    assertThat(myChart.preferredSize.height).isEqualTo(myChart.maximumHeight)
  }

  @Test
  fun testUpdateUIKeepsFont() {
    val customFont = myChart.font.deriveFont(myChart.font.size2D * 2)
    myChart.font = customFont

    myChart.updateUI()

    assertThat(myChart.font).isSameAs(customFont)
    assertThat(myChart.maximumHeight).isEqualTo(expectedMaximumHeight(customFont))
  }

  @Test
  fun testSmallerFontKeepsScrollPositionWithinContent() {
    // Scroll to the bottom of the content.
    val bottom = (myChart.maximumHeight - myViewHeight).toDouble()
    myChart.yRange.set(bottom, bottom)

    myChart.font = myChart.font.deriveFont(myChart.font.size2D / 2)

    val newBottom = max(0, myChart.maximumHeight - myViewHeight).toDouble()
    assertThat(myChart.yRange.min).isWithin(EPSILON).of(newBottom)
  }

  @Test
  fun testZoomInAndOutAnchoredAtCursor() {
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)

    // Zoom in by 2x around x = 40 (value 40.0 stays at 40% of viewport).
    myChart.zoom(40.0, 0.5)
    assertThat(myRange.min).isWithin(EPSILON).of(20.0)
    assertThat(myRange.max).isWithin(EPSILON).of(70.0)

    // Zoom back out by 2x around the same anchor restores exact range.
    myChart.zoom(40.0, 2.0)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
  }

  @Test
  fun testZoomOutClampsToGlobalXRangePreservingDuration() {
    // Near left edge: overflow on left shifts into right.
    myRange.set(5.0, 55.0)
    myChart.zoom(80.0, 1.5)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(75.0)

    // Near right edge: overflow on right shifts into left.
    myRange.set(45.0, 95.0)
    myChart.zoom(20.0, 1.5)
    assertThat(myRange.min).isWithin(EPSILON).of(25.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)

    // Exceeding full range clamps to globalXRange.
    myRange.set(10.0, 90.0)
    myChart.zoom(50.0, 5.0)
    assertThat(myRange.min).isWithin(EPSILON).of(0.0)
    assertThat(myRange.max).isWithin(EPSILON).of(100.0)
  }

  @Test
  fun testZoomInRespectsMinimumRangeLength() {
    myChart.zoom(40.0, 1e-9)
    assertThat(myRange.length).isWithin(EPSILON).of(HTreeChart.MIN_ZOOM_RANGE_LENGTH)
    assertThat(myRange.min).isWithin(EPSILON).of(39.6)
    assertThat(myRange.max).isWithin(EPSILON).of(40.6)

    // Further zoom in is a no-op and never collapses or expands a sub-minimum range.
    myChart.zoom(40.0, 0.5)
    assertThat(myRange.length).isWithin(EPSILON).of(HTreeChart.MIN_ZOOM_RANGE_LENGTH)
    myRange.set(40.0, 40.5)
    myChart.zoom(40.0, 0.5)
    assertThat(myRange.length).isWithin(EPSILON).of(0.5)
  }

  @Test
  fun testZoomIgnoresInvalidInputs() {
    myRange.set(10.0, 60.0)
    myChart.zoom(50.0, 0.0)
    myChart.zoom(50.0, 1.0)
    myChart.zoom(50.0, -1.0)
    myChart.zoom(50.0, Double.NaN)
    myChart.zoom(50.0, Double.POSITIVE_INFINITY)
    myChart.zoom(Double.NaN, 0.5)
    assertThat(myRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myRange.max).isWithin(EPSILON).of(60.0)

    myChart.size = Dimension(0, myViewHeight)
    myChart.zoom(50.0, 0.5)
    assertThat(myRange.min).isWithin(EPSILON).of(10.0)
    assertThat(myRange.max).isWithin(EPSILON).of(60.0)
  }

  class FakeRenderer : DefaultHRenderer<String>() {
    override fun getFillColor(nodeData: String) = Color.white

    override fun generateFittingText(nodeData: String, rect: Rectangle2D, fontMetrics: FontMetrics) = ""
  }

  companion object {
    private val EPSILON = 1e-3
    private const val TREE_HEIGHT = 4
  }
}
