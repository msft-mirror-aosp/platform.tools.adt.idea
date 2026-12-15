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

import com.android.tools.idea.protobuf.ByteString
import com.android.tools.idea.protobuf.UnsafeByteOperations
import com.android.tools.profiler.perfetto.proto.TraceProcessor.GetPrimitiveFieldsResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.GetReferencesResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.HeapDumpInstancesResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.HeapDumpResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.QueryParameters.HeapDumpInstancesParameters
import com.android.tools.profiler.perfetto.proto.TraceProcessor.QueryParameters.SortAttribute
import com.android.tools.sherlock.common.system.perfetto.query.QueryEngine
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Base64

/** Pure SQL builders and row-to-proto mappers for Heap Dump queries executed against Perfetto's stock `trace_processor_shell`. */
internal object HeapDumpShellQueries {
  private const val DOMINATOR_TREE_INCLUDE = "INCLUDE PERFETTO MODULE android.memory.heap_graph.dominator_tree;"
  private const val PARTITION_INCLUDE = "INCLUDE PERFETTO MODULE graphs.partition;"

  /**
   * Maximum number of instance IDs queried per `base64_encode(__intrinsic_heap_graph_array(...))` RPC.
   *
   * Bounds transient JVM heap when callers (such as `TraceProcessorBitmapDuplicationAnalyzer`) request primitive fields for large batches
   * of bitmap pixel arrays in one call.
   */
  internal const val ARRAY_BLOB_CHUNK_SIZE = 10

  private const val UNREACHABLE_DEPTH = Int.MAX_VALUE.toLong()
  // Sentinel for reachable instances with neither root_distance nor dominator depth; sorts after real depths and before UNREACHABLE_DEPTH.
  private const val UNKNOWN_REACHABLE_DEPTH = 1_000_000L

  /** Escapes single quotes and strips NUL bytes so [input] is safe inside a SQLite string literal. */
  fun escapeSqlString(input: String): String {
    if ('\'' !in input && '\u0000' !in input) {
      return input
    }
    return buildString(input.length) {
      for (c in input) {
        when (c) {
          '\'' -> append("''")
          '\u0000' -> {}
          else -> append(c)
        }
      }
    }
  }

  private enum class ClassOverviewCol(val sql: String) {
    CLASS_ID("c.id AS class_id"),
    CLASS_NAME("COALESCE(c.deobfuscated_name, c.name) AS class_name"),
    INSTANCE_COUNT("IFNULL(s.instance_count, 0) AS instance_count"),
    SHALLOW_SIZE("IFNULL(s.shallow_size, 0) AS shallow_size"),
    NATIVE_SIZE("IFNULL(s.native_size, 0) AS native_size"),
    SUPERCLASS_ID("c.superclass_id"),
    RETAINED_SIZE("IFNULL(d.retained_size, 0) AS retained_size"),
    HEAP_NAME("IFNULL(s.heap_name, 'default') AS heap_name"),
    RETAINED_NATIVE_SIZE("IFNULL(d.retained_native_size, 0) AS retained_native_size"),
  }

  private enum class HeapOverviewCol(val sql: String) {
    HEAP_NAME("IFNULL(o.heap_type, 'default') AS heap_name"),
    RETAINED_NATIVE_SIZE("SUM(IFNULL(o.native_size, 0)) AS retained_native_size"),
    RETAINED_SIZE("SUM(IFNULL(o.self_size, 0)) AS retained_size"),
  }

