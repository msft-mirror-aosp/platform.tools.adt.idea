/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.tools.profilers.memory.chart

import com.android.tools.adtui.AxisComponent
import com.android.tools.adtui.RangeTimeScrollBar
import com.android.tools.adtui.TooltipComponent
import com.android.tools.adtui.TreeWalker
import com.android.tools.adtui.chart.hchart.HTreeChart
import com.android.tools.adtui.chart.hchart.HTreeChartVerticalScrollBar
import com.android.tools.adtui.model.FakeTimer
import com.android.tools.adtui.model.filter.Filter
import com.android.tools.adtui.swing.FakeKeyboardFocusManager
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.transport.faketransport.FakeGrpcChannel
import com.android.tools.idea.transport.faketransport.FakeTransportService
import com.android.tools.profilers.FakeIdeProfilerComponents
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.PinchZoomPanel
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.ProfilerDropDownComponent
import com.android.tools.profilers.StudioProfilers
import com.android.tools.profilers.TaskProfilersView
import com.android.tools.profilers.memory.ClassGrouping
import com.android.tools.profilers.memory.FakeCaptureObjectLoader
import com.android.tools.profilers.memory.MainMemoryProfilerStage
import com.android.tools.profilers.memory.MemoryCaptureObjectTestUtils
import com.android.tools.profilers.selectItem
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.IdeEventQueue
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.ui.components.JBTabbedPane
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Point
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import kotlin.math.exp
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class MemoryVisualizationViewTest {
  private val timer = FakeTimer()

  @get:Rule val grpcChannel = FakeGrpcChannel("MEMORY_TEST_CHANNEL", FakeTransportService(timer))

  @get:Rule val applicationRule = ApplicationRule()

  @get:Rule val disposableRule = DisposableRule()
  @get:Rule val myEdtRule = EdtRule()

  private lateinit var fakeIdeProfilerComponents: FakeIdeProfilerComponents
  private lateinit var stage: MainMemoryProfilerStage
  private lateinit var visualizationView: MemoryVisualizationView

  @Before
  fun before() {
    val loader = FakeCaptureObjectLoader()
    loader.setReturnImmediateFuture(true)
    val fakeIdeProfilerServices = FakeIdeProfilerServices()
    fakeIdeProfilerComponents = FakeIdeProfilerComponents()
    val profilers = StudioProfilers(ProfilerClient(grpcChannel.channel), fakeIdeProfilerServices, FakeTimer())
    stage = MainMemoryProfilerStage(profilers, loader)
    val profilersView = TaskProfilersView(profilers, fakeIdeProfilerComponents, disposableRule.disposable)
    visualizationView = MemoryVisualizationView(stage.captureSelection, profilersView)
  }

  @Test
  fun toolbarComponentContainsDropdownOfFilter() {
    assertThat(visualizationView.toolbarComponents).hasSize(2)
    assertThat(visualizationView.toolbarComponents[0]).isInstanceOf(JLabel::class.java)
    assertThat(visualizationView.toolbarComponents[1]).isInstanceOf(ProfilerDropDownComponent::class.java)
  }

  @Test
  fun contextMenuInstalledOnVisualization() {
    val component = visualizationView.component
    MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)
    visualizationView.onSelectionChanged(true)
    val walker = TreeWalker(component)
    val chart = walker.descendants().filterIsInstance<HTreeChart<ClassifierSetHNode>>().first() as JComponent
    assertThat(fakeIdeProfilerComponents.getCodeLocationSupplier(chart)).isNotNull()
  }

  @Test
  fun filterPersistBeforeAndAfterSelection() {
    val component = visualizationView.component
    MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)
    var hitCount = 0
    stage.captureSelection.filterHandler.addMatchCountResultListener { hitCount++ }
    visualizationView.onSelectionChanged(true)
    assertThat(hitCount).isEqualTo(1) // Validate we refreshed the filter
    visualizationView.onSelectionChanged(false)
    assertThat(hitCount).isEqualTo(2) // Validate we refreshed the filter
  }

  @Test
  fun classGroupingResetOnDeselected() {
    val heapSet = MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)
    heapSet.classGrouping = ClassGrouping.ARRANGE_BY_CLASS
    assertThat(heapSet.classGrouping).isEqualTo(ClassGrouping.ARRANGE_BY_CLASS)
    visualizationView.onSelectionChanged(true)
    assertThat(heapSet.classGrouping).isEqualTo(ClassGrouping.ARRANGE_BY_CALLSTACK)
    visualizationView.onSelectionChanged(false)
    assertThat(heapSet.classGrouping).isEqualTo(ClassGrouping.ARRANGE_BY_CLASS)
  }

  @Test
  fun exposedComponentRemainsSameInstance() {
    val component = visualizationView.component
    MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)
    // All updates to the capture shouldn't change the exposed component
    assertThat(visualizationView.component).isEqualTo(component)
    visualizationView.onSelectionChanged(true)
    assertThat(visualizationView.component).isEqualTo(component)
    visualizationView.onSelectionChanged(false)
    assertThat(visualizationView.component).isEqualTo(component)
  }

  @Test
  fun expectedComponents() {
    val component = visualizationView.component
    MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)
    visualizationView.onSelectionChanged(true)
    val walker = TreeWalker(component)
    assertThat(walker.descendants().filterIsInstance<AxisComponent>()).hasSize(1)
    assertThat(walker.descendants().filterIsInstance<RangeTimeScrollBar>()).hasSize(1)
    assertThat(walker.descendants().filterIsInstance<HTreeChart<ClassifierSetHNode>>()).hasSize(1)
    assertThat(walker.descendants().filterIsInstance<HTreeChartVerticalScrollBar<ClassifierSetHNode>>()).hasSize(1)
  }

  @Test
  fun axisComponentSizeMatchesFilterSize() {
    val component = visualizationView.component
    val heapSet = MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)
    visualizationView.onSelectionChanged(true)
    var axis = TreeWalker(component).descendants().filterIsInstance<AxisComponent>().first()
    assertThat(axis.model.dataRange).isWithin(.002).of((heapSet.allocationSize).toDouble())
    // Select the "Total Count" filter from the dropdown to simulate a user click.
    selectItem(
      visualizationView.toolbarComponents[1] as ProfilerDropDownComponent<MemoryVisualizationModel.XAxisFilter>,
      MemoryVisualizationModel.XAxisFilter.TOTAL_COUNT,
    )

    axis = TreeWalker(component).descendants().filterIsInstance<AxisComponent>().first()
    assertThat(axis.model.dataRange).isWithin(.002).of(heapSet.totalObjectCount.toDouble())
  }

  @Test
  fun chartHasTooltip() {
    val component = visualizationView.component
    MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)
    visualizationView.onSelectionChanged(true)
    val walker = TreeWalker(component)
    val chart = walker.descendants().filterIsInstance<HTreeChart<ClassifierSetHNode>>().first() as JComponent
    assertThat(chart.mouseMotionListeners).isNotEmpty()
    assertThat(chart.mouseMotionListeners[0].javaClass.name).contains(HTreeChart::class.java.name)
    assertThat(chart.mouseMotionListeners[1].javaClass.name).contains(TooltipComponent::class.java.name)
    assertThat(chart.mouseMotionListeners[2]).isInstanceOf(MemoryVisualizationTooltipView::class.java)
  }

  @Test
  fun focusesChartOnSelectionWithoutStealingFilterFocus() {
    val focusManager = FakeKeyboardFocusManager(disposableRule.disposable)
    val filterField = JTextField()
    val root =
      JPanel(BorderLayout()).apply {
        add(filterField, BorderLayout.NORTH)
        add(visualizationView.component, BorderLayout.CENTER)
        setSize(400, 300)
      }
    FakeUi(root, disposableRule.disposable)

    MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)
    visualizationView.onSelectionChanged(true)
    UIUtil.dispatchAllInvocationEvents()

    val chart = TreeWalker(visualizationView.component).descendants().filterIsInstance<HTreeChart<ClassifierSetHNode>>().first()
    assertThat(focusManager.focusOwner).isSameAs(chart)

    // Typing in the filter field rebuilds the chart but must not steal focus back from the filter field.
    focusManager.focusOwner = filterField
    stage.captureSelection.filterHandler.setFilter(Filter("foo"))
    UIUtil.dispatchAllInvocationEvents()
    assertThat(focusManager.focusOwner).isSameAs(filterField)

    // Deselecting before the deferred focus runs cancels the focus transfer.
    visualizationView.onSelectionChanged(false)
    visualizationView.onSelectionChanged(true)
    visualizationView.onSelectionChanged(false)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(focusManager.focusOwner).isSameAs(filterField)
  }

  @Test
  fun keyboardTabSwitchDoesNotStealFocusFromTabbedPane() {
    val focusManager = FakeKeyboardFocusManager(disposableRule.disposable)
    val tabbedPane =
      JBTabbedPane().apply {
        addTab("Table", JPanel())
        addTab("Visualization", visualizationView.component)
        addChangeListener { visualizationView.onSelectionChanged(selectedIndex == 1) }
        setSize(400, 300)
      }
    val ui = FakeUi(tabbedPane, disposableRule.disposable)
    ui.layout()
    MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)

    focusManager.focusOwner = tabbedPane
    val rightKey = KeyEvent(tabbedPane, KeyEvent.KEY_PRESSED, 0L, 0, KeyEvent.VK_RIGHT, KeyEvent.CHAR_UNDEFINED)
    IdeEventQueue.getInstance().dispatchEvent(rightKey)
    UIUtil.dispatchAllInvocationEvents()

    assertThat(tabbedPane.selectedIndex).isEqualTo(1)
    assertThat(focusManager.focusOwner).isSameAs(tabbedPane)
  }

  @Test
  fun pinchZoomsVisualizationChartAndIgnoresHeader() {
    MemoryCaptureObjectTestUtils.createAndSelectHeapSet(stage)
    visualizationView.onSelectionChanged(true)

    val zoomPanel = TreeWalker(visualizationView.component).descendants().filterIsInstance<PinchZoomPanel>().single()
    val chart = TreeWalker(zoomPanel).descendants().filterIsInstance<HTreeChart<ClassifierSetHNode>>().single()
    val range = TreeWalker(zoomPanel).descendants().filterIsInstance<AxisComponent>().single().model.range
    zoomPanel.setSize(400, 200)
    zoomPanel.doLayout()

    val initialLength = range.length
    zoomPanel.magnificationStarted(Point(chart.x + chart.width / 2, chart.y + chart.height / 2))
    zoomPanel.magnify(0.5)
    zoomPanel.magnificationFinished(0.5)
    assertThat(range.length).isWithin(1e-2).of(initialLength * exp(-0.5))

    // Pinch over the header row above the chart is ignored.
    assertThat(chart.y).isGreaterThan(0)
    val zoomedLength = range.length
    zoomPanel.magnificationStarted(Point(chart.x + chart.width / 2, 0))
    zoomPanel.magnify(0.5)
    zoomPanel.magnificationFinished(0.5)
    assertThat(range.length).isWithin(1e-6).of(zoomedLength)
  }
}
