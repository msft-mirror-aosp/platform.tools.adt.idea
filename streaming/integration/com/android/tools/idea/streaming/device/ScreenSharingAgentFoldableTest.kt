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
package com.android.tools.idea.streaming.device

import com.android.SdkConstants.PRIMARY_DISPLAY_ID
import com.android.testutils.waitForCondition
import com.android.tools.idea.streaming.PIXEL_10_PRO_FOLD_AVD_CONFIG
import com.android.tools.idea.streaming.core.DisplayDescriptor
import com.android.tools.idea.streaming.core.DisplayType
import com.android.tools.idea.streaming.device.DeviceState.Property.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_INNER_PRIMARY
import com.android.tools.idea.streaming.device.DeviceState.Property.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_OUTER_PRIMARY
import com.android.tools.idea.streaming.device.DeviceState.Property.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_CLOSED
import com.android.tools.idea.streaming.device.DeviceState.Property.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_HALF_OPEN
import com.android.tools.idea.streaming.device.DeviceState.Property.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_OPEN
import com.android.tools.idea.streaming.device.DeviceState.Property.PROPERTY_POLICY_CANCEL_WHEN_REQUESTER_NOT_ON_TOP
import com.android.tools.tests.IdeaTestSuiteBase
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.RunsInEdt
import java.awt.Dimension
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.ClassRule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.junit.runners.Suite
import org.junit.runners.Suite.SuiteClasses

private val INNER_DISPLAY_SIZE = Dimension(2076, 2152)
private val OUTER_DISPLAY_SIZE = Dimension(1080, 2364)

private const val CLOSED_STATE_ID = 0
private const val HALF_OPEN_STATE_ID = 1
private const val OPEN_STATE_ID = 2
private const val REAR_DISPLAY_STATE_ID = 3
private const val DUAL_DISPLAY_STATE_ID = 4

@RunWith(Suite::class) @SuiteClasses(ScreenSharingAgentFoldableTest::class) class ScreenSharingAgentFoldableTestSuite : IdeaTestSuiteBase()

/**
 * Integration tests exercising foldable device state reporting and transitions (`SupportedDeviceStatesNotification`,
 * `RequestDeviceStateMessage`, and `DeviceStateNotification`) against a Pixel 10 Pro Fold emulator.
 */
@RunWith(JUnit4::class)
@RunsInEdt
class ScreenSharingAgentFoldableTest {
  @Test
  fun deviceStatesAndTransitions() {
    agentRule.waitForFirstFrame()
    val deviceView = agentRule.deviceView
    val deviceController = checkNotNull(deviceView.deviceController)

    val reportedStates = AtomicReference<List<FoldingState>>()
    val observedStateIds = CopyOnWriteArrayList<Int>()
    val deviceStateListener =
      object : DeviceController.DeviceStateListener {
        override fun onSupportedDeviceStatesChanged(deviceStates: List<FoldingState>) {
          if (deviceStates.isNotEmpty()) {
            reportedStates.set(deviceStates)
          }
        }

        override fun onDeviceStateChanged(deviceState: Int) {
          observedStateIds.add(deviceState)
        }
      }
    val displayChanges = CopyOnWriteArrayList<DisplayDescriptor>()
    val displayListener =
      object : DeviceController.DisplayListener {
        override fun onDisplayAddedOrChanged(displayId: Int, displaySize: Dimension, rotation: Int, displayType: DisplayType) {
          displayChanges.add(DisplayDescriptor(displayId, displaySize, rotation, displayType))
        }

        override fun onDisplayRemoved(displayId: Int) {}
      }

    deviceController.addDeviceStateListener(deviceStateListener)
    deviceController.addDisplayListener(displayListener)
    try {
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        val states = deviceController.supportedFoldingStates
        states.isNotEmpty() && reportedStates.get() == states && deviceController.currentFoldingState != null
      }
      val states = deviceController.supportedFoldingStates
      assertThat(reportedStates.get()).isEqualTo(states)
      assertThat(states.map { it.id to it.name })
        .containsExactly(
          CLOSED_STATE_ID to "Closed",
          HALF_OPEN_STATE_ID to "Half-Open",
          OPEN_STATE_ID to "Open",
          REAR_DISPLAY_STATE_ID to "Rear Display Mode",
          DUAL_DISPLAY_STATE_ID to "Dual Display Mode",
        )

      val statesById = states.associateBy { it.id }
      val closedState = statesById.getValue(CLOSED_STATE_ID)
      val halfOpenState = statesById.getValue(HALF_OPEN_STATE_ID)
      val openState = statesById.getValue(OPEN_STATE_ID)
      val dualDisplayState = statesById.getValue(DUAL_DISPLAY_STATE_ID)

      assertThat(closedState.systemProperties).contains(PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_OUTER_PRIMARY)
      assertThat(closedState.physicalProperties).contains(PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_CLOSED)
      assertThat(halfOpenState.systemProperties).contains(PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_INNER_PRIMARY)
      assertThat(halfOpenState.physicalProperties).contains(PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_HALF_OPEN)
      assertThat(openState.systemProperties).contains(PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_INNER_PRIMARY)
      assertThat(openState.physicalProperties).contains(PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_OPEN)
      assertThat(dualDisplayState.systemProperties).contains(PROPERTY_POLICY_CANCEL_WHEN_REQUESTER_NOT_ON_TOP)

      assertThat(deviceController.currentFoldingState).isEqualTo(openState)
      assertThat(deviceView.deviceDisplaySize).isEqualTo(INNER_DISPLAY_SIZE)
      assertThat(primaryDisplaySize(deviceController)).isEqualTo(INNER_DISPLAY_SIZE)

      // Send RequestDeviceStateMessage directly (without calling setFoldingState) so currentFoldingState updates only when the agent
      // replies with DeviceStateNotification.
      deviceController.sendControlMessage(RequestDeviceStateMessage(HALF_OPEN_STATE_ID))
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        deviceController.currentFoldingState == halfOpenState && observedStateIds.lastOrNull() == HALF_OPEN_STATE_ID
      }
      assertThat(primaryDisplaySize(deviceController)).isEqualTo(INNER_DISPLAY_SIZE)

