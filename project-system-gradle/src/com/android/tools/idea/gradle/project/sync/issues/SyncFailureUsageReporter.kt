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

import com.android.tools.analytics.UsageTracker
import com.android.tools.idea.gradle.project.build.output.BuildOutputErrorsListener
import com.android.tools.idea.gradle.project.sync.GradleSyncStateHolder
import com.android.tools.idea.gradle.project.sync.idea.isResilientSyncEnabled
import com.android.tools.idea.gradle.util.GradleVersions
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.GradleSyncFailure
import com.google.wireless.android.sdk.stats.BuildOutputWindowStats
import com.google.wireless.android.sdk.stats.GradleFailureDetails
import com.intellij.build.SyncViewManager
import com.intellij.build.events.FinishBuildEvent
import com.intellij.build.output.BuildOutputParser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.externalSystem.issue.BuildIssueException
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.jetbrains.rd.util.concurrentMapOf
import org.jetbrains.annotations.SystemIndependent
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.util.GradleBundle

/**
 * This service is responsible for collecting sync failure information to be reported to metrics. Failure means that an exception was thrown
 * from Gradle during sync and if this exception is recognised during exception handling process the corresponding value will be collected
 * in this service. In the end, in `onSyncFailure` listener call, collected value is reported to the metrics. This service waits for
 * [FinishBuildEvent] to be sent to [SyncViewManager], it subscribes to the [SyncViewManager] at sync start for this. Waiting for this event
 * guarantees that both IssueChecker error handling flow and [BuildOutputParser] flow finished processing, so we have all error-related data
 * to report.
 */
@Service(Service.Level.APP)
class SyncFailureUsageReporter {
  private class TaskFailureState {
    val failureTypes = mutableListOf<GradleSyncFailure>()
    val fallbackFailureTypes = mutableListOf<GradleSyncFailure>()
    var failureDetails: GradleFailureDetails? = null
  }

  private val collectedFailureDetailsByBuildId = concurrentMapOf<Any, AndroidStudioEvent.Builder>()
  private val activeErrorListenersByBuildId = concurrentMapOf<Any, BuildOutputErrorsListener>()
  // Tracks active RESOLVE_PROJECT sync tasks and their isolated collected failures per canonical root path so non-sync EXECUTE_TASK
  // GradleIssueChecker invocations do not populate sync telemetry state without cleanup, and consecutive or overlapping syncs on the
  // same root do not leak or clobber each other's failures.
  private val activeSyncTasksByProjectPath = concurrentMapOf<String, LinkedHashMap<ExternalSystemTaskId, TaskFailureState>>()

  companion object {
    @JvmStatic
    fun getInstance(): SyncFailureUsageReporter = ApplicationManager.getApplication().getService(SyncFailureUsageReporter::class.java)
  }

  private fun normalizePath(path: @SystemIndependent String): String = ExternalSystemApiUtil.toCanonicalPath(path)

  private fun findActiveSyncRoot(path: @SystemIndependent String): String? {
    val normalizedPath = normalizePath(path)
    if (activeSyncTasksByProjectPath.containsKey(normalizedPath)) return normalizedPath
    // On Gradle < 8.0, GradleBuildSrcProjectsResolver resolves `<buildPath>/buildSrc` in a separate context whose
    // projectPath is `<buildPath>/buildSrc` rather than the main sync's rootProjectPath. Map `buildSrc` failures
    // back to their active sync root so collectProcessedError(rootProjectPath) still finds them.
    if (normalizedPath.endsWith("/buildSrc")) {
      val parentPath = normalizedPath.removeSuffix("/buildSrc")
      if (activeSyncTasksByProjectPath.containsKey(parentPath)) return parentPath
      return activeSyncTasksByProjectPath.keys
        .filter { activeRoot -> FileUtil.isAncestor(activeRoot, parentPath, false) }
        .maxByOrNull { it.length }
    }
    return null
  }

  // Used by SyncFailureUsageReporterTest to verify FinishBuildEvent cleans up collectedFailureDetailsByBuildId
  // without leaking entries after cleanup.
  @TestOnly fun hasPendingFailureDetails(buildId: Any): Boolean = collectedFailureDetailsByBuildId.containsKey(buildId)

  // Used by SyncFailureUsageReporterTest to verify non-sync EXECUTE_TASK invocations do not populate failure types or details.
  @TestOnly
  fun hasCollectedFailureTypes(rootProjectPath: @SystemIndependent String): Boolean {
    var result = false
    activeSyncTasksByProjectPath.computeIfPresent(normalizePath(rootProjectPath)) { _, tasks ->
      result = tasks.values.any { it.failureTypes.isNotEmpty() || it.fallbackFailureTypes.isNotEmpty() }
      tasks
    }
    return result
  }

