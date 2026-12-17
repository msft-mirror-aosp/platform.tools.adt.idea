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

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.android.tools.idea.compose.meshgradient.components.AddColorButton
import com.android.tools.idea.compose.meshgradient.components.EditableColorSwatch
import com.android.tools.idea.compose.meshgradient.components.FieldErrorText
import com.android.tools.idea.compose.meshgradient.components.FloatInputField
import com.android.tools.idea.compose.meshgradient.components.LocalAccessibilityAnnouncer
import com.android.tools.idea.compose.meshgradient.components.OptionalFloatInputField
import com.android.tools.idea.compose.meshgradient.components.PALETTE_POPUP_MAX_HEIGHT
import com.android.tools.idea.compose.meshgradient.components.PaletteSwatchGrid
import com.android.tools.idea.compose.meshgradient.components.showColorPicker
import com.android.tools.idea.compose.meshgradient.components.tryRequestFocus
import com.android.tools.idea.compose.preview.message
import com.google.common.annotations.VisibleForTesting
import com.intellij.openapi.project.Project
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.ListComboBox
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.typography

private val FIELD_WIDTH = 100.dp
private val FRACTION_FIELD_WIDTH = 72.dp
private val PALETTE_MAX_WIDTH = 220.dp

@Composable
fun StandardGradientEditorScreen(project: Project, state: GradientEditorState, isEditingExisting: Boolean = false) {
  StandardGradientEditorScreen(project = project, state = state, isEditingExisting = isEditingExisting, renderCodeEditor = true)
}

@OptIn(ExperimentalFoundationApi::class)
@VisibleForTesting
@Composable
internal fun StandardGradientEditorScreen(
  project: Project,
  state: GradientEditorState,
  isEditingExisting: Boolean,
  renderCodeEditor: Boolean,
) {
  val scrollState = rememberScrollState()
  val outlineWidth = JewelTheme.globalMetrics.outlineWidth
  val bringIntoViewSpec = rememberFocusOutlineBringIntoViewSpec(outlineWidth)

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
            DynamicValuesWarningBanner(message("gradient.editor.brush.dynamic.values.warning"))
          }

          // 1. Preview Canvas
          Box(modifier = Modifier.fillMaxWidth().height(220.dp)) { StandardGradientCanvas(state) }
          PreviewSizeControl(state)

          Divider(orientation = Orientation.Horizontal)

          // 2. Colors List
          ColorStopsSection(state)

          Divider(orientation = Orientation.Horizontal)

          // 3. Specific Parameters
          when (state.currentType) {
            GradientType.LINEAR -> LinearControls(state)
            GradientType.RADIAL -> RadialControls(state)
            GradientType.SWEEP -> SweepControls(state)
            else -> {}
          }
        }
      }

      if (!isEditingExisting) {
        GeneratedCodeSection(project, renderEditor = renderCodeEditor) { state.generatedCode }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorStopsSection(state: GradientEditorState) {
  val stopErrors = remember { mutableStateMapOf<Long, String>() }
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
    Text(
      message("gradient.editor.brush.colors"),
      style = JewelTheme.typography.h4TextStyle,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.semantics { heading() },
    )
    Spacer(Modifier.weight(1f))
    CheckboxRow(
      text = message("gradient.editor.brush.explicit.stops"),
      checked = ColorStops.hasExplicitFractions(state.stops),
      onCheckedChange = { state.setExplicitFractions(it) },
    )
  }
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
      itemVerticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.fillMaxWidth(),
    ) {
      state.stops.forEachIndexed { index, stop ->
        key(stop.id) {
          ColorStopItem(
            state = state,
            stop = stop,
            index = index,
            onFractionErrorChanged = { error ->
              if (error == null) {
                stopErrors.remove(stop.id)
              } else {
                stopErrors[stop.id] = error
              }
            },
          )
        }
      }
      AddColorStopButton(state)
    }
    state.stops.forEachIndexed { index, stop ->
      key(stop.id) {
        val error = stopErrors[stop.id]
        FieldErrorText(
          errorMessage =
            error?.let {
              message(
                "gradient.editor.input.invalid.labeled",
                message("gradient.editor.brush.color.stop.position.description", index + 1),
                it,
              )
            },
          announcementKey = error,
        )
      }
    }
  }
}