  /**
   * Builds SQL aggregating per-(class, heap) instance counts, shallow/native sizes, and retained sizes.
   *
   * Computes non-overlapping class dominator roots via the public `graphs.partition` (`tree_structural_partition_by_group!`) macro over
   * `heap_graph_dominator_tree` rather than private Perfetto tables.
   */
  fun buildClassOverviewSql(): String =
    listOf(
        """
        $DOMINATOR_TREE_INCLUDE
        $PARTITION_INCLUDE
        WITH
          obj_stats AS (
            SELECT
              o.type_id,
              IFNULL(o.heap_type, 'default') AS heap_name,
              COUNT(o.id) AS instance_count,
              SUM(IFNULL(o.self_size, 0)) AS shallow_size,
              SUM(IFNULL(o.native_size, 0)) AS native_size
            FROM heap_graph_object o
            GROUP BY o.type_id, heap_name
          ),
          super_root AS (SELECT MAX(id) + 1 AS id FROM heap_graph_object),
          super_group AS (SELECT COALESCE(MAX(id) + 1, 0) AS group_key FROM heap_graph_class),
          -- Dominator tree nodes with no ancestor of the same class; summing their dominated sizes counts each dominated object once.
          dom_roots AS (
            SELECT id
            FROM tree_structural_partition_by_group!(
              (
                SELECT
                  tree.id,
                  COALESCE(tree.idom_id, (SELECT id FROM super_root)) AS parent_id,
                  obj.type_id AS group_key
                FROM heap_graph_dominator_tree AS tree
                JOIN heap_graph_object AS obj USING (id)
                UNION ALL
                SELECT
                  (SELECT id FROM super_root) AS id,
                  NULL AS parent_id,
                  (SELECT group_key FROM super_group) AS group_key
                WHERE EXISTS (SELECT 1 FROM heap_graph_dominator_tree)
              )
            )
            WHERE parent_id IS NULL AND id != (SELECT id FROM super_root)
          ),
          dom_stats AS (
            SELECT
              o.type_id,
              IFNULL(o.heap_type, 'default') AS heap_name,
              SUM(IFNULL(dt.dominated_size_bytes, 0)) AS retained_size,
              SUM(IFNULL(dt.dominated_native_size_bytes, 0)) AS retained_native_size
            FROM dom_roots dr
            CROSS JOIN heap_graph_object o USING (id)
            CROSS JOIN heap_graph_dominator_tree dt USING (id)
            GROUP BY o.type_id, heap_name
          )
        """
          .trimIndent(),
        selectSql(ClassOverviewCol.entries.map { it.sql }),
        """
        FROM heap_graph_class c
        LEFT JOIN obj_stats s ON s.type_id = c.id
        LEFT JOIN dom_stats d ON d.type_id = s.type_id AND d.heap_name = s.heap_name
        """
          .trimIndent(),
      )
      .joinToString("\n")

  /** Builds SQL summing reachable shallow and native sizes grouped by heap name. */
  fun buildHeapOverviewSql(): String =
    listOf(
        selectSql(HeapOverviewCol.entries.map { it.sql }),
        """
        FROM heap_graph_object o
        WHERE o.reachable != 0
        GROUP BY heap_name
        """
          .trimIndent(),
      )
      .joinToString("\n")

  /** Maps [classResult] and [heapResult] rows into a [HeapDumpResult] proto. */
  fun mapHeapDumpResult(classResult: QueryEngine.Result, heapResult: QueryEngine.Result): HeapDumpResult {
    val builder = HeapDumpResult.newBuilder()
    for (row in 0 until classResult.numRows) {
      builder.addClassOverview(
        HeapDumpResult.ClassOverview.newBuilder()
          .setClassId(classResult.getLong(row, ClassOverviewCol.CLASS_ID))
          .setClassName(classResult.getString(row, ClassOverviewCol.CLASS_NAME))
          .setInstanceCount(classResult.getLong(row, ClassOverviewCol.INSTANCE_COUNT))
          .setShallowSize(classResult.getLong(row, ClassOverviewCol.SHALLOW_SIZE))
          .setNativeSize(classResult.getLong(row, ClassOverviewCol.NATIVE_SIZE))
          .setSuperClassId(classResult.getLong(row, ClassOverviewCol.SUPERCLASS_ID, -1L))
          .setRetainedSize(classResult.getLong(row, ClassOverviewCol.RETAINED_SIZE))
          .setHeapName(classResult.getString(row, ClassOverviewCol.HEAP_NAME, "default"))
          .setRetainedNativeSize(classResult.getLong(row, ClassOverviewCol.RETAINED_NATIVE_SIZE))
      )
    }
    for (row in 0 until heapResult.numRows) {
      builder.addHeapOverview(
        HeapDumpResult.HeapOverview.newBuilder()
          .setHeapName(heapResult.getString(row, HeapOverviewCol.HEAP_NAME, "default"))
          .setRetainedNativeSize(heapResult.getLong(row, HeapOverviewCol.RETAINED_NATIVE_SIZE))
          .setRetainedSize(heapResult.getLong(row, HeapOverviewCol.RETAINED_SIZE))
      )
    }
    return builder.build()
  }

