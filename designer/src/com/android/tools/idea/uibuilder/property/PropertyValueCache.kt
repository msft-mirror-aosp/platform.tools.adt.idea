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
import com.android.tools.adtui.model.stdui.EditingErrorCategory
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.property.panel.api.PropertiesTable
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.Disposer
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresEdt
import java.util.concurrent.CancellationException
import javax.swing.Icon
import org.jetbrains.annotations.TestOnly
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.CancellablePromise

/** Values, swatch icon, and validation of a single [NlPropertyItem] read on a background thread for EDT painting. */
internal data class CachedPropertyValue(
  val rawValue: String? = null,
  val resolvedValue: String? = null,
  val defaultValue: String? = null,
  val colorIcon: Icon? = null,
  /** The result of [NlPropertyItem.validateWithoutLint] for [rawValue]: null if the value is valid and lint issues decide. */
  val validation: Pair<EditingErrorCategory, String>? = null,
)

/**
 * Property values, swatch icons, XML namespace declarations, and view handler enum values read for [components] on a background thread.
 *
 * @property viewHandlerEnumValues the enum values from the view handlers of [components] (or of their parents for layout attributes), by
 *   attribute name. See [readViewHandlerEnumValues].
 */
internal data class PropertyValueSnapshot(
  val components: List<NlComponent>,
  val values: Map<NlPropertyItem, CachedPropertyValue>,
  val namespaceResolver: ResourceNamespace.Resolver,
  val hasResolver: Boolean = false,
  val viewHandlerEnumValues: Map<String, Map<String, String>> = emptyMap(),
)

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
 * and never use this class. [value], [resolvedValue], [defaultValue], and [colorIcon] check the thread at run time instead of using
 * `@RequiresEdt`: their callers also run on background threads and only use this class on the EDT, which lint cannot see. [validation] and
 * [namespaceResolver] are only called on the EDT.
 *
 * @param parentDisposable cancels pending refreshes when disposed
 * @param onViewHandlerEnumValuesChanged called on the EDT instead of [onValuesChanged] when a refresh found different view handler enum
 *   values. Editors capture their EnumSupport when they are created, so they must be recreated. If null, [onValuesChanged] is called.
 * @param onValuesChanged called on the EDT when a refresh found different values
 */