@Composable
private fun ColorStopItem(
  state: GradientEditorState,
  stop: ColorStop,
  index: Int,
  onFractionErrorChanged: (String?) -> Unit,
) {
  val currentAnnouncer by rememberUpdatedState(LocalAccessibilityAnnouncer.current)
  val stopId = stop.id
  val fraction = stop.fraction
  val colorText = "#${stop.color.toHexStringNoHash(includeAlpha = true)}"
  val description =
    if (fraction == null) {
      message("gradient.editor.brush.color.stop.description", index + 1, colorText)
    } else {
      message("gradient.editor.brush.color.stop.fraction.description", index + 1, colorText, formatFloat(fraction))
    }
  val onDelete =
    if (state.stops.size > ColorStops.MIN_STOPS) {
      {
        if (state.removeColorStop(stopId)) {
          currentAnnouncer(message("gradient.editor.announcement.color.stop.removed", index + 1, colorText))
        }
      }
    } else {
      null
    }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    ColorChooser(
      initialColor = stop.color,
      palette = state.availableColors,
      newPickSession = { { color -> state.updateStopColor(stopId, color) } },
    ) { open, triggerModifier ->
      EditableColorSwatch(
        color = stop.color,
        contentDescription = description,
        onClick = open,
        modifier = triggerModifier,
        onDelete = onDelete,
      )
    }
    if (fraction != null) {
      // Changing a fraction re-sorts the stops, so it is only committed when editing ends to avoid moving the field while typing.
      FloatInputField(
        value = fraction,
        min = 0f,
        max = 1f,
        contentDescription = message("gradient.editor.brush.color.stop.position.description", index + 1),
        commitWhileEditing = false,
        onErrorChanged = onFractionErrorChanged,
        onUpdate = { state.updateStopFraction(stopId, it) },
        modifier = Modifier.width(FRACTION_FIELD_WIDTH),
      )
    }
  }
}

@Composable
private fun AddColorStopButton(state: GradientEditorState) {
  ColorChooser(
    initialColor = Color.White,
    palette = state.availableColors,
    newPickSession = {
      // The first picked color adds a stop; colors picked later in the same session update it.
      var addedStopId: Long? = null
      val session: (Color) -> Unit = { color ->
        val id = addedStopId
        if (id == null) addedStopId = state.addColorStop(color) else state.updateStopColor(id, color)
      }
      session
    },
    selectedColor = null,
  ) { open, triggerModifier ->
    AddColorButton(contentDescription = message("gradient.editor.brush.add.color"), onClick = open, modifier = triggerModifier)
  }
}

/**
 * Lets the user pick a color from [palette], shown in a popup below the [content], or from the IDE color picker. The palette holds the
 * default colors, the colors of the gradient and the colors declared in scope of the edited call (see
 * [GradientPsiManager.collectAvailableColors]). When [palette] is empty, the IDE color picker opens directly.
 *
 * @param initialColor initial color passed to the IDE color picker (and the default [selectedColor] highlighted in the palette).
 * @param selectedColor color currently highlighted in [palette], or `null` when adding a new color rather than editing an existing one.
 * @param newPickSession creates the callback that receives the colors picked after one opening of the chooser. The IDE color picker reports
 *   every color the user selects while it is open, so a session can receive several colors.
 * @param content the element that opens the chooser by calling the given function, with a modifier that restores focus when the popup
 *   closes.
 */
@Composable
internal fun ColorChooser(
  initialColor: Color,
  palette: List<Color>,
  newPickSession: () -> (Color) -> Unit,
  selectedColor: Color? = initialColor,
  content: @Composable (open: () -> Unit, triggerModifier: Modifier) -> Unit,
) {
  var paletteSession by remember { mutableStateOf<((Color) -> Unit)?>(null) }
  val triggerFocusRequester = remember { FocusRequester() }
  Box {
    content(
      {
        val session = newPickSession()
        if (palette.isEmpty()) {
          showColorPicker(initialColor, session) { triggerFocusRequester.tryRequestFocus() }
        } else {
          paletteSession = session
        }
      },
      Modifier.focusRequester(triggerFocusRequester),
    )
    val session = paletteSession
    if (session != null) {
      PopupContainer(
        onDismissRequest = {
          paletteSession = null
          triggerFocusRequester.tryRequestFocus()
        },
        horizontalAlignment = Alignment.Start,
      ) {
        Column(modifier = Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          val outlineWidth = JewelTheme.globalMetrics.outlineWidth
          PaletteSwatchGrid(
            palette = palette,
            selectedColor = selectedColor,
            onColorSelected = { color ->
              session(color)
              paletteSession = null
              triggerFocusRequester.tryRequestFocus()
            },
            modifier =
              Modifier.widthIn(max = PALETTE_MAX_WIDTH)
                .heightIn(max = PALETTE_POPUP_MAX_HEIGHT)
                .verticalScroll(rememberScrollState())
                .padding(outlineWidth),
          )
          Link(
            text = message("gradient.editor.brush.color.custom"),
            onClick = {
              paletteSession = null
              showColorPicker(initialColor, session) { triggerFocusRequester.tryRequestFocus() }
            },
          )
        }
      }
    }
  }
}

