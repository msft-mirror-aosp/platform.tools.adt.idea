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
@file:JvmName("ResilientModelFetchers")

package com.android.tools.idea.gradle.project.sync

import com.intellij.gradle.toolingExtension.impl.modelAction.GradleModelFetchFailure
import com.intellij.gradle.toolingExtension.impl.modelAction.GradleModelFetchFailureResult
import com.intellij.gradle.toolingExtension.impl.modelAction.GradleModelFetchFailureState
import java.io.File
import org.gradle.api.Action
import org.gradle.tooling.BuildAction
import org.gradle.tooling.BuildController
import org.gradle.tooling.Failure
import org.gradle.tooling.FetchModelResult
import org.gradle.tooling.UnknownModelException
import org.gradle.tooling.model.GradleProject
import org.gradle.tooling.model.Model
import org.gradle.tooling.model.ProjectModel
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild

// We extend BuildController directly instead of using IJ's GradleModelController because
// GradleModelController is @NonExtendable and doesn't support custom multi-model parallel
// BuildActions, ResilientSyncBuildController, or SyncActionRunner.

/**
 * Implemented by our [BuildController] wrappers so low-level fetch helpers know whether
 * `SyncActionOptions.flags.studioResilientSyncIsEnabled` is enabled.
 */
internal interface ResilientSyncBuildController : BuildController {
  val isResilientSyncEnabled: Boolean
}

internal fun BuildController.isResilientSyncEnabled(): Boolean = (this as? ResilientSyncBuildController)?.isResilientSyncEnabled == true

/**
 * Wraps this [BuildController] to expose [isResilientSyncEnabled] (including across nested [BuildController.run] actions) and deduplicate
 * streamed [GradleModelFetchFailureState] failures across sync phases via [ModelProviderCachedData.reportedFailures].
 */
internal fun BuildController.toResilientSyncController(
  cachedData: ModelProviderCachedData,
  isResilientSyncEnabled: Boolean = false,
): BuildController =
  // If the action's controller is already a resilient controller then avoid double wrapping another time and keep the same controller.
  if (this is ResilientSyncBuildControllerImpl && this.cachedData === cachedData && this.isResilientSyncEnabled == isResilientSyncEnabled) {
    this
  } else {
    ResilientSyncBuildControllerImpl(this, cachedData, isResilientSyncEnabled)
  }

private class ResilientSyncBuildControllerImpl(
  private val delegate: BuildController,
  val cachedData: ModelProviderCachedData,
  override val isResilientSyncEnabled: Boolean,
) : BuildController by delegate, ResilientSyncBuildController {

  override fun send(value: Any) {
    check(isResilientSyncEnabled) { "BuildController.send is only expected during resilient model fetch" }
    check(value is GradleModelFetchFailureState) { "Unexpected streamed value: ${value::class.java.name}" }
    // Only send each unique failure per target once across all sync phases.
    val targetPath = value.failureResult.targetPath
    val newFailures =
      value.failureResult.failures.filter { failure ->
        cachedData.reportedFailures.add(ReportedModelFetchFailureKey(targetPath, failure))
      }
    if (newFailures.isEmpty()) return
    if (newFailures.size == value.failureResult.failures.size) {
      delegate.send(value)
    } else {
      delegate.send(GradleModelFetchFailureState(GradleModelFetchFailureResult(targetPath, newFailures)))
    }
  }

  /** Nested build actions receive their own [BuildController], which needs to be wrapped as well. */
  @Suppress("UnstableApiUsage")
  override fun <T> run(actions: Collection<BuildAction<out T>>?): List<T> {
    if (actions == null) return delegate.run(null)
    return delegate.run(
      actions.map { action ->
        BuildAction { controller -> action.execute(controller.toResilientSyncController(cachedData, isResilientSyncEnabled)) }
      }
    )
  }
}

// Gradle uses either the public or provider-internal UnknownModelException depending on code path.
private val UNKNOWN_MODEL_EXCEPTION_CLASS_NAMES =
  listOf(
    UnknownModelException::class.java.name,
    "org.gradle.tooling.provider.model.UnknownModelException",
  )

