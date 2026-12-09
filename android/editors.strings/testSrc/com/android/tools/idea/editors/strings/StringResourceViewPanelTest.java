/*
 * Copyright (C) 2015 The Android Open Source Project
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

import static com.android.testutils.AsyncTestUtils.waitForCondition;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static org.mockito.Mockito.when;

import com.android.ide.common.rendering.api.ResourceNamespace;
import com.android.ide.common.resources.Locale;
import com.android.ide.common.resources.ResourceItem;
import com.android.ide.common.resources.configuration.FolderConfiguration;
import com.android.projectmodel.DynamicResourceValue;
import com.android.resources.ResourceFolderType;
import com.android.resources.ResourceType;
import com.android.tools.adtui.swing.FakeKeyboardFocusManager;
import com.android.tools.adtui.swing.FakeUi;
import com.android.tools.adtui.swing.laf.HeadlessTableUI;
import com.android.tools.adtui.swing.popup.FakeBalloon;
import com.android.tools.adtui.swing.popup.FakeJBPopupFactory;
import com.android.tools.idea.actions.BrowserHelpAction;
import com.android.tools.idea.editors.strings.action.AddKeyAction;
import com.android.tools.idea.editors.strings.action.AddLocaleAction;
import com.android.tools.idea.editors.strings.action.FilterKeysAction;
import com.android.tools.idea.editors.strings.action.FilterLocalesAction;
import com.android.tools.idea.editors.strings.action.ReloadStringResourcesAction;
import com.android.tools.idea.editors.strings.action.RemoveKeysAction;
import com.android.tools.idea.editors.strings.model.StringResourceKey;
import com.android.tools.idea.editors.strings.table.BatchCellEdit;
import com.android.tools.idea.editors.strings.table.FrozenColumnTable;
import com.android.tools.idea.editors.strings.table.StringResourceTable;
import com.android.tools.idea.editors.strings.table.StringResourceTableModel;
import com.android.tools.idea.editors.strings.table.StringTableCellEditor;
import com.android.tools.idea.editors.strings.table.filter.NeedsTranslationsRowFilter;
import com.android.tools.idea.editors.strings.table.filter.StringResourceTableColumnFilter;
import com.android.tools.idea.res.DynamicValueResourceRepository;
import com.android.tools.idea.res.IdeResourcesUtil;
import com.android.tools.idea.res.ModuleResourceRepository;
import com.android.tools.idea.res.StringResourceWriter;
import com.android.tools.res.LocalResourceRepository;
import com.intellij.ide.CopyProvider;
import com.intellij.ide.CutProvider;
import com.intellij.ide.DataManager;
import com.intellij.ide.PasteProvider;
import com.intellij.ide.impl.HeadlessDataManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPopupMenu;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.DataProvider;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.WritingAccessProvider;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.impl.PsiDocumentTransactionListener;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.util.concurrency.SameThreadExecutor;
import com.intellij.util.ref.GCUtil;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractButton;
import javax.swing.CellEditor;
import javax.swing.DefaultCellEditor;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import org.jetbrains.android.AndroidTestCase;
import org.jetbrains.android.facet.AndroidFacet;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.mockito.Mockito;

/**
 * Tests for {@link StringResourceViewPanel}.
 */
public final class StringResourceViewPanelTest extends AndroidTestCase {
  private StringResourceViewPanel myPanel;
  private StringResourceTable myTable;
  private LocalResourceRepository<VirtualFile> myRepository;
  private StringResourceWriter myStringResourceWriter;
  private boolean myUsesProductionDataManager;

  @Override
  protected void setUp() throws Exception {
    super.setUp();

    myStringResourceWriter = StringResourceWriter.INSTANCE;
    myPanel = new StringResourceViewPanel(myFacet, getTestRootDisposable(), () -> myStringResourceWriter);
    myTable = myPanel.getTable();

    // Make tables opaque to avoid graphics interaction during scrolling:
    myTable.getFrozenTable().setOpaque(false);
    myTable.getScrollableTable().setOpaque(false);
    myTable.getFrozenTable().getTableHeader().setOpaque(false);
    myTable.getScrollableTable().getTableHeader().setOpaque(false);

    VirtualFile resourceDirectory = myFixture.copyDirectoryToProject("stringsEditor/base/res", "res");
    myRepository = ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    myPanel.getTable().setModel(new StringResourceTableModel(Utils.createStringRepository(myRepository, getProject()), getProject()));
  }

  public void testSetShowingOnlyKeysNeedingTranslations() {
    Object expectedColumn = Arrays.asList(
      "key1",
      "key2",
      "key3",
      "key5",
      "key6",
      "key7",
      "key8",
      "key4",
      "key9",
      "key10",
      "donottranslate_key1",
      "donottranslate_key2");

    assertEquals(expectedColumn, myTable.getColumnAt(StringResourceTableModel.KEY_COLUMN));

    myTable.setRowFilter(new NeedsTranslationsRowFilter());

    expectedColumn = Arrays.asList(
      "key1",
      "key3",
      "key7",
      "key8",
      "key4",
      "key9",
      "key10");

    assertEquals(expectedColumn, myTable.getColumnAt(StringResourceTableModel.KEY_COLUMN));
  }

  public void testTableDoesntRefilterAfterEditingUntranslatableCell() throws Exception {
    myTable.setRowFilter(new NeedsTranslationsRowFilter());
    editCellAt(true, 0, StringResourceTableModel.UNTRANSLATABLE_COLUMN);

    Object expectedColumn = Arrays.asList(
      "key1",
      "key3",
      "key7",
      "key8",
      "key4",
      "key9",
      "key10");

    assertEquals(expectedColumn, myTable.getColumnAt(StringResourceTableModel.KEY_COLUMN));
  }

  public void testTableDoesntRefilterAfterEditingTranslationCell() throws Exception {
    myTable.setRowFilter(new NeedsTranslationsRowFilter());
    editCellAt("Key 3 en-rGB", 2, 6);

    assertThat(myTable.getColumnAt(StringResourceTableModel.KEY_COLUMN)).containsExactly(
      "key1",
      "key3",
      "key7",
      "key8",
      "key4",
      "key9",
      "key10").inOrder();
  }

  public void testSelectingCell() {
    myTable.setRowFilter(new NeedsTranslationsRowFilter());
    myTable.selectCellAt(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN);

    assertEquals("Key 3 default", myPanel.myDefaultValueTextField.getTextField().getText());
    assertEquals("<string name=\"key3\" translatable=\"true\">Key 3 default</string>", myPanel.myXmlTextField.getText());
  }

