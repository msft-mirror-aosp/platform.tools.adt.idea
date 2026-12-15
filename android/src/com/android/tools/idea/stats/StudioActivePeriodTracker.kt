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
package com.android.tools.idea.stats

import com.android.tools.analytics.UsageTracker
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.EventKind
import com.google.wireless.android.sdk.stats.StudioActivePeriodEvent
import com.intellij.ide.IdleTracker
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.wm.IdeFrame
import com.intellij.util.concurrency.annotations.RequiresEdt
import java.awt.Window
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting

/**
 * Tracks periods during which Android Studio is in use and logs [StudioActivePeriodEvent]s.
 *
 * An active period starts with user activity (as defined by [IdleTracker]) and ends:
 * - one hour after it started (in which case the next active period starts immediately),
 * - when the user has been idle for 10 minutes (ending retroactively at the last user activity, so idle time of 10 minutes or more is
 *   excluded),
 * - when Studio shuts down in an orderly way.
 *
 * Time is accumulated into a pending buffer after the most recent user activity and is committed when user activity resumes within 10
 * minutes, or discarded if 10 minutes pass without user activity. Registered [Listener]s receive the exact same active time slices and
 * commit/discard/flush signals so per-project metrics (such as [ToolWindowTrackerService]) stay synchronized with the active period and its
 * [activePeriodIndex].
 *
 * All state mutations must occur on the EDT (or the test thread in unit tests).
 */
@Service(Service.Level.APP)
class StudioActivePeriodTracker(private val coroutineScope: CoroutineScope) {
  interface Listener {
    /** Whether this listener has uncommitted pending counters. */
    val hasPending: Boolean
      get() = true

    /** Called when a new active period starts after a time without one. Not called when an active period rolls over into the next one. */
    fun onActivePeriodStarted() {}

    /** Called when Studio accumulated [deltaMs] while it was the active application. */
    fun onActiveTime(deltaMs: Long)

    /** Commits pending counters accumulated since the last user activity. */
    fun onCommitPending()

    /** Discards pending counters accumulated since the last user activity (idle >= 10 minutes). */
    fun onDiscardPending()

    /** Logs and resets committed counters for [activePeriodIndex]. */
    fun onFlushCommitted(activePeriodIndex: Int)
  }

  private val listeners = LinkedHashSet<Listener>()
  private var started = false
  private var closed = false
  private var isAdvancing = false
  private var activityJob: Job? = null
  private var tickJob: Job? = null

  private var activePeriodIndex = 0
  private var inActivePeriod = false
  private var periodStartMs = 0L
  private var lastActivityMs = 0L
  private var lastTickMs = 0L
  private var wasAppActive = false
  private var committedActiveMs = 0L
  private var pendingActiveMs = 0L

  private var clockMillis: () -> Long = { System.nanoTime() / 1_000_000L }
  private var isApplicationActive: () -> Boolean = { ApplicationManager.getApplication().isActive }

  val isInActivePeriod: Boolean
    get() = inActivePeriod

  fun start() {
    val app = ApplicationManager.getApplication()
    if (app.isHeadlessEnvironment || app.isUnitTestMode) {
      return
    }
    val edtContext = Dispatchers.EDT + ModalityState.any().asContextElement()
    coroutineScope.launch(edtContext) {
      if (started || closed) return@launch
      started = true
      val connection = app.messageBus.connect(coroutineScope)
      connection.subscribe(
        ApplicationActivationListener.TOPIC,
        object : ApplicationActivationListener {
          override fun applicationActivated(ideFrame: IdeFrame) {
            onApplicationActivated()
          }

          override fun delayedApplicationDeactivated(ideFrame: Window) {
            onApplicationDeactivated()
          }
        },
      )
      activityJob =
        coroutineScope.launch(edtContext) {
          IdleTracker.getInstance().events.collect {
            runSafely("Error handling user activity") { onUserActivity() }
          }
        }
    }
  }

