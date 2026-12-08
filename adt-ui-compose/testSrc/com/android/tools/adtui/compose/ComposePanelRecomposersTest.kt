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
import androidx.compose.runtime.RecomposerInfo
import com.google.common.truth.Truth.assertThat
import javax.swing.JComponent
import javax.swing.JPanel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Test

class ComposePanelRecomposersTest {
  /** Stands in for an open window, which a headless test cannot have: components are displayable while they are in it. */
  private val window = JPanel().apply { addNotify() }

  @After
  fun closeWindow() {
    window.removeAll()
    window.removeNotify()
  }

  @Test
  fun panelAddedToWindowGetsItsRecomposer() {
    val composePanel = FakeComposePanel()
    val panel = trackedPanel("test.Added#1", composePanel)
    assertThat(ComposePanelRecomposers["test.Added#1"]).isNull()

    window.add(panel)

    assertThat(ComposePanelRecomposers["test.Added#1"]).isSameAs(composePanel.recomposer)
  }

  @Test
  fun panelsAddedTogetherGetTheirOwnRecomposers() {
    val firstComposePanel = FakeComposePanel()
    val secondComposePanel = FakeComposePanel()
    val panels =
      JPanel().apply {
        add(trackedPanel("test.First#1", firstComposePanel))
        add(trackedPanel("test.Second#2", secondComposePanel))
      }

    window.add(panels)

    assertThat(ComposePanelRecomposers["test.First#1"]).isSameAs(firstComposePanel.recomposer)
    assertThat(ComposePanelRecomposers["test.Second#2"]).isSameAs(secondComposePanel.recomposer)
  }

  @Test
  fun panelRemovedFromWindowHasNoRecomposer() {
    val panel = trackedPanel("test.Removed#1")
    window.add(panel)

    window.remove(panel)

    assertThat(ComposePanelRecomposers["test.Removed#1"]).isNull()
  }

  @Test
  fun panelAddedAgainGetsItsNewRecomposer() {
    val composePanel = FakeComposePanel()
    val panel = trackedPanel("test.AddedAgain#1", composePanel)
    window.add(panel)
    val firstRecomposer = composePanel.recomposer
    window.remove(panel)

    window.add(panel)

    assertThat(composePanel.recomposer).isNotSameAs(firstRecomposer)
    assertThat(ComposePanelRecomposers["test.AddedAgain#1"]).isSameAs(composePanel.recomposer)
  }

  @Test
  fun panelThatStartsNoRecomposerGetsNone() {
    // The Recomposer of another panel is already running.
    window.add(trackedPanel("test.Other#1"))
    val panelWithoutCompose = JPanel().also { ComposePanelRecomposers.track(it, "test.NoCompose#2") }

    window.add(panelWithoutCompose)

    assertThat(ComposePanelRecomposers["test.NoCompose#2"]).isNull()
  }

  @Test
  fun panelThatStartsSeveralRecomposersGetsNone() {
    val panel = trackedPanel("test.Several#1").apply { add(FakeComposePanel()) }

    window.add(panel)

    assertThat(ComposePanelRecomposers["test.Several#1"]).isNull()
  }
}

/** A panel like the one [StudioComposePanel] returns, a Swing component with a Compose panel inside, tracked under [instanceId]. */
private fun trackedPanel(instanceId: String, composePanel: JComponent = FakeComposePanel()): JPanel =
  JPanel().apply {
    add(composePanel)
    ComposePanelRecomposers.track(this, instanceId)
  }

/**
 * Stands in for a Compose panel, which cannot be added to a window in a headless test. It does the one thing that matters here: like a
 * Compose panel, it starts a Recomposer in addNotify() and cancels it in removeNotify().
 */
private class FakeComposePanel : JComponent() {
  private var started: Recomposer? = null

  /** The Recomposer that this panel started when it was last added to a window. */
  val recomposer: RecomposerInfo
    get() = checkNotNull(started) { "This panel was never added to a window" }.asRecomposerInfo()

  override fun addNotify() {
    super.addNotify()
    val context = Dispatchers.Unconfined + BroadcastFrameClock()
    val recomposer = Recomposer(context)
    // Undispatched, as in a Compose panel, so that the Recomposer is running when addNotify() returns.
    CoroutineScope(context).launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
    started = recomposer
  }

  override fun removeNotify() {
    started?.cancel()
    super.removeNotify()
  }
}
