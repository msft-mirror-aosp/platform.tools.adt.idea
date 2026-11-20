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
package com.android.tools.idea.gradle.project.build.output

import com.android.ide.common.blame.MessageJsonSerializer.STDOUT_ERROR_TAG
import com.android.tools.idea.gradle.project.build.output.BuildOutputParserUtils.isBuildFailureOutputLine
import com.android.tools.idea.gradle.project.build.output.BuildOutputParserUtils.isEndOfBuildOutputLine
import com.android.utils.cxx.process.NativeBuildOutputClassifier
import com.android.utils.cxx.process.NativeToolLineClassification
import com.android.utils.cxx.process.NativeToolLineClassification.CLANG_COMMAND_LINE
import com.android.utils.cxx.process.NativeToolLineClassification.Kind.ERROR
import com.android.utils.cxx.process.NativeToolLineClassification.Kind.INFO
import com.android.utils.cxx.process.NativeToolLineClassification.Kind.WARNING
import com.android.utils.cxx.process.NativeToolLineClassification.NDK_BUILD_BEGIN_ABI
import com.android.utils.cxx.process.NativeToolLineClassification.NINJA_ENTERING_DIRECTORY
import com.android.utils.cxx.process.NativeToolLineClassification.NONE
import com.android.utils.cxx.process.regexField
import com.intellij.build.FilePosition
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.MessageEvent
import com.intellij.build.events.impl.FileMessageEventImpl
import com.intellij.build.events.impl.MessageEventImpl
import com.intellij.build.output.BuildOutputInstantReader
import com.intellij.build.output.BuildOutputParser
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

/**
 * Pattern matching Gradle output indicating the start of a native build task. For example
 * > Task :app:externalNativeBuildDebug
 */
private val nativeBuildTaskPattern =
  Regex(
    "> Task (?<taskName>(?<gradleProject>(?::[^:]+)*):" +
      "(?:buildCMake|buildNdkBuild|buildNinja|configureCMake|configureNdkBuild|configureNinja|externalNativeBuild)" +
      "(?<variant>[^ \\[]+)(?:\\[.*])?)(?: [-A-Z]+)?"
  )

const val CLANG_COMPILER_MESSAGES_GROUP_PREFIX = "Clang Compiler"

fun compilerMessageGroup(gradleProject: String, variant: String, abi: String?) =
  "$CLANG_COMPILER_MESSAGES_GROUP_PREFIX [${listOfNotNull(gradleProject, variant, abi).joinToString(" ")}]"

/** Parser that parses Clang output and emit [BuildEvent] indicating with compiler diagnostic messages. */
class ClangOutputParser : BuildOutputParser {
  /**
   * Native task contexts keyed by `reader.parentEventId`. Interleaved `> Task` chunks for the same native task share the same
   * `parentEventId` and `taskName`, preserving working directory, ABI, and clang command line across chunks while each diagnostic is
   * drained into a short-lived local [NativeBuildOutputClassifier] without holding locks across blocking `reader.readLine()` calls.
   */
  private val parsers = ConcurrentHashMap<Any, TaskContext>()

