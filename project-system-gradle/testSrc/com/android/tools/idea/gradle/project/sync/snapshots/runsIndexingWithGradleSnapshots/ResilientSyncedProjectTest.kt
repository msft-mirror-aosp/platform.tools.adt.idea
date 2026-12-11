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
package com.android.tools.idea.gradle.project.sync.snapshots.runsIndexingWithGradleSnapshots

import com.android.ide.common.repository.WellKnownMavenArtifactId
import com.android.tools.idea.gradle.model.impl.IdeModuleSourceSetImpl
import com.android.tools.idea.gradle.project.model.GradleAndroidModel
import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.android.tools.idea.gradle.project.sync.internal.dumpProject
import com.android.tools.idea.gradle.project.sync.snapshots.PartialSyncIntegrationTestBase
import com.android.tools.idea.gradle.project.sync.snapshots.PreparedTestProject
import com.android.tools.idea.projectsystem.DependencyScopeType
import com.android.tools.idea.projectsystem.getModuleSystem
import com.android.tools.idea.projectsystem.gradle.GradleModuleSystem
import com.android.tools.idea.testing.AgpVersionSoftwareEnvironmentDescriptor.Companion.AGP_CURRENT
import com.android.tools.idea.testing.SnapshotComparisonTest
import com.android.tools.idea.testing.assertIsEqualToSnapshot
import com.android.tools.idea.testing.gradleModule
import com.android.tools.idea.testing.saveAndDump
import com.android.tools.idea.util.androidFacet
import com.intellij.openapi.project.Project
import com.intellij.testFramework.runInEdtAndWait
import org.junit.Test

/**
 * Integration tests verifying resilient + phased sync partial project import and Project Structure snapshots on [AGP_CURRENT] (Gradle >=
 * 9.7) with default Studio flags (no flag overrides).
 *
 * Pre-resilient (phased-only on Gradle 9.6 / AGP 9.4) and pre-streaming (Gradle 8.4 / AGP 8.3) counterparts live in `old-agp-tests`.
 */
class ResilientSyncedProjectTest : PartialSyncIntegrationTestBase(agpVersion = AGP_CURRENT), SnapshotComparisonTest {

  override val snapshotDirectoryWorkspaceRelativePath: String = "tools/adt/idea/android/testData/snapshots/resilientSyncedProjects"

  override val snapshotSuffixes: List<String> = listOf("")

  override fun getName(): String = nameRule.methodName

  private fun PreparedTestProject.openExpectingResilientSyncFailure(body: SyncFailureContext.(project: Project) -> Unit) {
    openExpectingSyncFailure { project ->
      assertPartialResolutionException()
      body(project)
      val dump = project.saveAndDump(ignoreModuleFileAndType = true) { p, dumper -> runInEdtAndWait { dumper.dumpProject(p) } }
      assertIsEqualToSnapshot(dump)
    }
  }

  @Test
  fun testSimpleApplication_brokenSibling() {
    val error = "Broken model builder in :broken"
    prepareSimpleAppWithBrokenSibling(error).openExpectingResilientSyncFailure { project ->
      verifySimpleAppImported(project)
      val broken = project.gradleModule(":broken")
      expect.that(broken).named(":broken holder module").isNotNull()
      expect.that(broken?.let { GradleAndroidModel.get(it) }).named(":broken GradleAndroidModel").isNull()
      assertErrorEventContaining(error)
    }
  }

  @Test
  fun testSimpleApplication_brokenDependencyPhaseSibling() {
    val error = "Broken dependency resolution in :broken"
    prepareSimpleAppWithBrokenDependencyPhaseSibling(error).openExpectingResilientSyncFailure { project ->
      verifySimpleAppImported(project)
      // :broken succeeded in SOURCE_SET_MODEL_PHASE (core model, facet & source sets) but failed in DEPENDENCY_MODEL_PHASE.
      val broken = verifyHealthyAndroidModule(project, ":broken", expectedApplicationId = "google.simpleapplication.broken")
      val brokenModuleSystem = broken?.getModuleSystem() as? GradleModuleSystem
      expect
        .that(brokenModuleSystem?.getResolvedDependency(WellKnownMavenArtifactId.GUAVA_GUAVA.getModule(), DependencyScopeType.MAIN))
        .named(":broken guava dependency")
        .isNull()
      assertErrorEventContaining(error)
    }
  }

  @Test
  fun testSimpleApplication_noVariantsSibling() {
    prepareSimpleAppWithNoVariantsSibling().openExpectingResilientSyncFailure { project ->
      verifySimpleAppImported(project)
      val broken = project.gradleModule(":broken")
      expect.that(broken).named(":broken holder module").isNotNull()
      expect.that(broken?.let { GradleAndroidModel.get(it) }).named(":broken GradleAndroidModel").isNull()
      assertBuildIssueWithTitle("No variants found for ':broken'")
    }
  }

  @Test
  fun testCompositeBuild_brokenIncludedModule() {
    val error = "Broken model builder in TestCompositeLib3:app"
    prepareCompositeBuildWithBrokenIncludedModule(error).openExpectingResilientSyncFailure { project ->
      verifyHealthyAndroidModule(project, ":app", expectedApplicationId = "com.test.compositeapp")
      verifyHealthyAndroidModule(project, ":lib")
      verifyHealthyAndroidModule(project, ":includedLib1:app", expectedApplicationId = "com.test.composite1")
      verifyHealthyAndroidModule(project, ":includedLib1:lib")
      verifyHealthyAndroidModule(project, ":TestCompositeLib3:lib")
      verifyHealthyJavaModule(project, ":TestCompositeLib2")
      verifyHealthyJavaModule(project, ":TestCompositeLib4")
      verifyClassResolves(project, ":app", "com.test.compositeapp.MainActivity")

      val broken = project.gradleModule(":TestCompositeLib3:app")
      expect.that(broken).named(":TestCompositeLib3:app holder module").isNotNull()
      expect.that(broken?.let { GradleAndroidModel.get(it) }).named(":TestCompositeLib3:app GradleAndroidModel").isNull()
      assertErrorEventContaining(error)
    }
  }

