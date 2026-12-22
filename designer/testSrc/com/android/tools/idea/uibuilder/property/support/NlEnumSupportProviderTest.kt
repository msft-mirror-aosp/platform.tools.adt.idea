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
package com.android.tools.idea.uibuilder.property.support

import com.android.AndroidXConstants.CONSTRAINT_LAYOUT
import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_DROPDOWN_HEIGHT
import com.android.SdkConstants.ATTR_DROPDOWN_WIDTH
import com.android.SdkConstants.ATTR_FONT_FAMILY
import com.android.SdkConstants.ATTR_LAYOUT_HEIGHT
import com.android.SdkConstants.ATTR_LAYOUT_WIDTH
import com.android.SdkConstants.ATTR_LINE_SPACING_EXTRA
import com.android.SdkConstants.ATTR_ON_CLICK
import com.android.SdkConstants.ATTR_PARENT_TAG
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.ATTR_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_TEXT_SIZE
import com.android.SdkConstants.ATTR_TYPEFACE
import com.android.SdkConstants.ATTR_VISIBILITY
import com.android.SdkConstants.AUTO_COMPLETE_TEXT_VIEW
import com.android.SdkConstants.AUTO_URI
import com.android.SdkConstants.BUTTON
import com.android.SdkConstants.CALENDAR_VIEW
import com.android.SdkConstants.FD_RES_LAYOUT
import com.android.SdkConstants.LINEAR_LAYOUT
import com.android.SdkConstants.TEXT_VIEW
import com.android.SdkConstants.TOOLS_URI
import com.android.SdkConstants.VIEW_MERGE
import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.tools.dom.attrs.AttributeDefinition
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.NlModelBuilderUtil.model
import com.android.tools.idea.uibuilder.property.NlPropertiesModel
import com.android.tools.idea.uibuilder.property.NlPropertiesProvider
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.testutils.ComponentUtil.component
import com.android.tools.idea.uibuilder.property.testutils.SupportTestUtil
import com.android.tools.property.panel.api.PropertiesTable
import com.google.common.collect.HashBasedTable
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RunsInEdt
import org.jetbrains.android.facet.AndroidFacet
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

private const val MATCH_CONSTRAINT = "0dp (match constraint)"
private const val WRAP_CONTENT = "wrap_content"

@RunsInEdt
class NlEnumSupportProviderTest {
  private val projectRule = AndroidProjectRule.withSdk()

  @get:Rule val chain = RuleChain.outerRule(projectRule).around(EdtRule())!!

