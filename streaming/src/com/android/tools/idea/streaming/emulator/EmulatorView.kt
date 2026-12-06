/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.idea.streaming.emulator

import com.android.SdkConstants.PRIMARY_DISPLAY_ID
import com.android.annotations.concurrency.GuardedBy
import com.android.annotations.concurrency.Slow
import com.android.annotations.concurrency.UiThread
import com.android.emulator.ImageConverter
import com.android.emulator.control.DisplayModeValue
import com.android.emulator.control.Image as ImageMessage
import com.android.emulator.control.ImageFormat
import com.android.emulator.control.InputEvent as InputEventMessage
import com.android.emulator.control.KeyboardEvent.KeyEventType
import com.android.emulator.control.MouseEvent as MouseEventMessage
import com.android.emulator.control.Posture.PostureValue
import com.android.emulator.control.Touch
import com.android.emulator.control.Touch.EventExpiration.NEVER_EXPIRE
import com.android.emulator.control.TouchEvent
import com.android.emulator.control.WheelEvent
import com.android.ide.common.util.Cancelable
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.tools.adtui.ImageUtils.ALPHA_MASK
import com.android.tools.adtui.common.AdtUiCursorType
import com.android.tools.adtui.common.AdtUiCursorsProvider
import com.android.tools.adtui.device.SkinDefinition
import com.android.tools.adtui.device.SkinLayout
import com.android.tools.adtui.util.rotatedByQuadrants
import com.android.tools.adtui.util.scaled
import com.android.tools.adtui.util.toWxH
import com.android.tools.analytics.toProto
import com.android.tools.idea.avdmanager.RunningAvdTracker
import com.android.tools.idea.concurrency.createCoroutineScope
import com.android.tools.idea.concurrency.executeOnPooledThread
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.flags.StudioFlags.EMBEDDED_EMULATOR_TRACE_SCREENSHOTS
import com.android.tools.idea.protobuf.TextFormat.shortDebugString
import com.android.tools.idea.streaming.EmulatorSettings
import com.android.tools.idea.streaming.EmulatorSettingsListener
import com.android.tools.idea.streaming.core.AbstractDisplayView
import com.android.tools.idea.streaming.core.BUTTON_MASK
import com.android.tools.idea.streaming.core.CTRL_SHIFT_DOWN_MASK
import com.android.tools.idea.streaming.core.DetachedToolWindowReshaper
import com.android.tools.idea.streaming.core.RUNNING_DEVICES_NOTIFICATION_GROUP
import com.android.tools.idea.streaming.core.StreamingDeviceId
import com.android.tools.idea.streaming.core.buttonToMask
import com.android.tools.idea.streaming.core.constrainInside
import com.android.tools.idea.streaming.core.isMouseInside
import com.android.tools.idea.streaming.core.mouseLocation
import com.android.tools.idea.streaming.core.scaledDown
import com.android.tools.idea.streaming.core.scaledUnbiased
import com.android.tools.idea.streaming.emulator.EmulatorConfiguration.DisplayMode
import com.android.tools.idea.streaming.emulator.EmulatorConfiguration.Feature
import com.android.tools.idea.streaming.emulator.EmulatorController.ConnectionState
import com.android.tools.idea.streaming.emulator.EmulatorController.ConnectionStateListener
import com.android.tools.idea.streaming.emulator.actions.EnvironmentTracker
import com.android.tools.idea.streaming.emulator.actions.is360
import com.android.tools.idea.streaming.emulator.xr.EmulatorXrInputController
import com.android.tools.idea.streaming.xr.AbstractXrInputController.Companion.INPUT_MODE_PROPERTY
import com.android.tools.idea.streaming.xr.XrInputMode
import com.google.protobuf.TextFormat.shortDebugString
import com.intellij.ide.ActivityTracker
import com.intellij.ide.ui.LafManagerListener
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionWrapperUtil
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions.ACTION_COPY
import com.intellij.openapi.actionSystem.IdeActions.ACTION_CUT
import com.intellij.openapi.actionSystem.IdeActions.ACTION_DELETE
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_BACKSPACE
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_ENTER
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_ESCAPE
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_LEFT
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_LEFT_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_PAGE_DOWN
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_PAGE_DOWN_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_PAGE_UP
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_PAGE_UP_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_RIGHT
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_RIGHT_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_UP
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_CARET_UP_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_LINE_END
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_LINE_END_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_LINE_START
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_MOVE_LINE_START_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_NEXT_WORD
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_NEXT_WORD_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_PREVIOUS_WORD
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_PREVIOUS_WORD_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_TAB
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_TEXT_END
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_TEXT_END_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_TEXT_START
import com.intellij.openapi.actionSystem.IdeActions.ACTION_EDITOR_TEXT_START_WITH_SELECTION
import com.intellij.openapi.actionSystem.IdeActions.ACTION_PASTE
import com.intellij.openapi.actionSystem.IdeActions.ACTION_REDO
import com.intellij.openapi.actionSystem.IdeActions.ACTION_SELECT_ALL
import com.intellij.openapi.actionSystem.IdeActions.ACTION_UNDO
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.util.Alarm
import com.intellij.util.SofterReference
import com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService
import com.intellij.util.containers.DisposableWrapperList
import com.intellij.xml.util.XmlStringUtil
import java.awt.Cursor
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.Shape
import java.awt.color.ColorSpace
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.InputEvent.BUTTON1_DOWN_MASK
import java.awt.event.InputEvent.BUTTON2_DOWN_MASK
import java.awt.event.InputEvent.BUTTON3_DOWN_MASK
import java.awt.event.InputEvent.CTRL_DOWN_MASK
import java.awt.event.InputEvent.SHIFT_DOWN_MASK
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.KeyEvent.CHAR_UNDEFINED
import java.awt.event.KeyEvent.KEY_PRESSED
import java.awt.event.KeyEvent.KEY_RELEASED
import java.awt.event.KeyEvent.VK_DOWN
import java.awt.event.KeyEvent.VK_KP_DOWN
import java.awt.event.KeyEvent.VK_KP_LEFT
import java.awt.event.KeyEvent.VK_KP_RIGHT
import java.awt.event.KeyEvent.VK_KP_UP
import java.awt.event.KeyEvent.VK_LEFT
import java.awt.event.KeyEvent.VK_RIGHT
import java.awt.event.KeyEvent.VK_UP
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseEvent.BUTTON1
import java.awt.event.MouseEvent.BUTTON3
import java.awt.event.MouseWheelEvent
import java.awt.geom.AffineTransform
import java.awt.geom.Area
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.image.DataBuffer
import java.awt.image.DataBufferInt
import java.awt.image.DirectColorModel
import java.awt.image.Raster
import java.awt.image.SinglePixelPackedSampleModel
import java.beans.PropertyChangeListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import javax.swing.KeyStroke
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.HdrHistogram.Histogram
import org.jetbrains.annotations.VisibleForTesting

/**
 * A view of the Emulator display optionally encased in the device frame.
 *
 * @param disposableParent the disposable parent controlling the lifetime of this view
 * @param emulator the handle of the Emulator
 * @param displayId the ID of the device display
 * @param displaySize the size of the device display; a null value defaults to `emulator.emulatorConfig.displaySize`
 * @param deviceFrameVisible controls visibility of the device frame
 */
