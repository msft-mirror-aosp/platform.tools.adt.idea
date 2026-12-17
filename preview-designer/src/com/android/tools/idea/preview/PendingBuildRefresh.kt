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
package com.android.tools.idea.preview

import com.android.tools.idea.editors.build.RenderingBuildStatus
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.jetbrains.annotations.TestOnly

/**
 * Coordinates a deferred preview refresh across build-status transitions using Dekker-style write-before-reread ordering, so concurrent
 * transitions to a ready [RenderingBuildStatus] cannot be missed between checking the status and recording a pending refresh.
 */
class PendingBuildRefresh {
  enum class RefreshPreparationResult {
    /** Build is not ready; the refresh was deferred until [RenderingBuildStatus] becomes ready. */
    DEFERRED,

    /** Build is ready; proceed with refresh without forcing invalidation. */
    PROCEED,

    /** Build is ready and a previously deferred refresh was consumed; caller must invalidate before reading elements. */
    PROCEED_AND_INVALIDATE,
  }

  private val pending = AtomicBoolean(false)
  private val activeRefreshes = AtomicInteger(0)

  /**
   * Arms the pending flag and re-reads [currentStatus] (write-before-reread ordering). Invokes [onStillNotReady] if [currentStatus] is
   * still not ready for refresh, or atomically consumes the pending flag and invokes [onReady] if it transitioned to a ready state and was
   * not already consumed concurrently.
   */
  fun deferUntilReady(currentStatus: () -> RenderingBuildStatus, onStillNotReady: () -> Unit, onReady: () -> Unit) {
    pending.set(true)
    if (!isReadyForRefresh(currentStatus())) {
      onStillNotReady()
    } else if (pending.getAndSet(false)) {
      onReady()
    }
  }

  /**
   * Coordinates an in-flight non-quality refresh against concurrent [consumeIfReady] observers.
   *
   * While checking [currentStatus] and consuming any prior deferred flag, [activeRefreshes] prevents [consumeIfReady] from triggering a
   * competing refresh that would cancel the active refresh job. If [currentStatus] is not ready, arms the pending flag before releasing
   * [activeRefreshes] and re-reading [currentStatus]; if the status transitioned to ready in the meantime, claims it and continues inline
   * with [RefreshPreparationResult.PROCEED_AND_INVALIDATE] instead of returning [RefreshPreparationResult.DEFERRED].
   */
  fun prepareRefresh(currentStatus: () -> RenderingBuildStatus): RefreshPreparationResult {
    var consumedPending = false
    while (true) {
      var isActiveRefresh = true
      activeRefreshes.incrementAndGet()
      try {
        if (isReadyForRefresh(currentStatus())) {
          if (pending.getAndSet(false)) {
            consumedPending = true
          }
          if (consumedPending && !isReadyForRefresh(currentStatus())) {
            pending.set(true)
            consumedPending = false
          } else {
            activeRefreshes.decrementAndGet()
            isActiveRefresh = false
            // Re-check after releasing activeRefreshes in case deferUntilReady ran concurrently
            // while consumeIfReady was suppressed.
            if (pending.get()) {
              if (!isReadyForRefresh(currentStatus())) {
                continue
              }
              if (pending.getAndSet(false)) {
                consumedPending = true
                continue
              }
            }
            return if (consumedPending) {
              RefreshPreparationResult.PROCEED_AND_INVALIDATE
            } else {
              RefreshPreparationResult.PROCEED
            }
          }
        }
        pending.set(true)
        activeRefreshes.decrementAndGet()
        isActiveRefresh = false
        if (isReadyForRefresh(currentStatus()) && pending.getAndSet(false)) {
          consumedPending = true
          continue
        }
        return RefreshPreparationResult.DEFERRED
      } finally {
        if (isActiveRefresh) {
          activeRefreshes.decrementAndGet()
        }
      }
    }
  }

  /**
   * Atomically consumes the pending flag and returns true if a refresh was pending, no non-quality refresh is currently inside
   * [prepareRefresh], and [status] is ready for refresh.
   */
  fun consumeIfReady(status: RenderingBuildStatus): Boolean =
    isReadyForRefresh(status) && activeRefreshes.get() == 0 && pending.getAndSet(false)

  @TestOnly fun isPending(): Boolean = pending.get()

  @TestOnly
  fun clearForTest() {
    pending.set(false)
  }

  companion object {
    /** Returns true when [status] indicates preview artifacts are in a renderable state and a refresh can proceed. */
    fun isReadyForRefresh(status: RenderingBuildStatus): Boolean =
      when (status) {
        RenderingBuildStatus.NotReady,
        RenderingBuildStatus.NeedsBuild,
        RenderingBuildStatus.Building -> false
        is RenderingBuildStatus.OutOfDate,
        RenderingBuildStatus.Ready -> true
      }
  }
}
