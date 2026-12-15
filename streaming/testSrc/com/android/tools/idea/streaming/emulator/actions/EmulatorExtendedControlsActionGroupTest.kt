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

import com.android.sdklib.AndroidVersion
import com.android.tools.adtui.actions.executeAction
import com.android.tools.adtui.actions.updateAndGetActionPresentation
import com.android.tools.adtui.swing.HeadlessDialogRule
import com.android.tools.adtui.swing.findModelessDialog
import com.android.tools.adtui.swing.modelessDialogs
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.StagingIcons
import com.android.tools.idea.streaming.core.ClipboardSynchronizationDisablementRule
import com.android.tools.idea.streaming.emulator.EmulatorViewRule
import com.android.tools.idea.streaming.emulator.FakeEmulator
import com.android.tools.idea.streaming.testutil.newEmulatorView
import com.android.tools.idea.testing.flags.overrideForTest
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import icons.StudioIcons
import org.junit.Rule
import org.junit.Test

/** Tests for [EmulatorExtendedControlsActionGroup]. */
@RunsInEdt
class EmulatorExtendedControlsActionGroupTest {
  private val emulatorViewRule = EmulatorViewRule()

  @get:Rule
  val ruleChain =
    RuleChain(
      emulatorViewRule,
      ClipboardSynchronizationDisablementRule(),
      EdtRule(),
      HeadlessDialogRule(),
    )

