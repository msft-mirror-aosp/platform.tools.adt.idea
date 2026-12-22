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

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.ATTR_TEXT_COLOR
import com.android.SdkConstants.FD_RES_LAYOUT
import com.android.SdkConstants.LINEAR_LAYOUT
import com.android.SdkConstants.TEXT_VIEW
import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.tools.adtui.model.stdui.EditingErrorCategory
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.NlModelBuilderUtil.model
import com.android.tools.idea.uibuilder.property.testutils.ComponentUtil.component
import com.android.tools.property.panel.api.PropertiesTable
import com.google.common.collect.HashBasedTable
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RunsInEdt
import java.util.concurrent.TimeUnit
import org.jetbrains.android.facet.AndroidFacet
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

@RunsInEdt
class PropertyValueCacheTest {
  private val projectRule = AndroidProjectRule.withSdk()

  @get:Rule val chain = RuleChain.outerRule(projectRule).around(EdtRule())!!

  @Test
  fun testRefreshStartedBeforeShowDoesNotReplaceTheShownValues() {
    val textView = createTextView(xmlText = "FromXml")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val text = properties[ANDROID_URI, ATTR_TEXT]
    var valueChanges = 0
    val cache = PropertyValueCache(projectRule.testRootDisposable) { valueChanges++ }

    cache.show(snapshot(textView, text, "Shown"))
    cache.refresh(properties, readSnapshot = ::readValueSnapshotWithoutIcons)
    val staleRefresh = cache.lastRefresh!!
    // The same component is shown again before the refresh delivers its result, e.g. after a quick A -> B -> A selection change.
    cache.show(snapshot(textView, text, "ShownAgain"))

    PlatformTestUtil.waitWithEventsDispatching("The refresh did not finish", { staleRefresh.isDone }, 10)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertThat(cache.value(text)).isEqualTo("ShownAgain")
    assertThat(valueChanges).isEqualTo(0)
  }

  @Test
  fun testAlwaysNotifySurvivesALaterRefresh() {
    val textView = createTextView(xmlText = "FromXml")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val text = properties[ANDROID_URI, ATTR_TEXT]
    var valueChanges = 0
    val cache = PropertyValueCache(projectRule.testRootDisposable) { valueChanges++ }
    cache.show(snapshot(textView, text, "FromXml"))

    // The values are unchanged, but a refresh after a write must still notify, even if a newer refresh replaces it.
    cache.refresh(properties, alwaysNotify = true, readSnapshot = ::readValueSnapshotWithoutIcons)
    cache.refresh(properties, readSnapshot = ::readValueSnapshotWithoutIcons)
    val refresh = cache.lastRefresh!!

    PlatformTestUtil.waitWithEventsDispatching("The refresh did not finish", { refresh.isDone }, 10)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertThat(valueChanges).isEqualTo(1)

    // Without alwaysNotify, an unchanged refresh does not notify.
    cache.refresh(properties, readSnapshot = ::readValueSnapshotWithoutIcons)
    val secondRefresh = cache.lastRefresh!!
    PlatformTestUtil.waitWithEventsDispatching("The refresh did not finish", { secondRefresh.isDone }, 10)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertThat(valueChanges).isEqualTo(1)
  }

  @Test
  fun testFailedWriteShowsTheCachedValueAgain() {
    val textView = createTextView(xmlText = "FromXml")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val text = properties[ANDROID_URI, ATTR_TEXT]
    val cache = PropertyValueCache(projectRule.testRootDisposable) {}
    cache.show(snapshot(textView, text, "FromXml"))

    val write = cache.beginWrite(listOf(text), listOf(textView), "Edited")
    assertThat(cache.value(text)).isEqualTo("Edited")

    cache.endWrite(write, written = false)
    assertThat(cache.value(text)).isEqualTo("FromXml")
  }

  @Test
  fun testSuccessfulWriteKeepsTheWrittenValue() {
    val textView = createTextView(xmlText = "FromXml")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val text = properties[ANDROID_URI, ATTR_TEXT]
    val cache = PropertyValueCache(projectRule.testRootDisposable) {}
    cache.show(snapshot(textView, text, "FromXml"))

    val write = cache.beginWrite(listOf(text), listOf(textView), "Edited")
    cache.endWrite(write, written = true)
    assertThat(cache.value(text)).isEqualTo("Edited")
  }