internal class PropertyValueCache(
  private val parentDisposable: Disposable,
  private val onViewHandlerEnumValuesChanged: (() -> Unit)? = null,
  private val onValuesChanged: () -> Unit,
) {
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

  @Volatile private var isDisposed = false

  /** The most recent refresh, so tests can wait for it. */
  @get:TestOnly
  @Volatile
  var lastRefresh: CancellablePromise<PropertyValueSnapshot>? = null
    private set

  init {
    Disposer.register(parentDisposable) {
      isDisposed = true
      lastRefresh?.cancel()
    }
  }

  /** True if the current snapshot was computed with a loaded [ResourceResolver]. */
  val hasResolver: Boolean
    get() = snapshot?.hasResolver == true

  /**
   * Start caching values for [snapshot], which was just read for newly selected components.
   *
   * If [valueResolver] is provided and [snapshot] contains color/drawable references, their `@Slow` swatch icons are resolved
   * asynchronously on a background thread and patched into the cache without delaying initial display.
   */
  @RequiresEdt
  fun show(snapshot: PropertyValueSnapshot, valueResolver: PropertyValueResolver? = null) {
    replaceValues()
    components = snapshot.components
    this.snapshot = snapshot
    if (!isDisposed && valueResolver != null && hasUnresolvedColorIcons(snapshot)) {
      val resultPromise = AsyncPromise<PropertyValueSnapshot>()
      lastRefresh = resultPromise
      if (isDisposed) {
        resultPromise.cancel()
        return
      }
      resolveIconsAsync(snapshot, valueResolver, generation, ModalityState.defaultModalityState(), resultPromise)
    }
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
   * Returns the raw value of [property] with pending transaction values applied.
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
      return applyPendingValues(property, snapshot.values[property]?.rawValue)
    }
    return readValueWithoutPsi(property)
  }

  /**
   * Returns the resolved display value of [property] with pending transaction values applied, falling back to the raw value until a
   * snapshot with resolved values arrives. Never reads PSI or takes a read lock.
   */
  fun resolvedValue(property: NlPropertyItem): String? {
    ThreadingAssertions.assertEventDispatchThread()
    pendingWrites[property to property.components]?.let {
      return applyPendingValues(property, it.value)
    }
    val snapshot = snapshot
    if (snapshot != null && snapshot.components == property.components) {
      val entry = snapshot.values[property]
      return applyPendingValues(property, entry?.resolvedValue ?: entry?.rawValue)
    }
    return readValueWithoutPsi(property)
  }

  /** Returns the cached default value of [property], or null if unset or not cached. Must be called on the EDT. */
  fun defaultValue(property: NlPropertyItem): String? {
    ThreadingAssertions.assertEventDispatchThread()
    val snapshot = snapshot
    if (snapshot != null && snapshot.components == property.components) {
      return snapshot.values[property]?.defaultValue
    }
    return null
  }

  /**
   * Returns the cached swatch icon of [property], or a synchronously parsed color icon for a literal hex color. Never reads PSI or takes a
   * read lock.
   */
  fun colorIcon(property: NlPropertyItem): Icon? {
    ThreadingAssertions.assertEventDispatchThread()
    pendingWrites[property to property.components]?.let {
      return parseLiteralColorIcon(it.value ?: defaultValue(property))
    }
    val snapshot = snapshot
    if (snapshot != null && snapshot.components == property.components) {
      return snapshot.values[property]?.colorIcon
    }
    return parseLiteralColorIcon(readValueWithoutPsi(property))
  }

  /**
   * Returns the cached validation (without lint) of the saved value of [property], or null if the value is valid and lint issues decide, or
   * if it is not known: before the first snapshot for the components of [property], while a value is being written, or while an attribute
   * transaction changes the value. Never reads PSI or takes a read lock.
   */
  fun validation(property: NlPropertyItem): Pair<EditingErrorCategory, String>? {
    ThreadingAssertions.assertEventDispatchThread()
    if (pendingWrites.containsKey(property to property.components)) {
      return null
    }
    val snapshot = snapshot
    if (snapshot == null || snapshot.components != property.components) {
      return null
    }
    val entry = snapshot.values[property] ?: return null
    return if (applyPendingValues(property, entry.rawValue) == entry.rawValue) entry.validation else null
  }

  /** Returns the XML namespace declarations visible from [component], or null if they are not cached. Must be called on the EDT. */
  fun namespaceResolver(component: NlComponent?): ResourceNamespace.Resolver? {
    ThreadingAssertions.assertEventDispatchThread()
    return snapshot?.takeIf { component != null && it.components.firstOrNull() == component }?.namespaceResolver
  }

  /**
   * Returns the view handler enum values of [components] by attribute name, or null if they are not cached. Never reads PSI or takes a read
   * lock. Must be called on the EDT.
   */
  fun viewHandlerEnumValues(components: List<NlComponent>): Map<String, Map<String, String>>? {
    ThreadingAssertions.assertEventDispatchThread()
    return snapshot?.takeIf { it.components == components }?.viewHandlerEnumValues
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
        val previous = values[property]
        val newColorIcon = if (property.colorButton != null) parseLiteralColorIcon(write.value ?: previous?.defaultValue) else null
        val updated =
          CachedPropertyValue(
            rawValue = write.value,
            resolvedValue = null,
            defaultValue = previous?.defaultValue,
            colorIcon = newColorIcon,
            // The written value is validated on the next refresh.
            validation = if (write.value == previous?.rawValue) previous?.validation else null,
          )
        if (updated.rawValue != null || updated.defaultValue != null) {
          values[property] = updated
        } else {
          values.remove(property)
        }
      }
      this.snapshot = snapshot.copy(values = values)
    }
  }

  /**
   * Re-reads the values of [properties] for the shown components on a background thread and calls [onValuesChanged] if they changed.
   *
   * A newer refresh cancels an older one. IntelliJ restarts the read if a write action happens before the result is delivered on the EDT,
   * so refreshed raw, resolved, and default values appear immediately without waiting for `@Slow` swatch icon rendering. Any reference
   * swatch icons are resolved asynchronously afterward outside the read lock.
   *
   * If [alwaysNotify] is true, [onValuesChanged] is called even if the values are unchanged. Use it after a write: the cache already holds
   * the written value, but editors other than the one that made the change have not been updated, and a failed write must be undone.
   */
  @RequiresEdt
  fun refresh(
    properties: PropertiesTable<NlPropertyItem>,
    alwaysNotify: Boolean = false,
    readSnapshot: (List<NlComponent>, PropertiesTable<NlPropertyItem>) -> Pair<PropertyValueSnapshot, PropertyValueResolver?>,
  ) {
    val components = components
    if (isDisposed || components.isEmpty() || properties.isEmpty) {
      return
    }
    notifyPending = notifyPending || alwaysNotify
    val refreshGeneration = generation
    val modality = ModalityState.defaultModalityState()
    lastRefresh?.cancel()
    val resultPromise = AsyncPromise<PropertyValueSnapshot>()
    lastRefresh = resultPromise
    if (isDisposed) {
      resultPromise.cancel()
      return
    }
    val readPromise =
      ReadAction.nonBlocking<Pair<PropertyValueSnapshot, PropertyValueResolver?>> { readSnapshot(components, properties) }
        .coalesceBy(this)
        .expireWith(parentDisposable)
        .finishOnUiThread(modality) { (newSnapshot, valueResolver) ->
          if (generation != refreshGeneration || resultPromise.isCancelled) {
            resultPromise.cancel()
            return@finishOnUiThread
          }
          val carriedSnapshot = carryOverColorIcons(newSnapshot)
          apply(carriedSnapshot)
          if (valueResolver != null && hasUnresolvedColorIcons(newSnapshot)) {
            resolveIconsAsync(newSnapshot, valueResolver, refreshGeneration, modality, resultPromise)
          } else {
            resultPromise.setResult(carriedSnapshot)
          }
        }
        .submit(AppExecutorUtil.getAppExecutorService())
    resultPromise.onProcessed {
      if (resultPromise.isCancelled) {
        readPromise.cancel()
      }
    }
    readPromise.onError { t ->
      if (t is CancellationException || t is ProcessCanceledException) {
        resultPromise.cancel()
      } else {
        resultPromise.setError(t)
      }
    }
  }

  /**
   * Resolves `@Slow` reference swatch icons for [baseSnapshot] outside any read lock and patches them into the current snapshot on the EDT.
   * Non-cancellation failures are logged without dropping already-applied property values; transient cancellations retry once.
   */
  private fun resolveIconsAsync(
    baseSnapshot: PropertyValueSnapshot,
    valueResolver: PropertyValueResolver,
    expectedGeneration: Int,
    modality: ModalityState,
    resultPromise: AsyncPromise<PropertyValueSnapshot>,
    retryOnCancel: Boolean = true,
  ) {
    AppExecutorUtil.getAppExecutorService().execute {
      val isCancelled = { isDisposed || generation != expectedGeneration || resultPromise.isCancelled }
      if (isCancelled()) {
        resultPromise.cancel()
        return@execute
      }
      var iconsCancelled = false
      val withIcons =
        try {
          resolveSnapshotColorIcons(baseSnapshot, valueResolver, isCancelled)
        } catch (_: CancellationException) {
          if (isCancelled()) {
            resultPromise.cancel()
            return@execute
          }
          iconsCancelled = true
          null
        } catch (_: ProcessCanceledException) {
          if (isCancelled()) {
            resultPromise.cancel()
            return@execute
          }
          iconsCancelled = true
          null
        } catch (t: Throwable) {
          Logger.getInstance(PropertyValueCache::class.java).warn("Failed to resolve property color icons", t)
          null
        }
      if (isCancelled()) {
        resultPromise.cancel()
        return@execute
      }
      ApplicationManager.getApplication()
        .invokeLater(
          {
            if (generation != expectedGeneration || resultPromise.isCancelled) {
              resultPromise.cancel()
              return@invokeLater
            }
            if (iconsCancelled && retryOnCancel) {
              resolveIconsAsync(baseSnapshot, valueResolver, expectedGeneration, modality, resultPromise, retryOnCancel = false)
            } else {
              if (withIcons != null) {
                applyIcons(withIcons)
              }
              resultPromise.setResult(snapshot ?: baseSnapshot)
            }
          },
          modality,
          { isDisposed },
        )
    }
  }

  /**
   * Keeps previously resolved reference swatch icons when their underlying value has not changed, so refreshes do not flash swatches to
   * empty while asynchronous icon resolution runs.
   */
  private fun carryOverColorIcons(newSnapshot: PropertyValueSnapshot): PropertyValueSnapshot {
    val previousValues = snapshot?.takeIf { it.components == newSnapshot.components }?.values ?: return newSnapshot
    var changed = false
    val merged =
      buildMap(newSnapshot.values.size) {
        for ((property, entry) in newSnapshot.values) {
          val iconValue = if (property.colorButton != null) entry.rawValue ?: entry.defaultValue else null
          val previous = previousValues[property]
          val previousIconValue = previous?.let { it.rawValue ?: it.defaultValue }
          if (entry.colorIcon == null && iconValue != null && isReferenceValue(iconValue) && previousIconValue == iconValue) {
            val previousIcon = previous.colorIcon
            if (previousIcon != null) {
              changed = true
              put(property, entry.copy(colorIcon = previousIcon))
              continue
            }
          }
          put(property, entry)
        }
      }
    return if (changed) newSnapshot.copy(values = merged) else newSnapshot
  }

  /** Patches asynchronously resolved [colorIcon] entries into the current snapshot and notifies listeners if any icon changed. */
  private fun applyIcons(withIcons: PropertyValueSnapshot) {
    val current = snapshot ?: return
    if (current.components != withIcons.components) {
      return
    }
    var changed = false
    val merged =
      buildMap(current.values.size) {
        for ((property, currentEntry) in current.values) {
          val iconEntry = withIcons.values[property]
          if (
            iconEntry != null &&
              currentEntry.rawValue == iconEntry.rawValue &&
              currentEntry.defaultValue == iconEntry.defaultValue &&
              currentEntry.colorIcon != iconEntry.colorIcon
          ) {
            changed = true
            put(property, currentEntry.copy(colorIcon = iconEntry.colorIcon))
          } else {
            put(property, currentEntry)
          }
        }
      }
    if (changed) {
      snapshot = current.copy(values = merged)
      onValuesChanged()
    }
  }

  private fun apply(newSnapshot: PropertyValueSnapshot) {
    val previous = snapshot
    snapshot = newSnapshot
    if (previous != null && previous.viewHandlerEnumValues != newSnapshot.viewHandlerEnumValues) {
      // Recreating the editors also shows the new values.
      notifyPending = false
      (onViewHandlerEnumValuesChanged ?: onValuesChanged)()
      return
    }
    val changed = previous?.values != newSnapshot.values || previous.namespaceResolver != newSnapshot.namespaceResolver
    if (changed || notifyPending) {
      notifyPending = false
      onValuesChanged()
    }
  }
}
