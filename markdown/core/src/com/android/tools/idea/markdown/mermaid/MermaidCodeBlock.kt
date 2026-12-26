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

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.tools.idea.markdown.ui.LabeledCodeBlockHeader
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.theme.textAreaStyle

/** Label of the toggle that switches a rendered Mermaid diagram to its source. */
const val VIEW_MERMAID_SOURCE_LABEL = "View Source"

/** Label of the toggle that switches Mermaid source back to the rendered diagram. */
const val SHOW_MERMAID_DIAGRAM_LABEL = "Show Diagram"

/** Test tag of [MermaidSourceToggle]. */
const val MERMAID_SOURCE_TOGGLE_TEST_TAG = "MermaidSourceToggle"

/** Test tag of the status line shown under Mermaid source while the diagram renders or when it cannot be rendered. */
const val MERMAID_STATUS_TEST_TAG = "MermaidStatus"

/**
 * Renders the Mermaid [code] in place when a [LocalMermaidRenderer] is provided, and returns its state; returns null (leaving the block as
 * code) otherwise. [background] is the color the diagram will be drawn on; [maxWidth] is the available width for the diagram.
 */
@Composable
fun rememberMermaidDiagram(
  code: String,
  background: Color,
  maxWidth: Dp = Dp.Unspecified,
  rasterScaleMultiplier: Float = 1f,
  settleFirstRender: Boolean = true,
): MermaidDiagramState? {
  val renderer = LocalMermaidRenderer.current ?: return null
  return rememberMermaidDiagramState(
    source = code,
    renderer = renderer,
    theme = rememberPeleTheme(background),
    maxWidth = maxWidth,
    rasterScaleMultiplier = rasterScaleMultiplier,
    settleFirstRender = settleFirstRender,
  )
}

/**
 * Whether Mermaid code blocks are rendered as diagrams here, that is, whether the host provided a [LocalMermaidRenderer] (see
 * [mermaidRendering]).
 */
@Composable fun hasMermaidRenderer(): Boolean = LocalMermaidRenderer.current != null

/**
 * A [Box] whose [content] is given the width available to a Mermaid diagram drawn inside it with [diagramPadding] (for
 * [rememberMermaidDiagram]), or [Dp.Unspecified] when that width is unbounded or [measure] is false.
 *
 * Measuring needs [BoxWithConstraints], a `SubcomposeLayout`, which costs a subcomposition and does not support intrinsic measurements; so
 * only pass [measure] when a diagram is actually rendered here (see [hasMermaidRenderer]), and plain code blocks get a plain [Box].
 */
@Composable
internal fun MermaidDiagramWidthBox(
  measure: Boolean,
  diagramPadding: PaddingValues,
  modifier: Modifier = Modifier,
  content: @Composable BoxScope.(availableWidth: Dp) -> Unit,
) {
  if (measure) {
    BoxWithConstraints(modifier) {
      val layoutDirection = LocalLayoutDirection.current
      val horizontalPadding = diagramPadding.calculateLeftPadding(layoutDirection) + diagramPadding.calculateRightPadding(layoutDirection)
      content(if (constraints.hasBoundedWidth) maxWidth - horizontalPadding else Dp.Unspecified)
    }
  } else {
    Box(modifier) { content(Dp.Unspecified) }
  }
}

/**
 * The [LocalMermaidRenderer] value for a host to provide: the shared [MermaidRendererService] when [enabled] (normally
 * `StudioBotFlags.isMermaidRenderingEnabled()`), so Mermaid code blocks are rendered as diagrams, or null so they stay code. A renderer
 * that is already provided (such as a fake in a test) is kept. Typed as `ProvidedValue<*>` so hosts can pass it to
 * `CompositionLocalProvider` without depending on the renderer module.
 */
@Composable
fun mermaidRendering(enabled: Boolean): ProvidedValue<*> {
  val renderer =
    LocalMermaidRenderer.current
      ?: remember(enabled) {
        if (enabled) MermaidRendererService.getInstanceOrNull() else null
      }
  return LocalMermaidRenderer provides renderer
}

/** The "View Source" / "Show Diagram" toggle for a rendered Mermaid block. */
@Composable
fun MermaidSourceToggle(
  showSource: Boolean,
  onToggle: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  textStyle: TextStyle = JewelTheme.defaultTextStyle,
) {
  Link(
    text = if (showSource) SHOW_MERMAID_DIAGRAM_LABEL else VIEW_MERMAID_SOURCE_LABEL,
    onClick = onToggle,
    modifier = modifier.testTag(MERMAID_SOURCE_TOGGLE_TEST_TAG),
    enabled = enabled,
    textStyle = textStyle,
  )
}

/**
 * Shows the rendered [diagram], or the [source] when [showSource] is set or there is no rendered diagram. Under the source, a status line
 * says the diagram is being rendered, or why it could not be (also when the source was shown on request, and the diagram then broke).
 */
