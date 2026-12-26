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
@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalJewelApi::class, FlowPreview::class)
@file:Suppress("UnstableApiUsage")

package com.android.tools.idea.markdown.preview

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import com.android.tools.adtui.compose.StudioComposePanel
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.markdown.extensions.StudioMarkdownExtensionProvider
import com.android.tools.idea.markdown.extensions.StudioMarkdownLinkIconProvider
import com.android.tools.idea.markdown.icons.webFavicons
import com.android.tools.idea.markdown.mermaid.mermaidRendering
import com.android.tools.idea.markdown.navigation.StudioMarkdownLinkNavigator
import com.android.tools.idea.markdown.navigation.StudioMarkdownNavigationService
import com.android.tools.idea.markdown.rewriters.HtmlCommentFilterExtension
import com.android.tools.idea.markdown.rewriters.MarkdownLinkRewriter
import com.android.tools.idea.markdown.rewriters.MarkdownMathRewriter
import com.android.tools.idea.markdown.rewriters.ProcessedMarkdown
import com.android.tools.idea.markdown.ui.LocalSearchHighlightState
import com.android.tools.idea.markdown.ui.MarkdownSearchBar
import com.android.tools.idea.markdown.ui.SearchColors
import com.android.tools.idea.markdown.ui.SearchHighlightState
import com.android.tools.idea.markdown.ui.StudioMarkdownBlockRenderer
import com.android.tools.idea.markdown.ui.StudioMarkdownStyling
import com.android.tools.idea.markdown.ui.buildSearchHighlightRegex
import com.android.tools.idea.markdown.ui.computeSearchMatchIndex
import com.android.tools.idea.markdown.ui.extractInlineText
import com.intellij.ide.DataManager
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ShadowAction
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.UserDataHolder
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.ui.UIUtil
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.IdentityHashMap
import javax.swing.JComponent
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanel
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanelEx
import org.intellij.plugins.markdown.ui.preview.MarkdownUpdateHandler
import org.intellij.plugins.markdown.ui.preview.MarkdownUpdateHandler.PreviewRequest
import org.intellij.plugins.markdown.ui.preview.PreviewStyleScheme
import org.intellij.plugins.markdown.ui.preview.accessor.MarkdownLinkOpener
import org.intellij.plugins.markdown.ui.preview.accessor.MarkdownSourceLinkNavigator
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jewel.bridge.code.highlighting.CodeHighlighterFactory
import org.jetbrains.jewel.bridge.toComposeColor
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.code.highlighting.NoOpCodeHighlighter
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.markdown.bridge.ProvideMarkdownStyling
import org.jetbrains.jewel.intui.markdown.bridge.styling.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.extensions.github.alerts.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.extensions.github.tables.create
import org.jetbrains.jewel.markdown.Markdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.MarkdownMode
import org.jetbrains.jewel.markdown.WithChildBlocks
import org.jetbrains.jewel.markdown.extensions.autolink.AutolinkProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.alerts.AlertStyling
import org.jetbrains.jewel.markdown.extensions.github.alerts.GitHubAlert
import org.jetbrains.jewel.markdown.extensions.github.alerts.GitHubAlertProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.alerts.GitHubAlertRendererExtension
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughRendererExtension
import org.jetbrains.jewel.markdown.extensions.github.tables.GfmTableStyling
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableRendererExtension
import org.jetbrains.jewel.markdown.extensions.images.Coil3ImageRendererExtension
import org.jetbrains.jewel.markdown.processing.MarkdownProcessor
import org.jetbrains.jewel.markdown.rawMarkdown
import org.jetbrains.jewel.markdown.rendering.ImageSourceResolver
import org.jetbrains.jewel.markdown.rendering.InlineMarkdownRenderer
import org.jetbrains.jewel.markdown.rendering.LocalMarkdownImageSourceResolver
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import org.jetbrains.jewel.markdown.rendering.create
import org.jetbrains.jewel.markdown.scrolling.ScrollSyncMarkdownBlockRenderer
import org.jetbrains.jewel.markdown.scrolling.ScrollingSynchronizer

/**
 * Android Studio's Compose-based [MarkdownHtmlPanelEx] hosted inside `MarkdownEditorWithPreview`.
 *
 * When [StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW] is enabled, renders Markdown with Mermaid diagrams (Pele), math symbolification, link
 * icons & web favicons, rich IDE link navigation, task-list checkboxes, copy-code buttons, HTML comment filtering, Coil3 local/remote
 * images, in-preview Find (`Cmd/Ctrl+F`), and plugin-contributed Jewel extensions. When disabled, falls back to stock Jewel Markdown
 * matching JetBrains' `MarkdownComposePanel`.
 */
