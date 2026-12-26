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
package com.android.tools.idea.markdown.rewriters

import com.google.common.truth.Truth.assertThat
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Paragraph
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@Suppress("UnstableApiUsage")
@OptIn(ExperimentalJewelApi::class)
@RunWith(JUnit4::class)
class HtmlCommentFilterExtensionTest {

  private val parser = Parser.builder().extensions(listOf(HtmlCommentFilterExtension.parserExtension)).build()

  @Test
  fun testStripsBlockComment() {
    val markdown =
      """
      Before comment

      <!-- This is a block comment -->

      After comment
      """
        .trimIndent()

    val document = parser.parse(markdown)

    // Structure should be: Paragraph, Paragraph
    // The HtmlBlock comment should be gone.
    var child = document.firstChild
    assertThat(child).isInstanceOf(Paragraph::class.java)
    assertThat((child as Paragraph).firstChild).isInstanceOf(Text::class.java)
    assertThat(((child).firstChild as Text).literal).isEqualTo("Before comment")

    child = child.next
    assertThat(child).isInstanceOf(Paragraph::class.java)
    assertThat((child as Paragraph).firstChild).isInstanceOf(Text::class.java)
    assertThat(((child).firstChild as Text).literal).isEqualTo("After comment")

    assertThat(child.next).isNull()
  }

  @Test
  fun testStripsInlineComment() {
    val markdown = "Before <!-- inline comment --> After"

    val document = parser.parse(markdown)

    // Structure should be: Paragraph with Text("Before "), Text(" After")
    // The HtmlInline comment should be gone.
    val paragraph = document.firstChild
    assertThat(paragraph).isInstanceOf(Paragraph::class.java)

    val text1 = (paragraph as Paragraph).firstChild
    assertThat(text1).isInstanceOf(Text::class.java)
    assertThat((text1 as Text).literal).isEqualTo("Before ")

    val text2 = text1.next
    assertThat(text2).isInstanceOf(Text::class.java)
    // Commonmark might merge text nodes or not, let's see.
    // Actually if we unlink, the adjacent text nodes might remain separate in AST.
    assertThat((text2 as Text).literal).isEqualTo(" After")

    assertThat(text2.next).isNull()
  }

  @Test
  fun testDoesNotStripOtherHtml() {
    val markdown = "Before <b>bold</b> After"

    val document = parser.parse(markdown)

    val paragraph = document.firstChild
    assertThat(paragraph).isInstanceOf(Paragraph::class.java)

    val text1 = (paragraph as Paragraph).firstChild
    assertThat(text1).isInstanceOf(Text::class.java)
    assertThat((text1 as Text).literal).isEqualTo("Before ")

    val html1 = text1.next
    assertThat(html1).isInstanceOf(HtmlInline::class.java)
    assertThat((html1 as HtmlInline).literal).isEqualTo("<b>")

    val text2 = html1.next
    assertThat(text2).isInstanceOf(Text::class.java)
    assertThat((text2 as Text).literal).isEqualTo("bold")

    val html2 = text2.next
    assertThat(html2).isInstanceOf(HtmlInline::class.java)
    assertThat((html2 as HtmlInline).literal).isEqualTo("</b>")

    val text3 = html2.next
    assertThat(text3).isInstanceOf(Text::class.java)
    assertThat((text3 as Text).literal).isEqualTo(" After")
  }

  @Test
  fun testDoesNotStripThinkTags() {
    val markdown =
      """
      <think>
      some thinking
      </think>
      """
        .trimIndent()

    val document = parser.parse(markdown)
    // If HtmlBlock is enabled, this is one HtmlBlock.
    // If disabled, it might be Paragraph(HtmlInline, Text, HtmlInline)
    // Here we use default parser (which has HtmlBlock enabled) + our extension.
    // So it should be HtmlBlock.
    val child = document.firstChild
    assertThat(child).isInstanceOf(HtmlBlock::class.java)
    assertThat((child as HtmlBlock).literal).contains("<think>")
  }

  @Test
  fun testStripsMultilineComment() {
    val markdown =
      """
      <!--
      This is a
      multiline comment
      -->
      """
        .trimIndent()

    val document = parser.parse(markdown)
    assertThat(document.firstChild).isNull()
  }

  @Test
  fun testDoesNotStripCommentWithTextOnSameLineBlock() {
    // This is parsed as an HtmlBlock because it starts with "<!--" at the block level,
    // but it contains "Text" at the end of the line, so it's not ONLY a comment.
    val markdown = "<!-- Comment -->Text"

    val document = parser.parse(markdown)
    val child = document.firstChild
    assertThat(child).isInstanceOf(HtmlBlock::class.java)
    assertThat((child as HtmlBlock).literal.trim()).isEqualTo("<!-- Comment -->Text")
  }

  @Test
  fun testDoesNotStripRealHtmlBetweenTwoComments() {
    val markdown =
      """
      <!-- header -->
      <div align="center">Keep me</div>
      <!-- footer -->
      """
        .trimIndent()

    val document = parser.parse(markdown)
    val child = document.firstChild
    assertThat(child).isInstanceOf(HtmlBlock::class.java)
    assertThat((child as HtmlBlock).literal).contains("Keep me")
  }

  @Test
  fun testStripsConsecutiveCommentsInSingleBlock() {
    val markdown =
      """
      <!-- first -->
      <!-- second -->
      """
        .trimIndent()

    val document = parser.parse(markdown)
    assertThat(document.firstChild).isNull()
  }
}
