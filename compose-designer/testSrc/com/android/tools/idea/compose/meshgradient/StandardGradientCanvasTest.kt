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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.compose.meshgradient.components.GRADIENT_HANDLE_SIZE
import com.android.tools.idea.compose.meshgradient.components.HANDLE_KEYBOARD_STEP
import com.android.tools.idea.compose.meshgradient.components.MAX_PREVIEW_DESCRIPTION_COLORS
import com.android.tools.idea.compose.meshgradient.components.formatGradientColorsSummary
import com.android.tools.idea.compose.meshgradient.components.toHexString
import com.android.tools.idea.compose.preview.message
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class StandardGradientCanvasTest {
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(ApplicationRule()).around(composeTestRule)

  /** Padding around the preview in [StandardGradientCanvas]. */
  private val previewPadding = 16.dp

  private val initialStart = Offset(100f, 50f)

  private val state =
    GradientEditorState().apply {
      currentType = GradientType.LINEAR
      previewSize = Size(400f, 200f)
      start = initialStart
      end = Offset(300f, 150f)
    }

  /** Width of the canvas; the preview fills it, minus the padding, keeping the aspect ratio of [GradientEditorState.previewSize]. */
  private var canvasWidth by mutableStateOf(232.dp)

  /** Canvas pixels per brush pixel for the current [canvasWidth], when the preview is wider than tall. */
  private fun scale(state: GradientEditorState = this.state): Float =
    with(composeTestRule.density) { (canvasWidth - previewPadding * 2).toPx() } / state.previewSize.width

  private fun setCanvas(state: GradientEditorState = this.state) {
    composeTestRule.setContent { Box(Modifier.size(canvasWidth, canvasWidth)) { StandardGradientCanvas(state) } }
  }

  private fun startHandle() = composeTestRule.onNodeWithContentDescription(message("gradient.editor.canvas.start"))

  private fun previewNode() = composeTestRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))

  private fun moveStartHandle(steps: Int, stepPx: Float, down: Boolean = false, up: Boolean = false) {
    startHandle().performTouchInput {
      if (down) down(center)
      repeat(steps) { moveBy(Offset(stepPx, 0f)) }
      if (up) up()
    }
    composeTestRule.waitForIdle()
  }

  @Test
  fun draggingTheStartHandleMovesTheStartInBrushPixels() {
    setCanvas()
    val scale = scale()

    moveStartHandle(steps = 6, stepPx = 10f, down = true, up = true)

    assertEquals(draggedPoint(initialStart, initialStart, Offset(60f, 0f), scale), state.start)
    assertEquals(initialStart.x + 60f / scale, state.start.x, 1f)
    assertEquals("The vertical axis did not move and keeps its value", initialStart.y, state.start.y)
  }

  @Test
  fun draggingNextToAHandleMovesNothing() {
    setCanvas()
    val handleSize = with(composeTestRule.density) { GRADIENT_HANDLE_SIZE.toPx() }

    startHandle().performTouchInput {
      down(center + Offset(handleSize, 0f))
      repeat(6) { moveBy(Offset(10f, 0f)) }
      up()
    }
    composeTestRule.waitForIdle()

    assertEquals(initialStart, state.start)
    assertEquals(Offset(300f, 150f), state.end)
  }

  @Test
  fun partOfACornerHandleOutsideThePreviewCanBeDraggedWithTheMouse() {
    // The default linear gradient goes from the top left corner to the bottom right corner, so most of each handle is outside the preview.
    val defaultLinear = GradientEditorState().apply { currentType = GradientType.LINEAR }
    setCanvas(defaultLinear)
    val scale = scale(defaultLinear)
    val handleRadius = with(composeTestRule.density) { GRADIENT_HANDLE_SIZE.toPx() / 2 }

    startHandle().performMouseInput {
      moveTo(center - Offset(handleRadius / 2, handleRadius / 2))
      press()
      repeat(6) { moveBy(Offset(10f, 10f)) }
      release()
    }
    composeTestRule.waitForIdle()

    assertEquals(draggedPoint(Offset.Zero, Offset.Zero, Offset(60f, 60f), scale), defaultLinear.start)
  }

  @Test
  fun dragContinuesWithTheNewScaleWhenTheCanvasIsResized() {
    setCanvas()

    moveStartHandle(steps = 3, stepPx = 10f, down = true)
    canvasWidth = 332.dp
    composeTestRule.waitForIdle()
    val newScale = scale()
    moveStartHandle(steps = 3, stepPx = 10f, up = true)

    // The whole movement is applied with the latest scale, which a restarted gesture would not do.
    assertEquals(draggedPoint(initialStart, initialStart, Offset(60f, 0f), newScale), state.start)
  }

  @Test
  fun automaticBrushValuesAreResolvedAgainstPreviewSize() {
    val renderedState =
      GradientEditorState().apply {
        currentType = GradientType.SWEEP
        previewSize = Size(400f, 200f)
      }
    setCanvas(renderedState)

    fun capturePixels(): IntArray {
      composeTestRule.waitForIdle()
      return composeTestRule.onRoot().captureToImage().toPixelMap().buffer
    }

    val autoSweep = capturePixels()
    renderedState.center = Offset(200f, 100f)
    assertArrayEquals(autoSweep, capturePixels())

    renderedState.currentType = GradientType.RADIAL
    renderedState.center = Offset.Unspecified
    renderedState.radius = Float.POSITIVE_INFINITY
    val autoRadial = capturePixels()
    renderedState.center = Offset(200f, 100f)
    renderedState.radius = 100f
    assertArrayEquals(autoRadial, capturePixels())

    renderedState.currentType = GradientType.LINEAR
    renderedState.start = Offset.Zero
    renderedState.end = Offset.Infinite
    val autoLinear = capturePixels()
    renderedState.end = Offset(400f, 200f)
    assertArrayEquals(autoLinear, capturePixels())
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun handleSemanticsExposeStateAndSupportArrowKeyMovement() {
    val testState =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        previewSize = Size(400f, 200f)
        start = Offset(100f, 50f)
        end = Offset.Infinite
      }
    setCanvas(testState)

    val start = startHandle()
    val end = composeTestRule.onNodeWithContentDescription(message("gradient.editor.canvas.end"))
    assertEquals("(100, 50)", start.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    val inf = message("gradient.editor.brush.value.infinite")
    assertEquals("($inf, $inf)", end.fetchSemanticsNode().config[SemanticsProperties.StateDescription])

    start.performSemanticsAction(SemanticsActions.RequestFocus)
    start.performKeyInput {
      pressKey(Key.DirectionRight)
      pressKey(Key.DirectionDown)
    }
    composeTestRule.waitForIdle()

    assertEquals(Offset(100f + HANDLE_KEYBOARD_STEP, 50f + HANDLE_KEYBOARD_STEP), testState.start)
    assertEquals("(110, 60)", start.fetchSemanticsNode().config[SemanticsProperties.StateDescription])

    end.performSemanticsAction(SemanticsActions.RequestFocus)
    end.performKeyInput { pressKey(Key.DirectionLeft) }
    composeTestRule.waitForIdle()

    // Moving left detaches X from infinity while keeping Y automatic.
    assertEquals(400f - HANDLE_KEYBOARD_STEP, testState.end.x)
    assertEquals(Float.POSITIVE_INFINITY, testState.end.y)
    assertEquals("(390, $inf)", end.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun clickingHandleFocusesItAndEnablesKeyboardMovement() {
    setCanvas()
    val start = startHandle()
    val end = composeTestRule.onNodeWithContentDescription(message("gradient.editor.canvas.end"))

    // Clicking empty canvas does not focus any handle.
    composeTestRule.onRoot().performMouseInput {
      moveTo(Offset(2f, 2f))
      press(MouseButton.Primary)
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()
    start.assertIsNotFocused()
    end.assertIsNotFocused()

    // Primary mouse click on Start handle focuses it and enables arrow-key movement.
    start.performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()
    start.assertIsFocused()

    start.performKeyInput { pressKey(Key.DirectionRight) }
    composeTestRule.waitForIdle()
    assertEquals(initialStart + Offset(HANDLE_KEYBOARD_STEP, 0f), state.start)

    // Clicking End handle moves focus to End.
    end.performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()
    end.assertIsFocused()
    start.assertIsNotFocused()

    // Secondary mouse click on Start does not move focus back.
    start.performMouseInput {
      moveTo(center)
      press(MouseButton.Secondary)
      release(MouseButton.Secondary)
    }
    composeTestRule.waitForIdle()
    end.assertIsFocused()
    start.assertIsNotFocused()
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun draggingHandleKeepsFocusOnIt() {
    setCanvas()
    val start = startHandle()

    start.performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      repeat(6) { moveBy(Offset(10f, 0f)) }
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()

    start.assertIsFocused()
    assertEquals(draggedPoint(initialStart, initialStart, Offset(60f, 0f), scale()), state.start)
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun clickingHandleShowsVisualFocusOutline() {
    setCanvas()
    composeTestRule.waitForIdle()
    val before = composeTestRule.onRoot().captureToImage().toPixelMap()
    val start = startHandle()

    start.performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()
    start.assertIsFocused()
    val after = composeTestRule.onRoot().captureToImage().toPixelMap()

    val changedOutlinePixels = countChangedOutlinePixels(start, before, after, with(composeTestRule.density) { 4.dp.toPx() })
    assertThat(changedOutlinePixels).isGreaterThan(0)
  }

  @Test
  fun previewExposesImageRoleAndDescriptionAcrossBrushTypes() {
    val testState =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(listOf(Color.Red, Color.Blue, Color.Red), null)
      }
    setCanvas(testState)
    val expectedColors = "${Color.Red.toHexString()}, ${Color.Blue.toHexString()}, ${Color.Red.toHexString()}"

    val linearPreview = previewNode().assertIsDisplayed()
    val linearConfig = linearPreview.fetchSemanticsNode().config
    assertEquals(Role.Image, linearConfig[SemanticsProperties.Role])
    assertFalse(linearConfig.isMergingSemanticsOfDescendants)
    assertEquals(
      listOf("Linear Gradient preview, colors $expectedColors"),
      linearConfig[SemanticsProperties.ContentDescription],
    )
    startHandle().assertIsDisplayed()
    composeTestRule.onNodeWithContentDescription(message("gradient.editor.canvas.end")).assertIsDisplayed()

    testState.currentType = GradientType.RADIAL
    composeTestRule.waitForIdle()
    assertEquals(
      listOf("Radial Gradient preview, colors $expectedColors"),
      previewNode().assertIsDisplayed().fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )
    composeTestRule.onNodeWithContentDescription(message("gradient.editor.canvas.center")).assertIsDisplayed()

    testState.currentType = GradientType.SWEEP
    composeTestRule.waitForIdle()
    assertEquals(
      listOf("Sweep Gradient preview, colors $expectedColors"),
      previewNode().assertIsDisplayed().fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )
    composeTestRule.onNodeWithContentDescription(message("gradient.editor.canvas.center")).assertIsDisplayed()
  }

  @Test
  fun previewDescriptionTruncatesBeyondFourStopsAndUpdatesWithColorChanges() {
    val testState =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(listOf(Color.Red, Color.Green, Color.Blue, Color.Yellow, Color.Cyan, Color.Red), null)
      }
    setCanvas(testState)

    assertEquals(
      listOf(
        "Linear Gradient preview, colors " +
          "${Color.Red.toHexString()}, ${Color.Green.toHexString()}, ${Color.Blue.toHexString()}, ${Color.Yellow.toHexString()}, and 2 more"
      ),
      previewNode().assertIsDisplayed().fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )

    testState.updateStopColor(testState.stops[0].id, Color.Magenta)
    composeTestRule.waitForIdle()
    assertEquals(
      listOf(
        "Linear Gradient preview, colors " +
          "${Color.Magenta.toHexString()}, ${Color.Green.toHexString()}, ${Color.Blue.toHexString()}, ${Color.Yellow.toHexString()}, and 2 more"
      ),
      previewNode().fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )

    assertEquals("", formatGradientColorsSummary(emptyList()))
  }

  @Test
  fun formatGradientColorsSummaryHandlesMaxColorBoundary() {
    val palette = listOf(Color.Red, Color.Green, Color.Blue, Color.Yellow, Color.Cyan)
    val exactColors = palette.take(MAX_PREVIEW_DESCRIPTION_COLORS)
    val exactSummary = formatGradientColorsSummary(exactColors)
    assertEquals(exactColors.joinToString(", ") { it.toHexString() }, exactSummary)
    assertFalse(exactSummary.contains("more"))

    val overByOneColors = palette.take(MAX_PREVIEW_DESCRIPTION_COLORS + 1)
    assertEquals(
      "${exactColors.joinToString(", ") { it.toHexString() }}, and 1 more",
      formatGradientColorsSummary(overByOneColors),
    )
  }
}
