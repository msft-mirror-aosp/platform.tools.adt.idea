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

import com.android.annotations.concurrency.AnyThread
import com.android.annotations.concurrency.UiThread
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceProvisioner
import com.android.sdklib.deviceprovisioner.DeviceTemplate
import com.android.sdklib.deviceprovisioner.ReservationState
import com.android.sdklib.internal.avd.AvdInfo
import com.android.sdklib.internal.avd.BootMode
import com.android.sdklib.internal.avd.ColdBoot
import com.android.tools.idea.adb.wireless.PairDevicesUsingWiFiAction
import com.android.tools.idea.avdmanager.AvdManagerConnection
import com.android.tools.idea.avdmanager.AvdScannerService
import com.android.tools.idea.avdmanager.RunningAvdTracker
import com.android.tools.idea.concurrency.createChildScope
import com.android.tools.idea.deviceprovisioner.DeviceProvisionerService
import com.android.tools.idea.deviceprovisioner.launchCatchingDeviceActionException
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.device.DeviceConfiguration
import com.android.tools.idea.streaming.device.composeDeviceName
import com.android.tools.idea.streaming.emulator.displayNameWithApi
import com.android.utils.throwIfCancellation
import com.intellij.icons.AllIcons
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.actionSystem.ActionButtonComponent
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ex.MessagesEx.showErrorDialog
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupFactory.ActionSelectionAid
import com.intellij.openapi.ui.popup.ListPopupStep
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.openapi.wm.ToolWindow
import com.intellij.ui.JBColor
import com.intellij.ui.content.ContentManager
import com.intellij.ui.popup.ActionPopupOptions
import com.intellij.ui.popup.PopupFactoryImpl
import com.intellij.ui.popup.WizardPopup
import com.intellij.ui.popup.list.ListPopupImpl
import java.awt.Component
import java.awt.event.MouseEvent
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private val EMULATOR_TERMINATION_TIMEOUT = 20.seconds

/**
 * Action shown in the Running Devices tool window tab bar (`+`) that opens a popup for mirroring a connected physical device, starting or
 * reserving a remote device, launching an AVD, or pairing a device over Wi-Fi.
 */
