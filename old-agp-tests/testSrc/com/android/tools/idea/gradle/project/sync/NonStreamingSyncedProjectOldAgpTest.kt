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
package com.android.tools.idea.gradle.project.sync

import com.android.testutils.junit4.OldAgpTest
import com.android.tools.idea.gradle.project.model.GradleAndroidModel
import com.android.tools.idea.gradle.project.sync.snapshots.PartialSyncIntegrationTestBase
import com.android.tools.idea.testing.AgpVersionSoftwareEnvironmentDescriptor.AGP_83
import com.android.tools.idea.testing.gradleModule
import org.junit.Test

/**
 * Verifies pre-streaming Gradle sync behavior on AGP 8.3 / Gradle 8.4 (below Gradle 8.6 where IntelliJ's streaming phased model fetching
 * activates) with default Studio flags.
 *
 * Covers the core non-project-type-specific failure scenarios to contrast legacy non-streaming failure state (no mid-sync phase commits)
 * with [PhasedNonResilientSyncedProjectOldAgpTest] (Gradle 9.6 / AGP 9.4) and [ResilientSyncedProjectTest] (Gradle >= 9.7 / AGP current).
 */
@OldAgpTest(agpVersions = ["8.3.1"], gradleVersions = ["8.4"])
class NonStreamingSyncedProjectOldAgpTest : PartialSyncIntegrationTestBase(agpVersion = AGP_83) {

  @Test
  fun testSimpleApplication_brokenSibling() {
    val error = "Broken model builder in :broken"
    prepareSimpleAppWithBrokenSibling(error).openExpectingSyncSuccessWithExceptionIssue { project ->
      verifySimpleAppImported(project)
      val broken = project.gradleModule(":broken")
      expect.that(broken).named(":broken holder module").isNotNull()
      expect.that(broken?.let { GradleAndroidModel.get(it) }).named(":broken GradleAndroidModel").isNull()
      expect.assertExceptionSyncIssueContaining(broken, error)
    }
  }

  @Test
  fun testSimpleApplication_brokenDependencyPhaseSibling() {
    val error = "Broken dependency resolution in :broken"
    // Without streaming model fetching (Gradle < 8.6), intermediate phases inside buildFinished are not streamed to the IDE before
    // PhasedSyncAdditionalModelProvider throws "No fetched variants found for :broken", leaving zero modules.
    prepareSimpleAppWithBrokenDependencyPhaseSibling(error).openExpectingNonResilientSyncFailure { project ->
      verifyModulesWithoutAndroidModels(project, emptyList())
      assertFailureReported("No fetched variants found for :broken")
    }
  }

  @Test
  fun testSimpleApplication_noVariantsSibling() {
    // PhasedSyncProjectModelProvider returns AndroidSyncException in the action result (rather than aborting buildFinished mid-flight), so
    // non-streaming batch phase delivery commits non-Android holder modules before AndroidGradleProjectResolver throws NoVariantsFound.
    prepareSimpleAppWithNoVariantsSibling().openExpectingNonResilientSyncFailure { project ->
      verifyModulesWithoutAndroidModels(project, listOf("<root>", ".app", ".broken"))
      assertFailureReported("No variants found for ':broken'")
    }
  }

  @Test
  fun testCompositeBuild_brokenIncludedModule() {
    val error = "Broken model builder in TestCompositeLib3:app"
    prepareCompositeBuildWithBrokenIncludedModule(error).openExpectingSyncSuccessWithExceptionIssue { project ->
      verifyHealthyAndroidModule(project, ":app", expectedApplicationId = "com.test.compositeapp")
      verifyHealthyAndroidModule(project, ":lib")
      verifyHealthyAndroidModule(project, ":includedLib1:app", expectedApplicationId = "com.test.composite1")
      verifyHealthyAndroidModule(project, ":includedLib1:lib")
      verifyHealthyAndroidModule(project, ":TestCompositeLib3:lib")
      verifyHealthyJavaModule(project, ":TestCompositeLib2")
      verifyHealthyJavaModule(project, ":TestCompositeLib4")

      val broken = project.gradleModule(":TestCompositeLib3:app")
      expect.that(broken).named(":TestCompositeLib3:app holder module").isNotNull()
      expect.that(broken?.let { GradleAndroidModel.get(it) }).named(":TestCompositeLib3:app GradleAndroidModel").isNull()
      expect.assertExceptionSyncIssueContaining(broken, error)
    }
  }

  @Test
  fun testCompositeBuild_brokenIncludedBuild() {
    val error = "Broken included build configuration"
    // Without streaming model fetching (Gradle < 8.6), PROJECT_LOADED_PHASE does not stream before configuration fails, leaving the
    // pre-existing unlinked root module intact without Android facets or models.
    prepareCompositeBuildWithBrokenIncludedBuild(error).openExpectingNonResilientSyncFailure { project ->
      verifyModulesWithoutAndroidModels(project, listOf("<root>"))
      assertFailureReported(error)
    }
  }
}
