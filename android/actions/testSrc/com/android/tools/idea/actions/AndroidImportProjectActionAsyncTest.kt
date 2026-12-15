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
@file:Suppress("UnstableApiUsage")

package com.android.tools.idea.actions

import com.android.SdkConstants
import com.android.tools.adtui.swing.HeadlessDialogRule
import com.android.tools.idea.gradle.adtimport.actions.AndroidImportProjectAction
import com.android.tools.idea.gradle.adtimport.actions.awaitPendingImports
import com.android.tools.idea.gradle.adtimport.actions.createProjectFromWizardAsync
import com.android.tools.idea.gradle.adtimport.actions.openOrImportProjectAsync
import com.android.tools.idea.gradle.adtimport.actions.setImportCoroutineScopeForTest
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.util.PropertiesComponent
import com.intellij.ide.util.newProjectWizard.AddModuleWizard
import com.intellij.ide.util.projectWizard.ModuleWizardStep
import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDialog
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.impl.FileChooserFactoryImpl
import com.intellij.openapi.module.ModifiableModuleModel
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ui.configuration.ModulesProvider
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.packaging.artifacts.ModifiableArtifactModel
import com.intellij.projectImport.ProjectImportBuilder
import com.intellij.projectImport.ProjectImportProvider
import com.intellij.projectImport.ProjectOpenProcessor
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ProjectTrackingRule
import com.intellij.testFramework.TemporaryDirectory
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.replaceService
import com.intellij.ui.UiInterceptors
import com.intellij.ui.awt.RelativePoint
import java.awt.Component
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Tests for asynchronous project import behavior of [AndroidImportProjectAction]. */
@RunWith(JUnit4::class)
class AndroidImportProjectActionAsyncTest {

  companion object {
    private const val LAST_IMPORTED_LOCATION = "last.imported.location"

    @ClassRule @JvmField val appRule = ApplicationRule()
  }

  @get:Rule val disposableRule = DisposableRule()
  @get:Rule val headlessDialogRule = HeadlessDialogRule()
  @get:Rule val projectTrackingRule = ProjectTrackingRule()
  @get:Rule val tempDir = TemporaryDirectory()

  private var previousLastImportedLocation: String? = null

  @Before
  fun setUp() {
    previousLastImportedLocation = PropertiesComponent.getInstance().getValue(LAST_IMPORTED_LOCATION)
    PropertiesComponent.getInstance().unsetValue(LAST_IMPORTED_LOCATION)
    Disposer.register(disposableRule.disposable) {
      TestDialogManager.setTestDialog(TestDialog.DEFAULT)
    }
  }

  @After
  fun tearDown() {
    timeoutRunBlocking(10.seconds) { awaitPendingImports() }
    val prev = previousLastImportedLocation
    if (prev == null) {
      PropertiesComponent.getInstance().unsetValue(LAST_IMPORTED_LOCATION)
    } else {
      PropertiesComponent.getInstance().setValue(LAST_IMPORTED_LOCATION, prev)
    }
  }

  @Test
  fun nonGradleActionPerformedRunsWizardCreationAsynchronouslyOffEdtWithoutWriteIntentLock() =
    timeoutRunBlocking(30.seconds) {
      val projectDir = createTempDir("asyncNonGradleProject")
      val releaseLatch = CountDownLatch(1)
      val builder = RecordingProjectImportBuilder(releaseLatch)
      val provider = RecordingProjectImportProvider(builder)
      ExtensionTestUtil.maskExtensions(
        ProjectImportProvider.PROJECT_IMPORT_PROVIDER,
        listOf(provider),
        disposableRule.disposable,
      )
      replaceFileChooserFactory { _, _, _ -> FileChooserDialog { _, _ -> arrayOf(projectDir) } }

      var capturedWizard: AddModuleWizard? = null
      UiInterceptors.registerPossible(
        disposableRule.disposable,
        object : UiInterceptors.UiInterceptor<AddModuleWizard>(AddModuleWizard::class.java) {
          override fun doIntercept(component: AddModuleWizard) {
            capturedWizard = component
            component.close(DialogWrapper.OK_EXIT_CODE)
          }
        },
      )

      val action = AndroidImportProjectAction("Import Project...", null, null)
      val event = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
      try {
        // actionPerformed runs inside WriteIntentReadAction (mirroring BegMenuItemUI.doClick) and
        // must return before the background createProject call is released.
        withContext(Dispatchers.EDT) {
          WriteIntentReadAction.run { action.actionPerformed(event) }
        }

        val call = builder.createProjectCall.await()
        assertThat(call.wasOnEdt).isFalse()
        assertThat(call.hadWriteIntentLock).isFalse()
        assertThat(Path.of(call.path)).isEqualTo(projectDir.toNioPath())
      } finally {
        releaseLatch.countDown()
      }

      builder.cleanupDeferred.await()
      awaitPendingImports()
      assertThat(capturedWizard).isNotNull()
      assertThat(Disposer.isDisposed(capturedWizard!!.disposable)).isTrue()
    }