internal class AddDeviceAction(private val toolWindow: ToolWindow, private val toolWindowScope: CoroutineScope, private val host: Host) :
  DumbAwareAction("Add Device", "Show a new device", AllIcons.General.Add) {

  private val project: Project
    @AnyThread get() = toolWindow.project

  private val deviceProvisioner: DeviceProvisioner
    @AnyThread get() = project.service<DeviceProvisionerService>().deviceProvisioner

  init {
    // Keep avdFlow active while the tool window is open so its replayCache stays populated off-EDT.
    toolWindowScope.launch { AvdScannerService.instance.avdFlow.collect {} }
  }

  @UiThread
  override fun actionPerformed(event: AnActionEvent) {
    val component = event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT)
    val actionComponent = if (component is ActionButtonComponent) component else event.findComponentForAction(this)
    val dataContext = event.dataContext
    showDeviceActionPopup(actionComponent, dataContext)
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  @UiThread
  private fun showDeviceActionPopup(anchorComponent: Component?, dataContext: DataContext) {
    val actionGroup = createDeviceActions()
    val place = ActionPlaces.getActionGroupPopupPlace(ActionPlaces.TOOLWINDOW_TOOLBAR_BAR)

    val popupFactory = JBPopupFactory.getInstance()
    val popup =
      if (popupFactory is PopupFactoryImpl) {
        DeviceActionGroupPopup(actionGroup, dataContext, place)
      } else {
        popupFactory.createActionGroupPopup(
          null,
          actionGroup,
          dataContext,
          ActionSelectionAid.SPEEDSEARCH,
          true,
          null,
          -1,
          null,
          place,
        )
      }

    if (anchorComponent == null) {
      popup.showInFocusCenter()
    } else {
      popup.showUnderneathOf(anchorComponent)
    }
    // Clear initial selection.
    (popup as? ListPopupImpl)?.list?.clearSelection()
  }

  @UiThread
  private fun createDeviceActions(): DefaultActionGroup {
    return DefaultActionGroup().apply {
      val deviceDescriptions = host.getDevicesExcludedFromMirroring().toTypedArray().sorted()
      if (deviceDescriptions.isNotEmpty()) {
        add(Separator("Connected Devices"))
        for (deviceDescription in deviceDescriptions) {
          add(StartDeviceMirroringAction(deviceDescription))
        }
        add(Separator.getInstance())
      }

      val reservedRemoteDevices = deviceProvisioner.reservedAndStartableDevices()
      if (reservedRemoteDevices.isNotEmpty()) {
        add(Separator("Reserved Remote Devices"))
        for (device in reservedRemoteDevices) {
          add(StartRemoteDeviceAction(device))
        }
        add(Separator.getInstance())
      }

      val remoteDevices = deviceProvisioner.reservableDevices()
      if (remoteDevices.isNotEmpty()) {
        add(Separator("Remote Devices"))
        for (template in remoteDevices) {
          add(ReserveRemoteDeviceAction(template))
        }
        add(Separator.getInstance())
      }

      val avds = getStartableVirtualDevices().sortedWith(compareBy({ it.displayName }, { it.androidVersion }))
      if (avds.isNotEmpty()) {
        add(Separator("Virtual Devices"))
        for (avd in avds) {
          add(StartAvdAction(avd))
        }
        add(Separator.getInstance())
      }

      add(ActionManager.getInstance().getAction(PairDevicesUsingWiFiAction.ID))
    }
  }

  @UiThread
  private fun getStartableVirtualDevices(): List<AvdInfo> {
    val avds = AvdScannerService.instance.avdFlow.replayCache.firstOrNull().orEmpty()
    val runningAvdFolders = RunningAvdTracker.getInstance().runningAvds.filter { !it.value.isShuttingDown }.keys
    return avds.filter {
      it.dataFolderPath !in runningAvdFolders &&
        !host.hasContentForAvd(it.dataFolderPath) &&
        (StudioFlags.AI_GLASSES_DEVICE_SUPPORT_ENABLED.get() || !it.isAiGlassesDevice)
    }
  }

  private fun startAvd(avd: AvdInfo, contentManager: ContentManager?, bootMode: BootMode = BootMode.fromProperties(avd.properties)) {
    toolWindowScope.launch(Dispatchers.IO) {
      try {
        val runningAvd = RunningAvdTracker.getInstance().runningAvds[avd.dataFolderPath]
        if (runningAvd != null) {
          if (runningAvd.isShuttingDown) {
            try {
              withTimeout(EMULATOR_TERMINATION_TIMEOUT) { runningAvd.processHandle.onExit().await() }
            } catch (_: TimeoutCancellationException) {
              throw RuntimeException("${avd.displayName} is shutting down but hasn't terminated yet")
            }
          } else {
            throw RuntimeException("${avd.displayName} is already running")
          }
        }
        val avdManager = AvdManagerConnection.getDefaultAvdManagerConnection()
        host.onAvdStarting(avd.id, avd.dataFolderPath, contentManager)
        avdManager.startAvdAndCancelOnUserCancellation(project, avd, forceLaunchInToolWindow = true, bootMode = bootMode)
      } catch (e: Exception) {
        e.throwIfCancellation()
        val avdName = avd.displayName
        val message = e.message?.let { if (it.contains(avdName)) it else "Unable to launch $avdName - $it" } ?: "Unable to launch $avdName"
        withContext(Dispatchers.EDT) { showErrorDialog(toolWindow.component, message) }
      }
    }
  }

  @UiThread
  private class DeviceActionGroupPopup(
    actionGroup: ActionGroup,
    dataContext: DataContext,
    actionPlace: String,
  ) :
    PopupFactoryImpl.ActionGroupPopup(
      null,
      null,
      actionGroup,
      dataContext,
      actionPlace,
      PresentationFactory(),
      ActionPopupOptions.showDisabled(),
      null,
    ) {

    init {
      list.selectionModel.addListSelectionListener { event ->
        if (!event.valueIsAdjusting) {
          disposeChildren()
        }
      }
    }

    override fun createPopup(parent: WizardPopup?, step: PopupStep<*>?, parentValue: Any?): WizardPopup {
      if (step is ListPopupStep<*>) {
        return object : ListPopupImpl(project, parent, step, parentValue) {
          init {
            // Don't flip to the left edge of the parent popup on screen-edge intersection.
            setAlignByParentBounds(false)
          }

          override fun show(owner: Component, aScreenX: Int, aScreenY: Int, considerForcedXY: Boolean) {
            // Anchor at the click point (if opened via mouse) or flush with the parent's right edge,
            // bypassing WaylandUtilKt.moveToFitChildPopupX()'s left-flip.
            val mouseEvent =
              (IdeEventQueue.getInstance().trueCurrentEvent as? MouseEvent)?.takeIf {
                it.id == MouseEvent.MOUSE_RELEASED && it.source === this@DeviceActionGroupPopup.list
              }
            val x = mouseEvent?.locationOnScreen?.x ?: (owner.locationOnScreen.x + owner.width - STEP_X_PADDING)
            val y = mouseEvent?.locationOnScreen?.y ?: aScreenY
            super.show(owner, x, y, considerForcedXY)
            if (mouseEvent != null) {
              // Clear initial selection so a double-click on the submenu button doesn't immediately trigger Cold Boot.
              list.clearSelection()
            }
          }
        }
      }
      return super.createPopup(parent, step, parentValue)
    }
  }

  private inner class StartDeviceMirroringAction(private val device: DeviceDescription) :
    DumbAwareAction(device.htmlDisplayName, null, device.config.deviceProperties.icon) {

    @UiThread
    override fun actionPerformed(event: AnActionEvent) {
      host.activateMirroring(device, event.contentManager)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
  }

  private inner class StartRemoteDeviceAction(private val device: DeviceHandle) :
    DumbAwareAction(device.sourceTemplate?.properties?.composeDeviceName(), null, device.sourceTemplate?.properties?.icon) {

    @UiThread
    override fun actionPerformed(event: AnActionEvent) {
      host.onRemoteDeviceStarting(device, event.contentManager)
      device.scope.launch { device.activationAction?.activate() }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
  }

  private inner class ReserveRemoteDeviceAction(private val template: DeviceTemplate) :
    DumbAwareAction(template.properties.composeDeviceName(), null, template.properties.icon) {

    @UiThread
    override fun actionPerformed(e: AnActionEvent) {
      val childScope = toolWindowScope.createChildScope(true)
      template.launchCatchingDeviceActionException(childScope) { activationAction.activate() }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
  }

  private inner class StartAvdAction(private val avd: AvdInfo) : ActionGroup(avd.displayNameWithApi, null, avd.icon), DumbAware {

    private val children: Array<AnAction> = arrayOf(ColdBootAvdAction(avd))

    init {
      templatePresentation.isPopupGroup = true
      templatePresentation.isPerformGroup = true
    }

    override fun update(event: AnActionEvent) {
      event.presentation.isPopupGroup = true
      event.presentation.isPerformGroup = true
    }

    @UiThread
    override fun actionPerformed(event: AnActionEvent) {
      startAvd(avd, event.contentManager)
    }

    override fun getChildren(event: AnActionEvent?): Array<AnAction> = children

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
  }

  private inner class ColdBootAvdAction(private val avd: AvdInfo) : DumbAwareAction(ColdBoot.text) {

    @UiThread
    override fun actionPerformed(event: AnActionEvent) {
      startAvd(avd, event.contentManager, ColdBoot)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
  }

  /** Callbacks to the tool window manager used by [AddDeviceAction] and its popup actions. */
  interface Host {

    /** Returns connected mirrorable devices that are not currently mirrored in the tool window. */
    @UiThread fun getDevicesExcludedFromMirroring(): Collection<DeviceDescription>

    /** Returns true if the tool window currently has a tab for the AVD in [avdFolder]. */
    @UiThread fun hasContentForAvd(avdFolder: Path): Boolean

    /** Starts mirroring [deviceDescription], placing its tab in [contentManager] if specified. */
    @UiThread fun activateMirroring(deviceDescription: DeviceDescription, contentManager: ContentManager? = null)

    /** Notifies the host that an AVD is about to start so it can route and activate the resulting tab. */
    @AnyThread fun onAvdStarting(avdId: String, avdFolder: Path, contentManager: ContentManager?)

    /** Notifies the host that a remote device is about to start so it can route the resulting tab to [contentManager]. */
    @UiThread fun onRemoteDeviceStarting(device: DeviceHandle, contentManager: ContentManager?)
  }
}

internal class DeviceDescription(
  val deviceName: String,
  val serialNumber: String,
  val handle: DeviceHandle,
  val config: DeviceConfiguration,
) : Comparable<DeviceDescription> {

  val htmlDisplayName: String
    get() {
      return "<html>${deviceName.htmlEscaped()} ${"(${serialNumber.htmlEscaped()})".htmlColored(JBColor.GRAY)}</html>"
    }

  override fun compareTo(other: DeviceDescription): Int {
    val c = deviceName.compareTo(other.deviceName)
    return if (c != 0) c else serialNumber.compareTo(other.serialNumber)
  }
}

private fun DeviceProvisioner.reservedAndStartableDevices(): List<DeviceHandle> {
  return devices.value
    .filter { it.state.reservation?.state == ReservationState.ACTIVE && it.activationAction?.presentation?.value?.enabled == true }
    .sortedBy { it.state.properties.composeDeviceName() }
}

private fun DeviceProvisioner.reservableDevices(): List<DeviceTemplate> {
  return templates.value
    .filter { it.properties.isRemote == true && it.activationAction.presentation.value.enabled }
    .sortedBy { it.properties.composeDeviceName() }
}

private val AnActionEvent.contentManager: ContentManager?
  get() {
    val contentManager = getData(PlatformDataKeys.CONTENT_MANAGER)
    if (contentManager != null) {
      return contentManager
    }
    return getData(PlatformCoreDataKeys.CONTEXT_COMPONENT)?.containingDecorator?.contentManager
  }
