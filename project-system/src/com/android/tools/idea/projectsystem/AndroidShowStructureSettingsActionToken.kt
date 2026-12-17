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

import com.android.tools.idea.IdeInfo
import com.intellij.CommonBundle
import com.intellij.ide.JavaUiBundle
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ex.SingleConfigurableEditor
import com.intellij.openapi.options.newEditor.SettingsDialog
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.CompilerProjectExtension
import com.intellij.openapi.roots.LanguageLevelProjectExtension
import com.intellij.openapi.roots.ui.configuration.ProjectStructureConfigurable
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.ui.JBSplitter
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.text
import com.intellij.util.ui.JBUI
import java.awt.Component
import java.awt.Container
import java.awt.event.ContainerAdapter
import java.awt.event.ContainerEvent
import javax.swing.AbstractButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.text.JTextComponent
import org.jetbrains.annotations.VisibleForTesting

interface AndroidShowStructureSettingsActionToken<P : AndroidProjectSystem> : Token {
  fun show(project: Project): Boolean

  companion object {
    val EP_NAME =
      ExtensionPointName<AndroidShowStructureSettingsActionToken<AndroidProjectSystem>>(
        "com.android.tools.idea.projectsystem.androidShowStructureSettingsActionToken"
      )

    fun executeAction(e: AnActionEvent): Boolean {
      val project = e.project
      return when {
        project == null && IdeInfo.getInstance().isAndroidStudio ->
          showReadOnlyIdeaProjectStructure(ProjectManager.getInstance().defaultProject)
        else -> project?.getProjectSystem()?.getTokenOrNull(EP_NAME)?.show(project) ?: false
      }
    }

    fun showReadOnlyIdeaProjectStructure(project: Project): Boolean {
      val configurable = ReadOnlyProjectStructureConfigurable(ProjectStructureConfigurable.getInstance(project))
      object : SingleConfigurableEditor(project, configurable, SettingsDialog.DIMENSION_KEY) {
          override fun createActions() = arrayOf(cancelAction)

          override fun getStyle() = DialogStyle.COMPACT

          init {
            setCancelButtonText(CommonBundle.getCloseButtonText())
          }
        }
        .show()
      return true
    }
  }
}

@VisibleForTesting
class ReadOnlyProjectStructureConfigurable(private val delegate: ProjectStructureConfigurable) :
  Configurable, Configurable.NoMargin, Configurable.NoScroll {
  private var detailsRoot: Component? = null
  private var projectDetailsReplaced = false

  private val readOnlyContainerListener =
    object : ContainerAdapter() {
      override fun componentAdded(e: ContainerEvent) {
        makeReadOnly(e.child)
        replaceProjectDetailsContent()
      }
    }

  override fun getDisplayName(): String = delegate.displayName

  override fun getHelpTopic(): String? = delegate.helpTopic

  override fun createComponent(): JComponent? {
    val content = delegate.createComponent() ?: return null
    val details = (content.components.firstOrNull() as? JBSplitter)?.secondComponent ?: content
    detailsRoot = details
    makeReadOnly(details)
    replaceProjectDetailsContent()
    return content
  }

  override fun reset() {
    delegate.reset()
    detailsRoot?.let { makeReadOnly(it) }
    replaceProjectDetailsContent()
  }

  override fun isModified(): Boolean = false

  override fun apply() = Unit

  override fun disposeUIResources() {
    detailsRoot = null
    projectDetailsReplaced = false
    delegate.disposeUIResources()
  }

  private fun makeReadOnly(component: Component) {
    when (component) {
      is ActionToolbar -> component.isVisible = false
      is JComboBox<*> -> component.isEnabled = false
      is AbstractButton -> component.isEnabled = false
      is JTextComponent -> component.isEditable = false
    }
    if (component is Container) {
      if (component.containerListeners.none { it === readOnlyContainerListener }) {
        component.addContainerListener(readOnlyContainerListener)
      }
      for (child in component.components) {
        makeReadOnly(child)
      }
    }
  }

  /**
   * Replaces `ProjectConfigurable`'s details content with a read-only panel that omits the Project-level SDK picker, since read-only
   * project structures such as Lightbuild do not have a project-level SDK.
   */
  private fun replaceProjectDetailsContent() {
    if (projectDetailsReplaced) return
    val details = delegate.projectConfig?.detailsComponent ?: return
    projectDetailsReplaced = true
    details.setContent(createReadOnlyProjectPanel(delegate.project))
  }

  private fun createReadOnlyProjectPanel(project: Project): JComponent = panel {
    row { label(JavaUiBundle.message("project.structure.title")).bold() }.bottomGap(BottomGap.SMALL)
    if (!project.isDefault) {
      row(JavaUiBundle.message("project.structure.name")) {
          textField().text(project.name).columns(28).applyToComponent { isEditable = false }
        }
        .bottomGap(BottomGap.SMALL)
    }
    val languageLevel = LanguageLevelProjectExtension.getInstance(project)?.languageLevel
    if (languageLevel != null) {
      row(JavaUiBundle.message("module.module.language.level")) {
          textField().text(languageLevel.presentableText).columns(28).applyToComponent {
            isEditable = false
          }
        }
        .bottomGap(BottomGap.SMALL)
    }
    val compilerOutput =
      CompilerProjectExtension.getInstance(project)?.compilerOutputUrl?.let {
        FileUtil.toSystemDependentName(VfsUtilCore.urlToPath(it))
      }
    if (!compilerOutput.isNullOrEmpty()) {
      row(JavaUiBundle.message("project.structure.compiler.output")) {
        textField().text(compilerOutput).columns(28).applyToComponent { isEditable = false }
      }
    }
  }
    .withBorder(JBUI.Borders.empty(20, 20))
}
