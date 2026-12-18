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

import com.android.builder.model.v2.ide.ArtifactDependenciesAdjacencyList
import com.android.builder.model.v2.ide.Edge
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.ModelBuilderParameter
import com.android.builder.model.v2.models.ProjectSyncIssues
import com.android.builder.model.v2.models.VariantDependencies
import com.android.builder.model.v2.models.VariantDependenciesAdjacencyList
import com.android.builder.model.v2.models.Versions
import com.android.builder.model.v2.models.ndk.NativeModelBuilderParameter
import com.android.builder.model.v2.models.ndk.NativeModule
import com.android.ide.common.repository.AgpVersion
import com.android.ide.gradle.model.AdditionalClassifierArtifactsModelParameter
import com.android.ide.gradle.model.ArtifactIdentifierImpl
import com.android.ide.gradle.model.LegacyAndroidGradlePluginProperties
import com.android.ide.gradle.model.LegacyAndroidGradlePluginPropertiesModelParameters
import com.android.ide.gradle.model.LegacyV1AgpVersionModel
import com.android.ide.gradle.model.artifacts.AdditionalClassifierArtifactsModel
import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.model.IdeArtifactName
import com.android.tools.idea.gradle.model.impl.IdeAndroidArtifactCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeAndroidProjectImpl
import com.android.tools.idea.gradle.model.impl.IdeUnresolvedLibraryTableImpl
import com.android.tools.idea.gradle.model.impl.IdeVariantCoreImpl
import com.android.tools.idea.gradle.model.ndk.v2.IdeNativeModule
import com.google.common.truth.Truth.assertThat
import com.intellij.gradle.toolingExtension.impl.modelAction.GradleModelFetchFailureState
import java.io.File
import kotlin.test.assertFailsWith
import org.gradle.tooling.BuildAction
import org.gradle.tooling.BuildController
import org.gradle.tooling.Failure
import org.gradle.tooling.FetchModelResult
import org.gradle.tooling.UnknownModelException
import org.gradle.tooling.model.BuildIdentifier
import org.gradle.tooling.model.BuildModel
import org.gradle.tooling.model.DomainObjectSet
import org.gradle.tooling.model.GradleProject
import org.gradle.tooling.model.ProjectIdentifier
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.jetbrains.kotlin.idea.gradleTooling.KotlinGradleModel
import org.jetbrains.kotlin.idea.gradleTooling.model.kapt.KaptGradleModel
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider.GradleModelConsumer
import org.jetbrains.plugins.gradle.tooling.ModelBuilderService
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito
import org.mockito.Mockito.`when` as whenever

class CachingBuildControllerTest {
  @get:Rule val tempFolder = TemporaryFolder()
  private val cachedModels = ModelProviderCachedData()
  private val gradle = FakeGradle()
  private val app = gradleProject(buildRootDir = File("/root"), projectPath = ":app")

  @Test
  fun `models without parameters are served from the cache to all model providers`() {
    val first = gradle.controller().toCachingController(cachedModels).findModel(app, Versions::class.java)
    val second = gradle.controller().toCachingController(cachedModels).getModel(app, Versions::class.java)

    assertThat(second).isSameAs(first)
    assertThat(gradle.requests).hasSize(1)
  }

  @Test
  fun `null results are cached for findModel but getModel is delegated again`() {
    gradle.nullModels += NativeModule::class.java
    val controller = gradle.controller().toCachingController(cachedModels)

    assertThat(controller.findModel(app, NativeModule::class.java)).isNull()
    assertThat(controller.findModel(app, NativeModule::class.java)).isNull()
    assertThat(gradle.requests).hasSize(1)

    assertThat(controller.getModel(app, NativeModule::class.java)).isNull()
    assertThat(gradle.requests).hasSize(2)
  }

  @Test
  fun `failed findModel requests cache null so subsequent findModel does not retry`() {
    gradle.failingModels += AdditionalClassifierArtifactsModel::class.java
    val controller = gradle.controller().toCachingController(cachedModels)
    val guava = ArtifactIdentifierImpl("com.google.guava", "guava", "33.0")
    fun findAdditionalClassifierArtifacts() =
      controller.findModel(app, AdditionalClassifierArtifactsModel::class.java, AdditionalClassifierArtifactsModelParameter::class.java) {
        it.artifactIdentifiers = listOf(guava)
      }

    assertFailsWith<RuntimeException> { findAdditionalClassifierArtifacts() }
    assertThat(findAdditionalClassifierArtifacts()).isNull()
    assertThat(gradle.requests).hasSize(1)
  }

  @Test
  fun `models are cached per project and build`() {
    val lib = gradleProject(buildRootDir = File("/root"), projectPath = ":lib")
    val includedApp = gradleProject(buildRootDir = File("/included"), projectPath = ":app")
    val sameApp = gradleProject(buildRootDir = File("/root"), projectPath = ":app")
    val controller = gradle.controller().toCachingController(cachedModels)

    val appModel = controller.findModel(app, BasicAndroidProject::class.java)

    assertThat(controller.findModel(lib, BasicAndroidProject::class.java)).isNotSameAs(appModel)
    assertThat(controller.findModel(includedApp, BasicAndroidProject::class.java)).isNotSameAs(appModel)
    assertThat(controller.findModel(sameApp, BasicAndroidProject::class.java)).isSameAs(appModel)
    assertThat(gradle.requests).hasSize(3)
  }

