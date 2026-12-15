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

import com.android.adblib.AdbSession
import com.android.adblib.tools.aiglasses.AiGlassesPairing
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.tools.idea.adblib.AdbLibService
import com.android.tools.idea.avd.StudioLocalEmulatorDeviceHandle
import com.android.tools.idea.deviceprovisioner.DeviceProvisionerService
import com.android.utils.throwIfCancellation
import com.google.wireless.android.sdk.stats.GlassesPairingEvent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.serviceContainer.NonInjectable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class DeviceTrulyBonded {
  TRULY_BONDED,
  NOT_TRULY_BONDED,
  UNKNOWN;

  companion object {
    // We use .trim() because raw ADB shell output might contain trailing newlines.
    fun fromString(value: String?): DeviceTrulyBonded {
      val trimmed = value?.trim() ?: return UNKNOWN
      val lines = trimmed.lines().map { it.trim() }
      return entries.find { lines.contains(it.name) } ?: UNKNOWN
    }
  }
}

/**
 * Monitors and synchronizes the Bluetooth bonding state between running Handheld emulators and running AI Glasses emulators.
 *
 * It manages an adaptive background polling loop with automatic multiplier backoffs to balance responsiveness with CPU efficiency.
 */
@Service(Service.Level.PROJECT)
class GlassesPairingStateManager
@NonInjectable
internal constructor(
  private val project: Project,
  private val scope: CoroutineScope,
  internal val ioDispatcher: CoroutineDispatcher,
  internal val timeSource: TimeSource = TimeSource.Monotonic,
  internal val adbProber: AdbProber = DefaultAdbProber(project, { AiGlassesPairing(it) }),
) {
  @Suppress("unused") // used by IntelliJ component system
  constructor(project: Project, scope: CoroutineScope) : this(project, scope, Dispatchers.IO, timeSource = TimeSource.Monotonic)

  private val logger = logger<GlassesPairingStateManager>()

  private val triggerChannel = Channel<Unit>(Channel.CONFLATED)
  private val initialized = AtomicBoolean(false)
  internal val cycleDurations = mutableListOf<Long>()

  fun initialize() {
    if (!initialized.compareAndSet(false, true)) return
    logger.info("GlassesPairingStateManager initialized and starting background loop.")

    scope.launch {
      val lockService = service<GlassesPairingLockService>()
      var reconciliationJob: Job? = null
      lockService.isWizardOpen.collect { isOpen ->
        if (isOpen) {
          logger.debug("Wizard is open, suspending reconciliation.")
          reconciliationJob?.cancel()
          reconciliationJob = null
        } else {
          if (reconciliationJob != null) return@collect // Already running
          logger.debug("Wizard is closed, starting reconciliation.")
          reconciliationJob = launch {
            lockService.discoveryLock.withLock {
              var backoffMultiplier = 1L // Backoff multiplier ceiling at 16x
              while (true) {
                logger.debug("Starting reconciliation cycle.")
                val startTime = timeSource.markNow()
                var changesFound = false
                try {
                  changesFound = reconcileState()
                } catch (e: Exception) {
                  e.throwIfCancellation()
                  logger.warn("Reconciliation cycle failed", e)
                }
                val duration = startTime.elapsedNow().inWholeMilliseconds

                cycleDurations.add(duration)
                // Maintain a rolling window of last 5 iterations to compute dynamic baseline
                if (cycleDurations.size > 5) {
                  cycleDurations.removeFirst()
                }

                val averageDuration = if (cycleDurations.isNotEmpty()) cycleDurations.average().toLong() else 1_000L
                val baseline = averageDuration.coerceAtLeast(1_000L).coerceAtMost(30_000L) // Safety floor 1s, cap at 30s

                // Adaptive backoff: Reset multiplier on changes found, double it when idle
                backoffMultiplier = if (changesFound) 1L else (backoffMultiplier * 2).coerceAtMost(16L)
                val currentDelay = (baseline * backoffMultiplier).coerceAtMost(30_000L) // Sleep cap at 30s

                if (changesFound) {
                  logger.info("Reconciliation cycle completed and applied state changes in ${duration}ms.")
                }
                logger.debug("Cycle finished in ${duration}ms. Sleeping for ${currentDelay}ms (multiplier: $backoffMultiplier).")

                // Sleep for baseline to prevent busy-spin, then wait for trigger if needed
                delay(baseline)
                withTimeoutOrNull(currentDelay - baseline) { triggerChannel.receive() }
              }
            }
          }
        }
      }
    }
  }

  internal suspend fun reconcileState(): Boolean =
    withContext(ioDispatcher) {
      val provisioner = project.service<DeviceProvisionerService>()?.deviceProvisioner ?: return@withContext false
      val emulatorDevices = provisioner.devices.value.filterIsInstance<StudioLocalEmulatorDeviceHandle>()
      val devicesById = emulatorDevices.associateBy { it.id }

      val runningGlasses = emulatorDevices.filter {
        it.state.isReady && !it.isBusy() && it.state.properties.deviceType == DeviceType.AI_GLASSES
      }
      val runningPhones = emulatorDevices.filter { it.state.isReady && it.state.properties.deviceType == DeviceType.HANDHELD }

      // Phase 1 & 2: Identify orphan glasses and probe running phones to auto-import active bonds
      val allPairedGlassesIds = runningPhones.flatMapTo(mutableSetOf()) { phone -> phone.state.properties.pairedGlassesInfos.map { it.id } }
      val orphanGlasses = runningGlasses.filter { it.id !in allPairedGlassesIds }
      if (reconcileOrphanGlasses(orphanGlasses, runningPhones)) {
        return@withContext true
      }

      // Phase 3a & 3b: Validate recorded phone bonds and prune stale references
      val phoneChanges = reconcilePhonePairings(runningPhones, devicesById)
      val glassesChanges = reconcileGlassesPairings(runningGlasses, devicesById)
      phoneChanges || glassesChanges
    }

  private suspend fun reconcileOrphanGlasses(
    orphanGlasses: List<StudioLocalEmulatorDeviceHandle>,
    runningPhones: List<StudioLocalEmulatorDeviceHandle>,
  ): Boolean {
    for (glasses in orphanGlasses) {
      if (probeAdb(glasses) { adbProber.getPairedDeviceCount(glasses) } == 0) {
        logger.debug("Orphan glasses ${glasses.id} has 0 bonds, skipping auto-import.")
        continue
      }
      val mac =
        probeAdb(glasses, "Failed to fetch address for orphan glasses ${glasses.id}") { adbProber.getBluetoothAddress(glasses) } ?: continue

      for (phone in runningPhones) {
        val bondState =
          probeAdb(glasses, "Auto-import linkage probe failed for ${glasses.id} on ${phone.id}") { adbProber.checkBondState(phone, mac) }
        if (bondState == DeviceTrulyBonded.TRULY_BONDED && linkDevices(phone, glasses, mac, "Auto-import linkage")) {
          logger.info("Auto-imported linkage between phone ${phone.id} and glasses ${glasses.id} (MAC: $mac)")
          GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.RECONCILIATION_BOND_DISCOVERED)
          return true
        }
      }
    }
    return false
  }

  private suspend fun reconcilePhonePairings(
    runningPhones: List<StudioLocalEmulatorDeviceHandle>,
    devicesById: Map<DeviceId, StudioLocalEmulatorDeviceHandle>,
  ): Boolean {
    var anyChanges = false
    for (handle in runningPhones) {
      for (glassesInfo in handle.state.properties.pairedGlassesInfos) {
        val targetGlasses = devicesById[glassesInfo.id]
        if (targetGlasses == null) {
          // Target glasses AVD was deleted or missing, prune it
          if (pruneDeletedGlasses(handle, glassesInfo.id)) anyChanges = true
          continue
        }
        if (targetGlasses.isBusy()) continue

        val glassesBondCount =
          if (targetGlasses.state.isReady) {
            probeAdb(targetGlasses) { adbProber.getPairedDeviceCount(targetGlasses) }
          } else {
            null
          }
        if (glassesBondCount == 0) {
          logger.info("Target glasses ${targetGlasses.id} has 0 bonds, pruning stale linkage on phone ${handle.id}.")
          if (prunePhoneLinkage(handle, glassesInfo.id, targetGlasses)) anyChanges = true
          continue
        }

        val mac = glassesInfo.mac
        if (mac == null) {
          if (targetGlasses.state.isReady && glassesBondCount != null) {
            val newMac =
              probeAdb(targetGlasses, "Failed to fetch address for glasses ${glassesInfo.id}") {
                adbProber.getBluetoothAddress(targetGlasses)
              }
            if (newMac != null && linkDevices(handle, targetGlasses, newMac, "Update MAC address")) {
              logger.info("Updated MAC address for glasses ${glassesInfo.id} to $newMac on phone ${handle.id}")
              anyChanges = true
            }
          }
        } else {
          val bondState = probeAdb(targetGlasses, "Check bond state failed for ${glassesInfo.id}") { adbProber.checkBondState(handle, mac) }
          if (bondState == DeviceTrulyBonded.NOT_TRULY_BONDED && prunePhoneLinkage(handle, glassesInfo.id, targetGlasses)) {
            logger.info("Unpaired glasses ${glassesInfo.id} from phone ${handle.id} due to broken bond state.")
            GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.RECONCILIATION_BOND_REMOVED)
            anyChanges = true
          }
        }
      }
    }
    return anyChanges
  }

  private fun linkDevices(
    phone: StudioLocalEmulatorDeviceHandle,
    glasses: StudioLocalEmulatorDeviceHandle,
    mac: String,
    action: String,
  ): Boolean {
    if (glasses.isBusy()) return false
    return try {
      logger.debug("$action: phone=${phone.id}, glasses=${glasses.id}")
      phone.addPairedGlasses(glasses.id, mac)
      if (!glasses.isBusy()) {
        glasses.updatePairedPhone(phone)
      }
      true
    } catch (e: Exception) {
      e.throwIfCancellation()
      logger.warn("$action failed for ${glasses.id} on ${phone.id}", e)
      false
    }
  }

  private fun prunePhoneLinkage(
    phone: StudioLocalEmulatorDeviceHandle,
    glassesId: DeviceId,
    targetGlasses: StudioLocalEmulatorDeviceHandle,
  ): Boolean {
    if (targetGlasses.isBusy()) return false
    return try {
      phone.removePairedGlasses(glassesId)
      if (!targetGlasses.isBusy() && targetGlasses.state.properties.pairedPhoneId == phone.id) {
        targetGlasses.updatePairedPhone(null)
      }
      true
    } catch (e: Exception) {
      e.throwIfCancellation()
      logger.warn("Failed to prune stale linkage for glasses $glassesId on phone ${phone.id}", e)
      false
    }
  }

  private fun pruneDeletedGlasses(phone: StudioLocalEmulatorDeviceHandle, glassesId: DeviceId): Boolean =
    try {
      phone.removePairedGlasses(glassesId)
      logger.info("Pruned references to deleted glasses $glassesId from phone ${phone.id}")
      GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.ORPHANED_PAIRING_PURGED)
      true
    } catch (e: Exception) {
      e.throwIfCancellation()
      logger.warn("Failed to prune references to deleted glasses $glassesId from phone ${phone.id}", e)
      false
    }

  private fun reconcileGlassesPairings(
    runningGlasses: List<StudioLocalEmulatorDeviceHandle>,
    devicesById: Map<DeviceId, StudioLocalEmulatorDeviceHandle>,
  ): Boolean {
    var anyChanges = false
    for (handle in runningGlasses) {
      if (handle.isBusy()) continue
      val pairedPhoneId = handle.state.properties.pairedPhoneId ?: continue
      val targetPhone = devicesById[pairedPhoneId]
      if (targetPhone != null && targetPhone.state.isTransitioning) continue
      if (targetPhone == null || targetPhone.state.properties.pairedGlassesInfos.none { it.id == handle.id }) {
        // Target phone was deleted or wiped (no longer lists this glasses), prune it
        try {
          handle.updatePairedPhone(null)
          logger.info("Pruned references to deleted/wiped phone $pairedPhoneId from glasses ${handle.id}")
          anyChanges = true
        } catch (e: Exception) {
          e.throwIfCancellation()
          logger.warn("Failed to prune references to deleted/wiped phone $pairedPhoneId from glasses ${handle.id}", e)
        }
      }
    }
    return anyChanges
  }

  private suspend fun <T> probeAdb(
    glasses: StudioLocalEmulatorDeviceHandle,
    failureMessage: String? = null,
    block: suspend () -> T,
  ): T? {
    if (glasses.isBusy()) return null
    val result =
      try {
        withTimeoutOrNull(2000L) { block() }
      } catch (e: Exception) {
        e.throwIfCancellation()
        if (failureMessage != null) logger.warn(failureMessage, e)
        null
      }
    return result?.takeUnless { glasses.isBusy() }
  }

  private fun StudioLocalEmulatorDeviceHandle.isBusy(): Boolean =
    state.isTransitioning || service<GlassesPairingLockService>().isUnpairing(id)

  fun triggerReconcile() {
    triggerChannel.trySend(Unit)
  }
}

