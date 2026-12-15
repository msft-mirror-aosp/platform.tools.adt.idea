/*
 * Copyright (C) 2019 The Android Open Source Project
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

import com.android.SdkConstants.TAG_ACTION
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.naveditor.NavModelBuilderUtil.navigation
import com.android.tools.idea.naveditor.NavTestCase
import com.android.tools.idea.naveditor.model.actionDestinationId
import com.android.tools.idea.naveditor.model.argumentName
import com.android.tools.idea.naveditor.property.inspector.ActionListInspectorBuilder
import com.android.tools.idea.naveditor.property.inspector.ArgumentInspectorBuilder
import com.android.tools.idea.naveditor.property.inspector.ComponentListInspectorBuilder
import com.android.tools.idea.naveditor.property.inspector.DeepLinkInspectorBuilder
import com.android.tools.idea.naveditor.property.ui.ComponentList
import com.android.tools.idea.naveditor.property.ui.NavListCellRenderer
import com.android.tools.idea.naveditor.property.ui.NavListCellText
import com.android.tools.idea.naveditor.scene.decorator.HIGHLIGHTED_CLIENT_PROPERTY
import com.android.tools.idea.uibuilder.property.NlPropertiesModel
import com.android.tools.idea.uibuilder.property.NlPropertiesProvider
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.property.panel.api.InspectorBuilder
import com.android.tools.property.panel.impl.model.util.FakeInspectorPanel
import com.android.tools.property.panel.impl.model.util.FakeLineType
import com.intellij.openapi.command.WriteCommandAction
import icons.StudioIcons
import java.awt.event.FocusEvent
import java.awt.event.MouseEvent
import javax.swing.ListModel

class ComponentListInspectorBuilderTest : NavTestCase() {
  fun testActionListInspectorBuilder() {
    val model =
      model("nav.xml") {
        navigation("root", startDestination = "fragment1") {
          fragment("fragment1") {
            action("action2", destination = "activity1")
            action("action3", destination = "fragment1")
            action("action1", destination = "fragment2")
          }
          fragment("fragment2")
          activity("activity1")
        }
      }

    val fragment1 = model.treeReader.find("fragment1")!!
    val expected = arrayOf("action2", "action3", "action1").mapNotNull { model.treeReader.find(it) }
    val propertiesModel = NlPropertiesModel(myRootDisposable, myFacet)
    verifyPanel(fragment1, propertiesModel, ActionListInspectorBuilder(propertiesModel), expected)
  }

  fun testArgumentInspectorBuilder() {
    val model =
      model("nav.xml") {
        navigation("root", startDestination = "fragment1") {
          fragment("fragment1") {
            argument("argument2")
            argument("argument3")
            argument("argument1")
          }
        }
      }

    val fragment1 = model.treeReader.find("fragment1")!!
    val expected = arrayOf("argument2", "argument3", "argument1").map { name -> fragment1.children.first { it.argumentName == name } }
    val propertiesModel = NlPropertiesModel(myRootDisposable, myFacet)
    verifyPanel(fragment1, propertiesModel, ArgumentInspectorBuilder(), expected)
  }

  fun testArgumentInspectorBuilderForNavigationRoot() {
    val model =
      model("nav.xml") {
        navigation("root", startDestination = "fragment1") {
          argument("argumentRoot")
          fragment("fragment1") {
            argument("argument2")
            argument("argument3")
            argument("argument1")
          }
        }
      }

    val navRoot = model.treeReader.find("root")!!
    val expected = arrayOf("argumentRoot").map { name -> navRoot.children.first { it.argumentName == name } }
    val propertiesModel = NlPropertiesModel(myRootDisposable, myFacet)
    verifyPanel(navRoot, propertiesModel, ArgumentInspectorBuilder(), expected)
  }

  fun testDeepLinkInspectorBuilder() {
    val model =
      model("nav.xml") {
        navigation("root", startDestination = "fragment1") {
          fragment("fragment1") {
            deeplink("deepLink2", "www.bar.com", true)
            deeplink("deepLink3", "www.baz.com", true)
            deeplink("deepLink1", "www.foo.com", true)
          }
        }
      }

    val fragment1 = model.treeReader.find("fragment1")!!
    val expected = arrayOf("deepLink2", "deepLink3", "deepLink1").mapNotNull { model.treeReader.find(it) }
    val propertiesModel = NlPropertiesModel(myRootDisposable, myFacet)
    verifyPanel(fragment1, propertiesModel, DeepLinkInspectorBuilder(), expected)
  }

  private fun verifyPanel(
    component: NlComponent,
    propertiesModel: NlPropertiesModel,
    builder: InspectorBuilder<NlPropertyItem>,
    expected: List<NlComponent>,
  ) {
    val provider = NlPropertiesProvider(myFacet)
    val propertiesTable = provider.getProperties(propertiesModel, listOf(component))
    val panel = FakeInspectorPanel()

    builder.attachToInspector(panel, propertiesTable)
    assertEquals(2, panel.lines.size)
    assertEquals(FakeLineType.TITLE, panel.lines[0].type)
    assertEquals(FakeLineType.PANEL, panel.lines[1].type)
    assertInstanceOf(panel.lines[1].component, ComponentList::class.java)
    val componentList = panel.lines[1].component as ComponentList

    val tableModel = componentList.list.model
    assertEquals(tableModel.size, expected.size)

    for ((i, expectedElement) in expected.withIndex()) {
      assertEquals(expectedElement, tableModel.getElementAt(i))
    }
  }

  fun testSelectionHighlighted() {
    val model =
      model("nav.xml") {
        navigation("root", startDestination = "fragment1") {
          fragment("fragment1") {
            action("action1", destination = "fragment2")
            action("action2", destination = "activity1")
            action("action3", destination = "fragment1")
          }
        }
      }

    val fragment1 = model.treeReader.find("fragment1")!!

    val propertiesModel = NlPropertiesModel(myRootDisposable, myFacet)
    val provider = NlPropertiesProvider(myFacet)
    val propertiesTable = provider.getProperties(propertiesModel, listOf(fragment1))
    val panel = FakeInspectorPanel()
    val builder = ActionListInspectorBuilder(propertiesModel)
    builder.attachToInspector(panel, propertiesTable)

    val componentList = panel.lines[1].component as ComponentList
    val list = componentList.list
    val listModel = list.model

    list.selectedIndex = 0
    verifyClientProperties(listModel, true, false, false)

    list.selectedIndices = intArrayOf(1, 2)
    verifyClientProperties(listModel, false, true, true)

    list.focusListeners.forEach { it.focusLost(FocusEvent(list, FocusEvent.FOCUS_LOST)) }
    verifyClientProperties(listModel, false, false, false)
  }

  fun testUpdates() {
    val model =
      model("nav.xml") {
        navigation("root", startDestination = "fragment1") {
          fragment("fragment1") {
            action("action1", destination = "fragment1")
            action("action2", destination = "fragment1")
            action("action3", destination = "fragment1")
          }
        }
      }

    val fragment1 = model.treeReader.find("fragment1")!!

    val propertiesModel = NlPropertiesModel(myRootDisposable, myFacet)
    val provider = NlPropertiesProvider(myFacet)
    val propertiesTable = provider.getProperties(propertiesModel, listOf(fragment1))
    val panel = FakeInspectorPanel()
    val builder = ActionListInspectorBuilder(propertiesModel)
    builder.attachToInspector(panel, propertiesTable)

    val lineModel = panel.lines[1]
    val componentList = lineModel.component as ComponentList
    val listModel = componentList.list.model
    assertEquals(3, listModel.size)

    fragment1.model.treeWriter.delete(listOf(fragment1.children[0]))
    lineModel.refresh()
    assertEquals(2, listModel.size)
  }

  fun testCellTextUpdatedAfterEdit() {
    val model =
      model("nav.xml") {
        navigation("root", startDestination = "fragment1") {
          fragment("fragment1") { action("action1", destination = "fragment1") }
          fragment("fragment2")
        }
      }
    val fragment1 = model.treeReader.find("fragment1")!!
    val builder = TestActionListBuilder(edit = { it.actionDestinationId = "fragment2" })
    val panel = attach(fragment1, builder)
    val componentList = panel.lines[1].component as ComponentList
    val list = componentList.list
    list.selectedIndex = 0
    assertEquals("fragment1 (action1)", firstCellText(componentList))

    val doubleClick = MouseEvent(list, MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, 2, false)
    list.mouseListeners.forEach { it.mouseClicked(doubleClick) }

    assertEquals(1, builder.editCount)
    assertEquals("fragment2 (action1)", firstCellText(componentList))
  }

  fun testRefreshDescribesEachItemOnce() {
    val model =
      model("nav.xml") {
        navigation("root", startDestination = "fragment1") {
          fragment("fragment1") {
            action("action1", destination = "fragment1")
            action("action2", destination = "fragment1")
            action("action3", destination = "fragment1")
            action("action4", destination = "fragment1")
          }
        }
      }
    val fragment1 = model.treeReader.find("fragment1")!!
    val builder = TestActionListBuilder()
    val panel = attach(fragment1, builder)
    val lineModel = panel.lines[1]
    val renderer = builder.renderers.single()
    assertEquals(4, renderer.describeCount)

    lineModel.refresh()

    assertEquals(8, renderer.describeCount)
  }

  private fun attach(component: NlComponent, builder: InspectorBuilder<NlPropertyItem>): FakeInspectorPanel {
    val propertiesModel = NlPropertiesModel(myRootDisposable, myFacet)
    val propertiesTable = NlPropertiesProvider(myFacet).getProperties(propertiesModel, listOf(component))
    val panel = FakeInspectorPanel()
    builder.attachToInspector(panel, propertiesTable)
    return panel
  }

  private fun firstCellText(componentList: ComponentList): String {
    val list = componentList.list
    val renderer = list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(0), 0, false, false)
    return (renderer as NavListCellRenderer).getCharSequence(false).toString()
  }

  /** Renders actions like ActionCellRenderer, and counts how often an item text is computed. */
  private class CountingActionCellRenderer : NavListCellRenderer(StudioIcons.NavEditor.Properties.ACTION) {
    var describeCount = 0

    override fun describe(component: NlComponent): NavListCellText {
      describeCount++
      return NavListCellText(component.actionDestinationId ?: "", component.id?.let { " ($it)" } ?: "")
    }
  }

  /** Lists the actions of a destination, and edits an action with [edit] in a write command instead of opening a dialog. */
  private class TestActionListBuilder(
    private val edit: (NlComponent) -> Unit = {},
    val renderers: MutableList<CountingActionCellRenderer> = mutableListOf(),
  ) : ComponentListInspectorBuilder(TAG_ACTION, { CountingActionCellRenderer().also { renderers.add(it) } }) {
    var editCount = 0

    override fun title(component: NlComponent) = "Actions"

    override fun onAdd(parent: NlComponent) {}

    override fun onEdit(component: NlComponent) {
      editCount++
      WriteCommandAction.runWriteCommandAction(component.model.project) { edit(component) }
    }

    override fun isApplicable(component: NlComponent) = true
  }

  private fun verifyClientProperties(model: ListModel<NlComponent>, vararg expectedValues: Boolean) {
    assertEquals(model.size, expectedValues.size)

    expectedValues.forEachIndexed { i, expected ->
      val property = model.getElementAt(i).getClientProperty(HIGHLIGHTED_CLIENT_PROPERTY)

      if (expected) {
        assertEquals(true, property)
      } else {
        assertNull(property)
      }
    }
  }
}
