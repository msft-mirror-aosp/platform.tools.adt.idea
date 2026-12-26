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

import com.android.tools.idea.markdown.extensions.StudioMarkdownLinkIconProvider
import com.android.tools.idea.markdown.icons.MarkdownLinkIcon
import com.android.tools.idea.markdown.icons.resolveFileIconByName
import com.android.tools.idea.markdown.icons.toMarkdownLinkIconOrNull
import com.android.tools.idea.markdown.navigation.isRelativeLinkCandidate
import com.android.tools.idea.markdown.ui.extractTableCellContents
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.vfs.VirtualFile
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.WithChildBlocks
import org.jetbrains.jewel.markdown.extensions.github.alerts.GitHubAlert
import org.jetbrains.jewel.markdown.scrolling.ScrollingSynchronizer

/**
 * Post-processes a parsed Markdown AST so:
 * 1. File links render with inline file-type icons (and plugin-contributed icons/titles via [StudioMarkdownLinkIconProvider]).
 * 2. Relative image paths (`![alt](./diagram.png)`) are resolved against [sourceFile]'s parent directory into `file://` URIs so Coil3 can
 *    load local images.
 *
 * All transforms are identity-preserving and maintain `ScrollingSynchronizer.LocatableMarkdownBlock` wrappers 1:1.
 */
