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
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.v2.ScrollbarAdapter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.HorizontalScrollbar
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.component.styling.LocalScrollbarStyle
import org.jetbrains.jewel.ui.component.styling.ScrollbarColors
import org.jetbrains.jewel.ui.component.styling.ScrollbarStyle
import org.jetbrains.jewel.ui.component.styling.ScrollbarVisibility
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Test tag of the zoomable viewport in [MermaidDiagramImage]. */
const val MERMAID_DIAGRAM_VIEWPORT_TEST_TAG = "MermaidDiagramViewport"

/** Test tag of the floating zoom toolbar in [MermaidDiagramImage]. */
const val MERMAID_ZOOM_TOOLBAR_TEST_TAG = "MermaidZoomToolbar"

/** Test tag of the "Zoom in" button in [MermaidZoomToolbar]. */
const val MERMAID_ZOOM_IN_TEST_TAG = "MermaidZoomIn"

/** Test tag of the "Zoom out" button in [MermaidZoomToolbar]. */
const val MERMAID_ZOOM_OUT_TEST_TAG = "MermaidZoomOut"

/** Test tag of the "Reset zoom" button in [MermaidZoomToolbar]. */
const val MERMAID_ZOOM_RESET_TEST_TAG = "MermaidZoomReset"

/** Test tag of the "Expand diagram" button in [MermaidZoomToolbar]. */
const val MERMAID_ZOOM_EXPAND_TEST_TAG = "MermaidZoomExpand"

/** Test tag of the horizontal scrollbar shown in [MermaidDiagramImage] while a zoomed diagram overflows its viewport horizontally. */
const val MERMAID_HORIZONTAL_SCROLLBAR_TEST_TAG = "MermaidHorizontalScrollbar"

/** Test tag of the vertical scrollbar shown in [MermaidDiagramImage] while a zoomed diagram overflows its viewport vertically. */
const val MERMAID_VERTICAL_SCROLLBAR_TEST_TAG = "MermaidVerticalScrollbar"

internal const val ZOOM_STEP = 1.5f
internal const val MAX_ZOOM_MULTIPLIER = 4f
internal const val MIN_MAX_SCALE = 3f

/**
 * How far past [MermaidZoomState.crispScale] (where each bitmap pixel covers one screen pixel) zooming may go. Beyond that the rasterized
 * diagram only gets blurrier, without revealing any more detail.
 */
internal const val MAX_BITMAP_UPSCALE = 2f
private const val KEYBOARD_PAN_STEP_DP = 48f
private const val ZOOM_REST_THRESHOLD = 1.001f

/**
 * The smallest diagram viewport over which the floating zoom toolbar (about 111x34dp with its margin) is offered at rest, so it does not
 * bury small diagrams while still appearing on wide single-row `LR` flowcharts scaled down to 0.5x (~58dp tall). Zooming still works on
 * smaller viewports by gestures and keys, and the toolbar is shown whenever the diagram is zoomed in.
 */
internal val MIN_ZOOM_TOOLBAR_VIEWPORT_WIDTH = 160.dp
internal val MIN_ZOOM_TOOLBAR_VIEWPORT_HEIGHT = 56.dp

/** Shape of the keyboard focus ring drawn around a focused diagram. */
internal val FOCUS_RING_SHAPE = RoundedCornerShape(4.dp)

/**
 * State for zooming and panning a diagram inside a fixed-size viewport without changing the layout size of its surroundings (matching
 * upstream Pele's `enableZoom` behavior).
 *
 * All dimensions and coordinates ([naturalWidth], [naturalHeight], [viewportWidth], [viewportHeight], [panX], [panY], and pivot offsets)
 * are in dp; [scale] maps natural diagram units (dp) to drawn dp, starting at [fitScale] when at rest.
 */
@Stable
internal class MermaidZoomState(private val centerVertically: Boolean = false) {
  var naturalWidth by mutableFloatStateOf(0f)
    private set

  var naturalHeight by mutableFloatStateOf(0f)
    private set

