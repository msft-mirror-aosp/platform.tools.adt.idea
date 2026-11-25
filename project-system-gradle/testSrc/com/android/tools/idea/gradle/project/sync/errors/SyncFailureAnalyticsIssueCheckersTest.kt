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

class SyncFailureAnalyticsIssueCheckersTest {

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
    usageTracker.close()
    UsageTracker.cleanAfterTesting()
  }

  @Test
  fun dslMethodNotFound() {
    assertDetectedFailures(
      message = "Could not find method abdd() for arguments [] on root project 'project' of type org.gradle.api.Project",
      description =
        "org.gradle.internal.metaobject.AbstractDynamicObject\$CustomMessageMissingMethodException: Could not find method abdd()",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.DSL_METHOD_NOT_FOUND),
    )
    assertDetectedFailures(
      message = "Could not get unknown property 'abdd' for root project 'project' of type org.gradle.api.Project",
      description = "groovy.lang.MissingPropertyException: Could not get unknown property 'abdd'",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.DSL_METHOD_NOT_FOUND),
    )
    assertDetectedFailures(
      message = "Could not set unknown property 'abdd' for root project 'project' of type org.gradle.api.Project",
      description = "groovy.lang.MissingPropertyException: Could not set unknown property 'abdd'",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.DSL_METHOD_NOT_FOUND),
    )
  }

  @Test
  fun ktsCompilationError() {
    assertDetectedFailures(
      message = "Script compilation error:\n  Line 10: abcd()\n           ^ Unresolved reference: abcd",
      description = "org.gradle.kotlin.dsl.support.ScriptCompilationException: Script compilation error:",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.KTS_COMPILATION_ERROR),
    )
  }

  @Test
  fun javaCompilationError() {
    assertDetectedFailures(
      message = "Compilation failed; see the compiler error output for details.",
      description =
        "org.gradle.api.internal.tasks.compile.CompilationFailedException: Compilation failed; see the compiler error output for details.",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.JAVA_COMPILATION_ERROR),
    )
  }

  @Test
  fun groovyCastError() {
    assertDetectedFailures(
      message = "Cannot cast object 'abc' with class 'java.lang.String' to class 'java.util.Date'",
      description = "org.codehaus.groovy.runtime.typehandling.GroovyCastException: Cannot cast object 'abc'",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.CANNOT_BE_CAST_TO),
    )
  }

  @Test
  fun invalidTomlDefinition() {
    assertDetectedFailures(
      message = "Invalid TOML catalog definition:\n  - Problem: In version catalog libs, parsing failed with 1 error.",
      description = "org.gradle.api.InvalidUserDataException: Invalid TOML catalog definition:",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.INVALID_TOML_DEFINITION),
    )
    assertDetectedFailures(
      message = "On library declaration 'androidx-core-ktx' expected to find any of 'group', 'module', 'name', or 'version'.",
      description =
        "org.gradle.api.InvalidUserDataException: On library declaration\n" +
          "\tat org.gradle.api.internal.catalog.parser.TomlCatalogFileParser.parse(TomlCatalogFileParser.java:100)",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.INVALID_TOML_DEFINITION),
    )
    assertDetectedFailures(
      message = "org.gradle.api.internal.catalog.parser.InvalidVersionCatalogProblem: broken catalog",
      description = null,
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.INVALID_TOML_DEFINITION),
    )
  }

  @Test
  fun groovyCompilationError() {
    assertDetectedFailures(
      message = "startup failed:\nbuild file 'build.gradle': 5: Unexpected input: ')('",
      description = "org.codehaus.groovy.control.MultipleCompilationErrorsException: startup failed:",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.GROOVY_COMPILATION_ERROR),
    )
  }

  @Test
  fun groovyCompilationFallbackSuppressedWhenPrimaryFailureReported() {
    val projectPath = projectRule.project.basePath!!
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectPath)
    SyncFailureUsageReporter.getInstance().collectFailure(projectPath, GradleSyncFailure.GRADLE_JVM_NOT_COMPATIBLE_WITH_AGP)

    val rootCause =
      GradleIssueFailure.createIssueFailure(
        message = "startup failed:\nGeneral error during conversion: Unsupported class file major version 65",
        description = "org.codehaus.groovy.control.MultipleCompilationErrorsException: startup failed:",
      )
    val issueData = GradleIssueData.createIssueData(Path.of(projectPath), rootCause, null, null)
    assertThat(GroovyCompilationIssueChecker().check(issueData)).isNull()

    SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectPath, ExternalSystemException())
    syncViewListeners.forEach {
      it.onEvent(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))
    }

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList)
      .containsExactly(GradleSyncFailure.GRADLE_JVM_NOT_COMPATIBLE_WITH_AGP)
  }

  @Test
  fun unknownPlugin() {
    assertDetectedFailures(
      message = "Plugin [id: 'com.android.application', version: '8.5.0', apply: false] was not found in any of the following sources:",
      description =
        "org.gradle.api.plugins.UnknownPluginException: Plugin [id: 'com.android.application', version: '8.5.0', apply: false] was not found",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.UNKNOWN_PLUGIN_COM_ANDROID),
    )
    assertDetectedFailures(
      message = "Plugin [id: 'org.example.custom', version: '1.0'] was not found in any of the following sources:",
      description = "org.gradle.api.plugins.UnknownPluginException: Plugin [id: 'org.example.custom', version: '1.0'] was not found",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.UNKNOWN_PLUGIN_OTHER),
    )
  }

  @Test
  fun missingDependencyAndExclusions() {
    assertDetectedFailures(
      message = "Could not find my.not.existing.dependency:gradle:1.2.3-dev.",
      description =
        "org.gradle.internal.resolve.ModuleVersionNotFoundException: Could not find my.not.existing.dependency:gradle:1.2.3-dev.",
      expectNoBuildIssue = true,
      expectedFailures = listOf(GradleSyncFailure.MISSING_DEPENDENCY_OTHER),
    )
    // Handled by MissingAndroidPluginIssueChecker; should not also report MISSING_DEPENDENCY_OTHER.
    assertDetectedFailures(
      message = "Could not find com.android.tools.build:gradle:8.5.0.",
      description = "org.gradle.internal.resolve.ModuleVersionNotFoundException: Could not find com.android.tools.build:gradle:8.5.0.",
      expectNoBuildIssue = false,
      expectedFailures = listOf(GradleSyncFailure.MISSING_DEPENDENCY_COM_ANDROID_TOOLS_BUILD_GRADLE),
    )
    // Handled by CachedDependencyNotFoundIssueChecker; should not also report MISSING_DEPENDENCY_OTHER.
    assertDetectedFailures(
      message = "No cached version of my.not.existing.dependency:gradle:1.2.3-dev available for offline mode.",
      description =
        "org.gradle.internal.resolve.ModuleVersionNotFoundException: No cached version of my.not.existing.dependency:gradle:1.2.3-dev available for offline mode.",
      expectNoBuildIssue = false,
      expectedFailures = listOf(GradleSyncFailure.CACHED_DEPENDENCY_NOT_FOUND),
    )
  }

  @Test
  fun placeholderWrappedExceptionsInNonResilientSync() {
    // In non-resilient sync, Gradle daemon exceptions absent from the IDE classpath arrive wrapped in PlaceholderException,
    // so GradleThrowableIssueFailure.text starts with PlaceholderException while description starts with the real exception class.
    class FakePlaceholderException(private val realClassName: String, message: String) : RuntimeException(message) {
      override fun toString(): String = "$realClassName: $message"
    }

    listOf(
        Triple(
          "org.codehaus.groovy.control.MultipleCompilationErrorsException",
          "startup failed:\nbuild file 'build.gradle': 5: Unexpected input: ')('",
          GradleSyncFailure.GROOVY_COMPILATION_ERROR,
        ),
        Triple(
          "org.gradle.api.plugins.UnknownPluginException",
          "Plugin [id: 'com.android.application', version: '8.5.0', apply: false] was not found",
          GradleSyncFailure.UNKNOWN_PLUGIN_COM_ANDROID,
        ),
        Triple(
          "org.gradle.api.plugins.UnknownPluginException",
          "Plugin [id: 'org.example.custom', version: '1.0'] was not found",
          GradleSyncFailure.UNKNOWN_PLUGIN_OTHER,
        ),
        Triple(
          "org.gradle.internal.resolve.ModuleVersionNotFoundException",
          "Could not find my.not.existing.dependency:gradle:1.2.3-dev.",
          GradleSyncFailure.MISSING_DEPENDENCY_OTHER,
        ),
      )
      .forEach { (realClassName, message, expectedFailure) ->
        usageTracker.usages.clear()
        val projectPath = projectRule.project.basePath!!
        SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectPath)

        val throwableFailure =
          GradleIssueFailure.createIssueFailure(RuntimeException("Wrapper", FakePlaceholderException(realClassName, message)))
        val issueData = GradleIssueData.createIssueData(Path.of(projectPath), throwableFailure, null, null)
        assertThat(GradleIssueChecker.getKnownIssuesCheckList().mapNotNull { it.check(issueData) }).isEmpty()

        SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectPath, ExternalSystemException())
        syncViewListeners.forEach {
          it.onEvent(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))
        }

        val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
        assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList).containsExactly(expectedFailure)
      }
  }

  private fun assertDetectedFailures(
    message: String,
    description: String?,
    expectNoBuildIssue: Boolean,
    expectedFailures: List<GradleSyncFailure>,
  ) {
    usageTracker.usages.clear()
    val projectPath = projectRule.project.basePath!!
    SyncFailureUsageReporter.getInstance().onSyncStart(buildId, projectRule.project, projectPath)

    val rootCause = GradleIssueFailure.createIssueFailure(message = message, description = description)
    val wrapperFailure =
      GradleIssueFailure.createIssueFailure(
        message = "A problem occurred configuring root project 'project'.",
        description = "org.gradle.tooling.BuildActionFailureException: The supplied phased action failed with an exception.",
        causes = listOf(rootCause),
      )
    val issueData = GradleIssueData.createIssueData(Path.of(projectPath), wrapperFailure, null, null)
    val issues = GradleIssueChecker.getKnownIssuesCheckList().mapNotNull { it.check(issueData) }
    if (expectNoBuildIssue) {
      assertThat(issues).isEmpty()
    } else {
      assertThat(issues).isNotEmpty()
    }

    SyncFailureUsageReporter.getInstance().collectProcessedError(buildId, projectRule.project, projectPath, ExternalSystemException())
    syncViewListeners.forEach {
      it.onEvent(buildId, FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))
    }

    val event = usageTracker.usages.single { it.studioEvent.kind == AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE_DETAILS }
    assertThat(event.studioEvent.gradleFailureDetails.detectedGradleSyncFailuresList).isEqualTo(expectedFailures)
  }
}
