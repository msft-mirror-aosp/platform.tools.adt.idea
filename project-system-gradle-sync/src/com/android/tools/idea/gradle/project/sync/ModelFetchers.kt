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

import com.android.builder.model.v2.ide.ArtifactDependencies
import com.android.builder.model.v2.ide.ArtifactDependenciesAdjacencyList
import com.android.builder.model.v2.ide.ArtifactDependenciesFlatList
import com.android.builder.model.v2.ide.Edge
import com.android.builder.model.v2.ide.GraphItem
import com.android.builder.model.v2.ide.Library
import com.android.builder.model.v2.ide.UnresolvedDependency
import com.android.builder.model.v2.models.VariantDependencies
import com.android.builder.model.v2.models.VariantDependenciesAdjacencyList
import com.android.builder.model.v2.models.VariantDependenciesFlatList
import com.android.builder.model.v2.models.ndk.NativeModelBuilderParameter
import com.android.builder.model.v2.models.ndk.NativeModule
import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.model.IdeArtifactName
import com.android.tools.idea.gradle.model.IdeVariantCore
import com.android.tools.idea.gradle.project.sync.AndroidProjectResult.Companion.RuntimeClasspathBehaviour
import com.android.utils.appendCapitalized
import org.gradle.tooling.BuildController
import org.gradle.tooling.UnsupportedVersionException
import org.gradle.tooling.model.Model
import org.gradle.tooling.model.build.BuildEnvironment
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.jetbrains.kotlin.idea.gradleTooling.KotlinGradleModel
import org.jetbrains.kotlin.idea.gradleTooling.model.kapt.KaptGradleModel
import org.jetbrains.plugins.gradle.tooling.ModelBuilderService

/** Gets the [V2AndroidProject] or [ModelVersions] (based on [modelType]) for the given [BasicGradleProject]. */
internal fun <T> BuildController.findNonParameterizedV2Model(project: BasicGradleProject, modelType: Class<T>): T? {
  return findModel(project, modelType)
}

/**
 * Fetches the Gradle version from [BuildEnvironment] across [buildModels].
 *
 * Under resilient sync, fetching `BuildEnvironment` on a build that failed configuration returns `null`, so try all builds in the composite
 * before giving up.
 */
internal fun BuildController.fetchGradleVersion(buildModels: Collection<GradleBuild>): String? = buildModels.firstNotNullOfOrNull {
  fetchRequiredModel(it, BuildEnvironment::class.java)?.gradle?.gradleVersion
}

internal fun parameterMutatorForProject(
  runtimeClasspathBehaviour: RuntimeClasspathBehaviour,
  projectType: IdeAndroidProjectType,
  hasNoInboundDependencies: Boolean,
  additionalArtifactsInModel: Boolean,
): (com.android.builder.model.v2.models.ModelBuilderParameter) -> Unit = {
  when {
    hasNoInboundDependencies -> it.buildAllRuntimeClasspaths(additionalArtifactsInModel)
    runtimeClasspathBehaviour.skipRuntimeClasspathForLibraries && projectType == IdeAndroidProjectType.PROJECT_TYPE_LIBRARY ->
      it.buildOnlyTestRuntimeClasspaths(
        buildUnitTestsRuntime = runtimeClasspathBehaviour.buildRuntimeClasspathForLibraryUnitTests,
        buildScreenshotTestsRuntime = runtimeClasspathBehaviour.buildRuntimeClasspathForLibraryScreenshotTests,
        additionalArtifactsInModel,
      )
    else -> it.buildAllRuntimeClasspaths(additionalArtifactsInModel)
  }
}

/** Valid only for [VariantDependencies] using model parameter for the given [BasicGradleProject] using . */
internal fun BuildController.findVariantDependenciesV2Model(
  project: BasicGradleProject,
  modelVersions: ModelVersions,
  variantName: String,
  parameterMutator: (com.android.builder.model.v2.models.ModelBuilderParameter) -> Unit,
): VariantDependenciesCompat? {
  // Only called on confirmed AGP V2 modules, so VariantDependencies is required.
  fun <T : Any> fetchVariantDependencies(
    clazz: Class<T>,
    parameterMutator: (com.android.builder.model.v2.models.ModelBuilderParameter) -> Unit,
  ) =
    fetchRequiredModel(project, clazz, com.android.builder.model.v2.models.ModelBuilderParameter::class.java) {
      it.variantName = variantName
      parameterMutator(it)
    }

  return if (modelVersions[ModelFeature.HAS_ADJACENCY_LIST_DEPENDENCY_GRAPH]) {
    fetchVariantDependencies(VariantDependenciesAdjacencyList::class.java, parameterMutator)?.let {
      VariantDependenciesCompat.AdjacencyList(it, modelVersions)
    }
  } else {
    fetchVariantDependencies(VariantDependencies::class.java, parameterMutator)?.let {
      VariantDependenciesCompat.GraphItemList(it, modelVersions)
    }
  }
}

