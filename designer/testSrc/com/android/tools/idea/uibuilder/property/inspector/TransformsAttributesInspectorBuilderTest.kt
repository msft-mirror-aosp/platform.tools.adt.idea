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
package com.android.tools.idea.uibuilder.property.inspector

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_ALPHA
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.TEXT_VIEW
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.support.NlEnumSupportProvider
import com.android.tools.idea.uibuilder.property.testutils.InspectorTestUtil
import com.android.tools.property.panel.impl.model.util.FakeLineType
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class TransformsAttributesInspectorBuilderTest {

  @JvmField @Rule val projectRule = AndroidProjectRule.inMemory()

  @JvmField @Rule val edtRule = EdtRule()

  @Test
  fun testTransformsTable() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    val transformAttrs =
      listOf("rotation", "rotationX", "rotationY", "scaleX", "scaleY", "translationX", "translationY", "translationZ", ATTR_ALPHA)
    transformAttrs.forEach { util.addProperty(ANDROID_URI, it, NlPropertyType.FLOAT) }
    val builder = TransformsAttributesInspectorBuilder(util.model, NlEnumSupportProvider(util.model))
    builder.attachToInspector(util.inspector, util.properties)

    util.checkTitle(0, InspectorSection.TRANSFORMS.title)
    // 1: TransformsPanel component
    util.checkTableItems(2, *transformAttrs.map { ANDROID_URI to it }.toTypedArray())
    assertThat(util.inspector.lines).hasSize(3)
  }

  @Test
  fun testNoEmptyTableWhenTransformAttributesAbsent() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    util.addProperty(ANDROID_URI, ATTR_TEXT, NlPropertyType.STRING)
    val builder = TransformsAttributesInspectorBuilder(util.model, NlEnumSupportProvider(util.model))
    builder.attachToInspector(util.inspector, util.properties)

    util.checkTitle(0, InspectorSection.TRANSFORMS.title)
    assertThat(util.inspector.lines).hasSize(2)
    assertThat(util.inspector.lines.none { it.type == FakeLineType.TABLE }).isTrue()
  }

  @Test
  fun testEmptyPropertiesAddsNothing() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    val builder = TransformsAttributesInspectorBuilder(util.model, NlEnumSupportProvider(util.model))
    builder.attachToInspector(util.inspector, util.properties)

    assertThat(util.inspector.lines).isEmpty()
  }

  @Test
  fun testPartialSubsetPreservesCuratedOrder() {
    val util = InspectorTestUtil(projectRule, TEXT_VIEW)
    util.addProperty(ANDROID_URI, ATTR_ALPHA, NlPropertyType.FLOAT)
    util.addProperty(ANDROID_URI, "rotation", NlPropertyType.FLOAT)
    util.addProperty(ANDROID_URI, "scaleX", NlPropertyType.FLOAT)
    val builder = TransformsAttributesInspectorBuilder(util.model, NlEnumSupportProvider(util.model))
    builder.attachToInspector(util.inspector, util.properties)

    util.checkTitle(0, InspectorSection.TRANSFORMS.title)
    util.checkTableItems(2, ANDROID_URI to "rotation", ANDROID_URI to "scaleX", ANDROID_URI to ATTR_ALPHA)
    assertThat(util.inspector.lines).hasSize(3)
  }
}
