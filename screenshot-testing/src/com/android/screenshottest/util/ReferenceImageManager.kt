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
import com.google.common.annotations.VisibleForTesting
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.CancellationException

/** A simple data class to pass information from the UI layer to the file management layer. */
data class ImageData(val previewData: PreviewDetails, val loadedImagePaths: Map<String, String>)

private val LOG = Logger.getInstance("com.android.screenshottest.util.ReferenceImageManager")
private val ALLOWED_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp")
private val DISALLOWED_LEGACY_VARIANT_SEGMENTS =
  setOf(
    "main",
    "test",
    "unittest",
    "androidtest",
    "testfixtures",
    "java",
    "kotlin",
    "groovy",
    "proto",
    "res",
    "assets",
    "resources",
    "aidl",
    "rs",
    "jni",
    "jnilibs",
    "shaders",
    "ml",
    "baselineprofiles",
    "keeprules",
    "aarkeeprules",
  )

private fun File.toCanonicalPathOrNull(): Path? =
  try {
    canonicalFile.toPath()
  } catch (_: IOException) {
    null
  } catch (_: InvalidPathException) {
    null
  } catch (_: SecurityException) {
    null
  }

/**
 * Validates that [candidate] is a normalized absolute path strictly beneath [basePath] (or [rawBasePath]) and resolves each segment from
 * [basePath] without following symbolic links or reparse points (`BasicFileAttributes.isOther`, such as Windows directory junctions),
 * preventing linked suite or build directories from allowlisting arbitrary targets inside the project.
 */
private fun resolveValidatedAllowedReferenceDir(
  basePath: Path,
  rawBasePath: Path?,
  candidate: Path,
): Path? {
  if (!candidate.isAbsolute || candidate != candidate.normalize()) return null
  val relative =
    when {
      candidate.startsWith(basePath) && candidate != basePath -> basePath.relativize(candidate)
      rawBasePath != null && candidate.startsWith(rawBasePath) && candidate != rawBasePath -> rawBasePath.relativize(candidate)
      else -> return null
    }
  val segments = relative.map { it.toString() }
  if (segments.isEmpty()) return null
  return ScreenshotReferenceDirectoryProvider.resolveNonSymlinkDirectory(basePath, segments)
}

private fun isAllowedLegacyVariantSegment(segment: String): Boolean {
  val lower = segment.lowercase(Locale.ROOT)
  return lower !in DISALLOWED_LEGACY_VARIANT_SEGMENTS &&
    !lower.startsWith("test") &&
    !lower.startsWith("androidtest") &&
    !lower.startsWith("unittest")
}

private fun isValidLegacySrcPrefix(destSegments: List<String>, srcIndex: Int): Boolean {
  if (destSegments.subList(0, srcIndex).any { it.lowercase(Locale.ROOT) == "build" }) {
    return false
  }
  for (j in 0 until srcIndex) {
    if (destSegments[j].lowercase(Locale.ROOT) == "src") {
      if (srcIndex <= j + 1) return false
      val allModuleSegmentsAllowed =
        destSegments.subList(j + 1, srcIndex).all { seg ->
          val lower = seg.lowercase(Locale.ROOT)
          isAllowedLegacyVariantSegment(seg) && lower != "debug" && lower != "release"
        }
      if (!allModuleSegmentsAllowed) return false
    }
  }
  return true
}

private fun matchesLegacyAfterSrc(afterSrc: List<String>): Boolean {
  if (afterSrc.size >= 3 && afterSrc[1].lowercase(Locale.ROOT) == "reference") {
    val firstLower = afterSrc[0].lowercase(Locale.ROOT)
    if (firstLower.startsWith("screenshottest")) {
      return true
    }
    if (firstLower.endsWith("screenshottest")) {
      val variantPrefix = firstLower.removeSuffix("screenshottest")
      if (variantPrefix.isNotEmpty() && isAllowedLegacyVariantSegment(variantPrefix)) {
        return true
      }
    }
  }
  if (
    afterSrc.size >= 4 &&
      isAllowedLegacyVariantSegment(afterSrc[0]) &&
      afterSrc[1].lowercase(Locale.ROOT) == "screenshottest" &&
      afterSrc[2].lowercase(Locale.ROOT) == "reference"
  ) {
    return true
  }
  return false
}

/**
 * Checks whether [destSegments] (relative to the canonical project root, with empty/dot-prefixed segments already excluded) matches the
 * structural layout used by the legacy `com.android.compose.screenshot` Gradle plugin:
 * - `>= 0.0.1-alpha10`: `[<modulePath>/]src/screenshotTest<Variant>/reference/<imagePath...>`
 * - `0.0.1-alpha09`: `[<modulePath>/]src/<variant>ScreenshotTest/reference/<imagePath...>`
 * - `<= 0.0.1-alpha08`: `[<modulePath>/]src/<variant>/screenshotTest/reference/<imagePath...>`
 */
