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
package com.android.tools.profilers.memory.chart

import com.android.tools.adtui.AxisComponent
import com.android.tools.adtui.RangeTimeScrollBar
import com.android.tools.adtui.TabularLayout
import com.android.tools.adtui.chart.hchart.HTreeChart
import com.android.tools.adtui.chart.hchart.HTreeChartVerticalScrollBar
import com.android.tools.adtui.model.AspectObserver
import com.android.tools.adtui.model.Range
import com.android.tools.adtui.model.axis.AxisComponentModel
import com.android.tools.adtui.model.axis.ResizingAxisComponentModel
import com.android.tools.adtui.model.formatter.BaseAxisFormatter
import com.android.tools.idea.codenavigation.CodeLocation
import com.android.tools.profilers.PinchZoomPanel
import com.android.tools.profilers.ProfilerColors
import com.android.tools.profilers.ProfilerDropDownComponent
import com.android.tools.profilers.ProfilerFlows
import com.android.tools.profilers.ProfilerFonts
import com.android.tools.profilers.Selection
import com.android.tools.profilers.StudioProfilersView
import com.android.tools.profilers.memory.CapturePanelTabContainer
import com.android.tools.profilers.memory.CaptureSelectionAspect
import com.android.tools.profilers.memory.ClassGrouping
import com.android.tools.profilers.memory.MemoryCaptureSelection
import com.android.tools.profilers.memory.adapters.NativeAllocationSampleCaptureObject
import com.android.tools.profilers.memory.adapters.classifiers.NativeCallStackSet
import com.android.tools.profilers.memory.chart.MemoryVisualizationModel.XAxisFilter
import com.android.tools.profilers.selectionOf
import com.google.common.annotations.VisibleForTesting
import com.google.common.base.Strings
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.application.ApplicationManager
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import java.util.concurrent.TimeUnit
import javax.swing.Box
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Class that manages the memory HTreeChart (CallChart). The UI has a dropdown that allows the user to change the X axis of the chart. This
 * class is responsible for rebuilding the chart when the dropdown changes or a filter is applied.
 */
