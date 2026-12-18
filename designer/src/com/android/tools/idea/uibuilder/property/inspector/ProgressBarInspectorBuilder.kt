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
import com.android.SdkConstants.VALUE_TRUE
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.property.panel.api.PropertiesTable

class ProgressBarInspectorBuilder {

  fun attachToInspector(properties: PropertiesTable<NlPropertyItem>, itemProviders: MutableList<() -> List<NlPropertyItem>>) {
    if (!isApplicable(properties)) return

    val style = properties["", ATTR_STYLE]
    val drawable = properties[ANDROID_URI, ATTR_PROGRESS_DRAWABLE]
    val drawableInt = properties[ANDROID_URI, ATTR_INDETERMINATE_DRAWABLE]
    val tint = properties.getOrNull(ANDROID_URI, ATTR_PROGRESS_TINT)
    val tintInt = properties.getOrNull(ANDROID_URI, ATTR_INDETERMINATE_TINT)
    val max = properties[ANDROID_URI, ATTR_MAXIMUM]
    val progress = properties[ANDROID_URI, ATTR_PROGRESS]
    val indeterminate = properties[ANDROID_URI, ATTR_INDETERMINATE]

    val determinateItems = listOfNotNull(style, drawable, tint, max, progress, indeterminate)
    val indeterminateItems = listOfNotNull(style, drawableInt, tintInt, indeterminate)
    itemProviders.add { if (indeterminate.resolvedValue != VALUE_TRUE) determinateItems else indeterminateItems }
  }

  private fun isApplicable(properties: PropertiesTable<NlPropertyItem>): Boolean {
    return properties.getByNamespace(ANDROID_URI).keys.containsAll(REQUIRED_PROPERTIES) &&
      properties.getByNamespace("").keys.contains(ATTR_STYLE)
  }

  companion object {
    val REQUIRED_PROPERTIES = listOf(ATTR_PROGRESS_DRAWABLE, ATTR_INDETERMINATE_DRAWABLE, ATTR_MAXIMUM, ATTR_PROGRESS, ATTR_INDETERMINATE)
  }
}
