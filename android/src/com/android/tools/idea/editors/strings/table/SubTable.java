/*
 * Copyright (C) 2018 The Android Open Source Project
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

import com.google.common.collect.Maps;
import com.intellij.ide.CopyProvider;
import com.intellij.ide.CutProvider;
import com.intellij.ide.PasteProvider;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.DataSink;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.actionSystem.UiDataProvider;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.ui.TableSpeedSearch;
import com.intellij.ui.table.JBTable;
import java.awt.Dimension;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableColumn;
import javax.swing.table.TableModel;
import org.jetbrains.annotations.NotNull;

/**
 * One of the two tables of a {@link FrozenColumnTable}. {@link DumbAware}, like the Translations Editor, so that its copy, cut and paste
 * providers also work while indexing.
 */
final class SubTable<M extends TableModel> extends JBTable implements UiDataProvider, CopyProvider, CutProvider, PasteProvider, DumbAware {
  private final FrozenColumnTable<M> myFrozenColumnTable;

  SubTable(@NotNull SubTableModel model, @NotNull FrozenColumnTable<M> frozenColumnTable) {
    super(model);

    getSelectionModel().setSelectionMode(ListSelectionModel.SINGLE_INTERVAL_SELECTION);
    getColumnModel().getSelectionModel().setSelectionMode(ListSelectionModel.SINGLE_INTERVAL_SELECTION);

    setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
    setCellSelectionEnabled(true);

    myFrozenColumnTable = frozenColumnTable;
    new SubTableSpeedSearch().setupListeners();
  }

  @NotNull
  FrozenColumnTable<M> getFrozenColumnTable() {
    return myFrozenColumnTable;
  }

  @Override
  protected void processMouseEvent(@NotNull MouseEvent event) {
    if (event.getID() == MouseEvent.MOUSE_RELEASED && myFrozenColumnTable != null) {
      myFrozenColumnTable.onSubTableMouseReleased();
    }
    if (event.getID() == MouseEvent.MOUSE_PRESSED && myFrozenColumnTable != null) {
      // Track whether this press is a popup press from the press itself, so a missed release can't leave stale state.
      myFrozenColumnTable.onSubTableMousePressStarted(event);
      if (FrozenColumnTable.isPopupClick(event) || (SwingUtilities.isLeftMouseButton(event) && hasSelectionModifier(event))) {
        // Handle popup and modified (Shift/Ctrl/Cmd) presses ourselves, before JBTable.MyMouseListener and BasicTableUI: right-clicking a
        // different row in a selected column must not pre-select that row, and JTable's Ctrl-click toggling doesn't fit the selection
        // across the 2 sub tables. The consumed press doesn't reach BasicTableUI, so stop any cell editing here, as it would. If the
        // editor refuses to stop (invalid value), keep it open and ignore the press, like BasicTableUI does.
        if (!myFrozenColumnTable.stopEditing()) {
          event.consume();
          return;
        }
        myFrozenColumnTable.onSubTableMousePressed(this, event);
        if (event.isConsumed()) {
          return;
        }
      }
      else if (SwingUtilities.isLeftMouseButton(event)) {
        // BasicTableUI stops editing in this sub table (and starts editing on a double click), but not in the other one.
        if (!myFrozenColumnTable.stopEditingOnOtherSubTable(this)) {
          event.consume();
          return;
        }
        int editingRow = isEditing() ? getEditingRow() : -1;
        int editingColumn = isEditing() ? getEditingColumn() : -1;
        super.processMouseEvent(event);
        // BasicTableUI only changed this sub table's selection; make it the only column selection of both sub tables. Not if it ignored
        // the press because this sub table's editor refused to stop (invalid value), i.e. the same cell is still being edited. (A press
        // that starts a single-click editor, e.g. a check box, does count, also when it stopped another editor.)
        // Nor if the press was outside of the cells, which BasicTableUI also ignores.
        boolean ignoredByEditor = editingRow >= 0 && isEditing() && getEditingRow() == editingRow && getEditingColumn() == editingColumn;
        if (!ignoredByEditor && rowAtPoint(event.getPoint()) >= 0 && columnAtPoint(event.getPoint()) >= 0) {
          myFrozenColumnTable.onSubTablePlainPressed(this);
        }
        return;
      }
      // Other buttons (middle, 4, 5) are ignored by BasicTableUI and don't change the selection.
    }
    super.processMouseEvent(event);
  }

