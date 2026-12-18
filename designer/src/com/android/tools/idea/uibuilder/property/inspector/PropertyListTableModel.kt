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

import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.property.panel.api.FlagPropertyItem
import com.android.tools.property.ptable.PTableColumn
import com.android.tools.property.ptable.PTableGroupItem
import com.android.tools.property.ptable.PTableItem
import com.android.tools.property.ptable.PTableModel
import com.android.tools.property.ptable.PTableModelUpdateListener

/**
 * A [PTableModel] backed by an ordered, curated list of [NlPropertyItem]s.
 *
 * Unlike [com.android.tools.property.panel.api.FilteredPTableModel], this model preserves the caller's explicit attribute ordering,
 * supports synthetic design properties (such as `tools:visibility` and `tools:text`), and allows dynamic item filtering via
 * [itemsProvider].
 */
internal class PropertyListTableModel(private val itemsProvider: () -> List<NlPropertyItem>) : PTableModel {
  constructor(items: List<NlPropertyItem>) : this({ items })

  private val listeners = mutableListOf<PTableModelUpdateListener>()

  override val items = mutableListOf<PTableItem>()
  override var editedItem: PTableItem? = null

  init {
    items.addAll(itemsProvider())
  }

  override fun isCellEditable(item: PTableItem, column: PTableColumn): Boolean = column == PTableColumn.VALUE || item is PTableGroupItem

  override fun addListener(listener: PTableModelUpdateListener) {
    listeners.add(listener)
  }

  override fun addItem(item: PTableItem): PTableItem = item

  override fun removeItem(item: PTableItem) {}

  override fun refresh(childElementChanges: Boolean) {
    val newItems = itemsProvider()
    val itemsChanged = newItems != items
    if (itemsChanged) {
      items.clear()
      items.addAll(newItems)
    }
    val modelChanged = childElementChanges || itemsChanged
    val nextEdited = editedItem?.let(::findMatchingItem)
    listeners.toList().forEach { it.itemsUpdated(modelChanged, nextEdited) }
  }

  /**
   * Maps the pre-refresh [edited] item to its corresponding row (or group child) in the current [items] so the table keeps editing the same
   * row, or returns `null` if the row was removed. Handles [FlagPropertyItem] explicitly so a flag child is preserved even when its parent
   * `flags` property is not a [PTableGroupItem].
   */
  private fun findMatchingItem(edited: PTableItem): PTableItem? {
    items
      .find { it == edited }
      ?.let {
        return it
      }
    if (edited is FlagPropertyItem) {
      val flags = items.find { it == edited.flags } as? PTableGroupItem
      if (flags != null) {
        return flags.children.find { it == edited } ?: edited
      }
      if (edited.flags in items) {
        return edited
      }
    }
    for (parent in items) {
      if (parent is PTableGroupItem) {
        parent.children
          .find { it == edited }
          ?.let {
            return it
          }
      }
    }
    return null
  }
}
