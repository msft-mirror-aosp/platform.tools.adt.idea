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
package com.android.tools.idea.streaming.core

import com.android.adblib.deviceInfo
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.sdklib.deviceprovisioner.LocalEmulatorProperties
import com.android.sdklib.deviceprovisioner.deviceType
import com.android.sdklib.internal.avd.AvdInfo
import com.android.tools.adtui.util.scaled
import com.android.tools.idea.streaming.RUNNING_DEVICES_TOOL_WINDOW_ID
import com.android.tools.idea.streaming.actions.StreamingAction
import com.google.common.html.HtmlEscapers
import com.intellij.ide.actions.ShowLogAction
import com.intellij.openapi.actionSystem.ActionButtonComponent
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionHolder
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.impl.InternalDecorator
import com.intellij.ui.ComponentUtil
import com.intellij.ui.components.JBLoadingPanel
import com.intellij.ui.dsl.builder.HyperlinkEventAction
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.components.DslLabel
import com.intellij.ui.dsl.builder.components.DslLabelType
import com.intellij.util.ui.JBUI
import icons.StudioIcons
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Graphics
import java.awt.HeadlessException
import java.awt.IllegalComponentStateException
import java.awt.KeyboardFocusManager
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.nio.ByteBuffer
import java.nio.file.Path
import java.util.EnumSet
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JRootPane
import javax.swing.SwingUtilities
import javax.swing.event.HyperlinkEvent
import javax.swing.event.HyperlinkListener
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers

/** The EDT coroutine context with [ModalityState.any], allowing execution while modal dialogs are open. */
internal val Dispatchers.EdtAnyModality: CoroutineContext
  get() = EDT + ModalityState.any().asContextElement()

fun ByteBuffer.getUInt(): UInt = getInt().toUInt()

fun ByteBuffer.putUInt(value: UInt): ByteBuffer = putInt(value.toInt())

/**
 * If this [AnActionEvent] is associated with an [ActionButtonComponent], returns that component. Otherwise, returns the first found
 * component associated with the given action belonging to the Running Devices tool window.
 */
fun AnActionEvent.findComponentForAction(action: AnAction): Component? = findComponentForAction(action, RUNNING_DEVICES_TOOL_WINDOW_ID)

/** Returns true if the tool window is detached ([ToolWindowType.WINDOWED] or [ToolWindowType.FLOATING]). */
internal val ToolWindow.isDetached: Boolean
  get() = type == ToolWindowType.WINDOWED || type == ToolWindowType.FLOATING

/**
 * If this [AnActionEvent] is associated with an [ActionButtonComponent], returns that component. Otherwise, returns the first found
 * component associated with the given action belonging to the given tool window.
 */
private fun AnActionEvent.findComponentForAction(action: AnAction, toolWindowId: String): Component? {
  val project = project ?: return null
  val component = inputEvent?.component
  if (component is ActionButtonComponent) {
    return component
  }
  val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(toolWindowId) ?: return null
  return toolWindow.component.parent?.findComponentForAction(action)
}

/**
 * Searches the AWT component tree starting from this [Component] for a component that is an [AnActionHolder] and holds the given action.
 */
private fun Component.findComponentForAction(action: AnAction): Component? {
  if (isComponentForAction(action)) {
    return this
  }
  if (this is Container) {
    val queue = ArrayDeque<Container>().also { it.add(this) }
    while (queue.isNotEmpty()) {
      for (child in queue.removeFirst().components) {
        if (child.isComponentForAction(action)) {
          return child
        }
        if (child is Container) {
          queue.add(child)
        }
      }
    }
  }
  return null
}

private fun Component.isComponentForAction(action: AnAction): Boolean = this is AnActionHolder && this.action.isEquivalentTo(action)

private fun AnAction.isEquivalentTo(action: AnAction): Boolean = this === action || (this is StreamingAction && mayDelegate(action))

// TODO(b/289230363): use DeviceHandle.state.properties.icon, since it is the source of truth for device icons.
internal val DeviceType.virtualDeviceIcon: Icon
  get() =
    when (this) {
      DeviceType.TV -> StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_TV
      DeviceType.AUTOMOTIVE -> StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_CAR
      DeviceType.WEAR -> StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_WEAR
      DeviceType.XR_HEADSET -> StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_HEADSET
      DeviceType.AI_GLASSES -> StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_GLASS
      else -> StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_PHONE
    }