/**
 * Streams a per-project failure detected on the Android model-provider side (such as `AndroidSyncException` for `NO_VARIANTS_FOUND` or a
 * failed dependency-model conversion) to the IDE in resilient sync without aborting sibling projects.
 *
 * Unlike real Gradle model-fetch failures (which arrive as `org.gradle.tooling.Failure` and use `GradleModelFetchFailure(Failure)`), Gradle
 * itself succeeded here so we construct the `GradleModelFetchFailure` directly from the [Throwable]. `causes` is left empty while
 * `stackTraceToString()` preserves the full trace (including any cause chain) in `description`.
 */
fun BuildController.reportResilientFailure(target: Model?, error: Throwable) {
  check(isResilientSyncEnabled()) { "Resilient failure reporting is only supported in resilient sync" }
  val failure =
    GradleModelFetchFailure(
      message = error.message,
      description = error.stackTraceToString(),
      causes = emptyList(),
    )
  send(GradleModelFetchFailureState(GradleModelFetchFailureResult(target.resolveTargetPath(), listOf(failure))))
}

/**
 * Fetches a model that must exist for [target] (e.g. built-in Gradle models, models registered on all projects by
 * `AndroidStudioToolingPlugin`, or AGP V2 models once `Versions` confirms AGP V2).
 *
 * In resilient mode, never suppresses [UnknownModelException], always streams a Build Issue failure if the model is missing, and returns
 * `null` so healthy sibling projects can still sync.
 */
fun <M : Any> BuildController.fetchRequiredModel(target: Model?, modelType: Class<M>): M? =
  doFetchModel(
    target = target,
    modelType = modelType,
    parameter = null,
    optionalModel = false,
  )

/** Fetches a required parameterized model for [target]. */
fun <M : Any, P : Any> BuildController.fetchRequiredModel(
  target: Model?,
  modelType: Class<M>,
  parameterType: Class<P>,
  parameterInitializer: Action<in P>,
): M? =
  doFetchModel(
    target = target,
    modelType = modelType,
    parameter = ModelParameterSpec(parameterType, parameterInitializer),
    optionalModel = false,
  )

/**
 * Fetches an optional model for [target] where `null` or [UnknownModelException] is normal (e.g. `Versions` probes, `KotlinGradleModel`,
 * `KaptGradleModel`, `NativeModule` probes, `ProjectSyncIssues`). Real configuration/builder errors are still streamed to the IDE.
 */
fun <M : Any> BuildController.fetchOptionalModel(target: Model?, modelType: Class<M>): M? =
  doFetchModel(
    target = target,
    modelType = modelType,
    parameter = null,
    optionalModel = true,
  )

/** Fetches an optional parameterized model for [target]. */
fun <M : Any, P : Any> BuildController.fetchOptionalModel(
  target: Model?,
  modelType: Class<M>,
  parameterType: Class<P>,
  parameterInitializer: Action<in P>,
): M? =
  doFetchModel(
    target = target,
    modelType = modelType,
    parameter = ModelParameterSpec(parameterType, parameterInitializer),
    optionalModel = true,
  )

private data class ModelParameterSpec<P : Any>(
  val parameterType: Class<P>,
  val parameterInitializer: Action<in P>,
)

private fun <M : Any> BuildController.doFetchModel(
  target: Model?,
  modelType: Class<M>,
  parameter: ModelParameterSpec<*>?,
  optionalModel: Boolean,
): M? {
  // When resilient sync is off, preserve existing findModel behavior.
  if (!isResilientSyncEnabled()) {
    val model = invokeFindModel(target, modelType, parameter)
    check(model != null || optionalModel) {
      "Missing required Gradle sync model '${modelType.name}' for ${describeTarget(target)}"
    }
    return model
  }

  val result = invokeFetch(target, modelType, parameter)
  reportFetchFailuresIfNeeded(target, modelType, result, optionalModel)
  return result.model
}

private fun <M : Any, P : Any> BuildController.invokeFindModelWithParam(
  target: Model?,
  modelType: Class<M>,
  parameter: ModelParameterSpec<P>,
): M? = findModel(target, modelType, parameter.parameterType, parameter.parameterInitializer)

