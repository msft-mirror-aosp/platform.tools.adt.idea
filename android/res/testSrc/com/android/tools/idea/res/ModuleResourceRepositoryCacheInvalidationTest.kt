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
package com.android.tools.idea.res

import com.android.resources.ResourceType
import com.android.testutils.waitForCondition
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.waitForPendingInvalidations
import com.android.tools.idea.testing.waitForUpdates
import com.google.common.truth.Truth.assertThat
import com.intellij.codeInsight.completion.CompletionPhase
import com.intellij.codeInsight.completion.impl.CompletionServiceImpl
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteActionListener
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.EDT
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.kotlin.analysis.api.KaPlatformInterface
import org.jetbrains.kotlin.analysis.api.platform.analysisMessageBus
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEventListener
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModuleOutOfBlockModificationEvent
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.util.toKaModulesForModificationEvents
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@RunWith(JUnit4::class)
class ModuleResourceRepositoryCacheInvalidationTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  private data class ObservedWriteAction(val actionName: String, val ranOnEdt: Boolean)

  private data class ObservedInvalidations(val writeActions: List<ObservedWriteAction>, val publishedKaModules: List<KaModule>)

  private fun createModuleRepository(): Pair<ModuleResourceRepository, ResourceFolderRepository> {
    val resFile =
      projectRule.fixture.addFileToProject(
        "res/values/strings.xml",
        "<resources><string name=\"hello\">Hello</string></resources>",
      )
    val resDir: VirtualFile = resFile.virtualFile.parent.parent
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val repo = ModuleResourceRepository.createForTest(facet, listOf(resDir))
    val childRepo = repo.leafResourceRepositories.filterIsInstance<ResourceFolderRepository>().single()
    return repo to childRepo
  }

  @OptIn(KaPlatformInterface::class)
  private fun recordInvalidations(trigger: () -> Unit): ObservedInvalidations {
    // Drain any queued events from fixture setup before observing.
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val observed = CopyOnWriteArrayList<ObservedWriteAction>()
    ApplicationManagerEx.getApplicationEx()
      .addWriteActionListener(
        object : WriteActionListener {
          override fun writeActionStarted(action: Class<*>) {
            if (action.name.startsWith("com.android.tools.idea.res.ModuleResource")) {
              observed.add(ObservedWriteAction(action.name, EDT.isCurrentThreadEdt()))
            }
          }
        },
        projectRule.testRootDisposable,
      )
    val publishedKaModules = CopyOnWriteArrayList<KaModule>()
    projectRule.project.analysisMessageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        KotlinModificationEvent.TOPIC,
        KotlinModificationEventListener { event ->
          if (event is KotlinModuleOutOfBlockModificationEvent) {
            publishedKaModules.add(event.module)
          }
        },
      )

    // Hold a read lock while firing the burst so no write action can start until all invalidations are queued.
    runReadAction(trigger)

    waitForCondition(5, TimeUnit.SECONDS) { observed.isNotEmpty() }
    ModuleResourceKotlinCacheInvalidator.getInstance(projectRule.project).waitForPendingInvalidations(5, TimeUnit.SECONDS)
    // Drain the EDT event queue so any uncoalesced invokeLater write actions also execute.
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    return ObservedInvalidations(observed.toList(), publishedKaModules.toList())
  }

  @Test
  fun burstInvalidateCacheCoalescesIntoSingleBackgroundWriteAction() {
    val (repo, _) = createModuleRepository()
    val expectedKaModules = runReadAction { projectRule.module.toKaModulesForModificationEvents().distinct() }
    assertThat(expectedKaModules).isNotEmpty()

    val observed = recordInvalidations { repeat(10) { repo.invalidateCache() } }

    assertThat(observed.writeActions).hasSize(1)
    assertThat(observed.writeActions.single().ranOnEdt).isFalse()
    assertThat(observed.publishedKaModules).containsExactlyElementsIn(expectedKaModules)
  }

  @Test
  fun burstTypedInvalidateCacheCoalescesIntoSingleBackgroundWriteAction() {
    val (repo, childRepo) = createModuleRepository()
    val expectedKaModules = runReadAction { projectRule.module.toKaModulesForModificationEvents().distinct() }
    assertThat(expectedKaModules).isNotEmpty()

    val observed = recordInvalidations { repeat(10) { repo.invalidateCache(childRepo, ResourceType.STRING) } }

    assertThat(observed.writeActions).hasSize(1)
    assertThat(observed.writeActions.single().ranOnEdt).isFalse()
    assertThat(observed.publishedKaModules).containsExactlyElementsIn(expectedKaModules)
  }

  @OptIn(KaPlatformInterface::class)
  @Test
  fun waitForUpdatesOnEdtDrainsPendingKotlinInvalidations() {
    val (repo, _) = createModuleRepository()
    val expectedKaModules = runReadAction { projectRule.module.toKaModulesForModificationEvents().distinct() }
    assertThat(expectedKaModules).isNotEmpty()

    val publishedKaModules = CopyOnWriteArrayList<KaModule>()
    projectRule.project.analysisMessageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        KotlinModificationEvent.TOPIC,
        KotlinModificationEventListener { event ->
          if (event is KotlinModuleOutOfBlockModificationEvent) {
            publishedKaModules.add(event.module)
          }
        },
      )

    runInEdtAndWait {
      repo.invalidateCache()
      waitForUpdates(repo, 5, TimeUnit.SECONDS)
    }

    assertThat(publishedKaModules).containsExactlyElementsIn(expectedKaModules)
  }

  @OptIn(KaPlatformInterface::class)
  @Test
  fun waitForPendingInvalidationsOnEdtPumpsEdtEventsWhileWaitingForBackgroundFlush() {
    val expectedKaModules = runReadAction { projectRule.module.toKaModulesForModificationEvents().distinct() }
    assertThat(expectedKaModules).isNotEmpty()

    val publishedKaModules = CopyOnWriteArrayList<KaModule>()
    projectRule.project.analysisMessageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        KotlinModificationEvent.TOPIC,
        KotlinModificationEventListener { event ->
          if (event is KotlinModuleOutOfBlockModificationEvent) {
            publishedKaModules.add(event.module)
          }
        },
      )

    val edtEventRan = CountDownLatch(1)
    val intercepted = AtomicBoolean(false)
    ApplicationManagerEx.getApplicationEx()
      .addWriteActionListener(
        object : WriteActionListener {
          override fun writeActionStarted(action: Class<*>) {
            if (
              !EDT.isCurrentThreadEdt() &&
                action.name.startsWith("com.android.tools.idea.res.ModuleResource") &&
                intercepted.compareAndSet(false, true)
            ) {
              // Simulate a background write action waiting on a lock-free EDT event (e.g. TransferredWriteActionEvent).
              SwingUtilities.invokeLater { edtEventRan.countDown() }
              assertThat(edtEventRan.await(5, TimeUnit.SECONDS)).isTrue()
            }
          }
        },
        projectRule.testRootDisposable,
      )

    val invalidator = ModuleResourceKotlinCacheInvalidator.getInstance(projectRule.project)
    runInEdtAndWait {
      invalidator.schedule(projectRule.module)
      invalidator.waitForPendingInvalidations(2, TimeUnit.SECONDS)
    }

    assertThat(intercepted.get()).isTrue()
    assertThat(edtEventRan.count).isEqualTo(0L)
    assertThat(publishedKaModules).containsExactlyElementsIn(expectedKaModules)
  }

  @OptIn(KaPlatformInterface::class)
  @Test
  fun disposedModuleIsIgnoredWithoutSchedulingWriteAction() {
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val observed = CopyOnWriteArrayList<ObservedWriteAction>()
    ApplicationManagerEx.getApplicationEx()
      .addWriteActionListener(
        object : WriteActionListener {
          override fun writeActionStarted(action: Class<*>) {
            if (action.name.startsWith("com.android.tools.idea.res.ModuleResource")) {
              observed.add(ObservedWriteAction(action.name, EDT.isCurrentThreadEdt()))
            }
          }
        },
        projectRule.testRootDisposable,
      )
    val publishedKaModules = CopyOnWriteArrayList<KaModule>()
    projectRule.project.analysisMessageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        KotlinModificationEvent.TOPIC,
        KotlinModificationEventListener { event ->
          if (event is KotlinModuleOutOfBlockModificationEvent) {
            publishedKaModules.add(event.module)
          }
        },
      )

    val disposedModule = mock(Module::class.java)
    `when`(disposedModule.isDisposed).thenReturn(true)
    val invalidator = ModuleResourceKotlinCacheInvalidator.getInstance(projectRule.project)

    invalidator.schedule(disposedModule)
    invalidator.waitForPendingInvalidations(5, TimeUnit.SECONDS)

    assertThat(observed).isEmpty()
    assertThat(publishedKaModules).isEmpty()
  }

  @Test
  fun cancelledScopeBeforeScheduleDoesNotHangWaiters() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    scope.cancel()
    val invalidator = ModuleResourceKotlinCacheInvalidator(projectRule.project, scope)

    invalidator.schedule(projectRule.module)
    invalidator.waitForPendingInvalidations(5, TimeUnit.SECONDS)
  }

  @Test
  fun cancelledScopeBeforeFlushStartsCleansUpAndUnblocksWaiters() {
    val queuedTasks = CopyOnWriteArrayList<Runnable>()
    val pausedDispatcher =
      object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
          queuedTasks.add(block)
        }
      }
    val scope = CoroutineScope(SupervisorJob() + pausedDispatcher)
    val invalidator = ModuleResourceKotlinCacheInvalidator(projectRule.project, scope)

    invalidator.schedule(projectRule.module)
    assertThat(queuedTasks).hasSize(1)
    // Cancel before the dispatched coroutine body starts; running the task completes the cancelled Job without entering flush().
    scope.cancel()
    queuedTasks.forEach(Runnable::run)

    invalidator.waitForPendingInvalidations(5, TimeUnit.SECONDS)
  }

  @OptIn(KaPlatformInterface::class)
  @Test
  fun exceptionForOneModuleDoesNotPreventInvalidatingOtherModulesInBatch() {
    val expectedKaModules = runReadAction { projectRule.module.toKaModulesForModificationEvents().distinct() }
    assertThat(expectedKaModules).isNotEmpty()

    val publishedKaModules = CopyOnWriteArrayList<KaModule>()
    projectRule.project.analysisMessageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        KotlinModificationEvent.TOPIC,
        KotlinModificationEventListener { event ->
          if (event is KotlinModuleOutOfBlockModificationEvent) {
            publishedKaModules.add(event.module)
          }
        },
      )

    val loggedThrowables = CopyOnWriteArrayList<Throwable>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val invalidator = ModuleResourceKotlinCacheInvalidator(projectRule.project, scope)
      val flushAttempts = AtomicInteger(0)
      val throwingModule = mock(Module::class.java)
      `when`(throwingModule.name).thenReturn("throwing-module")
      `when`(throwingModule.isDisposed).thenAnswer {
        if (ApplicationManager.getApplication().isWriteAccessAllowed) {
          flushAttempts.incrementAndGet()
          throw IllegalStateException("simulated module invalidation failure")
        }
        false
      }

      LoggedErrorProcessor.executeWith<RuntimeException>(
        object : LoggedErrorProcessor() {
          override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
            t?.let(loggedThrowables::add)
            return Action.NONE
          }
        }
      ) {
        // Hold a read lock so both modules land in the same flush batch.
        runReadAction {
          invalidator.schedule(throwingModule)
          invalidator.schedule(projectRule.module)
        }
        invalidator.waitForPendingInvalidations(5, TimeUnit.SECONDS)
      }

      assertThat(flushAttempts.get()).isEqualTo(1)
      assertThat(loggedThrowables).hasSize(1)
      assertThat(loggedThrowables.single()).isInstanceOf(IllegalStateException::class.java)
      assertThat(publishedKaModules).containsExactlyElementsIn(expectedKaModules)
    } finally {
      scope.cancel()
    }
  }

  @OptIn(KaPlatformInterface::class)
  @Suppress("UnstableApiUsage")
  @Test
  fun invalidationDefersWhileCompletionIsRunningAndFlushesWhenIdle() {
    val resFile =
      projectRule.fixture.addFileToProject(
        "res/values/strings.xml",
        "<resources><string name=\"hello\">Hello</string></resources>",
      )
    projectRule.fixture.configureFromExistingVirtualFile(resFile.virtualFile)
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val repo = ModuleResourceRepository.createForTest(facet, listOf(resFile.virtualFile.parent.parent))
    val expectedKaModules = runReadAction { projectRule.module.toKaModulesForModificationEvents().distinct() }
    assertThat(expectedKaModules).isNotEmpty()

    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val observed = CopyOnWriteArrayList<ObservedWriteAction>()
    ApplicationManagerEx.getApplicationEx()
      .addWriteActionListener(
        object : WriteActionListener {
          override fun writeActionStarted(action: Class<*>) {
            if (action.name.startsWith("com.android.tools.idea.res.ModuleResource")) {
              observed.add(ObservedWriteAction(action.name, EDT.isCurrentThreadEdt()))
            }
          }
        },
        projectRule.testRootDisposable,
      )
    val publishedKaModules = CopyOnWriteArrayList<KaModule>()
    projectRule.project.analysisMessageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        KotlinModificationEvent.TOPIC,
        KotlinModificationEventListener { event ->
          if (event is KotlinModuleOutOfBlockModificationEvent) {
            publishedKaModules.add(event.module)
          }
        },
      )

    val invalidator = ModuleResourceKotlinCacheInvalidator.getInstance(projectRule.project)
    try {
      runInEdtAndWait {
        CompletionServiceImpl.setCompletionPhase(CompletionPhase.CommittingDocuments.create(projectRule.fixture.editor, null))
      }

      repo.invalidateCache()
      assertThat(invalidator.hasPendingInvalidations()).isTrue()

      // Give the background flush coroutine a chance to run and park on CompletionPhaseListener.
      Thread.sleep(100)
      runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

      assertThat(observed).isEmpty()
      assertThat(publishedKaModules).isEmpty()
      assertThat(invalidator.hasPendingInvalidations()).isTrue()

      runInEdtAndWait { CompletionServiceImpl.setCompletionPhase(CompletionPhase.NoCompletion) }

      invalidator.waitForPendingInvalidations(5, TimeUnit.SECONDS)
      runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

      assertThat(observed).hasSize(1)
      assertThat(observed.single().ranOnEdt).isFalse()
      assertThat(publishedKaModules).containsExactlyElementsIn(expectedKaModules)
    } finally {
      runInEdtAndWait { CompletionServiceImpl.setCompletionPhase(CompletionPhase.NoCompletion) }
    }
  }
}
