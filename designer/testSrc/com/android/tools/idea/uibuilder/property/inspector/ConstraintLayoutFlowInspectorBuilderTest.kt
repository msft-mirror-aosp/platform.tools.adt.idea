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
package com.android.tools.idea.uibuilder.property.inspector

import com.android.AndroidXConstants.CLASS_CONSTRAINT_LAYOUT_FLOW
import com.android.AndroidXConstants.CONSTRAINT_LAYOUT
import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_ALPHA
import com.android.SdkConstants.ATTR_FLOW_HORIZONTAL_ALIGN
import com.android.SdkConstants.ATTR_FLOW_HORIZONTAL_BIAS
import com.android.SdkConstants.ATTR_FLOW_HORIZONTAL_GAP
import com.android.SdkConstants.ATTR_FLOW_HORIZONTAL_STYLE
import com.android.SdkConstants.ATTR_FLOW_MAX_ELEMENTS_WRAP
import com.android.SdkConstants.ATTR_FLOW_VERTICAL_ALIGN
import com.android.SdkConstants.ATTR_FLOW_VERTICAL_BIAS
import com.android.SdkConstants.ATTR_FLOW_VERTICAL_GAP
import com.android.SdkConstants.ATTR_FLOW_VERTICAL_STYLE
import com.android.SdkConstants.ATTR_FLOW_WRAP_MODE
import com.android.SdkConstants.ATTR_ORIENTATION
import com.android.SdkConstants.AUTO_URI
import com.android.SdkConstants.FlowAlignment
import com.android.SdkConstants.FlowStyle
import com.android.SdkConstants.TEXT_VIEW
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.model.ToggleButtonPropertyEditorModel
import com.android.tools.idea.uibuilder.property.testutils.InspectorTestUtil
import com.android.tools.idea.uibuilder.property.ui.HorizontalEditorPanel
import com.android.tools.property.panel.api.PropertyEditorModel
import com.android.tools.property.ptable.PTable
import com.android.tools.property.ptable.PTableColumn
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.UIUtil
import icons.StudioIcons.LayoutEditor.Properties.PACKED_HORIZONTAL
import icons.StudioIcons.LayoutEditor.Properties.PACKED_VERTICAL
import icons.StudioIcons.LayoutEditor.Properties.SPREAD_HORIZONTAL
import icons.StudioIcons.LayoutEditor.Properties.SPREAD_INSIDE_HORIZONTAL
import icons.StudioIcons.LayoutEditor.Properties.SPREAD_INSIDE_VERTICAL
import icons.StudioIcons.LayoutEditor.Properties.SPREAD_VERTICAL
import icons.StudioIcons.LayoutEditor.Toolbar.BASELINE_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.BOTTOM_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.HORIZONTAL_CENTER_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.LEFT_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.RIGHT_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.TOP_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.VERTICAL_CENTER_ALIGNED
import java.awt.Color
import javax.swing.Icon
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@RunsInEdt
class ConstraintLayoutFlowInspectorBuilderTest {

  @JvmField @Rule val projectRule = AndroidProjectRule.inMemory()

  @JvmField @Rule val edtRule = EdtRule()

  @Test
  fun testFlowTablesAndEditors() {
    val util = InspectorTestUtil(projectRule, CLASS_CONSTRAINT_LAYOUT_FLOW.newName())
    util.addProperty(ANDROID_URI, ATTR_ORIENTATION, NlPropertyType.ENUM)
    util.addProperty(AUTO_URI, ATTR_FLOW_WRAP_MODE, NlPropertyType.ENUM)
    util.addProperty(AUTO_URI, ATTR_FLOW_MAX_ELEMENTS_WRAP, NlPropertyType.INTEGER)
    util.addProperty(ANDROID_URI, ATTR_ALPHA, NlPropertyType.FLOAT)
    util.addProperty(AUTO_URI, ATTR_FLOW_HORIZONTAL_GAP, NlPropertyType.DIMENSION)
    util.addProperty(AUTO_URI, ATTR_FLOW_HORIZONTAL_BIAS, NlPropertyType.FLOAT)
    util.addProperty(AUTO_URI, ATTR_FLOW_HORIZONTAL_ALIGN, NlPropertyType.ENUM)
    util.addProperty(AUTO_URI, ATTR_FLOW_HORIZONTAL_STYLE, NlPropertyType.ENUM)
    util.addProperty(AUTO_URI, ATTR_FLOW_VERTICAL_GAP, NlPropertyType.DIMENSION)
    util.addProperty(AUTO_URI, ATTR_FLOW_VERTICAL_BIAS, NlPropertyType.FLOAT)
    util.addProperty(AUTO_URI, ATTR_FLOW_VERTICAL_ALIGN, NlPropertyType.ENUM)
    util.addProperty(AUTO_URI, ATTR_FLOW_VERTICAL_STYLE, NlPropertyType.ENUM)

    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    builder.attachToInspector(util.inspector, util.properties)

    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_ORIENTATION,
      AUTO_URI to ATTR_FLOW_WRAP_MODE,
      AUTO_URI to ATTR_FLOW_MAX_ELEMENTS_WRAP,
      AUTO_URI to ATTR_FLOW_HORIZONTAL_ALIGN,
      AUTO_URI to ATTR_FLOW_HORIZONTAL_GAP,
      AUTO_URI to ATTR_FLOW_HORIZONTAL_BIAS,
      AUTO_URI to ATTR_FLOW_HORIZONTAL_STYLE,
      AUTO_URI to ATTR_FLOW_VERTICAL_ALIGN,
      AUTO_URI to ATTR_FLOW_VERTICAL_GAP,
      AUTO_URI to ATTR_FLOW_VERTICAL_BIAS,
      AUTO_URI to ATTR_FLOW_VERTICAL_STYLE,
    )
    assertThat(util.inspector.lines).hasSize(2)

