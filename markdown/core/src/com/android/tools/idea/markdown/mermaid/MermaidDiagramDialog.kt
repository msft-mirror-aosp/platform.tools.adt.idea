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
package com.android.tools.idea.markdown.mermaid

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.tools.adtui.compose.IntUiPaletteDefaults
import com.android.tools.adtui.compose.LocalIsInUiTest
import com.android.tools.adtui.compose.StudioComposePanel
import com.android.tools.idea.markdown.ui.CodeBlock
import com.intellij.ide.DataManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.EdtInvocationManager
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Point
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.border.Border
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.LocalComponent
import org.jetbrains.jewel.foundation.code.highlighting.CodeHighlighter
import org.jetbrains.jewel.foundation.code.highlighting.LocalCodeHighlighter
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.HorizontallyScrollableContainer
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Label of the action that copies the rendered diagram bitmap to the clipboard. */
const val COPY_MERMAID_IMAGE_LABEL = "Copy Image"

/** Confirmation label briefly shown after [COPY_MERMAID_IMAGE_LABEL] succeeds. */
const val COPIED_MERMAID_IMAGE_LABEL = "Copied!"

/** Test tag of the root container in [ExpandedMermaidDiagramContent]. */
const val EXPANDED_MERMAID_DIALOG_TEST_TAG = "ExpandedMermaidDialog"

/** Rasterize expanded diagrams at 2x screen density (up to [MermaidRasterizer.MAX_PIXELS]) so zooming in stays crisp. */
internal const val EXPANDED_RASTER_SCALE_MULTIPLIER = 2f

private val COPIED_CONFIRMATION_DURATION = 1500.milliseconds
private const val DIMENSION_SERVICE_KEY = "com.android.tools.idea.markdown.mermaid.MermaidDiagramDialog"
private const val WINDOW_SIZE_FRACTION = 0.8f
private const val MIN_DIALOG_WIDTH = 720
private const val MIN_DIALOG_HEIGHT = 520

/** Opens an expanded, resizable view of a Mermaid diagram. */
fun interface MermaidDiagramExpander {
  fun expand(code: String, initialResult: MermaidRenderResult.Success?, initialIsDark: Boolean)
}

/**
 * Optional override for how "Expand diagram" opens a Mermaid diagram (for example in headless UI tests). When null, a non-modal
 * [MermaidDiagramDialog] is opened over the enclosing IDE window.
 */
val LocalMermaidDiagramExpander = staticCompositionLocalOf<MermaidDiagramExpander?> { null }

/**
 * Returns an `onExpand` callback for a rendered Mermaid block, or null when Mermaid rendering or [enabled] is off.
 *
 * Re-clicking Expand while the block's dialog is still open brings that window to the front, and changes to [code] (such as live edits in
 * the Markdown editor) update the open dialog in place.
 */
@OptIn(ExperimentalJewelApi::class)
@Suppress("UnstableApiUsage")
@Composable
fun rememberMermaidDiagramExpander(
  code: String,
  isDark: Boolean = JewelTheme.isDark,
  enabled: Boolean = true,
): ((MermaidRenderResult.Success) -> Unit)? {
  val renderer = LocalMermaidRenderer.current ?: return null
  if (!enabled) return null
  val codeHighlighter = LocalCodeHighlighter.current
  val customExpander = LocalMermaidDiagramExpander.current
  val parentComponent = if ((customExpander != null) || LocalIsInUiTest.current) null else LocalComponent.current
  var openDialog by remember { mutableStateOf<MermaidDiagramDialog?>(null) }
  SideEffect { openDialog?.takeIf { !it.isDisposed }?.updateCode(code) }
  // Read when Expand is clicked rather than keyed on, so the callback (and the diagram modifiers built from it) stays the same while
  // the source is streamed in.
  val currentCode by rememberUpdatedState(code)
  val currentIsDark by rememberUpdatedState(isDark)

  return remember(renderer, codeHighlighter, customExpander, parentComponent) {
    { result ->
      val code = currentCode
      val isDark = currentIsDark
      if (customExpander != null) {
        customExpander.expand(code, result, isDark)
      } else if (parentComponent != null) {
        val project = DataManager.getInstanceIfCreated()?.getDataContext(parentComponent)?.let(CommonDataKeys.PROJECT::getData)
        if (project == null || !project.isDisposed) {
          val existing = openDialog?.takeIf { it.isShowing } ?: MermaidDiagramDialog.findShowing(parentComponent, code)
          if (existing != null && !existing.isDisposed) {
            if (existing !== openDialog && Disposer.tryRegister(existing.disposable) { if (openDialog === existing) openDialog = null }) {
              openDialog = existing
            }
            if (!existing.isDisposed) {
              existing.updateCode(code)
              existing.window?.toFront()
            }
          } else {
            // Expanded diagrams get their own caches: their 2x-density, window-width renders never match the chat's requests, and could
            // otherwise evict most of the chat's diagrams from the shared image cache.
            val dialog = MermaidDiagramDialog(project, parentComponent, DefaultMermaidRenderer(), codeHighlighter, code, result, isDark)
            if (!dialog.isDisposed && Disposer.tryRegister(dialog.disposable) { if (openDialog === dialog) openDialog = null }) {
              openDialog = dialog
              dialog.show()
            }
          }
        }
      }
    }
  }
}

