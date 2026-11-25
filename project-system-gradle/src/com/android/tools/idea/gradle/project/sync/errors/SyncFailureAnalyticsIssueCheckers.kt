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

import com.android.tools.idea.gradle.project.build.output.tomlParser.TomlErrorParser
import com.android.tools.idea.gradle.project.sync.issues.SyncFailureUsageReporter
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.GradleSyncFailure
import com.intellij.build.issue.BuildIssue
import com.intellij.openapi.util.io.toCanonicalPath
import org.jetbrains.plugins.gradle.issue.GradleIssueChecker
import org.jetbrains.plugins.gradle.issue.GradleIssueData
import org.jetbrains.plugins.gradle.issue.GradleIssueFailure

/**
 * Analytics-only [GradleIssueChecker] implementations that classify Gradle sync failures for [SyncFailureUsageReporter] without creating a
 * [BuildIssue].
 *
 * These checkers intentionally return `null` instead of a [BuildIssue] (which would be emitted as a `BuildIssueEvent` in resilient sync):
 * Gradle's stderr and build-output parsers (such as `GradleBuildScriptErrorParser`, compiler output parsers, and `TomlErrorParser`) already
 * report these failures cleanly in the Sync View with file/line positions. Returning a [BuildIssue] here would emit a duplicate error node
 * in the Sync View. Returning `null` lets us inspect the raw streamed failure for analytics while leaving the Sync View presentation
 * unchanged.
 */
private fun GradleIssueData.reportSyncFailure(failure: GradleSyncFailure) {
  SyncFailureUsageReporter.getInstance().collectFallbackFailure(projectRoot.toCanonicalPath(), failure)
}

// In non-resilient sync, GradleThrowableIssueFailure wraps Gradle daemon exceptions absent from the IDE classpath in
// PlaceholderException, so rootCause.text starts with PlaceholderException while rootCause.description starts with the
// original exception class name from PlaceholderException.toString().
private fun GradleIssueFailure.startsWithException(prefix: String): Boolean =
  text.startsWith(prefix) || description?.startsWith(prefix) == true

class DslMethodNotFoundIssueChecker : GradleIssueChecker {
  override fun check(issueData: GradleIssueData): BuildIssue? {
    val message = issueData.failure.rootCause.message ?: return null
    if (
      message.startsWith("Could not find method ") ||
        message.startsWith("Could not get unknown property ") ||
        message.startsWith("Could not set unknown property ")
    ) {
      issueData.reportSyncFailure(GradleSyncFailure.DSL_METHOD_NOT_FOUND)
    }
    return null
  }
}

class KtsCompilationIssueChecker : GradleIssueChecker {
  override fun check(issueData: GradleIssueData): BuildIssue? {
    val message = issueData.failure.rootCause.message ?: return null
    if (message.startsWith("Script compilation error:")) {
      issueData.reportSyncFailure(GradleSyncFailure.KTS_COMPILATION_ERROR)
    }
    return null
  }
}

class JavaCompilationIssueChecker : GradleIssueChecker {
  override fun check(issueData: GradleIssueData): BuildIssue? {
    val message = issueData.failure.rootCause.message ?: return null
    if (message.startsWith("Compilation failed; see the compiler ")) {
      issueData.reportSyncFailure(GradleSyncFailure.JAVA_COMPILATION_ERROR)
    }
    return null
  }
}

class GroovyCastIssueChecker : GradleIssueChecker {
  override fun check(issueData: GradleIssueData): BuildIssue? {
    val message = issueData.failure.rootCause.message ?: return null
    if (message.startsWith("Cannot cast object ")) {
      issueData.reportSyncFailure(GradleSyncFailure.CANNOT_BE_CAST_TO)
    }
    return null
  }
}

class InvalidTomlDefinitionIssueChecker : GradleIssueChecker {
  override fun check(issueData: GradleIssueData): BuildIssue? {
    val rootCause = issueData.failure.rootCause
    val message = rootCause.message
    if (
      message?.startsWith(TomlErrorParser.BUILD_ISSUE_TOML_START) == true ||
        message?.startsWith(TomlErrorParser.BUILD_ISSUE_START) == true ||
        message?.contains("org.gradle.api.internal.catalog.parser") == true ||
        rootCause.description?.contains("org.gradle.api.internal.catalog.parser") == true
    ) {
      issueData.reportSyncFailure(GradleSyncFailure.INVALID_TOML_DEFINITION)
    }
    return null
  }
}

class GroovyCompilationIssueChecker : GradleIssueChecker {
  override fun check(issueData: GradleIssueData): BuildIssue? {
    if (issueData.failure.rootCause.startsWithException("org.codehaus.groovy.control.MultipleCompilationErrorsException:")) {
      issueData.reportSyncFailure(GradleSyncFailure.GROOVY_COMPILATION_ERROR)
    }
    return null
  }
}

class UnknownPluginIssueChecker : GradleIssueChecker {
  override fun check(issueData: GradleIssueData): BuildIssue? {
    val rootCause = issueData.failure.rootCause
    when {
      rootCause.startsWithException("org.gradle.api.plugins.UnknownPluginException: Plugin [id: 'com.android.") ->
        issueData.reportSyncFailure(GradleSyncFailure.UNKNOWN_PLUGIN_COM_ANDROID)
      rootCause.startsWithException("org.gradle.api.plugins.UnknownPluginException: Plugin [id: '") ->
        issueData.reportSyncFailure(GradleSyncFailure.UNKNOWN_PLUGIN_OTHER)
    }
    return null
  }
}

class MissingOtherDependencyIssueChecker : GradleIssueChecker {
  override fun check(issueData: GradleIssueData): BuildIssue? {
    val rootCause = issueData.failure.rootCause
    if (!rootCause.startsWithException("org.gradle.internal.resolve.ModuleVersionNotFoundException:")) return null
    val message = rootCause.message
    // Exclude cases already reported by MissingAndroidPluginIssueChecker and CachedDependencyNotFoundIssueChecker.
    if (message?.startsWith("Could not find com.android.tools.build:gradle:") == true) return null
    if (message?.startsWith("No cached version of ") == true && message.contains("available for offline mode.")) return null

    issueData.reportSyncFailure(GradleSyncFailure.MISSING_DEPENDENCY_OTHER)
    return null
  }
}
