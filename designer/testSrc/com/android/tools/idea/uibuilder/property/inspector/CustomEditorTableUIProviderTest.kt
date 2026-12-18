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

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_TEXT_ALIGNMENT
import com.android.SdkConstants.ATTR_TEXT_STYLE
import com.android.SdkConstants.TEXT_VIEW
import com.android.SdkConstants.TextAlignment
import com.android.SdkConstants.TextStyle
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.property.NlNewPropertyItem
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.model.ToggleButtonPropertyEditorModel
import com.android.tools.idea.uibuilder.property.testutils.SupportTestUtil
import com.android.tools.idea.uibuilder.property.ui.ToggleButtonsWithDropDownEditor
import com.android.tools.property.panel.api.PropertyEditorModel
import com.android.tools.property.panel.api.TableUIProvider
import com.android.tools.property.panel.impl.ui.ActionButtonBinding
import com.android.tools.property.ptable.PTable
import com.android.tools.property.ptable.PTableCellEditor
import com.android.tools.property.ptable.PTableCellEditorProvider
import com.android.tools.property.ptable.PTableCellRenderer
import com.android.tools.property.ptable.PTableCellRendererProvider
import com.android.tools.property.ptable.PTableColumn
import com.android.tools.property.ptable.PTableItem
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.UIUtil
import java.awt.Color
import javax.swing.JLabel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunsInEdt
class CustomEditorTableUIProviderTest {
  private val projectRule = AndroidProjectRule.inMemory()

  @get:Rule val chain = RuleChain.outerRule(projectRule).around(EdtRule())!!

  private fun mockTable(): PTable =
    mock<PTable>().apply {
      whenever(gridLineColor).thenReturn(Color.GRAY)
      whenever(backgroundColor).thenReturn(Color.WHITE)
    }

  private fun mockProperty(namespace: String, name: String): NlPropertyItem =
    mock<NlPropertyItem>().apply {
      whenever(this.namespace).thenReturn(namespace)
      whenever(this.name).thenReturn(name)
    }

  private fun fakeBaseProvider(baseRenderer: PTableCellRenderer, baseEditor: PTableCellEditor): TableUIProvider =
    object : TableUIProvider {
      override val tableCellRendererProvider =
        object : PTableCellRendererProvider {
          override fun invoke(table: PTable, property: PTableItem, column: PTableColumn) = baseRenderer
        }
      override val tableCellEditorProvider =
        object : PTableCellEditorProvider {
          override fun invoke(table: PTable, property: PTableItem, column: PTableColumn) = baseEditor
        }
    }