  var viewportWidth by mutableFloatStateOf(0f)
    private set

  var viewportHeight by mutableFloatStateOf(0f)
    private set

  var fitScale by mutableFloatStateOf(1f)
    private set

  /**
   * The scale at which the rasterized image is shown at its full pixel resolution (one image pixel per screen pixel); zooming is limited to
   * [MAX_BITMAP_UPSCALE] times this. Unbounded when unknown.
   */
  var crispScale by mutableFloatStateOf(Float.POSITIVE_INFINITY)
    private set

  /** Current scale relative to natural size, or 0f while resting at [fitScale]. */
  private var activeScale by mutableFloatStateOf(0f)

  /** Top-left X of the visible viewport in natural diagram units. */
  var panX by mutableFloatStateOf(0f)
    private set

  /** Top-left Y of the visible viewport in natural diagram units. */
  var panY by mutableFloatStateOf(0f)
    private set

  val scale: Float
    get() = if (activeScale > 0f) activeScale else fitScale

  val maxScale: Float
    get() = maxOf(fitScale, minOf(maxOf(fitScale * MAX_ZOOM_MULTIPLIER, MIN_MAX_SCALE), crispScale * MAX_BITMAP_UPSCALE))

  // isZoomed and canZoomIn are read in composition (toolbar visibility, gesture modifiers, button enablement), while the scale they derive
  // from changes on every pinch or scroll event; derivedStateOf only invalidates readers when the boolean itself flips.
  val isZoomed: Boolean by derivedStateOf { activeScale > (fitScale * ZOOM_REST_THRESHOLD) }

  val canZoomIn: Boolean by derivedStateOf { naturalWidth > 0f && naturalHeight > 0f && scale < (maxScale / ZOOM_REST_THRESHOLD) }

  /** Top-left X of the drawn diagram in viewport dp. */
  val drawnLeftDp: Float
    get() = -panX * scale

  /** Top-left Y of the drawn diagram in viewport dp. */
  val drawnTopDp: Float
    get() = -panY * scale

  /** Width of the drawn diagram in dp at the current [scale]. */
  val contentWidthDp: Float
    get() = naturalWidth * scale

  /** Height of the drawn diagram in dp at the current [scale]. */
  val contentHeightDp: Float
    get() = naturalHeight * scale

  /** How far (in dp) the viewport's left edge is scrolled past the drawn diagram's left edge; 0 when the diagram fits horizontally. */
  val scrollXDp: Float
    get() = (panX * scale).coerceAtLeast(0f)

  /** How far (in dp) the viewport's top edge is scrolled past the drawn diagram's top edge; 0 when the diagram fits vertically. */
  val scrollYDp: Float
    get() = (panY * scale).coerceAtLeast(0f)

  // Read in composition to show or hide the scrollbars; derivedStateOf only invalidates readers when the boolean itself flips.
  /** Whether the zoomed diagram is wider than the viewport, so it can be scrolled horizontally. */
  val canScrollHorizontally: Boolean by derivedStateOf { isZoomed && contentWidthDp > viewportWidth * ZOOM_REST_THRESHOLD }

  /** Whether the zoomed diagram is taller than the viewport, so it can be scrolled vertically. */
  val canScrollVertically: Boolean by derivedStateOf { isZoomed && contentHeightDp > viewportHeight * ZOOM_REST_THRESHOLD }

  fun updateGeometry(
    naturalWidth: Float,
    naturalHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    fitScale: Float,
    crispScale: Float = Float.POSITIVE_INFINITY,
  ) {
    this.naturalWidth = naturalWidth
    this.naturalHeight = naturalHeight
    this.viewportWidth = viewportWidth
    this.viewportHeight = viewportHeight
    this.fitScale = fitScale
    this.crispScale = if (crispScale > 0f && !crispScale.isNaN()) crispScale else Float.POSITIVE_INFINITY
    if (naturalWidth <= 0f || naturalHeight <= 0f || fitScale <= 0f) {
      activeScale = 0f
      panX = 0f
      panY = 0f
      return
    }
    if (activeScale <= fitScale * ZOOM_REST_THRESHOLD) {
      settle()
    } else {
      activeScale = activeScale.coerceIn(fitScale, maxScale)
      panX = clampPanX(panX, activeScale)
      panY = clampPanY(panY, activeScale)
    }
  }

