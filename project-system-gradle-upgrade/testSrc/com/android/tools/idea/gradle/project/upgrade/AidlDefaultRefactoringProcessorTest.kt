/*
 * Copyright (C) 2022 The Android Open Source Project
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
import com.android.tools.idea.projectsystem.ScopeType
import com.android.tools.idea.projectsystem.SourceProviderManager
import com.android.tools.idea.projectsystem.gradle.isMainModule
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.buildDefaultConfigStub
import com.android.tools.idea.testing.buildMainSourceProviderStub
import com.android.tools.idea.testing.buildScreenshotTestSourceProviderContainerStub
import com.android.tools.idea.testing.buildTestFixturesSourceProviderContainerStub
import com.android.tools.idea.util.androidFacet
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.writeText
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.RunsInEdt
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.kotlin.idea.util.application.runWriteAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@RunsInEdt
class AidlDefaultRefactoringProcessorTest : UpgradeGradleFileModelTestCase() {
  private lateinit var gradlePropertiesFile: VirtualFile

  @Before
  fun setUpGradlePropertiesFile() {
    com.intellij.openapi.application.runWriteAction {
      gradlePropertiesFile = projectRule.fixture.tempDirFixture.createFile("gradle.properties")
      assertTrue(gradlePropertiesFile.isWritable)
    }
  }

  override val projectRule =
    AndroidProjectRule.withAndroidModel(
      AndroidProjectBuilder(includeAidlSources = { true })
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

  @Test
  fun testReadMoreUrl() {
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    assertEquals("https://developer.android.com/r/tools/upgrade-assistant/aidl-default", processor.getReadMoreUrl())
  }

  @Test
  fun testNoAidlDirectory() {
    writeToBuildFile(TestFileName("AidlDefault/NoAidlDeclaration"))
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/NoAidlDeclaration"))
  }

  @Test
  fun testEmptyAidlDirectory() {
    writeToBuildFile(TestFileName("AidlDefault/NoAidlDeclaration"))
    runWriteAction { projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/aidl") }
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/NoAidlDeclaration"))
    assertThat(gradlePropertiesFile.load()).doesNotContain("android.defaults.buildfeatures.aidl")
  }

  @Test
  fun testNonEmptyAidlDirectory() {
    writeToBuildFile(TestFileName("AidlDefault/NoAidlDeclaration"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/main/aidl/foo.aidl", "foo\n")
    }
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/AidlDeclarationAdded"))
    assertThat(gradlePropertiesFile.load()).doesNotContain("android.defaults.buildfeatures.aidl")
  }

  @Test
  fun testNonEmptyReleaseAidlDirectory() {
    writeToBuildFile(TestFileName("AidlDefault/NoAidlDeclaration"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/release/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/release/aidl/foo.aidl", "foo\n")
    }
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/AidlDeclarationAdded"))
    assertThat(gradlePropertiesFile.load()).doesNotContain("android.defaults.buildfeatures.aidl")
  }

  @Test
  fun testNonEmptyNonCompiledTestAndFixturesAidlDirectoriesIgnored() {
    writeToBuildFile(TestFileName("AidlDefault/NoAidlDeclaration"))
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
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/test/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/test/aidl/foo.aidl", "foo\n")
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/screenshotTest/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/screenshotTest/aidl/foo.aidl", "foo\n")
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/testFixtures/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/testFixtures/aidl/foo.aidl", "foo\n")
    }
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/NoAidlDeclaration"))
    assertThat(gradlePropertiesFile.load()).doesNotContain("android.defaults.buildfeatures.aidl")
  }

  @Test
  fun testNonEmptyAndroidTestAidlDirectory() {
    writeToBuildFile(TestFileName("AidlDefault/NoAidlDeclaration"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/androidTest/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/androidTest/aidl/foo.aidl", "foo\n")
    }
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/AidlDeclarationAdded"))
    assertThat(gradlePropertiesFile.load()).doesNotContain("android.defaults.buildfeatures.aidl")
  }

  @Test
  fun testNonEmptyReleaseAidlDirectoryCreatedOnDiskWithoutVfsRefresh() {
    writeToBuildFile(TestFileName("AidlDefault/NoAidlDeclaration"))
    val srcDir = runWriteAction { projectRule.fixture.tempDirFixture.findOrCreateDir("src") }
    // Populate cached VFS children on project root and src/ before creating inactive variant files on disk.
    project.guessProjectDir()!!.children
    srcDir.children

    val releaseAidlDir = Path.of(project.basePath!!, "src", "release", "aidl")
    Files.createDirectories(releaseAidlDir)
    Files.writeString(releaseAidlDir.resolve("foo.aidl"), "foo\n")
    assertThat(VirtualFileManager.getInstance().findFileByUrl(VfsUtilCore.pathToUrl(releaseAidlDir.toString()))).isNull()

    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/AidlDeclarationAdded"))
    assertThat(gradlePropertiesFile.load()).doesNotContain("android.defaults.buildfeatures.aidl")
  }

  @Test
  fun testAidlFalse() {
    writeToBuildFile(TestFileName("AidlDefault/AidlFalse"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/main/aidl/foo.aidl", "foo\n")
    }
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/AidlFalse"))
    assertThat(gradlePropertiesFile.load()).doesNotContain("android.defaults.buildfeatures.aidl")
  }

  @Test
  fun testAidlTrue() {
    writeToBuildFile(TestFileName("AidlDefault/AidlTrue"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/main/aidl/foo.aidl", "foo\n")
    }
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/AidlTrue"))
    assertThat(gradlePropertiesFile.load()).doesNotContain("android.defaults.buildfeatures.aidl")
  }

  @Test
  fun testExplicitPropertyFalse() {
    writeToBuildFile(TestFileName("AidlDefault/NoAidlDeclaration"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/main/aidl/foo.aidl", "foo\n")
      gradlePropertiesFile.writeText("android.defaults.buildfeatures.aidl=FaLsE")
    }
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/NoAidlDeclaration"))
    assertThat(gradlePropertiesFile.load()).contains("android.defaults.buildfeatures.aidl=FaLsE")
  }

  @Test
  fun testExplicitPropertyTrue() {
    writeToBuildFile(TestFileName("AidlDefault/NoAidlDeclaration"))
    runWriteAction {
      projectRule.fixture.tempDirFixture.findOrCreateDir("src/main/aidl")
      projectRule.fixture.tempDirFixture.createFile("src/main/aidl/foo.aidl", "foo\n")
      gradlePropertiesFile.writeText("android.defaults.buildfeatures.aidl=TrUe")
    }
    val processor = AidlDefaultRefactoringProcessor(project, AgpVersion.parse("7.0.0"), AgpVersion.parse("8.0.0"))
    processor.run()
    verifyFileContents(buildFile, TestFileName("AidlDefault/NoAidlDeclaration"))
    assertThat(gradlePropertiesFile.load()).contains("android.defaults.buildfeatures.aidl=TrUe")
  }

  fun VirtualFile.load(): String = VfsUtilCore.loadText(this).normalize()

  fun String.normalize() = replace("[ \\t]+".toRegex(), "").trim { it <= ' ' }
}
