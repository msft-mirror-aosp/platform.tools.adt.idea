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
import com.android.tools.idea.editors.strings.table.StringResourceTable;
import com.android.tools.idea.editors.strings.table.StringResourceTableModel;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import org.jetbrains.android.util.AndroidBundle;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Deletes the keys or strings currently selected in the Translations Editor table.
 */
public class DeleteStringAction extends AnAction implements DumbAware {
  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.EDT;
  }

  @Override
  public void update(@NotNull AnActionEvent event) {
    StringResourceViewPanel panel = event.getData(PopupDataKeys.PANEL);
    String text = panel == null ? null : getText(panel.getTable());
    event.getPresentation().setEnabledAndVisible(text != null);
    if (text != null) {
      event.getPresentation().setText(text);
    }
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent event) {
    StringResourceViewPanel panel = event.getData(PopupDataKeys.PANEL);
    if (panel == null || panel.isDisposed() || panel.getProject().isDisposed() || panel.getFacet().isDisposed()) {
      return;
    }
    panel.deleteStrings();
  }

  /**
   * Returns the text of the action for the current selection of the table, or null if the action should not be visible: "Delete Key(s)" if
   * a key column is selected, or else "Delete String(s)" if any selected cell has a value.
   */
  static @Nullable @Nls String getText(@NotNull StringResourceTable table) {
    if (!table.hasSelectedCell()) {
      return null;
    }
    if (StringResourceViewPanel.isKeyColumnSelected(table)) {
      return AndroidBundle.message("android.translations.editor.delete.keys");
    }

    StringResourceTableModel model = table.getModel();
    if (table.anySelectedModelCell(cell -> hasValue(model, cell))) {
      return AndroidBundle.message("android.translations.editor.delete.strings");
    }

    return null;
  }

  private static boolean hasValue(@NotNull StringResourceTableModel model, @NotNull FrozenColumnTable.ModelCell cell) {
    Locale locale = model.getLocale(cell.column());
    StringResource resource = model.getStringResourceAt(cell.row());

    ResourceItem item =
      locale == null ? resource.getDefaultValueAsResourceItem() : resource.getTranslationAsResourceItem(locale);
    return item != null;
  }
}
