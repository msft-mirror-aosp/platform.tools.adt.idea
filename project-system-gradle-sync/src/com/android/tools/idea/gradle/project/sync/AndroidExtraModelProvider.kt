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

import com.android.ide.gradle.model.GradlePluginModel
import com.android.ide.gradle.model.dependencies.DeclaredDependencies
import com.android.tools.idea.gradle.model.IdeDebugInfo
import com.android.tools.idea.gradle.model.impl.IdeBuildImpl
import com.android.tools.idea.gradle.model.impl.IdeCompositeBuildMapImpl
import com.android.tools.idea.gradle.model.impl.IdeDebugInfoImpl
import java.io.File
import java.net.URLClassLoader
import java.time.Instant
import org.gradle.tooling.BuildAction
import org.gradle.tooling.BuildController
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider.GradleModelConsumer

/**
 * An entry point for Android Gradle sync.
 *
 * This is a serializable class instantiated by `AndroidGradleProjectResolver` in the IDE process, which is later deserialized in the Gradle
 * process and its [populateModels] method is invoked by the framework in order to fetch any required models.
 *
 * To avoid interference with Java serialization this class redirects calls to its methods to a non-serializable
 * [AndroidExtraModelProviderImpl], which is instantiated on demand and the reference is stored in a Java-serialization-transitive property.
 */
class AndroidExtraModelProvider(private val syncOptions: SyncActionOptions, private val cachedModels: ModelProviderCachedData) :
  ProjectImportModelProvider {

  @Transient private var _impl: AndroidExtraModelProviderImpl? = null

  private val impl: AndroidExtraModelProviderImpl
    get() = _impl ?: AndroidExtraModelProviderImpl(syncOptions).also { _impl = it }

  override fun populateModels(controller: BuildController, buildModels: Collection<GradleBuild>, modelConsumer: GradleModelConsumer) {
    if (!cachedModels.shouldRunLegacyModelProviders || cachedModels.hasSyncError() || buildModels.isEmpty()) {
      return
    }
    // Serve the models already fetched by the phased sync model providers from the cache instead of requesting them again.
    @Suppress("NAME_SHADOWING")
    val controller = controller.toCachingController(cachedModels, syncOptions.flags.studioResilientSyncIsEnabled)
    for (buildModel in buildModels) {
      impl.populateProjectModels(controller, buildModel.projects, modelConsumer)
    }
    // `buildModels` already contains the exact builds for this sync pass (on Gradle < 8.0, `buildSrc` is synced in a separate
    // GradleBuildSrcProjectsResolver invocation). Pass them together directly rather than re-discovering nested builds from the root build,
    // which misses `buildSrc` in resilient sync when the root build fails configuration and BuildEnvironment returns null.
    impl.populateBuildModels(controller, buildModels, modelConsumer)
    cachedModels.clear()
  }
}

/**
 * The actual implementation of [AndroidExtraModelProvider], which does not require its properties to be [Transient] and allows initializers
 * (without having these values serialized).
 */
private class AndroidExtraModelProviderImpl(private val syncOptions: SyncActionOptions) {

  private val syncCounters = SyncCounters()

  fun populateBuildModels(controller: BuildController, buildModels: Collection<GradleBuild>, consumer: GradleModelConsumer) {
    if (!syncOptions.flags.studioFlagPhasedSyncEnabled) {
      recordCheckpointData(MeasurementCheckpoint.ANDROID_STARTED, syncOptions)
    }
    // Resolve all builds together so cross `includeBuild` dependencies can be wired across the composite build.
    val buildMap = syncCounters.buildInfoPhase { buildCompositeBuildMap(controller, buildModels) }
    AndroidExtraModelProviderWorker(
        controller,
        syncCounters,
        syncOptions,
        BuildInfo(
          buildModels.toList(),
          buildMap,
          ModelConverter.populateModuleBuildDirs(controller),
        ),
        consumer,
      )
      .populateBuildModels()
    // When legacy model providers run, this provider runs last (after all phased sync model providers), so ANDROID_FINISHED is recorded
    // here instead of in PhasedSyncAdditionalModelProvider.
    recordCheckpointData(MeasurementCheckpoint.ANDROID_FINISHED, syncOptions, syncCounters)
    if (syncOptions.flags.studioDebugMode) {
      populateDebugInfo(buildModels.first(), consumer, this.javaClass)
    }
  }

