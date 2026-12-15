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
package com.android.tools.idea.gradle.project.sync

import com.android.builder.model.v2.dsl.BuildType
import com.android.builder.model.v2.dsl.ProductFlavor
import com.android.builder.model.v2.ide.BasicVariant
import com.android.builder.model.v2.ide.ProjectType
import com.android.builder.model.v2.ide.SourceProvider
import com.android.builder.model.v2.ide.SourceSetContainer
import com.android.builder.model.v2.models.AndroidDsl
import com.android.builder.model.v2.models.AndroidProject
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.Versions
import com.android.builder.model.v2.models.kmp.KotlinMultiplatformAndroidDependencySelection
import com.android.ide.common.gradle.Module as ExternalModule
import com.android.ide.gradle.model.GradlePluginModel
import com.android.ide.gradle.model.LegacyAndroidGradlePluginProperties
import com.android.ide.gradle.model.builder.IncludedBuildSubstitutions
import com.android.ide.gradle.model.builder.IncludedBuildSubstitutionsImpl
import com.android.ide.gradle.model.builder.ProjectMavenCoordinates
import com.android.ide.gradle.model.dependencies.DeclaredDependencies
import com.android.tools.idea.gradle.model.IdeBasicVariantName
import com.android.tools.idea.gradle.model.IdeSyncIssue
import com.android.tools.idea.gradle.model.IdeSyncIssue.Companion.SEVERITY_WARNING
import com.android.tools.idea.gradle.model.IdeSyncIssue.Companion.TYPE_GENERIC
import com.android.tools.idea.gradle.model.impl.IdeAndroidProjectImpl
import com.android.tools.idea.gradle.model.impl.IdeBasicVariantNameImpl
import com.android.tools.idea.gradle.model.impl.IdeSyncIssueImpl
import com.android.tools.idea.gradle.model.ndk.v2.IdeNativeModule
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.io.FileUtil
import java.io.File
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.forEach
import kotlin.collections.mutableMapOf
import kotlin.collections.set
import kotlinx.collections.immutable.toImmutableMap
import org.gradle.tooling.BuildController
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.jetbrains.plugins.gradle.model.GradleTaskModel
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider

private const val PRIORITY_USER_REQUEST = 0
private const val PRIORITY_APP_MODULE = 1
private const val PRIORITY_DEFAULT = 2

private val LOG = logger<VariantResolutionContext>()

/**
 * Base node for projects participating in dependency-aware variant resolution (both classic Android modules and single-variant
 * `com.android.kotlin.multiplatform.library` modules).
 */
sealed class ProjectDataMappingNode(
  val declaredDependencies: DeclaredDependencies?,
  val moduleId: String,
  val mavenCoordinates: ProjectMavenCoordinates? = null,
  var isSeen: Boolean = false,
) {
  /** All the outgoing project dependencies (`producerModuleId -> configurations`), populated across same-build and cross-build edges. */
  internal lateinit var allOutgoingProjectDependencies: Map<String, Set<String>>
}

/**
 * A util Data Adapter class to bridge different project Sync models (phased-sync and legacy-sync) inputs to the variant resolution engine.
 */
class AndroidProjectDataMappingNode(
  val modelVersions: ModelVersions,
  val basicAndroidProject: BasicAndroidProject,
  val androidProject: AndroidProject?,
  val androidDsl: AndroidDsl,
  declaredDependencies: DeclaredDependencies?,
  var selectedVariantName: String?,
  val legacyAndroidGradlePluginProperties: LegacyAndroidGradlePluginProperties?,
  moduleId: String,
  mavenCoordinates: ProjectMavenCoordinates? = null,
  isSeen: Boolean = false,
  val ideNativeModule: IdeNativeModule? = null,
  var selectedAbiName: String? = null,
) : ProjectDataMappingNode(declaredDependencies, moduleId, mavenCoordinates, isSeen) {
  // Only instantiate these if we need to use attributes resolution disambiguation logic.
  val productFlavorsByDimensionAndName: Map<Pair<String, String>, ProductFlavor> by
    lazy(LazyThreadSafetyMode.PUBLICATION) { androidDsl.productFlavors.associateBy { (it.dimension ?: "") to it.name } }

  val buildTypesByName: Map<String, BuildType> by lazy(LazyThreadSafetyMode.PUBLICATION) { androidDsl.buildTypes.associateBy { it.name } }
}

/**
 * Graph node for a `com.android.kotlin.multiplatform.library` module. These modules are single-variant (no build types or product flavors),
 * so they do not select a variant themselves; instead they tunnel upstream consumer requirements and/or apply their
 * [KotlinMultiplatformAndroidDependencySelection] (`localDependencySelection`) to outgoing Android library dependencies.
 */
class KmpAndroidProjectDataMappingNode(
  val dependencySelection: KotlinMultiplatformAndroidDependencySelection?,
  val legacyAndroidGradlePluginProperties: LegacyAndroidGradlePluginProperties? = null,
  declaredDependencies: DeclaredDependencies?,
  moduleId: String,
  mavenCoordinates: ProjectMavenCoordinates? = null,
  isSeen: Boolean = false,
) : ProjectDataMappingNode(declaredDependencies, moduleId, mavenCoordinates, isSeen)

data class KmpAndroidProjectData(
  val dependencySelection: KotlinMultiplatformAndroidDependencySelection?,
  val declaredDependencies: DeclaredDependencies?,
  val mavenCoordinates: ProjectMavenCoordinates? = null,
  val legacyAndroidGradlePluginProperties: LegacyAndroidGradlePluginProperties? = null,
)

data class AndroidProjectData(
  val versions: Versions,
  val modelVersions: ModelVersions,
  val basicAndroidProject: BasicAndroidProject,
  val androidProject: AndroidProject,
  val androidDsl: AndroidDsl,
  val declaredDependencies: DeclaredDependencies,
  val gradlePluginModel: GradlePluginModel,
  val gradleTaskModel: GradleTaskModel,
  val ideAndroidProject: IdeAndroidProjectImpl,
  var selectedVariantName: String,
  val shouldSkipRuntimeClassPathForLibraries: Boolean,
  val legacyAndroidGradlePluginProperties: LegacyAndroidGradlePluginProperties?,
  val mavenCoordinates: ProjectMavenCoordinates? = null,
  val ideNativeModule: IdeNativeModule? = null,
  var selectedAbiName: String? = null,
)

/**
 * Returns the included [GradleBuild]s (excluding [rootBuildRootDir]) that contain at least one Android project in [androidBuildIds], or an
 * empty list when all Android projects belong to a single build (so `buildSrc` / non-Android plugin builds are never queried).
 */
internal fun selectIncludedAndroidBuilds(
  buildModels: Collection<GradleBuild>,
  rootBuildRootDir: File,
  androidBuildIds: Set<BuildId>,
): List<GradleBuild> {
  if (androidBuildIds.size <= 1) return emptyList()
  return buildModels.filter { buildModel ->
    val buildRootDir = buildModel.buildIdentifier.rootDir
    !FileUtil.filesEqual(buildRootDir, rootBuildRootDir) && BuildId(buildRootDir) in androidBuildIds
  }
}

/**
 * Fetches [IncludedBuildSubstitutions] for each included Android build in [buildModels], safely falling back to
 * [IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK] when the model is unavailable (`null`) or any failure occurs (per-build or
 * batch-level) so sync never crashes and affected included builds fall back to their default variants with no cross-build propagation.
 */
internal fun fetchIncludedBuildSubstitutions(
  buildModels: Collection<GradleBuild>,
  rootBuildRootDir: File,
  androidBuildIds: Set<BuildId>,
  runBatch:
    (
      List<GradleBuild>,
      (GradleBuild, BuildController) -> Pair<BuildId, IncludedBuildSubstitutions>,
    ) -> List<Pair<BuildId, IncludedBuildSubstitutions>>,
): Map<BuildId, IncludedBuildSubstitutions> {
  val buildsToQuery = selectIncludedAndroidBuilds(buildModels, rootBuildRootDir, androidBuildIds)
  if (buildsToQuery.isEmpty()) return emptyMap()
  val fetchForBuild: (GradleBuild, BuildController) -> Pair<BuildId, IncludedBuildSubstitutions> = { buildModel, controller ->
    val buildId = BuildId(buildModel.buildIdentifier.rootDir)
    val substitutions = runCatching {
      controller.findModel(buildModel.rootProject, IncludedBuildSubstitutions::class.java)
        ?: IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK.also {
          LOG.warn("IncludedBuildSubstitutions model unavailable for ${buildModel.rootProject.name}; disabling cross-build propagation")
        }
    }
      .onFailure { LOG.warn("Failed to fetch IncludedBuildSubstitutions for ${buildModel.rootProject.name}", it) }
      .getOrElse { IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK }
    buildId to substitutions
  }
  return runCatching { runBatch(buildsToQuery, fetchForBuild).toMap() }
    .onFailure { LOG.warn("Failed to fetch IncludedBuildSubstitutions; disabling cross-build variant propagation", it) }
    .getOrElse {
      buildsToQuery.associate { BuildId(it.buildIdentifier.rootDir) to IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK }
    }
}

