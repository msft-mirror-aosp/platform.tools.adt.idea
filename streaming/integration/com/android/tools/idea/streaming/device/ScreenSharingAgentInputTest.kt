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
package com.android.tools.idea.streaming.device

import com.android.tools.adtui.actions.executeAction
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.streaming.actions.HardwareInputStateStorage
import com.android.tools.idea.streaming.core.ANDROID_SCROLL_ADJUSTMENT_FACTOR
import com.android.tools.idea.ui.DISPLAY_ID_KEY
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
import org.junit.Before
import org.junit.ClassRule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters

/**
 * Input tests for the Screen Sharing Agent, parameterized across direct `InputManager` injection (`useUInput = false`) and virtual uinput
 * devices (`useUInput = true`).
 */
@RunWith(Parameterized::class)
@RunsInEdt
class ScreenSharingAgentInputTest(private val useUInput: Boolean) {
  /**
   * Whether `KeyEventMessage` modifier keys are expected to carry side-specific meta bits (e.g. [AMETA_CTRL_LEFT_ON]). Android's
   * `InputReader` sets them for uinput virtual keyboard events, whereas direct `InputManager` injection only sets the generic bits. The
   * agent restricts `VirtualKeyboard` to `feature_level >= 29` (`controller.cc`).
   */
  private val includeSideMetaForKeyEvents: Boolean = useUInput && agentRule.androidVersion.featureLevel >= 29

  /**
   * Whether pointer events go through `VirtualTablet` rather than `InputManager`. The agent restricts `VirtualTablet` to `feature_level >
   * 36` (`controller.cc`), while `VirtualKeyboard` is used for `feature_level >= 29`.
   */
  private val usesVirtualTablet: Boolean = useUInput && agentRule.androidVersion.featureLevel > 36

  /** Tool type expected for touch events (`TOOL_TYPE_FINGER` for `InputManager`, `TOOL_TYPE_STYLUS` for `VirtualTablet`). */
  private val touchToolType: Int = if (usesVirtualTablet) TOOL_TYPE_STYLUS else TOOL_TYPE_FINGER

  private val hoverMetadata: String = if (usesVirtualTablet) TOUCH_METADATA else MOUSE_METADATA

  @Before
  fun setUp() {
    val restarted = agentRule.setUInputEnabled(useUInput)
    if (restarted || !useUInput) {
      uinputVerified = false
      uinputLockMeta = 0
    }
    if (useUInput && !uinputVerified) {
      val process = checkNotNull(agentRule.getAgentProcess()) { "Screen sharing agent is not running" }
      val flags = FLAGS_REGEX.find(process.second)?.groupValues?.get(1)?.toInt() ?: 0
      assertThat(flags and USE_UINPUT).isEqualTo(USE_UINPUT)

      // Send a probe key until the app receives it so the first test doesn't race with asynchronous InputReader device registration,
      // and capture any persistent InputReader lock-key meta bits (e.g. AMETA_NUM_LOCK_ON on physical devices).
      var detectedLockMeta = 0
      runEventLogger {
        fakeUi.keyboard.setFocus(deviceView)
        executeWithRetries<InterruptedException>(LONG_DEVICE_OPERATION_TIMEOUT) {
          fakeUi.keyboard.type(' '.code)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          val downLine = waitForLogs(listOf(UINPUT_PROBE_DOWN_REGEX.pattern), 3.seconds).last()
          val meta = checkNotNull(UINPUT_PROBE_DOWN_REGEX.matchEntire(downLine)).groupValues[1].toInt(16)
          assertThat(meta and LOCK_META_MASK.inv()).isEqualTo(0)
          waitForLog(".*: KEY UP: $AKEYCODE_SPACE meta=0x${meta.toString(16)}", 3.seconds)
          detectedLockMeta = meta and LOCK_META_MASK
        }
      }
      uinputLockMeta = detectedLockMeta
      uinputVerified = true
    }
  }

