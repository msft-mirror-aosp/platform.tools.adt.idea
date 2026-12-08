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
package com.android.tools.idea.testing

import com.android.testutils.VirtualTimeScheduler
import com.android.tools.analytics.TestUsageTracker
import com.android.tools.analytics.UsageTracker
import com.android.tools.idea.stats.ReportProjectSizeTask
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.RunsInEdt
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class WaitForReportProjectSizeTaskTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory().onEdt()

  private lateinit var usageTracker: TestUsageTracker

  @Before
  fun setUp() {
    usageTracker = TestUsageTracker(VirtualTimeScheduler())
    UsageTracker.setWriterForTest(usageTracker)
  }

  @After
  fun tearDown() {
    try {
      UsageTracker.cleanAfterTesting()
    } finally {
      if (::usageTracker.isInitialized) {
        usageTracker.close()
      }
    }
  }

  @Test
  fun waitForReportProjectSizeTask_pumpsEdtWhileExitingDumbMode() {
    val project = projectRule.project
    val dumbTask = DumbModeTestUtils.startEternalDumbModeTask(project)
    var future: Future<*>? = null
    try {
      // Launch ReportProjectSizeTask while in dumb mode; its Observation.awaitConfiguration /
      // smartReadAction calls require EDT event pumping when dumb mode exits.
      ReportProjectSizeTask.getInstance(project).run()

      val dumbModeEnded = CountDownLatch(1)
      future =
        ApplicationManager.getApplication().executeOnPooledThread {
          Thread.sleep(50)
          DumbModeTestUtils.endEternalDumbModeTask(dumbTask)
          dumbModeEnded.countDown()
        }

      // Runs on EDT holding the Write-Intent Read Lock; must pump EDT and release the lock
      // so smart-mode exit callbacks execute instead of deadlocking.
      AndroidGradleTests.waitForReportProjectSizeTask(project)

      assertThat(dumbModeEnded.await(10, TimeUnit.SECONDS)).isTrue()
      future.get(10, TimeUnit.SECONDS)
      val kinds = usageTracker.usages.map { it.studioEvent.kind }
      assertThat(kinds).contains(AndroidStudioEvent.EventKind.INTELLIJ_PROJECT_SIZE_STATS)
    } finally {
      try {
        DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, dumbTask)
      } finally {
        future?.let { runCatching { it.get(10, TimeUnit.SECONDS) } }
      }
    }
  }

  @Test
  fun waitForReportProjectSizeTask_concurrentRunsDoNotThrow() {
    val project = projectRule.project
    val task = ReportProjectSizeTask.getInstance(project)
    val startLatch = CountDownLatch(1)
    val workerCount = 4
    val iterationsPerWorker = 20
    val futures =
      (0 until workerCount).map {
        ApplicationManager.getApplication().executeOnPooledThread {
          assertThat(startLatch.await(10, TimeUnit.SECONDS)).isTrue()
          repeat(iterationsPerWorker) { task.run() }
        }
      }

    try {
      startLatch.countDown()
      repeat(10) { AndroidGradleTests.waitForReportProjectSizeTask(project) }
      futures.forEach { it.get(30, TimeUnit.SECONDS) }
      AndroidGradleTests.waitForReportProjectSizeTask(project)

      val kinds = usageTracker.usages.map { it.studioEvent.kind }
      assertThat(kinds.count { it == AndroidStudioEvent.EventKind.INTELLIJ_PROJECT_SIZE_STATS })
        .isEqualTo(workerCount * iterationsPerWorker)
    } finally {
      startLatch.countDown()
      futures.forEach { runCatching { it.get(30, TimeUnit.SECONDS) } }
      runCatching { AndroidGradleTests.waitForReportProjectSizeTask(project) }
    }
  }
}