/**
 * A local Gradle project that can be substituted for an external `(group, name)` Maven coordinate in a composite build.
 *
 * @property project The target [BasicGradleProject] in an included build.
 * @property requiredVersion Optional exact version constraint from an explicit `substitute(module("group:name:version")).using(...)` rule.
 *   When `null` (default auto-substitution or versionless `module("group:name")`), any requested version matches.
 */
internal data class SubstitutedProject(val project: BasicGradleProject, val requiredVersion: String? = null)

/**
 * Builds a lookup map of ([ExternalModule]) to matching [SubstitutedProject]s across all builds, or empty map if there is a single build.
 *
 * For each build in the composite:
 * - If [includedBuildSubstitutions] reports `hasExplicitSubstitutions == true` for that build, Gradle disables default `(project.group,
 *   project.name)` auto-substitution for the entire included build and applies only its explicitly declared rules; we therefore skip
 *   [ProjectMavenCoordinates] for that build and index only its static [IncludedBuildSubstitutions.explicitSubstitutions] (preserving any
 *   exact version constraint). Unmapped projects (including those matched only via dynamic `all { ... }` rules) receive no incoming
 *   cross-build edges and fall back to their default variant.
 * - Otherwise, Gradle's default composite auto-substitution applies and each project is indexed by its `(group, name)` from
 *   [ProjectMavenCoordinates] regardless of version (`requiredVersion = null`).
 */
internal fun buildCoordinatesToProjectsMap(
  projectsToMavenCoordinates: Collection<Pair<BasicGradleProject, ProjectMavenCoordinates?>>,
  includedBuildSubstitutions: Map<BuildId, IncludedBuildSubstitutions> = emptyMap(),
): Map<ExternalModule, List<SubstitutedProject>> {
  // Cross-build coordinate matching only applies when there are multiple builds in the composite.
  val firstRootDir = projectsToMavenCoordinates.firstOrNull()?.first?.projectIdentifier?.buildIdentifier?.rootDir ?: return emptyMap()
  if (projectsToMavenCoordinates.all { FileUtil.filesEqual(it.first.projectIdentifier.buildIdentifier.rootDir, firstRootDir) }) {
    return emptyMap()
  }
  // Map of each external module's Maven coordinates to candidate substituted Gradle projects.
  val coordinatesToTargets = mutableMapOf<ExternalModule, MutableList<SubstitutedProject>>()
  val projectsByBuild = projectsToMavenCoordinates.groupBy { (gradleProject, _) ->
    BuildId(gradleProject.projectIdentifier.buildIdentifier.rootDir)
  }

  // Handle included builds' project substitution rules.
  projectsByBuild.forEach { (buildId, buildProjects) ->
    val substitutions = includedBuildSubstitutions[buildId]
    // If the build has any explicit substitution rules, they override Maven coordinates for all Gradle projects belonging to it.
    // Gradle projects in that build without an explicit rule won't be matched at all as they won't be added to coordinatesToTargets.
    if (substitutions?.hasExplicitSubstitutions == true) {
      val projectsByPath = buildProjects.associate { (gradleProject, _) -> gradleProject.path to gradleProject }
      substitutions.explicitSubstitutions.forEach { rule ->
        // Only module -> project rules are recorded here (module -> module and project -> module target external Maven artifacts, which
        // have no local Gradle project variant to resolve). Look up the target Gradle project within this included build.
        val targetProject = projectsByPath[rule.targetProjectPath] ?: return@forEach
        coordinatesToTargets
          .getOrPut(ExternalModule(rule.group, rule.name)) { mutableListOf() }
          .add(SubstitutedProject(project = targetProject, requiredVersion = rule.version))
      }
    } else {
      // As we don't have any sub-rules, then we just carry on using the maven coordinates for matching here.
      buildProjects.forEach { (gradleProject, coordinates) ->
        if (coordinates != null) {
          coordinatesToTargets
            .getOrPut(ExternalModule(coordinates.group, coordinates.name)) { mutableListOf() }
            .add(SubstitutedProject(project = gradleProject, requiredVersion = null))
        }
      }
    }
  }
  return coordinatesToTargets
}

/**
 * Process and merge all outgoing project dependencies for a consumer project into a unified map of `(producerModuleId -> configurations)`.
 * - **Same-build dependencies**: Resolved from [DeclaredDependencies.allOutgoingProjectsDependenciesToConfigurations] using the Gradle
 *   project path within [consumerBuildRootDir].
 * - **Cross-build dependencies**: Resolved from [DeclaredDependencies.allOutgoingExternalModuleDependencies] by matching Maven `(group,
 *   name)` (and optional exact `version` for version-constrained explicit substitutions) against [coordinatesToProjects], restricted to
 *   target projects in other builds (`targetBuildRootDir != consumerBuildRootDir`).
 *
 * @param consumerBuildRootDir The build root directory (`buildIdentifier.rootDir`) of the consuming project.
 * @param declaredDependencies The [DeclaredDependencies] collected for the consuming project.
 * @param coordinatesToProjects Map built by [buildCoordinatesToProjectsMap] for cross-build coordinate resolution.
 * @return Map from each target project's unique `moduleId` ([Modules.createUniqueModuleId]) to the set of consumer configuration names
 *   declaring that dependency.
 */
internal fun processAllOutgoingProjectDependencies(
  consumerBuildRootDir: File,
  declaredDependencies: DeclaredDependencies?,
  coordinatesToProjects: Map<ExternalModule, List<SubstitutedProject>>,
): Map<String, Set<String>> {
  // If the current project doesn't have dependencies, then we don't need to process its dependencies.
  if (declaredDependencies == null) return emptyMap()
  val mergedProjectsDependencies = mutableMapOf<String, MutableSet<String>>()

  // 1. Same-build project dependencies (by Gradle path).
  declaredDependencies.allOutgoingProjectsDependenciesToConfigurations.forEach { (dependencyPath, configurations) ->
    val producerModuleId = Modules.createUniqueModuleId(consumerBuildRootDir, dependencyPath)
    mergedProjectsDependencies.getOrPut(producerModuleId) { mutableSetOf() }.addAll(configurations)
  }

  // 2. Cross-build composite dependencies (by Maven group and artifact name, plus optional exact version, across other builds).
  if (coordinatesToProjects.isNotEmpty()) {
    declaredDependencies.allOutgoingExternalModuleDependencies.forEach { (configurationName, coordinatesList) ->
      coordinatesList.forEach { coordinates ->
        // Gradle parses group-less notation (e.g. ":my-lib:1.0") with group == null and normalizes null -> "" during substitution.
        val group = coordinates.group.orEmpty()
        coordinatesToProjects[ExternalModule(group, coordinates.name)]?.forEach { target ->
          val versionMatches = target.requiredVersion == null || coordinates.version == target.requiredVersion
          // Gradle composite substitution never substitutes external coordinates with a subproject from the same build.
          if (versionMatches && !FileUtil.filesEqual(target.project.projectIdentifier.buildIdentifier.rootDir, consumerBuildRootDir)) {
            mergedProjectsDependencies.getOrPut(target.project.moduleId()) { mutableSetOf() }.add(configurationName)
          }
        }
      }
    }
  }

  return mergedProjectsDependencies
}

/**
 * Computes and stores [ProjectDataMappingNode.allOutgoingProjectDependencies] for every node in [projectsNodes] so the resolved dependency
 * edges can be reused across sorting, variant propagation and caching.
 */
private fun populateAllOutgoingProjectDependencies(
  projectsNodes: List<Pair<BasicGradleProject, ProjectDataMappingNode>>,
  includedBuildSubstitutions: Map<BuildId, IncludedBuildSubstitutions> = emptyMap(),
) {
  val coordinatesToProjects =
    buildCoordinatesToProjectsMap(
      projectsNodes.map { (gradleProject, node) -> gradleProject to node.mavenCoordinates },
      includedBuildSubstitutions,
    )
  projectsNodes.forEach { (gradleProject, node) ->
    node.allOutgoingProjectDependencies =
      processAllOutgoingProjectDependencies(
        consumerBuildRootDir = gradleProject.projectIdentifier.buildIdentifier.rootDir,
        declaredDependencies = node.declaredDependencies,
        coordinatesToProjects = coordinatesToProjects,
      )
  }
}

/** Encapsulates the state of variant resolution across all projects during a sync phase. */
class VariantResolutionContext {
  /** Map of project identity (moduleId()) to the variant requirements pushed from its consumers. */
  val projectVariantRequirements = mutableMapOf<String, VariantRequirement>()

