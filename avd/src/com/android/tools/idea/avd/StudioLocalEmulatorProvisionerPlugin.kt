/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.avd

import com.android.adblib.ConnectedDevice
import com.android.adblib.tools.aiglasses.AiGlassesPairing
import com.android.adblib.utils.createChildScope
import com.android.annotations.concurrency.UiThread
import com.android.repository.api.RepoManager
import com.android.sdklib.deviceprovisioner.ActivationAction
import com.android.sdklib.deviceprovisioner.AvdDeviceError
import com.android.sdklib.deviceprovisioner.AvdScanner
import com.android.sdklib.deviceprovisioner.BootSnapshotAction
import com.android.sdklib.deviceprovisioner.ColdBootAction
import com.android.sdklib.deviceprovisioner.CreateDeviceAction
import com.android.sdklib.deviceprovisioner.DeactivationAction
import com.android.sdklib.deviceprovisioner.DeviceAction
import com.android.sdklib.deviceprovisioner.DeviceActionDisabledException
import com.android.sdklib.deviceprovisioner.DeviceActionException
import com.android.sdklib.deviceprovisioner.DeviceError
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceProperties
import com.android.sdklib.deviceprovisioner.DeviceProvisionerPlugin
import com.android.sdklib.deviceprovisioner.DeviceState
import com.android.sdklib.deviceprovisioner.DeviceState.Connected
import com.android.sdklib.deviceprovisioner.DeviceState.Disconnected
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.sdklib.deviceprovisioner.Extension
import com.android.sdklib.deviceprovisioner.GlassesPairableDeviceHandle
import com.android.sdklib.deviceprovisioner.LocalEmulatorDeviceHandle
import com.android.sdklib.deviceprovisioner.LocalEmulatorProperties
import com.android.sdklib.deviceprovisioner.LocalEmulatorProvisionerPlugin
import com.android.sdklib.deviceprovisioner.LocalEmulatorSnapshot
import com.android.sdklib.deviceprovisioner.LocalEmulatorSnapshotReader
import com.android.sdklib.deviceprovisioner.Snapshot
import com.android.sdklib.deviceprovisioner.awaitReady
import com.android.sdklib.deviceprovisioner.pairWithNestedState
import com.android.sdklib.internal.avd.AvdInfo
import com.android.sdklib.internal.avd.AvdInfo.AvdStatus
import com.android.sdklib.internal.avd.BootMode
import com.android.sdklib.internal.avd.BootSnapshot
import com.android.sdklib.internal.avd.ColdBoot
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.idea.avd.EditVirtualDeviceDialog.Mode
import com.android.tools.idea.avd.glassespairing.DeviceTrulyBonded
import com.android.tools.idea.avd.glassespairing.GlassesPairingLockService
import com.android.tools.idea.avd.glassespairing.GlassesPairingResult
import com.android.tools.idea.avd.glassespairing.GlassesPairingUsageTracker
import com.android.tools.idea.avd.glassespairing.GlassesPairingWizard
import com.android.tools.idea.avd.glassespairing.userInvolvementRequired
import com.android.tools.idea.avdmanager.AccelerationErrorCode
import com.android.tools.idea.avdmanager.AccelerationErrorSolution
import com.android.tools.idea.avdmanager.AvdManagerConnection
import com.android.tools.idea.avdmanager.RunningAvdTracker
import com.android.tools.idea.avdmanager.checkAcceleration
import com.android.tools.idea.deviceprovisioner.ActivatableDeviceHandle
import com.android.tools.idea.deviceprovisioner.DeletableDeviceHandle
import com.android.tools.idea.deviceprovisioner.DuplicatableDeviceHandle
import com.android.tools.idea.deviceprovisioner.EditableDeviceHandle
import com.android.tools.idea.deviceprovisioner.GlassesInteractivePairableDeviceHandle
import com.android.tools.idea.deviceprovisioner.NotificationBanner
import com.android.tools.idea.deviceprovisioner.NotificationBannersExtension
import com.android.tools.idea.deviceprovisioner.RepairableDeviceHandle
import com.android.tools.idea.deviceprovisioner.ShowableOnDiskDeviceHandle
import com.android.tools.idea.deviceprovisioner.StudioDefaultDeviceActionPresentation
import com.android.tools.idea.deviceprovisioner.WipeableDeviceHandle
import com.android.tools.idea.deviceprovisioner.runCatchingDeviceActionException
import com.android.tools.idea.progress.StudioLoggerProgressIndicator
import com.android.tools.idea.sdk.AndroidSdks
import com.android.tools.idea.sdk.IdeSdks
import com.android.tools.idea.sdk.SdkDownloadState
import com.android.tools.idea.sdk.SdkDownloadTracker
import com.android.tools.idea.sdk.wizard.SdkQuickfixUtils
import com.android.utils.throwIfCancellation
import com.google.wireless.android.sdk.stats.GlassesPairingEvent
import com.intellij.icons.AllIcons
import com.intellij.ide.actions.RevealFileAction
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DoNotAskOption
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.ide.progress.BackgroundTaskOwner
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.util.progress.reportProgressScope
import com.intellij.platform.util.progress.withProgressText
import com.intellij.ui.EditorNotificationPanel
import icons.StudioIcons
import java.awt.Component
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting

private val STOP_WAIT_TIMEOUT = 30.seconds
private val BOND_PROBE_TIMEOUT = 2.seconds
private val PHONE_UNPAIR_TIMEOUT = 10.seconds

// Serializes paired-device user-settings.ini read-modify-write calls across handles and GlassesPairingStateManager.
private val pairedSettingsLock = Any()

