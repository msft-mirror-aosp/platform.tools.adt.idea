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

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertEquals;

import com.android.tools.adtui.swing.FakeKeyboardFocusManager;
import com.android.tools.adtui.swing.FakeMouse;
import com.android.tools.adtui.swing.FakeUi;
import com.android.tools.adtui.swing.laf.HeadlessTableUI;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.ApplicationRule;
import com.intellij.testFramework.DisposableRule;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.RuleChain;
import com.intellij.ui.SpeedSearchBase;
import com.intellij.ui.speedSearch.SpeedSearchSupply;
import com.intellij.util.ArrayUtil;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionListener;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.swing.DefaultCellEditor;
import javax.swing.DefaultRowSorter;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import org.jetbrains.annotations.NotNull;
import org.junit.Rule;
import org.junit.Test;

public final class FrozenColumnTableTest {
  private final DisposableRule myRule = new DisposableRule();

  @Rule
  public RuleChain chain = new RuleChain(new ApplicationRule(), myRule);

  @Test
  public void getRowHeight() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(new DefaultTableModel(1, 4), 2);

    JTable frozenTable = frozenColumnTable.getFrozenTable();
    frozenTable.setRowHeight(26);
    assertThat(frozenTable.getRowHeight()).isEqualTo(26);

    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    scrollableTable.setRowHeight(29);
    assertThat(scrollableTable.getRowHeight()).isEqualTo(29);