  @RequiresEdt
  fun registerListener(listener: Listener) {
    if (!closed) {
      // Distribute the time elapsed so far to the already registered listeners, so that it is not attributed to the new one.
      advanceTo(clockMillis())
    }
    listeners.add(listener)
  }

  /** Unregisters [listener] without flushing (used as a safety net on project disposal). */
  fun unregisterListener(listener: Listener) {
    val app = ApplicationManager.getApplication()
    if (app == null || app.isDispatchThread) {
      listeners.remove(listener)
    } else {
      app.invokeLater({ listeners.remove(listener) }, ModalityState.any())
    }
  }

  /**
   * Unregisters [listener] (for example when its project is closing) and flushes any committed counters under the current active period
   * index.
   */
  @RequiresEdt
  fun unregisterListenerAndFlush(listener: Listener) {
    if (closed) {
      listeners.remove(listener)
      return
    }
    val now = clockMillis()
    advanceTo(now)
    if (inActivePeriod) {
      commitPending()
    }
    if (listeners.remove(listener) && inActivePeriod) {
      notifyListener(listener) { it.onFlushCommitted(activePeriodIndex) }
    }
  }

  @RequiresEdt
  @VisibleForTesting
  internal fun onUserActivity() {
    if (closed) return
    val now = clockMillis()
    // Fast path during rapid input (e.g. typing): avoid iterating all tool windows on every keystroke,
    // while still committing any pending listener counts.
    if (
      inActivePeriod &&
        pendingActiveMs == 0L &&
        now - lastTickMs < MIN_ACTIVITY_UPDATE_INTERVAL_MS &&
        now - lastActivityMs < IDLE_TIMEOUT_MS &&
        now - periodStartMs < ACTIVE_PERIOD_DURATION_MS
    ) {
      lastActivityMs = now
      if (hasPendingListeners()) {
        commitPending()
      }
      return
    }
    advanceTo(now)
    if (!inActivePeriod) {
      inActivePeriod = true
      periodStartMs = now
      lastActivityMs = now
      lastTickMs = now
      wasAppActive = isApplicationActive()
      startTickLoopIfNeeded()
      notifyListeners { it.onActivePeriodStarted() }
    } else {
      lastActivityMs = now
      commitPending()
      if (now - periodStartMs >= ACTIVE_PERIOD_DURATION_MS) {
        rollOverPeriod(now)
      }
    }
  }

  @RequiresEdt
  internal fun onTick() {
    advanceTo(clockMillis())
  }

  @RequiresEdt
  @VisibleForTesting
  internal fun onApplicationActivated() {
    val now = clockMillis()
    advanceTo(now)
    wasAppActive = true
  }

  @RequiresEdt
  @VisibleForTesting
  internal fun onApplicationDeactivated() {
    val now = clockMillis()
    advanceTo(now)
    wasAppActive = false
  }

  @RequiresEdt
  fun onAppWillBeClosed() {
    if (closed) return
    closed = true
    activityJob?.cancel()
    activityJob = null
    val now = clockMillis()
    advanceTo(now)
    if (inActivePeriod) {
      commitPending()
      flushCommittedAndEndPeriod()
    }
  }

  private fun advanceTo(now: Long) {
    if (isAdvancing) return
    isAdvancing = true
    try {
      if (!inActivePeriod) {
        lastTickMs = now
        wasAppActive = isApplicationActive()
        return
      }
      if (now - lastActivityMs >= IDLE_TIMEOUT_MS) {
        discardPending()
        flushCommittedAndEndPeriod()
        lastTickMs = now
        wasAppActive = isApplicationActive()
        return
      }
      val deltaMs = (now - lastTickMs).coerceAtLeast(0L)
      lastTickMs = now
      if (wasAppActive && deltaMs > 0L) {
        pendingActiveMs += deltaMs
        notifyListeners { it.onActiveTime(deltaMs) }
      }
      wasAppActive = isApplicationActive()
    } finally {
      isAdvancing = false
    }
  }

  private fun hasPendingListeners(): Boolean {
    for (listener in listeners) {
      if (listener.hasPending) return true
    }
    return false
  }

