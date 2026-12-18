/*
 * Copyright (C) 2021 The Android Open Source Project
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

import com.android.builder.model.v2.models.Versions
import com.android.ide.common.repository.AgpVersion
import com.android.ide.gradle.model.LegacyV1AgpVersionModel
import com.android.tools.idea.gradle.model.IdeCompositeBuildMap
import com.android.tools.idea.gradle.model.impl.BuildFolderPaths
import java.io.File
import org.gradle.tooling.BuildController
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider.GradleModelConsumer

internal class BuildInfo(
  val buildModels: List<GradleBuild>, // Always not empty.
  buildMap: IdeCompositeBuildMap,
  val buildFolderPaths: BuildFolderPaths,
) {
  /** Mapping from Gradle identity path to [BuildId]. */
  val buildPathMap = buildMap.builds.associate { it.buildPath to BuildId(it.buildId) }
  /** Mapping from [BuildId] to Gradle identity path. */
  val buildIdMap = buildMap.builds.associate { BuildId(it.buildId) to it.buildPath }

  val rootBuild: GradleBuild = buildModels.first()
  val projects: Sequence<BasicGradleProject> = buildModels.asSequence().flatMap { it.projects.asSequence() }
  val buildRootDirectory: File
    // Fall back to rootBuild's directory if IdeaProject failed in resilient mode.
    get() = buildFolderPaths.buildRootDirectory ?: rootBuild.buildIdentifier.rootDir
}

/**
 * Implementation of the Android Gradle sync processes.
 *
 * [syncOptions] defines the sync variant (mode) to run: single-variant-sync (the regular sync), all-variant-sync (requested by the project
 * structure dialog) and native-variant-sync (supports run/debug with older AGP versions).
 *
 * The overall flow is: buildInfo -> List<BasicIncompleteGradleModule> via AndroidProjectResult for Android modules -> List<GradleModule>
 * Android build variant selection via SyncVariantResultCore -> SyncVariantResult -> List<GradleModule> (mutable properties populated) ->
 * List<DeliverableGradleModule>
 */
internal class AndroidExtraModelProviderWorker(
  controller: BuildController, // NOTE: Do not make it a property. [controller] should be accessed via [SyncActionRunner]'s only.
  private val syncCounters: SyncCounters,
  private val syncOptions: SyncActionOptions,
  private val buildInfo: BuildInfo,
  private val consumer: GradleModelConsumer,
) {
  private val safeActionRunner = SyncActionRunner.create(controller, syncCounters, syncOptions.flags.studioFlagParallelSyncEnabled)

  fun populateBuildModels() {
    try {
      val modelCollections: List<GradleModelCollection> =
        when (syncOptions) {
          is SyncProjectActionOptions -> {
            val modules: List<BasicIncompleteGradleModule> = syncCounters.projectListPhase { getBasicIncompleteGradleModules() }
            val v2AndroidGradleModules = modules.filterIsInstance<BasicV2AndroidModuleGradleProject>()

            modules.filterIsInstance<BasicIncompleteAndroidModule>().forEach {
              it.modelVersions.checkAgpVersionCompatibility(syncOptions.flags)
            }
            verifyIncompatibleAgpVersionsAreNotUsedOrFailSync(modules)

            // BuildEnvironment is a built-in Gradle model that is always available for a build.
            // In resilient sync, try all builds in the composite and fall back to defaults if all return null.
            val gradleVersion = safeActionRunner.runAction { it.fetchGradleVersion(buildInfo.buildModels) }
            val parsedGradleVersion = gradleVersion?.let(GradleVersion::version)

            val isParallelModelFetchSupported = parsedGradleVersion != null && parsedGradleVersion >= GradleVersion.version("7.4.2")

            val v2ModelBuildersSupportParallelSync =
              isParallelModelFetchSupported && v2AndroidGradleModules.all { it.modelVersions[ModelFeature.SUPPORTS_PARALLEL_SYNC] }

            val shouldUseProjectGraph =
              parsedGradleVersion != null &&
                parsedGradleVersion >= GradleVersion.version("8.10-rc-1") &&
                v2AndroidGradleModules.all { it.modelVersions[ModelFeature.HAS_PROJECT_GRAPH_MODEL] }

            val configuredSyncActionRunner =
              safeActionRunner.enableParallelFetchForV2Models(
                v2ModelBuildersSupportParallelSync,
                syncOptions.flags.studioFlagFetchKotlinModelsInParallel,
              )

            val models =
              SyncProjectActionWorker(buildInfo, syncCounters, syncOptions, configuredSyncActionRunner)
                .populateAndroidModels(modules, shouldUseProjectGraph)

            val parallelFetchEnabled =
              if (v2AndroidGradleModules.isNotEmpty()) {
                configuredSyncActionRunner.parallelActionsForV2ModelsSupported
              } else {
                // Non-Android modules (including KMP-only) are fetched with fetchesKotlinModels = true.
                syncOptions.flags.studioFlagParallelSyncEnabled &&
                  isParallelModelFetchSupported &&
                  syncOptions.flags.studioFlagFetchKotlinModelsInParallel
              }
            val syncExecutionReport = IdeSyncExecutionReport(parallelFetchEnabled = parallelFetchEnabled)

            models + StandaloneDeliverableModel.createModel(syncExecutionReport, buildInfo.rootBuild)
          }
        // Note: No more cases.
        }
      modelCollections.forEach { it.deliverModels(consumer) }
    } catch (e: AndroidSyncException) {
      consumer.consumeBuildModel(
        buildInfo.rootBuild,
        IdeAndroidSyncError(
          type = e.type,
          message = e.message.orEmpty(),
          stackTrace = e.stackTrace.map { it.toString() },
          buildPath = e.buildPath,
          modulePath = e.modulePath,
          syncIssues = e.syncIssues,
        ),
        IdeAndroidSyncError::class.java,
      )
    }
  }

  private fun getBasicIncompleteGradleModules(): List<BasicIncompleteGradleModule> {
    return safeActionRunner.runActions(
      buildInfo.projects
        .mapNotNull { gradleProject ->
          // Both buildInfo.buildIdMap (populated from GradleBuild.buildIdentifier.rootDir via buildBuildPathMap)
          // and gradleProject.projectIdentifier.buildIdentifier.rootDir come directly from Gradle's BuildIdentifier.
          val buildId = BuildId(gradleProject.projectIdentifier.buildIdentifier.rootDir)
          val buildPath =
            buildInfo.buildIdMap[buildId]
              ?: if (syncOptions.flags.studioResilientSyncIsEnabled) {
                // In resilient sync, an included build whose root failed configuration won't have a BuildMap;
                // its failure was already streamed, so skip its projects without breaking healthy builds.
                return@mapNotNull null
              } else {
                error("Build not found: $buildId \n" + "available builds ${buildInfo.buildIdMap}")
              }
          ActionToRun(
            fun(controller: BuildController): BasicIncompleteGradleModule {
              // Request V2 models if flag is enabled.
              if (syncOptions.flags.studioFlagUseV2BuilderModels) {
                // First request the Versions model to make sure we can fetch V2 models.
                // Versions is an optional probe: non-Android subprojects won't have it.
                val versions = controller.fetchOptionalModel(gradleProject, Versions::class.java)?.convert()
                if (versions?.get(ModelFeature.HAS_V2_MODELS) == true) {
                  // This means we can request V2.
                  return BasicV2AndroidModuleGradleProject(gradleProject, buildPath, versions, syncOptions)
                }
              }
              // We cannot request V2 models.
              // Check if we have android projects that cannot be requested using V2, but can be requested using V1.
              // Optional probe to detect ancient pre-7.2 AGP projects and report an incompatibility error.
              val legacyV1AgpVersionModel = controller.fetchOptionalModel(gradleProject, LegacyV1AgpVersionModel::class.java)
              // LegacyV1AgpVersionModel is always available if `com.android.base` plugin is applied.
              if (legacyV1AgpVersionModel != null)
                return BasicV1AndroidModuleGradleProject(gradleProject, buildPath, legacyV1AgpVersionModel.convert())

              return BasicNonAndroidIncompleteGradleModule(gradleProject, buildPath) // Check here tha Version does not return anything.
            },
            fetchesV2Models = true,
            fetchesV1Models = true,
          )
        }
        .toList()
    )
  }
}