  private static boolean hasSelectionModifier(@NotNull MouseEvent event) {
    return event.isShiftDown() || event.isControlDown() || event.isMetaDown();
  }

  @Override
  protected void processMouseMotionEvent(@NotNull MouseEvent event) {
    if (event.getID() == MouseEvent.MOUSE_DRAGGED && myFrozenColumnTable != null) {
      if (myFrozenColumnTable.isIgnoredDrag(event)) {
        // Not passed on, so that neither BasicTableUI nor the drags of JComponent's Autoscroller change the selection:
        event.consume();
        return;
      }
      if (myFrozenColumnTable.onSubTableMouseDragged(event)) {
        // Handled across both sub tables; the consumed drag is ignored by BasicTableUI (but still autoscrolls).
        event.consume();
      }
    }
    super.processMouseMotionEvent(event);
  }

  @Override
  public void changeSelection(int rowIndex, int columnIndex, boolean toggle, boolean extend) {
    // Ignore BasicTableUI's drag-extending selection/scroll during synthetic Autoscroller drags (which run before AutoscrollDragListener):
    // otherwise scrolling a horizontally scrolled scrollable table left when dragging over the frozen table pulls hidden columns back
    // into view and wipes the frozen column selection. AutoscrollDragListener drives selection and scrollIntoView() instead.
    if (extend && myFrozenColumnTable != null && myFrozenColumnTable.isLeftDragActive() && !isEditing()) {
      return;
    }
    super.changeSelection(rowIndex, columnIndex, toggle, extend);
  }

  void setSelectedRow(int selectedViewRowIndex) {
    if (getSelectedRow() == selectedViewRowIndex) {
      return;
    }

    if (selectedViewRowIndex == -1) {
      getSelectionModel().clearSelection();
      return;
    }

    setRowSelectionInterval(selectedViewRowIndex, selectedViewRowIndex);
  }

  boolean hasSelectedCell() {
    return getSelectedRow() >= 0 && getSelectedColumn() >= 0;
  }

  int getSelectedModelRowIndex() {
    int selectedRow = getSelectedRow();
    return selectedRow == -1 ? selectedRow : convertRowIndexToModel(selectedRow);
  }

  int getSelectedModelColumnIndex() {
    SubTableModel model = (SubTableModel)getModel();

    int selectedColumn = getSelectedColumn();
    return selectedColumn == -1
           ? selectedColumn
           : model.convertColumnIndexToDelegate(convertColumnIndexToModel(selectedColumn));
  }

  @NotNull
  List<Object> getColumnAt(int viewColumnIndex) {
    return IntStream.range(0, getRowCount())
      .mapToObj(viewRowIndex -> getValueAt(viewRowIndex, viewColumnIndex))
      .collect(Collectors.toList());
  }

  @NotNull
  @Override
  protected JTableHeader createDefaultTableHeader() {
    JTableHeader header = new JBTableHeader();
    header.setReorderingAllowed(false);
    // Without this header of FrozenColumnTable.myFrozenTable is not visible when there is no column in FrozenColumnTable.myScrollableTable.
    header.setPreferredSize(new Dimension(1, super.getRowHeight()));
    return header;
  }

  @Override
  public int getRowHeight() {
    int subTableRowHeight = super.getRowHeight();
    int frozenColumnTableRowHeight = myFrozenColumnTable.getRowHeight();

    if (subTableRowHeight > frozenColumnTableRowHeight) {
      myFrozenColumnTable.setRowHeight(subTableRowHeight);
      return subTableRowHeight;
    }

    return frozenColumnTableRowHeight;
  }

