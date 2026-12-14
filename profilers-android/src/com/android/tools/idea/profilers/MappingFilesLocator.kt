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
package com.android.tools.idea.profilers

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.Project
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes

fun interface R8MappingSource {
  fun getMappings(): List<ProfilerR8MappingToken.R8Mapping>
}

/**
 * An [R8MappingSource] backed by a [Project]'s [ProfilerR8MappingToken]s.
 *
 * Queries mappings under a read action with a disposal guard. Background callers use a non-blocking read action that yields to write
 * actions; callers already holding read access run inline, and lock-free EDT callers fall back to a blocking read action.
 */
class ProjectR8MappingSource(project: Project) : R8MappingSource {
  private val projectRef = WeakReference(project)

  override fun getMappings(): List<ProfilerR8MappingToken.R8Mapping> {
    val project = projectRef.get()?.takeIf { !it.isDisposed } ?: return emptyList()
    val compute: () -> List<ProfilerR8MappingToken.R8Mapping> = {
      if (project.isDisposed) {
        emptyList()
      } else {
        ProfilerR8MappingToken.getR8Mappings(project)
      }
    }
    val app = ApplicationManager.getApplication()
    return when {
      app.isReadAccessAllowed -> compute()
      app.isDispatchThread -> runReadActionBlocking(compute)
      else -> ReadAction.nonBlocking<List<ProfilerR8MappingToken.R8Mapping>>(compute).executeSynchronously()
    }
  }
}

class MappingFilesLocator(private val source: R8MappingSource) {

  /**
   * Returns a map of package names to mapping file paths for the currently selected build variant.
   *
   * Only returns mappings from [source] that have a non-empty `applicationId` and exist on disk.
   */
  fun getMappings(): Map<String, String> {
    val validMappings =
      source.getMappings().filter {
        !it.applicationId.isNullOrEmpty() && Files.exists(it.text)
      }
    val byPackage = validMappings.groupBy { it.applicationId.orEmpty() }

    val result = mutableMapOf<String, String>()
    for ((pkg, mappings) in byPackage) {
      val chosen = mappings.maxByOrNull { getLastModifiedMillis(it.text) ?: 0L }
      if (chosen != null) {
        result[pkg] = chosen.text.toAbsolutePath().toString()
      }
    }
    return result
  }

  companion object {
    /** Returns the last-modified timestamp (epoch millis) if [path] points to an existing regular file, or null otherwise. */
    @JvmStatic
    fun getLastModifiedMillis(path: Path): Long? =
      try {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
        if (attrs.isRegularFile) attrs.lastModifiedTime().toMillis() else null
      } catch (_: IOException) {
        null
      }

    /** Returns the last-modified timestamp (epoch millis) if [path] points to an existing regular file, or null otherwise. */
    @JvmStatic
    fun getLastModifiedMillis(path: String): Long? {
      if (path.isEmpty()) return null
      return try {
        getLastModifiedMillis(Paths.get(path))
      } catch (_: InvalidPathException) {
        null
      }
    }
  }
}