@OptIn(ExperimentalJewelApi::class)
@Suppress("OPT_IN_USAGE", "UnstableApiUsage")
class MarkdownLinkRewriter(
  private val sourceFile: VirtualFile? = null,
  private val fileIconResolver: (String) -> MarkdownLinkIcon? = { fileName ->
    resolveStandardFileIcon(fileName)
  },
  private val extensionProviders: () -> List<StudioMarkdownLinkIconProvider> = {
    if (ApplicationManager.getApplication() != null) {
      StudioMarkdownLinkIconProvider.EP_NAME.extensionsIfPointIsRegistered
    } else {
      emptyList()
    }
  },
) : MarkdownRewriter {

  private val baseDir: Path? by lazy {
    sourceFile?.takeIf { it.isInLocalFileSystem }?.fileSystem?.getNioPath(sourceFile)?.parent
  }

  override fun rewrite(processed: ProcessedMarkdown): ProcessedMarkdown {
    val iconsByDestination = processed.iconsByDestination.toMutableMap()
    val providers = extensionProviders()
    val rewrittenBlocks = rewriteBlocks(processed.blocks, iconsByDestination, providers)
    return if (rewrittenBlocks === processed.blocks && iconsByDestination == processed.iconsByDestination) {
      processed
    } else {
      ProcessedMarkdown(blocks = rewrittenBlocks, iconsByDestination = iconsByDestination)
    }
  }

  fun rewrite(blocks: List<MarkdownBlock>): ProcessedMarkdown = rewrite(ProcessedMarkdown(blocks))

  private fun rewriteBlock(
    block: MarkdownBlock,
    iconsByDestination: MutableMap<String, MarkdownLinkIcon>,
    providers: List<StudioMarkdownLinkIconProvider>,
  ): MarkdownBlock =
    when (block) {
      is ScrollingSynchronizer.LocatableMarkdownBlock -> {
        val rewrittenOriginal = rewriteBlock(block.originalBlock, iconsByDestination, providers)
        if (rewrittenOriginal === block.originalBlock) block
        else ScrollingSynchronizer.LocatableMarkdownBlock(rewrittenOriginal, block.lines)
      }
      is MarkdownBlock.Paragraph -> {
        val content = rewriteInlineContent(block.inlineContent, iconsByDestination, providers)
        if (content === block.inlineContent) block else MarkdownBlock.Paragraph(content)
      }
      is MarkdownBlock.Heading -> {
        val content = rewriteInlineContent(block.inlineContent, iconsByDestination, providers)
        if (content === block.inlineContent) block else MarkdownBlock.Heading(content, block.level)
      }
      is MarkdownBlock.BlockQuote -> {
        val children = rewriteBlocks(block.children, iconsByDestination, providers)
        if (children === block.children) block else MarkdownBlock.BlockQuote(children)
      }
      is MarkdownBlock.ListBlock.OrderedList -> {
        val children = rewriteListItems(block.children, iconsByDestination, providers)
        if (children === block.children) block
        else MarkdownBlock.ListBlock.OrderedList(children, block.isTight, block.startFrom, block.delimiter)
      }
      is MarkdownBlock.ListBlock.UnorderedList -> {
        val children = rewriteListItems(block.children, iconsByDestination, providers)
        if (children === block.children) block else MarkdownBlock.ListBlock.UnorderedList(children, block.isTight, block.marker)
      }
      is MarkdownBlock.ListItem -> {
        val children = rewriteBlocks(block.children, iconsByDestination, providers)
        if (children === block.children) block else MarkdownBlock.ListItem(children = children, level = block.level)
      }
      is GitHubAlert -> {
        val content = rewriteBlocks(block.content, iconsByDestination, providers)
        if (content === block.content) block else rewriteAlert(block, content)
      }
      is MarkdownBlock.HtmlBlockWithAttributes -> {
        val rewritten = rewriteBlock(block.mdBlock, iconsByDestination, providers)
        if (rewritten === block.mdBlock) block else MarkdownBlock.HtmlBlockWithAttributes(rewritten, block.attributes)
      }
      is WithChildBlocks -> {
        rewriteBlocks(block.children, iconsByDestination, providers)
        block
      }
      else -> {
        val tableCells = extractTableCellContents(block)
        if (tableCells != null) {
          for (cellContent in tableCells) {
            collectIconsFromInlineContent(cellContent, iconsByDestination, providers)
          }
        }
        block
      }
    }

  private fun rewriteAlert(alert: GitHubAlert, content: List<MarkdownBlock>): GitHubAlert =
    when (alert) {
      is GitHubAlert.Caution -> GitHubAlert.Caution(content)
      is GitHubAlert.Important -> GitHubAlert.Important(content)
      is GitHubAlert.Note -> GitHubAlert.Note(content)
      is GitHubAlert.Tip -> GitHubAlert.Tip(content)
      is GitHubAlert.Warning -> GitHubAlert.Warning(content)
    }

  private fun rewriteBlocks(
    blocks: List<MarkdownBlock>,
    iconsByDestination: MutableMap<String, MarkdownLinkIcon>,
    providers: List<StudioMarkdownLinkIconProvider>,
  ): List<MarkdownBlock> {
    var result: MutableList<MarkdownBlock>? = null
    for (i in blocks.indices) {
      val block = blocks[i]
      val rewritten = rewriteBlock(block, iconsByDestination, providers)
      if (rewritten !== block && result == null) {
        result = blocks.toMutableList()
      }
      result?.set(i, rewritten)
    }
    return result ?: blocks
  }

  private fun rewriteListItems(
    items: List<MarkdownBlock.ListItem>,
    iconsByDestination: MutableMap<String, MarkdownLinkIcon>,
    providers: List<StudioMarkdownLinkIconProvider>,
  ): List<MarkdownBlock.ListItem> {
    var result: MutableList<MarkdownBlock.ListItem>? = null
    for (i in items.indices) {
      val item = items[i]
      val children = rewriteBlocks(item.children, iconsByDestination, providers)
      if (children !== item.children) {
        if (result == null) {
          result = items.toMutableList()
        }
        result[i] = MarkdownBlock.ListItem(children = children, level = item.level)
      }
    }
    return result ?: items
  }

  private fun rewriteInlineContent(
    nodes: List<InlineMarkdown>,
    iconsByDestination: MutableMap<String, MarkdownLinkIcon>,
    providers: List<StudioMarkdownLinkIconProvider>,
  ): List<InlineMarkdown> {
    var result: MutableList<InlineMarkdown>? = null
    for (i in nodes.indices) {
      val node = nodes[i]
      val rewritten = rewriteInline(node, iconsByDestination, providers)
      if (rewritten !== node && result == null) {
        result = nodes.toMutableList()
      }
      result?.set(i, rewritten)
    }
    return result ?: nodes
  }

  private fun rewriteInline(
    node: InlineMarkdown,
    iconsByDestination: MutableMap<String, MarkdownLinkIcon>,
    providers: List<StudioMarkdownLinkIconProvider>,
  ): InlineMarkdown =
    when (node) {
      is InlineMarkdown.Link -> rewriteLink(node, iconsByDestination, providers)
      is InlineMarkdown.Image -> rewriteImage(node)
      is InlineMarkdown.Emphasis -> {
        val children = rewriteInlineContent(node.inlineContent, iconsByDestination, providers)
        if (children === node.inlineContent) node else InlineMarkdown.Emphasis(node.delimiter, children)
      }
      is InlineMarkdown.StrongEmphasis -> {
        val children = rewriteInlineContent(node.inlineContent, iconsByDestination, providers)
        if (children === node.inlineContent) node else InlineMarkdown.StrongEmphasis(node.delimiter, children)
      }
      is InlineMarkdown.CustomDelimitedNode -> {
        collectIconsFromInlineContent(node.inlineContent, iconsByDestination, providers)
        node
      }
      else -> node
    }

  private fun collectIconsFromInlineContent(
    nodes: List<InlineMarkdown>,
    iconsByDestination: MutableMap<String, MarkdownLinkIcon>,
    providers: List<StudioMarkdownLinkIconProvider>,
  ) {
    for (node in nodes) {
      when (node) {
        is InlineMarkdown.Link -> {
          if (node.destination !in iconsByDestination) {
            resolveIconForDestination(node.destination, providers)?.let { iconsByDestination[node.destination] = it }
          }
          collectIconsFromInlineContent(node.inlineContent, iconsByDestination, providers)
        }
        is InlineMarkdown.Emphasis -> collectIconsFromInlineContent(node.inlineContent, iconsByDestination, providers)
        is InlineMarkdown.StrongEmphasis -> collectIconsFromInlineContent(node.inlineContent, iconsByDestination, providers)
        is InlineMarkdown.CustomDelimitedNode -> collectIconsFromInlineContent(node.inlineContent, iconsByDestination, providers)
        else -> Unit
      }
    }
  }

  private fun rewriteLink(
    link: InlineMarkdown.Link,
    iconsByDestination: MutableMap<String, MarkdownLinkIcon>,
    providers: List<StudioMarkdownLinkIconProvider>,
  ): InlineMarkdown.Link {
    val destination = link.destination

    // Resolve icon (plugin providers first, then standard file-type icon).
    if (destination !in iconsByDestination) {
      val icon = resolveIconForDestination(destination, providers)
      if (icon != null) {
        iconsByDestination[destination] = icon
      }
    }

    // Check if any plugin wants to rewrite the link title (e.g. *.artifact.md).
    val rewrittenTitle = providers.firstNotNullOfOrNull { provider ->
      safeProviderCall { provider.rewriteLinkTitle(destination) }
    }
    if (rewrittenTitle != null) {
      return InlineMarkdown.Link(
        destination = destination,
        title = link.title,
        inlineContent = listOf(InlineMarkdown.Text(rewrittenTitle)),
      )
    }

    val children = rewriteInlineContent(link.inlineContent, iconsByDestination, providers)
    return if (children === link.inlineContent) link else InlineMarkdown.Link(destination, link.title, children)
  }

  private fun rewriteImage(image: InlineMarkdown.Image): InlineMarkdown.Image {
    val resolvedSource = resolveRelativeImageSource(image.source) ?: return image
    return InlineMarkdown.Image(
      source = resolvedSource,
      alt = image.alt,
      title = image.title,
      inlineContent = image.inlineContent,
    )
  }

  private fun resolveRelativeImageSource(source: String): String? {
    val trimmed = source.trim()
    val dir = baseDir ?: return null
    if (!isRelativeLinkCandidate(trimmed)) return null
    val pathWithoutQueryOrHash = trimmed.substringBefore('#').substringBefore('?')
    if (pathWithoutQueryOrHash.isEmpty()) return null
    val resolved = resolveExistingFile(dir, pathWithoutQueryOrHash) ?: resolveUrlDecodedFile(dir, pathWithoutQueryOrHash) ?: return null
    return resolved.toUri().toString()
  }

  private fun resolveIconForDestination(
    destination: String,
    providers: List<StudioMarkdownLinkIconProvider>,
  ): MarkdownLinkIcon? {
    for (provider in providers) {
      val icon = safeProviderCall { provider.resolveIcon(destination) }
      if (icon != null) return icon
    }
    val fileName = extractFileNameForIcon(destination) ?: return null
    return fileIconResolver(fileName)
  }

  companion object {
    private val NON_FILE_SCHEMES =
      listOf(
        "http://",
        "https://",
        "mailto:",
        "tel:",
        "javascript:",
        "data:",
        "settings://",
        "source://",
        "class://",
        "method://",
        "field://",
        "symbol://",
      )

    private val COLON_LINE_SUFFIX = Regex(""":\d+(?::\d+)?(?:-\d+(?::\d+)?)?:?$""")

    /**
     * Extracts a file name suitable for file-type icon resolution from a Markdown link [destination], or returns `null` for web URLs,
     * anchors, or non-file schemes.
     */
    internal fun extractFileNameForIcon(destination: String): String? {
      val trimmed = destination.trim()
      if (trimmed.isEmpty() || trimmed.startsWith('#')) return null
      if (NON_FILE_SCHEMES.any { trimmed.startsWith(it, ignoreCase = true) }) return null
      val withoutScheme =
        when {
          trimmed.startsWith("file://", ignoreCase = true) -> trimmed.substring("file://".length)
          "://" in trimmed -> return null
          else -> trimmed
        }
      val withoutFragment = withoutScheme.substringBefore('#').substringBefore('?')
      val withoutLineSuffix = COLON_LINE_SUFFIX.replace(withoutFragment, "")
      val normalized = withoutLineSuffix.trimEnd('/', '\\')
      if (normalized.isEmpty()) return null
      val fileName = normalized.substringAfterLast('/').substringAfterLast('\\')
      // Require a file extension (or dotfile) to avoid mistaking plain words/paths for files.
      val dotIndex = fileName.lastIndexOf('.')
      if (dotIndex < 0 || dotIndex == fileName.lastIndex || fileName.length <= 1) return null
      return fileName
    }

    private fun resolveStandardFileIcon(fileName: String): MarkdownLinkIcon? {
      if (ApplicationManager.getApplication() == null) return null
      return resolveFileIconByName(fileName, includeUnknown = false)?.toMarkdownLinkIconOrNull(MarkdownLinkRewriter::class.java)
    }

    private fun resolveExistingFile(baseDir: Path, relativePath: String): Path? =
      try {
        val candidate = baseDir.resolve(relativePath).toAbsolutePath().normalize()
        candidate.takeIf { Files.isRegularFile(it) }
      } catch (_: InvalidPathException) {
        null
      } catch (_: SecurityException) {
        null
      }

    private fun resolveUrlDecodedFile(baseDir: Path, relativePath: String): Path? {
      if ('%' !in relativePath) return null
      val decoded =
        try {
          URLDecoder.decode(relativePath.replace("+", "%2B"), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
          return null
        }
      return if (decoded != relativePath) resolveExistingFile(baseDir, decoded) else null
    }

    private inline fun <T> safeProviderCall(block: () -> T?): T? =
      try {
        block()
      } catch (e: Exception) {
        if (e is CancellationException || e is ControlFlowException) throw e
        null
      }
  }
}
