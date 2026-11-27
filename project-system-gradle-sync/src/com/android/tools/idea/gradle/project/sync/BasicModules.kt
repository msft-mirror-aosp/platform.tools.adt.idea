/*
 * Copyright (C) 2022 The Android Open Source Project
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

import com.android.builder.model.v2.ide.AndroidGradlePluginProjectFlags
import com.android.builder.model.v2.models.AndroidDsl
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.kmp.KotlinMultiplatformAndroidDependencySelection
import com.android.builder.model.v2.models.ndk.NativeModule
import com.android.ide.common.repository.AgpVersion
import com.android.ide.gradle.model.GradlePluginModel
import com.android.ide.gradle.model.GradlePropertiesModel
import com.android.ide.gradle.model.LegacyAndroidGradlePluginProperties
import com.android.ide.gradle.model.LegacyAndroidGradlePluginPropertiesModelParameters
import com.android.ide.gradle.model.builder.ProjectMavenCoordinates
import com.android.ide.gradle.model.dependencies.DeclaredDependencies
import com.android.tools.idea.gradle.project.sync.AndroidProjectResult.Companion.RuntimeClasspathBehaviour
import com.android.tools.idea.gradle.project.sync.ModelResult.Companion.ignoreExceptionsAndGet
import com.android.tools.idea.gradle.project.sync.ModelResult.Companion.mapCatching
import com.google.common.collect.ImmutableRangeSet
import com.google.common.collect.Range
import java.io.Serializable
import org.gradle.tooling.BuildController
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.jetbrains.kotlin.idea.gradleTooling.KotlinGradleModel
import org.jetbrains.kotlin.idea.gradleTooling.model.kapt.KaptGradleModel

/**
 * The container class of modules we couldn't fetch using parallel Gradle TAPI API. For now this list has :
 * - All the non-Android modules
 * - The android modules using an older AGP version than the minimum supported for V2 sync
 */
internal sealed class BasicIncompleteGradleModule(val gradleProject: BasicGradleProject, val buildPath: String) {
  val buildId: BuildId
    get() = BuildId(gradleProject.projectIdentifier.buildIdentifier.rootDir)

  val projectPath: String
    get() = gradleProject.path

  abstract fun getGradleModuleAction(internedModels: InternedModels, buildInfo: BuildInfo): ActionToRun<GradleModule>
}

/** The information about the model consumer version required by AGP */
data class ModelConsumerVersion(val major: Int, val minor: Int, val description: String) : Comparable<ModelConsumerVersion>, Serializable {
  override fun compareTo(other: ModelConsumerVersion): Int {
    return if (this.major != other.major) this.major.compareTo(other.major) else this.minor.compareTo(other.minor)
  }
}

data class ModelVersion(val major: Int, val minor: Int = 0, val description: String = "") : Comparable<ModelVersion> {
  override fun compareTo(other: ModelVersion): Int {
    return if (this.major != other.major) this.major.compareTo(other.major) else this.minor.compareTo(other.minor)
  }
}

