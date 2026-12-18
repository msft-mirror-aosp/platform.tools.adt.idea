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
package com.android.tools.idea.uibuilder.property.ui

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_TEXT_ALIGNMENT
import com.android.SdkConstants.TEXT_VIEW
import com.android.SdkConstants.TextAlignment
import com.android.tools.adtui.swing.FakeKeyboardFocusManager
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.model.ToggleButtonPropertyEditorModel
import com.android.tools.idea.uibuilder.property.testutils.SupportTestUtil
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.UIUtil
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_CENTER
import java.awt.Dimension
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JPanel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

@RunsInEdt
class ToggleButtonPropertyEditorTest {
  private val projectRule = AndroidProjectRule.inMemory()

  @get:Rule val chain = RuleChain.outerRule(projectRule).around(EdtRule())!!

  @Test
  fun testPressAndReleaseFocusesButtonAndTogglesValue() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.ENUM)
    val model = ToggleButtonPropertyEditorModel("Align Center", TEXT_ALIGN_CENTER, TextAlignment.CENTER, "", property)
    val editor = ToggleButtonPropertyEditor(model)
    editor.size = Dimension(24, 24)
    val focusManager = FakeKeyboardFocusManager(projectRule.testRootDisposable)
    val ui = FakeUi(editor, projectRule.testRootDisposable)
    val button = UIUtil.findComponentOfType(editor, ActionButton::class.java)!!

    assertThat(model.selected).isFalse()
    assertThat(focusManager.focusOwner).isNotSameAs(button)
    ui.mouse.press(12, 12)
    ui.mouse.release()
    assertThat(focusManager.focusOwner).isSameAs(button)
    assertThat(model.selected).isTrue()
    assertThat(property.value).isEqualTo(TextAlignment.CENTER)
  }

  @Test
  fun testSpaceKeyStrokeTogglesValue() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.ENUM)
    val model = ToggleButtonPropertyEditorModel("Align Center", TEXT_ALIGN_CENTER, TextAlignment.CENTER, "", property)
    val editor = ToggleButtonPropertyEditor(model)
    editor.size = Dimension(24, 24)
    val ui = FakeUi(editor)
    val button = UIUtil.findComponentOfType(editor, ActionButton::class.java)!!

    ui.keyboard.setFocus(button)
    ui.keyboard.pressAndRelease(KeyEvent.VK_SPACE)
    assertThat(model.selected).isTrue()
    assertThat(property.value).isEqualTo(TextAlignment.CENTER)
  }

  @Test
  fun testToolTipTextForForwardedTableEvent() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.ENUM)
    val model = ToggleButtonPropertyEditorModel("Align Center", TEXT_ALIGN_CENTER, TextAlignment.CENTER, "", property)
    val editor = ToggleButtonPropertyEditor(model)
    val button = UIUtil.findComponentOfType(editor, ActionButton::class.java)!!

    val forwardedEvent = MouseEvent(JPanel(), MouseEvent.MOUSE_MOVED, 0L, 0, 5, 5, 0, false)
    assertThat(button.getToolTipText(forwardedEvent)).isEqualTo("Align Center")
  }
}
