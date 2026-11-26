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
package com.android.tools.rendering

import com.android.ide.common.rendering.api.SessionParams.RenderingMode
import com.android.ide.common.rendering.api.ViewInfo
import com.android.ide.common.resources.configuration.FolderConfiguration
import com.android.ide.common.resources.configuration.ScreenOrientationQualifier
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.android.sdklib.devices.Device
import com.android.sdklib.devices.Hardware
import com.android.sdklib.devices.Screen
import com.android.sdklib.devices.Software
import com.android.sdklib.devices.State
import com.android.tools.configurations.Configuration
import com.google.common.collect.ImmutableList
import com.google.common.truth.Truth.assertThat
import java.awt.Dimension
import org.junit.Test
import org.mockito.Mockito

class MeasuredCanvasDimensionsTest {
  @Test
  fun viewBoundsDimensions_handlesNullEmptySingleAndMultipleViews() {
    val fallback = Dimension(123, 456)
    assertThat(viewBoundsDimensions(null, fallback)).isEqualTo(fallback)
    assertThat(viewBoundsDimensions(emptyList(), fallback)).isEqualTo(fallback)

    val single = listOf(ViewInfo("Root", null, 10, 20, 110, 220))
    assertThat(viewBoundsDimensions(single, fallback)).isEqualTo(Dimension(100, 200))

    val multiple =
      listOf(
        ViewInfo("First", null, 5, 10, 50, 100),
        ViewInfo("Second", null, 20, 0, 205, 150),
      )
    assertThat(viewBoundsDimensions(multiple, fallback)).isEqualTo(Dimension(200, 150))

    val inverted = listOf(ViewInfo("Inverted", null, 50, 60, 10, 20))
    assertThat(viewBoundsDimensions(inverted, fallback)).isEqualTo(Dimension(0, 0))
  }

  @Test
  fun measuredCanvasDimensions_usesSystemRootViewsWhenNonEmpty() {
    val renderResult =
      mockRenderResult(
        rootViewDimensions = Dimension(400, 500),
        renderingMode = RenderingMode.H_SCROLL,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 400, 500)),
        systemRootViews = listOf(ViewInfo("Decor", null, 0, 50, 4096, 2450)),
      )
    val config = mockConfiguration(device = createDevice(1080, 1920))

    assertThat(measuredCanvasDimensions(config, renderResult)).isEqualTo(Dimension(4096, 2400))
  }

  @Test
  fun measuredCanvasDimensions_emptySystemRootViewsAppliesRenderingModes() {
    val device = createDevice(1080, 2400)
    val config = mockConfiguration(device = device)

    val normalResult =
      mockRenderResult(
        rootViewDimensions = Dimension(400, 500),
        renderingMode = RenderingMode.NORMAL,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 400, 500)),
      )
    assertThat(measuredCanvasDimensions(config, normalResult)).isEqualTo(Dimension(1080, 2400))

    val hScrollResult =
      mockRenderResult(
        rootViewDimensions = Dimension(4096, 525),
        renderingMode = RenderingMode.H_SCROLL,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 4096, 525)),
      )
    assertThat(measuredCanvasDimensions(config, hScrollResult)).isEqualTo(Dimension(4096, 2400))

    val vScrollResult =
      mockRenderResult(
        rootViewDimensions = Dimension(400, 8000),
        renderingMode = RenderingMode.V_SCROLL,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 400, 8000)),
      )
    assertThat(measuredCanvasDimensions(config, vScrollResult)).isEqualTo(Dimension(1080, 8000))

    val fullExpandResult =
      mockRenderResult(
        rootViewDimensions = Dimension(4096, 8000),
        renderingMode = RenderingMode.FULL_EXPAND,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 4096, 8000)),
      )
    assertThat(measuredCanvasDimensions(config, fullExpandResult)).isEqualTo(Dimension(4096, 8000))

    val shrinkResult =
      mockRenderResult(
        rootViewDimensions = Dimension(400, 500),
        renderingMode = RenderingMode.SHRINK,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 400, 500)),
      )
    assertThat(measuredCanvasDimensions(config, shrinkResult)).isEqualTo(Dimension(400, 500))
  }

  @Test
  fun measuredCanvasDimensions_respectsOrientationAndRootViewsOriginOffset() {
    val device = createDevice(1080, 2400)
    val landscapeConfig = mockConfiguration(device = device, orientation = ScreenOrientation.LANDSCAPE)
    val renderResult =
      mockRenderResult(
        rootViewDimensions = Dimension(400, 3000),
        renderingMode = RenderingMode.V_SCROLL,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 20, 50, 420, 3050)),
      )

    assertThat(measuredCanvasDimensions(landscapeConfig, renderResult)).isEqualTo(Dimension(2400, 3050))
  }

  @Test
  fun measuredCanvasDimensions_fallsBackWithoutDeviceOrRenderingMode() {
    val renderResult =
      mockRenderResult(
        rootViewDimensions = Dimension(4096, 2500),
        renderingMode = RenderingMode.H_SCROLL,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 822, 1050)),
      )
    assertThat(measuredCanvasDimensions(null, renderResult)).isEqualTo(Dimension(4096, 2500))
    assertThat(measuredCanvasDimensions(mockConfiguration(device = null), renderResult)).isEqualTo(Dimension(4096, 2500))

    val noModeResult =
      mockRenderResult(
        rootViewDimensions = Dimension(4096, 2500),
        renderingMode = null,
        rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 822, 1050)),
      )
    assertThat(measuredCanvasDimensions(mockConfiguration(device = createDevice(1080, 2400)), noModeResult))
      .isEqualTo(Dimension(4096, 2500))
  }

  private fun mockConfiguration(device: Device?, orientation: ScreenOrientation? = null): Configuration {
    val folderConfig =
      FolderConfiguration().apply {
        if (orientation != null) {
          screenOrientationQualifier = ScreenOrientationQualifier(orientation)
        }
      }
    return Mockito.mock(Configuration::class.java).also {
      Mockito.`when`(it.device).thenReturn(device)
      Mockito.`when`(it.fullConfig).thenReturn(folderConfig)
    }
  }

  private fun mockRenderResult(
    rootViewDimensions: Dimension,
    renderingMode: RenderingMode?,
    rootViews: List<ViewInfo> = emptyList(),
    systemRootViews: List<ViewInfo> = emptyList(),
  ): RenderResult {
    return Mockito.mock(RenderResult::class.java).also {
      Mockito.`when`(it.rootViewDimensions).thenReturn(rootViewDimensions)
      Mockito.`when`(it.renderingMode).thenReturn(renderingMode)
      Mockito.`when`(it.rootViews).thenReturn(ImmutableList.copyOf(rootViews))
      Mockito.`when`(it.systemRootViews).thenReturn(ImmutableList.copyOf(systemRootViews))
    }
  }

  private fun createDevice(widthPx: Int, heightPx: Int): Device {
    val screen =
      Screen().apply {
        xDimension = widthPx
        yDimension = heightPx
        pixelDensity = Density.XXHIGH
      }
    val hardware = Hardware().apply { this.screen = screen }
    val state =
      State().apply {
        name = "default"
        isDefaultState = true
        orientation = ScreenOrientation.PORTRAIT
        this.hardware = hardware
      }
    return Device.Builder()
      .apply {
        setId("test_device")
        setName("Test Device")
        setManufacturer("Google")
        addSoftware(Software())
        addState(state)
      }
      .build()
  }
}
