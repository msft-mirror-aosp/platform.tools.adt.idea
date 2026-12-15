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
package com.android.tools.idea.naveditor.property

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.AUTO_URI
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.workbench.AutoHide
import com.android.tools.adtui.workbench.Side
import com.android.tools.adtui.workbench.Split
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.naveditor.NavEditorRule
import com.android.tools.idea.naveditor.NavModelBuilderUtil.navigation
import com.android.tools.idea.naveditor.property.ui.ComponentList
import com.android.tools.idea.naveditor.property.ui.NavListCellRenderer
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.property.panel.impl.ui.CollapsibleLabelPanel
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RuleChain
import java.awt.BorderLayout
import java.awt.Graphics
import java.awt.image.BufferedImage
import javax.swing.JPanel
import javax.swing.SwingUtilities
import org.jetbrains.android.dom.navigation.NavigationSchema.ATTR_DEFAULT_VALUE
import org.jetbrains.android.dom.navigation.NavigationSchema.ATTR_DESTINATION
import org.jetbrains.android.dom.navigation.NavigationSchema.TAG_ACTION
import org.jetbrains.android.dom.navigation.NavigationSchema.TAG_ARGUMENT
import org.jetbrains.android.facet.AndroidFacet
import org.junit.Rule
import org.junit.Test

/** End-to-end UI tests for [NavPropertiesPanelDefinition] and [NavPropertiesPanelToolContent]. */
class NavPropertiesPanelDefinitionTest {
  private val projectRule = AndroidProjectRule.withSdk()
  private val navRule = NavEditorRule(projectRule)

  @get:Rule val chain = RuleChain(projectRule, navRule)

  /**
   * Painting the Attributes panel must not take a read lock. This test is deliberately not run with `EdtRule`, since that holds a
   * write-intent lock on the EDT, which would hide a read from PSI.
   */
  @Test
  fun testPaintDoesNotAcquireReadLock() {
    val model =
      navRule.model("nav.xml") {
        navigation("root", startDestination = "fragment1") {
          fragment("fragment1") {
            argument("arg1", type = "integer", nullable = false, value = "7")
            action("action1", destination = "fragment2")
            deeplink("deeplink1", "www.foo.com", mimeType = "text/plain", action = "android.intent.action.VIEW")
          }
          fragment("fragment2")
          action("globalAction", destination = "fragment1")
        }
      }
    val fragment1 = model.treeReader.find("fragment1")!!

    lateinit var ui: FakeUi
    SwingUtilities.invokeAndWait {
      val facet = AndroidFacet.getInstance(projectRule.module)!!
      val definition = NavPropertiesPanelDefinition(facet, Side.RIGHT, Split.TOP, AutoHide.DOCKED)
      val content = definition.factory.apply(projectRule.testRootDisposable) as NavPropertiesPanelToolContent
      model.surface.selectionModel.setSelection(listOf(fragment1))
      content.setToolContext(model.surface)

      ui = createFakeUi(content)
      PlatformTestUtil.waitWithEventsDispatching(
        "Properties were not loaded",
        {
          ui.layout()
          ui.findAllComponents(ComponentList::class.java).count { it.list.model.size > 0 } == 3
        },
        10,
      )
      ui.findAllComponents(CollapsibleLabelPanel::class.java).forEach { if (it.model.expandable) it.model.expanded = true }
      ui.layout()
      val lists = ui.findAllComponents(ComponentList::class.java).filter { it.list.model.size > 0 }
      assertThat(lists.all { it.isVisible && it.list.height > 0 }).isTrue()
      assertThat(firstCellTexts(ui))
        .containsExactly(
          "arg1: integer (7)",
          "fragment2 (action1)",
          "www.foo.com, text/plain, android.intent.action.VIEW (deeplink1)",
        )
      assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()

      // Simulate painting before a TagSnapshot is attached (or after it has been cleared).
      clearSnapshots(model)
      assertNoLocksDuringPaint(ui)
    }

    // Edit the XML of the list items. The list text is computed when the list is refreshed, so it
    // must be updated after the model change rather than being read during paint.
    ApplicationManager.getApplication().invokeAndWait {
      WriteCommandAction.runWriteCommandAction(projectRule.project) {
        fragment1.children.single { it.tagName == TAG_ARGUMENT }.backend.tag!!.setAttribute(ATTR_DEFAULT_VALUE, ANDROID_URI, "8")
        fragment1.children.single { it.tagName == TAG_ACTION }.backend.tag!!.setAttribute(ATTR_DESTINATION, AUTO_URI, "@id/fragment1")
      }
    }

    SwingUtilities.invokeAndWait {
      clearSnapshots(model)
      model.notifyListenersModelDerivedDataChanged()
      PlatformTestUtil.waitWithEventsDispatching(
        "List text was not updated after the XML changed",
        { firstCellTexts(ui).containsAll(listOf("arg1: integer (8)", "fragment1 (action1)")) },
        10,
      )
      assertNoLocksDuringPaint(ui)
    }
  }

  private fun assertNoLocksDuringPaint(ui: FakeUi) {
    val violations = mutableListOf<Throwable>()
    ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
      ui.render()
    }
    assertThat(violations).isEmpty()
  }

  private fun firstCellTexts(ui: FakeUi): List<String> =
    ui.findAllComponents(ComponentList::class.java).filter { it.list.model.size > 0 }.map { firstCellText(it) }

  private fun createFakeUi(content: NavPropertiesPanelToolContent): FakeUi {
    val image = BufferedImage(400, 2000, BufferedImage.TYPE_INT_ARGB)
    val createdGraphics = mutableListOf<Graphics>()
    Disposer.register(projectRule.testRootDisposable) { createdGraphics.forEach { it.dispose() } }
    val container =
      object : JPanel(BorderLayout()) {
        override fun getGraphics(): Graphics = image.createGraphics().also { createdGraphics.add(it) }
      }
    container.add(content.component, BorderLayout.CENTER)
    container.setSize(400, 2000)
    return FakeUi(container, parentDisposable = projectRule.testRootDisposable)
  }

  private fun firstCellText(componentList: ComponentList): String {
    val list = componentList.list
    val renderer = list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(0), 0, false, false)
    return (renderer as NavListCellRenderer).getCharSequence(false).toString()
  }

  private fun clearSnapshots(model: NlModel) {
    model.treeReader.components.forEach(::clearSnapshots)
  }

  private fun clearSnapshots(component: NlComponent) {
    component.snapshot = null
    component.children.forEach(::clearSnapshots)
  }
}
