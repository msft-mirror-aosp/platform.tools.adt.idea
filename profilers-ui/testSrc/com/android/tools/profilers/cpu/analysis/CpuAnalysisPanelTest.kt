/*
 * Copyright (C) 2019 The Android Open Source Project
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

import com.android.testutils.TestUtils.resolveWorkspacePath
import com.android.tools.adtui.TreeWalker
import com.android.tools.adtui.chart.hchart.HTreeChart
import com.android.tools.adtui.model.AspectObserver
import com.android.tools.adtui.model.FakeTimer
import com.android.tools.adtui.model.filter.Filter
import com.android.tools.adtui.swing.FakeKeyboardFocusManager
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.transport.faketransport.FakeGrpcChannel
import com.android.tools.idea.transport.faketransport.FakeTransportService
import com.android.tools.profilers.FakeIdeProfilerComponents
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.ProfilersTestData
import com.android.tools.profilers.StudioProfilers
import com.android.tools.profilers.TaskProfilersView
import com.android.tools.profilers.cpu.CpuCaptureStage
import com.android.tools.profilers.cpu.CpuProfilerUITestUtils
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.IdeEventQueue
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.UIUtil
import java.awt.event.KeyEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class CpuAnalysisPanelTest {

  private val timer = FakeTimer()
  @get:Rule var grpcChannel = FakeGrpcChannel("CpuCaptureStageTestChannel", FakeTransportService(timer, true))
  @get:Rule val myEdtRule = EdtRule()
  @get:Rule val applicationRule = ApplicationRule()
  @get:Rule val disposableRule = DisposableRule()

  private lateinit var profilers: StudioProfilers
  private val services = FakeIdeProfilerServices()
  private lateinit var stage: CpuCaptureStage
  private lateinit var panel: CpuAnalysisPanel

  @Before
  fun setUp() {
    profilers = StudioProfilers(ProfilerClient(grpcChannel.channel), services, timer)
    stage =
      CpuCaptureStage.create(
        profilers,
        ProfilersTestData.DEFAULT_CONFIG,
        resolveWorkspacePath(CpuProfilerUITestUtils.ATRACE_TRACE_PATH).toFile(),
        123L,
      )
    panel = CpuAnalysisPanel(TaskProfilersView(profilers, FakeIdeProfilerComponents(), disposableRule.disposable), stage)
  }

  @Test
  fun tabsUpdatedOnCaptureCompleted() {
    val observer = AspectObserver()
    val stateLatch = CountDownLatch(1)
    stage.aspect.addDependency(observer).onChange(CpuCaptureStage.Aspect.STATE) {
      assertThat(panel.tabView.tabCount).isNotEqualTo(0)
      stateLatch.countDown()
    }
    assertThat(panel.tabView.tabCount).isEqualTo(0)
    stage.enter()
    assertThat(stateLatch.await(5, TimeUnit.SECONDS)).isTrue()
  }

  @Test
  fun tabsAreOnlyPopulatedWhenSelected() {
    stage.enter()
    assertThat(panel.tabView.selectedIndex).isEqualTo(0)
    assertThat(panel.tabView.getComponentAt(0)).isInstanceOf(CpuAnalysisSummaryTab::class.java)
    panel.tabView.selectedIndex = 1
    assertThat(panel.tabView.getComponentAt(0)).isNotInstanceOf(CpuAnalysisSummaryTab::class.java)
  }

  @Test
  fun selectingFlameChartFocusesChartWithoutStealingFilterFocus() {
    val focusManager = FakeKeyboardFocusManager(disposableRule.disposable)
    panel.component.setSize(400, 300)
    FakeUi(panel.component, disposableRule.disposable)

    stage.enter()
    val flameChartIndex = (0 until panel.tabView.tabCount).first { panel.tabView.getTitleAt(it) == "Flame Chart" }

    // Initial selection focuses the HTreeChart.
    panel.tabView.selectedIndex = flameChartIndex
    UIUtil.dispatchAllInvocationEvents()
    val chartTab = panel.tabView.getComponentAt(flameChartIndex) as CpuAnalysisChart
    val initialChart = TreeWalker(chartTab).descendants().filterIsInstance<HTreeChart<*>>().first()
    assertThat(focusManager.focusOwner).isSameAs(initialChart)

    // Filtering rebuilds the chart view but must not steal focus from the filter text field.
    val filterTextField = chartTab.filterComponent.searchField.textEditor
    focusManager.focusOwner = filterTextField
    chartTab.filterComponent.model.filter = Filter("main")
    UIUtil.dispatchAllInvocationEvents()
    assertThat(focusManager.focusOwner).isSameAs(filterTextField)

    // Re-selecting the cached Flame Chart tab focuses the HTreeChart again.
    panel.tabView.selectedIndex = 0
    UIUtil.dispatchAllInvocationEvents()
    panel.tabView.selectedIndex = flameChartIndex
    UIUtil.dispatchAllInvocationEvents()
    val currentChart = TreeWalker(chartTab).descendants().filterIsInstance<HTreeChart<*>>().first()
    assertThat(focusManager.focusOwner).isSameAs(currentChart)

    // Switching away before the deferred focus runs cancels the focus transfer.
    focusManager.focusOwner = panel.tabView
    panel.tabView.selectedIndex = 0
    panel.tabView.selectedIndex = flameChartIndex
    panel.tabView.selectedIndex = 0
    UIUtil.dispatchAllInvocationEvents()
    assertThat(focusManager.focusOwner).isSameAs(panel.tabView)
  }

  @Test
  fun keyboardTabSwitchDoesNotStealFocusFromTabView() {
    val focusManager = FakeKeyboardFocusManager(disposableRule.disposable)
    panel.component.setSize(400, 300)
    val ui = FakeUi(panel.component, disposableRule.disposable)

    stage.enter()
    val flameChartIndex = (0 until panel.tabView.tabCount).first { panel.tabView.getTitleAt(it) == "Flame Chart" }
    panel.tabView.selectedIndex = flameChartIndex - 1
    ui.layout()
    UIUtil.dispatchAllInvocationEvents()

    focusManager.focusOwner = panel.tabView
    val rightKey = KeyEvent(panel.tabView, KeyEvent.KEY_PRESSED, 0L, 0, KeyEvent.VK_RIGHT, KeyEvent.CHAR_UNDEFINED)
    IdeEventQueue.getInstance().dispatchEvent(rightKey)
    UIUtil.dispatchAllInvocationEvents()

    assertThat(panel.tabView.selectedIndex).isEqualTo(flameChartIndex)
    assertThat(focusManager.focusOwner).isSameAs(panel.tabView)
  }
}
