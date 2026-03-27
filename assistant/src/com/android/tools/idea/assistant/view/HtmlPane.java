/*
 * Copyright (C) 2026 The Android Open Source Project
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

import com.android.tools.idea.rendering.HtmlBuilderHelper;
import java.awt.Dimension;
import java.util.function.Supplier;
import javax.swing.JEditorPane;
import javax.swing.text.DefaultCaret;
import org.jetbrains.annotations.NotNull;

/**
 * A transparent pane displaying html, which is regenerated on UI updates such that it reflects the current fonts and colors.
 * <p>
 * The content should not contain theme colors, since those would not be updated. Use the css classes defined here instead.
 * <p>
 * The content is fixed after construction: do not use {@link #setText}, {@link #setPage} or {@link UIUtils#setHtml} on this pane, since the
 * next UI update would restore the original content. Create a new pane instead.
 */
public class HtmlPane extends JEditorPane {
  /** Css class for text that is a positive indication of results. */
  public static final String SUCCESS_CLASS = "assistant-success";

  /** Css class for text that is a negative indication of results. */
  public static final String FAILURE_CLASS = "assistant-failure";

  /** Css class for headings. */
  public static final String HEADING_CLASS = "assistant-heading";

  // HACK ALERT: Swing does not lay out the text of a pane that isn't taller than its insets. Without a margin on the outer html container,
  // a pane that is laid out before its text (e.g. on theme change) would get a content height of zero, and never recover from it.
  private static final String NON_ZERO_HEIGHT_CSS = ".as-shim { margin-top: 1px; }\n";

  // These are null when updateUI() is called from the super constructor. Do not add initializers.
  private String myContent;
  private Supplier<String> myCss;

  /**
   * @param content the html body content, see {@link UIUtils#setHtml}
   * @param css     supplies the extra css to add, evaluated on every UI update since it may contain theme colors
   */
  public HtmlPane(@NotNull String content, @NotNull Supplier<String> css) {
    myContent = content;
    myCss = css;
    setOpaque(false);
    // Keep the caret at the start when the html is replaced. Otherwise it moves to the end, and may scroll the pane into view.
    DefaultCaret caret = new DefaultCaret();
    caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
    setCaret(caret);
    updateHtml();
  }

  @Override
  public void updateUI() {
    super.updateUI();
    if (myContent != null) {
      updateHtml();
    }
  }

  @Override
  public Dimension getMinimumSize() {
    // Swing only lays out the text when computing the preferred size. After the html is replaced the minimum height would be just the
    // height of the insets, which BoxLayout caches (it asks for the minimum size first), and GridBagLayout uses in narrow windows.
    super.getPreferredSize();
    return super.getMinimumSize();
  }

  private void updateHtml() {
    UIUtils.setHtml(this, myContent, NON_ZERO_HEIGHT_CSS + getClassCss() + myCss.get());
  }

  private static String getClassCss() {
    return "." + SUCCESS_CLASS + " { color: " + UIUtils.getCssColor(UIUtils.getSuccessColor()) + "; }\n" +
           "." + FAILURE_CLASS + " { color: " + UIUtils.getCssColor(UIUtils.getFailureColor()) + "; }\n" +
           "." + HEADING_CLASS + " { font-weight: bold; color: " + HtmlBuilderHelper.getHeaderFontColor() + "; }\n";
  }
}