  /** Map of project identity to the final variant selection (Registry of Outcomes). */
  val projectToSelectedVariants = mutableMapOf<String, VariantAndPriority>()

  /**
   * Records [incoming] as the variant requirement for [dependencyId]:
   * - Higher priority (smaller number) overwrites an existing requirement.
   * - On equal priority, preserves an incoming non-null [VariantRequirement.abiRequirement] if the existing requirement came from a
   *   non-native consumer (`abiRequirement == null`), preventing consumer iteration order from dropping native ABI propagation.
   */
  fun recordRequirement(dependencyId: String, incoming: VariantRequirement) {
    val existing = projectVariantRequirements[dependencyId]
    when {
      existing == null || incoming.priority < existing.priority -> {
        projectVariantRequirements[dependencyId] = incoming
      }
      incoming.priority == existing.priority && existing.abiRequirement == null && incoming.abiRequirement != null -> {
        projectVariantRequirements[dependencyId] = existing.copy(abiRequirement = incoming.abiRequirement)
      }
    }
  }
}

/** The group of requirements defining a project's variant resolution. */
data class VariantRequirement(
  /** The expected variant, or null when the requirement originates from a variant-less KMP Android library's `localDependencySelection`. */
  val variant: BasicVariant?,
  /** The expected buildType details including the fallbacks. */
  val buildTypeRequirement: VariantAttributeAndFallbacks? = null,
  /** The expected productFlavors requirements and their fallbacks. */
  val flavorRequirements: Map<String, VariantAttributeAndFallbacks> = emptyMap(),
  /** The expected missingDimensionStrategy information. */
  val missingDimensionStrategies: Map<String, MissingDimensionStrategies> = emptyMap(),
  /** The priority of this expected variant (used to compare consumers priority) */
  val priority: Int,
  /** The ABI propagated from an upstream native consumer (tunneled through non-native intermediate modules). */
  val abiRequirement: String? = null,
)

/**
 * Entry point for variant selection / matching and model consumption for all the Android projects.
 *
 * This handles topological resolution of the projects variants:
 * 1. sort projects by priority.
 * 2. Then, processes projects in priority batches to resolve final variants for each project, and propagate the selection across
 *    dependencies.
 * 4. Finally, we consume the resulting [IdeBasicVariantName] for each project and updates the [cachedModels].
 *
 * @param projectsData The list of projects and their associated [AndroidProjectData].
 * @param syncOptions that contains the variant switching request (if it exists).
 * @param modelConsumer to report the resolved variant models back to the IDE.
 * @param cachedModels A cache for storing resolved data to be used by other model builders across different sync phases.
 * @param variantsResolutionIssues A map to collect any exceptions that occurred during variant resolution for each project.
 */
fun setupProjectsVariantsAndConsume(
  projectsData: List<Pair<BasicGradleProject, AndroidProjectData>>,
  syncOptions: SyncActionOptions,
  modelConsumer: ProjectImportModelProvider.GradleModelConsumer?,
  cachedModels: ModelProviderCachedData?,
  variantsResolutionIssues: MutableMap<BasicGradleProject, Throwable>,
  kmpProjectsData: List<Pair<BasicGradleProject, KmpAndroidProjectData>> = emptyList(),
  includedBuildSubstitutions: Map<BuildId, IncludedBuildSubstitutions> = emptyMap(),
) {
  val projectNodesRegistry: List<Pair<BasicGradleProject, ProjectDataMappingNode>> =
    projectsData.map { (gradleProject, androidData) ->
      gradleProject to
        AndroidProjectDataMappingNode(
          modelVersions = androidData.modelVersions,
          basicAndroidProject = androidData.basicAndroidProject,
          androidProject = androidData.androidProject,
          androidDsl = androidData.androidDsl,
          declaredDependencies = androidData.declaredDependencies,
          selectedVariantName = androidData.selectedVariantName,
          legacyAndroidGradlePluginProperties = androidData.legacyAndroidGradlePluginProperties,
          moduleId = gradleProject.moduleId(),
          mavenCoordinates = androidData.mavenCoordinates,
          ideNativeModule = androidData.ideNativeModule,
          selectedAbiName = androidData.selectedAbiName,
        )
    } +
      kmpProjectsData.map { (gradleProject, kmpData) ->
        gradleProject to
          KmpAndroidProjectDataMappingNode(
            dependencySelection = kmpData.dependencySelection,
            legacyAndroidGradlePluginProperties = kmpData.legacyAndroidGradlePluginProperties,
            declaredDependencies = kmpData.declaredDependencies,
            moduleId = gradleProject.moduleId(),
            mavenCoordinates = kmpData.mavenCoordinates,
          )
      }

  // Now sort the projects based on their priority criteria (projectType + number of incoming dependencies).
  val projectsWithPriority = sortProjectsByPriority(projectNodesRegistry, syncOptions, includedBuildSubstitutions)
  val resultsForVariants = resolveVariantsCore(projectsWithPriority, variantsResolutionIssues)
  val nodesByProject = projectNodesRegistry.toMap()

  projectsData.forEach { (gradleProject, androidProjectContext) ->
    // Update the selected variant and ABI for this project if there were no exceptions thrown: this is important because this data is
    // passed through to other model builders.
    resultsForVariants[gradleProject]?.let { resolved ->
      resolved.variantName?.let { androidProjectContext.selectedVariantName = it }
      androidProjectContext.selectedAbiName = resolved.abiName
    }

    cacheAndroidDataAndConsumeProjectVariant(
      gradleProject,
      androidProjectContext.selectedVariantName,
      modelConsumer,
      cachedModels,
      androidProjectContext.modelVersions,
      androidProjectContext.ideAndroidProject,
      androidProjectContext.shouldSkipRuntimeClassPathForLibraries,
      nodesByProject[gradleProject]?.allOutgoingProjectDependencies?.keys?.toList().orEmpty(),
      androidProjectContext.selectedAbiName,
      androidProjectContext.ideNativeModule,
    )
  }
  if (cachedModels != null) {
    kmpProjectsData.forEach { (gradleProject, _) ->
      val outgoing = nodesByProject[gradleProject]?.allOutgoingProjectDependencies?.keys?.toList().orEmpty()
      if (outgoing.isNotEmpty()) {
        cachedModels.kmpOutgoingProjectDependencies[gradleProject] = outgoing
      }
    }
  }
}

internal fun cacheAndroidDataAndConsumeProjectVariant(
  gradleProject: BasicGradleProject,
  variantName: String,
  modelConsumer: ProjectImportModelProvider.GradleModelConsumer?,
  cachedModels: ModelProviderCachedData?,
  modelVersions: ModelVersions,
  ideAndroidProject: IdeAndroidProjectImpl,
  shouldSkipRuntimeClassPathForLibraries: Boolean,
  allOutgoingProjectsDependencies: List<String>,
  selectedAbiName: String? = null,
  ideNativeModule: IdeNativeModule? = null,
) {
  val variantNameModel = IdeBasicVariantNameImpl(variantName)
  // Consume the Selected Variant
  modelConsumer?.consumeProjectModel(gradleProject, variantNameModel, IdeBasicVariantName::class.java)
  // Cache the Android data.
  if (cachedModels != null) {
    // Set the cachedData variant value.
    cachedModels.data[gradleProject] =
      CachedAndroidProjectData(
        modelVersions,
        variantName,
        ideAndroidProject,
        shouldSkipRuntimeClassPathForLibraries,
        allOutgoingProjectsDependencies,
        selectedAbiName,
        ideNativeModule,
      )
  }
}

fun resolveVariantsForRegularSync(
  projectsData: List<Pair<BasicGradleProject, Pair<AndroidModule, String?>>>,
  syncOptions: SyncActionOptions,
  syncIssues: MutableMap<BasicGradleProject, Throwable>,
  kmpProjectsData: List<Pair<BasicGradleProject, KmpAndroidProjectData>> = emptyList(),
  includedBuildSubstitutions: Map<BuildId, IncludedBuildSubstitutions> = emptyMap(),
): Map<Int, List<Pair<AndroidModule, String>>> {
  val gradleProjectToModule = projectsData.associate { it.first to it.second.first }

  val projectNodesRegistry: List<Pair<BasicGradleProject, ProjectDataMappingNode>> =
    projectsData.map { (gradleProject, data) ->
      val (module, variant) = data
      gradleProject to
        AndroidProjectDataMappingNode(
          modelVersions = module.modelVersions,
          basicAndroidProject = checkNotNull(module.basicAndroidProject),
          androidProject = module.androidProjectV2,
          androidDsl = checkNotNull(module.androidDsl),
          declaredDependencies = module.declaredDependencies,
          selectedVariantName = variant,
          legacyAndroidGradlePluginProperties = module.legacyAndroidGradlePluginProperties,
          moduleId = gradleProject.moduleId(),
          mavenCoordinates = module.mavenCoordinates,
        )
    } +
      kmpProjectsData.map { (gradleProject, kmpData) ->
        gradleProject to
          KmpAndroidProjectDataMappingNode(
            dependencySelection = kmpData.dependencySelection,
            legacyAndroidGradlePluginProperties = kmpData.legacyAndroidGradlePluginProperties,
            declaredDependencies = kmpData.declaredDependencies,
            moduleId = gradleProject.moduleId(),
            mavenCoordinates = kmpData.mavenCoordinates,
          )
      }

  val projectsWithPriority = sortProjectsByPriority(projectNodesRegistry, syncOptions, includedBuildSubstitutions)

  val resultsForVariants = resolveVariantsCore(projectsWithPriority, syncIssues)

  return projectsWithPriority
    .mapValues { (_, batch) ->
      batch.mapNotNull { (gradleProject, _) ->
        val resolvedVariant = resultsForVariants[gradleProject]?.variantName ?: return@mapNotNull null
        val module = gradleProjectToModule[gradleProject] ?: return@mapNotNull null
        module to resolvedVariant
      }
    }
    .filterValues { it.isNotEmpty() }
}

