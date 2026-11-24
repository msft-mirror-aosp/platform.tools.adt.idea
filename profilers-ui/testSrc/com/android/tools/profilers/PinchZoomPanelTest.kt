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
package com.android.tools.profilers

import com.android.tools.adtui.chart.hchart.DefaultHRenderer
import com.android.tools.adtui.chart.hchart.HTreeChart
import com.android.tools.adtui.model.DefaultHNode
import com.android.tools.adtui.model.Range
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.SystemInfo
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FontMetrics
import java.awt.Point
import java.awt.geom.Rectangle2D
import javax.swing.JPanel
import kotlin.math.exp
import kotlin.math.ln
import org.junit.Test

class PinchZoomPanelTest {
  @Test
  fun magnificatorOptInMatchesPlatform() {
    val panel = PinchZoomPanel(BorderLayout(), onZoom = { _, _ -> })
    if (SystemInfo.isMac) {
      assertThat(panel.getMagnificator()).isNotNull()
    } else {
      assertThat(panel.getMagnificator()).isNull()
    }
  }

  @Test
  fun magnifyAppliesFirstEventFromZeroBaselineAndDeliversNetZoomFactorOnFinish() {
    val zoomEvents = mutableListOf<Pair<Point, Double>>()
    val finishedFactors = mutableListOf<Double>()
    val panel =
      PinchZoomPanel(
        layout = BorderLayout(),
        onZoom = { point, factor -> zoomEvents.add(point to factor) },
        onGestureFinished = { finishedFactors.add(it) },
      )

    val anchor = Point(42, 17)
    panel.magnificationStarted(anchor)
    // Mutating the caller's Point after start does not alter the captured focal point.
    anchor.setLocation(0, 0)

    // First non-zero event zooms immediately from the 0.0 baseline (pinch out -> zoom in, factor < 1).
    panel.magnify(0.4)
    assertThat(zoomEvents).hasSize(1)
    assertThat(zoomEvents[0].first).isEqualTo(Point(42, 17))
    assertThat(zoomEvents[0].second).isWithin(1e-9).of(exp(-0.4))

    // Pinch back in past baseline -> zoom out (factor > 1), with tiny opposite jitter on lift.
    panel.magnify(-0.6)
    panel.magnify(-0.599)
    assertThat(zoomEvents).hasSize(3)
    assertThat(zoomEvents[1].second).isWithin(1e-9).of(exp(1.0))

    // onGestureFinished reports net factor across the whole gesture (> 1.0 despite final +0.001 jitter).
    panel.magnificationFinished(-0.599)
    assertThat(finishedFactors).hasSize(1)
    assertThat(finishedFactors[0]).isWithin(1e-9).of(exp(0.599))
  }

  @Test
  fun gestureWithoutValidZoomDoesNotInvokeCallbacks() {
    var zoomed = false
    var finished = false
    val panel =
      PinchZoomPanel(
        layout = BorderLayout(),
        onZoom = { _, _ -> zoomed = true },
        onGestureFinished = { finished = true },
      )

    // Orphan magnify without magnificationStarted is ignored.
    panel.magnify(0.5)
    panel.magnificationFinished(0.5)
    assertThat(zoomed).isFalse()
    assertThat(finished).isFalse()

    // Gesture with no magnification change (e.g. macOS two-finger scroll).
    panel.magnificationStarted(Point(10, 10))
    panel.magnificationFinished(0.0)
    assertThat(zoomed).isFalse()
    assertThat(finished).isFalse()

    // Zero-delta, non-finite, and exp-overflow/underflow magnification values are ignored.
    panel.magnificationStarted(Point(10, 10))
    panel.magnify(0.0)
    panel.magnify(Double.NaN)
    panel.magnify(Double.POSITIVE_INFINITY)
    panel.magnify(Double.NEGATIVE_INFINITY)
    panel.magnify(1000.0)
    panel.magnify(-1000.0)
    panel.magnificationFinished(0.0)
    assertThat(zoomed).isFalse()
    assertThat(finished).isFalse()
  }

  @Test
  fun gestureOutsideZoomAreaOrWithoutStartPointIsIgnored() {
    var started = false
    var zoomed = false
    var finished = false
    val panel =
      PinchZoomPanel(
        layout = BorderLayout(),
        onZoom = { _, _ -> zoomed = true },
        isInZoomArea = { it.x in 0 until 100 && it.y in 0 until 50 },
        onGestureStarted = { started = true },
        onGestureFinished = { finished = true },
      )

    // Focal point outside zoom area.
    panel.magnificationStarted(Point(50, 60))
    panel.magnify(0.5)
    panel.magnificationFinished(0.5)
    assertThat(started).isFalse()
    assertThat(zoomed).isFalse()
    assertThat(finished).isFalse()

    // Null start point.
    panel.magnificationStarted(null)
    panel.magnify(0.5)
    panel.magnificationFinished(0.5)
    assertThat(started).isFalse()
    assertThat(zoomed).isFalse()
    assertThat(finished).isFalse()
  }

  @Test
  fun forHTreeChartConvertsCoordinatesAndRespectsChartBounds() {
    val xRange = Range(0.0, 100.0)
    val chart =
      HTreeChart.Builder(
          DefaultHNode<String>("root", 0, 100),
          xRange,
          object : DefaultHRenderer<String>() {
            override fun getFillColor(nodeData: String) = Color.WHITE

            override fun generateFittingText(nodeData: String, rect: Rectangle2D, fontMetrics: FontMetrics) = ""
          },
        )
        .setGlobalXRange(Range(0.0, 100.0))
        .build()

    val panel = PinchZoomPanel.forHTreeChart(BorderLayout(), chart)
    panel.add(JPanel().apply { preferredSize = Dimension(50, 200) }, BorderLayout.WEST)
    panel.add(JPanel().apply { preferredSize = Dimension(250, 30) }, BorderLayout.NORTH)
    panel.add(chart, BorderLayout.CENTER)
    panel.setSize(250, 200)
    panel.doLayout()
    assertThat(chart.x).isEqualTo(50)
    assertThat(chart.y).isEqualTo(30)
    assertThat(chart.width).isEqualTo(200)

    // Pinch inside chart at panel x = 90 -> chart-local x = 40 (20% of chart width = value 20.0).
    // Zooming in by 2x (delta = ln(2)) keeps 20.0 anchored at 20%: range becomes [10.0, 60.0].
    panel.magnificationStarted(Point(90, 50))
    panel.magnify(ln(2.0))
    panel.magnificationFinished(ln(2.0))
    assertThat(xRange.min).isWithin(1e-3).of(10.0)
    assertThat(xRange.max).isWithin(1e-3).of(60.0)

    // Pinch over left/top margins outside chart is ignored.
    panel.magnificationStarted(Point(25, 50))
    panel.magnify(0.5)
    panel.magnificationFinished(0.5)
    assertThat(xRange.min).isWithin(1e-6).of(10.0)
    assertThat(xRange.max).isWithin(1e-6).of(60.0)

    // Pinch when chart is hidden is ignored.
    chart.isVisible = false
    panel.magnificationStarted(Point(90, 50))
    panel.magnify(0.5)
    panel.magnificationFinished(0.5)
    assertThat(xRange.min).isWithin(1e-6).of(10.0)
    assertThat(xRange.max).isWithin(1e-6).of(60.0)
  }
}