  @Test
  fun nonGradleActionPerformedWithDisposedProjectSucceedsWithoutError() =
    timeoutRunBlocking(30.seconds) {
      val projectDir = createTempDir("disposedProjectImport")
      val builder = RecordingProjectImportBuilder()
      val provider = RecordingProjectImportProvider(builder)
      ExtensionTestUtil.maskExtensions(
        ProjectImportProvider.PROJECT_IMPORT_PROVIDER,
        listOf(provider),
        disposableRule.disposable,
      )
      replaceFileChooserFactory { _, _, _ -> FileChooserDialog { _, _ -> arrayOf(projectDir) } }

      var capturedWizard: AddModuleWizard? = null
      UiInterceptors.registerPossible(
        disposableRule.disposable,
        object : UiInterceptors.UiInterceptor<AddModuleWizard>(AddModuleWizard::class.java) {
          override fun doIntercept(component: AddModuleWizard) {
            capturedWizard = component
            component.close(DialogWrapper.OK_EXIT_CODE)
          }
        },
      )

      val disposedProject = mock<Project>()
      whenever(disposedProject.isDisposed).thenReturn(true)
      val action = AndroidImportProjectAction("Import Project...", null, null)
      val event =
        TestActionEvent.createTestEvent(
          action,
          SimpleDataContext.getProjectContext(disposedProject),
        )
      withContext(Dispatchers.EDT) { WriteIntentReadAction.run { action.actionPerformed(event) } }

      val call = builder.createProjectCall.await()
      assertThat(Path.of(call.path)).isEqualTo(projectDir.toNioPath())
      builder.cleanupDeferred.await()
      awaitPendingImports()
      assertThat(capturedWizard).isNotNull()
      assertThat(Disposer.isDisposed(capturedWizard!!.disposable)).isTrue()
    }