  @Override
  public void createDefaultColumnsFromModel() {
    if (myFrozenColumnTable == null) {
      return;
    }

    myFrozenColumnTable.rebuildColumns(this, () -> addColumns(removeAllColumns()));
  }

  private void addColumns(@NotNull Map<Integer, TableColumn> map) {
    SubTableModel model = (SubTableModel)getModel();

    IntStream.range(0, dataModel.getColumnCount())
      .map(model::convertColumnIndexToDelegate)
      .filter(myFrozenColumnTable::includeColumn)
      .map(model::convertColumnIndexToModel)
      .mapToObj(modelColumnIndex -> getOrCreateColumn(map, modelColumnIndex, model))
      .forEach(this::addColumn);
  }

  @NotNull
  private TableColumn getOrCreateColumn(@NotNull Map<Integer, TableColumn> map, int modelColumnIndex, @NotNull SubTableModel model) {
    TableColumn column = map.get(modelColumnIndex);

    if (column == null) {
      column = myFrozenColumnTable.createColumn(model.convertColumnIndexToDelegate(modelColumnIndex));
      column.setModelIndex(modelColumnIndex);
    }

    column.setHeaderValue(null);
    return column;
  }

  @NotNull
  private Map<Integer, TableColumn> removeAllColumns() {
    Map<Integer, TableColumn> map = Maps.newHashMapWithExpectedSize(columnModel.getColumnCount());

    while (columnModel.getColumnCount() != 0) {
      TableColumn column = columnModel.getColumn(0);

      removeColumn(column);
      map.put(column.getModelIndex(), column);
    }

    return map;
  }

  @Override
  public void uiDataSnapshot(@NotNull DataSink sink) {
    // Copy and cut cover both sub tables, so leave them to the editor (its text) while either sub table is editing.
    if (!myFrozenColumnTable.isEditingAnySubTable()) {
      sink.set(PlatformDataKeys.COPY_PROVIDER, this);
      sink.set(PlatformDataKeys.CUT_PROVIDER, this);
    }
    sink.set(PlatformDataKeys.PASTE_PROVIDER, this);
    myFrozenColumnTable.uiDataSnapshot(sink);
  }

