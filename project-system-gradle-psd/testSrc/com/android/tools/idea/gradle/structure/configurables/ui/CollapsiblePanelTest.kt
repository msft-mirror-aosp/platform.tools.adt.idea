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
package com.android.tools.idea.gradle.structure.configurables.ui

import com.google.common.truth.Truth.assertThat
import javax.swing.JLabel
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Unit tests for [CollapsiblePanel]. */
@RunWith(JUnit4::class)
class CollapsiblePanelTest {

  @Test
  fun initialStateHasTitleAndIsExpanded() {
    val panel = CollapsiblePanel("Details")

    assertThat(panel.titleComponent.getCharSequence(false).toString()).isEqualTo("Details")
    assertThat(panel.isExpanded).isTrue()
  }

  @Test
  fun setExpandedTogglesStateAndFiresPropertyChange() {
    val panel = CollapsiblePanel("Details")
    val changes = mutableListOf<Pair<Any?, Any?>>()
    panel.addPropertyChangeListener("expanded") { event -> changes.add(event.oldValue to event.newValue) }

    val expandedComponentCount = panel.componentCount
    panel.isExpanded = false
    assertThat(panel.isExpanded).isFalse()
    assertThat(panel.componentCount).isEqualTo(expandedComponentCount - 1)

    panel.isExpanded = true
    assertThat(panel.isExpanded).isTrue()
    assertThat(panel.componentCount).isEqualTo(expandedComponentCount)
    assertThat(changes).containsExactly(true to false, false to true).inOrder()
  }

  @Test
  fun setContentsReplacesExistingContents() {
    val panel = CollapsiblePanel("Details")
    val first = JLabel("First")
    val second = JLabel("Second")

    panel.setContents(first)
    val contentsPanel = first.parent
    assertThat(contentsPanel.parent).isSameAs(panel)

    panel.setContents(second)
    assertThat(first.parent).isNull()
    assertThat(second.parent).isSameAs(contentsPanel)
  }

  @Test
  fun toolTipTextRoundTrips() {
    val panel = CollapsiblePanel("Details")

    panel.toolTipText = "Toggle details"

    assertThat(panel.toolTipText).isEqualTo("Toggle details")
  }
}
