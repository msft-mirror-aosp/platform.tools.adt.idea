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

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * Provides build-system-configured screenshot reference directories for [project].
 *
 * Implementations are invoked on a background thread and must return normalized absolute [Path]s (which may not exist on disk yet). Callers
 * resolve each returned path segment by segment beneath [Project.getBasePath] without following symbolic links or reparse points.
 */
interface ScreenshotReferenceDirectoryProvider {
  fun getAllowedReferenceDirectories(project: Project): Set<Path>

  companion object {
    val EP_NAME: ExtensionPointName<ScreenshotReferenceDirectoryProvider> =
      ExtensionPointName.create("com.android.screenshottest.screenshotReferenceDirectoryProvider")

    fun collectAllowedReferenceDirectories(project: Project): Set<Path> {
      if (project.isDisposed) return emptySet()
      if (!ApplicationManager.getApplication().extensionArea.hasExtensionPoint(EP_NAME)) {
        return emptySet()
      }
      return EP_NAME.extensionList.flatMapTo(linkedSetOf()) {
        it.getAllowedReferenceDirectories(project)
      }
    }

    /**
     * Returns true if [segment] is a single safe directory name (non-blank, not dot-prefixed, and free of path separators, drive/stream
     * colons, NUL bytes, or control characters).
     */
    fun isSafePathSegment(segment: String): Boolean =
      segment.isNotBlank() &&
        !segment.startsWith(".") &&
        segment.none {
          it == '/' || it == '\\' || it == ':' || it == '\u0000' || it.isISOControl()
        }

    /**
     * Resolves [segments] beneath [canonicalRoot] segment by segment without following symbolic links or reparse points
     * (`BasicFileAttributes.isOther`, such as Windows directory junctions or OneDrive/cloud placeholders, which fail closed while leaving
     * legacy `screenshotTest` layouts unaffected). Non-existent trailing segments are appended after all existing ancestors are verified.
     */
    fun resolveNonSymlinkDirectory(canonicalRoot: Path, segments: Iterable<String>): Path? {
      var current =
        try {
          canonicalRoot.toRealPath(LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
          canonicalRoot
        } catch (_: IOException) {
          return null
        } catch (_: SecurityException) {
          return null
        }
      for (segment in segments) {
        if (!isSafePathSegment(segment)) return null
        val next =
          try {
            current.resolve(segment)
          } catch (_: InvalidPathException) {
            return null
          }
        if (next.parent != current) return null
        current =
          try {
            val attrs =
              Files.readAttributes(
                next,
                BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS,
              )
            if (!attrs.isDirectory || attrs.isSymbolicLink || attrs.isOther) {
              return null
            }
            val realNext = next.toRealPath(LinkOption.NOFOLLOW_LINKS)
            if (realNext.parent != current) {
              return null
            }
            realNext
          } catch (_: NoSuchFileException) {
            next
          } catch (_: IOException) {
            return null
          } catch (_: SecurityException) {
            return null
          }
      }
      return current
    }
  }
}
