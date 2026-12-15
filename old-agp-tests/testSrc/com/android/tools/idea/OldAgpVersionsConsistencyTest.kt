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
package com.android.tools.idea

import com.android.tools.idea.testing.AgpVersionSoftwareEnvironmentDescriptor
import org.junit.Assert.fail
import org.junit.Test

/**
 * Verifies bidirectional set equality between non-current [AgpVersionSoftwareEnvironmentDescriptor] `(agpVersion, gradleVersion)` pairs and
 * the targets declared in `old-agp-tests/BUILD` `tests_list`.
 *
 * Prevents silent drift where an AGP version descriptor is added (or its Gradle version changed) without a matching `OldAgpTests` Bazel
 * target.
 */
class OldAgpVersionsConsistencyTest {

  @Test
  fun testDescriptorsMatchOldAgpTestTargets() {
    val rawTargets =
      System.getProperty("agp.gradle.version.pair.targets") ?: error("Missing required system property: agp.gradle.version.pair.targets")

    val targetPairs =
      rawTargets
        .split(":")
        .filter { it.isNotBlank() }
        .map { entry ->
          val parts = entry.split("@")
          require(parts.size == 2) { "Expected agp@gradle pair, got: $entry" }
          parts[0] to parts[1]
        }
        .toSet()

    val descriptorPairs =
      AgpVersionSoftwareEnvironmentDescriptor.entries
        .filter { it.agpVersion != null }
        .map { it.agpVersion!! to (it.gradleVersion ?: "LATEST") }
        .toSet()

    val missingFromBuild = (descriptorPairs - targetPairs).sortedBy { it.first }
    val extraInBuild = (targetPairs - descriptorPairs).sortedBy { it.first }

    if (missingFromBuild.isNotEmpty() || extraInBuild.isNotEmpty()) {
      val message = buildString {
        appendLine("Mismatch between AgpVersionSoftwareEnvironmentDescriptor and old-agp-tests/BUILD tests_list:")
        if (missingFromBuild.isNotEmpty()) {
          appendLine("  Present in AgpVersionSoftwareEnvironmentDescriptor but missing from old-agp-tests/BUILD tests_list:")
          missingFromBuild.forEach { (agp, gradle) -> appendLine("    - AGP $agp @ Gradle $gradle") }
        }
        if (extraInBuild.isNotEmpty()) {
          appendLine("  Present in old-agp-tests/BUILD tests_list but missing from AgpVersionSoftwareEnvironmentDescriptor:")
          extraInBuild.forEach { (agp, gradle) -> appendLine("    - AGP $agp @ Gradle $gradle") }
        }
        appendLine("Update old-agp-tests/BUILD tests_list to match AgpVersionSoftwareEnvironmentDescriptor.")
      }
      fail(message)
    }
  }
}
