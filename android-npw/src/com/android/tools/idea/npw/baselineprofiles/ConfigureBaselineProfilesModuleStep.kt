/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.idea.npw.baselineprofiles

import com.android.AndroidProjectTypes
import com.android.ide.common.gradle.Version
import com.android.sdklib.SdkVersionInfo
import com.android.tools.adtui.device.FormFactor
import com.android.tools.adtui.validation.Validator
import com.android.tools.adtui.validation.createValidator
import com.android.tools.idea.concurrency.createCoroutineScope
import com.android.tools.idea.gradle.model.IdeArtifactLibrary
import com.android.tools.idea.gradle.project.model.GradleAndroidDependencyModel
import com.android.tools.idea.gradle.project.model.GradleAndroidModel
import com.android.tools.idea.gradle.util.BaselineProfileUtil.BP_PLUGIN_MIN_SUPPORTED
import com.android.tools.idea.model.AndroidManifestIndex
import com.android.tools.idea.model.AndroidModel
import com.android.tools.idea.model.UsedFeatureRawText
import com.android.tools.idea.npw.contextLabel
import com.android.tools.idea.npw.model.NewProjectModel.Companion.getSuggestedProjectPackage
import com.android.tools.idea.npw.module.AndroidApiLevelComboBox
import com.android.tools.idea.npw.module.ConfigureModuleStep
import com.android.tools.idea.npw.module.generateBuildConfigurationLanguageRow
import com.android.tools.idea.npw.template.components.ModuleComboProvider
import com.android.tools.idea.npw.validator.ModuleSelectedValidator
import com.android.tools.idea.observable.ui.SelectedItemProperty
import com.android.tools.idea.observable.ui.SelectedProperty
import com.android.tools.idea.project.AndroidProjectInfo
import com.android.tools.idea.projectsystem.getSyncManager
import com.android.tools.idea.util.androidFacet
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import java.awt.event.ItemEvent
import javax.swing.JComboBox
import javax.swing.JPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.android.util.AndroidBundle
import org.jetbrains.annotations.VisibleForTesting

private val USES_FEATURE_OTHER_FORM_FACTORS =
  setOf("android.hardware.type.automotive", "android.hardware.type.watch", "android.software.leanback")

private val ANDROIDX_BENCHMARK_MIN_LIBRARY_VERSION = Version.parse("1.2.0")
private const val ANDROIDX_BENCHMARK_LIBRARY_GROUP = "androidx.benchmark"

