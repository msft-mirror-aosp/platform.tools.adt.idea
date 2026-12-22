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
package com.android.tools.idea.ui.screenrecording

import com.google.common.truth.Truth.assertThat
import java.awt.Dimension
import org.junit.Test

/** Tests for [DeviceScreenRecordingSettings]. */
internal class DeviceScreenRecordingSettingsTest {

  @Test
  fun toScreenRecorderOptions_defaultScale_usesZeroDimensionsAndCopiesSettings() {
    val settings =
      DeviceScreenRecordingSettings().apply {
        bitRateMbps = 8
        showTaps = true
      }

    val options = settings.toScreenRecorderOptions(displayId = 2, size = Dimension(1080, 2400), timeLimitSec = 180)

    assertThat(options.displayId).isEqualTo(2)
    assertThat(options.width).isEqualTo(0)
    assertThat(options.height).isEqualTo(0)
    assertThat(options.bitrateMbps).isEqualTo(8)
    assertThat(options.showTouches).isTrue()
    assertThat(options.timeLimitSec).isEqualTo(180)
  }

  @Test
  fun toScreenRecorderOptions_nullSizeWithScaling_usesZeroDimensions() {
    val settings = DeviceScreenRecordingSettings().apply { scale = 0.5 }

    val options = settings.toScreenRecorderOptions(displayId = 0, size = null, timeLimitSec = 0)

    assertThat(options.displayId).isEqualTo(0)
    assertThat(options.width).isEqualTo(0)
    assertThat(options.height).isEqualTo(0)
    assertThat(options.bitrateMbps).isEqualTo(4)
    assertThat(options.showTouches).isFalse()
    assertThat(options.timeLimitSec).isEqualTo(0)
  }

  @Test
  fun toScreenRecorderOptions_scaledSize_roundsDimensionsToMultipleOf16() {
    val settings = DeviceScreenRecordingSettings().apply { scale = 0.5 }

    val options = settings.toScreenRecorderOptions(displayId = 1, size = Dimension(1080, 2340), timeLimitSec = 60)

    assertThat(options.displayId).isEqualTo(1)
    assertThat(options.width).isEqualTo(544)
    assertThat(options.height).isEqualTo(1168)
    assertThat(options.bitrateMbps).isEqualTo(4)
    assertThat(options.showTouches).isFalse()
    assertThat(options.timeLimitSec).isEqualTo(60)
  }
}
