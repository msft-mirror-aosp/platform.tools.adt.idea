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

import com.android.tools.idea.markdown.icons.MarkdownLinkIcon
import org.jetbrains.jewel.markdown.MarkdownBlock

/**
 * Post-processes a parsed Jewel Markdown document before rendering.
 *
 * Rewriters must preserve `ScrollingSynchronizer.LocatableMarkdownBlock` wrappers 1:1 so scroll synchronization between the source editor
 * and preview remains accurate.
 */
fun interface MarkdownRewriter {
  fun rewrite(processed: ProcessedMarkdown): ProcessedMarkdown
}

/**
 * The result of parsing and post-processing a Markdown document.
 *
 * @property blocks Parsed (and rewritten) Jewel Markdown blocks.
 * @property iconsByDestination Inline icons mapped by link destination string.
 */
data class ProcessedMarkdown(
  val blocks: List<MarkdownBlock>,
  val iconsByDestination: Map<String, MarkdownLinkIcon> = emptyMap(),
)
