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

import com.android.testutils.VirtualTimeScheduler
import com.android.tools.analytics.TestUsageTracker
import com.android.tools.analytics.UsageTracker
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.StudioActivePeriodEvent
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

@RunsInEdt
class StudioActivePeriodTrackerTest {
  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(ApplicationRule()).around(EdtRule())

  private lateinit var usageTracker: TestUsageTracker
  private lateinit var scope: CoroutineScope
  private lateinit var tracker: StudioActivePeriodTracker
  private var currentTimeMs = 0L
  private var appActive = true

  @Before
  fun setUp() {
    usageTracker = TestUsageTracker(VirtualTimeScheduler())
    UsageTracker.setWriterForTest(usageTracker)
    scope = CoroutineScope(SupervisorJob())
    currentTimeMs = 0L
    appActive = true
    tracker = StudioActivePeriodTracker(scope)
    tracker.setClockForTest { currentTimeMs }
    tracker.setApplicationActiveForTest { appActive }
  }

  @After
  fun tearDown() {
    scope.cancel()
    UsageTracker.cleanAfterTesting()
    usageTracker.close()
  }

  private fun activePeriodEvents(): List<StudioActivePeriodEvent> =
    usageTracker.usages
      .map { it.studioEvent }
      .filter { it.kind == AndroidStudioEvent.EventKind.STUDIO_ACTIVE_PERIOD_EVENT }
      .map { it.studioActivePeriodEvent }

  @Test
  fun testNoEventLoggedWithoutUserActivity() {
    currentTimeMs += 60_000L
    tracker.onTick()
    tracker.onAppWillBeClosed()
    assertThat(activePeriodEvents()).isEmpty()
  }

  @Test
  fun testZeroActiveDurationNotLogged() {
    appActive = false
    tracker.onUserActivity()
    currentTimeMs += 60_000L
    tracker.onUserActivity()
    tracker.onAppWillBeClosed()
    assertThat(activePeriodEvents()).isEmpty()
  }

  @Test
  fun testShortPauseWithinTenMinutesIsCommitted() {
    tracker.onUserActivity()
    currentTimeMs += 5 * 60_000L // 5 min pause (< 10 min) while Studio is active
    tracker.onTick()
    currentTimeMs += 1_000L
    tracker.onUserActivity()
    tracker.onAppWillBeClosed()

    val events = activePeriodEvents()
    assertThat(events).hasSize(1)
    assertThat(events[0].activePeriodIndex).isEqualTo(0)
    assertThat(events[0].activeDurationMs).isEqualTo(5 * 60_000L + 1_000L)
  }

  @Test
  fun testIdleTimeoutDiscardsPendingAndEndsPeriod() {
    // Work for 2 minutes.
    tracker.onUserActivity()
    currentTimeMs += 2 * 60_000L
    tracker.onUserActivity()

    // Leave Studio in foreground with no input for 10 minutes.
    currentTimeMs += 5 * 60_000L
    tracker.onTick()
    assertThat(activePeriodEvents()).isEmpty()

    currentTimeMs += 5 * 60_000L // 10 minutes since last user activity
    tracker.onTick()

    assertThat(tracker.isInActivePeriod).isFalse()
    val events = activePeriodEvents()
    assertThat(events).hasSize(1)
    assertThat(events[0].activePeriodIndex).isEqualTo(0)
    assertThat(events[0].activeDurationMs).isEqualTo(2 * 60_000L)

    // User returns after 20 minutes of idleness -> new active period with index 1.
    currentTimeMs += 10 * 60_000L
    tracker.onUserActivity()
    currentTimeMs += 30_000L
    tracker.onAppWillBeClosed()

    val allEvents = activePeriodEvents()
    assertThat(allEvents).hasSize(2)
    assertThat(allEvents[1].activePeriodIndex).isEqualTo(1)
    assertThat(allEvents[1].activeDurationMs).isEqualTo(30_000L)
  }