internal fun BuildController.findNativeVariantAbiModel(
  module: AndroidModule,
  variantName: String,
  abiToRequest: String,
): NativeVariantAbiResult {
  return if (module.nativeModelVersion == AndroidModule.NativeModelVersion.V2) {
    // V2 model is available, trigger the sync with V2 API
    // NOTE: Even though we drop the value returned the side effects of this code are important. Native sync creates file on the disk
    // which are later used.
    // Preserve NativeVariantAbiResult.None fallback when null is returned while still streaming real errors in resilient mode.
    val model =
      fetchOptionalModel(module.findModelRoot, NativeModule::class.java, NativeModelBuilderParameter::class.java) { parameter ->
        parameter.variantsToGenerateBuildInformation = listOf(variantName)
        parameter.abisToGenerateBuildInformation = listOf(abiToRequest)
      }
    if (model != null) NativeVariantAbiResult.V2(abiToRequest) else NativeVariantAbiResult.None
  } else {
    NativeVariantAbiResult.None
  }
}

internal fun BuildController.findNativeModuleModel(project: BasicGradleProject, syncAllVariantsAndAbis: Boolean): NativeModule? {
  return try {
    // NativeModule's builder returns null for Android projects without C++/NDK, so treat it as optional here.
    if (!syncAllVariantsAndAbis) {
      // With single variant mode, we first only collect basic project information. The more complex information will be collected later
      // for the selected variant and ABI.
      fetchOptionalModel(project, NativeModule::class.java, NativeModelBuilderParameter::class.java) {
        it.variantsToGenerateBuildInformation = emptyList()
        it.abisToGenerateBuildInformation = emptyList()
      }
    } else {
      // If single variant is not enabled, we sync all variant and ABIs at once.
      fetchOptionalModel(project, NativeModule::class.java, NativeModelBuilderParameter::class.java) {
        it.variantsToGenerateBuildInformation = null
        it.abisToGenerateBuildInformation = null
      }
    }
  } catch (e: UnsupportedVersionException) {
    // Using old version of Gradle that does not support V2 models.
    null
  }
}

internal val androidArtifactSuffixes = listOf("", "unitTest", "androidTest", "screenshotTest", "testFixtures")

/**
 * Computes a comma-separated list of Kotlin compilation names to request from the Kotlin model builder for [variant].
 *
 * For standard artifacts, the compilation name is `<variantName><ArtifactSuffix>` (e.g. `debugUnitTest`). For the sources of AGP test
 * suites, the compilation name is the source set identifier AGP reports for the test suite artifact (e.g. `debugMixedTest`).
 */
internal fun computeKotlinModelParameter(variant: IdeVariantCore): String {
  val candidates = mutableSetOf<String>()
  for (suffix in androidArtifactSuffixes) {
    candidates.add(variant.name.appendCapitalized(suffix))
  }
  for (component in variant.testSuiteComponents) {
    for (artifact in component.hostTestSuiteArtifacts) {
      candidates.add(artifact.sourceSetIdentifier)
    }
    for (artifact in component.deviceTestSuiteArtifacts) {
      candidates.add(artifact.sourceSetIdentifier)
    }
  }
  return candidates.joinToString(separator = ",")
}

internal fun computeKaptModelParameter(variantName: String): String =
  androidArtifactSuffixes.joinToString(separator = ",") { artifactSuffix -> variantName.appendCapitalized(artifactSuffix) }

internal fun BuildController.fetchKotlinGradleModel(root: Model, selectedVariant: IdeVariantCore?): KotlinGradleModel? =
  // Kotlin models are optional and only present when the Kotlin plugin is applied.
  if (selectedVariant != null) {
    val parameterValue = computeKotlinModelParameter(selectedVariant)
    fetchOptionalModel(root, KotlinGradleModel::class.java, ModelBuilderService.Parameter::class.java) { it.value = parameterValue }
  } else {
    fetchOptionalModel(root, KotlinGradleModel::class.java)
  }

internal fun BuildController.fetchKaptGradleModel(root: Model, selectedVariantName: String?): KaptGradleModel? =
  // Kapt models are optional and only present when the Kapt plugin is applied.
  if (selectedVariantName != null) {
    val parameterValue = computeKaptModelParameter(selectedVariantName)
    fetchOptionalModel(root, KaptGradleModel::class.java, ModelBuilderService.Parameter::class.java) { it.value = parameterValue }
  } else {
    fetchOptionalModel(root, KaptGradleModel::class.java)
  }

