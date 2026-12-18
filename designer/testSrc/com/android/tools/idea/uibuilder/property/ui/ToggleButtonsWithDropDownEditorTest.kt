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
import com.android.tools.adtui.swing.popup.FakeListPopup
import com.android.tools.adtui.swing.popup.JBPopupRule
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.model.ToggleButtonPropertyEditorModel
import com.android.tools.idea.uibuilder.property.model.ToggleButtonsWithDropDownEditorModel
import com.android.tools.idea.uibuilder.property.testutils.SupportTestUtil
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.UIUtil
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_CENTER
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_LAYOUT_LEFT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_LAYOUT_RIGHT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_LEFT
import icons.StudioIcons.LayoutEditor.Properties.TEXT_ALIGN_RIGHT
import java.awt.Dimension
import java.awt.event.KeyEvent
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

@RunsInEdt
class ToggleButtonsWithDropDownEditorTest {
  private val projectRule = AndroidProjectRule.inMemory()
  private val popupRule = JBPopupRule()

  @get:Rule val chain = RuleChain.outerRule(projectRule).around(popupRule).around(EdtRule())!!

  private val allValues =
    listOf(
      TextAlignment.INHERIT,
      TextAlignment.GRAVITY,
      TextAlignment.TEXT_START,
      TextAlignment.TEXT_END,
      TextAlignment.CENTER,
      TextAlignment.VIEW_START,
      TextAlignment.VIEW_END,
    )

  private fun createEditor(property: NlPropertyItem): ToggleButtonsWithDropDownEditor {
    val model = ToggleButtonsWithDropDownEditorModel(property, allValues)
    val editor = ToggleButtonsWithDropDownEditor(model)
    listOf(
        Triple("Align Start of View", TEXT_ALIGN_LAYOUT_LEFT, TextAlignment.VIEW_START),
        Triple("Align Start of Text", TEXT_ALIGN_LEFT, TextAlignment.TEXT_START),
        Triple("Align Center", TEXT_ALIGN_CENTER, TextAlignment.CENTER),
        Triple("Align End of Text", TEXT_ALIGN_RIGHT, TextAlignment.TEXT_END),
        Triple("Align End of View", TEXT_ALIGN_LAYOUT_RIGHT, TextAlignment.VIEW_END),
      )
      .forEach { (desc, icon, value) ->
        val toggleModel = ToggleButtonPropertyEditorModel(desc, icon, value, "", property)
        editor.addToggleButton(toggleModel, ToggleButtonPropertyEditor(toggleModel))
      }
    editor.size = Dimension(160, 24)
    editor.doLayout()
    return editor
  }

