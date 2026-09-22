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
package com.android.tools.idea.diagnostics.report

import com.android.utils.FileUtils
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.io.FileUtil
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.io.StringWriter
import java.nio.file.Path
import junit.framework.TestCase
import kotlin.io.path.createFile
import kotlin.io.path.writeText
import org.apache.http.entity.mime.MultipartEntityBuilder

class FreezeReportTest : TestCase() {
  private lateinit var tempDir: Path

  override fun setUp() {
    super.setUp()
    tempDir = FileUtil.createTempDirectory("FreezeReportTest", null).toPath()
  }

  override fun tearDown() {
    FileUtils.deleteRecursivelyIfExists(tempDir.toFile())
    super.tearDown()
  }

  fun `test asCrashReport sends the signature, the EDT stack and the profile`() {
    val report = freezeReport(hotPathStackTrace = HOT_PATH_STACK_TRACE, profileDiagnostics = PROFILE_DIAGNOSTICS, signature = SIGNATURE)

    val serialized = serialize(report)

    assertThat(partValue(serialized, "signature")).isEqualTo(SIGNATURE)
    // The signature part is only sent once, in the signature field.
    assertThat(serialized.split("name=\"signature\"")).hasSize(2)
    assertThat(partValue(serialized, "exception_info")).startsWith("com.android.ApplicationNotResponding: ")
    assertThat(partValue(serialized, "exception_info")).contains("com.intellij.ide.IdeEventQueue.dispatchEvent")
    assertThat(partValue(serialized, "profileDiagnostics")).isEqualTo(PROFILE_DIAGNOSTICS)
  }

  fun `test signature is not sent for reports without a signature part`() {
    // Reports saved by older versions don't have the part.
    val report = freezeReport(hotPathStackTrace = HOT_PATH_STACK_TRACE, profileDiagnostics = PROFILE_DIAGNOSTICS, signature = null)

    val serialized = serialize(report)

    assertThat(partValue(serialized, "exception_info")).contains("com.intellij.ide.IdeEventQueue.dispatchEvent")
    assertThat(partValue(serialized, "profileDiagnostics")).isEqualTo(PROFILE_DIAGNOSTICS)
    assertThat(partValue(serialized, "signature")).isNull()
  }

  fun `test empty or missing dump returns empty ANR stacktrace`() {
    val report =
      FreezeReport(
        threadDumpPath = null,
        reportParts = emptyMap(),
        binaryReportParts = emptyMap(),
        timedOut = false,
        totalDuration = null,
        description = null,
      )

    val serialized = serialize(report)

    assertThat(serialized).contains("name=\"exception_info\"")
    assertThat(serialized).contains("missingEdtStack")
    assertThat(serialized).doesNotContain("name=\"profileDiagnostics\"")
    assertThat(serialized).doesNotContain("name=\"signature\"")
  }

  fun `test empty thread dump file on disk returns empty ANR stacktrace`() {
    val dumpFile = tempDir.resolve("emptyDump.txt")
    dumpFile.createFile()

    val report =
      FreezeReport(
        threadDumpPath = dumpFile,
        reportParts = emptyMap(),
        binaryReportParts = emptyMap(),
        timedOut = false,
        totalDuration = 1000L,
        description = "Empty File Test",
      )

    val serialized = serialize(report)

    assertThat(serialized).contains("name=\"exception_info\"")
    assertThat(serialized).contains("missingEdtStack")
    assertThat(serialized).doesNotContain("name=\"signature\"")
  }

  private fun freezeReport(hotPathStackTrace: String, profileDiagnostics: String, signature: String?): FreezeReport {
    val hotPathFile = tempDir.resolve("hotPathStackTrace.txt")
    hotPathFile.writeText(hotPathStackTrace)
    val reportParts =
      mutableMapOf("profileDiagnostics" to tempDir.resolve("profileDiagnostics.txt").also { it.writeText(profileDiagnostics) })
    if (signature != null) {
      reportParts["signature"] = tempDir.resolve("signature.txt").also { it.writeText(signature) }
    }
    return FreezeReport(
      threadDumpPath = hotPathFile,
      reportParts = reportParts,
      binaryReportParts = emptyMap(),
      timedOut = false,
      totalDuration = 59200L,
      description = "Freeze Test",
    )
  }

  private fun serialize(report: FreezeReport): String {
    val builder = MultipartEntityBuilder.create()
    report.asCrashReport().serialize(builder)
    val outputStream = ByteArrayOutputStream()
    builder.build().writeTo(outputStream)
    return outputStream.toString()
  }

