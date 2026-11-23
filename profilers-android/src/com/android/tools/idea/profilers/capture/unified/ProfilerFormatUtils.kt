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
package com.android.tools.idea.profilers.capture.unified

import com.android.tools.profilers.ProfilerFileInfo
import com.android.tools.profilers.cpu.CpuCaptureParserUtil
import com.android.tools.profilers.cpu.config.ProfilingConfiguration.TraceType
import com.android.tools.profilers.perfetto.PerfettoHeapDumpDetector
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import java.io.File

private val TRACE_TYPE_KEY = Key.create<TraceType>("profilers.unified.trace.type")

/**
 * Returns what a [com.android.tools.profilers.ProfilerFormat] may need to know about [file] beyond its extension. The file is read only
 * when a format asks for it.
 */
fun getLazyFileInfo(file: VirtualFile): ProfilerFileInfo =
  ProfilerFileInfo({ getTraceType(file) }, { toLocalFile(file)?.let(PerfettoHeapDumpDetector::isSingleHeapDumpTrace) ?: false })

private fun getTraceType(file: VirtualFile): TraceType {
  file.getUserData(TRACE_TYPE_KEY)?.let {
    return it
  }

  val traceType = toLocalFile(file)?.let { CpuCaptureParserUtil.getFileTraceType(it, TraceType.UNSPECIFIED) } ?: TraceType.UNSPECIFIED

  file.putUserData(TRACE_TYPE_KEY, traceType)
  return traceType
}

private fun toLocalFile(file: VirtualFile): File? =
  try {
    file.toNioPath().toFile()
  } catch (e: Exception) {
    // VirtualFile might not be on local disk (e.g. inside a JAR), in which case neither the legacy parser nor the heap dump detector can
    // read it.
    null
  }
