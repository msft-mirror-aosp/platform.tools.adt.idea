/*
 * Copyright (C) 2019 The Android Open Source Project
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
package com.android.build.attribution.analyzers

import com.android.build.attribution.data.PluginContainer
import com.android.build.attribution.data.TaskContainer
import com.android.buildanalyzer.common.AndroidGradlePluginAttributionData
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.mockito.kotlin.mock

class TasksConfigurationIssuesAnalyzerTest {

  @Test
  fun testTasksConfigurationIssuesAnalyzer() {
    val taskContainer = TaskContainer()
    val pluginContainer = PluginContainer()
    val scriptPlugin = createScriptPluginIdentifierStub("build.gradle")
    val task1Event = createTaskFinishEventStub(":app:overlappingOutputTask1", scriptPlugin, emptyList(), 0L, 10L)
    val task2Event = createTaskFinishEventStub(":app:overlappingOutputTask2", scriptPlugin, listOf(task1Event), 10L, 20L)
    taskContainer.getTask(task1Event, pluginContainer)
    taskContainer.getTask(task2Event, pluginContainer)

    val analyzer = TasksConfigurationIssuesAnalyzer(taskContainer)
    analyzer.onBuildStart()
    analyzer.receiveBuildAttributionReport(
      AndroidGradlePluginAttributionData(
        tasksSharingOutput =
          mapOf("app/build/outputs/shared_output" to listOf(":app:overlappingOutputTask1", ":app:overlappingOutputTask2"))
      )
    )
    analyzer.runPostBuildAnalysis(mock(), mock())

    val results = analyzer.result.tasksSharingOutput
    assertThat(results).hasSize(1)
    val tasksSharingOutput = results[0]

    assertThat(tasksSharingOutput.outputFilePath).isEqualTo("app/build/outputs/shared_output")
    assertThat(tasksSharingOutput.taskList).hasSize(2)

    assertThat(tasksSharingOutput.taskList[0].getTaskPath()).isEqualTo(":app:overlappingOutputTask1")
    assertThat(tasksSharingOutput.taskList[0].originPlugin.toString()).isEqualTo("script :app:build.gradle")

    assertThat(tasksSharingOutput.taskList[1].getTaskPath()).isEqualTo(":app:overlappingOutputTask2")
    assertThat(tasksSharingOutput.taskList[1].originPlugin.toString()).isEqualTo("script :app:build.gradle")
  }
}
