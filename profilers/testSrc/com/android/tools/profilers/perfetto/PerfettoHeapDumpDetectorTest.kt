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
package com.android.tools.profilers.perfetto

import com.android.testutils.TestUtils.resolveWorkspacePath
import com.android.tools.idea.protobuf.CodedInputStream
import com.android.tools.idea.protobuf.CodedOutputStream
import com.android.tools.idea.protobuf.WireFormat
import com.android.tools.profilers.ProfilerCaptureFileUtils
import com.android.tools.profilers.tasks.ProfilerTaskType
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.DeflaterOutputStream
import kotlin.random.Random
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import perfetto.protos.PerfettoConfig.DataSourceConfig
import perfetto.protos.PerfettoConfig.TraceConfig

class PerfettoHeapDumpDetectorTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  @Test
  fun `trace with one heap dump`() {
    // A Java heap dump recorded by Perfetto, saved with an extension that is otherwise opened as a System Trace.
    val trace = temporaryFolder.newFile("trace.perfetto")
    resolveWorkspacePath(HEAP_DUMP_TRACE).toFile().copyTo(trace, overwrite = true)

    assertThat(ProfilerCaptureFileUtils.getFileTaskType(trace)).isEqualTo(ProfilerTaskType.HEAP_DUMP)
  }

  @Test
  fun `compressed trace with one heap dump`() {
    // The same heap dump with its packets, config included, compressed in batches, as Perfetto writes a recording that uses deflate.
    val trace = writeTrace(readPackets(resolveWorkspacePath(HEAP_DUMP_TRACE).toFile()).chunked(8).map(::compressedPacket))

    assertThat(ProfilerCaptureFileUtils.getFileTaskType(trace)).isEqualTo(ProfilerTaskType.HEAP_DUMP)
  }

  @Test
  fun `system trace`() {
    // A System Trace recorded by Perfetto still opens as one, now that its content is read.
    val trace = temporaryFolder.newFile("trace.perfetto")
    resolveWorkspacePath(SYSTEM_TRACE).toFile().copyTo(trace, overwrite = true)

    assertThat(ProfilerCaptureFileUtils.getFileTaskType(trace)).isEqualTo(ProfilerTaskType.SYSTEM_TRACE)
  }

  @Test
  fun `trace that records heap dumps without holding one`() {
    // ART writes nothing when it fails to dump the process; it still routes to Heap Dump rather than opening as an empty System Trace.
    val trace = writeTrace(listOf("android.java_hprof"), heapGraphPackets = emptyList())

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isEqualTo(0)
    assertThat(ProfilerCaptureFileUtils.getFileTaskType(trace)).isEqualTo(ProfilerTaskType.HEAP_DUMP)
  }

  @Test
  fun `empty file`() {
    val trace = temporaryFolder.newFile("empty.perfetto")

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
    assertThat(ProfilerCaptureFileUtils.getFileTaskType(trace)).isEqualTo(ProfilerTaskType.SYSTEM_TRACE)
  }

  @Test
  fun `legacy extension matches heap dump without reading content`() {
    val legacy = temporaryFolder.newFile("legacy.perfetto-java-heap-dump")

    assertThat(ProfilerCaptureFileUtils.hasGenericPerfettoExtension(legacy)).isFalse()
    assertThat(ProfilerCaptureFileUtils.getFileTaskType(legacy)).isEqualTo(ProfilerTaskType.HEAP_DUMP)
  }

  @Test
  fun `trace with two heap dumps`() {
    val trace = writeTrace(listOf("android.java_hprof"), heapGraphPackets = listOf(PID to 100L, PID to 100L, PID to 200L))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isEqualTo(2)
    assertThat(ProfilerCaptureFileUtils.getFileTaskType(trace)).isEqualTo(ProfilerTaskType.SYSTEM_TRACE)
  }

  @Test
  fun `heap dumps of two processes at the same time`() {
    // Heap dumps are told apart by their process too, as TraceProcessor does.
    val trace = writeTrace(listOf("android.java_hprof"), heapGraphPackets = listOf(PID to 100L, PID + 1 to 100L))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isEqualTo(2)
  }

  @Test
  fun `system trace with one heap dump`() {
    // A System Trace that also took a heap dump stays a System Trace.
    val trace = writeTrace(listOf("linux.ftrace", "android.java_hprof"), heapGraphPackets = listOf(PID to 100L))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
  }

  @Test
  fun `system trace with one heap dump in a compressed batch`() {
    // Released versions of Perfetto compress the config with the rest of the trace.
    val trace =
      writeTrace(listOf(compressedPacket(listOf(configPacket(listOf("linux.ftrace", "android.java_hprof")), heapGraphPacket(PID, 100L)))))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
  }

  @Test
  fun `heap dump with packages list`() {
    // Perfetto's java_heap_dump script also records the installed packages by default.
    val trace = writeTrace(listOf("android.java_hprof", "android.packages_list"), heapGraphPackets = listOf(PID to 100L))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isEqualTo(1)
  }

  @Test
  fun `heap dump with packages list and process stats`() {
    val trace =
      writeTrace(listOf("android.java_hprof", "android.packages_list", "linux.process_stats"), heapGraphPackets = listOf(PID to 100L))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isEqualTo(1)
  }

  @Test
  fun `trace with only process stats`() {
    val trace = writeTrace(listOf("linux.process_stats"), heapGraphPackets = listOf(PID to 100L))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isEqualTo(0)
  }

  @Test
  fun `heap dump on out of memory error`() {
    val trace = writeTrace(listOf("android.java_hprof.oom"), heapGraphPackets = listOf(PID to 100L))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isEqualTo(1)
  }

  @Test
  fun `heap dump without config`() {
    // Without a config, the trace doesn't say whether it records anything besides the heap dump.
    val trace = writeTrace(dataSources = null, heapGraphPackets = listOf(PID to 100L))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
  }

  @Test
  fun `heap dump with config after the first packets`() {
    // Perfetto writes the config within the first packets, so a trace that has none there is settled without reading the rest.
    val packetsBeforeConfig = List(64) { timestamp -> message { writeUInt64(8, timestamp.toLong()) } }
    val trace = writeTrace(packetsBeforeConfig + configPacket(listOf("android.java_hprof")) + heapGraphPacket(PID, 100L))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
  }

  @Test
  fun `heap dump with oversized config`() {
    // A config far larger than Perfetto writes isn't from a trace it wrote, even one that records only Java heap dumps.
    val dataSource = DataSourceConfig.newBuilder().setName("android.java_hprof").setLegacyConfig("x".repeat(2 shl 20))
    val config = TraceConfig.newBuilder().addDataSources(TraceConfig.DataSource.newBuilder().setConfig(dataSource)).build()
    val oversizedConfigPacket = message { writeByteArray(33, config.toByteArray()) }
    val trace = writeTrace(listOf(oversizedConfigPacket, heapGraphPacket(PID, 100L)))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
  }

  @Test
  fun `heap dump compressed with zstd`() {
    // zstd isn't supported, so the trace is settled at its first zstd batch, before the heap dump that follows.
    val zstdPacket = message { writeByteArray(133, ByteArray(64)) }
    val trace = writeTrace(listOf(configPacket(listOf("android.java_hprof")), zstdPacket, heapGraphPacket(PID, 100L)))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
  }

  @Test
  fun `compressed batch that is not deflate`() {
    val damagedPacket = message { writeByteArray(50, Random(0).nextBytes(256)) }
    val trace = writeTrace(listOf(configPacket(listOf("android.java_hprof")), damagedPacket))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
  }

  @Test
  fun `nested compressed batch`() {
    // Perfetto never nests batches, so the trace isn't one it wrote.
    val nestedPacket = compressedPacket(listOf(compressedPacket(listOf(heapGraphPacket(PID, 100L)))))
    val trace = writeTrace(listOf(configPacket(listOf("android.java_hprof")), nestedPacket))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
  }

  @Test
  fun `oversized compressed batch`() {
    // A batch far larger than Perfetto writes is rejected before it is read, so its size alone is written.
    val oversizedPacket = message {
      writeTag(50, WireFormat.WIRETYPE_LENGTH_DELIMITED)
      writeUInt32NoTag(32 shl 20)
    }
    val trace = writeTrace(listOf(configPacket(listOf("android.java_hprof")), oversizedPacket))

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isNull()
  }

  @Test
  fun `heap dump cut off in its objects`() {
    // The objects of a heap dump are skipped, so a trace cut off among those of its last packet still counts the heap dump, as
    // TraceProcessor does from the packets before. The cut drops 32 of the 64 bytes of objects of that packet.
    val trace = writeTrace(listOf("android.java_hprof"), heapGraphPackets = listOf(PID to 100L, PID to 100L))
    trace.writeBytes(trace.readBytes().let { it.copyOf(it.size - 32) })

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isEqualTo(1)
  }

  @Test
  fun `reordered and empty tar-bundled heap dumps`() {
    // Reordered archive with directory, macOS hidden file holding a System Trace (must be ignored), >64 deobfuscation packets, and symbols.
    val reordered =
      temporaryFolder.writeTar(
        listOf(
          "._trace.perfetto" to resolveWorkspacePath(SYSTEM_TRACE).toFile().readBytes(),
          "deobfuscation.pb" to traceBytes(List(100) { deobfuscationPacket() }),
          "symbols.pb" to traceBytes(listOf(moduleSymbolsPacket())),
          "trace.perfetto" to resolveWorkspacePath(HEAP_DUMP_TRACE).toFile().readBytes(),
        ),
        directories = listOf("bundle/"),
      )
    assertThat(PerfettoHeapDumpDetector.countHeapDumps(reordered)).isEqualTo(1)
    assertThat(ProfilerCaptureFileUtils.getFileTaskType(reordered)).isEqualTo(ProfilerTaskType.HEAP_DUMP)

    // Empty (0-dump) deobfuscated heap dump TAR still routes to Heap Dump (CL 1 contract).
    val emptyHeapDump =
      temporaryFolder.writeTar(
        listOf(
          "trace.perfetto" to traceBytes(listOf(configPacket(listOf("android.java_hprof")))),
          "deobfuscation.pb" to traceBytes(listOf(deobfuscationPacket())),
        )
      )
    assertThat(PerfettoHeapDumpDetector.countHeapDumps(emptyHeapDump)).isEqualTo(0)
    assertThat(ProfilerCaptureFileUtils.getFileTaskType(emptyHeapDump)).isEqualTo(ProfilerTaskType.HEAP_DUMP)
  }

  @Test
  fun `tar with two heap dump traces`() {
    val bundled =
      temporaryFolder.writeTar(
        listOf(
          "dump1.perfetto" to traceBytes(listOf(configPacket(listOf("android.java_hprof")), heapGraphPacket(PID, 100L))),
          "dump2.perfetto" to traceBytes(listOf(configPacket(listOf("android.java_hprof")), heapGraphPacket(PID, 200L))),
          "deobfuscation.pb" to traceBytes(listOf(deobfuscationPacket())),
        )
      )

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(bundled)).isEqualTo(2)
    assertThat(ProfilerCaptureFileUtils.getFileTaskType(bundled)).isEqualTo(ProfilerTaskType.SYSTEM_TRACE)
  }

  @Test
  fun `tar archive rejects non-heap-dump, mixed, and corrupt bundles`() {
    val singleHeapDump = traceBytes(listOf(configPacket(listOf("android.java_hprof")), heapGraphPacket(PID, 100L)))
    val systemTraceBytes = resolveWorkspacePath(SYSTEM_TRACE).toFile().readBytes()

    val bundledSystemTrace =
      temporaryFolder.writeTar(
        listOf("trace.perfetto" to systemTraceBytes, "deobfuscation.pb" to traceBytes(listOf(deobfuscationPacket())))
      )
    assertThat(PerfettoHeapDumpDetector.countHeapDumps(bundledSystemTrace)).isNull()
    assertThat(ProfilerCaptureFileUtils.getFileTaskType(bundledSystemTrace)).isEqualTo(ProfilerTaskType.SYSTEM_TRACE)

    val mixed = temporaryFolder.writeTar(listOf("dump.perfetto" to singleHeapDump, "sys.perfetto" to systemTraceBytes))
    assertThat(PerfettoHeapDumpDetector.countHeapDumps(mixed)).isNull()

    val sidecarOnly = temporaryFolder.writeTar(listOf("deobfuscation.pb" to traceBytes(listOf(deobfuscationPacket()))))
    assertThat(PerfettoHeapDumpDetector.countHeapDumps(sidecarOnly)).isNull()

    val damagedDeflate =
      temporaryFolder.writeTar(
        listOf(
          "trace.perfetto" to
            traceBytes(listOf(configPacket(listOf("android.java_hprof")), message { writeByteArray(50, Random(0).nextBytes(256)) }))
        )
      )
    assertThat(PerfettoHeapDumpDetector.countHeapDumps(damagedDeflate)).isNull()

    val validTar = temporaryFolder.writeTar(listOf("trace.perfetto" to singleHeapDump))
    val truncatedTar = File.createTempFile("truncated", ".perfetto", temporaryFolder.root)
    truncatedTar.writeBytes(validTar.readBytes().copyOf(520))
    assertThat(PerfettoHeapDumpDetector.countHeapDumps(truncatedTar)).isNull()
  }

  @Test
  fun `raw trace with ustar magic at offset 257 and non-octal checksum bytes`() {
    val config =
      TraceConfig.newBuilder()
        .addDataSources(TraceConfig.DataSource.newBuilder().setConfig(DataSourceConfig.newBuilder().setName("android.java_hprof")))
        .setUniqueSessionName("9".repeat(520))
        .build()
    val rawBytes = traceBytes(listOf(message { writeByteArray(33, config.toByteArray()) }, heapGraphPacket(PID, 100L)))
    val ustarMagic = "ustar\u000000".toByteArray(Charsets.US_ASCII)
    assertThat(rawBytes[148]).isEqualTo('9'.code.toByte())
    ustarMagic.copyInto(rawBytes, destinationOffset = 257)
    val trace = temporaryFolder.newFile("raw-ustar.perfetto").apply { writeBytes(rawBytes) }

    assertThat(PerfettoHeapDumpDetector.countHeapDumps(trace)).isEqualTo(1)
    assertThat(ProfilerCaptureFileUtils.getFileTaskType(trace)).isEqualTo(ProfilerTaskType.HEAP_DUMP)
  }

  /**
   * Writes a trace whose config records [dataSources], or that has no config if it's null, followed by a `heap_graph` packet for each of
   * [heapGraphPackets], given as its process and timestamp.
   */
  private fun writeTrace(dataSources: List<String>?, heapGraphPackets: List<Pair<Int, Long>>): File =
    writeTrace(
      listOfNotNull(dataSources?.let(::configPacket)) + heapGraphPackets.map { (pid, timestamp) -> heapGraphPacket(pid, timestamp) }
    )

  /** Writes a trace made of [packets], each the content of a `Trace.packet`. */
  private fun writeTrace(packets: List<ByteArray>): File {
    val file = temporaryFolder.newFile("trace.perfetto")
    file.writeBytes(traceBytes(packets))
    return file
  }

  /** Encodes [packets] as `Trace.packet` messages. */
  private fun traceBytes(packets: List<ByteArray>): ByteArray =
    ByteArrayOutputStream()
      .also { output -> CodedOutputStream.newInstance(output).apply { packets.forEach { writeByteArray(1, it) } }.flush() }
      .toByteArray()

  /** Returns a `TracePacket` holding a `deobfuscation_mapping` (field 64). */
  private fun deobfuscationPacket(): ByteArray = message { writeByteArray(64, message { writeString(1, "com.example.app") }) }

  /** Returns a `TracePacket` holding `module_symbols` (field 61). */
  private fun moduleSymbolsPacket(): ByteArray = message { writeByteArray(61, message { writeString(1, "/data/app/lib.so") }) }

  /** Returns a packet holding a config that records [dataSources]. */
  private fun configPacket(dataSources: List<String>): ByteArray {
    val config = TraceConfig.newBuilder()
    for (dataSource in dataSources) {
      config.addDataSources(TraceConfig.DataSource.newBuilder().setConfig(DataSourceConfig.newBuilder().setName(dataSource)))
    }
    // TracePacket { trace_config }
    return message { writeByteArray(33, config.build().toByteArray()) }
  }

  /** Returns a `heap_graph` packet of the heap dump taken from [pid] at [timestamp]. */
  private fun heapGraphPacket(pid: Int, timestamp: Long): ByteArray =
    // TracePacket { timestamp, heap_graph { pid, objects } }
    message {
      writeUInt64(8, timestamp)
      writeByteArray(
        56,
        message {
          writeInt32(1, pid)
          writeByteArray(2, ByteArray(64))
        },
      )
    }

  /** Returns a packet holding [packets] compressed with deflate, the way Perfetto compresses them. */
  private fun compressedPacket(packets: List<ByteArray>): ByteArray {
    val compressedPackets = ByteArrayOutputStream()
    DeflaterOutputStream(compressedPackets).use { deflater ->
      CodedOutputStream.newInstance(deflater).apply { packets.forEach { writeByteArray(1, it) } }.flush()
    }
    // TracePacket { compressed_packets }
    return message { writeByteArray(50, compressedPackets.toByteArray()) }
  }

  /** Returns the packets of the trace in [file]. */
  private fun readPackets(file: File): List<ByteArray> =
    file.inputStream().use { input ->
      val trace = CodedInputStream.newInstance(input)
      generateSequence { if (trace.readTag() == 0) null else trace.readByteArray() }.toList()
    }

  private fun message(write: CodedOutputStream.() -> Unit): ByteArray {
    val bytes = ByteArrayOutputStream()
    CodedOutputStream.newInstance(bytes).apply(write).flush()
    return bytes.toByteArray()
  }

  private companion object {
    const val PID = 1234

    /** A Java heap dump of ProfilerTester recorded by Perfetto. */
    const val HEAP_DUMP_TRACE = "tools/base/profiler/native/trace_processor_daemon/testdata/profilertester.perfetto-java-heap-dump"

    /** A System Trace recorded by Perfetto. */
    const val SYSTEM_TRACE = "tools/adt/idea/profilers/testData/cputraces/perfetto.trace"
  }
}

/** Writes a POSIX TAR archive with a `.perfetto` extension holding [entries] and optional [directories] and [symlinks]. */
internal fun TemporaryFolder.writeTar(
  entries: List<Pair<String, ByteArray>>,
  directories: List<String> = emptyList(),
  symlinks: List<Pair<String, String>> = emptyList(),
): File {
  val file = File.createTempFile("trace", ".perfetto", root)
  TarArchiveOutputStream(file.outputStream()).use { tar ->
    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
    for (dir in directories) {
      tar.putArchiveEntry(TarArchiveEntry(dir))
      tar.closeArchiveEntry()
    }
    for ((name, bytes) in entries) {
      val entry = TarArchiveEntry(name).apply { size = bytes.size.toLong() }
      tar.putArchiveEntry(entry)
      tar.write(bytes)
      tar.closeArchiveEntry()
    }
    for ((name, target) in symlinks) {
      val entry = TarArchiveEntry(name, TarConstants.LF_SYMLINK).apply { linkName = target }
      tar.putArchiveEntry(entry)
      tar.closeArchiveEntry()
    }
  }
  return file
}
