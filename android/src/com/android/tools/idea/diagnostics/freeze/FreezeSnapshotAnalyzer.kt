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

import com.intellij.openapi.diagnostic.ControlFlowException
import org.jetbrains.diogen.analysis.freeze.FreezeAnalyzer
import org.jetbrains.diogen.analysis.freeze.FreezeMessageFormatter
import org.jetbrains.diogen.analysis.freeze.ThreadDumpParser

/**
 * Analyzes the thread dumps sampled during a freeze with the IntelliJ diogen freeze analysis.
 *
 * The bundled [com.intellij.platform.diagnostic.freezeAnalyzer.FreezeAnalyzer] runs the same analysis, but it only returns the threads of
 * the freeze message, and nothing when there is no message for the freeze. [analyze] also returns the thread that the analysis considers
 * the cause of the freeze.
 */
object FreezeSnapshotAnalyzer {

  /**
   * The result of the analysis of a thread dump.
   *
   * @property freezeCausingThreadStacks the stack traces that the bundled FreezeAnalyzer returns for the freeze, empty when it returns no
   *   result
   * @property causeThreadIndex the index in the thread dump of the thread that causes the freeze, or `null` when it is unknown
   */
  class Result(val freezeCausingThreadStacks: List<String>, val causeThreadIndex: Int?)

  private val NO_RESULT = Result(emptyList(), null)

  /**
   * Analyzes [threadDump], a dump of [threadCount] threads written with [com.intellij.diagnostic.ThreadDumper.dumpThreadInfo]. Like the
   * bundled FreezeAnalyzer, returns an empty result instead of throwing when the analysis fails.
   */
  @JvmStatic
  fun analyze(threadDump: String, threadCount: Int): Result {
    return try {
      val parsedThreadDump = ThreadDumpParser.parse(threadDump)
      val result = FreezeAnalyzer.analyzeFreeze(parsedThreadDump)
      val freezeCausingThreadStacks = FreezeMessageFormatter.format(result, null)?.threads.orEmpty()
      // Each thread of the dump is parsed into one trace, so the index of the cause is the index of its thread.
      val traces = parsedThreadDump.traces
      val causeThreadIndex =
        result.cause?.let { cause -> traces.indexOfFirst { it === cause } }?.takeIf { it >= 0 && traces.size == threadCount }
      Result(freezeCausingThreadStacks, causeThreadIndex)
    } catch (e: RuntimeException) {
      if (e is ControlFlowException) throw e
      NO_RESULT
    }
  }
}
