/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.screenshottest.util

import com.android.screenshottest.ui.PreviewDetails
import com.android.tools.idea.gradle.model.SCREENSHOT_TEST_ENGINE_ID
import com.android.tools.idea.gradle.model.impl.IdeJUnitEngineInfoImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteComponentCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteTargetImpl
import com.android.tools.idea.gradle.model.impl.IdeVariantCoreImpl
import com.android.tools.idea.gradle.project.entities.GradleAndroidModelEntityId
import com.android.tools.idea.gradle.project.entities.modifyGradleAndroidModelEntity
import com.android.tools.idea.gradle.project.model.GradleAndroidModel
import com.android.tools.idea.gradle.project.model.GradleAndroidModelImpl
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.onEdt
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.extensions.ExtensionPoint
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.psi.PsiFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RunsInEdt
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Locale
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@RunsInEdt
class ReferenceImageManagerTest {

  @get:Rule val projectRule = AndroidProjectRule.withAndroidModel().onEdt()

  private lateinit var tempOutputDir: File

  @Before
  fun setUp() {
    tempOutputDir = File(projectRule.project.basePath, "build/tmp/outputs").canonicalFile.apply { mkdirs() }
  }

  @After fun tearDown() {}

  @Test
  fun copyReferenceImages_success() {
    // 1. Arrange
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("image content") }
    val expectedDestFile =
      File(
          projectRule.project.basePath,
          "app/src/screenshotTestDebug/reference/MyTestClass/image.png",
        )
        .canonicalFile
    val imageData =
      createImageData(
        mapOf(sourceImage.canonicalPath to "MyTestClass"),
        expectedDestFile.canonicalPath,
      )