@Composable
private fun PreviewSizeControl(state: GradientEditorState) {
  var widthError by remember { mutableStateOf<String?>(null) }
  var heightError by remember { mutableStateOf<String?>(null) }
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(message("gradient.editor.brush.preview.size"), style = JewelTheme.typography.labelTextStyle)
      FloatInputField(
        value = state.previewSize.width,
        min = MIN_PREVIEW_DIMENSION,
        max = MAX_PREVIEW_DIMENSION,
        paramName = message("gradient.editor.brush.param.width"),
        contentDescription = message("gradient.editor.brush.preview.width.description"),
        onErrorChanged = { widthError = it },
        onUpdate = { state.previewSize = Size(it, state.previewSize.height) },
        modifier = Modifier.width(FIELD_WIDTH),
      )
      FloatInputField(
        value = state.previewSize.height,
        min = MIN_PREVIEW_DIMENSION,
        max = MAX_PREVIEW_DIMENSION,
        paramName = message("gradient.editor.brush.param.height"),
        contentDescription = message("gradient.editor.brush.preview.height.description"),
        onErrorChanged = { heightError = it },
        onUpdate = { state.previewSize = Size(state.previewSize.width, it) },
        modifier = Modifier.width(FIELD_WIDTH),
      )
    }
    FieldErrorText(
      widthError?.let { message("gradient.editor.input.invalid.labeled", message("gradient.editor.brush.preview.width.description"), it) }
    )
    FieldErrorText(
      heightError?.let {
        message("gradient.editor.input.invalid.labeled", message("gradient.editor.brush.preview.height.description"), it)
      }
    )
  }
}

/**
 * Edits a gradient point in pixels. A coordinate that is not a finite number is shown as an empty field with a placeholder describing its
 * value, and clearing a field sets the value described by [kind].
 *
 * @param resolved the point resolved against the preview size, used when a single coordinate of an unspecified point is set.
 */
@Composable
private fun OffsetControl(label: String, offset: Offset, resolved: Offset, kind: PointKind, onUpdate: (Offset) -> Unit) {
  val xParamName = message("gradient.editor.brush.param.x")
  val yParamName = message("gradient.editor.brush.param.y")
  val xDescription = message("gradient.editor.brush.coordinate.description", label, xParamName)
  val yDescription = message("gradient.editor.brush.coordinate.description", label, yParamName)
  var xError by remember { mutableStateOf<String?>(null) }
  var yError by remember { mutableStateOf<String?>(null) }
  Text(label, style = JewelTheme.typography.labelTextStyle)
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      CoordinateField(Axis.X, xParamName, xDescription, offset, resolved, kind, onErrorChanged = { xError = it }, onUpdate = onUpdate)
      CoordinateField(Axis.Y, yParamName, yDescription, offset, resolved, kind, onErrorChanged = { yError = it }, onUpdate = onUpdate)
    }
    FieldErrorText(xError?.let { message("gradient.editor.input.invalid.labeled", xDescription, it) })
    FieldErrorText(yError?.let { message("gradient.editor.input.invalid.labeled", yDescription, it) })
  }
}

@Composable
private fun CoordinateField(
  axis: Axis,
  paramName: String,
  contentDescription: String,
  offset: Offset,
  resolved: Offset,
  kind: PointKind,
  onErrorChanged: (String?) -> Unit,
  onUpdate: (Offset) -> Unit,
) {
  val coordinate =
    when {
      offset.isUnspecified -> Float.NaN
      axis == Axis.X -> offset.x
      else -> offset.y
    }
  OptionalFloatInputField(
    value = coordinate.takeIf { it.isFinite() },
    autoPlaceholder = valuePlaceholder(coordinate, clearedLabel = clearedCoordinateLabel(kind)),
    paramName = paramName,
    contentDescription = contentDescription,
    onErrorChanged = onErrorChanged,
    onUpdate = { onUpdate(offset.withCoordinate(axis, it, resolved, kind)) },
    modifier = Modifier.width(FIELD_WIDTH),
  )
}

