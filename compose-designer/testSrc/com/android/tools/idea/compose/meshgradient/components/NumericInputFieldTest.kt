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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.compose.preview.message
import com.intellij.testFramework.ApplicationRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class NumericInputFieldTest {
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(ApplicationRule()).around(composeTestRule)

  private fun fieldText(): String =
    composeTestRule.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

  @Test
  fun valueNormalizedBackToThePreviousOneReplacesTheTypedText() {
    var value by mutableIntStateOf(3)
    val updates = mutableListOf<Int?>()
    val format = intFormat()
    composeTestRule.setContent {
      NumericInputField(
        value = value,
        format = format,
        onUpdate = {
          updates.add(it)
          // Values above 3 are rejected, so the stored value does not change.
          value = minOf(it ?: value, 3)
        },
      )
    }

    val field = composeTestRule.onNode(hasSetTextAction())
    field.performSemanticsAction(SemanticsActions.RequestFocus)
    field.performTextReplacement("5")
    field.performImeAction()
    composeTestRule.waitForIdle()

    assertEquals(listOf<Int?>(5), updates)
    assertEquals(3, value)
    assertEquals("3", fieldText())
    field.assertIsFocused()
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun escapeRevertsEditsWhileKeepingFocus() {
    var value by mutableIntStateOf(3)
    val format = intFormat()
    composeTestRule.setContent { NumericInputField(value = value, format = format, onUpdate = { if (it != null) value = it }) }

    val field = composeTestRule.onNode(hasSetTextAction())
    field.performSemanticsAction(SemanticsActions.RequestFocus)
    field.performTextReplacement("9")
    field.performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()

    assertEquals(3, value)
    assertEquals("3", fieldText())
    field.assertIsFocused()
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun semanticsExposeContentDescriptionAutoPlaceholderAndInvalidError() {
    var value by mutableStateOf<Float?>(null)
    composeTestRule.setContent {
      Column {
        OptionalFloatInputField(
          value = value,
          autoPlaceholder = "Auto",
          paramName = "X",
          contentDescription = "Start Offset X",
          onUpdate = { value = it },
        )
      }
    }

    val field = composeTestRule.onNodeWithContentDescription("Start Offset X")
    assertEquals("Auto", field.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    assertFalse(SemanticsProperties.Error in field.fetchSemanticsNode().config)

    field.performSemanticsAction(SemanticsActions.RequestFocus)
    field.performTextReplacement("-")
    composeTestRule.waitForIdle()
    field.assertIsFocused()
    assertEquals(message("gradient.editor.input.invalid"), field.fetchSemanticsNode().config[SemanticsProperties.Error])

    field.performImeAction()
    composeTestRule.waitForIdle()
    assertEquals(message("gradient.editor.input.invalid"), field.fetchSemanticsNode().config[SemanticsProperties.Error])

    field.performTextReplacement("12")
    composeTestRule.waitForIdle()
    assertFalse(SemanticsProperties.Error in field.fetchSemanticsNode().config)

    field.performTextReplacement("-")
    composeTestRule.waitForIdle()
    assertEquals(message("gradient.editor.input.invalid"), field.fetchSemanticsNode().config[SemanticsProperties.Error])

    field.performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()
    field.assertIsFocused()
    assertFalse(SemanticsProperties.Error in field.fetchSemanticsNode().config)
  }

  @Test
  fun clearingRequiredFieldSetsErrorWhileFocusedUnlikeOptionalField() {
    var dimension by mutableIntStateOf(3)
    var requiredFloat by mutableStateOf(1f)
    var optionalFloat by mutableStateOf<Float?>(2f)
    composeTestRule.setContent {
      Column {
        DimensionInputField(
          value = dimension,
          min = 2,
          max = 10,
          paramName = "R",
          contentDescription = "Rows",
          onUpdate = { dimension = it },
        )
        FloatInputField(
          value = requiredFloat,
          paramName = "X",
          contentDescription = "Required X",
          onUpdate = { requiredFloat = it },
        )
        OptionalFloatInputField(
          value = optionalFloat,
          autoPlaceholder = "Auto",
          paramName = "Y",
          contentDescription = "Optional Y",
          onUpdate = { optionalFloat = it },
        )
      }
    }

    val rowsField = composeTestRule.onNodeWithContentDescription("Rows")
    rowsField.performSemanticsAction(SemanticsActions.RequestFocus)
    rowsField.performTextReplacement("")
    composeTestRule.waitForIdle()
    rowsField.assertIsFocused()
    assertEquals(
      message("gradient.editor.input.invalid.range", "2", "10"),
      rowsField.fetchSemanticsNode().config[SemanticsProperties.Error],
    )

    val requiredFloatField = composeTestRule.onNodeWithContentDescription("Required X")
    requiredFloatField.performSemanticsAction(SemanticsActions.RequestFocus)
    requiredFloatField.performTextReplacement("")
    composeTestRule.waitForIdle()
    requiredFloatField.assertIsFocused()
    assertEquals(message("gradient.editor.input.invalid"), requiredFloatField.fetchSemanticsNode().config[SemanticsProperties.Error])

    val optionalFloatField = composeTestRule.onNodeWithContentDescription("Optional Y")
    optionalFloatField.performSemanticsAction(SemanticsActions.RequestFocus)
    optionalFloatField.performTextReplacement("")
    composeTestRule.waitForIdle()
    optionalFloatField.assertIsFocused()
    assertFalse(SemanticsProperties.Error in optionalFloatField.fetchSemanticsNode().config)
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun visibleErrorTextAppearsOnInvalidInputAndClearsOnValidInputOrEscape() {
    var rows by mutableIntStateOf(3)
    var offset by mutableStateOf<Float?>(null)
    var rowsError by mutableStateOf<String?>(null)
    var offsetError by mutableStateOf<String?>(null)
    composeTestRule.setContent {
      Column {
        DimensionInputField(
          value = rows,
          min = 2,
          max = 10,
          paramName = "R",
          contentDescription = "Rows",
          onErrorChanged = { rowsError = it },
          onUpdate = { rows = it },
        )
        FieldErrorText(rowsError)
        OptionalFloatInputField(
          value = offset,
          autoPlaceholder = "Auto",
          paramName = "X",
          contentDescription = "Start Offset X",
          onErrorChanged = { offsetError = it },
          onUpdate = { offset = it },
        )
        FieldErrorText(offsetError)
      }
    }

    val rangeError = message("gradient.editor.input.invalid.range", "2", "10")
    val genericError = message("gradient.editor.input.invalid")
    composeTestRule.onNodeWithText(rangeError).assertDoesNotExist()
    composeTestRule.onNodeWithText(genericError).assertDoesNotExist()

    val rowsField = composeTestRule.onNodeWithContentDescription("Rows")
    rowsField.performSemanticsAction(SemanticsActions.RequestFocus)
    rowsField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(rangeError).assertIsDisplayed()

    rowsField.performTextReplacement("5")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(rangeError).assertDoesNotExist()

    val offsetField = composeTestRule.onNodeWithContentDescription("Start Offset X")
    offsetField.performSemanticsAction(SemanticsActions.RequestFocus)
    offsetField.performTextReplacement("-")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(genericError).assertIsDisplayed()

    offsetField.performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(genericError).assertDoesNotExist()
  }

  @Test
  fun visibleErrorTextDoesNotAppearForEmptyOptionalField() {
    var radius by mutableStateOf<Float?>(2f)
    var radiusError by mutableStateOf<String?>(null)
    composeTestRule.setContent {
      Column {
        OptionalFloatInputField(
          value = radius,
          autoPlaceholder = "Infinite",
          min = 0.01f,
          paramName = "R",
          contentDescription = "Radius",
          onErrorChanged = { radiusError = it },
          onUpdate = { radius = it },
        )
        FieldErrorText(radiusError)
      }
    }

    val minError = message("gradient.editor.input.invalid.min", "0.01")
    val radiusField = composeTestRule.onNodeWithContentDescription("Radius")
    radiusField.performSemanticsAction(SemanticsActions.RequestFocus)
    radiusField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(minError).assertDoesNotExist()
    assertFalse(SemanticsProperties.Error in radiusField.fetchSemanticsNode().config)

    radiusField.performTextReplacement(".")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(minError).assertIsDisplayed()

    radiusField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(minError).assertDoesNotExist()
  }

  @Test
  fun transientInvalidInputWithinDebounceProducesNoAnnouncements() {
    var rows by mutableIntStateOf(3)
    var offset by mutableStateOf<Float?>(null)
    var rowsError by mutableStateOf<String?>(null)
    var offsetError by mutableStateOf<String?>(null)
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        Column {
          DimensionInputField(
            value = rows,
            min = 2,
            max = 10,
            paramName = "R",
            contentDescription = "Rows",
            onErrorChanged = { rowsError = it },
            onUpdate = { rows = it },
          )
          FieldErrorText(rowsError)
          OptionalFloatInputField(
            value = offset,
            autoPlaceholder = "Auto",
            paramName = "X",
            contentDescription = "Start Offset X",
            onErrorChanged = { offsetError = it },
            onUpdate = { offset = it },
          )
          FieldErrorText(offsetError)
        }
      }
    }

    val offsetField = composeTestRule.onNodeWithContentDescription("Start Offset X")
    offsetField.performSemanticsAction(SemanticsActions.RequestFocus)
    offsetField.performTextReplacement("-")
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds - 100)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)

    offsetField.performTextReplacement("-5")
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds + 100)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)

    val rowsField = composeTestRule.onNodeWithContentDescription("Rows")
    rowsField.performSemanticsAction(SemanticsActions.RequestFocus)
    rowsField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds - 100)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)

    rowsField.performTextReplacement("4")
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds + 100)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)
  }

  @Test
  fun persistentInvalidInputAnnouncesOnceAfterDelayAndClearingDoesNotReannounce() {
    var rows by mutableIntStateOf(3)
    var rowsError by mutableStateOf<String?>(null)
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        Column {
          DimensionInputField(
            value = rows,
            min = 2,
            max = 10,
            paramName = "R",
            contentDescription = "Rows",
            onErrorChanged = { rowsError = it },
            onUpdate = { rows = it },
          )
          FieldErrorText(rowsError)
        }
      }
    }

    val expectedError = message("gradient.editor.input.invalid.range", "2", "10")
    val rowsField = composeTestRule.onNodeWithContentDescription("Rows")
    rowsField.performSemanticsAction(SemanticsActions.RequestFocus)
    rowsField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds - 100)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)

    composeTestRule.mainClock.advanceTimeBy(200)
    composeTestRule.waitForIdle()
    assertEquals(listOf(expectedError), announcements)

    rowsField.performTextReplacement("5")
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds + 100)
    composeTestRule.waitForIdle()
    assertEquals(listOf(expectedError), announcements)
  }

  @Test
  fun clearingOptionalFieldProducesNoAnnouncementsAfterDelay() {
    var radius by mutableStateOf<Float?>(2f)
    var radiusError by mutableStateOf<String?>(null)
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        Column {
          OptionalFloatInputField(
            value = radius,
            autoPlaceholder = "Infinite",
            min = 0.01f,
            paramName = "R",
            contentDescription = "Radius",
            onErrorChanged = { radiusError = it },
            onUpdate = { radius = it },
          )
          FieldErrorText(radiusError)
        }
      }
    }

    val radiusField = composeTestRule.onNodeWithContentDescription("Radius")
    radiusField.performSemanticsAction(SemanticsActions.RequestFocus)
    radiusField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds * 2)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)
  }

  @Test
  fun fieldErrorTextWithConstantKeyReannouncesAfterClearingAndSuppressesLabelOnlyUpdates() {
    var error by mutableStateOf<String?>(null)
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        FieldErrorText(errorMessage = error, announcementKey = "constant-key")
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds * 2)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)

    error = "Stop 2: invalid"
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds + 100)
    composeTestRule.waitForIdle()
    assertEquals(listOf("Stop 2: invalid"), announcements)

    error = "Stop 1: invalid"
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds * 2)
    composeTestRule.waitForIdle()
    assertEquals(listOf("Stop 2: invalid"), announcements)

    error = null
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds * 2)
    composeTestRule.waitForIdle()
    assertEquals(listOf("Stop 2: invalid"), announcements)

    error = "Stop 1: invalid"
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds + 100)
    composeTestRule.waitForIdle()
    assertEquals(listOf("Stop 2: invalid", "Stop 1: invalid"), announcements)
  }
}