  @NotNull
  @Override
  public ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.EDT;
  }

  @Override
  public boolean isCopyEnabled(@NotNull DataContext dataContext) {
    return !myFrozenColumnTable.isEditingAnySubTable() && myFrozenColumnTable.isCopyPossible();
  }

  @Override
  public boolean isCopyVisible(@NotNull DataContext dataContext) {
    return true;
  }

  @Override
  public void performCopy(@NotNull DataContext dataContext) {
    if (!myFrozenColumnTable.isEditingAnySubTable() && myFrozenColumnTable.isCopyPossible()) {
      CopyPasteManager.getInstance().setContents(new StringSelection(myFrozenColumnTable.getSelectedCellsAsText()));
    }
  }

  @Override
  public boolean isCutEnabled(@NotNull DataContext dataContext) {
    return !myFrozenColumnTable.isEditingAnySubTable() && myFrozenColumnTable.isCutPossible();
  }

  @Override
  public boolean isCutVisible(@NotNull DataContext dataContext) {
    return true;
  }

  /**
   * Clears the selection (see {@link FrozenColumnTable#cutSelectedCells}) and puts its text (like {@link #performCopy}) on the clipboard,
   * unless the cut reported that it couldn't clear anything (e.g. the files kept changing meanwhile), in which case the clipboard is kept.
   */
  @Override
  public void performCut(@NotNull DataContext dataContext) {
    if (!myFrozenColumnTable.isEditingAnySubTable() && myFrozenColumnTable.isCutPossible()) {
      String text = myFrozenColumnTable.getSelectedCellsAsText();
      if (myFrozenColumnTable.cutSelectedCells()) {
        CopyPasteManager.getInstance().setContents(new StringSelection(text));
      }
    }
  }

  @Override
  public boolean isPastePossible(@NotNull DataContext dataContext) {
    return myFrozenColumnTable.isPastePossible();
  }

  @Override
  public boolean isPasteEnabled(@NotNull DataContext dataContext) {
    return myFrozenColumnTable.isPastePossible();
  }

  @Override
  public void performPaste(@NotNull DataContext dataContext) {
    Transferable transferable = CopyPasteManager.getInstance().getContents();

    if (transferable == null) {
      return;
    }

    myFrozenColumnTable.paste(transferable);
  }

  @Override
  public Dimension getPreferredSize() {
    if (getColumnCount() == 0 && myFrozenColumnTable.getFrozenTable().getColumnCount() > 0) {
      // Allow the vertical scrollbar to show even when there are no locales defined (b/165896691)
      Dimension size = myFrozenColumnTable.getFrozenTable().getPreferredSize();
      size.width = 0;
      return size;
    }
    return super.getPreferredSize();
  }

  @Override
  public String toString() {
    return getName();
  }

  private final class SubTableSpeedSearch extends TableSpeedSearch {
    private boolean myCreatingPopup;

    private SubTableSpeedSearch() {
      super(SubTable.this, null, (o, cell) -> toSearchString(o));
      addChangeListener(event -> {
        if (!myCreatingPopup && event.getNewValue() == null && SubTable.this.hasFocus()) {
          myFrozenColumnTable.focusSelectedSubTable();
        }
      });
    }

    @Override
    protected boolean isSpeedSearchEnabled() {
      // Search the whole table, even from a sub table without columns (e.g. no locales, or all filtered out), but not while editing.
      return myFrozenColumnTable.getRowCount() != 0 &&
             myFrozenColumnTable.getColumnCount() != 0 &&
             !myFrozenColumnTable.getFrozenTable().isEditing() &&
             !myFrozenColumnTable.getScrollableTable().isEditing();
    }

    @Override
    protected int getElementCount() {
      return myFrozenColumnTable.getRowCount() * myFrozenColumnTable.getColumnCount();
    }

    @Override
    protected int getSelectedIndex() {
      int row = myFrozenColumnTable.getSelectedRow();
      int column = myFrozenColumnTable.getSelectedColumn();
      return row > -1 && column > -1 ? row * myFrozenColumnTable.getColumnCount() + column : -1;
    }

    @Override
    protected String getElementText(Object element) {
      int index = ((Integer)element).intValue();
      int columnCount = myFrozenColumnTable.getColumnCount();
      int row = index / columnCount;
      int column = index % columnCount;
      return toSearchString(myFrozenColumnTable.getValueAt(row, column));
    }

    @Override
    protected boolean isMatchingRow(int modelRow, String pattern) {
      int viewRow = convertRowIndexToView(modelRow);
      if (viewRow < 0) {
        return false;
      }
      int columns = myFrozenColumnTable.getColumnCount();
      for (int col = 0; col < columns; col++) {
        String str = toSearchString(myFrozenColumnTable.getValueAt(viewRow, col));
        if (compare(str, pattern)) {
          return true;
        }
      }
      return false;
    }

    @Override
    protected SearchPopup createPopup(String s) {
      myCreatingPopup = true;
      try {
        return super.createPopup(s);
      }
      finally {
        myCreatingPopup = false;
      }
    }

    @Override
    protected void selectElement(Object element, String selectedText) {
      if (element instanceof Integer index) {
        int columnCount = myFrozenColumnTable.getColumnCount();
        int row = index / columnCount;
        int column = index % columnCount;
        // Keep focus on this SubTable while the speed-search popup is open (or being created, when mySearchPopup is still null) so
        // focusLost doesn't close it.
        myFrozenColumnTable.selectCellAt(row, column, !myCreatingPopup && getEnteredPrefix() == null);
      }
      else {
        myFrozenColumnTable.clearSelection();
      }
    }

    private static @NotNull String toSearchString(Object value) {
      return value == null || value instanceof Boolean ? "" : value.toString();
    }
  }
}