  /** Zooms by [factor] around [pivotDp] (in viewport dp; defaults to the viewport center). */
  fun zoomBy(factor: Float, pivotDp: Offset = viewportCenter()) {
    zoomTo(scale * factor, pivotDp)
  }

  /** Zooms to [targetScale] around [pivotDp] (in viewport dp; defaults to the viewport center). */
  fun zoomTo(targetScale: Float, pivotDp: Offset = viewportCenter()) {
    if (naturalWidth <= 0f || naturalHeight <= 0f || fitScale <= 0f) return
    val clamped = targetScale.coerceIn(fitScale, maxScale)
    if (clamped <= fitScale * ZOOM_REST_THRESHOLD) {
      settle()
      return
    }
    val fromScale = scale
    val currentPanX = clampPanX(panX, fromScale)
    val currentPanY = clampPanY(panY, fromScale)
    val diagramX = currentPanX + pivotDp.x / fromScale
    val diagramY = currentPanY + pivotDp.y / fromScale
    activeScale = clamped
    panX = clampPanX(diagramX - pivotDp.x / clamped, clamped)
    panY = clampPanY(diagramY - pivotDp.y / clamped, clamped)
  }

  fun zoomIn(pivotDp: Offset = viewportCenter()) {
    zoomBy(ZOOM_STEP, pivotDp)
  }

  fun zoomOut(pivotDp: Offset = viewportCenter()) {
    zoomBy(1f / ZOOM_STEP, pivotDp)
  }

  /** Toggles between resting fit and an enlarged view centered on [pivotDp] (at least 1x natural size and 2x [fitScale]). */
  fun toggleZoom(pivotDp: Offset = viewportCenter()) {
    if (isZoomed) {
      reset()
    } else {
      zoomTo(maxOf(1f, fitScale * 2f), pivotDp)
    }
  }

  /** Pans the diagram by `(dxDp, dyDp)` in viewport dp (positive values drag the diagram right/down). */
  fun panBy(dxDp: Float, dyDp: Float) {
    if (!isZoomed) return
    val currentScale = scale
    panX = clampPanX(panX - dxDp / currentScale, currentScale)
    panY = clampPanY(panY - dyDp / currentScale, currentScale)
  }

  /**
   * Scrolls a zoomed diagram horizontally so the viewport's left edge is [offsetDp] past the drawn diagram's left edge (see [scrollXDp]).
   */
  fun scrollXTo(offsetDp: Float) {
    if (!isZoomed || !offsetDp.isFinite()) return
    val currentScale = scale
    panX = clampPanX(offsetDp / currentScale, currentScale)
  }

  /** Scrolls a zoomed diagram vertically so the viewport's top edge is [offsetDp] past the drawn diagram's top edge (see [scrollYDp]). */
  fun scrollYTo(offsetDp: Float) {
    if (!isZoomed || !offsetDp.isFinite()) return
    val currentScale = scale
    panY = clampPanY(offsetDp / currentScale, currentScale)
  }

  fun reset() {
    settle()
  }

  private fun settle() {
    activeScale = 0f
    panX = clampPanX(0f, fitScale)
    panY = clampPanY(0f, fitScale)
  }

  private fun viewportCenter(): Offset = Offset(viewportWidth / 2f, viewportHeight / 2f)

  private fun clampPanX(at: Float, atScale: Float): Float {
    if (atScale <= 0f) return 0f
    val view = viewportWidth / atScale
    return if (view >= naturalWidth) (naturalWidth - view) / 2f else at.coerceIn(0f, naturalWidth - view)
  }

  private fun clampPanY(at: Float, atScale: Float): Float {
    if (atScale <= 0f) return 0f
    val view = viewportHeight / atScale
    return when {
      view >= naturalHeight -> if (centerVertically) (naturalHeight - view) / 2f else 0f
      else -> at.coerceIn(0f, naturalHeight - view)
    }
  }
}

