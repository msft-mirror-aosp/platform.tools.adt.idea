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
package com.android.tools.idea.compose.meshgradient

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.android.tools.idea.compose.meshgradient.components.AddColorButton
import com.android.tools.idea.compose.meshgradient.components.ColorSwatch
import com.android.tools.idea.compose.meshgradient.components.DimensionInputField
import com.android.tools.idea.compose.meshgradient.components.FieldErrorText
import com.android.tools.idea.compose.meshgradient.components.LocalAccessibilityAnnouncer
import com.android.tools.idea.compose.meshgradient.components.PALETTE_POPUP_MAX_HEIGHT
import com.android.tools.idea.compose.meshgradient.components.PaletteSwatchGrid
import com.android.tools.idea.compose.meshgradient.components.colorSwatchDescription
import com.android.tools.idea.compose.meshgradient.components.showColorPicker
import com.android.tools.idea.compose.meshgradient.components.toHexString
import com.android.tools.idea.compose.meshgradient.components.tryRequestFocus
import com.android.tools.idea.compose.preview.message
import com.google.common.annotations.VisibleForTesting
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import java.awt.datatransfer.StringSelection
import javax.swing.ScrollPaneConstants
import kotlin.math.ceil
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography
import org.jetbrains.kotlin.idea.KotlinLanguage

/** Delay between the last change to the generated code and the code viewer update, so drags don't re-highlight every frame. */
internal val CODE_UPDATE_DEBOUNCE = 100.milliseconds

/** Duration for which the copy button shows its "Copied" confirmation before reverting. */
@VisibleForTesting internal val COPY_FEEDBACK_DURATION = 1500.milliseconds

private val COPY_BUTTON_ICON_SIZE = 16.dp
private val COPY_BUTTON_ICON_SPACING = 4.dp

/** Maximum width of the popup listing the palette colors that can be applied to a vertex. */
private val VERTEX_COLOR_POPUP_MAX_WIDTH = 200.dp

/**
 * Preferred minimum height reserved for the generated code section when editing a new gradient in the playground. Capped at one third of
 * the available height in short windows (`minOf(MIN_CODE_SECTION_HEIGHT, maxHeight / 3)`).
 */
internal val MIN_CODE_SECTION_HEIGHT = 160.dp

@Composable
internal fun DynamicValuesWarningBanner(text: String) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(6.dp))
        .border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(6.dp))
        .padding(8.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      key = AllIconsKeys.General.Warning,
      iconClass = AllIconsKeys::class.java,
      contentDescription = message("gradient.editor.warning"),
      modifier = Modifier.size(16.dp),
    )
    Text(text)
  }
}

/**
 * Shows the code returned by [generatedCode] in a read-only Kotlin editor with a button to copy it. [generatedCode] is only called outside
 * of composition, so changes to the code don't recompose the caller.
 */
@OptIn(FlowPreview::class)
@Composable
internal fun ColumnScope.GeneratedCodeSection(
  project: Project,
  onViewerCreated: ((GeneratedCodeViewer) -> Unit)? = null,
  renderEditor: Boolean = true,
  generatedCode: () -> String,
) {
  val currentGeneratedCode by rememberUpdatedState(generatedCode)
  val codeViewer =
    if (renderEditor || onViewerCreated != null) {
      remember(project) {
        GeneratedCodeViewer(project, Snapshot.withoutReadObservation { currentGeneratedCode() }).also {
          onViewerCreated?.invoke(it)
        }
      }
    } else {
      null
    }

  if (codeViewer != null) {
    LaunchedEffect(codeViewer) {
      snapshotFlow { currentGeneratedCode() }.debounce(CODE_UPDATE_DEBOUNCE).collect { codeViewer.setText(it) }
    }
  }

  Divider(orientation = Orientation.Horizontal)

  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      message("gradient.editor.code.title"),
      style = JewelTheme.typography.h4TextStyle,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.semantics { heading() },
    )
    CopyCodeButton(currentGeneratedCode)
  }

  if (renderEditor && codeViewer != null) {
    key(codeViewer) { SwingPanel(factory = { codeViewer.editor.component }, modifier = Modifier.fillMaxWidth().weight(1f)) }
  }
}

/** Token for a single click of [CopyCodeButton]; uses reference equality so repeated clicks of identical code restart the timer. */
private class CopyConfirmation(val code: String)

