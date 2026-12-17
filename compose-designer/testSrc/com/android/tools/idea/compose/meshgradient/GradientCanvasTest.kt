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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.compose.meshgradient.components.colorSwatchDescription
import com.android.tools.idea.compose.meshgradient.components.toHexString
import com.android.tools.idea.compose.preview.message
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class GradientCanvasTest {
  private val projectRule = AndroidProjectRule.inMemory()
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(projectRule).around(composeTestRule)

  private val canvasSize = 232.dp
  private val innerCanvasSize = canvasSize - CANVAS_PADDING * 2
  private val clickedVertices = mutableListOf<VertexIndex>()

  private fun setCanvas(
    state: GradientEditorState,
    showPoints: Boolean? = null,
    onPointDrag: (Int, Int, Offset) -> Unit = state::updateMeshPoint,
  ) {
    composeTestRule.setContent {
      Box(Modifier.size(canvasSize)) {
        GradientCanvas(
          meshPoints = state.meshPoints,
          showPoints = showPoints ?: state.showPoints,
          constrainEdgePoints = state.constrainEdgePoints,
          onPointDrag = onPointDrag,
          onPointClick = { row, col -> clickedVertices.add(VertexIndex(row, col)) },
        )
      }
    }
  }

  private fun previewNode(): SemanticsNodeInteraction =
    composeTestRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))

  private fun vertexNode(row: Int, col: Int): SemanticsNodeInteraction =
    composeTestRule.onNodeWithContentDescription(message("gradient.editor.mesh.vertex.description", row + 1, col + 1))

  private fun dragVertex(row: Int, col: Int, steps: Int, stepPx: Float) {
    vertexNode(row, col).performTouchInput {
      down(center)
      repeat(steps) { moveBy(Offset(stepPx, 0f)) }
      up()
    }
    composeTestRule.waitForIdle()
  }

  private fun innerCanvasPx(): Float = with(composeTestRule.density) { innerCanvasSize.toPx() }

  @Test
  fun constrainedCornerIsNotDraggable() {
    val state = GradientEditorState().apply { constrainEdgePoints = true }
    var dragCount = 0
    setCanvas(state) { _, _, _ -> dragCount++ }

    dragVertex(row = 0, col = 0, steps = 5, stepPx = 10f)

    assertEquals(0, dragCount)
    assertEquals(emptyList<VertexIndex>(), clickedVertices)
  }

  @Test
  fun draggedVertexFollowsThePointerIncludingTouchSlopWithoutClickingIt() {
    val state = GradientEditorState().apply { constrainEdgePoints = false }
    val start = state.meshPoints[1][1].position
    setCanvas(state)

    dragVertex(row = 1, col = 1, steps = 6, stepPx = 10f)

    assertEquals(start.x + 60f / innerCanvasPx(), state.meshPoints[1][1].position.x, 1e-3f)
    assertEquals(start.y, state.meshPoints[1][1].position.y, 1e-3f)
    assertEquals(emptyList<VertexIndex>(), clickedVertices)
  }

  @Test
  fun tapClicksTheVertexWithoutMovingIt() {
    val state = GradientEditorState().apply { constrainEdgePoints = false }
    val before = state.meshPoints.toList()
    setCanvas(state)

    vertexNode(row = 1, col = 2).performTouchInput {
      down(center)
      up()
    }
    composeTestRule.waitForIdle()

    assertEquals(listOf(VertexIndex(1, 2)), clickedVertices)
    assertEquals(before, state.meshPoints)
  }

  @Test
  fun pinnedCornerClicksButDoesNotBlockDraggingAnOverlappingVertex() {
    val red = Color(0xFFF44336)
    val grid =
      List(3) { row ->
        List(3) { col ->
          // The center vertex overlaps the top left corner handle.
          val position = if (row == 1 && col == 1) Offset(0.03f, 0.03f) else Offset(col / 2f, row / 2f)
          MeshGradientPoint(position, red)
        }
      }
    val state = GradientEditorState().apply { loadMesh(grid) }
    state.constrainEdgePoints = true
    setCanvas(state)

    vertexNode(row = 0, col = 0).performTouchInput {
      down(center)
      up()
    }
    composeTestRule.waitForIdle()
    assertEquals(listOf(VertexIndex(0, 0)), clickedVertices)

    dragVertex(row = 0, col = 0, steps = 6, stepPx = 10f)

    assertEquals(Offset.Zero, state.meshPoints[0][0].position)
    assertEquals(0.03f + 60f / innerCanvasPx(), state.meshPoints[1][1].position.x, 1e-3f)
    assertEquals(listOf(VertexIndex(0, 0)), clickedVertices)
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun secondaryMouseButtonNeitherClicksNorDragsVertices() {
    val state = GradientEditorState().apply { constrainEdgePoints = false }
    val before = state.meshPoints.toList()
    setCanvas(state)

    vertexNode(row = 1, col = 1).performMouseInput {
      moveTo(center)
      press(MouseButton.Secondary)
      repeat(6) { moveBy(Offset(10f, 0f)) }
      release(MouseButton.Secondary)
    }
    vertexNode(row = 1, col = 2).performMouseInput {
      moveTo(center)
      press(MouseButton.Secondary)
      release(MouseButton.Secondary)
    }
    composeTestRule.waitForIdle()

    assertEquals(before, state.meshPoints)
    assertEquals(emptyList<VertexIndex>(), clickedVertices)
  }

  @Test
  fun accessibilityClickSelectsTheVertex() {
    val state = GradientEditorState()
    setCanvas(state)

    vertexNode(row = 0, col = 0).performSemanticsAction(SemanticsActions.OnClick)

    assertEquals(listOf(VertexIndex(0, 0)), clickedVertices)
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun vertexSemanticsExposeStateAndSupportKeyboardSelectionAndMovement() {
    val state = GradientEditorState().apply { constrainEdgePoints = true }
    val initialCenter = state.meshPoints[1][1].position
    setCanvas(state)

    val corner = vertexNode(row = 0, col = 0)
    val center = vertexNode(row = 1, col = 1)
    assertEquals(
      "${state.meshPoints[0][0].color.toHexString()}, (0, 0), pinned",
      corner.fetchSemanticsNode().config[SemanticsProperties.StateDescription],
    )
    assertEquals(
      "${state.meshPoints[1][1].color.toHexString()}, (${formatFloat(initialCenter.x)}, ${formatFloat(initialCenter.y)})",
      center.fetchSemanticsNode().config[SemanticsProperties.StateDescription],
    )

    // Pinned corner can be selected with Enter/Space, but arrow keys do not move it.
    corner.performSemanticsAction(SemanticsActions.RequestFocus)
    corner.performKeyInput {
      pressKey(Key.DirectionRight)
      pressKey(Key.Enter)
    }
    composeTestRule.waitForIdle()
    assertEquals(Offset.Zero, state.meshPoints[0][0].position)
    assertEquals(listOf(VertexIndex(0, 0)), clickedVertices)

    // Movable vertex moves with arrow keys.
    center.performSemanticsAction(SemanticsActions.RequestFocus)
    center.performKeyInput {
      pressKey(Key.DirectionRight)
      pressKey(Key.DirectionUp)
    }
    composeTestRule.waitForIdle()
    assertEquals(initialCenter.x + VERTEX_KEYBOARD_STEP, state.meshPoints[1][1].position.x, 1e-4f)
    assertEquals(initialCenter.y - VERTEX_KEYBOARD_STEP, state.meshPoints[1][1].position.y, 1e-4f)

    // Changing the number of columns preserves focus on the same (row, col) vertex rather than shifting by flat index.
    state.updateCols(state.cols + 1)
    composeTestRule.waitForIdle()
    center.assertIsFocused()
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun clickingVertexHandleFocusesItAndShowsFocusOutline() {
    val state = GradientEditorState()
    setCanvas(state)
    composeTestRule.waitForIdle()

    val centerVertex = vertexNode(row = 1, col = 1)
    val otherVertex = vertexNode(row = 1, col = 2)

    // Secondary click does not focus the vertex.
    centerVertex.performMouseInput {
      moveTo(center)
      press(MouseButton.Secondary)
      release(MouseButton.Secondary)
    }
    composeTestRule.waitForIdle()
    centerVertex.assertIsNotFocused()

    val before = composeTestRule.onRoot().captureToImage().toPixelMap()
    centerVertex.performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      release(MouseButton.Primary)
      exit()
    }
    composeTestRule.waitForIdle()
    centerVertex.assertIsFocused()
    val after = composeTestRule.onRoot().captureToImage().toPixelMap()

    val changedOutlinePixels = countChangedOutlinePixels(centerVertex, before, after, with(composeTestRule.density) { 4.dp.toPx() })
    assertThat(changedOutlinePixels).isGreaterThan(0)

    // Touch tap moves focus to the tapped vertex.
    otherVertex.performTouchInput {
      down(center)
      up()
    }
    composeTestRule.waitForIdle()
    otherVertex.assertIsFocused()
    centerVertex.assertIsNotFocused()
  }

  @Test
  fun draggingOverlappingVertexFocusesTheDraggedVertex() {
    val red = Color(0xFFF44336)
    val grid =
      List(3) { row ->
        List(3) { col ->
          val position = if (row == 1 && col == 1) Offset(0.03f, 0.03f) else Offset(col / 2f, row / 2f)
          MeshGradientPoint(position, red)
        }
      }
    val state = GradientEditorState().apply { loadMesh(grid) }
    state.constrainEdgePoints = true
    setCanvas(state)

    dragVertex(row = 0, col = 0, steps = 6, stepPx = 10f)

    vertexNode(row = 1, col = 1).assertIsFocused()
    vertexNode(row = 0, col = 0).assertIsNotFocused()
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun dismissingVertexColorPopupRestoresFocusToClickedVertex() {
    val state = GradientEditorState()
    composeTestRule.setContent { MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true) }
    composeTestRule.waitForIdle()

    val centerVertex = vertexNode(row = 1, col = 1)
    centerVertex.performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()

    // Popup opens and focuses its selected color swatch; Escape dismisses and restores focus to the vertex.
    val selectedPopupSwatch = composeTestRule.onNode(isSelected())
    selectedPopupSwatch.assertIsFocused()
    selectedPopupSwatch.performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()
    centerVertex.assertIsFocused()

    // Reopen by clicking the vertex, pick a different color, and verify focus returns to the vertex.
    val currentColor = state.meshPoints[1][1].color
    val nextColor = state.availableColors.first { it != currentColor }
    centerVertex.performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNode(hasContentDescription(colorSwatchDescription(nextColor)) and isNotSelected()).performClick()
    composeTestRule.waitForIdle()

    assertEquals(nextColor, state.meshPoints[1][1].color)
    centerVertex.assertIsFocused()
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun draggingRemovedVertexAfterUncommittedRowShrinkDoesNotCrash() {
    val state = GradientEditorState()
    composeTestRule.setContent { MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true) }
    composeTestRule.waitForIdle()
    assertEquals(3, state.rows)

    val rowsField = composeTestRule.onNodeWithContentDescription(message("gradient.editor.mesh.rows"))
    rowsField.performSemanticsAction(SemanticsActions.RequestFocus)
    rowsField.performTextReplacement("2")
    composeTestRule.waitForIdle()
    assertEquals(3, state.rows)

    // Drag bottom-edge movable vertex (2, 1): focusing it commits Rows=2, removing row 2 before touch slop is crossed.
    vertexNode(row = 2, col = 1).performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      repeat(6) { moveBy(Offset(10f, 0f)) }
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()

    assertEquals(2, state.rows)
    assertEquals(2, state.meshPoints.size)
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun clickingOrDraggingVertexAfterUncommittedRowGrowAbortsGesture() {
    val state = GradientEditorState()
    composeTestRule.setContent { MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true) }
    composeTestRule.waitForIdle()
    assertEquals(3, state.rows)

    val expectedAfterGrow4 = GradientEditorState().apply { updateRows(4) }.meshPoints[1][1].position
    val rowsField = composeTestRule.onNodeWithContentDescription(message("gradient.editor.mesh.rows"))
    rowsField.performSemanticsAction(SemanticsActions.RequestFocus)
    rowsField.performTextReplacement("4")
    composeTestRule.waitForIdle()
    assertEquals(3, state.rows)

    // Drag vertex (1, 1): focusing it commits Rows=4 on the same frame before touch slop is crossed.
    vertexNode(row = 1, col = 1).performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      repeat(6) { moveBy(Offset(10f, 0f)) }
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()

    assertEquals(4, state.rows)
    assertEquals(expectedAfterGrow4, state.meshPoints[1][1].position)
    composeTestRule.onNode(isSelected()).assertDoesNotExist()

    // Quick click after uncommitted row grow 4 -> 5 commits Rows=5 and must not open VertexColorPopup.
    rowsField.performSemanticsAction(SemanticsActions.RequestFocus)
    rowsField.performTextReplacement("5")
    composeTestRule.waitForIdle()
    assertEquals(4, state.rows)

    vertexNode(row = 1, col = 1).performMouseInput {
      moveTo(center)
      press(MouseButton.Primary)
      release(MouseButton.Primary)
    }
    composeTestRule.waitForIdle()

    assertEquals(5, state.rows)
    composeTestRule.onNode(isSelected()).assertDoesNotExist()
  }

  @Test
  fun previewExposesImageRoleAndDescriptionWhenHandlesAreHidden() {
    val red = Color(0xFFF44336)
    val blue = Color(0xFF2196F3)
    val green = Color(0xFF4CAF50)
    val grid =
      listOf(
        listOf(
          MeshGradientPoint(Offset(0f, 0f), red),
          MeshGradientPoint(Offset(0.5f, 0f), blue),
          MeshGradientPoint(Offset(1f, 0f), red),
        ),
        listOf(
          MeshGradientPoint(Offset(0f, 1f), green),
          MeshGradientPoint(Offset(0.5f, 1f), blue),
          MeshGradientPoint(Offset(1f, 1f), red),
        ),
      )
    val state =
      GradientEditorState().apply {
        loadMesh(grid)
        showPoints = false
      }
    setCanvas(state)

    val preview = previewNode().assertIsDisplayed()
    val config = preview.fetchSemanticsNode().config
    assertEquals(Role.Image, config[SemanticsProperties.Role])
    assertFalse(config.isMergingSemanticsOfDescendants)
    assertEquals(
      listOf("Mesh gradient preview, 2 by 3 grid, colors ${red.toHexString()}, ${blue.toHexString()}, ${green.toHexString()}"),
      config[SemanticsProperties.ContentDescription],
    )
    vertexNode(0, 0).assertDoesNotExist()
  }

  @Test
  fun previewCoexistsWithIndependentVertexHandlesWhenShowPointsIsTrue() {
    val red = Color(0xFFF44336)
    val blue = Color(0xFF2196F3)
    val grid =
      listOf(
        listOf(MeshGradientPoint(Offset(0f, 0f), red), MeshGradientPoint(Offset(1f, 0f), blue)),
        listOf(MeshGradientPoint(Offset(0f, 1f), blue), MeshGradientPoint(Offset(1f, 1f), red)),
      )
    val state = GradientEditorState().apply { loadMesh(grid) }
    setCanvas(state, showPoints = true)

    val preview = previewNode().assertIsDisplayed()
    val config = preview.fetchSemanticsNode().config
    assertEquals(Role.Image, config[SemanticsProperties.Role])
    assertFalse(config.isMergingSemanticsOfDescendants)
    assertEquals(
      listOf("Mesh gradient preview, 2 by 2 grid, colors ${red.toHexString()}, ${blue.toHexString()}"),
      config[SemanticsProperties.ContentDescription],
    )

    for (row in 0..1) {
      for (col in 0..1) {
        val handle = vertexNode(row, col).assertIsDisplayed()
        assertEquals(Role.Button, handle.fetchSemanticsNode().config[SemanticsProperties.Role])
      }
    }
  }

  @Test
  fun previewDescriptionUpdatesWhenVertexColorChanges() {
    val red = Color(0xFFF44336)
    val blue = Color(0xFF2196F3)
    val green = Color(0xFF4CAF50)
    val grid = List(2) { row -> List(2) { col -> MeshGradientPoint(Offset(col.toFloat(), row.toFloat()), red) } }
    val state =
      GradientEditorState().apply {
        loadMesh(grid)
        showPoints = false
      }
    setCanvas(state)

    assertEquals(
      listOf("Mesh gradient preview, 2 by 2 grid, colors ${red.toHexString()}"),
      previewNode().fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )

    state.updateVertexColor(1, 1, blue)
    composeTestRule.waitForIdle()
    assertEquals(
      listOf("Mesh gradient preview, 2 by 2 grid, colors ${red.toHexString()}, ${blue.toHexString()}"),
      previewNode().fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )

    vertexNode(0, 0).assertDoesNotExist()
    state.showPoints = true
    state.updateVertexColor(0, 1, green)
    composeTestRule.waitForIdle()
    vertexNode(0, 0).assertIsDisplayed()
    assertEquals(
      listOf("Mesh gradient preview, 2 by 2 grid, colors ${red.toHexString()}, ${green.toHexString()}, ${blue.toHexString()}"),
      previewNode().fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )

    state.updateRows(3)
    composeTestRule.waitForIdle()
    assertTrue(
      previewNode()
        .fetchSemanticsNode()
        .config[SemanticsProperties.ContentDescription]
        .single()
        .startsWith("Mesh gradient preview, 3 by 2 grid,")
    )
  }

  @Test
  fun previewDescriptionTruncatesWhenMoreThanFourDistinctColors() {
    val c1 = Color(0xFFF44336)
    val c2 = Color(0xFFE91E63)
    val c3 = Color(0xFF9C27B0)
    val c4 = Color(0xFF2196F3)
    val c5 = Color(0xFF4CAF50)
    val grid =
      listOf(
        listOf(
          MeshGradientPoint(Offset(0f, 0f), c1),
          MeshGradientPoint(Offset(0.5f, 0f), c1),
          MeshGradientPoint(Offset(1f, 0f), c2),
        ),
        listOf(
          MeshGradientPoint(Offset(0f, 1f), c3),
          MeshGradientPoint(Offset(0.5f, 1f), c4),
          MeshGradientPoint(Offset(1f, 1f), c5),
        ),
      )
    val state = GradientEditorState().apply { loadMesh(grid) }
    setCanvas(state, showPoints = false)

    assertEquals(
      listOf(
        "Mesh gradient preview, 2 by 3 grid, colors " +
          "${c1.toHexString()}, ${c2.toHexString()}, ${c3.toHexString()}, ${c4.toHexString()}, and 1 more"
      ),
      previewNode().fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )
  }
}

/** Counts pixels that changed between [before] and [after] in an annular ring of width [ringWidthPx] outside [node]'s circular handle. */
internal fun countChangedOutlinePixels(
  node: SemanticsNodeInteraction,
  before: PixelMap,
  after: PixelMap,
  ringWidthPx: Float,
): Int {
  val bounds = node.fetchSemanticsNode().boundsInRoot
  val cx = bounds.center.x
  val cy = bounds.center.y
  val handleRadius = bounds.width / 2f
  val ringOuter = handleRadius + ringWidthPx
  var changedOutlinePixels = 0
  val minX = (cx - ringOuter).toInt().coerceAtLeast(0)
  val maxX = (cx + ringOuter).toInt().coerceAtMost(before.width - 1)
  val minY = (cy - ringOuter).toInt().coerceAtLeast(0)
  val maxY = (cy + ringOuter).toInt().coerceAtMost(before.height - 1)
  for (y in minY..maxY) {
    for (x in minX..maxX) {
      val dist = Offset(x + 0.5f - cx, y + 0.5f - cy).getDistance()
      if (dist > handleRadius + 0.5f && dist <= ringOuter && before[x, y] != after[x, y]) {
        changedOutlinePixels++
      }
    }
  }
  return changedOutlinePixels
}