class MemoryVisualizationView
@VisibleForTesting
internal constructor(
  private val selection: MemoryCaptureSelection,
  private val profilersView: StudioProfilersView,
  @get:VisibleForTesting val model: MemoryVisualizationModel,
) : AspectObserver(), CapturePanelTabContainer {
  private val panel: JPanel = JPanel(BorderLayout())
  private val axisFilterFlow: MutableStateFlow<Selection<XAxisFilter>> = ProfilerFlows.createMutableStateFlow(selectionOf(model.axisFilter))
  private val axisFilterDropDown: JComponent
  private var initialClassGrouping: ClassGrouping? = null
  private var isSelected = false
  private var chart: HTreeChart<ClassifierSetHNode>? = null

  constructor(
    selection: MemoryCaptureSelection,
    profilersView: StudioProfilersView,
  ) : this(selection, profilersView, MemoryVisualizationModel())

  init {
    axisFilterDropDown =
      ProfilerDropDownComponent(
        model.axisFilter.toString(),
        "View by",
        null,
        axisFilterFlow,
        null,
        { filter ->
          model.axisFilter = filter
          axisFilterFlow.value = axisFilterFlow.value.select(filter)
          rebuildUI()
        },
        { it.toString() },
      )
  }

  val toolbarComponents: List<Component>
    get() {
      val components: MutableList<Component> = ArrayList()
      val viewByLabel =
        JLabel("View by:").apply {
          foreground = UIUtil.getContextHelpForeground()
          border = JBUI.Borders.empty(1, 12, 0, 0)
        }
      components.add(viewByLabel)
      components.add(axisFilterDropDown)
      return components
    }

  override fun onSelectionChanged(selected: Boolean) {
    isSelected = selected
    if (selected) {
      selection.aspect.addDependency(this).onChange(CaptureSelectionAspect.CURRENT_FILTER) { rebuildUI() }
      initialClassGrouping = selection.selectedHeapSet?.classGrouping ?: return
      // Rebuilding the UI also sets the selected heap to a callstack view.
      rebuildUI()
      // After the heap is setup properly and our UI elements are created select the current heap to apply
      // any filters previously set from other tabs.
      selection.filterHandler.refreshFilterContent()
      // Move focus to the chart after tab layout completes so WASD shortcuts work immediately, unless the
      // tab was switched via keyboard navigation (so arrow keys can keep moving across tabs).
      if (!isKeyEventDispatching()) {
        SwingUtilities.invokeLater {
          val activeChart = chart
          if (isSelected && activeChart != null && activeChart.isShowing) {
            activeChart.requestFocusInWindow()
          }
        }
      }
    } else {
      chart = null
      selection.aspect.removeDependencies(this)
      selection.selectedHeapSet?.classGrouping = initialClassGrouping ?: return
      // After the heap is setup properly back to its initial state select the heap to apply filters previously set from this tab.
      selection.filterHandler.refreshFilterContent()
    }
  }

  private fun rebuildUI() {
    // This is not CPU efficient however it is memory efficient. To make this CPU efficient a copy of the HeapSet would need to be
    // maintained for the Visualization view. Instead of managing a duplicate copy of the HeapSet when the visualization tab is activated,
    // the class grouping is updated. This update forces a rebuild of the model in a hierarchical way as is expected by the HTreeChart.
    selection.selectedHeapSet?.classGrouping =
      if (selection.selectedCapture is NativeAllocationSampleCaptureObject) ClassGrouping.NATIVE_ARRANGE_BY_CALLSTACK
      else ClassGrouping.ARRANGE_BY_CALLSTACK
    panel.removeAll()
    panel.add(createChartPanel(), BorderLayout.CENTER)
    // Revalidate immediately so RepaintManager lays out the new chart before any deferred
    // focus request runs (CapturePanel's ChangeListener runs before BasicTabbedPaneUI's),
    // and so filter / "View by" rebuilds update layout and repaint cleanly.
    panel.revalidate()
    panel.repaint()
  }

  override val component: JComponent
    get() = panel

  private fun createChartPanel(): JPanel {
    // If we don't have a heap selected return an empty panel.
    if (selection.selectedHeapSet == null) {
      chart = null
      return JPanel()
    }

    // The root is hidden, so start it one level up: its children then fill the chart's first row instead of leaving it empty.
    val selected = ClassifierSetHNode(model, selection.selectedHeapSet!!, -1)
    selected.updateChildrenOffsets()
    val captureRange = Range(0.0, selected.end.toDouble())
    val globalRange = Range(captureRange)
    // We use selectionRange here instead of nodeRange, because nodeRange synchronises with selectionRange and vice versa.
    // In other words, there is a constant ratio between them. And the horizontal scrollbar represents selection range within
    // capture range.
    val horizontalScrollBar = RangeTimeScrollBar(globalRange, captureRange, TimeUnit.MICROSECONDS)
    horizontalScrollBar.preferredSize = Dimension(horizontalScrollBar.preferredSize.width, 10)
    val axis = createAxis(model.formatter(), captureRange)
    val chart = createChart(selected, captureRange, globalRange)
    this.chart = chart
    chart.addMouseMotionListener(
      MemoryVisualizationTooltipView(chart, profilersView.component, VisualizationTooltipModel(captureRange, model))
    )
    // The axis labels get a header row of their own, so that the chart rows can't scroll over them. The axis also spans the
    // chart row, where its markers act as grid lines.
    val panel = PinchZoomPanel.forHTreeChart(TabularLayout("*,Fit", "Fit,*,Fit"), chart)
    panel.add(axis, TabularLayout.Constraint(0, 0, 2, 1))
    panel.add(Box.createVerticalStrut(axis.getFontMetrics(axis.font).height), TabularLayout.Constraint(0, 0))
    panel.add(chart, TabularLayout.Constraint(1, 0))
    panel.add(HTreeChartVerticalScrollBar(chart), TabularLayout.Constraint(1, 1))
    panel.add(horizontalScrollBar, TabularLayout.Constraint(2, 0, 1, 2))
    val navigator = profilersView.studioProfilers.ideServices.codeNavigator
    profilersView.ideProfilerComponents.createContextMenuInstaller().installNavigationContextMenu(chart, navigator) {
      getCodeLocation(chart)
    }
    return panel
  }

  private fun getCodeLocation(chart: HTreeChart<ClassifierSetHNode>): CodeLocation? {
    val nativeSet = chart.focusedNode?.data
    if (nativeSet is NativeCallStackSet) {
      if (!Strings.isNullOrEmpty(nativeSet.fileName)) {
        return CodeLocation.Builder(nativeSet.name) // Expects class name but we don't have that so we use the function.
          .setMethodName(nativeSet.name)
          .setFileName(nativeSet.fileName)
          .setLineNumber(nativeSet.lineNumber - 1) // Line numbers from symbolizer are 1 based UI is 0 based.
          .build()
      }
    }
    return null
  }

  private fun createAxis(formatter: BaseAxisFormatter, range: Range): AxisComponent {
    val axisModel: AxisComponentModel = ResizingAxisComponentModel.Builder(range, formatter).build()
    val axis = AxisComponent(axisModel, AxisComponent.AxisOrientation.BOTTOM, true)
    axis.setShowAxisLine(false)
    axis.setMarkerColor(ProfilerColors.CPU_AXIS_GUIDE_COLOR)
    axis.addComponentListener(
      object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) {
          axis.setMarkerLengths(axis.height, 0)
          axis.repaint()
        }
      }
    )
    return axis
  }

  private fun createChart(node: ClassifierSetHNode, range: Range, globalRange: Range): HTreeChart<ClassifierSetHNode> {
    val orientation = HTreeChart.Orientation.TOP_DOWN
    return HTreeChart.Builder<ClassifierSetHNode>(node, range, HeapSetNodeHRenderer())
      // Create a new Range for the global range. This allows the global range to remain fixed while the view range updates.
      .setGlobalXRange(globalRange)
      .setOrientation(orientation)
      .setRootVisible(false)
      .build()
      .apply {
        font = ProfilerFonts.STANDARD_FONT
        isDrawDebugInfo = profilersView.studioProfilers.ideServices.featureConfig.isPerformanceMonitoringEnabled
      }
  }

  private fun isKeyEventDispatching(): Boolean {
    return EventQueue.getCurrentEvent() is KeyEvent ||
      (ApplicationManager.getApplication() != null && IdeEventQueue.getInstance().trueCurrentEvent is KeyEvent)
  }
}
