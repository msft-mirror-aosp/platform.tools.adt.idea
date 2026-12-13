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
package com.android.tools.profilers.cpu.simpleperf

import com.android.testutils.TestUtils.resolveWorkspacePath
import com.android.tools.idea.protobuf.ByteString
import com.android.tools.profilers.cpu.CaptureNode
import com.android.tools.profilers.cpu.CpuProfilerTestUtils
import com.android.tools.profilers.cpu.TracePreProcessor
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.DeviceInfo
import com.intellij.execution.ExecutionException
import com.intellij.execution.process.ProcessOutput
import java.io.File
import java.io.FileOutputStream
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExpectedException
import org.junit.rules.TemporaryFolder

class SimpleperfSampleReporterTest {

  @get:Rule val expected = ExpectedException.none()!!
  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var reporterTempDir: File
  private lateinit var sampleReporter: SimpleperfSampleReporter

  @Before
  fun setUp() {
    reporterTempDir = tempFolder.newFolder("reporter_tmp")
    sampleReporter = SimpleperfSampleReporter(DeviceInfo.getDefaultInstance(), reporterTempDir)
  }

  @Test
  fun simpleperfBinaryShouldExist() {
    assertThat(File(sampleReporter.simpleperfBinaryPath).exists()).isTrue()
  }

  @Test
  fun preProcessingInvalidTraceReturnsFailure() {
    val processedTrace = sampleReporter.preProcessTrace(ByteString.copyFromUtf8("bad trace"), emptyList(), emptyList())
    assertThat(processedTrace).isEqualTo(TracePreProcessor.FAILURE)
    assertThat(reporterTempDir.listFiles()).isEmpty()

    val trace = tempFolder.newFile("cpu_trace_invalid.trace")
    FileOutputStream(trace).use { out -> out.write(processedTrace.toByteArray()) }

    // Trace can't be parsed by SimpleperfTraceParser. Expect an exception
    expected.expect(Exception::class.java)
    SimpleperfTraceParser().parse(trace, 0)
  }

  @Test
  fun preProcessingRawTraceReturnsValidTrace() {
    val processedTrace =
      sampleReporter.preProcessTrace(
        CpuProfilerTestUtils.traceFileToByteString("simpleperf_trace_without_symbols.trace"),
        emptyList(),
        emptyList(),
      )
    assertThat(processedTrace).isNotEqualTo(TracePreProcessor.FAILURE)
    assertThat(reporterTempDir.listFiles()).isEmpty()

    val trace = tempFolder.newFile("cpu_trace_valid.trace")
    FileOutputStream(trace).use { out -> out.write(processedTrace.toByteArray()) }

    // Trace can be parsed by SimpleperfTraceParser
    val parsedTrace = SimpleperfTraceParser().parse(trace, 0)
    assertThat(parsedTrace).isNotNull()
  }

