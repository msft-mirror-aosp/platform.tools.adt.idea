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

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.jewel.foundation.theme.JewelTheme

/**
 * The [MermaidRenderer] used to render Mermaid code blocks in place, or null to leave them as code. Hosts provide it when the feature is
 * enabled (normally [MermaidRendererService.getInstance]).
 */
val LocalMermaidRenderer = staticCompositionLocalOf<MermaidRenderer?> { null }

/** The state of a diagram rendered by [rememberMermaidDiagramState]. */
@Immutable
sealed interface MermaidDiagramState {
  /** Nothing has been rendered yet. */
  data object Pending : MermaidDiagramState

  /** The most recent render succeeded. */
  data class Rendered(val result: MermaidRenderResult.Success) : MermaidDiagramState

  /** The most recent render failed; [message] explains why. */
  data class Failed(val message: String) : MermaidDiagramState
}

/**
 * How long the source must stay unchanged before it is first rendered. Until then it is shown as code, so text being streamed in stays
 * readable instead of turning into a series of half-finished diagrams.
 */
internal val SETTLE_TIME = 250.milliseconds

/**
 * Minimum time between renders while a shown diagram keeps changing (also at least as long as the previous render took), so typing or
 * streaming doesn't keep the renderer busy.
 */
internal val MIN_RENDER_INTERVAL = 250.milliseconds

/**
 * How long the source must stay unchanged and invalid before an error replaces the previous diagram (or the source's "rendering" status).
 * Text being streamed or typed is usually invalid in between.
 */
internal val FAILURE_GRACE_TIME = 1.seconds

/**
 * How long the available width must stay unchanged before a shown diagram is laid out again for it, when nothing else changed. While a
 * panel is being resized, the shown diagram is just scaled, rather than every visible diagram being re-laid out at each width bucket.
 */
internal val RESIZE_SETTLE_TIME = 250.milliseconds

/**
 * Width bucket size in dp for [MermaidRenderRequest.maxWidth], so resizing a panel or editor split does not re-layout the diagram on every
 * pixel.
 */
internal const val DIAGRAM_WIDTH_BUCKET_DP = 32

/** Smallest width bucket passed to Pele, so very narrow panels still produce a readable layout before image scaling. */
internal const val MIN_DIAGRAM_WIDTH_DP = 192

internal fun bucketDiagramWidth(maxWidth: Dp): Int? {
  if (!maxWidth.isSpecified || !maxWidth.value.isFinite() || maxWidth <= 0.dp) return null
  return ((maxWidth.value.toInt() / DIAGRAM_WIDTH_BUCKET_DP) * DIAGRAM_WIDTH_BUCKET_DP).coerceAtLeast(MIN_DIAGRAM_WIDTH_DP)
}

/**
 * Renders [source] with [renderer] and returns the current [MermaidDiagramState].
 *
 * When [maxWidth] is specified, it is bucketed and passed to the renderer so diagrams that can adapt their width (tightening spacing,
 * wrapping labels, or fitting chart plots) do so before any bitmap scaling. [rasterScaleMultiplier] scales the rasterization density (for
 * example, `2f` in an expanded dialog so zooming in stays crisp). When [settleFirstRender] is false, the initial render starts immediately
 * rather than waiting [SETTLE_TIME] for streamed text to settle.
 *
 * Cached results are returned immediately, so a diagram scrolled back into view does not flash its source. Otherwise, see
 * [updateMermaidDiagram] for when [source] is rendered, and how its changes (such as text being streamed in) are shown.
 */