enum class ModelFeature(
  private val enabledForModelVersions: ImmutableRangeSet<ModelVersion>,
  private val alsoEnabledForAgpVersions: ImmutableRangeSet<AgpVersion> = ImmutableRangeSet.of(),
  private val disabledForAgpVersions: ImmutableRangeSet<AgpVersion> = ImmutableRangeSet.of(),
) {
  SUPPORTS_ADDITIONAL_CLASSIFIER_ARTIFACTS_MODEL(AgpVersion.parse("3.5.0")),
  HAS_INSTANT_APP_COMPATIBLE_IN_V1_MODELS(AgpVersion.parse("3.3.0-alpha10")),
  HAS_V2_MODELS(AgpVersion.parse("7.2.0-alpha01")),
  SUPPORTS_PARALLEL_SYNC(
    enabledForModelVersions = ImmutableRangeSet.of(Range.atLeast(ModelVersion(8, 0))),
    alsoEnabledForAgpVersions =
      ImmutableRangeSet.builder<AgpVersion>()
        .add(Range.atLeast(AgpVersion.parse("7.3.0-alpha04")))
        .add(Range.closedOpen(AgpVersion.parse("7.2.0"), AgpVersion.parse("7.3.0-alpha01")))
        .build(),
  ),
  HAS_NAMESPACE(AgpVersion.parse("7.0.0")),
  HAS_APPLICATION_ID(AgpVersion.parse("7.4.0-alpha04")),
  HAS_GENERATED_CLASSPATHS(AgpVersion.parse("8.2.0-alpha07")),
  HAS_BYTECODE_TRANSFORMS(AgpVersion.parse("8.3.0-alpha14")),
  HAS_DESUGARED_METHOD_FILES_PROJECT_GLOBAL(AgpVersion.parse("7.3.0-alpha06")),
  HAS_DESUGARED_METHOD_FILES_PER_ARTIFACT(AgpVersion.parse("8.0.0-alpha02")),
  HAS_DESUGAR_LIB_CONFIG(AgpVersion.parse("8.1.0-alpha05")),
  HAS_LINT_JAR_IN_ANDROID_PROJECT(AgpVersion.parse("8.4.0-alpha06")),
  HAS_BASELINE_PROFILE_DIRECTORIES(AgpVersion.parse("8.0.0-beta01")),
  HAS_RUN_TEST_IN_SEPARATE_PROCESS(AgpVersion.parse("8.3.0-alpha11")),
  USES_ABSOLUTE_GRADLE_BUILD_PATHS_IN_DEPENDENCY_MODEL(AgpVersion.parse("8.2.0-alpha13")),
  HAS_ADJACENCY_LIST_DEPENDENCY_GRAPH(AgpVersion.parse("8.2.0-alpha03")),
  TEST_ARTIFACTS_AND_SOURCE_SETS_IN_MAPS(AgpVersion.parse("8.4.0-alpha07")),
  HAS_EXPERIMENTAL_PROPERTIES(AgpVersion.parse("8.6.0-alpha01")),
  HAS_DATA_BINDING(ModelVersion(9)),
  HAS_PROJECT_GRAPH_MODEL(ModelVersion(10, 0)),
  HAS_GENERATED_ASSETS(ModelVersion(11, 0)),
  // ModelVersion(13, 0) is taken by I217c809052b867642de145041de50b5578bc09f5
  HAS_SOURCES_LIST_AND_JAVADOC_IN_VARIANT_DEPENDENCIES(ModelVersion(14, 0)),
  HAS_BUILD_AWARE_PROJECT_GRAPH(ModelVersion(15, 0)),
  HAS_R8_MAPPING_FILE_PATH(ModelVersion(18, 0)),
  HAS_R8_PARTITION_FILE_PATH(ModelVersion(19, 0)),
  HAS_MATCHING_FALLBACKS(ModelVersion(20, 0)),
  HAS_MISSING_DIMENSION_STRATEGY(ModelVersion(21, 0)),
  HAS_KEEP_RULES_SOURCES(ModelVersion(22, 0)),
  HAS_AAR_KEEP_RULES_SOURCES(ModelVersion(23, 0)),
  HAS_SOURCE_PROVIDERS_CONFIGURATION_NAMES(ModelVersion(24, 0)),
  // Model version 25.0 moves test suite targets to BasicVariant.testSuiteVariantTargets and adds the test suite host and device
  // artifacts to Variant.
  HAS_TEST_SUITES(ModelVersion(25, 0)),
  HAS_KMP_ANDROID_DEPENDENCY_SELECTION(ModelVersion(26, 0));

  init {
    check(!enabledForModelVersions.isEmpty) { "All features should be enabled for some model versions" }
    check(alsoEnabledForAgpVersions.intersection(disabledForAgpVersions).isEmpty) {
      """
      AGP based enable and disable flags must be distinct for $name.
           alsoEnabledForAgpVersions = $alsoEnabledForAgpVersions
           disabledForAgpVersions = $disabledForAgpVersions
           overlap:  ${alsoEnabledForAgpVersions.intersection(disabledForAgpVersions)}
      """
        .trimIndent()
    }
  }

  constructor(minimumModelVersion: ModelVersion) : this(enabledForModelVersions = ImmutableRangeSet.of(Range.atLeast(minimumModelVersion)))

  @Deprecated("All new features should be gated on Model version, not AGP version")
  constructor(
    legacyMinimumAgpVersion: AgpVersion
  ) : this(
    enabledForModelVersions = ImmutableRangeSet.of(Range.atLeast(ModelVersion(8, 9))), // Implicitly all new checks should use model version
    alsoEnabledForAgpVersions = ImmutableRangeSet.of(Range.atLeast(legacyMinimumAgpVersion)),
  )

  internal fun appliesTo(modelVersion: ModelVersion, agpVersion: AgpVersion): Boolean {
    return (enabledForModelVersions.contains(modelVersion) && !disabledForAgpVersions.contains(agpVersion)) ||
      alsoEnabledForAgpVersions.contains(agpVersion)
  }
}