  @Test
  fun testShowsIconsWhenUnsetOrIconValueAndLabelForGravityOrInherit() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.ENUM)
    val editor = createEditor(property)

    // Unset -> shows icons, hides label
    assertThat(editor.iconPanel.isVisible).isTrue()
    assertThat(editor.valueLabel.isVisible).isFalse()
    assertThat(editor.dropDownButton.isVisible).isTrue()

    // Icon value -> shows icons, hides label
    property.value = TextAlignment.CENTER
    editor.model.refresh()
    assertThat(editor.iconPanel.isVisible).isTrue()
    assertThat(editor.valueLabel.isVisible).isFalse()

    // gravity -> hides icons, shows label with "gravity"
    property.value = TextAlignment.GRAVITY
    editor.model.refresh()
    assertThat(editor.iconPanel.isVisible).isFalse()
    assertThat(editor.valueLabel.isVisible).isTrue()
    assertThat(editor.valueLabel.text).isEqualTo(TextAlignment.GRAVITY)

    // inherit -> hides icons, shows label with "inherit"
    property.value = TextAlignment.INHERIT
    editor.model.refresh()
    assertThat(editor.iconPanel.isVisible).isFalse()
    assertThat(editor.valueLabel.isVisible).isTrue()
    assertThat(editor.valueLabel.text).isEqualTo(TextAlignment.INHERIT)

    // Back to unset -> shows icons again
    property.value = null
    editor.model.refresh()
    assertThat(editor.iconPanel.isVisible).isTrue()
    assertThat(editor.valueLabel.isVisible).isFalse()
  }

  @Test
  fun testDropDownButtonOpensPopupAndSelectsValue() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.ENUM)
    val editor = createEditor(property)
    val ui = FakeUi(editor)

    // Click the dropdown chevron on the right
    val btnBounds = editor.dropDownButton.bounds
    ui.mouse.press(btnBounds.x + btnBounds.width / 2, btnBounds.y + btnBounds.height / 2)
    ui.mouse.release()

    val popup = popupRule.fakePopupFactory.getPopup<String>(0) as FakeListPopup<String>
    assertThat(popup.items).containsExactlyElementsIn(allValues).inOrder()
    assertThat(popup.isVisible).isTrue()

    // Choose "gravity" -> updates property and switches to label mode
    popup.choose(allValues.indexOf(TextAlignment.GRAVITY))
    assertThat(property.value).isEqualTo(TextAlignment.GRAVITY)
    assertThat(editor.iconPanel.isVisible).isFalse()
    assertThat(editor.valueLabel.isVisible).isTrue()
    assertThat(editor.valueLabel.text).isEqualTo(TextAlignment.GRAVITY)

    // Clicking the text label opens the popup again (now with Clear at the bottom)
    val labelBounds = editor.valueLabel.bounds
    ui.mouse.press(labelBounds.x + 10, labelBounds.y + labelBounds.height / 2)
    ui.mouse.release()

    val popup2 = popupRule.fakePopupFactory.getPopup<String>(1) as FakeListPopup<String>
    assertThat(popup2.items).containsExactlyElementsIn(allValues + "").inOrder()
    popup2.choose(allValues.indexOf(TextAlignment.CENTER))
    assertThat(property.value).isEqualTo(TextAlignment.CENTER)
    assertThat(editor.iconPanel.isVisible).isTrue()
    assertThat(editor.valueLabel.isVisible).isFalse()

    // Choosing Clear removes the value
    ui.mouse.press(btnBounds.x + btnBounds.width / 2, btnBounds.y + btnBounds.height / 2)
    ui.mouse.release()
    val popup3 = popupRule.fakePopupFactory.getPopup<String>(2) as FakeListPopup<String>
    popup3.choose(allValues.size)
    assertThat(property.value).isNull()
    assertThat(editor.iconPanel.isVisible).isTrue()
  }

  @Test
  fun testDeleteKeyClearsValue() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.ENUM)
    property.value = TextAlignment.GRAVITY
    val editor = createEditor(property)
    val ui = FakeUi(editor)

    ui.keyboard.setFocus(editor.dropDownButton)
    ui.keyboard.pressAndRelease(KeyEvent.VK_DELETE)
    assertThat(property.value).isNull()
    assertThat(editor.iconPanel.isVisible).isTrue()

    property.value = TextAlignment.INHERIT
    editor.model.refresh()
    ui.keyboard.pressAndRelease(KeyEvent.VK_BACK_SPACE)
    assertThat(property.value).isNull()
    assertThat(editor.iconPanel.isVisible).isTrue()
  }

  @Test
  fun testCancelEditingClosesOpenPopup() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.ENUM)
    val editor = createEditor(property)
    val ui = FakeUi(editor)

    // No popup open -> cancelEditing returns true
    assertThat(editor.model.cancelEditing()).isTrue()

    // Open popup via Space key on dropdown button
    ui.keyboard.setFocus(editor.dropDownButton)
    ui.keyboard.pressAndRelease(KeyEvent.VK_SPACE)
    val popup = popupRule.fakePopupFactory.getPopup<String>(0)
    assertThat(popup.isVisible).isTrue()

    // cancelEditing closes the popup and returns false (keep editing)
    assertThat(editor.model.cancelEditing()).isFalse()
    assertThat(popup.isVisible).isFalse()

    // Second cancelEditing returns true
    assertThat(editor.model.cancelEditing()).isTrue()
  }

  @Test
  fun testRequestFocusTargetsToggleInIconModeAndDropDownInLabelMode() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT_ALIGNMENT, NlPropertyType.ENUM)
    val editor = createEditor(property)
    val focusManager = FakeKeyboardFocusManager(projectRule.testRootDisposable)
    FakeUi(editor, projectRule.testRootDisposable)

    // Icon mode (unset) -> requestFocus focuses the first toggle button
    editor.model.requestFocus()
    val firstToggleButton = UIUtil.findComponentOfType(editor.iconPanel, ActionButton::class.java)!!
    assertThat(focusManager.focusOwner).isSameAs(firstToggleButton)

    // Label mode (gravity) -> requestFocus focuses the dropdown button and editor.hasFocus() is true
    property.value = TextAlignment.GRAVITY
    editor.model.refresh()
    editor.model.requestFocus()
    assertThat(focusManager.focusOwner).isSameAs(editor.dropDownButton)
    assertThat(editor.hasFocus()).isTrue()

    // Very small bounds must not produce negative child dimensions
    editor.setBounds(0, 0, 1, 1)
    editor.doLayout()
    assertThat(editor.iconPanel.width).isAtLeast(0)
    assertThat(editor.iconPanel.height).isAtLeast(0)
    assertThat(editor.dropDownButton.width).isAtLeast(0)
    assertThat(editor.dropDownButton.height).isAtLeast(0)
  }
}
