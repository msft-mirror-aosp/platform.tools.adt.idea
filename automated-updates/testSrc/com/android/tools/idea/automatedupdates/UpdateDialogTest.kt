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
package com.android.tools.idea.automatedupdates

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Constraints
import com.android.tools.adtui.compose.utils.StudioComposeTestRule.Companion.createStudioComposeTestRule
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test

class UpdateDialogTest {
  @get:Rule val composeTestRule = createStudioComposeTestRule()

  @Test
  fun dialogContent_rendersDefaultMockupDetails() {
    val data = UpdateDialogData()
    val state = UpdateDialogState()

    composeTestRule.setContent(darkMode = true) { UpdateDialogContent(data = data, state = state) }

    composeTestRule.onNodeWithTag("android_studio_icon").assertIsDisplayed()
    composeTestRule.onNodeWithText("Android Studio Rabbit 4 is ready to install").assertIsDisplayed()
    composeTestRule.onNodeWithText("Available: Android Studio Rabbit 4 | 2026.2.4 Canary 4 (Build #AI-262.9541.22)").assertIsDisplayed()
    composeTestRule
      .onNodeWithText("Current version: Android Studio Rabbit 1 | 2026.2.1 Canary 1 (Build #AI-262.9437.185)")
      .assertIsDisplayed()
    composeTestRule.onNodeWithTag("patch_available_icon").assertIsDisplayed()
    composeTestRule.onNodeWithText("Incremental Patch Available (74 MB)").assertIsDisplayed()
    composeTestRule.onNodeWithText("Enable Automated Updates").assertIsDisplayed()
    composeTestRule
      .onNodeWithText("Updates will be downloaded automatically in the background and applied after restart.")
      .assertIsDisplayed()
    composeTestRule.onNodeWithText("CHOOSE AN ACTION:").assertIsDisplayed()
    composeTestRule.onNodeWithTag("automated_updates_checkbox").assertIsOn()
    composeTestRule.onNodeWithTag("action_install_now").assertIsSelected()
    composeTestRule.onNodeWithTag("action_skip_version").assertIsNotSelected()
    composeTestRule.onNodeWithTag("action_remind_later").assertIsNotSelected()
  }

  @Test
  fun dialogContent_togglesCheckboxAndSwitchesSelectedAction() {
    val data = UpdateDialogData()
    val state = UpdateDialogState()

    composeTestRule.setContent(darkMode = false) { UpdateDialogContent(data = data, state = state) }

    composeTestRule.onNodeWithTag("automated_updates_checkbox").performClick()
    assertThat(state.automatedUpdatesEnabled).isFalse()
    composeTestRule.onNodeWithTag("automated_updates_checkbox").assertIsOff()

    composeTestRule.onNodeWithTag("action_skip_version").performClick()
    assertThat(state.selectedAction).isEqualTo(UpdateActionOption.SKIP_VERSION)
    composeTestRule.onNodeWithTag("action_skip_version").assertIsSelected()
    composeTestRule.onNodeWithTag("action_install_now").assertIsNotSelected()

    composeTestRule.onNodeWithTag("action_remind_later").performTouchInput { click(Offset(4f, 4f)) }
    assertThat(state.selectedAction).isEqualTo(UpdateActionOption.REMIND_LATER)
    composeTestRule.onNodeWithTag("action_remind_later").assertIsSelected()
    composeTestRule.onNodeWithTag("action_skip_version").assertIsNotSelected()
  }

  @Test
  fun dialogContent_formatsCombinedAndShortVersionStrings() {
    val data =
      UpdateDialogData(
        availableVersionShortName = "Rabbit 2",
        availableVersion = "Rabbit 2 | 2026.2.2 Patch 1",
        availableVersionBuild = "AI-262.9480.12",
        currentVersion = "Rabbit 1 | 2026.2.1 Canary 1",
        currentVersionBuild = "AI-262.9437.185",
        patchSize = "51.8",
      )
    val state = UpdateDialogState()

    composeTestRule.setContent(darkMode = true) { UpdateDialogContent(data = data, state = state) }

    composeTestRule.onNodeWithText("Android Studio Rabbit 2 is ready to install").assertIsDisplayed()
    composeTestRule.onNodeWithText("Available: Android Studio Rabbit 2 | 2026.2.2 Patch 1 (Build #AI-262.9480.12)").assertIsDisplayed()
    composeTestRule.onNodeWithText("Incremental Patch Available (51.8 MB)").assertIsDisplayed()
    composeTestRule.onNodeWithText("Install Android Studio Rabbit 2", substring = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("Download patch (51.8 MB) and update this installation now.", substring = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("Ignore this update and do not notify me again for Rabbit 2.", substring = true).assertIsDisplayed()
  }

  @Test
  fun dialogContent_measuresWithUnboundedConstraintsForDialogPack() {
    var measuredHeight = 0

    composeTestRule.setContent(darkMode = true) {
      Layout(content = { UpdateDialogContent(data = UpdateDialogData(), state = UpdateDialogState()) }) { measurables, _ ->
        val placeable = measurables.single().measure(Constraints())
        measuredHeight = placeable.height
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
      }
    }

    composeTestRule.waitForIdle()
    assertThat(measuredHeight).isGreaterThan(0)
  }
}
