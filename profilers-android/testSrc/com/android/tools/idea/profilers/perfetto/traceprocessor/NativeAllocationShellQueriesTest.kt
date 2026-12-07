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

import com.android.tools.profiler.perfetto.proto.Memory.NativeAllocationContext
import com.google.common.truth.Truth.assertThat
import java.util.Base64
import org.junit.Test

class NativeAllocationShellQueriesTest {

  private fun decodeBase64(encoded: String): String = Base64.getDecoder().decode(encoded).toString(Charsets.UTF_8)

  @Test
  fun `SQL queries enforce name precedence, inlined frame ordering, and ART heap exclusion`() {
    val framesSql = NativeAllocationShellQueries.FRAMES_SQL
    assertThat(NativeAllocationShellQueries.CALLSITE_SQL).isEqualTo("SELECT id, parent_id, frame_id FROM stack_profile_callsite")
    val deobfIdx = framesSql.indexOf("WHEN spf.deobfuscated_name IS NOT NULL THEN spf.deobfuscated_name")
    val symIdx = framesSql.indexOf("WHEN sps.name IS NOT NULL THEN COALESCE(demangle(sps.name), sps.name)")
    val demangleIdx = framesSql.indexOf("ELSE COALESCE(demangle(spf.name), spf.name)")
    assertThat(deobfIdx).isAtLeast(0)
    assertThat(symIdx).isGreaterThan(deobfIdx)
    assertThat(demangleIdx).isGreaterThan(symIdx)
    assertThat(framesSql).contains("LEFT JOIN stack_profile_symbol sps ON sps.symbol_set_id = spf.symbol_set_id")
    assertThat(framesSql).contains("ORDER BY sps.id ASC")
    assertThat(NativeAllocationShellQueries.ALLOCATIONS_SQL).contains("WHERE heap_name != 'com.android.art'")
  }

  @Test
  fun `incremental mappers apply null sentinels and Base64-encode non-null UTF-8 strings`() {
    val callsites =
      TableQueryResult(
        columnNames = listOf("id", "parent_id", "frame_id"),
        rows = listOf(listOf(10L, null, 1L), listOf(null, 10L, null)),
      )
    val frames =
      TableQueryResult(
        columnNames = listOf("id", "name", "module", "source_file", "line_number"),
        rows =
          listOf(
            listOf(1L, "foo::bar_λ(int)", "/lib/libapp.so", "src/foo.cc", 42L),
            // Duplicate frame ID (inlined frame) preserving SQL row order.
            listOf(1L, "outer::fn()", "/lib/libapp.so", "src/outer.cc", 84L),
            // Null strings stay empty (not Base64-encoded); null line_number -> 0.
            listOf(2L, null, null, null, null),
          ),
      )
    val allocations =
      TableQueryResult(
        columnNames = listOf("ts", "count", "size", "callsite_id"),
        rows = listOf(listOf(1000L, 3L, 256L, 10L), listOf(null, null, null, null)),
      )

    val builder = NativeAllocationContext.newBuilder()
    NativeAllocationShellQueries.addCallsites(builder, callsites)
    NativeAllocationShellQueries.addFrames(builder, frames)
    NativeAllocationShellQueries.addAllocations(builder, allocations)
    val context = builder.build()

    assertThat(context.pointersCount).isEqualTo(2)
    assertThat(context.pointersMap[10L]!!.parentId).isEqualTo(-1L)
    assertThat(context.pointersMap[10L]!!.frameId).isEqualTo(1L)
    assertThat(context.pointersMap[-1L]!!.parentId).isEqualTo(10L)
    assertThat(context.pointersMap[-1L]!!.frameId).isEqualTo(-1L)

    assertThat(context.framesList).hasSize(3)
    assertThat(decodeBase64(context.getFrames(0).name)).isEqualTo("foo::bar_λ(int)")
    assertThat(decodeBase64(context.getFrames(0).module)).isEqualTo("/lib/libapp.so")
    assertThat(decodeBase64(context.getFrames(0).sourceFile)).isEqualTo("src/foo.cc")
    assertThat(context.getFrames(0).lineNumber).isEqualTo(42)

    assertThat(context.getFrames(1).id).isEqualTo(1L)
    assertThat(decodeBase64(context.getFrames(1).name)).isEqualTo("outer::fn()")
    assertThat(context.getFrames(1).lineNumber).isEqualTo(84)

    assertThat(context.getFrames(2).name).isEmpty()
    assertThat(context.getFrames(2).module).isEmpty()
    assertThat(context.getFrames(2).sourceFile).isEmpty()
    assertThat(context.getFrames(2).lineNumber).isEqualTo(0)

    assertThat(context.allocationsList).hasSize(2)
    assertThat(context.getAllocations(0).timestamp).isEqualTo(1000L)
    assertThat(context.getAllocations(0).count).isEqualTo(3L)
    assertThat(context.getAllocations(0).size).isEqualTo(256L)
    assertThat(context.getAllocations(0).stackId).isEqualTo(10L)
    assertThat(context.getAllocations(1).timestamp).isEqualTo(0L)
    assertThat(context.getAllocations(1).count).isEqualTo(0L)
    assertThat(context.getAllocations(1).size).isEqualTo(0L)
    assertThat(context.getAllocations(1).stackId).isEqualTo(-1L)
  }
}
