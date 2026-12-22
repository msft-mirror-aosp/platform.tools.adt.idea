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
package com.android.tools.adtui.stdui

import com.android.tools.adtui.model.stdui.DefaultCommonTextFieldModel
import com.android.tools.adtui.model.stdui.EDITOR_NO_ERROR
import com.android.tools.adtui.model.stdui.EditingSupport
import com.android.tools.adtui.model.stdui.EditingValidation
import com.android.tools.adtui.swing.FakeKeyboardFocusManager
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.popup.JBPopupRule
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.ui.laf.darcula.ui.DarculaEditorTextFieldBorder
import com.intellij.ide.ui.laf.darcula.ui.DarculaTextFieldUI
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.RuleChain
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import javax.swing.JPanel
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class CommonTextFieldTest {
  private val model = TestCommonTextFieldModel("")
  private val field = CommonTextField(model)
  private val disposableRule = DisposableRule()
  private val popupRule = JBPopupRule()

  @get:Rule val rule = RuleChain(ApplicationRule(), popupRule, disposableRule)

  @Before
  fun setUpFocusManager() {
    FakeKeyboardFocusManager(disposableRule.disposable)
  }

  @Test
  fun testValuePropagatedToTextFieldFromModel() {
    model.value = "Hello"
    assertThat(field.text).isEqualTo("Hello")
  }

  @Test
  fun testTextPropagatedToModelFromTextField() {
    field.text = "World"
    assertThat(model.text).isEqualTo("World")
  }

  @Test
  fun testErrorStateIsSetAndResetOnTextField() {
    // Only the Darcula UI supplies a ErrorBorderCapable border.
    field.setUI(DarculaTextFieldUI())
    field.border = DarculaEditorTextFieldBorder()

    // Show outline based on the value when not editing:
    model.value = "Error"
    assertThat(field.getClientProperty(OUTLINE_PROPERTY)).isEqualTo(ERROR_VALUE)
    model.value = "Warning"
    assertThat(field.getClientProperty(OUTLINE_PROPERTY)).isEqualTo(WARNING_VALUE)
    model.value = "FixedValue"
    assertThat(field.getClientProperty(OUTLINE_PROPERTY)).isNull()

    // Show outline based on the edited text when editing:
    acquireFocus()
    field.text = "Error"
    assertThat(field.getClientProperty(OUTLINE_PROPERTY)).isEqualTo(ERROR_VALUE)
    field.text = "Warning"
    assertThat(field.getClientProperty(OUTLINE_PROPERTY)).isEqualTo(WARNING_VALUE)
    field.text = "FixedText"
    assertThat(field.getClientProperty(OUTLINE_PROPERTY)).isNull()

    // Verify that the model value has not changed:
    assertThat(model.value).isEqualTo("FixedValue")
  }

  @Test
  fun testErrorStateIsSetAndResetOnTextFieldEmbeddedInJPanel() {
    val panel = JPanel(BorderLayout())
    panel.border = DarculaEditorTextFieldBorder()
    panel.add(field, BorderLayout.CENTER)
    field.border = JBUI.Borders.empty()

    // Show outline based on the value when not editing:
    model.value = "Error"
    assertThat(panel.getClientProperty(OUTLINE_PROPERTY)).isEqualTo(ERROR_VALUE)
    model.value = "Warning"
    assertThat(panel.getClientProperty(OUTLINE_PROPERTY)).isEqualTo(WARNING_VALUE)
    model.value = "FixedValue"
    assertThat(panel.getClientProperty(OUTLINE_PROPERTY)).isNull()

    // Show outline based on the edited text when editing:
    acquireFocus()
    field.text = "Error"
    assertThat(panel.getClientProperty(OUTLINE_PROPERTY)).isEqualTo(ERROR_VALUE)
    field.text = "Warning"
    assertThat(panel.getClientProperty(OUTLINE_PROPERTY)).isEqualTo(WARNING_VALUE)
    field.text = "FixedText"
    assertThat(panel.getClientProperty(OUTLINE_PROPERTY)).isNull()

    // Verify that the model value has not changed:
    assertThat(model.value).isEqualTo("FixedValue")
  }

  @Test
  fun testValidationIsCalledWithNullUnlessEditing() {
    val validated = mutableListOf<String?>()
    val recordingModel =
      object : DefaultCommonTextFieldModel("") {
        override val editingSupport =
          object : EditingSupport {
            override val validation: EditingValidation = { text ->
              validated.add(text)
              EDITOR_NO_ERROR
            }
          }
      }
    val recordingField = CommonTextField(recordingModel)
    recordingField.setUI(DarculaTextFieldUI())
    recordingField.border = DarculaEditorTextFieldBorder()

    // Not editing: validate the saved value, which is indicated by null.
    validated.clear()
    recordingModel.value = "Saved"
    assertThat(validated).isNotEmpty()
    assertThat(validated.all { it == null }).isTrue()

    // Editing: validate the edited text. setText replaces the text with a removal followed by an insertion.
    (KeyboardFocusManager.getCurrentKeyboardFocusManager() as FakeKeyboardFocusManager).focusOwner = recordingField
    validated.clear()
    recordingField.text = "Edited"
    assertThat(validated.last()).isEqualTo("Edited")
    assertThat(validated).doesNotContain(null)

    // A model update while editing keeps the edited text, and validates it.
    validated.clear()
    recordingModel.value = "SavedAgain"
    assertThat(validated).contains("Edited")
    assertThat(validated).doesNotContain(null)
    assertThat(recordingField.editedText).isEqualTo("Edited")

    // After the edited text is committed (the model value equals the text), the saved value is validated, even with focus.
    validated.clear()
    recordingModel.value = "Edited"
    assertThat(recordingField.editedText).isNull()
    assertThat(validated).isNotEmpty()
    assertThat(validated.all { it == null }).isTrue()

    // Text that was edited but not committed is still validated after focus leaves the field (e.g. for the tooltip).
    recordingField.text = "Uncommitted"
    (KeyboardFocusManager.getCurrentKeyboardFocusManager() as FakeKeyboardFocusManager).focusOwner = null
    assertThat(recordingField.editedText).isEqualTo("Uncommitted")
  }

  @Test
  fun testRetainEditingValueIfUpdateIsReceivedDuringEditing() {
    acquireFocus()

    // Simulate an update from the model:
    model.value = "Hello World!"

    // Verify the model update will change the text in the editor and model:
    assertThat(field.text).isEqualTo("Hello World!")
    assertThat(model.text).isEqualTo("Hello World!")

    // Simulate the user editing:
    field.text = "Editing the val..."

    // Simulate an update from the model:
    model.value = "Hello New Great World!"

    // Verify that this doesn't have an effect the text value in the field or model:
    assertThat(field.text).isEqualTo("Editing the val...")
    assertThat(model.text).isEqualTo("Editing the val...")
  }

  @Test
  fun testRetainEditingValueIfUpdateIsReceivedDuringEditingWithLookup() {
    acquireFocus()
    field.text = "Editing the val..."

    // Bring up the lookup:
    val ui = FakeUi(field, parentDisposable = disposableRule.disposable)
    ui.keyboard.press(KeyEvent.VK_CONTROL)
    ui.keyboard.pressAndRelease(KeyEvent.VK_SPACE)
    ui.keyboard.release(KeyEvent.VK_CONTROL)

    // Simulate an update from the model:
    model.value = "Hello World!"

    // Verify that this doesn't effect the text value in the field or model:
    assertThat(field.text).isEqualTo("Editing the val...")
    assertThat(model.text).isEqualTo("Editing the val...")
  }

  private fun acquireFocus() {
    (KeyboardFocusManager.getCurrentKeyboardFocusManager() as FakeKeyboardFocusManager).focusOwner = field
  }
}
