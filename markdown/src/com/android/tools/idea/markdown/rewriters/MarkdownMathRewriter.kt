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

import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.extensions.github.alerts.GitHubAlert
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughNode
import org.jetbrains.jewel.markdown.scrolling.ScrollingSynchronizer

/**
 * Post-processes a parsed Markdown AST, translating LaTeX and mathematical formulas enclosed in `$...$` or `$$...$$` into reader-friendly
 * Unicode representations.
 *
 * All transforms are identity-preserving: each level returns the original instance when nothing changed, so documents without math formulas
 * incur no extra allocations.
 */
@Suppress("OPT_IN_USAGE", "UnstableApiUsage", "RegExpUnnecessaryNonCapturingGroup")
object MarkdownMathRewriter : MarkdownRewriter {
  override fun rewrite(processed: ProcessedMarkdown): ProcessedMarkdown {
    val finalBlocks = rewriteBlocks(processed.blocks)
    return if (finalBlocks === processed.blocks) {
      processed
    } else {
      processed.copy(blocks = finalBlocks)
    }
  }

  fun rewrite(blocks: List<MarkdownBlock>): List<MarkdownBlock> {
    return rewriteBlocks(blocks)
  }

  private fun rewriteBlock(block: MarkdownBlock): MarkdownBlock =
    when (block) {
      is ScrollingSynchronizer.LocatableMarkdownBlock -> {
        val rewrittenOriginal = rewriteBlock(block.originalBlock)
        if (rewrittenOriginal === block.originalBlock) block
        else ScrollingSynchronizer.LocatableMarkdownBlock(rewrittenOriginal, block.lines)
      }
      is MarkdownBlock.Paragraph -> {
        val content = rewriteInlineContent(block.inlineContent)
        if (content === block.inlineContent) block else MarkdownBlock.Paragraph(content)
      }
      is MarkdownBlock.BlockQuote -> {
        val children = rewriteBlocks(block.children)
        if (children === block.children) block else MarkdownBlock.BlockQuote(children)
      }
      is MarkdownBlock.ListBlock.UnorderedList -> {
        val children = rewriteListItems(block.children)
        if (children === block.children) block else MarkdownBlock.ListBlock.UnorderedList(children, block.isTight, block.marker)
      }
      is MarkdownBlock.ListBlock.OrderedList -> {
        val children = rewriteListItems(block.children)
        if (children === block.children) block
        else MarkdownBlock.ListBlock.OrderedList(children, block.isTight, block.startFrom, block.delimiter)
      }
      is MarkdownBlock.Heading -> {
        val content = rewriteInlineContent(block.inlineContent)
        if (content === block.inlineContent) block else MarkdownBlock.Heading(content, block.level)
      }
      is GitHubAlert -> {
        val content = rewriteBlocks(block.content)
        if (content === block.content) block else rewriteAlert(block, content)
      }
      is MarkdownBlock.HtmlBlockWithAttributes -> {
        val rewritten = rewriteBlock(block.mdBlock)
        if (rewritten === block.mdBlock) block else MarkdownBlock.HtmlBlockWithAttributes(rewritten, block.attributes)
      }
      else -> block
    }

  private fun rewriteAlert(alert: GitHubAlert, content: List<MarkdownBlock>): GitHubAlert =
    when (alert) {
      is GitHubAlert.Caution -> GitHubAlert.Caution(content)
      is GitHubAlert.Important -> GitHubAlert.Important(content)
      is GitHubAlert.Note -> GitHubAlert.Note(content)
      is GitHubAlert.Tip -> GitHubAlert.Tip(content)
      is GitHubAlert.Warning -> GitHubAlert.Warning(content)
    }

  private fun rewriteBlocks(blocks: List<MarkdownBlock>): List<MarkdownBlock> = blocks.mapPreservingIdentity { rewriteBlock(it) }

  private fun rewriteListItems(items: List<MarkdownBlock.ListItem>): List<MarkdownBlock.ListItem> = items.mapPreservingIdentity { item ->
    val children = rewriteBlocks(item.children)
    if (children !== item.children) MarkdownBlock.ListItem(children, item.level) else item
  }

