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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.android.flags.junit.FlagRule
import com.android.testutils.waitForCondition
import com.android.tools.adtui.compose.LocalProject
import com.android.tools.adtui.compose.TestComposeWizard
import com.android.tools.adtui.compose.utils.StudioComposeTestRule
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.gservices.DevServicesDeprecationData
import com.android.tools.idea.gservices.DevServicesDeprecationDataProvider
import com.android.tools.idea.gservices.DevServicesDeprecationStatus
import com.android.tools.idea.publishing.play.wizard.clickExternalLinkAndAssertBrowsedUrl
import com.android.tools.idea.testing.flags.overrideForTest
import com.google.common.truth.Truth.assertThat
import com.google.gct.login2.GoogleLoginService
import com.google.gct.login2.LoginFeatureRule
import com.google.gct.login2.LoginUsersRule
import com.google.gct.login2.fstLoginFeature
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.replaceService
import com.intellij.util.application
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@RunsInEdt
class AccountChooserPageTest {
  private val edtRule = EdtRule()
  private val projectRule = ProjectRule()
  private val flagsRule = FlagRule(StudioFlags.ENABLE_FSTS, true)
  private val disposableRule = DisposableRule()
  private val composeTestRule = StudioComposeTestRule.createStudioComposeTestRule()
  private val loginFeatureRule = LoginFeatureRule()
  private val loginUsersRule = LoginUsersRule()

  @get:Rule
  val ruleChain: RuleChain =
    RuleChain.outerRule(edtRule)
      .around(projectRule)
      .around(flagsRule)
      .around(disposableRule)
      .around(loginFeatureRule)
      .around(loginUsersRule)
      .around(composeTestRule)

  @Test
  fun testLoggedOutPageContent() {
    val wizard = TestComposeWizard { AccountChooserPage() }

    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    composeTestRule.onNodeWithText("Publish your Android app for testing").assertIsDisplayed()
    composeTestRule.onNodeWithText("Publish your application directly to Google Play Store from Android Studio.").assertIsDisplayed()
    composeTestRule.onNodeWithText("In the following steps, you will be guided to:").assertIsDisplayed()
    composeTestRule.onNodeWithText("Sign in and link your Google Play account to Android Studio, if necessary").assertIsDisplayed()
    composeTestRule.onNodeWithText("Upload your Android App Bundle (.aab)").assertIsDisplayed()
    composeTestRule.onNodeWithText("Configure your release").assertIsDisplayed()

    val registrationNode =
      composeTestRule.onNodeWithText(
        "You must have a Google Play developer account to publish apps. If you don't have one yet, you can start the registration at Google Play Console",
        substring = true,
      )
    registrationNode.assertIsDisplayed()

    registrationNode.clickExternalLinkAndAssertBrowsedUrl("Google Play Console", "https://play.google.com/console/signup")

    composeTestRule
      .onNodeWithText("Signing in to Android Studio is required. You will be redirected to the web to sign in as the next step.")
      .assertIsDisplayed()
  }

  @Test
  fun testLoggedOutPageContentRequiresAuthorization() {
    StudioFlags.ENABLE_FSTS.overrideForTest(false, disposableRule.disposable)
    loginUsersRule.setActiveUser("user@google.com", features = listOf(loginFeatureRule.ENFORCED))
    StudioFlags.ENABLE_FSTS.overrideForTest(true, disposableRule.disposable)

    val wizard = TestComposeWizard { AccountChooserPage() }

    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    composeTestRule
      .onNodeWithText(
        "Using this wizard requires new authorization for Android Studio. You will be redirected to the web to sign in as the next step.",
        substring = true,
      )
      .assertIsDisplayed()
  }

  @Test
  fun testNextActionWhenLoggedIn() {
    loginUsersRule.setActiveUser("user@google.com")

    val wizard = TestComposeWizard { AccountChooserPage() }

    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    wizard.performAction(wizard.nextAction)
    assertThat(wizard.pageStackSize()).isEqualTo(2)
  }

  @Test
  fun testNextActionWhenLoggedOut() {
    val wizard = TestComposeWizard { AccountChooserPage() }

    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    wizard.performAction(wizard.nextAction)
    waitForCondition(1.seconds) { fstLoginFeature.isLoggedIn() }
    assertThat(wizard.pageStackSize()).isEqualTo(2)
  }

