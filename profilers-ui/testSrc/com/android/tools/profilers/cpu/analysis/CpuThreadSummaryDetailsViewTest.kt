/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.profilers.cpu.analysis

import com.android.tools.adtui.TreeWalker
import com.android.tools.adtui.model.DefaultTimeline
import com.android.tools.adtui.model.FakeTimer
import com.android.tools.adtui.model.MultiSelectionModel
import com.android.tools.adtui.model.Range
import com.android.tools.idea.transport.faketransport.FakeGrpcServer
import com.android.tools.idea.transport.faketransport.FakeTransportService
import com.android.tools.profilers.FakeIdeProfilerComponents
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.StudioProfilers
import com.android.tools.profilers.StudioProfilersView
import com.android.tools.profilers.TaskProfilersView
import com.android.tools.profilers.Utils
import com.android.tools.profilers.cpu.CaptureNode
import com.android.tools.profilers.cpu.CpuCapture
import com.android.tools.profilers.cpu.CpuThreadInfo
import com.android.tools.profilers.cpu.CpuThreadTrackModel
import com.android.tools.profilers.cpu.config.ProfilingConfiguration.TraceType
import com.android.tools.profilers.cpu.nodemodel.SingleNameModel
import com.android.tools.profilers.cpu.systemtrace.CpuSystemTraceData
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import javax.swing.JTable
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.whenever

@RunsInEdt
class CpuThreadSummaryDetailsViewTest {
  companion object {
    private val CAPTURE_RANGE = Range(0.0, Double.MAX_VALUE)
  }

  @get:Rule val applicationRule = ApplicationRule()

  @get:Rule val disposableRule = DisposableRule()

  private val timer = FakeTimer()
  private val transportService = FakeTransportService(timer, false)

  @get:Rule var grpcServer = FakeGrpcServer.createFakeGrpcServer("CpuThreadSummaryDetailsViewTest", transportService)
  @get:Rule val myEdtRule = EdtRule()

  private lateinit var profilersView: StudioProfilersView

  @Before
  fun setUp() {
    val profilers = StudioProfilers(ProfilerClient(grpcServer.channel), FakeIdeProfilerServices())
    profilersView = TaskProfilersView(profilers, FakeIdeProfilerComponents(), disposableRule.disposable)
  }

  @Test
  fun componentsArePopulated() {
    val timeline =
      DefaultTimeline().apply {
        viewRange.set(TimeUnit.MILLISECONDS.toMicros(100).toDouble(), TimeUnit.MILLISECONDS.toMicros(200).toDouble())
      }
    val cpuThreadTrackModel =
      CpuThreadTrackModel(Mockito.mock(CpuCapture::class.java), CpuThreadInfo(123, "foo"), timeline, MultiSelectionModel(), Utils::runOnUi)
    val model = CpuThreadAnalysisSummaryTabModel(CAPTURE_RANGE, timeline.viewRange).apply { dataSeries.add(cpuThreadTrackModel) }
    val view = CpuThreadSummaryDetailsView(profilersView, model)
    view.addNotify()

    assertThat(view.timeRangeLabel.text).isEqualTo("00:00.100 - 00:00.200")
    assertThat(view.durationLabel.text).isEqualTo("100 ms")
    assertThat(view.dataTypeLabel.text).isEqualTo("Thread")
    assertThat(view.threadIdLabel.text).isEqualTo("123")
  }

  @Test
  fun rangeChangeUpdatesLabels() {
    val timeline = DefaultTimeline().apply { viewRange.set(0.0, 0.0) }
    val cpuThreadTrackModel =
      CpuThreadTrackModel(Mockito.mock(CpuCapture::class.java), CpuThreadInfo(123, "foo"), timeline, MultiSelectionModel(), Utils::runOnUi)
    val model = CpuThreadAnalysisSummaryTabModel(CAPTURE_RANGE, timeline.viewRange).apply { dataSeries.add(cpuThreadTrackModel) }
    val view = CpuThreadSummaryDetailsView(profilersView, model)
    view.addNotify()

    assertThat(view.timeRangeLabel.text).isEqualTo("00:00.000 - 00:00.000")
    assertThat(view.durationLabel.text).isEqualTo("0 μs")

    timeline.viewRange.set(TimeUnit.SECONDS.toMicros(1).toDouble(), TimeUnit.SECONDS.toMicros(2).toDouble())
    assertThat(view.timeRangeLabel.text).isEqualTo("00:01.000 - 00:02.000")
    assertThat(view.durationLabel.text).isEqualTo("1 s")
  }

