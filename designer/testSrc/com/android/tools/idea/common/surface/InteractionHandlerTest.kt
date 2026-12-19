/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.idea.common.surface

import com.android.tools.adtui.ZoomController
import com.android.tools.idea.DesignSurfaceTestUtil.createZoomControllerFake
import com.android.tools.idea.common.editor.ActionManager
import com.android.tools.idea.common.editor.DesignToolsSplitEditor
import com.android.tools.idea.common.fixtures.ComponentDescriptor
import com.android.tools.idea.common.fixtures.MouseEventBuilder
import com.android.tools.idea.common.layout.LayoutManagerSwitcher
import com.android.tools.idea.common.model.DnDTransferItem
import com.android.tools.idea.common.model.ItemTransferable
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.common.scene.SceneManager
import com.android.tools.idea.concurrency.createCoroutineScope
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.NlModelBuilderUtil
import com.android.tools.idea.uibuilder.scene.TestSceneManager
import com.google.common.collect.ImmutableList
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import java.awt.Component
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class InteractionHandlerTest {

  @Rule @JvmField val rule = AndroidProjectRule.inMemory()

  @Test
  fun testDesignSurfaceToolbarVisibility() {
    val handlerProvider: (DesignSurface<SceneManager>) -> InteractionHandler = {
      object : InteractionHandlerBase(it) {
        override fun createInteractionOnPressed(mouseX: Int, mouseY: Int, modifiersEx: Int): Interaction? = null

        override fun createInteractionOnDrag(mouseX: Int, mouseY: Int, modifiersEx: Int): Interaction? = null
      }
    }

    val actionManagerProvider: (DesignSurface<SceneManager>) -> ActionManager<out DesignSurface<in SceneManager>> = {
      object : ActionManager<DesignSurface<SceneManager>>(it) {
        override fun registerActionsShortcuts(component: JComponent) = Unit

        override fun getPopupMenuActions(leafComponent: NlComponent?, source: Component, point: Point): DefaultActionGroup =
          DefaultActionGroup()

        override fun getToolbarActions(selection: MutableList<NlComponent>): DefaultActionGroup = DefaultActionGroup()
      }
    }

    val surface = Surface(rule.testRootDisposable.createCoroutineScope(), rule.project, handlerProvider, actionManagerProvider)
    Disposer.register(rule.testRootDisposable, surface)
    surface.activate()
    val toolbar = surface.actionManager.designSurfaceToolbar

    val otherComponent = JPanel()
    val listeners = Toolkit.getDefaultToolkit().awtEventListeners

    val enterToSurfaceEvent = MouseEventBuilder(99, 99).withComponent(surface).withId(MouseEvent.MOUSE_ENTERED).build()
    val exitFromSurfaceEvent = MouseEventBuilder(101, 101).withComponent(surface).withId(MouseEvent.MOUSE_EXITED).build()
    val enterToOtherEvent = MouseEventBuilder(101, 101).withComponent(otherComponent).withId(MouseEvent.MOUSE_ENTERED).build()
    val exitFromOtherEvent = MouseEventBuilder(99, 99).withComponent(otherComponent).withId(MouseEvent.MOUSE_EXITED).build()

    run {
      // Simulate moving mouse from surface to other
      listeners.forEach { it.eventDispatched(exitFromSurfaceEvent) }
      listeners.forEach { it.eventDispatched(enterToOtherEvent) }
      assertFalse(toolbar.parent.isVisible)
    }

    run {
      // Simulate moving mouse from other to toolbar
      listeners.forEach { it.eventDispatched(exitFromOtherEvent) }
      listeners.forEach { it.eventDispatched(enterToSurfaceEvent) }
      assertTrue(toolbar.parent.isVisible)
    }
  }

  @Test
  fun testNavigateToComponentOnEdtWithoutReadAction() {
    val nlModel =
      NlModelBuilderUtil.model(
          rule,
          "layout",
          "layout.xml",
          ComponentDescriptor("LinearLayout").children(ComponentDescriptor("TextView"), ComponentDescriptor("Button")),
        )
        .build()
        .apply { Disposer.register(rule.testRootDisposable, this) }
    val children = nlModel.treeReader.components.first().children
    val textView = children[0]
    val button = children[1]
    val textViewOffset = runReadAction { textView.backend.tag!!.textOffset }
    val buttonOffset = runReadAction { button.backend.tag!!.textOffset }
    assertThat(textViewOffset).isGreaterThan(0)
    assertThat(buttonOffset).isGreaterThan(textViewOffset)
    assertThat(textView.navigatable).isNotNull()
    assertThat(button.navigatable).isNotNull()

    val fileEditorManager = FileEditorManager.getInstance(rule.project)
    SwingUtilities.invokeAndWait {
      assertFalse(ApplicationManager.getApplication().isReadAccessAllowed)
      navigateToComponent(textView, false)
      assertThat(fileEditorManager.selectedFiles).asList().contains(nlModel.virtualFile)
      assertThat(fileEditorManager.selectedTextEditor?.caretModel?.offset).isEqualTo(textViewOffset)
    }

    SwingUtilities.invokeAndWait {
      assertFalse(ApplicationManager.getApplication().isReadAccessAllowed)
      navigateToComponent(button, true)
      assertThat(fileEditorManager.selectedTextEditor?.caretModel?.offset).isEqualTo(buttonOffset)
    }
  }

  @Test
  fun testNavigateToComponentInDesignModeOnEdtWithoutReadAction() {
    val nlModel =
      NlModelBuilderUtil.model(
          rule,
          "layout",
          "layout.xml",
          ComponentDescriptor("LinearLayout").children(ComponentDescriptor("TextView")),
        )
        .build()
        .apply { Disposer.register(rule.testRootDisposable, this) }
    val textView = nlModel.treeReader.components.first().children.first()
    val expectedOffset = runReadAction { textView.backend.tag!!.textOffset }
    assertThat(expectedOffset).isGreaterThan(0)
    assertThat(textView.navigatable).isNotNull()

    val textEditor = mock(TextEditor::class.java)
    whenever(textEditor.canNavigateTo(any())).thenReturn(true)
    val splitEditor = mock(DesignToolsSplitEditor::class.java)
    whenever(splitEditor.isDesignMode()).thenReturn(true)
    whenever(splitEditor.file).thenReturn(nlModel.virtualFile)
    whenever(splitEditor.textEditor).thenReturn(textEditor)

    val fileEditorManager = spy(FileEditorManagerEx.getInstanceEx(rule.project))
    doReturn(splitEditor).whenever(fileEditorManager).selectedEditor
    rule.replaceProjectService(FileEditorManager::class.java, fileEditorManager)

    SwingUtilities.invokeAndWait {
      assertFalse(ApplicationManager.getApplication().isReadAccessAllowed)
      navigateToComponent(textView, false)
    }

    val descriptorCaptor = argumentCaptor<OpenFileDescriptor>()
    verify(textEditor).navigateTo(descriptorCaptor.capture())
    assertThat(descriptorCaptor.firstValue.file).isEqualTo(nlModel.virtualFile)
    assertThat(descriptorCaptor.firstValue.offset).isEqualTo(expectedOffset)
  }
}

