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

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Turns Pele's browser-oriented SVG into plain SVG that non-browser renderers (JSVG, Skia) can draw.
 *
 * Pele styles diagrams through CSS custom properties: the root `<svg>` declares private aliases such as `--_fg:var(--pele-fg,#1f1f1f)` in
 * its `style`, and elements refer to them, as in `fill="var(--_fg)"` or `style="rx:var(--_r)"`. It also emits `color-mix()` (nested
 * subgraph fills) and `calc()` (edge stroke widths). None of these are supported outside browsers, so this:
 * 1. resolves every `var()` against the root declarations and the [PeleTheme] (which supplies the public `--pele-*` properties),
 * 2. evaluates `color-mix(in srgb, ...)` and simple `calc()` expressions,
 * 3. converts `style` declarations into the equivalent presentation attributes (style wins over an existing attribute, as in CSS), and
 *    drops declarations that only make sense in a browser layout.
 *
 * Text content is never modified. Attributes may use either kind of quotes; they are written back with double quotes. Attribute values are
 * XML-unescaped when read and escaped again when written, so CSS is always processed as plain text (Pele escapes quotes and ampersands in
 * inline styles, as in `style="font-family:&quot;Courier New&quot;"`, and the `;` of an entity must not end a declaration).
 */
object PeleSvgThemer {
  private val START_TAG = Regex("""<([A-Za-z][\w:.-]*)((?:\s+[^\s=/>]+\s*=\s*(?:"[^"]*"|'[^']*'))*)\s*(/?)>""")
  private val ATTRIBUTE = Regex("""([^\s=/>]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
  private val PIXELS = Regex("""^(-?\d*\.?\d+)px$""")
  private val CALC_TERM = Regex("""\s*([+-])?\s*(\d*\.?\d+)(px)?\s*""")
  private val ENTITY = Regex("""&(#[xX][0-9a-fA-F]+|#[0-9]+|[A-Za-z]+);""")

  /**
   * The size in a `font` shorthand: a length (unlike a numeric weight, never unitless) or a size keyword, optionally with a line height.
   */
  private val FONT_SIZE =
    Regex(
      """^(?:\d*\.?\d+(?:px|pt|pc|em|rem|ex|ch|%|vw|vh|vmin|vmax|in|cm|mm|q)|xx-small|x-small|small|medium|large|x-large|xx-large|xxx-large|smaller|larger)(?:/\S+)?$""",
      RegexOption.IGNORE_CASE,
    )

  /** Style properties that are also SVG presentation attributes (or, for `rx`/`ry`, geometry attributes), and so can be converted. */
  private val PRESENTATION_PROPERTIES =
    setOf(
      "fill",
      "fill-opacity",
      "fill-rule",
      "stroke",
      "stroke-width",
      "stroke-dasharray",
      "stroke-dashoffset",
      "stroke-linecap",
      "stroke-linejoin",
      "stroke-miterlimit",
      "stroke-opacity",
      "opacity",
      "color",
      "rx",
      "ry",
      "font-family",
      "font-size",
      "font-style",
      "font-weight",
      "text-anchor",
      "text-decoration",
      "dominant-baseline",
      "baseline-shift",
      "visibility",
      "display",
    )

  private const val MAX_VAR_DEPTH = 16

  /** Returns [svg] with all custom properties resolved against [theme] and all styles converted to attributes. */
  fun resolve(svg: String, theme: PeleTheme): String {
    val variables = HashMap<String, String>()
    START_TAG.find(svg)?.let { root ->
      val style = ATTRIBUTE.findAll(root.groupValues[2]).firstOrNull { it.groupValues[1] == "style" }?.attributeValue()
      if (style != null) {
        for ((property, value) in declarations(style)) {
          if (property.startsWith("--")) variables[property] = value
        }
      }
    }
    // The public --pele-* properties are what a page would set on a container; the root only declares the private --_* aliases. Like the
    // (unescaped) values read from the SVG, they are plain text until written back.
    variables.putAll(theme.cssVariables())

    return START_TAG.replace(svg) { match -> rewriteTag(match, variables) }
  }

  /** The attribute's value, with XML character and entity references decoded. */
  private fun MatchResult.attributeValue(): String = unescapeXml(groups[2]?.value ?: groups[3]?.value.orEmpty())

  /**
   * Decodes the predefined XML entities and numeric character references in [value] in a single pass, so that `&amp;quot;` becomes `&quot;`
   * rather than `"`. Unknown or invalid references are left as they are.
   */
  internal fun unescapeXml(value: String): String {
    if (!value.contains('&')) return value
    return ENTITY.replace(value) { match ->
      val reference = match.groupValues[1]
      when {
        reference.startsWith("#x") || reference.startsWith("#X") -> codePointToString(reference.substring(2).toIntOrNull(16))
        reference.startsWith("#") -> codePointToString(reference.substring(1).toIntOrNull())
        else ->
          when (reference) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> null
          }
      } ?: match.value
    }
  }

  private fun codePointToString(codePoint: Int?): String? =
    codePoint?.takeIf { Character.isValidCodePoint(it) && it != 0 }?.let { String(Character.toChars(it)) }

  /** Escapes [value] for use in a double-quoted XML attribute, keeping whitespace characters that attribute normalization would replace. */
  private fun escapeXmlAttribute(value: String): String {
    if (value.none { it == '&' || it == '<' || it == '>' || it == '"' || it == '\t' || it == '\n' || it == '\r' }) return value
    return buildString(value.length + 16) {
      for (c in value) {
        when (c) {
          '&' -> append("&amp;")
          '<' -> append("&lt;")
          '>' -> append("&gt;")
          '"' -> append("&quot;")
          '\t' -> append("&#9;")
          '\n' -> append("&#10;")
          '\r' -> append("&#13;")
          else -> append(c)
        }
      }
    }
  }

  /**
   * Whether [attribute] can hold CSS values to resolve. Identifiers and metadata never do, and may contain user text that merely looks like
   * CSS (such as a node named `10px`).
   */
  private fun isStyleable(attribute: String): Boolean =
    attribute != "id" && attribute != "class" && !attribute.startsWith("data-") && !attribute.startsWith("aria-")

  private fun rewriteTag(match: MatchResult, variables: Map<String, String>): String {
    val (name, attributeText, selfClosing) = match.destructured
    if (attributeText.isBlank()) return match.value

    val attributes = LinkedHashMap<String, String>()
    var style: String? = null
    for (attribute in ATTRIBUTE.findAll(attributeText)) {
      val key = attribute.groupValues[1]
      val value = attribute.attributeValue()
      if (key == "style") style = value else attributes[key] = value
    }
    if (style != null) {
      for ((property, value) in declarations(style)) {
        when {
          property.startsWith("--") -> {} // Custom properties were collected from the root.
          property == "font" -> expandFontShorthand(value, attributes)
          property in PRESENTATION_PROPERTIES -> attributes[property] = value
        // Anything else (max-width, height:auto, letter-spacing:normal, direction, ...) only affects browser layout.
        }
      }
    }

    val result = StringBuilder("<").append(name)
    for ((key, value) in attributes) {
      val resolved = if (isStyleable(key)) resolveValue(value, variables) else value
      result.append(' ').append(key).append("=\"").append(escapeXmlAttribute(resolved)).append('"')
    }
    return result.append(selfClosing).append('>').toString()
  }

  /** Splits a CSS declaration list into (property, value) pairs, ignoring empty or malformed declarations. */
  internal fun declarations(style: String): List<Pair<String, String>> =
    splitTopLevel(style, ';').mapNotNull { declaration ->
      val colon = declaration.indexOf(':')
      if (colon <= 0) return@mapNotNull null
      val property = declaration.substring(0, colon).trim().lowercase()
      val value = declaration.substring(colon + 1).replace("!important", "").trim()
      if (property.isEmpty() || value.isEmpty()) null else property to value
    }

  /** Handles a `font` shorthand such as Pele's `font:16px sans-serif` (its family is always overridden by a later `font-family`). */
  private fun expandFontShorthand(value: String, attributes: MutableMap<String, String>) {
    val tokens = value.trim().split(Regex("\\s+"))
    val sizeIndex = tokens.indexOfFirst { FONT_SIZE.matches(it) }
    if (sizeIndex < 0) return
    attributes["font-size"] = tokens[sizeIndex].substringBefore('/')
    tokens.subList(0, sizeIndex).forEach { token ->
      when {
        token == "bold" || token == "bolder" || token == "lighter" || token.toIntOrNull() in 1..1000 -> attributes["font-weight"] = token
        token == "italic" || token == "oblique" -> attributes["font-style"] = token
      }
    }
    val family = tokens.subList(sizeIndex + 1, tokens.size).joinToString(" ")
    if (family.isNotEmpty()) attributes["font-family"] = family
  }

  /** Resolves `var()`, `color-mix()` and `calc()` in a single attribute or property value. */
  internal fun resolveValue(value: String, variables: Map<String, String>, depth: Int = 0): String {
    var result = value
    if (result.contains("var(")) result = replaceFunction(result, "var") { args -> resolveVar(args, variables, depth) }
    if (result.contains("color-mix(")) result = replaceFunction(result, "color-mix", ::colorMix)
    if (result.contains("calc(")) result = replaceFunction(result, "calc", ::calc)
    PIXELS.matchEntire(result)?.let {
      return it.groupValues[1]
    }
    return result
  }

  private fun resolveVar(arguments: String, variables: Map<String, String>, depth: Int): String {
    val comma = indexOfTopLevel(arguments, ',')
    val name = (if (comma < 0) arguments else arguments.substring(0, comma)).trim()
    val fallback = if (comma < 0) null else arguments.substring(comma + 1).trim()
    if (depth >= MAX_VAR_DEPTH) return fallback.orEmpty()
    val replacement = variables[name] ?: fallback ?: return ""
    return resolveValue(replacement, variables, depth + 1)
  }

  /**
   * Replaces every `function(...)` call in [value] with the result of [transform] on its arguments, in which calls of the same function
   * have already been replaced (innermost first).
   */
  private fun replaceFunction(value: String, function: String, transform: (String) -> String): String {
    val token = "$function("
    val out = StringBuilder()
    var index = 0
    while (true) {
      val start = findFunction(value, token, index)
      if (start < 0) break
      val close = matchingParenthesis(value, start + token.length - 1)
      if (close < 0) break
      out.append(value, index, start)
      out.append(transform(replaceFunction(value.substring(start + token.length, close), function, transform)))
      index = close + 1
    }
    out.append(value, index, value.length)
    return out.toString()
  }

  /** Finds [token] at a word boundary, so that searching for `calc(` does not match inside another function name. */
  private fun findFunction(value: String, token: String, from: Int): Int {
    var index = value.indexOf(token, from)
    while (index > 0 && (value[index - 1].isLetterOrDigit() || value[index - 1] == '-')) {
      index = value.indexOf(token, index + 1)
    }
    return index
  }

  private fun matchingParenthesis(value: String, open: Int): Int {
    var depth = 0
    for (i in open until value.length) {
      when (value[i]) {
        '(' -> depth++
        ')' -> if (--depth == 0) return i
      }
    }
    return -1
  }

  private fun indexOfTopLevel(value: String, separator: Char): Int {
    var depth = 0
    for ((i, c) in value.withIndex()) {
      when (c) {
        '(' -> depth++
        ')' -> depth--
        separator -> if (depth == 0) return i
      }
    }
    return -1
  }

  private fun splitTopLevel(value: String, separator: Char): List<String> {
    val parts = mutableListOf<String>()
    var rest = value
    while (true) {
      val index = indexOfTopLevel(rest, separator)
      if (index < 0) break
      parts += rest.substring(0, index)
      rest = rest.substring(index + 1)
    }
    parts += rest
    return parts
  }

  /**
   * Evaluates `color-mix(in srgb, <color> [p%], <color> [p%])` as CSS does: a missing percentage is the complement of the other; when they
   * don't add up to 100% they are scaled to, and a total under 100% also makes the result translucent; and colors are mixed premultiplied
   * by alpha, so mixing with `transparent` fades a color rather than darkening it. Falls back to the first color when it cannot be
   * evaluated.
   */
  internal fun colorMix(arguments: String): String {
    val parts = splitTopLevel(arguments, ',').map { it.trim() }
    if (parts.size != 3) return parts.getOrNull(1)?.let { colorStop(it).first }.orEmpty()
    val (color1, percent1) = colorStop(parts[1])
    val (color2, percent2) = colorStop(parts[2])
    val rgba1 = parseColor(color1) ?: return color1
    val rgba2 = parseColor(color2) ?: return color1
    val p1 = (percent1 ?: percent2?.let { 100 - it } ?: 50.0).coerceIn(0.0, 100.0)
    val p2 = (percent2 ?: (100 - p1)).coerceIn(0.0, 100.0)
    val total = p1 + p2
    if (total <= 0.0) return color1
    val weight1 = p1 / total
    val weight2 = p2 / total
    val alpha = rgba1[3] * weight1 + rgba2[3] * weight2
    val mixed = DoubleArray(4)
    for (i in 0..2) {
      mixed[i] = if (alpha > 0.0) (rgba1[i] * rgba1[3] * weight1 + rgba2[i] * rgba2[3] * weight2) / alpha else 0.0
    }
    mixed[3] = alpha * minOf(total / 100, 1.0)
    return formatColor(mixed)
  }

  private fun colorStop(stop: String): Pair<String, Double?> {
    val space = indexOfTopLevelWhitespace(stop)
    if (space < 0) return stop to null
    val last = stop.substring(space + 1).trim()
    return if (last.endsWith("%")) stop.substring(0, space).trim() to last.removeSuffix("%").toDoubleOrNull() else stop to null
  }

  private fun indexOfTopLevelWhitespace(value: String): Int {
    var depth = 0
    var last = -1
    for ((i, c) in value.withIndex()) {
      when {
        c == '(' -> depth++
        c == ')' -> depth--
        c.isWhitespace() && depth == 0 -> last = i
      }
    }
    return last
  }

  /** Parses `#rgb`, `#rgba`, `#rrggbb`, `#rrggbbaa`, `rgb()`/`rgba()` and a few keywords into RGBA components (0-255, alpha 0-1). */
  internal fun parseColor(color: String): DoubleArray? {
    val c = color.trim().lowercase()
    return when {
      c.startsWith("#") -> {
        val hex = c.substring(1)
        val expanded =
          when (hex.length) {
            3,
            4 -> hex.map { "$it$it" }.joinToString("")
            6,
            8 -> hex
            else -> return null
          }
        val values = expanded.chunked(2).map { it.toIntOrNull(16) ?: return null }
        doubleArrayOf(values[0].toDouble(), values[1].toDouble(), values[2].toDouble(), (values.getOrNull(3) ?: 255) / 255.0)
      }
      c.startsWith("rgb(") || c.startsWith("rgba(") -> {
        val components = c.substringAfter('(').substringBeforeLast(')').split(',', ' ', '/').filter { it.isNotBlank() }
        if (components.size !in 3..4) return null
        // Channels are 0-255 (or percentages of that); alpha is 0-1 (or a percentage), clamped as in CSS.
        val channels = components.take(3).map { cssNumber(it, percentOf = 255.0) ?: return null }
        val alpha = components.getOrNull(3)?.let { cssNumber(it, percentOf = 1.0) ?: return null }?.coerceIn(0.0, 1.0) ?: 1.0
        doubleArrayOf(channels[0], channels[1], channels[2], alpha)
      }
      c == "white" -> doubleArrayOf(255.0, 255.0, 255.0, 1.0)
      c == "black" -> doubleArrayOf(0.0, 0.0, 0.0, 1.0)
      c == "transparent" -> doubleArrayOf(0.0, 0.0, 0.0, 0.0)
      else -> null
    }
  }

  /** Parses a CSS number, or a percentage of [percentOf]. */
  private fun cssNumber(component: String, percentOf: Double): Double? =
    if (component.endsWith("%")) component.removeSuffix("%").toDoubleOrNull()?.let { it / 100 * percentOf } else component.toDoubleOrNull()

  private fun formatColor(rgba: DoubleArray): String {
    val r = rgba[0].roundToInt().coerceIn(0, 255)
    val g = rgba[1].roundToInt().coerceIn(0, 255)
    val b = rgba[2].roundToInt().coerceIn(0, 255)
    val alpha = rgba[3].coerceIn(0.0, 1.0)
    return if (alpha >= 0.999) "#%02x%02x%02x".format(r, g, b)
    else "rgba($r,$g,$b,${"%.3f".format(Locale.ROOT, alpha).trimEnd('0').trimEnd('.')})"
  }

  /** Evaluates sums and differences of plain or pixel lengths, as in Pele's `calc(1.5 + 4px)`; anything else is returned as is. */
  internal fun calc(expression: String): String {
    var total = 0.0
    var index = 0
    while (index < expression.length) {
      val term = CALC_TERM.matchAt(expression, index) ?: return expression.trim()
      val sign = term.groups[1]?.value
      // Every term but the first needs an operator.
      if (sign == null && index > 0) return expression.trim()
      total += (if (sign == "-") -1 else 1) * term.groupValues[2].toDouble()
      index = term.range.last + 1
    }
    if (index == 0) return expression.trim()
    return if (total == total.toLong().toDouble()) total.toLong().toString() else total.toString()
  }
}
