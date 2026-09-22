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
package com.android.tools.idea.diagnostics.freeze

import com.android.tools.idea.diagnostics.crash.ExceptionDataCollection
import com.google.common.annotations.VisibleForTesting
import kotlin.math.max

/**
 * Calculates signatures of freeze reports from the hottest call paths of the sampled threads, written like the `profileDiagnostics` report
 * part.
 *
 * The profile parsing, the frame priorities and the hashing mirror the server-side freeze triage dashboard. The thread responsible for the
 * freeze is detected in each sampled thread dump by [FreezeSnapshotAnalyzer], see
 * [ThreadSamplingReportContributor][com.android.tools.idea.diagnostics.ThreadSamplingReportContributor].
 */
object FreezeSignatureCalculator {

  data class Entry(val namespace: String, val team: String)

  val DEFAULT_TEAM_MAPPING: List<Entry> =
    listOf(Entry("android.", "Android")) +
      ExceptionDataCollection.STUDIO_OWNED_PREFIXES.map { Entry(it, "Android") } +
      listOf(Entry("com.intellij.", "Platform"))

  /**
   * A frame of the hottest call path of a thread. [team] and [priority] are assigned during the analysis and are not part of [equals] and
   * [hashCode].
   */
  data class Frame(val callString: String, val timeMs: Long) {
    var team: String? = null
    var priority: Int = DEFAULT_PRIORITY
  }

  /** The hottest call path of a thread, with [frames] ordered from the outermost to the innermost call. */
  data class ProfileThread(val name: String, val tid: Long?, val timeMs: Long, val frames: List<Frame>)

  private data class TerminatingReason(val framePrefix: String, val reason: String)

  private const val EDT_THREAD_NAME = "AWT-EventQueue-0"
  private const val MIN_DURATION_MS = 2000L
  private const val SIGNATURE_PREFIX = "freeze:"
  private const val DEFAULT_PRIORITY = 4

  private val TERMINATING_REASONS =
    listOf(
      TerminatingReason("sun.net.www.protocol.", "calls blocking network code"),
      TerminatingReason("java.io.", "calls blocking I/O code"),
      TerminatingReason("sun.nio.cs.", "calls blocking I/O code"),
      TerminatingReason("com.google.common.util.concurrent.AbstractFuture.get", "blocks on a background future"),
      TerminatingReason("com.google.common.util.concurrent.FluentFuture\$TrustedFuture.get", "blocks on a background future"),
      TerminatingReason("java.nio.", "calls blocking I/O code"),
      TerminatingReason("com.intellij.util.io.", "calls blocking I/O code"),
      TerminatingReason("com.intellij.openapi.util.io.", "calls blocking I/O code"),
      TerminatingReason("com.android.tools.idea.io.grpc.", "calls blocking GRPC code"),
      TerminatingReason("com.android.tools.res.FileResourceReader.", "calls blocking resource read code"),
      TerminatingReason("javax.swing.JEditorPane.setText", "updates Swing control with a long text"),
    )

  /**
   * Returns the freeze signature for [profile], written like the `profileDiagnostics` report part. The culprit frame is searched in the
   * hottest call path of the thread with the ID [blamedThreadId], and then in the one of the EDT if [blamedThreadId] is `null`, is not in
   * [profile] or has no frame that was sampled long enough. When no frame responsible for the freeze can be found, returns one of the
   * `freeze:<reason>-00000000` signatures, like the dashboard.
   */
  @JvmStatic
  @JvmOverloads
  fun analyzeProfile(profile: String, blamedThreadId: Long? = null, teamMapping: List<Entry> = DEFAULT_TEAM_MAPPING): String {
    val threads = parseThreads(profile)
    val edt = threads.firstOrNull { it.name == EDT_THREAD_NAME } ?: return "${SIGNATURE_PREFIX}noEdtThread-00000000"
    if (edt.timeMs < MIN_DURATION_MS) {
      return "${SIGNATURE_PREFIX}notEnoughSamples-00000000"
    }

    val blamedThread = blamedThreadId?.let { tid -> threads.firstOrNull { it.tid == tid } }
    for (thread in listOfNotNull(blamedThread, edt)) {
      val culpritIndex = findCulpritFrameIndex(thread.frames, thread.timeMs, teamMapping) ?: continue
      return SIGNATURE_PREFIX + calculateSignature(thread.frames, culpritIndex)
    }
    return "${SIGNATURE_PREFIX}missingStack-00000000"
  }

  private fun djb2(str: String): Int {
    var hash = 5381
    for (ch in str) {
      hash = ((hash shl 5) + hash) + ch.code
    }
    return hash
  }

