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
@file:OptIn(ExperimentalJewelApi::class)
@file:Suppress("UnstableApiUsage")

package com.android.tools.idea.markdown.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.tools.idea.markdown.mermaid.isMermaidLanguage
import java.lang.reflect.Method
import java.util.IdentityHashMap
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.WithChildBlocks
import org.jetbrains.jewel.markdown.extensions.github.alerts.GitHubAlert
import org.jetbrains.jewel.markdown.scrolling.ScrollingSynchronizer
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Search highlight state provided down to [StudioMarkdownBlockRenderer]. */
data class SearchHighlightState(
  val highlightRegex: Regex? = null,
  val activeMatchIndex: Int? = null,
  val blockStartIndices: Map<MarkdownBlock, Int> = emptyMap(),
  val tableCellStartIndices: Map<List<InlineMarkdown>, Int> = emptyMap(),
  val totalMatches: Int = 0,
  val focusedStyle: SpanStyle = SpanStyle(),
  val unfocusedStyle: SpanStyle = SpanStyle(),
) {
  fun blockStartIndexFor(locatableOrBlock: MarkdownBlock, rawBlock: MarkdownBlock): Int? =
    blockStartIndices[locatableOrBlock]
      ?: blockStartIndices[rawBlock]
      ?: (rawBlock as? MarkdownBlock.Paragraph)?.let { tableCellStartIndices[it.inlineContent] }
}

val LocalSearchHighlightState = compositionLocalOf { SearchHighlightState() }

data class SearchMatchOccurrence(
  val spans: List<IntRange>,
  val focusRange: IntRange = spans.first(),
)

data class RenderedInlineMarkdown(
  val text: AnnotatedString,
  val inlineContent: Map<String, InlineTextContent>,
  val excludedSearchRanges: List<IntRange> = emptyList(),
)

/** Builds a case-insensitive literal regex for [query], or returns `null` when [query] is blank. */
fun buildSearchHighlightRegex(query: String): Regex? {
  if (query.isBlank()) return null
  return Regex(Regex.escape(query), RegexOption.IGNORE_CASE)
}

/** Pre-computes starting match indices for each block and table cell in [blocks] plus total match count. */
fun computeSearchMatchIndex(
  blocks: List<MarkdownBlock>,
  highlightRegex: Regex?,
  ignoreFencedLanguage: (String?) -> Boolean = ::isMermaidLanguage,
): Triple<Map<MarkdownBlock, Int>, Map<List<InlineMarkdown>, Int>, Int> {
  if (highlightRegex == null) return Triple(emptyMap(), emptyMap(), 0)
  val blockMap = IdentityHashMap<MarkdownBlock, Int>()
  val cellMap = IdentityHashMap<List<InlineMarkdown>, Int>()
  var currentIndex = 0

  fun traverse(list: List<MarkdownBlock>, stripLeadingTaskPrefixOnFirstParagraph: Boolean = false) {
    for ((index, block) in list.withIndex()) {
      val unwrapped = (block as? ScrollingSynchronizer.LocatableMarkdownBlock)?.originalBlock ?: block
      val isIgnoredCodeBlock = unwrapped is MarkdownBlock.CodeBlock.FencedCodeBlock && ignoreFencedLanguage(unwrapped.language)
      if (!isIgnoredCodeBlock) {
        blockMap[block] = currentIndex
        if (unwrapped !== block) {
          blockMap[unwrapped] = currentIndex
        }
      }
      val text =
        when (unwrapped) {
          is MarkdownBlock.Paragraph -> {
            val inlineNodes =
              if (stripLeadingTaskPrefixOnFirstParagraph && index == 0) {
                val firstText = unwrapped.inlineContent.firstOrNull() as? InlineMarkdown.Text
                val stripped = firstText?.let { stripTaskListPrefix(it.content) }
                if (stripped != null) listOf(InlineMarkdown.Text(stripped)) + unwrapped.inlineContent.drop(1) else unwrapped.inlineContent
              } else {
                unwrapped.inlineContent
              }
            extractInlineText(inlineNodes)
          }
          is MarkdownBlock.Heading -> extractInlineText(unwrapped.inlineContent)
          is MarkdownBlock.CodeBlock.FencedCodeBlock -> if (isIgnoredCodeBlock) "" else unwrapped.content
          is MarkdownBlock.CodeBlock.IndentedCodeBlock -> unwrapped.content
          is MarkdownBlock.BlockQuote -> {
            traverse(unwrapped.children)
            ""
          }
          is MarkdownBlock.ListBlock -> {
            unwrapped.children.forEach { traverse(it.children, stripLeadingTaskPrefixOnFirstParagraph = true) }
            ""
          }
          is GitHubAlert -> {
            traverse(unwrapped.content)
            ""
          }
          is MarkdownBlock.HtmlBlockWithAttributes -> {
            // DefaultMarkdownBlockRenderer does not render bare HtmlBlockWithAttributes wrapping a single HtmlInline.
            val isUnrenderedHtml =
              unwrapped.attributes.isEmpty() &&
                unwrapped.mdBlock.let { it is MarkdownBlock.Paragraph && it.inlineContent.singleOrNull() is InlineMarkdown.HtmlInline }
            if (!isUnrenderedHtml) {
              traverse(listOf(unwrapped.mdBlock))
            }
            ""
          }
          is WithChildBlocks -> {
            traverse(unwrapped.children)
            ""
          }
          else -> {
            val tableCells = extractTableCellContents(unwrapped)
            if (tableCells != null) {
              for (cellContent in tableCells) {
                cellMap[cellContent] = currentIndex
                val cellText = extractInlineText(cellContent)
                if (cellText.isNotEmpty()) {
                  currentIndex += highlightRegex.findAll(cellText).count()
                }
              }
            }
            ""
          }
        }
      if (text.isNotEmpty()) {
        currentIndex += highlightRegex.findAll(text).count()
      }
    }
  }

  traverse(blocks)
  return Triple(blockMap, cellMap, currentIndex)
}

