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
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What to render: Mermaid [source], drawn with [theme], rasterized at [scale] (normally the screen density). When [maxWidth] (in dp / SVG
 * user units) is given, Pele adapts the diagram's layout to fit it where possible.
 */
data class MermaidRenderRequest(val source: String, val theme: PeleTheme, val scale: Float, val maxWidth: Int? = null)

/** The outcome of a [MermaidRenderRequest]. */
sealed interface MermaidRenderResult {
  /**
   * A rendered diagram. [width] and [height] are the diagram's intrinsic size in dp (SVG user units); [image] is
   * [MermaidRenderRequest.scale] times larger. [diagramType] is Mermaid's name for the diagram type, when known.
   */
  class Success(val image: ImageBitmap, val width: Float, val height: Float, val diagramType: String?) : MermaidRenderResult

  /** The diagram could not be rendered; [message] is suitable for showing to the user. */
  data class Failure(val message: String) : MermaidRenderResult
}

/** Renders Mermaid diagrams to images. */
interface MermaidRenderer {
  /** Returns the result for [request] if it is already cached, without rendering. Cheap; safe to call from composition. */
  fun getCached(request: MermaidRenderRequest): MermaidRenderResult?

  /** Renders [request], off the calling thread. */
  suspend fun render(request: MermaidRenderRequest): MermaidRenderResult

  /**
   * Whether [render] can produce the result for [request] without running the Mermaid engine, as when only its image has to be drawn again
   * (after it was evicted from the cache, or for another theme). Cheap; safe to call from composition.
   */
  fun canRenderQuickly(request: MermaidRenderRequest): Boolean = false

  /**
   * Hints that the result for [request] is no longer needed, since its source has been superseded (as by text being streamed in), so that
   * it doesn't crowd results that are still shown out of the cache.
   */
  fun discard(request: MermaidRenderRequest) {}
}

/**
 * [MermaidRenderer] backed by [PeleEngine] (Mermaid to SVG), [PeleSvgThemer] (theming) and [MermaidRasterizer] (SVG to image).
 *
 * Pele's SVG does not depend on the theme, so it is cached by source and width alone; themed images are cached separately, so a Look and
 * Feel change only re-rasterizes. The image cache is also bounded by [imageCacheMaxPixels], since images are native memory, outside the JVM
 * heap.
 *
 * [renderSvg] (normally [PeleEngine.render]) must be thread-safe: diagrams are rendered and rasterized on [dispatcher], concurrently.
 */
class DefaultMermaidRenderer(
  private val renderSvg: (source: String, maxWidth: Int?) -> PeleResult = { source, maxWidth -> PeleEngine.render(source, maxWidth) },
  private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
  imageCacheMaxPixels: Long = DEFAULT_IMAGE_CACHE_MAX_PIXELS,
) : MermaidRenderer {
  private data class SvgKey(val source: String, val maxWidth: Int?)

  private val svgCache = LruCache<SvgKey, PeleResult>(SVG_CACHE_SIZE)
  private val imageCache = LruCache<MermaidRenderRequest, MermaidRenderResult>(IMAGE_CACHE_SIZE, imageCacheMaxPixels) { it.pixels() }

  override fun getCached(request: MermaidRenderRequest): MermaidRenderResult? = imageCache[request]

  override fun canRenderQuickly(request: MermaidRenderRequest): Boolean = svgCache[request.svgKey()] != null

  override fun discard(request: MermaidRenderRequest) {
    imageCache.remove(request)
    svgCache.remove(request.svgKey())
  }

  override suspend fun render(request: MermaidRenderRequest): MermaidRenderResult {
    imageCache[request]?.let {
      return it
    }
    val result =
      withContext(dispatcher) {
        val key = request.svgKey()
        val svg = svgCache[key] ?: toSvg(request.source, request.maxWidth).also { svgCache.put(key, it) }
        when (svg) {
          is PeleResult.Error -> MermaidRenderResult.Failure(svg.message)
          is PeleResult.Svg -> rasterize(svg, request)
        }
      }
    imageCache.put(request, result)
    return result
  }

  private fun MermaidRenderRequest.svgKey() = SvgKey(source, maxWidth)

  private fun toSvg(source: String, maxWidth: Int?): PeleResult =
    try {
      renderSvg(source, maxWidth)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (e is ControlFlowException) throw e
      // Pele reports invalid diagrams as results, so this is a bug in Pele. It would fail the same way again, so the failure is cached.
      renderFailure(e)
    } catch (e: LinkageError) {
      // Such as missing classes.
      renderFailure(e)
    }

  private fun renderFailure(e: Throwable): PeleResult.Error {
    thisLogger().warn("Mermaid renderer failed", e)
    return PeleResult.Error("The diagram could not be rendered (${e.message ?: e.javaClass.simpleName}).")
  }

  private fun rasterize(svg: PeleResult.Svg, request: MermaidRenderRequest): MermaidRenderResult =
    try {
      val themed = PeleSvgThemer.resolve(svg.svg, request.theme)
      val image = MermaidRasterizer.rasterize(themed, request.scale)
      if (image == null) {
        MermaidRenderResult.Failure("The diagram could not be drawn.")
      } else {
        MermaidRenderResult.Success(image.toComposeImageBitmap(), svg.width.toFloat(), svg.height.toFloat(), svg.diagramType)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (e is ControlFlowException) throw e
      thisLogger().warn("Could not draw Mermaid diagram", e)
      MermaidRenderResult.Failure("The diagram could not be drawn (${e.message ?: e.javaClass.simpleName}).")
    }

  /** An LRU cache bounded by its number of entries and by the total [weigh]t of its values. Thread-safe. */
  private class LruCache<K : Any, V : Any>(
    private val maxEntries: Int,
    private val maxWeight: Long = Long.MAX_VALUE,
    private val weigh: (V) -> Long = { 1L },
  ) {
    private val map = LinkedHashMap<K, V>(16, 0.75f, /* accessOrder= */ true)
    private var totalWeight = 0L

    @Synchronized operator fun get(key: K): V? = map[key]

    @Synchronized
    fun remove(key: K) {
      map.remove(key)?.let { totalWeight -= weigh(it) }
    }

    @Synchronized
    fun put(key: K, value: V) {
      map.put(key, value)?.let { totalWeight -= weigh(it) }
      totalWeight += weigh(value)
      // Evict from the least recently used end, but always keep the entry just added.
      val values = map.values.iterator()
      while ((map.size > maxEntries || totalWeight > maxWeight) && map.size > 1) {
        totalWeight -= weigh(values.next())
        values.remove()
      }
    }
  }

  companion object {
    /**
     * Default bound on the pixels held by the image cache: about 64 MB as ARGB. Each state of a diagram being typed or streamed in is a
     * separate entry, and one image can have up to [MermaidRasterizer.MAX_PIXELS].
     */
    const val DEFAULT_IMAGE_CACHE_MAX_PIXELS = 16_000_000L

    private const val SVG_CACHE_SIZE = 64
    private const val IMAGE_CACHE_SIZE = 32

    private fun MermaidRenderResult.pixels(): Long = if (this is MermaidRenderResult.Success) image.width.toLong() * image.height else 1L
  }
}