internal class StudioMarkdownComposePanel(
  private val project: Project? = null,
  private val virtualFile: VirtualFile? = null,
  private val updateHandler: MarkdownUpdateHandler = MarkdownUpdateHandler.Debounced(),
) : MarkdownHtmlPanelEx, UserDataHolder by UserDataHolderBase() {

  private enum class SearchCommand {
    OPEN,
    NEXT,
    PREVIOUS,
  }

  private val scrollToLineFlow = MutableSharedFlow<Int>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private val styleReloadCounter = MutableStateFlow(0)
  private val searchCommands = MutableSharedFlow<SearchCommand>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  @Volatile private var lastHtml: String? = null
  @Volatile private var isSearchOpen = false
  // Fallback scope used only when no Project is supplied; normal IDE previews launch link navigation on
  // StudioMarkdownNavigationService so switching tabs (which detaches ComposePanel) never cancels navigation.
  private val fallbackNavigationScopeDelegate = lazy { CoroutineScope(SupervisorJob() + Dispatchers.EDT) }

  private val panelComponent by lazy {
    StudioComposePanel("StudioMarkdownPreview") {
        if (StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW.get()) {
          EnhancedMarkdownPanel()
        } else {
          FallbackMarkdownPanel()
        }
      }
      .also { panel ->
        // Keep unconsumed mouse-wheel events (e.g. overscrolling at the top or bottom of the preview) from
        // redispatching to parent Swing containers such as the editor tab bar.
        UIUtil.findComponentOfType(panel, ComposePanel::class.java)?.redispatchUnconsumedMouseWheelEvents = false
        registerFindActions(panel)
      }
  }

  private fun registerFindActions(panel: JComponent) {
    if (ApplicationManager.getApplication() == null) return
    val actionManager = ActionManager.getInstance() ?: return

    fun bind(actionId: String, command: SearchCommand, requireSearchOpen: Boolean) {
      val templateAction = actionManager.getAction(actionId) ?: return
      val action =
        object : DumbAwareAction() {
          override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

          override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW.get() && (!requireSearchOpen || isSearchOpen)
          }

          override fun actionPerformed(e: AnActionEvent) {
            if (command == SearchCommand.OPEN) {
              UIUtil.findComponentOfType(panel, ComposePanel::class.java)?.requestFocusInWindow()
            }
            searchCommands.tryEmit(command)
          }
        }
      ShadowAction(action, templateAction, panel, this)
    }

    bind(IdeActions.ACTION_FIND, SearchCommand.OPEN, requireSearchOpen = false)
    bind(IdeActions.ACTION_FIND_NEXT, SearchCommand.NEXT, requireSearchOpen = true)
    bind(IdeActions.ACTION_FIND_PREVIOUS, SearchCommand.PREVIOUS, requireSearchOpen = true)
  }

  @Composable
  private fun EnhancedMarkdownPanel() {
    val styleVersion by styleReloadCounter.collectAsState()
    val themeUuid = JewelTheme.instanceUuid
    val scheme = remember(styleVersion, themeUuid) { PreviewStyleScheme.fromCurrentTheme() }
    val fontSize = (scheme.fontSize / scheme.scale).sp
    val scrollState = rememberScrollState(0)
    val scrollingSynchronizer = remember(scrollState) { ScrollingSynchronizer.create(scrollState) }
    val markdownMode = remember(scrollingSynchronizer) { MarkdownMode.EditorPreview(scrollingSynchronizer) }
    val spanTaggingSynchronizer =
      remember(scrollingSynchronizer) { if (scrollingSynchronizer != null) SpanTaggingScrollingSynchronizer() else null }
    val processorMode = remember(spanTaggingSynchronizer) { MarkdownMode.EditorPreview(spanTaggingSynchronizer) }

    val baseStyling = remember(styleVersion, themeUuid) { MarkdownStyling.create() }
    val markdownStyling =
      StudioMarkdownStyling.create(
        baseStyle = baseStyling,
        fontSize = fontSize,
        onUrlClick = {},
      )

    var latestUpdate by remember { mutableStateOf<PreviewRequest.Update?>(null) }
    LaunchedEffect(updateHandler) {
      updateHandler.requests.collect { current ->
        when (current) {
          is PreviewRequest.Update -> latestUpdate = current
          is PreviewRequest.ReloadWithOffset -> {
            latestUpdate?.content?.let { content -> scrollToLineFlow.emit(charOffsetToLine(content, current.offset)) }
          }
        }
      }
    }
    val effectiveFile = latestUpdate?.document ?: virtualFile

    val extensionsVersionFlow = remember { MutableStateFlow(0) }
    val extensionsVersion by extensionsVersionFlow.collectAsState()
    LaunchedEffect(Unit) {
      val extensionArea = ApplicationManager.getApplication()?.extensionArea ?: return@LaunchedEffect
      val onExtensionsChanged = Runnable { extensionsVersionFlow.update { it + 1 } }
      var registered = false
      if (extensionArea.hasExtensionPoint(StudioMarkdownExtensionProvider.EP_NAME)) {
        StudioMarkdownExtensionProvider.EP_NAME.addChangeListener(this, onExtensionsChanged)
        registered = true
      }
      if (extensionArea.hasExtensionPoint(StudioMarkdownLinkIconProvider.EP_NAME)) {
        StudioMarkdownLinkIconProvider.EP_NAME.addChangeListener(this, onExtensionsChanged)
        registered = true
      }
      if (registered) {
        awaitCancellation()
      }
    }

    val pluginProviders =
      remember(extensionsVersion) {
        if (ApplicationManager.getApplication() != null) {
          StudioMarkdownExtensionProvider.EP_NAME.extensionsIfPointIsRegistered
        } else {
          emptyList()
        }
      }

    val processor =
      remember(processorMode, project, effectiveFile, pluginProviders) {
        val extraProcessorExtensions = pluginProviders.flatMap { provider ->
          safeExtensionCall("getProcessorExtensions") { provider.getProcessorExtensions(project, effectiveFile) }
        }
        MarkdownProcessor(
          extensions =
            listOf(
              GitHubAlertProcessorExtension,
              GitHubTableProcessorExtension,
              GitHubStrikethroughProcessorExtension(),
              HtmlCommentFilterExtension,
              AutolinkProcessorExtension,
            ) + extraProcessorExtensions,
          markdownMode = processorMode,
          parseEmbeddedHtml = true,
        )
      }

    val tableRenderer = remember(markdownStyling, themeUuid) { GitHubTableRendererExtension(GfmTableStyling.create(), markdownStyling) }
    val alertRenderer = remember(markdownStyling, themeUuid) { GitHubAlertRendererExtension(AlertStyling.create(), markdownStyling) }
    val isProjectTrusted = rememberIsProjectTrusted(project)
    val coilContext = LocalPlatformContext.current
    val imageRendererExtension = remember(coilContext) { sharedImageRendererExtension(coilContext) }
    val imageSourceResolver =
      remember(project, effectiveFile, isProjectTrusted) { createImageSourceResolver(project, effectiveFile, isProjectTrusted) }
    val renderingExtensions =
      remember(markdownStyling, tableRenderer, alertRenderer, imageRendererExtension, project, effectiveFile, pluginProviders) {
        val extraRenderers = pluginProviders.flatMap { provider ->
          safeExtensionCall("getRendererExtensions") { provider.getRendererExtensions(project, effectiveFile, markdownStyling) }
        }
        listOf(tableRenderer, alertRenderer, GitHubStrikethroughRendererExtension, imageRendererExtension) + extraRenderers
      }

    var processed by remember { mutableStateOf(ProcessedMarkdown(emptyList())) }
    var processedUpdate by remember { mutableStateOf<PreviewRequest.Update?>(null) }
    var lastParsedKey by remember { mutableStateOf<Triple<String, MarkdownProcessor, MarkdownLinkRewriter>?>(null) }
    var appliedInitialScroll by remember(effectiveFile) { mutableStateOf(false) }
    val linkRewriter = remember(effectiveFile, extensionsVersion) { MarkdownLinkRewriter(sourceFile = effectiveFile) }
    // MarkdownProcessor in EditorPreview mode is not thread-safe, and linkRewriter checks relative files on disk.
    val parseDispatcher = remember { Dispatchers.IO.limitedParallelism(1) }

    LaunchedEffect(latestUpdate, processor, linkRewriter, scrollingSynchronizer) {
      val update = latestUpdate ?: return@LaunchedEffect
      val parseKey = Triple(update.content, processor, linkRewriter)
      if (parseKey != lastParsedKey) {
        val result =
          withContext(parseDispatcher) {
            ensureActive()
            val blocks = processor.processMarkdownDocument(update.content)
            ensureActive()
            val linked = linkRewriter.rewrite(ProcessedMarkdown(blocks))
            MarkdownMathRewriter.rewrite(linked)
          }
        scrollingSynchronizer?.registerLocatableBlocks(result.blocks)
        processed = result
        lastParsedKey = parseKey
      }
      processedUpdate = update
    }

    LaunchedEffect(processed.blocks.isNotEmpty(), processedUpdate?.initialScrollOffset, effectiveFile) {
      val line = processedUpdate?.initialScrollOffset ?: return@LaunchedEffect
      if (processed.blocks.isNotEmpty() && !appliedInitialScroll) {
        if (line != 0) {
          withFrameNanos {}
          scrollToLineFlow.emit(line)
        }
        appliedInitialScroll = true
      }
    }

    val blockRenderer =
      remember(markdownStyling, renderingExtensions, processed.iconsByDestination) {
        StudioMarkdownBlockRenderer(
          rootStyling = markdownStyling,
          rendererExtensions = renderingExtensions,
          iconsByDestination = processed.iconsByDestination,
        )
      }

    // In-preview Find state.
    val previewFocusRequester = remember { FocusRequester() }
    var isSearchActive by remember { mutableStateOf(false) }
    var wasSearchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var activeMatchIndex by remember { mutableIntStateOf(0) }
    var searchFocusRequestCount by remember { mutableIntStateOf(0) }
    SideEffect { isSearchOpen = isSearchActive }
    DisposableEffect(Unit) { onDispose { isSearchOpen = false } }
    LaunchedEffect(isSearchActive) {
      if (wasSearchActive && !isSearchActive) {
        previewFocusRequester.requestFocus()
      }
      wasSearchActive = isSearchActive
    }

    val highlightRegex =
      remember(isSearchActive, searchQuery) {
        if (isSearchActive) buildSearchHighlightRegex(searchQuery) else null
      }
    val (blockStartIndices, tableCellStartIndices, totalMatches) =
      remember(processed.blocks, highlightRegex) { computeSearchMatchIndex(processed.blocks, highlightRegex) }
    val (focusedStyle, unfocusedStyle) = SearchColors.rememberSearchHighlightStyles()
    val effectiveActiveIndex = if (totalMatches > 0) activeMatchIndex.coerceIn(0, totalMatches - 1) else null
    val currentTotalMatches by rememberUpdatedState(totalMatches)
    val currentEffectiveActiveIndex by rememberUpdatedState(effectiveActiveIndex)
    LaunchedEffect(searchCommands) {
      searchCommands.collect { command ->
        when (command) {
          SearchCommand.OPEN -> {
            isSearchActive = true
            searchFocusRequestCount++
          }
          SearchCommand.NEXT -> {
            val total = currentTotalMatches
            if (total > 0) {
              val current = currentEffectiveActiveIndex ?: 0
              activeMatchIndex = (current + 1) % total
            }
          }
          SearchCommand.PREVIOUS -> {
            val total = currentTotalMatches
            if (total > 0) {
              val current = currentEffectiveActiveIndex ?: 0
              activeMatchIndex = if (current <= 0) total - 1 else current - 1
            }
          }
        }
      }
    }

    val searchHighlightState =
      remember(highlightRegex, effectiveActiveIndex, blockStartIndices, tableCellStartIndices, totalMatches, focusedStyle, unfocusedStyle) {
        SearchHighlightState(
          highlightRegex = highlightRegex,
          activeMatchIndex = effectiveActiveIndex,
          blockStartIndices = blockStartIndices,
          tableCellStartIndices = tableCellStartIndices,
          totalMatches = totalMatches,
          focusedStyle = focusedStyle,
          unfocusedStyle = unfocusedStyle,
        )
      }

    val currentBlocks by rememberUpdatedState(processed.blocks)
    val onUrlClick: (String) -> Unit =
      remember(project, effectiveFile, scrollingSynchronizer) {
        onClick@{ url ->
          if (project != null && project.isDisposed) return@onClick
          val dataContext = DataManager.getInstance().getDataContext(panelComponent)
          val modality = ModalityState.stateForComponent(panelComponent).asContextElement()
          val navigationScope = project?.service<StudioMarkdownNavigationService>()?.coroutineScope ?: fallbackNavigationScopeDelegate.value
          navigationScope.launch(Dispatchers.EDT + modality) {
            StudioMarkdownLinkNavigator.navigate(
              project = project,
              url = url,
              sourceFile = effectiveFile,
              dataContext = dataContext,
              onAnchorClick = { anchor ->
                val targetLine = findHeadingLineForAnchor(currentBlocks, anchor)
                if (targetLine != null) {
                  scrollToLineFlow.tryEmit(targetLine)
                  true
                } else {
                  false
                }
              },
            )
          }
        }
      }

    val codeHighlighter =
      remember(project) {
        project?.let { CodeHighlighterFactory.getInstance(it).createHighlighter() } ?: NoOpCodeHighlighter
      }
    val webFaviconsEnabled =
      StudioFlags.EDITOR_MARKDOWN_WEB_FAVICONS.get() && ApplicationManager.getApplication()?.isUnitTestMode == false && isProjectTrusted

    ProvideMarkdownStyling(
      markdownMode = markdownMode,
      markdownProcessor = processor,
      markdownStyling = markdownStyling,
      codeHighlighter = codeHighlighter,
      markdownBlockRenderer = blockRenderer,
    ) {
      CompositionLocalProvider(
        mermaidRendering(enabled = true),
        webFavicons(enabled = webFaviconsEnabled),
        LocalSearchHighlightState provides searchHighlightState,
        LocalMarkdownImageSourceResolver provides imageSourceResolver,
      ) {
        Column(
          modifier =
            Modifier.fillMaxSize().background(scheme.backgroundColor.toComposeColor()).onPreviewKeyEvent { event ->
              if (event.type == KeyEventType.KeyDown) {
                if (event.key == Key.F) {
                  val isFindShortcut =
                    if (SystemInfo.isMac) {
                      event.isMetaPressed && !event.isCtrlPressed && !event.isAltPressed && !event.isShiftPressed
                    } else {
                      event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed
                    }
                  if (isFindShortcut) {
                    isSearchActive = true
                    searchFocusRequestCount++
                    return@onPreviewKeyEvent true
                  }
                } else if (event.key == Key.Escape && isSearchActive) {
                  isSearchActive = false
                  searchQuery = ""
                  activeMatchIndex = 0
                  return@onPreviewKeyEvent true
                }
              }
              false
            }
        ) {
          if (isSearchActive) {
            MarkdownSearchBar(
              query = searchQuery,
              onQueryChange = {
                searchQuery = it
                activeMatchIndex = 0
              },
              activeMatchIndex = activeMatchIndex,
              totalMatches = totalMatches,
              focusRequestCount = searchFocusRequestCount,
              onSelectPreviousMatch = {
                if (totalMatches > 0) {
                  val current = effectiveActiveIndex ?: 0
                  activeMatchIndex = if (current <= 0) totalMatches - 1 else current - 1
                }
              },
              onSelectNextMatch = {
                if (totalMatches > 0) {
                  val current = effectiveActiveIndex ?: 0
                  activeMatchIndex = (current + 1) % totalMatches
                }
              },
              onClose = {
                isSearchActive = false
                searchQuery = ""
                activeMatchIndex = 0
              },
            )
          }

          var contentHasFocus by remember { mutableStateOf(false) }
          Box(
            modifier =
              Modifier.weight(1f)
                .fillMaxWidth()
                .onFocusChanged { contentHasFocus = it.hasFocus }
                .focusRequester(previewFocusRequester)
                .focusable()
                .onPointerEvent(PointerEventType.Press, pass = PointerEventPass.Initial) {
                  if (!contentHasFocus) {
                    previewFocusRequester.requestFocus()
                  }
                }
          ) {
            if (processed.blocks.isNotEmpty()) {
              ScrollSyncEffects(scrollingSynchronizer, initialScrollOffset = 0)
              val rawContent = processedUpdate?.content.orEmpty()
              val contentPositionModifier =
                remember(scrollingSynchronizer) {
                  if (scrollingSynchronizer == null) {
                    Modifier
                  } else {
                    Modifier.onGloballyPositioned(scrollingSynchronizer::acceptContentPosition)
                  }
                }
              SelectionContainer(modifier = Modifier.semantics { rawMarkdown = rawContent }) {
                Column(
                  modifier =
                    Modifier.fillMaxWidth()
                      .verticalScroll(scrollState)
                      .padding(horizontal = fontSize.value.dp * 2, vertical = 16.dp)
                      .then(contentPositionModifier)
                ) {
                  key(isProjectTrusted) {
                    blockRenderer.RenderBlocks(
                      blocks = processed.blocks,
                      enabled = true,
                      onUrlClick = onUrlClick,
                      modifier = Modifier.fillMaxWidth(),
                    )
                  }
                }
              }
            }
            VerticalScrollbar(
              modifier = Modifier.align(Alignment.CenterEnd),
              adapter = rememberScrollbarAdapter(scrollState),
            )
          }
        }
      }
    }
  }

  @Composable
  private fun FallbackMarkdownPanel() {
    val styleVersion by styleReloadCounter.collectAsState()
    val themeUuid = JewelTheme.instanceUuid
    val scheme = remember(styleVersion, themeUuid) { PreviewStyleScheme.fromCurrentTheme() }
    val fontSize = (scheme.fontSize / scheme.scale).sp
    val scrollState = rememberScrollState(0)
    val scrollingSynchronizer = remember(scrollState) { ScrollingSynchronizer.create(scrollState) }
    val markdownStyling = remember(styleVersion, themeUuid) { MarkdownStyling.create() }
    val markdownMode = remember(scrollingSynchronizer) { MarkdownMode.EditorPreview(scrollingSynchronizer) }
    val processor =
      remember(markdownMode) {
        MarkdownProcessor(
          listOf(
            GitHubAlertProcessorExtension,
            GitHubTableProcessorExtension,
            GitHubStrikethroughProcessorExtension(),
            AutolinkProcessorExtension,
          ),
          markdownMode,
          parseEmbeddedHtml = true,
        )
      }
    val tableRenderer = remember(markdownStyling, themeUuid) { GitHubTableRendererExtension(GfmTableStyling.create(), markdownStyling) }
    val alertRenderer = remember(markdownStyling, themeUuid) { GitHubAlertRendererExtension(AlertStyling.create(), markdownStyling) }
    val coilContext = LocalPlatformContext.current
    val imageRendererExtension = remember(coilContext) { sharedImageRendererExtension(coilContext) }
    var latestUpdate by remember { mutableStateOf<PreviewRequest.Update?>(null) }
    LaunchedEffect(updateHandler) {
      updateHandler.requests.collect { current ->
        when (current) {
          is PreviewRequest.Update -> latestUpdate = current
          is PreviewRequest.ReloadWithOffset -> {
            latestUpdate?.content?.let { content -> scrollToLineFlow.emit(charOffsetToLine(content, current.offset)) }
          }
        }
      }
    }
    val isProjectTrusted = rememberIsProjectTrusted(project)
    val effectiveFile = latestUpdate?.document ?: virtualFile
    val imageSourceResolver =
      remember(project, effectiveFile, isProjectTrusted) { createImageSourceResolver(project, effectiveFile, isProjectTrusted) }
    val extensions = listOf(tableRenderer, alertRenderer, GitHubStrikethroughRendererExtension, imageRendererExtension)
    val blockRenderer =
      remember(markdownStyling, extensions) {
        ScrollSyncMarkdownBlockRenderer(markdownStyling, extensions, InlineMarkdownRenderer.create(extensions))
      }

    ProvideMarkdownStyling(
      markdownMode = markdownMode,
      markdownProcessor = processor,
      markdownStyling = markdownStyling,
      codeHighlighter =
        remember(project) {
          project?.let { CodeHighlighterFactory.getInstance(it).createHighlighter() } ?: NoOpCodeHighlighter
        },
      markdownBlockRenderer = blockRenderer,
    ) {
      CompositionLocalProvider(LocalMarkdownImageSourceResolver provides imageSourceResolver) {
        Box(
          modifier = Modifier.fillMaxSize().background(scheme.backgroundColor.toComposeColor()).padding(horizontal = fontSize.value.dp * 2)
        ) {
          latestUpdate?.let { update ->
            ScrollSyncEffects(scrollingSynchronizer, update.initialScrollOffset)
            key(isProjectTrusted) {
              Markdown(
                markdown = update.content,
                modifier = Modifier.fillMaxWidth().verticalScroll(scrollState),
                enabled = true,
                selectable = true,
                onUrlClick = { url ->
                  if (project != null && project.isDisposed) return@Markdown
                  val modality = ModalityState.stateForComponent(panelComponent).asContextElement()
                  val navigationScope =
                    project?.service<StudioMarkdownNavigationService>()?.coroutineScope ?: fallbackNavigationScopeDelegate.value
                  navigationScope.launch(Dispatchers.EDT + modality) {
                    if (project != null && project.isDisposed) return@launch
                    if (readAction { MarkdownSourceLinkNavigator.navigate(project, url, effectiveFile) }) return@launch
                    if (project != null && project.isDisposed) return@launch
                    MarkdownLinkOpener.getInstance().openLink(project, url, effectiveFile)
                  }
                },
                blockRenderer = blockRenderer,
              )
            }
          }
          VerticalScrollbar(
            modifier = Modifier.align(Alignment.CenterEnd),
            adapter = rememberScrollbarAdapter(scrollState),
          )
        }
      }
    }
  }

  @Composable
  private fun ScrollSyncEffects(
    scrollingSynchronizer: ScrollingSynchronizer?,
    initialScrollOffset: Int,
    animationSpec: AnimationSpec<Float> = TweenSpec(easing = LinearEasing),
  ) {
    if (scrollingSynchronizer == null) return
    LaunchedEffect(scrollingSynchronizer) {
      withFrameNanos {}
      scrollToLineFlow.debounce(1.milliseconds).collectLatest { scrollToLine ->
        scrollingSynchronizer.scrollToLine(scrollToLine, animationSpec)
      }
    }
    LaunchedEffect(initialScrollOffset) {
      withFrameNanos {}
      if (initialScrollOffset != 0) {
        scrollToLineFlow.emit(initialScrollOffset)
      }
    }
  }

  override fun setHtml(html: String, initialScrollOffset: Int, document: VirtualFile?) {
    lastHtml = html
    updateHandler.setContent(html, charOffsetToLine(html, initialScrollOffset), document)
  }

  override fun setHtml(html: String, initialScrollOffset: Int, initialScrollLineNumber: Int, document: VirtualFile?) {
    lastHtml = html
    updateHandler.setContent(html, initialScrollLineNumber, document)
  }

  override fun reloadWithOffset(offset: Int) {
    val html = lastHtml
    if (html != null) {
      scrollToLineFlow.tryEmit(charOffsetToLine(html, offset))
    } else {
      updateHandler.reloadWithOffset(offset)
    }
  }

  override fun reloadStyles() {
    styleReloadCounter.value++
  }

  override fun getComponent(): JComponent = panelComponent

  override fun dispose() {
    if (fallbackNavigationScopeDelegate.isInitialized()) {
      fallbackNavigationScopeDelegate.value.cancel()
    }
  }

  @ApiStatus.Experimental override fun getProject(): Project? = project

  @ApiStatus.Experimental override fun getVirtualFile(): VirtualFile? = virtualFile

  override fun addScrollListener(listener: MarkdownHtmlPanel.ScrollListener) {}

  override fun removeScrollListener(listener: MarkdownHtmlPanel.ScrollListener) {}

  override suspend fun scrollTo(editor: Editor, line: Int) {
    scrollToLineFlow.emit(line)
  }

  override fun scrollBy(horizontalUnits: Int, verticalUnits: Int) {}

  private inline fun <T> safeExtensionCall(operation: String, block: () -> List<T>): List<T> =
    try {
      block()
    } catch (e: Exception) {
      if (e is CancellationException || e is ControlFlowException) throw e
      thisLogger().warn("StudioMarkdownExtensionProvider.$operation failed", e)
      emptyList()
    }

  companion object {
    private fun sharedImageRendererExtension(context: PlatformContext): Coil3ImageRendererExtension =
      ApplicationManager.getApplication()?.service<StudioMarkdownImageLoaderService>()?.getImageRendererExtension(context)
        ?: Coil3ImageRendererExtension.withDefaultLoader(context)
  }
}

