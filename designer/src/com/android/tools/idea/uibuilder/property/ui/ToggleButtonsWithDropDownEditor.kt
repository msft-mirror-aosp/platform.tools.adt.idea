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
package com.android.tools.idea.uibuilder.property.ui

import com.android.tools.adtui.model.stdui.ValueChangedListener
import com.android.tools.adtui.stdui.CommonTextBorder
import com.android.tools.adtui.stdui.KeyStrokes
import com.android.tools.adtui.stdui.registerActionKey
import com.android.tools.idea.uibuilder.property.model.ToggleButtonPropertyEditorModel
import com.android.tools.idea.uibuilder.property.model.ToggleButtonsWithDropDownEditorModel
import com.android.tools.property.panel.api.HelpSupport
import com.android.tools.property.panel.impl.support.EditorFocusListener
import com.android.tools.property.panel.impl.support.HelpSupportBinding
import com.android.tools.property.panel.impl.ui.PropertyLabel
import com.google.common.annotations.VisibleForTesting
import com.intellij.icons.AllIcons
import com.intellij.ide.HelpTooltip
import com.intellij.ide.ui.laf.darcula.DarculaUIUtil
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.ui.popup.ListSeparator
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.openapi.ui.popup.util.BaseListPopupStep
import com.intellij.openapi.ui.popup.util.PopupUtil
import com.intellij.ui.popup.list.ListPopupImpl
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.plaf.UIResource

private const val LABEL_LEFT_INSET = 6
private const val CLEAR_ITEM_TEXT = "Clear"

/**
 * An editor that shows a row of toggle icon buttons when the property is unset or matches one of the icon values, or a text label for other
 * values (such as `gravity` or `inherit`), paired with a dropdown button on the right to choose from all valid values.
 */
internal class ToggleButtonsWithDropDownEditor(val model: ToggleButtonsWithDropDownEditorModel) : JPanel(null), UiDataProvider {

  @VisibleForTesting val iconPanel = HorizontalEditorPanel(model.iconPanelModel)

  @VisibleForTesting val valueLabel = PropertyLabel(model)

  @VisibleForTesting val dropDownButton: JComponent = DropDownButton()

  private var activePopup: JBPopup? = null
  private var initialized = false

