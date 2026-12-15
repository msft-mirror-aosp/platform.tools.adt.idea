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
@file:JvmName("AndroidImportProjectAsync")
@file:Suppress("UnstableApiUsage")

package com.android.tools.idea.gradle.adtimport.actions

import com.intellij.ide.JavaUiBundle
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.ProjectUtil
import com.intellij.ide.impl.createProjectFromWizardImpl
import com.intellij.ide.projectWizard.NewProjectWizardCollector
import com.intellij.ide.util.newProjectWizard.AbstractProjectWizard
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.platform.ide.progress.BackgroundTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.ui.IdeUICustomization
import java.io.IOException
import java.nio.file.Path
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly

/**
 * Temporary application service hosting asynchronous project import operations for [AndroidImportProjectAction].
 *
 * This service should be considered temporary until the IntelliJ Platform's Import Project action
 * (`com.intellij.ide.actions.ImportProjectAction` / `ImportModuleAction`) is rewritten to be async-friendly. Once the platform action is
 * updated, [AndroidImportProjectAction] should be updated to match it, implementing Android's custom Gradle-import behavior via wrapping,
 * delegation, or—as it does currently—re-implementing it with an extended copy, and this service can be removed.
 */
@Service(Service.Level.APP)
private class AndroidImportProjectService(private val coroutineScope: CoroutineScope) {
  @Volatile private var activeWizardImportJob: Job? = null
  private val activeOpenJobs = HashMap<Path, Job>()
  @Volatile private var testCoroutineScope: CoroutineScope? = null

  private fun effectiveScope(): CoroutineScope = testCoroutineScope ?: coroutineScope

  private fun launchContext(): CoroutineContext = if (testCoroutineScope != null) EmptyCoroutineContext else Dispatchers.Default

  fun isWizardImportInProgress(): Boolean = activeWizardImportJob?.isCompleted == false

  @OptIn(DelicateCoroutinesApi::class)
  fun createProjectFromWizardAsync(wizard: AbstractProjectWizard): Job? {
    val projectFile = Path.of(wizard.newProjectFilePath)
    val title =
      IdeUICustomization.getInstance()
        .projectMessage(
          "progress.title.project.loading.name",
          projectFile.fileName?.toString() ?: projectFile.toString(),
        )
    synchronized(this) {
      if (isWizardImportInProgress()) {
        thisLogger().warn("Previous project import hasn't finished yet")
        return null
      }
      val scope = effectiveScope()
      if (!scope.isActive) {
        return null
      }
      val job =
        scope.launch(launchContext(), start = CoroutineStart.ATOMIC) {
          try {
            ensureActive()
            val newProject =
              withBackgroundProgress(
                BackgroundTaskOwner.guess(),
                title,
                TaskCancellation.cancellable(),
              ) {
                // Upstream IntelliJ only exposes the suspend implementation of
                // NewProjectUtil.createFromWizard as @VisibleForTesting @Internal.
                @Suppress("VisibleForTests")
                createProjectFromWizardImpl(
                  wizard = wizard,
                  projectFile = projectFile,
                  projectToClose = null,
                )
              }
            NewProjectWizardCollector.logProjectCreated(newProject, wizard.wizardContext)
          } catch (e: CancellationException) {
            throw e
          } catch (e: IOException) {
            withContext(Dispatchers.EDT) {
              Messages.showErrorDialog(
                e.message,
                JavaUiBundle.message("dialog.title.project.initialization.failed"),
              )
            }
          } finally {
            withContext(NonCancellable + Dispatchers.EDT + ModalityState.any().asContextElement()) {
              if (!Disposer.isDisposed(wizard.disposable)) {
                Disposer.dispose(wizard.disposable)
              }
            }
          }
        }
      activeWizardImportJob = job
      job.invokeOnCompletion {
        synchronized(this) {
          if (activeWizardImportJob === job) {
            activeWizardImportJob = null
          }
        }
      }
      return job
    }
  }

  fun openOrImportProjectAsync(targetPath: Path, projectDir: Path = targetPath): Job? {
    val normalizedDir = projectDir.toAbsolutePath().normalize()
    synchronized(this) {
      val existing = activeOpenJobs[normalizedDir]
      if (existing?.isCompleted == false) {
        thisLogger().warn("Project import for $normalizedDir is already in progress")
        return existing
      }
      val scope = effectiveScope()
      if (!scope.isActive) {
        return null
      }
      val job =
        scope.launch(launchContext(), start = CoroutineStart.LAZY) {
          ProjectUtil.openOrImportAsync(targetPath, OpenProjectTask { forceOpenInNewFrame = true })
        }
      activeOpenJobs[normalizedDir] = job
      job.invokeOnCompletion {
        synchronized(this) {
          if (activeOpenJobs[normalizedDir] === job) {
            activeOpenJobs.remove(normalizedDir)
          }
        }
      }
      job.start()
      return job
    }
  }

  @TestOnly
  fun setCoroutineScopeForTest(scope: CoroutineScope, parentDisposable: Disposable) {
    testCoroutineScope = scope
    Disposer.register(parentDisposable) { testCoroutineScope = null }
  }

  @TestOnly
  suspend fun awaitPendingImports() {
    while (true) {
      val jobs =
        synchronized(this) {
          buildList {
            activeWizardImportJob?.takeUnless { it.isCompleted }?.let(::add)
            activeOpenJobs.values.filterNotTo(this) { it.isCompleted }
          }
        }
      if (jobs.isEmpty()) {
        return
      }
      jobs.forEach { it.join() }
    }
  }
}

fun isWizardImportInProgress(): Boolean = service<AndroidImportProjectService>().isWizardImportInProgress()

fun createProjectFromWizardAsync(wizard: AbstractProjectWizard): Job? =
  service<AndroidImportProjectService>().createProjectFromWizardAsync(wizard)

fun openOrImportProjectAsync(targetPath: Path, projectDir: Path = targetPath): Job? =
  service<AndroidImportProjectService>().openOrImportProjectAsync(targetPath, projectDir)

@TestOnly
fun setImportCoroutineScopeForTest(scope: CoroutineScope, parentDisposable: Disposable) {
  service<AndroidImportProjectService>().setCoroutineScopeForTest(scope, parentDisposable)
}

@TestOnly
suspend fun awaitPendingImports() {
  service<AndroidImportProjectService>().awaitPendingImports()
}
