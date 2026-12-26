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

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import com.android.tools.idea.markdown.ui.LinkIconInlineRenderer
import com.android.tools.idea.markdown.ui.buildSearchHighlightRegex
import com.android.tools.idea.markdown.ui.findSearchMatchOccurrences
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.diagnostic.ControlFlowException
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.rendering.DefaultInlineMarkdownRenderer
import org.jetbrains.jewel.markdown.rendering.InlinesStyling
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalJewelApi::class)
class WebFaviconLoaderTest {
  private val scope = CoroutineScope(SupervisorJob())

  @After
  fun tearDown() {
    scope.cancel()
  }

  @Test
  fun extractOrigin_normalizesSchemeHostAndDefaultPorts() {
    assertThat(extractOrigin("https://Example.COM/path/to/page?a=1#frag")).isEqualTo("https://example.com")
    assertThat(extractOrigin("https://example.com:443/foo")).isEqualTo("https://example.com")
    assertThat(extractOrigin("http://example.com:80/foo")).isEqualTo("http://example.com")
    assertThat(extractOrigin("http://example.com:8080/foo")).isEqualTo("http://example.com:8080")
    assertThat(extractOrigin("https://example.com/api/{id}?q=a|b&arr=[0]#a b")).isEqualTo("https://example.com")
    assertThat(extractOrigin("https://user:pass@example.com/foo")).isNull()
    assertThat(extractOrigin("https://example.com:99999/foo")).isNull()
    assertThat(extractOrigin("file:///tmp/Foo.kt")).isNull()
    assertThat(extractOrigin("mailto:user@example.com")).isNull()
    assertThat(extractOrigin("javascript:alert(1)")).isNull()
    assertThat(extractOrigin("not a url")).isNull()
    assertThat(isWebUrl("https://developer.android.com/docs")).isTrue()
    assertThat(isWebUrl("https://example.com/users/{id}")).isTrue()
    assertThat(isWebUrl("app/src/Main.kt")).isFalse()
  }

  @Test
  fun parseFaviconUrlFromHtml_prefersStandardIconAndResolvesRelativeUrls() {
    val html =
      """
      <html><head>
        <link rel="apple-touch-icon" href="/apple.png">
        <link rel="shortcut icon" href="//cdn.example.com/shortcut.ico">
        <link rel="icon" type="image/png" href="/assets/icon.png">
      </head></html>
      """
        .trimIndent()

    assertThat(parseFaviconUrlFromHtml(html, "https://example.com")).isEqualTo("https://example.com/assets/icon.png")
  }

  @Test
  fun parseFaviconUrlFromHtml_handlesShortcutIconProtocolRelativeAndRejectsNonHttp() {
    val shortcutHtml = """<link rel="shortcut icon" href="//cdn.example.com/fav.png">"""
    assertThat(parseFaviconUrlFromHtml(shortcutHtml, "https://example.com")).isEqualTo("https://cdn.example.com/fav.png")

    val jsHtml = """<link rel="icon" href="javascript:alert(1)">"""
    assertThat(parseFaviconUrlFromHtml(jsHtml, "https://example.com")).isNull()

    val dataHtml = """<link rel="icon" href="data:image/png;base64,AAAA">"""
    assertThat(parseFaviconUrlFromHtml(dataHtml, "https://example.com")).isNull()
  }

  @Test
  fun parseFaviconUrlFromHtml_stripsCommentsUnescapesEntitiesAndUsesFinalUrl() {
    val html =
      """
      <html><head>
        <!-- <link rel="icon" href="/commented-out.png"> -->
        <link rel="icon" href="icons/fav.png?a=1&amp;b=2">
      </head></html>
      """
        .trimIndent()

    assertThat(parseFaviconUrlFromHtml(html, "https://docs.example.com/sub/index.html"))
      .isEqualTo("https://docs.example.com/sub/icons/fav.png?a=1&b=2")
  }

  @Test
  fun parseFaviconUrlFromHtml_skipsSvgIconsAndUsesNextDecodableIcon() {
    val html =
      """
      <html><head>
        <link rel="icon" type="image/svg+xml" href="/favicon.svg">
        <link rel="icon" href="/alt.svg?v=1">
        <link rel="icon" type="image/png" href="/favicon.png">
      </head></html>
      """
        .trimIndent()

    assertThat(parseFaviconUrlFromHtml(html, "https://example.com")).isEqualTo("https://example.com/favicon.png")
    assertThat(parseFaviconUrlFromHtml("""<link rel="icon" type="image/svg+xml" href="/only.svg">""", "https://example.com")).isNull()
  }

  @Test
  fun parseFaviconUrlFromHtml_skipsDisallowedDomainsAndUsesLaterAllowedIcon() {
    val html =
      """
      <html><head>
        <link rel="icon" href="https://evil.example/first.png">
        <link rel="shortcut icon" href="https://www.gstatic.com/fallback.png">
      </head></html>
      """
        .trimIndent()

    assertThat(parseFaviconUrlFromHtml(html, "https://docs.google.com", ::isGoogleOrGstaticDomain))
      .isEqualTo("https://www.gstatic.com/fallback.png")
  }

  @Test
  fun parseFaviconUrlFromHtml_rejectsInsecureNonDefaultPortAndUserInfo() {
    val html =
      """
      <html><head>
        <link rel="icon" href="http://www.gstatic.com/insecure.png">
        <link rel="icon" href="https://www.gstatic.com:8443/port.png">
        <link rel="icon" href="https://user:pass@www.gstatic.com/cred.png">
        <link rel="shortcut icon" href="https://www.gstatic.com/secure.png">
      </head></html>
      """
        .trimIndent()

    assertThat(parseFaviconUrlFromHtml(html, "https://docs.google.com", ::isGoogleOrGstaticDomain))
      .isEqualTo("https://www.gstatic.com/secure.png")
    // Even with an http:// base URL, cleartext http:// icon targets are rejected.
    assertThat(parseFaviconUrlFromHtml("""<link rel="icon" href="/only-http.png">""", "http://docs.google.com")).isNull()
    assertThat(parseFaviconUrlFromHtml("""<link rel="icon" href="http://www.gstatic.com/only-http.png">""", "https://docs.google.com"))
      .isNull()
  }