  /**
   * Parses an build output while it's being streamed from external build systems.
   *
   * @param line the most recent line acquired from the passed in [BuildOutputInstantReader]
   * @param reader a reader that is useful to actively consuming more build output or peek previous output. This can be used by parsers that
   *   needs more than the current line to work. Also note that all state changes made to the reader will affect other parsers. That is, if
   *   this parser reads several lines from the reader without reset the reader's state, other parsers won't be able to read such consumed
   *   states. This is useful if the parser knows other parsers won't be interested in the consumed build outputs.
   * @param messageConsumer consumer of build events emitted by this parser. For example, upon encountering a syntax error in a source code
   *   file, this parser can emit a [FileMessageEventImpl] so that the IDE will show a corresponding entry in the 'Build Output' UI.
   * @return true if the current line is consumed by this parser and should not be passed to other parsers. Otherwise, false.
   */
  override fun parse(line: String, reader: BuildOutputInstantReader, messageConsumer: Consumer<in BuildEvent>): Boolean {
    val normalizedLine = line.removeSuffix("\r")
    // Check for the start of a new running task.
    if (normalizedLine.startsWith("> Task")) {
      val nativeBuildTaskMatch = nativeBuildTaskPattern.matchEntire(normalizedLine)
      if (nativeBuildTaskMatch == null) {
        parsers.remove(reader.parentEventId)
        return false
      }
      val taskName = nativeBuildTaskMatch.regexField("taskName")
      val gradleProject = nativeBuildTaskMatch.regexField("gradleProject")
      val variant = nativeBuildTaskMatch.regexField("variant")
      parsers.compute(reader.parentEventId) { _, existing ->
        if (existing != null && existing.taskName == taskName) existing else TaskContext(taskName, gradleProject, variant)
      }
      return false
    }

    // If there are no active native task contexts then we're done.
    if (parsers.isEmpty()) return false

    // Do not feed end-of-build or build failure summary lines into a native task parser;
    // clean up only this reader's own entry (the root build reader does not own one).
    if (normalizedLine.isEndOfBuildOutputLine() || normalizedLine.isBuildFailureOutputLine()) {
      parsers.remove(reader.parentEventId)
      return false
    }
    if (normalizedLine.trim().startsWith(STDOUT_ERROR_TAG)) return false

    // If there is a native task context for this parentEventId then process this line.
    val taskContext = parsers[reader.parentEventId] ?: return false
    val classification = classifyLine(normalizedLine)
    when (classification) {
      NINJA_ENTERING_DIRECTORY -> {
        taskContext.updateWorkingDirectory(normalizedLine)
        return true
      }
      NDK_BUILD_BEGIN_ABI -> {
        taskContext.updateAbi(normalizedLine)
        return true
      }
      CLANG_COMMAND_LINE -> {
        taskContext.updateCommandLine(normalizedLine)
        return true
      }
      else -> {}
    }

    if (!classification.mayBeMainDiagnostic && !classification.mayPrecedeMainDiagnostic) {
      return true
    }

    parseDiagnostic(normalizedLine, classification, taskContext, reader, messageConsumer)
    return true
  }

  /**
   * Drains a single Clang diagnostic starting at [firstLine] from [reader] into a short-lived local [NativeBuildOutputClassifier] primed
   * with [taskContext]'s current directory/ABI/command-line snapshot. Emits directly to [messageConsumer] and pushes back any non-null
   * terminating line (next diagnostic, task/build boundary, or `AGPBI:` line) so the outer dispatcher processes it normally.
   */
  private fun parseDiagnostic(
    firstLine: String,
    firstClassification: NativeToolLineClassification,
    taskContext: TaskContext,
    reader: BuildOutputInstantReader,
    messageConsumer: Consumer<in BuildEvent>,
  ) {
    val snapshot = taskContext.snapshot()
    val parentId = reader.parentEventId
    val classifier = NativeBuildOutputClassifier { message ->
      emitDiagnostic(message, parentId, taskContext.gradleProject, taskContext.variant, messageConsumer)
    }
    snapshot.workingDirectoryLine?.let(classifier::consume)
    snapshot.abiLine?.let(classifier::consume)
    snapshot.commandLine?.let(classifier::consume)
    classifier.consume(firstLine)

    var seenMainDiagnostic = firstClassification.mayBeMainDiagnostic
    val pendingBlankLines = mutableListOf<String>()
    while (true) {
      val nextLine = (reader.readLine() ?: break).removeSuffix("\r")
      if (nextLine.isBlank()) {
        if (seenMainDiagnostic) {
          pendingBlankLines.add(nextLine)
        }
        continue
      }
      if (
        nextLine.startsWith("> Task") ||
          nextLine.isEndOfBuildOutputLine() ||
          nextLine.isBuildFailureOutputLine() ||
          nextLine.trim().startsWith(STDOUT_ERROR_TAG)
      ) {
        reader.pushBack()
        break
      }

      val nextClassification = classifyLine(nextLine)
      if (!seenMainDiagnostic) {
        if (nextClassification.mayPrecedeMainDiagnostic) {
          classifier.consume(nextLine)
        } else if (nextClassification.mayBeMainDiagnostic) {
          classifier.consume(nextLine)
          seenMainDiagnostic = true
        } else {
          reader.pushBack()
          break
        }
      } else {
        if (nextClassification.terminatesStdout) {
          classifier.consume(nextLine)
          break
        }
        if (
          nextClassification.terminatesPriorDiagnostic ||
            (nextClassification.mayBeMainDiagnostic && !nextClassification.mayComeAfterMainDiagnostic)
        ) {
          reader.pushBack()
          break
        }
        pendingBlankLines.forEach(classifier::consume)
        pendingBlankLines.clear()
        classifier.consume(nextLine)
      }
    }
    classifier.close()
  }

