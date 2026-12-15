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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.compose.meshgradient.components.ERROR_ANNOUNCEMENT_DELAY
import com.android.tools.idea.compose.meshgradient.components.LocalAccessibilityAnnouncer
import com.android.tools.idea.compose.meshgradient.components.PALETTE_POPUP_MAX_HEIGHT
import com.android.tools.idea.compose.meshgradient.components.colorSwatchDescription
import com.android.tools.idea.compose.meshgradient.components.toHexString
import com.android.tools.idea.compose.preview.message
import com.android.tools.idea.testing.AndroidProjectRule
import org.junit.Assert.assertEquals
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

  @Test
  fun colorChooserKeepsCustomColorLinkVisibleWithLargePalette() {
    val extraColors = List(40) { index -> Color(0xFF100000L + index * 0x000503L) }
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        addAvailableColors(extraColors)
      }
    composeTestRule.setContent {
      Box(modifier = Modifier.size(460.dp, 570.dp)) {
        StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val firstStopColor = state.stops.first().color.toHexString()
    composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.color.stop.description", 1, firstStopColor)).performClick()
    composeTestRule.waitForIdle()

    val swatchGrid =
      composeTestRule.onNode(hasScrollAction() and hasAnyDescendant(hasContentDescription(colorSwatchDescription(extraColors.first()))))
    val gridBounds = swatchGrid.fetchSemanticsNode().boundsInRoot
    val maxGridHeightPx = with(composeTestRule.density) { PALETTE_POPUP_MAX_HEIGHT.toPx() }
    assertTrue(
      "Expected ColorChooser swatch grid height (${gridBounds.height}px) to be bounded by $PALETTE_POPUP_MAX_HEIGHT (${maxGridHeightPx}px)",
      gridBounds.height <= maxGridHeightPx + 1f,
    )

    val customColorLink = composeTestRule.onNodeWithText(message("gradient.editor.brush.color.custom")).assertIsDisplayed()
    val linkBounds = customColorLink.fetchSemanticsNode().boundsInRoot
    assertTrue(
      "Expected Custom Color link top (${linkBounds.top}px) below swatch grid bottom (${gridBounds.bottom}px)",
      linkBounds.top >= gridBounds.bottom,
    )
  }

  @Test
  fun colorChooserFocusesAndScrollsSelectedLastPaletteColorIntoView() {
    val extraColors = List(40) { index -> Color(0xFF100000L + index * 0x000503L) }
    val lastColor = extraColors.last()
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        addAvailableColors(extraColors)
        updateStopColor(stops.first().id, lastColor)
      }
    composeTestRule.setContent {
      Box(modifier = Modifier.size(460.dp, 570.dp)) {
        StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule
      .onNodeWithContentDescription(message("gradient.editor.brush.color.stop.description", 1, lastColor.toHexString()))
      .performClick()
    composeTestRule.waitForIdle()

    val swatchGrid =
      composeTestRule.onNode(hasScrollAction() and hasAnyDescendant(hasContentDescription(colorSwatchDescription(lastColor))))
    val gridBounds = swatchGrid.fetchSemanticsNode().boundsInRoot
    val selectedSwatch = composeTestRule.onNodeWithContentDescription(colorSwatchDescription(lastColor)).assertIsFocused()
    val swatchBounds = selectedSwatch.fetchSemanticsNode().boundsInRoot
    assertTrue(
      "Expected selected swatch (${swatchBounds.top}..${swatchBounds.bottom}) within swatch grid (${gridBounds.top}..${gridBounds.bottom})",
      swatchBounds.top >= gridBounds.top - 1f && swatchBounds.bottom <= gridBounds.bottom + 1f,
    )
  }

  @Test
  fun playgroundKeepsGeneratedCodeVisible() {
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        setExplicitFractions(true)
        repeat(4) { addColorStop(Color.Green) }
      }
    composeTestRule.setContent {
      Box(modifier = Modifier.size(520.dp, 646.dp)) {
        StandardGradientEditorScreen(
          project = projectRule.project,
          state = state,
          isEditingExisting = false,
          renderCodeEditor = false,
        )
      }
    }
    composeTestRule.waitForIdle()

    val containerHeightPx = with(composeTestRule.density) { 646.dp.toPx() }
    val titleBounds =
      composeTestRule.onNodeWithText(message("gradient.editor.code.title")).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    val copyBounds =
      composeTestRule.onNodeWithText(message("gradient.editor.code.copy")).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    assertTrue(
      "Expected Generated Code title (${titleBounds.bottom}px) within 646.dp (${containerHeightPx}px)",
      titleBounds.bottom <= containerHeightPx,
    )
    assertTrue(
      "Expected Copy Code button (${copyBounds.bottom}px) within 646.dp (${containerHeightPx}px)",
      copyBounds.bottom <= containerHeightPx,
    )
    val remainingHeightPx = containerHeightPx - copyBounds.bottom
    val minRemainingHeightPx = with(composeTestRule.density) { 100.dp.toPx() }
    assertTrue(
      "Expected at least 100.dp (${minRemainingHeightPx}px) below Copy Code, got ${remainingHeightPx}px",
      remainingHeightPx >= minRemainingHeightPx,
    )
  }

  @Test
  fun playgroundShortWindowCapsReservedCodeHeightAtOneThird() {
    val state = GradientEditorState().apply { currentType = GradientType.LINEAR }
    composeTestRule.setContent {
      Box(modifier = Modifier.size(460.dp, 300.dp)) {
        StandardGradientEditorScreen(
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
  fun colorChooserSelectsStopColorOnlyWhenEditingExistingStop() {
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(listOf(Color.Red, Color.Blue), colorStops = null)
        addAvailableColors(listOf(Color.White))
      }
    composeTestRule.setContent {
      StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
    }
    composeTestRule.waitForIdle()

    val firstStopDescription = message("gradient.editor.brush.color.stop.description", 1, Color.Red.toHexString())
    composeTestRule.onNodeWithContentDescription(firstStopDescription).performClick()
    composeTestRule.waitForIdle()

    val selectedRedSwatch = composeTestRule.onNode(isSelected())
    selectedRedSwatch.assertIsDisplayed()
    assertEquals(
      listOf(colorSwatchDescription(Color.Red)),
      selectedRedSwatch.fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )
    composeTestRule.onNodeWithContentDescription(colorSwatchDescription(Color.White)).assertIsNotSelected()

    selectedRedSwatch.performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(message("gradient.editor.brush.color.custom")).assertDoesNotExist()
    composeTestRule.onAllNodes(isSelected()).assertCountEquals(0)

    composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.add.color")).performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText(message("gradient.editor.brush.color.custom")).assertIsDisplayed()
    composeTestRule.onNodeWithContentDescription(colorSwatchDescription(Color.White)).assertIsDisplayed().assertIsNotSelected()
    composeTestRule.onAllNodes(isSelected()).assertCountEquals(0)
  }

  @Test
  fun emptyPreviewWidthOrHeightShowsVisibleErrorTextUntilValidInputIsEntered() {
    val state = GradientEditorState().apply { currentType = GradientType.LINEAR }
    composeTestRule.setContent {
      StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
    }
    composeTestRule.waitForIdle()

    val widthLabel = message("gradient.editor.brush.preview.width.description")
    val heightLabel = message("gradient.editor.brush.preview.height.description")
    val widthError =
      message("gradient.editor.input.invalid.labeled", widthLabel, message("gradient.editor.input.invalid.range", "1", "100000"))
    val heightError =
      message("gradient.editor.input.invalid.labeled", heightLabel, message("gradient.editor.input.invalid.range", "1", "100000"))

    val widthField = composeTestRule.onNodeWithContentDescription(widthLabel)
    widthField.performSemanticsAction(SemanticsActions.RequestFocus)
    widthField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(widthError).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText(heightError).assertDoesNotExist()

    widthField.performTextReplacement("300")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(widthError).assertDoesNotExist()

    val heightField = composeTestRule.onNodeWithContentDescription(heightLabel)
    heightField.performSemanticsAction(SemanticsActions.RequestFocus)
    heightField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(heightError).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText(widthError).assertDoesNotExist()

    heightField.performTextReplacement("300")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(heightError).assertDoesNotExist()
  }

  @Test
  fun emptyColorStopPositionErrorClearsWhenExplicitStopsUnchecked() {
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(emptyList(), listOf(0f to Color.Red, 1f to Color.Blue))
      }
    composeTestRule.setContent {
      StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
    }
    composeTestRule.waitForIdle()

    val stopLabel = message("gradient.editor.brush.color.stop.position.description", 1)
    val stopError = message("gradient.editor.input.invalid.labeled", stopLabel, message("gradient.editor.input.invalid.range", "0", "1"))

    val stopField = composeTestRule.onNodeWithContentDescription(stopLabel)
    stopField.performSemanticsAction(SemanticsActions.RequestFocus)
    stopField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(stopError).performScrollTo().assertIsDisplayed()

    val explicitCheckbox = composeTestRule.onNodeWithText(message("gradient.editor.brush.explicit.stops"))
    explicitCheckbox.performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(stopError).assertDoesNotExist()

    explicitCheckbox.performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(stopError).assertDoesNotExist()
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun emptyColorStopPositionErrorClearsWhenStopDeleted() {
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(emptyList(), listOf(0f to Color.Red, 0.5f to Color.Green, 1f to Color.Blue))
      }
    composeTestRule.setContent {
      StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
    }
    composeTestRule.waitForIdle()

    val stopLabel = message("gradient.editor.brush.color.stop.position.description", 1)
    val stopError = message("gradient.editor.input.invalid.labeled", stopLabel, message("gradient.editor.input.invalid.range", "0", "1"))

    val stopField = composeTestRule.onNodeWithContentDescription(stopLabel)
    stopField.performSemanticsAction(SemanticsActions.RequestFocus)
    stopField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(stopError).performScrollTo().assertIsDisplayed()

    val firstStopDescription = message("gradient.editor.brush.color.stop.fraction.description", 1, Color.Red.toHexString(), formatFloat(0f))
    val firstStopSwatch = composeTestRule.onNodeWithContentDescription(firstStopDescription)
    firstStopSwatch.performSemanticsAction(SemanticsActions.RequestFocus)
    firstStopSwatch.performKeyInput { pressKey(Key.Delete) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(stopError).assertDoesNotExist()
  }

  @Test
  fun invalidStartOffsetXOrYShowsVisibleErrorTextUntilValidOrCleared() {
    val state = GradientEditorState().apply { currentType = GradientType.LINEAR }
    composeTestRule.setContent {
      StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
    }
    composeTestRule.waitForIdle()

    val startXLabel =
      message(
        "gradient.editor.brush.coordinate.description",
        message("gradient.editor.brush.start"),
        message("gradient.editor.brush.param.x"),
      )
    val startYLabel =
      message(
        "gradient.editor.brush.coordinate.description",
        message("gradient.editor.brush.start"),
        message("gradient.editor.brush.param.y"),
      )
    val startXError = message("gradient.editor.input.invalid.labeled", startXLabel, message("gradient.editor.input.invalid"))
    val startYError = message("gradient.editor.input.invalid.labeled", startYLabel, message("gradient.editor.input.invalid"))

    val startXField = composeTestRule.onNodeWithContentDescription(startXLabel)
    startXField.performSemanticsAction(SemanticsActions.RequestFocus)
    startXField.performTextReplacement(".")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(startXError).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText(startYError).assertDoesNotExist()

    startXField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(startXError).assertDoesNotExist()

    val startYField = composeTestRule.onNodeWithContentDescription(startYLabel)
    startYField.performSemanticsAction(SemanticsActions.RequestFocus)
    startYField.performTextReplacement(".")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(startYError).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText(startXError).assertDoesNotExist()

    startYField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(startYError).assertDoesNotExist()
  }

  @Test
  fun invalidRadialRadiusShowsVisibleMinErrorTextUntilValidOrCleared() {
    val state = GradientEditorState().apply { currentType = GradientType.RADIAL }
    composeTestRule.setContent {
      StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
    }
    composeTestRule.waitForIdle()

    val radiusLabel = message("gradient.editor.brush.radius")
    val radiusError = message("gradient.editor.input.invalid.labeled", radiusLabel, message("gradient.editor.input.invalid.min", "0.01"))

    val radiusField = composeTestRule.onNodeWithContentDescription(radiusLabel)
    radiusField.performSemanticsAction(SemanticsActions.RequestFocus)
    radiusField.performTextReplacement(".")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(radiusError).performScrollTo().assertIsDisplayed()

    radiusField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(radiusError).assertDoesNotExist()
  }

  @Test
  fun playgroundKeepsGeneratedCodeHeaderVisibleWithErrors() {
    val explicitStops = List(6) { index -> (index / 5f) to Color(0xFF100000L + index * 0x002211L) }
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(emptyList(), explicitStops)
      }
    composeTestRule.setContent {
      Box(modifier = Modifier.size(520.dp, 646.dp)) {
        StandardGradientEditorScreen(
          project = projectRule.project,
          state = state,
          isEditingExisting = false,
          renderCodeEditor = false,
        )
      }
    }
    composeTestRule.waitForIdle()

    val widthLabel = message("gradient.editor.brush.preview.width.description")
    val stopLabel = message("gradient.editor.brush.color.stop.position.description", 1)
    val widthError =
      message("gradient.editor.input.invalid.labeled", widthLabel, message("gradient.editor.input.invalid.range", "1", "100000"))
    val stopError = message("gradient.editor.input.invalid.labeled", stopLabel, message("gradient.editor.input.invalid.range", "0", "1"))

    val widthField = composeTestRule.onNodeWithContentDescription(widthLabel)
    widthField.performSemanticsAction(SemanticsActions.RequestFocus)
    widthField.performTextReplacement("")
    composeTestRule.waitForIdle()

    val stopField = composeTestRule.onNodeWithContentDescription(stopLabel)
    stopField.performSemanticsAction(SemanticsActions.RequestFocus)
    stopField.performTextReplacement("")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText(widthError).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText(stopError).performScrollTo().assertIsDisplayed()

    val rootHeightPx = with(composeTestRule.density) { 646.dp.toPx() }
    val minEditorHeightPx = with(composeTestRule.density) { 100.dp.toPx() }
    val titleBounds =
      composeTestRule.onNodeWithText(message("gradient.editor.code.title")).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    val copyBounds =
      composeTestRule.onNodeWithText(message("gradient.editor.code.copy")).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    assertTrue(
      "Expected Generated Code title bottom (${titleBounds.bottom}px) <= rootHeightPx (${rootHeightPx}px)",
      titleBounds.bottom <= rootHeightPx,
    )
    assertTrue(
      "Expected Copy Code button bottom (${copyBounds.bottom}px) <= rootHeightPx (${rootHeightPx}px)",
      copyBounds.bottom <= rootHeightPx,
    )
    val remainingHeightPx = rootHeightPx - copyBounds.bottom
    assertTrue(
      "Expected remaining height below Copy Code (${remainingHeightPx}px) >= 100.dp (${minEditorHeightPx}px)",
      remainingHeightPx >= minEditorHeightPx,
    )
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun deletingColorStopViaKeyAndAccessibilityActionAnnouncesUntilMinimumStops() {
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(listOf(Color.Red, Color.Green, Color.Blue, Color.Yellow), colorStops = null)
      }
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val greenSwatch =
      composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.color.stop.description", 2, Color.Green.toHexString()))
    greenSwatch.performSemanticsAction(SemanticsActions.RequestFocus)
    greenSwatch.performKeyInput { pressKey(Key.Delete) }
    composeTestRule.waitForIdle()

    val blueSwatch =
      composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.color.stop.description", 2, Color.Blue.toHexString()))
    val deleteAction =
      blueSwatch.fetchSemanticsNode().config[SemanticsActions.CustomActions].single {
        it.label == message("gradient.editor.brush.delete.color")
      }
    composeTestRule.runOnUiThread { deleteAction.action() }
    composeTestRule.waitForIdle()

    val redSwatch =
      composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.color.stop.description", 1, Color.Red.toHexString()))
    val redActions = redSwatch.fetchSemanticsNode().config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
    assertFalse(redActions.any { it.label == message("gradient.editor.brush.delete.color") })
    redSwatch.performSemanticsAction(SemanticsActions.RequestFocus)
    redSwatch.performKeyInput { pressKey(Key.Delete) }
    composeTestRule.waitForIdle()

    assertEquals(listOf(Color.Red, Color.Yellow), state.colors)
    assertEquals(
      listOf(
        message("gradient.editor.announcement.color.stop.removed", 2, Color.Green.toHexString()),
        message("gradient.editor.announcement.color.stop.removed", 2, Color.Blue.toHexString()),
      ),
      announcements,
    )
  }

  @Test
  fun deletingColorStopTwiceBeforeRecompositionAnnouncesOnce() {
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(listOf(Color.Red, Color.Green, Color.Blue), colorStops = null)
      }
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val greenSwatch =
      composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.color.stop.description", 2, Color.Green.toHexString()))
    val deleteAction =
      greenSwatch.fetchSemanticsNode().config[SemanticsActions.CustomActions].single {
        it.label == message("gradient.editor.brush.delete.color")
      }
    composeTestRule.runOnUiThread {
      deleteAction.action()
      deleteAction.action()
    }
    composeTestRule.waitForIdle()

    assertEquals(listOf(Color.Red, Color.Blue), state.colors)
    assertEquals(
      listOf(message("gradient.editor.announcement.color.stop.removed", 2, Color.Green.toHexString())),
      announcements,
    )
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun deletingFirstStopWhileSecondStopIsInvalidAnnouncesOnlyDeletionAndUpdatesLabel() {
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(emptyList(), listOf(0f to Color.Red, 0.5f to Color.Green, 1f to Color.Blue))
      }
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val stop1Error =
      message(
        "gradient.editor.input.invalid.labeled",
        message("gradient.editor.brush.color.stop.position.description", 1),
        message("gradient.editor.input.invalid.range", "0", "1"),
      )
    val stop2Error =
      message(
        "gradient.editor.input.invalid.labeled",
        message("gradient.editor.brush.color.stop.position.description", 2),
        message("gradient.editor.input.invalid.range", "0", "1"),
      )

    val secondStopField = composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.color.stop.position.description", 2))
    secondStopField.performSemanticsAction(SemanticsActions.RequestFocus)
    secondStopField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(stop2Error).performScrollTo().assertIsDisplayed()

    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds + 100)
    composeTestRule.waitForIdle()
    assertEquals(listOf(stop2Error), announcements)
    announcements.clear()

    val firstStopSwatch =
      composeTestRule.onNodeWithContentDescription(
        message("gradient.editor.brush.color.stop.fraction.description", 1, Color.Red.toHexString(), formatFloat(0f))
      )
    firstStopSwatch.performSemanticsAction(SemanticsActions.RequestFocus)
    firstStopSwatch.performKeyInput { pressKey(Key.Delete) }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText(stop2Error).assertDoesNotExist()
    composeTestRule.onNodeWithText(stop1Error).performScrollTo().assertIsDisplayed()

    val expectedDeletionAnnouncement = message("gradient.editor.announcement.color.stop.removed", 1, Color.Red.toHexString())
    assertEquals(listOf(expectedDeletionAnnouncement), announcements)

    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds * 2)
    composeTestRule.waitForIdle()
    assertEquals(listOf(expectedDeletionAnnouncement), announcements)
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun deletingFirstStopWhenBothStopsAreInvalidAnnouncesOnlyDeletionAndPreservesSecondError() {
    val state =
      GradientEditorState().apply {
        currentType = GradientType.LINEAR
        loadColorStops(emptyList(), listOf(0f to Color.Red, 0.5f to Color.Green, 1f to Color.Blue))
      }
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val stop1Error =
      message(
        "gradient.editor.input.invalid.labeled",
        message("gradient.editor.brush.color.stop.position.description", 1),
        message("gradient.editor.input.invalid.range", "0", "1"),
      )
    val stop2Error =
      message(
        "gradient.editor.input.invalid.labeled",
        message("gradient.editor.brush.color.stop.position.description", 2),
        message("gradient.editor.input.invalid.range", "0", "1"),
      )

    val firstStopField = composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.color.stop.position.description", 1))
    firstStopField.performSemanticsAction(SemanticsActions.RequestFocus)
    firstStopField.performTextReplacement("")
    composeTestRule.waitForIdle()

    val secondStopField = composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.color.stop.position.description", 2))
    secondStopField.performSemanticsAction(SemanticsActions.RequestFocus)
    secondStopField.performTextReplacement("")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText(stop1Error).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText(stop2Error).performScrollTo().assertIsDisplayed()

    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds + 100)
    composeTestRule.waitForIdle()
    assertEquals(listOf(stop1Error, stop2Error), announcements)
    announcements.clear()

    val firstStopSwatch =
      composeTestRule.onNodeWithContentDescription(
        message("gradient.editor.brush.color.stop.fraction.description", 1, Color.Red.toHexString(), formatFloat(0f))
      )
    firstStopSwatch.performSemanticsAction(SemanticsActions.RequestFocus)
    firstStopSwatch.performKeyInput { pressKey(Key.Delete) }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText(stop2Error).assertDoesNotExist()
    composeTestRule.onNodeWithText(stop1Error).performScrollTo().assertIsDisplayed()

    val expectedDeletionAnnouncement = message("gradient.editor.announcement.color.stop.removed", 1, Color.Red.toHexString())
    assertEquals(listOf(expectedDeletionAnnouncement), announcements)

    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds * 2)
    composeTestRule.waitForIdle()
    assertEquals(listOf(expectedDeletionAnnouncement), announcements)

    val survivingStopField =
      composeTestRule.onNodeWithContentDescription(message("gradient.editor.brush.color.stop.position.description", 1))
    survivingStopField.performSemanticsAction(SemanticsActions.RequestFocus)
    survivingStopField.performTextReplacement("0.5")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText(stop1Error).assertDoesNotExist()
  }

  @Test
  fun clearingPreviewWidthAnnouncesErrorOnlyAfterDebounce() {
    val state = GradientEditorState().apply { currentType = GradientType.LINEAR }
    val announcements = mutableListOf<String>()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalAccessibilityAnnouncer provides { announcements.add(it) }) {
        StandardGradientEditorScreen(project = projectRule.project, state = state, isEditingExisting = true)
      }
    }
    composeTestRule.waitForIdle()

    val widthLabel = message("gradient.editor.brush.preview.width.description")
    val expectedError =
      message("gradient.editor.input.invalid.labeled", widthLabel, message("gradient.editor.input.invalid.range", "1", "100000"))

    val widthField = composeTestRule.onNodeWithContentDescription(widthLabel)
    widthField.performSemanticsAction(SemanticsActions.RequestFocus)
    widthField.performTextReplacement("")
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds - 100)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)

    widthField.performTextReplacement("300")
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds + 100)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)

    widthField.performTextReplacement("")
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)
    composeTestRule.mainClock.advanceTimeBy(ERROR_ANNOUNCEMENT_DELAY.inWholeMilliseconds - 100)
    composeTestRule.waitForIdle()
    assertEquals(emptyList<String>(), announcements)

    composeTestRule.mainClock.advanceTimeBy(200)
    composeTestRule.waitForIdle()
    assertEquals(listOf(expectedError), announcements)
  }
}