  private fun unknownRawSymbolsSymbolizedOnlyIfValidSymDirProvided(symDir: List<String>, expectedName: String) {
    val rawTrace = CpuProfilerTestUtils.traceFileToByteString("simpleperf_trace_without_symbols.trace")

    // When providing a path to SimpleperfSampleReporter, we should include the --symdir flag in the report-sample command.
    // That happens even if the path does not contain valid .so files.
    val command = sampleReporter.getReportSampleCommand(tempFolder.newFile(), tempFolder.newFile(), symDir, emptyList())
    if (symDir.isEmpty()) {
      assertThat(command).doesNotContain("--symdir")
    } else {
      assertThat(command).contains("--symdir")
    }

    val trace = tempFolder.newFile()
    FileOutputStream(trace).use { out -> out.write(sampleReporter.preProcessTrace(rawTrace, symDir, emptyList()).toByteArray()) }
    val parsedTrace = SimpleperfTraceParser().parse(trace, 0)

    // Find the target node in a given thread, at a particular location in the tree
    var target = parsedTrace.getCaptureNode(15496)!!
    for (i in intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0)) {
      target = target.children[i]
    }
    assertThat(target!!.data.name).isEqualTo(expectedName)
  }

  @Test
  fun unknownSymbolsSymbolizedWhenProvidingSymDir() {
    val symDir = listOf(resolveWorkspacePath("tools/adt/idea/profilers/testData").toString())
    // The unknown symbol should be properly symbolized
    unknownRawSymbolsSymbolizedOnlyIfValidSymDirProvided(symDir, "DoExpensiveFpuCalculation")
  }

  @Test
  fun unknownSymbolsNotSymbolizedWhenSymDirNotProvided() {
    // The unknown symbol should not be properly symbolized, if no paths to symbols are provided.
    unknownRawSymbolsSymbolizedOnlyIfValidSymDirProvided(emptyList(), "libnative_cpu.so+0xdb18")
  }

  @Test
  fun unknownSymbolsNotSymbolizedWhenProvidingInvalidSymDir() {
    val symDir = listOf(resolveWorkspacePath("tools/adt/idea/profilers/testData/cputraces").toString()) // Dir without valid .so files
    // The unknown symbol should NO be properly symbolized
    unknownRawSymbolsSymbolizedOnlyIfValidSymDirProvided(symDir, "libnative_cpu.so+0xdb18")
  }

  @Test
  fun providingMultipleSymDirsResultsInMultipleFlags() {
    val symDir1 = resolveWorkspacePath("tools/adt/idea/profilers/testData/cputraces").toString()
    val symDir2 = resolveWorkspacePath("tools/adt/idea/profilers/testData").toString()

    // When providing multiples path to SimpleperfSampleReporter, we should include a --symdir flag in the report-sample command
    // corresponding to each directory passed.
    val command = sampleReporter.getReportSampleCommand(tempFolder.newFile(), tempFolder.newFile(), listOf(symDir1, symDir2), emptyList())
    assertThat(command.count { it == "--symdir" }).isEqualTo(2)

    val firstSymDirIndex = command.indexOfFirst { it == "--symdir" }
    assertThat(command[firstSymDirIndex + 1]).isEqualTo(symDir1)

    val secondSymDirIndex = command.indexOfLast { it == "--symdir" }
    assertThat(command[secondSymDirIndex + 1]).isEqualTo(symDir2)
  }

  private fun List<String>.flagsAfterOutput(): List<String> {
    val outputFlagIndex = indexOf("-o")
    assertThat(outputFlagIndex).isAtLeast(0)
    return subList(outputFlagIndex + 2, size)
  }

  @Test
  fun proguardMappingFileNotPassedWhenEmpty() {
    val command = sampleReporter.getReportSampleCommand(tempFolder.newFile(), tempFolder.newFile(), emptyList(), emptyList())
    assertThat(command.flagsAfterOutput()).isEmpty()
  }

  @Test
  fun missingProguardMappingFileIsSkippedAndTraceStillPreProcesses() {
    val rawTrace = CpuProfilerTestUtils.traceFileToByteString("simpleperf_trace_without_symbols.trace")
    val missingMappingPath = File(tempFolder.root, "nonexistent_proguard_mapping.txt").absolutePath
    val command = sampleReporter.getReportSampleCommand(tempFolder.newFile(), tempFolder.newFile(), emptyList(), listOf(missingMappingPath))
    assertThat(command.flagsAfterOutput()).isEmpty()

    val processedTrace = sampleReporter.preProcessTrace(rawTrace, emptyList(), listOf(missingMappingPath))
    assertThat(processedTrace).isNotEqualTo(TracePreProcessor.FAILURE)
  }

  @Test
  fun directoryAndInvalidProguardMappingPathsAreSkipped() {
    val dirPath = tempFolder.newFolder("mapping_dir").absolutePath
    val command =
      sampleReporter.getReportSampleCommand(
        tempFolder.newFile(),
        tempFolder.newFile(),
        emptyList(),
        listOf(dirPath, "", "invalid\u0000path"),
      )
    assertThat(command.flagsAfterOutput()).isEmpty()
  }

  @Test
  fun providingMultipleProguardMappingFilesResultsInMultipleFlags() {
    val mapping1 = tempFolder.newFile("mapping1.txt").absolutePath
    val mapping2 = tempFolder.newFile("mapping2.txt").absolutePath

    val command = sampleReporter.getReportSampleCommand(tempFolder.newFile(), tempFolder.newFile(), emptyList(), listOf(mapping1, mapping2))
    assertThat(command.flagsAfterOutput())
      .containsExactly("--proguard-mapping-file", mapping1, "--proguard-mapping-file", mapping2)
      .inOrder()
  }

  @Test
  fun javaSymbolsDeobfuscatedWhenProvidingProguardMappingFile() {
    val rawTrace = CpuProfilerTestUtils.traceFileToByteString("simpleperf_trace_without_symbols.trace")
    val mappingFile = tempFolder.newFile("proguard_mapping.txt")
    mappingFile.writeText(
      "com.example.DeobfuscatedTask -> android.com.java.profilertester.taskcategory.CpuTaskCategory\$NativeCodeTask:\n" +
        "    void deobfuscatedExecute() -> execute\n"
    )

    val command =
      sampleReporter.getReportSampleCommand(
        tempFolder.newFile(),
        tempFolder.newFile(),
        emptyList(),
        listOf(mappingFile.absolutePath),
      )
    assertThat(command.flagsAfterOutput()).containsExactly("--proguard-mapping-file", mappingFile.absolutePath).inOrder()

    fun collectAllNodeFullNames(root: CaptureNode): Set<String> {
      val names = mutableSetOf<String>()
      val stack = ArrayDeque<CaptureNode>()
      stack.add(root)
      while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        names.add(node.data.fullName)
        stack.addAll(node.children)
      }
      return names
    }

    val obfuscatedFullName = "android.com.java.profilertester.taskcategory.CpuTaskCategory\$NativeCodeTask.execute"
    val deobfuscatedFullName = "com.example.DeobfuscatedTask.deobfuscatedExecute"

    val traceWithoutMapping = tempFolder.newFile("cpu_trace_obfuscated.trace")
    FileOutputStream(traceWithoutMapping).use { out ->
      out.write(sampleReporter.preProcessTrace(rawTrace, emptyList(), emptyList()).toByteArray())
    }
    val parsedWithoutMapping = SimpleperfTraceParser().parse(traceWithoutMapping, 0)
    val namesWithoutMapping = parsedWithoutMapping.captureNodes.flatMap { collectAllNodeFullNames(it) }.toSet()
    assertThat(namesWithoutMapping).contains(obfuscatedFullName)
    assertThat(namesWithoutMapping).doesNotContain(deobfuscatedFullName)

    val traceWithMapping = tempFolder.newFile("cpu_trace_deobfuscated.trace")
    FileOutputStream(traceWithMapping).use { out ->
      out.write(sampleReporter.preProcessTrace(rawTrace, emptyList(), listOf(mappingFile.absolutePath)).toByteArray())
    }
    val parsedWithMapping = SimpleperfTraceParser().parse(traceWithMapping, 0)
    val namesWithMapping = parsedWithMapping.captureNodes.flatMap { collectAllNodeFullNames(it) }.toSet()
    assertThat(namesWithMapping).contains(deobfuscatedFullName)
    assertThat(namesWithMapping).doesNotContain(obfuscatedFullName)
  }

  @Test
  fun retriesWithoutProguardMappingWhenSimpleperfFailsWithMappingFile() {
    val rawTrace = CpuProfilerTestUtils.traceFileToByteString("simpleperf_trace_without_symbols.trace")
    val mappingFile = tempFolder.newFile("toctou_deleted_mapping.txt")
    var invocations = 0
    val reporter =
      SimpleperfSampleReporter(DeviceInfo.getDefaultInstance(), reporterTempDir) { command ->
        invocations++
        if (invocations == 1) {
          assertThat(command).contains("--proguard-mapping-file")
          // Simulate a TOCTOU deletion after buildProguardMappingArgs validated the file.
          assertThat(mappingFile.delete()).isTrue()
        } else {
          assertThat(command).doesNotContain("--proguard-mapping-file")
        }
        SimpleperfSampleReporter.runReportSample(command)
      }

    val processedTrace = reporter.preProcessTrace(rawTrace, emptyList(), listOf(mappingFile.absolutePath))
    assertThat(processedTrace).isNotEqualTo(TracePreProcessor.FAILURE)
    assertThat(invocations).isEqualTo(2)
    assertThat(reporterTempDir.listFiles()).isEmpty()

    val traceFile = tempFolder.newFile("cpu_trace_fallback.trace")
    FileOutputStream(traceFile).use { out -> out.write(processedTrace.toByteArray()) }
    assertThat(SimpleperfTraceParser().parse(traceFile, 0)).isNotNull()
  }

  private fun List<String>.flagValue(flag: String): String {
    val index = indexOf(flag)
    assertThat(index).isAtLeast(0)
    assertThat(index + 1).isLessThan(size)
    return this[index + 1]
  }

  private fun assertTempFilesExist(command: List<String>) {
    assertThat(File(command.flagValue("-i")).isFile).isTrue()
    assertThat(File(command.flagValue("-o")).isFile).isTrue()
  }

  @Test
  fun tempFilesAreCreatedInConfiguredTempDirectory() {
    var capturedInput: File? = null
    var capturedOutput: File? = null
    val expectedOutput = ByteString.copyFromUtf8("processed-trace")
    val reporter =
      SimpleperfSampleReporter(DeviceInfo.getDefaultInstance(), reporterTempDir) { command ->
        capturedInput = File(command.flagValue("-i"))
        capturedOutput = File(command.flagValue("-o"))
        assertThat(capturedInput!!.parentFile.canonicalFile).isEqualTo(reporterTempDir.canonicalFile)
        assertThat(capturedOutput!!.parentFile.canonicalFile).isEqualTo(reporterTempDir.canonicalFile)
        assertThat(capturedInput!!.isFile).isTrue()
        assertThat(capturedOutput!!.isFile).isTrue()
        capturedOutput!!.writeBytes(expectedOutput.toByteArray())
        ProcessOutput(0)
      }

    val result = reporter.preProcessTrace(ByteString.copyFromUtf8("raw-trace"), emptyList(), emptyList())

    assertThat(result).isEqualTo(expectedOutput)
    assertThat(capturedInput).isNotNull()
    assertThat(capturedOutput).isNotNull()
    assertThat(reporterTempDir.listFiles()).isEmpty()
  }

  @Test
  fun nonZeroExitWithoutMappingsDoesNotRetryAndDeletesTempFiles() {
    var invocations = 0
    val reporter =
      SimpleperfSampleReporter(DeviceInfo.getDefaultInstance(), reporterTempDir) { command ->
        invocations++
        assertTempFilesExist(command)
        ProcessOutput("", "simpleperf error", 1, false, false)
      }

    val result = reporter.preProcessTrace(ByteString.copyFromUtf8("raw-trace"), emptyList(), emptyList())

    assertThat(result).isEqualTo(TracePreProcessor.FAILURE)
    assertThat(invocations).isEqualTo(1)
    assertThat(reporterTempDir.listFiles()).isEmpty()
  }

  @Test
  fun bothInitialAndFallbackFailuresReturnFailureAndDeleteTempFiles() {
    val mappingFile = tempFolder.newFile("mapping_both_fail.txt")
    var invocations = 0
    val reporter =
      SimpleperfSampleReporter(DeviceInfo.getDefaultInstance(), reporterTempDir) { command ->
        invocations++
        assertTempFilesExist(command)
        if (invocations == 1) {
          assertThat(command).contains("--proguard-mapping-file")
        } else {
          assertThat(command).doesNotContain("--proguard-mapping-file")
        }
        ProcessOutput("", "failure $invocations", 1, false, false)
      }

    val result = reporter.preProcessTrace(ByteString.copyFromUtf8("raw-trace"), emptyList(), listOf(mappingFile.absolutePath))

    assertThat(result).isEqualTo(TracePreProcessor.FAILURE)
    assertThat(invocations).isEqualTo(2)
    assertThat(reporterTempDir.listFiles()).isEmpty()
  }

  @Test
  fun executionExceptionReturnsFailureAndDeletesTempFiles() {
    val mappingFile = tempFolder.newFile("mapping_exec_error.txt")
    var invocations = 0
    val reporter =
      SimpleperfSampleReporter(DeviceInfo.getDefaultInstance(), reporterTempDir) { command ->
        invocations++
        assertTempFilesExist(command)
        throw ExecutionException("failed to launch")
      }

    val result = reporter.preProcessTrace(ByteString.copyFromUtf8("raw-trace"), emptyList(), listOf(mappingFile.absolutePath))

    assertThat(result).isEqualTo(TracePreProcessor.FAILURE)
    assertThat(invocations).isEqualTo(1)
    assertThat(reporterTempDir.listFiles()).isEmpty()
  }

  @Test
  fun timeoutReturnsFailureWithoutRetryingAndDeletesTempFiles() {
    val mappingFile = tempFolder.newFile("mapping_timeout.txt")
    var invocations = 0
    val reporter =
      SimpleperfSampleReporter(DeviceInfo.getDefaultInstance(), reporterTempDir) { command ->
        invocations++
        assertTempFilesExist(command)
        assertThat(command).contains("--proguard-mapping-file")
        ProcessOutput("", "", 0, true, false)
      }

    val result = reporter.preProcessTrace(ByteString.copyFromUtf8("raw-trace"), emptyList(), listOf(mappingFile.absolutePath))

    assertThat(result).isEqualTo(TracePreProcessor.FAILURE)
    assertThat(invocations).isEqualTo(1)
    assertThat(reporterTempDir.listFiles()).isEmpty()
  }

  @Test
  fun timeoutDuringRetryReturnsFailureAndDeletesTempFiles() {
    val mappingFile = tempFolder.newFile("mapping_retry_timeout.txt")
    var invocations = 0
    val reporter =
      SimpleperfSampleReporter(DeviceInfo.getDefaultInstance(), reporterTempDir) { command ->
        invocations++
        assertTempFilesExist(command)
        if (invocations == 1) {
          assertThat(command).contains("--proguard-mapping-file")
          ProcessOutput("", "bad mapping", 1, false, false)
        } else {
          assertThat(command).doesNotContain("--proguard-mapping-file")
          ProcessOutput("", "", 0, true, false)
        }
      }

    val result = reporter.preProcessTrace(ByteString.copyFromUtf8("raw-trace"), emptyList(), listOf(mappingFile.absolutePath))

    assertThat(result).isEqualTo(TracePreProcessor.FAILURE)
    assertThat(invocations).isEqualTo(2)
    assertThat(reporterTempDir.listFiles()).isEmpty()
  }

  @Test
  fun extractErrorSummaryPrefersStderrFallsBackToStdoutAndTruncates() {
    assertThat(SimpleperfSampleReporter.extractErrorSummary(ProcessOutput("out", "  err  ", 1, false, false))).isEqualTo("err")
    assertThat(SimpleperfSampleReporter.extractErrorSummary(ProcessOutput("  out  ", "   ", 1, false, false))).isEqualTo("out")
    assertThat(SimpleperfSampleReporter.extractErrorSummary(ProcessOutput("", "", 1, false, false))).isEmpty()

    val maxLengthStderr = "e".repeat(SimpleperfSampleReporter.MAX_LOGGED_ERROR_LENGTH)
    assertThat(SimpleperfSampleReporter.extractErrorSummary(ProcessOutput("", maxLengthStderr, 1, false, false))).isEqualTo(maxLengthStderr)

    val longStderr = "e".repeat(SimpleperfSampleReporter.MAX_LOGGED_ERROR_LENGTH + 50)
    val summary = SimpleperfSampleReporter.extractErrorSummary(ProcessOutput("", longStderr, 1, false, false))
    assertThat(summary).isEqualTo(maxLengthStderr + "... (truncated)")
  }
}