  @Test
  fun testLoggedInShowsAccountDropdown() {
    loginUsersRule.setActiveUser("user1@google.com")
    loginUsersRule.setActiveUser("user2@google.com")

    val wizard = TestComposeWizard { AccountChooserPage() }

    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    // Dropdown and active user are displayed
    composeTestRule.onNodeWithText("Google account:").assertIsDisplayed()
    composeTestRule.onNodeWithText("user2@google.com").assertIsDisplayed()

    // Open dropdown
    composeTestRule.onNodeWithText("user2@google.com").performClick()

    // Other logged in users and new account option are visible in dropdown menu
    composeTestRule.onNodeWithText("user1@google.com").assertIsDisplayed()
    composeTestRule.onNodeWithText("Sign in with a new account").assertIsDisplayed()
  }

  @Test
  fun testScrollableAccountDropdown() {
    for (i in 1..15) {
      loginUsersRule.setActiveUser("user$i@google.com")
    }
    loginUsersRule.setActiveUser("user1@google.com")

    val wizard = TestComposeWizard { AccountChooserPage() }

    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    composeTestRule.onNodeWithText("user1@google.com").assertIsDisplayed()
    composeTestRule.onNodeWithText("user1@google.com").performClick()

    val scrollablePopup = composeTestRule.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("Jewel.ComboBox.Popup")))
    scrollablePopup.assertIsDisplayed()
    assertThat(scrollablePopup.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].maxValue()).isGreaterThan(0f)
    composeTestRule.onNodeWithText("Sign in with a new account").assertIsNotDisplayed()

    scrollablePopup.performScrollToNode(hasText("Sign in with a new account"))
    composeTestRule.onNodeWithText("Sign in with a new account").assertIsDisplayed().performClick()

    composeTestRule.onNodeWithText("Sign in with a new account").assertIsDisplayed()
  }

  @Test
  fun testSwitchAccountUpdatesActiveUser() {
    loginUsersRule.setActiveUser("user1@google.com")
    loginUsersRule.setActiveUser("user2@google.com")

    val wizard = TestComposeWizard { AccountChooserPage() }

    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    // Open dropdown and switch to user1@google.com
    composeTestRule.onNodeWithText("user2@google.com").performClick()
    composeTestRule.onNodeWithText("user1@google.com").performClick()

    // Clicking next should set active user to user1@google.com and proceed
    wizard.performAction(wizard.nextAction)
    assertThat(GoogleLoginService.instance.getEmail()).isEqualTo("user1@google.com")
    assertThat(wizard.pageStackSize()).isEqualTo(2)
  }

  @Test
  fun testSelectSignInWithNewAccount() {
    loginUsersRule.setActiveUser("user@google.com")

    val wizard = TestComposeWizard { AccountChooserPage() }

    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    // Open dropdown and select "Sign in with a new account"
    composeTestRule.onNodeWithText("user@google.com").performClick()
    composeTestRule.onNodeWithText("Sign in with a new account").performClick()

    // Banner message should be displayed since we opted to sign in with a new account
    composeTestRule
      .onNodeWithText("Signing in to Android Studio is required. You will be redirected to the web to sign in as the next step.")
      .assertIsDisplayed()

    // Trigger next action which should open sign in flow (simulated by logInBlocking)
    loginUsersRule.setNextLoginUser("new_user@google.com")
    wizard.performAction(wizard.nextAction)
    waitForCondition(1.seconds) { GoogleLoginService.instance.getEmail() == "new_user@google.com" }
    assertThat(wizard.pageStackSize()).isEqualTo(2)
  }

  @Test
  fun testBannerVisibility() {
    // 1. User without FST login feature -> banner shown
    StudioFlags.ENABLE_FSTS.overrideForTest(false, disposableRule.disposable)
    loginUsersRule.setActiveUser("user@google.com", features = listOf(loginFeatureRule.ENFORCED))
    StudioFlags.ENABLE_FSTS.overrideForTest(true, disposableRule.disposable)

    var wizard = TestComposeWizard { AccountChooserPage() }
    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    composeTestRule
      .onNodeWithText(
        "Using this wizard requires new authorization for Android Studio. You will be redirected to the web to sign in as the next step."
      )
      .assertIsDisplayed()

    // 2. User with FST login feature -> banner hidden
    loginUsersRule.setActiveUser("user_with_fst@google.com", features = listOf(loginFeatureRule.ENFORCED, loginFeatureRule.FST))

    wizard = TestComposeWizard { AccountChooserPage() }
    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    composeTestRule
      .onNodeWithText(
        "Using this wizard requires new authorization for Android Studio. You will be redirected to the web to sign in as the next step."
      )
      .assertDoesNotExist()

    // 3. Selection of "Sign in with a new account" -> banner shown
    composeTestRule.onNodeWithText("user_with_fst@google.com").performClick()
    composeTestRule.onNodeWithText("Sign in with a new account").performClick()

    composeTestRule
      .onNodeWithText("Signing in to Android Studio is required. You will be redirected to the web to sign in as the next step.")
      .assertIsDisplayed()
  }

  @Test
  fun testDeprecationWarningBannerAndDropdownVisible() {
    replaceDeprecationService(DevServicesDeprecationStatus.DEPRECATED)
    loginUsersRule.setActiveUser("user@google.com")

    val wizard = TestComposeWizard { AccountChooserPage() }
    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    composeTestRule.onNodeWithText("Play Publishing service is DEPRECATED.").assertIsDisplayed()
    composeTestRule.onNodeWithText("Deprecation Header").assertDoesNotExist()

    composeTestRule.onNodeWithText("Update Android Studio").assertIsDisplayed()
    composeTestRule.onNodeWithText("More info").assertIsDisplayed()

    // Google account dropdown should be visible
    composeTestRule.onNodeWithText("Google account:").assertIsDisplayed()
    composeTestRule.onNodeWithText("user@google.com").assertIsDisplayed()

    // Next action should be enabled
    assertThat(wizard.nextAction.enabled).isTrue()
  }

  @Test
  fun testDeprecationWarningBannerCanBeDismissed() {
    replaceDeprecationService(DevServicesDeprecationStatus.DEPRECATED)
    loginUsersRule.setActiveUser("user@google.com")

    val wizard = TestComposeWizard { AccountChooserPage() }
    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    // Banner is visible initially
    composeTestRule.onNodeWithText("Play Publishing service is DEPRECATED.").assertIsDisplayed()

    // Dismiss the banner
    composeTestRule.onNodeWithContentDescription("Dismiss").performClick()

    // Banner should be hidden
    composeTestRule.onNodeWithText("Play Publishing service is DEPRECATED.").assertDoesNotExist()
  }

  @Test
  fun testDeprecationUnsupportedErrorBannerAndDropdownHidden() {
    replaceDeprecationService(DevServicesDeprecationStatus.UNSUPPORTED)
    loginUsersRule.setActiveUser("user@google.com")

    val wizard = TestComposeWizard { AccountChooserPage() }
    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    composeTestRule.onNodeWithText("Play Publishing service is UNSUPPORTED.").assertIsDisplayed()
    composeTestRule.onNodeWithText("Unsupported Header").assertDoesNotExist()

    composeTestRule.onNodeWithText("Update Android Studio").assertIsDisplayed()
    composeTestRule.onNodeWithText("More info").assertIsDisplayed()

    // Google account dropdown should NOT be visible
    composeTestRule.onNodeWithText("Google account:").assertDoesNotExist()
    composeTestRule.onNodeWithText("user@google.com").assertDoesNotExist()

    // Next action should be disabled
    assertThat(wizard.nextAction.enabled).isFalse()
  }

  @Test
  fun testDeprecationWarningBannerAndInfoBannerBothVisible() {
    replaceDeprecationService(DevServicesDeprecationStatus.DEPRECATED)

    val wizard = TestComposeWizard { AccountChooserPage() }
    composeTestRule.setContent { CompositionLocalProvider(LocalProject provides projectRule.project) { wizard.Content() } }

    // Warning banner shown because service is DEPRECATED
    composeTestRule.onNodeWithText("Play Publishing service is DEPRECATED.").assertIsDisplayed()

    // Info banner shown because user is logged out
    composeTestRule
      .onNodeWithText("Signing in to Android Studio is required. You will be redirected to the web to sign in as the next step.")
      .assertIsDisplayed()
  }

  private fun replaceDeprecationService(status: DevServicesDeprecationStatus) {
    val mockDeprecationProvider = mock<DevServicesDeprecationDataProvider>()
    val deprecationData =
      DevServicesDeprecationData(
        header = "Deprecation Header",
        description = "Play Publishing service is $status.",
        moreInfoUrl = "https://google.com",
        showUpdateAction = true,
        status = status,
      )
    whenever(mockDeprecationProvider.getCurrentDeprecationData("play/publishing", "Google Play Publishing")).thenReturn(deprecationData)
    application.replaceService(DevServicesDeprecationDataProvider::class.java, mockDeprecationProvider, disposableRule.disposable)
  }
}
