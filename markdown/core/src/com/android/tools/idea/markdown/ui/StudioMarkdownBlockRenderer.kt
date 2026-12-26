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
@file:OptIn(ExperimentalJewelApi::class, ExperimentalFoundationApi::class)
@file:Suppress("UnstableApiUsage")

package com.android.tools.idea.markdown.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.tools.adtui.compose.IntUiPaletteDefaults
import com.android.tools.idea.markdown.icons.FaviconState
import com.android.tools.idea.markdown.icons.LocalWebFaviconLoader
import com.android.tools.idea.markdown.icons.MarkdownLinkIcon
import com.android.tools.idea.markdown.icons.MarkdownLinkIconView
import com.android.tools.idea.markdown.icons.extractOrigin
import com.android.tools.idea.markdown.icons.iconCount
import com.android.tools.idea.markdown.icons.isWebUrl
import com.android.tools.idea.markdown.mermaid.MermaidFencedCodeBlock
import com.android.tools.idea.markdown.mermaid.asMermaidSourceStyling
import com.android.tools.idea.markdown.mermaid.copyCodeToClipboard as copyTextToClipboard
import com.android.tools.idea.markdown.mermaid.isMermaidLanguage
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.code.highlighting.LocalCodeHighlighter
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.foundation.theme.LocalContentColor
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.MarkdownBlock.ListBlock.OrderedList
import org.jetbrains.jewel.markdown.MarkdownBlock.ListBlock.UnorderedList
import org.jetbrains.jewel.markdown.MarkdownMode
import org.jetbrains.jewel.markdown.extensions.LocalMarkdownMode
import org.jetbrains.jewel.markdown.extensions.MarkdownDelimitedInlineRendererExtension
import org.jetbrains.jewel.markdown.extensions.MarkdownRendererExtension
import org.jetbrains.jewel.markdown.extensions.markdownMode
import org.jetbrains.jewel.markdown.rendering.DefaultInlineMarkdownRenderer
import org.jetbrains.jewel.markdown.rendering.InlineMarkdownRenderer
import org.jetbrains.jewel.markdown.rendering.InlinesStyling
import org.jetbrains.jewel.markdown.rendering.MarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import org.jetbrains.jewel.markdown.scrolling.AutoScrollableBlock
import org.jetbrains.jewel.markdown.scrolling.ScrollSyncMarkdownBlockRenderer
import org.jetbrains.jewel.markdown.scrolling.ScrollingSynchronizer
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.HorizontallyScrollableContainer
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Copies [code] text to the system clipboard via IntelliJ's CopyPasteManager (or AWT clipboard in headless/preview mode). */
fun copyCodeToClipboard(code: String) {
  copyTextToClipboard(code)
}

/** Syntax-highlighted code block using [LocalCodeHighlighter]. */
@Composable
fun CodeBlock(code: String, language: String?, modifier: Modifier = Modifier) {
  CodeBlock(AnnotatedString(code), language, modifier)
}

/** Syntax-highlighted code block preserving any pre-applied span styles (e.g. search highlights) in [code]. */
@Composable
fun CodeBlock(
  code: AnnotatedString,
  language: String?,
  modifier: Modifier = Modifier,
  onTextLayout: (TextLayoutResult) -> Unit = {},
) {
  val codeHighlighter = LocalCodeHighlighter.current
  val annotatedCodeFlow = remember(code.text, language, codeHighlighter) { codeHighlighter.highlight(code.text, language.orEmpty()) }
  val annotatedCode by annotatedCodeFlow.collectAsState(null)
  Text(
    text = annotatedCode?.takeIf { it.text == code.text }?.mergeSpanStylesWith(code) ?: code,
    style = JewelTheme.editorTextStyle,
    onTextLayout = onTextLayout,
    modifier = modifier.focusProperties { canFocus = false }.pointerHoverIcon(PointerIcon.Default, overrideDescendants = true),
  )
}

private fun AnnotatedString.mergeSpanStylesWith(other: AnnotatedString): AnnotatedString {
  if (other.spanStyles.isEmpty()) return this
  val maxLen = length
  return buildAnnotatedString {
    append(this@mergeSpanStylesWith)
    other.spanStyles.forEach {
      val start = it.start.coerceIn(0, maxLen)
      val end = it.end.coerceIn(start, maxLen)
      if (start < end) addStyle(it.item, start, end)
    }
  }
}

/**
 * The header row of a labeled fenced code block (language label, optional [extraActions], and Copy button) followed by a horizontal
 * divider. Must be called inside a `Column`.
 */
@Composable
fun LabeledCodeBlockHeader(
  languageName: String,
  infoTextStyle: TextStyle,
  borderColor: Color,
  onCopy: (() -> Unit)?,
  enabled: Boolean = true,
  extraActions: (@Composable () -> Unit)? = null,
) {
  DisableSelection {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = languageName,
        style = JewelTheme.defaultTextStyle.merge(infoTextStyle),
        fontWeight = FontWeight.Bold,
      )
      Spacer(Modifier.weight(1f))
      if (extraActions != null || onCopy != null) {
        Row(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          extraActions?.invoke()
          if (onCopy != null) {
            IconActionButton(
              key = AllIconsKeys.Actions.Copy,
              contentDescription = "Copy",
              onClick = onCopy,
              enabled = enabled,
              tooltip = { Text("Copy code") },
            )
          }
        }
      }
    }
    Divider(Orientation.Horizontal, Modifier.fillMaxWidth(), color = borderColor)
  }
}

/**
 * Renders inline Markdown with inline icons before file links (from [iconsByDestination]) and optional web favicons for `http://` /
 * `https://` links.
 */
object LinkIconInlineRenderer {
  private const val NON_BREAKING_SPACE = "\u00A0"
  private const val INLINE_CONTENT_TAG = "androidx.compose.foundation.text.inlineContent"

