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

import org.commonmark.node.AbstractVisitor
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.parser.Parser
import org.commonmark.renderer.text.TextContentRenderer
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.extensions.MarkdownBlockProcessorExtension
import org.jetbrains.jewel.markdown.extensions.MarkdownProcessorExtension

/** A [MarkdownProcessorExtension] that filters out HTML comments (`<!-- ... -->`) from the parsed Markdown document. */
@OptIn(ExperimentalJewelApi::class)
object HtmlCommentFilterExtension : MarkdownProcessorExtension {

  override val parserExtension: Parser.ParserExtension = HtmlCommentFilterCommonMarkExtension
  override val textRendererExtension: TextContentRenderer.TextContentRendererExtension? = null
  override val blockProcessorExtension: MarkdownBlockProcessorExtension? = null

  private object HtmlCommentFilterCommonMarkExtension : Parser.ParserExtension {
    override fun extend(parserBuilder: Parser.Builder) {
      parserBuilder.postProcessor { node ->
        node.accept(HtmlCommentVisitor)
        node
      }
    }
  }

  private object HtmlCommentVisitor : AbstractVisitor() {
    override fun visit(htmlInline: HtmlInline) {
      if (isComment(htmlInline.literal)) {
        htmlInline.unlink()
      } else {
        super.visit(htmlInline)
      }
    }

    override fun visit(htmlBlock: HtmlBlock) {
      if (isComment(htmlBlock.literal)) {
        htmlBlock.unlink()
      } else {
        super.visit(htmlBlock)
      }
    }

    private fun isComment(literal: String): Boolean {
      val trimmed = literal.trim()
      if (trimmed.length < 7) return false
      var pos = 0
      while (pos < trimmed.length) {
        if (!trimmed.startsWith("<!--", pos)) return false
        val end = trimmed.indexOf("-->", pos + 4)
        if (end == -1) return false
        pos = end + 3
        while (pos < trimmed.length && trimmed[pos].isWhitespace()) pos++
      }
      return true
    }
  }
}
