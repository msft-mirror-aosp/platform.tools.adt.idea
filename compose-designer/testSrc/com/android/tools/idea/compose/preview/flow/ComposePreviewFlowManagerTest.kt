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
package com.android.tools.idea.compose.preview.flow

import com.android.testutils.delayUntilCondition
import com.android.tools.idea.compose.PsiComposePreviewElement
import com.android.tools.idea.concurrency.FlowableCollection
import com.android.tools.idea.concurrency.createChildScope
import com.android.tools.idea.editors.build.PsiCodeFileOutOfDateStatusReporter
import com.android.tools.idea.editors.build.RenderingBuildStatus
import com.android.tools.idea.preview.PendingBuildRefresh
import com.android.tools.idea.preview.modes.CommonPreviewModeManager
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.testFramework.IndexingTestUtil
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Rule
import org.junit.Test

class ComposePreviewFlowManagerTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
  private class InterceptingStateFlow(
    private val delegate: MutableStateFlow<RenderingBuildStatus>,
    private val onValueRead: (RenderingBuildStatus) -> Unit = {},
    private val onCollected: (RenderingBuildStatus) -> Unit = {},
  ) : StateFlow<RenderingBuildStatus> {
    override val replayCache: List<RenderingBuildStatus>
      get() = delegate.replayCache

    override val value: RenderingBuildStatus
      get() {
        val current = delegate.value
        onValueRead(current)
        return current
      }

    override suspend fun collect(collector: FlowCollector<RenderingBuildStatus>): Nothing {
      delegate.collect { status ->
        collector.emit(status)
        onCollected(status)
      }
    }
  }

  private fun CoroutineScope.initializeFlows(
    disposable: Disposable,
    psiFilePointer: SmartPsiElementPointer<PsiFile>,
    buildStatusFlow: StateFlow<RenderingBuildStatus>,
    pendingBuildRefresh: PendingBuildRefresh,
    requestRefresh: () -> Unit,
    invalidate: () -> Unit = {},
    invalidateAfterPendingBuildRefresh: () -> Unit = invalidate,
    updateVisibilityAndNotifications: () -> Unit = {},
  ) {
    ComposePreviewFlowManager().run {
      initializeFlows(
        disposable = disposable,
        previewModeManager = CommonPreviewModeManager(),
        psiCodeFileOutOfDateStatusReporter = PsiCodeFileOutOfDateStatusReporter.getInstance(projectRule.project),
        psiFilePointer = psiFilePointer,
        invalidate = invalidate,
        requestRefresh = requestRefresh,
        requestFastPreviewRefresh = {},
        restorePreviousMode = {},
        buildStatusFlow = buildStatusFlow,
        updateVisibilityAndNotifications = updateVisibilityAndNotifications,
        previewElementsFlow = MutableStateFlow<FlowableCollection<PsiComposePreviewElement>>(FlowableCollection.Uninitialized),
        buildSucceededFlow = MutableStateFlow(0L),
        pendingBuildRefresh = pendingBuildRefresh,
        invalidateAfterPendingBuildRefresh = invalidateAfterPendingBuildRefresh,
      )
    }
  }

  private suspend fun disposeFlowScope(flowScope: CoroutineScope, disposable: Disposable) {
    withContext(NonCancellable) {
      try {
        flowScope.coroutineContext.job.cancelAndJoin()
      } finally {
        Disposer.dispose(disposable)
      }
    }
  }

  /**
   * Publishes [DumbService.DumbModeListener.exitDumbMode] until a single event is observed on [visibilityUpdates], confirming
   * `smartModeFlow` is subscribed without leaving extra in-flight events queued.
   */
  private suspend fun publishExitDumbModeUntilObserved(visibilityUpdates: Channel<Unit>) {
    withTimeout(10.seconds) {
      while (true) {
        withContext(Dispatchers.EDT) { projectRule.project.messageBus.syncPublisher(DumbService.DUMB_MODE).exitDumbMode() }
        if (withTimeoutOrNull(2.seconds) { visibilityUpdates.receive() } != null) {
          break
        }
      }
    }
  }

  @Test
  fun smartModeExitWhileBuildingDefersRefreshUntilBuildStatusReady() = runBlocking {
    val psiFile = runWriteActionAndWait { projectRule.fixture.addFileToProject("src/Test.kt", "fun test() {}") }
    IndexingTestUtil.waitUntilIndexesAreReady(projectRule.project)
    val psiFilePointer = runReadAction { SmartPointerManager.createPointer(psiFile) }
    val disposable = Disposer.newDisposable(projectRule.testRootDisposable, "flowManager")
    val flowScope = createChildScope()

    try {
      val delegate = MutableStateFlow<RenderingBuildStatus>(RenderingBuildStatus.Building)
      val outOfDateCollected = CountDownLatch(1)
      val buildStatusFlow =
        InterceptingStateFlow(
          delegate = delegate,
          onCollected = { status ->
            if (status == RenderingBuildStatus.OutOfDate.Code) {
              outOfDateCollected.countDown()
            }
          },
        )
      val pendingBuildRefresh = PendingBuildRefresh()
      val invalidateCount = AtomicInteger(0)
      val refreshCount = AtomicInteger(0)
      val visibilityUpdates = Channel<Unit>(Channel.UNLIMITED)

      flowScope.initializeFlows(
        disposable = disposable,
        psiFilePointer = psiFilePointer,
        buildStatusFlow = buildStatusFlow,
        pendingBuildRefresh = pendingBuildRefresh,
        requestRefresh = { refreshCount.incrementAndGet() },
        invalidate = { invalidateCount.incrementAndGet() },
        updateVisibilityAndNotifications = { visibilityUpdates.trySend(Unit) },
      )

      withTimeout(5.seconds) { delegate.subscriptionCount.first { it > 0 } }
      publishExitDumbModeUntilObserved(visibilityUpdates)

      assertThat(pendingBuildRefresh.isPending()).isTrue()
      assertThat(invalidateCount.get()).isEqualTo(0)
      assertThat(refreshCount.get()).isEqualTo(0)

      // Transitioning to Ready should consume the deferred refresh and trigger exactly one refresh.
      delegate.value = RenderingBuildStatus.Ready
      delayUntilCondition(50, timeout = 5.seconds) { refreshCount.get() == 1 }
      assertThat(invalidateCount.get()).isEqualTo(1)
      assertThat(pendingBuildRefresh.isPending()).isFalse()

      // Subsequent renderable transitions should be observed without re-triggering refresh once consumed.
      delegate.value = RenderingBuildStatus.OutOfDate.Code
      assertThat(outOfDateCollected.await(5, TimeUnit.SECONDS)).isTrue()
      assertThat(refreshCount.get()).isEqualTo(1)
    } finally {
      disposeFlowScope(flowScope, disposable)
    }
  }

  @Test
  fun smartModeExitRecoversWhenBuildBecomesReadyDuringMark() = runBlocking {
    val psiFile = runWriteActionAndWait { projectRule.fixture.addFileToProject("src/TestConcurrentReady.kt", "fun test() {}") }
    IndexingTestUtil.waitUntilIndexesAreReady(projectRule.project)
    val psiFilePointer = runReadAction { SmartPointerManager.createPointer(psiFile) }
    val disposable = Disposer.newDisposable(projectRule.testRootDisposable, "flowManager")
    val flowScope = createChildScope()

    try {
      val delegate = MutableStateFlow<RenderingBuildStatus>(RenderingBuildStatus.Building)
      val pendingBuildRefresh = PendingBuildRefresh()
      val invalidateCount = AtomicInteger(0)
      val invalidateAfterPendingCount = AtomicInteger(0)
      val refreshCount = AtomicInteger(0)
      val simulateRace = AtomicBoolean(false)
      val raceTriggered = AtomicBoolean(false)
      val readyCollected = CountDownLatch(1)
      val visibilityUpdates = Channel<Unit>(Channel.UNLIMITED)
      val buildStatusFlow =
        InterceptingStateFlow(
          delegate = delegate,
          onValueRead = { status ->
            if (status == RenderingBuildStatus.Building && simulateRace.compareAndSet(true, false)) {
              // Simulate buildStatusFlow transitioning to Ready and its collector observing Ready
              // before PendingBuildRefresh arms the pending flag, so only deferUntilReady's
              // post-write re-read recovers the refresh.
              delegate.value = RenderingBuildStatus.Ready
              assertThat(readyCollected.await(5, TimeUnit.SECONDS)).isTrue()
              raceTriggered.set(true)
            }
          },
          onCollected = { status ->
            if (status == RenderingBuildStatus.Ready && !pendingBuildRefresh.isPending()) {
              readyCollected.countDown()
            }
          },
        )

      flowScope.initializeFlows(
        disposable = disposable,
        psiFilePointer = psiFilePointer,
        buildStatusFlow = buildStatusFlow,
        pendingBuildRefresh = pendingBuildRefresh,
        requestRefresh = { refreshCount.incrementAndGet() },
        invalidate = { invalidateCount.incrementAndGet() },
        invalidateAfterPendingBuildRefresh = { invalidateAfterPendingCount.incrementAndGet() },
        updateVisibilityAndNotifications = { visibilityUpdates.trySend(Unit) },
      )

      withTimeout(5.seconds) { delegate.subscriptionCount.first { it > 0 } }

      // Confirm smartModeFlow is subscribed before triggering the single race event.
      publishExitDumbModeUntilObserved(visibilityUpdates)
      while (visibilityUpdates.tryReceive().isSuccess) {}
      pendingBuildRefresh.clearForTest()
      simulateRace.set(true)

      withContext(Dispatchers.EDT) { projectRule.project.messageBus.syncPublisher(DumbService.DUMB_MODE).exitDumbMode() }

      delayUntilCondition(50, timeout = 5.seconds) { raceTriggered.get() && refreshCount.get() > 0 }
      assertThat(invalidateCount.get()).isEqualTo(0)
      assertThat(invalidateAfterPendingCount.get()).isEqualTo(1)
      assertThat(refreshCount.get()).isEqualTo(1)
      assertThat(pendingBuildRefresh.isPending()).isFalse()
    } finally {
      disposeFlowScope(flowScope, disposable)
    }
  }

  @Test
  fun buildStatusReadyWithoutPendingRefreshDoesNotTriggerRefresh() = runBlocking {
    val psiFile = runWriteActionAndWait { projectRule.fixture.addFileToProject("src/TestReady.kt", "fun test() {}") }
    IndexingTestUtil.waitUntilIndexesAreReady(projectRule.project)
    val psiFilePointer = runReadAction { SmartPointerManager.createPointer(psiFile) }
    val disposable = Disposer.newDisposable(projectRule.testRootDisposable, "flowManager")
    val flowScope = createChildScope()

    try {
      val delegate = MutableStateFlow<RenderingBuildStatus>(RenderingBuildStatus.Ready)
      val readyCollected = CountDownLatch(1)
      val buildStatusFlow =
        InterceptingStateFlow(
          delegate = delegate,
          onCollected = { status ->
            if (status == RenderingBuildStatus.Ready) {
              readyCollected.countDown()
            }
          },
        )
      val pendingBuildRefresh = PendingBuildRefresh()
      val invalidateCount = AtomicInteger(0)
      val refreshCount = AtomicInteger(0)

      flowScope.initializeFlows(
        disposable = disposable,
        psiFilePointer = psiFilePointer,
        buildStatusFlow = buildStatusFlow,
        pendingBuildRefresh = pendingBuildRefresh,
        requestRefresh = { refreshCount.incrementAndGet() },
        invalidate = { invalidateCount.incrementAndGet() },
      )

      assertThat(readyCollected.await(5, TimeUnit.SECONDS)).isTrue()
      assertThat(invalidateCount.get()).isEqualTo(0)
      assertThat(refreshCount.get()).isEqualTo(0)
      assertThat(pendingBuildRefresh.isPending()).isFalse()
    } finally {
      disposeFlowScope(flowScope, disposable)
    }
  }

  @Test
  fun pendingRefreshSkippedWhileNeedsBuildTriggersOnceReady() = runBlocking {
    val psiFile = runWriteActionAndWait { projectRule.fixture.addFileToProject("src/TestNeedsBuild.kt", "fun test() {}") }
    IndexingTestUtil.waitUntilIndexesAreReady(projectRule.project)
    val psiFilePointer = runReadAction { SmartPointerManager.createPointer(psiFile) }
    val disposable = Disposer.newDisposable(projectRule.testRootDisposable, "flowManager")
    val flowScope = createChildScope()

    try {
      val delegate = MutableStateFlow<RenderingBuildStatus>(RenderingBuildStatus.NeedsBuild)
      val buildingCollected = CountDownLatch(1)
      val buildStatusFlow =
        InterceptingStateFlow(
          delegate = delegate,
          onCollected = { status ->
            if (status == RenderingBuildStatus.Building) {
              buildingCollected.countDown()
            }
          },
        )
      val pendingBuildRefresh = PendingBuildRefresh()
      assertThat(pendingBuildRefresh.prepareRefresh { RenderingBuildStatus.NeedsBuild })
        .isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
      val invalidateCount = AtomicInteger(0)
      val invalidateAfterPendingCount = AtomicInteger(0)
      val refreshCount = AtomicInteger(0)

      flowScope.initializeFlows(
        disposable = disposable,
        psiFilePointer = psiFilePointer,
        buildStatusFlow = buildStatusFlow,
        pendingBuildRefresh = pendingBuildRefresh,
        requestRefresh = { refreshCount.incrementAndGet() },
        invalidate = { invalidateCount.incrementAndGet() },
        invalidateAfterPendingBuildRefresh = { invalidateAfterPendingCount.incrementAndGet() },
      )

      withTimeout(5.seconds) { delegate.subscriptionCount.first { it > 0 } }
      delegate.value = RenderingBuildStatus.Building
      assertThat(buildingCollected.await(5, TimeUnit.SECONDS)).isTrue()
      assertThat(invalidateCount.get()).isEqualTo(0)
      assertThat(invalidateAfterPendingCount.get()).isEqualTo(0)
      assertThat(refreshCount.get()).isEqualTo(0)
      assertThat(pendingBuildRefresh.isPending()).isTrue()

      delegate.value = RenderingBuildStatus.Ready
      delayUntilCondition(50, timeout = 5.seconds) { refreshCount.get() == 1 }
      assertThat(invalidateCount.get()).isEqualTo(0)
      assertThat(invalidateAfterPendingCount.get()).isEqualTo(1)
      assertThat(pendingBuildRefresh.isPending()).isFalse()
    } finally {
      disposeFlowScope(flowScope, disposable)
    }
  }

  @Test
  fun buildStatusNeedsBuildUpdatesVisibilityAndNotifications() = runBlocking {
    val psiFile = runWriteActionAndWait { projectRule.fixture.addFileToProject("src/TestNeedsBuildNotify.kt", "fun test() {}") }
    IndexingTestUtil.waitUntilIndexesAreReady(projectRule.project)
    val psiFilePointer = runReadAction { SmartPointerManager.createPointer(psiFile) }
    val disposable = Disposer.newDisposable(projectRule.testRootDisposable, "flowManager")
    val flowScope = createChildScope()

    try {
      val delegate = MutableStateFlow<RenderingBuildStatus>(RenderingBuildStatus.NotReady)
      val needsBuildCollected = CountDownLatch(1)
      val buildStatusFlow =
        InterceptingStateFlow(
          delegate = delegate,
          onCollected = { status ->
            if (status == RenderingBuildStatus.NeedsBuild) {
              needsBuildCollected.countDown()
            }
          },
        )
      val pendingBuildRefresh = PendingBuildRefresh()
      val visibilityUpdates = AtomicInteger(0)

      flowScope.initializeFlows(
        disposable = disposable,
        psiFilePointer = psiFilePointer,
        buildStatusFlow = buildStatusFlow,
        pendingBuildRefresh = pendingBuildRefresh,
        requestRefresh = {},
        updateVisibilityAndNotifications = { visibilityUpdates.incrementAndGet() },
      )

      withTimeout(5.seconds) { delegate.subscriptionCount.first { it > 0 } }
      delegate.value = RenderingBuildStatus.NeedsBuild
      assertThat(needsBuildCollected.await(5, TimeUnit.SECONDS)).isTrue()
      delayUntilCondition(50, timeout = 5.seconds) { visibilityUpdates.get() >= 1 }
      assertThat(visibilityUpdates.get()).isAtLeast(1)
      assertThat(pendingBuildRefresh.isPending()).isFalse()
    } finally {
      disposeFlowScope(flowScope, disposable)
    }
  }
}