  @Test
  fun nonGradleActionPerformedGuardPreventsConcurrentWizardImport() =
    timeoutRunBlocking(30.seconds) {
      val projectDir = createTempDir("concurrentGuardProject")
      val releaseLatch = CountDownLatch(1)
      val builder = RecordingProjectImportBuilder(releaseLatch)
      val provider = RecordingProjectImportProvider(builder)
      ExtensionTestUtil.maskExtensions(
        ProjectImportProvider.PROJECT_IMPORT_PROVIDER,
        listOf(provider),
        disposableRule.disposable,
      )
      val fileChooserInvocations = AtomicInteger(0)
      replaceFileChooserFactory { _, _, _ ->
        FileChooserDialog { _, _ ->
          fileChooserInvocations.incrementAndGet()
          arrayOf(projectDir)
        }
      }

      val capturedWizards = mutableListOf<AddModuleWizard>()
      UiInterceptors.registerPersistent(
        disposableRule.disposable,
        object : UiInterceptors.PersistentUiInterceptor<AddModuleWizard>(AddModuleWizard::class.java) {
          override fun shouldIntercept(component: AddModuleWizard): Boolean = true

          override fun doIntercept(component: AddModuleWizard, owner: RelativePoint?) {
            capturedWizards.add(component)
            component.close(DialogWrapper.OK_EXIT_CODE)
          }
        },
      )

      val action = AndroidImportProjectAction("Import Project...", null, null)
      assertThat(action.actionUpdateThread).isEqualTo(ActionUpdateThread.BGT)

      val initialUpdateEvent = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
      action.update(initialUpdateEvent)
      assertThat(initialUpdateEvent.presentation.isEnabled).isTrue()

      val event = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
      var directWizard: AddModuleWizard? = null
      try {
        withContext(Dispatchers.EDT) {
          WriteIntentReadAction.run { action.actionPerformed(event) }
        }
        builder.createProjectCall.await()

        // While the first import is active, update() disables the action and a second
        // actionPerformed returns early before opening the file chooser or wizard.
        val activeUpdateEvent = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
        action.update(activeUpdateEvent)
        assertThat(activeUpdateEvent.presentation.isEnabled).isFalse()

        withContext(Dispatchers.EDT) {
          WriteIntentReadAction.run { action.actionPerformed(event) }
        }
        assertThat(fileChooserInvocations.get()).isEqualTo(1)
        assertThat(capturedWizards).hasSize(1)
        assertThat(builder.createProjectInvocationCount.get()).isEqualTo(1)

        // Direct concurrent invocation of createProjectFromWizardAsync is also rejected.
        directWizard =
          withContext(Dispatchers.EDT) {
            AddModuleWizard(null, projectDir.toNioPath().toString(), provider)
          }
        val rejectedJob = withContext(Dispatchers.EDT) { createProjectFromWizardAsync(directWizard) }
        assertThat(rejectedJob).isNull()
        assertThat(builder.createProjectInvocationCount.get()).isEqualTo(1)
      } finally {
        directWizard?.let {
          withContext(NonCancellable + Dispatchers.EDT) { Disposer.dispose(it.disposable) }
        }
        releaseLatch.countDown()
      }

      builder.cleanupDeferred.await()
      awaitPendingImports()
      assertThat(Disposer.isDisposed(capturedWizards[0].disposable)).isTrue()

      // Once the first import finishes, the action is re-enabled and a subsequent import runs.
      val postUpdateEvent = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
      action.update(postUpdateEvent)
      assertThat(postUpdateEvent.presentation.isEnabled).isTrue()

      withContext(Dispatchers.EDT) { WriteIntentReadAction.run { action.actionPerformed(event) } }
      awaitPendingImports()
      assertThat(fileChooserInvocations.get()).isEqualTo(2)
      assertThat(capturedWizards).hasSize(2)
      assertThat(builder.createProjectInvocationCount.get()).isEqualTo(2)
      assertThat(Disposer.isDisposed(capturedWizards[1].disposable)).isTrue()
    }

  @Test
  fun nonGradleActionPerformedCancelledWizardDoesNotCreateProjectAndDisposesWizard() =
    timeoutRunBlocking(30.seconds) {
      val projectDir = createTempDir("cancelledWizardProject")
      val builder = RecordingProjectImportBuilder()
      val provider = RecordingProjectImportProvider(builder)
      ExtensionTestUtil.maskExtensions(
        ProjectImportProvider.PROJECT_IMPORT_PROVIDER,
        listOf(provider),
        disposableRule.disposable,
      )
      replaceFileChooserFactory { _, _, _ -> FileChooserDialog { _, _ -> arrayOf(projectDir) } }

      var capturedWizard: AddModuleWizard? = null
      UiInterceptors.registerPossible(
        disposableRule.disposable,
        object : UiInterceptors.UiInterceptor<AddModuleWizard>(AddModuleWizard::class.java) {
          override fun doIntercept(component: AddModuleWizard) {
            capturedWizard = component
            component.close(DialogWrapper.CANCEL_EXIT_CODE)
          }
        },
      )

      val action = AndroidImportProjectAction("Import Project...", null, null)
      val event = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
      withContext(Dispatchers.EDT) { action.actionPerformed(event) }

      assertThat(capturedWizard).isNotNull()
      assertThat(Disposer.isDisposed(capturedWizard!!.disposable)).isTrue()
      assertThat(builder.createProjectCall.isCompleted).isFalse()
    }

