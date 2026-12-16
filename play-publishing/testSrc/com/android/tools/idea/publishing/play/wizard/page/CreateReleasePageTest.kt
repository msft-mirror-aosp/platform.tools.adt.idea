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
package com.android.tools.idea.publishing.play.wizard.page

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import com.android.mockito.kotlin.whenever
import com.android.tools.adtui.compose.LocalProject
import com.android.tools.adtui.compose.TestComposeWizard
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.publishing.AppPublishingService
import com.android.tools.idea.publishing.play.client.FakePlayPublishingClient
import com.android.tools.idea.publishing.play.client.NoAppListingException
import com.android.tools.idea.publishing.play.client.PlayPublishingClient
import com.android.tools.idea.publishing.play.client.PlayPublishingException
import com.android.tools.idea.publishing.play.client.type.AppEdit
import com.android.tools.idea.publishing.play.client.type.Bundle
import com.android.tools.idea.publishing.play.client.type.Track
import com.android.tools.idea.publishing.play.wizard.PlayPublishingWizardState
import com.android.tools.idea.publishing.play.wizard.clickExternalLinkAndAssertBrowsedUrl
import com.android.tools.idea.testing.NotificationRule
import com.google.common.truth.Truth.assertThat
import com.google.gct.login2.LoginFeatureRule
import com.google.gct.login2.LoginUsersRule
import com.intellij.ide.BrowserUtil
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.replaceService
import com.intellij.util.application
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito

@RunsInEdt
class CreateReleasePageTest {
  private val edtRule = EdtRule()
  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()
  private val notificationRule = NotificationRule(projectRule)
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()
  private val loginFeatureRule = LoginFeatureRule()
  private val loginUsersRule = LoginUsersRule()

  @get:Rule
  val ruleChain: RuleChain =
    RuleChain.outerRule(edtRule)
      .around(projectRule)
      .around(disposableRule)
      .around(notificationRule)
      .around(loginFeatureRule)
      .around(loginUsersRule)
      .around(composeTestRule)

  private lateinit var fakeClient: FakePlayPublishingClient
  private var errorTextColor: Color = Color.Unspecified
  private var infoTextColor: Color = Color.Unspecified

  @Before
  fun setUp() {
    loginUsersRule.setActiveUser("user@example.com")
    fakeClient = FakePlayPublishingClient()
    application.replaceService(PlayPublishingClient::class.java, fakeClient, disposableRule.disposable)
  }

  @After
  fun tearDown() {
    // Cancel background task if it is running at the end of the test.
    AppPublishingService.getInstance(projectRule.project).coroutineScope.coroutineContext.cancelChildren()
  }

