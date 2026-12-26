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
package com.android.tools.idea.markdown.icons

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.io.HttpRequests
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.jetbrains.annotations.VisibleForTesting

/** State of a lazily fetched favicon for a web link. */
sealed interface FaviconState {
  data object Loading : FaviconState

  data object Unavailable : FaviconState

  data class Loaded(val bitmap: ImageBitmap) : FaviconState
}

/** Loads and caches favicons for `http://` and `https://` URLs. */
fun interface WebFaviconLoader {
  fun faviconFor(url: String): StateFlow<FaviconState>

  /** Returns the currently cached [FaviconState] for [url] without starting a network fetch, or null if not cached. */
  fun cachedFaviconFor(url: String): FaviconState? = null
}

/**
 * Provides the [WebFaviconLoader] used by Android Studio Markdown renderer to display favicons on `http://` and `https://` links. Null by
 * default so unit tests and previews do not perform network requests.
 */
val LocalWebFaviconLoader = staticCompositionLocalOf<WebFaviconLoader?> { null }

/**
 * The [LocalWebFaviconLoader] value for a host to provide: the shared [WebFaviconService] when [enabled], or null to disable web link
 * favicons. A loader that is already provided (such as a fake in a test) is kept.
 */
@Composable
fun webFavicons(enabled: Boolean = ApplicationManager.getApplication()?.isUnitTestMode == false): ProvidedValue<*> {
  val loader =
    LocalWebFaviconLoader.current
      ?: remember(enabled) { if (enabled && ApplicationManager.getApplication() != null) WebFaviconService.getInstance() else null }
  return LocalWebFaviconLoader provides loader
}

private val LOG = logger<WebFaviconService>()

internal const val MAX_FAVICON_BYTES = 128 * 1024
internal const val MAX_HTML_BYTES = 256 * 1024
internal const val MAX_FAVICON_DIMENSION_PX = 512
internal const val TARGET_FAVICON_MAX_PX = 64
private const val CONNECT_TIMEOUT_MS = 5_000
private const val READ_TIMEOUT_MS = 5_000
private const val MAX_REDIRECTS = 5
private const val MAX_HTML_FAVICON_CANDIDATES = 5
private const val DEFAULT_MAX_CACHE_ENTRIES = 256
private const val DEFAULT_MAX_CACHE_BYTES = 4L * 1024 * 1024
private const val DEFAULT_MAX_CONCURRENT_FETCHES = 4
private const val DEFAULT_NEGATIVE_CACHE_TTL_MS = 10 * 60 * 1000L

private val UNAVAILABLE_FLOW: StateFlow<FaviconState> = MutableStateFlow(FaviconState.Unavailable)
private val REDIRECT_STATUS_CODES =
  setOf(
    HttpURLConnection.HTTP_MOVED_PERM,
    HttpURLConnection.HTTP_MOVED_TEMP,
    HttpURLConnection.HTTP_SEE_OTHER,
    307,
    308,
  )