  @Test
  fun createProjectFromWizardAsyncShowsErrorDialogOnIoExceptionAndDisposesWizard() =
    timeoutRunBlocking(30.seconds) {
      val rootDir = createTempDir("ioExceptionParent")
      val blockingFile = createChildFile(rootDir, "regularFileNotDir")
      val builder = RecordingProjectImportBuilder()
      val provider = RecordingProjectImportProvider(builder)
      val dialogs = mutableListOf<String>()
      TestDialogManager.setTestDialog { message ->
        dialogs.add(message)
        Messages.OK
      }

      val wizard =
        withContext(Dispatchers.EDT) {
          AddModuleWizard(null, blockingFile.toNioPath().toString(), provider)
        }
      val job = withContext(Dispatchers.EDT) { createProjectFromWizardAsync(wizard) }
      assertThat(job).isNotNull()
      job!!.join()

      assertThat(dialogs).hasSize(1)
      assertThat(Disposer.isDisposed(wizard.disposable)).isTrue()
      assertThat(builder.cleanupDeferred.isCompleted).isTrue()
    }

  @Test
  fun createProjectFromWizardAsyncRethrowsCancellationAndDisposesWizard() =
    timeoutRunBlocking(30.seconds) {
      val projectDir = createTempDir("cancelledAsyncImport")
      val releaseLatch = CountDownLatch(1)
      val builder = RecordingProjectImportBuilder(releaseLatch)
      val provider = RecordingProjectImportProvider(builder)
      val dialogs = mutableListOf<String>()
      TestDialogManager.setTestDialog { message ->
        dialogs.add(message)
        Messages.OK
      }

      val wizard =
        withContext(Dispatchers.EDT) {
          AddModuleWizard(null, projectDir.toNioPath().toString(), provider)
        }
      val job = withContext(Dispatchers.EDT) { createProjectFromWizardAsync(wizard) }
      assertThat(job).isNotNull()
      try {
        builder.createProjectCall.await()
        job!!.cancel()
      } finally {
        releaseLatch.countDown()
      }
      job!!.join()

      assertThat(job.isCancelled).isTrue()
      assertThat(dialogs).isEmpty()
      assertThat(Disposer.isDisposed(wizard.disposable)).isTrue()
    }

  @Test
  fun createProjectFromWizardAsyncDisposesWizardEvenUnderModalDialog() =
    timeoutRunBlocking(30.seconds) {
      val projectDir = createTempDir("modalCleanupImport")
      val releaseLatch = CountDownLatch(1)
      val builder = RecordingProjectImportBuilder(releaseLatch)
      val provider = RecordingProjectImportProvider(builder)

      val wizard =
        withContext(Dispatchers.EDT) {
          AddModuleWizard(null, projectDir.toNioPath().toString(), provider)
        }
      val job = withContext(Dispatchers.EDT) { createProjectFromWizardAsync(wizard) }
      assertThat(job).isNotNull()

      val modalGuard = Any()
      try {
        builder.createProjectCall.await()
        withContext(Dispatchers.EDT) { LaterInvocator.enterModal(modalGuard) }
        releaseLatch.countDown()
        // Cleanup must run under ModalityState.any() so it does not stall while an unrelated modal
        // dialog is open on the EDT.
        job!!.join()
        assertThat(Disposer.isDisposed(wizard.disposable)).isTrue()
      } finally {
        releaseLatch.countDown()
        withContext(NonCancellable + Dispatchers.EDT + ModalityState.any().asContextElement()) {
          LaterInvocator.leaveModal(modalGuard)
        }
      }
    }

  @Test
  fun nonGradleActionPerformedDisposesWizardWhenCoroutineScopeIsAlreadyCancelled() =
    timeoutRunBlocking(30.seconds) {
      val projectDir = createTempDir("cancelledScopeProject")
      val builder = RecordingProjectImportBuilder()
      val provider = RecordingProjectImportProvider(builder)
      ExtensionTestUtil.maskExtensions(
        ProjectImportProvider.PROJECT_IMPORT_PROVIDER,
        listOf(provider),
        disposableRule.disposable,
      )
      replaceFileChooserFactory { _, _, _ -> FileChooserDialog { _, _ -> arrayOf(projectDir) } }

      val cancelledScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
      cancelledScope.cancel()
      setImportCoroutineScopeForTest(cancelledScope, disposableRule.disposable)

      var capturedWizard: AddModuleWizard? = null
      UiInterceptors.registerPossible(
        disposableRule.disposable,
        object : UiInterceptors.UiInterceptor<AddModuleWizard>(AddModuleWizard::class.java) {
          override fun doIntercept(component: AddModuleWizard) {
            capturedWizard = component
            component.close(DialogWrapper.OK_EXIT_CODE)
          }
        },
      )

      val action = AndroidImportProjectAction("Import Project...", null, null)
      val event = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
      withContext(Dispatchers.EDT) { WriteIntentReadAction.run { action.actionPerformed(event) } }

      assertThat(capturedWizard).isNotNull()
      assertThat(Disposer.isDisposed(capturedWizard!!.disposable)).isTrue()
      assertThat(builder.createProjectInvocationCount.get()).isEqualTo(0)
    }

