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

import com.android.adblib.AdbSession
import com.android.adblib.connectedDevicesTracker
import com.android.adblib.serialNumber
import com.android.tools.idea.adblib.AdbLibService
import com.android.tools.idea.appinspection.ide.ui.buildDeviceName
import com.android.tools.idea.appinspection.internal.process.toDeviceDescriptor
import com.android.tools.idea.layoutinspector.LayoutInspectorBundle
import com.android.tools.idea.layoutinspector.MIN_SUPPORTED_VERSION
import com.android.tools.idea.layoutinspector.metrics.LayoutInspectorMetrics
import com.android.tools.idea.layoutinspector.model.NotificationModel
import com.android.tools.idea.transport.FailedToStartServerException
import com.android.tools.idea.transport.TransportDeviceManager
import com.android.tools.profiler.proto.Common
import com.google.wireless.android.sdk.stats.DynamicLayoutInspectorTransportError
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.ui.EditorNotificationPanel.Status
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TWO_VERSIONS_RUNNING_KEY = "two.versions.of.studio.running"

/** Class responsible for listening to events published by the transport. */
class TransportErrorListener(
  project: Project,
  private val notificationModel: NotificationModel,
  private val layoutInspectorMetrics: LayoutInspectorMetrics,
  disposable: Disposable,
  scope: CoroutineScope,
  connectedDeviceSerials: Flow<Set<String>> = connectedDeviceSerials(AdbLibService.getSession(project)),
) : TransportDeviceManager.TransportDeviceManagerListener {

  /** Names of supported devices where the transport failed to start the server, by serial. */
  private val failedDevices = ConcurrentHashMap<String, String>()

  /** Serials of all devices reported by [connectedDeviceSerials] so far. */
  private val seenDeviceSerials = ConcurrentHashMap.newKeySet<String>()

  /** The latest serials from [connectedDeviceSerials]. */
  @Volatile private var connectedSerials = emptySet<String>()

  init {
    project.messageBus.connect(disposable).subscribe(TransportDeviceManager.TOPIC, this)
    // Because the transport only attempts to start the server once, this notification is kept in
    // the loop. This ensures that if the server fails to start, the user will continue to see the
    // error banner, even if they restart the layout inspector multiple times.
    scope.launch {
      while (isActive) {
        val failedDeviceNames = failedDeviceNames()
        if (failedDeviceNames.isNotEmpty()) {
          // Name the devices: the banner is also shown while inspecting another device.
          notificationModel.addNotification(
            TWO_VERSIONS_RUNNING_KEY,
            LayoutInspectorBundle.message(TWO_VERSIONS_RUNNING_KEY, failedDeviceNames.joinToString()),
            Status.Error,
            emptyList(),
          )
        } else {
          notificationModel.removeNotification(TWO_VERSIONS_RUNNING_KEY)
        }
        delay(500)
      }
    }
    // The transport doesn't report disconnected devices: forget failures from devices that are no longer connected.
    scope.launch {
      connectedDeviceSerials.collect { serials ->
        // The order matters for onStartTransportDaemonServerFail, which runs on other threads: a serial is only marked as seen after
        // connectedSerials contains it, and connectedSerials is updated before retainAll removes the failures of disconnected devices.
        connectedSerials = serials
        seenDeviceSerials.addAll(serials)
        failedDevices.keys.retainAll(serials)
      }
    }
  }

  override fun onPreTransportDaemonStart(device: Common.Device) {
    if (device.isSupported()) {
      failedDevices.remove(device.serial)
    }
  }

  override fun onTransportDaemonException(device: Common.Device, exception: java.lang.Exception) {}

  override fun onTransportProxyCreationFail(device: Common.Device, exception: Exception) {}

  override fun onStartTransportDaemonServerFail(device: Common.Device, exception: FailedToStartServerException) {
    // this happens if the transport can't start the server on the designated port.
    // for example if multiple versions of Studio are running.
    // Ignore devices Layout Inspector can't inspect, the transport may fail to start on those.
    if (!device.isSupported()) {
      return
    }
    // Skip a device that was reported and is no longer connected: the failure may arrive after the device was removed. A device that
    // was never reported is kept, since the transport can see a device before the device tracker reports it. Write first and check
    // again: the collector sets connectedSerials before retainAll, so either this check or retainAll removes the entry.
    failedDevices[device.serial] = device.displayName()
    if (device.serial in seenDeviceSerials && device.serial !in connectedSerials) {
      failedDevices.remove(device.serial)
    }
    layoutInspectorMetrics.logTransportError(
      DynamicLayoutInspectorTransportError.Type.TRANSPORT_FAILED_TO_START_DAEMON,
      device.toDeviceDescriptor(),
    )
  }

  private fun Common.Device.isSupported() = apiLevel >= MIN_SUPPORTED_VERSION

  /** The sorted names of the failed devices, as in the device picker, with the serial added to names used by several devices. */
  private fun failedDeviceNames(): List<String> {
    val devices = failedDevices.toMap()
    val nameCounts = devices.values.groupingBy { it }.eachCount()
    return devices.map { (serial, name) -> if (nameCounts.getValue(name) > 1) "$name ($serial)" else name }.sorted()
  }

  private fun Common.Device.displayName() = toDeviceDescriptor().buildDeviceName().ifBlank { serial }
}

private fun connectedDeviceSerials(adbSession: AdbSession): Flow<Set<String>> =
  adbSession.connectedDevicesTracker.connectedDevices
    // Only use the lists of active device tracking: the lists sent while starting, retrying or stopping are empty.
    .filter { it.flowStatus.isActive }
    .map { devices -> devices.map { it.serialNumber }.toSet() }
