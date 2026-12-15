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
import com.android.tools.idea.editors.strings.table.StringResourceTableModel;
import com.android.tools.idea.res.IdeResourcesUtil;
import com.google.common.annotations.VisibleForTesting;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.xml.XmlTag;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.awt.event.ActionEvent;
import javax.swing.AbstractAction;
import javax.swing.JMenuItem;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class GoToDeclarationAction extends AbstractAction {

  private final Project myProject;

  @Nullable private ResourceItem myItem;

  public GoToDeclarationAction(@NotNull Project project) {
    super("Go to Declaration");
    myProject = project;
  }

  public void update(@NotNull JMenuItem goTo, @NotNull FrozenColumnTableEvent event) {
    update(goTo, event.getSource(), event.getViewRowIndex(), event.getViewColumnIndex());
  }

  /**
   * Updates the {@code goTo} menu item for the lead cell of the selection of {@code table}, like the text fields below the table. If
   * nothing is selected, the cell at {@code viewRow} and {@code viewColumn} (under the mouse) is selected first.
   */
  @VisibleForTesting
  void update(@NotNull JMenuItem goTo, @NotNull FrozenColumnTable<?> table, int viewRow, int viewColumn) {
    // nothing is selected, select cell under mouse
    if (!table.hasSelectedCell() && viewRow >= 0 && viewColumn >= 0) {
      table.selectCellAt(viewRow, viewColumn);
    }

    myItem = null;
    if (table.hasSelectedCell()) {
      int row = table.getSelectedModelRowIndex();
      int column = table.getSelectedModelColumnIndex();
      StringResourceTableModel model = (StringResourceTableModel)table.getModel();
      Locale locale = model.getLocale(column);
      StringResource resource = model.getStringResourceAt(row);

      myItem = locale == null ? resource.getDefaultValueAsResourceItem() : resource.getTranslationAsResourceItem(locale);
    }

    goTo.setVisible(myItem != null);
  }

  /** Returns the item that {@link #actionPerformed} goes to. */
  @VisibleForTesting
  @Nullable
  ResourceItem getItem() {
    return myItem;
  }

  @Override
  public void actionPerformed(@Nullable ActionEvent e) {
    if (myItem == null) {
      return;
    }
    ResourceItem item = myItem;
    ReadAction.nonBlocking(() -> {
      XmlTag tag = IdeResourcesUtil.getItemTag(myProject, item);
      if (tag == null) {
        return null;
      }
      PsiFile file = tag.getContainingFile();
      if (file == null) {
        return null;
      }
      VirtualFile virtualFile = file.getVirtualFile();
      if (virtualFile == null) {
        return null;
      }
      return new OpenFileDescriptor(myProject, virtualFile, tag.getTextOffset());
    })
    .expireWith(myProject)
    .finishOnUiThread(ModalityState.defaultModalityState(), descriptor -> {
      if (descriptor != null) {
        FileEditorManager.getInstance(myProject).openEditor(descriptor, true);
      }
    })
    .submit(AppExecutorUtil.getAppExecutorService());
  }
}
