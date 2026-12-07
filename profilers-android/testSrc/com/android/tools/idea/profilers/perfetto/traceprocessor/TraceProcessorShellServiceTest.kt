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

import com.android.tools.profiler.perfetto.proto.TraceProcessor.GetPrimitiveFieldsResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.GetReferencesResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.HeapDumpInstancesResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.HeapDumpResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.QueryParameters.HeapDumpInstancesParameters
import com.android.tools.profilers.FakeFeatureTracker
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.cpu.systemtrace.ProcessModel
import com.android.tools.profilers.memory.adapters.FakeCaptureObject
import com.android.tools.profilers.memory.adapters.classifiers.NativeMemoryHeapSet
import com.android.tools.sherlock.common.system.perfetto.query.QueryEngine
import com.android.tools.sherlock.common.system.perfetto.query.QueryFailedException
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import com.google.wireless.android.sdk.stats.AndroidProfilerEvent
import com.google.wireless.android.sdk.stats.TraceProcessorDaemonQueryStats.QueryReturnStatus
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.testFramework.DisposableRule
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TraceProcessorShellServiceTest {
  @get:Rule val tempFolder = TemporaryFolder()
  @get:Rule val disposableRule = DisposableRule()

  @Test
  fun `loadTrace rejects zero traceId, accepts negative traceId, and tracks spawn and load analytics`() {
    val traceFile = tempFolder.newFile("analytics.hprof").apply { writeBytes(ByteArray(128)) }
    val ideServices = FakeIdeProfilerServices()
    val tracker = ideServices.featureTracker as FakeFeatureTracker
    val spawnBehavior = AtomicInteger(0)

    val (service, _) =
      createTestShellService(disposableRule.disposable) { _ ->
        when (spawnBehavior.getAndIncrement()) {
          0 -> throw IOException("binary missing")
          1 -> FakeShellClient(onLoad = { Futures.immediateFailedFuture(IOException("invalid trace")) })
          else -> FakeShellClient()
        }
      }

    // 1. traceId == 0 -> QUERY_ERROR, returns false, zero spawns.
    assertThat(service.loadTrace(0L, traceFile, ideServices)).isFalse()
    assertThat(tracker.traceProcessorManagerMetrics).isEmpty()
    assertThat(tracker.traceProcessorQueryMetrics.last().first).isEqualTo(AndroidProfilerEvent.Type.TPD_QUERY_LOAD_TRACE)
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.QUERY_ERROR)

    // 2. Spawn failure -> spawn(false) + QUERY_FAILED + throws RuntimeException.
    assertThrows(RuntimeException::class.java) { service.loadTrace(-42L, traceFile, ideServices) }
    assertThat(tracker.traceProcessorManagerMetrics.last().first).isFalse()
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.QUERY_FAILED)
    assertThat(tracker.traceProcessorQueryMetrics.last().second.traceSizeBytes).isEqualTo(128L)

    // 3. Load rejection -> spawn(true) + QUERY_ERROR + returns false.
    assertThat(service.loadTrace(-42L, traceFile, ideServices)).isFalse()
    assertThat(tracker.traceProcessorManagerMetrics.last().first).isTrue()
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.QUERY_ERROR)

    // 4. Negative traceId (e.g. System.nanoTime()) loads cleanly -> OK.
    assertThat(service.loadTrace(-42L, traceFile, ideServices)).isTrue()
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.OK)
  }

  @Test
  fun `loadHeapDumpData tracks OK, QUERY_ERROR, and QUERY_FAILED analytics`() {
    val traceFile = tempFolder.newFile("heap-analytics.hprof")
    val ideServices = FakeIdeProfilerServices()
    val tracker = ideServices.featureTracker as FakeFeatureTracker
    val queryMode = AtomicInteger(0)

    val (service, _) =
      createTestShellService(disposableRule.disposable) { _ ->
        FakeShellClient(
          onQuery = { sql ->
            when {
              sql.contains("heap_graph_class") && queryMode.get() == 1 ->
                Futures.immediateFailedFuture(QueryFailedException("bad sql"))
              sql.contains("heap_graph_class") && queryMode.get() == 2 ->
                Futures.immediateFailedFuture(IOException("pipe broke"))
              else -> Futures.immediateFuture(QueryEngine.Result.EMPTY)
            }
          }
        )
      }
    assertThat(service.loadTrace(30L, traceFile, ideServices)).isTrue()

    assertThat(service.loadHeapDumpData(30L, ideServices)).isEqualTo(HeapDumpResult.getDefaultInstance())
    assertThat(tracker.traceProcessorQueryMetrics.last().first).isEqualTo(AndroidProfilerEvent.Type.TPD_QUERY_LOAD_HEAP_DUMP_DATA)
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.OK)

    queryMode.set(1)
    assertThat(service.loadHeapDumpData(30L, ideServices)).isEqualTo(HeapDumpResult.getDefaultInstance())
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.QUERY_ERROR)

    queryMode.set(2)
    assertThrows(RuntimeException::class.java) { service.loadHeapDumpData(30L, ideServices) }
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.QUERY_FAILED)
  }

  @Test
  fun `getPrimitiveFields avoids chunked array blob RPCs when pre-query finds no arrays`() {
    val traceFile = tempFolder.newFile("nonarrays.hprof")
    val queries = mutableListOf<String>()
    val ideServices = FakeIdeProfilerServices()
    val (service, _) =
      createTestShellService(disposableRule.disposable) { _ ->
        FakeShellClient(
          onQuery = { sql ->
            queries.add(sql)
            Futures.immediateFuture(QueryEngine.Result.EMPTY)
          }
        )
      }

    assertThat(service.loadTrace(20L, traceFile, ideServices)).isTrue()
    val twentyNonArrayIds = (1L..20L).toList()
    assertThat(service.getPrimitiveFields(20L, twentyNonArrayIds, ideServices))
      .isEqualTo(GetPrimitiveFieldsResult.getDefaultInstance())

    // 1 scalar query + 1 lightweight array-ID pre-query; zero base64_encode blob queries.
    assertThat(queries).hasSize(2)
    assertThat(queries.none { it.contains("base64_encode") }).isTrue()
  }

  @Test
  fun `Error thrown during query propagates unwrapped out of runQueryOrDefault and closes session`() {
    val traceFile = tempFolder.newFile("query-oom.hprof")
    val ideServices = FakeIdeProfilerServices()
    val clients = mutableListOf<FakeShellClient>()
    val (service, _) =
      createTestShellService(disposableRule.disposable) { _ ->
        FakeShellClient(onQuery = { Futures.immediateFailedFuture(OutOfMemoryError("simulated OOM")) }).also(clients::add)
      }

    assertThat(service.loadTrace(23L, traceFile, ideServices)).isTrue()

    assertThrows(OutOfMemoryError::class.java) {
      service.getInstances(23L, HeapDumpInstancesParameters.getDefaultInstance(), ideServices)
    }
    assertThat(clients.single().closed).isTrue()
  }

  @Test
  fun `on-demand heap dump methods swallow unloaded errors and short-circuit empty inputs`() {
    val ideServices = FakeIdeProfilerServices()
    val spawnCount = AtomicInteger(0)
    val (service, _) =
      createTestShellService(disposableRule.disposable) { _ ->
        spawnCount.incrementAndGet()
        FakeShellClient()
      }

    assertThat(service.getInstances(9999L, HeapDumpInstancesParameters.getDefaultInstance(), ideServices))
      .isEqualTo(HeapDumpInstancesResult.getDefaultInstance())
    assertThat(service.getInstancesForClasses(9999L, emptyList(), ideServices))
      .isEqualTo(HeapDumpInstancesResult.getDefaultInstance())
    assertThat(service.getPrimitiveFields(9999L, emptyList(), ideServices))
      .isEqualTo(GetPrimitiveFieldsResult.getDefaultInstance())
    assertThat(service.getReferences(9999L, listOf(1L), fetchForward = false, fetchReverse = false, ideServices))
      .isEqualTo(GetReferencesResult.getDefaultInstance())
    assertThat(spawnCount.get()).isEqualTo(0)
  }

  @Test
  fun `cancelled query future fails as transport error while caller CancellationException propagates`() {
    val traceFile = tempFolder.newFile("cancel-service.hprof")
    val ideServices = FakeIdeProfilerServices()
    val tracker = ideServices.featureTracker as FakeFeatureTracker
    val queryAttempts = AtomicInteger(0)
    val queryMode = AtomicInteger(0)

    val (service, _) =
      createTestShellService(disposableRule.disposable) { _ ->
        FakeShellClient(
          onQuery = { _ ->
            queryAttempts.incrementAndGet()
            when (queryMode.get()) {
              1 -> throw CancellationException("caller cancelled")
              else -> Futures.immediateCancelledFuture()
            }
          }
        )
      }

    // 1. Cancelled ListenableFuture (closed shell) records QUERY_FAILED without retrying in loadHeapDumpData.
    assertThat(service.loadTrace(60L, traceFile, ideServices)).isTrue()
    assertThrows(RuntimeException::class.java) { service.loadHeapDumpData(60L, ideServices) }
    assertThat(queryAttempts.get()).isEqualTo(1)
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.QUERY_FAILED)

    // 2. Cancelled ListenableFuture returns empty in runQueryOrDefault without leaking CancellationException.
    assertThat(service.loadTrace(62L, traceFile, ideServices)).isTrue()
    assertThat(service.getInstances(62L, HeapDumpInstancesParameters.getDefaultInstance(), ideServices))
      .isEqualTo(HeapDumpInstancesResult.getDefaultInstance())

    // 3. Caller CancellationException propagates out of loadHeapDumpData and runQueryOrDefault without recording QUERY_FAILED.
    assertThat(service.loadTrace(63L, traceFile, ideServices)).isTrue()
    val metricsBefore = tracker.traceProcessorQueryMetrics.size
    queryMode.set(1)
    assertThrows(CancellationException::class.java) { service.loadHeapDumpData(63L, ideServices) }
    assertThat(tracker.traceProcessorQueryMetrics).hasSize(metricsBefore)
    assertThrows(CancellationException::class.java) {
      service.getInstances(63L, HeapDumpInstancesParameters.getDefaultInstance(), ideServices)
    }

    // 4. Caller CancellationException propagates out of loadTrace without recording QUERY_FAILED.
    val (cancellingService, _) =
      createTestShellService(disposableRule.disposable) { _ -> throw CancellationException("caller cancelled") }
    assertThrows(CancellationException::class.java) { cancellingService.loadTrace(61L, traceFile, ideServices) }
    assertThat(tracker.traceProcessorQueryMetrics).hasSize(metricsBefore)
  }

  @Test
  fun `InterruptedException restores interrupt flag and throws ProcessCanceledException without recording failure`() {
    val traceFile = tempFolder.newFile("interrupt-service.hprof")
    val ideServices = FakeIdeProfilerServices()
    val tracker = ideServices.featureTracker as FakeFeatureTracker
    val loadPending = AtomicInteger(0)

    val (service, manager) =
      createTestShellService(disposableRule.disposable) { _ ->
        FakeShellClient(
          onLoad = {
            if (loadPending.get() == 1) {
              Thread.currentThread().interrupt()
              SettableFuture.create()
            } else {
              Futures.immediateFuture(FakeCapture)
            }
          },
          onQuery = { SettableFuture.create() },
        )
      }

    try {
      // 1. Pre-interrupted loadTrace fails fast without leaving an orphaned session behind.
      Thread.currentThread().interrupt()
      val prePce = assertThrows(ProcessCanceledException::class.java) { service.loadTrace(69L, traceFile, ideServices) }
      assertThat(prePce.cause).isInstanceOf(InterruptedException::class.java)
      assertThat(Thread.interrupted()).isTrue()
      assertThrows(TraceNotLoadedException::class.java) { manager.execute(69L) { _, _ -> "never" } }

      // 2. loadTrace interrupted while waiting for loadCapture future.
      loadPending.set(1)
      val loadPce = assertThrows(ProcessCanceledException::class.java) { service.loadTrace(70L, traceFile, ideServices) }
      assertThat(loadPce.cause).isInstanceOf(InterruptedException::class.java)
      assertThat(Thread.interrupted()).isTrue()
      assertThat(tracker.traceProcessorQueryMetrics).isEmpty()

      // Load cleanly for query interruption checks.
      loadPending.set(0)
      assertThat(service.loadTrace(71L, traceFile, ideServices)).isTrue()
      val metricsAfterLoad = tracker.traceProcessorQueryMetrics.size

      // 3. loadHeapDumpData interrupted while waiting for query.
      Thread.currentThread().interrupt()
      val heapPce = assertThrows(ProcessCanceledException::class.java) { service.loadHeapDumpData(71L, ideServices) }
      assertThat(heapPce.cause).isInstanceOf(InterruptedException::class.java)
      assertThat(Thread.interrupted()).isTrue()
      assertThat(tracker.traceProcessorQueryMetrics).hasSize(metricsAfterLoad)

      // 4. runQueryOrDefault interrupted while waiting for query (must not silently return empty).
      Thread.currentThread().interrupt()
      val onDemandPce =
        assertThrows(ProcessCanceledException::class.java) {
          service.getInstances(71L, HeapDumpInstancesParameters.getDefaultInstance(), ideServices)
        }
      assertThat(onDemandPce.cause).isInstanceOf(InterruptedException::class.java)
      assertThat(Thread.interrupted()).isTrue()
    } finally {
      Thread.interrupted()
    }
  }

  @Test
  fun `loadNativeMemoryData populates memorySet and tracks OK query and method timings`() {
    val traceFile = tempFolder.newFile("native-ok.heapprofd")
    val ideServices = FakeIdeProfilerServices()
    val tracker = ideServices.featureTracker as FakeFeatureTracker

    val callsiteRows = TableQueryResult(listOf("id", "parent_id", "frame_id"), listOf(listOf(1L, null, 1L)))
    val frameRows =
      TableQueryResult(
        listOf("id", "name", "module", "source_file", "line_number"),
        listOf(listOf(1L, "malloc", "/lib/libc.so", null, null)),
      )
    val allocRows = TableQueryResult(listOf("ts", "count", "size", "callsite_id"), listOf(listOf(100L, 2L, 64L, 1L)))

    val (service, _) =
      createTestShellService(disposableRule.disposable) { _ ->
        FakeShellClient(
          onQuery = { query ->
            when (query) {
              NativeAllocationShellQueries.CALLSITE_SQL -> Futures.immediateFuture(callsiteRows)
              NativeAllocationShellQueries.FRAMES_SQL -> Futures.immediateFuture(frameRows)
              else -> Futures.immediateFuture(allocRows)
            }
          }
        )
      }

    assertThat(service.loadTrace(50L, traceFile, ideServices)).isTrue()
    val heapSet = NativeMemoryHeapSet(FakeCaptureObject.Builder().build())
    service.loadNativeMemoryData(50L, "arm64", heapSet, ideServices)

    assertThat(heapSet.deltaAllocationCount).isEqualTo(2)
    assertThat(heapSet.allocationSize).isEqualTo(64)
    val okMetric = tracker.traceProcessorQueryMetrics.last()
    assertThat(okMetric.first).isEqualTo(AndroidProfilerEvent.Type.TPD_QUERY_LOAD_MEMORY_DATA)
    assertThat(okMetric.second.queryStatus).isEqualTo(QueryReturnStatus.OK)
    assertThat(okMetric.second.methodDurationMs).isGreaterThan(okMetric.second.grpcQueryDurationMs)
  }

  @Test
  fun `loadNativeMemoryData tracks QUERY_ERROR and leaves memorySet untouched on SQL error`() {
    val traceFile = tempFolder.newFile("native-sql-err.heapprofd")
    val ideServices = FakeIdeProfilerServices()
    val tracker = ideServices.featureTracker as FakeFeatureTracker
    val (service, _) =
      createTestShellService(disposableRule.disposable) { _ ->
        FakeShellClient(onQuery = { Futures.immediateFailedFuture(QueryFailedException("bad sql")) })
      }

    assertThat(service.loadTrace(51L, traceFile, ideServices)).isTrue()
    val heapSet = NativeMemoryHeapSet(FakeCaptureObject.Builder().build())
    service.loadNativeMemoryData(51L, "arm64", heapSet, ideServices)

    assertThat(heapSet.instancesCount).isEqualTo(0)
    assertThat(tracker.traceProcessorQueryMetrics.last().first).isEqualTo(AndroidProfilerEvent.Type.TPD_QUERY_LOAD_MEMORY_DATA)
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.QUERY_ERROR)
  }

  @Test
  fun `loadNativeMemoryData tracks QUERY_FAILED and throws RuntimeException on transport failure`() {
    val traceFile = tempFolder.newFile("native-io-err.heapprofd")
    val ideServices = FakeIdeProfilerServices()
    val tracker = ideServices.featureTracker as FakeFeatureTracker
    val (service, _) =
      createTestShellService(disposableRule.disposable) { _ ->
        FakeShellClient(onQuery = { Futures.immediateFailedFuture(IOException("pipe broke")) })
      }

    assertThat(service.loadTrace(52L, traceFile, ideServices)).isTrue()
    assertThrows(RuntimeException::class.java) {
      service.loadNativeMemoryData(52L, "arm64", NativeMemoryHeapSet(FakeCaptureObject.Builder().build()), ideServices)
    }
    assertThat(tracker.traceProcessorQueryMetrics.last().first).isEqualTo(AndroidProfilerEvent.Type.TPD_QUERY_LOAD_MEMORY_DATA)
    assertThat(tracker.traceProcessorQueryMetrics.last().second.queryStatus).isEqualTo(QueryReturnStatus.QUERY_FAILED)
  }

  @Test
  fun `System Trace methods throw UnsupportedOperationException`() {
    val ideServices = FakeIdeProfilerServices()
    val (service, _) = createTestShellService(disposableRule.disposable) { _ -> FakeShellClient() }

    val dummyProcess = ProcessModel(1, "app", emptyMap(), emptyMap())
    assertThrows(UnsupportedOperationException::class.java) { service.getProcessMetadata(1L, ideServices) }
    assertThrows(UnsupportedOperationException::class.java) {
      service.loadCpuData(1L, listOf(dummyProcess), dummyProcess, ideServices)
    }
    assertThrows(UnsupportedOperationException::class.java) {
      service.getTraceMetadata(1L, "android_sdk_version", ideServices)
    }
  }
}
