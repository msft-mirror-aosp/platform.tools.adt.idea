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
package com.android.tools.idea.npw.project;

import static com.android.tools.idea.npw.module.AndroidApiLevelComboBoxKt.getRecommendedMinSdk;
import static org.jetbrains.android.util.AndroidBundle.message;

import com.android.repository.api.UpdatablePackage;
import com.android.tools.adtui.device.FormFactor;
import com.android.tools.idea.npw.module.AndroidApiLevelComboBox;
import com.android.tools.idea.npw.platform.AndroidVersionsInfo;
import com.android.tools.idea.observable.BindingsManager;
import com.android.tools.idea.observable.ListenerManager;
import com.android.tools.idea.observable.core.OptionalProperty;
import com.android.tools.idea.observable.ui.SelectedItemProperty;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.components.JBLabel;
import com.intellij.uiDesigner.core.GridConstraints;
import com.intellij.uiDesigner.core.GridLayoutManager;
import com.intellij.uiDesigner.core.Spacer;
import com.intellij.util.ui.JBUI;
import java.awt.Insets;
import java.util.Collection;
import java.util.Collections;
import javax.swing.JPanel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class FormFactorSdkControls implements Disposable {
  private final BindingsManager myBindings = new BindingsManager();
  private final ListenerManager myListeners = new ListenerManager();
  private final AndroidVersionsInfo myAndroidVersionsInfo = new AndroidVersionsInfo();

  private boolean myShowWarningPanel = true;

  private JPanel myWarningPanel;
  private JBLabel myWarningIcon;
  private JBLabel myWarningLabel;
  private final AndroidApiLevelComboBox myMinSdkCombobox = new AndroidApiLevelComboBox();
  private JPanel myRoot;

  public FormFactorSdkControls() {
    setupUI();
  }

  public void init(OptionalProperty<AndroidVersionsInfo.VersionItem> androidSdkInfo, Disposable parentDisposable) {
    Disposer.register(parentDisposable, this);

    myBindings.bind(androidSdkInfo, new SelectedItemProperty<>(myMinSdkCombobox));
    myListeners.listenAndFire(androidSdkInfo, value -> updateWarningVisibility(value.orElse(null)));

    myWarningIcon.setIcon(AllIcons.General.BalloonWarning);
    myWarningLabel.setText(getLowApiLevelWarningText(getRecommendedMinSdk()));
    myWarningLabel.setForeground(JBUI.CurrentTheme.Label.warningForeground());
  }

  @NotNull
  public AndroidApiLevelComboBox getMinSdkComboBox() {
    return myMinSdkCombobox;
  }

  @NotNull
  public JPanel getRoot() {
    return myRoot;
  }

  public void showWarningPanel(boolean show) {
    myShowWarningPanel = show;
    updateWarningVisibility(getSelectedApiLevel());
  }

  public void startDataLoading(FormFactor formFactor, int minSdk) {
    myMinSdkCombobox.init(
      formFactor,
      myAndroidVersionsInfo.getKnownTargetVersions(formFactor, minSdk).stream()
        .filter(it -> !it.isPreview()).toList());
    updateWarningVisibility(getSelectedApiLevel());
  }

  public Collection<? extends UpdatablePackage> getSdkInstallPackageList() {
    return myAndroidVersionsInfo.loadInstallPackageList(Collections.singletonList(getSelectedApiLevel()));
  }

  @Override
  public void dispose() {
    myBindings.releaseAll();
    myListeners.releaseAll();
  }

  private void setupUI() {
    myRoot = new JPanel();
    myRoot.setLayout(new GridLayoutManager(2, 2, new Insets(0, 0, 0, 0), -1, -1));
    myWarningPanel = new JPanel();
    myWarningPanel.setLayout(new GridLayoutManager(1, 2, new Insets(0, 0, 0, 0), 4, -1));
    myRoot.add(myWarningPanel, new GridConstraints(0, 0, 1, 2, GridConstraints.ANCHOR_CENTER, GridConstraints.FILL_BOTH,
                                                   GridConstraints.SIZEPOLICY_CAN_SHRINK | GridConstraints.SIZEPOLICY_CAN_GROW,
                                                   GridConstraints.SIZEPOLICY_CAN_SHRINK | GridConstraints.SIZEPOLICY_CAN_GROW, null, null,
                                                   null, 0, false));
    myWarningIcon = new JBLabel();
    myWarningIcon.setText("");
    myWarningIcon.setVisible(false);
    myWarningPanel.add(myWarningIcon, new GridConstraints(0, 0, 1, 1, GridConstraints.ANCHOR_NORTH, GridConstraints.FILL_NONE,
                                                          GridConstraints.SIZEPOLICY_FIXED, GridConstraints.SIZEPOLICY_FIXED, null, null,
                                                          null, 0, false));
    myWarningLabel = new JBLabel();
    myWarningLabel.setText(getLowApiLevelWarningText(getRecommendedMinSdk()));
    myWarningLabel.setVisible(false);
    myWarningPanel.add(myWarningLabel, new GridConstraints(0, 1, 1, 1, GridConstraints.ANCHOR_WEST, GridConstraints.FILL_HORIZONTAL,
                                                           GridConstraints.SIZEPOLICY_CAN_SHRINK | GridConstraints.SIZEPOLICY_WANT_GROW,
                                                           GridConstraints.SIZEPOLICY_CAN_SHRINK | GridConstraints.SIZEPOLICY_CAN_GROW,
                                                           null, null, null, 0, false));
    final Spacer spacer1 = new Spacer();
    myRoot.add(spacer1, new GridConstraints(1, 0, 1, 2, GridConstraints.ANCHOR_CENTER, GridConstraints.FILL_VERTICAL, 1,
                                            GridConstraints.SIZEPOLICY_WANT_GROW, null, null, null, 0, false));
  }

  private static String getLowApiLevelWarningText(int recommendedMinSdk) {
    return "<html>" + message("android.wizard.project.help.api.recommended.level", recommendedMinSdk) + "</html>";
  }

  private void updateWarningVisibility(@Nullable AndroidVersionsInfo.VersionItem item) {
    int recommendedMinSdk = getRecommendedMinSdk();
    myWarningLabel.setText(getLowApiLevelWarningText(recommendedMinSdk));
    boolean showWarning = myShowWarningPanel && item != null && item.getMinApiLevel() < recommendedMinSdk;
    myWarningPanel.setVisible(showWarning);
    myWarningIcon.setVisible(showWarning);
    myWarningLabel.setVisible(showWarning);
    myRoot.setVisible(showWarning);
    myRoot.revalidate();
    myRoot.repaint();
    myMinSdkCombobox.putClientProperty("JComponent.outline", showWarning ? "warning" : null);
    myMinSdkCombobox.repaint();
  }

  @Nullable
  AndroidVersionsInfo.VersionItem getSelectedApiLevel() {
    return (AndroidVersionsInfo.VersionItem)myMinSdkCombobox.getSelectedItem();
  }
}
