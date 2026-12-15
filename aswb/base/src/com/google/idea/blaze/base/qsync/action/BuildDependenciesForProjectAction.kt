/*
 * Copyright 2024 The Bazel Authors. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.idea.blaze.base.qsync.action

import com.google.idea.blaze.base.actions.BlazeProjectAction
import com.google.idea.blaze.base.logging.utils.querysync.QuerySyncActionStatsScope
import com.google.idea.blaze.base.qsync.QuerySyncManager
import com.google.idea.blaze.base.qsync.QuerySyncManager.Companion.getInstance
import com.google.idea.blaze.qsync.QuerySyncProjectSnapshot
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Computable
import com.intellij.util.ui.UIUtil
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JLabel

/**
 * Build all dependencies for the whole project and enables analysis for all targets.
 *
 * Since this action may cause problems for large projects, warns the users and requests confirmation if the project is large.
 */
class BuildDependenciesForProjectAction : BlazeProjectAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun querySyncSupport(): QuerySyncStatus = QuerySyncStatus.REQUIRED

  override fun updateForBlazeProject(project: Project, e: AnActionEvent) {
    e.presentation.isEnabled = !getInstance(project).operationInProgress()
  }

  override fun actionPerformedInBlazeProject(project: Project, e: AnActionEvent?) {
    val syncMan = getInstance(project)
    // Like the other Build Dependencies actions, don't start while another operation runs: this one queries the whole project first,
    // and the two could overwrite each other's results.
    if (syncMan.operationInProgress()) {
      return
    }
    val snapshot = syncMan.currentSnapshot.orElse(null)
    if (snapshot == null) {
      syncMan.notifyError("Project not loaded", "Cannot enable analysis before project is loaded.")
      return
    }

    val querySyncActionStats = QuerySyncActionStatsScope.create(project, this.javaClass, e)
    // Ask once the whole project is queried. Before that, the graph may miss packages that weren't queried, or have packages that are no
    // longer in the project, so its size isn't the project's.
    syncMan.enableAnalysisForWholeProject(querySyncActionStats, QuerySyncManager.TaskOrigin.USER_ACTION) { refreshed ->
      !isLarge(refreshed) || UIUtil.invokeAndWaitIfNeeded(Computable { WarningDialog(project).showAndGet() })
    }
  }

  /** Returns whether the project in [snapshot] is large enough to warn before building its dependencies. */
  private fun isLarge(snapshot: QuerySyncProjectSnapshot): Boolean {
    val externalDeps = snapshot.staleGraph.externalDependencyCountForStatsOnly
    logger.warn("Total external deps: $externalDeps")
    return externalDeps > EXTERNAL_DEPS_WARNING_THRESHOLD
  }

  internal class WarningDialog(project: Project) : DialogWrapper(project) {
    init {
      init()
      title = "Project is Large"
      isModal = true
    }

    override fun createCenterPanel(): JComponent {
      return JLabel(
        "Your project is large. Enabling analysis for the whole project may fail,\n" +
          "be very slow, or make the IDE slow to use afterwards. Are you sure?"
      )
    }

    override fun createActions(): Array<Action> {
      return arrayOf(okAction, cancelAction)
    }
  }

  companion object {
    private val logger = Logger.getInstance(BuildDependenciesForProjectAction::class.java)

    private const val EXTERNAL_DEPS_WARNING_THRESHOLD = 10000
  }
}