  @Test
  fun testRendererCacheReuseRebuildAndDelegation() {
    val baseRenderer: PTableCellRenderer = mock()
    val baseEditor: PTableCellEditor = mock()
    val base = fakeBaseProvider(baseRenderer, baseEditor)

    var factoryCalls = 0
    val wrapped =
      base.withCustomEditors(
        mapOf(
          (ANDROID_URI to ATTR_TEXT_ALIGNMENT) to
            { _ ->
              factoryCalls++
              mock<PropertyEditorModel>() to JLabel("custom-$factoryCalls")
            }
        )
      )

    val table = mockTable()
    val item1 = mockProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT)
    val item2 = mockProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT)

    // NAME column always delegates to base
    assertThat(wrapped.tableCellRendererProvider(table, item1, PTableColumn.NAME)).isSameAs(baseRenderer)
    assertThat(wrapped.tableCellEditorProvider(table, item1, PTableColumn.NAME)).isSameAs(baseEditor)

    // VALUE column caches renderer for the same item instance
    val r1 = wrapped.tableCellRendererProvider(table, item1, PTableColumn.VALUE)
    val c1 = r1.getEditorComponent(table, item1, PTableColumn.VALUE, 0, false, false, false)
    val c1Again = r1.getEditorComponent(table, item1, PTableColumn.VALUE, 0, true, true, false)
    assertThat(c1Again).isSameAs(c1)
    assertThat(factoryCalls).isEqualTo(1)

    // Different item instance triggers rebuild
    val r2 = wrapped.tableCellRendererProvider(table, item2, PTableColumn.VALUE)
    val c2 = r2.getEditorComponent(table, item2, PTableColumn.VALUE, 0, false, false, false)
    assertThat(c2).isNotSameAs(c1)
    assertThat(factoryCalls).isEqualTo(2)

    // updateUI clears the renderer cache so the same item rebuilds
    wrapped.tableCellRendererProvider.updateUI()
    val c2AfterThemeChange =
      wrapped
        .tableCellRendererProvider(table, item2, PTableColumn.VALUE)
        .getEditorComponent(table, item2, PTableColumn.VALUE, 0, false, false, false)
    assertThat(c2AfterThemeChange).isNotSameAs(c2)
    assertThat(factoryCalls).isEqualTo(3)

    // resetCache clears the renderer cache so the same item rebuilds and drops old item references
    wrapped.resetCache()
    val c2AfterReset =
      wrapped
        .tableCellRendererProvider(table, item2, PTableColumn.VALUE)
        .getEditorComponent(table, item2, PTableColumn.VALUE, 0, false, false, false)!!
    assertThat(c2AfterReset).isNotSameAs(c2AfterThemeChange)
    assertThat(factoryCalls).isEqualTo(4)

    // Renderer wrapper panel stays opaque (so hover background paints) and resets stale backgrounds on reuse
    c2AfterReset.background = Color.RED
    wrapped
      .tableCellRendererProvider(table, item2, PTableColumn.VALUE)
      .getEditorComponent(table, item2, PTableColumn.VALUE, 0, false, false, false)
    assertThat(c2AfterReset.isOpaque).isTrue()
    assertThat(c2AfterReset.background).isEqualTo(UIUtil.TRANSPARENT_COLOR)
  }

  @Test
  fun testTextToggleEditorsFallbackWhenFactoryReturnsNull() {
    val baseRenderer: PTableCellRenderer = mock()
    val baseEditor: PTableCellEditor = mock()
    val base = fakeBaseProvider(baseRenderer, baseEditor)

    val wrapped = base.withTextToggleEditors()
    val table = mockTable()

    // Non-flags textStyle falls back to base
    val plainTextStyle = mockProperty(ANDROID_URI, ATTR_TEXT_STYLE)
    assertThat(wrapped.tableCellRendererProvider(table, plainTextStyle, PTableColumn.VALUE)).isSameAs(baseRenderer)
    assertThat(wrapped.tableCellEditorProvider(table, plainTextStyle, PTableColumn.VALUE)).isSameAs(baseEditor)

    // NlNewPropertyItem for textAlignment falls back to base
    val newAlignment: NlNewPropertyItem = mock()
    whenever(newAlignment.namespace).thenReturn(ANDROID_URI)
    whenever(newAlignment.name).thenReturn(ATTR_TEXT_ALIGNMENT)
    assertThat(wrapped.tableCellRendererProvider(table, newAlignment, PTableColumn.VALUE)).isSameAs(baseRenderer)
    assertThat(wrapped.tableCellEditorProvider(table, newAlignment, PTableColumn.VALUE)).isSameAs(baseEditor)

    // Flags textStyle missing required bold/italic flags falls back to base
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val incompleteFlags = util.makeFlagsProperty(ANDROID_URI, ATTR_TEXT_STYLE, listOf(TextStyle.VALUE_BOLD))
    assertThat(wrapped.tableCellRendererProvider(table, incompleteFlags, PTableColumn.VALUE)).isSameAs(baseRenderer)
    assertThat(wrapped.tableCellEditorProvider(table, incompleteFlags, PTableColumn.VALUE)).isSameAs(baseEditor)
  }

  @Test
  fun testTextStyleAndTextAlignmentPositivePathsAndRendererSelection() {
    val baseRenderer: PTableCellRenderer = mock()
    val baseEditor: PTableCellEditor = mock()
    val wrapped = fakeBaseProvider(baseRenderer, baseEditor).withTextToggleEditors()
    val table = mockTable()
    val util = SupportTestUtil(projectRule, TEXT_VIEW)

    // textStyle: ToggleButtonsWithDropDownEditor with Bold/Italic toggles and normal/bold/italic dropdown
    val textStyle =
      util.makeFlagsProperty(ANDROID_URI, ATTR_TEXT_STYLE, listOf(TextStyle.VALUE_NORMAL, TextStyle.VALUE_BOLD, TextStyle.VALUE_ITALIC))
    val styleEditor = wrapped.tableCellEditorProvider(table, textStyle, PTableColumn.VALUE)
    val styleDropDown = UIUtil.findComponentOfType(styleEditor.editorComponent, ToggleButtonsWithDropDownEditor::class.java)!!
    assertThat(styleDropDown.model.dropDownValues)
      .containsExactly(TextStyle.VALUE_NORMAL, TextStyle.VALUE_BOLD, TextStyle.VALUE_ITALIC)
      .inOrder()
    val stylePanel = styleDropDown.iconPanel
    assertThat(stylePanel.model.models).hasSize(2)
    (stylePanel.model.models[0] as ToggleButtonPropertyEditorModel).selected = true
    assertThat(textStyle.value).isEqualTo(TextStyle.VALUE_BOLD)
    assertThat(styleDropDown.model.showIcons).isTrue()
    (stylePanel.model.models[1] as ToggleButtonPropertyEditorModel).selected = true
    assertThat(textStyle.value).isEqualTo("${TextStyle.VALUE_BOLD}|${TextStyle.VALUE_ITALIC}")
    assertThat(styleDropDown.model.showIcons).isTrue()

    // Selecting "normal" switches to label mode; selecting "bold" switches back to icon mode
    styleDropDown.model.selectValue(TextStyle.VALUE_NORMAL)
    assertThat(textStyle.value).isEqualTo(TextStyle.VALUE_NORMAL)
    assertThat(styleDropDown.model.showIcons).isFalse()
    assertThat(styleDropDown.valueLabel.text).isEqualTo(TextStyle.VALUE_NORMAL)

    // Renderer toggles isOpaque/background on isSelected && hasFocus for ToggleButtonsWithDropDownEditor
    val styleRenderer = wrapped.tableCellRendererProvider(table, textStyle, PTableColumn.VALUE)
    val selectedStyleComp = styleRenderer.getEditorComponent(table, textStyle, PTableColumn.VALUE, 0, true, true, false)!!
    val renderedStylePanel = UIUtil.findComponentOfType(selectedStyleComp, ToggleButtonsWithDropDownEditor::class.java)!!
    assertThat(renderedStylePanel.isOpaque).isTrue()
    assertThat(renderedStylePanel.background).isEqualTo(UIUtil.getTableSelectionBackground(true))

    styleRenderer.getEditorComponent(table, textStyle, PTableColumn.VALUE, 0, false, false, false)
    assertThat(renderedStylePanel.isOpaque).isFalse()
    assertThat(renderedStylePanel.background).isEqualTo(UIUtil.TRANSPARENT_COLOR)

    // textAlignment: ToggleButtonsWithDropDownEditor wrapped in ActionButtonBinding with default values fallback
    val textAlignment = util.makeProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.ENUM)
    val alignEditor = wrapped.tableCellEditorProvider(table, textAlignment, PTableColumn.VALUE)
    assertThat(UIUtil.findComponentOfType(alignEditor.editorComponent, ActionButtonBinding::class.java)).isNotNull()
    val toggleWithDropDown = UIUtil.findComponentOfType(alignEditor.editorComponent, ToggleButtonsWithDropDownEditor::class.java)!!
    assertThat(toggleWithDropDown.model.iconPanelModel.models).hasSize(5)
    assertThat(toggleWithDropDown.model.dropDownValues).contains(TextAlignment.GRAVITY)

    // Renderer toggles isOpaque/background on isSelected && hasFocus for ToggleButtonsWithDropDownEditor
    val alignRenderer = wrapped.tableCellRendererProvider(table, textAlignment, PTableColumn.VALUE)
    val selectedAlignComp = alignRenderer.getEditorComponent(table, textAlignment, PTableColumn.VALUE, 0, true, true, false)!!
    val renderedAlignPanel = UIUtil.findComponentOfType(selectedAlignComp, ToggleButtonsWithDropDownEditor::class.java)!!
    assertThat(renderedAlignPanel.isOpaque).isTrue()
    assertThat(renderedAlignPanel.background).isEqualTo(UIUtil.getTableSelectionBackground(true))

    alignRenderer.getEditorComponent(table, textAlignment, PTableColumn.VALUE, 0, false, false, false)
    assertThat(renderedAlignPanel.isOpaque).isFalse()
    assertThat(renderedAlignPanel.background).isEqualTo(UIUtil.TRANSPARENT_COLOR)

    // setBounds recursively lays out nested ActionButtons so table tooltip lookup finds them
    selectedAlignComp.setBounds(0, 0, 180, 28)
    val nestedButtons = UIUtil.findComponentsOfType(selectedAlignComp, ActionButton::class.java)
    assertThat(nestedButtons).hasSize(5)
    assertThat(nestedButtons.all { it.width > 0 && it.height > 0 }).isTrue()
  }

  @Test
  fun testCellEditorDelegationAndClose() {
    val baseRenderer: PTableCellRenderer = mock()
    val baseEditor: PTableCellEditor = mock()
    val model: PropertyEditorModel = mock()
    whenever(model.value).thenReturn("center")
    whenever(model.cancelEditing()).thenReturn(false)

    val wrapped =
      fakeBaseProvider(baseRenderer, baseEditor)
        .withCustomEditors(mapOf((ANDROID_URI to ATTR_TEXT_ALIGNMENT) to { _ -> model to JLabel("custom") }))

    val table = mockTable()
    val otherTable = mockTable()
    val item = mockProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT)
    val cellEditor = wrapped.tableCellEditorProvider(table, item, PTableColumn.VALUE)

    assertThat(cellEditor.editorComponent).isNotNull()
    assertThat(cellEditor.value).isEqualTo("center")
    assertThat(cellEditor.cancelEditing()).isFalse()
    cellEditor.requestFocus()
    cellEditor.refresh()
    verify(model).requestFocus()

    // Closing with a different table keeps state intact
    cellEditor.close(otherTable)
    assertThat(cellEditor.editorComponent).isNotNull()
    assertThat(cellEditor.value).isEqualTo("center")

    // Closing with the owning table clears references
    cellEditor.close(table)
    assertThat(cellEditor.editorComponent).isNull()
    assertThat(cellEditor.value).isNull()
    assertThat(cellEditor.cancelEditing()).isTrue()
  }
}
