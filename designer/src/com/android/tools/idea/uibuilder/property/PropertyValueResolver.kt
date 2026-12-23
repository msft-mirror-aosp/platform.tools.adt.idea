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
import com.android.SdkConstants.ATTR_THEME
import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.ide.common.rendering.api.ResourceReference
import com.android.ide.common.rendering.api.ResourceValue
import com.android.ide.common.rendering.api.StyleResourceValue
import com.android.ide.common.resources.ResourceResolver
import com.android.ide.common.resources.parseColor
import com.android.resources.ResourceType
import com.android.resources.ResourceUrl
import com.android.tools.adtui.model.stdui.EditingErrorCategory
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.res.RESOURCE_ICON_SIZE
import com.android.tools.idea.res.resolveAsIcon
import com.android.tools.idea.res.resolveColor
import com.android.tools.idea.uibuilder.property.support.readViewHandlerEnumValues
import com.android.tools.property.panel.api.PropertiesTable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.text.nullize
import com.intellij.util.ui.ColorIcon
import java.awt.Color
import java.util.concurrent.CancellationException
import javax.swing.Icon
import org.jetbrains.android.facet.AndroidFacet

/**
 * Resolves Android resource references, colors, and swatch icons using a consistent [ResourceResolver], [ResourceNamespace.Resolver], and
 * optional `android:theme` overlay for a component selection.
 */
internal class PropertyValueResolver(
  private val resolver: ResourceResolver?,
  private val namespaceResolver: ResourceNamespace.Resolver,
  private val facet: AndroidFacet,
  private val themeOverlayAttribute: () -> String?,
) {
  /** Whether the resources are loaded. If not, no reference can be resolved. */
  val hasResolver: Boolean
    get() = resolver != null

  /**
   * The style of the `android:theme` overlay, or null if references are resolved without an overlay: there is no `android:theme`, it is not
   * a valid reference, or its style is not found (which includes having no [resolver]).
   *
   * This is computed once. That is safe while this instance is in use, also on other threads: [resolver] never changes, so a new
   * [PropertyValueResolver] is created when the resources or the theme change.
   */
  private val themeOverlayStyle: StyleResourceValue? by lazy {
    val themeOverlayUrl = themeOverlayAttribute()?.let { ResourceUrl.parse(it) } ?: return@lazy null
    val namespace =
      ResourceNamespace.fromNamespacePrefix(
        themeOverlayUrl.namespace,
        ResourceNamespace.RES_AUTO,
        ResourceNamespace.Resolver.EMPTY_RESOLVER,
      )
    val themeReference =
      themeOverlayUrl.resolve(namespace ?: ResourceNamespace.RES_AUTO, ResourceNamespace.Resolver.EMPTY_RESOLVER) ?: return@lazy null
    resolver?.getStyle(themeReference)
  }

  fun resolveValue(value: String?): String? = resolveValue(asResourceValue(value)) ?: value

  fun resolveDefaultValue(defValue: ResourceValue?): String? = resolveValue(asResourceValue(defValue?.reference) ?: defValue)

  fun resolveColorIcon(value: String?): Icon? {
    if (value == null) {
      return null
    }
    if (!isReferenceValue(value)) {
      return parseLiteralColorIcon(value)
    }
    val resValue = asResourceValue(value) ?: return null
    return resolver?.resolveAsIcon(resValue, facet)
  }

  fun resolveValueAsReference(value: String?): ResourceReference? {
    if (value == null) return null
    return ResourceUrl.parse(value)?.resolve(ResourceNamespace.RES_AUTO, namespaceResolver)
  }

  fun resolveValueAsColor(value: String?): Color? {
    if (value != null && !isReferenceValue(value)) {
      return parseColor(value)
    }
    val resValue = asResourceValue(value) ?: return null
    return resolver?.resolveColor(resValue, facet.module.project)
  }

  fun asResourceValue(value: String?): ResourceValue? = asResourceValue(resolveValueAsReference(value))

  /** Resolves [reference] from a theme overlay if the component declares one via `android:theme`. Returns null if there is no overlay. */
  private fun asResourceValueFromOverlay(reference: ResourceReference?): ResourceValue? {
    if (reference?.resourceType != ResourceType.ATTR) return null
    val style = themeOverlayStyle ?: return null
    return resolver?.findItemInStyle(style, reference)
  }

  private fun asResourceValue(reference: ResourceReference?): ResourceValue? {
    if (reference == null) {
      return null
    }
    return if (reference.resourceType == ResourceType.ATTR) {
      val resValue = asResourceValueFromOverlay(reference) ?: resolver?.findItemInTheme(reference) ?: return null
      resolver?.resolveResValue(resValue)
    } else {
      resolver?.getResolvedResource(reference)
    }
  }

  private fun resolveValue(resValue: ResourceValue?): String? {
    if (resValue == null) {
      return null
    }
    when (resValue.resourceType) {
      ResourceType.BOOL,
      ResourceType.DIMEN,
      ResourceType.FRACTION,
      ResourceType.STYLE_ITEM, // Hack for default values from LayoutLib
      ResourceType.INTEGER,
      ResourceType.STRING ->
        (resValue.rawXmlValue ?: resValue.value)?.let {
          return it
        }
      ResourceType.COLOR -> if (resValue.value?.startsWith("#") == true) return resValue.value
      else -> {}
    }
    // The value of the remaining resource types are file names or ids.
    // We don't want to show the file names and the ids don't have a value.
    // Instead show the url of this resolved resource.
    return resValue.asReference().getRelativeResourceUrl(ResourceNamespace.RES_AUTO, namespaceResolver).toString()
  }

  companion object {
    fun forComponent(
      component: NlComponent?,
      facet: AndroidFacet,
      namespaceResolver: ResourceNamespace.Resolver,
      resolver: ResourceResolver?,
      themeOverlayAttribute: () -> String? = { component?.getAttribute(ANDROID_URI, ATTR_THEME) },
    ): PropertyValueResolver = PropertyValueResolver(resolver, namespaceResolver, facet, themeOverlayAttribute)
  }
}

