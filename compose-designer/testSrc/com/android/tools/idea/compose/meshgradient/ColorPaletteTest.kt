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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.compose.meshgradient.components.AddColorButton
import com.android.tools.idea.compose.meshgradient.components.ERROR_ANNOUNCEMENT_DELAY
import com.android.tools.idea.compose.meshgradient.components.LocalAccessibilityAnnouncer
import com.android.tools.idea.compose.meshgradient.components.colorSwatchDescription
import com.android.tools.idea.compose.meshgradient.components.toHexString
import com.android.tools.idea.compose.preview.message
import com.android.tools.idea.testing.AndroidProjectRule
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@OptIn(ExperimentalTestApi::class)
@RunWith(JUnit4::class)
class ColorPaletteTest {
  private val projectRule = AndroidProjectRule.inMemory()
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(projectRule).around(composeTestRule)

  private fun setPalette(state: GradientEditorState) {
    composeTestRule.setContent { ColorPalette(state) }
  }

  private fun swatchNode(color: Color): SemanticsNodeInteraction =
    composeTestRule.onNodeWithContentDescription(colorSwatchDescription(color))

  private fun SemanticsNodeInteraction.pressDeleteWhileFocused() {
    performSemanticsAction(SemanticsActions.RequestFocus)
    performKeyInput { pressKey(Key.Delete) }
    composeTestRule.waitForIdle()
  }

  private fun SemanticsNodeInteraction.hasDeleteAction(): Boolean =
    fetchSemanticsNode()
      .config
      .getOrElse(SemanticsActions.CustomActions) { emptyList() }
      .any {
        it.label == message("gradient.editor.palette.delete")
      }

  @Test
  fun deleteKeyRemovesTheFocusedColor() {
    val state = GradientEditorState()
    val color = state.availableColors[1]
    val initialSize = state.availableColors.size
    setPalette(state)

    swatchNode(color).pressDeleteWhileFocused()

    assertFalse(color in state.availableColors)
    assertEquals(initialSize - 1, state.availableColors.size)
  }

  @Test
  fun accessibilityDeleteActionRemovesTheColor() {
    val state = GradientEditorState()
    val color = state.availableColors[1]
    setPalette(state)

    val deleteAction =
      swatchNode(color).fetchSemanticsNode().config[SemanticsActions.CustomActions].single {
        it.label == message("gradient.editor.palette.delete")
      }
    composeTestRule.runOnUiThread { deleteAction.action() }
    composeTestRule.waitForIdle()

    assertFalse(color in state.availableColors)
  }

  @Test
  fun lastColorCannotBeDeleted() {
    val state = GradientEditorState()
    repeat(state.availableColors.size - 1) { state.removePaletteColor(0) }
    val color = state.availableColors.single()
    setPalette(state)

    assertFalse(swatchNode(color).hasDeleteAction())
    swatchNode(color).pressDeleteWhileFocused()

    assertEquals(listOf(color), state.availableColors)
  }

  @Test
  fun colorsCanBeDeletedWhileThePaletteHasSeveral() {
    val state = GradientEditorState()
    setPalette(state)

    assertTrue(state.availableColors.size > 1)
    assertTrue(state.availableColors.all { swatchNode(it).hasDeleteAction() })
  }

  @Test
  fun editingSwatchAndAddingColorRestoreFocusWhenColorPickerCloses() {
    val state = GradientEditorState()
    val color = state.availableColors[0]
    setPalette(state)

    swatchNode(color).performSemanticsAction(SemanticsActions.OnClick)
    composeTestRule.waitForIdle()
    swatchNode(color).assertIsFocused()

    val addButton = composeTestRule.onNodeWithContentDescription(message("gradient.editor.palette.add"))
    addButton.performSemanticsAction(SemanticsActions.OnClick)
    composeTestRule.waitForIdle()
    addButton.assertIsFocused()
  }