  private fun rewriteInlineContent(nodes: List<InlineMarkdown>): List<InlineMarkdown> = nodes.mapPreservingIdentity { node ->
    when (node) {
      is InlineMarkdown.Text -> {
        val rewrittenText = replaceMathSymbols(node.content)
        if (rewrittenText != node.content) InlineMarkdown.Text(rewrittenText) else node
      }
      is InlineMarkdown.Link -> {
        val rewrittenContent = rewriteInlineContent(node.inlineContent)
        if (rewrittenContent !== node.inlineContent) {
          InlineMarkdown.Link(node.destination, node.title, rewrittenContent)
        } else {
          node
        }
      }
      is InlineMarkdown.Emphasis -> {
        val rewrittenContent = rewriteInlineContent(node.inlineContent)
        if (rewrittenContent !== node.inlineContent) {
          InlineMarkdown.Emphasis(node.delimiter, rewrittenContent)
        } else {
          node
        }
      }
      is InlineMarkdown.StrongEmphasis -> {
        val rewrittenContent = rewriteInlineContent(node.inlineContent)
        if (rewrittenContent !== node.inlineContent) {
          InlineMarkdown.StrongEmphasis(node.delimiter, rewrittenContent)
        } else {
          node
        }
      }
      is GitHubStrikethroughNode -> {
        val rewrittenContent = rewriteInlineContent(node.inlineContent)
        if (rewrittenContent !== node.inlineContent) {
          node.copy(inlineContent = rewrittenContent)
        } else {
          node
        }
      }
      else -> node
    }
  }
}

/** Maps elements of the list using the provided transform, preserving reference identity if no elements are altered. */
internal inline fun <T> List<T>.mapPreservingIdentity(transform: (T) -> T): List<T> {
  var rewritten: MutableList<T>? = null
  for (i in indices) {
    val item = this[i]
    val newItem = transform(item)
    if (newItem !== item) {
      if (rewritten == null) {
        rewritten = ArrayList(size)
        for (j in 0 until i) {
          rewritten.add(this[j])
        }
      }
      rewritten.add(newItem)
    } else {
      rewritten?.add(item)
    }
  }
  return rewritten ?: this
}

private const val MAX_RECURSION_DEPTH = 30

private val STRUCTURAL_COMMANDS_REGEX =
  Regex(
    """\\(left|right)\.|\\(left|right|quad|thinspace|qquad|enspace|space|thickspace|medspace|negthinspace|big|Big|bigg|Bigg|bigl|bigr|Bigl|Bigr|biggl|biggr|Biggl|Biggr)\b|\\([!,;: ])"""
  )

private val MATH_FUNCTIONS_REGEX =
  Regex(
    """\\(arcsin|arccos|arctan|argmax|argmin|sinh|cosh|tanh|cot|sec|csc|sin|cos|tan|ln|log|exp|lg|lim|max|min|sup|inf|det|deg|dim|ker|gcd|pmod|bmod|mod|arg)(?![a-zA-Z])"""
  )

