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

import com.android.testutils.TestUtils
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.profiler.perfetto.proto.TraceProcessor.HeapDumpInstancesResult.InstanceData
import com.android.tools.profiler.perfetto.proto.TraceProcessor.QueryParameters.HeapDumpInstancesParameters
import com.android.tools.profiler.perfetto.proto.TraceProcessor.QueryParameters.SortAttribute
import com.android.tools.profiler.proto.Common
import com.android.tools.profiler.proto.Memory.HeapDumpInfo
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.memory.adapters.CaptureObject
import com.android.tools.profilers.memory.adapters.HeapDumpCaptureObject
import com.android.tools.profilers.memory.adapters.classifiers.TraceProcessorHeapDumpClassSet
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

/**
 * End-to-end Heap Dump tests running [TraceProcessorShellService] against the real bundled `trace_processor_shell` binary across ART HPROF,
 * Perfetto Java heap dump, R8-deobfuscated gzipped dump, and [HeapDumpCaptureObject].
 */
class TraceProcessorShellHeapDumpTest {
  @get:Rule val appRule = ApplicationRule()
  @get:Rule val disposableRule = DisposableRule()
  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var shellService: TraceProcessorShellService
  private lateinit var ideServices: FakeIdeProfilerServices

  @Before
  fun setUp() {
    StudioFlags.PROFILER_TRACE_PROCESSOR_SHELL.override(true)
    shellService = TraceProcessorShellService()
    Disposer.register(disposableRule.disposable, shellService)
    ideServices = FakeIdeProfilerServices()
  }

  @After
  fun tearDown() {
    StudioFlags.PROFILER_TRACE_PROCESSOR_SHELL.clearOverride()
  }

  private fun traceFile(relativePath: String): File {
    val file = TestUtils.resolveWorkspacePath(relativePath).toFile()
    require(file.exists()) { "Trace file not found: $relativePath" }
    return file
  }

  @Test
  fun `ART HPROF class and heap overviews and references`() {
    val hprof = traceFile("tools/adt/idea/profilers/testData/hprofs/bitmap-duplicates.hprof")
    val traceId = 101L
    assertThat(shellService.loadTrace(traceId, hprof, ideServices)).isTrue()

    val overview = shellService.loadHeapDumpData(traceId, ideServices)
    val bitmapClass = overview.classOverviewList.single { it.className == "android.graphics.Bitmap" && it.heapName == "app" }
    assertThat(bitmapClass.instanceCount).isEqualTo(4L)
    assertThat(bitmapClass.shallowSize).isEqualTo(200L)
    assertThat(bitmapClass.nativeSize).isEqualTo(5_523_564L)
    assertThat(bitmapClass.retainedSize).isEqualTo(200L)
    assertThat(bitmapClass.retainedNativeSize).isEqualTo(5_523_564L)
    assertThat(bitmapClass.superClassId).isGreaterThan(0L)

    val objectClasses = overview.classOverviewList.filter { it.className == "java.lang.Object" }
    assertThat(objectClasses).isNotEmpty()
    assertThat(objectClasses.all { it.superClassId == -1L }).isTrue()

    val heapsByName = overview.heapOverviewList.associateBy { it.heapName }
    assertThat(heapsByName.keys).containsAllOf("app", "image", "zygote")
    assertThat(heapsByName.getValue("app").retainedSize).isEqualTo(2_911_615L)
    assertThat(heapsByName.getValue("app").retainedNativeSize).isEqualTo(5_601_822L)

    val bitmaps = shellService.getInstancesForClasses(traceId, listOf("android.graphics.Bitmap"), ideServices)
    assertThat(bitmaps.instanceList).hasSize(4)
    assertThat(bitmaps.instanceList.all { it.heapName == "app" && it.depth in 1 until 1_000_000 }).isTrue()
    assertThat(bitmaps.instanceList.all { it.hasPrimitiveFields && it.hasReferences }).isTrue()

    val allBitmapIds = bitmaps.instanceList.map { it.id }
    val refs = shellService.getReferences(traceId, allBitmapIds, fetchForward = true, fetchReverse = true, ideServices)
    assertThat(refs.referenceList.any { it.ownerId in allBitmapIds && it.fieldName.contains("shadow\$_klass_") }).isTrue()
    assertThat(refs.referenceList.any { it.ownedId in allBitmapIds && it.fieldName.contains("testBitmap1") }).isTrue()
    assertThat(refs.referenceList.filter { it.fieldName.isNotEmpty() }.all { it.arrayIndex == -1L }).isTrue()
  }

