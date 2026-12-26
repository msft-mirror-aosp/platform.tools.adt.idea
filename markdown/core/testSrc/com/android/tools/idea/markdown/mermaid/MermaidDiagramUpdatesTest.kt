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

import androidx.compose.ui.graphics.ImageBitmap
import com.google.common.truth.Truth.assertThat
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Tests [updateMermaidDiagram], in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTime::class)
@RunWith(JUnit4::class)
class MermaidDiagramUpdatesTest {
  /**
   * Takes [RENDER_TIME] per render. Like a source being streamed in mid-edge, a source ending in `-` is invalid; anything else renders.
   * Results are only cached when [caching]. Sources in [quick] [can be rendered quickly][MermaidRenderer.canRenderQuickly].
   */
  private class FakeRenderer(
    private val clock: () -> Long,
    private val caching: Boolean = false,
    private val quick: Set<String> = emptySet(),
  ) : MermaidRenderer {
    /** The source and (virtual) start time of each render. */
    val renders = mutableListOf<Pair<String, Long>>()
    /** The sources of the discarded requests. */
    val discarded = mutableListOf<String>()
    private val cache = HashMap<MermaidRenderRequest, MermaidRenderResult>()

    override fun getCached(request: MermaidRenderRequest): MermaidRenderResult? = if (caching) cache[request] else null

    override fun canRenderQuickly(request: MermaidRenderRequest): Boolean = request.source in quick

    override fun discard(request: MermaidRenderRequest) {
      discarded += request.source
      cache.remove(request)
    }

    override suspend fun render(request: MermaidRenderRequest): MermaidRenderResult {
      renders += request.source to clock()
      delay(if (request.source in quick) QUICK_RENDER_TIME else RENDER_TIME)
      val result =
        if (request.source.endsWith("-")) MermaidRenderResult.Failure("Bad: ${request.source}")
        else MermaidRenderResult.Success(image, 1f, 1f, "flowchart")
      cache[request] = result
      return result
    }
  }

  private val requests = MutableStateFlow(request(VALID))
  private val states = mutableListOf<MermaidDiagramState>()

  private fun TestScope.startUpdates(renderer: MermaidRenderer) {
    backgroundScope.launch { updateMermaidDiagram(requests, renderer, testScheduler.timeSource) { states += it } }
  }

  /** Starts rendering [VALID] and waits until it is shown. */
  private fun TestScope.showValidDiagram(renderer: MermaidRenderer) {
    requests.value = request(VALID)
    startUpdates(renderer)
    advanceTimeBy(SETTLE_TIME + RENDER_TIME + 1.milliseconds)
    assertThat(states.single()).isInstanceOf(MermaidDiagramState.Rendered::class.java)
  }

  private fun stream(text: String) {
    requests.value = request(requests.value.source + text)
  }

  @Test
  fun keepsTheSourceUntilItSettles() = runTest {
    val renderer = FakeRenderer({ currentTime })
    requests.value = request("flowchart TD")
    startUpdates(renderer)

    // Lines streamed in faster than SETTLE_TIME are not rendered...
    for (line in listOf("\n  A --> B", "\n  B --> C", "\n  C --> D")) {
      advanceTimeBy(SETTLE_TIME / 2)
      stream(line)
    }
    advanceTimeBy(SETTLE_TIME / 2)
    assertThat(renderer.renders).isEmpty()
    assertThat(states).isEmpty()

    // ...until the source stops changing.
    advanceTimeBy(SETTLE_TIME + RENDER_TIME)
    assertThat(renderer.renders.map { it.first }).containsExactly("flowchart TD\n  A --> B\n  B --> C\n  C --> D")
    assertThat(states.single()).isInstanceOf(MermaidDiagramState.Rendered::class.java)
  }