private val MATH_SYMBOLS_MAP =
  mapOf(
    // Binary operators / sets
    "\\sqcup" to "⊔",
    "\\cup" to "∪",
    "\\sqcap" to "⊓",
    "\\cap" to "∩",
    "\\lor" to "∨",
    "\\vee" to "∨",
    "\\land" to "∧",
    "\\wedge" to "∧",
    "\\times" to "×",
    "\\cdot" to "·",
    "\\div" to "÷",
    "\\pm" to "±",
    "\\mp" to "∓",
    "\\setminus" to "∖",
    "\\oplus" to "⊕",
    "\\otimes" to "⊗",
    "\\ominus" to "⊖",
    "\\odot" to "⊙",
    "\\circ" to "∘",
    "\\bullet" to "•",
    "\\star" to "⋆",
    "\\ast" to "*",
    "\\dagger" to "†",
    "\\ddagger" to "‡",

    // Relations
    "\\le" to "≤",
    "\\leq" to "≤",
    "\\ge" to "≥",
    "\\geq" to "≥",
    "\\neq" to "≠",
    "\\approx" to "≈",
    "\\equiv" to "≡",
    "\\propto" to "∝",
    "\\sim" to "∼",
    "\\simeq" to "≃",
    "\\cong" to "≅",
    "\\asymp" to "≍",
    "\\ll" to "≪",
    "\\gg" to "≫",
    "\\prec" to "≺",
    "\\succ" to "≻",
    "\\preceq" to "⪯",
    "\\succeq" to "⪰",

    // Floor / Ceiling / Delimiters / Norms
    "\\lfloor" to "⌊",
    "\\rfloor" to "⌋",
    "\\lceil" to "⌈",
    "\\rceil" to "⌉",
    "\\langle" to "⟨",
    "\\rangle" to "⟩",
    "\\lVert" to "‖",
    "\\rVert" to "‖",
    "\\Vert" to "‖",
    "\\lvert" to "|",
    "\\rvert" to "|",
    "\\vert" to "|",

    // Logic & Set theory membership
    "\\to" to "→",
    "\\rightarrow" to "→",
    "\\leftarrow" to "←",
    "\\leftrightarrow" to "↔",
    "\\Leftarrow" to "⇐",
    "\\Rightarrow" to "⇒",
    "\\implies" to "⇒",
    "\\iff" to "⇔",
    "\\mapsto" to "↦",
    "\\uparrow" to "↑",
    "\\downarrow" to "↓",
    "\\Updownarrow" to "⇕",
    "\\updownarrow" to "↕",
    "\\in" to "∈",
    "\\notin" to "∉",
    "\\subset" to "⊂",
    "\\subseteq" to "⊆",
    "\\supset" to "⊃",
    "\\supseteq" to "⊇",
    "\\forall" to "∀",
    "\\exists" to "∃",
    "\\emptyset" to "∅",
    "\\neg" to "¬",
    "\\lnot" to "¬",
    "\\top" to "⊤",
    "\\bot" to "⊥",
    "\\aleph" to "ℵ",
    "\\hbar" to "ℏ",
    "\\ell" to "ℓ",
    "\\angle" to "∠",
    "\\prime" to "′",

    // Calculus / Operators / Misc
    "\\nabla" to "∇",
    "\\partial" to "∂",
    "\\infty" to "∞",
    "\\sum" to "∑",
    "\\prod" to "∏",
    "\\int" to "∫",

    // Lowercase Greek letters
    "\\alpha" to "α",
    "\\beta" to "β",
    "\\gamma" to "γ",
    "\\delta" to "δ",
    "\\epsilon" to "ε",
    "\\zeta" to "ζ",
    "\\eta" to "η",
    "\\theta" to "θ",
    "\\iota" to "ι",
    "\\kappa" to "κ",
    "\\lambda" to "λ",
    "\\mu" to "μ",
    "\\nu" to "ν",
    "\\xi" to "ξ",
    "\\omicron" to "ο",
    "\\pi" to "π",
    "\\rho" to "ρ",
    "\\sigma" to "σ",
    "\\tau" to "τ",
    "\\upsilon" to "υ",
    "\\phi" to "φ",
    "\\chi" to "χ",
    "\\psi" to "ψ",
    "\\omega" to "ω",

    // Uppercase Greek letters
    "\\Gamma" to "Γ",
    "\\Delta" to "Δ",
    "\\Theta" to "Θ",
    "\\Lambda" to "Λ",
    "\\Xi" to "Ξ",
    "\\Pi" to "Π",
    "\\Sigma" to "Σ",
    "\\Upsilon" to "Υ",
    "\\Phi" to "Φ",
    "\\Psi" to "Ψ",
    "\\Omega" to "Ω",
  )

private val SORTED_MATH_SYMBOLS = MATH_SYMBOLS_MAP.entries.sortedByDescending { it.key.length }

@Suppress("RegExpUnnecessaryNonCapturingGroup")
private val MATH_SYMBOLS_REGEX = Regex("(?:" + SORTED_MATH_SYMBOLS.joinToString("|") { Regex.escape(it.key) } + ")(?![a-zA-Z])")

private val SUPERSCRIPTS =
  mapOf(
    '0' to '⁰',
    '1' to '¹',
    '2' to '²',
    '3' to '³',
    '4' to '⁴',
    '5' to '⁵',
    '6' to '⁶',
    '7' to '⁷',
    '8' to '⁸',
    '9' to '⁹',
    '+' to '⁺',
    '-' to '⁻',
    '=' to '⁼',
    '(' to '⁽',
    ')' to '⁾',
    '*' to '*',
    '†' to '†',
    '‡' to '‡',
    'n' to 'ⁿ',
    'i' to 'ⁱ',
    'x' to 'ˣ',
    'a' to 'ᵃ',
    'b' to 'ᵇ',
    'c' to 'ᶜ',
    'd' to 'ᵈ',
    'e' to 'ᵉ',
    'f' to 'ᶠ',
    'g' to 'ᵍ',
    'h' to 'ʰ',
    'j' to 'ʲ',
    'k' to 'ᵏ',
    'l' to 'ˡ',
    'm' to 'ᵐ',
    'o' to 'ᵒ',
    'p' to 'ᵖ',
    'r' to 'ʳ',
    's' to 'ˢ',
    't' to 'ᵗ',
    'u' to 'ᵘ',
    'v' to 'ᵛ',
    'w' to 'ʷ',
    'y' to 'ʸ',
    'z' to 'ᶻ',
    'A' to 'ᴬ',
    'B' to 'ᴮ',
    'C' to 'ᶜ',
    'D' to 'ᴰ',
    'E' to 'ᴱ',
    'F' to 'ᶠ',
    'G' to 'ᴳ',
    'H' to 'ᴴ',
    'I' to 'ᴵ',
    'J' to 'ᴶ',
    'K' to 'ᴷ',
    'L' to 'ᴸ',
    'M' to 'ᴹ',
    'N' to 'ᴺ',
    'O' to 'ᴼ',
    'P' to 'ᴾ',
    'R' to 'ᴿ',
    'S' to 'ˢ',
    'T' to 'ᵀ',
    'U' to 'ᵁ',
    'V' to 'ⱽ',
    'W' to 'ʷ',
    'X' to 'ˣ',
    'Y' to 'ʸ',
    'Z' to 'ᶻ',
  )