  @Test
  fun `ART HPROF sort attributes, pagination, and image heap`() {
    val hprof = traceFile("tools/adt/idea/profilers/testData/hprofs/bitmap-duplicates.hprof")
    val traceId = 102L
    assertThat(shellService.loadTrace(traceId, hprof, ideServices)).isTrue()

    val numericSorts =
      listOf<Pair<SortAttribute, (InstanceData) -> Long>>(
        SortAttribute.SORT_SHALLOW_SIZE to { it.selfSize },
        SortAttribute.SORT_NATIVE_SIZE to { it.nativeSize },
        SortAttribute.SORT_DEPTH to { it.depth },
        SortAttribute.SORT_RETAINED_SIZE to { it.retainedSize },
        SortAttribute.SORT_RETAINED_NATIVE_SIZE to { it.retainedNativeSize },
        HeapDumpInstancesParameters.getDefaultInstance().sortAttribute to { it.retainedSize },
      )
    for ((attr, metric) in numericSorts) {
      val descending = attr != SortAttribute.SORT_DEPTH
      val page1 =
        shellService.getInstances(
          traceId,
          HeapDumpInstancesParameters.newBuilder()
            .addClassNames("java.lang.String")
            .setHeapName("app")
            .setSortAttribute(attr)
            .setSortDescending(descending)
            .setLimit(50)
            .build(),
          ideServices,
        )
      val page2 =
        shellService.getInstances(
          traceId,
          HeapDumpInstancesParameters.newBuilder()
            .addClassNames("java.lang.String")
            .setHeapName("app")
            .setSortAttribute(attr)
            .setSortDescending(descending)
            .setLimit(50)
            .setOffset(10)
            .build(),
          ideServices,
        )
      assertThat(page1.instanceList).hasSize(50)
      assertThat(page2.instanceList).hasSize(50)
      val values = page2.instanceList.map(metric)
      if (descending) {
        assertThat(values).isOrdered(Comparator.reverseOrder<Long>())
      } else {
        assertThat(values).isOrdered()
      }
      // Overlapping window [10..49] matches exact instance IDs thanks to the deterministic o.id tie-breaker.
      assertThat(page2.instanceList.take(40).map { it.id }).isEqualTo(page1.instanceList.drop(10).map { it.id })
    }

    val labelSorted =
      shellService.getInstances(
        traceId,
        HeapDumpInstancesParameters.newBuilder()
          .addClassNames("java.lang.String")
          .setHeapName("app")
          .setSortAttribute(SortAttribute.SORT_LABEL)
          .setSortDescending(true)
          .setLimit(50)
          .setOffset(10)
          .build(),
        ideServices,
      )
    assertThat(labelSorted.instanceList).hasSize(50)
    assertThat(labelSorted.instanceList.all { !it.stringValue.isEmpty }).isTrue()
    assertThat(labelSorted.instanceList.map { it.stringValue.toStringUtf8() }).isOrdered(Comparator.reverseOrder<String>())

    val imageParams =
      HeapDumpInstancesParameters.newBuilder()
        .addClassNames("java.lang.String")
        .setHeapName("image")
        .setSortAttribute(SortAttribute.SORT_RETAINED_SIZE)
        .setSortDescending(true)
        .setLimit(50)
        .setOffset(5)
        .build()
    val imageStrings = shellService.getInstances(traceId, imageParams, ideServices)
    assertThat(imageStrings.instanceList).hasSize(50)
    assertThat(imageStrings.instanceList.all { it.heapName == "image" }).isTrue()
    assertThat(imageStrings.instanceList.any { !it.stringValue.isEmpty }).isTrue()
    assertThat(imageStrings.instanceList.map { it.retainedSize }).isOrdered(Comparator.reverseOrder<Long>())
  }