private const val DEFAULT_IMAGE_MEMORY_CACHE_SIZE: Long = 20 * 1024 * 1024 // 20 MB

/** Application-scoped owner of the shared Coil3 [ImageLoader] so it is shut down on plugin unload or application disposal. */
@Service(Service.Level.APP)
internal class StudioMarkdownImageLoaderService : Disposable {
  private val loaders = IdentityHashMap<PlatformContext, Pair<ImageLoader, Coil3ImageRendererExtension>>()

  @Synchronized
  fun getImageRendererExtension(context: PlatformContext): Coil3ImageRendererExtension {
    loaders[context]?.let {
      return it.second
    }
    val loader =
      ImageLoader.Builder(context).memoryCache { MemoryCache.Builder().maxSizeBytes { DEFAULT_IMAGE_MEMORY_CACHE_SIZE }.build() }.build()
    val extension = Coil3ImageRendererExtension(loader)
    loaders[context] = loader to extension
    return extension
  }

  @Synchronized
  override fun dispose() {
    for ((loader, _) in loaders.values) {
      loader.shutdown()
    }
    loaders.clear()
  }
}

@Composable
private fun rememberIsProjectTrusted(targetProject: Project?): Boolean {
  var trusted by remember(targetProject) { mutableStateOf(targetProject != null && TrustedProjects.isProjectTrusted(targetProject)) }
  DisposableEffect(targetProject) {
    val app = ApplicationManager.getApplication()
    if (targetProject == null || app == null || trusted) {
      onDispose {}
    } else {
      val disposable = Disposer.newDisposable("StudioMarkdownTrustListener")
      val connection = app.messageBus.connect(disposable)
      connection.subscribe(
        TrustedProjectsListener.TOPIC,
        object : TrustedProjectsListener {
          override fun onProjectTrusted(project: Project) {
            if (project === targetProject) {
              trusted = true
            }
          }
        },
      )
      // Re-check after subscribing in case the project became trusted between composition and effect launch.
      if (TrustedProjects.isProjectTrusted(targetProject)) {
        trusted = true
      }
      onDispose { Disposer.dispose(disposable) }
    }
  }
  return trusted
}