  private enum class InstanceCol(val sql: String) {
    ID("o.id"),
    TYPE_ID("o.type_id"),
    SELF_SIZE("o.self_size"),
    NATIVE_SIZE("o.native_size"),
    DOMINATED_SIZE("dt.dominated_size_bytes"),
    DOMINATED_NATIVE_SIZE("dt.dominated_native_size_bytes"),
    REACHABLE("o.reachable"),
    ROOT_DISTANCE("o.root_distance"),
    DOMINATOR_DEPTH("dt.depth"),
    HEAP_TYPE("o.heap_type"),
    VALUE_STRING("d.value_string"),
    ARRAY_ELEMENT_COUNT("d.array_element_count"),
    FIELD_SET_ID("d.field_set_id"),
    HAS_REFERENCES("o.reference_set_id IS NOT NULL"),
  }

  /** Builds SQL fetching filtered, deterministically sorted (`o.id` tie-breaker), and paginated heap object instances. */
  fun buildInstancesSql(request: HeapDumpInstancesParameters): String =
    listOfNotNull(
        DOMINATOR_TREE_INCLUDE,
        selectSql(InstanceCol.entries.map { it.sql }),
        "FROM heap_graph_object o",
        formatClassJoinSql(request),
        """
        LEFT JOIN heap_graph_dominator_tree dt ON dt.id = o.id
        LEFT JOIN __intrinsic_heap_graph_object_data d ON d.id = o.object_data_id
        """
          .trimIndent(),
        formatHeapFilterSql(request),
        formatSortAndLimitSql(request),
      )
      .joinToString("\n")

  /** Maps an instances query [result] into [HeapDumpInstancesResult], resolving depth fallbacks and optional string/array metadata. */
  fun mapInstancesResult(result: QueryEngine.Result): HeapDumpInstancesResult {
    val builder = HeapDumpInstancesResult.newBuilder()
    for (row in 0 until result.numRows) {
      val reachable = result.getLong(row, InstanceCol.REACHABLE)
      val rootDistance = result.getLong(row, InstanceCol.ROOT_DISTANCE, -1L)
      val depth =
        when {
          reachable == 0L -> UNREACHABLE_DEPTH
          rootDistance >= 0L -> rootDistance
          !result.isNull(row, InstanceCol.DOMINATOR_DEPTH) -> result.getLong(row, InstanceCol.DOMINATOR_DEPTH)
          else -> UNKNOWN_REACHABLE_DEPTH
        }
      val instance =
        HeapDumpInstancesResult.InstanceData.newBuilder()
          .setId(result.getLong(row, InstanceCol.ID))
          .setTypeId(result.getLong(row, InstanceCol.TYPE_ID))
          .setSelfSize(result.getLong(row, InstanceCol.SELF_SIZE))
          .setNativeSize(result.getLong(row, InstanceCol.NATIVE_SIZE))
          .setRetainedSize(result.getLong(row, InstanceCol.DOMINATED_SIZE))
          .setRetainedNativeSize(result.getLong(row, InstanceCol.DOMINATED_NATIVE_SIZE))
          .setDepth(depth)
          .setHeapName(result.getString(row, InstanceCol.HEAP_TYPE, "default"))
          .setHasPrimitiveFields(!result.isNull(row, InstanceCol.FIELD_SET_ID))
          .setHasReferences(result.getLong(row, InstanceCol.HAS_REFERENCES) > 0L)

      val stringVal = result.getValue(row, InstanceCol.VALUE_STRING)
      if (stringVal is String) {
        instance.setStringValue(ByteString.copyFromUtf8(stringVal))
      }
      if (!result.isNull(row, InstanceCol.ARRAY_ELEMENT_COUNT)) {
        instance.setArrayLength(result.getLong(row, InstanceCol.ARRAY_ELEMENT_COUNT))
      }
      builder.addInstance(instance)
    }
    return builder.build()
  }

  private enum class ScalarFieldCol(val sql: String) {
    INSTANCE_ID("o.id"),
    FIELD_NAME("p.field_name"),
    FIELD_TYPE("p.field_type"),
    VALUE("COALESCE(p.int_value, p.long_value, p.float_value, p.double_value, p.bool_value, p.byte_value, p.char_value, p.short_value)"),
  }