private val SUBSCRIPTS =
  mapOf(
    '0' to '₀',
    '1' to '₁',
    '2' to '₂',
    '3' to '₃',
    '4' to '₄',
    '5' to '₅',
    '6' to '₆',
    '7' to '₇',
    '8' to '₈',
    '9' to '₉',
    '+' to '₊',
    '-' to '₋',
    '=' to '₌',
    '(' to '₍',
    ')' to '₎',
    'a' to 'ₐ',
    'e' to 'ₑ',
    'h' to 'ₕ',
    'i' to 'ᵢ',
    'j' to 'ⱼ',
    'k' to 'ₖ',
    'l' to 'ₗ',
    'm' to 'ₘ',
    'n' to 'ₙ',
    'o' to 'ₒ',
    'p' to 'ₚ',
    'r' to 'ᵣ',
    's' to 'ₛ',
    't' to 'ₜ',
    'u' to 'ᵤ',
    'v' to 'ᵥ',
    'x' to 'ₓ',
    'β' to 'ᵦ',
    'γ' to 'ᵧ',
    'ρ' to 'ᵨ',
    'φ' to 'ᵩ',
    'χ' to 'ᵪ',
  )

private fun findMatchingBrace(s: String, startIndex: Int): Int {
  var count = 0
  for (idx in startIndex until s.length) {
    if (s[idx] == '{' || s[idx] == '}') {
      // Count preceding backslashes to check if escaped
      var backslashCount = 0
      var p = idx - 1
      while (p >= 0 && s[p] == '\\') {
        backslashCount++
        p--
      }
      val isEscaped = backslashCount % 2 != 0
      if (!isEscaped) {
        if (s[idx] == '{') {
          count++
        } else {
          count--
          if (count == 0) return idx
        }
      }
    }
  }
  return -1
}

private fun parseMathArgument(text: String, start: Int): Pair<String, Int>? {
  var p = start
  while (p < text.length && text[p].isWhitespace()) p++
  if (p >= text.length) return null

  if (text[p] == '{') {
    val braceEnd = findMatchingBrace(text, p)
    if (braceEnd != -1) {
      return text.substring(p + 1, braceEnd) to (braceEnd + 1)
    }
    return null
  }

  if (text[p] == '\\') {
    var end = p + 1
    if (end < text.length && !text[end].isLetter()) {
      end++
    } else {
      while (end < text.length && text[end].isLetter()) end++
    }
    return text.substring(p, end) to end
  }

  return text[p].toString() to (p + 1)
}

