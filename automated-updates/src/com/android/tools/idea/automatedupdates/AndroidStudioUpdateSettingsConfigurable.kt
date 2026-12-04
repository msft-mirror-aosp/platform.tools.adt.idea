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
import com.intellij.icons.AllIcons
import com.intellij.ide.ApplicationInitializedListener
import com.intellij.ide.DataManager
import com.intellij.ide.IdeBundle
import com.intellij.ide.nls.NlsMessages
import com.intellij.ide.plugins.PluginManagementPolicy
import com.intellij.ide.whatsNew.WhatsNewUtil
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.components.service
import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.options.ConfigurableProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.updateSettings.UpdateStrategyCustomization
import com.intellij.openapi.updateSettings.impl.ChannelStatus
import com.intellij.openapi.updateSettings.impl.ExternalUpdateManager
import com.intellij.openapi.updateSettings.impl.PluginAutoUpdateListener
import com.intellij.openapi.updateSettings.impl.PluginAutoUpdateService
import com.intellij.openapi.updateSettings.impl.UpdateCheckerService
import com.intellij.openapi.updateSettings.impl.UpdateSettings
import com.intellij.openapi.updateSettings.impl.UpdateSettingsUIProvider
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import com.intellij.util.text.DateFormatUtil
import javax.swing.JComponent
import javax.swing.JEditorPane

internal const val UPDATES_CONFIGURABLE_ID = "preferences.updates"
internal const val INTELLIJ_UPDATE_SETTINGS_CONFIGURABLE_CLASS = "com.intellij.openapi.updateSettings.impl.UpdateSettingsConfigurable"

/**
 * Unregisters IntelliJ's [com.intellij.openapi.updateSettings.impl.UpdateSettingsConfigurable] on startup when
 * [StudioFlags.AUTOMATED_UPDATES_FLOW] is enabled so that [AndroidStudioUpdateSettingsConfigurable] owns `preferences.updates`.
 */
class AndroidStudioUpdateSettingsInitializer : ApplicationInitializedListener {
  override suspend fun execute() {
    if (!StudioFlags.AUTOMATED_UPDATES_FLOW.get()) return

    val app = ApplicationManager.getApplication()
    Configurable.APPLICATION_CONFIGURABLE.point.unregisterExtensions(
      { _, adapter ->
        val ep = adapter.createInstance<ConfigurableEP<Configurable>>(app)
        ep?.instanceClass != INTELLIJ_UPDATE_SETTINGS_CONFIGURABLE_CLASS
      },
      true,
    )
  }
}

/**
 * Provides [AndroidStudioUpdateSettingsConfigurable] for `preferences.updates` when [StudioFlags.AUTOMATED_UPDATES_FLOW] is enabled. This
 * means it doesn't update if the flag is changed after startup, but that's fine.
 */
class AndroidStudioUpdateSettingsConfigurableProvider : ConfigurableProvider() {
  override fun canCreateConfigurable(): Boolean = StudioFlags.AUTOMATED_UPDATES_FLOW.get()

  override fun createConfigurable(): Configurable = AndroidStudioUpdateSettingsConfigurable()
}

/**
 * Android Studio replacement for Settings > Appearance & Behavior > System Settings > Updates (`preferences.updates`), delegating manual
 * update checks to [AndroidStudioUpdateCheckerService] and omitting the JetBrains Toolbox promotion. Largely copied from
 * UpdateSettingsConfigurable, but with our automated updates checkbox inserted.
 */
