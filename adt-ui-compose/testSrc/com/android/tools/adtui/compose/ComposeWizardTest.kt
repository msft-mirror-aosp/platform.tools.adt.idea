/*
 * Copyright (C) 2024 The Android Open Source Project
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
package com.android.tools.adtui.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.requestFocus
import com.android.tools.adtui.compose.utils.StudioComposeTestRule.Companion.createStudioComposeTestRule
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.isActive
import org.jetbrains.jewel.ui.component.ListComboBox
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.junit.Rule
import org.junit.Test

class ComposeWizardTest {
  @get:Rule val composeTestRule = createStudioComposeTestRule()

  @Test
  fun enter() {
    val wizard = TestComposeWizard {
      val focusRequester = remember { FocusRequester() }
      TextField(TextFieldState("abcd"), Modifier.focusRequester(focusRequester))
      LaunchedEffect(Unit) { focusRequester.requestFocus() }
      nextAction = WizardAction { close() }
    }

    composeTestRule.setContent { wizard.Content() }

    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("abcd").performKeyInput { keyPress(Key.Enter) }

    wizard.awaitClose(5.seconds)
  }

  @Test
  fun escape() {
    val wizard = TestComposeWizard {
      val focusRequester = remember { FocusRequester() }
      TextField(TextFieldState("abcd"), Modifier.focusRequester(focusRequester))
      LaunchedEffect(Unit) { focusRequester.requestFocus() }
    }

    composeTestRule.setContent { wizard.Content() }

    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("abcd").performKeyInput { keyPress(Key.Escape) }

    wizard.awaitClose(5.seconds)
  }

  @Test(expected = TimeoutException::class)
  fun escapeIgnoredWhenCancelDisabled() {
    val wizard = TestComposeWizard {
      val focusRequester = remember { FocusRequester() }
      TextField(TextFieldState("abcd"), Modifier.focusRequester(focusRequester))
      LaunchedEffect(Unit) { focusRequester.requestFocus() }
      cancelButtonEnabled = false
    }

    composeTestRule.setContent { wizard.Content() }

    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("abcd").performKeyInput { keyPress(Key.Escape) }

    wizard.awaitClose(1.seconds)
  }

  @Test
  fun finish() {
    val wizard = TestComposeWizard {
      Text("First")
      nextAction = WizardAction {
        pushPage {
          Text("Second")
          enterTerminalState()
        }
      }
    }

    composeTestRule.setContent { wizard.Content() }

    composeTestRule.onNodeWithText("First").assertIsDisplayed()
    composeTestRule.onNodeWithText("Cancel").assertIsEnabled()
    composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Finish").assertDoesNotExist()
    composeTestRule.onNodeWithText("Next").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("First").assertDoesNotExist()
    composeTestRule.onNodeWithText("Second").assertIsDisplayed()
    composeTestRule.onNodeWithText("Cancel").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Next").assertDoesNotExist()
    composeTestRule.onNodeWithText("Finish").performClick()

    wizard.awaitClose(5.seconds)
  }

  @Test
  fun enterInListComboBoxSelectsItemWithoutSubmitting() {
    var selectedIndex by mutableIntStateOf(0)
    var nextInvoked = false
    val wizard = TestComposeWizard {
      ListComboBox(
        items = listOf("First", "Second"),
        selectedIndex = selectedIndex,
        onSelectedItemChange = { selectedIndex = it },
        modifier = Modifier.testTag("combo"),
      )
      nextAction = WizardAction {
        nextInvoked = true
        close()
      }
    }

    composeTestRule.setContent { wizard.Content() }

    composeTestRule.onNodeWithTag("combo").performClick()
    composeTestRule.onNodeWithText("Second").assertIsDisplayed()

    @OptIn(ExperimentalTestApi::class)
    composeTestRule.onNodeWithTag("combo").performKeyInput {
      keyPress(Key.DirectionDown)
      keyPress(Key.Enter)
    }
    composeTestRule.waitForIdle()

    assertThat(selectedIndex).isEqualTo(1)
    assertThat(nextInvoked).isFalse()
    assertThat(wizard.coroutineScope.isActive).isTrue()
    composeTestRule.onNodeWithText("First").assertDoesNotExist()

    // Pressing Enter again with the popup closed still submits the wizard.
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithTag("combo").performKeyInput { keyPress(Key.Enter) }

    wizard.awaitClose(5.seconds)
    assertThat(nextInvoked).isTrue()
  }

  @Test
  fun escapeInListComboBoxClosesPopupWithoutCanceling() {
    val wizard = TestComposeWizard {
      ListComboBox(
        items = listOf("First", "Second"),
        selectedIndex = 0,
        onSelectedItemChange = {},
        modifier = Modifier.testTag("combo"),
      )
    }

    composeTestRule.setContent { wizard.Content() }

    composeTestRule.onNodeWithTag("combo").performClick()
    composeTestRule.onNodeWithText("Second").assertIsDisplayed()

    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithTag("combo").performKeyInput { keyPress(Key.Escape) }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Second").assertDoesNotExist()
    assertThat(wizard.coroutineScope.isActive).isTrue()

    // Pressing Escape again with the popup closed still cancels the wizard.
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithTag("combo").performKeyInput { keyPress(Key.Escape) }

    wizard.awaitClose(5.seconds)
  }

  @Test
  fun strayKeyUpDoesNotSubmitOrCancel() {
    var nextInvoked = false
    val outsideFocusRequester = FocusRequester()
    val insideFocusRequester = FocusRequester()
    val wizard = TestComposeWizard {
      TextField(TextFieldState("inside"), Modifier.focusRequester(insideFocusRequester))
      nextAction = WizardAction {
        nextInvoked = true
        close()
      }
    }

    composeTestRule.setContent {
      Column {
        TextField(TextFieldState("outside"), Modifier.focusRequester(outsideFocusRequester))
        wizard.Content()
      }
    }

    // KeyDown occurs outside the wizard, then focus moves inside before KeyUp.
    composeTestRule.runOnIdle { outsideFocusRequester.requestFocus() }
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("outside").performKeyInput { keyDown(Key.Enter) }
    composeTestRule.runOnIdle { insideFocusRequester.requestFocus() }
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("inside").performKeyInput { keyUp(Key.Enter) }
    composeTestRule.waitForIdle()

    assertThat(nextInvoked).isFalse()
    assertThat(wizard.coroutineScope.isActive).isTrue()

    composeTestRule.runOnIdle { outsideFocusRequester.requestFocus() }
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("outside").performKeyInput { keyDown(Key.Escape) }
    composeTestRule.runOnIdle { insideFocusRequester.requestFocus() }
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("inside").performKeyInput { keyUp(Key.Escape) }
    composeTestRule.waitForIdle()

    assertThat(wizard.coroutineScope.isActive).isTrue()
  }

  @Test
  fun focusLossClearsPendingKeyDown() {
    var nextInvoked = false
    val outsideFocusRequester = FocusRequester()
    val insideFocusRequester = FocusRequester()
    val wizard = TestComposeWizard {
      TextField(TextFieldState("inside"), Modifier.focusRequester(insideFocusRequester))
      nextAction = WizardAction {
        nextInvoked = true
        close()
      }
    }

    composeTestRule.setContent {
      Column {
        TextField(TextFieldState("outside"), Modifier.focusRequester(outsideFocusRequester))
        wizard.Content()
      }
    }

    composeTestRule.runOnIdle { insideFocusRequester.requestFocus() }
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("inside").performKeyInput { keyDown(Key.Enter) }
    composeTestRule.runOnIdle { outsideFocusRequester.requestFocus() }
    composeTestRule.runOnIdle { insideFocusRequester.requestFocus() }
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("inside").performKeyInput { keyUp(Key.Enter) }
    composeTestRule.waitForIdle()

    assertThat(nextInvoked).isFalse()
    assertThat(wizard.coroutineScope.isActive).isTrue()
  }

  @Test
  fun pageChangeClearsPendingKeyDown() {
    val wizard = TestComposeWizard { Text("First") }

    composeTestRule.setContent { wizard.Content() }

    // Focus a button in WizardButtonBar so focus stays inside the wizard across the page transition.
    composeTestRule.onNodeWithText("Cancel").requestFocus()
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("Cancel").performKeyInput { keyDown(Key.Escape) }
    composeTestRule.runOnIdle { wizard.pushPage { Text("Second") } }
    composeTestRule.onNodeWithText("Second").assertIsDisplayed()
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("Cancel").performKeyInput { keyUp(Key.Escape) }
    composeTestRule.waitForIdle()

    assertThat(wizard.coroutineScope.isActive).isTrue()
  }

  @Test
  fun consumedKeyDownClearsPreviousPendingKeyDown() {
    var consumeKeyDown = false
    var consumeKeyUp = true
    var nextInvoked = false
    val focusRequester = FocusRequester()
    val wizard = TestComposeWizard {
      TextField(
        TextFieldState("field"),
        Modifier.focusRequester(focusRequester).onKeyEvent {
          it.key == Key.Enter && ((it.type == KeyEventType.KeyDown && consumeKeyDown) || (it.type == KeyEventType.KeyUp && consumeKeyUp))
        },
      )
      nextAction = WizardAction {
        nextInvoked = true
        close()
      }
    }

    composeTestRule.setContent { wizard.Content() }

    // First press leaves Key.Enter pending (unconsumed KeyDown, consumed KeyUp).
    composeTestRule.runOnIdle { focusRequester.requestFocus() }
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("field").performKeyInput { keyPress(Key.Enter) }

    // Second press has a consumed KeyDown followed by an unconsumed KeyUp; must not submit using the stale KeyDown.
    consumeKeyDown = true
    consumeKeyUp = false
    @OptIn(ExperimentalTestApi::class) composeTestRule.onNodeWithText("field").performKeyInput { keyPress(Key.Enter) }
    composeTestRule.waitForIdle()

    assertThat(nextInvoked).isFalse()
    assertThat(wizard.coroutineScope.isActive).isTrue()
  }
}
