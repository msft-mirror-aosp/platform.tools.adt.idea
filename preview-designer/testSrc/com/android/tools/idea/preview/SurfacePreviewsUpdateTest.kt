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
package com.android.tools.idea.preview

import com.android.ide.common.rendering.api.Result
import com.android.ide.common.rendering.api.SessionParams.RenderingMode
import com.android.ide.common.rendering.api.ViewInfo
import com.android.ide.common.resources.configuration.FolderConfiguration
import com.android.tools.configurations.Configuration
import com.android.tools.preview.config.DeviceConfig
import com.android.tools.preview.config.DimUnit
import com.android.tools.preview.config.createDeviceInstance
import com.android.tools.rendering.RenderLogger
import com.android.tools.rendering.RenderResult
import com.android.tools.rendering.compose.unsupportedComposePreviewDeviceSpecWarning
import com.google.common.collect.ImmutableList
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.PreviewRefreshEvent.SinglePreviewRender.DeviceSpecRenderInfo
import java.awt.Dimension
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever

class SurfacePreviewsUpdateTest {
  @Test
  fun buildDeviceSpecRenderInfo_returnsNullWithoutExpandOrScrollTo() {
    assertThat(buildDeviceSpecRenderInfo(null, null, 420)).isNull()
    assertThat(buildDeviceSpecRenderInfo("", null, 420)).isNull()
    assertThat(buildDeviceSpecRenderInfo("id:pixel_7", null, 420)).isNull()
    assertThat(buildDeviceSpecRenderInfo("spec:width=411dp,height=891dp", null, 420)).isNull()
  }

  @Test
  fun buildDeviceSpecRenderInfo_verticalHitExpandSizeCapBoundaries() {
    // maxHeight=1000dp at 320dpi => 2000px cap
    val spec = "spec:parent=pixel_7,expand=vertical,maxHeight=1000dp"

    val belowCap =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(isSuccess = true, width = 822, height = 1999, renderingMode = RenderingMode.V_SCROLL),
        densityDpi = 320,
      )!!
    assertThat(belowCap.expandAxis).isEqualTo(DeviceSpecRenderInfo.ExpandAxis.VERTICAL)
    assertThat(belowCap.hasCustomMaxSize).isTrue()
    assertThat(belowCap.hitExpandSizeCap).isFalse()