/**
 * Maps one axis of a [MermaidZoomState] to a scrollbar, in pixels (like Compose's own scrollbar adapters, since Jewel mixes these values
 * with pointer positions): the content is the drawn (zoomed) diagram and the scroll offset is how far the viewport is scrolled into it.
 * Dragging the thumb, clicking the track, or scrolling over it pans the diagram, within the same bounds as drag-to-pan.
 *
 * When a scrollbar track is shortened by [reservedDp] (for example to stop short of a floating toolbar), the [ScrollbarAdapter] metrics are
 * scaled by the track-to-viewport ratio (`(viewport - reserved) / viewport`) and [scrollTo] inversely unscales them. This keeps Jewel's
 * thumb-size proportion, thumb drag, and `NextPage` step unchanged while mapping `JumpToSpot` track clicks across the shortened track
 * instead of undershooting or jumping backwards.
 *
 * @param density The screen density, converting the zoom state's dp to pixels.
 * @param reservedDp Length trimmed from this axis's scrollbar track in dp (e.g. for the floating zoom toolbar).
 */
internal class MermaidZoomScrollbarAdapter(
  private val zoomState: MermaidZoomState,
  private val isVertical: Boolean,
  private val density: Float,
  private val reservedDp: Float = 0f,
) : ScrollbarAdapter {
  private val fullViewportDp: Float
    get() = if (isVertical) zoomState.viewportHeight else zoomState.viewportWidth

  private val unscaledScrollOffsetPx: Double
    get() = (if (isVertical) zoomState.scrollYDp else zoomState.scrollXDp).toDouble() * density

  private val trackScale: Double
    get() {
      val full = fullViewportDp.toDouble()
      if (full <= 0.0 || !reservedDp.isFinite() || reservedDp <= 0f) return 1.0
      val track = full - reservedDp
      return if (track > 0.0) track / full else 1.0
    }

  override val scrollOffset: Double
    get() = unscaledScrollOffsetPx * trackScale

  override val contentSize: Double
    get() = (if (isVertical) zoomState.contentHeightDp else zoomState.contentWidthDp).toDouble() * density * trackScale

  override val viewportSize: Double
    get() = fullViewportDp.toDouble() * density * trackScale

  override suspend fun scrollTo(scrollOffset: Double) {
    scrollToPx((scrollOffset / trackScale).toFloat())
  }

  /**
   * Scrolls by [deltaPx] pixels (positive values reveal more of the diagram's right or bottom side) and returns how far it actually
   * scrolled, in pixels. Backs the scrollable state that handles mouse-wheel scrolling over the scrollbar track.
   */
  fun scrollBy(deltaPx: Float): Float {
    val before = unscaledScrollOffsetPx.toFloat()
    scrollToPx(before + deltaPx)
    return unscaledScrollOffsetPx.toFloat() - before
  }

  private fun scrollToPx(offsetPx: Float) {
    val offsetDp = offsetPx / density
    if (isVertical) zoomState.scrollYTo(offsetDp) else zoomState.scrollXTo(offsetDp)
  }
}

internal fun scrollZoomFactor(scrollDeltaY: Float): Float =
  if (scrollDeltaY == 0f || !scrollDeltaY.isFinite()) 1f else 2f.pow((-scrollDeltaY).coerceIn(-6f, 6f) * 0.15f)

/**
 * Handles wheel (`Ctrl` or `⌘` + scroll) and trackpad pinch (`PointerEventType.ScaleChange`) zoom gestures around the pointer, leaving
 * unmodified scrolling to the surrounding chat or editor. Place on the outer diagram container so pinching or `Ctrl`+scrolling works even
 * when the pointer is over the floating toolbar or scrollbars (intercepted in [PointerEventPass.Initial] before child scrollbars pan).
 */
