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

import com.google.common.truth.Truth.assertThat
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class PeleEngineTest {
  private val engine = PeleEngine

  @Test
  fun rendersFlowchart() {
    val result = engine.render("flowchart LR\n  A[Mermaid text] --> B{Valid?}\n  B -- yes --> C[SVG]")

    assertThat(result).isInstanceOf(PeleResult.Svg::class.java)
    result as PeleResult.Svg
    assertThat(result.svg).startsWith("<svg ")
    assertThat(result.svg).contains("Mermaid text")
    assertThat(result.diagramType).isEqualTo("flowchart")
    assertThat(result.width).isGreaterThan(100.0)
    assertThat(result.height).isGreaterThan(20.0)
  }

  @Test
  fun rendersOtherDiagramTypes() {
    val sources =
      listOf(
        "sequenceDiagram\n  Alice->>Bob: Hello",
        "classDiagram\n  Animal <|-- Dog",
        "stateDiagram-v2\n  [*] --> Idle\n  Idle --> [*]",
        "erDiagram\n  CUSTOMER ||--o{ ORDER : places",
        "pie title Pets\n  \"Dogs\" : 3\n  \"Cats\" : 2",
        "gantt\n  dateFormat YYYY-MM-DD\n  section A\n  Task :a1, 2026-01-01, 3d",
        "mindmap\n  root((Studio))\n    Agent",
        "gitGraph\n  commit\n  branch feature\n  commit",
      )
    for (source in sources) {
      val result = engine.render(source)
      assertThat(result).isInstanceOf(PeleResult.Svg::class.java)
    }
  }

  @Test
  fun handlesUnicodeAndQuotes() {
    val result = engine.render("flowchart TD\n  A[\"Unicode é 日本 #quot;quoted#quot; </svg>\"] --> B")
    assertThat(result).isInstanceOf(PeleResult.Svg::class.java)
    result as PeleResult.Svg
    assertThat(result.svg).contains("é 日本")
    // Pele escapes diagram text, so markup in labels cannot end the document.
    assertThat(result.svg.indexOf("</svg>")).isEqualTo(result.svg.length - "</svg>".length)
  }

  @Test
  fun reportsSyntaxErrors() {
    val result = engine.render("flowchart LR\n  A -->")
    assertThat(result).isInstanceOf(PeleResult.Error::class.java)
    assertThat((result as PeleResult.Error).message).isNotEmpty()
  }

  @Test
  fun reportsUnknownDiagramTypes() {
    val result = engine.render("this is not a diagram")
    assertThat(result).isInstanceOf(PeleResult.Error::class.java)
    assertThat((result as PeleResult.Error).code).isEqualTo("unsupported-diagram")
  }

  @Test
  fun enforcesSourceLimit() {
    val source = "flowchart LR\n" + "  A --> B\n".repeat(PeleEngine.MAX_SOURCE_LENGTH / 10 + 1)
    val result = engine.render(source)
    assertThat(result).isInstanceOf(PeleResult.Error::class.java)
    assertThat((result as PeleResult.Error).code).isEqualTo("limit")
  }

  @Test
  fun isDeterministic() {
    val source = "flowchart LR\n  A --> B --> C"
    assertThat(engine.render(source)).isEqualTo(engine.render(source))
  }

  @Test
  fun adaptsWidthWhileKeepingHorizontalDirection() {
    val gantt = "gantt\n  dateFormat YYYY-MM-DD\n  section A\n  Task :a1, 2026-01-01, 3d"
    val unconstrained = engine.render(gantt) as PeleResult.Svg
    val constrained = engine.render(gantt, maxWidth = 320) as PeleResult.Svg
    assertThat(constrained.width).isAtMost(320.0)
    assertThat(constrained.width).isLessThan(unconstrained.width)

    // A short horizontal flowchart tightens spacing when given a narrow maxWidth, rather than flipping to a vertical tower.
    val flowLr = "flowchart LR\n  A[First step] --> B[Second step] --> C[Third step] --> D[Fourth step]"
    val wideFlow = engine.render(flowLr) as PeleResult.Svg
    val narrowFlow = engine.render(flowLr, maxWidth = 320) as PeleResult.Svg
    assertThat(narrowFlow.width).isLessThan(wideFlow.width)
    // With Pele's default autoDirection, an LR flowchart that doesn't fit under 640px is redrawn top-down, which would make it taller than
    // it is wide. PeleEngine only does that when the diagram would otherwise be scaled below MIN_ACROSS_SCALE, which this one isn't.
    // (This depends on Pele's layout, so a Pele upgrade could change it.)
    assertThat(narrowFlow.width * PeleEngine.MIN_ACROSS_SCALE).isAtMost(320.0)
    assertThat(narrowFlow.width).isGreaterThan(narrowFlow.height)
  }

  @Test
  fun flipsLongHorizontalChainsThatWouldBeUnreadable() {
    val longLr =
      "flowchart LR\n  A[Parse input] --> B[Validate] --> C[Resolve deps] --> D[Compile] --> E[Dex] --> F[Package] --> G[Sign] --> H[Install]"
    val wide = engine.render(longLr, maxWidth = 1280) as PeleResult.Svg
    assertThat(wide.width).isGreaterThan(wide.height)

    // At 320, it would have to be scaled to about a third to fit running across, so it is drawn running down instead.
    val narrow = engine.render(longLr, maxWidth = 320) as PeleResult.Svg
    assertThat(narrow.width).isAtMost(320.0)
    assertThat(narrow.height).isGreaterThan(narrow.width)
  }

  @Test
  fun rendersConcurrently() {
    // DefaultMermaidRenderer renders diagrams in parallel, so Pele must not keep state between renders.
    val sources = (1..32).map { "flowchart LR\n  A$it[Node $it] --> B$it --> C$it\n  B$it --> D$it{Choice $it}" }
    val expected = sources.map { engine.render(it) }
    val executor = Executors.newFixedThreadPool(8)
    try {
      val actual = executor.invokeAll(sources.map { Callable { engine.render(it) } }).map { it.get() }
      assertThat(actual).isEqualTo(expected)
    } finally {
      executor.shutdownNow()
    }
  }
}
