/*
 * Copyright (C) 2020 The Android Open Source Project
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

import com.android.AndroidXConstants
import com.android.SdkConstants
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.uibuilder.model.isOrHasSuperclass
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.property.panel.api.PropertiesTable

/** Provides a custom set of editors for ConstraintLayout's flow in the Property Panel. */
class ConstraintLayoutFlowInspectorBuilder {

  fun attachToInspector(properties: PropertiesTable<NlPropertyItem>, itemProviders: MutableList<() -> List<NlPropertyItem>>) {
    if (!isApplicable(properties)) return

    val items =
      listOfNotNull(
        properties.getOrNull(SdkConstants.ANDROID_URI, SdkConstants.ATTR_ORIENTATION),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_WRAP_MODE),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_MAX_ELEMENTS_WRAP),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_HORIZONTAL_ALIGN),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_HORIZONTAL_GAP),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_HORIZONTAL_BIAS),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_HORIZONTAL_STYLE),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_VERTICAL_ALIGN),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_VERTICAL_GAP),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_VERTICAL_BIAS),
        properties.getOrNull(SdkConstants.AUTO_URI, SdkConstants.ATTR_FLOW_VERTICAL_STYLE),
      )
    if (items.isNotEmpty()) {
      itemProviders.add { items }
    }
  }

  companion object {
    fun isApplicable(properties: PropertiesTable<NlPropertyItem>): Boolean {
      val components: List<NlComponent> = properties.first?.components ?: return false
      if (components.isEmpty()) return false
      return components.all { it.isOrHasSuperclass(AndroidXConstants.CLASS_CONSTRAINT_LAYOUT_FLOW) }
    }
  }
}
