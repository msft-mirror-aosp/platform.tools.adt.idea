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
package com.android.tools.idea.streaming.core

import com.android.annotations.concurrency.UiThread
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.tools.adtui.common.primaryPanelBackground
import com.android.tools.adtui.ui.NotificationHolderPanel
import com.android.tools.adtui.util.rotatedByQuadrants
import com.android.tools.adtui.util.scaled
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.actions.HardwareInputStateStorage
import com.android.tools.idea.streaming.actions.StreamingHardwareInputAction
import com.android.tools.idea.streaming.xr.AbstractXrInputController
import com.android.tools.idea.streaming.xr.TRANSLATION_STEP_SIZE
import com.intellij.ide.KeyboardAwareFocusOwner
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.getParentOfType
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.PopupHandler
import com.intellij.ui.components.JBPanel
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.ui.JBUI
import java.awt.AWTEvent
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.IllegalComponentStateException
import java.awt.KeyboardFocusManager
import java.awt.MouseInfo
import java.awt.Point
import java.awt.RadialGradientPaint
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.AWTEventListener
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.InputEvent.ALT_DOWN_MASK
import java.awt.event.InputEvent.ALT_GRAPH_DOWN_MASK
import java.awt.event.InputEvent.BUTTON1_DOWN_MASK
import java.awt.event.InputEvent.BUTTON2_DOWN_MASK
import java.awt.event.InputEvent.BUTTON3_DOWN_MASK
import java.awt.event.InputEvent.CTRL_DOWN_MASK
import java.awt.event.InputEvent.META_DOWN_MASK
import java.awt.event.InputEvent.SHIFT_DOWN_MASK
import java.awt.event.InputMethodEvent
import java.awt.event.InputMethodListener
import java.awt.event.KeyEvent
import java.awt.event.KeyEvent.KEY_PRESSED
import java.awt.event.KeyEvent.KEY_RELEASED
import java.awt.event.KeyEvent.VK_ALT
import java.awt.event.KeyEvent.VK_ALT_GRAPH
import java.awt.event.KeyEvent.VK_CONTROL
import java.awt.event.KeyEvent.VK_META
import java.awt.event.KeyEvent.VK_SHIFT
import java.awt.event.KeyEvent.VK_TAB
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.event.WindowEvent
import java.awt.font.TextHitInfo
import java.awt.geom.Area
import java.awt.im.InputMethodRequests
import java.awt.image.BufferedImage
import java.text.AttributedCharacterIterator
import java.text.AttributedString
import java.text.CharacterIterator
import javax.swing.AbstractAction
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.event.HyperlinkListener
import kotlin.math.max
import kotlin.math.roundToInt
import org.jetbrains.annotations.MustBeInvokedByOverriders

/**
 * Common base class for [com.android.tools.idea.streaming.emulator.EmulatorView] and [com.android.tools.idea.streaming.device.DeviceView].
 */
