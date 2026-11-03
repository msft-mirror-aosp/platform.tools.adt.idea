/*
 * Copyright 2026 The Bazel Authors. All rights reserved.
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
package com.google.idea.blaze.base.run.producers

import com.google.idea.blaze.base.io.VfsUtils
import com.google.idea.blaze.base.logging.utils.querysync.QuerySyncActionStatsScope
import com.google.idea.blaze.base.model.primitives.WorkspaceRoot
import com.google.idea.blaze.base.qsync.QuerySyncManager
import com.google.idea.blaze.base.qsync.QuerySyncManager.TaskOrigin
import com.google.idea.blaze.base.run.SourceToTargetFinder
import com.google.idea.blaze.base.run.TestTargetHeuristic
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiManager
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.ui.awt.RelativePoint
import java.io.File
import java.util.Optional
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext

/** Asynchronously resolves pending source file specifications to concrete Bazel target information. */
object UnifiedRunContextResolver {

  /**
   * Resolves a pending target specification to a concrete Bazel target.
   *
   * If heuristic filtering narrows the candidates to 1 target, it auto-resolves immediately. If multiple candidate targets remain, it
   * invokes [TestTargetChooser.chooseTarget] on the EDT. If the user cancels the chooser popup, throws [CancellationException].
   */
  suspend fun resolveTargetSpec(
    project: Project,
    spec: TargetSpecification.PendingResolution,
    popupPosition: RelativePoint?,
  ): TargetSpecification {
    val psiFile = readAction {
      val vf = VfsUtils.resolveVirtualFile(spec.file, true) ?: VfsUtils.resolveVirtualFile(spec.file, false)
      if (vf != null) {
        PsiManager.getInstance(project).findFile(vf)
      } else {
        FilenameIndex.getFilesByName(project, spec.file.name, GlobalSearchScope.projectScope(project)).firstOrNull {
          it.virtualFile.path == spec.file.path || it.virtualFile.path.endsWith(spec.file.path)
        }
      }
    }
    val packageRefreshed = refreshPackageOf(project, spec.file)
    val targets = SourceToTargetFinder.findTargetsForSourceFile(project, spec.file, Optional.ofNullable(spec.ruleType))
    if (targets.isEmpty() && !packageRefreshed) {
      QuerySyncManager.getInstance(project)
        .notifyWarning(
          "Cannot find the target to run",
          "Another operation is running, so the package of ${spec.file.name} can't be refreshed. Try again when it's done.",
        )
    }
    val candidates = TestTargetHeuristic.filterTargetsForSourceFile(project, psiFile, spec.file, targets, spec.testSize)
    val chosen =
      when {
        candidates.size == 1 -> candidates[0]
        candidates.size > 1 -> TestTargetChooser.chooseTarget(popupPosition, candidates) ?: throw CancellationException("No target chosen")
        else -> null
      }
    return if (chosen != null) TargetSpecification.Resolved(chosen) else spec
  }

  /**
   * Refreshes the query data of [file]'s package, as the Build Dependencies actions do before a build. Packages are queried when they're
   * needed, so the package may not have been queried yet, or its BUILD file may have changed since, e.g. to rename a target.
   * [QuerySyncManager.syncQueryDataIfNeeded] only queries it then. Like the Build Dependencies actions, it doesn't refresh while another
   * operation runs: it then returns false, and the targets come from the build graph as it is.
   */
  private suspend fun refreshPackageOf(project: Project, file: File): Boolean {
    val syncManager = QuerySyncManager.getInstance(project)
    val workspaceRelativePath = WorkspaceRoot.fromProjectSafe(project)?.workspacePathForSafe(file)?.asPath()
    if (!syncManager.getLoadedProject().isPresent || workspaceRelativePath == null) return true
    if (syncManager.operationInProgress()) return false
    val querySyncActionStats = QuerySyncActionStatsScope.create(project, UnifiedRunContextResolver::class.java, null)
    withContext(Dispatchers.EDT) {
        syncManager.syncQueryDataIfNeeded({ listOf(workspaceRelativePath) }, querySyncActionStats, TaskOrigin.AUTOMATIC)
      }
      .await()
    return true
  }
}
