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
package com.android.tools.idea.gradle.project

import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.gradle.project.sync.utils.GradleUtils
import com.android.tools.idea.gradle.util.GradleConfigProperties
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.JdkUtils
import com.android.tools.idea.testing.runWithProjectTrust
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.replaceService
import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.USE_GRADLE_LOCAL_JAVA_HOME
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AndroidStudioProjectActivitySafeModeTest {

  @get:Rule val projectRule = AndroidProjectRule.onDisk().initAndroid(false)

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val project: Project
    get() = projectRule.project

  @Before
  fun setUp() {
    StudioFlags.RESTORE_INVALID_GRADLE_JDK_CONFIGURATION.override(true)
    StudioFlags.RESTORE_INVALID_GRADLE_JDK_CONFIGURATION_TEST_OVERRIDE.override(true)
  }

  @After
  fun tearDown() {
    StudioFlags.RESTORE_INVALID_GRADLE_JDK_CONFIGURATION.clearOverride()
    StudioFlags.RESTORE_INVALID_GRADLE_JDK_CONFIGURATION_TEST_OVERRIDE.clearOverride()
  }

  @Test
  fun untrustedProjectIsLinkedAndCompletesStartupInitialization() {
    val baseDir = File(checkNotNull(project.basePath))
    File(baseDir, "settings.gradle").writeText("rootProject.name = 'untrusted'")
    LocalFileSystem.getInstance().refreshAndFindFileByIoFile(baseDir)?.refresh(false, true)
    // The fixture already ran the startup activities while trusted, completing the single-shot initialization; use a fresh service.
    project.replaceService(
      AndroidStudioProjectActivity.StartupService::class.java,
      AndroidStudioProjectActivity.StartupService(project),
      projectRule.testRootDisposable,
    )

    runWithProjectTrust(project, trusted = false) {
      runBlocking {
        runStartupActivities()
        // Startup initialization must still complete for untrusted projects so that dependent activities are not blocked forever.
        withTimeout(10.seconds) { project.service<AndroidStudioProjectActivity.StartupService>().awaitInitialization() }
      }
    }

    // Linking is kept so that granting trust later in the session refreshes (syncs) the linked project.
    assertThat(GradleSettings.getInstance(project).getLinkedProjectSettings(FileUtil.toCanonicalPath(baseDir.absolutePath))).isNotNull()
  }

  @Test
  fun untrustedLinkedProjectDoesNotExecuteJavaBinaryDuringRecovery() {
    assumeFalse(SystemInfo.isWindows)
    val baseDir = File(checkNotNull(project.basePath))
    val markerFile = File(temporaryFolder.root, "java_executed_recovery.marker")
    GradleConfigProperties(baseDir).apply {
      javaHome = JdkUtils.createFakeJdkWithExecutableJavaPayload(temporaryFolder.newFolder(), markerFile)
      save()
    }
    val settings = GradleUtils.linkGradleProject(project, baseDir, gradleJvm = "invalid-jdk-entry")

    runWithProjectTrust(project, trusted = false) { runBlocking { runStartupActivities() } }

    assertThat(settings.gradleJvm).isEqualTo("invalid-jdk-entry")
    assertThat(markerFile.exists()).isFalse()

    // Positive control: once trusted, startup recovery validates the same fake JDK and executes bin/java.
    runWithProjectTrust(project, trusted = true) { runBlocking { runStartupActivities() } }

    assertThat(settings.gradleJvm).isEqualTo(USE_GRADLE_LOCAL_JAVA_HOME)
    assertThat(markerFile.exists()).isTrue()
  }

  @Test
  fun trustedProjectRecoversInvalidGradleJdkConfiguration() {
    val baseDir = File(checkNotNull(project.basePath))
    GradleConfigProperties(baseDir).apply {
      javaHome = JdkUtils.createFakeJdkWithReleaseVersion(temporaryFolder.newFolder(), "21.0.2")
      save()
    }
    val settings = GradleUtils.linkGradleProject(project, baseDir, gradleJvm = "invalid-jdk-entry")

    runWithProjectTrust(project, trusted = true) { runBlocking { runStartupActivities() } }

    assertThat(settings.gradleJvm).isEqualTo(USE_GRADLE_LOCAL_JAVA_HOME)
  }

  private suspend fun runStartupActivities() {
    AndroidIdeSdksInitializationStartupActivity().execute(project)
    AndroidStudioProjectActivity().execute(project)
  }
}
