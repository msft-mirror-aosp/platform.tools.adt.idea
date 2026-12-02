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
package com.android.tools.idea.npw.templateengine.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.android.template.engine.TemplateDefinition
import com.android.tools.adtui.compose.ComposeWizard
import com.android.tools.adtui.compose.LocalWizardDialogScope
import com.android.tools.adtui.compose.WizardAction
import com.android.tools.adtui.compose.WizardPageScope
import com.android.tools.adtui.device.FormFactor
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.npw.model.NewProjectModel
import com.android.tools.idea.npw.model.NewProjectModuleModel
import com.android.tools.idea.npw.project.ChooseAndroidProjectEntry
import com.android.tools.idea.npw.templateengine.WizardConstants
import com.android.tools.idea.npw.templateengine.importer.ProjectImporter
import com.android.tools.idea.npw.templateengine.services.ProjectGenerationService
import com.android.tools.idea.npw.templateengine.services.TemplateEngineProjectParameters
import com.android.tools.idea.npw.templateengine.services.TemplateRegistryService
import com.android.tools.idea.npw.templateengine.viewmodel.ChooseProjectViewModel
import com.android.tools.idea.npw.templateengine.viewmodel.ConfigurationStep
import com.android.tools.idea.npw.templateengine.viewmodel.ConfigureProjectViewModel
import com.android.tools.idea.wizard.ui.WizardUtils
import com.intellij.ide.IdeCoreBundle
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CircularProgressIndicator
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

class TemplateEngineProjectWizard(private val project: Project?) {
  private val dialog =
    ComposeWizard(
      project = project,
      title = IdeCoreBundle.message("title.new.project"),
      preferredSize = WizardConstants.PREFERRED_DIALOG_SIZE,
      minimumSize = WizardConstants.MINIMUM_DIALOG_SIZE,
      initialPage = { TemplateEngineChooseProjectPage(project) },
    )

  fun show() {
    dialog.show()
  }
}

@Composable
fun WizardPageScope.TemplateEngineChooseProjectPage(project: Project?) {
  val registry = getOrCreateState { TemplateRegistryService.getInstance() }
  var isLoading by remember { mutableStateOf(registry.getTemplateDefinitions().isEmpty()) }
  var loadError by remember { mutableStateOf<String?>(null) }

  if (isLoading) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      if (loadError != null) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Text(text = "Failed to load templates: $loadError", color = JewelTheme.globalColors.text.error)
          Spacer(modifier = Modifier.height(12.dp))
          OutlinedButton(onClick = { loadError = null }) { Text("Retry") }
        }
      } else {
        CircularProgressIndicator()
      }
    }
    LaunchedEffect(isLoading, loadError) {
      if (isLoading && loadError == null) {
        try {
          withContext(Dispatchers.IO) { registry.loadTemplatesAndResources() }
          isLoading = false
        } catch (e: Exception) {
          loadError = e.localizedMessage ?: "Unknown error"
        }
      }
    }
  } else {
    val chooseProjectViewModel = getOrCreateState { ChooseProjectViewModel(registry) }

    TemplateEngineChooseProjectStep(chooseProjectViewModel)

    val selectedEntry = chooseProjectViewModel.selectedCategory
    val canProceed = selectedEntry?.canGoForward?.value ?: false
    nextActionName = "Next"
    nextAction =
      if (canProceed && selectedEntry != null) {
        if (selectedEntry is TemplateEngineTemplateGridProjectEntry) {
          when (val selectedItem = selectedEntry.selectedItem) {
            is TemplateGalleryItem.Renderable ->
              createConfigurePageAction(project, selectedItem.definitions, selectedEntry.formFactor, selectedEntry)
            is TemplateGalleryItem.Promotion -> WizardAction { selectedItem.spec.onClickAction(emptyMap()) }
            else -> WizardAction.Disabled
          }
        } else {
          val aiTemplateName = StudioFlags.NPW_AI_STARTER_TEMPLATE.get()
          val matchingTemplates =
            registry.getTemplateDefinitions().filter { it.name == aiTemplateName || it.metadata.shortName == aiTemplateName }
          if (matchingTemplates.isNotEmpty()) {
            createConfigurePageAction(project, matchingTemplates, FormFactor.MOBILE, selectedEntry)
          } else {
            WizardAction.Disabled
          }
        }
      } else {
        WizardAction.Disabled
      }

    val dialogScope = LocalWizardDialogScope.current
    if (selectedEntry is TemplateEngineTemplateGridProjectEntry) {
      selectedEntry.onTemplateDoubleClick = {
        if (nextAction.enabled) {
          nextAction.action?.let { with(dialogScope) { it() } }
        }
      }
    }
  }
}

