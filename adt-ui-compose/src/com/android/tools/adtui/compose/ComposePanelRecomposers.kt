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
import java.awt.event.HierarchyEvent
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JComponent

/**
 * The [Recomposer]s of the panels that [StudioComposePanel] created, by the instance ID of the panel.
 *
 * A Recomposer runs the composition of one panel while that panel is in a window. If it stops before the panel leaves the window, the panel
 * no longer updates.
 */
internal object ComposePanelRecomposers {
  private val recomposers = ConcurrentHashMap<String, RecomposerInfo>()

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
   */
  fun track(panel: JComponent, instanceId: String) {
    var runningBefore: Set<RecomposerInfo>? = null
    panel.addHierarchyListener { event ->
      if (event.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() == 0L) return@addHierarchyListener
      if (panel.isDisplayable) {
        // The panel's addNotify() sends this event before it calls addNotify() of the Compose panel inside it.
        runningBefore = Recomposer.runningRecomposers.value
      } else {
        runningBefore = null
        recomposers.remove(instanceId)
      }
    }
    // The panel's addNotify() changes this property after it called addNotify() of the Compose panel inside it.
    panel.addPropertyChangeListener("ancestor") {
      val before = runningBefore ?: return@addPropertyChangeListener
      runningBefore = null
      (Recomposer.runningRecomposers.value - before).singleOrNull()?.let { recomposers[instanceId] = it }
    }
  }
}
