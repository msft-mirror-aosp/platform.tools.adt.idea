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
import com.android.tools.idea.ui.DISPLAY_ID_KEY
import com.android.tools.testlib.Adb
import com.android.tools.testlib.Emulator
import com.android.utils.executeWithRetries
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.DataSnapshotProvider
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RunsInEdt
import java.awt.event.KeyEvent
import java.awt.event.KeyEvent.VK_CONTROL
import java.awt.event.KeyEvent.VK_SHIFT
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
   * `InputReader` sets them for uinput virtual keyboard events, whereas direct `InputManager` injection only sets the generic bits.
   */
  private val includeSideMetaForKeyEvents: Boolean = useUInput

  @Before
  fun setUp() {
    val restarted = agentRule.setUInputEnabled(useUInput)
    if (restarted || !useUInput) {
      uinputVerified = false
    }
    if (useUInput && !uinputVerified) {
      val process = checkNotNull(agentRule.getAgentProcess()) { "Screen sharing agent is not running" }
      val flags = FLAGS_REGEX.find(process.second)?.groupValues?.get(1)?.toInt() ?: 0
      assertThat(flags and USE_UINPUT).isEqualTo(USE_UINPUT)

      // Send a probe key until the app receives it so the first test doesn't race with asynchronous InputReader device registration.
      runEventLogger {
        fakeUi.keyboard.setFocus(deviceView)
        executeWithRetries<InterruptedException>(LONG_DEVICE_OPERATION_TIMEOUT) {
          fakeUi.keyboard.type(' '.code)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLogs(AKEYCODE_SPACE.downUp(), 3.seconds)
        }
      }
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

        waitForLogs(char.androidCode.downUp(AKEYCODE_SHIFT_LEFT, includeSideMeta = true), INPUT_TIMEOUT)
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

        waitForLogs(androidKeyCode.downUp(AKEYCODE_SHIFT_LEFT, includeSideMeta = true), INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun keyEvents_shortcuts() {
    val sideMeta = includeSideMetaForKeyEvents
    val shortcutCases =
      mapOf(
        IdeActions.ACTION_COPY to AKEYCODE_COPY.downUp(),
        IdeActions.ACTION_CUT to AKEYCODE_CUT.downUp(),
        IdeActions.ACTION_PASTE to AKEYCODE_PASTE.downUp(),
        IdeActions.ACTION_SELECT_ALL to AKEYCODE_A.downUp(AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_UNDO to AKEYCODE_Z.downUp(AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_REDO to AKEYCODE_Z.downUp(AKEYCODE_SHIFT_LEFT, AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_EDITOR_MOVE_CARET_LEFT_WITH_SELECTION to
          AKEYCODE_DPAD_LEFT.downUp(AKEYCODE_SHIFT_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_EDITOR_NEXT_WORD to AKEYCODE_DPAD_RIGHT.downUp(AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_EDITOR_NEXT_WORD_WITH_SELECTION to
          AKEYCODE_DPAD_RIGHT.downUp(AKEYCODE_SHIFT_LEFT, AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
        IdeActions.ACTION_EDITOR_TEXT_START to AKEYCODE_MOVE_HOME.downUp(AKEYCODE_CTRL_LEFT, includeSideMeta = sideMeta),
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
  fun hardwareInput_keyboard() {
    val hardwareInputStorage = HardwareInputStateStorage.getInstance(agentRule.project)

    runEventLogger {
      hardwareInputStorage.setHardwareInputEnabled(deviceView.deviceId, true)
      try {
        fakeUi.keyboard.setFocus(deviceView)

        fakeUi.keyboard.pressAndRelease(KeyEvent.VK_A)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(AKEYCODE_A.downUp(), INPUT_TIMEOUT)

        fakeUi.keyboard.press(VK_SHIFT)
        try {
          fakeUi.keyboard.pressAndRelease(KeyEvent.VK_A)
        } finally {
          fakeUi.keyboard.release(VK_SHIFT)
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(AKEYCODE_A.downUp(AKEYCODE_SHIFT_LEFT, includeSideMeta = includeSideMetaForKeyEvents), INPUT_TIMEOUT)

        fakeUi.keyboard.press(VK_CONTROL)
        try {
          fakeUi.keyboard.pressAndRelease(KeyEvent.VK_A)
        } finally {
          fakeUi.keyboard.release(VK_CONTROL)
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(AKEYCODE_A.downUp(AKEYCODE_CTRL_LEFT, includeSideMeta = includeSideMetaForKeyEvents), INPUT_TIMEOUT)
      } finally {
        hardwareInputStorage.setHardwareInputEnabled(deviceView.deviceId, false)
      }
    }
  }

  companion object {
    private val FLAGS_REGEX = Regex("--flags=(\\d+)")

    private var uinputVerified = false

    @get:ClassRule
    @get:JvmStatic
    val agentRule: ScreenSharingAgentRule
      get() = ScreenSharingAgentRule.shared

    @JvmStatic @Parameters(name = "useUInput={0}") fun parameters(): List<Boolean> = listOf(false, true)
  }
}

// Short timeout for quick operations like an app responding to an input
internal val INPUT_TIMEOUT = 10.seconds

internal val adb: Adb
  get() = ScreenSharingAgentRule.shared.adb

internal val emulator: Emulator
  get() = ScreenSharingAgentRule.shared.emulator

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
  runEventLogger(adb, emulator, textInput, colorQuadrants, logClipboard, setClipboard, displayId, block)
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
internal fun Int.downUp(vararg modifierKeyCodes: Int, includeSideMeta: Boolean = false): List<String> {
  var meta = 0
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

internal fun waitForFirstFrame() {
  ScreenSharingAgentRule.shared.waitForFirstFrame()
}

internal fun waitFrames(numFrames: Int) {
  ScreenSharingAgentRule.shared.waitFrames(numFrames)
}
