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

package com.android.tools.idea.gradle.project.sync.runsIndexingWithGradlePhasedSync

import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.gradle.model.impl.IdeModuleWellKnownSourceSet
import com.android.tools.idea.gradle.project.entities.GradleAndroidModelEntityId
import com.android.tools.idea.gradle.project.entities.GradleProjectPathSymbolicId
import com.android.tools.idea.gradle.project.model.GradleAndroidModel
import com.android.tools.idea.gradle.project.sync.GradleSyncInvoker
import com.android.tools.idea.gradle.project.sync.GradleSyncState
import com.android.tools.idea.gradle.project.sync.snapshots.TestProject
import com.android.tools.idea.gradle.project.sync.snapshots.TestProjectDefinition.Companion.prepareTestProject
import com.android.tools.idea.gradle.project.sync.snapshots.addClonedSiblingModule
import com.android.tools.idea.projectsystem.gradle.GradleHolderProjectPath
import com.android.tools.idea.startup.GradleSpecificInitializer
import com.android.tools.idea.testing.AndroidGradleTests
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.IntegrationTestEnvironmentRule
import com.android.tools.idea.testing.gradleModule
import com.android.tools.idea.util.androidFacet
import com.android.tools.idea.util.toVirtualFile
import com.google.common.truth.Expect
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.MessageEvent
import com.intellij.build.events.impl.FinishBuildEventImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.exModuleOptions
import com.intellij.platform.workspace.storage.entities
import com.intellij.util.PathUtil
import com.intellij.util.application
import com.intellij.util.containers.ContainerUtil
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.plugins.gradle.service.project.ProjectResolverContext
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncListener as PlatformGradleSyncListener
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncPhase
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Integration tests capturing intermediate workspace model state across [GradleSyncPhase]s during resilient sync to verify
 * `AndroidSourceRootSyncContributor`, `AndroidSourceRootSyncExtension`, `GradleProjectPathSyncExtension`, and `AndroidModuleDataService`.
 */
