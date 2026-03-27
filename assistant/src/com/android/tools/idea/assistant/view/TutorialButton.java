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
package com.android.tools.idea.assistant.view;

import com.intellij.util.ui.JBUI;
import icons.StudioIcons;
import java.awt.Cursor;
import java.awt.event.ActionListener;
import javax.swing.SwingConstants;

/**
 * A custom button for navigating to tutorials. Renders similar to a link.
 * Noting that a styled label was not used for accessibility reasons. For
 * example, arbitrary objects with click listeners don't handle tabbing, focus,
 * properly support screen readers, etc.
 *
 * TODO: If we have further button-as-link treatments, extract that portion out
 * into a new class, just leaving the insets here.
 */
public class TutorialButton extends NavigationButton {
  private static final int ICON_TEXT_GAP = 5;

  // This is null when updateUI() is called from the super constructor. Do not add an initializer.
  private String myLabel;

  public TutorialButton(String label, String key, ActionListener listener) {
    // Render the button as a link to conform with the document-style presentation. We're using a button rather than a link with a
    // click handler to retain built-in accessibility benefits of a button.
    super("", key, listener);
    myLabel = "<a href=\"#\">" + label + "</a>";
    setText(UIUtils.getHtml(myLabel));
    setIcon(StudioIcons.Misc.TUTORIAL_INDICATOR);
    setIconTextGap(ICON_TEXT_GAP);
    setHorizontalAlignment(SwingConstants.LEFT);
    setContentAreaFilled(false);
    setBorderPainted(false);
    // Swing would replace a null border with the default button border on UI updates.
    setBorder(JBUI.Borders.empty());
    setOpaque(false);
    setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
  }

  @Override
  public void updateUI() {
    super.updateUI();
    if (myLabel != null) {
      // The button UI always resets the gap.
      setIconTextGap(ICON_TEXT_GAP);
      setText(UIUtils.getHtml(myLabel));
    }
  }
}