@Composable
private fun CopyCodeButton(generatedCode: () -> String) {
  val currentGeneratedCode by rememberUpdatedState(generatedCode)
  var copyConfirmation by remember { mutableStateOf<CopyConfirmation?>(null) }
  val copied = copyConfirmation != null

  LaunchedEffect(copyConfirmation) {
    val confirmation = copyConfirmation ?: return@LaunchedEffect
    val codeChangeJob = launch {
      snapshotFlow { currentGeneratedCode() }.first { it != confirmation.code }
      if (copyConfirmation === confirmation) {
        copyConfirmation = null
      }
    }
    delay(COPY_FEEDBACK_DURATION)
    codeChangeJob.cancel()
    if (copyConfirmation === confirmation) {
      copyConfirmation = null
    }
  }

  val copyLabel = message("gradient.editor.code.copy")
  val copiedLabel = message("gradient.editor.code.copied")
  val textMeasurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val textStyle = JewelTheme.defaultTextStyle
  val minContentWidth =
    remember(textMeasurer, density, textStyle, copyLabel, copiedLabel) {
      with(density) {
        val copyWidthPx = textMeasurer.measure(copyLabel, style = textStyle, maxLines = 1).size.width
        val copiedWidthPx =
          COPY_BUTTON_ICON_SIZE.roundToPx() +
            COPY_BUTTON_ICON_SPACING.roundToPx() +
            textMeasurer.measure(copiedLabel, style = textStyle, maxLines = 1).size.width
        maxOf(copyWidthPx, copiedWidthPx).toDp()
      }
    }

  OutlinedButton(
    onClick = {
      val code = currentGeneratedCode()
      CopyPasteManager.getInstance().setContents(StringSelection(code))
      copyConfirmation = CopyConfirmation(code)
    },
    modifier = Modifier.semantics { if (copied) liveRegion = LiveRegionMode.Polite },
  ) {
    Box(modifier = Modifier.widthIn(min = minContentWidth), contentAlignment = Alignment.Center) {
      if (copied) {
        Row(
          horizontalArrangement = Arrangement.spacedBy(COPY_BUTTON_ICON_SPACING),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            key = AllIconsKeys.Actions.Checked,
            iconClass = AllIconsKeys::class.java,
            contentDescription = null,
            modifier = Modifier.size(COPY_BUTTON_ICON_SIZE),
          )
          Text(copiedLabel, maxLines = 1)
        }
      } else {
        Text(copyLabel, maxLines = 1)
      }
    }
  }
}

/**
 * Read-only Kotlin editor used to display generated code. The editor is released when this object leaves the composition, when the
 * composition that created it is abandoned, or when [project] is disposed, whichever happens first.
 */
@VisibleForTesting
internal class GeneratedCodeViewer(private val project: Project, initialText: String) : RememberObserver {
  private val disposable = Disposer.newDisposable(project, "Gradient editor generated code viewer")
  private val document = EditorFactory.getInstance().createDocument(initialText)

  val editor: EditorEx

  init {
    try {
      val viewer = EditorFactory.getInstance().createViewer(document, project)
      // Releasing the editor and applying a color scheme require the write-intent lock, which Compose callbacks such as onForgotten and
      // message bus listeners don't necessarily hold. Document changes in setText take the write lock, which also acquires it.
      Disposer.register(disposable) {
        val app = ApplicationManager.getApplication()
        if (app.isDispatchThread) {
          WriteIntentReadAction.run { EditorFactory.getInstance().releaseEditor(viewer) }
        } else {
          app.invokeLater {
            WriteIntentReadAction.run { EditorFactory.getInstance().releaseEditor(viewer) }
          }
        }
      }
      editor =
        (viewer as EditorEx).apply {
          val fileType = KotlinLanguage.INSTANCE.associatedFileType ?: FileTypes.PLAIN_TEXT
          highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(project, fileType)
          scrollPane.horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
          scrollPane.verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
          setBorder(null)
          settings.isCaretRowShown = false
          applyColorsScheme(EditorColorsManager.getInstance().schemeForCurrentUITheme)
        }
      ApplicationManager.getApplication()
        .messageBus
        .connect(disposable)
        .subscribe(
          EditorColorsManager.TOPIC,
          EditorColorsListener { newScheme ->
            if (project.isDisposed || editor.isDisposed) return@EditorColorsListener
            val scheme = newScheme ?: EditorColorsManager.getInstance().schemeForCurrentUITheme
            WriteIntentReadAction.run { editor.applyColorsScheme(scheme) }
          },
        )
    } catch (t: Throwable) {
      Disposer.dispose(disposable)
      throw t
    }
  }

