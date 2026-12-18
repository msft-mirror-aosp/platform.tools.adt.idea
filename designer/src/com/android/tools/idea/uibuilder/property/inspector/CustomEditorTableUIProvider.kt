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
import com.android.SdkConstants.ATTR_FLOW_HORIZONTAL_ALIGN
import com.android.SdkConstants.ATTR_FLOW_HORIZONTAL_STYLE
import com.android.SdkConstants.ATTR_FLOW_VERTICAL_ALIGN
import com.android.SdkConstants.ATTR_FLOW_VERTICAL_STYLE
import com.android.SdkConstants.ATTR_TEXT_ALIGNMENT
import com.android.SdkConstants.ATTR_TEXT_STYLE
import com.android.SdkConstants.AUTO_URI
import com.android.SdkConstants.FlowAlignment
import com.android.SdkConstants.FlowStyle
import com.android.SdkConstants.TextAlignment
import com.android.SdkConstants.TextStyle
import com.android.tools.idea.uibuilder.property.NlFlagsPropertyItem
import com.android.tools.idea.uibuilder.property.NlNewPropertyItem
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.idea.uibuilder.property.model.HorizontalEditorPanelModel
import com.android.tools.idea.uibuilder.property.model.ToggleButtonPropertyEditorModel
import com.android.tools.idea.uibuilder.property.model.ToggleButtonsWithDropDownEditorModel
import com.android.tools.idea.uibuilder.property.ui.HorizontalEditorPanel
import com.android.tools.idea.uibuilder.property.ui.ToggleButtonPropertyEditor
import com.android.tools.idea.uibuilder.property.ui.ToggleButtonsWithDropDownEditor
import com.android.tools.property.panel.api.PropertyEditorModel
import com.android.tools.property.panel.api.TableUIProvider
import com.android.tools.property.panel.impl.ui.ActionButtonBinding
import com.android.tools.property.ptable.DefaultPTableCellEditor
import com.android.tools.property.ptable.PTable
import com.android.tools.property.ptable.PTableCellEditor
import com.android.tools.property.ptable.PTableCellEditorProvider
import com.android.tools.property.ptable.PTableCellRenderer
import com.android.tools.property.ptable.PTableCellRendererProvider
import com.android.tools.property.ptable.PTableColumn
import com.android.tools.property.ptable.PTableItem
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import icons.StudioIcons.LayoutEditor.Properties.PACKED_HORIZONTAL
import icons.StudioIcons.LayoutEditor.Properties.PACKED_VERTICAL
import icons.StudioIcons.LayoutEditor.Properties.SPREAD_HORIZONTAL
import icons.StudioIcons.LayoutEditor.Properties.SPREAD_INSIDE_HORIZONTAL
import icons.StudioIcons.LayoutEditor.Properties.SPREAD_INSIDE_VERTICAL
import icons.StudioIcons.LayoutEditor.Properties.SPREAD_VERTICAL
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_CENTER
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_LAYOUT_LEFT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_LAYOUT_RIGHT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_LEFT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_RIGHT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_STYLE_BOLD
import icons.StudioIcons.LayoutEditor.Properties.TEXT_STYLE_ITALIC
import icons.StudioIcons.LayoutEditor.Toolbar.BASELINE_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.BOTTOM_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.HORIZONTAL_CENTER_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.LEFT_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.RIGHT_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.TOP_ALIGNED
import icons.StudioIcons.LayoutEditor.Toolbar.VERTICAL_CENTER_ALIGNED
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Wraps a [TableUIProvider] so specific `(namespace, name)` properties render and edit with custom [PropertyEditorModel]/[JComponent]
 * controls in [PTableColumn.VALUE], while delegating column 0 and all other properties to the wrapped provider.
 */
internal fun TableUIProvider.withCustomEditors(
  customEditors: Map<Pair<String, String>, (NlPropertyItem) -> Pair<PropertyEditorModel, JComponent>?>
): CustomEditorTableUIProvider = CustomEditorTableUIProvider(this, customEditors)