  private fun selectContextFrames(frames: List<Frame>, index: Int): List<Frame> {
    val start = maxOf(0, index - 3)
    val end = minOf(frames.size, index + 2)
    return frames.subList(start, end)
  }

  private fun hashFrames(frames: List<Frame>, index: Int): String {
    val elements = selectContextFrames(frames, index)
    val stringsToHash = elements.map { it.callString.substringBefore('(') }
    val hash = djb2(stringsToHash.joinToString(""))
    return Integer.toUnsignedString(hash, 16).padStart(8, '0')
  }

  private class FramePriorityStrategy(private val teamMapping: List<Entry>) {
    fun updateFrameTeamAndPriority(frame: Frame) {
      val callString = frame.callString
      frame.team = null
      when {
        callString.startsWith("java.") ||
          callString.startsWith("javax.") ||
          callString.startsWith("jdk.") ||
          callString.startsWith("kotlin.") ||
          callString.startsWith("kotlinx.") ||
          callString.startsWith("org.jetbrains.concurrency.") ||
          callString.startsWith("com.intellij.util.") -> {
          frame.team = "CommonLib"
          frame.priority = 1
        }
        callString.startsWith("sun.java2d.metal.MTLRenderQueue") -> {
          frame.team = "Platform"
          frame.priority = 3
        }
        callString.startsWith("sun.") || callString.startsWith("com.apple.") -> {
          frame.team = "Platform"
          frame.priority = 2
        }
        callString.startsWith("com.intellij.") -> {
          frame.team = "Platform"
          frame.priority = 3
        }
        else -> {
          for (entry in teamMapping) {
            if (callString.startsWith(entry.namespace)) {
              frame.team = entry.team
              frame.priority = 5
              break
            }
          }
        }
      }
    }
  }

  /**
   * Returns the index range of the [frames] that can be responsible for the freeze. Frames up to the innermost event dispatch and frames
   * from the first call of blocking code (see [TERMINATING_REASONS]) on are excluded.
   */
  private fun potentialCulpritFrameRange(frames: List<Frame>): IntRange {
    var start = indexAfterLastFrameMatching(frames, 0, "java.awt.EventDispatchThread.pumpEventsForFilter")
    start = indexAfterLastFrameMatching(frames, start, "java.awt.EventQueue.dispatchEvent")
    val end =
      (start until frames.size).firstOrNull { i -> TERMINATING_REASONS.any { frames[i].callString.startsWith(it.framePrefix) } }
        ?: frames.size
    return start until end
  }

  private fun indexAfterLastFrameMatching(frames: List<Frame>, startIndex: Int, frameToMatch: String): Int {
    val searchString = "$frameToMatch("
    val lastIndex = (frames.lastIndex downTo startIndex).firstOrNull { frames[it].callString.startsWith(searchString) }
    return if (lastIndex == null) startIndex else lastIndex + 1
  }

  /**
   * Returns the index in [frames] of the frame most likely responsible for the freeze, or `null` if there is none. Candidates, in order of
   * preference: the innermost Android Studio frame, the innermost unknown frame (likely from a plugin), the innermost Platform frame and
   * the innermost frame.
   */
  private fun findCulpritFrameIndex(frames: List<Frame>, threadTimeMs: Long, teamMapping: List<Entry>): Int? {
    val range = potentialCulpritFrameRange(frames)
    val strategy = FramePriorityStrategy(teamMapping)
    for (i in range) {
      strategy.updateFrameTeamAndPriority(frames[i])
    }

    // Like the dashboard, compare against an unrounded quarter of the thread time.
    val minTimeMs = max(MIN_DURATION_MS.toDouble(), threadTimeMs / 4.0)
    var culpritIndex: Int? = null
    for (i in range.reversed()) {
      val frame = frames[i]
      if (frame.timeMs >= minTimeMs && (culpritIndex == null || frame.priority > frames[culpritIndex].priority)) {
        culpritIndex = i
      }
    }
    return culpritIndex
  }

  private fun calculateSignature(frames: List<Frame>, culpritIndex: Int): String {
    val methodCall = frames[culpritIndex].callString.substringBefore('(')
    return "$methodCall-${hashFrames(frames, culpritIndex)}"
  }

  private val FRAME_LINE_REGEX = Regex("^(.*) \\[(\\d+)ms]\$")

