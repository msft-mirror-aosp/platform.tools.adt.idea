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
package com.android.tools.idea.gradle.project.sync.issues.processor

import com.android.tools.idea.gradle.dsl.api.ProjectBuildModel
import com.android.tools.idea.gradle.dsl.api.android.CompileSdkPropertyModel
import com.android.tools.idea.gradle.dsl.api.android.CompileSdkReleaseModel
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel
import com.android.tools.idea.gradle.dsl.model.android.android
import com.android.tools.idea.projectsystem.getSyncManager
import com.android.tools.idea.projectsystem.toReason
import com.google.common.annotations.VisibleForTesting
import com.google.wireless.android.sdk.stats.GradleSyncStats.Trigger.TRIGGER_QF_MIN_COMPILE_SDK_UPDATED
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.usageView.UsageInfo
import com.intellij.usageView.UsageViewDescriptor
import com.intellij.usages.UsageView
import com.intellij.util.containers.toArray
import java.util.Arrays
import java.util.stream.Collectors

/**
 * Updates `compileSdk` in the given build files.
 *
 * [onComplete] is invoked at most once, when the processor is done: with `null` after the refactoring has been performed, after the usage
 * preview has been closed without refactoring, or when [run] returns without showing a preview or performing the refactoring; with the
 * exception if finding usages or the refactoring fails. It is not invoked when [run] itself throws before that, so that callers can report
 * the failure from [run] instead.
 */
class UpdateCompileSdkProcessor(
  val project: Project,
  private val buildFilesWithNewCompileSdk: Map<VirtualFile, Int>,
  private val onComplete: ((Throwable?) -> Unit)? = null,
) : BaseRefactoringProcessor(project) {
  override fun createUsageViewDescriptor(usages: Array<out UsageInfo>): UsageViewDescriptor =
    object : UsageViewDescriptor {
      override fun getElements(): Array<PsiElement> = PsiElement.EMPTY_ARRAY

      override fun getProcessedElementsHeader(): String = "Update Compile SDK Versions"

      override fun getCodeReferencesText(usagesCount: Int, filesCount: Int): String =
        "Compile Sdk versions to update (${usagesCount} usage${if (usagesCount == 1) "" else "s"} in $filesCount " +
          "file${if (filesCount == 1) "" else "s"})"
    }

  @VisibleForTesting
  public override fun findUsages(): Array<UsageInfo> {
    try {
      return findCompileSdkUsages()
    } catch (e: ProcessCanceledException) {
      throw e
    } catch (e: IndexNotReadyException) {
      throw e
    } catch (t: Throwable) {
      // BaseRefactoringProcessor.doRun() logs and swallows this, so record it to report the failure from doRun().
      findUsagesError = t
      throw t
    }
  }

  private fun findCompileSdkUsages(): Array<UsageInfo> {
    val projectBuildModel = ProjectBuildModel.get(myProject)

    val usages: MutableList<UsageInfo> = ArrayList()
    for ((file, newCompileSdk) in buildFilesWithNewCompileSdk) {

      if (!file.isValid || !file.isWritable) {
        continue
      }
      val android = projectBuildModel.getModuleBuildModel(file).android()
      val existingCompileSdkVersion = android.compileSdkVersion()
      if (existingCompileSdkVersion.matchesApiLevel(newCompileSdk)) {
        continue
      }
      val element = existingCompileSdkVersion.fullExpressionPsiElement
      if (element != null) {
        usages.add(UsageInfo(element))
      }
    }
    return usages.toArray(UsageInfo.EMPTY_ARRAY)
  }

  private var usageViewShown = false
  private var completed = false
  @Volatile private var findUsagesError: Throwable? = null

  private fun complete(error: Throwable? = null) {
    if (completed) return
    completed = true
    onComplete?.invoke(error)
  }

  override fun customizeUsagesView(viewDescriptor: UsageViewDescriptor, usageView: UsageView) {
    super.customizeUsagesView(viewDescriptor, usageView)
    usageViewShown = true
    // The usage view is disposed after the refactoring has been executed from it (successfully or not), or when it is closed without
    // refactoring. In the former case the processor has already completed in execute().
    Disposer.register(usageView) { complete() }
  }

  // All paths that perform the refactoring go through execute(). Completing here rather than in performRefactoring() keeps the callback
  // out of the write action that performRefactoring() runs in.
  override fun execute(usages: Array<out UsageInfo>) {
    try {
      super.execute(usages)
    } catch (t: Throwable) {
      // When run from the usage view, the exception does not reach the caller of run(), so report it here. Cancellation is not a failure.
      complete(t.takeUnless { it is ProcessCanceledException })
      throw t
    }
    complete()
  }

  @VisibleForTesting
  public override fun performRefactoring(usages: Array<out UsageInfo>) {
    updateProjectBuildModel(usages)

    project.getSyncManager().requestSyncProject(TRIGGER_QF_MIN_COMPILE_SDK_UPDATED.toReason())
  }

  override fun doRun() {
    findUsagesError = null
    super.doRun()
    // Covers the cases where no preview was shown and no refactoring was performed, e.g. when finding usages was canceled, and failures
    // to find usages, including when rerun from an existing usage view.
    if (!usageViewShown || findUsagesError != null) {
      complete(findUsagesError)
    }
  }

  @VisibleForTesting
  fun updateProjectBuildModel(usages: Array<out UsageInfo>) {
    val projectBuildModel = ProjectBuildModel.get(myProject)

    val elements = Arrays.stream(usages).map { usage: UsageInfo -> usage.element }.collect(Collectors.toList())
    for ((file, newCompileSdk) in buildFilesWithNewCompileSdk) {
      val android = projectBuildModel.getModuleBuildModel(file).android()
      val compileSdkVersion = android.compileSdkVersion()
      val element = compileSdkVersion.fullExpressionPsiElement
      if (element != null && elements.contains(element)) {
        compileSdkVersion.setValue(newCompileSdk)
      }
    }
    projectBuildModel.applyChanges()
  }

  override fun getCommandName(): String = "Update Compile Sdk Version"
}

private val COMPILE_SDK_API_PATTERN = Regex("""(?:android-)?(\d+)(?:\.\d+)?(?:-ext\d+)?""")

private fun CompileSdkPropertyModel.matchesApiLevel(apiLevel: Int): Boolean {
  if (getValue(GradlePropertyModel.INTEGER_TYPE) == apiLevel) return true
  val releaseModel = toCompileSdkConfig()?.getVersion() as? CompileSdkReleaseModel
  if (releaseModel != null) {
    return releaseModel.getVersion().getValue(GradlePropertyModel.INTEGER_TYPE) == apiLevel
  }
  val stringValue = getValue(GradlePropertyModel.STRING_TYPE) ?: return false
  val majorVersion = COMPILE_SDK_API_PATTERN.matchEntire(stringValue)?.groupValues?.get(1)?.toIntOrNull()
  return majorVersion == apiLevel
}
