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
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.gradle.model.impl.IdeModuleSourceSetImpl
import com.android.tools.idea.gradle.model.impl.IdeModuleWellKnownSourceSet
import com.android.tools.idea.gradle.project.model.GradleAndroidModel
import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.android.tools.idea.gradle.project.sync.GradleSyncState
import com.android.tools.idea.gradle.project.sync.snapshots.PreparedTestProject
import com.android.tools.idea.gradle.project.sync.snapshots.TestProject
import com.android.tools.idea.gradle.project.sync.snapshots.TestProjectDefinition.Companion.prepareTestProject
import com.android.tools.idea.gradle.project.sync.snapshots.addClonedSiblingModule
import com.android.tools.idea.projectsystem.DependencyScopeType
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager
import com.android.tools.idea.projectsystem.getModuleSystem
import com.android.tools.idea.projectsystem.getProjectSystem
import com.android.tools.idea.projectsystem.gradle.GradleModuleSystem
import com.android.tools.idea.projectsystem.gradle.getAndroidTestModule
import com.android.tools.idea.projectsystem.gradle.getUnitTestModule
import com.android.tools.idea.startup.GradleSpecificInitializer
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.IntegrationTestEnvironmentRule
import com.android.tools.idea.testing.gradleModule
import com.android.tools.idea.util.androidFacet
import com.android.tools.idea.util.toVirtualFile
import com.google.common.truth.Expect
import com.google.common.truth.Truth.assertThat
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.BuildIssueEvent
import com.intellij.build.events.MessageEvent
import com.intellij.build.events.impl.FinishBuildEventImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.containers.ContainerUtil
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Integration tests verifying resilient sync partial project import across simple Android app, composite build, Kotlin Multiplatform, and
 * native (CMake/NDK) projects.
 */
class ResilientSyncedProjectTest {

  @get:Rule val projectRule: IntegrationTestEnvironmentRule = AndroidProjectRule.withIntegrationTestEnvironment()

  @get:Rule val expect: Expect = Expect.createAndEnableStackTrace()

  @Before
  fun setUp() {
    StudioFlags.PHASED_SYNC_ENABLED.override(true)
    StudioFlags.RESILIENT_MODEL_FETCH_ENABLED.override(true)
    GradleSpecificInitializer.initializePhasedSync()
  }

  @After
  fun tearDown() {
    StudioFlags.RESILIENT_MODEL_FETCH_ENABLED.clearOverride()
    StudioFlags.PHASED_SYNC_ENABLED.clearOverride()
    GradleSpecificInitializer.initializePhasedSync()
  }

  @Test
  fun testSimpleApplication_brokenSibling() {
    val error = "Broken model builder in :broken"
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val root = preparedProject.root
    addClonedSiblingModule(root, sourceModule = "app", newModule = "broken", newNamespace = "google.simpleapplication.broken")
    root
      .resolve("broken/build.gradle")
      .appendText(
        "\n" +
          """
          android {
            sourceSets.main.java.srcDir({ throw new RuntimeException("$error") })
          }
          """
            .trimIndent()
      )

    preparedProject.openExpectingPartialFailure { project, buildEvents ->
      verifySimpleAppImported(project, expect)
      val broken = project.gradleModule(":broken")
      expect.that(broken).named(":broken holder module").isNotNull()
      expect.that(broken?.let { GradleAndroidModel.get(it) }).named(":broken GradleAndroidModel").isNull()
      expect.assertErrorEventContaining(buildEvents, error)
    }
  }