private fun replaceSqrtAndFrac(text: String, depth: Int = 0): String {
  if (depth > MAX_RECURSION_DEPTH) return text
  val sb = StringBuilder()
  var i = 0
  while (i < text.length) {
    if (text.startsWith("\\sqrt", i) && (i + 5 >= text.length || !text[i + 5].isLetter())) {
      var p = i + 5
      while (p < text.length && text[p].isWhitespace()) p++

      var rootPrefix = ""
      if (p < text.length && text[p] == '[') {
        val bracketEnd = text.indexOf(']', p)
        if (bracketEnd != -1) {
          val rootStr = text.substring(p + 1, bracketEnd).trim()
          var isAllSuperscriptable = true
          val superscripted = buildString {
            for (c in rootStr) {
              if (SUPERSCRIPTS.containsKey(c)) {
                append(SUPERSCRIPTS[c])
              } else {
                isAllSuperscriptable = false
                break
              }
            }
          }
          rootPrefix =
            if (isAllSuperscriptable && superscripted.isNotEmpty()) {
              superscripted
            } else {
              "[$rootStr]"
            }
          p = bracketEnd + 1
        }
      }

      val arg = parseMathArgument(text, p)
      if (arg != null) {
        val content = arg.first
        val nextI = arg.second
        val processedContent = replaceSqrtAndFrac(content, depth + 1)
        sb.append("${rootPrefix}√($processedContent)")
        i = nextI
        continue
      }
    } else if (text.startsWith("\\frac", i) && (i + 5 >= text.length || !text[i + 5].isLetter())) {
      val numArg = parseMathArgument(text, i + 5)
      if (numArg != null) {
        val denArg = parseMathArgument(text, numArg.second)
        if (denArg != null) {
          val num = numArg.first
          val den = denArg.first
          val processedNum = replaceSqrtAndFrac(num, depth + 1)
          val processedDen = replaceSqrtAndFrac(den, depth + 1)
          sb.append("($processedNum)/($processedDen)")
          i = denArg.second
          continue
        }
      }
    }
    sb.append(text[i])
    i++
  }
  return sb.toString()
}

private fun replaceSupersub(text: String, depth: Int = 0): String {
  if (depth > MAX_RECURSION_DEPTH) return text
  val sb = StringBuilder()
  var i = 0
  while (i < text.length) {
    val char = text[i]
    if ((char == '^' || char == '_') && i + 1 < text.length) {
      val map = if (char == '^') SUPERSCRIPTS else SUBSCRIPTS
      var nextIndex = i + 1
      while (nextIndex < text.length && text[nextIndex].isWhitespace()) {
        nextIndex++
      }
      if (nextIndex < text.length) {
        if (text[nextIndex] == '{') {
          val braceEnd = findMatchingBrace(text, nextIndex)
          if (braceEnd != -1) {
            val content = text.substring(nextIndex + 1, braceEnd)
            val processedContent = replaceSupersub(content, depth + 1)
            // If anything inside the brace could not be mapped, preserve the original string (including the ^ or _)
            var allMapped = true
            val formatted =
              buildString(processedContent.length) {
                for (c in processedContent) {
                  val mapped = map[c]
                  if (mapped != null) {
                    append(mapped)
                  } else {
                    allMapped = false
                    break
                  }
                }
              }
            if (allMapped && processedContent.isNotEmpty()) {
              sb.append(formatted)
            } else {
              sb.append(char).append('{').append(processedContent).append('}')
            }
            i = braceEnd + 1
            continue
          }
        } else {
          val nextChar = text[nextIndex]
          if (nextChar in map) {
            sb.append(map[nextChar])
            i = nextIndex + 1
            continue
          }
        }
      }
    }
    sb.append(text[i])
    i++
  }
  return sb.toString()
}

private fun splitUnescaped(s: String, delimiter: Char): List<String> {
  val result = mutableListOf<String>()
  var start = 0
  var i = 0
  while (i < s.length) {
    if (s[i] == delimiter) {
      var backslashCount = 0
      var p = i - 1
      while (p >= 0 && s[p] == '\\') {
        backslashCount++
        p--
      }
      if (backslashCount % 2 == 0) {
        result.add(s.substring(start, i))
        start = i + 1
      }
    }
    i++
  }
  result.add(s.substring(start))
  return result
}

private val TEXT_COMMANDS =
  listOf(
    "\\operatorname",
    "\\boldsymbol",
    "\\mathfrak",
    "\\mathcal",
    "\\mathscr",
    "\\textbf",
    "\\textit",
    "\\textrm",
    "\\mathrm",
    "\\mathbf",
    "\\mathit",
    "\\mathsf",
    "\\mathtt",
    "\\text",
    "\\mbox",
  )

private fun stripTextCommand(text: String, depth: Int = 0): String {
  if (depth > MAX_RECURSION_DEPTH) return text
  val sb = StringBuilder()
  var i = 0
  while (i < text.length) {
    if (text.startsWith("\\\\", i)) {
      sb.append("\\\\")
      i += 2
      continue
    }
    var matchedCmd: String? = null
    for (cmd in TEXT_COMMANDS) {
      if (text.startsWith(cmd, i)) {
        val endCmd = i + cmd.length
        if (endCmd >= text.length || !text[endCmd].isLetter()) {
          matchedCmd = cmd
          break
        }
      }
    }
    if (matchedCmd != null) {
      var braceStart = i + matchedCmd.length
      while (braceStart < text.length && text[braceStart].isWhitespace()) {
        braceStart++
      }
      if (braceStart < text.length && text[braceStart] == '{') {
        val braceEnd = findMatchingBrace(text, braceStart)
        if (braceEnd != -1) {
          val content = text.substring(braceStart + 1, braceEnd)
          sb.append(stripTextCommand(content, depth + 1))
          i = braceEnd + 1
          continue
        }
      }
    }
    sb.append(text[i])
    i++
  }
  return sb.toString()
}

