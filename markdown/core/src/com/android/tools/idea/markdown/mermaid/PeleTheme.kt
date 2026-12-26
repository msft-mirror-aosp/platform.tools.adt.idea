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

import com.intellij.openapi.diagnostic.ControlFlowException
import java.awt.AWTError
import java.awt.GraphicsEnvironment
import kotlin.coroutines.cancellation.CancellationException

/**
 * The colors and fonts substituted for Pele's public CSS custom properties (`--pele-bg`, `--pele-fg`, and so on; see
 * https://pele.run/theming). Colors are CSS color strings, normally `#rrggbb`.
 *
 * [background] must match whatever is drawn behind the diagram: Pele fills edge-label backgrounds with it to mask the lines underneath.
 *
 * [fontFamily] and [monoFontFamily] default to [PeleFonts], looked up when the theme is applied rather than when it is created, since
 * listing the installed fonts can be slow (and themes are created in composition).
 */
data class PeleTheme(
  val background: String,
  val foreground: String,
  val muted: String,
  val line: String,
  val surface: String,
  val surfaceAlt: String,
  val border: String,
  val accent: String,
  val critical: String,
  val series: List<String>,
  val fontFamily: String? = null,
  val monoFontFamily: String? = null,
) {
  /** The CSS custom properties for this theme, keyed by property name. */
  fun cssVariables(): Map<String, String> = buildMap {
    put("--pele-bg", background)
    put("--pele-fg", foreground)
    put("--pele-muted", muted)
    put("--pele-line", line)
    put("--pele-surface", surface)
    put("--pele-surface-alt", surfaceAlt)
    put("--pele-border", border)
    put("--pele-accent", accent)
    put("--pele-critical", critical)
    series.forEachIndexed { index, color -> put("--pele-series-${index + 1}", color) }
    put("--pele-font", fontFamily ?: PeleFonts.sansSerif)
    put("--pele-font-mono", monoFontFamily ?: PeleFonts.monospace)
  }

  companion object {
    /** Pele's own light palette. */
    val LIGHT =
      PeleTheme(
        background = "#ffffff",
        foreground = "#1f1f1f",
        muted = "#6e6e6e",
        line = "#1f1f1f",
        surface = "#f3f3f3",
        surfaceAlt = "#e6e6e6",
        border = "#8a8a8a",
        accent = "#5b7bd5",
        critical = "#e45756",
        series = listOf("#3574f0", "#5fb865", "#e08855", "#a571e6", "#2eb6b1", "#e55765", "#d6ae58", "#8c8c8c"),
      )

    /** A dark palette in the same spirit. */
    val DARK =
      PeleTheme(
        background = "#1e1f22",
        foreground = "#dfe1e5",
        muted = "#868a91",
        line = "#dfe1e5",
        surface = "#2b2d30",
        surfaceAlt = "#393b40",
        border = "#6f737a",
        accent = "#548af7",
        critical = "#db5c5c",
        series = listOf("#548af7", "#5fad65", "#e08855", "#b189f5", "#2eb6b1", "#db5c5c", "#d6ae58", "#9da0a8"),
      )
  }
}

/**
 * Fonts to draw diagram text in. Pele measures labels with a table of Arial character widths when, as here, there is no browser canvas, so
 * text is drawn in Arial or a font with the same metrics, when one is installed, to make labels fit their boxes.
 */
object PeleFonts {
  private val SANS_SERIF_CANDIDATES = listOf("Arial", "Helvetica", "Liberation Sans", "Arimo")
  private val MONOSPACE_CANDIDATES = listOf("JetBrains Mono", "Menlo", "Consolas", "DejaVu Sans Mono")

  private val installed: Set<String> by lazy {
    try {
      GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toSet()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (e is ControlFlowException) throw e
      emptySet()
    } catch (_: AWTError) {
      emptySet()
    }
  }

  /** The first installed Arial-compatible family, or the logical `SansSerif` font. */
  val sansSerif: String by lazy { SANS_SERIF_CANDIDATES.firstOrNull { it in installed } ?: "SansSerif" }

  /** The first installed monospace family from a list of common ones, or the logical `Monospaced` font. */
  val monospace: String by lazy { MONOSPACE_CANDIDATES.firstOrNull { it in installed } ?: "Monospaced" }
}
