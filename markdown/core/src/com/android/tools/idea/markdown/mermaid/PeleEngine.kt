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

import pele.ParseOptions
import pele.PeleError
import pele.RenderOptions
import pele.parse as peleParse
import pele.render as peleRender

/** Result of rendering Mermaid text with Pele. */
sealed interface PeleResult {
  /**
   * A rendered diagram. [svg] still references Pele's CSS custom properties (see [PeleSvgThemer]); [width] and [height] are in SVG user
   * units (CSS pixels). [diagramType] is Pele's name for the diagram type, such as `flowchart` or `sequence`.
   */
  data class Svg(val svg: String, val width: Double, val height: Double, val diagramType: String?) : PeleResult

  /** The text could not be rendered. [code] is Pele's error code (such as `syntax` or `limit`), when known. */
  data class Error(val message: String, val code: String? = null) : PeleResult
}

/**
 * Renders Mermaid text to SVG with pele-kotlin, the Kotlin port of the [Pele](https://github.com/obsidianmd/pele) Mermaid renderer (see
 * `prebuilts/tools/common/pele/PREBUILT.md`).
 *
 * Pele keeps no state between renders, so this is thread-safe, and diagrams can be rendered concurrently. Pele bounds the work a diagram
 * can ask for (such as its number of edges, its nesting depth and the size of its output), and [MAX_SOURCE_LENGTH] bounds its source.
 */
object PeleEngine {
  /** Mermaid's own default `maxTextSize` is 50,000; diagrams in chat and artifacts are far smaller. */
  const val MAX_SOURCE_LENGTH = 20_000

  /** Matches the IDE's 13sp body/Markdown font size rather than Pele's 16px browser default, so nodes and labels are not oversized. */
  const val DEFAULT_FONT_SIZE = 13.0

  /**
   * A diagram that runs across (such as `flowchart LR`) is redrawn running down when, even after Pele tightens it, it would have to be
   * scaled below this to fit `maxWidth`, which would make its labels unreadable.
   */
  const val MIN_ACROSS_SCALE = 0.5

  /**
   * Pele diagram types whose renderers can redraw a diagram running down instead of across (those that use Pele's `turnToFit`); for any
   * other type, rendering again with `autoDirection` would only repeat the same layout.
   */
  private val TURNABLE_TYPES =
    setOf(
      "agentflow",
      "class",
      "er",
      "eventmodeling",
      "flowchart",
      "gitGraph",
      "ishikawa",
      "journey",
      "mindmap",
      "requirement",
      "state",
      "timeline",
      "usecase",
    )

  /**
   * Renders Mermaid [source] to SVG. Syntax errors and Pele's limits are reported as [PeleResult.Error].
   *
   * When [maxWidth] is given, Pele tightens spacing, wraps long labels, and fits chart widths to it. Pele's own `autoDirection` (which
   * flips any diagram running across that doesn't fit under 640px) is replaced by a readability rule: short horizontal chains stay
   * horizontal and are scaled down slightly, and only diagrams that would need scaling below [MIN_ACROSS_SCALE] are redrawn running down.
   */
  fun render(source: String, maxWidth: Int? = null): PeleResult =
    try {
      // Parsed once, so a diagram drawn again running down is not parsed twice.
      val parsed = peleParse(source, ParseOptions(limit = MAX_SOURCE_LENGTH))
      val options =
        RenderOptions(
          // The diagram is shown as an image, so links and external images could not work anyway.
          links = false,
          images = false,
          limit = MAX_SOURCE_LENGTH,
          fontSize = DEFAULT_FONT_SIZE,
          maxWidth = maxWidth?.toDouble(),
          autoDirection = false,
        )
      var result = peleRender(parsed, options)
      if (maxWidth != null && result.width * MIN_ACROSS_SCALE > maxWidth && result.type in TURNABLE_TYPES) {
        // Flips diagrams that run across and don't fit maxWidth.
        val down = peleRender(parsed, options.copy(autoDirection = true, directionBreakpoint = maxWidth + 1.0))
        if (down.width < result.width) result = down
      }
      PeleResult.Svg(svg = result.svg, width = result.width, height = result.height, diagramType = result.type)
    } catch (e: PeleError) {
      PeleResult.Error(message = e.message, code = e.code.wireName)
    }
}