  @TestOnly
  fun hasCollectedFailureDetails(rootProjectPath: @SystemIndependent String): Boolean {
    var result = false
    activeSyncTasksByProjectPath.computeIfPresent(normalizePath(rootProjectPath)) { _, tasks ->
      result = tasks.values.any { it.failureDetails != null }
      tasks
    }
    return result
  }

  fun onSyncStart(externalSystemTaskId: ExternalSystemTaskId?, project: Project, rootProjectPath: @SystemIndependent String) {
    if (externalSystemTaskId == null || project.isDisposed) return
    val normalizedRootPath = normalizePath(rootProjectPath)

    // Register against a project-level Disposable plugin service rather than Project directly to avoid retaining
    // plugin classes across dynamic plugin unloads.
    val parentDisposable = project.getService(GradleSyncStateHolder.SyncStateUpdaterService::class.java) ?: return
    val disposable = Disposer.newCheckedDisposable("syncViewListenerDisposable")
    if (!Disposer.tryRegister(parentDisposable, disposable)) {
      Disposer.dispose(disposable)
      return
    }

    val cleanup = {
      activeErrorListenersByBuildId.compute(externalSystemTaskId) { _, _ ->
        collectedFailureDetailsByBuildId.remove(externalSystemTaskId)
        null
      }
      activeSyncTasksByProjectPath.computeIfPresent(normalizedRootPath) { _, tasks ->
        tasks.remove(externalSystemTaskId)
        if (tasks.isEmpty()) null else tasks
      }
    }

    var registered = false
    try {
      val gradleVersion = GradleVersions.getInstance().getGradleVersion(project)
      // Initial best-effort estimate; updated with the exact ProjectResolverContext.isResilientSyncEnabled()
      // once GradleProjectResolver initializes before Gradle starts streaming BuildIssueEvents.
      val errorsListener =
        BuildOutputErrorsListener(externalSystemTaskId, disposable, isResilientSync = isResilientSyncEnabled(gradleVersion)) {
          buildErrorMessages ->
          collectedFailureDetailsByBuildId[externalSystemTaskId]?.let {
            // Attach stats generated by BuildOutputParsers
            val buildOutputWindowStats = BuildOutputWindowStats.newBuilder().addAllBuildErrorMessages(buildErrorMessages).build()
            UsageTracker.log(it.setBuildOutputWindowStats(buildOutputWindowStats))
          }
        }
      if (!Disposer.tryRegister(disposable) { cleanup() }) return
      activeErrorListenersByBuildId[externalSystemTaskId] = errorsListener
      activeSyncTasksByProjectPath.compute(normalizedRootPath) { _, existing ->
        (existing ?: LinkedHashMap()).apply { put(externalSystemTaskId, TaskFailureState()) }
      }
      project.getService(SyncViewManager::class.java).addListener(errorsListener, disposable)
      if (!disposable.isDisposed) {
        registered = true
      }
    } finally {
      // If project disposal raced with setup or addListener() threw, FinishBuildEvent will never fire for this listener;
      // clear any map entries already inserted and dispose the disposable immediately.
      if (!registered) {
        cleanup()
        Disposer.dispose(disposable)
      }
    }
  }

  /**
   * Updates whether the active sync's [BuildOutputErrorsListener] should ignore streamed resilient-sync issue-checker events once
   * [org.jetbrains.plugins.gradle.service.project.ProjectResolverContext] has resolved the Gradle version and phased-sync state.
   */
  fun setResilientSyncEnabled(externalSystemTaskId: ExternalSystemTaskId?, enabled: Boolean) {
    if (externalSystemTaskId == null) return
    activeErrorListenersByBuildId[externalSystemTaskId]?.isResilientSync = enabled
  }

  fun collectFailure(rootProjectPath: @SystemIndependent String, failure: GradleSyncFailure) {
    val activeSyncRoot = findActiveSyncRoot(rootProjectPath) ?: return
    activeSyncTasksByProjectPath.computeIfPresent(activeSyncRoot) { _, tasks ->
      tasks.values.lastOrNull()?.let { state ->
        // Deduplicate failure types because resilient model fetch can invoke issue checkers once per model provider.
        if (failure !in state.failureTypes) {
          state.failureTypes.add(failure)
        }
      }
      tasks
    }
  }