  @Test
  fun `models with ModelBuilderService Parameter are cached by parameter value`() {
    val controller = gradle.controller().toCachingController(cachedModels)
    fun findKaptModel(value: String) =
      controller.findModel(app, KaptGradleModel::class.java, ModelBuilderService.Parameter::class.java) { it.value = value }

    val debug = findKaptModel("debug,debugUnitTest")

    assertThat(findKaptModel("debug,debugUnitTest")).isSameAs(debug)
    assertThat(findKaptModel("release,releaseUnitTest")).isNotSameAs(debug)
    assertThat(gradle.requests).hasSize(2)
  }

  @Test
  fun `models with ModelBuilderParameter are cached by parameter values`() {
    val controller = gradle.controller().toCachingController(cachedModels)
    fun findVariantDependencies(variantName: String, dontBuildRuntimeClasspath: Boolean) =
      controller.findModel(app, VariantDependencies::class.java, ModelBuilderParameter::class.java) {
        it.variantName = variantName
        it.dontBuildRuntimeClasspath = dontBuildRuntimeClasspath
      }

    val debug = findVariantDependencies("debug", dontBuildRuntimeClasspath = false)

    assertThat(findVariantDependencies("debug", dontBuildRuntimeClasspath = false)).isSameAs(debug)
    assertThat(findVariantDependencies("debug", dontBuildRuntimeClasspath = true)).isNotSameAs(debug)
    assertThat(findVariantDependencies("release", dontBuildRuntimeClasspath = false)).isNotSameAs(debug)
    assertThat(gradle.requests).hasSize(3)
  }

  @Test
  fun `models with LegacyAndroidGradlePluginPropertiesModelParameters are cached by parameter values`() {
    val controller = gradle.controller().toCachingController(cachedModels)
    fun findLegacyProperties(namespace: Boolean) =
      controller.findModel(
        app,
        LegacyAndroidGradlePluginProperties::class.java,
        LegacyAndroidGradlePluginPropertiesModelParameters::class.java,
      ) {
        it.namespace = namespace
      }

    val legacyProperties = findLegacyProperties(namespace = true)

    assertThat(findLegacyProperties(namespace = true)).isSameAs(legacyProperties)
    assertThat(findLegacyProperties(namespace = false)).isNotSameAs(legacyProperties)
    assertThat(gradle.requests).hasSize(2)
  }

  @Test
  fun `models with AdditionalClassifierArtifactsModelParameter are cached by identifier set`() {
    val controller = gradle.controller().toCachingController(cachedModels)
    val guava = ArtifactIdentifierImpl("com.google.guava", "guava", "33.0")
    val junit = ArtifactIdentifierImpl("junit", "junit", "4.13.2")
    fun findAdditionalClassifierArtifacts(vararg ids: ArtifactIdentifierImpl) =
      controller.findModel(app, AdditionalClassifierArtifactsModel::class.java, AdditionalClassifierArtifactsModelParameter::class.java) {
        it.artifactIdentifiers = ids.toList()
      }

    val first = findAdditionalClassifierArtifacts(guava, junit)

    assertThat(findAdditionalClassifierArtifacts(junit, guava)).isSameAs(first)
    assertThat(findAdditionalClassifierArtifacts(guava)).isNotSameAs(first)
    assertThat(gradle.requests).hasSize(2)
  }

  @Test
  fun `fetchAdditionalClassifierArtifactsModel skips Gradle request when all artifacts are cached or local`() {
    val recordedParameters = mutableListOf<List<String>>()
    val controller =
      Mockito.mock(BuildController::class.java) { invocation ->
        when (invocation.method.name) {
          "findModel" -> {
            val action = invocation.arguments[3] as org.gradle.api.Action<AdditionalClassifierArtifactsModelParameter>
            val recorded =
              object : AdditionalClassifierArtifactsModelParameter {
                private var ids: Collection<com.android.ide.gradle.model.ArtifactIdentifier> = emptyList()

                override fun getArtifactIdentifiers() = ids

                override fun setArtifactIdentifiers(ids: Collection<com.android.ide.gradle.model.ArtifactIdentifier>) {
                  this.ids = ids
                }
              }
            action.execute(recorded)
            recordedParameters += recorded.artifactIdentifiers.map(::idToString)
            Mockito.mock(AdditionalClassifierArtifactsModel::class.java)
          }
          else -> null
        }
      }
    val guava = ArtifactIdentifierImpl("com.google.guava", "guava", "33.0")
    val localJar = ArtifactIdentifierImpl("__local_jars__", "foo.jar", "unspecified")

    // Resync with everything cached (plus a local jar): must return null without calling controller.findModel.
    val cachedResult =
      fetchAdditionalClassifierArtifactsModel(
        controller = controller,
        findModelRoot = app,
        identifiers = listOf(guava, localJar),
        cachedLibraries = setOf("com.google.guava:guava:33.0"),
      )
    assertThat(cachedResult).isNull()
    assertThat(recordedParameters).isEmpty()

    // Initial sync (or partially cached): calls controller.findModel with only uncached non-local identifiers.
    val junit = ArtifactIdentifierImpl("junit", "junit", "4.13.2")
    val freshResult =
      fetchAdditionalClassifierArtifactsModel(
        controller = controller,
        findModelRoot = app,
        identifiers = listOf(guava, localJar, junit),
        cachedLibraries = setOf("com.google.guava:guava:33.0"),
      )
    assertThat(freshResult).isNotNull()
    assertThat(recordedParameters).containsExactly(listOf("junit:junit:4.13.2"))
  }

