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

import com.android.tools.idea.protobuf.CodedInputStream
import com.android.tools.idea.protobuf.WireFormat
import com.android.tools.profilers.perfetto.config.PerfettoTraceConfigBuilders.JAVA_HEAP_GRAPH_DATA_SOURCE_NAME
import com.google.common.annotations.VisibleForTesting
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.intellij.openapi.diagnostic.Logger
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.InflaterInputStream
import perfetto.protos.PerfettoConfig.TraceConfig

/**
 * Counts the Java heap dumps in a Perfetto trace (raw or bundled by `traceconv bundle` in a POSIX/GNU TAR archive) without loading it in
 * TraceProcessor, by reading the header of each packet and seeking past its payload. Packets compressed with deflate, which Perfetto UI
 * recordings can turn on, are inflated and read the same way, so a compressed heap dump is inflated in full: about half a second per 256 MB
 * of heap dump. Callers that can should scan off the UI thread.
 *
 * A heap dump is identified the way TraceProcessor identifies a row of its `heap_graph` table: by the process it was taken from and the
 * timestamp of its packets. Only a trace whose config records nothing but Java heap dumps counts them: any other trace is a System Trace,
 * even one that took a heap dump, and so is a trace without a config in its first packets, which doesn't say what it records. Both are
 * settled at their first packets, as is a trace compressed with zstd, which isn't supported. A trace cut off in the middle of its heap dump
 * still counts it, as TraceProcessor does, if the cut falls in the bytes that are skipped, which are almost all of a heap dump. A cut in a
 * value that is read, such as the size of a packet, or in a compressed batch makes it a System Trace.
 */
object PerfettoHeapDumpDetector {
  private val LOGGER = Logger.getInstance(PerfettoHeapDumpDetector::class.java)

  /**
   * Counts of the files scanned last, as opening a file checks it several times, and the IDE checks the files of its Recent Files history,
   * 50 by default, when it starts. A single segment makes it keep the 64 files used last; with several, each segment would keep only its
   * share of them.
   */
  private val recentCounts: Cache<FileVersion, Int> = CacheBuilder.newBuilder().concurrencyLevel(1).maximumSize(64).build()

  /** A file as it was when it was scanned, so that a file which changed since is scanned again. */
  private data class FileVersion(val path: String, val length: Long, val lastModified: Long)

  /** Tag of `Trace.packet`, the only field of the root `Trace` message. */
  private const val TRACE_PACKET_TAG = (1 shl 3) or WireFormat.WIRETYPE_LENGTH_DELIMITED

  /** Tag of `TracePacket.timestamp`. */
  private const val TIMESTAMP_TAG = (8 shl 3) or WireFormat.WIRETYPE_VARINT

  /** Tag of `TracePacket.trace_config`. */
  private const val TRACE_CONFIG_TAG = (33 shl 3) or WireFormat.WIRETYPE_LENGTH_DELIMITED

  /** Tag of `TracePacket.compressed_packets`: a batch of packets compressed with zlib, encoded like the trace itself. */
  private const val COMPRESSED_PACKETS_TAG = (50 shl 3) or WireFormat.WIRETYPE_LENGTH_DELIMITED

  /** Tag of `TracePacket.heap_graph`. A heap dump is written as a series of these. */
  private const val HEAP_GRAPH_TAG = (56 shl 3) or WireFormat.WIRETYPE_LENGTH_DELIMITED

  /** Tag of `TracePacket.zstd_compressed_packets`: a batch of packets compressed with zstd, which isn't supported. */
  private const val ZSTD_COMPRESSED_PACKETS_TAG = (133 shl 3) or WireFormat.WIRETYPE_LENGTH_DELIMITED

  /** Tag of `HeapGraph.pid`, the first field ART writes. */
  private const val HEAP_GRAPH_PID_TAG = (1 shl 3) or WireFormat.WIRETYPE_VARINT

  /**
   * Packets, nested ones included, within which a trace has its config if it has one. Perfetto writes it after at most a clock snapshot, 16
   * earlier ones and a synchronization marker.
   */
  private const val MAX_PACKETS_BEFORE_CONFIG = 64

  /** Size above which a compressed batch isn't one Perfetto wrote, as it compresses about 1 MB of packets at a time. */
  private const val MAX_COMPRESSED_BATCH_SIZE = 16 shl 20

  /** Size above which a config isn't one Perfetto wrote, as a config takes a few KB. */
  private const val MAX_TRACE_CONFIG_SIZE = 1 shl 20