private data class ResolvedVariantAndAbi(val variantName: String?, val abiName: String?)

internal fun IdeNativeModule?.getVariantAbiNames(variantName: String): Collection<String>? =
  this?.variants?.firstOrNull { it.name == variantName }?.abis?.map { it.name }

/**
 * Chooses the ABI to request for [variantName] given [selectedAbi]: prefers [selectedAbi] when supported by the variant, otherwise `"x86"`,
 * otherwise the alphabetically first ABI. Throws [AndroidSyncException] with [AndroidSyncExceptionType.NO_VALID_NATIVE_ABI_FOUND] when a
 * native module's variant exposes no valid ABIs.
 */
internal fun chooseAbiToRequest(ideNativeModule: IdeNativeModule?, variantName: String, selectedAbi: String?): String? {
  if (ideNativeModule == null) return null
  val abiNames = ideNativeModule.getVariantAbiNames(variantName) ?: return null
  return (if (selectedAbi != null && abiNames.contains(selectedAbi)) selectedAbi else abiNames.getDefaultOrFirstItem("x86"))
    ?: throw AndroidSyncException(AndroidSyncExceptionType.NO_VALID_NATIVE_ABI_FOUND, "No valid Native abi found to request!")
}

/** Generic variant resolution entry point that can be used by both Phased Sync and Standard Sync. */
private fun resolveVariantsCore(
  projectsWithPriority: Map<Int, List<Pair<BasicGradleProject, ProjectDataMappingNode>>>,
  variantsResolutionIssues: MutableMap<BasicGradleProject, Throwable>,
): Map<BasicGradleProject, ResolvedVariantAndAbi> {
  val projectsAndVariant = mutableMapOf<BasicGradleProject, ResolvedVariantAndAbi>()
  val variantResolutionContext = VariantResolutionContext()

  // Resolve the variants at this stage handling each level of priority at a time, and considering the declared project dependencies.
  projectsWithPriority.forEach { (priority, nextBatch) ->
    nextBatch.forEach { (gradleProject, projectNode) ->
      if (projectNode.isSeen) return@forEach

      when (projectNode) {
        is AndroidProjectDataMappingNode -> {
          var selectedVariantName = projectNode.selectedVariantName
          var selectedAbiName = projectNode.selectedAbiName
          try {
            projectNode.isSeen = true
            if (selectedVariantName == null) throw IllegalStateException("No variants found for ${gradleProject.path}.")
            val resolved = getSelectedVariantAndAbi(gradleProject, projectNode, variantResolutionContext, priority)
            selectedVariantName = resolved.variantName
            selectedAbiName = resolved.abiName
          } catch (e: AndroidSyncException) {
            // Fatal sync exceptions (e.g. NO_VALID_NATIVE_ABI_FOUND) must abort sync rather than being downgraded to warning sync issues.
            throw e
          } catch (e: Exception) {
            variantsResolutionIssues[gradleProject] = e
            if (selectedVariantName != null) {
              selectedAbiName = chooseAbiToRequest(projectNode.ideNativeModule, selectedVariantName, selectedAbiName)
            }
          } finally {
            projectsAndVariant[gradleProject] = ResolvedVariantAndAbi(selectedVariantName, selectedAbiName)
          }
        }
        is KmpAndroidProjectDataMappingNode -> {
          projectNode.isSeen = true
          propagateVariantRequirementForKmpProject(gradleProject, projectNode, variantResolutionContext, priority)
        }
      }
    }
  }

  return projectsAndVariant
}

internal fun Throwable.toIdeSyncIssue(): IdeSyncIssue {
  val message = this.localizedMessage ?: this.toString()
  return IdeSyncIssueImpl(
    message = message,
    data = message,
    multiLineMessage = this.stackTraceAsMultiLineMessage(),
    severity = SEVERITY_WARNING,
    type = TYPE_GENERIC,
  )
}

/**
 * Returns the priority value for a given project.
 *
 * Priority 0: The project specifically requested for variant switching (highest intent). Priority 1: App modules (primary entry points for
 * the graph). Priority 2: All other modules.
 */
fun getPriorityValue(moduleId: String, syncOptions: SyncActionOptions, projectType: ProjectType) =
  when {
    // The project for which we are changing the selected variant has the highest priority.
    moduleId == (syncOptions as? SingleVariantSyncActionOptions)?.switchVariantRequest?.moduleId -> PRIORITY_USER_REQUEST
    // All app modules must be requested first since they are used to work out which variants to request for their dependencies.
    // The configurations requested here represent just what we know at this moment. Many of these modules will turn out to be
    // dependencies of others and will be visited sooner and the configurations created below will be discarded without being fetched.
    projectType == ProjectType.APPLICATION -> PRIORITY_APP_MODULE
    // The rest of the projects are treated as similar priority.
    else -> PRIORITY_DEFAULT
  }

/**
 * Groups projects into topological layers (batches) to ensure consumers resolve before producers.
 *
 * This ensures that when a module is resolved, all its consumers have already finished and contributed their resolution requirements
 * (strategies and fallbacks) to the global maps.
 */
fun sortProjectsByPriority(
  projectsNodes: List<Pair<BasicGradleProject, ProjectDataMappingNode>>,
  syncOptions: SyncActionOptions,
  includedBuildSubstitutions: Map<BuildId, IncludedBuildSubstitutions> = emptyMap(),
): Map<Int, List<Pair<BasicGradleProject, ProjectDataMappingNode>>> {
  populateAllOutgoingProjectDependencies(projectsNodes, includedBuildSubstitutions)
  val projectNodesByGradlePaths = projectsNodes.associateBy { it.second.moduleId }

  // 1. Build the mapping of each project to the # of incoming dependencies.
  val inWeight = mutableMapOf<String, Int>()
  // Helpers to classify these weighted projects into batches for layers processing.
  val headProjectsToBatch = mutableMapOf<String, Int>() // This will get fed Apps, and Libraries with no incoming dependencies.
  val queue = ArrayDeque<String>()

  val dependenciesByModuleIds = mutableMapOf<String, MutableList<String>>()
  projectsNodes.forEach { (_, node) ->
    node.allOutgoingProjectDependencies.keys.forEach { producerModuleId ->
      val producerNode = projectNodesByGradlePaths[producerModuleId]?.second ?: return@forEach
      // Only ignore edges targeting an APP module to prevent Graph Inversion.
      // This preserves dependencies on libraries (e.g. Test -> SharedLib) while ensuring Apps resolve first.
      val isTargetingApp =
        producerNode is AndroidProjectDataMappingNode && producerNode.basicAndroidProject.projectType == ProjectType.APPLICATION

      if (!isTargetingApp) {
        dependenciesByModuleIds.getOrPut(node.moduleId) { mutableListOf() }.add(producerModuleId)
        inWeight[producerModuleId] = (inWeight[producerModuleId] ?: 0) + 1
      }
    }

    // 1.1 Seed initial entry points (Priorities 0 and 1) and handle libraries without consumers.
    val priority =
      when (node) {
        is AndroidProjectDataMappingNode -> getPriorityValue(node.moduleId, syncOptions, node.basicAndroidProject.projectType)
        // KMP projects are svs Android libraries, and get default priority like other libraries.
        is KmpAndroidProjectDataMappingNode -> PRIORITY_DEFAULT
      }
    when {
      priority == PRIORITY_USER_REQUEST -> {
        headProjectsToBatch[node.moduleId] = 0
        queue.addFirst(node.moduleId)
      }
      priority == PRIORITY_APP_MODULE && !headProjectsToBatch.containsKey(node.moduleId) -> {
        headProjectsToBatch[node.moduleId] = 1
        queue.addLast(node.moduleId)
      }
    }
  }

  // 2.2  Handle libraries that do not have consumers. This way we are sure these are always added last to the deque so they get processed
  // after Apps.
  projectsNodes.forEach { (_, projectNode) ->
    if (!inWeight.containsKey(projectNode.moduleId) && !headProjectsToBatch.containsKey(projectNode.moduleId)) {
      headProjectsToBatch[projectNode.moduleId] = 2
      queue.addLast(projectNode.moduleId)
    }
  }

  // 3. Propagation using transitive dependencies.
  val switchId = (syncOptions as? SingleVariantSyncActionOptions)?.switchVariantRequest?.moduleId
  while (queue.isNotEmpty()) {
    val consumerPath = queue.removeFirst()
    val consumerBatch = headProjectsToBatch[consumerPath]!!
    val node = projectNodesByGradlePaths[consumerPath] ?: continue

    dependenciesByModuleIds[node.second.moduleId]?.forEach { producerModuleId ->
      val producerNode = projectNodesByGradlePaths[producerModuleId] ?: return@forEach
      // Skip edges to the switch target (already pinned)
      if (producerNode.second.moduleId == switchId) return@forEach

      // Each time we go through a consumer project, we decrease the amount of incoming deps (handled) for this project.
      // Once all it's consumers have been handled (weight = 0), then we can handle this project (i.e. add it to the queue for processing)
      inWeight[producerModuleId] = inWeight.getValue(producerModuleId) - 1

      // Retrieve the current batch level assigned to this producer module.
      val currentBatch = headProjectsToBatch[producerModuleId] ?: -1
      // A producer must be resolved strictly AFTER its latest consumer (consumerBatch + 1).
      // If we find a path that requires a later batch level, we update the level and re-enqueue
      // the producer to transitively shift downstream library dependencies further down.
      if (inWeight.getValue(producerModuleId) <= 0 && consumerBatch + 1 > currentBatch) {
        headProjectsToBatch[producerModuleId] = consumerBatch + 1
        queue.addLast(producerModuleId)
      }
    }
  }

  return projectsNodes.groupBy(keySelector = { headProjectsToBatch[it.second.moduleId] ?: 1000 }).toSortedMap()
}

