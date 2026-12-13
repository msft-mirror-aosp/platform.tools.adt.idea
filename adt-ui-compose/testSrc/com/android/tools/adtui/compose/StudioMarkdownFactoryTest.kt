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
@file:Suppress("UnstableApiUsage")

package com.android.tools.adtui.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import javax.swing.UIDefaults
import javax.swing.UIManager
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalJewelApi::class)
class StudioMarkdownFactoryTest {
  @get:Rule val applicationRule = ApplicationRule()

  private val defaultTextStyle = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, color = Color.Blue)
  private val editorTextStyle = TextStyle(fontFamily = FontFamily.Cursive, fontSize = 12.sp, color = Color.Green)

  @Test
  fun createDefaultStylingPropagatesStylesWithoutLabelFontLookup() {
    val styling = assertNoLabelFontLookup { StudioMarkdownFactory.createDefaultStyling(defaultTextStyle, editorTextStyle) }

    assertThat(styling.paragraph.inlinesStyling.textStyle.fontFamily).isEqualTo(FontFamily.SansSerif)
    assertThat(styling.paragraph.inlinesStyling.inlineCode.fontFamily).isEqualTo(FontFamily.Cursive)
    assertThat(styling.code.indented.editorTextStyle.fontFamily).isEqualTo(FontFamily.Cursive)
    assertThat(styling.code.fenced.editorTextStyle.fontFamily).isEqualTo(FontFamily.Cursive)
    assertHeadingStyling(styling.heading, defaultTextStyle, editorTextStyle)
  }

  @Test
  fun createStylingPropagatesStylesWithoutLabelFontLookup() {
    val styling = assertNoLabelFontLookup {
      StudioMarkdownFactory.createStyling(baseTextStyle = defaultTextStyle, editorTextStyle = editorTextStyle)
    }

    assertThat(styling.paragraph.inlinesStyling.textStyle.fontFamily).isEqualTo(FontFamily.SansSerif)
    assertThat(styling.paragraph.inlinesStyling.inlineCode.fontFamily).isEqualTo(FontFamily.Cursive)
    assertThat(styling.code.indented.editorTextStyle.fontFamily).isEqualTo(FontFamily.Cursive)
    assertThat(styling.code.fenced.editorTextStyle.fontFamily).isEqualTo(FontFamily.Cursive)
    assertHeadingStyling(styling.heading, defaultTextStyle, editorTextStyle)
  }

  @Test
  fun createStylingPreservesExplicitHeading() {
    val customHeading = StudioMarkdownFactory.createDefaultStyling(defaultTextStyle, editorTextStyle).heading
    val styling = assertNoLabelFontLookup {
      StudioMarkdownFactory.createStyling(baseTextStyle = defaultTextStyle, editorTextStyle = editorTextStyle, heading = customHeading)
    }

    assertThat(styling.heading).isSameAs(customHeading)
  }

  private fun assertHeadingStyling(heading: MarkdownStyling.Heading, baseTextStyle: TextStyle, editorTextStyle: TextStyle) {
    val expectedLevels =
      listOf(
        Triple(heading.h1, baseTextStyle.fontSize * 2, baseTextStyle.color),
        Triple(heading.h2, baseTextStyle.fontSize * 1.5, baseTextStyle.color),
        Triple(heading.h3, baseTextStyle.fontSize * 1.25, baseTextStyle.color),
        Triple(heading.h4, baseTextStyle.fontSize, baseTextStyle.color),
        Triple(heading.h5, baseTextStyle.fontSize * .875, baseTextStyle.color),
        Triple(heading.h6, baseTextStyle.fontSize * .85, Color(0xFF656d76)),
      )

    for ((level, expectedFontSize, expectedColor) in expectedLevels) {
      assertHeadingLevel(level, expectedFontSize, expectedColor, baseTextStyle.fontFamily, editorTextStyle.fontFamily)
    }

    assertThat(heading.h1.underlineWidth).isEqualTo(1.dp)
    assertThat(heading.h2.underlineWidth).isEqualTo(1.dp)
    assertThat(heading.h3.underlineWidth).isEqualTo(0.dp)
    assertThat(heading.h4.underlineWidth).isEqualTo(0.dp)
    assertThat(heading.h5.underlineWidth).isEqualTo(0.dp)
    assertThat(heading.h6.underlineWidth).isEqualTo(0.dp)
  }

  private fun assertHeadingLevel(
    heading: MarkdownStyling.Heading.HN,
    expectedFontSize: TextUnit,
    expectedColor: Color,
    expectedBaseFontFamily: FontFamily?,
    expectedEditorFontFamily: FontFamily?,
  ) {
    val inlines = heading.inlinesStyling
    assertThat(inlines.textStyle.fontFamily).isEqualTo(expectedBaseFontFamily)
    assertThat(inlines.textStyle.fontSize).isEqualTo(expectedFontSize)
    assertThat(inlines.textStyle.lineHeight).isEqualTo(expectedFontSize * 1.25)
    assertThat(inlines.textStyle.fontWeight).isEqualTo(FontWeight.SemiBold)
    assertThat(inlines.textStyle.color).isEqualTo(expectedColor)
    assertThat(inlines.inlineCode.fontFamily).isEqualTo(expectedEditorFontFamily)
    assertThat(inlines.inlineCode.fontSize).isEqualTo(expectedFontSize * .85)
    assertThat(inlines.inlineHtml.fontFamily).isEqualTo(expectedEditorFontFamily)
  }

  private inline fun <T> assertNoLabelFontLookup(block: () -> T): T {
    // UIManager.put operates solely on developer defaults (UIDefaults.put delegates to
    // Hashtable.put/remove), returning the raw prior developer-default entry (or null if absent)
    // without resolving MultiUIDefaults/LookAndFeelDefaults or evaluating ActiveValue/LazyValue.
    val previousDeveloperDefault =
      UIManager.put(
        "Label.font",
        object : UIDefaults.ActiveValue {
          override fun createValue(table: UIDefaults?): Any = throw AssertionError("Unexpected UIManager.getFont(\"Label.font\") lookup")
        },
      )
    return try {
      block()
    } finally {
      // Passing null removes the entry from developer defaults without modifying LookAndFeelDefaults.
      UIManager.put("Label.font", previousDeveloperDefault)
    }
  }
}