class AndroidStudioUpdateSettingsConfigurable
internal constructor(
  private val runUpdateCheck: (Project?, UpdateSettings) -> Unit = { project, settings ->
    AndroidStudioUpdateCheckerService.getInstance()?.updateAndShowResult(project, settings)
  },
  private val updateCheckerService: () -> UpdateCheckerService? = { UpdateCheckerService.getInstance() },
) : BoundSearchableConfigurable(IdeBundle.message("updates.settings.title"), UPDATES_CONFIGURABLE_ID) {

  constructor() : this(updateCheckerService = { UpdateCheckerService.getInstance() })

  override fun createPanel(): DialogPanel {
    val settings = UpdateSettings.getInstance()
    val automatedUpdatesSettings = AutomatedUpdatesSettings.getInstance()
    val manager = ExternalUpdateManager.ACTUAL
    val channelSelectionLockedMessage = UpdateStrategyCustomization.getInstance().getChannelSelectionLockedMessage()
    val appInfo = ApplicationInfo.getInstance()
    val channelModel = CollectionComboBoxModel(settings.activeChannels)
    lateinit var lastCheckedLabel: JEditorPane

    fun updateLastCheckedLabel(time: Long) {
      if (time > 0) {
        lastCheckedLabel.text = IdeBundle.message("updates.settings.last.check", DateFormatUtil.formatPrettyDateTime(time))
        lastCheckedLabel.toolTipText = "${DateFormatUtil.formatDate(time)} ${DateFormatUtil.formatTimeWithSeconds(time)}"
      } else {
        lastCheckedLabel.text = IdeBundle.message("updates.settings.last.check", IdeBundle.message("updates.last.check.never"))
        lastCheckedLabel.toolTipText = null
      }
    }

    return panel {
      row(
          "${IdeBundle.message("updates.settings.current.version")} ${ApplicationNamesInfo.getInstance().fullProductName} ${appInfo.fullVersion}"
        ) {
          comment("${appInfo.build.asString()} ${NlsMessages.formatDateLong(appInfo.buildDate.time)}")
        }
        .bottomGap(BottomGap.SMALL)

      var checkIdeUpdatesCheckBox: Cell<JBCheckBox>? = null
      row {
        when {
          manager != null -> {
            comment(IdeBundle.message("updates.settings.external", manager.toolName))
          }
          channelSelectionLockedMessage != null -> {
            checkIdeUpdatesCheckBox = checkBox(IdeBundle.message("updates.settings.checkbox")).bindSelected(settings.state::isCheckNeeded)
            comment(channelSelectionLockedMessage)
          }
          else -> {
            val checkBox =
              checkBox(IdeBundle.message("updates.settings.checkbox.for")).bindSelected(settings.state::isCheckNeeded).gap(RightGap.SMALL)
            checkIdeUpdatesCheckBox = checkBox
            comboBox(channelModel)
              .bindItem(
                getter = { settings.selectedActiveChannel },
                setter = { settings.selectedChannelStatus = it ?: ChannelStatus.RELEASE },
              )
              .enabledIf(checkBox.selected)
          }
        }
      }
      var automatedUpdatesCheckBox: Cell<JBCheckBox>? = null
      checkIdeUpdatesCheckBox?.let { ideUpdatesCheckBox ->
        indent {
          row {
            automatedUpdatesCheckBox =
              checkBox(AutomatedUpdatesBundle.message("updates.settings.automated.checkbox"))
                .bindSelected(
                  getter = { automatedUpdatesSettings.isAutomatedUpdatesEnabled },
                  setter = { enabled ->
                    // Only set the value when it changes, to avoid turning UNSET into DISABLED when unrelated settings are applied
                    if (enabled != automatedUpdatesSettings.isAutomatedUpdatesEnabled) {
                      automatedUpdatesSettings.isAutomatedUpdatesEnabled = enabled
                    }
                  },
                )
                .comment(AutomatedUpdatesBundle.message("updates.settings.automated.comment"))
                .enabledIf(ideUpdatesCheckBox.selected)
          }
        }
      }

      row { checkBox(IdeBundle.message("updates.plugins.settings.checkbox")).bindSelected(settings.state::isPluginsCheckNeeded) }
      indent {
        row {
          checkBox(IdeBundle.message("updates.plugins.autoupdate.settings.checkbox"))
            .bindSelected(settings.state::isPluginsAutoUpdateEnabled)
            .comment(IdeBundle.message("updates.plugins.autoupdate.settings.comment"))
            .onApply { service<PluginAutoUpdateService>().onSettingsChanged() }
            .also {
              if (!PluginManagementPolicy.getInstance().isPluginAutoUpdateAllowed()) {
                if (settings.isPluginsAutoUpdateEnabled) {
                  settings.isPluginsAutoUpdateEnabled = false
                  service<PluginAutoUpdateService>().onSettingsChanged()
                }
                enabled(false)
                icon(AllIcons.General.Warning).applyToComponent {
                  toolTipText = IdeBundle.message("updates.plugins.autoupdate.settings.prohibited.by.policy.comment")
                  isEnabled = true
                }
              } else {
                val connect = ApplicationManager.getApplication().messageBus.connect(disposable!!)
                val component = it.component
                connect.subscribe(
                  PluginAutoUpdateListener.TOPIC,
                  object : PluginAutoUpdateListener {
                    override fun settingsChanged() {
                      component.isSelected = settings.isPluginsAutoUpdateEnabled
                    }
                  },
                )
              }
            }
        }
      }

      row {
          button(IdeBundle.message("updates.settings.check.now.button")) {
            val project = CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(lastCheckedLabel))
            val settingsCopy = UpdateSettings()
            settingsCopy.state.copyFrom(settings.state)
            settingsCopy.isCheckNeeded = true
            settingsCopy.isPluginsCheckNeeded = true
            if (channelSelectionLockedMessage == null) {
              settingsCopy.selectedChannelStatus = channelModel.selected ?: ChannelStatus.RELEASE
            }
            val previousPreference = automatedUpdatesSettings.preference
            runUpdateCheck(project, settingsCopy)
            updateLastCheckedLabel(settings.lastTimeChecked)
            if (automatedUpdatesSettings.preference != previousPreference) {
              automatedUpdatesCheckBox?.component?.isSelected = automatedUpdatesSettings.isAutomatedUpdatesEnabled
            }
          }

          lastCheckedLabel = comment("").component
          updateLastCheckedLabel(settings.lastTimeChecked)
        }
        .topGap(TopGap.SMALL)
        .bottomGap(BottomGap.SMALL)

      if (WhatsNewUtil.isWhatsNewEnabled()) {
        row { checkBox(IdeBundle.message("updates.settings.show.editor")).bindSelected(settings.state::isShowWhatsNewEditor) }
      }

      if (settings.ignoredBuildNumbers.isNotEmpty()) {
        row {
          lateinit var ignoredBuildsLink: JComponent
          ignoredBuildsLink =
            link(IdeBundle.message("updates.settings.ignored")) {
                val text = settings.ignoredBuildNumbers.joinToString("\n")
                val project = CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(ignoredBuildsLink))
                val result =
                  Messages.showMultilineInputDialog(project, null, IdeBundle.message("updates.settings.ignored.title"), text, null, null)
                if (result != null) {
                  settings.ignoredBuildNumbers.clear()
                  settings.ignoredBuildNumbers.addAll(result.lineSequence().map(String::trim).filter(String::isNotEmpty))
                }
              }
              .component
        }
      }

      UpdateSettingsUIProvider.EP_NAME.forEachExtensionSafe { it.init(this) }

      // TODO(b/579027849): check plugins
      var wasEnabled = settings.isCheckNeeded

      onApply {
        val isEnabled = settings.isCheckNeeded
        if (isEnabled != wasEnabled) {
          updateCheckerService()?.apply { if (isEnabled) queueNextCheck() else cancelChecks() }
          wasEnabled = isEnabled
        }
      }
    }
  }
}
