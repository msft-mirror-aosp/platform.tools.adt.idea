/*
 * Copyright (C) 2021 The Android Open Source Project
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
package com.android.tools.idea.gradle.project.sync

import com.android.testutils.ignore.IgnoreTestRule
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Expect
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.GradleSyncStats
import com.google.wireless.android.sdk.stats.GradleSyncStats.GradleSyncPhaseData.PhaseResult
import com.google.wireless.android.sdk.stats.GradleSyncStats.GradleSyncPhaseData.SyncPhase
import com.google.wireless.android.sdk.stats.GradleSyncStats.GradleSyncPhaseData.SyncPhase.GRADLE_CONFIGURE_BUILD
import com.google.wireless.android.sdk.stats.GradleSyncStats.GradleSyncPhaseData.SyncPhase.GRADLE_CONFIGURE_ROOT_BUILD
import com.google.wireless.android.sdk.stats.GradleSyncStats.GradleSyncPhaseData.SyncPhase.GRADLE_RUN_MAIN_TASKS
import com.google.wireless.android.sdk.stats.GradleSyncStats.GradleSyncPhaseData.SyncPhase.GRADLE_RUN_WORK
import com.google.wireless.android.sdk.stats.GradleSyncStats.GradleSyncPhaseData.SyncPhase.PROJECT_SETUP
import com.google.wireless.android.sdk.stats.GradleSyncStats.GradleSyncPhaseData.SyncPhase.SYNC_TOTAL
import com.google.wireless.android.sdk.stats.GradleSyncStats.UserRequestedExecution.USER_REQUESTED_PARALLEL
import com.google.wireless.android.sdk.stats.GradleSyncStats.UserRequestedExecution.USER_REQUESTED_SEQUENTIAL
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.runInEdtAndGet
import java.io.File
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GradleSyncEventLoggerTest {
  @get:Rule val projectRule = AndroidProjectRule.onDisk()

  @get:Rule val temporaryFolder = TemporaryFolder()

  @get:Rule val expect: Expect = Expect.create()

  private var now: Long = 0

  private val eventLogger = GradleSyncEventLogger { now }

  @get:Rule val ignoreTests = IgnoreTestRule()

  @Before
  fun setUp() {
    // Isolate tests from any gradle.properties in the host's Gradle user home.
    GradleSettings.getInstance(projectRule.project).serviceDirectoryPath =
      FileUtil.toSystemIndependentName(temporaryFolder.newFolder().path)
  }

  @Test
  fun whenStarted() {
    GradleSyncStateHolder.getInstance(projectRule.project).recordGradleVersion(GradleVersion.version("9.2.1"))
    eventLogger.syncStarted(GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT, GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED)

    val event = eventLogger.generateSyncEvent(projectRule.project, "/", AndroidStudioEvent.EventKind.GRADLE_SYNC_STARTED)

    expect.that(event.kind).named("kind").isEqualTo(AndroidStudioEvent.EventKind.GRADLE_SYNC_STARTED)
    expect.that(event.hasGradleVersion()).named("gradleVersion").isFalse()
    expect.that(event.gradleSyncStats.syncType).named("syncType").isEqualTo(GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT)
    expect.that(event.gradleSyncStats.trigger).named("trigger").isEqualTo(GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED)
    expect.that(event.gradleSyncStats.gradleTimeMs).named("gradleTimeMs").isEqualTo(-1)
    expect.that(event.gradleSyncStats.ideTimeMs).named("ideTimeMs").isEqualTo(-1)
    expect.that(event.gradleSyncStats.totalTimeMs).named("totalTimeMs").isEqualTo(0)
    expect.that(event.gradleSyncStats.gradleSyncPhasesDataList).named("gradleSyncPhasesDataList").isEmpty()
  }

  @Test
  fun whensSetupStarted() {
    eventLogger.syncStarted(GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT, GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED)
    now = 2
    eventLogger.setupStarted()

    val event = eventLogger.generateSyncEvent(projectRule.project, "/", AndroidStudioEvent.EventKind.GRADLE_SYNC_SETUP_STARTED)

    expect.that(event.kind).named("kind").isEqualTo(AndroidStudioEvent.EventKind.GRADLE_SYNC_SETUP_STARTED)
    expect.that(event.gradleSyncStats.syncType).named("syncType").isEqualTo(GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT)
    expect.that(event.gradleSyncStats.trigger).named("trigger").isEqualTo(GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED)
    expect.that(event.gradleSyncStats.gradleTimeMs).named("gradleTimeMs").isEqualTo(2)
    expect.that(event.gradleSyncStats.ideTimeMs).named("ideTimeMs").isEqualTo(-1)
    expect.that(event.gradleSyncStats.totalTimeMs).named("totalTimeMs").isEqualTo(2)
    expect.that(event.gradleSyncStats.gradleSyncPhasesDataList).named("gradleSyncPhasesDataList").isEmpty()
  }

  @Test
  fun whenEnded() {
    eventLogger.syncStarted(GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT, GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED)
    GradleSyncStateHolder.getInstance(projectRule.project).recordGradleVersion(GradleVersion.version("9.2.1"))

    // Phases Events from Gradle
    eventLogger.syncPhaseStarted(GRADLE_CONFIGURE_ROOT_BUILD)
    eventLogger.syncPhaseStarted(GRADLE_CONFIGURE_BUILD)
    eventLogger.gradlePhaseFinished(GRADLE_CONFIGURE_BUILD, 1, 2, PhaseResult.SUCCESS)
    eventLogger.syncPhaseStarted(GRADLE_RUN_WORK)
    eventLogger.gradlePhaseFinished(GRADLE_RUN_WORK, 2, 3, PhaseResult.SUCCESS)
    eventLogger.gradlePhaseFinished(GRADLE_CONFIGURE_ROOT_BUILD, 1, 3, PhaseResult.SUCCESS)
    eventLogger.syncPhaseStarted(GRADLE_RUN_MAIN_TASKS)
    eventLogger.syncPhaseStarted(GRADLE_RUN_WORK)
    eventLogger.gradlePhaseFinished(GRADLE_RUN_WORK, 3, 4, PhaseResult.SUCCESS)
    eventLogger.gradlePhaseFinished(GRADLE_RUN_MAIN_TASKS, 3, 4, PhaseResult.SUCCESS)

    now = 4
    eventLogger.setupStarted()
    now = 5
    eventLogger.syncEnded(success = true)

    val event = eventLogger.generateSyncEvent(projectRule.project, "/", AndroidStudioEvent.EventKind.GRADLE_SYNC_ENDED)

    expect.that(event.kind).named("kind").isEqualTo(AndroidStudioEvent.EventKind.GRADLE_SYNC_ENDED)
    expect.that(event.gradleVersion).named("gradleVersion").isEqualTo("9.2.1")
    expect.that(event.gradleSyncStats.syncType).named("syncType").isEqualTo(GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT)
    expect.that(event.gradleSyncStats.trigger).named("trigger").isEqualTo(GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED)
    expect.that(event.gradleSyncStats.gradleTimeMs).named("gradleTimeMs").isEqualTo(4)
    expect.that(event.gradleSyncStats.ideTimeMs).named("ideTimeMs").isEqualTo(1)
    expect.that(event.gradleSyncStats.totalTimeMs).named("totalTimeMs").isEqualTo(5)
    expect
      .that(event.gradleSyncStats.gradleSyncPhasesDataList)
      .containsExactly(
        phase(listOf(SYNC_TOTAL, GRADLE_CONFIGURE_ROOT_BUILD, GRADLE_CONFIGURE_BUILD), 1, 2, PhaseResult.SUCCESS),
        phase(listOf(SYNC_TOTAL, GRADLE_CONFIGURE_ROOT_BUILD, GRADLE_RUN_WORK), 2, 3, PhaseResult.SUCCESS),
        phase(listOf(SYNC_TOTAL, GRADLE_CONFIGURE_ROOT_BUILD), 1, 3, PhaseResult.SUCCESS),
        phase(listOf(SYNC_TOTAL, GRADLE_RUN_MAIN_TASKS, GRADLE_RUN_WORK), 3, 4, PhaseResult.SUCCESS),
        phase(listOf(SYNC_TOTAL, GRADLE_RUN_MAIN_TASKS), 3, 4, PhaseResult.SUCCESS),
        phase(listOf(SYNC_TOTAL, PROJECT_SETUP), 4, 5, PhaseResult.SUCCESS),
        phase(listOf(SYNC_TOTAL), 0, 5, PhaseResult.SUCCESS),
      )
  }

  @Test
  fun whenFailed() {
    eventLogger.syncStarted(GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT, GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED)
    GradleSyncStateHolder.getInstance(projectRule.project).recordGradleVersion(GradleVersion.version("9.2.1"))

    // Phases Events from Gradle
    eventLogger.syncPhaseStarted(GRADLE_CONFIGURE_ROOT_BUILD)
    eventLogger.syncPhaseStarted(GRADLE_CONFIGURE_BUILD)
    eventLogger.gradlePhaseFinished(GRADLE_CONFIGURE_BUILD, 1, 2, PhaseResult.SUCCESS)
    eventLogger.syncPhaseStarted(GRADLE_RUN_WORK)
    eventLogger.gradlePhaseFinished(GRADLE_RUN_WORK, 2, 3, PhaseResult.SUCCESS)
    eventLogger.gradlePhaseFinished(GRADLE_CONFIGURE_ROOT_BUILD, 1, 4, PhaseResult.FAILURE)

    now = 4
    eventLogger.syncEnded(success = false)

    val event = eventLogger.generateSyncEvent(projectRule.project, "/", AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE)

    expect.that(event.kind).named("kind").isEqualTo(AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE)
    expect.that(event.gradleVersion).named("gradleVersion").isEqualTo("9.2.1")
    expect.that(event.gradleSyncStats.syncType).named("syncType").isEqualTo(GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT)
    expect.that(event.gradleSyncStats.trigger).named("trigger").isEqualTo(GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED)
    expect.that(event.gradleSyncStats.gradleTimeMs).named("gradleTimeMs").isEqualTo(-1)
    expect.that(event.gradleSyncStats.ideTimeMs).named("ideTimeMs").isEqualTo(-1)
    expect.that(event.gradleSyncStats.totalTimeMs).named("totalTimeMs").isEqualTo(4)
    expect
      .that(event.gradleSyncStats.gradleSyncPhasesDataList)
      .containsExactly(
        phase(listOf(SYNC_TOTAL, GRADLE_CONFIGURE_ROOT_BUILD, GRADLE_CONFIGURE_BUILD), 1, 2, PhaseResult.SUCCESS),
        phase(listOf(SYNC_TOTAL, GRADLE_CONFIGURE_ROOT_BUILD, GRADLE_RUN_WORK), 2, 3, PhaseResult.SUCCESS),
        phase(listOf(SYNC_TOTAL, GRADLE_CONFIGURE_ROOT_BUILD), 1, 4, PhaseResult.FAILURE),
        phase(listOf(SYNC_TOTAL), 0, 4, PhaseResult.FAILURE),
      )
  }

  @Test
  fun userRequestedSyncType_belowGradle94_readsOrgGradleParallel() {
    expect.that(loggedUserRequestedSyncType("9.3.1", projectProperties = "org.gradle.parallel=true")).isEqualTo(USER_REQUESTED_PARALLEL)
    expect.that(loggedUserRequestedSyncType("9.3.1", projectProperties = "org.gradle.parallel=false")).isEqualTo(USER_REQUESTED_SEQUENTIAL)
    expect.that(loggedUserRequestedSyncType("9.3.1", projectProperties = null)).isEqualTo(USER_REQUESTED_SEQUENTIAL)
    expect
      .that(loggedUserRequestedSyncType("9.3.1", projectProperties = "org.gradle.tooling.parallel=true"))
      .isEqualTo(USER_REQUESTED_SEQUENTIAL)
  }

  @Test
  fun userRequestedSyncType_gradle94AndAbove_readsOrgGradleToolingParallel() {
    for (version in listOf("9.4-rc-1", "9.4", "9.7")) {
      expect
        .that(loggedUserRequestedSyncType(version, projectProperties = "org.gradle.tooling.parallel=true"))
        .named(version)
        .isEqualTo(USER_REQUESTED_PARALLEL)
    }
    expect
      .that(loggedUserRequestedSyncType("9.4", projectProperties = "org.gradle.tooling.parallel=false"))
      .isEqualTo(USER_REQUESTED_SEQUENTIAL)
    expect.that(loggedUserRequestedSyncType("9.4", projectProperties = null)).isEqualTo(USER_REQUESTED_SEQUENTIAL)
    expect.that(loggedUserRequestedSyncType("9.4", projectProperties = "org.gradle.parallel=true")).isEqualTo(USER_REQUESTED_SEQUENTIAL)
  }

  @Test
  fun userRequestedSyncType_userPropertiesOverrideProjectProperties() {
    expect
      .that(
        loggedUserRequestedSyncType(
          "9.4",
          projectProperties = "org.gradle.tooling.parallel=true",
          userProperties = "org.gradle.tooling.parallel=false",
        )
      )
      .isEqualTo(USER_REQUESTED_SEQUENTIAL)
    expect
      .that(
        loggedUserRequestedSyncType(
          "9.4",
          projectProperties = "org.gradle.tooling.parallel=false",
          userProperties = "org.gradle.tooling.parallel=true",
        )
      )
      .isEqualTo(USER_REQUESTED_PARALLEL)
  }

  @Test
  fun userRequestedSyncType_unknownGradleVersion_isUnset() {
    val projectRoot = createProjectWithGradleProperties(projectProperties = "org.gradle.parallel=true\norg.gradle.tooling.parallel=true")
    val rootPath = FileUtil.toSystemIndependentName(projectRoot.path)
    val resolved = resolveUserRequestedSyncType(projectRule.project, rootPath)
    eventLogger.syncStarted(
      GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT,
      GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED,
      resolved,
    )

    val event = eventLogger.generateSyncEvent(projectRule.project, rootPath, AndroidStudioEvent.EventKind.GRADLE_SYNC_ENDED)

    expect.that(resolved).isNull()
    expect.that(event.gradleSyncStats.hasUserRequestedSyncType()).isFalse()
  }

  @Test
  fun userRequestedSyncType_prefersLinkedWrapperVersionOverLastSynced() {
    val projectRoot = createProjectWithGradleProperties(projectProperties = "org.gradle.parallel=false\norg.gradle.tooling.parallel=true")
    val rootPath = linkWrappedProject(projectRoot, "9.4")
    GradleSyncStateHolder.getInstance(projectRule.project).recordGradleVersion(GradleVersion.version("9.3.1"))
    eventLogger.syncStarted(
      GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT,
      GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED,
      resolveUserRequestedSyncType(projectRule.project, rootPath),
    )

    val startedEvent = eventLogger.generateSyncEvent(projectRule.project, rootPath, AndroidStudioEvent.EventKind.GRADLE_SYNC_STARTED)
    val failureEvent = eventLogger.generateSyncEvent(projectRule.project, rootPath, AndroidStudioEvent.EventKind.GRADLE_SYNC_FAILURE)

    expect.that(startedEvent.hasGradleVersion()).isFalse()
    expect.that(startedEvent.gradleSyncStats.userRequestedSyncType).isEqualTo(USER_REQUESTED_PARALLEL)
    expect.that(failureEvent.gradleSyncStats.userRequestedSyncType).isEqualTo(USER_REQUESTED_PARALLEL)
  }

  @Test
  fun userRequestedSyncType_reusedWithinSyncAndResetOnNewSync() {
    val projectRoot = createProjectWithGradleProperties(projectProperties = "org.gradle.tooling.parallel=true")
    val rootPath = FileUtil.toSystemIndependentName(projectRoot.path)
    GradleSyncStateHolder.getInstance(projectRule.project).recordGradleVersion(GradleVersion.version("9.4"))
    eventLogger.syncStarted(
      GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT,
      GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED,
      resolveUserRequestedSyncType(projectRule.project, rootPath),
    )

    val setupEvent = eventLogger.generateSyncEvent(projectRule.project, rootPath, AndroidStudioEvent.EventKind.GRADLE_SYNC_SETUP_STARTED)
    projectRoot.resolve("gradle.properties").writeText("org.gradle.tooling.parallel=false")
    val issuesEvent = runInEdtAndGet {
      eventLogger.generateSyncEvent(projectRule.project, rootPath, AndroidStudioEvent.EventKind.GRADLE_SYNC_ISSUES)
    }

    eventLogger.syncStarted(
      GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT,
      GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED,
      resolveUserRequestedSyncType(projectRule.project, rootPath),
    )
    val nextSyncEvent = eventLogger.generateSyncEvent(projectRule.project, rootPath, AndroidStudioEvent.EventKind.GRADLE_SYNC_ENDED)

    eventLogger.syncStarted(GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT, GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED)
    val clearedSyncEvent = eventLogger.generateSyncEvent(projectRule.project, rootPath, AndroidStudioEvent.EventKind.GRADLE_SYNC_ENDED)

    expect.that(setupEvent.gradleSyncStats.userRequestedSyncType).isEqualTo(USER_REQUESTED_PARALLEL)
    expect.that(issuesEvent.gradleSyncStats.userRequestedSyncType).isEqualTo(USER_REQUESTED_PARALLEL)
    expect.that(nextSyncEvent.gradleSyncStats.userRequestedSyncType).isEqualTo(USER_REQUESTED_SEQUENTIAL)
    expect.that(clearedSyncEvent.gradleSyncStats.hasUserRequestedSyncType()).isFalse()
  }

  @Test
  fun userRequestedSyncType_malformedUnicodeEscape_doesNotThrow() {
    val projectRoot = createProjectWithGradleProperties(projectProperties = "bad=\\u12\norg.gradle.tooling.parallel=true")
    val rootPath = FileUtil.toSystemIndependentName(projectRoot.path)
    GradleSyncStateHolder.getInstance(projectRule.project).recordGradleVersion(GradleVersion.version("9.4"))

    expect.that(resolveUserRequestedSyncType(projectRule.project, rootPath)).isEqualTo(USER_REQUESTED_SEQUENTIAL)
  }

  private fun loggedUserRequestedSyncType(
    gradleVersion: String,
    projectProperties: String?,
    userProperties: String? = null,
  ): GradleSyncStats.UserRequestedExecution {
    val projectRoot = createProjectWithGradleProperties(projectProperties, userProperties)
    val rootPath = FileUtil.toSystemIndependentName(projectRoot.path)
    GradleSyncStateHolder.getInstance(projectRule.project).recordGradleVersion(GradleVersion.version(gradleVersion))
    eventLogger.syncStarted(
      GradleSyncStats.GradleSyncType.GRADLE_SYNC_TYPE_SINGLE_VARIANT,
      GradleSyncStats.Trigger.TRIGGER_TEST_REQUESTED,
      resolveUserRequestedSyncType(projectRule.project, rootPath),
    )
    return eventLogger
      .generateSyncEvent(projectRule.project, rootPath, AndroidStudioEvent.EventKind.GRADLE_SYNC_ENDED)
      .gradleSyncStats
      .userRequestedSyncType
  }

  private fun linkWrappedProject(projectRoot: File, gradleVersion: String): String {
    val wrapperProperties = projectRoot.resolve("gradle/wrapper/gradle-wrapper.properties")
    wrapperProperties.parentFile.mkdirs()
    wrapperProperties.writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-$gradleVersion-bin.zip\n")
    val rootPath = FileUtil.toSystemIndependentName(projectRoot.path)
    GradleSettings.getInstance(projectRule.project)
      .linkProject(
        GradleProjectSettings().apply {
          externalProjectPath = rootPath
          distributionType = DistributionType.DEFAULT_WRAPPED
        }
      )
    return rootPath
  }

  private fun createProjectWithGradleProperties(projectProperties: String?, userProperties: String? = null): File {
    val projectRoot = temporaryFolder.newFolder()
    val gradleUserHome = temporaryFolder.newFolder()
    GradleSettings.getInstance(projectRule.project).serviceDirectoryPath = FileUtil.toSystemIndependentName(gradleUserHome.path)
    if (projectProperties != null) {
      projectRoot.resolve("gradle.properties").writeText(projectProperties)
    }
    if (userProperties != null) {
      gradleUserHome.resolve("gradle.properties").writeText(userProperties)
    }
    return projectRoot
  }

  private fun phase(phase: List<SyncPhase>, startTimestamp: Long, endTimestamp: Long, status: PhaseResult) =
    GradleSyncStats.GradleSyncPhaseData.newBuilder()
      .addAllPhaseStack(phase)
      .setPhaseStartTimestampMs(startTimestamp)
      .setPhaseEndTimestampMs(endTimestamp)
      .setPhaseResult(status)
      .build()
}
