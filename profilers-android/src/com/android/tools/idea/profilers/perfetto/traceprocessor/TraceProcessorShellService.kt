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

import com.android.tools.idea.flags.StudioFlags
import com.android.tools.profiler.perfetto.proto.Memory.NativeAllocationContext
import com.android.tools.profiler.perfetto.proto.TraceProcessor.GetPrimitiveFieldsResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.GetReferencesResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.HeapDumpInstancesResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.HeapDumpResult
import com.android.tools.profiler.perfetto.proto.TraceProcessor.QueryParameters.HeapDumpInstancesParameters
import com.android.tools.profilers.IdeProfilerServices
import com.android.tools.profilers.cpu.systemtrace.ProcessModel
import com.android.tools.profilers.cpu.systemtrace.SystemTraceModelAdapter
import com.android.tools.profilers.memory.adapters.classifiers.NativeMemoryHeapSet
import com.android.tools.profilers.perfetto.traceprocessor.TraceProcessorService
import com.android.tools.sherlock.common.system.perfetto.query.QueryEngine
import com.android.tools.sherlock.common.system.perfetto.query.QueryFailedException
import com.android.tools.sherlock.common.system.server.Client
import com.android.tools.sherlock.common.system.server.TraceCapture
import com.android.tools.sherlock.common.system.utils.FeatureFlags
import com.google.common.annotations.VisibleForTesting
import com.google.common.base.Stopwatch
import com.google.common.base.Ticker
import com.google.wireless.android.sdk.stats.TraceProcessorDaemonQueryStats.QueryReturnStatus
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.Disposer
import com.intellij.util.application
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

/**
 * [TraceProcessorService] backed by Perfetto's stock `trace_processor_shell` (via the stdio [Client]) for Heap Dump and Native
 * Allocations.
 *
 * System Trace methods are unsupported; only memory profiling tasks are implemented here.
 */