  init {
    isOpaque = false
    background = UIUtil.TRANSPARENT_COLOR
    isFocusable = false
    putClientProperty(DarculaUIUtil.COMPACT_PROPERTY, true)

    valueLabel.border = JBUI.Borders.emptyLeft(LABEL_LEFT_INSET)
    valueLabel.addMouseListener(
      object : MouseAdapter() {
        override fun mousePressed(e: MouseEvent) {
          if (SwingUtilities.isLeftMouseButton(e)) {
            dropDownButton.requestFocusInWindow()
            togglePopup()
          }
        }
      }
    )

    add(iconPanel)
    add(valueLabel)
    add(dropDownButton)

    HelpSupportBinding.registerHelpKeyActions(this, { model.property }, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
    model.cancelPopup = ::closePopup
    model.addListener(ValueChangedListener { updateFromModel() })
    initialized = true
    updateUI()
    updateFromModel()
  }

  override fun updateUI() {
    super.updateUI()
    if (initialized && (border == null || border is UIResource)) {
      border = CommonTextBorder()
    }
  }

  fun addToggleButton(toggleModel: ToggleButtonPropertyEditorModel, editor: ToggleButtonPropertyEditor) {
    model.add(toggleModel)
    iconPanel.add(editor)
    updateFromModel()
  }

  override fun getPreferredSize(): Dimension {
    val centerPref = if (model.showIcons) iconPanel.preferredSize else valueLabel.preferredSize
    val buttonPref = dropDownButton.preferredSize
    return Dimension(centerPref.width + buttonPref.width, maxOf(centerPref.height, buttonPref.height)).apply {
      JBInsets.addTo(this, insets)
    }
  }

  override fun doLayout() {
    val inner = Rectangle(0, 0, width, height).apply { JBInsets.removeFrom(this, insets) }
    val innerWidth = inner.width.coerceAtLeast(0)
    val innerHeight = inner.height.coerceAtLeast(0)
    val buttonWidth = dropDownButton.preferredSize.width.coerceAtMost(innerWidth)
    val centerWidth = (innerWidth - buttonWidth).coerceAtLeast(0)
    iconPanel.setBounds(inner.x, inner.y, centerWidth, innerHeight)
    iconPanel.doLayout()
    valueLabel.setBounds(inner.x, inner.y, centerWidth, innerHeight)
    dropDownButton.setBounds(inner.x + centerWidth, inner.y, buttonWidth, innerHeight)
  }

  override fun removeNotify() {
    closePopup()
    super.removeNotify()
  }

  override fun hasFocus(): Boolean = super.hasFocus() || dropDownButton.hasFocus()

  override fun getToolTipText(event: MouseEvent): String? {
    if (event.source !== this) {
      (event.source as? JComponent)?.let { HelpTooltip.dispose(it) }
    }
    return null
  }

  override fun uiDataSnapshot(sink: DataSink) {
    sink[HelpSupport.PROPERTY_ITEM] = model.property
  }

  private fun updateFromModel() {
    isVisible = model.visible
    isOpaque = model.isUsedInRendererWithSelection
    background = model.displayedBackground(UIUtil.TRANSPARENT_COLOR)
    val showIcons = model.showIcons
    iconPanel.isVisible = showIcons
    valueLabel.isVisible = !showIcons
    if (model.focusRequest && !showIcons && !dropDownButton.isFocusOwner) {
      dropDownButton.requestFocusInWindow()
    }
    revalidate()
    repaint()
  }

  private fun togglePopup() {
    if (closePopup()) {
      return
    }
    val items = if (model.value.isNotEmpty()) model.dropDownValues + "" else model.dropDownValues
    if (items.isEmpty()) {
      return
    }
    val step =
      object : BaseListPopupStep<String>(null, items) {
        override fun getTextFor(value: String): String = value.ifEmpty { CLEAR_ITEM_TEXT }

        override fun getSeparatorAbove(value: String): ListSeparator? = if (value.isEmpty()) ListSeparator() else null

        override fun getDefaultOptionIndex(): Int = model.dropDownValues.indexOf(model.value).coerceAtLeast(0)

        override fun onChosen(selectedValue: String, finalChoice: Boolean): PopupStep<*>? {
          activePopup = null
          model.selectValue(selectedValue)
          return FINAL_CHOICE
        }
      }
    val popup = JBPopupFactory.getInstance().createListPopup(step)
    if (popup is ListPopupImpl) {
      PopupUtil.setPopupToggleComponent(popup, this)
    }
    popup.setMinimumSize(Dimension(width, 0))
    popup.addListener(
      object : JBPopupListener {
        override fun onClosed(event: LightweightWindowEvent) {
          if (activePopup === event.asPopup()) {
            activePopup = null
          }
        }
      }
    )
    activePopup = popup
    popup.showUnderneathOf(this)
  }

  private fun closePopup(): Boolean {
    val popup = activePopup ?: return false
    activePopup = null
    if (popup.isVisible) {
      popup.cancel()
      return true
    }
    return false
  }

  private inner class DropDownButton : JComponent(), Accessible {
    init {
      isOpaque = false
      isFocusable = true
      toolTipText = "Select ${model.property.name}"
      addFocusListener(EditorFocusListener(this, model))
      addFocusListener(
        object : FocusAdapter() {
          override fun focusGained(e: FocusEvent) {
            this@ToggleButtonsWithDropDownEditor.repaint()
          }

          override fun focusLost(e: FocusEvent) {
            this@ToggleButtonsWithDropDownEditor.repaint()
          }
        }
      )
      registerActionKey({ togglePopup() }, KeyStrokes.SPACE, "openPopup")
      registerActionKey({ togglePopup() }, KeyStrokes.ENTER, "openPopup")
      registerActionKey({ togglePopup() }, KeyStrokes.DOWN, "openPopup")
      registerActionKey({ togglePopup() }, KeyStrokes.ALT_DOWN, "openPopup")
      registerActionKey({ model.selectValue("") }, KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "clearValue")
      registerActionKey({ model.selectValue("") }, KeyStroke.getKeyStroke(KeyEvent.VK_BACK_SPACE, 0), "clearValue")
      addMouseListener(
        object : MouseAdapter() {
          override fun mousePressed(e: MouseEvent) {
            if (SwingUtilities.isLeftMouseButton(e)) {
              requestFocusInWindow()
              togglePopup()
            }
          }
        }
      )
    }

    override fun getAccessibleContext(): AccessibleContext {
      if (accessibleContext == null) {
        accessibleContext =
          object : AccessibleJComponent() {
            override fun getAccessibleRole(): AccessibleRole = AccessibleRole.PUSH_BUTTON

            override fun getAccessibleName(): String = "Select ${model.property.name}"
          }
      }
      return accessibleContext
    }

    override fun getToolTipText(event: MouseEvent): String? {
      if (event.source !== this) {
        (event.source as? JComponent)?.let { HelpTooltip.dispose(it) }
      }
      return super.getToolTipText(event)
    }

    override fun getPreferredSize(): Dimension {
      val icon = AllIcons.General.ChevronDown
      return Dimension(JBUI.CurrentTheme.Component.ARROW_AREA_WIDTH.get(), icon.iconHeight)
    }

    override fun paintComponent(g: Graphics) {
      super.paintComponent(g)
      val icon = model.displayedIcon(AllIcons.General.ChevronDown) ?: return
      val x = (width - icon.iconWidth) / 2
      val y = (height - icon.iconHeight) / 2
      icon.paintIcon(this, g, x, y)
    }
  }
}