  @Test
  fun createProjectFromWizardAsyncDisposesWizardWhenCancelledBeforeBodyStarts() =
    timeoutRunBlocking(30.seconds) {
      val projectDir = createTempDir("cancelledBeforeBodyImport")
      val builder = RecordingProjectImportBuilder()
      val provider = RecordingProjectImportProvider(builder)

      val pausedDispatcher = PausableDispatcher()
      val testScope = CoroutineScope(SupervisorJob() + pausedDispatcher)
      setImportCoroutineScopeForTest(testScope, disposableRule.disposable)

      val wizard =
        withContext(Dispatchers.EDT) {
          AddModuleWizard(null, projectDir.toNioPath().toString(), provider)
        }
      val job = withContext(Dispatchers.EDT) { createProjectFromWizardAsync(wizard) }
      assertThat(job).isNotNull()

      // Cancel the scope before the queued coroutine body begins executing; CoroutineStart.ATOMIC
      // guarantees the finally block still runs and disposes the wizard on the EDT.
      testScope.cancel()
      pausedDispatcher.resumeAllOnDefault()
      job!!.join()

      assertThat(job.isCancelled).isTrue()
      assertThat(builder.createProjectInvocationCount.get()).isEqualTo(0)
      assertThat(Disposer.isDisposed(wizard.disposable)).isTrue()
    }

  @Test
  fun gradleActionPerformedOpensUnopenedProjectAsynchronouslyOffEdtWithoutWriteIntentLock() =
    timeoutRunBlocking(30.seconds) {
      val gradleDir = createTempDir("asyncGradleProject")
      val buildFile = createChildFile(gradleDir, SdkConstants.FN_BUILD_GRADLE)
      val processor = RecordingProjectOpenProcessor(setOf(buildFile))
      ExtensionTestUtil.maskExtensions(
        ProjectOpenProcessor.EXTENSION_POINT_NAME,
        listOf(processor),
        disposableRule.disposable,
      )
      replaceFileChooserFactory { _, _, _ -> FileChooserDialog { _, _ -> arrayOf(gradleDir) } }

      val action = AndroidImportProjectAction("Import Project...", null, null)
      val event = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
      withContext(Dispatchers.EDT) {
        WriteIntentReadAction.run { action.actionPerformed(event) }
      }

      val call = processor.firstOpenCall(buildFile).await()
      assertThat(call.virtualFile).isEqualTo(buildFile)
      assertThat(call.forceOpenInNewFrame).isTrue()
      assertThat(call.wasOnEdt).isFalse()
      assertThat(call.hadWriteIntentLock).isFalse()
    }

  @Test
  fun gradleActionPerformedDeduplicatesConcurrentOpensForSameProjectDirectory() =
    timeoutRunBlocking(30.seconds) {
      val gradleDir = createTempDir("dedupGradleProject")
      val buildFile = createChildFile(gradleDir, SdkConstants.FN_BUILD_GRADLE)
      val settingsFile = createChildFile(gradleDir, SdkConstants.FN_SETTINGS_GRADLE)
      val releaseFirstOpen = CompletableDeferred<Unit>()
      val processor =
        RecordingProjectOpenProcessor(
          acceptedFiles = setOf(buildFile, settingsFile),
          gates = mapOf(buildFile to releaseFirstOpen),
        )
      ExtensionTestUtil.maskExtensions(
        ProjectOpenProcessor.EXTENSION_POINT_NAME,
        listOf(processor),
        disposableRule.disposable,
      )
      replaceFileChooserFactory { _, _, _ -> FileChooserDialog { _, _ -> arrayOf(gradleDir) } }

      val action = AndroidImportProjectAction("Import Project...", null, null)
      val event = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
      try {
        withContext(Dispatchers.EDT) {
          WriteIntentReadAction.run { action.actionPerformed(event) }
        }
        processor.firstOpenCall(buildFile).await()

        // Selecting the same directory again or targeting another file in the same normalized
        // project directory while the first open is in flight must not start a duplicate open.
        withContext(Dispatchers.EDT) {
          WriteIntentReadAction.run { action.actionPerformed(event) }
        }
        val deduplicatedJob = openOrImportProjectAsync(settingsFile.toNioPath(), gradleDir.toNioPath().resolve("."))
        assertThat(deduplicatedJob).isNotNull()
        assertThat(deduplicatedJob!!.isCompleted).isFalse()

        assertThat(processor.openInvocationCount.get()).isEqualTo(1)
      } finally {
        releaseFirstOpen.complete(Unit)
      }

      awaitPendingImports()

      // Once the first open finishes, a subsequent open for the same directory is allowed.
      withContext(Dispatchers.EDT) { WriteIntentReadAction.run { action.actionPerformed(event) } }
      awaitPendingImports()
      assertThat(processor.openInvocationCount.get()).isEqualTo(2)
    }

