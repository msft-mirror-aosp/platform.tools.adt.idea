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
package com.android.tools.idea.markdown.rewriters

import com.google.common.truth.Truth.assertThat
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.scrolling.ScrollingSynchronizer
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
@Suppress("OPT_IN_USAGE", "UnstableApiUsage")
class MarkdownMathRewriterTest {

  @Test
  fun testSimpleMathSymbols() {
    val rawText =
      "join (\$_sqcup\$) is the operator for may-analysis (least upper bound, e.g., \$_cup\$ or \$_lor\$). meet (\$_sqcap\$) is the operator for must-analysis (greatest lower bound, e.g., \$_cap\$ or \$_land\$)."
        .replace('_', '\\')
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content)
      .isEqualTo(
        "join (⊔) is the operator for may-analysis (least upper bound, e.g., ∪ or ∨). meet (⊓) is the operator for must-analysis (greatest lower bound, e.g., ∩ or ∧)."
      )
  }

  @Test
  fun testComplexInlineMath() {
    val rawText = "This sentence uses delimiters to show math inline: \$\\sqrt{3x-1}+(1+x)^2\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("This sentence uses delimiters to show math inline: √(3x-1)+(1+x)²")
  }

  @Test
  fun testComplexBlockMath() {
    val rawText =
      "\$\$\\left( \\sum_{k=1}^n a_k b_k \\right)^2 \\leq \\left( \\sum_{k=1}^n a_k^2 \\right) \\left( \\sum_{k=1}^n b_k^2 \\right)\$\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("( ∑ₖ₌₁ⁿ aₖ bₖ )² ≤ ( ∑ₖ₌₁ⁿ aₖ² ) ( ∑ₖ₌₁ⁿ bₖ² )")
  }

  @Test
  fun testIdentityPreservedForNoMath() {
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text("Hello world"), InlineMarkdown.Code("print('hello')"))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)
    assertThat(rewritten).isSameAs(parsed)
  }

  @Test
  fun testNestedSquareRoots() {
    val rawText = "Nested: \$\\sqrt{\\sqrt{x}}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Nested: √(√(x))")
  }

  @Test
  fun testNestedFractions() {
    val rawText = "Nested: \$\\frac{\\frac{a}{b}}{c}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Nested: ((a)/(b))/(c)")
  }

  @Test
  fun testUnbracedSuperscriptsAndSubscripts() {
    // e^x+1 in standard LaTeX superscripts only 'x', e^{x+1} superscripts both 'x', '+', '1'
    val rawText = "Compare \$e^x+1\$ with \$e^{x+1}\$ and \$a_i+1\$ with \$a_{i+1}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Compare eˣ+1 with eˣ⁺¹ and aᵢ+1 with aᵢ₊₁")
  }

  @Test
  fun testCurrencyNotModified() {
    val rawText = "An apple costs \$1, a banana costs \$2, and a melon is \$15."
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("An apple costs \$1, a banana costs \$2, and a melon is \$15.")
  }

  @Test
  fun testEscapedDollarSigns() {
    val rawText = "Escaped: \\\$100 and \\\$200"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Escaped: \$100 and \$200")
  }

  @Test
  fun testTildeOperatorSim() {
    val rawText = "Tilde: \$\\sim\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Tilde: ∼")
  }

  @Test
  fun testDoubleEscapedBackslashBeforeBrace() {
    val rawText = "\$a^{\\\\{ b }}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    // Before, this incorrectly rendered as "a\\\\{ ᵇ }". Now it preserves the ^{...} formatting.
    assertThat(textNode.content).isEqualTo("a^{\\\\{ b }}")
  }

  @Test
  fun testFlatTextLimitationForNestedSubSuperscripts() {
    val rawText = "\$x^{a_i}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    // "a_i" recursively maps to "aᵢ". When we map "aᵢ" to SUPERSCRIPTS, "a" is mapped but "ᵢ" is not, so it is preserved.
    assertThat(textNode.content).isEqualTo("x^{aᵢ}")
  }

  @Test
  fun testUnbracedMathFunctions() {
    val rawText = "Unbraced: \$\$ \\frac12 \\sqrt2 \\frac \\pi 2 \$\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Unbraced: (1)/(2) √(2) (π)/(2)")
  }

  @Test
  fun testNthRoots() {
    val rawText = "Roots: \$\$ \\sqrt[3]{x} \\sqrt[n]{y} \$\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Roots: ³√(x) ⁿ√(y)")
  }

  @Test
  fun testNestedCases() {
    val rawText = "Nested cases: \$\$ \\begin{cases} x & \\begin{cases} y \\end{cases} \\end{cases} \$\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Nested cases: { x if { y } }")
  }

  @Test
  fun testEvenBackslashEscape() {
    val rawText = "Even backslash sequence: \\\\\$x^2\\\\\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Even backslash sequence: \\\\x²\\\\")
  }

  @Test
  fun testOddBackslashEscape() {
    val rawText = "Odd backslash sequence: \\\\\\\$x^2\\\\\\\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Odd backslash sequence: \\\\\$x^2\\\\\$")
  }

  @Test
  fun testUnclosedMathDelimiters() {
    val rawText = "Incomplete delimiters: \$e^x+1 and \$\$e^x+1"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Incomplete delimiters: \$e^x+1 and \$\$e^x+1")
  }

  @Test
  fun testUnmappableSupersubscriptCharacters() {
    val rawText = "Unmappable: \$x^q\$ and \$a_q\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Unmappable: x^q and a_q")
  }

  @Test
  fun testNoSubstringSymbolReplacements() {
    val rawText = "Avoid prefix conflicts: \$\\unknowncmd\$ and \$\\unmapped\$ and \$\\input\$ and \$\\top\\to\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Avoid prefix conflicts: \\unknowncmd and \\unmapped and \\input and ⊤→")
  }

  @Test
  fun testStructuralCommandWordBoundaries() {
    val rawText = "No prefix stripping: \$\\leftfoo\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("No prefix stripping: \\leftfoo")
  }

  @Test
  fun testWhitespaceInFormulas() {
    val rawText = "Whitespace: \$\\sqrt {x}\$ and \$\\frac {a} {b}\$ and \$x^ {2}\$ and \$x^ 2\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Whitespace: √(x) and (a)/(b) and x² and x²")
  }

  @Test
  fun testLatexSpacingCommands() {
    val rawText = "Spaces: \$\u005calpha\u005cqquad\u005cbeta\u005c,x\u005c;y\u005c!z\u005c w\u005c:v\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Spaces: αβxyzwv")
  }

  @Test
  fun testRecursionDepthLimit() {
    // Generate 35 nested square roots: \sqrt{\sqrt{...\sqrt{x}...}}
    val open = "\\sqrt{".repeat(35)
    val close = "}".repeat(35)
    val rawText = "Deep: \$$open x $close\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    // Since depth is capped at 30, it should not stack overflow.
    // At depth 31, it just returns the raw substring, so we don't crash.
    assertThat(textNode.content).isNotNull()
  }

  @Test
  fun testLocatableBlocksInEditorMode() {
    val rawText = "Inline math: \$\\sqrt{3x-1}+(1+x)^2\$"
    val innerParagraph = MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText)))
    val locatable = ScrollingSynchronizer.LocatableMarkdownBlock(innerParagraph, 10..12)
    val parsed = listOf(locatable)
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val rewrittenLocatable = rewritten.single() as ScrollingSynchronizer.LocatableMarkdownBlock
    assertThat(rewrittenLocatable.lines).isEqualTo(10..12)

    val paragraph = rewrittenLocatable.originalBlock as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Inline math: √(3x-1)+(1+x)²")
  }

  @Test
  fun testCasesEasing() {
    val rawText =
      "$\$f(t) = \\begin{cases} \\frac{1}{2}\\left(1 - \\sqrt{1 - 4t^2}\\right) & \\text{if } t < 0.5 \\\\ \\frac{1}{2}\\left(\\sqrt{1 - (2t - 2)^2} + 1\\right) & \\text{if } t \\ge 0.5 \\end{cases}\$\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("f(t) = { (1)/(2)(1 - √(1 - 4t²)) if t < 0.5; (1)/(2)(√(1 - (2t - 2)²) + 1) if t ≥ 0.5 }")
  }

  @Test
  fun testTrigonometricAndStandardFunctions() {
    val rawText = "Sine: \$\$f(t) = 1 - \\cos\\left(\\frac{t \\cdot \\pi}{2}\\right)\$\$ and Log: \$\\ln(x)\$ and Exp: \$\\exp(t)\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Sine: f(t) = 1 - cos((t · π)/(2)) and Log: ln(x) and Exp: exp(t)")
  }

  @Test
  fun testUnmatchedCommandPrefixes() {
    val rawText = "Avoid partial command prefix matching: \$\\sqrtbar{x}\$ and \$\\fracbar{a}{b}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Avoid partial command prefix matching: \\sqrtbar{x} and \\fracbar{a}{b}")
  }

  @Test
  fun testUnclosedBracesInFormula() {
    val rawText = "Unclosed superscript brace: \$x^{2\$ and unclosed sqrt brace: \$\\sqrt{x\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Unclosed superscript brace: x^{2 and unclosed sqrt brace: \\sqrt{x")
  }

  @Test
  fun testTextCommandAndFloorCeiling() {
    val rawText =
      "\$\\text{safeChunkSize} = \\lfloor \\text{headLines} \\times 0.85 \\rfloor\$ and \$\\lceil x \\rceil + \\langle y \\rangle\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("safeChunkSize = ⌊ headLines × 0.85 ⌋ and ⌈ x ⌉ + ⟨ y ⟩")
  }

  @Test
  fun testNestedTextAndTextFormatCommands() {
    val rawText = "\$\\text{outer \\text{inner}}\$ and \$\\textbf{bold}\$ and \$\\text{a \\times b}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("outer inner and bold and a × b")
  }

  @Test
  fun testScreenshotFormula() {
    val rawText =
      "\$\\text{SDK} \\rightarrow \\text{Rendering Primitives} \\rightarrow \\text{State Contracts} \\rightarrow \\text{Controllers} \\rightarrow \\text{Compose UI} \\rightarrow \\text{IntelliJ Platform}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("SDK → Rendering Primitives → State Contracts → Controllers → Compose UI → IntelliJ Platform")
  }

  @Test
  fun testNormsAndNullDelimiters() {
    val rawText = "\$\\lVert \\mathbf{x} \\rVert_2\$ and \$\\left. \\frac{df}{dx} \\right|_{x=0}\$ and \$\\Big( x \\Big)\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("‖ x ‖₂ and (df)/(dx) |ₓ₌₀ and ( x )")
  }

  @Test
  fun testBlackboardBoldAndFontCommands() {
    val rawText = "\$\\mathbb{R}^n\$ and \$\\mathbb{Z}_+\$ and \$\\operatorname{softmax}(x)\$ and \$\\mathrm{d}x\$ and \$\\mathcal{L}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("ℝⁿ and ℤ₊ and softmax(x) and dx and L")
  }

  @Test
  fun testMatricesAndBinomials() {
    val rawText =
      "\$\\begin{pmatrix} a & b \\\\ c & d \\end{pmatrix}\$ and \$\\begin{bmatrix} 1 & 0 \\\\ 0 & 1 \\end{bmatrix}\$ and \$\\binom{n}{k}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("(a b; c d) and [1 0; 0 1] and (n choose k)")
  }

  @Test
  fun testAccentsAndOperators() {
    val rawText =
      "\$\\hat{\\theta}\$ and \$\\vec{v}\$ and \$\\overline{AB}\$ and \$\\mathbf{x} \\otimes \\mathbf{y}\$ and \$\\mathbf{A}^\\dagger\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("θ and v and AB and x ⊗ y and A†")
  }

  @Test
  fun testLogicArrowsAndRelations() {
    val rawText = "\$p \\vee q \\Rightarrow r\$ and \$x \\ll y \\cong z\$ and \$a \\mapsto b\$ and \$a \\equiv b \\pmod{m}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("p ∨ q ⇒ r and x ≪ y ≅ z and a ↦ b and a ≡ b (mod m)")
  }

  @Test
  fun testMatrixTransposeAndStarSuperscripts() {
    val rawText = "\$W^T\$ and \$x^*\$ and \$y_{\\beta}\$"
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("Wᵀ and x* and yᵦ")
  }

  @Test
  fun testArgmaxAndArgmin() {
    val rawText = """$\argmax_{x} f(x)$ and $\argmin_{x} g(x)$"""
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("argmaxₓ f(x) and argminₓ g(x)")
  }

  @Test
  fun testMismatchedMatrixTagRecovery() {
    val rawText = """$$\begin{pmatrix} a \end{bmatrix} \begin{bmatrix} 1 & 0 \\ 0 & 1 \end{bmatrix}$$"""
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("""\begin{pmatrix} a \end{bmatrix} [1 0; 0 1]""")
  }

  @Test
  fun testMismatchedCasesTagRecovery() {
    val rawText = """$$\end{cases} \begin{cases} x & \text{if } t > 0 \end{cases}$$"""
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("""\end{cases} { x if t > 0 }""")
  }

  @Test
  fun testEscapedAmpersandsInMatricesAndCases() {
    val rawText = """$\begin{pmatrix} a \& b & c \end{pmatrix}$ and $\begin{cases} x & \text{A \& B} \end{cases}$"""
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("(a \\& b c) and { x if A \\& B }")
  }

  @Test
  fun testEmptyMatrixCells() {
    val rawText = """$$\begin{pmatrix} 1 & \\ & 1 \end{pmatrix}$$"""
    val parsed = listOf(MarkdownBlock.Paragraph(listOf(InlineMarkdown.Text(rawText))))
    val rewritten = MarkdownMathRewriter.rewrite(parsed)

    val paragraph = rewritten.single() as MarkdownBlock.Paragraph
    val textNode = paragraph.inlineContent.single() as InlineMarkdown.Text
    assertThat(textNode.content).isEqualTo("(1 ;  1)")
  }
}
