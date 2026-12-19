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
import com.android.testutils.TestUtils.getBinPath
import com.android.testutils.waitForCondition
import com.android.tools.adtui.swing.FakeMouse
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.streaming.DeviceMirroringSettings
import com.android.tools.idea.streaming.actions.HardwareInputStateStorage
import com.android.tools.idea.streaming.core.AbstractDisplayView
import com.android.tools.idea.streaming.core.DisplayDescriptor
import com.android.tools.idea.streaming.core.DisplayType
import com.android.tools.idea.streaming.device.AndroidKeyEventActionType.ACTION_DOWN_AND_UP
import com.android.tools.idea.testing.flags.overrideForTest
import com.android.tools.tests.IdeaTestSuiteBase
import com.android.utils.executeWithRetries
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.replaceService
import com.intellij.ui.components.JBScrollPane
import java.awt.Color
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.SourceDataLine
import kotlin.math.absoluteValue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.junit.runners.Suite
import org.junit.runners.Suite.SuiteClasses

@RunWith(Suite::class)
@SuiteClasses(ScreenSharingAgentTest::class, ScreenSharingAgentInputTest::class)
@RunsInEdt
class ScreenSharingAgentTestSuite : IdeaTestSuiteBase() {
  companion object {
    @get:ClassRule
    @get:JvmStatic
    val agentRule: ScreenSharingAgentRule
      get() = ScreenSharingAgentRule.shared
  }
}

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
      assertThat(latestFrameSize.width.toDouble() / latestFrameSize.height).isWithin(0.02).of(expectedAspectRatio)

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
      // OPEN transition is still pending can wedge BLASTSyncEngine on that display. On API 33, OverlayDisplayAdapter sets
      // shouldShowSystemDecorations=false and does not spawn a home activity.
      if (agentRule.androidVersion.featureLevel >= 34) {
        waitForDisplayHomeDrawn(overlayDisplay.displayId)
      }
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
        waitForLogs(expectedBackLogs(), INPUT_TIMEOUT)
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
      // On API < 37 (before KeyguardServiceDelegate assigned mKeyguardService before calling addStateMonitorCallback), an early
      // onShowingStateChanged(false) callback during boot can race with that assignment, leaving WindowManagerService's cached
      // mDispatchedKeyguardLockedState stuck at true while isKeyguardLocked() is false. That suppresses the first false -> true
      // notification after boot; waking and dismissing once dispatches false and resyncs the cache.
      val maxLockAttempts = if (agentRule.androidVersion.featureLevel < 37) 2 else 1
      for (attempt in 1..maxLockAttempts) {
        adb.runCommand("shell", "input", "keyevent", "KEYCODE_SLEEP", emulator = emulator) {
          waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
        }
        waitForWakefulness("Asleep|Dozing")
        val lockTimeout = if (attempt < maxLockAttempts) SHORT_DEVICE_OPERATION_TIMEOUT else LONG_DEVICE_OPERATION_TIMEOUT
        try {
          waitForCondition(lockTimeout) { deviceController.isLockScreenActive && observedStates.lastOrNull() == true }
          break
        } catch (e: TimeoutException) {
          if (attempt == maxLockAttempts) throw e
          adb.runCommand("shell", "input", "keyevent", "KEYCODE_WAKEUP", emulator = emulator) {
            waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
          }
          waitForWakefulness("Awake")
          executeWithRetries<InterruptedException>(LONG_DEVICE_OPERATION_TIMEOUT) {
            adb.runCommand("shell", "wm", "dismiss-keyguard", emulator = emulator) {
              waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
            }
            waitForKeyguardHidden(5.seconds)
          }
          waitForCondition(SHORT_DEVICE_OPERATION_TIMEOUT) { !deviceController.isLockScreenActive }
        }
      }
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

  private fun waitForKeyguardHidden(timeout: Duration) {
    adb.runCommand(
      "shell",
      $$"until out=$(dumpsys window policy); echo \"$out\" | grep -qE '^[[:space:]]+showing=false$' && " +
        $$"echo \"$out\" | grep -qE '^[[:space:]]+mIsShowing=false$'; do sleep 0.1; done && echo READY",
      emulator = emulator,
    ) {
      waitForLog("READY", timeout)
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

  @Test
  fun videoCodecs() {
    var defaultSessionRestored = false
    try {
      // Only codecs with both a software encoder on the emulator and a bundled FFmpeg decoder (OsVideoDecoder is absent on Linux RBE; the
      // software AV1 encoder was added in API 34).
      val codecs = buildList {
        add("vp8")
        add("vp9")
        if (agentRule.androidVersion.featureLevel >= 34) add("av01")
      }
      for (codec in codecs) {
        agentRule.restartAgent { StudioFlags.DEVICE_MIRRORING_VIDEO_CODEC.overrideForTest(codec, it) }
        val process = checkNotNull(agentRule.getAgentProcess()) { "Screen sharing agent is not running for codec $codec" }
        assertThat(process.second).contains("--codec=$codec")
        waitForFirstFrame()
        assertThat(deviceView.projectionRectangle).isNotNull()
      }
      agentRule.restartAgent()
      defaultSessionRestored = true
    } finally {
      if (!defaultSessionRestored) {
        runCatching { agentRule.restartAgent() }
      }
    }
  }

  @Test
  fun unsupportedVideoCodec() {
    var defaultSessionRestored = false
    try {
      agentRule.stopAgent()
      val exitCode = agentRule.startAgentAndAwaitExit { StudioFlags.DEVICE_MIRRORING_VIDEO_CODEC.overrideForTest("nonexistent", it) }
      assertThat(exitCode).isEqualTo(AGENT_VIDEO_ENCODER_NOT_FOUND)
      agentRule.startAgent()
      defaultSessionRestored = true
    } finally {
      if (!defaultSessionRestored) {
        runCatching { agentRule.restartAgent() }
      }
    }
  }

  @Test
  fun audioStreaming() {
    waitForFirstFrame()
    val settings = DeviceMirroringSettings.getInstance()
    val originalRedirectAudio = settings.redirectAudio
    val deviceController = checkNotNull(deviceView.deviceController)
    val recorder = RecordingAudioSink()
    val serviceDisposable = Disposer.newDisposable("audioStreaming")
    var savedMusicVolume: Int? = null
    var defaultRestored = false
    try {
      ApplicationManager.getApplication()
        .replaceService(
          AudioSystemService::class.java,
          object : AudioSystemService() {
            override fun getSourceDataLine(audioFormat: AudioFormat): SourceDataLine = recorder.createSourceDataLine()
          },
          serviceDisposable,
        )
      settings.redirectAudio = true
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      runBlocking { deviceController.getDisplayConfigurations() }

      // Wait until the audio stream opens and delivers its first PCM frame so STREAM_MUSIC targets the active remote-submix route
      // (on API 33 RemoteSubmixReader receives volume-scaled output whose default emulator index can be very low).
      waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { recorder.format != null }
      val (currentVolume, maxVolume) = getMusicVolumeRange()
      savedMusicVolume = currentVolume
      setMusicVolume(maxVolume)

      val toneHz = 480
      runToneGenerator(toneHz) {
        try {
          waitForCondition(LONG_DEVICE_OPERATION_TIMEOUT) { recorder.matchesTone(toneHz, toleranceHz = 25, minPeak = 1000) }
        } catch (e: TimeoutException) {
          throw AssertionError("Expected ${toneHz} Hz audio tone was not received (${recorder.summary()})", e)
        }
        val format = checkNotNull(recorder.format)
        assertThat(format.sampleRate).isEqualTo(48_000f)
        assertThat(format.channels).isEqualTo(2)
        assertThat(format.sampleSizeInBits).isEqualTo(16)
        assertThat(format.encoding).isEqualTo(AudioFormat.Encoding.PCM_SIGNED)

        // Disabling audio redirection sends StopAudioStreamMessage and stops writing decoded PCM frames even while the tone keeps playing.
        savedMusicVolume?.let {
          setMusicVolume(it)
          savedMusicVolume = null
        }
        settings.redirectAudio = false
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        runBlocking { deviceController.getDisplayConfigurations() }
        val quietSince = TimeSource.Monotonic.markNow()
        waitForCondition(SHORT_DEVICE_OPERATION_TIMEOUT) {
          quietSince.elapsedNow() >= 500.milliseconds && recorder.elapsedSinceLastWrite() >= 500.milliseconds
        }
        assertThat(deviceView.isConnected).isTrue()
      }
      settings.redirectAudio = originalRedirectAudio
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      defaultRestored = true
    } finally {
      savedMusicVolume?.let { runCatching { setMusicVolume(it) } }
      if (!defaultRestored) {
        settings.redirectAudio = false
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        runCatching { runBlocking { deviceController.getDisplayConfigurations() } }
        settings.redirectAudio = originalRedirectAudio
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      }
      Disposer.dispose(serviceDisposable)
    }
  }

  private fun runToneGenerator(frequencyHz: Int, block: () -> Unit) {
    val pkg = "com.android.tools.tonegenerator"
    val apk = getBinPath("tools/adt/idea/streaming/integration/tone-generator/tone-generator.apk")
    if (Files.notExists(apk)) {
      fail("$apk does not exist.")
    }
    executeWithRetries<InterruptedException>(3) {
      adb.runCommand("install", "-r", apk.toString(), emulator = emulator) { waitForLog("Success", LONG_DEVICE_OPERATION_TIMEOUT) }
    }
    var primaryFailure: Throwable? = null
    try {
      adb.runCommand(
        "shell",
        "am start -n $pkg/.ToneGeneratorActivity --ei frequency_hz $frequencyHz",
        emulator = emulator,
      ) {
        waitForLog("Starting: Intent .*", LONG_DEVICE_OPERATION_TIMEOUT)
      }
      block()
    } catch (t: Throwable) {
      primaryFailure = t
      throw t
    } finally {
      val stopFailure = runCatching {
        adb.runCommand("shell", "am force-stop $pkg", emulator = emulator) { waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT) }
      }
        .exceptionOrNull()
      if (stopFailure != null) {
        if (primaryFailure == null) throw stopFailure
        primaryFailure.addSuppressed(stopFailure)
      }
    }
  }

  private fun getMusicVolumeRange(): Pair<Int, Int> {
    lateinit var range: Pair<Int, Int>
    adb.runCommand("shell", "cmd", "media_session", "volume", "--stream", "3", "--get", emulator = emulator) {
      val matcher = waitForLog(".*volume is (\\d+) in range \\[\\d+\\.\\.(\\d+)]", SHORT_DEVICE_OPERATION_TIMEOUT)
      range = matcher.group(1).toInt() to matcher.group(2).toInt()
    }
    return range
  }

  private fun setMusicVolume(volume: Int) {
    adb.runCommand("shell", "cmd", "media_session", "volume", "--stream", "3", "--set", volume.toString(), emulator = emulator) {
      waitForProcess(SHORT_DEVICE_OPERATION_TIMEOUT)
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
  fun keyEvents_unicodeCharacters() {
    assumeTrue("Requires Gboard with WebDebugBridge silent Unicode composition (API 37+)", agentRule.androidVersion.featureLevel >= 37)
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
            "pid=$(pidof com.google.android.inputmethod.latin)" +
              $$" && if logcat -d -s HardKeyTracker:I | grep -q \" $pid .*lastModifier=4099, keyCodes=\\[49\\]\"; then" +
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

        // Case 2: An invalid mid-gesture injection causes the agent to call InjectCancelMotionEvent so subsequent gestures are not rejected
        // by Android's InputDispatcher. Strict rejection of duplicate ACTION_DOWN was introduced after API 33; on API 33 InputDispatcher
        // accepts the duplicate and synthesizes ACTION_CANCEL itself without triggering InjectCancelMotionEvent.
        if (agentRule.androidVersion.featureLevel >= 34) {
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
        }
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

  private fun enableClipboardSyncAndWait(probeText: String) {
    runEventLogger(logClipboard = true) {
      DeviceMirroringSettings.getInstance().synchronizeClipboard = true
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      CopyPasteManager.getInstance().setContents(StringSelection(probeText))
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      waitForLog(".*: CLIPBOARD: ${Pattern.quote(probeText)}", LONG_DEVICE_OPERATION_TIMEOUT)
    }
  }

  companion object {
    @get:ClassRule
    @get:JvmStatic
    val agentRule: ScreenSharingAgentRule
      get() = ScreenSharingAgentRule.shared

    @BeforeClass
    @JvmStatic
    fun setUpClass() {
      agentRule.setUInputEnabled(false)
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

private const val MAX_RECORDED_AUDIO_BYTES = 192_000 // 1 s of 48 kHz 16-bit stereo PCM.

private class RecordingAudioSink {
  private val chunks = ArrayDeque<ByteArray>()
  private var bufferedBytes = 0
  private var totalBytes = 0L
  private var open = false
  private var lastWriteMark: TimeMark? = null
  private var maxPeak = 0
  private var lastEstimatedHz = "[]"

  @get:Synchronized
  var format: AudioFormat? = null
    private set

  fun createSourceDataLine(): SourceDataLine =
    Proxy.newProxyInstance(SourceDataLine::class.java.classLoader, arrayOf(SourceDataLine::class.java)) { proxy, method, args ->
      when (method.name) {
        "open" -> {
          open(args?.firstOrNull() as? AudioFormat)
          null
        }
        "write" -> append(args[0] as ByteArray, args[1] as Int, args[2] as Int)
        "close" -> {
          close()
          null
        }
        "isOpen" -> isOpen()
        "getFormat" -> format
        "start",
        "stop",
        "flush",
        "drain" -> null
        "toString" -> "RecordingSourceDataLine"
        "hashCode" -> System.identityHashCode(proxy)
        "equals" -> proxy === args[0]
        else -> throw UnsupportedOperationException("Unexpected SourceDataLine call: ${method.name}")
      }
    } as SourceDataLine

  @Synchronized fun elapsedSinceLastWrite(): Duration = lastWriteMark?.elapsedNow() ?: Duration.INFINITE

  @Synchronized fun summary(): String = "totalBytes=$totalBytes, format=$format, maxPeak=$maxPeak, lastHz=$lastEstimatedHz"

  @Synchronized
  fun matchesTone(expectedHz: Int, toleranceHz: Int, minPeak: Int): Boolean {
    val currentFormat = format ?: return false
    val bytesPerSample = currentFormat.sampleSizeInBits / 8
    val frameSize = currentFormat.channels * bytesPerSample
    val windowFrames = (currentFormat.sampleRate / 5).toInt() // 200 ms window.
    val windowBytes = windowFrames * frameSize
    if (bytesPerSample != 2 || frameSize <= 0 || bufferedBytes < windowBytes) {
      return false
    }
    val tail = ByteArray(windowBytes)
    var remaining = windowBytes
    for (chunk in chunks.asReversed()) {
      val copyLen = minOf(remaining, chunk.size)
      remaining -= copyLen
      System.arraycopy(chunk, chunk.size - copyLen, tail, remaining, copyLen)
      if (remaining == 0) break
    }
    val shorts = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val channels = currentFormat.channels
    val estimated = DoubleArray(channels)
    var allMatch = true
    for (ch in 0 until channels) {
      var peak = 0
      for (frame in 0 until windowFrames) {
        val sample = shorts.get(frame * channels + ch).toInt().absoluteValue
        if (sample > peak) peak = sample
      }
      if (peak > maxPeak) maxPeak = peak
      if (peak < 16) {
        estimated[ch] = 0.0
        allMatch = false
        continue
      }
      if (peak < minPeak) {
        allMatch = false
      }
      val threshold = peak / 4
      var crossings = 0
      var state = 0
      for (frame in 0 until windowFrames) {
        val sample = shorts.get(frame * channels + ch).toInt()
        when {
          sample <= -threshold -> state = -1
          sample >= threshold -> {
            if (state == -1) crossings++
            state = 1
          }
        }
      }
      val hz = crossings * currentFormat.sampleRate.toDouble() / windowFrames
      estimated[ch] = hz
      if ((hz - expectedHz).absoluteValue > toleranceHz) {
        allMatch = false
      }
    }
    lastEstimatedHz = estimated.joinToString(prefix = "[", postfix = "]") { "%.1f".format(it) }
    return allMatch
  }

  @Synchronized
  private fun open(audioFormat: AudioFormat?) {
    if (audioFormat != null) {
      format = audioFormat
    }
    chunks.clear()
    bufferedBytes = 0
    open = true
  }

  @Synchronized
  private fun close() {
    open = false
  }

  @Synchronized private fun isOpen(): Boolean = open

  @Synchronized
  private fun append(bytes: ByteArray, offset: Int, length: Int): Int {
    if (length > 0) {
      chunks.addLast(bytes.copyOfRange(offset, offset + length))
      bufferedBytes += length
      totalBytes += length
      lastWriteMark = TimeSource.Monotonic.markNow()
      while (bufferedBytes - chunks.first().size >= MAX_RECORDED_AUDIO_BYTES) {
        bufferedBytes -= chunks.removeFirst().size
      }
    }
    return length
  }
}