  fun setText(text: String) {
    if (project.isDisposed || editor.isDisposed) return
    val app = ApplicationManager.getApplication()
    val runnable = Runnable {
      if (project.isDisposed || editor.isDisposed) return@Runnable
      if (document.text == text) return@Runnable
      WriteAction.run<Throwable> { document.setText(text) }
    }
    if (app.isDispatchThread) {
      runnable.run()
    } else {
      app.invokeLater(runnable, project.disposed)
    }
  }

  override fun onRemembered() {}

  override fun onForgotten() {
    Disposer.dispose(disposable)
  }

  override fun onAbandoned() {
    Disposer.dispose(disposable)
  }
}

private fun EditorEx.applyColorsScheme(scheme: EditorColorsScheme) {
  colorsScheme = scheme
  setBackgroundColor(scheme.defaultBackground)
  scrollPane.background = scheme.defaultBackground
  scrollPane.viewport.background = scheme.defaultBackground
  component.background = scheme.defaultBackground
  contentComponent.background = scheme.defaultBackground
}

/**
 * Returns a [BringIntoViewSpec] that expands child bring-into-view bounds by [outlineWidth] on each side so keyboard focus auto-scrolling
 * keeps Jewel's outward focus ring inside the scroll viewport.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberFocusOutlineBringIntoViewSpec(outlineWidth: Dp): BringIntoViewSpec {
  val delegate = LocalBringIntoViewSpec.current
  val marginPx = with(LocalDensity.current) { ceil(outlineWidth.toPx()) }
  return remember(delegate, marginPx) {
    object : BringIntoViewSpec {
      override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        delegate.calculateScrollDistance(offset = offset - marginPx, size = size + 2f * marginPx, containerSize = containerSize)
    }
  }
}

@Composable
internal fun MeshGradientEditorScreen(project: Project, state: GradientEditorState, isEditingExisting: Boolean = false) {
  MeshGradientEditorScreen(project = project, state = state, isEditingExisting = isEditingExisting, renderCodeEditor = true)
}

@OptIn(ExperimentalFoundationApi::class)
@VisibleForTesting
@Composable
internal fun MeshGradientEditorScreen(
  project: Project,
  state: GradientEditorState,
  isEditingExisting: Boolean,
  renderCodeEditor: Boolean,
) {
  val currentAnnouncer by rememberUpdatedState(LocalAccessibilityAnnouncer.current)
  val scrollState = rememberScrollState()
  val outlineWidth = JewelTheme.globalMetrics.outlineWidth
  val bringIntoViewSpec = rememberFocusOutlineBringIntoViewSpec(outlineWidth)
  var canvasSize by remember { mutableStateOf(IntSize.Zero) }
  var selectedVertex by remember { mutableStateOf<VertexIndex?>(null) }
  val vertexFocusState = remember { MeshVertexFocusState() }
  var vertexPendingFocusRestore by remember { mutableStateOf<VertexIndex?>(null) }

  LaunchedEffect(selectedVertex, vertexPendingFocusRestore) {
    if (selectedVertex == null) {
      vertexPendingFocusRestore?.let { vertex ->
        vertexPendingFocusRestore = null
        vertexFocusState.requestFocus(vertex)
      }
    }
  }

  BoxWithConstraints(modifier = Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground).padding(12.dp)) {
    val maxControlsHeight = maxHeight - minOf(MIN_CODE_SECTION_HEIGHT, maxHeight / 3)
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoViewSpec) {
        Column(
          modifier =
            (if (isEditingExisting) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().heightIn(max = maxControlsHeight))
              .verticalScroll(scrollState)
              .padding(bottom = outlineWidth),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          if (isEditingExisting && state.hasDynamicOrUnresolvedValues) {
            DynamicValuesWarningBanner(message("gradient.editor.mesh.dynamic.values.warning"))
          }

          // 1. Canvas Preview
          Box(modifier = Modifier.fillMaxWidth().height(220.dp).onGloballyPositioned { canvasSize = it.size }) {
            GradientCanvas(
              meshPoints = state.meshPoints,
              hasBicubicColor = state.hasBicubicColor,
              showPoints = state.showPoints,
              constrainEdgePoints = state.constrainEdgePoints,
              onPointDrag = { row, col, offset -> state.updateMeshPoint(row, col, offset) },
              onPointClick = { row, col -> selectedVertex = VertexIndex(row, col) },
              vertexFocusState = vertexFocusState,
              liveMeshPoints = { state.meshPoints },
            )

            selectedVertex?.let { vertex ->
              VertexColorPopup(
                state = state,
                vertex = vertex,
                canvasSize = canvasSize,
                onDismiss = {
                  selectedVertex = null
                  vertexPendingFocusRestore = vertex
                },
              )
            }
          }

          Divider(orientation = Orientation.Horizontal)

          // 2. Grid Config
          var rowsError by remember { mutableStateOf<String?>(null) }
          var colsError by remember { mutableStateOf<String?>(null) }
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.fillMaxWidth(),
            ) {
              DimensionInputField(
                value = state.rows,
                min = MIN_MESH_DIMENSION,
                max = MAX_MESH_DIMENSION,
                paramName = message("gradient.editor.mesh.rows"),
                onErrorChanged = { rowsError = it },
                onUpdate = {
                  selectedVertex = null
                  vertexPendingFocusRestore = null
                  state.updateRows(it)
                },
                modifier = Modifier.width(100.dp),
              )
              DimensionInputField(
                value = state.cols,
                min = MIN_MESH_DIMENSION,
                max = MAX_MESH_DIMENSION,
                paramName = message("gradient.editor.mesh.cols"),
                onErrorChanged = { colsError = it },
                onUpdate = {
                  selectedVertex = null
                  vertexPendingFocusRestore = null
                  state.updateCols(it)
                },
                modifier = Modifier.width(100.dp),
              )
              Spacer(Modifier.width(8.dp))
              OutlinedButton(
                onClick = {
                  state.distributeMeshPointsEvenly()
                  currentAnnouncer(message("gradient.editor.announcement.mesh.points.reset"))
                },
                enabled = state.showPoints,
              ) {
                Text(message("gradient.editor.mesh.reset.points"))
              }
            }
            FieldErrorText(rowsError?.let { message("gradient.editor.input.invalid.labeled", message("gradient.editor.mesh.rows"), it) })
            FieldErrorText(colsError?.let { message("gradient.editor.input.invalid.labeled", message("gradient.editor.mesh.cols"), it) })
          }

          Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
            CheckboxRow(
              text = message("gradient.editor.mesh.show.points"),
              checked = state.showPoints,
              onCheckedChange = { state.showPoints = it },
            )
            CheckboxRow(
              text = message("gradient.editor.mesh.constrain.edge"),
              checked = state.constrainEdgePoints,
              onCheckedChange = { state.constrainEdgePoints = it },
              enabled = state.showPoints,
            )
          }

          Divider(orientation = Orientation.Horizontal)

          // 3. Color Palette
          Text(
            message("gradient.editor.palette.title"),
            style = JewelTheme.typography.h4TextStyle,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
          )
          ColorPalette(state)
        }
      }

      if (!isEditingExisting) {
        GeneratedCodeSection(project, renderEditor = renderCodeEditor) { state.generatedCode }
      }
    }
  }
}

/**
 * Popup anchored at [vertex] on the canvas that applies one of the palette colors to it. The popup takes the focus, starting on the
 * vertex's current color (or the first color), and is dismissed with Escape.
 */