private val BLACKBOARD_BOLD_MAP =
  mapOf(
    'R' to "ℝ",
    'N' to "ℕ",
    'Z' to "ℤ",
    'Q' to "ℚ",
    'C' to "ℂ",
    'E' to "𝔼",
    'P' to "ℙ",
    'H' to "ℍ",
    '1' to "𝟙",
    '0' to "𝟘",
    'A' to "𝔸",
    'B' to "𝔹",
    'D' to "𝔻",
    'F' to "𝔽",
    'G' to "𝔾",
    'I' to "𝕀",
    'J' to "𝕁",
    'K' to "𝕂",
    'L' to "𝕃",
    'M' to "𝕄",
    'O' to "𝕆",
    'S' to "𝕊",
    'T' to "𝕋",
    'U' to "𝕌",
    'V' to "𝕍",
    'W' to "𝕎",
    'X' to "𝕏",
    'Y' to "𝕐",
  )

private fun replaceBlackboardBold(text: String, depth: Int = 0): String {
  if (depth > MAX_RECURSION_DEPTH) return text
  val sb = StringBuilder()
  var i = 0
  while (i < text.length) {
    if (text.startsWith("\\mathbb", i) && (i + 7 >= text.length || !text[i + 7].isLetter())) {
      val arg = parseMathArgument(text, i + 7)
      if (arg != null) {
        val content = arg.first
        val mapped = buildString {
          for (ch in content) {
            append(BLACKBOARD_BOLD_MAP[ch] ?: ch)
          }
        }
        sb.append(mapped)
        i = arg.second
        continue
      }
    }
    sb.append(text[i])
    i++
  }
  return sb.toString()
}

private fun replaceBinom(text: String, depth: Int = 0): String {
  if (depth > MAX_RECURSION_DEPTH) return text
  val sb = StringBuilder()
  var i = 0
  while (i < text.length) {
    if (text.startsWith("\\binom", i) && (i + 6 >= text.length || !text[i + 6].isLetter())) {
      val topArg = parseMathArgument(text, i + 6)
      if (topArg != null) {
        val bottomArg = parseMathArgument(text, topArg.second)
        if (bottomArg != null) {
          val top = replaceBinom(topArg.first, depth + 1)
          val bottom = replaceBinom(bottomArg.first, depth + 1)
          sb.append("($top choose $bottom)")
          i = bottomArg.second
          continue
        }
      }
    }
    sb.append(text[i])
    i++
  }
  return sb.toString()
}

private val ACCENT_COMMANDS =
  listOf("\\hat", "\\bar", "\\overline", "\\vec", "\\tilde", "\\dot", "\\ddot", "\\underline", "\\check", "\\acute", "\\grave", "\\breve")

private fun replaceAccents(text: String, depth: Int = 0): String {
  if (depth > MAX_RECURSION_DEPTH) return text
  val sb = StringBuilder()
  var i = 0
  while (i < text.length) {
    var matchedCmd: String? = null
    for (cmd in ACCENT_COMMANDS) {
      if (text.startsWith(cmd, i)) {
        val nextIdx = i + cmd.length
        if (nextIdx >= text.length || !text[nextIdx].isLetter()) {
          matchedCmd = cmd
          break
        }
      }
    }
    if (matchedCmd != null) {
      val arg = parseMathArgument(text, i + matchedCmd.length)
      if (arg != null) {
        val content = replaceAccents(arg.first, depth + 1)
        sb.append(content)
        i = arg.second
        continue
      }
    }
    sb.append(text[i])
    i++
  }
  return sb.toString()
}

private fun replacePmod(text: String, depth: Int = 0): String {
  if (depth > MAX_RECURSION_DEPTH) return text
  val sb = StringBuilder()
  var i = 0
  while (i < text.length) {
    if (text.startsWith("\\pmod", i) && (i + 5 >= text.length || !text[i + 5].isLetter())) {
      val arg = parseMathArgument(text, i + 5)
      if (arg != null) {
        val content = replacePmod(arg.first, depth + 1)
        sb.append("(mod $content)")
        i = arg.second
        continue
      }
    }
    sb.append(text[i])
    i++
  }
  return sb.toString()
}

