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
package com.android.tools.idea.uibuilder.property.inspector

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_CONTENT_DESCRIPTION
import com.android.SdkConstants.ATTR_FONT_FAMILY
import com.android.SdkConstants.ATTR_LINE_SPACING_EXTRA
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.ATTR_TEXT_ALIGNMENT
import com.android.SdkConstants.ATTR_TEXT_ALL_CAPS
import com.android.SdkConstants.ATTR_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_TEXT_COLOR
import com.android.SdkConstants.ATTR_TEXT_SIZE
import com.android.SdkConstants.ATTR_TEXT_STYLE
import com.android.SdkConstants.ATTR_TYPEFACE
import com.android.SdkConstants.TEXT_VIEW
import com.android.SdkConstants.TOOLS_URI
import com.android.SdkConstants.TextAlignment
import com.android.SdkConstants.TextStyle
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.model.HorizontalEditorPanelModel
import com.android.tools.idea.uibuilder.property.model.ToggleButtonPropertyEditorModel
import com.android.tools.idea.uibuilder.property.testutils.InspectorTestUtil
import com.android.tools.idea.uibuilder.property.ui.HorizontalEditorPanel
import com.android.tools.idea.uibuilder.property.ui.ToggleButtonsWithDropDownEditor
import com.android.tools.property.panel.api.PropertyEditorModel
import com.android.tools.property.ptable.PTable
import com.android.tools.property.ptable.PTableColumn
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.UIUtil
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_CENTER
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_LAYOUT_LEFT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_LAYOUT_RIGHT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_LEFT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_RIGHT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_STYLE_BOLD
import icons.StudioIcons.LayoutEditor.Properties.TEXT_STYLE_ITALIC
import javax.swing.Icon
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock

@RunsInEdt
class TextViewInspectorBuilderTest {
  @JvmField @Rule val projectRule = AndroidProjectRule.inMemory()

  @JvmField @Rule val edtRule = EdtRule()

