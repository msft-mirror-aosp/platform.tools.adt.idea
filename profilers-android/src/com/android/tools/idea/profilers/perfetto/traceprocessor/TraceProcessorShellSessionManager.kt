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

import com.android.tools.sherlock.common.system.server.Client
import com.android.tools.sherlock.common.system.server.TraceCapture
import com.google.common.util.concurrent.ListenableFuture
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Thrown when a query targets a trace ID that has not been loaded or has been unloaded. */
internal class TraceNotLoadedException(message: String) : IllegalStateException(message)

/**
 * Synchronously awaits a `trace_processor_shell` [ListenableFuture], translating closed-client future cancellations (`isCancelled == true`)
 * into [IOException] while propagating caller [CancellationException]s untouched.
 */
internal fun <T> ListenableFuture<T>.awaitShellResult(): T =
  try {
    get()
  } catch (e: CancellationException) {
    if (!isCancelled) throw e
    // Closing the shell client cancels its queued futures (e.g., unloadTrace or process exit), not caller cancellation.
    throw IOException("trace_processor_shell client was closed", e)
  }

/**
 * Manages one `trace_processor_shell` [Client] process per loaded `traceId`, tied 1:1 to [loadTrace] / [unloadTrace] and [dispose].
 *
 * [unloadTrace] is safe to call repeatedly, for unknown IDs, during an in-progress [loadTrace], and from another thread.
 */
