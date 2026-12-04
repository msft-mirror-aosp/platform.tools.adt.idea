/*
 * Copyright (C) 2019 The Android Open Source Project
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

import com.android.adblib.ConnectedDevice as AdbConnectedDevice
import com.android.adblib.serialNumber
import com.android.annotations.concurrency.AnyThread
import com.android.annotations.concurrency.UiThread
import com.android.sdklib.SdkVersionInfo
import com.android.sdklib.deviceprovisioner.DeviceActionCanceledException
import com.android.sdklib.deviceprovisioner.DeviceActionDisabledException
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceProvisioner
import com.android.sdklib.deviceprovisioner.DeviceState
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.sdklib.deviceprovisioner.EmulatorType
import com.android.sdklib.deviceprovisioner.mapStateNotNull
import com.android.tools.idea.concurrency.createCoroutineScope
import com.android.tools.idea.deviceprovisioner.DeviceProvisionerService
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.run.DeviceHeadsUpListener
import com.android.tools.idea.streaming.DeviceMirroringSettings
import com.android.tools.idea.streaming.EmulatorSettings
import com.android.tools.idea.streaming.MirroringHandle
import com.android.tools.idea.streaming.MirroringManager
import com.android.tools.idea.streaming.MirroringState
import com.android.tools.idea.streaming.actions.ToggleFloatingXrToolbarAction
import com.android.tools.idea.streaming.actions.toolWindowContents
import com.android.tools.idea.streaming.core.AbstractDevicePanel.UiState
import com.android.tools.idea.streaming.core.StreamingDeviceId.EmulatorDeviceId
import com.android.tools.idea.streaming.core.StreamingDeviceId.PhysicalDeviceId
import com.android.tools.idea.streaming.device.DeviceClient
import com.android.tools.idea.streaming.device.DeviceConfiguration
import com.android.tools.idea.streaming.device.DeviceToolWindowPanel
import com.android.tools.idea.streaming.device.dialogs.MirroringConfirmationDialog
import com.android.tools.idea.streaming.emulator.EmulatorController
import com.android.tools.idea.streaming.emulator.EmulatorController.ConnectionState
import com.android.tools.idea.streaming.emulator.EmulatorController.ConnectionStateListener
import com.android.tools.idea.streaming.emulator.EmulatorId
import com.android.tools.idea.streaming.emulator.EmulatorNotificationDispatcher
import com.android.tools.idea.streaming.emulator.EmulatorToolWindowPanel
import com.android.tools.idea.streaming.emulator.RunningEmulatorCatalog
import com.android.utils.FlightRecorder
import com.android.utils.TraceUtils.currentTime
import com.android.utils.TraceUtils.simpleId
import com.android.utils.throwIfCancellation
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.intellij.ide.util.PropertiesComponent
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.KeepPopupOnPerform
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType.ActivateToolWindow
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType.HideToolWindow
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType.MovedOrResized
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType.SetToolWindowType
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType.ShowToolWindow
import com.intellij.openapi.wm.impl.InternalDecorator
import com.intellij.openapi.wm.impl.content.ToolWindowContentUi
import com.intellij.toolWindow.InternalDecoratorImpl
import com.intellij.ui.BadgeIconSupplier
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManager
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerEvent.ContentOperation
import com.intellij.ui.content.ContentManagerListener
import com.intellij.ui.content.impl.ContentImpl.PROP_CONTENT_MANAGER
import com.intellij.util.Alarm
import com.intellij.util.IncorrectOperationException
import com.intellij.util.concurrency.AppExecutorUtil.createBoundedApplicationPoolExecutor
import com.intellij.util.containers.ContainerUtil
import icons.StudioIcons
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.event.ContainerEvent
import java.awt.event.ContainerListener
import java.awt.event.HierarchyEvent
import java.awt.event.KeyEvent
import java.beans.PropertyChangeListener
import java.nio.file.Path
import java.util.function.Supplier
import javax.swing.JComponent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.annotations.VisibleForTesting

private const val DEVICE_FRAME_VISIBLE_PROPERTY = "com.android.tools.idea.streaming.emulator.frame.visible"
private const val DEVICE_FRAME_VISIBLE_DEFAULT = true
private const val ZOOM_TOOLBAR_VISIBLE_PROPERTY = "com.android.tools.idea.streaming.zoom.toolbar.visible"
private const val ZOOM_TOOLBAR_VISIBLE_DEFAULT = true
private const val TOOLBAR_PLACEMENT_PROPERTY = "com.android.tools.idea.streaming.toolbar.placement"
private val TOOLBAR_PLACEMENT_DEFAULT = ToolbarPlacement.HORIZONTAL
private const val EMULATOR_DISCOVERY_INTERVAL_MILLIS = 1000L

private val CONTENT_DEVICE_ID_KEY = Key.create<StreamingDeviceId>("StreamingDeviceId")

private val ATTENTION_REQUEST_EXPIRATION = 30.seconds
private val REMOTE_DEVICE_REQUEST_EXPIRATION = 60.seconds
private val AUTO_RECONNECTION_TIMEOUT = 5.seconds // Auto reconnection timeout is just long enough to reconnect after adb kill-server.

@VisibleForTesting internal val INACTIVE_ICON = StudioIcons.Shell.ToolWindows.EMULATOR
@VisibleForTesting internal val LIVE_ICON = BadgeIconSupplier(INACTIVE_ICON).liveIndicatorIcon

/**
 * Manages contents of the Running Devices tool window. Listens to device connections and disconnections and maintains
 * [AbstractDevicePanel]s, one per running AVD or a mirrored physical device.
 */