  @Test
  fun testAvailableWithRequiredPropertiesPresent() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    val builder = TextViewInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addRequiredProperties(util)
    attachTextView(builder, util, generator)
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_TEXT,
      TOOLS_URI to ATTR_TEXT,
      ANDROID_URI to ATTR_CONTENT_DESCRIPTION,
      ANDROID_URI to ATTR_TEXT_APPEARANCE,
      ANDROID_URI to ATTR_TYPEFACE,
      ANDROID_URI to ATTR_TEXT_SIZE,
      ANDROID_URI to ATTR_LINE_SPACING_EXTRA,
      ANDROID_URI to ATTR_TEXT_COLOR,
      ANDROID_URI to ATTR_TEXT_STYLE,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testOptionalPropertiesPresent() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    val builder = TextViewInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addRequiredProperties(util)
    util.addProperty(ANDROID_URI, ATTR_FONT_FAMILY, NlPropertyType.STRING)
    addOptionalProperties(util)
    attachTextView(builder, util, generator)
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_TEXT,
      TOOLS_URI to ATTR_TEXT,
      ANDROID_URI to ATTR_CONTENT_DESCRIPTION,
      ANDROID_URI to ATTR_TEXT_APPEARANCE,
      ANDROID_URI to ATTR_FONT_FAMILY,
      ANDROID_URI to ATTR_TYPEFACE,
      ANDROID_URI to ATTR_TEXT_SIZE,
      ANDROID_URI to ATTR_LINE_SPACING_EXTRA,
      ANDROID_URI to ATTR_TEXT_COLOR,
      ANDROID_URI to ATTR_TEXT_STYLE,
      ANDROID_URI to ATTR_TEXT_ALIGNMENT,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testTextStyleModel() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    addRequiredProperties(util)
    addOptionalProperties(util)
    builder.attachToInspector(util.inspector, util.properties)
    assertThat(util.inspector.lines).hasSize(2)
    val line = getCustomEditorModel(util, ATTR_TEXT_STYLE)
    assertThat(line.models).hasSize(2)
    checkToggleButtonModel(line.models[0], "Bold", TEXT_STYLE_BOLD, "true", "false")
    checkToggleButtonModel(line.models[1], "Italics", TEXT_STYLE_ITALIC, "true", "false")
  }

  @Test
  fun testTextAlignmentModel() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    addRequiredProperties(util)
    addOptionalProperties(util)
    builder.attachToInspector(util.inspector, util.properties)
    assertThat(util.inspector.lines).hasSize(2)
    val tableLine = util.checkTable(1)
    val item = tableLine.tableModel.items.single { it.name == ATTR_TEXT_ALIGNMENT }
    val cellEditor = tableLine.tableUI.tableCellEditorProvider(mock<PTable>(), item, PTableColumn.VALUE)
    val editor = UIUtil.findComponentOfType(cellEditor.editorComponent, ToggleButtonsWithDropDownEditor::class.java)!!
    val line = editor.model.iconPanelModel
    assertThat(line.models).hasSize(5)
    checkToggleButtonModel(line.models[0], "Align Start of View", TEXT_ALIGN_LAYOUT_LEFT, TextAlignment.VIEW_START)
    checkToggleButtonModel(line.models[1], "Align Start of Text", TEXT_ALIGN_LEFT, TextAlignment.TEXT_START)
    checkToggleButtonModel(line.models[2], "Align Center", TEXT_ALIGN_CENTER, TextAlignment.CENTER)
    checkToggleButtonModel(line.models[3], "Align End of Text", TEXT_ALIGN_RIGHT, TextAlignment.TEXT_END)
    checkToggleButtonModel(line.models[4], "Align End of View", TEXT_ALIGN_LAYOUT_RIGHT, TextAlignment.VIEW_END)
    assertThat(editor.model.dropDownValues)
      .containsExactly(
        TextAlignment.INHERIT,
        TextAlignment.GRAVITY,
        TextAlignment.TEXT_START,
        TextAlignment.TEXT_END,
        TextAlignment.CENTER,
        TextAlignment.VIEW_START,
        TextAlignment.VIEW_END,
      )
      .inOrder()
  }

  private fun getCustomEditorModel(util: InspectorTestUtil, attrName: String): HorizontalEditorPanelModel {
    val tableLine = util.checkTable(1)
    val item = tableLine.tableModel.items.single { it.name == attrName }
    val cellEditor = tableLine.tableUI.tableCellEditorProvider(mock<PTable>(), item, PTableColumn.VALUE)
    val panel = UIUtil.findComponentOfType(cellEditor.editorComponent, HorizontalEditorPanel::class.java)!!
    return panel.model
  }

  private fun checkToggleButtonModel(
    model: PropertyEditorModel,
    description: String,
    icon: Icon,
    trueValue: String,
    falseValue: String = "",
  ) {
    val toggleModel = model as ToggleButtonPropertyEditorModel
    assertThat(toggleModel.description).isEqualTo(description)
    assertThat(toggleModel.icon).isEqualTo(icon)
    assertThat(toggleModel.trueValue).isEqualTo(trueValue)
    assertThat(toggleModel.falseValue).isEqualTo(falseValue)
  }

  @Test
  fun testNotAvailableWhenMissingRequiredProperty() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    val builder = TextViewInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    for (missing in TextViewInspectorBuilder.REQUIRED_PROPERTIES) {
      addRequiredProperties(util)
      util.removeProperty(ANDROID_URI, missing)
      attachTextView(builder, util, generator)
      assertThat(util.inspector.lines).isEmpty()
    }
  }

  @Test
  fun testExpandableSections() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    val builder = TextViewInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addRequiredProperties(util)
    util.addProperty(ANDROID_URI, ATTR_FONT_FAMILY, NlPropertyType.STRING)
    attachTextView(builder, util, generator)
    assertThat(util.inspector.lines).hasSize(2)
    val title = util.inspector.lines[0]
    assertThat(title.expandable).isTrue()
    assertThat(title.expanded).isTrue()
    assertThat(title.children).containsExactly(util.inspector.lines[1]).inOrder()
  }

  private fun attachTextView(
    builder: TextViewInspectorBuilder,
    util: InspectorTestUtil,
    generator: CommonAttributesInspectorBuilder.TitleGenerator,
  ) = attachCommonSubBuilder(util, generator) { builder.attachToInspector(util.properties, it) }

  private fun addRequiredProperties(util: InspectorTestUtil) {
    util.addProperty(ANDROID_URI, ATTR_TEXT, NlPropertyType.STRING)
    util.addProperty(ANDROID_URI, ATTR_CONTENT_DESCRIPTION, NlPropertyType.STRING)
    util.addProperty(ANDROID_URI, ATTR_TEXT_APPEARANCE, NlPropertyType.STYLE)
    util.addProperty(ANDROID_URI, ATTR_TYPEFACE, NlPropertyType.STRING)
    util.addProperty(ANDROID_URI, ATTR_TEXT_SIZE, NlPropertyType.FONT_SIZE)
    util.addProperty(ANDROID_URI, ATTR_LINE_SPACING_EXTRA, NlPropertyType.DIMENSION)
    util.addProperty(ANDROID_URI, ATTR_TEXT_STYLE, NlPropertyType.STRING)
    util.addFlagsProperty(ANDROID_URI, ATTR_TEXT_STYLE, listOf(TextStyle.VALUE_BOLD, TextStyle.VALUE_ITALIC))
    util.addProperty(ANDROID_URI, ATTR_TEXT_ALL_CAPS, NlPropertyType.THREE_STATE_BOOLEAN)
    util.addProperty(ANDROID_URI, ATTR_TEXT_COLOR, NlPropertyType.COLOR)
  }

  private fun addOptionalProperties(util: InspectorTestUtil) {
    util.addProperty(ANDROID_URI, ATTR_FONT_FAMILY, NlPropertyType.STRING)
    util.addProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.STRING)
  }
}
