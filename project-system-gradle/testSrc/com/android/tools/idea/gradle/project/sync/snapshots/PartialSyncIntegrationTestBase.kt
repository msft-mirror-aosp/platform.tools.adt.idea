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
@file:Suppress("UnstableApiUsage")

package com.android.tools.idea.gradle.project.sync.snapshots

import com.android.ide.common.repository.WellKnownMavenArtifactId
import com.android.tools.idea.gradle.model.IdeSyncIssue
import com.android.tools.idea.gradle.model.impl.IdeModuleWellKnownSourceSet
import com.android.tools.idea.gradle.project.model.GradleAndroidModel
import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.android.tools.idea.gradle.project.sync.GradleSyncState
import com.android.tools.idea.gradle.project.sync.issues.SyncIssues.Companion.syncIssues
import com.android.tools.idea.gradle.project.sync.snapshots.TestProjectDefinition.Companion.prepareTestProject
import com.android.tools.idea.projectsystem.DependencyScopeType
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager
import com.android.tools.idea.projectsystem.getModuleSystem
import com.android.tools.idea.projectsystem.getProjectSystem
import com.android.tools.idea.projectsystem.gradle.GradleModuleSystem
import com.android.tools.idea.projectsystem.gradle.getAndroidTestModule
import com.android.tools.idea.projectsystem.gradle.getUnitTestModule
import com.android.tools.idea.testing.AgpVersionSoftwareEnvironmentDescriptor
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
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemPartialResolutionException
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.containers.ContainerUtil
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.rules.TestName

/**
 * Shared base for integration tests comparing partial/failed Gradle sync behavior across real AGP/Gradle version tiers without manipulating
 * feature flags:
 * - Current AGP + Gradle >= 9.7: phased + streaming + resilient sync (with Project Structure snapshots)
 * - Older AGP + Gradle in [8.6, 9.7): phased + streaming sync without resilient model fetch
 * - Older AGP + Gradle < 8.6: non-streaming sync (no mid-sync phase commits before failure)
 */
abstract class PartialSyncIntegrationTestBase(protected val agpVersion: AgpVersionSoftwareEnvironmentDescriptor) {

  @get:Rule val nameRule: TestName = TestName()

  @get:Rule val projectRule: IntegrationTestEnvironmentRule = AndroidProjectRule.withIntegrationTestEnvironment()

  @get:Rule val expect: Expect = Expect.createAndEnableStackTrace()