/** Kotlin related models that are fetched when importing Android projects. */
internal data class AllKotlinModels(val kotlinModel: KotlinGradleModel?, val kaptModel: KaptGradleModel?)

internal fun BuildController.findKotlinModelsForAndroidProject(root: Model, variant: IdeVariantCore): AllKotlinModels {
  val kotlinModel = fetchKotlinGradleModel(root, variant)
  val kaptModel = fetchKaptGradleModel(root, variant.name)
  return AllKotlinModels(kotlinModel, kaptModel)
}

sealed class VariantDependenciesCompat(
  val mainArtifact: ArtifactDependenciesCompat,
  val deviceTestArtifacts: Map<IdeArtifactName, ArtifactDependenciesCompat>,
  val hostTestArtifacts: Map<IdeArtifactName, ArtifactDependenciesCompat>,
  /** Test suite source dependencies, keyed by test suite name and then by test suite source set identifier. */
  val testSuiteArtifacts: Map<String, Map<String, ArtifactDependenciesCompat>>,
  val testFixturesArtifact: ArtifactDependenciesCompat?,
  val libraries: Map<String, Library>,
) {
  class FlatList(variantDependencies: VariantDependenciesFlatList, modelVersions: ModelVersions) :
    VariantDependenciesCompat(
      ArtifactDependenciesCompat.FlatList(variantDependencies.mainArtifact),
      if (modelVersions[ModelFeature.TEST_ARTIFACTS_AND_SOURCE_SETS_IN_MAPS]) {
        variantDependencies.deviceTestArtifacts.map { (k, v) -> convertArtifactName(k) to ArtifactDependenciesCompat.FlatList(v) }.toMap()
      } else {
        emptyMap()
      },
      if (modelVersions[ModelFeature.TEST_ARTIFACTS_AND_SOURCE_SETS_IN_MAPS]) {
        variantDependencies.hostTestArtifacts.map { (k, v) -> convertArtifactName(k) to ArtifactDependenciesCompat.FlatList(v) }.toMap()
      } else {
        emptyMap()
      },
      emptyMap(),
      variantDependencies.testFixturesArtifact?.let { ArtifactDependenciesCompat.FlatList(it) },
      variantDependencies.libraries,
    )

  class AdjacencyList(variantDependencies: VariantDependenciesAdjacencyList, modelVersions: ModelVersions) :
    VariantDependenciesCompat(
      ArtifactDependenciesCompat.AdjacencyList(variantDependencies.mainArtifact),
      if (modelVersions[ModelFeature.TEST_ARTIFACTS_AND_SOURCE_SETS_IN_MAPS]) {
        variantDependencies.deviceTestArtifacts
          .map { (k, v) -> convertArtifactName(k) to ArtifactDependenciesCompat.AdjacencyList(v) }
          .toMap()
      } else {
        variantDependencies.androidTestArtifact?.let { mapOf(IdeArtifactName.ANDROID_TEST to ArtifactDependenciesCompat.AdjacencyList(it)) }
          ?: emptyMap()
      },
      if (modelVersions[ModelFeature.TEST_ARTIFACTS_AND_SOURCE_SETS_IN_MAPS]) {
        variantDependencies.hostTestArtifacts
          .map { (k, v) -> convertArtifactName(k) to ArtifactDependenciesCompat.AdjacencyList(v) }
          .toMap()
      } else {
        variantDependencies.unitTestArtifact?.let { mapOf(IdeArtifactName.UNIT_TEST to ArtifactDependenciesCompat.AdjacencyList(it)) }
          ?: emptyMap()
      },
      if (modelVersions[ModelFeature.HAS_TEST_SUITES]) {
        variantDependencies.testSuiteArtifacts.mapValues { (_, suiteDeps) ->
          suiteDeps.sourcesDependencies.associate { sourceDependency ->
            sourceDependency.name to ArtifactDependenciesCompat.AdjacencyList(sourceDependency.artifactDependencies)
          }
        }
      } else emptyMap(),
      variantDependencies.testFixturesArtifact?.let { ArtifactDependenciesCompat.AdjacencyList(it) },
      variantDependencies.libraries,
    )

  class GraphItemList(variantDependencies: VariantDependencies, modelVersions: ModelVersions) :
    VariantDependenciesCompat(
      ArtifactDependenciesCompat.GraphItemList(variantDependencies.mainArtifact),
      if (modelVersions[ModelFeature.TEST_ARTIFACTS_AND_SOURCE_SETS_IN_MAPS]) {
        variantDependencies.deviceTestArtifacts
          .map { (k, v) -> convertArtifactName(k) to ArtifactDependenciesCompat.GraphItemList(v) }
          .toMap()
      } else {
        variantDependencies.androidTestArtifact?.let { mapOf(IdeArtifactName.ANDROID_TEST to ArtifactDependenciesCompat.GraphItemList(it)) }
          ?: emptyMap()
      },
      if (modelVersions[ModelFeature.TEST_ARTIFACTS_AND_SOURCE_SETS_IN_MAPS]) {
        variantDependencies.hostTestArtifacts
          .map { (k, v) -> convertArtifactName(k) to ArtifactDependenciesCompat.GraphItemList(v) }
          .toMap()
      } else {
        variantDependencies.unitTestArtifact?.let { mapOf(IdeArtifactName.UNIT_TEST to ArtifactDependenciesCompat.GraphItemList(it)) }
          ?: emptyMap()
      },
      if (modelVersions[ModelFeature.HAS_TEST_SUITES])
        variantDependencies.testSuiteArtifacts.mapValues { (_, suiteDeps) ->
          suiteDeps.sourcesDependencies.associate { sourceDependency ->
            sourceDependency.name to ArtifactDependenciesCompat.GraphItemList(sourceDependency.artifactDependencies)
          }
        }
      else emptyMap(),
      variantDependencies.testFixturesArtifact?.let { ArtifactDependenciesCompat.GraphItemList(it) },
      variantDependencies.libraries,
    )
}