  @Test
  fun `ART HPROF app-heap primitive fields including floats, doubles, and chunked byte arrays`() {
    val hprof = traceFile("tools/adt/idea/profilers/testData/hprofs/bitmap-duplicates.hprof")
    val traceId = 103L
    assertThat(shellService.loadTrace(traceId, hprof, ideServices)).isTrue()

    val allAppParams = HeapDumpInstancesParameters.newBuilder().setHeapName("app").build()
    val appInstancesWithFields =
      shellService.getInstances(traceId, allAppParams, ideServices).instanceList.filter { it.hasPrimitiveFields }.map { it.id }
    assertThat(appInstancesWithFields).isNotEmpty()

    val fixedPointPattern = Regex("""^-?\d+\.\d{6}$|^-?inf$|^0$""")
    var floatDoubleCount = 0
    var foundBitmap800x800 = false
    for (batch in appInstancesWithFields.chunked(2000)) {
      val fieldsResult = shellService.getPrimitiveFields(traceId, batch, ideServices)
      for (instance in fieldsResult.instancesList) {
        val bySuffix = instance.fieldList.associate { it.name.substringAfterLast('.') to it.value }
        if (bySuffix["mWidth"] == "800" && bySuffix["mHeight"] == "800" && bySuffix["mDensity"] == "160") {
          foundBitmap800x800 = true
        }
        for (field in instance.fieldList) {
          if (field.typeName == "float" || field.typeName == "double") {
            assertThat(field.value).matches(fixedPointPattern.pattern)
            floatDoubleCount++
          }
        }
      }
    }
    assertThat(foundBitmap800x800).isTrue()
    assertThat(floatDoubleCount).isGreaterThan(1500)

    // Bulk byte[] fetch exceeding ARRAY_BLOB_CHUNK_SIZE (exercises multi-chunk base64_encode & raw binary decoding).
    val byteArrayParams =
      HeapDumpInstancesParameters.newBuilder()
        .addClassNames("byte[]")
        .setHeapName("app")
        .setSortAttribute(SortAttribute.SORT_SHALLOW_SIZE)
        .setSortDescending(true)
        .setLimit(12)
        .build()
    val byteArrayInstances = shellService.getInstances(traceId, byteArrayParams, ideServices).instanceList
    val byteArrayIds = byteArrayInstances.map { it.id }
    assertThat(byteArrayIds.size).isGreaterThan(HeapDumpShellQueries.ARRAY_BLOB_CHUNK_SIZE)

    val arrays = shellService.getPrimitiveFields(traceId, byteArrayIds, ideServices)
    assertThat(arrays.instancesList.any { !it.arrayBlob.isEmpty }).isTrue()
    val lengthById = byteArrayInstances.associate { it.id to it.arrayLength }
    for (arrayInstance in arrays.instancesList) {
      assertThat(arrayInstance.arrayType).isEqualTo("byte")
      assertThat(arrayInstance.arrayBlob.size().toLong()).isEqualTo(lengthById.getValue(arrayInstance.instanceId))
    }
  }

  @Test
  fun `HeapDumpCaptureObject loads heaps, filters, and expands classes`() {
    val hprof = traceFile("tools/adt/idea/profilers/testData/hprofs/bitmap-duplicates.hprof")
    val shellIde = FakeIdeProfilerServices().apply { setTraceProcessorService(shellService) }
    val capture =
      HeapDumpCaptureObject(
        mock(ProfilerClient::class.java),
        Common.Session.getDefaultInstance(),
        HeapDumpInfo.newBuilder().setStartTime(104L).build(),
        null,
        shellIde.featureTracker,
        shellIde,
        { hprof },
      )

    try {
      assertThat(capture.load(null, null)).isTrue()
      assertThat(capture.isError).isFalse()
      assertThat(capture.isTraceProcessor).isTrue()

      val heaps = capture.heapSets.associateBy { it.name }
      assertThat(heaps.keys).containsAllOf(CaptureObject.APP_HEAP_NAME, "image", "zygote")
      val appHeap = heaps.getValue(CaptureObject.APP_HEAP_NAME)
      assertThat(appHeap.childrenClassifierSets).hasSize(2_723)
      assertThat(appHeap.totalObjectCount).isEqualTo(41_403)
      assertThat(appHeap.totalShallowSize).isEqualTo(5_085_747L)
      assertThat(appHeap.totalNativeSize).isEqualTo(5_603_911L)
      assertThat(appHeap.totalRetainedSize).isEqualTo(2_911_615L)
      assertThat(appHeap.totalRetainedNativeSize).isEqualTo(5_601_822L)

      // Bitmap duplication and leak filters run during HeapDumpCaptureObject.load().
      assertThat(capture.classesWithDuplicates).contains("android.graphics.Bitmap")
      assertThat(capture.classesWithLeaks).hasSize(2)

      // Expand android.graphics.Bitmap through TraceProcessorHeapDumpClassSet and inspect fields & references.
      val bitmapSet = appHeap.childrenClassifierSets.filterIsInstance<TraceProcessorHeapDumpClassSet>().single { it.name == "Bitmap" }
      val bitmaps = bitmapSet.getInstances(0, 10)
      assertThat(bitmaps).hasSize(4)
      assertThat(bitmaps.all { it.shallowSize == 50 && it.retainedSize == 50L }).isTrue()
      assertThat(bitmaps[0].fields.map { it.name }).containsAllOf("mWidth", "mHeight", "mDensity")
      assertThat(bitmaps[0].references).isNotEmpty()
    } finally {
      capture.unload()
    }
  }