internal class CustomEditorTableUIProvider(
  private val base: TableUIProvider,
  private val customEditors: Map<Pair<String, String>, (NlPropertyItem) -> Pair<PropertyEditorModel, JComponent>?>,
) : TableUIProvider {
  private val rendererCache = mutableMapOf<Pair<String, String>, CachedRenderer>()

  fun resetCache() {
    rendererCache.clear()
  }

  private fun lookup(
    property: PTableItem,
    column: PTableColumn,
  ): Pair<NlPropertyItem, (NlPropertyItem) -> Pair<PropertyEditorModel, JComponent>?>? {
    if (column != PTableColumn.VALUE) return null
    val nlProperty = property as? NlPropertyItem ?: return null
    val factory = customEditors[nlProperty.namespace to nlProperty.name] ?: return null
    return nlProperty to factory
  }

  private val customRenderer =
    object : PTableCellRenderer {
      override fun getEditorComponent(
        table: PTable,
        item: PTableItem,
        column: PTableColumn,
        depth: Int,
        isSelected: Boolean,
        hasFocus: Boolean,
        isExpanded: Boolean,
      ): JComponent? {
        val (nlProperty, factory) =
          lookup(item, column)
            ?: return base
              .tableCellRendererProvider(table, item, column)
              .getEditorComponent(table, item, column, depth, isSelected, hasFocus, isExpanded)
        val key = nlProperty.namespace to nlProperty.name
        val entry =
          getOrCreateRenderer(key, nlProperty, factory, table)
            ?: return base
              .tableCellRendererProvider(table, item, column)
              .getEditorComponent(table, item, column, depth, isSelected, hasFocus, isExpanded)
        entry.panel.background = UIUtil.TRANSPARENT_COLOR
        entry.model.isUsedInRendererWithSelection = isSelected && hasFocus
        entry.model.refresh()
        return entry.panel
      }
    }

  override val tableCellRendererProvider =
    object : PTableCellRendererProvider {
      override fun invoke(table: PTable, property: PTableItem, column: PTableColumn): PTableCellRenderer {
        val (nlProperty, factory) = lookup(property, column) ?: return base.tableCellRendererProvider(table, property, column)
        val key = nlProperty.namespace to nlProperty.name
        getOrCreateRenderer(key, nlProperty, factory, table) ?: return base.tableCellRendererProvider(table, property, column)
        return customRenderer
      }

      override fun updateUI() {
        rendererCache.clear()
        base.tableCellRendererProvider.updateUI()
      }
    }

  override val tableCellEditorProvider =
    object : PTableCellEditorProvider {
      override fun invoke(table: PTable, property: PTableItem, column: PTableColumn): PTableCellEditor {
        val (nlProperty, factory) = lookup(property, column) ?: return base.tableCellEditorProvider(table, property, column)
        val (model, comp) = factory(nlProperty) ?: return base.tableCellEditorProvider(table, property, column)
        val wrapper =
          JPanel(BorderLayout()).apply {
            border = JBUI.Borders.customLine(table.gridLineColor, 0, 1, 0, 0)
            background = table.backgroundColor
            add(comp, BorderLayout.CENTER)
          }
        model.refresh()
        return object : DefaultPTableCellEditor() {
          private var currentTable: PTable? = table
          private var currentModel: PropertyEditorModel? = model
          override var editorComponent: JComponent? = wrapper
            private set

          override val value: String?
            get() = currentModel?.value

          override fun requestFocus() {
            currentModel?.requestFocus()
          }

          override fun cancelEditing(): Boolean = currentModel?.cancelEditing() ?: true

          override fun refresh() {
            currentModel?.refresh()
          }

          override fun close(oldTable: PTable) {
            if (currentTable == oldTable) {
              currentTable = null
              currentModel = null
              editorComponent = null
            }
          }
        }
      }

      override fun updateUI() {
        base.tableCellEditorProvider.updateUI()
      }
    }

  private fun getOrCreateRenderer(
    key: Pair<String, String>,
    item: NlPropertyItem,
    factory: (NlPropertyItem) -> Pair<PropertyEditorModel, JComponent>?,
    table: PTable,
  ): CachedRenderer? {
    val existing = rendererCache[key]
    if (existing != null && existing.item === item) {
      return existing
    }
    val (model, comp) = factory(item) ?: return null
    val panel =
      object : JPanel(BorderLayout()) {
          override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
            super.setBounds(x, y, width, height)
            layoutRecursively(this)
          }
        }
        .apply {
          background = UIUtil.TRANSPARENT_COLOR
          border = JBUI.Borders.customLine(table.gridLineColor, 0, 1, 0, 0)
          add(comp, BorderLayout.CENTER)
        }
    return CachedRenderer(item, model, panel).also { rendererCache[key] = it }
  }
}

private fun layoutRecursively(component: Component) {
  component.doLayout()
  if (component is Container) {
    for (child in component.components) {
      layoutRecursively(child)
    }
  }
}

