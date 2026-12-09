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
package com.android.tools.idea.navigator

import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.projectsystem.PROJECT_SYSTEM_SYNC_TOPIC
import com.android.tools.idea.projectsystem.ProjectSystemService
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager.SyncResult
import com.android.tools.idea.projectsystem.getProjectSystem
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.projectView.ProjectView
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectViewTestUtil
import com.intellij.testFramework.RunsInEdt
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Regression test for b/462217258: the Android project view pane disappeared after "Invalidate Caches & Restart".
 *
 * Invalidating caches drops the cached Android models while the Android facets survive in the external module storage. The project
 * therefore opens with facets but without models, so the pane starts hidden. Sync later recreates the models without adding or removing any
 * facet, so a pane that only re-evaluates its visibility on facet events stays hidden for the rest of the session.
 */
@RunsInEdt
class AndroidProjectViewPaneVisibilityTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory().onEdt()

  /** Whether the project currently has Android models; flipped by the test to emulate models arriving through sync. */
  @Volatile private var hasAndroidModels = false

  @Before
  fun setUp() {
    val project = projectRule.project
    val realProjectSystem = project.getProjectSystem()
    val projectSystem =
      object : AndroidProjectSystem by realProjectSystem {
        override fun isAndroidProject(): Boolean = hasAndroidModels

        override fun isAndroidProjectViewSupported(): Boolean = true
      }
    ProjectSystemService.getInstance(project).replaceProjectSystemForTests(projectSystem)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  @Test
  fun androidPaneIsAddedWhenModelsArriveThroughSyncWithoutFacetChanges() {
    val project = projectRule.project
    ProjectViewTestUtil.setupImpl(project, true)
    val projectView = ProjectView.getInstance(project)

    // Facets may already exist, but there are no Android models yet (e.g. right after "Invalidate Caches & Restart").
    assertThat(projectView.getProjectViewPaneById(AndroidProjectViewPane.ID)).isNull()

    // Sync recreates the Android models. No facet is added or removed.
    hasAndroidModels = true
    project.messageBus.syncPublisher(PROJECT_SYSTEM_SYNC_TOPIC).syncEnded(SyncResult.SUCCESS)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertThat(projectView.getProjectViewPaneById(AndroidProjectViewPane.ID)).isNotNull()
  }
}