  @Test
  fun `Perfetto java heap dump overview, instances, and unnamed array_index agreement`() {
    val trace = traceFile("tools/adt/idea/profilers/testData/hprofs/profilertester.perfetto-java-heap-dump")
    val traceId = 106L
    assertThat(shellService.loadTrace(traceId, trace, ideServices)).isTrue()

    val overview = shellService.loadHeapDumpData(traceId, ideServices)
    val heapsByName = overview.heapOverviewList.associateBy { it.heapName }
    assertThat(heapsByName.getValue("HEAP_TYPE_APP").retainedSize).isEqualTo(18_527_345L)
    assertThat(heapsByName.getValue("HEAP_TYPE_APP").retainedNativeSize).isEqualTo(208_746L)
    assertThat(heapsByName.getValue("HEAP_TYPE_BOOT_IMAGE").retainedSize).isEqualTo(9_327_924L)
    assertThat(heapsByName.getValue("HEAP_TYPE_ZYGOTE").retainedSize).isEqualTo(6_050_591L)
    assertThat(heapsByName.getValue("HEAP_TYPE_ZYGOTE").retainedNativeSize).isEqualTo(25_776L)

    val topParams = HeapDumpInstancesParameters.newBuilder().setLimit(500).setSortDescending(true).build()
    val instances = shellService.getInstances(traceId, topParams, ideServices)
    assertThat(instances.instanceList).hasSize(500)
    assertThat(instances.instanceList.map { it.retainedSize }).isOrdered(Comparator.reverseOrder<Long>())

    val instanceIds = instances.instanceList.map { it.id }
    val forward = shellService.getReferences(traceId, instanceIds, fetchForward = true, fetchReverse = false, ideServices)

    val indicesByOwner = mutableMapOf<Long, MutableSet<Long>>()
    for (ref in forward.referenceList) {
      if (ref.fieldName.isEmpty()) {
        assertThat(ref.arrayIndex).isAtLeast(0L)
        assertThat(indicesByOwner.getOrPut(ref.ownerId) { mutableSetOf() }.add(ref.arrayIndex)).isTrue()
      } else {
        assertThat(ref.arrayIndex).isEqualTo(-1L)
      }
    }
    assertThat(indicesByOwner).isNotEmpty()

    val reverse = shellService.getReferences(traceId, instanceIds, fetchForward = false, fetchReverse = true, ideServices)
    var crossChecked = 0
    for (ref in reverse.referenceList) {
      if (ref.fieldName.isEmpty()) {
        assertThat(ref.arrayIndex).isAtLeast(0L)
        val ownerSlots = indicesByOwner[ref.ownerId] ?: continue
        assertThat(ownerSlots).contains(ref.arrayIndex)
        crossChecked++
      } else {
        assertThat(ref.arrayIndex).isEqualTo(-1L)
      }
    }
    assertThat(crossChecked).isGreaterThan(0)

    // Combined forward+reverse query must not duplicate intra-batch or self-referencing edges.
    val batchIds = instanceIds.take(50)
    val both = shellService.getReferences(traceId, batchIds, fetchForward = true, fetchReverse = true, ideServices)
    val expectedForward = forward.referenceList.filter { it.ownerId in batchIds }
    val expectedReverseOnly = reverse.referenceList.filter { it.ownedId in batchIds && it.ownerId !in batchIds }
    assertThat(both.referenceList).containsExactlyElementsIn(expectedForward + expectedReverseOnly)
  }

  @Test
  fun `gzipped R8-deobfuscated Perfetto heap dump resolves deobfuscated class and field names`() {
    val trace = traceFile("tools/adt/idea/profilers/testData/hprofs/deobfuscated.perfetto-java-heap-dump.gz")
    val traceId = 107L
    val expectedClass = "android.com.java.profilertester.taskcategory.AudioTaskCategory"

    assertThat(shellService.loadTrace(traceId, trace, ideServices)).isTrue()

    val overview = shellService.loadHeapDumpData(traceId, ideServices)
    assertThat(overview.classOverviewList.map { it.className }).contains(expectedClass)
    assertThat(overview.classOverviewList.map { it.className }).doesNotContain("d.c")

    val instances = shellService.getInstancesForClasses(traceId, listOf(expectedClass), ideServices)
    assertThat(instances.instanceList).isNotEmpty()

    val firstId = listOf(instances.getInstance(0).id)
    val refs = shellService.getReferences(traceId, firstId, fetchForward = true, fetchReverse = false, ideServices)
    assertThat(refs.referenceList.map { it.fieldName }).contains("$expectedClass.mTasks")
    assertThat(refs.referenceList.map { it.fieldName }).doesNotContain("d.c.b")
  }

  @Test
  fun `rejects empty or invalid trace files cleanly without throwing`() {
    val emptyFile = tempFolder.newFile("empty.hprof")
    assertThat(shellService.loadTrace(109L, emptyFile, ideServices)).isFalse()

    val corruptFile = tempFolder.newFile("corrupt.hprof").apply { writeText("not a valid trace file") }
    assertThat(shellService.loadTrace(111L, corruptFile, ideServices)).isFalse()

    val missingFile = File(tempFolder.root, "does-not-exist.hprof")
    assertThat(shellService.loadTrace(110L, missingFile, ideServices)).isFalse()
  }
}
