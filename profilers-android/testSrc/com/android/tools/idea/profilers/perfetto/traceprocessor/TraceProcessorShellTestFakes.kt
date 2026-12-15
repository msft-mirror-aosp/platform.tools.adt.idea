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

import com.android.tools.sherlock.common.system.perfetto.query.QueryEngine
import com.android.tools.sherlock.common.system.server.Client
import com.android.tools.sherlock.common.system.server.TraceCapture
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import java.util.concurrent.TimeUnit

/** Table-backed [QueryEngine.Result] for unit-testing SQL row mappers without spawning `trace_processor_shell`. */
internal class TableQueryResult(
  override val columnNames: List<String>,
  private val rows: List<List<Any?>>,
) : QueryEngine.Result {
  override val numRows: Int
    get() = rows.size

  override fun isNull(row: Int, column: Int): Boolean = rows[row][column] == null

  override fun getLong(row: Int, column: Int, default: Long): Long = (rows[row][column] as? Number)?.toLong() ?: default

  override fun getDouble(row: Int, column: Int): Double = (rows[row][column] as? Number)?.toDouble() ?: 0.0

  override fun getString(row: Int, column: Int, default: String): String = rows[row][column]?.toString() ?: default

  override fun getValue(row: Int, column: Int): Any? = rows[row][column]
}

/** Lightweight [TraceCapture] sentinel used by [FakeShellClient]. */
internal object FakeCapture : TraceCapture

/** In-memory [Client] test double with customizable load, query, and close callbacks. */
internal class FakeShellClient(
  private val onLoad: (String) -> ListenableFuture<TraceCapture> = { Futures.immediateFuture(FakeCapture) },
  private val onQuery: (String) -> ListenableFuture<QueryEngine.Result> = { Futures.immediateFuture(QueryEngine.Result.EMPTY) },
  private val onClose: () -> Unit = {},
) : Client {
  @Volatile var closed = false

  override val isAlive: Boolean
    get() = !closed

  override fun loadCapture(path: String): ListenableFuture<TraceCapture> = onLoad(path)

  override suspend fun loadCaptureAwait(path: String): TraceCapture = loadCapture(path).get()

  override fun perfettoQuery(capture: TraceCapture, query: String): ListenableFuture<QueryEngine.Result> = onQuery(query)

  override fun close() {
    closed = true
    onClose()
  }
}

/** Creates a [TraceProcessorShellService] and its backing [TraceProcessorShellSessionManager] registered with [parentDisposable]. */
internal fun createTestShellService(
  parentDisposable: Disposable,
  clientStarter: (String) -> Client,
): Pair<TraceProcessorShellService, TraceProcessorShellSessionManager> {
  val manager = TraceProcessorShellSessionManager(clockNanos = { 1_000L }, clientStarter = clientStarter)
  val service = TraceProcessorShellService(FakeTicker(10, TimeUnit.MILLISECONDS), manager)
  Disposer.register(parentDisposable, service)
  return service to manager
}