  @Test
  fun colorChooserWithEmptyPaletteRestoresFocusWhenColorPickerCloses() {
    composeTestRule.setContent {
      ColorChooser(
        initialColor = Color.Red,
        palette = emptyList(),
        newPickSession = { {} },
      ) { open, triggerModifier ->
        AddColorButton(contentDescription = "Add Stop", onClick = open, modifier = triggerModifier)
      }
    }

    val button = composeTestRule.onNodeWithContentDescription("Add Stop")
    button.performSemanticsAction(SemanticsActions.OnClick)
    composeTestRule.waitForIdle()
    button.assertIsFocused()
  }

  private fun assertBottomFocusOutlineVisible(
    node: SemanticsNodeInteraction,
    outlineWidthPx: Float,
    focusManager: FocusManager,
    outwardOutlinePx: Float = outlineWidthPx,
  ): Rect {
    assertTrue("Expected positive outlineWidthPx, got $outlineWidthPx", outlineWidthPx >= 1f)
    composeTestRule.waitForIdle()

    node.performSemanticsAction(SemanticsActions.RequestFocus)
    composeTestRule.waitForIdle()
    node.assertIsFocused()

    val focused = composeTestRule.onRoot().captureToImage().toPixelMap()
    val bounds = node.fetchSemanticsNode().boundsInRoot

    composeTestRule.runOnUiThread { focusManager.clearFocus() }
    composeTestRule.waitForIdle()
    node.assertIsNotFocused()
    assertEquals(
      "Clearing focus should not change scroll offset before capturing unfocused baseline",
      bounds,
      node.fetchSemanticsNode().boundsInRoot,
    )
    val unfocused = composeTestRule.onRoot().captureToImage().toPixelMap()

    val xStart = bounds.left.roundToInt().coerceIn(0, focused.width - 1)
    val xEnd = bounds.right.roundToInt().coerceIn(0, focused.width - 1)
    val yStart = ceil(bounds.bottom.toDouble()).toInt()
    val outlineOuterBottom = ceil((bounds.bottom + outwardOutlinePx).toDouble()).toInt()
    assertTrue(
      "Expected full outward focus outline (${bounds.bottom} + $outwardOutlinePx = $outlineOuterBottom) to fit within image height ${focused.height}",
      outlineOuterBottom <= focused.height,
    )
    val yEnd = (outlineOuterBottom - 1).coerceAtLeast(yStart)
    assertTrue(
      "Expected non-empty outward focus outline band strictly below bounds.bottom (${bounds.bottom}) within image height ${focused.height}",
      yStart <= yEnd,
    )

    var outerEdgeChangedPixels = 0
    for (x in xStart..xEnd) {
      if (unfocused[x, yEnd] != focused[x, yEnd]) {
        outerEdgeChangedPixels++
      }
    }
    assertTrue(
      "Expected visible outward focus outline pixels at the outer edge row y=$yEnd below bounds.bottom (${bounds.bottom}) in x=$xStart..$xEnd",
      outerEdgeChangedPixels > 0,
    )
    return bounds
  }

