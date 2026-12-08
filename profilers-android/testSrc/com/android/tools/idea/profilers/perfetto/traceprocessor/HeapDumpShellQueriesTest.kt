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

import com.android.tools.profiler.perfetto.proto.TraceProcessor.QueryParameters.HeapDumpInstancesParameters
import com.android.tools.profiler.perfetto.proto.TraceProcessor.QueryParameters.SortAttribute
import com.google.common.truth.Truth.assertThat
import java.util.Base64
import org.junit.Assert.assertThrows
import org.junit.Test

class HeapDumpShellQueriesTest {

  private fun classOverviewRow(
    classId: Long,
    className: String? = "java.lang.Object",
    instanceCount: Long = 1L,
    shallowSize: Long = 16L,
    nativeSize: Long = 0L,
    superClassId: Long? = null,
    retainedSize: Long? = null,
    heapName: String? = null,
    retainedNativeSize: Long? = null,
  ): List<Any?> =
    listOf(classId, className, instanceCount, shallowSize, nativeSize, superClassId, retainedSize, heapName, retainedNativeSize)

  private fun instanceRow(
    id: Long,
    typeId: Long = 10L,
    selfSize: Long = 16L,
    nativeSize: Long? = 0L,
    dominatedSize: Long? = 0L,
    dominatedNativeSize: Long? = 0L,
    reachable: Long = 1L,
    rootDistance: Long? = null,
    dominatorDepth: Long? = null,
    heapType: String? = "app",
    valueString: String? = null,
    arrayLength: Long? = null,
    fieldSetId: Long? = null,
    hasReferences: Long? = 0L,
  ): List<Any?> =
    listOf(
      id,
      typeId,
      selfSize,
      nativeSize,
      dominatedSize,
      dominatedNativeSize,
      reachable,
      rootDistance,
      dominatorDepth,
      heapType,
      valueString,
      arrayLength,
      fieldSetId,
      hasReferences,
    )

  @Test
  fun `escapeSqlString doubles single quotes and strips null bytes`() {
    assertThat(HeapDumpShellQueries.escapeSqlString("android.graphics.Bitmap")).isEqualTo("android.graphics.Bitmap")
    assertThat(HeapDumpShellQueries.escapeSqlString("foo'bar")).isEqualTo("foo''bar")
    assertThat(HeapDumpShellQueries.escapeSqlString("'start'")).isEqualTo("''start''")
    assertThat(HeapDumpShellQueries.escapeSqlString("foo\u0000'bar\u0000")).isEqualTo("foo''bar")
  }

  @Test
  fun `buildClassOverviewSql uses public Perfetto modules and aliases output columns`() {
    val sql = HeapDumpShellQueries.buildClassOverviewSql()
    assertThat(sql).contains("INCLUDE PERFETTO MODULE android.memory.heap_graph.dominator_tree;")
    assertThat(sql).contains("INCLUDE PERFETTO MODULE graphs.partition;")
    assertThat(sql).contains("tree_structural_partition_by_group!")
    assertThat(sql).doesNotContain("_heap_object_marked_for_dominated_stats")
    assertThat(sql).contains("c.id AS class_id")
    assertThat(sql).contains("COALESCE(c.deobfuscated_name, c.name) AS class_name")
    assertThat(sql).contains("IFNULL(s.heap_name, 'default') AS heap_name")
  }

  @Test
  fun `buildInstancesSql covers all sort attributes and pagination`() {
    val sortExpectations =
      mapOf(
        SortAttribute.SORT_SHALLOW_SIZE to "ORDER BY o.self_size ASC, o.id ASC",
        SortAttribute.SORT_NATIVE_SIZE to "ORDER BY o.native_size ASC, o.id ASC",
        SortAttribute.SORT_DEPTH to
          "ORDER BY IIF(o.reachable, CASE WHEN o.root_distance >= 0 THEN o.root_distance " +
            "ELSE COALESCE(dt.depth, 1000000) END, 2147483647) ASC, o.id ASC",
        SortAttribute.SORT_LABEL to "ORDER BY d.value_string ASC, o.id ASC",
        SortAttribute.SORT_RETAINED_SIZE to "ORDER BY IFNULL(dt.dominated_size_bytes, 0) ASC, o.id ASC",
        SortAttribute.SORT_RETAINED_NATIVE_SIZE to "ORDER BY IFNULL(dt.dominated_native_size_bytes, 0) ASC, o.id ASC",
        HeapDumpInstancesParameters.getDefaultInstance().sortAttribute to "ORDER BY IFNULL(dt.dominated_size_bytes, 0) ASC, o.id ASC",
      )
    for ((attr, expectedOrder) in sortExpectations) {
      val sql = HeapDumpShellQueries.buildInstancesSql(HeapDumpInstancesParameters.newBuilder().setSortAttribute(attr).build())
      assertThat(sql).contains("INCLUDE PERFETTO MODULE android.memory.heap_graph.dominator_tree;")
      assertThat(sql).contains(expectedOrder)
      assertThat(sql).doesNotContain("LIMIT ")
    }

    // Offset without limit produces LIMIT -1 OFFSET N.
    val offsetOnlySql =
      HeapDumpShellQueries.buildInstancesSql(
        HeapDumpInstancesParameters.newBuilder().setOffset(25).setSortDescending(true).build()
      )
    assertThat(offsetOnlySql).contains("ORDER BY IFNULL(dt.dominated_size_bytes, 0) DESC, o.id ASC LIMIT -1 OFFSET 25")
  }