  @Test
  fun testSimpleApplication_noVariantsSibling() {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val root = preparedProject.root
    addClonedSiblingModule(root, sourceModule = "app", newModule = "broken", newNamespace = "google.simpleapplication.broken")
    root
      .resolve("broken/build.gradle")
      .appendText(
        "\n" +
          """
          androidComponents {
            beforeVariants(selector().all()) {
              enable = false
            }
          }
          """
            .trimIndent()
      )

    preparedProject.openExpectingPartialFailure { project, buildEvents ->
      verifySimpleAppImported(project, expect)
      val broken = project.gradleModule(":broken")
      expect.that(broken).named(":broken holder module").isNotNull()
      expect.that(broken?.let { GradleAndroidModel.get(it) }).named(":broken GradleAndroidModel").isNull()
      val noVariantsIssues = buildEvents.filterIsInstance<BuildIssueEvent>().filter { it.issue.title == "No variants found for ':broken'" }
      expect.that(noVariantsIssues).named("NoVariantsFound BuildIssueEvent for :broken").isNotEmpty()
    }
  }

  @Test
  fun testCompositeBuild_brokenIncludedModule() {
    val error = "Broken model builder in TestCompositeLib3:app"
    val preparedProject = projectRule.prepareTestProject(TestProject.COMPOSITE_BUILD)
    val root = preparedProject.root
    root
      .resolve("TestCompositeLib3/app/build.gradle")
      .appendText(
        "\n" +
          """
          android {
            sourceSets.main.java.srcDir({ throw new RuntimeException("$error") })
          }
          """
            .trimIndent()
      )
    root.toVirtualFile()?.let { VfsUtilCore.processFilesRecursively(it) { true } }

    preparedProject.openExpectingPartialFailure { project, buildEvents ->
      verifyHealthyAndroidModule(project, expect, ":app", expectedApplicationId = "com.test.compositeapp")
      verifyHealthyAndroidModule(project, expect, ":lib")
      verifyHealthyAndroidModule(project, expect, ":includedLib1:app", expectedApplicationId = "com.test.composite1")
      verifyHealthyAndroidModule(project, expect, ":includedLib1:lib")
      verifyHealthyAndroidModule(project, expect, ":TestCompositeLib3:lib")
      verifyHealthyJavaModule(project, expect, ":TestCompositeLib2")
      verifyHealthyJavaModule(project, expect, ":TestCompositeLib4")
      verifyClassResolves(project, expect, ":app", "com.test.compositeapp.MainActivity")

      val broken = project.gradleModule(":TestCompositeLib3:app")
      expect.that(broken).named(":TestCompositeLib3:app holder module").isNotNull()
      expect.that(broken?.let { GradleAndroidModel.get(it) }).named(":TestCompositeLib3:app GradleAndroidModel").isNull()
      expect.assertErrorEventContaining(buildEvents, error)
    }
  }

  @Test
  fun testCompositeBuild_brokenIncludedBuild() {
    val error = "Broken included build configuration"
    val preparedProject = projectRule.prepareTestProject(TestProject.COMPOSITE_BUILD)
    val root = preparedProject.root
    val brokenBuildDir = root.resolve("BrokenCompositeLib").apply { mkdirs() }
    brokenBuildDir.resolve("settings.gradle").writeText("rootProject.name = 'BrokenCompositeLib'\n")
    brokenBuildDir.resolve("build.gradle").writeText("throw new RuntimeException(\"$error\")\n")
    root.resolve("settings.gradle").appendText("\nincludeBuild 'BrokenCompositeLib'\n")
    root.toVirtualFile()?.let { VfsUtilCore.processFilesRecursively(it) { true } }

    preparedProject.openExpectingPartialFailure { project, buildEvents ->
      // When an included build fails during configuration, Gradle's root IdeaProject model also fails, while every healthy included build
      // still produces its own IdeaProject and imports completely.
      verifyHealthyAndroidModule(project, expect, ":includedLib1:app", expectedApplicationId = "com.test.composite1")
      verifyHealthyAndroidModule(project, expect, ":includedLib1:lib")
      verifyHealthyAndroidModule(project, expect, ":TestCompositeLib3:app", expectedApplicationId = "com.test.composite3")
      verifyHealthyAndroidModule(project, expect, ":TestCompositeLib3:lib")
      verifyHealthyJavaModule(project, expect, ":TestCompositeLib2")
      verifyHealthyJavaModule(project, expect, ":TestCompositeLib4")
      verifyClassResolves(project, expect, ":includedLib1:app", "com.test.composite1.MainActivity")
      expect.assertErrorEventContaining(buildEvents, error)
    }
  }

