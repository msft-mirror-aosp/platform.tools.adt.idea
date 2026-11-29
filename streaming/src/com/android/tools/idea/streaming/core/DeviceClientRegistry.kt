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
package com.android.tools.idea.streaming.core

import com.android.annotations.concurrency.UiThread
import com.android.tools.idea.streaming.device.DeviceClient
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.util.Disposer
import com.intellij.util.containers.ContainerUtil
import org.jetbrains.annotations.TestOnly

@Service
internal class DeviceClientRegistry : Disposable {

  private val clientsBySerialNumber = LinkedHashMap<String, DeviceClient>()
    /** The returned map may only be accessed on the UI thread. */
    @UiThread get

  private val listeners = ContainerUtil.createLockFreeCopyOnWriteList<Listener>()

  /**
   * Returns the existing or a newly created client for the specified device. When a new client is created, all listeners are notified by
   * calling [Listener.deviceClientAdded].
   */
  @UiThread
  fun getOrCreateDeviceClient(serialNumber: String, requester: Any?, clientCreator: (serialNumber: String) -> DeviceClient): DeviceClient {
    return clientsBySerialNumber.computeIfAbsent(serialNumber) { serial ->
      clientCreator(serial).also { client ->
        Disposer.register(this, client)
        for (listener in listeners) {
          try {
            listener.deviceClientAdded(client, requester)
          } catch (e: Exception) {
            thisLogger().error(e)
          }
        }
      }
    }
  }

  /** Terminates mirroring of the device and deletes the client. All listeners are notified by calling [Listener.deviceClientRemoved]. */
  @UiThread
  fun removeDeviceClient(serialNumber: String, requester: Any?, disconnected: Boolean = false) {
    clientsBySerialNumber.remove(serialNumber)?.also { client ->
      for (listener in listeners) {
        try {
          listener.deviceClientRemoved(client, requester, disconnected)
        } catch (e: Exception) {
          thisLogger().error(e)
        }
      }
      Disposer.dispose(client)
    }
  }

  @UiThread fun getDeviceClient(serialNumber: String): DeviceClient? = clientsBySerialNumber[serialNumber]

  @UiThread fun containsClientFor(serialNumber: String): Boolean = clientsBySerialNumber.containsKey(serialNumber)

  /** Iterates over existing device clients. The passed in consumer should not create or delete clients. */
  @UiThread
  fun forEachClient(consumer: (DeviceClient) -> Unit) {
    for (client in clientsBySerialNumber.values) {
      consumer(client)
    }
  }

  @UiThread fun isEmpty(): Boolean = clientsBySerialNumber.isEmpty()

  @UiThread
  fun addListener(listener: Listener) {
    listeners.add(listener)
  }

  /**
   * Unregisters a previously added listener. When the last listener is removed, all remaining [DeviceClient]s are removed and disposed so
   * no mirroring sessions outlive the last Running Devices tool window.
   */
  @UiThread
  fun removeListener(listener: Listener) {
    listeners.remove(listener)
    if (listeners.isEmpty()) {
      removeAllDeviceClients()
    }
  }

  override fun dispose() {}

  /** Removes and disposes all device clients from the registry. */
  @TestOnly
  @UiThread
  fun clear() {
    removeAllDeviceClients()
  }

  @UiThread
  private fun removeAllDeviceClients() {
    for (serialNumber in clientsBySerialNumber.keys.toList()) {
      removeDeviceClient(serialNumber, null)
    }
  }

  interface Listener {

    @UiThread fun deviceClientAdded(client: DeviceClient, requester: Any?)

    @UiThread fun deviceClientRemoved(client: DeviceClient, requester: Any?, disconnected: Boolean)
  }
}
