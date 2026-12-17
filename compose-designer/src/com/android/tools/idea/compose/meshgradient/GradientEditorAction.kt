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
package com.android.tools.idea.compose.meshgradient

import com.android.tools.adtui.compose.StudioComposePanel
import com.android.tools.idea.compose.preview.message
import com.android.tools.idea.flags.StudioFlags
import com.google.common.annotations.VisibleForTesting
import com.intellij.CommonBundle
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.util.ui.JBUI
import javax.swing.Action
import javax.swing.JComponent

/** Opens the gradient editor playground, which edits a new gradient that is not backed by source code. */
internal class GradientEditorAction : AnAction(), DumbAware {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val dialog = GradientEditorPlaygroundDialog(project)
    dialog.show()
  }

  override fun update(e: AnActionEvent) {
    val project = e.project
    e.presentation.isEnabledAndVisible = project != null && StudioFlags.COMPOSE_MESH_GRADIENT_EDITOR.get()
  }
}

internal class GradientEditorPlaygroundDialog(private val project: Project) : DialogWrapper(project, true) {
  @VisibleForTesting internal val state = GradientEditorState()

  init {
    title = message("gradient.editor.title")
    setCancelButtonText(CommonBundle.getCloseButtonText())
    init()
  }

  override fun createCenterPanel(): JComponent {
    val panel = StudioComposePanel { GradientEditorContent(project, state) }
    panel.preferredSize = JBUI.size(520, 690)
    return panel
  }

  override fun createActions(): Array<Action> = arrayOf(cancelAction)

  @VisibleForTesting internal fun dialogActions(): Array<Action> = createActions()
}