  @Test
  fun `models requested only once per sync are always delegated`() {
    val controller = gradle.controller().toCachingController(cachedModels)
    fun findNativeModule() =
      controller.findModel(app, NativeModule::class.java, NativeModelBuilderParameter::class.java) {
        it.variantsToGenerateBuildInformation = emptyList()
        it.abisToGenerateBuildInformation = emptyList()
      }

    assertThat(findNativeModule()).isNotSameAs(findNativeModule())
    assertThat(gradle.requests).hasSize(2)
    assertThat(cachedModels.modelCache).isEmpty()
  }

  @Test
  fun `requests targeting a project with an unrecognized parameter type fail`() {
    val controller = gradle.controller().toCachingController(cachedModels)

    val exception =
      assertFailsWith<IllegalStateException> {
        controller.findModel(app, Versions::class.java, UnknownParameter::class.java) { it.value = "value" }
      }

    assertThat(exception.message).contains(UnknownParameter::class.java.name)
    assertThat(gradle.requests).isEmpty()
  }

  @Test
  fun `ProjectSyncIssues and models not targeting a project are not cached`() {
    val controller = gradle.controller().toCachingController(cachedModels)
    val gradleBuild = Mockito.mock(GradleBuild::class.java)

    assertThat(controller.findModel(app, ProjectSyncIssues::class.java))
      .isNotSameAs(controller.findModel(app, ProjectSyncIssues::class.java))
    assertThat(controller.findModel(gradleBuild, Versions::class.java)).isNotSameAs(controller.findModel(gradleBuild, Versions::class.java))
    // Requests not targeting a project are passed through, whatever their parameter type.
    controller.findModel(gradleBuild, Versions::class.java, UnknownParameter::class.java) { it.value = "value" }
    assertThat(gradle.requests).hasSize(5)
    assertThat(cachedModels.modelCache).isEmpty()
  }

  @Test
  fun `models requested by nested build actions are cached`() {
    val controller = gradle.controller().toCachingController(cachedModels)

    val models = controller.run(List(2) { BuildAction { nestedController -> nestedController.findModel(app, Versions::class.java) } })

    assertThat(models[1]).isSameAs(models[0])
    assertThat(controller.findModel(app, Versions::class.java)).isSameAs(models[0])
    assertThat(gradle.requests).hasSize(1)
  }

  @Test
  fun `clear drops the cached models`() {
    val controller = gradle.controller().toCachingController(cachedModels)
    val model = controller.findModel(app, Versions::class.java)

    cachedModels.clear()

    assertThat(controller.findModel(app, Versions::class.java)).isNotSameAs(model)
    assertThat(gradle.requests).hasSize(2)
  }

  @Test
  fun `PhasedSyncAdditionalModelProvider does not record ANDROID_FINISHED when legacy providers need to run`() {
    val statsDir = tempFolder.newFolder("stats")
    val javaLib = gradleProject(buildRootDir = File("/root"), projectPath = ":javaLib")
    val unsupportedAndroidApp = gradleProject(buildRootDir = File("/root"), projectPath = ":unsupportedAndroidApp")
    val gradleBuild = gradleBuild(buildRootDir = File("/root"), projects = listOf(app, javaLib, unsupportedAndroidApp))
    val options = syncOptions(statsDir = statsDir.absolutePath)
    cachedModels.versions[app] = Mockito.mock(Versions::class.java)
    cachedModels.data[app] =
      CachedAndroidProjectData(
        modelVersions = Mockito.mock(ModelVersions::class.java),
        selectedVariantName = "debug",
        ideAndroidProject = Mockito.mock(IdeAndroidProjectImpl::class.java),
        shouldSkipRuntimeClassPathForLibraries = false,
        allOutgoingProjectDependencies = emptyList(),
      )
    cachedModels.fetchedVariants[app] = emptyList()
    gradle.nullProjectModels += (javaLib to Versions::class.java)

    PhasedSyncAdditionalModelProvider(options, cachedModels).populateModels(gradle.controller(), listOf(gradleBuild), NoOpConsumer)

    // When legacy providers will run after PhasedSyncAdditionalModelProvider, it must keep the cache populated and leave
    // ANDROID_FINISHED to AndroidExtraModelProvider.
    assertThat(cachedModels.shouldRunLegacyModelProviders).isTrue()
    assertThat(statsDir.listFiles().orEmpty().filter { it.name.endsWith(MeasurementCheckpoint.ANDROID_FINISHED.name) }).isEmpty()

    // Unsupported Android modules (where cachedModels.versions[project] == null, but Versions is present) must not be queried as
    // non-Android Java modules without variant parameters.
    assertThat(cachedModels.modelCache.keys.map { it.projectPath to it.modelType })
      .doesNotContain(":unsupportedAndroidApp" to KotlinGradleModel::class.java)
    assertThat(cachedModels.modelCache.keys.map { it.projectPath to it.modelType })
      .doesNotContain(":unsupportedAndroidApp" to KaptGradleModel::class.java)

    // Assert that additional providers didn't run because shouldRunLegacyModelProviders is true, making request size empty.
    assertThat(gradle.requests).isEmpty()
    val cachingController = gradle.controller().toCachingController(cachedModels)
    assertThat(cachingController.fetchKotlinGradleModel(app, selectedVariant = null)).isNotNull()
    assertThat(cachingController.findModel(javaLib, KotlinGradleModel::class.java)).isNotNull()
    assertThat(cachingController.findModel(javaLib, KaptGradleModel::class.java)).isNotNull()
    assertThat(gradle.requests).hasSize(3)
  }

