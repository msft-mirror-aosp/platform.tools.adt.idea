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

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.markdown.extensions.markdownStyling
import org.jetbrains.jewel.markdown.rendering.InlinesStyling
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import org.jetbrains.jewel.ui.theme.textAreaStyle

/**
 * Shared source of truth for Android Studio's Compose Markdown styling, honoring [JewelTheme] and an optional [fontSize] override (such as
 * the user's configured Markdown preview font size).
 */
@OptIn(ExperimentalJewelApi::class)
object StudioMarkdownStyling {

  @Composable
  fun create(
    baseStyle: MarkdownStyling = JewelTheme.markdownStyling,
    fontSize: TextUnit = TextUnit.Unspecified,
    editorTextStyle: TextStyle = JewelTheme.editorTextStyle,
    defaultTextStyle: TextStyle = JewelTheme.defaultTextStyle,
    codeBlockPadding: PaddingValues = PaddingValues(8.dp),
    onUrlClick: ((String) -> Unit)? = null,
  ): MarkdownStyling {
    val disableLinks = onUrlClick == null
    val borderColor = JewelTheme.textAreaStyle.colors.border
    return remember(baseStyle, fontSize, editorTextStyle, defaultTextStyle, codeBlockPadding, disableLinks, borderColor) {
      createStyling(
        baseStyle = baseStyle,
        fontSize = fontSize,
        editorTextStyle = editorTextStyle,
        defaultTextStyle = defaultTextStyle,
        codeBlockPadding = codeBlockPadding,
        disableLinks = disableLinks,
        borderColor = borderColor,
      )
    }
  }