@UiThread
internal class StreamingToolWindowManager(private val toolWindow: ToolWindowEx) :
  RunningEmulatorCatalog.Listener, DeviceClientRegistry.Listener, AddDeviceAction.Host, DumbAware, Disposable {

  private val project
    @AnyThread get() = toolWindow.project

  private val projectProperties = PropertiesComponent.getInstance(project)
  private val emulatorSettings = EmulatorSettings.getInstance()
  private val deviceMirroringSettings = DeviceMirroringSettings.getInstance()
  private val deviceProvisioner
    @AnyThread get() = project.service<DeviceProvisionerService>().deviceProvisioner

  private val deviceClientRegistry = service<DeviceClientRegistry>()
  private var initialized = false
  private var contentShown = false
  private var initialContentUpdate = false
  private var mirroringConfirmationDialogShowing = false

  /** When the tool window is hidden, the state of the UI for all emulators, otherwise empty. */
  private val savedUiState = hashMapOf<StreamingDeviceId, UiState>()
  private val emulators = hashSetOf<EmulatorController>()

  private var onlineDevices = mapOf<String, ConnectedDevice>()
  /**
   * Devices reported as disconnected by another project before this project's [DeviceProvisioner] observed the disconnection. Keyed by
   * serial numbers so stale emissions carrying the same [AdbConnectedDevice] instance are ignored until it disconnects or is replaced.
   */
  private val disconnectedStaleDevices = hashMapOf<String, AdbConnectedDevice>()
  /** Clients and handles of mirrorable devices keyed by serial numbers. */
  private var deviceClients = mutableMapOf<String, DeviceClientWithHandle>()
  /** Clients whose tabs were closed and whose [DeviceHandle.deactivationAction] is currently running. */
  @VisibleForTesting internal val deactivatingClients = hashSetOf<DeviceClient>()
  /** Handles of devices excluded from mirroring keyed by serial numbers. */
  private var devicesExcludedFromMirroring = mutableMapOf<String, DeviceDescription>()

  /** Requested activation levels of devices that recently requested attention keyed by their serial numbers. */
  private val recentAttentionRequests = buildCache<String, ActivationLevel>(ATTENTION_REQUEST_EXPIRATION)
  /** Requested activation levels of AVDs keyed by their data directories. */
  private val recentAvdLaunches = buildCache<Path, ActivationLevel>(ATTENTION_REQUEST_EXPIRATION)
  /** Recently disconnected mirrored devices. */
  private val recentDisconnections = buildCache<String, ActivationLevel>(AUTO_RECONNECTION_TIMEOUT)
  /** Links pending AVD starts to the content managers that requested them. Keyed by AVD IDs. */
  private val recentAvdStartRequesters = buildCache<String, ContentManager>(ATTENTION_REQUEST_EXPIRATION)
  /** Links pending remote device mirroring starts to the content managers that requested them. */
  private val recentRemoteDeviceRequesters = buildWeakCache<DeviceHandle, ContentManager>(REMOTE_DEVICE_REQUEST_EXPIRATION)

  private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)
  private val toolWindowScope = createCoroutineScope()

  private var pairedDevicesLayoutUpdateRequired: Boolean = false
    set(value) {
      if (field != value) {
        field = value
        if (value) {
          launchOnEdt {
            delay(500.milliseconds)
            updatePairedDevicesLayouts()
            field = false
          }
        }
      }
    }

  // Copy-on-write to allow changes while iterating.
  private val contentManagers = ContainerUtil.createLockFreeCopyOnWriteList<ContentManager>()

  private val contentManagerListener =
    object : ContentManagerListener {
      override fun selectionChanged(event: ContentManagerEvent) {
        FlightRecorder.log {
          "$currentTime ContentManagerListener.selectionChanged ${event.content.deviceId} contentManager: ${event.content.manager.simpleId} ${event.content.temporarilyRemoved} contentManagers.size: ${contentManagers.size}"
        }
        if (event.operation != ContentOperation.remove || !Content.TEMPORARY_REMOVED_KEY.get(event.content, false)) {
          viewSelectionChanged()
        }
      }

      override fun contentRemoveQuery(event: ContentManagerEvent) {
        val content = event.content
        FlightRecorder.log {
          "$currentTime ContentManagerListener.contentRemoveQuery ${content.tracingId} contentManager: ${content.manager.simpleId} ${content.temporarilyRemoved} contentManagers.size: ${contentManagers.size}"
        }
        if (Content.TEMPORARY_REMOVED_KEY.get(content, false)) {
          return
        }
        val panel = content.component as? AbstractDevicePanel<*> ?: return
        if (!initialContentUpdate) {
          when (panel) {
            is EmulatorToolWindowPanel -> panel.emulator.shutdown()
            is DeviceToolWindowPanel -> panelClosed(panel)
          }
        }

        savedUiState.remove(panel.id)
        if (contentManagers.size == 1 && content.manager?.contentCount == 1) {
          if (contentShown) {
            createEmptyStatePanel()
            setLiveIndicator(false)
          } else {
            updateLiveIndicator()
          }
        }
      }
    }

  private val decoratorListener =
    object : ContainerListener {

      override fun componentAdded(event: ContainerEvent) {
        val child = event.child
        if (child is Splitter) {
          child.addPropertyChangeListener(Splitter.PROP_PROPORTION, proportionChangeListener)
          pairedDevicesLayoutUpdateRequired = true
        }
      }

      override fun componentRemoved(event: ContainerEvent) {
        val child = event.child
        if (child is Splitter) {
          child.removePropertyChangeListener(Splitter.PROP_PROPORTION, proportionChangeListener)
          pairedDevicesLayoutUpdateRequired = true
        }
      }
    }

  private val proportionChangeListener = PropertyChangeListener { pairedDevicesLayoutUpdateRequired = true }

  private val connectionStateListener =
    object : ConnectionStateListener {
      @AnyThread
      override fun connectionStateChanged(emulator: EmulatorController, connectionState: ConnectionState) {
        if (connectionState == ConnectionState.DISCONNECTED) {
          invokeLaterIfNeeded {
            if (removeEmulatorPanel(emulator)) {
              emulators.remove(emulator)
            }
          }
        }
      }
    }

  private var deviceFrameVisible
    get() = projectProperties.getBoolean(DEVICE_FRAME_VISIBLE_PROPERTY, DEVICE_FRAME_VISIBLE_DEFAULT)
    set(value) {
      projectProperties.setValue(DEVICE_FRAME_VISIBLE_PROPERTY, value, DEVICE_FRAME_VISIBLE_DEFAULT)
      for (contentManager in contentManagers) {
        for (i in 0 until contentManager.contentCount) {
          (contentManager.getContent(i)?.component as? AbstractDevicePanel<*>)?.setDeviceFrameVisible(value)
        }
      }
    }

  private var zoomToolbarIsVisible
    get() = projectProperties.getBoolean(ZOOM_TOOLBAR_VISIBLE_PROPERTY, ZOOM_TOOLBAR_VISIBLE_DEFAULT)
    set(value) {
      projectProperties.setValue(ZOOM_TOOLBAR_VISIBLE_PROPERTY, value, ZOOM_TOOLBAR_VISIBLE_DEFAULT)
      for (contentManager in contentManagers) {
        for (i in 0 until contentManager.contentCount) {
          (contentManager.getContent(i)?.component as? AbstractDevicePanel<*>)?.zoomToolbarVisible = value
        }
      }
    }

  private var toolbarPlacement: ToolbarPlacement
    @AnyThread
    get() =
      projectProperties.getValue(TOOLBAR_PLACEMENT_PROPERTY)?.let {
        try {
          ToolbarPlacement.valueOf(it)
        } catch (_: IllegalArgumentException) {
          null
        }
      } ?: TOOLBAR_PLACEMENT_DEFAULT
    set(value) {
      projectProperties.setValue(TOOLBAR_PLACEMENT_PROPERTY, value.name, TOOLBAR_PLACEMENT_DEFAULT.name)
      for (contentManager in contentManagers) {
        for (i in 0 until contentManager.contentCount) {
          (contentManager.getContent(i)?.component as? AbstractDevicePanel<*>)?.toolbarPlacement = value
        }
      }
    }

  init {
    FlightRecorder.initialize(10000)
    Disposer.register(toolWindow.disposable, this)
    EmulatorNotificationDispatcher.getInstance() // Make sure that EmulatorNotificationDispatcher is initialized.
    RunningEmulatorCatalog.getInstance().addListener(this, EMULATOR_DISCOVERY_INTERVAL_MILLIS * 10)
    deviceClientRegistry.addListener(this)
    PhysicalDeviceWatcher(this)

    // Lazily initialize content since we can only have one frame.
    val messageBusConnection = project.messageBus.connect(this)
    messageBusConnection.subscribe(ToolWindowManagerListener.TOPIC, MyToolWindowManagerListener())
    messageBusConnection.subscribe(DeviceHeadsUpListener.TOPIC, MyDeviceHeadsUpListener())
  }

  override fun dispose() {
    deviceClientRegistry.removeListener(this)
    contentManagers.clear()
    deactivatingClients.clear()
    onToolWindowHidden()
    RunningEmulatorCatalog.getInstance().removeListener(this)
  }

  @AnyThread
  private fun onDeviceHeadsUp(serialNumber: String, activation: ActivationLevel, project: Project) {
    if (project == toolWindow.project) {
      invokeLaterIfNeeded {
        val excludedDevice = devicesExcludedFromMirroring.remove(serialNumber)
        when {
          excludedDevice != null -> activateMirroring(serialNumber, excludedDevice.handle, excludedDevice.config, activation)
          serialNumber in deviceClients -> onPhysicalDeviceHeadsUp(serialNumber, activation)
          else -> addAttentionRequestAndTriggerEmulatorCatalogUpdate(serialNumber, activation)
        }
      }
    }
  }

  private fun addAttentionRequestAndTriggerEmulatorCatalogUpdate(serialNumber: String, activation: ActivationLevel) {
    recentAttentionRequests.put(serialNumber, activation)
    alarm.addRequest(recentAttentionRequests::cleanUp, ATTENTION_REQUEST_EXPIRATION.inWholeMilliseconds)
    if (isLocalEmulator(serialNumber)) {
      val deferred = RunningEmulatorCatalog.getInstance().updateNow()
      launchOnEdt {
        try {
          val emulators = deferred.await()
          onEmulatorHeadsUp(serialNumber, emulators, activation)
        } catch (e: Exception) {
          e.throwIfCancellation()
        }
      }
    }
  }

  private fun onPhysicalDeviceHeadsUp(serialNumber: String, activation: ActivationLevel) {
    val content = findContentBySerialNumberOfPhysicalDevice(serialNumber)
    content?.select(activation) ?: recentAttentionRequests.put(serialNumber, activation)
    toolWindow.activate(activation)
  }

  private fun onEmulatorHeadsUp(serialNumber: String, runningEmulators: Set<EmulatorController>, activation: ActivationLevel) {
    val emulator = runningEmulators.find { it.emulatorId.serialNumber == serialNumber } ?: return
    // Ignore standalone emulators.
    if (emulator.emulatorId.isEmbedded) {
      onEmulatorHeadsUp(emulator.emulatorId.avdFolder, activation)
    }
  }

  private fun onEmulatorHeadsUp(avdFolder: Path, activation: ActivationLevel) {
    toolWindow.activate(activation)

    val content = findContentByAvdFolder(avdFolder)
    if (content == null) {
      @Suppress("DeferredResultUnused") RunningEmulatorCatalog.getInstance().updateNow()
      recentAvdLaunches.put(avdFolder, activation)
      alarm.addRequest(recentAvdLaunches::cleanUp, ATTENTION_REQUEST_EXPIRATION.inWholeMilliseconds)
    } else {
      content.select(activation)
    }
  }

  private fun onToolWindowShown() {
    if (!initialized) {
      initialized = true

      val addDeviceAction = AddDeviceAction(toolWindow, toolWindowScope, this)
      addDeviceAction.registerCustomShortcutSet(KeyEvent.VK_T, KeyEvent.CTRL_DOWN_MASK or KeyEvent.SHIFT_DOWN_MASK, toolWindow.component)
      toolWindow.setTabActions(addDeviceAction)

      val actionGroup = DefaultActionGroup()
      actionGroup.addAction(ToolbarPlacementActionGroup())
      actionGroup.addAction(ToggleZoomToolbarAction())
      actionGroup.addAction(ToggleFloatingXrToolbarAction())
      actionGroup.addAction(ToggleDeviceFrameAction())
      toolWindow.setAdditionalGearActions(actionGroup)
      adoptContentManager(toolWindow.contentManager)
    }

    if (contentShown) {
      return
    }
    contentShown = true

    val emulatorCatalog = RunningEmulatorCatalog.getInstance()
    @Suppress("DeferredResultUnused") emulatorCatalog.updateNow()
    emulatorCatalog.addListener(this, EMULATOR_DISCOVERY_INTERVAL_MILLIS)
    assert(emulators.isEmpty())
    emulators.addAll(emulatorCatalog.emulators.filter { it.emulatorId.isEmbedded }) // Ignore standalone emulators.

    for (emulator in emulators) {
      if (findContentByEmulatorId(emulator.emulatorId) == null) {
        addEmulatorPanel(emulator)
      }
    }

    deviceClientRegistry.forEachClient { deviceClient ->
      val serialNumber = deviceClient.deviceSerialNumber
      if (serialNumber !in deviceClients) {
        val handle = onlineDevices[serialNumber]?.handle
        if (handle != null) {
          adoptDeviceClient(serialNumber, handle) { deviceClient }
        }
      }
    }

    for (contentManager in contentManagers) {
      // Remove panels of inactive devices or panels bound to a replaced DeviceClient.
      for (content in contentManager.contents) {
        val deviceId = content.deviceId ?: continue
        when (deviceId) {
          is EmulatorDeviceId -> {
            val emulator = emulators.find { it.emulatorId == deviceId.emulatorId }
            if (emulator == null || emulator.isShuttingDown) {
              savedUiState.remove(deviceId)
              content.removeAndDispose()
            }
          }

          is PhysicalDeviceId -> {
            val clientWithHandle = deviceClients[deviceId.serialNumber]
            if (clientWithHandle == null || (content.component as? DeviceToolWindowPanel)?.deviceClient !== clientWithHandle.client) {
              savedUiState.remove(deviceId)
              content.removeAndDispose()
            }
          }
        }
      }
    }

    for ((client, handle) in deviceClients.values) {
      if (client !in deactivatingClients && findContentBySerialNumberOfPhysicalDevice(client.deviceSerialNumber) == null) {
        addPanel(DeviceToolWindowPanel(toolWindow.disposable, project, handle, client, toolbarPlacement))
      }
    }

    for (contentManager in contentManagers) {
      // Restore content of visible panels.
      for (content in contentManager.selectedContents) {
        val panel = content.component as? AbstractDevicePanel<*> ?: continue
        if (!panel.hasContent) {
          panel.createContent(deviceFrameVisible, savedUiState[panel.id])
        }
      }
    }

    if (contentManagers.size == 1 && contentManagers[0].contentCount == 0) {
      createEmptyStatePanel()
    }

    viewSelectionChanged()
  }

  private fun onToolWindowHidden() {
    if (!contentShown) {
      return
    }
    contentShown = false

    RunningEmulatorCatalog.getInstance().addListener(this, Long.MAX_VALUE) // Don't need frequent updates.
    for (emulator in emulators) {
      emulator.removeConnectionStateListener(connectionStateListener)
    }
    emulators.clear()
    recentAttentionRequests.invalidateAll()
    recentAvdLaunches.invalidateAll()

    for (contentManager in contentManagers) {
      val panel = contentManager.selectedContent?.component as? AbstractDevicePanel<*> ?: continue
      savedUiState[panel.id] = panel.destroyContent()
    }
  }

  private fun adoptContentManager(contentManager: ContentManager) {
    if (contentManager !in contentManagers) {
      if (Disposer.tryRegister(contentManager) { removeContentManager(contentManager) }) {
        contentManagers.add(contentManager)
        contentManager.addContentManagerListener(contentManagerListener)
        contentManager.addSelectedPanelDataProvider()
        contentManager.component.containingDecorator?.addContainerListener(decoratorListener)
      }
    }
  }

  private fun removeContentManager(contentManager: ContentManager) {
    contentManagers.remove(contentManager)
    // When the tool window switches from a split to a non-split state by dragging a tab,
    // ToolWindowContentUi.update is not called after component tree takes its final shape.
    // This causes the tool window name to become visible when it should be hidden.
    // To compensate for that we trigger a layout update explicitly.
    toolWindow.updateContentUi()
  }

  private fun addEmulatorPanel(emulator: EmulatorController) {
    emulator.addConnectionStateListener(connectionStateListener)
    val avdId = emulator.emulatorId.avdId
    val contentManager = recentAvdStartRequesters.remove(avdId)
    addPanel(EmulatorToolWindowPanel(toolWindow.disposable, project, emulator, toolbarPlacement), contentManager)
  }

  /**
   * Adds a device tab by adding [panel] to [targetContentManager] or to the main tool window content manager if [targetContentManager] is
   * null. Returns the added [Content] object or null in case of an error.
   */
  private fun addPanel(panel: AbstractDevicePanel<*>, targetContentManager: ContentManager? = null): Content? {
    val contentFactory = ContentFactory.getInstance()
    val content =
      contentFactory.createContent(panel, shortenTitleText(panel.title), false).apply {
        putUserData(ToolWindow.SHOW_CONTENT_ICON, true)
        tabName = panel.title
        description = panel.description
        val panelIcon = panel.icon
        icon = panelIcon
        popupIcon = panelIcon
        deviceId = panel.id
        setPreferredFocusedComponent(panel::preferredFocusableComponent)
      }
    content.addPropertyChangeListener { evt ->
      if (evt.propertyName == PROP_CONTENT_MANAGER) {
        val contentManager = evt.newValue as? ContentManager
        FlightRecorder.log {
          "$currentTime Content.PropertyChangeListener ${content.tracingId} contentManager: ${contentManager.simpleId} contentManagers.size: ${contentManagers.size}"
        }
        contentManager?.let { adoptContentManager(it) }
      }
    }

    panel.zoomToolbarVisible = zoomToolbarIsVisible
    panel.toolbarPlacement = toolbarPlacement

    if (findContentByDeviceId(panel.id) != null) {
      reportDuplicatePanel(content)
      return null
    }

    val contentManager = targetContentManager ?: toolWindow.contentManager
    val placeholderContent = contentManager.placeholderContent

    var contentAdded = false
    var activation = ActivationLevel.CREATE_TAB
    val pairLayoutAndDecorator = getPairLayoutAndDecorator(panel)
    if (pairLayoutAndDecorator != null) {
      val (layout, decorator) = pairLayoutAndDecorator
      if (layout.side == PairLayout.FIRST_ONLY) {
        activation = ActivationLevel.ACTIVATE_TAB
      } else if (layout.side != PairLayout.SECOND_ONLY) {
        FlightRecorder.log {
          "$currentTime StreamingToolWindowManager.addPanel ${content.tracingId} splitting ${contentManager.simpleId} at ${layout.side} contentManagers.size: ${contentManagers.size}"
        }
        (decorator as InternalDecoratorImpl).splitWithContent(content, layout.side, -1)
        contentAdded = true
        (content.component.containingDecorator?.parent as? Splitter)?.proportion = layout.splitRatio
        createContentIfNecessary(panel)
      }
    } else {
      pairedDevicesLayoutUpdateRequired = true
    }
    if (!contentAdded) {
      FlightRecorder.log {
        "$currentTime StreamingToolWindowManager.addPanel ${content.tracingId} adding to ${contentManager.simpleId} contentManagers.size: ${contentManagers.size}"
      }
      contentManager.addContent(content) // Add panel to the end.
    }

    if (!content.isSelected) {
      val deviceId = panel.id
      activation =
        activation
          .coerceAtLeast(recentAttentionRequests.remove(deviceId.serialNumber) ?: ActivationLevel.CREATE_TAB)
          .coerceAtLeast(deviceId.avdFolder?.let(recentAvdLaunches::remove) ?: ActivationLevel.CREATE_TAB)
      if (activation >= ActivationLevel.SELECT_TAB) {
        content.select(activation)
      }
    }

    placeholderContent?.removeAndDispose() // Remove the placeholder panel.

    setLiveIndicator(true)
    hideToolWindowName()

    return content
  }

  private fun reportDuplicatePanel(content: Content) {
    logger.error("An attempt to add a duplicate panel ${content.simpleId} ${content.displayName}")
  }

  private fun getPairLayoutAndDecorator(panel: AbstractDevicePanel<*>): Pair<PairLayout, InternalDecorator>? {
    val devices = deviceProvisioner.devices.value
    val device = devices.findByStreamingDeviceId(panel.id) ?: return null
    val mapping = buildContentDeviceHandleMapping(devices)
    val predicate: (Pair<Content, DeviceHandle>) -> Boolean =
      when (device.deviceType) {
        DeviceType.AI_GLASSES -> {
          val pairedPhoneId = device.pairedPhoneId ?: return null
          { it.second.id == pairedPhoneId }
        }
        else -> {
          { it.second.pairedPhoneId == device.id }
        }
      }
    val (pairedContent, pairedDevice) = mapping.find(predicate) ?: return null
    val layout =
      when (device.deviceType) {
        DeviceType.AI_GLASSES -> PairedDevicesLayoutStorage.getInstance().getLayout(device.id)
        else -> PairedDevicesLayoutStorage.getInstance().getLayout(pairedDevice.id)?.withOppositeSide()
      } ?: return null
    val decorator = pairedContent.component.containingDecorator ?: return null
    return Pair(layout, decorator)
  }

  private fun removeEmulatorPanel(emulator: EmulatorController): Boolean {
    emulator.removeConnectionStateListener(connectionStateListener)
    val content = findContentByEmulatorId(emulator.emulatorId) ?: return false
    savedUiState.remove(content.deviceId)
    content.removeAndDispose()
    return true
  }

  private fun removePhysicalDevicePanel(serialNumber: String) {
    deviceClients.remove(serialNumber)?.let {
      deviceClientRegistry.removeDeviceClient(serialNumber, this@StreamingToolWindowManager, disconnected = true)
      updateMirroringHandlesFlow()
    }
    val content = findContentBySerialNumberOfPhysicalDevice(serialNumber) ?: return
    logger.info("Device ${content.tabName} ($serialNumber) has disconnected")
    savedUiState.remove(content.deviceId)
    content.removeAndDispose()
  }

  private fun createEmptyStatePanel() {
    val panel =
      try {
        EmptyStatePanel(project, this)
      } catch (_: IncorrectOperationException) {
        // This object has been disposed already.
        return
      }
    val contentFactory = ContentFactory.getInstance()
    val content = contentFactory.createContent(panel, null, false).apply { isCloseable = false }
    val contentManager = toolWindow.contentManager
    try {
      contentManager.addContent(content)
      contentManager.setSelectedContent(content)
      showToolWindowName()
    } catch (_: IncorrectOperationException) {
      // Content manager has been disposed already.
      Disposer.dispose(content)
    }
  }

  private fun viewSelectionChanged() {
    for (contentManager in contentManagers) {
      for (i in 0 until contentManager.contentCount) {
        val content = contentManager.getContent(i) ?: break
        val panel = content.component
        if (panel is AbstractDevicePanel<*>) {
          if (content.isSelected) {
            createContentIfNecessary(panel)
          } else {
            if (panel.hasContent) {
              // The panel is no longer visible - destroy its content.
              savedUiState[panel.id] = panel.destroyContent()
            }
          }
        }
      }
    }

    updatePairedDevicesLayouts()
  }

  private fun createContentIfNecessary(panel: AbstractDevicePanel<*>) {
    if (!panel.hasContent) {
      // The panel became visible - create its content.
      panel.createContent(deviceFrameVisible, savedUiState.remove(panel.id))
      // Synchronize toolbar visibility and orientation across panels.
      panel.toolbarPlacement = toolbarPlacement
    }
  }

  private fun updatePairedDevicesLayouts() {
    val devices = deviceProvisioner.devices.value
    val deviceHandleContentPairs = buildContentDeviceHandleMapping(devices).toList()

    val layoutStorage = PairedDevicesLayoutStorage.getInstance()
    for ((content, device) in deviceHandleContentPairs) {
      val pairedPhoneId = device.pairedPhoneId ?: continue
      val pairedContent = deviceHandleContentPairs.find { it.second.id == pairedPhoneId }?.first ?: continue
      val layoutKey = device.id
      if (content.manager == pairedContent.manager) {
        if (content.isSelected) {
          layoutStorage.setLayout(layoutKey, PairLayout.FIRST_ONLY, 1.0f)
        } else {
          layoutStorage.setLayout(layoutKey, PairLayout.SECOND_ONLY, 0.0f)
        }
      } else {
        val decorator1 = content.component.containingDecorator ?: continue
        val decorator2 = pairedContent.component.containingDecorator ?: continue
        val splitter = decorator1.parent as? Splitter ?: continue
        if (decorator2.parent != splitter) {
          continue
        }
        val naturalOrder = splitter.firstComponent == decorator1
        val side =
          when {
            splitter.isVertical -> if (naturalOrder) PairLayout.TOP else PairLayout.BOTTOM
            else -> if (naturalOrder) PairLayout.LEFT else PairLayout.RIGHT
          }
        val proportion = if (naturalOrder) splitter.proportion else 1.0f - splitter.proportion
        layoutStorage.setLayout(layoutKey, side, proportion)
      }
    }
  }

  private fun buildContentDeviceHandleMapping(devices: Iterable<DeviceHandle>): Sequence<Pair<Content, DeviceHandle>> {
    return sequence {
      for (contentManager in contentManagers) {
        for (i in 0 until contentManager.contentCount) {
          val content = contentManager.getContent(i) ?: continue
          val deviceId = content.deviceId ?: continue
          val device = devices.findByStreamingDeviceId(deviceId) ?: continue
          yield(content to device)
        }
      }
    }
  }

  private fun findContentByDeviceId(deviceId: StreamingDeviceId): Content? = findContent { it.deviceId == deviceId }

  private fun findContentByEmulatorId(emulatorId: EmulatorId): Content? = findContent {
    (it.deviceId as? EmulatorDeviceId)?.emulatorId == emulatorId
  }

  private fun findContentByAvdFolder(avdFolder: Path): Content? = findContent {
    (it.deviceId as? EmulatorDeviceId)?.emulatorId?.avdFolder == avdFolder
  }

  private fun findContentBySerialNumber(serialNumber: String): Content? = findContent { it.deviceId?.serialNumber == serialNumber }

  private fun findContentBySerialNumberOfPhysicalDevice(serialNumber: String): Content? = findContent {
    it.deviceId?.serialNumber == serialNumber && it.component is DeviceToolWindowPanel
  }

  private fun findContent(predicate: (Content) -> Boolean): Content? {
    for (contentManager in contentManagers) {
      for (i in 0 until contentManager.contentCount) {
        val content = contentManager.getContent(i) ?: break
        if (predicate(content)) {
          return content
        }
      }
    }
    // Diagnostics and workaround for b/505398395.
    for (content in toolWindow.contentManager.contentsRecursively) {
      if (predicate(content)) {
        val contentManager = content.manager
        val message =
          when {
            contentManager in contentManagers ->
              "b/505398395 Content manager ${contentManager.simpleId} is registered but ${content.tracingId} was missed contentManagers.size: ${contentManagers.size}"
            else ->
              "b/505398395 Found unregistered content manager ${contentManager.simpleId} owning ${content.tracingId} contentManagers.size: ${contentManagers.size}"
          }
        dumpTraceAndShowNotification(message)
        repairContentManagesBookkeeping()
        return content
      }
    }
    return null
  }

  private fun dumpTraceAndShowNotification(message: String) {
    val trace = FlightRecorder.getAndClear()
    if (trace.isEmpty()) {
      logger.info("$message - no content managers registered")
      return
    }

    val log = buildString {
      appendLine(message)
      appendLine("--- Content manager registration trace: ---")
      trace.forEach { appendLine(it) }
    }
    logger.info(log)

    if (ApplicationManager.getApplication().isInternal) {
      RUNNING_DEVICES_NOTIFICATION_GROUP.createNotification(
          "Internal error detected. Attach idea.log to b/505398395.",
          NotificationType.ERROR,
        )
        .notify(project)
    }
  }

  private fun repairContentManagesBookkeeping() {
    for (content in toolWindow.contentManager.contentsRecursively) {
      content.manager?.let { adoptContentManager(it) }
    }
  }

  private fun updateLiveIndicator() {
    val embeddedEmulatorsRunning = RunningEmulatorCatalog.getInstance().emulators.find { it.emulatorId.isEmbedded } != null
    setLiveIndicator(embeddedEmulatorsRunning || !deviceClientRegistry.isEmpty())
  }

  private fun setLiveIndicator(live: Boolean) {
    toolWindow.setIcon(if (live) LIVE_ICON else INACTIVE_ICON)
  }

  private fun showToolWindowName() {
    toolWindow.decorator.putClientProperty(ToolWindowContentUi.HIDE_ID_LABEL, null)
    toolWindow.updateContentUi()
  }

  private fun hideToolWindowName() {
    toolWindow.decorator.putClientProperty(ToolWindowContentUi.HIDE_ID_LABEL, "true")
    toolWindow.updateContentUi()
  }

  @AnyThread
  override fun emulatorAdded(emulator: EmulatorController) {
    if (emulator.emulatorId.isEmbedded && emulator.emulatorConfig.isValid) {
      invokeLater {
        updateLiveIndicator()
        if (contentShown && emulators.add(emulator)) {
          addEmulatorPanel(emulator)
        }
      }
    }
  }

  @AnyThread
  override fun emulatorRemoved(emulator: EmulatorController) {
    if (emulator.emulatorId.isEmbedded) {
      invokeLater {
        emulators.remove(emulator)
        removeEmulatorPanel(emulator)
      }
    }
  }

  override fun deviceClientAdded(client: DeviceClient, requester: Any?) {
    if (requester != this) {
      val serialNumber = client.deviceSerialNumber
      if (findContentBySerialNumberOfPhysicalDevice(serialNumber) == null) {
        val handle = onlineDevices[serialNumber]?.handle ?: return
        adoptDeviceClient(serialNumber, handle) { client }
        startMirroring(serialNumber, handle, client.deviceConfig, ActivationLevel.CREATE_TAB)
      }
    }
  }

  override fun deviceClientRemoved(client: DeviceClient, requester: Any?, disconnected: Boolean) {
    val serialNumber = client.deviceSerialNumber
    if (requester != this && deviceClients[serialNumber]?.client == client) {
      if (disconnected) {
        onlineDevices[serialNumber]?.let {
          disconnectedStaleDevices[serialNumber] = it.state.connectedDevice
          onlineDevices = onlineDevices - serialNumber
        }
        if (contentShown) {
          rememberDisconnectedDevice(serialNumber)
        }
        removePhysicalDevicePanel(serialNumber)
      } else {
        deactivateMirroring(serialNumber)
      }
    }
    updateLiveIndicator()
  }

  private fun panelClosed(panel: DeviceToolWindowPanel) {
    val serialNumber = panel.deviceSerialNumber
    val client = panel.deviceClient
    if (deviceClients[serialNumber]?.client !== client) {
      return
    }
    val deactivationAction =
      when {
        isLocalEmulator(serialNumber) -> null // Don't stop the mirrored standalone emulator.
        else -> panel.deviceHandle.deactivationAction?.takeIf { it.presentation.value.enabled }
      }
    if (deactivationAction == null) {
      stopMirroring(serialNumber)
      return
    }
    deactivatingClients.add(client)
    // Keep a detached scope so in-flight Firebase/DirectAccess reservation teardown is not cancelled on tool window/project disposal.
    CoroutineScope(Dispatchers.IO).launch {
      try {
        deactivationAction.deactivate()
      } catch (e: Exception) {
        when (e) {
          is DeviceActionDisabledException,
          is DeviceActionCanceledException -> logger.info("Unable to deactivate $serialNumber after closing its tab: ${e.message}")
          is CancellationException -> {
            logger.info("Deactivation of $serialNumber was cancelled after closing its tab: ${e.message}")
            throw e
          }
          else -> logger.warn("Failed to deactivate $serialNumber after closing its tab", e)
        }
      } finally {
        invokeLater {
          deactivatingClients.remove(client)
          if (deviceClients[serialNumber]?.client === client && findContentBySerialNumberOfPhysicalDevice(serialNumber) == null) {
            stopMirroring(serialNumber)
          }
        }
      }
    }
  }

  private fun deactivateMirroring(serialNumber: String) {
    // Remove from deviceClients before disposing the tab so panelClosed() does not trigger a duplicate deactivate().
    val removedClient = deviceClients.remove(serialNumber)
    findContentBySerialNumberOfPhysicalDevice(serialNumber)?.removeAndDispose()
    removedClient?.let { finishStopMirroring(serialNumber, it) }
  }

  private fun stopMirroring(serialNumber: String) {
    deviceClients.remove(serialNumber)?.let { finishStopMirroring(serialNumber, it) }
  }

  private fun finishStopMirroring(serialNumber: String, clientWithHandle: DeviceClientWithHandle) {
    devicesExcludedFromMirroring[serialNumber] =
      DeviceDescription(
        clientWithHandle.client.deviceName,
        serialNumber,
        clientWithHandle.handle,
        clientWithHandle.client.deviceConfig,
      )
    deviceClientRegistry.removeDeviceClient(serialNumber, this@StreamingToolWindowManager)
    updateMirroringHandlesFlow()
  }

  private fun ToolWindow.activate(activation: ActivationLevel) {
    if (isVisible) {
      if (activation >= ActivationLevel.ACTIVATE_TAB) {
        activate(null)
      }
    } else {
      show {
        if (activation >= ActivationLevel.ACTIVATE_TAB) {
          activate(null)
        }
      }
    }
  }

  override fun getDevicesExcludedFromMirroring(): Collection<DeviceDescription> = devicesExcludedFromMirroring.values

  override fun hasContentForAvd(avdFolder: Path): Boolean = findContentByAvdFolder(avdFolder) != null

  override fun activateMirroring(deviceDescription: DeviceDescription, contentManager: ContentManager?) {
    val serialNumber = deviceDescription.serialNumber
    if (serialNumber !in deviceClients) {
      startMirroringIfConfirmed(
        serialNumber,
        deviceDescription.handle,
        deviceDescription.config,
        ActivationLevel.ACTIVATE_TAB,
        contentManager,
      )
    }
  }

  @AnyThread
  override fun onAvdStarting(avdId: String, avdFolder: Path, contentManager: ContentManager?) {
    if (contentManager != null) {
      recentAvdStartRequesters.put(avdId, contentManager)
      alarm.addRequest(recentAvdStartRequesters::cleanUp, ATTENTION_REQUEST_EXPIRATION.inWholeMilliseconds)
    }
    // Delay the onEmulatorHeadsUp call slightly to make it more likely that the emulator will
    // have registered itself by the time of the call.
    alarm.addRequest({ onEmulatorHeadsUp(avdFolder, ActivationLevel.ACTIVATE_TAB) }, 200)
  }

  override fun onRemoteDeviceStarting(device: DeviceHandle, contentManager: ContentManager?) {
    if (contentManager != null) {
      recentRemoteDeviceRequesters.put(device, contentManager)
      alarm.addRequest(recentRemoteDeviceRequesters::cleanUp, REMOTE_DEVICE_REQUEST_EXPIRATION.inWholeMilliseconds)
    }
  }

  private fun activateMirroring(serialNumber: String, handle: DeviceHandle, config: DeviceConfiguration, activation: ActivationLevel) {
    if (contentShown) {
      val contentManager: ContentManager? =
        when {
          handle.reservationAction == null -> null
          else -> recentRemoteDeviceRequesters.remove(handle)
        }
      recentAttentionRequests.invalidate(serialNumber)
      if (serialNumber !in deviceClients && serialNumber !in devicesExcludedFromMirroring) {
        startMirroringIfConfirmed(serialNumber, handle, config, activation, contentManager)
      } else if (activation >= ActivationLevel.SELECT_TAB) {
        onPhysicalDeviceHeadsUp(serialNumber, activation)
      }
    } else if (activation >= ActivationLevel.SHOW_TOOL_WINDOW) {
      startMirroringIfConfirmed(serialNumber, handle, config, activation)
      toolWindow.activate(activation)
    }
  }

  private fun startMirroringIfConfirmed(
    serialNumber: String,
    handle: DeviceHandle,
    config: DeviceConfiguration,
    activation: ActivationLevel,
    contentManager: ContentManager? = null,
  ) {
    // Reservable devices are assumed to be privacy protected.
    if (deviceMirroringSettings.confirmationDialogShown || handle.reservationAction != null) {
      startMirroring(serialNumber, handle, config, activation, contentManager)
    } else if (!mirroringConfirmationDialogShowing) { // Ignore a recursive call inside the dialog's event loop.
      mirroringConfirmationDialogShowing = true
      val title = "About to Start Mirroring of ${config.deviceName}"
      val exitCode = MirroringConfirmationDialog(title).createWrapper(project).apply { show() }.exitCode
      mirroringConfirmationDialogShowing = false
      if (exitCode == MirroringConfirmationDialog.ACCEPT_EXIT_CODE) {
        deviceMirroringSettings.confirmationDialogShown = true
        startMirroring(serialNumber, handle, config, activation, contentManager)
      }
    }
  }

  private fun startMirroring(
    serialNumber: String,
    deviceHandle: DeviceHandle,
    config: DeviceConfiguration,
    activation: ActivationLevel,
    contentManager: ContentManager? = null,
  ) {
    val deviceClient = getOrCreateDeviceClient(serialNumber, deviceHandle, config)
    startMirroring(serialNumber, deviceClient, deviceHandle, activation, contentManager)
  }

  private fun startMirroring(
    serialNumber: String,
    deviceClient: DeviceClient,
    deviceHandle: DeviceHandle,
    activation: ActivationLevel,
    contentManager: ContentManager? = null,
  ) {
    if (onlineDevices[serialNumber]?.state?.isOnline() == true) {
      if (contentShown) {
        updateMirroringHandlesFlow()
        deviceClient.establishAgentConnectionWithoutVideoStreamAsync(project) // Start the agent and connect to it proactively.
        val panel = DeviceToolWindowPanel(toolWindow.disposable, project, deviceHandle, deviceClient, toolbarPlacement)
        val content = addPanel(panel, contentManager)
        if (activation >= ActivationLevel.SELECT_TAB && content != null) {
          content.select(activation)
        }
      }
      if (activation >= ActivationLevel.SHOW_TOOL_WINDOW) {
        if (!contentShown) {
          recentAttentionRequests.put(serialNumber, activation)
        }
        toolWindow.activate(activation)
      }
    }
  }

  private fun updateMirroringHandlesFlow() {
    if (project.isDisposed) {
      return
    }
    val mirroringHandles = mutableMapOf<DeviceHandle, MirroringHandle>()
    for (device in devicesExcludedFromMirroring.values) {
      if (device.handle.reservationAction == null) {
        mirroringHandles[device.handle] = MirroringActivator(device)
      }
    }
    for ((client, handle) in deviceClients.values) {
      if (handle.reservationAction == null) {
        mirroringHandles[handle] = MirroringDeactivator(client.deviceSerialNumber)
      }
    }
    project.service<MirroringManager>().mirroringHandles.value = mirroringHandles
  }

  @AnyThread
  private fun deviceConnected(serialNumber: String, device: ConnectedDevice) {
    val config = DeviceConfiguration(device.state.properties, useTitleAsName = isLocalEmulator(serialNumber))
    invokeLaterIfNeeded { deviceConnected(serialNumber, device.handle, config) }
  }

  private fun deviceConnected(serialNumber: String, deviceHandle: DeviceHandle, config: DeviceConfiguration) {
    if (onlineDevices[serialNumber]?.state?.isOnline() == true && serialNumber !in deviceClients) {
      val existingClient = deviceClientRegistry.getDeviceClient(serialNumber)
      val activation =
        maxOf(
          maxOf(recentAttentionRequests.remove(serialNumber), recentDisconnections.remove(serialNumber)),
          when {
            deviceMirroringSettings.activateOnConnection -> ActivationLevel.SHOW_TOOL_WINDOW
            existingClient != null -> ActivationLevel.CREATE_TAB
            else -> null
          },
        )
      if (activation == null) {
        // The device is excluded from mirroring.
        val deviceDescription = devicesExcludedFromMirroring[serialNumber]
        if (deviceDescription == null) {
          devicesExcludedFromMirroring[serialNumber] = DeviceDescription(config.deviceName, serialNumber, deviceHandle, config)
          updateMirroringHandlesFlow()
        }
      } else {
        if (existingClient != null && !contentShown) {
          adoptDeviceClient(serialNumber, deviceHandle) { existingClient }
        }
        activateMirroring(serialNumber, deviceHandle, config, activation)
      }
    }
  }

  private fun rememberDisconnectedDevice(serialNumber: String) {
    val content = findContentBySerialNumberOfPhysicalDevice(serialNumber) ?: return
    val activation =
      when {
        content.component.containsFocus() -> ActivationLevel.ACTIVATE_TAB
        content.isSelected -> ActivationLevel.SELECT_TAB
        else -> ActivationLevel.CREATE_TAB
      }
    recentDisconnections.put(serialNumber, activation)
    alarm.addRequest(recentDisconnections::cleanUp, AUTO_RECONNECTION_TIMEOUT.inWholeMilliseconds)
  }

  private fun getOrCreateDeviceClient(serialNumber: String, deviceHandle: DeviceHandle, config: DeviceConfiguration): DeviceClient {
    return adoptDeviceClient(serialNumber, deviceHandle) {
        deviceClientRegistry.getOrCreateDeviceClient(serialNumber, this@StreamingToolWindowManager) {
          DeviceClient(deviceHandle.id, serialNumber, config, config.deviceProperties.primaryAbi.toString()).apply {
            establishAgentConnectionWithoutVideoStreamAsync(project)
          }
        }
      }
      .client
  }

  private fun adoptDeviceClient(
    serialNumber: String,
    deviceHandle: DeviceHandle,
    clientSupplier: Supplier<DeviceClient>,
  ): DeviceClientWithHandle {
    var clientWithHandle = deviceClients[serialNumber]
    if (clientWithHandle == null) {
      clientWithHandle = DeviceClientWithHandle(clientSupplier.get(), deviceHandle)
      deviceClients[serialNumber] = clientWithHandle
      devicesExcludedFromMirroring.remove(serialNumber)
      updateMirroringHandlesFlow()
    }
    return clientWithHandle
  }

  @AnyThread
  private fun launchOnEdt(block: suspend CoroutineScope.() -> Unit) {
    toolWindowScope.launch(Dispatchers.EDT) { block() }
  }

  @AnyThread
  private fun invokeLater(@UiThread block: () -> Unit) {
    EventQueue.invokeLater {
      if (toolWindowScope.isActive) {
        block()
      }
    }
  }

  @AnyThread
  @Suppress("WrongThread") // b/379742474
  private fun invokeLaterIfNeeded(@UiThread block: () -> Unit) {
    if (EventQueue.isDispatchThread()) {
      block()
    } else {
      invokeLater(block)
    }
  }

  @AnyThread
  private inner class MyToolWindowManagerListener : ToolWindowManagerListener {

    private var wasDetached = toolWindow.isDetached
    private var lastDockedSize: Dimension? = null

    init {
      val decorator = toolWindow.decorator
      decorator.addHierarchyListener { event ->
        if (event.changeFlags and HierarchyEvent.PARENT_CHANGED.toLong() != 0L) {
          if (!toolWindow.isDetached && decorator.width > 0 && decorator.height > 0) {
            lastDockedSize = decorator.size
          }
        }
      }
    }

    override fun stateChanged(toolWindowManager: ToolWindowManager, toolWindow: ToolWindow, changeType: ToolWindowManagerEventType) {
      if (toolWindow != this@StreamingToolWindowManager.toolWindow) {
        return
      }

      when (changeType) {
        ActivateToolWindow,
        ShowToolWindow,
        HideToolWindow,
        MovedOrResized,
        SetToolWindowType -> {
          toolWindowManager.invokeLater {
            if (!toolWindow.isDisposed) {
              if (toolWindow.isVisible) {
                val isDetached = toolWindow.isDetached
                val becameDetached = isDetached && !wasDetached
                wasDetached = isDetached
                initialContentUpdate = true
                try {
                  onToolWindowShown()
                } finally {
                  initialContentUpdate = false
                }
                if (becameDetached) {
                  val preDetachedSize = lastDockedSize
                  lastDockedSize = null
                  ToolWindowSizeOptimizer.optimizeSize(this@StreamingToolWindowManager.toolWindow, preDetachedSize)
                }
              } else {
                if (!toolWindow.isDetached) {
                  wasDetached = false
                }
                onToolWindowHidden()
              }
            }
          }
        }
        else -> {}
      }
    }
  }

  @AnyThread
  private inner class MyDeviceHeadsUpListener : DeviceHeadsUpListener {

    override fun userInvolvementRequired(deviceSerialNumber: String, project: Project) {
      onDeviceHeadsUp(deviceSerialNumber, ActivationLevel.ACTIVATE_TAB, project)
    }

    override fun userInvolvementRequired(device1SerialNumber: String, device2SerialNumber: String, project: Project) {
      if (project == toolWindow.project) {
        invokeLaterIfNeeded { showInSplitView(device1SerialNumber, device2SerialNumber) }
      }
    }

    @UiThread
    private fun showInSplitView(device1SerialNumber: String, device2SerialNumber: String) {
      if (!toolWindow.isVisible) {
        toolWindow.show { ToolWindowManager.getInstance(project).invokeLater { showInSplitView(device1SerialNumber, device2SerialNumber) } }
        return
      }
      val content1 = findContentBySerialNumber(device1SerialNumber) ?: return
      val content2 = findContentBySerialNumber(device2SerialNumber) ?: return

      if (content1.manager == content2.manager) {
        val contentManager = content1.manager ?: return
        val decorator = contentManager.component.containingDecorator as? InternalDecoratorImpl ?: return
        val panel1 = content1.component as AbstractDevicePanel<*>
        val panel2 = content2.component as AbstractDevicePanel<*>
        createContentIfNecessary(panel1)
        createContentIfNecessary(panel2)
        val pairLayout = computeOptimalSplitLayout(contentManager, panel1, panel2) ?: SimplePairLayout(PairLayout.BOTTOM, 0.5f)
        decorator.splitWithContent(content2, pairLayout.side, -1)
        (content1.component.containingDecorator?.parent as? Splitter)?.proportion = pairLayout.splitRatio
      }

      content1.select(ActivationLevel.ACTIVATE_TAB)
      content2.select(ActivationLevel.ACTIVATE_TAB)
      pairedDevicesLayoutUpdateRequired = true
    }

    override fun launchingApp(deviceSerialNumber: String, project: Project) {
      val activate =
        if (isNonMirrorableLocalEmulator(deviceSerialNumber)) emulatorSettings.activateOnAppLaunch
        else deviceMirroringSettings.activateOnAppLaunch
      if (activate) {
        onDeviceHeadsUp(deviceSerialNumber, ActivationLevel.SELECT_TAB, project)
      }
    }

    override fun launchingTest(deviceSerialNumber: String, project: Project) {
      val activate =
        if (isNonMirrorableLocalEmulator(deviceSerialNumber)) emulatorSettings.activateOnTestLaunch
        else deviceMirroringSettings.activateOnTestLaunch
      if (activate) {
        onDeviceHeadsUp(deviceSerialNumber, ActivationLevel.SELECT_TAB, project)
      }
    }

    private fun isNonMirrorableLocalEmulator(deviceSerialNumber: String): Boolean {
      return isLocalEmulator(deviceSerialNumber) &&
        deviceSerialNumber !in deviceClients &&
        deviceSerialNumber !in devicesExcludedFromMirroring
    }
  }

  private inner class ToggleDeviceFrameAction : ToggleAction("Show Device Frame"), DumbAware {

    override fun update(event: AnActionEvent) {
      super.update(event)
      event.presentation.isEnabledAndVisible =
        findContent { content ->
          (content.component as? EmulatorToolWindowPanel).let { it?.emulator?.emulatorConfig?.skinFolder != null && it.hasContent }
        } != null
    }

    override fun isSelected(event: AnActionEvent): Boolean {
      return deviceFrameVisible
    }

    override fun setSelected(event: AnActionEvent, state: Boolean) {
      deviceFrameVisible = state
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
  }

  private inner class ToggleZoomToolbarAction : ToggleAction("Show Zoom Controls"), DumbAware {

    override fun isSelected(event: AnActionEvent): Boolean {
      return zoomToolbarIsVisible
    }

    override fun setSelected(event: AnActionEvent, state: Boolean) {
      zoomToolbarIsVisible = state
    }

    override fun update(event: AnActionEvent) {
      super.update(event)
      // Enabled only for non-XR devices.
      event.presentation.isEnabledAndVisible = event.toolWindowContents.find { it.isSelected && it.component.isNonXrDevicePanel() } != null
    }

    private fun JComponent.isNonXrDevicePanel(): Boolean = this is AbstractDevicePanel<*> && deviceType != DeviceType.XR_HEADSET

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
  }

  private inner class ToolbarPlacementActionGroup : DefaultActionGroup("Toolbar Placement", true), DumbAware {
    init {
      for (placement in ToolbarPlacement.entries) {
        add(SetToolbarPlacementAction(placement))
      }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
  }

  private inner class SetToolbarPlacementAction(val placement: ToolbarPlacement) : ToggleAction(placement.label), DumbAware {

    init {
      templatePresentation.keepPopupOnPerform = KeepPopupOnPerform.Never
    }

    override fun isSelected(event: AnActionEvent): Boolean = toolbarPlacement == placement

    override fun setSelected(event: AnActionEvent, state: Boolean) {
      if (state) {
        toolbarPlacement = placement
      }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
  }

  private inner class PhysicalDeviceWatcher(disposableParent: Disposable) : Disposable {
    private val coroutineScope: CoroutineScope

    init {
      Disposer.register(disposableParent, this)
      val executor = createBoundedApplicationPoolExecutor("EmulatorToolWindowManager.PhysicalDeviceWatcher", 1)
      coroutineScope = createCoroutineScope(executor.asCoroutineDispatcher())
      coroutineScope.launch {
        deviceProvisioner.mirrorableDevicesBySerialNumber().collect { newOnlineDevices ->
          invokeLaterIfNeeded {
            disconnectedStaleDevices.entries.removeIf { (serial, staleDevice) ->
              val current = newOnlineDevices[serial]
              current == null || !current.state.isOnline() || current.state.connectedDevice !== staleDevice
            }
            onlineDevices = newOnlineDevices.filter { (serial, device) ->
              device.state.isOnline() && device.state.connectedDevice !== disconnectedStaleDevices[serial]
            }
            onlineDevicesChanged()
          }
        }
      }
    }

    @UiThread
    private fun onlineDevicesChanged() {
      val removedExcluded = devicesExcludedFromMirroring.keys.retainAll(onlineDevices.keys)
      val removed = deviceClients.keys.minus(onlineDevices.keys)
      if (removed.isNotEmpty()) {
        for (device in removed) {
          if (contentShown) {
            rememberDisconnectedDevice(device)
          }
          removePhysicalDevicePanel(device)
        }
      }

      if (removedExcluded || removed.isNotEmpty()) {
        updateMirroringHandlesFlow()
      }

      for ((serialNumber, device) in onlineDevices) {
        if (serialNumber !in deviceClients && serialNumber !in devicesExcludedFromMirroring) {
          coroutineScope.launch { deviceConnected(serialNumber, device) }
        }
      }

      if (!contentShown) {
        toolWindowScope.launch(Dispatchers.IO) {
          RunningEmulatorCatalog.getInstance().updateNow().await()
          invokeLater { updateLiveIndicator() }
        }
      }
    }

    override fun dispose() {
      deviceClients.clear()
      disconnectedStaleDevices.clear()
      updateMirroringHandlesFlow()
    }
  }

  private data class DeviceClientWithHandle(val client: DeviceClient, val handle: DeviceHandle)

  private inner class MirroringActivator(private val device: DeviceDescription) : MirroringHandle {

    override val mirroringState: MirroringState
      get() = MirroringState.INACTIVE

    override fun toggleMirroring() {
      activateMirroring(device)
    }

    override fun toString(): String {
      return "MirroringActivator for ${device.serialNumber}"
    }
  }

  private inner class MirroringDeactivator(private val serialNumber: String) : MirroringHandle {

    override val mirroringState: MirroringState
      get() = MirroringState.ACTIVE

    override fun toggleMirroring() {
      deactivateMirroring(serialNumber)
    }

    override fun toString(): String {
      return "MirroringDeactivator for $serialNumber"
    }
  }
}

private val logger = Logger.getInstance(StreamingToolWindowManager::class.java)

private class ConnectedDevice(val handle: DeviceHandle, val state: DeviceState.Connected)

private fun DeviceProvisioner.mirrorableDevicesBySerialNumber(): Flow<Map<String, ConnectedDevice>> {
  return connectedDevices().map { connectedDevices ->
    connectedDevices.filter { it.state.isMirrorable() }.associateBy { it.state.serialNumber }
  }
}

private fun DeviceProvisioner.connectedDevices(): Flow<List<ConnectedDevice>> {
  return mapStateNotNull { handle, state -> (state as? DeviceState.Connected)?.let { ConnectedDevice(handle, it) } }
}

private suspend fun DeviceState.Connected.isMirrorable(): Boolean {
  if (!isOnline()) {
    return false
  }

  val deviceSerialNumber = serialNumber
  if (properties.emulatorType == EmulatorType.GOLDFISH) {
    if (isLocalEmulator(deviceSerialNumber)) { // Local virtual device.
      if (!StudioFlags.DEVICE_MIRRORING_STANDALONE_EMULATORS.get()) {
        return false
      }
      val emulators = RunningEmulatorCatalog.getInstance().updateNow().await()
      val emulator = emulators.find { "emulator-${it.emulatorId.serialPort}" == deviceSerialNumber }
      if (emulator == null || emulator.emulatorId.isEmbedded) {
        return false
      }
    } else { // Remote virtual device.
      if (!StudioFlags.DEVICE_MIRRORING_REMOTE_EMULATORS.get()) {
        return false
      }
    }
  }

  val apiLevel = properties.androidVersion?.androidApiLevel?.majorVersion ?: SdkVersionInfo.HIGHEST_KNOWN_STABLE_API
  // Mirroring is supported for API >= 26. Wear OS devices with API < 30 don't support VP8/VP9 video encoders.
  return apiLevel >= 26 && (properties.deviceType != DeviceType.WEAR || apiLevel >= 30) && properties.primaryAbi != null
}

private val DeviceState.Connected.serialNumber: String
  get() = connectedDevice.serialNumber

private fun ContentManager.addSelectedPanelDataProvider() {
  addUiDataProvider { sink -> DataSink.uiDataSnapshot(sink, selectedContent?.component) }
}

private val ContentManager.placeholderContent: Content?
  get() {
    val content = if (contentCount == 1) getContent(0) else return null
    return if (content?.deviceId == null) content else null
  }

private fun Content.select(activation: ActivationLevel) {
  manager?.setSelectedContent(this, activation >= ActivationLevel.ACTIVATE_TAB)
}

private fun Content.removeAndDispose() {
  manager?.removeContent(this, true)
}

private fun isLocalEmulator(deviceSerialNumber: String) = deviceSerialNumber.startsWith("emulator-")

private fun shortenTitleText(title: String): String = StringUtil.shortenTextWithEllipsis(title, 25, 6)

private enum class ActivationLevel {
  /** Create tab, but don't select it and don't show the tool window if hidden. */
  CREATE_TAB,
  /** Create tab and show the tool window if hidden. */
  SHOW_TOOL_WINDOW,
  /** Create tab, show the tool window if hidden and select the new tab. */
  SELECT_TAB,
  /** Create tab, show the tool window if hidden, select the new tab and focus on it. */
  ACTIVATE_TAB,
}

private fun maxOf(a: ActivationLevel?, b: ActivationLevel?): ActivationLevel? {
  return when {
    b == null -> a
    a == null -> b
    else -> kotlin.comparisons.maxOf(a, b)
  }
}

private fun <K : Any, V> buildCache(expiration: Duration): Cache<K, V> =
  Caffeine.newBuilder().expireAfterWrite(expiration.toJavaDuration()).build()

private fun <K : Any, V> buildWeakCache(expiration: Duration): Cache<K, V> =
  Caffeine.newBuilder().weakKeys().weakValues().expireAfterWrite(expiration.toJavaDuration()).build()

private fun <K : Any, V> Cache<K, V>.remove(key: K): V? = getIfPresent(key)?.also { invalidate(key) }

private var Content.deviceId: StreamingDeviceId?
  get() = CONTENT_DEVICE_ID_KEY.get(this)
  set(deviceId) = CONTENT_DEVICE_ID_KEY.set(this, deviceId)

private val StreamingDeviceId.avdFolder: Path?
  get() = (this as? EmulatorDeviceId)?.emulatorId?.avdFolder

private val Content?.tracingId: String
  get() = "$simpleId ${this?.description}"

private val Content?.temporarilyRemoved: String
  get() = if (Content.TEMPORARY_REMOVED_KEY.get(this, false)) "temporarily removed" else ""
