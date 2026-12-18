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
import com.android.SdkConstants.ATTR_CONTENT_DESCRIPTION
import com.android.SdkConstants.ATTR_FONT_FAMILY
import com.android.SdkConstants.ATTR_LINE_SPACING_EXTRA
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.ATTR_TEXT_ALIGNMENT
import com.android.SdkConstants.ATTR_TEXT_ALL_CAPS
import com.android.SdkConstants.ATTR_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_TEXT_COLOR
import com.android.SdkConstants.ATTR_TEXT_SIZE
import com.android.SdkConstants.ATTR_TEXT_STYLE
import com.android.SdkConstants.ATTR_TYPEFACE
import com.android.SdkConstants.AUTO_URI
import com.android.SdkConstants.TOOLS_URI
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.idea.uibuilder.property.inspector.TextViewInspectorBuilder.Companion.REQUIRED_PROPERTIES
import com.android.tools.property.panel.api.InspectorBuilder
import com.android.tools.property.panel.api.PropertiesTable

/**
 * An [InspectorBuilder] for all widgets that are based on a TextView.
 *
 * The attributes for a TextView are shown only if all the [REQUIRED_PROPERTIES] are available.
 *
 * There are 2 attributes that may or may not be present: [ATTR_FONT_FAMILY] and [ATTR_TEXT_ALIGNMENT]. They are present if the
 * minSdkVersion is high enough or if AppCompat is used.
 */
class TextViewInspectorBuilder {

  fun attachToInspector(properties: PropertiesTable<NlPropertyItem>, itemProviders: MutableList<() -> List<NlPropertyItem>>) {
    if (!isApplicable(properties)) return

    val items =
      listOfNotNull(
        properties[ANDROID_URI, ATTR_TEXT],
        properties.getOrNull(TOOLS_URI, ATTR_TEXT) ?: properties[ANDROID_URI, ATTR_TEXT].designProperty,
        properties[ANDROID_URI, ATTR_CONTENT_DESCRIPTION],
        properties[ANDROID_URI, ATTR_TEXT_APPEARANCE],
        properties.getOrNull(ANDROID_URI, ATTR_FONT_FAMILY) ?: properties.getOrNull(AUTO_URI, ATTR_FONT_FAMILY),
        properties[ANDROID_URI, ATTR_TYPEFACE],
        properties[ANDROID_URI, ATTR_TEXT_SIZE],
        properties[ANDROID_URI, ATTR_LINE_SPACING_EXTRA],
        properties[ANDROID_URI, ATTR_TEXT_COLOR],
        properties[ANDROID_URI, ATTR_TEXT_STYLE],
        properties.getOrNull(ANDROID_URI, ATTR_TEXT_ALIGNMENT),
      )
    itemProviders.add { items }
  }

  companion object {
    val REQUIRED_PROPERTIES =
      listOf(
        ATTR_TEXT,
        ATTR_CONTENT_DESCRIPTION,
        ATTR_TEXT_APPEARANCE,
        ATTR_TYPEFACE,
        ATTR_TEXT_SIZE,
        ATTR_LINE_SPACING_EXTRA,
        ATTR_TEXT_STYLE,
        ATTR_TEXT_ALL_CAPS,
        ATTR_TEXT_COLOR,
      )

    fun isApplicable(properties: PropertiesTable<NlPropertyItem>): Boolean {
      return properties.getByNamespace(ANDROID_URI).keys.containsAll(REQUIRED_PROPERTIES)
    }
  }
}
