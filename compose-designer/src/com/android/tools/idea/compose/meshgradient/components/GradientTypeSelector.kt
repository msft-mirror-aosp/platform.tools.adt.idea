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
package com.android.tools.idea.compose.meshgradient.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.android.tools.idea.compose.meshgradient.GradientType
import com.android.tools.idea.compose.preview.message
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Text

/** Centered segmented control for switching between [availableTypes] of gradients. */
@Composable
internal fun GradientTypeSelector(
  availableTypes: List<GradientType>,
  selectedType: GradientType,
  onTypeSelected: (GradientType) -> Unit,
  modifier: Modifier = Modifier,
) {
  val currentOnTypeSelected by rememberUpdatedState(onTypeSelected)
  val focusManager = LocalFocusManager.current
  var isSelectorFocused by remember { mutableStateOf(false) }
  val selectorDescription = message("gradient.editor.type.selector.description")
  val buttons =
    remember(availableTypes, selectedType, focusManager) {
      availableTypes.map { type ->
        SegmentedControlButtonData(
          selected = type == selectedType,
          content = { _ -> Text(type.shortName) },
          onSelect = {
            // Segment buttons do not take focus. Clear focus so that a field with a pending edit commits.
            // Keep focus for arrow-key selection so that keyboard navigation continues.
            if (!isSelectorFocused) {
              focusManager.clearFocus()
            }
            currentOnTypeSelected(type)
          },
        )
      }
    }
  Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    SegmentedControl(
      buttons = buttons,
      modifier =
        Modifier.onFocusChanged { isSelectorFocused = it.hasFocus }
          .semantics(mergeDescendants = true) { contentDescription = selectorDescription },
    )
  }
}