  @Test
  fun followsRangeOnlyWhileAttached() {
    val queuedSearches = ArrayDeque<Runnable>()
    val services =
      object : FakeIdeProfilerServices() {
        override val poolExecutor: Executor = Executor { queuedSearches.addLast(it) }
      }
    val customView =
      TaskProfilersView(
        StudioProfilers(ProfilerClient(grpcServer.channel), services),
        FakeIdeProfilerComponents(),
        disposableRule.disposable,
      )
    fun seconds(n: Long) = TimeUnit.SECONDS.toMicros(n).toDouble()
    val timeline = DefaultTimeline().apply { viewRange.set(0.0, seconds(1)) }
    val cpuThreadTrackModel =
      CpuThreadTrackModel(Mockito.mock(CpuCapture::class.java), CpuThreadInfo(123, "foo"), timeline, MultiSelectionModel(), Utils::runOnUi)
    val model = CpuThreadAnalysisSummaryTabModel(CAPTURE_RANGE, timeline.viewRange).apply { dataSeries.add(cpuThreadTrackModel) }
    val view = CpuThreadSummaryDetailsView(customView, model)

    // Before the view is attached, it does not search, even if the range changes.
    timeline.viewRange.set(0.0, seconds(2))
    assertThat(queuedSearches).isEmpty()

    // Attaching searches once, and each later range change searches once more.
    view.addNotify()
    assertThat(queuedSearches).hasSize(1)
    assertThat(view.durationLabel.text).isEqualTo("2 s")
    timeline.viewRange.set(0.0, seconds(3))
    assertThat(queuedSearches).hasSize(2)
    assertThat(view.durationLabel.text).isEqualTo("3 s")

    // Once detached, range changes are ignored.
    view.removeNotify()
    timeline.viewRange.set(0.0, seconds(4))
    assertThat(queuedSearches).hasSize(2)
    assertThat(view.durationLabel.text).isEqualTo("3 s")

    // Re-attaching catches up with a single search for the current range.
    view.addNotify()
    assertThat(queuedSearches).hasSize(3)
    assertThat(view.durationLabel.text).isEqualTo("4 s")

    // After re-attaching, the view follows the range again, with a single listener: one range change is one search.
    timeline.viewRange.set(0.0, seconds(5))
    assertThat(queuedSearches).hasSize(4)
    assertThat(view.durationLabel.text).isEqualTo("5 s")
  }

  @Test
  fun attachingTwiceFollowsRangeWithOneListener() {
    val services = QueuedExecutorServices()
    val timeline = DefaultTimeline().apply { viewRange.set(10.0, 50.0) }
    val view = createViewWithTwoEvents(services, timeline)

    // Each attach refreshes once.
    view.addNotify()
    view.addNotify()
    assertThat(services.poolTasks).hasSize(2)

    // A range change then starts exactly one search, not one per attach.
    timeline.viewRange.set(100.0, 180.0)
    assertThat(services.poolTasks).hasSize(3)

    // Of the three searches only the latest one updates the table.
    while (services.poolTasks.isNotEmpty()) services.poolTasks.removeFirst().run()
    assertThat(services.mainTasks).hasSize(1)
    services.mainTasks.removeFirst().run()
    assertThat(shownEventNames(view)).containsExactly("SecondEvent")
  }

  @Test
  fun newerRangeSupersedesSearchThatHasNotStarted() {
    val services = QueuedExecutorServices()
    val timeline = DefaultTimeline().apply { viewRange.set(10.0, 50.0) }
    val view = createViewWithTwoEvents(services, timeline)

    // Two searches are queued: one from attaching and one from the range change.
    view.addNotify()
    timeline.viewRange.set(100.0, 180.0)
    assertThat(services.poolTasks).hasSize(2)

    // The older search does no work: it posts nothing to the UI thread.
    services.poolTasks.removeFirst().run()
    assertThat(services.mainTasks).isEmpty()

    // The latest search runs and its result is shown.
    services.poolTasks.removeFirst().run()
    services.mainTasks.removeFirst().run()
    assertThat(shownEventNames(view)).containsExactly("SecondEvent")
  }

