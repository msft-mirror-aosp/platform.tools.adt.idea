/*
 * Copyright (C) 2018 The Android Open Source Project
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

import com.android.SdkConstants
import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_CONTEXT
import com.android.SdkConstants.ATTR_GRAVITY
import com.android.SdkConstants.ATTR_ID
import com.android.SdkConstants.ATTR_INPUT_TYPE
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.ATTR_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_TEXT_COLOR
import com.android.SdkConstants.BUTTON
import com.android.SdkConstants.EDIT_TEXT
import com.android.SdkConstants.IMAGE_VIEW
import com.android.SdkConstants.LINEAR_LAYOUT
import com.android.SdkConstants.TEXT_VIEW
import com.android.SdkConstants.TOOLS_URI
import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.ide.common.rendering.api.ResourceReference
import com.android.testutils.waitForCondition
import com.android.tools.adtui.model.stdui.EDITOR_NO_ERROR
import com.android.tools.adtui.model.stdui.EditingErrorCategory
import com.android.tools.adtui.stdui.CommonTextField
import com.android.tools.adtui.swing.FakeKeyboardFocusManager
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.common.SyncNlModel
import com.android.tools.idea.common.lint.AttributeKey
import com.android.tools.idea.common.lint.LintAnnotationsModel
import com.android.tools.idea.common.model.ChangeType
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.rendering.RenderTestRule
import com.android.tools.idea.res.ResourceNotificationManager
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.NlModelBuilderUtil.model
import com.android.tools.idea.uibuilder.property.testutils.ComponentUtil.component
import com.android.tools.idea.uibuilder.scene.SyncLayoutlibSceneManager
import com.android.tools.lint.detector.api.Incident
import com.android.tools.property.panel.api.PropertiesModel
import com.android.tools.property.panel.api.PropertiesModelListener
import com.android.tools.property.panel.impl.model.TextFieldPropertyEditorModel
import com.google.common.collect.ImmutableList
import com.google.common.collect.ImmutableSet
import com.google.common.truth.Truth.assertThat
import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.update.MergingUpdateQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableSharedFlow
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.android.resourceManagers.ModuleResourceManagers
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.mockito.Mockito.atLeast
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.whenever

@RunsInEdt
class NlPropertiesModelTest {
  private val projectRule = AndroidProjectRule.withSdk()

  @get:Rule val chain = RuleChain.outerRule(projectRule).around(RenderTestRule()).around(EdtRule())!!

  @Test
  fun testPropertiesGeneratedEventWhenDesignSurfaceIsHookedUp() {
    // setup
    @Suppress("UNCHECKED_CAST") val listener = mock(PropertiesModelListener::class.java) as PropertiesModelListener<NlPropertyItem>
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    model.addListener(listener)

    // test
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)
    verify(listener).propertiesGenerated(model)
  }

  @Test
  fun testPropertiesGeneratedEventWhenSwitchingDesignSurface() {
    // setup
    @Suppress("UNCHECKED_CAST") val listener = mock(PropertiesModelListener::class.java) as PropertiesModelListener<NlPropertyItem>
    val model = createModel()
    val nlModelA = createNlModel(IMAGE_VIEW)
    val nlModelB = createNlModel(TEXT_VIEW)
    val textView = nlModelB.treeReader.find(TEXT_VIEW)!!
    nlModelB.surface.selectionModel.setSelection(listOf(textView))
    model.surface = nlModelA.surface
    waitUntilLastSelectionUpdateCompleted(model)
    model.addListener(listener)

    // test
    model.surface = nlModelB.surface
    waitUntilLastSelectionUpdateCompleted(model)
    verify(listener).propertiesGenerated(model)
    assertThat(model.properties[ANDROID_URI, ATTR_TEXT].components[0].model).isEqualTo(nlModelB)
  }

  @Test
  fun testPropertiesGeneratedEventAfterSelectionChange() {
    // setup
    @Suppress("UNCHECKED_CAST") val listener = TimingPropertiesModelListener()
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)
    model.addListener(listener)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!

    // test
    nlModel.surface.selectionModel.setSelection(listOf(textView))
    model.firePropertyValueChangeIfNeeded()
    waitUntilLastSelectionUpdateCompleted(model)
    assertThat(listener.wasValuePropertyGeneratedCalledBeforeValueChanged).isTrue()
  }

  @Test
  fun testPropertiesGeneratedEventBeforeValueChangedEventAfterSelectionChange() {
    // setup
    @Suppress("UNCHECKED_CAST") val listener = mock(PropertiesModelListener::class.java) as PropertiesModelListener<NlPropertyItem>
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)
    model.addListener(listener)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!

    // test
    nlModel.surface.selectionModel.setSelection(listOf(textView))
    waitUntilLastSelectionUpdateCompleted(model)
    verify(listener).propertiesGenerated(model)
  }

  @Test
  fun testPropertyValuesChangedEventAfterModelChange() {
    // setup
    @Suppress("UNCHECKED_CAST") val listener = mock(PropertiesModelListener::class.java) as PropertiesModelListener<NlPropertyItem>
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)
    nlModel.surface.selectionModel.setSelection(listOf(textView))
    waitUntilLastSelectionUpdateCompleted(model)
    waitForResolverAndRefresh(model)
    model.addListener(listener)

    (nlModel.surface.getSceneManager(nlModel) as SyncLayoutlibSceneManager).simulateResourceChanged(
      ImmutableSet.of(ResourceNotificationManager.Reason.EDIT)
    )
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    verify(listener, atLeast(1)).propertyValuesChanged(model)
  }

  @Test
  fun testPropertyValuesChangedEventAfterLiveModelChange() {
    // setup
    @Suppress("UNCHECKED_CAST") val listener = mock(PropertiesModelListener::class.java) as PropertiesModelListener<NlPropertyItem>
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)

    nlModel.surface.selectionModel.setSelection(listOf(textView))
    waitUntilLastSelectionUpdateCompleted(model)
    waitForResolverAndRefresh(model)
    model.addListener(listener)

    nlModel.notifyLiveUpdate()
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    verify(listener, atLeast(1)).propertyValuesChanged(model)
  }

  @Test
  fun testPropertyValuesChangedEventAfterLiveComponentChange() {
    // setup
    @Suppress("UNCHECKED_CAST") val listener = mock(PropertiesModelListener::class.java) as PropertiesModelListener<NlPropertyItem>
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)
    nlModel.surface.selectionModel.setSelection(listOf(textView))
    waitUntilLastSelectionUpdateCompleted(model)
    waitForResolverAndRefresh(model)
    model.addListener(listener)

    textView.fireLiveChangeEvent()
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    verify(listener).propertyValuesChanged(model)
  }

  @Test
  fun testAccessToDefaultPropertiesViaModel() {
    // setup
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    val view = nlModel.surface.focusedSceneView!!
    val manager = view.sceneManager as SyncLayoutlibSceneManager
    val property = NlPropertyItem(ANDROID_URI, ATTR_TEXT_APPEARANCE, NlPropertyType.STYLE, null, "", "", model, listOf(textView))
    manager.putDefaultPropertyValue(textView, ResourceNamespace.ANDROID, ATTR_TEXT_APPEARANCE, "?attr/textAppearanceSmall")
    model.surface = nlModel.surface
    model.setResolver(nlModel.configuration.resourceResolver)
    waitUntilLastSelectionUpdateCompleted(model)
    nlModel.surface.selectionModel.setSelection(listOf(textView))
    waitUntilLastSelectionUpdateCompleted(model)

    // test
    assertThat(model.provideDefaultValue(property)).isEqualTo("@android:style/TextAppearance.Small")
  }

  @Test
  fun testPropertyValuesChangesAfterRendering() {
    // setup
    @Suppress("UNCHECKED_CAST") val listener = mock(PropertiesModelListener::class.java) as PropertiesModelListener<NlPropertyItem>
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    val view = nlModel.surface.focusedSceneView!!
    val manager = view.sceneManager as SyncLayoutlibSceneManager
    val property = NlPropertyItem(ANDROID_URI, ATTR_TEXT_APPEARANCE, NlPropertyType.STYLE, null, "", "", model, listOf(textView))
    manager.putDefaultPropertyValue(textView, ResourceNamespace.ANDROID, ATTR_TEXT_APPEARANCE, "?attr/textAppearanceSmall")
    model.surface = nlModel.surface
    model.setResolver(nlModel.configuration.resourceResolver)
    waitUntilLastSelectionUpdateCompleted(model)
    nlModel.surface.selectionModel.setSelection(listOf(textView))
    waitUntilLastSelectionUpdateCompleted(model)
    waitForValueRefresh(model)
    assertThat(model.provideDefaultValue(property)).isEqualTo("@android:style/TextAppearance.Small")
    model.addListener(listener)

    // Value changed should not be reported if the default values are unchanged
    manager.requestRender()
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    verify(listener, never()).propertyValuesChanged(model)

    // Value changed notification is expected since the default values have changed
    manager.putDefaultPropertyValue(textView, ResourceNamespace.ANDROID, ATTR_TEXT_APPEARANCE, "@android:style/TextAppearance.Large")
    manager.requestRender()
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    verify(listener).propertyValuesChanged(model)
  }

  @Test
  fun testListenersAreConcurrentModificationSafe() {
    // Make sure that ConcurrentModificationException is NOT generated from the code below:
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)
    nlModel.surface.selectionModel.setSelection(listOf(textView))
    waitUntilLastSelectionUpdateCompleted(model)

    val listener = RecursiveValueChangedListener()
    model.addListener(listener)
    model.firePropertiesGenerated()
    model.firePropertyValueChangeIfNeeded()
    assertThat(listener.called).isEqualTo(2)
  }

  @Test
  fun testDoNotUpdateWhenOnlySecondarySelectionIsChanged() {
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW, BUTTON)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    val button = nlModel.treeReader.find(BUTTON)!!
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)

    nlModel.surface.selectionModel.setSelection(listOf(textView))
    waitUntilLastSelectionUpdateCompleted(model)

    val lastUpdateCount = model.updateCount

    nlModel.surface.selectionModel.setSecondarySelection(textView, null)
    waitUntilLastSelectionUpdateCompleted(model)
    assertThat(model.updateCount).isEqualTo(lastUpdateCount)

    nlModel.surface.selectionModel.setSecondarySelection(textView, null)
    waitUntilLastSelectionUpdateCompleted(model)
    assertThat(model.updateCount).isEqualTo(lastUpdateCount)

    nlModel.surface.selectionModel.setSecondarySelection(textView, Any())
    waitUntilLastSelectionUpdateCompleted(model)
    assertThat(model.updateCount).isEqualTo(lastUpdateCount)

    nlModel.surface.selectionModel.setSecondarySelection(textView, Any())
    waitUntilLastSelectionUpdateCompleted(model)
    assertThat(model.updateCount).isEqualTo(lastUpdateCount)

    nlModel.surface.selectionModel.setSecondarySelection(textView, null)
    waitUntilLastSelectionUpdateCompleted(model)
    assertThat(model.updateCount).isEqualTo(lastUpdateCount)

    nlModel.surface.selectionModel.setSecondarySelection(button, null)
    waitUntilLastSelectionUpdateCompleted(model)
    assertThat(model.updateCount).isNotEqualTo(lastUpdateCount)

    nlModel.surface.selectionModel.setSecondarySelection(textView, Any())
    waitUntilLastSelectionUpdateCompleted(model)
    assertThat(model.updateCount).isNotEqualTo(lastUpdateCount)
  }

  /**
   * Regression test for b/247726011. When sharing one [MergingUpdateQueue], different [NlPropertiesModel] should still schedule one update
   * per model. When sharing a queue, the updates would be folded into the one incorrectly.
   */
  @Test
  fun testMultipleModelsSharingQueue() {
    // setup
    var generated = 0
    val listener =
      object : PropertiesModelListener<NlPropertyItem> {
        override fun propertiesGenerated(model: PropertiesModel<NlPropertyItem>) {
          generated++
        }
      }

    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val testRootDisposable = projectRule.testRootDisposable
    val queue = MergingUpdateQueue("MQ", 100, false, null, testRootDisposable)
    val model1 = NlPropertiesModel(testRootDisposable, facet, queue)
    val model2 = NlPropertiesModel(testRootDisposable, facet, queue)
    val nlModel = createNlModel(TEXT_VIEW)
    model1.addListener(listener)
    model2.addListener(listener)

    // test
    model1.surface = nlModel.surface
    model2.surface = nlModel.surface
    queue.resume()
    waitUntilLastSelectionUpdateCompleted(model1)
    waitUntilLastSelectionUpdateCompleted(model2)
    assertThat(generated).isEqualTo(2)
  }

  @Test
  fun testFlagPropertyResolvedValueAndTooltipOnEdt() {
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    WriteCommandAction.runWriteCommandAction(projectRule.project) {
      textView.backend.tag!!.setAttribute(ATTR_GRAVITY, ANDROID_URI, "center")
    }
    selectAndWait(model, nlModel, textView)

    val gravity = model.properties[ANDROID_URI, ATTR_GRAVITY] as NlFlagsPropertyItem
    val centerFlag = gravity.flag("center")
    assertThat(centerFlag.rawValue).isEqualTo("true")
    assertThat(centerFlag.resolvedValue).isEqualTo("true")
    assertThat(centerFlag.tooltipForValue).isEmpty()
  }

  @Test
  fun testEditWhileShowingResolvedValuesUpdatesWithoutStaleResolvedValue() {
    projectRule.fixture.addFileToProject(
      "res/values/strings.xml",
      """
      <resources>
        <string name="hello">Hello</string>
        <string name="world">World</string>
      </resources>
      """
        .trimIndent(),
    )
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    WriteCommandAction.runWriteCommandAction(projectRule.project) {
      textView.backend.tag!!.setAttribute(ATTR_TEXT, ANDROID_URI, "@string/hello")
    }
    selectAndWait(model, nlModel, textView)
    model.setResolver(nlModel.configuration.resourceResolver)
    model.showResolvedValues = true
    val text = model.properties[ANDROID_URI, ATTR_TEXT]
    PlatformTestUtil.waitWithEventsDispatching("Resolved value did not load", { text.value == "Hello" }, 10)

    text.value = "@string/world"
    // Before the write and refresh finish, the stale resolved value "Hello" must not be shown.
    assertThat(text.value).isEqualTo("@string/world")

    waitForValueRefresh(model)
    assertThat(text.rawValue).isEqualTo("@string/world")
    assertThat(text.value).isEqualTo("World")
  }

  @Test
  fun testEditIsShownBeforeAndAfterTheXmlIsWritten() {
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    selectAndWait(model, nlModel, textView)
    val text = model.properties.getOrNull(ANDROID_URI, ATTR_TEXT)!!

    text.value = "Edited"
    // The XML is written later; the panel shows the new value right away.
    assertThat(readXmlText(textView)).isNull()
    assertThat(text.value).isEqualTo("Edited")

    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    waitForValueRefresh(model)
    assertThat(readXmlText(textView)).isEqualTo("Edited")
    assertThat(text.value).isEqualTo("Edited")
  }

  @Test
  fun testXmlEditIsReadOnBackgroundThreadAndReachesTheCacheAfterRefresh() {
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    selectAndWait(model, nlModel, textView)
    val text = model.properties.getOrNull(ANDROID_URI, ATTR_TEXT)!!

    WriteCommandAction.runWriteCommandAction(projectRule.project) { textView.backend.tag!!.setAttribute(ATTR_TEXT, ANDROID_URI, "FromXml") }

    // Background threads read live component values directly (which fall back to XML when there is no render snapshot).
    assertThat(ApplicationManager.getApplication().executeOnPooledThread<String?> { text.value }.get(10, TimeUnit.SECONDS))
      .isEqualTo("FromXml")

    // The EDT sees the edit automatically via the PSI listener without a manual notifyModified() call.
    PlatformTestUtil.waitWithEventsDispatching("Cached value did not refresh after XML edit", { text.value == "FromXml" }, 10)

    // Even edits that ProjectPsiTreeChangeListener ignores for rendering (such as an incomplete resource reference) reach the cache.
    WriteCommandAction.runWriteCommandAction(projectRule.project) {
      textView.backend.tag!!.setAttribute(ATTR_TEXT, ANDROID_URI, "@string/")
    }
    PlatformTestUtil.waitWithEventsDispatching("Incomplete reference edit did not refresh cache", { text.value == "@string/" }, 10)
  }

  @Test
  fun testCachedValuesFollowTheSelection() {
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW, BUTTON)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    val button = nlModel.treeReader.find(BUTTON)!!
    WriteCommandAction.runWriteCommandAction(projectRule.project) {
      textView.backend.tag!!.setAttribute(ATTR_TEXT, ANDROID_URI, "TextViewText")
      button.backend.tag!!.setAttribute(ATTR_TEXT, ANDROID_URI, "ButtonText")
    }

    selectAndWait(model, nlModel, textView)
    assertThat(model.properties.getOrNull(ANDROID_URI, ATTR_TEXT)!!.value).isEqualTo("TextViewText")

    selectAndWait(model, nlModel, button)
    assertThat(model.properties.getOrNull(ANDROID_URI, ATTR_TEXT)!!.value).isEqualTo("ButtonText")
  }

  @Test
  fun testOverlappingSelectionUpdatesShowLatestSelection() {
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW, BUTTON)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    val button = nlModel.treeReader.find(BUTTON)!!
    WriteCommandAction.runWriteCommandAction(projectRule.project) {
      textView.backend.tag!!.setAttribute(ATTR_TEXT, ANDROID_URI, "TextViewText")
      button.backend.tag!!.setAttribute(ATTR_TEXT, ANDROID_URI, "ButtonText")
    }
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)

    // Trigger two selection updates back to back before the first load completes.
    nlModel.surface.selectionModel.setSelection(listOf(textView))
    nlModel.surface.selectionModel.setSelection(listOf(button))
    waitUntilLastSelectionUpdateCompleted(model)

    assertThat(model.lastUpdateCompleted).isTrue()
    assertThat(model.properties[ANDROID_URI, ATTR_TEXT].components).containsExactly(button)
    assertThat(model.properties[ANDROID_URI, ATTR_TEXT].value).isEqualTo("ButtonText")
  }

  @Test
  fun testRenamedIdIsShownInThePropertyAndTheFocusedEditor() {
    val model = createModel()
    // Rename needs an ID definition (@+id) to refactor.
    val nlModel =
      model(
          projectRule,
          SdkConstants.FD_RES_LAYOUT,
          "rename.xml",
          component(LINEAR_LAYOUT)
            .withBounds(0, 0, 1000, 1500)
            .matchParentWidth()
            .matchParentHeight()
            .children(component(TEXT_VIEW).withBounds(100, 100, 100, 100).id("@+id/textView").width("wrap_content").height("wrap_content")),
        )
        .build()
    val textView = nlModel.treeReader.find("textView")!!
    selectAndWait(model, nlModel, textView)
    val id = model.properties[ANDROID_URI, ATTR_ID] as NlIdPropertyItem
    assertThat(id.value).isEqualTo("textView")

    // Type the new ID in a focused text field, refreshed on value changes like in the Attributes panel.
    val editorModel = TextFieldPropertyEditorModel(id, true)
    model.addListener(
      object : PropertiesModelListener<NlPropertyItem> {
        override fun propertyValuesChanged(model: PropertiesModel<NlPropertyItem>, childElementChanges: Boolean) = editorModel.refresh()
      }
    )
    val textField = CommonTextField(editorModel)
    FakeUi(textField, projectRule.testRootDisposable)
    FakeKeyboardFocusManager(projectRule.testRootDisposable).setFocusOwner(textField)
    assertThat(textField.isShowing).isTrue()
    textField.text = "label"

    id.value = "label"
    // The field shows the new ID as soon as the rename is done, before the cached values are refreshed.
    assertThat(textField.text).isEqualTo("label")
    waitForValueRefresh(model)

    assertThat(runReadAction { textView.backend.tag?.getAttributeValue(ATTR_ID, ANDROID_URI) }).isEqualTo("@+id/label")
    assertThat(id.value).isEqualTo("label")
    assertThat(textField.text).isEqualTo("label")
  }

  @Test
  fun testModelChangesAreFollowedAfterTheSurfaceReplacesItsModel() {
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val surface = nlModel.surface
    // replay = 0 like DesignSurface._modelChanged; extraBufferCapacity = 1 so tryEmit from the EDT behaves like suspending emit().
    val surfaceModels = MutableSharedFlow<List<NlModel?>>(extraBufferCapacity = 1)
    whenever(surface.modelChanged).thenReturn(surfaceModels)
    selectAndWait(model, nlModel, nlModel.treeReader.find(TEXT_VIEW)!!)
    PlatformTestUtil.waitWithEventsDispatching("Collector did not subscribe", { surfaceModels.subscriptionCount.value > 0 }, 10)

    // The active surface replaces its model.
    val newNlModel = createNlModel(BUTTON)
    whenever(surface.model).thenReturn(newNlModel)
    whenever(surface.models).thenReturn(ImmutableList.of(newNlModel))
    assertThat(surfaceModels.tryEmit(listOf(newNlModel))).isTrue()

    // Changes to the new model refresh the cached values.
    PlatformTestUtil.waitWithEventsDispatching(
      "Changes to the new model did not refresh the cached values",
      { refreshesOnChange(model, newNlModel) },
      10,
    )
    waitForResolverAndRefresh(model)
    // Changes to the old model no longer do.
    assertThat(refreshesOnChange(model, nlModel)).isFalse()
  }

  @Test
  fun testReattachingSameSurfaceReloadsTheCache() {
    val model = createModel()
    val nlModel = createNlModel(TEXT_VIEW)
    val textView = nlModel.treeReader.find(TEXT_VIEW)!!
    selectAndWait(model, nlModel, textView)

    // Detaching and reattaching the same surface with an unchanged selection must repopulate the cache.
    model.surface = null
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)

    WriteCommandAction.runWriteCommandAction(projectRule.project) {
      textView.backend.tag!!.setAttribute(ATTR_TEXT, ANDROID_URI, "AfterReattach")
    }
    nlModel.notifyModified(ChangeType.EDIT)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    waitForValueRefresh(model)
    assertThat(model.properties[ANDROID_URI, ATTR_TEXT].value).isEqualTo("AfterReattach")
  }

  @Test
  fun testValidationOfTheSavedValueIsReadFromTheCache() {
    val model = createModel()
    val nlModel = createNlModelWithTextView(ATTR_TEXT_COLOR, "?android:attr/no_such_attr")
    val textView = nlModel.treeReader.find("textView")!!
    selectAndWait(model, nlModel, textView)
    waitForResolverAndRefresh(model)
    val textColor = model.properties[ANDROID_URI, ATTR_TEXT_COLOR]
    val error = Pair(EditingErrorCategory.ERROR, "Cannot resolve theme reference: 'android:attr/no_such_attr'")

    // An item equal to textColor (same namespace, name, and components) that counts the live validations.
    var validations = 0
    val counting =
      object :
        NlPropertyItem(
          textColor.namespace,
          textColor.name,
          textColor.type,
          textColor.definition,
          textColor.componentName,
          textColor.libraryName,
          model,
          textColor.components,
        ) {
        override fun validate(text: String?): Pair<EditingErrorCategory, String> {
          validations++
          return super.validate(text)
        }
      }

    // Validating the saved value (null) reads the cache, which is safe while painting.
    assertThat(counting.editingSupport.validation(null)).isEqualTo(error)
    assertThat(validations).isEqualTo(0)

    // Validating text always validates it.
    assertThat(counting.editingSupport.validation("?android:attr/no_such_attr")).isEqualTo(error)
    assertThat(counting.editingSupport.validation("?android:attr/textColorPrimary")).isEqualTo(EDITOR_NO_ERROR)
    assertThat(validations).isEqualTo(2)

    // Without cached values, validating the saved value still does not validate live.
    model.deactivate()
    assertThat(counting.editingSupport.validation(null)).isEqualTo(EDITOR_NO_ERROR)
    assertThat(validations).isEqualTo(2)
  }

  @Test
  fun testValidationOfTheSavedValueIncludesLintIssuesFoundLater() {
    val model = createModel()
    val nlModel = createNlModelWithTextView(ATTR_TEXT, "Hardcoded")
    val textView = nlModel.treeReader.find("textView")!!
    selectAndWait(model, nlModel, textView)
    waitForResolverAndRefresh(model)
    val text = model.properties[ANDROID_URI, ATTR_TEXT]
    assertThat(text.editingSupport.validation(null)).isEqualTo(EDITOR_NO_ERROR)

    // Lint issues are found after rendering, which does not refresh the cached values.
    val lintModel = LintAnnotationsModel()
    nlModel.lintAnnotationsModel = lintModel
    lintModel.addIssue(
      textView,
      AttributeKey(textView, ANDROID_URI, ATTR_TEXT),
      Incident(),
      mock(),
      "Hardcoded string",
      mock(),
      HighlightDisplayLevel.WARNING,
      mock(),
      mock(),
      mock(),
    )
    assertThat(text.editingSupport.validation(null)).isEqualTo(Pair(EditingErrorCategory.WARNING, "Hardcoded string"))

    // A refresh does not cache the lint issue, so the warning disappears when lint no longer reports it.
    model.refreshValues()
    waitForValueRefresh(model)
    assertThat(text.editingSupport.validation(null)).isEqualTo(Pair(EditingErrorCategory.WARNING, "Hardcoded string"))
    nlModel.lintAnnotationsModel = LintAnnotationsModel()
    assertThat(text.editingSupport.validation(null)).isEqualTo(EDITOR_NO_ERROR)
  }

  @Test
  fun testFlagDoesNotUseTheCachedValidationOfAnAttributeWithTheSameName() {
    val model = createModel()
    val nlModel =
      model(
          projectRule,
          SdkConstants.FD_RES_LAYOUT,
          "edit.xml",
          component(LINEAR_LAYOUT)
            .withBounds(0, 0, 1000, 1500)
            .matchParentWidth()
            .matchParentHeight()
            .children(
              component(EDIT_TEXT)
                .withBounds(100, 100, 100, 100)
                .id("@+id/edit")
                .width("wrap_content")
                .height("wrap_content")
                .withAttribute(ANDROID_URI, ATTR_TEXT, "@string/missing")
                .withAttribute(ANDROID_URI, ATTR_INPUT_TYPE, "text")
            ),
        )
        .build()
    val edit = nlModel.treeReader.find("edit")!!
    selectAndWait(model, nlModel, edit)
    waitForResolverAndRefresh(model)
    val text = model.properties[ANDROID_URI, ATTR_TEXT]
    assertThat(text.editingSupport.validation(null)).isEqualTo(Pair(EditingErrorCategory.ERROR, "Cannot resolve symbol: 'missing'"))

    // The "text" flag of android:inputType has the same namespace and name as android:text. inputType is created directly, because the
    // test project has a min SDK below the API level of android:inputType.
    val definition =
      ModuleResourceManagers.getInstance(model.facet)
        .frameworkResourceManager!!
        .attributeDefinitions!!
        .getAttrDefinition(ResourceReference.attr(ResourceNamespace.ANDROID, ATTR_INPUT_TYPE))!!
    val inputType = InputTypePropertyItem(ANDROID_URI, ATTR_INPUT_TYPE, NlPropertyType.FLAGS, definition, "", "", model, listOf(edit))
    val textFlag = inputType.flag("text")
    assertThat(textFlag).isEqualTo(text)
    assertThat(textFlag.editingSupport.validation(null)).isEqualTo(EDITOR_NO_ERROR)
  }

  @Test
  fun testValidationOfTheSavedValueIsUpdatedWhenTheResolverIsLoaded() {
    val model = createModel()
    val nlModel = createNlModelWithTextView(ATTR_TEXT_COLOR, "?android:attr/no_such_attr")
    val textView = nlModel.treeReader.find("textView")!!
    // Read the values before the resolver is loaded: unresolved references are not reported yet.
    model.setPropertiesInTest(NlPropertiesProvider(model.facet).getProperties(model, listOf(textView)))
    val textColor = model.properties[ANDROID_URI, ATTR_TEXT_COLOR]
    assertThat(model.hasResolverSnapshot).isFalse()
    assertThat(textColor.editingSupport.validation(null)).isEqualTo(EDITOR_NO_ERROR)

    model.setResolver(nlModel.configuration.resourceResolver)
    // setResolver() does not refresh the values (only a resolver loaded by the model does), so refresh explicitly.
    model.refreshValues()
    waitForResolverAndRefresh(model)
    assertThat(textColor.editingSupport.validation(null))
      .isEqualTo(Pair(EditingErrorCategory.ERROR, "Cannot resolve theme reference: 'android:attr/no_such_attr'"))
  }

  private fun createNlModelWithTextView(attribute: String, value: String): SyncNlModel =
    model(
        projectRule,
        SdkConstants.FD_RES_LAYOUT,
        "text_view.xml",
        component(LINEAR_LAYOUT)
          .withBounds(0, 0, 1000, 1500)
          .matchParentWidth()
          .matchParentHeight()
          .children(
            component(TEXT_VIEW)
              .withBounds(100, 100, 100, 100)
              .id("@+id/textView")
              .width("wrap_content")
              .height("wrap_content")
              .withAttribute(ANDROID_URI, attribute, value)
          ),
      )
      .build()

  private fun refreshesOnChange(model: NlPropertiesModel, nlModel: NlModel): Boolean {
    val before = model.lastValueRefresh
    nlModel.notifyModified(ChangeType.EDIT)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    return model.lastValueRefresh !== before
  }

  private fun selectAndWait(model: NlPropertiesModel, nlModel: SyncNlModel, component: NlComponent) {
    model.surface = nlModel.surface
    waitUntilLastSelectionUpdateCompleted(model)
    nlModel.surface.selectionModel.setSelection(listOf(component))
    waitUntilLastSelectionUpdateCompleted(model)
  }

  private fun readXmlText(component: NlComponent): String? = runReadAction {
    component.backend.tag?.getAttributeValue(ATTR_TEXT, ANDROID_URI)
  }

  private fun waitForResolverAndRefresh(model: NlPropertiesModel) {
    PlatformTestUtil.waitWithEventsDispatching(
      "Resolver did not load",
      {
        model.resolver
        model.hasResolverSnapshot
      },
      10,
    )
    waitForValueRefresh(model)
  }

  private fun waitForValueRefresh(model: NlPropertiesModel) {
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    while (true) {
      val refresh = model.lastValueRefresh ?: break
      PlatformTestUtil.waitForPromise(refresh)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
      if (model.lastValueRefresh === refresh) break
    }
  }

  private fun createNlModel(vararg tag: String): SyncNlModel {
    val builder =
      model(
        projectRule,
        SdkConstants.FD_RES_LAYOUT,
        "linear.xml",
        component(LINEAR_LAYOUT)
          .withBounds(0, 0, 1000, 1500)
          .id("@id/linear")
          .matchParentWidth()
          .matchParentHeight()
          .withAttribute(TOOLS_URI, ATTR_CONTEXT, "com.example.MyActivity")
          .children(
            *tag
              .map { component(it).withBounds(100, 100, 100, 100).id("@id/$it").width("wrap_content").height("wrap_content") }
              .toTypedArray()
          ),
      )
    return builder.build()
  }

  // The production code passes the property creation to a queue.
  // This code changes the queue to do a pass through during this test.
  private fun createModel(): NlPropertiesModel {
    val queue = MergingUpdateQueue("MQ", 100, true, null, projectRule.testRootDisposable)
    queue.isPassThrough = true
    return NlPropertiesModel(projectRule.testRootDisposable, AndroidFacet.getInstance(projectRule.module)!!, queue)
  }

  private class RecursiveValueChangedListener : PropertiesModelListener<NlPropertyItem> {
    var called = 0

    override fun propertiesGenerated(model: PropertiesModel<NlPropertyItem>) {
      model.addListener(RecursiveValueChangedListener())
      called++
    }

    override fun propertyValuesChanged(model: PropertiesModel<NlPropertyItem>, childElementChanges: Boolean) {
      model.addListener(RecursiveValueChangedListener())
      called++
    }
  }

  private class TimingPropertiesModelListener : PropertiesModelListener<NlPropertyItem> {
    var generatedCalled = 0L
    var valuesChangedCalled = 0L

    override fun propertiesGenerated(model: PropertiesModel<NlPropertyItem>) {
      if (generatedCalled == 0L) {
        generatedCalled = System.currentTimeMillis()
      }
    }

    override fun propertyValuesChanged(model: PropertiesModel<NlPropertyItem>, childElementChanges: Boolean) {
      if (valuesChangedCalled == 0L) {
        valuesChangedCalled = System.currentTimeMillis()
      }
    }

    val wasValuePropertyGeneratedCalledBeforeValueChanged: Boolean
      get() {
        if (generatedCalled == 0L) {
          return false
        }
        if (valuesChangedCalled == 0L) {
          return true
        }
        return generatedCalled < valuesChangedCalled
      }
  }

  companion object {

    // Ugly hack:
    // The production code is executing the properties creation on a separate thread.
    // This code makes sure that the last scheduled worker thread is finished,
    // then we also need to wait for events on the UI thread.
    fun waitUntilLastSelectionUpdateCompleted(model: NlPropertiesModel) {
      model.updateQueue.flush()
      if (ApplicationManager.getApplication().isDispatchThread) {
        PlatformTestUtil.waitWithEventsDispatching("Model was not updated", { model.lastUpdateCompleted }, 10)
      } else {
        waitForCondition(10, TimeUnit.SECONDS) { model.lastUpdateCompleted }
      }
    }
  }
}
