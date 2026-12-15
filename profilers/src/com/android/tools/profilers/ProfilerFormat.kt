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
package com.android.tools.profilers

import com.android.tools.profilers.cpu.CpuCaptureParserUtil
import com.android.tools.profilers.cpu.config.ProfilingConfiguration.TraceType
import com.android.tools.profilers.perfetto.PerfettoHeapDumpDetector
import com.android.tools.profilers.tasks.ProfilerTaskType
import java.io.File

/**
 * Extensions of a Perfetto trace, which is a System Trace unless it records only Java heap dumps and holds at most one, see
 * [ProfilerFormat.PerfettoHeapDump].
 */
@JvmField val PERFETTO_EXTENSIONS = listOf("pftrace", "perfetto-trace", "perfetto")

/**
 * What [ProfilerFormat.matches] may need to know about a capture file beyond its extension. Each property reads the file only when a format
 * asks for it, and at most once.
 */
class ProfilerFileInfo(traceType: () -> TraceType?, isHeapDumpTrace: () -> Boolean) {
  /** The type of trace the file holds, from its header. */
  val traceType: TraceType? by lazy(traceType)

  /** Whether the file is a Perfetto trace that records only Java heap dumps and holds at most one. */
  val isHeapDumpTrace: Boolean by lazy(isHeapDumpTrace)

  companion object {
    /** Returns the info of [file], read lazily through [CpuCaptureParserUtil] and [PerfettoHeapDumpDetector]. */
    @JvmStatic
    fun of(file: File) =
      ProfilerFileInfo(
        { CpuCaptureParserUtil.getFileTraceType(file, TraceType.UNSPECIFIED) },
        { PerfettoHeapDumpDetector.isHeapDumpTrace(file) },
      )
  }
}

sealed interface ProfilerFormat {
  val extensions: List<String>
  val taskType: ProfilerTaskType?

  fun matches(extension: String?, info: ProfilerFileInfo): Boolean

  /** An ART heap dump in the HPROF format. */
  object Hprof : ProfilerFormat {
    /** Extension of an ART heap dump, and the format assumed when a capture's own format is unknown. */
    const val DEFAULT_EXTENSION = "hprof"

    override val extensions = listOf(DEFAULT_EXTENSION, "prof")
    override val taskType = ProfilerTaskType.HEAP_DUMP

    override fun matches(extension: String?, info: ProfilerFileInfo) = extension?.lowercase() in extensions
  }

  /**
   * A Java heap dump in a Perfetto trace, which opens in the Heap Dump task: a legacy `.perfetto-java-heap-dump` file by its extension
   * alone, and a file with a Perfetto extension (including the default `.perfetto`) when it records only Java heap dumps and holds at most
   * one. A System Trace that also took a heap dump stays a System Trace.
   */
  object PerfettoHeapDump : ProfilerFormat {
    /** Extension a Perfetto heap dump is saved and exported with by default. */
    const val DEFAULT_EXTENSION = "perfetto"

    /** Legacy extension previously used for saved Perfetto heap dumps, still recognized by extension alone. */
    const val LEGACY_EXTENSION = "perfetto-java-heap-dump"

    override val extensions = PERFETTO_EXTENSIONS + LEGACY_EXTENSION
    override val taskType = ProfilerTaskType.HEAP_DUMP

    override fun matches(extension: String?, info: ProfilerFileInfo) =
      when (extension?.lowercase()) {
        LEGACY_EXTENSION -> true
        in PERFETTO_EXTENSIONS -> info.isHeapDumpTrace
        else -> false
      }
  }

  object NativeAllocations : ProfilerFormat {
    override val extensions = listOf("heapprofd")
    override val taskType = ProfilerTaskType.NATIVE_ALLOCATIONS

    override fun matches(extension: String?, info: ProfilerFileInfo) = extension?.lowercase() in extensions
  }

  object JavaKotlinLegacyAllocations : ProfilerFormat {
    override val extensions = listOf("alloc")
    override val taskType = ProfilerTaskType.JAVA_KOTLIN_ALLOCATIONS

    override fun matches(extension: String?, info: ProfilerFileInfo) = extension?.lowercase() in extensions
  }

  object ArtTrace : ProfilerFormat {
    override val extensions = listOf("trace")
    override val taskType = ProfilerTaskType.JAVA_KOTLIN_METHOD_RECORDING

    override fun matches(extension: String?, info: ProfilerFileInfo) =
      extension?.lowercase() in extensions && info.traceType == TraceType.ART
  }

  object SimplePerfTrace : ProfilerFormat {
    override val extensions = listOf("trace")
    override val taskType = ProfilerTaskType.CALLSTACK_SAMPLE

    override fun matches(extension: String?, info: ProfilerFileInfo) =
      extension?.lowercase() in extensions && info.traceType == TraceType.SIMPLEPERF
  }

  object PerfettoTrace : ProfilerFormat {
    override val extensions = listOf("trace") + PERFETTO_EXTENSIONS
    override val taskType = ProfilerTaskType.SYSTEM_TRACE

    override fun matches(extension: String?, info: ProfilerFileInfo): Boolean {
      val ext = extension?.lowercase()
      if (ext in PERFETTO_EXTENSIONS) {
        return !info.isHeapDumpTrace
      }
      return ext in extensions && (info.traceType == TraceType.PERFETTO || info.traceType == TraceType.ATRACE)
    }
  }

  companion object {
    private val ALL_FORMATS =
      listOf(Hprof, PerfettoHeapDump, NativeAllocations, JavaKotlinLegacyAllocations, ArtTrace, SimplePerfTrace, PerfettoTrace)

    fun find(extension: String?, info: ProfilerFileInfo): ProfilerFormat? {
      return ALL_FORMATS.firstOrNull { it.matches(extension, info) }
    }

    fun isMemoryFormat(format: ProfilerFormat?): Boolean =
      when (format) {
        Hprof,
        PerfettoHeapDump,
        NativeAllocations,
        JavaKotlinLegacyAllocations -> true
        ArtTrace,
        SimplePerfTrace,
        PerfettoTrace,
        null -> false
      }

    /**
     * Returns the heap dump extension that [extension] names, in lower case, or [default] if it names none. Only the extension is checked,
     * so `perfetto` counts: callers must already know that the capture is a heap dump, and recover its format from a string that may not
     * name one, such as the name of an imported recording or the extension of a live capture's file, which is a generic `.tmp`.
     */
    @JvmStatic
    @JvmOverloads
    fun heapDumpExtensionOrDefault(extension: String?, default: String = Hprof.DEFAULT_EXTENSION): String =
      (Hprof.extensions + PerfettoHeapDump.extensions).firstOrNull { it.equals(extension, ignoreCase = true) } ?: default
  }
}