@Composable
fun rememberMermaidDiagramState(
  source: String,
  renderer: MermaidRenderer,
  theme: PeleTheme,
  maxWidth: Dp = Dp.Unspecified,
  rasterScaleMultiplier: Float = 1f,
  settleFirstRender: Boolean = true,
): MermaidDiagramState {
  val scale = LocalDensity.current.density * rasterScaleMultiplier
  val bucketedWidth = bucketDiagramWidth(maxWidth)
  val request = remember(source, theme, scale, bucketedWidth) { MermaidRenderRequest(source, theme, scale, bucketedWidth) }
  val requests = remember(renderer) { MutableStateFlow(request) }
  SideEffect { requests.value = request }
  var state by remember(renderer) { mutableStateOf<MermaidDiagramState>(MermaidDiagramState.Pending) }
  var shownRequest by remember(renderer) { mutableStateOf<MermaidRenderRequest?>(null) }
  LaunchedEffect(renderer, settleFirstRender) {
    updateMermaidDiagram(
      requests = requests,
      renderer = renderer,
      settleFirstRender = settleFirstRender,
      onPublishedRequest = { shownRequest = it },
    ) {
      state = it
    }
  }

  val cached = remember(request, renderer) { renderer.getCached(request) }
  // While resizing a shown diagram, keep scaling the shown layout until the width settles even if some intermediate width buckets happen to
  // be cached, so dragging across mixed cached and uncached buckets does not jump and snap back.
  val isResizingShownDiagram = state is MermaidDiagramState.Rendered && shownRequest?.let { request.differsOnlyInWidth(it) } == true
  return when {
    cached is MermaidRenderResult.Success && !isResizingShownDiagram -> MermaidDiagramState.Rendered(cached)
    // Nothing better to show, as when an invalid diagram is scrolled back into view.
    cached is MermaidRenderResult.Failure && state == MermaidDiagramState.Pending -> MermaidDiagramState.Failed(cached.message)
    else -> state
  }
}

/**
 * Renders the latest of [requests] with [renderer] and [publish]es the resulting [MermaidDiagramState], until cancelled:
 * - While nothing is shown (the state is [MermaidDiagramState.Pending]), a request is only rendered once it has stayed unchanged for
 *   [SETTLE_TIME] (unless [settleFirstRender] is false), so text being streamed in stays visible as code.
 * - Once a diagram or an error is shown, it is kept up to date while the source changes, rendering the latest request at most every
 *   [MIN_RENDER_INTERVAL]. A render in progress is never abandoned for a newer request, so a diagram being streamed in keeps growing.
 * - When only the width changes (a panel being resized), the diagram is re-laid out once the width has stayed unchanged for
 *   [RESIZE_SETTLE_TIME].
 * - A failure only replaces what is shown once the source has stayed unchanged for [FAILURE_GRACE_TIME]; an error that is already shown is
 *   updated right away.
 * - Cached results are used immediately, and so are requests the renderer [can render quickly][MermaidRenderer.canRenderQuickly] (such as a
 *   diagram scrolled back into view whose image, but not its layout, was evicted from the cache), except while resizing across widths,
 *   which still waits for [RESIZE_SETTLE_TIME] so cached intermediate widths do not jump mid-drag.
 * - Results for sources (or widths, as when a panel is being resized) that were superseded while they rendered are
 *   [discarded][MermaidRenderer.discard] from the renderer's cache.
 */
