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
package com.android.tools.idea.insights.ui

import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.popup.JBPopupRule
import com.android.tools.idea.insights.ui.ConnectionSelectorPopup.NoAvailableAppsBanner
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.components.JBList
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Point
import javax.swing.JPanel
import javax.swing.JTextArea
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

class ConnectionSelectorPopupTest {

  private val applicationRule = ApplicationRule()
  private val popupRule = JBPopupRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(applicationRule).around(popupRule)

  private data class TestItem(val appId: String, val displayName: String, val isSuggested: Boolean)

  private val suggested1 = TestItem("suggested1", "Suggested App 1", true)
  private val suggested2 = TestItem("suggested2", "Suggested App 2", true)
  private val otherItems = List(10) { TestItem("otherAppId$it", "Other App $it", false) }

  private fun createPopup(
    items: List<TestItem>,
    noAppsBannerText: String = "Your account does not have access to any app.",
    onSelect: (TestItem) -> Unit = {},
  ) =
    ConnectionSelectorPopup(
      items = items,
      isSuggested = { it.isSuggested },
      itemDisplayName = { it.displayName },
      itemAppId = { it.appId },
      noAppsBannerText = noAppsBannerText,
      onSelect = onSelect,
    )

  @Test
  fun `sections stay together when search term narrows down connections`() {
    checkSectionsStayTogether(createPopup(listOf(suggested1, suggested2) + otherItems), otherItems[0].appId)
  }

  @Test
  fun `sections stay together when there are no suggested apps`() {
    checkSectionsStayTogether(createPopup(otherItems), otherItems[0].appId)
  }

  @Test
  fun `popup resizes height when search term narrows down and clears`() {
    checkPopupResizesOnSearch(listOf(suggested1, suggested2) + otherItems, otherItems[0].appId)
  }

  @Test
  fun `popup resizes height when there are no suggested apps`() {
    checkPopupResizesOnSearch(otherItems, otherItems[0].appId)
  }

  @Test
  fun `empty state banner fits inside popup without clipping`() = runInEdtAndWait {
    val longMessage = "Your Play Console account does not have access to Android Vitals for any app."
    val content = createPopup(emptyList(), noAppsBannerText = longMessage)
    content.asPopup().showInScreenCoordinates(JPanel(), Point())
    val popup = popupRule.fakePopupFactory.getPopup<Unit>(0)

    content.size = popup.size
    val fakeUi = FakeUi(content)
    fakeUi.layout()
    UIUtil.uiTraverser(content).forEach(Component::invalidate)
    fakeUi.layout()

    val banner = fakeUi.findComponent<NoAvailableAppsBanner>()!!
    assertThat(FakeUi(banner).findComponent<JTextArea>()!!.text).isEqualTo(longMessage)
    val contentPanel = (content.layout as BorderLayout).getLayoutComponent(BorderLayout.CENTER) as JPanel
    val bottom = contentPanel.components.maxOf { it.y + it.height }
    assertThat(bottom).isAtMost(contentPanel.height)
  }

  @Test
  fun `search term narrows down connections in the list`() = runInEdtAndWait {
    val content = createPopup(listOf(suggested1, suggested2, otherItems[0]))
    val fakeUi = FakeUi(content)
    val searchBox = fakeUi.findAllComponents<SearchTextField>().single()
    val lists = fakeUi.findAllComponents<JBList<TestItem>>()

    searchBox.text = suggested2.displayName
    assertThat(lists[0].itemsCount).isEqualTo(1)
    assertThat(lists[0].model.getElementAt(0)).isEqualTo(suggested2)
    assertThat(lists[1].itemsCount).isEqualTo(0)

    searchBox.text = otherItems[0].appId
    assertThat(lists[0].itemsCount).isEqualTo(0)
    assertThat(lists[1].itemsCount).isEqualTo(1)
    assertThat(lists[1].model.getElementAt(0)).isEqualTo(otherItems[0])
  }

  @Test
  fun `popup shows expected section labels`() = runInEdtAndWait {
    val withBoth = FakeUi(createPopup(listOf(suggested1, otherItems[0])))
    assertThat(withBoth.findAllComponents<SimpleColoredComponent> { it !is ResizedSimpleColoredComponent }.map { it.toString() })
      .containsExactly("Suggested apps for this project", "Other apps")

    val onlyOther = FakeUi(createPopup(listOf(otherItems[0])))
    assertThat(onlyOther.findAllComponents<SimpleColoredComponent> { it !is ResizedSimpleColoredComponent }.map { it.toString() })
      .containsExactly("Suggested apps for this project", "No suggested apps", "All apps")

    val onlySuggested = FakeUi(createPopup(listOf(suggested1)))
    assertThat(onlySuggested.findAllComponents<SimpleColoredComponent> { it !is ResizedSimpleColoredComponent }.map { it.toString() })
      .containsExactly("Suggested apps for this project", "Other apps", "No apps accessible to you")
  }

  private fun checkPopupResizesOnSearch(items: List<TestItem>, searchTerm: String) = runInEdtAndWait {
    val content = createPopup(items)
    content.asPopup().showInScreenCoordinates(JPanel(), Point())
    val popup = popupRule.fakePopupFactory.getPopup<Unit>(0)

    val searchBox = UIUtil.findComponentOfType(content, SearchTextField::class.java)!!
    val initialSize = popup.size
    assertThat(popup.minimumSize).isEqualTo(Dimension(initialSize.width, 0))

    searchBox.text = searchTerm
    assertThat(popup.size.width).isEqualTo(initialSize.width)
    assertThat(popup.size.height).isLessThan(initialSize.height)
    assertThat(popup.size.height).isEqualTo(content.preferredSize.height)

    searchBox.text = "no match"
    assertThat(popup.size.width).isEqualTo(initialSize.width)
    assertThat(popup.size.height).isEqualTo(content.preferredSize.height)

    searchBox.text = ""
    assertThat(popup.size).isEqualTo(initialSize)
  }

  /**
   * Narrows down the lists of [popup], first to the single app that matches [searchTerm] and then to no apps, and checks that the sections
   * stay stacked at the top when extra vertical space remains (without packing the popup).
   */
  private fun checkSectionsStayTogether(popup: ConnectionSelectorPopup<TestItem>, searchTerm: String) = runInEdtAndWait {
    popup.size = popup.preferredSize
    val fakeUi = FakeUi(popup)
    val searchBox = fakeUi.findAllComponents<SearchTextField>().single()
    val content = (popup.layout as BorderLayout).getLayoutComponent(BorderLayout.CENTER) as JPanel

    for (text in listOf(searchTerm, "no match")) {
      searchBox.text = text
      // Components of a FakeUi are never valid, so the lists don't invalidate the layouts above them when they change.
      UIUtil.uiTraverser(popup).forEach(Component::invalidate)
      fakeUi.layout()

      assertThat(content.height).isGreaterThan(content.preferredSize.height)
      var y = 0
      for (section in content.components) {
        assertThat(section.y).isEqualTo(y)
        assertThat(section.height).isEqualTo(section.preferredSize.height)
        y += section.height
      }
    }
  }
}