  @Test
  fun testFlagEnabledAndDisabledVisibility() {
    val view = emulatorViewRule.newEmulatorView()
    val actionId = "android.emulator.extended.controls"
    val locationActionId = "android.emulator.location"
    val displaysActionId = "android.emulator.displays"
    val cellularActionId = "android.emulator.cellular"
    val batteryActionId = "android.emulator.battery"
    val cameraActionId = "android.emulator.camera"
    val phoneActionId = "android.emulator.phone"
    val devicePoseActionId = "android.emulator.device.pose"
    val sensorsActionId = "android.emulator.sensors"
    val fingerprintActionId = "android.emulator.fingerprint"
    val microphoneActionId = "android.emulator.microphone"
    val carDataActionId = "android.emulator.car.data"
    val sensorReplayActionId = "android.emulator.sensor.replay"
    val carRotaryActionId = "android.emulator.car.rotary"
    val googleAssistantActionId = "android.emulator.google.assistant"
    val keyboardActionId = "android.emulator.keyboard"
    val rotaryInputActionId = "android.emulator.rotary.input"
    val tvRemoteActionId = "android.emulator.tv.remote"

    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(false, emulatorViewRule.disposable)
    val presentationDisabled = updateAndGetActionPresentation(actionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(presentationDisabled.isVisible).isFalse()
    assertThat(presentationDisabled.isEnabled).isFalse()

    val locationDisabled = updateAndGetActionPresentation(locationActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(locationDisabled.isVisible).isFalse()
    assertThat(locationDisabled.isEnabled).isFalse()

    val displaysDisabled = updateAndGetActionPresentation(displaysActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(displaysDisabled.isVisible).isFalse()
    assertThat(displaysDisabled.isEnabled).isFalse()

    val cellularDisabled = updateAndGetActionPresentation(cellularActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(cellularDisabled.isVisible).isFalse()
    assertThat(cellularDisabled.isEnabled).isFalse()

    val batteryDisabled = updateAndGetActionPresentation(batteryActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(batteryDisabled.isVisible).isFalse()
    assertThat(batteryDisabled.isEnabled).isFalse()

    val cameraDisabled = updateAndGetActionPresentation(cameraActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(cameraDisabled.isVisible).isFalse()
    assertThat(cameraDisabled.isEnabled).isFalse()

    val phoneDisabled = updateAndGetActionPresentation(phoneActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(phoneDisabled.isVisible).isFalse()
    assertThat(phoneDisabled.isEnabled).isFalse()

    val devicePoseDisabled = updateAndGetActionPresentation(devicePoseActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(devicePoseDisabled.isVisible).isFalse()
    assertThat(devicePoseDisabled.isEnabled).isFalse()

    val sensorsDisabled = updateAndGetActionPresentation(sensorsActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(sensorsDisabled.isVisible).isFalse()
    assertThat(sensorsDisabled.isEnabled).isFalse()

    val fingerprintDisabled = updateAndGetActionPresentation(fingerprintActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(fingerprintDisabled.isVisible).isFalse()
    assertThat(fingerprintDisabled.isEnabled).isFalse()

    val microphoneDisabled = updateAndGetActionPresentation(microphoneActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(microphoneDisabled.isVisible).isFalse()
    assertThat(microphoneDisabled.isEnabled).isFalse()

    val carDataDisabled = updateAndGetActionPresentation(carDataActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(carDataDisabled.isVisible).isFalse()
    assertThat(carDataDisabled.isEnabled).isFalse()

    val sensorReplayDisabled = updateAndGetActionPresentation(sensorReplayActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(sensorReplayDisabled.isVisible).isFalse()
    assertThat(sensorReplayDisabled.isEnabled).isFalse()

    val carRotaryDisabled = updateAndGetActionPresentation(carRotaryActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(carRotaryDisabled.isVisible).isFalse()
    assertThat(carRotaryDisabled.isEnabled).isFalse()

    val googleAssistantDisabled =
      updateAndGetActionPresentation(googleAssistantActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(googleAssistantDisabled.isVisible).isFalse()
    assertThat(googleAssistantDisabled.isEnabled).isFalse()

    val keyboardDisabled = updateAndGetActionPresentation(keyboardActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(keyboardDisabled.isVisible).isFalse()
    assertThat(keyboardDisabled.isEnabled).isFalse()

    val rotaryInputDisabled = updateAndGetActionPresentation(rotaryInputActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(rotaryInputDisabled.isVisible).isFalse()
    assertThat(rotaryInputDisabled.isEnabled).isFalse()

    val tvRemoteDisabled = updateAndGetActionPresentation(tvRemoteActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(tvRemoteDisabled.isVisible).isFalse()
    assertThat(tvRemoteDisabled.isEnabled).isFalse()

    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(true, emulatorViewRule.disposable)
    val presentationEnabled = updateAndGetActionPresentation(actionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(presentationEnabled.isVisible).isTrue()
    assertThat(presentationEnabled.isEnabled).isTrue()

    val locationEnabled = updateAndGetActionPresentation(locationActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(locationEnabled.isVisible).isTrue()
    assertThat(locationEnabled.isEnabled).isTrue()

    val displaysEnabled = updateAndGetActionPresentation(displaysActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(displaysEnabled.isVisible).isTrue()
    assertThat(displaysEnabled.isEnabled).isTrue()

    val cellularEnabled = updateAndGetActionPresentation(cellularActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(cellularEnabled.isVisible).isTrue()
    assertThat(cellularEnabled.isEnabled).isTrue()

    val batteryEnabled = updateAndGetActionPresentation(batteryActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(batteryEnabled.isVisible).isTrue()
    assertThat(batteryEnabled.isEnabled).isTrue()

    val cameraEnabled = updateAndGetActionPresentation(cameraActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(cameraEnabled.isVisible).isTrue()
    assertThat(cameraEnabled.isEnabled).isTrue()

    val phoneEnabled = updateAndGetActionPresentation(phoneActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(phoneEnabled.isVisible).isTrue()
    assertThat(phoneEnabled.isEnabled).isTrue()

    val devicePoseEnabled = updateAndGetActionPresentation(devicePoseActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(devicePoseEnabled.isVisible).isTrue()
    assertThat(devicePoseEnabled.isEnabled).isTrue()

    val sensorsEnabled = updateAndGetActionPresentation(sensorsActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(sensorsEnabled.isVisible).isTrue()
    assertThat(sensorsEnabled.isEnabled).isTrue()

    val fingerprintEnabled = updateAndGetActionPresentation(fingerprintActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(fingerprintEnabled.isVisible).isTrue()
    assertThat(fingerprintEnabled.isEnabled).isTrue()

    val microphoneEnabled = updateAndGetActionPresentation(microphoneActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(microphoneEnabled.isVisible).isTrue()
    assertThat(microphoneEnabled.isEnabled).isTrue()

    val carDataPhone = updateAndGetActionPresentation(carDataActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(carDataPhone.isVisible).isFalse()
    assertThat(carDataPhone.isEnabled).isFalse()

    val sensorReplayPhone = updateAndGetActionPresentation(sensorReplayActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(sensorReplayPhone.isVisible).isFalse()
    assertThat(sensorReplayPhone.isEnabled).isFalse()

    val carRotaryPhone = updateAndGetActionPresentation(carRotaryActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(carRotaryPhone.isVisible).isFalse()
    assertThat(carRotaryPhone.isEnabled).isFalse()

    val googleAssistantPhone = updateAndGetActionPresentation(googleAssistantActionId, view, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(googleAssistantPhone.isVisible).isFalse()
    assertThat(googleAssistantPhone.isEnabled).isFalse()

    val automotiveView = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createAutomotiveAvd(path) })
    val cellularAutomotive =
      updateAndGetActionPresentation(cellularActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(cellularAutomotive.isVisible).isFalse()
    assertThat(cellularAutomotive.isEnabled).isFalse()

    val phoneAutomotive = updateAndGetActionPresentation(phoneActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(phoneAutomotive.isVisible).isFalse()
    assertThat(phoneAutomotive.isEnabled).isFalse()

    val fingerprintAutomotive =
      updateAndGetActionPresentation(fingerprintActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(fingerprintAutomotive.isVisible).isFalse()
    assertThat(fingerprintAutomotive.isEnabled).isFalse()

    val batteryAutomotive = updateAndGetActionPresentation(batteryActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(batteryAutomotive.isVisible).isFalse()
    assertThat(batteryAutomotive.isEnabled).isFalse()

    val cameraAutomotive = updateAndGetActionPresentation(cameraActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(cameraAutomotive.isVisible).isFalse()
    assertThat(cameraAutomotive.isEnabled).isFalse()

    val devicePoseAutomotive =
      updateAndGetActionPresentation(devicePoseActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(devicePoseAutomotive.isVisible).isFalse()
    assertThat(devicePoseAutomotive.isEnabled).isFalse()

    val sensorsAutomotive = updateAndGetActionPresentation(sensorsActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(sensorsAutomotive.isVisible).isTrue()
    assertThat(sensorsAutomotive.isEnabled).isTrue()

    val carDataAutomotive = updateAndGetActionPresentation(carDataActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(carDataAutomotive.isVisible).isTrue()
    assertThat(carDataAutomotive.isEnabled).isTrue()

    val sensorReplayAutomotive =
      updateAndGetActionPresentation(sensorReplayActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(sensorReplayAutomotive.isVisible).isTrue()
    assertThat(sensorReplayAutomotive.isEnabled).isTrue()

    val carRotaryAutomotive =
      updateAndGetActionPresentation(carRotaryActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(carRotaryAutomotive.isVisible).isTrue()
    assertThat(carRotaryAutomotive.isEnabled).isTrue()

    val googleAssistantAutomotive =
      updateAndGetActionPresentation(googleAssistantActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(googleAssistantAutomotive.isVisible).isFalse()
    assertThat(googleAssistantAutomotive.isEnabled).isFalse()

    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(false, emulatorViewRule.disposable)
    val carRotaryAutomotiveFlagDisabled =
      updateAndGetActionPresentation(carRotaryActionId, automotiveView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(carRotaryAutomotiveFlagDisabled.isVisible).isFalse()
    assertThat(carRotaryAutomotiveFlagDisabled.isEnabled).isFalse()
    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(true, emulatorViewRule.disposable)

    val automotiveApi29View =
      emulatorViewRule.newEmulatorView(
        avdCreator = { path -> FakeEmulator.createAutomotiveAvd(path, androidVersion = AndroidVersion(29, 0)) }
      )
    val carRotaryAutomotiveApi29 =
      updateAndGetActionPresentation(carRotaryActionId, automotiveApi29View, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(carRotaryAutomotiveApi29.isVisible).isFalse()
    assertThat(carRotaryAutomotiveApi29.isEnabled).isFalse()

    val watchView = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createWatchAvd(path) })
    val displaysWatch = updateAndGetActionPresentation(displaysActionId, watchView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(displaysWatch.isVisible).isFalse()
    assertThat(displaysWatch.isEnabled).isFalse()

    val fingerprintWatch = updateAndGetActionPresentation(fingerprintActionId, watchView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(fingerprintWatch.isVisible).isFalse()
    assertThat(fingerprintWatch.isEnabled).isFalse()

    val devicePoseWatch = updateAndGetActionPresentation(devicePoseActionId, watchView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(devicePoseWatch.isVisible).isTrue()
    assertThat(devicePoseWatch.isEnabled).isTrue()

    val sensorsWatch = updateAndGetActionPresentation(sensorsActionId, watchView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(sensorsWatch.isVisible).isTrue()
    assertThat(sensorsWatch.isEnabled).isTrue()

    val googleAssistantWatch =
      updateAndGetActionPresentation(googleAssistantActionId, watchView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(googleAssistantWatch.isVisible).isFalse()
    assertThat(googleAssistantWatch.isEnabled).isFalse()

    val tvView = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createTvAvd(path) })
    val displaysTv = updateAndGetActionPresentation(displaysActionId, tvView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(displaysTv.isVisible).isFalse()
    assertThat(displaysTv.isEnabled).isFalse()

    val cellularTv = updateAndGetActionPresentation(cellularActionId, tvView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(cellularTv.isVisible).isFalse()
    assertThat(cellularTv.isEnabled).isFalse()

    val phoneTv = updateAndGetActionPresentation(phoneActionId, tvView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(phoneTv.isVisible).isFalse()
    assertThat(phoneTv.isEnabled).isFalse()

    val locationTv = updateAndGetActionPresentation(locationActionId, tvView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(locationTv.isVisible).isFalse()
    assertThat(locationTv.isEnabled).isFalse()

    val fingerprintTv = updateAndGetActionPresentation(fingerprintActionId, tvView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(fingerprintTv.isVisible).isFalse()
    assertThat(fingerprintTv.isEnabled).isFalse()

    val devicePoseTv = updateAndGetActionPresentation(devicePoseActionId, tvView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(devicePoseTv.isVisible).isFalse()
    assertThat(devicePoseTv.isEnabled).isFalse()

    val sensorsTv = updateAndGetActionPresentation(sensorsActionId, tvView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(sensorsTv.isVisible).isFalse()
    assertThat(sensorsTv.isEnabled).isFalse()

    val googleAssistantTv = updateAndGetActionPresentation(googleAssistantActionId, tvView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(googleAssistantTv.isVisible).isTrue()
    assertThat(googleAssistantTv.isEnabled).isTrue()

    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(false, emulatorViewRule.disposable)
    val googleAssistantTvFlagDisabled =
      updateAndGetActionPresentation(googleAssistantActionId, tvView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(googleAssistantTvFlagDisabled.isVisible).isFalse()
    assertThat(googleAssistantTvFlagDisabled.isEnabled).isFalse()
    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(true, emulatorViewRule.disposable)

    val api22View =
      emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createPhoneAvd(path, androidVersion = AndroidVersion(22, 0)) })
    val fingerprintApi22 = updateAndGetActionPresentation(fingerprintActionId, api22View, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(fingerprintApi22.isVisible).isFalse()
    assertThat(fingerprintApi22.isEnabled).isFalse()

    val desktopApi35View =
      emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createDesktopAvd(path, androidVersion = AndroidVersion(35, 0)) })
    val keyboardDesktopApi35 =
      updateAndGetActionPresentation(keyboardActionId, desktopApi35View, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(keyboardDesktopApi35.isVisible).isFalse()
    assertThat(keyboardDesktopApi35.isEnabled).isFalse()

    val desktopApi36View =
      emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createDesktopAvd(path, androidVersion = AndroidVersion(36, 0)) })
    val keyboardDesktopApi36 =
      updateAndGetActionPresentation(keyboardActionId, desktopApi36View, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(keyboardDesktopApi36.isVisible).isTrue()
    assertThat(keyboardDesktopApi36.isEnabled).isTrue()

    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(false, emulatorViewRule.disposable)
    val keyboardDesktopFlagDisabled =
      updateAndGetActionPresentation(keyboardActionId, desktopApi36View, emulatorViewRule.project, ActionPlaces.TOOLBAR)
    assertThat(keyboardDesktopFlagDisabled.isVisible).isFalse()
    assertThat(keyboardDesktopFlagDisabled.isEnabled).isFalse()
    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(true, emulatorViewRule.disposable)

    val audioGlassesView = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createAudioGlassesAvd(path) })
    val displayGlassesView = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createDisplayGlassesAvd(path) })
    for (glassesView in listOf(audioGlassesView, displayGlassesView)) {
      for (id in listOf(displaysActionId, cellularActionId, phoneActionId, locationActionId, fingerprintActionId, microphoneActionId)) {
        val presentation = updateAndGetActionPresentation(id, glassesView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
        assertThat(presentation.isVisible).isFalse()
        assertThat(presentation.isEnabled).isFalse()
      }
    }

    val xrHeadsetView = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createXrHeadsetAvd(path) })
    val xrGlassesView = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createXrGlassesAvd(path) })
    for (xrView in listOf(xrHeadsetView, xrGlassesView)) {
      for (id in listOf(displaysActionId, cellularActionId, phoneActionId, fingerprintActionId)) {
        val presentation = updateAndGetActionPresentation(id, xrView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
        assertThat(presentation.isVisible).isFalse()
        assertThat(presentation.isEnabled).isFalse()
      }
      val locationPresentation = updateAndGetActionPresentation(locationActionId, xrView, emulatorViewRule.project, ActionPlaces.TOOLBAR)
      assertThat(locationPresentation.isVisible).isTrue()
      assertThat(locationPresentation.isEnabled).isTrue()
    }
  }

  @Test
  fun testChildrenAndOpenDialogs() {
    StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.overrideForTest(true, emulatorViewRule.disposable)
    val view = emulatorViewRule.newEmulatorView()
    val avdName = view.emulator.emulatorId.avdName

    val actionManager = ActionManager.getInstance()
    val group = actionManager.getAction("android.emulator.extended.controls") as DefaultActionGroup
    assertThat(group.isPopup).isTrue()

    val children = group.getChildren(actionManager)
    assertThat(children).hasLength(18)
    var index = 0
    val carDataAction = children[index++]
    assertThat(carDataAction.templatePresentation.text).isEqualTo("Car Data")
    assertThat(carDataAction.templatePresentation.icon).isEqualTo(StagingIcons.CAR_DATA)

    val sensorReplayAction = children[index++]
    assertThat(sensorReplayAction.templatePresentation.text).isEqualTo("Sensor Replay")
    assertThat(sensorReplayAction.templatePresentation.icon).isEqualTo(StagingIcons.SENSOR_REPLAY)

    val carRotaryAction = children[index++]
    assertThat(carRotaryAction.templatePresentation.text).isEqualTo("Car Rotary")
    assertThat(carRotaryAction.templatePresentation.icon).isEqualTo(StagingIcons.DIRECTIONAL_PAD)

    val rotaryInputAction = children[index++]
    assertThat(rotaryInputAction.templatePresentation.text).isEqualTo("Rotary Input")
    assertThat(rotaryInputAction.templatePresentation.icon).isEqualTo(StagingIcons.ROTARY_INPUT)

    val tvRemoteAction = children[index++]
    assertThat(tvRemoteAction.templatePresentation.text).isEqualTo("TV Remote")
    assertThat(tvRemoteAction.templatePresentation.icon).isEqualTo(StagingIcons.DIRECTIONAL_PAD)

    val googleAssistantAction = children[index++]
    assertThat(googleAssistantAction.templatePresentation.text).isEqualTo("Google Assistant")
    assertThat(googleAssistantAction.templatePresentation.icon).isEqualTo(StagingIcons.GOOGLE_ASSISTANT)

    val displaysAction = children[index++]
    assertThat(displaysAction.templatePresentation.text).isEqualTo("Displays")
    assertThat(displaysAction.templatePresentation.icon).isEqualTo(StagingIcons.DISPLAYS)

    val keyboardAction = children[index++]
    assertThat(keyboardAction.templatePresentation.text).isEqualTo("Keyboard")
    assertThat(keyboardAction.templatePresentation.icon).isEqualTo(StudioIcons.DeviceConfiguration.KEYBOARD)

    val cellularAction = children[index++]
    assertThat(cellularAction.templatePresentation.text).isEqualTo("Cellular")
    assertThat(cellularAction.templatePresentation.icon).isEqualTo(StagingIcons.CELLULAR)

    val phoneAction = children[index++]
    assertThat(phoneAction.templatePresentation.text).isEqualTo("Phone")
    assertThat(phoneAction.templatePresentation.icon).isEqualTo(StagingIcons.PHONE)

    val locationAction = children[index++]
    assertThat(locationAction.templatePresentation.text).isEqualTo("Location")
    assertThat(locationAction.templatePresentation.icon).isEqualTo(StagingIcons.LOCATION)

    val batteryAction = children[index++]
    assertThat(batteryAction.templatePresentation.text).isEqualTo("Battery")
    assertThat(batteryAction.templatePresentation.icon).isEqualTo(StagingIcons.BATTERY)

    val fingerprintAction = children[index++]
    assertThat(fingerprintAction.templatePresentation.text).isEqualTo("Fingerprint")
    assertThat(fingerprintAction.templatePresentation.icon).isEqualTo(StagingIcons.FINGERPRINT)

    val microphoneAction = children[index++]
    assertThat(microphoneAction.templatePresentation.text).isEqualTo("Microphone")
    assertThat(microphoneAction.templatePresentation.icon).isEqualTo(StagingIcons.MICROPHONE)

    val devicePoseAction = children[index++]
    assertThat(devicePoseAction.templatePresentation.text).isEqualTo("Device Pose")
    assertThat(devicePoseAction.templatePresentation.icon).isEqualTo(StagingIcons.DEVICE_POSE)

    val sensorsAction = children[index++]
    assertThat(sensorsAction.templatePresentation.text).isEqualTo("Sensors")
    assertThat(sensorsAction.templatePresentation.icon).isEqualTo(StagingIcons.SENSORS)

    val cameraAction = children[index++]
    assertThat(cameraAction.templatePresentation.text).isEqualTo("Camera")
    assertThat(cameraAction.templatePresentation.icon).isEqualTo(StagingIcons.CAMERA)

    val snapshotsAction = children[index++]
    assertThat(snapshotsAction.templatePresentation.text).isEqualTo("Snapshots")
    assertThat(snapshotsAction.templatePresentation.icon).isEqualTo(StudioIcons.Emulator.Toolbar.SNAPSHOTS)

    executeAction(locationAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    val locationDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(locationDlg.title).isEqualTo("Location ($avdName)")
    assertThat(modelessDialogs).containsExactly(locationDlg)

    executeAction(displaysAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(locationDlg.isShowing).isFalse()
    val displaysDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(displaysDlg.title).isEqualTo("Displays ($avdName)")
    assertThat(modelessDialogs).containsExactly(displaysDlg)

    // Executing the same action again reuses the existing open dialog instead of opening a second one.
    executeAction(displaysAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(modelessDialogs).containsExactly(displaysDlg)

    // Executing another extended controls action for the same AVD closes the previous dialog.
    executeAction(cellularAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(displaysDlg.isShowing).isFalse()
    val cellularDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(cellularDlg.title).isEqualTo("Cellular ($avdName)")
    assertThat(modelessDialogs).containsExactly(cellularDlg)

    executeAction(batteryAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(cellularDlg.isShowing).isFalse()
    val batteryDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(batteryDlg.title).isEqualTo("Battery ($avdName)")
    assertThat(modelessDialogs).containsExactly(batteryDlg)

    executeAction(cameraAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(batteryDlg.isShowing).isFalse()
    val cameraDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(cameraDlg.title).isEqualTo("Camera ($avdName)")
    assertThat(modelessDialogs).containsExactly(cameraDlg)

    executeAction(phoneAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(cameraDlg.isShowing).isFalse()
    val phoneDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(phoneDlg.title).isEqualTo("Phone ($avdName)")
    assertThat(modelessDialogs).containsExactly(phoneDlg)

    executeAction(devicePoseAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(phoneDlg.isShowing).isFalse()
    val devicePoseDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(devicePoseDlg.title).isEqualTo("Device Pose ($avdName)")
    assertThat(modelessDialogs).containsExactly(devicePoseDlg)

    executeAction(sensorsAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(devicePoseDlg.isShowing).isFalse()
    val sensorsDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(sensorsDlg.title).isEqualTo("Sensors ($avdName)")
    assertThat(modelessDialogs).containsExactly(sensorsDlg)

    executeAction(fingerprintAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(sensorsDlg.isShowing).isFalse()
    val fingerprintDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(fingerprintDlg.title).isEqualTo("Fingerprint ($avdName)")
    assertThat(modelessDialogs).containsExactly(fingerprintDlg)

    executeAction(microphoneAction, view, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(fingerprintDlg.isShowing).isFalse()
    val microphoneDlg = findModelessDialog<DialogWrapper>()!!
    assertThat(microphoneDlg.title).isEqualTo("Microphone ($avdName)")
    assertThat(modelessDialogs).containsExactly(microphoneDlg)

    // A second AVD can have its own extended controls dialog open concurrently.
    val view2 = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createAutomotiveAvd(path) })
    val avdName2 = view2.emulator.emulatorId.avdName
    executeAction(locationAction, view2, emulatorViewRule.project, ActionPlaces.POPUP)
    val locationDlg2 = findModelessDialog<DialogWrapper> { it.title == "Location ($avdName2)" }!!
    assertThat(modelessDialogs).containsExactly(microphoneDlg, locationDlg2)

    executeAction(carDataAction, view2, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(locationDlg2.isShowing).isFalse()
    val carDataDlg2 = findModelessDialog<DialogWrapper> { it.title == "Car Data ($avdName2)" }!!
    assertThat(modelessDialogs).containsExactly(microphoneDlg, carDataDlg2)

    executeAction(sensorReplayAction, view2, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(carDataDlg2.isShowing).isFalse()
    val sensorReplayDlg2 = findModelessDialog<DialogWrapper> { it.title == "Sensor Replay ($avdName2)" }!!
    assertThat(modelessDialogs).containsExactly(microphoneDlg, sensorReplayDlg2)

    executeAction(carRotaryAction, view2, emulatorViewRule.project, ActionPlaces.POPUP)
    assertThat(sensorReplayDlg2.isShowing).isFalse()
    val carRotaryDlg2 = findModelessDialog<DialogWrapper> { it.title == "Car Rotary ($avdName2)" }!!
    assertThat(modelessDialogs).containsExactly(microphoneDlg, carRotaryDlg2)

    val tvView = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createTvAvd(path) })
    val tvAvdName = tvView.emulator.emulatorId.avdName
    executeAction(googleAssistantAction, tvView, emulatorViewRule.project, ActionPlaces.POPUP)
    val googleAssistantDlg = findModelessDialog<DialogWrapper> { it.title == "Google Assistant ($tvAvdName)" }!!
    assertThat(modelessDialogs).containsExactly(microphoneDlg, carRotaryDlg2, googleAssistantDlg)

    val desktopView = emulatorViewRule.newEmulatorView(avdCreator = { path -> FakeEmulator.createDesktopAvd(path) })
    val desktopAvdName = desktopView.emulator.emulatorId.avdName
    executeAction(keyboardAction, desktopView, emulatorViewRule.project, ActionPlaces.POPUP)
    val keyboardDlg = findModelessDialog<DialogWrapper> { it.title == "Keyboard ($desktopAvdName)" }!!
    assertThat(modelessDialogs).containsExactly(microphoneDlg, carRotaryDlg2, googleAssistantDlg, keyboardDlg)

    microphoneDlg.close(DialogWrapper.CLOSE_EXIT_CODE)
    carRotaryDlg2.close(DialogWrapper.CLOSE_EXIT_CODE)
    googleAssistantDlg.close(DialogWrapper.CLOSE_EXIT_CODE)
    keyboardDlg.close(DialogWrapper.CLOSE_EXIT_CODE)
    assertThat(modelessDialogs).isEmpty()
  }
}
