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
package com.android.tools.profilers.taskbased.tabs.task.leakcanary.banner

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.taskbased.common.constants.strings.TaskBasedUxStrings
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.intellij.testFramework.ApplicationRule
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class LeakCanaryBannerTest {
  @get:org.junit.Rule val applicationRule = ApplicationRule()

  private lateinit var ideProfilerServices: FakeIdeProfilerServices

  @get:Rule val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()

  @Before
  fun setup() {
    ideProfilerServices = FakeIdeProfilerServices().apply { enableLeakCanaryOccurrences(true) }
  }

  @Test
  fun testBannerDisplaysAllElementsWhenFlagEnabled() {
    var onEditConfigClicked = false
    var onCloseClicked = false
    var onDoNotShowAgainClicked = false

    composeTestRule.setContent {
      LeakCanaryBanner(
        onBannerClose = { onCloseClicked = true },
        onBannerDoNotAskAgainClick = { onDoNotShowAgainClicked = true },
        onEditConfigurationClick = { onEditConfigClicked = true },
      )
    }

    composeTestRule.onNodeWithText(TaskBasedUxStrings.LEAKCANARY_BANNER_MESSAGE).assertIsDisplayed()
    composeTestRule.onNodeWithText(TaskBasedUxStrings.LEAKCANARY_EDIT_CONFIGURATION).assertIsDisplayed()
    composeTestRule.onNodeWithText(TaskBasedUxStrings.DONT_SHOW_AGAIN_TITLE).assertIsDisplayed()

    composeTestRule.onNodeWithText(TaskBasedUxStrings.LEAKCANARY_EDIT_CONFIGURATION).performClick()
    assertThat(onEditConfigClicked).isTrue()

    composeTestRule.onNodeWithText(TaskBasedUxStrings.DONT_SHOW_AGAIN_TITLE).performClick()
    assertThat(onDoNotShowAgainClicked).isTrue()

    composeTestRule.onNodeWithContentDescription("Close").performClick()
    assertThat(onCloseClicked).isTrue()
  }

  @Test
  fun testNarrowBannerWrapsTextAndLinks() {
    var onEditConfigClicked = false
    var onCloseClicked = false
    var onDoNotShowAgainClicked = false

    composeTestRule.setContent {
      // Much narrower than the message, so the text and the links must wrap to stay visible.
      Box(modifier = Modifier.width(200.dp)) {
        LeakCanaryBanner(
          onBannerClose = { onCloseClicked = true },
          onBannerDoNotAskAgainClick = { onDoNotShowAgainClicked = true },
          onEditConfigurationClick = { onEditConfigClicked = true },
        )
      }
    }

    val message = composeTestRule.onNodeWithText(TaskBasedUxStrings.LEAKCANARY_BANNER_MESSAGE).assertIsDisplayed()
    // The message must wrap onto more lines, not be cut off with "...".
    val layouts = mutableListOf<TextLayoutResult>()
    message.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    val layout = layouts.single()
    assertWithMessage("The message should wrap onto more lines").that(layout.lineCount).isGreaterThan(1)
    assertWithMessage("The message should not be cut off").that(layout.hasVisualOverflow).isFalse()
    // The links move below the message.
    val editLink = composeTestRule.onNodeWithText(TaskBasedUxStrings.LEAKCANARY_EDIT_CONFIGURATION).assertIsDisplayed()
    assertWithMessage("The links should be below the message")
      .that(editLink.fetchSemanticsNode().boundsInRoot.top)
      .isAtLeast(message.fetchSemanticsNode().boundsInRoot.bottom)

    editLink.performClick()
    assertThat(onEditConfigClicked).isTrue()
    composeTestRule.onNodeWithText(TaskBasedUxStrings.DONT_SHOW_AGAIN_TITLE).assertIsDisplayed().performClick()
    assertThat(onDoNotShowAgainClicked).isTrue()
    composeTestRule.onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
    assertThat(onCloseClicked).isTrue()
  }

  @Test
  fun testWideBannerKeepsTextAndLinksOnOneLine() {
    composeTestRule.setContent {
      Box(modifier = Modifier.requiredWidth(1200.dp)) {
        LeakCanaryBanner(onBannerClose = {}, onBannerDoNotAskAgainClick = {}, onEditConfigurationClick = {})
      }
    }

    // As before the fix: the message on the left, then the links and the close button on the right, all in one row.
    val message = composeTestRule.onNodeWithText(TaskBasedUxStrings.LEAKCANARY_BANNER_MESSAGE).fetchSemanticsNode().boundsInRoot
    val editLink = composeTestRule.onNodeWithText(TaskBasedUxStrings.LEAKCANARY_EDIT_CONFIGURATION).fetchSemanticsNode().boundsInRoot
    val doNotShowLink = composeTestRule.onNodeWithText(TaskBasedUxStrings.DONT_SHOW_AGAIN_TITLE).fetchSemanticsNode().boundsInRoot
    val close = composeTestRule.onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInRoot
    assertWithMessage("The links should be on the same line as the message")
      .that(editLink.top < message.bottom && message.top < editLink.bottom)
      .isTrue()
    // Left to right: message, Edit configuration, Don't show again, Close.
    val positions = listOf(message.right, editLink.left, editLink.right, doNotShowLink.left, doNotShowLink.right, close.left)
    assertWithMessage("The order should be: message, Edit configuration, Don't show again, Close").that(positions).isStrictlyOrdered()
    // The links are on the right, next to the close button, not right after the message.
    assertWithMessage("The links should be on the right")
      .that(editLink.left - message.right)
      .isGreaterThan(close.left - doNotShowLink.right)
  }

  @Test
  fun testLinksAreNeverCutOffAtAnyWidth() {
    val links = listOf(TaskBasedUxStrings.LEAKCANARY_EDIT_CONFIGURATION, TaskBasedUxStrings.DONT_SHOW_AGAIN_TITLE)
    var bannerWidth by mutableStateOf(2000.dp)
    composeTestRule.setContent {
      Box(modifier = Modifier.requiredWidth(bannerWidth)) {
        LeakCanaryBanner(onBannerClose = {}, onBannerDoNotAskAgainClick = {}, onEditConfigurationClick = {})
      }
    }
    fun bounds(text: String) = composeTestRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
    // In a very wide banner, each link has its full width.
    val fullWidths = links.associateWith { bounds(it).width }
    assertWithMessage("Could not measure the full width of the links").that(fullWidths.values.all { it > 0f }).isTrue()

    for (width in 200..1200 step 10) {
      bannerWidth = width.dp
      composeTestRule.waitForIdle()
      for (link in links) {
        assertWithMessage("\"$link\" is cut off at width $width").that(bounds(link).width).isAtLeast(fullWidths.getValue(link))
      }
      val message = bounds(TaskBasedUxStrings.LEAKCANARY_BANNER_MESSAGE)
      val editLink = bounds(TaskBasedUxStrings.LEAKCANARY_EDIT_CONFIGURATION)
      val doNotShowLink = bounds(TaskBasedUxStrings.DONT_SHOW_AGAIN_TITLE)
      // Next to the message, both links must be side by side. Below the message, they may wrap if even both don't fit there.
      val onMessageLine = editLink.top < message.bottom && message.top < editLink.bottom
      if (onMessageLine) {
        assertWithMessage("The links should be side by side next to the message at width $width")
          .that(editLink.top)
          .isEqualTo(doNotShowLink.top)
      } else {
        assertWithMessage("The links should be below the message at width $width").that(editLink.top).isAtLeast(message.bottom)
      }
    }
  }
}
