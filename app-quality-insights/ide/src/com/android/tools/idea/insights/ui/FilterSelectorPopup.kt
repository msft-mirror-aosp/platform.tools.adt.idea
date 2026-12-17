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
package com.android.tools.idea.insights.ui

import com.android.tools.idea.insights.InsightsProvider.Source
import java.awt.FlowLayout
import javax.swing.JComponent
import javax.swing.JPanel
import kotlinx.coroutines.CoroutineScope

class FilterSelectorPopup(
  filters: List<ConnectionFilter>,
  selectedFilter: ConnectionFilter?,
  private val scope: CoroutineScope,
  onSelect: (ConnectionFilter) -> Unit,
) :
  ConnectionSelectorPopup<ConnectionFilter>(
    items = filters,
    isSuggested = { it.preferences.values.any { pref -> pref == ConnectionPreference.PREFERRED } },
    itemDisplayName = { it.title },
    itemAppId = { it.appId },
    noAppsBannerText = "No apps available.",
    onSelect = onSelect,
    isSelected = { it == selectedFilter },
    createTrailingComponent = createSourceIconsComponent(),
  )

private fun createSourceIconsComponent(): () -> Pair<JComponent, (ConnectionFilter) -> Unit> {
  val iconMap =
    AppInsightsTabProvider.getApplicableExtensions().associate { tabProvider ->
      tabProvider.insightsProvider.source to tabProvider.icon
    }
  return {
    val rendererIconComponent = JPanel(FlowLayout(FlowLayout.RIGHT)).apply { isOpaque = false }
    val iconComponentsMap =
      (Source.entries - Source.UNKNOWN).associateWith { source ->
        ResizedSimpleColoredComponent().also {
          it.icon = iconMap[source]
          it.isOpaque = false
          rendererIconComponent.add(it)
        }
      }
    rendererIconComponent to
      { value ->
        iconComponentsMap.forEach { (source, component) -> component.isVisible = value.preferences.containsKey(source) }
      }
  }
}
