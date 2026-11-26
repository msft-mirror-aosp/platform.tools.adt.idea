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

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.updateSettings.impl.PlatformUpdates
import com.intellij.openapi.updateSettings.impl.UpdateChain
import com.intellij.openapi.updateSettings.impl.UpdateCheckerService
import com.intellij.openapi.updateSettings.impl.UpdateSettings
import com.intellij.openapi.updateSettings.impl.parseUpdateData
import com.intellij.openapi.util.BuildNumber

/**
 * Internal test action that triggers an Android Studio update check returning a fake available platform update. IntelliJ has their own
 * "Show Update Dialog" test action, but it triggers the IntelliJ dialog, which we are replacing.
 */
internal class TriggerFakeUpdateCheckAction : DumbAwareAction() {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val app = ApplicationManager.getApplication()
    e.presentation.isEnabledAndVisible =
      app.isInternal && !app.isHeadlessEnvironment && UpdateCheckerService.getInstance() is AndroidStudioUpdateCheckerService
  }

  override fun actionPerformed(e: AnActionEvent) {
    val settingsCopy = UpdateSettings()
    settingsCopy.state.copyFrom(UpdateSettings.getInstance().state)
    settingsCopy.isCheckNeeded = true
    AndroidStudioUpdateCheckerService.getInstance()
      ?.updateAndShowResult(
        project = e.project,
        customSettings = settingsCopy,
        getPlatformUpdates = { settings, _ -> createFakePlatformUpdates(settings = settings) },
        saveLastCheckedInfo = false,
      )
  }

  private fun createFakePlatformUpdates(
    currentBuild: BuildNumber = ApplicationInfo.getInstance().build,
    settings: UpdateSettings = UpdateSettings.getInstance(),
  ): PlatformUpdates.Loaded {
    val productCode = currentBuild.productCode
    // Local dev builds use `.SNAPSHOT` (encoded as Int.MAX_VALUE), so replace it with `1` to form a concrete build number without
    // overflowing. Then increment the Android Studio version component at index 3 (e.g., `2621` in `AI-262.9437.185.2621.SNAPSHOT`,
    // which AndroidStudioUpdateStrategyCustomization compares first) so the fake build is newer than `currentBuild`.
    val fakeComponents =
      currentBuild.components.map { if (it == BuildNumber.SNAPSHOT_VALUE) 1 else it }.toIntArray().also { components -> components[3] += 1 }
    val fakeBuildNumber = BuildNumber(productCode, *fakeComponents)
    val channelStatus = settings.selectedChannelStatus
    val fakeUpdatesXml =
      """
      <products>
        <product name="Android Studio">
          <code>$productCode</code>
          <channel id="$productCode-fake-${channelStatus.code}" status="${channelStatus.code}">
            <build number="${fakeBuildNumber.asString()}" version="Rabbit 4 | 2026.2.4 Canary 4">
              <patch from="${currentBuild.asStringWithoutProductCode()}" size="74"/>
            </build>
          </channel>
        </product>
      </products>
      """
        .trimIndent()

    val product = checkNotNull(parseUpdateData(fakeUpdatesXml, productCode))
    val channel = product.channels.single()
    val build = channel.builds.single()
    val patches = UpdateChain(listOf(currentBuild, build.number), "74")
    return PlatformUpdates.Loaded(newBuild = build, updatedChannel = channel, patches = patches)
  }
}
