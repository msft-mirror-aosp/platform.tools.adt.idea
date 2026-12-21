/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.tools.idea.gradle.project.sync

import com.android.builder.model.v2.ide.AndroidGradlePluginProjectFlags
import com.android.builder.model.v2.models.AndroidDsl
import com.android.builder.model.v2.models.AndroidProject
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.ProjectSyncIssues
import com.android.builder.model.v2.models.Versions
import com.android.builder.model.v2.models.kmp.KotlinMultiplatformAndroidDependencySelection
import com.android.builder.model.v2.models.ndk.NativeModelBuilderParameter
import com.android.builder.model.v2.models.ndk.NativeModule
import com.android.ide.common.repository.AgpVersion
import com.android.ide.gradle.model.GradlePluginModel
import com.android.ide.gradle.model.GradlePropertiesModel
import com.android.ide.gradle.model.LegacyAndroidGradlePluginProperties
import com.android.ide.gradle.model.LegacyV1AgpVersionModel
import com.android.ide.gradle.model.builder.ProjectMavenCoordinates
import com.android.ide.gradle.model.dependencies.DeclaredDependencies
import com.android.tools.idea.gradle.model.IdeAndroidProject
import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.model.impl.IdeAndroidProjectImpl
import com.android.tools.idea.gradle.model.ndk.v2.IdeNativeModule
import com.android.tools.idea.gradle.project.sync.ModelResult.Companion.ignoreExceptionsAndGet
import com.intellij.gradle.toolingExtension.modelAction.GradleModelFetchPhase
import com.intellij.openapi.diagnostic.logger
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.all
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.map
import org.gradle.tooling.BuildAction
import org.gradle.tooling.BuildController
import org.gradle.tooling.model.GradleProject
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.jetbrains.kotlin.idea.gradleTooling.model.kapt.KaptGradleModel
import org.jetbrains.plugins.gradle.model.GradleTaskModel
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider

