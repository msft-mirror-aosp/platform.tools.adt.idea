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
import java.awt.Component
import javax.swing.BoxLayout
import javax.swing.JPanel
import org.jetbrains.annotations.VisibleForTesting

/** A banner for showing notifications in the Layout Inspector. */
class InspectorBanner(parentDisposable: Disposable, private val notificationModel: NotificationModel) : JPanel(), Disposable {

  /**
   * The panels currently shown, each with the latest notification it shows. A panel is reused for a notification that changes in ways that
   * aren't displayed (e.g. the sticky flag).
   */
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
        // Keep the latest notification with a reused panel, since the sticky flag may have changed:
        oldPanels[notification.id]?.takeIf { it.first.isDisplayedSameAs(notification) }?.let { (_, panel) -> notification to panel }
          ?: (notification to createPanel(notification))
      }
      val newComponents = newPanels.map { it.second }
      val removedComponents = panels.map { it.second }.filter { it !in newComponents }
      panels = newPanels

      // Update the children incrementally. Removing a panel and adding it back re-layouts its text and loses any selection or tooltip.
      // Keep the longest run of remaining panels that are already in the new order in place, and only move the others.
      removedComponents.forEach { remove(it) }
      val keptComponents = components.toList()
      val newIndex: Map<Component, Int> = newComponents.withIndex().associate { (index, component) -> component to index }
      val stayInPlace = longestIncreasingSubsequence(keptComponents.map { newIndex.getValue(it) }).map { keptComponents[it] }.toSet()
      val movedComponents = keptComponents.filter { it !in stayInPlace }
      movedComponents.forEach { remove(it) }
      var changed = removedComponents.isNotEmpty() || movedComponents.isNotEmpty()
      newComponents.forEachIndexed { index, component ->
        if (index >= componentCount || getComponent(index) !== component) {
          // Inserts a new or moved panel.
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
    notification.actions.forEach { action -> panel.createActionLabel(action.name) { action.invoke(currentNotification(notification)) } }
    return panel
  }

  /**
   * Returns the latest notification shown with the same id as [notification].
   *
   * A panel is reused if a notification changes in ways that are not displayed (e.g. the sticky flag), so the notification captured when
   * the panel was created may be outdated.
   */
  private fun currentNotification(notification: StatusNotification): StatusNotification =
    panels.firstOrNull { it.first.id == notification.id }?.first ?: notification
}

/** Returns the indices in [values] of a longest strictly increasing subsequence. */
@VisibleForTesting
internal fun longestIncreasingSubsequence(values: List<Int>): List<Int> {
  if (values.isEmpty()) return emptyList()
  // The list of notifications is short, so a simple quadratic algorithm is fine.
  val length = IntArray(values.size) { 1 }
  val previous = IntArray(values.size) { -1 }
  for (i in values.indices) {
    for (j in 0 until i) {
      if (values[j] < values[i] && length[j] + 1 > length[i]) {
        length[i] = length[j] + 1
        previous[i] = j
      }
    }
  }
  val result = mutableListOf<Int>()
  var index = length.indices.maxBy { length[it] }
  while (index >= 0) {
    result.add(index)
    index = previous[index]
  }
  return result.asReversed()
}
