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
package com.android.tools.idea.run.configuration

import com.android.ddmlib.IDevice
import com.android.sdklib.AndroidVersion
import com.android.testutils.waitForCondition
import com.android.tools.idea.execution.common.AndroidSessionInfo
import com.android.tools.idea.gradle.project.build.invoker.GradleBuildInvoker
import com.android.tools.idea.gradle.project.build.invoker.GradleInvocationResult
import com.android.tools.idea.gradle.project.build.invoker.GradleMultiInvocationResult
import com.android.tools.idea.run.AndroidBaselineProfileProgramRunner
import com.android.tools.idea.run.DeviceHeadsUpListener
import com.android.tools.idea.run.FakeAndroidDevice
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.SettableFuture
import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Unit tests for [AndroidBaselineProfileConfigurationExecutor]. */
@RunWith(JUnit4::class)
class AndroidBaselineProfileConfigurationExecutorTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  private lateinit var mockBuildInvoker: GradleBuildInvoker
  private lateinit var buildFuture: SettableFuture<GradleMultiInvocationResult>
  private lateinit var device: IDevice
  private val notifications = CopyOnWriteArrayList<Notification>()

  @Before
  fun setUp() {
    projectRule.fixture.addFileToProject(
      "AndroidManifest.xml",
      """
      <?xml version="1.0" encoding="utf-8"?>
      <manifest xmlns:android="http://schemas.android.com/apk/res/android"
          package="com.example.app">
      </manifest>
      """
        .trimIndent(),
    )

    mockBuildInvoker = mock()
    buildFuture = SettableFuture.create()
    projectRule.replaceProjectService(GradleBuildInvoker::class.java, mockBuildInvoker)
    whenever(mockBuildInvoker.generateBaselineProfileSources(any(), any(), any(), any(), any())).thenReturn(buildFuture)

    device = mock()
    whenever(device.serialNumber).thenReturn("device-serial-1")
    whenever(device.version).thenReturn(AndroidVersion(33))
    whenever(device.isOnline).thenReturn(true)

    notifications.clear()
    projectRule.project.messageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        Notifications.TOPIC,
        object : Notifications {
          override fun notify(notification: Notification) {
            notifications.add(notification)
          }
        },
      )
  }

  private fun createExecutionEnvironment(
    name: String = "Generate Baseline Profile",
    generateAllVariants: Boolean = false,
  ): ExecutionEnvironment {
    val configSettings =
      RunManager.getInstance(projectRule.project)
        .createConfiguration(name, AndroidBaselineProfileRunConfigurationType.getInstance().factory)
    val configuration = configSettings.configuration as AndroidBaselineProfileRunConfiguration
    configuration.setModule(projectRule.module)
    configuration.generateAllVariants = generateAllVariants
    return ExecutionEnvironment(
      DefaultRunExecutor.getRunExecutorInstance(),
      AndroidBaselineProfileProgramRunner(),
      configSettings,
      projectRule.project,
    )
  }

  private fun runExecutor(executor: AndroidBaselineProfileConfigurationExecutor): RunContentDescriptor {
    val descriptor =
      ProgressManager.getInstance().runProcess(Computable { executor.run(EmptyProgressIndicator()) }, EmptyProgressIndicator())
    Disposer.register(projectRule.testRootDisposable, descriptor)
    descriptor.processHandler?.startNotify()
    return descriptor
  }

  @Test
  fun runCreatesRunContentDescriptorAndInvokesGradleBuild() {
    val headsUpListener = mock<DeviceHeadsUpListener>()
    projectRule.project.messageBus.connect(projectRule.testRootDisposable).subscribe(DeviceHeadsUpListener.TOPIC, headsUpListener)

    val env = createExecutionEnvironment(name = "My Baseline Profile", generateAllVariants = true)
    val executor = AndroidBaselineProfileConfigurationExecutor(env, FakeAndroidDevice.forDevices(listOf(device)))

    val descriptor = runExecutor(executor)

    val taskIdCaptor = argumentCaptor<ExternalSystemTaskId>()
    val envVarsCaptor = argumentCaptor<Map<String, String>>()
    val argsCaptor = argumentCaptor<List<String>>()
    verify(mockBuildInvoker)
      .generateBaselineProfileSources(
        taskIdCaptor.capture(),
        eq(arrayOf(projectRule.module)),
        envVarsCaptor.capture(),
        argsCaptor.capture(),
        eq(true),
      )

    val taskId = taskIdCaptor.firstValue
    assertThat(envVarsCaptor.firstValue).containsExactly("ANDROID_SERIAL", "device-serial-1")
    val initScriptArg = argsCaptor.firstValue.single { it.startsWith("--init-script=") }
    val initScriptFile = File(initScriptArg.removePrefix("--init-script="))
    assertThat(initScriptFile.isFile).isTrue()
    assertThat(initScriptFile.readText()).contains("androidx.baselineprofile")

    assertThat(descriptor.displayName).isEqualTo("My Baseline Profile")
    assertThat(descriptor.executionConsole).isInstanceOf(ConsoleView::class.java)
    val processHandler = requireNotNull(descriptor.processHandler)
    val sessionInfo = requireNotNull(AndroidSessionInfo.from(processHandler))
    assertThat(sessionInfo.devices).containsExactly(device)
    assertThat(sessionInfo.applicationId).isEqualTo("Baseline Profile Task: ${taskId.id}")
    verify(headsUpListener).launchingTest("device-serial-1", projectRule.project)

    buildFuture.set(GradleMultiInvocationResult(listOf(GradleInvocationResult(File("."), listOf(":generateBaselineProfile"), null))))
    waitForCondition(10, TimeUnit.SECONDS) { processHandler.isProcessTerminated }
    waitForCondition(10, TimeUnit.SECONDS) { notifications.any { it.title == "Baseline profile added" } }

    val notification = notifications.first { it.title == "Baseline profile added" }
    assertThat(notification.type).isEqualTo(NotificationType.INFORMATION)
  }

  @Test
  fun runNotifiesErrorOnFailedBuild() {
    val env = createExecutionEnvironment()
    val executor = AndroidBaselineProfileConfigurationExecutor(env, FakeAndroidDevice.forDevices(listOf(device)))

    val descriptor = runExecutor(executor)
    val processHandler = requireNotNull(descriptor.processHandler)

    buildFuture.set(
      GradleMultiInvocationResult(
        listOf(GradleInvocationResult(File("."), listOf(":generateBaselineProfile"), RuntimeException("build failed")))
      )
    )
    waitForCondition(10, TimeUnit.SECONDS) { processHandler.isProcessTerminated }
    waitForCondition(10, TimeUnit.SECONDS) { notifications.any { it.title == "Baseline profile error" } }

    val notification = notifications.first { it.title == "Baseline profile error" }
    assertThat(notification.type).isEqualTo(NotificationType.ERROR)
  }

  @Test
  fun destroyProcessStopsGradleBuild() {
    val env = createExecutionEnvironment()
    val executor = AndroidBaselineProfileConfigurationExecutor(env, FakeAndroidDevice.forDevices(listOf(device)))

    val descriptor = runExecutor(executor)
    val taskIdCaptor = argumentCaptor<ExternalSystemTaskId>()
    verify(mockBuildInvoker).generateBaselineProfileSources(taskIdCaptor.capture(), any(), any(), any(), any())
    val taskId = taskIdCaptor.firstValue

    whenever(mockBuildInvoker.stopBuild(taskId)).thenReturn(true)
    val processHandler = requireNotNull(descriptor.processHandler)
    processHandler.destroyProcess()

    verify(mockBuildInvoker).stopBuild(taskId)
    waitForCondition(10, TimeUnit.SECONDS) { processHandler.isProcessTerminated }
  }

  @Test
  fun debugThrowsUnsupportedOperation() {
    val env = createExecutionEnvironment()
    val executor = AndroidBaselineProfileConfigurationExecutor(env, FakeAndroidDevice.forDevices(listOf(device)))

    val error = assertFailsWith<RuntimeException> { executor.debug(EmptyProgressIndicator()) }
    assertThat(error.message).isEqualTo("Unsupported operation")
  }
}
