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
package com.android.tools.idea.testartifacts.testsuite.temp

import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidDevice
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestCase
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestCaseResult
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestSuite
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestSuiteResult
import com.android.tools.idea.testartifacts.instrumented.testsuite.view.AndroidTestSuiteView
import com.android.tools.idea.testartifacts.testsuite.temp.TestSuiteViewAdaptor.OutputContentType
import com.android.tools.idea.testartifacts.testsuite.temp.TestSuiteViewAdaptor.TestIdentifier
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.intellij.build.events.EventResult
import com.intellij.build.events.FinishEvent
import com.intellij.build.events.impl.FailureResultImpl
import com.intellij.build.events.impl.SuccessResultImpl
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationEvent
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemBuildEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemFinishEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemMessageEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemStartEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemTaskExecutionEvent
import com.intellij.openapi.externalSystem.model.task.event.FailureResult
import com.intellij.openapi.externalSystem.model.task.event.OperationResult
import com.intellij.openapi.externalSystem.model.task.event.SuccessResult
import com.intellij.openapi.externalSystem.model.task.event.TaskOperationDescriptor
import com.intellij.openapi.externalSystem.model.task.event.TestFailure
import com.intellij.openapi.externalSystem.model.task.event.TestOperationDescriptor
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.util.UserDataHolderEx
import com.intellij.testFramework.RunsInEdt
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.Rule
import org.junit.Test
import org.mockito.AdditionalAnswers.delegatesTo
import org.mockito.Mockito.doAnswer
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Unit tests for the Gradle Tooling API test events that [GradleAndroidTestsExecutionConsoleManager.onStatusChange] shows in
 * [AndroidTestSuiteView]. The events have the shape that the IntelliJ Gradle plugin gives them: no events for the "Gradle Test Run" and
 * "Gradle Test Executor" suites, whose children and output name the task instead.
 */
@RunsInEdt
class GradleAndroidTestEventsProcessorTest {

  @get:Rule val projectRule = AndroidProjectRule.withAndroidModel().onEdt()