  @Test
  fun testResolvedValueFallsBackToNewRawValueOnWrite() {
    val textView = createTextView(xmlText = "@string/hello")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val text = properties[ANDROID_URI, ATTR_TEXT]
    val cache = PropertyValueCache(projectRule.testRootDisposable) {}
    cache.show(snapshot(textView, text, value = "@string/hello", resolvedValue = "Hello"))
    assertThat(cache.resolvedValue(text)).isEqualTo("Hello")

    val write = cache.beginWrite(listOf(text), listOf(textView), "@string/world")
    assertThat(cache.resolvedValue(text)).isEqualTo("@string/world")

    cache.endWrite(write, written = true)
    assertThat(cache.resolvedValue(text)).isEqualTo("@string/world")
  }

  @Test
  fun testRemovingColorAttributeFallsBackToDefaultColorIcon() {
    val textView = createTextView(xmlText = "FromXml")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val textColor = properties[ANDROID_URI, ATTR_TEXT_COLOR]
    val explicitIcon = parseLiteralColorIcon("#FF0000")!!
    val defaultIcon = parseLiteralColorIcon("#000000")!!
    val cache = PropertyValueCache(projectRule.testRootDisposable) {}
    cache.show(
      PropertyValueSnapshot(
        listOf(textView),
        mapOf(textColor to CachedPropertyValue(rawValue = "#FF0000", defaultValue = "#000000", colorIcon = explicitIcon)),
        ResourceNamespace.Resolver.EMPTY_RESOLVER,
      )
    )
    assertThat(cache.colorIcon(textColor)).isEqualTo(explicitIcon)

    val write = cache.beginWrite(listOf(textColor), listOf(textView), null)
    assertThat(cache.colorIcon(textColor)).isEqualTo(defaultIcon)

    cache.endWrite(write, written = true)
    assertThat(cache.colorIcon(textColor)).isEqualTo(defaultIcon)

    // Without a literal default, clearing the attribute clears the swatch icon.
    cache.show(
      PropertyValueSnapshot(
        listOf(textView),
        mapOf(textColor to CachedPropertyValue(rawValue = "#FF0000", defaultValue = null, colorIcon = explicitIcon)),
        ResourceNamespace.Resolver.EMPTY_RESOLVER,
      )
    )
    val clearWithoutDefault = cache.beginWrite(listOf(textColor), listOf(textView), null)
    assertThat(cache.colorIcon(textColor)).isNull()
    cache.endWrite(clearWithoutDefault, written = true)
    assertThat(cache.colorIcon(textColor)).isNull()
  }

  @Test
  fun testPendingWritesForDifferentComponentsDoNotOverwriteEachOther() {
    val nlModel =
      model(
          projectRule,
          FD_RES_LAYOUT,
          "two_views.xml",
          component(LINEAR_LAYOUT)
            .withBounds(0, 0, 1000, 1500)
            .matchParentWidth()
            .matchParentHeight()
            .children(
              component(TEXT_VIEW).withBounds(100, 100, 100, 100).id("@+id/first").width("wrap_content").height("wrap_content"),
              component(TEXT_VIEW).withBounds(100, 200, 100, 100).id("@+id/second").width("wrap_content").height("wrap_content"),
            ),
        )
        .build()
    val first = nlModel.treeReader.find("first")!!
    val second = nlModel.treeReader.find("second")!!
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val propertiesModel = NlPropertiesModel(projectRule.testRootDisposable, facet)
    val provider = NlPropertiesProvider(facet)
    val firstText = provider.getProperties(propertiesModel, listOf(first))[ANDROID_URI, ATTR_TEXT]
    val secondText = provider.getProperties(propertiesModel, listOf(second))[ANDROID_URI, ATTR_TEXT]
    val cache = PropertyValueCache(projectRule.testRootDisposable) {}

    val firstWrite = cache.beginWrite(listOf(firstText), listOf(first), "FirstEdited")
    val secondWrite = cache.beginWrite(listOf(secondText), listOf(second), "SecondEdited")
    assertThat(cache.value(firstText)).isEqualTo("FirstEdited")
    assertThat(cache.value(secondText)).isEqualTo("SecondEdited")

    cache.endWrite(secondWrite, written = true)
    assertThat(cache.value(firstText)).isEqualTo("FirstEdited")
    cache.endWrite(firstWrite, written = true)
  }

