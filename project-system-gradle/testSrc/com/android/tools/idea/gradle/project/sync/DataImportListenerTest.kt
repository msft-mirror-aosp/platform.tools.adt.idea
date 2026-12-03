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
package com.android.tools.idea.gradle.project.sync

import com.android.tools.idea.gradle.project.sync.messages.GradleSyncMessages
import com.android.tools.idea.project.messages.MessageType
import com.android.tools.idea.project.messages.SyncMessage
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.build.BuildProgressListener
import com.intellij.build.SyncViewManager
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.EventResult
import com.intellij.build.events.OutputBuildEvent
import com.intellij.build.events.impl.FailureResultImpl
import com.intellij.build.events.impl.FinishBuildEventImpl
import com.intellij.build.internal.DummySyncViewManager
import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.ImportCanceledException
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemPartialResolutionException
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.testFramework.replaceService
import com.intellij.util.containers.DisposableWrapperList
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class DataImportListenerTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  private val syncViewListeners = DisposableWrapperList<BuildProgressListener>()
  private val syncViewEvents = mutableListOf<Pair<Any, BuildEvent>>()
  private val syncStateUpdater = GradleSyncStateHolder.SyncStateUpdater()
  private lateinit var initialJdks: Set<Sdk>

  @Before
  fun setUp() {
    initialJdks = ProjectJdkTable.getInstance().allJdks.toSet()
    projectRule.project.replaceService(
      SyncViewManager::class.java,
      object : DummySyncViewManager(projectRule.project) {
        override fun addListener(listener: BuildProgressListener, disposable: Disposable) {
          syncViewListeners.add(listener, disposable)
        }

        override fun onEvent(buildId: Any, event: BuildEvent) {
          syncViewEvents += buildId to event
        }
      },
      projectRule.testRootDisposable,
    )
  }

  @After
  fun tearDown() {
    GradleSyncMessages.getInstance(projectRule.project).removeAllMessages()
    // MigrateGradleJvmFromMacrosSyncListener can add a JDK to ProjectJdkTable on syncStarted().
    runWriteActionAndWait {
      val jdkTable = ProjectJdkTable.getInstance()
      jdkTable.allJdks.filterNot { it in initialJdks }.forEach { jdkTable.removeJdk(it) }
    }
  }

  @Test
  fun onImportFailed_emitsStderrOutputEventAndReportsSyncFailed() {
    val project = projectRule.project
    val projectPath = project.basePath!!
    val taskId = createResolveTaskId(project)
    val failedMessages = mutableListOf<String>()
    GradleSyncState.subscribe(
      project,
      object : GradleSyncListenerWithRoot {
        override fun syncFailed(project: Project, errorMessage: String, rootProjectPath: String) {
          failedMessages += errorMessage
        }
      },
      projectRule.testRootDisposable,
    )

    syncStateUpdater.onStart(projectPath, taskId)
    GradleSyncStateHolder.DataImportListener(project).onImportFailed(projectPath, IllegalStateException("Duplicate library key"))

    val outputEvents = syncViewEvents.mapNotNull { (buildId, event) ->
      (event as? OutputBuildEvent)?.let { buildId to it }
    }
    assertThat(outputEvents).hasSize(1)
    val (buildId, outputEvent) = outputEvents.single()
    assertThat(buildId).isEqualTo(taskId)
    assertThat(outputEvent.parentId).isEqualTo(taskId)
    assertThat(outputEvent.outputType).isEqualTo(ProcessOutputType.STDERR)
    assertThat(outputEvent.message).isEqualTo("\nFailed to import project structure: Duplicate library key\n")
    assertThat(failedMessages).containsExactly("Failed to import project structure")
    assertThat(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue()
  }

  @Test
  fun onImportFailed_nullExceptionMessage_fallsBackToToString() {
    val project = projectRule.project
    val projectPath = project.basePath!!
    val taskId = createResolveTaskId(project)

    syncStateUpdater.onStart(projectPath, taskId)
    GradleSyncStateHolder.DataImportListener(project).onImportFailed(projectPath, NullPointerException())

    val outputEvents = syncViewEvents.map { it.second }.filterIsInstance<OutputBuildEvent>()
    assertThat(outputEvents).hasSize(1)
    assertThat(outputEvents.single().message).isEqualTo("\nFailed to import project structure: java.lang.NullPointerException\n")
  }

  @Test
  fun onImportFailed_blankExceptionMessage_fallsBackToToString() {
    val project = projectRule.project
    val projectPath = project.basePath!!
    val taskId = createResolveTaskId(project)

    syncStateUpdater.onStart(projectPath, taskId)
    GradleSyncStateHolder.DataImportListener(project).onImportFailed(projectPath, IllegalStateException("   "))

    val outputEvents = syncViewEvents.map { it.second }.filterIsInstance<OutputBuildEvent>()
    assertThat(outputEvents).hasSize(1)
    assertThat(outputEvents.single().message).isEqualTo("\nFailed to import project structure: java.lang.IllegalStateException:    \n")
  }

  @Test
  fun onImportFailed_processCanceledException_cancelsWithoutOutputEvent() {
    val project = projectRule.project
    val projectPath = project.basePath!!
    val taskId = createResolveTaskId(project)
    var cancelledCount = 0
    var failedCount = 0
    GradleSyncState.subscribe(
      project,
      object : GradleSyncListenerWithRoot {
        override fun syncCancelled(project: Project, rootProjectPath: String) {
          cancelledCount++
        }

        override fun syncFailed(project: Project, errorMessage: String, rootProjectPath: String) {
          failedCount++
        }
      },
      projectRule.testRootDisposable,
    )

    syncStateUpdater.onStart(projectPath, taskId)
    GradleSyncStateHolder.DataImportListener(project).onImportFailed(projectPath, ProcessCanceledException())

    assertThat(syncViewEvents.map { it.second }.filterIsInstance<OutputBuildEvent>()).isEmpty()
    assertThat(cancelledCount).isEqualTo(1)
    assertThat(failedCount).isEqualTo(0)
  }

  @Test
  fun onImportFailed_cancelledProgressIndicator_cancelsWithoutOutputEvent() {
    val project = projectRule.project
    val projectPath = project.basePath!!
    val taskId = createResolveTaskId(project)
    var cancelledCount = 0
    var failedCount = 0
    GradleSyncState.subscribe(
      project,
      object : GradleSyncListenerWithRoot {
        override fun syncCancelled(project: Project, rootProjectPath: String) {
          cancelledCount++
        }

        override fun syncFailed(project: Project, errorMessage: String, rootProjectPath: String) {
          failedCount++
        }
      },
      projectRule.testRootDisposable,
    )

    syncStateUpdater.onStart(projectPath, taskId)
    val indicator = EmptyProgressIndicator()
    ProgressManager.getInstance()
      .runProcess(
        {
          indicator.cancel()
          GradleSyncStateHolder.DataImportListener(project).onImportFailed(projectPath, RuntimeException("Interrupted"))
        },
        indicator,
      )

    assertThat(syncViewEvents.map { it.second }.filterIsInstance<OutputBuildEvent>()).isEmpty()
    assertThat(cancelledCount).isEqualTo(1)
    assertThat(failedCount).isEqualTo(0)
  }

  @Test
  fun onImportFailed_overlappingSync_preservesActiveTaskIdAndUsesTrackedTaskId() {
    val project = projectRule.project
    val firstPath = "${project.basePath!!}/root1"
    val secondPath = "${project.basePath!!}/root2"
    val firstTaskId = createResolveTaskId(project)
    val secondTaskId = createResolveTaskId(project)
    val updaterService = project.getService(GradleSyncStateHolder.SyncStateUpdaterService::class.java)

    try {
      syncStateUpdater.onStart(firstPath, firstTaskId)
      syncStateUpdater.onStart(secondPath, secondTaskId)
      // Rejected overlapping onStart must neither overwrite externalSystemTaskId nor remain in runningTasks.
      assertThat(GradleSyncState.getInstance(project).externalSystemTaskId).isEqualTo(firstTaskId)
      assertThat(updaterService.runningTasks.keys).containsExactly(firstTaskId)

      GradleSyncStateHolder.DataImportListener(project).onImportFailed(firstPath, IllegalStateException("Root 1 import failed"))

      val outputEvents = syncViewEvents.mapNotNull { (buildId, event) ->
        (event as? OutputBuildEvent)?.let { buildId to it }
      }
      assertThat(outputEvents).hasSize(1)
      val (buildId, outputEvent) = outputEvents.single()
      assertThat(buildId).isEqualTo(firstTaskId)
      assertThat(outputEvent.parentId).isEqualTo(firstTaskId)
      assertThat(outputEvent.outputType).isEqualTo(ProcessOutputType.STDERR)
      assertThat(outputEvent.message).isEqualTo("\nFailed to import project structure: Root 1 import failed\n")
    } finally {
      if (updaterService.runningTasks.containsKey(firstTaskId)) {
        syncStateUpdater.onCancel(firstPath, firstTaskId)
      }
      updaterService.stopTrackingTask(secondTaskId)
    }
  }

  @Test
  fun onImportFailed_nullProjectPath_ignoresFailure() {
    val project = projectRule.project

    GradleSyncStateHolder.DataImportListener(project).onImportFailed(null, IllegalStateException("Boom"))

    assertThat(syncViewEvents).isEmpty()
  }

  @Test
  fun onImportFailed_untrackedProjectPath_ignoresFailure() {
    val project = projectRule.project

    GradleSyncStateHolder.DataImportListener(project).onImportFailed("/untracked/path", IllegalStateException("Boom"))

    assertThat(syncViewEvents).isEmpty()
  }

  @Test
  fun partialResolutionDefersSyncFailedUntilImportFinishedAndSkipsProjectCleanup() {
    val project = projectRule.project
    val projectPath = project.basePath!!
    val taskId = createResolveTaskId(project)
    val failedMessages = mutableListOf<String>()
    GradleSyncState.subscribe(
      project,
      object : GradleSyncListenerWithRoot {
        override fun syncFailed(project: Project, errorMessage: String, rootProjectPath: String) {
          failedMessages += errorMessage
        }
      },
      projectRule.testRootDisposable,
    )

    syncStateUpdater.onStart(projectPath, taskId)
    GradleSyncMessages.getInstance(project).report(SyncMessage("Unresolved dependencies", MessageType.ERROR, "Could not find foo:bar"))
    syncStateUpdater.onFailure(projectPath, taskId, partialResolutionException(projectPath))

    val syncState = GradleSyncState.getInstance(project)
    assertThat(syncState.isSyncInProgress).isTrue()
    assertThat(syncState.externalSystemTaskId).isEqualTo(taskId)
    assertThat(syncState.hasActivePartialFailure()).isTrue()
    assertThat(syncState.hasActivePartialFailure(projectPath)).isTrue()
    assertThat(syncState.hasActivePartialFailure("$projectPath/otherRoot")).isFalse()
    assertThat(failedMessages).isEmpty()

    GradleSyncStateHolder.DataImportListener(project).onImportFinished(projectPath)
    dispatchFinishBuildEvent(taskId)

    assertThat(syncState.isSyncInProgress).isFalse()
    assertThat(syncState.lastSyncFailed()).isTrue()
    assertThat(syncState.externalSystemTaskId).isNull()
    assertThat(syncState.hasActivePartialFailure()).isFalse()
    assertThat(syncState.hasActivePartialFailure(projectPath)).isFalse()
    assertThat(failedMessages).containsExactly("Unresolved dependencies")
  }

  @Test
  fun partialResolutionFinishBuildEventFallbackReportsSyncFailed() {
    val project = projectRule.project
    val projectPath = project.basePath!!
    val taskId = createResolveTaskId(project)
    val failedMessages = mutableListOf<String>()
    GradleSyncState.subscribe(
      project,
      object : GradleSyncListenerWithRoot {
        override fun syncFailed(project: Project, errorMessage: String, rootProjectPath: String) {
          failedMessages += errorMessage
        }
      },
      projectRule.testRootDisposable,
    )

    syncStateUpdater.onStart(projectPath, taskId)
    syncStateUpdater.onFailure(projectPath, taskId, partialResolutionException(projectPath))
    dispatchFinishBuildEvent(taskId)

    assertThat(GradleSyncState.getInstance(project).isSyncInProgress).isFalse()
    assertThat(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue()
    assertThat(failedMessages).containsExactly("Gradle sync completed with errors")
  }

  @Test
  fun importCanceledExceptionReportsSyncCancelled() {
    val project = projectRule.project
    val projectPath = project.basePath!!
    val taskId = createResolveTaskId(project)
    var cancelledCount = 0
    var failedCount = 0
    GradleSyncState.subscribe(
      project,
      object : GradleSyncListenerWithRoot {
        override fun syncCancelled(project: Project, rootProjectPath: String) {
          cancelledCount++
        }

        override fun syncFailed(project: Project, errorMessage: String, rootProjectPath: String) {
          failedCount++
        }
      },
      projectRule.testRootDisposable,
    )

    syncStateUpdater.onStart(projectPath, taskId)
    syncStateUpdater.onFailure(projectPath, taskId, ImportCanceledException())
    dispatchFinishBuildEvent(taskId)

    assertThat(cancelledCount).isEqualTo(1)
    assertThat(failedCount).isEqualTo(0)
    assertThat(GradleSyncState.getInstance(project).isSyncInProgress).isFalse()
  }

  @Test
  fun untrackedOverlappingPartialResolutionCleansUpOnFinishBuildEvent() {
    val project = projectRule.project
    // Simulate a multi-root sync triggered directly by IntelliJ (e.g., "Reload All Gradle Projects" or startup refresh, which pass
    // callback = null and therefore have no ProjectSetUpTask).
    val rootA = "${project.basePath!!}/rootA"
    val rootB = "${project.basePath!!}/rootB"
    val taskA = createResolveTaskId(project)
    val taskB = createResolveTaskId(project)

    // Snapshot pre-existing SyncViewManager listeners (e.g., BuildViewProblemsService) to detect leaks.
    val baselineListeners = syncViewListeners.size

    // taskA starts first and is tracked in runningTasks as the active sync.
    syncStateUpdater.onStart(rootA, taskA)
    // taskB overlaps taskA, so it is rejected from runningTasks (untracked).
    syncStateUpdater.onStart(rootB, taskB)
    // taskB hits a partial failure: recorded in partialFailures so ProjectCleanup is skipped.
    // Since taskB is neither in runningTasks nor owned by ProjectSetUpTask, a FinishBuildEvent
    // listener is attached to guarantee cleanup.
    syncStateUpdater.onFailure(rootB, taskB, partialResolutionException(rootB))
    val syncState = GradleSyncState.getInstance(project)
    assertThat(syncState.hasActivePartialFailure()).isTrue()
    assertThat(syncState.hasActivePartialFailure(rootB)).isTrue()
    assertThat(syncState.hasActivePartialFailure(rootA)).isFalse()

    // Finishing taskB must clear partialFailures[taskB] and dispose its FinishBuildEvent listener.
    dispatchFinishBuildEvent(taskB)
    assertThat(syncState.hasActivePartialFailure()).isFalse()
    assertThat(syncState.hasActivePartialFailure(rootB)).isFalse()

    // Finishing tracked taskA must also clean up its listeners, leaving only the baseline ones.
    GradleSyncStateHolder.DataImportListener(project).onImportFinished(rootA)
    dispatchFinishBuildEvent(taskA)
    assertThat(syncViewListeners).hasSize(baselineListeners)
  }

  @Test
  fun partialResolutionImportFailurePreservesImportCrashAndSuppressedPartialFailure() {
    val project = projectRule.project
    val projectPath = project.basePath!!
    val taskId = createResolveTaskId(project)
    val failedMessages = mutableListOf<String>()
    GradleSyncState.subscribe(
      project,
      object : GradleSyncListenerWithRoot {
        override fun syncFailed(project: Project, errorMessage: String, rootProjectPath: String) {
          failedMessages += errorMessage
        }
      },
      projectRule.testRootDisposable,
    )

    val partialFailure = partialResolutionException(projectPath)
    val importCrash = IllegalStateException("Import crashed")
    syncStateUpdater.onStart(projectPath, taskId)
    syncStateUpdater.onFailure(projectPath, taskId, partialFailure)
    GradleSyncStateHolder.DataImportListener(project).onImportFailed(projectPath, importCrash)
    dispatchFinishBuildEvent(taskId)

    assertThat(importCrash.suppressed).asList().containsExactly(partialFailure)
    assertThat(failedMessages).containsExactly("Failed to import project structure")
    assertThat(GradleSyncState.getInstance(project).lastSyncFailed()).isTrue()
  }

  private fun dispatchFinishBuildEvent(taskId: ExternalSystemTaskId, result: EventResult = FailureResultImpl()) {
    val finishEvent = FinishBuildEventImpl(taskId, null, System.currentTimeMillis(), "finished", result)
    syncViewListeners.forEach { it.onEvent(taskId, finishEvent) }
  }

  private fun partialResolutionException(projectPath: String): ExternalSystemPartialResolutionException {
    val projectNode = DataNode(ProjectKeys.PROJECT, ProjectData(GradleConstants.SYSTEM_ID, "project", projectPath, projectPath), null)
    return ExternalSystemPartialResolutionException(projectNode)
  }

  private fun createResolveTaskId(project: Project): ExternalSystemTaskId =
    ExternalSystemTaskId.create(
      GradleConstants.SYSTEM_ID,
      ExternalSystemTaskType.RESOLVE_PROJECT,
      project,
    )
}
