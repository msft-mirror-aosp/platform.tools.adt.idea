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
package com.android.tools.idea.editors.strings.table;

import com.android.ide.common.resources.Locale;
import com.android.tools.idea.editors.strings.StringResourceData;
import com.android.tools.idea.editors.strings.TranslationDataKeys;
import com.android.tools.idea.editors.strings.model.StringResourceKey;
import com.android.tools.idea.editors.strings.table.filter.StringResourceTableColumnFilter;
import com.android.tools.idea.editors.strings.table.filter.StringResourceTableRowFilter;
import com.intellij.openapi.actionSystem.DataSink;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.ui.MessageType;
import com.intellij.openapi.ui.popup.Balloon;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.awt.RelativePoint;
import com.intellij.util.ui.JBUI;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.stream.IntStream;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.RowSorter;
import javax.swing.SortOrder;
import javax.swing.table.TableCellEditor;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import javax.swing.table.TableModel;
import javax.swing.table.TableRowSorter;
import org.jetbrains.android.util.AndroidBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class StringResourceTable extends FrozenColumnTable<StringResourceTableModel> {
  /** How long the warning balloon of {@link #applyCellEdits} is shown. */
  private static final long WARNING_FADEOUT_MILLIS = 10_000;

  private final TableCellRenderer myLocaleRenderer;

  @Nullable
  private StringResourceTableColumnFilter myColumnFilter;

  private boolean myColumnPreferredWidthsSet;

  public StringResourceTable() {
    super(new StringResourceTableModel(), 4);

    setDefaultEditor(String.class, new StringTableCellEditor());
    setDefaultRenderer(String.class, new StringsCellRenderer());
    setRowSorter(new FrozenColumnTableRowSorter<>(new ThreeStateTableRowSorter<>(getModel()), this));

    putInInputMap(KeyStroke.getKeyStroke(KeyEvent.VK_BACK_SPACE, 0), "delete");
    putInInputMap(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "delete");

    myLocaleRenderer = new LocaleRenderer(getDefaultTableHeaderRenderer());
  }

  @Nullable
  public StringResourceData getData() {
    return getModel().getData();
  }

  @Nullable
  public StringResourceTableRowFilter getRowFilter() {
    FrozenColumnTableRowSorter<StringResourceTableModel> sorter = getRowSorter();
    assert sorter != null;

    return (StringResourceTableRowFilter)sorter.getRowFilter();
  }

  public void setRowFilter(@Nullable StringResourceTableRowFilter filter) {
    FrozenColumnTableRowSorter<StringResourceTableModel> sorter = getRowSorter();
    assert sorter != null;

    sorter.setRowFilter(filter);
  }

  @Nullable
  public StringResourceTableColumnFilter getColumnFilter() {
    return myColumnFilter;
  }

  public void setColumnFilter(@Nullable StringResourceTableColumnFilter filter) {
    myColumnFilter = filter;
    createDefaultColumnsFromModel();
  }

  @Override
  boolean includeColumn(int modelColumnIndex) {
    if (modelColumnIndex < StringResourceTableModel.FIXED_COLUMN_COUNT) {
      return true;
    }

    if (myColumnFilter == null) {
      return true;
    }

    Locale locale = getModel().getLocale(modelColumnIndex);
    assert locale != null;

    return myColumnFilter.include(locale);
  }

  @NotNull
  @Override
  TableColumn createColumn(int modelColumnIndex) {
    TableColumn column = new TableColumn(modelColumnIndex);

    if (modelColumnIndex >= StringResourceTableModel.FIXED_COLUMN_COUNT) {
      column.setHeaderRenderer(myLocaleRenderer);
    }

    return column;
  }

  @Override
  public void setModel(@NotNull StringResourceTableModel model) {
    super.setModel(model);

    List<? extends RowSorter.SortKey> keys = Optional.ofNullable(getRowSorter())
      .map(FrozenColumnTableRowSorter::getSortKeys)
      .orElse(Collections.emptyList());

    setRowSorter(new FrozenColumnTableRowSorter<>(new ThreeStateTableRowSorter<>(model), this, keys));

    if (myColumnPreferredWidthsSet) {
      return;
    }

    IntStream.range(0, getColumnCount())
      .forEach(viewColumnIndex -> getColumn(viewColumnIndex).setPreferredWidth(getPreferredColumnWidth(viewColumnIndex)));

    myColumnPreferredWidthsSet = true;
  }

  private int getPreferredColumnWidth(int viewColumnIndex) {
    int headerWidth = getPreferredHeaderWidth(viewColumnIndex);

    OptionalInt optionalMaxCellWidth = IntStream.range(0, getRowCount())
      .map(viewRowIndex -> getPreferredCellWidth(viewRowIndex, viewColumnIndex))
      .max();

    int minColumnWidth = JBUI.scale(20);
    int columnWidth = Math.max(headerWidth, optionalMaxCellWidth.orElse(minColumnWidth));

    if (columnWidth < minColumnWidth) {
      return minColumnWidth;
    }

    int maxColumnWidth = JBUI.scale(200);

    return Math.min(columnWidth, maxColumnWidth);
  }

  private int getPreferredHeaderWidth(int viewColumnIndex) {
    TableCellRenderer renderer = getColumn(viewColumnIndex).getHeaderRenderer();

    if (renderer == null) {
      renderer = getDefaultTableHeaderRenderer();
    }

    return getPreferredWidth(renderer, getColumnName(viewColumnIndex), -1, viewColumnIndex);
  }

  private int getPreferredCellWidth(int viewRowIndex, int viewColumnIndex) {
    TableCellRenderer renderer = getCellRenderer(viewRowIndex, viewColumnIndex);
    return getPreferredWidth(renderer, getValueAt(viewRowIndex, viewColumnIndex), viewRowIndex, viewColumnIndex);
  }

  @Override
  boolean isPastePossible() {
    return hasSelectedCell() && isColumnValidPasteTarget(getSelectedColumn());
  }

  /**
   * Only string values (default values and translations) can be cut: a selection with a key column would delete whole keys, which is too
   * destructive for a cut. At least one selected cell must be changeable like a paste target (not a dynamic resource or a
   * donottranslate.xml string).
   */
  @Override
  boolean isCutPossible() {
    if (!isCopyPossible()) {
      return false;
    }
    StringResourceTableModel model = getModel();
    return Arrays.stream(getSelectedModelColumns()).allMatch(StringResourceTableModel::isStringValueColumn) &&
           Arrays.stream(getSelectedModelRows()).anyMatch(row -> isRowEditable(model, row));
  }

  /**
   * Clears the selected string values in one undo step, like Delete, skipping cells that can't be changed (see {@link #isCutPossible}).
   * Returns false if no selected cell can be changed or the files kept changing meanwhile. Note that it returns true when the batch was
   * handled without changing anything (e.g. the selected values were already empty, or making a read-only file writable was declined).
   */
  @Override
  boolean cutSelectedCells() {
    if (!isCutPossible()) {
      return false;
    }
    StringResourceTableModel model = getModel();
    List<BatchCellEdit.CellEdit> edits = getSelectedModelCells().stream()
      .filter(cell -> isCellPasteable(model, cell.row(), cell.column()))
      .map(cell -> new BatchCellEdit.CellEdit(cell.row(), cell.column(), ""))
      .toList();
    return !edits.isEmpty() && applyCellEdits(edits, AndroidBundle.message("translations.editor.cut.strings"));
  }

  @Override
  void paste(@NotNull Transferable transferable) {
    if (!isPastePossible() || !transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) {
      return;
    }

    StringResourceTableModel model = getModel();
    List<BatchCellEdit.CellEdit> edits = new ArrayList<>();
    int rowCount = getRowCount();
    int columnCount = getColumnCount();
    int row = getSelectedRow();
    for (List<String> gridRow : GridPasteUtils.splitIntoGrid(getTransferDataAsString(transferable))) {
      if (row >= rowCount) {
        break;
      }
      int modelRow = convertRowIndexToModel(row);
      int column = getSelectedColumn();
      for (String gridCell : gridRow) {
        if (column >= columnCount) {
          break;
        }
        int modelColumn = convertColumnIndexToModel(column);
        if (isCellPasteable(model, modelRow, modelColumn)) {
          edits.add(new BatchCellEdit.CellEdit(modelRow, modelColumn, gridCell));
        }
        column++;
      }
      row++;
    }

    if (edits.isEmpty()) {
      return;
    }

    try {
      applyCellEdits(edits, AndroidBundle.message("translations.editor.paste.strings"));
    }
    finally {
      fireSelectedCellChanged(/* force update even though the selected cell has not changed */ true);
    }
  }

  @Override
  void uiDataSnapshot(@NotNull DataSink sink) {
    if (hasSelectedCell()) {
      provideTranslationData(sink, getSelectedModelRows(), getSelectedModelColumns());
    }
  }

  /**
   * Provides the {@link TranslationDataKeys} for the cells of the given model rows and columns: the distinct key names of the rows as
   * {@link TranslationDataKeys#KEY_STRING_KEYS} and the locales of the locale columns as {@link TranslationDataKeys#KEY_LOCALES}, or no
   * locales if no locale column is given (which means all locales).
   *
   * <p>The values are computed lazily, only when an action asks for them (possibly on a background thread), from the key and locale lists
   * of the model at this time and copies of the given indices, so that snapshotting the data context on every action update stays cheap.
   */
  public void provideTranslationData(@NotNull DataSink sink, int @NotNull [] modelRows, int @NotNull [] modelColumns) {
    // Capture the current key and locale lists (fresh copies, which a key rename or reload replaces rather than changes) and the indices,
    // since the lazy values may be computed later on a background thread.
    List<StringResourceKey> keyList = getModel().getKeys();
    List<Locale> localeList = getModel().getLocales();
    int[] rows = modelRows.clone();
    int[] columns = modelColumns.clone();
    sink.lazy(TranslationDataKeys.KEY_STRING_KEYS, () -> {
      List<String> keys = Arrays.stream(rows).mapToObj(row -> keyList.get(row).getName()).distinct().toList();
      return keys.isEmpty() ? null : keys;
    });
    sink.lazy(TranslationDataKeys.KEY_LOCALES, () -> {
      List<String> locales = Arrays.stream(columns)
        .filter(column -> column >= StringResourceTableModel.FIXED_COLUMN_COUNT)
        .mapToObj(column -> localeList.get(column - StringResourceTableModel.FIXED_COLUMN_COUNT))
        .map(locale -> locale.qualifier.getFolderSegment())
        .distinct()
        .toList();
      return locales.isEmpty() ? null : locales;
    });
  }

  /**
   * Applies {@code edits} as one undo step named {@code commandName} (see {@link BatchCellEdit}). If nothing was applied because the files
   * kept changing meanwhile, a balloon at the selected cell asks the user to try again, and false is returned.
   */
  public boolean applyCellEdits(@NotNull List<BatchCellEdit.CellEdit> edits, @NotNull String commandName) {
    if (!BatchCellEdit.apply(getModel(), edits, commandName)) {
      showWarningAtSelectedCell(AndroidBundle.message("translations.editor.batch.outdated", commandName));
      return false;
    }
    return true;
  }

  private void showWarningAtSelectedCell(@NotNull String message) {
    JTable table = getScrollableTable();
    int row = getSelectedRow();
    int column = getSelectedColumn();
    if (row >= 0 && column >= 0 && column < getFrozenColumnCount()) {
      table = getFrozenTable();
    }
    // At the selected cell if it is visible, or else at the top of the visible part of the table.
    Rectangle visible = table.getVisibleRect();
    Point point = new Point((int)visible.getCenterX(), visible.y);
    if (row >= 0 && column >= 0) {
      Rectangle cell = table.getCellRect(row, table == getFrozenTable() ? column : column - getFrozenColumnCount(), false);
      Point cellPoint = new Point((int)cell.getCenterX(), cell.y);
      if (visible.contains(cellPoint)) {
        point = cellPoint;
      }
    }
    MessageType type = MessageType.WARNING;
    JBPopupFactory.getInstance()
      .createHtmlTextBalloonBuilder(message, type.getDefaultIcon(), type.getTitleForeground(), type.getPopupBackground(), null)
      .setFadeoutTime(WARNING_FADEOUT_MILLIS)
      .createBalloon()
      .show(new RelativePoint(table, point), Balloon.Position.above);
  }

  private boolean isColumnValidPasteTarget(int viewColumn) {
    return viewColumn >= 0
      && viewColumn < getColumnCount()
      && StringResourceTableModel.isStringValueColumn(convertColumnIndexToModel(viewColumn));
  }

  private static boolean isRowEditable(@NotNull StringResourceTableModel model, int modelRow) {
    StringResourceKey key = model.getKey(modelRow);
    return key.getDirectory() != null && !key.isFromDoNotTranslateFile();
  }

  private static boolean isCellPasteable(@NotNull StringResourceTableModel model, int modelRow, int modelColumn) {
    return StringResourceTableModel.isStringValueColumn(modelColumn) && isRowEditable(model, modelRow);
  }

  /**
   * Returns the text of {@code transferable} with {@code \n} line separators, as documents don't allow others (e.g. Windows
   * {@code \r\n}).
   */
  @NotNull
  private static String getTransferDataAsString(@NotNull Transferable transferable) {
    try {
      return StringUtil.convertLineSeparators((String)transferable.getTransferData(DataFlavor.stringFlavor));
    }
    catch (UnsupportedFlavorException | IOException exception) {
      Logger.getInstance(StringResourceTable.class).warn(exception);
      return "";
    }
  }

  private class ThreeStateTableRowSorter<M extends TableModel> extends TableRowSorter<M> {
    private ThreeStateTableRowSorter(M model) {
      super(model);
    }

    @Override
    public void toggleSortOrder(int column) {
      // b/158846154 Remove the cell editor before applying the sort order to avoid the editor
      // staying in the current row index.
      removeCellEditor();

      List<? extends SortKey> sortKeys = getSortKeys();
      if (!sortKeys.isEmpty() && sortKeys.get(0).getSortOrder() == SortOrder.DESCENDING) {
        setSortKeys(null);
        return;
      }
      super.toggleSortOrder(column);
    }

    private void removeCellEditor() {
      // This is the same code as JBTable.removeCellEditor used when the table looses focus.
      TableCellEditor cellEditor = getCellEditor();
      if (cellEditor != null && !cellEditor.stopCellEditing()) {
        cellEditor.cancelCellEditing();
      }
    }

    @Override
    public void modelStructureChanged() {
      List<? extends SortKey> sortKeys = getSortKeys();
      super.modelStructureChanged();
      setSortKeys(sortKeys);
    }
  }
}
