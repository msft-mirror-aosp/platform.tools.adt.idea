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
package com.android.tools.idea.markdown.mermaid

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import com.github.weisj.jsvg.parser.LoaderContext
import com.github.weisj.jsvg.parser.SVGLoader
import com.github.weisj.jsvg.parser.resources.ResourcePolicy
import com.github.weisj.jsvg.view.ViewBox
import java.awt.Color
import java.awt.Component
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Rasterizes plain SVG (such as the output of [PeleSvgThemer]) with JSVG, the SVG library the IntelliJ Platform uses for its icons.
 *
 * External resources are never loaded.
 */
object MermaidRasterizer {
  /** Upper bound on the size of a rendered image (about 32 MB as ARGB); larger diagrams are rasterized at a lower scale. */
  const val MAX_PIXELS = 8_000_000

  private val loaderContext: LoaderContext by lazy { LoaderContext.builder().externalResourcePolicy(ResourcePolicy.DENY_ALL).build() }
  private val renderLock = Any()

  /**
   * Draws [svg] into a transparent image [scale] times its intrinsic size (typically the screen density, so the image is crisp when shown
   * at the SVG's size in dp). Returns null if the SVG could not be parsed.
   */
  // A plain bitmap at an explicit scale is intended here (it becomes a Compose ImageBitmap), not a HiDPI-aware AWT image.
  @Suppress("UndesirableClassUsage")
  fun rasterize(svg: String, scale: Float): BufferedImage? {
    if (!scale.isFinite()) return null
    val document = SVGLoader().load(ByteArrayInputStream(svg.toByteArray(Charsets.UTF_8)), null, loaderContext) ?: return null
    val size = document.size()
    if (size.width <= 0f || size.height <= 0f) return null

    var effectiveScale = scale.toDouble().coerceAtLeast(0.1)
    val pixels = size.width * size.height * effectiveScale * effectiveScale
    if (pixels > MAX_PIXELS) effectiveScale *= sqrt(MAX_PIXELS / pixels)

    val width = ceil(size.width * effectiveScale).toInt().coerceAtLeast(1)
    val height = ceil(size.height * effectiveScale).toInt().coerceAtLeast(1)
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
      graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
      graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
      graphics.scale(effectiveScale, effectiveScale)
      // JSVG's FontResolver and AWTSVGFont keep unsynchronized static/shared HashMap caches, so concurrent document.render() calls race.
      synchronized(renderLock) { document.render(null as Component?, graphics, ViewBox(0f, 0f, size.width, size.height)) }
    } finally {
      graphics.dispose()
    }
    return image
  }

  /**
   * Composites [image] onto an opaque [backgroundRgb] (`0xRRGGBB` or `0xAARRGGBB`) [BufferedImage], suitable for copying to the clipboard
   * so dark- or light-themed diagrams keep their background contrast when pasted into external apps.
   */
  @Suppress("UndesirableClassUsage", "UseJBColor")
  fun toOpaqueImage(image: ImageBitmap, backgroundRgb: Int): BufferedImage {
    val awtImage = image.toAwtImage()
    val out = BufferedImage(awtImage.width.coerceAtLeast(1), awtImage.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
    val graphics = out.createGraphics()
    try {
      graphics.color = Color(backgroundRgb and 0xFFFFFF)
      graphics.fillRect(0, 0, out.width, out.height)
      graphics.drawImage(awtImage, 0, 0, null)
    } finally {
      graphics.dispose()
    }
    return out
  }
}