@Suppress("UseJBColor")
internal abstract class AbstractDisplayView(protected val project: Project, override val displayId: Int, contextMenuActionGroupId: String) :
  ZoomablePanel(), DisplayView, KeyboardAwareFocusOwner {

  /** Serial number of the device shown in the view. */
  override val deviceSerialNumber: String
    get() = deviceId.serialNumber

  override val component: JComponent
    get() = this

  /** ID of the device shown in the view. */
  abstract val deviceId: StreamingDeviceId
  override var projectionRectangle: Rectangle? = null
    protected set(value) {
      if (field != value) {
        val oldValue = field
        field = value
        firePropertyChange(PROJECTION_RECTANGLE_PROPERTY, oldValue, value)
      }
    }

  /** The difference between [displayOrientationQuadrants] and the orientation according to the internal Android data structures. */
  override var displayOrientationCorrectionQuadrants: Int = 0
    protected set

  /** Size of the device's native display. */
  internal abstract val deviceDisplaySize: Dimension
  override var frameNumber: UInt = 0u
    protected set

  private val disconnectedStatePanel = DisconnectedStatePanel()

  private val frameListeners = ContainerUtil.createLockFreeCopyOnWriteList<FrameListener>()

  protected abstract val hardwareInput: HardwareInput
  private val hardwareInputStateStorage = project.service<HardwareInputStateStorage>()

  internal abstract val xrInputController: AbstractXrInputController?

  abstract val isConnected: Boolean

  private val inputMethodRequests = MyInputMethodRequests()

  override var rightClicksAreSentToDevice: Boolean = false

  protected val contextMenuHandler: PopupHandler? = createContextMenuHandler(contextMenuActionGroupId)

  val deviceInputListenerManager = project.service<DeviceInputListenerManager>()

  override val isPannable: Boolean
    get() = deviceType != DeviceType.XR_HEADSET && super.isPannable

  @Volatile
  public final override var isDisposed: Boolean = false
    private set

  /** Last observed modifier state. */
  protected var lastModifiers: Int = 0

  protected var multiTouchMode: Boolean = false
    private set

  /** Custom pivot for multi-touch gestures, or null when using the default display-center pivot. */
  private var multiTouchPivot: MultiTouchPivot? = null

  protected val hasMultiTouchPivot: Boolean
    get() = multiTouchPivot != null

  /**
   * Active multi-touch drag mode, or [MultiTouchDragMode.NONE] when no multi-touch drag is active or resumable.
   *
   * Remains non-[MultiTouchDragMode.NONE] while the active multi-touch mouse button and required modifiers (Ctrl, plus Shift if started
   * with a custom pivot) stay held without being invalidated.
   */
  protected var multiTouchDragMode: MultiTouchDragMode = MultiTouchDragMode.NONE
    private set

  protected val multiTouchDragCanResume: Boolean
    get() = multiTouchDragMode != MultiTouchDragMode.NONE

  private var multiTouchDragRequiresShift: Boolean = false

  /** True when the active multi-touch drag is a two-finger parallel swipe (Ctrl+Right-Click drag). */
  protected val multiTouchParallelSwipe: Boolean
    get() = multiTouchDragMode == MultiTouchDragMode.PARALLEL_SWIPE

  protected val multiTouchDragButtonMask: Int
    get() = if (multiTouchDragMode != MultiTouchDragMode.NONE) multiTouchDragMode.buttonMask else BUTTON1_DOWN_MASK

  protected val disallowedMultiTouchButtonMask: Int
    get() = if (multiTouchParallelSwipe) BUTTON2_DOWN_MASK else BUTTON2_DOWN_MASK or BUTTON3_DOWN_MASK

  protected fun startMultiTouchDrag(mode: MultiTouchDragMode = MultiTouchDragMode.PINCH) {
    require(mode != MultiTouchDragMode.NONE)
    multiTouchDragMode = mode
    multiTouchDragRequiresShift = mode == MultiTouchDragMode.PINCH && multiTouchPivot != null
  }

  protected fun clearMultiTouchDrag() {
    multiTouchDragMode = MultiTouchDragMode.NONE
    multiTouchDragRequiresShift = false
  }

  /** Executes [beforeClear] while the current multi-touch drag mode is still active, then clears the drag state. */
  protected inline fun finishMultiTouchDrag(beforeClear: () -> Unit) {
    try {
      beforeClear()
    } finally {
      clearMultiTouchDrag()
    }
  }

  /**
   * Suppresses Shift-based custom pivot anchoring until Shift is observed released.
   *
   * Set when Ctrl+Shift is observed without an eligible anchor key press or valid display position, when Shift is pressed mid-drag, or when
   * an active state is invalidated.
   */
  private var shiftAnchorSuppressed: Boolean = false

  private val awtEventListener = MyAwtEventListener()

  init {
    background = primaryPanelBackground
    addToCenter(disconnectedStatePanel)
    initializeFocusHandling()
    Toolkit.getDefaultToolkit()
      .addAWTEventListener(
        awtEventListener,
        AWTEvent.KEY_EVENT_MASK or
          AWTEvent.MOUSE_EVENT_MASK or
          AWTEvent.MOUSE_MOTION_EVENT_MASK or
          AWTEvent.MOUSE_WHEEL_EVENT_MASK or
          AWTEvent.WINDOW_EVENT_MASK,
      )
    addInputMethodListener(MyInputMethodListener())
    addMouseListener(
      object : MouseAdapter() {
        override fun mouseClicked(event: MouseEvent) {
          if (event.clickCount == 2 && event.button == MouseEvent.BUTTON1 && !isPanning) {
            event.consume()
            handleDoubleClick(event)
          }
        }
      }
    )
  }

  /** Sends the given text to the device as if it was typed. */
  protected abstract fun sendTypedText(text: String)

  override fun getInputMethodRequests(): InputMethodRequests? = inputMethodRequests

  @MustBeInvokedByOverriders
  override fun dispose() {
    isDisposed = true
    isPanning = false
    panOverlay = null
    Toolkit.getDefaultToolkit().removeAWTEventListener(awtEventListener)
  }

  protected open fun onExternalModifiersChanged(changedModifiers: Int, anchorAllowed: Boolean) {}

  private fun initializeFocusHandling() {
    isFocusable = true // Must be focusable to receive keyboard events.
    setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, emptySet())
    setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, setOf(KeyStroke.getKeyStroke(VK_TAB, SHIFT_DOWN_MASK)))
    addFocusListener(
      object : FocusAdapter() {
        override fun focusLost(event: FocusEvent) {
          val prevModifiers = lastModifiers
          hardwareInput.resetMetaKeys()
          lastModifiers = 0
          endPanning()
          onFocusLost()
          setMultiTouchMode(false)
          invalidateMultiTouchPivot(modifiers = prevModifiers, suppressShiftWithoutCtrl = true)
        }
      }
    )
  }

  protected open fun onFocusLost() {}

  protected fun setMultiTouchMode(value: Boolean, repaint: Boolean = true) {
    if (value != multiTouchMode) {
      if (!value) {
        onMultiTouchModeChanged(false)
        multiTouchMode = false
        if (repaint) {
          repaint()
        }
      } else {
        multiTouchMode = true
        if (repaint) {
          repaint()
        }
        onMultiTouchModeChanged(true)
      }
    }
  }

  protected open fun onMultiTouchModeChanged(enabled: Boolean) {}

  private fun setMultiTouchPivot(value: MultiTouchPivot?, repaint: Boolean) {
    if (multiTouchPivot != value) {
      multiTouchPivot = value
      if (repaint) {
        repaint()
      }
    }
  }

  private fun updateMultiTouchPivotSuppression(event: InputEvent, rawModifiers: Int) {
    if (event !is MouseWheelEvent && (rawModifiers and SHIFT_DOWN_MASK) == 0) {
      shiftAnchorSuppressed = false
    }
  }

  protected fun isMultiTouchPivotAnchorKeyPress(event: InputEvent): Boolean =
    event is KeyEvent && event.id == KEY_PRESSED && (event.keyCode == VK_SHIFT || event.keyCode == VK_CONTROL)

  protected fun invalidateMultiTouchPivot(modifiers: Int = lastModifiers, suppressShiftWithoutCtrl: Boolean = false) {
    val requiredMask = if (suppressShiftWithoutCtrl) SHIFT_DOWN_MASK else CTRL_SHIFT_DOWN_MASK
    if ((modifiers and requiredMask) == requiredMask) {
      shiftAnchorSuppressed = true
    }
    clearMultiTouchDrag()
    setMultiTouchPivot(null, false)
  }

  protected open fun areBothMultiTouchPointersInsideDisplay(point: Point): Boolean = false

  protected open fun isMultiTouchPointerInsideDisplay(point: Point): Boolean =
    projectionRectangle?.contains(point.x * screenScalingFactor, point.y * screenScalingFactor) ?: false

  protected open fun isMirroredMultiTouchPointerInsideDisplay(point: Point): Boolean = false

  protected fun applyMultiTouchModeAndPivot(
    eligible: Boolean,
    insideDisplay: Boolean,
    dragging: Boolean,
    modifiers: Int,
    mousePoint: Point?,
    anchorAllowed: Boolean,
  ) {
    if (eligible && multiTouchDragCanResume && multiTouchDragRequiresShift && (modifiers and SHIFT_DOWN_MASK) == 0) {
      clearMultiTouchDrag()
    }
    val mirroredInsideForHoverCustomPivot =
      !insideDisplay &&
        !dragging &&
        !multiTouchDragCanResume &&
        multiTouchPivot != null &&
        (modifiers and SHIFT_DOWN_MASK) != 0 &&
        mousePoint != null &&
        isMirroredMultiTouchPointerInsideDisplay(mousePoint)
    val effectiveInsideDisplay = insideDisplay || multiTouchDragCanResume || mirroredInsideForHoverCustomPivot
    val effectiveDragging = dragging || multiTouchDragCanResume
    if (eligible && effectiveInsideDisplay) {
      updateMultiTouchPivot(dragging = effectiveDragging, modifiers = modifiers, mousePoint = mousePoint, anchorAllowed = anchorAllowed)
      setMultiTouchMode(true)
    } else {
      finishMultiTouchDrag { setMultiTouchMode(false) }
      updateMultiTouchPivotWhenInactive(modifiers = modifiers, canPreserveOutsideDisplay = eligible)
    }
  }

  private fun updateMultiTouchPivotWhenInactive(modifiers: Int, canPreserveOutsideDisplay: Boolean) {
    if ((modifiers and SHIFT_DOWN_MASK) != 0 && canPreserveOutsideDisplay && multiTouchPivot != null) {
      // Preserve an already-anchored custom pivot if the hovering pointer temporarily leaves the display while Ctrl+Shift stays held.
      return
    }
    if ((modifiers and SHIFT_DOWN_MASK) != 0 && (modifiers and CTRL_DOWN_MASK) != 0) {
      shiftAnchorSuppressed = true
    }
    setMultiTouchPivot(null, repaint = true)
  }

  private fun updateMultiTouchPivot(dragging: Boolean, modifiers: Int, mousePoint: Point?, anchorAllowed: Boolean) {
    if ((modifiers and SHIFT_DOWN_MASK) == 0) {
      if (!dragging) {
        setMultiTouchPivot(null, repaint = true)
      }
      return
    }
    if (dragging) {
      if (multiTouchPivot == null) {
        shiftAnchorSuppressed = true
      }
      return
    }
    if (multiTouchPivot != null) {
      return
    }
    val pivot = if (anchorAllowed && !shiftAnchorSuppressed) computeMultiTouchPivot(mousePoint) else null
    if (pivot != null) {
      setMultiTouchPivot(pivot, repaint = true)
    } else {
      shiftAnchorSuppressed = true
    }
  }

  private fun computeMultiTouchPivot(mousePoint: Point?): MultiTouchPivot? {
    val point = mousePoint ?: mouseLocation() ?: return null
    val displayRect = projectionRectangle ?: return null
    if (
      !displayRect.contains(point.x * screenScalingFactor, point.y * screenScalingFactor) ||
        deviceDisplaySize.width <= 0 ||
        deviceDisplaySize.height <= 0
    ) {
      return null
    }
    val devicePoint = toDeviceDisplayCoordinates(point)?.constrainInside(deviceDisplaySize) ?: return null
    val touchPoint = point.scaled(screenScalingFactor)
    return MultiTouchPivot(
      normalizedX = ((touchPoint.x - displayRect.x).toDouble() / displayRect.width).coerceIn(0.0, 1.0),
      normalizedY = ((touchPoint.y - displayRect.y).toDouble() / displayRect.height).coerceIn(0.0, 1.0),
      deviceX = devicePoint.x,
      deviceY = devicePoint.y,
    )
  }

  /**
   * Computes the device-coordinate offset `(dx, dy)` corresponding to +10% of the visual display width for two-finger parallel swipe,
   * accounting for display rotation.
   */
  protected fun computeParallelSwipeDeviceOffset(displayWidth: Int, displayHeight: Int): Pair<Int, Int> {
    return when (displayOrientationQuadrants) {
      0 -> (displayWidth * PARALLEL_SWIPE_FINGER_OFFSET_RATIO).roundToInt() to 0
      1 -> 0 to (displayHeight * PARALLEL_SWIPE_FINGER_OFFSET_RATIO).roundToInt()
      2 -> -(displayWidth * PARALLEL_SWIPE_FINGER_OFFSET_RATIO).roundToInt() to 0
      else -> 0 to -(displayHeight * PARALLEL_SWIPE_FINGER_OFFSET_RATIO).roundToInt()
    }
  }

  /**
   * Computes the primary and secondary multi-touch pointer coordinates for ([x], [y]) in device display coordinates.
   *
   * In parallel swipe mode, both pointers are offset horizontally on screen by [PARALLEL_SWIPE_FINGER_OFFSET_RATIO] of the visual display
   * width around ([x], [y]), optionally clamped to [clampBounds]. Otherwise, the primary pointer is ([x], [y]) and the secondary pointer is
   * reflected across the active custom pivot or across the display center.
   */
  protected fun computeMultiTouchPoints(
    x: Int,
    y: Int,
    displayWidth: Int,
    displayHeight: Int,
    clampBounds: Dimension? = null,
  ): Pair<Point, Point> {
    if (multiTouchParallelSwipe) {
      val (dx, dy) = computeParallelSwipeDeviceOffset(displayWidth, displayHeight)
      val rawFirst = Point(x + dx, y + dy)
      val rawSecond = Point(x - dx, y - dy)
      val first = if (clampBounds != null) rawFirst.constrainInside(clampBounds) else rawFirst
      val second = if (clampBounds != null) rawSecond.constrainInside(clampBounds) else rawSecond
      return first to second
    }
    val first = if (clampBounds != null) Point(x, y).constrainInside(clampBounds) else Point(x, y)
    val second = computeMirroredTouchPoint(x, y, displayWidth, displayHeight, clampBounds)
    return first to second
  }

  /**
   * Computes the secondary multi-touch pointer coordinates by reflecting ([x], [y]) across the active custom pivot or across the display
   * center when no custom pivot is active, optionally clamping the result to [clampBounds].
   */
  protected fun computeMirroredTouchPoint(
    x: Int,
    y: Int,
    displayWidth: Int,
    displayHeight: Int,
    clampBounds: Dimension? = null,
  ): Point {
    val pivot = multiTouchPivot
    val rawMirror =
      if (pivot == null) {
        Point(displayWidth - 1 - x, displayHeight - 1 - y)
      } else {
        Point(pivot.deviceX * 2 - x, pivot.deviceY * 2 - y)
      }
    return if (clampBounds != null) rawMirror.constrainInside(clampBounds) else rawMirror
  }

  protected fun drawMultiTouchFeedback(graphics: Graphics2D, displayRectangle: Rectangle, dragging: Boolean) {
    if (displayRectangle.isEmpty) {
      return
    }
    val mouseLocation = MouseInfo.getPointerInfo()?.location?.also { SwingUtilities.convertPointFromScreen(it, this) }
    val bothInside = mouseLocation != null && areBothMultiTouchPointersInsideDisplay(mouseLocation)
    if (
      !bothInside &&
        !multiTouchDragCanResume &&
        (mouseLocation == null ||
          (!isMultiTouchPointerInsideDisplay(mouseLocation) &&
            !(multiTouchPivot != null && isMirroredMultiTouchPointerInsideDisplay(mouseLocation))))
    ) {
      return
    }
    if (multiTouchParallelSwipe && !bothInside) {
      return
    }

    val pivot = multiTouchPivot
    val pivotPoint =
      if (pivot == null) {
        Point(displayRectangle.x + displayRectangle.width / 2, displayRectangle.y + displayRectangle.height / 2)
      } else {
        Point(
          (displayRectangle.x + (pivot.normalizedX * displayRectangle.width).roundToInt()).coerceIn(
            displayRectangle.x,
            displayRectangle.right - 1,
          ),
          (displayRectangle.y + (pivot.normalizedY * displayRectangle.height).roundToInt()).coerceIn(
            displayRectangle.y,
            displayRectangle.bottom - 1,
          ),
        )
      }
    val g = graphics.create() as Graphics2D
    try {
      g.setRenderingHints(
        RenderingHints(
          mapOf(
            RenderingHints.KEY_ANTIALIASING to RenderingHints.VALUE_ANTIALIAS_ON,
            RenderingHints.KEY_RENDERING to RenderingHints.VALUE_RENDER_QUALITY,
          )
        )
      )
      g.clip(displayRectangle)
      val baseClip = g.clip
      val r1 = (max(displayRectangle.width, displayRectangle.height) * 0.015).roundToInt()
      val r2 = r1 / 4
      val darkColor = Color(0, 154, 133, 157)
      val lightColor = Color(255, 255, 255, 157)
      if (multiTouchParallelSwipe) {
        val touchPoint = (mouseLocation ?: return).scaled(screenScalingFactor)
        val offsetX = (displayRectangle.width * PARALLEL_SWIPE_FINGER_OFFSET_RATIO).roundToInt()
        val firstPoint = Point(touchPoint.x + offsetX, touchPoint.y)
        val secondPoint = Point(touchPoint.x - offsetX, touchPoint.y)
        val backgroundIntensity = if (dragging) 0.8 else 0.3
        paintTouchBackground(g, firstPoint, r1, darkColor, backgroundIntensity)
        paintTouchBackground(g, secondPoint, r1, darkColor, backgroundIntensity)
        g.color = lightColor
        g.drawCircle(firstPoint, r1)
        g.drawCircle(secondPoint, r1)
      } else if (bothInside) {
        val touchPoint = mouseLocation.scaled(screenScalingFactor)
        val mirrorPoint = Point(pivotPoint.x * 2 - touchPoint.x, pivotPoint.y * 2 - touchPoint.y)
        val touchCircle = createCircle(touchPoint, r1)
        val mirrorCircle = createCircle(mirrorPoint, r1)
        val centerCircle = createCircle(pivotPoint, r2)
        val clip =
          Area(displayRectangle).apply {
            subtract(Area(touchCircle))
            subtract(Area(mirrorCircle))
            subtract(Area(centerCircle))
          }
        g.clip(clip)
        g.color = darkColor
        g.drawLine(touchPoint.x, touchPoint.y, mirrorPoint.x, mirrorPoint.y)
        g.clip = baseClip
        g.fillCircle(pivotPoint, r2 * 3 / 4)
        val backgroundIntensity = if (dragging) 0.8 else 0.3
        paintTouchBackground(g, touchPoint, r1, darkColor, backgroundIntensity)
        paintTouchBackground(g, mirrorPoint, r1, darkColor, backgroundIntensity)
        g.color = lightColor
        g.drawCircle(touchPoint, r1)
        g.drawCircle(mirrorPoint, r1)
        g.drawCircle(pivotPoint, r2)
      } else {
        val pivotRadius = r2.coerceAtLeast(1)
        if (mouseLocation != null) {
          val touchPoint = mouseLocation.scaled(screenScalingFactor)
          val mirrorPoint = Point(pivotPoint.x * 2 - touchPoint.x, pivotPoint.y * 2 - touchPoint.y)
          val centerCircle = createCircle(pivotPoint, pivotRadius)
          val clip = Area(displayRectangle).apply { subtract(Area(centerCircle)) }
          g.clip(clip)
          g.color = darkColor
          g.drawLine(touchPoint.x, touchPoint.y, mirrorPoint.x, mirrorPoint.y)
          g.clip = baseClip
        }
        g.color = darkColor
        g.fillCircle(pivotPoint, (pivotRadius * 3 / 4).coerceAtLeast(1))
        g.color = lightColor
        g.drawCircle(pivotPoint, pivotRadius)
      }
    } finally {
      g.dispose()
    }
  }

  private fun paintTouchBackground(g: Graphics2D, center: Point, radius: Int, color: Color, intensity: Double) {
    require(0 < intensity && intensity <= 1)
    val r = radius * 5 / 4
    if (r <= 0) {
      return
    }
    val intenseColor = Color(color.red, color.green, color.blue, (color.alpha * intensity).roundToInt())
    val subtleColor = Color(color.red, color.green, color.blue, (color.alpha * intensity * 0.15).roundToInt())
    g.paint = RadialGradientPaint(center, r.toFloat(), floatArrayOf(0F, 0.8F, 1F), arrayOf(subtleColor, intenseColor, subtleColor))
    g.fillCircle(center, r)
  }

  fun showLongRunningOperationIndicator(text: String) {
    findLoadingPanel()?.apply {
      setLoadingText(text)
      startLoading()
    }
  }

  fun hideLongRunningOperationIndicator() {
    findLoadingPanel()?.stopLoading()
  }

  internal fun hideLongRunningOperationIndicatorInstantly() {
    findLoadingPanel()?.stopLoadingInstantly()
  }

  protected fun showDisconnectedStateMessage(
    message: String,
    hyperlinkListener: HyperlinkListener? = null,
    reconnector: Reconnector? = null,
  ) {
    hideLongRunningOperationIndicatorInstantly()
    zoom(ZoomType.FIT)
    disconnectedStatePanel.showPanel(message, hyperlinkListener, reconnector)
  }

  protected fun hideDisconnectedStateMessage() {
    disconnectedStatePanel.hidePanel()
  }

  private fun findLoadingPanel(): StreamingLoadingPanel? = getParentOfType<StreamingLoadingPanel>()

  internal fun findNotificationHolderPanel(): NotificationHolderPanel? = getParentOfType<NotificationHolderPanel>()

  protected fun computeRoundedScale(value: Double): Double =
    if (value >= 1) roundDownIfNecessary(value) else roundDownToNaturalNumberOrNearestSmallFraction(value)

  /** Returns the rectangle occupied by the display image and the device frame (if visible) in physical pixels. */
  internal open fun computeContentRectangle(): Rectangle? = projectionRectangle

  private fun handleDoubleClick(event: MouseEvent) {
    if (!isConnected) {
      return
    }
    val contentRect = computeContentRectangle() ?: return
    if (!contentRect.contains(event.x * screenScalingFactor, event.y * screenScalingFactor)) {
      ToolWindowSizeOptimizer(this).resizeToolWindowToRemoveEmptySpace()
    }
  }

  protected fun notifyFrameListeners(displayRectangle: Rectangle, frame: BufferedImage) {
    for (listener in frameListeners) {
      listener.frameRendered(frameNumber, displayRectangle, displayOrientationQuadrants, frame)
    }
  }

  /**
   * Adds a [listener] to receive callbacks when the display view has a new frame rendered.
   *
   * The [listener] must return very quickly as it is invoked on the UI thread inside the painting method of the view.
   */
  internal fun addFrameListener(listener: FrameListener) {
    frameListeners.add(listener)
  }

  /** Removes a [listener] so it no longer receives callbacks when the display view has a new frame rendered. */
  internal fun removeFrameListener(listener: FrameListener) {
    frameListeners.remove(listener)
  }

  internal fun toDeviceDisplayCoordinates(p: Point): Point? {
    val displayRectangle = projectionRectangle ?: return null
    if (displayRectangle.width <= 0 || displayRectangle.height <= 0) {
      return null
    }
    val imageSize = displayRectangle.size.rotatedByQuadrants(displayOrientationQuadrants)
    // Mouse pointer coordinates compensated for the device display rotation.
    val normalized = Point()
    when (displayOrientationQuadrants) {
      0 -> {
        normalized.x = p.x.scaled(screenScalingFactor) - displayRectangle.x
        normalized.y = p.y.scaled(screenScalingFactor) - displayRectangle.y
      }
      1 -> {
        normalized.x = displayRectangle.bottom - p.y.scaled(screenScalingFactor)
        normalized.y = p.x.scaled(screenScalingFactor) - displayRectangle.x
      }
      2 -> {
        normalized.x = displayRectangle.right - p.x.scaled(screenScalingFactor)
        normalized.y = displayRectangle.bottom - p.y.scaled(screenScalingFactor)
      }
      else -> { // 3
        normalized.x = p.y.scaled(screenScalingFactor) - displayRectangle.y
        normalized.y = displayRectangle.right - p.x.scaled(screenScalingFactor)
      }
    }
    // Device display coordinates.
    return normalized.scaledUnbiased(imageSize, deviceDisplaySize)
  }

  protected fun isHardwareInputEnabled(): Boolean =
    hardwareInputStateStorage.isHardwareInputEnabled(deviceId) && xrInputController?.isMouseUsedForNavigation() != true

  final override fun getFocusTraversalKeysEnabled(): Boolean = !isHardwareInputEnabled() && super.focusTraversalKeysEnabled

  final override fun skipKeyEventDispatcher(event: KeyEvent): Boolean {
    if (!isHardwareInputEnabled()) {
      return false
    }
    val stroke = KeyStroke.getKeyStrokeForEvent(event)
    for (keyStroke in KeymapUtil.getKeyStrokes(KeymapUtil.getActiveKeymapShortcuts(StreamingHardwareInputAction.ACTION_ID))) {
      if (stroke == keyStroke) {
        return false
      }
    }
    return true
  }

  internal open fun hardwareInputStateChanged(event: AnActionEvent, enabled: Boolean) {
    if (!enabled) {
      hardwareInput.resetMetaKeys()
    }
  }

  override fun handlePanPopup(event: MouseEvent): Boolean = handlePopup(event, insideDisplay = false)

  protected fun handlePopup(event: MouseEvent, insideDisplay: Boolean): Boolean {
    if (!event.isPopupTrigger || insideDisplay && !isPanning && (isHardwareInputEnabled() || rightClicksAreSentToDevice)) {
      return false
    }
    val handler = contextMenuHandler ?: return false
    handler.invokePopup(event.component, event.x, event.y)
    // Dismiss the balloon advertising the context menu.
    val messageBus = ApplicationManager.getApplication().messageBus
    messageBus.syncPublisher(StreamingContextMenuAdvertisementCloser.TOPIC).closeContextMenuAdvertisement()
    return true
  }

  /** Given a graphics context for drawing in logical pixels returns a context for drawing in physical pixels. */
  protected fun createAdjustedGraphicsContext(graphics: Graphics): Graphics2D {
    val g = graphics.create() as Graphics2D
    val physicalToVirtualScale = 1.0 / screenScalingFactor
    g.scale(physicalToVirtualScale, physicalToVirtualScale) // Set the scale to draw in physical pixels.
    if (SystemInfo.isMac) {
      // Disable dithering that is for some bizarre reason is used by default on Mac.
      g.setRenderingHint(RenderingHints.KEY_DITHERING, RenderingHints.VALUE_DITHER_DISABLE)
    }
    return g
  }

  protected fun MouseWheelEvent.getNormalizedScrollAmount(): Double = getNormalizedScrollAmount(scale)

  private fun createContextMenuHandler(contextMenuActionGroupId: String): PopupHandler? {
    return when {
      StudioFlags.RUNNING_DEVICES_CONTEXT_MENU.get() -> ContextMenuHandler(this, contextMenuActionGroupId, javaClass.simpleName)
      else -> null
    }
  }

  override fun canZoom(zoomType: ZoomType): Boolean {
    return when (zoomType) {
      ZoomType.IN,
      ZoomType.OUT -> deviceType == DeviceType.XR_HEADSET || super.canZoom(zoomType)
      else -> deviceType != DeviceType.XR_HEADSET && super.canZoom(zoomType)
    }
  }

  override fun zoom(zoomType: ZoomType): Boolean {
    if (deviceType == DeviceType.XR_HEADSET) {
      when (zoomType) {
        ZoomType.IN -> xrInputController?.sendTranslation(0F, 0F, -TRANSLATION_STEP_SIZE) // Move forward.
        ZoomType.OUT -> xrInputController?.sendTranslation(0F, 0F, TRANSLATION_STEP_SIZE) // Move backward.
        else -> {}
      }
      return false
    }

    return super.zoom(zoomType)
  }

  protected enum class MultiTouchDragMode(val button: Int, val buttonMask: Int) {
    NONE(MouseEvent.NOBUTTON, 0),
    PINCH(MouseEvent.BUTTON1, BUTTON1_DOWN_MASK),
    PARALLEL_SWIPE(MouseEvent.BUTTON3, BUTTON3_DOWN_MASK),
  }

  private data class MultiTouchPivot(val normalizedX: Double, val normalizedY: Double, val deviceX: Int, val deviceY: Int)

  internal fun interface FrameListener {
    fun frameRendered(frameNumber: UInt, displayRectangle: Rectangle, displayOrientationQuadrants: Int, displayImage: BufferedImage)
  }

  protected open class HardwareInput {

    private var pressedModifierKeys = 0

    fun forwardEvent(event: KeyEvent) {
      event.consume()
      vkToMask[event.keyCode]?.let {
        when (event.id) {
          KEY_PRESSED -> pressedModifierKeys = pressedModifierKeys or it
          KEY_RELEASED -> pressedModifierKeys = pressedModifierKeys and it.inv()
          else -> {}
        }
      }
      sendToDevice(event.id, event.keyCode, event.modifiersEx)
    }

    fun resetMetaKeys() {
      if (pressedModifierKeys == 0) return
      for ((vk, mask) in vkToMask) {
        if (pressedModifierKeys and mask == 0) continue
        pressedModifierKeys = pressedModifierKeys and mask.inv()
        sendToDevice(KEY_RELEASED, vk, pressedModifierKeys)
      }
      pressedModifierKeys = 0
    }

    open fun sendToDevice(id: Int, keyCode: Int, modifiersEx: Int) {}

    companion object {
      private val vkToMask =
        mapOf(
          VK_SHIFT to SHIFT_DOWN_MASK,
          VK_CONTROL to CTRL_DOWN_MASK,
          VK_ALT to ALT_DOWN_MASK,
          VK_META to META_DOWN_MASK,
          VK_ALT_GRAPH to ALT_GRAPH_DOWN_MASK,
        )
    }
  }

  /** Attempts to restore a lost device connection. */
  protected inner class Reconnector(val reconnectLabel: String, private val progressMessage: String, val reconnect: () -> Unit) {

    /** Starts the reconnection attempt. */
    @UiThread
    fun start() {
      hideDisconnectedStateMessage()
      showLongRunningOperationIndicator(progressMessage)
      reconnect()
    }
  }

  private class DisconnectedStatePanel : JBPanel<DisconnectedStatePanel>(GridBagLayout()) {

    private val message =
      textComponent(text = "").apply {
        isOpaque = false
        isFocusable = false
        border = JBUI.Borders.empty()
      }

    val button = JButton("Reconnect")

    init {
      isVisible = false
      val topMargin = 0.45

      val c =
        GridBagConstraints().apply {
          fill = GridBagConstraints.BOTH
          gridx = 0
          gridy = 0
          weightx = 1.0
          weighty = topMargin
        }
      add(createFiller(), c)
      c.gridy = 3
      c.weighty = 1 - topMargin
      add(createFiller(), c)

      c.insets = JBUI.insets(10)
      c.weighty = 0.0
      c.fill = GridBagConstraints.HORIZONTAL
      c.gridy = 1
      add(message, c)

      c.gridy = 2
      c.fill = GridBagConstraints.NONE
      add(button, c)
    }

    fun showPanel(messageHtml: String, hyperlinkListener: HyperlinkListener?, reconnector: Reconnector? = null) {
      message.text = "<center>$messageHtml</center>"
      if (hyperlinkListener != null) {
        message.addHyperlinkListener(hyperlinkListener)
      }
      button.apply {
        if (reconnector == null) {
          isVisible = false
        } else {
          isVisible = true
          action =
            object : AbstractAction(reconnector.reconnectLabel) {
              override fun actionPerformed(event: ActionEvent) {
                reconnector.start()
              }
            }
          SwingUtilities.getRootPane(this)?.let { it.defaultButton = this }
        }
      }
      isVisible = true
      revalidate()
    }

    fun hidePanel() {
      for (listener in message.hyperlinkListeners) {
        message.removeHyperlinkListener(listener)
      }
      isVisible = false
      button.action = null
      revalidate()
    }

    private fun createFiller(): JBPanel<*> {
      return JBPanel<JBPanel<*>>()
        .withBorder(JBUI.Borders.empty())
        .withMinimumWidth(0)
        .withMinimumHeight(0)
        .withPreferredSize(0, 0)
        .andTransparent()
    }
  }

  private inner class MyInputMethodRequests : InputMethodRequests {

    override fun getTextLocation(offset: TextHitInfo?): Rectangle {
      val x = 0
      val y = height
      val rect = Rectangle(x, y, 1, 10)
      try {
        val componentLocation = locationOnScreen
        rect.translate(componentLocation.x, componentLocation.y)
      } catch (_: IllegalComponentStateException) {
        // Component not showing
      }
      return rect
    }

    override fun getLocationOffset(x: Int, y: Int): TextHitInfo? = null

    override fun getInsertPositionOffset(): Int = 0

    override fun getCommittedText(
      beginIndex: Int,
      endIndex: Int,
      attributes: Array<out AttributedCharacterIterator.Attribute>?,
    ): AttributedCharacterIterator {
      return AttributedString("").iterator
    }

    override fun getCommittedTextLength(): Int = 0

    override fun cancelLatestCommittedText(attributes: Array<out AttributedCharacterIterator.Attribute>?): AttributedCharacterIterator? =
      null

    override fun getSelectedText(attributes: Array<out AttributedCharacterIterator.Attribute>?): AttributedCharacterIterator {
      return AttributedString("").iterator
    }
  }

  protected inner class MyInputMethodListener : InputMethodListener {

    override fun inputMethodTextChanged(event: InputMethodEvent) {
      if (!isConnected) {
        return
      }
      val text = event.text
      val committedCharacterCount = event.committedCharacterCount
      if (text != null && committedCharacterCount > 0) {
        val buf = StringBuilder()
        var c = text.first()
        var count = 0
        while (c != CharacterIterator.DONE && count < committedCharacterCount) {
          buf.append(c)
          c = text.next()
          count++
        }
        if (count > 0) {
          val commitedText = buf.toString()
          sendTypedText(commitedText)
        }
      }
      event.consume()
    }

    override fun caretPositionChanged(event: InputMethodEvent) {
      event.consume()
    }
  }

  private inner class MyAwtEventListener : AWTEventListener {

    override fun eventDispatched(event: AWTEvent) {
      if (isDisposed) {
        return
      }
      when (event) {
        is InputEvent -> {
          val eventWindow = (event.component ?: event.source as? Component)?.let { it as? Window ?: SwingUtilities.getWindowAncestor(it) }
          val parentWindow = SwingUtilities.getWindowAncestor(this@AbstractDisplayView)
          val rawModifiers =
            if (event is MouseWheelEvent) {
              // AWT sets SHIFT_DOWN_MASK to indicate horizontal scrolling even when Shift is not pressed,
              // so preserve the physical Shift state from lastModifiers.
              (event.modifiersEx and SHIFT_DOWN_MASK.inv()) or (lastModifiers and SHIFT_DOWN_MASK)
            } else {
              event.modifiersEx
            }
          val isSameWindow = eventWindow == null || parentWindow == null || eventWindow === parentWindow
          val newModifiers = if (isSameWindow) rawModifiers else lastModifiers and rawModifiers
          val prevModifiers = lastModifiers
          lastModifiers = newModifiers
          updateMultiTouchPivotSuppression(event, rawModifiers)
          if (event is MouseEvent && event !is MouseWheelEvent) {
            endPanningIfButtonsReleased(newModifiers)
          }
          val changedModifiers = (prevModifiers xor newModifiers) and KEY_MODIFIERS_MASK
          if (event.source !== this@AbstractDisplayView && changedModifiers != 0) {
            onExternalModifiersChanged(changedModifiers, anchorAllowed = isMultiTouchPivotAnchorKeyPress(event))
          }
        }
        is WindowEvent -> {
          if (event.id == WindowEvent.WINDOW_DEACTIVATED && event.window === SwingUtilities.getWindowAncestor(this@AbstractDisplayView)) {
            val prevModifiers = lastModifiers
            lastModifiers = 0
            endPanning()
            onExternalModifiersChanged(prevModifiers and KEY_MODIFIERS_MASK, anchorAllowed = false)
            setMultiTouchMode(false)
            invalidateMultiTouchPivot(modifiers = prevModifiers, suppressShiftWithoutCtrl = true)
          }
        }
      }
    }
  }
}