  @Test
  fun testAndroidKotlinMultiplatform_brokenModule() {
    val preparedProject = projectRule.prepareTestProject(TestProject.ANDROID_KOTLIN_MULTIPLATFORM)
    val root = preparedProject.root
    root
      .resolve("app/build.gradle.kts")
      .appendText(
        "\n" +
          """
          androidComponents {
            beforeVariants(selector().all()) { variantBuilder ->
              variantBuilder.enable = false
            }
          }
          """
            .trimIndent()
      )
    root.toVirtualFile()?.let { VfsUtilCore.processFilesRecursively(it) { true } }

    preparedProject.openExpectingPartialFailure { project, buildEvents ->
      verifyHealthyAndroidModule(project, expect, ":androidLib")
      verifyClassResolves(project, expect, ":androidLib", "com.example.androidlib.AndroidLib")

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
      val noVariantsIssues = buildEvents.filterIsInstance<BuildIssueEvent>().filter { it.issue.title == "No variants found for ':app'" }
      expect.that(noVariantsIssues).named("NoVariantsFound BuildIssueEvent for :app").isNotEmpty()
    }
  }

  @Test
  fun testBasicCmakeApp_brokenNativeSibling() {
    val error = "Broken native sibling model builder in :broken"
    val preparedProject = projectRule.prepareTestProject(TestProject.BASIC_CMAKE_APP)
    val root = preparedProject.root
    addClonedSiblingModule(
      root,
      sourceModule = "app",
      newModule = "broken",
      newNamespace = "com.example.basiccmakeapp.broken",
    )
    root
      .resolve("broken/build.gradle")
      .appendText(
        "\n" +
          """
          android {
            sourceSets.main.java.srcDir({ throw new RuntimeException("$error") })
          }
          """
            .trimIndent()
      )

    preparedProject.openExpectingPartialFailure { project, buildEvents ->
      val appModule =
        verifyHealthyAndroidModule(
          project,
          expect,
          ":app",
          expectedApplicationId = "com.example.basiccmakeapp.whose.name.is.at.least.seventy.characters.long",
        )
      verifyClassResolves(project, expect, ":app", "com.example.basiccmakeapp.MainActivity")

      val appNdkModel = appModule?.let { NdkModuleModel.get(it) }
      expect.that(appNdkModel).named(":app NdkModuleModel").isNotNull()
      expect.that(appNdkModel?.selectedVariant).named(":app NdkModuleModel.selectedVariant").isEqualTo("debug")
      expect.that(appNdkModel?.selectedAbi).named(":app NdkModuleModel.selectedAbi").isEqualTo("x86")

      // Under phased sync, :app imports both Android and NDK models while :broken fails.
      val brokenModule = project.gradleModule(":broken")
      expect.that(brokenModule).named(":broken holder module").isNotNull()
      expect.that(brokenModule?.let { GradleAndroidModel.get(it) }).named(":broken GradleAndroidModel").isNull()
      expect.that(brokenModule?.let { NdkModuleModel.get(it) }).named(":broken NdkModuleModel").isNull()
      expect.assertErrorEventContaining(buildEvents, error)
    }
  }