  @Test
  fun newerRangeDiscardsResultOfSearchThatHasFinished() {
    val services = QueuedExecutorServices()
    val timeline = DefaultTimeline().apply { viewRange.set(10.0, 50.0) }
    val view = createViewWithTwoEvents(services, timeline)

    // The first search finds "FirstEvent", but its UI update is still pending when the range changes.
    view.addNotify()
    services.poolTasks.removeFirst().run()
    val olderUiUpdate = services.mainTasks.removeFirst()
    timeline.viewRange.set(100.0, 180.0)

    // The older result is not shown, whether it arrives before the latest result...
    olderUiUpdate.run()
    assertThat(shownEventNames(view)).isEmpty()

    // ...or after it.
    services.poolTasks.removeFirst().run()
    services.mainTasks.removeFirst().run()
    assertThat(shownEventNames(view)).containsExactly("SecondEvent")
    olderUiUpdate.run()
    assertThat(shownEventNames(view)).containsExactly("SecondEvent")
  }

  @Test
  fun detachedViewIgnoresPendingSearches() {
    val services = QueuedExecutorServices()
    val timeline = DefaultTimeline().apply { viewRange.set(10.0, 50.0) }
    val view = createViewWithTwoEvents(services, timeline)

    // A search that is still queued when the view is detached does no work: it posts nothing to the UI thread.
    view.addNotify()
    assertThat(services.poolTasks).hasSize(1)
    view.removeNotify()
    services.poolTasks.removeFirst().run()
    assertThat(services.mainTasks).isEmpty()

    // A search that finished before the view was detached does not update the table afterwards.
    view.addNotify()
    services.poolTasks.removeFirst().run()
    assertThat(services.mainTasks).hasSize(1)
    view.removeNotify()
    services.mainTasks.removeFirst().run()
    assertThat(shownEventNames(view)).isEmpty()

    // Attaching the view again searches and shows the result, so the checks above are not passing just because nothing is ever shown.
    view.addNotify()
    services.poolTasks.removeFirst().run()
    services.mainTasks.removeFirst().run()
    assertThat(shownEventNames(view)).containsExactly("FirstEvent")
  }

  @Test
  fun olderSearchDoesNotOverwriteResultAfterReattach() {
    val services = QueuedExecutorServices()
    val timeline = DefaultTimeline().apply { viewRange.set(10.0, 50.0) }
    val view = createViewWithTwoEvents(services, timeline)

    // The first search finds "FirstEvent", but its UI update is still pending.
    view.addNotify()
    services.poolTasks.removeFirst().run()
    val olderUiUpdate = services.mainTasks.removeFirst()

    // The view is detached, the range changes, and the view is attached again: the catch-up search completes and fills the table.
    view.removeNotify()
    timeline.viewRange.set(100.0, 180.0)
    view.addNotify()
    services.poolTasks.removeFirst().run()
    services.mainTasks.removeFirst().run()
    assertThat(shownEventNames(view)).containsExactly("SecondEvent")

    // The older UI update arrives last and must not replace the newer table.
    olderUiUpdate.run()
    assertThat(shownEventNames(view)).containsExactly("SecondEvent")
  }

  @Test
  fun latestSearchWithoutEventsRemovesTable() {
    val services = QueuedExecutorServices()
    val timeline = DefaultTimeline().apply { viewRange.set(10.0, 50.0) }
    val view = createViewWithTwoEvents(services, timeline)

    view.addNotify()
    services.poolTasks.removeFirst().run()
    services.mainTasks.removeFirst().run()
    assertThat(shownEventNames(view)).containsExactly("FirstEvent")

    // No event overlaps the new range, so the rows of the previous range are removed.
    timeline.viewRange.set(60.0, 90.0)
    services.poolTasks.removeFirst().run()
    services.mainTasks.removeFirst().run()
    assertThat(shownEventNames(view)).isEmpty()
  }

  @Test
  fun failedSearchDoesNotBlockLaterSearches() {
    val services = QueuedExecutorServices()
    val timeline = DefaultTimeline().apply { viewRange.set(10.0, 50.0) }
    var failSearch = true
    val view = createViewWithTwoEvents(services, timeline) { failSearch }

    // The first search fails, so it has no result to show.
    view.addNotify()
    assertThrows(IllegalStateException::class.java) { services.poolTasks.removeFirst().run() }
    assertThat(services.mainTasks).isEmpty()

    // The next range change still searches and shows its result.
    failSearch = false
    timeline.viewRange.set(100.0, 180.0)
    services.poolTasks.removeFirst().run()
    services.mainTasks.removeFirst().run()
    assertThat(shownEventNames(view)).containsExactly("SecondEvent")
  }

