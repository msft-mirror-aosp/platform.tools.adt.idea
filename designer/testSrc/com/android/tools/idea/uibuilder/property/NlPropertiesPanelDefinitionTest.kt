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
package com.android.tools.idea.uibuilder.property

import com.android.AndroidXConstants
import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_HINT
import com.android.SdkConstants.ATTR_LAYOUT_TOP_TO_TOP_OF
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.ATTR_TEXT_COLOR
import com.android.SdkConstants.ATTR_VISIBILITY
import com.android.SdkConstants.BUTTON
import com.android.SdkConstants.SHERPA_URI
import com.android.SdkConstants.TEXT_VIEW
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.workbench.AutoHide
import com.android.tools.adtui.workbench.Side
import com.android.tools.adtui.workbench.Split
import com.android.tools.idea.rendering.RenderTestRule
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.Dependencies
import com.android.tools.idea.testing.addManifest
import com.android.tools.idea.uibuilder.NlModelBuilderUtil.model
import com.android.tools.idea.uibuilder.handlers.constraint.WidgetConstraintSection
import com.android.tools.idea.uibuilder.property.testutils.ComponentUtil.component
import com.android.tools.property.panel.impl.ui.CollapsibleLabelPanel
import com.android.tools.property.ptable.impl.PTableImpl
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.ui.ColorIcon
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Graphics
import java.awt.image.BufferedImage
import javax.swing.JPanel
import javax.swing.SwingUtilities
import org.jetbrains.android.facet.AndroidFacet
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/** End-to-end UI tests for [NlPropertiesPanelDefinition] and [NlPropertiesPanelToolContent]. */
class NlPropertiesPanelDefinitionTest {
  private val projectRule = AndroidProjectRule.withSdk()

  @get:Rule val chain = RuleChain.outerRule(projectRule).around(RenderTestRule())!!

  @Test
  fun testPaintDoesNotAcquireReadLock() {
    addManifest(projectRule.fixture)
    Dependencies.add(projectRule.fixture, "constraint")
    projectRule.fixture.addFileToProject(
      "res/values/strings.xml",
      """
      <resources>
        <string name="hello">Hello</string>
      </resources>
      """
        .trimIndent(),
    )
    projectRule.fixture.addFileToProject(
      "res/values/colors.xml",
      """
      <resources>
        <color name="accent">#00FF00</color>
      </resources>
      """
        .trimIndent(),
    )

    val nlModel =
      model(
          projectRule,
          "layout",
          "constraint.xml",
          component(AndroidXConstants.CONSTRAINT_LAYOUT.newName())
            .withBounds(0, 0, 1000, 1000)
            .id("@+id/constraint")
            .matchParentWidth()
            .matchParentHeight()
            .children(
              component(TEXT_VIEW)
                .withBounds(100, 100, 200, 100)
                .id("@+id/textView")
                .width("100dp")
                .height("50dp")
                .withAttribute(ANDROID_URI, ATTR_TEXT, "@string/hello")
                .withAttribute(ANDROID_URI, ATTR_TEXT_COLOR, "@color/accent")
                .withAttribute(ANDROID_URI, ATTR_VISIBILITY, "visible")
                .withAttribute(SHERPA_URI, ATTR_LAYOUT_TOP_TO_TOP_OF, "parent"),
              component(BUTTON)
                .withBounds(100, 250, 200, 100)
                .id("@+id/button")
                .width("100dp")
                .height("50dp")
                .withAttribute(ANDROID_URI, ATTR_TEXT, "Click"),
            ),
        )
        .build()

    val textView = nlModel.treeReader.find("textView")!!
    lateinit var content: NlPropertiesPanelToolContent
    lateinit var ui: FakeUi
    lateinit var tables: List<PTableImpl>

    SwingUtilities.invokeAndWait {
      val facet = AndroidFacet.getInstance(projectRule.module)!!
      val definition = NlPropertiesPanelDefinition(facet, Side.RIGHT, Split.TOP, AutoHide.DOCKED)
      content = definition.factory.apply(projectRule.testRootDisposable) as NlPropertiesPanelToolContent
      nlModel.surface.selectionModel.setSelection(listOf(textView))
      content.setToolContext(nlModel.surface)

      PlatformTestUtil.waitWithEventsDispatching("Properties were not loaded", { content.isInspectorSectionsActive }, 10)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

      val image = BufferedImage(400, 4000, BufferedImage.TYPE_INT_ARGB)
      val createdGraphics = mutableListOf<Graphics>()
      Disposer.register(projectRule.testRootDisposable) { createdGraphics.forEach { it.dispose() } }
      val container =
        object : JPanel(BorderLayout()) {
          override fun getGraphics(): Graphics = image.createGraphics().also { createdGraphics.add(it) }
        }
      container.add(content.component, BorderLayout.CENTER)
      container.setSize(400, 4000)
      ui = FakeUi(container, parentDisposable = projectRule.testRootDisposable)
      // Expand all collapsible sections so Declared, Layout, Common, Transforms, and All Attributes are painted.
      ui.findAllComponents(CollapsibleLabelPanel::class.java).forEach { if (it.model.expandable) it.model.expanded = true }
      ui.layout()

      val constraintSections = ui.findAllComponents(WidgetConstraintSection::class.java)
      tables = ui.findAllComponents(PTableImpl::class.java)
      assertThat(constraintSections.any { it.isVisible && it.width > 0 && it.height > 0 }).isTrue()
      assertThat(tables.any { it.rowCount > 0 && it.isVisible && it.width > 0 && it.height > 0 }).isTrue()
      assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()

      // Simulate painting before Layoutlib has attached a TagSnapshot (or after snapshot is cleared).
      textView.snapshot = null

      val violations = mutableListOf<Throwable>()
      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
        ui.render()
      }
      assertThat(violations).isEmpty()

      // Toggle "Show Resolved Values" on -> off -> on and verify painting uses cached resolved values and color icons without read locks.
      val allTable = tables.maxBy { it.rowCount }
      val textProperty = allTable.tableModel.items.single { it.name == ATTR_TEXT } as NlPropertyItem
      val textColorProperty = allTable.tableModel.items.single { it.name == ATTR_TEXT_COLOR } as NlPropertyItem
      PlatformTestUtil.waitWithEventsDispatching("ResourceResolver was not loaded", { textProperty.model.resolver != null }, 10)
      textProperty.model.showResolvedValues = true
      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
        ui.render()
      }
      assertThat(violations).isEmpty()