  @Test
  fun parseFaviconUrlsFromHtml_returnsPrioritizedDeduplicatedListAndHandlesUnclosedComments() {
    val html =
      """
      <html><head>
        <link rel="apple-touch-icon" href="/apple.png">
        <link rel="shortcut icon" href="/shortcut.ico">
        <link rel="icon" href="/first.png">
        <link rel="icon" href="/first.png">
        <link rel="icon" href="/second.png">
      </head></html>
      """
        .trimIndent()

    assertThat(parseFaviconUrlsFromHtml(html, "https://docs.google.com"))
      .containsExactly(
        "https://docs.google.com/first.png",
        "https://docs.google.com/second.png",
        "https://docs.google.com/shortcut.ico",
        "https://docs.google.com/apple.png",
      )
      .inOrder()

    // Repeated unclosed comment starts must not backtrack quadratically.
    val adversarialComments = "<link rel=\"icon\" href=\"/ok.png\">" + "<!-- ".repeat(10_000)
    assertThat(parseFaviconUrlsFromHtml(adversarialComments, "https://docs.google.com")).containsExactly("https://docs.google.com/ok.png")

    // Long attribute-like tokens without '=' must not cause quadratic regex backtracking.
    val adversarialAttrs = "<link " + "a-".repeat(20_000) + "> <link rel=\"icon\"href=\"/tight.png\">"
    assertThat(parseFaviconUrlsFromHtml(adversarialAttrs, "https://docs.google.com")).containsExactly("https://docs.google.com/tight.png")
  }

  @Test
  fun shouldFetchFavicon_skipsLocalInternalIpNonDefaultPortAndPartialHosts() {
    assertThat(shouldFetchFavicon("https://developer.android.com")).isTrue()
    assertThat(shouldFetchFavicon("https://issuetracker.google.com")).isTrue()
    assertThat(shouldFetchFavicon("https://example.io")).isTrue()
    assertThat(shouldFetchFavicon("https://critique.corp.google.com")).isTrue()

    assertThat(shouldFetchFavicon("http://localhost:8080")).isFalse()
    assertThat(shouldFetchFavicon("http://app.localhost")).isFalse()
    assertThat(shouldFetchFavicon("http://printer.local")).isFalse()
    assertThat(shouldFetchFavicon("https://service.internal")).isFalse()
    assertThat(shouldFetchFavicon("https://wiki.corp")).isFalse()
    assertThat(shouldFetchFavicon("https://app.intranet")).isFalse()
    assertThat(shouldFetchFavicon("https://router.lan")).isFalse()
    assertThat(shouldFetchFavicon("https://home.arpa")).isFalse()
    assertThat(shouldFetchFavicon("https://nas.home.arpa")).isFalse()
    assertThat(shouldFetchFavicon("https://box.localdomain")).isFalse()
    assertThat(shouldFetchFavicon("https://googleplex.com")).isFalse()
    assertThat(shouldFetchFavicon("https://foo.googleplex.com")).isFalse()
    assertThat(shouldFetchFavicon("https://googlers.com")).isFalse()
    assertThat(shouldFetchFavicon("https://workstation.c.googlers.com")).isFalse()
    assertThat(shouldFetchFavicon("https://corp.goog")).isFalse()
    assertThat(shouldFetchFavicon("https://foo.corp.goog")).isFalse()
    assertThat(shouldFetchFavicon("https://app.ext.corp.goog")).isFalse()
    assertThat(shouldFetchFavicon("https://googleprod.com")).isFalse()
    assertThat(shouldFetchFavicon("https://service.googleprod.com")).isFalse()
    assertThat(shouldFetchFavicon("https://app.proxy.googleprod.com")).isFalse()
    assertThat(shouldFetchFavicon("http://critique.corp.google.com")).isFalse()
    assertThat(shouldFetchFavicon("http://example.com:8080")).isFalse()
    assertThat(shouldFetchFavicon("https://example.com:8443")).isFalse()
    assertThat(shouldFetchFavicon("http://intranet")).isFalse()
    assertThat(shouldFetchFavicon("https://developer.a")).isFalse()
    assertThat(shouldFetchFavicon("http://127.0.0.1:8080")).isFalse()
    assertThat(shouldFetchFavicon("http://10.0.0.1")).isFalse()
    assertThat(shouldFetchFavicon("http://192.168.1.1")).isFalse()
    assertThat(shouldFetchFavicon("http://172.16.0.1")).isFalse()
    assertThat(shouldFetchFavicon("http://0177.0.0.01")).isFalse()
    assertThat(shouldFetchFavicon("http://0x7f.0.0.01")).isFalse()
    assertThat(shouldFetchFavicon("http://127.01")).isFalse()
    assertThat(shouldFetchFavicon("http://[::1]:8080")).isFalse()
  }

