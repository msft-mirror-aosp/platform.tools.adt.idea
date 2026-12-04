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
package com.android.tools.idea.automatedupdates

import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.xmlb.XmlSerializer
import org.junit.Rule
import org.junit.Test

class AutomatedUpdatesSettingsTest {
  @get:Rule val projectRule = ProjectRule()

  @Test
  fun initialSettings_defaultsToOffAndUnset() {
    val settings = AutomatedUpdatesSettings()

    assertThat(settings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.UNSET)
    assertThat(settings.isAutomatedUpdatesEnabled).isFalse()
  }

  @Test
  fun stateSerialization_roundTripsAllPreferences() {
    for (preference in AutomatedUpdatesSettings.Preference.entries) {
      val state = AutomatedUpdatesSettings.State().apply { automatedUpdatesPreference = preference }
      val serialized = XmlSerializer.serialize(state)
      val deserialized = XmlSerializer.deserialize(serialized, AutomatedUpdatesSettings.State::class.java)

      assertThat(deserialized.automatedUpdatesPreference).isEqualTo(preference)
    }
  }

  @Test
  fun updateDialog_firstOpenWhenUnset_defaultsCheckboxOnWithoutChangingSetting() {
    val settings = AutomatedUpdatesSettings()

    withUpdateDialog(settings) { dialog ->
      assertThat(dialog.state.automatedUpdatesEnabled).isTrue()
      assertThat(settings.isAutomatedUpdatesEnabled).isFalse()
      assertThat(settings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.UNSET)
    }
  }

  @Test
  fun updateDialog_confirmFirstOpenWithCheckboxOn_enablesSettingAndKeepsOnNextOpen() {
    val settings = AutomatedUpdatesSettings()

    withUpdateDialog(settings) { dialog ->
      assertThat(dialog.state.automatedUpdatesEnabled).isTrue()
      dialog.performOKAction()
    }

    assertThat(settings.isAutomatedUpdatesEnabled).isTrue()
    assertThat(settings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.ENABLED)

    withUpdateDialog(settings) { dialog -> assertThat(dialog.state.automatedUpdatesEnabled).isTrue() }
  }

  @Test
  fun updateDialog_confirmFirstOpenWithCheckboxOff_disablesSettingAndDefaultsOffNextOpen() {
    val settings = AutomatedUpdatesSettings()

    withUpdateDialog(settings) { dialog ->
      assertThat(dialog.state.automatedUpdatesEnabled).isTrue()
      dialog.state.automatedUpdatesEnabled = false
      dialog.performOKAction()
    }

    assertThat(settings.isAutomatedUpdatesEnabled).isFalse()
    assertThat(settings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.DISABLED)

    withUpdateDialog(settings) { dialog -> assertThat(dialog.state.automatedUpdatesEnabled).isFalse() }
  }

  @Test
  fun updateDialog_cancelFirstOpen_leavesSettingUnsetAndDefaultsOnNextOpen() {
    val settings = AutomatedUpdatesSettings()

    withUpdateDialog(settings) { dialog ->
      dialog.state.automatedUpdatesEnabled = false
      dialog.doCancelAction()
    }

    assertThat(settings.isAutomatedUpdatesEnabled).isFalse()
    assertThat(settings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.UNSET)

    withUpdateDialog(settings) { dialog -> assertThat(dialog.state.automatedUpdatesEnabled).isTrue() }
  }

  @Test
  fun updateDialog_confirmAfterPreviouslyDisabled_reEnablesSetting() {
    val settings = AutomatedUpdatesSettings().apply { isAutomatedUpdatesEnabled = false }

    withUpdateDialog(settings) { dialog ->
      assertThat(dialog.state.automatedUpdatesEnabled).isFalse()
      dialog.state.automatedUpdatesEnabled = true
      dialog.performOKAction()
    }

    assertThat(settings.isAutomatedUpdatesEnabled).isTrue()
    assertThat(settings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.ENABLED)
  }

  @Test
  fun updateDialog_confirmAfterPreviouslyEnabled_disablesSetting() {
    val settings = AutomatedUpdatesSettings().apply { isAutomatedUpdatesEnabled = true }

    withUpdateDialog(settings) { dialog ->
      assertThat(dialog.state.automatedUpdatesEnabled).isTrue()
      dialog.state.automatedUpdatesEnabled = false
      dialog.performOKAction()
    }

    assertThat(settings.isAutomatedUpdatesEnabled).isFalse()
    assertThat(settings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.DISABLED)
  }

  @Test
  fun updateDialog_cancelAfterConfigured_doesNotModifySetting() {
    val enabledSettings = AutomatedUpdatesSettings().apply { isAutomatedUpdatesEnabled = true }
    withUpdateDialog(enabledSettings) { dialog ->
      dialog.state.automatedUpdatesEnabled = false
      dialog.doCancelAction()
    }
    assertThat(enabledSettings.isAutomatedUpdatesEnabled).isTrue()
    assertThat(enabledSettings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.ENABLED)

    val disabledSettings = AutomatedUpdatesSettings().apply { isAutomatedUpdatesEnabled = false }
    withUpdateDialog(disabledSettings) { dialog ->
      dialog.state.automatedUpdatesEnabled = true
      dialog.doCancelAction()
    }
    assertThat(disabledSettings.isAutomatedUpdatesEnabled).isFalse()
    assertThat(disabledSettings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.DISABLED)
  }

  @Test
  fun updateDialog_confirmPersistsPreferenceForAllActionOptions() {
    for (action in UpdateActionOption.entries) {
      val settings = AutomatedUpdatesSettings()
      withUpdateDialog(settings) { dialog ->
        dialog.state.selectedAction = action
        dialog.performOKAction()
      }
      assertThat(settings.isAutomatedUpdatesEnabled).isTrue()
      assertThat(settings.preference).isEqualTo(AutomatedUpdatesSettings.Preference.ENABLED)
    }
  }

  private fun withUpdateDialog(settings: AutomatedUpdatesSettings, block: (UpdateDialog) -> Unit) {
    runInEdtAndWait {
      val dialog = UpdateDialog(project = projectRule.project, automatedUpdatesSettings = settings)
      try {
        block(dialog)
      } finally {
        if (!dialog.isDisposed) {
          Disposer.dispose(dialog.disposable)
        }
      }
    }
  }
}