    assertThat(frozenColumnTable.getRowHeight()).isEqualTo(29);
  }

  @Test
  public void tableIsScrollableEvenWithoutLocales() {
    Object[][] data = new Object[][] {
      new Object[]{"east", "app/src/main/res", false, "east"},
      new Object[]{"east", "app/src/main/res", false, "east"},
      new Object[]{"north", "app/src/main/res", false, "north"}
    };
    Object[] columns = new Object[]{"Key", "Resource Folder", "Untranslatable", "Default Value"};
    DefaultTableModel model = new DefaultTableModel(data, columns);
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(model, 4);
    frozenColumnTable.getFrozenTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    JScrollPane pane = (JScrollPane)frozenColumnTable.getScrollPane();
    pane.setBounds(0, 0, 800, 20);
    new FakeUi(pane, myRule.getDisposable());
    pane.doLayout();
    assertThat(pane.getVerticalScrollBar().isVisible()).isTrue();
  }

  @Test
  public void tableKeysCanJumpTable() {
    Object[][] data = new Object[][] {
      new Object[]{"east", "app/src/main/res", false, "east", "est", "øst"},
      new Object[]{"west", "app/src/main/res", false, "west", "ouest", "vest"},
      new Object[]{"north", "app/src/main/res", false, "north", "nord", "nord"},
      new Object[]{"south", "app/src/main/res", false, "south", "sud", "syd"}
    };
    Object[] columns = new Object[]{"Key", "Resource Folder", "Untranslatable", "Default Value", "French (fr)", "Danish (da)"};
    DefaultTableModel model = new DefaultTableModel(data, columns);
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(model, 4);
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    frozenTable.createDefaultColumnsFromModel();
    scrollableTable.createDefaultColumnsFromModel();
    JPanel panel = new JPanel(new BorderLayout());
    panel.add(frozenTable, BorderLayout.CENTER);
    panel.add(frozenColumnTable.getScrollPane(), BorderLayout.WEST);
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());
    FakeKeyboardFocusManager focusManager = new FakeKeyboardFocusManager(myRule.getDisposable());
    focusManager.setFocusOwner(frozenColumnTable.getFrozenTable());
    moveTo(frozenColumnTable, 1, 3);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});

    // Move right jumps to scrollable table:
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4});

    // Move left jumps to frozen table:
    ui.keyboard.pressAndRelease(KeyEvent.VK_LEFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});

    // Move to end jumps to scrollable table:
    ui.keyboard.pressAndRelease(KeyEvent.VK_END);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});

    // Move to the right is a noop:
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});

    // Move to home jumps to frozen table:
    ui.keyboard.pressAndRelease(KeyEvent.VK_HOME);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{0});

    // Select a range of rows:
    moveTo(frozenColumnTable, 1, 3);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_DOWN);
    ui.keyboard.pressAndRelease(KeyEvent.VK_DOWN);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});

    // Move right extending the selection jumps to scrollable table:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});

    // Move left extending the selection jumps to frozen table:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_LEFT);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});

    // Move to end extending the selection jumps to scrollable table:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_END);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4, 5});

    // Move to home jumps to frozen table:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_HOME);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 2, 1, 0});

    // Select a new range of rows with the lead on the top:
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_UP);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_UP);
    ui.keyboard.pressAndRelease(KeyEvent.VK_UP);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2, 1, 0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});

    // Move right extending the selection jumps to scrollable table:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2, 1, 0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});

    // Move left extending the selection jumps to frozen table:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_LEFT);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2, 1, 0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});

    // Move to end extending the selection jumps to scrollable table:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_END);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2, 1, 0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4, 5});

    // Move to home jumps to frozen table:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_HOME);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2, 1, 0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 2, 1, 0});

    // Move to the right should select a single cell:
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1});

    // Select columns from both tables:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4});

    // Move down removes column selection:
    ui.keyboard.pressAndRelease(KeyEvent.VK_DOWN);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4});

    // Select columns from both tables:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_LEFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_LEFT);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4, 3, 2});

    // Move down removes column selection:
    ui.keyboard.pressAndRelease(KeyEvent.VK_UP);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{2});

    // Select columns from both tables:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{2, 3, 4, 5});

    // Move down to last row removes column selection:
    ui.keyboard.press(KeyEvent.VK_CONTROL);
    ui.keyboard.pressAndRelease(KeyEvent.VK_END);
    ui.keyboard.release(KeyEvent.VK_CONTROL);
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});

    // Select columns from both tables:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_LEFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_LEFT);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5, 4, 3});

    // Move up to first row removes column selection:
    ui.keyboard.press(KeyEvent.VK_CONTROL);
    ui.keyboard.pressAndRelease(KeyEvent.VK_HOME);
    ui.keyboard.release(KeyEvent.VK_CONTROL);
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});


  }

  @Test
  public void rowSorting() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(new DefaultTableModel(1, 4), 2);
    FrozenColumnTableRowSorter<DefaultTableModel> rowSorter =
      new FrozenColumnTableRowSorter<>(new DefaultRowSorter<>() {}, frozenColumnTable);

    frozenColumnTable.setRowSorter(rowSorter);

    assertThat(frozenColumnTable.getRowSorter()).isEqualTo(rowSorter);
    assertThat(frozenColumnTable.getFrozenTable().getRowSorter()).isEqualTo(rowSorter.getFrozenTableRowSorter());
    assertThat(frozenColumnTable.getScrollableTable().getRowSorter()).isEqualTo(rowSorter.getScrollableTableRowSorter());

    frozenColumnTable.setRowSorter(null);

    assertThat(frozenColumnTable.getRowSorter()).isNull();
    assertThat(frozenColumnTable.getFrozenTable().getRowSorter()).isNull();
    assertThat(frozenColumnTable.getScrollableTable().getRowSorter()).isNull();
  }

  @Test
  public void tableSelection() {
    Object[][] data = new Object[][] {
      new Object[]{"east", "app/src/main/res", false, "east"},
      new Object[]{"west", "app/src/main/res", false, "west"},
      new Object[]{"north", "app/src/main/res", false, "north"}
    };
    Object[] columns = new Object[]{"Key", "Resource Folder", "Untranslatable", "Default Value"};
    DefaultTableModel model = new DefaultTableModel(data, columns);
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(model, 4);
    frozenColumnTable.getFrozenTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    JScrollPane pane = (JScrollPane)frozenColumnTable.getScrollPane();
    pane.setBounds(0, 0, 800, 100);
    new FakeUi(pane, myRule.getDisposable());
    pane.doLayout();

    assertEquals(0, frozenColumnTable.getSelectedModelRows().length);

    frozenColumnTable.selectCellAt(0, 0);
    assertThat(frozenColumnTable.getSelectedModelRows()).isEqualTo(new int[] {0});

    frozenColumnTable.selectCellAt(2, 3);
    assertThat(frozenColumnTable.getSelectedModelRows()).isEqualTo(new int[] {2});
  }

  @Test
  public void mouseSelections() {
    Object[][] data = new Object[][] {
      new Object[]{"east", "app/src/main/res", false, "east", "est", "øst"},
      new Object[]{"west", "app/src/main/res", false, "west", "ouest", "vest"},
      new Object[]{"north", "app/src/main/res", false, "north", "nord", "nord"},
      new Object[]{"south", "app/src/main/res", false, "south", "sud", "syd"}
    };
    Object[] columns = new Object[]{"Key", "Resource Folder", "Untranslatable", "Default Value", "French (fr)", "Danish (da)"};
    DefaultTableModel model = new DefaultTableModel(data, columns);
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(model, 4);
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    frozenTable.setUI(new HeadlessTableUI());
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    scrollableTable.setUI(new HeadlessTableUI());
    frozenTable.createDefaultColumnsFromModel();
    scrollableTable.createDefaultColumnsFromModel();
    Component panel = frozenColumnTable.getScrollPane();
    panel.setSize(2000, 2000);
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    Point p = getCellLocation(frozenTable, 1, 1, panel);
    ui.mouse.click(p.x, p.y);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1});

    p = getCellLocation(scrollableTable, 3, 1, panel);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.mouse.click(p.x, p.y);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4, 5});

    p = getCellLocation(scrollableTable, 2, 0, panel);
    ui.mouse.press(p.x, p.y);
    ui.mouse.dragTo(getCellLocation(frozenTable, 1, 3, panel));
    ui.mouse.release();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2, 1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4, 3});
  }

  @Test
  public void leftClickEditingAndCheckboxToggle() {
    Object[][] data = new Object[][] {
      new Object[]{"east", "app/src/main/res", false, "east", "est", "øst"},
      new Object[]{"west", "app/src/main/res", false, "west", "ouest", "vest"}
    };
    Object[] columns = new Object[]{"Key", "Resource Folder", "Untranslatable", "Default Value", "French (fr)", "Danish (da)"};
    DefaultTableModel model = new DefaultTableModel(data, columns) {
      @Override
      public Class<?> getColumnClass(int columnIndex) {
        return columnIndex == 2 ? Boolean.class : super.getColumnClass(columnIndex);
      }
    };
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(model, 4);
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    frozenTable.setUI(new HeadlessTableUI());
    scrollableTable.setUI(new HeadlessTableUI());
    frozenTable.createDefaultColumnsFromModel();
    scrollableTable.createDefaultColumnsFromModel();
    Component panel = frozenColumnTable.getScrollPane();
    panel.setSize(2000, 2000);
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    // Double-clicking a text cell starts editing:
    Point textCell = getCellLocation(scrollableTable, 0, 0, panel);
    ui.mouse.doubleClick(textCell.x, textCell.y);
    assertThat(scrollableTable.isEditing()).isTrue();

    // Clicking another cell stops the active editor:
    Point otherCell = getCellLocation(frozenTable, 1, 0, panel);
    ui.mouse.click(otherCell.x, otherCell.y);
    assertThat(scrollableTable.isEditing()).isFalse();

    // Single-clicking a Boolean cell toggles its value:
    Point checkboxCell = getCellLocation(frozenTable, 0, 2, panel);
    ui.mouse.click(checkboxCell.x, checkboxCell.y);
    assertThat(model.getValueAt(0, 2)).isEqualTo(true);
  }

  @Test
  public void ctrlClickSelectsOnlyClickedCell() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    // Select rows 1..3 and columns 1..5, then Ctrl-click (2, 2):
    Point p = getCellLocation(frozenTable, 1, 1, panel);
    ui.mouse.click(p.x, p.y);
    p = getCellLocation(scrollableTable, 3, 1, panel);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.mouse.click(p.x, p.y);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    p = getCellLocation(frozenTable, 2, 2, panel);
    // Cmd on macOS, where Ctrl+click opens the context menu:
    int modifier = SystemInfo.isMac ? KeyEvent.VK_META : KeyEvent.VK_CONTROL;
    ui.keyboard.press(modifier);
    ui.mouse.click(p.x, p.y);
    ui.keyboard.release(modifier);

    // The clicked cell is the only selected cell, and the lead cell:
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{2});
    assertThat(frozenColumnTable.getSelectedRow()).isEqualTo(2);
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(2);

    // Ctrl-clicking into the other sub table moves the single selected cell there:
    p = getCellLocation(scrollableTable, 0, 1, panel);
    ui.keyboard.press(modifier);
    ui.mouse.click(p.x, p.y);
    ui.keyboard.release(modifier);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(5);
  }

  @Test
  public void shiftClickAndRightClickStopCellEditing() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    // Shift-click in the same sub table commits the edit:
    frozenColumnTable.selectCellAt(0, 4);
    assertThat(scrollableTable.editCellAt(0, 0)).isTrue();
    Point p = getCellLocation(scrollableTable, 2, 1, panel);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.mouse.click(p.x, p.y);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(scrollableTable.isEditing()).isFalse();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0, 1, 2});

    // So does a right-click:
    assertThat(scrollableTable.editCellAt(0, 0)).isTrue();
    p = getCellLocation(scrollableTable, 1, 0, panel);
    ui.mouse.click(p.x, p.y, FakeMouse.Button.RIGHT);
    assertThat(scrollableTable.isEditing()).isFalse();

    // And Ctrl- and Cmd-clicks in the same sub table, which select only the clicked cell:
    for (int modifier : new int[]{KeyEvent.VK_CONTROL, KeyEvent.VK_META}) {
      frozenColumnTable.selectCellAt(0, 4);
      assertThat(scrollableTable.editCellAt(0, 0)).isTrue();
      p = getCellLocation(scrollableTable, 2, 1, panel);
      ui.keyboard.press(modifier);
      ui.mouse.click(p.x, p.y);
      ui.keyboard.release(modifier);
      assertThat(scrollableTable.isEditing()).isFalse();
      assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2});
      assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});
    }
  }

  @Test
  public void popupTriggerOnReleaseFiresOnceAfterSelectionUpdate() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    List<int[]> rowsAtPopup = new ArrayList<>();
    List<int[]> columnsAtPopup = new ArrayList<>();
    frozenColumnTable.addFrozenColumnTableListener(new FrozenColumnTableListener() {
      @Override
      public void cellPopupTriggered(@NotNull FrozenColumnTableEvent event) {
        rowsAtPopup.add(getRowSelection(frozenColumnTable));
        columnsAtPopup.add(getColumnSelection(frozenColumnTable));
      }
    });

    // Select rows 1..2 and columns 3..4.
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);

    // Windows: the press isn't a popup trigger, the release is. A right-click inside the selection keeps it, and fires once:
    dispatchRightClick(scrollableTable, 2, 0, /* triggerOnPress= */ false);
    assertThat(rowsAtPopup).hasSize(1);
    assertThat(rowsAtPopup.get(0)).isEqualTo(new int[]{1, 2});
    assertThat(columnsAtPopup.get(0)).isEqualTo(new int[]{3, 4});

    // A right-click outside the selection updates it on press, before the popup fires once on release:
    dispatchRightClick(scrollableTable, 0, 1, /* triggerOnPress= */ false);
    assertThat(rowsAtPopup).hasSize(2);
    assertThat(rowsAtPopup.get(1)).isEqualTo(new int[]{0});
    assertThat(columnsAtPopup.get(1)).isEqualTo(new int[]{5});

    // macOS/Linux: the press is the popup trigger, the release isn't. The popup fires once, not again on release:
    dispatchRightClick(scrollableTable, 3, 0, /* triggerOnPress= */ true);
    assertThat(rowsAtPopup).hasSize(3);
    assertThat(rowsAtPopup.get(2)).isEqualTo(new int[]{3});
    assertThat(columnsAtPopup.get(2)).isEqualTo(new int[]{4});
  }

  private static void dispatchRightClick(@NotNull JTable table, int row, int column, boolean triggerOnPress) {
    Rectangle cell = table.getCellRect(row, column, true);
    int x = cell.x + cell.width / 2;
    int y = cell.y + cell.height / 2;
    long when = System.currentTimeMillis();
    table.dispatchEvent(new MouseEvent(table, MouseEvent.MOUSE_PRESSED, when, InputEvent.BUTTON3_DOWN_MASK, x, y, 1, triggerOnPress,
                                       MouseEvent.BUTTON3));
    table.dispatchEvent(new MouseEvent(table, MouseEvent.MOUSE_RELEASED, when, 0, x, y, 1, !triggerOnPress, MouseEvent.BUTTON3));
  }

  @Test
  public void closingSpeedSearchPopupFocusesSubTableOfLeadCell() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    FakeKeyboardFocusManager focusManager = new FakeKeyboardFocusManager(myRule.getDisposable());
    focusManager.setFocusOwner(frozenTable);
    frozenColumnTable.selectCellAt(0, 0);

    // While the popup is open, a match in the other sub table ("syd" at row 3, column 5) keeps the focus in the frozen table:
    SpeedSearchBase<?> speedSearch = (SpeedSearchBase<?>)SpeedSearchSupply.getSupply(frozenTable, true);
    speedSearch.showPopup();
    speedSearch.findAndSelectElement("syd");
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});
    assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);

    // Closing the popup moves the focus to the sub table of the lead cell:
    speedSearch.hidePopup();
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
  }

  @Test
  public void speedSearchFirstKeystrokeMatchingOtherSubTableKeepsPopupOpen() {
    EdtTestUtil.runInEdtAndWait(() -> {
      FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
      new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
      JTable frozenTable = frozenColumnTable.getFrozenTable();
      FakeKeyboardFocusManager focusManager = new FakeKeyboardFocusManager(myRule.getDisposable());
      focusManager.setFocusOwner(frozenTable);
      frozenColumnTable.selectCellAt(0, 0);

      // 'y' only matches "syd" in the scrollable table (row 3, column 5); starting SpeedSearch via a key event must not steal focus while
      // the popup is still being created (before mySearchPopup is assigned), which would dismiss it on focusLost:
      SpeedSearchBase<?> speedSearch = (SpeedSearchBase<?>)SpeedSearchSupply.getSupply(frozenTable, true);
      frozenTable.dispatchEvent(new KeyEvent(frozenTable, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, 'y'));
      try {
        assertThat(speedSearch.isPopupActive()).isTrue();
        assertThat(speedSearch.getEnteredPrefix()).isEqualTo("y");
        assertThat(focusManager.getFocusOwner()).isSameAs(frozenTable);
        assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{3});
        assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});
      }
      finally {
        speedSearch.hidePopup();
      }
    });
  }

  @Test
  public void shiftClickIntoOtherSubTableThenDragKeepsAnchor() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    // Anchor at (1, 1) in the frozen table, Shift-press (2, 5) in the scrollable table, and drag back to (2, 4) before releasing:
    Point p = getCellLocation(frozenTable, 1, 1, panel);
    ui.mouse.click(p.x, p.y);
    p = getCellLocation(scrollableTable, 2, 1, panel);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.mouse.press(p.x, p.y);
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4, 5});
    ui.mouse.dragTo(getCellLocation(scrollableTable, 2, 0, panel));
    ui.mouse.release();
    ui.keyboard.release(KeyEvent.VK_SHIFT);

    // The frozen columns from the anchor are kept:
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4});
    assertThat(frozenColumnTable.getAnchorColumn()).isEqualTo(1);
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(4);
  }

  @Test
  public void plainClickInSoleSelectedColumnClearsOtherSubTable() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    // Click (0, 4) and Shift-click (0, 3): column 3 in the frozen table and column 4, the only one, in the scrollable table.
    Point p = getCellLocation(scrollableTable, 0, 0, panel);
    ui.mouse.click(p.x, p.y);
    p = getCellLocation(frozenTable, 0, 3, panel);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.mouse.click(p.x, p.y);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4, 3});

    // A plain click in the already selected scrollable column selects only that cell:
    p = getCellLocation(scrollableTable, 1, 0, panel);
    ui.mouse.click(p.x, p.y);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(4);
    assertThat(frozenColumnTable.getAnchorColumn()).isEqualTo(4);

    // Mirror case: select column 3, Shift+Right to column 4, then plain-click column 3 (the only selected frozen column):
    frozenColumnTable.selectCellAt(0, 3);
    frozenColumnTable.gotoColumn(4, true);
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});
    p = getCellLocation(frozenTable, 1, 3, panel);
    ui.mouse.click(p.x, p.y);
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(3);
    assertThat(frozenColumnTable.getAnchorColumn()).isEqualTo(3);
  }

  @Test
  public void autoscrollDragKeepsCrossTableSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    // Drag from (1, 1) in the frozen table to (2, 5) in the scrollable table, keeping the button down:
    Point p = getCellLocation(frozenTable, 1, 1, panel);
    ui.mouse.press(p.x, p.y);
    ui.mouse.dragTo(getCellLocation(scrollableTable, 2, 1, panel));
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4, 5});

    // The Autoscroller sends synthetic drags directly to the press table's motion listeners (after BasicTableUI), bypassing
    // SubTable.processMouseMotionEvent. One at the same scrollable cell, below in row 3, keeps the cross-table columns:
    Rectangle cell = scrollableTable.getCellRect(3, 1, true);
    Point target = SwingUtilities.convertPoint(scrollableTable, cell.x + cell.width / 2, cell.y + cell.height / 2, frozenTable);
    MouseEvent drag = new MouseEvent(frozenTable, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(), InputEvent.BUTTON1_DOWN_MASK,
                                     target.x, target.y, 0, false, MouseEvent.NOBUTTON);
    for (MouseMotionListener listener : frozenTable.getMouseMotionListeners()) {
      listener.mouseDragged(drag);
    }
    ui.mouse.release();

    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4, 5});

    // Also test the production listener order (BasicTableUI before AutoscrollDragListener) when Shift-dragging within the scrollable table:
    p = getCellLocation(frozenTable, 1, 1, panel);
    ui.mouse.click(p.x, p.y);
    p = getCellLocation(scrollableTable, 2, 1, panel);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.mouse.press(p.x, p.y);
    cell = scrollableTable.getCellRect(3, 0, true);
    drag = new MouseEvent(scrollableTable, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(),
                          InputEvent.BUTTON1_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK,
                          cell.x + cell.width / 2, cell.y + cell.height / 2, 0, false, MouseEvent.NOBUTTON);
    MouseMotionListener[] listeners = scrollableTable.getMouseMotionListeners();
    for (int i = listeners.length - 1; i >= 0; i--) {
      listeners[i].mouseDragged(drag);
    }
    ui.mouse.release();
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4});
  }

  @Test
  public void autoscrollDragFromScrolledScrollableTableOverFrozenTable() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    JScrollPane scrollPane = (JScrollPane)frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(scrollPane, myRule.getDisposable());
    int col0Width = scrollableTable.getCellRect(0, 0, true).width;
    scrollPane.setSize(frozenTable.getPreferredSize().width + col0Width, 200);
    ui.layout();

    // Scroll scrollableTable horizontally so its column 0 is scrolled off to the left:
    scrollPane.getViewport().setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
    if (scrollPane.getColumnHeader() != null) {
      scrollPane.getColumnHeader().setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
    }
    scrollPane.getViewport().setViewPosition(new Point(col0Width, 0));
    int scrolledX = scrollableTable.getVisibleRect().x;
    assertThat(scrolledX).isGreaterThan(0);

    // Press in visible scrollable column 1 (view column 5), then drag just across the boundary into frozen column 3 (so the point in
    // scrollableTable coordinates lands inside scrolled-off column 0):
    Point start = getCellLocation(scrollableTable, 1, 1, scrollPane);
    ui.mouse.press(start.x, start.y);
    Rectangle frozenCell = frozenTable.getCellRect(2, 3, true);
    Point overFrozen = SwingUtilities.convertPoint(frozenTable, frozenCell.x + frozenCell.width - 5,
                                                   frozenCell.y + frozenCell.height / 2, scrollPane);
    ui.mouse.dragTo(overFrozen);
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5, 4, 3});

    // Simulate an Autoscroller synthetic drag at that same point over the frozen table (production order: BasicTableUI before
    // AutoscrollDragListener). BasicTableUI must not scroll column 0 back into view and wipe the frozen column selection:
    Point dragPoint = SwingUtilities.convertPoint(scrollPane, overFrozen, scrollableTable);
    assertThat(dragPoint.x).isLessThan(scrolledX);
    assertThat(scrollableTable.columnAtPoint(dragPoint)).isEqualTo(0);
    MouseEvent drag = new MouseEvent(scrollableTable, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(), InputEvent.BUTTON1_DOWN_MASK,
                                     dragPoint.x, dragPoint.y, 0, false, MouseEvent.NOBUTTON);
    MouseMotionListener[] listeners = scrollableTable.getMouseMotionListeners();
    for (int i = listeners.length - 1; i >= 0; i--) {
      listeners[i].mouseDragged(drag);
    }
    ui.mouse.release();

    assertThat(scrollableTable.getVisibleRect().x).isEqualTo(scrolledX);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5, 4, 3});
  }

  @Test
  public void doubleClickDragWhileEditingKeepsEditorOpen() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    frozenColumnTable.selectCellAt(0, 4);
    Point start = getCellLocation(scrollableTable, 1, 0, panel);
    ui.mouse.doubleClick(start.x, start.y);
    assertThat(scrollableTable.isEditing()).isTrue();

    Point end = getCellLocation(scrollableTable, 2, 1, panel);
    ui.mouse.press(start.x, start.y);
    ui.mouse.dragTo(end.x, end.y);
    ui.mouse.release();

    assertThat(scrollableTable.isEditing()).isTrue();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4});
  }

  @Test
  public void rightClickInsideSelectionFocusesSubTable() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    new FakeUi(panel, myRule.getDisposable());
    FakeKeyboardFocusManager focusManager = new FakeKeyboardFocusManager(myRule.getDisposable());
    JTextField externalField = new JTextField();
    focusManager.setFocusOwner(externalField);

    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);
    focusManager.setFocusOwner(externalField);

    Rectangle cell = scrollableTable.getCellRect(2, 0, true);
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(),
                                                 InputEvent.BUTTON3_DOWN_MASK, cell.x + 1, cell.y + 1, 1, true, MouseEvent.BUTTON3));
    assertThat(focusManager.getFocusOwner()).isSameAs(scrollableTable);
  }

  @Test
  public void middleClickKeepsCrossTableSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectCellAt(1, 1);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 3);
    frozenColumnTable.gotoColumn(5, true);

    // A middle press (which BasicTableUI ignores) in the scrollable table doesn't change the selection:
    Rectangle cell = scrollableTable.getCellRect(2, 0, true);
    long when = System.currentTimeMillis();
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_PRESSED, when, InputEvent.BUTTON2_DOWN_MASK,
                                                 cell.x + 1, cell.y + 1, 1, false, MouseEvent.BUTTON2));
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_RELEASED, when, 0, cell.x + 1, cell.y + 1, 1, false,
                                                 MouseEvent.BUTTON2));

    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4, 5});

    // Neither does a Shift+middle press:
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_PRESSED, when,
                                                 InputEvent.BUTTON2_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK, cell.x + 1, cell.y + 1, 1,
                                                 false, MouseEvent.BUTTON2));
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_RELEASED, when, InputEvent.SHIFT_DOWN_MASK, cell.x + 1,
                                                 cell.y + 1, 1, false, MouseEvent.BUTTON2));
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4, 5});
  }

  @Test
  public void pressesOutsideOfCellsKeepCrossTableSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);

    Rectangle lastCell = scrollableTable.getCellRect(3, scrollableTable.getColumnCount() - 1, true);
    Point rightOfColumns = new Point(lastCell.x + lastCell.width + 10, scrollableTable.getCellRect(1, 0, true).y + 1);
    Point belowRows = new Point(scrollableTable.getCellRect(0, 0, true).x + 1, lastCell.y + lastCell.height + 10);

    // A plain left click, a right click and a Shift-click outside of the cells don't change the selection:
    dispatchClick(scrollableTable, rightOfColumns, 0, MouseEvent.BUTTON1, false);
    dispatchClick(scrollableTable, belowRows, 0, MouseEvent.BUTTON3, true);
    dispatchClick(scrollableTable, belowRows, InputEvent.SHIFT_DOWN_MASK, MouseEvent.BUTTON1, false);

    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(4);
    assertThat(frozenColumnTable.getAnchorColumn()).isEqualTo(3);
  }

  private static void dispatchClick(@NotNull JTable table, @NotNull Point point, int modifiers, int button, boolean popupTrigger) {
    int buttonMask = button == MouseEvent.BUTTON3 ? InputEvent.BUTTON3_DOWN_MASK : InputEvent.BUTTON1_DOWN_MASK;
    long when = System.currentTimeMillis();
    table.dispatchEvent(new MouseEvent(table, MouseEvent.MOUSE_PRESSED, when, modifiers | buttonMask, point.x, point.y, 1, popupTrigger,
                                       button));
    table.dispatchEvent(new MouseEvent(table, MouseEvent.MOUSE_RELEASED, when, modifiers, point.x, point.y, 1, false, button));
  }

  @Test
  public void dragAfterPressIgnoredForInvalidEditorInOtherSubTableKeepsSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());
    // An editor that refuses to stop, like StringTableCellEditor with an invalid value:
    scrollableTable.setDefaultEditor(Object.class, new DefaultCellEditor(new JTextField()) {
      @Override
      public boolean stopCellEditing() {
        return false;
      }
    });
    frozenColumnTable.selectCellAt(0, 4);
    assertThat(scrollableTable.editCellAt(0, 0)).isTrue();

    // A press in the frozen table is ignored, and so is the following drag:
    Point start = getCellLocation(frozenTable, 2, 1, panel);
    Point end = getCellLocation(frozenTable, 3, 2, panel);
    ui.mouse.press(start.x, start.y);
    ui.mouse.dragTo(end.x, end.y);
    ui.mouse.release();

    assertThat(scrollableTable.isEditing()).isTrue();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4});
    scrollableTable.getCellEditor().cancelCellEditing();
  }

  @Test
  public void rebuildingColumnsOfOneSubTableKeepsSelectedColumnInRemainingSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.gotoColumn(4, true);
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(4);

    // Rebuilding only the scrollable columns drops their selection; the lead moves to the remaining frozen column selection:
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();

    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(3);
    assertThat(frozenColumnTable.getAnchorColumn()).isEqualTo(3);

    // With several selected scrollable columns, removing the first one shifts the others, which must not clear the frozen columns:
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.gotoColumn(5, true);
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(3);
  }

  @Test
  public void plainClickStartingSingleClickEditorInSoleSelectedColumnClearsOtherSubTable() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());
    // An editor that starts on a single click, like the check box of the Untranslatable column:
    DefaultCellEditor editor = new DefaultCellEditor(new JTextField());
    editor.setClickCountToStart(1);
    frozenTable.setDefaultEditor(Object.class, editor);

    // Column 3 (the only selected frozen column) and column 4, then a plain click in column 3 that starts editing:
    frozenColumnTable.selectCellAt(0, 3);
    frozenColumnTable.gotoColumn(4, true);
    Point p = getCellLocation(frozenTable, 1, 3, panel);
    ui.mouse.click(p.x, p.y);

    assertThat(frozenTable.isEditing()).isTrue();
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(3);
    frozenTable.getCellEditor().cancelCellEditing();

    // Also when the click stops another (valid) editor in the same sub table first:
    frozenColumnTable.selectCellAt(0, 3);
    frozenColumnTable.gotoColumn(4, true);
    assertThat(frozenTable.editCellAt(0, 1)).isTrue();
    p = getCellLocation(frozenTable, 2, 3, panel);
    ui.mouse.click(p.x, p.y);

    assertThat(frozenTable.isEditing()).isTrue();
    assertThat(frozenTable.getEditingRow()).isEqualTo(2);
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(3);
    frozenTable.getCellEditor().cancelCellEditing();
  }

  @Test
  public void sortAndRowFilterFireSelectedCellChanged() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(frozenColumnTable.getModel());
    frozenColumnTable.setRowSorter(new FrozenColumnTableRowSorter<>(sorter, frozenColumnTable));
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    List<Integer> selectedRows = new ArrayList<>();
    frozenColumnTable.addFrozenColumnTableListener(new FrozenColumnTableListener() {
      @Override
      public void selectedCellChanged() {
        selectedRows.add(frozenColumnTable.getSelectedRow());
      }
    });

    // "north" (model row 2) is at view row 2; sorting by key (east, north, south, west) moves it to view row 1:
    frozenColumnTable.selectCellAt(2, 4);
    selectedRows.clear();
    frozenColumnTable.getFrozenTable().getRowSorter().toggleSortOrder(0);
    assertThat(frozenColumnTable.getSelectedModelRowIndex()).isEqualTo(2);
    assertThat(selectedRows).containsExactly(1);

    // So selecting view row 2 ("south") again is a change too:
    selectedRows.clear();
    frozenColumnTable.selectCellAt(2, 4);
    assertThat(selectedRows).containsExactly(2);
    assertThat(frozenColumnTable.getSelectedModelRowIndex()).isEqualTo(3);

    // A row filter that hides the selected row ("south") leaves no selected cell:
    selectedRows.clear();
    frozenColumnTable.getRowSorter().setRowFilter(new RowFilter<>() {
      @Override
      public boolean include(@NotNull Entry<? extends DefaultTableModel, ? extends Integer> entry) {
        return !"south".equals(entry.getStringValue(0));
      }
    });
    assertThat(frozenColumnTable.hasSelectedCell()).isFalse();
    assertThat(selectedRows).containsExactly(-1);

    // A row filter that hides the lead row while another selected row shifts into the same view row index still fires:
    frozenColumnTable.getRowSorter().setRowFilter(null);
    sorter.setSortKeys(null);
    frozenColumnTable.selectCellAt(2, 4);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(2, 1); // anchor=2 (north), lead=1 (west)
    selectedRows.clear();
    frozenColumnTable.getRowSorter().setRowFilter(new RowFilter<>() {
      @Override
      public boolean include(@NotNull Entry<? extends DefaultTableModel, ? extends Integer> entry) {
        return !"west".equals(entry.getStringValue(0));
      }
    });
    assertThat(frozenColumnTable.getSelectedRow()).isEqualTo(1);
    assertThat(frozenColumnTable.getSelectedModelRowIndex()).isEqualTo(2); // now "north" at view row 1
    assertThat(selectedRows).containsExactly(1);
  }

  @Test
  public void rowFilterKeepsSelectionOfHiddenRowsWhenShownAgain() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(frozenColumnTable.getModel());
    frozenColumnTable.setRowSorter(new FrozenColumnTableRowSorter<>(sorter, frozenColumnTable));
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());

    // Select "west", "north" and "south" (model rows 1..3) across both sub tables:
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 3);
    frozenColumnTable.gotoColumn(4, true);

    // Hide "north", then show all rows again: all 3 rows are selected again.
    RowFilter<DefaultTableModel, Integer> withoutNorth = new RowFilter<>() {
      @Override
      public boolean include(@NotNull Entry<? extends DefaultTableModel, ? extends Integer> entry) {
        return !"north".equals(entry.getStringValue(0));
      }
    };
    frozenColumnTable.getRowSorter().setRowFilter(withoutNorth);
    assertLeadAndSubTablesInSync(frozenColumnTable);
    frozenColumnTable.getRowSorter().setRowFilter(null);

    assertThat(sortedModelRows(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertLeadAndSubTablesInSync(frozenColumnTable);
  }

  @Test
  public void macCtrlLeftPressFiresPopupOnceAndKeepsSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    @SuppressWarnings("unchecked")
    SubTable<DefaultTableModel> scrollableTable = (SubTable<DefaultTableModel>)frozenColumnTable.getScrollableTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    List<FrozenColumnTableEvent> popupEvents = new ArrayList<>();
    frozenColumnTable.addFrozenColumnTableListener(new FrozenColumnTableListener() {
      @Override
      public void cellPopupTriggered(@NotNull FrozenColumnTableEvent event) {
        popupEvents.add(event);
      }
    });
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);

    // A macOS Ctrl+left press inside the selection, which isn't (yet) a popup trigger, fires the popup on press and keeps the selection:
    Rectangle cell = scrollableTable.getCellRect(2, 0, true);
    MouseEvent press = new MouseEvent(scrollableTable, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(),
                                      InputEvent.CTRL_DOWN_MASK | InputEvent.BUTTON1_DOWN_MASK, cell.x + 1, cell.y + 1, 1, false,
                                      MouseEvent.BUTTON1);
    frozenColumnTable.onSubTableMousePressed(scrollableTable, press, /* isMac= */ true);
    assertThat(popupEvents).hasSize(1);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});

    // The release, which isn't a popup trigger, doesn't fire it again:
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(),
                                                 InputEvent.CTRL_DOWN_MASK, cell.x + 1, cell.y + 1, 1, false, MouseEvent.BUTTON1));
    assertThat(popupEvents).hasSize(1);
  }

  @Test
  public void pressIgnoredForInvalidEditorFiresNoPopupOnReleaseAndConsumesDrag() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    List<FrozenColumnTableEvent> popupEvents = new ArrayList<>();
    frozenColumnTable.addFrozenColumnTableListener(new FrozenColumnTableListener() {
      @Override
      public void cellPopupTriggered(@NotNull FrozenColumnTableEvent event) {
        popupEvents.add(event);
      }
    });
    // An editor that refuses to stop, like StringTableCellEditor with an invalid value:
    scrollableTable.setDefaultEditor(Object.class, new DefaultCellEditor(new JTextField()) {
      @Override
      public boolean stopCellEditing() {
        return false;
      }
    });
    frozenColumnTable.selectCellAt(0, 4);
    assertThat(scrollableTable.editCellAt(0, 0)).isTrue();
    Rectangle cell = frozenTable.getCellRect(2, 1, true);
    long when = System.currentTimeMillis();

    // A Windows right-click (popup trigger on release only) in the frozen table opens no popup while the editor stays open:
    frozenTable.dispatchEvent(new MouseEvent(frozenTable, MouseEvent.MOUSE_PRESSED, when, InputEvent.BUTTON3_DOWN_MASK, cell.x + 1,
                                             cell.y + 1, 1, false, MouseEvent.BUTTON3));
    frozenTable.dispatchEvent(new MouseEvent(frozenTable, MouseEvent.MOUSE_RELEASED, when, 0, cell.x + 1, cell.y + 1, 1, true,
                                             MouseEvent.BUTTON3));
    assertThat(popupEvents).isEmpty();

    // The drag of an ignored left press is consumed, so that BasicTableUI doesn't change the selection either:
    frozenTable.dispatchEvent(new MouseEvent(frozenTable, MouseEvent.MOUSE_PRESSED, when, InputEvent.BUTTON1_DOWN_MASK, cell.x + 1,
                                             cell.y + 1, 1, false, MouseEvent.BUTTON1));
    Rectangle target = frozenTable.getCellRect(3, 2, true);
    MouseEvent drag = new MouseEvent(frozenTable, MouseEvent.MOUSE_DRAGGED, when, InputEvent.BUTTON1_DOWN_MASK, target.x + 1,
                                     target.y + 1, 0, false, MouseEvent.NOBUTTON);
    frozenTable.dispatchEvent(drag);
    assertThat(drag.isConsumed()).isTrue();
    frozenTable.dispatchEvent(new MouseEvent(frozenTable, MouseEvent.MOUSE_RELEASED, when, 0, target.x + 1, target.y + 1, 1, false,
                                             MouseEvent.BUTTON1));

    assertThat(scrollableTable.isEditing()).isTrue();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4});
    scrollableTable.getCellEditor().cancelCellEditing();
  }

  @Test
  public void leftDragOfPopupPressIsConsumedAndKeepsSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);

    // A popup press inside the selection, then a left-button drag (like a small move during a macOS Ctrl+left click):
    Rectangle cell = scrollableTable.getCellRect(2, 0, true);
    long when = System.currentTimeMillis();
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_PRESSED, when, InputEvent.BUTTON3_DOWN_MASK, cell.x + 1,
                                                 cell.y + 1, 1, true, MouseEvent.BUTTON3));
    Rectangle target = scrollableTable.getCellRect(3, 1, true);
    MouseEvent drag = new MouseEvent(scrollableTable, MouseEvent.MOUSE_DRAGGED, when, InputEvent.BUTTON1_DOWN_MASK, target.x + 1,
                                     target.y + 1, 0, false, MouseEvent.NOBUTTON);
    scrollableTable.dispatchEvent(drag);

    assertThat(drag.isConsumed()).isTrue();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_RELEASED, when, 0, target.x + 1, target.y + 1, 1, false,
                                                 MouseEvent.BUTTON1));
  }

  @Test
  public void invalidEditKeepsEditorOpenAndIgnoresPress() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());
    // An editor that refuses to stop, like StringTableCellEditor with an invalid value:
    scrollableTable.setDefaultEditor(Object.class, new DefaultCellEditor(new JTextField()) {
      @Override
      public boolean stopCellEditing() {
        return false;
      }
    });

    frozenColumnTable.selectCellAt(0, 4);
    assertThat(scrollableTable.editCellAt(0, 0)).isTrue();

    // Neither a Shift-click nor a plain click into the other sub table changes the selection or closes the editor:
    Point p = getCellLocation(scrollableTable, 2, 1, panel);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.mouse.click(p.x, p.y);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    p = getCellLocation(frozenTable, 1, 1, panel);
    ui.mouse.click(p.x, p.y);
    assertThat(scrollableTable.isEditing()).isTrue();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4});

    // Neither does a plain click in the same sub table, which BasicTableUI ignores since the (still open) editor refuses to stop:
    frozenColumnTable.selectCellAt(0, 3);
    frozenColumnTable.gotoColumn(4, true);
    assertThat(scrollableTable.isEditing()).isTrue();
    p = getCellLocation(scrollableTable, 2, 0, panel);
    ui.mouse.click(p.x, p.y);
    assertThat(scrollableTable.isEditing()).isTrue();
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});
  }

  @Test
  public void macCtrlLeftClickIsPopupClick() {
    JTable table = new JTable();
    MouseEvent ctrlLeft = new MouseEvent(table, MouseEvent.MOUSE_PRESSED, 0, InputEvent.CTRL_DOWN_MASK | InputEvent.BUTTON1_DOWN_MASK,
                                         1, 1, 1, false, MouseEvent.BUTTON1);
    assertThat(FrozenColumnTable.isPopupClick(ctrlLeft, /* isMac= */ true)).isTrue();
    assertThat(FrozenColumnTable.isPopupClick(ctrlLeft, /* isMac= */ false)).isFalse();
  }

  @Test
  public void dragDuringPopupPressKeepsSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);

    // A left press that is a popup trigger (as JBTable makes a macOS Ctrl+left press) inside the selection, a small drag whose events
    // aren't popup triggers, and the release:
    Rectangle start = scrollableTable.getCellRect(1, 0, true);
    Rectangle end = scrollableTable.getCellRect(2, 0, true);
    long when = System.currentTimeMillis();
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_PRESSED, when, InputEvent.BUTTON1_DOWN_MASK,
                                                 start.x + 1, start.y + 1, 1, true, MouseEvent.BUTTON1));
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_DRAGGED, when, InputEvent.BUTTON1_DOWN_MASK,
                                                 end.x + 1, end.y + 1, 0, false, MouseEvent.NOBUTTON));
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_RELEASED, when, 0, end.x + 1, end.y + 1, 1, false,
                                                 MouseEvent.BUTTON1));

    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});
  }

  @Test
  public void speedSearchIsEnabledInSubTableWithoutColumns() throws Exception {
    // All columns are frozen, so the scrollable table has no columns (as without locales):
    Object[][] data = new Object[][]{new Object[]{"east", "est"}, new Object[]{"west", "ouest"}};
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(new DefaultTableModel(data, new Object[]{"A", "B"}), 2);
    frozenColumnTable.getFrozenTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    assertThat(scrollableTable.getColumnCount()).isEqualTo(0);

    SpeedSearchBase<?> speedSearch = (SpeedSearchBase<?>)SpeedSearchSupply.getSupply(scrollableTable, true);
    Method isSpeedSearchEnabled = SpeedSearchBase.class.getDeclaredMethod("isSpeedSearchEnabled");
    isSpeedSearchEnabled.setAccessible(true);
    assertThat(isSpeedSearchEnabled.invoke(speedSearch)).isEqualTo(true);
  }

  @Test
  public void popupTriggerOutsideScrollableColumnsHasNoColumn() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    List<FrozenColumnTableEvent> popupEvents = new ArrayList<>();
    frozenColumnTable.addFrozenColumnTableListener(new FrozenColumnTableListener() {
      @Override
      public void cellPopupTriggered(@NotNull FrozenColumnTableEvent event) {
        popupEvents.add(event);
      }
    });

    // A popup trigger to the right of the last scrollable column must not map to the last frozen column:
    Rectangle lastCell = scrollableTable.getCellRect(1, scrollableTable.getColumnCount() - 1, true);
    int x = lastCell.x + lastCell.width + 10;
    int y = lastCell.y + lastCell.height / 2;
    assertThat(scrollableTable.columnAtPoint(new Point(x, y))).isEqualTo(-1);
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(),
                                                 InputEvent.BUTTON3_DOWN_MASK, x, y, 1, true, MouseEvent.BUTTON3));

    assertThat(popupEvents).hasSize(1);
    assertThat(popupEvents.get(0).getViewColumnIndex()).isEqualTo(-1);
  }

  @Test
  public void rightClickKeepsSelectionWhenInsideIt() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    // Select rows 1..3 and columns 1..5.
    Point p = getCellLocation(frozenTable, 1, 1, panel);
    ui.mouse.click(p.x, p.y);
    p = getCellLocation(scrollableTable, 3, 1, panel);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.mouse.click(p.x, p.y);
    ui.keyboard.release(KeyEvent.VK_SHIFT);

    // A right-click inside the selection keeps it, in both sub tables.
    p = getCellLocation(scrollableTable, 2, 0, panel);
    ui.mouse.click(p.x, p.y, FakeMouse.Button.RIGHT);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4, 5});
    p = getCellLocation(frozenTable, 3, 2, panel);
    ui.mouse.click(p.x, p.y, FakeMouse.Button.RIGHT);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3, 4, 5});

    // A right-click outside the selection selects the clicked cell.
    p = getCellLocation(frozenTable, 0, 0, panel);
    ui.mouse.click(p.x, p.y, FakeMouse.Button.RIGHT);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{0});
  }

  @Test
  public void rightClickDifferentRowInSelectedColumnOfSingleRowSelectsClickedCell() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    // Select a single row (row 0) across multiple columns (columns 3..5):
    frozenColumnTable.selectCellAt(0, 3);
    frozenColumnTable.gotoColumn(5, true);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4, 5});

    // Right-click a different row (row 2) in an already-selected column (column 4): must select only (2, 4).
    Point p = getCellLocation(scrollableTable, 2, 0, panel);
    ui.mouse.click(p.x, p.y, FakeMouse.Button.RIGHT);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4});
  }

  @Test
  public void rightClickInsideSelectionKeepsLeadCell() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());
    List<FrozenColumnTableEvent> popupEvents = new ArrayList<>();
    frozenColumnTable.addFrozenColumnTableListener(new FrozenColumnTableListener() {
      @Override
      public void cellPopupTriggered(@NotNull FrozenColumnTableEvent event) {
        popupEvents.add(event);
      }
    });

    // Select rows 1..3 and columns 1..5, with the lead cell at row 3 and column 5.
    Point p = getCellLocation(frozenTable, 1, 1, panel);
    ui.mouse.click(p.x, p.y);
    p = getCellLocation(scrollableTable, 3, 1, panel);
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.mouse.click(p.x, p.y);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(frozenColumnTable.getSelectedRow()).isEqualTo(3);
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(5);

    // A right-click inside the selection keeps the lead cell, and the popup event has the clicked cell.
    p = getCellLocation(frozenTable, 2, 2, panel);
    ui.mouse.click(p.x, p.y, FakeMouse.Button.RIGHT);
    assertThat(frozenColumnTable.getSelectedRow()).isEqualTo(3);
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(5);
    assertThat(frozenColumnTable.getSelectedModelRowIndex()).isEqualTo(3);
    assertThat(frozenColumnTable.getSelectedModelColumnIndex()).isEqualTo(5);
    assertThat(popupEvents).isNotEmpty();
    assertThat(popupEvents.get(popupEvents.size() - 1).getViewRowIndex()).isEqualTo(2);
    assertThat(popupEvents.get(popupEvents.size() - 1).getViewColumnIndex()).isEqualTo(2);
  }

  @Test
  public void rightClickOutsideSelectionUpdatesSelectionBeforePopup() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());
    List<int[]> rowsAtPopup = new ArrayList<>();
    List<int[]> columnsAtPopup = new ArrayList<>();
    frozenColumnTable.addFrozenColumnTableListener(new FrozenColumnTableListener() {
      @Override
      public void cellPopupTriggered(@NotNull FrozenColumnTableEvent event) {
        rowsAtPopup.add(getRowSelection(frozenColumnTable));
        columnsAtPopup.add(getColumnSelection(frozenColumnTable));
      }
    });

    // Select rows 1..2 and columns 3..4.
    frozenColumnTable.selectCellAt(1, 3);
    frozenTable.getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);

    // Right-click outside the selection: the selection must already be updated when cellPopupTriggered runs.
    Point p = getCellLocation(scrollableTable, 0, 1, panel);
    ui.mouse.click(p.x, p.y, FakeMouse.Button.RIGHT);
    assertThat(rowsAtPopup).isNotEmpty();
    assertThat(rowsAtPopup.get(0)).isEqualTo(new int[]{0});
    assertThat(columnsAtPopup.get(0)).isEqualTo(new int[]{5});
  }

  @Test
  public void rightDragInsideSelectionKeepsSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component panel = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(panel, myRule.getDisposable());

    frozenColumnTable.selectCellAt(1, 3);
    frozenTable.getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);

    Point start = getCellLocation(scrollableTable, 1, 0, panel);
    Point end = getCellLocation(scrollableTable, 2, 0, panel);
    ui.mouse.press(start.x, start.y, FakeMouse.Button.RIGHT);
    ui.mouse.dragTo(end.x, end.y);
    ui.mouse.release();

    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});
  }

  @Test
  public void selectedModelColumnsAndCellsSpanningBothSubTables() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());

    // Rows 1..2 and columns 3..5, where column 3 is in the frozen table and columns 4 and 5 are in the scrollable table.
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(5, true);

    assertThat(frozenColumnTable.getSelectedModelColumns()).isEqualTo(new int[]{3, 4, 5});
    assertThat(frozenColumnTable.getSelectedModelCells()).containsExactly(
      new FrozenColumnTable.ModelCell(1, 3),
      new FrozenColumnTable.ModelCell(1, 4),
      new FrozenColumnTable.ModelCell(1, 5),
      new FrozenColumnTable.ModelCell(2, 3),
      new FrozenColumnTable.ModelCell(2, 4),
      new FrozenColumnTable.ModelCell(2, 5)).inOrder();

    // Extending the selection backwards still returns the columns in view order:
    frozenColumnTable.gotoColumn(1, true);
    assertThat(frozenColumnTable.getSelectedModelColumns()).isEqualTo(new int[]{1, 2, 3});
  }

  @Test
  public void selectedModelColumnsAndCellsOfSortedTable() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.setRowSorter(
      new FrozenColumnTableRowSorter<>(new TableRowSorter<>(frozenColumnTable.getModel()), frozenColumnTable));
    // Sort by key: east, north, south, west.
    frozenColumnTable.getFrozenTable().getRowSorter().toggleSortOrder(0);

    // View rows 1..2 (north, south) are model rows 2 and 3:
    frozenColumnTable.selectCellAt(1, 4);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    assertThat(frozenColumnTable.getSelectedModelCells()).containsExactly(
      new FrozenColumnTable.ModelCell(2, 4),
      new FrozenColumnTable.ModelCell(3, 4)).inOrder();
  }

  @Test
  public void selectedModelColumnsAndCellsOfSingleCell() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());

    frozenColumnTable.selectCellAt(2, 4);
    assertThat(frozenColumnTable.getSelectedModelColumns()).isEqualTo(new int[]{4});
    assertThat(frozenColumnTable.getSelectedModelCells()).containsExactly(new FrozenColumnTable.ModelCell(2, 4));

    frozenColumnTable.selectCellAt(0, 0);
    assertThat(frozenColumnTable.getSelectedModelColumns()).isEqualTo(new int[]{0});
    assertThat(frozenColumnTable.getSelectedModelCells()).containsExactly(new FrozenColumnTable.ModelCell(0, 0));
  }

  @Test
  public void selectedModelColumnsAndCellsWithoutSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    assertThat(frozenColumnTable.getSelectedModelColumns()).isEmpty();
    assertThat(frozenColumnTable.getSelectedModelCells()).isEmpty();

    frozenColumnTable.selectCellAt(1, 4);
    frozenColumnTable.clearSelection();
    assertThat(frozenColumnTable.getSelectedModelColumns()).isEmpty();
    assertThat(frozenColumnTable.getSelectedModelCells()).isEmpty();
  }

  @Test
  public void speedSearchClearsSelectionInOtherSubTable() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();

    // Select across both sub-tables (rows 0..1, columns 3..4), then speed-search in the frozen table:
    frozenColumnTable.selectCellAt(0, 3);
    frozenTable.getSelectionModel().setSelectionInterval(0, 1);
    frozenColumnTable.gotoColumn(4, true);
    assertThat(frozenColumnTable.getSelectedModelColumns()).isEqualTo(new int[]{3, 4});

    SpeedSearchSupply.getSupply(frozenTable, true).findAndSelectElement("south");
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(scrollableTable.getSelectedColumns()).isEmpty();

    // Select across both sub-tables again, then speed-search in the scrollable table:
    frozenColumnTable.selectCellAt(0, 3);
    frozenTable.getSelectionModel().setSelectionInterval(0, 1);
    frozenColumnTable.gotoColumn(4, true);
    assertThat(frozenColumnTable.getSelectedModelColumns()).isEqualTo(new int[]{3, 4});

    SpeedSearchSupply.getSupply(scrollableTable, true).findAndSelectElement("syd");
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});
    assertThat(frozenTable.getSelectedColumns()).isEmpty();
  }

  @Test
  public void speedSearchSearchesBothSubTables() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();

    // Start in the frozen table and search for a value in the scrollable table ("syd" at row 3, col 5):
    frozenColumnTable.selectCellAt(0, 0);
    SpeedSearchSupply.getSupply(frozenTable, true).findAndSelectElement("syd");
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});
    assertThat(frozenTable.getSelectedColumns()).isEmpty();

    // Now start in the scrollable table and search for a value in the frozen table ("west" at row 1, col 0):
    SpeedSearchSupply.getSupply(scrollableTable, true).findAndSelectElement("west");
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{0});
    assertThat(scrollableTable.getSelectedColumns()).isEmpty();
  }

  @Test
  public void dragAcrossSubTablesFromUnfocusedSubTableKeepsSelectionOnRelease() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component scrollPane = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(scrollPane, myRule.getDisposable());
    ui.layout();
    FakeKeyboardFocusManager focusManager = new FakeKeyboardFocusManager(myRule.getDisposable());

    // Start with selection & focus in the frozen table, then drag from scrollable (row 0, col 0) into frozen (row 1, col 3):
    focusManager.setFocusOwner(frozenTable);
    frozenColumnTable.selectCellAt(0, 0);
    Point start = getCellLocation(scrollableTable, 0, 0, scrollPane);
    Point end = getCellLocation(frozenTable, 1, 3, scrollPane);
    ui.mouse.press(start.x, start.y);
    ui.mouse.dragTo(end.x, end.y);
    ui.mouse.release();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{0, 1});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4, 3});

    // Now start with selection & focus in the scrollable table, then drag from frozen (row 1, col 3) into scrollable (row 2, col 0):
    focusManager.setFocusOwner(scrollableTable);
    frozenColumnTable.selectCellAt(0, 5);
    Point start2 = getCellLocation(frozenTable, 1, 3, scrollPane);
    Point end2 = getCellLocation(scrollableTable, 2, 0, scrollPane);
    ui.mouse.press(start2.x, start2.y);
    ui.mouse.dragTo(end2.x, end2.y);
    ui.mouse.release();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 4});
  }

  @Test
  public void dragPastTableEdgesClampsSelection() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    Component scrollPane = frozenColumnTable.getScrollPane();
    FakeUi ui = new FakeUi(scrollPane, myRule.getDisposable());
    ui.layout();

    Point start = getCellLocation(scrollableTable, 1, 0, scrollPane);
    ui.mouse.press(start.x, start.y);
    // Swing delivers MOUSE_DRAGGED to the press target even after the pointer leaves its bounds.
    // Drag past the right and bottom edges: should clamp to the last row and last column, not jump to column 0.
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(),
                                                 InputEvent.BUTTON1_DOWN_MASK, scrollableTable.getWidth() + 100,
                                                 scrollableTable.getHeight() + 100, 0, false));
    ui.mouse.release();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 2, 3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4, 5});

    // Drag past the left and top edges: should clamp to row 0 and column 0.
    ui.mouse.press(start.x, start.y);
    scrollableTable.dispatchEvent(new MouseEvent(scrollableTable, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(),
                                                 InputEvent.BUTTON1_DOWN_MASK, -frozenColumnTable.getFrozenTable().getWidth() - 100,
                                                 -100, 0, false));
    ui.mouse.release();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{4, 3, 2, 1, 0});
  }

  @Test
  public void selectAllAndGotoColumnWithNoScrollableColumns() {
    Object[][] data = new Object[][] {
      new Object[]{"east", "app/src/main/res", false, "east"},
      new Object[]{"west", "app/src/main/res", false, "west"}
    };
    Object[] columns = new Object[]{"Key", "Resource Folder", "Untranslatable", "Default Value"};
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(new DefaultTableModel(data, columns), 4);
    frozenColumnTable.getFrozenTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());

    frozenColumnTable.selectCellAt(0, 3);
    frozenColumnTable.gotoColumn(4, false);
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(3);

    frozenColumnTable.selectAll();
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{1, 0});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{3, 2, 1, 0});
    assertThat(frozenColumnTable.getScrollableTable().getSelectedColumns()).isEmpty();
  }

  @Test
  public void directSubTableColumnSelectionClearsOtherSubTable() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    JTable scrollableTable = frozenColumnTable.getScrollableTable();

    // Select across both sub-tables (rows 0..1, columns 3..4):
    frozenColumnTable.selectCellAt(0, 3);
    frozenTable.getSelectionModel().setSelectionInterval(0, 1);
    frozenColumnTable.gotoColumn(4, true);
    assertThat(frozenColumnTable.getSelectedModelColumns()).isEqualTo(new int[]{3, 4});

    // Direct column selection on the frozen table clears the scrollable table and updates lead/anchor:
    frozenTable.changeSelection(2, 1, false, false);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{2});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{1});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(1);
    assertThat(frozenColumnTable.getAnchorColumn()).isEqualTo(1);
    assertThat(scrollableTable.getSelectedColumns()).isEmpty();

    // Select across both sub-tables again, then select directly on the scrollable table:
    frozenColumnTable.selectCellAt(0, 3);
    frozenTable.getSelectionModel().setSelectionInterval(0, 1);
    frozenColumnTable.gotoColumn(4, true);

    scrollableTable.changeSelection(3, 1, false, false);
    assertThat(getRowSelection(frozenColumnTable)).isEqualTo(new int[]{3});
    assertThat(getColumnSelection(frozenColumnTable)).isEqualTo(new int[]{5});
    assertThat(frozenColumnTable.getSelectedColumn()).isEqualTo(5);
    assertThat(frozenColumnTable.getAnchorColumn()).isEqualTo(5);
    assertThat(frozenTable.getSelectedColumns()).isEmpty();
  }

  @Test
  public void toggleSortOrderKeepsSelectedModelRows() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(frozenColumnTable.getModel());
    frozenColumnTable.setRowSorter(new FrozenColumnTableRowSorter<>(sorter, frozenColumnTable));
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());

    // Select "west" and "north" (model rows 1 and 2) across both sub tables:
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);

    // Sorting by French (est, nord, ouest, sud), where the 2 rows stay adjacent, keeps the same model rows:
    frozenColumnTable.getScrollableTable().getRowSorter().toggleSortOrder(0);
    assertThat(sortedModelRows(frozenColumnTable)).isEqualTo(new int[]{1, 2});
    assertLeadAndSubTablesInSync(frozenColumnTable);

    // Sorting by key (east, north, south, west) keeps a single selected model row too. View row 1 ("nord") is model row 2 (north), so this
    // would fail if the view index were kept instead:
    frozenColumnTable.selectCellAt(1, 4);
    int modelRow = frozenColumnTable.getSelectedModelRowIndex();
    assertThat(modelRow).isEqualTo(2);
    frozenColumnTable.getFrozenTable().getRowSorter().toggleSortOrder(0);
    assertThat(sortedModelRows(frozenColumnTable)).isEqualTo(new int[]{modelRow});
    assertLeadAndSubTablesInSync(frozenColumnTable);
  }

  private static int[] sortedModelRows(@NotNull FrozenColumnTable<?> table) {
    int[] rows = table.getSelectedModelRows().clone();
    Arrays.sort(rows);
    return rows;
  }

  @Test
  public void toggleSortOrderKeepsRowSelectionInSync() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    DefaultTableModel model = frozenColumnTable.getModel();
    TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(model);
    frozenColumnTable.setRowSorter(new FrozenColumnTableRowSorter<>(sorter, frozenColumnTable));
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());

    // Select rows 1..2 (west, north) across both sub-tables, then toggle sort order on frozen and scrollable columns:
    frozenColumnTable.selectCellAt(1, 3);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);

    frozenColumnTable.getFrozenTable().getRowSorter().toggleSortOrder(0);
    assertLeadAndSubTablesInSync(frozenColumnTable);

    frozenColumnTable.getScrollableTable().getRowSorter().toggleSortOrder(0);
    assertLeadAndSubTablesInSync(frozenColumnTable);

    // Also test with lead == first (anchor=2, lead=1):
    frozenColumnTable.selectCellAt(2, 0);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(2, 1);
    frozenColumnTable.getScrollableTable().getRowSorter().toggleSortOrder(1);
    assertLeadAndSubTablesInSync(frozenColumnTable);
  }

  private static void assertLeadAndSubTablesInSync(@NotNull FrozenColumnTable<?> table) {
    assertThat(table.getSelectedModelRows()).isNotEmpty();
    assertThat(table.getFrozenTable().getSelectedRows()).isEqualTo(table.getScrollableTable().getSelectedRows());
    ListSelectionModel fsm = table.getFrozenTable().getSelectionModel();
    int min = fsm.getMinSelectionIndex();
    int max = fsm.getMaxSelectionIndex();
    int lead = fsm.getLeadSelectionIndex();
    int anchor = fsm.getAnchorSelectionIndex();
    assertThat(lead).isAtLeast(min);
    assertThat(lead).isAtMost(max);
    assertThat(table.getSelectedRow()).isEqualTo(lead);
    assertThat(anchor).isEqualTo(table.getScrollableTable().getSelectionModel().getAnchorSelectionIndex());
    if (table.getRowCount() == table.getModel().getRowCount()) {
      assertThat((anchor == min && lead == max) || (anchor == max && lead == min)).isTrue();
    }
  }

  @Test
  public void selectedCellsAsTextSpanningBothSubTables() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    assertThat(frozenColumnTable.isCopyPossible()).isFalse();

    // Rows 1..2 and columns 2..4, with the lead cell at the top left:
    frozenColumnTable.selectCellAt(2, 4);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(2, 1);
    frozenColumnTable.gotoColumn(2, true);

    assertThat(frozenColumnTable.isCopyPossible()).isTrue();
    assertThat(frozenColumnTable.getSelectedCellsAsText()).isEqualTo("false\twest\touest\nfalse\tnorth\tnord");
  }

  @Test
  public void selectedCellsAsTextOfSingleCellHasNoNewline() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectCellAt(1, 4);
    assertThat(frozenColumnTable.getSelectedCellsAsText()).isEqualTo("ouest");
  }

  @Test
  public void selectedCellsAsTextCopiesNullAsEmpty() {
    DefaultTableModel model = new DefaultTableModel(new Object[][]{new Object[]{null, "b"}}, new Object[]{"A", "B"});
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(model, 1);
    frozenColumnTable.getFrozenTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectAll();
    assertThat(frozenColumnTable.getSelectedCellsAsText()).isEqualTo("\tb");
  }

  @Test
  public void selectedCellsAsTextFollowsViewOrderOfSortedTable() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.setRowSorter(
      new FrozenColumnTableRowSorter<>(new TableRowSorter<>(frozenColumnTable.getModel()), frozenColumnTable));
    // Sort by key, descending: west, south, north, east.
    frozenColumnTable.getFrozenTable().getRowSorter().toggleSortOrder(0);
    frozenColumnTable.getFrozenTable().getRowSorter().toggleSortOrder(0);

    // View rows 1..2 (south, north) are model rows 3 and 2, so view order differs from model order:
    frozenColumnTable.selectCellAt(1, 0);
    frozenColumnTable.getFrozenTable().getSelectionModel().setSelectionInterval(1, 2);
    frozenColumnTable.gotoColumn(4, true);
    assertThat(frozenColumnTable.getSelectedCellsAsText())
      .isEqualTo("south\tapp/src/main/res\tfalse\tsouth\tsud\nnorth\tapp/src/main/res\tfalse\tnorth\tnord");
  }

  @Test
  public void selectedCellsAsTextQuotesCarriageReturn() {
    // A value with a lone carriage return is quoted, so it stays in one cell after paste converts line separators:
    String text = copyAll(new Object[][]{new Object[]{"a\rb", "c"}, new Object[]{"d", "e"}});
    assertThat(text).isEqualTo("\"a\rb\"\tc\nd\te");
    assertThat(GridPasteUtils.splitIntoGrid(StringUtil.convertLineSeparators(text)))
      .containsExactly(List.of("a\nb", "c"), List.of("d", "e")).inOrder();
  }

  @Test
  public void selectedCellsAsTextKeepsRowsEndingWithEmptyCells() {
    // (a) A single empty cell:
    assertThat(copyAll(new Object[][]{new Object[]{""}})).isEqualTo("\n");
    assertThat(GridPasteUtils.splitIntoGrid("\n")).containsExactly(List.of("")).inOrder();

    // (b) A single column of empty cells keeps its number of rows:
    String text = copyAll(new Object[][]{new Object[]{""}, new Object[]{""}, new Object[]{""}});
    assertThat(GridPasteUtils.splitIntoGrid(text)).containsExactly(List.of(""), List.of(""), List.of("")).inOrder();

    // (c) A middle row ending with an empty cell:
    text = copyAll(new Object[][]{new Object[]{"a", ""}, new Object[]{"b", "c"}});
    assertThat(text).isEqualTo("a\t\nb\tc");
    assertThat(GridPasteUtils.splitIntoGrid(text)).containsExactly(List.of("a", ""), List.of("b", "c")).inOrder();
  }

  /** Returns the text copied from a table of {@code data}, with all cells selected. */
  private @NotNull String copyAll(@NotNull Object[][] data) {
    Object[] columns = new Object[data[0].length];
    Arrays.fill(columns, "C");
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(new DefaultTableModel(data, columns), 1);
    frozenColumnTable.getFrozenTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectAll();
    return frozenColumnTable.getSelectedCellsAsText();
  }

  @Test
  public void copyIsNotPossibleWithoutSelectedColumns() {
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = createDirectionsTable();
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectCellAt(1, 4);
    assertThat(frozenColumnTable.isCopyPossible()).isTrue();

    // Rows are selected, but no columns:
    frozenColumnTable.getFrozenTable().getColumnModel().getSelectionModel().clearSelection();
    frozenColumnTable.getScrollableTable().getColumnModel().getSelectionModel().clearSelection();
    assertThat(frozenColumnTable.isCopyPossible()).isFalse();
  }

  @Test
  public void selectedCellsAsTextIsReadBackByPaste() {
    Object[][] data = new Object[][] {
      new Object[]{"tab\there", "line 1\nline 2", ""},
      new Object[]{"\"quoted\"", "say \"hi\"", "plain"},
      new Object[]{"", "", ""}
    };
    DefaultTableModel model = new DefaultTableModel(data, new Object[]{"A", "B", "C"});
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(model, 1);
    frozenColumnTable.getFrozenTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollPane().setSize(2000, 2000);
    new FakeUi(frozenColumnTable.getScrollPane(), myRule.getDisposable());
    frozenColumnTable.selectAll();

    String text = frozenColumnTable.getSelectedCellsAsText();
    assertThat(text).isEqualTo("\"tab\there\"\t\"line 1\nline 2\"\t\n\"\"\"quoted\"\"\"\tsay \"hi\"\tplain\n\t\t\n");
    assertThat(GridPasteUtils.splitIntoGrid(text)).containsExactly(
      List.of("tab\there", "line 1\nline 2", ""),
      List.of("\"quoted\"", "say \"hi\"", "plain"),
      List.of("", "", "")).inOrder();
  }

  private static FrozenColumnTable<DefaultTableModel> createDirectionsTable() {
    Object[][] data = new Object[][] {
      new Object[]{"east", "app/src/main/res", false, "east", "est", "øst"},
      new Object[]{"west", "app/src/main/res", false, "west", "ouest", "vest"},
      new Object[]{"north", "app/src/main/res", false, "north", "nord", "nord"},
      new Object[]{"south", "app/src/main/res", false, "south", "sud", "syd"}
    };
    Object[] columns = new Object[]{"Key", "Resource Folder", "Untranslatable", "Default Value", "French (fr)", "Danish (da)"};
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(new DefaultTableModel(data, columns), 4);
    frozenColumnTable.getFrozenTable().setUI(new HeadlessTableUI());
    frozenColumnTable.getScrollableTable().setUI(new HeadlessTableUI());
    frozenColumnTable.getFrozenTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollPane().setSize(2000, 2000);
    return frozenColumnTable;
  }

  @Test
  public void testScrollWithMovement() {
    Object[][] data = new Object[][] {
      new Object[]{"east", "app/src/main/res", false, "east", "est", "øst"},
      new Object[]{"west", "app/src/main/res", false, "west", "ouest", "vest"},
      new Object[]{"north", "app/src/main/res", false, "north", "nord", "nord"},
      new Object[]{"south", "app/src/main/res", false, "south", "sud", "syd"}
    };
    Object[] columns = new Object[]{"Key", "Resource Folder", "Untranslatable", "Default Value", "French (fr)", "Danish (da)"};
    DefaultTableModel model = new DefaultTableModel(data, columns);
    FrozenColumnTable<DefaultTableModel> frozenColumnTable = new FrozenColumnTable<>(model, 4);
    frozenColumnTable.getFrozenTable().createDefaultColumnsFromModel();
    frozenColumnTable.getScrollableTable().createDefaultColumnsFromModel();
    JTable frozenTable = frozenColumnTable.getFrozenTable();
    frozenTable.setUI(new HeadlessTableUI());
    JTable scrollableTable = frozenColumnTable.getScrollableTable();
    scrollableTable.setUI(new HeadlessTableUI());
    Rectangle cell = frozenTable.getCellRect(0, 0, true);
    Component scrollPane = frozenColumnTable.getScrollPane();
    scrollPane.setSize(new Dimension(300, 3 * cell.height));
    FakeUi ui = new FakeUi(scrollPane, myRule.getDisposable());
    scrollPane.doLayout();
    FakeKeyboardFocusManager focusManager = new FakeKeyboardFocusManager(myRule.getDisposable());
    focusManager.setFocusOwner(frozenColumnTable.getFrozenTable());

    // Hack to avoid blitting while scrolling:
    frozenTable.setOpaque(false);
    scrollableTable.setOpaque(false);

    moveTo(frozenColumnTable, 0, 1);
    assertThat(frozenTable.getSelectedRow()).isEqualTo(0);

    // Move down: no scrolling is expected since the scroll pane should hold 2 rows:
    ui.keyboard.pressAndRelease(KeyEvent.VK_DOWN);
    assertThat(frozenTable.getSelectedRow()).isEqualTo(1);
    assertThat(getScrollPositionY(frozenTable)).isLessThan(cell.height);
    assertThat(getScrollPositionY(scrollableTable)).isEqualTo(getScrollPositionY(frozenTable));

    // Move down: scrolling is expected:
    ui.keyboard.pressAndRelease(KeyEvent.VK_DOWN);
    assertThat(frozenTable.getSelectedRow()).isEqualTo(2);
    assertThat(getScrollPositionY(frozenTable)).isAtLeast(cell.height);
    assertThat(getScrollPositionY(scrollableTable)).isEqualTo(getScrollPositionY(frozenTable));

    // Move down: scrolling is expected:
    ui.keyboard.pressAndRelease(KeyEvent.VK_DOWN);
    assertThat(frozenTable.getSelectedRow()).isEqualTo(3);
    assertThat(getScrollPositionY(frozenTable)).isAtLeast(2 * cell.height);
    assertThat(getScrollPositionY(scrollableTable)).isEqualTo(getScrollPositionY(frozenTable));
  }

  private static void moveTo(FrozenColumnTable<DefaultTableModel> table, int row, int column) {
    table.getFrozenTable().getSelectionModel().setSelectionInterval(row, row);
    table.gotoColumn(column, false);
  }

  private static Point getCellLocation(JTable table, int row, int column, Component panel) {
    Rectangle cell = table.getCellRect(row, column, false);
    cell = SwingUtilities.convertRectangle(table, cell, panel);
    return new Point((int)cell.getCenterX(), (int)cell.getCenterY());
  }

  private static int[] getRowSelection(FrozenColumnTable<DefaultTableModel> table) {
    int[] frozen = table.getFrozenTable().getSelectionModel().getSelectedIndices();
    int[] scrollable = table.getScrollableTable().getSelectionModel().getSelectedIndices();
    assertThat(frozen).isEqualTo(scrollable);
    if (frozen.length > 0 && table.getFrozenTable().getSelectionModel().getAnchorSelectionIndex() != frozen[0]) {
      frozen = ArrayUtil.reverseArray(frozen);
    }
    return frozen;
  }

  private static int[] getColumnSelection(FrozenColumnTable<DefaultTableModel> table) {
    int[] frozen = table.getFrozenTable().getColumnModel().getSelectionModel().getSelectedIndices();
    int[] scrollable = table.getScrollableTable().getColumnModel().getSelectionModel().getSelectedIndices();
    int[] result = new int[frozen.length + scrollable.length];
    for (int index=0; index < scrollable.length; index++) {
      scrollable[index] += table.getFrozenColumnCount();
    }
    System.arraycopy(frozen, 0, result, 0, frozen.length);
    System.arraycopy(scrollable, 0, result, frozen.length, scrollable.length);
    if (result.length > 0 && table.getAnchorColumn() != result[0]) {
      result = ArrayUtil.reverseArray(result);
    }
    return result;
  }

  private static int getScrollPositionY(JTable table) {
    return ((JViewport)table.getParent()).getViewPosition().y;
  }
}