    checkFlowToggleBar(
      util,
      ATTR_FLOW_HORIZONTAL_ALIGN,
      Triple("Align Start", LEFT_ALIGNED, FlowAlignment.START),
      Triple("Align Center", HORIZONTAL_CENTER_ALIGNED, FlowAlignment.CENTER),
      Triple("Align End", RIGHT_ALIGNED, FlowAlignment.END),
    )
    checkFlowToggleBar(
      util,
      ATTR_FLOW_HORIZONTAL_STYLE,
      Triple("Spread", SPREAD_HORIZONTAL, FlowStyle.SPREAD),
      Triple("Spread Inside", SPREAD_INSIDE_HORIZONTAL, FlowStyle.SPREAD_INSIDE),
      Triple("Packed", PACKED_HORIZONTAL, FlowStyle.PACKED),
    )
    checkFlowToggleBar(
      util,
      ATTR_FLOW_VERTICAL_ALIGN,
      Triple("Align Top", TOP_ALIGNED, FlowAlignment.TOP),
      Triple("Align Center", VERTICAL_CENTER_ALIGNED, FlowAlignment.CENTER),
      Triple("Align Bottom", BOTTOM_ALIGNED, FlowAlignment.BOTTOM),
      Triple("Align Baseline", BASELINE_ALIGNED, FlowAlignment.BASELINE),
    )
    checkFlowToggleBar(
      util,
      ATTR_FLOW_VERTICAL_STYLE,
      Triple("Spread", SPREAD_VERTICAL, FlowStyle.SPREAD),
      Triple("Spread Inside", SPREAD_INSIDE_VERTICAL, FlowStyle.SPREAD_INSIDE),
      Triple("Packed", PACKED_VERTICAL, FlowStyle.PACKED),
    )
  }

  private fun checkFlowToggleBar(util: InspectorTestUtil, attrName: String, vararg expected: Triple<String, Icon, String>) {
    val tableLine = util.checkTable(1)
    val item = tableLine.tableModel.items.single { it.name == attrName }
    val table =
      mock<PTable>().apply {
        whenever(gridLineColor).thenReturn(Color.GRAY)
        whenever(backgroundColor).thenReturn(Color.WHITE)
      }

    // Verify cell editor models
    val cellEditor = tableLine.tableUI.tableCellEditorProvider(table, item, PTableColumn.VALUE)
    val editorPanel = UIUtil.findComponentOfType(cellEditor.editorComponent, HorizontalEditorPanel::class.java)!!
    assertThat(editorPanel.model.models).hasSize(expected.size)
    expected.forEachIndexed { index, (description, icon, trueValue) ->
      checkToggleModel(editorPanel.model.models[index], description, icon, trueValue)
    }

    // Verify cell renderer also renders a HorizontalEditorPanel with the same toggles
    val renderer = tableLine.tableUI.tableCellRendererProvider(table, item, PTableColumn.VALUE)
    val rendererComp = renderer.getEditorComponent(table, item, PTableColumn.VALUE, 0, false, false, false)
    val renderedPanel = UIUtil.findComponentOfType(rendererComp, HorizontalEditorPanel::class.java)!!
    assertThat(renderedPanel.model.models).hasSize(expected.size)
  }

  private fun checkToggleModel(model: PropertyEditorModel, description: String, icon: Icon, trueValue: String) {
    val toggle = model as ToggleButtonPropertyEditorModel
    assertThat(toggle.description).isEqualTo(description)
    assertThat(toggle.icon).isEqualTo(icon)
    assertThat(toggle.trueValue).isEqualTo(trueValue)
    assertThat(toggle.falseValue).isEmpty()
  }

  @Test
  fun testNotApplicableForTextView() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    util.addProperty(ANDROID_URI, ATTR_ORIENTATION, NlPropertyType.ENUM)
    val itemProviders = mutableListOf<() -> List<NlPropertyItem>>()
    ConstraintLayoutFlowInspectorBuilder().attachToInspector(util.properties, itemProviders)
    assertThat(itemProviders).isEmpty()
  }

  @Test
  fun testMissingFlowPropertiesDoesNotThrow() {
    val util = InspectorTestUtil(projectRule, CLASS_CONSTRAINT_LAYOUT_FLOW.newName())
    util.addProperty(ANDROID_URI, ATTR_ORIENTATION, NlPropertyType.ENUM)
    val itemProviders = mutableListOf<() -> List<NlPropertyItem>>()
    ConstraintLayoutFlowInspectorBuilder().attachToInspector(util.properties, itemProviders)
    assertThat(itemProviders.flatMap { it() }.map { it.namespace to it.name }).containsExactly(ANDROID_URI to ATTR_ORIENTATION)
  }

  @Test
  fun testNotApplicableForMixedSelection() {
    val util = InspectorTestUtil(projectRule, CLASS_CONSTRAINT_LAYOUT_FLOW.newName(), TEXT_VIEW, parentTag = CONSTRAINT_LAYOUT.newName())
    util.addProperty(ANDROID_URI, ATTR_ORIENTATION, NlPropertyType.ENUM)
    assertThat(ConstraintLayoutFlowInspectorBuilder.isApplicable(util.properties)).isFalse()
    val itemProviders = mutableListOf<() -> List<NlPropertyItem>>()
    ConstraintLayoutFlowInspectorBuilder().attachToInspector(util.properties, itemProviders)
    assertThat(itemProviders).isEmpty()
  }
}
