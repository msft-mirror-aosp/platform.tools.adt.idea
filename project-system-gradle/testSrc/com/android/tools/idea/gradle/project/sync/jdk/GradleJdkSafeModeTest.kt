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
package com.android.tools.idea.gradle.project.sync.jdk

import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.gradle.project.AndroidStudioGradleInstallationManager
import com.android.tools.idea.gradle.project.sync.jdk.exceptions.InvalidGradleLocalJavaHomeException
import com.android.tools.idea.gradle.project.sync.jdk.exceptions.InvalidTableEntryJdkException
import com.android.tools.idea.gradle.project.sync.utils.GradleUtils
import com.android.tools.idea.gradle.util.GradleConfigProperties
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.JdkUtils
import com.android.tools.idea.testing.TestMessagesDialog
import com.android.tools.idea.testing.runWithProjectTrust
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.util.lang.JavaVersion
import java.io.File
import kotlinx.coroutines.runBlocking
import org.jetbrains.plugins.gradle.util.USE_GRADLE_LOCAL_JAVA_HOME
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GradleJdkSafeModeTest {

  @get:Rule val projectRule = AndroidProjectRule.onDisk().initAndroid(false)

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val project: Project
    get() = projectRule.project

  @Before
  fun setUp() {
    StudioFlags.EXECUTE_GRADLE_JVM_COMPATIBILITY_CHECK.override(true)
    TestDialogManager.setTestDialog(TestMessagesDialog(-1))
  }

  @After
  fun tearDown() {
    ApplicationManager.getApplication().invokeAndWait {}
    StudioFlags.EXECUTE_GRADLE_JVM_COMPATIBILITY_CHECK.clearOverride()
    TestDialogManager.setTestDialog(TestDialog.DEFAULT)
  }

  @Test
  fun installationManagerDoesNotResolveGradleJvmForUntrustedProject() {
    val projectRoot = createGradleProjectWithWrapper("8.10")
    val fakeJdk = JdkUtils.createFakeJdkWithReleaseVersion(temporaryFolder.newFolder(), "21.0.2")
    GradleConfigProperties(projectRoot).apply {
      javaHome = fakeJdk
      save()
    }
    val settings = GradleUtils.linkGradleProject(project, projectRoot, USE_GRADLE_LOCAL_JAVA_HOME)
    val installationManager = AndroidStudioGradleInstallationManager.instance

    runWithProjectTrust(project, trusted = false) {
      runBlocking {
        assertThat(installationManager.resolveGradleJvmPath(project, settings.externalProjectPath)).isNull()
        assertThat(installationManager.resolveGradleJvmVersion(project, settings)).isNull()
      }
    }

    runWithProjectTrust(project, trusted = true) {
      runBlocking {
        val trustedPath = installationManager.resolveGradleJvmPath(project, settings.externalProjectPath)
        assertThat(trustedPath?.let { File(it).canonicalFile }).isEqualTo(fakeJdk.canonicalFile)
        assertThat(installationManager.resolveGradleJvmVersion(project, settings)).isEqualTo(JavaVersion.compose(21))
      }
    }
  }

  @Test
  fun installationManagerDoesNotResolveDaemonJvmCriteriaVersionForUntrustedProject() {
    val projectRoot = createGradleProjectWithWrapper("8.10")
    File(projectRoot, "gradle/gradle-daemon-jvm.properties").apply {
      parentFile.mkdirs()
      writeText("toolchainVersion=21\n")
    }
    val settings = GradleUtils.linkGradleProject(project, projectRoot, USE_GRADLE_LOCAL_JAVA_HOME)
    val installationManager = AndroidStudioGradleInstallationManager.instance

    runWithProjectTrust(project, trusted = false) {
      assertThat(runBlocking { installationManager.resolveGradleJvmVersion(project, settings) }).isNull()
    }

    runWithProjectTrust(project, trusted = true) {
      assertThat(runBlocking { installationManager.resolveGradleJvmVersion(project, settings) }).isEqualTo(JavaVersion.compose(21))
    }
  }

  @Test
  fun compatibilityCheckerSkipsUntrustedProjectAndDetectsIncompatibleTrustedProject() {
    // Java 21 requires at least Gradle 8.5, so this configuration is incompatible.
    val projectRoot = createGradleProjectWithWrapper("7.5")
    GradleConfigProperties(projectRoot).apply {
      javaHome = JdkUtils.createFakeJdkWithReleaseVersion(temporaryFolder.newFolder(), "21.0.2")
      save()
    }
    GradleUtils.linkGradleProject(project, projectRoot, USE_GRADLE_LOCAL_JAVA_HOME)

    runWithProjectTrust(project, trusted = false) { assertThat(isProjectUsingIncompatibleGradleJvm()).isFalse() }

    runWithProjectTrust(project, trusted = true) { assertThat(isProjectUsingIncompatibleGradleJvm()).isTrue() }
  }

  @Test
  fun compatibilityCheckerDoesNotExecuteJavaBinaryInUntrustedProject() {
    assumeFalse(SystemInfo.isWindows)
    val projectRoot = createGradleProjectWithWrapper("8.10")
    val markerFile = File(temporaryFolder.root, "java_executed_compat.marker")
    GradleConfigProperties(projectRoot).apply {
      javaHome = JdkUtils.createFakeJdkWithExecutableJavaPayload(temporaryFolder.newFolder(), markerFile, javaVersion = "11.0.20")
      save()
    }
    GradleUtils.linkGradleProject(project, projectRoot, USE_GRADLE_LOCAL_JAVA_HOME)

    runWithProjectTrust(project, trusted = false) { assertThat(isProjectUsingIncompatibleGradleJvm()).isFalse() }
    assertThat(markerFile.exists()).isFalse()

    // Positive control: once trusted, probing the same fake JDK executes bin/java and creates the marker file.
    runWithProjectTrust(project, trusted = true) { assertThat(isProjectUsingIncompatibleGradleJvm()).isFalse() }
    assertThat(markerFile.exists()).isTrue()
  }

  @Test
  fun validationManagerSkipsUntrustedProjectAndValidatesTrustedProject() {
    val projectRoot = createGradleProjectWithWrapper("8.10")
    GradleConfigProperties(projectRoot).apply {
      javaHome = File(temporaryFolder.root, "nonexistent-jdk")
      save()
    }
    val settings = GradleUtils.linkGradleProject(project, projectRoot, USE_GRADLE_LOCAL_JAVA_HOME)
    val validationManager = GradleJdkValidationManager.getInstance(project)

    runWithProjectTrust(project, trusted = false) {
      assertThat(runBlocking { validationManager.validateProjectGradleJvmPath(project, settings) }).isNull()
    }

    runWithProjectTrust(project, trusted = true) {
      val trustedException = runBlocking { validationManager.validateProjectGradleJvmPath(project, settings) }
      assertThat(trustedException).isInstanceOf(InvalidGradleLocalJavaHomeException::class.java)
    }
  }

  @Test
  fun gradleJdkExceptionRecoverSkipsUntrustedProjectAndRecoversTrustedProject() {
    val projectRoot = createGradleProjectWithWrapper("8.10")
    GradleConfigProperties(projectRoot).apply {
      javaHome = JdkUtils.createFakeJdkWithReleaseVersion(temporaryFolder.newFolder(), "21.0.2")
      save()
    }
    val settings = GradleUtils.linkGradleProject(project, projectRoot, "invalid-jdk-entry")
    val rootPath = settings.externalProjectPath

    runWithProjectTrust(project, trusted = false) {
      runWriteActionAndWait { InvalidTableEntryJdkException(project, rootPath, "invalid-jdk-entry").recover() }
    }
    assertThat(settings.gradleJvm).isEqualTo("invalid-jdk-entry")

    runWithProjectTrust(project, trusted = true) {
      runWriteActionAndWait { InvalidTableEntryJdkException(project, rootPath, "invalid-jdk-entry").recover() }
    }
    assertThat(settings.gradleJvm).isEqualTo(USE_GRADLE_LOCAL_JAVA_HOME)
  }

  private fun isProjectUsingIncompatibleGradleJvm(): Boolean = runBlocking {
    GradleJvmCompatibilityChecker().checkIncompatibleGradleJvmForProject(project)
  }

  private fun createGradleProjectWithWrapper(gradleVersion: String): File {
    val root = temporaryFolder.newFolder()
    File(root, "settings.gradle").writeText("rootProject.name = 'test'")
    val wrapperProps = File(root, "gradle/wrapper/gradle-wrapper.properties")
    wrapperProps.parentFile.mkdirs()
    wrapperProps.writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-$gradleVersion-bin.zip\n")
    return root
  }
}