  @Test
  fun bottomControlFocusOutlineNotClippedInConstrainedStandardGradientEditorScreen() {
    val state = GradientEditorState().apply { currentType = GradientType.RADIAL }
    var outlineWidthPx = 0f
    lateinit var focusManager: FocusManager
    composeTestRule.setContent {
      outlineWidthPx = with(LocalDensity.current) { JewelTheme.globalMetrics.outlineWidth.toPx() }
      focusManager = LocalFocusManager.current
      Box(modifier = Modifier.size(320.dp, 340.dp)) {
        StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }

    val scrollBounds = composeTestRule.onAllNodes(hasScrollAction()).onFirst().fetchSemanticsNode().boundsInRoot
    val tileModeControl = composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.tile.mode"))
    val initialBottom = tileModeControl.fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
    assertTrue(
      "Expected bottom control ($initialBottom) to start below the constrained scroll viewport (${scrollBounds.bottom}) before focus auto-scrolling",
      initialBottom > scrollBounds.bottom,
    )

    // Jewel's ListComboBox draws its focus outline straddling its border (outlineWidth / 2 outside bounds.bottom).
    val focusedBounds =
      assertBottomFocusOutlineVisible(
        tileModeControl,
        outlineWidthPx,
        focusManager,
        outwardOutlinePx = outlineWidthPx / 2f,
      )
    assertTrue(
      "Expected BringIntoViewSpec to keep bottom focus outline (${focusedBounds.bottom} + $outlineWidthPx) within scroll viewport bottom (${scrollBounds.bottom})",
      focusedBounds.bottom + outlineWidthPx <= scrollBounds.bottom + 0.5f,
    )
  }

  @Test
  fun bottomPaletteAddButtonFocusOutlineNotClippedInConstrainedMeshGradientEditorScreen() {
    val state = GradientEditorState()
    var outlineWidthPx = 0f
    lateinit var focusManager: FocusManager
    composeTestRule.setContent {
      outlineWidthPx = with(LocalDensity.current) { JewelTheme.globalMetrics.outlineWidth.toPx() }
      focusManager = LocalFocusManager.current
      Box(modifier = Modifier.size(320.dp, 340.dp)) {
        MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }

    val scrollBounds = composeTestRule.onAllNodes(hasScrollAction()).onFirst().fetchSemanticsNode().boundsInRoot
    val addButton = composeTestRule.onNodeWithContentDescription(message("gradient.editor.palette.add"))
    val initialAddButtonBottom = addButton.fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
    assertTrue(
      "Expected addButton ($initialAddButtonBottom) to start below the constrained scroll viewport (${scrollBounds.bottom}) before focus auto-scrolling",
      initialAddButtonBottom > scrollBounds.bottom,
    )

    val focusedBounds = assertBottomFocusOutlineVisible(addButton, outlineWidthPx, focusManager)
    assertTrue(
      "Expected BringIntoViewSpec to keep bottom focus outline (${focusedBounds.bottom} + $outlineWidthPx) within scroll viewport bottom (${scrollBounds.bottom})",
      focusedBounds.bottom + outlineWidthPx <= scrollBounds.bottom + 0.5f,
    )
  }

  @Test
  fun colorPaletteTitleExposesHeadingSemantics() {
    val state = GradientEditorState()
    composeTestRule.setContent {
      MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
    }

    composeTestRule.waitForIdle()
    val titleNode = composeTestRule.onNodeWithText(message("gradient.editor.palette.title")).assertIsDisplayed()
    assertTrue(SemanticsProperties.Heading in titleNode.fetchSemanticsNode().config)

    val showPointsNode = composeTestRule.onNodeWithText(message("gradient.editor.mesh.show.points")).assertIsDisplayed()
    assertFalse(SemanticsProperties.Heading in showPointsNode.fetchSemanticsNode().config)
  }

  @Test
  fun playgroundKeepsGeneratedCodeVisibleWithoutShrinkingDefaultMesh() {
    val state = GradientEditorState()
    composeTestRule.setContent {
      Box(modifier = Modifier.size(520.dp, 646.dp)) {
        MeshGradientEditorScreen(
          project = projectRule.project,
          state = state,
          isEditingExisting = false,
          renderCodeEditor = false,
        )
      }
    }
    composeTestRule.waitForIdle()

    val containerHeightPx = with(composeTestRule.density) { 646.dp.toPx() }
    composeTestRule.onNodeWithText(message("gradient.editor.code.title")).assertIsDisplayed()
    val defaultCopyBounds =
      composeTestRule.onNodeWithText(message("gradient.editor.code.copy")).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    val defaultRemainingHeightPx = containerHeightPx - defaultCopyBounds.bottom
    val minDefaultRemainingPx = with(composeTestRule.density) { 150.dp.toPx() }
    assertTrue(
      "Expected at least 150.dp (${minDefaultRemainingPx}px) below Copy Code for default Mesh, got ${defaultRemainingHeightPx}px",
      defaultRemainingHeightPx >= minDefaultRemainingPx,
    )

    val extraColors = List(24) { index -> Color(0xFF100000L + index * 0x000503L) }
    composeTestRule.runOnUiThread { state.addAvailableColors(extraColors) }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText(message("gradient.editor.code.title")).assertIsDisplayed()
    val expandedCopyBounds =
      composeTestRule.onNodeWithText(message("gradient.editor.code.copy")).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    val expandedRemainingHeightPx = containerHeightPx - expandedCopyBounds.bottom
    val minExpandedRemainingPx = with(composeTestRule.density) { 100.dp.toPx() }
    assertTrue(
      "Expected at least 100.dp (${minExpandedRemainingPx}px) below Copy Code with 24 extra palette colors, got ${expandedRemainingHeightPx}px",
      expandedRemainingHeightPx >= minExpandedRemainingPx,
    )
  }

  @Test
  fun playgroundShortWindowCapsReservedCodeHeightAtOneThird() {
    val state = GradientEditorState()
    composeTestRule.setContent {
      Box(modifier = Modifier.size(460.dp, 300.dp)) {
        MeshGradientEditorScreen(
          project = projectRule.project,
          state = state,
          isEditingExisting = false,
          renderCodeEditor = false,
        )
      }
    }
    composeTestRule.waitForIdle()

    val rootHeightPx = with(composeTestRule.density) { 300.dp.toPx() }
    val copyBounds =
      composeTestRule.onNodeWithText(message("gradient.editor.code.copy")).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    assertTrue(
      "Expected Copy Code button (${copyBounds.bottom}px) within short window (${rootHeightPx}px)",
      copyBounds.bottom <= rootHeightPx,
    )

    val controlsNode =
      composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode()
    val controlsHeightPx = controlsNode.boundsInRoot.height
    val uncappedControlsHeightPx = with(composeTestRule.density) { (276.dp - MIN_CODE_SECTION_HEIGHT).toPx() }
    assertTrue(
      "Expected scrollable controls height (${controlsHeightPx}px) to exceed uncapped limit (${uncappedControlsHeightPx}px) in short window",
      controlsHeightPx > uncappedControlsHeightPx,
    )
  }

  @Test
  fun clearingRowsOrColsShowsVisibleErrorTextUntilValidInputIsEntered() {
    val state = GradientEditorState()
    composeTestRule.setContent {
      MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
    }
    composeTestRule.waitForIdle()

    val rowsLabel = message("gradient.editor.mesh.rows")
    val colsLabel = message("gradient.editor.mesh.cols")
    val rowsError = message("gradient.editor.input.invalid.labeled", rowsLabel, message("gradient.editor.input.invalid.range", "2", "10"))
    val colsError = message("gradient.editor.input.invalid.labeled", colsLabel, message("gradient.editor.input.invalid.range", "2", "10"))
    composeTestRule.onNodeWithText(rowsError).assertDoesNotExist()
    composeTestRule.onNodeWithText(colsError).assertDoesNotExist()

    val rowsField = composeTestRule.onNodeWithContentDescription(rowsLabel)
    rowsField.performSemanticsAction(SemanticsActions.RequestFocus)
    rowsField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(rowsError).assertIsDisplayed()
    composeTestRule.onNodeWithText(colsError).assertDoesNotExist()

    rowsField.performTextReplacement("4")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(rowsError).assertDoesNotExist()

    val colsField = composeTestRule.onNodeWithContentDescription(colsLabel)
    colsField.performSemanticsAction(SemanticsActions.RequestFocus)
    colsField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(colsError).assertIsDisplayed()
    composeTestRule.onNodeWithText(rowsError).assertDoesNotExist()

    colsField.performTextReplacement("4")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(colsError).assertDoesNotExist()
  }

  @Test
  fun resetPointsButtonAnnouncesOnEveryClick() {
    val state = GradientEditorState()
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val resetButton = composeTestRule.onNodeWithText(message("gradient.editor.mesh.reset.points"))
    resetButton.performClick()
    composeTestRule.waitForIdle()
    resetButton.performClick()
    composeTestRule.waitForIdle()

    val expected = message("gradient.editor.announcement.mesh.points.reset")
    assertEquals(listOf(expected, expected), announcements)
  }

  @Test
  fun deletingPaletteColorAnnouncesReassignedVertexCountsAndFallbackColor() {
    val state = GradientEditorState()
    val fallback = state.availableColors[0]
    val unused = state.availableColors[1]
    val single = state.availableColors[2]
    val multiple = state.availableColors[3]
    state.loadMesh(
      listOf(
        listOf(
          MeshGradientPoint(Offset(0f, 0f), fallback),
          MeshGradientPoint(Offset(1f, 0f), single),
        ),
        listOf(
          MeshGradientPoint(Offset(0f, 1f), multiple),
          MeshGradientPoint(Offset(1f, 1f), multiple),
        ),
      )
    )
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    swatchNode(unused).apply {
      performScrollTo()
      pressDeleteWhileFocused()
    }
    swatchNode(single).apply {
      performScrollTo()
      pressDeleteWhileFocused()
    }
    swatchNode(multiple).apply {
      performScrollTo()
      pressDeleteWhileFocused()
    }

    assertEquals(
      listOf(
        message("gradient.editor.announcement.palette.color.removed", unused.toHexString()),
        message(
          "gradient.editor.announcement.palette.color.removed.single.vertex",
          single.toHexString(),
          fallback.toHexString(),
        ),
        message(
          "gradient.editor.announcement.palette.color.removed.multiple.vertices",
          multiple.toHexString(),
          2,
          fallback.toHexString(),
        ),
      ),
      announcements,
    )
  }

  @Test
  fun clearingRowsAnnouncesErrorAfterDelay() {
    val state = GradientEditorState()
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val rowsField = composeTestRule.onNodeWithContentDescription(message("gradient.editor.mesh.rows"))
    rowsField.performSemanticsAction(SemanticsActions.RequestFocus)
    rowsField.performTextReplacement("")
    composeTestRule.waitForIdle()
    assertTrue(announcements.isEmpty())

    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds - 100)
    composeTestRule.waitForIdle()
    assertTrue(announcements.isEmpty())

    composeTestRule.mainClock.advanceTimeBy(200)
    composeTestRule.waitForIdle()
    val expectedError =
      message(
        "gradient.editor.input.invalid.labeled",
        message("gradient.editor.mesh.rows"),
        message("gradient.editor.input.invalid.range", "2", "10"),
      )
    assertEquals(listOf(expectedError), announcements)
  }

  @Test
  fun deletingPaletteColorTwiceBeforeRecompositionRemovesAndAnnouncesOnce() {
    val state = GradientEditorState()
    val colorToDelete = state.availableColors[0]
    val initialSize = state.availableColors.size
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val deleteAction =
      swatchNode(colorToDelete).fetchSemanticsNode().config[SemanticsActions.CustomActions].single {
        it.label == message("gradient.editor.palette.delete")
      }
    composeTestRule.runOnUiThread {
      deleteAction.action()
      deleteAction.action()
    }
    composeTestRule.waitForIdle()

    assertEquals(initialSize - 1, state.availableColors.size)
    assertFalse(colorToDelete in state.availableColors)
    assertEquals(1, announcements.size)
  }

  @Test
  fun resetPointsAndConstrainEdgeAreDisabledWhenShowPointsIsUnchecked() {
    val state = GradientEditorState()
    val movedOffset = Offset(0.2f, 0.25f)
    state.updateMeshPoint(1, 1, movedOffset)
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        MeshGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val resetButton = composeTestRule.onNodeWithText(message("gradient.editor.mesh.reset.points"))
    val showPointsCheckbox = composeTestRule.onNodeWithText(message("gradient.editor.mesh.show.points"))
    val constrainEdgeCheckbox = composeTestRule.onNodeWithText(message("gradient.editor.mesh.constrain.edge"))

    resetButton.assertIsEnabled()
    constrainEdgeCheckbox.assertIsEnabled()

    showPointsCheckbox.performClick()
    composeTestRule.waitForIdle()

    assertFalse(state.showPoints)
    resetButton.assertIsNotEnabled()
    constrainEdgeCheckbox.assertIsNotEnabled()

    resetButton.performClick()
    constrainEdgeCheckbox.performClick()
    composeTestRule.waitForIdle()
    assertEquals(movedOffset, state.meshPoints[1][1].position)
    assertTrue(state.constrainEdgePoints)
    assertTrue(announcements.isEmpty())

    showPointsCheckbox.performClick()
    composeTestRule.waitForIdle()

    assertTrue(state.showPoints)
    resetButton.assertIsEnabled()
    constrainEdgeCheckbox.assertIsEnabled()
  }
}
