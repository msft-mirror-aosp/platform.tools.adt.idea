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
package com.android.tools.idea.compose.meshgradient.components

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.compose.meshgradient.GradientType
import com.intellij.testFramework.ApplicationRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class GradientTypeSelectorTest {
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(ApplicationRule()).around(composeTestRule)

  @Test
  fun rendersAllTypesAndClickingUpdatesSelection() {
    var selectedType by mutableStateOf(GradientType.MESH)
    val callbacks = mutableListOf<GradientType>()
    composeTestRule.setContent {
      GradientTypeSelector(
        availableTypes = GradientType.entries,
        selectedType = selectedType,
        onTypeSelected = {
          selectedType = it
          callbacks.add(it)
        },
      )
    }

    composeTestRule.onNodeWithText("Mesh").assertIsSelected()
    composeTestRule.onNodeWithText("Linear").assertIsNotSelected()
    composeTestRule.onNodeWithText("Radial").assertIsNotSelected()
    composeTestRule.onNodeWithText("Sweep").assertIsNotSelected()

    composeTestRule.onNodeWithText("Radial").performClick()
    composeTestRule.waitForIdle()

    assertEquals(listOf(GradientType.RADIAL), callbacks)
    assertEquals(GradientType.RADIAL, selectedType)
    composeTestRule.onNodeWithText("Mesh").assertIsNotSelected()
    composeTestRule.onNodeWithText("Radial").assertIsSelected()
  }

  @Test
  fun rendersOnlyBrushTypesWithoutMesh() {
    composeTestRule.setContent {
      GradientTypeSelector(
        availableTypes = listOf(GradientType.LINEAR, GradientType.RADIAL, GradientType.SWEEP),
        selectedType = GradientType.LINEAR,
        onTypeSelected = {},
      )
    }

    composeTestRule.onNodeWithText("Mesh").assertDoesNotExist()
    composeTestRule.onNodeWithText("Linear").assertIsSelected()
    composeTestRule.onNodeWithText("Radial").assertIsNotSelected()
    composeTestRule.onNodeWithText("Sweep").assertIsNotSelected()
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun exposesContentDescriptionAndSupportsArrowKeyNavigation() {
    var selectedType by mutableStateOf(GradientType.MESH)
    composeTestRule.setContent {
      GradientTypeSelector(
        availableTypes = GradientType.entries,
        selectedType = selectedType,
        onTypeSelected = { selectedType = it },
      )
    }

    val selectorNode = composeTestRule.onNodeWithContentDescription("Gradient Type")
    selectorNode.assertExists()

    val focusableRow = composeTestRule.onNode(hasContentDescription("Gradient Type") and isFocusable())
    focusableRow.performSemanticsAction(SemanticsActions.RequestFocus)
    composeTestRule.waitForIdle()
    focusableRow.assertIsFocused()

    focusableRow.performKeyInput { pressKey(Key.DirectionRight) }
    composeTestRule.waitForIdle()
    assertEquals(GradientType.LINEAR, selectedType)
    composeTestRule.onNodeWithText("Linear").assertIsSelected()
    focusableRow.assertIsFocused()

    focusableRow.performKeyInput { pressKey(Key.DirectionLeft) }
    composeTestRule.waitForIdle()
    assertEquals(GradientType.MESH, selectedType)
    composeTestRule.onNodeWithText("Mesh").assertIsSelected()
    focusableRow.assertIsFocused()
  }

  @Test
  fun clickingSegmentClearsFocusFromPendingInputFieldBeforeSwitchingType() {
    var selectedType by mutableStateOf(GradientType.LINEAR)
    var committedValue = 0.25f
    val events = mutableListOf<String>()
    composeTestRule.setContent {
      Column {
        GradientTypeSelector(
          availableTypes = listOf(GradientType.LINEAR, GradientType.RADIAL, GradientType.SWEEP),
          selectedType = selectedType,
          onTypeSelected = {
            selectedType = it
            events.add("select:$it")
          },
        )
        FloatInputField(
          value = committedValue,
          min = 0f,
          max = 1f,
          contentDescription = "Stop Position",
          commitWhileEditing = false,
          onUpdate = {
            committedValue = it
            events.add("commit:$it")
          },
        )
      }
    }

    val field = composeTestRule.onNodeWithContentDescription("Stop Position")
    field.performSemanticsAction(SemanticsActions.RequestFocus)
    field.performTextReplacement("0.75")
    composeTestRule.waitForIdle()
    assertEquals(0.25f, committedValue, 1e-4f)

    composeTestRule.onNodeWithText("Radial").performClick()
    composeTestRule.waitForIdle()

    field.assertIsNotFocused()
    assertEquals(0.75f, committedValue, 1e-4f)
    assertEquals(GradientType.RADIAL, selectedType)
    assertEquals(listOf("commit:0.75", "select:RADIAL"), events)
  }
}
