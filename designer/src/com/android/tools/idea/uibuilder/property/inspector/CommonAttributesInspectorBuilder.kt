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
import com.android.SdkConstants.ATTR_ALPHA
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.property.panel.api.InspectorBuilder
import com.android.tools.property.panel.api.InspectorLineModel
import com.android.tools.property.panel.api.InspectorPanel
import com.android.tools.property.panel.api.PropertiesTable
import com.android.tools.property.panel.api.TableUIProvider
import com.google.common.annotations.VisibleForTesting
import com.intellij.openapi.project.Project

class CommonAttributesInspectorBuilder(project: Project, tableUIProvider: TableUIProvider) : InspectorBuilder<NlPropertyItem> {

  private val commonTableUIProvider = tableUIProvider.withCommonToggleEditors()
  private val viewInspector = ViewInspectorBuilder(project)
  private val textInspector = TextViewInspectorBuilder()
  private val progressBarInspector = ProgressBarInspectorBuilder()
  private val constraintLayoutFlowInspector = ConstraintLayoutFlowInspectorBuilder()

  override fun resetCache() {
    viewInspector.resetCache()
    commonTableUIProvider.resetCache()
  }

  override fun attachToInspector(inspector: InspectorPanel, properties: PropertiesTable<NlPropertyItem>) {
    commonTableUIProvider.resetCache()
    if (!InspectorSection.COMMON.visible) {
      return
    }
    val generator = TitleGenerator(inspector)
    val itemProviders = mutableListOf<() -> List<NlPropertyItem>>()
    viewInspector.attachToInspector(inspector, properties, itemProviders) { generator.title }
    textInspector.attachToInspector(properties, itemProviders)
    progressBarInspector.attachToInspector(properties, itemProviders)
    constraintLayoutFlowInspector.attachToInspector(properties, itemProviders)
    // Flow is a VirtualLayout helper, so android:alpha is omitted from Common Attributes.
    if ((itemProviders.isNotEmpty() || generator.titleAdded) && !ConstraintLayoutFlowInspectorBuilder.isApplicable(properties)) {
      properties.getOrNull(ANDROID_URI, ATTR_ALPHA)?.let { alpha -> itemProviders.add { listOf(alpha) } }
    }
    if (itemProviders.isNotEmpty()) {
      val tableModel = PropertyListTableModel { itemProviders.flatMap { it() }.distinct() }
      inspector.addTable(tableModel, false, commonTableUIProvider, emptyList(), generator.title)
    }
  }

  @VisibleForTesting
  class TitleGenerator(val inspector: InspectorPanel) {
    private var titleHolder: InspectorLineModel? = null

    val titleAdded: Boolean
      get() = titleHolder != null

    val title: InspectorLineModel
      get() = titleHolder ?: inspector.addExpandableTitle(InspectorSection.COMMON.title).also { titleHolder = it }
  }
}
