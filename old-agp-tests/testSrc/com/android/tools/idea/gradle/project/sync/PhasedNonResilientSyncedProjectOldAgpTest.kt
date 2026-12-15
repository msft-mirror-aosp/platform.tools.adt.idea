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
import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.android.tools.idea.gradle.project.sync.snapshots.PartialSyncIntegrationTestBase
import com.android.tools.idea.testing.AgpVersionSoftwareEnvironmentDescriptor.AGP_9_4
import com.android.tools.idea.testing.gradleModule
import com.android.tools.idea.util.androidFacet
import com.intellij.openapi.module.ModuleManager
import org.jetbrains.plugins.gradle.execution.build.CachedModuleDataFinder
import org.junit.Test

/**
 * Verifies phased + streaming sync behavior on AGP 9.4 / Gradle 9.6.0 (just below Gradle 9.7 where resilient model fetch activates) with
 * default Studio flags.
 *
 * Documents the partial import state phased sync alone produces, alongside [ResilientSyncedProjectTest] (AGP current / Gradle >= 9.7) and
 * [NonStreamingSyncedProjectOldAgpTest] (AGP 8.3 / Gradle 8.4).
 */
@OldAgpTest(agpVersions = ["9.4.0"], gradleVersions = ["9.6.0"])
class PhasedNonResilientSyncedProjectOldAgpTest : PartialSyncIntegrationTestBase(agpVersion = AGP_9_4) {

  @Test
  fun testSimpleApplication_brokenSibling() {
    val error = "Broken model builder in :broken"
    // PhasedSyncProjectModelProvider catches non-AndroidSyncException model-builder failures per module into TYPE_EXCEPTION SyncIssues,
    // completing sync as SUCCESS while :app still imports and :broken stays a non-Android holder.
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
    // When resilient sync is off, PhasedSyncDependencyModelProvider rethrows :broken's dependency-resolution failure before
    // ProjectDataManager.importData runs. Earlier streamed phases stay committed in WSM, while CachedModuleDataFinder remains empty.
    prepareSimpleAppWithBrokenDependencyPhaseSibling(error).openExpectingNonResilientSyncFailure { project ->
      expect
        .that(relativeModuleNames(project))
        .named("modules")
        .containsExactly(
          "<root>",
          ".app",
          ".app.androidTest",
          ".app.main",
          ".app.unitTest",
          ".broken",
          ".broken.androidTest",
          ".broken.main",
          ".broken.unitTest",
        )
      val wsmApp = ModuleManager.getInstance(project).findModuleByName("${project.name}.app")
      expect.that(wsmApp).named(":app WSM module").isNotNull()
      @Suppress("UnstableApiUsage")
      expect.that(wsmApp?.let { CachedModuleDataFinder.getGradleModuleData(it) }).named(":app via CachedModuleDataFinder").isNull()
      expect.that(wsmApp?.androidFacet).named(":app WSM AndroidFacet").isNotNull()
      expect.that(wsmApp?.let { GradleAndroidModel.get(it) }).named(":app WSM GradleAndroidModel").isNotNull()
      val wsmBroken = ModuleManager.getInstance(project).findModuleByName("${project.name}.broken")
      expect.that(wsmBroken?.androidFacet).named(":broken WSM AndroidFacet").isNotNull()
      expect.that(wsmBroken?.let { GradleAndroidModel.get(it) }).named(":broken WSM GradleAndroidModel").isNotNull()
      assertFailureReported(error)
    }
  }

  @Test
  fun testSimpleApplication_noVariantsSibling() {
    // AndroidSyncException aborts PhasedSyncProjectModelProvider; INITIAL_MODEL_PHASE already committed non-Android holder modules only.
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
    // Configuration failure aborts before INITIAL_MODEL_PHASE commits any modules.
    prepareCompositeBuildWithBrokenIncludedBuild(error).openExpectingNonResilientSyncFailure { project ->
      verifyModulesWithoutAndroidModels(project, emptyList())
      assertFailureReported(error)
    }
  }

  @Test
  fun testAndroidKotlinMultiplatform_brokenModule() {
    // AndroidSyncException aborts Android SOURCE_SET_MODEL_PHASE; INITIAL_MODEL_PHASE + JVM source-set contributors already committed
    // holder modules and non-Android JVM source sets, while no Android facets or models exist anywhere.
    prepareAndroidKmpWithBrokenApp().openExpectingNonResilientSyncFailure { project ->
      verifyModulesWithoutAndroidModels(
        project,
        listOf(
          "Kotlin_Multiplatform",
          "Kotlin_Multiplatform.androidLib",
          "Kotlin_Multiplatform.app",
          "Kotlin_Multiplatform.kmpFirstLib",
          "Kotlin_Multiplatform.kmpJvmOnly",
          "Kotlin_Multiplatform.kmpJvmOnly.jvmMain",
          "Kotlin_Multiplatform.kmpJvmOnly.jvmTest",
          "Kotlin_Multiplatform.kmpSecondLib",
          "Kotlin_Multiplatform.kmpSecondLib.jvmMain",
          "Kotlin_Multiplatform.kmpSecondLib.jvmTest",
          "build-logic",
          "build-logic.lib-foo",
        ),
      )
      assertFailureReported("No variants found for ':app'")
    }
  }

  @Test
  fun testBasicCmakeApp_brokenNativeSibling() {
    val error = "Broken native sibling model builder in :broken"
    prepareBasicCmakeAppWithBrokenNativeSibling(error).openExpectingSyncSuccessWithExceptionIssue { project ->
      val appModule =
        verifyHealthyAndroidModule(
          project,
          ":app",
          expectedApplicationId = "com.example.basiccmakeapp.whose.name.is.at.least.seventy.characters.long",
        )
      val appNdkModel = appModule?.let { NdkModuleModel.get(it) }
      expect.that(appNdkModel).named(":app NdkModuleModel").isNotNull()
      expect.that(appNdkModel?.selectedVariant).named(":app NdkModuleModel.selectedVariant").isEqualTo("debug")
      expect.that(appNdkModel?.selectedAbi).named(":app NdkModuleModel.selectedAbi").isEqualTo("x86")

      val brokenModule = project.gradleModule(":broken")
      expect.that(brokenModule).named(":broken holder module").isNotNull()
      expect.that(brokenModule?.let { GradleAndroidModel.get(it) }).named(":broken GradleAndroidModel").isNull()
      expect.that(brokenModule?.let { NdkModuleModel.get(it) }).named(":broken NdkModuleModel").isNull()
      expect.assertExceptionSyncIssueContaining(brokenModule, error)
    }
  }
}