  protected fun prepareSimpleAppWithBrokenSibling(error: String): PreparedTestProject {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION, agpVersion = agpVersion)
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
    return preparedProject
  }

  protected fun prepareSimpleAppWithBrokenDependencyPhaseSibling(error: String): PreparedTestProject {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION, agpVersion = agpVersion)
    val root = preparedProject.root
    addClonedSiblingModule(root, sourceModule = "app", newModule = "broken", newNamespace = "google.simpleapplication.broken")
    root
      .resolve("broken/build.gradle")
      .appendText(
        "\n" +
          """
          configurations.configureEach { config ->
            if (config.name.contains("CompileClasspath") || config.name.contains("RuntimeClasspath")) {
              config.incoming.beforeResolve {
                throw new RuntimeException("$error")
              }
            }
          }
          """
            .trimIndent()
      )
    return preparedProject
  }

  protected fun prepareSimpleAppWithNoVariantsSibling(): PreparedTestProject {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION, agpVersion = agpVersion)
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
    return preparedProject
  }

  protected fun prepareCompositeBuildWithBrokenIncludedModule(error: String): PreparedTestProject {
    val preparedProject = projectRule.prepareTestProject(TestProject.COMPOSITE_BUILD, agpVersion = agpVersion)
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
    return preparedProject
  }

  protected fun prepareCompositeBuildWithBrokenIncludedBuild(error: String): PreparedTestProject {
    val preparedProject = projectRule.prepareTestProject(TestProject.COMPOSITE_BUILD, agpVersion = agpVersion)
    val root = preparedProject.root
    val brokenBuildDir = root.resolve("BrokenCompositeLib").apply { mkdirs() }
    brokenBuildDir.resolve("settings.gradle").writeText("rootProject.name = 'BrokenCompositeLib'\n")
    brokenBuildDir.resolve("build.gradle").writeText("throw new RuntimeException(\"$error\")\n")
    root.resolve("settings.gradle").appendText("\nincludeBuild 'BrokenCompositeLib'\n")
    root.toVirtualFile()?.let { VfsUtilCore.processFilesRecursively(it) { true } }
    return preparedProject
  }

  protected fun prepareAndroidKmpWithBrokenApp(): PreparedTestProject {
    val preparedProject = projectRule.prepareTestProject(TestProject.ANDROID_KOTLIN_MULTIPLATFORM, agpVersion = agpVersion)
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
    return preparedProject
  }

  protected fun prepareBasicCmakeAppWithBrokenNativeSibling(error: String): PreparedTestProject {
    val preparedProject = projectRule.prepareTestProject(TestProject.BASIC_CMAKE_APP, agpVersion = agpVersion)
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
    return preparedProject
  }

  protected inner class SyncFailureContext
  internal constructor(
    private val buildEvents: List<BuildEvent>,
    private val syncException: Exception?,
  ) {
    fun assertPartialResolutionException() {
      expect.that(syncException).named("syncException").isInstanceOf(ExternalSystemPartialResolutionException::class.java)
    }

    fun assertNonPartialResolutionException() {
      expect.that(syncException).named("syncException").isNotNull()
      expect.that(syncException).named("syncException").isNotInstanceOf(ExternalSystemPartialResolutionException::class.java)
    }

    fun assertErrorEventContaining(expectedText: String) {
      val matchingErrors =
        buildEvents.filterIsInstance<MessageEvent>().filter { event ->
          event.kind == MessageEvent.Kind.ERROR &&
            (event.message.contains(expectedText) || event.description?.contains(expectedText) == true)
        }
      expect.that(matchingErrors).named("ERROR BuildEvents containing '$expectedText'").isNotEmpty()
    }

    fun assertBuildIssueWithTitle(title: String) {
      val matchingIssues = buildEvents.filterIsInstance<BuildIssueEvent>().filter { it.issue.title == title }
      expect.that(matchingIssues).named("BuildIssueEvents with title '$title'").isNotEmpty()
    }

    fun assertFailureReported(expectedText: String) {
      val inException = syncException?.message?.contains(expectedText) == true
      val inEvents =
        // Generic/unclaimed Gradle sync failures (e.g. raw RuntimeException in build scripts or model providers) are emitted to the Sync
        // tool window as ERROR MessageEvents (MessageEventImpl / FileMessageEventImpl).
        buildEvents.filterIsInstance<MessageEvent>().any { event ->
          event.kind == MessageEvent.Kind.ERROR &&
            (event.message.contains(expectedText) || event.description?.contains(expectedText) == true)
        } ||
          // Failures recognized by a GradleIssueChecker (e.g. AndroidSyncException for "No variants found") are converted into structured
          // BuildIssueEvents carrying a BuildIssue (title, description, quick fixes).
          buildEvents.filterIsInstance<BuildIssueEvent>().any { event ->
            event.issue.title.contains(expectedText) || event.issue.description.contains(expectedText)
          }
      expect.that(inException || inEvents).named("syncException or ERROR/BuildIssue event containing '$expectedText'").isTrue()
    }
  }

  protected fun PreparedTestProject.openExpectingSyncFailure(body: SyncFailureContext.(project: Project) -> Unit) {
    val buildEvents = ContainerUtil.createConcurrentList<BuildEvent>()
    val finishBuildEventLatch = CountDownLatch(1)
    val capturedException = AtomicReference<Exception?>()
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
          syncExceptionHandler = { capturedException.set(it) },
          syncViewEventHandler = { event ->
            buildEvents.add(event)
            if (event is FinishBuildEventImpl) {
              finishBuildEventLatch.countDown()
            }
          },
        )
      }
    ) { project ->
      // Sync View BuildEvents are delivered asynchronously from background External System / output-parser threads and may still be in
      // flight when open() returns; wait for the trailing FinishBuildEventImpl to avoid flaky assertions (see b/318490086).
      assertThat(finishBuildEventLatch.await(10, TimeUnit.SECONDS)).isTrue()
      expect.that(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue()
      expect.that(project.getProjectSystem().getSyncManager().getLastSyncResult()).isEqualTo(ProjectSystemSyncManager.SyncResult.FAILURE)
      val syncException = capturedException.get()
      expect.that(syncException).named("syncException").isNotNull()
      SyncFailureContext(buildEvents.toList(), syncException).body(project)
    }
  }

  protected fun PreparedTestProject.openExpectingNonResilientSyncFailure(body: SyncFailureContext.(project: Project) -> Unit) {
    openExpectingSyncFailure { project ->
      assertNonPartialResolutionException()
      body(project)
    }
  }

  protected fun PreparedTestProject.openExpectingSyncSuccessWithExceptionIssue(body: (project: Project) -> Unit) {
    val capturedException = AtomicReference<Exception?>()
    open(
      updateOptions = {
        it.copy(
          expectedSyncIssues = setOf(IdeSyncIssue.TYPE_EXCEPTION),
          disableForcedAgpUpgradeDialog = true,
          disableKtsRelatedIndexing = true,
          verifyOpened = { project ->
            assertThat(GradleSyncState.getInstance(project).lastSyncFailed()).isFalse()
            assertThat(project.getProjectSystem().getSyncManager().getLastSyncResult())
              .isEqualTo(ProjectSystemSyncManager.SyncResult.SUCCESS)
          },
          syncExceptionHandler = { capturedException.set(it) },
        )
      }
    ) { project ->
      expect.that(capturedException.get()).named("syncException").isNull()
      body(project)
    }
  }

  protected fun relativeModuleNames(project: Project): List<String> {
    val projectPrefix = project.name
    return ModuleManager.getInstance(project)
      .modules
      .map { module ->
        when {
          module.name == projectPrefix -> "<root>"
          module.name.startsWith("$projectPrefix.") -> module.name.removePrefix(projectPrefix)
          else -> module.name
        }
      }
      .sorted()
  }

  protected fun verifyModulesWithoutAndroidModels(project: Project, expectedRelativeModuleNames: List<String>) {
    expect.that(relativeModuleNames(project)).named("modules").containsExactlyElementsIn(expectedRelativeModuleNames)
    ModuleManager.getInstance(project).modules.forEach { module ->
      expect.that(module.androidFacet).named("${module.name} AndroidFacet").isNull()
      expect.that(GradleAndroidModel.get(module)).named("${module.name} GradleAndroidModel").isNull()
      expect.that(NdkModuleModel.get(module)).named("${module.name} NdkModuleModel").isNull()
    }
  }

  protected fun verifySimpleAppImported(project: Project) {
    val app = verifyHealthyAndroidModule(project, ":app", expectedApplicationId = "google.simpleapplication") ?: return
    expect.that(app.getUnitTestModule()).named(":app.unitTest").isNotNull()
    expect.that(app.getAndroidTestModule()).named(":app.androidTest").isNotNull()
    val moduleSystem = app.getModuleSystem() as? GradleModuleSystem
    expect
      .that(moduleSystem?.getResolvedDependency(WellKnownMavenArtifactId.GUAVA_GUAVA.getModule(), DependencyScopeType.MAIN))
      .named(":app guava dependency")
      .isNotNull()
    verifyClassResolves(project, ":app", "google.simpleapplication.MyActivity")
  }

  protected fun verifyHealthyAndroidModule(
    project: Project,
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

  protected fun verifyHealthyJavaModule(project: Project, gradlePath: String) {
    val holder = project.gradleModule(gradlePath)
    expect.that(holder).named("$gradlePath holder module").isNotNull()
    val mainModule = project.gradleModule(gradlePath, IdeModuleWellKnownSourceSet.MAIN)
    expect.that(mainModule).named("$gradlePath.main").isNotNull()
    if (mainModule != null) {
      expect.that(ModuleRootManager.getInstance(mainModule).sourceRoots).named("$gradlePath.main sourceRoots").isNotEmpty()
    }
  }

  protected fun verifyClassResolves(project: Project, gradlePath: String, fqName: String) {
    val mainModule = project.gradleModule(gradlePath, IdeModuleWellKnownSourceSet.MAIN) ?: return
    val psiClass = runReadAction { JavaPsiFacade.getInstance(project).findClass(fqName, GlobalSearchScope.moduleScope(mainModule)) }
    expect.that(psiClass).named("PSI class $fqName in $gradlePath").isNotNull()
  }

  protected fun Expect.assertExceptionSyncIssueContaining(module: Module?, expectedText: String) {
    val matchingIssues =
      module?.syncIssues().orEmpty().filter {
        it.type == IdeSyncIssue.TYPE_EXCEPTION &&
          it.severity == IdeSyncIssue.SEVERITY_ERROR &&
          (it.message.contains(expectedText) || it.multiLineMessage?.any { line -> line.contains(expectedText) } == true)
      }
    that(matchingIssues).named("TYPE_EXCEPTION SyncIssues on ${module?.name} containing '$expectedText'").isNotEmpty()
  }
}