internal fun isReferenceValue(value: String?): Boolean =
  value != null && (value.startsWith("?") || value.startsWith("@") && ResourceUrl.parse(value)?.type != ResourceType.ID)

internal fun parseLiteralColorIcon(value: String?): Icon? {
  if (value == null || isReferenceValue(value)) {
    return null
  }
  val color = parseColor(value) ?: return null
  return JBUIScale.scaleIcon(ColorIcon(RESOURCE_ICON_SIZE, color, false))
}

/**
 * Reads a [PropertyValueSnapshot] of [properties] for [components] without resolving `@Slow` resource/drawable swatch icons. Literal hex
 * color icons are parsed synchronously; call [resolveSnapshotColorIcons] outside the read lock to fill in reference swatch icons without
 * risking read-lock deadlocks in [GutterIconCache].
 */
@RequiresReadLock
internal fun readValueSnapshotWithoutIcons(
  components: List<NlComponent>,
  properties: PropertiesTable<NlPropertyItem>,
  defaultValueProvider: DefaultPropertyValueProvider? = null,
  resolver: ResourceResolver? = null,
): Pair<PropertyValueSnapshot, PropertyValueResolver?> {
  if (components.isEmpty()) {
    return PropertyValueSnapshot(emptyList(), emptyMap(), ResourceNamespace.Resolver.EMPTY_RESOLVER, hasResolver = resolver != null) to null
  }
  val firstComponent = components.first()
  val namespaceResolver = readNamespaceResolver(firstComponent)
  val firstProperty =
    properties.first
      ?: return PropertyValueSnapshot(components.toList(), emptyMap(), namespaceResolver, hasResolver = resolver != null) to null
  val model = firstProperty.model
  val themeOverlay = readThemeOverlay(firstComponent)
  val valueResolver =
    PropertyValueResolver.forComponent(
      component = firstComponent,
      facet = model.facet,
      namespaceResolver = namespaceResolver,
      resolver = resolver,
      themeOverlayAttribute = { themeOverlay },
    )
  val values = buildMap {
    for (property in properties.values) {
      ProgressManager.checkCanceled()
      val rawValue = readXmlValue(property)
      val defaultValue = defaultValueProvider?.provideDefaultValue(property) { valueResolver.resolveDefaultValue(it) }
      val resolvedValue = rawValue?.let { valueResolver.resolveValue(it) }
      if (rawValue != null || defaultValue != null) {
        val colorIcon = if (property.colorButton != null) parseLiteralColorIcon(rawValue ?: defaultValue) else null
        // Validate here, where PSI can be read, so the panel can show the result without reading PSI while painting.
        val validation = rawValue?.nullize()?.let { validateForSnapshot(property, it, valueResolver) }
        put(property, CachedPropertyValue(rawValue, resolvedValue, defaultValue, colorIcon, validation))
      }
    }
  }
  // A custom view handler is found with an index lookup. If it is not known now, read the values again when it is: when a lookup on
  // another thread finds it, or when indexing finishes.
  val viewHandlerEnumValues = readViewHandlerEnumValues(components) { model.refreshValuesWhenSmart() }
  if (DumbService.isDumb(model.project)) {
    model.refreshValuesWhenSmart()
  }
  return PropertyValueSnapshot(
    components.toList(),
    values,
    namespaceResolver,
    hasResolver = resolver != null,
    viewHandlerEnumValues = viewHandlerEnumValues,
  ) to valueResolver
}