/**
 * Resolves the selected variant name for a module during Phased Sync.
 *
 * This function applies a hierarchical matching order (Direct Match -> Attributes -> Fallbacks -> Strategies) to ensure that the IDE
 * selects a stable and functional variant that satisfies all its consumers.
 */
private fun getSelectedVariantAndAbi(
  gradleProject: BasicGradleProject,
  androidProjectContext: AndroidProjectDataMappingNode,
  variantResolutionContext: VariantResolutionContext,
  priority: Int,
): ResolvedVariantAndAbi {

  val currentProjectId = gradleProject.moduleId()
  val variantRequirement = variantResolutionContext.projectVariantRequirements[currentProjectId]
  val (variantToSync, effectivePriority, inheritedAbi) =
    resolveVariantByCase(gradleProject, androidProjectContext, variantResolutionContext, priority)

  // Prefer consumer-propagated ABI (or target app ABI for TEST modules) over this module's previously selected ABI.
  val requestedAbi = variantRequirement?.abiRequirement ?: inheritedAbi ?: androidProjectContext.selectedAbiName
  val resolvedAbi = chooseAbiToRequest(androidProjectContext.ideNativeModule, variantToSync.name, requestedAbi)
  // Propagate this module's resolved ABI when native, or tunnel the upstream ABI through non-native intermediate modules.
  val abiToPropagate = resolvedAbi ?: requestedAbi

  setUpExpectedVariantForDependantProjects(
    gradleProject,
    androidProjectContext,
    variantToSync,
    variantRequirement,
    abiToPropagate,
    variantResolutionContext,
    effectivePriority,
  )

  // Cache the result of the final selected variants.
  variantResolutionContext.projectToSelectedVariants[currentProjectId] =
    VariantAndPriority(variantToSync, effectivePriority, abiToPropagate)

  return ResolvedVariantAndAbi(variantToSync.name, resolvedAbi)
}

private fun resolveVariantByCase(
  gradleProject: BasicGradleProject,
  androidProjectContext: AndroidProjectDataMappingNode,
  variantResolutionContext: VariantResolutionContext,
  priority: Int,
): VariantAndPriority {
  val variantRequirement = variantResolutionContext.projectVariantRequirements[gradleProject.moduleId()]
  val basicAndroidProject = androidProjectContext.basicAndroidProject

  return when (basicAndroidProject.projectType) {
    ProjectType.TEST -> resolveTestProjectVariant(gradleProject, androidProjectContext, variantResolutionContext, priority)
    ProjectType.DYNAMIC_FEATURE ->
      resolveDynamicFeatureStrictVariantMatching(gradleProject, androidProjectContext, variantRequirement, priority)
    ProjectType.APPLICATION -> resolveApplicationVariantMatching(gradleProject, androidProjectContext, variantRequirement, priority)
    else -> {
      // We do not require anything for this project (from other consumers), so we just resolve the variant based on the initial
      // AndroidProjectData variant.
      if (variantRequirement == null) {
        resolveIndependentVariant(gradleProject, androidProjectContext, priority)
      } else {
        // We do require a variant from other consumers (this is the case of libraries).
        resolveLibraryVariant(gradleProject, androidProjectContext, variantRequirement)
      }
    }
  }
}

private fun resolveIndependentVariant(
  gradleProject: BasicGradleProject,
  androidProjectContext: AndroidProjectDataMappingNode,
  priority: Int,
): VariantAndPriority {
  val variants = androidProjectContext.basicAndroidProject.variants
  val variant =
    variants.firstOrNull { it.name == androidProjectContext.selectedVariantName }
      ?: throw IllegalStateException(
        "Variant Conflict: Unable to find variant \"${androidProjectContext.selectedVariantName}\" to Sync for project: ${gradleProject.path}."
      )
  return VariantAndPriority(variant, priority)
}

private fun resolveTestProjectVariant(
  gradleProject: BasicGradleProject,
  androidProjectContext: AndroidProjectDataMappingNode,
  variantResolutionContext: VariantResolutionContext,
  priority: Int,
): VariantAndPriority {
  val androidProject =
    androidProjectContext.androidProject ?: return resolveIndependentVariant(gradleProject, androidProjectContext, priority)
  val basicAndroidProject = androidProjectContext.basicAndroidProject

  val targetAppPath = androidProject.variants.firstOrNull { it.testedTargetVariant != null }?.testedTargetVariant?.targetProjectPath
  // The target app will have the same Build identifier as the test Project.
  val targetAppModuleId = targetAppPath?.let { Modules.createUniqueModuleId(gradleProject.projectIdentifier.buildIdentifier.rootDir, it) }
  val targetAppVariant = targetAppModuleId?.let { variantResolutionContext.projectToSelectedVariants[it] }

  val effectivePriority = targetAppVariant?.priority ?: priority
  val appVariant = targetAppVariant?.variant

  if (appVariant != null) {
    // AppVariant exists: First check if we have an expected variant selected by APP and that matches a variant in the TEST project.
    val matchingVariantForTestProject = androidProjectContext.basicAndroidProject.variants.firstOrNull { it.name == appVariant.name }
    // Check if we can get matching per variant attributes and not just the name.
    if (matchingVariantForTestProject != null && verifyAllVariantAttributesMatch(appVariant, matchingVariantForTestProject)) {
      return VariantAndPriority(matchingVariantForTestProject, effectivePriority, targetAppVariant.abi)
    }
  }

  // If We couldn't get a variant to propagate from APP, then just use the best variant we can select (based on Sync scenario).
  val variant =
    basicAndroidProject.variants.firstOrNull { it.name == androidProjectContext.selectedVariantName }
      // Only throw if there is no variant at all to sync for This project.
      ?: throw IllegalStateException(
        "Variant Conflict: Unable to find variant \"${androidProjectContext.selectedVariantName}\" to Sync for project: ${gradleProject.path}."
      )

  return VariantAndPriority(variant, priority)
}

private fun resolveDynamicFeatureStrictVariantMatching(
  gradleProject: BasicGradleProject,
  androidProjectContext: AndroidProjectDataMappingNode,
  variantRequirement: VariantRequirement?,
  priority: Int,
): VariantAndPriority {
  val basicAndroidProject = androidProjectContext.basicAndroidProject
  if (variantRequirement != null) {
    val variant = variantRequirement.variant?.let { expected -> basicAndroidProject.variants.firstOrNull { it.name == expected.name } }
    if (variant != null && verifyAllVariantAttributesMatch(variantRequirement, variant, androidProjectContext.androidDsl)) {
      return VariantAndPriority(variant, variantRequirement.priority)
    } else {
      throw IllegalStateException(
        "Variant conflict: Unable to find variant \"${variantRequirement.variant?.name}\" to Sync for project: ${gradleProject.path}."
      )
    }
  } else {
    // Otherwise, we don't have a requirement and we just pick the variant that we initially wanted.
    val variant =
      basicAndroidProject.variants.firstOrNull { it.name == androidProjectContext.selectedVariantName }
        ?: throw IllegalStateException(
          "Variant conflict: Unable to find variant " +
            "\"${androidProjectContext.selectedVariantName}\" to Sync for project: ${gradleProject.path}."
        )
    return VariantAndPriority(variant, priority)
  }
}