internal fun Modifier.mermaidWheelAndPinchZoom(zoomState: MermaidZoomState, onInteract: () -> Unit = {}): Modifier =
  pointerInput(zoomState, onInteract) {
    // Positions are in pixels; `density` is the pointer input scope's, converting them to the dp used by MermaidZoomState.
    awaitPointerEventScope {
      while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        if (event.changes.any { it.isConsumed }) continue
        when (event.type) {
          PointerEventType.Scroll -> {
            if (event.keyboardModifiers.isCtrlPressed || event.keyboardModifiers.isMetaPressed) {
              val change = event.changes.firstOrNull() ?: continue
              val factor = scrollZoomFactor(change.scrollDelta.y)
              if (factor != 1f) {
                val pivot = Offset(change.position.x / density, change.position.y / density)
                zoomState.zoomBy(factor, pivot)
                onInteract()
                event.changes.forEach { it.consume() }
              }
            }
          }
          PointerEventType.ScaleChange -> {
            val change = event.changes.firstOrNull() ?: continue
            var factor = change.scaleFactor
            change.historical.forEach { factor *= it.scaleFactor }
            if (factor.isFinite() && factor > 0f && factor != 1f) {
              val pivot = Offset(change.position.x / density, change.position.y / density)
              zoomState.zoomBy(factor, pivot)
              onInteract()
              event.changes.forEach { it.consume() }
            }
          }
        }
      }
    }
  }

/**
 * Calls [onPress] whenever a pointer is pressed within this element or its children, without consuming the event (it is observed in the
 * initial pass, before the children handle it).
 */
internal fun Modifier.onPointerPress(onPress: () -> Unit): Modifier =
  pointerInput(onPress) {
    awaitPointerEventScope {
      while (true) {
        if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) onPress()
      }
    }
  }

/**
 * Attaches canvas pointer gestures for zooming and panning a diagram:
 * - Double-clicking zooms in on the clicked point, or resets when already zoomed.
 * - Dragging pans when zoomed in (with a hand cursor), and does nothing at rest.
 *
 * This reads [MermaidZoomState.isZoomed], so the drag handler is attached or removed as the zoom changes when called from composition;
 * leaving it off at rest lets drags reach the surrounding content.
 */
internal fun Modifier.mermaidCanvasGestures(zoomState: MermaidZoomState, onInteract: () -> Unit = {}): Modifier {
  // Gesture positions are in pixels; `density` below is the pointer input scope's, converting them to dp.
  val base =
    pointerInput(zoomState, onInteract) {
      detectTapGestures(
        onDoubleTap = { offset ->
          zoomState.toggleZoom(Offset(offset.x / density, offset.y / density))
          onInteract()
        }
      )
    }

  return if (zoomState.isZoomed) {
    base.pointerHoverIcon(PointerIcon.Hand).pointerInput(zoomState, onInteract) {
      detectDragGestures(onDragStart = { onInteract() }) { change, dragAmount ->
        change.consume()
        zoomState.panBy(dragAmount.x / density, dragAmount.y / density)
      }
    }
  } else {
    base
  }
}

/**
 * Handles keyboard shortcuts (`+`/`=`, `-`, `0`/`Escape`, arrow keys while zoomed, and `Enter` to expand when the diagram container itself
 * is focused) when a control inside the diagram has focus.
 */
