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
package com.android.tools.idea.uibuilder.property.inspector

import com.android.AndroidXConstants.CLASS_CONSTRAINT_LAYOUT_FLOW
import com.android.AndroidXConstants.VIEW_PAGER
import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_ADJUST_VIEW_BOUNDS
import com.android.SdkConstants.ATTR_ALPHA
import com.android.SdkConstants.ATTR_BACKGROUND
import com.android.SdkConstants.ATTR_CONTENT_DESCRIPTION
import com.android.SdkConstants.ATTR_CROP_TO_PADDING
import com.android.SdkConstants.ATTR_FLOW_HORIZONTAL_BIAS
import com.android.SdkConstants.ATTR_FLOW_HORIZONTAL_GAP
import com.android.SdkConstants.ATTR_FLOW_MAX_ELEMENTS_WRAP
import com.android.SdkConstants.ATTR_FLOW_VERTICAL_BIAS
import com.android.SdkConstants.ATTR_FLOW_VERTICAL_GAP
import com.android.SdkConstants.ATTR_FLOW_WRAP_MODE
import com.android.SdkConstants.ATTR_FONT_FAMILY
import com.android.SdkConstants.ATTR_INDETERMINATE
import com.android.SdkConstants.ATTR_INDETERMINATE_DRAWABLE
import com.android.SdkConstants.ATTR_INDETERMINATE_TINT
import com.android.SdkConstants.ATTR_LINE_SPACING_EXTRA
import com.android.SdkConstants.ATTR_MAXIMUM
import com.android.SdkConstants.ATTR_ORIENTATION
import com.android.SdkConstants.ATTR_PROGRESS
import com.android.SdkConstants.ATTR_PROGRESS_DRAWABLE
import com.android.SdkConstants.ATTR_PROGRESS_TINT
import com.android.SdkConstants.ATTR_SCALE_TYPE
import com.android.SdkConstants.ATTR_SRC
import com.android.SdkConstants.ATTR_STYLE
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.ATTR_TEXT_ALIGNMENT
import com.android.SdkConstants.ATTR_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_TEXT_COLOR
import com.android.SdkConstants.ATTR_TEXT_SIZE
import com.android.SdkConstants.ATTR_TEXT_STYLE
import com.android.SdkConstants.ATTR_TYPEFACE
import com.android.SdkConstants.AUTO_URI
import com.android.SdkConstants.BUTTON
import com.android.SdkConstants.IMAGE_VIEW
import com.android.SdkConstants.PROGRESS_BAR
import com.android.SdkConstants.SEEK_BAR
import com.android.SdkConstants.TEXT_VIEW
import com.android.SdkConstants.TOOLS_URI
import com.android.SdkConstants.VALUE_TRUE
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.addManifest
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.testutils.InspectorTestUtil
import com.android.tools.property.panel.impl.model.util.FakeTableLineModel
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class CommonAttributesInspectorBuilderTest {

  @JvmField @Rule val projectRule = AndroidProjectRule.withSdk()

  @JvmField @Rule val edtRule = EdtRule()

  @Before
  fun setUp() {
    addManifest(projectRule.fixture)
  }

  @Test
  fun testTextView() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    util.loadProperties()
    builder.attachToInspector(util.inspector, util.properties)
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_TEXT,
      TOOLS_URI to ATTR_TEXT,
      ANDROID_URI to ATTR_CONTENT_DESCRIPTION,
      ANDROID_URI to ATTR_TEXT_APPEARANCE,
      ANDROID_URI to ATTR_FONT_FAMILY,
      ANDROID_URI to ATTR_TYPEFACE,
      ANDROID_URI to ATTR_TEXT_SIZE,
      ANDROID_URI to ATTR_LINE_SPACING_EXTRA,
      ANDROID_URI to ATTR_TEXT_COLOR,
      ANDROID_URI to ATTR_TEXT_STYLE,
      ANDROID_URI to ATTR_TEXT_ALIGNMENT,
      ANDROID_URI to ATTR_ALPHA,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testProgressBar() {
    val util = InspectorTestUtil(projectRule, PROGRESS_BAR)
    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    util.loadProperties()
    builder.attachToInspector(util.inspector, util.properties)
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      ANDROID_URI to ATTR_PROGRESS_DRAWABLE,
      ANDROID_URI to ATTR_PROGRESS_TINT,
      ANDROID_URI to ATTR_MAXIMUM,
      ANDROID_URI to ATTR_PROGRESS,
      ANDROID_URI to ATTR_INDETERMINATE,
      ANDROID_URI to ATTR_ALPHA,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testIndeterminateProgressBar() {
    val util = InspectorTestUtil(projectRule, PROGRESS_BAR)
    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    util.loadProperties()
    builder.attachToInspector(util.inspector, util.properties)
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.properties[ANDROID_URI, ATTR_INDETERMINATE].value = VALUE_TRUE
    util.inspector.refresh()
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      ANDROID_URI to ATTR_INDETERMINATE_DRAWABLE,
      ANDROID_URI to ATTR_INDETERMINATE_TINT,
      ANDROID_URI to ATTR_INDETERMINATE,
      ANDROID_URI to ATTR_ALPHA,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testImageView() {
    val util = InspectorTestUtil(projectRule, IMAGE_VIEW)
    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    util.loadProperties()
    builder.attachToInspector(util.inspector, util.properties)
    util.checkTitle(0, "Common Attributes")
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_SRC,
      TOOLS_URI to ATTR_SRC,
      ANDROID_URI to ATTR_CONTENT_DESCRIPTION,
      ANDROID_URI to ATTR_BACKGROUND,
      ANDROID_URI to ATTR_SCALE_TYPE,
      ANDROID_URI to ATTR_ADJUST_VIEW_BOUNDS,
      ANDROID_URI to ATTR_CROP_TO_PADDING,
      ANDROID_URI to ATTR_ALPHA,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testButton() {
    val util = InspectorTestUtil(projectRule, BUTTON)
    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    util.loadProperties()
    builder.attachToInspector(util.inspector, util.properties)
    util.checkTitle(0, InspectorSection.COMMON.title)
    val tables = util.inspector.lines.filterIsInstance<FakeTableLineModel>()
    // Both ViewInspectorBuilder and TextViewInspectorBuilder contribute to a single table for Button; alpha appears once.
    assertThat(tables).hasSize(1)
    val items = tables.single().tableModel.items
    assertThat(items.count { it.name == ATTR_ALPHA }).isEqualTo(1)
    val names = items.map { it.name }
    assertThat(names).contains(ATTR_TEXT)
    assertThat(names).contains(ATTR_TEXT_APPEARANCE)
    assertThat(names).contains(ATTR_ALPHA)
  }

  @Test
  fun testSeekBarNoDuplicateItems() {
    val util = InspectorTestUtil(projectRule, SEEK_BAR)
    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    util.loadProperties()
    builder.attachToInspector(util.inspector, util.properties)
    util.checkTitle(0, InspectorSection.COMMON.title)
    val tables = util.inspector.lines.filterIsInstance<FakeTableLineModel>()
    assertThat(tables).hasSize(1)
    val items = tables.single().tableModel.items
    assertThat(items).containsNoDuplicates()
    val names = items.map { it.name }
    assertThat(names.count { it == ATTR_STYLE }).isEqualTo(1)
    assertThat(names.count { it == ATTR_MAXIMUM }).isEqualTo(1)
    assertThat(names.count { it == ATTR_PROGRESS }).isEqualTo(1)
    assertThat(names.count { it == ATTR_ALPHA }).isEqualTo(1)
  }

  @Test
  fun testFlowExcludesAlpha() {
    val util = InspectorTestUtil(projectRule, CLASS_CONSTRAINT_LAYOUT_FLOW.newName())
    util.addProperty(ANDROID_URI, ATTR_ORIENTATION, NlPropertyType.ENUM)
    util.addProperty(AUTO_URI, ATTR_FLOW_WRAP_MODE, NlPropertyType.ENUM)
    util.addProperty(AUTO_URI, ATTR_FLOW_MAX_ELEMENTS_WRAP, NlPropertyType.INTEGER)
    util.addProperty(AUTO_URI, ATTR_FLOW_HORIZONTAL_GAP, NlPropertyType.DIMENSION)
    util.addProperty(AUTO_URI, ATTR_FLOW_HORIZONTAL_BIAS, NlPropertyType.FLOAT)
    util.addProperty(AUTO_URI, ATTR_FLOW_VERTICAL_GAP, NlPropertyType.DIMENSION)
    util.addProperty(AUTO_URI, ATTR_FLOW_VERTICAL_BIAS, NlPropertyType.FLOAT)
    util.addProperty(ANDROID_URI, ATTR_ALPHA, NlPropertyType.FLOAT)

    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    builder.attachToInspector(util.inspector, util.properties)
    util.checkTitle(0, InspectorSection.COMMON.title)
    val items = util.checkTable(1).tableModel.items
    assertThat(items.map { it.name }).doesNotContain(ATTR_ALPHA)
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testViewPagerKeepsAlpha() {
    val util = InspectorTestUtil(projectRule, VIEW_PAGER.newName())
    util.addProperty(ANDROID_URI, ATTR_ALPHA, NlPropertyType.FLOAT)

    val builder = CommonAttributesInspectorBuilder(projectRule.project, util.tableUIProvider)
    builder.attachToInspector(util.inspector, util.properties)
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(1, ANDROID_URI to ATTR_ALPHA)
    assertThat(util.inspector.lines).hasSize(2)
  }
}

internal fun attachCommonSubBuilder(
  util: InspectorTestUtil,
  generator: CommonAttributesInspectorBuilder.TitleGenerator,
  attach: (MutableList<() -> List<NlPropertyItem>>) -> Unit,
) {
  val itemProviders = mutableListOf<() -> List<NlPropertyItem>>()
  attach(itemProviders)
  if (itemProviders.isNotEmpty()) {
    util.inspector.addTable(
      PropertyListTableModel { itemProviders.flatMap { it() }.distinct() },
      false,
      util.tableUIProvider.withCommonToggleEditors(),
      emptyList(),
      generator.title,
    )
  }
}