  @Test
  fun `PhasedSyncAdditionalModelProvider only requests unparameterized Kotlin and Kapt models for non-Android modules`() {
    val statsDir = tempFolder.newFolder("stats_phased_java_and_android")
    val options = syncOptions(statsDir = statsDir.absolutePath)
    val javaLib = gradleProject(buildRootDir = File("/root"), projectPath = ":javaLib")
    val consumedModels = mutableListOf<Pair<String, Class<*>>>()
    val consumer =
      object : GradleModelConsumer {
        override fun consumeBuildModel(buildModel: BuildModel, `object`: Any, clazz: Class<*>) = Unit

        override fun consumeProjectModel(projectModel: BasicGradleProject, `object`: Any, clazz: Class<*>) {
          consumedModels += projectModel.projectIdentifier.projectPath to clazz
        }
      }
    val phasedOnlyCache =
      ModelProviderCachedData().apply {
        markAllProjectsSupportedByPhasedSync()
        versions[app] = Mockito.mock(Versions::class.java)
      }
    gradle.nullProjectModels += (javaLib to Versions::class.java)
    val gradleBuild = gradleBuild(buildRootDir = File("/root"), projects = listOf(app, javaLib))

    PhasedSyncAdditionalModelProvider(options, phasedOnlyCache).populateModels(gradle.controller(), listOf(gradleBuild), consumer)

    // Non-Android :javaLib gets unparameterized KotlinGradleModel and KaptGradleModel in the fallback block, whereas Android :app
    // (which has versions[app] != null) is never queried by the Java fallback block.
    assertThat(consumedModels)
      .containsExactly(
        ":javaLib" to KotlinGradleModel::class.java,
        ":javaLib" to KaptGradleModel::class.java,
      )
  }

  @Test
  fun `PhasedSyncAdditionalModelProvider skips native and classifier artifact fetches in resilient mode when selected variant is missing`() {
    val statsDir = tempFolder.newFolder("stats_phased_resilient_skip")
    val options = syncOptions(statsDir = statsDir.absolutePath, isResilientSyncEnabled = true)
    val broken = gradleProject(buildRootDir = File("/root"), projectPath = ":broken")
    val wrongVariant = gradleProject(buildRootDir = File("/root"), projectPath = ":wrongVariant")
    val debugVariant = Mockito.mock(IdeVariantCoreImpl::class.java).apply { whenever(name).thenReturn("debug") }
    val releaseVariant = Mockito.mock(IdeVariantCoreImpl::class.java).apply { whenever(name).thenReturn("release") }
    val androidProject = Mockito.mock(IdeAndroidProjectImpl::class.java).apply { whenever(coreVariants).thenReturn(listOf(debugVariant)) }
    val modelVersions = ModelVersions(AgpVersion.parse("8.9.0"), ModelVersion(Int.MIN_VALUE, Int.MIN_VALUE, "8.9.0"), null)
    val cachedData =
      CachedAndroidProjectData(
        selectedVariantName = "debug",
        modelVersions = modelVersions,
        ideAndroidProject = androidProject,
        shouldSkipRuntimeClassPathForLibraries = false,
        allOutgoingProjectDependencies = emptyList(),
        selectedAbiName = "x86_64",
        ideNativeModule = Mockito.mock(IdeNativeModule::class.java),
      )
    val phasedOnlyCache =
      ModelProviderCachedData().apply {
        markAllProjectsSupportedByPhasedSync()
        libraryTable = IdeUnresolvedLibraryTableImpl(emptyList())
        versions[broken] = Mockito.mock(Versions::class.java)
        versions[wrongVariant] = Mockito.mock(Versions::class.java)
        data[broken] = cachedData
        data[wrongVariant] = cachedData
        fetchedVariants[wrongVariant] = listOf(releaseVariant)
        exceptionsAndSyncIssues[broken] = IdeAndroidSyncIssuesAndExceptions(emptyList(), listOf(RuntimeException("boom")))
      }
    gradle.nullModels += ProjectSyncIssues::class.java
    val consumedModels = mutableListOf<Pair<String, Class<*>>>()
    val consumer =
      object : GradleModelConsumer {
        override fun consumeBuildModel(buildModel: BuildModel, `object`: Any, clazz: Class<*>) = Unit

        override fun consumeProjectModel(projectModel: BasicGradleProject, `object`: Any, clazz: Class<*>) {
          consumedModels += projectModel.projectIdentifier.projectPath to clazz
        }
      }
    val gradleBuild = gradleBuild(buildRootDir = File("/root"), projects = listOf(broken, wrongVariant))

    PhasedSyncAdditionalModelProvider(options, phasedOnlyCache).populateModels(gradle.controller(), listOf(gradleBuild), consumer)

    assertThat(gradle.requests)
      .containsNoneOf(KaptGradleModel::class.java, AdditionalClassifierArtifactsModel::class.java, NativeModule::class.java)
    assertThat(gradle.requests).contains(KotlinGradleModel::class.java)
    assertThat(gradle.requests).contains(ProjectSyncIssues::class.java)
    assertThat(consumedModels)
      .containsExactly(
        ":broken" to KotlinGradleModel::class.java,
        ":wrongVariant" to KotlinGradleModel::class.java,
        ":broken" to IdeAndroidSyncIssuesAndExceptions::class.java,
      )
  }

