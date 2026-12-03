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
package com.android.tools.idea.layoutinspector

import com.android.tools.idea.layoutinspector.model.NotificationModel
import com.android.tools.idea.layoutinspector.model.StatusNotification
import com.android.tools.idea.layoutinspector.model.StatusNotificationAction
import com.android.tools.idea.layoutinspector.ui.InspectorBanner
import com.android.tools.idea.layoutinspector.ui.longestIncreasingSubsequence
import com.android.tools.idea.testing.ui.flatten
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationPanel.Status
import com.intellij.ui.HyperlinkLabel
import java.awt.Component
import java.awt.event.ContainerAdapter
import java.awt.event.ContainerEvent
import javax.swing.JLabel
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class InspectorBannerTest {

  private val projectRule = ProjectRule()

  private val disposableRule = DisposableRule()

  @get:Rule val ruleChain = RuleChain(projectRule, disposableRule, EdtRule())

  @Test
  fun testInitiallyHidden() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    assertThat(banner.isVisible).isFalse()
  }

  @Test
  fun testVisibleWithStatus() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "There is an error somewhere <a>", Status.Error, emptyList())
    dispatchEvents()
    assertThat(banner.isVisible).isTrue()
    val allLabelTexts = banner.flatten().filterIsInstance<JLabel>().map { it.text }
    assertThat(allLabelTexts).contains("<html>There is an error somewhere &lt;a&gt;</html>")
  }

  @Test
  fun testInvisibleAfterEmptyStatus() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "There is an error somewhere", Status.Error, emptyList())
    notificationModel.clear()
    dispatchEvents()
    assertThat(banner.isVisible).isFalse()
  }

  @Test
  fun testListenersRemovedOnDispose() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "There is an error somewhere", Status.Error, emptyList())

    assertThat(notificationModel.notificationListeners).hasSize(1)

    Disposer.dispose(disposableRule.disposable)

    assertThat(notificationModel.notificationListeners).hasSize(0)
  }

  @Test
  fun testPanelIsReusedForIdenticalNotification() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "There is an error somewhere", Status.Error, emptyList())
    dispatchEvents()
    val panel = banner.panels().single()

    notificationModel.addNotification("key1", "There is an error somewhere", Status.Error, emptyList())
    dispatchEvents()
    assertThat(banner.panels().single()).isSameAs(panel)

    // Adding and removing other notifications keeps the existing panel.
    notificationModel.addNotification("key2", "Another warning", Status.Warning, emptyList())
    dispatchEvents()
    val panels = banner.panels()
    assertThat(panels).hasSize(2)
    assertThat(panels[0]).isSameAs(panel)

    notificationModel.removeNotification("key2")
    dispatchEvents()
    assertThat(banner.panels().single()).isSameAs(panel)
  }

  @Test
  fun testPanelIsRecreatedForChangedNotification() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "There is an error somewhere", Status.Error, emptyList())
    notificationModel.addNotification("key2", "Another warning", Status.Warning, emptyList())
    dispatchEvents()
    val (panel1, panel2) = banner.panels()

    notificationModel.addNotification("key1", "A different error", Status.Error, emptyList())
    dispatchEvents()
    val panels = banner.panels()
    assertThat(panels).hasSize(2)
    assertThat(panels[0]).isNotSameAs(panel1)
    assertThat(panels[1]).isSameAs(panel2)
    val allLabelTexts = panels[0].flatten().filterIsInstance<JLabel>().map { it.text }
    assertThat(allLabelTexts).contains("<html>A different error</html>")
  }

  @Test
  fun testPanelOrderMatchesModel() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "First", Status.Error, emptyList())
    notificationModel.addNotification("key2", "Second", Status.Warning, emptyList())
    notificationModel.addNotification("key3", "Third", Status.Info, emptyList())
    dispatchEvents()
    assertThat(banner.panelTexts()).containsExactly("<html>First</html>", "<html>Second</html>", "<html>Third</html>").inOrder()

    notificationModel.removeNotification("key2")
    notificationModel.addNotification("key4", "Fourth", Status.Info, emptyList())
    dispatchEvents()
    assertThat(banner.panelTexts()).containsExactly("<html>First</html>", "<html>Third</html>", "<html>Fourth</html>").inOrder()
  }

  @Test
  fun testExistingPanelsStayAttachedWhenOtherNotificationsChange() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "First", Status.Error, emptyList())
    notificationModel.addNotification("key2", "Second", Status.Warning, emptyList())
    dispatchEvents()
    val (panel1, panel2) = banner.panels()
    val removed = mutableListOf<Component>()
    banner.addContainerListener(
      object : ContainerAdapter() {
        override fun componentRemoved(event: ContainerEvent) {
          removed.add(event.child)
        }
      }
    )

    // Adding a notification only inserts the new panel:
    notificationModel.addNotification("key3", "Third", Status.Info, emptyList())
    dispatchEvents()
    val panel3 = banner.panels()[2]
    assertThat(banner.panels()).containsExactly(panel1, panel2, panel3).inOrder()
    assertThat(removed).isEmpty()

    // Removing a notification only removes its panel:
    notificationModel.removeNotification("key2")
    dispatchEvents()
    assertThat(banner.panels()).containsExactly(panel1, panel3).inOrder()
    assertThat(removed).containsExactly(panel2)

    // Changing a notification only replaces its panel:
    removed.clear()
    notificationModel.addNotification("key1", "Changed", Status.Error, emptyList())
    dispatchEvents()
    val panels = banner.panels()
    assertThat(panels).hasSize(2)
    assertThat(panels[1]).isSameAs(panel3)
    assertThat(removed).containsExactly(panel1)
  }

  @Test
  fun testReAddedNotificationMovesOnlyThatPanel() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "First", Status.Error, emptyList())
    notificationModel.addNotification("key2", "Second", Status.Warning, emptyList())
    notificationModel.addNotification("key3", "Third", Status.Warning, emptyList())
    notificationModel.addNotification("key4", "Fourth", Status.Info, emptyList())
    dispatchEvents()
    val (panel1, panel2, panel3, panel4) = banner.panels()

    val removed = mutableListOf<Component>()
    banner.addContainerListener(
      object : ContainerAdapter() {
        override fun componentRemoved(event: ContainerEvent) {
          removed.add(event.child)
        }
      }
    )

    // Both changes are handled in a single banner update, which moves key1 to the end. The panels that keep their relative order
    // should stay attached, so only panel1 is removed and added back:
    notificationModel.removeNotification("key1")
    notificationModel.addNotification("key1", "First", Status.Error, emptyList())
    dispatchEvents()
    assertThat(banner.panels()).containsExactly(panel2, panel3, panel4, panel1).inOrder()
    assertThat(removed).containsExactly(panel1)
  }

  @Test
  fun testPanelIsReusedWhenOnlyStickyChanges() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "Message", Status.Warning, emptyList())
    dispatchEvents()
    val panel = banner.panels().single()

    // The sticky flag is not displayed, so the panel should be reused:
    notificationModel.addNotification("key1", "Message", Status.Warning, emptyList(), sticky = true)
    dispatchEvents()
    assertThat(notificationModel.notifications.single().sticky).isTrue()
    assertThat(banner.panels().single()).isSameAs(panel)
  }

  @Test
  fun testActionGetsLatestNotificationWhenPanelIsReused() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    val received = mutableListOf<StatusNotification>()
    val action = StatusNotificationAction("Action") { received.add(it) }
    notificationModel.addNotification("key1", "Message", Status.Warning, listOf(action))
    dispatchEvents()
    val panel = banner.panels().single()

    // Only the sticky flag changes, so the panel is reused. The action should get the latest notification:
    notificationModel.addNotification("key1", "Message", Status.Warning, listOf(action), sticky = true)
    dispatchEvents()
    assertThat(banner.panels().single()).isSameAs(panel)
    panel.flatten().filterIsInstance<HyperlinkLabel>().single().doClick()
    assertThat(received.single().sticky).isTrue()
  }

  @Test
  fun testLongestIncreasingSubsequence() {
    assertThat(longestIncreasingSubsequence(emptyList())).isEmpty()
    assertThat(longestIncreasingSubsequence(listOf(0, 1, 2))).containsExactly(0, 1, 2).inOrder()
    assertThat(longestIncreasingSubsequence(listOf(3, 0, 1, 2))).containsExactly(1, 2, 3).inOrder()
    assertThat(longestIncreasingSubsequence(listOf(1, 2, 3, 0))).containsExactly(0, 1, 2).inOrder()
    assertThat(longestIncreasingSubsequence(listOf(2, 0, 3, 1))).hasSize(2)
  }

  @Test
  fun testUpdateQueuedBeforeDisposeIsSkipped() {
    val notificationModel = NotificationModel(projectRule.project)
    val banner = InspectorBanner(disposableRule.disposable, notificationModel)
    notificationModel.addNotification("key1", "There is an error somewhere", Status.Error, emptyList())

    Disposer.dispose(banner)
    dispatchEvents()
    assertThat(banner.isVisible).isFalse()
    assertThat(banner.componentCount).isEqualTo(0)
  }

  /**
   * Runs the banner updates queued by [NotificationModel] changes. Unlike `UIUtil.dispatchAllInvocationEvents`, this also waits for
   * `invokeLater` runnables that the platform deferred, e.g. while a background write action was running.
   */
  private fun dispatchEvents() {
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private fun InspectorBanner.panels(): List<EditorNotificationPanel> = components.map { it as EditorNotificationPanel }

  private fun InspectorBanner.panelTexts(): List<String> = panels().map { it.text }
}