internal suspend fun updateMermaidDiagram(
  requests: StateFlow<MermaidRenderRequest>,
  renderer: MermaidRenderer,
  timeSource: TimeSource = TimeSource.Monotonic,
  settleFirstRender: Boolean = true,
  onPublishedRequest: (MermaidRenderRequest) -> Unit = {},
  publish: (MermaidDiagramState) -> Unit,
) {
  var shown: MermaidDiagramState = MermaidDiagramState.Pending
  var handled: MermaidRenderRequest? = null
  var lastRenderEnd: TimeMark? = null
  var lastRenderTime = Duration.ZERO

  // Collecting a StateFlow is conflated: while one request is handled, only the latest of the requests made meanwhile is kept, and it is
  // read from the flow when its turn comes, since it may have changed again by then.
  requests.collect { _ ->
    var request = requests.value
    val previousHandled = handled
    val isResize = shown != MermaidDiagramState.Pending && previousHandled != null && request.differsOnlyInWidth(previousHandled)
    if (isResize || renderer.needsRender(request)) {
      request =
        if (shown == MermaidDiagramState.Pending) {
          if (settleFirstRender) requests.awaitUnchangedFor(SETTLE_TIME) else request
        } else {
          val settled = previousHandled?.let { requests.awaitResizeSettled(it) } ?: requests.value
          if (renderer.needsRender(settled)) {
            lastRenderEnd?.let { delay(maxOf(MIN_RENDER_INTERVAL, lastRenderTime) - it.elapsedNow()) }
          }
          // The source may have been streamed further (or the panel resized again) while waiting, so prefer the latest request.
          if (requests.value == settled) settled else previousHandled?.let { requests.awaitResizeSettled(it) } ?: requests.value
        }
    }
    if (request == handled) return@collect
    handled = request

    val cached = renderer.getCached(request)
    val result =
      cached
        ?: run {
          val start = timeSource.markNow()
          renderer.render(request).also {
            lastRenderTime = start.elapsedNow()
            lastRenderEnd = timeSource.markNow()
          }
        }
    // Intermediate states of text being streamed in, or of a panel being resized, would otherwise push finished diagrams out of the cache.
    // (The result is still shown.)
    val latest = requests.value
    if (cached == null && (latest.source != request.source || latest.maxWidth != request.maxWidth)) renderer.discard(request)
    if (result is MermaidRenderResult.Failure) {
      val showNow = shown is MermaidDiagramState.Failed || (cached != null && shown == MermaidDiagramState.Pending)
      if (!showNow && requests.changesWithin(FAILURE_GRACE_TIME, request)) {
        // Nothing was shown for this request, so if the source changes back to it, it must be handled again rather than skipped.
        handled = null
        return@collect
      }
    }
    shown = result.toState()
    onPublishedRequest(request)
    publish(shown)
  }
}

/** Waits until the value has stayed the same for [duration], and returns it. */
private suspend fun <T : Any> StateFlow<T>.awaitUnchangedFor(duration: Duration): T {
  while (true) {
    val current = value
    withTimeoutOrNull(duration) { first { it != current } } ?: return current
  }
}

/** Whether the value changes from [current] within [duration]. */
private suspend fun <T : Any> StateFlow<T>.changesWithin(duration: Duration, current: T): Boolean =
  withTimeoutOrNull(duration) { first { it != current } } != null

/** Whether [request] needs a full render, being neither cached nor [quick to render][MermaidRenderer.canRenderQuickly]. */
private fun MermaidRenderer.needsRender(request: MermaidRenderRequest): Boolean = getCached(request) == null && !canRenderQuickly(request)

private fun MermaidRenderRequest.differsOnlyInWidth(other: MermaidRenderRequest): Boolean =
  maxWidth != other.maxWidth && source == other.source && scale == other.scale && theme == other.theme

/**
 * While the latest request differs from [previous] only in its width, waits until it has stayed the same for [RESIZE_SETTLE_TIME]; returns
 * the latest request then, or as soon as it differs in anything else (or not at all).
 */
private suspend fun StateFlow<MermaidRenderRequest>.awaitResizeSettled(previous: MermaidRenderRequest): MermaidRenderRequest {
  while (true) {
    val current = value
    if (!current.differsOnlyInWidth(previous)) return current
    withTimeoutOrNull(RESIZE_SETTLE_TIME) { first { it != current } } ?: return current
  }
}

private fun MermaidRenderResult.toState(): MermaidDiagramState =
  when (this) {
    is MermaidRenderResult.Success -> MermaidDiagramState.Rendered(this)
    is MermaidRenderResult.Failure -> MermaidDiagramState.Failed(message)
  }

/**
 * A [PeleTheme] derived from the current Jewel theme. [background] must be the color the diagram is drawn on.
 *
 * The background may come from the editor color scheme rather than the Look and Feel (as in Jewel's bridged Markdown styling), and the two
 * can differ in brightness, so whether the diagram is dark is decided by [background] itself. The Look and Feel's text colors are only used
 * when it agrees; otherwise Pele's own palette for that brightness is.
 */