/**
 * Builds an [ImageSourceResolver] for Markdown previews. In trusted projects, resolves both local and remote image sources; in untrusted
 * projects, blocks all remote/scheme URIs and absolute paths and restricts relative paths to stay inside the project root.
 */
internal fun createImageSourceResolver(project: Project?, effectiveFile: VirtualFile?, isProjectTrusted: Boolean): ImageSourceResolver {
  val baseDir = effectiveFile?.takeIf { it.isInLocalFileSystem }?.fileSystem?.getNioPath(effectiveFile)?.parent
  if (isProjectTrusted) {
    return if (baseDir != null) ImageSourceResolver.create(baseDir, logResolveFailure = false) else ImageSourceResolver.create()
  }
  val projectRoot =
    project?.basePath?.let {
      try {
        Path.of(it).toAbsolutePath().normalize()
      } catch (_: InvalidPathException) {
        null
      }
    }
  return createUntrustedImageSourceResolver(baseDir, projectRoot)
}

internal fun createUntrustedImageSourceResolver(baseDir: Path?, projectRoot: Path?): ImageSourceResolver {
  if (baseDir == null || projectRoot == null) {
    return object : ImageSourceResolver {
      override fun resolve(rawDestination: String): String? = null
    }
  }
  val normalizedBaseDir = baseDir.toAbsolutePath().normalize()
  val normalizedProjectRoot = projectRoot.toAbsolutePath().normalize()
  return object : ImageSourceResolver {
    private val realProjectRoot: Path? by lazy {
      try {
        normalizedProjectRoot.toRealPath()
      } catch (_: IOException) {
        null
      }
    }

    override fun resolve(rawDestination: String): String? {
      val trustedRoot = realProjectRoot ?: return null
      val trimmed = rawDestination.trim()
      if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("\\\\")) return null
      val candidate =
        if (trimmed.startsWith("file:", ignoreCase = true)) {
          try {
            val uri = URI(trimmed)
            val authority = uri.authority
            if (!uri.scheme.equals("file", ignoreCase = true) || uri.path == null) return null
            if (!authority.isNullOrEmpty() && !authority.equals("localhost", ignoreCase = true)) return null
            val localUri = if (authority.equals("localhost", ignoreCase = true)) URI("file", null, uri.path, null) else uri
            Path.of(localUri).toAbsolutePath().normalize()
          } catch (_: Exception) {
            return null
          }
        } else {
          if (':' in trimmed) return null
          val rawPath =
            try {
              Path.of(trimmed)
            } catch (_: InvalidPathException) {
              return null
            }
          if (rawPath.isAbsolute) return null
          normalizedBaseDir.resolve(rawPath).normalize()
        }
      val realCandidate =
        try {
          candidate.toRealPath()
        } catch (_: IOException) {
          return null
        }
      if (!realCandidate.startsWith(trustedRoot)) return null
      return realCandidate.toString()
    }
  }
}

