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
package com.android.tools.idea.naveditor.property.ui

import com.android.tools.adtui.common.ColoredIconGenerator
import com.android.tools.adtui.common.secondaryPanelBackground
import com.android.tools.idea.common.model.NlComponent
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.NewUI
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.concurrency.ThreadingAssertions
import javax.swing.Icon
import javax.swing.JList
import javax.swing.ListModel

/** The text shown for one item in a [ComponentList]: [text] followed by a grayed out [detail]. */
data class NavListCellText(val text: String, val detail: String = "")

/**
 * A cell renderer that sets the icon, background, and text for elements in the property inspector.
 *
 * Painting must not read PSI, so the text of each item is computed by [describe] when the list content changes (see [updateCellTexts]), and
 * [customizeCellRenderer] only uses the stored text.
 */
abstract class NavListCellRenderer(private val regularIcon: Icon) : ColoredListCellRenderer<NlComponent>() {
  private val whiteIcon = ColoredIconGenerator.generateWhiteIcon(regularIcon)
  private var cellTexts = emptyMap<NlComponent, NavListCellText>()

  /** Computes the text for [component]. This reads XML attributes, so it must not be called while painting. */
  protected abstract fun describe(component: NlComponent): NavListCellText

  /** Recomputes the text of every item in [model]. Must be called on the EDT whenever [model] changes. */
  fun updateCellTexts(model: ListModel<NlComponent>) {
    ThreadingAssertions.assertEventDispatchThread()
    cellTexts = (0 until model.size).map { model.getElementAt(it) }.associateWith { describe(it) }
  }

  final override fun customizeCellRenderer(
    list: JList<out NlComponent>,
    value: NlComponent?,
    index: Int,
    selected: Boolean,
    hasFocus: Boolean,
  ) {
    icon = if (selected && hasFocus && !NewUI.isEnabled()) whiteIcon else regularIcon

    if (!selected) {
      background = secondaryPanelBackground
    }

    val cellText = cellTexts[value] ?: return
    append(cellText.text)
    if (cellText.detail.isNotEmpty()) {
      append(cellText.detail, SimpleTextAttributes.GRAYED_ATTRIBUTES)
    }
  }
}