private fun isLegacyScreenshotReferencePath(destSegments: List<String>): Boolean {
  for (srcIndex in destSegments.indices) {
    if (destSegments[srcIndex].lowercase(Locale.ROOT) != "src") continue
    if (!isValidLegacySrcPrefix(destSegments, srcIndex)) continue
    if (matchesLegacyAfterSrc(destSegments.subList(srcIndex + 1, destSegments.size))) {
      return true
    }
  }
  return false
}

/**
 * Resolves [destinationFile] by resolving its longest existing ancestor (or leaf) via [Path.toRealPath] — which follows both symbolic links
 * and Windows NTFS directory junctions — and appending any non-existent trailing segments lexically.
 */
private fun resolveDestinationPath(destinationFile: File): Path? {
  val rawPath =
    try {
      destinationFile.toPath()
    } catch (_: InvalidPathException) {
      return null
    }
  if (!rawPath.isAbsolute || rawPath != rawPath.normalize()) return null
  val missingTail = ArrayDeque<String>()
  var existing: Path? = rawPath
  while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
    val name = existing.fileName?.toString() ?: return null
    if (!ScreenshotReferenceDirectoryProvider.isSafePathSegment(name)) return null
    missingTail.addFirst(name)
    existing = existing.parent
  }
  val anchor = existing ?: return null
  return try {
    if (Files.isSymbolicLink(anchor)) return null
    val realAnchor = anchor.toRealPath()
    if (missingTail.isNotEmpty()) {
      if (!Files.isDirectory(realAnchor, LinkOption.NOFOLLOW_LINKS)) return null
    } else {
      if (!Files.isRegularFile(realAnchor, LinkOption.NOFOLLOW_LINKS)) return null
    }
    missingTail.fold(realAnchor, Path::resolve)
  } catch (_: IOException) {
    null
  } catch (_: SecurityException) {
    null
  }
}

/**
 * Validates the security containment and directory mapping constraints for screenshot reference copying.
 *
 * Verifies that:
 * 1. [destinationFile] is not a symbolic link, and resolving its longest existing ancestor via [Path.toRealPath] keeps the path strictly
 *    within [basePath] with no empty or dot-prefixed segments.
 * 2. The resolved destination path resides either under one of [allowedDirs] (resolved segment by segment beneath [basePath] without
 *    following symbolic links or reparse points; non-existent subdirectories are appended as normalized paths) or inside a legacy
 *    `screenshotTest` reference directory.
 * 3. The canonical path of [sourceFile] resides within either [basePath] or [tmpPath].
 *
 * @param sourceFile The temporary source screenshot image file.
 * @param destinationFile The target reference screenshot image file to be updated.
 * @param basePath The real Path of the project's base directory.
 * @param tmpPath The canonical Path of the system temporary directory.
 * @param allowedDirs Reference directories validated from the project model without following symbolic links or reparse points.
 * @return True if both paths satisfy all security and structural constraints; false otherwise.
 */
private fun isValidSourceAndDestination(
  sourceFile: File,
  destinationFile: File,
  basePath: Path,
  tmpPath: Path?,
  allowedDirs: Set<Path>,
): Boolean {
  val sourcePath = sourceFile.toCanonicalPathOrNull() ?: return false
  val destPath = resolveDestinationPath(destinationFile) ?: return false

  // 1. Destination must live strictly under the project's base directory
  if (!destPath.startsWith(basePath) || destPath == basePath) return false

  val relativeDest = basePath.relativize(destPath)
  val destSegments = relativeDest.map { it.toString() }
  if (destSegments.isEmpty() || destSegments.any { it.isEmpty() || it.startsWith(".") }) {
    return false
  }

  // 2. Destination must live under a configured screenshot test suite reference directory or legacy screenshotTest reference directory
  val isInAllowedReferenceDir = allowedDirs.any { allowedDir -> destPath.startsWith(allowedDir) && destPath != allowedDir }
  if (!isInAllowedReferenceDir && !isLegacyScreenshotReferencePath(destSegments)) {
    return false
  }

  // 3. Source must live canonically inside the project's base directory OR under system temporary
  // directory
  val isUnderProjectBase = sourcePath.startsWith(basePath)
  val isUnderSystemTemp = tmpPath?.let { sourcePath.startsWith(it) } ?: false

  return isUnderProjectBase || isUnderSystemTemp
}

/**
 * Copies the images from the provided data objects to the appropriate reference image directory using screenshot reference directories
 * resolved from [project]. This method should be called from a background thread.
 *
 * @param imagesToCopy The list of data objects representing the previews to be copied.
 * @param project The open project used for containment and screenshot suite validation.
 * @return A list of data objects that failed to copy.
 */
