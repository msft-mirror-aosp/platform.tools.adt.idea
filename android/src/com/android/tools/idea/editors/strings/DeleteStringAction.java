/*
 * Copyright (C) 2017 The Android Open Source Project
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
package com.android.tools.idea.editors.strings;

import com.android.ide.common.resources.Locale;
import com.android.ide.common.resources.ResourceItem;
import com.android.tools.idea.editors.strings.table.FrozenColumnTable;
import com.android.tools.idea.editors.strings.table.FrozenColumnTableEvent;
import com.android.tools.idea.editors.strings.table.StringResourceTable;
import com.android.tools.idea.editors.strings.table.StringResourceTableModel;
import com.google.common.annotations.VisibleForTesting;
import java.awt.event.ActionEvent;
import javax.swing.AbstractAction;
import javax.swing.JMenuItem;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class DeleteStringAction extends AbstractAction {

  private final StringResourceViewPanel myPanel;

  public DeleteStringAction(@NotNull StringResourceViewPanel panel) {
    super("Delete");
    myPanel = panel;
  }

  public void update(@NotNull JMenuItem delete, @NotNull FrozenColumnTableEvent event) {
    update(delete, event.getViewRowIndex(), event.getViewColumnIndex());
  }

  /**
   * Updates the {@code delete} menu item for the whole selection: "Delete Key(s)" if a key column is selected, or else "Delete String(s)"
   * if any selected cell has a value. If nothing is selected, the cell at {@code viewRow} and {@code viewColumn} (under the mouse) is
   * selected first.
   */
  @VisibleForTesting
  void update(@NotNull JMenuItem delete, int viewRow, int viewColumn) {
    StringResourceTable table = myPanel.getTable();

    // nothing is selected, select cell under mouse
    if (!table.hasSelectedCell() && viewRow >= 0 && viewColumn >= 0) {
      table.selectCellAt(viewRow, viewColumn);
    }

    if (!table.hasSelectedCell()) {
      delete.setVisible(false);
      return;
    }

    if (StringResourceViewPanel.isKeyColumnSelected(table)) {
      delete.setText("Delete Key(s)");
      delete.setVisible(true);
      return;
    }

    StringResourceTableModel model = table.getModel();
    if (table.anySelectedModelCell(cell -> hasValue(model, cell))) {
      delete.setText("Delete String(s)");
      delete.setVisible(true);
      return;
    }

    delete.setVisible(false);
  }

  private static boolean hasValue(@NotNull StringResourceTableModel model, @NotNull FrozenColumnTable.ModelCell cell) {
    Locale locale = model.getLocale(cell.column());
    StringResource resource = model.getStringResourceAt(cell.row());

    ResourceItem item =
      locale == null ? resource.getDefaultValueAsResourceItem() : resource.getTranslationAsResourceItem(locale);
    return item != null;
  }

  @Override
  public void actionPerformed(@Nullable ActionEvent event) {
    myPanel.deleteStrings();
  }
}
