/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.adtui.swing.popup

import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPopupMenu
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.SeparatorAction
import com.intellij.openapi.actionSystem.Toggleable
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.PlaceProvider
import java.awt.Component
import java.awt.Container
import java.util.Collections
import java.util.IdentityHashMap
import java.util.function.Supplier
import javax.swing.JCheckBoxMenuItem
import javax.swing.JComponent
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import org.junit.rules.ExternalResource
import org.mockito.ArgumentMatchers
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever

/** A rule that overrides [ActionManager] application service to create fake [JPopupMenu]s. */
class ActionPopupMenuRule : ExternalResource() {

  private val disposable = Disposer.newDisposable()
  private var lastPopup: FakeActionPopupMenu? = null

  val lastPopupActions: List<AnAction>
    get() = lastPopup?.lastPopupActions ?: emptyList()

  var popupCount: Int = 0
    private set

  val popup: JPopupMenu?
    get() = lastPopup?.popup

  override fun before() {
    val actionManager = spy(ActionManager.getInstance())

    doAnswer { invocation ->
        FakeActionPopupMenu(
          invocation.getArgument(0),
          invocation.getArgument(1),
          onBeforeShow = { showingMenu ->
            val previousPopup = lastPopup?.popup
            if (previousPopup != null && previousPopup !== showingMenu.popup && previousPopup.isVisible) {
              previousPopup.isVisible = false
            }
          },
          onShown = { shownMenu ->
            lastPopup = shownMenu
            popupCount++
          },
        )
      }
      .whenever(actionManager)
      .createActionPopupMenu(ArgumentMatchers.anyString(), any())

    ApplicationManager.getApplication().replaceService(ActionManager::class.java, actionManager, disposable)
  }

  override fun after() {
    try {
      runInEdtAndWait {
        try {
          lastPopup?.popup?.isVisible = false
        } finally {
          lastPopup = null
          popupCount = 0
        }
      }
    } finally {
      Disposer.dispose(disposable)
    }
  }

  private class FakeActionPopupMenu(
    private val place: String,
    private val group: ActionGroup,
    private val onBeforeShow: (FakeActionPopupMenu) -> Unit,
    private val onShown: (FakeActionPopupMenu) -> Unit,
  ) : ActionPopupMenu {
    private var dataProvider: Supplier<out DataContext>? = null
    var popup: FakePopupMenu? = null

    val lastPopupActions: List<AnAction>
      get() = popup?.lastPopupActions ?: emptyList()

    override fun getComponent(): JPopupMenu =
      popup ?: FakePopupMenu(this.place, group, { dataProvider?.get() }, { onBeforeShow(this) }, { onShown(this) }).also { popup = it }

    override fun getPlace(): String = place

    override fun getActionGroup(): ActionGroup = group

    override fun setTargetComponent(component: JComponent) {
      setDataContext { DataManager.getInstance().getDataContext(component) }
    }

    override fun setDataContext(dataProvider: Supplier<out DataContext>) {
      this.dataProvider = dataProvider
    }
  }

  private class FakePopupMenu(
    private val place: String,
    private val group: ActionGroup,
    private val dataContextProvider: () -> DataContext?,
    private val onBeforeShow: () -> Unit,
    private val onShown: () -> Unit,
  ) : JPopupMenu(), PlaceProvider {
    private var _visible = false
    private var _hiding = false

    override fun setVisible(visible: Boolean) {
      if (_visible == visible || (!visible && _hiding)) {
        return
      }
      if (visible) {
        onBeforeShow()
        firePopupMenuWillBecomeVisible()
        _visible = true
        onShown()
      } else {
        _hiding = true
        try {
          if (getClientProperty("JPopupMenu.firePopupMenuCanceled") == true) {
            putClientProperty("JPopupMenu.firePopupMenuCanceled", false)
            firePopupMenuCanceled()
          }
          firePopupMenuWillBecomeInvisible()
        } finally {
          _visible = false
          _hiding = false
        }
      }
    }

    override fun isVisible(): Boolean = _visible

    override fun getPlace(): String = place

    override fun show(component: Component, x: Int, y: Int) {
      invoker = component
      val dataContext = dataContextProvider() ?: DataManager.getInstance().getDataContext(component)
      val event = createActionEvent(group, dataContext)
      ActionUtil.updateAction(group, event)
      val children = if (event.presentation.isVisible) group.getChildren(event).toList() else emptyList()
      removeAll()
      val visited = Collections.newSetFromMap(IdentityHashMap<ActionGroup, Boolean>())
      visited.add(group)
      populateMenu(this, children, dataContext, visited)
      lastPopupActions = children
      lastDataContext = dataContext
      isVisible = true
    }

    private fun populateMenu(
      container: Container,
      actions: Iterable<AnAction>,
      dataContext: DataContext,
      visited: MutableSet<ActionGroup>,
    ) {
      for (child in actions) {
        val childEvent = createActionEvent(child, dataContext)
        ActionUtil.updateAction(child, childEvent)
        val presentation = childEvent.presentation
        if (!presentation.isVisible) {
          continue
        }
        when {
          child is SeparatorAction -> addSeparatorTo(container)
          child is ActionGroup && !presentation.isPopupGroup -> {
            if (visited.add(child)) {
              try {
                populateMenu(container, child.getChildren(childEvent).asIterable(), dataContext, visited)
              } finally {
                visited.remove(child)
              }
            }
          }
          child is ActionGroup -> {
            val submenu =
              JMenu(presentation.text).apply {
                icon = presentation.icon
                isEnabled = presentation.isEnabled
              }
            if (visited.add(child)) {
              try {
                populateMenu(submenu, child.getChildren(childEvent).asIterable(), dataContext, visited)
              } finally {
                visited.remove(child)
              }
            }
            container.add(submenu)
          }
          else -> {
            val item =
              if (child is Toggleable) {
                JCheckBoxMenuItem(presentation.text, presentation.icon, Toggleable.isSelected(presentation))
              } else {
                JMenuItem(presentation.text, presentation.icon)
              }
            item.isEnabled = presentation.isEnabled
            item.addActionListener {
              this@FakePopupMenu.isVisible = false
              val performEvent = AnActionEvent.createEvent(dataContext, presentation.clone(), place, ActionUiKind.POPUP, null)
              ActionUtil.performAction(child, performEvent)
            }
            container.add(item)
          }
        }
      }
    }

    private fun addSeparatorTo(container: Container) {
      when (container) {
        is JPopupMenu -> container.addSeparator()
        is JMenu -> container.addSeparator()
      }
    }

    var lastPopupActions: List<AnAction> = emptyList()
      private set

    var lastDataContext: DataContext? = null
      private set

    private fun createActionEvent(action: AnAction, dataContext: DataContext): AnActionEvent =
      AnActionEvent.createEvent(dataContext, action.templatePresentation.clone(), place, ActionUiKind.POPUP, null)
  }
}
