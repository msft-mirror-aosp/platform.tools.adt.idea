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
package com.android.tools.idea.npw.templateengine.viewmodel

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import com.android.template.engine.TemplateDefinition
import com.android.tools.adtui.device.FormFactor
import com.android.tools.idea.npw.model.NewProjectModel
import com.android.tools.idea.npw.model.TemplateRendererStrategy
import com.android.tools.idea.npw.platform.AndroidVersionsInfo
import com.android.tools.idea.npw.templateengine.WizardConstants
import com.android.tools.idea.wizard.template.BuildConfigurationLanguageForNewProject
import com.android.tools.idea.wizard.template.KOTLIN_DSL_LINK
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.runReadActionBlocking
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.jetbrains.android.util.AndroidBundle
import org.jetbrains.android.util.AndroidUtils

data class BuildSystem(
  val displayName: String,
  val helpDescription: String? = null,
  val helpUrl: String? = null,
) {
  companion object {
    val GRADLE =
      BuildSystem(
        displayName = BuildConfigurationLanguageForNewProject.KTS.description,
        helpDescription = AndroidBundle.message("android.wizard.project.help.buildconfigurationlanguage.description"),
        helpUrl = KOTLIN_DSL_LINK,
      )

    fun fromStrategy(strategy: TemplateRendererStrategy<*>) =
      BuildSystem(
        displayName = strategy.displayName,
        helpDescription = strategy.helpDescription,
        helpUrl = strategy.helpUrl,
      )
  }
}

data class TemplateVariant(
  val template: TemplateDefinition,
  val buildSystem: BuildSystem = BuildSystem.GRADLE,
)

sealed interface ValidationMessage {
  val message: String

  data class Error(override val message: String) : ValidationMessage

  data class Warning(override val message: String) : ValidationMessage
}

