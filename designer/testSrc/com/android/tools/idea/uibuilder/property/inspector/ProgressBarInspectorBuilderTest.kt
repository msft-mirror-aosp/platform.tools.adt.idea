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
package com.android.tools.idea.uibuilder.property.inspector

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_INDETERMINATE
import com.android.SdkConstants.ATTR_INDETERMINATE_DRAWABLE
import com.android.SdkConstants.ATTR_INDETERMINATE_TINT
import com.android.SdkConstants.ATTR_MAXIMUM
import com.android.SdkConstants.ATTR_PROGRESS
import com.android.SdkConstants.ATTR_PROGRESS_DRAWABLE
import com.android.SdkConstants.ATTR_PROGRESS_TINT
import com.android.SdkConstants.ATTR_STYLE
import com.android.SdkConstants.ATTR_VISIBILITY
import com.android.SdkConstants.PROGRESS_BAR
import com.android.SdkConstants.VALUE_FALSE
import com.android.SdkConstants.VALUE_TRUE
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.testutils.InspectorTestUtil
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.UIUtil
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class ProgressBarInspectorBuilderTest {
  @JvmField @Rule val projectRule = AndroidProjectRule.inMemory()

  @JvmField @Rule val edtRule = EdtRule()

  @Test
  fun testNotApplicableWhenRequiredPropertyIsMissing() {
    val util = InspectorTestUtil(projectRule, PROGRESS_BAR)
    val builder = ProgressBarInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    for (missing in ProgressBarInspectorBuilder.REQUIRED_PROPERTIES) {
      addRequiredProperties(util)
      util.removeProperty(ANDROID_URI, missing)
      attachProgressBar(builder, util, generator)
      assertThat(util.inspector.lines).isEmpty()
    }
  }

  @Test
  fun testAvailableWithRequiredPropertiesPresent() {
    val util = InspectorTestUtil(projectRule, PROGRESS_BAR)
    val builder = ProgressBarInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addRequiredProperties(util)
    attachProgressBar(builder, util, generator)
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      ANDROID_URI to ATTR_PROGRESS_DRAWABLE,
      ANDROID_URI to ATTR_MAXIMUM,
      ANDROID_URI to ATTR_PROGRESS,
      ANDROID_URI to ATTR_INDETERMINATE,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testOptionalPropertiesPresent() {
    val util = InspectorTestUtil(projectRule, PROGRESS_BAR)
    val builder = ProgressBarInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addRequiredProperties(util)
    addOptionalProperties(util)
    attachProgressBar(builder, util, generator)
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      ANDROID_URI to ATTR_PROGRESS_DRAWABLE,
      ANDROID_URI to ATTR_PROGRESS_TINT,
      ANDROID_URI to ATTR_MAXIMUM,
      ANDROID_URI to ATTR_PROGRESS,
      ANDROID_URI to ATTR_INDETERMINATE,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testInitialHiddenLines() {
    val util = InspectorTestUtil(projectRule, PROGRESS_BAR)
    val builder = ProgressBarInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addRequiredProperties(util)
    addOptionalProperties(util)
    attachProgressBar(builder, util, generator)
    assertThat(getVisibleProperties(util))
      .containsExactly(ATTR_STYLE, ATTR_PROGRESS_DRAWABLE, ATTR_PROGRESS_TINT, ATTR_MAXIMUM, ATTR_PROGRESS, ATTR_INDETERMINATE)
      .inOrder()
  }

  @Test
  fun testInitialHiddenLinesWithIndeterminateOn() {
    val util = InspectorTestUtil(projectRule, PROGRESS_BAR)
    val builder = ProgressBarInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addRequiredProperties(util)
    addOptionalProperties(util)
    util.properties[ANDROID_URI, ATTR_INDETERMINATE].value = VALUE_TRUE
    UIUtil.dispatchAllInvocationEvents()
    attachProgressBar(builder, util, generator)
    assertThat(getVisibleProperties(util))
      .containsExactly(ATTR_STYLE, ATTR_INDETERMINATE_DRAWABLE, ATTR_INDETERMINATE_TINT, ATTR_INDETERMINATE)
      .inOrder()
  }

  @Test
  fun testInitialHiddenLinesWithIndeterminateOff() {
    val util = InspectorTestUtil(projectRule, PROGRESS_BAR)
    val builder = ProgressBarInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addRequiredProperties(util)
    addOptionalProperties(util)
    util.properties[ANDROID_URI, ATTR_INDETERMINATE].value = VALUE_FALSE
    UIUtil.dispatchAllInvocationEvents()
    attachProgressBar(builder, util, generator)
    assertThat(getVisibleProperties(util))
      .containsExactly(ATTR_STYLE, ATTR_PROGRESS_DRAWABLE, ATTR_PROGRESS_TINT, ATTR_MAXIMUM, ATTR_PROGRESS, ATTR_INDETERMINATE)
      .inOrder()
  }

  @Test
  fun testUpdateHiddenLinesAfterValueChange() {
    // setup
    val util = InspectorTestUtil(projectRule, PROGRESS_BAR)
    val builder = ProgressBarInspectorBuilder()
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addRequiredProperties(util)
    addOptionalProperties(util)
    attachProgressBar(builder, util, generator)
    assertThat(getVisibleProperties(util))
      .containsExactly(ATTR_STYLE, ATTR_PROGRESS_DRAWABLE, ATTR_PROGRESS_TINT, ATTR_MAXIMUM, ATTR_PROGRESS, ATTR_INDETERMINATE)
      .inOrder()
    val tableModel = util.checkTable(1).tableModel

    // test
    util.properties[ANDROID_URI, ATTR_INDETERMINATE].value = VALUE_TRUE
    UIUtil.dispatchAllInvocationEvents()
    tableModel.refresh()
    assertThat(getVisibleProperties(util))
      .containsExactly(ATTR_STYLE, ATTR_INDETERMINATE_DRAWABLE, ATTR_INDETERMINATE_TINT, ATTR_INDETERMINATE)
      .inOrder()

    util.properties[ANDROID_URI, ATTR_INDETERMINATE].value = VALUE_FALSE
    UIUtil.dispatchAllInvocationEvents()
    tableModel.refresh()
    assertThat(getVisibleProperties(util))
      .containsExactly(ATTR_STYLE, ATTR_PROGRESS_DRAWABLE, ATTR_PROGRESS_TINT, ATTR_MAXIMUM, ATTR_PROGRESS, ATTR_INDETERMINATE)
      .inOrder()
  }

  private fun addRequiredProperties(util: InspectorTestUtil) {
    util.addProperty("", ATTR_STYLE, NlPropertyType.STYLE)
    util.addProperty(ANDROID_URI, ATTR_PROGRESS_DRAWABLE, NlPropertyType.DRAWABLE)
    util.addProperty(ANDROID_URI, ATTR_INDETERMINATE_DRAWABLE, NlPropertyType.DRAWABLE)
    util.addProperty(ANDROID_URI, ATTR_MAXIMUM, NlPropertyType.INTEGER)
    util.addProperty(ANDROID_URI, ATTR_PROGRESS, NlPropertyType.INTEGER)
    util.addProperty(ANDROID_URI, ATTR_INDETERMINATE, NlPropertyType.THREE_STATE_BOOLEAN)
    util.addProperty(ANDROID_URI, ATTR_VISIBILITY, NlPropertyType.THREE_STATE_BOOLEAN)
  }

  private fun addOptionalProperties(util: InspectorTestUtil) {
    util.addProperty(ANDROID_URI, ATTR_PROGRESS_TINT, NlPropertyType.COLOR_STATE_LIST)
    util.addProperty(ANDROID_URI, ATTR_INDETERMINATE_TINT, NlPropertyType.COLOR_STATE_LIST)
  }

  private fun getVisibleProperties(util: InspectorTestUtil): List<String> {
    return util.checkTable(1).tableModel.items.map { it.name }
  }

  private fun attachProgressBar(
    builder: ProgressBarInspectorBuilder,
    util: InspectorTestUtil,
    generator: CommonAttributesInspectorBuilder.TitleGenerator,
  ) = attachCommonSubBuilder(util, generator) { builder.attachToInspector(util.properties, it) }
}