  @Test
  fun `buildInstancesSql covers heap filters, instance ID precedence, and escaped class join`() {
    val heapExpectations =
      mapOf(
        "default" to "WHERE o.heap_type IS NULL OR o.heap_type IN ('', 'default', 'HEAP_TYPE_DEFAULT')",
        "app" to "WHERE o.heap_type IN ('app', 'HEAP_TYPE_APP')",
        "image" to "WHERE o.heap_type IN ('image', 'HEAP_TYPE_IMAGE', 'HEAP_TYPE_BOOT_IMAGE')",
        "zygote" to "WHERE o.heap_type IN ('zygote', 'HEAP_TYPE_ZYGOTE')",
        "custom'heap\u0000" to "WHERE o.heap_type = 'custom''heap'",
      )
    for ((heap, expectedWhere) in heapExpectations) {
      val sql = HeapDumpShellQueries.buildInstancesSql(HeapDumpInstancesParameters.newBuilder().setHeapName(heap).build())
      assertThat(sql).contains(expectedWhere)
    }

    // instance_ids takes precedence over heap_name; class_names adds escaped JOIN.
    val combinedSql =
      HeapDumpShellQueries.buildInstancesSql(
        HeapDumpInstancesParameters.newBuilder()
          .addAllInstanceIds(listOf(10L, 20L))
          .setHeapName("app")
          .addClassNames("pkg.Foo'Bar")
          .setLimit(5)
          .setOffset(2)
          .build()
      )
    assertThat(combinedSql).contains("WHERE o.id IN (10,20)")
    assertThat(combinedSql).doesNotContain("HEAP_TYPE_APP")
    val expectedClassJoin =
      "JOIN (SELECT id FROM heap_graph_class WHERE name IN ('pkg.Foo''Bar') " +
        "OR deobfuscated_name IN ('pkg.Foo''Bar')) c ON o.type_id = c.id"
    assertThat(combinedSql).contains(expectedClassJoin)
    assertThat(combinedSql).contains("LIMIT 5 OFFSET 2")
  }

  @Test
  fun `buildReferencesSql emits forward, reverse, and UNION ALL with array_index expression`() {
    val forward = HeapDumpShellQueries.buildReferencesSql(listOf(1L, 2L), fetchForward = true, fetchReverse = false)
    assertThat(forward).contains("WHERE r.owner_id IN (1,2)")
    assertThat(forward).doesNotContain("UNION ALL")
    assertThat(forward)
      .contains("IIF(r.field_name IS NULL OR r.field_name = '', r.id - r.reference_set_id, -1) AS array_index")

    val reverse = HeapDumpShellQueries.buildReferencesSql(listOf(3L), fetchForward = false, fetchReverse = true)
    assertThat(reverse).contains("WHERE r.owned_id IN (3)")
    assertThat(reverse).doesNotContain("NOT IN")
    assertThat(reverse).doesNotContain("UNION ALL")

    val both = HeapDumpShellQueries.buildReferencesSql(listOf(1L), fetchForward = true, fetchReverse = true)
    assertThat(both).contains("WHERE r.owner_id IN (1)")
    assertThat(both).contains(" UNION ALL ")
    assertThat(both).contains("WHERE r.owned_id IN (1) AND (r.owner_id IS NULL OR r.owner_id NOT IN (1))")

    assertThrows(IllegalArgumentException::class.java) {
      HeapDumpShellQueries.buildReferencesSql(listOf(1L), fetchForward = false, fetchReverse = false)
    }
  }