internal fun Modifier.mermaidZoomKeyShortcuts(
  zoomState: MermaidZoomState,
  onExpand: (() -> Unit)? = null,
  isContainerFocused: () -> Boolean = { false },
  onZoomChanged: () -> Unit = {},
): Modifier = onKeyEvent { event ->
  if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed || event.isAltPressed) {
    return@onKeyEvent false
  }
  when (event.key) {
    Key.Equals,
    Key.Plus,
    Key.NumPadAdd ->
      if (zoomState.canZoomIn) {
        zoomState.zoomIn()
        onZoomChanged()
        true
      } else {
        false
      }
    Key.Minus,
    Key.NumPadSubtract ->
      if (zoomState.isZoomed) {
        zoomState.zoomOut()
        onZoomChanged()
        true
      } else {
        false
      }
    Key.Zero,
    Key.NumPad0,
    Key.Escape ->
      if (zoomState.isZoomed) {
        zoomState.reset()
        onZoomChanged()
        true
      } else {
        false
      }
    Key.DirectionLeft ->
      if (zoomState.isZoomed) {
        zoomState.panBy(KEYBOARD_PAN_STEP_DP, 0f)
        true
      } else {
        false
      }
    Key.DirectionRight ->
      if (zoomState.isZoomed) {
        zoomState.panBy(-KEYBOARD_PAN_STEP_DP, 0f)
        true
      } else {
        false
      }
    Key.DirectionUp ->
      if (zoomState.isZoomed) {
        zoomState.panBy(0f, KEYBOARD_PAN_STEP_DP)
        true
      } else {
        false
      }
    Key.DirectionDown ->
      if (zoomState.isZoomed) {
        zoomState.panBy(0f, -KEYBOARD_PAN_STEP_DP)
        true
      } else {
        false
      }
    Key.Enter,
    Key.NumPadEnter ->
      if (onExpand != null && isContainerFocused()) {
        onExpand()
        true
      } else {
        false
      }
    else -> false
  }
}

/** Labels the focusable diagram for screen readers, with its zoom level and the zoom/expand actions currently available. */
internal fun Modifier.mermaidZoomSemantics(
  zoomState: MermaidZoomState,
  description: String,
  onExpand: (() -> Unit)? = null,
): Modifier = semantics {
  contentDescription = description
  if (zoomState.isZoomed) {
    stateDescription = "Zoomed to ${(zoomState.scale / zoomState.fitScale * 100).roundToInt()}%"
  }
  customActions = buildList {
    if (zoomState.canZoomIn) {
      add(
        CustomAccessibilityAction("Zoom in") {
          zoomState.zoomIn()
          true
        }
      )
    }
    if (zoomState.isZoomed) {
      add(
        CustomAccessibilityAction("Zoom out") {
          zoomState.zoomOut()
          true
        }
      )
      add(
        CustomAccessibilityAction("Reset zoom") {
          zoomState.reset()
          true
        }
      )
    }
    if (onExpand != null) {
      add(
        CustomAccessibilityAction("Expand diagram") {
          onExpand()
          true
        }
      )
    }
  }
}

/**
 * Jewel-styled scrollbars along the bottom and end edges of a zoomed diagram's viewport, each shown only while the diagram overflows the
 * viewport along that axis, so users can see how much of the diagram is out of view and scroll to it (in addition to drag-to-pan). A
 * scrollbar is left out when the space beside the toolbar is too short for its thumb to move along.
 *
 * @param keepVisible Whether to show the scrollbars even while idle where the scrollbar style fades them (as on macOS), e.g. while the
 *   diagram is hovered or keyboard-focused.
 * @param reservedBottomEnd The size of the floating toolbar in the bottom-end corner, which the scrollbars stop short of rather than run
 *   under.
 * @param onInteract Called when a pointer presses a scrollbar, so the diagram can take focus (matching canvas gestures).
 */