private fun resolveApplicationVariantMatching(
  gradleProject: BasicGradleProject,
  androidProjectContext: AndroidProjectDataMappingNode,
  variantRequirement: VariantRequirement?,
  priority: Int,
): VariantAndPriority {
  val basicAndroidProject = androidProjectContext.basicAndroidProject
  if (variantRequirement != null) {
    val variant = variantRequirement.variant?.let { expected -> basicAndroidProject.variants.firstOrNull { it.name == expected.name } }
    return if (variant != null) {
      // Verify the matching is not by name, but also by the attributes.
      if (verifyAllVariantAttributesMatch(variantRequirement, variant, androidProjectContext.androidDsl))
        VariantAndPriority(variant, variantRequirement.priority)
      else
        throw IllegalStateException(
          "Variant conflict: Unable to find variant \"${variantRequirement.variant?.name}\" to Sync for project: ${gradleProject.path}."
        )
    } else {
      // we couldn't find a direct match so use the attribute matching like a library.
      resolveLibraryVariant(gradleProject, androidProjectContext, variantRequirement)
    }
  }

  val expectedVariantFromSelf =
    androidProjectContext.basicAndroidProject.variants.firstOrNull { it.name == androidProjectContext.selectedVariantName }
      ?: throw IllegalStateException(
        "Variant conflict: Unable to find variant \"${androidProjectContext.selectedVariantName}\" to " +
          "Sync for project: ${gradleProject.path}."
      )
  return VariantAndPriority(expectedVariantFromSelf, priority)
}

private fun resolveLibraryVariant(
  gradleProject: BasicGradleProject,
  androidProjectContext: AndroidProjectDataMappingNode,
  variantRequirement: VariantRequirement,
): VariantAndPriority {
  val basicAndroidProject = androidProjectContext.basicAndroidProject
  val androidDsl = androidProjectContext.androidDsl

  val variantObject = variantRequirement.variant?.let { expected -> basicAndroidProject.variants.firstOrNull { it.name == expected.name } }
  val variant =
    if (variantObject != null && verifyAllVariantAttributesMatch(variantRequirement, variantObject, androidDsl)) {
      variantObject
    } else {
      resolveVariantAttributes(gradleProject, androidProjectContext, variantRequirement)
    }
  return VariantAndPriority(variant, variantRequirement.priority)
}

/** Reconciles variant attributes (BuildType and ProductFlavors) to find a best-fit variant. */
private fun resolveVariantAttributes(
  gradleProject: BasicGradleProject,
  androidProjectContext: AndroidProjectDataMappingNode,
  variantRequirement: VariantRequirement,
): BasicVariant {
  val basicAndroidProject = androidProjectContext.basicAndroidProject
  val androidDsl = androidProjectContext.androidDsl
  // A null consumer variant means this requirement was seeded from a standalone KMP library's localDependencySelection.
  // Unlike Android consumers, KMP does not request a specific buildType/flavor attribute — it only configures fallback rules
  // that Gradle invokes when there are multiple candidates, so a single buildType or single flavor in a dimension matches automatically.
  val isFromKmpSelection = variantRequirement.variant == null

  val dimensionsToFlavors = mutableMapOf<String, ProductFlavor>()

  androidDsl.flavorDimensions.forEach { dimension ->
    // 1. multiple flavors: they either need to match as 1 to one mapping or specify fallbacks if they don't match.
    if (variantRequirement.flavorRequirements.containsKey(dimension)) {
      val flavorRequirement = variantRequirement.flavorRequirements[dimension]!!
      dimensionsToFlavors[dimension] =
        androidProjectContext.productFlavorsByDimensionAndName[dimension to flavorRequirement.attributeName]
          // Otherwise, pick the first existing matchingFallback in the same dimension.
          ?: flavorRequirement.matchingFallbacks.firstNotNullOfOrNull { fallbackFlavorName ->
            androidProjectContext.productFlavorsByDimensionAndName[dimension to fallbackFlavorName]
          }
          // We have dimension matching between dependencies, but there is only one productFlavor in this project, so we do
          // not need to resolve any ambiguity and can pick the single product flavor
          ?: androidProjectContext.androidDsl.productFlavors.singleOrNull { it.dimension == dimension }
          ?: throw IllegalStateException(
            "Variant Conflict: Unresolved variant \"${variantRequirement.variant?.name}\".\nCause: Could not resolve ProductFlavors ambiguity for project: ${gradleProject.path}."
          )
    }
    // 2. In this case we have a mismatch between dimensions and in this case we need to use missingDimensionStrategy to find what to use
    // for this dimension
    else if (variantRequirement.missingDimensionStrategies.containsKey(dimension)) {
      // in this case we do have some resolutionStrategy for this dimension, so use it.
      dimensionsToFlavors[dimension] =
        variantRequirement.missingDimensionStrategies[dimension]!!.requestedFlavors.firstNotNullOfOrNull { requestedFlavor ->
          // find a productFlavor that matches the requirements (dimension and name).
          androidProjectContext.productFlavorsByDimensionAndName[dimension to requestedFlavor]
          // And if we don't find any matching PF, we warn about it.
        }
          ?: androidProjectContext.androidDsl.productFlavors.singleOrNull { it.dimension == dimension }.takeIf { isFromKmpSelection }
          ?: throw IllegalStateException(
            "Variant Conflict: Unresolved variant \"${variantRequirement.variant?.name}\".\nCause: Could not resolve ProductFlavors ambiguity for project: ${gradleProject.path}"
          )
    }
    // We have dimension matching between dependencies, so here we use:
    // 3. if we have one flavor -> use it.
    else if (androidDsl.productFlavors.singleOrNull { it.dimension == dimension } != null)
      dimensionsToFlavors[dimension] = androidDsl.productFlavors.single { it.dimension == dimension }
    else {
      throw IllegalStateException(
        "Variant Conflict: Unresolved variant \"${variantRequirement.variant?.name}\".\nCause: Could not resolve ProductFlavors ambiguity for project: ${gradleProject.path}."
      )
    }
  }

  // Determine the BuildType for this project's variant.
  if (!isFromKmpSelection && variantRequirement.buildTypeRequirement == null && androidDsl.buildTypes.isNotEmpty())
    throw IllegalStateException(
      "Variant Conflict: Unresolved variant \"${variantRequirement.variant?.name}\".\nCause: Could not resolve BuildTypes ambiguity for project: ${gradleProject.path}."
    )

  val buildTypeOrFallback =
    if (androidDsl.buildTypes.isNotEmpty()) {
      variantRequirement.variant?.buildType?.let { androidProjectContext.buildTypesByName[it] }
        ?: variantRequirement.buildTypeRequirement?.let { expectedBuildType ->
          // Either direct attribute match (e.g. first entry of KMP selectBuildTypeFrom) or first matching fallback.
          androidProjectContext.buildTypesByName[expectedBuildType.attributeName]
            ?: expectedBuildType.matchingFallbacks.firstNotNullOfOrNull { fallback -> androidProjectContext.buildTypesByName[fallback] }
        }
        ?: androidDsl.buildTypes.singleOrNull().takeIf { isFromKmpSelection }
        ?: throw IllegalStateException(
          "Variant Conflict: Unresolved variant \"${variantRequirement.variant?.name}\".\nCause: Could not resolve BuildTypes ambiguity for project: ${gradleProject.path}."
        )
    } else null

  // need to now create a variant out of this build type and productFlavors.
  return basicAndroidProject.variants.singleOrNull { variant ->
    buildTypeOrFallback?.let { variant.buildType != null && variant.buildType == it.name } == true &&
      dimensionsToFlavors.values.all { variant.productFlavors.contains(it.name) }
  } ?: throw IllegalStateException("Variant Conflict: Unable to find a variant to Sync for project: ${gradleProject.path}.")
}

/** Verifies if all variant attributes (BuildType and all DimensionsxProductFlavors) strictly match. */
private fun verifyAllVariantAttributesMatch(
  expectedVariantRequirement: VariantRequirement,
  currentVariant: BasicVariant,
  androidDsl: AndroidDsl,
): Boolean {
  val expectedVariant = expectedVariantRequirement.variant ?: return false
  if (currentVariant.productFlavors.size != expectedVariant.productFlavors.size) return false
  if (currentVariant.buildType != expectedVariant.buildType) return false
  val flavorsMatch = currentVariant.productFlavors.toSet() == expectedVariant.productFlavors.toSet()
  val dimensionsMatch = androidDsl.flavorDimensions.toSet() == expectedVariantRequirement.flavorRequirements.keys.toSet()

  return dimensionsMatch && flavorsMatch
}

