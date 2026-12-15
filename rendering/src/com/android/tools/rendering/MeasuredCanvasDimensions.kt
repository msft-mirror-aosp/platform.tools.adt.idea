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
package com.android.tools.rendering

import com.android.ide.common.rendering.HardwareConfigHelper
import com.android.ide.common.rendering.api.SessionParams.RenderingMode.SizeAction
import com.android.ide.common.rendering.api.ViewInfo
import com.android.resources.ScreenOrientation
import com.android.tools.configurations.Configuration
import java.awt.Dimension

/** Computes the bounding-box dimensions of [views], or returns [fallback] when [views] is null or empty. */
fun viewBoundsDimensions(views: List<ViewInfo>?, fallback: Dimension): Dimension {
  if (views.isNullOrEmpty()) return fallback
  var minLeft = Int.MAX_VALUE
  var minTop = Int.MAX_VALUE
  var maxRight = Int.MIN_VALUE
  var maxBottom = Int.MIN_VALUE
  for (view in views) {
    minLeft = minOf(minLeft, view.left)
    minTop = minOf(minTop, view.top)
    maxRight = maxOf(maxRight, view.right)
    maxBottom = maxOf(maxBottom, view.bottom)
  }
  return Dimension((maxRight - minLeft).coerceAtLeast(0), (maxBottom - minTop).coerceAtLeast(0))
}

/**
 * Computes the measured render canvas dimensions for [renderResult] under [configuration], matching LayoutLib's buffer sizing.
 *
 * Uses [RenderResult.getSystemRootViews] bounds when available, and falls back to [HardwareConfigHelper], [RenderResult.getRenderingMode],
 * and [RenderResult.getRootViews] bounds/origin for undecorated or Wear renders where `systemRootViews` is empty.
 */
fun measuredCanvasDimensions(configuration: Configuration?, renderResult: RenderResult): Dimension {
  val systemRootViews = renderResult.systemRootViews
  if (!systemRootViews.isNullOrEmpty()) {
    return viewBoundsDimensions(systemRootViews, renderResult.rootViewDimensions)
  }
  val device = configuration?.device
  val renderingMode = renderResult.renderingMode
  if (device == null || renderingMode == null) {
    return renderResult.rootViewDimensions
  }
  val rootViews = renderResult.rootViews
  val rootDims = viewBoundsDimensions(rootViews, renderResult.rootViewDimensions)
  val hasContent = rootDims.width > 0 && rootDims.height > 0 && !rootViews.isNullOrEmpty()
  val minLeft = if (hasContent) rootViews.minOf { it.left }.coerceAtLeast(0) else 0
  val minTop = if (hasContent) rootViews.minOf { it.top }.coerceAtLeast(0) else 0
  val contentWidth = minLeft + rootDims.width
  val contentHeight = minTop + rootDims.height
  val orientation = configuration.fullConfig.screenOrientationQualifier?.value ?: ScreenOrientation.PORTRAIT
  val hardwareConfig = HardwareConfigHelper(device).apply { setOrientation(orientation) }.config
  val screenWidth = hardwareConfig.screenWidth.coerceAtLeast(1)
  val screenHeight = hardwareConfig.screenHeight.coerceAtLeast(1)
  return Dimension(
    renderingMode.horizAction.resolveDimension(screenWidth, contentWidth),
    renderingMode.vertAction.resolveDimension(screenHeight, contentHeight),
  )
}

private fun SizeAction.resolveDimension(screenDim: Int, contentDim: Int): Int =
  when (this) {
    SizeAction.KEEP -> screenDim
    SizeAction.EXPAND -> maxOf(screenDim, contentDim)
    SizeAction.SHRINK -> maxOf(1, contentDim)
  }