/** Project-scoped parent [Disposable] for open [MermaidDiagramDialog]s, disposed on both project close and dynamic plugin unload. */
@Service(Service.Level.PROJECT) internal class MermaidDiagramDialogProjectScope : Disposable.Default

/**
 * Binds a modeless dialog's lifetime (`[dialogDisposable]`) to an enclosing `[parentDisposable]`, invoking `[onParentDisposed]` if the
 * parent is disposed while the dialog is still open, and unregistering the child listener when the dialog closes first so closed dialogs do
 * not accumulate under a long-lived project.
 */
internal fun bindDialogToParentDisposable(
  parentDisposable: Disposable,
  dialogDisposable: Disposable,
  onParentDisposed: () -> Unit,
): Boolean {
  val closedEarly = AtomicBoolean(false)
  val child = Disposable {
    if (!closedEarly.get()) {
      onParentDisposed()
    }
  }
  if (!Disposer.tryRegister(parentDisposable, child)) {
    onParentDisposed()
    return false
  }
  if (
    !Disposer.tryRegister(dialogDisposable) {
      closedEarly.set(true)
      Disposer.dispose(child)
    }
  ) {
    closedEarly.set(true)
    Disposer.dispose(child)
  }
  return true
}

/**
 * Binds [dialogDisposable] to [project]'s [MermaidDiagramDialogProjectScope], invoking [onClose] immediately (and returning `false`) if
 * [project] is already disposed, its plugin classloader is unloading (`serviceOrNull` returns `null`), or lookup throws (before
 * rethrowing).
 */
internal fun bindDialogToProject(
  project: Project?,
  dialogDisposable: Disposable,
  onClose: () -> Unit,
): Boolean {
  if (project == null) return true
  val projectScope =
    if (project.isDisposed) {
      null
    } else {
      try {
        project.serviceOrNull<MermaidDiagramDialogProjectScope>()
      } catch (t: Throwable) {
        onClose()
        throw t
      }
    }
  if (projectScope == null) {
    onClose()
    return false
  }
  return bindDialogToParentDisposable(projectScope, dialogDisposable, onClose)
}