/** Verifies if all variant attributes (BuildType and all ProductFlavors) strictly match. */
private fun verifyAllVariantAttributesMatch(expectedVariant: BasicVariant, currentVariant: BasicVariant): Boolean {
  if (currentVariant.productFlavors.size != expectedVariant.productFlavors.size) return false
  if (currentVariant.buildType != expectedVariant.buildType) return false
  // Heuristics caveat: This is not the best matching as it misses comparing the flavors by their dims as well instead of the names only.
  val flavorsMatch = currentVariant.productFlavors.toSet() == expectedVariant.productFlavors.toSet()

  return flavorsMatch
}

private fun getVariantRequirementAttributesInformation(
  targetProject: BasicGradleProject,
  variant: BasicVariant,
  variantToPropagate: VariantRequirement?,
  abiToPropagate: String?,
  androidProjectContext: AndroidProjectDataMappingNode,
  priority: Int,
): VariantRequirement {
  // If the incoming requirement originates from a variant-less standalone KMP library (variant == null), preserve it as-is
  // across multi-hop library chains so downstream modules resolve against KMP's localDependencySelection rather than an
  // intermediate Android library's resolved variant.
  if (variantToPropagate != null && variantToPropagate.variant == null) {
    return variantToPropagate.copy(priority = priority, abiRequirement = abiToPropagate)
  }

  val dsl = androidProjectContext.androidDsl
  val modelVersions = androidProjectContext.modelVersions
  val legacyProps = androidProjectContext.legacyAndroidGradlePluginProperties

  // 1. Determine BuildType Requirements
  // If we already have a requirement from a consumer, propagate it directly without copying since the requirement model is immutable.
  val buildTypeRequirement =
    if (variantToPropagate?.buildTypeRequirement != null) {
      variantToPropagate.buildTypeRequirement
    } else if (variantToPropagate == null) {
      val buildType =
        androidProjectContext.buildTypesByName[variant.buildType]
          ?: throw IllegalStateException(
            "Variant Conflict: Unable to resolve BuildType attribute for " +
              "variant \"${variant.name}\" for project: ${targetProject.path}."
          )
      val fallbacks =
        if (modelVersions[ModelFeature.HAS_MATCHING_FALLBACKS]) buildType.matchingFallbacks
        else legacyProps?.buildTypesMatchingFallbacks?.get(buildType.name) ?: emptyList()
      VariantAttributeAndFallbacks(buildType.name, variant.name, fallbacks, priority)
    } else null

  // 2. Determine Flavor Requirements. If we have a required variant from other consumer, then we prioritise it over local attributes.
  // We don't need to copy as this is immutable now.
  val flavorRequirements =
    if (variantToPropagate != null && variantToPropagate.flavorRequirements.isNotEmpty()) {
      variantToPropagate.flavorRequirements
    } else if (variantToPropagate == null) {
      dsl.productFlavors
        .filter { variant.productFlavors.contains(it.name) }
        .mapNotNull { flavor ->
          val dimension = flavor.dimension?.takeUnless { it == FAKE_DIMENSION } ?: return@mapNotNull null
          val fallbacks =
            if (modelVersions[ModelFeature.HAS_MATCHING_FALLBACKS]) flavor.matchingFallbacks
            else legacyProps?.productFlavorsMatchingFallbacks?.get(flavor.name) ?: emptyList()
          dimension to VariantAttributeAndFallbacks(flavor.name, variant.name, fallbacks, priority)
        }
        .toMap()
    } else emptyMap()

  // 3. Determine Strategies.
  val strategies =
    if (variantToPropagate != null && variantToPropagate.missingDimensionStrategies.isNotEmpty()) {
      variantToPropagate.missingDimensionStrategies
    } else if (variantToPropagate == null) {
      getMissingDimensionStrategyForCurrentProject(dsl, variant, modelVersions, legacyProps, priority)
    } else emptyMap()

  return VariantRequirement(variant, buildTypeRequirement, flavorRequirements, strategies, priority, abiToPropagate)
}

/**
 * Seeds and propagates variant requirements to downstream dependencies.
 *
 * This function ensures 'Intent Atomicity' by allowing high-priority paths (Switch Target) to overwrite existing variant expectations and
 * implements 'Transitive Tunneling' to bridge silent intermediate modules.
 */
private fun setUpExpectedVariantForDependantProjects(
  gradleProject: BasicGradleProject,
  androidProjectContext: AndroidProjectDataMappingNode,
  variantToSync: BasicVariant,
  variantToPropagate: VariantRequirement?,
  abiToPropagate: String?,
  variantResolutionContext: VariantResolutionContext,
  currentProjectPriority: Int,
) {
  if (androidProjectContext.allOutgoingProjectDependencies.isEmpty()) return

  // Calculate the requirement to propagate once for all outgoing dependencies.
  val currentRequirement =
    getVariantRequirementAttributesInformation(
      gradleProject,
      variantToSync,
      variantToPropagate,
      abiToPropagate,
      androidProjectContext,
      currentProjectPriority,
    )

  // Now we set the expectations for project dependencies (both same-build paths and cross-build composite coordinates).
  val currentProjectActiveConfigurations = getActiveConfigurationNames(androidProjectContext, variantToSync)
  val consumerBuildRootDir = gradleProject.projectIdentifier.buildIdentifier.rootDir
  val sameBuildDynamicFeatureIds =
    androidProjectContext.androidProject
      ?.dynamicFeatures
      ?.mapTo(mutableSetOf()) { Modules.createUniqueModuleId(consumerBuildRootDir, it) }
      .orEmpty()

  androidProjectContext.allOutgoingProjectDependencies.forEach { (dependencyId, configurations) ->
    // Check if the dependency configuration is "interesting". i.e. needs the target project's variants to be synced.
    val isInterestingConfig =
      if (currentProjectActiveConfigurations.isNotEmpty()) {
        configurations.any { currentProjectActiveConfigurations.contains(it) }
      } else false

    if (isInterestingConfig || sameBuildDynamicFeatureIds.contains(dependencyId)) {
      variantResolutionContext.recordRequirement(dependencyId, currentRequirement)
    }
  }
}

/**
 * Propagates variant requirements through a single-variant `com.android.kotlin.multiplatform.library` module.
 * - If an upstream Android consumer (e.g. `:app`) already pushed a [VariantRequirement], tunnels that requirement downstream as-is without
 *   merging KMP's `localDependencySelection` (neither `selectBuildTypeFrom` nor `productFlavorSelection`). This matches Gradle's attribute
 *   resolution and intermediate classic Android libraries: when resolving `:app`'s classpath, only `:app`'s own attributes and strategies
 *   apply, never an intermediate library's local selection rules.
 * - Otherwise (standalone KMP library with no upstream Android consumer), seeds a [VariantRequirement] from KMP's
 *   `localDependencySelection` (`selectBuildTypeFrom` and `productFlavorSelection`).
 */
private fun propagateVariantRequirementForKmpProject(
  gradleProject: BasicGradleProject,
  kmpNode: KmpAndroidProjectDataMappingNode,
  variantResolutionContext: VariantResolutionContext,
  priority: Int,
) {
  if (kmpNode.allOutgoingProjectDependencies.isEmpty()) return

  val incomingRequirement = variantResolutionContext.projectVariantRequirements[kmpNode.moduleId]
  val effectivePriority = incomingRequirement?.priority ?: priority

  // Tunnel the upstream consumer's requirement unchanged when present; localDependencySelection only applies to standalone KMP resolution.
  val requirementToPropagate =
    incomingRequirement
      ?: run {
        val selectBuildTypeFrom =
          kmpNode.dependencySelection?.selectBuildTypeFrom
            ?: kmpNode.legacyAndroidGradlePluginProperties?.kmpSelectBuildTypeFrom
            ?: emptyList()
        val buildTypeRequirement =
          selectBuildTypeFrom.firstOrNull()?.let { preferredBuildType ->
            VariantAttributeAndFallbacks(
              attributeName = preferredBuildType,
              variant = gradleProject.path,
              matchingFallbacks = selectBuildTypeFrom.drop(1),
              priority = effectivePriority,
            )
          }
        val productFlavorSelection =
          kmpNode.dependencySelection?.productFlavorSelection
            ?: kmpNode.legacyAndroidGradlePluginProperties?.kmpProductFlavorSelection
            ?: emptyMap()
        val kmpStrategies =
          productFlavorSelection
            .mapValues { (_, requestedFlavors) -> MissingDimensionStrategies(requestedFlavors, priority = effectivePriority) }
            .toImmutableMap()
        VariantRequirement(
          variant = null,
          buildTypeRequirement = buildTypeRequirement,
          flavorRequirements = emptyMap(),
          missingDimensionStrategies = kmpStrategies,
          priority = effectivePriority,
        )
      }

  // New KMP Android libraries are single-variant (no inactive variant configurations), so all outgoing dependencies propagate.
  kmpNode.allOutgoingProjectDependencies.keys.forEach { dependencyId ->
    variantResolutionContext.recordRequirement(dependencyId, requirementToPropagate)
  }
}

