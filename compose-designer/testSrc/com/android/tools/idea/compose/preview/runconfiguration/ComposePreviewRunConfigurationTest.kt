/*
 * Copyright (C) 2018 The Android Open Source Project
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
package com.android.tools.idea.compose.preview.runconfiguration

import com.android.AndroidProjectTypes
import com.android.tools.idea.compose.ComposeProjectRule
import com.android.tools.idea.compose.preview.message
import com.android.tools.idea.run.ApkProvisionException
import com.android.tools.idea.run.ApplicationIdProvider
import com.android.tools.idea.run.ValidationError
import com.android.tools.idea.testing.addFileToProjectAndInvalidate
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.ComposeDeployEvent
import com.intellij.execution.ExecutionException
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jdom.Element
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.android.util.AndroidBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ComposePreviewRunConfigurationTest {

  private lateinit var runConfiguration: ComposePreviewRunConfiguration

  @get:Rule val projectRule = ComposeProjectRule()

  private val project
    get() = projectRule.project

  @Before
  fun setUp() {
    val runConfigurationFactory = ComposePreviewRunConfigurationType().configurationFactories[0]
    runConfiguration = ComposePreviewRunConfiguration(project, runConfigurationFactory)
  }

  @Test
  fun testActivityExtraFlagOptions() {
    runConfiguration.composableMethodFqn = "com.mycomposeapp.SomeClass.SomeComposable"
    runConfiguration.providerClassFqn = "com.mycomposeapp.ProviderClass"
    runConfiguration.providerIndex = 3

    assertEquals(
      "--es composable com.mycomposeapp.SomeClass.SomeComposable" +
        " --es parameterProviderClassName com.mycomposeapp.ProviderClass" +
        " --ei parameterProviderIndex 3",
      runConfiguration.ACTIVITY_EXTRA_FLAGS,
    )
  }

  @Test
  fun testTriggerSourceType() {
    assertEquals(ComposeDeployEvent.ComposeDeployEventType.UNKNOWN_EVENT_TYPE, runConfiguration.triggerSource.eventType)
    runConfiguration.triggerSource = ComposePreviewRunConfiguration.TriggerSource.GUTTER
    assertEquals(ComposeDeployEvent.ComposeDeployEventType.DEPLOY_FROM_GUTTER, runConfiguration.triggerSource.eventType)
    runConfiguration.triggerSource = ComposePreviewRunConfiguration.TriggerSource.TOOLBAR
    assertEquals(ComposeDeployEvent.ComposeDeployEventType.DEPLOY_FROM_TOOLBAR, runConfiguration.triggerSource.eventType)
  }

  @Test
  fun testReadExternal() {
    assertNull(runConfiguration.composableMethodFqn)
    assertNull(runConfiguration.providerClassFqn)
    assertEquals(-1, runConfiguration.providerIndex)

    val testConfig =
      // language=xml
      """
      <root>
        <compose-preview-run-configuration composable-fqn="com.example.MyClassKt.ExampleComposable"
                                           parameter-provider-class-name="com.example.MyClassKt.MyProvider"
                                           parameter-provider-index="1"/>
      </root>
      """
        .trimIndent()

    runConfiguration.readExternal(JDOMUtil.load(testConfig))

    assertEquals("com.example.MyClassKt.ExampleComposable", runConfiguration.composableMethodFqn)
    assertEquals("com.example.MyClassKt.MyProvider", runConfiguration.providerClassFqn)
    assertEquals(1, runConfiguration.providerIndex)
  }

  @Test
  fun testWriteExternal() {
    runConfiguration.composableMethodFqn = "com.example.MyClassKt.ExampleComposable"
    runConfiguration.providerClassFqn = "com.example.MyClassKt.MyProvider"
    runConfiguration.providerIndex = 1

    val testElement = Element("test")
    runConfiguration.writeExternal(testElement)

    val config = JDOMUtil.write(testElement)
    assertTrue(
      config.contains(
        "<compose-preview-run-configuration " +
          "composable-fqn=\"com.example.MyClassKt.ExampleComposable\" " +
          "parameter-provider-class-name=\"com.example.MyClassKt.MyProvider\" " +
          "parameter-provider-index=\"1\" />"
      )
    )
  }

  @Test
  fun testIsTestConfiguration() {
    assertFalse(runConfiguration.isTestConfiguration)

    runConfiguration.setModule(projectRule.module)
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    facet.configuration.setProjectType(AndroidProjectTypes.PROJECT_TYPE_APP)
    assertFalse(runConfiguration.isTestConfiguration)

    facet.configuration.setProjectType(AndroidProjectTypes.PROJECT_TYPE_LIBRARY)
    assertTrue(runConfiguration.isTestConfiguration)
  }

  @Test
  fun testValidateLibraryModuleWithoutAndroidTest() {
    val factory = ComposePreviewRunConfigurationType().configurationFactories[0]
    val configurationWithoutTestPackage =
      object : ComposePreviewRunConfiguration(project, factory) {
        override fun getApplicationIdProvider(): ApplicationIdProvider =
          object : ApplicationIdProvider {
            override fun getPackageName(): String = throw ApkProvisionException("Unable to obtain test package.")

            override fun getTestPackageName(): String = throw ApkProvisionException("Unable to obtain test package.")
          }
      }
    configurationWithoutTestPackage.setModule(projectRule.module)
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    facet.configuration.projectType = AndroidProjectTypes.PROJECT_TYPE_LIBRARY

    val errors = configurationWithoutTestPackage.validate(null)
    assertThat(errors.map { it.message }).contains(message("run.configuration.library.no.android.test"))
  }

  @Test
  fun testValidateLibraryModuleWithAndroidTest() {
    val factory = ComposePreviewRunConfigurationType().configurationFactories[0]
    val configurationWithTestPackage =
      object : ComposePreviewRunConfiguration(project, factory) {
        override fun getApplicationIdProvider(): ApplicationIdProvider =
          object : ApplicationIdProvider {
            override fun getPackageName(): String = "com.example.lib.test"

            override fun getTestPackageName(): String = "com.example.lib.test"
          }
      }
    configurationWithTestPackage.setModule(projectRule.module)
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    facet.configuration.projectType = AndroidProjectTypes.PROJECT_TYPE_LIBRARY

    val errors = configurationWithTestPackage.validate(null)
    assertThat(errors.map { it.message }).doesNotContain(message("run.configuration.library.no.android.test"))
  }

  @Test
  fun testValidateWithNonNullComposableMethodFqnOffEdtAndFromValidateBeforeRun() {
    projectRule.fixture.addFileToProjectAndInvalidate(
      "src/com/example/MyPreview.kt",
      """
      package com.example
      import androidx.compose.runtime.Composable
      import androidx.compose.ui.tooling.preview.Preview
      @Preview
      @Composable
      fun MyPreview() {}
      """
        .trimIndent(),
    )
    val factory = ComposePreviewRunConfigurationType().configurationFactories[0]
    val config =
      object : ComposePreviewRunConfiguration(project, factory) {
        override fun getApplicationIdProvider(): ApplicationIdProvider =
          object : ApplicationIdProvider {
            override fun getPackageName(): String = "com.example.app"

            override fun getTestPackageName(): String = "com.example.app.test"
          }

        fun callValidateBeforeRun() {
          validateBeforeRun(DefaultRunExecutor.getRunExecutorInstance(), DataContext.EMPTY_CONTEXT)
        }
      }
    config.setModule(projectRule.module)
    config.composableMethodFqn = "com.example.MyPreviewKt.MyPreview"

    // Background thread without an outer ReadAction must not throw ReadAccessNotAllowedException.
    assertFalse(ApplicationManager.getApplication().isDispatchThread)
    assertFalse(ApplicationManager.getApplication().isReadAccessAllowed)
    val validErrors = config.validate(null)
    assertThat(validErrors.map { it.message })
      .doesNotContain(message("run.configuration.no.valid.composable.set", config.composableMethodFqn!!))

    // Background thread while already holding an outer ReadAction exercises the nested NBRA path
    // (ExecutionManagerImpl -> RunManagerImpl.canRunConfiguration -> checkConfiguration -> validate).
    val validUnderReadLockErrors = ReadAction.compute<List<ValidationError>, RuntimeException> { config.validate(null) }
    assertThat(validUnderReadLockErrors.map { it.message })
      .doesNotContain(message("run.configuration.no.valid.composable.set", config.composableMethodFqn!!))

    // EDT validate(null) exercises isValidComposableSet()'s runWithModalProgressBlocking path directly.
    val validEdtErrors = runInEdtAndGet { config.validate(null) }
    assertThat(validEdtErrors.map { it.message })
      .doesNotContain(message("run.configuration.no.valid.composable.set", config.composableMethodFqn!!))

    // validateBeforeRun from EDT also runs synchronously through the same EDT runWithModalProgressBlocking path.
    // ComposeProjectRule uses an in-memory project without an Android SDK, so the missing-SDK error is reported.
    val executionException = assertThrows(ExecutionException::class.java) { runInEdtAndWait { config.callValidateBeforeRun() } }
    assertThat(executionException).hasMessageThat().isEqualTo(AndroidBundle.message("select.platform.error"))

    // Non-existent composable produces the expected fatal error both off-EDT and on-EDT.
    config.composableMethodFqn = "com.example.MyPreviewKt.MissingPreview"
    val invalidErrors = config.validate(null)
    assertThat(invalidErrors.map { it.message })
      .contains(message("run.configuration.no.valid.composable.set", config.composableMethodFqn!!))
    val invalidEdtErrors = runInEdtAndGet { config.validate(null) }
    assertThat(invalidEdtErrors.map { it.message })
      .contains(message("run.configuration.no.valid.composable.set", config.composableMethodFqn!!))
  }

  @Test
  fun testValidateInDumbModeDoesNotThrowIndexNotReadyException() {
    val factory = ComposePreviewRunConfigurationType().configurationFactories[0]
    val config =
      object : ComposePreviewRunConfiguration(project, factory) {
        override fun getApplicationIdProvider(): ApplicationIdProvider =
          object : ApplicationIdProvider {
            override fun getPackageName(): String = "com.example.app"

            override fun getTestPackageName(): String = "com.example.app.test"
          }
      }
    config.setModule(projectRule.module)
    config.composableMethodFqn = "com.example.MyPreviewKt.MyPreview"

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      val errors = config.validate(null)
      assertThat(errors.map { it.message })
        .doesNotContain(message("run.configuration.no.valid.composable.set", config.composableMethodFqn!!))

      config.composableMethodFqn = null
      assertThat(config.validate(null).map { it.message }).contains(message("run.configuration.no.valid.composable.set", ""))

      config.composableMethodFqn = ""
      assertThat(config.validate(null).map { it.message }).contains(message("run.configuration.no.valid.composable.set", ""))

      config.composableMethodFqn = "   "
      assertThat(config.validate(null).map { it.message }).contains(message("run.configuration.no.valid.composable.set", "   "))
    }
  }
}
