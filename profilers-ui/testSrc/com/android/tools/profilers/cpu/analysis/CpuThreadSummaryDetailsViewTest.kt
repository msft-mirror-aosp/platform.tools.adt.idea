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
import com.android.tools.profilers.cpu.CpuCapture
import com.android.tools.profilers.cpu.CpuThreadInfo
import com.android.tools.profilers.cpu.CpuThreadTrackModel
import com.android.tools.profilers.cpu.config.ProfilingConfiguration.TraceType
import com.android.tools.profilers.cpu.systemtrace.CpuSystemTraceData
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import javax.swing.JTable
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
}