class PhasedSyncProjectModelProvider(val syncOptions: SyncActionOptions, val cachedModels: ModelProviderCachedData) :
  ProjectImportModelProvider {
  /**
   * This is just indicating which phase the provider will on. To match the names it can technically run on
   * [GradleModelFetchPhase.PROJECT_MODEL_PHASE] but we populate source sets with this information, so it's kept in the source set phase.
   * The source of the clash is the mismatch between the platform models and our models. Platform models for the projects don't have source
   * set information whereas Android models do, so some sort of inconsistency will always be there with the current definition of phases.
   */
  override fun getPhase(): GradleModelFetchPhase = GradleModelFetchPhase.PROJECT_SOURCE_SET_PHASE

  override fun populateModels(
    controller: BuildController,
    buildModels: MutableCollection<out GradleBuild>,
    modelConsumer: ProjectImportModelProvider.GradleModelConsumer,
  ) {
    if (buildModels.isEmpty()) return
    recordCheckpointData(MeasurementCheckpoint.ANDROID_STARTED, syncOptions)
    // No need to worry about BuildSrc here for Gradle < 8.0 as JetBrains itself disabled PhasedSync for BuildSrc projects.
    // Attach resilient sync mode and deduplicate streamed failures across sync phases.
    @Suppress("NAME_SHADOWING")
    val controller = controller.toResilientSyncController(cachedModels, syncOptions.flags.studioResilientSyncIsEnabled)
    // Synchronized because the nested actions below add to it in parallel.
    val exceptionsPerProject: MutableList<Pair<BasicGradleProject, Throwable>> = Collections.synchronizedList(mutableListOf())
    // .first call seems a bit silly, but it's what we do on the other side too
    val rootBuildId = BuildId(buildModels.first().buildIdentifier.rootDir)
    // Build root directory is used for dependency models only, not used in a meaningful way here.
    // Apart from that, we use interned models only to intern strings.
    val buildRootDirectory = null
    val internedModels = InternedModels(buildRootDirectory)
    val kmpNonAndroidProjects = ConcurrentHashMap.newKeySet<BasicGradleProject>()
    // Run a check for all subprojects in parallel to check if they are all supported.
    val allSubProjectsSupported =
      controller.all(
        buildModels.flatMap { buildModel ->
          buildModel.projects.mapNotNull { gradleProject ->
            BuildAction { innerController ->
              // Versions is an optional probe: non-Android subprojects won't have it.
              val versions = innerController.fetchOptionalModel(gradleProject, Versions::class.java)
              val supported =
                if (versions == null) {
                  // Non-Android subprojects are imported by the platform (incl. rootProject) and new KMP libraries
                  // (com.android.kotlin.multiplatform.library) are supported on AGP 9.0+, whereas V1 requires legacy providers.
                  val hasLegacyV1 = innerController.fetchOptionalModel(gradleProject, LegacyV1AgpVersionModel::class.java) != null
                  if (!hasLegacyV1 && gradleProject.hasKotlinMultiplatformPlugin(innerController)) {
                    kmpNonAndroidProjects += gradleProject
                  }
                  !hasLegacyV1
                } else {
                  versions.hasV2Modules() && !gradleProject.hasKotlinMultiplatformPlugin(innerController)
                }
              if (supported && versions != null) {
                // We only set the versions for projects that we actually support with Phased sync and we can fetch.
                cachedModels.versions[gradleProject] = versions
              }
              supported
            }
          }
        }
      )

    // Pre-9.0 KMP projects (where com.android.kotlin.multiplatform.library wasn't stable) fall back to legacy providers.
    val hasUnsupportedKmp = kmpNonAndroidProjects.isNotEmpty() && cachedModels.versions.values.any { it.convert().agp < AgpVersion(9, 0) }

    if (allSubProjectsSupported && !hasUnsupportedKmp) {
      // Marking projects as fully supported by phased Sync means we don't need to run the legacy providers and when Phased Sync model
      // providers would have finished fetching, we would have all the information needed to finish importing the project.
      cachedModels.markAllProjectsSupportedByPhasedSync()
    } else {
      // No need to run Phased Sync for any project here, and we should run legacy Providers only. Keep reportedFailures so legacy providers
      // don't re-stream probe failures, but clear Versions.
      cachedModels.versions.clear()
      return
    }

    try {
      cachedModels.versions.values.forEach {
        it.convert().checkAgpVersionCompatibility(syncOptions.flags)
      }
      verifyIncompatibleAgpVersionsAreNotUsedOrFailSync(
        cachedModels,
        controller,
        buildModels,
        syncOptions.flags.studioResilientSyncIsEnabled,
      )
    } catch (e: AndroidSyncException) {
      reportSyncExceptionAndClearCachedModels(e, buildModels, modelConsumer)
      return
    }

    val results =
      controller
        .run(
          buildModels.flatMap { buildModel ->
            buildModel.projects.mapNotNull { gradleProject ->
              BuildAction { innerController ->
                var legacyAndroidGradlePluginProperties: LegacyAndroidGradlePluginProperties? = null
                var legacyIssuesRecorded = false
                fun recordLegacySyncIssues() {
                  if (legacyIssuesRecorded) return
                  legacyIssuesRecorded = true
                  val legacyIssues = legacyAndroidGradlePluginProperties.getProblemsAsSyncIssues()
                  if (legacyIssues.isNotEmpty()) {
                    val existing = cachedModels.exceptionsAndSyncIssues[gradleProject]
                    cachedModels.exceptionsAndSyncIssues[gradleProject] =
                      IdeAndroidSyncIssuesAndExceptions(
                        syncIssues = existing?.syncIssues.orEmpty() + legacyIssues,
                        exceptions = existing?.exceptions.orEmpty(),
                      )
                  }
                }
                runCatching {
                  val versions = cachedModels.versions[gradleProject] ?: return@BuildAction null
                  val modelVersions = versions.convert()
                  // Versions confirmed this is an AGP V2 project, so these models are required.
                  // fetchRequiredModel throws when resilient sync is off (preserving !!), and only returns null
                  // in resilient mode after streaming a Build Issue so healthy sibling modules can still sync.
                  val basicAndroidProject =
                    innerController.fetchRequiredModel(gradleProject, BasicAndroidProject::class.java) ?: return@BuildAction null
                  val androidProject =
                    innerController.fetchRequiredModel(gradleProject, AndroidProject::class.java) ?: return@BuildAction null
                  val androidDsl = innerController.fetchRequiredModel(gradleProject, AndroidDsl::class.java) ?: return@BuildAction null
                  val gradlePropertiesModel =
                    innerController.fetchRequiredModel(gradleProject, GradlePropertiesModel::class.java) ?: return@BuildAction null
                  legacyAndroidGradlePluginProperties =
                    getLegacyAndroidGradlePluginProperties(innerController, gradleProject, modelVersions)

                  // Fetch lightweight native metadata (empty variant/ABI lists, no CMake/ndk-build invocation) so Phase 1 can perform
                  // ABI-aware variant selection and propagation. Expensive native build configuration runs later in ADDITIONAL_MODEL_PHASE.
                  // NativeModule is only present on C++/NDK projects, so treat it as optional here.
                  val nativeModule =
                    innerController.fetchOptionalModel(gradleProject, NativeModule::class.java, NativeModelBuilderParameter::class.java) {
                      it.variantsToGenerateBuildInformation = emptyList()
                      it.abisToGenerateBuildInformation = emptyList()
                    }
                  val modelCache =
                    modelCacheV2Impl(
                      internedModels,
                      modelVersions,
                      syncTestMode = syncOptions.syncTestMode,
                      isResilientSyncEnabled = syncOptions.flags.studioResilientSyncIsEnabled,
                    )
                  val ideNativeModule = nativeModule?.let(modelCache::nativeModuleFrom)

                  val defaultVariantName =
                    basicAndroidProject.variants.toList().getDefaultVariant(androidDsl.buildTypes, androidDsl.productFlavors)
                  // GradleModelConsumer.consumeProjectModel stores at most one model per (project, Class), and IdeBasicVariantName /
                  // IdeVariantCore are read exclusively by the WorkspaceModel sync contributors to configure the IDE's single active
                  // variant. When syncing all variants, fall back to defaultVariantName here so the sync contributors and IdeAndroidModels
                  // receive a valid active variant while all variants are fetched and delivered via IdeAndroidModels.
                  val (selectedVariantName, selectedAbiName) =
                    when (syncOptions) {
                      is SingleVariantSyncActionOptions ->
                        computeVariantAndAbiToBeSynced(
                          syncOptions,
                          gradleProject.moduleId(),
                          basicAndroidProject,
                          defaultVariantName,
                          ideNativeModule,
                        )
                      is AllVariantsSyncActionOptions -> defaultVariantName to null
                    }
                  if (selectedVariantName == null) {
                    if (syncOptions.flags.studioResilientSyncIsEnabled) {
                      // Stream per-project failure instead of aborting sibling modules; PhasedSyncAdditionalModelProvider
                      // will still fetch ProjectSyncIssues for this project since cachedModels.versions contains it.
                      recordLegacySyncIssues()
                      innerController.reportResilientFailure(gradleProject, createNoVariantsFoundSyncException(gradleProject))
                      return@BuildAction null
                    }
                    throw createNoVariantsFoundSyncException(
                      gradleProject,
                      // ProjectSyncIssues is an optional diagnostic collector.
                      innerController
                        .fetchOptionalModel(gradleProject, ProjectSyncIssues::class.java)
                        ?.syncIssues
                        ?.toV2SyncIssueData()
                        .orEmpty() + legacyAndroidGradlePluginProperties.getProblemsAsSyncIssues(),
                    )
                  }

                  val ideAndroidProject =
                    modelCache
                      .androidProjectFrom(
                        rootBuildId,
                        buildId = BuildId(gradleProject.projectIdentifier.buildIdentifier.rootDir),
                        basicAndroidProject,
                        androidProject,
                        modelVersions,
                        androidDsl,
                        legacyAndroidGradlePluginProperties = legacyAndroidGradlePluginProperties,
                        gradlePropertiesModel,
                        defaultVariantName,
                      )
                      .let { it.exceptions.takeIf { it.isNotEmpty() }?.first()?.let { throw it } ?: it.ignoreExceptionsAndGet()!! }
                  // Studio tooling models and IJ task model are registered for every Gradle project.
                  val declaredDependencies =
                    innerController.fetchRequiredModel(gradleProject, DeclaredDependencies::class.java)
                      ?: run {
                        recordLegacySyncIssues()
                        return@BuildAction null
                      }
                  val gradlePluginModel =
                    innerController.fetchRequiredModel(gradleProject, GradlePluginModel::class.java)
                      ?: run {
                        recordLegacySyncIssues()
                        return@BuildAction null
                      }
                  val gradleTaskModel =
                    innerController.fetchRequiredModel(gradleProject, GradleTaskModel::class.java)
                      ?: run {
                        recordLegacySyncIssues()
                        return@BuildAction null
                      }
                  gradleProject to
                    AndroidProjectData(
                      versions,
                      modelVersions,
                      basicAndroidProject,
                      androidProject,
                      androidDsl,
                      declaredDependencies,
                      gradlePluginModel,
                      gradleTaskModel,
                      ideAndroidProject,
                      selectedVariantName,
                      syncOptions.flags.studioFlagSkipRuntimeClasspathForLibraries &&
                        shouldSkipRuntimeClasspathForLibraries(androidProject.flags, gradlePropertiesModel),
                      legacyAndroidGradlePluginProperties,
                      innerController.fetchOptionalModel(gradleProject, ProjectMavenCoordinates::class.java),
                      ideNativeModule,
                      selectedAbiName,
                    )
                }
                  .onFailure {
                    recordLegacySyncIssues()
                    exceptionsPerProject += gradleProject to it
                  }
                  .getOrNull()
              }
            }
          }
        )
        .filterNotNull()

    val syncExceptionsByProject =
      exceptionsPerProject.mapNotNull { (project, exception) -> (exception as? AndroidSyncException)?.let { project to it } }.toMap()
    if (syncExceptionsByProject.isNotEmpty()) {
      val e = buildModels.asSequence().flatMap { it.projects }.firstNotNullOf { syncExceptionsByProject[it] }
      reportSyncExceptionAndClearCachedModels(e, buildModels, modelConsumer)
      return
    }

    // Prepare Android projects to map dynamic features to their target Apps.
    val indexedModels =
      IndexedModels(
        dynamicFeatureToBaseFeatureMap =
          results
            .flatMap { (gradleProject, data) ->
              val projectIdentifier = gradleProject.projectIdentifier
              val rootDir = projectIdentifier.buildIdentifier.rootDir
              data.ideAndroidProject.dynamicFeatures.map { ModuleId(it, rootDir.path) }.map { it to gradleProject.toModuleId() }
            }
            .toMap()
      )

    fun IdeAndroidProjectImpl.populateBaseFeature(gradleProject: BasicGradleProject): IdeAndroidProjectImpl {
      return if (this.projectType != IdeAndroidProjectType.PROJECT_TYPE_DYNAMIC_FEATURE) this
      else copy(baseFeature = indexedModels.dynamicFeatureToBaseFeatureMap[gradleProject.toModuleId()]?.gradlePath)
    }
    // Update results so that ideAndroidProject has baseFeature populated
    val updatedResults = results.map { (gradleProject, data) ->
      gradleProject to data.copy(ideAndroidProject = data.ideAndroidProject.populateBaseFeature(gradleProject))
    }

    val kmpProjectsData =
      if (syncOptions is SingleVariantSyncActionOptions && updatedResults.isNotEmpty() && kmpNonAndroidProjects.isNotEmpty()) {
        controller
          .run(
            buildModels.flatMap { buildModel ->
              buildModel.projects
                .filter { it in kmpNonAndroidProjects }
                .map { gradleProject ->
                  BuildAction { innerController ->
                    runCatching {
                      val kmpAndroidDependencySelection =
                        innerController.fetchOptionalModel(gradleProject, KotlinMultiplatformAndroidDependencySelection::class.java)
                      val legacyProperties =
                        if (kmpAndroidDependencySelection == null) {
                          getLegacyKmpAndroidGradlePluginProperties(innerController, gradleProject)
                        } else null
                      if (kmpAndroidDependencySelection != null || legacyProperties != null) {
                        gradleProject to
                          KmpAndroidProjectData(
                            dependencySelection = kmpAndroidDependencySelection,
                            declaredDependencies = innerController.fetchOptionalModel(gradleProject, DeclaredDependencies::class.java),
                            mavenCoordinates = innerController.fetchOptionalModel(gradleProject, ProjectMavenCoordinates::class.java),
                            legacyAndroidGradlePluginProperties = legacyProperties,
                          )
                      } else null
                    }
                      .onFailure { exceptionsPerProject += gradleProject to it }
                      .getOrNull()
                  }
                }
            }
          )
          .filterNotNull()
      } else emptyList()

    // Store the list of issues from the variant resolution if any.
    val variantsResolutionIssues = mutableMapOf<BasicGradleProject, Throwable>()
    try {
      if (syncOptions is SingleVariantSyncActionOptions) {
        val androidBuildIds =
          (updatedResults.map { it.first } + kmpProjectsData.map { it.first }).mapTo(mutableSetOf()) {
            BuildId(it.projectIdentifier.buildIdentifier.rootDir)
          }
        val includedBuildSubstitutions =
          fetchIncludedBuildSubstitutions(buildModels, rootBuildId.asFile, androidBuildIds) { builds, fetch ->
            controller.run(builds.map { buildModel -> BuildAction { actionController -> fetch(buildModel, actionController) } })
          }
        setupProjectsVariantsAndConsume(
          updatedResults,
          syncOptions,
          modelConsumer,
          cachedModels,
          variantsResolutionIssues,
          kmpProjectsData,
          includedBuildSubstitutions,
        )
      } else {
        // Resolve the selected variant's ABI for every project before consuming any models so a fatal NO_VALID_NATIVE_ABI_FOUND aborts
        // cleanly without partial model emission. Non-selected variant ABI failures are isolated per variant in
        // PhasedSyncAdditionalModelProvider, matching VariantDiscovery.syncAllVariants().
        val resolvedAbisByProject = updatedResults.associate { (gradleProject, data) ->
          gradleProject to chooseAbiToRequest(data.ideNativeModule, data.selectedVariantName, null)
        }
        updatedResults.forEach { (gradleProject, data) ->
          cacheAndroidDataAndConsumeProjectVariant(
            gradleProject,
            data.selectedVariantName,
            modelConsumer,
            cachedModels,
            data.modelVersions,
            data.ideAndroidProject,
            data.shouldSkipRuntimeClassPathForLibraries,
            // Outgoing project dependencies are only used to skip library runtime classpaths during SingleVariantSyncActionOptions.
            emptyList(),
            resolvedAbisByProject[gradleProject],
            data.ideNativeModule,
          )
        }
      }
    } catch (e: AndroidSyncException) {
      reportSyncExceptionAndClearCachedModels(e, buildModels, modelConsumer)
      return
    }

    // Consume the required models only after variant and ABI resolution succeed so a fatal AndroidSyncException never leaves partial
    // models (e.g. Versions without GradleProject/IdeBasicVariantName) in the consumer.
    updatedResults.forEach { (gradleProject, data) ->
      modelConsumer.consumeProjectModel(gradleProject, data.versions, Versions::class.java)
      modelConsumer.consumeProjectModel(gradleProject, data.basicAndroidProject, BasicAndroidProject::class.java)
      modelConsumer.consumeProjectModel(gradleProject, data.androidProject, AndroidProject::class.java)
      modelConsumer.consumeProjectModel(gradleProject, data.androidDsl, AndroidDsl::class.java)
      modelConsumer.consumeProjectModel(gradleProject, data.declaredDependencies, DeclaredDependencies::class.java)
      modelConsumer.consumeProjectModel(gradleProject, data.gradlePluginModel, GradlePluginModel::class.java)
      modelConsumer.consumeProjectModel(gradleProject, data.gradleTaskModel, GradleTaskModel::class.java)
      modelConsumer.consumeProjectModel(gradleProject, data.ideAndroidProject, IdeAndroidProject::class.java)
    }

    // Fetch the KAPT models here now that we have the correct selected variant value for all the projects.
    controller
      .run(
        buildModels.flatMap { buildModel ->
          buildModel.projects.mapNotNull { gradleProject ->
            BuildAction { innerController ->
              // If this is not a project that we support , then we should not fetch the KAPT model in this case.
              val data = cachedModels.data[gradleProject] ?: return@BuildAction null
              val selectedVariantName =
                when (syncOptions) {
                  is SingleVariantSyncActionOptions -> data.selectedVariantName
                  // Without a selected variant name, the KAPT model is requested for all variants.
                  is AllVariantsSyncActionOptions -> null
                }
              val kaptModel = innerController.fetchKaptGradleModel(gradleProject, selectedVariantName)
              kaptModel?.let { gradleProject to it }
            }
          }
        }
      )
      .filterNotNull()
      .forEach { (gradleProject, kaptModel) ->
        cachedModels.setKaptGradleModel(gradleProject, kaptModel)
        modelConsumer.consumeProjectModel(gradleProject, kaptModel, KaptGradleModel::class.java)
      }

    populateGradleProjectModel(controller, buildModels, modelConsumer, exceptionsPerProject)

    val legacyProblems =
      updatedResults.associate { (gradleProject, data) ->
        gradleProject to data.legacyAndroidGradlePluginProperties.getProblemsAsSyncIssues()
      } +
        kmpProjectsData.associate { (gradleProject, data) ->
          gradleProject to data.legacyAndroidGradlePluginProperties.getProblemsAsSyncIssues()
        }
    // Cache the exceptions and sync issues caught till this stage.
    val exceptionsPerProjectMap =
      exceptionsPerProject.groupBy({ it.first }) { it.second }.filter { (_, exceptions) -> exceptions.isNotEmpty() }

    buildModels.flatMap { buildModel ->
      buildModel.projects.mapNotNull { gradleProject ->
        cachedModels.exceptionsAndSyncIssues[gradleProject] =
          IdeAndroidSyncIssuesAndExceptions(
            syncIssues =
              cachedModels.exceptionsAndSyncIssues[gradleProject]?.syncIssues.orEmpty() +
                variantsResolutionIssues[gradleProject]?.let { listOf(it.toIdeSyncIssue()) }.orEmpty() +
                legacyProblems[gradleProject].orEmpty(),
            exceptions = exceptionsPerProjectMap[gradleProject] ?: emptyList(),
          )
      }
    }
  }

  private fun reportSyncExceptionAndClearCachedModels(
    e: AndroidSyncException,
    buildModels: Collection<GradleBuild>,
    modelConsumer: ProjectImportModelProvider.GradleModelConsumer,
  ) {
    modelConsumer.consumeBuildModel(
      buildModels.first(),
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
    cachedModels.clear() // Clear versions so later phased sync providers don't process modules
    cachedModels.markBuildWithSyncErrors()
  }
}

private fun verifyIncompatibleAgpVersionsAreNotUsedOrFailSync(
  cachedModels: ModelProviderCachedData,
  controller: BuildController,
  buildModels: Collection<GradleBuild>,
  isResilientSyncEnabled: Boolean,
) {
  // Fail Sync if we do not use the same AGP version across all the android projects.
  if (cachedModels.versions.values.map { it.agp }.distinct().size > 1) {
    val buildIdMap = buildBuildPathMap(controller, buildModels).entries.associate { (buildPath, buildId) -> buildId to buildPath }
    val agpVersionsAndGradleBuilds =
      cachedModels.versions.map { (gradleProject, versions) ->
        // Both buildIdMap (via buildBuildPathMap) and gradleProject use Gradle's BuildIdentifier.rootDir directly.
        val buildId = BuildId(gradleProject.projectIdentifier.buildIdentifier.rootDir)
        val buildPath =
          buildIdMap[buildId]
            ?: if (isResilientSyncEnabled) {
              buildId.asString
            } else {
              error("Build not found: $buildId \n available builds $buildIdMap")
            }
        versions.agp to buildPath
      }
    throw AgpVersionsMismatch(agpVersionsAndGradleBuilds)
  }
}

private fun populateGradleProjectModel(
  controller: BuildController,
  buildModels: MutableCollection<out GradleBuild>,
  modelConsumer: ProjectImportModelProvider.GradleModelConsumer,
  exceptionsPerProject: MutableList<Pair<BasicGradleProject, Throwable>>,
) {
  buildModels
    .mapNotNull { it.rootProject }
    .distinct()
    .forEach { projectModel ->
      runCatching {
        val basicModelsMap = projectModel.getAllChildren { it.children.toList() }.associateBy { it.path }

        // GradleProject is a built-in Gradle model that should always exist for the root project.
        controller.fetchRequiredModel(projectModel, GradleProject::class.java)?.let {
          it
            .getAllChildren { it.children.toList() }
            .forEach { gradleProject ->
              basicModelsMap[gradleProject.path]?.let { basicProject ->
                modelConsumer.consumeProjectModel(basicProject, gradleProject, GradleProject::class.java)
              }
            }
        }
      }
        .onFailure { exceptionsPerProject += projectModel to it }
    }
}

private val LOG = logger<PhasedSyncProjectModelProvider>()

/** Use [Modules.createUniqueModuleId] to provide module id. */
internal fun computeVariantAndAbiToBeSynced(
  syncOptions: SingleVariantSyncActionOptions,
  moduleId: String,
  basicAndroidProject: BasicAndroidProject,
  defaultVariantName: String?,
  ideNativeModule: IdeNativeModule?,
): Pair<String?, String?> {
  if (basicAndroidProject.variants.isEmpty()) {
    return null to null
  }
  val allVariantNames = basicAndroidProject.variants.map { it.name }
  // Variant selected by the last sync if it still exists, otherwise the default variant specified by the build script.
  val baseVariantName =
    syncOptions.selectedVariants
      .getSelectedVariant(moduleId)
      .takeIf { allVariantNames.contains(it) }
      ?.also { LOG.debug("Picked selected variant from last sync $it for $moduleId") }
      ?: defaultVariantName.also { LOG.debug("Picked the default variant $it for $moduleId") }
      ?: return null to null
  val baseAbi = syncOptions.selectedVariants.getSelectedAbi(moduleId)

  val switchVariantRequest = syncOptions.switchVariantRequest
  if (switchVariantRequest?.moduleId != moduleId) {
    return baseVariantName to baseAbi
  }

  fun variantContainsAbi(variantName: String, abi: String): Boolean = ideNativeModule.getVariantAbiNames(variantName)?.contains(abi) == true

  fun firstVariantContainingAbi(abi: String): String? =
    (setOfNotNull(defaultVariantName) + allVariantNames).firstOrNull { variantContainsAbi(it, abi) }

  val requestedAbi = switchVariantRequest.abi
  val selectedVariantName =
    when (requestedAbi) {
      null -> switchVariantRequest.variantName
      else ->
        if (variantContainsAbi(switchVariantRequest.variantName ?: baseVariantName, requestedAbi)) {
          switchVariantRequest.variantName
        } else {
          firstVariantContainingAbi(requestedAbi)
        }
    }?.also { LOG.debug("Picked user-selected variant $it for $moduleId") } ?: baseVariantName
  val selectedAbi = requestedAbi?.takeIf { variantContainsAbi(selectedVariantName, it) } ?: baseAbi
  return selectedVariantName to selectedAbi
}

/** Cache the current variant's buildTypes + fallbacks, and flavors + fallbacks. */
fun BasicGradleProject.moduleId() = Modules.createUniqueModuleId(projectIdentifier.buildIdentifier.rootDir, path)

fun <T> T.getAllChildren(childrenFunction: (T) -> List<out T>): List<T> {
  val result = mutableListOf<T>(this)
  val stack = ArrayDeque<T>(result)
  while (stack.isNotEmpty()) {
    val next = stack.removeLast()
    val children = childrenFunction(next)
    result.addAll(children)
    stack.addAll(children)
  }
  return result
}

private fun shouldSkipRuntimeClasspathForLibraries(flags: AndroidGradlePluginProjectFlags, gradlePropertiesModel: GradlePropertiesModel) =
  !AndroidGradlePluginProjectFlags.BooleanFlag.ENABLE_COMPILE_RUNTIME_CLASSPATH_ALIGNMENT.getValue(
    flags,
    true,
  ) || // true because we always used to align
    AndroidGradlePluginProjectFlags.BooleanFlag.EXCLUDE_LIBRARY_COMPONENTS_FROM_CONSTRAINTS.getValue(
      flags,
      gradlePropertiesModel.excludeLibraryComponentsFromConstraints,
    )

// GradlePluginModel is registered on all projects by AndroidStudioToolingPlugin.
private fun BasicGradleProject.hasKotlinMultiplatformPlugin(controller: BuildController) =
  controller.fetchRequiredModel(this, GradlePluginModel::class.java)?.hasKotlinMultiPlatform() == true

private fun Versions.hasV2Modules() = this.convert()[ModelFeature.HAS_V2_MODELS] == true

/** Helper method to run a collection of [BuildAction]s that return booleans to make sure they are all true. */
private fun BuildController.all(actions: Collection<BuildAction<Boolean>>) = run(actions).all { it }