@Composable
private fun VertexColorPopup(state: GradientEditorState, vertex: VertexIndex, canvasSize: IntSize, onDismiss: () -> Unit) {
  val (row, col) = vertex
  val point = state.meshPoints.getOrNull(row)?.getOrNull(col) ?: return
  val paddingPx = with(LocalDensity.current) { CANVAS_PADDING.roundToPx() }
  val innerWidth = (canvasSize.width - 2 * paddingPx).coerceAtLeast(0)
  val innerHeight = (canvasSize.height - 2 * paddingPx).coerceAtLeast(0)
  val xOffset = (paddingPx + point.position.x * innerWidth).toInt()
  val yOffset = (paddingPx + point.position.y * innerHeight).toInt()
  val applyLabel = message("gradient.editor.mesh.vertex.apply.color")

  Popup(
    alignment = Alignment.TopStart,
    offset = IntOffset(xOffset, yOffset),
    onDismissRequest = onDismiss,
    properties = PopupProperties(focusable = true),
  ) {
    PaletteSwatchGrid(
      palette = state.availableColors,
      selectedColor = point.color,
      onColorSelected = { color ->
        state.updateVertexColor(row, col, color)
        onDismiss()
      },
      onClickLabel = applyLabel,
      modifier =
        Modifier.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
              onDismiss()
              true
            } else {
              false
            }
          }
          .widthIn(max = VERTEX_COLOR_POPUP_MAX_WIDTH)
          .heightIn(max = PALETTE_POPUP_MAX_HEIGHT)
          .clip(RoundedCornerShape(6.dp))
          .background(JewelTheme.globalColors.panelBackground)
          .border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(6.dp))
          .verticalScroll(rememberScrollState())
          .padding(6.dp),
    )
  }
}

