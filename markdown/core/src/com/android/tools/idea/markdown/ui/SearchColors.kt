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
package com.android.tools.idea.markdown.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import org.jetbrains.jewel.foundation.theme.JewelTheme

object SearchColors {
  /**
   * Resolves and caches search highlight styles using [JewelTheme.instanceUuid] to avoid repeated [EditorColorsManager] lookups during
   * recomposition or rendering passes.
   */
  @Composable
  fun rememberSearchHighlightStyles(): Pair<SpanStyle, SpanStyle> {
    val focused = remember(JewelTheme.instanceUuid) { getSearchHighlightStyle(isFocused = true) }
    val unfocused = remember(JewelTheme.instanceUuid) { getSearchHighlightStyle(isFocused = false) }
    return Pair(focused, unfocused)
  }

  fun getSearchHighlightStyle(isFocused: Boolean): SpanStyle {
    val bgColor =
      ApplicationManager.getApplication()?.let {
        EditorColorsManager.getInstance().globalScheme.getAttributes(EditorColors.TEXT_SEARCH_RESULT_ATTRIBUTES)?.backgroundColor
      }
    val baseColor = if (bgColor != null) Color(bgColor.rgb) else Color(0xFFFF9900L)
    return if (isFocused) {
      SpanStyle(background = baseColor, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)
    } else {
      SpanStyle(background = baseColor.copy(alpha = 0.4f))
    }
  }
}