class StudioLocalEmulatorProvisionerPlugin(
  val scope: CoroutineScope,
  val basePlugin: LocalEmulatorProvisionerPlugin,
  val project: Project?,
  val avdScanner: AvdScanner,
  val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val sdkHandlerProvider: () -> AndroidSdkHandler = { AndroidSdks.getInstance().tryToChooseSdkHandler() },
  private val accelerationCheck: (AndroidSdkHandler) -> AccelerationErrorCode = ::checkAcceleration,
  private val sdkChanges: StateFlow<Long> = service<LocalEmulatorSdkChangeService>().sdkChanges,
) : DeviceProvisionerPlugin by basePlugin {
  private val accelerationError = MutableStateFlow(AccelerationErrorCode.ALREADY_INSTALLED)
  private val accelerationRefreshRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  override fun <T : Extension> extension(extensionClass: Class<T>): T? {
    return if (extensionClass == NotificationBannersExtension::class.java) {
      @Suppress("UNCHECKED_CAST") NotificationBannersExtension(notificationBanners) as T
    } else {
      null
    }
  }

  suspend fun refreshDevices() {
    avdScanner.rescan()
  }

  private val _devices = MutableStateFlow<List<StudioLocalEmulatorDeviceHandle>>(emptyList())
  override val devices: StateFlow<List<StudioLocalEmulatorDeviceHandle>> = _devices.asStateFlow()

  @VisibleForTesting
  internal val pairedGlassesIdsFlow: StateFlow<Set<DeviceId>> =
    basePlugin.devices
      .pairWithNestedState { handle ->
        handle.stateFlow.map { pairedGlassesIds(handle.id, it.properties) }.distinctUntilChanged()
      }
      .map { entries -> buildSet { for ((_, ids) in entries) addAll(ids) } }
      .stateIn(
        scope,
        SharingStarted.Eagerly,
        buildSet { for (handle in basePlugin.devices.value) addAll(pairedGlassesIds(handle.id, handle.state.properties)) },
      )

  init {
    scope.launch {
      val handles = mutableMapOf<LocalEmulatorDeviceHandle, StudioLocalEmulatorDeviceHandle>()
      basePlugin.devices.collect { baseHandles ->
        val wrappedHandles = mutableListOf<StudioLocalEmulatorDeviceHandle>()
        for (baseHandle in baseHandles) {
          wrappedHandles.add(
            handles.computeIfAbsent(baseHandle as LocalEmulatorDeviceHandle) {
              StudioLocalEmulatorDeviceHandle(project, baseHandle, devices, pairedGlassesIdsFlow, ioDispatcher)
            }
          )
        }
        handles.keys.retainAll(baseHandles.toSet())
        _devices.value = wrappedHandles.toList()
      }
    }
  }

  private val notificationBanners: StateFlow<List<NotificationBanner>> =
    combine(devices.map { it.isNotEmpty() }.distinctUntilChanged(), accelerationError) { hasDevices, accelError ->
        if (!hasDevices || accelError == AccelerationErrorCode.ALREADY_INSTALLED) emptyList()
        else listOf(EmulatorCheckResultBanner(accelError, project, ::refreshAccelerationCheck))
      }
      .stateIn(scope, SharingStarted.Eagerly, emptyList())

  override val createDeviceAction =
    object : CreateDeviceAction {
      override val presentation =
        MutableStateFlow(StudioDefaultDeviceActionPresentation.fromContext().copy(label = "Create Virtual Device")).asStateFlow()

      override suspend fun create(parent: Component?) {
        if (showAddDeviceDialog(project, parent) != null) {
          refreshDevices()
        }
      }
    }

  init {
    observeAccelerationError()
  }

  private fun observeAccelerationError() {
    scope.launch(ioDispatcher) {
      sdkChanges
        .map { sdkHandlerProvider() }
        .distinctUntilChanged()
        .collectLatest { sdkHandler ->
          merge(sdkHandler.accelerationCheckTriggers(), accelerationRefreshRequests).conflate().collect {
            accelerationError.value = accelerationCheck(sdkHandler)
          }
        }
    }
  }

  private fun refreshAccelerationCheck() {
    accelerationRefreshRequests.tryEmit(Unit)
  }

  private fun AndroidSdkHandler.accelerationCheckTriggers(): Flow<Unit> {
    if (location == null) return flowOf(Unit)
    return callbackFlow {
      val progress = StudioLoggerProgressIndicator(StudioLocalEmulatorProvisionerPlugin::class.java)
      val repoManager = getRepoManagerAndLoadSynchronously(progress)
      val listener = RepoManager.RepoLoadedListener { trySend(Unit) }
      repoManager.addLocalChangeListener(listener)
      trySend(Unit)
      awaitClose { repoManager.removeLocalChangeListener(listener) }
    }
  }

  private data class EmulatorCheckResultBanner(
    private val accelError: AccelerationErrorCode,
    private val project: Project?,
    private val onFixComplete: () -> Unit,
  ) : NotificationBanner {
    @UiThread
    override fun createPanel(): EditorNotificationPanel =
      EditorNotificationPanel(EditorNotificationPanel.Status.Error).apply {
        text = "<html>" + accelError.problem + "</html>"
        icon(StudioIcons.Common.ERROR)
        createActionLabel(accelError.solution.description) {
          AccelerationErrorSolution.getActionForFix(accelError, project, onFixComplete, null).run()
        }
      }
  }

  companion object {
    /** Returns glasses IDs paired according to [deviceId]'s AVD settings (either deviceId itself or its paired glasses). */
    @VisibleForTesting
    internal fun pairedGlassesIds(deviceId: DeviceId, properties: DeviceProperties): Set<DeviceId> {
      if (properties.pairedGlassesInfos.isEmpty()) {
        return if (properties.pairedPhoneId != null) setOf(deviceId) else emptySet()
      }
      return buildSet {
        if (properties.pairedPhoneId != null) add(deviceId)
        for (glassesInfo in properties.pairedGlassesInfos) {
          if (glassesInfo.id != deviceId) add(glassesInfo.id)
        }
      }
    }
  }
}

