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

import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.tools.idea.common.model.NlComponent
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlTag
import com.intellij.util.concurrency.annotations.RequiresReadLock

// Stateless helpers that read the value of an NlPropertyItem from its components.
//
// A property can be shown for several selected components at once. All helpers here return the
// common value of the property on the selected components, or null if the property is unset on
// any of them or the components disagree.

/**
 * Returns the value of [property] read from the XML of its components. Pending transaction values are not applied; use [applyPendingValues]
 * on the result for that.
 *
 * If a component has no valid XML tag, the value is taken from the component instead.
 */
@RequiresReadLock
internal fun readXmlValue(property: NlPropertyItem): String? =
  combineComponentValues(property.components) { component ->
    val tag = component.backend.tag
    if (tag != null && tag.isValid) {
      tag.getAttributeValue(property.name, property.namespace)
    } else {
      component.getLiveAttributeWithoutStyleResolution(property.namespace, property.name)
    }
  }

/**
 * Returns the value of [property] from the components themselves: pending transaction values first, then the render snapshot, falling back
 * to the XML if a component has no snapshot.
 */
@RequiresReadLock
internal fun readLiveValue(property: NlPropertyItem): String? =
  combineComponentValues(property.components) { component ->
    component.getLiveAttributeWithoutStyleResolution(property.namespace, property.name)
  }

/**
 * Returns the value of [property] from the render snapshot of its components, with pending transaction values applied. Never reads PSI, so
 * it is safe to call during paint.
 */
internal fun readValueWithoutPsi(property: NlPropertyItem): String? =
  combineComponentValues(property.components) { component ->
    component.withPendingValue(property, component.getSnapshotAttribute(property.namespace, property.name))
  }

/**
 * Returns [cachedValue], a previously read value of [property], with pending transaction values of its components applied. Never reads PSI,
 * so it is safe to call during paint.
 */
internal fun applyPendingValues(property: NlPropertyItem, cachedValue: String?): String? =
  combineComponentValues(property.components) { component -> component.withPendingValue(property, cachedValue) }

/**
 * Returns the XML namespace prefixes declared on the tag of [component] and its parent tags, as a [ResourceNamespace.Resolver] that can be
 * used without read access.
 */
@RequiresReadLock
internal fun readNamespaceResolver(component: NlComponent): ResourceNamespace.Resolver {
  val tag = component.backend.tag
  if (tag == null || !tag.isValid) {
    return ResourceNamespace.Resolver.EMPTY_RESOLVER
  }
  val prefixToUri = mutableMapOf<String, String>()
  val uriToPrefix = mutableMapOf<String, String>()
  var current: XmlTag? = PsiTreeUtil.getParentOfType(tag, XmlTag::class.java, false)
  while (current != null) {
    for ((prefix, uri) in current.localNamespaceDeclarations) {
      // The innermost declaration of a prefix wins, as in XML.
      if (prefix.isNotEmpty() && uri.isNotEmpty() && prefixToUri.putIfAbsent(prefix, uri) == null) {
        uriToPrefix.putIfAbsent(uri, prefix)
      }
    }
    current = current.parentTag
  }
  if (prefixToUri.isEmpty()) {
    return ResourceNamespace.Resolver.EMPTY_RESOLVER
  }
  return SnapshotNamespaceResolver(prefixToUri, uriToPrefix)
}

/** Immutable [ResourceNamespace.Resolver] over namespace declarations read by [readNamespaceResolver]. */
private data class SnapshotNamespaceResolver(
  private val prefixToUri: Map<String, String>,
  private val uriToPrefix: Map<String, String>,
) : ResourceNamespace.Resolver {
  override fun uriToPrefix(namespaceUri: String): String? = uriToPrefix[namespaceUri]

  override fun prefixToUri(namespacePrefix: String): String? = prefixToUri[namespacePrefix]
}

/**
 * Returns the value [valueOf] returns for every component in [components], or null if [components] is empty, any component returns null, or
 * the components return different values.
 */
private inline fun combineComponentValues(components: List<NlComponent>, valueOf: (NlComponent) -> String?): String? {
  var combined: String? = null
  for (component in components) {
    val value = valueOf(component) ?: return null
    if (combined != null && value != combined) {
      return null
    }
    combined = value
  }
  return combined
}

/** Returns the pending transaction value of [property] on this component, or [value] if there is none. */
private fun NlComponent.withPendingValue(property: NlPropertyItem, value: String?): String? {
  val transaction = attributeTransaction ?: return value
  return transaction.getPendingAttributeOrDefault(property.namespace, property.name, value)
}