  @Test
  fun `mapHeapDumpResult maps class and heap overviews and applies null defaults`() {
    val classResult =
      TableQueryResult(
        columnNames = List(9) { "c$it" },
        rows =
          listOf(
            classOverviewRow(
              classId = 1L,
              className = "com.example.Deobf",
              instanceCount = 3L,
              shallowSize = 100L,
              nativeSize = 50L,
              superClassId = 2L,
              retainedSize = 300L,
              heapName = "app",
              retainedNativeSize = 150L,
            ),
            classOverviewRow(classId = 2L, className = null),
          ),
      )
    val heapResult = TableQueryResult(columnNames = listOf("h", "rn", "r"), rows = listOf(listOf(null, null, 4096L)))

    val proto = HeapDumpShellQueries.mapHeapDumpResult(classResult, heapResult)
    assertThat(proto.classOverviewList).hasSize(2)
    with(proto.getClassOverview(0)) {
      assertThat(classId).isEqualTo(1L)
      assertThat(className).isEqualTo("com.example.Deobf")
      assertThat(superClassId).isEqualTo(2L)
      assertThat(heapName).isEqualTo("app")
      assertThat(retainedNativeSize).isEqualTo(150L)
    }
    with(proto.getClassOverview(1)) {
      assertThat(className).isEmpty()
      assertThat(superClassId).isEqualTo(-1L)
      assertThat(retainedSize).isEqualTo(0L)
      assertThat(heapName).isEqualTo("default")
      assertThat(retainedNativeSize).isEqualTo(0L)
    }
    assertThat(proto.heapOverviewList).hasSize(1)
    assertThat(proto.getHeapOverview(0).heapName).isEqualTo("default")
    assertThat(proto.getHeapOverview(0).retainedNativeSize).isEqualTo(0L)
    assertThat(proto.getHeapOverview(0).retainedSize).isEqualTo(4096L)
  }

  @Test
  fun `mapInstancesResult resolves depth fallback chain and optional string and array fields`() {
    val result =
      TableQueryResult(
        columnNames = List(14) { "c$it" },
        rows =
          listOf(
            // unreachable -> Int.MAX_VALUE
            instanceRow(
              id = 1L,
              nativeSize = null,
              dominatedSize = null,
              dominatedNativeSize = null,
              reachable = 0L,
              rootDistance = 3L,
              dominatorDepth = 2L,
              heapType = null,
              valueString = "hello",
            ),
            // reachable with root_distance -> root_distance (beats dt.depth)
            instanceRow(
              id = 2L,
              selfSize = 24L,
              nativeSize = 8L,
              dominatedSize = 100L,
              dominatedNativeSize = 40L,
              rootDistance = 4L,
              dominatorDepth = 2L,
              arrayLength = 12L,
              fieldSetId = 99L,
              hasReferences = 1L,
            ),
            // reachable with null root_distance -> dt.depth
            instanceRow(id = 3L, selfSize = 32L, dominatedSize = 32L, dominatorDepth = 7L, heapType = "image", hasReferences = null),
            // reachable with Perfetto's -1 sentinel root_distance -> dt.depth
            instanceRow(id = 4L, selfSize = 36L, dominatedSize = 36L, rootDistance = -1L, dominatorDepth = 9L, heapType = "image"),
            // reachable with -1 sentinel root_distance and null dt.depth -> 1_000_000
            instanceRow(id = 5L, selfSize = 40L, dominatedSize = 40L, rootDistance = -1L, heapType = "zygote"),
            // reachable with both null -> 1_000_000
            instanceRow(id = 6L, selfSize = 44L, dominatedSize = 44L, heapType = "zygote"),
          ),
      )

    val mapped = HeapDumpShellQueries.mapInstancesResult(result)
    assertThat(mapped.instanceList.map { it.depth }).containsExactly(2147483647L, 4L, 7L, 9L, 1000000L, 1000000L).inOrder()

    assertThat(mapped.getInstance(0).heapName).isEqualTo("default")
    assertThat(mapped.getInstance(0).stringValue.toStringUtf8()).isEqualTo("hello")
    assertThat(mapped.getInstance(0).arrayLength).isEqualTo(0L)
    assertThat(mapped.getInstance(0).hasPrimitiveFields).isFalse()
    assertThat(mapped.getInstance(0).hasReferences).isFalse()

    assertThat(mapped.getInstance(1).stringValue.isEmpty).isTrue()
    assertThat(mapped.getInstance(1).arrayLength).isEqualTo(12L)
    assertThat(mapped.getInstance(1).hasPrimitiveFields).isTrue()
    assertThat(mapped.getInstance(1).hasReferences).isTrue()
  }