  fun populateProjectModels(controller: BuildController, projectModels: Set<BasicGradleProject>, modelConsumer: GradleModelConsumer) {
    // Studio tooling models are registered for all Gradle projects by AndroidStudioToolingPlugin.
    val modelsToFetch = listOf(GradlePluginModel::class.java, DeclaredDependencies::class.java)
    controller
      .run(
        projectModels.map { projectModel ->
          BuildAction { innerController ->
            modelsToFetch.mapNotNull { fetchedClass ->
              innerController.fetchRequiredModel(projectModel, fetchedClass)?.let { fetchedModel ->
                // We have to consume models in a single threaded context (i.e. outside the build action), so need to juggle this data
                // around.
                Triple(projectModel, fetchedModel, fetchedClass)
              }
            }
          }
        }
      )
      .flatten()
      .forEach { (projectModel, fetchedModel, fetchedClass) -> modelConsumer.consumeProjectModel(projectModel, fetchedModel, fetchedClass) }
  }
}

fun recordCheckpointData(
  checkpoint: MeasurementCheckpoint,
  syncOptions: SyncActionOptions,
  syncCounters: SyncCounters? = null,
) {
  if (syncOptions.flags.studioFlagSyncStatsOutputDirectory.isNotEmpty()) {
    writeCheckpointTimestamp(syncOptions.flags.studioFlagSyncStatsOutputDirectory, checkpoint)
    if (checkpoint == MeasurementCheckpoint.ANDROID_FINISHED && syncCounters != null) {
      writeStatsToFile(syncOptions.flags.studioFlagSyncStatsOutputDirectory, syncCounters)
    }
  }
  if (syncOptions.flags.studioHprofOutputDirectory.isNotEmpty()) {
    captureSnapshot(syncOptions.flags.studioHprofOutputDirectory, checkpoint)
  }
  if (syncOptions.flags.studioHeapAnalysisOutputDirectory.isNotEmpty()) {
    if (syncOptions.flags.studioHeapAnalysisLightweightMode) {
      captureHeapHistogramOfCurrentProcess(syncOptions.flags.studioHeapAnalysisOutputDirectory, checkpoint)
    } else {
      analyzeCurrentProcessHeap(syncOptions.flags.studioHeapAnalysisOutputDirectory, checkpoint)
    }
  }
}

fun populateDebugInfo(buildModel: GradleBuild, consumer: GradleModelConsumer, javaClass: Class<*>) {
  val classLoader = javaClass.classLoader
  if (classLoader is URLClassLoader) {
    val classpath = classLoader.urLs.joinToString { url -> url.toURI()?.let { File(it).absolutePath }.orEmpty() }
    val debugInfo = IdeDebugInfoImpl(mapOf(javaClass.simpleName to classpath))
    consumer.consumeBuildModel(buildModel, debugInfo, IdeDebugInfo::class.java)
  }
}

internal fun buildCompositeBuildMap(
  controller: BuildController,
  buildModels: Collection<GradleBuild>,
): IdeCompositeBuildMapImpl {
  val rootBuild = buildModels.first()
  val gradleSupportsDirectTaskInvocationInComposites = checkGradleVersionIsAtLeast(controller, buildModels, GradleVersion.version("6.8"))
  return IdeCompositeBuildMapImpl(
    builds =
      (listOf(IdeBuildImpl(":", rootBuild.buildIdentifier.rootDir)) +
          buildBuildPathMap(controller, buildModels).entries.map { (buildPath, buildId) -> IdeBuildImpl(buildPath, buildId.asFile) })
        .distinct(),
    gradleSupportsDirectTaskInvocation = gradleSupportsDirectTaskInvocationInComposites,
  )
}

private fun checkGradleVersionIsAtLeast(
  controller: BuildController,
  buildModels: Collection<GradleBuild>,
  version: GradleVersion,
): Boolean {
  val gradleVersion = controller.fetchGradleVersion(buildModels) ?: return false
  return GradleVersion.version(gradleVersion) >= version
}

private fun writeStatsToFile(directory: String, syncCounters: SyncCounters) {
  File(directory).resolve("${Instant.now().toEpochMilli()}_sync_stats").writeText(syncCounters.toString())
  println(syncCounters)
}

private fun writeCheckpointTimestamp(directory: String, checkpoint: MeasurementCheckpoint) {
  val now = Instant.now()
  File(directory).resolve("${now.toEpochMilli()}_${checkpoint.name}").writeText(now.toString())
}
