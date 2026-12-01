/*
 * Copyright (C) 2016 The Android Open Source Project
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
package com.android.tools.idea.apk.viewer.resources

import javax.swing.table.AbstractTableModel

/** Shared [AbstractTableModel] for displaying resources of a single [ResourceTypeData]. */
internal class ResourceTypeTableModel(private val typeData: ResourceTypeData) : AbstractTableModel() {
  override fun getRowCount(): Int = typeData.resourceCount

  override fun getColumnCount(): Int = typeData.configurations.size + 2

  override fun getColumnName(column: Int): String =
    when (column) {
      0 -> "ID"
      1 -> "Name"
      else -> typeData.configurations[column - 2]
    }

  override fun getValueAt(rowIndex: Int, columnIndex: Int): Any =
    when (columnIndex) {
      0 -> typeData.getResourceId(rowIndex)
      1 -> typeData.getResourceName(rowIndex)
      else -> typeData.getValue(rowIndex, columnIndex - 2)
    }
}
