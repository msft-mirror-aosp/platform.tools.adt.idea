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
package com.android.tools.idea.gradle.project.upgrade

import com.android.ide.common.repository.AgpVersion
import com.android.tools.idea.gradle.dsl.api.ProjectBuildModel
import com.android.tools.idea.gradle.project.upgrade.AgpUpgradeComponentNecessity.IRRELEVANT_FUTURE
import com.android.tools.idea.gradle.project.upgrade.AgpUpgradeComponentNecessity.IRRELEVANT_PAST
import com.android.tools.idea.gradle.project.upgrade.AgpUpgradeComponentNecessity.MANDATORY_CODEPENDENT
import com.android.tools.idea.projectsystem.ScopeType
import com.android.tools.idea.projectsystem.SourceProviderManager
import com.android.tools.idea.projectsystem.gradle.isMainModule
import com.android.tools.idea.testing.AndroidModuleModelBuilder
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.JavaModuleModelBuilder
import com.android.tools.idea.testing.buildDefaultConfigStub
import com.android.tools.idea.testing.buildMainSourceProviderStub
import com.android.tools.idea.testing.buildScreenshotTestSourceProviderContainerStub
import com.android.tools.idea.testing.buildTestFixturesSourceProviderContainerStub
import com.android.tools.idea.util.androidFacet
import com.google.common.truth.Expect
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.writeText
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubUpdatingIndex
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.indexing.FileBasedIndex
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class RemoveRenderScriptDslRefactoringProcessorTest : UpgradeGradleFileModelTestCase() {
  @get:Rule val expect: Expect = Expect.createAndEnableStackTrace()

  private lateinit var gradlePropertiesFile: VirtualFile

  override val projectRule =
    AndroidProjectRule.withAndroidModel(
      AndroidProjectBuilder(includeRenderScriptSources = { true })
        .withMainSourceProvider { buildMainSourceProviderStub() }
        .withDefaultConfig {
          buildDefaultConfigStub()
            .copy(
              extraSourceProviders =
                listOfNotNull(
                  androidTestSourceProviderContainer,
                  unitTestSourceProviderContainer,
                  buildScreenshotTestSourceProviderContainerStub(),
                  buildTestFixturesSourceProviderContainerStub(),
                )
            )
        }
    )

  @Before
  fun setUpGradlePropertiesFile() {
    runWriteAction {
      gradlePropertiesFile = projectRule.fixture.tempDirFixture.createFile("gradle.properties")
      assertTrue(gradlePropertiesFile.isWritable)
    }
  }

  @Test
  fun testNecessities() {
    val expectedNecessitiesMap =
      mapOf(
        ("8.0.0" to "9.0.0") to IRRELEVANT_FUTURE,
        ("9.0.0" to "9.1.0") to IRRELEVANT_FUTURE,
        ("7.2.0" to "10.0.0-alpha01") to MANDATORY_CODEPENDENT,
        ("8.0.0" to "10.0.0-alpha01") to MANDATORY_CODEPENDENT,
        ("9.0.0" to "10.0.0-alpha01") to MANDATORY_CODEPENDENT,
        ("9.0.0" to "10.0.0") to MANDATORY_CODEPENDENT,
        ("10.0.0-alpha01" to "10.0.0") to IRRELEVANT_PAST,
      )
    expectedNecessitiesMap.forEach { (versions, expected) ->
      val processor =
        RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse(versions.first), AgpVersion.parse(versions.second))
      expect.that(processor.necessity()).isEqualTo(expected)
    }
  }

  @Test
  fun testNoRenderScriptDsl() {
    writeToBuildFile(TestFileName("RenderScriptDefault/NoRenderScriptDeclaration"))
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("9.0.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isFalse()
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    verifyFileContents(buildFile, TestFileName("RenderScriptDefault/NoRenderScriptDeclaration"))
  }

  @Test
  fun testRemoveAllDisabledRenderScriptDsl() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/AllRenderScriptDslDisabled"))
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("9.0.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isFalse()
    assertThat(processor.isAlwaysNoOpForProject).isFalse()
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/AllRenderScriptDslDisabledExpected"))
  }

  @Test
  fun testRemoveRenderScriptDslWhenBuildFeatureUnsetIn90EvenWithRsDirectory() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/rs")
      projectRule.fixture.tempDirFixture.createFile("src/main/rs/script.rs", "#pragma version(1)\n")
    }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("9.0.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isFalse()
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeatureExpected"))
  }

  @Test
  fun testBlockedWhenBuildFeaturesRenderScriptTrue() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptEnabledWithOptions"))
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("9.0.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isTrue()
    assertThat(processor.blockProcessorReasons()).containsExactly(RemoveRenderScriptDslRefactoringProcessor.RenderScriptUsed)
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptEnabledWithOptions"))
  }

  @Test
  fun testNotBlockedBefore100EvenWhenBuildFeaturesRenderScriptTrue() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptEnabledWithOptions"))
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("8.0.0"), AgpVersion.parse("9.0.0"))
    assertThat(processor.isEnabled).isFalse()
    assertThat(processor.isBlocked).isFalse()
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptEnabledWithOptions"))
  }

  @Test
  fun testBlockedFromPre80WithNonEmptyRenderScriptDirectoryAndUnsetBuildFeature() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/rs")
      projectRule.fixture.tempDirFixture.createFile("src/main/rs/script.rs", "#pragma version(1)\n")
    }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isTrue()
    assertThat(processor.blockProcessorReasons()).containsExactly(RemoveRenderScriptDslRefactoringProcessor.RenderScriptUsed)
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
  }

  @Test
  fun testBlockedFromPre80WithNonEmptyReleaseRenderScriptDirectory() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/release/rs")
      projectRule.fixture.tempDirFixture.createFile("src/release/rs/script.rs", "#pragma version(1)\n")
    }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isTrue()
    assertThat(processor.blockProcessorReasons()).containsExactly(RemoveRenderScriptDslRefactoringProcessor.RenderScriptUsed)
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
  }

  @Test
  fun testNotBlockedFromPre80WithNonEmptyNonCompiledTestAndFixturesRenderScriptDirectories() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    val facet = ModuleManager.getInstance(project).modules.first { it.isMainModule() }.androidFacet!!
    assertThat(SourceProviderManager.getInstance(facet).allVariantAllArtifactsSourceProviders.map { it.scopeType })
      .containsAllOf(
        ScopeType.MAIN,
        ScopeType.ANDROID_TEST,
        ScopeType.UNIT_TEST,
        ScopeType.SCREENSHOT_TEST,
        ScopeType.TEST_FIXTURES,
      )
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/test/rs")
      projectRule.fixture.tempDirFixture.createFile("src/test/rs/script.rs", "#pragma version(1)\n")
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/screenshotTest/rs")
      projectRule.fixture.tempDirFixture.createFile("src/screenshotTest/rs/script.rs", "#pragma version(1)\n")
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/testFixtures/rs")
      projectRule.fixture.tempDirFixture.createFile("src/testFixtures/rs/script.rs", "#pragma version(1)\n")
    }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isFalse()
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeatureExpected"))
  }

  @Test
  fun testBlockedFromPre80WithNonEmptyAndroidTestRenderScriptDirectory() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/androidTest/rs")
      projectRule.fixture.tempDirFixture.createFile("src/androidTest/rs/script.rs", "#pragma version(1)\n")
    }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isTrue()
    assertThat(processor.blockProcessorReasons()).containsExactly(RemoveRenderScriptDslRefactoringProcessor.RenderScriptUsed)
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
  }

  @Test
  fun testNotBlockedFromPre80WithEmptyRenderScriptDirectory() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    runWriteAction { projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/rs") }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isFalse()
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeatureExpected"))
  }

  @Test
  fun testNotBlockedFromPre80WithNonEmptyRenderScriptDirectoryWhenBuildFeatureFalse() {
    writeToBuildFile(TestFileName("RenderScriptDefault/RenderScriptFalse"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/rs")
      projectRule.fixture.tempDirFixture.createFile("src/main/rs/script.rs", "#pragma version(1)\n")
    }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isFalse()
    processor.run()
    verifyFileContents(buildFile, TestFileName("RenderScriptDefault/NoRenderScriptDeclaration"))
  }

  @Test
  fun testNotBlockedFromPre80WithNonEmptyRenderScriptDirectoryWhenGradlePropertyFalse() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/rs")
      projectRule.fixture.tempDirFixture.createFile("src/main/rs/script.rs", "#pragma version(1)\n")
      gradlePropertiesFile.writeText("android.defaults.buildfeatures.renderscript=FaLsE")
    }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isFalse()
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeatureExpected"))
  }

  @Test
  fun testBlockedFrom80WhenGradlePropertyTrueAndNonEmptyRenderScriptDirectory() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/rs")
      projectRule.fixture.tempDirFixture.createFile("src/main/rs/script.rs", "#pragma version(1)\n")
      gradlePropertiesFile.writeText("android.defaults.buildfeatures.renderscript=TrUe")
    }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("8.0.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isTrue()
    assertThat(processor.blockProcessorReasons()).containsExactly(RemoveRenderScriptDslRefactoringProcessor.RenderScriptUsed)
    processor.run()
    verifyFileContents(buildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
  }

  @Test
  fun testBlockStateRefreshedAcrossReparseAndFindUsages() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptEnabledWithOptions"))
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("8.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isTrue()

    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/AllRenderScriptDslDisabled"))
    PsiDocumentManager.getInstance(project).commitAllDocuments()
    processor.findUsages()
    assertThat(processor.isBlocked).isFalse()

    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptEnabledWithOptions"))
    PsiDocumentManager.getInstance(project).commitAllDocuments()
    processor.findUsages()
    assertThat(processor.isBlocked).isTrue()
  }

  @Test
  fun testParentProcessorBlockStateRefreshedOnRerunAfterSourceRemoval() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    val rsFile = runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/rs")
      projectRule.fixture.tempDirFixture.createFile("src/main/rs/script.rs", "#pragma version(1)\n")
    }
    val parentProcessor = AgpUpgradeRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    parentProcessor.componentRefactoringProcessors.forEach { it.isEnabled = it is RemoveRenderScriptDslRefactoringProcessor }
    parentProcessor.ensureParsedModels()
    assertThat(parentProcessor.blockProcessorExecution()).isTrue()

    runWriteAction { rsFile.delete(this) }
    parentProcessor.doFindUsages()
    assertThat(parentProcessor.blockProcessorExecution()).isFalse()
  }

  @Test
  fun testLazyIsBlockedWhenGradlePropertiesNotYetIndexedAfterContentRootAdded() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    val module = projectRule.module
    val projectDir = project.guessProjectDir()!!
    ModuleRootModificationUtil.updateModel(module) { model ->
      model.contentEntries.forEach { model.removeContentEntry(it) }
    }
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/rs")
      projectRule.fixture.tempDirFixture.createFile("src/main/rs/script.rs", "#pragma version(1)\n")
      gradlePropertiesFile.writeText("android.defaults.buildfeatures.renderscript=true")
    }
    FileBasedIndex.getInstance().ensureUpToDate(StubUpdatingIndex.INDEX_ID, project, GlobalSearchScope.allScope(project))
    PsiTestUtil.addContentRoot(module, projectDir)

    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("8.0.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isTrue()
  }

  @Test
  fun testBlockedFromPre80WhenReleaseRenderScriptDirectoryCreatedOnDiskWithoutVfsRefresh() {
    writeToBuildFile(TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
    val srcDir = runWriteAction { projectRule.fixture.tempDirFixture.findOrCreateDir("src") }
    project.guessProjectDir()!!.children
    srcDir.children

    val releaseRsDir = Path.of(project.basePath!!, "src", "release", "rs")
    Files.createDirectories(releaseRsDir)
    Files.writeString(releaseRsDir.resolve("script.rs"), "#pragma version(1)\n")
    assertThat(VirtualFileManager.getInstance().findFileByUrl(VfsUtilCore.pathToUrl(releaseRsDir.toString()))).isNull()

    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isTrue()
    assertThat(processor.blockProcessorReasons()).containsExactly(RemoveRenderScriptDslRefactoringProcessor.RenderScriptUsed)
  }
}

