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

import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ProjectRule
import com.intellij.ui.EditorNotificationPanel.Status
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.Test

class NotificationModelTest {
  @get:Rule val projectRule = ProjectRule()

  @Test
  fun testHasNotification() {
    val notificationModel = NotificationModel(projectRule.project)

    val hasNotification1 = notificationModel.hasNotification("notification.id")
    assertThat(hasNotification1).isFalse()

    notificationModel.addNotification("notification.id", "test notification")

    val hasNotification2 = notificationModel.hasNotification("notification.id")
    assertThat(hasNotification2).isTrue()
  }

  @Test
  fun testConcurrentChangesKeepIdsUnique() {
    val notificationModel = NotificationModel(projectRule.project)
    val delivered = Collections.synchronizedList(mutableListOf<List<StatusNotification>>())
    notificationModel.addNotificationListener(
      object : NotificationListener {
        override fun notificationsChanged(notifications: List<StatusNotification>) {
          delivered.add(notifications)
        }
      }
    )
    val threads = 8
    val iterations = 500
    val executor = Executors.newFixedThreadPool(threads)
    val start = CountDownLatch(1)
    try {
      val futures =
        (0 until threads).map { thread ->
          executor.submit {
            start.await()
            repeat(iterations) { i ->
              // All threads add, update and remove the same ids, and clear all notifications:
              notificationModel.addNotification("id${i % 5}", "text $thread", Status.Warning, emptyList())
              notificationModel.removeNotification("id${(i + 2) % 5}")
              if (i % 50 == 0) notificationModel.clear()
            }
            notificationModel.addNotification("thread$thread", "done", Status.Info, emptyList(), sticky = true)
          }
        }
      start.countDown()
      futures.forEach { it.get(30, TimeUnit.SECONDS) }
    } finally {
      executor.shutdownNow()
    }

    val ids = notificationModel.notifications.map { it.id }
    assertThat(ids).containsNoDuplicates()
    assertThat(ids).containsAllIn((0 until threads).map { "thread$it" })
    delivered.forEach { snapshot -> assertThat(snapshot.map { it.id }).containsNoDuplicates() }
  }

  @Test
  fun testNewListenerIsNotifiedOfExistingNotifications() {
    val notificationModel = NotificationModel(projectRule.project)

    notificationModel.addNotification("notification.id", "test notification")

    val observedNotifications = mutableListOf<List<StatusNotification>>()
    notificationModel.addNotificationListener(
      object : NotificationListener {
        override fun notificationsChanged(notifications: List<StatusNotification>) {
          observedNotifications.add(notifications)
        }
      }
    )

    assertThat(observedNotifications).hasSize(1)
    assertThat(observedNotifications.first()).hasSize(1)
    assertThat(observedNotifications.first().first().id).isEqualTo("notification.id")
  }

  @Test
  fun testReAddingIdenticalNotificationDoesNotNotify() {
    val notificationModel = NotificationModel(projectRule.project)
    val observed = observe(notificationModel)
    val action = StatusNotificationAction("Action") {}

    notificationModel.addNotification("id1", "text", Status.Error, listOf(action))
    assertThat(observed).hasSize(1)

    notificationModel.addNotification("id1", "text", Status.Error, listOf(action))
    notificationModel.addNotification("id1", "text", Status.Error, listOf(action))
    assertThat(observed).hasSize(1)
    assertThat(notificationModel.notifications).hasSize(1)

    // The default dismiss action is the same instance every time.
    notificationModel.addNotification("id2", "text")
    notificationModel.addNotification("id2", "text")
    assertThat(observed).hasSize(2)
  }

  @Test
  fun testReAddingChangedNotificationNotifies() {
    val notificationModel = NotificationModel(projectRule.project)
    val observed = observe(notificationModel)
    val action = StatusNotificationAction("Action") {}

    notificationModel.addNotification("id1", "text", Status.Error, listOf(action))
    notificationModel.addNotification("id2", "other", Status.Info, emptyList())
    assertThat(observed).hasSize(2)

    notificationModel.addNotification("id1", "new text", Status.Error, listOf(action))
    assertThat(observed).hasSize(3)
    notificationModel.addNotification("id1", "new text", Status.Warning, listOf(action))
    assertThat(observed).hasSize(4)
    notificationModel.addNotification("id1", "new text", Status.Warning, listOf(StatusNotificationAction("Action") {}))
    assertThat(observed).hasSize(5)
    notificationModel.addNotification("id1", "new text", Status.Warning, emptyList())
    assertThat(observed).hasSize(6)
    notificationModel.addNotification("id1", "new text", Status.Warning, emptyList(), sticky = true)
    assertThat(observed).hasSize(7)

    // A changed notification keeps its position.
    val last = observed.last()
    assertThat(last.map { it.id }).containsExactly("id1", "id2").inOrder()
    assertThat(last.first().message).isEqualTo("new text")
    assertThat(last.first().status).isEqualTo(Status.Warning)
    assertThat(last.first().sticky).isTrue()
  }

  @Test
  fun testClearWithNothingToRemoveDoesNotNotify() {
    val notificationModel = NotificationModel(projectRule.project)
    val observed = observe(notificationModel)

    notificationModel.clear()
    assertThat(observed).isEmpty()

    notificationModel.addNotification("sticky", "text", sticky = true)
    assertThat(observed).hasSize(1)
    notificationModel.clear()
    assertThat(observed).hasSize(1)
    assertThat(notificationModel.notifications.map { it.id }).containsExactly("sticky")
  }

  @Test
  fun testClearWithNonStickyNotificationsNotifies() {
    val notificationModel = NotificationModel(projectRule.project)
    val observed = observe(notificationModel)

    notificationModel.addNotification("sticky", "text", sticky = true)
    notificationModel.addNotification("id1", "text")
    assertThat(observed).hasSize(2)

    notificationModel.clear()
    assertThat(observed).hasSize(3)
    assertThat(observed.last().map { it.id }).containsExactly("sticky")
  }

  /** Returns the notifications reported to a listener, excluding the initial callback. */
  private fun observe(notificationModel: NotificationModel): List<List<StatusNotification>> {
    val observed = mutableListOf<List<StatusNotification>>()
    var initial = true
    notificationModel.addNotificationListener(
      object : NotificationListener {
        override fun notificationsChanged(notifications: List<StatusNotification>) {
          if (initial) {
            initial = false
          } else {
            observed.add(notifications)
          }
        }
      }
    )
    return observed
  }
}