/** Converts a 0-based character [offset] in [content] to a 0-based line number. */
internal fun charOffsetToLine(content: String, offset: Int): Int {
  val end = offset.coerceIn(0, content.length)
  var lines = 0
  for (i in 0 until end) {
    if (content[i] == '\n') lines++
  }
  return lines
}

/** Finds the 0-based source line of the first heading matching GitHub-style slug [anchor], or `null`. */
internal fun findHeadingLineForAnchor(blocks: List<MarkdownBlock>, anchor: String): Int? {
  val decodedAnchor =
    if ('%' in anchor) {
      try {
        URLDecoder.decode(anchor.replace("+", "%2B"), Charsets.UTF_8)
      } catch (_: IllegalArgumentException) {
        anchor
      }
    } else {
      anchor
    }
  val targetSlug = slugifyHeading(decodedAnchor)
  if (targetSlug.isEmpty()) return null
  val slugCounts = mutableMapOf<String, Int>()
  fun search(list: List<MarkdownBlock>): Int? {
    for (block in list) {
      val locatable = block as? ScrollingSynchronizer.LocatableMarkdownBlock
      val unwrapped = locatable?.originalBlock ?: block
      when (unwrapped) {
        is MarkdownBlock.Heading -> {
          val baseSlug = slugifyHeading(extractInlineText(unwrapped.inlineContent))
          val count = slugCounts.getOrDefault(baseSlug, 0)
          slugCounts[baseSlug] = count + 1
          val effectiveSlug = if (count == 0) baseSlug else "$baseSlug-$count"
          if (effectiveSlug == targetSlug) {
            return locatable?.lines?.first
          }
        }
        is MarkdownBlock.BlockQuote ->
          search(unwrapped.children)?.let {
            return it
          }
        is GitHubAlert ->
          search(unwrapped.content)?.let {
            return it
          }
        is MarkdownBlock.HtmlBlockWithAttributes ->
          search(listOf(unwrapped.mdBlock))?.let {
            return it
          }
        is MarkdownBlock.ListBlock -> {
          for (item in unwrapped.children) {
            search(item.children)?.let {
              return it
            }
          }
        }
        is WithChildBlocks ->
          search(unwrapped.children)?.let {
            return it
          }
        else -> Unit
      }
    }
    return null
  }
  return search(blocks)
}