/** Aggregates Missing Dimension Strategies from the defaultConfig and the current variant's ProductFlavors. */
private fun getMissingDimensionStrategyForCurrentProject(
  androidDsl: AndroidDsl,
  variantToSync: BasicVariant,
  modelVersions: ModelVersions,
  legacyAndroidGradlePluginProperties: LegacyAndroidGradlePluginProperties?,
  priority: Int,
): Map<String, MissingDimensionStrategies> {
  val strategies = mutableMapOf<String, MissingDimensionStrategies>()
  if (modelVersions[ModelFeature.HAS_MISSING_DIMENSION_STRATEGY]) {
    androidDsl.defaultConfig.missingDimensionStrategy.forEach { (dimension, fallbacks) ->
      strategies[dimension] = MissingDimensionStrategies(fallbacks, priority = priority)
    }
  }

  // Then go through strategies from the productFlavors
  androidDsl.productFlavors
    .filter { variantToSync.productFlavors.contains(it.name) }
    .forEach { flavor ->
      // Get the missingDimensionStrategy.
      val flavorStrategies =
        if (modelVersions[ModelFeature.HAS_MISSING_DIMENSION_STRATEGY]) flavor.missingDimensionStrategy
        else legacyAndroidGradlePluginProperties?.missingDimensionStrategies?.get(flavor.name) ?: emptyMap()

      flavorStrategies.forEach { (dimension, fallbacks) ->
        // If there are already matching strategies for this dimension defined by the defaultConfig, or if there is no strategy defined yet,
        // create one.
        if (strategies[dimension]?.overridden != true) {
          strategies[dimension] = MissingDimensionStrategies(fallbacks, overridden = true, priority = priority)
        }
      }
    }
  return strategies.toImmutableMap()
}

/**
 * Represents the information of either a BuildType or ProductFlavor for a given variant.
 *
 * @param attributeName buildType/ productFlavor name.
 * @param variant the expected variant's name.
 * @param matchingFallbacks the list of matching fallbacks in priority order.
 * @param priority the priority for the variant's requirement. This is used in case we have different variants requirements from different
 *   consumers, and we need to pick the highest priority variant.
 */
data class VariantAttributeAndFallbacks(
  val attributeName: String,
  val variant: String,
  val matchingFallbacks: List<String>,
  val priority: Int,
)

data class MissingDimensionStrategies(
  val requestedFlavors: List<String>,
  val overridden: Boolean = false,
  val priority: Int = Int.MAX_VALUE,
)

data class VariantAndPriority(val variant: BasicVariant, val priority: Int, val abi: String? = null)

/**
 * Return the list of Active configurations for the given sourceProvider. We are only interested in configurations that impact variant
 * propagation, so these are: api, compileOnly, compileOnlyApi, implementation, annotationProcessor, and kapt.
 */
private fun SourceProvider.activeConfigs(): Set<String> {
  return buildSet {
    apiConfigurationName?.takeIf { it.isNotBlank() }?.let { add(it) }
    compileOnlyConfigurationName?.takeIf { it.isNotBlank() }?.let { add(it) }
    compileOnlyApiConfigurationName?.takeIf { it.isNotBlank() }?.let { add(it) }
    implementationConfigurationName?.takeIf { it.isNotBlank() }?.let { add(it) }
    annotationProcessorConfigurationName?.takeIf { it.isNotBlank() }?.let { add(it) }
    kaptConfigurationName?.takeIf { it.isNotBlank() }?.let { add(it) }
  }
}

/**
 * Retrieve the active configurations for the given sourceProvider through the legacyAndroidGradlePluginProperties model that stores these
 * as a map.
 */
private fun activeConfigsLegacyAgp(sourceProvidersConfigurationNames: Map<String, String?>): Set<String> {
  return buildSet {
    sourceProvidersConfigurationNames["apiConfigurationName"]?.takeIf { it.isNotBlank() }?.let { add(it) }
    sourceProvidersConfigurationNames["compileOnlyConfigurationName"]?.takeIf { it.isNotBlank() }?.let { add(it) }
    sourceProvidersConfigurationNames["compileOnlyApiConfigurationName"]?.takeIf { it.isNotBlank() }?.let { add(it) }
    sourceProvidersConfigurationNames["implementationConfigurationName"]?.takeIf { it.isNotBlank() }?.let { add(it) }
    sourceProvidersConfigurationNames["annotationProcessorConfigurationName"]?.takeIf { it.isNotBlank() }?.let { add(it) }
    sourceProvidersConfigurationNames["kaptConfigurationName"]?.takeIf { it.isNotBlank() }?.let { add(it) }
  }
}

private fun SourceProvider.activeConfigsForNode(node: AndroidProjectDataMappingNode): Set<String> =
  if (node.modelVersions[ModelFeature.HAS_SOURCE_PROVIDERS_CONFIGURATION_NAMES]) {
    activeConfigs()
  } else {
    node.legacyAndroidGradlePluginProperties?.sourceProvidersConfigurationNames[name]?.let { activeConfigsLegacyAgp(it) }.orEmpty()
  }

/** Get all the active sourceProviders for the current variant */
private fun getSourceProvidersForContainer(
  container: SourceSetContainer,
  hasUnitTest: Boolean,
  hasAndroidTest: Boolean,
  hasTestFixtures: Boolean,
  hasTestArtifactsInMap: Boolean,
): List<SourceProvider> {
  // Get the main sourceProvider.
  val providers = mutableListOf<SourceProvider>()
  container.sourceProvider?.let { providers.add(it) }

  // Get the tests sourceProviders if tests components are enabled for the current variant.
  if (hasUnitTest) {
    if (hasTestArtifactsInMap) container.hostTestSourceProviders.values.forEach { providers.add(it) }
    else container.unitTestSourceProvider?.let { providers.add(it) }
  }
  if (hasAndroidTest) {
    if (hasTestArtifactsInMap) container.deviceTestSourceProviders.values.forEach { providers.add(it) }
    else container.androidTestSourceProvider?.let { providers.add(it) }
  }

  if (hasTestFixtures) {
    container.testFixturesSourceProvider?.let { providers.add(it) }
  }

  return providers
}

private fun getActiveConfigurationNames(
  node: AndroidProjectDataMappingNode,
  variantToSync: BasicVariant,
): Set<String> {
  val basicProject = node.basicAndroidProject
  val activeContainers = mutableListOf<SourceSetContainer>()
  val hasTestArtifactsInMap = node.modelVersions[ModelFeature.TEST_ARTIFACTS_AND_SOURCE_SETS_IN_MAPS]

  basicProject.mainSourceSet?.let { activeContainers.add(it) }

  variantToSync.buildType?.let { buildTypeName ->
    basicProject.buildTypeSourceSets
      .find {
        it.sourceProvider?.name == buildTypeName
      }
      ?.let {
        activeContainers.add(it)
      }
  }

  basicProject.productFlavorSourceSets
    .filter {
      variantToSync.productFlavors.contains(it.sourceProvider?.name)
    }
    .forEach {
      activeContainers.add(it)
    }

  val hasUnitTest = if (hasTestArtifactsInMap) variantToSync.hostTestArtifacts.isNotEmpty() else variantToSync.unitTestArtifact != null
  val hasAndroidTest =
    if (hasTestArtifactsInMap) variantToSync.deviceTestArtifacts.isNotEmpty() else variantToSync.androidTestArtifact != null
  val hasTestFixtures = variantToSync.testFixturesArtifact != null

  val activeArtifacts = buildList {
    add(variantToSync.mainArtifact)
    if (hasTestArtifactsInMap) {
      addAll(variantToSync.hostTestArtifacts.values)
      addAll(variantToSync.deviceTestArtifacts.values)
    } else {
      variantToSync.unitTestArtifact?.let { add(it) }
      variantToSync.androidTestArtifact?.let { add(it) }
    }
    variantToSync.testFixturesArtifact?.let { add(it) }
  }

  val activeSourceProviders = buildList {
    activeContainers.forEach {
      addAll(getSourceProvidersForContainer(it, hasUnitTest, hasAndroidTest, hasTestFixtures, hasTestArtifactsInMap))
    }
    activeArtifacts.forEach { artifact ->
      artifact.variantSourceProvider?.let { add(it) }
      artifact.multiFlavorSourceProvider?.let { add(it) }
    }
  }

  return buildSet {
    activeSourceProviders.forEach { provider ->
      addAll(provider.activeConfigsForNode(node))
    }
  }
}
