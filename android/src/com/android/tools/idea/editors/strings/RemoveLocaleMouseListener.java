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
import com.android.tools.idea.editors.strings.table.FrozenColumnTableEvent;
import com.android.tools.idea.editors.strings.table.FrozenColumnTableListener;
import com.android.tools.idea.editors.strings.table.StringResourceTable;
import com.android.tools.idea.editors.strings.table.StringResourceTableModel;
import com.android.tools.idea.res.StringResourceWriter;
import com.google.common.annotations.VisibleForTesting;
import com.intellij.CommonBundle;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.JBMenuItem;
import com.intellij.openapi.ui.JBPopupMenu;
import com.intellij.openapi.ui.Messages;
import java.awt.Point;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

final class RemoveLocaleMouseListener implements FrozenColumnTableListener {
  private final StringResourceViewPanel myPanel;
  private final Supplier<StringResourceWriter> myStringResourceWriterFactory;

  RemoveLocaleMouseListener(@NotNull StringResourceViewPanel panel, @NotNull Supplier<StringResourceWriter> stringResourceWriterFactory) {
    myPanel = panel;
    myStringResourceWriterFactory = stringResourceWriterFactory;
  }

  @Override
  public void headerPopupTriggered(@NotNull FrozenColumnTableEvent event) {
    JMenuItem item = createRemoveLocalesMenuItem(event.getModelColumnIndex());

    if (item == null) {
      return;
    }

    JPopupMenu menu = new JBPopupMenu();

    menu.add(item);

    Point point = event.getPoint();
    menu.show(event.getSubcomponent(), point.x, point.y);
  }

  /**
   * Returns the menu item that removes the locale of the header at {@code modelColumn}, or all selected locales if several locale columns
   * are selected and the header is one of them, or null if the header isn't a locale.
   *
   * <p>Multi-locale removal depends on the table's current selection ({@link StringResourceTable#hasSelectedCell()} and
   * {@link StringResourceTable#getSelectedModelColumns()}), which is cleared once {@link StringResourceViewPanel#reloadData()} replaces
   * the table model.
   */
  @VisibleForTesting
  @Nullable
  JMenuItem createRemoveLocalesMenuItem(int modelColumn) {
    List<Locale> locales = getLocalesToRemove(myPanel.getTable(), modelColumn);

    if (locales.isEmpty()) {
      return null;
    }

    String label = locales.size() == 1 ? "Remove Locale" : "Remove " + locales.size() + " Locales";
    JMenuItem item = new JBMenuItem(label);
    item.setName("removeLocaleMenuItem");

    item.addActionListener(e -> {
      Project project = myPanel.getProject();
      if (locales.size() > 1 && !confirmRemoval(project, locales, label)) {
        return;
      }
      // The modal confirmation pumps events, so the project or facet may have been disposed meanwhile.
      if (project.isDisposed() || myPanel.getFacet().isDisposed()) {
        return;
      }
      StringResourceWriter writer = myStringResourceWriterFactory.get();
      // One global command, so that 1 and N locales are undone the same way, in one step. For one locale, keep the writer's own name.
      String commandName = locales.size() == 1 ? "Remove " + locales.get(0) + " Locale" : label;
      CommandProcessor.getInstance().executeCommand(project, () -> {
        CommandProcessor.getInstance().markCurrentCommandAsGlobal(project);
        locales.forEach(locale -> writer.removeLocale(locale, myPanel.getFacet(), this));
      }, commandName, null);
      myPanel.reloadData();
    });

    return item;
  }

  /** Asks the user to confirm removing several locales, since that deletes all their values-* folders at once. */
  private static boolean confirmRemoval(@NotNull Project project, @NotNull List<Locale> locales, @NotNull String title) {
    // List at most 10 locales, so that the message stays readable after e.g. Select All on many locales.
    String names = locales.stream().limit(10).map(Locale::toString).collect(Collectors.joining(", "));
    if (locales.size() > 10) {
      names += " and " + (locales.size() - 10) + " more";
    }
    String message = "Remove the " + locales.size() + " locales " + names + "? This deletes their values folders.";
    return Messages.showYesNoDialog(project, message, title, "Remove", CommonBundle.getCancelButtonText(), Messages.getWarningIcon()) ==
           Messages.YES;
  }

  @NotNull
  private static List<Locale> getLocalesToRemove(@NotNull StringResourceTable table, int modelColumn) {
    StringResourceTableModel model = table.getModel();
    Locale locale = model.getLocale(modelColumn);

    if (locale == null) {
      return List.of();
    }

    int[] selectedColumns = table.getSelectedModelColumns();

    if (!table.hasSelectedCell() || Arrays.stream(selectedColumns).noneMatch(column -> column == modelColumn)) {
      return List.of(locale);
    }

    return Arrays.stream(selectedColumns).mapToObj(model::getLocale).filter(Objects::nonNull).toList();
  }
}