  private enum class ArrayBlobCol(val sql: String) {
    INSTANCE_ID("o.id"),
    ARRAY_TYPE("od.array_element_type"),
    ARRAY_BASE64("base64_encode(__intrinsic_heap_graph_array(od.array_data_id))"),
  }

  /** Builds SQL fetching scalar primitive field names, types, and values for [instanceIds]. */
  fun buildPrimitiveFieldsSql(instanceIds: List<Long>): String {
    val idList = instanceIds.joinToString(",")
    return listOf(
        selectSql(ScalarFieldCol.entries.map { it.sql }),
        """
        FROM heap_graph_object o
        JOIN __intrinsic_heap_graph_object_data d ON d.id = o.object_data_id
        JOIN heap_graph_primitive p ON d.field_set_id = p.field_set_id
        WHERE o.id IN ($idList)
        """
          .trimIndent(),
      )
      .joinToString("\n")
  }

  /**
   * Filters [instanceIds] down to the subset that actually carry a primitive array blob, avoiding chunked empty RPCs when callers pass
   * large batches of non-array objects (such as Activity/Fragment leak filters).
   */
  fun buildPrimitiveArrayIdsSql(instanceIds: List<Long>): String {
    val idList = instanceIds.joinToString(",")
    return """
    SELECT o.id
    FROM heap_graph_object o
    JOIN __intrinsic_heap_graph_object_data od ON od.id = o.object_data_id
    WHERE od.array_data_id IS NOT NULL AND o.id IN ($idList)
    """
      .trimIndent()
  }

  /** Maps a single-column instance-ID query [result] to a list of object IDs. */
  fun mapInstanceIds(result: QueryEngine.Result): List<Long> = List(result.numRows) { row -> result.getLong(row, 0) }

  /**
   * Builds the array blob query using `base64_encode(...)` so arbitrary binary bytes travel as pure-ASCII text rather than `CELL_BLOB`
   * (which `PerfettoQueryResult` decodes as UTF-8).
   */
  fun buildPrimitiveArraySql(instanceIds: List<Long>): String {
    val idList = instanceIds.joinToString(",")
    return listOf(
        selectSql(ArrayBlobCol.entries.map { it.sql }),
        """
        FROM heap_graph_object o
        JOIN __intrinsic_heap_graph_object_data od ON od.id = o.object_data_id
        WHERE od.array_data_id IS NOT NULL AND o.id IN ($idList)
        """
          .trimIndent(),
      )
      .joinToString("\n")
  }

  /** Merges [scalarResult] rows and Base64-encoded [arrayResults] chunks into a [GetPrimitiveFieldsResult] proto. */
  fun mapPrimitiveFieldsResult(
    scalarResult: QueryEngine.Result,
    arrayResults: Sequence<QueryEngine.Result>,
  ): GetPrimitiveFieldsResult {
    val instanceMap = LinkedHashMap<Long, GetPrimitiveFieldsResult.InstancePrimitiveFields.Builder>()
    fun findOrAdd(instanceId: Long): GetPrimitiveFieldsResult.InstancePrimitiveFields.Builder =
      instanceMap.getOrPut(instanceId) { GetPrimitiveFieldsResult.InstancePrimitiveFields.newBuilder().setInstanceId(instanceId) }

    for (row in 0 until scalarResult.numRows) {
      val instanceBuilder = findOrAdd(scalarResult.getLong(row, ScalarFieldCol.INSTANCE_ID))
      val formattedValue =
        when (val rawValue = scalarResult.getValue(row, ScalarFieldCol.VALUE)) {
          is Long -> rawValue.toString()
          is Double -> formatFixedPointDouble(rawValue)
          else -> "0"
        }
      instanceBuilder.addField(
        GetPrimitiveFieldsResult.PrimitiveField.newBuilder()
          .setName(scalarResult.getString(row, ScalarFieldCol.FIELD_NAME))
          .setTypeName(scalarResult.getString(row, ScalarFieldCol.FIELD_TYPE))
          .setValue(formattedValue)
      )
    }

    val decoder = Base64.getDecoder()
    for (arrayResult in arrayResults) {
      for (row in 0 until arrayResult.numRows) {
        val instanceBuilder = findOrAdd(arrayResult.getLong(row, ArrayBlobCol.INSTANCE_ID))
        if (!arrayResult.isNull(row, ArrayBlobCol.ARRAY_TYPE)) {
          instanceBuilder.setArrayType(arrayResult.getString(row, ArrayBlobCol.ARRAY_TYPE))
        }
        if (!arrayResult.isNull(row, ArrayBlobCol.ARRAY_BASE64)) {
          val decodedBytes = decoder.decode(arrayResult.getString(row, ArrayBlobCol.ARRAY_BASE64))
          instanceBuilder.setArrayBlob(UnsafeByteOperations.unsafeWrap(decodedBytes))
        }
      }
    }

    return GetPrimitiveFieldsResult.newBuilder().apply { instanceMap.values.forEach(::addInstances) }.build()
  }