  private fun PreparedTestProject.openExpectingPartialFailure(body: (project: Project, buildEvents: List<BuildEvent>) -> Unit) {
    val buildEvents = ContainerUtil.createConcurrentList<BuildEvent>()
    val finishBuildEventLatch = CountDownLatch(1)
    open(
      updateOptions = {
        it.copy(
          disableForcedAgpUpgradeDialog = true,
          disableKtsRelatedIndexing = true,
          verifyOpened = { project ->
            assertThat(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue()
            assertThat(project.getProjectSystem().getSyncManager().getLastSyncResult())
              .isEqualTo(ProjectSystemSyncManager.SyncResult.FAILURE)
          },
          syncExceptionHandler = {},
          syncViewEventHandler = { event ->
            buildEvents.add(event)
            if (event is FinishBuildEventImpl) {
              finishBuildEventLatch.countDown()
            }
          },
        )
      }
    ) { project ->
      assertThat(finishBuildEventLatch.await(10, TimeUnit.SECONDS)).isTrue()
      expect.that(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue()
      expect.that(project.getProjectSystem().getSyncManager().getLastSyncResult()).isEqualTo(ProjectSystemSyncManager.SyncResult.FAILURE)
      body(project, buildEvents.toList())
    }
  }
}

private fun verifySimpleAppImported(project: Project, expect: Expect) {
  val app = verifyHealthyAndroidModule(project, expect, ":app", expectedApplicationId = "google.simpleapplication") ?: return
  expect.that(app.getUnitTestModule()).named(":app.unitTest").isNotNull()
  expect.that(app.getAndroidTestModule()).named(":app.androidTest").isNotNull()
  val moduleSystem = app.getModuleSystem() as? GradleModuleSystem
  expect
    .that(moduleSystem?.getResolvedDependency(WellKnownMavenArtifactId.GUAVA_GUAVA.getModule(), DependencyScopeType.MAIN))
    .named(":app guava dependency")
    .isNotNull()
  verifyClassResolves(project, expect, ":app", "google.simpleapplication.MyActivity")
}

private fun verifyHealthyAndroidModule(
  project: Project,
  expect: Expect,
  gradlePath: String,
  expectedApplicationId: String? = null,
): Module? {
  val holder = project.gradleModule(gradlePath)
  expect.that(holder).named("$gradlePath holder module").isNotNull()
  if (holder == null) return null

  expect.that(holder.androidFacet).named("$gradlePath AndroidFacet").isNotNull()
  val androidModel = GradleAndroidModel.get(holder)
  expect.that(androidModel).named("$gradlePath GradleAndroidModel").isNotNull()
  if (expectedApplicationId != null) {
    expect.that(androidModel?.applicationId).named("$gradlePath applicationId").isEqualTo(expectedApplicationId)
  }

  val mainModule = project.gradleModule(gradlePath, IdeModuleWellKnownSourceSet.MAIN)
  expect.that(mainModule).named("$gradlePath.main").isNotNull()
  if (mainModule != null) {
    expect.that(ModuleRootManager.getInstance(mainModule).sourceRoots).named("$gradlePath.main sourceRoots").isNotEmpty()
  }
  return holder
}

private fun verifyHealthyJavaModule(project: Project, expect: Expect, gradlePath: String) {
  val holder = project.gradleModule(gradlePath)
  expect.that(holder).named("$gradlePath holder module").isNotNull()
  val mainModule = project.gradleModule(gradlePath, IdeModuleWellKnownSourceSet.MAIN)
  expect.that(mainModule).named("$gradlePath.main").isNotNull()
  if (mainModule != null) {
    expect.that(ModuleRootManager.getInstance(mainModule).sourceRoots).named("$gradlePath.main sourceRoots").isNotEmpty()
  }
}

private fun verifyClassResolves(project: Project, expect: Expect, gradlePath: String, fqName: String) {
  val mainModule = project.gradleModule(gradlePath, IdeModuleWellKnownSourceSet.MAIN) ?: return
  val psiClass = runReadAction { JavaPsiFacade.getInstance(project).findClass(fqName, GlobalSearchScope.moduleScope(mainModule)) }
  expect.that(psiClass).named("PSI class $fqName in $gradlePath").isNotNull()
}

private fun Expect.assertErrorEventContaining(buildEvents: List<BuildEvent>, expectedText: String) {
  val matchingErrors =
    buildEvents.filterIsInstance<MessageEvent>().filter { event ->
      event.kind == MessageEvent.Kind.ERROR && (event.message.contains(expectedText) || event.description?.contains(expectedText) == true)
    }
  that(matchingErrors).named("ERROR BuildEvents containing '$expectedText'").isNotEmpty()
}