  @Test
  fun threadStatesArePopulatedForSysTrace() {
    val timeline = DefaultTimeline().apply { viewRange.set(0.0, 0.0) }
    val sysTraceData = Mockito.mock(CpuSystemTraceData::class.java).apply { whenever(getThreadStatesForThread(123)).thenReturn(listOf()) }
    val sysTrace =
      Mockito.mock(CpuCapture::class.java).apply {
        whenever(type).thenReturn(TraceType.PERFETTO)
        whenever(systemTraceData).thenReturn(sysTraceData)
      }
    val cpuThreadTrackModel = CpuThreadTrackModel(sysTrace, CpuThreadInfo(123, "foo"), timeline, MultiSelectionModel(), Utils::runOnUi)
    val model = CpuThreadAnalysisSummaryTabModel(CAPTURE_RANGE, timeline.viewRange).apply { dataSeries.add(cpuThreadTrackModel) }
    val view = CpuThreadSummaryDetailsView(profilersView, model)
    assertThat(TreeWalker(view).descendants().filterIsInstance<JTable>()).isNotEmpty()
  }

  @Test
  fun threadStatesNotPopulatedForNonSysTrace() {
    val timeline = DefaultTimeline().apply { viewRange.set(0.0, 0.0) }
    val sysTrace = Mockito.mock(CpuCapture::class.java).apply { whenever(type).thenReturn(TraceType.ART) }
    val cpuThreadTrackModel = CpuThreadTrackModel(sysTrace, CpuThreadInfo(123, "foo"), timeline, MultiSelectionModel(), Utils::runOnUi)
    val model = CpuThreadAnalysisSummaryTabModel(CAPTURE_RANGE, timeline.viewRange).apply { dataSeries.add(cpuThreadTrackModel) }
    val view = CpuThreadSummaryDetailsView(profilersView, model)
    assertThat(TreeWalker(view).descendants().filterIsInstance<JTable>()).isEmpty()
  }

  /** Queues background and UI work instead of running it, so a test controls when each search and each UI update runs. */
  private class QueuedExecutorServices : FakeIdeProfilerServices() {
    val poolTasks = ArrayDeque<Runnable>()
    val mainTasks = ArrayDeque<Runnable>()
    override val poolExecutor: Executor = Executor { poolTasks.addLast(it) }
    override val mainExecutor: Executor = Executor { mainTasks.addLast(it) }
  }

  /**
   * Creates a view for a thread with "FirstEvent" at 10-50 and "SecondEvent" at 100-180, which follows the timeline's view range.
   *
   * @param failSearch a search throws [IllegalStateException] while this returns true
   */
  private fun createViewWithTwoEvents(
    services: FakeIdeProfilerServices,
    timeline: DefaultTimeline,
    failSearch: () -> Boolean = { false },
  ): CpuThreadSummaryDetailsView {
    val customView =
      TaskProfilersView(
        StudioProfilers(ProfilerClient(grpcServer.channel), services),
        FakeIdeProfilerComponents(),
        disposableRule.disposable,
      )
    val root =
      CaptureNode(SingleNameModel("Root")).apply {
        startGlobal = 0
        endGlobal = 300
        depth = 0
        addChild(
          CaptureNode(SingleNameModel("FirstEvent")).apply {
            startGlobal = 10
            endGlobal = 50
            depth = 1
          }
        )
        addChild(
          CaptureNode(SingleNameModel("SecondEvent")).apply {
            startGlobal = 100
            endGlobal = 180
            depth = 1
          }
        )
      }
    val capture = Mockito.mock(CpuCapture::class.java).apply { whenever(getCaptureNode(123)).thenReturn(root) }
    val cpuThreadTrackModel = CpuThreadTrackModel(capture, CpuThreadInfo(123, "foo"), timeline, MultiSelectionModel(), Utils::runOnUi)
    val model =
      object : CpuThreadAnalysisSummaryTabModel(CAPTURE_RANGE, timeline.viewRange) {
        override fun getTopNodesInSelectionRange(k: Int): List<CaptureNode> {
          check(!failSearch()) { "Search failed" }
          return super.getTopNodesInSelectionRange(k)
        }
      }
    model.dataSeries.add(cpuThreadTrackModel)
    return CpuThreadSummaryDetailsView(customView, model)
  }

  /** The names in the "Longest running events" table, or an empty list if the table is not shown. */
  private fun shownEventNames(view: CpuThreadSummaryDetailsView): List<String> =
    TreeWalker(view).descendants().filterIsInstance<JTable>().flatMap { table ->
      (0 until table.rowCount).map { table.model.getValueAt(it, 1).toString() }
    }
}