  @Test
  fun keepsAShownDiagramUpToDateAtALimitedRate() = runTest {
    val renderer = FakeRenderer({ currentTime })
    showValidDiagram(renderer)

    // A line every 50 ms for two seconds.
    repeat(40) { i ->
      stream("\n  N$i --> M$i")
      advanceTimeBy(50.milliseconds)
    }
    advanceTimeBy(2.seconds)

    // The diagram grows while the text streams in, but renders start at least MIN_RENDER_INTERVAL after the previous one ended...
    val starts = renderer.renders.map { it.second }
    assertThat(starts.size).isAtLeast(5)
    for ((previous, next) in starts.zipWithNext()) {
      assertThat(next - previous).isAtLeast((RENDER_TIME + MIN_RENDER_INTERVAL).inWholeMilliseconds)
    }
    assertThat(states).hasSize(starts.size)
    // ...and the final source is always rendered.
    assertThat(renderer.renders.last().first).isEqualTo(requests.value.source)
  }

  @Test
  fun keepsTheDiagramWhileTheSourceIsBrieflyInvalid() = runTest {
    val renderer = FakeRenderer({ currentTime })
    showValidDiagram(renderer)

    stream("\n  B -")
    advanceTimeBy(MIN_RENDER_INTERVAL + RENDER_TIME + FAILURE_GRACE_TIME / 2)
    assertThat(renderer.renders.last().first).isEqualTo("$VALID\n  B -")
    stream("-> C")
    advanceTimeBy(2.seconds)

    assertThat(renderer.renders.last().first).isEqualTo("$VALID\n  B --> C")
    assertThat(states).hasSize(2)
    assertThat(states).doesNotContain(MermaidDiagramState.Failed("Bad: $VALID\n  B -"))
  }

  @Test
  fun showsAnErrorOnceTheSourceStaysInvalid() = runTest {
    val renderer = FakeRenderer({ currentTime })
    showValidDiagram(renderer)

    stream("\n  B -")
    advanceTimeBy(MIN_RENDER_INTERVAL + RENDER_TIME + FAILURE_GRACE_TIME - 10.milliseconds)
    assertThat(states.last()).isInstanceOf(MermaidDiagramState.Rendered::class.java)

    advanceTimeBy(20.milliseconds)
    assertThat(states.last()).isEqualTo(MermaidDiagramState.Failed("Bad: $VALID\n  B -"))
  }

  @Test
  fun showsNoErrorsWhileTextIsStreamedIntoAnInvalidDiagram() = runTest {
    val renderer = FakeRenderer({ currentTime })
    requests.value = request("flowchart TD\n  A -")
    startUpdates(renderer)

    // Each pause is long enough to render, but the source changes again before an error would be shown.
    repeat(3) {
      advanceTimeBy(SETTLE_TIME + RENDER_TIME + 100.milliseconds)
      stream("-")
    }
    assertThat(renderer.renders).hasSize(3)
    assertThat(states).isEmpty()

    // Once it stops changing, the error is shown.
    advanceTimeBy(SETTLE_TIME + RENDER_TIME + FAILURE_GRACE_TIME + 1.milliseconds)
    assertThat(states.single()).isEqualTo(MermaidDiagramState.Failed("Bad: flowchart TD\n  A ----"))
  }

  @Test
  fun updatesAnErrorThatIsAlreadyShown() = runTest {
    val renderer = FakeRenderer({ currentTime })
    requests.value = request("flowchart TD\n  A -")
    startUpdates(renderer)
    advanceTimeBy(SETTLE_TIME + RENDER_TIME + FAILURE_GRACE_TIME + 1.milliseconds)
    assertThat(states.single()).isEqualTo(MermaidDiagramState.Failed("Bad: flowchart TD\n  A -"))

    stream("-")
    advanceTimeBy(RENDER_TIME + 1.milliseconds)
    assertThat(states.last()).isEqualTo(MermaidDiagramState.Failed("Bad: flowchart TD\n  A --"))
  }

