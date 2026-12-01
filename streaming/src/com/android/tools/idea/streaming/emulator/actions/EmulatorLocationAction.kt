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
package com.android.tools.idea.streaming.emulator.actions

import com.android.sdklib.deviceprovisioner.DeviceType.AI_GLASSES
import com.android.sdklib.deviceprovisioner.DeviceType.TV
import com.android.sdklib.deviceprovisioner.DeviceType.XR_HEADSET
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.emulator.dialogs.AbstractExtendedControlsDialog.Companion.showDialog
import com.android.tools.idea.streaming.emulator.dialogs.LocationDialog
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent

/** Opens the location controls dialog. */
internal class EmulatorLocationAction :
  AbstractEmulatorAction(configFilter = { it.deviceType != TV && it.deviceType != AI_GLASSES && it.deviceType != XR_HEADSET }) {

  override fun update(event: AnActionEvent) {
    if (!StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.get()) {
      event.presentation.isEnabledAndVisible = false
      return
    }
    super.update(event)
  }

  override fun actionPerformed(event: AnActionEvent) {
    val emulatorController = getEmulatorController(event) ?: return
    showDialog(emulatorController, event.project, dialogCreator = ::LocationDialog)
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}