@Composable
internal fun BoxScope.MermaidZoomScrollbars(
  zoomState: MermaidZoomState,
  keepVisible: Boolean,
  reservedBottomEnd: DpSize = DpSize.Zero,
  onInteract: () -> Unit = {},
) {
  val density = LocalDensity.current.density
  val baseStyle = LocalScrollbarStyle.current
  val scrollbarStyle = remember(baseStyle, keepVisible) { baseStyle.revealedWhileKeptVisible(keepVisible) }
  // Jewel misbehaves when the track has no room beyond the thumb's minimum length (dragging it can throw or compute NaN offsets).
  val minTrackLengthDp = baseStyle.metrics.minThumbLength.value * MIN_SCROLLBAR_TRACK_THUMB_LENGTHS
  // While a scrollbar is shown, Jewel reads its thumb size in composition, so it recomposes on each pinch or Ctrl+scroll zoom step (cheap).
  if (zoomState.canScrollHorizontally && zoomState.viewportWidth - reservedBottomEnd.width.value >= minTrackLengthDp) {
    val adapter =
      remember(zoomState, density, reservedBottomEnd.width) {
        MermaidZoomScrollbarAdapter(zoomState, isVertical = false, density, reservedDp = reservedBottomEnd.width.value)
      }
    val scrollState = rememberScrollableState(adapter::scrollBy)
    HorizontalScrollbar(
      scrollState = scrollState,
      adapter = adapter,
      style = scrollbarStyle,
      modifier =
        Modifier.align(Alignment.BottomStart)
          .fillMaxWidth()
          .padding(end = reservedBottomEnd.width)
          .onPointerPress(onInteract)
          .testTag(MERMAID_HORIZONTAL_SCROLLBAR_TEST_TAG),
    )
  }
  if (zoomState.canScrollVertically && zoomState.viewportHeight - reservedBottomEnd.height.value >= minTrackLengthDp) {
    val adapter =
      remember(zoomState, density, reservedBottomEnd.height) {
        MermaidZoomScrollbarAdapter(zoomState, isVertical = true, density, reservedDp = reservedBottomEnd.height.value)
      }
    val scrollState = rememberScrollableState(adapter::scrollBy)
    VerticalScrollbar(
      scrollState = scrollState,
      adapter = adapter,
      style = scrollbarStyle,
      modifier =
        Modifier.align(Alignment.TopEnd)
          .fillMaxHeight()
          .padding(bottom = reservedBottomEnd.height)
          .onPointerPress(onInteract)
          .testTag(MERMAID_VERTICAL_SCROLLBAR_TEST_TAG),
    )
  }
}

/**
 * Returns a copy of this style that keeps a fading ([ScrollbarVisibility.WhenScrolling]) scrollbar revealed while [keepVisible] is true,
 * preserving its fading colors and track metrics.
 *
 * Jewel's `BaseScrollbar` captures its own `keepVisible` parameter only on first composition and does not reveal a fading scrollbar until
 * scrolled or hovered itself, whereas it observes `style.scrollbarVisibility` reactively. Switching to an equivalent
 * [ScrollbarVisibility.AlwaysVisible] while [keepVisible] is true reveals the scrollbar cleanly across hover transitions without recreating
 * it mid-drag, and switching back lets it linger and fade normally.
 */
private fun ScrollbarStyle.revealedWhileKeptVisible(keepVisible: Boolean): ScrollbarStyle {
  val visibility = scrollbarVisibility
  if (!keepVisible || visibility is ScrollbarVisibility.AlwaysVisible) return this
  return ScrollbarStyle(
    colors =
      ScrollbarColors(
        thumbBackground = colors.thumbBackground,
        thumbBackgroundActive = colors.thumbBackgroundActive,
        thumbOpaqueBackground = colors.thumbBackgroundActive,
        thumbOpaqueBackgroundHovered = colors.thumbBackgroundActive,
        thumbBorder = colors.thumbBorder,
        thumbBorderActive = colors.thumbBorderActive,
        thumbOpaqueBorder = colors.thumbBorderActive,
        thumbOpaqueBorderHovered = colors.thumbBorderActive,
        trackBackground = colors.trackBackground,
        trackBackgroundExpanded = colors.trackBackgroundExpanded,
        trackOpaqueBackground = colors.trackBackground,
        trackOpaqueBackgroundHovered = colors.trackBackgroundExpanded,
      ),
    metrics = metrics,
    trackClickBehavior = trackClickBehavior,
    scrollbarVisibility =
      ScrollbarVisibility.AlwaysVisible(
        trackThickness = visibility.trackThickness,
        trackPadding = visibility.trackPadding,
        trackPaddingWithBorder = visibility.trackPaddingWithBorder,
        thumbColorAnimationDuration = 0.milliseconds,
        trackColorAnimationDuration = visibility.trackColorAnimationDuration,
        scrollbarBackgroundColorLight = Color.Unspecified,
        scrollbarBackgroundColorDark = Color.Unspecified,
        trackThicknessExpanded = visibility.trackThicknessExpanded,
        trackPaddingExpanded = visibility.trackPaddingExpanded,
        expandAnimationDuration = visibility.expandAnimationDuration,
        lingerDuration = 0.milliseconds,
      ),
  )
}

