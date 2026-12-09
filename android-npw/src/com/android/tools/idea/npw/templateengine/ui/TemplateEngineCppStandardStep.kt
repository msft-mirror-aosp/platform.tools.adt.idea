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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.android.template.engine.TemplateDefinition
import com.android.tools.idea.npw.templateengine.WizardConstants
import com.android.tools.idea.npw.templateengine.viewmodel.ConfigurationStep
import com.android.tools.idea.npw.templateengine.viewmodel.ConfigureProjectViewModel
import com.android.tools.idea.wizard.template.CppStandardType
import com.intellij.ide.BrowserUtil
import org.jetbrains.android.util.AndroidBundle
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.ui.component.Dropdown
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text

/**
 * The C++ Standard step of the New Project Wizard, shown for templates declaring a [WizardConstants.KEY_CPP_FLAGS] argument, which is set
 * to the compiler flag of the selected C++ standard (empty for the toolchain default). This is the equivalent of the "extra detail" step of
 * the legacy wizard for the "Native C++" and "Game Activity (C++)" templates.
 */
class CppStandardConfigurationStep : ConfigurationStep {
  var cppStandard by mutableStateOf(CppStandardType.`Toolchain Default`)
    private set

  fun updateCppStandard(standard: CppStandardType) {
    cppStandard = standard
  }

  /** The C++ standards offered for [template]. Game Activity uses `std::make_unique`, so it needs C++14 or later. */
  fun availableStandards(template: TemplateDefinition): List<CppStandardType> =
    if (template.metadata.shortName == WizardConstants.TemplateNames.CPP_GAME_ACTIVITY) {
      CppStandardType.entries - CppStandardType.`C++11`
    } else {
      CppStandardType.entries
    }

  override fun appliesTo(template: TemplateDefinition): Boolean = template.metadata.arguments.any { it.id == WizardConstants.KEY_CPP_FLAGS }

  override fun arguments(): Map<String, String> = mapOf(WizardConstants.KEY_CPP_FLAGS to cppStandard.compilerFlag)

  override fun reset() {
    cppStandard = CppStandardType.`Toolchain Default`
  }

  @Composable
  override fun Content(viewModel: ConfigureProjectViewModel) {
    TemplateEngineCppStandardStep(viewModel, this)
  }
}

@OptIn(ExperimentalJewelApi::class)
@Composable
@Suppress("UnstableApiUsage")
private fun TemplateEngineCppStandardStep(viewModel: ConfigureProjectViewModel, step: CppStandardConfigurationStep) {
  Column(modifier = Modifier.fillMaxSize().padding(horizontal = 36.dp, vertical = 30.dp)) {
    if (viewModel.templateName.isNotEmpty()) {
      Text(text = viewModel.templateName, fontWeight = FontWeight.Bold)
      Spacer(modifier = Modifier.height(WizardConstants.ConfigureStepConstants.RowSpace))
    }
    if (viewModel.templateDescription.isNotEmpty()) {
      Text(text = viewModel.templateDescription)
      Spacer(modifier = Modifier.height(WizardConstants.ConfigureStepConstants.RowSpace))
    }
    Spacer(modifier = Modifier.height(WizardConstants.ConfigureStepConstants.RowSpace))

    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = AndroidBundle.message("android.wizard.cppStandard.label"),
        modifier = Modifier.width(WizardConstants.ConfigureStepConstants.LabelColumnWidth),
      )
      Dropdown(
        menuContent = {
          step.availableStandards(viewModel.effectiveTemplate).forEach { standard ->
            selectableItem(selected = standard == step.cppStandard, onClick = { step.updateCppStandard(standard) }) {
              Text(standard.name)
            }
          }
        },
        modifier = Modifier.width(WizardConstants.ConfigureStepConstants.ValueColumnWidth),
      ) {
        Text(step.cppStandard.name)
      }
    }
    Spacer(modifier = Modifier.height(WizardConstants.ConfigureStepConstants.RowSpace))

    Column(modifier = Modifier.padding(start = WizardConstants.ConfigureStepConstants.LabelColumnWidth)) {
      Text(text = AndroidBundle.message("android.wizard.cppStandard.ndk.support"))
      Spacer(modifier = Modifier.height(4.dp))
      Link(
        text = AndroidBundle.message("android.wizard.activity.add.cpp.docslinktext"),
        onClick = { BrowserUtil.browse(WizardConstants.CPP_DOCUMENTATION_URL) },
      )
    }
  }
}