private class CachedRenderer(val item: NlPropertyItem, val model: PropertyEditorModel, val panel: JPanel)

private val TEXT_TOGGLE_EDITORS: Map<Pair<String, String>, (NlPropertyItem) -> Pair<PropertyEditorModel, JComponent>?> =
  mapOf((ANDROID_URI to ATTR_TEXT_STYLE) to ::createTextStyleEditor, (ANDROID_URI to ATTR_TEXT_ALIGNMENT) to ::createTextAlignmentEditor)

/**
 * Wraps a [TableUIProvider] with toggle-button editors for `android:textStyle` and `android:textAlignment`.
 *
 * `NlPropertiesProvider` creates `android:textStyle` as a non-expandable `NlFlagsPropertyItem` specifically for these toggle buttons, so
 * any attribute table displaying `android:textStyle` should use this wrapper.
 */
internal fun TableUIProvider.withTextToggleEditors(): CustomEditorTableUIProvider = withCustomEditors(TEXT_TOGGLE_EDITORS)

/** Wraps a [TableUIProvider] with toggle-button editors for TextView (`textStyle`, `textAlignment`) and ConstraintLayout `Flow`. */
internal fun TableUIProvider.withCommonToggleEditors(): CustomEditorTableUIProvider =
  withCustomEditors(
    TEXT_TOGGLE_EDITORS +
      mapOf(
        (AUTO_URI to ATTR_FLOW_HORIZONTAL_ALIGN) to ::createFlowHorizontalAlignmentEditor,
        (AUTO_URI to ATTR_FLOW_HORIZONTAL_STYLE) to ::createFlowHorizontalStyleEditor,
        (AUTO_URI to ATTR_FLOW_VERTICAL_ALIGN) to ::createFlowVerticalAlignmentEditor,
        (AUTO_URI to ATTR_FLOW_VERTICAL_STYLE) to ::createFlowVerticalStyleEditor,
      )
  )

private val DEFAULT_TEXT_STYLE_VALUES = listOf(TextStyle.VALUE_NORMAL, TextStyle.VALUE_BOLD, TextStyle.VALUE_ITALIC)

private fun createTextStyleEditor(property: NlPropertyItem): Pair<PropertyEditorModel, JComponent>? {
  val textStyle = property as? NlFlagsPropertyItem ?: return null
  val flagNames = textStyle.children.mapTo(mutableSetOf()) { it.name }
  if (TextStyle.VALUE_BOLD !in flagNames || TextStyle.VALUE_ITALIC !in flagNames) return null
  val bold = textStyle.flag(TextStyle.VALUE_BOLD)
  val italic = textStyle.flag(TextStyle.VALUE_ITALIC)
  val values = property.definition?.values?.takeIf { it.isNotEmpty() }?.toList() ?: DEFAULT_TEXT_STYLE_VALUES
  val model =
    ToggleButtonsWithDropDownEditorModel(
      textStyle,
      values,
      isIconValue = { value ->
        value.split('|').all {
          val flag = it.trim()
          flag == TextStyle.VALUE_BOLD || flag == TextStyle.VALUE_ITALIC
        }
      },
    )
  val editor = ToggleButtonsWithDropDownEditor(model)
  editor.addToggleIcon(bold, "Bold", TEXT_STYLE_BOLD, "true", "false")
  editor.addToggleIcon(italic, "Italics", TEXT_STYLE_ITALIC, "true", "false")
  // Wrap in ActionButtonBinding to reserve the browse-button column so the dropdown chevron aligns with other dropdown rows.
  return model to ActionButtonBinding(model, editor)
}

private val DEFAULT_TEXT_ALIGNMENT_VALUES =
  listOf(
    TextAlignment.INHERIT,
    TextAlignment.GRAVITY,
    TextAlignment.TEXT_START,
    TextAlignment.TEXT_END,
    TextAlignment.CENTER,
    TextAlignment.VIEW_START,
    TextAlignment.VIEW_END,
  )