  fun renderInlineMarkdownWithLinkIcons(
    delegateRenderer: InlineMarkdownRenderer,
    inlineMarkdown: Iterable<InlineMarkdown>,
    styling: InlinesStyling,
    enabled: Boolean,
    onUrlClicked: ((String) -> Unit)?,
    iconsByDestination: Map<String, MarkdownLinkIcon>,
    enableWebFavicons: Boolean = false,
    rendererExtensions: List<MarkdownRendererExtension> = emptyList(),
  ): RenderedInlineMarkdown {
    val inlineContent = linkedMapOf<String, InlineTextContent>()
    val excludedSearchRanges = mutableListOf<IntRange>()
    val delimitedExtensions = rendererExtensions.mapNotNull { it.delimitedInlineRenderer }
    val builder = AnnotatedString.Builder()
    builder.appendNodes(
      inlineMarkdown,
      delegateRenderer,
      styling,
      enabled,
      onUrlClicked,
      iconsByDestination,
      enableWebFavicons,
      delimitedExtensions,
      inlineContent,
      excludedSearchRanges,
    )
    return RenderedInlineMarkdown(
      text = builder.toAnnotatedString(),
      inlineContent = inlineContent,
      excludedSearchRanges = excludedSearchRanges,
    )
  }

  private fun AnnotatedString.Builder.appendNodes(
    nodes: Iterable<InlineMarkdown>,
    delegate: InlineMarkdownRenderer,
    styling: InlinesStyling,
    enabled: Boolean,
    onUrlClicked: ((String) -> Unit)?,
    iconsByDestination: Map<String, MarkdownLinkIcon>,
    enableWebFavicons: Boolean,
    delimitedExtensions: List<MarkdownDelimitedInlineRendererExtension>,
    inlineContent: MutableMap<String, InlineTextContent>,
    excludedSearchRanges: MutableList<IntRange>,
  ) {
    for (node in nodes) {
      val link = node as? InlineMarkdown.Link
      val icon = link?.let { iconsByDestination[it.destination] }
      when {
        icon != null && !link.isImageOnlyLink() -> {
          val start = length
          appendLinkIcon(icon, inlineContent)
          if (length > start) excludedSearchRanges += start until length
          appendLink(link, delegate, styling, enabled, onUrlClicked, excludedSearchRanges)
        }
        link != null && enableWebFavicons && !link.isImageOnlyLink() && isWebUrl(link.destination) -> {
          val start = length
          appendWebFavicon(link.destination, inlineContent)
          if (length > start) excludedSearchRanges += start until length
          appendLink(link, delegate, styling, enabled, onUrlClicked, excludedSearchRanges)
        }
        link != null -> appendLink(link, delegate, styling, enabled, onUrlClicked, excludedSearchRanges)
        node is InlineMarkdown.Image -> {
          val start = length
          val rendered = delegate.renderAsAnnotatedString(listOf(node), styling, enabled, onUrlClicked)
          append(rendered)
          appendImageExcludedRanges(start, rendered, listOf(node), excludedSearchRanges)
        }
        node is InlineMarkdown.CustomDelimitedNode -> {
          val delimitedExt = delimitedExtensions.find { it.canRender(node) }
          if (delimitedExt != null && node.containsCustomInline(iconsByDestination, enableWebFavicons)) {
            val childExcludedRanges = mutableListOf<IntRange>()
            val nestedRenderer =
              object : InlineMarkdownRenderer {
                override fun renderAsAnnotatedString(
                  inlineMarkdown: Iterable<InlineMarkdown>,
                  styling: InlinesStyling,
                  enabled: Boolean,
                  onUrlClicked: ((String) -> Unit)?,
                ): AnnotatedString = buildAnnotatedString {
                  appendNodes(
                    inlineMarkdown,
                    delegate,
                    styling,
                    enabled,
                    onUrlClicked,
                    iconsByDestination,
                    enableWebFavicons,
                    delimitedExtensions,
                    inlineContent,
                    childExcludedRanges,
                  )
                }
              }
            val start = length
            val rendered = delimitedExt.render(node, nestedRenderer, styling, enabled, onUrlClicked)
            append(rendered)
            for (range in childExcludedRanges) {
              excludedSearchRanges += (start + range.first)..(start + range.last)
            }
          } else {
            val start = length
            val rendered = delegate.renderAsAnnotatedString(listOf(node), styling, enabled, onUrlClicked)
            append(rendered)
            val images = collectNestedImages(node.inlineContent)
            if (images.isNotEmpty()) {
              appendImageExcludedRanges(start, rendered, images, excludedSearchRanges)
            }
          }
        }
        node is InlineMarkdown.Emphasis && node.containsCustomInline(iconsByDestination, enableWebFavicons) ->
          withStyle(styling.emphasis) {
            appendNodes(
              node.inlineContent,
              delegate,
              styling,
              enabled,
              onUrlClicked,
              iconsByDestination,
              enableWebFavicons,
              delimitedExtensions,
              inlineContent,
              excludedSearchRanges,
            )
          }
        node is InlineMarkdown.StrongEmphasis && node.containsCustomInline(iconsByDestination, enableWebFavicons) ->
          withStyle(styling.strongEmphasis) {
            appendNodes(
              node.inlineContent,
              delegate,
              styling,
              enabled,
              onUrlClicked,
              iconsByDestination,
              enableWebFavicons,
              delimitedExtensions,
              inlineContent,
              excludedSearchRanges,
            )
          }
        else -> append(delegate.renderAsAnnotatedString(listOf(node), styling, enabled, onUrlClicked))
      }
    }
  }

  private fun AnnotatedString.Builder.appendLinkIcon(
    icon: MarkdownLinkIcon,
    inlineContent: MutableMap<String, InlineTextContent>,
  ) {
    val id = "link_icon_${inlineContent.size}"
    appendInlineContent(id, alternateText = NON_BREAKING_SPACE)
    val count = icon.iconCount.coerceAtLeast(1)
    val widthSp = (14 * count + 2 * (count - 1) + 3).sp
    inlineContent[id] =
      InlineTextContent(
        placeholder = Placeholder(width = widthSp, height = 14.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter)
      ) {
        Box(
          modifier = Modifier.fillMaxSize(),
          contentAlignment = if (count == 1) Alignment.Center else Alignment.CenterStart,
        ) {
          MarkdownLinkIconView(
            icon = icon,
            modifier = (if (count == 1) Modifier.size(14.dp) else Modifier).testTag("FileLinkIcon"),
          )
        }
      }
  }

  private fun AnnotatedString.Builder.appendWebFavicon(
    url: String,
    inlineContent: MutableMap<String, InlineTextContent>,
  ) {
    val id = "web_favicon_${inlineContent.size}"
    appendInlineContent(id, alternateText = NON_BREAKING_SPACE)
    inlineContent[id] =
      InlineTextContent(
        placeholder = Placeholder(width = 16.sp, height = 14.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter)
      ) {
        WebFaviconInlineIcon(url)
      }
  }

