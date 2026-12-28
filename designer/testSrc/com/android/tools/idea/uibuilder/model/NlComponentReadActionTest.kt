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
package com.android.tools.idea.uibuilder.model

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_LAYOUT_HEIGHT
import com.android.SdkConstants.ATTR_LAYOUT_WIDTH
import com.android.SdkConstants.VALUE_WRAP_CONTENT
import com.android.tools.idea.common.api.InsertType
import com.android.tools.idea.common.model.DnDTransferComponent
import com.android.tools.idea.common.model.DnDTransferItem
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.common.model.NlTreeWriter
import com.android.tools.idea.common.util.XmlTagUtil
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.util.MockNlComponent
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.intellij.openapi.application.ApplicationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.CommandProcessor
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.android.facet.AndroidFacet
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever

/** Tests lock-free EDT read-action safety for Layout Editor drag-and-drop model operations. */
class NlComponentReadActionTest {
  @get:Rule val projectRule = AndroidProjectRule.withSdk()

  private val project
    get() = projectRule.project

  private val fixture
    get() = projectRule.fixture

  private val facet
    get() = AndroidFacet.getInstance(fixture.module)!!

  @Test
  fun createComponentsAddsMissingLayoutAttributesWithoutWriteIntent() {
    val xmlFile = fixture.addFileToProject("res/layout/main.xml", "<LinearLayout xmlns:android=\"$ANDROID_URI\" />") as XmlFile
    val model = mockModel()

    val treeWriter =
      NlTreeWriter(
        facet = facet,
        file = { xmlFile },
        notifyModified = {},
        createComponent = { tag -> NlComponent(model, tag).also { NlComponentRegistrar.accept(it) } },
      )

    var writeActions = 0
    ApplicationManager.getApplication()
      .addApplicationListener(
        object : ApplicationListener {
          override fun writeActionStarted(action: Any) {
            writeActions++
          }
        },
        projectRule.testRootDisposable,
      )

    val cases =
      listOf(
        Triple("both missing", "<TextView />", 1),
        Triple("width missing", "<TextView android:layout_height=\"wrap_content\" />", 1),
        Triple("height missing", "<TextView android:layout_width=\"wrap_content\" />", 1),
        Triple("neither missing", "<TextView android:layout_width=\"wrap_content\" android:layout_height=\"wrap_content\" />", 0),
      )

    for ((name, xml, expectedWriteActions) in cases) {
      val item = DnDTransferItem(DnDTransferComponent("TextView", xml, 0, 0))
      var created: List<NlComponent> = emptyList()
      var actualWriteActions = -1
      runInEdtAndWait(writeIntent = false) {
        assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
        writeActions = 0
        created = treeWriter.createComponents(item, InsertType.CREATE)
        actualWriteActions = writeActions
      }
      assertWithMessage("$name write actions").that(actualWriteActions).isEqualTo(expectedWriteActions)
      assertWithMessage(name).that(created).hasSize(1)
      runReadActionBlocking {
        val tag = created.single().tag!!
        assertWithMessage("$name width").that(tag.getAttributeValue("android:$ATTR_LAYOUT_WIDTH")).isEqualTo(VALUE_WRAP_CONTENT)
        assertWithMessage("$name height").that(tag.getAttributeValue("android:$ATTR_LAYOUT_HEIGHT")).isEqualTo(VALUE_WRAP_CONTENT)
      }
    }
  }

  @Test
  fun createComponentWithParentAddsMissingLayoutAttributesWithoutWriteIntent() {
    val xmlFile = fixture.addFileToProject("res/layout/main_with_parent.xml", "<FrameLayout xmlns:android=\"$ANDROID_URI\" />") as XmlFile
    val model = mockModel()
    val parentComponent = runReadActionBlocking { NlComponent(model, xmlFile.rootTag!!) }.also { NlComponentRegistrar.accept(it) }

    val treeWriter =
      NlTreeWriter(
        facet = facet,
        file = { xmlFile },
        notifyModified = {},
        createComponent = { tag -> NlComponent(model, tag).also { NlComponentRegistrar.accept(it) } },
      )

    val cases =
      listOf(
        "both missing" to "<TextView />",
        "width missing" to "<TextView android:layout_height=\"wrap_content\" />",
        "height missing" to "<TextView android:layout_width=\"wrap_content\" />",
      )

    for ((name, xml) in cases) {
      val tag = runReadActionBlocking { XmlTagUtil.createTag(project, xml) }
      var created: NlComponent? = null
      runInEdtAndWait(writeIntent = false) {
        CommandProcessor.getInstance()
          .executeCommand(
            project,
            {
              assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
              created = treeWriter.createComponent(tag, parentComponent, null, InsertType.CREATE)
            },
            "Add Component",
            null,
          )
      }
      assertWithMessage(name).that(created).isNotNull()
      runReadActionBlocking {
        val addedTag = created!!.tag!!
        assertWithMessage("$name width").that(addedTag.getAttributeValue(ATTR_LAYOUT_WIDTH, ANDROID_URI)).isEqualTo(VALUE_WRAP_CONTENT)
        assertWithMessage("$name height").that(addedTag.getAttributeValue(ATTR_LAYOUT_HEIGHT, ANDROID_URI)).isEqualTo(VALUE_WRAP_CONTENT)
      }
    }
  }

  @Test
  fun getDependenciesDoesNotReadTagNameWithoutReadAction() {
    val tag = mock(XmlTag::class.java)
    whenever(tag.name).thenAnswer {
      ApplicationManager.getApplication().assertReadAccessAllowed()
      "TextView"
    }
    val model = mockModel()
    val component = runReadActionBlocking { MockNlComponent.create(model, tag) }

    runInEdtAndWait(writeIntent = false) {
      assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
      assertThat(component.dependencies).isEmpty()
    }
  }

  @Test
  fun isRootAcquiresReadActionForTagParent() {
    val tag = mock(XmlTag::class.java)
    whenever(tag.name).thenReturn("TextView")
    whenever(tag.parent).thenAnswer {
      ApplicationManager.getApplication().assertReadAccessAllowed()
      null
    }
    val model = mockModel()
    val component = runReadActionBlocking { MockNlComponent.create(model, tag) }

    runInEdtAndWait(writeIntent = false) {
      assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
      assertThat(component.isRoot).isTrue()
    }
  }

  private fun mockModel(): NlModel {
    val model = mock(NlModel::class.java)
    whenever(model.project).thenReturn(project)
    whenever(model.module).thenReturn(fixture.module)
    whenever(model.facet).thenReturn(facet)
    return model
  }
}