sealed class ArtifactDependenciesCompat(
  val compileDependencies: DependencyGraphCompat,
  val runtimeDependencies: DependencyGraphCompat?,
  val unresolvedDependencies: List<UnresolvedDependency>,
) {
  class FlatList(artifactDependencies: ArtifactDependenciesFlatList) :
    ArtifactDependenciesCompat(
      DependencyGraphCompat.FlatList(artifactDependencies.compileDependencies),
      artifactDependencies.runtimeDependencies?.let { DependencyGraphCompat.FlatList(it) },
      artifactDependencies.unresolvedDependencies,
    )

  class AdjacencyList(artifactDependencies: ArtifactDependenciesAdjacencyList) :
    ArtifactDependenciesCompat(
      DependencyGraphCompat.AdjacencyList(artifactDependencies.compileDependencies),
      artifactDependencies.runtimeDependencies?.let { DependencyGraphCompat.AdjacencyList(it) },
      artifactDependencies.unresolvedDependencies,
    )

  class GraphItemList(artifactDependencies: ArtifactDependencies) :
    ArtifactDependenciesCompat(
      DependencyGraphCompat.GraphItemList(artifactDependencies.compileDependencies),
      artifactDependencies.runtimeDependencies?.let { DependencyGraphCompat.GraphItemList(it) },
      artifactDependencies.unresolvedDependencies,
    )
}

sealed class DependencyGraphCompat {
  data class FlatList(val libraryKeys: List<String>) : DependencyGraphCompat()

  data class AdjacencyList(val edges: List<Edge>) : DependencyGraphCompat()

  data class GraphItemList(val graphItems: List<GraphItem>) : DependencyGraphCompat()
}

/** Utility method for setting the parameters */
fun com.android.builder.model.v2.models.ModelBuilderParameter.buildAllRuntimeClasspaths(addAdditionalArtifactsInModel: Boolean) {
  dontBuildRuntimeClasspath = false
  dontBuildUnitTestRuntimeClasspath = false
  dontBuildScreenshotTestRuntimeClasspath = false
  dontBuildAndroidTestRuntimeClasspath = false
  dontBuildTestFixtureRuntimeClasspath = false
  dontBuildHostTestRuntimeClasspath = mapOf("UnitTest" to false, "ScreenshotTest" to false)
  additionalArtifactsInModel = addAdditionalArtifactsInModel
}

fun com.android.builder.model.v2.models.ModelBuilderParameter.buildOnlyTestRuntimeClasspaths(
  buildUnitTestsRuntime: Boolean,
  buildScreenshotTestsRuntime: Boolean,
  addAdditionalArtifactsInModel: Boolean,
) {
  dontBuildRuntimeClasspath = true
  dontBuildUnitTestRuntimeClasspath = !buildUnitTestsRuntime
  dontBuildScreenshotTestRuntimeClasspath = !buildScreenshotTestsRuntime
  dontBuildAndroidTestRuntimeClasspath = false
  dontBuildTestFixtureRuntimeClasspath = true
  dontBuildHostTestRuntimeClasspath =
    mapOf("UnitTest" to dontBuildUnitTestRuntimeClasspath, "ScreenshotTest" to dontBuildScreenshotTestRuntimeClasspath)
  additionalArtifactsInModel = addAdditionalArtifactsInModel
}
