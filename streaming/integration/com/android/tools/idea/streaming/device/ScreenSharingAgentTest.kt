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
package com.android.tools.idea.streaming.device

import com.android.tools.adtui.actions.executeAction
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.streaming.core.ANDROID_SCROLL_ADJUSTMENT_FACTOR
import com.android.tools.testlib.Adb
import com.android.tools.testlib.Emulator
import com.android.tools.tests.IdeaTestSuiteBase
import com.android.utils.executeWithRetries
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.DataSnapshotProvider
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RunsInEdt
import java.awt.Point
import java.awt.event.KeyEvent
import java.awt.event.KeyEvent.VK_CONTROL
import java.awt.event.KeyEvent.VK_SHIFT
import java.util.regex.Pattern
import kotlin.math.absoluteValue
import kotlin.math.sign
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import org.junit.ClassRule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.junit.runners.Suite
import org.junit.runners.Suite.SuiteClasses

@RunWith(Suite::class) @SuiteClasses(ScreenSharingAgentTest::class) class ScreenSharingAgentTestSuite : IdeaTestSuiteBase()

/**
 * Tests the functionality of the Screen Sharing Agent.
 *
 * Works by starting an emulator and then creating a [DeviceView] that starts screen sharing on the emulator.
 *
 * To debug this test in IntelliJ, run `bazel run //tools/adt/idea/streaming:ScreenSharingAgentTest_linux` first to download the system
 * image into `bazel-out/../../../external`.
 */
@RunWith(JUnit4::class)
@RunsInEdt
class ScreenSharingAgentTest {
  @Test
  fun framesReceived() {
    waitForFirstFrame()

    runEventLogger {
      waitUntilAppRespondsToTouch()

      // The device sends new video frames only when the contents of its display change. The app draws a crosshair at the location of
      // every touch, so every click changes the display contents and has to produce at least one new video frame.
      for (i in 0 until 30) {
        fakeUi.mouse.click(60 + i * 3, 160 + i * 3)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitFrames(1)
      }
    }
  }

