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

import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class MermaidZoomTest {
  @Test
  fun restsAtFitScaleAndCentersHorizontally() {
    val state = MermaidZoomState()
    // A 100x400 diagram scaled to 0.75 (75x300) inside a 300x300 container.
    state.updateGeometry(naturalWidth = 100f, naturalHeight = 400f, viewportWidth = 300f, viewportHeight = 300f, fitScale = 0.75f)

    assertThat(state.isZoomed).isFalse()
    assertThat(state.scale).isWithin(0.001f).of(0.75f)
    assertThat(state.drawnLeftDp).isWithin(0.01f).of(112.5f)
    assertThat(state.drawnTopDp).isWithin(0.01f).of(0f)
  }

  @Test
  fun centersVerticallyWhenRequested() {
    val state = MermaidZoomState(centerVertically = true)
    // A 200x100 diagram at 1x inside a 400x300 dialog viewport.
    state.updateGeometry(naturalWidth = 200f, naturalHeight = 100f, viewportWidth = 400f, viewportHeight = 300f, fitScale = 1f)

    assertThat(state.drawnLeftDp).isWithin(0.01f).of(100f)
    assertThat(state.drawnTopDp).isWithin(0.01f).of(100f)
  }

  @Test
  fun zoomsAroundPivotKeepingDiagramPointUnderCursorFixed() {
    val state = MermaidZoomState()
    state.updateGeometry(naturalWidth = 400f, naturalHeight = 200f, viewportWidth = 200f, viewportHeight = 100f, fitScale = 0.5f)

    // Pivot at (50, 25) in viewport dp corresponds to (100, 50) in natural diagram coordinates at scale 0.5.
    val pivot = Offset(50f, 25f)
    state.zoomTo(2f, pivot)

    assertThat(state.isZoomed).isTrue()
    assertThat(state.scale).isWithin(0.001f).of(2f)
    // At scale 2, natural point (100, 50) should still appear at viewport (50, 25): pan + pivot / scale == (100, 50).
    assertThat(state.panX + (pivot.x / state.scale)).isWithin(0.01f).of(100f)
    assertThat(state.panY + (pivot.y / state.scale)).isWithin(0.01f).of(50f)
  }

  @Test
  fun clampsPanToDiagramEdgesAndSettlesBackToFit() {
    val state = MermaidZoomState()
    state.updateGeometry(naturalWidth = 200f, naturalHeight = 100f, viewportWidth = 200f, viewportHeight = 100f, fitScale = 1f)

    state.zoomTo(2f)
    assertThat(state.isZoomed).isTrue()
    // At 2x inside 200x100, view is 100x50 centered at pan=(50, 25).
    assertThat(state.panX).isWithin(0.01f).of(50f)
    assertThat(state.panY).isWithin(0.01f).of(25f)

    // Dragging far right/down stops at top-left edge (0, 0).
    state.panBy(500f, 500f)
    assertThat(state.panX).isWithin(0.01f).of(0f)
    assertThat(state.panY).isWithin(0.01f).of(0f)

    // Dragging far left/up stops at bottom-right edge (200 - 100 = 100, 100 - 50 = 50).
    state.panBy(-500f, -500f)
    assertThat(state.panX).isWithin(0.01f).of(100f)
    assertThat(state.panY).isWithin(0.01f).of(50f)

    // Zooming back down to fitScale settles cleanly.
    state.zoomTo(1f)
    assertThat(state.isZoomed).isFalse()
    assertThat(state.panX).isWithin(0.01f).of(0f)
    assertThat(state.panY).isWithin(0.01f).of(0f)
  }

  @Test
  fun toggleZoomEnlargesAndResets() {
    val state = MermaidZoomState()
    state.updateGeometry(naturalWidth = 600f, naturalHeight = 200f, viewportWidth = 200f, viewportHeight = 66.67f, fitScale = 1f / 3f)

    // Since fitScale is 1/3, toggleZoom enlarges all the way to 1x natural size (max(1, 2/3) = 1).
    state.toggleZoom()
    assertThat(state.isZoomed).isTrue()
    assertThat(state.scale).isWithin(0.001f).of(1f)

    state.toggleZoom()
    assertThat(state.isZoomed).isFalse()
    assertThat(state.scale).isWithin(0.001f).of(1f / 3f)
  }

  @Test
  fun capsZoomAtMaxScale() {
    val state = MermaidZoomState()
    state.updateGeometry(naturalWidth = 200f, naturalHeight = 100f, viewportWidth = 200f, viewportHeight = 100f, fitScale = 1f)

    state.zoomTo(100f)
    assertThat(state.scale).isWithin(0.001f).of(state.maxScale)
    assertThat(state.canZoomIn).isFalse()
  }

  @Test
  fun capsZoomAtBitmapResolution() {
    val state = MermaidZoomState()
    // The bitmap is crisp up to natural size (crispScale 1), so zooming stops at MAX_BITMAP_UPSCALE times that rather than at 3x.
    state.updateGeometry(400f, 200f, viewportWidth = 200f, viewportHeight = 100f, fitScale = 0.5f, crispScale = 1f)
    assertThat(state.maxScale).isWithin(0.001f).of(MAX_BITMAP_UPSCALE)

    state.zoomTo(100f)
    assertThat(state.scale).isWithin(0.001f).of(MAX_BITMAP_UPSCALE)
    assertThat(state.canZoomIn).isFalse()
  }

  @Test
  fun disablesZoomWhenBitmapIsAlreadyMagnifiedAtRest() {
    val state = MermaidZoomState()
    // A huge diagram rasterized at a quarter of the screen resolution has nothing more to show when zoomed.
    state.updateGeometry(200f, 100f, viewportWidth = 200f, viewportHeight = 100f, fitScale = 1f, crispScale = 0.25f)

    assertThat(state.maxScale).isWithin(0.001f).of(1f)
    assertThat(state.canZoomIn).isFalse()
    state.zoomIn()
    assertThat(state.isZoomed).isFalse()
  }

  @Test
  fun mapsZoomedViewportToScrollbarPixelsAndScrollsWithinBounds() = runTest {
    val state = MermaidZoomState()
    state.updateGeometry(naturalWidth = 200f, naturalHeight = 100f, viewportWidth = 200f, viewportHeight = 100f, fitScale = 1f)
    // At density 2, every dp is 2 pixels.
    val horizontal = MermaidZoomScrollbarAdapter(state, isVertical = false, density = 2f)
    val vertical = MermaidZoomScrollbarAdapter(state, isVertical = true, density = 2f)

    // At rest the diagram exactly fits, so there is nothing to scroll.
    assertThat(state.canScrollHorizontally).isFalse()
    assertThat(state.canScrollVertically).isFalse()
    assertThat(horizontal.scrollOffset).isWithin(0.01).of(0.0)

    // At 2x the diagram is drawn 400x200dp in the 200x100dp viewport, centered at pan (50, 25), i.e. scrolled (100, 50)dp into it.
    state.zoomTo(2f)
    assertThat(state.canScrollHorizontally).isTrue()
    assertThat(state.canScrollVertically).isTrue()
    assertThat(horizontal.contentSize).isWithin(0.01).of(800.0)
    assertThat(horizontal.viewportSize).isWithin(0.01).of(400.0)
    assertThat(horizontal.scrollOffset).isWithin(0.01).of(200.0)
    assertThat(vertical.contentSize).isWithin(0.01).of(400.0)
    assertThat(vertical.viewportSize).isWithin(0.01).of(200.0)
    assertThat(vertical.scrollOffset).isWithin(0.01).of(100.0)

    // Scrolling pans the diagram, and stops at its edges like drag-to-pan.
    horizontal.scrollTo(300.0)
    assertThat(state.panX).isWithin(0.01f).of(75f)
    assertThat(horizontal.scrollOffset).isWithin(0.01).of(300.0)
    horizontal.scrollTo(2000.0)
    assertThat(horizontal.scrollOffset).isWithin(0.01).of(400.0)
    assertThat(state.panX).isWithin(0.01f).of(100f)
    vertical.scrollTo(-10.0)
    assertThat(state.panY).isWithin(0.01f).of(0f)

    // Incremental scrolling (as with a mouse wheel over the track) reports how far it actually scrolled.
    assertThat(vertical.scrollBy(60f)).isWithin(0.01f).of(60f)
    assertThat(state.panY).isWithin(0.01f).of(15f)
    assertThat(vertical.scrollBy(1000f)).isWithin(0.01f).of(140f)
    assertThat(horizontal.scrollBy(40f)).isWithin(0.01f).of(0f)

    // Once reset, scrolling no longer moves the diagram.
    state.reset()
    horizontal.scrollTo(100.0)
    assertThat(state.panX).isWithin(0.01f).of(0f)
    assertThat(state.canScrollHorizontally).isFalse()
  }

  @Test
  fun scalesAdapterMetricsForShortenedTrackWhileKeepingScrollByUnscaled() = runTest {
    val state = MermaidZoomState()
    // 200x100 viewport, 100dp reserved for a toolbar -> shortened horizontal track is 100dp (trackScale = 0.5). At 3x zoom the diagram is
    // 600dp wide (maxScroll = 400dp = 800px at density 2, centered at scrollXDp = 200dp = 400px).
    state.updateGeometry(naturalWidth = 200f, naturalHeight = 100f, viewportWidth = 200f, viewportHeight = 100f, fitScale = 1f)
    state.zoomTo(3f)

    val adapter = MermaidZoomScrollbarAdapter(state, isVertical = false, density = 2f, reservedDp = 100f)
    assertThat(adapter.viewportSize).isWithin(0.01).of(200.0)
    assertThat(adapter.contentSize).isWithin(0.01).of(600.0)
    assertThat(adapter.scrollOffset).isWithin(0.01).of(200.0)
    // Thumb proportion (viewport / content) and scroll fraction (scrollOffset / maxScrollOffset) stay invariant.
    assertThat(adapter.viewportSize / adapter.contentSize).isWithin(0.001).of(1.0 / 3.0)
    assertThat(adapter.scrollOffset / (adapter.contentSize - adapter.viewportSize)).isWithin(0.001).of(0.5)

    // NextPage (`scrollOffset + viewportSize`) advances by one full diagram viewport (200dp -> scrollXDp = 400dp, max edge).
    adapter.scrollTo(adapter.scrollOffset + adapter.viewportSize)
    assertThat(state.scrollXDp).isWithin(0.01f).of(400f)

    // JumpToSpot click at 25% of the shortened track (`offset = 50px` of `200px`) lands at 25% of content (150dp).
    adapter.scrollTo((50.0 / adapter.viewportSize) * adapter.contentSize)
    assertThat(state.scrollXDp).isWithin(0.01f).of(150f)

    // Mouse-wheel scrollBy remains in unscaled viewport pixels (+60px = +30dp at density 2).
    assertThat(adapter.scrollBy(60f)).isWithin(0.01f).of(60f)
    assertThat(state.scrollXDp).isWithin(0.01f).of(180f)

    // Degenerate reserved values fall back safely to unscaled metrics.
    for (badReserved in listOf(-10f, 200f, 250f, Float.NaN)) {
      val fallback = MermaidZoomScrollbarAdapter(state, isVertical = false, density = 2f, reservedDp = badReserved)
      assertThat(fallback.viewportSize).isWithin(0.01).of(400.0)
    }
  }

  @Test
  fun ignoresNonFiniteScrollOffsets() {
    val state = MermaidZoomState()
    state.updateGeometry(naturalWidth = 200f, naturalHeight = 100f, viewportWidth = 200f, viewportHeight = 100f, fitScale = 1f)
    state.zoomTo(2f)

    // A degenerate scrollbar (say, one with no room for its thumb to move) can compute NaN offsets; they must not corrupt the pan.
    state.scrollXTo(Float.NaN)
    state.scrollYTo(Float.POSITIVE_INFINITY)
    assertThat(state.panX).isWithin(0.01f).of(50f)
    assertThat(state.panY).isWithin(0.01f).of(25f)
  }

  @Test
  fun onlyScrollsAlongAxesWhereTheZoomedDiagramOverflows() {
    val state = MermaidZoomState()
    // A wide 400x50 diagram scaled to 0.5 (200x25) in a 200x100 viewport; at 1x it is 400x50, still shorter than the viewport.
    state.updateGeometry(naturalWidth = 400f, naturalHeight = 50f, viewportWidth = 200f, viewportHeight = 100f, fitScale = 0.5f)
    state.zoomTo(1f)

    assertThat(state.canScrollHorizontally).isTrue()
    assertThat(state.canScrollVertically).isFalse()
    assertThat(state.scrollYDp).isWithin(0.01f).of(0f)
  }

  @Test
  fun computesBoundedScrollZoomFactors() {
    assertThat(scrollZoomFactor(0f)).isEqualTo(1f)
    assertThat(scrollZoomFactor(Float.NaN)).isEqualTo(1f)
    assertThat(scrollZoomFactor(-2f)).isGreaterThan(1f)
    assertThat(scrollZoomFactor(2f)).isLessThan(1f)
    // Extreme scroll spikes are clamped to 6 ticks per event.
    assertThat(scrollZoomFactor(-100f)).isWithin(0.001f).of(scrollZoomFactor(-6f))
    assertThat(scrollZoomFactor(100f)).isWithin(0.001f).of(scrollZoomFactor(6f))
  }
}