  private fun emitDiagnostic(
    message: NativeBuildOutputClassifier.Message,
    parentId: Any,
    gradleProject: String,
    variant: String,
    messageConsumer: Consumer<in BuildEvent>,
  ) {
    // Only diagnostics get forwarded as Build Tree nodes
    if (message !is NativeBuildOutputClassifier.Message.Diagnostic) return
    val commandLinePrefix = if (message.command != null) "${message.command}\n\n" else ""
    val kind =
      when (message.classification.kind) {
        ERROR -> MessageEvent.Kind.ERROR
        WARNING -> MessageEvent.Kind.WARNING
        INFO -> MessageEvent.Kind.INFO
      }
    val group = compilerMessageGroup(gradleProject, variant, message.abi)
    val detailedMessage = commandLinePrefix + message.lines.joinToString("\n")

    val filePath =
      message.file?.let {
        try {
          Path.of(it)
        } catch (_: InvalidPathException) {
          null
        }
      }
    messageConsumer.accept(
      if (filePath != null && message.column != null && message.line != null) {
        val abiMessage = if (message.abi == null) "" else " [${message.abi}]"
        val position = FilePosition(filePath, message.line!! - 1, message.column!! - 1)
        FileMessageEventImpl(parentId, kind, group, message.body + abiMessage, detailedMessage, position)
      } else {
        MessageEventImpl(parentId, kind, group, message.body, detailedMessage)
      }
    )
  }

  private fun classifyLine(rawLine: String): NativeToolLineClassification {
    val stripped = rawLine.substringAfter("C/C++: ")
    // Same quick short-circuit as NativeBuildOutputClassifier.classifyLine.
    if (!stripped.contains(':') && !stripped.contains("error") && !stripped.contains("warning")) {
      return NONE
    }
    for (classification in NativeToolLineClassification.entries) {
      if (classification.regex.matches(stripped)) return classification
    }
    return NONE
  }

  private data class ContextSnapshot(
    val workingDirectoryLine: String? = null,
    val abiLine: String? = null,
    val commandLine: String? = null,
  )

  /** Thread-safe context accumulated across lines/chunks for a single native task. */
  private class TaskContext(val taskName: String, val gradleProject: String, val variant: String) {
    private val context = AtomicReference(ContextSnapshot())

    fun snapshot(): ContextSnapshot = context.get()

    fun updateWorkingDirectory(line: String) {
      context.updateAndGet { it.copy(workingDirectoryLine = line, abiLine = null) }
    }

    fun updateAbi(line: String) {
      context.updateAndGet { it.copy(abiLine = line) }
    }

    fun updateCommandLine(line: String) {
      context.updateAndGet { it.copy(commandLine = line) }
    }
  }
}