private fun <M : Any> BuildController.invokeFindModel(
  target: Model?,
  modelType: Class<M>,
  parameter: ModelParameterSpec<*>?,
): M? =
  if (parameter == null) {
    findModel(target, modelType)
  } else {
    invokeFindModelWithParam(target, modelType, parameter)
  }

@Suppress("UnstableApiUsage")
private fun <M : Any, P : Any> BuildController.invokeFetchWithParam(
  target: Model?,
  modelType: Class<M>,
  parameter: ModelParameterSpec<P>,
): FetchModelResult<M> = fetch(target, modelType, parameter.parameterType, parameter.parameterInitializer)

@Suppress("UnstableApiUsage")
private fun <M : Any> BuildController.invokeFetch(
  target: Model?,
  modelType: Class<M>,
  parameter: ModelParameterSpec<*>?,
): FetchModelResult<M> =
  if (parameter == null) {
    fetch(target, modelType)
  } else {
    invokeFetchWithParam(target, modelType, parameter)
  }

@Suppress("UnstableApiUsage")
private fun BuildController.reportFetchFailuresIfNeeded(
  target: Model?,
  modelType: Class<*>,
  result: FetchModelResult<*>,
  optionalModel: Boolean,
) {
  // Unlike findModel(), Gradle's fetch() has no separate "find" lookup and reports an unregistered
  // model as a Failure wrapping UnknownModelException. Filter those out for optional models (such as
  // Versions on pure-Java modules or KaptGradleModel when kapt isn't applied) so we don't report
  // false Build Issues while still streaming real configuration/builder failures.
  val failuresToReport =
    if (optionalModel) {
      result.failures.filterNot { it.isUnknownModelFailure() }
    } else {
      result.failures.toList()
    }

  if (failuresToReport.isNotEmpty()) {
    val failureResult =
      GradleModelFetchFailureResult(
        target.resolveTargetPath(),
        failuresToReport.map { GradleModelFetchFailure(it) },
      )
    // send() is what is being used upstream as well to stream failure results from fetch requests.
    send(GradleModelFetchFailureState(failureResult))
    return
  }

  // If a required model builder returned null without throwing, report an explicit failure so we
  // never skip a required model silently.
  if (!optionalModel && result.model == null) {
    val message = missingRequiredModelMessage(modelType, target)
    val syntheticFailure =
      GradleModelFetchFailure(
        message = message,
        description = "${IllegalStateException::class.java.name}: $message",
        causes = emptyList(),
      )
    val failureResult = GradleModelFetchFailureResult(target.resolveTargetPath(), listOf(syntheticFailure))
    send(GradleModelFetchFailureState(failureResult))
  }
}

internal fun Failure.isUnknownModelFailure(): Boolean {
  val desc = description
  if (
    desc != null &&
      UNKNOWN_MODEL_EXCEPTION_CLASS_NAMES.any { className ->
        desc == className || desc.startsWith("$className:") || desc.startsWith("$className\n") || desc.startsWith("$className\r")
      }
  ) {
    return true
  }
  return causes.isNotEmpty() && causes.all { it.isUnknownModelFailure() }
}

private fun Model?.resolveTargetPath(): File? =
  when (this) {
    is BasicGradleProject -> projectDirectory
    is GradleProject -> projectDirectory
    is GradleBuild -> buildIdentifier.rootDir
    else -> null
  }

private fun missingRequiredModelMessage(modelType: Class<*>, target: Model?): String =
  "Missing required Gradle sync model '${modelType.name}' for ${describeTarget(target)}"

private fun describeTarget(target: Model?): String =
  when (target) {
    null -> "root build"
    is ProjectModel -> {
      val path = target.projectIdentifier?.projectPath
      if (path != null) "project '$path'" else target.toString()
    }
    is GradleBuild -> {
      val rootDir = target.buildIdentifier?.rootDir
      if (rootDir != null) "build '$rootDir'" else target.toString()
    }
    else -> target.toString()
  }
