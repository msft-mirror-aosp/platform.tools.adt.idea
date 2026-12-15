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
package com.android.tools.idea.insights.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.speedSearch.FilteringListModel
import com.intellij.ui.util.preferredWidth
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.JBUI.CurrentTheme.Banner
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSeparator
import javax.swing.JTextArea
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent

private val POPUP_ITEM_BORDER
  get() = JBUI.Borders.empty(1, 8)

/** Searchable app/connection selector popup with "Suggested apps for this project" and "Other/All apps" sections. */
open class ConnectionSelectorPopup<T>(
  items: List<T>,
  isSuggested: (T) -> Boolean,
  private val itemDisplayName: (T) -> String,
  private val itemAppId: (T) -> String,
  noAppsBannerText: String,
  private val onSelect: (T) -> Unit,
  private val isSelected: (T) -> Boolean = { false },
  private val createTrailingComponent: (() -> Pair<JComponent, (T) -> Unit>)? = null,
) : JPanel(BorderLayout()) {

  private val searchTextField = SearchTextField(false)
  private var popup: JBPopup? = null

  init {
    val (mainConnections, secondaryConnections) = items.partition(isSuggested)
    // Stack sections at the top so extra height, if any, stays below the lists.
    val contentPanel = JPanel(VerticalLayout(0))

    if (items.isEmpty()) {
      val bannerPanel =
        JPanel(BorderLayout()).apply {
          border = JBUI.Borders.empty(8, 8, 0, 8)
          add(NoAvailableAppsBanner(noAppsBannerText), BorderLayout.CENTER)
        }
      contentPanel.add(bannerPanel)
    }

    val filterModels = mutableListOf<FilteringListModel<T>>()

    val suggestedContainer = JPanel(BorderLayout()).apply { border = JBUI.Borders.empty(5, 5, 0, 5) }
    val suggestedLabel =
      SimpleColoredComponent().apply {
        append("Suggested apps for this project", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        border = POPUP_ITEM_BORDER
      }
    suggestedContainer.add(suggestedLabel, BorderLayout.NORTH)
    suggestedContainer.add(
      if (mainConnections.isEmpty()) {
        emptyLabel("No suggested apps")
      } else {
        val (list, model) = setUpList()
        model.addAll(mainConnections)
        filterModels.add(model)
        list
      },
      BorderLayout.CENTER,
    )
    contentPanel.add(suggestedContainer)

    val separatorPanel =
      JPanel(BorderLayout()).apply {
        add(JSeparator(), BorderLayout.CENTER)
        border = JBUI.Borders.empty(6, 8)
      }
    contentPanel.add(separatorPanel)

    val allContainer = JPanel(BorderLayout()).apply { border = JBUI.Borders.empty(0, 5, 5, 5) }
    val allLabel =
      SimpleColoredComponent().apply {
        append("${if (mainConnections.isNotEmpty()) "Other" else "All"} apps", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        border = POPUP_ITEM_BORDER
      }
    allContainer.add(allLabel, BorderLayout.NORTH)
    allContainer.add(
      if (secondaryConnections.isEmpty()) {
        emptyLabel("No apps accessible to you")
      } else {
        val (list, model) = setUpList()
        model.addAll(secondaryConnections)
        filterModels.add(model)
        list
      },
      BorderLayout.CENTER,
    )
    contentPanel.add(allContainer)

    searchTextField.addDocumentListener(
      object : DocumentAdapter() {
        override fun textChanged(e: DocumentEvent) {
          filterModels.forEach { it.refilter() }
          revalidate()
          popup?.pack(false, true)
        }
      }
    )

    add(searchTextField, BorderLayout.NORTH)
    add(contentPanel, BorderLayout.CENTER)
  }

  private fun setUpList(): Pair<JBList<T>, FilteringListModel<T>> {
    val model = FilteringListModel(CollectionListModel(emptyList<T>()))
    val connectionsList = JBList(model)
    model.setFilter { item ->
      itemDisplayName(item).contains(searchTextField.text, ignoreCase = true) ||
        itemAppId(item).contains(searchTextField.text, ignoreCase = true)
    }
    connectionsList.selectionMode = ListSelectionModel.SINGLE_SELECTION

    val renderer = JPanel(BorderLayout())
    val rendererColoredComponent = ResizedSimpleColoredComponent()
    renderer.add(rendererColoredComponent, BorderLayout.WEST)

    val trailing = createTrailingComponent?.invoke()
    if (trailing != null) {
      renderer.add(trailing.first, BorderLayout.EAST)
    }

    connectionsList.setCellRenderer { list, value, _, _, _ ->
      val hasFocus = list.selectedValue == value || isSelected(value)
      renderer.isOpaque = false
      renderer.border = POPUP_ITEM_BORDER
      rendererColoredComponent.apply {
        clear()
        formatListRenderer(null, list, hasFocus)
        toolTipText = itemAppId(value)
        append(itemDisplayName(value), SimpleTextAttributes.REGULAR_ATTRIBUTES)
        append("  ")
        append(itemAppId(value), SimpleTextAttributes.GRAYED_ATTRIBUTES)
        background = if (hasFocus) list.selectionBackground else list.background
      }
      trailing?.second?.invoke(value)
      renderer
    }
    connectionsList.addMouseListener(
      object : MouseAdapter() {
        override fun mouseExited(e: MouseEvent) {
          connectionsList.clearSelection()
        }

        override fun mouseClicked(e: MouseEvent) {
          connectionsList.selectedValue?.let { onSelect(it) }
        }
      }
    )
    connectionsList.addMouseMotionListener(
      object : MouseMotionAdapter() {
        override fun mouseMoved(e: MouseEvent) {
          val index = connectionsList.locationToIndex(e.point)
          if (index != -1) {
            connectionsList.selectedIndex = index
          } else {
            connectionsList.clearSelection()
          }
        }
      }
    )
    connectionsList.addKeyListener(
      object : KeyAdapter() {
        override fun keyTyped(e: KeyEvent) {
          searchTextField.requestFocusInWindow()
          searchTextField.dispatchEvent(e)
        }
      }
    )

    connectionsList.border = JBUI.Borders.empty()
    return connectionsList to model
  }

  fun asPopup() =
    JBPopupFactory.getInstance()
      .createComponentPopupBuilder(this, searchTextField)
      .setFocusable(true)
      .setRequestFocus(true)
      // Preserve initial width while typing, but allow height to shrink when filtering narrows the lists.
      .setMinSize(Dimension(preferredWidth, 0))
      .createPopup()
      .also { popup = it }

  private fun emptyLabel(text: String) =
    SimpleColoredComponent().apply {
      append(text, SimpleTextAttributes.GRAYED_ATTRIBUTES)
      border = POPUP_ITEM_BORDER
    }

  class NoAvailableAppsBanner(message: String) : JPanel(BorderLayout()) {
    init {
      isOpaque = false
      border = JBUI.Borders.empty(8)
      val iconPanel =
        JPanel(BorderLayout()).apply {
          val iconLabel = JBLabel(AllIcons.General.Error).apply { isOpaque = false }
          add(iconLabel, BorderLayout.NORTH)
          isOpaque = false
        }
      add(iconPanel, BorderLayout.WEST)

      val descriptionTextPane =
        JTextArea().apply {
          text = message
          isEditable = false
          isFocusable = false
          wrapStyleWord = true
          lineWrap = true
          columns = 25
          font = JBFont.label()
          isOpaque = false
          border = JBUI.Borders.emptyLeft(4)
          // Give the text area its target column width up front so preferredSize reflects wrapped lines before first layout.
          setSize(preferredSize.width, Short.MAX_VALUE.toInt())
        }
      add(descriptionTextPane, BorderLayout.CENTER)
    }

    override fun paintBorder(g: Graphics) {
      super.paintComponent(g)
      with(g as Graphics2D) {
        val color = Banner.ERROR_BACKGROUND
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.color = color
        g.fillRoundRect(0, 0, width - 1, height - 1, 12, 12)
        g.color = color.brighter()
        g.drawRoundRect(0, 0, width - 1, height - 1, 12, 12)
      }
    }
  }
}