private class Surface(
  scope: CoroutineScope,
  project: Project,
  interact: (DesignSurface<SceneManager>) -> InteractionHandler,
  actionManager: (DesignSurface<SceneManager>) -> ActionManager<out DesignSurface<in SceneManager>>,
  testLayoutManager: TestLayoutManager = TestLayoutManager(scope),
) :
  DesignSurface<SceneManager>(
    project = project,
    actionManagerProvider = actionManager,
    interactionProviderCreator = interact,
    positionableLayoutManager = testLayoutManager,
    actionHandlerProvider = { TestActionHandler(it) },
    zoomControlsPolicy = ZoomControlsPolicy.AUTO_HIDE,
  ) {
  init {
    testLayoutManager.surface = this
  }

  override val layoutManagerSwitcher: LayoutManagerSwitcher?
    get() = null

  override val selectionAsTransferable: ItemTransferable
    get() = ItemTransferable(DnDTransferItem(0, ImmutableList.of()))

  override fun createSceneManager(model: NlModel) = TestSceneManager(model, this).apply { updateSceneViews() }

  override fun scrollToCenter(list: List<NlComponent>) {}

  override val scrollToVisibleOffset = Dimension()

  override fun forceUserRequestedRefresh() {}

  override fun forceRefresh() {}

  override val selectableComponents: List<NlComponent>
    get() = emptyList()

  private val zoomControllerFake = createZoomControllerFake()

  override val zoomController: ZoomController
    get() = zoomControllerFake

  override fun isShowing(): Boolean = true

  override fun getLocationOnScreen(): Point = Point(0, 0)

  override fun getVisibleRect(): Rectangle = Rectangle(0, 0, 100, 100)

  override fun getSize(rv: Dimension?): Dimension = Dimension(100, 100)
}