    // 2. Act
    val failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)

    // 3. Assert
    assertTrue("There should be no failures", failures.isEmpty())
    assertTrue("Destination file should exist", expectedDestFile.exists())
    assertEquals("File content should match", "image content", expectedDestFile.readText())
  }

  @Test
  fun copyReferenceImages_success_multipleImages() {
    // 1. Arrange
    val sourceImage1 = File(tempOutputDir, "image1.png").canonicalFile.apply { writeText("content1") }
    val sourceImage2 = File(tempOutputDir, "image2.png").canonicalFile.apply { writeText("content2") }
    val expectedDestFile1 =
      File(
          projectRule.project.basePath,
          "app/src/screenshotTestDebug/reference/MyTestClass1/image1.png",
        )
        .canonicalFile
    val expectedDestFile2 =
      File(
          projectRule.project.basePath,
          "app/src/screenshotTestDebug/reference/MyTestClass2/image2.png",
        )
        .canonicalFile
    val imageData1 =
      createImageData(
        mapOf(sourceImage1.canonicalPath to "MyTestClass1"),
        expectedDestFile1.canonicalPath,
      )
    val imageData2 =
      createImageData(
        mapOf(sourceImage2.canonicalPath to "MyTestClass2"),
        expectedDestFile2.canonicalPath,
      )

    // 2. Act
    val failures = copyReferenceImages(listOf(imageData1, imageData2), projectRule.project.basePath!!)

    // 3. Assert
    assertTrue("There should be no failures", failures.isEmpty())
    assertTrue("Destination file 1 should exist", expectedDestFile1.exists())
    assertTrue("Destination file 2 should exist", expectedDestFile2.exists())
    assertEquals("File 1 content should match", "content1", expectedDestFile1.readText())
    assertEquals("File 2 content should match", "content2", expectedDestFile2.readText())
  }

  @Test
  fun copyReferenceImages_overwriteExistingFile() {
    // 1. Arrange
    val expectedDestFile =
      File(
          projectRule.project.basePath,
          "app/src/screenshotTestDebug/reference/MyTestClass/image.png",
        )
        .canonicalFile
    expectedDestFile.parentFile.mkdirs()
    expectedDestFile.writeText("old content")

    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("new content") }
    val imageData =
      createImageData(
        mapOf(sourceImage.canonicalPath to "MyTestClass"),
        expectedDestFile.canonicalPath,
      )

    // 2. Act
    val failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)

    // 3. Assert
    assertTrue("There should be no failures", failures.isEmpty())
    assertTrue("Destination file should exist", expectedDestFile.exists())
    assertEquals("File content should be overwritten", "new content", expectedDestFile.readText())
  }

  @Test
  fun copyReferenceImages_sourceFileMissing() {
    // 1. Arrange
    val missingImagePath = File(tempOutputDir, "missing_image.png").canonicalPath
    val expectedDestFile =
      File(
          projectRule.project.basePath,
          "app/src/screenshotTestDebug/reference/MyTestClass/missing_image.png",
        )
        .canonicalFile
    val imageData = createImageData(mapOf(missingImagePath to "MyTestClass"), expectedDestFile.canonicalPath)

    // 2. Act
    var failures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)
    }

    // 3. Assert
    assertEquals("There should be one failure", 1, failures.size)
    assertEquals("The failed item should be the input item", imageData, failures.first())

    assertFalse("Destination file should NOT exist", expectedDestFile.exists())
  }

  @Test
  fun copyReferenceImages_rejectOutOfBoundsDestination() {
    // 1. Arrange
    val sourceImage = File(tempOutputDir, "image.png").apply { writeText("payload") }
    val outOfBoundsDest = File(projectRule.project.basePath).parentFile.resolve("unauthorized_file.png")
    val imageData = createImageData(mapOf(sourceImage.path to "MyTestClass"), outOfBoundsDest.path)

    // 2. Act
    var failures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)
    }

    // 3. Assert
    assertEquals("There should be one failure", 1, failures.size)
    assertFalse("File should NOT have been copied out of bounds", outOfBoundsDest.exists())
  }

  @Test
  fun copyReferenceImages_rejectInvalidImageExtension() {
    // 1. Arrange
    val sourceImage = File(tempOutputDir, "image.png").apply { writeText("payload") }
    val expectedDestFile =
      File(
        projectRule.project.basePath,
        "app/src/screenshotTestDebug/reference/MyTestClass/unauthorized.sh",
      )
    val imageData = createImageData(mapOf(sourceImage.path to "MyTestClass"), expectedDestFile.path)

    // 2. Act
    var failures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)
    }

    // 3. Assert
    assertEquals("There should be one failure", 1, failures.size)
    assertFalse("File with non-image extension should NOT be written", expectedDestFile.exists())
  }

  @Test
  fun copyReferenceImages_success_jpgImage() {
    // 1. Arrange
    val sourceImage = File(tempOutputDir, "test_image.jpg").apply { writeText("jpg content") }
    val expectedDestFile =
      File(
        projectRule.project.basePath,
        "app/src/screenshotTestDebug/reference/MyTestClass/test_image.jpg",
      )
    val imageData = createImageData(mapOf(sourceImage.path to "MyTestClass"), expectedDestFile.path)

    // 2. Act
    val failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)

    // 3. Assert
    assertTrue("There should be no failures", failures.isEmpty())
    assertTrue("Destination file should exist", expectedDestFile.exists())
    assertEquals("File content should match", "jpg content", expectedDestFile.readText())
  }

  @Test
  fun copyReferenceImages_rejectNetworkSourceAndDestination() {
    // 1. Arrange
    val networkSource = "\\\\attacker\\share\\payload.png"
    val expectedDestFile =
      File(
        projectRule.project.basePath,
        "app/src/screenshotTestDebug/reference/MyTestClass/image.png",
      )
    val imageData = createImageData(mapOf(networkSource to "MyTestClass"), expectedDestFile.path)

    // 2. Act
    var failures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)
    }

    // 3. Assert
    assertEquals("There should be one failure", 1, failures.size)
    assertFalse("Destination file should NOT exist", expectedDestFile.exists())
  }

  @Test
  fun copyReferenceImages_securityViolation_destOutsideReference() {
    // 1. Arrange
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("content") }
    // Destination is inside the project, but not in the screenshotTest/reference path
    val expectedDestFile = File(projectRule.project.basePath, "app/src/main/java/com/example/test/DummyFile.kt").canonicalFile
    val imageData =
      createImageData(
        mapOf(sourceImage.canonicalPath to "MyTestClass"),
        expectedDestFile.canonicalPath,
      )

    // 2. Act
    var failures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)
    }

    // 3. Assert
    assertEquals("Should be considered a failure due to security check", 1, failures.size)
  }

  @Test
  fun copyReferenceImages_securityViolation_srcOutsideProjectAndSystemTemp() {
    // 1. Arrange
    // Source file is outside both project base path and system temp dir on any OS
    val isWindows = System.getProperty("os.name").lowercase().contains("win")
    val sourceImage = File(if (isWindows) "Z:\\unauthorized_outside\\outside_source.png" else "/unauthorized_outside/outside_source.png")
    val expectedDestFile =
      File(
          projectRule.project.basePath,
          "app/src/screenshotTestDebug/reference/MyTestClass/image.png",
        )
        .canonicalFile
    val imageData = createImageData(mapOf(sourceImage.path to "MyTestClass"), expectedDestFile.canonicalPath)

    // 2. Act
    var failures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)
    }

    // 3. Assert
    assertEquals("Should fail because source is outside project and system temp", 1, failures.size)
  }

  @Test
  fun copyReferenceImages_success_sourceInSystemTempDir() {
    // 1. Arrange
    val systemTempDir = File(System.getProperty("java.io.tmpdir")).canonicalFile
    val sourceImage = File(systemTempDir, "temp_source_image.png").canonicalFile
    sourceImage.writeText("temp image content")

    val expectedDestFile =
      File(
          projectRule.project.basePath,
          "app/src/screenshotTestDebug/reference/MyTestClass/temp_source_image.png",
        )
        .canonicalFile
    val imageData =
      createImageData(
        mapOf(sourceImage.canonicalPath to "MyTestClass"),
        expectedDestFile.canonicalPath,
      )

    try {
      // 2. Act
      val failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)

      // 3. Assert
      assertTrue("There should be no failures", failures.isEmpty())
      assertTrue("Destination file should exist", expectedDestFile.exists())
      assertEquals("File content should match", "temp image content", expectedDestFile.readText())
    } finally {
      sourceImage.delete()
    }
  }

  @Test
  fun copyReferenceImages_caseInsensitivePaths_success() {
    // 1. Arrange
    // Source is under "Build" instead of "build"
    val sourceBuildDir = File(projectRule.project.basePath, "app/Build").canonicalFile
    sourceBuildDir.mkdirs()
    val sourceImage =
      File(sourceBuildDir, "image.png").canonicalFile.apply {
        writeText("mixed case build source content")
      }

    // Destination uses "ScreenshotTestDebug" and "Reference"
    val expectedDestFile =
      File(
          projectRule.project.basePath,
          "app/src/ScreenshotTestDebug/Reference/MyTestClass/image.png",
        )
        .canonicalFile
    val imageData =
      createImageData(
        mapOf(sourceImage.canonicalPath to "MyTestClass"),
        expectedDestFile.canonicalPath,
      )

    // 2. Act
    val failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)

    // 3. Assert
    assertTrue("Should succeed on case-insensitive filesystems", failures.isEmpty())
    assertTrue("Destination file should exist", expectedDestFile.exists())
    assertEquals(
      "Content should match",
      "mixed case build source content",
      expectedDestFile.readText(),
    )
  }

  @Test
  fun copyReferenceImages_classnameStartsWithScreenshotTest_success() {
    // 1. Arrange
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("content") }
    // Destination path contains a test class name starting with "ScreenshotTest" (e.g.
    // ScreenshotTestClass)
    val expectedDestFile =
      File(
          projectRule.project.basePath,
          "app/src/screenshotTest/reference/com/example/ScreenshotTestClass/image.png",
        )
        .canonicalFile
    val imageData =
      createImageData(
        mapOf(sourceImage.canonicalPath to "ScreenshotTestClass"),
        expectedDestFile.canonicalPath,
      )

    // 2. Act
    val failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)

    // 3. Assert
    assertTrue(
      "Should succeed even if test class name starts with ScreenshotTest",
      failures.isEmpty(),
    )
    assertTrue("Destination file should exist", expectedDestFile.exists())
    assertEquals("content", expectedDestFile.readText())
  }

  @Test
  fun copyReferenceImages_emptyImagePaths() {
    val expectedDestFile =
      File(
          projectRule.project.basePath,
          "app/src/screenshotTestDebug/reference/MyTestClass/image.png",
        )
        .canonicalFile
    val imageData = createImageData(emptyMap(), expectedDestFile.canonicalPath)

    var failures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)
    }

    assertEquals("Should report failure when image paths map is empty", 1, failures.size)
    assertEquals(imageData, failures.first())
  }

  @Test
  fun copyReferenceImages_customTestSuiteName_nestedSubproject_registeredVsUnregistered() {
    val basePath = projectRule.project.basePath!!
    val sourceImage = File(tempOutputDir, "niaOutlinedButtonDarkPreview_748aa731_0.png").canonicalFile.apply { writeText("suite png") }
    val moduleRootDir = File(basePath, "core/designsystem")
    val moduleBuildDir = File(moduleRootDir, "build")
    val expectedSourceRefFile =
      File(
          moduleRootDir,
          "src/uiScreenshotsDefaultDemoDebug/reference/com/example/designsystem/NiaButtonScreenshotTest/niaOutlinedButtonDarkPreview_748aa731_0.png",
        )
        .canonicalFile
    val expectedBuildOutputRefFile =
      File(
          moduleBuildDir,
          "outputs/screenshotTest-results/uiScreenshotsDefaultDemoDebug/reference/com/example/designsystem/NiaButtonScreenshotTest/niaOutlinedButtonDarkPreview_748aa731_0.png",
        )
        .canonicalFile

    val sourceRefImageData =
      createImageData(
        mapOf(sourceImage.canonicalPath to "NiaButtonScreenshotTest"),
        expectedSourceRefFile.canonicalPath,
      )
    val buildOutputRefImageData =
      createImageData(
        mapOf(sourceImage.canonicalPath to "NiaButtonScreenshotTest"),
        expectedBuildOutputRefFile.canonicalPath,
      )

    for (unregisteredData in listOf(sourceRefImageData, buildOutputRefImageData)) {
      var failures: List<ImageData> = emptyList()
      LoggedErrorProcessor.executeAndReturnLoggedError {
        failures = copyReferenceImages(listOf(unregisteredData), basePath)
      }
      assertEquals("Unregistered suite reference dir must be rejected", listOf(unregisteredData), failures)
    }
    assertFalse(expectedSourceRefFile.exists())
    assertFalse(expectedBuildOutputRefFile.exists())

    val nonScreenshotSuite =
      IdeTestSuiteImpl(
        name = "uiScreenshots",
        sources = emptyList(),
        junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf("junit-jupiter")),
        targetedVariants = listOf("demoDebug"),
      )
    val nonScreenshotDirs =
      GradleScreenshotReferenceDirectoryProvider.computeAllowedReferenceDirectories(
        moduleRootDir = moduleRootDir,
        buildDir = moduleBuildDir,
        testSuites = listOf(nonScreenshotSuite),
        variants = emptyList(),
        projectBasePath = basePath,
      )
    assertTrue("Non-screenshot test suite must not produce allowed reference dirs", nonScreenshotDirs.isEmpty())

    val screenshotSuite =
      IdeTestSuiteImpl(
        name = "uiScreenshots",
        sources = emptyList(),
        junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
        targetedVariants = listOf("demoDebug"),
      )
    val allowedDirs =
      GradleScreenshotReferenceDirectoryProvider.computeAllowedReferenceDirectories(
        moduleRootDir = moduleRootDir,
        buildDir = moduleBuildDir,
        testSuites = listOf(screenshotSuite),
        variants = emptyList(),
        projectBasePath = basePath,
      )

    val copyFailures = copyReferenceImages(listOf(sourceRefImageData, buildOutputRefImageData), basePath, allowedDirs)
    assertTrue("Registered custom ScreenshotTestSuite dirs should succeed", copyFailures.isEmpty())
    assertEquals("suite png", expectedSourceRefFile.readText())
    assertEquals("suite png", expectedBuildOutputRefFile.readText())
  }

  @Test
  fun copyReferenceImages_projectOverload_registeredAndUnregisteredSuites() {
    ensureReferenceDirectoryProviderRegistered()
    val project = projectRule.project
    val sourceImage = File(tempOutputDir, "preview_0.png").canonicalFile.apply { writeText("root suite content") }
    val defaultTargetDest =
      File(project.basePath, "src/uiScreenshotsDefaultDebug/reference/com/example/RootPreviewTest/preview_0.png").canonicalFile
    val customTargetDest =
      File(project.basePath, "src/uiScreenshotsGoldensDebug/reference/com/example/RootPreviewTest/preview_0.png").canonicalFile
    val buildOutputDest =
      File(
          project.basePath,
          "build/outputs/screenshotTest-results/uiScreenshotsGoldensDebug/reference/com/example/RootPreviewTest/preview_0.png",
        )
        .canonicalFile

    val defaultTargetData = createImageData(mapOf(sourceImage.canonicalPath to "RootPreviewTest"), defaultTargetDest.canonicalPath)
    val customTargetData = createImageData(mapOf(sourceImage.canonicalPath to "RootPreviewTest"), customTargetDest.canonicalPath)
    val buildOutputData = createImageData(mapOf(sourceImage.canonicalPath to "RootPreviewTest"), buildOutputDest.canonicalPath)

    var unregisteredFailures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      unregisteredFailures = runCopyImagesOffEdt(listOf(defaultTargetData), project)
    }
    assertEquals(listOf(defaultTargetData), unregisteredFailures)
    assertFalse(defaultTargetDest.exists())

    val nonScreenshotSuite =
      IdeTestSuiteImpl(
        name = "uiScreenshots",
        sources = emptyList(),
        junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf("junit-jupiter")),
        targetedVariants = listOf("debug"),
      )
    withCustomTestSuites(listOf(nonScreenshotSuite)) {
      var failures: List<ImageData> = emptyList()
      LoggedErrorProcessor.executeAndReturnLoggedError {
        failures = runCopyImagesOffEdt(listOf(defaultTargetData), project)
      }
      assertEquals(listOf(defaultTargetData), failures)
      assertFalse(defaultTargetDest.exists())
    }

    val screenshotSuite =
      IdeTestSuiteImpl(
        name = "uiScreenshots",
        sources = emptyList(),
        junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
        targetedVariants = listOf("debug", "release"),
      )
    withCustomTestSuites(listOf(screenshotSuite)) {
      val failures = runCopyImagesOffEdt(listOf(defaultTargetData), project)
      assertTrue("Registered default-target ScreenshotTestSuite should succeed", failures.isEmpty())
      assertEquals("root suite content", defaultTargetDest.readText())
    }

    val nonSelectedVariantCustomTargetDest =
      File(project.basePath, "src/uiScreenshotsGoldensRelease/reference/com/example/RootPreviewTest/preview_0.png").canonicalFile
    val nonSelectedVariantCustomTargetData =
      createImageData(mapOf(sourceImage.canonicalPath to "RootPreviewTest"), nonSelectedVariantCustomTargetDest.canonicalPath)
    val customTargetsComponent =
      IdeTestSuiteComponentCoreImpl(
        suiteName = "uiScreenshots",
        targets =
          listOf(
            IdeTestSuiteTargetImpl(
              targetName = "goldens",
              testTaskName = "testDebugUiScreenshotsGoldensTestSuite",
              targetedDevices = emptyList(),
            )
          ),
        hostTestSuiteArtifacts = emptyList(),
      )
    withCustomTestSuites(listOf(screenshotSuite), listOf(customTargetsComponent)) {
      val failures =
        runCopyImagesOffEdt(
          listOf(customTargetData, buildOutputData, nonSelectedVariantCustomTargetData),
          project,
        )
      assertTrue("Registered custom-target ScreenshotTestSuite should succeed across targeted variants", failures.isEmpty())
      assertEquals("root suite content", customTargetDest.readText())
      assertEquals("root suite content", buildOutputDest.readText())
      assertEquals("root suite content", nonSelectedVariantCustomTargetDest.readText())
    }
  }

  @Test
  fun copyReferenceImages_legacyScreenshotPluginLayouts_success() {
    val sourceImage = File(tempOutputDir, "legacy.png").canonicalFile.apply { writeText("legacy png") }
    val legacyRelativePaths =
      listOf(
        "app/src/screenshotTestDebug/reference/MyTestClass/legacy.png",
        "app/src/debugScreenshotTest/reference/MyTestClass/legacy.png",
        "app/src/debug/screenshotTest/reference/MyTestClass/legacy.png",
        "app/src/release/screenshotTest/reference/MyTestClass/legacy.png",
        "app/src/demoDebug/screenshotTest/reference/MyTestClass/legacy.png",
        "src/app/src/screenshotTestDebug/reference/MyTestClass/legacy.png",
        "src/core/designsystem/src/debug/screenshotTest/reference/MyTestClass/legacy.png",
      )
    val destFiles = legacyRelativePaths.map { File(projectRule.project.basePath, it).canonicalFile }
    val imagesToCopy = destFiles.map { createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), it.canonicalPath) }

    val failures = copyReferenceImages(imagesToCopy, projectRule.project.basePath!!)
    assertTrue("All legacy screenshot plugin reference layouts should succeed", failures.isEmpty())
    for (destFile in destFiles) {
      assertEquals("legacy png", destFile.readText())
    }
  }

  @Test
  fun copyReferenceImages_securityViolation_disallowedNonScreenshotSourceSets() {
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("payload") }
    val disallowedRelativePaths =
      listOf(
        "app/src/main/reference/MyTestClass/image.png",
        "app/src/debug/reference/MyTestClass/image.png",
        "app/src/release/reference/MyTestClass/image.png",
        "app/src/demoDebug/reference/MyTestClass/image.png",
        "app/src/test/reference/MyTestClass/image.png",
        "app/src/testDebug/reference/MyTestClass/image.png",
        "app/src/testDemoDebug/reference/MyTestClass/image.png",
        "app/src/unitTest/reference/MyTestClass/image.png",
        "app/src/androidTest/reference/MyTestClass/image.png",
        "app/src/androidTestDebug/reference/MyTestClass/image.png",
        "app/src/androidTestDemoDebug/reference/MyTestClass/image.png",
        "app/src/testFixtures/reference/MyTestClass/image.png",
        "app/src/testFixturesDebug/reference/MyTestClass/image.png",
        "app/src/main/screenshotTest/reference/MyTestClass/image.png",
        "app/src/androidTestDebug/screenshotTest/reference/MyTestClass/image.png",
        "app/src/testDebug/screenshotTest/reference/MyTestClass/image.png",
      )

    for (relativePath in disallowedRelativePaths) {
      val destFile = File(projectRule.project.basePath, relativePath).canonicalFile
      val imageData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), destFile.canonicalPath)
      var failures: List<ImageData> = emptyList()
      LoggedErrorProcessor.executeAndReturnLoggedError {
        failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)
      }
      assertEquals("Non-screenshot source set should be rejected: $relativePath", listOf(imageData), failures)
      assertFalse("File should NOT exist: $destFile", destFile.exists())
    }
  }

  @Test
  fun copyReferenceImages_securityViolation_nestedSrcOrArbitraryReferenceDirs() {
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("payload") }
    val invalidRelativePaths =
      listOf(
        "app/src/main/res/drawable/image.png",
        "app/src/main/assets/src/screenshotTestDebug/reference/MyTestClass/image.png",
        "app/src/debug/assets/src/screenshotTestDebug/reference/MyTestClass/image.png",
        "app/src/debug/src/screenshotTestDebug/reference/MyTestClass/image.png",
        "app/src/debug/assets/screenshotTest/reference/MyTestClass/image.png",
        "app/src/demo/debug/screenshotTest/reference/MyTestClass/image.png",
        "app/src/rs/screenshotTest/reference/MyTestClass/image.png",
        "app/src/baselineProfiles/screenshotTest/reference/MyTestClass/image.png",
        "app/src/keepRules/screenshotTest/reference/MyTestClass/image.png",
        "app/src/mainScreenshotTest/reference/MyTestClass/image.png",
        "app/src/androidTestScreenshotTest/reference/MyTestClass/image.png",
        "app/build/generated/src/screenshotTestDebug/reference/MyTestClass/image.png",
        "src/app/build/generated/src/screenshotTestDebug/reference/MyTestClass/image.png",
        "app/src/uiScreenshotsDefaultDebug/kotlin/com/example/image.png",
        "docs/reference/MyTestClass/image.png",
        ".git/src/screenshotTestDebug/reference/MyTestClass/image.png",
        "app/src/.hidden/reference/MyTestClass/image.png",
        "app/src/screenshotTestDebug/reference/.png",
        "app/src/screenshotTestDebug/reference/.hidden/image.png",
      )

    for (relativePath in invalidRelativePaths) {
      val destFile = File(projectRule.project.basePath, relativePath).canonicalFile
      val imageData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), destFile.canonicalPath)
      var failures: List<ImageData> = emptyList()
      LoggedErrorProcessor.executeAndReturnLoggedError {
        failures = copyReferenceImages(listOf(imageData), projectRule.project.basePath!!)
      }
      assertEquals("Invalid destination structure should be rejected: $relativePath", listOf(imageData), failures)
      assertFalse("File should NOT exist: $destFile", destFile.exists())
    }
  }

  @Test
  fun copyReferenceImages_turkishLocale_noCaseFoldingBypass() {
    val previousLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val basePath = projectRule.project.basePath!!
      val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("turkish locale png") }

      val rejectedRelativePaths =
        listOf(
          "app/src/MAIN/reference/MyTestClass/image.png",
          "app/src/UNITTEST/reference/MyTestClass/image.png",
          "app/src/ANDROIDTEST/reference/MyTestClass/image.png",
          "app/src/ANDROIDTESTDEBUG/reference/MyTestClass/image.png",
          "app/src/TESTFIXTURESDEBUG/reference/MyTestClass/image.png",
          "app/src/MAIN/screenshotTest/reference/MyTestClass/image.png",
          "app/src/UNITTEST/screenshotTest/reference/MyTestClass/image.png",
          "app/src/ANDROIDTESTDEBUG/screenshotTest/reference/MyTestClass/image.png",
        )
      for (relativePath in rejectedRelativePaths) {
        val destFile = File(basePath, relativePath).canonicalFile
        val imageData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), destFile.canonicalPath)
        var failures: List<ImageData> = emptyList()
        LoggedErrorProcessor.executeAndReturnLoggedError {
          failures = copyReferenceImages(listOf(imageData), basePath)
        }
        assertEquals("Should reject under tr-TR locale: $relativePath", listOf(imageData), failures)
        assertFalse(destFile.exists())
      }

      val indigoSuite =
        IdeTestSuiteImpl(
          name = "indigo",
          sources = emptyList(),
          junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
          targetedVariants = listOf("indigoDebug"),
        )
      val indigoComponent =
        IdeTestSuiteComponentCoreImpl(
          suiteName = "indigo",
          targets =
            listOf(
              IdeTestSuiteTargetImpl(
                targetName = "indigo",
                testTaskName = "testIndigoDebugIndigoIndigoTestSuite",
                targetedDevices = emptyList(),
              )
            ),
          hostTestSuiteArtifacts = emptyList(),
        )
      val indigoVariant =
        ModuleManager.getInstance(projectRule.project)
          .modules
          .firstNotNullOf { GradleAndroidModel.get(it) }
          .selectedVariant
          .let { (it as IdeVariantCoreImpl).copy(name = "indigoDebug", testSuiteComponents = listOf(indigoComponent)) }
      val allowedDirs =
        GradleScreenshotReferenceDirectoryProvider.computeAllowedReferenceDirectories(
          moduleRootDir = File(basePath, "app"),
          buildDir = File(basePath, "app/build"),
          testSuites = listOf(indigoSuite),
          variants = listOf(indigoVariant),
          projectBasePath = basePath,
        )
      val expectedRootIndigoDir = File(basePath, "app/src/indigoIndigoIndigoDebug/reference").canonicalFile.toPath()
      val expectedTurkishIndigoDir = File(basePath, "app/src/indigo\u0130ndigo\u0130ndigoDebug/reference").canonicalFile.toPath()
      assertTrue("Expected ROOT capitalization under tr-TR locale: $allowedDirs", expectedRootIndigoDir in allowedDirs)
      assertTrue("Expected default-locale AGP capitalization under tr-TR locale: $allowedDirs", expectedTurkishIndigoDir in allowedDirs)

      val turkishIndigoDest = File(expectedTurkishIndigoDir.toFile(), "MyTestClass/image.png").canonicalFile
      val indigoFailures =
        copyReferenceImages(
          listOf(createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), turkishIndigoDest.canonicalPath)),
          basePath,
          allowedDirs,
        )
      assertTrue("tr-TR AGP-capitalized suite reference dir should succeed", indigoFailures.isEmpty())
      assertEquals("turkish locale png", turkishIndigoDest.readText())

      val uppercaseDest = File(basePath, "app/src/ScreenshotTestIndigoDebug/Reference/MyTestClass/IMAGE.PNG").canonicalFile
      val uppercaseImageData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), uppercaseDest.canonicalPath)
      val validFailures = copyReferenceImages(listOf(uppercaseImageData), basePath)
      assertTrue("Valid uppercase .PNG and ScreenshotTestIndigoDebug/Reference should succeed under tr-TR", validFailures.isEmpty())
      assertEquals("turkish locale png", uppercaseDest.readText())
    } finally {
      Locale.setDefault(previousLocale)
    }
  }

  @Test
  fun copyReferenceImages_faultyDirectoryProvider_handlesExceptionsCleanly() {
    ensureReferenceDirectoryProviderRegistered()
    val project = projectRule.project
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("content") }
    val destFile = File(project.basePath, "app/src/screenshotTestDebug/reference/MyTestClass/image.png").canonicalFile
    val imageData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), destFile.canonicalPath)

    val illegalStateDisposable = Disposer.newDisposable()
    try {
      ScreenshotReferenceDirectoryProvider.EP_NAME.point.registerExtension(
        object : ScreenshotReferenceDirectoryProvider {
          override fun getAllowedReferenceDirectories(project: Project): Set<Path> {
            throw IllegalStateException("Simulated provider failure")
          }
        },
        illegalStateDisposable,
      )
      var failures: List<ImageData> = emptyList()
      LoggedErrorProcessor.executeAndReturnLoggedError {
        failures = copyReferenceImages(listOf(imageData), project)
      }
      assertEquals(listOf(imageData), failures)
      assertFalse(destFile.exists())
    } finally {
      Disposer.dispose(illegalStateDisposable)
    }

    val cancellationDisposable = Disposer.newDisposable()
    try {
      ScreenshotReferenceDirectoryProvider.EP_NAME.point.registerExtension(
        object : ScreenshotReferenceDirectoryProvider {
          override fun getAllowedReferenceDirectories(project: Project): Set<Path> {
            throw ProcessCanceledException()
          }
        },
        cancellationDisposable,
      )
      try {
        copyReferenceImages(listOf(imageData), project)
        fail("Expected ProcessCanceledException to be rethrown")
      } catch (_: ProcessCanceledException) {}
      assertFalse(destFile.exists())
    } finally {
      Disposer.dispose(cancellationDisposable)
    }
  }

  @Test
  fun copyReferenceImages_securityViolation_pathTraversalEscapingReferenceDir() {
    val basePath = projectRule.project.basePath!!
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("payload") }
    val allowedRefDir = File(basePath, "app/src/uiScreenshotsDefaultDemoDebug/reference").canonicalFile.toPath()
    val traversalDest =
      File(
        basePath,
        "app/src/uiScreenshotsDefaultDemoDebug/reference/../../../main/res/drawable/image.png",
      )
    val resolvedTarget = File(basePath, "app/src/main/res/drawable/image.png").canonicalFile
    val dotHiddenDest = File(basePath, "app/src/uiScreenshotsDefaultDemoDebug/reference/.hidden/image.png")

    for (invalidDest in listOf(traversalDest, dotHiddenDest)) {
      val imageData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), invalidDest.path)
      var failures: List<ImageData> = emptyList()
      LoggedErrorProcessor.executeAndReturnLoggedError {
        failures = copyReferenceImages(listOf(imageData), basePath, setOf(allowedRefDir))
      }
      assertEquals("Traversal or hidden segment must be rejected even with allowedRefDir", listOf(imageData), failures)
    }
    assertFalse("Target file should NOT have been written", resolvedTarget.exists())
    assertFalse("Hidden file should NOT have been written", dotHiddenDest.canonicalFile.exists())
  }

  @Test
  fun copyReferenceImages_securityViolation_ignoresOutOfBoundsAndRelativeAllowedDirs() {
    val basePath = projectRule.project.basePath!!
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("payload") }

    val outsideAllowedDir = File(basePath).parentFile.resolve("outside_allowed_ref/reference").canonicalFile.toPath()
    val outsideDest = File(outsideAllowedDir.toFile(), "MyTestClass/image.png")
    val outsideData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), outsideDest.path)
    var outsideFailures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      outsideFailures = copyReferenceImages(listOf(outsideData), basePath, setOf(outsideAllowedDir))
    }
    assertEquals(listOf(outsideData), outsideFailures)
    assertFalse(outsideDest.exists())

    val relativeAllowedPath = Path.of("src/uiScreenshotsDefaultDebug/reference")
    val relativeSuiteDest = File(basePath, "src/uiScreenshotsDefaultDebug/reference/MyTestClass/image.png").canonicalFile
    val relativeSuiteData =
      createImageData(
        mapOf(sourceImage.canonicalPath to "MyTestClass"),
        relativeSuiteDest.canonicalPath,
      )
    var relativeFailures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      relativeFailures = copyReferenceImages(listOf(relativeSuiteData), basePath, setOf(relativeAllowedPath))
    }
    assertEquals(
      "Non-absolute allowlisted Path must be ignored",
      listOf(relativeSuiteData),
      relativeFailures,
    )
    assertFalse(relativeSuiteDest.exists())
  }

  @Test
  fun computeAllowedReferenceDirectories_ignoresUnsafeIdentifiers() {
    val basePath = projectRule.project.basePath!!
    val appDir = File(basePath, "app")
    val buildDir = File(basePath, "app/build")
    val baseVariant =
      ModuleManager.getInstance(projectRule.project).modules.firstNotNullOf { GradleAndroidModel.get(it) }.selectedVariant
        as IdeVariantCoreImpl
    val expectedDeviceDirs =
      setOf(
        File(appDir, "src/uiScreenshotsDeviceDebug/reference").canonicalFile.toPath(),
        File(buildDir, "outputs/screenshotTest-results/uiScreenshotsDeviceDebug/reference").canonicalFile.toPath(),
      )

    val unsafeIdentifiers = listOf("", " ", ".", "..", ".hidden", "foo/bar", "foo\\bar", "foo:bar", "foo\u0000bar")
    for (unsafe in unsafeIdentifiers) {
      val badSuite =
        IdeTestSuiteImpl(
          name = unsafe,
          sources = emptyList(),
          junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
          targetedVariants = listOf("debug"),
        )
      val badVariantSuite =
        IdeTestSuiteImpl(
          name = "uiScreenshots",
          sources = emptyList(),
          junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
          targetedVariants = listOf(unsafe),
        )
      val computed =
        GradleScreenshotReferenceDirectoryProvider.computeAllowedReferenceDirectories(
          moduleRootDir = appDir,
          buildDir = buildDir,
          testSuites = listOf(badSuite, badVariantSuite),
          variants = emptyList(),
          projectBasePath = basePath,
        )
      assertTrue("Unsafe identifier '$unsafe' must not produce allowed dirs: $computed", computed.isEmpty())

      val validSuite =
        IdeTestSuiteImpl(
          name = "uiScreenshots",
          sources = emptyList(),
          junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
          targetedVariants = listOf("debug"),
        )
      val componentWithUnsafeTarget =
        IdeTestSuiteComponentCoreImpl(
          suiteName = "uiScreenshots",
          targets =
            listOf(
              IdeTestSuiteTargetImpl(
                targetName = unsafe,
                testTaskName = "testUnsafe",
                targetedDevices = emptyList(),
              ),
              IdeTestSuiteTargetImpl(
                targetName = "device",
                testTaskName = "testDevice",
                targetedDevices = emptyList(),
              ),
            ),
          hostTestSuiteArtifacts = emptyList(),
        )
      val debugVariant =
        baseVariant.copy(
          name = "debug",
          testSuiteComponents = listOf(componentWithUnsafeTarget),
        )
      val computedWithTargets =
        GradleScreenshotReferenceDirectoryProvider.computeAllowedReferenceDirectories(
          moduleRootDir = appDir,
          buildDir = buildDir,
          testSuites = listOf(validSuite),
          variants = listOf(debugVariant),
          projectBasePath = basePath,
        )
      assertEquals(
        "Unsafe targetName '$unsafe' must be ignored while keeping safe targets",
        expectedDeviceDirs,
        computedWithTargets,
      )
    }
  }

  @Test
  fun copyReferenceImages_disposedProject_returnsAllAsFailures() {
    val basePath = projectRule.project.basePath!!
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("payload") }
    val disposedProject = mock(Project::class.java)
    `when`(disposedProject.basePath).thenReturn(basePath)
    `when`(disposedProject.isDisposed).thenReturn(true)

    val disposedDest = File(basePath, "app/src/screenshotTestDebug/reference/MyTestClass/disposed.png").canonicalFile
    val disposedData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), disposedDest.canonicalPath)
    val disposedFailures = copyReferenceImages(listOf(disposedData), disposedProject)
    assertEquals(
      "Disposed project should skip copying and return items as failures",
      listOf(disposedData),
      disposedFailures,
    )
    assertFalse(disposedDest.exists())

    try {
      GradleScreenshotReferenceDirectoryProvider().getAllowedReferenceDirectories(disposedProject)
      fail("Expected ProcessCanceledException when project is disposed")
    } catch (_: ProcessCanceledException) {}
  }

  @Test
  fun copyReferenceImages_securityViolation_symlinkReferenceDirs() {
    val basePath = projectRule.project.basePath!!
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("payload") }
    val realMainResDir = File(basePath, "app/src/main/res").canonicalFile.apply { mkdirs() }
    val realMainRefDir = File(basePath, "app/src/main/reference").canonicalFile.apply { mkdirs() }

    val legacyParentDir = File(basePath, "app/src/screenshotTestDebug").canonicalFile.apply { mkdirs() }
    val symlinkLegacyRefPath = legacyParentDir.toPath().resolve("reference")
    assumeTrue("Symbolic links not supported in this environment", tryCreateSymbolicLink(symlinkLegacyRefPath, realMainResDir.toPath()))

    val symlinkLegacyDest = symlinkLegacyRefPath.resolve("drawable/image.png").toFile()
    val escapedLegacyTarget = File(realMainResDir, "drawable/image.png").canonicalFile
    val legacyData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), symlinkLegacyDest.path)
    var legacyFailures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      legacyFailures = copyReferenceImages(listOf(legacyData), basePath)
    }
    assertEquals(listOf(legacyData), legacyFailures)
    assertFalse(escapedLegacyTarget.exists())

    val suiteParentDir = File(basePath, "app/src/uiScreenshotsDefaultDebug").canonicalFile.apply { mkdirs() }
    val symlinkSuiteRefPath = suiteParentDir.toPath().resolve("reference")
    assumeTrue(tryCreateSymbolicLink(symlinkSuiteRefPath, realMainResDir.toPath()))

    val linkedIntermediatePath = File(basePath, "app/src").canonicalFile.toPath().resolve("linkedSuiteDefaultDebug")
    assumeTrue(tryCreateSymbolicLink(linkedIntermediatePath, File(basePath, "app/src/main").canonicalFile.toPath()))

    val suites =
      listOf(
        IdeTestSuiteImpl(
          name = "uiScreenshots",
          sources = emptyList(),
          junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
          targetedVariants = listOf("debug"),
        ),
        IdeTestSuiteImpl(
          name = "linkedSuite",
          sources = emptyList(),
          junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
          targetedVariants = listOf("debug"),
        ),
        IdeTestSuiteImpl(
          name = "validSuite",
          sources = emptyList(),
          junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
          targetedVariants = listOf("debug"),
        ),
      )
    val computedDirs =
      GradleScreenshotReferenceDirectoryProvider.computeAllowedReferenceDirectories(
        moduleRootDir = File(basePath, "app"),
        buildDir = File(basePath, "app/build"),
        testSuites = suites,
        variants = emptyList(),
        projectBasePath = basePath,
      )
    val expectedValidSrcRef = File(basePath, "app/src/validSuiteDefaultDebug/reference").canonicalFile.toPath()
    assertTrue(
      "Non-symlinked suite reference directory must be included: $computedDirs",
      expectedValidSrcRef in computedDirs,
    )
    assertFalse(
      "Symlinked leaf reference directory must be excluded: $computedDirs",
      symlinkSuiteRefPath in computedDirs || realMainResDir.toPath() in computedDirs,
    )
    assertFalse(
      "Symlinked intermediate suite directory must be excluded: $computedDirs",
      linkedIntermediatePath.resolve("reference") in computedDirs || realMainRefDir.toPath() in computedDirs,
    )

    for ((directAllowedPath, symlinkDestFile, escapedFile) in
      listOf(
        Triple(
          symlinkSuiteRefPath,
          symlinkSuiteRefPath.resolve("drawable/suite_escaped.png").toFile(),
          File(realMainResDir, "drawable/suite_escaped.png").canonicalFile,
        ),
        Triple(
          linkedIntermediatePath.resolve("reference"),
          linkedIntermediatePath.resolve("reference/inter_escaped.png").toFile(),
          File(realMainRefDir, "inter_escaped.png").canonicalFile,
        ),
      )) {
      val data = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), symlinkDestFile.path)
      var failures: List<ImageData> = emptyList()
      LoggedErrorProcessor.executeAndReturnLoggedError {
        failures = copyReferenceImages(listOf(data), basePath, setOf(directAllowedPath))
      }
      assertEquals(listOf(data), failures)
      assertFalse(escapedFile.exists())
    }

    val realSuiteRefDir = File(basePath, "app/src/realSuiteDefaultDebug/reference").canonicalFile.apply { mkdirs() }
    val danglingLeafSymlink = realSuiteRefDir.toPath().resolve("leaf_link.png")
    val escapedDanglingTarget = File(realMainResDir, "dangling_escaped.png").canonicalFile
    assumeTrue(tryCreateSymbolicLink(danglingLeafSymlink, escapedDanglingTarget.toPath()))
    val leafLinkData = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), danglingLeafSymlink.toFile().path)
    var leafFailures: List<ImageData> = emptyList()
    LoggedErrorProcessor.executeAndReturnLoggedError {
      leafFailures = copyReferenceImages(listOf(leafLinkData), basePath, setOf(realSuiteRefDir.toPath()))
    }
    assertEquals(listOf(leafLinkData), leafFailures)
    assertFalse(escapedDanglingTarget.exists())
  }

  @Test
  fun copyReferenceImages_securityViolation_linkUnderReferenceDirWithNonExistentDestination() {
    val basePath = projectRule.project.basePath!!
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("payload") }
    val outsideTargetDir = Files.createTempDirectory("escaped_ref_target").toFile().canonicalFile
    val inProjectNonRefDir = File(basePath, "app/src/main/res").canonicalFile.apply { mkdirs() }
    File(inProjectNonRefDir, "drawable").mkdirs()
    val suiteRefDir = File(basePath, "app/src/uiScreenshotsDefaultDebug/reference").canonicalFile.apply { mkdirs() }
    val legacyRefDir = File(basePath, "app/src/screenshotTestDebug/reference").canonicalFile.apply { mkdirs() }
    val suiteOutsideLink = suiteRefDir.toPath().resolve("escaped_outside")
    val suiteInProjectLink = suiteRefDir.toPath().resolve("escaped_main_res")
    val legacyOutsideLink = legacyRefDir.toPath().resolve("escaped_outside")
    try {
      assumeTrue(
        "Directory links or junctions not supported in this environment",
        tryCreateDirectoryLinkOrJunction(suiteOutsideLink, outsideTargetDir.toPath()) &&
          tryCreateDirectoryLinkOrJunction(suiteInProjectLink, inProjectNonRefDir.toPath()) &&
          tryCreateDirectoryLinkOrJunction(legacyOutsideLink, outsideTargetDir.toPath()),
      )

      data class EscapeCase(
        val linkDir: Path,
        val targetRoot: File,
        val relTail: String,
        val allowedDirs: Set<Path>,
      )
      val cases =
        listOf(
          EscapeCase(
            suiteOutsideLink,
            outsideTargetDir,
            "nested/MyTestClass/new_image.png",
            setOf(suiteRefDir.toPath()),
          ),
          EscapeCase(
            suiteInProjectLink,
            inProjectNonRefDir,
            "drawable/new_image.png",
            setOf(suiteRefDir.toPath()),
          ),
          EscapeCase(
            legacyOutsideLink,
            outsideTargetDir,
            "nested/MyTestClass/new_image.png",
            emptySet(),
          ),
        )
      for ((linkDir, targetRoot, relTail, allowedDirs) in cases) {
        val nonExistentDest = linkDir.resolve(relTail).toFile()
        val escapedTargetFile = File(targetRoot, relTail)
        val data = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), nonExistentDest.path)
        var failures: List<ImageData> = emptyList()
        LoggedErrorProcessor.executeAndReturnLoggedError {
          failures = copyReferenceImages(listOf(data), basePath, allowedDirs)
        }
        assertEquals(listOf(data), failures)
        assertFalse(escapedTargetFile.exists())
      }
    } finally {
      runCatching { Files.deleteIfExists(suiteOutsideLink) }
      runCatching { Files.deleteIfExists(suiteInProjectLink) }
      runCatching { Files.deleteIfExists(legacyOutsideLink) }
      outsideTargetDir.deleteRecursively()
    }
  }

  @Test
  fun computeAllowedReferenceDirectories_linkedBuildOrModuleDir_rejected() {
    val basePath = projectRule.project.basePath!!
    val sourceImage = File(tempOutputDir, "image.png").canonicalFile.apply { writeText("payload") }
    val inProjectMainRes = File(basePath, "app/src/main/res").canonicalFile.apply { mkdirs() }
    val submodDir = File(basePath, "submod").canonicalFile.apply { mkdirs() }
    val linkedBuildPath = submodDir.toPath().resolve("build")
    val linkedModPath = File(basePath).canonicalFile.toPath().resolve("linkedmod")
    try {
      assumeTrue(
        "Directory links or junctions not supported in this environment",
        tryCreateDirectoryLinkOrJunction(linkedBuildPath, inProjectMainRes.toPath()) &&
          tryCreateDirectoryLinkOrJunction(linkedModPath, inProjectMainRes.toPath()),
      )

      val suite =
        IdeTestSuiteImpl(
          name = "uiScreenshots",
          sources = emptyList(),
          junitEngineInfo = IdeJUnitEngineInfoImpl(includedEngines = setOf(SCREENSHOT_TEST_ENGINE_ID)),
          targetedVariants = listOf("debug"),
        )
      val submodAllowed =
        GradleScreenshotReferenceDirectoryProvider.computeAllowedReferenceDirectories(
          moduleRootDir = submodDir,
          buildDir = linkedBuildPath.toFile(),
          testSuites = listOf(suite),
          variants = emptyList(),
          projectBasePath = basePath,
        )
      val expectedSrcDir = File(submodDir, "src/uiScreenshotsDefaultDebug/reference").canonicalFile.toPath()
      assertEquals(setOf(expectedSrcDir), submodAllowed)

      val linkedModAllowed =
        GradleScreenshotReferenceDirectoryProvider.computeAllowedReferenceDirectories(
          moduleRootDir = linkedModPath.toFile(),
          buildDir = linkedModPath.resolve("build").toFile(),
          testSuites = listOf(suite),
          variants = emptyList(),
          projectBasePath = basePath,
        )
      assertTrue(linkedModAllowed.isEmpty())

      for (dest in
        listOf(
          linkedBuildPath.resolve("outputs/screenshotTest-results/uiScreenshotsDefaultDebug/reference/x.png").toFile(),
          File(
            inProjectMainRes,
            "outputs/screenshotTest-results/uiScreenshotsDefaultDebug/reference/x.png",
          ),
        )) {
        val data = createImageData(mapOf(sourceImage.canonicalPath to "MyTestClass"), dest.path)
        var failures: List<ImageData> = emptyList()
        LoggedErrorProcessor.executeAndReturnLoggedError {
          failures = copyReferenceImages(listOf(data), basePath, submodAllowed)
        }
        assertEquals(listOf(data), failures)
      }
      assertFalse(File(inProjectMainRes, "outputs").exists())
    } finally {
      runCatching { Files.deleteIfExists(linkedBuildPath) }
      runCatching { Files.deleteIfExists(linkedModPath) }
      submodDir.deleteRecursively()
    }
  }

  private fun runCopyImagesOffEdt(
    imagesToCopy: List<ImageData>,
    project: Project,
  ): List<ImageData> =
    PlatformTestUtil.waitForFuture(
      ApplicationManager.getApplication().executeOnPooledThread<List<ImageData>> {
        copyReferenceImages(imagesToCopy, project)
      },
      10_000,
    )

  private fun tryCreateDirectoryLinkOrJunction(link: Path, target: Path): Boolean {
    if (SystemInfo.isWindows) {
      try {
        val process =
          ProcessBuilder(
              "cmd.exe",
              "/c",
              "mklink",
              "/J",
              link.toAbsolutePath().toString(),
              target.toAbsolutePath().toString(),
            )
            .redirectErrorStream(true)
            .start()
        process.inputStream.use { it.readBytes() }
        if (process.waitFor() == 0 && Files.exists(link, LinkOption.NOFOLLOW_LINKS)) {
          return true
        }
      } catch (_: IOException) {} catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      } catch (_: SecurityException) {}
    }
    return tryCreateSymbolicLink(link, target)
  }

  private fun tryCreateSymbolicLink(link: Path, target: Path): Boolean =
    try {
      Files.createSymbolicLink(link, target)
      true
    } catch (_: UnsupportedOperationException) {
      false
    } catch (_: IOException) {
      false
    } catch (_: SecurityException) {
      false
    }

  private fun ensureReferenceDirectoryProviderRegistered() {
    val extensionArea = ApplicationManager.getApplication().extensionArea
    val epName = ScreenshotReferenceDirectoryProvider.EP_NAME
    if (!extensionArea.hasExtensionPoint(epName)) {
      extensionArea.registerExtensionPoint(
        epName.name,
        ScreenshotReferenceDirectoryProvider::class.java.name,
        ExtensionPoint.Kind.INTERFACE,
        true,
      )
      Disposer.register(projectRule.testRootDisposable) {
        extensionArea.unregisterExtensionPoint(epName.name)
      }
    }
    if (epName.extensionList.none { it is GradleScreenshotReferenceDirectoryProvider }) {
      epName.point.registerExtension(
        GradleScreenshotReferenceDirectoryProvider(),
        projectRule.testRootDisposable,
      )
    }
  }

  private fun withCustomTestSuites(
    suites: List<IdeTestSuiteImpl>,
    testSuiteComponents: List<IdeTestSuiteComponentCoreImpl>? = null,
    action: () -> Unit,
  ) {
    val project = projectRule.project
    val modules = ModuleManager.getInstance(project).modules
    val originalModels = mutableMapOf<ModuleId, GradleAndroidModelImpl>()
    try {
      runWriteAction {
        project.workspaceModel.updateProjectModel("Set custom testSuites") { storage ->
          for (module in modules) {
            val moduleId = ModuleId(module.name)
            val entity = storage.resolve(GradleAndroidModelEntityId(moduleId)) ?: continue
            val originalModel = entity.gradleAndroidModel
            originalModels[moduleId] = originalModel
            val newAndroidProject = originalModel.data.androidProject.copy(testSuites = suites)
            val newVariants =
              originalModel.data.variants.map { variant ->
                variant.copy(testSuiteComponents = testSuiteComponents ?: variant.testSuiteComponents)
              }
            val newData = originalModel.data.copy(androidProject = newAndroidProject, variants = newVariants)
            storage.modifyGradleAndroidModelEntity(entity) {
              gradleAndroidModel = GradleAndroidModelImpl(newData)
            }
          }
        }
      }
      action()
    } finally {
      runWriteAction {
        project.workspaceModel.updateProjectModel("Restore testSuites") { storage ->
          for ((moduleId, originalModel) in originalModels) {
            val entity = storage.resolve(GradleAndroidModelEntityId(moduleId)) ?: continue
            storage.modifyGradleAndroidModelEntity(entity) { gradleAndroidModel = originalModel }
          }
        }
      }
    }
  }

  /** Creates a test data object with the given image paths. */
  private fun createImageData(imagePaths: Map<String, String>, destImagePath: String): ImageData {
    val details = PreviewDetails("", "", "", "", destImagePath = destImagePath)
    return ImageData(details, imagePaths)
  }

  /** Creates a file with content at a given path relative to the project root. */
  private fun createTestFile(relativePath: String, content: String): PsiFile {
    val file = createRelativeFilewithContent(relativePath, content)
    val virtualFile = VfsUtil.findFileByIoFile(file, true)!!
    return virtualFile.toPsiFile(projectRule.project)!!
  }

  private fun createRelativeFilewithContent(relativePath: String, content: String): File {
    val newFile = File(projectRule.project.basePath, FileUtil.toSystemDependentName(relativePath))
    FileUtil.createIfDoesntExist(newFile)
    newFile.writeText(content)
    return newFile
  }
}
