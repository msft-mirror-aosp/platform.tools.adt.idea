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

  private val state = AtomicInteger(0)

  private fun setPending() {
    state.updateAndGet { it or PENDING_BIT }
  }

  private fun clearPending(): Boolean = (state.getAndUpdate { it and PENDING_BIT.inv() } and PENDING_BIT) != 0

  /**
   * Arms the pending flag and re-reads [currentStatus] (write-before-reread ordering). Invokes [onStillNotReady] if [currentStatus] is
   * still not ready for refresh, or atomically consumes the pending flag and invokes [onReady] if it transitioned to a ready state and was
   * not already consumed concurrently.
   */
  fun deferUntilReady(currentStatus: () -> RenderingBuildStatus, onStillNotReady: () -> Unit, onReady: () -> Unit) {
    setPending()
    if (!isReadyForRefresh(currentStatus())) {
      onStillNotReady()
    } else if (clearPending()) {
      onReady()
    }
  }

  /**
   * Coordinates an in-flight non-quality refresh against concurrent [consumeIfReady] observers.
   *
   * While checking [currentStatus] and consuming any prior deferred flag, the active refresh count encoded in [state] prevents
   * [consumeIfReady] from triggering a competing refresh that would cancel the active refresh job. If [currentStatus] is not ready, arms
   * the pending flag before releasing the active refresh count and re-reading [currentStatus]; if the status transitioned to ready in the
   * meantime, claims it and continues inline with [RefreshPreparationResult.PROCEED_AND_INVALIDATE] instead of returning
   * [RefreshPreparationResult.DEFERRED].
   */
  fun prepareRefresh(currentStatus: () -> RenderingBuildStatus): RefreshPreparationResult {
    var consumedPending = false
    while (true) {
      var isActiveRefresh = true
      state.addAndGet(ACTIVE_STEP)
      try {
        if (isReadyForRefresh(currentStatus())) {
          if (clearPending()) {
            consumedPending = true
          }
          if (consumedPending && !isReadyForRefresh(currentStatus())) {
            setPending()
            consumedPending = false
          } else {
            val stateAfterRelease = state.addAndGet(-ACTIVE_STEP)
            isActiveRefresh = false
            // Re-check after releasing the active refresh count in case deferUntilReady ran
            // concurrently while consumeIfReady was suppressed.
            if ((stateAfterRelease and PENDING_BIT) != 0) {
              if (!isReadyForRefresh(currentStatus())) {
                continue
              }
              if (clearPending()) {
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
        state.updateAndGet { (it - ACTIVE_STEP) or PENDING_BIT }
        isActiveRefresh = false
        if (isReadyForRefresh(currentStatus()) && clearPending()) {
          consumedPending = true
          continue
        }
        return RefreshPreparationResult.DEFERRED
      } finally {
        if (isActiveRefresh) {
          state.addAndGet(-ACTIVE_STEP)
        }
      }
    }
  }

  /**
   * Atomically consumes the pending flag and returns true if a refresh was pending, no non-quality refresh is currently inside
   * [prepareRefresh], and [status] is ready for refresh.
   */
  fun consumeIfReady(status: RenderingBuildStatus): Boolean = isReadyForRefresh(status) && state.compareAndSet(PENDING_BIT, 0)

  @TestOnly fun isPending(): Boolean = (state.get() and PENDING_BIT) != 0

  @TestOnly
  fun clearForTest() {
    clearPending()
  }

  @TestOnly
  fun markPendingForTest() {
    setPending()
  }

  companion object {
    private const val PENDING_BIT = 1
    private const val ACTIVE_STEP = 2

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