  @Test
  fun `PhasedSyncDependencyModelProvider streams direct throws in resilient mode without duplicating sync issues or aborting siblings`() {
    val options = syncOptions(statsDir = "", isResilientSyncEnabled = true)
    val broken = gradleProject(buildRootDir = File("/root"), projectPath = ":broken")
    val sibling = gradleProject(buildRootDir = File("/root"), projectPath = ":sibling")
    val phasedCache =
      ModelProviderCachedData().apply {
        markAllProjectsSupportedByPhasedSync()
        versions[broken] = Mockito.mock(Versions::class.java)
        versions[sibling] = Mockito.mock(Versions::class.java)
        data[broken] = cachedAndroidProjectData(androidVariant())
        data[sibling] = cachedAndroidProjectData(androidVariant())
      }
    gradle.failingProjectModels[broken to VariantDependenciesAdjacencyList::class.java] = RuntimeException("unexpected fetch throw")
    gradle.projectModels[sibling to VariantDependenciesAdjacencyList::class.java] = variantDependenciesAdjacencyList()
    val gradleBuild = gradleBuild(buildRootDir = File("/root"), projects = listOf(broken, sibling))

    PhasedSyncDependencyModelProvider(options, phasedCache).populateModels(gradle.controller(), mutableListOf(gradleBuild), NoOpConsumer)

    val failureState = gradle.sentValues.single() as GradleModelFetchFailureState
    assertThat(failureState.failureResult.targetPath).isEqualTo(broken.projectDirectory)
    assertThat(failureState.failureResult.failures.single().message).isEqualTo("unexpected fetch throw")
    assertThat(phasedCache.fetchedVariants[broken]).isNull()
    assertThat(phasedCache.exceptionsAndSyncIssues[broken]?.exceptions).isEmpty()
    assertThat(phasedCache.fetchedVariants[sibling]).hasSize(1)
  }

  @Test
  fun `PhasedSyncDependencyModelProvider streams null ModelResult failure in resilient mode without duplicating sync issues or aborting siblings`() {
    val options = syncOptions(statsDir = "", isResilientSyncEnabled = true)
    val broken = gradleProject(buildRootDir = File("/root"), projectPath = ":broken")
    val sibling = gradleProject(buildRootDir = File("/root"), projectPath = ":sibling")
    val androidTestArtifact =
      Mockito.mock(IdeAndroidArtifactCoreImpl::class.java).apply { whenever(name).thenReturn(IdeArtifactName.ANDROID_TEST) }
    val phasedCache =
      ModelProviderCachedData().apply {
        markAllProjectsSupportedByPhasedSync()
        versions[broken] = Mockito.mock(Versions::class.java)
        versions[sibling] = Mockito.mock(Versions::class.java)
        data[broken] = cachedAndroidProjectData(androidVariant(deviceTestArtifacts = listOf(androidTestArtifact)))
        data[sibling] = cachedAndroidProjectData(androidVariant())
      }
    gradle.projectModels[broken to VariantDependenciesAdjacencyList::class.java] = variantDependenciesAdjacencyList()
    gradle.projectModels[sibling to VariantDependenciesAdjacencyList::class.java] = variantDependenciesAdjacencyList()
    val gradleBuild = gradleBuild(buildRootDir = File("/root"), projects = listOf(broken, sibling))

    PhasedSyncDependencyModelProvider(options, phasedCache).populateModels(gradle.controller(), mutableListOf(gradleBuild), NoOpConsumer)

    val failureState = gradle.sentValues.single() as GradleModelFetchFailureState
    assertThat(failureState.failureResult.targetPath).isEqualTo(broken.projectDirectory)
    assertThat(failureState.failureResult.failures.single().message).isEqualTo("Missing Artifact dependencies for AndroidTest artifact.")
    assertThat(phasedCache.fetchedVariants[broken]).isNull()
    assertThat(phasedCache.exceptionsAndSyncIssues[broken]?.exceptions).isEmpty()
    assertThat(phasedCache.fetchedVariants[sibling]).hasSize(1)
  }

  @Test
  fun `PhasedSyncDependencyModelProvider preserves secondary ModelResult exceptions when streaming primary conversion failure`() {
    val options = syncOptions(statsDir = "", isResilientSyncEnabled = true)
    val broken = gradleProject(buildRootDir = File("/root"), projectPath = ":broken")
    val androidTestArtifact =
      Mockito.mock(IdeAndroidArtifactCoreImpl::class.java).apply { whenever(name).thenReturn(IdeArtifactName.ANDROID_TEST) }
    val danglingEdge =
      Mockito.mock(Edge::class.java).apply {
        whenever(from).thenReturn("missing:lib:1.0")
        whenever(to).thenReturn("missing:lib:1.0")
      }
    val phasedCache =
      ModelProviderCachedData().apply {
        markAllProjectsSupportedByPhasedSync()
        versions[broken] = Mockito.mock(Versions::class.java)
        data[broken] = cachedAndroidProjectData(androidVariant(deviceTestArtifacts = listOf(androidTestArtifact)))
      }
    gradle.projectModels[broken to VariantDependenciesAdjacencyList::class.java] =
      variantDependenciesAdjacencyList(compileEdges = listOf(danglingEdge))
    val gradleBuild = gradleBuild(buildRootDir = File("/root"), projects = listOf(broken))

    PhasedSyncDependencyModelProvider(options, phasedCache).populateModels(gradle.controller(), mutableListOf(gradleBuild), NoOpConsumer)

    val failureState = gradle.sentValues.single() as GradleModelFetchFailureState
    assertThat(failureState.failureResult.targetPath).isEqualTo(broken.projectDirectory)
    assertThat(failureState.failureResult.failures.single().message).isEqualTo("Missing Artifact dependencies for AndroidTest artifact.")
    assertThat(phasedCache.fetchedVariants[broken]).isNull()
    val recorded = phasedCache.exceptionsAndSyncIssues[broken]?.exceptions.orEmpty()
    assertThat(recorded).hasSize(1)
    assertThat(recorded.single()).isInstanceOf(NullPointerException::class.java)
  }

