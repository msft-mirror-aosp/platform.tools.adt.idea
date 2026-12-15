/*
 * Copyright (C) 2018 The Android Open Source Project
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
import com.google.common.truth.Truth
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.StudioToolWindowActionStats
import com.google.wireless.android.sdk.stats.StudioToolWindowUsageStats
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.testFramework.registerServiceInstance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.android.AndroidTestCase
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.whenever

class ToolWindowTrackerServiceTest : AndroidTestCase() {
  private lateinit var myUsageTracker: TestUsageTracker
  private lateinit var myService: ToolWindowTrackerService
  private lateinit var myScope: CoroutineScope
  private lateinit var myActivePeriodTracker: StudioActivePeriodTracker
  private var myCurrentTimeMs = 0L
  @Mock private lateinit var myMockToolWindowManager: ToolWindowManager

  override fun setUp() {
    super.setUp()
    MockitoAnnotations.initMocks(this)
    myUsageTracker = TestUsageTracker(VirtualTimeScheduler())
    UsageTracker.setWriterForTest(myUsageTracker)
    myScope = CoroutineScope(SupervisorJob())
    myCurrentTimeMs = 0L
    myActivePeriodTracker = StudioActivePeriodTracker(myScope)
    myActivePeriodTracker.setClockForTest { myCurrentTimeMs }
    myActivePeriodTracker.setApplicationActiveForTest { true }
    myService = ToolWindowTrackerService(project)
    myService.setActivePeriodTrackerForTest(myActivePeriodTracker)
    project.registerServiceInstance(ToolWindowManager::class.java, myMockToolWindowManager)
    whenever(myMockToolWindowManager.toolWindowIds).thenReturn(emptyArray())
  }

  override fun tearDown() {
    myScope.cancel()
    myUsageTracker.close()
    UsageTracker.cleanAfterTesting()
    super.tearDown()
  }

  private fun usageStatsEvents(): List<StudioToolWindowUsageStats> =
    myUsageTracker.usages
      .map { it.studioEvent }
      .filter { it.kind == AndroidStudioEvent.EventKind.STUDIO_TOOL_WINDOW_USAGE_STATS }
      .map { it.studioToolWindowUsageStats }

  fun testOpen() {
    // registered a tool window in closed state
    val testId = "test"
    myService.toolWindowsRegistered(listOf(testId), ToolWindowManager.getInstance(project))

    val mockToolWindow = Mockito.mock(ToolWindow::class.java)

    whenever(mockToolWindow.type).thenReturn(ToolWindowType.DOCKED)
    whenever(mockToolWindow.isActive).thenReturn(false)

    whenever(myMockToolWindowManager.getToolWindow(testId)).thenReturn(mockToolWindow)
    myService.stateChanged()

    // Open tool window
    whenever(mockToolWindow.isActive).thenReturn(true)
    myService.stateChanged()

    // check
    val usageEvents = myUsageTracker.usages.map { usage -> usage.studioEvent.kind }
    Truth.assertThat(usageEvents).contains(AndroidStudioEvent.EventKind.STUDIO_TOOL_WINDOW_ACTION_STATS)
  }

  fun testUsageStatsTracksVisibleAndFocusedSeparately() {
    val logcat = Mockito.mock(ToolWindow::class.java)
    whenever(logcat.type).thenReturn(ToolWindowType.DOCKED)
    whenever(logcat.isVisible).thenReturn(true)
    whenever(logcat.isActive).thenReturn(false)

    val hidden = Mockito.mock(ToolWindow::class.java)
    whenever(hidden.type).thenReturn(ToolWindowType.DOCKED)
    whenever(hidden.isVisible).thenReturn(false)
    whenever(hidden.isActive).thenReturn(false)

    whenever(myMockToolWindowManager.toolWindowIds).thenReturn(arrayOf("Logcat", "Hidden"))
    whenever(myMockToolWindowManager.getToolWindow("Logcat")).thenReturn(logcat)
    whenever(myMockToolWindowManager.getToolWindow("Hidden")).thenReturn(hidden)

    // Re-create service so Logcat is already visible at startup (restored window).
    myService = ToolWindowTrackerService(project)
    myService.setActivePeriodTrackerForTest(myActivePeriodTracker)
    myActivePeriodTracker.registerListener(myService)

    myActivePeriodTracker.onUserActivity()
    // 20 seconds visible but unfocused.
    myCurrentTimeMs += 20_000L
    myActivePeriodTracker.onTick()

    // Focus Logcat for 10 seconds.
    whenever(logcat.isActive).thenReturn(true)
    myService.stateChanged(myMockToolWindowManager)
    myCurrentTimeMs += 10_000L
    myActivePeriodTracker.onUserActivity()

    myActivePeriodTracker.onAppWillBeClosed()

    val events = usageStatsEvents()
    // Hidden window has 0 visible_duration_ms and must never be logged.
    Truth.assertThat(events).hasSize(1)
    val stats = events[0]
    Truth.assertThat(stats.activePeriodIndex).isEqualTo(0)
    Truth.assertThat(stats.toolWindowId).isEqualTo("Logcat")
    Truth.assertThat(stats.toolWindowType).isEqualTo(StudioToolWindowActionStats.ToolWindowType.DOCKED_TOOL_WINDOW_TYPE)
    Truth.assertThat(stats.visibleDurationMs).isEqualTo(30_000L)
    Truth.assertThat(stats.focusedDurationMs).isEqualTo(10_000L)
    // Restored visible window is not counted as shown.
    Truth.assertThat(stats.shownCount).isEqualTo(0)
    Truth.assertThat(stats.focusedCount).isEqualTo(1)
  }

  fun testUsageStatsDiscardsIdleTimeAndResetsOnFlush() {
    val terminal = Mockito.mock(ToolWindow::class.java)
    whenever(terminal.type).thenReturn(ToolWindowType.DOCKED)
    whenever(terminal.isVisible).thenReturn(false)
    whenever(terminal.isActive).thenReturn(false)

    whenever(myMockToolWindowManager.toolWindowIds).thenReturn(arrayOf("Terminal"))
    whenever(myMockToolWindowManager.getToolWindow("Terminal")).thenReturn(terminal)

    myService = ToolWindowTrackerService(project)
    myService.setActivePeriodTrackerForTest(myActivePeriodTracker)
    myActivePeriodTracker.registerListener(myService)

    myActivePeriodTracker.onUserActivity()
    // Show and focus Terminal.
    whenever(terminal.isVisible).thenReturn(true)
    whenever(terminal.isActive).thenReturn(true)
    myService.stateChanged(myMockToolWindowManager)
    myCurrentTimeMs += 60_000L
    myActivePeriodTracker.onUserActivity()

    // Go idle for 10 minutes with Terminal still visible & focused.
    myCurrentTimeMs += 5 * 60_000L
    myActivePeriodTracker.onTick()
    myCurrentTimeMs += 5 * 60_000L
    myActivePeriodTracker.onTick()

    val firstFlush = usageStatsEvents()
    Truth.assertThat(firstFlush).hasSize(1)
    Truth.assertThat(firstFlush[0].activePeriodIndex).isEqualTo(0)
    Truth.assertThat(firstFlush[0].visibleDurationMs).isEqualTo(60_000L)
    Truth.assertThat(firstFlush[0].focusedDurationMs).isEqualTo(60_000L)
    Truth.assertThat(firstFlush[0].shownCount).isEqualTo(1)
    Truth.assertThat(firstFlush[0].focusedCount).isEqualTo(1)

    // Resume activity -> new period with index 1; counters must not double-count period 0.
    myCurrentTimeMs += 5 * 60_000L
    myActivePeriodTracker.onUserActivity()
    myCurrentTimeMs += 15_000L
    myActivePeriodTracker.onAppWillBeClosed()

    val allEvents = usageStatsEvents()
    Truth.assertThat(allEvents).hasSize(2)
    Truth.assertThat(allEvents[1].activePeriodIndex).isEqualTo(1)
    Truth.assertThat(allEvents[1].visibleDurationMs).isEqualTo(15_000L)
    Truth.assertThat(allEvents[1].focusedDurationMs).isEqualTo(15_000L)
    Truth.assertThat(allEvents[1].shownCount).isEqualTo(0)
    Truth.assertThat(allEvents[1].focusedCount).isEqualTo(0)
  }

  fun testProjectCloseFlushesUnderCurrentActivePeriodIndex() {
    val build = Mockito.mock(ToolWindow::class.java)
    whenever(build.type).thenReturn(ToolWindowType.DOCKED)
    whenever(build.isVisible).thenReturn(true)
    whenever(build.isActive).thenReturn(false)

    whenever(myMockToolWindowManager.toolWindowIds).thenReturn(arrayOf("Build"))
    whenever(myMockToolWindowManager.getToolWindow("Build")).thenReturn(build)

    myService = ToolWindowTrackerService(project)
    myService.setActivePeriodTrackerForTest(myActivePeriodTracker)
    myActivePeriodTracker.registerListener(myService)

    myActivePeriodTracker.onUserActivity()
    myCurrentTimeMs += 45_000L
    myActivePeriodTracker.onUserActivity()

    // Close project mid-period.
    myActivePeriodTracker.unregisterListenerAndFlush(myService)

    val events = usageStatsEvents()
    Truth.assertThat(events).hasSize(1)
    Truth.assertThat(events[0].activePeriodIndex).isEqualTo(0)
    Truth.assertThat(events[0].toolWindowId).isEqualTo("Build")
    Truth.assertThat(events[0].visibleDurationMs).isEqualTo(45_000L)

    // Closing app later must not double-count the closed project.
    myCurrentTimeMs += 10_000L
    myActivePeriodTracker.onAppWillBeClosed()
    Truth.assertThat(usageStatsEvents()).hasSize(1)
  }
}