private val MATRIX_TYPES =
  mapOf(
    "pmatrix" to ("(" to ")"),
    "bmatrix" to ("[" to "]"),
    "vmatrix" to ("|" to "|"),
    "matrix" to ("[" to "]"),
    "Vmatrix" to ("‖" to "‖"),
  )

private fun processMatrixContent(content: String, openBracket: String, closeBracket: String): String {
  val rows = content.split("\\\\")
  val processedRows = mutableListOf<String>()

  for (rawRow in rows) {
    val row = rawRow.trim()
    if (row.isEmpty()) continue

    val elements = splitUnescaped(row, '&').map { it.trim() }
    if (elements.any { it.isNotEmpty() }) {
      processedRows.add(elements.joinToString(" "))
    }
  }

  return openBracket + processedRows.joinToString("; ") + closeBracket
}

private fun replaceMatrices(text: String): String {
  val endRegex = Regex("""\\end\s*\{\s*(pmatrix|bmatrix|vmatrix|matrix|Vmatrix)\s*\}""")
  val startRegex = Regex("""\\begin\s*\{\s*(pmatrix|bmatrix|vmatrix|matrix|Vmatrix)\s*\}""")

  var currentText = text
  var searchIndex = 0

  while (searchIndex < currentText.length) {
    val endMatch = endRegex.find(currentText, searchIndex) ?: break
    val endType = endMatch.groupValues[1]

    var startMatch: MatchResult? = null
    for (match in startRegex.findAll(currentText)) {
      if (match.range.last < endMatch.range.first) {
        if (match.groupValues[1] == endType) {
          startMatch = match
        }
      } else {
        break
      }
    }

    if (startMatch != null) {
      val delimiters = MATRIX_TYPES[endType] ?: ("[" to "]")
      val before = currentText.substring(0, startMatch.range.first)
      val matrixContent = currentText.substring(startMatch.range.last + 1, endMatch.range.first)
      val after = currentText.substring(endMatch.range.last + 1)

      val processedMatrix = processMatrixContent(matrixContent, delimiters.first, delimiters.second)
      currentText = before + processedMatrix + after
      searchIndex = 0
    } else {
      searchIndex = endMatch.range.last + 1
    }
  }
  return currentText
}

private fun processCasesContent(content: String): String {
  val rows = content.split("\\\\")
  val processedRows = mutableListOf<String>()

  for (rawRow in rows) {
    val row = rawRow.trim()
    if (row.isEmpty()) continue

    val parts = splitUnescaped(row, '&')
    val expr = parts[0].trim()
    val cond = if (parts.size > 1) parts.subList(1, parts.size).joinToString("&").trim() else ""

    if (cond.isNotEmpty()) {
      val strippedCond = stripTextCommand(cond).trim().replace(Regex("\\s+"), " ")
      val lowercaseCond = strippedCond.lowercase()
      val needIf =
        !lowercaseCond.startsWith("if") &&
          !lowercaseCond.startsWith("otherwise") &&
          !lowercaseCond.startsWith("else") &&
          !lowercaseCond.startsWith("for") &&
          !lowercaseCond.startsWith("when")
      val condText = if (needIf) "if $strippedCond" else strippedCond
      processedRows.add("$expr $condText")
    } else {
      processedRows.add(expr)
    }
  }

  return "{ " + processedRows.joinToString("; ") + " }"
}

private fun replaceCases(text: String): String {
  val endRegex = Regex("""\\end\s*\{\s*cases\s*\}""")
  val startRegex = Regex("""\\begin\s*\{\s*cases\s*\}""")

  var currentText = text
  var searchIndex = 0

  while (searchIndex < currentText.length) {
    val endMatch = endRegex.find(currentText, searchIndex) ?: break
    var startMatch: MatchResult? = null
    for (match in startRegex.findAll(currentText)) {
      if (match.range.last < endMatch.range.first) {
        startMatch = match
      } else {
        break
      }
    }

    if (startMatch != null) {
      val before = currentText.substring(0, startMatch.range.first)
      val casesContent = currentText.substring(startMatch.range.last + 1, endMatch.range.first)
      val after = currentText.substring(endMatch.range.last + 1)

      val processedCases = processCasesContent(casesContent)
      currentText = before + processedCases + after
      searchIndex = 0
    } else {
      searchIndex = endMatch.range.last + 1
    }
  }
  return currentText
}