  private fun InlineMarkdown.Link.isImageOnlyLink(): Boolean {
    var hasImage = false
    fun inspect(nodes: Iterable<InlineMarkdown>): Boolean {
      for (node in nodes) {
        when (node) {
          is InlineMarkdown.Image -> hasImage = true
          is InlineMarkdown.Text -> if (node.content.isNotBlank()) return false
          is InlineMarkdown.SoftLineBreak,
          is InlineMarkdown.HardLineBreak -> Unit
          is InlineMarkdown.Emphasis -> if (!inspect(node.inlineContent)) return false
          is InlineMarkdown.StrongEmphasis -> if (!inspect(node.inlineContent)) return false
          is InlineMarkdown.CustomDelimitedNode -> if (!inspect(node.inlineContent)) return false
          else -> return false
        }
      }
      return true
    }
    return inspect(inlineContent) && hasImage
  }

  private fun AnnotatedString.Builder.appendLink(
    link: InlineMarkdown.Link,
    delegate: InlineMarkdownRenderer,
    styling: InlinesStyling,
    enabled: Boolean,
    onUrlClicked: ((String) -> Unit)?,
    excludedSearchRanges: MutableList<IntRange>,
  ) {
    val start = length
    val rendered = delegate.renderAsAnnotatedString(listOf(link), styling, enabled, onUrlClicked)
    append(rendered)
    val images = collectNestedImages(link.inlineContent)
    if (images.isNotEmpty()) {
      appendImageExcludedRanges(start, rendered, images, excludedSearchRanges)
    }
  }

  private fun appendImageExcludedRanges(
    start: Int,
    rendered: AnnotatedString,
    images: List<InlineMarkdown.Image>,
    excludedSearchRanges: MutableList<IntRange>,
  ) {
    val annotations = rendered.getStringAnnotations(INLINE_CONTENT_TAG, 0, rendered.length)
    val count = minOf(annotations.size, images.size)
    val prefix = " !["
    for (i in 0 until count) {
      val ann = annotations[i]
      val image = images[i]
      if (!rendered.text.startsWith(prefix, ann.start)) continue
      val altStart = (ann.start + prefix.length).coerceAtMost(ann.end)
      val altEnd = (altStart + image.alt.length).coerceAtMost(ann.end)
      if (ann.start < altStart) {
        excludedSearchRanges += (start + ann.start) until (start + altStart)
      }
      if (altEnd < ann.end) {
        excludedSearchRanges += (start + altEnd) until (start + ann.end)
      }
    }
  }

  private fun collectNestedImages(nodes: Iterable<InlineMarkdown>): List<InlineMarkdown.Image> {
    var images: MutableList<InlineMarkdown.Image>? = null
    fun visit(items: Iterable<InlineMarkdown>) {
      for (item in items) {
        when (item) {
          is InlineMarkdown.Image -> (images ?: mutableListOf<InlineMarkdown.Image>().also { images = it }).add(item)
          is InlineMarkdown.Link -> visit(item.inlineContent)
          is InlineMarkdown.Emphasis -> visit(item.inlineContent)
          is InlineMarkdown.StrongEmphasis -> visit(item.inlineContent)
          is InlineMarkdown.CustomDelimitedNode -> visit(item.inlineContent)
          else -> Unit
        }
      }
    }
    visit(nodes)
    return images ?: emptyList()
  }

  private fun InlineMarkdown.containsCustomInline(
    iconsByDestination: Map<String, MarkdownLinkIcon>,
    enableWebFavicons: Boolean,
  ): Boolean =
    when (this) {
      is InlineMarkdown.Link ->
        (!isImageOnlyLink() && (destination in iconsByDestination || (enableWebFavicons && isWebUrl(destination)))) ||
          inlineContent.any { it.containsCustomInline(iconsByDestination, enableWebFavicons) }
      is InlineMarkdown.Image -> true
      is InlineMarkdown.Emphasis -> inlineContent.any { it.containsCustomInline(iconsByDestination, enableWebFavicons) }
      is InlineMarkdown.StrongEmphasis -> inlineContent.any { it.containsCustomInline(iconsByDestination, enableWebFavicons) }
      is InlineMarkdown.CustomDelimitedNode -> inlineContent.any { it.containsCustomInline(iconsByDestination, enableWebFavicons) }
      else -> false
    }
}

@Composable
private fun WebFaviconInlineIcon(url: String) {
  val loader = LocalWebFaviconLoader.current
  val origin = remember(url) { extractOrigin(url) }
  var state by remember(loader, origin) { mutableStateOf(origin?.let { loader?.cachedFaviconFor(it) } ?: FaviconState.Unavailable) }
  LaunchedEffect(loader, origin) {
    if (loader == null || origin == null) {
      state = FaviconState.Unavailable
    } else {
      loader.faviconFor(origin).collect { state = it }
    }
  }
  Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
    when (val currentState = state) {
      is FaviconState.Loaded ->
        MarkdownLinkIconView(
          icon = MarkdownLinkIcon.Bitmap(currentState.bitmap),
          modifier = Modifier.size(12.dp).clip(RoundedCornerShape(2.dp)).testTag("WebLinkFavicon"),
        )
      FaviconState.Loading,
      FaviconState.Unavailable ->
        Icon(
          key = AllIconsKeys.General.Web,
          contentDescription = null,
          modifier = Modifier.size(14.dp).testTag("WebLinkFallbackIcon"),
        )
    }
  }
}

/**
 * Shared Android Studio [ScrollSyncMarkdownBlockRenderer] supporting:
 * - Scroll synchronization with source editors (`AutoScrollableBlock`)
 * - Mermaid diagram rendering via Pele (`MermaidFencedCodeBlock`)
 * - Labeled & unlabeled fenced code blocks with syntax highlighting and Copy buttons
 * - Task-list checkboxes (`- [x]`, `- [ ]`, `- [/]`)
 * - Inline file-type icons and web favicons on links
 * - In-preview search match highlighting and bring-into-view scrolling
 */
