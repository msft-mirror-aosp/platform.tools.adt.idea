/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.idea.layoutinspector.model

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.EditorNotificationPanel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import org.jetbrains.annotations.VisibleForTesting

interface NotificationListener {
  fun notificationsChanged(notifications: List<StatusNotification>)
}

fun learnMoreAction(url: String) = StatusNotificationAction("Learn More") { BrowserUtil.browse(url) }

/** Holds the currently active notifications in a Layout Inspector session. */
class NotificationModel(val project: Project) {

  val dismissAction = StatusNotificationAction("Dismiss") { notification -> removeNotification(notification.id) }

  /**
   * Guards [notificationData] and the publication of [notificationList]. Notifications are added from both background threads and the EDT.
   */
  private val lock = Any()

  /** The current list of notifications. Only access while holding [lock]. */
  private val notificationData = mutableListOf<StatusNotification>()

  /** A copy of [notificationData]. Once retrieved the list of notification is guaranteed not to change. */
  private val notificationList = AtomicReference<List<StatusNotification>>(emptyList())

  /** Listeners to be notified when the notifications have changed. */
  @VisibleForTesting val notificationListeners: MutableList<NotificationListener> = CopyOnWriteArrayList()

  /**
   * The current notifications.
   *
   * A copy of [notificationData] is made to avoid modifications in the middle of an extern usage.
   */
  val notifications: List<StatusNotification>
    get() = if (!isDisposed) notificationList.get() else emptyList()

  private val isDisposed: Boolean
    get() = project.isDisposed

  /**
   * Adds a new notification.
   *
   * @param text the text of the notification.
   * @param status the kind of notification (error, warning, info)
   * @param actions the list of actions to show with this notification.
   * @param sticky if true the notification will stay until explicitly dismissed with [removeNotification].
   *
   * Re-adding a notification with the same status, text, sticky flag and action instances is a no-op. Reuse action instances to avoid
   * needless banner updates.
   */
  fun addNotification(
    id: String,
    text: String,
    status: EditorNotificationPanel.Status = EditorNotificationPanel.Status.Warning,
    actions: List<StatusNotificationAction> = listOf(dismissAction),
    sticky: Boolean = false,
  ) {
    val notification = StatusNotification(status, id, text, sticky, actions)
    update { data ->
      val index = data.indexOfFirst { it.id == id }
      when {
        index < 0 -> data.add(notification)
        // Avoid notifying listeners when nothing changed, to prevent needless UI updates.
        data[index].hasSameContentAs(notification) -> false
        // Keep the position of an existing notification to avoid reordering the banner.
        else -> {
          data[index] = notification
          true
        }
      }
    }
  }

  fun hasNotification(id: String): Boolean {
    return notifications.find { it.id == id } != null
  }

  fun removeNotification(id: String) {
    update { data -> data.removeIf { it.id == id } }
  }

  fun clear() {
    update { data -> data.removeIf { !it.sticky } }
  }

  fun addNotificationListener(listener: NotificationListener) {
    notificationListeners.add(listener)
    listener.notificationsChanged(notifications)
  }

  fun removeNotificationListener(listener: NotificationListener) {
    notificationListeners.remove(listener)
  }

  /**
   * Applies [change] to the notifications while holding [lock], and notifies the listeners if [change] returns true.
   *
   * Listeners are called outside the lock with the latest snapshot. Calls from different threads may reach the listeners in a different
   * order than the changes were made, so a listener should use [notifications] for the current state.
   */
  private fun update(change: (MutableList<StatusNotification>) -> Boolean) {
    if (isDisposed) {
      return
    }
    val changed = synchronized(lock) { change(notificationData).also { if (it) notificationList.set(notificationData.toList()) } }
    if (!changed) {
      return
    }
    val current = notifications
    notificationListeners.forEach { it.notificationsChanged(current) }
  }
}