  private fun createStyling(
    baseStyle: MarkdownStyling,
    fontSize: TextUnit,
    editorTextStyle: TextStyle,
    defaultTextStyle: TextStyle,
    codeBlockPadding: PaddingValues,
    disableLinks: Boolean,
    borderColor: Color,
  ): MarkdownStyling {
    // Clear explicit text color so BlockQuote and GitHubAlert LocalContentColor overrides take effect (matching Jewel's bridge styling).
    val uncoloredDefaultTextStyle = defaultTextStyle.copy(color = Color.Unspecified)
    val effectiveTextStyle =
      if (fontSize.isSpecified) {
        uncoloredDefaultTextStyle.copy(fontSize = fontSize, lineHeight = fontSize * 1.45f)
      } else {
        uncoloredDefaultTextStyle
      }
    val effectiveEditorTextStyle =
      if (fontSize.isSpecified) {
        editorTextStyle.copy(fontSize = fontSize * 0.92f, lineHeight = fontSize * 1.35f)
      } else {
        editorTextStyle
      }
    val defaultHeadingPadding = PaddingValues(top = 10.dp, bottom = 4.dp)

    fun InlinesStyling.scaled(
      scale: Float,
      weight: FontWeight? = null,
      disableLinks: Boolean = false,
    ): InlinesStyling {
      val inheritedColor = textStyle.color.takeIf { it.isSpecified } ?: Color.Unspecified
      val scaledTextStyle =
        if (effectiveTextStyle.fontSize.isSpecified) {
          val scaledSize = effectiveTextStyle.fontSize * scale
          effectiveTextStyle.copy(
            color = inheritedColor,
            fontSize = scaledSize,
            lineHeight = scaledSize * 1.4f,
            fontWeight = weight ?: effectiveTextStyle.fontWeight,
          )
        } else {
          effectiveTextStyle.copy(color = inheritedColor, fontWeight = weight ?: effectiveTextStyle.fontWeight)
        }
      val scaledInlineCode =
        if (scaledTextStyle.fontSize.isSpecified) {
          inlineCode.copy(fontSize = scaledTextStyle.fontSize * 0.85f)
        } else {
          inlineCode
        }
      val scaledInlineHtml =
        if (scaledTextStyle.fontSize.isSpecified) {
          inlineHtml.copy(fontSize = scaledTextStyle.fontSize * 0.85f)
        } else {
          inlineHtml
        }
      val noLinkStyle = scaledTextStyle.toSpanStyle()
      return InlinesStyling(
        textStyle = scaledTextStyle,
        inlineCode = scaledInlineCode,
        link = if (disableLinks) noLinkStyle else link,
        linkDisabled = if (disableLinks) noLinkStyle else linkDisabled,
        linkFocused = if (disableLinks) noLinkStyle else linkFocused,
        linkHovered = if (disableLinks) noLinkStyle else linkHovered,
        linkPressed = if (disableLinks) noLinkStyle else linkPressed,
        linkVisited = if (disableLinks) noLinkStyle else linkVisited,
        emphasis = emphasis,
        strongEmphasis = strongEmphasis,
        inlineHtml = scaledInlineHtml,
      )
    }

    return MarkdownStyling(
      blockVerticalSpacing = 12.dp,
      paragraph = MarkdownStyling.Paragraph(inlinesStyling = baseStyle.paragraph.inlinesStyling.scaled(1.0f, disableLinks = disableLinks)),
      heading =
        with(baseStyle.heading) {
          MarkdownStyling.Heading(
            h1 =
              with(h1) {
                MarkdownStyling.Heading.H1(
                  inlinesStyling = inlinesStyling.scaled(2.0f, FontWeight.SemiBold, disableLinks),
                  underlineWidth = underlineWidth,
                  underlineColor = underlineColor,
                  underlineGap = underlineGap,
                  padding = defaultHeadingPadding,
                )
              },
            h2 =
              with(h2) {
                MarkdownStyling.Heading.H2(
                  inlinesStyling = inlinesStyling.scaled(1.5f, FontWeight.SemiBold, disableLinks),
                  underlineWidth = underlineWidth,
                  underlineColor = underlineColor,
                  underlineGap = underlineGap,
                  padding = defaultHeadingPadding,
                )
              },
            h3 =
              with(h3) {
                MarkdownStyling.Heading.H3(
                  inlinesStyling = inlinesStyling.scaled(1.25f, FontWeight.SemiBold, disableLinks),
                  underlineWidth = underlineWidth,
                  underlineColor = underlineColor,
                  underlineGap = underlineGap,
                  padding = defaultHeadingPadding,
                )
              },
            h4 =
              with(h4) {
                MarkdownStyling.Heading.H4(
                  inlinesStyling = inlinesStyling.scaled(1.0f, FontWeight.SemiBold, disableLinks),
                  underlineWidth = underlineWidth,
                  underlineColor = underlineColor,
                  underlineGap = underlineGap,
                  padding = defaultHeadingPadding,
                )
              },
            h5 =
              with(h5) {
                MarkdownStyling.Heading.H5(
                  inlinesStyling = inlinesStyling.scaled(0.875f, FontWeight.SemiBold, disableLinks),
                  underlineWidth = underlineWidth,
                  underlineColor = underlineColor,
                  underlineGap = underlineGap,
                  padding = defaultHeadingPadding,
                )
              },
            h6 =
              with(h6) {
                MarkdownStyling.Heading.H6(
                  inlinesStyling = inlinesStyling.scaled(0.85f, FontWeight.SemiBold, disableLinks),
                  underlineWidth = underlineWidth,
                  underlineColor = underlineColor,
                  underlineGap = underlineGap,
                  padding = defaultHeadingPadding,
                )
              },
          )
        },
      blockQuote = baseStyle.blockQuote,
      code =
        MarkdownStyling.Code(
          indented =
            with(baseStyle.code.indented) {
              MarkdownStyling.Code.Indented(
                effectiveEditorTextStyle,
                padding = codeBlockPadding,
                shape,
                background,
                borderWidth,
                borderColor,
                fillWidth,
                scrollsHorizontally,
              )
            },
          fenced =
            with(baseStyle.code.fenced) {
              MarkdownStyling.Code.Fenced(
                effectiveEditorTextStyle,
                padding = codeBlockPadding,
                RoundedCornerShape(4.dp),
                background,
                1.dp,
                borderColor,
                fillWidth,
                scrollsHorizontally,
                effectiveTextStyle.merge(infoTextStyle),
                infoPadding,
                infoPosition,
              )
            },
        ),
      list = baseStyle.list,
      image = baseStyle.image,
      thematicBreak = baseStyle.thematicBreak,
      htmlBlock = baseStyle.htmlBlock,
    )
  }
}
