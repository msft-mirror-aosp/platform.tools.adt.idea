/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.idea.streaming.emulator.actions

import com.android.tools.idea.streaming.emulator.EmulatorController
import com.android.tools.idea.streaming.emulator.dialogs.ManageSnapshotsDialog
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer

/** Opens the manage Snapshots dialog. */
class EmulatorManageSnapshotsAction : AbstractEmulatorAction() {

  override fun actionPerformed(event: AnActionEvent) {
    val emulator = getEmulatorController(event) ?: return
    val project = event.project ?: return
    showManageSnapshotsDialog(emulator, project)
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
}

/** Shows a "Manage Snapshots" dialog associated with [emulator]. */
internal fun showManageSnapshotsDialog(emulator: EmulatorController, project: Project): DialogWrapper {
  val existing = openDialogs[emulator]
  if (existing != null) {
    if (existing.project == project && existing.dialogWrapper.isShowing) {
      existing.dialogWrapper.toFront()
      return existing.dialogWrapper
    }
    // Close any stale dialog or dialog belonging to another project to avoid displaying multiple dialogs for the same emulator.
    existing.dialogWrapper.close(DialogWrapper.CLOSE_EXIT_CODE)
  }
  val dialogWrapper = ManageSnapshotsDialog(emulator).createWrapper(project)
  val openDialog = OpenSnapshotsDialog(dialogWrapper, project)
  Disposer.register(dialogWrapper.disposable) { openDialogs.remove(emulator, openDialog) }
  openDialogs[emulator] = openDialog
  dialogWrapper.show()
  return dialogWrapper
}

/** Returns the "Manage Snapshots" dialog associated with [emulator] and [project], or null if no such dialog is shown. */
internal fun findManageSnapshotDialog(emulator: EmulatorController, project: Project): DialogWrapper? =
  openDialogs[emulator]?.takeIf { it.project == project }?.dialogWrapper

private class OpenSnapshotsDialog(val dialogWrapper: DialogWrapper, val project: Project)

private val openDialogs = mutableMapOf<EmulatorController, OpenSnapshotsDialog>()