internal val AvdInfo.icon: Icon
  get() = deviceType().virtualDeviceIcon

/**
 * Rounds the given value down to an integer if it is above 1, or to the nearest multiple of a small fraction that is close to `value/128`
 * and has the form of `1/2^n`.
 */
internal fun roundDownToNaturalNumberOrNearestSmallFraction(value: Double): Double {
  require(value >= 0.0)
  if (value == 0.0) {
    return value
  }
  if (value >= 1.0) {
    return floor(value)
  }
  val n = (-log2(value)).roundToInt() + 7
  val multiplier = (1 shl n.coerceIn(0, 30)).toDouble()
  return round(value * multiplier) / multiplier
}

/** Returns this integer multiplied by [scale] and rounded down towards zero. */
internal fun Int.scaledDown(scale: Double): Int = (this * scale).toInt()

/**
 * Returns this integer scaled and rounded up away from zero.
 *
 * @param scale the scale factor
 */
internal fun Int.scaledUp(scale: Double): Int = ceil(this * scale).roundToInt()

/** Returns this integer scaled by multiplying by [numerator] and then dividing by [denominator]. */
internal fun Int.scaledDown(numerator: Int, denominator: Int): Int = ((this.toLong() * numerator) / denominator).toInt()

/**
 * Converts this value from the `[0, fromRange-1]` interval to the `[0, toRange - 1]`interval by scaling by the `[toRange]/[fromRange]`
 * factor while maintaining symmetry with respect to the centers of the two intervals.
 *
 * The conversion is reversible, i.e. if `fromRange <= toRange`, then for every `i` in the `[0, fromRange-1]` interval
 * `i.scaledUnbiased(fromRange, toRange).scaledUnbiased(toRange, fromRange) = i`.
 */
internal fun Int.scaledUnbiased(fromRange: Int, toRange: Int): Int = ((this * 2L + 1) * toRange / (2 * fromRange)).toInt()

internal fun Point.scaledUnbiased(fromDim: Dimension, toDim: Dimension): Point =
  Point(x.scaledUnbiased(fromDim.width, toDim.width), y.scaledUnbiased(fromDim.height, toDim.height))

/**
 * Returns this Dimension if both its components are not greater than the [maximumValue], otherwise returns this Dimension scaled down to
 * satisfy this requirement while preserving the aspect ratio.
 */
internal fun Dimension.coerceAtMost(maximumValue: Dimension): Dimension {
  if (width <= maximumValue.width && height <= maximumValue.height) {
    return this
  }
  val scale = min(maximumValue.width.toDouble() / width, maximumValue.height.toDouble() / height).coerceAtMost(1.0)
  return Dimension(width.scaled(scale).coerceAtMost(maximumValue.width), height.scaled(scale).coerceAtMost(maximumValue.height))
}

internal val Container.sizeWithoutInsets: Dimension
  get() = Dimension(max(width - insets.left - insets.right, 0), max(height - insets.top - insets.bottom, 0))

internal fun Point.constrainInside(d: Dimension) = if (this in d) this else Point(x.coerceIn(0, d.width - 1), y.coerceIn(0, d.height - 1))

internal operator fun Dimension.contains(p: Point) = p.x in 0 until width && p.y in 0 until height

internal val Rectangle.right: Int
  get() = x + width

internal val Rectangle.bottom: Int
  get() = y + height

internal val MouseEvent.location: Point
  get() = Point(x, y)

/** Escapes a string to be rendered as HTML. */
internal fun String.htmlEscaped(): String = HtmlEscapers.htmlEscaper().escape(this)

/** Wraps the string with &lt;font color=...>, &lt;/font> tags. */
internal fun String.htmlColored(color: Color): String = "<font color=${(color.rgb and 0xFFFFFF).toString(16)}>$this</font>"

/** Removes the leading minus sign if the formatted number is zero (e.g. `"-0.0°"` or `"-0.00"`). */
internal fun String.cleanNegativeZero(): String = if (NEGATIVE_ZERO_REGEX.matches(this)) substring(1) else this