data class ModelVersions(
  val agp: AgpVersion,
  private val modelVersion: ModelVersion,
  private val minimumModelConsumer: ModelConsumerVersion?,
) {

  private val features: BooleanArray = ModelFeature.values().map { it.appliesTo(modelVersion, agp) }.toBooleanArray()

  operator fun get(feature: ModelFeature): Boolean = features[feature.ordinal]

  fun checkAgpVersionCompatibility(syncFlags: GradleSyncStudioFlags) {
    checkAgpVersionCompatibility(minimumModelConsumer, agp, syncFlags)
  }

  val agpVersionAsString: String = agp.toString()
}

fun getLegacyAndroidGradlePluginProperties(
  controller: BuildController,
  gradleProject: BasicGradleProject,
  modelVersions: ModelVersions,
): LegacyAndroidGradlePluginProperties? {
  if (
    modelVersions[ModelFeature.HAS_APPLICATION_ID] &&
      modelVersions[ModelFeature.HAS_NAMESPACE] &&
      modelVersions[ModelFeature.HAS_DATA_BINDING] &&
      modelVersions[ModelFeature.HAS_R8_MAPPING_FILE_PATH] &&
      modelVersions[ModelFeature.HAS_MATCHING_FALLBACKS] &&
      modelVersions[ModelFeature.HAS_MISSING_DIMENSION_STRATEGY] &&
      modelVersions[ModelFeature.HAS_SOURCE_PROVIDERS_CONFIGURATION_NAMES]
  )
    return null // Only fetch the model if it is needed.
  // Only registered on classic Android plugins when older AGP features are missing, so treat as optional.
  return controller.fetchOptionalModel(
    gradleProject,
    LegacyAndroidGradlePluginProperties::class.java,
    LegacyAndroidGradlePluginPropertiesModelParameters::class.java,
  ) {
    it.componentToApplicationIdMap = !modelVersions[ModelFeature.HAS_APPLICATION_ID]
    it.namespace = !modelVersions[ModelFeature.HAS_NAMESPACE]
    it.dataBinding = !modelVersions[ModelFeature.HAS_DATA_BINDING]
    it.mappingFile = !modelVersions[ModelFeature.HAS_R8_MAPPING_FILE_PATH]
    it.matchingFallbacks = !modelVersions[ModelFeature.HAS_MATCHING_FALLBACKS]
    it.missingDimensionStrategies = !modelVersions[ModelFeature.HAS_MISSING_DIMENSION_STRATEGY]
    it.sourceProvidersConfigurationNames = !modelVersions[ModelFeature.HAS_SOURCE_PROVIDERS_CONFIGURATION_NAMES]
    // This will be set to true dynamically where needed as it only applies to KMP projects.
    it.kmpAndroidDependencySelection = false
  }
}