/** Non-modal, resizable window showing a Mermaid diagram laid out for the full dialog width with interactive pan and zoom. */
@OptIn(ExperimentalJewelApi::class)
@Suppress("UnstableApiUsage")
internal class MermaidDiagramDialog(
  project: Project?,
  parentComponent: Component,
  private val renderer: MermaidRenderer,
  private val codeHighlighter: CodeHighlighter,
  initialCode: String,
  private val initialResult: MermaidRenderResult.Success?,
  private val initialIsDark: Boolean,
) :
  DialogWrapper(
    // Ignored by DialogWrapper when a parent component is given; the dialog is bound to the project's lifetime in init instead.
    /* project = */ null,
    parentComponent,
    /* canBeParent = */ false,
    IdeModalityType.MODELESS,
    /* createSouth = */ false,
  ) {
  private val ownerWindow = SwingUtilities.getWindowAncestor(parentComponent)
  private var currentCode by mutableStateOf(initialCode)
  private var myPreferredSize: Dimension = JBUI.size(960, 680)
  private lateinit var composePanel: JComponent

  init {
    title = "Mermaid Diagram"
    isModal = false
    isResizable = true
    configureInitialBounds()
    init()
    val selfRef = WeakReference(this)
    showingDialogs.add(selfRef)
    Disposer.register(disposable) { showingDialogs.remove(selfRef) }
    ownerWindow?.let { window ->
      val listener =
        object : WindowAdapter() {
          override fun windowClosed(e: WindowEvent?) {
            if (!isDisposed) close(CANCEL_EXIT_CODE)
          }
        }
      window.addWindowListener(listener)
      Disposer.register(disposable) { window.removeWindowListener(listener) }
    }
    bindDialogToProject(project, disposable) {
      showingDialogs.remove(selfRef)
      EdtInvocationManager.invokeLaterIfNeeded {
        if (!isDisposed) close(CANCEL_EXIT_CODE)
      }
    }
  }

  fun updateCode(newCode: String) {
    currentCode = newCode
  }

  private fun configureInitialBounds() {
    val ownerBounds = ownerWindow?.bounds ?: return
    val width = (ownerBounds.width * WINDOW_SIZE_FRACTION).toInt().coerceAtLeast(MIN_DIALOG_WIDTH).coerceAtMost(ownerBounds.width)
    val height = (ownerBounds.height * WINDOW_SIZE_FRACTION).toInt().coerceAtLeast(MIN_DIALOG_HEIGHT).coerceAtMost(ownerBounds.height)
    val location = Point(ownerBounds.x + ((ownerBounds.width - width) / 2), ownerBounds.y + ((ownerBounds.height - height) / 2))
    setInitialLocationCallback { location }
    myPreferredSize = Dimension(width, height)
  }

  override fun createContentPaneBorder(): Border? = null

  override fun createActions(): Array<Action> = emptyArray()

  override fun createSouthPanel(): JComponent? = null

  override fun getDimensionServiceKey(): String = DIMENSION_SERVICE_KEY

  override fun getPreferredFocusedComponent(): JComponent = composePanel

  override fun createCenterPanel(): JComponent {
    composePanel = StudioComposePanel {
      CompositionLocalProvider(
        LocalMermaidRenderer provides renderer,
        LocalCodeHighlighter provides codeHighlighter,
      ) {
        ExpandedMermaidDiagramContent(
          code = currentCode,
          initialResult = initialResult,
          initialIsDark = initialIsDark,
          onClose = { close(CANCEL_EXIT_CODE) },
        )
      }
    }
    return JPanel(BorderLayout()).apply {
      add(composePanel, BorderLayout.CENTER)
      preferredSize = myPreferredSize
    }
  }

  companion object {
    private val showingDialogs = CopyOnWriteArrayList<WeakReference<MermaidDiagramDialog>>()

    /**
     * Finds an already-showing dialog for [code] in the same IDE window as [parentComponent] (for example, after a chat message scrolled
     * out of a lazy list and re-entered composition).
     */
    fun findShowing(parentComponent: Component, code: String): MermaidDiagramDialog? {
      val owner = SwingUtilities.getWindowAncestor(parentComponent)
      var match: MermaidDiagramDialog? = null
      for (ref in showingDialogs) {
        val dialog = ref.get()
        if (dialog == null) {
          showingDialogs.remove(ref)
        } else if (match == null && dialog.isShowing && dialog.ownerWindow === owner && dialog.currentCode == code) {
          match = dialog
        }
      }
      return match
    }
  }
}

