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
package com.android.tools.idea.gradle.project.sync.perf

import com.android.testutils.TestUtils.resolveWorkspacePath
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks that the Gradle test projects under `sync-perf-tests/testData/projects` pin their dependency versions.
 *
 * A dynamic version such as `+` resolves to the newest version in whichever repository a test runs against, so the same test project can
 * resolve to different versions under Bazel and in the IDE.
 *
 * The Dolphin project is skipped: its sources are unzipped from prebuilts into this directory when the Dolphin tests run.
 */
class TestProjectDependencyVersionsTest {

  @Test
  fun testProjectsUseFixedDependencyVersions() {
    val testDataDir = resolveWorkspacePath("tools/adt/idea/sync-perf-tests/testData").toFile()
    val projectsDir = File(testDataDir, "projects")
    val dolphinDir = File(testDataDir, TestProjectPaths.DOLPHIN_PROJECT_ROOT)
    val gradleFiles =
      projectsDir
        .walkTopDown()
        .onEnter { it != dolphinDir }
        .filter { it.isFile && (it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts")) }
        .toList()
    assertTrue("No Gradle files under $projectsDir", gradleFiles.isNotEmpty())

    val dynamicVersions = gradleFiles.flatMap { file ->
      file.readLines().mapIndexedNotNull { index, line ->
        if (hasDynamicVersion(line)) "${file.relativeTo(projectsDir)}:${index + 1}: ${line.trim()}" else null
      }
    }
    assertEquals("Dependencies with dynamic versions under $projectsDir", emptyList<String>(), dynamicVersions)
  }

  private fun hasDynamicVersion(line: String): Boolean =
    COORDINATES.findAll(line).any { match ->
      val version = match.groupValues[1]
      version.endsWith("+") || version.startsWith("latest.")
    }

  private companion object {
    /** Matches a quoted `group:name:version` coordinate and captures its version. */
    val COORDINATES = Regex("""["'][^"':\s]+:[^"':\s]+:([^"':\s]+)["']""")
  }
}