internal fun getLegacyKmpAndroidGradlePluginProperties(
  controller: BuildController,
  gradleProject: BasicGradleProject,
): LegacyAndroidGradlePluginProperties? {
  return controller.fetchOptionalModel(
    gradleProject,
    LegacyAndroidGradlePluginProperties::class.java,
    LegacyAndroidGradlePluginPropertiesModelParameters::class.java,
  ) {
    it.componentToApplicationIdMap = false
    it.namespace = false
    it.dataBinding = false
    it.mappingFile = false
    it.matchingFallbacks = false
    it.missingDimensionStrategies = false
    it.sourceProvidersConfigurationNames = false
    // Fetch the dependencySelection through reflection.
    it.kmpAndroidDependencySelection = true
  }
}

/** The container class of Android modules. */
internal sealed class BasicIncompleteAndroidModule(gradleProject: BasicGradleProject, buildPath: String, val modelVersions: ModelVersions) :
  BasicIncompleteGradleModule(gradleProject, buildPath) {}

/**
 * The container class of Android modules that can be fetched using V1 builder models. legacyV1AgpVersion: The model that contains the agp
 * version used by the AndroidProject. This can be null if the AndroidProject is using an AGP version lower than the minimum supported
 * version by Android Studio
 */
internal class BasicV1AndroidModuleGradleProject(gradleProject: BasicGradleProject, buildPath: String, modelVersions: ModelVersions) :
  BasicIncompleteAndroidModule(gradleProject, buildPath, modelVersions) {

  override fun getGradleModuleAction(internedModels: InternedModels, buildInfo: BuildInfo): ActionToRun<GradleModule> {
    throw IllegalStateException("Cannot fetch models for V1 projects")
  }
}

