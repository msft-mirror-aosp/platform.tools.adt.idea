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
package com.android.tools.idea.gradle.project.sync.errors

import com.android.testutils.VirtualTimeScheduler
import com.android.tools.analytics.TestUsageTracker
import com.android.tools.analytics.UsageTracker
import com.android.tools.idea.gradle.project.build.output.BuildOutputErrorsListener
import com.android.tools.idea.gradle.project.sync.AndroidSyncException
import com.android.tools.idea.gradle.project.sync.AndroidSyncExceptionType
import com.android.tools.idea.gradle.project.sync.issues.SyncFailureUsageReporter
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.GradleSyncFailure
import com.intellij.build.BuildProgressListener
import com.intellij.build.SyncViewManager
import com.intellij.build.events.impl.FailureResultImpl
import com.intellij.build.events.impl.FinishBuildEventImpl
import com.intellij.build.internal.DummySyncViewManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.model.ExternalSystemException
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.testFramework.replaceService
import com.intellij.util.containers.DisposableWrapperList
import java.nio.file.Path
import org.jetbrains.plugins.gradle.issue.GradleIssueChecker
import org.jetbrains.plugins.gradle.issue.GradleIssueData
import org.jetbrains.plugins.gradle.issue.GradleIssueFailure
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class NoVariantsFoundIssueCheckerTest {

  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  private val usageTracker = TestUsageTracker(VirtualTimeScheduler())
  private val syncViewListeners = DisposableWrapperList<BuildProgressListener>()
  private lateinit var buildId: ExternalSystemTaskId

  @Before
  fun setUp() {
    buildId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.RESOLVE_PROJECT, projectRule.project)
    projectRule.project.replaceService(
      SyncViewManager::class.java,
      object : DummySyncViewManager(projectRule.project) {
        override fun addListener(listener: BuildProgressListener, disposable: Disposable) {
          if (listener::class.java == BuildOutputErrorsListener::class.java) {
            syncViewListeners.add(listener, disposable)
          }
        }
      },
      projectRule.testRootDisposable,
    )
    UsageTracker.setWriterForTest(usageTracker)
  }

  @After
  fun tearDown() {
    if (::buildId.isInitialized) {
      val finishEvent = FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl())
      syncViewListeners.forEach { it.onEvent(buildId, finishEvent) }
    }
    usageTracker.close()
    UsageTracker.cleanAfterTesting()
  }

  @Test
  fun testNoVariantsFoundReturnsBuildIssueAndReportsTelemetry() {
    val projectPath = projectRule.project.basePath!!
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectPath)

    val message = "No variants found for ':app'. Check /tmp/app/build.gradle to ensure at least one variant exists."
    val failure =
      GradleIssueFailure.createIssueFailure(
        message = message,
        description = "com.android.tools.idea.gradle.project.sync.AndroidSyncException: $message",
      )
    val issueData = GradleIssueData.createIssueData(Path.of(projectPath), failure, null, null)

    val issues = GradleIssueChecker.getKnownIssuesCheckList().mapNotNull { it.check(issueData) }
    assertThat(issues).hasSize(1)
    assertThat(issues.single().title).isEqualTo("No variants found for ':app'")
    assertThat(issues.single().description).isEqualTo(message)

    SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectPath, ExternalSystemException())
    syncViewListeners.forEach {
      it.onEvent(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))
    }

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList)
      .containsExactly(GradleSyncFailure.ANDROID_SYNC_NO_VARIANTS_FOUND)
  }

  @Test
  fun testThrownAndroidSyncExceptionIsIgnoredForNonResilientSync() {
    val projectPath = projectRule.project.basePath!!
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectPath)

    val message = "No variants found for ':app'. Check /tmp/app/build.gradle to ensure at least one variant exists."
    val thrownError = RuntimeException("Build failed", AndroidSyncException(AndroidSyncExceptionType.NO_VARIANTS_FOUND, message))
    val failure = GradleIssueFailure.createIssueFailure(thrownError)
    val issueData = GradleIssueData.createIssueData(Path.of(projectPath), failure, null, null)

    val issues = GradleIssueChecker.getKnownIssuesCheckList().mapNotNull { it.check(issueData) }
    assertThat(issues).isEmpty()
    assertThat(SyncFailureUsageReporter.getInstance().hasCollectedFailureTypes(projectPath)).isFalse()
  }
}
