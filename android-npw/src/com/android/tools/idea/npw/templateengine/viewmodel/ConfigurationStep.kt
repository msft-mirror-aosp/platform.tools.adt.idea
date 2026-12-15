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

import androidx.compose.runtime.Composable
import com.android.template.engine.TemplateDefinition

/**
 * A page of the New Project Wizard shown after the template is chosen, for the templates it [appliesTo], to collect template arguments
 * (e.g. the project name, or the C++ Standard of C++ templates).
 *
 * The wizard shows all the applicable steps in order (see [ConfigureProjectViewModel.steps]) and passes their [arguments] to the template,
 * so adding a step doesn't require changing the wizard flow.
 */
interface ConfigurationStep {
  /** Whether this step is shown for [template], typically because the template declares the arguments set by this step. */
  fun appliesTo(template: TemplateDefinition): Boolean

  /** The template arguments set by this step. */
  fun arguments(): Map<String, String>

  /** Resets the values of this step to their defaults, when the selected template changes. */
  fun reset()

  /** Whether the values of this step are valid, so that the wizard can go to the next step or create the project. */
  fun canGoForward(viewModel: ConfigureProjectViewModel): Boolean = true

  /** The content of the wizard page of this step. */
  @Composable fun Content(viewModel: ConfigureProjectViewModel)
}
