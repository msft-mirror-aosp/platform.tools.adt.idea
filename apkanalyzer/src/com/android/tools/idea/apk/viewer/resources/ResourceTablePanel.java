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
package com.android.tools.idea.apk.viewer.resources;

import com.google.common.collect.ImmutableList;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.Splitter;
import com.intellij.ui.CollectionComboBoxModel;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.EditorTextField;
import com.intellij.ui.IdeBorderFactory;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SideBorder;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.dsl.listCellRenderer.BuilderKt;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.ui.table.JBTable;
import com.intellij.uiDesigner.core.GridConstraints;
import com.intellij.uiDesigner.core.GridLayoutManager;
import com.intellij.util.ui.JBInsets;
import com.intellij.util.ui.JBUI;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.ItemEvent;
import java.util.List;
import java.util.Locale;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.RowFilter;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import org.jetbrains.annotations.NotNull;

public class ResourceTablePanel {
  private JPanel myContainer;
  private ComboBox<ResourcePackageData> myPackageCombo;

  private Splitter mySplitter;
  private JPanel myHeader;
  private JBList<ResourceTypeData> myTypesList;
  private JBTable myResourceTypeTable;
  private SimpleColoredComponent myResourceTableHeader;
  private EditorTextField myFilter;

  public ResourceTablePanel(@NotNull ResourceTableData resourceTableData) {
    setupUI();

    List<ResourcePackageData> packages = resourceTableData.getPackages();
    myPackageCombo.setModel(new CollectionComboBoxModel<>(ImmutableList.copyOf(packages)));
    myPackageCombo.setRenderer(BuilderKt.textListCellRenderer("<No Resources>", ResourcePackageData::getName));
    myPackageCombo.setMinimumAndPreferredWidth(JBUIScale.scale(250));
    myPackageCombo.addItemListener(e -> {
      if (e.getStateChange() == ItemEvent.SELECTED) {
        ResourcePackageData selectedPackage = myPackageCombo.getItem();
        onPackageSelected(selectedPackage);
      }
    });

    myTypesList.setCellRenderer(BuilderKt.textListCellRenderer("", ResourceTypeData::getName));
    myTypesList.addListSelectionListener(_ -> {
      ResourceTypeData selectedValue = myTypesList.getSelectedValue();
      if (selectedValue == null) {
        myResourceTypeTable.setModel(new DefaultTableModel());
        myResourceTypeTable.setRowSorter(null);
        myResourceTableHeader.clear();
        return;
      }
      ResourceTypeTableModel model = new ResourceTypeTableModel(selectedValue);
      myResourceTypeTable.setModel(model);

      TableRowSorter<ResourceTypeTableModel> rowSorter = new TableRowSorter<>(model);
      if (myFilter != null && !myFilter.getText().isEmpty()) {
        rowSorter.setRowFilter(new ResourceFilter(myFilter.getText()));
      }
      myResourceTypeTable.setRowSorter(rowSorter);

      myResourceTypeTable.getColumnModel().getColumn(0).setMinWidth(100); // resource id column
      myResourceTypeTable.getColumnModel().getColumn(1).setMinWidth(250); // resource name column

      int resourceCount = selectedValue.getResourceCount();
      int configCount = selectedValue.getConfigurations().size();

      // Render a sentence like: "There [is|are] N layout resources across M configuration[s]."
      myResourceTableHeader.clear();
      myResourceTableHeader.append("There " + (resourceCount != 1 ? "are " : "is "));
      myResourceTableHeader.append(Integer.toString(resourceCount), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
      myResourceTableHeader.append(" " + selectedValue.getName() + (resourceCount != 1 ? " resources" : " resource") + " across ");
      myResourceTableHeader.append(Integer.toString(configCount), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
      myResourceTableHeader.append(" configuration" + (configCount != 1 ? "s" : ""));
    });

    if (!packages.isEmpty()) {
      onPackageSelected(packages.getFirst());
    }

    myFilter = new EditorTextField();
    myHeader.add(myFilter);
    myFilter.setPlaceholder("Enter filter text...");
    myFilter.setPreferredWidth(JBUIScale.scale(300));
    myFilter.addDocumentListener(new DocumentListener() {
      @Override
      public void documentChanged(@NotNull DocumentEvent event) {
        TableRowSorter<?> sorter = (TableRowSorter<?>)myResourceTypeTable.getRowSorter();
        if (sorter != null) {
          sorter.setRowFilter(new ResourceFilter(myFilter.getText()));
        }
      }
    });
  }

  private void onPackageSelected(ResourcePackageData packageData) {
    myTypesList.setModel(new CollectionListModel<>(packageData.getTypes()));
    myResourceTypeTable.setModel(new DefaultTableModel());
    myResourceTypeTable.setRowSorter(null);
    myResourceTableHeader.clear();
  }

  private void createUIComponents() {
    JBLabel label = new JBLabel("Resource types");
    myTypesList = new JBList<>();

    JPanel resourceTypesPanel = new JPanel(new BorderLayout());
    resourceTypesPanel.setBorder(JBUI.Borders.empty(1, 10, 0, 0));
    resourceTypesPanel.add(label, BorderLayout.NORTH);
    resourceTypesPanel.add(ScrollPaneFactory.createScrollPane(myTypesList), BorderLayout.CENTER);

    myResourceTypeTable = new JBTable();
    myResourceTypeTable.setDefaultRenderer(Object.class, getDefaultTableCellRenderer());
    myResourceTypeTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
    myResourceTypeTable.getEmptyText().setText("No resource type selected.");

    myResourceTableHeader = new SimpleColoredComponent();

    JPanel resourceTablePanel = new JPanel(new BorderLayout());
    resourceTablePanel.setBorder(IdeBorderFactory.createBorder(SideBorder.TOP));
    resourceTablePanel.add(myResourceTableHeader, BorderLayout.NORTH);
    resourceTablePanel.add(ScrollPaneFactory.createScrollPane(myResourceTypeTable), BorderLayout.CENTER);

    mySplitter = new OnePixelSplitter(false, 0.2f);
    mySplitter.setFirstComponent(resourceTypesPanel);
    mySplitter.setSecondComponent(resourceTablePanel);
  }

  public JComponent getPanel() {
    return myContainer;
  }

  private void setupUI() {
    createUIComponents();
    myContainer = new JPanel();
    myContainer.setLayout(new GridLayoutManager(2, 1, JBInsets.emptyInsets(), -1, -1));
    myHeader = new JPanel();
    myHeader.setLayout(new FlowLayout(FlowLayout.LEFT, 10, 0));
    myContainer.add(myHeader, new GridConstraints(0, 0, 1, 1, GridConstraints.ANCHOR_CENTER, GridConstraints.FILL_HORIZONTAL,
                                                  GridConstraints.SIZEPOLICY_CAN_SHRINK | GridConstraints.SIZEPOLICY_CAN_GROW,
                                                  GridConstraints.SIZEPOLICY_FIXED, null, null, null, 0, false));
    final JBLabel jBLabel1 = new JBLabel();
    jBLabel1.setText("Package:");
    myHeader.add(jBLabel1);
    myPackageCombo = new ComboBox<>();
    myHeader.add(myPackageCombo);
    myContainer.add(mySplitter, new GridConstraints(1, 0, 1, 1, GridConstraints.ANCHOR_CENTER, GridConstraints.FILL_BOTH,
                                                    GridConstraints.SIZEPOLICY_CAN_SHRINK | GridConstraints.SIZEPOLICY_CAN_GROW,
                                                    GridConstraints.SIZEPOLICY_CAN_SHRINK | GridConstraints.SIZEPOLICY_CAN_GROW, null, null,
                                                    null, 0, false));
  }

  public JComponent getRootComponent() { return myContainer; }

  @NotNull
  private static DefaultTableCellRenderer getDefaultTableCellRenderer() {
    DefaultTableCellRenderer renderer = new DefaultTableCellRenderer();
    renderer.putClientProperty("html.disable", Boolean.TRUE);
    return renderer;
  }

  private static class ResourceFilter extends RowFilter<Object, Object> {

    private final String myFilter;

    protected ResourceFilter(String filter) {
      myFilter = filter.toLowerCase(Locale.getDefault());
    }

    @Override
    public boolean include(Entry<?, ?> entry) {
      for (int index = 0; index < entry.getValueCount(); index++) {
        if (entry.getStringValue(index).toLowerCase(Locale.getDefault()).contains(myFilter)) {
          return true;
        }
      }
      return false;
    }
  }
}