private fun WizardPageScope.createConfigurePageAction(
  project: Project?,
  templates: List<TemplateDefinition>,
  formFactor: FormFactor,
  selectedEntry: ChooseAndroidProjectEntry,
): WizardAction = WizardAction {
  val configureProjectViewModel = getOrCreateState {
    ConfigureProjectViewModel(
      defaultParentDir = WizardUtils.getProjectLocationParent().toPath(),
      templates = templates,
      initialFormFactor = formFactor,
      scope = coroutineScope,
      allSteps = createConfigurationSteps(),
    )
  }
  configureProjectViewModel.updateTemplate(templates, formFactor)

  pushPage { ConfigurationStepPage(project, selectedEntry, configureProjectViewModel, configureProjectViewModel.steps.first()) }
}

/** Creates all the configuration steps of the wizard, shown in this order for the templates they apply to. */
private fun createConfigurationSteps(): List<ConfigurationStep> = listOf(ProjectConfigurationStep(), CppStandardConfigurationStep())

/** Shows [step], then goes to the next step of the selected template, or creates the project when [step] is the last one. */
@Composable
private fun WizardPageScope.ConfigurationStepPage(
  project: Project?,
  entry: ChooseAndroidProjectEntry,
  configureProjectViewModel: ConfigureProjectViewModel,
  step: ConfigurationStep,
) {
  step.Content(configureProjectViewModel)

  val steps = configureProjectViewModel.steps
  val nextStep = steps.getOrNull(steps.indexOf(step) + 1)
  if (nextStep == null) {
    nextActionName = "Finish"
    nextAction = createFinishAction(project, entry, configureProjectViewModel)
    return
  }
  nextActionName = "Next"
  nextAction =
    if (step.canGoForward(configureProjectViewModel)) {
      WizardAction { pushPage { ConfigurationStepPage(project, entry, configureProjectViewModel, nextStep) } }
    } else {
      WizardAction.Disabled
    }
}

private fun createFinishAction(
  project: Project?,
  entry: ChooseAndroidProjectEntry,
  configureProjectViewModel: ConfigureProjectViewModel,
): WizardAction =
  if (configureProjectViewModel.steps.all { it.canGoForward(configureProjectViewModel) }) {
    WizardAction {
      val projectModel = NewProjectModel()
      val projectModuleModel = NewProjectModuleModel(projectModel)
      entry.onProceeding(projectModuleModel, projectModel)

      val prompt = projectModel.prompt.get()

      val params =
        TemplateEngineProjectParameters(
          name = configureProjectViewModel.name,
          packageName = configureProjectViewModel.packageName,
          location = configureProjectViewModel.location,
          minSdk = configureProjectViewModel.minSdk,
          extraArguments = configureProjectViewModel.stepArguments,
        )
      val templateToGenerate = configureProjectViewModel.effectiveTemplate
      val importer = ProjectImporter.createImporter(templateToGenerate.metadata)
      close()
      ProjectGenerationService.getInstance().generateProject(project, params, templateToGenerate, importer) { createdProject ->
        if (createdProject != null && StudioFlags.GEMINI_NEW_PROJECT_AGENT.get() && prompt.isNotBlank()) {
          ToolWindowManager.getInstance(createdProject).invokeLater {
            projectModel.launchNewProjectAgent(createdProject)
          }
        }
      }
    }
  } else {
    WizardAction.Disabled
  }