/** The shortest scrollbar track shown, in multiples of the style's minimum thumb length, so the thumb always has room to move. */
private const val MIN_SCROLLBAR_TRACK_THUMB_LENGTHS = 2f

internal enum class MermaidZoomToolbarButton {
  ZOOM_OUT,
  ZOOM_IN,
  RESET,
  EXPAND,
}

/**
 * Floating pill with zoom-out, zoom-in, reset, and optional expand controls (kept at fixed positions so repeated clicks do not shift
 * buttons).
 */
@OptIn(ExperimentalFoundationApi::class) // IconActionButton with a tooltip
@Composable
internal fun MermaidZoomToolbar(
  zoomState: MermaidZoomState,
  modifier: Modifier = Modifier,
  onZoomAction: () -> Unit = {},
  onButtonFocusChanged: (MermaidZoomToolbarButton, Boolean) -> Unit = { _, _ -> },
  onExpand: (() -> Unit)? = null,
) {
  val shape = RoundedCornerShape(4.dp)
  DisableSelection {
    Row(
      modifier =
        modifier
          .testTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG)
          .background(JewelTheme.globalColors.panelBackground.copy(alpha = 0.88f), shape)
          .border(1.dp, JewelTheme.globalColors.borders.normal, shape)
          .padding(2.dp),
      horizontalArrangement = Arrangement.spacedBy(2.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconActionButton(
        key = AllIconsKeys.Graph.ZoomOut,
        contentDescription = "Zoom out",
        onClick = {
          zoomState.zoomOut()
          onZoomAction()
        },
        enabled = zoomState.isZoomed,
        modifier =
          Modifier.size(22.dp)
            .onFocusChanged { onButtonFocusChanged(MermaidZoomToolbarButton.ZOOM_OUT, it.hasFocus) }
            .testTag(MERMAID_ZOOM_OUT_TEST_TAG),
        tooltip = { Text("Zoom out") },
      )
      IconActionButton(
        key = AllIconsKeys.Graph.ZoomIn,
        contentDescription = "Zoom in",
        onClick = {
          zoomState.zoomIn()
          onZoomAction()
        },
        enabled = zoomState.canZoomIn,
        modifier =
          Modifier.size(22.dp)
            .onFocusChanged { onButtonFocusChanged(MermaidZoomToolbarButton.ZOOM_IN, it.hasFocus) }
            .testTag(MERMAID_ZOOM_IN_TEST_TAG),
        tooltip = { Text("Zoom in") },
      )
      IconActionButton(
        key = AllIconsKeys.General.FitContent,
        contentDescription = "Reset zoom",
        onClick = {
          zoomState.reset()
          onZoomAction()
        },
        enabled = zoomState.isZoomed,
        modifier =
          Modifier.size(22.dp)
            .onFocusChanged { onButtonFocusChanged(MermaidZoomToolbarButton.RESET, it.hasFocus) }
            .testTag(MERMAID_ZOOM_RESET_TEST_TAG),
        tooltip = { Text("Reset zoom") },
      )
      if (onExpand != null) {
        Box(Modifier.padding(horizontal = 2.dp).size(width = 1.dp, height = 14.dp).background(JewelTheme.globalColors.borders.normal))
        IconActionButton(
          key = AllIconsKeys.General.ExpandComponent,
          contentDescription = "Expand diagram",
          onClick = onExpand,
          modifier =
            Modifier.size(22.dp)
              .onFocusChanged { onButtonFocusChanged(MermaidZoomToolbarButton.EXPAND, it.hasFocus) }
              .testTag(MERMAID_ZOOM_EXPAND_TEST_TAG),
          tooltip = { Text("Expand diagram") },
        )
      }
    }
  }
}
