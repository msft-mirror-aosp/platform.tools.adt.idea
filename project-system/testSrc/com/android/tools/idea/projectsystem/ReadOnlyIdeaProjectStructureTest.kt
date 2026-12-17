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
package com.android.tools.idea.projectsystem

import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.roots.ui.configuration.JdkComboBox
import com.intellij.openapi.roots.ui.configuration.ProjectStructureConfigurable
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.JBSplitter
import com.intellij.util.ui.UIUtil
import javax.swing.AbstractButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JTree
import javax.swing.text.JTextComponent
import org.junit.Rule
import org.junit.Test

class ReadOnlyIdeaProjectStructureTest {
  @get:Rule val projectRule = ProjectRule()

  @Test
  fun omitsProjectSdkAndDisablesProjectControlsWhileKeepingNavigationEnabled() {
    runInEdtAndWait {
      val project = projectRule.project
      val delegate = ProjectStructureConfigurable.getInstance(project)
      val configurable = ReadOnlyProjectStructureConfigurable(delegate)
      try {
        val root = checkNotNull(configurable.createComponent())
        configurable.reset()
        delegate.selectProjectGeneralSettings(false)

        val splitter = checkNotNull(UIUtil.findComponentOfType(root, JBSplitter::class.java))
        val sideList = checkNotNull(UIUtil.findComponentOfType(splitter.firstComponent, JList::class.java))
        assertThat(sideList.isEnabled).isTrue()

        val details = checkNotNull(splitter.secondComponent)
        assertThat(UIUtil.findComponentOfType(details, JdkComboBox::class.java)).isNull()

        val sdkLabels = UIUtil.findComponentsOfType(details, JLabel::class.java).filter { it.text?.contains("SDK") == true }
        assertThat(sdkLabels).isEmpty()

        val textFields = UIUtil.findComponentsOfType(details, JTextComponent::class.java)
        assertThat(textFields).isNotEmpty()
        assertThat(textFields.any { it.text == project.name }).isTrue()
        assertThat(textFields.all { !it.isEditable }).isTrue()

        val combos = UIUtil.findComponentsOfType(details, JComboBox::class.java)
        assertThat(combos.all { !it.isEnabled }).isTrue()

        val buttons = UIUtil.findComponentsOfType(details, AbstractButton::class.java)
        assertThat(buttons.all { !it.isEnabled }).isTrue()

        assertThat(configurable.isModified).isFalse()
      } finally {
        configurable.disposeUIResources()
      }
    }
  }

  @Test
  fun omitsProjectSdkWhenNavigatingBackFromAnotherCategory() {
    runInEdtAndWait {
      val project = projectRule.project
      val delegate = ProjectStructureConfigurable.getInstance(project)
      val configurable = ReadOnlyProjectStructureConfigurable(delegate)
      try {
        val root = checkNotNull(configurable.createComponent())
        configurable.reset()

        delegate.selectGlobalLibraries(false)
        delegate.selectProjectGeneralSettings(false)

        val splitter = checkNotNull(UIUtil.findComponentOfType(root, JBSplitter::class.java))
        val details = checkNotNull(splitter.secondComponent)
        assertThat(UIUtil.findComponentOfType(details, JdkComboBox::class.java)).isNull()
        val textFields = UIUtil.findComponentsOfType(details, JTextComponent::class.java)
        assertThat(textFields.any { it.text == project.name }).isTrue()
      } finally {
        configurable.disposeUIResources()
      }
    }
  }

  @Test
  fun dynamicallyDisablesControlsAndHidesToolbarsOnNewlySelectedCategory() {
    runInEdtAndWait {
      val project = projectRule.project
      val delegate = ProjectStructureConfigurable.getInstance(project)
      val configurable = ReadOnlyProjectStructureConfigurable(delegate)
      try {
        val root = checkNotNull(configurable.createComponent())
        configurable.reset()

        delegate.selectGlobalLibraries(false)

        val splitter = checkNotNull(UIUtil.findComponentOfType(root, JBSplitter::class.java))
        val details = checkNotNull(splitter.secondComponent)

        val trees = UIUtil.findComponentsOfType(details, JTree::class.java)
        assertThat(trees).isNotEmpty()
        assertThat(trees.all { it.isEnabled }).isTrue()

        val toolbars = UIUtil.findComponentsOfType(details, JComponent::class.java).filterIsInstance<ActionToolbar>()
        assertThat(toolbars).isNotEmpty()
        assertThat(toolbars.all { !it.component.isVisible }).isTrue()
      } finally {
        configurable.disposeUIResources()
      }
    }
  }
}