  @Test
  fun awaitPendingImportsWaitsForAllConcurrentOpenJobs() =
    timeoutRunBlocking(30.seconds) {
      val dirA = createTempDir("concurrentGradleA")
      val buildFileA = createChildFile(dirA, SdkConstants.FN_BUILD_GRADLE)
      val dirB = createTempDir("concurrentGradleB")
      val buildFileB = createChildFile(dirB, SdkConstants.FN_BUILD_GRADLE)
      val gateA = CompletableDeferred<Unit>()
      val gateB = CompletableDeferred<Unit>()
      val processor =
        RecordingProjectOpenProcessor(
          acceptedFiles = setOf(buildFileA, buildFileB),
          gates = mapOf(buildFileA to gateA, buildFileB to gateB),
        )
      ExtensionTestUtil.maskExtensions(
        ProjectOpenProcessor.EXTENSION_POINT_NAME,
        listOf(processor),
        disposableRule.disposable,
      )

      var selectedDir: VirtualFile = dirA
      replaceFileChooserFactory { _, _, _ -> FileChooserDialog { _, _ -> arrayOf(selectedDir) } }

      val action = AndroidImportProjectAction("Import Project...", null, null)
      val event = TestActionEvent.createTestEvent(action, SimpleDataContext.EMPTY_CONTEXT)
      try {
        withContext(Dispatchers.EDT) {
          WriteIntentReadAction.run { action.actionPerformed(event) }
        }
        processor.firstOpenCall(buildFileA).await()

        selectedDir = dirB
        withContext(Dispatchers.EDT) {
          WriteIntentReadAction.run { action.actionPerformed(event) }
        }
        processor.firstOpenCall(buildFileB).await()

        // Complete the second (most recent) job first and confirm awaitPendingImports() still
        // waits for the earlier job A to finish.
        gateB.complete(Unit)
        val awaiter = async { awaitPendingImports() }
        repeat(5) { yield() }
        assertThat(awaiter.isCompleted).isFalse()

        gateA.complete(Unit)
        awaiter.await()
        assertThat(processor.openInvocationCount.get()).isEqualTo(2)
      } finally {
        gateA.complete(Unit)
        gateB.complete(Unit)
      }
    }

  private fun replaceFileChooserFactory(factory: (FileChooserDescriptor, Project?, Component?) -> FileChooserDialog) {
    ApplicationManager.getApplication()
      .replaceService(
        FileChooserFactory::class.java,
        object : FileChooserFactoryImpl() {
          override fun createFileChooser(
            descriptor: FileChooserDescriptor,
            project: Project?,
            parent: Component?,
          ): FileChooserDialog = factory(descriptor, project, parent)
        },
        disposableRule.disposable,
      )
  }

  private fun createTempDir(name: String): VirtualFile {
    val path: Path = tempDir.newPath(name)
    Files.createDirectories(path)
    val vFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
    assertThat(vFile).isNotNull()
    return vFile!!
  }

  private fun createChildFile(dir: VirtualFile, name: String): VirtualFile {
    val path = dir.toNioPath().resolve(name)
    Files.createFile(path)
    val vFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
    assertThat(vFile).isNotNull()
    return vFile!!
  }