  private fun commitPending() {
    committedActiveMs += pendingActiveMs
    pendingActiveMs = 0L
    notifyListeners { it.onCommitPending() }
  }

  private fun discardPending() {
    pendingActiveMs = 0L
    notifyListeners { it.onDiscardPending() }
  }

  private fun rollOverPeriod(now: Long) {
    periodStartMs = now
    flushCommitted()
  }

  private fun startTickLoopIfNeeded() {
    if (!started || tickJob?.isActive == true) return
    tickJob =
      coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
        while (inActivePeriod) {
          delay(SAMPLE_INTERVAL_MS.milliseconds)
          runSafely("Error handling active period tick") { onTick() }
        }
      }
  }

  private fun stopTickLoop() {
    tickJob?.cancel()
    tickJob = null
  }

  private fun flushCommittedAndEndPeriod() {
    inActivePeriod = false
    stopTickLoop()
    flushCommitted()
  }

  /**
   * Flushes the committed counters of the current active period. [activePeriodIndex] advances only if the period accumulated active time
   * and is therefore logged, so that the indices of the logged periods have no gaps. A period without active time has no listener events
   * logged under its index either, because listeners receive the same time slices, so the index can be reused by the next period.
   */
  private fun flushCommitted() {
    val activeMs = committedActiveMs
    committedActiveMs = 0L
    val periodIndex = activePeriodIndex
    if (activeMs > 0L) {
      activePeriodIndex++
    }
    try {
      notifyListeners { it.onFlushCommitted(periodIndex) }
    } finally {
      // Log the period even if notification of the listeners was interrupted, since its committed time has already been reset.
      if (activeMs > 0L) {
        val event = StudioActivePeriodEvent.newBuilder().setActivePeriodIndex(periodIndex).setActiveDurationMs(activeMs).build()
        UsageTracker.log(AndroidStudioEvent.newBuilder().setKind(EventKind.STUDIO_ACTIVE_PERIOD_EVENT).setStudioActivePeriodEvent(event))
      }
    }
  }

  private inline fun notifyListeners(action: (Listener) -> Unit) {
    for (listener in listeners.toList()) {
      notifyListener(listener, action)
    }
  }

  /**
   * Notifies [listener], isolating the tracker and the other listeners from its failures. A cancellation thrown by the listener is
   * propagated only if the tracker itself is being cancelled; otherwise it would silently terminate the tracker's coroutines.
   */
  private inline fun notifyListener(listener: Listener, action: (Listener) -> Unit) {
    try {
      action(listener)
    } catch (t: Throwable) {
      if (t is CancellationException || t is ControlFlowException) {
        if (!coroutineScope.isActive) throw t
        // Control-flow exceptions must not be passed to the logger.
        thisLogger().warn("StudioActivePeriodTracker listener was cancelled: ${t.javaClass.name}: ${t.message}")
      } else {
        thisLogger().error("Error notifying StudioActivePeriodTracker listener", t)
      }
    }
  }

  private inline fun runSafely(message: String, action: () -> Unit) {
    try {
      action()
    } catch (e: CancellationException) {
      throw e
    } catch (t: Throwable) {
      if (t is ControlFlowException) throw t
      thisLogger().error(message, t)
    }
  }

  @TestOnly
  fun setClockForTest(clock: () -> Long) {
    clockMillis = clock
  }

  @TestOnly
  fun setApplicationActiveForTest(provider: () -> Boolean) {
    isApplicationActive = provider
  }

  companion object {
    internal const val ACTIVE_PERIOD_DURATION_MS = 60L * 60L * 1000L
    internal const val IDLE_TIMEOUT_MS = 10L * 60L * 1000L
    internal const val SAMPLE_INTERVAL_MS = 5_000L
    private const val MIN_ACTIVITY_UPDATE_INTERVAL_MS = 1_000L

    @JvmStatic fun getInstance(): StudioActivePeriodTracker = service()
  }
}