  /** Data sources that record Java heap dumps: `android.java_hprof` and, on out of memory errors, `android.java_hprof.oom`. */
  private val JAVA_HEAP_DUMP_DATA_SOURCES = setOf(JAVA_HEAP_GRAPH_DATA_SOURCE_NAME, "$JAVA_HEAP_GRAPH_DATA_SOURCE_NAME.oom")

  /**
   * Data sources a trace that records only Java heap dumps may also have alongside the heap graph: `android.packages_list` (added by
   * Perfetto's `java_heap_dump` script) and `linux.process_stats` (process memory counters).
   */
  private val HEAP_DUMP_METADATA_DATA_SOURCES = setOf("android.packages_list", "linux.process_stats")

  /** Value stored in [recentCounts] when a file is not a Perfetto trace that records only Java heap dumps. */
  private const val NOT_A_HEAP_DUMP_TRACE = -1

  /**
   * Returns true if [file] is a Perfetto trace that records only Java heap dumps and holds at most one — including an empty one from a
   * failed capture, so it routes to the Heap Dump task rather than opening as an empty System Trace.
   */
  @JvmStatic fun isHeapDumpTrace(file: File): Boolean = countHeapDumps(file) in 0..1

  /**
   * Returns the number of Java heap dumps in [file], counting up to 2, or null if it isn't a Perfetto trace that records only Java heap
   * dumps.
   */
  @VisibleForTesting
  internal fun countHeapDumps(file: File): Int? =
    // Callers that ask about the same file at the same time share one scan.
    recentCounts
      .get(FileVersion(file.absolutePath, file.length(), file.lastModified())) {
        try {
          // FileInputStream skips past the end of a file without error, so a cut in bytes that are skipped isn't noticed.
          file.inputStream().use { input ->
            val count =
              if (PerfettoTarArchive.isTarHeader(input.channel)) {
                PerfettoTarArchive.useRegularEntries(input.channel, ::countHeapDumpsInTar)
              } else {
                countHeapDumps(CodedInputStream.newInstance(input))
              }
            count ?: NOT_A_HEAP_DUMP_TRACE
          }
        } catch (e: IOException) {
          LOGGER.info("Unable to read ${file.name} as a Perfetto trace: $e")
          NOT_A_HEAP_DUMP_TRACE
        }
      }
      .takeIf { it != NOT_A_HEAP_DUMP_TRACE }

  /**
   * Counts heap dumps across the regular entries of a TAR archive bundled by `traceconv bundle`. At least one entry must be a
   * heap-dump-only Perfetto trace, and no entry may explicitly disqualify the archive (e.g. a System Trace config, zstd compression, or a
   * corrupt heap-dump trace). Sidecars without a config (`deobfuscation.pb`, `symbols.pb`) are ignored.
   */
  private fun countHeapDumpsInTar(entries: Sequence<InputStream>): Int? {
    val heapDumps = mutableSetOf<Pair<Int, Long>>()
    var hasHeapDumpTrace = false
    for (entry in entries) {
      when (scanTarEntry(entry, heapDumps)) {
        ScanState.DISQUALIFIED -> return null
        ScanState.NO_CONFIG -> {}
        ScanState.HEAP_DUMP_ONLY -> {
          hasHeapDumpTrace = true
          if (heapDumps.size >= 2) return heapDumps.size
        }
      }
    }
    return if (hasHeapDumpTrace) heapDumps.size else null
  }

  private fun scanTarEntry(entry: InputStream, heapDumps: MutableSet<Pair<Int, Long>>): ScanState {
    val scan = Scan(heapDumps)
    val completed =
      try {
        addHeapDumps(CodedInputStream.newInstance(entry), scan, inBatch = false)
      } catch (_: IOException) {
        return if (scan.state == ScanState.HEAP_DUMP_ONLY) ScanState.DISQUALIFIED else ScanState.NO_CONFIG
      }
    return if (scan.state == ScanState.HEAP_DUMP_ONLY && !completed) ScanState.DISQUALIFIED else scan.state
  }

  private fun countHeapDumps(trace: CodedInputStream): Int? {
    val scan = Scan()
    return if (addHeapDumps(trace, scan, inBatch = false) && scan.state == ScanState.HEAP_DUMP_ONLY) scan.heapDumps.size else null
  }

  /** Classification of a single Perfetto packet stream read by [addHeapDumps]. */
  private enum class ScanState {
    /** No `trace_config` seen yet (in a TAR archive, ignored as an auxiliary sidecar such as `deobfuscation.pb` or `symbols.pb`). */
    NO_CONFIG,

    /** Read a `trace_config` that records only Java heap dumps. */
    HEAP_DUMP_ONLY,

    /** Explicitly disqualified (non-heap-dump or oversized config, zstd compression, heap graph before config, or corrupt heap dump). */
    DISQUALIFIED,
  }