    val atCap =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(isSuccess = true, width = 822, height = 2000, renderingMode = RenderingMode.V_SCROLL),
        densityDpi = 320,
      )!!
    assertThat(atCap.hitExpandSizeCap).isTrue()

    // Default 4096px cap when maxHeight is omitted
    val defaultSpec = "spec:parent=pixel_7,expand=vertical"
    val belowDefaultCap =
      buildDeviceSpecRenderInfo(
        defaultSpec,
        mockRenderResult(isSuccess = true, width = 822, height = 4095, renderingMode = RenderingMode.V_SCROLL),
        densityDpi = 320,
      )!!
    assertThat(belowDefaultCap.hasCustomMaxSize).isFalse()
    assertThat(belowDefaultCap.hitExpandSizeCap).isFalse()

    val atDefaultCap =
      buildDeviceSpecRenderInfo(
        defaultSpec,
        mockRenderResult(isSuccess = true, width = 822, height = 4096, renderingMode = RenderingMode.V_SCROLL),
        densityDpi = 320,
      )!!
    assertThat(atDefaultCap.hitExpandSizeCap).isTrue()

    // Non-matching RenderingMode does not count as hitting expand size cap
    val wrongMode =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(isSuccess = true, width = 822, height = 2000, renderingMode = RenderingMode.SHRINK),
        densityDpi = 320,
      )!!
    assertThat(wrongMode.hitExpandSizeCap).isFalse()
  }

  @Test
  fun buildDeviceSpecRenderInfo_horizontalHitExpandSizeCapBoundaries() {
    // maxWidth=500dp at 320dpi => 1000px cap
    val spec = "spec:parent=pixel_7,expand=horizontal,maxWidth=500dp"

    val belowCap =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(isSuccess = true, width = 999, height = 1000, renderingMode = RenderingMode.H_SCROLL),
        densityDpi = 320,
      )!!
    assertThat(belowCap.expandAxis).isEqualTo(DeviceSpecRenderInfo.ExpandAxis.HORIZONTAL)
    assertThat(belowCap.hasCustomMaxSize).isTrue()
    assertThat(belowCap.hitExpandSizeCap).isFalse()

    val atCap =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(isSuccess = true, width = 1000, height = 1000, renderingMode = RenderingMode.H_SCROLL),
        densityDpi = 320,
      )!!
    assertThat(atCap.hitExpandSizeCap).isTrue()

    val wrongMode =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(isSuccess = true, width = 1000, height = 1000, renderingMode = RenderingMode.V_SCROLL),
        densityDpi = 320,
      )!!
    assertThat(wrongMode.hitExpandSizeCap).isFalse()
  }

  @Test
  fun buildDeviceSpecRenderInfo_maxImageSizeBoundaryAndFailedRenderResult() {
    val spec = "spec:parent=pixel_7,expand=vertical,maxHeight=10000dp"

    // RenderTask.MAX_IMAGE_SIZE = 8 * 1024 * 1024 = 4096 * 2048
    val atImageLimit =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(isSuccess = true, width = 2048, height = 4096, renderingMode = RenderingMode.V_SCROLL),
        densityDpi = 160,
      )!!
    assertThat(atImageLimit.hitMaxImageSizeLimit).isFalse()

    val overImageLimit =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(isSuccess = true, width = 2048, height = 4097, renderingMode = RenderingMode.V_SCROLL),
        densityDpi = 160,
      )!!
    assertThat(overImageLimit.hitMaxImageSizeLimit).isTrue()

    val warningLogger =
      RenderLogger().apply {
        warning(null, unsupportedComposePreviewDeviceSpecWarning(spec, hasExpandSettings = true) { emptySet() }!!, null, null)
      }
    val failedRender =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(
          isSuccess = false,
          width = 2048,
          height = 10000,
          renderingMode = RenderingMode.V_SCROLL,
          logger = warningLogger,
        ),
        densityDpi = 160,
      )!!
    assertThat(failedRender.hitExpandSizeCap).isFalse()
    assertThat(failedRender.hitMaxImageSizeLimit).isFalse()
    assertThat(failedRender.unsupportedUiToolingFallback).isTrue()

    val errorLogger = RenderLogger().apply { error(null, "CompositionError", null, null) }
    val loggerErrorRender =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(
          isSuccess = true,
          width = 2048,
          height = 10000,
          renderingMode = RenderingMode.V_SCROLL,
          logger = errorLogger,
        ),
        densityDpi = 160,
      )!!
    assertThat(loggerErrorRender.hitExpandSizeCap).isFalse()
    assertThat(loggerErrorRender.hitMaxImageSizeLimit).isFalse()
  }

  @Test
  fun buildDeviceSpecRenderInfo_scrollToOnlySpec() {
    val info =
      buildDeviceSpecRenderInfo(
        "spec:parent=wearos_large_round,scrollTo=end",
        mockRenderResult(isSuccess = true, width = 454, height = 454, renderingMode = RenderingMode.SHRINK),
        densityDpi = 320,
      )!!
    assertThat(info.hasExpandAxis()).isFalse()
    assertThat(info.hasCustomMaxSize).isFalse()
    assertThat(info.scrollTo).isEqualTo(DeviceSpecRenderInfo.ScrollTo.END)
    assertThat(info.hitExpandSizeCap).isFalse()
    assertThat(info.hitMaxImageSizeLimit).isFalse()
    assertThat(info.unsupportedUiToolingFallback).isFalse()
  }

  @Test
  fun buildDeviceSpecRenderInfo_decoratedPreviewUsesRootViewsForHitExpandSizeCap() {
    // maxHeight=500dp at 320dpi => 1000px cap, smaller than the decorated screen height (1782px).
    val spec = "spec:parent=pixel_7,expand=vertical,maxHeight=500dp"

    val belowCapWithDecorations =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(
          isSuccess = true,
          width = 822,
          height = 1782,
          renderingMode = RenderingMode.V_SCROLL,
          rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 50, 822, 650)),
        ),
        densityDpi = 320,
      )!!
    assertThat(belowCapWithDecorations.hitExpandSizeCap).isFalse()
    assertThat(belowCapWithDecorations.hitMaxImageSizeLimit).isFalse()

    // Content reaches 1000px cap while decorated rootViewDimensions exceeds RenderTask.MAX_IMAGE_SIZE.
    val atCapWithLargeDecoratedFrame =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(
          isSuccess = true,
          width = 4096,
          height = 2500,
          renderingMode = RenderingMode.V_SCROLL,
          rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 50, 822, 1050)),
        ),
        densityDpi = 320,
      )!!
    assertThat(atCapWithLargeDecoratedFrame.hitExpandSizeCap).isTrue()
    assertThat(atCapWithLargeDecoratedFrame.hitMaxImageSizeLimit).isTrue()
  }

  @Test
  fun buildDeviceSpecRenderInfo_undecoratedExpandedPreviewUsesMeasuredCanvasDimensionsForMaxImageSizeLimit() {
    val spec = "spec:parent=pixel_7,expand=horizontal"

    // Undecorated horizontal expand: systemRootViews is empty and rootViews is 4096x525 (2.15 MP), while canvas is 4096x2400 (9.83 MP > 8
    // MP).
    val overCanvasLimit =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(
          isSuccess = true,
          width = 4096,
          height = 525,
          renderingMode = RenderingMode.H_SCROLL,
          rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 4096, 525)),
          systemRootViews = emptyList(),
        ),
        densityDpi = 420,
        configuration = mockConfiguration(widthPx = 1080f, heightPx = 2400f),
      )!!
    assertThat(overCanvasLimit.hitExpandSizeCap).isTrue()
    assertThat(overCanvasLimit.hitMaxImageSizeLimit).isTrue()

    // Exact 8 MP boundary (4096x2048) via measured canvas dimensions does not trigger hitMaxImageSizeLimit.
    val atCanvasLimit =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(
          isSuccess = true,
          width = 4096,
          height = 525,
          renderingMode = RenderingMode.H_SCROLL,
          rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 4096, 525)),
          systemRootViews = emptyList(),
        ),
        densityDpi = 420,
        configuration = mockConfiguration(widthPx = 1080f, heightPx = 2048f),
      )!!
    assertThat(atCanvasLimit.hitMaxImageSizeLimit).isFalse()

    // Decorated previews still prefer systemRootViews when non-empty.
    val decoratedOverLimit =
      buildDeviceSpecRenderInfo(
        spec,
        mockRenderResult(
          isSuccess = true,
          width = 4096,
          height = 525,
          renderingMode = RenderingMode.H_SCROLL,
          rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 4096, 525)),
          systemRootViews = listOf(ViewInfo("Layout", null, 0, 0, 4096, 2400)),
        ),
        densityDpi = 420,
        configuration = mockConfiguration(widthPx = 1080f, heightPx = 1920f),
      )!!
    assertThat(decoratedOverLimit.hitMaxImageSizeLimit).isTrue()
  }

  @Test
  fun buildDeviceSpecRenderInfo_respectsQualityForMaxImageSizeLimit() {
    val spec = "spec:parent=pixel_7,expand=horizontal"
    val renderResult =
      mockRenderResult(
        isSuccess = true,
        width = 4096,
        height = 525,
        renderingMode = RenderingMode.H_SCROLL,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 4096, 525)),
        systemRootViews = emptyList(),
      )
    val configuration = mockConfiguration(widthPx = 1080f, heightPx = 2400f)

    // Canvas is 4096x2400 = 9,830,400 px; RenderTask.MAX_IMAGE_SIZE = 8,388,608 px (~0.8533 ratio).
    assertThat(buildDeviceSpecRenderInfo(spec, renderResult, densityDpi = 420, configuration, quality = 0.5f)!!.hitMaxImageSizeLimit)
      .isFalse()
    assertThat(buildDeviceSpecRenderInfo(spec, renderResult, densityDpi = 420, configuration, quality = 0.85f)!!.hitMaxImageSizeLimit)
      .isFalse()
    assertThat(buildDeviceSpecRenderInfo(spec, renderResult, densityDpi = 420, configuration, quality = 0.86f)!!.hitMaxImageSizeLimit)
      .isTrue()
    assertThat(buildDeviceSpecRenderInfo(spec, renderResult, densityDpi = 420, configuration, quality = 0f)!!.hitMaxImageSizeLimit)
      .isFalse()

    val exactLimitConfig = mockConfiguration(widthPx = 1080f, heightPx = 2048f)
    assertThat(buildDeviceSpecRenderInfo(spec, renderResult, densityDpi = 420, exactLimitConfig, quality = 2f)!!.hitMaxImageSizeLimit)
      .isFalse()
  }

  private fun mockConfiguration(widthPx: Float, heightPx: Float, dpi: Int = 420): Configuration {
    val device = DeviceConfig(width = widthPx, height = heightPx, dimUnit = DimUnit.px, dpi = dpi).createDeviceInstance()
    return mock<Configuration>().apply {
      whenever(this.device).thenReturn(device)
      whenever(this.fullConfig).thenReturn(FolderConfiguration())
    }
  }

  private fun mockRenderResult(
    isSuccess: Boolean,
    width: Int,
    height: Int,
    renderingMode: RenderingMode,
    logger: RenderLogger = RenderLogger(),
    rootViews: List<ViewInfo> = emptyList(),
    systemRootViews: List<ViewInfo> = emptyList(),
  ): RenderResult {
    val result = mock<Result>()
    whenever(result.isSuccess).thenReturn(isSuccess)
    val renderResult = mock<RenderResult>()
    whenever(renderResult.renderResult).thenReturn(result)
    whenever(renderResult.rootViewDimensions).thenReturn(Dimension(width, height))
    whenever(renderResult.rootViews).thenReturn(ImmutableList.copyOf(rootViews))
    whenever(renderResult.systemRootViews).thenReturn(ImmutableList.copyOf(systemRootViews))
    whenever(renderResult.renderingMode).thenReturn(renderingMode)
    whenever(renderResult.logger).thenReturn(logger)
    return renderResult
  }
}
