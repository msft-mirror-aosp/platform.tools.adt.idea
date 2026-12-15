/*
 * Copyright 2016 The Bazel Authors. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.idea.blaze.base.run

import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.Futures
import com.google.idea.blaze.base.BlazeTestCase
import com.google.idea.blaze.base.dependencies.TargetInfo
import com.google.idea.blaze.base.issueparser.BlazeIssueParserProvider
import com.google.idea.blaze.base.model.primitives.Kind
import com.google.idea.blaze.base.model.primitives.Label
import com.google.idea.blaze.base.projectview.ProjectViewManager
import com.google.idea.blaze.base.projectview.ProjectViewSet
import com.google.idea.blaze.base.run.confighandler.BlazeCommandGenericRunConfigurationHandlerProvider
import com.google.idea.blaze.base.run.confighandler.BlazeCommandGenericRunConfigurationRunner
import com.google.idea.blaze.base.run.confighandler.BlazeCommandGenericRunConfigurationRunner.BlazeCommandRunProfileState
import com.google.idea.blaze.base.run.confighandler.BlazeCommandRunConfigurationHandlerProvider
import com.google.idea.blaze.base.run.confighandler.BlazeCommandRunConfigurationRunner
import com.google.idea.blaze.base.run.targetfinder.TargetFinder
import com.google.idea.blaze.base.scope.BlazeContext
import com.google.idea.blaze.base.settings.BazelImportSettingsManager
import com.google.idea.blaze.base.settings.BuildSystemName
import com.google.idea.common.experiments.ExperimentService
import com.google.idea.common.experiments.MockExperimentService
import com.intellij.execution.ExecutionException
import com.intellij.execution.RunManager
import com.intellij.execution.RunManagerEx
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.filters.TextConsoleBuilderFactoryImpl
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.project.Project
import java.nio.file.Path
import java.util.concurrent.Future
import org.jdom.Element
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** Tests for [BlazeCommandRunConfiguration]. */
@RunWith(JUnit4::class)
class BlazeCommandRunConfigurationTest : BlazeTestCase() {
  private val type = BlazeCommandRunConfigurationType()
  private lateinit var configuration: BlazeCommandRunConfiguration
  private lateinit var importSettingsManager: FakeBazelImportSettingsManager

  override fun initTest(applicationServices: Container, projectServices: Container) {
    super.initTest(applicationServices, projectServices)

    importSettingsManager = FakeBazelImportSettingsManager()
    projectServices.register(BazelImportSettingsManager::class.java, importSettingsManager)
    projectServices.register(ProjectViewManager::class.java, FakeProjectViewManager(importSettingsManager))

    val runManager = mock(RunManagerEx::class.java)
    val beforeRunTask = BlazeBeforeRunTaskProvider().createTask(mock(BlazeCommandRunConfiguration::class.java))!!
    `when`(runManager.getBeforeRunTasks(any())).thenReturn(listOf(beforeRunTask))
    projectServices.register(RunManager::class.java, runManager)

    applicationServices.register(ExperimentService::class.java, MockExperimentService())
    applicationServices.register(TextConsoleBuilderFactory::class.java, TextConsoleBuilderFactoryImpl())
    registerExtensionPoint(Kind.Provider.EP_NAME, Kind.Provider::class.java)
    applicationServices.register(Kind.ApplicationState::class.java, Kind.ApplicationState())
    registerExtensionPoint(BlazeIssueParserProvider.EP_NAME, BlazeIssueParserProvider::class.java)

    val targetFinderEp = registerExtensionPoint(TargetFinder.EP_NAME, TargetFinder::class.java)
    targetFinderEp.registerExtension(MockTargetFinder())

    val handlerProviderEp =
      registerExtensionPoint(BlazeCommandRunConfigurationHandlerProvider.EP_NAME, BlazeCommandRunConfigurationHandlerProvider::class.java)
    handlerProviderEp.registerExtension(MockBlazeCommandRunConfigurationHandlerProvider())
    handlerProviderEp.registerExtension(BlazeCommandGenericRunConfigurationHandlerProvider())

    this.configuration = this.type.factory.createTemplateConfiguration(project) as BlazeCommandRunConfiguration
  }

  @Test
  fun readAndWriteShouldMatch() {
    val label = Label.create("//package:rule")
    configuration.setTargetPattern(label.toString())

    val element = Element("test")
    configuration.writeExternal(element)
    val readConfiguration = type.factory.createTemplateConfiguration(project) as BlazeCommandRunConfiguration
    readConfiguration.readExternal(element)

    assertThat(readConfiguration.targetPatterns).containsExactly(label.toString())
  }

  @Test
  fun readAndWriteShouldHandleNulls() {
    val element = Element("test")
    configuration.writeExternal(element)
    val readConfiguration = type.factory.createTemplateConfiguration(project) as BlazeCommandRunConfiguration
    readConfiguration.readExternal(element)

    assertThat(readConfiguration.targetPatterns).isEqualTo(configuration.targetPatterns)
  }

  @Test
  fun checkConfiguration_nonBlazeProject_throwsRuntimeConfigurationError() {
    val checkedInConfig = loadCheckedInGenericRunConfiguration()
    setNonBlazeProject()

    val error = assertThrows(RuntimeConfigurationError::class.java) { checkedInConfig.checkConfiguration() }

    assertThat(error).hasMessageThat().contains("requires a")
  }