/**
 * Validates the saved [value] of [property] for a snapshot. A failure is logged and gives no validation result: it must not fail the
 * snapshot, which would leave the properties panel without the values of all properties.
 */
private fun validateForSnapshot(
  property: NlPropertyItem,
  value: String,
  valueResolver: PropertyValueResolver,
): Pair<EditingErrorCategory, String>? =
  try {
    property.validateWithoutLint(value) { valueResolver }
  } catch (e: ProcessCanceledException) {
    throw e
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Logger.getInstance(PropertyValueSnapshot::class.java).warn("Failed to validate the value of ${property.name}", e)
    null
  }

/** Returns true if [snapshot] contains any color/drawable reference property whose swatch icon needs asynchronous resolution. */
internal fun hasUnresolvedColorIcons(snapshot: PropertyValueSnapshot): Boolean =
  snapshot.hasResolver &&
    snapshot.values.any { (property, entry) ->
      property.colorButton != null && isReferenceValue(entry.rawValue ?: entry.defaultValue)
    }

/**
 * Resolves `@Slow` color/drawable reference swatch icons for [snapshot] using [valueResolver]. Must be called outside a caller-held read
 * lock so [GutterIconCache.getIcon] cannot deadlock against pending write actions.
 */
internal fun resolveSnapshotColorIcons(
  snapshot: PropertyValueSnapshot,
  valueResolver: PropertyValueResolver?,
  isCancelled: () -> Boolean = { false },
): PropertyValueSnapshot {
  if (valueResolver == null || !hasUnresolvedColorIcons(snapshot)) {
    return snapshot
  }
  val updated =
    buildMap(snapshot.values.size) {
      for ((property, entry) in snapshot.values) {
        if (isCancelled()) {
          return snapshot
        }
        val iconValue = if (property.colorButton != null) entry.rawValue ?: entry.defaultValue else null
        val colorIcon =
          if (iconValue != null && isReferenceValue(iconValue)) {
            valueResolver.resolveColorIcon(iconValue)
          } else {
            entry.colorIcon
          }
        put(property, entry.copy(colorIcon = colorIcon))
      }
    }
  return snapshot.copy(values = updated)
}

@RequiresReadLock
internal fun readThemeOverlay(component: NlComponent?): String? {
  if (component == null) return null
  val tag = component.backend.tag
  return if (tag != null && tag.isValid) {
    tag.getAttributeValue(ATTR_THEME, ANDROID_URI)
  } else {
    component.getAttribute(ANDROID_URI, ATTR_THEME)
  }
}
