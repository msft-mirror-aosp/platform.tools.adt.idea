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
package com.android.tools.idea.rendering.gradle

import com.android.tools.idea.compose.preview.ComposePreviewRefreshType
import com.android.tools.idea.compose.preview.waitForAllRefreshesToFinish
import com.android.tools.idea.concurrency.asCollection
import com.android.tools.idea.preview.modes.PreviewMode
import com.android.tools.idea.rendering.MetricMeasurementAdapter
import com.android.tools.idea.rendering.measureOperation
import com.android.tools.perflogger.Metric
import com.android.tools.perflogger.Metric.MetricSample
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.jetbrains.android.uipreview.setAsyncHatcheryReplenishmentForTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

private const val NUMBER_OF_SAMPLES = 5

/**
 * Measures the time it takes to switch a file with a single @Preview from static preview to Interactive Preview. This is the user flow
 * reported by the interactive preview startup time metric in Studio, which the headless `interactive_*` metrics of `PerfgateComposeTest`
 * don't cover: they create a fresh class loader for every sample and never go through [ComposePreviewRepresentation] mode changes.
 */
class PerfgateComposeInteractiveGradleTest : PerfgateComposeGradleTestBase() {

  /**
   * Makes the class loader hatchery replenish asynchronously, as in production. By default it does it synchronously in tests, so the start
   * that takes a pre-warmed class loader would also pay for creating and preloading its replacement. Runs before [projectRule].
   */
  @get:Rule(order = -2)
  val asyncHatcheryReplenishmentRule =
    object : ExternalResource() {
      override fun before() = setAsyncHatcheryReplenishmentForTest(true)

      override fun after() = setAsyncHatcheryReplenishmentForTest(false)
    }

  /** Records the result of the measured operation, which is the elapsed time in milliseconds of the part of it that should be measured. */
  private class ReportedTimeMeasurement(metric: Metric) : MetricMeasurementAdapter<Long>(metric) {
    override fun before() {}

    override fun after(result: Long) = MetricSample(Instant.now().toEpochMilli(), result)
  }

  /**
   * Enters Interactive Preview for the single preview of the file and returns the time in milliseconds until the interactive render
   * finished. Then goes back to the static preview, which is not included in the returned time.
   */
  private suspend fun enterAndExitInteractiveMode(): Long {
    val element = composePreviewRepresentation.renderedPreviewElementsInstancesFlowForTest().value.asCollection().single()

    // Don't include in the measurement any refresh that might still be running (e.g. quality refreshes after the previous sample)
    waitForAllRefreshesToFinish(30.seconds)
    val startNanos = System.nanoTime()
    // With a single preview in the file, Interactive Preview starts with a QUICK refresh
    projectRule.runAndWaitForRefresh(expectedRefreshType = ComposePreviewRefreshType.QUICK, allRefreshesFinishTimeout = 60.seconds) {
      composePreviewRepresentation.setMode(PreviewMode.Interactive(element))
    }
    val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000
    assertThat(composePreviewRepresentation.mode.value).isInstanceOf(PreviewMode.Interactive::class.java)

    projectRule.runAndWaitForRefresh(
      expectedRefreshType = ComposePreviewRefreshType.NORMAL,
      anyRefreshStartTimeout = 60.seconds,
      allRefreshesFinishTimeout = 60.seconds,
      failOnTimeout = true,
    ) {
      composePreviewRepresentation.setMode(PreviewMode.Default())
    }
    return elapsedMs
  }

  @Test
  fun testInteractiveStartup() = runBlocking {
    assertThat(composePreviewRepresentation.renderedPreviewElementsInstancesFlowForTest().value.asCollection()).hasSize(1)

    // The first start after opening the file is the one users see most often, and it can't benefit from class loaders prepared by
    // previous interactive sessions, so it is reported separately without any warm-up.
    composeGradleTimeBenchmark.measureOperation(
      listOf(ReportedTimeMeasurement(Metric("interactiveStartup_first_time"))),
      warmUpCount = 0,
      samplesCount = 1,
      printSamples = true,
    ) {
      runBlocking { enterAndExitInteractiveMode() }
    }

    composeGradleTimeBenchmark.measureOperation(
      listOf(ReportedTimeMeasurement(Metric("interactiveStartup_time"))),
      warmUpCount = 1,
      samplesCount = NUMBER_OF_SAMPLES,
      printSamples = true,
    ) {
      runBlocking { enterAndExitInteractiveMode() }
    }
  }
}