  @Test
  fun usesCachedResultsImmediately() = runTest {
    val renderer = FakeRenderer({ currentTime }, caching = true)
    showValidDiagram(renderer)

    // Another view of the same diagram, or this one scrolled back into view, shows it without waiting or rendering again.
    val otherStates = mutableListOf<MermaidDiagramState>()
    backgroundScope.launch {
      updateMermaidDiagram(MutableStateFlow(request(VALID)), renderer, testScheduler.timeSource) { otherStates += it }
    }
    runCurrent()
    assertThat(otherStates.single()).isInstanceOf(MermaidDiagramState.Rendered::class.java)
    assertThat(renderer.renders).hasSize(1)
  }

  @Test
  fun rendersQuicklyRenderableRequestsWithoutSettling() = runTest {
    // As when a diagram is scrolled back into view after its image (but not its layout) was evicted from the cache.
    val renderer = FakeRenderer({ currentTime }, quick = setOf(VALID))
    requests.value = request(VALID)
    startUpdates(renderer)

    advanceTimeBy(QUICK_RENDER_TIME + 1.milliseconds)
    assertThat(renderer.renders.single()).isEqualTo(VALID to 0L)
    assertThat(states.single()).isInstanceOf(MermaidDiagramState.Rendered::class.java)
  }

  @Test
  fun discardsResultsForSupersededSources() = runTest {
    val renderer = FakeRenderer({ currentTime }, caching = true)
    showValidDiagram(renderer)

    // A line arrives while each render is in progress...
    repeat(3) { i ->
      stream("\n  N$i --> M$i")
      advanceTimeBy(MIN_RENDER_INTERVAL + RENDER_TIME / 2)
    }
    advanceTimeBy(2.seconds)

    // ...so all of them but the last are discarded from the cache, although each was shown.
    val rendered = renderer.renders.map { it.first }
    assertThat(renderer.discarded).isNotEmpty()
    assertThat(renderer.discarded).containsNoneOf(VALID, requests.value.source)
    assertThat(rendered).containsAllIn(renderer.discarded)
    assertThat(states).hasSize(rendered.size)
    assertThat(renderer.getCached(requests.value)).isNotNull()
  }

  @Test
  fun discardsResultsForSupersededWidths() = runTest {
    val renderer = FakeRenderer({ currentTime }, caching = true)
    showValidDiagram(renderer)

    // The panel is resized across several width buckets while each render is in progress...
    for (width in listOf(640, 576, 512)) {
      requests.value = request(VALID, maxWidth = width)
      advanceTimeBy(MIN_RENDER_INTERVAL + RENDER_TIME / 2)
    }
    advanceTimeBy(2.seconds)

    // ...so the intermediate widths are discarded from the cache, but the original and final ones are kept.
    assertThat(renderer.discarded).isNotEmpty()
    assertThat(renderer.getCached(request(VALID))).isNotNull()
    assertThat(renderer.getCached(requests.value)).isNotNull()
    assertThat(renderer.getCached(request(VALID, maxWidth = 640))).isNull()
  }

  @Test
  fun waitsForTheWidthToSettleBeforeRelayingOut() = runTest {
    val renderer = FakeRenderer({ currentTime })
    showValidDiagram(renderer)
    val rendersBefore = renderer.renders.size

    // The panel is resized across several width buckets faster than RESIZE_SETTLE_TIME...
    for (width in listOf(640, 608, 576, 544, 512)) {
      requests.value = request(VALID, maxWidth = width)
      advanceTimeBy(RESIZE_SETTLE_TIME / 2)
    }
    assertThat(renderer.renders).hasSize(rendersBefore)

    // ...so the diagram is only laid out again once, for the final width.
    advanceTimeBy(RESIZE_SETTLE_TIME + RENDER_TIME)
    assertThat(renderer.renders).hasSize(rendersBefore + 1)
    assertThat(states).hasSize(2)
  }

