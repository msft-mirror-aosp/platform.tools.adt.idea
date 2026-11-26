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
package com.android.tools.idea.avdmanager

import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

class AvdScannerServiceTest {
  private val sdk1 = Path.of("/sdk1")
  private val sdk2 = Path.of("/sdk2")

  @Test
  fun rescansOnSystemImageAndSdkPathChanges() = runTest {
    val images1 = MutableStateFlow(0)
    val images2 = MutableStateFlow(0)
    val flows = mapOf(sdk1 to images1, sdk2 to images2)
    val scanner =
      AvdScannerService(
        backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        initialSdkPath = { sdk1 },
        getSystemImageFlow = { flows[it] },
        scan = { emptyList() },
        rescanPeriod = 10.minutes,
      )

    val collectedCount = MutableStateFlow(0)
    backgroundScope.launch { scanner.avdFlow.collect { collectedCount.update { it + 1 } } }

    collectedCount.first { it == 1 }
    testScheduler.runCurrent()
    assertThat(images1.subscriptionCount.value).isEqualTo(1)

    // System image change on the initial SDK triggers a rescan.
    images1.value = 1
    testScheduler.runCurrent()
    collectedCount.first { it == 2 }

    // Switching SDK triggers a rescan and moves observation to the new SDK's flow.
    scanner.onSdkPathChanged(sdk2)
    testScheduler.runCurrent()
    assertThat(images1.subscriptionCount.value).isEqualTo(0)
    assertThat(images2.subscriptionCount.value).isEqualTo(1)
    collectedCount.first { it == 3 }

    // System image change on the new SDK triggers a rescan.
    images2.value = 1
    testScheduler.runCurrent()
    collectedCount.first { it == 4 }
  }

  @Test
  fun onSdkPathChangedNotOverwrittenByInitialSdk() = runTest {
    val images2 = MutableStateFlow(0)
    var initialSdkQueried = false
    val scanner =
      AvdScannerService(
        backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        initialSdkPath = {
          initialSdkQueried = true
          sdk1
        },
        getSystemImageFlow = { path -> if (path == sdk2) images2 else error("Unexpected SDK path: $path") },
        scan = { emptyList() },
      )

    // Call before the init coroutine runs to exercise the startup race.
    scanner.onSdkPathChanged(sdk2)
    testScheduler.runCurrent()

    assertThat(initialSdkQueried).isFalse()
    assertThat(images2.subscriptionCount.value).isEqualTo(1)
  }

  @Test
  fun retriesSamePathAfterUnusableSdk() = runTest {
    val images = MutableStateFlow(0)
    var sdkAvailable = false
    val scanner =
      AvdScannerService(
        backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        initialSdkPath = { null },
        getSystemImageFlow = { if (sdkAvailable) images else null },
        scan = { emptyList() },
      )

    scanner.onSdkPathChanged(sdk1)
    testScheduler.runCurrent()
    assertThat(images.subscriptionCount.value).isEqualTo(0)

    sdkAvailable = true
    scanner.onSdkPathChanged(sdk1)
    testScheduler.runCurrent()
    assertThat(images.subscriptionCount.value).isEqualTo(1)
  }
}