  private val consoleManager = GradleAndroidTestsExecutionConsoleManager()
  private val taskId by lazy {
    ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, projectRule.project)
  }

  private val className = "com.example.PreviewTestKt"
  private val task = "[1] > [Task :app:validateDebugScreenshotTest]"
  private val classSuite = "[1] > [Test class $className] > [Task :app:validateDebugScreenshotTest]"
  private val test = "[1] > [Test GreetingPreview($className)] > [Test class $className] > [Task :app:validateDebugScreenshotTest]"

  @Test
  fun showsTestsOfASuiteThatReportsItsDeviceFromTheTestExecutor() {
    val view = createView()
    val previewSuite = "[1] > [GreetingPreview] > [Test class $className] > [Task :app:validateDebugScreenshotTest]"
    val preview =
      "[1] > [Test GreetingPreview($className)] > [GreetingPreview] > [Test class $className] > [Task :app:validateDebugScreenshotTest]"

    process(
      view,
      output(task, "[additionalTestArtifacts]deviceId=Preview\n"),
      output(task, "[additionalTestArtifacts]deviceDisplayName=Preview\n"),
      started(classSuite, task, suiteDescriptor(className)),
      started(previewSuite, classSuite, suiteDescriptor("GreetingPreview")),
      started(preview, previewSuite, testDescriptor("GreetingPreview")),
      output(preview, "[additionalTestArtifacts]PreviewScreenshot.newImagePath=PreviewTestKt/GreetingPreview_0.png\n"),
      finished(preview, previewSuite, testDescriptor("GreetingPreview"), SuccessResult(10, 20, false)),
      finished(previewSuite, classSuite, suiteDescriptor("GreetingPreview"), SuccessResult(5, 25, false)),
      finished(classSuite, task, suiteDescriptor(className), SuccessResult(1, 30, false)),
      taskFinished(task, SuccessResultImpl()),
    )

    val device = argumentCaptor<AndroidDevice>()
    val testCase = argumentCaptor<AndroidTestCase>()
    val testSuite = argumentCaptor<AndroidTestSuite>()
    view.inOrder {
      verify(view).onTestSuiteScheduled(any())
      verify(view).onTestSuiteStarted(any(), any())
      verify(view).onTestCaseStarted(any(), any(), any())
      verify(view).onTestCaseFinished(any(), any(), testCase.capture())
      verify(view).onTestSuiteFinished(device.capture(), testSuite.capture())
    }
    assertThat(device.firstValue.id).isEqualTo("Preview")
    assertThat(device.firstValue.deviceName).isEqualTo("Preview")
    assertThat(testCase.firstValue.methodName).isEqualTo("GreetingPreview")
    assertThat(testCase.firstValue.className).isEqualTo("PreviewTestKt")
    assertThat(testCase.firstValue.packageName).isEqualTo("com.example")
    assertThat(testCase.firstValue.result).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(testCase.firstValue.startTimestampMillis).isEqualTo(10)
    assertThat(testCase.firstValue.endTimestampMillis).isEqualTo(20)
    assertThat(testCase.firstValue.additionalTestArtifacts)
      .containsEntry("PreviewScreenshot.newImagePath", "PreviewTestKt/GreetingPreview_0.png")
    assertThat(testSuite.firstValue.testCaseCount).isEqualTo(1)
    assertThat(testSuite.firstValue.result).isEqualTo(AndroidTestSuiteResult.PASSED)
  }

  @Test
  fun failsTheSuiteOfATaskThatSucceedsWithAFailedTest() {
    val view = createView()
    val failure =
      TestFailure("java.lang.AssertionError", "expected:<5> but was:<4>", "the stack trace", "the description", emptyList(), false)

    process(
      view,
      output(task, "[additionalTestArtifacts]deviceId=Preview\n"),
      started(classSuite, task, suiteDescriptor(className)),
      started(test, classSuite, testDescriptor("GreetingPreview")),
      finished(test, classSuite, testDescriptor("GreetingPreview"), FailureResult(10, 20, listOf(failure))),
      finished(classSuite, task, suiteDescriptor(className), FailureResult(1, 30, emptyList())),
      taskFinished(task, SuccessResultImpl()),
    )

    val testCase = argumentCaptor<AndroidTestCase>()
    val testSuite = argumentCaptor<AndroidTestSuite>()
    verify(view).onTestCaseFinished(any(), any(), testCase.capture())
    verify(view).onTestSuiteFinished(any(), testSuite.capture())
    assertThat(testCase.firstValue.result).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(testCase.firstValue.errorStackTrace).isEqualTo("the stack trace")
    assertThat(testSuite.firstValue.result).isEqualTo(AndroidTestSuiteResult.FAILED)
  }

  @Test
  fun failsTheSuiteOfATaskThatFailsWithoutAFailedTest() {
    val view = createView()

    process(
      view,
      output(task, "[additionalTestArtifacts]deviceId=Preview\n"),
      started(classSuite, task, suiteDescriptor(className)),
      started(test, classSuite, testDescriptor("GreetingPreview")),
      finished(test, classSuite, testDescriptor("GreetingPreview"), SuccessResult(10, 20, false)),
      finished(classSuite, task, suiteDescriptor(className), SuccessResult(1, 30, false)),
      taskFinished(task, FailureResultImpl()),
    )

    val testSuite = argumentCaptor<AndroidTestSuite>()
    verify(view).onTestSuiteFinished(any(), testSuite.capture())
    assertThat(testSuite.firstValue.result).isEqualTo(AndroidTestSuiteResult.FAILED)
  }

  @Test
  fun passesOutputWithTheIdentifierOfTheTestOrSuiteThatWroteIt() {
    val adaptor = mock<TestSuiteViewAdaptor>()
    val view = createView(adaptor)
    val testIdentifier = TestIdentifier(test, classSuite, "GreetingPreview", className)

    process(
      view,
      output(task, "from the test executor\n"),
      started(classSuite, task, suiteDescriptor(className)),
      started(test, classSuite, testDescriptor("GreetingPreview")),
      output(test, "from the test\n", isStdOut = false),
    )

    adaptor.inOrder {
      verify(adaptor).onBeforeSuite(TestIdentifier(task, "", "", ""), view)
      verify(adaptor).onOutput(TestIdentifier(task, "", "", ""), "from the test executor\n", OutputContentType.STD_OUT, view)
      verify(adaptor).onBeforeSuite(TestIdentifier(classSuite, task, className, className), view)
      verify(adaptor).onBeforeTest(testIdentifier, view)
      verify(adaptor).onOutput(testIdentifier, "from the test\n", OutputContentType.STD_ERR, view)
    }
  }

  @Test
  fun reportsAParameterizedTestAsASuite() {
    val adaptor = mock<TestSuiteViewAdaptor>()
    val view = createView(adaptor)
    val parameterized = "[1] > [parameterized()] > [Test class $className] > [Task :app:validateDebugScreenshotTest]"
    val descriptor = TestOperationDescriptor("parameterized()", 0, "parameterized()", className, "parameterized()")
    val result = SuccessResult(1, 2, false)

    process(
      view,
      started(classSuite, task, suiteDescriptor(className)),
      started(parameterized, classSuite, descriptor),
      finished(parameterized, classSuite, descriptor, result),
    )

    val identifier = TestIdentifier(parameterized, classSuite, "parameterized()", className)
    adaptor.inOrder {
      verify(adaptor).onBeforeSuite(identifier, view)
      verify(adaptor).onAfterSuite(identifier, result, view)
    }
  }

  @Test
  fun ignoresEventsOfTasksWithoutTests() {
    val adaptor = mock<TestSuiteViewAdaptor>()
    val view = createView(adaptor)
    val compileTask = "[1] > [Task :app:compileDebugKotlin]"

    process(
      view,
      ExternalSystemTaskNotificationEvent(taskId, "Building"),
      ExternalSystemTaskExecutionEvent(
        taskId,
        ExternalSystemStartEvent(compileTask, null, TaskOperationDescriptor("Task :app:compileDebugKotlin", 0, ":app:compileDebugKotlin")),
      ),
      taskFinished(compileTask, SuccessResultImpl()),
    )

    verifyNoInteractions(adaptor)
  }

  /** Creates a view that uses [adaptor] or, without one, the adaptor for the engines that report their device in the test output. */
  private fun createView(adaptor: TestSuiteViewAdaptor? = null): AndroidTestSuiteView {
    val runConfiguration = mock<RunConfiguration>()
    if (adaptor != null) {
      val provider =
        object : TestSuiteViewAdaptorProvider {
          override fun getAdaptor(runConfiguration: RunConfiguration?): TestSuiteViewAdaptor = adaptor
        }
      ExtensionPointName.create<TestSuiteViewAdaptorProvider>(TestSuiteViewAdaptorProvider.ADAPTOR_PROVIDER_EP_NAME.name)
        .point
        .registerExtension(provider, projectRule.fixture.testRootDisposable)
    }
    val userDataHolder = UserDataHolderBase()
    val view = mock<AndroidTestSuiteView>()
    doAnswer(delegatesTo<UserDataHolderEx>(userDataHolder)).whenever(view).getUserData<Any>(any())
    doAnswer(delegatesTo<UserDataHolderEx>(userDataHolder)).whenever(view).putUserDataIfAbsent<Any>(any(), any())
    whenever(view.runConfiguration).thenReturn(runConfiguration)
    return view
  }

  private fun process(view: AndroidTestSuiteView, vararg events: ExternalSystemTaskNotificationEvent) {
    events.forEach { consoleManager.onStatusChange(view, it) }
  }

  private fun suiteDescriptor(name: String) = TestOperationDescriptor("Test class $name", 0, name, className, null)

  private fun testDescriptor(methodName: String) = TestOperationDescriptor("Test $methodName($className)", 0, null, className, methodName)

  private fun started(id: String, parentId: String, descriptor: TestOperationDescriptor) =
    ExternalSystemTaskExecutionEvent(taskId, ExternalSystemStartEvent(id, parentId, descriptor))

  private fun finished(id: String, parentId: String, descriptor: TestOperationDescriptor, result: OperationResult) =
    ExternalSystemTaskExecutionEvent(taskId, ExternalSystemFinishEvent(id, parentId, descriptor, result))

  private fun output(ownerId: String, text: String, isStdOut: Boolean = true) =
    ExternalSystemTaskExecutionEvent(
      taskId,
      ExternalSystemMessageEvent(
        "[1] > [output] > $ownerId",
        ownerId,
        TestOperationDescriptor("output", 0, null, null, null),
        isStdOut,
        text,
        text,
      ),
    )

  private fun taskFinished(id: String, result: EventResult) =
    ExternalSystemBuildEvent(taskId, FinishEvent.builder(id, ":app:validateDebugScreenshotTest", result).build())
}
