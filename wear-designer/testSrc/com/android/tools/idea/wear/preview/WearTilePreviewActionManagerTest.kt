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
package com.android.tools.idea.wear.preview

import com.android.tools.idea.common.actions.CopyResultImageAction
import com.android.tools.idea.common.util.ShowGroupUnderConditionWrapper
import com.android.tools.idea.preview.modes.PreviewMode
import com.android.tools.idea.preview.modes.PreviewModeManager
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.preview.PreviewElement
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.TestActionEvent.createTestEvent
import java.awt.Point
import javax.swing.JPanel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class WearTilePreviewActionManagerTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  @Test
  fun popupMenuContainsAiActionsFromExtensionsInStaticModes() {
    val firstAiAction =
      object : AnAction("First AI action") {
        override fun actionPerformed(e: AnActionEvent) {}
      }
    val secondAiAction =
      object : AnAction("Second AI action") {
        override fun actionPerformed(e: AnActionEvent) {}
      }
    ExtensionTestUtil.maskExtensions(
      WearTilePreviewAiActionProvider.EP_NAME,
      listOf(
        object : WearTilePreviewAiActionProvider {
          override fun getContextMenuActions() = listOf(firstAiAction)
        },
        object : WearTilePreviewAiActionProvider {
          override fun getContextMenuActions() = listOf(secondAiAction)
        },
      ),
      projectRule.testRootDisposable,
    )

    val actionManager = WearTilePreviewActionManager(mock(), mock())
    val popupActions = actionManager.getPopupMenuActions(null, JPanel(), Point()).getChildren(null).toList()

    assertThat(popupActions.first()).isInstanceOf(CopyResultImageAction::class.java)
    assertThat(popupActions.last()).isInstanceOf(ShowGroupUnderConditionWrapper::class.java)
    val aiGroup = popupActions.last() as ShowGroupUnderConditionWrapper
    val aiGroupChildren = aiGroup.getChildren(null).toList()
    assertThat(aiGroupChildren.first()).isInstanceOf(Separator::class.java)
    assertThat(aiGroupChildren.drop(1)).containsExactly(firstAiAction, secondAiAction).inOrder()

    val element = mock<PreviewElement<*>>()
    val modeFlow = MutableStateFlow<PreviewMode>(PreviewMode.Default())
    val modeManager = mock<PreviewModeManager>()
    whenever(modeManager.mode).thenReturn(modeFlow)
    val dataContext = SimpleDataContext.builder().add(PreviewModeManager.KEY, modeManager).build()

    fun isAiGroupVisible(): Boolean {
      val event = createTestEvent(aiGroup, dataContext)
      aiGroup.update(event)
      return event.presentation.isVisible
    }

    assertThat(isAiGroupVisible()).isTrue()

    modeFlow.value = PreviewMode.Focus(element)
    assertThat(isAiGroupVisible()).isTrue()

    modeFlow.value = PreviewMode.Interactive(element)
    assertThat(isAiGroupVisible()).isFalse()

    modeFlow.value = PreviewMode.AnimationInspection(element)
    assertThat(isAiGroupVisible()).isFalse()
  }

  @Test
  fun popupMenuIsolatesFailingProvider() {
    val healthyAction =
      object : AnAction("Healthy AI action") {
        override fun actionPerformed(e: AnActionEvent) {}
      }
    ExtensionTestUtil.maskExtensions(
      WearTilePreviewAiActionProvider.EP_NAME,
      listOf(
        object : WearTilePreviewAiActionProvider {
          override fun getContextMenuActions(): List<AnAction> = throw IllegalStateException("boom")
        },
        object : WearTilePreviewAiActionProvider {
          override fun getContextMenuActions() = listOf(healthyAction)
        },
      ),
      projectRule.testRootDisposable,
    )

    val actionManager = WearTilePreviewActionManager(mock(), mock())
    val popupActions = actionManager.getPopupMenuActions(null, JPanel(), Point()).getChildren(null).toList()

    assertThat(popupActions.first()).isInstanceOf(CopyResultImageAction::class.java)
    val aiGroup = popupActions.last() as ShowGroupUnderConditionWrapper
    val aiGroupChildren = aiGroup.getChildren(null).toList()
    assertThat(aiGroupChildren.first()).isInstanceOf(Separator::class.java)
    assertThat(aiGroupChildren.drop(1)).containsExactly(healthyAction)
  }

  @Test
  fun popupMenuHasNoExtraAiGroupWhenNoProvidersRegistered() {
    ExtensionTestUtil.maskExtensions(
      WearTilePreviewAiActionProvider.EP_NAME,
      emptyList(),
      projectRule.testRootDisposable,
    )

    val actionManager = WearTilePreviewActionManager(mock(), mock())
    val popupActions = actionManager.getPopupMenuActions(null, JPanel(), Point()).getChildren(null).toList()

    assertThat(popupActions.first()).isInstanceOf(CopyResultImageAction::class.java)
    assertThat(popupActions.filterIsInstance<ShowGroupUnderConditionWrapper>()).isEmpty()
  }
}
