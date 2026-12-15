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
package com.android.tools.idea.gradle.util.ui

import com.android.tools.idea.gradle.project.facet.gradle.GradleFacet
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.intellij.facet.Facet
import com.intellij.facet.FacetManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.runWriteAction
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.TestActionEvent
import org.jetbrains.android.facet.AndroidFacet
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Unit tests for [EventUtil]. */
@RunWith(JUnit4::class)
@RunsInEdt
class EventUtilTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory().initAndroid(false).onEdt()

  private val addedFacets = mutableListOf<Facet<*>>()

  @After
  fun tearDown() {
    if (addedFacets.isNotEmpty()) {
      runWriteAction {
        val model = FacetManager.getInstance(projectRule.module).createModifiableModel()
        addedFacets.forEach { model.removeFacet(it) }
        model.commit()
      }
      addedFacets.clear()
    }
  }

  private fun addGradleFacet() {
    runWriteAction {
      addedFacets.add(FacetManager.getInstance(projectRule.module).addFacet(GradleFacet.getFacetType(), GradleFacet.getFacetName(), null))
    }
  }

  private fun addAndroidFacet() {
    runWriteAction {
      addedFacets.add(FacetManager.getInstance(projectRule.module).addFacet(AndroidFacet.getFacetType(), AndroidFacet.NAME, null))
    }
  }

  private fun createFileEvent(): AnActionEvent {
    val file = projectRule.fixture.addFileToProject("src/Test.java", "class Test {}").virtualFile
    return TestActionEvent.createTestEvent(
      SimpleDataContext.builder().add(CommonDataKeys.PROJECT, projectRule.project).add(CommonDataKeys.VIRTUAL_FILE, file).build()
    )
  }

  @Test
  fun getSelectedGradleModuleFromVirtualFile() {
    addGradleFacet()

    assertThat(EventUtil.getSelectedGradleModule(createFileEvent())).isEqualTo(projectRule.module)
  }

  @Test
  fun getSelectedGradleModuleFromModuleContext() {
    addGradleFacet()
    val event = TestActionEvent.createTestEvent(SimpleDataContext.builder().add(LangDataKeys.MODULE_CONTEXT, projectRule.module).build())

    assertThat(EventUtil.getSelectedGradleModule(event)).isEqualTo(projectRule.module)
  }

  @Test
  fun getSelectedGradleModuleReturnsNullWithoutGradleFacet() {
    val moduleEvent =
      TestActionEvent.createTestEvent(SimpleDataContext.builder().add(LangDataKeys.MODULE_CONTEXT, projectRule.module).build())

    assertThat(EventUtil.getSelectedGradleModule(createFileEvent())).isNull()
    assertThat(EventUtil.getSelectedGradleModule(moduleEvent)).isNull()
  }

  @Test
  fun getSelectedGradleModuleReturnsNullWhenNoModuleOrFile() {
    addGradleFacet()
    val emptyEvent = TestActionEvent.createTestEvent(SimpleDataContext.EMPTY_CONTEXT)
    val projectOnlyEvent =
      TestActionEvent.createTestEvent(SimpleDataContext.builder().add(CommonDataKeys.PROJECT, projectRule.project).build())

    assertThat(EventUtil.getSelectedGradleModule(emptyEvent)).isNull()
    assertThat(EventUtil.getSelectedGradleModule(projectOnlyEvent)).isNull()
  }

  @Test
  fun getSelectedAndroidModuleReturnsModuleWhenAndroidAndGradleFacetsPresent() {
    addGradleFacet()
    addAndroidFacet()

    assertThat(EventUtil.getSelectedAndroidModule(createFileEvent())).isEqualTo(projectRule.module)
  }

  @Test
  fun getSelectedAndroidModuleReturnsNullWithoutAndroidFacet() {
    addGradleFacet()
    val event = createFileEvent()

    assertThat(EventUtil.getSelectedGradleModule(event)).isEqualTo(projectRule.module)
    assertThat(EventUtil.getSelectedAndroidModule(event)).isNull()
  }
}