fun RenderedInlineMarkdown.findSearchMatchOccurrences(regex: Regex?): List<SearchMatchOccurrence> {
  if (regex == null) return emptyList()
  val rawText = text.text
  if (excludedSearchRanges.isEmpty()) {
    return regex.findAll(rawText).filter { !it.range.isEmpty() }.map { SearchMatchOccurrence(listOf(it.range)) }.toList()
  }
  val searchable = StringBuilder(rawText.length)
  val indexMap = IntArray(rawText.length)
  var mappedLen = 0
  var exIdx = 0
  var i = 0
  while (i < rawText.length) {
    while (exIdx < excludedSearchRanges.size && i > excludedSearchRanges[exIdx].last) {
      exIdx++
    }
    if (exIdx < excludedSearchRanges.size && i in excludedSearchRanges[exIdx]) {
      i = excludedSearchRanges[exIdx].last + 1
    } else {
      searchable.append(rawText[i])
      indexMap[mappedLen++] = i
      i++
    }
  }
  return regex
    .findAll(searchable.toString())
    .mapNotNull { match ->
      if (match.range.isEmpty()) return@mapNotNull null
      val spans = mutableListOf<IntRange>()
      var spanStart = indexMap[match.range.first]
      var spanEnd = spanStart
      for (pos in (match.range.first + 1)..match.range.last) {
        val mapped = indexMap[pos]
        if (mapped == spanEnd + 1) {
          spanEnd = mapped
        } else {
          spans.add(spanStart..spanEnd)
          spanStart = mapped
          spanEnd = mapped
        }
      }
      spans.add(spanStart..spanEnd)
      SearchMatchOccurrence(
        spans = spans,
        focusRange = indexMap[match.range.first]..indexMap[match.range.last],
      )
    }
    .toList()
}

fun extractInlineText(nodes: Iterable<InlineMarkdown>): String {
  val sb = StringBuilder()
  fun traverse(items: Iterable<InlineMarkdown>) {
    for (item in items) {
      when (item) {
        is InlineMarkdown.Text -> sb.append(item.content)
        is InlineMarkdown.Link -> traverse(item.inlineContent)
        is InlineMarkdown.Emphasis -> traverse(item.inlineContent)
        is InlineMarkdown.StrongEmphasis -> traverse(item.inlineContent)
        is InlineMarkdown.Code -> sb.append(item.content)
        is InlineMarkdown.HtmlInline -> sb.append(item.content.trim())
        is InlineMarkdown.SoftLineBreak -> sb.append(" ")
        is InlineMarkdown.HardLineBreak -> sb.append("\n")
        is InlineMarkdown.CustomDelimitedNode -> traverse(item.inlineContent)
        is InlineMarkdown.Image -> sb.append(item.alt)
      }
    }
  }
  traverse(nodes)
  return sb.toString()
}