  @Test
  fun testClearOffEdtClearsCacheUnlessNewerValuesWereShown() {
    val textView = createTextView(xmlText = "FromXml")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val text = properties[ANDROID_URI, ATTR_TEXT]
    val cache = PropertyValueCache(projectRule.testRootDisposable) {}

    cache.show(snapshot(textView, text, "Shown"))
    ApplicationManager.getApplication().executeOnPooledThread { cache.clear() }.get(10, TimeUnit.SECONDS)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    // After the deferred clear runs, the cache falls back to the render snapshot (null here since textView.snapshot is null).
    textView.snapshot = null
    assertThat(cache.value(text)).isNull()

    // If newer values are shown before the deferred off-EDT clear runs on the EDT, the clear must not wipe them.
    cache.show(snapshot(textView, text, "First"))
    ApplicationManager.getApplication().executeOnPooledThread { cache.clear() }.get(10, TimeUnit.SECONDS)
    cache.show(snapshot(textView, text, "Second"))
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertThat(cache.value(text)).isEqualTo("Second")
  }

  @Test
  fun testSnapshotIsReadWhenTheValidationOfAValueFails() {
    val textView = createTextView(xmlText = "FromXml")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val model = NlPropertiesModel(projectRule.testRootDisposable, facet)
    val failing =
      object : NlPropertyItem(ANDROID_URI, ATTR_TEXT, NlPropertyType.STRING, null, "", "", model, listOf(textView)) {
        override fun validateWithoutLint(value: String): Pair<EditingErrorCategory, String>? = error("Validation failed")
      }
    val table = HashBasedTable.create<String, String, NlPropertyItem>()
    table.put(ANDROID_URI, ATTR_TEXT, failing)

    val (snapshot, _) = runReadAction { readValueSnapshotWithoutIcons(listOf(textView), PropertiesTable.create(table)) }

    assertThat(snapshot.values[failing]?.rawValue).isEqualTo("FromXml")
    assertThat(snapshot.values[failing]?.validation).isNull()
  }

  @Test
  fun testValidationOfTheSavedValueIsCached() {
    val textView = createTextView(xmlText = "@string/missing")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val text = properties[ANDROID_URI, ATTR_TEXT]
    val error = Pair(EditingErrorCategory.ERROR, "Cannot resolve symbol: 'missing'")
    val cache = PropertyValueCache(projectRule.testRootDisposable) {}
    cache.show(
      PropertyValueSnapshot(
        listOf(textView),
        mapOf(text to CachedPropertyValue(rawValue = "@string/missing", validation = error)),
        ResourceNamespace.Resolver.EMPTY_RESOLVER,
      )
    )
    assertThat(cache.validation(text)).isEqualTo(error)

    // The cached validation does not apply while an attribute transaction changes the value.
    val transaction = textView.startAttributeTransaction()
    transaction.setAttribute(ANDROID_URI, ATTR_TEXT, "@string/other")
    assertThat(cache.validation(text)).isNull()
    transaction.rollback()
    assertThat(cache.validation(text)).isEqualTo(error)

    // The cached validation does not apply while a value is written, and is kept if the write fails.
    val failedWrite = cache.beginWrite(listOf(text), listOf(textView), "@string/other")
    assertThat(cache.validation(text)).isNull()
    cache.endWrite(failedWrite, written = false)
    assertThat(cache.validation(text)).isEqualTo(error)

    // Writing the same value keeps the cached validation.
    val sameWrite = cache.beginWrite(listOf(text), listOf(textView), "@string/missing")
    cache.endWrite(sameWrite, written = true)
    assertThat(cache.validation(text)).isEqualTo(error)

    // A new value is validated on the next refresh.
    val write = cache.beginWrite(listOf(text), listOf(textView), "@string/other")
    cache.endWrite(write, written = true)
    assertThat(cache.validation(text)).isNull()
  }