@Service
class TraceProcessorShellService
@VisibleForTesting
internal constructor(
  private val ticker: Ticker,
  private val sessionManager: TraceProcessorShellSessionManager,
) : TraceProcessorService, Disposable {

  constructor() :
    this(
      Ticker.systemTicker(),
      TraceProcessorShellSessionManager(
        clockNanos = Ticker.systemTicker()::read,
        clientStarter = ::startProductionShellClient,
      ),
    )

  init {
    Disposer.register(this, sessionManager)
  }

  override fun loadTrace(traceId: Long, traceFile: File, ideProfilerServices: IdeProfilerServices): Boolean {
    val stopwatch = Stopwatch.createStarted(ticker)
    val traceSizeBytes = traceFile.length()
    fun recordLoad(status: QueryReturnStatus) {
      stopwatch.stop()
      val elapsedMs = stopwatch.elapsed(TimeUnit.MILLISECONDS)
      ideProfilerServices.featureTracker.trackTraceProcessorLoadTrace(status, elapsedMs, elapsedMs, traceSizeBytes)
    }

    LOGGER.info("TP Shell Service: Loading trace $traceId: ${traceFile.absolutePath}")
    val loaded =
      runServiceCall(
        onFailure = { e ->
          recordLoad(QueryReturnStatus.QUERY_FAILED)
          val message = "TP Shell Service: Failed to load trace $traceId: ${e.message}"
          LOGGER.warn(message)
          throw RuntimeException(message, e)
        }
      ) {
        sessionManager.loadTrace(traceId, traceFile) { ok, spawnMs ->
          ideProfilerServices.featureTracker.trackTraceProcessorDaemonSpawnAttempt(ok, spawnMs)
        }
      }

    recordLoad(if (loaded) QueryReturnStatus.OK else QueryReturnStatus.QUERY_ERROR)
    LOGGER.info(if (loaded) "TP Shell Service: Trace $traceId loaded." else "TP Shell Service: Error loading trace $traceId.")
    return loaded
  }

  override fun unloadTrace(traceId: Long) {
    sessionManager.unloadTrace(traceId)
  }

  override fun loadHeapDumpData(traceId: Long, ideProfilerServices: IdeProfilerServices): HeapDumpResult {
    return runTrackedQuery(
      traceId = traceId,
      label = "heap dump",
      trackMetric = ideProfilerServices.featureTracker::trackTraceProcessorHeapDumpData,
      onQueryError = HeapDumpResult::getDefaultInstance,
      fetch = { client, capture ->
        val classResult = querySync(client, capture, HeapDumpShellQueries.buildClassOverviewSql())
        val heapResult = querySync(client, capture, HeapDumpShellQueries.buildHeapOverviewSql())
        classResult to heapResult
      },
      process = { (classResult, heapResult) -> HeapDumpShellQueries.mapHeapDumpResult(classResult, heapResult) },
    )
  }

  override fun getInstances(
    traceId: Long,
    request: HeapDumpInstancesParameters,
    ideProfilerServices: IdeProfilerServices,
  ): HeapDumpInstancesResult {
    return runQueryOrDefault(
      traceId = traceId,
      actionName = "get instances",
      emptyValue = HeapDumpInstancesResult.getDefaultInstance(),
    ) { client, capture ->
      HeapDumpShellQueries.mapInstancesResult(querySync(client, capture, HeapDumpShellQueries.buildInstancesSql(request)))
    }
  }

  override fun getInstancesForClasses(
    traceId: Long,
    classNames: List<String>,
    ideProfilerServices: IdeProfilerServices,
  ): HeapDumpInstancesResult {
    if (classNames.isEmpty()) {
      return HeapDumpInstancesResult.getDefaultInstance()
    }
    return getInstances(traceId, HeapDumpInstancesParameters.newBuilder().addAllClassNames(classNames).build(), ideProfilerServices)
  }

  override fun getPrimitiveFields(
    traceId: Long,
    instanceIds: List<Long>,
    ideProfilerServices: IdeProfilerServices,
  ): GetPrimitiveFieldsResult {
    if (instanceIds.isEmpty()) {
      return GetPrimitiveFieldsResult.getDefaultInstance()
    }
    return runQueryOrDefault(
      traceId = traceId,
      actionName = "get primitive fields for ${instanceIds.size} instances",
      emptyValue = GetPrimitiveFieldsResult.getDefaultInstance(),
    ) { client, capture ->
      val distinctIds = instanceIds.distinct()
      val scalarResult = querySync(client, capture, HeapDumpShellQueries.buildPrimitiveFieldsSql(distinctIds))
      val arrayIds =
        // Small batches fit in one array-blob RPC directly, avoiding an extra pre-query round trip.
        if (distinctIds.size <= HeapDumpShellQueries.ARRAY_BLOB_CHUNK_SIZE) {
          distinctIds
        } else {
          HeapDumpShellQueries.mapInstanceIds(querySync(client, capture, HeapDumpShellQueries.buildPrimitiveArrayIdsSql(distinctIds)))
        }
      val arrayResults =
        arrayIds.chunked(HeapDumpShellQueries.ARRAY_BLOB_CHUNK_SIZE).asSequence().map { chunk ->
          querySync(client, capture, HeapDumpShellQueries.buildPrimitiveArraySql(chunk))
        }
      HeapDumpShellQueries.mapPrimitiveFieldsResult(scalarResult, arrayResults)
    }
  }

  override fun getReferences(
    traceId: Long,
    instanceIds: List<Long>,
    fetchForward: Boolean,
    fetchReverse: Boolean,
    ideProfilerServices: IdeProfilerServices,
  ): GetReferencesResult {
    if (instanceIds.isEmpty() || (!fetchForward && !fetchReverse)) {
      return GetReferencesResult.getDefaultInstance()
    }
    return runQueryOrDefault(
      traceId = traceId,
      actionName = "get references for ${instanceIds.size} instances",
      emptyValue = GetReferencesResult.getDefaultInstance(),
    ) { client, capture ->
      HeapDumpShellQueries.mapReferencesResult(
        querySync(client, capture, HeapDumpShellQueries.buildReferencesSql(instanceIds, fetchForward, fetchReverse))
      )
    }
  }

  // Unlike legacy TPD, trace_processor_shell does not run load-time native symbolization while opening
  // a trace; symbols are read from the file once embedded at recording time via traceconv (b/531691024).
  override fun loadNativeMemoryData(traceId: Long, abi: String, memorySet: NativeMemoryHeapSet, ideProfilerServices: IdeProfilerServices) {
    runTrackedQuery(
      traceId = traceId,
      label = "native memory",
      trackMetric = ideProfilerServices.featureTracker::trackTraceProcessorNativeMemoryData,
      onQueryError = {},
      fetch = { client, capture ->
        // Map each query result incrementally so only one PerfettoQueryResult is retained on the JVM heap at a time.
        val builder = NativeAllocationContext.newBuilder()
        NativeAllocationShellQueries.addCallsites(builder, querySync(client, capture, NativeAllocationShellQueries.CALLSITE_SQL))
        NativeAllocationShellQueries.addFrames(builder, querySync(client, capture, NativeAllocationShellQueries.FRAMES_SQL))
        NativeAllocationShellQueries.addAllocations(builder, querySync(client, capture, NativeAllocationShellQueries.ALLOCATIONS_SQL))
        builder.build()
      },
      process = { context ->
        // Perfetto's SQL demangle() handles all platforms (including Windows), so no external c++filt demangler is needed.
        HeapProfdConverter(memorySet, NO_OP_DEMANGLER).populateHeapSet(context)
      },
    )
  }

  override fun getProcessMetadata(traceId: Long, ideProfilerServices: IdeProfilerServices): List<ProcessModel> = unsupportedSystemTrace()

  override fun loadCpuData(
    traceId: Long,
    processes: List<ProcessModel>,
    selectedProcess: ProcessModel,
    ideProfilerServices: IdeProfilerServices,
  ): SystemTraceModelAdapter = unsupportedSystemTrace()

  override fun getTraceMetadata(traceId: Long, metadataName: String, ideProfilerServices: IdeProfilerServices): List<String> =
    unsupportedSystemTrace()

  /** Throws [UnsupportedOperationException] for System Trace methods that are not backed by `trace_processor_shell`. */
  private fun unsupportedSystemTrace(): Nothing =
    throw UnsupportedOperationException("System Trace is not supported by TraceProcessorShellService.")

  override fun dispose() {}

  /**
   * Runs [block] with unified cancellation and interrupt handling: propagates [CancellationException], restores the thread interrupt flag
   * and throws [ProcessCanceledException] on [InterruptedException], and delegates all other [Exception]s to [onFailure].
   */
  private inline fun <T> runServiceCall(onFailure: (Exception) -> T, block: () -> T): T =
    try {
      block()
    } catch (e: CancellationException) {
      throw e
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw ProcessCanceledException(e)
    } catch (e: Exception) {
      onFailure(e)
    }

  /**
   * Executes a tracked query (`fetch` inside [TraceProcessorShellSessionManager.execute], then `process` after stopping the query
   * stopwatch), recording query/method timings and [QueryReturnStatus] analytics.
   */
  private fun <R, T> runTrackedQuery(
    traceId: Long,
    label: String,
    trackMetric: (QueryReturnStatus, Long, Long) -> Unit,
    onQueryError: () -> T,
    fetch: (Client, TraceCapture) -> R,
    process: (R) -> T,
  ): T {
    val methodStopwatch = Stopwatch.createStarted(ticker)
    val queryStopwatch = Stopwatch.createStarted(ticker)
    fun recordMetric(status: QueryReturnStatus) {
      if (queryStopwatch.isRunning) queryStopwatch.stop()
      if (methodStopwatch.isRunning) methodStopwatch.stop()
      trackMetric(status, methodStopwatch.elapsed(TimeUnit.MILLISECONDS), queryStopwatch.elapsed(TimeUnit.MILLISECONDS))
    }

    LOGGER.info("TP Shell Service: Querying $label data for trace $traceId.")
    val result =
      runServiceCall(
        onFailure = { e ->
          if (e is QueryFailedException) {
            recordMetric(QueryReturnStatus.QUERY_ERROR)
            LOGGER.warn("TP Shell Service: Failed $label query for trace $traceId: ${e.error}")
            return onQueryError()
          }
          recordMetric(QueryReturnStatus.QUERY_FAILED)
          val message = "TP Shell Service: Failed to get $label data for trace $traceId: ${e.message}"
          LOGGER.warn(message)
          throw RuntimeException(message, e)
        }
      ) {
        val fetched = sessionManager.execute(traceId, fetch)
        queryStopwatch.stop()
        process(fetched)
      }

    recordMetric(QueryReturnStatus.OK)
    return result
  }

  /** Executes an on-demand Heap Dump query, logging errors and returning [emptyValue] on query/session failures. */
  private fun <T> runQueryOrDefault(
    traceId: Long,
    actionName: String,
    emptyValue: T,
    query: (Client, TraceCapture) -> T,
  ): T =
    runServiceCall(
      onFailure = { e ->
        when (e) {
          is QueryFailedException -> LOGGER.warn("TP Shell Service: Failed to $actionName - ${e.error}")
          is TraceNotLoadedException -> LOGGER.warn("TP Shell Service: Failed to $actionName - ${e.message}")
          else -> LOGGER.warn("TP Shell Service: Failed to $actionName - ${e.message}", e)
        }
        emptyValue
      }
    ) {
      sessionManager.execute(traceId, query)
    }

  /** Synchronously awaits a Perfetto SQL query future via [awaitShellResult]. */
  private fun querySync(client: Client, capture: TraceCapture, sql: String): QueryEngine.Result =
    client.perfettoQuery(capture, sql).awaitShellResult()

  companion object {
    private val LOGGER = Logger.getInstance(TraceProcessorShellService::class.java)
    private val NO_OP_DEMANGLER =
      object : NameDemangler {
        override fun demangleInplace(stackFrames: Collection<NameHolder>) {}
      }

    /** Returns `true` when memory tasks should route through `trace_processor_shell`. */
    @JvmStatic
    fun isEnabled(): Boolean = StudioFlags.PROFILER_TRACE_PROCESSOR_SHELL.get()

    /** Returns the application-level [TraceProcessorShellService] instance. */
    @JvmStatic
    fun getInstance(): TraceProcessorService = application.getService(TraceProcessorShellService::class.java)

    /** Verifies both Studio and `trace_processor_shell` feature flags are enabled before starting a production [Client]. */
    private fun startProductionShellClient(tracePath: String): Client {
      check(StudioFlags.PROFILER_TRACE_PROCESSOR_SHELL.get() && FeatureFlags.traceProcessorShellEnabled.get()) {
        "profiler.trace.processor.shell must be enabled before starting trace_processor_shell."
      }
      return Client.start(tracePath)
    }
  }
}