  private enum class ReferenceCol(val sql: String) {
    OWNER_ID("r.owner_id"),
    OWNED_ID("r.owned_id"),
    FIELD_NAME("COALESCE(r.deobfuscated_field_name, r.field_name)"),
    // Perfetto assigns consecutive r.id values starting at r.reference_set_id for unnamed array elements.
    ARRAY_INDEX("IIF(r.field_name IS NULL OR r.field_name = '', r.id - r.reference_set_id, -1) AS array_index"),
  }

  /**
   * Builds SQL fetching forward, reverse, or disjoint forward+reverse reference edges for [instanceIds].
   *
   * When both directions are requested, the reverse branch excludes edges whose `owner_id` is already in [instanceIds] so self-references
   * and intra-batch edges are emitted once.
   */
  fun buildReferencesSql(instanceIds: List<Long>, fetchForward: Boolean, fetchReverse: Boolean): String {
    require(fetchForward || fetchReverse) { "At least one of fetchForward or fetchReverse must be true." }
    val idList = instanceIds.joinToString(",")
    val selectClause = selectSql(ReferenceCol.entries.map { it.sql })
    val whereClauses = buildList {
      if (fetchForward) add("r.owner_id IN ($idList)")
      if (fetchReverse) {
        add(
          if (fetchForward) {
            "r.owned_id IN ($idList) AND (r.owner_id IS NULL OR r.owner_id NOT IN ($idList))"
          } else {
            "r.owned_id IN ($idList)"
          }
        )
      }
    }
    return whereClauses.joinToString(" UNION ALL ") { where ->
      listOf(selectClause, "FROM heap_graph_reference r", "WHERE $where").joinToString("\n")
    }
  }

  /** Maps reference-edge rows from [result] into a [GetReferencesResult] proto. */
  fun mapReferencesResult(result: QueryEngine.Result): GetReferencesResult {
    val builder = GetReferencesResult.newBuilder()
    for (row in 0 until result.numRows) {
      builder.addReference(
        GetReferencesResult.ReferenceData.newBuilder()
          // Perfetto object IDs are 0-based; map SQL NULL to -1L so unset/unresolved references do not collide with object 0.
          .setOwnerId(result.getLong(row, ReferenceCol.OWNER_ID, -1L))
          .setOwnedId(result.getLong(row, ReferenceCol.OWNED_ID, -1L))
          .setFieldName(result.getString(row, ReferenceCol.FIELD_NAME))
          .setArrayIndex(result.getLong(row, ReferenceCol.ARRAY_INDEX, -1L))
      )
    }
    return builder.build()
  }

  /**
   * Formats a [Double] in fixed-point notation (`%.6f`-style): rounds the exact IEEE 754 binary value half-even to six decimal places
   * without zero-padding large values, preserves the minus sign on `-0.0` and negative values rounding to zero, and formats infinities as
   * `inf`/`-inf`. (SQLite converts NaN to SQL `NULL` before returning rows, so `Double.NaN` is guarded defensively.)
   */
  internal fun formatFixedPointDouble(value: Double): String =
    when {
      value == Double.POSITIVE_INFINITY -> "inf"
      value == Double.NEGATIVE_INFINITY -> "-inf"
      value.isNaN() -> "nan"
      else -> {
        val formatted = BigDecimal(value).setScale(6, RoundingMode.HALF_EVEN).toPlainString()
        if (formatted == "0.000000" && value.toRawBits() < 0L) "-0.000000" else formatted
      }
    }

