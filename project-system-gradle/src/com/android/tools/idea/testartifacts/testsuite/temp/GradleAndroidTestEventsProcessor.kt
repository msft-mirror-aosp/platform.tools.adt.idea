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

import com.android.tools.idea.testartifacts.instrumented.testsuite.view.AndroidTestSuiteView
import com.android.tools.idea.testartifacts.testsuite.temp.TestSuiteViewAdaptor.OutputContentType
import com.android.tools.idea.testartifacts.testsuite.temp.TestSuiteViewAdaptor.TestIdentifier
import com.intellij.build.events.FailureResult as TaskFailureResult
import com.intellij.build.events.FinishEvent
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemBuildEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemFinishEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemMessageEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemProgressEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemStartEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemTaskExecutionEvent
import com.intellij.openapi.externalSystem.model.task.event.FailureResult
import com.intellij.openapi.externalSystem.model.task.event.SuccessResult
import com.intellij.openapi.externalSystem.model.task.event.TestOperationDescriptor
import com.intellij.openapi.util.Key

/**
 * Feeds the test events that Gradle reports through the Tooling API, in the form the IntelliJ Gradle plugin converts them to, to the
 * [TestSuiteViewAdaptor] of an [AndroidTestSuiteView].
 *
 * The Gradle plugin reports no events for the "Gradle Test Run" and "Gradle Test Executor" suites of a test task. Their children and their
 * output name the task as the parent instead. So the task stands in as their suite: its suite starts when a test event first names the
 * task, and finishes with the task.
 */
internal class GradleAndroidTestEventsProcessor
private constructor(private val adaptor: TestSuiteViewAdaptor, private val executionConsole: AndroidTestSuiteView) {
  /** The tests and suites that have started, by event ID. */
  private val identifiers = mutableMapOf<String, TestIdentifier>()

  /** The event IDs of the tasks that stand in as suites, each with whether a test or suite right under it has failed. */
  private val taskSuites = mutableMapOf<String, Boolean>()

  private fun process(event: ExternalSystemTaskNotificationEvent) {
    when (event) {
      is ExternalSystemTaskExecutionEvent -> {
        val progressEvent = event.progressEvent
        val descriptor = progressEvent.descriptor as? TestOperationDescriptor ?: return
        when (progressEvent) {
          is ExternalSystemStartEvent -> {
            val identifier = identifier(progressEvent, descriptor)
            identifiers[identifier.id] = identifier
            if (descriptor.isSuite) adaptor.onBeforeSuite(identifier, executionConsole)
            else adaptor.onBeforeTest(identifier, executionConsole)
          }
          is ExternalSystemFinishEvent -> {
            val identifier = identifier(progressEvent, descriptor)
            val result = progressEvent.operationResult
            if (result is FailureResult && identifier.parentId in taskSuites) {
              taskSuites[identifier.parentId] = true
            }
            if (descriptor.isSuite) {
              adaptor.onAfterSuite(identifier, result, executionConsole)
            } else {
              adaptor.onAfterTest(identifier, result, executionConsole)
            }
          }
          is ExternalSystemMessageEvent -> {
            val writer = started(progressEvent.parentEventId ?: return)
            val contentType = if (progressEvent.isStdOut) OutputContentType.STD_OUT else OutputContentType.STD_ERR
            adaptor.onOutput(writer, progressEvent.message.orEmpty(), contentType, executionConsole)
          }
        }
      }
      is ExternalSystemBuildEvent -> {
        val finishEvent = event.buildEvent as? FinishEvent ?: return
        val taskId = finishEvent.id as? String ?: return
        val hasFailedTests = taskSuites.remove(taskId) ?: return
        val time = finishEvent.eventTime
        val result =
          if (hasFailedTests || finishEvent.result is TaskFailureResult) FailureResult(time, time, emptyList())
          else SuccessResult(time, time, false)
        adaptor.onAfterSuite(identifiers.getValue(taskId), result, executionConsole)
      }
    }
  }

  private fun identifier(event: ExternalSystemProgressEvent<*>, descriptor: TestOperationDescriptor): TestIdentifier {
    val parentId = event.parentEventId?.also { started(it) }.orEmpty()
    val name = if (descriptor.isSuite) descriptor.suiteName else descriptor.methodName
    return TestIdentifier(event.eventId, parentId, name.orEmpty(), descriptor.className.orEmpty())
  }

  /**
   * Returns the test or suite with the given event ID. An ID that no test or suite has started with is the ID of a task, whose suite
   * starts.
   */
  private fun started(id: String): TestIdentifier =
    identifiers.getOrPut(id) {
      TestIdentifier(id, "", "", "").also {
        taskSuites[id] = false
        adaptor.onBeforeSuite(it, executionConsole)
      }
    }

  companion object {
    private val PROCESSOR_KEY =
      Key.create<GradleAndroidTestEventsProcessor>("com.android.tools.idea.testartifacts.testsuite.temp.PROCESSOR_KEY")

    @JvmStatic
    fun onStatusChange(executionConsole: AndroidTestSuiteView, event: ExternalSystemTaskNotificationEvent) {
      val processor =
        executionConsole.getUserData(PROCESSOR_KEY)
          ?: executionConsole.putUserDataIfAbsent(
            PROCESSOR_KEY,
            GradleAndroidTestEventsProcessor(
              executionConsole.putUserDataIfAbsent(
                GradleAndroidTestsExecutionConsoleOutputProcessor.ADAPTOR_KEY,
                GradleAndroidTestsExecutionConsoleOutputProcessor.getAdaptor(executionConsole),
              ),
              executionConsole,
            ),
          )
      processor.process(event)
    }
  }
}

/** Whether the descriptor is of a suite, by the rule of `GradleTestEventsProcessor` in the IntelliJ Gradle plugin. */
private val TestOperationDescriptor.isSuite: Boolean
  get() = methodName.isNullOrEmpty() || (className != null && suiteName == methodName)