  @Test
  fun resolveAndValidateRedirect_validatesSchemePortUserInfoAndDomain() {
    assertThat(resolveAndValidateRedirect("https://foo.google.com/a", "/b", ::isGoogleOrGstaticDomain))
      .isEqualTo("https://foo.google.com/b")
    assertThat(resolveAndValidateRedirect("https://foo.google.com/a", "https://www.gstatic.com/icon.png", ::isGoogleOrGstaticDomain))
      .isEqualTo("https://www.gstatic.com/icon.png")
    assertThat(resolveAndValidateRedirect("https://foo.google.com/a", "https://evil.example/icon.png", ::isGoogleOrGstaticDomain)).isNull()
    assertThat(resolveAndValidateRedirect("https://foo.google.com/a", "http://foo.google.com/b", ::isGoogleOrGstaticDomain)).isNull()
    assertThat(resolveAndValidateRedirect("http://foo.google.com/a", "http://foo.google.com/b", ::isGoogleOrGstaticDomain)).isNull()
    assertThat(resolveAndValidateRedirect("https://foo.google.com/a", "https://foo.google.com:8443/b", ::isGoogleOrGstaticDomain)).isNull()
    assertThat(resolveAndValidateRedirect("https://foo.google.com/a", "https://user:pass@foo.google.com/b", ::isGoogleOrGstaticDomain))
      .isNull()
    assertThat(resolveAndValidateRedirect("https://foo.google.com/a", "file:///etc/passwd", ::isGoogleOrGstaticDomain)).isNull()
    assertThat(resolveAndValidateRedirect("https://foo.google.com/a", null, ::isGoogleOrGstaticDomain)).isNull()

    // Intentionally uses https:// (not http://) so the redirect passes isSafeHttpsUrl and exercises domain rejection for localhost.
    val localhostHttpsUrl = "https://localhost/icon.png" // NOTYPO
    assertThat(
        resolveAndValidateRedirect("https://t2.gstatic.com/faviconV2", localhostHttpsUrl) {
          isAllowedFaviconRedirect(it, restrictToGoogle = false)
        }
      )
      .isNull()
    assertThat(
        resolveAndValidateRedirect("https://t2.gstatic.com/faviconV2", "https://127.0.0.1/icon.png") {
          isAllowedFaviconRedirect(it, restrictToGoogle = false)
        }
      )
      .isNull()
    assertThat(
        resolveAndValidateRedirect("https://t2.gstatic.com/faviconV2", "https://[::1]/icon.png") {
          isAllowedFaviconRedirect(it, restrictToGoogle = false)
        }
      )
      .isNull()
    assertThat(
        resolveAndValidateRedirect("https://t2.gstatic.com/faviconV2", "https://evil.example/icon.png") {
          isAllowedFaviconRedirect(it, restrictToGoogle = false)
        }
      )
      .isNull()
    assertThat(
        resolveAndValidateRedirect("https://t2.gstatic.com/faviconV2", "https://lh3.googleusercontent.com/icon.png") {
          isAllowedFaviconRedirect(it, restrictToGoogle = false)
        }
      )
      .isEqualTo("https://lh3.googleusercontent.com/icon.png")
    assertThat(
        resolveAndValidateRedirect("https://t2.gstatic.com/faviconV2", "https://yt3.ggpht.com/icon.png") {
          isAllowedFaviconRedirect(it, restrictToGoogle = false)
        }
      )
      .isEqualTo("https://yt3.ggpht.com/icon.png")
  }

  @Test
  fun decodeFaviconBytes_decodesPngAndEmbeddedPngInIco() {
    val pngBytes = createTestPngBytes()
    assertThat(decodeFaviconBytes(pngBytes)).isNotNull()

    val icoBytes = wrapEntryInIco(pngBytes, width = 16, height = 16, bpp = 32)
    assertThat(decodeFaviconBytes(icoBytes)).isNotNull()
    assertThat(decodeFaviconBytes(byteArrayOf(1, 2, 3, 4))).isNull()
  }

  @Test
  fun decodeFaviconBytes_downscalesLargeImagesAndRejectsOversizedPayloadAndDimensions() {
    val oversizedPayload = ByteArray(MAX_FAVICON_BYTES + 1)
    assertThat(decodeFaviconBytes(oversizedPayload)).isNull()

    val largeImg = BufferedImage(256, 128, BufferedImage.TYPE_INT_ARGB)
    val largePng = ByteArrayOutputStream().also { ImageIO.write(largeImg, "png", it) }.toByteArray()
    val downscaled = decodeFaviconBytes(largePng)
    assertThat(downscaled).isNotNull()
    assertThat(downscaled!!.width).isEqualTo(TARGET_FAVICON_MAX_PX)
    assertThat(downscaled.height).isEqualTo(TARGET_FAVICON_MAX_PX / 2)

    val hugeImg = BufferedImage(MAX_FAVICON_DIMENSION_PX + 1, 16, BufferedImage.TYPE_INT_ARGB)
    val hugePng = ByteArrayOutputStream().also { ImageIO.write(hugeImg, "png", it) }.toByteArray()
    assertThat(decodeFaviconBytes(hugePng)).isNull()

    val hugeEmbeddedIco = wrapEntryInIco(hugePng, width = 16, height = 16, bpp = 32)
    assertThat(decodeFaviconBytes(hugeEmbeddedIco)).isNull()
  }