  @Test
  fun testBackgroundApplicationTimeIsExcluded() {
    tracker.onUserActivity()
    currentTimeMs += 60_000L
    tracker.onApplicationDeactivated()
    appActive = false

    // 4 minutes in another application (< 10 min idle threshold).
    currentTimeMs += 4 * 60_000L
    tracker.onTick()

    appActive = true
    tracker.onApplicationActivated()
    tracker.onUserActivity()
    currentTimeMs += 30_000L
    tracker.onAppWillBeClosed()

    val events = activePeriodEvents()
    assertThat(events).hasSize(1)
    assertThat(events[0].activeDurationMs).isEqualTo(90_000L)
  }

  private fun advanceWithActivity(totalMinutes: Int, stepMinutes: Int = 5) {
    var remaining = totalMinutes
    while (remaining > 0) {
      val step = minOf(stepMinutes, remaining)
      currentTimeMs += step * 60_000L
      tracker.onUserActivity()
      remaining -= step
    }
  }

  @Test
  fun testHourlyRolloverDeferredUntilUserActivity() {
    tracker.onUserActivity()
    // Active for 55 minutes with periodic activity.
    advanceWithActivity(55)

    // 5 minutes pass without activity -> hits the 1-hour mark, but rollover waits until pending
    // commits or discards.
    currentTimeMs += 5 * 60_000L
    tracker.onTick()
    assertThat(tracker.isInActivePeriod).isTrue()
    assertThat(activePeriodEvents()).isEmpty()

    // User returns 2 minutes later (total 7 min since last activity < 10 min) -> commits into
    // period 0 and rolls over to period 1.
    currentTimeMs += 2 * 60_000L
    tracker.onUserActivity()
    assertThat(activePeriodEvents()).hasSize(1)
    assertThat(activePeriodEvents()[0].activePeriodIndex).isEqualTo(0)
    assertThat(activePeriodEvents()[0].activeDurationMs).isEqualTo(62 * 60_000L)

    // Work 3 more minutes in period 1, then close Studio.
    currentTimeMs += 3 * 60_000L
    tracker.onAppWillBeClosed()

    val events = activePeriodEvents()
    assertThat(events).hasSize(2)
    assertThat(events[1].activePeriodIndex).isEqualTo(1)
    assertThat(events[1].activeDurationMs).isEqualTo(3 * 60_000L)
  }

  @Test
  fun testHourlyRolloverFollowedByIdleEndsPeriodWithoutGap() {
    tracker.onUserActivity()
    advanceWithActivity(55)

    // Hits 1-hour mark at 60 min (5 min idle); rollover is deferred.
    currentTimeMs += 5 * 60_000L
    tracker.onTick()
    assertThat(activePeriodEvents()).isEmpty()

    // Another 5 minutes pass (10 min since last activity) -> pending discarded and period 0 ends.
    currentTimeMs += 5 * 60_000L
    tracker.onTick()
    assertThat(tracker.isInActivePeriod).isFalse()
    assertThat(activePeriodEvents()).hasSize(1)
    assertThat(activePeriodEvents()[0].activePeriodIndex).isEqualTo(0)
    assertThat(activePeriodEvents()[0].activeDurationMs).isEqualTo(55 * 60_000L)

    // User returns later -> next period uses index 1 with no index gap.
    currentTimeMs += 5 * 60_000L
    tracker.onUserActivity()
    currentTimeMs += 30_000L
    tracker.onAppWillBeClosed()
    assertThat(activePeriodEvents()).hasSize(2)
    assertThat(activePeriodEvents()[1].activePeriodIndex).isEqualTo(1)
    assertThat(activePeriodEvents()[1].activeDurationMs).isEqualTo(30_000L)
  }

  @Test
  fun testShutdownAfterTenMinutesIdleDiscardsPending() {
    tracker.onUserActivity()
    currentTimeMs += 60_000L
    tracker.onUserActivity()

    // 10 minutes without input, then OS-initiated shutdown.
    currentTimeMs += 10 * 60_000L
    tracker.onAppWillBeClosed()

    val events = activePeriodEvents()
    assertThat(events).hasSize(1)
    assertThat(events[0].activeDurationMs).isEqualTo(60_000L)
  }
}
