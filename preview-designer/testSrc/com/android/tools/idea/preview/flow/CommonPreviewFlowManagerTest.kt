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
package com.android.tools.idea.preview.flow

import com.android.testutils.delayUntilCondition
import com.android.tools.idea.concurrency.FlowableCollection
import com.android.tools.idea.concurrency.asCollection
import com.android.tools.idea.concurrency.createChildScope
import com.android.tools.idea.editors.build.PsiCodeFileOutOfDateStatusReporter
import com.android.tools.idea.preview.PsiTestPreviewElement
import com.android.tools.idea.preview.modes.CommonPreviewModeManager
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.util.Disposer
import com.intellij.psi.SmartPointerManager
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test

class CommonPreviewFlowManagerTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  @Test
  fun buildSucceededFlowReinstantiatesPreviewsWithoutOverlayInvalidation() = runBlocking {
    val psiFile = runWriteActionAndWait {
      projectRule.fixture.addFileToProject("src/Test.kt", "fun test() {}")
    }
    val psiFilePointer = runReadAction { SmartPointerManager.createPointer(psiFile) }
    val disposable = Disposer.newDisposable(projectRule.testRootDisposable, "flowManager")
    val flowScope = createChildScope()

    try {
      val templateElement = PsiTestPreviewElement(displayName = "Template", methodFqn = "TestKt.MyOrdersPreview")
      val preBuildFallback = PsiTestPreviewElement(displayName = "Fallback", methodFqn = "Fallback.MyOrdersPreview")
      val state0 = PsiTestPreviewElement(displayName = "state 0", methodFqn = "TestKt.MyOrdersPreview#0")
      val state1 = PsiTestPreviewElement(displayName = "state 1", methodFqn = "TestKt.MyOrdersPreview#1")

      val buildCompleted = AtomicBoolean(false)
      val refreshCount = AtomicInteger(0)
      val buildSucceededFlow = MutableStateFlow(0L)
      val previewElementsFlow =
        MutableStateFlow<FlowableCollection<PsiTestPreviewElement>>(FlowableCollection.Present(listOf(templateElement)))
      val flowManager = CommonPreviewFlowManager<PsiTestPreviewElement>()

      flowManager.run {
        flowScope.initializeFlows(
          disposable = disposable,
          previewModeManager = CommonPreviewModeManager(),
          psiCodeFileOutOfDateStatusReporter = PsiCodeFileOutOfDateStatusReporter.getInstance(projectRule.project),
          psiFilePointer = psiFilePointer,
          invalidate = {},
          requestRefresh = { refreshCount.incrementAndGet() },
          isFastPreviewAvailable = { false },
          requestFastPreviewRefresh = {},
          restorePreviousMode = {},
          previewElementsFlow = previewElementsFlow,
          buildSucceededFlow = buildSucceededFlow,
        ) { input ->
          input.map {
            if (buildCompleted.get()) {
              FlowableCollection.Present(listOf(state0, state1))
            } else {
              FlowableCollection.Present(listOf(preBuildFallback))
            }
          }
        }
      }

      delayUntilCondition(100, timeout = 10.seconds) {
        flowManager.toRenderPreviewElementsFlow.value.asCollection().map { it.displaySettings.name } == listOf("Fallback") &&
          refreshCount.get() == 1
      }
      flowManager.updateRenderedPreviews(listOf(preBuildFallback))
      val refreshesBeforeBuild = refreshCount.get()

      // Simulate a build finishing without touching ModuleClassLoaderOverlays or previewElementsFlow.
      buildCompleted.set(true)
      buildSucceededFlow.value = 1L

      delayUntilCondition(100, timeout = 10.seconds) {
        flowManager.toRenderPreviewElementsFlow.value.asCollection().map { it.displaySettings.name } == listOf("state 0", "state 1")
      }
      delayUntilCondition(100, timeout = 10.seconds) { refreshCount.get() > refreshesBeforeBuild }
      assertThat(flowManager.toRenderPreviewElementsFlow.value.asCollection().map { it.displaySettings.name })
        .containsExactly("state 0", "state 1")
        .inOrder()
    } finally {
      withContext(NonCancellable) {
        try {
          flowScope.coroutineContext.job.cancelAndJoin()
        } finally {
          Disposer.dispose(disposable)
        }
      }
    }
  }
}
