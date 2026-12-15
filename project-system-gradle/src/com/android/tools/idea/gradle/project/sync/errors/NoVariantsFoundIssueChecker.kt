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

import com.android.tools.idea.gradle.project.sync.AndroidSyncException
import com.android.tools.idea.gradle.project.sync.idea.issues.BuildIssueComposer
import com.android.tools.idea.gradle.project.sync.issues.SyncFailureUsageReporter
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.GradleSyncFailure
import com.intellij.build.BuildConsoleUtils
import com.intellij.build.issue.BuildIssue
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.util.ExceptionUtil
import org.jetbrains.plugins.gradle.issue.GradleIssueChecker
import org.jetbrains.plugins.gradle.issue.GradleIssueData

/**
 * Handles Android-specific `NO_VARIANTS_FOUND` failures streamed during resilient sync.
 *
 * Unlike Gradle compilation/DSL failures, this error is detected during Android model building while Gradle itself succeeds and prints
 * nothing to stderr. Because IntelliJ marks streamed resilient failures as suppressed (assuming build output parsers will display them),
 * this checker must return a [BuildIssue] so the error is actually shown in the Sync View.
 */
class NoVariantsFoundIssueChecker : GradleIssueChecker {
  override fun check(issueData: GradleIssueData): BuildIssue? {
    // Only handle streamed resilient-sync failures (GradleIssueFailureImpl, where issueData.error is a synthetic RuntimeException chain).
    // In non-resilient sync, AndroidGradleProjectResolver throws AndroidSyncException directly, already reports telemetry, and returns an
    // ExternalSystemException with the full message; returning a BuildIssue here would convert it into a BuildIssueException and truncate
    // the FinishBuildEvent failure message to just the short title.
    @Suppress("DEPRECATION") if (ExceptionUtil.findCause(issueData.error, AndroidSyncException::class.java) != null) return null

    val rootCause = issueData.failure.rootCause
    if (!rootCause.text.startsWith(NO_VARIANTS_FOUND_PREFIX)) return null
    val message = rootCause.message ?: return null

    SyncFailureUsageReporter.getInstance()
      .collectFailure(issueData.projectRoot.toCanonicalPath(), GradleSyncFailure.ANDROID_SYNC_NO_VARIANTS_FOUND)

    return BuildIssueComposer(message, issueTitle = BuildConsoleUtils.getMessageTitle(message)).composeBuildIssue()
  }

  companion object {
    private const val NO_VARIANTS_FOUND_PREFIX = "com.android.tools.idea.gradle.project.sync.AndroidSyncException: No variants found for '"
  }
}