private fun paletteColorRemovalAnnouncement(removal: PaletteColorRemoval): String {
  val removedHex = removal.removedColor.toHexString()
  val fallbackHex = removal.fallbackColor.toHexString()
  return when (removal.reassignedVertexCount) {
    0 -> message("gradient.editor.announcement.palette.color.removed", removedHex)
    1 -> message("gradient.editor.announcement.palette.color.removed.single.vertex", removedHex, fallbackHex)
    else ->
      message(
        "gradient.editor.announcement.palette.color.removed.multiple.vertices",
        removedHex,
        removal.reassignedVertexCount,
        fallbackHex,
      )
  }
}

/** The editable color palette, followed by a button to add a color. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorPalette(state: GradientEditorState) {
  val currentAnnouncer by rememberUpdatedState(LocalAccessibilityAnnouncer.current)
  val addColorFocusRequester = remember { FocusRequester() }
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
    modifier = Modifier.fillMaxWidth(),
  ) {
    val canDelete = state.availableColors.size > 1
    state.availableColors.forEachIndexed { index, color ->
      val swatchFocusRequester = remember { FocusRequester() }
      PaletteSwatch(
        color = color,
        onEdit = {
          state.beginPaletteColorEdit(index)?.let { edit ->
            showColorPicker(color, edit::update) {
              edit.finish()
              swatchFocusRequester.tryRequestFocus()
            }
          }
        },
        onDelete =
          if (canDelete) {
            { state.removePaletteColor(color)?.let { currentAnnouncer(paletteColorRemovalAnnouncement(it)) } }
          } else {
            null
          },
        modifier = Modifier.focusRequester(swatchFocusRequester),
      )
    }
    AddColorButton(
      contentDescription = message("gradient.editor.palette.add"),
      onClick = {
        val edit = state.beginNewPaletteColor()
        showColorPicker(Color.White, edit::update) {
          edit.finish()
          addColorFocusRequester.tryRequestFocus()
        }
      },
      modifier = Modifier.focusRequester(addColorFocusRequester),
    )
  }
}

/**
 * A palette entry. Clicking it calls [onEdit]. Unless [onDelete] is null, it can be deleted through its context menu, the Delete or
 * Backspace key while focused, or the accessibility "Delete" action.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaletteSwatch(
  color: Color,
  onEdit: () -> Unit,
  onDelete: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  val deleteLabel = message("gradient.editor.palette.delete")
  val editLabel = message("gradient.editor.palette.edit")
  val description = colorSwatchDescription(color)
  val tooltip =
    if (onDelete != null) {
      message("gradient.editor.palette.swatch.tooltip", color.toHexString())
    } else {
      message("gradient.editor.palette.swatch.tooltip.edit.only", color.toHexString())
    }

  val swatch: @Composable () -> Unit = {
    Tooltip(tooltip = { Text(tooltip) }) {
      ColorSwatch(
        color = color,
        modifier =
          modifier
            .onKeyEvent { event ->
              val isDeleteKey = event.key == Key.Delete || event.key == Key.Backspace
              if (onDelete != null && event.type == KeyEventType.KeyDown && isDeleteKey) {
                onDelete()
                true
              } else {
                false
              }
            }
            .semantics {
              contentDescription = description
              if (onDelete != null) {
                customActions =
                  listOf(
                    CustomAccessibilityAction(deleteLabel) {
                      onDelete()
                      true
                    }
                  )
              }
            }
            .clickable(onClickLabel = editLabel, role = Role.Button, onClick = onEdit),
      )
    }
  }

  if (onDelete != null) {
    ContextMenuArea(items = { listOf(ContextMenuItem(deleteLabel, onDelete)) }, content = swatch)
  } else {
    swatch()
  }
}
