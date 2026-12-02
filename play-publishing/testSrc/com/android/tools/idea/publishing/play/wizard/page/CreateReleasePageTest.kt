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
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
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

    // By default <en-US> is provided in DEFAULT_RELEASE_NOTES which is valid XML tags.
    // Publish app should be enabled.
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
    state.releaseNotes = "<en-US> valid </en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()
    composeTestRule
      .onNodeWithText("Enter release notes for each language within the tags. Up to 500 characters per language.")
      .assertIsDisplayed()
    composeTestRule
      .onNodeWithText("Invalid format. Release notes must be enclosed in language tags, e.g., <en-US>Release notes</en-US>")
      .assertDoesNotExist()

    // Replace text with invalid XML tags
    composeTestRule
      .onNode(hasText("<en-US> valid </en-US>", substring = true))
      .performTextReplacement("<en-US> valid </en-US> invalid text between")

    advancePastDebounce()
    composeTestRule.waitForIdle()

    // Click on the Release name text field (which has placeholder "First Release") to clear focus from the Release notes text area
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule
      .onNodeWithText("Invalid format. Release notes must be enclosed in language tags, e.g., <en-US>Release notes</en-US>")
      .assertIsDisplayed()
    composeTestRule
      .onNodeWithText("Enter release notes for each language within the tags. Up to 500 characters per language.")
      .assertDoesNotExist()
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

    advancePastDebounce()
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

    advancePastDebounce()
    composeTestRule.waitForIdle()

    // Click on the Release name text field (which has placeholder "First Release") to clear focus from the Release notes text area
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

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

    advancePastDebounce()
    composeTestRule.waitForIdle()

    // Click on the Release name text field (which has placeholder "First Release") to clear focus from the Release notes text area
    composeTestRule.onNodeWithText("First Release").performClick()
    composeTestRule.waitForIdle()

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

    advancePastDebounce()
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

    advancePastDebounce()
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

    advancePastDebounce()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Release notes exceed 500 characters for: fr-FR (505/500)").assertIsDisplayed()

    // Exceeding on multiple languages reports all offending tags.
    composeTestRule
      .onNode(hasText("<en-US>", substring = true))
      .performTextReplacement("<en-US>${"a".repeat(501)}</en-US> <fr-FR>${"b".repeat(505)}</fr-FR>")

    advancePastDebounce()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Release notes exceed 500 characters for: en-US (501/500), fr-FR (505/500)").assertIsDisplayed()
  }

  @Test
  fun testPublishDuringDebounceSubmitsLatestValidReleaseNotes() {
    var submittedReleaseNotes: Map<String, String>? = null
    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal")) },
        uploadArtifactCall = { _, _, _ -> Bundle(1234, "", "") },
        createReleaseCall = { _, _, _, releaseNotes, _, _ -> submittedReleaseNotes = releaseNotes },
        commitEditCall = { _, _ -> },
      )

    val state = PlayPublishingWizardState(packageName = "com.example.app", bundlePath = "/some/path/app.aab")
    state.releaseName = "My Release"
    state.releaseNotes = "<en-US>Initial notes</en-US>"
    createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    composeTestRule.mainClock.autoAdvance = false
    composeTestRule.onNode(hasText("<en-US>Initial notes</en-US>", substring = true)).performTextReplacement("<en-US>Updated notes</en-US>")
    composeTestRule.onNodeWithText("Publish app").performClick()
    composeTestRule.mainClock.autoAdvance = true

    composeTestRule.waitUntil(5000) { notificationRule.notifications.isNotEmpty() }

    assertThat(submittedReleaseNotes).containsExactly("en-US", "Updated notes")
  }

  @Test
  fun testPublishDuringDebounceWithInvalidReleaseNotesBlocksAndShowsError() {
    var uploadArtifactCalled = false
    var createReleaseCalled = false
    fakeClient.config =
      FakePlayPublishingClient.Config(
        insertEditCall = { AppEdit("editId123", "expiry") },
        listEditTracksCall = { _, _ -> listOf(Track("internal")) },
        uploadArtifactCall = { _, _, _ ->
          uploadArtifactCalled = true
          Bundle(1234, "", "")
        },
        createReleaseCall = { _, _, _, _, _, _ -> createReleaseCalled = true },
      )

    val state = PlayPublishingWizardState(packageName = "com.example.app", bundlePath = "/some/path/app.aab")
    state.releaseName = "My Release"
    state.releaseNotes = "<en-US>Initial notes</en-US>"
    val wizard = createWizard(state)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    composeTestRule.mainClock.autoAdvance = false
    composeTestRule
      .onNode(hasText("<en-US>Initial notes</en-US>", substring = true))
      .performTextReplacement("<en-US>${"a".repeat(501)}</en-US>")
    composeTestRule.mainClock.advanceTimeBy(100L)

    // Still inside the debounce window: error isn't shown yet and Publish app remains enabled.
    composeTestRule.onNodeWithText("Release notes exceed 500 characters for: en-US (501/500)").assertDoesNotExist()
    composeTestRule.onNodeWithText("Publish app").assertIsEnabled()

    // Clicking Publish app validates synchronously, blocks submission, keeps wizard open, and shows the error.
    composeTestRule.onNodeWithText("Publish app").performClick()
    composeTestRule.mainClock.advanceTimeByFrame()

    assertThat(uploadArtifactCalled).isFalse()
    assertThat(createReleaseCalled).isFalse()
    assertThat(wizard.coroutineScope.isActive).isTrue()
    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule.onNodeWithText("Release notes exceed 500 characters for: en-US (501/500)").assertIsDisplayed()
  }

  @Test
  fun testInitialInvalidReleaseNotesShowsErrorImmediately() {
    fakeClient.config = FakePlayPublishingClient.Config(listEditTracksCall = { _, _ -> listOf(Track("internal")) })
    val state = PlayPublishingWizardState(packageName = "com.example.app")
    state.releaseNotes = "invalid release notes"

    composeTestRule.mainClock.autoAdvance = false
    createWizard(state)
    composeTestRule.mainClock.advanceTimeBy(100L)

    // Still inside the 500ms debounce window: tracks have loaded, yet error is shown and Publish app is disabled immediately.
    composeTestRule.onNodeWithText("Internal Test Track").assertIsDisplayed()
    composeTestRule.onNodeWithText("Publish app").assertIsNotEnabled()
    composeTestRule
      .onNodeWithText("Invalid format. Release notes must be enclosed in language tags, e.g., <en-US>Release notes</en-US>")
      .assertIsDisplayed()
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

  private fun advancePastDebounce() {
    composeTestRule.mainClock.advanceTimeByFrame()
    composeTestRule.mainClock.advanceTimeBy(RELEASE_NOTES_DEBOUNCE_MILLIS)
    composeTestRule.mainClock.advanceTimeByFrame()
  }

  private fun createWizard(state: PlayPublishingWizardState = PlayPublishingWizardState()): TestComposeWizard {
    val wizard = TestComposeWizard {
      getOrCreateState { state }
      CreateReleasePage()
    }
    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }
    return wizard
  }
}
