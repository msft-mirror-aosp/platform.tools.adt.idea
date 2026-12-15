/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.idea.streaming.actions

import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.emulator.actions.EmulatorShowVirtualSensorsAction
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionStubBase
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.keymap.KeymapExtension
import com.intellij.openapi.keymap.KeymapGroup
import com.intellij.openapi.keymap.KeymapGroupFactory
import com.intellij.openapi.keymap.impl.ui.ActionsTreeUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Condition

/** The name of the Settings > Keymap section. */
private const val KEYMAP_SECTION_NAME = "Running Devices"
/** The action group defining the contents of the Settings > Keymap > Running Devices section. */
private const val ACTION_GROUP = "Streaming"

private const val SHOW_EXTENDED_CONTROLS_ACTION_ID = "android.emulator.show.extended.controls"
private const val SNAPSHOTS_ACTION_ID = "android.emulator.snapshots"
private const val EXTENDED_CONTROLS_GROUP_ID = "android.emulator.extended.controls"
private const val DISPLAYS_ACTION_ID = "android.emulator.displays"
private const val CELLULAR_ACTION_ID = "android.emulator.cellular"
private const val BATTERY_ACTION_ID = "android.emulator.battery"
private const val CAMERA_ACTION_ID = "android.emulator.camera"
private const val PHONE_ACTION_ID = "android.emulator.phone"
private const val DEVICE_POSE_ACTION_ID = "android.emulator.device.pose"
private const val SENSORS_ACTION_ID = "android.emulator.sensors"
private const val FINGERPRINT_ACTION_ID = "android.emulator.fingerprint"
private const val MICROPHONE_ACTION_ID = "android.emulator.microphone"
private const val CAR_DATA_ACTION_ID = "android.emulator.car.data"
private const val SENSOR_REPLAY_ACTION_ID = "android.emulator.sensor.replay"
private const val CAR_ROTARY_ACTION_ID = "android.emulator.car.rotary"
private const val GOOGLE_ASSISTANT_ACTION_ID = "android.emulator.google.assistant"
private const val ROTARY_INPUT_ACTION_ID = "android.emulator.rotary.input"
private const val TV_REMOTE_ACTION_ID = "android.emulator.tv.remote"

/** Adds the Settings -> Keymap > Running Devices section. */
internal class StreamingKeymapExtension : KeymapExtension {

  override fun createGroup(filtered: Condition<in AnAction>, project: Project?): KeymapGroup? {
    val keymapGroup = KeymapGroupFactory.getInstance().createGroup(KEYMAP_SECTION_NAME)

    val actionManager = ActionManager.getInstance()
    val extendedControlsInStudio = StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.get()
    for (action in ActionsTreeUtil.getActions(ACTION_GROUP)) {
      val id = (action as? ActionStubBase)?.id ?: actionManager.getId(action)
      if (extendedControlsInStudio) {
        if (id == SHOW_EXTENDED_CONTROLS_ACTION_ID || id == SNAPSHOTS_ACTION_ID || id == EmulatorShowVirtualSensorsAction.ID) {
          continue
        }
      } else if (
        id == EXTENDED_CONTROLS_GROUP_ID ||
          id == DISPLAYS_ACTION_ID ||
          id == CELLULAR_ACTION_ID ||
          id == BATTERY_ACTION_ID ||
          id == CAMERA_ACTION_ID ||
          id == PHONE_ACTION_ID ||
          id == DEVICE_POSE_ACTION_ID ||
          id == SENSORS_ACTION_ID ||
          id == FINGERPRINT_ACTION_ID ||
          id == MICROPHONE_ACTION_ID ||
          id == CAR_DATA_ACTION_ID ||
          id == SENSOR_REPLAY_ACTION_ID ||
          id == CAR_ROTARY_ACTION_ID ||
          id == GOOGLE_ASSISTANT_ACTION_ID ||
          id == ROTARY_INPUT_ACTION_ID ||
          id == TV_REMOTE_ACTION_ID
      ) {
        continue
      }
      ActionsTreeUtil.addAction(keymapGroup, action, filtered)
    }

    return keymapGroup
  }
}