  /** What the packets of a trace read so far show. */
  private class Scan(
    /** Heap dumps found, each as the pid of the process it was taken from and the timestamp of its packets. */
    val heapDumps: MutableSet<Pair<Int, Long>> = mutableSetOf(),
  ) {
    /** Packets read before the config, nested ones included. */
    var packetsBeforeConfig = 0

    /** Current classification of the stream being scanned. */
    var state = ScanState.NO_CONFIG
  }

  /**
   * Adds the heap dumps in the packets of [trace], a whole trace or the content of a compressed batch if [inBatch], to [scan], until it
   * holds 2. Returns false if the trace doesn't record only Java heap dumps: it isn't a Perfetto trace, its config records anything else,
   * more than [MAX_PACKETS_BEFORE_CONFIG] packets precede a config, or it is compressed with zstd. Callers must still check [Scan.state]
   * to reject streams that end before any config is seen.
   */
  private fun addHeapDumps(trace: CodedInputStream, scan: Scan, inBatch: Boolean): Boolean {
    while (scan.heapDumps.size < 2) {
      when (trace.readTag()) {
        0 -> break
        TRACE_PACKET_TAG -> {}
        else -> return false
      }
      if (scan.state == ScanState.NO_CONFIG && ++scan.packetsBeforeConfig > MAX_PACKETS_BEFORE_CONFIG) return false
      // The size limit of CodedInputStream then applies to each packet rather than to the whole trace, which can be larger than 2 GB.
      trace.resetSizeCounter()
      val packetLimit = trace.pushLimit(trace.readRawVarint32())
      var timestamp = 0L
      var pid: Int? = null
      while (true) {
        when (val tag = trace.readTag()) {
          0 -> break
          TIMESTAMP_TAG -> timestamp = trace.readUInt64()
          HEAP_GRAPH_TAG -> {
            // Perfetto writes the config before any data, so a heap dump that comes first is from a trace without a config.
            if (scan.state != ScanState.HEAP_DUMP_ONLY) {
              scan.state = ScanState.DISQUALIFIED
              return false
            }
            pid = readPid(trace)
          }
          TRACE_CONFIG_TAG -> {
            // Perfetto doesn't write large configs, so such a config isn't from a trace it wrote, and isn't read.
            val size = trace.readRawVarint32()
            if (size !in 0..MAX_TRACE_CONFIG_SIZE || !recordsOnlyHeapDumps(TraceConfig.parseFrom(trace.readRawBytes(size)))) {
              scan.state = ScanState.DISQUALIFIED
              return false
            }
            scan.state = ScanState.HEAP_DUMP_ONLY
          }
          COMPRESSED_PACKETS_TAG -> {
            // Perfetto neither nests batches nor makes them large, so such a batch isn't from a trace it wrote.
            val size = trace.readRawVarint32()
            if (inBatch || size !in 0..MAX_COMPRESSED_BATCH_SIZE) return false
            // Released versions of Perfetto also compress the config, so the first batch may be the one that settles a System Trace.
            InflaterInputStream(trace.readRawBytes(size).inputStream()).use {
              if (!addHeapDumps(CodedInputStream.newInstance(it), scan, inBatch = true)) return false
            }
          }
          ZSTD_COMPRESSED_PACKETS_TAG -> {
            scan.state = ScanState.DISQUALIFIED
            return false
          }
          else -> trace.skipField(tag)
        }
      }
      trace.popLimit(packetLimit)
      pid?.let { scan.heapDumps.add(it to timestamp) }
    }
    return true
  }

  /** Returns true if [config] records Java heap dumps and nothing else, so that a System Trace which also took a heap dump stays one. */
  private fun recordsOnlyHeapDumps(config: TraceConfig): Boolean {
    val (heapDumpDataSources, otherDataSources) =
      config.dataSourcesList.map { it.config.name }.partition { it in JAVA_HEAP_DUMP_DATA_SOURCES }
    return heapDumpDataSources.isNotEmpty() && otherDataSources.all { it in HEAP_DUMP_METADATA_DATA_SOURCES }
  }

  /** Reads `HeapGraph.pid` and moves past the rest of the `HeapGraph`, its objects. */
  private fun readPid(trace: CodedInputStream): Int {
    val limit = trace.pushLimit(trace.readRawVarint32())
    var pid = 0
    while (true) {
      val tag = trace.readTag()
      if (tag == 0) break
      if (tag == HEAP_GRAPH_PID_TAG) {
        pid = trace.readInt32()
        break
      }
      trace.skipField(tag)
    }
    trace.skipRawBytes(trace.bytesUntilLimit)
    trace.popLimit(limit)
    return pid
  }
}