  public void testXmlTag() {
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    assertEquals("<string name=\"key1\">Key 1 default</string>", myPanel.myXmlTextField.getText());

    myTable.selectCellAt(1, 6);
    assertEquals("<string name=\"key2\" >Key 2 en-rGB</string>", myPanel.myXmlTextField.getText());

    myTable.selectCellAt(2, 6);
    assertEquals("", myPanel.myXmlTextField.getText());

    myTable.selectCellAt(2, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    assertEquals("<string name=\"key3\" translatable=\"true\">Key 3 default</string>", myPanel.myXmlTextField.getText());
  };

  public void testReloadData() {
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    assertThat(StringResourceWriter.INSTANCE.addDefault(
      myFixture.getProject(),
      new StringResourceKey("test_reload", resourceDirectory),
      "Reload!", /* translatable = */ true)).isTrue();

    myPanel.reloadData();

    assertThat(myTable.getColumnAt(StringResourceTableModel.KEY_COLUMN)).contains("test_reload");
    assertThat(myTable.getColumnAt(StringResourceTableModel.DEFAULT_VALUE_COLUMN)).contains("Reload!");
  }

  public void testDeleteKeysWithoutSelectionHasNoEffect() {
    int beforeDelete = myTable.getModel().getRowCount();
    assertTrue("Number of rows should not be empty", beforeDelete > 0);
    myPanel.deleteSelectedKeys();
    assertEquals("Number of rows should not have changed", beforeDelete, myTable.getModel().getRowCount());
  }

  public void testDeleteKeys() {
    AtomicBoolean deleted = new AtomicBoolean(true);
    myStringResourceWriter = new StringResourceWriterDelegate(StringResourceWriter.INSTANCE) {
      @Override
      public void safeDelete(@NotNull Project project,
                             @NotNull Collection<? extends ResourceItem> items,
                             @NotNull Runnable successCallback) {
        deleted.set(true);
        delete(project, items);
        successCallback.run();
      }
    };

    myTable.selectCellAt(0, 0);
    int beforeDelete = myTable.getModel().getRowCount();
    assertTrue("Number of rows should not be empty", beforeDelete > 0);
    myPanel.deleteSelectedKeys();
    assertTrue(deleted.get());
    assertThat(myTable.getModel().getRowCount()).named("Number of rows should have changed").isEqualTo(beforeDelete - 1);
    assertThat(myTable.getModel().getKeys().stream().map(key -> key.getName()).toList()).containsNoneIn(new Object[]{"key1"});
  }

  public void testDeleteKeysInSortedTable() {
    AtomicBoolean deleted = new AtomicBoolean(true);
    myStringResourceWriter = new StringResourceWriterDelegate(StringResourceWriter.INSTANCE) {
      @Override
      public void safeDelete(@NotNull Project project,
                             @NotNull Collection<? extends ResourceItem> items,
                             @NotNull Runnable successCallback) {
        deleted.set(true);
        delete(project, items);
        successCallback.run();
      }
    };

    myTable.getScrollableTable().getRowSorter().toggleSortOrder(0);
    myTable.selectCellAt(0, 0);
    int beforeDelete = myTable.getModel().getRowCount();
    assertTrue("Number of rows should not be empty", beforeDelete > 0);
    myPanel.deleteSelectedKeys();
    assertTrue(deleted.get());
    assertThat(myTable.getModel().getRowCount()).named("Number of rows should have changed").isEqualTo(beforeDelete - 1);
    assertThat(myTable.getModel().getKeys().stream().map(key -> key.getName()).toList()).containsNoneIn(new Object[]{"key5"});
  }

  public void testReloadDataRetainsSortOrder() throws TimeoutException {
    int keyColumn = StringResourceTableModel.KEY_COLUMN;
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(keyColumn);
    List<Object> sortedKeysBefore = myTable.getColumnAt(keyColumn);

    myPanel.reloadData();

    AtomicBoolean done = new AtomicBoolean();
    myRepository.invokeAfterPendingUpdatesFinish(SameThreadExecutor.INSTANCE, () -> done.set(true));
    waitForCondition(2, TimeUnit.SECONDS, done::get);
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

    List<Object> sortedKeysAfter = myTable.getColumnAt(keyColumn);
    assertThat(sortedKeysAfter).isEqualTo(sortedKeysBefore);
  }

  private void editCellAt(@NotNull Object value, int viewRowIndex, int viewColumnIndex) throws TimeoutException {
    myTable.selectCellAt(viewRowIndex, viewColumnIndex);
    myTable.editCellAt(viewRowIndex, viewColumnIndex);

    CellEditor cellEditor = myTable.getCellEditor();

    if (viewColumnIndex == StringResourceTableModel.UNTRANSLATABLE_COLUMN) {
      Object component = ((DefaultCellEditor)cellEditor).getComponent();
      ((AbstractButton)component).setSelected((Boolean)value);
    }
    else {
      ((StringTableCellEditor)cellEditor).setCellEditorValue(value);
    }

    cellEditor.stopCellEditing();

    AtomicBoolean done = new AtomicBoolean();
    myRepository.invokeAfterPendingUpdatesFinish(SameThreadExecutor.INSTANCE, () -> done.set(true));
    waitForCondition(2, TimeUnit.SECONDS, done::get);
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
  }

  public void testKeyboardNavigation() throws Exception {
    // Setup data provider for the Translation Editor actions on the toolbar:
    StringResourceEditor editor = Mockito.mock(StringResourceEditor.class);
    when(editor.getPanel()).thenReturn(myPanel);
    HeadlessDataManager dataManager = (HeadlessDataManager)HeadlessDataManager.getInstance();
    dataManager.setTestDataProvider(new DataProvider() {
      @Override
      public @Nullable Object getData(@NotNull @NonNls String dataId) {
        if (CommonDataKeys.PROJECT.is(dataId)) {
          return getProject();
        }
        if (PlatformDataKeys.FILE_EDITOR.is(dataId)) {
          return editor;
        }
        return null;
      }
    }, getTestRootDisposable());

    // Set a selection to enable more actions:
    myTable.getFrozenTable().changeSelection(2, 3, false, false);

    // Update all actions:
    Future<?> promise = myPanel.getToolbar().updateActionsAsync();
    waitForCondition(10, TimeUnit.SECONDS, () -> {
      return promise.isDone();
    });

    // StopLoading will also make the toolbar navigable:
    myPanel.stopLoading();

    myPanel.getLoadingPanel().setSize(1200, 2000);
    FakeUi ui = new FakeUi(myPanel.getLoadingPanel(), getTestRootDisposable());

    FakeKeyboardFocusManager focusManager = new FakeKeyboardFocusManager(getTestRootDisposable());
    focusManager.setFocusOwner(myTable.getFrozenTable());

    // Tab jumps out of both tables:
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("xmlTextField");

    // Back Tab jumps back to the frozen table:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("frozenTable");

    // Back Tab jumps back to the last toolbar button:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(getFocusedActionButton()).isInstanceOf(BrowserHelpAction.class);

    // Tab jumps back to the frozen table:
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("frozenTable");

    // Move focus to the scrollable table:
    ui.keyboard.pressAndRelease(KeyEvent.VK_RIGHT);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("scrollableTable");

    // Tab jumps out of both tables:
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("xmlTextField");

    // Back Tab jumps back to the scrollable table (since it was the last focused table):
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("scrollableTable");

    // Back Tab jumps back to the last toolbar button:
    ui.keyboard.press(KeyEvent.VK_SHIFT);
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    ui.keyboard.release(KeyEvent.VK_SHIFT);
    assertThat(getFocusedActionButton()).isInstanceOf(BrowserHelpAction.class);

    // Tab jumps back to the scrollable table:
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("scrollableTable");

    // Tab jumps out of both tables:
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("xmlTextField");

    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("keyTextField");

    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(notNull(focusManager.getFocusOwner().getParent()).getName()).isEqualTo("defaultValueTextField");

    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(notNull(focusManager.getFocusOwner().getParent()).getName()).isEqualTo("translationTextField");

    // Jumps to toolbar actions:
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(getFocusedActionButton()).isInstanceOf(AddKeyAction.class);

    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(getFocusedActionButton()).isInstanceOf(RemoveKeysAction.class);

    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(getFocusedActionButton()).isInstanceOf(AddLocaleAction.class);

    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(getFocusedActionButton()).isInstanceOf(FilterKeysAction.class);

    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(getFocusedActionButton()).isInstanceOf(FilterLocalesAction.class);

    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(getFocusedActionButton()).isInstanceOf(ReloadStringResourcesAction.class);

    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(getFocusedActionButton()).isInstanceOf(BrowserHelpAction.class);

    // Tab jumps back to the scrollable table:
    ui.keyboard.pressAndRelease(KeyEvent.VK_TAB);
    assertThat(notNull(focusManager.getFocusOwner()).getName()).isEqualTo("scrollableTable");
  }

  public void testDefaultValueField() {
    // Initial state:
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isFalse();

    myTable.getFrozenTable().setUI(new HeadlessTableUI());
    myTable.getScrollableTable().setUI(new HeadlessTableUI());
    myPanel.getLoadingPanel().setSize(1200, 2000);
    FakeUi ui = new FakeUi(myPanel.getLoadingPanel(), getTestRootDisposable());

    // The translation field is enabled in all columns of the scrollable table:
    clickCell(ui, 0, 4);
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 5);
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 6);
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 7);
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 8);
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isTrue();

    // And enabled in all columns of the frozen table:
    clickCell(ui, 0, 0);
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 1);
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 2);
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 3);
    assertThat(myPanel.myDefaultValueTextField.isEnabled()).isTrue();
  }

  public void testTranslationTextField() {
    // Initial state:
    assertThat(myPanel.myTranslationTextField.isEnabled()).isFalse();

    myPanel.getTable().getFrozenTable().setUI(new HeadlessTableUI());
    myPanel.getTable().getScrollableTable().setUI(new HeadlessTableUI());
    myPanel.getLoadingPanel().setSize(1200, 2000);
    FakeUi ui = new FakeUi(myPanel.getLoadingPanel(), getTestRootDisposable());

    // The translation field is enabled in all columns of the scrollable table:
    clickCell(ui, 0, 4);
    assertThat(myPanel.myTranslationTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 5);
    assertThat(myPanel.myTranslationTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 6);
    assertThat(myPanel.myTranslationTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 7);
    assertThat(myPanel.myTranslationTextField.isEnabled()).isTrue();
    clickCell(ui, 0, 8);
    assertThat(myPanel.myTranslationTextField.isEnabled()).isTrue();

    // But disabled in all columns of the frozen table:
    clickCell(ui, 0, 0);
    assertThat(myPanel.myTranslationTextField.isEnabled()).isFalse();
    clickCell(ui, 0, 1);
    assertThat(myPanel.myTranslationTextField.isEnabled()).isFalse();
    clickCell(ui, 0, 2);
    assertThat(myPanel.myTranslationTextField.isEnabled()).isFalse();
    clickCell(ui, 0, 3);
    assertThat(myPanel.myTranslationTextField.isEnabled()).isFalse();
  }

  public void testMultiCellPasteIsUndoneInOneStep() {
    Registry.get("tests.assert.clear.read.only.status.outside.write.action").setValue(true, getTestRootDisposable());
    StringResourceTableModel model = myTable.getModel();
    // The paste below fills the default value column and the "en" column to its right:
    assertThat(model.getLocale(StringResourceTableModel.DEFAULT_VALUE_COLUMN + 1)).isEqualTo(Locale.create("en"));

    UndoManager undoManager = UndoManager.getInstance(getProject());
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    PasteProvider pasteProvider = getPasteProvider();

    // Pasting identical values is a no-op and records no undo step:
    CopyPasteManager.getInstance().setContents(new StringSelection("Key 1 default\tKey 1 en"));
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    // Paste a 2x2 grid over the default and "en" values of key1 and key2, which touches 2 files:
    CopyPasteManager.getInstance().setContents(new StringSelection("Default 1\tEnglish 1\nDefault 2\tEnglish 2"));
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values/strings.xml")).contains("Default 1");
    assertThat(getStringsFileText("values/strings.xml")).contains("Default 2");
    assertThat(getStringsFileText("values-en/strings.xml")).contains("English 1");
    assertThat(getStringsFileText("values-en/strings.xml")).contains("English 2");

    // A single undo of "Paste Strings" restores all 4 values:
    assertThat(undoManager.isUndoAvailable(null)).isTrue();
    assertThat(undoManager.getUndoActionNameAndDescription(null).first).contains("Paste Strings");
    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    assertThat(getStringsFileText("values/strings.xml")).contains("Key 1 default");
    assertThat(getStringsFileText("values/strings.xml")).contains("Key 2 default");
    assertThat(getStringsFileText("values/strings.xml")).doesNotContain("Default 1");
    assertThat(getStringsFileText("values/strings.xml")).doesNotContain("Default 2");
    assertThat(getStringsFileText("values-en/strings.xml")).contains("Key 1 en");
    assertThat(getStringsFileText("values-en/strings.xml")).contains("Key 2 en");
    assertThat(getStringsFileText("values-en/strings.xml")).doesNotContain("English 1");
    assertThat(getStringsFileText("values-en/strings.xml")).doesNotContain("English 2");

    // A single redo re-applies all 4 values:
    assertThat(undoManager.isRedoAvailable(null)).isTrue();
    undoManager.redo(null);
    assertThat(undoManager.isRedoAvailable(null)).isFalse();
    assertThat(getStringsFileText("values/strings.xml")).contains("Default 1");
    assertThat(getStringsFileText("values/strings.xml")).contains("Default 2");
    assertThat(getStringsFileText("values-en/strings.xml")).contains("English 1");
    assertThat(getStringsFileText("values-en/strings.xml")).contains("English 2");
  }

  public void testPasteCreatingAndDeletingTranslationsIsUndoneInOneStep() {
    Registry.get("tests.assert.clear.read.only.status.outside.write.action").setValue(true, getTestRootDisposable());
    int frColumn = findLocaleColumn("fr");
    UndoManager undoManager = UndoManager.getInstance(getProject());
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
    assertThat(myTable.getValueAt(3, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key5");
    assertThat(myTable.getValueAt(4, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key6");
    assertThat(myTable.getValueAt(5, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key7");

    PasteProvider pasteProvider = getPasteProvider();

    // key1/key5 have no "fr" translation (add), key2/key6 have "fr" translations (2 deletes in the
    // same file as the other edits), and key3/key7 have "fr" translations (update):
    CopyPasteManager.getInstance().setContents(
      new StringSelection("Bonjour 1\n\nBonjour 3\nBonjour 5\n\nBonjour 7"));
    myTable.selectCellAt(0, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).contains("<string name=\"key1\">Bonjour 1</string>");
    assertThat(frXml).doesNotContain("name=\"key2\"");
    assertThat(frXml).contains("<string name=\"key3\">Bonjour 3</string>");
    assertThat(frXml).contains("<string name=\"key5\">Bonjour 5</string>");
    assertThat(frXml).doesNotContain("name=\"key6\"");
    assertThat(frXml).contains("<string name=\"key7\">Bonjour 7</string>");

    assertThat(undoManager.isUndoAvailable(null)).isTrue();
    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    String restoredFrXml = getStringsFileText("values-fr/strings.xml");
    assertThat(restoredFrXml).doesNotContain("Bonjour 1");
    assertThat(restoredFrXml).contains("<string name=\"key2\">Key 2 fr</string>");
    assertThat(restoredFrXml).contains("<string name=\"key3\">Key 3 fr</string>");
    assertThat(restoredFrXml).doesNotContain("Bonjour 5");
    assertThat(restoredFrXml).contains("<string name=\"key6\">Key 6 shouldn't have a translation</string>");
    assertThat(restoredFrXml).contains("<string name=\"key7\"></string>");

    assertThat(undoManager.isRedoAvailable(null)).isTrue();
    undoManager.redo(null);
    assertThat(undoManager.isRedoAvailable(null)).isFalse();

    String redoneFrXml = getStringsFileText("values-fr/strings.xml");
    assertThat(redoneFrXml).contains("<string name=\"key1\">Bonjour 1</string>");
    assertThat(redoneFrXml).doesNotContain("name=\"key2\"");
    assertThat(redoneFrXml).contains("<string name=\"key3\">Bonjour 3</string>");
    assertThat(redoneFrXml).contains("<string name=\"key5\">Bonjour 5</string>");
    assertThat(redoneFrXml).doesNotContain("name=\"key6\"");
    assertThat(redoneFrXml).contains("<string name=\"key7\">Bonjour 7</string>");
  }

  public void testPasteThenManualAddTranslationBothUndoCleanly() {
    int frColumn = findLocaleColumn("fr");
    UndoManager undoManager = UndoManager.getInstance(getProject());
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
    assertThat(myTable.getValueAt(0, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key1");
    assertThat(myTable.getValueAt(1, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key2");
    assertThat(myTable.getValueAt(2, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key3");
    assertThat(myTable.getValueAt(3, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key5");

    // Paste 3 values into the "fr" locale column:
    PasteProvider pasteProvider = getPasteProvider();
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nBonjour 2\nBonjour 3"));
    myTable.selectCellAt(0, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    // Manually add a new translation into an empty cell in the same locale:
    myTable.getModel().setValueAt("Bonjour 5", 3, frColumn);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).contains("<string name=\"key1\">Bonjour 1</string>");
    assertThat(frXml).contains("<string name=\"key2\">Bonjour 2</string>");
    assertThat(frXml).contains("<string name=\"key3\">Bonjour 3</string>");
    assertThat(frXml).contains("<string name=\"key5\">Bonjour 5</string>");

    // First global undo reverts only the manually added translation:
    assertThat(undoManager.isUndoAvailable(null)).isTrue();
    assertThat(undoManager.getUndoActionNameAndDescription(null).first).contains("Add string resource key5");
    undoManager.undo(null);

    String afterFirstUndo = getStringsFileText("values-fr/strings.xml");
    assertThat(afterFirstUndo).doesNotContain("name=\"key5\"");
    assertThat(afterFirstUndo).contains("<string name=\"key1\">Bonjour 1</string>");
    assertThat(afterFirstUndo).contains("<string name=\"key2\">Bonjour 2</string>");
    assertThat(afterFirstUndo).contains("<string name=\"key3\">Bonjour 3</string>");

    // Second global undo reverts the preceding paste cleanly with no clashing-document conflict:
    assertThat(undoManager.isUndoAvailable(null)).isTrue();
    assertThat(undoManager.getUndoActionNameAndDescription(null).first).contains("Paste Strings");
    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    String afterSecondUndo = getStringsFileText("values-fr/strings.xml");
    assertThat(afterSecondUndo).doesNotContain("Bonjour 1");
    assertThat(afterSecondUndo).contains("<string name=\"key2\">Key 2 fr</string>");
    assertThat(afterSecondUndo).contains("<string name=\"key3\">Key 3 fr</string>");
    assertThat(afterSecondUndo).doesNotContain("name=\"key5\"");

    // Redoing twice re-applies the paste and then the manual add:
    assertThat(undoManager.isRedoAvailable(null)).isTrue();
    undoManager.redo(null);
    assertThat(getStringsFileText("values-fr/strings.xml")).contains("<string name=\"key1\">Bonjour 1</string>");
    assertThat(getStringsFileText("values-fr/strings.xml")).doesNotContain("name=\"key5\"");

    assertThat(undoManager.isRedoAvailable(null)).isTrue();
    undoManager.redo(null);
    assertThat(undoManager.isRedoAvailable(null)).isFalse();
    assertThat(getStringsFileText("values-fr/strings.xml")).contains("<string name=\"key5\">Bonjour 5</string>");
  }

  public void testPasteSkipsDoNotTranslateRowsAndNonStringColumns() {
    int hiColumn = findLocaleColumn("hi");
    int frColumn = findLocaleColumn("fr");

    int doNotTranslateRow = -1;
    for (int row = 0; row < myTable.getRowCount(); row++) {
      if ("donottranslate_key1".equals(myTable.getValueAt(row, StringResourceTableModel.KEY_COLUMN))) {
        doNotTranslateRow = row;
        break;
      }
    }
    assertThat(doNotTranslateRow).isAtLeast(1);

    UndoManager undoManager = UndoManager.getInstance(getProject());
    PasteProvider pasteProvider = getPasteProvider();

    // Paste is disabled on non-string columns (Key, Resource Folder, Untranslatable):
    myTable.selectCellAt(0, StringResourceTableModel.KEY_COLUMN);
    assertThat(pasteProvider.isPastePossible(DataContext.EMPTY_CONTEXT)).isFalse();
    myTable.selectCellAt(0, StringResourceTableModel.RESOURCE_FOLDER_COLUMN);
    assertThat(pasteProvider.isPastePossible(DataContext.EMPTY_CONTEXT)).isFalse();
    myTable.selectCellAt(0, StringResourceTableModel.UNTRANSLATABLE_COLUMN);
    assertThat(pasteProvider.isPastePossible(DataContext.EMPTY_CONTEXT)).isFalse();

    // Pasting solely onto donottranslate_key1 must leave donottranslate.xml untouched and record no undo step:
    CopyPasteManager.getInstance().setContents(new StringSelection("Overwritten hi 1\nOverwritten hi 2"));
    myTable.selectCellAt(doNotTranslateRow, hiColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values-hi/donottranslate.xml")).contains("do not translate Key 1");
    assertThat(getStringsFileText("values-hi/donottranslate.xml")).contains("do not translate Key 2");
    assertThat(getStringsFileText("values-hi/donottranslate.xml")).doesNotContain("Overwritten");
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    // Pasting across normal key10 and donottranslate_key1 updates key10 while skipping donottranslate_key1:
    assertThat(myTable.getValueAt(doNotTranslateRow - 1, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key10");
    CopyPasteManager.getInstance().setContents(new StringSelection("Updated key10 fr\nSkipped fr 1\nSkipped fr 2"));
    myTable.selectCellAt(doNotTranslateRow - 1, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values-fr/strings.xml")).contains("<string name=\"key10\">Updated key10 fr</string>");
    assertThat(getStringsFileText("values-fr/strings.xml")).doesNotContain("donottranslate_key1");
    assertThat(getStringsFileText("values-hi/donottranslate.xml")).doesNotContain("Skipped");
  }

  public void testPasteUsesModelIndicesWhenSortedAndColumnFiltered() throws Exception {
    PasteProvider pasteProvider = getPasteProvider();
    // Select the last locale column before filtering so getSelectedColumn() becomes out of bounds
    // once "en" is hidden; isPastePossible must return false instead of throwing:
    myTable.selectCellAt(0, myTable.getColumnCount() - 1);

    // Hide the first locale column ("en") so scrollable viewColumn indices differ from modelColumn indices:
    myTable.setColumnFilter(new StringResourceTableColumnFilter() {
      @Override
      public boolean include(@NotNull Locale locale) {
        return !Locale.create("en").equals(locale);
      }

      @Override
      public @NotNull String getDescription() {
        return "Exclude en";
      }
    });
    assertThat(pasteProvider.isPastePossible(DataContext.EMPTY_CONTEXT)).isFalse();
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);

    // Sort descending on Default Value (puts "Key 9 default", "Key 8 default", ... at top, avoiding empty
    // donottranslate rows) and force re-sorting on every model update, so the view rows change as soon as the
    // model is updated: the paste must use the model indices of the selected cells, not view indices:
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    myTable.getModel().addTableModelListener(event -> myTable.getFrozenTable().getRowSorter().allRowsChanged());

    String firstKeyBeforePaste = (String)myTable.getValueAt(0, StringResourceTableModel.KEY_COLUMN);
    String secondKeyBeforePaste = (String)myTable.getValueAt(1, StringResourceTableModel.KEY_COLUMN);
    assertThat(firstKeyBeforePaste).doesNotContain("donottranslate");
    assertThat(secondKeyBeforePaste).doesNotContain("donottranslate");
    assertThat(myTable.getModel().getLocale(StringResourceTableModel.FIXED_COLUMN_COUNT)).isEqualTo(Locale.create("en"));
    Locale firstVisibleLocale = myTable.getModel().getLocale(StringResourceTableModel.FIXED_COLUMN_COUNT + 1);
    assertNotNull(firstVisibleLocale);
    FolderConfiguration config = new FolderConfiguration();
    config.setLocaleQualifier(firstVisibleLocale.qualifier);
    String firstVisibleStringsPath = config.getFolderName(ResourceFolderType.VALUES) + "/strings.xml";
    assertThat(firstVisibleStringsPath).isEqualTo("values-en-rIN/strings.xml");
    String defaultXmlBeforePaste = getStringsFileText("values/strings.xml");
    String localeXmlBeforePaste = getStringsFileText(firstVisibleStringsPath);

    UndoManager undoManager = UndoManager.getInstance(getProject());
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    // "Aaa 1" sorts near the bottom of the descending view immediately on the first edit, shifting view rows:
    CopyPasteManager.getInstance().setContents(new StringSelection("Aaa 1\tLocale 1\nZzz 2\tLocale 2"));
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    AtomicBoolean done = new AtomicBoolean();
    myRepository.invokeAfterPendingUpdatesFinish(SameThreadExecutor.INSTANCE, () -> done.set(true));
    waitForCondition(10, TimeUnit.SECONDS, done::get);
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

    StringResourceData data = notNull(myTable.getData());
    StringResource firstResource = data.getStringResource(findKeyByName(firstKeyBeforePaste));
    StringResource secondResource = data.getStringResource(findKeyByName(secondKeyBeforePaste));
    assertThat(firstResource.getDefaultValueAsString()).isEqualTo("Aaa 1");
    assertThat(firstResource.getTranslationAsString(firstVisibleLocale)).isEqualTo("Locale 1");
    assertThat(secondResource.getDefaultValueAsString()).isEqualTo("Zzz 2");
    assertThat(secondResource.getTranslationAsString(firstVisibleLocale)).isEqualTo("Locale 2");
    assertThat(getStringsFileText(firstVisibleStringsPath)).contains("Locale 1");
    assertThat(getStringsFileText(firstVisibleStringsPath)).contains("Locale 2");
    assertThat(getStringsFileText("values-en/strings.xml")).doesNotContain("Locale 1");
    assertThat(getStringsFileText("values-en/strings.xml")).doesNotContain("Locale 2");

    // Undoing the sorted paste restores both XML files in a single step:
    assertThat(undoManager.isUndoAvailable(null)).isTrue();
    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
    assertThat(getStringsFileText("values/strings.xml")).isEqualTo(defaultXmlBeforePaste);
    assertThat(getStringsFileText(firstVisibleStringsPath)).isEqualTo(localeXmlBeforePaste);
  }

  public void testPasteSkipsDynamicResourceRowsWithoutPhantomUndoStep() {
    myFacet.getProperties().ALLOW_USER_CONFIGURATION = false;
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    DynamicValueResourceRepository dynamicRepository = DynamicValueResourceRepository.createForTest(
      myFacet, Collections.singletonMap("dynamic_key1", new DynamicResourceValue(ResourceType.STRING, "Dynamic default")));
    LocalResourceRepository<VirtualFile> moduleRepository = ModuleResourceRepository.createForTest(
      myFacet, Collections.singletonList(resourceDirectory), dynamicRepository);
    myTable.setModel(new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject()));

    int dynamicRow = -1;
    for (int row = 0; row < myTable.getRowCount(); row++) {
      if ("dynamic_key1".equals(myTable.getValueAt(row, StringResourceTableModel.KEY_COLUMN))) {
        dynamicRow = row;
        break;
      }
    }
    assertThat(dynamicRow).isAtLeast(0);

    UndoManager undoManager = UndoManager.getInstance(getProject());
    PasteProvider pasteProvider = getPasteProvider();

    CopyPasteManager.getInstance().setContents(new StringSelection("Updated dynamic\tUpdated dynamic en"));
    myTable.selectCellAt(dynamicRow, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(myTable.getValueAt(dynamicRow, StringResourceTableModel.DEFAULT_VALUE_COLUMN)).isEqualTo("Dynamic default");
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
  }

  public void testPasteAbortsWhenTargetFileIsReadOnly() {
    assertThat(myTable.getModel().getLocale(StringResourceTableModel.DEFAULT_VALUE_COLUMN + 1)).isEqualTo(Locale.create("en"));
    VirtualFile enStringsFile = notNull(myFixture.findFileInTempDir("res/values-en/strings.xml"));

    WritingAccessProvider.EP.getPoint(getProject()).registerExtension(new WritingAccessProvider() {
      @Override
      public @NotNull Collection<VirtualFile> requestWriting(@NotNull Collection<? extends VirtualFile> files) {
        return files.contains(enStringsFile) ? Collections.singletonList(enStringsFile) : Collections.emptyList();
      }
    }, getTestRootDisposable());

    UndoManager undoManager = UndoManager.getInstance(getProject());
    PasteProvider pasteProvider = getPasteProvider();

    // Pasting across writable values/strings.xml and read-only values-en/strings.xml aborts before writing either file:
    CopyPasteManager.getInstance().setContents(new StringSelection("Blocked Default\tBlocked English"));
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values/strings.xml")).contains("Key 1 default");
    assertThat(getStringsFileText("values/strings.xml")).doesNotContain("Blocked Default");
    assertThat(getStringsFileText("values-en/strings.xml")).contains("Key 1 en");
    assertThat(getStringsFileText("values-en/strings.xml")).doesNotContain("Blocked English");
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
  }

  public void testPasteClearingCustomDefaultAndAddingTranslationPreparesFallbackStringsFile() throws Exception {
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, Exception>)() -> {
      VirtualFile customFile = notNull(resourceDirectory.findChild("values")).createChildData(this, "custom.xml");
      VfsUtil.saveText(customFile, "<resources><string name=\"custom_key\">Custom default</string></resources>");
      return null;
    });
    LocalResourceRepository<VirtualFile> moduleRepository =
      ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    myTable.setModel(new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject()));

    UndoManager undoManager = UndoManager.getInstance(getProject());
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    // Show only "hi" (which has 2 files: strings.xml and donottranslate.xml, so getDefaultLocaleXml(hi) == null)
    // directly adjacent to DEFAULT_VALUE_COLUMN:
    myTable.setColumnFilter(new StringResourceTableColumnFilter() {
      @Override
      public boolean include(@NotNull Locale locale) {
        return Locale.create("hi").equals(locale);
      }

      @Override
      public @NotNull String getDescription() {
        return "Only hi";
      }
    });

    int customRow = -1;
    for (int row = 0; row < myTable.getRowCount(); row++) {
      if ("custom_key".equals(myTable.getValueAt(row, StringResourceTableModel.KEY_COLUMN))) {
        customRow = row;
        break;
      }
    }
    assertThat(customRow).isAtLeast(0);

    VirtualFile hiStringsFile = notNull(myFixture.findFileInTempDir("res/values-hi/strings.xml"));
    WritingAccessProvider.EP.getPoint(getProject()).registerExtension(new WritingAccessProvider() {
      @Override
      public @NotNull Collection<VirtualFile> requestWriting(@NotNull Collection<? extends VirtualFile> files) {
        return files.contains(hiStringsFile) ? Collections.singletonList(hiStringsFile) : Collections.emptyList();
      }
    }, getTestRootDisposable());

    PasteProvider pasteProvider = getPasteProvider();

    // Clearing custom_key's default ("") causes the subsequent "hi" add to fall back to values-hi/strings.xml;
    // because values-hi/strings.xml is read-only, the entire paste must abort before modifying values/custom.xml:
    CopyPasteManager.getInstance().setContents(new StringSelection("\tHindi custom"));
    myTable.selectCellAt(customRow, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values/custom.xml")).contains("Custom default");
    assertThat(getStringsFileText("values-hi/strings.xml")).doesNotContain("Hindi custom");
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
  }

  public void testDeleteStringsMakesFilesWritableFirst() {
    Registry.get("tests.assert.clear.read.only.status.outside.write.action").setValue(true, getTestRootDisposable());
    UndoManager undoManager = UndoManager.getInstance(getProject());

    // Writable file: deleteStrings deletes in one undo step:
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN + 1);
    myPanel.deleteStrings();
    assertThat(getStringsFileText("values-en/strings.xml")).doesNotContain("Key 1 en");
    assertThat(undoManager.isUndoAvailable(null)).isTrue();
    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
    assertThat(getStringsFileText("values-en/strings.xml")).contains("Key 1 en");

    // Read-only file: deleteStrings aborts via ReadonlyStatusHandler without recording an undo step:
    VirtualFile defaultStringsFile = notNull(myFixture.findFileInTempDir("res/values/strings.xml"));
    WritingAccessProvider.EP.getPoint(getProject()).registerExtension(new WritingAccessProvider() {
      @Override
      public @NotNull Collection<VirtualFile> requestWriting(@NotNull Collection<? extends VirtualFile> files) {
        return files.contains(defaultStringsFile) ? Collections.singletonList(defaultStringsFile) : Collections.emptyList();
      }
    }, getTestRootDisposable());

    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    myPanel.deleteStrings();
    assertThat(getStringsFileText("values/strings.xml")).contains("Key 1 default");
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
  }

  public void testDeleteStringsDeletesAllSelectedCellsInOneUndoStep() throws Exception {
    UndoManager undoManager = UndoManager.getInstance(getProject());
    int enColumn = findLocaleColumn("en");
    int otherColumn = enColumn + 1;
    Locale otherLocale = notNull(myTable.getModel().getLocale(otherColumn));
    FolderConfiguration otherConfiguration = new FolderConfiguration();
    otherConfiguration.setLocaleQualifier(otherLocale.qualifier);
    String otherFile = otherConfiguration.getFolderName(ResourceFolderType.VALUES) + "/strings.xml";
    String enTextBefore = getStringsFileText("values-en/strings.xml");
    String otherTextBefore = getStringsFileText(otherFile);
    assertThat(myTable.getValueAt(0, enColumn)).isEqualTo("Key 1 en");
    assertThat(myTable.getValueAt(1, enColumn)).isEqualTo("Key 2 en");
    assertThat(myTable.getValueAt(0, otherColumn)).isNotEqualTo("");
    assertThat(myTable.getValueAt(1, otherColumn)).isNotEqualTo("");

    // Select rows 0..1 (key1, key2) and the "en" column and the column to its right, with the lead cell at the bottom right:
    selectRange(0, enColumn, 1, otherColumn);
    myPanel.deleteStrings();

    for (int row = 0; row <= 1; row++) {
      waitForTableValue(row, enColumn, "");
      waitForTableValue(row, otherColumn, "");
    }
    assertThat(getStringsFileText("values-en/strings.xml")).doesNotContain("Key 1 en");
    assertThat(getStringsFileText("values-en/strings.xml")).doesNotContain("Key 2 en");
    assertThat(getStringsFileText("values-en/strings.xml")).contains("Key 3 en");
    assertThat(getStringsFileText(otherFile)).doesNotContain("name=\"key1\"");
    assertThat(getStringsFileText(otherFile)).doesNotContain("name=\"key2\"");

    // A single undo of "Delete Strings" restores all values:
    assertThat(undoManager.getUndoActionNameAndDescription(null).first).contains("Delete Strings");
    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
    assertThat(getStringsFileText("values-en/strings.xml")).isEqualTo(enTextBefore);
    assertThat(getStringsFileText(otherFile)).isEqualTo(otherTextBefore);
  }

  private boolean hasTranslations(@NotNull StringResourceData data, int viewRow, @NotNull Locale... locales) {
    StringResource resource = data.getStringResource(findKeyByName((String)myTable.getValueAt(viewRow, StringResourceTableModel.KEY_COLUMN)));
    return Arrays.stream(locales).noneMatch(locale -> resource.getTranslationAsString(locale).isEmpty());
  }

  public void testDeleteStringsUsesModelIndicesWhenSortedAndColumnFiltered() throws Exception {
    Locale en = Locale.create("en");
    StringResourceTableModel model = myTable.getModel();
    assertThat(model.getLocale(StringResourceTableModel.FIXED_COLUMN_COUNT)).isEqualTo(en);
    Locale firstVisible = notNull(model.getLocale(StringResourceTableModel.FIXED_COLUMN_COUNT + 1));
    Locale secondVisible = notNull(model.getLocale(StringResourceTableModel.FIXED_COLUMN_COUNT + 2));

    // Hide "en" so that view column indices differ from model column indices, and sort descending on the default value so that view row
    // indices differ from model row indices:
    myTable.setColumnFilter(new StringResourceTableColumnFilter() {
      @Override
      public boolean include(@NotNull Locale locale) {
        return !en.equals(locale);
      }

      @Override
      public @NotNull String getDescription() {
        return "Exclude en";
      }
    });
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    StringResourceData dataBefore = notNull(myTable.getData());

    // Find two adjacent view rows whose cells in both visible locales have values, so the checks below prove that the right cells were
    // deleted:
    int firstRow = -1;
    for (int row = 0; row + 1 < myTable.getRowCount() && firstRow < 0; row++) {
      if (hasTranslations(dataBefore, row, firstVisible, secondVisible) && hasTranslations(dataBefore, row + 1, firstVisible, secondVisible)) {
        firstRow = row;
      }
    }
    assertThat(firstRow).isAtLeast(0);
    String firstKey = (String)myTable.getValueAt(firstRow, StringResourceTableModel.KEY_COLUMN);
    String secondKey = (String)myTable.getValueAt(firstRow + 1, StringResourceTableModel.KEY_COLUMN);
    String firstEnBefore = dataBefore.getStringResource(findKeyByName(firstKey)).getTranslationAsString(en);
    String secondEnBefore = dataBefore.getStringResource(findKeyByName(secondKey)).getTranslationAsString(en);

    // Delete the 2x2 range of the first two visible locale columns in those view rows:
    int firstVisibleColumn = StringResourceTableModel.FIXED_COLUMN_COUNT;
    selectRange(firstRow, firstVisibleColumn, firstRow + 1, firstVisibleColumn + 1);
    myPanel.deleteStrings();
    waitForRepositoryUpdates();

    // The values of the selected keys and visible locales are deleted, and the hidden "en" values are kept:
    StringResourceData data = notNull(myTable.getData());
    for (String key : List.of(firstKey, secondKey)) {
      StringResource resource = data.getStringResource(findKeyByName(key));
      assertThat(resource.getTranslationAsString(firstVisible)).isEmpty();
      assertThat(resource.getTranslationAsString(secondVisible)).isEmpty();
    }
    assertThat(data.getStringResource(findKeyByName(firstKey)).getTranslationAsString(en)).isEqualTo(firstEnBefore);
    assertThat(data.getStringResource(findKeyByName(secondKey)).getTranslationAsString(en)).isEqualTo(secondEnBefore);
  }

  public void testDeleteStringsDeletesKeysWhenSelectionContainsKeyColumn() {
    List<String> deletedKeys = new ArrayList<>();
    myStringResourceWriter = new StringResourceWriterDelegate(StringResourceWriter.INSTANCE) {
      @Override
      public void safeDelete(@NotNull Project project,
                             @NotNull Collection<? extends ResourceItem> items,
                             @NotNull Runnable successCallback) {
        items.forEach(item -> deletedKeys.add(item.getName()));
      }
    };

    // The lead cell is in the default value column, but the selection starts at the key column:
    selectRange(0, StringResourceTableModel.KEY_COLUMN, 1, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    assertThat(myTable.getSelectedModelColumnIndex()).isEqualTo(StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    myPanel.deleteStrings();

    assertThat(deletedKeys).containsAllOf("key1", "key2");
    assertThat(deletedKeys).containsNoneOf("key3", "key4");
    assertThat(getStringsFileText("values/strings.xml")).contains("Key 1 default");
  }

  public void testDeleteActionTextAndVisibilityForSelection() {
    int frColumn = findLocaleColumn("fr");
    assertThat(myTable.getValueAt(0, frColumn)).isEqualTo("");
    assertThat(myTable.getValueAt(1, frColumn)).isEqualTo("Key 2 fr");

    // A single cell without a value:
    myTable.selectCellAt(0, frColumn);
    assertThat(update("TranslationsEditor.Delete", createCellPopupDataContext()).getPresentation().isVisible()).isFalse();

    // A selection where only a cell other than the lead cell has a value:
    selectRange(1, frColumn, 0, frColumn);
    assertThat(myTable.getSelectedModelRowIndex()).isEqualTo(0);
    AnActionEvent delete = update("TranslationsEditor.Delete", createCellPopupDataContext());
    assertThat(delete.getPresentation().isVisible()).isTrue();
    assertThat(delete.getPresentation().getText()).isEqualTo("Delete String(s)");

    // A selection of several columns without any value (key1 has no "fr" and no "hi" value):
    int hiColumn = findLocaleColumn("hi");
    assertThat(hiColumn).isEqualTo(frColumn + 1);
    selectRange(0, frColumn, 0, hiColumn);
    assertThat(DeleteStringAction.getText(myTable)).isNull();

    // A selection containing a key column, even if the lead cell is a string value:
    selectRange(0, StringResourceTableModel.UNTRANSLATABLE_COLUMN, 1, frColumn);
    delete = update("TranslationsEditor.Delete", createCellPopupDataContext());
    assertThat(delete.getPresentation().isVisible()).isTrue();
    assertThat(delete.getPresentation().getText()).isEqualTo("Delete Key(s)");

    // A key column selected with no row selected: hidden.
    myTable.clearSelection();
    myTable.gotoColumn(StringResourceTableModel.KEY_COLUMN, false);
    assertThat(DeleteStringAction.getText(myTable)).isNull();
  }

  public void testRemoveLocalesOfSelectedColumns() {
    List<Locale> removedLocales = new ArrayList<>();
    myStringResourceWriter = new StringResourceWriterDelegate(StringResourceWriter.INSTANCE) {
      @Override
      public void removeLocale(@NotNull Locale locale, @NotNull AndroidFacet facet, @NotNull Object requestor) {
        removedLocales.add(locale);
      }
    };
    AnAction action = ActionManager.getInstance().getAction("TranslationsEditor.RemoveLocale");
    StringResourceTableModel model = myTable.getModel();
    int enColumn = findLocaleColumn("en");
    int frColumn = findLocaleColumn("fr");
    assertThat(frColumn).isGreaterThan(enColumn + 2);
    TestDialogManager.setTestDialog(TestDialog.OK, getTestRootDisposable());

    // Not a locale column:
    assertThat(update("TranslationsEditor.RemoveLocale", createLocaleHeaderPopupDataContext(StringResourceTableModel.DEFAULT_VALUE_COLUMN))
                 .getPresentation().isVisible()).isFalse();

    // Without a selection:
    AnActionEvent event = update("TranslationsEditor.RemoveLocale", createLocaleHeaderPopupDataContext(frColumn));
    assertThat(event.getPresentation().isVisible()).isTrue();
    assertThat(event.getPresentation().getText()).isEqualTo("Remove Locale");
    action.actionPerformed(event);
    assertThat(removedLocales).containsExactly(model.getLocale(frColumn));
    removedLocales.clear();

    // Several selected locale columns, and the header of one of them (confirmed in the dialog):
    selectRange(0, enColumn, 1, enColumn + 2);
    event = update("TranslationsEditor.RemoveLocale", createLocaleHeaderPopupDataContext(enColumn + 1));
    assertThat(event.getPresentation().isVisible()).isTrue();
    assertThat(event.getPresentation().getText()).isEqualTo("Remove 3 Locales");
    action.actionPerformed(event);
    assertThat(removedLocales)
      .containsExactly(model.getLocale(enColumn), model.getLocale(enColumn + 1), model.getLocale(enColumn + 2))
      .inOrder();
    removedLocales.clear();

    // Declining the confirmation removes nothing:
    TestDialogManager.setTestDialog(TestDialog.NO, getTestRootDisposable());
    selectRange(0, enColumn, 1, enColumn + 2);
    action.actionPerformed(update("TranslationsEditor.RemoveLocale", createLocaleHeaderPopupDataContext(enColumn + 1)));
    assertThat(removedLocales).isEmpty();
    TestDialogManager.setTestDialog(TestDialog.OK, getTestRootDisposable());

    // The header of a locale column outside of the selection:
    selectRange(0, enColumn, 1, enColumn + 2);
    event = update("TranslationsEditor.RemoveLocale", createLocaleHeaderPopupDataContext(frColumn));
    assertThat(event.getPresentation().getText()).isEqualTo("Remove Locale");
    action.actionPerformed(event);
    assertThat(removedLocales).containsExactly(model.getLocale(frColumn));
    removedLocales.clear();

    // Only one locale column among the selected columns:
    selectRange(0, StringResourceTableModel.KEY_COLUMN, 0, enColumn);
    event = update("TranslationsEditor.RemoveLocale", createLocaleHeaderPopupDataContext(enColumn));
    assertThat(event.getPresentation().getText()).isEqualTo("Remove Locale");
    action.actionPerformed(event);
    assertThat(removedLocales).containsExactly(model.getLocale(enColumn));
    removedLocales.clear();

    // Clearing the selection after opening the header popup still removes the snapshot locales:
    selectRange(0, enColumn, 1, enColumn + 2);
    DataContext headerContext = createLocaleHeaderPopupDataContext(enColumn + 1);
    myTable.clearSelection();
    action.actionPerformed(update("TranslationsEditor.RemoveLocale", headerContext));
    assertThat(removedLocales)
      .containsExactly(model.getLocale(enColumn), model.getLocale(enColumn + 1), model.getLocale(enColumn + 2))
      .inOrder();
  }

  public void testRemoveLocalesOfSelectionOutsideHeaderPopupAsksForConfirmation() {
    List<Locale> removedLocales = new ArrayList<>();
    myStringResourceWriter = new StringResourceWriterDelegate(StringResourceWriter.INSTANCE) {
      @Override
      public void removeLocale(@NotNull Locale locale, @NotNull AndroidFacet facet, @NotNull Object requestor) {
        removedLocales.add(locale);
      }
    };
    AnAction action = ActionManager.getInstance().getAction("TranslationsEditor.RemoveLocale");
    StringResourceTableModel model = myTable.getModel();
    int frColumn = findLocaleColumn("fr");
    // Like a keyboard shortcut or Find Action in the editor: no locales of a header popup.
    DataContext context = SimpleDataContext.builder().add(PopupDataKeys.PANEL, myPanel).add(PopupDataKeys.TABLE, myTable).build();
    List<String> messages = new ArrayList<>();
    TestDialogManager.setTestDialog(message -> {
      messages.add(message);
      return Messages.NO;
    }, getTestRootDisposable());

    // Without a selection:
    myTable.clearSelection();
    assertThat(update("TranslationsEditor.RemoveLocale", context).getPresentation().isEnabledAndVisible()).isFalse();

    // Not a locale column:
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    assertThat(update("TranslationsEditor.RemoveLocale", context).getPresentation().isEnabledAndVisible()).isFalse();

    // A cell of a locale column; declining the confirmation removes nothing:
    myTable.selectCellAt(0, frColumn);
    AnActionEvent event = update("TranslationsEditor.RemoveLocale", context);
    assertThat(event.getPresentation().isEnabledAndVisible()).isTrue();
    assertThat(event.getPresentation().getText()).isEqualTo("Remove Locale");
    action.actionPerformed(event);
    assertThat(messages).containsExactly("Remove the locale " + model.getLocale(frColumn) + "? This deletes its values folder.");
    assertThat(removedLocales).isEmpty();

    TestDialogManager.setTestDialog(TestDialog.OK, getTestRootDisposable());
    action.actionPerformed(update("TranslationsEditor.RemoveLocale", context));
    assertThat(removedLocales).containsExactly(model.getLocale(frColumn));
  }

  public void testRemoveLocalesUndoesMultipleLocalesInOneStep() {
    UndoManager undoManager = UndoManager.getInstance(getProject());
    AnAction action = ActionManager.getInstance().getAction("TranslationsEditor.RemoveLocale");
    int enColumn = findLocaleColumn("en");
    int nextColumn = enColumn + 1;
    Locale nextLocale = notNull(myTable.getModel().getLocale(nextColumn));
    FolderConfiguration nextConfig = new FolderConfiguration();
    nextConfig.setLocaleQualifier(nextLocale.qualifier);
    String nextFolder = nextConfig.getFolderName(ResourceFolderType.VALUES);
    VirtualFile resDir = myRepository.getResourceDirs().iterator().next();
    assertThat(resDir.findChild("values-en")).isNotNull();
    assertThat(resDir.findChild(nextFolder)).isNotNull();
    // Confirms the removal, and the undo of the deleted folders:
    TestDialogManager.setTestDialog(TestDialog.OK, getTestRootDisposable());

    selectRange(0, enColumn, 0, nextColumn);
    AnActionEvent event = update("TranslationsEditor.RemoveLocale", createLocaleHeaderPopupDataContext(enColumn));
    assertThat(event.getPresentation().getText()).isEqualTo("Remove 2 Locales");
    action.actionPerformed(event);

    assertThat(resDir.findChild("values-en")).isNull();
    assertThat(resDir.findChild(nextFolder)).isNull();
    assertThat(undoManager.isUndoAvailable(null)).isTrue();
    assertThat(undoManager.getUndoActionNameAndDescription(null).first).contains("Remove 2 Locales");

    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
    assertThat(resDir.findChild("values-en")).isNotNull();
    assertThat(resDir.findChild(nextFolder)).isNotNull();
  }

  public void testRemoveOneLocaleUndoesInOneStepNamedAfterLocale() {
    UndoManager undoManager = UndoManager.getInstance(getProject());
    AnAction action = ActionManager.getInstance().getAction("TranslationsEditor.RemoveLocale");
    int frColumn = findLocaleColumn("fr");
    Locale fr = notNull(myTable.getModel().getLocale(frColumn));
    VirtualFile resDir = myRepository.getResourceDirs().iterator().next();
    assertThat(resDir.findChild("values-fr")).isNotNull();
    // No confirmation for removing one locale:
    AtomicInteger dialogs = new AtomicInteger();
    TestDialogManager.setTestDialog(message -> {
      dialogs.incrementAndGet();
      return Messages.NO;
    }, getTestRootDisposable());

    myTable.clearSelection();
    AnActionEvent event = update("TranslationsEditor.RemoveLocale", createLocaleHeaderPopupDataContext(frColumn));
    assertThat(event.getPresentation().getText()).isEqualTo("Remove Locale");
    action.actionPerformed(event);
    assertThat(dialogs.get()).isEqualTo(0);
    // Confirms the undo of the deleted folder:
    TestDialogManager.setTestDialog(TestDialog.OK, getTestRootDisposable());

    assertThat(resDir.findChild("values-fr")).isNull();
    assertThat(undoManager.getUndoActionNameAndDescription(null).first).contains("Remove " + fr + " Locale");
    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
    assertThat(resDir.findChild("values-fr")).isNotNull();
  }

  public void testGoToDeclarationUsesLeadCell() {
    StringResourceTableModel model = myTable.getModel();
    int enColumn = findLocaleColumn("en");
    int frColumn = findLocaleColumn("fr");

    // A multi-cell selection with the lead cell at key2 in the column to the right of "en", right-clicked at key1 in "en":
    selectRange(0, enColumn, 1, enColumn + 1);
    AnActionEvent goTo = update("TranslationsEditor.GoToDeclaration", createCellPopupDataContext());
    assertThat(goTo.getPresentation().isVisible()).isTrue();
    ResourceItem leadItem = model.getStringResourceAt(1).getTranslationAsResourceItem(notNull(model.getLocale(enColumn + 1)));
    assertThat(leadItem).isNotNull();
    assertThat(GoToDeclarationAction.getLeadItem(myTable)).isSameAs(leadItem);

    // The lead cell has no value (key1 has no "fr" value), even though the right-clicked cell has one:
    selectRange(1, frColumn, 0, frColumn);
    goTo = update("TranslationsEditor.GoToDeclaration", createCellPopupDataContext());
    assertThat(goTo.getPresentation().isVisible()).isFalse();
    assertThat(GoToDeclarationAction.getLeadItem(myTable)).isNull();
  }

  private @NotNull DataContext createCellPopupDataContext() {
    return myPanel.createCellPopupDataContext(myTable.getScrollableTable());
  }

  public void testCellPopupWithoutSelectionSelectsClickedCell() {
    int frColumn = findLocaleColumn("fr");

    // Nothing selected: the right-clicked cell gets selected, and the popup acts on it.
    myTable.clearSelection();
    DataContext dataContext = myPanel.prepareCellPopup(myTable.getScrollableTable(), 1, frColumn);
    assertThat(dataContext).isNotNull();
    assertThat(myTable.getSelectedModelCells()).containsExactly(new FrozenColumnTable.ModelCell(1, frColumn));
    AnActionEvent delete = update("TranslationsEditor.Delete", dataContext);
    assertThat(delete.getPresentation().isVisible()).isTrue();
    assertThat(delete.getPresentation().getText()).isEqualTo("Delete String(s)");

    // Outside of the cells: no popup, and the selection is kept.
    assertThat(myPanel.prepareCellPopup(myTable.getScrollableTable(), -1, -1)).isNull();
    assertThat(myTable.getSelectedModelCells()).containsExactly(new FrozenColumnTable.ModelCell(1, frColumn));
  }

  public void testCellPopupMenuUsesRegisteredGroupAndPlace() {
    int frColumn = findLocaleColumn("fr");
    myTable.clearSelection();

    ActionPopupMenu menu = myPanel.createCellPopupMenu(myTable.getScrollableTable(), 1, frColumn);
    assertThat(menu).isNotNull();
    assertThat(menu.getPlace()).isEqualTo(StringResourceViewPanel.CELL_POPUP_PLACE);
    assertThat(menu.getActionGroup()).isSameAs(ActionManager.getInstance().getAction(StringResourceViewPanel.CELL_POPUP_GROUP_ID));
    assertThat(myTable.getSelectedModelCells()).containsExactly(new FrozenColumnTable.ModelCell(1, frColumn));

    // Outside of the cells: no popup.
    assertThat(myPanel.createCellPopupMenu(myTable.getScrollableTable(), -1, -1)).isNull();
  }

  public void testLocaleHeaderPopupMenuUsesRegisteredGroupAndPlace() {
    ActionPopupMenu menu = myPanel.createLocaleHeaderPopupMenu(myTable.getScrollableTable().getTableHeader(), findLocaleColumn("fr"));
    assertThat(menu).isNotNull();
    assertThat(menu.getPlace()).isEqualTo(StringResourceViewPanel.LOCALE_HEADER_POPUP_PLACE);
    assertThat(menu.getActionGroup())
      .isSameAs(ActionManager.getInstance().getAction(StringResourceViewPanel.LOCALE_HEADER_POPUP_GROUP_ID));

    // A header without a locale: no popup.
    assertThat(myPanel.createLocaleHeaderPopupMenu(myTable.getFrozenTable().getTableHeader(), StringResourceTableModel.KEY_COLUMN))
      .isNull();
  }

  private @NotNull DataContext createLocaleHeaderPopupDataContext(int modelColumn) {
    return myPanel.createLocaleHeaderPopupDataContext(myTable.getScrollableTable().getTableHeader(), modelColumn);
  }

  /** Selects the view rows and columns from the anchor cell to the lead cell, like a shift-click does. */
  private void selectRange(int anchorRow, int anchorColumn, int leadRow, int leadColumn) {
    myTable.selectCellAt(anchorRow, anchorColumn);
    myTable.setRowSelectionInterval(anchorRow, leadRow);
    myTable.gotoColumn(leadColumn, true);
  }

  public void testPasteMakesFileChosenAfterEarlierDeleteWritable() throws Exception {
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, Exception>)() -> {
      VirtualFile frCustomFile = notNull(resourceDirectory.findChild("values-fr")).createChildData(this, "custom.xml");
      VfsUtil.saveText(frCustomFile, "<resources><string name=\"aa_custom_fr\">Custom fr</string></resources>");
      VirtualFile defaultThirdFile = notNull(resourceDirectory.findChild("values")).createChildData(this, "third.xml");
      VfsUtil.saveText(defaultThirdFile, "<resources><string name=\"ab_third\">Third default</string></resources>");
      return null;
    });
    LocalResourceRepository<VirtualFile> moduleRepository =
      ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    myTable.setModel(new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject()));

    // Sort ascending on Key so row 0 is "aa_custom_fr" and row 1 is "ab_third":
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(StringResourceTableModel.KEY_COLUMN);
    assertThat(myTable.getValueAt(0, StringResourceTableModel.KEY_COLUMN)).isEqualTo("aa_custom_fr");
    assertThat(myTable.getValueAt(1, StringResourceTableModel.KEY_COLUMN)).isEqualTo("ab_third");

    int frColumn = findLocaleColumn("fr");
    UndoManager undoManager = UndoManager.getInstance(getProject());
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    VirtualFile frStringsFile = notNull(myFixture.findFileInTempDir("res/values-fr/strings.xml"));
    WritingAccessProvider.EP.getPoint(getProject()).registerExtension(new WritingAccessProvider() {
      @Override
      public @NotNull Collection<VirtualFile> requestWriting(@NotNull Collection<? extends VirtualFile> files) {
        return files.contains(frStringsFile) ? Collections.singletonList(frStringsFile) : Collections.emptyList();
      }
    }, getTestRootDisposable());

    PasteProvider pasteProvider = getPasteProvider();

    // Row 0 ("") clears the sole entry in values-fr/custom.xml, exposing values-fr/strings.xml as the sole
    // remaining "fr" file for row 1 ("Bonjour third", whose default is in values/third.xml). Because
    // values-fr/strings.xml can't be made writable, the paste must not change anything:
    CopyPasteManager.getInstance().setContents(new StringSelection("\nBonjour third"));
    myTable.selectCellAt(0, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values-fr/custom.xml")).contains("Custom fr");
    assertThat(getStringsFileText("values-fr/strings.xml")).doesNotContain("Bonjour third");
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
  }

  /**
   * Batch edits must edit the text of the XML documents and commit each document once, however many cells they edit: editing the PSI cell
   * by cell costs time proportional to the file size for every cell, which made large pastes and deletes freeze the UI for a minute.
   */
  public void testBatchEditsCommitEachDocumentOnce() throws Exception {
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    Map<String, Integer> documentChanges = new HashMap<>();
    // Both a commit and a PSI edit of a document are a PSI transaction:
    Map<String, Integer> psiTransactions = new HashMap<>();
    // Removed before the test fixture checks for leaked document listeners:
    Disposable listenerDisposable = Disposer.newDisposable();
    Disposer.register(getTestRootDisposable(), listenerDisposable);
    EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
      @Override
      public void documentChanged(@NotNull DocumentEvent event) {
        VirtualFile file = FileDocumentManager.getInstance().getFile(event.getDocument());
        documentChanges.merge(file == null ? "?" : VfsUtilCore.getRelativePath(file, resourceDirectory), 1, Integer::sum);
      }
    }, listenerDisposable);
    getProject().getMessageBus().connect(listenerDisposable).subscribe(PsiDocumentTransactionListener.TOPIC, (document, psiFile) -> {
      VirtualFile file = psiFile.getVirtualFile();
      psiTransactions.merge(file == null ? "?" : VfsUtilCore.getRelativePath(file, resourceDirectory), 1, Integer::sum);
    });
    try {
      checkBatchEditsCommitEachDocumentOnce(documentChanges, psiTransactions);
    }
    finally {
      Disposer.dispose(listenerDisposable);
    }
  }

  private void checkBatchEditsCommitEachDocumentOnce(@NotNull Map<String, Integer> documentChanges,
                                                     @NotNull Map<String, Integer> psiTransactions) throws Exception {
    int frColumn = findLocaleColumn("fr");
    PasteProvider pasteProvider = getPasteProvider();

    // Delete Strings of key2 and key3, one text edit each:
    myTable.selectCellAt(1, frColumn);
    myTable.getScrollableTable().changeSelection(2, myTable.getScrollableTable().getSelectedColumn(), false, true);
    myPanel.deleteStrings();
    assertThat(documentChanges).containsExactly("values-fr/strings.xml", 2);
    assertThat(psiTransactions).containsExactly("values-fr/strings.xml", 1);

    // Paste new translations of key1, key2 and key3:
    documentChanges.clear();
    psiTransactions.clear();
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nBonjour 2\nBonjour 3"));
    myTable.selectCellAt(0, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    assertThat(documentChanges).containsExactly("values-fr/strings.xml", 3);
    assertThat(psiTransactions).containsExactly("values-fr/strings.xml", 1);

    // Paste a 2x2 grid over the default and "en" values of key1 and key2, which touches 2 files:
    documentChanges.clear();
    psiTransactions.clear();
    CopyPasteManager.getInstance().setContents(new StringSelection("Default 1\tEnglish 1\nDefault 2\tEnglish 2"));
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    assertThat(documentChanges).containsExactly("values/strings.xml", 2, "values-en/strings.xml", 2);
    assertThat(psiTransactions).containsExactly("values/strings.xml", 1, "values-en/strings.xml", 1);

    // Invalid XML that could add tags is applied through the PSI, which shows that PSI edits are counted:
    waitForTableValue(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN, "Default 2");
    waitForTableValue(1, findLocaleColumn("en"), "English 2");
    psiTransactions.clear();
    CopyPasteManager.getInstance().setContents(new StringSelection("Salut 1\nx</string><string name=\"key9\">y"));
    myTable.selectCellAt(0, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    assertThat(psiTransactions.get("values-fr/strings.xml")).isGreaterThan(1);
  }

  public void testPasteWithWindowsLineSeparators() {
    int frColumn = findLocaleColumn("fr");

    // A Windows clipboard separates the rows with \r\n, but documents only allow \n:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\r\nBonjour 2\r\n"));
    myTable.selectCellAt(0, frColumn);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).contains("<string name=\"key1\">Bonjour 1</string>\n");
    assertThat(frXml).contains("<string name=\"key2\">Bonjour 2</string>\n");
    assertThat(frXml).doesNotContain("\r");
  }

  public void testPasteInvalidXmlCannotAddTags() {
    int frColumn = findLocaleColumn("fr");

    // The value is invalid XML, so it is applied one by one: the writer parses it as the content of the tag and keeps only "x":
    CopyPasteManager.getInstance().setContents(new StringSelection("x</string><string name=\"key9\">y"));
    myTable.selectCellAt(1, frColumn);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).contains("<string name=\"key2\">x</string>");
    assertThat(frXml.split("name=\"key9\"", -1)).hasLength(2);
  }

  public void testPasteWritesInvalidXmlWithoutTagsAsText() {
    Map<String, Integer> documentChanges = new HashMap<>();
    Disposable listenerDisposable = Disposer.newDisposable();
    Disposer.register(getTestRootDisposable(), listenerDisposable);
    EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
      @Override
      public void documentChanged(@NotNull DocumentEvent event) {
        VirtualFile file = FileDocumentManager.getInstance().getFile(event.getDocument());
        documentChanges.merge(file == null ? "?" : file.getName(), 1, Integer::sum);
      }
    }, listenerDisposable);

    // Like StringResourceWriter does, the invalid values are written as they are, and the user has to fix them. They have no "<", so they
    // can't add tags, and are written as text with the other values:
    CopyPasteManager.getInstance().setContents(new StringSelection("Tom & Jerry\nBonjour 2\nL'&amp 3"));
    myTable.selectCellAt(0, findLocaleColumn("fr"));
    try {
      getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);
    }
    finally {
      Disposer.dispose(listenerDisposable);
    }

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).contains("<string name=\"key1\">Tom & Jerry</string>");
    assertThat(frXml).contains("<string name=\"key2\">Bonjour 2</string>");
    assertThat(frXml).contains("<string name=\"key3\">L'&amp 3</string>");
    assertThat(documentChanges).containsExactly("strings.xml", 3);
  }

  public void testPasteAttributeWithEntitiesCannotAddTags() {
    int frColumn = findLocaleColumn("fr");

    // The value is valid XML, but the escaper decodes the attribute value and writes it back unescaped, which would end the <string> tag.
    // So it is applied one by one, and the writer keeps only what it parses as the content of the tag:
    String value = "<a title=\"&quot;/&gt;&lt;/string&gt;&lt;string name=&quot;evil&quot;&gt;pwned&lt;/string&gt;" +
                   "&lt;string&gt;&lt;a x=&quot;b\">x</a>";
    CopyPasteManager.getInstance().setContents(new StringSelection(value));
    myTable.selectCellAt(1, frColumn);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).doesNotContain("name=\"evil\"");
    assertThat(frXml).doesNotContain("Key 2 fr");
  }

  public void testPastingTwiceBeforeReloadDoesNotDuplicateTags() throws Exception {
    int frColumn = findLocaleColumn("fr");
    PasteProvider pasteProvider = getPasteProvider();

    // key1 has no "fr" translation. The second paste runs before the table shows the first one, so it updates the added tag:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1"));
    myTable.selectCellAt(0, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    assertThat(myTable.getValueAt(0, frColumn)).isEqualTo("");
    CopyPasteManager.getInstance().setContents(new StringSelection("Salut 1"));
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml.split("<string name=\"key1\">", -1)).hasLength(2);
    assertThat(frXml).contains("<string name=\"key1\">Salut 1</string>");
    waitForTableValue(0, frColumn, "Salut 1");
  }

  public void testPastingInvalidXmlBeforeReloadOfAddedValueChangesNothing() throws Exception {
    int frColumn = findLocaleColumn("fr");
    PasteProvider pasteProvider = getPasteProvider();
    FakeJBPopupFactory popupFactory = new FakeJBPopupFactory(getTestRootDisposable());
    ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), JBPopupFactory.class, popupFactory, getTestRootDisposable());

    // key1 has no "fr" translation. The invalid XML value of the second paste can't update the added tag as text, and applying it one by
    // one would add it again, so the second paste changes nothing and asks the user to try again:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1"));
    myTable.selectCellAt(0, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    CopyPasteManager.getInstance().setContents(new StringSelection("Salut < 1\nSalut 2"));
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml.split("<string name=\"key1\">", -1)).hasLength(2);
    assertThat(frXml).contains("<string name=\"key1\">Bonjour 1</string>");
    assertThat(frXml).doesNotContain("Salut");
    assertThat(popupFactory.getBalloonCount()).isEqualTo(1);
  }

  public void testPastingSameValueTwiceBeforeReloadAddsOneUndoStep() throws Exception {
    int frColumn = findLocaleColumn("fr");
    PasteProvider pasteProvider = getPasteProvider();
    String frXmlBeforePaste = getStringsFileText("values-fr/strings.xml");

    // The second paste runs before the table shows the first one, but the file already has its value, so it changes nothing:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 2"));
    myTable.selectCellAt(1, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    assertThat(getStringsFileText("values-fr/strings.xml")).contains("<string name=\"key2\">Bonjour 2</string>");

    UndoManager undoManager = UndoManager.getInstance(getProject());
    undoManager.undo(null);
    assertThat(getStringsFileText("values-fr/strings.xml")).isEqualTo(frXmlBeforePaste);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
  }

  public void testDeletingBeforeReloadDeletesAddedValue() throws Exception {
    int frColumn = findLocaleColumn("fr");
    String frXmlBeforePaste = getStringsFileText("values-fr/strings.xml");

    // key1 has no "fr" translation. Delete Strings runs before the table shows the pasted value, but still deletes it from the file:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1"));
    myTable.selectCellAt(0, frColumn);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);
    assertThat(myTable.getValueAt(0, frColumn)).isEqualTo("");
    myPanel.deleteStrings();

    assertThat(getStringsFileText("values-fr/strings.xml")).isEqualTo(frXmlBeforePaste);
    // The reload of the paste doesn't bring the deleted value back:
    waitForRepositoryUpdates();
    assertThat(myTable.getValueAt(0, frColumn)).isEqualTo("");
  }

  public void testDeletingBeforeReloadOfUpdateShowsEmptyCell() throws Exception {
    int frColumn = findLocaleColumn("fr");

    // Delete Strings runs before the table shows the updated key2 value. The reload of the paste doesn't bring the deleted value back:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 2"));
    myTable.selectCellAt(1, frColumn);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);
    myPanel.deleteStrings();

    assertThat(getStringsFileText("values-fr/strings.xml")).doesNotContain("name=\"key2\"");
    waitForRepositoryUpdates();
    assertThat(myTable.getValueAt(1, frColumn)).isEqualTo("");
  }

  /** Waits until the repository has processed the changes, and runs the reloads of the batches, which it queues on the EDT. */
  private void waitForRepositoryUpdates() throws Exception {
    AtomicBoolean done = new AtomicBoolean();
    myRepository.invokeAfterPendingUpdatesFinish(SameThreadExecutor.INSTANCE, () -> done.set(true));
    waitForCondition(10, TimeUnit.SECONDS, done::get);
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
  }

  public void testPasteDefaultValueOfKeyWithoutDefaultValue() {
    int key4Row = findRow("key4");
    String defaultXmlBeforePaste = getStringsFileText("values/strings.xml");
    UndoManager undoManager = UndoManager.getInstance(getProject());

    // key4 has no default value, so the new one goes after the last tag of values/strings.xml, with its indentation:
    CopyPasteManager.getInstance().setContents(new StringSelection("Default 4"));
    myTable.selectCellAt(key4Row, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values/strings.xml"))
      .isEqualTo(defaultXmlBeforePaste.replace("</resources>", "    <string name=\"key4\">Default 4</string>\n</resources>"));
    undoManager.undo(null);
    assertThat(getStringsFileText("values/strings.xml")).isEqualTo(defaultXmlBeforePaste);
  }

  public void testPasteInsertsBeforeTagThatDoesNotStartItsLine() throws Exception {
    VirtualFile frFile = notNull(myFixture.findFileInTempDir("res/values-fr/strings.xml"));
    ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, Exception>)() -> {
      VfsUtil.saveText(frFile, """
        <resources>
          <string name="key1">One</string><string name="key3">Three</string>
        </resources>
        """);
      return null;
    });
    // The repository below must scan the new text, not the PSI of the old one.
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    LocalResourceRepository<VirtualFile> moduleRepository =
      ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    myTable.setModel(new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject()));

    // key1 is deleted, and key2 is inserted before key3, whose tag shares its line with key1's tag:
    CopyPasteManager.getInstance().setContents(new StringSelection("\nTwo"));
    myTable.selectCellAt(findRow("key1"), findLocaleColumn("fr"));
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values-fr/strings.xml")).isEqualTo("""
      <resources>
        <string name="key2">Two</string> <string name="key3">Three</string>
      </resources>
      """);
  }

  public void testPastingOldValueBackBeforeReloadRestoresIt() throws Exception {
    int frColumn = findLocaleColumn("fr");
    PasteProvider pasteProvider = getPasteProvider();

    // The second paste runs before the table shows the first one, so the table still shows the value it restores:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 2"));
    myTable.selectCellAt(1, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    assertThat(myTable.getValueAt(1, frColumn)).isEqualTo("Key 2 fr");
    CopyPasteManager.getInstance().setContents(new StringSelection("Key 2 fr"));
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values-fr/strings.xml")).contains("<string name=\"key2\">Key 2 fr</string>");
    waitForTableValue(1, frColumn, "Key 2 fr");
  }

  public void testPastingTwiceBeforeReloadOfCellAppliedOneByOneDoesNotDuplicateTags() throws Exception {
    int frColumn = findLocaleColumn("fr");
    PasteProvider pasteProvider = getPasteProvider();

    // key1 has no "fr" translation. The invalid XML value is applied one by one, and the second paste runs before it is shown:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour < 1"));
    myTable.selectCellAt(0, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);
    CopyPasteManager.getInstance().setContents(new StringSelection("Salut 1"));
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml.split("<string name=\"key1\">", -1)).hasLength(2);
    assertThat(frXml).contains("<string name=\"key1\">Salut 1</string>");
    waitForTableValue(0, frColumn, "Salut 1");
  }

  public void testPasteCommitsUncommittedDocuments() {
    int frColumn = findLocaleColumn("fr");
    VirtualFile frFile = notNull(myFixture.findFileInTempDir("res/values-fr/strings.xml"));
    Document document = notNull(FileDocumentManager.getInstance().getDocument(frFile));
    // Like typing in an editor of the file, which leaves the document uncommitted:
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(document.getText().indexOf("</resources>"),
                                                                                       "  <!-- typed -->\n"));
    assertThat(PsiDocumentManager.getInstance(getProject()).isCommitted(document)).isFalse();

    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nBonjour 2"));
    myTable.selectCellAt(0, frColumn);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).contains("<string name=\"key1\">Bonjour 1</string>");
    assertThat(frXml).contains("<string name=\"key2\">Bonjour 2</string>");
    assertThat(frXml).contains("<!-- typed -->");
  }

  public void testPasteKeepsCaretOfOpenEditor() {
    int frColumn = findLocaleColumn("fr");
    String frXmlBeforePaste = getStringsFileText("values-fr/strings.xml");
    VirtualFile frFile = notNull(myFixture.findFileInTempDir("res/values-fr/strings.xml"));
    OpenFileDescriptor descriptor = new OpenFileDescriptor(getProject(), frFile);
    Editor editor = notNull(FileEditorManager.getInstance(getProject()).openTextEditor(descriptor, false));
    String caretText = "<string name=\"key4\">";
    editor.getCaretModel().moveToOffset(editor.getDocument().getText().indexOf(caretText));

    // Changes before and after the caret, which isn't inside an edited range but between them:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nBonjour 2\n\nBonjour 5"));
    myTable.selectCellAt(0, frColumn);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    // The same text as with no editor open (see testPasteWritesExpectedXmlAndIsUndoneExactly):
    String text = editor.getDocument().getText();
    assertThat(text).isEqualTo(
      frXmlBeforePaste
        .replace("  <string name=\"key2\">Key 2 fr</string>\n",
                 "  <string name=\"key1\">Bonjour 1</string>\n  <string name=\"key2\">Bonjour 2</string>\n")
        .replace("  <string name=\"key3\">Key 3 fr</string>\n", "")
        .replace("  <string name=\"key6\">", "  <string name=\"key5\">Bonjour 5</string>\n  <string name=\"key6\">"));
    assertThat(editor.getCaretModel().getOffset()).isEqualTo(text.indexOf(caretText));

    UndoManager.getInstance(getProject()).undo(null);
    assertThat(editor.getDocument().getText()).isEqualTo(frXmlBeforePaste);
  }

  public void testPasteKeepsFormattingOfUnchangedText() throws Exception {
    VirtualFile frFile = notNull(myFixture.findFileInTempDir("res/values-fr/strings.xml"));
    ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, Exception>)() -> {
      VfsUtil.saveText(frFile, """
        <resources>
          <string name="key2">Two</string><string name="key3">Three</string>
          <string
              name="key6">Six</string>
          <string name="key7"/></resources>
        """);
      return null;
    });
    // The repository below must scan the new text, not the PSI of the old one.
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    LocalResourceRepository<VirtualFile> moduleRepository =
      ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    myTable.setModel(new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject()));
    assertThat(myTable.getValueAt(5, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key7");

    // key1 and key5 are added on their own lines, the key2 tag is deleted from a line it shares with key3, key3 and key6 are updated, and
    // key7 has no value to replace, so it is applied one by one:
    CopyPasteManager.getInstance().setContents(new StringSelection("One\n\nTHREE\nFive\nSIX\nSEVEN"));
    myTable.selectCellAt(0, findLocaleColumn("fr"));
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).startsWith("""
      <resources>
        <string name="key1">One</string>
        <string name="key3">THREE</string>
        <string name="key5">Five</string>
        <string
            name="key6">SIX</string>
      """);
    assertThat(frXml).contains("<string name=\"key7\">SEVEN</string>");

    // The cell applied one by one is reloaded too, once the repository has processed the changes:
    int frColumn = findLocaleColumn("fr");
    waitForTableValue(5, frColumn, "SEVEN");
    assertThat(myTable.getValueAt(4, frColumn)).isEqualTo("SIX");
  }

  public void testPasteIsPlannedAgainWhenDocumentChangesWhileMakingFilesWritable() {
    Document frDocument = notNull(FileDocumentManager.getInstance().getDocument(
      notNull(myFixture.findFileInTempDir("res/values-fr/strings.xml"))));
    insertWhenRequestingWriting(frDocument, 1);

    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nBonjour 2"));
    myTable.selectCellAt(0, findLocaleColumn("fr"));
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).contains("<string name=\"key1\">Bonjour 1</string>");
    assertThat(frXml).contains("<string name=\"key2\">Bonjour 2</string>");
    assertThat(frXml).contains("<!-- inserted 1 -->");
  }

  public void testPasteChangesNothingWhenDocumentChangesEveryTimeWhileMakingFilesWritable() {
    Document frDocument = notNull(FileDocumentManager.getInstance().getDocument(
      notNull(myFixture.findFileInTempDir("res/values-fr/strings.xml"))));
    insertWhenRequestingWriting(frDocument, Integer.MAX_VALUE);
    FakeJBPopupFactory popupFactory = new FakeJBPopupFactory(getTestRootDisposable());
    ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), JBPopupFactory.class, popupFactory, getTestRootDisposable());

    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nBonjour 2"));
    myTable.selectCellAt(0, findLocaleColumn("fr"));
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).doesNotContain("Bonjour");
    assertThat(frXml).contains("<!-- inserted 2 -->");
    // A balloon at the selected cell tells the user to try again:
    assertThat(popupFactory.getBalloonCount()).isEqualTo(1);
    FakeBalloon balloon = popupFactory.getBalloon(0);
    assertThat(balloon.getHtmlContent()).startsWith("Paste Strings didn't change anything");
    assertThat(balloon.isShowing()).isTrue();
  }

  /**
   * Inserts a comment into {@code document} the first {@code times} times that its file is requested to be made writable, like a VCS
   * checkout could.
   */
  private void insertWhenRequestingWriting(@NotNull Document document, int times) {
    VirtualFile file = notNull(FileDocumentManager.getInstance().getFile(document));
    int[] count = {0};
    WritingAccessProvider.EP.getPoint(getProject()).registerExtension(new WritingAccessProvider() {
      @Override
      public @NotNull Collection<VirtualFile> requestWriting(@NotNull Collection<? extends VirtualFile> files) {
        if (files.contains(file) && count[0] < times) {
          String comment = "<!-- inserted " + ++count[0] + " -->\n";
          WriteCommandAction.runWriteCommandAction(
            getProject(), () -> document.insertString(document.getText().indexOf("</resources>"), comment));
        }
        return Collections.emptyList();
      }
    }, getTestRootDisposable());
  }

  /**
   * A batch must keep the range markers of the tags between its edits valid, so their smart pointers still find them, even if the PSI was
   * garbage collected before the batch.
   */
  public void testTagsBetweenBatchEditsCanBeEditedAfterGarbageCollection() throws Exception {
    int frColumn = findLocaleColumn("fr");
    StringResourceTableModel model = myTable.getModel();
    int key2Row = findRow("key2");
    int key4Row = findRow("key4");
    int key10Row = findRow("key10");
    GCUtil.tryGcSoftlyReachableObjects();

    BatchCellEdit.apply(model, List.of(new BatchCellEdit.CellEdit(key2Row, frColumn, "First"),
                                       new BatchCellEdit.CellEdit(key10Row, frColumn, "Last")), "Paste Strings");
    waitForTableValue(key10Row, frColumn, "Last");

    model.setValueAt("Middle", key4Row, frColumn);

    String frXml = getStringsFileText("values-fr/strings.xml");
    assertThat(frXml).contains("<string name=\"key2\">First</string>");
    assertThat(frXml).contains("<string name=\"key4\">Middle</string>");
    assertThat(frXml).contains("<string name=\"key10\">Last</string>");
  }

  /**
   * Undoing a batch must keep the range markers of the tags between its edits valid too, so the rows in between stay editable, even if the
   * PSI was garbage collected before the undo.
   */
  public void testRowsBetweenEditsCanBeEditedAfterUndoAndGarbageCollection() throws Exception {
    int frColumn = findLocaleColumn("fr");
    StringResourceTableModel model = myTable.getModel();
    int key2Row = findRow("key2");
    int key4Row = findRow("key4");
    int key10Row = findRow("key10");
    BatchCellEdit.apply(model, List.of(new BatchCellEdit.CellEdit(key2Row, frColumn, "First"),
                                       new BatchCellEdit.CellEdit(key10Row, frColumn, "Last")), "Paste Strings");
    waitForTableValue(key10Row, frColumn, "Last");
    GCUtil.tryGcSoftlyReachableObjects();

    UndoManager.getInstance(getProject()).undo(null);
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    assertThat(getStringsFileText("values-fr/strings.xml")).contains("<string name=\"key10\">");
    assertThat(getStringsFileText("values-fr/strings.xml")).doesNotContain("Last");
    GCUtil.tryGcSoftlyReachableObjects();

    model.setValueAt("Middle", key4Row, frColumn);
    assertThat(getStringsFileText("values-fr/strings.xml")).contains("<string name=\"key4\">Middle</string>");
  }

  /**
   * A batch must keep the range markers of the tags between its edits valid, so the repository items of other resources in between, such
   * as plurals, still find their tags, even if the PSI was garbage collected.
   */
  public void testOtherResourcesBetweenEditsKeepTheirTagsAfterGarbageCollection() throws Exception {
    VirtualFile defaultFile = notNull(myFixture.findFileInTempDir("res/values/strings.xml"));
    String defaultXml = getStringsFileText("values/strings.xml");
    String plurals = "    <plurals name=\"p\">\n" +
                     "        <item quantity=\"one\">One</item>\n" +
                     "        <item quantity=\"other\">Other</item>\n" +
                     "    </plurals>\n";
    ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, Exception>)() -> {
      VfsUtil.saveText(defaultFile, defaultXml.replace("    <string name=\"key2\">", plurals + "    <string name=\"key2\">"));
      return null;
    });
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    LocalResourceRepository<VirtualFile> moduleRepository =
      ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    myTable.setModel(new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject()));
    ResourceItem pluralsItem =
      notNull(moduleRepository.getResources(ResourceNamespace.RES_AUTO, ResourceType.PLURALS, "p").stream().findFirst().orElse(null));
    assertThat(ReadAction.compute(() -> IdeResourcesUtil.getItemTag(getProject(), pluralsItem))).isNotNull();
    GCUtil.tryGcSoftlyReachableObjects();

    // The plurals are between key1 and key2, the first two rows:
    CopyPasteManager.getInstance().setContents(new StringSelection("Default one\nDefault two"));
    myTable.selectCellAt(findRow("key1"), StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);
    waitForTableValue(findRow("key2"), StringResourceTableModel.DEFAULT_VALUE_COLUMN, "Default two");
    GCUtil.tryGcSoftlyReachableObjects();

    // The repository may have replaced the item while it processed the change:
    ResourceItem currentPluralsItem =
      notNull(moduleRepository.getResources(ResourceNamespace.RES_AUTO, ResourceType.PLURALS, "p").stream().findFirst().orElse(null));
    assertThat(ReadAction.compute(() -> IdeResourcesUtil.getItemTag(getProject(), currentPluralsItem))).isNotNull();
  }

  /** A batch with many edits in a file applies them in bulk mode, which must produce the same text and undo in one step. */
  public void testLargeBatchIsAppliedInBulkModeAndUndoneInOneStep() throws Exception {
    int count = 150;
    VirtualFile defaultFile = notNull(myFixture.findFileInTempDir("res/values/strings.xml"));
    StringBuilder strings = new StringBuilder();
    for (int i = 0; i < count; i++) {
      strings.append("    <string name=\"bulk").append(i).append("\">Bulk ").append(i).append("</string>\n");
    }
    String originalXml = getStringsFileText("values/strings.xml").replace("</resources>", strings + "</resources>");
    ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, Exception>)() -> {
      VfsUtil.saveText(defaultFile, originalXml);
      return null;
    });
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    LocalResourceRepository<VirtualFile> moduleRepository =
      ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    StringResourceTableModel model =
      new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject());
    myTable.setModel(model);
    List<BatchCellEdit.CellEdit> edits = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      edits.add(new BatchCellEdit.CellEdit(findRow("bulk" + i), StringResourceTableModel.DEFAULT_VALUE_COLUMN, "New " + i));
    }
    AtomicBoolean bulkMode = new AtomicBoolean();
    Map<String, Integer> psiTransactions = new HashMap<>();
    Disposable listenerDisposable = Disposer.newDisposable();
    Disposer.register(getTestRootDisposable(), listenerDisposable);
    EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
      @Override
      public void documentChanged(@NotNull DocumentEvent event) {
        bulkMode.compareAndSet(false, event.getDocument().isInBulkUpdate());
      }
    }, listenerDisposable);
    getProject().getMessageBus().connect(listenerDisposable).subscribe(PsiDocumentTransactionListener.TOPIC, (document, psiFile) ->
      psiTransactions.merge(psiFile.getName(), 1, Integer::sum));
    try {
      BatchCellEdit.apply(model, edits, "Paste Strings");
    }
    finally {
      Disposer.dispose(listenerDisposable);
    }

    assertThat(bulkMode.get()).isTrue();
    assertThat(psiTransactions).containsExactly("strings.xml", 1);
    assertThat(getStringsFileText("values/strings.xml")).isEqualTo(originalXml.replaceAll(">Bulk (\\d+)<", ">New $1<"));

    UndoManager.getInstance(getProject()).undo(null);
    assertThat(getStringsFileText("values/strings.xml")).isEqualTo(originalXml);
  }

  private int findRow(@NotNull String keyName) {
    StringResourceTableModel model = myTable.getModel();
    for (int row = 0; row < model.getRowCount(); row++) {
      if (keyName.equals(model.getKey(row).getName())) {
        return row;
      }
    }
    throw new AssertionError("Key not found: " + keyName);
  }

  public void testPasteAbortsWhenFileOfCellAppliedOneByOneIsReadOnly() {
    VirtualFile enStringsFile = notNull(myFixture.findFileInTempDir("res/values-en/strings.xml"));
    WritingAccessProvider.EP.getPoint(getProject()).registerExtension(new WritingAccessProvider() {
      @Override
      public @NotNull Collection<VirtualFile> requestWriting(@NotNull Collection<? extends VirtualFile> files) {
        return files.contains(enStringsFile) ? Collections.singletonList(enStringsFile) : Collections.emptyList();
      }
    }, getTestRootDisposable());
    assertThat(myTable.getModel().getLocale(StringResourceTableModel.DEFAULT_VALUE_COLUMN + 1)).isEqualTo(Locale.create("en"));

    // The invalid XML "en" value is applied one by one, but its read-only file stops the whole paste before anything is written:
    CopyPasteManager.getInstance().setContents(new StringSelection("Default 1\tEnglish < 1"));
    myTable.selectCellAt(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values/strings.xml")).contains("Key 1 default");
    assertThat(getStringsFileText("values-en/strings.xml")).contains("Key 1 en");
    assertThat(UndoManager.getInstance(getProject()).isUndoAvailable(null)).isFalse();
  }

  public void testPasteWritesExpectedXmlAndIsUndoneExactly() throws Exception {
    int frColumn = findLocaleColumn("fr");
    assertThat(myTable.getValueAt(3, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key5");
    String frXmlBeforePaste = getStringsFileText("values-fr/strings.xml");
    UndoManager undoManager = UndoManager.getInstance(getProject());
    PasteProvider pasteProvider = getPasteProvider();

    // key1 and key5 have no "fr" translation (inserted before the next translated key, with its indentation), key2 is updated (and
    // escaped) and the key3 translation is deleted together with its line:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nL'ami 2\n\nBonjour 5"));
    myTable.selectCellAt(0, frColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values-fr/strings.xml")).isEqualTo(
      frXmlBeforePaste
        .replace("  <string name=\"key2\">Key 2 fr</string>\n",
                 "  <string name=\"key1\">Bonjour 1</string>\n  <string name=\"key2\">L\\'ami 2</string>\n")
        .replace("  <string name=\"key3\">Key 3 fr</string>\n", "")
        .replace("  <string name=\"key6\">", "  <string name=\"key5\">Bonjour 5</string>\n  <string name=\"key6\">"));

    // The table shows the new values once the repository has processed the changes:
    waitForCondition(10, TimeUnit.SECONDS, () -> {
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
      return "Bonjour 5".equals(myTable.getValueAt(3, frColumn));
    });
    assertThat(myTable.getValueAt(0, frColumn)).isEqualTo("Bonjour 1");
    assertThat(myTable.getValueAt(1, frColumn)).isEqualTo("L'ami 2");
    assertThat(myTable.getValueAt(2, frColumn)).isEqualTo("");

    undoManager.undo(null);
    assertThat(getStringsFileText("values-fr/strings.xml")).isEqualTo(frXmlBeforePaste);
  }

  public void testPasteAppendsTranslationWithoutAnchorAtEndOfFile() throws Exception {
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, Exception>)() -> {
      VirtualFile extraFile = notNull(resourceDirectory.findChild("values")).createChildData(this, "extra.xml");
      VfsUtil.saveText(extraFile, "<resources>\n    <string name=\"aa_extra\">Extra default</string>\n</resources>\n");
      return null;
    });
    LocalResourceRepository<VirtualFile> moduleRepository =
      ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    myTable.setModel(new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject()));
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(StringResourceTableModel.KEY_COLUMN);
    assertThat(myTable.getValueAt(0, StringResourceTableModel.KEY_COLUMN)).isEqualTo("aa_extra");
    String frXmlBeforePaste = getStringsFileText("values-fr/strings.xml");

    // No key after "aa_extra" in extra.xml has a "fr" translation, so it goes after the last tag of the single "fr" file:
    CopyPasteManager.getInstance().setContents(new StringSelection("Extra fr"));
    myTable.selectCellAt(0, findLocaleColumn("fr"));
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(getStringsFileText("values-fr/strings.xml"))
      .isEqualTo(frXmlBeforePaste.replace("</resources>", "  <string name=\"aa_extra\">Extra fr</string>\n</resources>"));
  }

  public void testPasteCreatingNewLocaleFileIsUndoneInOneStep() throws Exception {
    // Unlike the other paste tests, this one does not enable "tests.assert.clear.read.only.status.outside.write.action": creating a
    // file from a template reformats the new file in a nested write command, which checks inside the write action of the template
    // that the (new, writable) file is writable.
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, Exception>)() -> {
      VirtualFile otherFile = notNull(resourceDirectory.findChild("values")).createChildData(this, "other.xml");
      VfsUtil.saveText(otherFile, "<resources><string name=\"aa_other\">Other default</string></resources>");
      return null;
    });
    LocalResourceRepository<VirtualFile> moduleRepository =
      ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    myTable.setModel(new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject()));

    // Sort ascending on Key so row 0 is "aa_other" and row 3 is "key1":
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(StringResourceTableModel.KEY_COLUMN);
    assertThat(myTable.getValueAt(0, StringResourceTableModel.KEY_COLUMN)).isEqualTo("aa_other");
    assertThat(myTable.getValueAt(3, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key1");

    int hiColumn = findLocaleColumn("hi");
    VirtualFile hiDirectory = notNull(resourceDirectory.findChild("values-hi"));
    assertThat(hiDirectory.findChild("other.xml")).isNull();
    String hiStringsBeforePaste = getStringsFileText("values-hi/strings.xml");
    UndoManager undoManager = UndoManager.getInstance(getProject());
    assertThat(undoManager.isUndoAvailable(null)).isFalse();

    PasteProvider pasteProvider = getPasteProvider();

    // "hi" has 2 files (strings.xml and donottranslate.xml), so the "aa_other" translation goes to a new values-hi/other.xml named after
    // the file of its default value, while the "key1" translation is added to values-hi/strings.xml (the donottranslate rows are skipped):
    CopyPasteManager.getInstance().setContents(new StringSelection("Other hi\n\n\nKey 1 hi updated"));
    myTable.selectCellAt(0, hiColumn);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(hiDirectory.findChild("other.xml")).isNotNull();
    assertThat(getStringsFileText("values-hi/other.xml")).contains("<string name=\"aa_other\">Other hi</string>");
    assertThat(getStringsFileText("values-hi/strings.xml")).contains("<string name=\"key1\">Key 1 hi updated</string>");

    // A single undo removes the created file and restores values-hi/strings.xml:
    assertThat(undoManager.isUndoAvailable(null)).isTrue();
    assertThat(undoManager.getUndoActionNameAndDescription(null).first).contains("Paste Strings");
    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
    assertThat(hiDirectory.findChild("other.xml")).isNull();
    assertThat(getStringsFileText("values-hi/strings.xml")).isEqualTo(hiStringsBeforePaste);
  }

  /** Sets up a "fr" locale with 2 files, so new translations of the keys of values/extra.xml go into a new values-fr/extra.xml. */
  private void setUpNewFrenchExtraFile() throws Exception {
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Void, Exception>)() -> {
      VirtualFile extraFile = notNull(resourceDirectory.findChild("values")).createChildData(this, "extra.xml");
      VfsUtil.saveText(extraFile, """
        <resources>
            <string name="aa_1">Default 1</string>
            <string name="aa_2">Default 2</string>
            <string name="aa_3">Default 3</string>
        </resources>
        """);
      VirtualFile frCustomFile = notNull(resourceDirectory.findChild("values-fr")).createChildData(this, "custom.xml");
      VfsUtil.saveText(frCustomFile, "<resources><string name=\"ab_custom\">Custom fr</string></resources>");
      return null;
    });
    LocalResourceRepository<VirtualFile> moduleRepository =
      ModuleResourceRepository.createForTest(myFacet, Collections.singletonList(resourceDirectory));
    myTable.setModel(new StringResourceTableModel(Utils.createStringRepository(moduleRepository, getProject()), getProject()));
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(StringResourceTableModel.KEY_COLUMN);
    assertThat(myTable.getValueAt(3, StringResourceTableModel.KEY_COLUMN)).isEqualTo("ab_custom");
  }

  public void testPasteCreatesNoFileWhenExistingFileIsReadOnly() throws Exception {
    setUpNewFrenchExtraFile();
    VirtualFile frCustomFile = notNull(myFixture.findFileInTempDir("res/values-fr/custom.xml"));
    WritingAccessProvider.EP.getPoint(getProject()).registerExtension(new WritingAccessProvider() {
      @Override
      public @NotNull Collection<VirtualFile> requestWriting(@NotNull Collection<? extends VirtualFile> files) {
        return files.contains(frCustomFile) ? Collections.singletonList(frCustomFile) : Collections.emptyList();
      }
    }, getTestRootDisposable());

    // values-fr/custom.xml can't be made writable, so values-fr/extra.xml isn't created either:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nBonjour 2\nBonjour 3\nCustom updated"));
    myTable.selectCellAt(0, findLocaleColumn("fr"));
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    assertThat(notNull(myFixture.findFileInTempDir("res/values-fr")).findChild("extra.xml")).isNull();
    assertThat(getStringsFileText("values-fr/custom.xml")).contains("Custom fr");
    assertThat(UndoManager.getInstance(getProject()).isUndoAvailable(null)).isFalse();
  }

  public void testPasteDeletesCreatedFileWhenDocumentChangesEveryTime() throws Exception {
    setUpNewFrenchExtraFile();
    Document frCustomDocument = notNull(FileDocumentManager.getInstance().getDocument(
      notNull(myFixture.findFileInTempDir("res/values-fr/custom.xml"))));
    insertWhenRequestingWriting(frCustomDocument, Integer.MAX_VALUE);
    FakeJBPopupFactory popupFactory = new FakeJBPopupFactory(getTestRootDisposable());
    ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), JBPopupFactory.class, popupFactory, getTestRootDisposable());

    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nBonjour 2\nBonjour 3\nCustom updated"));
    myTable.selectCellAt(0, findLocaleColumn("fr"));
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    // Nothing is pasted, so the created values-fr/extra.xml is deleted again:
    assertThat(notNull(myFixture.findFileInTempDir("res/values-fr")).findChild("extra.xml")).isNull();
    assertThat(getStringsFileText("values-fr/custom.xml")).doesNotContain("Custom updated");
    assertThat(popupFactory.getBalloonCount()).isEqualTo(1);
  }

  public void testPasteCreatesNewFileOnceForAllItsValues() throws Exception {
    setUpNewFrenchExtraFile();
    VirtualFile frDirectory = notNull(myFixture.findFileInTempDir("res/values-fr"));
    UndoManager undoManager = UndoManager.getInstance(getProject());

    // "fr" has 2 files, so the translations go to a new values-fr/extra.xml named after the file of their default values:
    CopyPasteManager.getInstance().setContents(new StringSelection("Bonjour 1\nBonjour 2\nBonjour 3"));
    myTable.selectCellAt(0, findLocaleColumn("fr"));
    getPasteProvider().performPaste(DataContext.EMPTY_CONTEXT);

    String extraXml = getStringsFileText("values-fr/extra.xml");
    assertThat(extraXml).contains("<string name=\"aa_1\">Bonjour 1</string>");
    assertThat(extraXml).contains("<string name=\"aa_2\">Bonjour 2</string>");
    assertThat(extraXml).contains("<string name=\"aa_3\">Bonjour 3</string>");

    assertThat(undoManager.getUndoActionNameAndDescription(null).first).contains("Paste Strings");
    undoManager.undo(null);
    assertThat(undoManager.isUndoAvailable(null)).isFalse();
    assertThat(frDirectory.findChild("extra.xml")).isNull();
  }

  /** Waits until the table shows {@code value} at {@code row} and {@code column}, which happens once the repository is updated. */
  private void waitForTableValue(int row, int column, @NotNull String value) throws Exception {
    waitForCondition(10, TimeUnit.SECONDS, () -> {
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
      return value.equals(myTable.getValueAt(row, column));
    });
  }

  public void testCopyThenPasteSelectionSpanningFrozenAndScrollableColumns() throws Exception {
    CopyProvider copyProvider = getCopyProvider();
    PasteProvider pasteProvider = getPasteProvider();
    int enColumn = findLocaleColumn("en");
    assertThat(enColumn).isEqualTo(StringResourceTableModel.DEFAULT_VALUE_COLUMN + 1);

    // Copy the default value (in the frozen table) and the "en" value (in the scrollable table) of key2 and key3:
    selectRange(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN, 2, enColumn);
    assertThat(copyProvider.isCopyEnabled(DataContext.EMPTY_CONTEXT)).isTrue();
    copyProvider.performCopy(DataContext.EMPTY_CONTEXT);
    assertThat(CopyPasteManager.getInstance().<String>getContents(DataFlavor.stringFlavor))
      .isEqualTo("Key 2 default\tKey 2 en\nKey 3 default\tKey 3 en");

    // Paste them at key7 and key8:
    assertThat(myTable.getValueAt(5, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key7");
    assertThat(myTable.getValueAt(6, StringResourceTableModel.KEY_COLUMN)).isEqualTo("key8");
    myTable.selectCellAt(5, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    pasteProvider.performPaste(DataContext.EMPTY_CONTEXT);

    waitForTableValue(5, StringResourceTableModel.DEFAULT_VALUE_COLUMN, "Key 2 default");
    waitForTableValue(5, enColumn, "Key 2 en");
    waitForTableValue(6, StringResourceTableModel.DEFAULT_VALUE_COLUMN, "Key 3 default");
    waitForTableValue(6, enColumn, "Key 3 en");
  }

  public void testCopyIsDisabledWithoutSelection() {
    myTable.clearSelection();
    assertThat(getCopyProvider().isCopyEnabled(DataContext.EMPTY_CONTEXT)).isFalse();
  }

  public void testCutCopiesSelectionAndClearsItInOneUndoStep() throws Exception {
    CutProvider cutProvider = getCutProvider();
    UndoManager undoManager = UndoManager.getInstance(getProject());
    int enColumn = findLocaleColumn("en");
    assertThat(enColumn).isEqualTo(StringResourceTableModel.DEFAULT_VALUE_COLUMN + 1);
    String defaultTextBefore = getStringsFileText("values/strings.xml");
    String enTextBefore = getStringsFileText("values-en/strings.xml");

    // Cut the default value (in the frozen table) and the "en" value (in the scrollable table) of key2 and key3:
    selectRange(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN, 2, enColumn);
    assertThat(cutProvider.isCutEnabled(DataContext.EMPTY_CONTEXT)).isTrue();
    cutProvider.performCut(DataContext.EMPTY_CONTEXT);

    assertThat(CopyPasteManager.getInstance().<String>getContents(DataFlavor.stringFlavor))
      .isEqualTo("Key 2 default\tKey 2 en\nKey 3 default\tKey 3 en");
    for (int row = 1; row <= 2; row++) {
      waitForTableValue(row, StringResourceTableModel.DEFAULT_VALUE_COLUMN, "");
      waitForTableValue(row, enColumn, "");
    }

    // A single undo of "Cut Strings" restores all values:
    assertThat(undoManager.getUndoActionNameAndDescription(null).first).contains("Cut Strings");
    undoManager.undo(null);
    assertThat(getStringsFileText("values/strings.xml")).isEqualTo(defaultTextBefore);
    assertThat(getStringsFileText("values-en/strings.xml")).isEqualTo(enTextBefore);
  }

  public void testCutSkipsDoNotTranslateRowsAndIsDumbAware() {
    CutProvider cutProvider = getCutProvider();
    // Cut also works while indexing, like the (DumbAware) Translations Editor:
    assertThat(DumbService.isDumbAware(cutProvider)).isTrue();
    int hiColumn = findLocaleColumn("hi");
    int doNotTranslateRow = findRow("donottranslate_key1");
    assertThat(doNotTranslateRow).isAtLeast(1);
    String doNotTranslateTextBefore = getStringsFileText("values-hi/donottranslate.xml");

    // Only a donottranslate.xml cell: nothing can be cut, so Cut is disabled and keeps the clipboard:
    CopyPasteManager.getInstance().setContents(new StringSelection("unchanged"));
    myTable.selectCellAt(doNotTranslateRow, hiColumn);
    assertThat(cutProvider.isCutEnabled(DataContext.EMPTY_CONTEXT)).isFalse();
    cutProvider.performCut(DataContext.EMPTY_CONTEXT);
    assertThat(CopyPasteManager.getInstance().<String>getContents(DataFlavor.stringFlavor)).isEqualTo("unchanged");

    // With a normal row too, Cut is enabled but leaves the donottranslate.xml string alone:
    selectRange(doNotTranslateRow - 1, hiColumn, doNotTranslateRow, hiColumn);
    assertThat(cutProvider.isCutEnabled(DataContext.EMPTY_CONTEXT)).isTrue();
    cutProvider.performCut(DataContext.EMPTY_CONTEXT);
    assertThat(getStringsFileText("values-hi/donottranslate.xml")).isEqualTo(doNotTranslateTextBefore);
  }

  public void testCutIsDisabledForKeyColumnsAndWhileEditing() {
    CutProvider cutProvider = getCutProvider();
    CopyPasteManager.getInstance().setContents(new StringSelection("unchanged"));
    String defaultTextBefore = getStringsFileText("values/strings.xml");

    // A selection with a key column would delete whole keys:
    selectRange(1, StringResourceTableModel.KEY_COLUMN, 2, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    assertThat(cutProvider.isCutEnabled(DataContext.EMPTY_CONTEXT)).isFalse();

    // Swing's fallback cut binding must not copy the partial sub-table selection either:
    FakeUi ui = new FakeUi(myTable.getScrollPane(), getTestRootDisposable());
    FakeKeyboardFocusManager focusManager = new FakeKeyboardFocusManager(getTestRootDisposable());
    focusManager.setFocusOwner(myTable.getFrozenTable());
    int modifier = SystemInfo.isMac ? KeyEvent.VK_META : KeyEvent.VK_CONTROL;
    ui.keyboard.press(modifier);
    ui.keyboard.pressAndRelease(KeyEvent.VK_X);
    ui.keyboard.release(modifier);
    assertThat(CopyPasteManager.getInstance().<String>getContents(DataFlavor.stringFlavor)).isEqualTo("unchanged");
    assertThat(getStringsFileText("values/strings.xml")).isEqualTo(defaultTextBefore);

    // While editing, the editor's own Cut applies:
    myTable.selectCellAt(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    assertThat(cutProvider.isCutEnabled(DataContext.EMPTY_CONTEXT)).isTrue();
    assertThat(myTable.getFrozenTable().editCellAt(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN)).isTrue();
    try {
      assertThat(PlatformDataKeys.CUT_PROVIDER.getData(DataManager.getInstance().getDataContext(myTable.getFrozenTable()))).isNull();
    }
    finally {
      myTable.getFrozenTable().getCellEditor().cancelCellEditing();
    }
  }

  private @NotNull CutProvider getCutProvider() {
    useProductionDataManager();
    CutProvider cutProvider = PlatformDataKeys.CUT_PROVIDER.getData(DataManager.getInstance().getDataContext(myTable.getFrozenTable()));
    assertNotNull(cutProvider);
    return cutProvider;
  }

  public void testCopyIsDisabledWhileEditing() {
    useProductionDataManager();
    myTable.selectCellAt(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    CopyProvider copyProvider =
      PlatformDataKeys.COPY_PROVIDER.getData(DataManager.getInstance().getDataContext(myTable.getFrozenTable()));
    assertNotNull(copyProvider);
    assertThat(copyProvider.isCopyEnabled(DataContext.EMPTY_CONTEXT)).isTrue();
    CopyPasteManager.getInstance().setContents(new StringSelection("unchanged"));

    assertThat(myTable.getFrozenTable().editCellAt(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN)).isTrue();
    try {
      assertThat(PlatformDataKeys.COPY_PROVIDER.getData(DataManager.getInstance().getDataContext(myTable.getFrozenTable()))).isNull();
      assertThat(copyProvider.isCopyEnabled(DataContext.EMPTY_CONTEXT)).isFalse();
      copyProvider.performCopy(DataContext.EMPTY_CONTEXT);
      assertThat(CopyPasteManager.getInstance().<String>getContents(DataFlavor.stringFlavor)).isEqualTo("unchanged");
    }
    finally {
      myTable.getFrozenTable().getCellEditor().cancelCellEditing();
    }

    // An editor in the scrollable sub table (locale columns) disables copying from either sub table:
    assertThat(copyProvider.isCopyEnabled(DataContext.EMPTY_CONTEXT)).isTrue();
    assertThat(myTable.getScrollableTable().editCellAt(1, 0)).isTrue();
    try {
      assertThat(PlatformDataKeys.COPY_PROVIDER.getData(DataManager.getInstance().getDataContext(myTable.getScrollableTable()))).isNull();
      assertThat(copyProvider.isCopyEnabled(DataContext.EMPTY_CONTEXT)).isFalse();
      copyProvider.performCopy(DataContext.EMPTY_CONTEXT);
      assertThat(CopyPasteManager.getInstance().<String>getContents(DataFlavor.stringFlavor)).isEqualTo("unchanged");
    }
    finally {
      myTable.getScrollableTable().getCellEditor().cancelCellEditing();
    }
  }

  private void useProductionDataManager() {
    if (!myUsesProductionDataManager) {
      HeadlessDataManager.fallbackToProductionDataManager(getTestRootDisposable());
      myUsesProductionDataManager = true;
    }
  }

  private @NotNull CopyProvider getCopyProvider() {
    useProductionDataManager();
    CopyProvider copyProvider = PlatformDataKeys.COPY_PROVIDER.getData(
      DataManager.getInstance().getDataContext(myTable.getScrollableTable()));
    assertNotNull(copyProvider);
    return copyProvider;
  }

  private @NotNull PasteProvider getPasteProvider() {
    useProductionDataManager();
    PasteProvider pasteProvider = PlatformDataKeys.PASTE_PROVIDER.getData(
      DataManager.getInstance().getDataContext(myTable.getFrozenTable()));
    assertNotNull(pasteProvider);
    return pasteProvider;
  }

  private @NotNull StringResourceKey findKeyByName(@NotNull String name) {
    for (StringResourceKey key : myTable.getModel().getKeys()) {
      if (name.equals(key.getName())) {
        return key;
      }
    }
    throw new AssertionError("Key not found: " + name);
  }

  private int findLocaleColumn(@NotNull String languageCode) {
    StringResourceTableModel model = myTable.getModel();
    for (int column = StringResourceTableModel.FIXED_COLUMN_COUNT; column < model.getColumnCount(); column++) {
      if (Locale.create(languageCode).equals(model.getLocale(column))) {
        return column;
      }
    }
    throw new AssertionError("Locale column not found: " + languageCode);
  }

  private @NotNull String getStringsFileText(@NotNull String relativePath) {
    VirtualFile file = notNull(myFixture.findFileInTempDir("res/" + relativePath));
    return notNull(FileDocumentManager.getInstance().getDocument(file)).getText();
  }

  public void testLongBenglaString() {
    // Set the translated text to a long Bangla string:
    String benglaText = "স্পিনার একটি সেট থেকে একটি মান ".repeat(100);
    myTable.getModel().setValueAt(benglaText, 1, 5);

    myPanel.getLoadingPanel().setSize(1200, 2000);
    new FakeUi(myPanel.getLoadingPanel(), getTestRootDisposable());

    TextFieldWithBrowseButton textField = myPanel.myTranslationTextField;
    int width = textField.getWidth();

    // Select the cell with the long string:
    myTable.selectCellAt(1, 5);
    assertThat(textField.getText()).isEqualTo(benglaText);

    // Layout the container of the text field:
    textField.getParent().invalidate();
    textField.getParent().doLayout();

    // The text field should not have grown after assigning the long Bengla text.
    assertThat(textField.getWidth()).isEqualTo(width);
  }

  public void testTranslationsEditorActionGroupsAreRegistered() {
    assertThat(ActionManager.getInstance().getAction(StringResourceViewPanel.TOOLBAR_GROUP_ID)).isInstanceOf(DefaultActionGroup.class);
    assertThat(getChildActionIds(StringResourceViewPanel.CELL_POPUP_GROUP_ID)).containsAllOf(
      "TranslationsEditor.GoToDeclaration",
      "TranslationsEditor.Delete",
      "TranslationsEditor.CopyAllColumns").inOrder();
    assertThat(getChildActionIds(StringResourceViewPanel.LOCALE_HEADER_POPUP_GROUP_ID)).contains("TranslationsEditor.RemoveLocale");
  }

  public void testPopupActionsAreDumbAware() {
    // The Translations Editor works while indexing, and so do its popup menus (none of their actions need indices):
    for (String id : List.of("TranslationsEditor.GoToDeclaration", "TranslationsEditor.Delete", "TranslationsEditor.CopyAllColumns",
                             "TranslationsEditor.RemoveLocale")) {
      assertWithMessage(id).that(DumbService.isDumbAware(ActionManager.getInstance().getAction(id))).isTrue();
    }
  }

  public void testToolbarContainsToolbarGroupBeforeHelpAction() {
    AnAction[] actions = ((DefaultActionGroup)notNull(myPanel.getToolbar()).getActionGroup()).getChildActionsOrStubs();
    int last = actions.length - 1;

    assertThat(actions[last]).isInstanceOf(BrowserHelpAction.class);
    assertThat(actions[last - 1]).isSameAs(ActionManager.getInstance().getAction(StringResourceViewPanel.TOOLBAR_GROUP_ID));
    // The documented place (TranslationDataKeys.TOOLBAR_PLACE), as a literal so that changing it fails here:
    assertThat(notNull(myPanel.getToolbar()).getPlace()).isEqualTo("TranslationsEditorToolbar");
  }

  public void testToolbarDataContextHasNoTranslationDataKeys() {
    useProductionDataManager();
    selectRange(0, StringResourceTableModel.DEFAULT_VALUE_COLUMN, 1, findLocaleColumn("fr"));
    DataContext dataContext = DataManager.getInstance().getDataContext(myPanel.getLoadingPanel());

    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).isNull();
    assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).isNull();
  }

  public void testComponentDataContextProvidesPanelAndTableToActions() {
    useProductionDataManager();
    myTable.selectCellAt(1, getModelColumn(Locale.create("en-rGB")));
    List<String> actionIds = List.of("TranslationsEditor.GoToDeclaration", "TranslationsEditor.Delete", "TranslationsEditor.CopyAllColumns");

    // Keymap shortcuts and Find Action build their data context from the focused component, such as the text fields below the table:
    List<Component> components = List.of(myPanel.getLoadingPanel(), myPanel.myXmlTextField);
    for (Component component : components) {
      DataContext dataContext = DataManager.getInstance().getDataContext(component);
      assertThat(dataContext.getData(PopupDataKeys.PANEL)).isSameAs(myPanel);
      assertThat(dataContext.getData(PopupDataKeys.TABLE)).isSameAs(myTable);
      for (String id : actionIds) {
        assertWithMessage(id).that(update(id, dataContext).getPresentation().isVisible()).isTrue();
      }
    }

    // Go to Declaration opens the declaration of the lead cell while the editor is open:
    AnAction goToDeclaration = ActionManager.getInstance().getAction("TranslationsEditor.GoToDeclaration");
    AnActionEvent goTo = update("TranslationsEditor.GoToDeclaration", DataManager.getInstance().getDataContext(myPanel.myXmlTextField));
    FileEditorManager fileEditorManager = FileEditorManager.getInstance(getProject());
    goToDeclaration.actionPerformed(goTo);
    waitForGoToDeclaration();
    assertThat(Arrays.stream(fileEditorManager.getOpenFiles()).map(file -> file.getParent().getName() + "/" + file.getName()).toList())
      .containsExactly("values-en-rGB/strings.xml");
    for (VirtualFile file : fileEditorManager.getOpenFiles()) {
      fileEditorManager.closeFile(file);
    }

    // ...and does nothing once the editor is closed:
    Disposer.dispose(myPanel);
    goToDeclaration.actionPerformed(goTo);
    waitForGoToDeclaration();
    assertThat(fileEditorManager.getOpenFiles()).isEmpty();
  }

  /**
   * Waits for Go to Declaration, which looks up the declaration in a non-blocking read action and opens it on the EDT.
   */
  private static void waitForGoToDeclaration() {
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
  }

  public void testKeyCellPopupProvidesStringKey() {
    myTable.selectCellAt(1, StringResourceTableModel.KEY_COLUMN);
    DataContext dataContext = myPanel.createCellPopupDataContext(myTable.getFrozenTable());

    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).containsExactly("key2");
    assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).isNull();
  }

  public void testValueCellPopupProvidesStringKeyWithoutLocale() {
    myTable.selectCellAt(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    DataContext dataContext = myPanel.createCellPopupDataContext(myTable.getFrozenTable());

    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).containsExactly("key2");
    assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).isNull();
  }

  public void testCellPopupProvidesKeysAndLocalesOfSelection() {
    int enColumn = findLocaleColumn("en");
    int frColumn = findLocaleColumn("fr");
    String otherLocale = notNull(myTable.getModel().getLocale(enColumn + 1)).qualifier.getFolderSegment();

    // Several rows and several locale columns:
    selectRange(0, enColumn, 2, enColumn + 1);
    DataContext dataContext = createCellPopupDataContext();
    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).containsExactly("key1", "key2", "key3").inOrder();
    assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).containsExactly("en", otherLocale).inOrder();

    // One row and several locale columns:
    selectRange(0, enColumn, 0, enColumn + 1);
    dataContext = createCellPopupDataContext();
    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).containsExactly("key1");
    assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).containsExactly("en", otherLocale).inOrder();

    // Several rows and one locale column:
    selectRange(1, frColumn, 2, frColumn);
    dataContext = createCellPopupDataContext();
    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).containsExactly("key2", "key3").inOrder();
    assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).containsExactly("fr");

    // Key and default value columns only: all locales.
    selectRange(1, StringResourceTableModel.KEY_COLUMN, 2, StringResourceTableModel.DEFAULT_VALUE_COLUMN);
    dataContext = createCellPopupDataContext();
    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).containsExactly("key2", "key3").inOrder();
    assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).isNull();
  }

  public void testCellPopupProvidesKeysInViewOrderOfSortedTable() {
    myTable.getFrozenTable().getRowSorter().toggleSortOrder(StringResourceTableModel.KEY_COLUMN);
    assertThat(myTable.getColumnAt(StringResourceTableModel.KEY_COLUMN).subList(0, 3)).containsExactly("donottranslate_key1",
                                                                                                         "donottranslate_key2",
                                                                                                         "key1").inOrder();

    selectRange(0, StringResourceTableModel.KEY_COLUMN, 2, StringResourceTableModel.KEY_COLUMN);
    DataContext dataContext = createCellPopupDataContext();
    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS))
      .containsExactly("donottranslate_key1", "donottranslate_key2", "key1").inOrder();
  }

  public void testTableProvidesKeysAndLocalesOfSelection() {
    useProductionDataManager();
    int frColumn = findLocaleColumn("fr");
    selectRange(1, StringResourceTableModel.DEFAULT_VALUE_COLUMN, 2, frColumn);

    for (JTable table : List.of(myTable.getFrozenTable(), myTable.getScrollableTable())) {
      DataContext dataContext = DataManager.getInstance().getDataContext(table);
      assertThat(dataContext.getData(PlatformCoreDataKeys.MODULE)).isEqualTo(myFacet.getModule());
      assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).containsExactly("key2", "key3").inOrder();
      assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).hasSize(frColumn - StringResourceTableModel.DEFAULT_VALUE_COLUMN);
      assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).contains("fr");
    }

    myTable.clearSelection();
    DataContext dataContext = DataManager.getInstance().getDataContext(myTable.getScrollableTable());
    assertThat(dataContext.getData(PlatformCoreDataKeys.MODULE)).isEqualTo(myFacet.getModule());
    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).isNull();
  }

  public void testLocaleHeaderPopupProvidesLocale() {
    int column = getModelColumn(Locale.create("en-rGB"));
    DataContext dataContext = myPanel.createLocaleHeaderPopupDataContext(myTable.getScrollableTable().getTableHeader(), column);

    assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).containsExactly("en-rGB");
    assertThat(dataContext.getData(TranslationDataKeys.KEY_STRING_KEYS)).isNull();

    // The header of one of several selected locale columns: the same locales that "Remove N Locales" removes.
    int enColumn = findLocaleColumn("en");
    selectRange(0, enColumn, 1, enColumn + 2);
    dataContext = myPanel.createLocaleHeaderPopupDataContext(myTable.getScrollableTable().getTableHeader(), enColumn + 1);
    List<String> expected = myPanel.getHeaderPopupLocales(enColumn + 1).stream().map(locale -> locale.qualifier.getFolderSegment()).toList();
    assertThat(expected).hasSize(3);
    assertThat(dataContext.getData(TranslationDataKeys.KEY_LOCALES)).containsExactlyElementsIn(expected).inOrder();
    assertThat(update("TranslationsEditor.RemoveLocale", dataContext).getPresentation().getText()).isEqualTo("Remove 3 Locales");
  }

  public void testCellPopupActions() {
    // Key cell: "Go to Declaration" navigates to the default value; "Delete" deletes keys.
    myTable.selectCellAt(1, StringResourceTableModel.KEY_COLUMN);
    DataContext dataContext = myPanel.createCellPopupDataContext(myTable.getFrozenTable());

    assertThat(update("TranslationsEditor.GoToDeclaration", dataContext).getPresentation().isVisible()).isTrue();
    AnActionEvent delete = update("TranslationsEditor.Delete", dataContext);
    assertThat(delete.getPresentation().isVisible()).isTrue();
    assertThat(delete.getPresentation().getText()).isEqualTo("Delete Key(s)");
    AnActionEvent copy = update("TranslationsEditor.CopyAllColumns", dataContext);
    assertThat(copy.getPresentation().isVisible()).isTrue();
    assertThat(copy.getPresentation().getText()).isEqualTo("Copy All Columns");

    // Translation cell with a value: "Delete" deletes strings.
    int column = getModelColumn(Locale.create("en-rGB"));
    myTable.selectCellAt(1, column);
    dataContext = myPanel.createCellPopupDataContext(myTable.getScrollableTable());

    assertThat(update("TranslationsEditor.GoToDeclaration", dataContext).getPresentation().isVisible()).isTrue();
    delete = update("TranslationsEditor.Delete", dataContext);
    assertThat(delete.getPresentation().isVisible()).isTrue();
    assertThat(delete.getPresentation().getText()).isEqualTo("Delete String(s)");

    // Missing translation: neither "Go to Declaration" nor "Delete" is visible.
    myTable.selectCellAt(2, column);
    dataContext = myPanel.createCellPopupDataContext(myTable.getScrollableTable());

    assertThat(update("TranslationsEditor.GoToDeclaration", dataContext).getPresentation().isVisible()).isFalse();
    assertThat(update("TranslationsEditor.Delete", dataContext).getPresentation().isVisible()).isFalse();
  }

  public void testLocaleHeaderPopupActions() {
    int column = getModelColumn(Locale.create("en-rGB"));
    DataContext dataContext = myPanel.createLocaleHeaderPopupDataContext(myTable.getScrollableTable().getTableHeader(), column);

    AnActionEvent removeLocale = update("TranslationsEditor.RemoveLocale", dataContext);
    assertThat(removeLocale.getPresentation().isVisible()).isTrue();
    assertThat(removeLocale.getPresentation().getText()).isEqualTo("Remove Locale");

    dataContext = myPanel.createLocaleHeaderPopupDataContext(myTable.getFrozenTable().getTableHeader(), StringResourceTableModel.KEY_COLUMN);
    assertThat(update("TranslationsEditor.RemoveLocale", dataContext).getPresentation().isVisible()).isFalse();
  }

  public void testRemoveLocaleActionRemovesLocale() {
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    int column = getModelColumn(Locale.create("en-rGB"));
    DataContext dataContext = myPanel.createLocaleHeaderPopupDataContext(myTable.getScrollableTable().getTableHeader(), column);

    AnActionEvent event = update("TranslationsEditor.RemoveLocale", dataContext);
    ActionManager.getInstance().getAction("TranslationsEditor.RemoveLocale").actionPerformed(event);
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

    assertThat(resourceDirectory.findChild("values-en-rGB")).isNull();
    assertThat(resourceDirectory.findChild("values-fr")).isNotNull();
    assertThat(resourceDirectory.findChild("values-en")).isNotNull();
    assertThat(resourceDirectory.findChild("values")).isNotNull();
    assertThat(myTable.getModel().getData().getLocaleList()).doesNotContain(Locale.create("en-rGB"));
    assertThat(myTable.getModel().getData().getLocaleList()).contains(Locale.create("fr"));
  }

  public void testRemoveLocalesActionHasNoEffectIfPanelIsDisposedDuringConfirmation() {
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    List<String> foldersBefore = Arrays.stream(resourceDirectory.getChildren()).map(VirtualFile::getName).sorted().toList();
    int enColumn = findLocaleColumn("en");
    selectRange(0, enColumn, 1, enColumn + 2);
    DataContext dataContext = myPanel.createLocaleHeaderPopupDataContext(myTable.getScrollableTable().getTableHeader(), enColumn + 1);
    AnActionEvent event = update("TranslationsEditor.RemoveLocale", dataContext);
    assertThat(event.getPresentation().getText()).isEqualTo("Remove 3 Locales");

    // The editor is closed while the modal confirmation is open, and then the user confirms the removal.
    TestDialog oldDialog = TestDialogManager.setTestDialog(message -> {
      Disposer.dispose(myPanel);
      return Messages.YES;
    });
    try {
      ActionManager.getInstance().getAction("TranslationsEditor.RemoveLocale").actionPerformed(event);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }
    finally {
      TestDialogManager.setTestDialog(oldDialog);
    }

    assertThat(Disposer.isDisposed(myPanel)).isTrue();
    assertThat(Arrays.stream(resourceDirectory.getChildren()).map(VirtualFile::getName).sorted().toList()).isEqualTo(foldersBefore);
  }

  public void testRemoveLocaleActionWithoutLocaleHasNoEffect() {
    VirtualFile resourceDirectory = myRepository.getResourceDirs().iterator().next();
    List<String> foldersBefore = Arrays.stream(resourceDirectory.getChildren()).map(VirtualFile::getName).sorted().toList();
    int columnCountBefore = myTable.getModel().getColumnCount();
    AnAction action = ActionManager.getInstance().getAction("TranslationsEditor.RemoveLocale");

    // Header of the key column: no locale.
    DataContext dataContext =
      myPanel.createLocaleHeaderPopupDataContext(myTable.getFrozenTable().getTableHeader(), StringResourceTableModel.KEY_COLUMN);
    action.actionPerformed(TestActionEvent.createTestEvent(action, dataContext));
    // No popup data at all.
    action.actionPerformed(TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT));
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

    assertThat(Arrays.stream(resourceDirectory.getChildren()).map(VirtualFile::getName).sorted().toList()).isEqualTo(foldersBefore);
    assertThat(myTable.getModel().getColumnCount()).isEqualTo(columnCountBefore);
  }

  private static @NotNull List<String> getChildActionIds(@NotNull String groupId) {
    ActionManager actionManager = ActionManager.getInstance();
    AnAction group = actionManager.getAction(groupId);
    assertThat(group).isInstanceOf(DefaultActionGroup.class);
    return Arrays.stream(((DefaultActionGroup)group).getChildActionsOrStubs()).map(actionManager::getId).toList();
  }

  private static @NotNull AnActionEvent update(@NotNull String actionId, @NotNull DataContext dataContext) {
    AnAction action = ActionManager.getInstance().getAction(actionId);
    AnActionEvent event = TestActionEvent.createTestEvent(action, dataContext);
    action.update(event);
    return event;
  }

  private int getModelColumn(@NotNull Locale locale) {
    StringResourceTableModel model = myTable.getModel();
    for (int column = StringResourceTableModel.FIXED_COLUMN_COUNT; column < model.getColumnCount(); column++) {
      if (locale.equals(model.getLocale(column))) {
        return column;
      }
    }
    throw new AssertionError("No column for " + locale);
  }

  @Nullable
  private AnAction getFocusedActionButton() {
    KeyboardFocusManager focusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    Component[] toolbarButtons = notNull(myPanel.getToolbar()).getComponent().getComponents();
    for (int i=0; i<toolbarButtons.length; i++) {
      if (SwingUtilities.isDescendingFrom(focusManager.getFocusOwner(), toolbarButtons[i])) {
        return myPanel.getToolbar().getActions().get(i);
      }
    }
    return null;
  }

  @NotNull
  private <T> T notNull(@Nullable T e) {
    if (e == null) {
      throw new RuntimeException("Expected to be non null");
    }
    return e;
  }

  private void clickCell(@NotNull FakeUi ui, int row, int column) {
    JTable table = myPanel.getTable().getFrozenTable();
    if (column >= table.getColumnCount()) {
      column -= table.getColumnCount();
      table = myPanel.getTable().getScrollableTable();
    }
    Rectangle bounds = table.getCellRect(row, column, false);
    bounds = SwingUtilities.convertRectangle(table, bounds, myPanel.getLoadingPanel());
    ui.mouse.click((int)bounds.getCenterX(), (int)bounds.getCenterY());
  }
}
