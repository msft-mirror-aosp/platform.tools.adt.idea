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
package com.android.tools.property.panel.impl.model

import com.android.SdkConstants
import com.android.tools.property.panel.api.EditorContext
import com.android.tools.property.panel.impl.model.util.FakePropertyItem
import com.android.tools.property.panel.impl.ui.PropertyThreeStateCheckBox
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import com.intellij.util.ui.ThreeStateCheckBox.State.DONT_CARE
import com.intellij.util.ui.ThreeStateCheckBox.State.NOT_SELECTED
import com.intellij.util.ui.ThreeStateCheckBox.State.SELECTED
import org.junit.ClassRule
import org.junit.Test

class ThreeStateBooleanPropertyEditorModelTest {

  companion object {
    @JvmField @ClassRule val rule = ApplicationRule()
  }

  private fun createModel(): ThreeStateBooleanPropertyEditorModel {
    val property = FakePropertyItem(SdkConstants.ANDROID_URI, SdkConstants.ATTR_INDETERMINATE, "@bool/boolValue")
    property.resolvedValue = "true"
    return ThreeStateBooleanPropertyEditorModel(property)
  }

  @Test
  fun testStateChangedShouldUpdatePropertyValue() {
    val model = createModel()
    val editor = PropertyThreeStateCheckBox(model, EditorContext.STAND_ALONE_EDITOR)
    editor.state = DONT_CARE
    assertThat(model.property.value).isNull()
    editor.state = NOT_SELECTED
    assertThat(model.property.value).isEqualTo("false")
    editor.state = SELECTED
    assertThat(model.property.value).isEqualTo("true")
  }

  @Test
  fun testValueChangedNotificationShouldNotUpdatePropertyValue() {
    val model = createModel()
    PropertyThreeStateCheckBox(model, EditorContext.STAND_ALONE_EDITOR)
    model.refresh()
    assertThat(model.property.value).isEqualTo("@bool/boolValue")
  }

  @Test
  fun testFocusLostAfterStateChangeDoesNotRevert() {
    val property = FakePropertyItem(SdkConstants.ANDROID_URI, SdkConstants.ATTR_INDETERMINATE, null)
    val model = ThreeStateBooleanPropertyEditorModel(property)
    val editor = PropertyThreeStateCheckBox(model, EditorContext.TABLE_EDITOR)
    editor.state = SELECTED
    assertThat(property.value).isEqualTo(SdkConstants.VALUE_TRUE)
    assertThat(property.updateCount).isEqualTo(1)

    // resolvedValue updated synchronously: focusLost must not revert to the old text.
    model.focusLost()
    assertThat(property.value).isEqualTo(SdkConstants.VALUE_TRUE)
    assertThat(property.updateCount).isEqualTo(1)
  }

  @Test
  fun testFocusLostWhileAsyncWritePendingDoesNotDuplicateWrite() {
    val property =
      object : FakePropertyItem(SdkConstants.ANDROID_URI, SdkConstants.ATTR_INDETERMINATE, null) {
        override var value: String?
          get() = super.value
          set(value) {
            val staleResolved = resolvedValue
            super.value = value
            // Simulate an async PropertyItem whose resolvedValue has not refreshed yet.
            resolvedValue = staleResolved
          }
      }
    val model = ThreeStateBooleanPropertyEditorModel(property)
    val editor = PropertyThreeStateCheckBox(model, EditorContext.TABLE_EDITOR)
    editor.state = SELECTED
    assertThat(property.value).isEqualTo(SdkConstants.VALUE_TRUE)
    assertThat(property.updateCount).isEqualTo(1)

    // Simulates PTableImpl.removeEditor() firing focusLost() while resolvedValue is still stale: must neither revert nor duplicate write.
    model.focusLost()
    assertThat(property.value).isEqualTo(SdkConstants.VALUE_TRUE)
    assertThat(property.updateCount).isEqualTo(1)
  }

  @Test
  fun testReentrantFocusLostDuringStateChangeDoesNotDuplicateWrite() {
    lateinit var model: ThreeStateBooleanPropertyEditorModel
    val property =
      object : FakePropertyItem(SdkConstants.ANDROID_URI, SdkConstants.ATTR_INDETERMINATE, null) {
        override var value: String?
          get() = super.value
          set(value) {
            model.focusLost()
            super.value = value
          }
      }
    model = ThreeStateBooleanPropertyEditorModel(property)
    val editor = PropertyThreeStateCheckBox(model, EditorContext.TABLE_EDITOR)
    editor.state = SELECTED
    assertThat(property.value).isEqualTo(SdkConstants.VALUE_TRUE)
    assertThat(property.updateCount).isEqualTo(1)
  }
}
