// Copyright (C) 2017 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.
package com.android.tools.idea.uibuilder.property.support

import com.android.SdkConstants.ATTR_ACTION_BAR_NAV_MODE
import com.android.SdkConstants.ATTR_DROPDOWN_HEIGHT
import com.android.SdkConstants.ATTR_DROPDOWN_WIDTH
import com.android.SdkConstants.ATTR_FONT_FAMILY
import com.android.SdkConstants.ATTR_ID
import com.android.SdkConstants.ATTR_LAYOUT_HEIGHT
import com.android.SdkConstants.ATTR_LAYOUT_RESOURCE_PREFIX
import com.android.SdkConstants.ATTR_LAYOUT_WIDTH
import com.android.SdkConstants.ATTR_LINE_SPACING_EXTRA
import com.android.SdkConstants.ATTR_ON_CLICK
import com.android.SdkConstants.ATTR_STYLE
import com.android.SdkConstants.ATTR_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_TEXT_SIZE
import com.android.SdkConstants.ATTR_TYPEFACE
import com.android.resources.ResourceType
import com.android.tools.dom.attrs.AttributeDefinition
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.uibuilder.model.getViewHandler
import com.android.tools.idea.uibuilder.property.NlPropertiesModel
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.property.panel.api.EnumSupport
import com.android.tools.property.panel.api.EnumSupportProvider
import com.android.tools.property.panel.api.EnumValue
import com.android.tools.property.panel.api.PropertiesModel
import com.android.tools.property.panel.api.PropertiesModelListener
import com.google.common.collect.HashBasedTable
import com.google.common.collect.Table
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import java.util.IdentityHashMap
import org.jetbrains.android.dom.AndroidDomUtil
import org.jetbrains.android.dom.navigation.NavigationSchema

private const val TEXT_APPEARANCE_SUFFIX = "TextAppearance"

/** Given a [NlPropertyItem] compute the [EnumSupport] of the attribute if applicable. */
class NlEnumSupportProvider(private val model: NlPropertiesModel) : EnumSupportProvider<NlPropertyItem> {
  private val cachedEnumSupport: Table<String, String, CachedEnumSupport> = HashBasedTable.create()

  init {
    model.addListener(
      object : PropertiesModelListener<NlPropertyItem> {
        override fun propertiesGenerated(model: PropertiesModel<NlPropertyItem>) {
          cachedEnumSupport.clear()
        }

        override fun propertyValuesChanged(model: PropertiesModel<NlPropertyItem>, childElementChanges: Boolean) {
          cachedEnumSupport.clear()
        }
      }
    )
  }

  /** Return the [EnumSupport] for the given [actual] property or null if not applicable. Must be called on the EDT. */
  @RequiresEdt
  override fun invoke(actual: NlPropertyItem): EnumSupport? {
    val property = actual.delegate ?: actual
    val support =
      cachedEnumSupport.get(property.namespace, property.name)
        ?: provideEnumSupportFromViewHandler(property.name, property.components)
        ?: getDropDownValuesFromSpecialCases(property)
        ?: property.definition?.let { provideEnumSupportFromAttributeDefinition(it) }
    if (support is CachedEnumSupport) {
      cachedEnumSupport.put(property.namespace, property.name, support)
    }
    return support
  }

  private val textSizeEnumSupport: EnumSupport by lazy {
    EnumSupport.simple("8sp", "10sp", "12sp", "14sp", "16sp", "20sp", "24sp", "34sp", "48sp", "60sp", "96sp")
  }

  private val typefaceEnumSupport: EnumSupport by lazy { EnumSupport.simple("normal", "sans", "serif", "monospace") }

  private val sizesSupport: EnumSupport by lazy { EnumSupport.simple("match_parent", "wrap_content") }

  private val actionBarNavModeEnumSupport: EnumSupport by lazy { EnumSupport.simple("standard", "list", "tabs") }

  private fun provideEnumSupportFromViewHandler(name: String, components: List<NlComponent>): EnumSupport? {
    // This is called while painting the properties table, so the values from the view handlers are read on a background thread.
    val values = model.getViewHandlerEnumValues(components)[name]
    if (values.isNullOrEmpty()) {
      return null
    }
    return EnumSupport.simple(values.map { (value, display) -> EnumValue.item(value, display) })
  }

