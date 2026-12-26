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

package com.android.tools.idea.markdown

import androidx.compose.animation.core.snap
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import com.android.tools.idea.markdown.extensions.StudioMarkdownLinkIconProvider
import com.android.tools.idea.markdown.icons.MarkdownLinkIcon
import com.android.tools.idea.markdown.mermaid.PeleEngine
import com.android.tools.idea.markdown.mermaid.PeleResult
import com.android.tools.idea.markdown.mermaid.isMermaidLanguage
import com.android.tools.idea.markdown.navigation.MarkdownSymbolKind
import com.android.tools.idea.markdown.navigation.ParsedFileTarget
import com.android.tools.idea.markdown.navigation.ParsedSymbolUrl
import com.android.tools.idea.markdown.navigation.ResolvedRelativeLink
import com.android.tools.idea.markdown.navigation.isRelativeLinkCandidate
import com.android.tools.idea.markdown.navigation.parseFileTarget
import com.android.tools.idea.markdown.navigation.parseSymbolUrl
import com.android.tools.idea.markdown.navigation.resolveRelativeLink
import com.android.tools.idea.markdown.preview.SpanTaggingScrollingSynchronizer
import com.android.tools.idea.markdown.preview.charOffsetToLine
import com.android.tools.idea.markdown.preview.createUntrustedImageSourceResolver
import com.android.tools.idea.markdown.preview.findHeadingLineForAnchor
import com.android.tools.idea.markdown.preview.registerLocatableBlocks
import com.android.tools.idea.markdown.preview.slugifyHeading
import com.android.tools.idea.markdown.rewriters.HtmlCommentFilterExtension
import com.android.tools.idea.markdown.rewriters.MarkdownLinkRewriter
import com.android.tools.idea.markdown.rewriters.MarkdownMathRewriter
import com.android.tools.idea.markdown.rewriters.ProcessedMarkdown
import com.android.tools.idea.markdown.ui.LinkIconInlineRenderer
import com.android.tools.idea.markdown.ui.RenderedInlineMarkdown
import com.android.tools.idea.markdown.ui.buildSearchHighlightRegex
import com.android.tools.idea.markdown.ui.computeSearchMatchIndex
import com.android.tools.idea.markdown.ui.extractInlineText
import com.android.tools.idea.markdown.ui.findSearchMatchOccurrences
import com.android.tools.idea.markdown.ui.highlightOccurrences
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.MarkdownMode
import org.jetbrains.jewel.markdown.extensions.github.alerts.GitHubAlert
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughNode
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughRendererExtension
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableProcessorExtension
import org.jetbrains.jewel.markdown.processing.MarkdownProcessor
import org.jetbrains.jewel.markdown.rendering.DefaultInlineMarkdownRenderer
import org.jetbrains.jewel.markdown.rendering.InlinesStyling
import org.jetbrains.jewel.markdown.scrolling.ScrollingSynchronizer
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class StudioMarkdownCoreTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private fun createFile(path: Path): Path {
    Files.createDirectories(path.parent)
    return Files.writeString(path, "# Test\n")
  }

  @Test
  fun relativeLinkResolvesSiblingNestedAndUrlEncodedFiles() {
    val convDir = Files.createDirectories(tempFolder.root.toPath().resolve("conv-1"))
    val sibling = createFile(convDir.resolve("walkthrough.md"))
    val nested = createFile(convDir.resolve("scratch/notes.md"))
    val otherConv = createFile(tempFolder.root.toPath().resolve("conv-2/summary.md"))
    val spaced = createFile(convDir.resolve("my plan.md"))

    assertThat(resolveRelativeLink("walkthrough.md", convDir))
      .isEqualTo(ResolvedRelativeLink(sibling.toAbsolutePath().normalize(), sibling.invariantSeparatorsPathString))

    assertThat(resolveRelativeLink("scratch/notes.md#L10-L20", convDir))
      .isEqualTo(ResolvedRelativeLink(nested.toAbsolutePath().normalize(), "${nested.invariantSeparatorsPathString}#L10-L20"))

    assertThat(resolveRelativeLink("../conv-2/summary.md:42:8", convDir))
      .isEqualTo(ResolvedRelativeLink(otherConv.toAbsolutePath().normalize(), "${otherConv.invariantSeparatorsPathString}:42:8"))

    assertThat(resolveRelativeLink("my%20plan.md#L5", convDir))
      .isEqualTo(ResolvedRelativeLink(spaced.toAbsolutePath().normalize(), "${spaced.invariantSeparatorsPathString}#L5"))
  }

  @Test
  fun relativeLinkReturnsNullForMissingFilesAndDirectories() {
    val convDir = Files.createDirectories(tempFolder.root.toPath().resolve("conv-1"))
    Files.createDirectories(convDir.resolve("scratch"))

    assertThat(resolveRelativeLink("app/src/main/MainActivity.kt#L15", convDir)).isNull()
    assertThat(resolveRelativeLink("scratch", convDir)).isNull()
  }

  @Test
  fun nonRelativeUrlsAreRejectedAsRelativeLinkCandidates() {
    for (nonRelative in
      listOf(
        "",
        "#section-heading",
        "/abs/path/plan.md",
        "\\unc\\server\\plan.md",
        "https://developer.android.com",
        "http://example.com",
        "file:///Users/alice/plan.md",
        "file://class://com.example.MyClass",
        "settings://com.android.studio.ml.McpConfigurable",
        "mailto:alice@example.com",
        "jar:file:/path/lib.jar!/Entry.class",
        "C:/Users/alice/plan.md",
        "C:\\Users\\alice\\plan.md",
      )) {
      assertThat(isRelativeLinkCandidate(nonRelative)).isFalse()
    }

    assertThat(isRelativeLinkCandidate("walkthrough.md:42")).isTrue()
    assertThat(isRelativeLinkCandidate("a:10")).isTrue()
  }

  @Test
  fun parseSymbolUrlHandlesAllSchemes() {
    assertThat(parseSymbolUrl("class://com.example.MainActivity"))
      .isEqualTo(ParsedSymbolUrl("com.example.MainActivity", MarkdownSymbolKind.CLASS))
    assertThat(parseSymbolUrl("method://com.example.MainActivity#onCreate"))
      .isEqualTo(ParsedSymbolUrl("com.example.MainActivity#onCreate", MarkdownSymbolKind.METHOD))
    assertThat(parseSymbolUrl("field://com.example.MainActivity#count"))
      .isEqualTo(ParsedSymbolUrl("com.example.MainActivity#count", MarkdownSymbolKind.FIELD))
    assertThat(parseSymbolUrl("symbol://myHelper")).isEqualTo(ParsedSymbolUrl("myHelper", MarkdownSymbolKind.ANY))
    assertThat(parseSymbolUrl("file://class://com.example.Foo")).isEqualTo(ParsedSymbolUrl("com.example.Foo", MarkdownSymbolKind.CLASS))
    assertThat(parseSymbolUrl("https://example.com")).isNull()
  }

  @Test
  fun parseFileTargetExtractsLineRangeAndColumn() {
    assertThat(parseFileTarget("/src/Main.kt#L10")).isEqualTo(ParsedFileTarget("/src/Main.kt", line = 10, endLine = null, column = null))
    assertThat(parseFileTarget("/src/Main.kt#L10-L20")).isEqualTo(ParsedFileTarget("/src/Main.kt", line = 10, endLine = 20, column = null))
    assertThat(parseFileTarget("/src/Main.kt:42:8")).isEqualTo(ParsedFileTarget("/src/Main.kt", line = 42, endLine = null, column = 8))
    assertThat(parseFileTarget("file:///tmp/my%20file.kt#L5"))
      .isEqualTo(ParsedFileTarget("/tmp/my file.kt", line = 5, endLine = null, column = null))
    assertThat(parseFileTarget("FILE:///tmp/Foo.kt?rev=1#L12"))
      .isEqualTo(ParsedFileTarget("/tmp/Foo.kt", line = 12, endLine = null, column = null))
    assertThat(parseFileTarget("file://localhost/tmp/Foo.kt#L12"))
      .isEqualTo(ParsedFileTarget("/tmp/Foo.kt", line = 12, endLine = null, column = null))
    assertThat(parseFileTarget("/tmp/report%20v1.kt#L5"))
      .isEqualTo(ParsedFileTarget("/tmp/report%20v1.kt", line = 5, endLine = null, column = null))
  }

  @Test
  fun htmlCommentFilterStripsCommentsAndKeepsContent() {
    val processor = MarkdownProcessor(listOf(HtmlCommentFilterExtension))
    val blocks = processor.processMarkdownDocument("<!-- hidden -->\n\nVisible <!-- inline --> text")
    assertThat(blocks).hasSize(1)
    val paragraph = blocks.single() as MarkdownBlock.Paragraph
    val text = extractInlineText(paragraph.inlineContent)
    assertThat(text).doesNotContain("hidden")
    assertThat(text).doesNotContain("inline")
    assertThat(text).contains("Visible")
    assertThat(text).contains("text")
  }

  @Test
  fun mathRewriterSymbolifiesInlineMathAndPreservesLocatableBlocks() {
    val processor = MarkdownProcessor()
    val parsed = processor.processMarkdownDocument("Area is \$\\pi r^2\$ and \$\\alpha + \\beta\$.")
    val locatable = parsed.mapIndexed { idx, block -> ScrollingSynchronizer.LocatableMarkdownBlock(block, idx..idx) }

    val rewritten = MarkdownMathRewriter.rewrite(ProcessedMarkdown(locatable))
    val wrapped = rewritten.blocks.single() as ScrollingSynchronizer.LocatableMarkdownBlock
    assertThat(wrapped.lines).isEqualTo(0..0)
    val text = extractInlineText((wrapped.originalBlock as MarkdownBlock.Paragraph).inlineContent)
    assertThat(text).contains("π")
    assertThat(text).contains("α")
    assertThat(text).contains("β")
  }

  @Test
  fun linkRewriterAppliesPluginProvidersAndFileIconResolver() {
    val docIcon = MarkdownLinkIcon.Keyed(AllIconsKeys.Toolwindows.Documentation)
    val fileIcon = MarkdownLinkIcon.Keyed(AllIconsKeys.FileTypes.Text)
    val provider =
      object : StudioMarkdownLinkIconProvider {
        override fun resolveIcon(destination: String): MarkdownLinkIcon? = if (destination.endsWith(".artifact.md")) docIcon else null

        override fun rewriteLinkTitle(destination: String): String? =
          if (destination.endsWith("plan.artifact.md")) "Implementation Plan" else null
      }

    val rewriter =
      MarkdownLinkRewriter(
        fileIconResolver = { name -> if (name.endsWith(".kt")) fileIcon else null },
        extensionProviders = { listOf(provider) },
      )
    val processor = MarkdownProcessor()
    val blocks = processor.processMarkdownDocument("See [plan](plan.artifact.md) and [Main](Main.kt#L10) and [Web](https://example.com).")
    val processed = rewriter.rewrite(blocks)

    assertThat(processed.iconsByDestination["plan.artifact.md"]).isEqualTo(docIcon)
    assertThat(processed.iconsByDestination["Main.kt#L10"]).isEqualTo(fileIcon)
    assertThat(processed.iconsByDestination).doesNotContainKey("https://example.com")

    val paragraph = processed.blocks.single() as MarkdownBlock.Paragraph
    val planLink = paragraph.inlineContent.filterIsInstance<InlineMarkdown.Link>().first()
    assertThat(extractInlineText(planLink.inlineContent)).isEqualTo("Implementation Plan")
  }

  @Test
  fun extractFileNameForIconFiltersNonFileDestinations() {
    assertThat(MarkdownLinkRewriter.extractFileNameForIcon("src/MainActivity.kt#L10-L20")).isEqualTo("MainActivity.kt")
    assertThat(MarkdownLinkRewriter.extractFileNameForIcon("file:///tmp/Foo.java:42")).isEqualTo("Foo.java")
    assertThat(MarkdownLinkRewriter.extractFileNameForIcon(".gitignore")).isEqualTo(".gitignore")
    assertThat(MarkdownLinkRewriter.extractFileNameForIcon("https://developer.android.com/index.html")).isNull()
    assertThat(MarkdownLinkRewriter.extractFileNameForIcon("#heading")).isNull()
    assertThat(MarkdownLinkRewriter.extractFileNameForIcon("class://com.example.Foo")).isNull()
  }

  @Test
  fun headingAnchorLookupHandlesDuplicatesAndPunctuation() {
    assertThat(slugifyHeading("Step 1: Setup & Build!")).isEqualTo("step-1-setup-build")
    assertThat(slugifyHeading("step-1-setup--build")).isEqualTo("step-1-setup-build")

    val blocks =
      listOf(
        ScrollingSynchronizer.LocatableMarkdownBlock(
          MarkdownBlock.Heading(listOf(InlineMarkdown.Text("Overview")), level = 1),
          0..0,
        ),
        ScrollingSynchronizer.LocatableMarkdownBlock(
          MarkdownBlock.Heading(listOf(InlineMarkdown.Text("Details (Part 1)")), level = 2),
          5..5,
        ),
        ScrollingSynchronizer.LocatableMarkdownBlock(
          MarkdownBlock.Heading(listOf(InlineMarkdown.Text("Overview")), level = 2),
          12..12,
        ),
        ScrollingSynchronizer.LocatableMarkdownBlock(
          MarkdownBlock.Heading(listOf(InlineMarkdown.Text("Setup & Build")), level = 2),
          18..18,
        ),
      )

    assertThat(findHeadingLineForAnchor(blocks, "overview")).isEqualTo(0)
    assertThat(findHeadingLineForAnchor(blocks, "details-part-1")).isEqualTo(5)
    assertThat(findHeadingLineForAnchor(blocks, "details%20part%201")).isEqualTo(5)
    assertThat(findHeadingLineForAnchor(blocks, "overview-1")).isEqualTo(12)
    assertThat(findHeadingLineForAnchor(blocks, "setup--build")).isEqualTo(18)
    assertThat(findHeadingLineForAnchor(blocks, "missing")).isNull()

    val quotedBlocks =
      listOf(
        MarkdownBlock.BlockQuote(
          listOf(
            ScrollingSynchronizer.LocatableMarkdownBlock(
              MarkdownBlock.Heading(listOf(InlineMarkdown.Text("Quoted Section")), level = 2),
              20..20,
            )
          )
        )
      )
    assertThat(findHeadingLineForAnchor(quotedBlocks, "quoted-section")).isEqualTo(20)
  }

  @Test
  fun linkRewriterResolvesIconsInTablesAndHtmlBlocks() {
    val fileIcon = MarkdownLinkIcon.Keyed(AllIconsKeys.FileTypes.Text)
    val rewriter =
      MarkdownLinkRewriter(
        fileIconResolver = { name -> if (name.endsWith(".kt")) fileIcon else null },
        extensionProviders = { emptyList() },
      )
    val processor = MarkdownProcessor(extensions = listOf(GitHubTableProcessorExtension))
    val tableBlocks = processor.processMarkdownDocument("| File |\n| --- |\n| [Main.kt](src/Main.kt) |")
    val tableProcessed = rewriter.rewrite(tableBlocks)
    assertThat(tableProcessed.iconsByDestination["src/Main.kt"]).isEqualTo(fileIcon)

    val htmlBlock =
      MarkdownBlock.HtmlBlockWithAttributes(
        mdBlock = MarkdownBlock.Paragraph(listOf(InlineMarkdown.Link("src/Util.kt", null, listOf(InlineMarkdown.Text("Util.kt"))))),
        attributes = mapOf("align" to "center"),
      )
    val htmlProcessed = rewriter.rewrite(listOf(htmlBlock))
    assertThat(htmlProcessed.iconsByDestination["src/Util.kt"]).isEqualTo(fileIcon)
  }

  @Test
  fun parseFileTargetHandlesUnescapedSpacesInWindowsFileUri() {
    assertThat(parseFileTarget("file:///C:/my dir/Foo.kt#L12")).isEqualTo(ParsedFileTarget("C:/my dir/Foo.kt", line = 12))
  }

  @Test
  fun searchMatchIndexAndExcludedRangesHighlightCorrectly() {
    val processor = MarkdownProcessor()
    val blocks = processor.processMarkdownDocument("# Hello World\n\nHello again in paragraph.")
    val regex = buildSearchHighlightRegex("hello")
    assertThat(regex).isNotNull()

    val (blockStarts, _, total) = computeSearchMatchIndex(blocks, regex)
    assertThat(total).isEqualTo(2)
    assertThat(blockStarts[blocks[0]]).isEqualTo(0)
    assertThat(blockStarts[blocks[1]]).isEqualTo(1)

    val rendered =
      RenderedInlineMarkdown(
        text = AnnotatedString("\u00A0Hello world"),
        inlineContent = emptyMap(),
        excludedSearchRanges = listOf(0..0),
      )
    val occurrences = rendered.findSearchMatchOccurrences(regex)
    assertThat(occurrences).hasSize(1)
    assertThat(occurrences.single().focusRange).isEqualTo(1..5)

    val focused = SpanStyle(fontWeight = FontWeight.Bold)
    val unfocused = SpanStyle(fontWeight = FontWeight.Normal)
    val highlighted = rendered.text.highlightOccurrences(occurrences, 0, 0, focused, unfocused)
    assertThat(highlighted.spanStyles).hasSize(1)
    assertThat(highlighted.spanStyles.single().item).isEqualTo(focused)
  }

  @Test
  fun searchMatchIndexSkipsMermaidBlocksAndTaskListMarkers() {
    val processor = MarkdownProcessor()
    val markdown =
      """
      - [x] Fix bug
      - [ ] Add test
      - [/] In progress

      ```mermaid
      graph TD
        X --> Fix
      ```

      Final Fix
      """
        .trimIndent()
    val blocks = processor.processMarkdownDocument(markdown)

    val (_, _, xCount) = computeSearchMatchIndex(blocks, buildSearchHighlightRegex("x"))
    assertThat(xCount).isEqualTo(2) // "Fix" in task list + "Fix" in final paragraph (not [x] or mermaid X)

    val (_, _, bracketCount) = computeSearchMatchIndex(blocks, buildSearchHighlightRegex("[x]"))
    assertThat(bracketCount).isEqualTo(0)

    val (fixStarts, _, fixCount) = computeSearchMatchIndex(blocks, buildSearchHighlightRegex("fix"))
    assertThat(fixCount).isEqualTo(2) // Not counting "Fix" inside mermaid block
    val mermaidBlock = blocks.filterIsInstance<MarkdownBlock.CodeBlock.FencedCodeBlock>().single()
    assertThat(fixStarts).doesNotContainKey(mermaidBlock)

    val htmlWrapped =
      MarkdownBlock.HtmlBlockWithAttributes(
        mdBlock = MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text("Centered Fix text"))),
        attributes = mapOf("align" to "center"),
      )
    val (htmlStarts, _, htmlCount) = computeSearchMatchIndex(listOf(htmlWrapped), buildSearchHighlightRegex("fix"))
    assertThat(htmlCount).isEqualTo(1)
    assertThat(htmlStarts[htmlWrapped.mdBlock]).isEqualTo(0)

    val bareUnrenderedHtml =
      MarkdownBlock.HtmlBlockWithAttributes(
        mdBlock = MarkdownBlock.Paragraph(listOf(InlineMarkdown.HtmlInline("<a name=\"fix\"></a>"))),
        attributes = emptyMap(),
      )
    val (_, _, bareHtmlCount) = computeSearchMatchIndex(listOf(bareUnrenderedHtml), buildSearchHighlightRegex("fix"))
    assertThat(bareHtmlCount).isEqualTo(0)
  }

  @Test
  fun charOffsetToLineConvertsCharacterOffsetsAccurately() {
    val content = "line0\nline1\nline2"
    assertThat(charOffsetToLine(content, -5)).isEqualTo(0)
    assertThat(charOffsetToLine(content, 0)).isEqualTo(0)
    assertThat(charOffsetToLine(content, 5)).isEqualTo(0)
    assertThat(charOffsetToLine(content, 6)).isEqualTo(1)
    assertThat(charOffsetToLine(content, 12)).isEqualTo(2)
    assertThat(charOffsetToLine(content, 999)).isEqualTo(2)
  }

  @Test
  fun mermaidLanguageDetectionAndPeleRenderingWork() {
    assertThat(isMermaidLanguage("mermaid")).isTrue()
    assertThat(isMermaidLanguage("MERMAID title=\"Flow\"")).isTrue()
    assertThat(isMermaidLanguage("kotlin")).isFalse()

    val result = PeleEngine.render("graph TD\n  A --> B")
    assertThat(result).isInstanceOf(PeleResult.Svg::class.java)
    assertThat((result as PeleResult.Svg).svg).contains("<svg")
  }

  @Test
  fun mathRewriterHandlesAlertsHtmlBlocksAndStrikethrough() {
    val alert = GitHubAlert.Note(listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text("Value \$x^2\$")))))
    val htmlBlock =
      MarkdownBlock.HtmlBlockWithAttributes(
        mdBlock = MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text("Delta \$\\alpha\$"))),
        attributes = mapOf("align" to "center"),
      )
    val strikeParagraph = MarkdownBlock.Paragraph(listOf(GitHubStrikethroughNode("~~", listOf(InlineMarkdown.Text("Old \$y^2\$")))))

    val rewritten = MarkdownMathRewriter.rewrite(listOf(alert, htmlBlock, strikeParagraph))

    val rewrittenAlert = rewritten[0] as GitHubAlert.Note
    assertThat(extractInlineText((rewrittenAlert.content.single() as MarkdownBlock.Paragraph).inlineContent)).contains("x²")

    val rewrittenHtml = rewritten[1] as MarkdownBlock.HtmlBlockWithAttributes
    assertThat(extractInlineText((rewrittenHtml.mdBlock as MarkdownBlock.Paragraph).inlineContent)).contains("α")

    val rewrittenStrike = (rewritten[2] as MarkdownBlock.Paragraph).inlineContent.single() as GitHubStrikethroughNode
    assertThat(extractInlineText(rewrittenStrike.inlineContent)).contains("y²")
  }

  @Test
  fun linkIconInlineRendererPreservesIconsAndExcludedRangesInStrikethroughAndLinks() {
    val extensions = listOf(GitHubStrikethroughRendererExtension)
    val delegate = DefaultInlineMarkdownRenderer(extensions)
    val styling =
      InlinesStyling(
        textStyle = TextStyle.Default,
        inlineCode = SpanStyle(),
        link = SpanStyle(),
        linkDisabled = SpanStyle(),
        linkHovered = SpanStyle(),
        linkFocused = SpanStyle(),
        linkPressed = SpanStyle(),
        linkVisited = SpanStyle(),
        emphasis = SpanStyle(),
        strongEmphasis = SpanStyle(),
        inlineHtml = SpanStyle(),
      )
    val fileIcon = MarkdownLinkIcon.Keyed(AllIconsKeys.FileTypes.Text)
    val strikeLink =
      GitHubStrikethroughNode(
        "~~",
        listOf(InlineMarkdown.Link("src/Main.kt", null, listOf(InlineMarkdown.Text("Main.kt")))),
      )

    val renderedStrikeLink =
      LinkIconInlineRenderer.renderInlineMarkdownWithLinkIcons(
        delegateRenderer = delegate,
        inlineMarkdown = listOf(strikeLink),
        styling = styling,
        enabled = true,
        onUrlClicked = null,
        iconsByDestination = mapOf("src/Main.kt" to fileIcon),
        rendererExtensions = extensions,
      )
    assertThat(renderedStrikeLink.inlineContent).hasSize(1)
    assertThat(renderedStrikeLink.text.text).contains("Main.kt")
    assertThat(renderedStrikeLink.excludedSearchRanges).isNotEmpty()

    val imageInLink =
      InlineMarkdown.Link(
        "https://example.com",
        null,
        listOf(InlineMarkdown.Image("pic.png", "AltText", null)),
      )
    val renderedImageLink =
      LinkIconInlineRenderer.renderInlineMarkdownWithLinkIcons(
        delegateRenderer = delegate,
        inlineMarkdown = listOf(imageInLink),
        styling = styling,
        enabled = true,
        onUrlClicked = null,
        iconsByDestination = emptyMap(),
        rendererExtensions = extensions,
      )
    // Searching for "pic" must not match inside the raw image syntax " ![AltText](pic.png) ".
    val matchesForSource = renderedImageLink.findSearchMatchOccurrences(buildSearchHighlightRegex("pic"))
    assertThat(matchesForSource).isEmpty()
    val matchesForAlt = renderedImageLink.findSearchMatchOccurrences(buildSearchHighlightRegex("AltText"))
    assertThat(matchesForAlt).hasSize(1)
  }

  @Test
  fun untrustedImageSourceResolverBlocksRemoteAndOutsideProjectPaths() {
    val projectRoot = tempFolder.newFolder("project").toPath()
    val docsDir = Files.createDirectories(projectRoot.resolve("docs"))
    val assetsDir = Files.createDirectories(projectRoot.resolve("assets"))
    val logo = Files.writeString(assetsDir.resolve("logo.png"), "png")
    val diagram = Files.writeString(docsDir.resolve("diagram.png"), "png")
    val outsideSecret = Files.writeString(tempFolder.root.toPath().resolve("secret.png"), "secret")
    val escapingSymlink = Files.createSymbolicLink(docsDir.resolve("escape.png"), outsideSecret)
    val resolver = createUntrustedImageSourceResolver(baseDir = docsDir, projectRoot = projectRoot)

    assertThat(resolver.resolve("https://evil.example/tracker.png")).isNull()
    assertThat(resolver.resolve("http://127.0.0.1:8080/ssrf.png")).isNull()
    assertThat(resolver.resolve("file:///etc/passwd")).isNull()
    assertThat(resolver.resolve("data:image/png;base64,AAAA")).isNull()
    assertThat(resolver.resolve("//evil.example/tracker.png")).isNull()
    assertThat(resolver.resolve("/etc/passwd")).isNull()
    assertThat(resolver.resolve("../../secret.png")).isNull()
    assertThat(resolver.resolve("escape.png")).isNull()
    assertThat(resolver.resolve(escapingSymlink.toUri().toString())).isNull()
    assertThat(resolver.resolve("../assets/logo.png")).isEqualTo(logo.toRealPath().toString())
    assertThat(resolver.resolve("diagram.png")).isEqualTo(diagram.toRealPath().toString())
    assertThat(resolver.resolve(diagram.toUri().toString())).isEqualTo(diagram.toRealPath().toString())
  }

  @Test
  fun scrollSyncMatchesRewrittenBlocksAndAccountsForContentTopOffset() = runTest {
    val scrollState = ScrollState(0)
    val synchronizer = checkNotNull(ScrollingSynchronizer.create(scrollState))
    val processor = MarkdownProcessor(markdownMode = MarkdownMode.EditorPreview(SpanTaggingScrollingSynchronizer()))
    val linkRewriter = MarkdownLinkRewriter(fileIconResolver = { null }, extensionProviders = { emptyList() })

    val markdown =
      """
      # Title

      Formula ${'$'}x^2 + y^2 = z^2${'$'} with [file](src/Main.kt).

      Bottom paragraph.
      """
        .trimIndent()

    val parsed = processor.processMarkdownDocument(markdown)
    val rewritten = MarkdownMathRewriter.rewrite(linkRewriter.rewrite(ProcessedMarkdown(parsed)))
    synchronizer.registerLocatableBlocks(rewritten.blocks)

    // Simulate a 40px top offset (e.g. Find bar + padding) and a rewritten paragraph positioned at y = 240px.
    val rewrittenParagraph = rewritten.blocks[1] as ScrollingSynchronizer.LocatableMarkdownBlock
    synchronizer.acceptContentPosition(fakeCoordinatesAtY(40f))
    synchronizer.acceptGlobalPosition(rewrittenParagraph, fakeCoordinatesAtY(240f))

    val immediateClock =
      object : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(0L)
      }
    withContext(immediateClock) { synchronizer.scrollToLine(rewrittenParagraph.lines.first, snap()) }
    assertThat(scrollState.value).isEqualTo(200)

    // Subsequent edit below the rewritten paragraph must keep the earlier block's recorded position intact.
    val editedMarkdown = markdown.replace("Bottom paragraph.", "Updated bottom paragraph.")
    val reparsed = processor.processMarkdownDocument(editedMarkdown)
    val reRewritten = MarkdownMathRewriter.rewrite(linkRewriter.rewrite(ProcessedMarkdown(reparsed)))
    synchronizer.registerLocatableBlocks(reRewritten.blocks)

    scrollState.scrollTo(0)
    withContext(immediateClock) { synchronizer.scrollToLine(rewrittenParagraph.lines.first, snap()) }
    assertThat(scrollState.value).isEqualTo(200)
  }

  private fun fakeCoordinatesAtY(y: Float): LayoutCoordinates =
    object : LayoutCoordinates {
      override val size: IntSize = IntSize(100, 20)
      override val providedAlignmentLines: Set<AlignmentLine> = emptySet()
      override val parentLayoutCoordinates: LayoutCoordinates? = null
      override val parentCoordinates: LayoutCoordinates? = null
      override val isAttached: Boolean = true

      override fun windowToLocal(relativeToWindow: Offset): Offset = relativeToWindow - Offset(0f, y)

      override fun localToWindow(relativeToLocal: Offset): Offset = relativeToLocal + Offset(0f, y)

      override fun localToRoot(relativeToLocal: Offset): Offset = relativeToLocal + Offset(0f, y)

      override fun localPositionOf(sourceCoordinates: LayoutCoordinates, relativeToSource: Offset): Offset = Offset.Zero

      override fun localBoundingBoxOf(sourceCoordinates: LayoutCoordinates, clipBounds: Boolean): Rect = Rect.Zero

      override fun get(alignmentLine: AlignmentLine): Int = AlignmentLine.Unspecified
    }
}