  /** Returns the value of the multipart form field [name], or `null` if the field is missing. */
  private fun partValue(serialized: String, name: String): String? {
    val nameIndex = serialized.indexOf("name=\"$name\"")
    if (nameIndex < 0) return null
    val valueStart = serialized.indexOf("\r\n\r\n", nameIndex) + 4
    return serialized.substring(valueStart, serialized.indexOf("\r\n--", valueStart))
  }

  fun `test FreezeReport serialization and deserialization preserves properties`() {
    val dumpFile = tempDir.resolve("dump.txt").createFile()
    val logFile = tempDir.resolve("idea.log").createFile()
    val signatureFile = tempDir.resolve("signature.txt").also { it.writeText(SIGNATURE) }
    val baseProperties =
      DiagnosticReportProperties(
        uptime = 1000L,
        reportTime = 2000L,
        sessionId = "session",
        studioVersion = "studio",
        kotlinVersion = "kotlin",
      )
    val originalReport =
      FreezeReport(
        threadDumpPath = dumpFile,
        reportParts = mapOf("log" to logFile, FreezeReport.KEY_SIGNATURE to signatureFile),
        binaryReportParts = emptyMap(),
        timedOut = true,
        totalDuration = 12345L,
        description = "Sample Freeze Description",
        baseProperties = baseProperties,
      )

    // Write the report and read it back like StudioReportDatabase does.
    val serialized = StringWriter().also { originalReport.serializeReport(it) }.toString()
    val deserialized = DiagnosticReport.readDiagnosticReports(StringReader(serialized)).single() as FreezeReport

    assertThat(deserialized.threadDumpPath).isEqualTo(dumpFile)
    assertThat(deserialized.reportParts).containsExactly("log", logFile, FreezeReport.KEY_SIGNATURE, signatureFile)
    assertThat(deserialized.binaryReportParts).isEmpty()
    assertThat(deserialized.timedOut).isTrue()
    assertThat(deserialized.totalDuration).isEqualTo(12345L)
    assertThat(deserialized.description).isEqualTo("Sample Freeze Description")
    assertThat(deserialized.properties).isEqualTo(baseProperties)
  }

  companion object {
    private const val SIGNATURE = "freeze:com.android.tools.idea.run.deployment.Worker.perform-d5eb669d"

    /** Hot path stack trace of the EDT, as written by ThreadSamplingReportContributor. */
    private val HOT_PATH_STACK_TRACE =
      listOf(
          "\"AWT-EventQueue-0\" tid=0x0 runnable",
          "     java.lang.Thread.State: RUNNABLE",
          "     Frozen for 59secs",
          "\tat com.intellij.openapi.application.impl.ReadMostlyRWLock.writeLock(ReadMostlyRWLock.java:100)",
          "\tat com.intellij.openapi.application.impl.ApplicationImpl.runIntendedWriteActionOnCurrentThread(ApplicationImpl.java:831)",
          "\tat com.intellij.ide.IdeEventQueue.dispatchEvent(IdeEventQueue.kt:385)",
        )
        .joinToString("\n", postfix = "\n")

    private val PROFILE_DIAGNOSTICS =
      """
      AWT-EventQueue-0, TID: 80 [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.run(EventDispatchThread.java:92) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpEvents(EventDispatchThread.java:105) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpEvents(EventDispatchThread.java:113) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpEventsForHierarchy(EventDispatchThread.java:117) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpEventsForFilter(EventDispatchThread.java:128) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpOneEventForFilters(EventDispatchThread.java:207) [59200ms]
      com.intellij.ide.IdeEventQueue.dispatchEvent(IdeEventQueue.kt:385) [59200ms]
      com.intellij.openapi.application.impl.ApplicationImpl.runIntendedWriteActionOnCurrentThread(ApplicationImpl.java:831) [59200ms]
      com.intellij.openapi.application.impl.ReadMostlyRWLock.writeLock(ReadMostlyRWLock.java:100) [59200ms]

      ApplicationImpl pooled thread 2, TID: 81 [59200ms]
      java.base@17.0.7/java.lang.Thread.run(Thread.java:833) [59200ms]
      com.intellij.openapi.application.impl.ApplicationImpl.runReadAction(ApplicationImpl.java:950) [59200ms]
      com.intellij.openapi.application.ReadAction.compute(ReadAction.java:50) [59200ms]
      com.android.tools.idea.run.deployment.Worker.perform(Worker.kt:120) [59200ms]
      """
        .trimIndent()
  }
}
