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

import com.android.builder.model.v2.models.ProjectSyncIssues
import com.android.ide.gradle.model.artifacts.AdditionalClassifierArtifactsModel
import com.android.tools.idea.gradle.model.impl.IdeAndroidProjectImpl
import com.intellij.gradle.toolingExtension.GradleToolingExtensionProperties.isResilientModelFetchApiUsed
import com.intellij.gradle.toolingExtension.modelAction.GradleModelFetchPhase
import org.gradle.tooling.BuildAction
import org.gradle.tooling.BuildController
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.gradle.util.GradleVersion
import org.jetbrains.kotlin.idea.gradleTooling.KotlinGradleModel
import org.jetbrains.kotlin.idea.gradleTooling.model.kapt.KaptGradleModel
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider

class PhasedSyncAdditionalModelProvider(val syncOptions: SyncActionOptions, val cachedModels: ModelProviderCachedData) :
  ProjectImportModelProvider {
  override fun getPhase() = GradleModelFetchPhase.ADDITIONAL_MODEL_PHASE

  override fun populateModels(
    controller: BuildController,
    buildModels: Collection<GradleBuild>,
    modelConsumer: ProjectImportModelProvider.GradleModelConsumer,
  ) {
    if (cachedModels.shouldRunLegacyModelProviders || cachedModels.hasSyncError() || buildModels.isEmpty()) {
      return
    }
    // Cache the requested models so that the model providers running after this one don't need to request them again.
    @Suppress("NAME_SHADOWING") val controller = controller.toCachingController(cachedModels)
    val actions = buildModels.flatMap { buildModel ->
      buildModel.projects.mapNotNull { gradleProject ->
        val data = cachedModels.data[gradleProject] ?: return@mapNotNull null
        BuildAction { innerController ->
          val selectedVariant =
            when (syncOptions) {
              is SingleVariantSyncActionOptions ->
                cachedModels.fetchedVariants[gradleProject]?.find { it.name == data.selectedVariantName }
                  ?: data.ideAndroidProject.coreVariants.find { it.name == data.selectedVariantName }
              // Without a selected variant, the Kotlin model is requested for all variants.
              is AllVariantsSyncActionOptions -> null
            }
          val kotlinModel = innerController.fetchKotlinGradleModel(gradleProject, selectedVariant)
          val additionalArtifactsResult =
            innerController.fetchAdditionalClassifierArtifactsModelForPhasedSync(gradleProject, syncOptions, cachedModels)
          Triple(gradleProject, kotlinModel, additionalArtifactsResult)
        }
      }
    }

    controller.run(actions).filterNotNull().forEach { (gradleProject, kotlinModel, additionalArtifactsResult) ->
      kotlinModel?.let { modelConsumer.consumeProjectModel(gradleProject, it, KotlinGradleModel::class.java) }
      additionalArtifactsResult
        ?.onSuccess { additionalArtifacts ->
          additionalArtifacts?.let {
            modelConsumer.consumeProjectModel(gradleProject, it, AdditionalClassifierArtifactsModel::class.java)
          }
        }
        ?.onFailure { exception ->
          val current = cachedModels.exceptionsAndSyncIssues[gradleProject]
          cachedModels.exceptionsAndSyncIssues[gradleProject] =
            IdeAndroidSyncIssuesAndExceptions(
              syncIssues = current?.syncIssues.orEmpty(),
              exceptions = current?.exceptions.orEmpty() + exception,
            )
        }
      createIdeAndroidModels(cachedModels, gradleProject)?.let {
        modelConsumer.consumeProjectModel(gradleProject, it, IdeAndroidModels::class.java)
      }
    }

    val gradleVersion = controller.fetchGradleVersion(buildModels)
    val isParallelModelFetchSupported = gradleVersion != null && GradleVersion.version(gradleVersion) >= GradleVersion.version("7.4.2")
    val hasAndroidModules = buildModels.any { it.projects.any { p -> cachedModels.versions[p] != null } }
    modelConsumer.consumeBuildModel(
      buildModels.first(),
      IdeSyncExecutionReport(
        parallelFetchForV2ModelsEnabled =
          syncOptions.flags.studioFlagParallelSyncEnabled && isParallelModelFetchSupported && hasAndroidModules
      ),
      IdeSyncExecutionReport::class.java,
    )

    // Now, for Java modules, as a fallback we request the Kotlin, KAPT models.
    controller
      .run(
        buildModels.flatMap { buildModel ->
          buildModel.projects.mapNotNull { gradleProject ->
            if (cachedModels.versions[gradleProject] == null) {
              BuildAction { innerController ->
                // Kotlin and Kapt models are optional on non-Android modules.
                val kotlinModel = innerController.fetchOptionalModel(gradleProject, KotlinGradleModel::class.java)
                val kaptModel = innerController.fetchOptionalModel(gradleProject, KaptGradleModel::class.java)
                gradleProject to
                  listOf(
                    kotlinModel to KotlinGradleModel::class.java,
                    kaptModel to KaptGradleModel::class.java,
                  )
              }
            } else null
          }
        }
      )
      .filterNotNull()
      .forEach { (gradleProject, models) ->
        models.forEach { (model, modelClass) ->
          @Suppress("UNCHECKED_CAST") model?.let { modelConsumer.consumeProjectModel(gradleProject, it, modelClass as Class<Any>) }
        }
      }

    // Finally, fetch Ide Sync Issues
    controller
      .run(
        buildModels.flatMap { buildModel ->
          buildModel.projects
            .filter { gradleProject -> cachedModels.versions[gradleProject] != null }
            .map { gradleProject ->
              BuildAction { innerController ->
                // ProjectSyncIssues is an optional diagnostic model.
                val syncIssues =
                  innerController.fetchOptionalModel(gradleProject, ProjectSyncIssues::class.java)?.syncIssues?.toV2SyncIssueData()
                    ?: listOf()
                val cachedIssues = cachedModels.exceptionsAndSyncIssues[gradleProject]
                val result =
                  IdeAndroidSyncIssuesAndExceptions(
                    syncIssues = syncIssues + cachedIssues?.syncIssues.orEmpty(),
                    exceptions = cachedIssues?.exceptions.orEmpty(),
                  )
                gradleProject to result
              }
            }
        }
      )
      .filterNotNull()
      .forEach { (gradleProject, syncIssues) ->
        if (syncIssues.syncIssues.isNotEmpty() || syncIssues.exceptions.isNotEmpty()) {
          modelConsumer.consumeProjectModel(gradleProject, syncIssues, IdeAndroidSyncIssuesAndExceptions::class.java)
        }
      }

    // We could have issues collected from KMP or root projects too.
    cachedModels.exceptionsAndSyncIssues.forEach { (gradleProject, cachedIssues) ->
      if (cachedModels.versions[gradleProject] == null && (cachedIssues.syncIssues.isNotEmpty() || cachedIssues.exceptions.isNotEmpty())) {
        modelConsumer.consumeProjectModel(gradleProject, cachedIssues, IdeAndroidSyncIssuesAndExceptions::class.java)
      }
    }

    recordCheckpointData(MeasurementCheckpoint.ANDROID_FINISHED, syncOptions)
    buildModels.forEach { model ->
      if (syncOptions.flags.studioDebugMode) {
        populateDebugInfo(model, modelConsumer, this.javaClass)
      }
    }
    cachedModels.clear()
  }
}