fun AnnotatedString.highlightMatches(
  matches: List<MatchResult>,
  startIndex: Int?,
  highlightedOccurrenceIndex: Int?,
  focusedStyle: SpanStyle,
  unfocusedStyle: SpanStyle,
): AnnotatedString =
  highlightOccurrences(
    matches = matches.map { SearchMatchOccurrence(listOf(it.range)) },
    startIndex = startIndex,
    highlightedOccurrenceIndex = highlightedOccurrenceIndex,
    focusedStyle = focusedStyle,
    unfocusedStyle = unfocusedStyle,
  )

fun AnnotatedString.highlightOccurrences(
  matches: List<SearchMatchOccurrence>,
  startIndex: Int?,
  highlightedOccurrenceIndex: Int?,
  focusedStyle: SpanStyle,
  unfocusedStyle: SpanStyle,
): AnnotatedString {
  if (matches.isEmpty()) return this
  return buildAnnotatedString {
    append(this@highlightOccurrences)
    matches.forEachIndexed { index, match ->
      val globalIndex = if (startIndex != null) startIndex + index else -1
      val isFocused = highlightedOccurrenceIndex != null && globalIndex == highlightedOccurrenceIndex
      val style = if (isFocused) focusedStyle else unfocusedStyle
      for (span in match.spans) {
        addStyle(style, span.first, span.last + 1)
      }
    }
  }
}

fun extractTableCellContents(block: MarkdownBlock): List<List<InlineMarkdown>>? = JewelTableBlockReflection.extractCellContents(block)

private object JewelTableBlockReflection {
  private const val TABLE_BLOCK_CLASS_NAME = "org.jetbrains.jewel.markdown.extensions.github.tables.TableBlock"

  private class Methods(
    val getHeader: Method,
    val getRows: Method,
    val getHeaderCells: Method,
    val getRowCells: Method,
    val getCellContent: Method,
  )

  private val methodsByClass =
    object : ClassValue<Methods?>() {
      override fun computeValue(type: Class<*>): Methods? = resolveMethods(type)
    }

  @Suppress("UNCHECKED_CAST")
  fun extractCellContents(block: MarkdownBlock): List<List<InlineMarkdown>>? {
    val blockClass = block.javaClass
    if (blockClass.name != TABLE_BLOCK_CLASS_NAME) return null
    val methods = methodsByClass.get(blockClass) ?: return null
    return try {
      val result = mutableListOf<List<InlineMarkdown>>()
      val header = methods.getHeader.invoke(block)
      for (cell in methods.getHeaderCells.invoke(header) as List<*>) {
        result.add(methods.getCellContent.invoke(cell) as List<InlineMarkdown>)
      }
      for (row in methods.getRows.invoke(block) as List<*>) {
        for (cell in methods.getRowCells.invoke(row) as List<*>) {
          result.add(methods.getCellContent.invoke(cell) as List<InlineMarkdown>)
        }
      }
      result
    } catch (_: ReflectiveOperationException) {
      null
    } catch (_: LinkageError) {
      null
    } catch (_: ClassCastException) {
      null
    }
  }

  private fun resolveMethods(tableBlockClass: Class<*>): Methods? =
    try {
      val cl = tableBlockClass.classLoader
      val getHeader = tableBlockClass.getMethod("getHeader")
      val getRows = tableBlockClass.getMethod("getRows")
      val getHeaderCells = getHeader.returnType.getMethod("getCells")
      val rowClass = Class.forName("org.jetbrains.jewel.markdown.extensions.github.tables.TableRow", false, cl)
      val getRowCells = rowClass.getMethod("getCells")
      val cellClass = Class.forName("org.jetbrains.jewel.markdown.extensions.github.tables.TableCell", false, cl)
      val getCellContent = cellClass.getMethod("getContent")
      Methods(getHeader, getRows, getHeaderCells, getRowCells, getCellContent)
    } catch (_: ReflectiveOperationException) {
      null
    } catch (_: LinkageError) {
      null
    }
}

fun computeMatchBoundingRect(layoutResult: TextLayoutResult, range: IntRange): Rect? {
  val textLength = layoutResult.layoutInput.text.length
  if (textLength == 0 || range.isEmpty()) return null
  val start = range.first.coerceIn(0, textLength - 1)
  val endInclusive = range.last.coerceIn(start, textLength - 1)
  val startBox = layoutResult.getBoundingBox(start)
  val endBox = if (endInclusive == start) startBox else layoutResult.getBoundingBox(endInclusive)
  val rawLeft = minOf(startBox.left, endBox.left)
  val rawRight = maxOf(startBox.right, endBox.right)
  val rawTop = minOf(startBox.top, endBox.top)
  val rawBottom = maxOf(startBox.bottom, endBox.bottom)
  if (rawRight <= rawLeft && rawBottom <= rawTop) return null
  val vPad = ((rawBottom - rawTop) * 0.25f).coerceAtLeast(4f)
  val totalHeight = layoutResult.size.height.toFloat().coerceAtLeast(rawBottom)
  val top = (rawTop - vPad).coerceAtLeast(0f)
  val bottom = (rawBottom + vPad).coerceAtMost(totalHeight)
  return Rect(rawLeft, top, rawRight.coerceAtLeast(rawLeft + 1f), bottom.coerceAtLeast(top + 1f))
}

