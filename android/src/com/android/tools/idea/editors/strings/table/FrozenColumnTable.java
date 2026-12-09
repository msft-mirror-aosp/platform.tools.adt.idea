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

import com.google.common.annotations.VisibleForTesting;
import com.intellij.openapi.actionSystem.DataSink;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.ui.components.JBScrollPane;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.datatransfer.Transferable;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.IntUnaryOperator;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.ActionMap;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.TransferHandler;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellEditor;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import javax.swing.table.TableModel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class FrozenColumnTable<M extends TableModel> {
  private M myModel;

  private final int myFrozenColumnCount;
  private final Collection<FrozenColumnTableListener> myListeners;

  private SubTable<M> myFrozenTable;
  private SubTable<M> myScrollableTable;
  private SubTable<M> myLastFocusedSubTable;
  private JScrollPane myScrollPane;
  private int rowHeight;

  // Row, model row and column index that were sent via the FrozenColumnTableListeners
  private int myLastSelectedRow;
  private int myLastSelectedModelRow;
  private int myLastSelectedColumn;

  // Column selection across the 2 tables:
  private int myAnchorColumn;
  private int mySelectedColumn;
  private boolean myUpdatingColumnSelection;
  private boolean myMirroringRowSelection;
  // Whether the row sorter is notifying the sub tables of a change. Each sub table then restores its own row selection in its own terms, so
  // mirroring one into the other halfway would make the second one restore the wrong rows; see onRowSorterChanged.
  private boolean mySortingRows;
  // Whether the current mouse press (until its release) is a popup click, whose drags must not change the selection.
  private boolean myPopupPressActive;
  // Whether a non-popup left-button press is active (until release), so synthetic Autoscroller drags reaching BasicTableUI first
  // don't treat BasicTableUI's single-table column selection as a direct user selection and wipe the other table's columns.
  private boolean myLeftDragActive;
  // The last column selection of each sub table, to ignore events that don't change it (see onColumnSelectionChanged). All programmatic
  // changes to a sub table column selection model must go through updateColumnSelection(), or they are treated as a direct user selection.
  // Note that column model changes (createDefaultColumnsFromModel, a column filter, setModel) also change the column selection models and
  // are treated that way too: they may clear the other sub table's column selection and reset the selected and anchor column.
  private ColumnSelectionSnapshot myLastFrozenColumns = ColumnSelectionSnapshot.EMPTY;
  private ColumnSelectionSnapshot myLastScrollableColumns = ColumnSelectionSnapshot.EMPTY;

  @Nullable
  private FrozenColumnTableRowSorter<M> myRowSorter;
  private final CellSelectionListener<M> myCellSelectionListener;
  // SubTable.processMouseEvent owns the routing of mouse presses (see onSubTableMousePressed); these listeners are registered on the sub
  // tables for popup triggers on mouse release only.
  private final CellPopupTriggerListener<M> myFrozenPopupListener;
  private final CellPopupTriggerListener<M> myScrollablePopupListener;

  FrozenColumnTable(@NotNull M model, int frozenColumnCount) {
    myModel = model;
    myFrozenColumnCount = frozenColumnCount;
    myListeners = new ArrayList<>();
    myCellSelectionListener = new CellSelectionListener<>();
    myFrozenPopupListener = new CellPopupTriggerListener<>(IntUnaryOperator.identity());
    myScrollablePopupListener = new CellPopupTriggerListener<>(viewColumnIndex -> myFrozenTable.getColumnCount() + viewColumnIndex);

    initFrozenTable();
    initScrollableTable();
    initScrollPane();
    myLastFocusedSubTable = myFrozenTable;

    registerActionOverrides();
    new SubTableHoverListener(myFrozenTable, myScrollableTable).install();

    myLastSelectedRow = -1;
    myLastSelectedModelRow = -1;
    myLastSelectedColumn = -1;

    myAnchorColumn = -1;
    mySelectedColumn = -1;
  }

  private void registerActionOverrides() {
    registerActionOverrides(myFrozenTable);
    registerActionOverrides(myScrollableTable);
  }

  private void registerActionOverrides(@NotNull JTable table) {
    ActionMap map = table.getActionMap();
    for (ActionType type : ActionType.getEntries()) {
      map.put(type.getActionName(), new TableAction(type, this));
    }
    // Cut and Copy are handled by the IDE's CutProvider / CopyProvider on SubTable; disable Swing's BasicTableUI TransferHandler
    // fallback so disabled Cut (e.g. when a key column is selected) doesn't fall through to Swing's partial single-table copy.
    AbstractAction noOp = new AbstractAction() {
      @Override
      public void actionPerformed(@NotNull ActionEvent event) { }
    };
    map.put(TransferHandler.getCutAction().getValue(Action.NAME), noOp);
    map.put(TransferHandler.getCopyAction().getValue(Action.NAME), noOp);
  }

  private void initFrozenTable() {
    myFrozenTable = new SubTable<>(new SubTableModel(myModel, () -> 0, () -> myFrozenColumnCount), this);
    myFrozenTable.setName("frozenTable");

    IntUnaryOperator converter = IntUnaryOperator.identity();
    myFrozenTable.getTableHeader().addMouseListener(new HeaderPopupTriggerListener<>(converter));

    myFrozenTable.getSelectionModel().addListSelectionListener(event -> {
      if (mirrorRowSelection(myFrozenTable, myScrollableTable)) {
        fireSelectedCellChanged(false);
      }
    });

    myFrozenTable.getColumnModel().getSelectionModel().addListSelectionListener(event -> {
      onColumnSelectionChanged(myFrozenTable, myScrollableTable);
      fireSelectedCellChanged(false);
    });

    myFrozenTable.addComponentListener(new ComponentAdapter() {
      @Override
      public void componentResized(@NotNull ComponentEvent event) {
        Component header = myScrollPane.getRowHeader();

        Dimension size = header.getPreferredSize();
        size.width = myFrozenTable.getWidth();

        header.setPreferredSize(size);
        myScrollPane.revalidate();
      }
    });

    myFrozenTable.addMouseListener(myFrozenPopupListener);
    myFrozenTable.addMouseMotionListener(new AutoscrollDragListener());
    myFrozenTable.addFocusListener(new FocusAdapter() {
      public void focusGained(@NotNull FocusEvent event) {
        myLastFocusedSubTable = myFrozenTable;
      }
    });
  }

  private void initScrollableTable() {
    myScrollableTable = new SubTable<>(new SubTableModel(myModel, () -> myFrozenColumnCount, myModel::getColumnCount), this);
    myScrollableTable.setName("scrollableTable");

    IntUnaryOperator converter = viewColumnIndex -> myFrozenTable.getColumnCount() + viewColumnIndex;
    myScrollableTable.getTableHeader().addMouseListener(new HeaderPopupTriggerListener<>(converter));

    myScrollableTable.getSelectionModel().addListSelectionListener(event -> {
      if (mirrorRowSelection(myScrollableTable, myFrozenTable)) {
        fireSelectedCellChanged(false);
      }
    });

    myScrollableTable.getColumnModel().getSelectionModel().addListSelectionListener(event -> {
      onColumnSelectionChanged(myScrollableTable, myFrozenTable);
      fireSelectedCellChanged(false);
    });

    myScrollableTable.addMouseListener(myScrollablePopupListener);
    myScrollableTable.addMouseMotionListener(new AutoscrollDragListener());
    myScrollableTable.addFocusListener(new FocusAdapter() {
      public void focusGained(@NotNull FocusEvent event) {
        myLastFocusedSubTable = myScrollableTable;
      }
    });
  }

  /**
   * Called by {@link FrozenColumnTableRowSorter} before ({@code started}) and after the sub tables are notified of a row sorter change:
   * the row selection isn't mirrored between the sub tables while they restore their selections, and is synchronized afterwards.
   */
  void onRowSorterChanged(boolean started) {
    mySortingRows = started;
    if (started) {
      return;
    }
    // Only mirror if the sub tables restored different selections, or a lead outside of the selected rows (see mirrorRowSelection):
    // setting a selection outside of JTable's sorter update would drop the selection of rows hidden by a row filter, which JTable restores
    // when the filter shows them again.
    if (needsRowSelectionSync()) {
      mirrorRowSelection(myFrozenTable, myScrollableTable);
    }
    // Always: the selection listeners didn't fire while sorting, and the lead's view or model row may have changed (or the row may now
    // be hidden).
    fireSelectedCellChanged(false);
  }

  private boolean needsRowSelectionSync() {
    ListSelectionModel sm = myFrozenTable.getSelectionModel();
    ListSelectionModel otherSm = myScrollableTable.getSelectionModel();
    int min = sm.getMinSelectionIndex();
    int max = sm.getMaxSelectionIndex();
    int lead = sm.getLeadSelectionIndex();
    int anchor = sm.getAnchorSelectionIndex();
    boolean leadSelected = sm.isSelectionEmpty() || (min <= lead && lead <= max);
    // When no rows are filtered out, also normalize anchor and lead to opposite ends of [min, max] so Shift-click/drag extends the whole
    // interval; skip this when a row filter hides rows so we don't clear JTable.SortManager's saved hidden-row selection.
    boolean endpointsNormalized = sm.isSelectionEmpty() ||
                                  getRowCount() < myModel.getRowCount() ||
                                  (anchor == min && lead == max) ||
                                  (anchor == max && lead == min);
    return !leadSelected ||
           !endpointsNormalized ||
           min != otherSm.getMinSelectionIndex() ||
           max != otherSm.getMaxSelectionIndex() ||
           lead != otherSm.getLeadSelectionIndex() ||
           anchor != otherSm.getAnchorSelectionIndex();
  }

  private boolean mirrorRowSelection(@NotNull JTable fromTable, @NotNull JTable toTable) {
    if (myMirroringRowSelection || mySortingRows) {
      return false;
    }
    myMirroringRowSelection = true;
    try {
      ListSelectionModel fsm = fromTable.getSelectionModel();
      ListSelectionModel tsm = toTable.getSelectionModel();
      int first = fsm.getMinSelectionIndex();
      int last = fsm.getMaxSelectionIndex();
      if (first == -1) {
        tsm.clearSelection();
      }
      else {
        int lead = fsm.getLeadSelectionIndex();
        // Give both tables the same anchor and lead (at opposite ends of the interval), also when JTable.restoreSortingSelection left the
        // lead inside the interval or the anchor at the lead, so that Shift-clicks and drags extend from the same row in both tables.
        int anchor = lead == first ? last : first;
        int newLead = lead == first ? first : last;
        if (fsm.getAnchorSelectionIndex() != anchor || lead != newLead) {
          fsm.setSelectionInterval(anchor, newLead);
        }
        tsm.setSelectionInterval(anchor, newLead);
      }
      return true;
    }
    finally {
      myMirroringRowSelection = false;
    }
  }

  private void onColumnSelectionChanged(@NotNull JTable table, @NotNull JTable otherTable) {
    if (myUpdatingColumnSelection || myLeftDragActive) {
      return;
    }
    ListSelectionModel sm = table.getColumnModel().getSelectionModel();
    ColumnSelectionSnapshot last = table == myFrozenTable ? myLastFrozenColumns : myLastScrollableColumns;
    if (ColumnSelectionSnapshot.of(sm).equals(last)) {
      // Ignore valueIsAdjusting-only events (e.g. BasicTableUI.mouseReleased after a cross-table drag).
      return;
    }
    if (!sm.isSelectionEmpty()) {
      updateColumnSelection(() -> otherTable.getColumnModel().getSelectionModel().clearSelection());
      mySelectedColumn = adjustedColumnIndex(sm.getLeadSelectionIndex(), table);
      myAnchorColumn = adjustedColumnIndex(sm.getAnchorSelectionIndex(), table);
    }
    else {
      moveLeadToColumnSelectionOf(otherTable);
      recordColumnSelection();
    }
  }

  /**
   * Sets the selected and anchor column from the column selection of {@code table}, or to -1 if it has none. Used when the column selection
   * of the other sub table became empty (e.g. after its columns were removed), so that they stay within the remaining column selection.
   */
  private void moveLeadToColumnSelectionOf(@NotNull JTable table) {
    ListSelectionModel sm = table.getColumnModel().getSelectionModel();
    if (sm.isSelectionEmpty()) {
      mySelectedColumn = -1;
      myAnchorColumn = -1;
    }
    else {
      mySelectedColumn = adjustedColumnIndex(sm.getLeadSelectionIndex(), table);
      myAnchorColumn = adjustedColumnIndex(sm.getAnchorSelectionIndex(), table);
    }
  }

  /**
   * Rebuilds the columns of {@code table} (see {@link SubTable#createDefaultColumnsFromModel}) without treating the intermediate column
   * selection changes (each removed column shifts the selection) as direct user selections, which would clear the column selection of the
   * other sub table. Afterwards the selected and anchor column are moved to the remaining column selection if {@code table} lost its own.
   */
  void rebuildColumns(@NotNull JTable table, @NotNull Runnable rebuild) {
    if (myFrozenTable == null || myScrollableTable == null) {
      rebuild.run();
      return;
    }
    updateColumnSelection(rebuild);
    if (table.getColumnModel().getSelectionModel().isSelectionEmpty()) {
      moveLeadToColumnSelectionOf(table == myFrozenTable ? myScrollableTable : myFrozenTable);
    }
    fireSelectedCellChanged(false);
  }

  /**
   * Runs {@code action}, which changes column selection models of the sub tables, without treating its changes as direct user selections.
   * All programmatic column selection changes must go through this method.
   */
  private void updateColumnSelection(@NotNull Runnable action) {
    boolean wasUpdating = myUpdatingColumnSelection;
    myUpdatingColumnSelection = true;
    try {
      action.run();
    }
    finally {
      myUpdatingColumnSelection = wasUpdating;
      if (!wasUpdating) {
        recordColumnSelection();
      }
    }
  }

  private void recordColumnSelection() {
    myLastFrozenColumns = ColumnSelectionSnapshot.of(myFrozenTable.getColumnModel().getSelectionModel());
    myLastScrollableColumns = ColumnSelectionSnapshot.of(myScrollableTable.getColumnModel().getSelectionModel());
  }

  private record ColumnSelectionSnapshot(int min, int max, int lead, int anchor) {
    static final ColumnSelectionSnapshot EMPTY = new ColumnSelectionSnapshot(-1, -1, -1, -1);

    static @NotNull ColumnSelectionSnapshot of(@NotNull ListSelectionModel model) {
      return new ColumnSelectionSnapshot(model.getMinSelectionIndex(), model.getMaxSelectionIndex(), model.getLeadSelectionIndex(),
                                         model.getAnchorSelectionIndex());
    }
  }

  private int adjustedColumnIndex(int index, JTable table) {
    if (index < 0) {
      return index;
    }
    return table == myFrozenTable ? index : index + getFrozenColumnCount();
  }

  public boolean skipTransferTo(@NotNull Component toComponent, @NotNull Component fromComponent) {
    if (fromComponent instanceof SubTable<?>) {
      // If coming from a SubTable, then skip the next SubTable:
      return toComponent instanceof SubTable<?>;
    }
    else {
      // If coming from a different control, then skip this SubTable if this is not the last focused SubTable:
      return toComponent instanceof SubTable<?> && myLastFocusedSubTable != toComponent;
    }
  }

  private static final class HeaderPopupTriggerListener<M extends TableModel> extends MouseAdapter {
    private final IntUnaryOperator myConverter;

    private HeaderPopupTriggerListener(@NotNull IntUnaryOperator converter) {
      myConverter = converter;
    }

    @Override
    public void mousePressed(@NotNull MouseEvent event) {
      mousePressedOrReleased(event);
    }

    @Override
    public void mouseReleased(@NotNull MouseEvent event) {
      mousePressedOrReleased(event);
    }

    private void mousePressedOrReleased(@NotNull MouseEvent event) {
      if (!event.isPopupTrigger()) {
        return;
      }

      JTableHeader header = (JTableHeader)event.getSource();
      Point point = event.getPoint();
      int subTableIndex = header.columnAtPoint(point);

      if (subTableIndex == -1) {
        return;
      }

      @SuppressWarnings("unchecked")
      SubTable<M> subTable = (SubTable<M>)header.getTable();

      FrozenColumnTable<M> source = subTable.getFrozenColumnTable();
      int frozenColumnTableIndex = myConverter.applyAsInt(subTableIndex);
      FrozenColumnTableEvent frozenColumnTableEvent = new FrozenColumnTableEvent(source, -1, frozenColumnTableIndex, point, header);

      source.getListeners().forEach(listener -> listener.headerPopupTriggered(frozenColumnTableEvent));
    }
  }

  final void fireSelectedCellChanged(boolean force) {
    int selectedRow = getSelectedRow();
    int selectedModelRow = selectedRow >= 0 && selectedRow < getRowCount() ? convertRowIndexToModel(selectedRow) : -1;
    int selectedColumn = getSelectedColumn();

    if (!force &&
        myLastSelectedRow == selectedRow &&
        myLastSelectedModelRow == selectedModelRow &&
        myLastSelectedColumn == selectedColumn) {
      return;
    }

    myLastSelectedRow = selectedRow;
    myLastSelectedModelRow = selectedModelRow;
    myLastSelectedColumn = selectedColumn;

    myListeners.forEach(FrozenColumnTableListener::selectedCellChanged);
  }

  /** Stops (commits) cell editing in the sub table other than {@code activeSubTable}. Returns false if the editor refused to stop. */
  boolean stopEditingOnOtherSubTable(@NotNull SubTable<M> activeSubTable) {
    return stopEditing(activeSubTable == myFrozenTable ? myScrollableTable : myFrozenTable);
  }

  /** Stops (commits) cell editing in both sub tables. Returns false if an editor refused to stop (e.g. invalid value), which stays open. */
  boolean stopEditing() {
    return stopEditing(myFrozenTable) && stopEditing(myScrollableTable);
  }

  private static boolean stopEditing(@NotNull JTable table) {
    TableCellEditor editor = table.getCellEditor();
    return !table.isEditing() || editor == null || editor.stopCellEditing();
  }

  /**
   * Called by {@link SubTable#processMouseEvent} after BasicTableUI handled a plain left press on {@code subTable}, which only changes the
   * column selection of that sub table: clears the column selection of the other sub table, and updates the selected and anchor column,
   * also when the column selection of {@code subTable} didn't change (e.g. a click in its only selected column).
   */
  void onSubTablePlainPressed(@NotNull SubTable<M> subTable) {
    ListSelectionModel sm = subTable.getColumnModel().getSelectionModel();
    if (sm.isSelectionEmpty()) {
      return;
    }
    JTable otherTable = subTable == myFrozenTable ? myScrollableTable : myFrozenTable;
    updateColumnSelection(() -> otherTable.getColumnModel().getSelectionModel().clearSelection());
    mySelectedColumn = adjustedColumnIndex(sm.getLeadSelectionIndex(), subTable);
    myAnchorColumn = adjustedColumnIndex(sm.getAnchorSelectionIndex(), subTable);
    myLeftDragActive = true;
    fireSelectedCellChanged(false);
  }

  /** Called by {@link SubTable#processMouseEvent} on every mouse release, which ends a popup press (see onSubTableMouseDragged). */
  void onSubTableMouseReleased() {
    myPopupPressActive = false;
    myLeftDragActive = false;
  }

  /** Whether a non-popup left-button press is active (until release); see {@link SubTable#changeSelection}. */
  boolean isLeftDragActive() {
    return myLeftDragActive && !myUpdatingColumnSelection;
  }

  /**
   * Handles a mouse press on {@code subTable}, called by {@link SubTable#processMouseEvent} for popup and modified presses before the
   * other mouse listeners (which don't get the press if it is consumed): updates the selection, and fires the popup trigger on press.
   */
  void onSubTableMousePressed(@NotNull SubTable<M> subTable, @NotNull MouseEvent event) {
    onSubTableMousePressed(subTable, event, SystemInfo.isMac);
  }

  @VisibleForTesting
  void onSubTableMousePressed(@NotNull SubTable<M> subTable, @NotNull MouseEvent event, boolean isMac) {
    boolean popupClick = isPopupClick(event, isMac);
    myCellSelectionListener.mousePressed(event, popupClick);
    if (popupClick) {
      myPopupPressActive = true;
      CellPopupTriggerListener<M> popupListener = subTable == myFrozenTable ? myFrozenPopupListener : myScrollablePopupListener;
      // A popup trigger on press (Linux, macOS), or a macOS Ctrl+left press that JBTable would only turn into one after this. A right press
      // that isn't a popup trigger (Windows) fires the popup on release instead.
      if (event.isPopupTrigger() || SwingUtilities.isLeftMouseButton(event)) {
        popupListener.firePopup(event);
      }
    }
    else if (SwingUtilities.isLeftMouseButton(event)) {
      myLeftDragActive = true;
    }
  }

  /** Called by {@link SubTable#processMouseEvent} at the start of every mouse press: whether it is a popup press (see onSubTableMouseDragged). */
  void onSubTableMousePressStarted(@NotNull MouseEvent event) {
    myPopupPressActive = isPopupClick(event);
    myLeftDragActive = false;
  }

  static boolean isPopupClick(@NotNull MouseEvent event) {
    return isPopupClick(event, SystemInfo.isMac);
  }

  /** Whether {@code event} opens a context menu: a popup trigger, a right click, or on macOS a Ctrl+left click. */
  @VisibleForTesting
  static boolean isPopupClick(@NotNull MouseEvent event, boolean isMac) {
    return event.isPopupTrigger() ||
           SwingUtilities.isRightMouseButton(event) ||
           isMac && event.isControlDown() && SwingUtilities.isLeftMouseButton(event);
  }

  /**
   * Handles a mouse drag on a sub table, called by {@link SubTable#processMouseMotionEvent} before BasicTableUI: a left-button drag extends
   * the selection across both sub tables from the anchor cell. Returns whether the caller should consume the drag, so that BasicTableUI
   * doesn't also change the selection of the sub table from its own column anchor. Left-button drags that must not change the selection
   * are consumed without handling them: drags of a popup press (e.g. a small move during a macOS Ctrl+left click, whose drag events aren't
   * popup triggers), and drags while the other sub table is editing (the press was ignored because its editor refused to stop). Drags
   * while this sub table is editing are left to BasicTableUI, which reposts them to the editor.
   */
  boolean onSubTableMouseDragged(@NotNull MouseEvent event) {
    if (!SwingUtilities.isLeftMouseButton(event) || ((JTable)event.getSource()).isEditing()) {
      return false;
    }
    if (isIgnoredDrag(event)) {
      return true;
    }
    myCellSelectionListener.mouseDragged(event);
    return true;
  }

  /**
   * Whether {@code event} is a left-button drag that must not change the selection at all (see {@link #onSubTableMouseDragged}): a drag of
   * a popup press, or a drag while the other sub table is editing. {@link SubTable#processMouseMotionEvent} doesn't pass these on, so they
   * don't start JComponent's Autoscroller either, whose synthetic drags would reach BasicTableUI.
   */
  boolean isIgnoredDrag(@NotNull MouseEvent event) {
    JTable table = (JTable)event.getSource();
    if (!SwingUtilities.isLeftMouseButton(event) || table.isEditing()) {
      return false;
    }
    JTable otherTable = table == myFrozenTable ? myScrollableTable : myFrozenTable;
    return myPopupPressActive || isPopupClick(event) || otherTable.isEditing();
  }

  /** Fires cell popup triggers on mouse release. Presses are routed by {@link SubTable#processMouseEvent}, see onSubTableMousePressed. */
  private static final class CellPopupTriggerListener<M extends TableModel> extends MouseAdapter {
    private final IntUnaryOperator myConverter;

    private CellPopupTriggerListener(@NotNull IntUnaryOperator converter) {
      myConverter = converter;
    }

    @Override
    public void mouseReleased(@NotNull MouseEvent event) {
      mousePressedOrReleased(event);
    }

    private void mousePressedOrReleased(@NotNull MouseEvent event) {
      if (!event.isPopupTrigger()) {
        return;
      }
      // A popup trigger on release (Windows) after a press that was ignored because a cell editor refused to stop: keep the editor, as
      // for a popup trigger on press (see SubTable.processMouseEvent).
      @SuppressWarnings("unchecked")
      FrozenColumnTable<M> source = ((SubTable<M>)event.getSource()).getFrozenColumnTable();
      if (source.getFrozenTable().isEditing() || source.getScrollableTable().isEditing()) {
        return;
      }
      firePopup(event);
    }

    private void firePopup(@NotNull MouseEvent event) {
      @SuppressWarnings("unchecked")
      SubTable<M> subTable = (SubTable<M>)event.getSource();

      Point point = event.getPoint();
      FrozenColumnTable<M> source = subTable.getFrozenColumnTable();
      int viewRowIndex = subTable.rowAtPoint(point);
      int subColumnIndex = subTable.columnAtPoint(point);
      // Keep -1 (outside of the columns): the scrollable table's converter would map it to the last frozen column.
      int viewColumnIndex = subColumnIndex < 0 ? -1 : myConverter.applyAsInt(subColumnIndex);
      FrozenColumnTableEvent frozenColumnTableEvent = new FrozenColumnTableEvent(source, viewRowIndex, viewColumnIndex, point, subTable);

      source.getListeners().forEach(listener -> listener.cellPopupTriggered(frozenColumnTableEvent));
    }
  }

  /**
   * Handles drags that bypass {@link SubTable#processMouseMotionEvent}: the synthetic drags of JComponent's Autoscroller (while the mouse is
   * held outside the viewport) go directly to the motion listeners, after BasicTableUI. Drags handled by processMouseMotionEvent are
   * consumed and skipped here.
   */
  private final class AutoscrollDragListener extends MouseAdapter {
    @Override
    public void mouseDragged(@NotNull MouseEvent event) {
      if (!event.isConsumed() && onSubTableMouseDragged(event)) {
        event.consume();
      }
    }
  }

  private static final class CellSelectionListener<M extends TableModel> extends MouseAdapter {

    /** Handles a popup or modified press (see onSubTableMousePressed); {@code popupClick} tells whether it opens a context menu. */
    void mousePressed(@NotNull MouseEvent event, boolean popupClick) {
      @SuppressWarnings("unchecked")
      SubTable<M> subTable = (SubTable<M>)event.getSource();
      FrozenColumnTable<M> source = subTable.getFrozenColumnTable();

      Point point = event.getPoint();
      int viewRowIndex = subTable.rowAtPoint(point);
      int subColumnIndex = subTable.columnAtPoint(point);
      if (viewRowIndex < 0 || subColumnIndex < 0) {
        // Outside of the cells: keep the selection, like BasicTableUI does.
        event.consume();
        return;
      }
      if (popupClick && subTable.isCellSelected(viewRowIndex, subColumnIndex)) {
        // Keep a (multi-cell) selection when the context menu is opened inside it, so that its actions apply to all selected cells.
        subTable.requestFocusInWindow();
        event.consume();
        return;
      }
      int viewColumnIndex = source.adjustedColumnIndex(subColumnIndex, subTable);
      boolean extend = event.isShiftDown();
      int viewRowAnchor = !extend || subTable.getSelectionModel().isSelectionEmpty()
                          ? viewRowIndex
                          : subTable.getSelectionModel().getAnchorSelectionIndex();
      // Select the rows first, so that gotoColumn scrolls to the clicked row rather than the previous one.
      subTable.getSelectionModel().setSelectionInterval(viewRowAnchor, viewRowIndex);
      source.gotoColumn(viewColumnIndex, extend);
      event.consume();
    }

    @Override
    public void mouseDragged(@NotNull MouseEvent event) {
      if (!SwingUtilities.isLeftMouseButton(event) || FrozenColumnTable.isPopupClick(event)) {
        return;
      }
      @SuppressWarnings("unchecked")
      SubTable<M> subTable = (SubTable<M>)event.getSource();
      FrozenColumnTable<M> source = subTable.getFrozenColumnTable();
      int rowCount = source.getRowCount();
      int columnCount = source.getColumnCount();
      if (rowCount == 0 || columnCount == 0) {
        return;
      }

      Point point = event.getPoint();
      int viewRowIndex = subTable.rowAtPoint(point);
      if (viewRowIndex < 0) {
        viewRowIndex = point.y < 0 ? 0 : rowCount - 1;
      }
      int subColumnIndex = subTable.columnAtPoint(point);
      if (subTable == source.getScrollableTable() && point.x < subTable.getVisibleRect().x) {
        // Left of the visible part of the scrolled scrollable table, i.e. over the frozen table: not the columns scrolled out of view.
        subColumnIndex = -1;
      }
      int viewColumnIndex = source.adjustedColumnIndex(subColumnIndex, subTable);
      if (viewColumnIndex < 0) {
        JTable otherTable = source.getFrozenTable() == subTable ? source.getScrollableTable() : source.getFrozenTable();
        Point otherPoint = SwingUtilities.convertPoint(subTable, point, otherTable);
        int otherColumnIndex = otherTable.columnAtPoint(otherPoint);
        if (otherTable == source.getScrollableTable() && otherPoint.x < otherTable.getVisibleRect().x) {
          // Left of the visible part of the scrolled scrollable table: not the columns scrolled out of view.
          otherColumnIndex = -1;
        }
        viewColumnIndex = source.adjustedColumnIndex(otherColumnIndex, otherTable);
        if (viewColumnIndex < 0) {
          Point frozenPoint = subTable == source.getFrozenTable() ? point : otherPoint;
          viewColumnIndex = frozenPoint.x < 0 ? 0 : columnCount - 1;
        }
      }
      int viewRowAnchor =
        subTable.getSelectionModel().isSelectionEmpty() ? viewRowIndex : subTable.getSelectionModel().getAnchorSelectionIndex();
      subTable.getSelectionModel().setSelectionInterval(viewRowAnchor, viewRowIndex);
      source.gotoColumn(viewColumnIndex, true);
      event.consume();
    }
  }

  private void initScrollPane() {
    myScrollPane = new JBScrollPane(myScrollableTable);

    myScrollPane.setCorner(ScrollPaneConstants.UPPER_LEFT_CORNER, myFrozenTable.getTableHeader());
    myScrollPane.setRowHeaderView(myFrozenTable);

    JViewport frozenViewport = (JViewport)myFrozenTable.getParent();
    JViewport scrollableViewport = (JViewport)myScrollableTable.getParent();
    frozenViewport.addChangeListener(event -> {
      int y = frozenViewport.getViewPosition().y;
      Point pos = scrollableViewport.getViewPosition();
      if (pos.y != y) {
        pos.y = y;
        scrollableViewport.setViewPosition(pos);
      }
    });
    scrollableViewport.addChangeListener(event -> {
      int y = scrollableViewport.getViewPosition().y;
      Point pos = frozenViewport.getViewPosition();
      if (pos.y != y) {
        pos.y = y;
        frozenViewport.setViewPosition(pos);
      }
    });
  }

  boolean includeColumn(int modelColumnIndex) {
    return true;
  }

  @NotNull
  TableColumn createColumn(int modelColumnIndex) {
    return new TableColumn(modelColumnIndex);
  }

  public final void setRowSelectionInterval(int viewRowIndexStart, int viewRowIndexEnd) {
    myFrozenTable.setRowSelectionInterval(viewRowIndexStart, viewRowIndexEnd);
    myScrollableTable.setRowSelectionInterval(viewRowIndexStart, viewRowIndexEnd);
  }

  public final void selectCellAt(int viewRowIndex, int viewColumnIndex) {
    selectCellAt(viewRowIndex, viewColumnIndex, true);
  }

  final void selectCellAt(int viewRowIndex, int viewColumnIndex, boolean requestFocus) {
    setRowSelectionInterval(viewRowIndex, viewRowIndex);
    gotoColumn(viewColumnIndex, false, requestFocus);
  }

  final void focusSelectedSubTable() {
    if (mySelectedColumn < 0) {
      return;
    }
    JTable table = mySelectedColumn < getFrozenColumnCount() ? myFrozenTable : myScrollableTable;
    if (!table.hasFocus()) {
      table.requestFocus();
    }
  }

  public final int getSelectedModelRowIndex() {
    int row = getSelectedRow();
    return myFrozenTable.convertRowIndexToModel(row);
  }

  public final int[] getSelectedModelRows() {
    int[] indexes = myFrozenTable.getSelectedRows();
    assert Arrays.equals(indexes, myScrollableTable.getSelectedRows());
    return Arrays.stream(indexes).map(index -> convertRowIndexToModel(index)).toArray();
  }

  public final int getSelectedRowCount() {
    int count = myFrozenTable.getSelectedRowCount();
    assert count == myScrollableTable.getSelectedRowCount();

    return count;
  }

  public final int getSelectedModelColumnIndex() {
    int column = getSelectedColumn();
    return column >= 0 ? convertColumnIndexToModel(column) : -1;
  }

  /** Returns the model indices of the selected columns of both sub tables, in view order. */
  public final int[] getSelectedModelColumns() {
    int frozenColumnCount = getFrozenColumnCount();
    return IntStream.concat(Arrays.stream(myFrozenTable.getSelectedColumns()),
                            Arrays.stream(myScrollableTable.getSelectedColumns()).map(column -> column + frozenColumnCount))
      .map(this::convertColumnIndexToModel)
      .toArray();
  }

  /**
   * Returns the selected cells, which are all selected rows times all selected columns, row by row in view order. The lead cell is only
   * one of them, see {@link #getSelectedModelRowIndex} and {@link #getSelectedModelColumnIndex}.
   *
   * <p>This builds a new list of rows x columns cells on every call (e.g. 240k cells after Select All on 3,000 keys and 80 locales), so it
   * is intended for when an action is performed, not for frequent calls such as {@code AnAction.update} or selection listeners. Use
   * {@link #getSelectedModelRows} and {@link #getSelectedModelColumns} when the rows or columns (or their counts) are enough.
   */
  @NotNull
  public final List<ModelCell> getSelectedModelCells() {
    int selectedColumns = myFrozenTable.getSelectedColumnCount() + myScrollableTable.getSelectedColumnCount();
    List<ModelCell> cells = new ArrayList<>(getSelectedRowCount() * selectedColumns);
    anySelectedModelCell(cell -> {
      cells.add(cell);
      return false;
    });
    return cells;
  }

  /**
   * Returns whether {@code predicate} matches any selected cell, testing them row by row in view order (the same cells and order as
   * {@link #getSelectedModelCells}, which uses this). Stops at the first match without building the list of cells, so it is cheaper than
   * getSelectedModelCells for e.g. {@code AnAction.update}.
   */
  public final boolean anySelectedModelCell(@NotNull Predicate<ModelCell> predicate) {
    int[] columns = getSelectedModelColumns();
    for (int row : getSelectedModelRows()) {
      for (int column : columns) {
        if (predicate.test(new ModelCell(row, column))) {
          return true;
        }
      }
    }
    return false;
  }

  /** A cell of the table model. */
  public record ModelCell(int row, int column) {
  }

  public final void selectAll() {
    if (getRowCount() == 0 || getColumnCount() == 0) {
      return;
    }
    updateColumnSelection(() -> {
      if (getFrozenColumnCount() > 0) {
        myFrozenTable.changeSelection(getRowCount() - 1, getFrozenColumnCount() - 1, false, false);
        myFrozenTable.changeSelection(0, 0, false, true);
      }
      if (myScrollableTable.getColumnCount() > 0) {
        myScrollableTable.changeSelection(getRowCount() - 1, myScrollableTable.getColumnCount() - 1, false, false);
        myScrollableTable.changeSelection(0, 0, false, true);
      }
      myAnchorColumn = getColumnCount() - 1;
      mySelectedColumn = 0;
    });
    fireSelectedCellChanged(false);
    scrollIntoView();
  }

  public final void clearSelection() {
    updateColumnSelection(() -> {
      myAnchorColumn = -1;
      mySelectedColumn = -1;
      myFrozenTable.clearSelection();
      myScrollableTable.clearSelection();
    });
  }

  // Override row movement when not extending the selection: This should clear the selection in the other table.
  public final void gotoRow(int row) {
    // Note: extendFromAnchor is false for all row actions in TableActions.
    if (getRowCount() == 0) {
      return;
    }
    row = Math.max(0, Math.min(row, getRowCount() - 1));
    int column = Math.max(0, mySelectedColumn);
    myFrozenTable.getSelectionModel().setSelectionInterval(row, row);
    myScrollableTable.getSelectionModel().setSelectionInterval(row, row);
    int fixedColumns = getFrozenColumnCount();
    updateColumnSelection(() -> {
      if (column < fixedColumns) {
        myFrozenTable.getColumnModel().getSelectionModel().setSelectionInterval(column, column);
        myScrollableTable.getColumnModel().getSelectionModel().clearSelection();
      }
      else {
        myFrozenTable.getColumnModel().getSelectionModel().clearSelection();
        myScrollableTable.getColumnModel().getSelectionModel().setSelectionInterval(column - fixedColumns, column - fixedColumns);
      }
      myAnchorColumn = column;
      mySelectedColumn = column;
    });
    fireSelectedCellChanged(false);
    scrollIntoView();
  }

  // Override row PgUp, PgDn when not extending the selection: This should clear the selection in the other table.
  public final void scrollRow(boolean forwards) {
    // Code taken from BasicTableUI:
    int selectedRow = getSelectedRow();
    if (selectedRow < 0 || !(SwingUtilities.getUnwrappedParent(myFrozenTable).getParent() instanceof JScrollPane)) {
      return;
    }
    Dimension delta = myFrozenTable.getParent().getSize();
    Rectangle r = myFrozenTable.getCellRect(selectedRow, 0, true);
    if (forwards) {
      // scroll by at least one cell
      r.y += Math.max(delta.height, r.height);
    } else {
      r.y -= delta.height;
    }

    int newRow = myFrozenTable.rowAtPoint(r.getLocation());
    if (newRow == -1 && forwards) {
      newRow = getRowCount();
    }
    gotoRow(newRow);
  }

  public final void gotoColumn(int column, boolean extendFromAnchor) {
    gotoColumn(column, extendFromAnchor, true);
  }

  private void gotoColumn(int column, boolean extendFromAnchor, boolean requestFocus) {
    int columnCount = getColumnCount();
    if (columnCount == 0) {
      return;
    }
    int clampedColumn = Math.max(0, Math.min(column, columnCount - 1));
    updateColumnSelection(() -> {
      if (!extendFromAnchor) {
        myAnchorColumn = -1;

        int row = getSelectedRow();
        myFrozenTable.getSelectionModel().setSelectionInterval(row, row);
      }
      if (clampedColumn < getFrozenColumnCount()) {
        gotoFrozenColumn(clampedColumn, requestFocus);
      }
      else {
        gotoScrollableColumn(clampedColumn - getFrozenColumnCount(), requestFocus);
      }
    });
    fireSelectedCellChanged(false);
    scrollIntoView();
  }

  private void gotoFrozenColumn(int column, boolean requestFocus) {
    final int targetColumn = Math.max(0, column);
    if (myAnchorColumn < 0) {
      myAnchorColumn = targetColumn;
    }

    int scrollableAnchor = myAnchorColumn - getFrozenColumnCount();
    if (scrollableAnchor < 0) {
      myScrollableTable.getColumnModel().getSelectionModel().clearSelection();
    }
    else {
      myScrollableTable.getColumnModel().getSelectionModel().setSelectionInterval(scrollableAnchor, 0);
    }

    int frozenAnchor = Math.min(myAnchorColumn, getFrozenColumnCount() - 1);
    myFrozenTable.getColumnModel().getSelectionModel().setSelectionInterval(frozenAnchor, targetColumn);

    if (requestFocus && !myFrozenTable.hasFocus()) {
      myFrozenTable.requestFocus();
    }
    mySelectedColumn = targetColumn;
  }

  private void gotoScrollableColumn(int column, boolean requestFocus) {
    final int targetColumn = Math.min(myScrollableTable.getColumnCount() - 1, column);
    if (myAnchorColumn < 0) {
      myAnchorColumn = targetColumn + getFrozenColumnCount();
    }

    if (myAnchorColumn >= myFrozenTable.getColumnCount()) {
      myFrozenTable.getColumnModel().getSelectionModel().clearSelection();
    }
    else {
      myFrozenTable.getColumnModel().getSelectionModel().setSelectionInterval(myAnchorColumn, getFrozenColumnCount() - 1);
    }

    int scrollableAnchor = Math.max(myAnchorColumn - getFrozenColumnCount(), 0);
    myScrollableTable.getColumnModel().getSelectionModel().setSelectionInterval(scrollableAnchor, targetColumn);

    if (requestFocus && !myScrollableTable.hasFocus()) {
      myScrollableTable.requestFocus();
    }
    mySelectedColumn = targetColumn + getFrozenColumnCount();
  }

  private void scrollIntoView() {
    int row = getSelectedRow();
    int column = mySelectedColumn;
    if (row < 0 || column < 0) {
      return;
    }
    JTable table = myFrozenTable;
    if (column >= getFrozenColumnCount()) {
      table = myScrollableTable;
      column -= getFrozenColumnCount();
    }
    Rectangle cellRect = table.getCellRect(row, column, false);
    if (cellRect != null) {
      table.scrollRectToVisible(cellRect);
    }
  }

  @Nullable
  private JViewport getViewportOf(JTable table) {
    Component parent = table.getParent();
    return parent instanceof JViewport ? (JViewport)parent : null;
  }

  public final int getFrozenColumnCount() {
    return myFrozenTable.getColumnCount();
  }

  @NotNull
  public final TableColumn getColumn(int viewColumnIndex) {
    if (viewColumnIndex < myFrozenTable.getColumnCount()) {
      return myFrozenTable.getColumnModel().getColumn(viewColumnIndex);
    }

    return myScrollableTable.getColumnModel().getColumn(viewColumnIndex - myFrozenTable.getColumnCount());
  }

  final int convertRowIndexToModel(int viewRowIndex) {
    int modelRowIndex = myFrozenTable.convertRowIndexToModel(viewRowIndex);
    assert modelRowIndex == myScrollableTable.convertRowIndexToModel(viewRowIndex);

    return modelRowIndex;
  }

  final int convertColumnIndexToModel(int viewColumnIndex) {
    int count = myFrozenTable.getColumnCount();
    JTable table;

    if (viewColumnIndex < count) {
      table = myFrozenTable;
    }
    else {
      table = myScrollableTable;
      viewColumnIndex -= count;
    }

    return ((SubTableModel)table.getModel()).convertColumnIndexToDelegate(table.convertColumnIndexToModel(viewColumnIndex));
  }

  @NotNull
  final TableCellRenderer getDefaultTableHeaderRenderer() {
    return myFrozenTable.getTableHeader().getDefaultRenderer();
  }

  @NotNull
  final TableCellRenderer getCellRenderer(int viewRowIndex, int viewColumnIndex) {
    int count = myFrozenTable.getColumnCount();

    if (viewColumnIndex < count) {
      return myFrozenTable.getCellRenderer(viewRowIndex, viewColumnIndex);
    }

    return myScrollableTable.getCellRenderer(viewRowIndex, viewColumnIndex - count);
  }

  final int getPreferredWidth(@NotNull TableCellRenderer renderer, @NotNull Object value, int viewRowIndex, int viewColumnIndex) {
    int count = myFrozenTable.getColumnCount();
    JTable table;

    if (viewColumnIndex < count) {
      table = myFrozenTable;
    }
    else {
      table = myScrollableTable;
      viewColumnIndex -= count;
    }

    return renderer.getTableCellRendererComponent(table, value, false, false, viewRowIndex, viewColumnIndex).getPreferredSize().width + 2;
  }

  /**
   * Returns the frozen sub table. Mouse presses that open a popup or have a selection modifier are consumed before its mouse listeners (see
   * {@link SubTable#processMouseEvent}), so use {@link FrozenColumnTableListener#cellPopupTriggered} for popup menus rather than a mouse
   * listener on this table.
   */
  @NotNull
  public final JTable getFrozenTable() {
    return myFrozenTable;
  }

  /** Returns the scrollable sub table. See {@link #getFrozenTable} about its mouse listeners. */
  @NotNull
  public final JTable getScrollableTable() {
    return myScrollableTable;
  }

  @NotNull
  public final Component getScrollPane() {
    return myScrollPane;
  }

  final int getRowHeight() {
    return rowHeight;
  }

  final void setRowHeight(int rowHeight) {
    this.rowHeight = rowHeight;
  }

  final void putInInputMap(@NotNull KeyStroke keyStroke, @SuppressWarnings("SameParameterValue") @NotNull Object actionMapKey) {
    myFrozenTable.getInputMap().put(keyStroke, actionMapKey);
    myScrollableTable.getInputMap().put(keyStroke, actionMapKey);
  }

  public final void putInActionMap(@NotNull Object key, @NotNull Action action) {
    myFrozenTable.getActionMap().put(key, action);
    myScrollableTable.getActionMap().put(key, action);
  }

  public final void addFrozenColumnTableListener(@NotNull FrozenColumnTableListener listener) {
    myListeners.add(listener);
  }

  @NotNull
  final Iterable<FrozenColumnTableListener> getListeners() {
    return myListeners;
  }

  boolean isPastePossible() {
    return false;
  }

  /** Adds the data of the selection to the data context of the sub tables. Overridden by subclasses that provide data. */
  void uiDataSnapshot(@NotNull DataSink sink) {
  }

  /** Returns whether a cell editor is open in either sub table. */
  final boolean isEditingAnySubTable() {
    return myFrozenTable.isEditing() || myScrollableTable.isEditing();
  }

  /**
   * Returns whether there is something to copy: at least one selected row and one selected column (see {@link #getSelectedCellsAsText}).
   */
  final boolean isCopyPossible() {
    return getSelectedRowCount() > 0 &&
           (myFrozenTable.getSelectedColumnCount() > 0 || myScrollableTable.getSelectedColumnCount() > 0);
  }

  /**
   * Returns the selected cells (see {@link #getSelectedModelCells}) as text in the format that pasting reads (see
   * {@link GridPasteUtils#splitIntoGrid}): one line per row, with the cells separated by tabs, in view order. A value with a tab, a
   * newline or a carriage return, or which starts with a double quote, is enclosed in double quotes, with its double quotes doubled. Like
   * the Swing table copy, the last line isn't ended, unless its last cell is empty: splitIntoGrid would drop such a row otherwise. Pasting
   * converts a carriage return to a newline, but the quotes keep it inside its cell.
   *
   * <p>Keep this in sync with the parser in {@link GridPasteUtils#splitIntoGrid}, so that copied cells paste back unchanged.
   */
  @NotNull
  final String getSelectedCellsAsText() {
    int[] columns = getSelectedModelColumns();
    StringBuilder text = new StringBuilder();
    String lastCell = null;
    for (int row : getSelectedModelRows()) {
      if (lastCell != null) {
        text.append('\n');
      }
      for (int index = 0; index < columns.length; index++) {
        if (index > 0) {
          text.append('\t');
        }
        lastCell = Objects.toString(myModel.getValueAt(row, columns[index]), "");
        text.append(quoteForPaste(lastCell));
      }
    }
    if (lastCell != null && lastCell.isEmpty()) {
      text.append('\n');
    }
    return text.toString();
  }

  @NotNull
  private static String quoteForPaste(@NotNull String value) {
    if (value.indexOf('\t') < 0 && value.indexOf('\n') < 0 && value.indexOf('\r') < 0 && !value.startsWith("\"")) {
      return value;
    }
    return '"' + value.replace("\"", "\"\"") + '"';
  }

  // Overridden together with isPastePossible() by subclasses that support pasting.
  void paste(@NotNull Transferable transferable) {
  }

  /** Returns whether the selected cells can be cut (see {@link #cutSelectedCells}). Overridden by subclasses that support cutting. */
  boolean isCutPossible() {
    return false;
  }

  /**
   * Clears the selected cells for a cut. Returns false if it couldn't clear anything, in which case the clipboard is kept (see the
   * subclass for which cases that covers). Overridden together with {@link #isCutPossible}.
   */
  boolean cutSelectedCells() {
    return false;
  }

  final void createDefaultColumnsFromModel() {
    myFrozenTable.createDefaultColumnsFromModel();
    myScrollableTable.createDefaultColumnsFromModel();
  }

  final void setDefaultRenderer(@NotNull @SuppressWarnings("SameParameterValue") Class<?> c, @NotNull TableCellRenderer renderer) {
    myFrozenTable.setDefaultRenderer(c, renderer);
    myScrollableTable.setDefaultRenderer(c, renderer);
  }

  final void setDefaultEditor(@NotNull @SuppressWarnings("SameParameterValue") Class<?> c, @NotNull TableCellEditor editor) {
    myFrozenTable.setDefaultEditor(c, editor);
    myScrollableTable.setDefaultEditor(c, editor);
  }

  @Nullable
  final FrozenColumnTableRowSorter<M> getRowSorter() {
    return myRowSorter;
  }

  final void setRowSorter(@Nullable FrozenColumnTableRowSorter<M> rowSorter) {
    if (rowSorter == null) {
      myFrozenTable.setRowSorter(null);
      myScrollableTable.setRowSorter(null);
    }
    else {
      myFrozenTable.setRowSorter(rowSorter.getFrozenTableRowSorter());
      myScrollableTable.setRowSorter(rowSorter.getScrollableTableRowSorter());
    }

    myRowSorter = rowSorter;
  }

  /** Returns whether any cell in the table is selected. */
  public final boolean hasSelectedCell() {
    return getSelectedRow() >= 0 && getSelectedColumn() >= 0;
  }

  public final int getSelectedRow() {
    int row = getSelectedRow(myFrozenTable);
    assert row == getSelectedRow(myScrollableTable);

    return row;
  }

  private int getSelectedRow(@NotNull JTable table) {
    ListSelectionModel sm = table.getSelectionModel();
    return sm.isSelectionEmpty() ? -1 : sm.getLeadSelectionIndex();
  }

  public final int getSelectedColumn() {
    return mySelectedColumn;
  }

  public final int getAnchorColumn() {
    return myAnchorColumn;
  }

  public final int getRowCount() {
    int count = myFrozenTable.getRowCount();
    assert count == myScrollableTable.getRowCount();

    return count;
  }

  public final int getColumnCount() {
    return myFrozenTable.getColumnCount() + myScrollableTable.getColumnCount();
  }

  @NotNull
  public final String getColumnName(int viewColumnIndex) {
    int count = myFrozenTable.getColumnCount();

    if (viewColumnIndex < count) {
      return myFrozenTable.getColumnName(viewColumnIndex);
    }

    return myScrollableTable.getColumnName(viewColumnIndex - count);
  }

  @VisibleForTesting
  @NotNull
  public final List<Object> getColumnAt(int viewColumnIndex) {
    int count = myFrozenTable.getColumnCount();

    if (viewColumnIndex < count) {
      return myFrozenTable.getColumnAt(viewColumnIndex);
    }

    return myScrollableTable.getColumnAt(viewColumnIndex - count);
  }

  @NotNull
  public final Object getValueAt(int viewRowIndex, int viewColumnIndex) {
    int count = myFrozenTable.getColumnCount();

    if (viewColumnIndex < count) {
      return myFrozenTable.getValueAt(viewRowIndex, viewColumnIndex);
    }

    return myScrollableTable.getValueAt(viewRowIndex, viewColumnIndex - count);
  }

  public final boolean editCellAt(int viewRowIndex, int viewColumnIndex) {
    int count = myFrozenTable.getColumnCount();

    if (viewColumnIndex < count) {
      return myFrozenTable.editCellAt(viewRowIndex, viewColumnIndex);
    }

    return myScrollableTable.editCellAt(viewRowIndex, viewColumnIndex - count);
  }

  @NotNull
  public final M getModel() {
    return myModel;
  }

  public void setModel(@NotNull M model) {
    myModel = model;

    myFrozenTable.setModel(new SubTableModel(model, () -> 0, () -> myFrozenColumnCount));
    myScrollableTable.setModel(new SubTableModel(model, () -> myFrozenColumnCount, model::getColumnCount));
  }

  @Nullable
  public final TableCellEditor getCellEditor() {
    if (myFrozenTable.isEditing()) {
      return myFrozenTable.getCellEditor();
    }

    return myScrollableTable.getCellEditor();
  }

  @NotNull
  final Font getFont() {
    Font font = myFrozenTable.getFont();
    assert font.equals(myScrollableTable.getFont());

    return font;
  }
}
