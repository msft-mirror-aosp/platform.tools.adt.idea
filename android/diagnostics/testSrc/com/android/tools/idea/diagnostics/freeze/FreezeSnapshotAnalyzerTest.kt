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

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FreezeSnapshotAnalyzerTest {

  @Test
  fun `owner of the monitor that blocks the EDT causes the freeze`() {
    val result = FreezeSnapshotAnalyzer.analyze(MONITOR_DUMP, threadCount = 3)

    // The lock owner is the third thread of the dump.
    assertThat(result.causeThreadIndex).isEqualTo(2)
  }

  @Test
  fun `busy EDT causes the freeze`() {
    val result = FreezeSnapshotAnalyzer.analyze(BUSY_EDT_DUMP, threadCount = 1)

    assertThat(result.causeThreadIndex).isEqualTo(0)
    assertThat(result.freezeCausingThreadStacks).hasSize(1)
    assertThat(result.freezeCausingThreadStacks.single()).contains("com.android.tools.idea.layout.Measurer.measure")
  }

  @Test
  fun `cause is unknown when the thread count does not match the dump`() {
    val result = FreezeSnapshotAnalyzer.analyze(MONITOR_DUMP, threadCount = 2)

    assertThat(result.causeThreadIndex).isNull()
  }

  @Test
  fun `invalid thread dump gives an empty result`() {
    val result = FreezeSnapshotAnalyzer.analyze("not a thread dump", threadCount = 1)

    assertThat(result.causeThreadIndex).isNull()
    assertThat(result.freezeCausingThreadStacks).isEmpty()
  }

  companion object {
    /** A thread as written by `com.intellij.diagnostic.ThreadDumper.dumpThreadInfo`. */
    private fun thread(name: String, state: String, javaState: String, frames: List<String>, lockLine: String = ""): String = buildString {
      append("\"$name\" prio=0 tid=0x0 nid=0x0 $state\n")
      append("     java.lang.Thread.State: $javaState\n")
      append("$lockLine\n")
      frames.forEach { append("\tat $it\n") }
      append('\n')
    }

    private val EDT_DISPATCH_FRAMES =
      listOf(
        "com.intellij.ide.IdeEventQueue.dispatchEvent(IdeEventQueue.kt:385)",
        "java.desktop@21.0.10/java.awt.EventDispatchThread.pumpOneEventForFilters(Unknown Source)",
        "java.desktop@21.0.10/java.awt.EventDispatchThread.run(Unknown Source)",
      )

    private val MONITOR_DUMP =
      thread(
        "AWT-EventQueue-0",
        "blocked",
        "BLOCKED",
        listOf("com.android.tools.idea.editor.Highlighter.update(Highlighter.kt:26)") + EDT_DISPATCH_FRAMES,
        lockLine = " on java.lang.Object@7dc7cbad owned by \"ApplicationImpl pooled thread 2\" Id=81",
      ) +
        thread(
          "Timer-0",
          "waiting on condition",
          "WAITING",
          listOf(
            "java.base@21.0.10/java.lang.Object.wait0(Native Method)",
            "java.base@21.0.10/java.lang.Object.wait(Unknown Source)",
            "java.base@21.0.10/java.util.TimerThread.mainLoop(Unknown Source)",
            "java.base@21.0.10/java.util.TimerThread.run(Unknown Source)",
          ),
        ) +
        thread(
          "ApplicationImpl pooled thread 2",
          "waiting on condition",
          "TIMED_WAITING",
          listOf(
            "java.base@21.0.10/java.lang.Thread.sleepNanos0(Native Method)",
            "java.base@21.0.10/java.lang.Thread.sleep(Unknown Source)",
            "com.android.tools.idea.editor.Indexer.waitForFiles(Indexer.kt:42)",
            "java.base@21.0.10/java.lang.Thread.run(Unknown Source)",
          ),
        )

    private val BUSY_EDT_DUMP =
      thread(
        "AWT-EventQueue-0",
        "runnable",
        "RUNNABLE",
        listOf("com.android.tools.idea.layout.Measurer.measure(Measurer.kt:35)") + EDT_DISPATCH_FRAMES,
      )
  }
}
