/*
 * Copyright (C) 2024 The Android Open Source Project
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

import com.android.tools.idea.gradle.project.build.events.AndroidSyncIssueEvent
import com.android.tools.idea.gradle.project.build.events.FileMessageBuildIssueEvent
import com.android.tools.idea.gradle.project.build.events.MessageBuildIssueEvent
import com.android.tools.idea.gradle.project.build.events.copyWithQuickFix
import com.android.tools.idea.gradle.project.build.output.BuildOutputErrorsListener
import com.android.tools.idea.gradle.project.sync.idea.issues.BuildIssueComposer
import com.android.tools.idea.gradle.project.sync.idea.issues.BuildIssueDescriptionComposer
import com.android.utils.FileUtils
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.BuildErrorMessage
import com.intellij.build.FilePosition
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.MessageEvent
import com.intellij.build.events.impl.BuildIssueEventImpl
import com.intellij.build.events.impl.FailureResultImpl
import com.intellij.build.events.impl.FileMessageEventImpl
import com.intellij.build.events.impl.FinishBuildEventImpl
import com.intellij.build.events.impl.MessageEventImpl
import com.intellij.build.events.impl.SuccessResultImpl
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.notification.NotificationCategory
import com.intellij.openapi.externalSystem.service.notification.NotificationData
import com.intellij.openapi.externalSystem.service.notification.NotificationSource
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DisposableRule
import java.lang.reflect.Proxy
import org.apache.commons.lang3.ClassUtils
import org.jetbrains.plugins.gradle.issue.UnresolvedDependencyIssue
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.whenever

class BuildOutputErrorsListenerTest {
  @get:Rule val temporaryFolder = TemporaryFolder()
  @get:Rule val disposableRule = DisposableRule()

  @Mock private lateinit var myProject: Project
  private lateinit var buildId: ExternalSystemTaskId
  private val listenerDisposable = Disposer.newCheckedDisposable(BuildOutputErrorsListenerTest::class.java.name)
  private var collectedFailures: List<BuildErrorMessage>? = null
  private lateinit var buildOutputErrorsListener: BuildOutputErrorsListener
  private lateinit var messageEvent: MessageEvent

  @Before
  fun setUp() {
    MockitoAnnotations.initMocks(this)
    whenever(myProject.basePath).thenReturn("test")
    val moduleManager = Mockito.mock(ModuleManager::class.java)
    whenever(myProject.getService(ModuleManager::class.java)).thenReturn(moduleManager)
    whenever(moduleManager.modules).thenReturn(emptyArray<Module>())
    buildId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, myProject)
    buildOutputErrorsListener = BuildOutputErrorsListener(buildId, listenerDisposable) { collectedFailures = it }
  }

  private fun checkSentMetricsData(
    sentMetricsData: BuildErrorMessage,
    errorType: BuildErrorMessage.ErrorType,
    fileType: BuildErrorMessage.FileType,
    fileIncluded: Boolean,
    lineIncluded: Boolean,
  ) {
    assertThat(sentMetricsData).isNotNull()
    assertThat(sentMetricsData.errorShownType).isEquivalentAccordingToCompareTo(errorType)
    assertThat(sentMetricsData.fileIncludedType).isEquivalentAccordingToCompareTo(fileType)
    assertThat(sentMetricsData.fileLocationIncluded).isEqualTo(fileIncluded)
    assertThat(sentMetricsData.lineLocationIncluded).isEqualTo(lineIncluded)
  }

  @Test
  fun testMetricsReporting() {
    val folder = temporaryFolder.newFolder("test")
    messageEvent =
      FileMessageEventImpl(
        buildId,
        MessageEvent.Kind.ERROR,
        "Compiler",
        "error message",
        "error message",
        FilePosition(FileUtils.join(folder, "main", "src", "main.java"), 1, 2),
      )
    buildOutputErrorsListener.onEvent(buildId, messageEvent)
    messageEvent =
      FileMessageEventImpl(
        buildId,
        MessageEvent.Kind.ERROR,
        "D8 errors",
        "error message",
        "error message",
        FilePosition(FileUtils.join(folder, "build", "intermediates", "res", "tmp"), -1, -1),
      )
    buildOutputErrorsListener.onEvent(buildId, messageEvent)
    messageEvent =
      FileMessageEventImpl(
        buildId,
        MessageEvent.Kind.ERROR,
        "AAPT errors",
        "error message",
        "error message",
        FilePosition(FileUtils.join(folder, "build", "generated", "merged", "res", "merged.xml"), -1, -1),
      )
    buildOutputErrorsListener.onEvent(buildId, messageEvent)
    messageEvent = MessageEventImpl(buildId, MessageEvent.Kind.ERROR, "Android Gradle Plugin errors", "error message", "error message")
    buildOutputErrorsListener.onEvent(buildId, messageEvent)
    messageEvent = MessageEventImpl(buildId, MessageEvent.Kind.ERROR, "Unknown error", "error message", "error message")
    buildOutputErrorsListener.onEvent(buildId, messageEvent)
    assertThat(listenerDisposable.isDisposed).isFalse()
    assertThat(collectedFailures).isNull()
    buildOutputErrorsListener.onEvent(
      buildId,
      FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()),
    )
    assertThat(listenerDisposable.isDisposed).isTrue()
    assertThat(collectedFailures).isNotNull()
    val messages = collectedFailures!!
    assertThat(messages).hasSize(5)
    checkSentMetricsData(
      messages[0],
      BuildErrorMessage.ErrorType.JAVA_COMPILER,
      BuildErrorMessage.FileType.PROJECT_FILE,
      fileIncluded = true,
      lineIncluded = true,
    )
    checkSentMetricsData(
      messages[1],
      BuildErrorMessage.ErrorType.D8,
      BuildErrorMessage.FileType.BUILD_GENERATED_FILE,
      fileIncluded = true,
      lineIncluded = false,
    )
    checkSentMetricsData(
      messages[2],
      BuildErrorMessage.ErrorType.AAPT,
      BuildErrorMessage.FileType.BUILD_GENERATED_FILE,
      fileIncluded = true,
      lineIncluded = false,
    )
    checkSentMetricsData(
      messages[3],
      BuildErrorMessage.ErrorType.GENERAL_ANDROID_GRADLE_PLUGIN,
      BuildErrorMessage.FileType.UNKNOWN_FILE_TYPE,
      fileIncluded = false,
      lineIncluded = false,
    )
    checkSentMetricsData(
      messages[4],
      BuildErrorMessage.ErrorType.UNKNOWN_ERROR_TYPE,
      BuildErrorMessage.FileType.UNKNOWN_FILE_TYPE,
      fileIncluded = false,
      lineIncluded = false,
    )
  }

  @Test
  fun testNoErrorFoundMetricsReporting() {
    assertThat(listenerDisposable.isDisposed).isFalse()
    assertThat(collectedFailures).isNull()
    buildOutputErrorsListener.onEvent(
      buildId,
      FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()),
    )
    assertThat(listenerDisposable.isDisposed).isTrue()
    assertThat(collectedFailures).isEmpty()
  }

  @Test
  fun testNothingReportedOnSuccessfulBuild() {
    assertThat(listenerDisposable.isDisposed).isFalse()
    assertThat(collectedFailures).isNull()
    buildOutputErrorsListener.onEvent(
      buildId,
      FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "finished", SuccessResultImpl()),
    )
    assertThat(listenerDisposable.isDisposed).isTrue()
    assertThat(collectedFailures).isNull()
  }

  @Test
  fun testResilientSyncIgnoresStreamedIssueCheckerBuildIssuesButKeepsParserEvents() {
    val syncId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.RESOLVE_PROJECT, myProject)
    val disposable = Disposer.newCheckedDisposable("resilientSyncListener").also { Disposer.register(disposableRule.disposable, it) }
    var syncFailures: List<BuildErrorMessage>? = null
    val syncListener = BuildOutputErrorsListener(syncId, disposable, isResilientSync = true) { syncFailures = it }

    // Streamed GradleIssueChecker BuildIssueEvent -> should be ignored in resilient sync.
    val issueCheckerIssue = BuildIssueComposer("Could not find com.android.tools.build:gradle:8.5.0").composeBuildIssue()
    syncListener.onEvent(syncId, BuildIssueEventImpl(syncId, issueCheckerIssue, MessageEvent.Kind.ERROR))

    // ErrorMessageAwareBuildIssue from a BuildOutputParser -> should still be recorded.
    val tomlIssue =
      BuildIssueComposer("Invalid TOML")
        .composeErrorMessageAwareBuildIssue(
          BuildErrorMessage.newBuilder().setErrorShownType(BuildErrorMessage.ErrorType.INVALID_TOML_DEFINITION).build()
        )
    syncListener.onEvent(syncId, BuildIssueEventImpl(syncId, tomlIssue, MessageEvent.Kind.ERROR))

    // Compiler MessageEvent wrapped in MessageBuildIssueEvent with a quick fix -> should still be recorded.
    val compilerMessage = MessageEventImpl(syncId, MessageEvent.Kind.ERROR, "Compiler", "error", "error")
    syncListener.onEvent(syncId, MessageBuildIssueEvent(compilerMessage, BuildIssueDescriptionComposer("fix")))

    // UnresolvedDependencyIssue from GradleBuildScriptErrorParser -> should still be recorded.
    val unresolvedDepIssue = Mockito.mock(UnresolvedDependencyIssue::class.java)
    whenever(unresolvedDepIssue.title).thenReturn("Could Not Resolve foo:bar:1.0")
    whenever(unresolvedDepIssue.description).thenReturn("Could not find foo:bar:1.0")
    val unresolvedDepEvent = BuildIssueEventImpl(syncId, unresolvedDepIssue, MessageEvent.Kind.ERROR)
    syncListener.onEvent(syncId, unresolvedDepEvent)

    // Parser-generated BuildIssueEvent wrapped by BuildOutputParserWrapper.copyWithQuickFix (e.g. Gemini quick fix) -> still recorded.
    syncListener.onEvent(syncId, unresolvedDepEvent.copyWithQuickFix(BuildIssueDescriptionComposer("Ask Gemini")))

    // AndroidSyncIssueEvent from GradleSyncMessages.report -> should still be recorded.
    val notificationData = NotificationData("Sync issue", "Broken dependency", NotificationCategory.ERROR, NotificationSource.PROJECT_SYNC)
    syncListener.onEvent(syncId, AndroidSyncIssueEvent(syncId, notificationData, "Sync issue", emptyList()))

    syncListener.onEvent(syncId, FinishBuildEventImpl(syncId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))
    assertThat(disposable.isDisposed).isTrue()
    assertThat(syncFailures?.map { it.errorShownType })
      .containsExactly(
        BuildErrorMessage.ErrorType.INVALID_TOML_DEFINITION,
        BuildErrorMessage.ErrorType.JAVA_COMPILER,
        BuildErrorMessage.ErrorType.UNKNOWN_ERROR_TYPE,
        BuildErrorMessage.ErrorType.UNKNOWN_ERROR_TYPE,
        BuildErrorMessage.ErrorType.UNKNOWN_ERROR_TYPE,
      )
      .inOrder()
  }

  @Test
  fun testBuildTaskAndNonResilientSyncStillRecordBuildIssueEvents() {
    val issue = BuildIssueComposer("Generic issue").composeBuildIssue()

    // EXECUTE_TASK (Gradle build) is unaffected by resilient sync.
    buildOutputErrorsListener.onEvent(buildId, BuildIssueEventImpl(buildId, issue, MessageEvent.Kind.ERROR))
    buildOutputErrorsListener.onEvent(
      buildId,
      FinishBuildEventImpl(buildId, null, System.currentTimeMillis(), "failed", FailureResultImpl()),
    )
    assertThat(collectedFailures?.map { it.errorShownType }).containsExactly(BuildErrorMessage.ErrorType.UNKNOWN_ERROR_TYPE)

    // RESOLVE_PROJECT with resilient sync off also records BuildIssueEvents as before.
    val syncId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.RESOLVE_PROJECT, myProject)
    val disposable = Disposer.newCheckedDisposable("nonResilientSyncListener").also { Disposer.register(disposableRule.disposable, it) }
    var nonResilientFailures: List<BuildErrorMessage>? = null
    val syncListener = BuildOutputErrorsListener(syncId, disposable, isResilientSync = false) { nonResilientFailures = it }
    syncListener.onEvent(syncId, BuildIssueEventImpl(syncId, issue, MessageEvent.Kind.ERROR))
    syncListener.onEvent(syncId, FinishBuildEventImpl(syncId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))
    assertThat(nonResilientFailures?.map { it.errorShownType }).containsExactly(BuildErrorMessage.ErrorType.UNKNOWN_ERROR_TYPE)
  }

  @Test
  fun testResilientSyncKeepsJdkProxiedBuildIssueEvents() {
    val syncId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.RESOLVE_PROJECT, myProject)
    val disposable = Disposer.newCheckedDisposable("proxiedResilientSyncListener").also { Disposer.register(disposableRule.disposable, it) }
    var syncFailures: List<BuildErrorMessage>? = null
    val syncListener = BuildOutputErrorsListener(syncId, disposable, isResilientSync = true) { syncFailures = it }
    val folder = temporaryFolder.newFolder("proxied")

    // Mirror GradleOutputDispatcherFactory.BuildEventInvocationHandler.wrap: proxy only the event's interfaces.
    fun wrapLikeDispatcher(event: BuildEvent): BuildEvent {
      val interfaces = ClassUtils.getAllInterfaces(event.javaClass).toTypedArray()
      return Proxy.newProxyInstance(event.javaClass.classLoader, interfaces) { _, method, args ->
        method.invoke(event, *(args ?: emptyArray()))
      } as BuildEvent
    }

    val fileEvent =
      FileMessageBuildIssueEvent(
        FileMessageEventImpl(
          syncId,
          MessageEvent.Kind.ERROR,
          "Kotlin Compiler",
          "error",
          "error",
          FilePosition(FileUtils.join(folder, "src", "Main.kt"), 3, 1),
        ),
        BuildIssueDescriptionComposer("fix"),
      )
    val messageEvent =
      MessageBuildIssueEvent(
        MessageEventImpl(syncId, MessageEvent.Kind.ERROR, "Compiler", "error", "error"),
        BuildIssueDescriptionComposer("fix"),
      )

    syncListener.onEvent(syncId, wrapLikeDispatcher(fileEvent))
    syncListener.onEvent(syncId, wrapLikeDispatcher(messageEvent))
    syncListener.onEvent(syncId, FinishBuildEventImpl(syncId, null, System.currentTimeMillis(), "failed", FailureResultImpl()))

    assertThat(disposable.isDisposed).isTrue()
    assertThat(syncFailures).hasSize(2)
    checkSentMetricsData(
      syncFailures!![0],
      BuildErrorMessage.ErrorType.KOTLIN_COMPILER,
      BuildErrorMessage.FileType.PROJECT_FILE,
      fileIncluded = true,
      lineIncluded = true,
    )
    checkSentMetricsData(
      syncFailures!![1],
      BuildErrorMessage.ErrorType.JAVA_COMPILER,
      BuildErrorMessage.FileType.UNKNOWN_FILE_TYPE,
      fileIncluded = false,
      lineIncluded = false,
    )
  }
}
