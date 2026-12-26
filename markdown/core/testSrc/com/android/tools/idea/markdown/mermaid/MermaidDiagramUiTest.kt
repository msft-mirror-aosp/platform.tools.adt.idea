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

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.performTrackpadInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.android.tools.adtui.compose.StudioTestTheme
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.jetbrains.jewel.intui.standalone.styling.macOs
import org.jetbrains.jewel.intui.standalone.styling.macOsLight
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.styling.LocalScrollbarStyle
import org.jetbrains.jewel.ui.component.styling.ScrollbarStyle
import org.jetbrains.jewel.ui.component.styling.ScrollbarVisibility
import org.jetbrains.jewel.ui.component.styling.TrackClickBehavior
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class MermaidDiagramUiTest {
  @get:Rule val composeTestRule = createComposeRule()

  /** Renders every source containing "-->" as a 200x100 diagram and fails anything else. Renders wait for [gate], when set. */
  private class FakeRenderer : MermaidRenderer {
    val renders = AtomicInteger()
    @Volatile var gate: CompletableDeferred<Unit>? = null
    private val cache = HashMap<MermaidRenderRequest, MermaidRenderResult>()

    override fun getCached(request: MermaidRenderRequest): MermaidRenderResult? = synchronized(cache) { cache[request] }

    override suspend fun render(request: MermaidRenderRequest): MermaidRenderResult {
      renders.incrementAndGet()
      gate?.await()
      val result =
        if (request.source.contains("-->")) MermaidRenderResult.Success(ImageBitmap(400, 200), 200f, 100f, "flowchart")
        else MermaidRenderResult.Failure("Parse error")
      synchronized(cache) { cache[request] = result }
      return result
    }
  }

  @Composable
  private fun Diagram(source: String, renderer: MermaidRenderer, modifier: Modifier = Modifier) {
    StudioTestTheme {
      when (val state = rememberMermaidDiagramState(source, renderer, rememberPeleTheme(Color.White))) {
        MermaidDiagramState.Pending -> Text("pending")
        is MermaidDiagramState.Rendered -> MermaidDiagramImage(state.result, modifier)
        is MermaidDiagramState.Failed -> Text("failed: ${state.message}")
      }
    }
  }

  /** Waits for the diagram image, which appears only once a render has completed and recomposed (not merely started). */
  private fun waitForDiagram() {
    composeTestRule.waitUntil(5_000) {
      composeTestRule.onAllNodesWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).fetchSemanticsNodes().isNotEmpty()
    }
  }

  @Test
  fun showsRenderedDiagramAtIntrinsicSize() {
    val renderer = FakeRenderer()
    composeTestRule.setContent { Diagram("flowchart LR\n  A --> B", renderer) }

    waitForDiagram()
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).assertWidthIsEqualTo(200.dp).assertHeightIsEqualTo(100.dp)
    composeTestRule.onNodeWithContentDescription("Mermaid flowchart diagram").assertExists()
  }

  @Test
  fun scalesDownToFitAvailableWidth() {
    val renderer = FakeRenderer()
    composeTestRule.setContent { Diagram("flowchart LR\n  A --> B", renderer, Modifier.width(100.dp)) }

    waitForDiagram()
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).assertWidthIsEqualTo(100.dp).assertHeightIsEqualTo(50.dp)
  }

  @Test
  fun scalesDownTallDiagramToFitMaxHeightAndCentersHorizontally() {
    val tallResult = MermaidRenderResult.Success(ImageBitmap(200, 800), 100f, 400f, "flowchart")
    composeTestRule.setContent {
      StudioTestTheme { MermaidDiagramImage(tallResult, modifier = Modifier.width(300.dp), maxDiagramHeight = 300.dp) }
    }

    val node = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    node.assertWidthIsEqualTo(75.dp).assertHeightIsEqualTo(300.dp)
    val bounds = node.fetchSemanticsNode().boundsInRoot
    val density = composeTestRule.density.density
    // Centered inside the 300dp container: left edge should be at (300 - 75) / 2 = 112.5dp.
    assertThat(bounds.left / density).isWithin(1f).of(112.5f)
    assertThat(bounds.top).isWithin(1f).of(0f)
  }

  @Test
  fun doesNotScaleBelowMinHeightScaleToFitMaxHeight() {
    // With the default max height of 360dp, this 1200dp tall diagram would be scaled to 0.3, making its labels unreadable.
    val veryTallResult = MermaidRenderResult.Success(ImageBitmap(200, 2400), 100f, 1200f, "flowchart")
    composeTestRule.setContent { StudioTestTheme { MermaidDiagramImage(veryTallResult, modifier = unboundedHeight) } }

    composeTestRule
      .onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
      .assertWidthIsEqualTo(100.dp * DEFAULT_MIN_HEIGHT_SCALE)
      .assertHeightIsEqualTo(1200.dp * DEFAULT_MIN_HEIGHT_SCALE)
  }

  @Test
  fun showsTallDiagramAtFullSizeWithoutMaxHeight() {
    val veryTallResult = MermaidRenderResult.Success(ImageBitmap(200, 2400), 100f, 1200f, "flowchart")
    composeTestRule.setContent {
      StudioTestTheme { MermaidDiagramImage(veryTallResult, modifier = unboundedHeight, maxDiagramHeight = Dp.Unspecified) }
    }

    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).assertWidthIsEqualTo(100.dp).assertHeightIsEqualTo(1200.dp)
  }

  /** A 300dp wide container that does not bound its content's height, so the test window's height doesn't limit the diagram. */
  private val unboundedHeight = Modifier.wrapContentHeight(unbounded = true).width(300.dp)

  @Test
  fun bucketsDiagramWidth() {
    assertThat(bucketDiagramWidth(Dp.Unspecified)).isNull()
    assertThat(bucketDiagramWidth(0.dp)).isNull()
    assertThat(bucketDiagramWidth(100.dp)).isEqualTo(MIN_DIAGRAM_WIDTH_DP)
    assertThat(bucketDiagramWidth(400.dp)).isEqualTo(384)
    assertThat(bucketDiagramWidth(440.dp)).isEqualTo(416)
    assertThat(bucketDiagramWidth(450.dp)).isEqualTo(448)
  }

  @Test
  fun showsFailure() {
    val renderer = FakeRenderer()
    composeTestRule.setContent { Diagram("not a diagram", renderer) }

    composeTestRule.waitUntil(5_000) {
      composeTestRule.onAllNodesWithText("failed: Parse error").fetchSemanticsNodes().isNotEmpty()
    }
  }

  @Test
  fun usesCachedResultImmediately() {
    val renderer = FakeRenderer()
    var source by mutableStateOf("flowchart LR\n  A --> B")
    var show by mutableStateOf(true)
    composeTestRule.setContent { if (show) Diagram(source, renderer) }
    waitForDiagram()
    assertThat(renderer.renders.get()).isEqualTo(1)

    // Leaving and re-entering composition (as when scrolling a lazy list) shows the cached diagram without rendering again.
    show = false
    composeTestRule.waitForIdle()
    show = true
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).assertExists()
    assertThat(renderer.renders.get()).isEqualTo(1)

    // A new source renders again; the previous diagram stays up meanwhile.
    val gate = CompletableDeferred<Unit>()
    renderer.gate = gate
    source = "flowchart LR\n  A --> C"
    composeTestRule.waitUntil(5_000) { renderer.renders.get() == 2 }
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).assertExists()
    gate.complete(Unit)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).assertExists()
  }

  @Test
  fun zoomsPansAndResetsViaFloatingToolbarWithoutChangingViewportSize() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    composeTestRule.setContent { StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp)) } }

    // At rest (200x100), the zoom toolbar is hidden until hovered.
    val viewport = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)
    val image = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    viewport.assertWidthIsEqualTo(200.dp).assertHeightIsEqualTo(100.dp)
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertDoesNotExist()

    viewport.performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertExists()
    val zoomInButton = composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG)
    zoomInButton.assertIsEnabled()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_OUT_TEST_TAG).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsNotEnabled()

    // Zooming in keeps both the viewport and the '+' button in place (so repeated clicks do not hit Reset).
    val initialImagePosition = image.fetchSemanticsNode().positionInRoot
    val initialZoomInBounds = zoomInButton.fetchSemanticsNode().boundsInRoot
    zoomInButton.performClick()
    composeTestRule.waitForIdle()

    viewport.assertWidthIsEqualTo(200.dp).assertHeightIsEqualTo(100.dp)
    assertThat(zoomInButton.fetchSemanticsNode().boundsInRoot).isEqualTo(initialZoomInBounds)
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_OUT_TEST_TAG).assertIsEnabled()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsEnabled()
    val zoomedImagePosition = image.fetchSemanticsNode().positionInRoot
    assertThat(zoomedImagePosition.x).isLessThan(initialImagePosition.x)

    // Dragging pans the enlarged diagram; Reset restores its resting position.
    viewport.performMouseInput {
      moveTo(center)
      press()
      moveBy(Offset(-15f, 0f))
      moveBy(Offset(-15f, 0f))
      release()
    }
    composeTestRule.waitForIdle()
    assertThat(image.fetchSemanticsNode().positionInRoot.x).isLessThan(zoomedImagePosition.x)

    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_OUT_TEST_TAG).assertIsNotEnabled()
    assertThat(image.fetchSemanticsNode().positionInRoot).isEqualTo(initialImagePosition)

    // Leaving the diagram after resetting hides the floating toolbar again.
    viewport.performMouseInput { exit() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertDoesNotExist()
  }

  @Test
  fun zoomsWithDoubleClickKeyboardAndTrackpadPinchWhileIgnoringPlainScroll() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    composeTestRule.setContent { StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp)) } }

    val viewport = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)

    // Unmodified mouse-wheel scrolling must not zoom the diagram (it belongs to the surrounding scroll container).
    viewport.performMouseInput {
      enter(center)
      scroll(-3f)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsNotEnabled()

    // Double-clicking zooms in and gives the diagram focus so Escape resets it.
    viewport.performMouseInput {
      doubleClick(center)
      exit()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsEnabled()

    viewport.performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()
    // The toolbar stays up after keyboard use (focus-visible), with nothing left to reset.
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsNotEnabled()

    // Trackpad pinch-to-zoom enlarges the diagram in place.
    viewport.performTrackpadInput {
      enter(center)
      scaleStart()
      scaleChangeBy(2f)
      scaleEnd()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsEnabled()
  }

  @Test
  fun zoomsWithModifiedScrollWheel() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    composeTestRule.setContent { StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp)) } }

    val viewport = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)
    val image = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    val initialImagePosition = image.fetchSemanticsNode().positionInRoot

    // Ctrl + scrolling up (negative delta) zooms in around the pointer.
    viewport.performMultiModalInput {
      key { keyDown(Key.CtrlLeft) }
      mouse {
        enter(center)
        scroll(-3f)
      }
      key { keyUp(Key.CtrlLeft) }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsEnabled()
    assertThat(image.fetchSemanticsNode().positionInRoot.x).isLessThan(initialImagePosition.x)
  }

  @Test
  fun showsDraggableScrollbarsOnlyWhileZoomedDiagramOverflows() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    composeTestRule.setContent { StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp)) } }

    val viewport = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)
    val image = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    val horizontalScrollbar = composeTestRule.onNodeWithTag(MERMAID_HORIZONTAL_SCROLLBAR_TEST_TAG)
    val verticalScrollbar = composeTestRule.onNodeWithTag(MERMAID_VERTICAL_SCROLLBAR_TEST_TAG)

    // At rest the whole diagram fits, so there is nothing to scroll.
    horizontalScrollbar.assertDoesNotExist()
    verticalScrollbar.assertDoesNotExist()

    // Zooming in (0.5x -> 0.75x, drawing 300x150 in the 200x100 viewport) overflows both axes.
    viewport.performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG).performClick()
    composeTestRule.waitForIdle()
    horizontalScrollbar.assertExists()
    verticalScrollbar.assertExists()

    // Zooming centers the view, so each thumb sits in the middle of its track; dragging it scrolls the diagram the same way.
    val zoomedImagePosition = image.fetchSemanticsNode().positionInRoot
    horizontalScrollbar.performMouseInput {
      moveTo(center)
      press()
      moveBy(Offset(10f, 0f))
      moveBy(Offset(10f, 0f))
      release()
    }
    composeTestRule.waitForIdle()
    assertThat(image.fetchSemanticsNode().positionInRoot.x).isLessThan(zoomedImagePosition.x)
    assertThat(image.fetchSemanticsNode().positionInRoot.y).isEqualTo(zoomedImagePosition.y)

    verticalScrollbar.performMouseInput {
      moveTo(center)
      press()
      moveBy(Offset(0f, -5f))
      moveBy(Offset(0f, -5f))
      release()
    }
    composeTestRule.waitForIdle()
    assertThat(image.fetchSemanticsNode().positionInRoot.y).isGreaterThan(zoomedImagePosition.y)

    // Resetting the zoom removes the scrollbars again.
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).performClick()
    composeTestRule.waitForIdle()
    horizontalScrollbar.assertDoesNotExist()
    verticalScrollbar.assertDoesNotExist()
  }

  @Test
  fun clickingScrollbarTrackScrollsToTheClickedSpotOnHighDensityScreens() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalDensity provides Density(2f), LocalScrollbarStyle provides jumpToSpot(LocalScrollbarStyle.current)) {
          MermaidDiagramImage(result, modifier = Modifier.width(200.dp))
        }
      }
    }

    val image = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    // How far (in dp) the viewport is scrolled into the drawn diagram, which starts at the viewport's left edge at the root's origin.
    fun scrollXDp() = -image.fetchSemanticsNode().positionInRoot.x / 2f

    // Zooming in to 0.75x draws the diagram 300dp wide in the 200dp viewport, centered (scrolled 50dp in).
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG).performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG).performClick()
    composeTestRule.waitForIdle()
    assertThat(scrollXDp()).isWithin(1f).of(50f)

    // Pressing the track 8dp (16px at density 2) from its start (left of the thumb) jumps proportionally within the toolbar-shortened
    // track, rather than twice as far as when the scrollbar mixes up dp and pixels.
    val horizontalScrollbar = composeTestRule.onNodeWithTag(MERMAID_HORIZONTAL_SCROLLBAR_TEST_TAG)
    val trackWidthPx = horizontalScrollbar.fetchSemanticsNode().boundsInRoot.width
    val trackStart = Offset(16f, 0f)
    horizontalScrollbar.performMouseInput { moveTo(trackStart.copy(y = centerY)) }
    composeTestRule.waitForIdle()
    horizontalScrollbar.performMouseInput {
      press()
      release()
    }
    composeTestRule.waitForIdle()
    // Account for up to 2dp (4px) of leading track padding in macOS styles; a dp/px mix-up lands around 2x as far (~30-40dp).
    val minExpectedDp = (trackStart.x - 4f) / trackWidthPx * 300f
    val maxExpectedDp = trackStart.x / trackWidthPx * 300f
    assertThat(scrollXDp()).isGreaterThan(minExpectedDp - 1f)
    assertThat(scrollXDp()).isLessThan(maxExpectedDp + 1f)
  }

  @Test
  fun clickingShortenedScrollbarTrackPastThumbScrollsForward() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalScrollbarStyle provides jumpToSpot(LocalScrollbarStyle.current)) {
          // Providing onExpand gives the full 4-button floating toolbar (~111dp wide), shortening the horizontal track to ~89dp in the
          // 200dp viewport.
          MermaidDiagramImage(result, modifier = Modifier.width(200.dp), onExpand = {})
        }
      }
    }

    val image = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    val horizontalScrollbar = composeTestRule.onNodeWithTag(MERMAID_HORIZONTAL_SCROLLBAR_TEST_TAG)
    val zoomIn = composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG)
    fun scrollXDp() = -image.fetchSemanticsNode().positionInRoot.x

    // Zoom 3 steps (0.5x -> 1.6875x): drawn width is 675dp in the 200dp viewport (maxScroll = 475dp, centered at 237.5dp).
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG).performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    repeat(3) {
      zoomIn.performClick()
      composeTestRule.waitForIdle()
    }
    assertThat(scrollXDp()).isWithin(1f).of(237.5f)

    // Scroll right past the ~280dp threshold where unscaled JumpToSpot math (`trackEnd / viewportWidth * contentWidth`) would jump
    // backwards, leaving open track past the thumb (including inside macOS's 2dp track padding).
    val trackWidth = horizontalScrollbar.fetchSemanticsNode().boundsInRoot.width
    horizontalScrollbar.performMouseInput {
      moveTo(center)
      press()
      moveBy(Offset(trackWidth * 0.2f, 0f))
      release()
    }
    composeTestRule.waitForIdle()
    val beforeClickX = scrollXDp()
    assertThat(beforeClickX).isGreaterThan(320f)
    assertThat(beforeClickX).isLessThan(440f)

    // Clicking the far right of the shortened track (past the thumb) must scroll forward to the right edge rather than jumping backwards.
    horizontalScrollbar.performMouseInput {
      moveTo(Offset(right - 6f, centerY))
      press()
      release()
    }
    composeTestRule.waitForIdle()
    assertThat(scrollXDp()).isGreaterThan(beforeClickX)
    assertThat(scrollXDp()).isWithin(1f).of(475f)
  }

  @Test
  fun revealsFadingScrollbarsOnHoverAndKeyboardFocus() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    // macOS-style scrollbars, which stay transparent until something reveals them.
    val fadingStyle = ScrollbarStyle.macOsLight(scrollbarVisibility = ScrollbarVisibility.WhenScrolling.macOs())
    val lingerAndFadeMs =
      (fadingStyle.scrollbarVisibility.lingerDuration + fadingStyle.scrollbarVisibility.thumbColorAnimationDuration).inWholeMilliseconds +
        500L
    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalScrollbarStyle provides fadingStyle) {
          Column {
            MermaidDiagramImage(result, modifier = Modifier.width(200.dp))
            Box(Modifier.size(20.dp).focusable().testTag("other"))
          }
        }
      }
    }

    val viewport = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)
    val horizontalScrollbar = composeTestRule.onNodeWithTag(MERMAID_HORIZONTAL_SCROLLBAR_TEST_TAG)
    val diagram = composeTestRule.onNodeWithContentDescription("Mermaid flowchart diagram")
    val other = composeTestRule.onNodeWithTag("other")

    fun horizontalThumbIsVisible(): Boolean {
      val diagramBounds = diagram.fetchSemanticsNode().boundsInRoot
      val track = horizontalScrollbar.fetchSemanticsNode().boundsInRoot
      // Capture the diagram node rather than onRoot(), since Jewel tooltips open a second root popup when the test clock advances.
      val pixels = diagram.captureToImage().toPixelMap()
      // At 0.75x zoom the thumb covers two-thirds of the track, so it spans track.center.x at every scroll offset.
      val x = (track.center.x - diagramBounds.left).toInt()
      val thumb = pixels[x, (track.center.y - diagramBounds.top).toInt()]
      val diagramPixel = pixels[x, (track.top - 10f - diagramBounds.top).toInt()]
      return thumb != diagramPixel
    }

    fun performDiagramCustomAction(label: String) {
      composeTestRule.runOnIdle {
        diagram.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }.action()
      }
      composeTestRule.waitForIdle()
    }

    // 1. Zooming in while hovered (first composition with keepVisible = true) shows the thumb, and unhovering lets it fade back out.
    viewport.performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG).performClick()
    composeTestRule.waitForIdle()
    assertThat(horizontalThumbIsVisible()).isTrue()

    viewport.performMouseInput { exit() }
    composeTestRule.mainClock.advanceTimeBy(lingerAndFadeMs)
    composeTestRule.waitForIdle()
    assertThat(horizontalThumbIsVisible()).isFalse()

    // Resetting zoom removes the scrollbar so the next scenario starts a fresh unhovered composition.
    performDiagramCustomAction("Reset zoom")
    horizontalScrollbar.assertDoesNotExist()

    // 2. Keyboard zoom while unhovered reveals the fading scrollbar immediately, keeps it visible past the linger duration while
    // keyboard-focused, and fades it out once focus leaves the diagram.
    diagram.requestFocus()
    composeTestRule.waitForIdle()
    diagram.performKeyInput { pressKey(Key.Equals) }
    composeTestRule.waitForIdle()
    horizontalScrollbar.assertExists()
    assertThat(horizontalThumbIsVisible()).isTrue()
    composeTestRule.mainClock.advanceTimeBy(lingerAndFadeMs)
    composeTestRule.waitForIdle()
    assertThat(horizontalThumbIsVisible()).isTrue()

    other.requestFocus()
    composeTestRule.mainClock.advanceTimeBy(lingerAndFadeMs)
    composeTestRule.waitForIdle()
    assertThat(horizontalThumbIsVisible()).isFalse()

    // 3. First composition with keepVisible = false (zoomed via accessibility action while unhovered and unfocused) keeps the thumb hidden
    // until hovered, keeps it visible past the linger duration while hovered, and fades it out again on hover exit.
    performDiagramCustomAction("Reset zoom")
    horizontalScrollbar.assertDoesNotExist()
    performDiagramCustomAction("Zoom in")
    horizontalScrollbar.assertExists()
    assertThat(horizontalThumbIsVisible()).isFalse()

    viewport.performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    assertThat(horizontalThumbIsVisible()).isTrue()
    composeTestRule.mainClock.advanceTimeBy(lingerAndFadeMs)
    composeTestRule.waitForIdle()
    assertThat(horizontalThumbIsVisible()).isTrue()

    viewport.performMouseInput { exit() }
    composeTestRule.mainClock.advanceTimeBy(lingerAndFadeMs)
    composeTestRule.waitForIdle()
    assertThat(horizontalThumbIsVisible()).isFalse()

    // 4. Dragging the thumb keeps scrolling even after the pointer leaves the diagram bounds (toggling keepVisible mid-drag), and fades
    // back out once released outside.
    viewport.performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    val image = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    val beforeDragX = image.fetchSemanticsNode().positionInRoot.x
    horizontalScrollbar.performMouseInput {
      moveTo(center)
      press()
      moveBy(Offset(0f, 40f))
      moveBy(Offset(20f, 0f))
      release()
    }
    composeTestRule.waitForIdle()
    assertThat(image.fetchSemanticsNode().positionInRoot.x).isLessThan(beforeDragX)
    assertThat(horizontalThumbIsVisible()).isTrue()
    composeTestRule.mainClock.advanceTimeBy(lingerAndFadeMs)
    composeTestRule.waitForIdle()
    assertThat(horizontalThumbIsVisible()).isFalse()
  }

  @Test
  fun pressingScrollbarFocusesDiagramForKeyboardShortcuts() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    composeTestRule.setContent {
      StudioTestTheme {
        Column {
          MermaidDiagramImage(result, modifier = Modifier.width(200.dp))
          Box(Modifier.size(20.dp).focusable().testTag("other"))
        }
      }
    }

    val diagram = composeTestRule.onNodeWithContentDescription("Mermaid flowchart diagram")
    val viewport = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)
    val image = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    val horizontalScrollbar = composeTestRule.onNodeWithTag(MERMAID_HORIZONTAL_SCROLLBAR_TEST_TAG)
    val verticalScrollbar = composeTestRule.onNodeWithTag(MERMAID_VERTICAL_SCROLLBAR_TEST_TAG)
    val other = composeTestRule.onNodeWithTag("other")

    viewport.performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG).performClick()
    composeTestRule.waitForIdle()
    horizontalScrollbar.assertExists()
    verticalScrollbar.assertExists()

    // Move focus away, then drag the horizontal scrollbar: the diagram takes focus so arrow keys pan it immediately.
    other.requestFocus()
    composeTestRule.waitForIdle()
    other.assertIsFocused()

    horizontalScrollbar.performMouseInput {
      moveTo(center)
      press()
      moveBy(Offset(10f, 0f))
      release()
    }
    composeTestRule.waitForIdle()
    diagram.assertIsFocused()

    val beforeArrowX = image.fetchSemanticsNode().positionInRoot.x
    diagram.performKeyInput { pressKey(Key.DirectionRight) }
    composeTestRule.waitForIdle()
    assertThat(image.fetchSemanticsNode().positionInRoot.x).isLessThan(beforeArrowX)

    // Move focus away again, then press the vertical scrollbar: the diagram takes focus so Escape resets zoom.
    other.requestFocus()
    composeTestRule.waitForIdle()
    other.assertIsFocused()

    verticalScrollbar.performMouseInput {
      moveTo(center)
      press()
      release()
    }
    composeTestRule.waitForIdle()
    diagram.assertIsFocused()

    diagram.performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()
    horizontalScrollbar.assertDoesNotExist()
    verticalScrollbar.assertDoesNotExist()
  }

  @Test
  fun omitsScrollbarsTooShortToDragBesideTheToolbar() {
    // A wide, short diagram scaled to 0.5x (200x60dp): once zoomed in, it overflows both ways, but beside the toolbar in the bottom-end
    // corner there is no room left for a usable vertical scrollbar.
    val result = MermaidRenderResult.Success(ImageBitmap(800, 240), 400f, 120f, "flowchart")
    composeTestRule.setContent { StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp)) } }

    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG).performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG).performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(MERMAID_HORIZONTAL_SCROLLBAR_TEST_TAG).assertExists()
    composeTestRule.onNodeWithTag(MERMAID_VERTICAL_SCROLLBAR_TEST_TAG).assertDoesNotExist()
  }

  @Test
  fun modifiedScrollOverScrollbarZoomsWithoutPanning() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    composeTestRule.setContent { StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp)) } }

    val diagram = composeTestRule.onNodeWithContentDescription("Mermaid flowchart diagram")
    val viewport = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)
    val image = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    val verticalScrollbar = composeTestRule.onNodeWithTag(MERMAID_VERTICAL_SCROLLBAR_TEST_TAG)
    val zoomIn = composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG)

    viewport.performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    zoomIn.performClick()
    composeTestRule.waitForIdle()
    verticalScrollbar.assertExists()

    // Ctrl + wheel over the vertical scrollbar zooms around the pointer without also panning via the scrollbar's ScrollableState.
    val beforeZoomY = image.fetchSemanticsNode().positionInRoot.y
    val pivotY = verticalScrollbar.fetchSemanticsNode().boundsInRoot.center.y
    verticalScrollbar.performMultiModalInput {
      key { keyDown(Key.CtrlLeft) }
      mouse {
        moveTo(center)
        scroll(-3f)
      }
      key { keyUp(Key.CtrlLeft) }
    }
    composeTestRule.waitForIdle()
    assertThat(diagram.fetchSemanticsNode().config[SemanticsProperties.StateDescription]).isNotEqualTo("Zoomed to 150%")
    val expectedZoomOnlyY = pivotY - (pivotY - beforeZoomY) * scrollZoomFactor(-3f)
    assertThat(image.fetchSemanticsNode().positionInRoot.y).isWithin(1f).of(expectedZoomOnlyY)

    // Even at max zoom (where zooming in is a no-op), Ctrl + wheel over the scrollbar must not pan, whereas plain wheel scrolling pans.
    while (SemanticsProperties.Disabled !in zoomIn.fetchSemanticsNode().config) {
      zoomIn.performClick()
      composeTestRule.waitForIdle()
    }
    zoomIn.assertIsNotEnabled()
    val atMaxZoomY = image.fetchSemanticsNode().positionInRoot.y
    verticalScrollbar.performMultiModalInput {
      key { keyDown(Key.CtrlLeft) }
      mouse {
        moveTo(center)
        scroll(-3f)
      }
      key { keyUp(Key.CtrlLeft) }
    }
    composeTestRule.waitForIdle()
    assertThat(image.fetchSemanticsNode().positionInRoot.y).isEqualTo(atMaxZoomY)

    verticalScrollbar.performMouseInput {
      moveTo(center)
      scroll(-3f)
    }
    composeTestRule.waitForIdle()
    assertThat(image.fetchSemanticsNode().positionInRoot.y).isNotEqualTo(atMaxZoomY)
  }

  /** [style] with [TrackClickBehavior.JumpToSpot], so pressing the track behaves the same on every OS (macOS may page instead). */
  private fun jumpToSpot(style: ScrollbarStyle) =
    ScrollbarStyle(style.colors, style.metrics, TrackClickBehavior.JumpToSpot, style.scrollbarVisibility)

  @Test
  fun keyboardFocusShowsToolbarAndExposesZoomActions() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    composeTestRule.setContent { StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp)) } }

    // The focusable container carries the diagram's description and zoom actions for screen readers.
    val diagram = composeTestRule.onNodeWithContentDescription("Mermaid flowchart diagram")
    assertThat(diagram.customActionLabels()).containsExactly("Zoom in")
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertDoesNotExist()

    // Like `:focus-visible`, focus alone doesn't show the toolbar; keyboard use while focused (e.g., the Tab key that moved focus here)
    // does,
    // so its controls can be discovered without a mouse.
    diagram.requestFocus()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertDoesNotExist()
    diagram.performKeyInput { pressKey(Key.ShiftLeft) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertExists()

    // Pressing the mouse anywhere in the diagram hides keyboard focus indications again.
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG).performMouseInput {
      enter(center)
      click(center)
      exit()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertDoesNotExist()

    diagram.performKeyInput { pressKey(Key.Equals) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsEnabled()
    assertThat(diagram.customActionLabels()).containsExactly("Zoom in", "Zoom out", "Reset zoom")
    assertThat(diagram.fetchSemanticsNode().config[SemanticsProperties.StateDescription]).isEqualTo("Zoomed to 150%")
  }

  @Test
  fun hidesToolbarAtRestOverSmallDiagrams() {
    // A 100x50 diagram shown at full size is too small to carry the toolbar until it is zoomed in.
    val result = MermaidRenderResult.Success(ImageBitmap(200, 100), 100f, 50f, "flowchart")
    composeTestRule.setContent { StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp)) } }

    val viewport = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)
    viewport.performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertDoesNotExist()

    viewport.performMouseInput { doubleClick(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertExists()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsEnabled()
  }

  @Test
  fun expandActionWorksViaToolbarKeyboardAndAccessibilityEvenWithoutFurtherZoom() {
    // At 1x crispScale == fitScale == 1 and image is 200x100 on 1x density -> maxScale is 2x, or with 200x100 bitmap at 2x density max is
    // 1x when image matches drawn pixels * MAX_BITMAP_UPSCALE: use a 100x50 bitmap for a 200x100 diagram so crispScale = 0.5 and
    // maxScale = fitScale = 1 (canZoomIn == false), verifying that onExpand still surfaces the toolbar.
    val result = MermaidRenderResult.Success(ImageBitmap(100, 50), 200f, 100f, "flowchart")
    val expanded = AtomicInteger()
    composeTestRule.setContent {
      StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp), onExpand = { expanded.incrementAndGet() }) }
    }

    val diagram = composeTestRule.onNodeWithContentDescription("Mermaid flowchart diagram")
    assertThat(diagram.customActionLabels()).containsExactly("Expand diagram")

    val viewport = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG)
    viewport.performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_EXPAND_TEST_TAG).performClick()
    assertThat(expanded.get()).isEqualTo(1)

    // Pressing Enter while the diagram container itself has keyboard focus also expands it.
    diagram.requestFocus()
    composeTestRule.waitForIdle()
    diagram.performKeyInput { pressKey(Key.Enter) }
    assertThat(expanded.get()).isEqualTo(2)
  }

  @Test
  fun keyboardActivatingZoomToolbarButtonsKeepsFocusWithoutTriggeringExpand() {
    val result = MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
    val expanded = AtomicInteger()
    composeTestRule.setContent {
      StudioTestTheme { MermaidDiagramImage(result, modifier = Modifier.width(200.dp), onExpand = { expanded.incrementAndGet() }) }
    }

    val diagram = composeTestRule.onNodeWithContentDescription("Mermaid flowchart diagram")
    diagram.requestFocus()
    composeTestRule.waitForIdle()
    diagram.performKeyInput { pressKey(Key.ShiftLeft) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertExists()

    // Tabbing from the diagram container skips disabled "Zoom out" and focuses "Zoom in".
    diagram.performKeyInput { pressKey(Key.Tab) }
    composeTestRule.waitForIdle()
    val zoomInButton = composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG)
    zoomInButton.assertIsFocused()

    // Pressing Enter twice on "Zoom in" zooms twice, keeps focus on "Zoom in", keeps `:focus-visible` toolbar active, and never invokes
    // the container's Enter-to-expand shortcut.
    zoomInButton.performKeyInput { pressKey(Key.Enter) }
    composeTestRule.waitForIdle()
    zoomInButton.assertIsFocused()
    assertThat(diagram.fetchSemanticsNode().config[SemanticsProperties.StateDescription]).isEqualTo("Zoomed to 150%")
    assertThat(expanded.get()).isEqualTo(0)

    zoomInButton.performKeyInput { pressKey(Key.Enter) }
    composeTestRule.waitForIdle()
    zoomInButton.assertIsFocused()
    assertThat(diagram.fetchSemanticsNode().config[SemanticsProperties.StateDescription]).isEqualTo("Zoomed to 225%")
    assertThat(expanded.get()).isEqualTo(0)

    // Activating "Reset zoom" via keyboard disables that button, moving focus cleanly back to the diagram container while keeping the
    // toolbar visible (even without pointer hover).
    zoomInButton.performKeyInput { pressKey(Key.Tab) }
    composeTestRule.waitForIdle()
    val resetButton = composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG)
    resetButton.assertIsFocused()
    resetButton.performKeyInput { pressKey(Key.Enter) }
    composeTestRule.waitForIdle()
    diagram.assertIsFocused()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertExists()
    assertThat(expanded.get()).isEqualTo(0)

    // Pressing a zoom shortcut (`Escape`) while a toolbar button ("Reset zoom") holds keyboard focus also moves focus back to the diagram
    // container before the disabled button drops focus.
    diagram.performKeyInput { pressKey(Key.Equals) }
    composeTestRule.waitForIdle()
    diagram.performKeyInput { pressKey(Key.Tab) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_OUT_TEST_TAG).assertIsFocused()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_OUT_TEST_TAG).performKeyInput {
      pressKey(Key.Tab)
      pressKey(Key.Tab)
    }
    composeTestRule.waitForIdle()
    resetButton.assertIsFocused()
    resetButton.performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()
    diagram.assertIsFocused()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_TOOLBAR_TEST_TAG).assertExists()
    assertThat(expanded.get()).isEqualTo(0)
  }

  @Test
  fun resizingAcrossCachedIntermediateWidthDoesNotSnapBack() {
    val widthAwareRenderer =
      object : MermaidRenderer {
        @Volatile var renderStarted: CompletableDeferred<Unit>? = null
        @Volatile var renderGate: CompletableDeferred<Unit>? = null
        private val cache = HashMap<MermaidRenderRequest, MermaidRenderResult>()

        override fun getCached(request: MermaidRenderRequest): MermaidRenderResult? = synchronized(cache) { cache[request] }

        override suspend fun render(request: MermaidRenderRequest): MermaidRenderResult {
          renderStarted?.complete(Unit)
          renderGate?.await()
          val height =
            when (request.maxWidth) {
              512 -> 100f
              480 -> 180f
              448 -> 160f
              else -> 200f
            }
          return MermaidRenderResult.Success(ImageBitmap(400, height.toInt() * 2), 200f, height, "flowchart").also {
            synchronized(cache) { cache[request] = it }
          }
        }
      }

    var panelWidth by mutableStateOf(512.dp)
    composeTestRule.setContent {
      StudioTestTheme {
        Box(Modifier.width(panelWidth)) {
          val state = rememberMermaidDiagramState("flowchart TD\n  A --> B", widthAwareRenderer, rememberPeleTheme(Color.White), panelWidth)
          if (state is MermaidDiagramState.Rendered) {
            MermaidDiagramImage(state.result)
          }
        }
      }
    }

    waitForDiagram()
    val image = composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG)
    image.assertHeightIsEqualTo(100.dp)

    // Render and cache 448dp (height 160dp), then return to cached 512dp (height 100dp).
    panelWidth = 448.dp
    composeTestRule.waitUntil(5_000) {
      runCatching { image.assertHeightIsEqualTo(160.dp) }.isSuccess
    }
    panelWidth = 512.dp
    composeTestRule.waitUntil(5_000) {
      runCatching { image.assertHeightIsEqualTo(100.dp) }.isSuccess
    }

    // Drag across 480dp (uncached) -> 448dp (cached!) -> 416dp (uncached): park inside the 480dp render so no wall-clock timer races while
    // stepping across 448dp and 416dp, verifying the shown 512dp layout stays up without jumping to 160dp at 448dp, then settles on 416dp.
    val started480 = CompletableDeferred<Unit>()
    val gate480 = CompletableDeferred<Unit>()
    widthAwareRenderer.renderStarted = started480
    widthAwareRenderer.renderGate = gate480
    panelWidth = 480.dp
    composeTestRule.waitUntil(5_000) { started480.isCompleted }
    image.assertHeightIsEqualTo(100.dp)

    panelWidth = 448.dp
    composeTestRule.waitForIdle()
    image.assertHeightIsEqualTo(100.dp)

    panelWidth = 416.dp
    composeTestRule.waitForIdle()
    image.assertHeightIsEqualTo(100.dp)

    widthAwareRenderer.renderGate = null
    gate480.complete(Unit)
    composeTestRule.waitUntil(5_000) {
      runCatching { image.assertHeightIsEqualTo(200.dp) }.isSuccess
    }
  }

  @Test
  fun compositesTransparentDiagramOverOpaqueBackgroundForClipboard() {
    val transparent = ImageBitmap(4, 4)
    val opaque = MermaidRasterizer.toOpaqueImage(transparent, 0x1E1F22)
    assertThat(opaque.width).isEqualTo(4)
    assertThat(opaque.height).isEqualTo(4)
    assertThat(opaque.getRGB(2, 2) and 0xFFFFFF).isEqualTo(0x1E1F22)
  }

  private fun SemanticsNodeInteraction.customActionLabels(): List<String> =
    fetchSemanticsNode().config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.map { it.label }
}