@Composable
internal fun BringIntoViewFocusedMatch(
  isFocused: Boolean,
  highlightedOccurrenceIndex: Int?,
  focusedMatchRange: IntRange?,
  textLayoutResult: TextLayoutResult?,
  modifier: Modifier = Modifier,
  content: @Composable (Modifier) -> Unit,
) {
  val requester = if (highlightedOccurrenceIndex != null) remember { BringIntoViewRequester() } else null
  if (requester != null) {
    val focusRect =
      remember(isFocused, focusedMatchRange, textLayoutResult) {
        if (isFocused && focusedMatchRange != null && textLayoutResult != null) {
          computeMatchBoundingRect(textLayoutResult, focusedMatchRange)
        } else {
          null
        }
      }
    LaunchedEffect(isFocused, highlightedOccurrenceIndex, focusRect) {
      if (isFocused) {
        requester.bringIntoView(focusRect)
      }
    }
  }
  content(if (requester != null) modifier.bringIntoViewRequester(requester) else modifier)
}

/** Compact in-preview Find bar (opened via Cmd/Ctrl+F). */
@Composable
fun MarkdownSearchBar(
  query: String,
  onQueryChange: (String) -> Unit,
  activeMatchIndex: Int,
  totalMatches: Int,
  focusRequestCount: Int,
  onSelectPreviousMatch: () -> Unit,
  onSelectNextMatch: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(modifier = modifier.fillMaxWidth().height(40.dp).background(JewelTheme.globalColors.panelBackground).padding(horizontal = 12.dp)) {
    Row(
      modifier = Modifier.fillMaxSize(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      val focusRequester = remember { FocusRequester() }
      LaunchedEffect(focusRequestCount) { focusRequester.requestFocus() }

      var textFieldValue by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
      LaunchedEffect(query) {
        if (textFieldValue.text != query) {
          textFieldValue = TextFieldValue(query, TextRange(query.length))
        }
      }

      TextField(
        value = textFieldValue,
        onValueChange = {
          val textChanged = it.text != textFieldValue.text
          textFieldValue = it
          if (textChanged) {
            onQueryChange(it.text)
          }
        },
        placeholder = { Text("Find in preview...") },
        modifier =
          Modifier.weight(1f).testTag("MarkdownPreviewSearchField").focusRequester(focusRequester).onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown) {
              when (event.key) {
                Key.Escape -> {
                  onClose()
                  true
                }
                Key.Enter,
                Key.NumPadEnter -> {
                  if (event.isShiftPressed) onSelectPreviousMatch() else onSelectNextMatch()
                  true
                }
                else -> false
              }
            } else {
              false
            }
          },
        trailingIcon = {
          if (query.isNotEmpty()) {
            IconActionButton(
              key = AllIconsKeys.Actions.Close,
              contentDescription = "Clear search",
              onClick = { onQueryChange("") },
            )
          }
        },
      )

      if (query.isNotBlank()) {
        val effectiveIndex = if (totalMatches > 0) activeMatchIndex.coerceIn(0, totalMatches - 1) else 0
        val matchText = if (totalMatches > 0) "${effectiveIndex + 1} of $totalMatches" else "No results"
        Text(text = matchText, style = TextStyle(fontSize = 12.sp, color = JewelTheme.globalColors.text.info))
      }

      IconActionButton(
        key = AllIconsKeys.Actions.PreviousOccurence,
        contentDescription = "Previous match",
        onClick = onSelectPreviousMatch,
        enabled = totalMatches > 0,
      )
      IconActionButton(
        key = AllIconsKeys.Actions.NextOccurence,
        contentDescription = "Next match",
        onClick = onSelectNextMatch,
        enabled = totalMatches > 0,
      )
      IconActionButton(
        key = AllIconsKeys.Actions.Close,
        contentDescription = "Close search",
        onClick = onClose,
      )
    }
    Divider(
      orientation = Orientation.Horizontal,
      modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
    )
  }
}
