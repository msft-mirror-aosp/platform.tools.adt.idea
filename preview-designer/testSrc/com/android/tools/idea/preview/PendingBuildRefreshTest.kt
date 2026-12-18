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
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test

class PendingBuildRefreshTest {
  @Test
  fun isReadyForRefreshCoversAllRenderingBuildStatusVariants() {
    assertThat(PendingBuildRefresh.isReadyForRefresh(RenderingBuildStatus.NotReady)).isFalse()
    assertThat(PendingBuildRefresh.isReadyForRefresh(RenderingBuildStatus.NeedsBuild)).isFalse()
    assertThat(PendingBuildRefresh.isReadyForRefresh(RenderingBuildStatus.Building)).isFalse()
    assertThat(PendingBuildRefresh.isReadyForRefresh(RenderingBuildStatus.OutOfDate.Code)).isTrue()
    assertThat(PendingBuildRefresh.isReadyForRefresh(RenderingBuildStatus.OutOfDate.Resources)).isTrue()
    assertThat(PendingBuildRefresh.isReadyForRefresh(RenderingBuildStatus.Ready)).isTrue()
  }

  @Test
  fun deferUntilReadyCallsOnStillNotReadyWhenStatusIsNotReady() {
    val pendingBuildRefresh = PendingBuildRefresh()
    val stillNotReadyCalls = AtomicInteger(0)
    val readyCalls = AtomicInteger(0)

    pendingBuildRefresh.deferUntilReady(
      currentStatus = { RenderingBuildStatus.NeedsBuild },
      onStillNotReady = { stillNotReadyCalls.incrementAndGet() },
      onReady = { readyCalls.incrementAndGet() },
    )

    assertThat(stillNotReadyCalls.get()).isEqualTo(1)
    assertThat(readyCalls.get()).isEqualTo(0)
    assertThat(pendingBuildRefresh.isPending()).isTrue()
  }

  @Test
  fun deferUntilReadyConsumesAndCallsOnReadyWhenStatusBecomesReady() {
    val pendingBuildRefresh = PendingBuildRefresh()
    val stillNotReadyCalls = AtomicInteger(0)
    val readyCalls = AtomicInteger(0)

    pendingBuildRefresh.deferUntilReady(
      currentStatus = { RenderingBuildStatus.Ready },
      onStillNotReady = { stillNotReadyCalls.incrementAndGet() },
      onReady = { readyCalls.incrementAndGet() },
    )

    assertThat(stillNotReadyCalls.get()).isEqualTo(0)
    assertThat(readyCalls.get()).isEqualTo(1)
    assertThat(pendingBuildRefresh.isPending()).isFalse()
  }

  @Test
  fun deferUntilReadyDoesNotDuplicateOnReadyWhenAlreadyConsumedConcurrently() {
    val pendingBuildRefresh = PendingBuildRefresh()
    val stillNotReadyCalls = AtomicInteger(0)
    val readyCalls = AtomicInteger(0)

    pendingBuildRefresh.deferUntilReady(
      currentStatus = {
        assertThat(pendingBuildRefresh.consumeIfReady(RenderingBuildStatus.Ready)).isTrue()
        RenderingBuildStatus.Ready
      },
      onStillNotReady = { stillNotReadyCalls.incrementAndGet() },
      onReady = { readyCalls.incrementAndGet() },
    )

    assertThat(stillNotReadyCalls.get()).isEqualTo(0)
    assertThat(readyCalls.get()).isEqualTo(0)
    assertThat(pendingBuildRefresh.isPending()).isFalse()
  }

  @Test
  fun prepareRefreshReturnsDeferredWhenStatusIsNotReadyAndArmsPending() {
    for (status in listOf(RenderingBuildStatus.NotReady, RenderingBuildStatus.NeedsBuild, RenderingBuildStatus.Building)) {
      val refresh = PendingBuildRefresh()
      assertThat(refresh.prepareRefresh { status }).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
      assertThat(refresh.isPending()).isTrue()
    }
  }

  @Test
  fun prepareRefreshReturnsProceedOrProceedAndInvalidateWhenReady() {
    val idleRefresh = PendingBuildRefresh()
    assertThat(idleRefresh.prepareRefresh { RenderingBuildStatus.Ready }).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.PROCEED)
    assertThat(idleRefresh.isPending()).isFalse()

    val deferredRefresh = PendingBuildRefresh()
    assertThat(deferredRefresh.prepareRefresh { RenderingBuildStatus.NeedsBuild })
      .isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
    assertThat(deferredRefresh.isPending()).isTrue()