internal class EmulatorView(
  disposableParent: Disposable,
  override val emulator: EmulatorController,
  project: Project,
  displayId: Int,
  private val displaySize: Dimension?,
  deviceFrameVisible: Boolean,
) :
  AbstractDisplayView(project, displayId, "StreamingContextMenuVirtualDevice"),
  EmulatorDisplayView,
  ConnectionStateListener,
  EmulatorSettingsListener {

  val log = Logger.getInstance("EmulatorView: ${emulator.emulatorId.avdName} display $displayId")

  override var displayOrientationQuadrants: Int
    get() = screenshotShape.orientation
    internal set(value) {
      if (value != screenshotShape.orientation) {
        requestScreenshotFeed(deviceDisplaySize, value)
      }
    }

  override val deviceId: StreamingDeviceId = emulator.deviceId
  override val deviceType: DeviceType = emulatorConfig.deviceType
  override val apiLevel: Int
    get() = emulatorConfig.api

  private var lastScreenshot: Screenshot? = null
  private var lastActualSize: Dimension? = null
  private var actualSizeOverride: Dimension? = null
  private var requestedDisplaySize: Dimension? = null
  private var requestedOrientationQuadrants: Int? = null
  private var inRequestScreenshotFeed = false
  private val displayTransform = AffineTransform()
  private val screenshotShape: DisplayShape
    get() = lastScreenshot?.displayShape ?: DisplayShape(0, 0, initialOrientation)

  private val initialOrientation: Int
    get() = if (displayId == PRIMARY_DISPLAY_ID) emulatorConfig.initialOrientationQuadrants else 0

  private val deviceDisplayRegion: Rectangle
    get() = screenshotShape.activeDisplayRegion ?: Rectangle(deviceDisplaySize)

  internal val displayMode: DisplayMode?
    get() = screenshotShape.displayMode ?: emulatorConfig.displayModes.firstOrNull()

  override val deviceDisplaySize: Dimension
    get() = screenshotShape.activeDisplayRegion?.size ?: displaySize ?: emulatorConfig.displaySize

  override val hasInnerPart: Boolean
    get() = emulatorConfig.environmentSize != null && emulatorConfig.displayWidth > 0 && emulatorConfig.displayWidth > 0

  override var framing: Framing = if (hasInnerPart) Framing.INNER else Framing.OUTER
    set(value) {
      if (field != value) {
        field = value
        if (lastScreenshot != null) {
          lastActualSize = computeActualSize(value)
        }
        EventQueue.invokeLater { requestScreenshotFeed() }
      }
    }

  private var deviceScaleFactor: Double = 1.0

  /**
   * Gets a chance to handle key events before they are sent to the emulator. Returns true if the event was handled and should not be
   * processed any further. Not called when hardware input is enabled.
   */
  internal var keyEventInterceptor: ((KeyEvent) -> Boolean)? = null

  /** True when the virtual scene camera is actively being controlled (e.g. while holding Shift). */
  internal val isOperatingVirtualSceneCamera: Boolean
    get() = virtualSceneCameraController != null

  internal var canOperateVirtualSceneCamera: () -> Boolean = { true }

  internal var onOperatingVirtualSceneCameraChanged: ((Boolean) -> Unit)? = null

  @get:VisibleForTesting
  var frameTimestampMillis = 0L
    private set

  private var receivedFrameCount: Int = 0
  /** Time of the last frame update in milliseconds since epoch. */
  private var screenshotFeed: Cancelable? = null
  @Volatile private var screenshotReceiver: ScreenshotReceiver? = null

  private val notificationTracker = NotificationTracker.forEmulator(emulator)

  private val coroutineScope = createCoroutineScope()
  private var notificationCollectionJob: Job? = null
  private var environmentCollectionJob: Job? = null

  private val alarm = Alarm(this)

  private val sourceFrameListeners = DisposableWrapperList<SourceFrameListener>()
  private val currentPosture: PostureValue?
    get() = notificationTracker.currentPosture.value?.posture

  var deviceFrameVisible: Boolean = deviceFrameVisible
    set(value) {
      if (field != value) {
        field = value
        if (lastScreenshot != null) {
          lastActualSize = computeActualSize(framing)
        }
        requestScreenshotFeed()
        if (!value) {
          highlightedSkinButtonKey = null
        }
      }
    }

  override val isConnected
    get() = emulator.connectionState == ConnectionState.CONNECTED

  private val emulatorConfig
    get() = emulator.emulatorConfig

  private val streamingSessionTracker = EmulatorStreamingSessionTracker()

  /** The size of the device including frame in device pixels. */
  val sizeWithFrame: Dimension
    get() = computeActualSize(framing, deviceDisplaySize, screenshotShape.orientation)

  override val displayRectangle: Rectangle2D?
    get() {
      val projectionRect = projectionRectangle ?: return null
      val environmentSize = emulatorConfig.environmentSize ?: return projectionRect
      return when {
        emulatorConfig.displayWidth <= 0 || emulatorConfig.displayHeight <= 0 -> null
        else -> {
          val w = emulatorConfig.displayWidth.toDouble() / environmentSize.width * projectionRect.width
          val h = emulatorConfig.displayHeight.toDouble() / environmentSize.height * projectionRect.height
          val x = projectionRect.x + (projectionRect.width - w) / 2
          val y = projectionRect.y + (projectionRect.height - h) / 2
          Rectangle2D.Double(x, y, w, h)
        }
      }
    }

  override fun onMultiTouchModeChanged(enabled: Boolean) {
    if (enabled) {
      if (lastTouchCoordinates != null) {
        startMultiTouchDrag()
      }
    } else {
      mouseListener.terminateDragging()
    }
  }

  private val mouseListener = MyMouseListener()

  /** Last coordinates of the mouse pointer while a touch or multi-touch drag button is pressed inside the display, or null otherwise. */
  private var lastTouchCoordinates: Point? = null

  /** Last mouse coordinates of the mouse cursor if it is inside the view. */
  private var mouseCoordinates: Point? = null
    set(value) {
      if (field != value) {
        field = value
        highlightedSkinButtonKey = if (value == null) null else findSkinButtonContaining(value)
      }
    }

  private var pendingPointerRefresh = false
  private var pendingDisplayChangeMultiTouchRefresh = false

  /** The key name of the highlighted skin button, if any. Changing this value controls the highlight shown to the user. */
  private var highlightedSkinButtonKey: String? = null
    set(value) {
      if (field != value) {
        if (field != null && field == pressedSkinButtonKey) {
          pressedSkinButtonKey = null
        }
        field = value
        repaint()
      }
    }

  /** The key name of the pressed skin button, if any. Changing this value has a side effect of sending a key event to the emulator. */
  private var pressedSkinButtonKey: String? = null
    set(value) {
      if (field != value) {
        field?.let {
          if (isConnected) {
            emulator.sendKeyEvent(it, eventType = KeyEventType.keyup)
          }
        }
        field = value
        value?.let {
          if (isConnected) {
            emulator.sendKeyEvent(it, eventType = KeyEventType.keydown)
          }
        }
      }
    }

  private var cameraPromptUpdateGeneration: Int = 0

  private var virtualSceneCameraPrompt: String? = null
    set(value) {
      if (value != field) {
        field = value
        if (value != null) {
          if (EmulatorSettings.getInstance().showCameraControlPrompts) {
            showVirtualSceneCameraPrompt(value)
          }
        } else {
          hideVirtualSceneCameraPrompt()
        }
      }
    }

  private var clipboardSynchronizer: EmulatorClipboardSynchronizer? = null

  private fun updateCameraPromptAndMultiTouchFeedback(event: InputEvent) {
    updateCameraPromptAndMultiTouchFeedback(modifiers = event.modifiersEx, anchorAllowed = isMultiTouchPivotAnchorKeyPress(event))
  }

  internal fun updateCameraPromptAndMultiTouchFeedback(modifiers: Int = lastModifiers, anchorAllowed: Boolean = false) {
    lastModifiers = modifiers
    val generation = ++cameraPromptUpdateGeneration

    val environment = aiGlassesEnvironment()
    val is360Environment = environment?.is360() == true
    val is3dEnvironment = is3dEnvironment()
    val cameraReadyToOperate =
      isConnected &&
        (virtualSceneCameraActive || is360Environment || is3dEnvironment) &&
        isFocusOwner &&
        isMouseInside() &&
        !isPanning &&
        !isHardwareInputEnabled() &&
        canOperateVirtualSceneCamera()
    val wasOperatingCamera = virtualSceneCameraController != null
    if (cameraReadyToOperate && modifiers and SHIFT_DOWN_MASK != 0) {
      if (virtualSceneCameraController == null) {
        virtualSceneCameraController =
          VirtualSceneCameraController(this, this, emulator, allowTranslation = virtualSceneCameraActive || is3dEnvironment)
      }
    } else {
      virtualSceneCameraController?.let { Disposer.dispose(it) }
      virtualSceneCameraController = null
    }
    val isOperatingCamera = virtualSceneCameraController != null
    if (isOperatingCamera != wasOperatingCamera) {
      onOperatingVirtualSceneCameraChanged?.invoke(isOperatingCamera)
      if (generation != cameraPromptUpdateGeneration) {
        // A re-entrant call (e.g., triggered by VideoPlaybackOverlay showing/hiding the playback panel) already updated
        // virtualSceneCameraPrompt and multiTouchMode using the post-callback canOperateVirtualSceneCamera() state;
        // return so we don't overwrite them using the stale cameraReadyToOperate value computed above.
        return
      }
    }
    virtualSceneCameraPrompt =
      when {
        virtualSceneCameraController != null -> {
          if (is360Environment) {
            "Rotate camera with mouse or arrow keys"
          } else {
            val keys = EmulatorSettings.getInstance().cameraVelocityControls.keys
            "Move camera with $keys keys, rotate with mouse or arrow keys"
          }
        }
        cameraReadyToOperate -> {
          if (is360Environment) "Hold Shift to rotate camera" else "Hold Shift to control camera"
        }
        else -> null
      }

    val multiTouchEligible =
      isMultiTouchEligible(modifiers, isCameraEnvironment = virtualSceneCameraActive || is360Environment || is3dEnvironment)
    applyMultiTouchModeAndPivot(
      eligible = multiTouchEligible,
      insideDisplay = mouseCoordinates?.let(::isInsideDisplayAndMouseInputSupported) == true,
      dragging = lastTouchCoordinates != null,
      modifiers = modifiers,
      mousePoint = mouseCoordinates,
      anchorAllowed = anchorAllowed,
    )
  }

  private fun isMultiTouchEligible(
    modifiers: Int,
    isCameraEnvironment: Boolean = isVirtualSceneOr3dEnvironment(),
  ): Boolean {
    return isConnected &&
      Feature.TOUCH_SCREEN in emulatorConfig.features &&
      !isCameraEnvironment &&
      modifiers and CTRL_DOWN_MASK != 0 &&
      (mouseListener.currentButtons and disallowedMultiTouchButtonMask) == 0 &&
      pressedSkinButtonKey == null &&
      !isPanning &&
      !isHardwareInputEnabled() &&
      xrInputController == null
  }

  private fun aiGlassesEnvironment() =
    if (emulatorConfig.deviceType == DeviceType.AI_GLASSES) EnvironmentTracker.forEmulator(emulator)?.environmentFlow?.value else null

  private fun is3dEnvironment() = aiGlassesEnvironment()?.environmentMap?.get("scene.mode")?.startsWith("mesh3d:") == true

  private fun isVirtualSceneOr3dEnvironment(): Boolean =
    virtualSceneCameraActive || aiGlassesEnvironment()?.is360() == true || is3dEnvironment()

  private val virtualSceneCameraActive: Boolean
    get() = notificationTracker.virtualSceneCameraActive.value

  private var virtualSceneCameraController: VirtualSceneCameraController? = null
  private val xrInputModeListener = PropertyChangeListener { event ->
    if (event.propertyName == INPUT_MODE_PROPERTY) {
      if (mouseCoordinates == null && !isPanning) {
        mouseCoordinates = mouseLocation()
      }
      updateCursor()
    }
  }
  private var xrListenerDisposable: Disposable? = null
  override var xrInputController: EmulatorXrInputController? = null
    get() {
      if (field == null) {
        if (emulator.connectionState == ConnectionState.CONNECTED && emulatorConfig.deviceType == DeviceType.XR_HEADSET) {
          xrInputController = EmulatorXrInputController.getInstance(project, emulator)
        }
      }
      return field
    }
    private set(value) {
      if (field != value) {
        xrListenerDisposable?.let { Disposer.dispose(it) }
        xrListenerDisposable = null
        field = value
        if (value != null) {
          val disposable = Disposer.newDisposable(this)
          value.addPropertyChangeListener(xrInputModeListener, disposable)
          xrListenerDisposable = disposable
        }
        updateCursor()
      }
    }

  private var longRunningOperationCount = 0
  private val stats = if (StudioFlags.EMBEDDED_EMULATOR_SCREENSHOT_STATISTICS.get()) Stats() else null

  init {
    Disposer.register(disposableParent, this)

    emulator.addConnectionStateListener(this)
    addComponentListener(
      object : ComponentAdapter() {
        override fun componentShown(event: ComponentEvent) {
          requestScreenshotFeed()
        }
      }
    )

    // Forward mouse & keyboard events.
    addMouseListener(mouseListener)
    addMouseMotionListener(mouseListener)
    addMouseWheelListener(mouseListener)

    addKeyListener(MyKeyListener())

    val messageBusConnection = ApplicationManager.getApplication().messageBus.connect(this)

    if (displayId == PRIMARY_DISPLAY_ID) {
      streamingSessionTracker.streamingStarted()
      showLongRunningOperationIndicator("Connecting to the Emulator")

      addFocusListener(
        object : FocusAdapter() {
          override fun focusGained(event: FocusEvent) {
            updateCameraPromptAndMultiTouchFeedback()
          }
        }
      )
      messageBusConnection.subscribe(
        EmulatorLongRunningOperationListener.TOPIC,
        EmulatorLongRunningOperationListener { emulatorController, text ->
          if (emulatorController == emulator) {
            if (text != null) {
              longRunningOperationCount++
              showLongRunningOperationIndicator(text)
            } else if (longRunningOperationCount > 0 && --longRunningOperationCount == 0) {
              hideLongRunningOperationIndicator()
            }
          }
        },
      )
      processNotifications()
    }

    messageBusConnection.subscribe(
      LafManagerListener.TOPIC,
      LafManagerListener { lafManager ->
        if (isConnected) {
          emulator.setUiTheme(getEmulatorUiTheme(lafManager), getEmptyObserver())
        }
      },
    )
    messageBusConnection.subscribe(EmulatorSettingsListener.TOPIC, this)

    if (displayId != PRIMARY_DISPLAY_ID && displaySize != null) {
      getAppExecutorService().submit {
        if (!isDisposed) {
          // Three bytes per pixel plus some overhead.
          emulator.connectGrpcOrIncreaseMaxInboundMessageSize(displaySize.width * displaySize.height * 3 + 100)
        }
      }
    }
    updateConnectionState()
  }

  override fun dispose() {
    super.dispose()
    cancelScreenshotFeed()
    emulator.removeConnectionStateListener(this)
    streamingSessionTracker.streamingEnded()
    stats?.let { Disposer.dispose(it) } // The stats object has to be disposed last.
  }

  override fun sendTypedText(text: String) {
    if (isConnected) {
      emulator.sendTypedText(text)
    }
  }

  override fun canZoom(): Boolean = isConnected

  override fun computeActualSize(framing: Framing): Dimension =
    actualSizeOverride ?: computeActualSize(framing, deviceDisplaySize, screenshotShape.orientation)

  private fun computeActualSize(framing: Framing, displaySize: Dimension, orientationQuadrants: Int): Dimension {
    val skin = getSkin()
    return if (skin != null && deviceFrameVisible) {
      skin.getRotatedFrameSize(orientationQuadrants, displaySize)
    } else {
      val environmentSize = emulatorConfig.environmentSize
      if (environmentSize == null || framing == Framing.INNER) {
        displaySize.rotatedByQuadrants(orientationQuadrants)
      } else {
        environmentSize.rotatedByQuadrants(orientationQuadrants)
      }
    }
  }

  override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
    val resized = width != this.width || height != this.height
    super.setBounds(x, y, width, height)
    if (resized && !inRequestScreenshotFeed) {
      mouseCoordinates = null
      EventQueue.invokeLater { // Postpone reaction to size change to reduce redundant streamScreenshot calls.
        if (emulator.connectionState == ConnectionState.CONNECTED) {
          requestScreenshotFeed()
        }
      }
    }
  }

  internal fun getSkin(): SkinDefinition? = if (displayId == PRIMARY_DISPLAY_ID) emulator.getSkin(currentPosture) else null

  override fun connectionStateChanged(emulator: EmulatorController, connectionState: ConnectionState) {
    EventQueue.invokeLater { // This is safe because this code doesn't touch PSI or VFS.
      updateConnectionState()
    }
  }

  private fun updateConnectionState() {
    if (isDisposed) {
      return
    }
    val connectionState = emulator.connectionState
    if (connectionState == ConnectionState.CONNECTED) {
      hideDisconnectedStateMessage()
      if (isVisible) {
        if (screenshotFeed == null) {
          requestScreenshotFeed()
        }
        if (displayId == PRIMARY_DISPLAY_ID) {
          if (EmulatorSettings.getInstance().synchronizeClipboard) {
            startClipboardSynchronization()
          }
        }
      }
      if (displayId == PRIMARY_DISPLAY_ID && environmentCollectionJob == null) {
        val environmentTracker = EnvironmentTracker.forEmulator(emulator)
        if (environmentTracker != null) {
          environmentCollectionJob =
            coroutineScope.launch(Dispatchers.EDT) {
              environmentTracker.environmentFlow.collect { updateCameraPromptAndMultiTouchFeedback() }
            }
        }
      }
    } else {
      isPanning = false
      pendingPointerRefresh = false
      pendingDisplayChangeMultiTouchRefresh = false
      mouseCoordinates = null
      pressedSkinButtonKey = null
      mouseListener.cancelOngoingInput(sendRelease = false)
      invalidateMultiTouchPivot()
      updateCameraPromptAndMultiTouchFeedback()
      stopClipboardSynchronization()
      environmentCollectionJob?.cancel()
      environmentCollectionJob = null
      if (
        connectionState == ConnectionState.DISCONNECTED &&
          RunningAvdTracker.getInstance().runningAvds[emulator.emulatorId.avdFolder]?.isShuttingDown != true
      ) {
        frameNumber = 0u
        lastScreenshot = null
        lastActualSize = null
        actualSizeOverride = null
        requestedDisplaySize = null
        requestedOrientationQuadrants = null
        projectionRectangle = null
        xrInputController = null
        longRunningOperationCount = 0
        hideLongRunningOperationIndicatorInstantly()
        showDisconnectedStateMessage("Disconnected from the Emulator")
      }
    }

    repaint()
  }

  private fun notifyEmulatorIsOutOfDate() {
    if (emulatorOutOfDateNotificationShown) {
      return
    }
    val title = "Emulator is out of date"
    val message = XmlStringUtil.wrapInHtml("Please update the Android Emulator")
    val notification = RUNNING_DEVICES_NOTIFICATION_GROUP.createNotification(title, message, NotificationType.WARNING)
    notification.collapseDirection = Notification.CollapseActionsDirection.KEEP_LEFTMOST
    notification.addAction(
      object : NotificationAction("Check for updates") {
        override fun actionPerformed(event: AnActionEvent, notification: Notification) {
          notification.expire()
          val action = ActionManager.getInstance().getAction("CheckForUpdate")
          ActionWrapperUtil.actionPerformed(event, this, action)
        }
      }
    )
    notification.notify(project)
    emulatorOutOfDateNotificationShown = true
  }

  override fun paintComponent(graphics: Graphics) {
    super.paintComponent(graphics)

    val screenshot = lastScreenshot ?: return
    if (frameNumber == 0u) {
      hideLongRunningOperationIndicatorInstantly()
    }
    val skin = if (deviceFrameVisible) screenshot.skinLayout else null
    assert(screenshotShape.width != 0)
    assert(screenshotShape.height != 0)
    val displayRect = computeDisplayRectangle(skin)
    val oldProjectionRectangle = projectionRectangle
    if (oldProjectionRectangle != displayRect || frameNumber == 0u) {
      projectionRectangle = displayRect
      if (!isPanning) {
        val refreshForProjectionChange = oldProjectionRectangle != null && oldProjectionRectangle != displayRect
        if (pendingPointerRefresh || refreshForProjectionChange) {
          if (lastTouchCoordinates == null && (mouseListener.currentButtons and BUTTON_MASK) == 0 && pressedSkinButtonKey == null) {
            if (refreshForProjectionChange) {
              refreshPointerState()
            }
            pendingPointerRefresh = true
            EventQueue.invokeLater {
              if (!isDisposed && !isPanning && pendingPointerRefresh) {
                pendingPointerRefresh = false
                if (lastTouchCoordinates == null && (mouseListener.currentButtons and BUTTON_MASK) == 0 && pressedSkinButtonKey == null) {
                  refreshPointerState()
                  updateCameraPromptAndMultiTouchFeedback()
                }
              }
            }
          } else {
            pendingPointerRefresh = false
          }
        } else if (mouseCoordinates == null) {
          mouseCoordinates = mouseLocation()
        }
      }
      updateCursor()
    }
    if (pendingDisplayChangeMultiTouchRefresh) {
      pendingDisplayChangeMultiTouchRefresh = false
      if (multiTouchMode && mouseCoordinates?.let(::isInsideDisplayAndMouseInputSupported) != true) {
        setMultiTouchMode(false, repaint = false)
      }
      if (
        !isPanning &&
          (lastModifiers and CTRL_DOWN_MASK) != 0 &&
          (mouseListener.currentButtons and BUTTON_MASK) == 0 &&
          pressedSkinButtonKey == null
      ) {
        EventQueue.invokeLater {
          if (!isDisposed && !isPanning && (mouseListener.currentButtons and BUTTON_MASK) == 0 && pressedSkinButtonKey == null) {
            if (mouseCoordinates == null && isConnected) {
              mouseCoordinates = mouseLocation()
            }
            updateCameraPromptAndMultiTouchFeedback()
          }
        }
      }
    }

    val g = createAdjustedGraphicsContext(graphics)

    var savedClip: Shape? = null
    val scaleX = displayRect.width.toDouble() / screenshotShape.width
    val scaleY = displayRect.height.toDouble() / screenshotShape.height
    if (skin?.isDisplayRounded == true) {
      savedClip = g.clip
      g.clip(
        Area(
          RoundRectangle2D.Double(
            displayRect.x.toDouble(),
            displayRect.y.toDouble(),
            displayRect.width.toDouble(),
            displayRect.height.toDouble(),
            2 * skin.displayCornerSize.width * scaleX,
            2 * skin.displayCornerSize.height * scaleY,
          )
        )
      )
    }
    // Draw display.
    displayTransform.setToTranslation(displayRect.x.toDouble(), displayRect.y.toDouble())
    displayTransform.scale(scaleX, scaleY)
    g.drawImage(screenshot.image, displayTransform, null)

    frameNumber = screenshotShape.frameNumber
    deviceScaleFactor =
      min(deviceDisplaySize.width, deviceDisplaySize.height) * screenScalingFactor / min(displayRect.width, displayRect.height)

    notifyFrameListeners(displayRect, screenshot.image)

    if (multiTouchMode) {
      // Draw multi-touch visual feedback.
      drawMultiTouchFeedback(g, displayRect, lastTouchCoordinates != null)
    }
    savedClip?.let { g.clip = it }

    // Draw device frame and mask.
    skin?.drawFrameAndMask(g, displayRect, highlightedSkinButtonKey)

    if (!screenshot.painted) {
      screenshot.painted = true
      val paintTime = System.currentTimeMillis()
      stats?.recordLatencyEndToEnd(paintTime - screenshot.frameOriginationTime)
    }
  }

  override fun computeContentRectangle(): Rectangle? {
    val displayRect = projectionRectangle ?: return null
    val skin = if (deviceFrameVisible) lastScreenshot?.skinLayout else null
    return if (skin == null) displayRect else computeScaledFrameRectangle(skin)
  }

  private fun computeScaledFrameRectangle(skin: SkinLayout): Rectangle {
    val frameRectangle = skin.frameRectangle
    val maxSize = computeMaxImageSize()
    val scale = computeRoundedScale(min(maxSize.width.toDouble() / frameRectangle.width, maxSize.height.toDouble() / frameRectangle.height))
    return computeScaledFrameRectangle(frameRectangle, scale)
  }

  private fun computeScaledFrameRectangle(frameRectangle: Rectangle, scale: Double): Rectangle {
    val fw = frameRectangle.width.scaled(scale)
    val fh = frameRectangle.height.scaled(scale)
    return Rectangle((physicalWidth - fw) / 2, (physicalHeight - fh) / 2, fw, fh)
  }

  private fun computeDisplayRectangle(skin: SkinLayout?): Rectangle {
    // The roundScale call below is used to avoid scaling by a fractional factor larger than 1 or
    // by a factor that is only slightly below 1.
    val maxSize = computeMaxImageSize()
    val maxWidth = maxSize.width.toDouble()
    val maxHeight = maxSize.height.toDouble()
    var w = screenshotShape.width
    var h = screenshotShape.height
    return if (skin == null) {
      val scale =
        if (framing == Framing.INNER) {
          val environmentSize = checkNotNull(emulatorConfig.environmentSize)
          computeRoundedScale(
            min(
              maxWidth / deviceDisplaySize.width * environmentSize.width / w,
              maxHeight / deviceDisplaySize.height * environmentSize.height / h,
            )
          )
        } else {
          computeRoundedScale(min(maxWidth / w, maxHeight / h))
        }
      w = w.scaled(scale)
      h = h.scaled(scale)
      Rectangle((physicalWidth - w) / 2, (physicalHeight - h) / 2, w, h)
    } else {
      val frameRectangle = skin.frameRectangle
      val scale = computeRoundedScale(min(maxWidth / frameRectangle.width, maxHeight / frameRectangle.height))
      val frameRect = computeScaledFrameRectangle(frameRectangle, scale)
      w = w.scaled(scale)
      h = h.scaled(scale)
      Rectangle(frameRect.x - frameRectangle.x.scaled(scale), frameRect.y - frameRectangle.y.scaled(scale), w, h)
    }
  }

  private fun requestScreenshotFeed() {
    requestScreenshotFeed(requestedDisplaySize ?: deviceDisplaySize, requestedOrientationQuadrants ?: displayOrientationQuadrants)
  }

  private fun requestScreenshotFeed(displaySize: Dimension, orientationQuadrants: Int) {
    if (isConnected && width != 0 && height != 0) {
      inRequestScreenshotFeed = true
      try {
        requestedDisplaySize = displaySize
        requestedOrientationQuadrants = orientationQuadrants
        if (lastScreenshot != null) {
          handleDisplaySizeOrOrientationChange(computeActualSize(framing, displaySize, orientationQuadrants))
        }
        val maxSize = physicalSize.rotatedByQuadrants(-orientationQuadrants)
        val environmentSize = emulatorConfig.environmentSize
        if (environmentSize == null) {
          val skin = getSkin()
          if (skin != null && deviceFrameVisible) {
            // Scale down to leave space for the device frame.
            val layout = skin.layout
            maxSize.width = maxSize.width.scaledDown(layout.displaySize.width, layout.frameRectangle.width)
            maxSize.height = maxSize.height.scaledDown(layout.displaySize.height, layout.frameRectangle.height)
          }

          // Limit by the display resolution.
          maxSize.width = maxSize.width.coerceAtMost(displaySize.width)
          maxSize.height = maxSize.height.coerceAtMost(displaySize.height)
        } else {
          if (framing == Framing.INNER) {
            maxSize.width = maxSize.width.scaledDown(environmentSize.width, displaySize.width)
            maxSize.height = maxSize.height.scaledDown(environmentSize.height, displaySize.height)
          }
          maxSize.width = maxSize.width.coerceAtMost(environmentSize.width)
          maxSize.height = maxSize.height.coerceAtMost(environmentSize.height)
        }

        val maxImageSize = maxSize.rotatedByQuadrants(orientationQuadrants)

        val receiver = screenshotReceiver
        if (receiver != null && receiver.maxImageSize == maxImageSize && receiver.orientationQuadrants == orientationQuadrants) {
          return // Keep the current screenshot feed because it is identical.
        }

        cancelScreenshotFeed()
        val imageFormat =
          ImageFormat.newBuilder()
            .setDisplay(displayId)
            .setFormat(ImageFormat.ImgFormat.RGB888)
            .setWidth(maxImageSize.width)
            .setHeight(maxImageSize.height)
            .build()
        val newReceiver = ScreenshotReceiver(maxImageSize, orientationQuadrants)
        screenshotReceiver = newReceiver
        screenshotFeed = emulator.streamScreenshot(imageFormat, newReceiver)
      } finally {
        inRequestScreenshotFeed = false
      }
    }
  }

  private fun handleDisplaySizeOrOrientationChange(newActualSize: Dimension): Boolean {
    val oldActualSize = lastActualSize
    lastActualSize = newActualSize
    if (oldActualSize == null || oldActualSize == newActualSize) {
      return false
    }
    actualSizeOverride = oldActualSize
    val oldScale = scale
    val oldContentRect = computeContentRectangle()
    actualSizeOverride = newActualSize
    if (DetachedToolWindowReshaper(this).resizeToolWindowToPreserveZoom(oldActualSize, oldScale, oldContentRect)) {
      return true
    }
    resetZoom()
    return false
  }

  private fun cancelScreenshotFeed() {
    screenshotReceiver = null
    screenshotFeed?.cancel()
    screenshotFeed = null
    if (!inRequestScreenshotFeed) {
      requestedDisplaySize = null
      requestedOrientationQuadrants = null
    }
  }

  private fun processNotifications() {
    notificationCollectionJob =
      coroutineScope.launch(Dispatchers.EDT) {
        launch {
          notificationTracker.currentPosture.collect { posture ->
            if (posture != null && deviceFrameVisible) {
              requestScreenshotFeed(getSkin()?.layout?.displaySize ?: deviceDisplaySize, displayOrientationQuadrants)
            }
          }
        }
        launch { notificationTracker.virtualSceneCameraActive.collect { updateCameraPromptAndMultiTouchFeedback() } }
      }
  }

  fun notifySourceFrameListeners(frame: BufferedImage) {
    for (listener in sourceFrameListeners) {
      try {
        listener.frameReceived(frameNumber, displayOrientationQuadrants, frame)
      } catch (t: Throwable) {
        log.error(t)
      }
    }
  }

  /** Adds [listener] to receive events whenever a new frame is received from the source. Removal of the listener */
  fun addSourceFrameListener(listener: SourceFrameListener, parentDisposable: Disposable? = null) =
    if (parentDisposable != null) {
      sourceFrameListeners.add(listener, parentDisposable)
    } else if (listener is Disposable) {
      sourceFrameListeners.add(listener, listener)
    } else {
      sourceFrameListeners.add(listener)
    }

  fun removeSourceFrameListener(listener: SourceFrameListener) = sourceFrameListeners.remove(listener)

  private fun showVirtualSceneCameraPrompt(prompt: String) {
    if (EmulatorSettings.getInstance().showCameraControlPrompts) {
      findNotificationHolderPanel()?.showFadeOutNotification(prompt)
    }
  }

  private fun hideVirtualSceneCameraPrompt() {
    findNotificationHolderPanel()?.hideFadeOutNotification()
  }

  internal fun displayModeChanged(displayModeId: DisplayModeValue) {
    val displayMode = emulatorConfig.displayModes.find { it.displayModeId == displayModeId } ?: return
    requestScreenshotFeed(displayMode.displaySize, displayOrientationQuadrants)
  }

  override fun hardwareInputStateChanged(event: AnActionEvent, enabled: Boolean) {
    super.hardwareInputStateChanged(event, enabled)
    updateCameraPromptAndMultiTouchFeedback(modifiers = event.inputEvent?.modifiersEx ?: lastModifiers, anchorAllowed = false)
  }

  override fun onFocusLost() {
    updateCameraPromptAndMultiTouchFeedback(0)
  }

  override fun onExternalModifiersChanged(changedModifiers: Int, anchorAllowed: Boolean) {
    if (
      ((multiTouchMode || hasMultiTouchPivot || mouseCoordinates?.let(::isInsideDisplayAndMouseInputSupported) == true) &&
        (changedModifiers and CTRL_SHIFT_DOWN_MASK) != 0) ||
        (virtualSceneCameraController != null && (lastModifiers and SHIFT_DOWN_MASK) == 0)
    ) {
      updateCameraPromptAndMultiTouchFeedback(modifiers = lastModifiers, anchorAllowed = anchorAllowed)
    }
  }

  override fun panningStateChanged(panning: Boolean) {
    if (panning) {
      pendingPointerRefresh = false
      pendingDisplayChangeMultiTouchRefresh = false
      updateCameraPromptAndMultiTouchFeedback()
      mouseListener.cancelOngoingInput(sendRelease = true)
      mouseCoordinates = null
      pressedSkinButtonKey = null
    } else {
      pendingPointerRefresh = isConnected
      mouseCoordinates = if (isConnected) mouseLocation() else null
      updateCameraPromptAndMultiTouchFeedback()
    }
  }

  private fun refreshPointerState() {
    val location = mouseLocation()
    if (location != null) {
      mouseCoordinates = location
    }
    highlightedSkinButtonKey = mouseCoordinates?.let(::findSkinButtonContaining)
  }

  @UiThread
  override fun settingsChanged(settings: EmulatorSettings) {
    if (!isConnected) {
      return
    }
    if (settings.synchronizeClipboard) {
      startClipboardSynchronization()
    } else {
      stopClipboardSynchronization()
    }
  }

  private fun startClipboardSynchronization() {
    if (clipboardSynchronizer == null) {
      clipboardSynchronizer = EmulatorClipboardSynchronizer(this, emulator)
    }
  }

  private fun stopClipboardSynchronization() {
    clipboardSynchronizer?.let {
      // Stop clipboard synchronization.
      Disposer.dispose(it)
      clipboardSynchronizer = null
    }
  }

  /** Returns the key name of the skin button containing [point], or null if not found. */
  private fun findSkinButtonContaining(point: Point): String? {
    if (!isConnected || !deviceFrameVisible || isPanning) {
      return null
    }
    val skin = lastScreenshot?.skinLayout ?: return null
    val displayRect = projectionRectangle ?: return null
    val x = point.x.scaled(screenScalingFactor)
    val y = point.y.scaled(screenScalingFactor)
    if (displayRect.contains(x, y)) {
      return null
    }
    return skin.findSkinButtonContaining(x - displayRect.x, y - displayRect.y)?.keyName
  }

  interface SourceFrameListener {
    fun frameReceived(frameNumber: UInt, displayOrientationQuadrants: Int, displayImage: BufferedImage)
  }

  override val hardwareInput: HardwareInput =
    object : HardwareInput() {

      override fun sendToDevice(id: Int, keyCode: Int, modifiersEx: Int) {
        if (!isConnected) {
          return
        }
        val keyName = VK_TO_DOM_KEY_NAME[keyCode] ?: return
        val eventType =
          when (id) {
            KEY_PRESSED -> KeyEventType.keydown
            KEY_RELEASED -> KeyEventType.keyup
            else -> return
          }
        emulator.sendKeyEvent(keyName, eventType)
      }
    }

  private inner class MyKeyListener : KeyAdapter() {

    private var cachedKeyStrokeMap: Map<KeyStroke, EmulatorKeyStroke>? = null
    private val keyStrokeMap: Map<KeyStroke, EmulatorKeyStroke>
      get() {
        var map = cachedKeyStrokeMap
        if (map == null) {
          map = buildKeyStrokeMap()
          cachedKeyStrokeMap = map
        }
        return map
      }

    init {
      addFocusListener(
        object : FocusAdapter() {
          override fun focusGained(event: FocusEvent) {
            cachedKeyStrokeMap = null // Keyboard shortcuts may have changed while the view didn't have focus.
          }
        }
      )
    }

    override fun keyTyped(event: KeyEvent) {
      if (!isConnected) {
        return
      }
      if (isHardwareInputEnabled()) {
        return
      }
      if (interceptKeyEvent(event)) {
        return
      }

      if (virtualSceneCameraController != null) {
        return
      }

      if (event.isControlDown || event.isMetaDown || (!SystemInfo.isMac && event.isAltDown)) {
        return
      }

      val c = event.keyChar
      if (c == CHAR_UNDEFINED || c.isISOControl()) {
        return
      }

      emulator.sendTypedText(c.toString())
      event.consume()
    }

    override fun keyPressed(event: KeyEvent) {
      updateCameraPromptAndMultiTouchFeedback(event)
      if (!isConnected) {
        return
      }
      if (isHardwareInputEnabled()) {
        hardwareInput.forwardEvent(event)
        return
      }
      if (interceptKeyEvent(event)) {
        return
      }
      if (xrInputController?.keyPressed(event) == true) {
        return
      }
      if (virtualSceneCameraController?.keyPressed(event) == true) {
        return
      }

      val emulatorKeyStroke = hostKeyStrokeToEmulatorKeyStroke(event.keyCode, event.modifiersEx)
      if (emulatorKeyStroke != null) {
        emulator.sendKeyStroke(emulatorKeyStroke)
        event.consume()
      }
    }

    override fun keyReleased(event: KeyEvent) {
      updateCameraPromptAndMultiTouchFeedback(event)
      if (isHardwareInputEnabled()) {
        hardwareInput.forwardEvent(event)
        return
      }
      if (interceptKeyEvent(event)) {
        return
      }
      if (xrInputController?.keyReleased(event) == true) {
        return
      }
      virtualSceneCameraController?.keyReleased(event)
    }

    private fun interceptKeyEvent(event: KeyEvent): Boolean {
      if (keyEventInterceptor?.invoke(event) == true) {
        event.consume()
        return true
      }
      return false
    }

    private fun hostKeyStrokeToEmulatorKeyStroke(hostKeyCode: Int, modifiers: Int): EmulatorKeyStroke? {
      val canonicalKeyCode =
        when (hostKeyCode) {
          VK_KP_LEFT -> VK_LEFT
          VK_KP_RIGHT -> VK_RIGHT
          VK_KP_UP -> VK_UP
          VK_KP_DOWN -> VK_DOWN
          else -> hostKeyCode
        }

      return keyStrokeMap[KeyStroke.getKeyStroke(canonicalKeyCode, modifiers)]
    }

    private fun buildKeyStrokeMap(): Map<KeyStroke, EmulatorKeyStroke> {
      return mutableMapOf<KeyStroke, EmulatorKeyStroke>().apply {
        addKeyStrokesForAction(ACTION_COPY, EmulatorKeyStroke("c", CTRL_DOWN_MASK))
        addKeyStrokesForAction(ACTION_CUT, EmulatorKeyStroke("x", CTRL_DOWN_MASK))
        addKeyStrokesForAction(ACTION_DELETE, EmulatorKeyStroke("Delete"))
        addKeyStrokesForAction(ACTION_PASTE, EmulatorKeyStroke("v", CTRL_DOWN_MASK))
        addKeyStrokesForAction(ACTION_SELECT_ALL, EmulatorKeyStroke("a", CTRL_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_ENTER, EmulatorKeyStroke("Enter"))
        addKeyStrokesForAction(ACTION_EDITOR_ESCAPE, EmulatorKeyStroke("Escape"))
        addKeyStrokesForAction(ACTION_EDITOR_BACKSPACE, EmulatorKeyStroke("Backspace"))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_LEFT, EmulatorKeyStroke("ArrowLeft"))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_RIGHT, EmulatorKeyStroke("ArrowRight"))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_LEFT_WITH_SELECTION, EmulatorKeyStroke("ArrowLeft", SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_RIGHT_WITH_SELECTION, EmulatorKeyStroke("ArrowRight", SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_UP, EmulatorKeyStroke("ArrowUp"))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_DOWN, EmulatorKeyStroke("ArrowDown"))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_UP_WITH_SELECTION, EmulatorKeyStroke("ArrowUp", SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_DOWN_WITH_SELECTION, EmulatorKeyStroke("ArrowDown", SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_PREVIOUS_WORD, EmulatorKeyStroke("ArrowLeft", CTRL_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_NEXT_WORD, EmulatorKeyStroke("ArrowRight", CTRL_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_PREVIOUS_WORD_WITH_SELECTION, EmulatorKeyStroke("ArrowLeft", CTRL_SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_NEXT_WORD_WITH_SELECTION, EmulatorKeyStroke("ArrowRight", CTRL_SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_LINE_START, EmulatorKeyStroke("Home"))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_LINE_END, EmulatorKeyStroke("End"))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_LINE_START_WITH_SELECTION, EmulatorKeyStroke("Home", SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_LINE_END_WITH_SELECTION, EmulatorKeyStroke("End", SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_PAGE_UP, EmulatorKeyStroke("PageUp"))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_PAGE_DOWN, EmulatorKeyStroke("PageDown"))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_PAGE_UP_WITH_SELECTION, EmulatorKeyStroke("PageUp", SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_MOVE_CARET_PAGE_DOWN_WITH_SELECTION, EmulatorKeyStroke("PageDown", SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_TAB, EmulatorKeyStroke("Tab"))
        addKeyStrokesForAction(ACTION_EDITOR_TEXT_START, EmulatorKeyStroke("Home", CTRL_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_TEXT_END, EmulatorKeyStroke("End", CTRL_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_TEXT_START_WITH_SELECTION, EmulatorKeyStroke("Home", CTRL_SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_EDITOR_TEXT_END_WITH_SELECTION, EmulatorKeyStroke("End", CTRL_SHIFT_DOWN_MASK))
        addKeyStrokesForAction(ACTION_UNDO, EmulatorKeyStroke("z", CTRL_DOWN_MASK))
        addKeyStrokesForAction(ACTION_REDO, EmulatorKeyStroke("z", CTRL_SHIFT_DOWN_MASK))
      }
    }

    private fun MutableMap<KeyStroke, EmulatorKeyStroke>.addKeyStrokesForAction(actionId: String, androidKeystroke: EmulatorKeyStroke) {
      for (keyStroke in KeymapUtil.getKeyStrokes(KeymapUtil.getActiveKeymapShortcuts(actionId))) {
        put(keyStroke, androidKeystroke)
      }
    }
  }

  private inner class MyMouseListener : MouseAdapter() {

    var currentButtons = 0
      private set(value) {
        field = value
        if (value and multiTouchDragButtonMask == 0) {
          lastTouchCoordinates = null
        }
      }

    private var lastMouseCoordinates: Point? = null
    private var hasActiveMouseButtons = false
    private var hasActiveMultiTouch = false
    private var suppressNextButton3Popup = false
    private var accumulatedScrollX = 0.0
    private var accumulatedScrollY = 0.0

    override fun mousePressed(event: MouseEvent) {
      if (isPanning) {
        return
      }
      pendingPointerRefresh = false
      requestFocusInWindow()
      val prevMouseCoordinates = lastMouseCoordinates
      lastMouseCoordinates = event.point
      mouseCoordinates = event.point
      if (xrInputController?.mousePressed(event, deviceDisplaySize, deviceScaleFactor) == true) {
        updateCursor()
        return
      }
      val buttonMask = buttonToMask(event.button)
      syncButtons(event, prevMouseCoordinates, excludeMask = buttonMask)
      val insideTouchScreen = isInsideDisplayAndMouseInputSupported(event.point)
      val suppressPopupForParallelSwipe =
        insideTouchScreen && event.button == BUTTON3 && !rightClicksAreSentToDevice && isMultiTouchEligible(event.modifiersEx)
      if (event.button == BUTTON3) {
        suppressNextButton3Popup = suppressPopupForParallelSwipe
      }
      if (!suppressPopupForParallelSwipe && handlePopup(event, insideTouchScreen)) {
        updateCursor()
        return
      }
      val canStartMultiTouchOutside =
        !insideTouchScreen &&
          event.button == BUTTON1 &&
          hasMultiTouchPivot &&
          (event.modifiersEx and CTRL_SHIFT_DOWN_MASK) == CTRL_SHIFT_DOWN_MASK &&
          isMirroredMultiTouchPointerInsideDisplay(event.point)
      if (insideTouchScreen || canStartMultiTouchOutside) {
        if (buttonMask != 0 && (currentButtons and buttonMask) == 0) {
          updateMultiTouchMode(event)
          if (multiTouchMode) {
            if (event.button != BUTTON1 && (event.button != BUTTON3 || rightClicksAreSentToDevice)) {
              updateCursor()
              return
            }
            if ((currentButtons and (BUTTON1_DOWN_MASK or BUTTON3_DOWN_MASK)) != 0 || multiTouchDragCanResume) {
              updateCursor()
              return
            }
            val mode = if (event.button == BUTTON3) MultiTouchDragMode.PARALLEL_SWIPE else MultiTouchDragMode.PINCH
            startMultiTouchDrag(mode)
            if (areBothMultiTouchPointersInsideDisplay(event.point)) {
              lastTouchCoordinates = Point(event.x, event.y)
              currentButtons = currentButtons or buttonMask
              sendMouseEvent(event.x, event.y, currentButtons)
            }
            repaint()
            updateCursor()
            return
          }
          if (!insideTouchScreen) {
            updateCursor()
            return
          }
          if (event.button == BUTTON1) {
            lastTouchCoordinates = Point(event.x, event.y)
          }
          currentButtons = currentButtons or buttonMask
          sendMouseEvent(event.x, event.y, currentButtons)
        }
      } else if (event.button == BUTTON1 && highlightedSkinButtonKey != null) {
        pressedSkinButtonKey = highlightedSkinButtonKey
      }
      updateCursor()
    }

    override fun mouseReleased(event: MouseEvent) {
      if (isPanning) {
        return
      }
      pendingPointerRefresh = false
      val prevMouseCoordinates = lastMouseCoordinates
      lastMouseCoordinates = event.point
      mouseCoordinates = event.point
      if (xrInputController?.mouseReleased(event, deviceDisplaySize, deviceScaleFactor) == true) {
        updateCursor()
        return
      }
      val buttonMask = buttonToMask(event.button)
      val wasButtonDown = (currentButtons and buttonMask) != 0
      val isMultiTouchDragButton = if (multiTouchParallelSwipe) event.button == BUTTON3 else event.button == BUTTON1
      val suppressPopup = event.button == BUTTON3 && (multiTouchParallelSwipe || suppressNextButton3Popup)
      if (event.button == BUTTON3) {
        suppressNextButton3Popup = false
      }
      pressedSkinButtonKey = null
      highlightedSkinButtonKey = findSkinButtonContaining(event.point)
      if (isMultiTouchDragButton) {
        finishMultiTouchDrag {
          if (wasButtonDown) {
            currentButtons = currentButtons and buttonMask.inv()
            releaseOrUpdateButtons(event.x, event.y, currentButtons)
          }
        }
      } else if (wasButtonDown) {
        currentButtons = currentButtons and buttonMask.inv()
        releaseOrUpdateButtons(event.x, event.y, currentButtons)
      }
      syncButtons(event, prevMouseCoordinates)
      val insideTouchScreen = isInsideDisplayAndMouseInputSupported(event.point)
      if (!suppressPopup) {
        handlePopup(event, insideTouchScreen)
      }
      updateMultiTouchMode(event)
      updateCursor()
    }

    override fun mouseEntered(event: MouseEvent) {
      if (isPanning) {
        return
      }
      pendingPointerRefresh = false
      val prevMouseCoordinates = lastMouseCoordinates
      lastMouseCoordinates = event.point
      mouseCoordinates = event.point
      if (xrInputController?.mouseEntered(event, deviceDisplaySize, deviceScaleFactor) == true) {
        updateCursor()
        return
      }
      syncButtons(event, prevMouseCoordinates)
      updateMultiTouchMode(event)
      updateCursor()
    }

    override fun mouseExited(event: MouseEvent) {
      if (isPanning) {
        return
      }
      pendingPointerRefresh = false
      lastMouseCoordinates = null
      mouseCoordinates = null
      if (xrInputController?.mouseExited(event, deviceDisplaySize, deviceScaleFactor) == true) {
        updateCursor()
        return
      }
      val dragButtonReleased = (event.modifiersEx and multiTouchDragButtonMask) == 0
      if ((currentButtons and BUTTON_MASK) != 0) {
        // Moving over the edge of the display view will terminate the ongoing dragging.
        currentButtons = 0
        releaseOrUpdateButtons(event.x, event.y, 0)
      }
      if (dragButtonReleased) {
        clearMultiTouchDrag()
      }
      updateMultiTouchMode(event)
      updateCursor()
    }

    override fun mouseDragged(event: MouseEvent) {
      if (isPanning) {
        return
      }
      pendingPointerRefresh = false
      val prevMouseCoordinates = lastMouseCoordinates
      lastMouseCoordinates = event.point
      mouseCoordinates = event.point
      if (xrInputController?.mouseDragged(event, deviceDisplaySize, deviceScaleFactor) == true) {
        updateCursor()
        return
      }
      syncButtons(event, prevMouseCoordinates)
      val insideTouchScreen = isInsideDisplayAndMouseInputSupported(event.point)
      updateMultiTouchMode(event)
      if (multiTouchMode) {
        if (virtualSceneCameraController == null) {
          val bothInside = areBothMultiTouchPointersInsideDisplay(event.point)
          val dragButtonMask = multiTouchDragButtonMask
          if ((currentButtons and dragButtonMask) != 0) {
            if (bothInside) {
              lastTouchCoordinates = Point(event.x, event.y)
              sendMouseEvent(event.x, event.y, currentButtons, drag = true)
            } else {
              currentButtons = 0
              releaseOrUpdateButtons(event.x, event.y, 0)
              updateMultiTouchMode(event)
            }
          } else if (multiTouchDragCanResume && (event.modifiersEx and dragButtonMask) != 0 && bothInside) {
            lastTouchCoordinates = Point(event.x, event.y)
            currentButtons = dragButtonMask
            sendMouseEvent(event.x, event.y, currentButtons)
            repaint()
          }
        }
        updateCursor()
        return
      }
      if ((currentButtons and BUTTON_MASK) != 0) {
        if (!insideTouchScreen) {
          currentButtons = 0
          releaseOrUpdateButtons(event.x, event.y, 0)
        } else if (virtualSceneCameraController == null) {
          if ((currentButtons and BUTTON1_DOWN_MASK) != 0) {
            lastTouchCoordinates = Point(event.x, event.y)
          }
          sendMouseEvent(event.x, event.y, currentButtons, drag = true)
        }
      }
      updateCursor()
    }

    override fun mouseMoved(event: MouseEvent) {
      if (isPanning) {
        return
      }
      pendingPointerRefresh = false
      val prevMouseCoordinates = lastMouseCoordinates
      lastMouseCoordinates = event.point
      mouseCoordinates = event.point
      if (xrInputController?.mouseMoved(event, deviceDisplaySize, deviceScaleFactor) == true) {
        updateCursor()
        return
      }
      val sentMouseEvent = syncButtons(event, prevMouseCoordinates)
      updateMultiTouchMode(event)
      if (
        !sentMouseEvent &&
          isInsideDisplayAndMouseInputSupported(event.point) &&
          virtualSceneCameraController == null &&
          !multiTouchMode &&
          (currentButtons and BUTTON_MASK) == 0
      ) {
        sendMouseEvent(event.x, event.y, currentButtons)
      }
      updateCursor()
    }

    override fun mouseWheelMoved(event: MouseWheelEvent) {
      if (isPanning) {
        return
      }
      pendingPointerRefresh = false
      lastMouseCoordinates = event.point
      mouseCoordinates = event.point
      if (!isConnected) {
        return
      }
      if (xrInputController?.mouseWheelMoved(event, deviceDisplaySize, deviceScaleFactor) == true) {
        return
      }
      // Change the sign of wheelRotation because the direction of the mouse wheel rotation is opposite between AWT and Android.
      val delta = -(event.getNormalizedScrollAmount() * EMULATOR_SCROLL_ADJUSTMENT_FACTOR)
      if (delta == 0.0) {
        return
      }
      if (event.isShiftDown) {
        accumulatedScrollX += delta
      } else {
        accumulatedScrollY += delta
      }
      val deltaX = accumulatedScrollX.toInt()
      val deltaY = accumulatedScrollY.toInt()
      if (deltaX != 0 || deltaY != 0) {
        accumulatedScrollX -= deltaX
        accumulatedScrollY -= deltaY
        val inputEvent = InputEventMessage.newBuilder().setWheelEvent(WheelEvent.newBuilder().setDx(deltaX).setDy(deltaY)).build()
        emulator.getOrCreateInputEventSender().onNext(inputEvent)
      }
    }

    private fun updateMultiTouchMode(event: MouseEvent) {
      val oldMultiTouchMode = multiTouchMode
      updateCameraPromptAndMultiTouchFeedback(event)
      if (multiTouchMode && oldMultiTouchMode) {
        repaint() // If multitouch mode changed above, the repaint method was already called.
      }
    }

    /**
     * Clears any bits in [currentButtons] that are no longer down in [event], releasing an interrupted gesture if needed. Returns true if a
     * single-pointer mouse event was sent.
     */
    private fun syncButtons(event: MouseEvent, prevMouseCoordinates: Point?, excludeMask: Int = 0): Boolean {
      if (((event.modifiersEx or excludeMask) and BUTTON3_DOWN_MASK) == 0) {
        suppressNextButton3Popup = false
      }
      val dragButtonReleased = ((event.modifiersEx or excludeMask) and multiTouchDragButtonMask) == 0
      val activeButtons = currentButtons and event.modifiersEx and BUTTON_MASK and excludeMask.inv()
      if (activeButtons == currentButtons) {
        if (dragButtonReleased) {
          clearMultiTouchDrag()
        }
        return false
      }
      val releasePoint =
        event.point.takeIf(::isInsideDisplayAndMouseInputSupported) ?: lastTouchCoordinates ?: prevMouseCoordinates ?: event.point
      val hadActiveMouse = !multiTouchMode
      currentButtons = activeButtons
      releaseOrUpdateButtons(releasePoint.x, releasePoint.y, activeButtons)
      if (dragButtonReleased) {
        clearMultiTouchDrag()
      }
      return hadActiveMouse
    }

    private fun releaseOrUpdateButtons(x: Int, y: Int, activeButtons: Int) {
      if (multiTouchMode) {
        if ((activeButtons and multiTouchDragButtonMask) == 0 && hasActiveMultiTouch) {
          sendMouseEvent(x, y, activeButtons, clampToDisplay = true)
        }
        if (activeButtons == 0 && hasActiveMouseButtons) {
          sendMouseEvent(x, y, 0, clampToDisplay = true, forceMouse = true)
        }
      } else {
        sendMouseEvent(x, y, activeButtons, clampToDisplay = true)
      }
    }

    // Terminates ongoing multi-touch dragging if any.
    fun terminateDragging() {
      val point = lastTouchCoordinates ?: mouseCoordinates ?: lastMouseCoordinates ?: ZERO_POINT
      if (multiTouchParallelSwipe) {
        // Unlike BUTTON1 pinch (which continues as a single-finger drag when Ctrl is released), parallel swipe has no single-pointer
        // fallback, so clear BUTTON3 to prevent subsequent drag events from being sent as secondary mouse drags.
        currentButtons = currentButtons and BUTTON3_DOWN_MASK.inv()
      }
      if (isConnected && hasActiveMultiTouch) {
        sendMouseEvent(point.x, point.y, 0, clampToDisplay = true)
        hasActiveMultiTouch = false
      }
    }

    fun terminateMultiTouchDraggingOnDisplayChange(nextDisplaySize: Dimension) {
      if (!multiTouchMode) {
        return
      }
      finishMultiTouchDrag {
        val point = lastTouchCoordinates ?: mouseCoordinates ?: lastMouseCoordinates ?: ZERO_POINT
        currentButtons = currentButtons and multiTouchDragButtonMask.inv()
        if (nextDisplaySize.width <= 0 || nextDisplaySize.height <= 0) {
          hasActiveMultiTouch = false
          hasActiveMouseButtons = false
          return
        }
        if (hasActiveMultiTouch) {
          sendMouseEvent(point.x, point.y, currentButtons, clampToDisplay = true, releaseBounds = nextDisplaySize)
        }
        if (currentButtons == 0 && hasActiveMouseButtons) {
          sendMouseEvent(point.x, point.y, 0, clampToDisplay = true, forceMouse = true, releaseBounds = nextDisplaySize)
        }
      }
    }

    fun cancelOngoingInput(sendRelease: Boolean) {
      val point = mouseCoordinates ?: lastTouchCoordinates ?: lastMouseCoordinates ?: ZERO_POINT
      val shouldReleaseMouse = sendRelease && hasActiveMouseButtons
      finishMultiTouchDrag {
        lastMouseCoordinates = null
        currentButtons = 0
        hasActiveMouseButtons = false
        hasActiveMultiTouch = false
      }
      if (shouldReleaseMouse) {
        sendMouseEvent(point.x, point.y, 0, clampToDisplay = true, forceMouse = true)
      }
    }

    fun computeDisplayCoordinates(x: Int, y: Int, deviceDisplayRegion: Rectangle): Point? {
      val displayRectangle = projectionRectangle ?: return null
      if (displayRectangle.width <= 0 || displayRectangle.height <= 0) {
        return null
      }
      // Mouse pointer coordinates compensated for the device display rotation.
      val normalizedX: Int
      val normalizedY: Int
      val imageWidth: Int
      val imageHeight: Int
      when (displayOrientationQuadrants) {
        0 -> {
          normalizedX = x.scaled(screenScalingFactor) - displayRectangle.x
          normalizedY = y.scaled(screenScalingFactor) - displayRectangle.y
          imageWidth = displayRectangle.width
          imageHeight = displayRectangle.height
        }

        1 -> {
          normalizedX = displayRectangle.y + displayRectangle.height - y.scaled(screenScalingFactor)
          normalizedY = x.scaled(screenScalingFactor) - displayRectangle.x
          imageWidth = displayRectangle.height
          imageHeight = displayRectangle.width
        }

        2 -> {
          normalizedX = displayRectangle.x + displayRectangle.width - x.scaled(screenScalingFactor)
          normalizedY = displayRectangle.y + displayRectangle.height - y.scaled(screenScalingFactor)
          imageWidth = displayRectangle.width
          imageHeight = displayRectangle.height
        }

        3 -> {
          normalizedX = y.scaled(screenScalingFactor) - displayRectangle.y
          normalizedY = displayRectangle.x + displayRectangle.width - x.scaled(screenScalingFactor)
          imageWidth = displayRectangle.height
          imageHeight = displayRectangle.width
        }

        else -> {
          assert(false) { "Invalid display orientation: $displayOrientationQuadrants" }
          return null
        }
      }

      // Device display coordinates.
      val displayX = normalizedX.scaledUnbiased(imageWidth, deviceDisplayRegion.width)
      val displayY = normalizedY.scaledUnbiased(imageHeight, deviceDisplayRegion.height)
      return Point(displayX, displayY)
    }

    private fun sendMouseEvent(
      x: Int,
      y: Int,
      buttons: Int,
      drag: Boolean = false,
      clampToDisplay: Boolean = drag,
      forceMouse: Boolean = false,
      releaseBounds: Dimension? = null,
    ) {
      if (!isConnected) {
        return
      }
      val deviceDisplayRegion = deviceDisplayRegion
      val displayPoint = computeDisplayCoordinates(x, y, deviceDisplayRegion) ?: return
      val displayX = displayPoint.x
      val displayY = displayPoint.y

      if (deviceDisplayRegion.contains(displayX, displayY)) {
        // Within the bounds of the device display.
        sendMouseOrTouchEvent(
          displayX,
          displayY,
          buttons,
          deviceDisplayRegion,
          forceMouse = forceMouse,
          clampToRegion = clampToDisplay,
          releaseBounds = releaseBounds,
        )
      } else if (clampToDisplay && deviceDisplayRegion.width > 0 && deviceDisplayRegion.height > 0) {
        if (drag) {
          currentButtons = 0
          if (multiTouchMode && !forceMouse) {
            if (hasActiveMultiTouch) {
              sendMouseOrTouchEvent(
                displayX,
                displayY,
                0,
                deviceDisplayRegion,
                forceMouse = false,
                clampToRegion = true,
                releaseBounds = releaseBounds,
              )
            }
            if (hasActiveMouseButtons) {
              sendMouseOrTouchEvent(
                displayX,
                displayY,
                0,
                deviceDisplayRegion,
                forceMouse = true,
                clampToRegion = true,
                releaseBounds = releaseBounds,
              )
            }
          } else {
            sendMouseOrTouchEvent(
              displayX,
              displayY,
              0,
              deviceDisplayRegion,
              forceMouse = forceMouse,
              clampToRegion = true,
              releaseBounds = releaseBounds,
            )
          }
        } else {
          sendMouseOrTouchEvent(
            displayX,
            displayY,
            buttons,
            deviceDisplayRegion,
            forceMouse = forceMouse,
            clampToRegion = true,
            releaseBounds = releaseBounds,
          )
        }
      }
    }

    private fun sendMouseOrTouchEvent(
      displayX: Int,
      displayY: Int,
      buttons: Int,
      deviceDisplayRegion: Rectangle,
      forceMouse: Boolean = false,
      clampToRegion: Boolean = false,
      releaseBounds: Dimension? = null,
    ) {
      val isMultiTouch = multiTouchMode && !forceMouse
      val released = if (isMultiTouch) (buttons and multiTouchDragButtonMask) == 0 else buttons == 0
      var firstX = displayX
      var firstY = displayY
      val secondTouch =
        if (isMultiTouch && multiTouchParallelSwipe) {
          val (dx, dy) = computeParallelSwipeDeviceOffset(deviceDisplayRegion.width, deviceDisplayRegion.height)
          firstX = displayX + dx
          firstY = displayY + dy
          val rawSecond = Point(displayX - dx, displayY - dy)
          when {
            releaseBounds != null -> rawSecond.constrainInside(releaseBounds)
            (clampToRegion || released) && deviceDisplayRegion.width > 0 && deviceDisplayRegion.height > 0 ->
              Point(
                rawSecond.x.coerceIn(deviceDisplayRegion.x, deviceDisplayRegion.x + deviceDisplayRegion.width - 1),
                rawSecond.y.coerceIn(deviceDisplayRegion.y, deviceDisplayRegion.y + deviceDisplayRegion.height - 1),
              )
            else -> rawSecond
          }
        } else if (isMultiTouch) {
          val rawSecond =
            computeMirroredTouchPoint(displayX, displayY, deviceDisplayRegion.width, deviceDisplayRegion.height, releaseBounds)
          if (releaseBounds == null && (clampToRegion || released) && deviceDisplayRegion.width > 0 && deviceDisplayRegion.height > 0) {
            Point(
              rawSecond.x.coerceIn(deviceDisplayRegion.x, deviceDisplayRegion.x + deviceDisplayRegion.width - 1),
              rawSecond.y.coerceIn(deviceDisplayRegion.y, deviceDisplayRegion.y + deviceDisplayRegion.height - 1),
            )
          } else {
            rawSecond
          }
        } else {
          null
        }
      if (releaseBounds != null) {
        firstX = firstX.coerceIn(0, releaseBounds.width - 1)
        firstY = firstY.coerceIn(0, releaseBounds.height - 1)
      } else if ((clampToRegion || (isMultiTouch && released)) && deviceDisplayRegion.width > 0 && deviceDisplayRegion.height > 0) {
        firstX = firstX.coerceIn(deviceDisplayRegion.x, deviceDisplayRegion.x + deviceDisplayRegion.width - 1)
        firstY = firstY.coerceIn(deviceDisplayRegion.y, deviceDisplayRegion.y + deviceDisplayRegion.height - 1)
      }
      val reportedWidth = releaseBounds?.width ?: deviceDisplayRegion.width
      val reportedHeight = releaseBounds?.height ?: deviceDisplayRegion.height
      deviceInputListenerManager.notifyListenersOfTouchEvent(
        deviceSerialNumber,
        displayId,
        reportedWidth,
        reportedHeight,
        displayOrientationQuadrants,
        firstX,
        firstY,
        secondTouch,
        released,
      )

      val inputEvent = InputEventMessage.newBuilder()
      if (secondTouch != null) {
        hasActiveMultiTouch = !released
        val pressure = if (released) 0 else PRESSURE_RANGE_MAX
        inputEvent.setTouchEvent(
          TouchEvent.newBuilder()
            .setDisplay(displayId)
            .addTouches(createTouch(firstX, firstY, 0, pressure))
            .addTouches(createTouch(secondTouch.x, secondTouch.y, 1, pressure))
        )
      } else {
        hasActiveMouseButtons = buttons != 0
        val mouseEvent =
          MouseEventMessage.newBuilder().setDisplay(displayId).setX(firstX).setY(firstY).setButtons(buttonsToAndroid(buttons))
        when (xrInputController?.inputMode) {
          XrInputMode.HAND -> inputEvent.setXrHandEvent(mouseEvent)
          XrInputMode.EYE -> inputEvent.setXrEyeEvent(mouseEvent)
          else -> inputEvent.setMouseEvent(mouseEvent)
        }
      }
      emulator.getOrCreateInputEventSender().onNext(inputEvent.build())
    }

    private fun createTouch(x: Int, y: Int, identifier: Int, pressure: Int): Touch.Builder {
      return Touch.newBuilder().setX(x).setY(y).setIdentifier(identifier).setPressure(pressure).setExpiration(NEVER_EXPIRE)
    }

    private fun buttonsToAndroid(buttons: Int): Int {
      return (if (buttons and BUTTON1_DOWN_MASK != 0) ANDROID_BUTTON_PRIMARY else 0) or
        (if (buttons and BUTTON2_DOWN_MASK != 0) ANDROID_BUTTON_TERTIARY else 0) or
        (if (buttons and BUTTON3_DOWN_MASK != 0) ANDROID_BUTTON_SECONDARY else 0)
    }
  }

  override fun computeCustomCursor(): Cursor? {
    super.computeCustomCursor()?.let {
      return it
    }
    if (!StudioFlags.EMBEDDED_EMULATOR_XR_HAND_AND_EYE_CURSORS.get()) {
      return null
    }
    val cursorType =
      when {
        mouseCoordinates?.let { isInsideDisplayAndMouseInputSupported(it) } != true -> null
        xrInputController?.inputMode == XrInputMode.HAND ->
          if (mouseListener.currentButtons and BUTTON1_DOWN_MASK != 0) AdtUiCursorType.XR_HAND_INPUT_PRESSED
          else AdtUiCursorType.XR_HAND_INPUT
        xrInputController?.inputMode == XrInputMode.EYE ->
          if (mouseListener.currentButtons and BUTTON1_DOWN_MASK != 0) AdtUiCursorType.XR_EYE_INPUT_PRESSED
          else AdtUiCursorType.XR_EYE_INPUT
        else -> null
      }
    return cursorType?.let { AdtUiCursorsProvider.getInstance().getCursor(it) }
  }

  override fun isMultiTouchPointerInsideDisplay(point: Point): Boolean = isInsideDisplayAndMouseInputSupported(point)

  override fun areBothMultiTouchPointersInsideDisplay(point: Point): Boolean {
    if (!isInsideDisplayAndMouseInputSupported(point)) {
      return false
    }
    val region = deviceDisplayRegion
    if (region.width <= 0 || region.height <= 0) {
      return false
    }
    val center = mouseListener.computeDisplayCoordinates(point.x, point.y, region) ?: return false
    if (!region.contains(center.x, center.y)) {
      return false
    }
    if (multiTouchParallelSwipe) {
      val (dx, dy) = computeParallelSwipeDeviceOffset(region.width, region.height)
      return region.contains(center.x + dx, center.y + dy) && region.contains(center.x - dx, center.y - dy)
    }
    val second = computeMirroredTouchPoint(center.x, center.y, region.width, region.height)
    return region.contains(second.x, second.y)
  }

  override fun isMirroredMultiTouchPointerInsideDisplay(point: Point): Boolean {
    if (!isConnected || deviceType == DeviceType.AI_GLASSES || highlightedSkinButtonKey != null) {
      return false
    }
    val region = deviceDisplayRegion
    if (region.width <= 0 || region.height <= 0) {
      return false
    }
    val first = mouseListener.computeDisplayCoordinates(point.x, point.y, region) ?: return false
    val second = computeMirroredTouchPoint(first.x, first.y, region.width, region.height)
    return region.contains(second.x, second.y)
  }

  private fun isInsideDisplayAndMouseInputSupported(point: Point): Boolean =
    isConnected && deviceType != DeviceType.AI_GLASSES && isInsideDisplay(point)

  private fun isInsideDisplay(point: Point): Boolean =
    projectionRectangle?.contains(point.x * screenScalingFactor, point.y * screenScalingFactor) ?: false

  private inner class ScreenshotReceiver(val maxImageSize: Dimension, val orientationQuadrants: Int) : EmptyStreamObserver<ImageMessage>() {

    private val screenshotForProcessing = AtomicReference<Screenshot?>()
    private val screenshotForDisplay = AtomicReference<Screenshot?>()
    private val skinLayoutCache = SkinLayoutCache(emulator)
    private val recycledImage = AtomicReference<SofterReference<BufferedImage>?>()
    private var expectedFrameNumber = -1

    override fun onNext(message: ImageMessage) {
      val arrivalTime = System.currentTimeMillis()
      val imageFormat = message.format
      val imageRotation = imageFormat.rotation.rotation.number
      val frameOriginationTime: Long = message.timestampUs / 1000
      val displayMode: DisplayMode? = emulatorConfig.displayModes.find { it.displayModeId == imageFormat.displayMode }

      val width = imageFormat.width
      val height = imageFormat.height
      if (EMBEDDED_EMULATOR_TRACE_SCREENSHOTS.get()) {
        val latency = arrivalTime - frameOriginationTime
        val foldedState = if (imageFormat.hasFoldedDisplay()) " foldedDisplay={${shortDebugString(imageFormat.foldedDisplay)}}" else ""
        val mode = if (emulatorConfig.displayModes.size > 1) " ${imageFormat.displayMode}" else ""
        log.info(
          "Screenshot #${message.seq} for display ${imageFormat.display}: ${width}x$height $mode$foldedState ${imageRotation * 90}°" +
            " $latency ms latency"
        )
      }
      if (screenshotReceiver != this) {
        expectedFrameNumber++
        return // This screenshot feed has already been canceled.
      }

      if (width == 0 || height == 0) {
        expectedFrameNumber++
        val adjective = if (width == 0 && height == 0) "empty" else "degenerate"
        log.error("Invalid ImageMessage for display ${imageFormat.display}: $adjective ${width}x$height image")
        return // Ignore invalid screenshot.
      }

      if (message.image.size() != width * height * 3) {
        log.error(
          "Inconsistent ImageMessage for display ${imageFormat.display}: ${width}x$height" +
            " image contains ${message.image.size()} bytes instead of ${width * height * 3}"
        )
        return
      }

      streamingSessionTracker.firstFrameArrived()
      // It is possible that the snapshot feed was requested assuming an out of date device rotation.
      // If the received rotation is different from the assumed one, ignore this screenshot and request
      // a fresh feed for the accurate rotation.
      if (imageRotation != orientationQuadrants) {
        EventQueue.invokeLater { // This is safe because this code doesn't touch PSI or VFS.
          requestScreenshotFeed(deviceDisplaySize, imageRotation)
        }
        expectedFrameNumber++
        return
      }
      // It is possible that the snapshot feed was requested assuming an out of date device rotation.
      // If the received rotation is different from the assumed one, ignore this screenshot and request
      // a fresh feed for the accurate rotation.
      if (imageFormat.displayMode != displayMode?.displayModeId) {
        if (displayMode != null) {
          EventQueue.invokeLater { // This is safe because this code doesn't touch PSI or VFS.
            requestScreenshotFeed(displayMode.displaySize, imageRotation)
          }
          expectedFrameNumber++
          return
        }
      }

      alarm.cancelAllRequests()
      val recycledImage = recycledImage.getAndSet(null)?.get()
      val image =
        if (recycledImage?.width == width && recycledImage.height == height) {
          val pixels = (recycledImage.raster.dataBuffer as DataBufferInt).data
          ImageConverter.unpackRgb888(message.image, pixels)
          recycledImage
        } else {
          val pixels = IntArray(width * height)
          ImageConverter.unpackRgb888(message.image, pixels)
          val buffer = DataBufferInt(pixels, pixels.size)
          val sampleModel = SinglePixelPackedSampleModel(DataBuffer.TYPE_INT, width, height, SAMPLE_MODEL_BIT_MASKS)
          val raster = Raster.createWritableRaster(sampleModel, buffer, ZERO_POINT)
          @Suppress("UndesirableClassUsage") BufferedImage(COLOR_MODEL, raster, false, null)
        }

      val lostFrames = if (expectedFrameNumber > 0) message.seq - expectedFrameNumber else 0
      stats?.recordFrameArrival(arrivalTime - frameOriginationTime, lostFrames, width * height)
      expectedFrameNumber = message.seq + 1

      if (displayMode != null && !checkAspectRatioConsistency(imageFormat, displayMode)) {
        return
      }

      val foldedDisplay = imageFormat.foldedDisplay
      val activeDisplayRegion =
        when {
          foldedDisplay.width != 0 && foldedDisplay.height != 0 ->
            Rectangle(foldedDisplay.xOffset, foldedDisplay.yOffset, foldedDisplay.width, foldedDisplay.height)
          displayMode != null -> Rectangle(displayMode.displaySize)
          else -> null
        }

      notifySourceFrameListeners(image)

      val environmentSize = emulatorConfig.environmentSize
      // TODO: Use imageFormat.withEnvironment when available.
      val withEnvironment = environmentSize == null || displayId != PRIMARY_DISPLAY_ID
      val displayShape = DisplayShape(width, height, imageRotation, activeDisplayRegion, displayMode, withEnvironment, message.seq.toUInt())
      val screenshot = Screenshot(displayShape, image, frameOriginationTime)
      val skinLayout = skinLayoutCache.getCached(displayShape, currentPosture)
      if (skinLayout == null) {
        computeSkinLayoutOnPooledThread(screenshot)
      } else {
        screenshot.skinLayout = skinLayout
        updateDisplayImageOnUiThread(screenshot)
      }
    }

    private fun checkAspectRatioConsistency(imageFormat: ImageFormat, displayMode: DisplayMode): Boolean {
      val imageAspectRatio =
        if (imageFormat.rotation.rotationValue % 2 == 0) imageFormat.width.toDouble() / imageFormat.height
        else imageFormat.height.toDouble() / imageFormat.width
      val displayAspectRatio =
        when {
          displayMode.hasPostures && imageFormat.hasFoldedDisplay() ->
            imageFormat.foldedDisplay.width.toDouble() / imageFormat.foldedDisplay.height
          else -> displayMode.width.toDouble() / displayMode.height
        }
      val tolerance = 1.0 / imageFormat.width + 1.0 / imageFormat.height
      if (abs(imageAspectRatio / displayAspectRatio - 1) > tolerance) {
        val imageDimensions =
          if (imageFormat.rotation.rotationValue % 2 == 0) "${imageFormat.width}x${imageFormat.height}"
          else "${imageFormat.height}x${imageFormat.width}"
        val foldedState =
          when {
            displayMode.hasPostures && imageFormat.hasFoldedDisplay() -> ", foldedDisplay={${shortDebugString(imageFormat.foldedDisplay)}}"
            displayMode.hasPostures -> ", foldedDisplay is not set"
            else -> ""
          }
        log.error(
          "Inconsistent ImageMessage for display ${imageFormat.display}: the $imageDimensions display image has different aspect" +
            " ratio than the ${displayMode.displaySize.toWxH()} display in the ${displayMode.displayModeId} mode$foldedState"
        )
        return false
      }
      return true
    }

    private fun computeSkinLayoutOnPooledThread(screenshotWithoutSkin: Screenshot) {
      screenshotForProcessing.set(screenshotWithoutSkin)

      executeOnPooledThread {
        // If the screenshot feed has not been canceled, update the skin and the display image.
        if (screenshotReceiver == this) {
          val screenshot = screenshotForProcessing.getAndSet(null)
          if (screenshot == null) {
            stats?.recordDroppedFrame()
          } else {
            screenshot.skinLayout = skinLayoutCache.get(screenshot.displayShape, currentPosture)
            updateDisplayImageOnUiThread(screenshot)
          }
        }
      }
    }

    private fun updateDisplayImageOnUiThread(screenshot: Screenshot) {
      screenshotForDisplay.set(screenshot)

      EventQueue.invokeLater { // This is safe because this code doesn't touch PSI or VFS.
        // If the screenshot feed has not been canceled, update the display image.
        if (screenshotReceiver == this) {
          updateDisplayImage()
        }
      }
    }

    @UiThread
    private fun updateDisplayImage() {
      val screenshot = screenshotForDisplay.getAndSet(null)
      if (screenshot == null) {
        stats?.recordDroppedFrame()
        return
      }

      // Creation of a large BufferedImage is expensive. Recycle the old image if it has the proper size.
      lastScreenshot?.image?.let {
        if (it.width == screenshot.displayShape.width && it.height == screenshot.displayShape.height) {
          recycledImage.set(SofterReference(it))
          alarm.cancelAllRequests()
          alarm.addRequest({ recycledImage.set(null) }, CACHED_IMAGE_LIVE_TIME_MILLIS, ModalityState.any())
        }
      }

      val lastDisplayMode = lastScreenshot?.displayShape?.displayMode
      if (lastScreenshot?.displayShape != screenshot.displayShape) {
        val prevScreenshot = lastScreenshot
        val prevDisplaySize = if (prevScreenshot != null) Dimension(deviceDisplaySize) else null
        val prevOrientation = prevScreenshot?.displayShape?.orientation
        val nextDisplaySize = screenshot.displayShape.activeDisplayRegion?.size ?: displaySize ?: emulatorConfig.displaySize
        val displayGeometryChanged =
          prevScreenshot != null && (nextDisplaySize != prevDisplaySize || screenshot.displayShape.orientation != prevOrientation)
        if (displayGeometryChanged) {
          mouseListener.terminateMultiTouchDraggingOnDisplayChange(nextDisplaySize)
          invalidateMultiTouchPivot()
          if (multiTouchMode || (lastModifiers and CTRL_DOWN_MASK) != 0) {
            pendingDisplayChangeMultiTouchRefresh = true
          }
        }
        val oldActualSize = lastActualSize
        actualSizeOverride = oldActualSize
        val oldScale = scale
        val oldContentRect = computeContentRectangle()
        lastScreenshot = screenshot
        actualSizeOverride = null
        requestedDisplaySize = null
        requestedOrientationQuadrants = null
        val newActualSize = computeActualSize(framing)
        lastActualSize = newActualSize
        if (oldActualSize != null && oldActualSize != newActualSize) {
          if (DetachedToolWindowReshaper(this@EmulatorView).resizeToolWindowToPreserveZoom(oldActualSize, oldScale, oldContentRect)) {
            requestScreenshotFeed()
          } else {
            resetZoom()
          }
        }
        ActivityTracker.getInstance().inc() // Size and orientation changes may affect enablement of zoom actions.
      }

      receivedFrameCount++
      frameTimestampMillis = System.currentTimeMillis()
      repaint()

      if (screenshot.displayShape.displayMode != lastDisplayMode) {
        firePropertyChange(DISPLAY_MODE_PROPERTY, lastDisplayMode, screenshot.displayShape.displayMode)
      }
    }

    override fun onError(t: Throwable) {
      if (screenshotReceiver == this && t is EmulatorController.RetryException) {
        requestScreenshotFeed()
      }
    }
  }

  private class Screenshot(val displayShape: DisplayShape, val image: BufferedImage, val frameOriginationTime: Long) {
    var skinLayout: SkinLayout? = null
    var painted = false
  }

  /** Stores the last computed scaled [SkinLayout] together with the corresponding display dimensions, orientation and posture. */
  private class SkinLayoutCache(val emulator: EmulatorController) {
    var orientation = -1
    var width = 0
    var height = 0
    var posture: PostureValue? = null
    var skinLayout: SkinLayout? = null

    @Synchronized
    fun getCached(display: DisplayShape, posture: PostureValue?): SkinLayout? {
      return when {
        matchesParameters(display, posture) -> skinLayout
        else -> null
      }
    }

    @Slow
    @Synchronized
    fun get(display: DisplayShape, posture: PostureValue?): SkinLayout? {
      var layout = skinLayout
      if (!matchesParameters(display, posture)) {
        layout = emulator.getSkin(posture)?.createScaledLayout(display.width, display.height, display.orientation)
        orientation = display.orientation
        width = display.width
        height = display.height
        this.posture = posture
        skinLayout = layout
      }
      return layout
    }

    private fun matchesParameters(display: DisplayShape, posture: PostureValue?): Boolean =
      display.orientation == orientation && display.width == width && display.height == height && posture == this.posture
  }

  private data class DisplayShape(
    val width: Int,
    val height: Int,
    val orientation: Int,
    val activeDisplayRegion: Rectangle? = null,
    val displayMode: DisplayMode? = null,
    val withEnvironment: Boolean = false,
    val frameNumber: UInt = 0u,
  )

  private inner class Stats : Disposable {
    @GuardedBy("this") private var data = StatsData()
    private val alarm = Alarm(this)

    init {
      scheduleNextLogging()
    }

    @Synchronized
    fun recordFrameArrival(latencyOfArrival: Long, numberOfLostFrames: Int, numberOfPixels: Int) {
      data.frameCount += 1 + numberOfLostFrames
      data.pixelCount += (1 + numberOfLostFrames) * numberOfPixels
      data.latencyOfArrival.recordValue(latencyOfArrival)
      if (numberOfLostFrames != 0) {
        data.droppedFrameCount += numberOfLostFrames
        data.droppedFrameCountBeforeArrival += numberOfLostFrames
      }
    }

    @Synchronized
    fun recordDroppedFrame() {
      data.droppedFrameCount++
    }

    @Synchronized
    fun recordLatencyEndToEnd(latency: Long) {
      data.latencyEndToEnd.recordValue(latency)
    }

    @Synchronized
    override fun dispose() {
      data.log()
    }

    @Synchronized
    private fun getAndSetData(newData: StatsData): StatsData {
      val oldData = data
      data = newData
      return oldData
    }

    private fun scheduleNextLogging() {
      alarm.addRequest(::logAndReset, STATS_LOG_INTERVAL_MILLIS, ModalityState.any())
    }

    private fun logAndReset() {
      getAndSetData(StatsData()).log()
      scheduleNextLogging()
    }
  }

  private inner class StatsData {
    var frameCount = 0
    var droppedFrameCount = 0
    var droppedFrameCountBeforeArrival = 0
    var pixelCount = 0L
    val latencyEndToEnd = Histogram(1)
    val latencyOfArrival = Histogram(1)
    val collectionStart = System.currentTimeMillis()

    fun log() {
      if (frameCount != 0) {
        val frameRate = String.format(Locale.ROOT, "%.2g", frameCount * 1000.0 / (System.currentTimeMillis() - collectionStart))
        val frameSize = (pixelCount.toDouble() / frameCount).roundToInt()
        val neverArrived = if (droppedFrameCountBeforeArrival != 0) " (${droppedFrameCountBeforeArrival} never arrived)" else ""
        val dropped = if (droppedFrameCount != 0) " dropped frames: $droppedFrameCount$neverArrived" else ""
        log.info(
          "Frames: $frameCount $dropped average frame rate: $frameRate average frame size: $frameSize pixels\n" +
            "latency: ${shortDebugString(latencyEndToEnd.toProto())}\n" +
            "latency of arrival: ${shortDebugString(latencyOfArrival.toProto())}"
        )
      }
    }
  }
}

internal const val DISPLAY_MODE_PROPERTY = "displayMode"

private var emulatorOutOfDateNotificationShown = false

private val ZERO_POINT = Point()
private val SAMPLE_MODEL_BIT_MASKS = intArrayOf(0xFF0000, 0xFF00, 0xFF, ALPHA_MASK)
private val COLOR_MODEL =
  DirectColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB), 32, 0xFF0000, 0xFF00, 0xFF, ALPHA_MASK, false, DataBuffer.TYPE_INT)
private const val CACHED_IMAGE_LIVE_TIME_MILLIS = 2000

// Android (and the emulator gRPC) button definitions. Ordering is different from AWT.
private const val ANDROID_BUTTON_PRIMARY = 1 shl 0 // Left
private const val ANDROID_BUTTON_SECONDARY = 1 shl 1 // Right
private const val ANDROID_BUTTON_TERTIARY = 1 shl 2 // Middle

private val STATS_LOG_INTERVAL_MILLIS = StudioFlags.EMBEDDED_EMULATOR_STATISTICS_INTERVAL_SECONDS.get().toLong() * 1000

internal const val EMULATOR_SCROLL_ADJUSTMENT_FACTOR = 120f

private val SkinLayout.isDisplayRounded: Boolean
  get() = displayCornerSize.width > 0 && displayCornerSize.height > 0
