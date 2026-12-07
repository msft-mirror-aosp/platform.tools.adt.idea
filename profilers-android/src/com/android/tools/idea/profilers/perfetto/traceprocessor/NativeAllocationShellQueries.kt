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
package com.android.tools.idea.profilers.perfetto.traceprocessor

import com.android.tools.profiler.perfetto.proto.Memory.Allocation
import com.android.tools.profiler.perfetto.proto.Memory.NativeAllocationContext
import com.android.tools.profiler.perfetto.proto.Memory.StackFrame
import com.android.tools.profiler.perfetto.proto.Memory.StackPointer
import com.android.tools.sherlock.common.system.perfetto.query.QueryEngine
import java.util.Base64

/**
 * Pure SQL statements and row-to-proto mappers for Native Allocations executed against Perfetto's stock `trace_processor_shell`.
 *
 * Uses Perfetto's built-in `demangle()` SQL function for C++ symbol names and Base64-encodes UTF-8 strings for [HeapProfdConverter].
 */
internal object NativeAllocationShellQueries {
  // HeapProfdConverter treats -1L as a root or missing reference ID.
  private const val MISSING_ID = -1L

  private enum class CallsiteCol(val sql: String) {
    ID("id"),
    PARENT_ID("parent_id"),
    FRAME_ID("frame_id"),
  }

  val CALLSITE_SQL = "SELECT ${CallsiteCol.entries.joinToString(", ") { it.sql }} FROM stack_profile_callsite"

  /** Maps `stack_profile_callsite` rows into [NativeAllocationContext.Builder] stack pointers. */
  fun addCallsites(builder: NativeAllocationContext.Builder, result: QueryEngine.Result) {
    for (row in 0 until result.numRows) {
      val id = result.getLong(row, CallsiteCol.ID, MISSING_ID)
      val parentId = result.getLong(row, CallsiteCol.PARENT_ID, MISSING_ID)
      val frameId = result.getLong(row, CallsiteCol.FRAME_ID, MISSING_ID)
      builder.putPointers(id, StackPointer.newBuilder().setParentId(parentId).setFrameId(frameId).build())
    }
  }

  private enum class FrameCol(val sql: String) {
    ID("spf.id"),
    NAME(
      """
      CASE
        WHEN spf.deobfuscated_name IS NOT NULL THEN spf.deobfuscated_name
        WHEN sps.name IS NOT NULL THEN COALESCE(demangle(sps.name), sps.name)
        ELSE COALESCE(demangle(spf.name), spf.name)
      END
      """
        .trimIndent()
    ),
    MODULE("spm.name"),
    SOURCE_FILE("sps.source_file"),
    LINE_NUMBER("sps.line_number"),
  }

  // Rows sharing a symbol_set_id represent inlined frames ordered innermost-to-outermost by sps.id.
  val FRAMES_SQL =
    listOf(
        FrameCol.entries.joinToString(prefix = "SELECT\n  ", separator = ",\n  ") { it.sql.replace("\n", "\n  ") },
        """
        FROM stack_profile_frame spf
        JOIN stack_profile_mapping spm ON spf.mapping = spm.id
        LEFT JOIN stack_profile_symbol sps ON sps.symbol_set_id = spf.symbol_set_id
        ORDER BY sps.id ASC
        """
          .trimIndent(),
      )
      .joinToString("\n")

  /** Maps joined frame/mapping/symbol rows (with Base64-encoded UTF-8 strings) into [NativeAllocationContext.Builder]. */
  fun addFrames(builder: NativeAllocationContext.Builder, result: QueryEngine.Result) {
    val encoder = Base64.getEncoder()
    fun encode(row: Int, col: FrameCol): String? =
      if (result.isNull(row, col)) null else encoder.encodeToString(result.getString(row, col).toByteArray(Charsets.UTF_8))

    for (row in 0 until result.numRows) {
      val frame =
        StackFrame.newBuilder()
          .setId(result.getLong(row, FrameCol.ID))
          .setLineNumber(result.getLong(row, FrameCol.LINE_NUMBER).toInt())
      encode(row, FrameCol.NAME)?.let(frame::setName)
      encode(row, FrameCol.MODULE)?.let(frame::setModule)
      encode(row, FrameCol.SOURCE_FILE)?.let(frame::setSourceFile)
      builder.addFrames(frame)
    }
  }

  private enum class AllocationCol(val sql: String) {
    TS("ts"),
    COUNT("count"),
    SIZE("size"),
    CALLSITE_ID("callsite_id"),
  }

  // Captures using the "all_heaps" config contain allocations from Art, which are excluded (b/183123125).
  val ALLOCATIONS_SQL =
    "SELECT ${AllocationCol.entries.joinToString(", ") { it.sql }} FROM heap_profile_allocation WHERE heap_name != 'com.android.art'"

  /** Maps `heap_profile_allocation` rows into [NativeAllocationContext.Builder] allocation entries. */
  fun addAllocations(builder: NativeAllocationContext.Builder, result: QueryEngine.Result) {
    for (row in 0 until result.numRows) {
      builder.addAllocations(
        Allocation.newBuilder()
          .setTimestamp(result.getLong(row, AllocationCol.TS))
          .setCount(result.getLong(row, AllocationCol.COUNT))
          .setSize(result.getLong(row, AllocationCol.SIZE))
          .setStackId(result.getLong(row, AllocationCol.CALLSITE_ID, MISSING_ID))
      )
    }
  }
}