  /**
   * Matches the optional `classLoaderName/` and `moduleName[@moduleVersion]/` prefixes that [StackTraceElement.toString] adds in front of
   * the class name, e.g. `java.base@21.0.10/`, `app//` or `jdk.proxy1/`. The prefix has to be followed by `class.method(`. Class names
   * start with a letter, `_` or `$`, so hidden-class segments like `$$Lambda/0x...` are never treated as a prefix.
   */
  private val FRAME_PREFIX_REGEX =
    Regex("""^(?:[\w.$-]+/)?(?:[\w.$-]*(?:@[^/(]*)?/)?(?=[A-Za-z_$][\w$]*(?:\.[\w$<>-]+|/0x[0-9a-fA-F]+)+\()""")
  private val LAMBDA_WITH_ID_REGEX = Regex("(\\\$\\\$Lambda\\\$)\\d+(/0x)\\w+")
  private val LAMBDA_UNIFIED_REGEX = Regex("(\\\$\\\$Lambda)(/0x)\\w+")
  private val LAMBDA_FORM_REGEX = Regex("(java\\.lang\\.invoke\\.LambdaForm\\\$[A-Z]*/0x)[0-9a-f]+")
  private val JDK_PROXY_PACKAGE_REGEX = Regex("""\bjdk\.proxy\d+\.""")
  private val PROXY_CLASS_REGEX = Regex("\\\$Proxy\\d+")

  /** Parses a frame line of the profile and normalizes the parts of the call string that differ between IDE sessions. */
  @VisibleForTesting
  internal fun parseLine(line: String): Frame {
    val match = FRAME_LINE_REGEX.matchEntire(line) ?: return Frame(line, 0)
    var callString = match.groupValues[1]
    val timeMs = match.groupValues[2].toLongOrNull() ?: 0L

    // Remove class loader and module prefixes, e.g. `java.base@21.0.10/`, `app//` (JDK application class loader) or
    // `jdk.proxy1/`.
    callString = FRAME_PREFIX_REGEX.replaceFirst(callString, "")

    if (callString.contains("\$\$Lambda\$")) {
      callString = LAMBDA_WITH_ID_REGEX.replace(callString) { it.groupValues[1] + "0/0x0" }
    }
    if (callString.contains("\$\$Lambda/")) {
      callString = LAMBDA_UNIFIED_REGEX.replace(callString) { it.groupValues[1] + "/0x0" }
    }
    if (callString.contains("java.lang.invoke.LambdaForm\$")) {
      callString = LAMBDA_FORM_REGEX.replace(callString) { it.groupValues[1] + "0" }
    }
    // Dynamic proxy classes have session-dependent names, e.g. `jdk.proxy2.$Proxy98`. Replace them with unified
    // `jdk.proxy0.$Proxy0`.
    if (callString.contains("\$Proxy")) {
      callString = JDK_PROXY_PACKAGE_REGEX.replaceFirst(callString, "jdk.proxy0.")
      callString = PROXY_CLASS_REGEX.replaceFirst(callString, Regex.escapeReplacement("\$Proxy0"))
    }

    return Frame(callString, timeMs)
  }

  private val THREAD_SEPARATOR_REGEX = Regex("""\r?\n\r?\n""")
  private val THREAD_HEADER_REGEX = Regex("""^(.+?), TID: (\d+) \[(\d+)ms]$""")

  /** Parses the hottest call path of each thread of [profile], the value of the `profileDiagnostics` report part. */
  @VisibleForTesting
  internal fun parseThreads(profile: String): List<ProfileThread> {
    val threadStrings = findSlowestPaths(profile).trim().split(THREAD_SEPARATOR_REGEX).filter { it.isNotBlank() }
    return threadStrings.map { threadString ->
      val lines = threadString.split('\n')
      val frames = lines.drop(1).map { parseLine(it) }
      val header = THREAD_HEADER_REGEX.matchEntire(lines.first())
      if (header != null) {
        ProfileThread(header.groupValues[1], header.groupValues[2].toLongOrNull(), header.groupValues[3].toLongOrNull() ?: 0L, frames)
      } else {
        val headerFrame = parseLine(lines.first())
        ProfileThread(headerFrame.callString, null, headerFrame.timeMs, frames)
      }
    }
  }

  private val PREFIX_REGEX = Regex("""^[\s]*(\+?)[\s]*""")

  /** Flattens the call tree of each thread in [profile] to its most expensive call path. */
  private fun findSlowestPaths(profile: String): String {
    val lines = profile.split('\n')
    val processedLines = mutableListOf<String>()
    var previousPrefixLength = 0

    for (line in lines) {
      if (line.isEmpty()) {
        previousPrefixLength = 0
        processedLines.add(line)
        continue
      }
      val match = PREFIX_REGEX.find(line) ?: continue
      val prefixLength = match.value.length
      val hasPlus = match.groupValues[1].isNotEmpty()

      if (prefixLength > previousPrefixLength || (!hasPlus && prefixLength >= previousPrefixLength)) {
        val processedLine = line.substring(prefixLength)
        processedLines.add(processedLine)
        previousPrefixLength = prefixLength
      } else {
        previousPrefixLength = Int.MAX_VALUE
      }
    }
    return processedLines.joinToString("\n")
  }
}
