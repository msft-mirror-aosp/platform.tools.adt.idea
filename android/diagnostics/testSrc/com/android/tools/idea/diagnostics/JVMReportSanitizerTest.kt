/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.diagnostics

import com.android.testutils.TestUtils
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JVMReportSanitizerTest {

  @Rule @JvmField val tmpFolder = TemporaryFolder()

  private fun generateTestFile(path: String): File {
    val reportPath: Path = TestUtils.resolveWorkspacePath(path)
    return reportPath.toFile()
  }

  private fun generateSanitizedString(path: String): String {
    val sanitizedReport = StringBuilder()
    val sanitizedReportPath: Path = TestUtils.resolveWorkspacePath(path)
    val sanitizedReportStream: InputStream = sanitizedReportPath.toFile().inputStream()
    BufferedReader(InputStreamReader(sanitizedReportStream)).use { reader ->
      var line: String?
      while (reader.readLine().also { line = it } != null) {
        sanitizedReport.append(line).append("\n")
      }
    }
    return sanitizedReport.toString()
  }

  @Test
  fun testSanitizeFullReport() {
    val JVMReportFullRelativePath = "tools/adt/idea/android/testData/diagnostics/JVMReportFull.log"
    val JVMReportFullSanitizedRelativePath = "tools/adt/idea/android/testData/diagnostics/JVMReportFullSanitized.log"

    val fullReportFile = generateTestFile(JVMReportFullRelativePath)
    val fullReportSanitizedString = generateSanitizedString(JVMReportFullSanitizedRelativePath)
    assertEquals(fullReportSanitizedString, JVMReportSanitizer.sanitize(fullReportFile))

    val JVMReportWindowsRelativePath = "tools/adt/idea/android/testData/diagnostics/JVMReportWindows.txt"
    val JVMReportWindowsSanitizedRelativePath = "tools/adt/idea/android/testData/diagnostics/JVMReportWindowsSanitized.txt"

    val windowsFile = generateTestFile(JVMReportWindowsRelativePath)
    val windowsSanitizedString = generateSanitizedString(JVMReportWindowsSanitizedRelativePath)
    assertEquals(windowsSanitizedString, JVMReportSanitizer.sanitize(windowsFile))
  }

  @Test
  fun testSanitizeReportsMissingSections() {
    val JVMReportMissingHeaderRelativePath = "tools/adt/idea/android/testData/diagnostics/JVMReportMissingHeader.log"
    val JVMReportMissingHeaderSanitizedRelativePath = "tools/adt/idea/android/testData/diagnostics/JVMReportMissingHeaderSanitized.log"

    val missingHeaderFile: File = generateTestFile(JVMReportMissingHeaderRelativePath)
    val missingHeaderSanitizedString = generateSanitizedString(JVMReportMissingHeaderSanitizedRelativePath)
    assertEquals(missingHeaderSanitizedString, JVMReportSanitizer.sanitize(missingHeaderFile))

    val JVMReportMissingMultipleSectionsRelativePath = "tools/adt/idea/android/testData/diagnostics/JVMReportMissingMultipleSections.log"
    val JVMReportMissingMultipleSectionsSanitizedRelativePath =
      "tools/adt/idea/android/testData/diagnostics/JVMReportMissingMultipleSectionsSanitized.log"

    val missingMultipleSectionsFile: File = generateTestFile(JVMReportMissingMultipleSectionsRelativePath)
    val missingMultipleSectionsSanitizedString = generateSanitizedString(JVMReportMissingMultipleSectionsSanitizedRelativePath)
    assertEquals(missingMultipleSectionsSanitizedString, JVMReportSanitizer.sanitize(missingMultipleSectionsFile))
  }

  @Test
  fun testSanitizeEmptyFile() {
    val emptyFile = tmpFolder.newFile("emptyFile")
    assertEquals("", JVMReportSanitizer.sanitize(emptyFile))
  }

  @Test
  fun testTrimThreadAndDynamicLibrarySubsections() {
    // Native out-of-memory crashes can have tens of thousands of threads or memory mappings, which used to push the SYSTEM section out of
    // the uploaded report.
    val report = tmpFolder.newFile("manyThreads.log")
    report.writeText(
      buildString {
        appendLine("#")
        appendLine("# There is insufficient memory for the Java Runtime Environment to continue.")
        appendLine("#")
        appendLine()
        appendLine("---------------  P R O C E S S  ---------------")
        appendLine()
        appendLine("Threads class SMR info:")
        appendLine("_java_thread_list=0x0000639a37453200, length=3000, elements={")
        repeat(750) { appendLine("0x0000639a645571b0, 0x0000639a645591d0, 0x0000639a6455af70, 0x0000639a6455cd10,") }
        appendLine("}")
        appendLine()
        appendLine("Java Threads: ( => current thread )")
        repeat(3000) {
          appendLine(
            "  0x0000639a645571b0 JavaThread \"ApplicationImpl pooled thread $it\" [_thread_blocked, id=$it, stack(0x0,0x0) (1024K)]"
          )
        }
        appendLine()
        appendLine("Dynamic libraries:")
        repeat(5000) { appendLine("7d6520a28000-7d6520bc0000 r-xp 00028000 08:02 56364113                   /home/user/lib/libfoo.so") }
        appendLine()
        appendLine("---------------  S Y S T E M  ---------------")
        appendLine()
        appendLine("Memory: 4k page, physical 15717456k(1341328k free), swap 20971516k(15555268k free)")
      }
    )

    val sanitized = JVMReportSanitizer.sanitize(report)

    // The first lines of each subsection are kept, including the thread count.
    assertTrue(sanitized.contains("Threads class SMR info:\n_java_thread_list=0x0000639a37453200, length=3000, elements={\n"))
    assertEquals(10, sanitized.lines().count { it.contains("JavaThread \"ApplicationImpl pooled thread") })
    assertEquals(10, sanitized.lines().count { it.startsWith("7d6520a28000-7d6520bc0000 r-xp") })
    // The rest is replaced by the number of skipped lines.
    assertTrue(sanitized.contains("<Skipped 742 lines>"))
    assertTrue(sanitized.contains("<Skipped 2990 lines>"))
    assertTrue(sanitized.contains("<Skipped 4990 lines>"))
    assertFalse(sanitized.contains("/home/user/lib/libfoo.so"))
    // The SYSTEM section is kept in full.
    assertTrue(
      sanitized.endsWith(
        "---------------  S Y S T E M  ---------------\n\nMemory: 4k page, physical 15717456k(1341328k free), swap 20971516k(15555268k free)\n"
      )
    )
  }
}