class StudioMarkdownBlockRenderer(
  rootStyling: MarkdownStyling,
  rendererExtensions: List<MarkdownRendererExtension>,
  inlineRenderer: InlineMarkdownRenderer = createInlineMarkdownRenderer(rendererExtensions),
  private val iconsByDestination: Map<String, MarkdownLinkIcon> = emptyMap(),
  private val onCopyCode: ((String) -> Unit)? = ::copyCodeToClipboard,
) : ScrollSyncMarkdownBlockRenderer(rootStyling, rendererExtensions, inlineRenderer) {

  override fun createCopy(
    rootStyling: MarkdownStyling?,
    rendererExtensions: List<MarkdownRendererExtension>?,
    inlineRenderer: InlineMarkdownRenderer?,
  ): MarkdownBlockRenderer =
    StudioMarkdownBlockRenderer(
      rootStyling = rootStyling ?: this.rootStyling,
      rendererExtensions = rendererExtensions ?: this.rendererExtensions,
      inlineRenderer = inlineRenderer ?: this.inlineRenderer,
      iconsByDestination = iconsByDestination,
      onCopyCode = onCopyCode,
    )

  @Composable
  override fun RenderBlock(
    block: MarkdownBlock,
    enabled: Boolean,
    onUrlClick: (String) -> Unit,
    modifier: Modifier,
  ) {
    if (block is ScrollingSynchronizer.LocatableMarkdownBlock) {
      CompositionLocalProvider(LocalLocatableBlock provides block) {
        super.RenderBlock(block, enabled, onUrlClick, modifier)
      }
    } else {
      super.RenderBlock(block, enabled, onUrlClick, modifier)
    }
  }

  @Composable
  override fun RenderFencedCodeBlock(
    block: MarkdownBlock.CodeBlock.FencedCodeBlock,
    styling: MarkdownStyling.Code.Fenced,
    enabled: Boolean,
    modifier: Modifier,
  ) {
    val isDark = JewelTheme.isDark
    val backgroundColor = if (isDark) Color(IntUiPaletteDefaults.Dark.Gray1) else Color(IntUiPaletteDefaults.Light.Gray14)
    val borderColor = if (isDark) Color(IntUiPaletteDefaults.Dark.Gray5) else Color(IntUiPaletteDefaults.Light.Gray9)
    val borderWidth = 1.dp
    val shape = RoundedCornerShape(6.dp)
    val copyHandler = onCopyCode?.let { handler -> { handler(block.content) } }

    val synchronizer = (JewelTheme.markdownMode as? MarkdownMode.EditorPreview)?.scrollingSynchronizer
    val uniqueBlock = LocalLocatableBlock.current?.takeIf { it.originalBlock === block } ?: block

    val content: @Composable () -> Unit = {
      if (isMermaidLanguage(block.language)) {
        val sourceStyling = styling.asMermaidSourceStyling()
        MermaidFencedCodeBlock(
          code = block.content,
          background = backgroundColor,
          enabled = enabled,
          onCopy = copyHandler,
          modifier = modifier,
          language = block.language.orEmpty(),
          borderColor = borderColor,
          borderWidth = borderWidth,
          shape = shape,
          infoTextStyle = styling.infoTextStyle,
          diagramPadding = styling.padding,
        ) {
          CompositionLocalProvider(LocalMarkdownMode provides MarkdownMode.Standalone) {
            RenderCodeBlockContent(block, sourceStyling, uniqueBlock)
          }
        }
      } else {
        val languageName = block.language.orEmpty()
        if (languageName.isNotEmpty()) {
          Column(modifier = modifier.fillMaxWidth().background(backgroundColor, shape).border(borderWidth, borderColor, shape)) {
            LabeledCodeBlockHeader(
              languageName = languageName,
              infoTextStyle = styling.infoTextStyle,
              borderColor = borderColor,
              onCopy = copyHandler,
              enabled = enabled,
            )
            RenderCodeBlockContent(block, styling, uniqueBlock)
          }
        } else {
          Row(modifier = modifier.fillMaxWidth().background(backgroundColor, shape).border(borderWidth, borderColor, shape)) {
            Box(Modifier.weight(1f)) { RenderCodeBlockContent(block, styling, uniqueBlock) }
            if (copyHandler != null) {
              DisableSelection {
                Column(
                  modifier = Modifier.padding(4.dp),
                  horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                  IconActionButton(
                    key = AllIconsKeys.Actions.Copy,
                    contentDescription = "Copy",
                    onClick = copyHandler,
                    enabled = enabled,
                    tooltip = { Text("Copy code") },
                  )
                }
              }
            }
          }
        }
      }
    }

    if (synchronizer != null) {
      AutoScrollableBlock(uniqueBlock, synchronizer, content = content)
    } else {
      content()
    }
  }

  @Composable
  private fun RenderCodeBlockContent(
    block: MarkdownBlock.CodeBlock.FencedCodeBlock,
    styling: MarkdownStyling.Code.Fenced,
    uniqueBlock: MarkdownBlock,
  ) {
    val searchState = LocalSearchHighlightState.current
    val regex = searchState.highlightRegex
    val blockStartIndex = searchState.blockStartIndexFor(uniqueBlock, block)
    val matches = remember(block.content, regex) { regex?.findAll(block.content)?.toList().orEmpty() }
    val codeHighlighter = LocalCodeHighlighter.current
    val language = block.language.orEmpty()
    val highlightedFlow = remember(block.content, language, codeHighlighter) { codeHighlighter.highlight(block.content, language) }
    val syntaxHighlighted by highlightedFlow.collectAsState(AnnotatedString(block.content))
    val baseCode = if (syntaxHighlighted.text != block.content) AnnotatedString(block.content) else syntaxHighlighted
    val finalCode =
      remember(baseCode, matches, blockStartIndex, searchState.activeMatchIndex, searchState.focusedStyle, searchState.unfocusedStyle) {
        if (matches.isNotEmpty() && blockStartIndex != null) {
          baseCode.highlightMatches(
            matches = matches,
            startIndex = blockStartIndex,
            highlightedOccurrenceIndex = searchState.activeMatchIndex,
            focusedStyle = searchState.focusedStyle,
            unfocusedStyle = searchState.unfocusedStyle,
          )
        } else {
          baseCode
        }
      }

    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val activeIdx = searchState.activeMatchIndex
    val localFocusedIdx =
      if (activeIdx != null && blockStartIndex != null && activeIdx in blockStartIndex until (blockStartIndex + matches.size)) {
        activeIdx - blockStartIndex
      } else {
        null
      }

    val synchronizer = (JewelTheme.markdownMode as? MarkdownMode.EditorPreview)?.scrollingSynchronizer
    val actualBlock by rememberUpdatedState(uniqueBlock)

    HorizontallyScrollableContainer(Modifier.fillMaxWidth()) {
      Box(Modifier.padding(styling.padding)) {
        BringIntoViewFocusedMatch(
          isFocused = localFocusedIdx != null,
          highlightedOccurrenceIndex = activeIdx,
          focusedMatchRange = localFocusedIdx?.let { matches[it].range },
          textLayoutResult = textLayoutResult,
        ) { scrollMod ->
          Text(
            text = finalCode,
            style = styling.editorTextStyle,
            onTextLayout = { layout ->
              textLayoutResult = layout
              synchronizer?.acceptTextLayout(actualBlock, layout)
            },
            modifier = scrollMod.focusProperties { canFocus = false }.pointerHoverIcon(PointerIcon.Default, overrideDescendants = true),
          )
        }
      }
    }
  }

  @Composable
  override fun RenderIndentedCodeBlock(
    block: MarkdownBlock.CodeBlock.IndentedCodeBlock,
    styling: MarkdownStyling.Code.Indented,
    enabled: Boolean,
    modifier: Modifier,
  ) {
    val searchState = LocalSearchHighlightState.current
    val regex = searchState.highlightRegex
    val uniqueBlock = LocalLocatableBlock.current?.takeIf { it.originalBlock === block } ?: block
    val blockStartIndex = searchState.blockStartIndexFor(uniqueBlock, block)
    val matches = remember(block.content, regex) { regex?.findAll(block.content)?.toList().orEmpty() }
    val finalCode =
      remember(
        block.content,
        matches,
        blockStartIndex,
        searchState.activeMatchIndex,
        searchState.focusedStyle,
        searchState.unfocusedStyle,
      ) {
        val base = AnnotatedString(block.content)
        if (matches.isNotEmpty() && blockStartIndex != null) {
          base.highlightMatches(
            matches = matches,
            startIndex = blockStartIndex,
            highlightedOccurrenceIndex = searchState.activeMatchIndex,
            focusedStyle = searchState.focusedStyle,
            unfocusedStyle = searchState.unfocusedStyle,
          )
        } else {
          base
        }
      }

    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val activeIdx = searchState.activeMatchIndex
    val localFocusedIdx =
      if (activeIdx != null && blockStartIndex != null && activeIdx in blockStartIndex until (blockStartIndex + matches.size)) {
        activeIdx - blockStartIndex
      } else {
        null
      }

    val synchronizer = (JewelTheme.markdownMode as? MarkdownMode.EditorPreview)?.scrollingSynchronizer
    val actualBlock by rememberUpdatedState(uniqueBlock)
    val containerModifier =
      modifier
        .background(styling.background, styling.shape)
        .border(styling.borderWidth, styling.borderColor, styling.shape)
        .then(if (styling.fillWidth) Modifier.fillMaxWidth() else Modifier)

    MaybeScrollingContainer(isScrollable = styling.scrollsHorizontally, modifier = containerModifier) {
      val codeContent: @Composable () -> Unit = {
        BringIntoViewFocusedMatch(
          isFocused = localFocusedIdx != null,
          highlightedOccurrenceIndex = activeIdx,
          focusedMatchRange = localFocusedIdx?.let { matches[it].range },
          textLayoutResult = textLayoutResult,
        ) { scrollMod ->
          Text(
            text = finalCode,
            style = styling.editorTextStyle,
            color = styling.editorTextStyle.color.takeOrElse { LocalContentColor.current },
            onTextLayout = { layout ->
              textLayoutResult = layout
              synchronizer?.acceptTextLayout(actualBlock, layout)
            },
            modifier = scrollMod.focusProperties { canFocus = false }.pointerHoverIcon(PointerIcon.Default, overrideDescendants = true),
          )
        }
      }
      if (synchronizer != null) {
        AutoScrollableBlock(actualBlock, synchronizer, Modifier.padding(styling.padding), content = codeContent)
      } else {
        Box(Modifier.padding(styling.padding)) { codeContent() }
      }
    }
  }

  @Composable
  override fun RenderUnorderedList(
    block: UnorderedList,
    styling: MarkdownStyling.List.Unordered,
    enabled: Boolean,
    onUrlClick: (String) -> Unit,
    modifier: Modifier,
  ) {
    val itemSpacing = if (block.isTight) styling.itemVerticalSpacingTight else styling.itemVerticalSpacing
    Column(modifier = modifier.padding(styling.padding), verticalArrangement = Arrangement.spacedBy(itemSpacing)) {
      for (item in block.children) {
        val taskInfo = extractTaskListItemInfo(item)
        Row(verticalAlignment = Alignment.Top) {
          if (taskInfo != null) {
            DisableSelection {
              Box(modifier = Modifier.padding(top = 2.dp, end = 6.dp)) { TaskListItemIcon(taskInfo) }
            }
          } else {
            DisableSelection {
              val charMarkerStyle = styling.bulletCharStyles?.formatFor(item.level) ?: styling.bullet
              Text(
                text = charMarkerStyle.toString(),
                style = styling.bulletStyle,
                color = styling.bulletStyle.color.takeOrElse { LocalContentColor.current },
                modifier =
                  Modifier.focusProperties { canFocus = false }
                    .widthIn(min = styling.markerMinWidth)
                    .pointerHoverIcon(PointerIcon.Default, overrideDescendants = true),
                textAlign = TextAlign.Center,
              )
            }
          }
          Spacer(Modifier.width(styling.bulletContentGap))
          CompositionLocalProvider(LocalTaskListItemInfo provides taskInfo) {
            RenderBlock(item, enabled, onUrlClick, Modifier.weight(1f))
          }
        }
      }
    }
  }

  @Composable
  override fun RenderOrderedList(
    block: OrderedList,
    styling: MarkdownStyling.List.Ordered,
    enabled: Boolean,
    onUrlClick: (String) -> Unit,
    modifier: Modifier,
  ) {
    val itemSpacing = if (block.isTight) styling.itemVerticalSpacingTight else styling.itemVerticalSpacing
    Column(modifier = modifier.padding(styling.padding), verticalArrangement = Arrangement.spacedBy(itemSpacing)) {
      block.children.forEachIndexed { index, item ->
        val taskInfo = extractTaskListItemInfo(item)
        Row(verticalAlignment = Alignment.Top) {
          if (taskInfo != null) {
            DisableSelection {
              Box(modifier = Modifier.padding(top = 2.dp, end = 6.dp)) { TaskListItemIcon(taskInfo) }
            }
          } else {
            DisableSelection {
              val number = block.startFrom + index
              val formattedNumber = styling.numberFormatStyles.formatFor(item.level).formatNumber(number)
              Text(
                text = "$formattedNumber${block.delimiter}",
                style = styling.numberStyle,
                color = styling.numberStyle.color.takeOrElse { LocalContentColor.current },
                modifier =
                  Modifier.focusProperties { canFocus = false }
                    .widthIn(min = styling.numberMinWidth)
                    .pointerHoverIcon(PointerIcon.Default, overrideDescendants = true),
                textAlign = styling.numberTextAlign,
              )
            }
          }
          Spacer(Modifier.width(styling.numberContentGap))
          CompositionLocalProvider(LocalTaskListItemInfo provides taskInfo) {
            RenderBlock(item, enabled, onUrlClick, Modifier.weight(1f))
          }
        }
      }
    }
  }

  @Composable
  override fun RenderParagraph(
    block: MarkdownBlock.Paragraph,
    styling: MarkdownStyling.Paragraph,
    enabled: Boolean,
    onUrlClick: (String) -> Unit,
    modifier: Modifier,
  ) {
    val taskInfo = LocalTaskListItemInfo.current
    val isTaskParagraph = taskInfo != null && taskInfo.paragraph === block
    val effectiveStyling =
      if (isTaskParagraph && taskInfo.isChecked) {
        styling.inlinesStyling.withStrikethrough()
      } else {
        styling.inlinesStyling
      }
    val effectiveInlineContent =
      if (isTaskParagraph) {
        remember(block.inlineContent, taskInfo.newText) {
          listOf(InlineMarkdown.Text(taskInfo.newText)) + block.inlineContent.drop(1)
        }
      } else {
        block.inlineContent
      }

    val (loadedImages, _) = resolveImages(block)
    val enableWebFavicons = LocalWebFaviconLoader.current != null
    val rendered =
      remember(
        effectiveInlineContent,
        effectiveStyling,
        enabled,
        onUrlClick,
        iconsByDestination,
        enableWebFavicons,
        inlineRenderer,
        rendererExtensions,
      ) {
        LinkIconInlineRenderer.renderInlineMarkdownWithLinkIcons(
          delegateRenderer = inlineRenderer,
          inlineMarkdown = effectiveInlineContent,
          styling = effectiveStyling,
          enabled = enabled,
          onUrlClicked = onUrlClick,
          iconsByDestination = iconsByDestination,
          enableWebFavicons = enableWebFavicons,
          rendererExtensions = rendererExtensions,
        )
      }
    val mergedInlineContent = if (loadedImages.isEmpty()) rendered.inlineContent else rendered.inlineContent + loadedImages

    val searchState = LocalSearchHighlightState.current
    val uniqueBlock = LocalLocatableBlock.current?.takeIf { it.originalBlock === block } ?: block
    val actualBlock by rememberUpdatedState(uniqueBlock)
    val startIndex = searchState.blockStartIndexFor(uniqueBlock, block)
    val matches = remember(rendered, searchState.highlightRegex) { rendered.findSearchMatchOccurrences(searchState.highlightRegex) }
    val highlighted =
      remember(rendered.text, matches, startIndex, searchState.activeMatchIndex, searchState.focusedStyle, searchState.unfocusedStyle) {
        rendered.text.highlightOccurrences(
          matches = matches,
          startIndex = startIndex,
          highlightedOccurrenceIndex = searchState.activeMatchIndex,
          focusedStyle = searchState.focusedStyle,
          unfocusedStyle = searchState.unfocusedStyle,
        )
      }

    val activeIdx = searchState.activeMatchIndex
    val localFocusedIdx =
      if (activeIdx != null && startIndex != null && activeIdx in startIndex until (startIndex + matches.size)) {
        activeIdx - startIndex
      } else {
        null
      }

    val textColor = effectiveStyling.textStyle.color.takeOrElse { LocalContentColor.current }
    val mergedStyle = effectiveStyling.textStyle.merge(TextStyle(color = textColor))
    val synchronizer = (JewelTheme.markdownMode as? MarkdownMode.EditorPreview)?.scrollingSynchronizer
    val isLocatable = actualBlock is ScrollingSynchronizer.LocatableMarkdownBlock
    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

    val textContent: @Composable () -> Unit = {
      BringIntoViewFocusedMatch(
        isFocused = localFocusedIdx != null,
        highlightedOccurrenceIndex = activeIdx,
        focusedMatchRange = localFocusedIdx?.let { matches[it].focusRange },
        textLayoutResult = textLayoutResult,
        modifier = modifier,
      ) { scrollMod ->
        ScalableInlineText(
          text = highlighted,
          inlineContent = mergedInlineContent,
          hasScalableImages = loadedImages.isNotEmpty(),
          style = mergedStyle,
          modifier = scrollMod,
          onTextLayout = { layout ->
            textLayoutResult = layout
            if (isLocatable) {
              synchronizer?.acceptTextLayout(actualBlock, layout)
            }
          },
        )
      }
    }

    if (synchronizer != null && isLocatable) {
      AutoScrollableBlock(actualBlock, synchronizer, content = textContent)
    } else {
      textContent()
    }
  }

  @Composable
  override fun RenderHeading(
    block: MarkdownBlock.Heading,
    styling: MarkdownStyling.Heading.HN,
    enabled: Boolean,
    onUrlClick: (String) -> Unit,
    modifier: Modifier,
  ) {
    val (loadedImages, _) = resolveImages(block)
    val enableWebFavicons = LocalWebFaviconLoader.current != null
    val rendered =
      remember(
        block.inlineContent,
        styling.inlinesStyling,
        enabled,
        onUrlClick,
        iconsByDestination,
        enableWebFavicons,
        inlineRenderer,
        rendererExtensions,
      ) {
        LinkIconInlineRenderer.renderInlineMarkdownWithLinkIcons(
          delegateRenderer = inlineRenderer,
          inlineMarkdown = block.inlineContent,
          styling = styling.inlinesStyling,
          enabled = enabled,
          onUrlClicked = onUrlClick,
          iconsByDestination = iconsByDestination,
          enableWebFavicons = enableWebFavicons,
          rendererExtensions = rendererExtensions,
        )
      }
    val mergedInlineContent = if (loadedImages.isEmpty()) rendered.inlineContent else rendered.inlineContent + loadedImages

    val searchState = LocalSearchHighlightState.current
    val uniqueBlock = LocalLocatableBlock.current?.takeIf { it.originalBlock === block } ?: block
    val actualBlock by rememberUpdatedState(uniqueBlock)
    val startIndex = searchState.blockStartIndexFor(uniqueBlock, block)
    val matches = remember(rendered, searchState.highlightRegex) { rendered.findSearchMatchOccurrences(searchState.highlightRegex) }
    val highlighted =
      remember(rendered.text, matches, startIndex, searchState.activeMatchIndex, searchState.focusedStyle, searchState.unfocusedStyle) {
        rendered.text.highlightOccurrences(
          matches = matches,
          startIndex = startIndex,
          highlightedOccurrenceIndex = searchState.activeMatchIndex,
          focusedStyle = searchState.focusedStyle,
          unfocusedStyle = searchState.unfocusedStyle,
        )
      }

    val activeIdx = searchState.activeMatchIndex
    val localFocusedIdx =
      if (activeIdx != null && startIndex != null && activeIdx in startIndex until (startIndex + matches.size)) {
        activeIdx - startIndex
      } else {
        null
      }

    val textColor = styling.inlinesStyling.textStyle.color.takeOrElse { LocalContentColor.current }
    val mergedStyle = styling.inlinesStyling.textStyle.merge(TextStyle(color = textColor))
    val synchronizer = (JewelTheme.markdownMode as? MarkdownMode.EditorPreview)?.scrollingSynchronizer
    val isLocatable = actualBlock is ScrollingSynchronizer.LocatableMarkdownBlock
    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

    // ScrollSyncMarkdownBlockRenderer.RenderHeading(Heading, MarkdownStyling.Heading, ...) already wraps this in AutoScrollableBlock.
    Column(modifier = modifier.padding(styling.padding)) {
      BringIntoViewFocusedMatch(
        isFocused = localFocusedIdx != null,
        highlightedOccurrenceIndex = activeIdx,
        focusedMatchRange = localFocusedIdx?.let { matches[it].focusRange },
        textLayoutResult = textLayoutResult,
      ) { scrollMod ->
        ScalableInlineText(
          text = highlighted,
          inlineContent = mergedInlineContent,
          hasScalableImages = loadedImages.isNotEmpty(),
          style = mergedStyle,
          textAlign = TextAlign.Start,
          modifier = scrollMod,
          onTextLayout = { layout ->
            textLayoutResult = layout
            if (isLocatable) {
              synchronizer?.acceptTextLayout(actualBlock, layout)
            }
          },
        )
      }
      if (styling.underlineWidth > 0.dp && styling.underlineColor.isSpecified) {
        Spacer(Modifier.height(styling.underlineGap))
        Divider(
          orientation = Orientation.Horizontal,
          modifier = Modifier.fillMaxWidth(),
          color = styling.underlineColor,
          thickness = styling.underlineWidth,
        )
      }
    }
  }

  private fun InlinesStyling.withStrikethrough(): InlinesStyling =
    InlinesStyling(
      textStyle = textStyle.copy(textDecoration = TextDecoration.LineThrough),
      inlineCode = inlineCode.copy(textDecoration = TextDecoration.LineThrough),
      link = link.copy(textDecoration = TextDecoration.LineThrough),
      linkDisabled = linkDisabled.copy(textDecoration = TextDecoration.LineThrough),
      linkFocused = linkFocused.copy(textDecoration = TextDecoration.LineThrough),
      linkHovered = linkHovered.copy(textDecoration = TextDecoration.LineThrough),
      linkPressed = linkPressed.copy(textDecoration = TextDecoration.LineThrough),
      linkVisited = linkVisited.copy(textDecoration = TextDecoration.LineThrough),
      emphasis = emphasis.copy(textDecoration = TextDecoration.LineThrough),
      strongEmphasis = strongEmphasis.copy(textDecoration = TextDecoration.LineThrough),
      inlineHtml = inlineHtml.copy(textDecoration = TextDecoration.LineThrough),
    )

  private enum class TaskListItemKind {
    Checked,
    Unchecked,
    InProgress,
  }

  private data class TaskListItemInfo(
    val kind: TaskListItemKind,
    val newText: String,
    val paragraph: MarkdownBlock.Paragraph,
  ) {
    val isChecked: Boolean
      get() = kind == TaskListItemKind.Checked
  }

  @Composable
  private fun TaskListItemIcon(info: TaskListItemInfo) {
    val icon =
      when (info.kind) {
        TaskListItemKind.Checked -> StudioMarkdownIcons.TaskListItemChecked
        TaskListItemKind.Unchecked -> StudioMarkdownIcons.TaskListItemUnchecked
        TaskListItemKind.InProgress -> StudioMarkdownIcons.TaskListItemInProgress
      }
    MarkdownLinkIconView(icon = icon, modifier = Modifier.size(16.dp).testTag("TaskListItemIcon"))
  }

  private fun extractTaskListItemInfo(item: MarkdownBlock.ListItem): TaskListItemInfo? {
    val firstChildRaw = item.children.firstOrNull() ?: return null
    val firstChild =
      ((firstChildRaw as? ScrollingSynchronizer.LocatableMarkdownBlock)?.originalBlock ?: firstChildRaw) as? MarkdownBlock.Paragraph
        ?: return null
    val firstInline = firstChild.inlineContent.firstOrNull() as? InlineMarkdown.Text ?: return null
    val content = firstInline.content
    val kind =
      when {
        content.startsWith("[x]") || content.startsWith("[X]") -> TaskListItemKind.Checked
        content.startsWith("[ ]") -> TaskListItemKind.Unchecked
        content.startsWith("[/]") -> TaskListItemKind.InProgress
        else -> return null
      }
    val stripped = stripTaskListPrefix(content) ?: return null
    return TaskListItemInfo(kind, stripped, firstChild)
  }

  private fun MarkdownStyling.List.Unordered.BulletCharStyles.formatFor(level: Int): Char =
    when (level) {
      0 -> firstLevel
      1 -> secondLevel
      else -> thirdLevel
    }

  private fun MarkdownStyling.List.Ordered.NumberFormatStyles.formatFor(level: Int) =
    when (level) {
      0 -> firstLevel
      1 -> secondLevel
      else -> thirdLevel
    }

  companion object {
    private val LocalLocatableBlock = compositionLocalOf<ScrollingSynchronizer.LocatableMarkdownBlock?> { null }
    private val LocalTaskListItemInfo: ProvidableCompositionLocal<TaskListItemInfo?> = staticCompositionLocalOf { null }

    fun createInlineMarkdownRenderer(rendererExtensions: List<MarkdownRendererExtension>): InlineMarkdownRenderer =
      DefaultInlineMarkdownRenderer(rendererExtensions)
  }
}