private val LINK_TAG_REGEX = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE)
private val ATTR_REGEX = Regex("""(?<=[\s"'/])([a-zA-Z_:][\w:.-]*+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
private val WHITESPACE_REGEX = Regex("""\s+""")
private val VALID_TLD_REGEX = Regex("""^(?:[a-z]{2,}|xn--[a-z0-9-]{2,})$""")
private val INTERNAL_HOST_DOMAINS =
  listOf(
    "localhost",
    "local",
    "internal",
    "corp",
    "intranet",
    "lan",
    "home.arpa",
    "localdomain",
    "googleplex.com",
    "googlers.com",
    "corp.goog",
    "googleprod.com",
  )
private val INTERNAL_GOOGLE_SUBDOMAINS =
  listOf("corp.google.com", "prod.google.com", "internal.google.com", "sandbox.google.com", "borg.google.com")
private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

/** Returns true if [url] is an `http://` or `https://` URL with a valid host. */
internal fun isWebUrl(url: String): Boolean = extractOrigin(url) != null

private fun hostOf(url: String): String? = runCatching { URI(url).host?.lowercase() }.getOrNull()

/** Returns true if [uri] uses `https://` on the default port (omitted or 443) with a non-blank host and no userinfo. */
internal fun isSafeHttpsUrl(uri: URI): Boolean {
  val scheme = uri.scheme?.lowercase() ?: return false
  if (scheme != "https") return false
  if (uri.rawUserInfo != null) return false
  if (uri.host.isNullOrBlank()) return false
  val port = uri.port
  return port == -1 || port == 443
}

/** Returns true if [url] parses as an `https://` URL on the default port with no userinfo. */
internal fun isSafeHttpsUrl(url: String): Boolean = runCatching { URI(url) }.getOrNull()?.let(::isSafeHttpsUrl) == true

/**
 * Returns true if [origin] is eligible for favicon fetching. Skips local/internal/corporate domains, IP literals (including non-standard
 * octal/hex/abbreviated IPv4 forms), non-default ports, userinfo, single-label hosts, and partial streaming hosts (TLD shorter than 2
 * characters). Internal `*.corp.google.com` origins are allowed only over `https://` and are never sent to the external registry.
 */
internal fun shouldFetchFavicon(origin: String): Boolean {
  val uri = runCatching { URI(origin) }.getOrNull() ?: return false
  if (uri.rawUserInfo != null) return false
  val scheme = uri.scheme?.lowercase() ?: return false
  if (scheme != "http" && scheme != "https") return false
  val port = uri.port
  val isDefaultPort = port == -1 || (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
  if (!isDefaultPort) return false
  val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
  if (INTERNAL_HOST_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }) {
    return false
  }
  if (host.startsWith("[") || host.contains(':')) return false
  if (host.endsWith(".") || host.contains("..")) return false
  val lastDot = host.lastIndexOf('.')
  if (lastDot <= 0) return false
  val tld = host.substring(lastDot + 1)
  if (!VALID_TLD_REGEX.matches(tld)) return false
  if (isInternalGoogleHost(host) && scheme != "https") return false
  return true
}

/**
 * Resolves a redirect `Location` header against [currentUrl] and verifies that it is an `https://` URL on the default port with no userinfo
 * and satisfies [isAllowedUrl]. Returns null if the redirect should be rejected.
 */
internal fun resolveAndValidateRedirect(currentUrl: String, location: String?, isAllowedUrl: (String) -> Boolean): String? {
  val rawLocation = location?.trim()?.takeIf { it.isNotEmpty() } ?: return null
  val currentUri = runCatching { URI(currentUrl) }.getOrNull() ?: return null
  val resolvedUri = runCatching { currentUri.resolve(rawLocation) }.getOrNull() ?: return null
  if (!isSafeHttpsUrl(resolvedUri)) return null
  val target = resolvedUri.toString()
  if (!isAllowedUrl(target)) return null
  return target
}

/** Returns true if [url] is an allowed redirect target for a favicon fetch. */
internal fun isAllowedFaviconRedirect(url: String, restrictToGoogle: Boolean): Boolean =
  if (restrictToGoogle) isGoogleOrGstaticDomain(url) else isGoogleCdnDomain(url)

private fun isInternalGoogleHost(host: String): Boolean = INTERNAL_GOOGLE_SUBDOMAINS.any { suffix ->
  host == suffix || host.endsWith(".$suffix")
}

/** Returns true if [origin]'s host is an internal-only Google subdomain that must not be queried via the external favicon registry. */
internal fun isInternalGoogleDomain(origin: String): Boolean = hostOf(origin)?.let(::isInternalGoogleHost) == true

/** Returns true if [origin]'s host is `google.com` or a subdomain of `google.com`. */
internal fun isGoogleDomain(origin: String): Boolean {
  val host = hostOf(origin) ?: return false
  return host == "google.com" || host.endsWith(".google.com")
}

/** Returns true if [url]'s host is `google.com`, `gstatic.com`, or a subdomain of either. */
internal fun isGoogleOrGstaticDomain(url: String): Boolean {
  val host = hostOf(url) ?: return false
  return host == "google.com" || host.endsWith(".google.com") || host == "gstatic.com" || host.endsWith(".gstatic.com")
}

/** Returns true if [url]'s host is a Google-owned CDN domain used by `t2.gstatic.com/faviconV2` redirects. */
internal fun isGoogleCdnDomain(url: String): Boolean {
  val host = hostOf(url) ?: return false
  return host == "google.com" ||
    host.endsWith(".google.com") ||
    host == "gstatic.com" ||
    host.endsWith(".gstatic.com") ||
    host == "googleusercontent.com" ||
    host.endsWith(".googleusercontent.com") ||
    host == "ggpht.com" ||
    host.endsWith(".ggpht.com")
}

/** Builds the Google favicon registry URL for a normalized [origin]. */
internal fun buildGoogleFaviconServiceUrl(origin: String): String {
  val encoded = URLEncoder.encode(origin, StandardCharsets.UTF_8)
  return "https://t2.gstatic.com/faviconV2?client=SOCIAL&type=FAVICON&fallback_opts=TYPE,SIZE,URL&url=$encoded&size=64"
}

/**
 * Returns the normalized `scheme://host[:port]` origin for an `http://` or `https://` URL without userinfo, or null otherwise. Only the
 * `scheme://authority` prefix (before `/`, `?`, or `#`) is parsed so unescaped characters in the path, query, or fragment do not prevent
 * origin extraction.
 */
internal fun extractOrigin(url: String): String? {
  val trimmed = url.trim()
  val schemeEnd =
    when {
      trimmed.startsWith("http://", ignoreCase = true) -> 7
      trimmed.startsWith("https://", ignoreCase = true) -> 8
      else -> return null
    }
  val authorityEnd = trimmed.indexOfAny(charArrayOf('/', '?', '#'), startIndex = schemeEnd).let { if (it < 0) trimmed.length else it }
  val originCandidate = trimmed.substring(0, authorityEnd)
  val uri = runCatching { URI(originCandidate) }.getOrNull() ?: return null
  if (uri.rawUserInfo != null) return null
  val scheme = uri.scheme?.lowercase() ?: return null
  if (scheme != "http" && scheme != "https") return null
  val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
  val port = uri.port
  if (port != -1 && port !in 1..65535) return null
  val includePort = port > 0 && !((scheme == "http" && port == 80) || (scheme == "https" && port == 443))
  return if (includePort) "$scheme://$host:$port" else "$scheme://$host"
}

/** Strips HTML `<!-- ... -->` comments in linear time without regex backtracking. */
private fun stripHtmlComments(html: String): String {
  var firstComment = html.indexOf("<!--")
  if (firstComment < 0) return html
  val sb = StringBuilder(html.length)
  var searchFrom = 0
  while (firstComment >= 0) {
    sb.append(html, searchFrom, firstComment)
    val endComment = html.indexOf("-->", firstComment + 4)
    if (endComment < 0) {
      return sb.toString()
    }
    searchFrom = endComment + 3
    firstComment = html.indexOf("<!--", searchFrom)
  }
  sb.append(html, searchFrom, html.length)
  return sb.toString()
}

/**
 * Extracts prioritized, deduplicated favicon candidate URLs from the beginning of an HTML document and resolves them against [baseUrl].
 * Only `https://` URLs on the default port with no userinfo matching [urlFilter] are returned.
 */
internal fun parseFaviconUrlsFromHtml(
  html: String,
  baseUrl: String,
  urlFilter: (String) -> Boolean = { true },
  maxCandidates: Int = MAX_HTML_FAVICON_CANDIDATES,
): List<String> {
  if (maxCandidates <= 0) return emptyList()
  val baseUri = runCatching { URI(baseUrl) }.getOrNull() ?: return emptyList()
  val withoutComments = stripHtmlComments(html)
  val buckets = Array(3) { mutableListOf<String>() }
  val seen = HashSet<String>()

  for (match in LINK_TAG_REGEX.findAll(withoutComments)) {
    val attrs = mutableMapOf<String, String>()
    for (attrMatch in ATTR_REGEX.findAll(match.value)) {
      val name = attrMatch.groupValues[1].lowercase()
      val value =
        when {
          attrMatch.groupValues[2].isNotEmpty() -> attrMatch.groupValues[2]
          attrMatch.groupValues[3].isNotEmpty() -> attrMatch.groupValues[3]
          else -> attrMatch.groupValues[4]
        }
      attrs[name] = value.trim()
    }
    val rel = attrs["rel"]?.lowercase() ?: continue
    val type = attrs["type"]?.lowercase()
    if (type == "image/svg+xml") continue
    val rawHref = attrs["href"]?.takeIf { it.isNotEmpty() } ?: continue
    val href = StringUtil.unescapeXmlEntities(rawHref).trim().takeIf { it.isNotEmpty() } ?: continue
    val relTokens = rel.split(WHITESPACE_REGEX).toSet()
    val priority =
      when {
        "icon" in relTokens && "shortcut" !in relTokens -> 0
        "icon" in relTokens -> 1
        "apple-touch-icon" in relTokens -> 2
        else -> continue
      }
    val resolved = runCatching { baseUri.resolve(href) }.getOrNull() ?: continue
    if (!isSafeHttpsUrl(resolved)) continue
    if (resolved.path?.lowercase()?.endsWith(".svg") == true) continue
    val resolvedUrl = resolved.toString()
    if (!urlFilter(resolvedUrl)) continue
    if (seen.add(resolvedUrl)) {
      buckets[priority].add(resolvedUrl)
    }
  }
  return buildList {
    for (bucket in buckets) {
      for (url in bucket) {
        add(url)
        if (size >= maxCandidates) return@buildList
      }
    }
  }
}

/**
 * Extracts the best favicon URL from the beginning of an HTML document and resolves it against [baseUrl]. Only `https://` URLs on the
 * default port with no userinfo matching [urlFilter] are returned.
 */
internal fun parseFaviconUrlFromHtml(html: String, baseUrl: String, urlFilter: (String) -> Boolean = { true }): String? =
  parseFaviconUrlsFromHtml(html, baseUrl, urlFilter, maxCandidates = 1).firstOrNull()

/**
 * Decodes raw image bytes into an [ImageBitmap], rejecting images that exceed [MAX_FAVICON_DIMENSION_PX] and downscaling decoded bitmaps
 * larger than [TARGET_FAVICON_MAX_PX] to cap memory usage. Supports PNG/JPEG/GIF/BMP via [ImageIO] as well as Windows `.ico` containers
 * (both embedded PNG entries and classic BMP/DIB entries at 1, 4, 8, 24, or 32 bpp).
 */
internal fun decodeFaviconBytes(bytes: ByteArray): ImageBitmap? {
  if (bytes.isEmpty() || bytes.size > MAX_FAVICON_BYTES) return null
  val decoded =
    try {
      if (isIcoContainer(bytes)) decodeIcoBytes(bytes) else decodeBoundedImage(bytes)
    } catch (e: Exception) {
      if (e is CancellationException || e is ControlFlowException) throw e
      null
    } ?: return null
  return downscaleIfNeeded(decoded).toComposeImageBitmap()
}

private fun downscaleIfNeeded(image: BufferedImage, maxDimensionPx: Int = TARGET_FAVICON_MAX_PX): BufferedImage {
  val width = image.width
  val height = image.height
  if (width <= maxDimensionPx && height <= maxDimensionPx) return image
  val scale = minOf(maxDimensionPx.toDouble() / width, maxDimensionPx.toDouble() / height)
  val targetWidth = (width * scale).toInt().coerceAtLeast(1)
  val targetHeight = (height * scale).toInt().coerceAtLeast(1)
  @Suppress("UndesirableClassUsage") val scaled = BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB)
  val graphics = scaled.createGraphics()
  try {
    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    graphics.drawImage(image, 0, 0, targetWidth, targetHeight, null)
  } finally {
    graphics.dispose()
  }
  return scaled
}

/** Reads image header dimensions via [ImageIO] and rejects oversized images before allocating the pixel buffer. */
private fun decodeBoundedImage(bytes: ByteArray): BufferedImage? {
  return try {
    ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { stream ->
      if (stream == null) return null
      val readers = ImageIO.getImageReaders(stream)
      if (!readers.hasNext()) return null
      val reader = readers.next()
      try {
        reader.setInput(stream, true, true)
        val width = reader.getWidth(0)
        val height = reader.getHeight(0)
        if (width !in 1..MAX_FAVICON_DIMENSION_PX || height !in 1..MAX_FAVICON_DIMENSION_PX) {
          return null
        }
        reader.read(0)
      } finally {
        reader.dispose()
      }
    }
  } catch (e: Exception) {
    if (e is CancellationException || e is ControlFlowException) throw e
    null
  }
}

private fun isIcoContainer(bytes: ByteArray): Boolean {
  if (bytes.size < 6) return false
  val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
  val reserved = buf.getShort(0).toInt() and 0xFFFF
  val type = buf.getShort(2).toInt() and 0xFFFF
  val count = buf.getShort(4).toInt() and 0xFFFF
  return reserved == 0 && type == 1 && count in 1..64 && (6 + count * 16) <= bytes.size
}

/**
 * Decodes the best icon entry in a Windows ICO container (preferring crisp 16–64px entries, PNG over BMP, and higher bit depth on ties).
 */
private fun decodeIcoBytes(bytes: ByteArray): BufferedImage? {
  val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
  val count = buf.getShort(4).toInt() and 0xFFFF
  val headerEnd = 6 + count * 16

  data class Candidate(val offset: Int, val size: Int, val isPng: Boolean, val score: Int)
  val candidates = mutableListOf<Candidate>()

  for (i in 0 until count) {
    val entryOffset = 6 + i * 16
    val rawWidth = bytes[entryOffset].toInt() and 0xFF
    val rawHeight = bytes[entryOffset + 1].toInt() and 0xFF
    val width = if (rawWidth == 0) 256 else rawWidth
    val height = if (rawHeight == 0) 256 else rawHeight
    val bpp = buf.getShort(entryOffset + 6).toInt() and 0xFFFF
    val size = buf.getInt(entryOffset + 8)
    val offset = buf.getInt(entryOffset + 12)
    if (size <= 0 || offset < headerEnd || offset.toLong() + size.toLong() > bytes.size.toLong()) continue

    val isPng = size > PNG_SIGNATURE.size && PNG_SIGNATURE.indices.all { j -> bytes[offset + j] == PNG_SIGNATURE[j] }
    val maxDim = maxOf(width, height)
    val sizeScore = if (maxDim in 16..64) 10_000 + maxDim * 10 else maxDim * 10
    val formatScore = if (isPng) 5_000 else bpp
    candidates.add(Candidate(offset = offset, size = size, isPng = isPng, score = sizeScore + formatScore))
  }

  candidates.sortByDescending { it.score }
  for (candidate in candidates) {
    val entryBytes = bytes.copyOfRange(candidate.offset, candidate.offset + candidate.size)
    val decoded =
      if (candidate.isPng) {
        decodeBoundedImage(entryBytes)
      } else {
        decodeIcoBmpEntry(entryBytes)
      }
    if (decoded != null) return decoded
  }
  return null
}

/**
 * Decodes an uncompressed Windows DIB (`BITMAPINFOHEADER`) entry from an ICO container, supporting 1, 4, 8, 24, and 32 bits per pixel plus
 * the 1-bpp AND transparency mask.
 */
private fun decodeIcoBmpEntry(entry: ByteArray): BufferedImage? {
  if (entry.size < 40) return null
  val buf = ByteBuffer.wrap(entry).order(ByteOrder.LITTLE_ENDIAN)
  val headerSize = buf.getInt(0)
  if (headerSize < 40 || headerSize > entry.size) return null

  val width = buf.getInt(4)
  // ICO DIB height includes both the XOR color bitmap and the 1-bpp AND mask.
  val rawHeight = buf.getInt(8)
  val isTopDown = rawHeight < 0
  val fullHeight = abs(rawHeight)
  val height = fullHeight / 2
  val bpp = buf.getShort(14).toInt() and 0xFFFF
  val compression = buf.getInt(16)
  val colorsUsed = buf.getInt(32)

  if (width !in 1..MAX_FAVICON_DIMENSION_PX || height !in 1..MAX_FAVICON_DIMENSION_PX) return null
  if (compression != 0) return null // BI_RGB only
  if (bpp !in listOf(1, 4, 8, 24, 32)) return null

  val paletteEntries =
    if (bpp <= 8) {
      val maxPaletteEntries = 1 shl bpp
      when {
        colorsUsed == 0 -> maxPaletteEntries
        colorsUsed in 1..maxPaletteEntries -> colorsUsed
        else -> return null
      }
    } else {
      0
    }
  val paletteOffset = headerSize
  val paletteSize = paletteEntries * 4
  val xorOffset = paletteOffset + paletteSize
  if (xorOffset > entry.size) return null

  val palette = IntArray(paletteEntries)
  for (i in 0 until paletteEntries) {
    val p = paletteOffset + i * 4
    val b = entry[p].toInt() and 0xFF
    val g = entry[p + 1].toInt() and 0xFF
    val r = entry[p + 2].toInt() and 0xFF
    palette[i] = (r shl 16) or (g shl 8) or b
  }

  val xorRowStride = ((width * bpp + 31) / 32) * 4
  val andRowStride = ((width + 31) / 32) * 4
  val andOffset = xorOffset + xorRowStride * height
  if (andOffset > entry.size) return null
  val hasAndMask = andOffset + andRowStride * height <= entry.size

  @Suppress("UndesirableClassUsage") val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
  var hasNonZeroAlpha = false

  for (row in 0 until height) {
    val y = if (isTopDown) row else (height - 1 - row)
    val rowOffset = xorOffset + row * xorRowStride
    for (x in 0 until width) {
      val argb =
        when (bpp) {
          32 -> {
            val p = rowOffset + x * 4
            val b = entry[p].toInt() and 0xFF
            val g = entry[p + 1].toInt() and 0xFF
            val r = entry[p + 2].toInt() and 0xFF
            val a = entry[p + 3].toInt() and 0xFF
            if (a != 0) hasNonZeroAlpha = true
            (a shl 24) or (r shl 16) or (g shl 8) or b
          }
          24 -> {
            val p = rowOffset + x * 3
            val b = entry[p].toInt() and 0xFF
            val g = entry[p + 1].toInt() and 0xFF
            val r = entry[p + 2].toInt() and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
          }
          8 -> {
            val index = entry[rowOffset + x].toInt() and 0xFF
            if (index < palette.size) (0xFF shl 24) or palette[index] else 0
          }
          4 -> {
            val byteVal = entry[rowOffset + x / 2].toInt() and 0xFF
            val index = if (x % 2 == 0) (byteVal ushr 4) else (byteVal and 0x0F)
            if (index < palette.size) (0xFF shl 24) or palette[index] else 0
          }
          1 -> {
            val byteVal = entry[rowOffset + x / 8].toInt() and 0xFF
            val index = (byteVal ushr (7 - (x % 8))) and 1
            if (index < palette.size) (0xFF shl 24) or palette[index] else 0
          }
          else -> 0
        }
      image.setRGB(x, y, argb)
    }
  }

  // Apply the 1-bpp AND mask for <=24bpp icons, or for 32bpp icons whose alpha channel is entirely zero.
  if (hasAndMask && (bpp < 32 || !hasNonZeroAlpha)) {
    for (row in 0 until height) {
      val y = if (isTopDown) row else (height - 1 - row)
      val maskRowOffset = andOffset + row * andRowStride
      for (x in 0 until width) {
        val maskByte = entry[maskRowOffset + x / 8].toInt() and 0xFF
        val isTransparent = ((maskByte ushr (7 - (x % 8))) and 1) != 0
        val rgb = image.getRGB(x, y) and 0x00FFFFFF
        image.setRGB(x, y, if (isTransparent) rgb else ((0xFF shl 24) or rgb))
      }
    }
  }

  return image
}

internal data class FetchedHtml(val html: String, val finalUrl: String)

@VisibleForTesting
internal class DefaultWebFaviconLoader(
  private val coroutineScope: CoroutineScope,
  private val iconFetcher: (url: String) -> ByteArray?,
  private val htmlFetcher: (origin: String) -> FetchedHtml?,
  private val decoder: (ByteArray) -> ImageBitmap? = ::decodeFaviconBytes,
  private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
  private val maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES,
  private val negativeCacheTtlMillis: Long = DEFAULT_NEGATIVE_CACHE_TTL_MS,
  private val clock: () -> Long = System::currentTimeMillis,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(DEFAULT_MAX_CONCURRENT_FETCHES),
) : WebFaviconLoader {

  private class CacheEntry(val state: MutableStateFlow<FaviconState>)

  private class LoadedCacheEntry(val entry: CacheEntry, val byteCount: Long)

  private val lock = Any()
  private val inFlight = HashMap<String, CacheEntry>()
  private val loadedCache = LinkedHashMap<String, LoadedCacheEntry>(maxCacheEntries.coerceAtLeast(1), 0.75f, true)
  private val negativeCache = LinkedHashMap<String, Long>(maxCacheEntries.coerceAtLeast(1), 0.75f, false)
  private var cachedBitmapBytes = 0L

  override fun cachedFaviconFor(url: String): FaviconState? {
    val origin = extractOrigin(url) ?: return FaviconState.Unavailable
    if (!shouldFetchFavicon(origin)) return FaviconState.Unavailable
    val now = clock()
    return synchronized(lock) {
      loadedCache[origin]?.let {
        return@synchronized it.entry.state.value
      }
      inFlight[origin]?.let {
        return@synchronized it.state.value
      }
      val failedAt = negativeCache[origin]
      if (failedAt != null) {
        if ((now - failedAt) < negativeCacheTtlMillis) {
          return@synchronized FaviconState.Unavailable
        }
        negativeCache.remove(origin)
      }
      null
    }
  }

  override fun faviconFor(url: String): StateFlow<FaviconState> {
    val origin = extractOrigin(url) ?: return UNAVAILABLE_FLOW
    if (!shouldFetchFavicon(origin)) return UNAVAILABLE_FLOW
    if (!coroutineScope.isActive) return UNAVAILABLE_FLOW
    val now = clock()
    val entryToFetch: CacheEntry

    synchronized(lock) {
      loadedCache[origin]?.let {
        return it.entry.state
      }
      inFlight[origin]?.let {
        return it.state
      }
      val failedAt = negativeCache[origin]
      if (failedAt != null) {
        if ((now - failedAt) < negativeCacheTtlMillis) {
          return UNAVAILABLE_FLOW
        }
        negativeCache.remove(origin)
      }
      val created = CacheEntry(state = MutableStateFlow(FaviconState.Loading))
      inFlight[origin] = created
      entryToFetch = created
    }

    val job =
      coroutineScope.launch(ioDispatcher) {
        var bitmap: ImageBitmap? = null
        var aborted = true
        try {
          currentCoroutineContext().ensureActive()
          bitmap = runInterruptible { fetchFaviconForOrigin(origin) }
          currentCoroutineContext().ensureActive()
          aborted = false
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          if (e is ControlFlowException) {
            throw CancellationException("Favicon fetch aborted", e)
          }
          aborted = false
          LOG.debug("Unexpected error loading favicon for $origin: ${e.message}")
        } finally {
          synchronized(lock) {
            if (aborted) {
              if (inFlight.remove(origin, entryToFetch)) {
                entryToFetch.state.value = FaviconState.Unavailable
              }
            } else if (bitmap != null) {
              inFlight.remove(origin, entryToFetch)
              entryToFetch.state.value = FaviconState.Loaded(bitmap)
              putLoadedEntryLocked(origin, entryToFetch, bitmap)
            } else {
              inFlight.remove(origin, entryToFetch)
              entryToFetch.state.value = FaviconState.Unavailable
              putNegativeEntryLocked(origin, clock())
            }
          }
        }
      }

    // Handle cancellation before the coroutine body enters try/finally (e.g. an already-cancelled scope).
    job.invokeOnCompletion { cause ->
      if (cause != null) {
        synchronized(lock) {
          if (inFlight.remove(origin, entryToFetch)) {
            entryToFetch.state.value = FaviconState.Unavailable
          }
        }
      }
    }

    return entryToFetch.state
  }

  private fun putLoadedEntryLocked(origin: String, entry: CacheEntry, bitmap: ImageBitmap) {
    val byteCount = bitmap.width.toLong() * bitmap.height.toLong() * 4L
    negativeCache.remove(origin)
    loadedCache.remove(origin)?.let { cachedBitmapBytes -= it.byteCount }
    if (maxCacheEntries <= 0 || byteCount > maxCacheBytes) return
    loadedCache[origin] = LoadedCacheEntry(entry = entry, byteCount = byteCount)
    cachedBitmapBytes += byteCount
    val iterator = loadedCache.entries.iterator()
    while ((loadedCache.size > maxCacheEntries || cachedBitmapBytes > maxCacheBytes) && iterator.hasNext()) {
      val eldest = iterator.next()
      cachedBitmapBytes -= eldest.value.byteCount
      iterator.remove()
    }
  }

  private fun putNegativeEntryLocked(origin: String, failedAtMillis: Long) {
    if (maxCacheEntries <= 0) return
    negativeCache.remove(origin)
    negativeCache[origin] = failedAtMillis
    val iterator = negativeCache.entries.iterator()
    while (negativeCache.size > maxCacheEntries && iterator.hasNext()) {
      iterator.next()
      iterator.remove()
    }
  }

  private fun fetchFaviconForOrigin(origin: String): ImageBitmap? {
    // 1. Primary: fetch via Google's favicon registry so we avoid contacting arbitrary third-party hosts directly.
    // Skip internal Google origins (e.g. *.corp.google.com) so internal hostnames are never sent to the external registry.
    if (!isInternalGoogleDomain(origin)) {
      checkNotInterrupted()
      val registryBytes = iconFetcher(buildGoogleFaviconServiceUrl(origin))
      if (registryBytes != null) {
        decoder(registryBytes)?.let {
          return it
        }
      }
    }

    // 2. Fallback (https://*.google.com on default port only): try direct /favicon.ico and HTML <link rel="icon"> discovery
    // for internal/unindexed Google hosts.
    if (!isSafeHttpsUrl(origin) || !isGoogleDomain(origin)) return null

    checkNotInterrupted()
    val defaultBytes = iconFetcher("$origin/favicon.ico")
    if (defaultBytes != null) {
      decoder(defaultBytes)?.let {
        return it
      }
    }

    checkNotInterrupted()
    val fetchedHtml = htmlFetcher(origin) ?: return null
    val iconUrls = parseFaviconUrlsFromHtml(fetchedHtml.html, fetchedHtml.finalUrl, ::isGoogleOrGstaticDomain)
    for (iconUrl in iconUrls) {
      checkNotInterrupted()
      val iconBytes = iconFetcher(iconUrl) ?: continue
      decoder(iconBytes)?.let {
        return it
      }
    }
    return null
  }
}

private fun checkNotInterrupted() {
  if (Thread.currentThread().isInterrupted) {
    throw CancellationException("Favicon fetch interrupted")
  }
}

internal fun rethrowIfCancelled(e: Exception) {
  if (e is CancellationException) throw e
  if (e is ControlFlowException) throw CancellationException("Favicon fetch aborted", e)
  if (e is InterruptedException || (e is InterruptedIOException && e !is SocketTimeoutException) || Thread.currentThread().isInterrupted) {
    throw CancellationException("Favicon fetch interrupted", e)
  }
}

@Service(Service.Level.APP)
class WebFaviconService(coroutineScope: CoroutineScope) : WebFaviconLoader {
  private val delegate =
    DefaultWebFaviconLoader(
      coroutineScope = coroutineScope,
      iconFetcher = ::fetchIconBytes,
      htmlFetcher = ::fetchHtmlPrefix,
    )

  override fun faviconFor(url: String): StateFlow<FaviconState> = delegate.faviconFor(url)

  override fun cachedFaviconFor(url: String): FaviconState? = delegate.cachedFaviconFor(url)

  companion object {
    fun getInstance(): WebFaviconService = service()

    private fun fetchIconBytes(url: String): ByteArray? {
      if (!isSafeHttpsUrl(url)) return null
      val restrictToGoogle = !url.startsWith("https://t2.gstatic.com/faviconV2?")
      return try {
        fetchFollowingRedirects(
          initialUrl = url,
          isAllowedUrl = { target -> isAllowedFaviconRedirect(target, restrictToGoogle) },
        ) { request ->
          val bytes = request.inputStream.use { it.readNBytes(MAX_FAVICON_BYTES + 1) }
          if (bytes.size > MAX_FAVICON_BYTES) null else bytes
        }
      } catch (e: Exception) {
        rethrowIfCancelled(e)
        LOG.debug("Failed to fetch favicon from $url: ${e.message}")
        null
      }
    }

    private fun fetchHtmlPrefix(origin: String): FetchedHtml? {
      if (!isSafeHttpsUrl(origin) || !isGoogleDomain(origin)) return null
      return try {
        fetchFollowingRedirects(
          initialUrl = origin,
          isAllowedUrl = ::isGoogleOrGstaticDomain,
        ) { request ->
          val contentType = request.connection.contentType?.lowercase()
          if (contentType != null && !contentType.contains("html") && !contentType.contains("xml")) {
            return@fetchFollowingRedirects null
          }
          val html = request.inputStream.use { it.readNBytes(MAX_HTML_BYTES) }.toString(StandardCharsets.UTF_8)
          FetchedHtml(html = html, finalUrl = request.url)
        }
      } catch (e: Exception) {
        rethrowIfCancelled(e)
        LOG.debug("Failed to fetch HTML for favicon discovery from $origin: ${e.message}")
        null
      }
    }

    private fun <T> fetchFollowingRedirects(
      initialUrl: String,
      isAllowedUrl: (String) -> Boolean,
      reader: (HttpRequests.Request) -> T?,
    ): T? {
      var currentUrl = initialUrl
      for (hop in 0..MAX_REDIRECTS) {
        checkNotInterrupted()
        var redirectTarget: String? = null
        val result =
          HttpRequests.request(currentUrl).followRedirects(false).connectTimeout(CONNECT_TIMEOUT_MS).readTimeout(READ_TIMEOUT_MS).connect {
            request ->
            val httpConnection = request.connection as? HttpURLConnection
            if (httpConnection != null && httpConnection.responseCode in REDIRECT_STATUS_CODES) {
              if (hop >= MAX_REDIRECTS) {
                LOG.debug("Too many redirects while fetching favicon from $initialUrl")
                return@connect null
              }
              val location = httpConnection.getHeaderField("Location")
              redirectTarget = resolveAndValidateRedirect(currentUrl, location, isAllowedUrl)
              if (redirectTarget == null) {
                LOG.debug("Rejected redirect from $currentUrl to $location")
              }
              return@connect null
            }
            reader(request)
          }
        val nextUrl = redirectTarget
        if (nextUrl != null) {
          currentUrl = nextUrl
          continue
        }
        return result
      }
      return null
    }
  }
}
