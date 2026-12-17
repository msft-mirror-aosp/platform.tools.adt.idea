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
package com.android.tools.idea.preview

import com.android.testutils.delayUntilCondition
import com.android.tools.idea.projectsystem.ProjectSystemBuildManager
import com.android.tools.idea.projectsystem.TestProjectSystem
import com.android.tools.idea.rendering.BuildTargetReference
import com.android.tools.idea.rendering.tokens.FakeBuildSystemFilePreviewServices
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.util.Disposer
import com.intellij.psi.SmartPointerManager
import com.intellij.testFramework.runInEdtAndWait
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.jetbrains.android.uipreview.ModuleClassLoaderOverlays
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class PreviewBuildListenersManagerTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  private val buildSystemServices = FakeBuildSystemFilePreviewServices()

  @Before
  fun setUp() {
    runInEdtAndWait { TestProjectSystem(projectRule.project).useInTests() }
    buildSystemServices.register(projectRule.testRootDisposable)
  }

  @Test
  fun buildSucceededWithoutOverlayInvalidationIncrementsDuringInitialSetupWithoutInvalidatingOverlays() = runBlocking {
    val psiFile = runWriteActionAndWait { projectRule.fixture.addFileToProject("src/Test.kt", "fun test() {}") }
    val psiFilePointer = runReadAction { SmartPointerManager.createPointer(psiFile) }
    val buildTargetReference = BuildTargetReference.from(psiFile)!!
    val overlays = ModuleClassLoaderOverlays.getInstance(buildTargetReference)
    val overlayNotifications = ModuleClassLoaderOverlays.NotificationManager.getInstance(projectRule.project)
    val tempOverlayDir = Files.createTempDirectory("overlayTest")
    val disposable = Disposer.newDisposable(projectRule.testRootDisposable, "listener")

    try {
      // Compile before setting up the listener so buildSucceeded runs before startedListening.
      buildSystemServices.simulateArtifactBuild(ProjectSystemBuildManager.BuildStatus.SUCCESS)
      overlays.pushOverlayPath(tempOverlayDir)
      assertThat(overlays.state.paths).isNotEmpty()
      val overlayModCountBeforeSetup = overlayNotifications.modificationFlow.value

      val invalidateCount = AtomicInteger(0)
      val refreshCount = AtomicInteger(0)
      val manager =
        PreviewBuildListenersManager(
          isFastPreviewSupported = true,
          invalidate = { invalidateCount.incrementAndGet() },
          refresh = { refreshCount.incrementAndGet() },
        )

      manager.setupPreviewBuildListeners(disposable, psiFilePointer)
      delayUntilCondition(100, timeout = 10.seconds) { manager.buildListenerSetupFinished }

      assertThat(manager.buildSucceededWithoutOverlayInvalidationFlow.value).isEqualTo(1L)
      assertThat(overlays.state.paths).isNotEmpty()
      assertThat(overlayNotifications.modificationFlow.value).isEqualTo(overlayModCountBeforeSetup)
      assertThat(invalidateCount.get()).isEqualTo(1)
      assertThat(refreshCount.get()).isEqualTo(1)
    } finally {
      Disposer.dispose(disposable)
      overlays.invalidateOverlayPaths()
      Files.deleteIfExists(tempOverlayDir)
    }
  }

  @Test
  fun subsequentBuildInvalidatesOverlaysWithoutEmittingFallbackFlow() = runBlocking {
    val psiFile = runWriteActionAndWait { projectRule.fixture.addFileToProject("src/Test2.kt", "fun test() {}") }
    val psiFilePointer = runReadAction { SmartPointerManager.createPointer(psiFile) }
    val buildTargetReference = BuildTargetReference.from(psiFile)!!
    val overlays = ModuleClassLoaderOverlays.getInstance(buildTargetReference)
    val overlayNotifications = ModuleClassLoaderOverlays.NotificationManager.getInstance(projectRule.project)
    val tempOverlayDir = Files.createTempDirectory("overlayTest2")
    val disposable = Disposer.newDisposable(projectRule.testRootDisposable, "listener")

    try {
      val manager = PreviewBuildListenersManager(isFastPreviewSupported = true, invalidate = {}, refresh = {})

      manager.setupPreviewBuildListeners(disposable, psiFilePointer)
      delayUntilCondition(100, timeout = 10.seconds) { manager.buildListenerSetupFinished }
      val fallbackCountAfterSetup = manager.buildSucceededWithoutOverlayInvalidationFlow.value

      overlays.pushOverlayPath(tempOverlayDir)
      assertThat(overlays.state.paths).isNotEmpty()
      val overlayModCountBeforeBuild = overlayNotifications.modificationFlow.value

      buildSystemServices.simulateArtifactBuild(ProjectSystemBuildManager.BuildStatus.SUCCESS)
      delayUntilCondition(100, timeout = 10.seconds) { overlayNotifications.modificationFlow.value > overlayModCountBeforeBuild }

      assertThat(overlays.state.paths).isEmpty()
      assertThat(manager.buildSucceededWithoutOverlayInvalidationFlow.value).isEqualTo(fallbackCountAfterSetup)

      // Fresh-project builds with already-empty overlays must still notify overlay modificationFlow
      // without firing the fallback flow.
      val overlayModCountWhenEmpty = overlayNotifications.modificationFlow.value
      buildSystemServices.simulateArtifactBuild(ProjectSystemBuildManager.BuildStatus.SUCCESS)
      delayUntilCondition(100, timeout = 10.seconds) { overlayNotifications.modificationFlow.value > overlayModCountWhenEmpty }

      assertThat(overlays.state.paths).isEmpty()
      assertThat(manager.buildSucceededWithoutOverlayInvalidationFlow.value).isEqualTo(fallbackCountAfterSetup)
    } finally {
      Disposer.dispose(disposable)
      overlays.invalidateOverlayPaths()
      Files.deleteIfExists(tempOverlayDir)
    }
  }

  @Test
  fun buildSucceededWithoutOverlayInvalidationIncrementsWhenFastPreviewNotSupported() = runBlocking {
    val psiFile = runWriteActionAndWait { projectRule.fixture.addFileToProject("src/Test3.kt", "fun test() {}") }
    val psiFilePointer = runReadAction { SmartPointerManager.createPointer(psiFile) }
    val disposable = Disposer.newDisposable(projectRule.testRootDisposable, "listener")

    try {
      val manager = PreviewBuildListenersManager(isFastPreviewSupported = false, invalidate = {}, refresh = {})

      manager.setupPreviewBuildListeners(disposable, psiFilePointer)
      delayUntilCondition(100, timeout = 10.seconds) { manager.buildListenerSetupFinished }
      val countAfterSetup = manager.buildSucceededWithoutOverlayInvalidationFlow.value

      buildSystemServices.simulateArtifactBuild(ProjectSystemBuildManager.BuildStatus.SUCCESS)
      delayUntilCondition(100, timeout = 10.seconds) { manager.buildSucceededWithoutOverlayInvalidationFlow.value > countAfterSetup }

      assertThat(manager.buildSucceededWithoutOverlayInvalidationFlow.value).isEqualTo(countAfterSetup + 1L)
    } finally {
      Disposer.dispose(disposable)
    }
  }
}
