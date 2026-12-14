/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.idea.gradle.task.runsGradle

import com.android.tools.idea.gradle.project.sync.snapshots.AndroidCoreTestProject
import com.android.tools.idea.gradle.project.sync.snapshots.TestProjectDefinition.Companion.prepareTestProject
import com.android.tools.idea.gradle.task.AndroidGradleTaskManager
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidDevice
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestCase
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestCaseResult
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestSuite
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestSuiteResult
import com.android.tools.idea.testartifacts.instrumented.testsuite.view.AndroidTestSuiteView
import com.android.tools.idea.testartifacts.testsuite.GradleRunConfigurationExtension.BooleanOptions.SHOW_TEST_RESULT_IN_ANDROID_TEST_SUITE_VIEW
import com.android.tools.idea.testartifacts.testsuite.temp.GradleAndroidTestsExecutionConsoleManager
import com.android.tools.idea.testing.AndroidGradleTests
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.hookExecuteTasks
import com.google.common.truth.Expect
import com.google.common.truth.Truth.assertThat
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.externalSystem.model.ExternalSystemException
import com.intellij.openapi.externalSystem.model.LocationAwareExternalSystemException
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationEvent
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemTaskExecutionEvent
import com.intellij.openapi.externalSystem.model.task.event.TestOperationDescriptor
import com.intellij.openapi.externalSystem.service.ExternalSystemFacadeManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.util.UserDataHolderEx
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.writeText
import java.io.File
import kotlinx.coroutines.runBlocking
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.service.task.GradleTaskManager
import org.jetbrains.plugins.gradle.service.task.PredefinedVersionSpecificInitScript
import org.jetbrains.plugins.gradle.settings.GradleExecutionSettings
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.mockito.AdditionalAnswers.delegatesTo
import org.mockito.Mockito.doAnswer
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class AndroidGradleTaskManagerTest {
  @get:Rule val expect: Expect = Expect.createAndEnableStackTrace()

  @get:Rule val projectRule = AndroidProjectRule.withIntegrationTestEnvironment()

  @Test
  fun `app assembleDebug from root and app`() = runBlocking {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION)
    preparedProject.open { project ->
      val path = preparedProject.root
      val capturedRequests = project.hookExecuteTasks()
      val facadeManager = ExternalSystemFacadeManager.getInstance()
      val facade = facadeManager.getFacade(project, path.absolutePath, GradleConstants.SYSTEM_ID)
      val taskManager = facade.taskManager

      val externalSystemTaskId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, project)
      run {
        // 1) This is a common form used by Android Studio etc.
        val projectPath = path.absolutePath
        val settings = GradleExecutionSettings().apply { tasks = listOf(":app:assembleDebug") }
        taskManager.executeTasks(projectPath, externalSystemTaskId, settings)
      }
      run {
        // 2) This is a way in which tasks are invoked from the Gradle tool window and from Gradle run configurations, if configured this
        // way.
        val projectPath = path.resolve("app").absolutePath
        val settings = GradleExecutionSettings().apply { tasks = listOf("assembleDebug") }
        taskManager.executeTasks(projectPath, externalSystemTaskId, settings)
      }

      expect.that(capturedRequests).hasSize(2)

      expect.that(capturedRequests.getOrNull(0)?.taskId).isSameAs(externalSystemTaskId)
      expect.that(capturedRequests.getOrNull(0)?.project).isSameAs(project)
      expect.that(capturedRequests.getOrNull(0)?.rootProjectPath).isEqualTo(path)
      expect.that(capturedRequests.getOrNull(0)?.gradleTasks).isEqualTo(listOf(":app:assembleDebug"))

      expect.that(capturedRequests.getOrNull(1)?.taskId).isSameAs(externalSystemTaskId)
      expect.that(capturedRequests.getOrNull(1)?.project).isSameAs(project)
      expect.that(capturedRequests.getOrNull(1)?.rootProjectPath).isEqualTo(path.resolve("app"))
      expect.that(capturedRequests.getOrNull(1)?.gradleTasks).isEqualTo(listOf("assembleDebug"))
    }
  }

  @Test
  fun `Given invalid java home settings When executing any task Then no exception was thrown since invalid path is not specified to TAPI`() =
    runBlocking {
      val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION)
      preparedProject.open {
        val executionSettings =
          ExternalSystemApiUtil.getExecutionSettings<GradleExecutionSettings>(project, project.basePath!!, GradleConstants.SYSTEM_ID)
            .apply {
              tasks = listOf(":help")
              javaHome = "invalid"
            }

        val exception =
          assertThrows(ExternalSystemException::class.java) {
            AndroidGradleTaskManager()
              .executeTasks(
                project.basePath!!,
                ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, project),
                executionSettings,
                ExternalSystemTaskNotificationListener.NULL_OBJECT,
              )
          }

        assertThat(exception.cause).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(exception.message).contains("Supplied javaHome is not a valid folder")
      }
    }

  @Test
  fun `supports version-specific scripts`() = runBlocking {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION)
    preparedProject.open { project ->
      var capturedException: Exception? = null
      val executionSettings =
        ExternalSystemApiUtil.getExecutionSettings<GradleExecutionSettings>(project, project.basePath!!, GradleConstants.SYSTEM_ID).apply {
          tasks = listOf("foo")
        }
      val initScript =
        PredefinedVersionSpecificInitScript(
          script =
            """
            afterProject {
              it.tasks.register("foo") {
                println 'foo'
              }
            }
            """
              .trimIndent(),
          filePrefix = "fooTask",
          isApplicable = { v -> GradleVersion.version("7.0") < v },
        )
      executionSettings.putUserData(GradleTaskManager.VERSION_SPECIFIC_SCRIPTS_KEY, listOf(initScript))

      AndroidGradleTaskManager()
        .executeTasks(
          project.basePath!!,
          ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, project),
          executionSettings,
          object : ExternalSystemTaskNotificationListener {
            override fun onFailure(projectPath: String, id: ExternalSystemTaskId, exception: java.lang.Exception) {
              capturedException = exception
            }
          },
        )

      assertNull(capturedException)
    }
  }

  @Test
  fun `throws exception if gradle task execution fails`() = runBlocking {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION)
    preparedProject.open { project ->
      runWriteActionAndWait {
        val buildFile = VfsUtil.findFileByIoFile(projectRoot.resolve("app/build.gradle"), true)!!
        buildFile.writeText("**")
      }
      val executionSettings =
        ExternalSystemApiUtil.getExecutionSettings<GradleExecutionSettings>(project, project.basePath!!, GradleConstants.SYSTEM_ID).apply {
          tasks = listOf(":assembleDebug")
        }
      val exception =
        assertThrows(LocationAwareExternalSystemException::class.java) {
          AndroidGradleTaskManager()
            .executeTasks(
              project.basePath!!,
              ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, project),
              executionSettings,
              ExternalSystemTaskNotificationListener.NULL_OBJECT,
            )
        }

      assertThat(exception.message).contains("fails/project/app/build.gradle': 1: Unexpected input: '**' @ line 1, column 1")
    }
  }

  /**
   * Regression test for b/567713204. GradleTasksExecutorImpl must enable built-in (Tooling API) test events for Gradle 7.6+, mirroring
   * GradleTaskManager.setupBuiltInTestEvents in the IntelliJ Gradle plugin, which Studio bypasses. Without it, test events are only
   * reported via the legacy init-script test logger, which does not see test tasks in included builds ("Test events were not received").
   * This verifies that Tooling API test events (with a [TestOperationDescriptor]) are delivered to the notification listener.
   */
  @Test
  fun `enables built-in test events for test executions with Gradle 7_6 and above`() = runBlocking {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION)
    preparedProject.open { project ->
      val executionSettings =
        ExternalSystemApiUtil.getExecutionSettings<GradleExecutionSettings>(project, project.basePath!!, GradleConstants.SYSTEM_ID).apply {
          tasks = listOf(":app:testDebugUnitTest", "--tests", "google.simpleapplication.UnitTest.passingTest")
          isRunAsTest = true
        }

      val statusEvents = mutableListOf<ExternalSystemTaskNotificationEvent>()
      AndroidGradleTaskManager()
        .executeTasks(
          project.basePath!!,
          ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, project),
          executionSettings,
          object : ExternalSystemTaskNotificationListener {
            override fun onStatusChange(event: ExternalSystemTaskNotificationEvent) {
              statusEvents.add(event)
            }
          },
        )

      val testEvents =
        statusEvents.filterIsInstance<ExternalSystemTaskExecutionEvent>().filter { it.progressEvent.descriptor is TestOperationDescriptor }
      assertThat(testEvents).isNotEmpty()
    }
  }

  /**
   * Runs whose results are shown in AndroidTestSuiteView (e.g. AGP test suites such as Journeys, or screenshot tests) use built-in (Tooling
   * API) test events too. GradleAndroidTestsExecutionConsoleManager shows them in the view, on the device that the tests report in their
   * output.
   */
  @Test
  fun `shows built-in test events in Android Test Suite view`() = runBlocking {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION)
    addDeviceTest(preparedProject.root.resolve("app"), "google.simpleapplication")
    preparedProject.open { project ->
      val (view, output) = runForAndroidTestSuiteView(project, ":app:testDebugUnitTest", "--tests", "google.simpleapplication.DeviceTest")

      assertThat(output).doesNotContain("<ijLog>")
      verifyDeviceTestIsShown(view, "google.simpleapplication")
    }
  }

  /**
   * An included build that provides a plugin has already run tasks when its test task is requested, and Gradle then ignores the task graph
   * listeners of init scripts. So its tests only arrive as built-in test events.
   */
  @Test
  fun `shows tests of an included plugin build in Android Test Suite view`() = runBlocking {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION)
    val buildLogic = preparedProject.root.resolve("build-logic")
    buildLogic.resolve("src/main/java/buildlogic").mkdirs()
    buildLogic.resolve("settings.gradle").writeText("rootProject.name = 'build-logic'\n")
    buildLogic
      .resolve("build.gradle")
      .writeText(
        "plugins { id 'java-gradle-plugin' }\n" +
          "repositories {\n${AndroidGradleTests.getLocalRepositoriesForGroovy(emptyList())}\n}\n" +
          "gradlePlugin { plugins { marker { id = 'build.logic.marker'; implementationClass = 'buildlogic.MarkerPlugin' } } }\n"
      )
    buildLogic
      .resolve("src/main/java/buildlogic/MarkerPlugin.java")
      .writeText(
        """
        package buildlogic;

        import org.gradle.api.Plugin;
        import org.gradle.api.Project;

        public class MarkerPlugin implements Plugin<Project> {
          @Override
          public void apply(Project project) {}
        }
        """
          .trimIndent()
      )
    addDeviceTest(buildLogic, "buildlogic")
    preparedProject.root.resolve("settings.gradle").appendText("\nincludeBuild('build-logic')\n")
    val appBuildFile = preparedProject.root.resolve("app/build.gradle")
    appBuildFile.writeText("plugins { id 'build.logic.marker' }\n" + appBuildFile.readText())
    preparedProject.open { project ->
      val (view, _) = runForAndroidTestSuiteView(project, ":build-logic:test", "--tests", "buildlogic.DeviceTest")

      verifyDeviceTestIsShown(view, "buildlogic")
    }
  }

  /**
   * Adds a test to the module in [moduleDir] that reports its device the way the test engines that feed AndroidTestSuiteView do: in the
   * output of the test executor, before the tests start.
   */
  private fun addDeviceTest(moduleDir: File, packageName: String) {
    moduleDir
      .resolve("build.gradle")
      .appendText(
        """

        tasks.withType(Test).configureEach { useJUnitPlatform() }
        dependencies {
          testImplementation 'org.junit.jupiter:junit-jupiter-api:5.13.3'
          testImplementation 'org.junit.platform:junit-platform-launcher:1.13.3'
          testRuntimeOnly 'org.junit.jupiter:junit-jupiter-engine:5.13.3'
        }
        """
          .trimIndent()
      )
    val sources = moduleDir.resolve("src/test/java/${packageName.replace('.', '/')}")
    sources.mkdirs()
    sources
      .resolve("DeviceTest.java")
      .writeText(
        """
        package $packageName;

        import org.junit.jupiter.api.Test;

        public class DeviceTest {
          @Test
          public void passingTest() {}
        }
        """
          .trimIndent()
      )
    sources
      .resolve("DeviceReporter.java")
      .writeText(
        """
        package $packageName;

        import org.junit.platform.launcher.TestExecutionListener;
        import org.junit.platform.launcher.TestPlan;

        public class DeviceReporter implements TestExecutionListener {
          @Override
          public void testPlanExecutionStarted(TestPlan testPlan) {
            System.out.println("[additionalTestArtifacts]deviceId=device1");
          }
        }
        """
          .trimIndent()
      )
    val services = moduleDir.resolve("src/test/resources/META-INF/services")
    services.mkdirs()
    services.resolve("org.junit.platform.launcher.TestExecutionListener").writeText("$packageName.DeviceReporter\n")
  }

  /**
   * Runs [tasks] the way a run configuration that shows its results in AndroidTestSuiteView does. Returns the view and the build output.
   */
  private fun runForAndroidTestSuiteView(project: Project, vararg tasks: String): Pair<AndroidTestSuiteView, String> {
    val userDataHolder = UserDataHolderBase()
    val view = mock<AndroidTestSuiteView>()
    doAnswer(delegatesTo<UserDataHolderEx>(userDataHolder)).whenever(view).getUserData<Any>(any())
    doAnswer(delegatesTo<UserDataHolderEx>(userDataHolder)).whenever(view).putUserDataIfAbsent<Any>(any(), any())
    val consoleManager = GradleAndroidTestsExecutionConsoleManager()
    val processHandler = mock<ProcessHandler>()
    val executionSettings =
      ExternalSystemApiUtil.getExecutionSettings<GradleExecutionSettings>(project, project.basePath!!, GradleConstants.SYSTEM_ID).apply {
        this.tasks = tasks.toList()
        isRunAsTest = true
        putUserData(SHOW_TEST_RESULT_IN_ANDROID_TEST_SUITE_VIEW.userDataKey, true)
      }

    val output = StringBuilder()
    AndroidGradleTaskManager()
      .executeTasks(
        project.basePath!!,
        ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, project),
        executionSettings,
        object : ExternalSystemTaskNotificationListener {
          override fun onStatusChange(event: ExternalSystemTaskNotificationEvent) {
            consoleManager.onStatusChange(view, event)
          }

          override fun onTaskOutput(id: ExternalSystemTaskId, text: String, outputType: ProcessOutputType) {
            consoleManager.onOutput(view, processHandler, text, outputType)
            output.append(text)
          }
        },
      )
    return view to output.toString()
  }

  private fun verifyDeviceTestIsShown(view: AndroidTestSuiteView, packageName: String) {
    val device = argumentCaptor<AndroidDevice>()
    val testCase = argumentCaptor<AndroidTestCase>()
    val testSuite = argumentCaptor<AndroidTestSuite>()
    view.inOrder {
      verify(view).onTestSuiteScheduled(device.capture())
      verify(view).onTestCaseFinished(any(), any(), testCase.capture())
      verify(view).onTestSuiteFinished(any(), testSuite.capture())
    }
    assertThat(device.firstValue.id).isEqualTo("device1")
    assertThat(testCase.firstValue.packageName).isEqualTo(packageName)
    assertThat(testCase.firstValue.className).isEqualTo("DeviceTest")
    assertThat(testCase.firstValue.methodName).isEqualTo("passingTest()")
    assertThat(testCase.firstValue.result).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(testSuite.firstValue.result).isEqualTo(AndroidTestSuiteResult.PASSED)
  }
}
