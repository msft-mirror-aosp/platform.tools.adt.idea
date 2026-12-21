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

import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.RecomposerInfo
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.serviceOrNull
import java.awt.event.HierarchyEvent
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JComponent
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The [Recomposer]s of the panels that [StudioComposePanel] created, by the instance ID of the panel.
 *
 * A Recomposer runs the composition of one panel while that panel is in a window. If it stops before the panel leaves the window, the panel
 * no longer updates.
 */
internal object ComposePanelRecomposers {
  private val recomposers = ConcurrentHashMap<String, RecomposerInfo>()

  /**
   * How long after its Recomposer stopped a panel is checked. In every case that is known, an error that stops a Recomposer leaves the
   * panel before the stop, or in the same EDT event. The wait is for an error that leaves the panel later: it can then still be found as
   * the cause.
   */
  const val CHECK_DELAY_MILLIS = 100L

  /** The Recomposer of the panel with [instanceId], or null if that panel is not in a window. */
  operator fun get(instanceId: String): RecomposerInfo? = recomposers[instanceId]

  /**
   * Registers the Recomposer of [panel] under [instanceId] each time the panel is added to a window, until it is removed from it.
   *
   * Compose has no API that returns the Recomposer of a panel. But a Compose panel starts its Recomposer when it is added to a window, so
   * the Recomposer of [panel] is the one that starts running during the panel's addNotify(). Nothing is registered if addNotify() fails, or
   * if it starts no Recomposer or several.
   *
   * @param panel a component that contains a Compose panel, like the one [StudioComposePanel] returns
   * @param checkDelayMillis how long after the Recomposer stopped the panel is checked
   * @param onDied called on the EDT if the registered Recomposer stops while [panel] is still in the window, which leaves the panel on
   *   screen but no longer updating. The Recomposer is watched in a scope of the application, so it is not watched if there is no
   *   application
   */
  fun track(panel: JComponent, instanceId: String, checkDelayMillis: Long = CHECK_DELAY_MILLIS, onDied: (() -> Unit)? = null) {
    var runningBefore: Set<RecomposerInfo>? = null
    var watch: Job? = null
    panel.addHierarchyListener { event ->
      if (event.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() == 0L) return@addHierarchyListener
      if (panel.isDisplayable) {
        // The panel's addNotify() sends this event before it calls addNotify() of the Compose panel inside it.
        runningBefore = Recomposer.runningRecomposers.value
      } else {
        runningBefore = null
        recomposers.remove(instanceId)
        watch?.cancel()
        watch = null
      }
    }
    // The panel's addNotify() changes this property after it called addNotify() of the Compose panel inside it.
    panel.addPropertyChangeListener("ancestor") {
      val before = runningBefore ?: return@addPropertyChangeListener
      runningBefore = null
      val recomposer = (Recomposer.runningRecomposers.value - before).singleOrNull() ?: return@addPropertyChangeListener
      recomposers[instanceId] = recomposer
      if (onDied != null) {
        // addNotify() can run again while the panel is in the window. Then only the Recomposer that it started last is watched.
        watch?.cancel()
        watch =
          serviceOrNull<ComposePanelWatchScope>()?.scope?.launch(Dispatchers.Unconfined) {
            // While a Recomposer works, its state changes with every recomposition. Unconfined, the watch looks at each state where it
            // changes, and adds no events to the EDT.
            // The states of a Recomposer never end. If they did, there would be nothing left to watch.
            recomposer.state.firstOrNull { it != Recomposer.State.Idle && it != Recomposer.State.PendingWork } ?: return@launch
            // An error that stops a Recomposer could leave the panel after the stop. The wait gives it time to be noted as the cause.
            delay(checkDelayMillis)
            // Removing a panel from its window stops its Recomposer too. This runs in a later EDT event than the one that stopped the
            // Recomposer, so a panel that is being removed is no longer registered by now.
            withContext(LaterOnEdt) { if (recomposers[instanceId] === recomposer && panel.isDisplayable) onDied() }
          }
      }
    }
  }
}

/**
 * Owns the scope in which [ComposePanelRecomposers] watches Recomposers, and ends it with the application, so that no watch is left running
 * after it.
 *
 * It makes its own scope instead of getting one from the application, because a mock application, which many tests run with, can't create a
 * service that needs one.
 */
@Service(Service.Level.APP)
internal class ComposePanelWatchScope : Disposable {
  /** With a supervisor job, a watch that fails does not end the other watches. */
  val scope = CoroutineScope(SupervisorJob())

  override fun dispose() = scope.cancel()
}

/** Runs every block in an EDT event of its own, whatever dialogs are open. */
private object LaterOnEdt : CoroutineDispatcher() {
  override fun dispatch(context: CoroutineContext, block: Runnable) = SwingUtilities.invokeLater(block)
}