    assertThat(deferredRefresh.prepareRefresh { RenderingBuildStatus.Ready })
      .isEqualTo(PendingBuildRefresh.RefreshPreparationResult.PROCEED_AND_INVALIDATE)
    assertThat(deferredRefresh.isPending()).isFalse()
  }

  @Test
  fun prepareRefreshBlocksConcurrentConsumeIfReadyAndRecoversWhenStatusBecomesReady() {
    val refresh = PendingBuildRefresh()
    // Arm pending beforehand so consumeIfReady(Ready) would succeed if activeRefreshes were not suppressing it.
    assertThat(refresh.prepareRefresh { RenderingBuildStatus.NeedsBuild }).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
    assertThat(refresh.isPending()).isTrue()
    var readCount = 0

    val result = refresh.prepareRefresh {
      readCount++
      if (readCount == 1) {
        // Concurrent statusFlow.collect observer must not consume pending while prepareRefresh is active.
        assertThat(refresh.consumeIfReady(RenderingBuildStatus.Ready)).isFalse()
        RenderingBuildStatus.NeedsBuild
      } else {
        RenderingBuildStatus.Ready
      }
    }

    assertThat(result).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.PROCEED_AND_INVALIDATE)
    assertThat(readCount).isEqualTo(4)
    assertThat(refresh.isPending()).isFalse()
  }

  @Test
  fun prepareRefreshClaimsConcurrentDeferUntilReadyBeforeReturning() {
    val refresh = PendingBuildRefresh()
    // Pre-arm pending so prepareRefresh enters the second status read while activeRefreshes == 1.
    assertThat(refresh.prepareRefresh { RenderingBuildStatus.NeedsBuild }).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
    var readCount = 0

    val result = refresh.prepareRefresh {
      readCount++
      if (readCount == 2) {
        // Simulate smartModeFlow calling deferUntilReady after pending was consumed while activeRefreshes == 1,
        // followed by statusFlow.collect dropping Ready because activeRefreshes > 0.
        var deferReads = 0
        refresh.deferUntilReady(
          currentStatus = {
            deferReads++
            RenderingBuildStatus.NeedsBuild
          },
          onStillNotReady = {},
          onReady = {},
        )
        assertThat(deferReads).isEqualTo(1)
        assertThat(refresh.consumeIfReady(RenderingBuildStatus.Ready)).isFalse()
      }
      RenderingBuildStatus.Ready
    }

    assertThat(result).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.PROCEED_AND_INVALIDATE)
    assertThat(readCount).isEqualTo(5)
    assertThat(refresh.isPending()).isFalse()
  }

  @Test
  fun prepareRefreshRestoresPendingWhenStatusFlipsBackToNeedsBuildWhileConsuming() {
    val refresh = PendingBuildRefresh()
    assertThat(refresh.prepareRefresh { RenderingBuildStatus.NeedsBuild }).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
    var readCount = 0

    val result = refresh.prepareRefresh {
      readCount++
      if (readCount == 1) RenderingBuildStatus.Ready else RenderingBuildStatus.NeedsBuild
    }

    assertThat(result).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
    assertThat(readCount).isEqualTo(3)
    assertThat(refresh.isPending()).isTrue()
  }

  @Test
  fun prepareRefreshProceedsAndInvalidatesWhenStatusFlipsReadyNeedsBuildReady() {
    val refresh = PendingBuildRefresh()
    assertThat(refresh.prepareRefresh { RenderingBuildStatus.NeedsBuild }).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
    var readCount = 0

    val result = refresh.prepareRefresh {
      readCount++
      when (readCount) {
        1 -> RenderingBuildStatus.Ready
        2 -> RenderingBuildStatus.NeedsBuild
        else -> RenderingBuildStatus.Ready
      }
    }

    assertThat(result).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.PROCEED_AND_INVALIDATE)
    assertThat(readCount).isEqualTo(5)
    assertThat(refresh.isPending()).isFalse()
  }

  @Test
  fun consumeIfReadyIsIdempotentAndRequiresReadyStatus() {
    val pendingBuildRefresh = PendingBuildRefresh()
    assertThat(pendingBuildRefresh.consumeIfReady(RenderingBuildStatus.Ready)).isFalse()

    assertThat(pendingBuildRefresh.prepareRefresh { RenderingBuildStatus.NeedsBuild })
      .isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
    assertThat(pendingBuildRefresh.consumeIfReady(RenderingBuildStatus.NotReady)).isFalse()
    assertThat(pendingBuildRefresh.consumeIfReady(RenderingBuildStatus.NeedsBuild)).isFalse()
    assertThat(pendingBuildRefresh.consumeIfReady(RenderingBuildStatus.Building)).isFalse()
    assertThat(pendingBuildRefresh.isPending()).isTrue()

    assertThat(pendingBuildRefresh.consumeIfReady(RenderingBuildStatus.OutOfDate.Code)).isTrue()
    assertThat(pendingBuildRefresh.isPending()).isFalse()
    assertThat(pendingBuildRefresh.consumeIfReady(RenderingBuildStatus.Ready)).isFalse()
    assertThat(pendingBuildRefresh.consumeIfReady(RenderingBuildStatus.OutOfDate.Resources)).isFalse()

    assertThat(pendingBuildRefresh.prepareRefresh { RenderingBuildStatus.NeedsBuild })
      .isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
    pendingBuildRefresh.clearForTest()
    assertThat(pendingBuildRefresh.isPending()).isFalse()
  }

  @Test
  fun clearForTestAndMarkPendingForTestPreserveActiveRefreshCount() {
    val refresh = PendingBuildRefresh()
    var readCount = 0

    val result = refresh.prepareRefresh {
      readCount++
      if (readCount == 1) {
        refresh.markPendingForTest()
        assertThat(refresh.isPending()).isTrue()
        assertThat(refresh.consumeIfReady(RenderingBuildStatus.Ready)).isFalse()

        refresh.clearForTest()
        assertThat(refresh.isPending()).isFalse()

        refresh.markPendingForTest()
        assertThat(refresh.isPending()).isTrue()
        assertThat(refresh.consumeIfReady(RenderingBuildStatus.Ready)).isFalse()
      }
      RenderingBuildStatus.NeedsBuild
    }

    assertThat(result).isEqualTo(PendingBuildRefresh.RefreshPreparationResult.DEFERRED)
    assertThat(readCount).isEqualTo(2)
    assertThat(refresh.isPending()).isTrue()
    assertThat(refresh.consumeIfReady(RenderingBuildStatus.Ready)).isTrue()
    assertThat(refresh.isPending()).isFalse()
  }
}