private fun createTextAlignmentEditor(property: NlPropertyItem): Pair<PropertyEditorModel, JComponent>? {
  if (property is NlNewPropertyItem) return null
  val values = property.definition?.values?.takeIf { it.isNotEmpty() }?.toList() ?: DEFAULT_TEXT_ALIGNMENT_VALUES
  val model = ToggleButtonsWithDropDownEditorModel(property, values)
  val editor = ToggleButtonsWithDropDownEditor(model)
  editor.addToggleIcon(property, "Align Start of View", TEXT_ALIGN_LAYOUT_LEFT, TextAlignment.VIEW_START)
  editor.addToggleIcon(property, "Align Start of Text", TEXT_ALIGN_LEFT, TextAlignment.TEXT_START)
  editor.addToggleIcon(property, "Align Center", TEXT_ALIGN_CENTER, TextAlignment.CENTER)
  editor.addToggleIcon(property, "Align End of Text", TEXT_ALIGN_RIGHT, TextAlignment.TEXT_END)
  editor.addToggleIcon(property, "Align End of View", TEXT_ALIGN_LAYOUT_RIGHT, TextAlignment.VIEW_END)
  // Wrap in ActionButtonBinding to reserve the browse-button column so the dropdown chevron aligns with other dropdown rows.
  return model to ActionButtonBinding(model, editor)
}

private fun ToggleButtonsWithDropDownEditor.addToggleIcon(
  property: NlPropertyItem,
  description: String,
  icon: Icon,
  trueValue: String,
  falseValue: String = "",
) {
  val toggleModel = ToggleButtonPropertyEditorModel(description, icon, trueValue, falseValue, property)
  addToggleButton(toggleModel, ToggleButtonPropertyEditor(toggleModel))
}

private fun createFlowHorizontalAlignmentEditor(alignment: NlPropertyItem): Pair<PropertyEditorModel, JComponent> {
  val model = HorizontalEditorPanelModel(alignment)
  val panel = HorizontalEditorPanel(model)
  panel.add(createToggleIconEditor(alignment, "Align Start", LEFT_ALIGNED, FlowAlignment.START))
  panel.add(createToggleIconEditor(alignment, "Align Center", HORIZONTAL_CENTER_ALIGNED, FlowAlignment.CENTER))
  panel.add(createToggleIconEditor(alignment, "Align End", RIGHT_ALIGNED, FlowAlignment.END))
  return model to panel
}

private fun createFlowVerticalAlignmentEditor(alignment: NlPropertyItem): Pair<PropertyEditorModel, JComponent> {
  val model = HorizontalEditorPanelModel(alignment)
  val panel = HorizontalEditorPanel(model)
  panel.add(createToggleIconEditor(alignment, "Align Top", TOP_ALIGNED, FlowAlignment.TOP))
  panel.add(createToggleIconEditor(alignment, "Align Center", VERTICAL_CENTER_ALIGNED, FlowAlignment.CENTER))
  panel.add(createToggleIconEditor(alignment, "Align Bottom", BOTTOM_ALIGNED, FlowAlignment.BOTTOM))
  panel.add(createToggleIconEditor(alignment, "Align Baseline", BASELINE_ALIGNED, FlowAlignment.BASELINE))
  return model to panel
}

private fun createFlowHorizontalStyleEditor(alignment: NlPropertyItem): Pair<PropertyEditorModel, JComponent> {
  val model = HorizontalEditorPanelModel(alignment)
  val panel = HorizontalEditorPanel(model)
  panel.add(createToggleIconEditor(alignment, "Spread", SPREAD_HORIZONTAL, FlowStyle.SPREAD))
  panel.add(createToggleIconEditor(alignment, "Spread Inside", SPREAD_INSIDE_HORIZONTAL, FlowStyle.SPREAD_INSIDE))
  panel.add(createToggleIconEditor(alignment, "Packed", PACKED_HORIZONTAL, FlowStyle.PACKED))
  return model to panel
}

private fun createFlowVerticalStyleEditor(alignment: NlPropertyItem): Pair<PropertyEditorModel, JComponent> {
  val model = HorizontalEditorPanelModel(alignment)
  val panel = HorizontalEditorPanel(model)
  panel.add(createToggleIconEditor(alignment, "Spread", SPREAD_VERTICAL, FlowStyle.SPREAD))
  panel.add(createToggleIconEditor(alignment, "Spread Inside", SPREAD_INSIDE_VERTICAL, FlowStyle.SPREAD_INSIDE))
  panel.add(createToggleIconEditor(alignment, "Packed", PACKED_VERTICAL, FlowStyle.PACKED))
  return model to panel
}

private fun createToggleIconEditor(
  property: NlPropertyItem,
  description: String,
  icon: Icon,
  trueValue: String,
  falseValue: String = "",
): Pair<PropertyEditorModel, JComponent> {
  val model = ToggleButtonPropertyEditorModel(description, icon, trueValue, falseValue, property)
  val editor = ToggleButtonPropertyEditor(model)
  return model to editor
}