class ConfigureBaselineProfilesModuleStep(model: NewBaselineProfilesModuleModel, disposable: Disposable? = null) :
  ConfigureModuleStep<NewBaselineProfilesModuleModel>(
    model = model,
    formFactor = FormFactor.MOBILE,
    minSdkLevel = SdkVersionInfo.LOWEST_PROFILE_GUIDED_OPTIMIZATIONS_SDK_VERSION,
    basePackage = getSuggestedProjectPackage(),
    title = AndroidBundle.message("android.wizard.module.new.baselineprofiles.module.app"),
    parentDisposable = disposable,
  ) {

  @VisibleForTesting val targetModuleCombo: JComboBox<Module> = ModuleComboProvider().createComponent()

  @VisibleForTesting @Suppress("DialogTitleCapitalization") val useGmdCheck = JBCheckBox("Use Gradle Managed Device", model.useGmd.get())

  private val scopeDisposable: Disposable =
    Disposer.newDisposable("ConfigureBaselineProfilesModuleStep").also { child ->
      if (disposable != null && !Disposer.tryRegister(disposable, child)) {
        Disposer.dispose(child)
      }
    }

  @VisibleForTesting lateinit var bindTargetModuleJob: Job

  init {
    bindTargetModule()
    validateAgpVersion()
    validateTargetModule()
    validatePackageName()
    validateAndroidXBenchmarkDependencyVersion()

    bindings.bind(model.useGmd, SelectedProperty(useGmdCheck))
  }

  private fun bindTargetModule() {
    val targetModuleValidator = ModuleSelectedValidator()
    validatorPanel.registerValidator(model.targetModule, createValidator { value -> targetModuleValidator.validate(value) })
    useGmdCheck.isEnabled = false

    bindTargetModuleJob =
      scopeDisposable.createCoroutineScope(Dispatchers.Default).launch {
        if (model.project.isDisposed) {
          return@launch
        }

        // Map each module with the parsed manifests. This allows to check later
        // what uses-feature tags are defined in the manifest and whether a module is for tv,
        // automotive and/or wear. We only enable GMD for smartphones.
        val appModules =
          smartReadAction(model.project) {
            if (model.project.isDisposed) {
              return@smartReadAction emptyMap()
            }
            AndroidProjectInfo.getInstance(model.project)
              .getAllModulesOfProjectType(AndroidProjectTypes.PROJECT_TYPE_APP)
              .mapNotNull { module ->
                ProgressManager.checkCanceled()
                val facet = module.androidFacet ?: return@mapNotNull null
                module to AndroidManifestIndex.getDataForMergedManifestContributors(facet).toList().flatMap { it.usedFeatures }
              }
              .toMap()
          }

        // Switch back to the EDT to update Swing widgets and observable bindings from the
        // precomputed map above (UI/observable-only: no project model, VFS, index, or PSI
        // access). Dispatchers.EDT defaults to ModalityState.nonModal(), which would defer
        // this block until the modal New Module Wizard dialog closes; adding
        // ModalityState.any().asContextElement() allows this UI update to run while the
        // wizard dialog is open (matching ConfigureModuleStep, since bindTargetModule()
        // starts during step construction before the panel is attached to a showing window).
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          if (
            !isActive ||
              Disposer.isDisposed(this@ConfigureBaselineProfilesModuleStep) ||
              Disposer.isDisposed(scopeDisposable) ||
              model.project.isDisposed
          ) {
            return@withContext
          }

          val validAppModules = appModules.filterKeys { !it.isDisposed }
          validAppModules.keys.forEach { targetModuleCombo.addItem(it) }

          if (model.targetModule.valueOrNull?.let { it.isDisposed || it !in validAppModules } == true) {
            model.targetModule.clear()
          }

          if (!model.targetModule.isPresent.get()) {
            // Tries to select the first non automotive, tv, wear project; falls back to the first module.
            val defaultModule =
              validAppModules.entries.firstOrNull { !it.value.usesFeatureAutomotiveOrWearOrTv() }?.key ?: validAppModules.keys.firstOrNull()
            defaultModule?.let { model.targetModule.value = it }
            useGmdCheck.isSelected = false
          }

          // Sync combo selection before registering ItemListener and two-way binding so initial
          // programmatic synchronization does not reset a pre-populated useGmd state.
          targetModuleCombo.selectedItem = model.targetModule.valueOrNull
          val canUseGmd = validAppModules[model.targetModule.valueOrNull]?.usesFeatureAutomotiveOrWearOrTv() == false
          useGmdCheck.isEnabled = canUseGmd
          if (!canUseGmd) {
            useGmdCheck.isSelected = false
          }

          bindings.bindTwoWay(SelectedItemProperty(targetModuleCombo), model.targetModule)

          targetModuleCombo.addItemListener { itemEvent ->
            if (itemEvent.stateChange == ItemEvent.SELECTED) {
              val selectedModule = itemEvent.item as? Module
              useGmdCheck.isEnabled = selectedModule?.let { validAppModules[it]?.usesFeatureAutomotiveOrWearOrTv() } == false
              useGmdCheck.isSelected = false
            } else if (targetModuleCombo.selectedItem == null) {
              useGmdCheck.isEnabled = false
              useGmdCheck.isSelected = false
            }
          }
        }
      }
  }

  private fun validateAgpVersion() =
    validatorPanel.registerValidator(
      model.agpVersionSelector,
      createValidator { versionSelector ->
        if (!versionSelector.willSelectAtLeast(BP_PLUGIN_MIN_SUPPORTED)) {
          Validator.Result.fromNullableMessage(
            AndroidBundle.message("android.wizard.validate.module.needs.new.agp.baseline.profiles", BP_PLUGIN_MIN_SUPPORTED.toString())
          )
        } else {
          Validator.Result.OK
        }
      },
    )

  private fun validateTargetModule() =
    validatorPanel.registerValidator(
      model.targetModule,
      createValidator {
        if (model.project.getSyncManager().isSyncNeeded()) {
          return@createValidator Validator.Result.fromNullableMessage(
            AndroidBundle.message("android.wizard.validate.module.sync.needed.baseline.profiles")
          )
        }
        if (it.isEmpty) {
          return@createValidator Validator.Result.fromNullableMessage(
            AndroidBundle.message("android.wizard.validate.module.not.present.baseline.profiles")
          )
        }
        val module = it.get()
        val androidModel =
          GradleAndroidModel.get(module)
            ?: return@createValidator Validator.Result.fromNullableMessage(
              AndroidBundle.message("android.wizard.validate.module.invalid.application.baseline.profiles")
            )
        if (androidModel.applicationId.isEmpty() || androidModel.applicationId == AndroidModel.UNINITIALIZED_APPLICATION_ID) {
          Validator.Result.fromNullableMessage(
            AndroidBundle.message("android.wizard.validate.module.invalid.application.id.baseline.profiles")
          )
        } else {
          Validator.Result.OK
        }
      },
      model.packageName,
    )

  private fun validatePackageName() =
    validatorPanel.registerValidator(
      model.packageName,
      createValidator {
        val packageName = it.ifEmpty {
          return@createValidator Validator.Result.fromNullableMessage(
            AndroidBundle.message("android.wizard.validate.module.empty.package.name.baseline.profiles")
          )
        }
        val module =
          model.targetModule.get().let { optionalModule ->
            if (optionalModule.isEmpty) {
              return@createValidator Validator.Result.fromNullableMessage(
                AndroidBundle.message("android.wizard.validate.module.not.present.baseline.profiles")
              )
            } else {
              optionalModule.get()
            }
          }
        val androidModel =
          GradleAndroidModel.get(module)
            ?: return@createValidator Validator.Result.fromNullableMessage(
              AndroidBundle.message("android.wizard.validate.module.invalid.application.baseline.profiles")
            )
        if (androidModel.applicationId == packageName) {
          Validator.Result.fromNullableMessage(AndroidBundle.message("android.wizard.validate.module.same.package.name.baseline.profiles"))
        } else {
          Validator.Result.OK
        }
      },
      model.targetModule,
    )

  private fun validateAndroidXBenchmarkDependencyVersion() =
    validatorPanel.registerValidator(
      model.targetModule,
      createValidator {
        if (model.project.getSyncManager().isSyncNeeded()) {
          return@createValidator Validator.Result.fromNullableMessage(
            AndroidBundle.message("android.wizard.validate.module.sync.needed.baseline.profiles")
          )
        }
        if (it.isEmpty) {
          return@createValidator Validator.Result.fromNullableMessage(
            AndroidBundle.message("android.wizard.validate.module.not.present.baseline.profiles")
          )
        }
        val module = it.get()
        GradleAndroidModel.get(module)
          ?: return@createValidator Validator.Result.fromNullableMessage(
            AndroidBundle.message("android.wizard.validate.module.invalid.application.baseline.profiles")
          )

        if (getBenchmarkLibrariesInTestModulesLessThanMinVersion(module.project).isNotEmpty()) {
          return@createValidator Validator.Result(
            Validator.Severity.WARNING,
            AndroidBundle.message("android.wizard.module.help.baselineprofiles.minversionrequired"),
          )
        } else {
          return@createValidator Validator.Result.OK
        }
      },
      model.targetModule,
    )

  override fun createMainPanel(): JPanel = panel {
    row { comment("<strong>" + AndroidBundle.message("android.wizard.module.new.baselineprofiles.module.description") + "</strong>") }

    row { comment(AndroidBundle.message("android.wizard.module.new.baselineprofiles.module.description.extra")) }

    row(
      contextLabel("Target application", AndroidBundle.message("android.wizard.module.help.baselineprofiles.target.module.description"))
    ) {
      cell(targetModuleCombo).align(AlignX.FILL)
    }

    row(contextLabel("Module name", AndroidBundle.message("android.wizard.module.help.name"))) { cell(moduleName).align(AlignX.FILL) }

    row("Package name") { cell(packageName).align(AlignX.FILL) }

    row("Language") { cell(languageCombo).align(AlignX.FILL) }

    generateBuildConfigurationLanguageRow(buildConfigurationLanguageCombo)

    row {
      topGap(TopGap.SMALL)
      cell(useGmdCheck)
      rowComment(AndroidBundle.message("android.wizard.module.help.baselineprofiles.usegmd.description"))
    }
  }

  override fun dispose() {
    Disposer.dispose(scopeDisposable)
    super.dispose()
  }

  override fun onEntering() {
    super.onEntering()

    // Apply before targetModule triggers any change
    apiLevelCombo.selectSdkLevel(getBaselineProfilesMinSdk(model.targetModule.valueOrNull))

    // Listen for module changes and update min sdk
    listeners.listen(model.targetModule) { targetModule ->
      apiLevelCombo.selectSdkLevel(getBaselineProfilesMinSdk(targetModule.orElse(null)))
    }
  }

  private fun AndroidApiLevelComboBox.selectSdkLevel(minApiLevel: Int) {
    (0 until itemCount).firstOrNull { getItemAt(it)?.minApiLevel == minApiLevel }?.let { selectedIndex = it }
  }
}

fun getBenchmarkLibrariesInTestModulesLessThanMinVersion(project: Project) =
  AndroidProjectInfo.getInstance(project)
    .getAllModulesOfProjectType(AndroidProjectTypes.PROJECT_TYPE_TEST)
    .asSequence()
    .filter { it.androidFacet != null }
    .mapNotNull { GradleAndroidDependencyModel.get(it) }
    .flatMap { it.variantsWithDependencies }
    .flatMap { v -> v.mainArtifact.compileClasspath.libraries }
    .filterIsInstance<IdeArtifactLibrary>()
    .filter { it.name.startsWith(ANDROIDX_BENCHMARK_LIBRARY_GROUP) }
    .filter { it.component?.let { c -> c.version <= ANDROIDX_BENCHMARK_MIN_LIBRARY_VERSION } ?: false }
    .toList()

fun List<UsedFeatureRawText>.usesFeatureAutomotiveOrWearOrTv() = any {
  it.name in USES_FEATURE_OTHER_FORM_FACTORS && it.required?.toBooleanStrictOrNull() ?: true
}