@Composable
fun MermaidDiagramOrSource(
  diagram: MermaidDiagramState,
  showSource: Boolean,
  modifier: Modifier = Modifier,
  diagramPadding: PaddingValues = PaddingValues(8.dp),
  onExpand: ((MermaidRenderResult.Success) -> Unit)? = null,
  source: @Composable () -> Unit,
) {
  if (!showSource && diagram is MermaidDiagramState.Rendered) {
    val expandAction = remember(onExpand, diagram.result) { onExpand?.let { expand -> { expand(diagram.result) } } }
    DisableSelection { MermaidDiagramImage(diagram.result, modifier.padding(diagramPadding), onExpand = expandAction) }
    return
  }
  Column(modifier) {
    source()
    val status =
      when (diagram) {
        MermaidDiagramState.Pending -> "Rendering diagram\u2026"
        is MermaidDiagramState.Failed -> "Couldn't render diagram: ${diagram.message}"
        is MermaidDiagramState.Rendered -> null
      }
    if (status != null) {
      DisableSelection {
        Text(
          text = status,
          fontSize = 11.sp,
          color = JewelTheme.globalColors.text.info,
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp).testTag(MERMAID_STATUS_TEST_TAG),
        )
      }
    }
  }
}

/**
 * Returns a borderless, transparent copy of this [MarkdownStyling.Code.Fenced] with its built-in info header hidden, for rendering source
 * code inside [MermaidFencedCodeBlock]'s outer container and [LabeledCodeBlockHeader] without nested borders or duplicate headers.
 */
fun MarkdownStyling.Code.Fenced.asMermaidSourceStyling(): MarkdownStyling.Code.Fenced =
  MarkdownStyling.Code.Fenced(
    editorTextStyle = editorTextStyle,
    padding = padding,
    shape = RectangleShape,
    background = Color.Transparent,
    borderWidth = 0.dp,
    borderColor = Color.Transparent,
    fillWidth = fillWidth,
    scrollsHorizontally = scrollsHorizontally,
    infoTextStyle = infoTextStyle,
    infoPadding = infoPadding,
    infoPosition = MarkdownStyling.Code.Fenced.InfoPosition.Hide,
  )

/**
 * A Mermaid fenced code block with the shared labeled code block header (language label, "View Source" / "Show Diagram" toggle, "Open in
 * Mermaid Live" / "View Diagram" link, optional Copy button, and divider) above the rendered diagram or [source].
 *
 * Without a [LocalMermaidRenderer], this shows the header (with a "View Diagram" link to Mermaid Live) and the [source].
 *
 * @param background The color behind the block and diagram; also used to theme the diagram.
 * @param onCopy Copy handler for the Copy button in the header, or `null` to omit the Copy button. Callers must pass this explicitly so
 *   surfaces choose whether to route through host copy handling/telemetry or [copyCodeToClipboard].
 * @param language Language label shown on the left of the header; defaults to `"mermaid"`.
 * @param diagramPadding Padding around the rendered diagram.
 */
@Composable
fun MermaidFencedCodeBlock(
  code: String,
  background: Color,
  enabled: Boolean,
  onCopy: (() -> Unit)?,
  modifier: Modifier = Modifier,
  language: String = "mermaid",
  borderColor: Color = JewelTheme.textAreaStyle.colors.border,
  borderWidth: Dp = 1.dp,
  shape: Shape = RoundedCornerShape(6.dp),
  infoTextStyle: TextStyle = JewelTheme.defaultTextStyle,
  diagramPadding: PaddingValues = PaddingValues(8.dp),
  source: @Composable () -> Unit,
) {
  var showSource by remember { mutableStateOf(false) }
  val onExpand = rememberMermaidDiagramExpander(code, isDark = isDarkMermaidBackground(background), enabled = enabled)
  val headerTextStyle = JewelTheme.defaultTextStyle.merge(infoTextStyle)
  val containerModifier =
    modifier.fillMaxWidth().background(background, shape).let { if (borderWidth > 0.dp) it.border(borderWidth, borderColor, shape) else it }
  MermaidDiagramWidthBox(measure = hasMermaidRenderer(), diagramPadding = diagramPadding, modifier = containerModifier) { availableWidth ->
    val diagram = rememberMermaidDiagram(code, background, availableWidth)
    Column(Modifier.fillMaxWidth()) {
      LabeledCodeBlockHeader(
        languageName = language.ifEmpty { "mermaid" },
        infoTextStyle = headerTextStyle,
        borderColor = borderColor,
        onCopy = onCopy,
        enabled = enabled,
      ) {
        if (diagram is MermaidDiagramState.Rendered) {
          MermaidSourceToggle(showSource, onToggle = { showSource = !showSource }, enabled = enabled, textStyle = headerTextStyle)
        }
        MermaidDiagramLink(
          code,
          enabled = enabled,
          textStyle = headerTextStyle,
          label = if (diagram != null) OPEN_IN_MERMAID_LIVE_LABEL else VIEW_MERMAID_DIAGRAM_LABEL,
        )
      }

      if (diagram == null) {
        source()
      } else {
        MermaidDiagramOrSource(
          diagram = diagram,
          showSource = showSource,
          modifier = Modifier.fillMaxWidth(),
          diagramPadding = diagramPadding,
          onExpand = onExpand,
          source = source,
        )
      }
    }
  }
}