  private fun findNlModel(components: List<NlComponent>): NlModel {
    return components[0].model
  }

  private fun getDropDownValuesFromSpecialCases(property: NlPropertyItem): EnumSupport? {
    val name = property.name
    return when {
      name.endsWith(TEXT_APPEARANCE_SUFFIX) -> TextAppearanceEnumSupport(property)
      name == ATTR_STYLE && property.namespace.isEmpty() -> return StyleEnumSupport(property)
      isIdType(property) -> IdEnumSupport(property)
      else ->
        when (name) {
          ATTR_ACTION_BAR_NAV_MODE -> actionBarNavModeEnumSupport
          ATTR_FONT_FAMILY -> getFontEnumSupport(property)
          ATTR_TYPEFACE -> typefaceEnumSupport
          ATTR_TEXT_SIZE -> textSizeEnumSupport
          ATTR_LINE_SPACING_EXTRA -> textSizeEnumSupport
          ATTR_TEXT_APPEARANCE -> TextAppearanceEnumSupport(property)
          ATTR_LAYOUT_HEIGHT,
          ATTR_LAYOUT_WIDTH,
          ATTR_DROPDOWN_HEIGHT,
          ATTR_DROPDOWN_WIDTH -> sizesSupport
          ATTR_ON_CLICK -> OnClickEnumSupport(findNlModel(property.components))
          else -> null
        }
    }
  }

  private fun isIdType(property: NlPropertyItem): Boolean {
    return property.name != ATTR_ID &&
      property.name != NavigationSchema.ATTR_DESTINATION &&
      AndroidDomUtil.getSpecialResourceTypes(property.name).contains(ResourceType.ID)
  }

  private fun getFontEnumSupport(property: NlPropertyItem): EnumSupport {
    val nlModel = findNlModel(property.components)
    val facet = nlModel.facet
    return FontEnumSupport(facet) { nlModel.configuration.resourceResolver }
  }

  private fun provideEnumSupportFromAttributeDefinition(definition: AttributeDefinition): EnumSupport? {
    if (definition.values.isEmpty()) return null
    val valuesAsList = definition.values.map { EnumValue.item(it) }
    return EnumSupport.simple(valuesAsList)
  }
}

/**
 * Returns the enum values that the view handlers provide for [components], by attribute name.
 *
 * Layout attributes (`layout_*`) are provided by the view handlers of the parents, other attributes by the view handlers of [components].
 * An attribute is only included if all view handlers agree on its values.
 *
 * Finding a view handler may read PSI (e.g. `tools:parentTag` of a `<merge>`), so this is read on a background thread with the other
 * property values, and the properties table reads the result from [NlPropertiesModel] while painting.
 *
 * A view handler that is being looked up on another thread is not known yet, and its values are missing from the result. [handlerUpdated]
 * is called on a background thread when that lookup finds the handler.
 */
@RequiresReadLock
internal fun readViewHandlerEnumValues(
  components: List<NlComponent>,
  handlerUpdated: Runnable = Runnable {},
): Map<String, Map<String, String>> {
  if (components.isEmpty()) {
    return emptyMap()
  }
  val parents = IdentityHashMap<NlComponent, NlComponent>()
  components.forEach { component -> component.parent?.let { parents[it] = it } }
  val ownValues = commonViewHandlerEnumValues(components, handlerUpdated).filterKeys { !it.startsWith(ATTR_LAYOUT_RESOURCE_PREFIX) }
  val layoutValues = commonViewHandlerEnumValues(parents.keys, handlerUpdated).filterKeys { it.startsWith(ATTR_LAYOUT_RESOURCE_PREFIX) }
  return ownValues + layoutValues
}

/** Returns the enum values that the view handlers of all [components] agree on, or an empty map if a view handler is not known. */
private fun commonViewHandlerEnumValues(
  components: Collection<NlComponent>,
  handlerUpdated: Runnable,
): Map<String, Map<String, String>> {
  var common: Map<String, Map<String, String>>? = null
  for (component in components) {
    val handler = component.getViewHandler(handlerUpdated) ?: return emptyMap()
    val values = handler.getEnumPropertyValues(component)
    common = common?.filter { (name, value) -> values[name] == value } ?: values
  }
  return common.orEmpty().filterValues { it.isNotEmpty() }
}