  @Test
  fun waitsForResizeToSettleEvenAcrossCachedIntermediateWidths() = runTest {
    val renderer = FakeRenderer({ currentTime }, caching = true)
    val publishedWidths = mutableListOf<Int?>()
    requests.value = request(VALID, maxWidth = 640)
    backgroundScope.launch {
      updateMermaidDiagram(
        requests = requests,
        renderer = renderer,
        timeSource = testScheduler.timeSource,
        onPublishedRequest = { publishedWidths += it.maxWidth },
      ) {
        states += it
      }
    }
    advanceTimeBy(SETTLE_TIME + RENDER_TIME + 1.milliseconds)
    assertThat(publishedWidths).containsExactly(640)

    // Populate the cache at 576, then settle back at 640 so both 640 and 576 are cached.
    requests.value = request(VALID, maxWidth = 576)
    advanceTimeBy(MIN_RENDER_INTERVAL + RESIZE_SETTLE_TIME + RENDER_TIME + 1.milliseconds)
    requests.value = request(VALID, maxWidth = 640)
    advanceTimeBy(RESIZE_SETTLE_TIME + 1.milliseconds)
    assertThat(publishedWidths).containsExactly(640, 576, 640).inOrder()
    val rendersBeforeDrag = renderer.renders.size

    // Dragging across 608 (uncached) -> 576 (cached) -> 544 (uncached) faster than RESIZE_SETTLE_TIME must not publish 576 mid-drag or
    // evict 576 from the cache.
    for (width in listOf(608, 576, 544)) {
      requests.value = request(VALID, maxWidth = width)
      advanceTimeBy(RESIZE_SETTLE_TIME / 2)
    }
    assertThat(publishedWidths).containsExactly(640, 576, 640).inOrder()
    assertThat(renderer.renders).hasSize(rendersBeforeDrag)
    assertThat(renderer.getCached(request(VALID, maxWidth = 576))).isNotNull()

    // Once the drag stops on 544, only 544 is rendered and published.
    advanceTimeBy(MIN_RENDER_INTERVAL + RESIZE_SETTLE_TIME + RENDER_TIME + 1.milliseconds)
    assertThat(publishedWidths).containsExactly(640, 576, 640, 544).inOrder()
    assertThat(renderer.renders).hasSize(rendersBeforeDrag + 1)

    // Resizing back onto cached 576 also waits for RESIZE_SETTLE_TIME, then uses the cached result without rendering again.
    requests.value = request(VALID, maxWidth = 576)
    advanceTimeBy(RESIZE_SETTLE_TIME / 2)
    assertThat(publishedWidths).containsExactly(640, 576, 640, 544).inOrder()
    advanceTimeBy(RESIZE_SETTLE_TIME + 1.milliseconds)
    assertThat(publishedWidths).containsExactly(640, 576, 640, 544, 576).inOrder()
    assertThat(renderer.renders).hasSize(rendersBeforeDrag + 1)
  }

  @Test
  fun showsAnErrorWhenTheSourceBrieflyChangesAndChangesBack() = runTest {
    val renderer = FakeRenderer({ currentTime })
    showValidDiagram(renderer)
    stream("\n  B -")
    val invalid = requests.value
    // The invalid source has rendered, and its error is waiting out FAILURE_GRACE_TIME...
    advanceTimeBy(MIN_RENDER_INTERVAL + RENDER_TIME + FAILURE_GRACE_TIME / 2)
    assertThat(renderer.renders.last().first).isEqualTo(invalid.source)

    // ...when the source changes, and changes back before the change is handled.
    requests.value = request("$VALID\n  B --> C")
    runCurrent()
    requests.value = invalid
    advanceTimeBy(5.seconds)

    assertThat(states.last()).isEqualTo(MermaidDiagramState.Failed("Bad: ${invalid.source}"))
  }

  companion object {
    private const val VALID = "flowchart TD\n  A --> B"
    private val RENDER_TIME = 50.milliseconds
    private val QUICK_RENDER_TIME = 5.milliseconds
    private val image by lazy { ImageBitmap(1, 1) }

    private fun request(source: String, maxWidth: Int? = null) = MermaidRenderRequest(source, PeleTheme.LIGHT, 1f, maxWidth)
  }
}
