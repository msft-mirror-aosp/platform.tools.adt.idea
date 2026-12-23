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
package com.android.tools.idea.apk.viewer.gradle

import com.android.testutils.TestUtils.resolveWorkspacePath
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Checks that the Gradle test projects under `apkanalyzer/gradle/integration-tests/projects` pin their dependency versions.
 *
 * A dynamic version such as `+` resolves to the newest version in whichever repository a test runs against, so the same test project can
 * resolve to different versions under Bazel and in the IDE.
 */
class TestProjectDependencyVersionsTest {

  @Test
  fun testProjectsUseFixedDependencyVersions() {
    val projectsDir = resolveWorkspacePath("tools/adt/idea/apkanalyzer/gradle/integration-tests/projects").toFile()
    val gradleFiles =
      projectsDir.walkTopDown().filter { it.isFile && (it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts")) }.toList()
    assertThat(gradleFiles).isNotEmpty()

    val dynamicVersions = gradleFiles.flatMap { file ->
      file.readLines().mapIndexedNotNull { index, line ->
        if (hasDynamicVersion(line)) "${file.relativeTo(projectsDir)}:${index + 1}: ${line.trim()}" else null
      }
    }
    assertWithMessage("Dependencies with dynamic versions under $projectsDir").that(dynamicVersions).isEmpty()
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