      // Folding to Closed switches the primary display from the inner panel to the outer panel and restarts the video stream.
      deviceController.sendControlMessage(RequestDeviceStateMessage(CLOSED_STATE_ID))
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        deviceController.currentFoldingState == closedState && observedStateIds.lastOrNull() == CLOSED_STATE_ID
      }
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        displayChanges.any { it.displayId == PRIMARY_DISPLAY_ID && it.size == OUTER_DISPLAY_SIZE }
      }
      assertThat(primaryDisplaySize(deviceController)).isEqualTo(OUTER_DISPLAY_SIZE)
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        agentRule.fakeUi.render()
        deviceView.deviceDisplaySize == OUTER_DISPLAY_SIZE
      }

      // Unfolding back to Open restores the inner panel and resumes streaming frames at its resolution.
      displayChanges.clear()
      deviceController.sendControlMessage(RequestDeviceStateMessage(OPEN_STATE_ID))
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        deviceController.currentFoldingState == openState && observedStateIds.lastOrNull() == OPEN_STATE_ID
      }
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        displayChanges.any { it.displayId == PRIMARY_DISPLAY_ID && it.size == INNER_DISPLAY_SIZE }
      }
      assertThat(primaryDisplaySize(deviceController)).isEqualTo(INNER_DISPLAY_SIZE)
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        agentRule.fakeUi.render()
        deviceView.deviceDisplaySize == INNER_DISPLAY_SIZE
      }

      assertThat(observedStateIds.toList()).containsAllOf(HALF_OPEN_STATE_ID, CLOSED_STATE_ID, OPEN_STATE_ID).inOrder()
      assertThat(observedStateIds.last()).isEqualTo(OPEN_STATE_ID)
    } finally {
      runCatching {
        if (deviceController.currentFoldingState?.id != OPEN_STATE_ID) {
          deviceController.sendControlMessage(RequestDeviceStateMessage(OPEN_STATE_ID))
          waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { deviceController.currentFoldingState?.id == OPEN_STATE_ID }
        }
      }
      deviceController.removeDisplayListener(displayListener)
      deviceController.removeDeviceStateListener(deviceStateListener)
    }
  }

  private fun primaryDisplaySize(deviceController: DeviceController): Dimension = runBlocking {
    deviceController.getDisplayConfigurations()
  }
    .first { it.displayId == PRIMARY_DISPLAY_ID }
    .size

  companion object {
    @get:ClassRule
    @get:JvmStatic
    val agentRule = ScreenSharingAgentRule(avdConfigOverrides = PIXEL_10_PRO_FOLD_AVD_CONFIG, deviceModel = "Pixel 10 Pro Fold")
  }
}
