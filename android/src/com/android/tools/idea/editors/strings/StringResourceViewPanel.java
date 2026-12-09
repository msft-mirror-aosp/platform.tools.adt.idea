/*
 * Copyright (C) 2014 The Android Open Source Project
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

import static com.android.tools.idea.editors.strings.table.StringResourceTableModel.DEFAULT_VALUE_COLUMN;
import static com.android.tools.idea.editors.strings.table.StringResourceTableModel.KEY_COLUMN;

import com.android.ide.common.resources.Locale;
import com.android.ide.common.resources.ResourceItem;
import com.android.ide.common.resources.escape.xml.CharacterDataEscaper;
import com.android.resources.ResourceType;
import com.android.tools.adtui.util.ActionToolbarUtil;
import com.android.tools.idea.actions.BrowserHelpAction;
import com.android.tools.idea.editors.strings.action.AddKeyAction;
import com.android.tools.idea.editors.strings.action.AddLocaleAction;
import com.android.tools.idea.editors.strings.action.FilterKeysAction;
import com.android.tools.idea.editors.strings.action.FilterLocalesAction;
import com.android.tools.idea.editors.strings.action.ReloadStringResourcesAction;
import com.android.tools.idea.editors.strings.action.RemoveKeysAction;
import com.android.tools.idea.editors.strings.action.TranslationsEditorPasteAction;
import com.android.tools.idea.editors.strings.model.StringResourceKey;
import com.android.tools.idea.editors.strings.table.BatchCellEdit;
import com.android.tools.idea.editors.strings.table.FrozenColumnTableEvent;
import com.android.tools.idea.editors.strings.table.FrozenColumnTableListener;
import com.android.tools.idea.editors.strings.table.StringResourceTable;
import com.android.tools.idea.editors.strings.table.StringResourceTableModel;
import com.android.tools.idea.res.IdeResourceNameValidator;
import com.android.tools.idea.res.StringResourceWriter;
import com.google.common.annotations.VisibleForTesting;
import com.intellij.ide.DataManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionPopupMenu;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CustomizedDataContext;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.DataSink;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.actionSystem.UiDataProvider;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBLoadingPanel;
import com.intellij.ui.components.JBPanel;
import com.intellij.util.ui.JBUI;
import icons.StudioIcons;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.GroupLayout;
import javax.swing.GroupLayout.Group;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.LayoutFocusTraversalPolicy;
import javax.swing.SwingConstants;
import javax.swing.text.JTextComponent;
import org.jetbrains.android.facet.AndroidFacet;
import org.jetbrains.android.util.AndroidBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

public class StringResourceViewPanel implements Disposable {
  static final String TOOLBAR_GROUP_ID = TranslationDataKeys.TOOLBAR_GROUP_ID;
  static final String CELL_POPUP_GROUP_ID = TranslationDataKeys.CELL_POPUP_GROUP_ID;
  static final String LOCALE_HEADER_POPUP_GROUP_ID = TranslationDataKeys.LOCALE_HEADER_POPUP_GROUP_ID;

  static final String CELL_POPUP_PLACE = ActionPlaces.getPopupPlace("TranslationsEditorCell");
  static final String LOCALE_HEADER_POPUP_PLACE = ActionPlaces.getPopupPlace("TranslationsEditorLocaleHeader");
  static final String TOOLBAR_PLACE = TranslationDataKeys.TOOLBAR_PLACE;

  private final AndroidFacet myFacet;

  private StringResourceTable myTable;
  private @Nullable ActionToolbar myToolbar;
  private @Nullable Component myToolbarComponent;
  private @Nullable Component myScrollPane;
  private final @NotNull JComponent myXmlLabel;
  @VisibleForTesting final JTextComponent myXmlTextField;
  private final @NotNull Component myKeyLabel;
  private JTextComponent myKeyTextField;
  private final @NotNull Component myDefaultValueLabel;

  @VisibleForTesting
  TextFieldWithBrowseButton myDefaultValueTextField;

  private final @NotNull Component myTranslationLabel;
  @VisibleForTesting TextFieldWithBrowseButton myTranslationTextField;
  private @Nullable Container myPanel;
  private final @NotNull JBLoadingPanel myLoadingPanel;

  private final IdeResourceNameValidator myKeyNameValidator;
  private final Supplier<StringResourceWriter> myStringResourceWriterFactory;
  private volatile boolean myDisposed;

  @VisibleForTesting
  StringResourceViewPanel(
    @NotNull AndroidFacet facet,
    @NotNull Disposable parentDisposable,
    @NotNull Supplier<StringResourceWriter> stringResourceWriterFactory
  ) {
    myFacet = facet;
    myStringResourceWriterFactory = stringResourceWriterFactory;
    myKeyNameValidator = IdeResourceNameValidator.forResourceName(ResourceType.STRING);
    Disposer.register(parentDisposable, this);

    initTable();
    initToolbar();

    myXmlLabel = new JBLabel("XML:", SwingConstants.RIGHT);
    myXmlTextField = new MinimumWidthTextField();
    myXmlTextField.setEnabled(false);
    myXmlTextField.setName("xmlTextField");

    myKeyLabel = new JBLabel("Key:", SwingConstants.RIGHT);
    initKeyTextField();
    myDefaultValueLabel = new JBLabel("Default value:", SwingConstants.RIGHT);
    initDefaultValueTextField();
    myTranslationLabel = new JBLabel("Translation:", SwingConstants.RIGHT);
    initTranslationTextField();
    initPanel();

    myLoadingPanel = new ModuleLoadingPanel();
    myLoadingPanel.setLoadingText("Loading string resource data");
    myLoadingPanel.setName("translationsEditor");
    myLoadingPanel.add(myPanel);
    myLoadingPanel.startLoading();
    myLoadingPanel.setFocusCycleRoot(true);
    myLoadingPanel.setFocusTraversalPolicy(new LayoutFocusTraversalPolicy() {
      // Make the 2 tables feel like a single control by only transferring focus to 1 of them:
      public Component getComponentBefore(@NotNull Container container, @NotNull Component component) {
        Component before = super.getComponentBefore(container, component);
        return myTable.skipTransferTo(before, component) ? super.getComponentBefore(container, before) : before;
      }

      public Component getComponentAfter(@NotNull Container container, @NotNull Component component) {
        Component after = super.getComponentAfter(container, component);
        return myTable.skipTransferTo(after, component) ? super.getComponentAfter(container, after) : after;
      }
    });
    myToolbar.setTargetComponent(myLoadingPanel);

    if (!ApplicationManager.getApplication().isUnitTestMode()) {
      new ResourceLoadingTask(this).queue();
    }
  }

  /**
   * Add listeners to update the fixed fields.
   */
  public void addUpdateListenerToNewStringResourceModel() {
    // Each of the listeners below will be converted to delegate listeners on the new StringResourceModel.
    // There is no need to remove these listeners since we are throwing the model away on the next model update.
    myTable.getFrozenTable().getModel().addTableModelListener(e -> updateViewPanel());
    myTable.getScrollableTable().getModel().addTableModelListener(e -> updateViewPanel());
  }

  public Project getProject() {
    return myFacet.getModule().getProject();
  }

  public void stopLoading() {
    myLoadingPanel.stopLoading();
    if (myToolbar != null) {
      ActionToolbarUtil.makeToolbarNavigable(myToolbar);
    }
  }

  StringResourceViewPanel(
    @NotNull AndroidFacet facet,
    @NotNull Disposable parentDisposable
  ) {
    this(facet, parentDisposable, () -> StringResourceWriter.INSTANCE);
  }

  /**
   * Deletes the currently selected keys (if any).
   */
  public void deleteSelectedKeys() {
    int modelColumn = myTable.getSelectedModelColumnIndex();
    if (modelColumn < 0) return; // No column selected

    int[] selectedRows = myTable.getSelectedModelRows();
    if (selectedRows.length < 1) return;

    StringResourceTableModel model = myTable.getModel();
    List<ResourceItem> items = Arrays.stream(selectedRows)
      .boxed()
      .flatMap((selectedRow) -> model.getRepository().getItems(model.getKey(selectedRow)).stream())
      .toList();
    myStringResourceWriterFactory.get().safeDelete(getProject(), items, this::reloadData);
  }

  /**
   * Deletes the currently selected translations or keys. If any selected column is part of the key definition (Key,
   * Resource Folder or Untranslatable), the full keys of the selected rows will be removed. If only string values are
   * selected, all selected values (all selected rows times all selected columns) will be removed in one undo step.
   */
  public void deleteStrings() {
    if (!myTable.hasSelectedCell()) {
      return;
    }

    if (isKeyColumnSelected(myTable)) {
      deleteSelectedKeys();
      return;
    }

    List<BatchCellEdit.CellEdit> edits = myTable.getSelectedModelCells().stream()
      .map(cell -> new BatchCellEdit.CellEdit(cell.row(), cell.column(), ""))
      .toList();
    if (edits.isEmpty()) return;

    myTable.applyCellEdits(edits, AndroidBundle.message("translations.editor.delete.strings"));
  }

  /** Returns whether any selected column is part of the key definition (Key, Resource Folder or Untranslatable). */
  static boolean isKeyColumnSelected(@NotNull StringResourceTable table) {
    return Arrays.stream(table.getSelectedModelColumns()).anyMatch(column -> !StringResourceTableModel.isStringValueColumn(column));
  }

  @Override
  public void dispose() {
    myDisposed = true;
  }

  boolean isDisposed() {
    return myDisposed;
  }

  private void initTable() {
    myTable = new StringResourceTable();

    myTable.putInActionMap("delete", new AbstractAction() {
      @Override
      public void actionPerformed(@Nullable ActionEvent event) {
        deleteStrings();
      }
    });
    myTable.addFrozenColumnTableListener(new CellSelectionListener());
    myTable.addFrozenColumnTableListener(new RemoveLocaleMouseListener(this));

    myTable.addFrozenColumnTableListener(new FrozenColumnTableListener() {
      @Override
      public void cellPopupTriggered(@NotNull FrozenColumnTableEvent event) {
        showCellPopupMenu(event);
      }
    });

    myScrollPane = myTable.getScrollPane();
  }

  private void showCellPopupMenu(@NotNull FrozenColumnTableEvent event) {
    Component component = event.getSubcomponent();
    ActionPopupMenu menu = createCellPopupMenu(component, event.getViewRowIndex(), event.getViewColumnIndex());
    if (menu == null) {
      return;
    }

    Point point = event.getPoint();
    menu.getComponent().show(component, point.x, point.y);
  }

  /**
   * Returns the {@link #CELL_POPUP_GROUP_ID} popup menu for a right-click on the cell at the given view coordinates (see
   * {@link #prepareCellPopup}), or null if no menu should be shown.
   */
  @VisibleForTesting
  @Nullable ActionPopupMenu createCellPopupMenu(@NotNull Component component, int viewRow, int viewColumn) {
    DataContext dataContext = prepareCellPopup(component, viewRow, viewColumn);
    if (dataContext == null) {
      return null;
    }
    return createPopupMenu(CELL_POPUP_GROUP_ID, CELL_POPUP_PLACE, dataContext);
  }

  /**
   * Returns the {@link #LOCALE_HEADER_POPUP_GROUP_ID} popup menu for a right-click on the header of the column at the given model index
   * (see {@link #createLocaleHeaderPopupDataContext}), or null if no menu should be shown (the header isn't a locale column).
   */
  @Nullable ActionPopupMenu createLocaleHeaderPopupMenu(@NotNull Component component, int modelColumn) {
    if (getHeaderPopupLocales(modelColumn).isEmpty()) {
      return null;
    }
    return createPopupMenu(LOCALE_HEADER_POPUP_GROUP_ID, LOCALE_HEADER_POPUP_PLACE,
                           createLocaleHeaderPopupDataContext(component, modelColumn));
  }

  private static @Nullable ActionPopupMenu createPopupMenu(@NotNull String groupId, @NotNull String place,
                                                          @NotNull DataContext dataContext) {
    ActionManager actionManager = ActionManager.getInstance();
    if (!(actionManager.getAction(groupId) instanceof ActionGroup group)) {
      return null;
    }

    ActionPopupMenu menu = actionManager.createActionPopupMenu(place, group);
    menu.setDataContext(() -> dataContext);
    return menu;
  }

  /**
   * Prepares the popup menu for a right-click on the cell at the given view coordinates: selects that cell if nothing is selected, and
   * returns the {@link DataContext} of the popup menu, or null if no menu should be shown (the click is outside of the cells).
   */
  @VisibleForTesting
  @Nullable DataContext prepareCellPopup(@NotNull Component component, int viewRow, int viewColumn) {
    if (viewRow < 0 || viewColumn < 0) {
      return null;
    }

    // nothing is selected, select cell under mouse
    if (!myTable.hasSelectedCell()) {
      myTable.selectCellAt(viewRow, viewColumn);
    }

    return createCellPopupDataContext(component);
  }

  /**
   * Returns the {@link DataContext} of the cell popup menu. It provides the {@link TranslationDataKeys} of the selection (see
   * {@link StringResourceTable#provideTranslationData}), which all its actions act on, so callers must select the right-clicked cell first
   * if nothing is selected (see {@link #prepareCellPopup}).
   */
  @VisibleForTesting
  @NotNull DataContext createCellPopupDataContext(@NotNull Component component) {
    int[] rows = myTable.getSelectedModelRows();
    int[] columns = myTable.getSelectedModelColumns();
    return createPopupDataContext(component, sink -> myTable.provideTranslationData(sink, rows, columns));
  }

  /**
   * Returns the {@link DataContext} of the popup menu for the header of the column at the given model index. A popup menu on a locale
   * column header provides the locales it applies to (see {@link #getHeaderPopupLocales}) as {@link TranslationDataKeys#KEY_LOCALES}.
   */
  @VisibleForTesting
  @NotNull DataContext createLocaleHeaderPopupDataContext(@NotNull Component component, int modelColumn) {
    List<Locale> locales = getHeaderPopupLocales(modelColumn);
    List<String> qualifiers = locales.stream().map(locale -> locale.qualifier.getFolderSegment()).toList();
    return createPopupDataContext(component, sink -> {
      sink.set(PopupDataKeys.LOCALES, locales);
      if (!qualifiers.isEmpty()) {
        sink.set(TranslationDataKeys.KEY_LOCALES, qualifiers);
      }
    });
  }

  /**
   * Returns the locales that the actions of a popup menu on the header of the column at {@code modelColumn} apply to: all selected locale
   * columns if the header is one of them, or else the header's locale, or nothing if the header isn't a locale column. This depends on the
   * current selection, which is cleared once {@link #reloadData()} replaces the table model.
   */
  @NotNull List<Locale> getHeaderPopupLocales(int modelColumn) {
    StringResourceTableModel model = myTable.getModel();
    if (modelColumn < 0 || modelColumn >= model.getColumnCount()) {
      return List.of();
    }
    Locale locale = model.getLocale(modelColumn);
    if (locale == null) {
      return List.of();
    }
    int[] selectedColumns = myTable.getSelectedModelColumns();
    if (!myTable.hasSelectedCell() || Arrays.stream(selectedColumns).noneMatch(column -> column == modelColumn)) {
      return List.of(locale);
    }
    return Arrays.stream(selectedColumns).mapToObj(model::getLocale).filter(Objects::nonNull).toList();
  }

  private @NotNull DataContext createPopupDataContext(@NotNull Component component, @NotNull Consumer<DataSink> translationData) {
    return CustomizedDataContext.withSnapshot(DataManager.getInstance().getDataContext(component), sink -> {
      sink.set(PopupDataKeys.PANEL, this);
      sink.set(PopupDataKeys.TABLE, myTable);
      translationData.accept(sink);
    });
  }

  private void initToolbar() {
    DefaultActionGroup group = new DefaultActionGroup();
    group.add(new AddKeyAction());
    group.add(new RemoveKeysAction());
    group.add(new AddLocaleAction());
    group.add(new FilterKeysAction());
    group.add(new FilterLocalesAction());
    group.add(new ReloadStringResourcesAction());
    AnAction toolbarGroup = ActionManager.getInstance().getAction(TOOLBAR_GROUP_ID);
    if (toolbarGroup != null) {
      group.add(toolbarGroup);
    }
    group.add(new BrowserHelpAction("Translations editor", "https://developer.android.com/r/studio-ui/translations-editor.html"));

    ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar(TOOLBAR_PLACE, group, true);

    myToolbar = toolbar;
    myToolbarComponent = toolbar.getComponent();
    myToolbarComponent.setName("toolbar");
  }

  private void initKeyTextField() {
    myKeyTextField = new TranslationsEditorTextField(myTable, () -> KEY_COLUMN, myKeyNameValidator::getErrorText);
    myKeyTextField.setEnabled(false);
    myKeyTextField.setName("keyTextField");
  }

  private void initDefaultValueTextField() {
    JTextField textField = new TranslationsEditorTextField(myTable, () -> DEFAULT_VALUE_COLUMN, this::validateValue);
    new TranslationsEditorPasteAction().registerCustomShortcutSet(textField, this);

    myDefaultValueTextField = new TextFieldWithBrowseButton(textField, new ShowMultilineActionListener(), this);

    myDefaultValueTextField.setButtonIcon(StudioIcons.Common.EDIT);
    myDefaultValueTextField.setEnabled(false);
    myDefaultValueTextField.setName("defaultValueTextField");
  }

  private void initTranslationTextField() {
    JTextField textField = new TranslationsEditorTextField(myTable, myTable::getSelectedModelColumnIndex, this::validateValue);
    new TranslationsEditorPasteAction().registerCustomShortcutSet(textField, this);

    myTranslationTextField = new TextFieldWithBrowseButton(textField, new ShowMultilineActionListener(), this);

    myTranslationTextField.setButtonIcon(StudioIcons.Common.EDIT);
    myTranslationTextField.setEnabled(false);
    myTranslationTextField.setName("translationTextField");
  }

  private String validateValue(@NotNull String value) {
    try {
      CharacterDataEscaper.escape(value);
      return null;
    }
    catch (IllegalArgumentException ignore) {
      return "Invalid value";
    }
  }

  private void initPanel() {
    myPanel = new JBPanel<>();
    GroupLayout layout = new GroupLayout(myPanel);

    layout.linkSize(SwingConstants.HORIZONTAL, myXmlLabel, myKeyLabel, myDefaultValueLabel, myTranslationLabel);
    layout.linkSize(SwingConstants.VERTICAL, myXmlLabel, myXmlTextField);
    layout.linkSize(SwingConstants.VERTICAL, myKeyLabel, myKeyTextField);
    layout.linkSize(SwingConstants.VERTICAL, myDefaultValueLabel, myDefaultValueTextField);
    layout.linkSize(SwingConstants.VERTICAL, myTranslationLabel, myTranslationTextField);

    int leadingGap = JBUI.scale(8);
    Group horizontalGroup = layout.createParallelGroup()
      .addComponent(myToolbarComponent)
      .addComponent(myScrollPane)
      .addGroup(layout.createSequentialGroup()
                  .addGap(leadingGap)
                  .addComponent(myXmlLabel, GroupLayout.PREFERRED_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE)
                  .addComponent(myXmlTextField))
      .addGroup(layout.createSequentialGroup()
                  .addGap(leadingGap)
                  .addComponent(myKeyLabel, GroupLayout.PREFERRED_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE)
                  .addComponent(myKeyTextField))
      .addGroup(layout.createSequentialGroup()
                  .addGap(leadingGap)
                  .addComponent(myDefaultValueLabel, GroupLayout.PREFERRED_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE)
                  .addComponent(myDefaultValueTextField))
      .addGroup(layout.createSequentialGroup()
                  .addGap(leadingGap)
                  .addComponent(myTranslationLabel, GroupLayout.PREFERRED_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE)
                  .addComponent(myTranslationTextField));

    Group verticalGroup = layout.createSequentialGroup()
      .addComponent(myToolbarComponent, GroupLayout.PREFERRED_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE)
      .addComponent(myScrollPane)
      .addGroup(layout.createParallelGroup()
                  .addComponent(myXmlLabel)
                  .addComponent(myXmlTextField, GroupLayout.PREFERRED_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE))
      .addGroup(layout.createParallelGroup()
                  .addComponent(myKeyLabel)
                  .addComponent(myKeyTextField, GroupLayout.PREFERRED_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE))
      .addGroup(layout.createParallelGroup()
                  .addComponent(myDefaultValueLabel)
                  .addComponent(myDefaultValueTextField, GroupLayout.PREFERRED_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE))
      .addGroup(layout.createParallelGroup()
                  .addComponent(myTranslationLabel)
                  .addComponent(myTranslationTextField, GroupLayout.PREFERRED_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE));

    layout.setHorizontalGroup(horizontalGroup);
    layout.setVerticalGroup(verticalGroup);

    myPanel.setLayout(layout);
  }

  /** Returns the writer that the actions of the panel change the string resources with. */
  @NotNull
  StringResourceWriter getStringResourceWriter() {
    return myStringResourceWriterFactory.get();
  }

  public void reloadData() {
    myLoadingPanel.setLoadingText("Updating string resource data");
    myLoadingPanel.startLoading();

    new ResourceLoadingTask(this).queue();
  }

  @NotNull
  public AndroidFacet getFacet() {
    return myFacet;
  }

  @NotNull
  JBLoadingPanel getLoadingPanel() {
    return myLoadingPanel;
  }

  /**
   * The loading panel, which provides the module, panel, and table of the editor to actions of the toolbar, popups, Find Action, and
   * keymap shortcuts. {@link StringResourceEditor} provides the module too, for data contexts built from the editor instead of the
   * component tree, so keep both in sync.
   */
  private final class ModuleLoadingPanel extends JBLoadingPanel implements UiDataProvider {
    private ModuleLoadingPanel() {
      super(new BorderLayout(), StringResourceViewPanel.this, 200);
    }

    @Override
    public void uiDataSnapshot(@NotNull DataSink sink) {
      if (myDisposed || myFacet.isDisposed()) {
        return;
      }
      sink.set(PlatformCoreDataKeys.MODULE, myFacet.getModule());
      sink.set(PopupDataKeys.PANEL, StringResourceViewPanel.this);
      if (myTable != null) {
        sink.set(PopupDataKeys.TABLE, myTable);
      }
    }
  }

  @NotNull
  public StringResourceTable getTable() {
    return myTable;
  }

  @NotNull
  JComponent getPreferredFocusedComponent() {
    return myTable.getScrollableTable();
  }

  @Nullable
  @TestOnly
  public ActionToolbar getToolbar() {
    return myToolbar;
  }

  private final class CellSelectionListener implements FrozenColumnTableListener {
    @Override
    public void selectedCellChanged() {
      updateViewPanel();
    }
  }

  private void updateViewPanel() {
    if (!myTable.hasSelectedCell()) {
      setTextAndEditable(myXmlTextField, "", false);
      setTextAndEditable(myKeyTextField, "", false);
      setTextAndEditable(myDefaultValueTextField.getTextField(), "", false);
      setTextAndEditable(myTranslationTextField.getTextField(), "", false);
      myDefaultValueTextField.setButtonEnabled(false);
      myTranslationTextField.setButtonEnabled(false);
      return;
    }

    myXmlTextField.setEnabled(true);
    myKeyTextField.setEnabled(true);
    myDefaultValueTextField.setEnabled(true);
    myTranslationTextField.setEnabled(true);
    StringResourceTableModel model = myTable.getModel();

    int row = myTable.getSelectedModelRowIndex();
    int column = myTable.getSelectedModelColumnIndex();
    Locale locale = model.getLocale(column);

    StringResourceKey key = model.getKey(row);
    StringResourceData data = model.getData();
    if (data == null) {
      setTextAndEditable(myXmlTextField, "", false);
    }
    else {
      setTextAndEditable(myXmlTextField, data.getStringResource(key).getTagText(locale), false);
    }
    setTextAndEditable(myKeyTextField, key.getName(), true);

    String defaultValue = (String)model.getValueAt(row, DEFAULT_VALUE_COLUMN);
    boolean defaultValueEditable = isValueEditableInline(defaultValue); // don't allow editing multiline chars in a text field
    setTextAndEditable(myDefaultValueTextField.getTextField(), defaultValue, defaultValueEditable);
    myDefaultValueTextField.setButtonEnabled(true);

    boolean translationEditable = false;
    String translation = "";
    if (locale != null) {
      translation = (String)model.getValueAt(row, column);
      translationEditable = isValueEditableInline(translation); // don't allow editing multiline chars in a text field
    }
    setTextAndEditable(myTranslationTextField.getTextField(), translation, translationEditable);
    myTranslationTextField.setEnabled(locale != null);
    myTranslationTextField.setButtonEnabled(locale != null);
  }

  /**
   * Check if the provided value can be edited inline or has to be edited using the multiline text field.
   *
   * <p>A Value can be edited inline if it contains no "\n" character.
   *
   * @param value The value to check
   * @return true is the value can be edited inline, false if it has to be edited with the multiline text field
   */
  private static boolean isValueEditableInline(@NotNull String value) {
    return !StringUtil.containsChar(value, '\n');
  }

  private static void setTextAndEditable(@NotNull JTextComponent component, @NotNull String text, boolean editable) {
    component.setText(text);
    if (!text.equals(component.getText())) {
      // Only reset caret position if we are editing a different field.
      // Avoid this when submitting a field without moving to another field.
      component.setCaretPosition(0);
    }
    component.setEditable(editable);
    // If a text component is not editable when it gains focus and becomes editable while still focused,
    // the caret does not appear, so we need to set the caret visibility manually
    component.getCaret().setVisible(editable && component.hasFocus());
  }

  private class ShowMultilineActionListener implements ActionListener {
    @Override
    public void actionPerformed(ActionEvent e) {
      if (!myTable.hasSelectedCell()) {
        return;
      }

      int row = myTable.getSelectedModelRowIndex();
      int column = myTable.getSelectedModelColumnIndex();

      StringResourceTableModel model = myTable.getModel();
      String value = (String)model.getValueAt(row, DEFAULT_VALUE_COLUMN);

      Locale locale = model.getLocale(column);
      String translation = locale == null ? null : (String)model.getValueAt(row, column);

      MultilineStringEditorDialog d = new MultilineStringEditorDialog(myFacet, model.getKey(row).getName(), value, locale, translation);
      if (d.showAndGet()) {
        if (!StringUtil.equals(value, d.getDefaultValue())) {
          model.setValueAt(d.getDefaultValue(), row, DEFAULT_VALUE_COLUMN);
          setTextAndEditable(myDefaultValueTextField.getTextField(), d.getDefaultValue(), isValueEditableInline(d.getDefaultValue()));
        }

        if (locale != null && !StringUtil.equals(translation, d.getTranslation())) {
          model.setValueAt(d.getTranslation(), row, column);
          setTextAndEditable(myTranslationTextField.getTextField(), d.getTranslation(), isValueEditableInline(d.getTranslation()));
        }
      }
    }
  }
}
