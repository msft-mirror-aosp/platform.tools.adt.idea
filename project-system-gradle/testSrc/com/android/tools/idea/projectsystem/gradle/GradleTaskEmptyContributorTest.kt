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
package com.android.tools.idea.projectsystem.gradle

import com.android.tools.idea.gradle.project.GradleExperimentalSettings
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.HelpTooltip
import com.intellij.openapi.externalSystem.view.ExternalProjectsViewImpl
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.testFramework.RunsInEdt
import com.intellij.ui.ContextHelpLabel
import com.intellij.util.containers.MultiMap
import javax.swing.JPanel
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@RunsInEdt
class GradleTaskEmptyContributorTest {

  @get:Rule val projectRule = AndroidProjectRule.inMemory().onEdt()

  private var originalSkipGradleTasksList: Boolean = false

  @Before
  fun setUp() {
    originalSkipGradleTasksList = GradleExperimentalSettings.getInstance().SKIP_GRADLE_TASKS_LIST
  }

  @After
  fun tearDown() {
    GradleExperimentalSettings.getInstance().SKIP_GRADLE_TASKS_LIST = originalSkipGradleTasksList
  }

  @Test
  fun testTooltipIsAlignedBelowLabel() {
    val contributor = GradleTaskEmptyContributor()
    val showSettingsAction = Runnable {}
    val tooltip = contributor.createNoTasksTooltip(showSettingsAction)

    val expectedBottomTooltip =
      HelpTooltip()
        .setDescription(
          HtmlChunk.text(
            "Only test tasks are configured during Gradle Sync. Configuring all tasks can impact Gradle Sync performance on large projects."
          )
        )
        .setLink("Show experimental settings...", showSettingsAction)
        .setNeverHideOnTimeout(true)
        .setLocation(HelpTooltip.Alignment.BOTTOM)
    val aboveHelpButtonTooltip =
      HelpTooltip()
        .setDescription(
          HtmlChunk.text(
            "Only test tasks are configured during Gradle Sync. Configuring all tasks can impact Gradle Sync performance on large projects."
          )
        )
        .setLink("Show experimental settings...", showSettingsAction)
        .setNeverHideOnTimeout(true)
        .setLocation(HelpTooltip.Alignment.HELP_BUTTON)

    assertThat(tooltip).isEqualTo(expectedBottomTooltip)
    assertThat(tooltip).isNotEqualTo(aboveHelpButtonTooltip)
  }

  @Test
  fun testCreateNodesAddsLabelOnceAndUpdatesVisibility() {
    val toolWindow = mock<ToolWindowEx>()
    whenever(toolWindow.id).thenReturn("Gradle")

    val view =
      ExternalProjectsViewImpl(
        projectRule.testRootDisposable,
        projectRule.project,
        toolWindow,
        GradleConstants.SYSTEM_ID,
      )
    val toolbar = JPanel()
    view.toolbar = toolbar

    val contributor = GradleTaskEmptyContributor()
    val settings = GradleExperimentalSettings.getInstance()

    settings.SKIP_GRADLE_TASKS_LIST = true
    contributor.createNodes(view, MultiMap.empty())

    val labels = toolbar.components.filter { it.name == "noTaskLabel" }
    assertThat(labels).hasSize(1)
    val label = labels.single() as ContextHelpLabel
    assertThat(label.isVisible).isTrue()
    assertThat(label.text).isEqualTo("<html><a href='change.experimental.settings'>Task list not built...</a></html>")

    label.addNotify()
    try {
      val installedTooltip = HelpTooltip.getTooltipFor(label)
      assertThat(installedTooltip).isNotNull()
      assertThat(installedTooltip!!.link?.text).isEqualTo("Show experimental settings...")
    } finally {
      label.removeNotify()
    }

    settings.SKIP_GRADLE_TASKS_LIST = false
    contributor.createNodes(view, MultiMap.empty())

    assertThat(toolbar.components.filter { it.name == "noTaskLabel" }).hasSize(1)
    assertThat(label.isVisible).isFalse()
  }
}
