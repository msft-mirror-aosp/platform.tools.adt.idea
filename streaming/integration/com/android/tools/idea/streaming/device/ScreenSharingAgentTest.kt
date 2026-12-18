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

import com.android.SdkConstants.PRIMARY_DISPLAY_ID
import com.android.testutils.waitForCondition
import com.android.tools.adtui.actions.executeAction
import com.android.tools.adtui.swing.FakeMouse
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.DeviceMirroringSettings
import com.android.tools.idea.streaming.actions.HardwareInputStateStorage
import com.android.tools.idea.streaming.core.ANDROID_SCROLL_ADJUSTMENT_FACTOR
import com.android.tools.idea.streaming.core.AbstractDisplayView
import com.android.tools.idea.streaming.core.DisplayDescriptor
import com.android.tools.idea.streaming.core.DisplayType
import com.android.tools.idea.streaming.device.AndroidKeyEventActionType.ACTION_DOWN_AND_UP
import com.android.tools.idea.testing.flags.overrideForTest
import com.android.tools.idea.ui.DISPLAY_ID_KEY
import com.android.tools.testlib.Adb
import com.android.tools.testlib.Emulator
import com.android.tools.tests.IdeaTestSuiteBase
import com.android.utils.executeWithRetries
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.DataSnapshotProvider
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RunsInEdt
import com.intellij.ui.components.JBScrollPane
import java.awt.Color
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyEvent
import java.awt.event.KeyEvent.VK_CONTROL
import java.awt.event.KeyEvent.VK_SHIFT
import java.awt.image.BufferedImage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import kotlin.math.absoluteValue
import kotlin.math.sign
import kotlin.random.Random
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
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
  fun frameContent() {
    waitForFirstFrame()

    runEventLogger(colorQuadrants = true) {
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        val image = fakeUi.render(deviceView)
        val rect = deviceView.projectionRectangle ?: return@waitForCondition false
        hasColorQuadrants(image, rect)
      }
    }
  }

  @Test
  fun stopAndRestartVideoStream() {
    waitForFirstFrame()
    val deviceClient = deviceView.deviceClient
    val maxVideoSize = deviceView.size

    var streamStopped = false
    try {
      deviceClient.stopVideoStream(agentRule.project, PRIMARY_DISPLAY_ID)
      streamStopped = true

      runEventLogger(colorQuadrants = true) {
        waitUntilAppRespondsToTouch()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        fakeUi.render()
        val frameNumberWhileStopped = deviceView.frameNumber

        // Trigger multiple display redraws while the video stream is stopped and verify no new frames arrive.
        for (i in 0 until 5) {
          val p = Point(60 + i * 10, 160 + i * 10)
          fakeUi.mouse.click(p.x, p.y)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLogs(p.clickLogs(), INPUT_TIMEOUT)
          fakeUi.render()
        }
        assertThat(deviceView.frameNumber).isEqualTo(frameNumberWhileStopped)

        // Restart the video stream and verify frames resume cleanly with the color quadrants rendered.
        deviceClient.startVideoStream(agentRule.project, PRIMARY_DISPLAY_ID, maxVideoSize)
        streamStopped = false
        waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
          val image = fakeUi.render(deviceView)
          val rect = deviceView.projectionRectangle ?: return@waitForCondition false
          deviceView.frameNumber != frameNumberWhileStopped && hasColorQuadrants(image, rect)
        }
      }
    } finally {
      if (streamStopped && deviceView.isConnected) {
        runCatching {
          val frameBeforeRestart = deviceView.frameNumber
          deviceClient.startVideoStream(agentRule.project, PRIMARY_DISPLAY_ID, maxVideoSize)
          waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
            fakeUi.render()
            !deviceView.isConnected || deviceView.frameNumber != frameBeforeRestart
          }
        }
      }
    }
  }

  @Test
  fun videoResolutionChanges() {
    waitForFirstFrame()

    var latestFrameSize: Dimension? = null
    var initialFrameSize: Dimension? = null
    val frameListener = AbstractDisplayView.FrameListener { _, _, _, frame -> latestFrameSize = Dimension(frame.width, frame.height) }
    deviceView.addFrameListener(frameListener)
    val originalRootSize = fakeUi.root.size
    try {
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        fakeUi.render()
        latestFrameSize != null
      }
      val expectedInitialSize = latestFrameSize!!.also { initialFrameSize = it }
      val displaySize = deviceView.deviceDisplaySize
      val expectedAspectRatio = displaySize.width.toDouble() / displaySize.height

      // Enlarge the view to trigger SetMaxVideoResolutionMessage and verify the decoded frame grows while preserving aspect ratio.
      fakeUi.root.setSize(originalRootSize.width * 2, originalRootSize.height * 2)
      fakeUi.layoutAndDispatchEvents()
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        fakeUi.render()
        val size = latestFrameSize
        size != null && size.width > expectedInitialSize.width && size.height > expectedInitialSize.height
      }
      val enlargedFrameSize = latestFrameSize!!
      assertThat(enlargedFrameSize.width.toDouble() / enlargedFrameSize.height).isWithin(0.02).of(expectedAspectRatio)

      // Shrink back to the original size and verify the decoded frame resolution returns to its initial size.
      fakeUi.root.size = originalRootSize
      fakeUi.layoutAndDispatchEvents()
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        fakeUi.render()
        latestFrameSize == expectedInitialSize
      }
    } finally {
      if (fakeUi.root.size != originalRootSize) {
        fakeUi.root.size = originalRootSize
        fakeUi.layoutAndDispatchEvents()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        if (initialFrameSize != null && deviceView.isConnected) {
          runCatching {
            waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
              fakeUi.render()
              !deviceView.isConnected || latestFrameSize == initialFrameSize
            }
          }
        }
      }
      deviceView.removeFrameListener(frameListener)
    }
  }

  @Test
  fun deviceRotation() {
    waitForFirstFrame()
    val deviceController = deviceView.deviceController!!

    runEventLogger(colorQuadrants = true) {
      waitUntilAppRespondsToTouch()
      var orientationResetPending = false
      try {
        for (orientation in listOf(1, 2, 3, 0)) {
          if (orientation != 0) {
            orientationResetPending = true
          }
          deviceController.sendControlMessage(SetDeviceOrientationMessage(orientation))
          waitForLog(".*: ROTATION: $orientation", LONG_DEVICE_OPERATION_TIMEOUT)
          waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
            val image = fakeUi.render(deviceView)
            val rect = deviceView.projectionRectangle ?: return@waitForCondition false
            val aspectMatches = if (orientation % 2 == 1) rect.width > rect.height else rect.height > rect.width
            deviceView.displayOrientationQuadrants == orientation &&
              deviceView.displayOrientationCorrectionQuadrants == 0 &&
              aspectMatches &&
              hasColorQuadrants(image, rect)
          }
          if (orientation == 0) {
            orientationResetPending = false
          }

          val rect = deviceView.projectionRectangle!!
          val clickPoint = Point(rect.x + rect.width / 3, rect.y + rect.height / 4)
          val naturalPoint = deviceView.toDeviceDisplayCoordinates(clickPoint)!!
          val displaySize = deviceView.deviceDisplaySize
          val rotatedPoint =
            when (orientation) {
              1 -> Point(naturalPoint.y, displaySize.width - naturalPoint.x)
              2 -> Point(displaySize.width - naturalPoint.x, displaySize.height - naturalPoint.y)
              3 -> Point(displaySize.height - naturalPoint.y, naturalPoint.x)
              else -> naturalPoint
            }
          val expectedCoords = Pattern.quote("(${rotatedPoint.x.toDouble()},${rotatedPoint.y.toDouble()})")
          // InputDispatcher may momentarily drop touches while finishing a rotation transition.
          executeWithRetries<InterruptedException>(LONG_DEVICE_OPERATION_TIMEOUT) {
            fakeUi.mouse.click(clickPoint.x, clickPoint.y)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            waitForLogs(
              listOf(
                ".*: TOUCH EVENT: ACTION_DOWN $expectedCoords p=1\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA",
                ".*: TOUCH EVENT: ACTION_UP $expectedCoords p=1\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA",
              ),
              INPUT_TIMEOUT,
            )
          }
        }
      } finally {
        if (orientationResetPending && deviceView.isConnected) {
          runCatching {
            deviceController.sendControlMessage(SetDeviceOrientationMessage(0))
            waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
              fakeUi.render()
              !deviceView.isConnected ||
                (deviceView.displayOrientationQuadrants == 0 && deviceView.displayOrientationCorrectionQuadrants == 0)
            }
          }
        }
      }
    }
  }

  @Test
  fun clipboardSync_hostToDevice() {
    waitForFirstFrame()

    runEventLogger(logClipboard = true) {
      try {
        CopyPasteManager.getInstance().setContents(StringSelection("host-to-device-ascii"))
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(".*: CLIPBOARD: host-to-device-ascii", INPUT_TIMEOUT)

        CopyPasteManager.getInstance().setContents(StringSelection("host-to-device-éЖ中"))
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(".*: CLIPBOARD: host-to-device-éЖ中", INPUT_TIMEOUT)
      } finally {
        // Dismiss Android's ClipboardOverlay so it does not intercept subsequent touch/scroll tests.
        runCatching {
          adb.runCommand("shell", "am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS", emulator = emulator) {
            waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
          }
        }
      }
    }
  }

  @Test
  fun clipboardSync_deviceToHost() {
    waitForFirstFrame()
    val settings = DeviceMirroringSettings.getInstance()
    val originalSync = settings.synchronizeClipboard
    val originalMaxLength = settings.maxSyncedClipboardLength
    val copyPasteManager = CopyPasteManager.getInstance()
    val deviceController = deviceView.deviceController!!
    val receivedHostClips = mutableListOf<String>()
    val receivedAgentClips = CopyOnWriteArrayList<String>()
    val agentClipboardListener =
      object : DeviceController.DeviceClipboardListener {
        override fun onDeviceClipboardChanged(text: String, generation: Int) {
          receivedAgentClips.add(text)
        }
      }
    deviceController.addDeviceClipboardListener(agentClipboardListener)
    val listenerDisposable = Disposer.newDisposable("clipboardSync_deviceToHost")
    copyPasteManager.addContentChangedListener(
      { _, newTransferable ->
        if (newTransferable?.isDataFlavorSupported(DataFlavor.stringFlavor) == true) {
          (newTransferable.getTransferData(DataFlavor.stringFlavor) as? String)?.let(receivedHostClips::add)
        }
      },
      listenerDisposable,
    )

    try {
      // 1. Normal device-to-host sync.
      enableClipboardSyncAndWait("sync-ready")
      runEventLogger(setClipboard = "device-to-host-text") {}
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        copyPasteManager.getContents<String>(DataFlavor.stringFlavor) == "device-to-host-text"
      }

      // 2. Clipboard text exceeding maxSyncedClipboardLength is not synced.
      settings.maxSyncedClipboardLength = 10
      settings.synchronizeClipboard = false
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      enableClipboardSyncAndWait("limit-10")

      runEventLogger(setClipboard = "01234567890123456789") {
        // Wait for the agent to poll the oversized clip before overwriting it with "short-ok".
        adb.runCommand("logcat", "-s", "studio.screen.sharing:D", emulator = emulator) {
          waitForLog(".*Controller::SendClipboardChangedNotification: text=\"01234567890123456789\".*", LONG_DEVICE_OPERATION_TIMEOUT)
        }
      }
      runEventLogger(setClipboard = "short-ok") {}
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { copyPasteManager.getContents<String>(DataFlavor.stringFlavor) == "short-ok" }
      assertThat(receivedAgentClips).doesNotContain("01234567890123456789")
      assertThat(receivedHostClips).doesNotContain("01234567890123456789")

      // 3. Disabling clipboard sync sends StopClipboardSyncMessage and stops device-to-host updates.
      settings.synchronizeClipboard = false
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      adb.runCommand("logcat", "-s", "studio.screen.sharing:D", emulator = emulator) {
        // Anchor after "short-ok" so we match Step 3's StopClipboardSync rather than Step 2's.
        waitForLog(".*Controller::SendClipboardChangedNotification: text=\"short-ok\".*", LONG_DEVICE_OPERATION_TIMEOUT)
        waitForLog(".*Controller::StopClipboardSync.*", LONG_DEVICE_OPERATION_TIMEOUT)
      }

      // Shorter than maxSyncedClipboardLength (10) so it is not dropped by the length filter.
      runEventLogger(setClipboard = "stopped") {
        // Exceed Controller's 250ms poll interval so a still-active listener would send the clip.
        Thread.sleep(500)
      }
      settings.maxSyncedClipboardLength = originalMaxLength
      enableClipboardSyncAndWait("resumed")

      runEventLogger(setClipboard = "after-resume") {}
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { copyPasteManager.getContents<String>(DataFlavor.stringFlavor) == "after-resume" }
      assertThat(receivedAgentClips).doesNotContain("stopped")
      assertThat(receivedHostClips).doesNotContain("stopped")
    } finally {
      deviceController.removeDeviceClipboardListener(agentClipboardListener)
      Disposer.dispose(listenerDisposable)
      settings.maxSyncedClipboardLength = originalMaxLength
      settings.synchronizeClipboard = false
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      settings.synchronizeClipboard = originalSync
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      runCatching {
        adb.runCommand("shell", "am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS", emulator = emulator) {
          waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
        }
      }
    }
  }

  @Test
  fun displayConfiguration() {
    waitForFirstFrame()

    val displays = runBlocking { deviceView.deviceController!!.getDisplayConfigurations() }
    lateinit var expectedSize: Dimension
    adb.runCommand("shell", "wm", "size", emulator = emulator) {
      val match = waitForLog("Physical size: (\\d+)x(\\d+)", LONG_DEVICE_OPERATION_TIMEOUT)
      expectedSize = Dimension(match.group(1).toInt(), match.group(2).toInt())
    }
    assertThat(displays).containsExactly(DisplayDescriptor(PRIMARY_DISPLAY_ID, expectedSize, 0, DisplayType.INTERNAL))
    assertThat(deviceView.deviceDisplaySize).isEqualTo(expectedSize)
  }

  @Test
  fun secondaryOverlayDisplay() {
    withSecondaryOverlayDisplay { overlayDisplay, secondaryView, _ ->
      assertThat(overlayDisplay.size).isEqualTo(Dimension(720, 1280))
      assertThat(overlayDisplay.type).isEqualTo(DisplayType.OVERLAY)

      val displays = runBlocking { deviceView.deviceController!!.getDisplayConfigurations() }
      assertThat(displays).contains(overlayDisplay)
      assertThat(displays.map { it.displayId }).contains(PRIMARY_DISPLAY_ID)
      assertThat(secondaryView.deviceDisplaySize).isEqualTo(Dimension(720, 1280))
    }

    val remainingDisplays = runBlocking { deviceView.deviceController!!.getDisplayConfigurations() }
    assertThat(remainingDisplays.map { it.displayId }).containsExactly(PRIMARY_DISPLAY_ID)
  }

  @Test
  fun secondaryDisplayInput() {
    withSecondaryOverlayDisplay { overlayDisplay, secondaryView, secondaryUi ->
      val deviceController = deviceView.deviceController!!
      // Wait for the secondary display's home activity to finish its initial draw before `am start --display`; launching while its initial
      // OPEN transition is still pending can wedge BLASTSyncEngine on that display.
      waitForDisplayHomeDrawn(overlayDisplay.displayId)
      runEventLogger(displayId = overlayDisplay.displayId) {
        waitUntilAppRespondsToTouch(secondaryView, secondaryUi)

        // Verify touch click and drag coordinates are routed to the secondary display in its own 720x1280 coordinate space.
        val rect = secondaryView.projectionRectangle!!
        val p1 = Point(rect.x + rect.width / 3, rect.y + rect.height / 3)
        val p2 = Point(rect.x + rect.width * 2 / 3, rect.y + rect.height * 2 / 3)
        secondaryUi.mouse.click(p1.x, p1.y)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(p1.clickLogs(secondaryView), INPUT_TIMEOUT)

        secondaryUi.mouse.press(p1)
        try {
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLog(p1.pressLog(secondaryView), INPUT_TIMEOUT)

          secondaryUi.mouse.dragTo(p2)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLog(p2.dragToLog(secondaryView), INPUT_TIMEOUT)
        } finally {
          secondaryUi.mouse.release()
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(p2.releaseLog(secondaryView), INPUT_TIMEOUT)

        // Verify KeyEventMessage routing by display_id: an event targeting the primary display shifts focus there without reaching the
        // secondary display, while an event targeting the secondary display returns focus (possibly logging an asynchronous FOCUSED) and
        // arrives there.
        deviceController.sendControlMessage(KeyEventMessage(ACTION_DOWN_AND_UP, AKEYCODE_PAGE_DOWN, 0, PRIMARY_DISPLAY_ID))
        deviceController.sendControlMessage(KeyEventMessage(ACTION_DOWN_AND_UP, AKEYCODE_DPAD_RIGHT, 0, overlayDisplay.displayId))
        val keyLogs = waitForLogs(AKEYCODE_DPAD_RIGHT.downUp(), INPUT_TIMEOUT)
        assertThat(keyLogs.filter { it.contains("KEY ") }).hasSize(2)

        // Verify typed text via TextInputMessage reaches the focused secondary display.
        secondaryUi.keyboard.setFocus(secondaryView)
        secondaryUi.keyboard.type('x'.code)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs('x'.androidCode.downUp(), INPUT_TIMEOUT)

        // Shift focus back to the primary display so the action cannot rely on UNSPECIFIED_DISPLAY fallback.
        deviceController.sendControlMessage(KeyEventMessage(ACTION_DOWN_AND_UP, AKEYCODE_PAGE_DOWN, 0, PRIMARY_DISPLAY_ID))
        executeDeviceAction("android.device.back.button", secondaryView)
        waitForLog(".*: BACK INVOKED", INPUT_TIMEOUT)
      }
    }
  }

  @Test
  fun lockScreenState() {
    waitForFirstFrame()
    val deviceController = deviceView.deviceController!!
    val observedStates = CopyOnWriteArrayList<Boolean>()
    val lockScreenListener =
      object : DeviceController.LockScreenListener {
        override fun onLockScreenStateChanged(locked: Boolean) {
          observedStates.add(locked)
        }
      }
    deviceController.addLockScreenListener(lockScreenListener)

    var lockScreenEnabled = false
    try {
      assertThat(deviceController.isLockScreenActive).isFalse()
      assertThat(observedStates).containsExactly(false)

      var initiallyDisabled = false
      adb.runCommand("shell", "locksettings", "get-disabled", emulator = emulator) {
        initiallyDisabled = waitForLog("\\b(true|false|null)\\b", SHORT_DEVICE_OPERATION_TIMEOUT).group(1).toBoolean()
      }
      if (initiallyDisabled) {
        adb.runCommand("shell", "locksettings", "set-disabled", "false", emulator = emulator) {
          waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
        }
        lockScreenEnabled = true
      }

      // Wait for sleep to settle and confirm the locked state before waking: waiting avoids racing SystemUI's transient STARTING_TO_SLEEP
      // false toggle, and checking before wakeup handles KEYCODE_WAKEUP waking an insecure swipe lock screen directly to gone.
      adb.runCommand("shell", "input", "keyevent", "KEYCODE_SLEEP", emulator = emulator) {
        waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
      }
      waitForWakefulness("Asleep|Dozing")
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { deviceController.isLockScreenActive && observedStates.lastOrNull() == true }
      adb.runCommand("shell", "input", "keyevent", "KEYCODE_WAKEUP", emulator = emulator) {
        waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
      }
      waitForWakefulness("Awake")

      executeWithRetries<TimeoutException>(LONG_DEVICE_OPERATION_TIMEOUT) {
        adb.runCommand("shell", "wm", "dismiss-keyguard", emulator = emulator) {
          waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
        }
        waitForCondition(5.seconds) { !deviceController.isLockScreenActive && observedStates.lastOrNull() == false }
      }

      val states = observedStates.toList()
      assertThat(states.first()).isFalse()
      assertThat(states).contains(true)
      assertThat(states.last()).isFalse()
      assertThat(states.zipWithNext().all { (previous, current) -> previous != current }).isTrue()
    } finally {
      runCatching {
        adb.runCommand("shell", "input", "keyevent", "KEYCODE_WAKEUP", emulator = emulator) {
          waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
        }
        waitForWakefulness("Awake")
      }
      runCatching {
        if (deviceView.isConnected) {
          executeWithRetries<TimeoutException>(SHORT_DEVICE_OPERATION_TIMEOUT) {
            adb.runCommand("shell", "wm", "dismiss-keyguard", emulator = emulator) {
              waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
            }
            waitForCondition(3.seconds) { !deviceController.isLockScreenActive }
          }
        }
      }
      if (lockScreenEnabled) {
        runCatching {
          adb.runCommand("shell", "locksettings", "set-disabled", "true", emulator = emulator) {
            waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
          }
        }
      }
      deviceController.removeLockScreenListener(lockScreenListener)
    }
  }

  private fun waitForWakefulness(pattern: String) {
    adb.runCommand(
      "shell",
      $$"until out=$(dumpsys power); echo \"$out\" | grep -qE 'mWakefulness=($$pattern)' && " +
        $$"echo \"$out\" | grep -q 'mWakefulnessChanging=false'; do sleep 0.1; done && echo READY",
      emulator = emulator,
    ) {
      waitForLog("READY", LONG_DEVICE_OPERATION_TIMEOUT)
    }
  }

  private fun waitForDisplayHomeDrawn(displayId: Int) {
    adb.runCommand(
      "shell",
      "until dumpsys window windows | awk -v id=\"$displayId\" " +
        $$"'/^[[:space:]]*Window #/{d=0;b=0;s=0} match($0, \"mDisplayId=\" id \"([^0-9]|$)\"){d=1} " +
        "/ty=BASE_APPLICATION/{b=1} /mDrawState=HAS_DRAWN/{s=1} d&&b&&s{f=1;exit} END{exit !f}'; " +
        "do sleep 0.1; done && echo READY",
      emulator = emulator,
    ) {
      waitForLog("READY", LONG_DEVICE_OPERATION_TIMEOUT)
    }
  }

  @Test
  fun agentLifecycleAndRestart() {
    waitForFirstFrame()
    runBlocking { deviceView.deviceController!!.getDisplayConfigurations() }
    val initialProcess = agentRule.getAgentProcess()
    assertThat(initialProcess).isNotNull()
    assertThat(getSetting("global", "stay_on_while_plugged_in")).isEqualTo("7")

    var savedStayOn: String? = null
    var savedAccelRotation: String? = null
    var defaultSessionRestored = false
    try {
      // Stop the default session and set known values while no agent is running.
      agentRule.stopAgent()
      assertThat(agentRule.getAgentProcess()).isNull()
      savedStayOn = getSetting("global", "stay_on_while_plugged_in")
      savedAccelRotation = getSetting("system", "accelerometer_rotation")
      putSetting("global", "stay_on_while_plugged_in", "2")
      putSetting("system", "accelerometer_rotation", "1")

      // Start a fresh session with a StudioFlags override and verify it applies.
      agentRule.startAgent { StudioFlags.DEVICE_MIRRORING_VIDEO_CODEC.overrideForTest("vp8", it) }
      // Wait for Controller::Initialize() (including SessionEnvironment setup) to finish.
      runBlocking { deviceView.deviceController!!.getDisplayConfigurations() }
      val restartedProcess = agentRule.getAgentProcess()
      assertThat(restartedProcess).isNotNull()
      assertThat(restartedProcess!!.first).isNotEqualTo(initialProcess!!.first)
      assertThat(restartedProcess.second).contains("--codec=vp8")
      assertThat(getSetting("global", "stay_on_while_plugged_in")).isEqualTo("7")
      adb.runCommand(
        "shell",
        "if [ ! -e /data/local/tmp/.studio/screen-sharing-agent.jar ] && " +
          "[ ! -e /data/local/tmp/.studio/libscreen-sharing-agent.so ]; then echo CLEAN; else echo PRESENT; fi",
        emulator = emulator,
      ) {
        assertThat(waitForLog("(CLEAN|PRESENT)", SHORT_DEVICE_OPERATION_TIMEOUT).group(1)).isEqualTo("CLEAN")
      }

      // Trigger disabling accelerometer_rotation via SetDeviceOrientationMessage.
      deviceView.deviceController!!.sendControlMessage(SetDeviceOrientationMessage(0))
      runBlocking { deviceView.deviceController!!.getDisplayConfigurations() }
      assertThat(getSetting("system", "accelerometer_rotation")).isEqualTo("0")
      waitForFirstFrame()

      // Dispose the session and verify the agent exits and restores both scoped settings.
      agentRule.stopAgent()
      assertThat(agentRule.getAgentProcess()).isNull()
      assertThat(getSetting("global", "stay_on_while_plugged_in")).isEqualTo("2")
      assertThat(getSetting("system", "accelerometer_rotation")).isEqualTo("1")

      restoreSetting("global", "stay_on_while_plugged_in", savedStayOn)
      restoreSetting("system", "accelerometer_rotation", savedAccelRotation)

      // Reconnect with default flags and verify the override was cleared and streaming resumes.
      agentRule.startAgent()
      runBlocking { deviceView.deviceController!!.getDisplayConfigurations() }
      val reconnectedProcess = agentRule.getAgentProcess()
      assertThat(reconnectedProcess).isNotNull()
      assertThat(reconnectedProcess!!.first).isNotEqualTo(restartedProcess.first)
      assertThat(reconnectedProcess.second).doesNotContain("--codec=vp8")
      waitForFirstFrame()
      defaultSessionRestored = true
    } finally {
      if (!defaultSessionRestored) {
        runCatching { agentRule.stopAgent() }
        if (savedStayOn != null) {
          runCatching { restoreSetting("global", "stay_on_while_plugged_in", savedStayOn) }
        }
        if (savedAccelRotation != null) {
          runCatching { restoreSetting("system", "accelerometer_rotation", savedAccelRotation) }
        }
        runCatching { agentRule.startAgent() }
      }
    }
  }

  private fun getSetting(namespace: String, key: String): String {
    lateinit var value: String
    adb.runCommand("shell", $$"echo \"VAL:$(settings get $$namespace $$key)\"", emulator = emulator) {
      value = waitForLog("VAL:(.*)", SHORT_DEVICE_OPERATION_TIMEOUT).group(1).trim()
    }
    return value
  }

  private fun putSetting(namespace: String, key: String, value: String) {
    adb.runCommand("shell", "settings", "put", namespace, key, value, emulator = emulator) {
      waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
    }
  }

  private fun restoreSetting(namespace: String, key: String, value: String) {
    if (value == "null") {
      adb.runCommand("shell", "settings", "delete", namespace, key, emulator = emulator) {
        waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
      }
    } else {
      putSetting(namespace, key, value)
    }
  }

  private fun withSecondaryOverlayDisplay(block: (DisplayDescriptor, DeviceView, FakeUi) -> Unit) {
    waitForFirstFrame()
    val deviceController = deviceView.deviceController!!
    val addedDisplays = CopyOnWriteArrayList<DisplayDescriptor>()
    val removedDisplayIds = CopyOnWriteArrayList<Int>()
    val displayListener =
      object : DeviceController.DisplayListener {
        override fun onDisplayAddedOrChanged(displayId: Int, displaySize: Dimension, rotation: Int, displayType: DisplayType) {
          addedDisplays.add(DisplayDescriptor(displayId, displaySize, rotation, displayType))
        }

        override fun onDisplayRemoved(displayId: Int) {
          removedDisplayIds.add(displayId)
        }
      }
    deviceController.addDisplayListener(displayListener)
    val secondaryDisposable = Disposer.newDisposable("secondaryOverlayDisplay")
    var overlayConfigured = true
    var overlayDisplayId: Int? = null
    var secondaryViewCreated = false
    var secondaryDisposed = false

    try {
      adb.runCommand("shell", "settings", "put", "global", "overlay_display_devices", "720x1280/320", emulator = emulator) {
        waitForProcess(LONG_DEVICE_OPERATION_TIMEOUT)
      }

      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { addedDisplays.any { it.displayId != PRIMARY_DISPLAY_ID } }
      val overlayDisplay = addedDisplays.last { it.displayId != PRIMARY_DISPLAY_ID }
      overlayDisplayId = overlayDisplay.displayId

      val secondaryView =
        DeviceView(
          secondaryDisposable,
          deviceView.deviceClient,
          agentRule.project,
          overlayDisplay.displayId,
          overlayDisplay.type,
          overlayDisplay.size,
          overlayDisplay.orientation,
        )
      secondaryViewCreated = true
      val secondaryUi =
        FakeUi(
          JBScrollPane(secondaryView).apply {
            border = null
            isFocusable = true
            size = Dimension(200, 300)
          }
        )
      secondaryUi.render()
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
        var decodedFrameNumber = 0u
        deviceView.deviceClient.videoDecoder?.consumeDisplayFrame(overlayDisplay.displayId) { frame ->
          if (!frame.isEmpty) {
            decodedFrameNumber = frame.frameNumber
          }
        }
        secondaryUi.render()
        secondaryView.isConnected && decodedFrameNumber != 0u && secondaryView.frameNumber >= decodedFrameNumber
      }

      block(overlayDisplay, secondaryView, secondaryUi)

      Disposer.dispose(secondaryDisposable)
      secondaryDisposed = true
      // Wait for the agent to finish StopVideoStream before removing the overlay display.
      runBlocking { deviceController.getDisplayConfigurations() }
      adb.runCommand("shell", "settings", "delete", "global", "overlay_display_devices", emulator = emulator) {
        waitForProcess(LONG_DEVICE_OPERATION_TIMEOUT)
      }

      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { overlayDisplay.displayId in removedDisplayIds }
      overlayConfigured = false
    } finally {
      runCatching {
        if (!secondaryDisposed) {
          Disposer.dispose(secondaryDisposable)
          if (secondaryViewCreated && deviceView.isConnected) {
            runBlocking { deviceController.getDisplayConfigurations() }
          }
        }
      }
      if (overlayConfigured) {
        runCatching {
          adb.runCommand("shell", "settings", "delete", "global", "overlay_display_devices", emulator = emulator) {
            waitForProcess(LONG_DEVICE_OPERATION_TIMEOUT)
          }
          if (deviceView.isConnected) {
            waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) {
              !deviceView.isConnected ||
                (overlayDisplayId?.let { it in removedDisplayIds }
                  ?: (addedDisplays.none { it.displayId != PRIMARY_DISPLAY_ID && it.displayId !in removedDisplayIds } &&
                    runBlocking { deviceController.getDisplayConfigurations() }.all { it.displayId == PRIMARY_DISPLAY_ID }))
            }
          }
        }
      }
      deviceController.removeDisplayListener(displayListener)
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
  fun keyEvents_unicodeCharacters() {
    // Wait for the first frame so DeviceView transitions to CONNECTED and starts clipboard synchronization.
    waitForFirstFrame()

    // Enable Gboard's silent Unicode composition flag via WebDebugBridge (enabled by default in Gboard W / cl/978269688).
    // Wait for Gboard to persist the override to disk before restarting it so UnicodeInputModule picks up the flag.
    // This workaround won't be needed on API 38 and later system images.
    adb.runCommand(
      "shell",
      "su 0 content call" +
        " --uri content://com.google.android.inputmethod.latin.wdb/" +
        "com.google.android.libraries.inputmethod.webdebugbridge.WebDebugBridgeContentProvider" +
        " --method 9001" +
        " --arg CAHKsgQrEikKJwohZW5hYmxlX3NpbGVudF91bmljb2RlX2NvbXBvc2l0aW9uEgIIAQ" +
        " && until su 0 sh -c 'grep -qs enable_silent_unicode_composition" +
        " /data/user_de/0/com.google.android.inputmethod.latin/files/datastore/*" +
        " /data/user_de/0/com.google.android.inputmethod.latin/shared_prefs/*" +
        " /data/user/0/com.google.android.inputmethod.latin/files/datastore/*" +
        " /data/user/0/com.google.android.inputmethod.latin/shared_prefs/* 2>/dev/null'; do sleep 0.1; done" +
        " && echo GBOARD_FLAG_PERSISTED",
      emulator = emulator,
    ) {
      waitForLog("GBOARD_FLAG_PERSISTED", SHORT_DEVICE_OPERATION_TIMEOUT)
    }

    // Characters that cannot be produced by pressing keys of the virtual keyboard are entered using Unicode composition.
    val text = "\u00E9\u0416\u4E2D" // Latin small letter e with acute, Cyrillic capital letter zhe, CJK ideograph "middle".
    val copyPasteManager = CopyPasteManager.getInstance()
    copyPasteManager.setContents(StringSelection("Initial clipboard contents"))

    // Restart Gboard before launching the activity so UnicodeInputModule picks up enable_silent_unicode_composition.
    // FlagsDataStore loads asynchronously on startup and can occasionally race with UnicodeInputModule, so retry if
    // HardKeyTracker did not register Ctrl+Shift+Alt+U (lastModifier=4099, keyCodes=[49]) for the restarted Gboard PID.
    var completed = false
    for (attempt in 1..5) {
      adb.runCommand("shell", "am force-stop com.google.android.inputmethod.latin", emulator = emulator) {
        waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
      }

      runEventLogger(textInput = true) {
        // The input method doesn't process key events until the soft keyboard is shown.
        waitForLog(".*: IME SHOWN", LONG_DEVICE_OPERATION_TIMEOUT)
        try {
          var silentUnicodeRegistered = false
          adb.runCommand(
            "shell",
            "pid=\$(pidof com.google.android.inputmethod.latin)" +
              " && if logcat -d -s HardKeyTracker:I | grep -q \" \$pid .*lastModifier=4099, keyCodes=\\[49\\]\"; then" +
              " echo REGISTERED; else echo NOT_REGISTERED; fi",
            emulator = emulator,
          ) {
            silentUnicodeRegistered = waitForLog("(REGISTERED|NOT_REGISTERED)", SHORT_DEVICE_OPERATION_TIMEOUT).group(1) == "REGISTERED"
          }
          if (!silentUnicodeRegistered) {
            return@runEventLogger
          }

          fakeUi.keyboard.setFocus(deviceView)
          for ((i, char) in text.withIndex()) {
            fakeUi.keyboard.type(char.code)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            waitForLog(".*: TEXT: ${Pattern.quote(text.substring(0, i + 1))}", INPUT_TIMEOUT)
          }

          // Copy the contents of the text field to the device clipboard and check that they reach the host clipboard intact.
          for (actionId in listOf(IdeActions.ACTION_SELECT_ALL, IdeActions.ACTION_COPY)) {
            fakeUi.keyboard.hit(KeymapUtil.getKeyStrokes(KeymapUtil.getActiveKeymapShortcuts(actionId)).first())
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          }
          try {
            waitForCondition(INPUT_TIMEOUT) { copyPasteManager.getContents<String>(DataFlavor.stringFlavor) == text }
          } catch (_: TimeoutException) {
            fail(
              "Expected host clipboard to contain \"$text\" but it contains \"${copyPasteManager.getContents<String>(DataFlavor.stringFlavor)}\""
            )
          }
          completed = true
        } finally {
          // Hide the soft keyboard and dismiss the system clipboard overlay so neither interferes with subsequent tests.
          runCatching {
            adb.runCommand(
              "shell",
              "input keyevent KEYCODE_BACK && am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS",
              emulator = emulator,
            ) {
              waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
            }
            waitForLog(".*: IME HIDDEN", INPUT_TIMEOUT)
          }
        }
      }
      if (completed) {
        break
      }
    }
    assertThat(completed).isTrue()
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
            ".*: TOUCH EVENT: ACTION_MOVE ${outsideRight.clampedCoordinates} p=1\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA",
            ".*: TOUCH EVENT: ACTION_UP ${outsideRight.clampedCoordinates} p=1\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA",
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
  fun touchEvents_cancel() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    val p1 = Point(80, 180)
    val p2 = Point(120, 220)
    val deviceP1 = deviceView.toDeviceDisplayCoordinates(p1)!!
    val deviceController = deviceView.deviceController!!

    runEventLogger {
      waitUntilAppRespondsToTouch()

      var pointerDown = false
      try {
        // Case 1: Explicit ACTION_CANCEL terminates an active gesture.
        pointerDown = true
        deviceController.sendControlMessage(
          MotionEventMessage(
            listOf(MotionEventMessage.Pointer(deviceP1.x, deviceP1.y, 0)),
            MotionEventMessage.ACTION_DOWN,
            0,
            0,
            PRIMARY_DISPLAY_ID,
            false,
          )
        )
        waitForLog(p1.pressLog(), INPUT_TIMEOUT)

        deviceController.sendControlMessage(
          MotionEventMessage(
            listOf(MotionEventMessage.Pointer(deviceP1.x, deviceP1.y, 0)),
            MotionEventMessage.ACTION_CANCEL,
            0,
            0,
            PRIMARY_DISPLAY_ID,
            false,
          )
        )
        waitForLog(".*: TOUCH EVENT: ACTION_CANCEL ${p1.coordinates} p=0\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA", INPUT_TIMEOUT)
        pointerDown = false

        // Subsequent normal click succeeds after cancellation.
        fakeUi.mouse.click(p2.x, p2.y)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(p2.clickLogs(), INPUT_TIMEOUT)

        // Case 2: An invalid mid-gesture injection causes the agent to call InjectCancelMotionEvent
        // so subsequent gestures are not rejected by Android's InputDispatcher.
        pointerDown = true
        deviceController.sendControlMessage(
          MotionEventMessage(
            listOf(MotionEventMessage.Pointer(deviceP1.x, deviceP1.y, 0)),
            MotionEventMessage.ACTION_DOWN,
            0,
            0,
            PRIMARY_DISPLAY_ID,
            false,
          )
        )
        waitForLog(p1.pressLog(), INPUT_TIMEOUT)

        // Injecting a second ACTION_DOWN for the same pointer without ACTION_UP is rejected by InputDispatcher.
        deviceController.sendControlMessage(
          MotionEventMessage(
            listOf(MotionEventMessage.Pointer(deviceP1.x, deviceP1.y, 0)),
            MotionEventMessage.ACTION_DOWN,
            0,
            0,
            PRIMARY_DISPLAY_ID,
            false,
          )
        )
        waitForLog(".*: TOUCH EVENT: ACTION_CANCEL \\(0\\.0,0\\.0\\) p=0\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA", INPUT_TIMEOUT)
        pointerDown = false

        // Subsequent normal click still succeeds after agent-initiated cancellation.
        fakeUi.mouse.click(p2.x, p2.y)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(p2.clickLogs(), INPUT_TIMEOUT)
      } finally {
        if (pointerDown) {
          runCatching {
            deviceController.sendControlMessage(
              MotionEventMessage(
                listOf(MotionEventMessage.Pointer(deviceP1.x, deviceP1.y, 0)),
                MotionEventMessage.ACTION_CANCEL,
                0,
                0,
                PRIMARY_DISPLAY_ID,
                false,
              )
            )
          }
        }
      }
    }
  }

  @Test
  fun hardwareInput_mouse() {
    // Wait for at least one frame to be sure that the device's display rectangle is set.
    waitForFirstFrame()
    assertThat(deviceView.projectionRectangle).isNotNull()

    val p1 = Point(80, 180)
    val p2 = Point(120, 220)
    val hardwareInputStorage = HardwareInputStateStorage.getInstance(agentRule.project)

    runEventLogger {
      waitUntilAppRespondsToTouch()

      hardwareInputStorage.setHardwareInputEnabled(deviceView.deviceId, true)
      try {
        fakeUi.mouse.press(p1, FakeMouse.Button.LEFT)
        try {
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLogs(
            listOf(
              ".*: TOUCH EVENT: ACTION_DOWN ${p1.coordinates} p=1\\.0 t=$TOOL_TYPE_STYLUS src=0x2002 btn=0x1 abtn=0x0",
              ".*: MOTION EVENT: ACTION_BUTTON_PRESS ${p1.coordinates} p=1\\.0 t=$TOOL_TYPE_STYLUS src=0x2002 btn=0x1 abtn=0x1",
            ),
            INPUT_TIMEOUT,
          )

          fakeUi.mouse.dragTo(p2)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLog(
            ".*: TOUCH EVENT: ACTION_MOVE ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_STYLUS src=0x2002 btn=0x1 abtn=0x0",
            INPUT_TIMEOUT,
          )
        } finally {
          fakeUi.mouse.release()
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(
          listOf(
            ".*: MOTION EVENT: ACTION_BUTTON_RELEASE ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_STYLUS src=0x2002 btn=0x0 abtn=0x1",
            ".*: TOUCH EVENT: ACTION_UP ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_STYLUS src=0x2002 btn=0x0 abtn=0x0",
          ),
          INPUT_TIMEOUT,
        )

        fakeUi.mouse.press(p2, FakeMouse.Button.RIGHT)
        try {
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLogs(
            listOf(
              ".*: TOUCH EVENT: ACTION_DOWN ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_STYLUS src=0x2002 btn=0x2 abtn=0x0",
              ".*: MOTION EVENT: ACTION_BUTTON_PRESS ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_STYLUS src=0x2002 btn=0x2 abtn=0x2",
            ),
            INPUT_TIMEOUT,
          )
        } finally {
          fakeUi.mouse.release()
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(
          listOf(
            ".*: MOTION EVENT: ACTION_BUTTON_RELEASE ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_STYLUS src=0x2002 btn=0x0 abtn=0x2",
            ".*: TOUCH EVENT: ACTION_UP ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_STYLUS src=0x2002 btn=0x0 abtn=0x0",
          ),
          INPUT_TIMEOUT,
        )
      } finally {
        hardwareInputStorage.setHardwareInputEnabled(deviceView.deviceId, false)
      }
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
        waitForLogs(AKEYCODE_A.downUp(AKEYCODE_SHIFT_LEFT), INPUT_TIMEOUT)

        fakeUi.keyboard.press(VK_CONTROL)
        try {
          fakeUi.keyboard.pressAndRelease(KeyEvent.VK_A)
        } finally {
          fakeUi.keyboard.release(VK_CONTROL)
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLogs(AKEYCODE_A.downUp(AKEYCODE_CTRL_LEFT), INPUT_TIMEOUT)
      } finally {
        hardwareInputStorage.setHardwareInputEnabled(deviceView.deviceId, false)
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
      waitUntilAppRespondsToTouch()

      fakeUi.mouse.moveTo(p1)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLogs(
        listOf(
          ".*: MOTION EVENT: ACTION_HOVER_ENTER ${p1.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $MOUSE_METADATA",
          ".*: MOTION EVENT: ACTION_HOVER_MOVE ${p1.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $MOUSE_METADATA",
        ),
        INPUT_TIMEOUT,
      )

      for (p in listOf(p2, p3)) {
        fakeUi.mouse.moveTo(p)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        waitForLog(".*: MOTION EVENT: ACTION_HOVER_MOVE ${p.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $MOUSE_METADATA", INPUT_TIMEOUT)
      }

      // Moving the pointer outside the display ends hovering at the edge of the display.
      fakeUi.mouse.moveTo(outsideRight)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLog(
        ".*: MOTION EVENT: ACTION_HOVER_EXIT ${outsideRight.clampedCoordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $MOUSE_METADATA",
        INPUT_TIMEOUT,
      )

      // Further pointer movement outside the display does not produce any hover events.
      fakeUi.mouse.moveTo(Point(195, 220))
      fakeUi.keyboard.setFocus(deviceView)
      fakeUi.keyboard.type('0'.code)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForNextLogs(AKEYCODE_0.downUp(), INPUT_TIMEOUT)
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
          ".*: MOTION EVENT: ACTION_HOVER_ENTER ${p1.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $MOUSE_METADATA",
          ".*: MOTION EVENT: ACTION_HOVER_MOVE ${p1.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $MOUSE_METADATA",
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
              ".*: MOTION EVENT: ACTION_HOVER_EXIT ${p1.coordinates} p=0\\.0 t=$TOOL_TYPE_STYLUS $MOUSE_METADATA",
              ".*: TOUCH EVENT: ACTION_DOWN ${p1.coordinates} p=1\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA",
              ".*: TOUCH EVENT: ACTION_POINTER_DOWN\\(1\\) ${p1.coordinates} p=1\\.0 t=$TOOL_TYPE_FINGER ${p1.mirroredCoordinates} p=1\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA",
            ),
            INPUT_TIMEOUT,
          )

          fakeUi.mouse.dragTo(p2)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          waitForLog(
            ".*: TOUCH EVENT: ACTION_MOVE ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_FINGER ${p2.mirroredCoordinates} p=1\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA",
            INPUT_TIMEOUT,
          )
        } finally {
          fakeUi.mouse.release()
        }
      } finally {
        fakeUi.keyboard.release(VK_CONTROL)
      }
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLogs(
        listOf(
          ".*: TOUCH EVENT: ACTION_POINTER_UP\\(1\\) ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_FINGER ${p2.mirroredCoordinates} p=0\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA",
          ".*: TOUCH EVENT: ACTION_UP ${p2.coordinates} p=1\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA",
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

  private fun enableClipboardSyncAndWait(probeText: String) {
    runEventLogger(logClipboard = true) {
      DeviceMirroringSettings.getInstance().synchronizeClipboard = true
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      CopyPasteManager.getInstance().setContents(StringSelection(probeText))
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLog(".*: CLIPBOARD: ${Pattern.quote(probeText)}", LONG_DEVICE_OPERATION_TIMEOUT)
    }
  }

  private fun runEventLogger(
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
  private fun executeDeviceAction(actionId: String, view: DeviceView = deviceView) {
    val deviceData = DataSnapshotProvider { sink ->
      sink[DEVICE_VIEW_KEY] = view
      sink[DEVICE_CLIENT_KEY] = view.deviceClient
      sink[DEVICE_CONTROLLER_KEY] = view.deviceController
      sink[DISPLAY_ID_KEY] = view.displayId
    }
    executeAction(actionId, view, agentRule.project, place = ActionPlaces.KEYBOARD_SHORTCUT, extra = deviceData)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
  }

  /**
   * Touches the [WARM_UP_POINT] until the app registers the touch. This ensures that touch events can be received by the app before the
   * actual test begins. We don't really care if this first touch takes a few tries.
   */
  private fun EventLogStream.waitUntilAppRespondsToTouch(view: DeviceView = deviceView, ui: FakeUi = fakeUi) {
    executeWithRetries<InterruptedException>(LONG_DEVICE_OPERATION_TIMEOUT) {
      ui.mouse.click(WARM_UP_POINT.x, WARM_UP_POINT.y)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLogs(WARM_UP_POINT.clickLogs(view), INPUT_TIMEOUT)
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

    private const val AMETA_SHIFT_ON = 0x1
    private const val AMETA_ALT_ON = 0x2
    private const val AMETA_SHIFT_LEFT_ON = 0x40
    private const val AMETA_CTRL_ON = 0x1000

    /**
     * Returns the logs expected when the key is pressed and released while the given modifier keys are held down. The modifier keys are
     * pressed in the given order and released in the opposite order.
     *
     * @param includeSideMeta whether the expected `meta` bitmask includes side-specific bits (e.g. `AMETA_SHIFT_LEFT_ON`), which Android's
     *   `KeyCharacterMap` sets for shifted characters sent via `TextInputMessage`, whereas `KeyEventMessage` sets only generic modifier
     *   bits.
     */
    private fun Int.downUp(vararg modifierKeyCodes: Int, includeSideMeta: Boolean = false): List<String> {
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
        AKEYCODE_ALT_LEFT -> AMETA_ALT_ON
        AKEYCODE_CTRL_LEFT -> AMETA_CTRL_ON
        else -> throw IllegalArgumentException("Unsupported modifier key code: $keyCode")
      }

    private const val SOURCE_TOUCHSCREEN = 0x1002
    private const val SOURCE_MOUSE = 0x2002
    private const val SOURCE_STYLUS = 0x4002
    private const val TOOL_TYPE_FINGER = 1
    private const val TOOL_TYPE_STYLUS = 2
    private val TOUCH_METADATA = "src=0x${(SOURCE_STYLUS or SOURCE_TOUCHSCREEN).toString(16)} btn=0x0 abtn=0x0"
    private val MOUSE_METADATA = "src=0x${SOURCE_MOUSE.toString(16)} btn=0x0 abtn=0x0"

    private fun Point.clickLogs(view: DeviceView = deviceView): List<String> = listOf(pressLog(view), releaseLog(view))

    private fun Point.pressLog(view: DeviceView = deviceView): String = logForTouchEventAction("ACTION_DOWN", view)

    private fun Point.releaseLog(view: DeviceView = deviceView): String = logForTouchEventAction("ACTION_UP", view)

    private fun Point.dragToLog(view: DeviceView = deviceView): String = logForTouchEventAction("ACTION_MOVE", view)

    private fun Point.logForTouchEventAction(action: String, view: DeviceView = deviceView): String =
      ".*: TOUCH EVENT: $action ${coordinatesOn(view)} p=1\\.0 t=$TOOL_TYPE_FINGER $TOUCH_METADATA"

    private fun Point.scrollLog(v: Float = 0.0f, h: Float = 0.0f): String =
      ".*: MOTION EVENT: ACTION_SCROLL $coordinates v=$v h=$h $TOUCH_METADATA"

    private val Point.coordinates: String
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

    private fun waitForFirstFrame() {
      agentRule.waitForFirstFrame()
    }

    private fun waitFrames(numFrames: Int) {
      agentRule.waitFrames(numFrames)
    }

    private fun hasColorQuadrants(
      image: BufferedImage,
      rect: Rectangle,
      topLeft: Color = Color.RED,
      topRight: Color = Color.GREEN,
      bottomLeft: Color = Color.BLUE,
      bottomRight: Color = Color.YELLOW,
    ): Boolean {
      val leftX = rect.x + rect.width / 4
      val rightX = rect.x + rect.width * 3 / 4
      val topY = rect.y + rect.height / 4
      val bottomY = rect.y + rect.height * 3 / 4
      return Color(image.getRGB(leftX, topY)).isCloseTo(topLeft) &&
        Color(image.getRGB(rightX, topY)).isCloseTo(topRight) &&
        Color(image.getRGB(leftX, bottomY)).isCloseTo(bottomLeft) &&
        Color(image.getRGB(rightX, bottomY)).isCloseTo(bottomRight)
    }

    private fun Color.isCloseTo(expected: Color, tolerance: Int = 50): Boolean =
      (red - expected.red).absoluteValue <= tolerance &&
        (green - expected.green).absoluteValue <= tolerance &&
        (blue - expected.blue).absoluteValue <= tolerance
  }
}