  @Test
  fun keyEvents_letters_lowercase() {
    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for (char in 'a'..'z') {
        fakeUi.keyboard.type(char.code)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        waitForLogs(char.androidCode.downUp(), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_letters_uppercase() {
    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for (char in 'A'..'Z') {
        fakeUi.keyboard.type(char.code)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        waitForLogs(char.androidCode.downUp(AKEYCODE_SHIFT_LEFT), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_digits() {
    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for (char in '0'..'9') {
        fakeUi.keyboard.type(char.code)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        waitForLogs(char.androidCode.downUp(), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_punctuation() {
    val punctuationCases =
      mapOf(
        ' ' to AKEYCODE_SPACE,
        ',' to AKEYCODE_COMMA,
        '.' to AKEYCODE_PERIOD,
        '/' to AKEYCODE_SLASH,
        ';' to AKEYCODE_SEMICOLON,
        '\'' to AKEYCODE_APOSTROPHE,
        '[' to AKEYCODE_LEFT_BRACKET,
        ']' to AKEYCODE_RIGHT_BRACKET,
        '\\' to AKEYCODE_BACKSLASH,
        '-' to AKEYCODE_MINUS,
        '=' to AKEYCODE_EQUALS,
        '`' to AKEYCODE_GRAVE,
      )

    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for ((char, androidKeyCode) in punctuationCases) {
        fakeUi.keyboard.type(char.code)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        waitForLogs(androidKeyCode.downUp(), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_shiftedSymbols() {
    val shiftedSymbolCases =
      mapOf(
        '!' to AKEYCODE_1,
        '@' to AKEYCODE_2,
        '#' to AKEYCODE_3,
        '$' to AKEYCODE_4,
        '%' to AKEYCODE_5,
        '^' to AKEYCODE_6,
        '&' to AKEYCODE_7,
        '*' to AKEYCODE_8,
        '(' to AKEYCODE_9,
        ')' to AKEYCODE_0,
        '_' to AKEYCODE_MINUS,
        '+' to AKEYCODE_EQUALS,
        ':' to AKEYCODE_SEMICOLON,
        '"' to AKEYCODE_APOSTROPHE,
        '<' to AKEYCODE_COMMA,
        '>' to AKEYCODE_PERIOD,
        '?' to AKEYCODE_SLASH,
        '{' to AKEYCODE_LEFT_BRACKET,
        '}' to AKEYCODE_RIGHT_BRACKET,
        '|' to AKEYCODE_BACKSLASH,
        '~' to AKEYCODE_GRAVE,
      )

    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for ((char, androidKeyCode) in shiftedSymbolCases) {
        fakeUi.keyboard.type(char.code)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        waitForLogs(androidKeyCode.downUp(AKEYCODE_SHIFT_LEFT), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_unicodeCharacters() {
    // Characters that cannot be produced by pressing keys of the virtual keyboard are entered using Unicode composition that consists of
    // Ctrl+Shift+Alt+U followed by hexadecimal digits of the character code and Enter.
    val unicodeCases =
      mapOf(
        '\u00E9' to listOf(AKEYCODE_E, AKEYCODE_9), // Latin small letter e with acute
        '\u0416' to listOf(AKEYCODE_4, AKEYCODE_1, AKEYCODE_6), // Cyrillic capital letter zhe
        '\u4E2D' to listOf(AKEYCODE_4, AKEYCODE_E, AKEYCODE_2, AKEYCODE_D), // CJK ideograph "middle"
      )

    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for ((char, hexDigitKeyCodes) in unicodeCases) {
        fakeUi.keyboard.type(char.code)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        val expectedLogs =
          AKEYCODE_U.downUp(AKEYCODE_CTRL_LEFT, AKEYCODE_SHIFT_LEFT, AKEYCODE_ALT_LEFT) +
            hexDigitKeyCodes.flatMap { it.downUp() } +
            AKEYCODE_ENTER.downUp()
        waitForLogs(expectedLogs, INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_shortcuts() {
    val shortcutCases =
      mapOf(
        IdeActions.ACTION_COPY to AKEYCODE_COPY.downUp(),
        IdeActions.ACTION_CUT to AKEYCODE_CUT.downUp(),
        IdeActions.ACTION_PASTE to AKEYCODE_PASTE.downUp(),
        IdeActions.ACTION_SELECT_ALL to AKEYCODE_A.downUp(AKEYCODE_CTRL_LEFT),
        IdeActions.ACTION_UNDO to AKEYCODE_Z.downUp(AKEYCODE_CTRL_LEFT),
        IdeActions.ACTION_REDO to AKEYCODE_Z.downUp(AKEYCODE_SHIFT_LEFT, AKEYCODE_CTRL_LEFT),
        IdeActions.ACTION_EDITOR_MOVE_CARET_LEFT_WITH_SELECTION to AKEYCODE_DPAD_LEFT.downUp(AKEYCODE_SHIFT_LEFT),
        IdeActions.ACTION_EDITOR_NEXT_WORD to AKEYCODE_DPAD_RIGHT.downUp(AKEYCODE_CTRL_LEFT),
        IdeActions.ACTION_EDITOR_NEXT_WORD_WITH_SELECTION to AKEYCODE_DPAD_RIGHT.downUp(AKEYCODE_SHIFT_LEFT, AKEYCODE_CTRL_LEFT),
        IdeActions.ACTION_EDITOR_TEXT_START to AKEYCODE_MOVE_HOME.downUp(AKEYCODE_CTRL_LEFT),
      )

    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for ((actionId, expectedLogs) in shortcutCases) {
        // Use the keyboard shortcut assigned to the action in the active keymap.
        val hostKeyStroke = KeymapUtil.getKeyStrokes(KeymapUtil.getActiveKeymapShortcuts(actionId)).first()
        fakeUi.keyboard.hit(hostKeyStroke)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        waitForLogs(expectedLogs, INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_navigationKeyStrokes() {
    val navigationKeyStrokeCases =
      mapOf(
        KeyEvent.VK_LEFT to AKEYCODE_DPAD_LEFT,
        KeyEvent.VK_KP_LEFT to AKEYCODE_DPAD_LEFT,
        KeyEvent.VK_RIGHT to AKEYCODE_DPAD_RIGHT,
        KeyEvent.VK_KP_RIGHT to AKEYCODE_DPAD_RIGHT,
        KeyEvent.VK_UP to AKEYCODE_DPAD_UP,
        KeyEvent.VK_KP_UP to AKEYCODE_DPAD_UP,
        KeyEvent.VK_DOWN to AKEYCODE_DPAD_DOWN,
        KeyEvent.VK_KP_DOWN to AKEYCODE_DPAD_DOWN,
        KeyEvent.VK_HOME to AKEYCODE_MOVE_HOME,
        KeyEvent.VK_END to AKEYCODE_MOVE_END,
        KeyEvent.VK_PAGE_DOWN to AKEYCODE_PAGE_DOWN,
        KeyEvent.VK_PAGE_UP to AKEYCODE_PAGE_UP,
      )

    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for ((hostKeyStroke, androidKeyCode) in navigationKeyStrokeCases) {
        fakeUi.keyboard.pressAndRelease(hostKeyStroke)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        waitForLogs(androidKeyCode.downUp(), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_controlCharacters() {
    val controlCharacterCases =
      mapOf(
        KeyEvent.VK_ENTER to AKEYCODE_ENTER,
        KeyEvent.VK_TAB to AKEYCODE_TAB,
        KeyEvent.VK_ESCAPE to AKEYCODE_ESCAPE,
        KeyEvent.VK_BACK_SPACE to AKEYCODE_DEL,
        KeyEvent.VK_DELETE to AKEYCODE_FORWARD_DEL,
      )

    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for ((hostKeyStroke, androidKeyCode) in controlCharacterCases) {
        fakeUi.keyboard.pressAndRelease(hostKeyStroke)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        waitForLogs(androidKeyCode.downUp(), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun hardwareButtons() {
    runEventLogger {
      executeDeviceAction("android.device.volume.up.button")
      waitForLogs(AKEYCODE_VOLUME_UP.downUp(), INPUT_TIMEOUT)

      executeDeviceAction("android.device.volume.down.button")
      waitForLogs(AKEYCODE_VOLUME_DOWN.downUp(), INPUT_TIMEOUT)

      // The app doesn't receive key events for the Back button. It is notified through an OnBackInvokedCallback instead.
      executeDeviceAction("android.device.back.button")
      waitForLog(".*: BACK INVOKED", INPUT_TIMEOUT)
    }
  }

  @Test
  fun touchEvents_basic() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    runEventLogger {
      waitUntilAppRespondsToTouch()

      // Now that we know touch events can be received by the app, conduct the real test.
      for (x in 50..150 step 10) {
        for (y in 150..250 step 10) {
          fakeUi.mouse.click(x, y)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

          waitForLogs(Point(x, y).clickLogs(), INPUT_TIMEOUT)
        }
      }
    }
  }

  @Test
  fun touchEvents_dragAcrossDisplayBoundary() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    // The device display occupies the middle part of the view with empty areas on the left and on the right.
    val start = Point(100, 200)
    val inside = Point(120, 200)
    val outsideRight = Point(190, 210)
    val outsideLeft = Point(5, 100)
    assertThat(deviceView.toDeviceDisplayCoordinates(outsideRight)!!.x).isAtLeast(deviceView.deviceDisplaySize.width)
    assertThat(deviceView.toDeviceDisplayCoordinates(outsideLeft)!!.x).isLessThan(0)

    runEventLogger {
      waitUntilAppRespondsToTouch()

      fakeUi.mouse.press(start)
      try {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(start.pressLog(), INPUT_TIMEOUT)

        fakeUi.mouse.dragTo(inside)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(inside.dragToLog(), INPUT_TIMEOUT)

        // When the mouse pointer crosses the edge of the display, the touch moves to the edge and ends there.
        fakeUi.mouse.dragTo(outsideRight)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(
          listOf(
            ".*: TOUCH EVENT: ACTION_MOVE ${outsideRight.clampedCoordinates} p=1\\.0",
            ".*: TOUCH EVENT: ACTION_UP ${outsideRight.clampedCoordinates} p=1\\.0",
          ),
          INPUT_TIMEOUT,
        )

        // Continuing to drag outside the display and returning to it doesn't produce any events.
        fakeUi.mouse.dragTo(Point(195, 220))
        fakeUi.mouse.dragTo(Point(110, 230))
      } finally {
        fakeUi.mouse.release()
      }
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

      // Pressing a mouse button outside the display and dragging into the display doesn't produce any events.
      fakeUi.mouse.press(outsideLeft)
      try {
        fakeUi.mouse.dragTo(inside)
      } finally {
        fakeUi.mouse.release()
      }
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

      // Check that the app received no events after the touch ended at the edge of the display.
      fakeUi.keyboard.setFocus(deviceView)
      fakeUi.keyboard.type('0'.code)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForNextLogs(AKEYCODE_0.downUp(), INPUT_TIMEOUT)
    }
  }

  @Test
  fun touchEvents_drag() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    runEventLogger {
      waitUntilAppRespondsToTouch()

      // Build a set of points in the rectangle from (50, 150) to (150, 250) spaced out by 10 pixels in each dimension.
      val pointsToTouch: List<Point> = (50..150 step 10).flatMap { x -> (150..250 step 10).map { y -> Point(x, y) } }

      // Seed our RNG so every instance of the test will behave the same.
      val random = Random(42)
      // Partition the space into disjoint "random" paths of <= 10 points for which we will press on the first,
      // drag through the rest, and then release. This will give us a good variety of angles and distances to
      // drag the pointer.
      val paths = pointsToTouch.shuffled(random).chunked(10)
      for (path in paths) {
        fakeUi.mouse.press(path.first())
        try {
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLog(path.first().pressLog(), INPUT_TIMEOUT)

          for (p in path.drop(1)) {
            fakeUi.mouse.dragTo(p)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            waitForLog(p.dragToLog(), INPUT_TIMEOUT)
          }
        } finally {
          fakeUi.mouse.release()
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(path.last().releaseLog(), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun touchEvents_multitouch() {
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    val p1 = Point(60, 160)
    val p2 = Point(80, 180)
    runEventLogger {
      waitUntilAppRespondsToTouch()

      fakeUi.keyboard.setFocus(deviceView)
      fakeUi.mouse.moveTo(p1)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLogs(
        listOf(
          ".*: MOTION EVENT: ACTION_HOVER_ENTER ${p1.coordinates} p=0\\.0",
          ".*: MOTION EVENT: ACTION_HOVER_MOVE ${p1.coordinates} p=0\\.0",
        ),
        INPUT_TIMEOUT,
      )

      fakeUi.keyboard.press(VK_CONTROL)
      try {
        fakeUi.mouse.press(p1)
        try {
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLogs(
            listOf(
              ".*: MOTION EVENT: ACTION_HOVER_EXIT ${p1.coordinates} p=0\\.0",
              ".*: TOUCH EVENT: ACTION_DOWN ${p1.coordinates} p=1\\.0",
              ".*: TOUCH EVENT: ACTION_POINTER_DOWN\\(1\\) ${p1.coordinates} p=1\\.0 ${p1.mirroredCoordinates} p=1\\.0",
            ),
            INPUT_TIMEOUT,
          )

          fakeUi.mouse.dragTo(p2)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLog(".*: TOUCH EVENT: ACTION_MOVE ${p2.coordinates} p=1\\.0 ${p2.mirroredCoordinates} p=1\\.0", INPUT_TIMEOUT)
        } finally {
          fakeUi.mouse.release()
        }
      } finally {
        fakeUi.keyboard.release(VK_CONTROL)
      }
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLogs(
        listOf(
          ".*: TOUCH EVENT: ACTION_POINTER_UP\\(1\\) ${p2.coordinates} p=1\\.0 ${p2.mirroredCoordinates} p=0\\.0",
          ".*: TOUCH EVENT: ACTION_UP ${p2.coordinates} p=1\\.0",
        ),
        INPUT_TIMEOUT,
      )
    }
  }

  @Test
  fun scrollEvents_vertical() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    runEventLogger {
      waitUntilAppRespondsToScroll()

      // Now that we know motion events can be received by the app, conduct the real test.
      for (x in 50..150 step 10) {
        for (y in 150..250 step 10) {
          val rotation = (((x + y) / 10) % 10 + 1).let { if (it % 2 == 0) it / 2 else (it + 1) / -2 }
          fakeUi.mouse.wheel(x, y, rotation)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

          val sign = -rotation.sign // On Android, scrolling vertically is upside-down compared to AWT.
          var remainingRotation = (rotation * ANDROID_SCROLL_ADJUSTMENT_FACTOR).absoluteValue
          while (remainingRotation > 0) {
            val scrollAmount = remainingRotation.coerceAtMost(1.0)
            waitForLog(Point(x, y).scrollLog(v = (scrollAmount * sign).toFloat()), INPUT_TIMEOUT)
            remainingRotation -= scrollAmount
          }
        }
      }
    }
  }

  @Test
  fun scrollEvents_horizontal() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    runEventLogger {
      waitUntilAppRespondsToScroll()

      // Now that we know motion events can be received by the app, conduct the real test.
      for (x in 50..150 step 10) {
        for (y in 150..250 step 10) {
          val rotation = (((x + y) / 10) % 10 + 1).let { if (it % 2 == 0) it / 2 else (it + 1) / -2 }
          // Java fakes horizontal scrolling by saying the shift key is down
          fakeUi.keyboard.press(VK_SHIFT)
          fakeUi.mouse.wheel(x, y, rotation)
          fakeUi.keyboard.release(VK_SHIFT)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

          val sign = rotation.sign
          var remainingRotation = (rotation * ANDROID_SCROLL_ADJUSTMENT_FACTOR).absoluteValue
          while (remainingRotation > 0) {
            val scrollAmount = remainingRotation.coerceAtMost(1.0)
            waitForLog(Point(x, y).scrollLog(h = (scrollAmount * sign).toFloat()), INPUT_TIMEOUT)
            remainingRotation -= scrollAmount
          }
        }
      }
    }
  }

  private fun runEventLogger(block: EventLogStream.() -> Unit) {
    runEventLogger(adb, emulator, block)
  }

  /** Executes the given action the same way as if it was triggered by a keyboard shortcut while the device view was in focus. */
  private fun executeDeviceAction(actionId: String) {
    val deviceData = DataSnapshotProvider { sink ->
      sink[DEVICE_VIEW_KEY] = deviceView
      sink[DEVICE_CLIENT_KEY] = deviceView.deviceClient
      sink[DEVICE_CONTROLLER_KEY] = deviceView.deviceController
    }
    executeAction(actionId, deviceView, agentRule.project, place = ActionPlaces.KEYBOARD_SHORTCUT, extra = deviceData)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
  }

  /**
   * Touches the [WARM_UP_POINT] until the app registers the touch. This ensures that touch events can be received by the app before the
   * actual test begins. We don't really care if this first touch takes a few tries.
   */
  private fun EventLogStream.waitUntilAppRespondsToTouch() {
    executeWithRetries<InterruptedException>(LONG_DEVICE_OPERATION_TIMEOUT) {
      fakeUi.mouse.click(WARM_UP_POINT.x, WARM_UP_POINT.y)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLogs(WARM_UP_POINT.clickLogs(), INPUT_TIMEOUT)
    }
  }

  /**
   * Scrolls at the [WARM_UP_POINT] until the app registers the scroll. This ensures that motion events can be received by the app before
   * the actual test begins. We don't really care if this first scroll takes a few tries.
   */
  private fun EventLogStream.waitUntilAppRespondsToScroll() {
    executeWithRetries<InterruptedException>(LONG_DEVICE_OPERATION_TIMEOUT) {
      fakeUi.mouse.wheel(WARM_UP_POINT.x, WARM_UP_POINT.y, -1) // Vertical scrolling on Android is backward
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLog(WARM_UP_POINT.scrollLog(v = ANDROID_SCROLL_ADJUSTMENT_FACTOR.toFloat()), INPUT_TIMEOUT)
    }
  }

  companion object {
    // Short timeout for quick operations like an app responding to an input
    private val INPUT_TIMEOUT = 10.seconds

    /** A point outside the areas used by the tests, used for checking that the app is ready to receive input. */
    private val WARM_UP_POINT = Point(90, 90)

    @get:ClassRule @get:JvmStatic val agentRule = ScreenSharingAgentRule()

    private val adb: Adb
      get() = agentRule.adb

    private val emulator: Emulator
      get() = agentRule.emulator

    private val deviceView: DeviceView
      get() = agentRule.deviceView

    private val fakeUi: FakeUi
      get() = agentRule.fakeUi

    private val Char.androidCode: Int
      get() {
        return when (this) {
          in 'a'..'z' -> this.code - 'a'.code + AKEYCODE_A
          in 'A'..'Z' -> this.code - 'A'.code + AKEYCODE_A
          in '0'..'9' -> this.code - '0'.code + AKEYCODE_0
          else -> throw IllegalArgumentException("Only alphanumeric characters are supported!")
        }
      }

    /**
     * Returns the logs expected when the key is pressed and released while the given modifier keys are held down. The modifier keys are
     * pressed in the given order and released in the opposite order.
     */
    private fun Int.downUp(vararg modifierKeyCodes: Int): List<String> {
      return modifierKeyCodes.map { ".*: KEY DOWN: $it" } +
        listOf(".*: KEY DOWN: $this", ".*: KEY UP: $this") +
        modifierKeyCodes.reversed().map { ".*: KEY UP: $it" }
    }

    private fun Point.clickLogs(): List<String> = listOf(pressLog(), releaseLog())

    private fun Point.pressLog(): String = logForTouchEventAction("ACTION_DOWN")

    private fun Point.releaseLog(): String = logForTouchEventAction("ACTION_UP")

    private fun Point.dragToLog(): String = logForTouchEventAction("ACTION_MOVE")

    private fun Point.logForTouchEventAction(action: String): String = ".*: TOUCH EVENT: $action $coordinates p=1\\.0"

    private fun Point.scrollLog(v: Float = 0.0f, h: Float = 0.0f): String = ".*: MOTION EVENT: ACTION_SCROLL $coordinates v=$v h=$h"

    private val Point.coordinates: String
      get() {
        val devicePoint = deviceView.toDeviceDisplayCoordinates(this)!!
        return Pattern.quote("(${devicePoint.x.toDouble()},${devicePoint.y.toDouble()})")
      }

    /** Coordinates of the point of the device display closest to the given point of the device view. */
    private val Point.clampedCoordinates: String
      get() {
        val devicePoint = deviceView.toDeviceDisplayCoordinates(this)!!
        val displaySize = deviceView.deviceDisplaySize
        val x = devicePoint.x.coerceIn(0, displaySize.width - 1).toDouble()
        val y = devicePoint.y.coerceIn(0, displaySize.height - 1).toDouble()
        return Pattern.quote("($x,$y)")
      }

    private val Point.mirroredCoordinates: String
      get() {
        val devicePoint = deviceView.toDeviceDisplayCoordinates(this)!!
        val mirroredX = (deviceView.deviceDisplaySize.width - 1 - devicePoint.x).toDouble()
        val mirroredY = (deviceView.deviceDisplaySize.height - 1 - devicePoint.y).toDouble()
        return Pattern.quote("($mirroredX,$mirroredY)")
      }

    private fun waitForFirstFrame() {
      agentRule.waitForFirstFrame()
    }

    private fun waitFrames(numFrames: Int) {
      agentRule.waitFrames(numFrames)
    }
  }
}
