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
package com.android.tools.idea.gradle.project.sync.runsIndexingWithGradlePhasedSync

import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.gradle.project.sync.runsIndexingWithGradlePhasedSync.AndroidConsistencyIssues.maybeFilterToPhasedSyncModules
import com.android.tools.idea.gradle.project.sync.snapshots.TestProject
import com.android.tools.idea.gradle.project.sync.snapshots.TestProjectDefinition.Companion.prepareTestProject
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.IntegrationTestEnvironmentRule
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.externalSystem.ExternalSystemModulePropertyManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore.pathToUrl
import com.intellij.util.application
import java.io.File
import org.jetbrains.plugins.gradle.service.project.ProjectResolverContext
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncListener
import org.junit.Rule
import org.junit.Test

/**
 * Regression test for b/590985080 ensuring holder module content roots are preserved regardless of the number or location of excluded
 * directories reported by [org.gradle.tooling.model.idea.IdeaModule].
 */
@Suppress("UnstableApiUsage")
class PhasedSyncHolderModuleExcludeDirsTest : PhasedSyncSnapshotTestBase(checkObjectIdentity = true) {
  @get:Rule val projectRule: IntegrationTestEnvironmentRule = AndroidProjectRule.withIntegrationTestEnvironment()

  private data class HolderModuleRoots(
    val contentRootUrls: List<String>,
    val excludeRootUrls: List<String>,
    val siblingDirInContent: Boolean,
  )

  private fun assertHolderModuleRoots(excludeDirsGroovy: String?, expectedExcludedRelativePaths: List<String>) {
    if (!StudioFlags.PHASED_SYNC_ENABLED.get()) return
    setupPhasedSyncIntermediateStateCollector(projectRule.testRootDisposable)

    val testProject = TestProject.SIMPLE_APPLICATION
    val preparedProject = projectRule.prepareTestProject(testProject)
    val appDir = preparedProject.root.resolve("app")
    val siblingDir = appDir.resolve("custom").apply { mkdirs() }
    if (excludeDirsGroovy != null) {
      appDir
        .resolve("build.gradle")
        .appendText(
          """

          apply plugin: 'idea'
          idea {
              module {
                  excludeDirs = $excludeDirsGroovy
              }
          }
          """
            .trimIndent()
        )
    }

    var intermediateRoots: HolderModuleRoots? = null
    application.messageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        GradleSyncListener.TOPIC,
        object : GradleSyncListener {
          override fun onModelFetchCompleted(context: ProjectResolverContext) {
            intermediateRoots = captureHolderModuleRoots(context.project, appDir, siblingDir)
          }
        },
      )

    preparedProject.open({ it.copy(expectedSyncIssues = testProject.expectedSyncIssues) }) { project: Project ->
      val expectedContentRootUrl = pathToUrl(appDir.path)
      val expectedExcludeUrls = expectedExcludedRelativePaths.map { pathToUrl(appDir.resolve(it).path) }

      val phasedRoots = checkNotNull(intermediateRoots) { "Expected intermediate phased sync state to be captured" }
      assertThat(phasedRoots.contentRootUrls).containsExactly(expectedContentRootUrl)
      assertThat(phasedRoots.excludeRootUrls).containsExactlyElementsIn(expectedExcludeUrls)
      // InitialImportExcludeDirectoryPolicy excludes top-level directories under the Gradle root until at least one module has an
      // exclude root; when :app has no excludes, no module has exclude roots until data services populate the non-Android root module.
      if (expectedExcludedRelativePaths.isNotEmpty()) {
        assertWithMessage("Sibling directory under :app should remain inside holder module content root during phased sync")
          .that(phasedRoots.siblingDirInContent)
          .isTrue()
      }
      assertWithMessage("Sibling directory under :app should remain inside holder module content root after sync")
        .that(captureHolderModuleRoots(project, appDir, siblingDir).siblingDirInContent)
        .isTrue()

      val fullSync = project.dumpModules(knownAndroidPaths, checkObjectIdentity = true)
      assertWithMessage("Comparing intermediate phased sync project structure to full state")
        .that(intermediateDump.filterOutKnownConsistencyIssues(testProject).maybeFilterToPhasedSyncModules(testProject).projectStructure())
        .isEqualTo(fullSync.filterOutKnownConsistencyIssues(testProject).filterToPhasedSyncModules().projectStructure())
    }
  }

  private fun captureHolderModuleRoots(project: Project, appDir: File, siblingDir: File): HolderModuleRoots {
    val siblingVf = checkNotNull(VfsUtil.findFileByIoFile(siblingDir, true))
    return runReadAction {
      val modules = ModuleManager.getInstance(project).modules
      val appModule =
        checkNotNull(
          modules.singleOrNull { module ->
            val props = ExternalSystemModulePropertyManager.getInstance(module)
            props.getLinkedProjectPath() == appDir.path && props.getExternalModuleType() == null
          }
        ) {
          "Expected :app holder module for ${appDir.path}, found: ${modules.map { it.name }}"
        }
      val rootManager = ModuleRootManager.getInstance(appModule)
      HolderModuleRoots(
        contentRootUrls = rootManager.contentRootUrls.toList(),
        excludeRootUrls = rootManager.excludeRootUrls.toList(),
        siblingDirInContent = rootManager.fileIndex.isInContent(siblingVf),
      )
    }
  }

  @Test
  fun testZeroExcludeDirectories() {
    assertHolderModuleRoots(excludeDirsGroovy = "[]", expectedExcludedRelativePaths = emptyList())
  }

  @Test
  fun testSingleExcludeDirectory() {
    assertHolderModuleRoots(excludeDirsGroovy = "[file('build')]", expectedExcludedRelativePaths = listOf("build"))
  }

  @Test
  fun testMultipleExcludeDirectories() {
    assertHolderModuleRoots(excludeDirsGroovy = null, expectedExcludedRelativePaths = listOf(".gradle", "build"))
  }

  @Test
  fun testExcludeDirectoryOutsideModuleDir() {
    assertHolderModuleRoots(
      excludeDirsGroovy = "[file('.gradle'), file('../external-out/app')]",
      expectedExcludedRelativePaths = listOf(".gradle"),
    )
  }
}
