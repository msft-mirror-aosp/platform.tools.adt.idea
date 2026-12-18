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
package com.android.tools.idea.run.editor

import com.android.tools.idea.testartifacts.instrumented.AndroidTestRunConfiguration
import com.android.tools.idea.testartifacts.instrumented.AndroidTestRunConfigurationType
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.execution.ui.ConfigurationModuleSelector
import com.intellij.openapi.ui.ComponentWithBrowseButton
import com.intellij.openapi.ui.LabeledComponent
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.ui.EditorTextField
import com.intellij.util.ui.UIUtil
import javax.swing.JComponent
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever

@RunWith(JUnit4::class)
@RunsInEdt
class TestRunParametersTest {
  private val projectRule = AndroidProjectRule.inMemory()
  private val disposableRule = DisposableRule()

  @get:Rule val rules: RuleChain = RuleChain.outerRule(projectRule).around(EdtRule()).around(disposableRule)

  private lateinit var parameters: TestRunParameters

  @Before
  fun setUp() {
    val moduleSelector = mock(ConfigurationModuleSelector::class.java).also { whenever(it.module).thenReturn(projectRule.module) }
    parameters = TestRunParameters(projectRule.project, moduleSelector)
    Disposer.register(disposableRule.disposable, parameters)
  }

  @Test
  fun instrumentationArguments_isReadOnlyAndFocusable() {
    val editorField = findInstrumentationArgumentsField()
    editorField.setDisposedWith(disposableRule.disposable)
    val editor = checkNotNull(editorField.getEditor(true))
    val contentComponent = editor.contentComponent

    assertThat(editor.isViewer).isTrue()
    assertThat(contentComponent.isEnabled).isTrue()
    assertThat(contentComponent.isFocusable).isTrue()
  }

  @Test
  fun instrumentationArguments_resetFromUpdatesViewerTextAndApplyToKeepsExtraOptions() {
    val editorField = findInstrumentationArgumentsField()
    val configuration = AndroidTestRunConfiguration(projectRule.project, AndroidTestRunConfigurationType.getInstance().factory)
    configuration.EXTRA_OPTIONS = "-e size small"

    parameters.resetFrom(configuration)
    assertThat(editorField.text).contains("-e size small")

    val updated = AndroidTestRunConfiguration(projectRule.project, AndroidTestRunConfigurationType.getInstance().factory)
    parameters.applyTo(updated)
    assertThat(updated.EXTRA_OPTIONS).isEqualTo("-e size small")
  }

  private fun findInstrumentationArgumentsField(): EditorTextField {
    val labeled =
      UIUtil.findComponentsOfType(parameters.component as JComponent, LabeledComponent::class.java).single {
        it.rawText.removeSuffix(":") == "Instrumentation arguments"
      }
    return (labeled.component as ComponentWithBrowseButton<*>).childComponent as EditorTextField
  }
}