  @Test
  fun testAttributeWithNoEnumSupport() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW, parentTag = CONSTRAINT_LAYOUT.defaultName())
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT, NlPropertyType.STRING)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property)
    assertThat(enumSupport).isNull()
  }

  @Test
  fun testFromViewHandlerForConstraintLayout() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW, parentTag = CONSTRAINT_LAYOUT.defaultName())
    val property = util.makeProperty(ANDROID_URI, ATTR_LAYOUT_HEIGHT, NlPropertyType.DIMENSION)
    showProperties(util, property)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport.values.map { it.value }).containsExactly("0dp", WRAP_CONTENT)
    assertThat(enumSupport.values.map { it.display }).containsExactly(MATCH_CONSTRAINT, WRAP_CONTENT).inOrder()
  }

  @Test
  fun testViewHandlerValuesAreOnlyReadFromTheCache() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW, parentTag = CONSTRAINT_LAYOUT.defaultName())
    val property = util.makeProperty(ANDROID_URI, ATTR_LAYOUT_HEIGHT, NlPropertyType.DIMENSION)
    val provider = NlEnumSupportProvider(util.model)

    // The table asks for the EnumSupport while painting: without cached values, the view handlers (which may read PSI) are not used, and
    // the generic size values are used instead of the ConstraintLayout values.
    assertThat(provider(property)?.values?.map { it.value }).containsExactly("match_parent", WRAP_CONTENT).inOrder()
  }

  @Test
  fun testViewHandlerValuesAreReadAgainWhenTheViewHandlerIsFound() {
    // A subclass of ConstraintLayout: its view handler is found with an index lookup.
    val constraintLayout = CONSTRAINT_LAYOUT.defaultName()
    projectRule.fixture.addClass(
      "package ${constraintLayout.substringBeforeLast('.')};\n" +
        "public class ${constraintLayout.substringAfterLast('.')} extends android.view.ViewGroup {}"
    )
    projectRule.fixture.addClass("package com.example;\npublic class CustomLayout extends $constraintLayout {}")
    val util = SupportTestUtil(projectRule, TEXT_VIEW, parentTag = "com.example.CustomLayout")
    val property = util.makeProperty(ANDROID_URI, ATTR_LAYOUT_HEIGHT, NlPropertyType.DIMENSION)
    val provider = NlEnumSupportProvider(util.model)

    DumbModeTestUtils.runInDumbModeSynchronously(projectRule.project) {
      showProperties(util, property)
      // The view handler cannot be found while indexing: the lookup finishes later.
      assertThat(provider(property)?.values?.map { it.value }).containsExactly("match_parent", WRAP_CONTENT).inOrder()
    }

    PlatformTestUtil.waitWithEventsDispatching(
      "The values were not read again when the view handler was found",
      { provider(property)?.values?.map { it.value } == listOf("0dp", WRAP_CONTENT) },
      10,
    )
  }

  @Test
  fun testViewHandlerValuesForAChildOfMergeAreReadFromTheCache() {
    val nlModel =
      model(
          projectRule,
          FD_RES_LAYOUT,
          "merge.xml",
          component(VIEW_MERGE)
            .withAttribute(TOOLS_URI, ATTR_PARENT_TAG, CONSTRAINT_LAYOUT.defaultName())
            .children(component(TEXT_VIEW).id("@+id/textView").width("wrap_content").height("wrap_content")),
        )
        .build()
    val textView = nlModel.treeReader.find("textView")!!
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val model = NlPropertiesModel(projectRule.testRootDisposable, facet)
    model.setPropertiesInTest(NlPropertiesProvider(facet).getProperties(model, listOf(textView)))
    val layoutHeight = model.properties[ANDROID_URI, ATTR_LAYOUT_HEIGHT]
    val provider = NlEnumSupportProvider(model)
    assertThat(provider(layoutHeight)?.values?.map { it.display }).containsExactly(MATCH_CONSTRAINT, WRAP_CONTENT).inOrder()

    // Change tools:parentTag without refreshing the cached values: the EDT still sees the cached ConstraintLayout values, so the provider
    // did not look up the view handler of the <merge> (which reads tools:parentTag from PSI). Clear the render snapshot of the <merge>, so
    // that a view handler lookup would read the new tools:parentTag from PSI instead of the old value from the snapshot.
    val merge = nlModel.treeReader.components.single()
    merge.snapshot = null
    WriteCommandAction.runWriteCommandAction(projectRule.project) {
      merge.backend.tag!!.setAttribute(ATTR_PARENT_TAG, TOOLS_URI, LINEAR_LAYOUT)
    }
    assertThat(merge.getAttribute(TOOLS_URI, ATTR_PARENT_TAG)).isEqualTo(LINEAR_LAYOUT)
    assertThat(provider(layoutHeight)?.values?.map { it.display }).containsExactly(MATCH_CONSTRAINT, WRAP_CONTENT).inOrder()
  }

  @Test
  fun testViewHandlerValuesOfLayoutAttributesComeFromParentsThatAgree() {
    val nlModel =
      model(
          projectRule,
          FD_RES_LAYOUT,
          "parents.xml",
          component(LINEAR_LAYOUT)
            .id("@+id/linear")
            .matchParentWidth()
            .matchParentHeight()
            .children(
              component(CONSTRAINT_LAYOUT.defaultName())
                .id("@+id/constraint")
                .width("match_parent")
                .height("wrap_content")
                .children(component(TEXT_VIEW).id("@+id/inConstraint").width("wrap_content").height("wrap_content")),
              component(TEXT_VIEW).id("@+id/inLinear").width("wrap_content").height("wrap_content"),
            ),
        )
        .build()
    val constraint = nlModel.treeReader.find("constraint")!!
    val inConstraint = nlModel.treeReader.find("inConstraint")!!
    val inLinear = nlModel.treeReader.find("inLinear")!!

    // A child of a ConstraintLayout gets the ConstraintLayout values for its layout attributes.
    assertThat(runReadAction { readViewHandlerEnumValues(listOf(inConstraint)) }).containsKey(ATTR_LAYOUT_HEIGHT)

    // Children of different parents only get the values that all parents agree on.
    assertThat(runReadAction { readViewHandlerEnumValues(listOf(inConstraint, inLinear)) }).doesNotContainKey(ATTR_LAYOUT_HEIGHT)

    // The ConstraintLayout handler provides layout attribute values for its children, not for the ConstraintLayout itself.
    assertThat(runReadAction { readViewHandlerEnumValues(listOf(constraint)) }).doesNotContainKey(ATTR_LAYOUT_HEIGHT)
  }

  @Test
  fun testTextAppearance() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TEXT_APPEARANCE, NlPropertyType.STYLE)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport).isInstanceOf(TextAppearanceEnumSupport::class.java)
    assertThat(enumSupport.values.size).isAtLeast(9)
  }

  @Test
  fun testCalendarMonthTextAppearance() {
    val util = SupportTestUtil(projectRule, CALENDAR_VIEW)
    val property = util.makeProperty(ANDROID_URI, "monthTextAppearance", NlPropertyType.STYLE)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport).isInstanceOf(TextAppearanceEnumSupport::class.java)
    assertThat(enumSupport.values.size).isAtLeast(9)
  }

  @Test
  fun testFontFamily() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_FONT_FAMILY, NlPropertyType.STYLE)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport).isInstanceOf(FontEnumSupport::class.java)
    assertThat(enumSupport.values.size).isAtLeast(9)
  }

  @Test
  fun testFontFamilyFromAutoNamespace() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(AUTO_URI, ATTR_FONT_FAMILY, NlPropertyType.STYLE)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport).isInstanceOf(FontEnumSupport::class.java)
    assertThat(enumSupport.values.size).isAtLeast(9)
  }

  @Test
  fun testTypeface() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, ATTR_TYPEFACE, NlPropertyType.DIMENSION)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport.values.map { it.value }).containsExactly("normal", "sans", "serif", "monospace").inOrder()
  }

  @Test
  fun testTextSize() {
    checkTextSizeAttribute(ATTR_TEXT_SIZE)
  }

  @Test
  fun testLineSpacingExtra() {
    checkTextSizeAttribute(ATTR_LINE_SPACING_EXTRA)
  }

  private fun checkTextSizeAttribute(attributeName: String) {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, attributeName, NlPropertyType.DIMENSION)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport.values.map { it.value })
      .containsExactly("8sp", "10sp", "12sp", "14sp", "16sp", "20sp", "24sp", "34sp", "48sp", "60sp", "96sp")
      .inOrder()
  }

  @Test
  fun testLayoutWidth() {
    checkSizeAttribute(ATTR_LAYOUT_WIDTH)
  }

  @Test
  fun testLayoutHeight() {
    checkSizeAttribute(ATTR_LAYOUT_HEIGHT)
  }

  @Test
  fun testDropDownWidth() {
    checkSizeAttribute(ATTR_DROPDOWN_WIDTH)
  }

  @Test
  fun testDropDownHeight() {
    checkSizeAttribute(ATTR_DROPDOWN_HEIGHT)
  }

  private fun checkSizeAttribute(attributeName: String) {
    val util = SupportTestUtil(projectRule, AUTO_COMPLETE_TEXT_VIEW)
    val property = util.makeProperty(ANDROID_URI, attributeName, NlPropertyType.DIMENSION)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport.values.map { it.value }).containsExactly("match_parent", WRAP_CONTENT).inOrder()
  }

  @Test
  fun testOnClick() {
    val util = SupportTestUtil(projectRule, BUTTON)
    val property = util.makeProperty(ANDROID_URI, ATTR_ON_CLICK, NlPropertyType.STRING)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport).isInstanceOf(OnClickEnumSupport::class.java)
  }

  @Test
  fun testFromAttributeDefinition() {
    val util = SupportTestUtil(projectRule, TEXT_VIEW)
    val definition = AttributeDefinition(ResourceNamespace.RES_AUTO, ATTR_VISIBILITY)
    definition.setValueMappings(mapOf("visible" to 1, "invisible" to 2, "gone" to 3))
    val property = util.makeProperty(ANDROID_URI, definition, NlPropertyType.ENUM)
    val provider = NlEnumSupportProvider(util.model)
    val enumSupport = provider(property) ?: error("No EnumSupport Found")
    assertThat(enumSupport.values.map { it.value }).containsExactly("visible", "invisible", "gone").inOrder()
  }

  /** Shows [property] in the properties model, which reads the cached values (including the view handler enum values). */
  private fun showProperties(util: SupportTestUtil, property: NlPropertyItem) {
    val table = HashBasedTable.create<String, String, NlPropertyItem>()
    table.put(property.namespace, property.name, property)
    util.model.setPropertiesInTest(PropertiesTable.create(table))
  }
}
