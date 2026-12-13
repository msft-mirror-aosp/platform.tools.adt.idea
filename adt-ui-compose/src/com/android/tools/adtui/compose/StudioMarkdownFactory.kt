/*
 * Copyright (C) 2024 The Android Open Source Project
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

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.intellij.ui.JBColor
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.intui.markdown.bridge.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.default
import org.jetbrains.jewel.markdown.extensions.MarkdownRendererExtension
import org.jetbrains.jewel.markdown.rendering.InlineMarkdownRenderer
import org.jetbrains.jewel.markdown.rendering.InlinesStyling
import org.jetbrains.jewel.markdown.rendering.MarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling

@OptIn(ExperimentalJewelApi::class)
internal object StudioMarkdownFactory : MarkdownFactory {

  override fun createStyling(
    baseTextStyle: TextStyle,
    editorTextStyle: TextStyle,
    inlinesStyling: InlinesStyling?,
    blockVerticalSpacing: Dp?,
    paragraph: MarkdownStyling.Paragraph?,
    heading: MarkdownStyling.Heading?,
    blockQuote: MarkdownStyling.BlockQuote?,
    code: MarkdownStyling.Code?,
    list: MarkdownStyling.List?,
    image: MarkdownStyling.Image?,
    thematicBreak: MarkdownStyling.ThematicBreak?,
    htmlBlock: MarkdownStyling.HtmlBlock?,
  ): MarkdownStyling {
    val actualInlinesStyling =
      inlinesStyling
        ?: InlinesStyling.create(
          baseTextStyle,
          editorTextStyle.copy(fontSize = baseTextStyle.fontSize * .85, background = inlineCodeBackgroundColor),
        )

    return MarkdownStyling.create(
      baseTextStyle = baseTextStyle,
      editorTextStyle = editorTextStyle,
      inlinesStyling = actualInlinesStyling,
      blockVerticalSpacing = blockVerticalSpacing ?: 16.dp,
      paragraph = paragraph ?: MarkdownStyling.Paragraph.create(actualInlinesStyling),
      heading = heading ?: createHeadingStyling(baseTextStyle, editorTextStyle),
      blockQuote = blockQuote ?: MarkdownStyling.BlockQuote.create(textColor = baseTextStyle.color),
      code = code ?: MarkdownStyling.Code.create(editorTextStyle),
      list = list ?: MarkdownStyling.List.create(baseTextStyle),
      image = image ?: MarkdownStyling.Image.default(),
      thematicBreak = thematicBreak ?: MarkdownStyling.ThematicBreak.create(),
      htmlBlock = htmlBlock ?: MarkdownStyling.HtmlBlock.create(editorTextStyle),
    )
  }

  override fun createDefaultStyling(defaultTextStyle: TextStyle, editorTextStyle: TextStyle): MarkdownStyling =
    MarkdownStyling.create(
      baseTextStyle = defaultTextStyle,
      editorTextStyle = editorTextStyle,
      heading = createHeadingStyling(defaultTextStyle, editorTextStyle),
    )

  override fun createUndecoratedCodeStyling(editorTextStyle: TextStyle, padding: PaddingValues, background: Color): MarkdownStyling.Code =
    MarkdownStyling.Code.create(
      editorTextStyle,
      indented =
        MarkdownStyling.Code.Indented.create(
          editorTextStyle,
          padding = padding,
          background = background,
          scrollsHorizontally = false,
          fillWidth = false,
        ),
      fenced =
        MarkdownStyling.Code.Fenced.create(
          editorTextStyle,
          padding = padding,
          background = background,
          scrollsHorizontally = false,
          fillWidth = false,
        ),
    )

  override fun createBlockRenderer(
    styling: MarkdownStyling,
    extensions: List<MarkdownRendererExtension>,
    inlineRenderer: InlineMarkdownRenderer,
  ): MarkdownBlockRenderer = MarkdownBlockRenderer.create(styling, extensions, inlineRenderer)

  private fun createHeadingStyling(baseTextStyle: TextStyle, editorTextStyle: TextStyle): MarkdownStyling.Heading {
    fun headingTextStyle(fontSizeScale: Double, color: Color = baseTextStyle.color): TextStyle {
      val fontSize = baseTextStyle.fontSize * fontSizeScale
      return baseTextStyle.copy(color = color, fontSize = fontSize, lineHeight = fontSize * 1.25, fontWeight = FontWeight.SemiBold)
    }

    val h1TextStyle = headingTextStyle(2.0)
    val h2TextStyle = headingTextStyle(1.5)
    val h3TextStyle = headingTextStyle(1.25)
    val h4TextStyle = headingTextStyle(1.0)
    val h5TextStyle = headingTextStyle(0.875)
    val h6TextStyle = headingTextStyle(0.85, color = Color(0xFF656d76))

    // Pass both baseTextStyle and inlinesStyling explicitly so Kotlin's $default stub never
    // evaluates Jewel's defaultTextStyle or defaultEditorTextStyle (which load JBR fonts on EDT).
    return MarkdownStyling.Heading(
      h1 =
        MarkdownStyling.Heading.H1.create(
          baseTextStyle = h1TextStyle,
          inlinesStyling = InlinesStyling.create(h1TextStyle, editorTextStyle),
        ),
      h2 =
        MarkdownStyling.Heading.H2.create(
          baseTextStyle = h2TextStyle,
          inlinesStyling = InlinesStyling.create(h2TextStyle, editorTextStyle),
        ),
      h3 =
        MarkdownStyling.Heading.H3.create(
          baseTextStyle = h3TextStyle,
          inlinesStyling = InlinesStyling.create(h3TextStyle, editorTextStyle),
        ),
      h4 =
        MarkdownStyling.Heading.H4.create(
          baseTextStyle = h4TextStyle,
          inlinesStyling = InlinesStyling.create(h4TextStyle, editorTextStyle),
        ),
      h5 =
        MarkdownStyling.Heading.H5.create(
          baseTextStyle = h5TextStyle,
          inlinesStyling = InlinesStyling.create(h5TextStyle, editorTextStyle),
        ),
      h6 =
        MarkdownStyling.Heading.H6.create(
          baseTextStyle = h6TextStyle,
          inlinesStyling = InlinesStyling.create(h6TextStyle, editorTextStyle),
        ),
    )
  }
}

// Copied from org.intellij.plugins.markdown.ui.preview.PreviewLAFThemeStyles#createStylesheet
private val inlineCodeBackgroundColor
  get() =
    if (JBColor.isBright()) {
      Color(red = 212, green = 222, blue = 231, alpha = 255 / 4)
    } else {
      Color(red = 212, green = 222, blue = 231, alpha = 25)
    }