/**
 * Full-bleed expanded Mermaid viewer with a header toolbar (Copy Image, View Source / Show Diagram, Open in Mermaid Live, Copy code) and an
 * unconstrained zoomable diagram canvas re-laid-out to the dialog's width.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ExpandedMermaidDiagramContent(
  code: String,
  modifier: Modifier = Modifier,
  initialResult: MermaidRenderResult.Success? = null,
  initialIsDark: Boolean = JewelTheme.isDark,
  onCopyImage: suspend (ImageBitmap, Color) -> Unit = ::copyDiagramImageToClipboard,
  onCopyCode: (String) -> Unit = ::copyCodeToClipboard,
  onClose: () -> Unit = {},
) {
  val isDark = JewelTheme.isDark
  val backgroundColor = if (isDark) Color(IntUiPaletteDefaults.Dark.Gray1) else Color(IntUiPaletteDefaults.Light.Gray14)
  val borderColor = if (isDark) Color(IntUiPaletteDefaults.Dark.Gray5) else Color(IntUiPaletteDefaults.Light.Gray9)
  val diagramPadding = PaddingValues(16.dp)

  var showSource by remember { mutableStateOf(false) }
  val copyScope = rememberCoroutineScope()
  var copyImageJob by remember { mutableStateOf<Job?>(null) }
  var copyImageCount by remember { mutableIntStateOf(0) }
  var showCopiedConfirmation by remember { mutableStateOf(false) }
  LaunchedEffect(copyImageCount) {
    if (copyImageCount > 0) {
      showCopiedConfirmation = true
      delay(COPIED_CONFIRMATION_DURATION)
      showCopiedConfirmation = false
    }
  }

  val rootFocusRequester = remember { FocusRequester() }
  val diagramFocusRequester = remember { FocusRequester() }

  MermaidDiagramWidthBox(
    measure = hasMermaidRenderer(),
    diagramPadding = diagramPadding,
    modifier =
      modifier
        .fillMaxSize()
        .background(backgroundColor)
        .testTag(EXPANDED_MERMAID_DIALOG_TEST_TAG)
        .onKeyEvent { event ->
          // When zoomed in, MermaidDiagramImage consumes Escape to reset zoom first; a second Escape reaches here and closes the dialog.
          if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
            onClose()
            true
          } else {
            false
          }
        }
        .focusRequester(rootFocusRequester)
        .focusable(),
  ) { availableWidth ->
    val diagram =
      rememberMermaidDiagram(
        code = code,
        background = backgroundColor,
        maxWidth = availableWidth,
        rasterScaleMultiplier = EXPANDED_RASTER_SCALE_MULTIPLIER,
        settleFirstRender = false,
      )
    val shownResult =
      when (diagram) {
        is MermaidDiagramState.Rendered -> diagram.result
        MermaidDiagramState.Pending -> initialResult?.takeIf { isDark == initialIsDark }
        is MermaidDiagramState.Failed,
        null -> null
      }
    val showingDiagram = !showSource && shownResult != null
    LaunchedEffect(showingDiagram) {
      if (!showingDiagram) {
        rootFocusRequester.requestFocus()
      }
    }

    Column(Modifier.fillMaxSize()) {
      DisableSelection {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val title = shownResult?.diagramType?.let { "mermaid ($it)" } ?: "mermaid"
          Text(text = title, style = JewelTheme.defaultTextStyle, fontWeight = FontWeight.Bold)
          Spacer(Modifier.weight(1f))

          Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            if (!showSource && shownResult != null) {
              val imageToCopy = shownResult.image
              Link(
                text = if (showCopiedConfirmation) COPIED_MERMAID_IMAGE_LABEL else COPY_MERMAID_IMAGE_LABEL,
                onClick = {
                  diagramFocusRequester.requestFocus()
                  copyImageJob?.cancel()
                  copyImageJob = copyScope.launch {
                    try {
                      onCopyImage(imageToCopy, backgroundColor)
                      copyImageCount++
                    } catch (e: Exception) {
                      if (e is CancellationException || e is ControlFlowException) throw e
                      logger<MermaidDiagramDialog>().warn("Failed to copy Mermaid diagram image to clipboard", e)
                    }
                  }
                },
              )
            }
            if (shownResult != null) {
              MermaidSourceToggle(showSource = showSource, onToggle = { showSource = !showSource })
            }
            MermaidDiagramLink(code, label = OPEN_IN_MERMAID_LIVE_LABEL)
            IconActionButton(
              key = AllIconsKeys.Actions.Copy,
              contentDescription = "Copy code",
              onClick = {
                onCopyCode(code)
                if (showingDiagram) diagramFocusRequester.requestFocus()
              },
              tooltip = { Text("Copy code") },
            )
          }
        }
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth(), color = borderColor)
      }

      if (!showSource && shownResult != null) {
        DisableSelection {
          MermaidDiagramImage(
            result = shownResult,
            modifier = Modifier.fillMaxSize().padding(diagramPadding),
            maxDiagramHeight = Dp.Unspecified,
            alwaysShowZoomControls = true,
            centerVertically = true,
            focusRequester = diagramFocusRequester,
            requestInitialFocus = true,
          )
        }
      } else {
        Column(Modifier.fillMaxSize()) {
          val verticalScrollState = rememberScrollState()
          VerticallyScrollableContainer(scrollState = verticalScrollState, modifier = Modifier.weight(1f).fillMaxWidth()) {
            HorizontallyScrollableContainer(Modifier.fillMaxWidth()) {
              SelectionContainer {
                Box(Modifier.padding(diagramPadding)) { CodeBlock(code, "mermaid") }
              }
            }
          }
          val status =
            when (diagram) {
              MermaidDiagramState.Pending -> "Rendering diagram\u2026"
              is MermaidDiagramState.Failed -> "Couldn't render diagram: ${diagram.message}"
              is MermaidDiagramState.Rendered,
              null -> null
            }
          if (status != null) {
            DisableSelection {
              Text(
                text = status,
                fontSize = 11.sp,
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp).testTag(MERMAID_STATUS_TEST_TAG),
              )
            }
          }
        }
      }
    }
  }
}

fun copyCodeToClipboard(code: String) {
  setClipboardContents(StringSelection(code))
}

private suspend fun copyDiagramImageToClipboard(image: ImageBitmap, background: Color) {
  val backgroundRgb = background.copy(alpha = 1f).toArgb()
  val opaqueImage = withContext(Dispatchers.Default) { MermaidRasterizer.toOpaqueImage(image, backgroundRgb) }
  setClipboardContents(BufferedImageTransferable(opaqueImage))
}

private fun setClipboardContents(transferable: Transferable) {
  if (ApplicationManager.getApplication() != null) {
    CopyPasteManager.getInstance().setContents(transferable)
  } else {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(transferable, null)
  }
}

private class BufferedImageTransferable(private val image: BufferedImage) : Transferable {
  override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.imageFlavor)

  override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = DataFlavor.imageFlavor == flavor

  override fun getTransferData(flavor: DataFlavor): Any {
    if (!isDataFlavorSupported(flavor)) throw UnsupportedFlavorException(flavor)
    return image
  }
}
