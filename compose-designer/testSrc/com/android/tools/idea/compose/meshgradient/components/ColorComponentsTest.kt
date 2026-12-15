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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.compose.preview.message
import com.intellij.testFramework.ApplicationRule
import kotlin.math.abs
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

@RunWith(JUnit4::class)
class ColorComponentsTest {
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(ApplicationRule()).around(composeTestRule)

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun editableColorSwatchSupportsDeleteViaKeyAndCustomAccessibilityAction() {
    var deletedCount = 0
    composeTestRule.setContent {
      Row {
        EditableColorSwatch(
          color = Color.Red,
          contentDescription = "Color stop 1: #FFFF0000",
          onClick = {},
          onDelete = { deletedCount++ },
        )
        EditableColorSwatch(
          color = Color.Blue,
          contentDescription = "Color stop 2: #FF0000FF",
          onClick = {},
          onDelete = null,
        )
      }
    }

    val deletable = composeTestRule.onNodeWithContentDescription("Color stop 1: #FFFF0000")
    val nonDeletable = composeTestRule.onNodeWithContentDescription("Color stop 2: #FF0000FF")

    val actions = deletable.fetchSemanticsNode().config[SemanticsActions.CustomActions]
    assertEquals(1, actions.size)
    assertEquals(message("gradient.editor.brush.delete.color"), actions[0].label)
    assertTrue(actions[0].action())
    assertEquals(1, deletedCount)

    deletable.performSemanticsAction(SemanticsActions.RequestFocus)
    deletable.performKeyInput { pressKey(Key.Delete) }
    composeTestRule.waitForIdle()
    assertEquals(2, deletedCount)

    assertFalse(SemanticsActions.CustomActions in nonDeletable.fetchSemanticsNode().config)
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun paletteSwatchGridAutoFocusesSelectedColorAndSupportsArrowKeyNavigation() {
    val palette = listOf(Color.Red, Color.Green, Color.Blue)
    val picked = mutableListOf<Color>()
    composeTestRule.setContent {
      Row {
        PaletteSwatchGrid(
          palette = palette,
          selectedColor = Color.Green,
          onColorSelected = { picked.add(it) },
        )
        AddColorButton(contentDescription = "Add Color", onClick = {})
      }
    }
    composeTestRule.waitForIdle()

    val redNode = composeTestRule.onNodeWithContentDescription(colorSwatchDescription(Color.Red))
    val greenNode = composeTestRule.onNodeWithContentDescription(colorSwatchDescription(Color.Green))
    val blueNode = composeTestRule.onNodeWithContentDescription(colorSwatchDescription(Color.Blue))
    val addNode = composeTestRule.onNodeWithContentDescription("Add Color")

    redNode.assertIsNotSelected()
    greenNode.assertIsSelected()
    greenNode.assertIsFocused()

    greenNode.performKeyInput { pressKey(Key.DirectionRight) }
    composeTestRule.waitForIdle()
    blueNode.assertIsFocused()

    blueNode.performKeyInput { pressKey(Key.DirectionRight) }
    composeTestRule.waitForIdle()
    addNode.assertIsFocused()

    addNode.performKeyInput { pressKey(Key.DirectionLeft) }
    composeTestRule.waitForIdle()
    blueNode.assertIsFocused()
  }

  @Test
  fun swatchesAndAddColorButtonMeetMinimumTargetSize() {
    val palette = listOf(Color.Green, Color.Blue)
    composeTestRule.setContent {
      Row {
        EditableColorSwatch(
          color = Color.Red,
          contentDescription = "Editable swatch",
          onClick = {},
        )
        AddColorButton(contentDescription = "Add Color", onClick = {})
        PaletteSwatchGrid(
          palette = palette,
          selectedColor = Color.Green,
          onColorSelected = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    val descriptions = listOf("Editable swatch", "Add Color") + palette.map(::colorSwatchDescription)
    descriptions.forEach { description ->
      composeTestRule.onNodeWithContentDescription(description).assertWidthIsAtLeast(24.dp).assertHeightIsAtLeast(24.dp)
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun paletteSwatchGridKeepsSelectedCheckmarkDistinctFromMovedFocus() {
    val testDensity = Density(2f)
    composeTestRule.setContent {
      CompositionLocalProvider(LocalDensity provides testDensity) {
        Box(modifier = Modifier.padding(8.dp)) {
          PaletteSwatchGrid(
            palette = listOf(Color.Black, Color.White),
            selectedColor = Color.Black,
            onColorSelected = {},
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    val blackNode = composeTestRule.onNodeWithContentDescription(colorSwatchDescription(Color.Black))
    val whiteNode = composeTestRule.onNodeWithContentDescription(colorSwatchDescription(Color.White))

    blackNode.assertIsSelected()
    blackNode.assertIsFocused()
    whiteNode.assertIsNotSelected()
    whiteNode.assertIsNotFocused()

    blackNode.performKeyInput { pressKey(Key.DirectionRight) }
    composeTestRule.waitForIdle()

    blackNode.assertIsSelected()
    blackNode.assertIsNotFocused()
    whiteNode.assertIsFocused()
    whiteNode.assertIsNotSelected()

    val pixels = composeTestRule.onRoot().captureToImage().toPixelMap()
    // Inset past the 1.dp border so a top-left-shifted checkmark is still measured inside the swatch interior.
    val scanInsetPx = with(testDensity) { 2.dp.roundToPx() }
    val blackBounds = blackNode.fetchSemanticsNode().boundsInRoot
    var brightCheckmarkPixels = 0
    var minX = Int.MAX_VALUE
    var maxX = Int.MIN_VALUE
    var minY = Int.MAX_VALUE
    var maxY = Int.MIN_VALUE
    for (y in (blackBounds.top.roundToInt() + scanInsetPx)..(blackBounds.bottom.roundToInt() - scanInsetPx)) {
      for (x in (blackBounds.left.roundToInt() + scanInsetPx)..(blackBounds.right.roundToInt() - scanInsetPx)) {
        if (pixels[x, y].luminance() > 0.7f) {
          brightCheckmarkPixels++
          minX = minOf(minX, x)
          maxX = maxOf(maxX, x)
          minY = minOf(minY, y)
          maxY = maxOf(maxY, y)
        }
      }
    }
    assertTrue("Expected bright checkmark pixels inside selected black swatch, got $brightCheckmarkPixels", brightCheckmarkPixels > 0)
    val tolerancePx = with(testDensity) { 1.5.dp.toPx() }
    val checkmarkCenterX = (minX + maxX) / 2f
    val checkmarkCenterY = (minY + maxY) / 2f
    assertTrue(
      "Expected checkmark X center ($checkmarkCenterX) within ${tolerancePx}px of swatch center (${blackBounds.center.x})",
      abs(checkmarkCenterX - blackBounds.center.x) <= tolerancePx,
    )
    assertTrue(
      "Expected checkmark Y center ($checkmarkCenterY) within ${tolerancePx}px of swatch center (${blackBounds.center.y})",
      abs(checkmarkCenterY - blackBounds.center.y) <= tolerancePx,
    )

    // Inset past the 1.dp border and 4.dp rounded corner arcs when checking the unselected white swatch.
    val insetPx = with(testDensity) { 4.dp.roundToPx() }
    val whiteBounds = whiteNode.fetchSemanticsNode().boundsInRoot
    for (y in (whiteBounds.top.roundToInt() + insetPx)..(whiteBounds.bottom.roundToInt() - insetPx)) {
      for (x in (whiteBounds.left.roundToInt() + insetPx)..(whiteBounds.right.roundToInt() - insetPx)) {
        val c = pixels[x, y]
        assertTrue(
          "Expected no dark checkmark pixels inside focused unselected white swatch, got $c at ($x,$y)",
          c.luminance() > 0.9f,
        )
      }
    }
  }

  @Test
  fun selectedColorSwatchRendersContrastingCheckmarkOnLightDarkAndTransparentColors() {
    val testDensity = Density(2f)
    var swatchColor by mutableStateOf(Color.White)
    var isSelected by mutableStateOf(false)

    fun setSwatchContent(darkMode: Boolean) {
      composeTestRule.setContent(darkMode = darkMode) {
        CompositionLocalProvider(LocalDensity provides testDensity) {
          Box(modifier = Modifier.background(JewelTheme.globalColors.panelBackground).padding(4.dp)) {
            ColorSwatch(color = swatchColor, selected = isSelected)
          }
        }
      }
      composeTestRule.waitForIdle()
    }

    fun captureSwatch(color: Color, selected: Boolean): PixelMap {
      composeTestRule.runOnIdle {
        swatchColor = color
        isSelected = selected
      }
      composeTestRule.waitForIdle()
      return composeTestRule.onRoot().captureToImage().toPixelMap()
    }

    fun assertContrastingCheckmark(color: Color, expectBrightCheckmark: Boolean) {
      val unselected = captureSwatch(color, selected = false)
      val selected = captureSwatch(color, selected = true)
      val insetPx = with(testDensity) { (4.dp + 4.dp).roundToPx() }
      var changedPixels = 0
      var contrastingCorePixels = 0
      for (y in insetPx until (selected.height - insetPx)) {
        for (x in insetPx until (selected.width - insetPx)) {
          val before = unselected[x, y]
          val after = selected[x, y]
          if (before != after) {
            changedPixels++
            val matchesContrast = if (expectBrightCheckmark) after.luminance() > 0.75f else after.luminance() < 0.25f
            if (matchesContrast) {
              contrastingCorePixels++
            }
          }
        }
      }
      assertTrue("Expected selected checkmark pixels to differ from unselected swatch for $color", changedPixels > 0)
      assertTrue(
        "Expected contrasting checkmark core pixels (expectBright=$expectBrightCheckmark) for $color, got $contrastingCorePixels",
        contrastingCorePixels > 0,
      )
    }

    setSwatchContent(darkMode = false)
    assertContrastingCheckmark(Color.White, expectBrightCheckmark = false)
    assertContrastingCheckmark(Color.Black, expectBrightCheckmark = true)
    assertContrastingCheckmark(Color.Transparent, expectBrightCheckmark = false)

    setSwatchContent(darkMode = true)
    assertContrastingCheckmark(Color.Transparent, expectBrightCheckmark = true)
  }
}
