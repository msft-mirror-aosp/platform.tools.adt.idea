/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.idea.gradle.project.sync.issues

import com.android.testutils.VirtualTimeScheduler
import com.android.tools.analytics.TestUsageTracker
import com.android.tools.analytics.UsageTracker
import com.android.tools.idea.gradle.project.build.output.BuildOutputErrorsListener
import com.android.tools.idea.gradle.project.sync.idea.issues.BuildIssueComposer
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.GradleSyncFailure.ANDROID_BUILD_ISSUE_CREATED_UNKNOWN_FAILURE
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.GradleSyncFailure.CLASS_NOT_FOUND
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.GradleSyncFailure.CONNECTION_DENIED
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.GradleSyncFailure.UNKNOWN_GRADLE_FAILURE
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.GradleSyncFailure.UNSUPPORTED_GRADLE_VERSION
import com.google.wireless.android.sdk.stats.GradleFailureDetails
import com.intellij.build.BuildProgressListener
import com.intellij.build.SyncViewManager
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.MessageEvent
import com.intellij.build.events.impl.BuildIssueEventImpl
import com.intellij.build.events.impl.FailureResultImpl
import com.intellij.build.events.impl.FinishBuildEventImpl
import com.intellij.build.events.impl.SuccessResultImpl
import com.intellij.build.internal.DummySyncViewManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.externalSystem.issue.BuildIssueException
import com.intellij.openapi.externalSystem.model.ExternalSystemException
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.testFramework.replaceService
import com.intellij.util.containers.DisposableWrapperList
import com.jetbrains.rd.util.string.printToString
import org.gradle.api.GradleScriptException
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.issue.DeprecatedGradleVersionIssue
import org.jetbrains.plugins.gradle.issue.GradleIssueData
import org.jetbrains.plugins.gradle.issue.UnsupportedGradleVersionIssueChecker
import org.jetbrains.plugins.gradle.service.execution.GradleExecutionHelper
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class SyncFailureUsageReporterTest {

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
  fun cleanUp() {
    usageTracker.close()
    UsageTracker.cleanAfterTesting()
  }

  @Test
  fun detectedAndReportedFailureReasonReportedAsIs() {
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectRule.project.basePath!!)

    SyncFailureUsageReporter.getInstance()
      .collectUnprocessedGradleError(
        projectRule.project.basePath!!,
        // This is not a full stack, but close enough for this test.
        GradleScriptException(
          "A problem occurred evaluating project ':app'.",
          RuntimeException(ClassNotFoundException("not.existing.MyClass")),
        ),
      )
    SyncFailureUsageReporter.getInstance().collectFailure(projectRule.project.basePath!!, CLASS_NOT_FOUND)

    val exception = BuildIssueException(BuildIssueComposer("Test error").composeBuildIssue())
    SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectRule.project.basePath!!, exception)

    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }

    Truth.assertThat(event.studioEvent.gradleFailureDetails.toTestString())
      .isEqualTo(
        """
      errors {
        exceptions {
          exception_class_name: "${GradleScriptException::class.java.name}"
          top_frame_info {
            class_name: "${this::class.java.name}"
            method_name: "detectedAndReportedFailureReasonReportedAsIs"
            file_name: "SyncFailureUsageReporterTest.kt"
            frame_index: 0
          }
        }
        exceptions {
          exception_class_name: "${RuntimeException::class.java.name}"
          top_frame_info {
            class_name: "${this::class.java.name}"
            method_name: "detectedAndReportedFailureReasonReportedAsIs"
            file_name: "SyncFailureUsageReporterTest.kt"
            frame_index: 0
          }
        }
        exceptions {
          exception_class_name: "${ClassNotFoundException::class.java.name}"
          top_frame_info {
            class_name: "${this::class.java.name}"
            method_name: "detectedAndReportedFailureReasonReportedAsIs"
            file_name: "SyncFailureUsageReporterTest.kt"
            frame_index: 0
          }
        }
      }
      detected_gradle_sync_failures: CLASS_NOT_FOUND
    """
          .trimIndent()
      )
  }

  @Test
  fun detectedButUnreportedBuildIssueOriginatedInAndroid() {
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectRule.project.basePath!!)

    val exception = BuildIssueException(BuildIssueComposer("Test error").composeBuildIssue())
    SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectRule.project.basePath!!, exception)

    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }

    Truth.assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList)
      .isEqualTo(listOf(ANDROID_BUILD_ISSUE_CREATED_UNKNOWN_FAILURE))
  }

  @Test
  fun multipleFailuresReported() {
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectRule.project.basePath!!)

    SyncFailureUsageReporter.getInstance().collectFailure(projectRule.project.basePath!!, CLASS_NOT_FOUND)
    SyncFailureUsageReporter.getInstance().collectFailure(projectRule.project.basePath!!, CONNECTION_DENIED)

    val exception = BuildIssueException(BuildIssueComposer("Test error").composeBuildIssue())
    SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectRule.project.basePath!!, exception)

    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }

    Truth.assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList)
      .isEqualTo(listOf(CLASS_NOT_FOUND, CONNECTION_DENIED))
  }

  /**
   * The build issue under test here is generated in platform in [UnsupportedGradleVersionIssueChecker]. We detect this issue by matching
   * the name as the class became private. This test is needed to make sure this does not change silently without us knowing, it uses the
   * same code path of generating this issue as in production code.
   */
  @Test
  fun detectedInPlatformCodeUnsupportedGradleBuildIssue() {
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectRule.project.basePath!!)

    // Emulate process of issue being handled by platform's UnsupportedGradleVersionIssueChecker
    val issueData =
      GradleIssueData(
        projectRule.project.basePath!!,
        GradleExecutionHelper.UnsupportedGradleVersionByIdeaException(GradleVersion.version("2.6")),
        null,
        null,
      )
    val issue = UnsupportedGradleVersionIssueChecker().check(issueData)!!
    val exception = BuildIssueException(issue)

    SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectRule.project.basePath!!, exception)

    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }

    Truth.assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList).isEqualTo(listOf(UNSUPPORTED_GRADLE_VERSION))
  }

  @Test
  fun detectedInPlatformCodeBuildIssue() {
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectRule.project.basePath!!)

    val exception = BuildIssueException(DeprecatedGradleVersionIssue(GradleVersion.version("1.0.0"), projectRule.project.basePath!!))
    SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectRule.project.basePath!!, exception)

    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }

    Truth.assertThat(event.studioEvent.gradleFailureDetails.toTestString())
      .isEqualTo(
        """
        errors {
          exceptions {
            exception_class_name: "com.intellij.openapi.externalSystem.issue.BuildIssueException"
            top_frame_info {
              class_name: "com.android.tools.idea.gradle.project.sync.issues.SyncFailureUsageReporterTest"
              method_name: "detectedInPlatformCodeBuildIssue"
              file_name: "SyncFailureUsageReporterTest.kt"
              frame_index: 0
            }
          }
        }
        detected_gradle_sync_failures: BUILD_ISSUE_CREATED_UNKNOWN_FAILURE
        """
          .trimIndent()
      )
  }

  @Test
  fun unprocessedFailureReason() {
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectRule.project.basePath!!)

    val exception = ExternalSystemException("Test Failure")
    SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectRule.project.basePath!!, exception)

    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }

    Truth.assertThat(event.studioEvent.gradleFailureDetails.toTestString())
      .isEqualTo(
        """
      errors {
        exceptions {
          exception_class_name: "${ExternalSystemException::class.java.name}"
          top_frame_info {
            class_name: "${this::class.java.name}"
            method_name: "unprocessedFailureReason"
            file_name: "SyncFailureUsageReporterTest.kt"
            frame_index: 0
          }
        }
      }
      detected_gradle_sync_failures: UNKNOWN_GRADLE_FAILURE
    """
          .trimIndent()
      )
  }

  @Test
  fun testReporterOnSyncSuccess() {
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectRule.project.basePath!!)

    sendEventToListeners(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "finished", SuccessResultImpl()))

    // check that listener was removed up after event
    Truth.assertThat(syncViewListeners).hasSize(0)
    // check no stats reported
    Truth.assertThat(usageTracker.usages.filter { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS })
      .isEmpty()
  }

  @Test
  fun testListenerNotRemovedForDifferentBuildFinished() {
    val otherBuildId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.RESOLVE_PROJECT, projectRule.project)

    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectRule.project.basePath!!)
    val firstListener = syncViewListeners[0]

    SyncFailureUsageReporter.getInstance().onSyncStart(otherBuildId, projectRule.project, projectRule.project.basePath!!)
    Truth.assertThat(syncViewListeners).hasSize(2)

    sendEventToListeners(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))
    Truth.assertThat(syncViewListeners).hasSize(1)
    Truth.assertThat(syncViewListeners).doesNotContain(firstListener)
  }

  @Test
  fun setResilientSyncEnabledUpdatesActiveListener() {
    val projectPath = projectRule.project.basePath!!
    val reporter = SyncFailureUsageReporter.getInstance()
    reporter.onSyncStart(buildId, projectRule.project, projectPath)
    // ProjectResolverContext updates isResilientSync before Gradle streams BuildIssueEvents.
    reporter.setResilientSyncEnabled(buildId, true)

    val streamedIssue = BuildIssueComposer("Streamed resilient issue").composeBuildIssue()
    sendEventToListeners(buildId, BuildIssueEventImpl(buildId, streamedIssue, MessageEvent.Kind.ERROR))

    val exception = ExternalSystemException("Partial failure")
    reporter.collectProcessedError(buildId, projectRule.project, projectPath, exception)
    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    Truth.assertThat(event.studioEvent.buildOutputWindowStats.buildErrorMessagesList).isEmpty()
  }

  @Test
  fun setResilientSyncEnabledFalseRecordsBuildIssueEvents() {
    val projectPath = projectRule.project.basePath!!
    val reporter = SyncFailureUsageReporter.getInstance()
    reporter.onSyncStart(buildId, projectRule.project, projectPath)
    reporter.setResilientSyncEnabled(buildId, true)
    reporter.setResilientSyncEnabled(buildId, false)

    val issue = BuildIssueComposer("Non-resilient issue").composeBuildIssue()
    sendEventToListeners(buildId, BuildIssueEventImpl(buildId, issue, MessageEvent.Kind.ERROR))

    val exception = ExternalSystemException("Sync failure")
    reporter.collectProcessedError(buildId, projectRule.project, projectPath, exception)
    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    Truth.assertThat(event.studioEvent.buildOutputWindowStats.buildErrorMessagesList).hasSize(1)
  }

  @Test
  fun collectFailureIgnoredOutsideActiveSync() {
    val projectPath = projectRule.project.basePath!!
    val reporter = SyncFailureUsageReporter.getInstance()

    // Simulate a non-sync EXECUTE_TASK failure invoking GradleIssueCheckers while no sync is active.
    reporter.collectFailure(projectPath, CLASS_NOT_FOUND)
    reporter.collectUnprocessedGradleError(projectPath, RuntimeException("Build task failure"))
    Truth.assertThat(reporter.hasCollectedFailureTypes(projectPath)).isFalse()
    Truth.assertThat(reporter.hasCollectedFailureDetails(projectPath)).isFalse()

    // Start and finish a sync, then verify subsequent non-sync calls are also ignored.
    reporter.onSyncStart(buildId, projectRule.project, projectPath)
    sendEventToListeners(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "finished", SuccessResultImpl()))
    reporter.collectFailure(projectPath, CONNECTION_DENIED)
    reporter.collectUnprocessedGradleError(projectPath, RuntimeException("Post-sync build task failure"))
    Truth.assertThat(reporter.hasCollectedFailureTypes(projectPath)).isFalse()
    Truth.assertThat(reporter.hasCollectedFailureDetails(projectPath)).isFalse()
  }

  @Test
  fun overlappingOnSyncStartPreservesInFlightFailures() {
    val projectPath = projectRule.project.basePath!!
    val reporter = SyncFailureUsageReporter.getInstance()
    val otherBuildId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.RESOLVE_PROJECT, projectRule.project)

    reporter.onSyncStart(buildId, projectRule.project, projectPath)
    reporter.collectFailure(projectPath, CLASS_NOT_FOUND)
    reporter.collectUnprocessedGradleError(projectPath, RuntimeException("In-flight failure"))

    // Starting an overlapping sync for the same path must not wipe the in-flight sync's collected failures.
    reporter.onSyncStart(otherBuildId, projectRule.project, projectPath)
    Truth.assertThat(reporter.hasCollectedFailureTypes(projectPath)).isTrue()
    Truth.assertThat(reporter.hasCollectedFailureDetails(projectPath)).isTrue()

    val exception = BuildIssueException(BuildIssueComposer("Test error").composeBuildIssue())
    reporter.collectProcessedError(buildId, projectRule.project, projectPath, exception)
    sendEventToListeners(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))
    sendEventToListeners(
      otherBuildId,
      FinishBuildEventImpl(otherBuildId, null, System.currentTimeMillis(), "finished", SuccessResultImpl()),
    )

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    Truth.assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList).containsExactly(CLASS_NOT_FOUND)
    Truth.assertThat(syncViewListeners).isEmpty()
  }

  @Test
  fun collectProcessedErrorAfterCleanupDoesNotLeak() {
    val projectPath = projectRule.project.basePath!!
    val reporter = SyncFailureUsageReporter.getInstance()

    reporter.onSyncStart(buildId, projectRule.project, projectPath)
    sendEventToListeners(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))

    // Calling collectProcessedError after the listener has already been cleaned up must not leak pending details.
    reporter.collectProcessedError(buildId, projectRule.project, projectPath, ExternalSystemException("Late failure"))
    Truth.assertThat(reporter.hasPendingFailureDetails(buildId)).isFalse()
  }

  @Test
  fun collectFailureMapsGradleBuildSrcToActiveRoot() {
    val projectPath = projectRule.project.basePath!!
    val reporter = SyncFailureUsageReporter.getInstance()

    reporter.onSyncStart(buildId, projectRule.project, projectPath)
    reporter.collectFailure("$projectPath/buildSrc", CLASS_NOT_FOUND)
    reporter.collectFailure("$projectPath/included/buildSrc", CONNECTION_DENIED)
    reporter.collectUnprocessedGradleError("$projectPath/buildSrc", IllegalStateException("buildSrc failure"))
    // Unrelated project's buildSrc must still be ignored.
    reporter.collectFailure("$projectPath-other/buildSrc", UNSUPPORTED_GRADLE_VERSION)

    val exception = ExternalSystemException("Sync failed")
    reporter.collectProcessedError(buildId, projectRule.project, projectPath, exception)
    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    Truth.assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList)
      .containsExactly(CLASS_NOT_FOUND, CONNECTION_DENIED)
      .inOrder()
    val exceptionClasses = event.studioEvent.gradleFailureDetails.errorsList.flatMap { it.exceptionsList }.map { it.exceptionClassName }
    Truth.assertThat(exceptionClasses).contains(IllegalStateException::class.java.name)
  }

  @Test
  fun fallbackFailureSuppressedWhenPrimaryFailureCollected() {
    val projectPath = projectRule.project.basePath!!
    val reporter = SyncFailureUsageReporter.getInstance()

    reporter.onSyncStart(buildId, projectRule.project, projectPath)
    // Fallback collected both before and after primary failure must not be reported when any primary failure exists.
    reporter.collectFallbackFailure(projectPath, CONNECTION_DENIED)
    reporter.collectFailure(projectPath, CLASS_NOT_FOUND)
    reporter.collectFallbackFailure(projectPath, UNSUPPORTED_GRADLE_VERSION)

    val exception = BuildIssueException(BuildIssueComposer("Test error").composeBuildIssue())
    reporter.collectProcessedError(buildId, projectRule.project, projectPath, exception)
    sendBuildFinishedEvent(exception)

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    Truth.assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList).containsExactly(CLASS_NOT_FOUND)
  }

  @Test
  fun lateCollectProcessedErrorDoesNotClearOverlappingSyncFailures() {
    val projectPath = projectRule.project.basePath!!
    val reporter = SyncFailureUsageReporter.getInstance()
    val otherBuildId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.RESOLVE_PROJECT, projectRule.project)

    reporter.onSyncStart(buildId, projectRule.project, projectPath)
    reporter.onSyncStart(otherBuildId, projectRule.project, projectPath)
    // First sync finishes and cleans up while the overlapping sync is still collecting failures.
    sendEventToListeners(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))

    reporter.collectFailure(projectPath, CLASS_NOT_FOUND)
    reporter.collectUnprocessedGradleError(projectPath, IllegalStateException("Overlapping sync failure"))

    // A late collectProcessedError for the already-cleaned-up buildId must not remove the active overlapping sync's state.
    reporter.collectProcessedError(buildId, projectRule.project, projectPath, ExternalSystemException("Late error"))
    Truth.assertThat(reporter.hasPendingFailureDetails(buildId)).isFalse()
    Truth.assertThat(reporter.hasCollectedFailureTypes(projectPath)).isTrue()
    Truth.assertThat(reporter.hasCollectedFailureDetails(projectPath)).isTrue()

    val exception = ExternalSystemException("Overlapping sync failed")
    reporter.collectProcessedError(otherBuildId, projectRule.project, projectPath, exception)
    sendEventToListeners(otherBuildId, FinishBuildEventImpl(otherBuildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    Truth.assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList).containsExactly(CLASS_NOT_FOUND)
    val exceptionClasses = event.studioEvent.gradleFailureDetails.errorsList.flatMap { it.exceptionsList }.map { it.exceptionClassName }
    Truth.assertThat(exceptionClasses).contains(IllegalStateException::class.java.name)
  }

  @Test
  fun consecutiveSyncDoesNotInheritPreviousSyncFailures() {
    val projectPath = projectRule.project.basePath!!
    val reporter = SyncFailureUsageReporter.getInstance()
    val nextBuildId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.RESOLVE_PROJECT, projectRule.project)

    // First sync collects failures and ends without collectProcessedError (e.g., cancelled/succeeded) before FinishBuildEvent fires.
    reporter.onSyncStart(buildId, projectRule.project, projectPath)
    reporter.collectFailure(projectPath, CLASS_NOT_FOUND)
    reporter.collectUnprocessedGradleError(projectPath, IllegalStateException("First sync failure"))

    // Next sync starts on the same root before buildId's FinishBuildEvent cleans up.
    reporter.onSyncStart(nextBuildId, projectRule.project, projectPath)
    sendEventToListeners(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "cancelled", FailureResultImpl()))

    // Next sync fails with its own error and must not inherit buildId's failure type or details.
    reporter.collectProcessedError(nextBuildId, projectRule.project, projectPath, ExternalSystemException("Next sync failed"))
    sendEventToListeners(nextBuildId, FinishBuildEventImpl(nextBuildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    Truth.assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList).containsExactly(UNKNOWN_GRADLE_FAILURE)
    val exceptionClasses = event.studioEvent.gradleFailureDetails.errorsList.flatMap { it.exceptionsList }.map { it.exceptionClassName }
    Truth.assertThat(exceptionClasses).doesNotContain(IllegalStateException::class.java.name)
  }

  private fun sendBuildFinishedEvent(exception: Throwable) {
    // check that listener was added and still waiting for event
    Truth.assertThat(syncViewListeners).hasSize(1)

    sendEventToListeners(
      buildId,
      FinishBuildEventImpl(
        buildId,
        null,
        System.currentTimeMillis(),
        "failed",
        ExternalSystemUtil.createFailureResult(
          "Gradle project reload failed",
          exception,
          GradleConstants.SYSTEM_ID,
          projectRule.project,
          projectRule.project.basePath!!,
          DataContext.EMPTY_CONTEXT,
        ),
      ),
    )

    // check that listener was removed up after event
    Truth.assertThat(syncViewListeners).hasSize(0)
  }

  private fun sendEventToListeners(buildId: Any, event: BuildEvent) {
    syncViewListeners.forEach { it.onEvent(buildId, event) }
  }
}

private fun GradleFailureDetails.toTestString(): String =
  printToString().lineSequence().filterNot { it.contains("line_number: ") }.joinToString(separator = "\n").trim()