  @Test
  fun testChangedViewHandlerEnumValuesNotifyValueListenerWithoutASeparateCallback() {
    val textView = createTextView(xmlText = "FromXml")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val text = properties[ANDROID_URI, ATTR_TEXT]
    var valueChanges = 0
    val cache = PropertyValueCache(projectRule.testRootDisposable) { valueChanges++ }
    val values = mapOf(text to CachedPropertyValue(rawValue = "FromXml"))
    cache.show(PropertyValueSnapshot(listOf(textView), values, ResourceNamespace.Resolver.EMPTY_RESOLVER))

    cache.refresh(properties) { components, _ ->
      val enumValues = mapOf("layout_height" to mapOf("match_parent" to "match_parent"))
      PropertyValueSnapshot(components, values, ResourceNamespace.Resolver.EMPTY_RESOLVER, viewHandlerEnumValues = enumValues) to null
    }
    waitForRefresh(cache)
    assertThat(valueChanges).isEqualTo(1)
  }

  @Test
  fun testChangedViewHandlerEnumValuesRecreateTheEditors() {
    val textView = createTextView(xmlText = "FromXml")
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val properties = NlPropertiesProvider(facet).getProperties(NlPropertiesModel(projectRule.testRootDisposable, facet), listOf(textView))
    val text = properties[ANDROID_URI, ATTR_TEXT]
    val before = mapOf("layout_height" to mapOf("0dp" to "0dp (match constraint)"))
    val after = mapOf("layout_height" to mapOf("match_parent" to "match_parent"))
    var recreated = 0
    var valueChanges = 0
    val cache = PropertyValueCache(projectRule.testRootDisposable, onViewHandlerEnumValuesChanged = { recreated++ }) { valueChanges++ }
    val values = mapOf(text to CachedPropertyValue(rawValue = "FromXml"))
    cache.show(PropertyValueSnapshot(listOf(textView), values, ResourceNamespace.Resolver.EMPTY_RESOLVER, viewHandlerEnumValues = before))
    assertThat(recreated).isEqualTo(0)

    // Only the view handler enum values change, for example after the parent tag changed.
    val readAfter = { components: List<NlComponent>, _: PropertiesTable<NlPropertyItem> ->
      PropertyValueSnapshot(components, values, ResourceNamespace.Resolver.EMPTY_RESOLVER, viewHandlerEnumValues = after) to null
    }
    cache.refresh(properties, readSnapshot = readAfter)
    waitForRefresh(cache)
    assertThat(recreated).isEqualTo(1)
    assertThat(valueChanges).isEqualTo(0)
    assertThat(cache.viewHandlerEnumValues(listOf(textView))).isEqualTo(after)

    // Unchanged values do not recreate the editors again.
    cache.refresh(properties, readSnapshot = readAfter)
    waitForRefresh(cache)
    assertThat(recreated).isEqualTo(1)
    assertThat(valueChanges).isEqualTo(0)
  }

  private fun waitForRefresh(cache: PropertyValueCache) {
    val refresh = cache.lastRefresh!!
    PlatformTestUtil.waitWithEventsDispatching("The refresh did not finish", { refresh.isDone }, 10)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
  }

  private fun snapshot(component: NlComponent, property: NlPropertyItem, value: String, resolvedValue: String? = null) =
    PropertyValueSnapshot(
      listOf(component),
      mapOf(property to CachedPropertyValue(rawValue = value, resolvedValue = resolvedValue)),
      ResourceNamespace.Resolver.EMPTY_RESOLVER,
    )

  private fun createTextView(xmlText: String): NlComponent {
    val nlModel =
      model(
          projectRule,
          FD_RES_LAYOUT,
          "layout.xml",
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
                .withAttribute(ANDROID_URI, ATTR_TEXT, xmlText)
            ),
        )
        .build()
    return nlModel.treeReader.find("textView")!!
  }
}
