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
package com.google.gct.testing

import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.messages.MessageBus
import javax.swing.event.HyperlinkEvent
import org.junit.Before
import org.junit.Rule
import org.junit.Test

private const val TITLE = "Cloud testing error"
private const val DETAILS_PREFIX =
  "<html><a href='https://firebase.google.com/support'>Report this issue</a> (please copy/paste the text below into the form)<br><br>"

class CloudTestingUtilsTest {

  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  private val dialogMessages = mutableListOf<String>()

  @Before
  fun setUp() {
    TestDialogManager.setTestDialog(
      TestDialog { message ->
        dialogMessages.add(message)
        Messages.OK
      },
      projectRule.testRootDisposable,
    )
  }

  @Test
  fun testShowErrorMessage_postsWarningWithFirstLine() {
    val notifications = collectNotifications(ApplicationManager.getApplication().messageBus)

    CloudTestingUtils.showErrorMessage(null, TITLE, "Something went wrong\nMore details")

    val notification = notifications.single()
    assertThat(notification.groupId).isEqualTo(TITLE)
    assertThat(notification.type).isEqualTo(NotificationType.WARNING)
    assertThat(notification.content).isEqualTo("<b>Something went wrong</b> <a href=''>Details</a>")
  }

  @Test
  fun testShowErrorMessage_postsToGivenProject() {
    val applicationNotifications = collectNotifications(ApplicationManager.getApplication().messageBus)
    val projectNotifications = collectNotifications(projectRule.project.messageBus)

    CloudTestingUtils.showErrorMessage(projectRule.project, TITLE, "Something went wrong")

    assertThat(projectNotifications.single().content).isEqualTo("<b>Something went wrong</b> <a href=''>Details</a>")
    assertThat(applicationNotifications).isEmpty()
  }

  @Test
  fun testDetailsLink_singleLineMessage() {
    val notifications = collectNotifications(ApplicationManager.getApplication().messageBus)
    CloudTestingUtils.showErrorMessage(null, TITLE, "Something went wrong")
    val notification = notifications.single()

    clickDetails(notification)

    assertThat(dialogMessages).containsExactly("No details...")
    assertThat(notification.isExpired).isTrue()
  }

  @Test
  fun testDetailsLink_multiLineMessage() {
    val notifications = collectNotifications(ApplicationManager.getApplication().messageBus)
    CloudTestingUtils.showErrorMessage(null, TITLE, "Something went wrong\nCaused by: timeout\n\tat Foo.bar")

    clickDetails(notifications.single())

    assertThat(dialogMessages).containsExactly("${DETAILS_PREFIX}Caused by: timeout<br>&nbsp;&nbsp;&nbsp;&nbsp;at Foo.bar</html>")
  }

  @Test
  fun testDetailsLink_debugInfo() {
    val notifications = collectNotifications(ApplicationManager.getApplication().messageBus)
    val serverResponse = """{"error" : "oops", "debugInfo" : "line1\n\tline2", "code" : 500}"""
    CloudTestingUtils.showErrorMessage(null, TITLE, "Something went wrong\n$serverResponse")

    clickDetails(notifications.single())

    // The debugInfo field and the comma after it are cut out of the response, and the field's value is appended unescaped.
    assertThat(dialogMessages)
      .containsExactly(
        """$DETAILS_PREFIX{"error" : "oops",  "code" : 500}<br><br>DEBUG INFO:<br>line1<br>&nbsp;&nbsp;&nbsp;&nbsp;line2</html>"""
      )
  }

  private fun collectNotifications(messageBus: MessageBus): List<Notification> {
    val notifications = mutableListOf<Notification>()
    messageBus
      .connect(projectRule.testRootDisposable)
      .subscribe(
        Notifications.TOPIC,
        object : Notifications {
          override fun notify(notification: Notification) {
            notifications.add(notification)
          }
        },
      )
    return notifications
  }

  private fun clickDetails(notification: Notification) {
    val event = HyperlinkEvent(notification, HyperlinkEvent.EventType.ACTIVATED, null, "")
    runInEdtAndWait { notification.listener!!.hyperlinkUpdate(notification, event) }
  }
}
