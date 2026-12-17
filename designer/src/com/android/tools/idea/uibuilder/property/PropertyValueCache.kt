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
import com.android.tools.idea.common.model.NlModel
import com.android.tools.property.panel.api.PropertiesTable
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.TestOnly
import org.jetbrains.concurrency.CancellablePromise

/** Property values and XML namespace declarations read from the XML of [components] on a background thread. */
internal data class PropertyValueSnapshot(
  val components: List<NlComponent>,
  val values: Map<NlPropertyItem, String>,
  val namespaceResolver: ResourceNamespace.Resolver,
)

/** Reads a [PropertyValueSnapshot] of [properties] for [components]. */
@RequiresReadLock
internal fun readValueSnapshot(components: List<NlComponent>, properties: PropertiesTable<NlPropertyItem>): PropertyValueSnapshot {
  if (components.isEmpty()) {
    return PropertyValueSnapshot(emptyList(), emptyMap(), ResourceNamespace.Resolver.EMPTY_RESOLVER)
  }
  val values = buildMap {
    for (property in properties.values) {
      readXmlValue(property)?.let { put(property, it) }
    }
  }
  return PropertyValueSnapshot(components.toList(), values, readNamespaceResolver(components.first()))
}

/**
 * Values of the properties shown in the Attributes panel, for use on the EDT.
 *
 * The panel is painted on the EDT, where read locks are not allowed, and IntelliJ is moving toward EDT code without read access in general.
 * So EDT code must never read PSI. This cache holds a [PropertyValueSnapshot] read on a background thread, plus the values written by
 * [NlPropertiesModel.setPropertyValue] that have not reached the XML yet.
 *
 * The cache is refreshed by [NlPropertiesModel] on PSI changes to the active layout file, when the [NlModel] reports a change, after
 * [NlPropertiesModel.setPropertyValue], and on explicit [NlPropertiesModel.refreshValues] calls.
 *
 * Every method except [clear] must be called on the EDT. Background threads read the live component value directly (see [readLiveValue])
 * and never use this class. [value] and [namespaceResolver] check the thread at run time instead of using `@RequiresEdt`: their callers
 * also run on background threads and only use this class on the EDT, which lint cannot see.
 *
 * @param parentDisposable cancels pending refreshes when disposed
 * @param onValuesChanged called on the EDT when a refresh found different values
 */
internal class PropertyValueCache(private val parentDisposable: Disposable, private val onValuesChanged: () -> Unit) {
  /** A value that [NlPropertiesModel.setPropertyValue] accepted but has not written to the XML yet. */
  class PendingWrite(val properties: List<NlPropertyItem>, val components: List<NlComponent>, val value: String?)

  /** The components whose values are cached. Empty when nothing is shown. */
  private var components: List<NlComponent> = emptyList()
  private var snapshot: PropertyValueSnapshot? = null
  /** Pending writes keyed by (property, components) because [NlPropertyItem.equals] ignores components. */
  private val pendingWrites = mutableMapOf<Pair<NlPropertyItem, List<NlComponent>>, PendingWrite>()

  /**
   * Incremented whenever the cached values are replaced, so a refresh or a deferred [clear] that started earlier is ignored. Volatile
   * because [clear] reads it off the EDT.
   */
  @Volatile private var generation = 0

  /** Set when a refresh must call [onValuesChanged] even if the values did not change. Kept across refreshes that replace each other. */
  private var notifyPending = false

  /** The most recent refresh, so tests can wait for it. */
  @get:TestOnly
  var lastRefresh: CancellablePromise<PropertyValueSnapshot>? = null
    private set

  /** Start caching values for [snapshot], which was just read for newly selected components. */
  @RequiresEdt
  fun show(snapshot: PropertyValueSnapshot) {
    replaceValues()
    components = snapshot.components
    this.snapshot = snapshot
  }

  /**
   * Forget all values, for example when the panel is hidden or the design surface goes away.
   *
   * Disposal and test setup do not always happen on the EDT, so this may be called on any thread; off the EDT the cache is cleared later on
   * the EDT.
   */
  fun clear() {
    val app = ApplicationManager.getApplication()
    if (!app.isDispatchThread) {
      // Skip the clear if newer values were shown in the meantime. Clear even while a modal dialog is open.
      val clearedGeneration = generation
      app.invokeLater({ if (generation == clearedGeneration) clear() }, ModalityState.any())
      return
    }
    replaceValues()
    components = emptyList()
    snapshot = null
    pendingWrites.clear()
  }