  @Test
  fun `PhasedSyncAdditionalModelProvider records ANDROID_FINISHED and clears cache when legacy providers are disabled`() {
    val statsDir = tempFolder.newFolder("stats_phased_only")
    val phasedOnlyCache =
      ModelProviderCachedData().apply {
        markAllProjectsSupportedByPhasedSync()
        versions[app] = Mockito.mock(Versions::class.java)
      }
    val gradleBuild = gradleBuild(buildRootDir = File("/root"), projects = listOf(app))

    PhasedSyncAdditionalModelProvider(syncOptions(statsDir = statsDir.absolutePath), phasedOnlyCache)
      .populateModels(gradle.controller(), listOf(gradleBuild), NoOpConsumer)

    assertThat(phasedOnlyCache.shouldRunLegacyModelProviders).isFalse()
    assertThat(statsDir.listFiles().orEmpty().filter { it.name.endsWith(MeasurementCheckpoint.ANDROID_FINISHED.name) }).hasSize(1)
    assertThat(phasedOnlyCache.modelCache).isEmpty()
  }

  @Test
  fun `composite single-variant sync runs through phased sync model providers`() {
    val options = syncOptions(statsDir = "")
    gradle.nullModels += setOf(Versions::class.java, LegacyV1AgpVersionModel::class.java, GradleProject::class.java)
    val builds =
      mutableListOf(
        gradleBuild(buildRootDir = File("/root"), projects = listOf(app)),
        gradleBuild(buildRootDir = File("/included"), projects = listOf(gradleProject(File("/included"), ":lib"))),
      )

    PhasedSyncProjectModelProvider(options, cachedModels).populateModels(gradle.controller(), builds, NoOpConsumer)
    PhasedSyncDependencyModelProvider(options, cachedModels).populateModels(gradle.controller(), builds, NoOpConsumer)
    PhasedSyncAdditionalModelProvider(options, cachedModels).populateModels(gradle.controller(), builds, NoOpConsumer)

    assertThat(cachedModels.shouldRunLegacyModelProviders).isFalse()
    assertThat(gradle.requests).isNotEmpty()
  }

  @Test
  fun `fetch results are cached and shared with findModel and getModel`() {
    val controller = gradle.controller().toCachingController(cachedModels, isResilientSyncEnabled = true)

    val first = controller.fetchRequiredModel(app, BasicAndroidProject::class.java)
    val second = controller.fetchOptionalModel(app, BasicAndroidProject::class.java)
    val third = controller.findModel(app, BasicAndroidProject::class.java)
    val fourth = controller.getModel(app, BasicAndroidProject::class.java)

    assertThat(first).isNotNull()
    assertThat(second).isSameAs(first)
    assertThat(third).isSameAs(first)
    assertThat(fourth).isSameAs(first)
    assertThat(gradle.requests).hasSize(1)
    assertThat(gradle.sentValues).isEmpty()
  }

  @Test
  fun `fetchOptionalModel suppresses UnknownModelException while fetchRequiredModel streams it once`() {
    gradle.nullModels += Versions::class.java
    gradle.projectFailures[app to Versions::class.java] =
      listOf(failure("Missing model", "${UnknownModelException::class.java.name}: No model of type Versions"))
    val controller = gradle.controller().toCachingController(cachedModels, isResilientSyncEnabled = true)

    assertThat(controller.fetchOptionalModel(app, Versions::class.java)).isNull()
    assertThat(gradle.sentValues).isEmpty()

    // A later required fetch for the same cached key still reports UnknownModelException, and only once.
    assertThat(controller.fetchRequiredModel(app, Versions::class.java)).isNull()
    assertThat(controller.fetchRequiredModel(app, Versions::class.java)).isNull()
    assertThat(gradle.requests).hasSize(1)
    assertThat(gradle.sentValues).hasSize(1)
  }

  @Test
  fun `fetchRequiredModel reports explicit failure when builder returns null without Gradle failure`() {
    gradle.nullModels += BasicAndroidProject::class.java
    val controller = gradle.controller().toCachingController(cachedModels, isResilientSyncEnabled = true)

    assertThat(controller.fetchRequiredModel(app, BasicAndroidProject::class.java)).isNull()
    assertThat(controller.fetchRequiredModel(app, BasicAndroidProject::class.java)).isNull()

    assertThat(gradle.requests).hasSize(1)
    assertThat(gradle.sentValues).hasSize(1)
    val state = gradle.sentValues.single() as GradleModelFetchFailureState
    assertThat(state.failureResult.failures.single().message)
      .contains("Missing required Gradle sync model '${BasicAndroidProject::class.java.name}' for project ':app'")
  }

