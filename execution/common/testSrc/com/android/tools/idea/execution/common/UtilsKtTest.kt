package com.android.tools.idea.execution.common

import com.android.backup.BackupResult.Error
import com.android.backup.ErrorCode.UNEXPECTED_ERROR
import com.android.ddmlib.IDevice
import com.android.tools.idea.backup.BackupManager
import com.android.tools.idea.backup.BackupManager.Source.RUN_CONFIG
import com.android.tools.idea.execution.common.processhandler.AndroidProcessHandler
import com.android.tools.idea.execution.common.stats.RunStats
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionManager
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.SimpleConfigurationType
import com.intellij.execution.impl.ExecutionManagerImpl
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.testFramework.registerOrReplaceServiceInstance
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.CancellationException
import javax.swing.JPanel
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class UtilsKtTest {

  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  @Test
  fun getProcessHandlersForDevices() {
    val settings = RunManager.getInstance(projectRule.project).createConfiguration("app", SimpleConfigurationType::class.java)

    val device1 = mock<IDevice>()
    val device2 = mock<IDevice>()

    // Run on device1
    val processHandler = AndroidProcessHandler("app")
    AndroidSessionInfo.create(processHandler, listOf(device1), "app")
    val descriptor = RunContentDescriptor(null, processHandler, JPanel(), "title", null)

    val executionManager = mock<ExecutionManagerImpl>()
    whenever(executionManager.getRunningDescriptors(any())).thenReturn(listOf(descriptor))

    projectRule.replaceProjectService(ExecutionManager::class.java, executionManager)

    // Different device
    assertThat(settings.getProcessHandlersForDevices(projectRule.project, listOf(device2))).isEmpty()

    // Same device
    assertThat(settings.getProcessHandlersForDevices(projectRule.project, listOf(device1))).isNotEmpty()
  }

  @Test
  fun restoreAppFromFile_rethrowsCancellationException() = runTest {
    val device = mock<IDevice>()
    whenever(device.serialNumber).thenReturn("serial")
    val cause = CancellationException("cancelled")
    val backupManager = mock<BackupManager>()
    whenever(backupManager.restore("serial", Path.of("app.backup"), RUN_CONFIG, null, false)).thenReturn(Error(UNEXPECTED_ERROR, cause))
    projectRule.project.registerOrReplaceServiceInstance(BackupManager::class.java, backupManager, projectRule.testRootDisposable)

    val thrown =
      assertFailsWith<CancellationException> {
        restoreAppFromFile(projectRule.project, device, "app.backup", RunStats(projectRule.project))
      }
    assertThat(thrown).isSameAs(cause)
  }

  @Test
  fun restoreAppFromFile_wrapsNonCancellationErrorInExecutionException() = runTest {
    val device = mock<IDevice>()
    whenever(device.serialNumber).thenReturn("serial")
    whenever(device.name).thenReturn("device1")
    val cause = IllegalStateException("boom")
    val backupManager = mock<BackupManager>()
    whenever(backupManager.restore("serial", Path.of("app.backup"), RUN_CONFIG, null, false)).thenReturn(Error(UNEXPECTED_ERROR, cause))
    projectRule.project.registerOrReplaceServiceInstance(BackupManager::class.java, backupManager, projectRule.testRootDisposable)

    val thrown =
      assertFailsWith<ExecutionException> {
        restoreAppFromFile(projectRule.project, device, "app.backup", RunStats(projectRule.project))
      }
    assertThat(thrown).hasCauseThat().isSameAs(cause)
    assertThat(thrown).hasMessageThat().isEqualTo("Failed to restore app from backup on device device1\nboom")
  }

  @Test
  fun restoreAppFromFile_wrapsInvalidPathExceptionInExecutionException() = runTest {
    val device = mock<IDevice>()
    whenever(device.name).thenReturn("device1")
    val backupManager = mock<BackupManager>()
    projectRule.project.registerOrReplaceServiceInstance(BackupManager::class.java, backupManager, projectRule.testRootDisposable)
    val invalidPath = "app\u0000.backup"

    val thrown =
      assertFailsWith<ExecutionException> {
        restoreAppFromFile(projectRule.project, device, invalidPath, RunStats(projectRule.project))
      }
    assertThat(thrown).hasCauseThat().isInstanceOf(InvalidPathException::class.java)
    assertThat(thrown)
      .hasMessageThat()
      .isEqualTo("Failed to restore app from backup on device device1\nInvalid backup file path: $invalidPath")
    verifyNoInteractions(backupManager)
  }
}