  @Test
  fun checkConfiguration_missingWorkspaceRoot_throwsRuntimeConfigurationError() {
    val checkedInConfig = loadCheckedInGenericRunConfiguration()
    importSettingsManager.workspaceRoot = null

    val error = assertThrows(RuntimeConfigurationError::class.java) { checkedInConfig.checkConfiguration() }

    assertThat(error).hasMessageThat().contains("requires a")
  }

  @Test
  fun checkConfiguration_blazeProject_succeeds() {
    val checkedInConfig = loadCheckedInGenericRunConfiguration()

    checkedInConfig.checkConfiguration()
  }

  @Test
  fun getState_nonBlazeProject_throwsExecutionException() {
    val checkedInConfig = loadCheckedInGenericRunConfiguration()
    setNonBlazeProject()
    val env = createExecutionEnvironment(checkedInConfig)

    val error = assertThrows(ExecutionException::class.java) { checkedInConfig.getState(env.executor, env) }

    assertThat(error).hasMessageThat().contains("requires a")
  }

  @Test
  fun getState_blazeProject_returnsRunProfileState() {
    val checkedInConfig = loadCheckedInGenericRunConfiguration()
    val env = createExecutionEnvironment(checkedInConfig)

    val state = checkedInConfig.getState(env.executor, env)

    assertThat(state).isInstanceOf(BlazeCommandRunProfileState::class.java)
    assertThat(env.getCopyableUserData(BlazeCommandRunConfigurationRunner.RUNNER_KEY))
      .isInstanceOf(BlazeCommandGenericRunConfigurationRunner::class.java)
  }

  @Test
  fun genericRunner_nonBlazeProject_throwsExecutionException() {
    val checkedInConfig = loadCheckedInGenericRunConfiguration()
    setNonBlazeProject()
    val env = createExecutionEnvironment(checkedInConfig)

    val error =
      assertThrows(ExecutionException::class.java) {
        BlazeCommandGenericRunConfigurationRunner().getRunProfileState(env.executor, env)
      }

    assertThat(error).hasMessageThat().contains("requires a")
  }

  @Test
  fun runProfileState_nonBlazeProject_executeThrowsExecutionException() {
    val checkedInConfig = loadCheckedInGenericRunConfiguration()
    setNonBlazeProject()
    val env = createExecutionEnvironment(checkedInConfig)

    val state = BlazeCommandRunProfileState(env)
    val error = assertThrows(ExecutionException::class.java) { state.execute(env.executor, mock(ProgramRunner::class.java)) }

    assertThat(error).hasMessageThat().contains("requires a")
  }

  @Test
  fun runProfileState_missingProjectViewSet_executeThrowsExecutionException() {
    val checkedInConfig = loadCheckedInGenericRunConfiguration()
    importSettingsManager.projectViewSet = null
    val env = createExecutionEnvironment(checkedInConfig)

    val state = BlazeCommandRunProfileState(env)
    val error = assertThrows(ExecutionException::class.java) { state.execute(env.executor, mock(ProgramRunner::class.java)) }

    assertThat(error).hasMessageThat().contains("project view")
  }

  private fun setNonBlazeProject() {
    importSettingsManager.hasSettings = false
    importSettingsManager.workspaceRoot = null
    importSettingsManager.buildSystem = null
  }

  private fun loadCheckedInGenericRunConfiguration(): BlazeCommandRunConfiguration {
    val settingsElement =
      Element("blaze-settings").apply {
        setAttribute("handler-id", BlazeCommandGenericRunConfigurationHandlerProvider().id)
        setAttribute("blaze-command", "run")
        addContent(Element("blaze-target").setText("//tools/adt/idea/studio:android-studio"))
      }
    val configElement = Element("configuration").apply { addContent(settingsElement) }
    val loaded = type.factory.createTemplateConfiguration(project)
    loaded.readExternal(configElement)
    return loaded
  }

  private fun createExecutionEnvironment(runConfig: BlazeCommandRunConfiguration): ExecutionEnvironment {
    val executor = DefaultRunExecutor()
    return ExecutionEnvironmentBuilder(project, executor).runProfile(runConfig).runner(mock(ProgramRunner::class.java)).build()
  }

  private class FakeBazelImportSettingsManager : BazelImportSettingsManager {
    var hasSettings: Boolean = true
    override var workspaceRoot: Path? = Path.of("")
    override val projectName: String = "test-project"
    override val projectViewFilePath: Path? = null
    override var buildSystem: BuildSystemName? = BuildSystemName.Blaze
    override var projectViewSet: ProjectViewSet? = ProjectViewSet.builder().build()

    override fun hasImportSettings(): Boolean = hasSettings

    override fun reloadProjectView(): ProjectViewSet? = projectViewSet
  }

  private class FakeProjectViewManager(private val settingsManager: FakeBazelImportSettingsManager) : ProjectViewManager() {
    override fun getProjectViewSet(): ProjectViewSet? = settingsManager.projectViewSet

    override fun reloadProjectView(context: BlazeContext): ProjectViewSet? = settingsManager.projectViewSet

    override fun doLoadProjectView(context: BlazeContext, projectViewRootFile: Path, workspaceRoot: Path): ProjectViewSet =
      ProjectViewSet.EMPTY
  }

  private class MockTargetFinder : TargetFinder {
    override fun findTarget(project: Project, label: com.google.idea.blaze.common.Label): Future<TargetInfo?> {
      return Futures.immediateFuture(null)
    }
  }
}
