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
package com.android.tools.idea.compose.meshgradient

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.compose.preview.message
import com.android.tools.idea.testing.AndroidProjectRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class StandardGradientEditorScreenTest {
  private val projectRule = AndroidProjectRule.inMemory()
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(projectRule).around(composeTestRule)

  @Test
  fun colorsTitleExposesHeadingSemantics() {
    val state = GradientEditorState().apply { currentType = GradientType.LINEAR }
    composeTestRule.setContent {
      StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
    }

    composeTestRule.waitForIdle()
    val colorsTitleNode = composeTestRule.onNodeWithText(message("gradient.editor.brush.colors")).assertIsDisplayed()
    assertTrue(SemanticsProperties.Heading in colorsTitleNode.fetchSemanticsNode().config)

    val previewSizeLabelNode = composeTestRule.onNodeWithText(message("gradient.editor.brush.preview.size")).assertIsDisplayed()
    assertFalse(SemanticsProperties.Heading in previewSizeLabelNode.fetchSemanticsNode().config)
  }
}