internal class ContextMenuHandler(private val component: JComponent, private val groupId: String, private val place: String) :
  PopupHandler() {

  override fun invokePopup(comp: Component?, x: Int, y: Int) {
    val actionManager = ActionManager.getInstance()
    val actionGroup = actionManager.getAction(groupId) as? ActionGroup ?: return
    val popupMenu = actionManager.createActionPopupMenu(place, actionGroup)
    popupMenu.setTargetComponent(component)
    popupMenu.component.show(comp, x, y)
  }
}

internal fun buttonToMask(button: Int): Int {
  return when (button) {
    MouseEvent.BUTTON1 -> BUTTON1_DOWN_MASK
    MouseEvent.BUTTON2 -> BUTTON2_DOWN_MASK
    MouseEvent.BUTTON3 -> BUTTON3_DOWN_MASK
    else -> 0
  }
}

internal const val BUTTON_MASK = BUTTON1_DOWN_MASK or BUTTON2_DOWN_MASK or BUTTON3_DOWN_MASK
internal const val CTRL_SHIFT_DOWN_MASK = CTRL_DOWN_MASK or SHIFT_DOWN_MASK
internal const val PROJECTION_RECTANGLE_PROPERTY = "projectionRectangle"

private const val KEY_MODIFIERS_MASK = SHIFT_DOWN_MASK or CTRL_DOWN_MASK or META_DOWN_MASK or ALT_DOWN_MASK or ALT_GRAPH_DOWN_MASK
private const val PARALLEL_SWIPE_FINGER_OFFSET_RATIO = 0.1