@Service(Service.Level.APP)
internal class LocalEmulatorSdkChangeService {
  private val _sdkChanges = MutableStateFlow(0L)
  val sdkChanges: StateFlow<Long> = _sdkChanges.asStateFlow()

  fun onSdkPathChanged() {
    _sdkChanges.update { it + 1 }
  }
}

class LocalEmulatorSdkEventListener : IdeSdks.AndroidSdkEventListener {
  override fun afterSdkPathChange(sdkPath: File, project: Project) {
    ApplicationManager.getApplication().serviceIfCreated<LocalEmulatorSdkChangeService>()?.onSdkPathChanged()
  }
}

class StudioLocalEmulatorDeviceHandle(
  private val project: Project?,
  private val baseDeviceHandle: LocalEmulatorDeviceHandle,
  private val deviceHandleFlow: StateFlow<List<StudioLocalEmulatorDeviceHandle>>,
  private val pairedGlassesIdsFlow: StateFlow<Set<DeviceId>>,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val edtDispatcher: CoroutineContext = Dispatchers.EDT,
) :
  GlassesPairableDeviceHandle by baseDeviceHandle,
  GlassesInteractivePairableDeviceHandle,
  ActivatableDeviceHandle,
  EditableDeviceHandle,
  DuplicatableDeviceHandle,
  ShowableOnDiskDeviceHandle,
  WipeableDeviceHandle,
  DeletableDeviceHandle,
  RepairableDeviceHandle {

  private val avdInfo by baseDeviceHandle::avdInfo
  private val onDiskAvdInfo by baseDeviceHandle::onDiskAvdInfo

  private val downloadTracker
    get() = SdkDownloadTracker.instance

  @Volatile private var stopWaitTimeout: Duration = STOP_WAIT_TIMEOUT
  @Volatile private var bondProbeTimeout: Duration = BOND_PROBE_TIMEOUT
  @Volatile private var phoneUnpairTimeout: Duration = PHONE_UNPAIR_TIMEOUT

  @TestOnly
  internal fun setUnpairTimeoutsForTest(
    stopWaitTimeout: Duration = this.stopWaitTimeout,
    bondProbeTimeout: Duration = this.bondProbeTimeout,
    phoneUnpairTimeout: Duration = this.phoneUnpairTimeout,
  ) {
    this.stopWaitTimeout = stopWaitTimeout
    this.bondProbeTimeout = bondProbeTimeout
    this.phoneUnpairTimeout = phoneUnpairTimeout
  }

  private val lockService
    get() = service<GlassesPairingLockService>()

  private val isUnpairingActive: Boolean
    get() = lockService.isUnpairing(id)

  private val isUnpairingFlow: Flow<Boolean> = lockService.unpairingDevices.map { id in it }.distinctUntilChanged()

  private val isPairedFlow: Flow<Boolean> = pairedGlassesIdsFlow.map { id in it }.distinctUntilChanged()

  private fun currentDeviceState(): DeviceState =
    computeDeviceState(baseDeviceHandle.state, downloadTracker.downloadStates.value, isUnpairingActive)

  override val stateFlow: StateFlow<DeviceState> =
    combine(baseDeviceHandle.stateFlow, downloadTracker.downloadStates, isUnpairingFlow, ::computeDeviceState)
      .stateIn(scope, SharingStarted.Eagerly, currentDeviceState())

  private fun computeDeviceState(
    baseState: DeviceState,
    downloadStates: Map<String, SdkDownloadState>,
    unpairing: Boolean,
  ): DeviceState =
    when {
      unpairing ->
        when (baseState) {
          is Disconnected -> baseState.copy(isTransitioning = true, status = "Unpairing...")
          is Connected -> baseState.copy(isTransitioning = true, isReady = false, status = "Unpairing...")
        }
      baseState is Disconnected -> {
        val path = AvdManagerConnection.getRequiredSystemImagePath(avdInfo)
        val downloadState = path?.let { downloadStates[it] }
        if (downloadState is SdkDownloadState.InProgress) {
          baseState.copy(isTransitioning = true, status = downloadState.systemImageMessage())
        } else {
          baseState
        }
      }
      else -> baseState
    }

  // This override is necessary to avoid delegating to baseDeviceHandle
  override val state: DeviceState
    get() = stateFlow.value

  // Do not cache this; getDefaultAvdManagerConnection() changes when the local SDK path changes.
  private val avdManagerConnection
    get() = AvdManagerConnection.getDefaultAvdManagerConnection()

  private val runningAvdTracker
    get() = RunningAvdTracker.getInstance()

  private val logger: Logger
    get() = thisLogger()

  private suspend fun refreshDevices() {
    baseDeviceHandle.avdScanner.rescan()
  }

  // Returning GlassesPairingResult instead of just the device handle allows
  // propagating the MAC address back to avoid race conditions.
  internal var wizardProvider:
    suspend (Component?, Project?, Flow<List<DeviceHandle>>, DeviceHandle?, DeviceHandle?) -> GlassesPairingResult? =
    GlassesPairingWizard::show

  override fun addPairedGlasses(glassesId: DeviceId, mac: String?) =
    synchronized(pairedSettingsLock) { baseDeviceHandle.addPairedGlasses(glassesId, mac) }

  override fun removePairedGlasses(glassesId: DeviceId) =
    synchronized(pairedSettingsLock) { baseDeviceHandle.removePairedGlasses(glassesId) }

  override fun updatePairedPhone(phoneHandle: GlassesPairableDeviceHandle?) =
    synchronized(pairedSettingsLock) { baseDeviceHandle.updatePairedPhone(phoneHandle) }

  override fun clearPairedGlasses() = synchronized(pairedSettingsLock) { baseDeviceHandle.clearPairedGlasses() }

  internal fun refreshDevicesAsync() {
    baseDeviceHandle.avdScanner.rescanAsync()
  }

  private val defaultPresentation: DeviceAction.DefaultPresentation = StudioDefaultDeviceActionPresentation

  private val isWaitingForSystemImage = AtomicBoolean(false)

  override suspend fun activate(
    project: Project?,
    forceLaunchInToolWindow: Boolean,
    bootMode: BootMode?,
  ) {
    if (isUnpairingActive) {
      throw DeviceActionException("Unable to launch ${state.properties.title}: unpair is in progress.")
    }
    val effectiveProject = project ?: this.project
    awaitSystemImageDownloadIfNeeded(effectiveProject)
    if (isUnpairingActive) {
      throw DeviceActionException("Unable to launch ${state.properties.title}: unpair is in progress.")
    }
    // Compute from live inputs so activating right after unpairGlasses() finishes
    // does not observe stale stateIn emissions on stateFlow or activationAction.presentation.
    val currentState = currentDeviceState()
    val activationPresentation = defaultPresentation.activationAction.forActivatableState(currentState)
    if (!activationPresentation.enabled) {
      val reason = activationPresentation.detail?.let { ": $it" } ?: "."
      throw DeviceActionException("Unable to launch ${currentState.properties.title}$reason")
    }
    val resolvedBootMode = bootMode ?: BootMode.fromProperties(avdInfo.properties)
    avdManagerConnection.checkAvdPreLaunch(effectiveProject, avdInfo)

    // Create a scope that can outlive this method, but will terminate when either launch is aborted, completed, or the progress completes.
    val launchProgressScope = effectiveProject?.let { scope.createChildScope() }
    suspend fun activateSelf() {
      try {
        launchProgressScope?.launch {
          withBackgroundProgress(effectiveProject, "Launching emulator") {
            reportProgressScope(80) { reporter ->
              withProgressText("Starting ${currentState.properties.title}...") {
                repeat(80) { reporter.itemStep { delay(100) } }
              }
            }
          }
          launchProgressScope.cancel()
        }
        baseDeviceHandle.activate {
          startAvd(effectiveProject, avdInfo, forceLaunchInToolWindow, resolvedBootMode)
        }
        launchProgressScope?.launch {
          baseDeviceHandle.stateFlow.first { !it.isTransitioning || it.isReady || it.status == "Shutting down" }
          launchProgressScope.cancel()
        }
      } catch (t: Throwable) {
        launchProgressScope?.cancel()
        throw t
      }
    }

    // If we have a companion phone, launch it in parallel when we launch.
    val companionHandle = currentState.properties.pairedPhoneId?.let { phoneId -> deviceHandleFlow.value.find { it.id == phoneId } }
    if (companionHandle != null && companionHandle.activationAction.presentation.value.enabled) {
      coroutineScope {
        launch { activateSelf() }
        launch {
          runCatchingDeviceActionException(effectiveProject, companionHandle.state.properties.title) {
            companionHandle.activate(effectiveProject, forceLaunchInToolWindow)
          }
        }
      }
    } else {
      activateSelf()
    }

    if (currentState.properties.deviceType == DeviceType.AI_GLASSES && currentState.properties.pairedPhoneId == null) {
      scope.launch {
        val state =
          try {
            withTimeoutOrNull(2.minutes) { awaitReady() }
          } catch (_: DeviceActionException) {
            null
          } ?: return@launch
        if (state.connectedDevice.isUnpaired()) {
          launchAutomaticGlassesPairing()
        }
      }
    }
  }

  /**
   * If this AVD is stopped with [AvdStatus.ERROR_IMAGE_MISSING] while its required system image is actively being downloaded, suspends
   * until the download finishes and refreshes AVD state before proceeding.
   */
  private suspend fun awaitSystemImageDownloadIfNeeded(effectiveProject: Project?) {
    if (!baseDeviceHandle.state.isStopped() || avdInfo.status != AvdStatus.ERROR_IMAGE_MISSING) {
      return
    }
    val requiredImagePath = AvdManagerConnection.getRequiredSystemImagePath(avdInfo) ?: return
    if (downloadTracker.downloadStates.value[requiredImagePath] !is SdkDownloadState.InProgress) {
      return
    }

    if (!isWaitingForSystemImage.compareAndSet(false, true)) {
      throw DeviceActionDisabledException("${state.properties.title} is already waiting for system image download.")
    }
    try {
      val taskOwner = effectiveProject?.let(BackgroundTaskOwner::project) ?: BackgroundTaskOwner.allFrames()
      val downloadState =
        withBackgroundProgress(taskOwner, "Waiting for system image for ${state.properties.title}...") {
          downloadTracker.downloadStates.map { it[requiredImagePath] }.first { it !is SdkDownloadState.InProgress }
        }

      if (downloadState != SdkDownloadState.Completed) {
        throw DeviceActionException("Failed to download system image for ${state.properties.title}.")
      }

      val missingImageMessage =
        (baseDeviceHandle.state.error as? AvdDeviceError)?.takeIf { it.status == AvdStatus.ERROR_IMAGE_MISSING }?.message
      withContext(ioDispatcher) { refreshDevices() }
      withTimeoutOrNull(5.seconds) {
        activationAction.presentation.first { presentation ->
          presentation.enabled ||
            !baseDeviceHandle.state.isStopped() ||
            (missingImageMessage != null && presentation.detail != null && presentation.detail != missingImageMessage)
        }
      }
    } finally {
      isWaitingForSystemImage.set(false)
    }
  }

  private suspend fun ConnectedDevice.isUnpaired(): Boolean =
    with(AiGlassesPairing(session)) {
      try {
        getPairedBluetoothDeviceCount() == 0
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        logger.warn("Failed to get paired Bluetooth device count", e)
        false
      }
    }

  private suspend fun startAvd(
    project: Project?,
    avdInfo: AvdInfo,
    forceLaunchInToolWindow: Boolean,
    bootMode: BootMode,
  ): Process =
    // Note: the original DeviceManager does this in UI thread, but this may call
    // @Slow methods so switch
    withContext(Dispatchers.Default) {
      avdManagerConnection.startAvdProcess(project, avdInfo, forceLaunchInToolWindow, bootMode)
    }

  override val activationAction =
    object : ActivationAction {
      override val presentation = defaultPresentation.fromContext().enabledIfActivatable()

      override suspend fun activate() {
        this@StudioLocalEmulatorDeviceHandle.activate(bootMode = null)
      }
    }

  override val coldBootAction =
    object : ColdBootAction {
      override val presentation = defaultPresentation.fromContext().enabledIfActivatable()

      override suspend fun activate() {
        activate(bootMode = ColdBoot)
      }
    }

  override val bootSnapshotAction = LocalEmulatorBootSnapshotAction()

  inner class LocalEmulatorBootSnapshotAction : BootSnapshotAction {

    override val presentation = defaultPresentation.fromContext().enabledIfActivatable()

    override suspend fun snapshots(): List<LocalEmulatorSnapshot> =
      withContext(ioDispatcher) { LocalEmulatorSnapshotReader(logger::warn).readSnapshots(avdInfo.dataFolderPath.resolve("snapshots")) }

    override suspend fun activate(snapshot: Snapshot) {
      val snapshotName = (snapshot as LocalEmulatorSnapshot).path.fileName.toString()
      activate(bootMode = BootSnapshot(snapshotName))
    }
  }

  private suspend fun deactivateDevice() {
    baseDeviceHandle.deactivate {
      baseDeviceHandle.emulatorConsole?.let {
        try {
          it.kill()
          runningAvdTracker.shuttingDown(avdInfo.dataFolderPath)
          return@deactivate
        } catch (e: IOException) {
          // Connection to emulator console is closed, possibly due to a harmless race condition.
          logger.debug("Failed to shutdown via emulator console; falling back to AvdManager", e)
        }
      }
      withContext(Dispatchers.Default) { avdManagerConnection.stopAvd(avdInfo) }
    }
  }

  override val deactivationAction: DeactivationAction =
    object : DeactivationAction {
      // We could check this with AvdManagerConnection.isAvdRunning, but that's expensive, and if
      // it's not running we should see it from ADB anyway
      override val presentation = defaultPresentation.fromContext().enabledIf { it is Connected && !it.isTransitioning }

      /** Attempts to stop the AVD. We can either use the emulator console or AvdManager (which uses a shell command to kill the process) */
      override suspend fun deactivate() {
        if (isUnpairingActive) {
          throw DeviceActionException("Unable to stop ${state.properties.title}: unpair is in progress.")
        }
        deactivateDevice()
      }
    }

  override fun edit(project: Project?, parent: Component?) {
    if (EditVirtualDeviceDialog.show(project, parent, onDiskAvdInfo, Mode.EDIT)) {
      refreshDevicesAsync()
    }
  }

  override val repairPresentation: StateFlow<DeviceAction.Presentation> =
    combine(stateFlow, downloadTracker.downloadStates) { deviceState, downloadStates ->
        val path = AvdManagerConnection.getRequiredSystemImagePath(avdInfo)
        val downloadState = path?.let { downloadStates[it] }
        val isDownloading = downloadState is SdkDownloadState.InProgress
        val isMissing = (deviceState.error as? AvdDeviceError)?.status == AvdStatus.ERROR_IMAGE_MISSING
        DeviceAction.Presentation(
          label = if (isDownloading) "Downloading system image" else "Download system image",
          icon = AllIcons.Actions.Download,
          enabled = isMissing && !isDownloading,
        )
      }
      .stateIn(
        scope,
        SharingStarted.Eagerly,
        DeviceAction.Presentation(label = "Download system image", icon = AllIcons.Actions.Download, enabled = false),
      )

  override suspend fun repair(project: Project?) {
    val effectiveProject = project ?: this.project
    val path = AvdManagerConnection.getRequiredSystemImagePath(avdInfo) ?: return
    // The SDK Quickfix dialog presents the license agreements, the download progress and any errors. If the user sends it to the
    // background, the install keeps running and keeps reporting its progress on the device.
    withContext(edtDispatcher + ModalityState.any().asContextElement()) {
      SdkQuickfixUtils.downloadPackages(effectiveProject, listOf(path), backgroundable = true)
    }
    refreshDevices()
  }

  override fun show() {
    RevealFileAction.openDirectory(avdInfo.dataFolderPath)
  }

  override fun isDuplicateEnabled(): Boolean = !isUnpairingActive && state.isStopped()

  override fun duplicate(project: Project?, parent: Component?) {
    if (!isDuplicateEnabled()) return
    EditVirtualDeviceDialog.show(project, parent, onDiskAvdInfo, Mode.DUPLICATE)
    refreshDevicesAsync()
  }

  override fun isWipeDataEnabled(): Boolean = !isUnpairingActive && state.isStopped()

  override suspend fun wipeData(project: Project?) {
    val effectiveProject = project ?: this.project
    if (isUnpairingActive) {
      throw DeviceActionException("Unable to wipe data on ${state.properties.title}: unpair is in progress.")
    }
    withContext(ioDispatcher) {
      val hasCompanions = hasPairedCompanions()
      if (avdManagerConnection.wipeUserData(avdInfo)) {
        if (hasCompanions) {
          GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.CASCADING_WIPE_INITIATED)
        }
        // Clean up companions before clearing local state
        unpairFromCompanions()

        updatePairedPhone(null)
        clearPairedGlasses()
      } else {
        withContext(edtDispatcher) {
          Messages.showErrorDialog(
            effectiveProject,
            "Failed to wipe data. Please check that the emulator and its files are not in use and try again.",
            "Wipe Data Error",
          )
        }
      }
    }
  }

  override fun isDeleteEnabled() = !isUnpairingActive && state.isStopped()

  override suspend fun delete(project: Project?) {
    if (isUnpairingActive) {
      throw DeviceActionException("Unable to delete ${state.properties.title}: unpair is in progress.")
    }
    withContext(ioDispatcher) {
      val hasCompanions = hasPairedCompanions()
      if (avdManagerConnection.deleteAvd(avdInfo)) {
        if (hasCompanions) {
          GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.CASCADING_WIPE_INITIATED)
        }
        unpairFromCompanions()
      } else {
        withContext(edtDispatcher) {
          if (
            MessageDialogBuilder.okCancel(
                "Could Not Delete All AVD Files",
                "There may be additional files remaining in the AVD directory. To fully delete " +
                  "the AVD, open the directory and manually delete the files.",
              )
              .yesText("Open Directory")
              .noText("OK")
              .icon(Messages.getInformationIcon())
              .ask(project)
          ) {
            show()
          }
        }
      }
      refreshDevices()
    }
  }

  private fun pairedPhones(): List<StudioLocalEmulatorDeviceHandle> {
    val glassesId = id
    val pairedPhoneId = state.properties.pairedPhoneId
    return deviceHandleFlow.value.filter { phone ->
      phone.id != glassesId && (phone.id == pairedPhoneId || phone.state.properties.pairedGlassesInfos.any { it.id == glassesId })
    }
  }

  private fun pairedGlasses(): List<StudioLocalEmulatorDeviceHandle> {
    val phoneId = id
    return deviceHandleFlow.value.filter { glasses ->
      glasses.id != phoneId && glasses.state.properties.pairedPhoneId == phoneId
    }
  }

  private fun cachedGlassesMac(phones: List<StudioLocalEmulatorDeviceHandle>): String? {
    val glassesId = id
    return phones.firstNotNullOfOrNull { phone ->
      phone.state.properties.pairedGlassesInfos.find { it.id == glassesId }?.mac?.trim()?.ifBlank { null }
    }
  }

  private fun hasPairedCompanions(): Boolean {
    val properties = state.properties
    return properties.pairedPhoneId != null ||
      properties.pairedGlassesInfos.isNotEmpty() ||
      (if (properties.deviceType == DeviceType.AI_GLASSES) pairedPhones() else pairedGlasses()).isNotEmpty()
  }

  private fun removeGlassesFromPhones(phones: List<StudioLocalEmulatorDeviceHandle>): String? {
    val glassesId = id
    var failedTitle: String? = null
    for (phoneHandle in phones) {
      try {
        phoneHandle.removePairedGlasses(glassesId)
      } catch (e: Exception) {
        e.throwIfCancellation()
        logger.warn("Failed to clear pairing configuration on ${phoneHandle.state.properties.title} for $glassesId", e)
        if (failedTitle == null) failedTitle = phoneHandle.state.properties.title
      }
    }
    return failedTitle
  }

  private fun unpairFromCompanions() {
    val properties = state.properties
    val deviceId = id
    logger.info("Unpairing companions for device $deviceId")
    if (properties.deviceType == DeviceType.AI_GLASSES) {
      removeGlassesFromPhones(pairedPhones())
    } else {
      for (glassesHandle in pairedGlasses()) {
        if (glassesHandle.isUnpairingActive) continue
        try {
          glassesHandle.updatePairedPhone(null)
        } catch (e: Exception) {
          e.throwIfCancellation()
          logger.warn("Failed to unpair companion glasses ${glassesHandle.id} from $deviceId", e)
        }
      }
    }
  }

  private val aiGlassesAutoPairingDisabledPropertyKey
    get() = "ai.glasses.auto.pairing.disabled.$id"

  suspend fun launchAutomaticGlassesPairing() {
    if (PropertiesComponent.getInstance().isTrueValue(aiGlassesAutoPairingDisabledPropertyKey)) return
    val lockService = service<GlassesPairingLockService>()
    if (lockService.isWizardOpen.value || isUnpairingActive) return

    withContext(edtDispatcher) {
      if (lockService.isWizardOpen.value || isUnpairingActive) return@withContext
      val parent = WindowManager.getInstance().suggestParentWindow(project)
      while (!pairGlasses(parent, project)) {
        if (isUnpairingActive || confirmPairingWizardCancellation()) break
      }
    }
  }

  private fun confirmPairingWizardCancellation(): Boolean =
    MessageDialogBuilder.okCancel(
        "Quit Glasses emulator pairing assistant",
        "Stop pairing assistant?\n\nYou can launch the pairing assistant again from the glasses emulator's overflow menu in Device Manager.",
      )
      .yesText("Quit Pairing Assistant")
      .doNotAsk(
        object : DoNotAskOption.Adapter() {
          override fun getDoNotShowMessage() = "Do not auto-launch pairing assistant again for this device"

          override fun isSelectedByDefault() = false

          override fun rememberChoice(isSelected: Boolean, exitCode: Int) {
            PropertiesComponent.getInstance().setValue(aiGlassesAutoPairingDisabledPropertyKey, isSelected)
          }
        }
      )
      .ask(project)

  private fun computePairGlassesEnabled(deviceState: DeviceState, isWizardOpen: Boolean, isUnpairing: Boolean): Boolean =
    !isUnpairing &&
      !isWizardOpen &&
      when (val properties = deviceState.properties) {
        is LocalEmulatorProperties ->
          properties.deviceType == DeviceType.AI_GLASSES ||
            (properties.deviceType == DeviceType.HANDHELD && properties.isAiGlassesCompatible)
        else -> false
      }

  override val isPairGlassesEnabled: StateFlow<Boolean> =
    combine(stateFlow, lockService.isWizardOpen, isUnpairingFlow, ::computePairGlassesEnabled)
      .stateIn(scope, SharingStarted.Eagerly, computePairGlassesEnabled(state, lockService.isWizardOpen.value, isUnpairingActive))

  override suspend fun pairGlasses(parent: Component?, project: Project?): Boolean {
    if (isUnpairingActive) return false
    val isGlasses = state.properties.deviceType == DeviceType.AI_GLASSES
    val glassesParam = if (isGlasses) this else null
    val phoneParam = if (isGlasses) null else this
    logger.info("User initiated Glasses Pairing Wizard for $id")
    val result = withContext(edtDispatcher) { wizardProvider(parent, project, deviceHandleFlow, glassesParam, phoneParam) }

    if (result != null) {
      val pairedPhone = result.phone as? StudioLocalEmulatorDeviceHandle
      val pairedGlasses = result.glasses as? StudioLocalEmulatorDeviceHandle
      val mac = result.glassesMacAddress
      if (pairedPhone != null && pairedGlasses != null) {
        try {
          val persisted =
            withContext(ioDispatcher) {
              val wrote =
                synchronized(pairedSettingsLock) {
                  if (pairedGlasses.isUnpairingActive || pairedPhone.isUnpairingActive) {
                    false
                  } else {
                    pairedPhone.addPairedGlasses(pairedGlasses.id, mac)
                    pairedGlasses.updatePairedPhone(pairedPhone)
                    true
                  }
                }
              if (!wrote) {
                logger.info("Skipping pairing persistence for ${pairedGlasses.id} with ${pairedPhone.id}: unpair is in progress")
                return@withContext false
              }
              refreshDevices()
              logger.info("Successfully paired glasses ${pairedGlasses.id} with phone ${pairedPhone.id}")
              true
            }
          if (!persisted) return false
          // Wait for the pairing status to update, then show the devices side by side.
          scope.launch {
            withTimeoutOrNull(5.seconds) {
              pairedPhone.stateFlow.first { state -> state.properties.pairedGlassesInfos.any { it.id == pairedGlasses.id } }
              pairedGlasses.stateFlow.first { it.properties.pairedPhoneId == pairedPhone.id }
            }
            withContext(edtDispatcher) {
              if (project?.isDisposed == false) {
                project.userInvolvementRequired(pairedGlasses, pairedPhone)
              }
            }
          }
        } catch (e: IOException) {
          logger.warn("Failed to write pairing config", e)
          withContext(edtDispatcher) {
            Messages.showErrorDialog(
              project,
              "Failed to save pairing configuration. Please check disk space and permissions.",
              "Pairing Error",
            )
          }
          return true
        }
      }
      return true
    }
    return false
  }

  private fun computeUnpairGlassesEnabled(
    deviceState: DeviceState,
    isWizardOpen: Boolean,
    isUnpairing: Boolean,
    isPaired: Boolean,
  ): Boolean =
    !isUnpairing && !isWizardOpen && deviceState.properties.deviceType == DeviceType.AI_GLASSES && isPaired && !deviceState.isTransitioning

  override val isUnpairGlassesEnabled: StateFlow<Boolean> =
    combine(stateFlow, lockService.isWizardOpen, isUnpairingFlow, isPairedFlow, ::computeUnpairGlassesEnabled)
      .stateIn(
        scope,
        SharingStarted.Eagerly,
        computeUnpairGlassesEnabled(state, lockService.isWizardOpen.value, isUnpairingActive, id in pairedGlassesIdsFlow.value),
      )

  private suspend fun probeTrulyBondedPhones(glassesMac: String): List<StudioLocalEmulatorDeviceHandle> {
    val candidatePhones =
      deviceHandleFlow.value.filter { phone ->
        phone.state.isReady &&
          phone.state.properties.deviceType == DeviceType.HANDHELD &&
          (phone.state.properties as? LocalEmulatorProperties)?.isAiGlassesCompatible == true
      }
    if (candidatePhones.isEmpty()) return emptyList()
    return coroutineScope {
      candidatePhones
        .map { phone ->
          async(ioDispatcher) {
            val dev = phone.state.connectedDevice ?: return@async null
            runBestEffort("Failed to probe bond state on ${phone.state.properties.title}") {
              val raw = withTimeoutOrNull(bondProbeTimeout) { with(AiGlassesPairing(dev.session)) { dev.checkBondState(glassesMac) } }
              phone.takeIf { DeviceTrulyBonded.fromString(raw) == DeviceTrulyBonded.TRULY_BONDED }
            }
          }
        }
        .awaitAll()
        .filterNotNull()
    }
  }

  private suspend inline fun <T> runBestEffort(failureMessage: String, block: () -> T): T? =
    try {
      block()
    } catch (e: Exception) {
      if (e is ProcessCanceledException) throw e
      // Preserve caller/timeout cancellation while treating foreign-scope cancellations (e.g. device disconnect) as best-effort failures.
      currentCoroutineContext().ensureActive()
      if (e is CancellationException) {
        logger.warn("$failureMessage: $e")
      } else {
        logger.warn(failureMessage, e)
      }
      null
    }

  private suspend fun stopForUnpair(title: String) {
    if (baseDeviceHandle.state.isStopped()) return
    val stopped =
      runBestEffort("Failed to deactivate glasses AVD $title") {
        withTimeoutOrNull(stopWaitTimeout) {
          while (!baseDeviceHandle.state.isStopped()) {
            val current = baseDeviceHandle.state
            if (current is Disconnected) {
              // Activation is starting up; wait until it connects or aborts back to stopped.
              baseDeviceHandle.stateFlow.first { it is Connected || it.isStopped() }
            } else {
              try {
                deactivateDevice()
              } catch (_: DeviceActionDisabledException) {
                // Another transition is already in progress; wait for state to advance before retrying.
                baseDeviceHandle.stateFlow.first { it != current }
              }
            }
          }
          true
        }
      } == true
    if (!stopped) {
      GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_FAILED)
      throw DeviceActionException("Failed to stop $title emulator process.")
    }
  }

  override suspend fun unpairGlasses(parent: Component?) {
    val lockService = service<GlassesPairingLockService>()
    if (!lockService.tryStartUnpair(id)) {
      throw DeviceActionException("Unpair is already in progress for ${state.properties.title}.")
    }
    try {
      GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_ACTION_CLICKED)
      val properties = state.properties
      val initialPairedPhones = pairedPhones()

      // Resolve the glasses MAC and target companion phones while the glasses AVD may still be online.
      val glassesMac =
        cachedGlassesMac(initialPairedPhones)
          ?: state.connectedDevice?.let { dev ->
            runBestEffort("Failed to read Bluetooth address from ${properties.title}") {
                withTimeoutOrNull(bondProbeTimeout) { with(AiGlassesPairing(dev.session)) { dev.getBluetoothAddress() } }
              }
              ?.trim()
              ?.ifBlank { null }
          }
      val probedPhones: List<StudioLocalEmulatorDeviceHandle> =
        if (initialPairedPhones.isEmpty() && glassesMac != null) {
          probeTrulyBondedPhones(glassesMac)
        } else {
          emptyList()
        }

      stopForUnpair(properties.title)

      // When already stopped with a cached MAC, no step above suspends, and withContext(NonCancellable + ...)
      // does not check outer caller cancellation on entry.
      currentCoroutineContext().ensureActive()
      val failureMessage: String? =
        withContext(NonCancellable + ioDispatcher) {
          val wiped =
            try {
              avdManagerConnection.wipeUserData(avdInfo)
            } catch (e: Exception) {
              e.throwIfCancellation()
              logger.warn("Failed to wipe glasses AVD userdata ${properties.title}", e)
              false
            }
          if (!wiped) {
            GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_FAILED)
            return@withContext "Failed to wipe data on ${properties.title}."
          }

          // Re-read paired phones once after wipe in case background reconciliation imported a bond before stop.
          val allPairedPhones = (initialPairedPhones + pairedPhones()).distinctBy { it.id }
          val effectiveGlassesMac = glassesMac ?: cachedGlassesMac(allPairedPhones)
          val phonesToUnpair = (allPairedPhones + probedPhones).distinctBy { it.id }.filter { it.state.isReady }
          if (effectiveGlassesMac != null && phonesToUnpair.isNotEmpty()) {
            withTimeoutOrNull(phoneUnpairTimeout) {
              for (phone in phonesToUnpair) {
                launch {
                  runBestEffort("Failed to send unpair command to companion phone ${phone.state.properties.title}") {
                    phone.state.connectedDevice?.let { dev ->
                      with(AiGlassesPairing(dev.session)) { dev.sendUnpairCommand(effectiveGlassesMac) }
                    }
                  }
                }
              }
            }
          }

          var failedTitle: String? = removeGlassesFromPhones(allPairedPhones)
          try {
            updatePairedPhone(null)
          } catch (e: Exception) {
            e.throwIfCancellation()
            logger.warn("Failed to clear paired phone configuration on ${properties.title}", e)
            if (failedTitle == null) failedTitle = properties.title
          }

          try {
            refreshDevices()
          } catch (e: Exception) {
            e.throwIfCancellation()
            logger.warn("Failed to refresh devices after unpairing ${properties.title}", e)
          }

          if (failedTitle != null) {
            GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_FAILED)
            "Failed to clear pairing configuration on $failedTitle."
          } else {
            GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_SUCCESSFUL)
            null
          }
        }
      // Re-check outer caller cancellation before surfacing DeviceActionException.
      currentCoroutineContext().ensureActive()
      if (failureMessage != null) {
        throw DeviceActionException(failureMessage)
      }
    } finally {
      lockService.finishUnpair(id)
    }
  }

  private fun DeviceAction.Presentation.enabledIf(condition: (DeviceState) -> Boolean) =
    stateFlow.map { this.copy(enabled = condition(it)) }.stateIn(scope, SharingStarted.Eagerly, this.copy(enabled = condition(state)))

  private fun DeviceState.isStopped() = this is Disconnected && !this.isTransitioning

  private fun DeviceAction.Presentation.forActivatableState(deviceState: DeviceState): DeviceAction.Presentation =
    when {
      !deviceState.isStopped() -> copy(enabled = false)
      deviceState.error?.severity == DeviceError.Severity.ERROR -> copy(enabled = false, detail = deviceState.error?.message)
      else -> copy(enabled = true)
    }

  private fun DeviceAction.Presentation.enabledIfActivatable() =
    stateFlow.map { forActivatableState(it) }.stateIn(scope, SharingStarted.Eagerly, forActivatableState(state))
}

/** How a system image install in each phase is described on the device it belongs to. */
private fun SdkDownloadState.InProgress.systemImageMessage() =
  when (this) {
    SdkDownloadState.Downloading -> "Downloading system image..."
    SdkDownloadState.Installing -> "Installing system image..."
  }