      PlatformTestUtil.waitWithEventsDispatching(
        "Resolved value and swatch icon did not refresh",
        { textProperty.value == "Hello" && textProperty.model.lastValueRefresh?.isDone != false },
        10,
      )
      assertThat(textProperty.rawValue).isEqualTo("@string/hello")
      assertThat(textColorProperty.value).isEqualTo("#00FF00")
      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
        assertThat(textProperty.resolvedValue).isEqualTo("Hello")
        assertThat(textColorProperty.colorButton?.actionIcon).isEqualTo(ColorIcon(16, Color(0x00FF00)))
        ui.render()
      }
      assertThat(violations).isEmpty()

      textProperty.model.showResolvedValues = false
      assertThat(textProperty.value).isEqualTo("@string/hello")
      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
        ui.render()
      }
      assertThat(violations).isEmpty()

      textProperty.model.showResolvedValues = true
      PlatformTestUtil.waitWithEventsDispatching("Resolved value did not refresh again", { textProperty.value == "Hello" }, 10)
      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
        ui.render()
      }
      assertThat(violations).isEmpty()
      textProperty.model.showResolvedValues = false
    }

    // Modify PSI directly (including adding a previously unset attribute) and verify painting
    // still acquires no read lock and refreshes the cached values asynchronously.
    ApplicationManager.getApplication().invokeAndWait {
      WriteCommandAction.runWriteCommandAction(projectRule.project) {
        textView.backend.tag?.setAttribute(ATTR_TEXT, ANDROID_URI, "Updated")
        textView.backend.tag?.setAttribute(ATTR_HINT, ANDROID_URI, "NewHint")
      }
    }

    SwingUtilities.invokeAndWait {
      textView.snapshot = null
      assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()

      val violations = mutableListOf<Throwable>()
      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
        ui.render()
      }
      assertThat(violations).isEmpty()

      val allTable = tables.maxBy { it.rowCount }
      PlatformTestUtil.waitWithEventsDispatching(
        "Cached property values did not refresh after PSI update",
        {
          allTable.tableModel.items.find { it.name == ATTR_TEXT }?.value == "Updated" &&
            allTable.tableModel.items.find { it.name == ATTR_HINT }?.value == "NewHint"
        },
        10,
      )

      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
        ui.render()
      }
      assertThat(violations).isEmpty()

      // Switch selection to another component and paint with both components' snapshots cleared
      // so cached table cell renderers cannot read the previously selected component's PSI.
      val button = nlModel.treeReader.find("button")!!
      nlModel.surface.selectionModel.setSelection(listOf(button))
      PlatformTestUtil.waitWithEventsDispatching(
        "Properties did not switch to button",
        {
          ui
            .findAllComponents(PTableImpl::class.java)
            .maxByOrNull { it.rowCount }
            ?.tableModel
            ?.items
            ?.find { it.name == ATTR_TEXT }
            ?.value == "Click"
        },
        10,
      )
      ui.findAllComponents(CollapsibleLabelPanel::class.java).forEach { if (it.model.expandable) it.model.expanded = true }
      ui.layout()
      textView.snapshot = null
      button.snapshot = null

      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
        ui.render()
      }
      assertThat(violations).isEmpty()

      // Clearing the tool context clears the property value cache; painting one more frame must still not
      // acquire a read lock on the EDT.
      content.setToolContext(null)
      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("Locks are not allowed during paint", { violations.add(it) }) {
        ui.render()
      }
      assertThat(violations).isEmpty()
    }
  }
}
