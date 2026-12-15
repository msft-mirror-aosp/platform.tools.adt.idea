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
package com.android.tools.idea.editors.strings.table;

import java.util.List;
import javax.swing.DefaultRowSorter;
import javax.swing.RowFilter;
import javax.swing.RowSorter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

final class FrozenColumnTableRowSorter<M> {
  @NotNull
  private final DefaultRowSorter<M, Integer> myDelegate;

  @NotNull
  private final SubTableRowSorter<M> myFrozenTableRowSorter;

  @NotNull
  private final SubTableRowSorter<M> myScrollableTableRowSorter;

  FrozenColumnTableRowSorter(@NotNull DefaultRowSorter<M, Integer> delegate, @NotNull FrozenColumnTable table) {
    delegate.setMaxSortKeys(1);

    myDelegate = delegate;
    myFrozenTableRowSorter = new SubTableRowSorter<>(delegate, (SubTableModel)table.getFrozenTable().getModel());
    myScrollableTableRowSorter = new SubTableRowSorter<>(delegate, (SubTableModel)table.getScrollableTable().getModel());
    // Forward the delegate's events to both sub table sorters (and so the sub tables) in one listener, so that the table can stop mirroring
    // the row selection between the sub tables while they restore their selections, and synchronize it afterwards, even if one throws.
    delegate.addRowSorterListener(event -> {
      table.onRowSorterChanged(true);
      try {
        myScrollableTableRowSorter.forward(event);
        myFrozenTableRowSorter.forward(event);
      }
      finally {
        table.onRowSorterChanged(false);
      }
    });
  }

  FrozenColumnTableRowSorter(@NotNull DefaultRowSorter<M, Integer> delegate, @NotNull FrozenColumnTable table, @NotNull List<? extends RowSorter.SortKey> keys) {
    this(delegate, table);

    myDelegate.setSortKeys(keys);
  }

  @NotNull
  RowSorter<SubTableModel> getFrozenTableRowSorter() {
    return myFrozenTableRowSorter;
  }

  @NotNull
  RowSorter<SubTableModel> getScrollableTableRowSorter() {
    return myScrollableTableRowSorter;
  }

  @Nullable
  Object getRowFilter() {
    return myDelegate.getRowFilter();
  }

  void setRowFilter(@Nullable RowFilter<M, Integer> rowFilter) {
    myDelegate.setRowFilter(rowFilter);
  }

  List<? extends RowSorter.SortKey> getSortKeys() {
    return myDelegate.getSortKeys();
  }
}