fun copyReferenceImages(imagesToCopy: List<ImageData>, project: Project): List<ImageData> {
  val projectBasePath = project.basePath.orEmpty()
  if (projectBasePath.isBlank()) {
    throw IllegalArgumentException("Project base path must not be empty or blank")
  }
  if (project.isDisposed) {
    LOG.warn("Skipping reference image copy because project is disposed.")
    return imagesToCopy
  }
  val allowedReferenceDirectories =
    try {
      ScreenshotReferenceDirectoryProvider.collectAllowedReferenceDirectories(project)
    } catch (e: CancellationException) {
      throw e
    } catch (e: RuntimeException) {
      if (e is ControlFlowException) throw e
      LOG.error("Failed to resolve screenshot reference directories from project configuration.", e)
      return imagesToCopy
    }
  return copyReferenceImages(imagesToCopy, projectBasePath, allowedReferenceDirectories)
}

/**
 * Copies the images from the provided data objects to the appropriate reference image directory. This method should be called from a
 * background thread.
 *
 * @param imagesToCopy The list of data objects representing the previews to be copied.
 * @param projectBasePath The base path of the current project, used for containment validation.
 * @param allowedReferenceDirectories Absolute reference directories configured by the build system for this project.
 * @return A list of data objects that failed to copy.
 */
@VisibleForTesting
fun copyReferenceImages(
  imagesToCopy: List<ImageData>,
  projectBasePath: String,
  allowedReferenceDirectories: Set<Path> = emptySet(),
): List<ImageData> {
  if (projectBasePath.isBlank()) {
    throw IllegalArgumentException("Project base path must not be empty or blank")
  }
  val basePath =
    try {
      Path.of(projectBasePath).toRealPath()
    } catch (_: IOException) {
      return imagesToCopy
    } catch (_: InvalidPathException) {
      return imagesToCopy
    } catch (_: SecurityException) {
      return imagesToCopy
    }
  val rawBasePath =
    try {
      Path.of(projectBasePath).toAbsolutePath().normalize()
    } catch (_: InvalidPathException) {
      null
    }
  val tmpPath = File(System.getProperty("java.io.tmpdir")).toCanonicalPathOrNull()
  val resolvedAllowedDirs =
    allowedReferenceDirectories.mapNotNullTo(linkedSetOf()) {
      resolveValidatedAllowedReferenceDir(basePath, rawBasePath, it)
    }

  val failures = mutableListOf<ImageData>()
  val refreshRoots = mutableSetOf<File>()
  try {
    imagesToCopy.forEach { imageData ->
      val destinationPath = imageData.previewData.destImagePath
      if (destinationPath == null) {
        LOG.error("Failed to copy screenshot reference image because the destination path is not available for: ${imageData.previewData}")
        failures.add(imageData)
        return@forEach // Continue to the next item in the loop
      }

      if (imageData.loadedImagePaths.isEmpty()) {
        LOG.error("Failed to copy screenshot reference image because no image paths were provided for: ${imageData.previewData}")
        failures.add(imageData)
        return@forEach
      }

      try {
        for ((imagePath, _) in imageData.loadedImagePaths) {
          val sourceFile = File(imagePath)
          val destinationFile = File(destinationPath)
          if (!isValidSourceAndDestination(sourceFile, destinationFile, basePath, tmpPath, resolvedAllowedDirs)) {
            LOG.error("Skipped copying reference image due to path security violation. Source: $imagePath, Destination: $destinationPath")
            failures.add(imageData)
            break
          }

          val extension = destinationFile.extension.lowercase(Locale.ROOT)
          if (extension !in ALLOWED_EXTENSIONS) {
            LOG.error("Reference image destination must be a supported image file (png, jpg, jpeg, webp): $destinationFile")
            failures.add(imageData)
            break
          }

          // Identify the highest existing parent directory before creating any nested folders
          var refreshTarget = destinationFile.parentFile
          while (refreshTarget != null && !refreshTarget.exists()) {
            refreshTarget = refreshTarget.parentFile
          }

          destinationFile.parentFile?.mkdirs()
          sourceFile.copyTo(destinationFile, overwrite = true)
          LOG.info("Copied ${sourceFile.path} to ${destinationFile.path}")
          refreshTarget?.let { refreshRoots.add(it) }
        }
      } catch (e: IOException) {
        LOG.error(
          "Failed to copy screenshot reference image due to an I/O error for: ${imageData.previewData}",
          e,
        )
        failures.add(imageData)
      } catch (e: SecurityException) {
        LOG.error(
          "Failed to copy screenshot reference image due to security restrictions for: ${imageData.previewData}",
          e,
        )
        failures.add(imageData)
      }
    }

    if (refreshRoots.isNotEmpty()) {
      LocalFileSystem.getInstance().refreshIoFiles(refreshRoots, true, true, null)
    }
  } catch (e: CancellationException) {
    throw e
  } catch (e: RuntimeException) {
    if (e is ControlFlowException) throw e
    LOG.error(
      "Failed to copy screenshot reference images during setup due to invalid project state or configuration.",
      e,
    )
    // If setup fails, all items are considered failures.
    return imagesToCopy
  }
  return failures
}