private fun createIdeAndroidModels(cachedModels: ModelProviderCachedData, gradleProject: BasicGradleProject): IdeAndroidModels? {
  val data = cachedModels.data[gradleProject] ?: return null
  // Variant selection already ran (and failed sync if missing) in PhasedSyncProjectModelProvider.
  // `fetchedVariants` holds `VariantDependencies` results from PhasedSyncDependencyModelProvider: when resilient sync is off it must exist,
  // whereas in resilient sync dependency resolution may have streamed a failure (as part of fetchRequiredModel), so we skip
  // creating IdeAndroidModels here.
  val fetchedVariants =
    cachedModels.fetchedVariants[gradleProject]
      ?: if (isResilientModelFetchApiUsed()) {
        return null
      } else {
        error("No fetched variants found for ${gradleProject.path}")
      }
  // In AllVariantsSyncActionOptions resilient mode, another variant may succeed while selectedVariantName fails;
  // omit IdeAndroidModels rather than letting GradleAndroidModelData.selectedVariantCore throw NoSuchElementException.
  if (isResilientModelFetchApiUsed() && fetchedVariants.none { it.name == data.selectedVariantName }) {
    return null
  }
  return IdeAndroidModels(
    data.ideAndroidProject as IdeAndroidProjectImpl,
    fetchedVariants,
    data.selectedVariantName,
    selectedAbiName = null,
    v2NativeModule = null,
    kaptGradleModel = cachedModels.kaptGradleModel[gradleProject],
  )
}
