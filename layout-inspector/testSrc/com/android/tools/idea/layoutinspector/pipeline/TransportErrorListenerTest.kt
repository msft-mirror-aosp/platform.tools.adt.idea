/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.idea.layoutinspector.pipeline

import com.android.tools.idea.appinspection.internal.process.toDeviceDescriptor
import com.android.tools.idea.layoutinspector.LayoutInspectorBundle
import com.android.tools.idea.layoutinspector.TestScopeRule
import com.android.tools.idea.layoutinspector.metrics.LayoutInspectorMetrics
import com.android.tools.idea.layoutinspector.model.NotificationModel
import com.android.tools.profiler.proto.Common
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.DynamicLayoutInspectorTransportError
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never

class TransportErrorListenerTest {

  private val device1 =
    Common.Device.newBuilder()
      .setDeviceId(1)
      .setManufacturer("man1")
      .setModel("mod1")
      .setSerial("serial1")
      .setIsEmulator(false)
      .setApiLevel(35)
      .setFeatureLevel(35)
      .setVersion("version1")
      .setCodename("codename1")
      .setState(Common.Device.State.ONLINE)
      .build()

  private val device2 = device1.toBuilder().setDeviceId(2).setModel("mod2").setSerial("serial2").build()

  private val legacyDevice = device1.toBuilder().setDeviceId(3).setSerial("serial3").setApiLevel(21).setFeatureLevel(21).build()

  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()

  @get:Rule val rule = RuleChain(TestScopeRule(), projectRule, disposableRule)

  private val notificationModel by lazy { NotificationModel(projectRule.project) }
  private val mockMetrics = mock<LayoutInspectorMetrics>()

  private val connectedDeviceSerials = MutableStateFlow(setOf("serial1", "serial2", "serial3"))

  private fun createListener(scope: CoroutineScope) =
    TransportErrorListener(
      projectRule.project,
      notificationModel,
      mockMetrics,
      disposableRule.disposable,
      scope,
      connectedDeviceSerials,
    )

  /** Lets the notification loop run a few times. */
  private fun TestScope.runNotificationLoop() {
    advanceTimeBy(1500)
    runCurrent()
  }

  private val errorMessage
    get() = LayoutInspectorBundle.message("two.versions.of.studio.running", "man1 mod1")

  @Test
  fun testErrorShowsBanner() = runTest {
    val transportErrorListener = createListener(backgroundScope)

    transportErrorListener.onStartTransportDaemonServerFail(device1, mock())
    runNotificationLoop()

    val notification1 = notificationModel.notifications.single()
    assertThat(notification1.message).isEqualTo(errorMessage)
    assertThat(notification1.actions).isEmpty()
    verify(mockMetrics)
      .logTransportError(DynamicLayoutInspectorTransportError.Type.TRANSPORT_FAILED_TO_START_DAEMON, device1.toDeviceDescriptor())

    transportErrorListener.onPreTransportDaemonStart(device1)
    runNotificationLoop()

    assertThat(notificationModel.notifications).isEmpty()
  }

  @Test
  fun testErrorNamesFailedDevices() = runTest {
    val transportErrorListener = createListener(backgroundScope)

    transportErrorListener.onStartTransportDaemonServerFail(device2, mock())
    runNotificationLoop()
    assertThat(notificationModel.notifications.single().message)
      .isEqualTo(
        "Layout Inspector can't be started on man1 mod2. Try restarting the device and closing all other instances of Android Studio"
      )

    transportErrorListener.onStartTransportDaemonServerFail(device1, mock())
    runNotificationLoop()
    assertThat(notificationModel.notifications.single().message)
      .isEqualTo(LayoutInspectorBundle.message("two.versions.of.studio.running", "man1 mod1, man1 mod2"))

    transportErrorListener.onPreTransportDaemonStart(device2)
    runNotificationLoop()
    assertThat(notificationModel.notifications.single().message).isEqualTo(errorMessage)
  }

  @Test
  fun testErrorNamesDevicesAsInDevicePicker() = runTest {
    val transportErrorListener = createListener(backgroundScope)
    val emulator = device1.toBuilder().setDeviceId(4).setSerial("emulator-5554").setIsEmulator(true).setModel("Pixel_8_API_35").build()
    val twin = device1.toBuilder().setDeviceId(5).setSerial("serial5").build()
    connectedDeviceSerials.value = setOf("serial1", "emulator-5554", "serial5")
    runCurrent()

    transportErrorListener.onStartTransportDaemonServerFail(emulator, mock())
    transportErrorListener.onStartTransportDaemonServerFail(device1, mock())
    transportErrorListener.onStartTransportDaemonServerFail(twin, mock())
    runNotificationLoop()
    assertThat(notificationModel.notifications.single().message)
      .isEqualTo(
        LayoutInspectorBundle.message("two.versions.of.studio.running", "Pixel 8 API 35, man1 mod1 (serial1), man1 mod1 (serial5)")
      )
  }

  @Test
  fun testErrorAfterDisconnectIsIgnored() = runTest {
    val transportErrorListener = createListener(backgroundScope)
    runCurrent()

    // device1 was reported by the device tracker and is no longer connected:
    connectedDeviceSerials.value = setOf("serial2", "serial3")
    runCurrent()
    transportErrorListener.onStartTransportDaemonServerFail(device1, mock())
    runNotificationLoop()
    assertThat(notificationModel.notifications).isEmpty()

    // A device that the device tracker has not reported yet is kept:
    val newDevice = device1.toBuilder().setDeviceId(6).setSerial("serial6").build()
    transportErrorListener.onStartTransportDaemonServerFail(newDevice, mock())
    runNotificationLoop()
    assertThat(notificationModel.notifications.single().message).isEqualTo(errorMessage)
  }

  @Test
  fun testErrorOnUnsupportedDeviceIsIgnored() = runTest {
    val transportErrorListener = createListener(backgroundScope)

    transportErrorListener.onStartTransportDaemonServerFail(legacyDevice, mock())
    runNotificationLoop()

    assertThat(notificationModel.notifications).isEmpty()
    verify(mockMetrics, never()).logTransportError(any(), any())
  }

  @Test
  fun testDaemonStartOnOtherDeviceKeepsBanner() = runTest {
    val transportErrorListener = createListener(backgroundScope)

    transportErrorListener.onStartTransportDaemonServerFail(device1, mock())
    runNotificationLoop()
    assertThat(notificationModel.notifications.single().message).isEqualTo(errorMessage)

    transportErrorListener.onPreTransportDaemonStart(device2)
    transportErrorListener.onPreTransportDaemonStart(legacyDevice)
    runNotificationLoop()
    assertThat(notificationModel.notifications.single().message).isEqualTo(errorMessage)

    transportErrorListener.onPreTransportDaemonStart(device1)
    runNotificationLoop()
    assertThat(notificationModel.notifications).isEmpty()
  }

  @Test
  fun testDisconnectedDeviceClearsBanner() = runTest {
    val transportErrorListener = createListener(backgroundScope)

    transportErrorListener.onStartTransportDaemonServerFail(device1, mock())
    runNotificationLoop()
    assertThat(notificationModel.notifications.single().message).isEqualTo(errorMessage)

    // Another device disconnecting keeps the banner:
    connectedDeviceSerials.value = setOf("serial1", "serial3")
    runNotificationLoop()
    assertThat(notificationModel.notifications.single().message).isEqualTo(errorMessage)

    // The failing device disconnecting removes it:
    connectedDeviceSerials.value = setOf("serial3")
    runNotificationLoop()
    assertThat(notificationModel.notifications).isEmpty()
  }
}
