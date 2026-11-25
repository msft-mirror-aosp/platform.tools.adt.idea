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
package com.android.tools.idea.gradle.project.build.output

import com.android.SdkConstants
import com.android.ide.common.blame.parser.aapt.AbstractAaptOutputParser
import com.android.ide.common.resources.MergingException
import com.android.tools.idea.gradle.project.build.events.AndroidSyncIssueEvent
import com.android.tools.idea.gradle.project.build.events.WrappedBuildOutputIssueEvent
import com.android.tools.idea.gradle.project.sync.idea.issues.ErrorMessageAwareBuildIssue
import com.android.tools.idea.projectsystem.FilenameConstants
import com.android.utils.FileUtils
import com.google.wireless.android.sdk.stats.BuildErrorMessage
import com.intellij.build.BuildProgressListener
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.BuildIssueEvent
import com.intellij.build.events.FailureResult
import com.intellij.build.events.FileMessageEvent
import com.intellij.build.events.FinishBuildEvent
import com.intellij.build.events.MessageEvent
import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.util.Disposer
import java.io.File
import java.nio.file.Path
import org.jetbrains.plugins.gradle.issue.UnresolvedDependencyIssue

class BuildOutputErrorsListener(
  private val externalSystemTaskId: ExternalSystemTaskId,
  private val listenerDisposable: Disposable,
  // BuildOutputErrorsListener is shared by Gradle Sync (RESOLVE_PROJECT, via SyncFailureUsageReporter)
  // and Gradle Build (EXECUTE_TASK, via BuildOutputParserManager). Sync callers pass and/or update
  // isResilientSync once ProjectResolverContext resolves the Gradle version and phased-sync state.
  isResilientSync: Boolean = false,
  private val onFailureFinishBuildEvent: (List<BuildErrorMessage>) -> Unit,
) : BuildProgressListener {
  @Volatile
  var isResilientSync: Boolean = isResilientSync
    internal set

  private val buildErrorMessages = ArrayList<BuildErrorMessage>()

  override fun onEvent(buildId: Any, event: BuildEvent) {
    if (buildId != externalSystemTaskId) return
    toBuildErrorMessage(event, isResilientSync)?.let {
      synchronized(buildErrorMessages) {
        buildErrorMessages.add(it)
      }
    }
    if (event is FinishBuildEvent) {
      try {
        val messages = synchronized(buildErrorMessages) { buildErrorMessages.toList() }
        // When running tests, this result is 'successful' even if build failed with e.g. compilation failure.
        // So if we collected anything report anyway.
        if (event.result is FailureResult || messages.isNotEmpty()) {
          onFailureFinishBuildEvent(messages)
        }
      } finally {
        Disposer.dispose(listenerDisposable)
      }
    }
  }
}

fun toBuildErrorMessage(buildEvent: BuildEvent, isResilientSync: Boolean = false): BuildErrorMessage? {
  if (buildEvent !is MessageEvent || buildEvent.kind != MessageEvent.Kind.ERROR) {
    return null
  }

  if (buildEvent is BuildIssueEvent) {
    val issue = buildEvent.issue
    // If the build issue is already error message aware, use this error message.
    if (issue is ErrorMessageAwareBuildIssue) {
      return issue.buildErrorMessage
    }
    // Under resilient sync, GradleIssueChecker issues are streamed as BuildIssueEvents instead of being
    // attached to FinishBuildEvent. Ignore those streamed issue-checker events here (they are already
    // tracked in detectedGradleSyncFailures) while keeping non-checker BuildIssueEvents:
    // - WrappedBuildOutputIssueEvent: implemented by FileMessageBuildIssueEvent, MessageBuildIssueEvent,
    //   and BuildIssueEventImpl.copyWithQuickFix (used by BuildOutputParserWrapper / KotlincWithQuickFixesParser).
    //   Checked via interface so JDK proxies created by GradleOutputDispatcherFactory preserve it.
    // - AndroidSyncIssueEvent (including AndroidSyncIssueFileEvent): emitted by GradleSyncMessages.report(...),
    //   not by streamed resilient model fetch failures.
    // - UnresolvedDependencyIssue: emitted directly by GradleBuildScriptErrorParser when not wrapped with a
    //   quick fix.
    if (
      isResilientSync &&
        buildEvent !is WrappedBuildOutputIssueEvent &&
        buildEvent !is AndroidSyncIssueEvent &&
        issue !is UnresolvedDependencyIssue
    ) {
      return null
    }
  }

  val builder = BuildErrorMessage.newBuilder()
  findErrorTypeByGroup(buildEvent.group)?.let { builder.errorShownType = it }
  if (buildEvent is FileMessageEvent) {
    builder.fileLocationIncluded = true
    buildEvent.filePosition.path?.let { builder.fileIncludedType = getFileType(it) }
    if (buildEvent.filePosition.startLine >= 0) {
      builder.lineLocationIncluded = true
    }
  }

  return builder.build()
}

private val toolNameToEnumMap =
  mapOf(
    "Compiler" to BuildErrorMessage.ErrorType.JAVA_COMPILER,
    "Kotlin Compiler" to BuildErrorMessage.ErrorType.KOTLIN_COMPILER,
    CLANG_COMPILER_MESSAGES_GROUP_PREFIX to BuildErrorMessage.ErrorType.CLANG,
    CmakeOutputParser.CMAKE to BuildErrorMessage.ErrorType.CMAKE,
    DATABINDING_GROUP to BuildErrorMessage.ErrorType.DATA_BINDING,
    XmlErrorOutputParser.XML_PARSING_GROUP to BuildErrorMessage.ErrorType.XML_PARSER,
    @Suppress("VisibleForTests") (AbstractAaptOutputParser.AAPT_TOOL_NAME) to BuildErrorMessage.ErrorType.AAPT,
    "D8" to BuildErrorMessage.ErrorType.D8,
    "R8" to BuildErrorMessage.ErrorType.R8,
    MergingException.RESOURCE_ASSET_MERGER_TOOL_NAME to BuildErrorMessage.ErrorType.RESOURCE_AND_ASSET_MERGER,
    AndroidGradlePluginOutputParser.ANDROID_GRADLE_PLUGIN_MESSAGES_GROUP to BuildErrorMessage.ErrorType.GENERAL_ANDROID_GRADLE_PLUGIN,
  )

private fun findErrorTypeByGroup(messageGroup: String): BuildErrorMessage.ErrorType? =
  toolNameToEnumMap.filterKeys { messageGroup.startsWith(it) }.values.firstOrNull()

/** Returns whether the file is build generated or user added. */
private fun getFileType(path: Path): BuildErrorMessage.FileType {
  val filePath = path.toString()
  if (
    filePath.contains(File.separatorChar + FileUtils.join(FilenameConstants.BUILD, SdkConstants.FD_GENERATED) + File.separatorChar) ||
      filePath.contains(File.separatorChar + FileUtils.join(FilenameConstants.BUILD, SdkConstants.FD_INTERMEDIATES) + File.separatorChar)
  ) {
    return BuildErrorMessage.FileType.BUILD_GENERATED_FILE
  }
  return BuildErrorMessage.FileType.PROJECT_FILE
}
