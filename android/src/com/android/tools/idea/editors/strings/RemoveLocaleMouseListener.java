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

import com.android.tools.idea.editors.strings.table.FrozenColumnTableEvent;
import com.android.tools.idea.editors.strings.table.FrozenColumnTableListener;
import com.intellij.openapi.actionSystem.ActionPopupMenu;
import java.awt.Component;
import java.awt.Point;
import org.jetbrains.annotations.NotNull;

/**
 * Shows the {@link StringResourceViewPanel#LOCALE_HEADER_POPUP_GROUP_ID} popup menu (containing "Remove Locale") on locale column headers.
 */
final class RemoveLocaleMouseListener implements FrozenColumnTableListener {
  private final StringResourceViewPanel myPanel;

  RemoveLocaleMouseListener(@NotNull StringResourceViewPanel panel) {
    myPanel = panel;
  }

  @Override
  public void headerPopupTriggered(@NotNull FrozenColumnTableEvent event) {
    Component component = event.getSubcomponent();
    ActionPopupMenu menu = myPanel.createLocaleHeaderPopupMenu(component, event.getModelColumnIndex());
    if (menu == null) {
      return;
    }

    Point point = event.getPoint();
    menu.getComponent().show(component, point.x, point.y);
  }
}