class ConfigureProjectViewModel(
  private val defaultParentDir: Path,
  templates: List<TemplateDefinition>,
  initialFormFactor: FormFactor = FormFactor.MOBILE,
  private val versionsInfo: AndroidVersionsInfo = AndroidVersionsInfo(),
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
  /** All the configuration steps known by the wizard, see [steps]. */
  private val allSteps: List<ConfigurationStep> = emptyList(),
) {
  val nameState = TextFieldState(WizardConstants.DEFAULT_APPLICATION_NAME)
  val packageNameState = TextFieldState("${WizardConstants.DEFAULT_PACKAGE_PREFIX}myapplication")
  val locationState = TextFieldState("")

  val name: String
    get() = nameState.text.toString()

  val packageName: String
    get() = packageNameState.text.toString()

  val location: String
    get() = locationState.text.toString()

  var minSdk by mutableStateOf(WizardConstants.DEFAULT_MIN_SDK)

  var formFactor by mutableStateOf(initialFormFactor)
    private set

  /**
   * The minimum API level required by the selected template, see [requiredMinSdk]. Set by [updateTemplateVariant] (it can't be computed
   * from [selectedTemplateVariant], which is initialized after [selectedMinSdk]).
   */
  private var templateRequiredMinSdk by mutableIntStateOf(0)

  val availableMinSdks: List<AndroidVersionsInfo.VersionItem>
    get() {
      // Like the legacy wizard, never offer less than the lowest minimum SDK of the templates
      val formFactorMinSdk = max(formFactor.minOfflineApiLevel, WizardConstants.MIN_SDK_LIMIT)
      // The required API level may not be selectable (e.g. above the form factor maximum), keep the form factor range in that case
      return knownMinSdks(max(formFactorMinSdk, templateRequiredMinSdk)).ifEmpty { knownMinSdks(formFactorMinSdk) }
    }

  private fun knownMinSdks(minSdkLimit: Int): List<AndroidVersionsInfo.VersionItem> =
    versionsInfo.getKnownTargetVersions(formFactor, minSdkLimit).filter { !it.isPreview }

  var selectedMinSdk by mutableStateOf<AndroidVersionsInfo.VersionItem>(initSelectedMinSdk())
    private set

  private fun initSelectedMinSdk(): AndroidVersionsInfo.VersionItem {
    val savedApi = PropertiesComponent.getInstance().getValue(formFactor.name + "minApi")
    if (savedApi != null) {
      val found = availableMinSdks.find { it.minSdk.apiStringWithExtension == savedApi }
      if (found != null) return found
    }
    val defaultApi = formFactor.defaultApi
    val foundDefault = availableMinSdks.find { it.minApiLevel == defaultApi }
    if (foundDefault != null) return foundDefault

    return availableMinSdks.firstOrNull() ?: throw IllegalStateException("No Android SDK targets found for ${formFactor.displayName}")
  }

  fun updateSelectedMinSdk(item: AndroidVersionsInfo.VersionItem) {
    selectedMinSdk = item
    minSdk = item.minApiLevel.toString()
    PropertiesComponent.getInstance().setValue(formFactor.name + "minApi", item.minSdk.apiStringWithExtension)
  }

  fun updateSelectedMinSdk(apiLevel: Int) {
    availableMinSdks
      .find { it.minApiLevel == apiLevel }
      ?.let {
        updateSelectedMinSdk(it)
      }
  }

  var availableTemplateVariants by mutableStateOf<List<TemplateVariant>>(emptyList())
    private set

  var selectedTemplateVariant by mutableStateOf(TemplateVariant(templates.first()))
    private set

  val isBuildConfigurationVisible: Boolean
    get() = availableTemplateVariants.size > 1

  var buildConfigurationHelpDescription by
    mutableStateOf(AndroidBundle.message("android.wizard.project.help.buildconfigurationlanguage.description"))
    private set

  var buildConfigurationHelpUrl by mutableStateOf(KOTLIN_DSL_LINK)
    private set

  val effectiveTemplate: TemplateDefinition
    get() = selectedTemplateVariant.template

  fun updateTemplateVariant(variant: TemplateVariant) {
    selectedTemplateVariant = variant
    templateRequiredMinSdk = variant.template.requiredMinSdk()
    // The new variant may require a higher minimum SDK than the current selection
    if (selectedMinSdk !in availableMinSdks) {
      selectTemplateDefaultMinSdk()
    }
  }

  val templateName: String
    get() = selectedTemplateVariant.template.name

  val templateDescription: String
    get() = getTemplateDescription(selectedTemplateVariant.template.metadata.shortName)

  fun updateTemplate(template: TemplateDefinition, newFormFactor: FormFactor) {
    updateTemplate(listOf(template), newFormFactor)
  }

  fun updateTemplate(templates: List<TemplateDefinition>, newFormFactor: FormFactor) {
    updateTemplateVariants(templates)
    if (formFactor != newFormFactor) {
      formFactor = newFormFactor
    }
    // Like the legacy wizard, the values of the template-specific steps are not carried over from a previously selected template
    allSteps.forEach { it.reset() }
    selectTemplateDefaultMinSdk()
  }

  /** Selects the default minimum SDK of the selected template, or the default of the form factor if it is not available. */
  private fun selectTemplateDefaultMinSdk() {
    val effectiveMinSdkDefault = selectedTemplateVariant.template.metadata.arguments.find { it.id == "minSdk" }?.defaultValue
    val found = effectiveMinSdkDefault?.let { sdk ->
      availableMinSdks.find { it.minSdk.apiStringWithExtension == sdk || it.minApiLevel.toString() == sdk }
    }
    if (found != null) {
      selectedMinSdk = found
      minSdk = found.minApiLevel.toString()
    } else {
      selectedMinSdk = initSelectedMinSdk()
      minSdk = selectedMinSdk.minApiLevel.toString()
    }
  }

  private fun updateTemplateVariants(templates: List<TemplateDefinition>) {
    require(templates.isNotEmpty()) { "At least one template must be provided." }
    val strategies = TemplateRendererStrategy.EP_NAME.extensionList
    var applicableStrategy: TemplateRendererStrategy<*>? = null

    val variants = templates.map { template ->
      val strategy = strategies.find { template.metadata.tags.contains(it.id) }
      if (strategy != null) {
        if (applicableStrategy == null && strategy.helpDescription != null && strategy.helpUrl != null) {
          applicableStrategy = strategy
        }
        TemplateVariant(template = template, buildSystem = BuildSystem.fromStrategy(strategy))
      } else {
        TemplateVariant(template = template, buildSystem = BuildSystem.GRADLE)
      }
    }

    // TODO: This should be refactored to either a static message or strategy specific messages
    buildConfigurationHelpDescription = applicableStrategy?.helpDescription ?: BuildSystem.GRADLE.helpDescription!!
    buildConfigurationHelpUrl = applicableStrategy?.helpUrl ?: BuildSystem.GRADLE.helpUrl!!

    availableTemplateVariants = variants
    updateTemplateVariant(variants.find { it.buildSystem == BuildSystem.GRADLE } ?: variants.first())
  }

  private fun getTemplateDescription(shortName: String): String {
    return when (shortName) {
      WizardConstants.TemplateNames.EMPTY_ACTIVITY ->
        AndroidBundle.message("android.wizard.project.new.choose.template.description.empty.activity")
      else -> AndroidBundle.message("android.wizard.action.new.component", shortName)
    }
  }

  /** The configuration steps shown, in order, for the selected template (e.g. the Configure step, then the C++ Standard step). */
  val steps: List<ConfigurationStep>
    get() = allSteps.filter { it.appliesTo(effectiveTemplate) }

  /** The template arguments provided by the [steps]. */
  val stepArguments: Map<String, String>
    get() = steps.fold(emptyMap()) { arguments, step -> arguments + step.arguments() }

  var validationMessage by mutableStateOf<ValidationMessage?>(null)
    private set

  val validationError: String?
    get() = (validationMessage as? ValidationMessage.Error)?.message ?: (validationMessage as? ValidationMessage.Warning)?.message

  val isFinishEnabled: Boolean
    get() = validationMessage !is ValidationMessage.Error

  private var userEditedPackageName = false
  private var userEditedLocation = false

  init {
    updateTemplate(templates, initialFormFactor)
    locationState.setTextAndPlaceCursorAtEnd(getUniqueProjectLocation(name))
    validate()

    scope.launch(Dispatchers.Main) {
      snapshotFlow { nameState.text.toString() }
        .collect { newName ->
          updateDerivedPackageName(newName)
          updateDerivedLocation(newName)
          validate()
        }
    }

    scope.launch(Dispatchers.Main) {
      snapshotFlow { packageNameState.text.toString() }
        .collect { newPackage ->
          if (newPackage != "${WizardConstants.DEFAULT_PACKAGE_PREFIX}${NewProjectModel.nameToJavaPackage(nameState.text.toString())}") {
            userEditedPackageName = true
          }
          validate()
        }
    }

    scope.launch(Dispatchers.Main) {
      snapshotFlow { locationState.text.toString() }
        .collect { newLocation ->
          if (newLocation != getUniqueProjectLocation(nameState.text.toString())) {
            userEditedLocation = true
          }
          validate()
        }
    }
  }

  fun updateName(newName: String) {
    if (nameState.text.toString() != newName) {
      nameState.setTextAndPlaceCursorAtEnd(newName)
      Snapshot.sendApplyNotifications()
    }
  }

  private fun updateDerivedPackageName(newName: String) {
    if (!userEditedPackageName) {
      val derivedPackage = "${WizardConstants.DEFAULT_PACKAGE_PREFIX}${NewProjectModel.nameToJavaPackage(newName)}"
      if (packageNameState.text.toString() != derivedPackage) {
        packageNameState.setTextAndPlaceCursorAtEnd(derivedPackage)
        Snapshot.sendApplyNotifications()
      }
    }
  }

  private fun updateDerivedLocation(newName: String) {
    if (!userEditedLocation) {
      val derivedLocation = getUniqueProjectLocation(newName)
      if (locationState.text.toString() != derivedLocation) {
        locationState.setTextAndPlaceCursorAtEnd(derivedLocation)
        Snapshot.sendApplyNotifications()
      }
    }
  }

  fun updatePackage(newPackage: String) {
    if (packageNameState.text.toString() != newPackage) {
      packageNameState.setTextAndPlaceCursorAtEnd(newPackage)
      Snapshot.sendApplyNotifications()
    }
    userEditedPackageName = true
    validate()
  }

  fun updateLocation(newLocation: String) {
    if (locationState.text.toString() != newLocation) {
      locationState.setTextAndPlaceCursorAtEnd(newLocation)
      Snapshot.sendApplyNotifications()
    }
    userEditedLocation = true
    validate()
  }

  private fun validate() {
    validationMessage = validateProjectParameters(name, packageName, location)
  }

  private fun getUniqueProjectLocation(baseName: String): String {
    val sanitizedBase = NewProjectModel.sanitizeApplicationName(baseName)
    var candidate = defaultParentDir.resolve(sanitizedBase)
    var counter = 2
    while (candidate.exists()) {
      candidate = defaultParentDir.resolve("$sanitizedBase$counter")
      counter++
    }
    return candidate.toAbsolutePath().toString()
  }

  private fun isDirectoryNotEmpty(dir: Path): Boolean {
    if (!dir.exists() || !dir.isDirectory()) return false
    return try {
      Files.newDirectoryStream(dir).use { it.iterator().hasNext() }
    } catch (_: Exception) {
      false
    }
  }

  private fun validateProjectParameters(name: String, packageName: String, location: String): ValidationMessage? {
    if (name.isBlank()) {
      return ValidationMessage.Error(AndroidBundle.message("android.wizard.validate.empty.application.name"))
    }

    val packageError = runReadActionBlocking { AndroidUtils.validatePackageName(packageName) }
    if (packageError != null) {
      return ValidationMessage.Error(packageError)
    }

    if (location.isBlank()) {
      return ValidationMessage.Error(AndroidBundle.message("android.wizard.validate.empty.project.location"))
    }
    val path =
      try {
        Path.of(location)
      } catch (_: InvalidPathException) {
        return ValidationMessage.Error(AndroidBundle.message("android.wizard.validate.project.location.not.directory"))
      }
    if (path.exists() && !path.isDirectory()) {
      return ValidationMessage.Error(AndroidBundle.message("android.wizard.validate.project.location.not.directory"))
    }
    if (path.exists() && path.isDirectory() && isDirectoryNotEmpty(path)) {
      return ValidationMessage.Warning(AndroidBundle.message("android.wizard.validate.project.location.exists.not.empty", path.name))
    }
    return null
  }
}

/**
 * Returns the minimum API level required by this template, or `0` if the template has no specific requirement.
 *
 * A template that sets its default `minSdk` above the wizard default ([WizardConstants.DEFAULT_MIN_SDK]) does so because its sources need
 * that API level (e.g. the "Game Activity (C++)" template uses `AImageDecoder`, which is only available from API 30), so lower values must
 * not be offered. This mirrors the `minApi` of the corresponding legacy wizard templates.
 */
private fun TemplateDefinition.requiredMinSdk(): Int {
  val defaultMinSdk = metadata.arguments.find { it.id == WizardConstants.KEY_MIN_SDK }?.defaultValue?.toIntOrNull() ?: return 0
  return if (defaultMinSdk > WizardConstants.DEFAULT_MIN_SDK.toInt()) defaultMinSdk else 0
}