internal interface AdbProber {
  suspend fun getBluetoothAddress(glasses: DeviceHandle): String?

  suspend fun checkBondState(phone: DeviceHandle, mac: String): DeviceTrulyBonded

  suspend fun getPairedDeviceCount(device: DeviceHandle): Int? = null
}

private class DefaultAdbProber(private val project: Project, private val aiGlassesPairingFactory: (AdbSession) -> AiGlassesPairing) :
  AdbProber {
  override suspend fun getBluetoothAddress(glasses: DeviceHandle): String? {
    val connectedDevice = glasses.state.connectedDevice ?: return null
    val adbSession = AdbLibService.getSession(project)
    val pairing = aiGlassesPairingFactory(adbSession)
    return with(pairing) { connectedDevice.getBluetoothAddress() }
  }

  override suspend fun checkBondState(phone: DeviceHandle, mac: String): DeviceTrulyBonded {
    val connectedDevice = phone.state.connectedDevice ?: return DeviceTrulyBonded.UNKNOWN
    val adbSession = AdbLibService.getSession(project)
    val pairing = aiGlassesPairingFactory(adbSession)
    val result = with(pairing) { connectedDevice.checkBondState(mac) }
    return DeviceTrulyBonded.fromString(result)
  }

  override suspend fun getPairedDeviceCount(device: DeviceHandle): Int? {
    val connectedDevice = device.state.connectedDevice ?: return null
    val adbSession = AdbLibService.getSession(project)
    val pairing = aiGlassesPairingFactory(adbSession)
    return with(pairing) { connectedDevice.getPairedBluetoothDeviceCount() }
  }
}