/** The container class of Android modules that can be fetched using V2 builder models. */
internal class BasicV2AndroidModuleGradleProject(
  gradleProject: BasicGradleProject,
  buildPath: String,
  modelVersions: ModelVersions,
  val syncActionOptions: SyncActionOptions,
) : BasicIncompleteAndroidModule(gradleProject, buildPath, modelVersions) {

  override fun getGradleModuleAction(internedModels: InternedModels, buildInfo: BuildInfo): ActionToRun<GradleModule> {
    return ActionToRun(
      fun(controller: BuildController): GradleModule {
        fun fallbackJavaModule(hasKotlinMultiPlatform: Boolean = false): JavaModule {
          if (!syncActionOptions.flags.studioResilientSyncIsEnabled) {
            error("Cannot get required Android models for $gradleProject")
          }
          // If we were unable to create an AndroidModule we have enough data to create a JavaModule. This is a fallback allowing
          // users access to at least build configuration files.
          return JavaModule(
            gradleProject,
            kotlinGradleModel = null,
            kaptGradleModel = null,
            hasKotlinMultiPlatform = hasKotlinMultiPlatform,
            fetchV2SyncIssues = true,
          )
        }

        // Versions confirmed this is an AGP V2 project, so these models are required; stop immediately if any fails.
        val gradlePluginModel = controller.fetchRequiredModel(gradleProject, GradlePluginModel::class.java) ?: return fallbackJavaModule()
        val hasKotlinMultiPlatform = gradlePluginModel.hasKotlinMultiPlatform()
        val basicAndroidProject =
          controller.fetchRequiredModel(gradleProject, BasicAndroidProject::class.java) ?: return fallbackJavaModule(hasKotlinMultiPlatform)
        val androidProject =
          controller.fetchRequiredModel(gradleProject, com.android.builder.model.v2.models.AndroidProject::class.java)
            ?: return fallbackJavaModule(hasKotlinMultiPlatform)
        val androidDsl =
          controller.fetchRequiredModel(gradleProject, AndroidDsl::class.java) ?: return fallbackJavaModule(hasKotlinMultiPlatform)
        val gradlePropertiesModel =
          controller.fetchRequiredModel(gradleProject, GradlePropertiesModel::class.java)
            ?: return fallbackJavaModule(hasKotlinMultiPlatform)
        val declaredDependencies = controller.fetchOptionalModel(gradleProject, DeclaredDependencies::class.java)
        val legacyAndroidGradlePluginProperties = getLegacyAndroidGradlePluginProperties(controller, gradleProject, modelVersions)

        val mavenCoordinates = controller.fetchOptionalModel(gradleProject, ProjectMavenCoordinates::class.java)

        // Even when phased sync is on, missing project dependencies should still be reported as failures unless resilient sync is enabled
        // (where broken dependencies may have fallen back to JavaModule).
        val modelCache =
          modelCacheV2Impl(
            internedModels,
            modelVersions,
            syncActionOptions.syncTestMode,
            lenientModuleResolution = syncActionOptions.flags.studioResilientSyncIsEnabled,
            isResilientSyncEnabled = syncActionOptions.flags.studioResilientSyncIsEnabled,
          )
        val rootBuildId = buildInfo.buildPathMap[":"] ?: error("Root build (':') not found")
        val androidProjectResult =
          AndroidProjectResult.V2Project(
            modelCache = modelCache,
            rootBuildId = rootBuildId,
            buildId = BuildId(gradleProject.projectIdentifier.buildIdentifier.rootDir),
            basicAndroidProject = basicAndroidProject,
            androidProject = androidProject,
            modelVersions = modelVersions,
            androidDsl = androidDsl,
            legacyAndroidGradlePluginProperties = legacyAndroidGradlePluginProperties,
            gradlePropertiesModel = gradlePropertiesModel,
            runtimeClasspathBehaviour =
              RuntimeClasspathBehaviour(
                skipRuntimeClasspathForLibraries =
                  syncActionOptions.flags.studioFlagSkipRuntimeClasspathForLibraries &&
                    shouldSkipRuntimeClasspathForLibraries(androidProject.flags, gradlePropertiesModel),
                buildRuntimeClasspathForLibraryUnitTests = syncActionOptions.flags.studioFlagBuildRuntimeClasspathForLibraryUnitTests,
                buildRuntimeClasspathForLibraryScreenshotTests =
                  syncActionOptions.flags.studioFlagBuildRuntimeClasspathForLibraryScreenshotTests,
              ),
            additionalArtifactsInModel = syncActionOptions.flags.studioFlagMultiVariantAdditionalArtifactSupport,
            declaredDependencies = declaredDependencies,
            mavenCoordinates = mavenCoordinates,
          )

        return androidProjectResult
          .mapCatching { androidProjectResult ->
            // TODO(solodkyy): Perhaps request the version interface depending on AGP version.
            val nativeModule = controller.findNativeModuleModel(gradleProject, syncAllVariantsAndAbis = false)

            createAndroidModuleV2(
              modelVersions,
              gradleProject,
              androidProjectResult,
              nativeModule,
              buildInfo.buildPathMap,
              modelCache,
              hasKotlinMultiPlatform,
            )
          }
          .let {
            val result =
              it.ignoreExceptionsAndGet()
                // If we were unable to create an AndroidModule we have enough data to create a JavaModule. This is a fallback allowing
                // users
                // access to at least build configuration files.
                // TODO(b/254045637): Provide a fallback in the case when `BasicAndroidProject` is available but `AndroidProject` is not.
                ?: JavaModule(
                  gradleProject,
                  kotlinGradleModel = null,
                  kaptGradleModel = null,
                  hasKotlinMultiPlatform = hasKotlinMultiPlatform,
                )
            result.recordExceptions(it.exceptions)
            result
          }
      },
      fetchesV2Models = true,
    )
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
}

/** The container class of non-Android modules (including `com.android.kotlin.multiplatform.library`, which has no `Versions` model). */
internal class BasicNonAndroidIncompleteGradleModule(gradleProject: BasicGradleProject, buildPath: String) :
  BasicIncompleteGradleModule(gradleProject, buildPath) {
  override fun getGradleModuleAction(internedModels: InternedModels, buildInfo: BuildInfo): ActionToRun<GradleModule> {
    return ActionToRun(
      fun(controller: BuildController): GradleModule {
        // Kotlin and Kapt models are optional on non-Android modules.
        val kotlinGradleModel = controller.fetchOptionalModel(gradleProject, KotlinGradleModel::class.java)
        val kaptGradleModel = controller.fetchOptionalModel(gradleProject, KaptGradleModel::class.java)
        // GradlePluginModel is registered on all projects by AndroidStudioToolingPlugin.
        val hasKotlinMultiPlatform =
          controller.fetchRequiredModel(gradleProject, GradlePluginModel::class.java)?.hasKotlinMultiPlatform() == true
        // AndroidDependencySelection is only fetched for android KMP projects and will return null for JVM KMP.
        val kmpAndroidDependencySelection =
          if (hasKotlinMultiPlatform) {
            controller.fetchOptionalModel(gradleProject, KotlinMultiplatformAndroidDependencySelection::class.java)
          } else null
        // Fall back to LegacyAndroidGradlePluginProperties on older AGPs (< modelVersion 26.0) only requesting the DependencySelection.
        val legacyProperties =
          if (hasKotlinMultiPlatform && kmpAndroidDependencySelection == null) {
            getLegacyKmpAndroidGradlePluginProperties(controller, gradleProject)
          } else null
        // If this is an Android KMP project, then we would have managed to get the AndroidDependencySelection or the
        // LegacyAndroidGradlePluginProperties.
        val isKmpAndroidModule = kmpAndroidDependencySelection != null || legacyProperties != null
        val declaredDependencies =
          if (isKmpAndroidModule) controller.fetchOptionalModel(gradleProject, DeclaredDependencies::class.java) else null
        val mavenCoordinates =
          if (isKmpAndroidModule) controller.fetchOptionalModel(gradleProject, ProjectMavenCoordinates::class.java) else null
        return JavaModule(
          gradleProject = gradleProject,
          kotlinGradleModel = kotlinGradleModel,
          kaptGradleModel = kaptGradleModel,
          hasKotlinMultiPlatform = hasKotlinMultiPlatform,
          kmpAndroidDependencySelection = kmpAndroidDependencySelection,
          legacyAndroidGradlePluginProperties = legacyProperties,
          declaredDependencies = declaredDependencies,
          mavenCoordinates = mavenCoordinates,
        )
      },
      fetchesV1Models = false,
      fetchesKotlinModels = true,
    )
  }
}

private fun createAndroidModuleV2(
  modelVersions: ModelVersions,
  gradleProject: BasicGradleProject,
  androidProjectResult: AndroidProjectResult.V2Project,
  nativeModule: NativeModule?,
  buildPathMap: Map<String, BuildId>,
  modelCache: ModelCache,
  hasKotlinMultiPlatform: Boolean,
): AndroidModule {

  val ideAndroidProject = androidProjectResult.ideAndroidProject
  val allVariantNames = androidProjectResult.allVariantNames
  val defaultVariantName: String? = androidProjectResult.defaultVariantName

  val ideNativeModule = nativeModule?.let(modelCache::nativeModuleFrom)

  return AndroidModule.V2(
    modelVersions = modelVersions,
    buildPathMap = buildPathMap,
    gradleProject = gradleProject,
    androidProject = ideAndroidProject,
    allVariantNames = allVariantNames,
    defaultVariantName = defaultVariantName,
    androidVariantResolver = androidProjectResult.androidVariantResolver,
    variantFetcher = androidProjectResult.createVariantFetcher(),
    nativeModule = ideNativeModule,
    legacyAndroidGradlePluginProperties = androidProjectResult.legacyAndroidGradlePluginProperties,
    basicAndroidProject = androidProjectResult.basicAndroidProject,
    androidProjectV2 = androidProjectResult.androidProjectV2,
    androidDsl = androidProjectResult.androidDsl,
    declaredDependencies = androidProjectResult.declaredDependencies,
    mavenCoordinates = androidProjectResult.mavenCoordinates,
    hasKotlinMultiPlatform = hasKotlinMultiPlatform,
  )
}
