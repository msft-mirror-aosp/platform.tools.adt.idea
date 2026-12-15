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

import com.android.tools.adtui.chart.hchart.HTreeChart
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.components.Magnificator
import com.intellij.ui.components.ZoomableViewport
import java.awt.LayoutManager
import java.awt.Point
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.math.exp

/**
 * A [JPanel] supporting macOS trackpad pinch-to-zoom via [ZoomableViewport]: opts in on macOS via [getMagnificator], resets each gesture's
 * baseline to `0.0` on [magnificationStarted], and delivers `exp(-delta)` zoom factors (`< 1` zooms in, `> 1` zooms out) anchored at the
 * [magnificationStarted] cursor point.
 */
class PinchZoomPanel(
  layout: LayoutManager,
  private val onZoom: (focalPoint: Point, zoomFactor: Double) -> Unit,
  private val isInZoomArea: (Point) -> Boolean = { true },
  private val onGestureStarted: () -> Unit = {},
  private val onGestureFinished: (netZoomFactor: Double) -> Unit = {},
) : JPanel(layout), ZoomableViewport {

  private var currentMagnificationPoint: Point? = null
  private var lastMagnificationValue = 0.0
  private var didZoom = false

  override fun getMagnificator(): Magnificator? = if (SystemInfo.isMac) NO_OP_MAGNIFICATOR else null

  override fun magnificationStarted(at: Point?) {
    currentMagnificationPoint = at?.let(::Point)?.takeIf(isInZoomArea)
    lastMagnificationValue = 0.0
    didZoom = false
    if (currentMagnificationPoint != null) {
      onGestureStarted()
    }
  }

  override fun magnificationFinished(magnification: Double) {
    val last = lastMagnificationValue
    val zoomed = didZoom
    currentMagnificationPoint = null
    lastMagnificationValue = 0.0
    didZoom = false
    if (zoomed) {
      val netZoomFactor = exp(-last)
      if (netZoomFactor.isFinite() && netZoomFactor > 0.0) {
        onGestureFinished(netZoomFactor)
      }
    }
  }

  override fun magnify(magnification: Double) {
    if (!magnification.isFinite()) return
    val focalPoint = currentMagnificationPoint ?: return

    val delta = magnification - lastMagnificationValue
    if (delta == 0.0) return

    val zoomFactor = exp(-delta)
    if (!zoomFactor.isFinite() || zoomFactor <= 0.0) return

    lastMagnificationValue = magnification
    didZoom = true
    onZoom(focalPoint, zoomFactor)
  }

  companion object {
    private val NO_OP_MAGNIFICATOR = Magnificator { _, at -> at }

    /** Creates a [PinchZoomPanel] that forwards pinch gestures inside [chart] to [HTreeChart.zoom]. */
    @JvmStatic
    fun forHTreeChart(layout: LayoutManager, chart: HTreeChart<*>): PinchZoomPanel {
      lateinit var panel: PinchZoomPanel
      panel =
        PinchZoomPanel(
          layout = layout,
          onZoom = { focalPoint, zoomFactor ->
            chart.zoom(SwingUtilities.convertPoint(panel, focalPoint, chart).x.toDouble(), zoomFactor)
          },
          isInZoomArea = { chart.isVisible && chart.contains(SwingUtilities.convertPoint(panel, it, chart)) },
        )
      return panel
    }
  }
}
