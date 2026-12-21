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
package com.android.tools.adtui.compose

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import java.util.concurrent.TimeUnit
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Tests that [ComposePanelRecomposers.track] notices a Recomposer that stops while its panel is in a window.
 *
 * A death is reported in a later EDT event than the one that stopped the Recomposer. So the tests run on the test thread, where they can
 * wait for that event, and do everything that touches a Swing component in [onEdt].
 */
class ComposePanelRecomposersWatchTest {
  /** Recomposers are watched in a scope of the IDE application. */
  @get:Rule val applicationRule = ApplicationRule()

  /** Stands in for an open window, which a headless test cannot have: components are displayable while they are in it. */
  private lateinit var window: JPanel

  /** The instance IDs of the panels that were reported as dead. */
  private val died = mutableListOf<String>()

  @Before fun openWindow() = onEdt { window = JPanel().apply { addNotify() } }

  @After
  fun closeWindow() = onEdt {
    window.removeAll()
    window.removeNotify()
  }

  @Test
  fun panelWhoseRecomposerIsShutDownHasDied() {
    val composePanel = onEdt { BreakableComposePanel().also { window.add(watchedPanel("test.ShutDown#1", it)) } }

    onEdt { composePanel.shutDownRecomposer() }

    assertThat(diedAfterPendingEvents()).containsExactly("test.ShutDown#1")
  }

  @Test
  fun panelWhoseRecomposerNoLongerRunsHasDied() {
    val composePanel = onEdt { BreakableComposePanel().also { window.add(watchedPanel("test.NotRunning#1", it)) } }

    onEdt { composePanel.endRecomposerLoop() }

    assertThat(diedAfterPendingEvents()).containsExactly("test.NotRunning#1")
  }

  @Test
  fun onlyThePanelWhoseRecomposerStoppedHasDied() {
    val composePanel = onEdt {
      window.add(watchedPanel("test.Works#1"))
      val composePanel = BreakableComposePanel().also { window.add(watchedPanel("test.Dies#2", it)) }
      window.add(watchedPanel("test.Works#3"))
      composePanel
    }

    onEdt { composePanel.shutDownRecomposer() }

    assertThat(diedAfterPendingEvents()).containsExactly("test.Dies#2")
  }

  @Test
  fun panelRemovedFromWindowHasNotDied() {
    val panel = onEdt { watchedPanel("test.Removed#1").also { window.add(it) } }

    onEdt { window.remove(panel) }

    assertThat(diedAfterPendingEvents()).isEmpty()
  }

  @Test
  fun panelMovedWithinWindowHasNotDied() {
    lateinit var composePanel: BreakableComposePanel
    lateinit var panel: JPanel
    lateinit var otherPlace: JPanel
    onEdt {
      composePanel = BreakableComposePanel()
      panel = watchedPanel("test.Moved#1", composePanel)
      otherPlace = JPanel()
      window.add(otherPlace)
      window.add(panel)
    }

    // The move stops the Recomposer and starts a new one, while the panel is in the window before and after.
    onEdt { otherPlace.add(panel) }

    assertThat(diedAfterPendingEvents()).isEmpty()

    onEdt { composePanel.shutDownRecomposer() }

    assertThat(diedAfterPendingEvents()).containsExactly("test.Moved#1")
  }

  @Test
  fun panelWithoutCallbackIsOnlyRegistered() {
    val composePanel = onEdt {
      val composePanel = BreakableComposePanel()
      val panel = JPanel().apply { add(composePanel) }
      ComposePanelRecomposers.track(panel, "test.NotWatched#1")
      window.add(panel)
      composePanel
    }

    onEdt { composePanel.shutDownRecomposer() }

    assertThat(diedAfterPendingEvents()).isEmpty()
    assertThat(ComposePanelRecomposers["test.NotWatched#1"]).isNotNull()
  }

  @Test
  fun panelIsNotCheckedBeforeTheDelayOfTheCheckIsOver() {
    // In that time, an error that leaves the panel only after its Recomposer stopped can still be noted as the cause.
    val composePanel = onEdt {
      BreakableComposePanel().also { window.add(watchedPanel("test.Delayed#1", it, checkDelayMillis = TimeUnit.HOURS.toMillis(1))) }
    }

    onEdt { composePanel.shutDownRecomposer() }

    assertThat(diedAfterPendingEvents()).isEmpty()
  }

  @Test
  fun scopeOfTheWatchesNeedsNothingFromTheApplication() {
    // A mock application, which many tests of Studio run with, can only create a service whose constructor has no parameters. This
    // test doesn't create a mock application: that replaces the extension points of the test application while it lives.
    val watchScope = ComposePanelWatchScope()

    watchScope.dispose()

    assertThat(watchScope.scope.isActive).isFalse()
  }

  /**
   * A panel like the one [StudioComposePanel] returns, a Swing component with a Compose panel inside, that reports its death to [died].
   * Call it on the EDT.
   *
   * @param checkDelayMillis by default, the panel is checked without a delay, so that the tests don't depend on time
   */
  private fun watchedPanel(instanceId: String, composePanel: JComponent = BreakableComposePanel(), checkDelayMillis: Long = 0): JPanel =
    JPanel().apply {
      add(composePanel)
      ComposePanelRecomposers.track(this, instanceId, checkDelayMillis) { died += instanceId }
    }

  /** [died], after the EDT events that are pending now. A death is reported in an EDT event of its own. */
  private fun diedAfterPendingEvents(): List<String> {
    onEdt {}
    return died.toList()
  }

  /**
   * Runs [block] in an EDT event, after the EDT events that are pending now, and returns its result. It uses the event queue of Swing
   * directly, like the code under test, so that the events run in the order in which they were added.
   */
  private fun <T> onEdt(block: () -> T): T {
    var result: Result<T>? = null
    SwingUtilities.invokeAndWait { result = runCatching(block) }
    return checkNotNull(result).getOrThrow()
  }
}

/**
 * Stands in for a Compose panel, which cannot be added to a window in a headless test. Like a Compose panel, it starts a Recomposer in
 * addNotify() and shuts it down in removeNotify(). It can also break in between.
 */
private class BreakableComposePanel : JComponent() {
  private var recomposer: Recomposer? = null
  private var recomposerLoop: Job? = null

  override fun addNotify() {
    super.addNotify()
    val context = Dispatchers.Unconfined + BroadcastFrameClock()
    val recomposer = Recomposer(context)
    // Undispatched, as in a Compose panel, so that the Recomposer is running when addNotify() returns.
    recomposerLoop = CoroutineScope(context).launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
    this.recomposer = recomposer
  }

  override fun removeNotify() {
    recomposer?.cancel()
    super.removeNotify()
  }

  /** What Compose does when an error leaves an effect or a coroutine of the panel. */
  fun shutDownRecomposer() {
    checkNotNull(recomposer) { "This panel was never added to a window" }.cancel()
  }

  /** What happens when a composable function throws: the Recomposer stops recomposing, but is not shut down. */
  fun endRecomposerLoop() {
    checkNotNull(recomposerLoop) { "This panel was never added to a window" }.cancel()
  }
}