private fun verifyIncompatibleAgpVersionsAreNotUsedOrFailSync(modules: List<BasicIncompleteGradleModule>) {
  val agpVersionsAndGradleBuilds =
    modules.filterIsInstance<BasicIncompleteAndroidModule>().map { it.modelVersions.agpVersionAsString to it.buildPath }
  // Fail Sync if we do not use the same AGP version across all the android projects.
  if (agpVersionsAndGradleBuilds.isNotEmpty() && agpVersionsAndGradleBuilds.map { it.first }.distinct().singleOrNull() == null)
    throw AgpVersionsMismatch(agpVersionsAndGradleBuilds)
}

/**
 * This is the only model-reading version check that should compare AGP versions directly. All other checks should use [ModelVersions.get]
 * with a [ModelFeature]
 */
private val MINIMUM_AGP_FOR_VERSIONS_MAP = AgpVersion.parse("7.3.0")

fun Versions.convert(): ModelVersions {
  val agpVersion = AgpVersion.parse(agp)
  // This is the only check that should be formulated this way, as ModelVersions hasn't been constructed yet
  val versions: Map<String, Versions.Version> = if (agpVersion >= MINIMUM_AGP_FOR_VERSIONS_MAP) versions else emptyMap()
  val minimumModelConsumer =
    versions[Versions.MINIMUM_MODEL_CONSUMER]?.let { version ->
      // Human-readable field was added before MINIMUM_MODEL_CONSUMER was reported, and is required for MINIMUM_MODEL_CONSUMER.
      ModelConsumerVersion(
        version.major,
        version.minor,
        version.humanReadable ?: error("AGP that reports a MINIMUM_MODEL_CONSUMER version must have a human readable version"),
      )
    }
  val modelVersion =
    versions[Versions.MODEL_PRODUCER]?.let { version ->
      ModelVersion(
        version.major,
        version.major,
        version.humanReadable ?: error("AGP that reports a MODEL_PRODUCER version must have a human readable version"),
      )
    } ?: ModelVersion(Int.MIN_VALUE, Int.MIN_VALUE, agpVersion.toString())

  return ModelVersions(agp = agpVersion, modelVersion = modelVersion, minimumModelConsumer = minimumModelConsumer)
}

private fun LegacyV1AgpVersionModel.convert(): ModelVersions {
  val agpVersion = AgpVersion.parse(agp)
  return ModelVersions(
    agp = agpVersion,
    modelVersion = ModelVersion(Int.MIN_VALUE, Int.MIN_VALUE, agpVersion.toString()),
    minimumModelConsumer = null,
  )
}