  /** Formats the `ORDER BY ... , o.id ASC` and optional `LIMIT`/`OFFSET` clause for an instances query. */
  private fun formatSortAndLimitSql(request: HeapDumpInstancesParameters): String {
    val sortField =
      when (request.sortAttribute) {
        SortAttribute.SORT_SHALLOW_SIZE -> "o.self_size"
        SortAttribute.SORT_NATIVE_SIZE -> "o.native_size"
        SortAttribute.SORT_DEPTH ->
          "IIF(o.reachable, CASE WHEN o.root_distance >= 0 THEN o.root_distance " +
            "ELSE COALESCE(dt.depth, $UNKNOWN_REACHABLE_DEPTH) END, $UNREACHABLE_DEPTH)"
        SortAttribute.SORT_LABEL -> "d.value_string"
        SortAttribute.SORT_RETAINED_SIZE -> "IFNULL(dt.dominated_size_bytes, 0)"
        SortAttribute.SORT_RETAINED_NATIVE_SIZE -> "IFNULL(dt.dominated_native_size_bytes, 0)"
        else -> "IFNULL(dt.dominated_size_bytes, 0)"
      }
    val orderDir = if (request.sortDescending) "DESC" else "ASC"
    val base = "ORDER BY $sortField $orderDir, o.id ASC"
    return if (request.limit > 0 || request.offset > 0) {
      // SQLite requires LIMIT -1 whenever OFFSET is specified without an explicit row limit.
      val limit = if (request.limit > 0) request.limit else -1
      "$base LIMIT $limit OFFSET ${request.offset}"
    } else {
      base
    }
  }

  /** Formats the `WHERE` clause filtering instances by explicit IDs or normalized heap name. */
  private fun formatHeapFilterSql(request: HeapDumpInstancesParameters): String? {
    if (request.instanceIdsCount > 0) {
      return "WHERE o.id IN (${request.instanceIdsList.joinToString(",")})"
    }
    val heapName = request.heapName
    if (heapName.isEmpty()) {
      return null
    }
    // Match both short names and HEAP_TYPE_* enum strings emitted across different Perfetto and Android versions.
    return when (heapName) {
      "default" -> "WHERE o.heap_type IS NULL OR o.heap_type IN ('', 'default', 'HEAP_TYPE_DEFAULT')"
      "app" -> "WHERE o.heap_type IN ('app', 'HEAP_TYPE_APP')"
      "image" -> "WHERE o.heap_type IN ('image', 'HEAP_TYPE_IMAGE', 'HEAP_TYPE_BOOT_IMAGE')"
      "zygote" -> "WHERE o.heap_type IN ('zygote', 'HEAP_TYPE_ZYGOTE')"
      else -> "WHERE o.heap_type = '${escapeSqlString(heapName)}'"
    }
  }

  /** Formats the `JOIN` restricting instances to classes matching `name` or `deobfuscated_name`. */
  private fun formatClassJoinSql(request: HeapDumpInstancesParameters): String? {
    if (request.classNamesCount == 0) {
      return null
    }
    val namesList = request.classNamesList.joinToString(",") { "'${escapeSqlString(it)}'" }
    return "JOIN (SELECT id FROM heap_graph_class WHERE name IN ($namesList) OR deobfuscated_name IN ($namesList)) c ON o.type_id = c.id"
  }

  /** Formats a multi-line `SELECT` clause from an ordered list of SQL column expressions. */
  private fun selectSql(columns: List<String>): String = columns.joinToString(prefix = "SELECT\n  ", separator = ",\n  ")
}

/** Returns `true` if column [col] at [row] is SQL `NULL`. */
internal fun QueryEngine.Result.isNull(row: Int, col: Enum<*>): Boolean = isNull(row, col.ordinal)

/** Reads column [col] at [row] as a [Long], returning [default] if SQL `NULL`. */
internal fun QueryEngine.Result.getLong(row: Int, col: Enum<*>, default: Long = 0L): Long = getLong(row, col.ordinal, default)

/** Reads column [col] at [row] as a [String], returning [default] if SQL `NULL`. */
internal fun QueryEngine.Result.getString(row: Int, col: Enum<*>, default: String = ""): String = getString(row, col.ordinal, default)

/** Reads the raw boxed value of column [col] at [row]. */
internal fun QueryEngine.Result.getValue(row: Int, col: Enum<*>): Any? = getValue(row, col.ordinal)