internal class TraceProcessorShellSessionManager(
  private val clockNanos: () -> Long = System::nanoTime,
  private val clientStarter: (tracePath: String) -> Client,
) : Disposable {

  private class Session {
    // All mutable fields below are guarded by synchronized(this).
    var client: Client? = null
    var capture: TraceCapture? = null
    var closed: Boolean = false
  }

  private val lifecycleLock = Any()
  @Volatile private var disposed = false
  private val sessions = ConcurrentHashMap<Long, Session>()

  /**
   * Spawns a `trace_processor_shell` process and loads [traceFile] for [traceId], closing any previous session for the same ID.
   *
   * Returns `true` if loaded, `false` if `traceId == 0` or `trace_processor_shell` rejects the file, and throws if starting the shell
   * process fails, the caller is cancelled/interrupted, or the trace is unloaded/disposed during load.
   */
  fun loadTrace(
    traceId: Long,
    traceFile: File,
    onSpawnAttempt: (successful: Boolean, timeToSpawnMs: Long) -> Unit = { _, _ -> },
  ): Boolean {
    // 0L is the unset/invalid trace ID sentinel used by Profiler callers.
    if (traceId == 0L) {
      check(!disposed) { "TraceProcessorShellSessionManager has been disposed." }
      return false
    }
    if (Thread.currentThread().isInterrupted) {
      throw InterruptedException("Interrupted before loading trace $traceId.")
    }

    val (session, previous) =
      synchronized(lifecycleLock) {
        check(!disposed) { "TraceProcessorShellSessionManager has been disposed." }
        val created = Session()
        created to sessions.put(traceId, created)
      }

    var startedClient: Client? = null
    var attachedToSession = false
    var committed = false
    var primaryFailure: Throwable? = null
    try {
      previous?.let(::closeSession)
      synchronized(session) { checkSessionActive(session, "Trace $traceId was unloaded during load.") }
      val (client, spawnMs) = spawnClient(traceFile, onSpawnAttempt)
      startedClient = client
      synchronized(session) {
        checkSessionActive(session, "Trace $traceId was unloaded during load.")
        session.client = client
        attachedToSession = true
      }
      onSpawnAttempt(true, spawnMs)

      val capture = loadCapture(traceId, session, traceFile, client) ?: return false
      synchronized(session) {
        checkSessionActive(session, "Trace $traceId was unloaded during load.")
        session.capture = capture
      }
      committed = true
      return true
    } catch (t: Throwable) {
      primaryFailure = t
      throw t
    } finally {
      if (!committed) {
        val clientToClose =
          synchronized(session) {
            session.closed = true
            val attached = session.client
            session.client = null
            session.capture = null
            if (attachedToSession) attached else startedClient
          }
        sessions.remove(traceId, session)
        if (clientToClose != null) {
          try {
            closeQuietly(clientToClose)
          } catch (closeFailure: Throwable) {
            if (primaryFailure != null) {
              if (closeFailure !== primaryFailure) primaryFailure.addSuppressed(closeFailure)
            } else {
              throw closeFailure
            }
          }
        }
      }
    }
  }

  /**
   * Runs [block] against the loaded shell process for [traceId].
   *
   * Unwraps [ExecutionException], restores the interrupt flag on [InterruptedException], and closes/removes the session on [IOException]
   * or JVM [Error] so a dead process or desynchronized stdio stream is not reused.
   */
  fun <T> execute(traceId: Long, block: (client: Client, capture: TraceCapture) -> T): T {
    val session = sessions[traceId] ?: throw TraceNotLoadedException("Trace $traceId needs to be loaded before querying.")
    val (client, capture) =
      synchronized(session) {
        val activeClient = session.client
        val activeCapture = session.capture
        if (session.closed || disposed || activeClient == null || activeCapture == null) {
          throw TraceNotLoadedException("Trace $traceId needs to be loaded before querying.")
        }
        activeClient to activeCapture
      }

    try {
      return block(client, capture)
    } catch (t: Throwable) {
      val cause = unwrapExecutionException(t)
      when (cause) {
        is InterruptedException -> {
          Thread.currentThread().interrupt()
          throw cause
        }
        is IOException,
        is Error -> {
          if (sessions.remove(traceId, session)) {
            try {
              closeSession(session)
            } catch (closeFailure: Throwable) {
              if (closeFailure !== cause) cause.addSuppressed(closeFailure)
            }
          }
          throw cause
        }
        else -> throw cause
      }
    }
  }

  /** Unloads [traceId] and closes any active or in-progress shell process. Safe to repeat or call concurrently. */
  fun unloadTrace(traceId: Long) {
    sessions.remove(traceId)?.let(::closeSession)
  }

  /** Marks this manager disposed and closes all tracked shell sessions, propagating any fatal close error after closing all sessions. */
  override fun dispose() {
    val snapshot =
      synchronized(lifecycleLock) {
        disposed = true
        val active = sessions.values.toList()
        sessions.clear()
        active
      }
    var firstError: Throwable? = null
    for (session in snapshot) {
      try {
        closeSession(session)
      } catch (t: Throwable) {
        if (firstError == null) firstError = t else if (t !== firstError) firstError.addSuppressed(t)
      }
    }
    firstError?.let { throw it }
  }

  /** Invokes [clientStarter] and reports spawn failures via [onSpawnAttempt], skipping metrics on cancellation or interruption. */
  private fun spawnClient(
    traceFile: File,
    onSpawnAttempt: (successful: Boolean, timeToSpawnMs: Long) -> Unit,
  ): Pair<Client, Long> {
    val startNanos = clockNanos()
    val client =
      try {
        clientStarter(traceFile.absolutePath)
      } catch (e: CancellationException) {
        throw e
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw e
      } catch (e: Exception) {
        onSpawnAttempt(false, elapsedMsSince(startNanos))
        throw e
      }
    return client to elapsedMsSince(startNanos)
  }

  /**
   * Awaits `client.loadCapture(...)`, converting closed-client future cancellations to [IOException] and returning `null` if the active
   * shell process rejects the trace file.
   */
  private fun loadCapture(traceId: Long, session: Session, traceFile: File, client: Client): TraceCapture? {
    return try {
      client.loadCapture(traceFile.absolutePath).awaitShellResult()
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw e
    } catch (t: Throwable) {
      val cause = unwrapExecutionException(t)
      when (cause) {
        is CancellationException -> throw cause
        is IOException -> {
          if (synchronized(session) { session.closed || disposed }) {
            throw TraceNotLoadedException("Trace $traceId was unloaded during load.")
          }
          LOGGER.info("trace_processor_shell rejected trace $traceId (${traceFile.absolutePath}): ${cause.message}")
          null
        }
        else -> throw cause
      }
    }
  }

  /** Throws [TraceNotLoadedException] if [session] was closed or this manager is disposed. */
  private fun checkSessionActive(session: Session, message: String) {
    if (session.closed || disposed) {
      throw TraceNotLoadedException(message)
    }
  }

  /** Computes non-negative elapsed milliseconds since [startNanos] using [clockNanos]. */
  private fun elapsedMsSince(startNanos: Long): Long = TimeUnit.NANOSECONDS.toMillis(maxOf(0L, clockNanos() - startNanos))

  /** Marks [session] closed and closes its client if still attached. */
  private fun closeSession(session: Session) {
    val client =
      synchronized(session) {
        session.closed = true
        val active = session.client
        session.client = null
        session.capture = null
        active
      }
    client?.let(::closeQuietly)
  }

  /** Closes [client], logging non-cancellation [Exception]s while propagating [CancellationException] and JVM [Error]s. */
  private fun closeQuietly(client: Client) {
    try {
      client.close()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      LOGGER.warn("Error closing trace_processor_shell client", e)
    }
  }

  /** Unwraps a single [ExecutionException] layer to expose the underlying cause. */
  private fun unwrapExecutionException(t: Throwable): Throwable = if (t is ExecutionException) t.cause ?: t else t

  companion object {
    private val LOGGER = Logger.getInstance(TraceProcessorShellSessionManager::class.java)
  }
}