/**
 * Renders [Text] with inline content, proportionally downscaling wide image placeholders when [hasScalableImages] is true so
 * screenshots/diagrams never clip horizontally while preserving intrinsic measurements for tables.
 */
@Composable
private fun ScalableInlineText(
  text: AnnotatedString,
  inlineContent: Map<String, InlineTextContent>,
  hasScalableImages: Boolean,
  style: TextStyle,
  modifier: Modifier = Modifier,
  textAlign: TextAlign = TextAlign.Unspecified,
  onTextLayout: (TextLayoutResult) -> Unit = {},
) {
  if (!hasScalableImages || inlineContent.isEmpty()) {
    Text(
      text = text,
      inlineContent = inlineContent,
      style = style,
      textAlign = textAlign,
      modifier = modifier,
      onTextLayout = onTextLayout,
    )
    return
  }

  val density = LocalDensity.current
  val textMeasurer = rememberTextMeasurer()
  val mergedStyle = remember(style, textAlign) { style.merge(TextStyle(textAlign = textAlign)) }

  fun measureHeightForWidth(width: Int): Int {
    val availableWidth = if (width == Constraints.Infinity) Int.MAX_VALUE else width
    val scaled = scaleInlineContentForWidth(inlineContent, availableWidth, density)
    val placeholders =
      text.getStringAnnotations(INLINE_CONTENT_TAG, 0, text.length).mapNotNull { range ->
        scaled[range.item]?.let { AnnotatedString.Range(it.placeholder, range.start, range.end) }
      }
    val constraints = if (width == Constraints.Infinity) Constraints() else Constraints(maxWidth = width)
    return textMeasurer.measure(text = text, style = mergedStyle, placeholders = placeholders, constraints = constraints).size.height
  }

  val measurePolicy =
    remember(text, inlineContent, mergedStyle, textMeasurer, density) {
      object : MeasurePolicy {
        override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
          val placeable = measurables.firstOrNull()?.measure(constraints)
          return layout(
            width = placeable?.width ?: constraints.minWidth,
            height = placeable?.height ?: constraints.minHeight,
            alignmentLines =
              buildMap {
                placeable?.get(FirstBaseline)?.takeIf { it != AlignmentLine.Unspecified }?.let { put(FirstBaseline, it) }
                placeable?.get(LastBaseline)?.takeIf { it != AlignmentLine.Unspecified }?.let { put(LastBaseline, it) }
              },
          ) {
            placeable?.place(0, 0)
          }
        }

        override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int {
          val placeholders =
            text.getStringAnnotations(INLINE_CONTENT_TAG, 0, text.length).mapNotNull { range ->
              inlineContent[range.item]?.let { AnnotatedString.Range(it.placeholder, range.start, range.end) }
            }
          return textMeasurer
            .measure(text = text, style = mergedStyle, softWrap = false, maxLines = 1, placeholders = placeholders)
            .size
            .width
        }

        override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int = 0

        override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
          measureHeightForWidth(width)

        override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
          measureHeightForWidth(width)
      }
    }

  Layout(
    modifier = modifier,
    measurePolicy = measurePolicy,
    content = {
      SubcomposeLayout { constraints ->
        val availableWidth = if (constraints.maxWidth == Constraints.Infinity) Int.MAX_VALUE else constraints.maxWidth
        val scaledContent = scaleInlineContentForWidth(inlineContent, availableWidth, density)
        val measurables =
          subcompose(Unit) {
            Text(
              text = text,
              inlineContent = scaledContent,
              style = style,
              textAlign = textAlign,
              onTextLayout = onTextLayout,
            )
          }
        val placeable = measurables.firstOrNull()?.measure(constraints)
        layout(
          width = placeable?.width ?: constraints.minWidth,
          height = placeable?.height ?: constraints.minHeight,
          alignmentLines =
            buildMap {
              placeable?.get(FirstBaseline)?.takeIf { it != AlignmentLine.Unspecified }?.let { put(FirstBaseline, it) }
              placeable?.get(LastBaseline)?.takeIf { it != AlignmentLine.Unspecified }?.let { put(LastBaseline, it) }
            },
        ) {
          placeable?.place(0, 0)
        }
      }
    },
  )
}