  @Test
  fun `duplicate failures across different models on the same project are only streamed once`() {
    val configFailure = failure("Script error", "org.gradle.api.ProjectConfigurationException: Broken script")
    gradle.nullModels += listOf(Versions::class.java, KotlinGradleModel::class.java)
    gradle.projectFailures[app to Versions::class.java] = listOf(configFailure)
    gradle.projectFailures[app to KotlinGradleModel::class.java] = listOf(configFailure)
    val controller = gradle.controller().toCachingController(cachedModels, isResilientSyncEnabled = true)

    assertThat(controller.fetchOptionalModel(app, Versions::class.java)).isNull()
    assertThat(controller.fetchOptionalModel(app, KotlinGradleModel::class.java)).isNull()

    assertThat(gradle.requests).hasSize(2)
    assertThat(gradle.sentValues).hasSize(1)
  }

  @Test
  fun `SyncActionRunner forwards send calls to underlying controller`() {
    gradle.nullModels += BasicAndroidProject::class.java
    val controller = gradle.controller().toCachingController(cachedModels, isResilientSyncEnabled = true)
    val runner = SyncActionRunner.create(controller, SyncCounters(), parallelActionsSupported = true)

    val result =
      runner.runActions(
        listOf(
          ActionToRun(
            { innerController -> innerController.fetchRequiredModel(app, BasicAndroidProject::class.java) },
            fetchesV2Models = true,
          )
        )
      )

    assertThat(result).containsExactly(null)
    assertThat(gradle.sentValues).hasSize(1)
  }

  @Test
  fun `fetchRequiredModel uses findModel and throws when resilient sync is disabled`() {
    gradle.nullModels += BasicAndroidProject::class.java
    val controller = gradle.controller().toCachingController(cachedModels, isResilientSyncEnabled = false)

    assertFailsWith<IllegalStateException> { controller.fetchRequiredModel(app, BasicAndroidProject::class.java) }
    assertThat(gradle.sentValues).isEmpty()
  }

  interface UnknownParameter {
    var value: String
  }

  /** A fake of the Gradle side of [BuildController], which returns a new model instance for each model request. */
  private class FakeGradle {
    val requests = mutableListOf<Class<*>>()
    val nullModels = mutableSetOf<Class<*>>()
    val nullProjectModels = mutableSetOf<Pair<Any?, Class<*>>>()
    val failingModels = mutableSetOf<Class<*>>()
    val failingProjectModels = mutableMapOf<Pair<Any?, Class<*>>, Throwable>()
    val projectModels = mutableMapOf<Pair<Any?, Class<*>>, Any>()
    val projectFailures = mutableMapOf<Pair<Any?, Class<*>>, List<Failure>>()
    val sentValues = mutableListOf<Any>()

    fun controller(): BuildController =
      Mockito.mock(BuildController::class.java) { invocation ->
        when (invocation.method.name) {
          "findModel",
          "getModel" -> {
            val target = invocation.arguments[0]
            val modelType = invocation.arguments[1] as Class<*>
            requests += modelType
            if (modelType in failingModels) throw RuntimeException("Failed to fetch ${modelType.simpleName}")
            if (modelType in nullModels || (target to modelType) in nullProjectModels) null else Mockito.mock(modelType)
          }
          "fetch" -> {
            val target = invocation.arguments[0]
            val modelType = invocation.arguments[1] as Class<*>
            requests += modelType
            failingProjectModels[target to modelType]?.let { throw it }
            val model =
              if (modelType in nullModels || (target to modelType) in nullProjectModels) null
              else projectModels[target to modelType] ?: Mockito.mock(modelType)
            val failures = projectFailures[target to modelType].orEmpty()
            object : FetchModelResult<Any> {
              override fun getModel(): Any? = model

              override fun getFailures(): Collection<Failure> = failures
            }
          }
          "send" -> {
            sentValues += invocation.arguments[0]
            null
          }
          "run" -> (invocation.arguments[0] as Collection<*>).map { (it as BuildAction<*>).execute(controller()) }
          else -> null
        }
      }
  }

  private fun failure(message: String, description: String, causes: List<Failure> = emptyList()): Failure =
    object : Failure {
      override fun getMessage(): String = message

      override fun getDescription(): String = description

      override fun getOwnDescription(): String = description

      override fun getCauses(): List<Failure> = causes

      override fun getProblems() = emptyList<org.gradle.tooling.events.problems.Problem>()
    }

  private fun gradleProject(buildRootDir: File, projectPath: String): BasicGradleProject {
    val buildIdentifier = Mockito.mock(BuildIdentifier::class.java)
    whenever(buildIdentifier.rootDir).thenReturn(buildRootDir)
    val projectIdentifier = Mockito.mock(ProjectIdentifier::class.java)
    whenever(projectIdentifier.buildIdentifier).thenReturn(buildIdentifier)
    whenever(projectIdentifier.projectPath).thenReturn(projectPath)
    val emptyChildren = Mockito.mock(DomainObjectSet::class.java) as DomainObjectSet<BasicGradleProject>
    whenever(emptyChildren.iterator()).thenAnswer { emptyList<BasicGradleProject>().iterator() }
    val gradleProject = Mockito.mock(BasicGradleProject::class.java)
    whenever(gradleProject.projectIdentifier).thenReturn(projectIdentifier)
    whenever(gradleProject.path).thenReturn(projectPath)
    whenever(gradleProject.projectDirectory)
      .thenReturn(if (projectPath == ":") buildRootDir else File(buildRootDir, projectPath.removePrefix(":").replace(':', '/')))
    whenever(gradleProject.children).thenReturn(emptyChildren)
    return gradleProject
  }

