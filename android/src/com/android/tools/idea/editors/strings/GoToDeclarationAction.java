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
import com.android.tools.idea.editors.strings.table.StringResourceTable;
import com.android.tools.idea.editors.strings.table.StringResourceTableModel;
import com.android.tools.idea.res.IdeResourcesUtil;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.xml.XmlTag;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Navigates to the declaration of the string resource in the lead cell of the selection of the Translations Editor table.
 */
public class GoToDeclarationAction extends AnAction implements DumbAware {
  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.EDT;
  }

  @Override
  public void update(@NotNull AnActionEvent event) {
    event.getPresentation().setEnabledAndVisible(getItem(event) != null);
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent event) {
    StringResourceViewPanel panel = event.getData(PopupDataKeys.PANEL);
    ResourceItem item = getItem(event);
    if (panel == null || item == null || panel.isDisposed()) {
      return;
    }
    Project project = panel.getProject();
    ReadAction.nonBlocking(() -> {
      XmlTag tag = IdeResourcesUtil.getItemTag(project, item);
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
      return new OpenFileDescriptor(project, virtualFile, tag.getTextOffset());
    })
    .expireWith(panel)
    .finishOnUiThread(ModalityState.defaultModalityState(), descriptor -> {
      if (descriptor != null && !project.isDisposed() && !panel.isDisposed() && descriptor.getFile().isValid()) {
        FileEditorManager.getInstance(project).openEditor(descriptor, true);
      }
    })
    .submit(AppExecutorUtil.getAppExecutorService());
  }

  private static @Nullable ResourceItem getItem(@NotNull AnActionEvent event) {
    StringResourceViewPanel panel = event.getData(PopupDataKeys.PANEL);
    return panel == null ? null : getLeadItem(panel.getTable());
  }

  /**
   * Returns the {@link ResourceItem} declaring the default value or translation shown in the lead cell of the selection of {@code table},
   * like the text fields below the table, or null if there is none.
   */
  static @Nullable ResourceItem getLeadItem(@NotNull StringResourceTable table) {
    if (!table.hasSelectedCell()) {
      return null;
    }
    return getItem(table.getModel(), table.getSelectedModelRowIndex(), table.getSelectedModelColumnIndex());
  }

  /**
   * Returns the {@link ResourceItem} declaring the default value or translation shown in the given model cell, or null if there is none.
   */
  static @Nullable ResourceItem getItem(@NotNull StringResourceTableModel model, int modelRow, int modelColumn) {
    if (modelRow < 0 || modelColumn < 0) {
      return null;
    }
    Locale locale = model.getLocale(modelColumn);
    StringResource resource = model.getStringResourceAt(modelRow);

    return locale == null ? resource.getDefaultValueAsResourceItem() : resource.getTranslationAsResourceItem(locale);
  }
}