@Composable
fun rememberPeleTheme(background: Color): PeleTheme {
  val colors = JewelTheme.globalColors
  val panelBackground = colors.panelBackground
  val foreground = colors.text.normal
  val muted = colors.text.info
  val isDark = JewelTheme.isDark
  return remember(background, panelBackground, foreground, muted, isDark) {
    peleTheme(background, panelBackground, foreground, muted, isDark)
  }
}

/**
 * Whether [background] is dark enough for a dark Mermaid theme, using the same luminance threshold and [JewelTheme] fallback as
 * [rememberPeleTheme] (since [background] may come from the editor color scheme rather than the Look and Feel).
 */
@Composable
fun isDarkMermaidBackground(background: Color): Boolean {
  val panelBackground = JewelTheme.globalColors.panelBackground
  val isLafDark = JewelTheme.isDark
  return remember(background, panelBackground, isLafDark) {
    opaqueMermaidBackground(background, panelBackground, isLafDark).luminance() < DARK_LUMINANCE_THRESHOLD
  }
}

/**
 * Computes the theme for [rememberPeleTheme]. [panelBackground] stands in for an unspecified [background] and is what a translucent one is
 * drawn over.
 */
internal fun peleTheme(
  background: Color,
  panelBackground: Color,
  lafForeground: Color,
  lafMuted: Color,
  isLafDark: Boolean,
): PeleTheme {
  val opaqueBackground = opaqueMermaidBackground(background, panelBackground, isLafDark)
  // Below this luminance, white text has more contrast than black text.
  val isDark = opaqueBackground.luminance() < DARK_LUMINANCE_THRESHOLD
  val base = if (isDark) PeleTheme.DARK else PeleTheme.LIGHT
  val useLafColors = isDark == isLafDark && lafForeground.isSpecified && lafMuted.isSpecified
  val foreground = (if (useLafColors) lafForeground else base.foreground.toColor()).compositeOver(opaqueBackground)
  val muted = (if (useLafColors) lafMuted else base.muted.toColor()).compositeOver(opaqueBackground)
  return base.copy(
    background = opaqueBackground.toCss(),
    foreground = foreground.toCss(),
    muted = muted.toCss(),
    line = lerp(opaqueBackground, foreground, 0.85f).toCss(),
    surface = lerp(opaqueBackground, foreground, if (isDark) 0.10f else 0.05f).toCss(),
    surfaceAlt = lerp(opaqueBackground, foreground, if (isDark) 0.18f else 0.11f).toCss(),
    border = lerp(opaqueBackground, foreground, 0.45f).toCss(),
  )
}

private const val DARK_LUMINANCE_THRESHOLD = 0.179f

private fun opaqueMermaidBackground(background: Color, panelBackground: Color, isLafDark: Boolean): Color {
  val panel = panelBackground.takeOrElse { (if (isLafDark) PeleTheme.DARK else PeleTheme.LIGHT).background.toColor() }
  return background.takeOrElse { panel }.compositeOver(panel.copy(alpha = 1f))
}

/** Parses a `#rrggbb` color, as used by [PeleTheme.DARK] and [PeleTheme.LIGHT]. */
private fun String.toColor(): Color = Color(0xFF000000 or removePrefix("#").toLong(16))

private fun Color.toCss(): String {
  val argb = toArgb()
  return "#%06x".format(argb and 0xFFFFFF)
}

/**
 * Default soft upper bound on the height of a rendered diagram, so tall vertical diagrams (`flowchart TD`, `stateDiagram-v2`, ...) do not
 * stretch a chat message or document preview over an entire screen. See [DEFAULT_MIN_HEIGHT_SCALE].
 */
val DEFAULT_MAX_DIAGRAM_HEIGHT = 360.dp

/**
 * The most a diagram is scaled down to fit [DEFAULT_MAX_DIAGRAM_HEIGHT] (or another `maxDiagramHeight`): a diagram that would need to
 * shrink further grows taller instead, so its labels stay readable. Fitting the available width is not limited this way.
 */
const val DEFAULT_MIN_HEIGHT_SCALE = 0.6f