private val NEGATIVE_ZERO_REGEX = Regex("-0\\.0*(\\D.*)?")

/** Returns an HTML hyperlink for showing the log. */
internal fun getShowLogHyperlink(): String =
  if (ShowLogAction.isSupported()) "<a href='ShowLog'>log</a>".htmlColored(JBUI.CurrentTheme.Link.Foreground.ENABLED) else "log"

/** Returns a hyperlink listener for showing the log. */
internal fun createShowLogHyperlinkListener(): HyperlinkListener {
  return HyperlinkListener { event ->
    if (event.eventType == HyperlinkEvent.EventType.ACTIVATED && event.description == "ShowLog") {
      ShowLogAction.showLog()
    }
  }
}

/** Creates a text component supporting HTML. */
internal fun textComponent(
  @NlsContexts.Label text: String,
  maxLineLength: Int = MAX_LINE_LENGTH_WORD_WRAP,
  action: HyperlinkEventAction = HyperlinkEventAction.HTML_HYPERLINK_INSTANCE,
): JEditorPane {
  return DslLabel(DslLabelType.LABEL).apply {
    this.action = action
    this.maxLineLength = maxLineLength
    if (maxLineLength == MAX_LINE_LENGTH_WORD_WRAP) {
      limitPreferredSize = true
    }
    this.text = text
  }
}

internal fun Component.containsFocus(): Boolean {
  var component = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
  while (component != null) {
    if (component == this) {
      return true
    }
    component = component.parent
  }
  return false
}

/** Checks if the mouse pointer is inside this [Component]. */
fun Component.isMouseInside(): Boolean = mouseLocation() != null

/**
 * Returns the mouse pointer location in this [Component]'s coordinate space if the mouse is inside its unoccluded visible area, or null
 * otherwise.
 */
fun Component.mouseLocation(): Point? {
  // Ensure the component is showing on the screen before converting screen coordinates.
  if (!isShowing) {
    return null
  }
  // Get the current mouse pointer location on the screen.
  val pointerInfo =
    try {
      MouseInfo.getPointerInfo()
    } catch (_: HeadlessException) {
      null
    } ?: return null
  val mouseLocation = pointerInfo.location
  val screenLocation = Point(mouseLocation)
  // Convert the screen coordinates to the component's coordinate space.
  SwingUtilities.convertPointFromScreen(mouseLocation, this)
  if (!contains(mouseLocation) || (this is JComponent && !visibleRect.contains(mouseLocation))) {
    return null
  }
  val window = SwingUtilities.getWindowAncestor(this)
  if (window != null && isOccludedByAnotherWindow(window, screenLocation)) {
    return null
  }
  // Check that no overlapping sibling component (such as a floating toolbar or scrollbar) occludes the point.
  var child: Component = this
  var pointInChild = Point(mouseLocation)
  while (true) {
    val parent = child.parent ?: break
    if (parent is JRootPane || parent is Window) {
      break
    }
    val xInParent = pointInChild.x + child.x
    val yInParent = pointInChild.y + child.y
    if (!parent.contains(xInParent, yInParent)) {
      return null
    }
    if (parent.parent !is JBLoadingPanel) {
      for (sibling in parent.components) {
        if (sibling === child) {
          break
        }
        if (sibling.isVisible && sibling.contains(xInParent - sibling.x, yInParent - sibling.y)) {
          return null
        }
      }
    }
    pointInChild = Point(xInParent, yInParent)
    child = parent
  }
  return mouseLocation
}

private fun isOccludedByAnotherWindow(window: Window, screenPoint: Point): Boolean {
  if (containsInOwnedWindows(window, screenPoint)) {
    return true
  }
  if (window.isAlwaysOnTop) {
    return false
  }
  val activeWindow = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow ?: return false
  if (activeWindow === window) {
    return false
  }
  if (isOwnedBy(window, activeWindow)) {
    return containsInSiblingPopupWindows(activeWindow, window, screenPoint)
  }
  return containsScreenPoint(activeWindow, screenPoint) || containsInOwnedWindows(activeWindow, screenPoint)
}