  @Test
  fun decodeFaviconBytes_decodesClassicBmpIcoEntries() {
    val bmp32 = createTestBmpIcoEntry(width = 16, height = 16, bpp = 32)
    val decoded32 = decodeFaviconBytes(wrapEntryInIco(bmp32, width = 16, height = 16, bpp = 32))
    assertThat(decoded32).isNotNull()
    assertThat(decoded32!!.width).isEqualTo(16)
    assertThat(decoded32.height).isEqualTo(16)

    val bmp8 = createTestBmpIcoEntry(width = 16, height = 16, bpp = 8)
    val decoded8 = decodeFaviconBytes(wrapEntryInIco(bmp8, width = 16, height = 16, bpp = 8))
    assertThat(decoded8).isNotNull()
    assertThat(decoded8!!.width).isEqualTo(16)

    val bmp4 = createTestBmpIcoEntry(width = 16, height = 16, bpp = 4)
    val decoded4 = decodeFaviconBytes(wrapEntryInIco(bmp4, width = 16, height = 16, bpp = 4))
    assertThat(decoded4).isNotNull()
    assertThat(decoded4!!.width).isEqualTo(16)

    val bmp1 = createTestBmpIcoEntry(width = 2, height = 2, bpp = 1)
    val decoded1 = decodeFaviconBytes(wrapEntryInIco(bmp1, width = 2, height = 2, bpp = 1))
    assertThat(decoded1).isNotNull()
    assertThat(decoded1!!.toAwtImage().getRGB(0, 1)).isEqualTo(0xFFFF0000.toInt())
    assertThat(decoded1.toAwtImage().getRGB(1, 1) ushr 24).isEqualTo(0)

    val bmp24TopDown = createTestBmpIcoEntry(width = 2, height = 2, bpp = 24, topDown = true)
    val decoded24 = decodeFaviconBytes(wrapEntryInIco(bmp24TopDown, width = 2, height = 2, bpp = 24))
    assertThat(decoded24).isNotNull()
    assertThat(decoded24!!.toAwtImage().getRGB(0, 0)).isEqualTo(0xFF00FF00.toInt())
    assertThat(decoded24.toAwtImage().getRGB(1, 0) ushr 24).isEqualTo(0)

    val overflowingColorsUsed = createTestBmpIcoEntry(width = 16, height = 16, bpp = 8, colorsUsedOverride = 0x40000000)
    assertThat(decodeFaviconBytes(wrapEntryInIco(overflowingColorsUsed, width = 16, height = 16, bpp = 8))).isNull()

    val tooManyColorsUsed = createTestBmpIcoEntry(width = 16, height = 16, bpp = 4, colorsUsedOverride = 17)
    assertThat(decodeFaviconBytes(wrapEntryInIco(tooManyColorsUsed, width = 16, height = 16, bpp = 4))).isNull()
  }

  @Test
  fun loader_cachesByOriginAndDeduplicatesInFlightRequests() {
    val iconFetches = AtomicInteger(0)
    val gate = CountDownLatch(1)
    val started = CountDownLatch(1)
    val bitmap = createTestImageBitmap()
    val registryUrl = buildGoogleFaviconServiceUrl("https://example.com")
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = { url ->
          iconFetches.incrementAndGet()
          started.countDown()
          gate.await(5, TimeUnit.SECONDS)
          if (url == registryUrl) byteArrayOf(1) else null
        },
        htmlFetcher = { null },
        decoder = { bitmap },
      )

    val flow1 = loader.faviconFor("https://example.com/page-1")
    val flow2 = loader.faviconFor("https://example.com/page-2")
    assertThat(flow1).isSameAs(flow2)
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(iconFetches.get()).isEqualTo(1)

    gate.countDown()
    waitUntil { flow1.value is FaviconState.Loaded }
    assertThat((flow1.value as FaviconState.Loaded).bitmap).isSameAs(bitmap)

