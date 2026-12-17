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

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.testing.AndroidProjectRule
import com.intellij.CommonBundle
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.runInEdtAndWait
import javax.swing.Action
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class GradientEditorPlaygroundDialogTest {
  private val projectRule = AndroidProjectRule.inMemory()
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(projectRule).around(composeTestRule)

  @Test
  fun dialogUsesLocalizedTitleAndTypeNames() = withPlaygroundDialog { dialog ->
    assertEquals("Gradient Editor", dialog.title)
    assertEquals(listOf("Mesh", "Linear", "Radial", "Sweep"), GradientType.entries.map { it.shortName })
    assertEquals(
      listOf("Mesh Gradient", "Linear Gradient", "Radial Gradient", "Sweep Gradient"),
      GradientType.entries.map { it.displayName },
    )
  }

  @Test
  fun defaultsToMeshGradientType() = withPlaygroundDialog { dialog ->
    assertEquals(GradientType.MESH, dialog.state.currentType)
  }

  @Test
  fun dialogShowsOnlyCloseAction() = withPlaygroundDialog { dialog ->
    val actionNames = dialog.dialogActions().map { it.getValue(Action.NAME) }
    assertEquals(listOf(CommonBundle.getCloseButtonText()), actionNames)
  }

  @Test
  fun gradientEditorContentForBrushShowsOnlyBrushTypesAndSwitchesScreen() {
    val brushInput = createBrushInput()
    val state = GradientEditorState().apply { currentType = GradientType.LINEAR }
    composeTestRule.setContent { GradientEditorContent(projectRule.project, state, brushInput) }

    composeTestRule.onNodeWithText("Mesh").assertDoesNotExist()
    composeTestRule.onNodeWithText("Linear").assertIsSelected()
    composeTestRule.onNodeWithText("Radial").assertExists()
    composeTestRule.onNodeWithText("Sweep").assertExists()

    composeTestRule.onNodeWithText("Radial").performClick()
    composeTestRule.waitForIdle()

    assertEquals(GradientType.RADIAL, state.currentType)
    composeTestRule.onNodeWithText("Radial").assertIsSelected()
    composeTestRule.onNodeWithText("Radius").assertExists()
  }

  @Test
  fun gradientEditorContentForMeshHidesTypeSelectorAndShowsMeshScreen() {
    val meshInput = createMeshInput()
    val state = GradientEditorState().apply { currentType = GradientType.MESH }
    composeTestRule.setContent { GradientEditorContent(projectRule.project, state, meshInput) }

    composeTestRule.onNodeWithContentDescription("Gradient Type").assertDoesNotExist()
    composeTestRule.onNodeWithText("Linear").assertDoesNotExist()
    composeTestRule.onNodeWithText("Rows", useUnmergedTree = true).assertExists()
    composeTestRule.onNodeWithText("Cols", useUnmergedTree = true).assertExists()
  }

  private fun createBrushInput(): GradientEditorInput.Brush = runReadActionBlocking {
    val file =
      KtPsiFactory(projectRule.project)
        .createFile(
          "Brush.kt",
          """
          import androidx.compose.ui.graphics.Brush
          import androidx.compose.ui.graphics.Color
          val b = Brush.linearGradient(colors = listOf(Color.Red, Color.Blue))
          """
            .trimIndent(),
        )
    val call = PsiTreeUtil.findChildOfType(file, KtCallExpression::class.java)!!
    val parsedBrush =
      ParsedBrush(
        callPointer = SmartPointerManager.createPointer(call),
        function = "linearGradient",
        gradient =
          Gradient.LinearGradient(
            colors = listOf(Color.Red, Color.Blue),
            start = Offset.Zero,
            end = Offset(100f, 100f),
          ),
        colors =
          ParsedColors(isStops = false, argument = null, varargStops = emptyList(), isDirect = true, elementParsed = listOf(true, true)),
        arguments = emptyMap(),
      )
    GradientEditorInput.Brush(parsedBrush, emptyList())
  }

  private fun createMeshInput(): GradientEditorInput.Mesh = runReadActionBlocking {
    val file =
      KtPsiFactory(projectRule.project)
        .createFile(
          "Mesh.kt",
          """
          import androidx.compose.ui.graphics.MeshGradientPainter
          val m = MeshGradientPainter(rows = 1, columns = 1) {}
          """
            .trimIndent(),
        )
    val call = PsiTreeUtil.findChildOfType(file, KtCallExpression::class.java)!!
    val parsedMesh =
      GradientPsiManager.ParsedMesh(
        callPointer = SmartPointerManager.createPointer(call),
        rows = 1,
        cols = 1,
        hasBicubicColor = false,
        vertices = emptyList(),
        hasDynamicOrUnresolvedValues = false,
      )
    GradientEditorInput.Mesh(parsedMesh, emptyList())
  }

  private fun withPlaygroundDialog(block: (GradientEditorPlaygroundDialog) -> Unit) {
    runInEdtAndWait {
      val dialog = GradientEditorPlaygroundDialog(projectRule.project)
      try {
        block(dialog)
      } finally {
        dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
      }
    }
  }
}