private fun containsInSiblingPopupWindows(owner: Window, window: Window, screenPoint: Point): Boolean {
  for (owned in owner.ownedWindows) {
    if (owned === window) {
      continue
    }
    if (!isOwnedBy(window, owned) && (owned.type == Window.Type.POPUP || owned.isAlwaysOnTop)) {
      if (containsScreenPoint(owned, screenPoint) || containsInOwnedWindows(owned, screenPoint)) {
        return true
      }
    } else if (containsInSiblingPopupWindows(owned, window, screenPoint)) {
      return true
    }
  }
  return false
}

private fun containsInOwnedWindows(owner: Window, screenPoint: Point): Boolean {
  for (owned in owner.ownedWindows) {
    if (containsScreenPoint(owned, screenPoint) || containsInOwnedWindows(owned, screenPoint)) {
      return true
    }
  }
  return false
}

private fun containsScreenPoint(window: Window, screenPoint: Point): Boolean {
  if (!window.isShowing) {
    return false
  }
  return try {
    val loc = window.locationOnScreen
    screenPoint.x >= loc.x && screenPoint.y >= loc.y && screenPoint.x < loc.x + window.width && screenPoint.y < loc.y + window.height
  } catch (_: IllegalComponentStateException) {
    false
  }
}

private fun isOwnedBy(window: Window, potentialOwner: Window): Boolean {
  var current = window.owner
  while (current != null) {
    if (current === potentialOwner) {
      return true
    }
    current = current.owner
  }
  return false
}

/** Checks if the point with the given coordinates in this [Container]'s coordinate space is inside any of its visible child components. */
internal fun Container.anyVisibleChildContains(x: Int, y: Int): Boolean = components.any { it.isVisible && it.contains(x - it.x, y - it.y) }

internal inline fun <reified T : Any> Component.findAncestor(): T? = ComponentUtil.getStrictParentOfType(T::class.java, this)

internal val Component.containingDecorator: InternalDecorator?
  get() = findAncestor<InternalDecorator>()

internal fun createCircle(center: Point, radius: Int): Ellipse2D {
  val diameter = radius * 2.0
  return Ellipse2D.Double((center.x - radius).toDouble(), (center.y - radius).toDouble(), diameter, diameter)
}

internal fun Graphics.drawCircle(center: Point, radius: Int) {
  drawOval(center.x - radius, center.y - radius, radius * 2, radius * 2)
}

internal fun Graphics.fillCircle(center: Point, radius: Int) {
  fillOval(center.x - radius, center.y - radius, radius * 2, radius * 2)
}

internal fun Iterable<DeviceHandle>.findByStreamingDeviceId(deviceId: StreamingDeviceId): DeviceHandle? {
  return when (deviceId) {
    is StreamingDeviceId.EmulatorDeviceId -> findByAvdFolder(deviceId.emulatorId.avdFolder)
    is StreamingDeviceId.PhysicalDeviceId -> findBySerialNumber(deviceId.serialNumber)
  }
}

internal fun Iterable<DeviceHandle>.findByAvdFolder(avdFolder: Path): DeviceHandle? = find { it.avdFolder == avdFolder }

internal fun Iterable<DeviceHandle>.findBySerialNumber(serialNumber: String): DeviceHandle? = find { it.serialNumber == serialNumber }

/** AVD folder corresponding to the device handle, or null if the device is not an AVD. */
internal val DeviceHandle.avdFolder: Path?
  get() = (state.properties as? LocalEmulatorProperties)?.avdPath

/** The serial number of the device, or null if the device is not connected. */
internal val DeviceHandle.serialNumber: String?
  get() = state.connectedDevice?.deviceInfo?.serialNumber

internal val DeviceHandle.pairedPhoneId: DeviceId?
  get() = state.properties.pairedPhoneId

internal val DeviceHandle.deviceType: DeviceType?
  get() = state.properties.deviceType

/** Returns a non-blank error description for [throwable], falling back to its class name. */
internal fun formatErrorMessage(throwable: Throwable): String =
  throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName.ifEmpty { throwable.javaClass.name }

/** Kotlin-friendly wrapper for `EnumSet.noneOf(T::class.java)`. */
internal inline fun <reified T : Enum<T>> enumSetOf(): EnumSet<T> = EnumSet.noneOf(T::class.java)