  /**
   * Collects a fallback failure classification from an analytics-only [org.jetbrains.plugins.gradle.issue.GradleIssueChecker]. Reported
   * only if no primary issue checker collected a failure via [collectFailure] for the sync.
   */
  fun collectFallbackFailure(rootProjectPath: @SystemIndependent String, failure: GradleSyncFailure) {
    val activeSyncRoot = findActiveSyncRoot(rootProjectPath) ?: return
    activeSyncTasksByProjectPath.computeIfPresent(activeSyncRoot) { _, tasks ->
      tasks.values.lastOrNull()?.let { state ->
        if (failure !in state.fallbackFailureTypes) {
          state.fallbackFailureTypes.add(failure)
        }
      }
      tasks
    }
  }

  fun collectProcessedError(
    externalSystemTaskId: ExternalSystemTaskId?,
    project: Project,
    rootProjectPath: @SystemIndependent String,
    processedError: Throwable?,
  ) {
    if (externalSystemTaskId == null) return
    val normalizedRootPath = normalizePath(rootProjectPath)
    var collectedPrimary: List<GradleSyncFailure>? = null
    var collectedFallback: List<GradleSyncFailure>? = null
    var collectedDetails: GradleFailureDetails? = null
    var taskIsActive = false
    activeSyncTasksByProjectPath.computeIfPresent(normalizedRootPath) { _, tasks ->
      tasks[externalSystemTaskId]?.let { state ->
        taskIsActive = true
        collectedPrimary = state.failureTypes.toList()
        collectedFallback = state.fallbackFailureTypes.toList()
        collectedDetails = state.failureDetails
        state.failureTypes.clear()
        state.fallbackFailureTypes.clear()
        state.failureDetails = null
      }
      tasks
    }
    if (!taskIsActive) return

    // If nothing was collected by primary issue checkers, fall back to analytics-only checkers, then derive details from the processed
    // error (e.g. if it has a BuildIssue attached then something just did not report the recognized failure).
    val failureTypes =
      collectedPrimary?.takeIf { it.isNotEmpty() }
        ?: collectedFallback?.takeIf { it.isNotEmpty() }
        ?: deriveSyncFailureFromProcessedError(processedError)
    val failureErrorDetails =
      (collectedDetails ?: extractGradleFailureDetails(processedError) ?: GradleFailureDetails.newBuilder().build()).let {
        GradleFailureDetails.newBuilder().mergeFrom(it).addAllDetectedGradleSyncFailures(failureTypes).build()
      }

    // At this point we start waiting for finish event in the listener and loosing guarantee that no other sync starts before that.
    // Create half-prepared event from what we have now and put it to the map by build id, guarded atomically against
    // concurrent cleanup() so a post-cleanup call cannot permanently leak an entry in this app-level service.
    val syncStateHolder = GradleSyncStateHolder.getInstance(project)
    val eventBuilder =
      syncStateHolder
        .generateSyncEvent(AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS, rootProjectPath)
        .setGradleFailureDetails(failureErrorDetails)
    activeErrorListenersByBuildId.computeIfPresent(externalSystemTaskId) { _, listener ->
      collectedFailureDetailsByBuildId[externalSystemTaskId] = eventBuilder
      listener
    }
  }

  private fun deriveSyncFailureFromProcessedError(error: Throwable?): List<GradleSyncFailure> =
    listOf(
      if (error is BuildIssueException) {
        when {
          error.buildIssue.javaClass.packageName.startsWith("com.android.tools.") ->
            GradleSyncFailure.ANDROID_BUILD_ISSUE_CREATED_UNKNOWN_FAILURE
          error.buildIssue.title == GradleBundle.message("gradle.build.issue.gradle.unsupported.title") ->
            GradleSyncFailure.UNSUPPORTED_GRADLE_VERSION
          else -> GradleSyncFailure.BUILD_ISSUE_CREATED_UNKNOWN_FAILURE
        }
      } else {
        GradleSyncFailure.UNKNOWN_GRADLE_FAILURE
      }
    )

  fun collectUnprocessedGradleError(rootProjectPath: @SystemIndependent String, gradleError: Throwable?) {
    val activeSyncRoot = findActiveSyncRoot(rootProjectPath) ?: return
    val gradleFailureDetails = extractGradleFailureDetails(gradleError) ?: return
    activeSyncTasksByProjectPath.computeIfPresent(activeSyncRoot) { _, tasks ->
      tasks.values.lastOrNull()?.failureDetails = gradleFailureDetails
      tasks
    }
  }

  private fun extractGradleFailureDetails(gradleError: Throwable?): GradleFailureDetails? {
    if (gradleError == null) return null
    return GradleExceptionAnalyticsSupport().extractFailureDetails(gradleError).toAnalyticsMessage()
  }
}
