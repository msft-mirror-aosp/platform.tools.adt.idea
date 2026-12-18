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
package com.android.tools.idea.uibuilder.property.ui

import com.android.tools.adtui.common.AdtSecondaryPanel
import com.android.tools.adtui.model.stdui.ValueChangedListener
import com.android.tools.adtui.stdui.KeyStrokes
import com.android.tools.idea.uibuilder.property.model.HorizontalEditorPanelModel
import com.android.tools.property.panel.api.PropertyEditorModel
import com.google.common.annotations.VisibleForTesting
import com.intellij.ide.HelpTooltip
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.SwingConstants

/**
 * A panel for holding one or more editor components.
 *
 * Intercept left and right arrows and ask the model to move focus to the next editor.
 */
class HorizontalEditorPanel(@get:VisibleForTesting val model: HorizontalEditorPanelModel) :
  AdtSecondaryPanel(HorizontalLayout(2, SwingConstants.CENTER)) {

  init {
    border = JBUI.Borders.emptyLeft(2)
    registerKeyboardAction({ model.prior() }, KeyStrokes.LEFT, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
    registerKeyboardAction({ model.next() }, KeyStrokes.RIGHT, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
    model.addListener(ValueChangedListener { updateFromModel() })
    updateFromModel()
  }

  fun add(modelAndEditor: Pair<PropertyEditorModel, JComponent>) {
    model.add(modelAndEditor.first)
    add(modelAndEditor.second)
  }

  override fun getToolTipText(event: MouseEvent): String? {
    if (event.source !== this) {
      (event.source as? JComponent)?.let { HelpTooltip.dispose(it) }
    }
    return null
  }

  private fun updateFromModel() {
    isVisible = model.visible
    isOpaque = model.isUsedInRendererWithSelection
    background = model.displayedBackground(UIUtil.TRANSPARENT_COLOR)
  }
}