  @Test
  fun `mapPrimitiveFieldsResult formats fixed-point doubles and decodes base64 array chunks`() {
    // SQLite converts NaN to SQL NULL (mapped to "0"), so NaN never arrives as Double from SQL.
    val scalarResult =
      TableQueryResult(
        columnNames = listOf("id", "name", "type", "val"),
        rows =
          listOf(
            listOf(1L, "mWidth", "int", 800L),
            listOf(1L, "mScale", "float", 1.5),
            listOf(1L, "mHalfEven", "float", 18.8515625),
            listOf(1L, "mNegZero", "double", -0.0),
            listOf(1L, "mTinyNeg", "double", -1e-9),
            listOf(1L, "mMaxDouble", "double", Double.MAX_VALUE),
            listOf(1L, "mPosInf", "double", Double.POSITIVE_INFINITY),
            listOf(1L, "mNegInf", "double", Double.NEGATIVE_INFINITY),
            listOf(1L, "mNull", null, null),
          ),
      )
    val rawBinary = byteArrayOf(0x00, 0x01, 0x7F, 0x80.toByte(), 0xFE.toByte(), 0xFF.toByte())
    val chunk1 =
      TableQueryResult(
        columnNames = listOf("id", "type", "b64"),
        rows = listOf(listOf(2L, "byte", Base64.getEncoder().encodeToString(rawBinary))),
      )
    val chunk2 =
      TableQueryResult(
        columnNames = listOf("id", "type", "b64"),
        rows = listOf(listOf(3L, "byte", "")),
      )

    val proto = HeapDumpShellQueries.mapPrimitiveFieldsResult(scalarResult, sequenceOf(chunk1, chunk2))
    assertThat(proto.instancesList).hasSize(3)

    val scalarFields = proto.getInstances(0).fieldList.associate { it.name to it.value }
    assertThat(scalarFields.filterKeys { it != "mMaxDouble" })
      .containsExactlyEntriesIn(
        mapOf(
          "mWidth" to "800",
          "mScale" to "1.500000",
          "mHalfEven" to "18.851562",
          "mNegZero" to "-0.000000",
          "mTinyNeg" to "-0.000000",
          "mPosInf" to "inf",
          "mNegInf" to "-inf",
          "mNull" to "0",
        )
      )
    // Verify exact IEEE 754 expansion of Double.MAX_VALUE (309 integer digits + ".000000") rather than zero-padded String.format.
    val formattedMaxDouble = scalarFields.getValue("mMaxDouble")
    assertThat(formattedMaxDouble).startsWith("17976931348623157081452")
    assertThat(formattedMaxDouble).endsWith("858368.000000")
    assertThat(formattedMaxDouble).hasLength(316)
    assertThat(proto.getInstances(0).fieldList.last().typeName).isEmpty()

    assertThat(proto.getInstances(1).instanceId).isEqualTo(2L)
    assertThat(proto.getInstances(1).arrayType).isEqualTo("byte")
    assertThat(proto.getInstances(1).arrayBlob.toByteArray()).isEqualTo(rawBinary)

    assertThat(proto.getInstances(2).instanceId).isEqualTo(3L)
    assertThat(proto.getInstances(2).arrayBlob.size()).isEqualTo(0)
  }

  @Test
  fun `mapReferencesResult maps named edges, unnamed array indices, and null defaults`() {
    val result =
      TableQueryResult(
        columnNames = listOf("owner", "owned", "field", "idx"),
        rows = listOf(listOf(10L, 20L, "Foo.bar", -1L), listOf(10L, 21L, "", 3L), listOf(null, null, null, null)),
      )
    val mapped = HeapDumpShellQueries.mapReferencesResult(result)
    assertThat(mapped.referenceList).hasSize(3)
    assertThat(mapped.getReference(0).fieldName).isEqualTo("Foo.bar")
    assertThat(mapped.getReference(0).arrayIndex).isEqualTo(-1L)
    assertThat(mapped.getReference(1).fieldName).isEmpty()
    assertThat(mapped.getReference(1).arrayIndex).isEqualTo(3L)
    assertThat(mapped.getReference(2).ownerId).isEqualTo(-1L)
    assertThat(mapped.getReference(2).ownedId).isEqualTo(-1L)
    assertThat(mapped.getReference(2).fieldName).isEmpty()
    assertThat(mapped.getReference(2).arrayIndex).isEqualTo(-1L)
  }
}