  private fun cachedAndroidProjectData(variant: IdeVariantCoreImpl): CachedAndroidProjectData {
    val modelVersions = ModelVersions(AgpVersion.parse("9.0.0"), ModelVersion(Int.MIN_VALUE, Int.MIN_VALUE, "9.0.0"), null)
    val androidProject =
      Mockito.mock(IdeAndroidProjectImpl::class.java).apply {
        whenever(coreVariants).thenReturn(listOf(variant))
        whenever(projectType).thenReturn(IdeAndroidProjectType.PROJECT_TYPE_APP)
      }
    return CachedAndroidProjectData(
      selectedVariantName = "debug",
      modelVersions = modelVersions,
      ideAndroidProject = androidProject,
      shouldSkipRuntimeClassPathForLibraries = false,
      allOutgoingProjectDependencies = emptyList(),
    )
  }

  private fun androidVariant(deviceTestArtifacts: List<IdeAndroidArtifactCoreImpl> = emptyList()): IdeVariantCoreImpl {
    val mainArtifact = Mockito.mock(IdeAndroidArtifactCoreImpl::class.java, Mockito.RETURNS_SELF)
    return Mockito.mock(IdeVariantCoreImpl::class.java, Mockito.RETURNS_SELF).apply {
      whenever(name).thenReturn("debug")
      whenever(this.mainArtifact).thenReturn(mainArtifact)
      whenever(this.deviceTestArtifacts).thenReturn(deviceTestArtifacts)
    }
  }

  private fun variantDependenciesAdjacencyList(compileEdges: List<Edge> = emptyList()): VariantDependenciesAdjacencyList {
    val mainDeps =
      Mockito.mock(ArtifactDependenciesAdjacencyList::class.java).apply { whenever(compileDependencies).thenReturn(compileEdges) }
    return Mockito.mock(VariantDependenciesAdjacencyList::class.java).apply { whenever(mainArtifact).thenReturn(mainDeps) }
  }

  private fun gradleBuild(buildRootDir: File, projects: List<BasicGradleProject>): GradleBuild {
    val buildIdentifier = Mockito.mock(BuildIdentifier::class.java)
    whenever(buildIdentifier.rootDir).thenReturn(buildRootDir)
    val domainProjects =
      object : DomainObjectSet<BasicGradleProject>, MutableSet<BasicGradleProject> by LinkedHashSet(projects) {
        override fun getAll(): List<BasicGradleProject> = projects

        override fun getAt(index: Int): BasicGradleProject = projects[index]
      }
    val gradleBuild = Mockito.mock(GradleBuild::class.java)
    whenever(gradleBuild.buildIdentifier).thenReturn(buildIdentifier)
    whenever(gradleBuild.projects).thenReturn(domainProjects)
    whenever(gradleBuild.rootProject).thenReturn(projects.first())
    return gradleBuild
  }

  private fun syncOptions(statsDir: String, isResilientSyncEnabled: Boolean = false): SingleVariantSyncActionOptions =
    SingleVariantSyncActionOptions(
      flags =
        GradleSyncStudioFlags(
          modelConsumerVersion = ModelConsumerVersion(1, 0, "test"),
          studioLatestKnownAgpVersion = "9.0.0",
          studioFlagParallelSyncEnabled = true,
          studioFlagParallelSyncPrefetchVariantsEnabled = false,
          studioFlagUseV2BuilderModels = true,
          studioFlagDisableForcedUpgrades = false,
          studioFlagSyncStatsOutputDirectory = statsDir,
          studioHprofOutputDirectory = "",
          studioHeapAnalysisOutputDirectory = "",
          studioHeapAnalysisLightweightMode = false,
          studioFlagMultiVariantAdditionalArtifactSupport = false,
          studioFlagSkipRuntimeClasspathForLibraries = false,
          studioFlagBuildRuntimeClasspathForLibraryUnitTests = false,
          studioFlagBuildRuntimeClasspathForLibraryScreenshotTests = false,
          studioFlagSupportFutureAgpVersions = false,
          studioFlagFetchKotlinModelsInParallel = true,
          studioFlagUsedPhasedSyncVariantResolution = true,
          studioFlagPhasedSyncEnabled = true,
          studioResilientSyncIsEnabled = isResilientSyncEnabled,
        ),
      syncTestMode = SyncTestMode.PRODUCTION,
      selectedVariants = SelectedVariants(emptyMap()),
      switchVariantRequest = null,
      additionalClassifierArtifactsAction = AdditionalClassifierArtifactsActionOptions(emptyList()),
    )

  private object NoOpConsumer : GradleModelConsumer {
    override fun consumeBuildModel(buildModel: BuildModel, `object`: Any, clazz: Class<*>) = Unit

    override fun consumeProjectModel(projectModel: BasicGradleProject, `object`: Any, clazz: Class<*>) = Unit
  }
}