class ResilientPhasedSyncIntermediateStateTest {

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
  fun `broken sibling is skipped in SOURCE_SET_MODEL_PHASE while healthy module populates intermediate and final workspace state`() {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val root = preparedProject.root
    addClonedSiblingModule(root, sourceModule = "app", newModule = "broken", newNamespace = "google.simpleapplication.broken")
    root
      .resolve("broken/build.gradle")
      .appendText(
        "\n" +
          """
          android {
            sourceSets.main.java.srcDir({ throw new RuntimeException("Broken model builder in :broken") })
          }
          """
            .trimIndent()
      )

    val phaseSnapshots = ConcurrentHashMap<GradleSyncPhase, Map<String, ModulePhaseSnapshot>>()
    subscribePhaseSnapshots(phaseSnapshots, root, listOf(":app", ":broken"))

    preparedProject.open(
      updateOptions = {
        it.copy(
          syncExceptionHandler = {},
          verifyOpened = { project -> assertThat(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue() },
        )
      }
    ) { project ->
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.SOURCE_SET_MODEL_PHASE, ":app", ANDROID_SOURCE_SET_ONLY)
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.SOURCE_SET_MODEL_PHASE, ":broken", NON_ANDROID_HOLDER_ONLY)

      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.DEPENDENCY_MODEL_PHASE, ":app", ANDROID_WITH_RESOLVED_VARIANT)
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.DEPENDENCY_MODEL_PHASE, ":broken", NON_ANDROID_HOLDER_ONLY)

      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.ADDITIONAL_MODEL_PHASE, ":app", ANDROID_WITH_RESOLVED_VARIANT)
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.ADDITIONAL_MODEL_PHASE, ":broken", NON_ANDROID_HOLDER_ONLY)

      // Final post-sync state: :app is fully configured, while :broken remains a non-Android holder module.
      assertFinalModuleState(project, root, ":app", ANDROID_WITH_RESOLVED_VARIANT)
      assertFinalModuleState(project, root, ":broken", NON_ANDROID_HOLDER_ONLY)
    }
  }

  @Test
  fun `DEPENDENCY_MODEL_PHASE failure drops stale resolvedVariant while preserving SOURCE_SET_MODEL_PHASE facet and healthy sibling`() {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val root = preparedProject.root
    addClonedSiblingModule(root, sourceModule = "app", newModule = "broken", newNamespace = "google.simpleapplication.broken")

    val buildEvents = ContainerUtil.createConcurrentList<BuildEvent>()
    val initialFinishLatch = CountDownLatch(1)
    val resyncFinishLatch = CountDownLatch(1)
    val capturingResync = AtomicBoolean(false)

    preparedProject.open(
      updateOptions = {
        it.copy(
          syncExceptionHandler = {},
          syncViewEventHandler = { event ->
            if (capturingResync.get()) {
              buildEvents.add(event)
              if (event is FinishBuildEventImpl) {
                resyncFinishLatch.countDown()
              }
            } else if (event is FinishBuildEventImpl) {
              initialFinishLatch.countDown()
            }
          },
        )
      }
    ) { project ->
      // Initial healthy sync populates resolvedVariant on both :app and :broken.
      assertFinalModuleState(project, root, ":app", ANDROID_WITH_RESOLVED_VARIANT)
      assertFinalModuleState(project, root, ":broken", ANDROID_WITH_RESOLVED_VARIANT)

      // Break :broken only during DEPENDENCY_MODEL_PHASE (VariantDependencies) while SOURCE_SET_MODEL_PHASE
      // (BasicAndroidProject/AndroidProject/AndroidDsl) succeeds.
      val dependencyPhaseError = "Broken dependency resolution in :broken"
      root
        .resolve("broken/build.gradle")
        .appendText(
          "\n" +
            """
            configurations.configureEach { config ->
              if (config.name.contains("CompileClasspath") || config.name.contains("RuntimeClasspath")) {
                config.incoming.beforeResolve {
                  throw new RuntimeException("$dependencyPhaseError")
                }
              }
            }
            """
              .trimIndent()
        )

      val resyncPhaseSnapshots = ConcurrentHashMap<GradleSyncPhase, Map<String, ModulePhaseSnapshot>>()
      subscribePhaseSnapshots(resyncPhaseSnapshots, root, listOf(":app", ":broken"))
      assertThat(initialFinishLatch.await(10, TimeUnit.SECONDS)).isTrue()
      capturingResync.set(true)

      AndroidGradleTests.syncProject(project, GradleSyncInvoker.Request.testRequest()) { syncListener ->
        expect.that(syncListener.isSyncFinished).isTrue()
        expect.that(syncListener.isSyncSkipped).isFalse()
        expect.that(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue()
      }
      assertThat(resyncFinishLatch.await(10, TimeUnit.SECONDS)).isTrue()

      // SOURCE_SET_MODEL_PHASE: AndroidSourceRootSyncExtension carries forward prior resolvedVariant for both modules.
      assertPhaseSnapshot(resyncPhaseSnapshots, GradleSyncPhase.SOURCE_SET_MODEL_PHASE, ":app", ANDROID_WITH_RESOLVED_VARIANT)
      assertPhaseSnapshot(resyncPhaseSnapshots, GradleSyncPhase.SOURCE_SET_MODEL_PHASE, ":broken", ANDROID_WITH_RESOLVED_VARIANT)

      // DEPENDENCY_MODEL_PHASE: :app resolves fresh variant, while :broken's IdeVariantCore is null so stale resolvedVariant
      // must NOT be carried forward.
      assertPhaseSnapshot(resyncPhaseSnapshots, GradleSyncPhase.DEPENDENCY_MODEL_PHASE, ":app", ANDROID_WITH_RESOLVED_VARIANT)
      assertPhaseSnapshot(resyncPhaseSnapshots, GradleSyncPhase.DEPENDENCY_MODEL_PHASE, ":broken", ANDROID_SOURCE_SET_ONLY)

      // ADDITIONAL_MODEL_PHASE: :broken continues to have no stale resolvedVariant.
      assertPhaseSnapshot(resyncPhaseSnapshots, GradleSyncPhase.ADDITIONAL_MODEL_PHASE, ":app", ANDROID_WITH_RESOLVED_VARIANT)
      assertPhaseSnapshot(resyncPhaseSnapshots, GradleSyncPhase.ADDITIONAL_MODEL_PHASE, ":broken", ANDROID_SOURCE_SET_ONLY)

      // Final post-sync state: :app imported completely; :broken keeps its SOURCE_SET_MODEL_PHASE holder module & AndroidFacet without
      // stale variant.
      expect.that(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue()
      assertFinalModuleState(project, root, ":app", ANDROID_WITH_RESOLVED_VARIANT)
      assertFinalModuleState(project, root, ":broken", ANDROID_SOURCE_SET_ONLY)

      val matchingErrors =
        buildEvents.filterIsInstance<MessageEvent>().filter {
          it.kind == MessageEvent.Kind.ERROR &&
            (it.message.contains(dependencyPhaseError) || it.description?.contains(dependencyPhaseError) == true)
        }
      expect.that(matchingErrors).named("ERROR BuildEvents containing '$dependencyPhaseError'").isNotEmpty()
    }
  }

  @Test
  fun `broken included build skips missing IdeaProject in ADDITIONAL_MODEL_PHASE while healthy included builds populate middle state`() {
    val preparedProject = projectRule.prepareTestProject(TestProject.COMPOSITE_BUILD)
    val root = preparedProject.root
    val brokenBuildDir = root.resolve("BrokenCompositeLib").apply { mkdirs() }
    brokenBuildDir.resolve("settings.gradle").writeText("rootProject.name = 'BrokenCompositeLib'\n")
    brokenBuildDir.resolve("build.gradle").writeText("throw new RuntimeException(\"Broken included build configuration\")\n")
    root.resolve("settings.gradle").appendText("\nincludeBuild 'BrokenCompositeLib'\n")
    root.toVirtualFile()?.let { VfsUtilCore.processFilesRecursively(it) { true } }

    val phaseSnapshots = ConcurrentHashMap<GradleSyncPhase, Map<String, ModulePhaseSnapshot>>()
    val includedLib1Root = root.resolve("TestCompositeLib1")
    val compositeLib3Root = root.resolve("TestCompositeLib3")
    subscribePhaseSnapshots(
      phaseSnapshots,
      buildRootByPath =
        mapOf(
          ":includedLib1:app" to includedLib1Root,
          ":TestCompositeLib3:app" to compositeLib3Root,
          ":BrokenCompositeLib" to brokenBuildDir,
        ),
      subprojectPathByIdentity =
        mapOf(
          ":includedLib1:app" to ":app",
          ":TestCompositeLib3:app" to ":app",
          ":BrokenCompositeLib" to ":",
        ),
    )

    preparedProject.open(
      updateOptions = {
        it.copy(
          syncExceptionHandler = {},
          verifyOpened = { project -> assertThat(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue() },
        )
      }
    ) { project ->
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.SOURCE_SET_MODEL_PHASE, ":includedLib1:app", ANDROID_SOURCE_SET_ONLY)
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.SOURCE_SET_MODEL_PHASE, ":TestCompositeLib3:app", ANDROID_SOURCE_SET_ONLY)
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.SOURCE_SET_MODEL_PHASE, ":BrokenCompositeLib", ABSENT_MODULE)

      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.DEPENDENCY_MODEL_PHASE, ":includedLib1:app", ANDROID_WITH_RESOLVED_VARIANT)
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.DEPENDENCY_MODEL_PHASE, ":TestCompositeLib3:app", ANDROID_WITH_RESOLVED_VARIANT)
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.DEPENDENCY_MODEL_PHASE, ":BrokenCompositeLib", ABSENT_MODULE)

      // ADDITIONAL_MODEL_PHASE must complete cleanly even though root build IdeaProject is null due to BrokenCompositeLib.
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.ADDITIONAL_MODEL_PHASE, ":includedLib1:app", ANDROID_WITH_RESOLVED_VARIANT)
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.ADDITIONAL_MODEL_PHASE, ":TestCompositeLib3:app", ANDROID_WITH_RESOLVED_VARIANT)
      assertPhaseSnapshot(phaseSnapshots, GradleSyncPhase.ADDITIONAL_MODEL_PHASE, ":BrokenCompositeLib", ABSENT_MODULE)

      assertFinalModuleState(project, includedLib1Root, ":includedLib1:app", ANDROID_WITH_RESOLVED_VARIANT, subprojectPath = ":app")
      assertFinalModuleState(project, compositeLib3Root, ":TestCompositeLib3:app", ANDROID_WITH_RESOLVED_VARIANT, subprojectPath = ":app")
      assertFinalModuleState(project, brokenBuildDir, ":BrokenCompositeLib", ABSENT_MODULE, subprojectPath = ":")
    }
  }

  private data class ModulePhaseSnapshot(
    val hasHolderModule: Boolean,
    val hasAndroidModelEntity: Boolean,
    val hasResolvedVariant: Boolean,
    val hasAndroidFacet: Boolean,
    val hasMainSourceSet: Boolean,
    val hasGradleProjectPath: Boolean,
  )

  private fun assertPhaseSnapshot(
    phaseSnapshots: Map<GradleSyncPhase, Map<String, ModulePhaseSnapshot>>,
    phase: GradleSyncPhase,
    modulePath: String,
    expected: ModulePhaseSnapshot,
  ) {
    val phaseMap = phaseSnapshots[phase]
    assertWithMessage("$phase snapshots").that(phaseMap).isNotNull()
    expect.that(phaseMap?.get(modulePath)).named("$modulePath at $phase").isEqualTo(expected)
  }

  private fun assertFinalModuleState(
    project: Project,
    buildRoot: File,
    identityPath: String,
    expected: ModulePhaseSnapshot,
    subprojectPath: String = identityPath,
  ) {
    expect
      .that(captureModuleSnapshot(project, buildRoot, identityPath, subprojectPath))
      .named("$identityPath final workspace snapshot")
      .isEqualTo(expected)

    val holder = project.gradleModule(identityPath)
    if (expected.hasHolderModule) {
      expect.that(holder).named("$identityPath final holder module").isNotNull()
    } else {
      expect.that(holder).named("$identityPath final holder module").isNull()
    }
    if (expected.hasAndroidModelEntity) {
      expect.that(holder?.let { GradleAndroidModel.get(it) }).named("$identityPath final GradleAndroidModel").isNotNull()
    } else {
      expect.that(holder?.let { GradleAndroidModel.get(it) }).named("$identityPath final GradleAndroidModel").isNull()
    }
    if (expected.hasAndroidFacet) {
      expect.that(holder?.androidFacet).named("$identityPath final AndroidFacet").isNotNull()
    } else {
      expect.that(holder?.androidFacet).named("$identityPath final AndroidFacet").isNull()
    }
    if (expected.hasMainSourceSet) {
      expect.that(project.gradleModule(identityPath, IdeModuleWellKnownSourceSet.MAIN)).named("$identityPath final .main").isNotNull()
    } else {
      expect.that(project.gradleModule(identityPath, IdeModuleWellKnownSourceSet.MAIN)).named("$identityPath final .main").isNull()
    }
  }

  private fun subscribePhaseSnapshots(
    phaseSnapshots: ConcurrentHashMap<GradleSyncPhase, Map<String, ModulePhaseSnapshot>>,
    root: File,
    gradlePaths: List<String>,
  ) {
    subscribePhaseSnapshots(
      phaseSnapshots = phaseSnapshots,
      buildRootByPath = gradlePaths.associateWith { root },
      subprojectPathByIdentity = gradlePaths.associateWith { it },
    )
  }

  private fun subscribePhaseSnapshots(
    phaseSnapshots: ConcurrentHashMap<GradleSyncPhase, Map<String, ModulePhaseSnapshot>>,
    buildRootByPath: Map<String, File>,
    subprojectPathByIdentity: Map<String, String>,
  ) {
    application.messageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        PlatformGradleSyncListener.TOPIC,
        object : PlatformGradleSyncListener {
          override fun onSyncPhaseCompleted(context: ProjectResolverContext, phase: GradleSyncPhase) {
            phaseSnapshots[phase] = buildRootByPath.mapValues { (identityPath, buildRoot) ->
              val subprojectPath = subprojectPathByIdentity.getValue(identityPath)
              captureModuleSnapshot(context.project, buildRoot, identityPath, subprojectPath)
            }
          }
        },
      )
  }

  private fun captureModuleSnapshot(
    project: Project,
    buildRoot: File,
    identityPath: String,
    subprojectPath: String = identityPath,
  ): ModulePhaseSnapshot {
    val storage = project.workspaceModel.currentSnapshot
    val normalizedBuildRoot = PathUtil.toSystemIndependentName(buildRoot.path)
    val expectedModuleDir =
      PathUtil.toSystemIndependentName(
        if (subprojectPath == ":") {
          buildRoot.path
        } else {
          buildRoot.resolve(subprojectPath.removePrefix(":").replace(':', File.separatorChar)).path
        }
      )
    val gppEntity = storage.resolve(GradleProjectPathSymbolicId(GradleHolderProjectPath(normalizedBuildRoot, subprojectPath)))
    val holderModuleEntity =
      gppEntity?.module
        ?: project.gradleModule(identityPath)?.let { storage.resolve(ModuleId(it.name)) }
        ?: storage.entities<ModuleEntity>().firstOrNull { moduleEntity ->
          val exOptions = moduleEntity.exModuleOptions ?: return@firstOrNull false
          exOptions.externalSystemModuleType != GradleConstants.GRADLE_SOURCE_SET_MODULE_TYPE_KEY &&
            exOptions.linkedProjectPath?.let(PathUtil::toSystemIndependentName) == expectedModuleDir
        }
    if (holderModuleEntity == null) {
      return ABSENT_MODULE
    }
    val moduleId = holderModuleEntity.symbolicId
    val modelEntity = storage.resolve(GradleAndroidModelEntityId(moduleId))
    val hasAndroidFacet = holderModuleEntity.facets.any { it.typeId.name == AndroidFacet.getFacetType().stringId }
    val hasMainSourceSet = storage.resolve(ModuleId("${holderModuleEntity.name}.main")) != null
    return ModulePhaseSnapshot(
      hasHolderModule = true,
      hasAndroidModelEntity = modelEntity != null,
      hasResolvedVariant = modelEntity?.resolvedVariant != null,
      hasAndroidFacet = hasAndroidFacet,
      hasMainSourceSet = hasMainSourceSet,
      hasGradleProjectPath = gppEntity != null,
    )
  }

  private companion object {
    val ANDROID_SOURCE_SET_ONLY =
      ModulePhaseSnapshot(
        hasHolderModule = true,
        hasAndroidModelEntity = true,
        hasResolvedVariant = false,
        hasAndroidFacet = true,
        hasMainSourceSet = true,
        hasGradleProjectPath = true,
      )
    val ANDROID_WITH_RESOLVED_VARIANT = ANDROID_SOURCE_SET_ONLY.copy(hasResolvedVariant = true)
    val NON_ANDROID_HOLDER_ONLY =
      ModulePhaseSnapshot(
        hasHolderModule = true,
        hasAndroidModelEntity = false,
        hasResolvedVariant = false,
        hasAndroidFacet = false,
        hasMainSourceSet = false,
        hasGradleProjectPath = true,
      )
    val ABSENT_MODULE =
      ModulePhaseSnapshot(
        hasHolderModule = false,
        hasAndroidModelEntity = false,
        hasResolvedVariant = false,
        hasAndroidFacet = false,
        hasMainSourceSet = false,
        hasGradleProjectPath = false,
      )
  }
}