  @Test
  fun keyEvents_letters_lowercase() {
    runEventLogger {
      fakeUi.keyboard.setFocus(deviceView)
      for (char in 'a'..'z') {
        fakeUi.keyboard.type(char.code)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        waitForLogs(char.androidCode.keyDownUp(), INPUT_TIMEOUT)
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

        waitForLogs(char.androidCode.keyDownUp(AKEYCODE_SHIFT_LEFT, includeSideMeta = true), INPUT_TIMEOUT)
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

        waitForLogs(char.androidCode.keyDownUp(), INPUT_TIMEOUT)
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

        waitForLogs(androidKeyCode.keyDownUp(), INPUT_TIMEOUT)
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

        waitForLogs(androidKeyCode.keyDownUp(AKEYCODE_SHIFT_LEFT, includeSideMeta = true), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_shortcuts() {
    val sideMeta = includeSideMetaForKeyEvents
    val shortcutCases =
      mapOf(
        IdeActions.ACTION_COPY to AKEYCODE_COPY.keyDownUp(),
        IdeActions.ACTION_CUT to AKEYCODE_CUT.keyDownUp(),
        IdeActions.ACTION_PASTE to AKEYCODE_PASTE.keyDownUp(),
        IdeActions.ACTION_SELECT_ALL to AKEYCODE_A.keyDownUp(AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_UNDO to AKEYCODE_Z.keyDownUp(AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_REDO to AKEYCODE_Z.keyDownUp(AKEYCODE_SHIFT_LEFT, AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_EDITOR_MOVE_CARET_LEFT_WITH_SELECTION to
          AKEYCODE_DPAD_LEFT.keyDownUp(AKEYCODE_SHIFT_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_EDITOR_NEXT_WORD to AKEYCODE_DPAD_RIGHT.keyDownUp(AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_EDITOR_NEXT_WORD_WITH_SELECTION to
          AKEYCODE_DPAD_RIGHT.keyDownUp(AKEYCODE_SHIFT_LEFT, AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_EDITOR_TEXT_START to AKEYCODE_MOVE_HOME.keyDownUp(AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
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

        waitForLogs(androidKeyCode.keyDownUp(), INPUT_TIMEOUT)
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

        waitForLogs(androidKeyCode.keyDownUp(), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun hardwareButtons() {
    runEventLogger {
      executeDeviceAction("android.device.volume.up.button")
      waitForLogs(AKEYCODE_VOLUME_UP.keyDownUp(), INPUT_TIMEOUT)

      executeDeviceAction("android.device.volume.down.button")
      waitForLogs(AKEYCODE_VOLUME_DOWN.keyDownUp(), INPUT_TIMEOUT)

      // Predictive back delivers an OnBackInvokedCallback by default on API 36+; earlier APIs deliver AKEYCODE_BACK unless opted in.
      executeDeviceAction("android.device.back.button")
      waitForLogs(expectedBackLogs(if (useUInput) uinputLockMeta else 0), INPUT_TIMEOUT)
    }
  }

  @Test
  fun hardwareInput_keyboard() {
    val hardwareInputStorage = HardwareInputStateStorage.getInstance(agentRule.project)

    runEventLogger {
      hardwareInputStorage.setHardwareInputEnabled(deviceView.deviceId, true)
      try {
        fakeUi.keyboard.setFocus(deviceView)

        fakeUi.keyboard.pressAndRelease(KeyEvent.VK_A)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(AKEYCODE_A.keyDownUp(), INPUT_TIMEOUT)

        fakeUi.keyboard.press(VK_SHIFT)
        try {
          fakeUi.keyboard.pressAndRelease(KeyEvent.VK_A)
        } finally {
          fakeUi.keyboard.release(VK_SHIFT)
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(AKEYCODE_A.keyDownUp(AKEYCODE_SHIFT_LEFT, includeSideMeta = includeSideMetaForKeyEvents), INPUT_TIMEOUT)

        fakeUi.keyboard.press(VK_CONTROL)
        try {
          fakeUi.keyboard.pressAndRelease(KeyEvent.VK_A)
        } finally {
          fakeUi.keyboard.release(VK_CONTROL)
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(AKEYCODE_A.keyDownUp(AKEYCODE_CTRL_LEFT, includeSideMeta = includeSideMetaForKeyEvents), INPUT_TIMEOUT)
      } finally {
        hardwareInputStorage.setHardwareInputEnabled(deviceView.deviceId, false)
      }
    }
  }

  @Test
  fun touchEvents_basic() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    runEventLogger {
      waitUntilAppRespondsToTouch(toolType = touchToolType)

      // Now that we know touch events can be received by the app, conduct the real test.
      for (x in 50..150 step 10) {
        for (y in 150..250 step 10) {
          fakeUi.mouse.click(x, y)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

          waitForLogs(Point(x, y).clickLogs(toolType = touchToolType), INPUT_TIMEOUT)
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
      waitUntilAppRespondsToTouch(toolType = touchToolType)

      fakeUi.mouse.press(start)
      try {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(start.pressLog(toolType = touchToolType), INPUT_TIMEOUT)

        fakeUi.mouse.dragTo(inside)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(inside.dragToLog(toolType = touchToolType), INPUT_TIMEOUT)

        // When the mouse pointer crosses the edge of the display, the touch moves to the edge and ends there.
        fakeUi.mouse.dragTo(outsideRight)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(
          listOf(
            ".*: TOUCH EVENT: ACTION_MOVE ${outsideRight.clampedCoordinates} p=1\\.0 t=$touchToolType $TOUCH_METADATA",
            ".*: TOUCH EVENT: ACTION_UP ${outsideRight.clampedCoordinates} p=${actionUpPressurePattern()} t=$touchToolType $TOUCH_METADATA",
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
      waitForNextLogs(AKEYCODE_0.keyDownUp(), INPUT_TIMEOUT)
    }
  }

  @Test
  fun touchEvents_drag() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    runEventLogger {
      waitUntilAppRespondsToTouch(toolType = touchToolType)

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
          waitForLog(path.first().pressLog(toolType = touchToolType), INPUT_TIMEOUT)

          for (p in path.drop(1)) {
            fakeUi.mouse.dragTo(p)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            waitForLog(p.dragToLog(toolType = touchToolType), INPUT_TIMEOUT)
          }
        } finally {
          fakeUi.mouse.release()
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(path.last().releaseLog(toolType = touchToolType), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun hoverEvents() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    val p1 = Point(60, 160)
    val p2 = Point(100, 200)
    val p3 = Point(130, 170)
    val outsideRight = Point(190, 210)
    assertThat(deviceView.toDeviceDisplayCoordinates(outsideRight)!!.x).isAtLeast(deviceView.deviceDisplaySize.width)

    runEventLogger {
      waitUntilAppRespondsToTouch(toolType = touchToolType)

      fakeUi.mouse.moveTo(p1)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForHoverEnter(p1)

      for (p in listOf(p2, p3)) {
        fakeUi.mouse.moveTo(p)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(".*: MOTION EVENT: ACTION_HOVER_MOVE ${p.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $hoverMetadata", INPUT_TIMEOUT)
      }

      fakeUi.mouse.moveTo(outsideRight)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      // uinput: StopHovering ends hovering at the last hovered position; InputManager: at the edge of the display.
      val exitCoordinates = if (usesVirtualTablet) p3.coordinates else outsideRight.clampedCoordinates
      waitForLog(".*: MOTION EVENT: ACTION_HOVER_EXIT $exitCoordinates p=0\\.0 t=$TOOL_TYPE_STYLUS $hoverMetadata", INPUT_TIMEOUT)

      // Further pointer movement outside the display does not produce any hover events.
      fakeUi.mouse.moveTo(Point(195, 220))
      fakeUi.keyboard.setFocus(deviceView)
      fakeUi.keyboard.type('0'.code)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForNextLogs(AKEYCODE_0.keyDownUp(), INPUT_TIMEOUT)
    }
  }

  @Test
  fun touchEvents_multitouch() {
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    val p1 = Point(60, 160)
    val p2 = Point(80, 180)
    runEventLogger {
      waitUntilAppRespondsToTouch(toolType = touchToolType)

      fakeUi.keyboard.setFocus(deviceView)
      fakeUi.mouse.moveTo(p1)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForHoverEnter(p1)

      fakeUi.keyboard.press(VK_CONTROL)
      try {
        fakeUi.mouse.press(p1)
        try {
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLogs(
            listOf(
              ".*: MOTION EVENT: ACTION_HOVER_EXIT ${p1.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $hoverMetadata",
              ".*: TOUCH EVENT: ACTION_DOWN ${p1.coordinates} p=1\\.0 t=$touchToolType $TOUCH_METADATA",
              ".*: TOUCH EVENT: ACTION_POINTER_DOWN\\(1\\) ${p1.coordinates} p=1\\.0 t=$touchToolType ${p1.mirroredCoordinates} p=1\\.0 t=$touchToolType $TOUCH_METADATA",
            ),
            INPUT_TIMEOUT,
          )

          fakeUi.mouse.dragTo(p2)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLog(
            ".*: TOUCH EVENT: ACTION_MOVE ${p2.coordinates} p=1\\.0 t=$touchToolType ${p2.mirroredCoordinates} p=1\\.0 t=$touchToolType $TOUCH_METADATA",
            INPUT_TIMEOUT,
          )
        } finally {
          fakeUi.mouse.release()
        }
      } finally {
        fakeUi.keyboard.release(VK_CONTROL)
      }
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      if (usesVirtualTablet) {
        // Controller releases virtual-tablet pointers in ascending ID order (pointer 0 before pointer 1).
        waitForLogs(
          listOf(
            ".*: TOUCH EVENT: ACTION_POINTER_UP\\(0\\) ${p2.coordinates} p=1\\.0 t=$touchToolType ${p2.mirroredCoordinates} p=1\\.0 t=$touchToolType $TOUCH_METADATA",
            ".*: TOUCH EVENT: ACTION_UP ${p2.mirroredCoordinates} p=${actionUpPressurePattern()} t=$touchToolType $TOUCH_METADATA",
          ),
          INPUT_TIMEOUT,
        )
      } else {
        waitForLogs(
          listOf(
            ".*: TOUCH EVENT: ACTION_POINTER_UP\\(1\\) ${p2.coordinates} p=1\\.0 t=$touchToolType ${p2.mirroredCoordinates} p=0\\.0 t=$touchToolType $TOUCH_METADATA",
            ".*: TOUCH EVENT: ACTION_UP ${p2.coordinates} p=${actionUpPressurePattern()} t=$touchToolType $TOUCH_METADATA",
          ),
          INPUT_TIMEOUT,
        )
      }
    }
  }

  @Test
  fun scrollEvents_vertical() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    runEventLogger {
      if (usesVirtualTablet) {
        waitUntilAppRespondsToTouch(toolType = touchToolType)

        for (rotation in listOf(-3, 3, -1, 1)) {
          fakeUi.mouse.wheel(100, 200, rotation)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

          val (v, h) = waitForCursorScroll()
          assertThat(h).isEqualTo(0.0f)
          val expectedV = (-rotation * ANDROID_SCROLL_ADJUSTMENT_FACTOR).toFloat()
          assertScaledScroll(v, expectedV)
        }
      } else {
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
  }

  @Test
  fun scrollEvents_horizontal() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    runEventLogger {
      if (usesVirtualTablet) {
        waitUntilAppRespondsToTouch(toolType = touchToolType)

        for (rotation in listOf(3, -3, 1, -1)) {
          fakeUi.keyboard.press(VK_SHIFT)
          try {
            fakeUi.mouse.wheel(100, 200, rotation)
          } finally {
            fakeUi.keyboard.release(VK_SHIFT)
          }
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

          val (v, h) = waitForCursorScroll()
          assertThat(v).isEqualTo(0.0f)
          val expectedH = (rotation * ANDROID_SCROLL_ADJUSTMENT_FACTOR).toFloat()
          assertScaledScroll(h, expectedH)
        }
      } else {
        waitUntilAppRespondsToScroll()

        // Now that we know motion events can be received by the app, conduct the real test.
        for (x in 50..150 step 10) {
          for (y in 150..250 step 10) {
            val rotation = (((x + y) / 10) % 10 + 1).let { if (it % 2 == 0) it / 2 else (it + 1) / -2 }
            // Java fakes horizontal scrolling by saying the shift key is down
            fakeUi.keyboard.press(VK_SHIFT)
            try {
              fakeUi.mouse.wheel(x, y, rotation)
            } finally {
              fakeUi.keyboard.release(VK_SHIFT)
            }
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
  }

  private fun EventLogStream.waitForHoverEnter(point: Point) {
    if (usesVirtualTablet) {
      waitForLog(".*: MOTION EVENT: ACTION_HOVER_ENTER ${point.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $hoverMetadata", INPUT_TIMEOUT)
    } else {
      waitForLogs(
        listOf(
          ".*: MOTION EVENT: ACTION_HOVER_ENTER ${point.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $hoverMetadata",
          ".*: MOTION EVENT: ACTION_HOVER_MOVE ${point.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $hoverMetadata",
        ),
        INPUT_TIMEOUT,
      )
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

  private fun Int.keyDownUp(vararg modifierKeyCodes: Int, includeSideMeta: Boolean = false): List<String> =
    downUp(*modifierKeyCodes, includeSideMeta = includeSideMeta, baseMeta = if (useUInput) uinputLockMeta else 0)

  companion object {
    private const val LOCK_META_MASK = AMETA_CAPS_LOCK_ON or AMETA_NUM_LOCK_ON or AMETA_SCROLL_LOCK_ON
    private val FLAGS_REGEX = Regex("--flags=(\\d+)")
    private val UINPUT_PROBE_DOWN_REGEX = Regex(".*: KEY DOWN: $AKEYCODE_SPACE meta=0x([0-9a-f]+)")

    // VirtualTablet emits EV_REL wheel events, which InputReader dispatches as SOURCE_MOUSE at the virtual cursor position.
    private val CURSOR_SCROLL_REGEX =
      Regex(".*: MOTION EVENT: ACTION_SCROLL \\([0-9.]+,[0-9.]+\\) v=(-?[0-9.]+) h=(-?[0-9.]+) $MOUSE_METADATA")

    private var uinputVerified = false
    private var uinputLockMeta = 0

    @get:ClassRule
    @get:JvmStatic
    val agentRule: ScreenSharingAgentRule
      get() = ScreenSharingAgentRule.shared

    @JvmStatic @Parameters(name = "useUInput={0}") fun parameters(): List<Boolean> = listOf(false, true)

    private fun Point.scrollLog(v: Float = 0.0f, h: Float = 0.0f): String =
      ".*: MOTION EVENT: ACTION_SCROLL $coordinates v=$v h=$h $TOUCH_METADATA"

    private fun EventLogStream.waitForCursorScroll(): Pair<Float, Float> {
      val line = waitForLogs(listOf(CURSOR_SCROLL_REGEX.pattern), INPUT_TIMEOUT).last()
      val match = checkNotNull(CURSOR_SCROLL_REGEX.matchEntire(line))
      return match.groupValues[1].toFloat() to match.groupValues[2].toFloat()
    }

    // CursorInputMapper applies velocity-based acceleration (scale >= 1.0) to rapid consecutive wheel events, even across direction
    // reversals, so verify direction and unaccelerated lower bound rather than an exact magnitude.
    private fun assertScaledScroll(actual: Float, unacceleratedExpected: Float) {
      assertThat(actual.sign).isEqualTo(unacceleratedExpected.sign)
      assertThat(actual.absoluteValue).isAtLeast(unacceleratedExpected.absoluteValue - 1e-4f)
    }
  }
}

// Short timeout for quick operations like an app responding to an input
internal val INPUT_TIMEOUT = 10.seconds

internal val deviceView: DeviceView
  get() = ScreenSharingAgentRule.shared.deviceView

internal val fakeUi: FakeUi
  get() = ScreenSharingAgentRule.shared.fakeUi

internal fun runEventLogger(
  textInput: Boolean = false,
  colorQuadrants: Boolean = false,
  logClipboard: Boolean = false,
  setClipboard: String? = null,
  displayId: Int? = null,
  block: EventLogStream.() -> Unit,
) {
  runEventLogger(
    ScreenSharingAgentRule.shared.deviceSerial,
    textInput,
    colorQuadrants,
    logClipboard,
    setClipboard,
    displayId,
    useExplicitReversePort = ScreenSharingAgentRule.shared.isRemoteDevice,
    block,
  )
}

/** Executes the given action the same way as if it was triggered by a keyboard shortcut while [view] was in focus. */
internal fun executeDeviceAction(actionId: String, view: DeviceView = deviceView) {
  val deviceData = DataSnapshotProvider { sink ->
    sink[DEVICE_VIEW_KEY] = view
    sink[DEVICE_CLIENT_KEY] = view.deviceClient
    sink[DEVICE_CONTROLLER_KEY] = view.deviceController
    sink[DISPLAY_ID_KEY] = view.displayId
  }
  executeAction(actionId, view, ScreenSharingAgentRule.shared.project, place = ActionPlaces.KEYBOARD_SHORTCUT, extra = deviceData)
  PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
}

/**
 * Touches the [WARM_UP_POINT] until the app registers the touch. This ensures that touch events can be received by the app before the
 * actual test begins. We don't really care if this first touch takes a few tries.
 */
internal fun EventLogStream.waitUntilAppRespondsToTouch(
  view: DeviceView = deviceView,
  ui: FakeUi = fakeUi,
  toolType: Int = TOOL_TYPE_FINGER,
) {
  executeWithRetries<InterruptedException>(LONG_DEVICE_OPERATION_TIMEOUT) {
    ui.mouse.click(WARM_UP_POINT.x, WARM_UP_POINT.y)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    waitForLogs(WARM_UP_POINT.clickLogs(view, toolType), INPUT_TIMEOUT)
  }
}

internal fun Point.clickLogs(view: DeviceView = deviceView, toolType: Int = TOOL_TYPE_FINGER): List<String> =
  listOf(pressLog(view, toolType), releaseLog(view, toolType))

internal fun Point.pressLog(view: DeviceView = deviceView, toolType: Int = TOOL_TYPE_FINGER): String =
  logForTouchEventAction("ACTION_DOWN", view, toolType)

internal fun Point.releaseLog(view: DeviceView = deviceView, toolType: Int = TOOL_TYPE_FINGER): String =
  logForTouchEventAction("ACTION_UP", view, toolType)

internal fun Point.dragToLog(view: DeviceView = deviceView, toolType: Int = TOOL_TYPE_FINGER): String =
  logForTouchEventAction("ACTION_MOVE", view, toolType)

// Some OEM input pipelines (e.g. Fujitsu) rewrite injected ACTION_UP pressure from 1.0 (e.g. to 0.1) before delivering the event.
internal fun actionUpPressurePattern(): String = if (ScreenSharingAgentRule.shared.isPhysicalDevice) """(?:0\.\d+|1\.0)""" else """1\.0"""

private fun Point.logForTouchEventAction(action: String, view: DeviceView, toolType: Int): String {
  val pressure = if (action == "ACTION_UP") actionUpPressurePattern() else """1\.0"""
  return ".*: TOUCH EVENT: $action ${coordinatesOn(view)} p=$pressure t=$toolType $TOUCH_METADATA"
}

internal val Char.androidCode: Int
  get() {
    return when (this) {
      in 'a'..'z' -> this.code - 'a'.code + AKEYCODE_A
      in 'A'..'Z' -> this.code - 'A'.code + AKEYCODE_A
      in '0'..'9' -> this.code - '0'.code + AKEYCODE_0
      else -> throw IllegalArgumentException("Only alphanumeric characters are supported!")
    }
  }

/**
 * Returns the logs expected when the key is pressed and released while the given modifier keys are held down. The modifier keys are pressed
 * in the given order and released in the opposite order.
 *
 * @param includeSideMeta whether the expected `meta` bitmask includes side-specific bits (e.g. [AMETA_SHIFT_LEFT_ON]), which Android's
 *   `KeyCharacterMap` sets for shifted characters sent via `TextInputMessage` and `InputReader` sets for uinput virtual keyboard events,
 *   whereas `KeyEventMessage` injected via `InputManager` sets only generic modifier bits.
 */
internal fun Int.downUp(vararg modifierKeyCodes: Int, includeSideMeta: Boolean = false, baseMeta: Int = 0): List<String> {
  var meta = baseMeta
  val logs = mutableListOf<String>()
  for (modifier in modifierKeyCodes) {
    meta = meta or modifierMetaMask(modifier, includeSideMeta)
    logs.add(".*: KEY DOWN: $modifier meta=0x${meta.toString(16)}")
  }
  logs.add(".*: KEY DOWN: $this meta=0x${meta.toString(16)}")
  logs.add(".*: KEY UP: $this meta=0x${meta.toString(16)}")
  for (modifier in modifierKeyCodes.reversed()) {
    meta = meta and modifierMetaMask(modifier, includeSideMeta).inv()
    logs.add(".*: KEY UP: $modifier meta=0x${meta.toString(16)}")
  }
  return logs
}

private fun modifierMetaMask(keyCode: Int, includeSideMeta: Boolean): Int =
  when (keyCode) {
    AKEYCODE_SHIFT_LEFT -> if (includeSideMeta) AMETA_SHIFT_ON or AMETA_SHIFT_LEFT_ON else AMETA_SHIFT_ON
    AKEYCODE_ALT_LEFT -> if (includeSideMeta) AMETA_ALT_ON or AMETA_ALT_LEFT_ON else AMETA_ALT_ON
    AKEYCODE_CTRL_LEFT -> if (includeSideMeta) AMETA_CTRL_ON or AMETA_CTRL_LEFT_ON else AMETA_CTRL_ON
    else -> throw IllegalArgumentException("Unsupported modifier key code: $keyCode")
  }

internal fun expectedBackLogs(baseMeta: Int = 0): List<String> =
  if (ScreenSharingAgentRule.shared.androidVersion.featureLevel >= 36) listOf(".*: BACK INVOKED")
  else AKEYCODE_BACK.downUp(baseMeta = baseMeta)

internal fun waitForFirstFrame() {
  ScreenSharingAgentRule.shared.waitForFirstFrame()
}

internal fun waitFrames(numFrames: Int) {
  ScreenSharingAgentRule.shared.waitFrames(numFrames)
}

/** A point outside the areas used by the tests, used for checking that the app is ready to receive input. */
private val WARM_UP_POINT = Point(90, 90)

private const val SOURCE_TOUCHSCREEN = 0x1002
private const val SOURCE_MOUSE = 0x2002
private const val SOURCE_STYLUS = 0x4002
internal const val TOOL_TYPE_FINGER = 1
internal const val TOOL_TYPE_STYLUS = 2
internal val TOUCH_METADATA = "src=0x${(SOURCE_STYLUS or SOURCE_TOUCHSCREEN).toString(16)} btn=0x0 abtn=0x0"
private val MOUSE_METADATA = "src=0x${SOURCE_MOUSE.toString(16)} btn=0x0 abtn=0x0"

internal val Point.coordinates: String
  get() = coordinatesOn(deviceView)

private fun Point.coordinatesOn(view: DeviceView): String {
  val devicePoint = view.toDeviceDisplayCoordinates(this)!!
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