/**
 * Shows a rendered diagram at its intrinsic size, scaled down (never up) at rest to fit the available width and height, and centered
 * horizontally when the container is wider than the diagram.
 *
 * When [zoomable] is true, the diagram can be enlarged and panned inside its resting bounds without changing surrounding layout: via the
 * floating zoom toolbar shown on hover (or while zoomed or keyboard-focused), trackpad pinch-to-zoom, `Ctrl`/`⌘` + scroll wheel,
 * double-click, drag-to-pan, and keyboard shortcuts. While a zoomed diagram overflows the viewport, scrollbars show how much of it is out
 * of view and scroll it. Zooming stops a little past the image's pixel resolution, where it would only blur.
 *
 * @param maxDiagramHeight A soft limit on the diagram's height: it is scaled down to fit it, but not below [minHeightScale]. Pass
 *   [Dp.Unspecified] to show tall diagrams at full size (only fitting the width).
 * @param minHeightScale The smallest scale applied to fit [maxDiagramHeight].
 * @param zoomable Whether interactive zoom and pan gestures and controls are enabled.
 * @param alwaysShowZoomControls Whether to keep the floating zoom controls visible even when the pointer is not hovering over the diagram.
 * @param centerVertically Whether to center the diagram vertically (rather than top-aligning it) when the container is taller than the
 *   fitted diagram, such as in a full-window dialog.
 * @param focusRequester [FocusRequester] attached to the focusable diagram container.
 * @param requestInitialFocus Whether to request keyboard focus on the diagram container when it enters composition (such as in an expanded
 *   diagram dialog, so keyboard zoom/pan shortcuts and two-stage `Escape` work immediately).
 * @param onExpand Optional callback invoked when the user activates the "Expand diagram" action in the floating toolbar (or presses `Enter`
 *   while the diagram container itself has keyboard focus).
 */
