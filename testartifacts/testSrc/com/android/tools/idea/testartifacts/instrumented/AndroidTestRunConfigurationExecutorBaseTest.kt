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
package com.android.tools.idea.testartifacts.instrumented

import com.android.tools.idea.execution.common.AndroidExecutionException
import com.android.tools.idea.gradle.project.sync.snapshots.LightGradleTestProjects
import com.android.tools.idea.projectsystem.gradle.getAndroidTestModule
import com.android.tools.idea.run.ApkProvisionException
import com.android.tools.idea.run.ApplicationIdProvider
import com.android.tools.idea.run.DefaultStudioProgramRunner
import com.android.tools.idea.testartifacts.instrumented.testsuite.export.ImportAndroidTestMatrixRunProfile
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.gradleModule
import com.google.common.truth.Truth.assertThat
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressIndicator
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Unit tests for [AndroidTestRunConfigurationExecutorBase]. */
@RunWith(JUnit4::class)
class AndroidTestRunConfigurationExecutorBaseTest {
  @get:Rule val projectRule = AndroidProjectRule.testProject(LightGradleTestProjects.SIMPLE_APPLICATION)

  @Test
  fun configuration_isTheRunProfile() {
    val configuration = createConfiguration()

    assertThat(executorFor(configuration).configuration).isSameAs(configuration)
  }

  @Test
  fun configuration_ofImportedTestMatrix_isItsInitialConfiguration() {
    val configuration = createConfiguration()
    val importedRun = mock<ImportAndroidTestMatrixRunProfile>()
    whenever(importedRun.initialConfiguration).thenReturn(configuration)

    assertThat(executorFor(importedRun).configuration).isSameAs(configuration)
  }

  @Test
  fun constructor_withoutApplicationIdProvider_throws() {
    val configuration = createConfiguration(idProvider = null)

    val e = assertFailsWith<RuntimeException> { executorFor(configuration) }
    assertThat(e).hasMessageThat().isEqualTo("Can't get ApplicationIdProvider for AndroidTestRunConfiguration")
  }

  @Test
  fun constructor_forModuleWithoutAndroidFacet_throws() {
    val configuration = createConfiguration(module = projectRule.project.gradleModule(":")!!)

    val e = assertFailsWith<RuntimeException> { executorFor(configuration) }
    assertThat(e).hasMessageThat().isEqualTo("AndroidTestRunConfigurationExecutorBase shouldn't be invoked for module without facet")
  }

  @Test
  fun packageNames_comeFromApplicationIdProvider() {
    val idProvider = mock<ApplicationIdProvider>()
    whenever(idProvider.packageName).thenReturn("com.example.app")
    whenever(idProvider.testPackageName).thenReturn("com.example.app.test")
    val executor = executorFor(createConfiguration(idProvider))

    assertThat(executor.packageName()).isEqualTo("com.example.app")
    assertThat(executor.testPackageName()).isEqualTo("com.example.app.test")
  }

  @Test
  fun packageName_whenProviderFails_throwsExecutionException() {
    val idProvider = mock<ApplicationIdProvider>()
    whenever(idProvider.packageName).thenThrow(ApkProvisionException("No manifest"))
    val executor = executorFor(createConfiguration(idProvider))

    val e = assertFailsWith<ExecutionException> { executor.packageName() }
    assertThat(e).hasMessageThat().isEqualTo("Can't get application ID")
  }

  @Test
  fun testPackageName_whenProviderFails_throwsExecutionException() {
    val idProvider = mock<ApplicationIdProvider>()
    whenever(idProvider.testPackageName).thenThrow(ApkProvisionException("No manifest"))
    val executor = executorFor(createConfiguration(idProvider))

    val e = assertFailsWith<ExecutionException> { executor.testPackageName() }
    assertThat(e).hasMessageThat().isEqualTo("Can't get application ID")
  }

  @Test
  fun testPackageName_whenProviderHasNone_throwsWithErrorId() {
    val idProvider = mock<ApplicationIdProvider>()
    whenever(idProvider.testPackageName).thenReturn(null)
    val executor = executorFor(createConfiguration(idProvider))

    val e = assertFailsWith<AndroidExecutionException> { executor.testPackageName() }
    assertThat(e.errorId).isEqualTo("EMPTY_TEST_PACKAGE_NAME")
    assertThat(e).hasMessageThat().isEqualTo("Can't determine test package name")
  }

  @Test
  fun module_isTheAndroidTestModuleOfTheConfiguredModule() {
    val androidTestModule = projectRule.module.getAndroidTestModule()

    assertThat(androidTestModule).isNotNull()
    assertThat(executorFor(createConfiguration()).module()).isSameAs(androidTestModule)
  }

  @Test
  fun facet_isTheFacetOfTheAndroidTestModule() {
    val facet = executorFor(createConfiguration()).facet()

    assertThat(facet.module).isSameAs(projectRule.module.getAndroidTestModule())
  }

  @Test
  fun startDebuggerSession_withoutDebugger_throws() {
    val configuration = createConfiguration()
    configuration.androidDebuggerContext.debuggerType = "NoSuchDebugger"
    val executor = executorFor(configuration)

    val e = assertFailsWith<ExecutionException> { runBlocking { executor.startDebuggerSession() } }
    assertThat(e).hasMessageThat().isEqualTo("Unable to determine debugger to use for this launch")
  }

  private fun createConfiguration(
    idProvider: ApplicationIdProvider? = mock<ApplicationIdProvider>(),
    module: Module = projectRule.module,
  ): AndroidTestRunConfiguration {
    val configuration =
      object : AndroidTestRunConfiguration(projectRule.project, AndroidTestRunConfigurationType.getInstance().factory) {
        override fun getApplicationIdProvider() = idProvider
      }
    configuration.setModule(module)
    return configuration
  }

  private fun executorFor(runProfile: RunProfile) =
    ExposedExecutor(
      ExecutionEnvironmentBuilder(projectRule.project, DefaultRunExecutor.getRunExecutorInstance())
        .runProfile(runProfile)
        .runner(DefaultStudioProgramRunner())
        .build()
    )
}

/** Exposes the protected members that [AndroidTestRunConfigurationExecutorBase] provides to its subclasses. */
private class ExposedExecutor(env: ExecutionEnvironment) : AndroidTestRunConfigurationExecutorBase(env) {
  fun packageName() = packageName

  fun testPackageName() = testPackageName

  fun module() = module

  fun facet() = facet

  // The debugger checks run before the device, the application context, and the console are used.
  suspend fun startDebuggerSession() = startDebuggerSession(EmptyProgressIndicator(), mock(), mock(), mock())

  override fun run(indicator: ProgressIndicator): RunContentDescriptor = throw UnsupportedOperationException()

  override fun debug(indicator: ProgressIndicator): RunContentDescriptor? = throw UnsupportedOperationException()
}
