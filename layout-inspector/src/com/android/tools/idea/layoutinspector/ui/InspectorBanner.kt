/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.idea.layoutinspector.ui

import com.android.tools.idea.layoutinspector.model.NotificationListener
import com.android.tools.idea.layoutinspector.model.NotificationModel
import com.android.tools.idea.layoutinspector.model.StatusNotification
import com.google.common.html.HtmlEscapers
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.ui.EditorNotificationPanel
import com.intellij.util.ui.UIUtil
import javax.swing.BoxLayout
import javax.swing.JPanel

/** A banner for showing notifications in the Layout Inspector. */
class InspectorBanner(parentDisposable: Disposable, private val notificationModel: NotificationModel) : JPanel(), Disposable {

  /** The panels currently shown, with the notification each panel was created from. */
  private var panels = listOf<Pair<StatusNotification, EditorNotificationPanel>>()

  /** Set in [dispose], so updates that were queued before are skipped. */
  @Volatile private var isDisposed = false

  private val notificationListener =
    object : NotificationListener {
      override fun notificationsChanged(notifications: List<StatusNotification>) {
        updateNotifications()
      }
    }

  init {
    Disposer.register(parentDisposable, this)
    isVisible = false
    background = UIUtil.TRANSPARENT_COLOR
    isOpaque = false
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    notificationModel.addNotificationListener(notificationListener)
  }

  override fun dispose() {
    isDisposed = true
    notificationModel.removeNotificationListener(notificationListener)
  }

  private fun updateNotifications() {
    // fire the data changed on the UI thread:
    ApplicationManager.getApplication().invokeLater({
      // Read the latest notifications here: changes from different threads may be delivered out of order.
      val notifications = notificationModel.notifications
      isVisible = notifications.isNotEmpty()
      val oldPanels = panels.associateBy { it.first.id }
      val newPanels = notifications.map { notification ->
        oldPanels[notification.id]?.takeIf { it.first.hasSameContentAs(notification) } ?: (notification to createPanel(notification))
      }
      val newComponents = newPanels.map { it.second }
      val removedComponents = panels.map { it.second }.filter { it !in newComponents }
      panels = newPanels

      // Update the children incrementally: panels that keep their relative order are not removed and
      // re-added, which would re-layout their text and lose any selection or tooltip.
      var changed = removedComponents.isNotEmpty()
      removedComponents.forEach { remove(it) }
      newComponents.forEachIndexed { index, component ->
        if (index >= componentCount || getComponent(index) !== component) {
          // Inserts a new panel, or moves an existing panel to its new position.
          add(component, index)
          changed = true
        }
      }
      if (changed) {
        // Update the InspectorBanner height:
        revalidate()
        repaint()
      }
    }) {
      isDisposed
    }
  }

  private fun createPanel(notification: StatusNotification): EditorNotificationPanel {
    val panel = EditorNotificationPanel(notification.status)
    panel.text = "<html>${HtmlEscapers.htmlEscaper().escape(notification.message)}</html>"
    notification.actions.forEach { action -> panel.createActionLabel(action.name) { action.invoke(notification) } }
    return panel
  }
}