    // Subsequent lookup for another path hits cache without refetching.
    val flow3 = loader.faviconFor("https://example.com/page-3")
    assertThat(flow3.value).isInstanceOf(FaviconState.Loaded::class.java)
    assertThat(iconFetches.get()).isEqualTo(1)
  }

  @Test
  fun loader_doesNotFallBackDirectlyForNonGoogleDomains() {
    val requestedUrls = mutableListOf<String>()
    var htmlFetched = false
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = { url ->
          synchronized(requestedUrls) { requestedUrls.add(url) }
          null
        },
        htmlFetcher = {
          htmlFetched = true
          FetchedHtml(html = """<html><head><link rel="icon" href="/static/fav.png"></head></html>""", finalUrl = it)
        },
        decoder = { null },
      )

    val flow = loader.faviconFor("https://example.com/docs")
    waitUntil { flow.value === FaviconState.Unavailable }
    assertThat(requestedUrls).containsExactly(buildGoogleFaviconServiceUrl("https://example.com"))
    assertThat(htmlFetched).isFalse()
  }

  @Test
  fun loader_fallsBackToDirectAndHtmlForGoogleDomains() {
    val requestedUrls = mutableListOf<String>()
    val bitmap = createTestImageBitmap()
    val origin = "https://issuetracker.google.com"
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = { url ->
          synchronized(requestedUrls) { requestedUrls.add(url) }
          if (url == "https://www.gstatic.com/buganizer/img/v0/favicon.ico") byteArrayOf(1) else null
        },
        htmlFetcher = {
          FetchedHtml(
            html = """<html><head><link rel="shortcut icon" href="https://www.gstatic.com/buganizer/img/v0/favicon.ico"></head></html>""",
            finalUrl = it,
          )
        },
        decoder = { bitmap },
      )

    val flow = loader.faviconFor("$origin/issues/123")
    waitUntil { flow.value is FaviconState.Loaded }
    assertThat(requestedUrls)
      .containsExactly(
        buildGoogleFaviconServiceUrl(origin),
        "$origin/favicon.ico",
        "https://www.gstatic.com/buganizer/img/v0/favicon.ico",
      )
      .inOrder()
  }

  @Test
  fun loader_resolvesRelativeHtmlIconAgainstRedirectedFinalUrl() {
    val requestedUrls = mutableListOf<String>()
    val bitmap = createTestImageBitmap()
    val origin = "https://portal.google.com"
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = { url ->
          synchronized(requestedUrls) { requestedUrls.add(url) }
          if (url == "https://portal.google.com/v2/assets/fav.png") byteArrayOf(1) else null
        },
        htmlFetcher = {
          FetchedHtml(
            html = """<html><head><link rel="icon" href="assets/fav.png"></head></html>""",
            finalUrl = "https://portal.google.com/v2/home.html",
          )
        },
        decoder = { bitmap },
      )

    val flow = loader.faviconFor(origin)
    waitUntil { flow.value is FaviconState.Loaded }
    assertThat(requestedUrls).contains("https://portal.google.com/v2/assets/fav.png")
  }

  @Test
  fun loader_skipsLocalAndPartialHostsWithoutFetching() {
    val attempts = AtomicInteger(0)
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = {
          attempts.incrementAndGet()
          byteArrayOf(1)
        },
        htmlFetcher = { null },
        decoder = { createTestImageBitmap() },
      )

    assertThat(loader.faviconFor("http://localhost:8080/api").value).isSameAs(FaviconState.Unavailable)
    assertThat(loader.faviconFor("https://developer.a").value).isSameAs(FaviconState.Unavailable)
    assertThat(attempts.get()).isEqualTo(0)
  }

  @Test
  fun loader_evictsLeastRecentlyUsedEntries() {
    val fetched = mutableListOf<String>()
    val bitmap = createTestImageBitmap()
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = { url ->
          synchronized(fetched) { fetched.add(url) }
          byteArrayOf(1)
        },
        htmlFetcher = { null },
        decoder = { bitmap },
        maxCacheEntries = 2,
      )

    val a = loader.faviconFor("https://a.example.com")
    waitUntil { a.value is FaviconState.Loaded }
    val b = loader.faviconFor("https://b.example.com")
    waitUntil { b.value is FaviconState.Loaded }
    // Touch a so b becomes least-recently-used.
    loader.faviconFor("https://a.example.com")
    val c = loader.faviconFor("https://c.example.com")
    waitUntil { c.value is FaviconState.Loaded }
    assertThat(fetched).hasSize(3)

    // a is still cached; b was evicted and must be refetched.
    loader.faviconFor("https://a.example.com")
    assertThat(fetched).hasSize(3)
    val bAgain = loader.faviconFor("https://b.example.com")
    waitUntil { bAgain.value is FaviconState.Loaded }
    assertThat(fetched).hasSize(4)
  }

  @Test
  fun loader_recoversFromFetcherExceptionAndCancellation() {
    val shouldFail = AtomicInteger(0)
    val attempts = AtomicInteger(0)
    val bitmap = createTestImageBitmap()
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = {
          attempts.incrementAndGet()
          when (shouldFail.get()) {
            1 -> throw RuntimeException("boom")
            2 -> throw CancellationException("cancelled")
            else -> byteArrayOf(1)
          }
        },
        htmlFetcher = { null },
        decoder = { bitmap },
        negativeCacheTtlMillis = 0L,
      )

    shouldFail.set(1)
    val failed = loader.faviconFor("https://err.example.com")
    waitUntil { failed.value === FaviconState.Unavailable }
    assertThat(attempts.get()).isEqualTo(1)

    shouldFail.set(0)
    val retried = loader.faviconFor("https://err.example.com")
    waitUntil { retried.value is FaviconState.Loaded }
    assertThat(attempts.get()).isEqualTo(2)

    // Cancellation should remove the entry without negative caching so the next lookup retries immediately.
    val cancelScope = CoroutineScope(SupervisorJob())
    val cancelAttempts = AtomicInteger(0)
    val cancellableLoader =
      DefaultWebFaviconLoader(
        coroutineScope = cancelScope,
        iconFetcher = {
          if (cancelAttempts.incrementAndGet() == 1) {
            throw CancellationException("aborted")
          }
          byteArrayOf(1)
        },
        htmlFetcher = { null },
        decoder = { bitmap },
        negativeCacheTtlMillis = 60_000L,
      )
    val first = cancellableLoader.faviconFor("https://cancel.example.com")
    waitUntil { first.value === FaviconState.Unavailable && cancelScope.coroutineContext.job.children.none() }
    val second = cancellableLoader.faviconFor("https://cancel.example.com")
    waitUntil { second.value is FaviconState.Loaded }
    assertThat(cancelAttempts.get()).isEqualTo(2)
    cancelScope.cancel()
  }

  @Test
  fun loader_doesNotStickInLoadingWhenScopeAlreadyCancelled() {
    val cancelledScope = CoroutineScope(SupervisorJob())
    cancelledScope.cancel()
    val attempts = AtomicInteger(0)
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = cancelledScope,
        iconFetcher = {
          attempts.incrementAndGet()
          byteArrayOf(1)
        },
        htmlFetcher = { null },
        decoder = { createTestImageBitmap() },
      )

    val flow = loader.faviconFor("https://cancelled-scope.example.com")
    assertThat(flow.value).isSameAs(FaviconState.Unavailable)
    assertThat(loader.cachedFaviconFor("https://cancelled-scope.example.com")).isNull()
    assertThat(attempts.get()).isEqualTo(0)
  }

  @Test
  fun loader_cachedFaviconForReturnsLoadedWithoutTriggeringFetch() {
    val attempts = AtomicInteger(0)
    val bitmap = createTestImageBitmap()
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = {
          attempts.incrementAndGet()
          byteArrayOf(1)
        },
        htmlFetcher = { null },
        decoder = { bitmap },
      )

    assertThat(loader.cachedFaviconFor("https://cached.example.com/a")).isNull()
    assertThat(attempts.get()).isEqualTo(0)

    val flow = loader.faviconFor("https://cached.example.com/a")
    waitUntil { flow.value is FaviconState.Loaded }
    assertThat(loader.cachedFaviconFor("https://cached.example.com/b")).isEqualTo(FaviconState.Loaded(bitmap))
    assertThat(attempts.get()).isEqualTo(1)
  }

  @Test
  fun isGoogleDomain_matchesGoogleSubdomainsOnly() {
    assertThat(isGoogleDomain("https://google.com")).isTrue()
    assertThat(isGoogleDomain("https://issuetracker.google.com")).isTrue()
    assertThat(isGoogleDomain("https://kotlin-internal-review.git.corp.google.com")).isTrue()
    assertThat(isGoogleDomain("https://notgoogle.com")).isFalse()
    assertThat(isGoogleDomain("https://google.com.evil.example")).isFalse()
    assertThat(isGoogleOrGstaticDomain("https://www.gstatic.com/buganizer/img/v0/favicon.ico")).isTrue()
    assertThat(isGoogleOrGstaticDomain("https://evil.example/icon.png")).isFalse()
  }

  @Test
  fun loader_negativeCachesFailuresUntilTtlExpires() {
    val now = AtomicInteger(1000)
    val attempts = AtomicInteger(0)
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = {
          attempts.incrementAndGet()
          null
        },
        htmlFetcher = { null },
        decoder = { null },
        negativeCacheTtlMillis = 10_000L,
        clock = { now.get().toLong() },
      )

    val flow = loader.faviconFor("https://missing.example.com/a")
    waitUntil { flow.value === FaviconState.Unavailable }
    assertThat(attempts.get()).isEqualTo(1)

    // Still inside TTL -> no retry, and cachedFaviconFor reports Unavailable.
    now.set(5_000)
    assertThat(loader.cachedFaviconFor("https://missing.example.com/b")).isSameAs(FaviconState.Unavailable)
    assertThat(loader.faviconFor("https://missing.example.com/b").value).isSameAs(FaviconState.Unavailable)
    assertThat(attempts.get()).isEqualTo(1)

    // After TTL -> cachedFaviconFor returns null and faviconFor retries.
    now.set(12_000)
    assertThat(loader.cachedFaviconFor("https://missing.example.com/c")).isNull()
    loader.faviconFor("https://missing.example.com/c")
    waitUntil { attempts.get() == 2 }
  }

  @Test
  fun loader_skipsExternalRegistryForInternalGoogleDomainsAndDirectHttpFallback() {
    val requestedUrls = mutableListOf<String>()
    val bitmap = createTestImageBitmap()
    val corpOrigin = "https://kotlin-internal-review.git.corp.google.com"
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = { url ->
          synchronized(requestedUrls) { requestedUrls.add(url) }
          if (url == "$corpOrigin/favicon.ico") byteArrayOf(1) else null
        },
        htmlFetcher = { null },
        decoder = { bitmap },
      )

    val corpFlow = loader.faviconFor("$corpOrigin/c/123")
    waitUntil { corpFlow.value is FaviconState.Loaded }
    assertThat(requestedUrls).containsExactly("$corpOrigin/favicon.ico")

    // Cleartext http://*.google.com must not perform direct fallback after registry misses.
    synchronized(requestedUrls) { requestedUrls.clear() }
    val httpGoogleFlow = loader.faviconFor("http://issuetracker.google.com/issues/1")
    waitUntil { httpGoogleFlow.value === FaviconState.Unavailable }
    assertThat(requestedUrls).containsExactly(buildGoogleFaviconServiceUrl("http://issuetracker.google.com"))
  }

  @Test
  fun loader_triesSubsequentHtmlCandidatesWhenFirstFailsDecode() {
    val requestedUrls = mutableListOf<String>()
    val bitmap = createTestImageBitmap()
    val origin = "https://docs.google.com"
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = { url ->
          synchronized(requestedUrls) { requestedUrls.add(url) }
          when (url) {
            "https://docs.google.com/unsupported" -> byteArrayOf(2)
            "https://docs.google.com/valid.png" -> byteArrayOf(1)
            else -> null
          }
        },
        htmlFetcher = {
          FetchedHtml(
            html =
              """
              <html><head>
                <link rel="icon" href="/unsupported">
                <link rel="shortcut icon" href="/valid.png">
              </head></html>
              """
                .trimIndent(),
            finalUrl = it,
          )
        },
        decoder = { bytes -> if (bytes.contentEquals(byteArrayOf(1))) bitmap else null },
      )

    val flow = loader.faviconFor(origin)
    waitUntil { flow.value is FaviconState.Loaded }
    assertThat(requestedUrls)
      .containsExactly(
        buildGoogleFaviconServiceUrl(origin),
        "$origin/favicon.ico",
        "https://docs.google.com/unsupported",
        "https://docs.google.com/valid.png",
      )
      .inOrder()
  }

  @Test
  fun loader_doesNotEvictInFlightEntriesOrPromoteNegativeCacheEntries() {
    val fetchCount = AtomicInteger(0)
    val gate = CountDownLatch(1)
    val started = CountDownLatch(1)
    val bitmap = createTestImageBitmap()
    val loader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = { url ->
          if (url == buildGoogleFaviconServiceUrl("https://first.example.com")) {
            fetchCount.incrementAndGet()
            started.countDown()
            gate.await(5, TimeUnit.SECONDS)
          }
          byteArrayOf(1)
        },
        htmlFetcher = { null },
        decoder = { bitmap },
        maxCacheEntries = 1,
      )

    val first = loader.faviconFor("https://first.example.com")
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()

    // Burst past maxCacheEntries while first is still in flight.
    val second = loader.faviconFor("https://second.example.com")
    waitUntil { second.value is FaviconState.Loaded }

    // first must still be deduplicated in flight, not evicted.
    assertThat(loader.faviconFor("https://first.example.com")).isSameAs(first)
    assertThat(fetchCount.get()).isEqualTo(1)

    gate.countDown()
    waitUntil { first.value is FaviconState.Loaded }
    assertThat(fetchCount.get()).isEqualTo(1)
  }

  @Test
  fun loader_enforcesCacheByteBudgetAndInterruptsBlockingFetchOnCancel() {
    val fetched = mutableListOf<String>()
    // 16x16 ARGB = 1024 bytes; budget of 1500 bytes holds only 1 bitmap.
    val bitmap = createTestImageBitmap()
    val byteCappedLoader =
      DefaultWebFaviconLoader(
        coroutineScope = scope,
        iconFetcher = { url ->
          synchronized(fetched) { fetched.add(url) }
          byteArrayOf(1)
        },
        htmlFetcher = { null },
        decoder = { bitmap },
        maxCacheEntries = 10,
        maxCacheBytes = 1500L,
      )

    val a = byteCappedLoader.faviconFor("https://a.example.com")
    waitUntil { a.value is FaviconState.Loaded }
    val b = byteCappedLoader.faviconFor("https://b.example.com")
    waitUntil { b.value is FaviconState.Loaded }
    assertThat(byteCappedLoader.cachedFaviconFor("https://a.example.com")).isNull()
    assertThat(byteCappedLoader.cachedFaviconFor("https://b.example.com")).isEqualTo(FaviconState.Loaded(bitmap))

    // Cancelling the scope must interrupt a blocking fetch via runInterruptible.
    val cancelScope = CoroutineScope(SupervisorJob())
    val entered = CountDownLatch(1)
    val interrupted = CountDownLatch(1)
    val blockingLoader =
      DefaultWebFaviconLoader(
        coroutineScope = cancelScope,
        iconFetcher = {
          entered.countDown()
          try {
            Thread.sleep(10_000)
          } catch (e: InterruptedException) {
            interrupted.countDown()
            throw e
          }
          byteArrayOf(1)
        },
        htmlFetcher = { null },
        decoder = { bitmap },
      )

    blockingLoader.faviconFor("https://slow.example.com")
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue()
    cancelScope.cancel()
    assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue()
  }

  @Test
  fun rethrowIfCancelled_ignoresSocketTimeoutAndRethrowsCancellationAndInterrupts() {
    // SocketTimeoutException extends InterruptedIOException, but a normal network timeout must not abort as cancellation.
    rethrowIfCancelled(SocketTimeoutException("read timed out"))
    rethrowIfCancelled(IllegalStateException("regular failure"))

    val cancellation = CancellationException("cancelled")
    val rethrownCancellation = assertThrows(CancellationException::class.java) { rethrowIfCancelled(cancellation) }
    assertThat(rethrownCancellation).isSameAs(cancellation)

    val controlFlow = TestControlFlowException()
    val wrappedControlFlow = assertThrows(CancellationException::class.java) { rethrowIfCancelled(controlFlow) }
    assertThat(wrappedControlFlow.cause).isSameAs(controlFlow)

    val interruptedIo = InterruptedIOException("interrupted")
    val wrappedInterruptedIo = assertThrows(CancellationException::class.java) { rethrowIfCancelled(interruptedIo) }
    assertThat(wrappedInterruptedIo.cause).isSameAs(interruptedIo)

    val interrupted = InterruptedException("interrupted")
    val wrappedInterrupted = assertThrows(CancellationException::class.java) { rethrowIfCancelled(interrupted) }
    assertThat(wrappedInterrupted.cause).isSameAs(interrupted)
  }

  @Test
  fun loader_convertsControlFlowExceptionToCancellationWithoutNegativeCachingOrUncaughtHandler() {
    val uncaught = AtomicInteger(0)
    val handler = CoroutineExceptionHandler { _, _ -> uncaught.incrementAndGet() }
    val testScope = CoroutineScope(SupervisorJob() + handler)
    try {
      val attempts = AtomicInteger(0)
      val bitmap = createTestImageBitmap()
      val loader =
        DefaultWebFaviconLoader(
          coroutineScope = testScope,
          iconFetcher = {
            if (attempts.incrementAndGet() == 1) {
              throw TestControlFlowException()
            }
            byteArrayOf(1)
          },
          htmlFetcher = { null },
          decoder = { bitmap },
        )

      val first = loader.faviconFor("https://controlflow.example.com")
      waitUntil { first.value === FaviconState.Unavailable }
      assertThat(uncaught.get()).isEqualTo(0)
      // Must not be negatively cached, so a subsequent request retries and succeeds.
      assertThat(loader.cachedFaviconFor("https://controlflow.example.com")).isNull()

      val retry = loader.faviconFor("https://controlflow.example.com")
      waitUntil { retry.value is FaviconState.Loaded }
      assertThat(attempts.get()).isEqualTo(2)
      assertThat(uncaught.get()).isEqualTo(0)
    } finally {
      testScope.cancel()
    }
  }

  private class TestControlFlowException : RuntimeException("control flow"), ControlFlowException

  @Test
  fun linkIconInlineRenderer_insertsWebFaviconOnlyWhenEnabledAndRespectsFileIcons() {
    val delegate = DefaultInlineMarkdownRenderer(emptyList())
    val styling = defaultTestInlinesStyling()
    val webLink =
      InlineMarkdown.Link(
        destination = "https://developer.android.com",
        title = null,
        inlineContent = listOf(InlineMarkdown.Text("Android Docs")),
      )
    val fileLink = InlineMarkdown.Link(destination = "app/Main.kt", title = null, inlineContent = listOf(InlineMarkdown.Text("Main.kt")))
    val emphasisWithWebLink = InlineMarkdown.Emphasis(delimiter = "*", inlineContent = listOf(webLink))
    val fileIcons = mapOf("app/Main.kt" to MarkdownLinkIcon.Keyed(AllIconsKeys.FileTypes.Text))

    val disabled =
      LinkIconInlineRenderer.renderInlineMarkdownWithLinkIcons(
        delegateRenderer = delegate,
        inlineMarkdown = listOf(webLink),
        styling = styling,
        enabled = true,
        onUrlClicked = {},
        iconsByDestination = emptyMap(),
        enableWebFavicons = false,
      )
    assertThat(disabled.inlineContent).isEmpty()
    assertThat(disabled.excludedSearchRanges).isEmpty()

    val badgeLink =
      InlineMarkdown.Link(
        destination = "https://github.com/org/repo/actions",
        title = null,
        inlineContent = listOf(InlineMarkdown.Image(source = "https://img.shields.io/badge.svg", alt = "CI", title = null)),
      )
    val paddedStyledBadgeLink =
      InlineMarkdown.Link(
        destination = "https://github.com/org/repo/releases",
        title = null,
        inlineContent =
          listOf(
            InlineMarkdown.Text(" "),
            InlineMarkdown.StrongEmphasis(
              delimiter = "**",
              inlineContent = listOf(InlineMarkdown.Image(source = "https://img.shields.io/release.svg", alt = "Release", title = null)),
            ),
            InlineMarkdown.Text(" "),
          ),
      )
    val enabled =
      LinkIconInlineRenderer.renderInlineMarkdownWithLinkIcons(
        delegateRenderer = delegate,
        inlineMarkdown =
          listOf(
            fileLink,
            InlineMarkdown.Text(" "),
            emphasisWithWebLink,
            InlineMarkdown.Text(" "),
            badgeLink,
            InlineMarkdown.Text(" "),
            paddedStyledBadgeLink,
          ),
        styling = styling,
        enabled = true,
        onUrlClicked = {},
        iconsByDestination = fileIcons,
        enableWebFavicons = true,
      )
    assertThat(enabled.inlineContent.keys).containsExactly("link_icon_0", "web_favicon_1").inOrder()
    // 2 link icon placeholders + prefix/suffix fallback syntax excluded for each of the 2 nested badge images.
    assertThat(enabled.excludedSearchRanges).hasSize(6)
    assertThat(enabled.findSearchMatchOccurrences(buildSearchHighlightRegex("shields"))).isEmpty()
    assertThat(enabled.findSearchMatchOccurrences(buildSearchHighlightRegex("CI"))).hasSize(1)
    assertThat(enabled.findSearchMatchOccurrences(buildSearchHighlightRegex("Release"))).hasSize(1)
  }

  private fun defaultTestInlinesStyling(): InlinesStyling =
    InlinesStyling(
      textStyle = TextStyle.Default,
      inlineCode = SpanStyle(),
      link = SpanStyle(),
      linkDisabled = SpanStyle(),
      linkFocused = SpanStyle(),
      linkHovered = SpanStyle(),
      linkPressed = SpanStyle(),
      linkVisited = SpanStyle(),
      emphasis = SpanStyle(),
      strongEmphasis = SpanStyle(),
      inlineHtml = SpanStyle(),
    )

  private fun waitUntil(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      if (predicate()) return
      Thread.sleep(10)
    }
    error("Timed out waiting for condition")
  }

  private fun createTestImageBitmap(): ImageBitmap = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).toComposeImageBitmap()

  private fun createTestPngBytes(): ByteArray {
    val img = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
    return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
  }

  private fun wrapEntryInIco(entryBytes: ByteArray, width: Int, height: Int, bpp: Int): ByteArray {
    val headerSize = 6 + 16
    val buf = ByteBuffer.allocate(headerSize + entryBytes.size).order(ByteOrder.LITTLE_ENDIAN)
    buf.putShort(0) // reserved
    buf.putShort(1) // type = ICO
    buf.putShort(1) // count = 1
    buf.put(width.toByte())
    buf.put(height.toByte())
    buf.put(0) // color count
    buf.put(0) // reserved
    buf.putShort(1) // planes
    buf.putShort(bpp.toShort())
    buf.putInt(entryBytes.size)
    buf.putInt(headerSize)
    buf.put(entryBytes)
    return buf.array()
  }

  private fun createTestBmpIcoEntry(
    width: Int,
    height: Int,
    bpp: Int,
    topDown: Boolean = false,
    colorsUsedOverride: Int? = null,
  ): ByteArray {
    val headerSize = 40
    val paletteEntries = if (bpp <= 8) (1 shl bpp) else 0
    val xorRowStride = ((width * bpp + 31) / 32) * 4
    val andRowStride = ((width + 31) / 32) * 4
    val xorOffset = headerSize + paletteEntries * 4
    val andOffset = xorOffset + xorRowStride * height
    val totalSize = andOffset + andRowStride * height
    val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
    buf.putInt(headerSize)
    buf.putInt(width)
    buf.putInt(if (topDown) -(height * 2) else height * 2) // XOR + AND mask height
    buf.putShort(1) // planes
    buf.putShort(bpp.toShort())
    buf.putInt(0) // BI_RGB
    buf.putInt(xorRowStride * height + andRowStride * height)
    buf.putInt(0)
    buf.putInt(0)
    buf.putInt(colorsUsedOverride ?: paletteEntries)
    buf.putInt(0)
    // Fill palette with opaque red for index 1.
    if (paletteEntries > 0) {
      buf.position(headerSize + 4)
      buf.put(0) // B
      buf.put(0) // G
      buf.put(0xFF.toByte()) // R
      buf.put(0) // reserved
    }
    if (bpp == 1 && width >= 2 && height >= 1) {
      // Row 0: pixel 0 -> index 1 (red), pixel 1 -> index 0
      buf.put(xorOffset, 0x80.toByte())
      // AND mask row 0: pixel 0 opaque (0), pixel 1 transparent (1)
      buf.put(andOffset, 0x40.toByte())
    }
    if (bpp == 24 && width >= 2 && height >= 1) {
      // Row 0, pixel 0: BGR = (0, 255, 0) green
      buf.put(xorOffset, 0)
      buf.put(xorOffset + 1, 0xFF.toByte())
      buf.put(xorOffset + 2, 0)
      // AND mask row 0: pixel 0 opaque (0), pixel 1 transparent (1)
      buf.put(andOffset, 0x40.toByte())
    }
    return buf.array()
  }
}