  @Test
  fun testInitialStateLoading() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> CompletableDeferred<List<Track>>().await() })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    createWizard(state)

    composeTestRule.onNodeWithText("Create release").assertIsDisplayed()
    composeTestRule.onNodeWithText("Loading tracks...").assertIsDisplayed()
    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
  }

  @Test
  fun testNoTracksFound() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> emptyList() })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    createWizard(state)

    composeTestRule.onNodeWithText("No tracks found.").assertIsDisplayed()
    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
  }

  @Test
  fun testTracksLoaded() {
    fakeClient.config =
      FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal"), Track("alpha"), Track("production")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    createWizard(state)

    // Verify it automatically selects "internal"
    composeTestRule.onNodeWithText("Internal Test Track").assertIsDisplayed()

    // Production track should not be available for selection since shouldFilterTrack filters it out
    composeTestRule.onNodeWithText("Internal Test Track").performClick()
    composeTestRule.onNodeWithText("Alpha Track").assertIsDisplayed()

    // We don't support releasing to production from Android Studio.
    composeTestRule.onNodeWithText("Production Track").assertDoesNotExist()

    // Empty release notes are valid, so Publish app should be enabled.
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()
  }

  @Test
  fun testNewAppTrackFiltering() {
    fakeClient.config =
      FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal"), Track("alpha"), Track("production")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app", isAppCreated = true)
    createWizard(state)

    // Verify it automatically selects "internal"
    composeTestRule.onNodeWithText("Internal Test Track").assertIsDisplayed()

    // For new apps, ONLY "internal" should be available
    composeTestRule.onNodeWithText("Internal Test Track").performClick()
    composeTestRule.onNodeWithText("Alpha Track").assertDoesNotExist()
  }

  @Test
  fun testScrollableTracksList() {
    val manyTracks = listOf(Track("internal")) + (1..20).map { Track("track$it") }
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> manyTracks })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    createWizard(state)

    composeTestRule.onNodeWithText("Internal Test Track").assertIsDisplayed()
    composeTestRule.onNodeWithText("Internal Test Track").performClick()

    val comboBoxList = composeTestRule.onNodeWithTag("Jewel.ComboBox.List")
    comboBoxList.assertIsDisplayed()
    comboBoxList.assert(hasScrollAction())
    composeTestRule.onNodeWithText("Track20 Track").assertDoesNotExist()

    comboBoxList.performScrollToNode(hasText("Track20 Track"))
    composeTestRule.onNodeWithText("Track20 Track").assertIsDisplayed()
    composeTestRule.onNodeWithText("Track20 Track").performClick()

    composeTestRule.onNodeWithText("Track20 Track").assertIsDisplayed()
    composeTestRule
      .onNodeWithText("Publishing to this track requires a store listing and completed app setup in Play Console.", substring = true)
      .assertIsDisplayed()
  }

  @Test
  fun testNonInternalTrackShowsRequirementsBannerAndLearnMoreLink() {
    fakeClient.config =
      FakePlayPublishingClient.Config(
        listEditTracksCall = { _, _ -> listOf(Track("internal"), Track("alpha"), Track("beta"), Track("qa")) }
      )
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    createWizard(state)

    val bannerPrefix = "Publishing to this track requires a store listing and completed app setup in Play Console."

    // Initially "Internal Test Track" is selected, so the banner is hidden.
    composeTestRule.onNodeWithText("Internal Test Track").assertIsDisplayed()
    composeTestRule.onNodeWithText(bannerPrefix, substring = true).assertDoesNotExist()

    // Selecting Alpha Track displays the banner and Learn more link while keeping Publish app enabled.
    composeTestRule.onNodeWithText("Internal Test Track").performClick()
    composeTestRule.onNodeWithText("Alpha Track").performClick()
    val bannerTextNode = composeTestRule.onNodeWithText(bannerPrefix, substring = true)
    bannerTextNode.assertIsDisplayed()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    // Clicking "Learn more" opens the DAC redirect URL.
    bannerTextNode.clickExternalLinkAndAssertBrowsedUrl(
      "Learn more",
      "https://developer.android.com/r/studio-ui/publish/test-track-requirements",
    )

    // Selecting Beta Track keeps the banner displayed.
    composeTestRule.onNodeWithText("Alpha Track").performClick()
    composeTestRule.onNodeWithText("Beta Track").performClick()
    composeTestRule.onNodeWithText(bannerPrefix, substring = true).assertIsDisplayed()

    // Selecting a custom closed test track ("Qa Track") also keeps the banner displayed.
    composeTestRule.onNodeWithText("Beta Track").performClick()
    composeTestRule.onNodeWithText("Qa Track").performClick()
    composeTestRule.onNodeWithText(bannerPrefix, substring = true).assertIsDisplayed()

    // Switching back to Internal Test Track hides the banner.
    composeTestRule.onNodeWithText("Qa Track").performClick()
    composeTestRule.onNodeWithText("Internal Test Track").performClick()
    composeTestRule.onNodeWithText(bannerPrefix, substring = true).assertDoesNotExist()
  }

  @Test
  fun testDefaultNonInternalTrackShowsRequirementsBannerInitially() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("alpha")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    createWizard(state)

    composeTestRule.onNodeWithText("Alpha Track").assertIsDisplayed()
    composeTestRule
      .onNodeWithText("Publishing to this track requires a store listing and completed app setup in Play Console.", substring = true)
      .assertIsDisplayed()
  }

  @Test
  fun testInvalidReleaseNotesDisablesNext() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    state.releaseNotes = "invalid release notes"
    createWizard(state)

    composeTestRule.waitForIdle()
    val expectedError = "Invalid format. Release notes must be enclosed in language tags, e.g., <en-US>Release notes</en-US>"
    assertThat(errorTextColor).isNotEqualTo(infoTextColor)
    composeTestRule.onNodeWithText("Internal Test Track").assertIsDisplayed()
    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    val initialErrorNode = composeTestRule.onNodeWithText(expectedError).assertIsDisplayed()
    assertThat(initialErrorNode.renderedTextColor()).isEqualTo(errorTextColor)

    releaseNotesField().performClick()
    composeTestRule.waitForIdle()
    releaseNotesField().assertIsFocused()
    assertThat(composeTestRule.onNodeWithText(expectedError).assertIsDisplayed().renderedTextColor()).isEqualTo(infoTextColor)

    releaseNotesField().performTextReplacement("<en-US> valid </en-US>")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()
    composeTestRule
      .onNodeWithText("Enter release notes for each language within the tags. Up to 500 characters per language.")
      .assertIsDisplayed()
    composeTestRule.onNodeWithText(expectedError).assertDoesNotExist()

    // Replace text with invalid XML tags
    composeTestRule
      .onNode(hasText("<en-US> valid </en-US>", substring = true))
      .performTextReplacement("<en-US> valid </en-US> invalid text between")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    val focusedErrorNode = composeTestRule.onNodeWithText(expectedError)
    focusedErrorNode.assertIsDisplayed()
    assertThat(focusedErrorNode.renderedTextColor()).isEqualTo(infoTextColor)
    composeTestRule
      .onNodeWithText("Enter release notes for each language within the tags. Up to 500 characters per language.")
      .assertDoesNotExist()

    // Click on the Release name text field (which has placeholder "First Release") to clear focus from the Release notes text area
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    val unfocusedErrorNode = composeTestRule.onNodeWithText(expectedError)
    unfocusedErrorNode.assertIsDisplayed()
    assertThat(unfocusedErrorNode.renderedTextColor()).isEqualTo(errorTextColor)

    val invalidFormatCases =
      listOf(
        "</en-US>",
        "<en-US>Notes</en-US></en-US>",
        "prefix <en-US>Notes</en-US>",
        "<en-US>a</en-US> mid <fr-FR>b</fr-FR>",
        "<en-US>Notes",
        "<en-US>Notes</en-us>",
        "<en-US><en-US>Notes</en-US>",
        "<en-US></en-us>",
      )
    for (invalidNotes in invalidFormatCases) {
      releaseNotesField().performTextReplacement(invalidNotes)
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
      composeTestRule.onNodeWithText(expectedError).assertIsDisplayed()
    }

    // Mismatched-case empty <en-US></en-us> stays invalid and is not cleared on blur.
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()
    assertThat(releaseNotesField().editableText()).isEqualTo("<en-US></en-us>")
    assertThat(state.releaseNotes).isEqualTo("<en-US></en-us>")
    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    assertThat(composeTestRule.onNodeWithText(expectedError).assertIsDisplayed().renderedTextColor()).isEqualTo(errorTextColor)
  }

  @Test
  fun testNestedLanguageTagsDisablePublish() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app", releaseNotes = "<en-US> valid </en-US>")
    createWizard(state)
    composeTestRule.waitForIdle()

    val expectedError = "Invalid format. Language tags cannot be nested."
    val invalidInputs =
      listOf(
        "<en-US>\n<fr-FR>Notes</fr-FR>\n</en-US>",
        "<en-US>\n<en-US>Notes</en-US>\n</en-US>",
        "<en-US>\n<en-US>Notes</en-US>\n<fr-FR>Notes</fr-FR>\n</en-US>",
        "<en-US>\n<en-us>Notes</en-us>\n</en-US>",
        "<en-US>\n<fr-FR>Notes</fr-fr>\n</en-US>",
        "<en-US><b><fr-FR>Notes</fr-FR></b></en-US>",
        "<en-US><id>Notes</id></en-US>",
      )
    for (invalidNotes in invalidInputs) {
      releaseNotesField().performTextReplacement(invalidNotes)
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
      composeTestRule.onNodeWithText(expectedError).assertIsDisplayed()
    }

    val validInputs =
      listOf(
        "<en-US>Fixed List<String>, <id>, and <b>bold</b></en-US>",
        "<en-US>\nFixed support for <fr-FR> values\n</en-US>",
        "<en-US>\nFixed support for <fr-FR> values\n</en-US>\n<fr-FR>\nCorrections\n</fr-FR>",
        "<en-US>\n<id>\n</en-US>",
        "<en-US>\n<fr-FR>\n</en-US>",
        "<en-US>Notes</fr-FR></en-US>",
        "<en-US>a<fr-FR>b</en-US> <de-DE>c</fr-FR>d</de-DE>",
      )
    for (validNotes in validInputs) {
      releaseNotesField().performTextReplacement(validNotes)
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Publish app").assertIsEnabled()
      composeTestRule
        .onNodeWithText("Enter release notes for each language within the tags. Up to 500 characters per language.")
        .assertIsDisplayed()
    }
  }

  @Test
  fun testUnsupportedLanguageTagsDisablesNext() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    state.releaseNotes = "<en-US> valid </en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    // Replace text with unsupported language tag (e.g. <unsupported>)
    composeTestRule
      .onNode(hasText("<en-US> valid </en-US>", substring = true))
      .performTextReplacement("<unsupported> invalid </unsupported>")
    composeTestRule.waitForIdle()

    // Click on the Release name text field (which has placeholder "First Release") to clear focus from the Release notes text area
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Unsupported language tag(s): unsupported").assertIsDisplayed()
  }

  @Test
  fun testDuplicateReleaseNotesTagsDisablesNext() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    state.releaseNotes = "<en-US> valid </en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    // Replace text with duplicate tags
    composeTestRule
      .onNode(hasText("<en-US> valid </en-US>", substring = true))
      .performTextReplacement("<en-US> first </en-US> <en-US> second </en-US>")
    composeTestRule.waitForIdle()

    // Click on the Release name text field (which has placeholder "First Release") to clear focus from the Release notes text area
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Duplicate language tag(s): en-US").assertIsDisplayed()

    // Duplicate empty default tags remain invalid (and are not cleared on blur).
    releaseNotesField().performTextReplacement("<en-US></en-US> <en-US></en-US>")
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

    assertThat(releaseNotesField().editableText()).isEqualTo("<en-US></en-US> <en-US></en-US>")
    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Duplicate language tag(s): en-US").assertIsDisplayed()
  }

  @Test
  fun testDuplicateReleaseNotesTagsWithDifferentCasingDisablesNext() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    state.releaseNotes = "<en-US> valid </en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    // Replace text with duplicate tags with different casing
    composeTestRule
      .onNode(hasText("<en-US> valid </en-US>", substring = true))
      .performTextReplacement("<en-US> first </en-US> <en-us> second </en-us>")
    composeTestRule.waitForIdle()

    // Click on the Release name text field (which has placeholder "First Release") to clear focus from the Release notes text area
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Duplicate language tag(s): en-us").assertIsDisplayed()

    // Case-insensitive duplicate empty default tags remain invalid (and are not cleared on blur).
    releaseNotesField().performTextReplacement("<en-US></en-US> <en-us></en-us>")
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

    assertThat(releaseNotesField().editableText()).isEqualTo("<en-US></en-US> <en-us></en-us>")
    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Duplicate language tag(s): en-us").assertIsDisplayed()
  }

  @Test
  fun testCaseInsensitiveLanguageTags() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    // 'en-us' and 'EN-US' are different from 'en-US' in casing but should be accepted.
    state.releaseNotes = "<en-us> valid </en-us>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    // Replace text with EN-us tag
    composeTestRule.onNode(hasText("<en-us> valid </en-us>", substring = true)).performTextReplacement("<EN-us> valid </EN-us>")
    composeTestRule.waitForIdle()

    // Click on the Release name text field (which has placeholder "First Release") to clear focus from the Release notes text area
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()
    composeTestRule.onNodeWithText("Unsupported language tag").assertDoesNotExist()
  }

  @Test
  fun testReleaseNotesAtMaxCharactersIsValid() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    // 498 BMP chars + 1 supplementary emoji (2 UTF-16 code units) = 500 UTF-16 chars after trimming.
    state.releaseNotes = "<en-US>\n  ${"a".repeat(498)}\uD83D\uDE80  \n</en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()
  }

  @Test
  fun testReleaseNotesExceedingMaxCharactersDisablesPublish() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    state.releaseNotes = "<en-US> valid </en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    // 499 BMP chars + 1 supplementary emoji (2 UTF-16 code units) = 501 UTF-16 chars after trimming (rejected by Play).
    composeTestRule
      .onNode(hasText("<en-US> valid </en-US>", substring = true))
      .performTextReplacement("<en-US>\n  ${"a".repeat(499)}\uD83D\uDE80  \n</en-US>")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Release notes exceed 500 characters for: en-US (501/500)").assertIsDisplayed()

    // Reducing to 500 restores normal helper text and re-enables Publish app.
    composeTestRule.onNode(hasText("<en-US>", substring = true)).performTextReplacement("<en-US>${"a".repeat(500)}</en-US>")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()
    composeTestRule
      .onNodeWithText("Enter release notes for each language within the tags. Up to 500 characters per language.")
      .assertIsDisplayed()
  }

  @Test
  fun testReleaseNotesCharacterLimitWithMultipleLanguages() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    state.releaseNotes = "<en-US>${"a".repeat(500)}</en-US> <fr-FR>Notes</fr-FR>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    // Exceeding on a second language reports only the offending tag and disables Publish app.
    composeTestRule
      .onNode(hasText("<fr-FR>Notes</fr-FR>", substring = true))
      .performTextReplacement("<en-US>${"a".repeat(500)}</en-US> <fr-FR>${"b".repeat(505)}</fr-FR>")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Release notes exceed 500 characters for: fr-FR (505/500)").assertIsDisplayed()

    // Exceeding on multiple languages reports all offending tags.
    composeTestRule
      .onNode(hasText("<en-US>", substring = true))
      .performTextReplacement("<en-US>${"a".repeat(501)}</en-US> <fr-FR>${"b".repeat(505)}</fr-FR>")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Release notes exceed 500 characters for: en-US (501/500), fr-FR (505/500)").assertIsDisplayed()
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun testReleaseNotesPlaceholderAndTemplateInsertedOnFocus() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app", defaultLanguage = "fr-FR")
    createWizard(state)

    val placeholder = "<en-US>\nEnter release notes\n</en-US>"
    composeTestRule.onNodeWithText(placeholder).assertIsDisplayed()
    assertThat(releaseNotesField().editableText()).isEmpty()
    assertThat(state.releaseNotes).isEmpty()

    fun assertTemplateInserted() {
      composeTestRule.waitForIdle()
      assertThat(releaseNotesField().editableText()).isEqualTo("<en-US>\n\n</en-US>")
      assertThat(releaseNotesField().selectionRange()).isEqualTo(TextRange("<en-US>\n".length))
      assertThat(state.releaseNotes).isEmpty()
    }

    releaseNotesField().performClick()
    assertTemplateInserted()

    // Blurring resets the untouched template; programmatic focus and slow top-line click also place the caret between tags.
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()
    assertThat(releaseNotesField().editableText()).isEmpty()
    releaseNotesField().requestFocus()
    assertTemplateInserted()

    // Clearing all text while focused leaves the field empty without re-inserting the template until blurred and re-focused.
    releaseNotesField().performTextReplacement("")
    composeTestRule.waitForIdle()
    releaseNotesField().assertIsFocused()
    assertThat(releaseNotesField().editableText()).isEmpty()
    composeTestRule.onNodeWithText(placeholder).assertIsDisplayed()

    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()
    assertThat(releaseNotesField().editableText()).isEmpty()
    releaseNotesField().performMouseInput {
      moveTo(Offset(40f, 10f))
      press()
    }
    composeTestRule.mainClock.advanceTimeBy(100L)
    composeTestRule.waitForIdle()
    releaseNotesField().performMouseInput { release() }
    assertTemplateInserted()

    releaseNotesField().performTextInput("Bug fixes")
    composeTestRule.waitForIdle()

    assertThat(releaseNotesField().editableText()).isEqualTo("<en-US>\nBug fixes\n</en-US>")
    assertThat(state.releaseNotes).isEqualTo("<en-US>\nBug fixes\n</en-US>")
  }

  @Test
  fun testBlurClearsBlankDefaultAndWhitespaceAndPreservesNotesAndOtherLanguages() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    createWizard(state)

    releaseNotesField().performClick()
    releaseNotesField().performTextReplacement("  <en-US>\n   \n</en-US>  ")
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

    assertThat(releaseNotesField().editableText()).isEmpty()
    assertThat(state.releaseNotes).isEmpty()
    composeTestRule.onNodeWithText("<en-US>\nEnter release notes\n</en-US>").assertIsDisplayed()

    releaseNotesField().performClick()
    releaseNotesField().performTextReplacement("   \n  ")
    composeTestRule.waitForIdle()
    releaseNotesField().assertIsFocused()
    assertThat(releaseNotesField().editableText()).isEqualTo("   \n  ")
    assertThat(state.releaseNotes).isEmpty()

    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()
    assertThat(releaseNotesField().editableText()).isEmpty()
    assertThat(state.releaseNotes).isEmpty()
    composeTestRule.onNodeWithText("<en-US>\nEnter release notes\n</en-US>").assertIsDisplayed()

    releaseNotesField().performClick()
    releaseNotesField().performTextReplacement("<en-US>\nFix\n</en-US>")
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()
    assertThat(releaseNotesField().editableText()).isEqualTo("<en-US>\nFix\n</en-US>")
    assertThat(state.releaseNotes).isEqualTo("<en-US>\nFix\n</en-US>")

    // Blank default <en-US> is matched case-insensitively and cleared on blur.
    releaseNotesField().performTextReplacement("<en-us>\n\n</en-us>")
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()
    assertThat(releaseNotesField().editableText()).isEmpty()
    assertThat(state.releaseNotes).isEmpty()
    composeTestRule.onNodeWithText("<en-US>\nEnter release notes\n</en-US>").assertIsDisplayed()

    // Non-default empty tags remain in the field and state instead of being cleared on blur.
    releaseNotesField().performClick()
    releaseNotesField().performTextReplacement("<es-ES>\n\n</es-ES>")
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()
    assertThat(releaseNotesField().editableText()).isEqualTo("<es-ES>\n\n</es-ES>")
    assertThat(state.releaseNotes).isEqualTo("<es-ES>\n\n</es-ES>")

    // Returning from invalid/non-blank back to a blank default template clears stale wizard state.
    releaseNotesField().performTextReplacement("<en-US></en-US>")
    composeTestRule.waitForIdle()
    assertThat(state.releaseNotes).isEmpty()
  }

  @Test
  fun testPublishWhileFocusedOnBlankDefaultTemplateSubmitsEmptyMap() {
    val submittedPayloads = mutableListOf<Map<String, String>>()
    stubPublishAndCaptureReleaseNotes { submittedPayloads.add(it) }
    val state = PlayPublishingWizardState(packageName = "com.example.app", bundlePath = "/some/path/app.aab")
    createWizard(state)
    composeTestRule.waitForIdle()

    releaseNotesField().performClick()
    composeTestRule.waitForIdle()
    releaseNotesField().assertIsFocused()
    assertThat(releaseNotesField().editableText()).isEqualTo("<en-US>\n\n</en-US>")

    // Use SemanticsActions.OnClick so Publish app runs while the TextArea remains focused; a pointer
    // click requests focus on the button first, blurring and clearing the blank template before onClick.
    composeTestRule.onNodeWithText("Publish app").performSemanticsAction(SemanticsActions.OnClick)
    composeTestRule.waitUntil(5000) { notificationRule.notifications.size == 1 }
    releaseNotesField().assertIsFocused()
    assertThat(submittedPayloads).containsExactly(emptyMap<String, String>())

    releaseNotesField().performTextReplacement("<en-us>\n\n</en-us>")
    composeTestRule.waitForIdle()
    releaseNotesField().assertIsFocused()

    composeTestRule.onNodeWithText("Publish app").performSemanticsAction(SemanticsActions.OnClick)
    composeTestRule.waitUntil(5000) { notificationRule.notifications.size == 2 }
    assertThat(submittedPayloads).containsExactly(emptyMap<String, String>(), emptyMap<String, String>())

    // A real pointer click blurs the focused blank template, clears the field, and also submits an empty map.
    releaseNotesField().performTextReplacement("")
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()
    releaseNotesField().performClick()
    composeTestRule.waitForIdle()
    releaseNotesField().assertIsFocused()
    assertThat(releaseNotesField().editableText()).isEqualTo("<en-US>\n\n</en-US>")

    composeTestRule.onNodeWithText("Publish app").performClick()
    composeTestRule.waitUntil(5000) { notificationRule.notifications.size == 3 }
    releaseNotesField().assertIsNotFocused()
    assertThat(releaseNotesField().editableText()).isEmpty()
    assertThat(submittedPayloads).containsExactly(emptyMap<String, String>(), emptyMap<String, String>(), emptyMap<String, String>())
  }

  @Test
  fun testPublishBlocksStaleInvalidSubmitAndSubmitsEditedNotes() {
    var uploadArtifactCalled = false
    var submittedReleaseNotes: Map<String, String>? = null
    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal")) },
        uploadArtifactCall = { _, _, _ ->
          uploadArtifactCalled = true
          Bundle(1234, "", "")
        },
        createReleaseCall = { _, _, _, releaseNotes, _, _ -> submittedReleaseNotes = releaseNotes },
        commitEditCall = { _, _ -> },
      )

    val state =
      PlayPublishingWizardState(
        packageName = "com.example.app",
        bundlePath = "/some/path/app.aab",
        releaseName = "My Release",
        releaseNotes = "<en-US>Initial notes</en-US>",
      )
    val wizard = createWizard(state)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    // 1. Pre-recomposition invalid submit is blocked synchronously without closing the wizard.
    composeTestRule.mainClock.autoAdvance = false
    releaseNotesField().performTextReplacement("<en-US>${"a".repeat(501)}</en-US>")
    // performAction throws if nextAction was already replaced with Disabled.
    wizard.performAction(wizard.nextAction)
    composeTestRule.mainClock.autoAdvance = true
    composeTestRule.waitForIdle()
    assertThat(uploadArtifactCalled).isFalse()
    assertThat(submittedReleaseNotes).isNull()
    assertThat(wizard.coroutineScope.isActive).isTrue()

    // 2. Editing to valid non-empty notes submits the updated payload.
    releaseNotesField().performTextReplacement("<en-US>Updated notes</en-US>")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled().performClick()
    composeTestRule.waitUntil(5000) { notificationRule.notifications.isNotEmpty() }

    assertThat(submittedReleaseNotes).containsExactly("en-US", "Updated notes")
  }

  @Test
  fun testEmptyNonDefaultOrMultipleLanguageNotesDisablePublish() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app", releaseNotes = "<en-US> valid </en-US>")
    createWizard(state)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    val emptyCases =
      listOf(
        "<es-ES>\n\n</es-ES>" to "Release notes cannot be empty for: es-ES",
        "<en-US>\n\n</en-US>\n<fr-FR>Notes</fr-FR>" to "Release notes cannot be empty for: en-US",
        "<en-US>Notes</en-US>\n<fr-FR>\n\n</fr-FR>" to "Release notes cannot be empty for: fr-FR",
        "<en-US>\n\n</en-US> <fr-FR>\n\n</fr-FR>" to "Release notes cannot be empty for: en-US, fr-FR",
        "<fr-FR></fr-FR> <de-DE></de-DE>" to "Release notes cannot be empty for: fr-FR, de-DE",
      )
    for ((input, expectedError) in emptyCases) {
      releaseNotesField().performClick()
      releaseNotesField().performTextReplacement(input)
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
      val focusedError = composeTestRule.onNodeWithText(expectedError).assertIsDisplayed()
      assertThat(focusedError.renderedTextColor()).isEqualTo(infoTextColor)

      composeTestRule.onNodeWithText("First Release").performClick()
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
      val blurredError = composeTestRule.onNodeWithText(expectedError).assertIsDisplayed()
      assertThat(blurredError.renderedTextColor()).isEqualTo(errorTextColor)
    }
  }

  @Test
  fun testPublishAction() {
    var commitEditCalled = false
    var createReleaseCalled = false
    var uploadArtifactCalled = false

    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal")) },
        uploadArtifactCall = { _, _, _ ->
          uploadArtifactCalled = true
          Bundle(1234, "", "")
        },
        createReleaseCall = { pkg, editId, releaseName, releaseNotes, versionCode, trackId ->
          createReleaseCalled = true
          assertThat(pkg).isEqualTo("com.example.app")
          assertThat(editId).isEqualTo("editId123")
          assertThat(releaseName).isEqualTo("My Release")
          assertThat(versionCode).isEqualTo(1234)
          assertThat(trackId).isEqualTo("internal")
          assertThat(releaseNotes).containsEntry("en-US", "These are some notes")
        },
        commitEditCall = { _, _ -> commitEditCalled = true },
      )

    val state = PlayPublishingWizardState(packageName = "com.example.app", bundlePath = "/some/path/app.aab")
    state.releaseName = "My Release"
    state.releaseNotes = "<en-US>These are some notes</en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()
    composeTestRule.onNodeWithText("Publish app").performClick()

    composeTestRule.waitForIdle()

    // We can't easily wait for background Task, so we'll poll briefly
    composeTestRule.waitUntil(5000) { notificationRule.notifications.isNotEmpty() }

    assertThat(uploadArtifactCalled).isTrue()
    assertThat(createReleaseCalled).isTrue()
    assertThat(commitEditCalled).isTrue()
  }

  @Test
  fun testNotificationLink() {
    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal")) },
        uploadArtifactCall = { _, _, _ -> Bundle(1234, "", "") },
        createReleaseCall = { _, _, _, _, _, _ -> },
        commitEditCall = { _, _ -> },
      )

    val state = PlayPublishingWizardState(packageName = "com.example.app", appName = "My App", bundlePath = "/some/path/app.aab")
    state.releaseName = "My Release"
    state.releaseNotes = "<en-US>These are some notes</en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.waitUntil(5000) { notificationRule.notifications.isNotEmpty() }

    val notificationInfo = notificationRule.notifications.single()
    assertThat(notificationInfo.title).isEqualTo("Publishing successful")
    assertThat(notificationInfo.content)
      .isEqualTo("Your release \"My Release\" has been successfully uploaded to Internal Test Track for \"My App\".")

    val action = notificationInfo.actions.single()
    assertThat(action.templateText).isEqualTo("Open Play Console ↗")

    Mockito.mockStatic(BrowserUtil::class.java).use { browserUtil ->
      val browsedUrls = mutableListOf<String>()
      browserUtil.whenever<Unit> { BrowserUtil.browse(anyString()) }.thenAnswer { browsedUrls.add(it.arguments[0] as String) }

      val dummyNotification = Mockito.mock(Notification::class.java)
      (action as NotificationAction).actionPerformed(TestActionEvent.createTestEvent(), dummyNotification)
      assertThat(browsedUrls)
        .containsExactly(
          "https://accounts.google.com/AccountChooser?Email=user%40example.com&continue=https%3A%2F%2Fplay.google.com%2Fconsole%2Fpackage%2Fcom.example.app"
        )
    }
  }

  @Test
  fun testPublishActionFailureNotification() {
    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal")) },
        uploadArtifactCall = { _, _, _ -> throw PlayPublishingException("Socket Closed") },
      )

    val state = PlayPublishingWizardState(packageName = "com.example.app", bundlePath = "/some/path/app.aab")
    state.releaseName = "My Release"
    state.releaseNotes = "<en-US>These are some notes</en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.waitUntil(5000) { notificationRule.notifications.isNotEmpty() }

    val notificationInfo = notificationRule.notifications.single()
    assertThat(notificationInfo.title).isEqualTo("Publishing failed")
    assertThat(notificationInfo.content).isEqualTo("Socket Closed")
    assertThat(notificationInfo.actions).isEmpty()
  }

  @Test
  fun testPublishActionNoAppListingFailureNotificationShowsLearnMoreLink() {
    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal"), Track("alpha")) },
        uploadArtifactCall = { _, _, _ -> Bundle(1234, "", "") },
        createReleaseCall = { _, _, _, _, _, _ -> },
        commitEditCall = { _, _ -> throw NoAppListingException() },
      )

    val state = PlayPublishingWizardState(packageName = "com.example.app", bundlePath = "/some/path/app.aab")
    state.releaseName = "My Release"
    state.releaseNotes = "<en-US>These are some notes</en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Internal Test Track").performClick()
    composeTestRule.onNodeWithText("Alpha Track").performClick()
    composeTestRule.onNodeWithText("Publish app").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.waitUntil(5000) { notificationRule.notifications.isNotEmpty() }

    val notificationInfo = notificationRule.notifications.single()
    assertThat(notificationInfo.title).isEqualTo("Publishing failed")
    assertThat(notificationInfo.content).isEqualTo(NoAppListingException().message)

    val action = notificationInfo.actions.single()
    assertThat(action.templateText).isEqualTo("Learn more \u2197")

    Mockito.mockStatic(BrowserUtil::class.java).use { browserUtil ->
      val browsedUrls = mutableListOf<String>()
      browserUtil.whenever<Unit> { BrowserUtil.browse(anyString()) }.thenAnswer { browsedUrls.add(it.arguments[0] as String) }

      val dummyNotification = Mockito.mock(Notification::class.java)
      (action as NotificationAction).actionPerformed(TestActionEvent.createTestEvent(), dummyNotification)
      assertThat(browsedUrls).containsExactly("https://developer.android.com/r/studio-ui/publish/create-store-listing")
      Mockito.verify(dummyNotification, Mockito.never()).expire()
    }
  }

  @Test
  fun testPublishActionNoAppListingOnCreateReleaseShowsLearnMoreLink() {
    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal"), Track("alpha")) },
        uploadArtifactCall = { _, _, _ -> Bundle(1234, "", "") },
        createReleaseCall = { _, _, _, _, _, _ -> throw NoAppListingException() },
      )

    val state = PlayPublishingWizardState(packageName = "com.example.app", bundlePath = "/some/path/app.aab")
    state.releaseName = "My Release"
    state.releaseNotes = "<en-US>These are some notes</en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Internal Test Track").performClick()
    composeTestRule.onNodeWithText("Alpha Track").performClick()
    composeTestRule.onNodeWithText("Publish app").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.waitUntil(5000) { notificationRule.notifications.isNotEmpty() }

    val notificationInfo = notificationRule.notifications.single()
    assertThat(notificationInfo.title).isEqualTo("Publishing failed")
    assertThat(notificationInfo.content).isEqualTo(NoAppListingException().message)
    assertThat(notificationInfo.actions.single().templateText).isEqualTo("Learn more \u2197")
  }

  @Test
  fun testPublishActionCancelled() {
    val uploadBundleStarted = CompletableDeferred<Unit>()
    val uploadBundleCompleted = CompletableDeferred<Bundle>()
    var createReleaseCalled = false
    var commitEditCalled = false

    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal")) },
        uploadArtifactCall = { _, _, _ ->
          uploadBundleStarted.complete(Unit)
          uploadBundleCompleted.await()
        },
        createReleaseCall = { _, _, _, _, _, _ -> createReleaseCalled = true },
        commitEditCall = { _, _ -> commitEditCalled = true },
      )

    val state = PlayPublishingWizardState(packageName = "com.example.app", bundlePath = "/some/path/app.aab")
    state.releaseName = "My Release"
    state.releaseNotes = "<en-US>These are some notes</en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").performClick()

    // Wait until uploadBundle starts and suspends
    runBlocking { uploadBundleStarted.await() }

    // Cancel the uploading coroutines
    val scope = AppPublishingService.getInstance(projectRule.project).coroutineScope
    scope.coroutineContext.cancelChildren()

    // Complete the deferred to unblock, but since cancelled, it should throw CancellationException
    uploadBundleCompleted.completeExceptionally(CancellationException("Cancelled"))

    composeTestRule.waitForIdle()

    // Verify nothing else was called and no notification was sent
    assertThat(createReleaseCalled).isFalse()
    assertThat(commitEditCalled).isFalse()
    assertThat(notificationRule.notifications).isEmpty()
  }

  @Test
  fun testFailedToLoadTracksError() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> throw Exception("Network failure") })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    createWizard(state)

    composeTestRule.onNodeWithText("Failed to load tracks: Network failure").assertIsDisplayed()
    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
  }

  private fun stubPublishAndCaptureReleaseNotes(onCreateRelease: (Map<String, String>) -> Unit) {
    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal")) },
        uploadArtifactCall = { _, _, _ -> Bundle(1234, "", "") },
        createReleaseCall = { _, _, _, releaseNotes, _, _ -> onCreateRelease(releaseNotes) },
        commitEditCall = { _, _ -> },
      )
  }

  private fun releaseNotesField(): SemanticsNodeInteraction = composeTestRule.onAllNodes(hasSetTextAction())[1]

  private fun SemanticsNodeInteraction.editableText(): String = fetchSemanticsNode().config[SemanticsProperties.InputText].text

  private fun SemanticsNodeInteraction.selectionRange(): TextRange = fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]

  private fun SemanticsNodeInteraction.renderedTextColor(): Color {
    val results = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
    return results.single().layoutInput.style.color
  }

  private fun createWizard(state: PlayPublishingWizardState = PlayPublishingWizardState()): TestComposeWizard {
    val wizard = TestComposeWizard {
      getOrCreateState { state }
      CreateReleasePage()
    }
    composeTestRule.setContent {
      errorTextColor = JewelTheme.globalColors.text.error
      infoTextColor = JewelTheme.globalColors.text.info
      CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() }
    }
    return wizard
  }
}