/** Label of the value a coordinate of a point of the given [kind] takes when it is cleared. */
private fun clearedCoordinateLabel(kind: PointKind): String =
  when (kind) {
    PointKind.START -> formatFloat(0f)
    PointKind.END -> message("gradient.editor.brush.value.infinite")
    PointKind.CENTER -> message("gradient.editor.brush.value.auto")
  }

/**
 * Placeholder of an optional field. A [value] that is not a finite number is not shown in the field, so the placeholder describes it.
 * Otherwise the placeholder is only visible while the field is empty, and shows the value that clearing the field commits ([clearedLabel]).
 */
private fun valuePlaceholder(value: Float, clearedLabel: String): String =
  when {
    value == Float.POSITIVE_INFINITY -> message("gradient.editor.brush.value.infinite")
    value == Float.NEGATIVE_INFINITY -> message("gradient.editor.brush.value.negative.infinite")
    value.isNaN() -> message("gradient.editor.brush.value.auto")
    else -> clearedLabel
  }

@Composable
private fun LinearControls(state: GradientEditorState) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    OffsetControl(
      label = message("gradient.editor.brush.start"),
      offset = state.start,
      resolved = resolveLinearPoint(state.start, state.previewSize),
      kind = PointKind.START,
      onUpdate = { state.start = it },
    )
    OffsetControl(
      label = message("gradient.editor.brush.end"),
      offset = state.end,
      resolved = resolveLinearPoint(state.end, state.previewSize),
      kind = PointKind.END,
      onUpdate = { state.end = it },
    )
    TileModeControl(value = state.tileMode, onUpdate = { state.tileMode = it })
  }
}

@Composable
private fun RadialControls(state: GradientEditorState) {
  val radiusLabel = message("gradient.editor.brush.radius")
  var radiusError by remember { mutableStateOf<String?>(null) }
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    CenterControl(state)
    Text(radiusLabel, style = JewelTheme.typography.labelTextStyle)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      OptionalFloatInputField(
        value = state.radius.takeIf { it.isFinite() },
        autoPlaceholder = valuePlaceholder(state.radius, clearedLabel = message("gradient.editor.brush.value.infinite")),
        min = MIN_RADIUS,
        paramName = message("gradient.editor.brush.param.radius"),
        contentDescription = radiusLabel,
        onErrorChanged = { radiusError = it },
        onUpdate = { state.radius = it ?: Float.POSITIVE_INFINITY },
        modifier = Modifier.width(FIELD_WIDTH),
      )
      FieldErrorText(radiusError?.let { message("gradient.editor.input.invalid.labeled", radiusLabel, it) })
    }
    TileModeControl(value = state.tileMode, onUpdate = { state.tileMode = it })
  }
}

@Composable
private fun SweepControls(state: GradientEditorState) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { CenterControl(state) }
}

@Composable
private fun CenterControl(state: GradientEditorState) {
  OffsetControl(
    label = message("gradient.editor.brush.center"),
    offset = state.center,
    resolved = resolveCenter(state.center, state.previewSize),
    kind = PointKind.CENTER,
    onUpdate = { state.center = it },
  )
}

/** Tile modes offered by the editor, in display order. */
private val TILE_MODES = listOf(TileMode.Clamp, TileMode.Repeated, TileMode.Mirror, TileMode.Decal)

private fun tileModeDisplayName(tileMode: TileMode): String =
  when (tileMode) {
    TileMode.Repeated -> message("gradient.editor.brush.tile.mode.repeated")
    TileMode.Mirror -> message("gradient.editor.brush.tile.mode.mirror")
    TileMode.Decal -> message("gradient.editor.brush.tile.mode.decal")
    else -> message("gradient.editor.brush.tile.mode.clamp")
  }

@Composable
private fun TileModeControl(value: TileMode, onUpdate: (TileMode) -> Unit) {
  val tileModeLabel = message("gradient.editor.brush.tile.mode")
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(tileModeLabel, style = JewelTheme.typography.labelTextStyle)
    ListComboBox(
      items = remember { TILE_MODES.map(::tileModeDisplayName) },
      selectedIndex = TILE_MODES.indexOf(value).coerceAtLeast(0),
      onSelectedItemChange = { onUpdate(TILE_MODES[it]) },
      modifier = Modifier.width(FIELD_WIDTH + 20.dp).semantics { contentDescription = tileModeLabel },
    )
  }
}