private const val INLINE_CONTENT_TAG = "androidx.compose.foundation.text.inlineContent"

internal fun scaleInlineContentForWidth(
  content: Map<String, InlineTextContent>,
  availableWidthPx: Int,
  density: Density,
): Map<String, InlineTextContent> {
  if (availableWidthPx <= 0 || availableWidthPx == Int.MAX_VALUE) return content
  var changed = false
  val scaled = content.mapValues { (_, inlineContent) ->
    val placeholder = inlineContent.placeholder
    if (placeholder.width.type != TextUnitType.Sp || placeholder.height.type != TextUnitType.Sp) return@mapValues inlineContent
    val widthPx = with(density) { placeholder.width.roundToPx() }
    if (widthPx <= 0 || availableWidthPx >= widthPx) {
      inlineContent
    } else {
      changed = true
      val scale = availableWidthPx.toFloat() / widthPx
      InlineTextContent(
        placeholder =
          Placeholder(
            width = placeholder.width * scale,
            height = placeholder.height * scale,
            placeholderVerticalAlign = placeholder.placeholderVerticalAlign,
          ),
        children = inlineContent.children,
      )
    }
  }
  return if (changed) scaled else content
}

/**
 * Strips a leading task-list marker (`[x]`, `[X]`, `[ ]`, or `[/]`, followed by end-of-string or whitespace) from [content], returning the
 * remaining trimmed text, or `null` if [content] does not begin with a task-list marker.
 */
internal fun stripTaskListPrefix(content: String): String? {
  if (content.length < 3) return null
  val hasMarker = content.startsWith("[x]") || content.startsWith("[X]") || content.startsWith("[ ]") || content.startsWith("[/]")
  if (!hasMarker) return null
  if (content.length > 3 && !content[3].isWhitespace()) return null
  return content.substring(3).trimStart()
}