  @Test
  fun testCompositeBuild_brokenIncludedBuild() {
    val error = "Broken included build configuration"
    prepareCompositeBuildWithBrokenIncludedBuild(error).openExpectingResilientSyncFailure { project ->
      // When an included build fails during configuration, Gradle's root IdeaProject model also fails, while every healthy included build
      // still produces its own IdeaProject and imports completely.
      verifyHealthyAndroidModule(project, ":includedLib1:app", expectedApplicationId = "com.test.composite1")
      verifyHealthyAndroidModule(project, ":includedLib1:lib")
      verifyHealthyAndroidModule(project, ":TestCompositeLib3:app", expectedApplicationId = "com.test.composite3")
      verifyHealthyAndroidModule(project, ":TestCompositeLib3:lib")
      verifyHealthyJavaModule(project, ":TestCompositeLib2")
      verifyHealthyJavaModule(project, ":TestCompositeLib4")
      verifyClassResolves(project, ":includedLib1:app", "com.test.composite1.MainActivity")
      assertErrorEventContaining(error)
    }
  }

  @Test
  fun testAndroidKotlinMultiplatform_brokenModule() {
    prepareAndroidKmpWithBrokenApp().openExpectingResilientSyncFailure { project ->
      verifyHealthyAndroidModule(project, ":androidLib")
      verifyClassResolves(project, ":androidLib", "com.example.androidlib.AndroidLib")

      val kmpFirstLib = project.gradleModule(":kmpFirstLib")
      expect.that(kmpFirstLib).named(":kmpFirstLib holder module").isNotNull()
      expect.that(kmpFirstLib?.androidFacet).named(":kmpFirstLib AndroidFacet").isNotNull()
      expect.that(kmpFirstLib?.let { GradleAndroidModel.get(it) }).named(":kmpFirstLib GradleAndroidModel").isNotNull()
      expect
        .that(project.gradleModule(":kmpFirstLib", IdeModuleSourceSetImpl.wellKnownOrCreate("androidMain")))
        .named(":kmpFirstLib.androidMain")
        .isNotNull()
      expect
        .that(project.gradleModule(":kmpFirstLib", IdeModuleSourceSetImpl.wellKnownOrCreate("commonMain")))
        .named(":kmpFirstLib.commonMain")
        .isNotNull()

      val kmpSecondLib = project.gradleModule(":kmpSecondLib")
      expect.that(kmpSecondLib).named(":kmpSecondLib holder module").isNotNull()
      expect.that(kmpSecondLib?.let { GradleAndroidModel.get(it) }).named(":kmpSecondLib GradleAndroidModel").isNotNull()
      expect
        .that(project.gradleModule(":kmpSecondLib", IdeModuleSourceSetImpl.wellKnownOrCreate("jvmMain")))
        .named(":kmpSecondLib.jvmMain")
        .isNotNull()

      expect
        .that(project.gradleModule(":kmpJvmOnly", IdeModuleSourceSetImpl.wellKnownOrCreate("jvmMain")))
        .named(":kmpJvmOnly.jvmMain")
        .isNotNull()

      val buildLogicLib = project.gradleModule(":build-logic:lib-foo")
      expect.that(buildLogicLib).named(":build-logic:lib-foo holder module").isNotNull()
      expect.that(buildLogicLib?.let { GradleAndroidModel.get(it) }).named(":build-logic:lib-foo GradleAndroidModel").isNotNull()

      val brokenApp = project.gradleModule(":app")
      expect.that(brokenApp).named(":app holder module").isNotNull()
      expect.that(brokenApp?.let { GradleAndroidModel.get(it) }).named(":app GradleAndroidModel").isNull()
      assertBuildIssueWithTitle("No variants found for ':app'")
    }
  }

  @Test
  fun testBasicCmakeApp_brokenNativeSibling() {
    val error = "Broken native sibling model builder in :broken"
    prepareBasicCmakeAppWithBrokenNativeSibling(error).openExpectingResilientSyncFailure { project ->
      val appModule =
        verifyHealthyAndroidModule(
          project,
          ":app",
          expectedApplicationId = "com.example.basiccmakeapp.whose.name.is.at.least.seventy.characters.long",
        )
      verifyClassResolves(project, ":app", "com.example.basiccmakeapp.MainActivity")

      val appNdkModel = appModule?.let { NdkModuleModel.get(it) }
      expect.that(appNdkModel).named(":app NdkModuleModel").isNotNull()
      expect.that(appNdkModel?.selectedVariant).named(":app NdkModuleModel.selectedVariant").isEqualTo("debug")
      expect.that(appNdkModel?.selectedAbi).named(":app NdkModuleModel.selectedAbi").isEqualTo("x86")

      // Under phased sync, :app imports both Android and NDK models while :broken fails.
      val brokenModule = project.gradleModule(":broken")
      expect.that(brokenModule).named(":broken holder module").isNotNull()
      expect.that(brokenModule?.let { GradleAndroidModel.get(it) }).named(":broken GradleAndroidModel").isNull()
      expect.that(brokenModule?.let { NdkModuleModel.get(it) }).named(":broken NdkModuleModel").isNull()
      assertErrorEventContaining(error)
    }
  }
}
