/*
 * Copyright (C) 2021 The Android Open Source Project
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
package com.android.tools.idea.uibuilder.editor

import com.android.testutils.delayUntilCondition
import com.android.tools.adtui.TreeWalker
import com.android.tools.idea.testing.disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.IconLoader
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.runInEdtAndGet
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JButton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.mock

class AnimationToolbarTest {
  @JvmField @Rule val projectRule = ProjectRule()

  @Test
  fun testControlFunctions() {
    val toolbar = runInEdtAndGet {
      AnimationToolbar.createUnlimitedAnimationToolbar(projectRule.disposable, EMPTY_ANIMATION_LISTENER, 10L, 0L)
    }
    val listener = mock<AnimationControllerListener>()
    toolbar.registerAnimationControllerListener(listener)

    // We use callback to test only.

    toolbar.play()
    Mockito.verify(listener).onPlayStatusChanged(PlayStatus.PLAY)

    toolbar.pause()
    Mockito.verify(listener).onPlayStatusChanged(PlayStatus.PAUSE)

    toolbar.play()
    Mockito.verify(listener, Mockito.times(2)).onPlayStatusChanged(PlayStatus.PLAY)

    toolbar.stop()
    Mockito.verify(listener).onPlayStatusChanged(PlayStatus.STOP)
  }

  @Test
  fun testAnimationComplete() {
    // Set animation length as 2 second.
    val toolbar = runInEdtAndGet {
      AnimationToolbar.createAnimationToolbar(projectRule.disposable, EMPTY_ANIMATION_LISTENER, 10L, 0L, 2 * 1000L)
    }
    toolbar.setLooping(false)
    val listener = mock<AnimationControllerListener>()
    toolbar.registerAnimationControllerListener(listener)

    toolbar.play()
    Mockito.verify(listener).onPlayStatusChanged(PlayStatus.PLAY)

    // Wait for animation complete. Wait for 5 seconds in case of race condition.
    Mockito.verify(listener, Mockito.after(5 * 1000L)).onPlayStatusChanged(PlayStatus.COMPLETE)
  }

  @Test
  fun testOneShotStopDuringTickDoesNotBecomeComplete() {
    val stopOnAdvanceListener =
      object : AnimationListener {
        override fun animateTo(controller: AnimationController, framePositionMs: Long) {
          if (framePositionMs > 0L && controller.getPlayStatus() == PlayStatus.PLAY) {
            controller.setMaxTimeMs(0L)
            controller.stop()
          }
        }
      }
    val toolbar = runInEdtAndGet {
      AnimationToolbar.createAnimationToolbar(projectRule.disposable, stopOnAdvanceListener, 10L, 0L, 500L).apply {
        setLooping(false)
      }
    }
    val listener = mock<AnimationControllerListener>()
    runInEdtAndGet {
      toolbar.registerAnimationControllerListener(listener)
      toolbar.play()
    }

    Mockito.verify(listener, Mockito.timeout(2000)).onPlayStatusChanged(PlayStatus.STOP)
    runInEdtAndGet {
      assertEquals(PlayStatus.STOP, toolbar.getPlayStatus())
      val playButton = TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" }
      assertTrue(playButton.isEnabled)
    }
    Mockito.verify(listener, Mockito.never()).onPlayStatusChanged(PlayStatus.COMPLETE)
  }

  @Test
  fun testLoopingAnimationContinuesPastMaxTimeBoundary() = runBlocking {
    val recordedFrames = CopyOnWriteArrayList<Long>()
    val recordingListener =
      object : AnimationListener {
        override fun animateTo(controller: AnimationController, framePositionMs: Long) {
          recordedFrames.add(framePositionMs)
        }
      }
    val toolbar =
      withContext(Dispatchers.EDT) {
        AnimationToolbar.createAnimationToolbar(projectRule.disposable, recordingListener, 16L, 0L, 200L).apply { setLooping(true) }
      }

    // Landing right on or past maxTimeMs (200ms) when looping is enabled must wrap modulo duration instead of stopping at COMPLETE
    withContext(Dispatchers.EDT) {
      toolbar.play()
      toolbar.setFrameMs(200L)
      assertEquals(0L, toolbar.getFrameMs())
      toolbar.setFrameMs(250L)
      assertEquals(50L, toolbar.getFrameMs())
      recordedFrames.clear()
      toolbar.setFrameMs(180L)
    }
    delayUntilCondition(delayPerIterationMs = 20, timeout = 5.seconds) {
      val snapshot = recordedFrames.toList()
      val seekIndex = snapshot.indexOf(180L)
      seekIndex >= 0 &&
        snapshot.drop(seekIndex + 1).any { it in 0L until 180L } &&
        withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.PLAY }
    }
    // Disposing while playing must reset playStatus to STOP and emit no further ticks
    withContext(Dispatchers.EDT) {
      Disposer.dispose(toolbar)
      recordedFrames.clear()
      assertEquals(PlayStatus.STOP, toolbar.getPlayStatus())
    }
    delay(100)
    assertTrue(recordedFrames.isEmpty())
  }

  @Test
  fun testPlayBeforeMaxTimeMsPopulatedPollsThenCompletes() = runBlocking {
    val recordedFrames = CopyOnWriteArrayList<Long>()
    val recordingListener =
      object : AnimationListener {
        override fun animateTo(controller: AnimationController, framePositionMs: Long) {
          recordedFrames.add(framePositionMs)
        }
      }
    val toolbar =
      withContext(Dispatchers.EDT) {
        AnimationToolbar.createAnimationToolbar(projectRule.disposable, recordingListener, 16L, 0L, 0L).apply { setLooping(false) }
      }

    withContext(Dispatchers.EDT) { toolbar.play() }

    // While maxTimeMs == 0L, playback must keep polling at 0L without terminating at COMPLETE
    delayUntilCondition(delayPerIterationMs = 20, timeout = 5.seconds) {
      recordedFrames.size >= 3 && withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.PLAY }
    }
    assertTrue(recordedFrames.all { it == 0L })

    // Once maxTimeMs is populated, playback must advance through the animation and complete
    withContext(Dispatchers.EDT) { toolbar.setMaxTimeMs(150L) }
    delayUntilCondition(delayPerIterationMs = 20, timeout = 5.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.COMPLETE }
    }
    assertTrue(recordedFrames.any { it > 0L })
  }

  @Test
  fun testDisabledIconSet() {
    val toolbar = runInEdtAndGet {
      // Needed so the actual icons are loaded and the disabled vs non-disabled verification can be done.
      IconLoader.activate()
      AnimationToolbar.createUnlimitedAnimationToolbar(projectRule.disposable, EMPTY_ANIMATION_LISTENER, 10L, 0L)
    }

    val buttons = TreeWalker(toolbar).descendants().filterIsInstance<JButton>()
    assertNotEquals(0, buttons.size)
    for (button in buttons) {
      assertNotNull("Disabled icon should be set for button ${button.name}", button.disabledIcon)
      assertNotEquals("Disabled icon should be different from regular icon for button ${button.name}", button.icon, button.disabledIcon)
    }
  }

  @Test
  fun testStopAndPauseAfterDisposeAreNoOps() {
    val calls = CopyOnWriteArrayList<Long>()
    val toolbar = runInEdtAndGet {
      AnimationToolbar.createAnimationToolbar(
        projectRule.disposable,
        object : AnimationListener {
          override fun animateTo(controller: AnimationController, framePositionMs: Long) {
            calls.add(framePositionMs)
          }
        },
        10L,
        0L,
        500L,
      )
    }
    calls.clear()
    Disposer.dispose(toolbar)
    toolbar.stop()
    toolbar.pause()
    toolbar.play()
    toolbar.setFrameMs(100L)
    assertTrue(calls.isEmpty())
  }
}

private val EMPTY_ANIMATION_LISTENER =
  object : AnimationListener {
    override fun animateTo(controller: AnimationController, framePositionMs: Long) = Unit
  }