internal fun slugifyHeading(text: String): String =
  text.trim().lowercase().replace(Regex("""[^\p{L}\p{N}\s-]"""), "").replace(Regex("""[\s-]+"""), "-").trim('-')

/**
 * Lightweight [ScrollingSynchronizer] passed to [MarkdownProcessor] solely so parsed blocks are wrapped in
 * [ScrollingSynchronizer.LocatableMarkdownBlock]s with source line ranges. The real [ScrollingSynchronizer] is updated once via
 * [registerLocatableBlocks] after rewriters finish so its line lookup and block reconciliation use the exact block instances rendered by
 * Compose.
 */
internal class SpanTaggingScrollingSynchronizer : ScrollingSynchronizer() {
  override suspend fun scrollToCoordinate(y: Int, animationSpec: AnimationSpec<Float>) = Unit

  override suspend fun findYCoordinateToScroll(sourceLine: Int): Int = 0

  override fun beforeProcessing() = Unit

  override fun afterProcessing() = Unit

  override fun acceptBlockSpans(block: MarkdownBlock, sourceRange: IntRange): MarkdownBlock =
    block as? LocatableMarkdownBlock ?: LocatableMarkdownBlock(block, sourceRange)

  override fun acceptGlobalPosition(block: MarkdownBlock, coordinates: LayoutCoordinates) = Unit

