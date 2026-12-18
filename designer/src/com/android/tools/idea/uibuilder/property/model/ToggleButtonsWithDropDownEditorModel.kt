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
package com.android.tools.idea.uibuilder.property.model

import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.property.panel.impl.model.BasePropertyEditorModel

/**
 * Model for an editor that displays toggle icon buttons when the property is unset or matches one of the icon values, and falls back to
 * displaying the value as text for other values (e.g. `gravity` or `inherit`), with a dropdown button on the right listing all valid
 * values.
 */
internal class ToggleButtonsWithDropDownEditorModel(
  property: NlPropertyItem,
  val dropDownValues: List<String>,
  private val isIconValue: ((String) -> Boolean)? = null,
) : BasePropertyEditorModel(property) {

  val iconPanelModel = HorizontalEditorPanelModel(property)
  private val iconValues = mutableSetOf<String>()

  /** Callback set by the UI to close an open dropdown popup; returns `true` if a popup was open and closed. */
  internal var cancelPopup: (() -> Boolean)? = null

  fun add(childModel: ToggleButtonPropertyEditorModel) {
    iconValues.add(childModel.trueValue)
    iconPanelModel.add(childModel)
  }

  /**
   * True when the current property value can be represented by the toggle icons (including when unset), false when the value should be
   * displayed as text instead.
   */
  val showIcons: Boolean
    get() {
      val current = property.value
      return current.isNullOrEmpty() || (isIconValue?.invoke(current) ?: (current in iconValues))
    }

  fun selectValue(newValue: String) {
    if (newValue != value) {
      value = newValue
    }
    refresh()
  }

  override fun requestFocus() {
    if (showIcons) {
      iconPanelModel.requestFocus()
    } else {
      super.requestFocus()
    }
  }

  override fun cancelEditing(): Boolean {
    if (cancelPopup?.invoke() == true) {
      return false
    }
    return super.cancelEditing()
  }

  override fun refresh() {
    iconPanelModel.isUsedInRendererWithSelection = isUsedInRendererWithSelection
    iconPanelModel.refresh()
    super.refresh()
  }
}