@RunsInEdt
class RemoveRenderScriptDslRootlessProjectTest : UpgradeGradleFileModelTestCase() {
  private lateinit var gradlePropertiesFile: VirtualFile
  private lateinit var appBuildFile: VirtualFile

  override val projectRule =
    AndroidProjectRule.withAndroidModels(
      JavaModuleModelBuilder.rootModuleBuilder,
      AndroidModuleModelBuilder(
        gradlePath = ":app",
        selectedBuildVariant = "debug",
        projectBuilder =
          AndroidProjectBuilder(includeRenderScriptSources = { true }).withMainSourceProvider { buildMainSourceProviderStub() },
      ),
    )

  @Before
  fun setUpRootlessProject() {
    val testFile = TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature").toFile(testDataPath, testDataExtension!!)
    assertTrue(testFile.exists())
    val virtualTestFile = VfsUtil.findFileByIoFile(testFile, true)!!
    runWriteAction {
      buildFile.delete(this)
      VfsUtil.saveText(settingsFile, "include(\":app\")\n")
      gradlePropertiesFile = projectRule.fixture.tempDirFixture.createFile("gradle.properties")
      appBuildFile = projectRule.fixture.tempDirFixture.createFile("app/$buildFileName", VfsUtilCore.loadText(virtualTestFile))
      projectRule.fixture.tempDirFixture.findOrCreateDir("app/src/main/rs")
      projectRule.fixture.tempDirFixture.createFile("app/src/main/rs/script.rs", "#pragma version(1)\n")
    }
    assertThat(ProjectBuildModel.get(project).projectBuildModel).isNull()
  }

  @Test
  fun testRootlessProjectPre80WithGradlePropertyFalseNotBlocked() {
    runWriteAction { gradlePropertiesFile.writeText("android.defaults.buildfeatures.renderscript=FaLsE") }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("7.2.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isFalse()
    processor.run()
    verifyFileContents(appBuildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeatureExpected"))
  }

  @Test
  fun testRootlessProject80WithGradlePropertyTrueBlocked() {
    runWriteAction { gradlePropertiesFile.writeText("android.defaults.buildfeatures.renderscript=TrUe") }
    val processor = RemoveRenderScriptDslRefactoringProcessor(project, AgpVersion.parse("8.0.0"), AgpVersion.parse("10.0.0-alpha01"))
    assertThat(processor.isBlocked).isTrue()
    assertThat(processor.blockProcessorReasons()).containsExactly(RemoveRenderScriptDslRefactoringProcessor.RenderScriptUsed)
    processor.run()
    verifyFileContents(appBuildFile, TestFileName("RemoveRenderScriptDsl/RenderScriptDslUnsetBuildFeature"))
  }
}
