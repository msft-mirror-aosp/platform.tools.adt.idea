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
package com.android.tools.idea.avd.glassespairing

import com.android.sdklib.deviceprovisioner.DeviceId
import com.intellij.openapi.components.Service
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex

/**
 * A minimal application-level service to hold global state for AI Glasses pairing.
 *
 * It tracks whether a pairing wizard is open and which glasses AVDs are currently unpairing so background reconciliation stays suspended
 * and device handles across all open projects reflect the unpairing state, and manages a lock to ensure only one background discovery loop
 * runs at a time.
 */
@Service(Service.Level.APP)
class GlassesPairingLockService {
  private val _isWizardOpen = MutableStateFlow(false)
  val isWizardOpen = _isWizardOpen.asStateFlow()

  private val _unpairingDevices = MutableStateFlow<Set<DeviceId>>(emptySet())
  val unpairingDevices: StateFlow<Set<DeviceId>> = _unpairingDevices.asStateFlow()

  internal fun setWizardOpen(open: Boolean) {
    _isWizardOpen.value = open
  }

  internal fun tryStartUnpair(deviceId: DeviceId): Boolean = deviceId !in _unpairingDevices.getAndUpdate { it + deviceId }

  internal fun finishUnpair(deviceId: DeviceId) {
    _unpairingDevices.update { it - deviceId }
  }

  internal fun isUnpairing(deviceId: DeviceId): Boolean = deviceId in _unpairingDevices.value

  internal fun resetForTesting() {
    _isWizardOpen.value = false
    _unpairingDevices.value = emptySet()
  }

  val discoveryLock = Mutex()
}
