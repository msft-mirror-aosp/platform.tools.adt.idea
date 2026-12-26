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

import androidx.compose.ui.graphics.toAwtImage
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class MermaidRendererTest {
  private val svgRenders = AtomicInteger()
  private val renderer =
    DefaultMermaidRenderer(
      renderSvg = { source, maxWidth ->
        svgRenders.incrementAndGet()
        PeleEngine.render(source, maxWidth)
      }
    )

  @Test
  fun rendersAndRasterizesAtScale() = runBlocking {
    val request = MermaidRenderRequest("flowchart LR\n  A[Start] --> B[End]", PeleTheme.LIGHT, scale = 2f)

    val result = renderer.render(request)

    assertThat(result).isInstanceOf(MermaidRenderResult.Success::class.java)
    result as MermaidRenderResult.Success
    assertThat(result.diagramType).isEqualTo("flowchart")
    assertThat(result.image.width.toFloat()).isWithin(1f).of(result.width * 2)
    assertThat(result.image.height.toFloat()).isWithin(1f).of(result.height * 2)
    assertThat(countOpaquePixels(result)).isGreaterThan(100)
  }

  @Test
  fun cachesResults() = runBlocking {
    val request = MermaidRenderRequest("flowchart LR\n  A --> B", PeleTheme.LIGHT, scale = 1f)
    assertThat(renderer.getCached(request)).isNull()

    val first = renderer.render(request)

    assertThat(renderer.getCached(request)).isSameAs(first)
    assertThat(renderer.render(request)).isSameAs(first)
    // A different theme re-rasterizes the cached SVG rather than rendering it again.
    assertThat(renderer.canRenderQuickly(request.copy(theme = PeleTheme.DARK))).isTrue()
    val dark = renderer.render(request.copy(theme = PeleTheme.DARK))
    assertThat(dark).isInstanceOf(MermaidRenderResult.Success::class.java)
    assertThat(dark).isNotSameAs(first)
    assertThat(svgRenders.get()).isEqualTo(1)
    renderer.render(request.copy(source = "flowchart LR\n  C --> D"))
    assertThat(svgRenders.get()).isEqualTo(2)
  }

  @Test
  fun reportsInvalidDiagrams() = runBlocking {
    val result = renderer.render(MermaidRenderRequest("flowchart LR\n  A -->", PeleTheme.LIGHT, 1f))
    assertThat(result).isInstanceOf(MermaidRenderResult.Failure::class.java)
    assertThat((result as MermaidRenderResult.Failure).message).isNotEmpty()
  }

  @Test
  fun reportsRendererCrashesOnce() = runBlocking {
    val attempts = AtomicInteger()
    val broken =
      DefaultMermaidRenderer(
        renderSvg = { _, _ ->
          attempts.incrementAndGet()
          throw IndexOutOfBoundsException("bug in Pele")
        }
      )
    val request = MermaidRenderRequest("flowchart LR\n  A --> B", PeleTheme.LIGHT, 1f)

    val failure = broken.render(request)

    assertThat(failure).isInstanceOf(MermaidRenderResult.Failure::class.java)
    assertThat((failure as MermaidRenderResult.Failure).message).contains("bug in Pele")
    // It would fail the same way again, so the failure is cached, also for other themes.
    assertThat(broken.getCached(request)).isEqualTo(failure)
    assertThat(broken.render(request.copy(theme = PeleTheme.DARK))).isEqualTo(failure)
    assertThat(attempts.get()).isEqualTo(1)
  }

  @Test
  fun boundsTheImageCacheByPixels() = runBlocking {
    val small = DefaultMermaidRenderer(imageCacheMaxPixels = 1)
    val first = MermaidRenderRequest("flowchart LR\n  A --> B", PeleTheme.LIGHT, 1f)
    val second = first.copy(source = "flowchart LR\n  C --> D")
    assertThat(small.canRenderQuickly(first)).isFalse()
    small.render(first)
    assertThat(small.getCached(first)).isNotNull()
    small.render(second)
    // Over the budget, the least recently used images are dropped, but the newest one is kept; the SVG for [first] is still cached.
    assertThat(small.getCached(first)).isNull()
    assertThat(small.canRenderQuickly(first)).isTrue()
    assertThat(small.getCached(second)).isNotNull()

    small.discard(second)
    assertThat(small.getCached(second)).isNull()
    assertThat(small.canRenderQuickly(second)).isFalse()
  }

  @Test
  fun themesTheOutput() = runBlocking {
    val source = "flowchart LR\n  A[Start] --> B[End]"
    val light = renderer.render(MermaidRenderRequest(source, PeleTheme.LIGHT, 1f)) as MermaidRenderResult.Success
    val red = renderer.render(MermaidRenderRequest(source, PeleTheme.LIGHT.copy(surface = "#ff0000"), 1f)) as MermaidRenderResult.Success
    assertThat(countPixels(red) { (it shr 16 and 0xff) > 200 && (it shr 8 and 0xff) < 50 && (it and 0xff) < 50 })
      .isGreaterThan(countPixels(light) { (it shr 16 and 0xff) > 200 && (it shr 8 and 0xff) < 50 && (it and 0xff) < 50 } + 100)
  }

  @Test
  fun passesMaxWidthAndCachesPerWidth() = runBlocking {
    val source = "gantt\n  dateFormat YYYY-MM-DD\n  section S\n  Task :a1, 2026-01-01, 5d"
    val wide = renderer.render(MermaidRenderRequest(source, PeleTheme.LIGHT, 1f, maxWidth = 700)) as MermaidRenderResult.Success
    val narrow = renderer.render(MermaidRenderRequest(source, PeleTheme.LIGHT, 1f, maxWidth = 320)) as MermaidRenderResult.Success

    assertThat(narrow.width).isLessThan(wide.width)
    assertThat(svgRenders.get()).isEqualTo(2)
    assertThat(renderer.canRenderQuickly(MermaidRenderRequest(source, PeleTheme.DARK, 1f, maxWidth = 320))).isTrue()
  }

  @Test
  fun rendersAndRasterizesConcurrently() = runBlocking {
    val diagrams =
      listOf(
        """
        flowchart TD
          args["cli-args (CLI flags)"] --> core["core-lib (Slabs, CSR)"]
          core --> frontend["lang-frontend (Frontend)"]
        """
          .trimIndent(),
        """
        flowchart LR
          subgraph S1["Stage 1: Parse (Parallel per file)"]
            L["Utf8Lexer"] --> P["AstParser"] --> T["SyntaxTree (CSR)"]
            JL["AltUtf8Lexer"] --> J["AltParser"] --> JH["HeaderLoader"]
          end
          CP[".sym Classpath Index"] --> S2
          subgraph S2["Stage 2: Headers (Sequential, Deterministic)"]
            HR["HeaderResolver + TypeResolver"] --> MS["ModuleSymbols"]
          end
          subgraph S3["Stage 3: Bodies (Parallel per file & sub-file)"]
            FB["BodyCompiler + ConstraintSystem"] --> IR["SemIr + ResolveTable"]
          end
          subgraph S4["Stage 4: Codegen (Parallel per class)"]
            E["ClassEmitter + MetadataEmitter"] --> SC["SelfCheck"]
          end
          T --> S2
          JH --> S2
          MS --> S3
          MS -. ".hjar ABI JAR" .-> ABI["AbiJarEmitter"]
          IR --> S4
        """
          .trimIndent(),
      )
    val requests =
      (1..16).map { i ->
        MermaidRenderRequest(diagrams[i % diagrams.size] + "\n  N$i[Node $i]", PeleTheme.LIGHT, scale = 1f + (i % 4) * 0.25f)
      }
    val results = requests.map { req -> async(Dispatchers.Default) { renderer.render(req) } }.awaitAll()
    for (result in results) {
      assertThat(result).isInstanceOf(MermaidRenderResult.Success::class.java)
    }

    // Exercise MermaidRasterizer directly with distinct font sizes so JSVG's global FontResolver cache misses concurrently.
    val rasterResults =
      (1..32)
        .map { i ->
          val svg =
            """<svg xmlns="http://www.w3.org/2000/svg" width="120" height="40"><text x="10" y="25" font-size="${10 + i}">Node $i</text></svg>"""
          async(Dispatchers.Default) { MermaidRasterizer.rasterize(svg, scale = 1f) }
        }
        .awaitAll()
    for (image in rasterResults) {
      assertThat(image).isNotNull()
    }
  }

  private fun countOpaquePixels(result: MermaidRenderResult.Success): Int = countPixels(result) { (it ushr 24) > 0 }

  private fun countPixels(result: MermaidRenderResult.Success, predicate: (Int) -> Boolean): Int {
    val image = result.image.toAwtImage()
    var count = 0
    for (y in 0 until image.height) for (x in 0 until image.width) if (predicate(image.getRGB(x, y))) count++
    return count
  }
}