@Composable
fun MermaidDiagramImage(
  result: MermaidRenderResult.Success,
  modifier: Modifier = Modifier,
  maxDiagramHeight: Dp = DEFAULT_MAX_DIAGRAM_HEIGHT,
  minHeightScale: Float = DEFAULT_MIN_HEIGHT_SCALE,
  zoomable: Boolean = true,
  alwaysShowZoomControls: Boolean = false,
  centerVertically: Boolean = false,
  focusRequester: FocusRequester = remember { FocusRequester() },
  requestInitialFocus: Boolean = false,
  onExpand: (() -> Unit)? = null,
) {
  val alignment = if (centerVertically) Alignment.Center else Alignment.TopCenter
  BoxWithConstraints(modifier, contentAlignment = alignment) {
    val intrinsicWidth = result.width.dp
    val intrinsicHeight = result.height.dp
    val widthScale = if (result.width > 0f && constraints.hasBoundedWidth) (maxWidth / intrinsicWidth).coerceAtMost(1f) else 1f
    // A height bound imposed by the container must be honored; the requested maxDiagramHeight is a soft limit.
    val containerHeightScale =
      if (result.height > 0f && constraints.hasBoundedHeight) (maxHeight / intrinsicHeight).coerceAtMost(1f) else 1f
    val softHeightScale =
      if (result.height > 0f && maxDiagramHeight.isSpecified && maxDiagramHeight < Dp.Infinity) {
        (maxDiagramHeight / intrinsicHeight).coerceAtLeast(minHeightScale).coerceAtMost(1f)
      } else {
        1f
      }
    val fitScale = minOf(widthScale, containerHeightScale, softHeightScale).coerceAtLeast(0f)
    val fitWidth = intrinsicWidth * fitScale
    val fitHeight = intrinsicHeight * fitScale
    val description = result.diagramType?.let { "Mermaid $it diagram" } ?: "Mermaid diagram"

    if (!zoomable || result.width <= 0f || result.height <= 0f || fitScale <= 0f) {
      Image(
        bitmap = result.image,
        contentDescription = description,
        modifier = Modifier.size(fitWidth, fitHeight).testTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG),
        contentScale = ContentScale.FillBounds,
        filterQuality = FilterQuality.High,
      )
      return@BoxWithConstraints
    }

    val viewportWidth = max(fitWidth, minWidth)
    val viewportHeight = max(fitHeight, minHeight)
    val density = LocalDensity.current.density
    // The scale at which each bitmap pixel covers one screen pixel; zooming much past it only blurs the diagram.
    val crispScale = result.image.width / (result.width * density)
    // Not keyed on the result, so the zoom survives re-renders of the same block (streamed source updates, theme changes); updateGeometry
    // keeps it within the new diagram's bounds.
    val zoomState =
      remember(centerVertically) {
        MermaidZoomState(centerVertically).apply {
          updateGeometry(result.width, result.height, viewportWidth.value, viewportHeight.value, fitScale, crispScale)
        }
      }
    SideEffect {
      zoomState.updateGeometry(result.width, result.height, viewportWidth.value, viewportHeight.value, fitScale, crispScale)
    }

    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    var isFocused by remember { mutableStateOf(false) }
    var hasFocusWithin by remember { mutableStateOf(false) }
    // Like CSS `:focus-visible`: the focus ring (and the toolbar, via focus) only shows after keyboard use, such as tabbing to the diagram,
    // not after mouse or trackpad interactions that also focus it. It reverts whenever the pointer is pressed or focus leaves the diagram.
    var keyboardFocusVisible by remember { mutableStateOf(false) }
    val hideKeyboardFocus: () -> Unit = remember { { keyboardFocusVisible = false } }
    val requestFocus: () -> Unit =
      remember(focusRequester) {
        {
          hideKeyboardFocus()
          focusRequester.requestFocus()
        }
      }
    val focusedToolbarButton = remember { arrayOfNulls<MermaidZoomToolbarButton>(1) }
    val toolbarFitsAtRest by
      rememberUpdatedState(
        alwaysShowZoomControls || (viewportWidth >= MIN_ZOOM_TOOLBAR_VIEWPORT_WIDTH && viewportHeight >= MIN_ZOOM_TOOLBAR_VIEWPORT_HEIGHT)
      )
    val currentOnExpand by rememberUpdatedState(onExpand)
    // Mouse presses already clear `keyboardFocusVisible` via `onPointerPress`, so moving focus to the diagram container then lets keyboard
    // shortcuts (`Escape`, `+`/`-`, arrows) work right away without drawing a focus ring. When a toolbar button has keyboard focus, keep
    // focus on it (and keep `keyboardFocusVisible`) unless the zoom change just disabled or hid that button (e.g. activating or pressing
    // `Escape` on "Reset zoom", or hitting max zoom), in which case move focus back to the diagram container before focus is dropped.
    val syncFocusAfterZoom: () -> Unit =
      remember(focusRequester, zoomState) {
        {
          val preserveKeyboardFocus = keyboardFocusVisible && hasFocusWithin
          val toolbarRemainsVisible = zoomState.isZoomed || toolbarFitsAtRest
          val focusedButtonRemainsAvailable =
            when (focusedToolbarButton[0]) {
              null -> true
              MermaidZoomToolbarButton.ZOOM_OUT,
              MermaidZoomToolbarButton.RESET -> zoomState.isZoomed
              MermaidZoomToolbarButton.ZOOM_IN -> zoomState.canZoomIn && toolbarRemainsVisible
              MermaidZoomToolbarButton.EXPAND -> currentOnExpand != null && toolbarRemainsVisible
            }
          if (!preserveKeyboardFocus || !focusedButtonRemainsAvailable) {
            focusRequester.requestFocus()
            if (preserveKeyboardFocus) keyboardFocusVisible = true
          }
        }
      }
    val onToolbarButtonFocusChanged: (MermaidZoomToolbarButton, Boolean) -> Unit = remember {
      { button, hasFocus ->
        if (hasFocus) {
          focusedToolbarButton[0] = button
        } else if (focusedToolbarButton[0] == button) {
          focusedToolbarButton[0] = null
        }
      }
    }
    LaunchedEffect(requestInitialFocus, focusRequester) {
      if (requestInitialFocus) {
        requestFocus()
      }
    }
    val hasKeyboardFocus = hasFocusWithin && keyboardFocusVisible
    val showToolbar =
      alwaysShowZoomControls ||
        zoomState.isZoomed ||
        ((isHovered || hasKeyboardFocus) &&
          (zoomState.canZoomIn || onExpand != null) &&
          viewportWidth >= MIN_ZOOM_TOOLBAR_VIEWPORT_WIDTH &&
          viewportHeight >= MIN_ZOOM_TOOLBAR_VIEWPORT_HEIGHT)
    val focusRingColor = JewelTheme.globalColors.outlines.focused
    // The floating toolbar's size including its margin, so the scrollbars can stop short of it.
    var toolbarSize by remember { mutableStateOf(DpSize.Zero) }

    Box(
      modifier =
        Modifier.size(viewportWidth, viewportHeight)
          .hoverable(interactionSource)
          .mermaidWheelAndPinchZoom(zoomState, onInteract = requestFocus)
          .onPointerPress(hideKeyboardFocus)
          .onFocusChanged {
            if (!it.hasFocus) keyboardFocusVisible = false
            hasFocusWithin = it.hasFocus
            isFocused = it.isFocused
          }
          .onPreviewKeyEvent {
            keyboardFocusVisible = true
            false
          }
          .focusRequester(focusRequester)
          .mermaidZoomKeyShortcuts(
            zoomState,
            onExpand = onExpand,
            isContainerFocused = { isFocused },
            onZoomChanged = syncFocusAfterZoom,
          )
          .mermaidZoomSemantics(zoomState, description, onExpand = onExpand)
          .focusable()
          .then(if (isFocused && keyboardFocusVisible) Modifier.border(2.dp, focusRingColor, FOCUS_RING_SHAPE) else Modifier)
    ) {
      Box(
        modifier =
          Modifier.matchParentSize()
            .clipToBounds()
            .testTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)
            .mermaidCanvasGestures(zoomState, onInteract = requestFocus),
        contentAlignment = alignment,
      ) {
        val restLeftDp = (viewportWidth.value - fitWidth.value) / 2f
        val restTopDp = if (centerVertically) (viewportHeight.value - fitHeight.value) / 2f else 0f
        Image(
          bitmap = result.image,
          // Described by the focusable container (see mermaidZoomSemantics), so screen readers don't announce it twice.
          contentDescription = null,
          modifier =
            Modifier.size(fitWidth, fitHeight)
              .graphicsLayer {
                if (zoomState.isZoomed && fitScale > 0f) {
                  val zoomFactor = zoomState.scale / fitScale
                  transformOrigin = TransformOrigin(0f, 0f)
                  scaleX = zoomFactor
                  scaleY = zoomFactor
                  translationX = (zoomState.drawnLeftDp - restLeftDp).dp.toPx()
                  translationY = (zoomState.drawnTopDp - restTopDp).dp.toPx()
                }
              }
              .testTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG),
          contentScale = ContentScale.FillBounds,
          filterQuality = FilterQuality.High,
        )
      }

      MermaidZoomScrollbars(
        zoomState,
        keepVisible = isHovered || hasKeyboardFocus,
        reservedBottomEnd = if (showToolbar) toolbarSize else DpSize.Zero,
        onInteract = requestFocus,
      )

      if (showToolbar) {
        MermaidZoomToolbar(
          zoomState = zoomState,
          modifier =
            Modifier.align(Alignment.BottomEnd)
              .onSizeChanged { toolbarSize = DpSize((it.width / density).dp, (it.height / density).dp) }
              .padding(4.dp),
          onZoomAction = syncFocusAfterZoom,
          onButtonFocusChanged = onToolbarButtonFocusChanged,
          onExpand = onExpand,
        )
      }
    }
  }
}

/** Test tag of the image shown by [MermaidDiagramImage]. */
const val MERMAID_DIAGRAM_IMAGE_TEST_TAG = "MermaidDiagramImage"
