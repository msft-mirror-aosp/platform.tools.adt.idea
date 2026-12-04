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
@file:Suppress("UnstableApiUsage")

package com.android.tools.idea.automatedupdates

import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.testing.disposable
import com.android.tools.idea.testing.flags.overrideForTest
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.IdeBundle
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.updateSettings.impl.UpdateCheckerService
import com.intellij.openapi.updateSettings.impl.UpdateOptions
import com.intellij.openapi.updateSettings.impl.UpdateSettings
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JEditorPane
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class AndroidStudioUpdateSettingsConfigurableTest {
  @get:Rule val projectRule = ProjectRule()

  private val originalUpdateOptions = UpdateOptions()
  private val originalAutomatedUpdatesState = AutomatedUpdatesSettings.State()

  @Before
  fun setUp() {
    originalUpdateOptions.copyFrom(UpdateSettings.getInstance().state)
    originalAutomatedUpdatesState.copyFrom(AutomatedUpdatesSettings.getInstance().state)
  }

  @After
  fun tearDown() {
    UpdateSettings.getInstance().state.copyFrom(originalUpdateOptions)
    AutomatedUpdatesSettings.getInstance().state.copyFrom(originalAutomatedUpdatesState)
  }

  @Test
  fun flagDisabled_keepsIntelliJUpdateSettingsConfigurable() {
    StudioFlags.AUTOMATED_UPDATES_FLOW.overrideForTest(false, projectRule.disposable)

    runBlocking { AndroidStudioUpdateSettingsInitializer().execute() }

    val provider = AndroidStudioUpdateSettingsConfigurableProvider()
    assertThat(provider.canCreateConfigurable()).isFalse()

    val updatesEps = Configurable.APPLICATION_CONFIGURABLE.extensionList.filter { it.id == UPDATES_CONFIGURABLE_ID }
    assertThat(updatesEps.map { it.instanceClass }).contains(INTELLIJ_UPDATE_SETTINGS_CONFIGURABLE_CLASS)
  }

  @Test
  fun flagEnabled_unregistersIntelliJConfigurableAndEnablesStudioProvider() {
    StudioFlags.AUTOMATED_UPDATES_FLOW.overrideForTest(true, projectRule.disposable)
    val originalEp =
      Configurable.APPLICATION_CONFIGURABLE.extensionList.first {
        it.instanceClass == INTELLIJ_UPDATE_SETTINGS_CONFIGURABLE_CLASS
      }

    try {
      runBlocking { AndroidStudioUpdateSettingsInitializer().execute() }

      val provider = AndroidStudioUpdateSettingsConfigurableProvider()
      assertThat(provider.canCreateConfigurable()).isTrue()
      assertThat(provider.createConfigurable()).isInstanceOf(AndroidStudioUpdateSettingsConfigurable::class.java)

      val updatesEps = Configurable.APPLICATION_CONFIGURABLE.extensionList.filter { it.id == UPDATES_CONFIGURABLE_ID }
      assertThat(updatesEps.map { it.instanceClass }).doesNotContain(INTELLIJ_UPDATE_SETTINGS_CONFIGURABLE_CLASS)
      assertThat(updatesEps.map { it.providerClass }).contains(AndroidStudioUpdateSettingsConfigurableProvider::class.java.name)
    } finally {
      if (
        Configurable.APPLICATION_CONFIGURABLE.extensionList.none {
          it.instanceClass == INTELLIJ_UPDATE_SETTINGS_CONFIGURABLE_CLASS
        }
      ) {
        @Suppress("DEPRECATION") Configurable.APPLICATION_CONFIGURABLE.point.registerExtension(originalEp)
      }
    }
  }

  @Test
  fun checkForUpdatesButton_invokesStudioUpdateCheckerAndUpdatesLastCheckedLabel() {
    val settings = UpdateSettings.getInstance()
    settings.state.lastTimeChecked = 0L
    var checkedSettings: UpdateSettings? = null
    val configurable =
      AndroidStudioUpdateSettingsConfigurable(
        runUpdateCheck = { _, customSettings ->
          checkedSettings = customSettings
          settings.saveLastCheckedInfo()
        }
      )

    withConfigurablePanel(configurable) { panel ->
      val neverCheckedText = IdeBundle.message("updates.settings.last.check", IdeBundle.message("updates.last.check.never"))
      val lastCheckedPane = UIUtil.findComponentsOfType(panel, JEditorPane::class.java).single { it.normalizedText() == neverCheckedText }

      val expectedButtonText = UIUtil.removeMnemonic(IdeBundle.message("updates.settings.check.now.button"))
      val checkNowButton =
        UIUtil.findComponentsOfType(panel, JButton::class.java).first { UIUtil.removeMnemonic(it.text) == expectedButtonText }

      checkNowButton.doClick()

      assertThat(checkedSettings).isNotNull()
      assertThat(checkedSettings!!.isCheckNeeded).isTrue()
      assertThat(checkedSettings!!.isPluginsCheckNeeded).isTrue()

      val updatedLastCheckedText = lastCheckedPane.normalizedText()
      assertThat(updatedLastCheckedText).doesNotContain(IdeBundle.message("updates.last.check.never"))
      assertThat(updatedLastCheckedText).isNotEqualTo(neverCheckedText)
    }
  }

  @Test
  fun enableAutomatedUpdatesCheckbox_persistsStateAndFollowsIdeCheckToggle() {
    UpdateSettings.getInstance().isCheckNeeded = true
    val automatedUpdatesSettings = AutomatedUpdatesSettings.getInstance()
    automatedUpdatesSettings.preference = AutomatedUpdatesSettings.Preference.UNSET
    val configurable = AndroidStudioUpdateSettingsConfigurable()

    withConfigurablePanel(configurable) { panel ->
      val ideCheckBox = findIdeUpdatesCheckBox(panel)
      val automatedUpdatesCheckBox = findAutomatedUpdatesCheckBox(panel)
      val normalizedComments = UIUtil.findComponentsOfType(panel, JEditorPane::class.java).map { it.normalizedText() }
      assertThat(normalizedComments).contains(AutomatedUpdatesBundle.message("updates.settings.automated.comment"))

      assertThat(automatedUpdatesCheckBox.isSelected).isFalse()
      assertThat(automatedUpdatesCheckBox.isEnabled).isTrue()

      ideCheckBox.doClick()
      assertThat(ideCheckBox.isSelected).isFalse()
      assertThat(automatedUpdatesCheckBox.isEnabled).isFalse()

      ideCheckBox.doClick()
      assertThat(ideCheckBox.isSelected).isTrue()
      assertThat(automatedUpdatesCheckBox.isEnabled).isTrue()

      automatedUpdatesCheckBox.doClick()
      assertThat(configurable.isModified).isTrue()
      configurable.apply()
      assertThat(automatedUpdatesSettings.isAutomatedUpdatesEnabled).isTrue()
      assertThat(automatedUpdatesSettings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.ENABLED)

      automatedUpdatesCheckBox.doClick()
      assertThat(configurable.isModified).isTrue()
      configurable.apply()
      assertThat(automatedUpdatesSettings.isAutomatedUpdatesEnabled).isFalse()
      assertThat(automatedUpdatesSettings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.DISABLED)
    }
  }

  @Test
  fun applyUnrelatedSettings_preservesUnsetAutomatedUpdatesPreference() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = true
    settings.isPluginsCheckNeeded = false
    val automatedUpdatesSettings = AutomatedUpdatesSettings.getInstance()
    automatedUpdatesSettings.preference = AutomatedUpdatesSettings.Preference.UNSET
    val configurable = AndroidStudioUpdateSettingsConfigurable()

    withConfigurablePanel(configurable) { panel ->
      val pluginsCheckBox =
        UIUtil.findComponentsOfType(panel, JCheckBox::class.java).first {
          UIUtil.removeMnemonic(it.text) == UIUtil.removeMnemonic(IdeBundle.message("updates.plugins.settings.checkbox"))
        }

      pluginsCheckBox.doClick()
      configurable.apply()

      assertThat(automatedUpdatesSettings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.UNSET)
      assertThat(automatedUpdatesSettings.isAutomatedUpdatesEnabled).isFalse()
    }
  }

  @Test
  fun checkForUpdatesButton_syncsAutomatedUpdatesCheckboxWhenPreferenceChanges() {
    UpdateSettings.getInstance().isCheckNeeded = true
    val automatedUpdatesSettings = AutomatedUpdatesSettings.getInstance()
    automatedUpdatesSettings.preference = AutomatedUpdatesSettings.Preference.UNSET
    var shouldConfirmEnable = false
    val configurable =
      AndroidStudioUpdateSettingsConfigurable(
        runUpdateCheck = { _, _ ->
          if (shouldConfirmEnable) {
            automatedUpdatesSettings.isAutomatedUpdatesEnabled = true
          }
        }
      )

    withConfigurablePanel(configurable) { panel ->
      val automatedUpdatesCheckBox = findAutomatedUpdatesCheckBox(panel)
      val expectedButtonText = UIUtil.removeMnemonic(IdeBundle.message("updates.settings.check.now.button"))
      val checkNowButton =
        UIUtil.findComponentsOfType(panel, JButton::class.java).first { UIUtil.removeMnemonic(it.text) == expectedButtonText }

      // When check does not modify AutomatedUpdatesSettings, keep any unapplied UI selection intact.
      automatedUpdatesCheckBox.doClick()
      assertThat(automatedUpdatesCheckBox.isSelected).isTrue()
      checkNowButton.doClick()
      assertThat(automatedUpdatesCheckBox.isSelected).isTrue()
      assertThat(automatedUpdatesSettings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.UNSET)

      // Reset to unchecked, then simulate confirming UpdateDialog with automated updates enabled.
      configurable.reset()
      assertThat(automatedUpdatesCheckBox.isSelected).isFalse()

      shouldConfirmEnable = true
      checkNowButton.doClick()

      assertThat(automatedUpdatesCheckBox.isSelected).isTrue()
      assertThat(configurable.isModified).isFalse()
      configurable.apply()
      assertThat(automatedUpdatesSettings.isAutomatedUpdatesEnabled).isTrue()
      assertThat(automatedUpdatesSettings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.ENABLED)
    }
  }

  @Test
  fun onApply_tracksIdeCheckNeededIndependentlyOfPluginCheckNeeded() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = false
    settings.isPluginsCheckNeeded = false
    var queuedCount = 0
    var cancelledCount = 0
    val fakeService =
      object : UpdateCheckerService() {
        override fun queueNextCheck() {
          queuedCount++
        }

        override fun cancelChecks() {
          cancelledCount++
        }
      }
    val configurable = AndroidStudioUpdateSettingsConfigurable(updateCheckerService = { fakeService })

    withConfigurablePanel(configurable) { panel ->
      val ideCheckBox = findIdeUpdatesCheckBox(panel)
      val pluginsCheckBox =
        UIUtil.findComponentsOfType(panel, JCheckBox::class.java).first {
          UIUtil.removeMnemonic(it.text) == UIUtil.removeMnemonic(IdeBundle.message("updates.plugins.settings.checkbox"))
        }

      // Enabling only plugin checks should not queue IDE update checks.
      pluginsCheckBox.doClick()
      configurable.apply()
      assertThat(queuedCount).isEqualTo(0)
      assertThat(cancelledCount).isEqualTo(0)

      // Enabling IDE checks while plugin checks are already enabled should queue next check.
      ideCheckBox.doClick()
      configurable.apply()
      assertThat(queuedCount).isEqualTo(1)
      assertThat(cancelledCount).isEqualTo(0)

      // Disabling IDE checks while plugin checks remain enabled should cancel checks.
      ideCheckBox.doClick()
      configurable.apply()
      assertThat(queuedCount).isEqualTo(1)
      assertThat(cancelledCount).isEqualTo(1)
    }
  }

  private fun withConfigurablePanel(
    configurable: AndroidStudioUpdateSettingsConfigurable,
    block: (JComponent) -> Unit,
  ) {
    runInEdtAndWait {
      try {
        block(configurable.createComponent())
      } finally {
        configurable.disposeUIResources()
      }
    }
  }

  private fun findAutomatedUpdatesCheckBox(panel: JComponent): JCheckBox =
    UIUtil.findComponentsOfType(panel, JCheckBox::class.java).first {
      UIUtil.removeMnemonic(it.text) == AutomatedUpdatesBundle.message("updates.settings.automated.checkbox")
    }

  private fun findIdeUpdatesCheckBox(panel: JComponent): JCheckBox {
    val checkIdeUpdatesText = UIUtil.removeMnemonic(IdeBundle.message("updates.settings.checkbox"))
    val checkIdeUpdatesForText = UIUtil.removeMnemonic(IdeBundle.message("updates.settings.checkbox.for"))
    return UIUtil.findComponentsOfType(panel, JCheckBox::class.java).first {
      val text = UIUtil.removeMnemonic(it.text)
      text == checkIdeUpdatesText || text == checkIdeUpdatesForText
    }
  }

  private fun JEditorPane.normalizedText(): String = document.getText(0, document.length).replace(Regex("\\s+"), " ").trim()
}