internal fun replaceMathSymbols(text: String): String {
  if (!text.contains('$')) return text

  fun processMathBlock(mathContent: String): String {
    var math = mathContent

    // 0. Strip \text{...}, \textbf{...}, \mathrm{...}, \operatorname{...} commands
    math = stripTextCommand(math)

    // 0b. Process cases and matrix blocks
    math = replaceCases(math)
    math = replaceMatrices(math)

    // 0c. Blackboard bold (\mathbb{R} -> ℝ)
    math = replaceBlackboardBold(math)

    // 0d. Binomial coefficients (\binom{n}{k} -> (n choose k))
    math = replaceBinom(math)

    // 0e. Accents (\hat{x} -> x, \vec{v} -> v)
    math = replaceAccents(math)

    // 0f. Parenthesized mod (\pmod{m} -> (mod m))
    math = replacePmod(math)

    // 1. Map standard mathematical symbols using regex (longest commands first to prevent prefix matching like \le vs \leq)
    math = MATH_SYMBOLS_REGEX.replace(math) { matchResult -> MATH_SYMBOLS_MAP[matchResult.value] ?: matchResult.value }

    // 1b. Strip backslash from standard mathematical functions
    math = math.replace(MATH_FUNCTIONS_REGEX) { matchResult -> matchResult.groupValues[1] }

    // 2. Strip visual structural spacing & formatting commands
    math = math.replace(STRUCTURAL_COMMANDS_REGEX, "")

    // 3 & 4. Convert square roots & fractions recursively (brace-counting)
    math = replaceSqrtAndFrac(math)

    // 5 & 6. Convert superscripts & subscripts recursively
    math = replaceSupersub(math)

    return math.trim()
  }

  var sb: StringBuilder? = null
  var i = 0
  while (i < text.length) {
    if (text.startsWith("\\\\", i)) {
      // Escaped backslash: we append both backslashes and skip them
      // so the second backslash is not treated as escaping a subsequent dollar sign.
      sb?.append("\\\\")
      i += 2
    } else if (text.startsWith("\\$", i)) {
      // Escaped dollar sign: append it as $ and skip.
      if (sb == null) {
        sb = StringBuilder(text.length)
        sb.append(text, 0, i)
      }
      sb.append("$")
      i += 2
    } else if (text.startsWith("$$", i)) {
      // Check if there is a closing $$
      var closingIndex = -1
      var j = i + 2
      while (j < text.length) {
        if (text.startsWith("\\\\", j)) {
          j += 2
        } else if (text.startsWith("\\$", j)) {
          j += 2
        } else if (text.startsWith("$$", j)) {
          // Found unescaped closing $$
          closingIndex = j
          break
        } else {
          j++
        }
      }
      if (closingIndex != -1) {
        val mathContent = text.substring(i + 2, closingIndex)
        val processed = processMathBlock(mathContent)
        if (sb == null) {
          sb = StringBuilder(text.length)
          sb.append(text, 0, i)
        }
        sb.append(processed)
        i = closingIndex + 2
      } else {
        sb?.append("$$")
        i += 2
      }
    } else if (text[i] == '$') {
      // Check if there is a closing $
      var closingIndex = -1
      var j = i + 1
      while (j < text.length) {
        if (text.startsWith("\\\\", j)) {
          j += 2
        } else if (text.startsWith("\\$", j)) {
          j += 2
        } else if (text[j] == '$') {
          // Found unescaped closing $
          closingIndex = j
          break
        } else {
          j++
        }
      }
      if (closingIndex != -1) {
        val mathContent = text.substring(i + 1, closingIndex)
        // Enforce standard Markdown constraints:
        // 1. Math content must not be empty.
        // 2. Character after starting $ must not be whitespace (equivalent to (?=\S)).
        // 3. Character before closing $ must not be whitespace (equivalent to (?<=\S)).
        val startsWithSpace = mathContent.firstOrNull()?.isWhitespace() ?: true
        val endsWithSpace = mathContent.lastOrNull()?.isWhitespace() ?: true
        if (mathContent.isNotEmpty() && !startsWithSpace && !endsWithSpace) {
          val processed = processMathBlock(mathContent)
          if (sb == null) {
            sb = StringBuilder(text.length)
            sb.append(text, 0, i)
          }
          sb.append(processed)
          i = closingIndex + 1
        } else {
          sb?.append("$")
          i++
        }
      } else {
        sb?.append("$")
        i++
      }
    } else {
      sb?.append(text[i])
      i++
    }
  }

  return sb?.toString() ?: text
}
