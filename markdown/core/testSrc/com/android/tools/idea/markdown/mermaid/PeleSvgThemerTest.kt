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
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class PeleSvgThemerTest {
  private val theme = PeleTheme.LIGHT.copy(background = "#101010", foreground = "#eeeeee", fontFamily = "Arial", monoFontFamily = "Menlo")

  @Test
  fun resolvesRootAliasesThroughThemeProperties() {
    val svg =
      """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10" style="max-width:100%;height:auto;--_bg:var(--pele-bg,#fff);""" +
        """--_fg:var(--pele-fg,#1f1f1f);color:var(--_fg)" fill="var(--_fg)"><rect fill="var(--_bg)" width="1" height="1"/></svg>"""

    val resolved = PeleSvgThemer.resolve(svg, theme)

    assertThat(resolved)
      .isEqualTo(
        """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10" fill="#eeeeee" color="#eeeeee">""" +
          """<rect fill="#101010" width="1" height="1"/></svg>"""
      )
  }

  @Test
  fun usesFallbackWhenPropertyIsUndefined() {
    assertThat(PeleSvgThemer.resolveValue("var(--undefined,var(--also-undefined,#123456))", emptyMap())).isEqualTo("#123456")
    assertThat(PeleSvgThemer.resolveValue("var(--undefined)", emptyMap())).isEmpty()
  }

  @Test
  fun stopsOnCyclicProperties() {
    val variables = mapOf("--a" to "var(--b,red)", "--b" to "var(--a,blue)")
    // Must terminate; which fallback wins is unimportant.
    assertThat(PeleSvgThemer.resolveValue("var(--a)", variables)).isAnyOf("red", "blue", "")
  }

  @Test
  fun convertsStyleDeclarationsToAttributes() {
    val svg =
      """<svg style="--_r:var(--pele-radius,4px)"><rect x="1" rx="2" style="rx:var(--_r);fill:#ff0000;stroke-width:calc(1.5 + 4px);""" +
        """cursor:pointer"/></svg>"""

    val resolved = PeleSvgThemer.resolve(svg, theme)

    // style wins over the existing rx attribute; px is dropped; calc() is evaluated; cursor is not a presentation attribute.
    assertThat(resolved).isEqualTo("""<svg><rect x="1" rx="4" fill="#ff0000" stroke-width="5.5"/></svg>""")
  }

  @Test
  fun expandsFontShorthandAndAppliesThemeFonts() {
    val svg =
      """<svg style="--_fm:var(--pele-font-mono,monospace);font:16px sans-serif;font-family:var(--pele-font,sans-serif)">""" +
        """<text font-family="var(--_fm)">x</text><text style="font:italic 600 14px/1.4 sans-serif">y</text></svg>"""

    val resolved = PeleSvgThemer.resolve(svg, theme)

    assertThat(resolved)
      .isEqualTo(
        """<svg font-size="16" font-family="Arial"><text font-family="Menlo">x</text>""" +
          """<text font-size="14" font-style="italic" font-weight="600" font-family="sans-serif">y</text></svg>"""
      )
  }

  @Test
  fun escapesThemeValuesAndHandlesSingleQuotedAttributes() {
    val quotedFontTheme = theme.copy(fontFamily = "\"Segoe UI\", sans-serif")
    val svg = """<svg style='font-family:var(--pele-font)'><text data-label='say "hi"'>x</text></svg>"""

    assertThat(PeleSvgThemer.resolve(svg, quotedFontTheme))
      .isEqualTo("""<svg font-family="&quot;Segoe UI&quot;, sans-serif"><text data-label="say &quot;hi&quot;">x</text></svg>""")
  }

  @Test
  fun handlesXmlEntitiesInStyles() {
    // Pele escapes quotes and ampersands in inline styles, as for `classDef c font-family:"Courier New"`. The `;` ending an entity must
    // not end the declaration.
    val svg =
      """<svg><text x="0" style="font-family:&quot;Courier New&quot;;fill:#eee;">a</text>""" +
        """<text style="font-family:Courier&amp;New;">b</text><text style="font-family:&#39;Mono&#x27;;">c</text></svg>"""

    assertThat(PeleSvgThemer.resolve(svg, theme))
      .isEqualTo(
        """<svg><text x="0" font-family="&quot;Courier New&quot;" fill="#eee">a</text>""" +
          """<text font-family="Courier&amp;New">b</text><text font-family="'Mono'">c</text></svg>"""
      )
  }

  @Test
  fun unescapesXmlInASinglePass() {
    assertThat(PeleSvgThemer.unescapeXml("&amp;quot; &lt;&gt; &#65;&#x42; &apos;")).isEqualTo("&quot; <> AB '")
    // Unknown or invalid references are left alone.
    assertThat(PeleSvgThemer.unescapeXml("&nbsp; &#0; &#xFFFFFFF; & x")).isEqualTo("&nbsp; &#0; &#xFFFFFFF; & x")
  }

  @Test
  fun leavesIdentifiersAndMetadataAlone() {
    // A node named 10px, or labeled with text that looks like CSS, keeps its identifiers; only presentation values are resolved.
    val svg = """<svg><g id="10px" class="10px" data-id="10px" data-label="var(--x)" aria-label="calc(1 + 2)" stroke-width="10px"/></svg>"""

    assertThat(PeleSvgThemer.resolve(svg, theme)).isEqualTo(svg.replace("""stroke-width="10px"""", """stroke-width="10""""))
  }

  @Test
  fun evaluatesColorMix() {
    assertThat(PeleSvgThemer.colorMix("in srgb,#000000 25%,#ffffff")).isEqualTo("#bfbfbf")
    assertThat(PeleSvgThemer.colorMix("in srgb,#000,#fff")).isEqualTo("#808080")
    assertThat(PeleSvgThemer.colorMix("in srgb,#ff0000,#0000ff 75%")).isEqualTo("#4000bf")
    // Premultiplied alpha: fading to transparent keeps the hue instead of darkening toward black.
    assertThat(PeleSvgThemer.colorMix("in srgb,#ff0000 50%,transparent")).isEqualTo("rgba(255,0,0,0.5)")
    // Percentages that add up to less than 100% are normalized and scale the resulting alpha.
    assertThat(PeleSvgThemer.colorMix("in srgb,#000000 20%,#ffffff 60%")).isEqualTo("rgba(191,191,191,0.8)")
    // Colors it can't parse fall back to the first one.
    assertThat(PeleSvgThemer.colorMix("in srgb,papayawhip 50%,#fff")).isEqualTo("papayawhip")
  }

  @Test
  fun formatsTranslucentColorsRegardlessOfLocale() {
    val defaultLocale = Locale.getDefault()
    Locale.setDefault(Locale.GERMANY)
    try {
      assertThat(PeleSvgThemer.colorMix("in srgb,rgba(0,0,0,0.5),#ffffff")).isEqualTo("rgba(170,170,170,0.75)")
    } finally {
      Locale.setDefault(defaultLocale)
    }
  }

  @Test
  fun resolvesNestedClusterFill() {
    val variables = mapOf("--_a" to "#000000", "--_bg" to "#ffffff")
    assertThat(PeleSvgThemer.resolveValue("color-mix(in srgb,var(--_a) 50%,var(--_bg))", variables)).isEqualTo("#808080")
    assertThat(PeleSvgThemer.resolveValue("color-mix(in srgb,color-mix(in srgb,#000000,#ffffff) 50%,#ffffff)", emptyMap()))
      .isEqualTo("#c0c0c0")
  }

  @Test
  fun leavesTextContentAlone() {
    val svg = """<svg><text x="0">fill="var(--_fg)" &amp; calc(1 + 2)</text></svg>"""
    assertThat(PeleSvgThemer.resolve(svg, theme)).isEqualTo(svg)
  }

  @Test
  fun parsesColors() {
    assertThat(PeleSvgThemer.parseColor("#abc")!!.toList()).containsExactly(170.0, 187.0, 204.0, 1.0).inOrder()
    assertThat(PeleSvgThemer.parseColor("rgb(1, 2, 3)")!!.toList()).containsExactly(1.0, 2.0, 3.0, 1.0).inOrder()
    assertThat(PeleSvgThemer.parseColor("rgba(1,2,3,0.5)")!!.toList()).containsExactly(1.0, 2.0, 3.0, 0.5).inOrder()
    assertThat(PeleSvgThemer.parseColor("currentColor")).isNull()
  }

  @Test
  fun parsesRgbChannelsAndAlphaSeparately() {
    assertThat(PeleSvgThemer.parseColor("rgb(100%, 0%, 50%)")!!.toList()).containsExactly(255.0, 0.0, 127.5, 1.0).inOrder()
    assertThat(PeleSvgThemer.parseColor("rgb(1 2 3 / 50%)")!![3]).isWithin(1e-9).of(0.5)
    // A small percentage alpha is not mistaken for a 0-255 channel value...
    assertThat(PeleSvgThemer.parseColor("rgba(0, 0, 0, 0.3%)")!![3]).isWithin(1e-9).of(0.003)
    // ...and, as in CSS, alpha is clamped rather than scaled.
    assertThat(PeleSvgThemer.parseColor("rgba(0, 0, 0, 2)")!![3]).isEqualTo(1.0)
    assertThat(PeleSvgThemer.parseColor("rgba(0, 0, 0, -1)")!![3]).isEqualTo(0.0)
    assertThat(PeleSvgThemer.parseColor("rgba(0, 0)")).isNull()
    assertThat(PeleSvgThemer.parseColor("rgba(0, 0, 0, 0, 0)")).isNull()
  }

  @Test
  fun evaluatesCalc() {
    assertThat(PeleSvgThemer.calc("1.5 + 4px")).isEqualTo("5.5")
    assertThat(PeleSvgThemer.calc(" 10px - 4px ")).isEqualTo("6")
    assertThat(PeleSvgThemer.calc("1.5 4px")).isEqualTo("1.5 4px")
    assertThat(PeleSvgThemer.calc("100% - 4px")).isEqualTo("100% - 4px")
  }
}
