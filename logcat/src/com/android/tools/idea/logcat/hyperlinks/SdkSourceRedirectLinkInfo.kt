/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.idea.logcat.hyperlinks

import com.android.sdklib.AndroidApiLevel
import com.android.tools.idea.logcat.LogcatBundle
import com.android.tools.idea.sdk.AndroidSdks
import com.android.tools.idea.sdk.sources.SdkSourcePositionFinder
import com.intellij.execution.filters.FileHyperlinkInfo
import com.intellij.execution.filters.HyperlinkInfoBase
import com.intellij.execution.filters.OpenFileHyperlinkInfo
import com.intellij.ide.util.gotoByName.GotoFileCellRenderer
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.WindowManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.ui.awt.RelativePoint
import org.jetbrains.annotations.VisibleForTesting

/**
 * A HyperlinkInfo that supports Android SDK Sources of the correct API level
 *
 * Based on `MultipleFilesHyperlinkInfo`
 */
internal class SdkSourceRedirectLinkInfo(
  private val project: Project,
  @VisibleForTesting val files: List<VirtualFile>,
  private val descriptor: OpenFileDescriptor,
  @VisibleForTesting val apiLevel: AndroidApiLevel,
) : HyperlinkInfoBase(), FileHyperlinkInfo {
  override fun navigate(project: Project, hyperlinkLocationPoint: RelativePoint?) {
    if (project.isDisposed || this.project.isDisposed || descriptor.project.isDisposed) {
      return
    }
    val psiManager = PsiManager.getInstance(project)
    val psiFiles = files.filter { it.isValid }.mapNotNull { psiManager.findFile(it) }
    when (psiFiles.size) {
      0 -> return
      1 -> {
        val targetPsiFile = psiFiles.first()
        val targetVirtualFile = targetPsiFile.virtualFile
        val targetDescriptor =
          if (descriptor.file.isValid && (files.size == 1 || targetVirtualFile == descriptor.file)) {
            descriptor
          } else {
            if (targetVirtualFile == null || !targetVirtualFile.isValid) {
              return
            }
            descriptor.withFile(targetVirtualFile)
          }
        openFile(targetPsiFile, targetDescriptor)
      }
      else -> openFileChooser(psiFiles, descriptor, hyperlinkLocationPoint)
    }
  }

  private fun openFileChooser(psiFiles: List<PsiFile>, descriptor: OpenFileDescriptor, hyperlinkLocationPoint: RelativePoint?) {
    // `JBPopupFactory.createPopupChooserBuilder()` doesn't want to accept PsiFiles and suggests we
    // use `PsiTargetNavigator` but that service doesn't seem to support specifying a navigation
    // offset (line number). So instead, we still use `JBPopupFactory.createPopupChooserBuilder()`
    // but with the underlying VirtualFile instead.
    val files = psiFiles.map { it.virtualFile }
    val map = psiFiles.associateBy { it.virtualFile }
    val frame = WindowManager.getInstance().getFrame(project)
    val width = frame?.size?.width ?: 200
    val popup =
      JBPopupFactory.getInstance()
        .createPopupChooserBuilder(files)
        .setRenderer(GotoFileCellRenderer(width))
        .setTitle(LogcatBundle.message("popup.title.choose.target.file"))
        .setItemChosenCallback { file: VirtualFile ->
          if (project.isDisposed || descriptor.project.isDisposed || !file.isValid) {
            return@setItemChosenCallback
          }
          val psiFile = map[file] ?: return@setItemChosenCallback
          if (!psiFile.isValid) {
            return@setItemChosenCallback
          }
          openFile(psiFile, descriptor.withFile(file))
        }
        .createPopup()
    if (hyperlinkLocationPoint != null) {
      popup.show(hyperlinkLocationPoint)
    } else {
      popup.showInFocusCenter()
    }
  }

  /** Opens a file using [OpenFileDescriptor.navigate] */
  private fun openFile(psiFile: PsiFile, descriptor: OpenFileDescriptor) {
    val targetProject = descriptor.project
    if (project.isDisposed || targetProject.isDisposed || !psiFile.isValid) {
      return
    }
    val androidSdks = AndroidSdks.getInstance()
    val newDescriptor =
      when {
        androidSdks.isInAndroidSdk(psiFile) -> {
          val sdkFile = psiFile.getAndroidSdkFile().virtualFile ?: return
          if (targetProject.isDisposed || !sdkFile.isValid) {
            return
          }
          descriptor.withFile(sdkFile)
        }
        else -> descriptor
      }
    if (targetProject.isDisposed || !newDescriptor.file.isValid) {
      return
    }
    newDescriptor.navigate(true)
  }

  private fun PsiFile.getAndroidSdkFile(): PsiFile =
    // Ignore line number since we don't use it, we just need the file. The line number will come
    // from the descriptor
    SdkSourcePositionFinder.getInstance(project).getSourcePosition(apiLevel, this, lineNumber = -1).file

  /**
   * Clones an OpenFileDescriptor to point to a different file.
   *
   * Due to a (buggy) behavior of [OpenFileHyperlinkInfo], the descriptor can be missing a line number but have a valid offset. In case both
   * are available, prefer a line number because the offset can be calculated from a file in a different SDK and may be incorrect.
   */
  private fun OpenFileDescriptor.withFile(newFile: VirtualFile): OpenFileDescriptor {
    return when {
        line >= 0 -> OpenFileDescriptor(this.project, newFile, line, column)
        else -> OpenFileDescriptor(this.project, newFile, offset)
      }
      .setUseCurrentWindow(isUseCurrentWindow)
      .setUsePreviewTab(isUsePreviewTab)
  }

  override fun getDescriptor(): OpenFileDescriptor = descriptor
}