  /** Cancels the running refresh, and makes sure that refreshes and deferred clears that started earlier are ignored. */
  private fun replaceValues() {
    generation++
    notifyPending = false
    lastRefresh?.cancel()
    lastRefresh = null
  }

  /**
   * Returns the value of [property] with pending transaction values applied.
   *
   * Before the first snapshot for the components of [property] is available, the value is read from the render snapshot of the components.
   * This never reads PSI or takes a read lock.
   */
  fun value(property: NlPropertyItem): String? {
    ThreadingAssertions.assertEventDispatchThread()
    pendingWrites[property to property.components]?.let {
      return applyPendingValues(property, it.value)
    }
    val snapshot = snapshot
    if (snapshot != null && snapshot.components == property.components) {
      return applyPendingValues(property, snapshot.values[property])
    }
    return readValueWithoutPsi(property)
  }

  /** Returns the XML namespace declarations visible from [component], or null if they are not cached. Must be called on the EDT. */
  fun namespaceResolver(component: NlComponent?): ResourceNamespace.Resolver? {
    ThreadingAssertions.assertEventDispatchThread()
    return snapshot?.takeIf { component != null && it.components.firstOrNull() == component }?.namespaceResolver
  }

  /**
   * Records that [value] will be written to [properties] of [components]. [value] is returned by [value] until [endWrite] is called with
   * the returned [PendingWrite].
   */
  @RequiresEdt
  fun beginWrite(properties: List<NlPropertyItem>, components: List<NlComponent>, value: String?): PendingWrite {
    val write = PendingWrite(properties, components, value)
    properties.forEach { pendingWrites[it to components] = write }
    return write
  }

  /** Records that [write] has finished. If [written] is false, the write failed and the cached values are kept as they were. */
  @RequiresEdt
  fun endWrite(write: PendingWrite, written: Boolean) {
    // A later write to the same property and components may still be pending; leave that one in place.
    write.properties.forEach { pendingWrites.remove(it to write.components, write) }
    if (!written) {
      return
    }
    val snapshot = snapshot ?: return
    if (snapshot.components == write.components) {
      val values = snapshot.values.toMutableMap()
      for (property in write.properties) {
        if (write.value != null) values[property] = write.value else values.remove(property)
      }
      this.snapshot = snapshot.copy(values = values)
    }
  }

  /**
   * Re-reads the values of [properties] for the shown components on a background thread and calls [onValuesChanged] if they changed.
   *
   * A newer refresh cancels an older one. IntelliJ restarts the read if a write action happens before the result is delivered, so a refresh
   * never delivers XML that was read before a write.
   *
   * If [alwaysNotify] is true, [onValuesChanged] is called even if the values are unchanged. Use it after a write: the cache already holds
   * the written value, but editors other than the one that made the change have not been updated, and a failed write must be undone.
   */
  @RequiresEdt
  fun refresh(properties: PropertiesTable<NlPropertyItem>, alwaysNotify: Boolean = false) {
    val components = components
    if (components.isEmpty() || properties.isEmpty) {
      return
    }
    notifyPending = notifyPending || alwaysNotify
    val refreshGeneration = generation
    lastRefresh =
      ReadAction.nonBlocking<PropertyValueSnapshot> { readValueSnapshot(components, properties) }
        .coalesceBy(this)
        .expireWith(parentDisposable)
        .finishOnUiThread(ModalityState.defaultModalityState()) { if (generation == refreshGeneration) apply(it) }
        .submit(AppExecutorUtil.getAppExecutorService())
  }

  private fun apply(newSnapshot: PropertyValueSnapshot) {
    val previous = snapshot
    snapshot = newSnapshot
    val changed = previous?.values != newSnapshot.values || previous.namespaceResolver != newSnapshot.namespaceResolver
    if (changed || notifyPending) {
      notifyPending = false
      onValuesChanged()
    }
  }
}