  override fun acceptTextLayout(block: MarkdownBlock, textLayout: TextLayoutResult) = Unit
}

/**
 * Registers rewritten [ScrollingSynchronizer.LocatableMarkdownBlock]s with this synchronizer in post-order DFS (children before parents,
 * matching [MarkdownProcessor]), so innermost blocks win line lookups and `reconcileBlocks` diffs against the rendered block instances.
 */
internal fun ScrollingSynchronizer.registerLocatableBlocks(blocks: List<MarkdownBlock>) {
  process {
    fun visit(list: List<MarkdownBlock>) {
      for (block in list) {
        val unwrapped = (block as? ScrollingSynchronizer.LocatableMarkdownBlock)?.originalBlock ?: block
        when (unwrapped) {
          is MarkdownBlock.BlockQuote -> visit(unwrapped.children)
          is GitHubAlert -> visit(unwrapped.content)
          is MarkdownBlock.HtmlBlockWithAttributes -> visit(listOf(unwrapped.mdBlock))
          is MarkdownBlock.ListBlock -> {
            for (item in unwrapped.children) {
              visit(item.children)
            }
          }
          is WithChildBlocks -> visit(unwrapped.children)
          else -> Unit
        }
        if (block is ScrollingSynchronizer.LocatableMarkdownBlock) {
          acceptBlockSpans(block, block.lines)
        }
      }
    }
    visit(blocks)
  }
}
