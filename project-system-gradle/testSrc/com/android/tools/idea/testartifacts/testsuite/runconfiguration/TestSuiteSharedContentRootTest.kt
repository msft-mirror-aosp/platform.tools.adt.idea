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
package com.android.tools.idea.testartifacts.testsuite.runconfiguration

import com.android.flags.junit.FlagRule
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.model.impl.IdeJUnitEngineInfoImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteComponentCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteImpl
import com.android.tools.idea.projectsystem.gradle.getTestSuiteSourceSetName
import com.android.tools.idea.testartifacts.testsuite.TestSuiteTestUtils.createAssetsTestSuiteSource
import com.android.tools.idea.testing.AndroidModuleModelBuilder
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.JavaModuleModelBuilder
import com.android.tools.idea.testing.createMainSourceProviderForDefaultTestProjectStructure
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import java.io.File
import org.junit.Rule
import org.junit.Test

/**
 * Verifies that [ModuleUtilCore.findModulesForFile] returns all test suite modules when multiple test suites share the same content root
 * directory (see b/463296165).
 */
@RunsInEdt
class TestSuiteSharedContentRootTest {

  private val projectRule =
    AndroidProjectRule.withAndroidModels(
        JavaModuleModelBuilder.rootModuleBuilder,
        AndroidModuleModelBuilder(
          gradlePath = ":app",
          selectedBuildVariant = "debug",
          projectBuilder =
            AndroidProjectBuilder(
              projectType = { IdeAndroidProjectType.PROJECT_TYPE_APP },
              namespace = { "com.example.app" },
              mainSourceProvider = { createMainSourceProviderForDefaultTestProjectStructure() },
              testSuites = {
                listOf(
                  createAssetsTestSuite(name = "firstSharedTestSuite", sourceSetPath = moduleBasePath.resolve("src/sharedTestSuite")),
                  createAssetsTestSuite(name = "secondSharedTestSuite", sourceSetPath = moduleBasePath.resolve("src/sharedTestSuite")),
                  createAssetsTestSuite(name = "dedicatedTestSuite", sourceSetPath = moduleBasePath.resolve("src/dedicatedTestSuite")),
                )
              },
              testSuiteComponentsStub = { variant ->
                when (variant) {
                  "debug" ->
                    listOf(
                      IdeTestSuiteComponentCoreImpl(suiteName = "firstSharedTestSuite", targets = emptyList()),
                      IdeTestSuiteComponentCoreImpl(suiteName = "secondSharedTestSuite", targets = emptyList()),
                      IdeTestSuiteComponentCoreImpl(suiteName = "dedicatedTestSuite", targets = emptyList()),
                    )
                  else -> emptyList()
                }
              },
            ),
        ),
      )
      .onEdt()

  // Apply FlagRule outside projectRule so AGP_TEST_SUITES_ENABLED is active when test suite modules are created during setUp.
  @get:Rule val ruleChain = RuleChain(FlagRule(StudioFlags.AGP_TEST_SUITES_ENABLED, true), projectRule)

  @Test
  fun findModulesForFile_returnsAllModules_whenTestSuitesShareContentRoot() {
    val testFile = projectRule.fixture.addFileToProject("app/src/sharedTestSuite/assets/test.xml", "")

    val modules = ModuleUtilCore.findModulesForFile(testFile.virtualFile, projectRule.project)

    assertThat(modules.map { it.getTestSuiteSourceSetName() }).containsExactly("firstSharedTestSuite", "secondSharedTestSuite")
  }

  @Test
  fun findModulesForFile_returnsAllModules_forSharedContentRootDirectory() {
    projectRule.fixture.addFileToProject("app/src/sharedTestSuite/assets/test.xml", "")
    val sharedContentRoot = checkNotNull(projectRule.fixture.findFileInTempDir("app/src/sharedTestSuite"))

    val modules = ModuleUtilCore.findModulesForFile(sharedContentRoot, projectRule.project)

    assertThat(modules.map { it.getTestSuiteSourceSetName() }).containsExactly("firstSharedTestSuite", "secondSharedTestSuite")
  }

  @Test
  fun findModulesForFile_returnsSingleModule_whenTestSuiteHasDedicatedContentRoot() {
    val dedicatedFile = projectRule.fixture.addFileToProject("app/src/dedicatedTestSuite/assets/other.xml", "")

    val modules = ModuleUtilCore.findModulesForFile(dedicatedFile.virtualFile, projectRule.project)

    assertThat(modules.map { it.getTestSuiteSourceSetName() }).containsExactly("dedicatedTestSuite")
  }

  private fun createAssetsTestSuite(name: String, sourceSetPath: File) =
    IdeTestSuiteImpl(
      name = name,
      // Pass distinct source set names explicitly (defaulting to sourceSetPath.name would collapse both suites into one module).
      sources = listOf(createAssetsTestSuiteSource(testSuitePath = sourceSetPath, name = name)),
      junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf("engine1")),
      targetedVariants = listOf("debug"),
    )
}