  private class PausableDispatcher : CoroutineDispatcher() {
    private val queued = ConcurrentLinkedQueue<Pair<CoroutineContext, Runnable>>()
    @Volatile private var resumed = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
      if (resumed) {
        Dispatchers.Default.dispatch(context, block)
      } else {
        queued.add(context to block)
        if (resumed) {
          drainToDefault()
        }
      }
    }

    fun resumeAllOnDefault() {
      resumed = true
      drainToDefault()
    }

    private fun drainToDefault() {
      while (true) {
        val next = queued.poll() ?: break
        Dispatchers.Default.dispatch(next.first, next.second)
      }
    }
  }

  private data class OpenCall(
    val virtualFile: VirtualFile,
    val forceOpenInNewFrame: Boolean,
    val wasOnEdt: Boolean,
    val hadWriteIntentLock: Boolean,
  )

  private class RecordingProjectOpenProcessor(
    private val acceptedFiles: Set<VirtualFile>,
    private val gates: Map<VirtualFile, CompletableDeferred<Unit>> = emptyMap(),
  ) : ProjectOpenProcessor() {
    val openInvocationCount = AtomicInteger(0)
    private val openCalls = ConcurrentHashMap<VirtualFile, CompletableDeferred<OpenCall>>()

    fun firstOpenCall(file: VirtualFile): CompletableDeferred<OpenCall> = openCalls.computeIfAbsent(file) { CompletableDeferred() }

    override val name: String = "RecordingTestOpenProcessor"

    override fun canOpenProject(file: VirtualFile): Boolean = file in acceptedFiles

    override suspend fun openProjectAsync(
      virtualFile: VirtualFile,
      projectToClose: Project?,
      forceOpenInNewFrame: Boolean,
    ): Project? {
      openInvocationCount.incrementAndGet()
      firstOpenCall(virtualFile)
        .complete(
          OpenCall(
            virtualFile = virtualFile,
            forceOpenInNewFrame = forceOpenInNewFrame,
            wasOnEdt = SwingUtilities.isEventDispatchThread(),
            hadWriteIntentLock = ApplicationManager.getApplication().isWriteIntentLockAcquired,
          )
        )
      gates[virtualFile]?.await()
      return null
    }
  }

  private data class CreateProjectCall(
    val name: String,
    val path: String,
    val wasOnEdt: Boolean,
    val hadWriteIntentLock: Boolean,
  )

  private class RecordingProjectImportBuilder(private val releaseLatch: CountDownLatch? = null) : ProjectImportBuilder<Any>() {
    val createProjectCall = CompletableDeferred<CreateProjectCall>()
    val cleanupDeferred = CompletableDeferred<Unit>()
    val createProjectInvocationCount = AtomicInteger(0)

    override fun getName(): String = "RecordingTestImportBuilder"

    override fun getIcon(): Icon? = null

    override fun getList(): MutableList<Any> = mutableListOf()

    override fun isMarked(element: Any?): Boolean = false

    override fun setList(list: MutableList<Any>?) {}

    override fun setOpenProjectSettingsAfter(on: Boolean) {}

    override fun createProject(name: String, path: String): Project? {
      createProjectInvocationCount.incrementAndGet()
      createProjectCall.complete(
        CreateProjectCall(
          name = name,
          path = path,
          wasOnEdt = SwingUtilities.isEventDispatchThread(),
          hadWriteIntentLock = ApplicationManager.getApplication().isWriteIntentLockAcquired,
        )
      )
      releaseLatch?.await(15, TimeUnit.SECONDS)
      return null
    }

    override fun commit(
      project: Project?,
      model: ModifiableModuleModel?,
      modulesProvider: ModulesProvider?,
      artifactModel: ModifiableArtifactModel?,
    ): MutableList<Module> = mutableListOf()

    override fun cleanup() {
      super.cleanup()
      cleanupDeferred.complete(Unit)
    }
  }

  private class RecordingProjectImportProvider(builder: ProjectImportBuilder<*>) : ProjectImportProvider(builder) {
    override fun canImport(fileOrDirectory: VirtualFile, project: Project?): Boolean = true

    override fun createSteps(context: WizardContext): Array<ModuleWizardStep> =
      arrayOf(
        object : ModuleWizardStep() {
          override fun getComponent(): JComponent = JPanel()

          override fun updateDataModel() {}
        }
      )
  }
}
