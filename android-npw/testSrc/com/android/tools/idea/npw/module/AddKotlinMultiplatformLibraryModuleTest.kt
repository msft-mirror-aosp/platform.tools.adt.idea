/*
 * Copyright (C) 2024 The Android Open Source Project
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
package com.android.tools.idea.npw.module

import com.android.ide.common.repository.AgpVersion
import com.android.testutils.TestUtils.KOTLIN_VERSION_FOR_TESTS
import com.android.tools.idea.npw.NewProjectWizardTestUtils.getAgpVersion
import com.android.tools.idea.npw.model.AgpVersionSelector
import com.android.tools.idea.npw.model.ProjectSyncInvoker
import com.android.tools.idea.npw.multiplatform.NewKotlinMultiplatformLibraryModuleModel
import com.android.tools.idea.testing.AndroidGradleProjectRule
import com.android.tools.idea.testing.BuildEnvironment
import com.android.tools.idea.testing.TestProjectPaths
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.project.Project
import java.io.File
import org.junit.Assert
import org.junit.Rule
import org.junit.Test

class AddKotlinMultiplatformLibraryModuleTest {

  companion object {

    private fun extractRepositoriesBlock(buildGradleText: String): String {
      val start = buildGradleText.indexOf("repositories {")
      require(start >= 0) { "repositories block not found in:\n$buildGradleText" }
      var depth = 0
      var end = start
      for (i in start until buildGradleText.length) {
        when (buildGradleText[i]) {
          '{' -> depth++
          '}' -> {
            depth--
            if (depth == 0) {
              end = i + 1
              break
            }
          }
        }
      }
      return buildGradleText.substring(start, end)
    }

    private fun addNewKotlinMultiplatformLibraryModule(
      projectRule: AndroidGradleProjectRule,
      preLoad: ((File) -> Unit)? = null,
      verifyFiles: ((File) -> Unit)? = null,
    ) {
      projectRule.load(TestProjectPaths.ANDROIDX_WITH_LIB_MODULE, agpVersion = getAgpVersion(), preLoad = preLoad)

      val project = projectRule.project
      val model =
        NewKotlinMultiplatformLibraryModuleModel(project = project, moduleParent = ":", projectSyncInvoker = emptyProjectSyncInvoker)
          .apply {
            packageName.set("com.example.shared")
            agpVersionSelector.set(AgpVersionSelector.FixedVersion(AgpVersion(8, 1, 0)))
          }

      model.handleFinished() // Generate module files

      verifyFiles?.invoke(File(project.basePath!!))

      projectRule.invokeTasks("compileAndroidMain").run {
        buildError?.printStackTrace()
        Assert.assertTrue("androidMain didn't compile correctly", isBuildSuccessful)
      }

      projectRule.invokeTasks("testAndroidHostTest").run {
        buildError?.printStackTrace()
        Assert.assertTrue("androidHostTest didn't compile or run correctly", isBuildSuccessful)
      }

      projectRule.invokeTasks("packageAndroidDeviceTest").run {
        buildError?.printStackTrace()
        Assert.assertTrue("androidDeviceTest didn't package correctly", isBuildSuccessful)
      }
    }

    // Ignore project sync (to speed up test), if later we are going to perform a gradle build
    // anyway.
    private val emptyProjectSyncInvoker =
      object : ProjectSyncInvoker {
        override fun syncProject(project: Project) {}
      }
  }

  @get:Rule val projectRule = AndroidGradleProjectRule(agpVersionSoftwareEnvironment = getAgpVersion())

  @Test
  fun addNewKotlinMultiplatformLibraryModuleTest() {
    addNewKotlinMultiplatformLibraryModule(projectRule)
  }

  @Test
  fun addNewKotlinMultiplatformLibraryModuleWithBuildscriptClasspathAndVersionCatalog() {
    addNewKotlinMultiplatformLibraryModule(
      projectRule,
      preLoad = { projectRoot ->
        val buildGradle = projectRoot.resolve("build.gradle")
        val text = buildGradle.readText()
        val repos = extractRepositoriesBlock(text)
        buildGradle.writeText(
          text.replace(
            "dependencies {",
            "dependencies {\n        classpath 'org.jetbrains.kotlin:kotlin-gradle-plugin:$KOTLIN_VERSION_FOR_TESTS'",
          )
        )
        val settingsGradle = projectRoot.resolve("settings.gradle")
        settingsGradle.writeText("pluginManagement {\n  $repos\n}\n" + settingsGradle.readText())
        val catalog = projectRoot.resolve("gradle/libs.versions.toml")
        catalog.parentFile.mkdirs()
        catalog.writeText("[versions]\n[libraries]\n")
      },
      verifyFiles = { projectRoot ->
        val sharedBuild = projectRoot.resolve("shared/build.gradle.kts").readText()
        assertThat(sharedBuild)
          .contains(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                id("com.android.kotlin.multiplatform.library")
                id("com.android.lint")
            }
            """
              .trimIndent()
          )
        val catalog = projectRoot.resolve("gradle/libs.versions.toml").readText()
        assertThat(catalog).doesNotContain("[plugins]")
        assertThat(catalog).doesNotContain("kotlin-gradle-plugin")
      },
    )
  }

  @Test
  fun addNewKotlinMultiplatformLibraryModuleWithRootPluginsIdAndVersionCatalog() {
    val agpVersion = BuildEnvironment.getInstance().gradlePluginVersion
    addNewKotlinMultiplatformLibraryModule(
      projectRule,
      preLoad = { projectRoot ->
        val buildGradle = projectRoot.resolve("build.gradle")
        val repos = extractRepositoriesBlock(buildGradle.readText())
        buildGradle.writeText(
          """
          plugins {
              id 'com.android.application' version '$agpVersion' apply false
              id 'com.android.library' version '$agpVersion' apply false
              id 'org.jetbrains.kotlin.multiplatform' version '$KOTLIN_VERSION_FOR_TESTS' apply false
              id 'com.android.kotlin.multiplatform.library' version '$agpVersion' apply false
              id 'com.android.lint' version '$agpVersion' apply false
          }

          allprojects {
              $repos
          }
          """
            .trimIndent()
        )
        val settingsGradle = projectRoot.resolve("settings.gradle")
        settingsGradle.writeText("pluginManagement {\n  $repos\n}\n" + settingsGradle.readText())
        val catalog = projectRoot.resolve("gradle/libs.versions.toml")
        catalog.parentFile.mkdirs()
        catalog.writeText("[versions]\n[libraries]\n")
      },
      verifyFiles = { projectRoot ->
        val sharedBuild = projectRoot.resolve("shared/build.gradle.kts").readText()
        assertThat(sharedBuild)
          .contains(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                id("com.android.kotlin.multiplatform.library")
                id("com.android.lint")
            }
            """
              .trimIndent()
          )
        val catalog = projectRoot.resolve("gradle/libs.versions.toml").readText()
        assertThat(catalog).doesNotContain("[plugins]")
      },
    )
  }

  @Test
  fun addNewKotlinMultiplatformLibraryModuleWithVersionCatalogAliases() {
    val agpVersion = BuildEnvironment.getInstance().gradlePluginVersion
    addNewKotlinMultiplatformLibraryModule(
      projectRule,
      preLoad = { projectRoot ->
        val buildGradle = projectRoot.resolve("build.gradle")
        val repos = extractRepositoriesBlock(buildGradle.readText())
        buildGradle.writeText(
          """
          plugins {
              alias(libs.plugins.android.application) apply false
              alias(libs.plugins.android.library) apply false
              alias(libs.plugins.kotlin.android) apply false
          }

          allprojects {
              $repos
          }
          """
            .trimIndent()
        )
        val settingsGradle = projectRoot.resolve("settings.gradle")
        settingsGradle.writeText("pluginManagement {\n  $repos\n}\n" + settingsGradle.readText())
        val catalog = projectRoot.resolve("gradle/libs.versions.toml")
        catalog.parentFile.mkdirs()
        catalog.writeText(
          """
          [versions]
          agp = "$agpVersion"
          kotlin = "$KOTLIN_VERSION_FOR_TESTS"

          [plugins]
          android-application = { id = "com.android.application", version.ref = "agp" }
          android-library = { id = "com.android.library", version.ref = "agp" }
          kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }
          """
            .trimIndent()
        )
      },
      verifyFiles = { projectRoot ->
        val sharedBuild = projectRoot.resolve("shared/build.gradle.kts").readText()
        assertThat(sharedBuild)
          .contains(
            """
            plugins {
                alias(libs.plugins.kotlin.multiplatform)
                alias(libs.plugins.android.kotlin.multiplatform.library)
                alias(libs.plugins.android.lint)
            }
            """
              .trimIndent()
          )
      },
    )
  }
}
