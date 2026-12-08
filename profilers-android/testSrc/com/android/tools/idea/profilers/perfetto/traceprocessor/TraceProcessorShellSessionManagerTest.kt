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

import com.android.tools.sherlock.common.system.perfetto.query.QueryFailedException
import com.android.tools.sherlock.common.system.server.Client
import com.android.tools.sherlock.common.system.server.TraceCapture
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DisposableRule
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TraceProcessorShellSessionManagerTest {
  @get:Rule val tempFolder = TemporaryFolder()
  @get:Rule val disposableRule = DisposableRule()

  private val fakeClockNanos = AtomicLong(1_000_000L)

  private fun createManager(clientStarter: (String) -> Client): TraceProcessorShellSessionManager =
    TraceProcessorShellSessionManager(clockNanos = fakeClockNanos::get, clientStarter = clientStarter).also {
      Disposer.register(disposableRule.disposable, it)
    }

  private fun createRecordingManager(): Pair<TraceProcessorShellSessionManager, MutableList<FakeShellClient>> {
    val clients = mutableListOf<FakeShellClient>()
    val manager = createManager { _ -> FakeShellClient().also(clients::add) }
    return manager to clients
  }

  private fun <T> startBackground(task: () -> T): CompletableFuture<T> {
    val future = CompletableFuture<T>()
    Thread {
        try {
          future.complete(task())
        } catch (t: Throwable) {
          future.completeExceptionally(t)
        }
      }
      .apply { isDaemon = true }
      .start()
    return future
  }

  @Test
  fun `loadTrace returns false for traceId 0 without spawning`() {
    val traceFile = tempFolder.newFile("zero.hprof")
    val (manager, clients) = createRecordingManager()

    assertThat(manager.loadTrace(0L, traceFile)).isFalse()
    assertThat(clients).isEmpty()
  }

  @Test
  fun `loadTrace replaces an existing session for the same traceId and closes the previous client`() {
    val fileA = tempFolder.newFile("a.hprof")
    val fileB = tempFolder.newFile("b.hprof")
    val (manager, clients) = createRecordingManager()

    assertThat(manager.loadTrace(42L, fileA)).isTrue()
    assertThat(clients).hasSize(1)
    assertThat(clients[0].closed).isFalse()

    assertThat(manager.loadTrace(42L, fileB)).isTrue()
    assertThat(clients).hasSize(2)
    assertThat(clients[0].closed).isTrue()
    assertThat(clients[1].closed).isFalse()
  }

  @Test
  fun `loadTrace returns false on rejected trace, closes client once, and removes session`() {
    val traceFile = tempFolder.newFile("corrupt.hprof")
    val closeCount = AtomicInteger(0)
    val spawnMetrics = mutableListOf<Boolean>()
    val manager = createManager { _ ->
      FakeShellClient(
        onLoad = { Futures.immediateFailedFuture(IOException("invalid trace")) },
        onClose = { closeCount.incrementAndGet() },
      )
    }

    assertThat(manager.loadTrace(10L, traceFile) { ok, _ -> spawnMetrics.add(ok) }).isFalse()
    assertThat(spawnMetrics).containsExactly(true)
    assertThat(closeCount.get()).isEqualTo(1)
    assertThrows(TraceNotLoadedException::class.java) { manager.execute(10L) { _, _ -> "never" } }
  }

  @Test
  fun `loadTrace records spawn failures and skips metrics on cancellation or interruption`() {
    val traceFile = tempFolder.newFile("spawn.hprof")
    val spawnMetrics = mutableListOf<Boolean>()
    var spawnAction: () -> Client = { throw IOException("binary missing") }
    val manager = createManager { _ -> spawnAction() }

    // 1. Spawn IOException records failed attempt.
    assertThrows(IOException::class.java) { manager.loadTrace(11L, traceFile) { ok, _ -> spawnMetrics.add(ok) } }
    assertThat(spawnMetrics).containsExactly(false)

    // 2. ProcessCanceledException propagates without recording spawn failure.
    spawnAction = { throw ProcessCanceledException() }
    assertThrows(ProcessCanceledException::class.java) { manager.loadTrace(11L, traceFile) { ok, _ -> spawnMetrics.add(ok) } }
    assertThat(spawnMetrics).hasSize(1)

    // 3. Pre-interrupted thread fails fast without spawning or recording spawn failure.
    spawnAction = { FakeShellClient() }
    try {
      Thread.currentThread().interrupt()
      assertThrows(InterruptedException::class.java) { manager.loadTrace(11L, traceFile) { ok, _ -> spawnMetrics.add(ok) } }
      assertThat(Thread.interrupted()).isTrue()
      assertThat(spawnMetrics).hasSize(1)
      assertThrows(TraceNotLoadedException::class.java) { manager.execute(11L) { _, _ -> "never" } }
    } finally {
      Thread.interrupted()
    }
  }

  @Test
  fun `execute rejects unloaded or still-loading sessions and runs against loaded sessions`() {
    val traceFile = tempFolder.newFile("loading.hprof")
    val loadStarted = CountDownLatch(1)
    val releaseLoad = SettableFuture.create<TraceCapture>()
    val manager = createManager { _ ->
      FakeShellClient(
        onLoad = {
          loadStarted.countDown()
          releaseLoad
        }
      )
    }

    assertThrows(TraceNotLoadedException::class.java) { manager.execute(12L) { _, _ -> "never" } }

    val pendingLoad = startBackground { manager.loadTrace(12L, traceFile) }
    assertThat(loadStarted.await(5, TimeUnit.SECONDS)).isTrue()
    assertThrows(TraceNotLoadedException::class.java) { manager.execute(12L) { _, _ -> "never" } }

    releaseLoad.set(FakeCapture)
    assertThat(pendingLoad.get(5, TimeUnit.SECONDS)).isTrue()
    assertThat(manager.execute(12L) { _, capture -> capture }).isSameAs(FakeCapture)
  }

  @Test
  fun `execute propagates non-transport failures and cancellations without closing healthy client`() {
    val traceFile = tempFolder.newFile("healthy.hprof")
    val (manager, clients) = createRecordingManager()
    assertThat(manager.loadTrace(13L, traceFile)).isTrue()

    assertThrows(QueryFailedException::class.java) {
      manager.execute(13L) { _, _ -> throw ExecutionException(QueryFailedException("no such table")) }
    }
    assertThrows(IllegalStateException::class.java) {
      manager.execute(13L) { _, _ -> throw IllegalStateException("mapping bug") }
    }
    assertThrows(ProcessCanceledException::class.java) {
      manager.execute(13L) { _, _ -> throw ProcessCanceledException() }
    }
    assertThrows(CancellationException::class.java) {
      manager.execute(13L) { _, _ -> throw CancellationException("coroutine cancelled") }
    }
    try {
      assertThrows(InterruptedException::class.java) {
        manager.execute(13L) { _, _ -> throw InterruptedException("interrupted") }
      }
      assertThat(Thread.interrupted()).isTrue()
    } finally {
      Thread.interrupted()
    }
    assertThat(clients[0].closed).isFalse()
  }

  @Test
  fun `execute closes and removes session on IOException or Error without retrying`() {
    val traceFile = tempFolder.newFile("fatal.hprof")
    val closeCounts = mutableListOf<AtomicInteger>()
    val manager = createManager { _ ->
      val count = AtomicInteger(0).also(closeCounts::add)
      FakeShellClient(onClose = { count.incrementAndGet() })
    }

    // 1. IOException closes client once and removes session.
    assertThat(manager.loadTrace(14L, traceFile)).isTrue()
    val ioAttempts = AtomicInteger(0)
    assertThrows(IOException::class.java) {
      manager.execute(14L) { _, _ ->
        ioAttempts.incrementAndGet()
        throw ExecutionException(IOException("broken pipe"))
      }
    }
    assertThat(ioAttempts.get()).isEqualTo(1)
    assertThat(closeCounts[0].get()).isEqualTo(1)
    assertThrows(TraceNotLoadedException::class.java) { manager.execute(14L) { _, _ -> "never" } }

    // 2. JVM Error closes client once and removes session.
    assertThat(manager.loadTrace(15L, traceFile)).isTrue()
    assertThrows(OutOfMemoryError::class.java) {
      manager.execute(15L) { _, _ -> throw OutOfMemoryError("mid-read OOM") }
    }
    assertThat(closeCounts[1].get()).isEqualTo(1)
    assertThrows(TraceNotLoadedException::class.java) { manager.execute(15L) { _, _ -> "never" } }
  }

  @Test
  fun `unloadTrace is repeatable, tolerates unknown IDs, and aborts an in-progress load closing client once`() {
    val traceFile = tempFolder.newFile("unload.hprof")
    val loadStarted = CountDownLatch(1)
    val closeCount = AtomicInteger(0)
    val loadFuture = SettableFuture.create<TraceCapture>()

    val manager = createManager { _ ->
      FakeShellClient(
        onLoad = {
          loadStarted.countDown()
          loadFuture
        },
        onClose = {
          closeCount.incrementAndGet()
          loadFuture.cancel(true)
        },
      )
    }

    manager.unloadTrace(999L)

    val pending = startBackground { manager.loadTrace(16L, traceFile) }
    assertThat(loadStarted.await(5, TimeUnit.SECONDS)).isTrue()

    manager.unloadTrace(16L)
    manager.unloadTrace(16L)

    val error = assertThrows(ExecutionException::class.java) { pending.get(5, TimeUnit.SECONDS) }
    assertThat(error.cause).isInstanceOf(TraceNotLoadedException::class.java)
    assertThat(closeCount.get()).isEqualTo(1)
  }

  @Test
  fun `unloadTrace during clientStarter closes unattached client once and aborts load`() {
    val traceFile = tempFolder.newFile("unload-pre-attach.hprof")
    val spawnEntered = CountDownLatch(1)
    val releaseSpawn = CountDownLatch(1)
    val closeCount = AtomicInteger(0)

    val manager = createManager { _ ->
      spawnEntered.countDown()
      assertThat(releaseSpawn.await(5, TimeUnit.SECONDS)).isTrue()
      FakeShellClient(onClose = { closeCount.incrementAndGet() })
    }

    val pending = startBackground { manager.loadTrace(17L, traceFile) }
    assertThat(spawnEntered.await(5, TimeUnit.SECONDS)).isTrue()

    manager.unloadTrace(17L)
    releaseSpawn.countDown()

    val error = assertThrows(ExecutionException::class.java) { pending.get(5, TimeUnit.SECONDS) }
    assertThat(error.cause).isInstanceOf(TraceNotLoadedException::class.java)
    assertThat(closeCount.get()).isEqualTo(1)
  }

  @Test
  fun `close error is suppressed by primary failure and propagates when loadTrace returns false`() {
    val traceFile = tempFolder.newFile("close-err.hprof")

    // 1. Fatal close error propagates when loadTrace rejects trace (no primary throwable).
    val rejectManager = createManager { _ ->
      FakeShellClient(
        onLoad = { Futures.immediateFailedFuture(IOException("invalid trace")) },
        onClose = { throw OutOfMemoryError("close oom") },
      )
    }
    assertThrows(OutOfMemoryError::class.java) { rejectManager.loadTrace(18L, traceFile) }

    // 2. Fatal close error is attached as suppressed when execute already has a primary failure.
    val execManager = createManager { _ -> FakeShellClient(onClose = { throw OutOfMemoryError("close oom") }) }
    assertThat(execManager.loadTrace(19L, traceFile)).isTrue()
    val ioError = assertThrows(IOException::class.java) { execManager.execute(19L) { _, _ -> throw IOException("pipe broke") } }
    assertThat(ioError.suppressed.map { it::class.java }).containsExactly(OutOfMemoryError::class.java)
  }

  @Test
  fun `dispose closes all sessions, propagates fatal close errors after closing remaining, and rejects new loads`() {
    val fileA = tempFolder.newFile("dispose-a.hprof")
    val fileB = tempFolder.newFile("dispose-b.hprof")
    val fileC = tempFolder.newFile("dispose-c.hprof")
    val clients = mutableListOf<FakeShellClient>()
    val manager =
      TraceProcessorShellSessionManager(
        clockNanos = fakeClockNanos::get,
        clientStarter = { path ->
          val closeError: Throwable? =
            when {
              path.endsWith("dispose-a.hprof") -> CancellationException("cancelled")
              path.endsWith("dispose-b.hprof") -> OutOfMemoryError("oom")
              else -> null
            }
          FakeShellClient(onClose = { closeError?.let { throw it } }).also(clients::add)
        },
      )

    assertThat(manager.loadTrace(51L, fileA)).isTrue()
    assertThat(manager.loadTrace(52L, fileB)).isTrue()
    assertThat(manager.loadTrace(53L, fileC)).isTrue()

    val thrown = assertThrows(Throwable::class.java) { manager.dispose() }
    assertThat(clients).hasSize(3)
    assertThat(clients.all { it.closed }).isTrue()
    val allErrors = listOf(thrown) + thrown.suppressed.toList()
    assertThat(allErrors.map { it::class.java }).containsExactly(CancellationException::class.java, OutOfMemoryError::class.java)

    assertThrows(IllegalStateException::class.java) { manager.loadTrace(54L, fileA) }
    assertThrows(IllegalStateException::class.java) { manager.loadTrace(0L, fileA) }
  }
}
