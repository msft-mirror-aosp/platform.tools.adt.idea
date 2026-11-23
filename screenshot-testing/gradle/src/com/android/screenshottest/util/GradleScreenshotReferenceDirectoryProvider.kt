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
package com.android.screenshottest.util

import com.android.tools.idea.gradle.model.IdeTestSuite
import com.android.tools.idea.gradle.model.IdeVariantCore
import com.android.tools.idea.gradle.model.isScreenshotTestSuite
import com.android.tools.idea.gradle.project.model.GradleAndroidModel
import com.google.common.annotations.VisibleForTesting
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import java.io.File
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale

/** Resolves screenshot reference directories configured by AGP `ScreenshotTestSuite`s in Gradle projects. */
class GradleScreenshotReferenceDirectoryProvider : ScreenshotReferenceDirectoryProvider {

  override fun getAllowedReferenceDirectories(project: Project): Set<Path> {
    val models =
      ReadAction.nonBlocking<List<GradleAndroidModel>> {
          if (project.isDisposed) return@nonBlocking emptyList()
          val seenModels = Collections.newSetFromMap(IdentityHashMap<GradleAndroidModel, Boolean>())
          val result = ArrayList<GradleAndroidModel>()
          for (module in ModuleManager.getInstance(project).modules) {
            ProgressManager.checkCanceled()
            if (module.isDisposed) continue
            val model = GradleAndroidModel.get(module) ?: continue
            if (seenModels.add(model)) {
              result.add(model)
            }
          }
          result
        }
        .expireWith(project)
        .executeSynchronously()
    if (models.isEmpty()) return emptySet()
    val projectBasePath = project.basePath ?: return emptySet()

    val allowedDirs = LinkedHashSet<Path>()
    for (model in models) {
      ProgressManager.checkCanceled()
      allowedDirs.addAll(
        computeAllowedReferenceDirectories(
          moduleRootDir = model.rootDirPath,
          buildDir = model.androidProject.buildFolder,
          testSuites = model.testSuites,
          variants = model.variants,
          projectBasePath = projectBasePath,
        )
      )
    }
    return allowedDirs
  }

  companion object {
    /**
     * Resolves source (`src/<suiteTargetVariant>/reference`) and build-output
     * (`outputs/screenshotTest-results/<suiteTargetVariant>/reference`) reference directories matching AGP's
     * `ScreenshotTestSuiteTaskConfigurator`, rejecting symbolic links and reparse points as defense-in-depth alongside
     * `ReferenceImageManager`.
     *
     * AGP capitalizes target and variant names via `VariantApiExtensions.capitalizeFirstChar()` (`Locale.getDefault()`), while the Gradle
     * daemon or imported test report locale can differ from Studio's JVM locale, so both [Locale.ROOT] and [Locale.getDefault] spellings
     * are allowlisted.
     */
    @VisibleForTesting
    fun computeAllowedReferenceDirectories(
      moduleRootDir: File,
      buildDir: File,
      testSuites: Collection<IdeTestSuite>,
      variants: Collection<IdeVariantCore>,
      projectBasePath: String,
    ): Set<Path> {
      val screenshotSuites = testSuites.filter { it.isScreenshotTestSuite() }
      if (screenshotSuites.isEmpty()) return emptySet()

      val realProjectBase =
        try {
          Path.of(projectBasePath).toRealPath()
        } catch (_: IOException) {
          return emptySet()
        } catch (_: InvalidPathException) {
          return emptySet()
        } catch (_: SecurityException) {
          return emptySet()
        }
      val rawProjectBase =
        try {
          Path.of(projectBasePath).toAbsolutePath().normalize()
        } catch (_: InvalidPathException) {
          null
        }

      val canonicalModuleRoot = resolveNonSymlinkUnderProject(moduleRootDir, realProjectBase, rawProjectBase)
      val canonicalBuildDir = resolveNonSymlinkUnderProject(buildDir, realProjectBase, rawProjectBase)
      if (canonicalModuleRoot == null && canonicalBuildDir == null) return emptySet()

      val locales = setOf(Locale.ROOT, Locale.getDefault())
      val allowedDirs = LinkedHashSet<Path>()
      for (suite in screenshotSuites) {
        if (!ScreenshotReferenceDirectoryProvider.isSafePathSegment(suite.name)) continue
        val suiteComponentsByVariant =
          variants
            .mapNotNull { variant ->
              variant.testSuiteComponents.find { it.suiteName == suite.name }?.let { variant.name to it }
            }
            .toMap()
        val suiteDefinedTargets =
          suiteComponentsByVariant.values
            .asSequence()
            .flatMap { it.targets.asSequence() }
            .map { it.targetName }
            .filter(ScreenshotReferenceDirectoryProvider::isSafePathSegment)
            .toSet()
        val variantNames =
          (suite.targetedVariants + suiteComponentsByVariant.keys).filter(ScreenshotReferenceDirectoryProvider::isSafePathSegment).toSet()

        for (variantName in variantNames) {
          val variantTargets =
            suiteComponentsByVariant[variantName]
              ?.targets
              ?.map { it.targetName }
              ?.filter(ScreenshotReferenceDirectoryProvider::isSafePathSegment)
              ?.takeIf { it.isNotEmpty() }
          val targetNames = variantTargets ?: suiteDefinedTargets.ifEmpty { setOf("default") }

          for (locale in locales) {
            val capVariant = variantName.capitalizeFirstChar(locale)
            for (targetName in targetNames) {
              val capTarget = targetName.capitalizeFirstChar(locale)
              val suiteTargetVariant = "${suite.name}${capTarget}${capVariant}"
              canonicalModuleRoot
                ?.let {
                  ScreenshotReferenceDirectoryProvider.resolveNonSymlinkDirectory(
                    it,
                    listOf("src", suiteTargetVariant, "reference"),
                  )
                }
                ?.let(allowedDirs::add)
              canonicalBuildDir
                ?.let {
                  ScreenshotReferenceDirectoryProvider.resolveNonSymlinkDirectory(
                    it,
                    listOf("outputs", "screenshotTest-results", suiteTargetVariant, "reference"),
                  )
                }
                ?.let(allowedDirs::add)
            }
          }
        }
      }
      return allowedDirs
    }

    private fun String.capitalizeFirstChar(locale: Locale): String = replaceFirstChar {
      if (it.isLowerCase()) it.titlecase(locale) else it.toString()
    }

    private fun resolveNonSymlinkUnderProject(
      dir: File,
      realProjectBase: Path,
      rawProjectBase: Path?,
    ): Path? {
      val normalized =
        try {
          dir.toPath().toAbsolutePath().normalize()
        } catch (_: InvalidPathException) {
          return null
        }
      val relativeSegments =
        when {
          normalized == realProjectBase || normalized == rawProjectBase -> emptyList()
          normalized.startsWith(realProjectBase) -> realProjectBase.relativize(normalized).map { it.toString() }
          rawProjectBase != null && normalized.startsWith(rawProjectBase) -> rawProjectBase.relativize(normalized).map { it.toString() }
          else -> return null
        }
      return ScreenshotReferenceDirectoryProvider.resolveNonSymlinkDirectory(
        realProjectBase,
        relativeSegments,
      )
    }
  }
}
