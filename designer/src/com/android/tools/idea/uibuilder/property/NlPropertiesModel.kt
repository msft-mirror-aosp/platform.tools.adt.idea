/*
 * Copyright (C) 2017 The Android Open Source Project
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
import com.android.SdkConstants.ATTR_LAYOUT_MARGIN_END
import com.android.SdkConstants.ATTR_LAYOUT_MARGIN_LEFT
import com.android.SdkConstants.ATTR_LAYOUT_MARGIN_RIGHT
import com.android.SdkConstants.ATTR_LAYOUT_MARGIN_START
import com.android.SdkConstants.ATTR_PARENT_TAG
import com.android.SdkConstants.TOOLS_URI
import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.ide.common.resources.ResourceResolver
import com.android.tools.idea.common.command.NlWriteCommandActionUtil
import com.android.tools.idea.common.model.ModelListener
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.common.surface.DesignSurface
import com.android.tools.idea.common.surface.DesignSurfaceListener
import com.android.tools.idea.common.surface.SceneView
import com.android.tools.idea.concurrency.AndroidCoroutineScope
import com.android.tools.idea.model.StudioAndroidModuleInfo
import com.android.tools.idea.refactoring.rtl.RtlSupportProcessor
import com.android.tools.idea.res.psi.ResourceRepositoryToPsiResolver
import com.android.tools.idea.uibuilder.analytics.NlUsageTracker
import com.android.tools.idea.uibuilder.api.AccessoryPanelInterface
import com.android.tools.idea.uibuilder.api.AccessorySelectionListener
import com.android.tools.idea.uibuilder.surface.AccessoryPanelListener
import com.android.tools.idea.uibuilder.surface.NlDesignSurface
import com.android.tools.property.panel.api.PropertiesModel
import com.android.tools.property.panel.api.PropertiesModelListener
import com.android.tools.property.panel.api.PropertiesTable
import com.google.common.annotations.VisibleForTesting
import com.intellij.openapi.Disposable
import com.intellij.openapi.WeakReferenceDisposableWrapper
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.pom.Navigatable
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlTag
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.update.MergingUpdateQueue
import com.intellij.util.ui.update.Update
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer
import javax.swing.event.ChangeListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.annotations.TestOnly

private const val UPDATE_QUEUE_NAME = "propertysheet"
private const val UPDATE_DELAY_MILLI_SECONDS = 250
private val VALUE_SNAPSHOT_COALESCE_KEY = Any()

/**
 * Immutable [ResourceNamespace.Resolver] backed by XML namespace declarations captured on a background thread so EDT/paint lookups never
 * touch PSI or acquire read locks.
 */
private data class SnapshotNamespaceResolver(
  private val prefixToUri: Map<String, String>,
  private val uriToPrefix: Map<String, String>,
) : ResourceNamespace.Resolver {
  override fun uriToPrefix(namespaceUri: String): String? = uriToPrefix[namespaceUri]

  override fun prefixToUri(namespacePrefix: String): String? = prefixToUri[namespacePrefix]
}

/**
 * Immutable snapshot of declared property values and XML namespace mappings for [components], captured at [psiModificationCount] so
 * property reads during paint avoid PSI access and read locks.
 */
private data class PropertyValueSnapshot(
  val components: List<NlComponent>,
  val values: Map<NlPropertyItem, String>,
  val namespaceResolver: ResourceNamespace.Resolver,
  val psiModificationCount: Long,
)

/** [PropertiesModel] for Nele design surface properties. */
open class NlPropertiesModel(
  parentDisposable: Disposable,
  val provider: PropertiesProvider,
  val facet: AndroidFacet,
  @get:VisibleForTesting val updateQueue: MergingUpdateQueue,
  private val updateOnComponentSelectionChanges: Boolean,
) : PropertiesModel<NlPropertyItem>, Disposable {
  val project: Project = facet.module.project

  private val updateIdentity = Any()
  private val listeners: MutableList<PropertiesModelListener<NlPropertyItem>> = mutableListOf()
  private val designSurfaceListener = PropertiesDesignSurfaceListener()
  private val modelListener = NlModelListener()
  private val accessoryPanelListener = AccessoryPanelListener { panel: AccessoryPanelInterface? -> usePanel(panel) }
  private val accessorySelectionListener = AccessorySelectionListener { panel, type, accessory, selection ->
    handlePanelSelectionUpdate(panel, type, accessory, selection)
  }
  private var activeSurface: DesignSurface<*>? = null
  private var activeSceneView: SceneView? = null
  private var activePanel: AccessoryPanelInterface? = null
  protected var defaultValueProvider: DefaultPropertyValueProvider? = null
  private val liveComponents = mutableListOf<NlComponent>()
  private val liveChangeListener: ChangeListener = ChangeListener { firePropertyValueChangeIfNeeded() }
  private val bypassCacheForCurrentThread: ThreadLocal<Boolean> = ThreadLocal.withInitial { false }
  @Volatile private var valueSnapshot: PropertyValueSnapshot? = null
  @Volatile private var lastScheduledPsiModCount: Long = -1L
  private val snapshotGeneration = AtomicLong(0L)
  private val pendingForceNotify = AtomicBoolean(false)
  private val pendingOptimisticWrites = AtomicInteger(0)

  /** [CoroutineScope] to be used by any operations constrained to the lifetime of the model. */
  internal val supervisorScope: CoroutineScope = AndroidCoroutineScope(parentDisposable)

  constructor(
    parentDisposable: Disposable,
    facet: AndroidFacet,
    updateQueue: MergingUpdateQueue,
  ) : this(parentDisposable, NlPropertiesProvider(facet), facet, updateQueue, true)

  constructor(
    parentDisposable: Disposable,
    facet: AndroidFacet,
  ) : this(
    parentDisposable,
    facet,
    MergingUpdateQueue(UPDATE_QUEUE_NAME, UPDATE_DELAY_MILLI_SECONDS, true, null, parentDisposable, null, Alarm.ThreadToUse.SWING_THREAD),
  )

  var surface: DesignSurface<*>?
    get() = activeSurface
    set(value) {
      value?.let { Disposer.register(it, WeakReferenceDisposableWrapper { useDesignSurface(null) }) }
      useDesignSurface(value)
    }

  val selection: List<NlComponent>
    get() = surface?.selectionModel?.selection ?: emptyList()

  /** If true the value in an editor should show the resolved value of a property. */
  var showResolvedValues = false
    set(value) {
      field = value
      firePropertyValueChangeIfNeeded()
    }

  private var cachedResolver: LazyCachedValue<ResourceResolver?> = createResolverCache(null)
  val resolver: ResourceResolver?
    get() = cachedResolver.getCachedValueOrUpdate()

  @TestOnly
  fun setResolver(resolver: ResourceResolver) {
    cachedResolver.setValue(resolver)
  }

  @VisibleForTesting
  var updateCount = 0
    protected set

  @VisibleForTesting
  var lastUpdateCompleted: Boolean = true
    protected set

  init {
    @Suppress("LeakingThis") Disposer.register(parentDisposable, this)
  }

  override fun dispose() {
    clearValueSnapshot()
    properties = PropertiesTable.emptyTable()
    useDesignSurface(null)
  }

  override fun deactivate() {
    clearValueSnapshot()
    properties = PropertiesTable.emptyTable()
  }

  private fun clearValueSnapshot() {
    valueSnapshot = null
    lastScheduledPsiModCount = -1L
    pendingForceNotify.set(false)
    snapshotGeneration.incrementAndGet()
  }

  override fun addListener(listener: PropertiesModelListener<NlPropertyItem>) {
    listeners.add(listener)
  }

  override fun removeListener(listener: PropertiesModelListener<NlPropertyItem>) {
    listeners.remove(listener)
  }

  @Volatile
  override var properties: PropertiesTable<NlPropertyItem> = PropertiesTable.emptyTable()
    protected set

  @TestOnly
  fun setPropertiesInTest(testProperties: PropertiesTable<NlPropertyItem>) {
    clearValueSnapshot()
    properties = testProperties
  }

  private fun logPropertyValueChanged(property: NlPropertyItem) {
    NlUsageTracker.getInstance(activeSurface).logPropertyChange(property, -1)
  }

  private fun createResolverCache(surface: DesignSurface<*>?): LazyCachedValue<ResourceResolver?> {
    return LazyCachedValue(
      supervisorScope,
      loader = { runInterruptible(Dispatchers.Default) { surface?.model?.configuration?.resourceResolver } },
      onValueLoaded = { _ ->
        withContext(Dispatchers.EDT) {
          // Trigger refresh of all properties due to the resolver being available
          firePropertyValueChanged()
        }
      },
      null,
    )
  }

  fun provideDefaultValue(property: NlPropertyItem): String? {
    return defaultValueProvider?.provideDefaultValue(property)
  }

  open fun getPropertyTag(property: NlPropertyItem): XmlTag? = property.firstTag

  internal fun hasCachedValueFor(property: NlPropertyItem): Boolean {
    val snapshot = valueSnapshot ?: return false
    if (!hasSameComponentSelection(snapshot, property)) {
      return false
    }
    if (ApplicationManager.getApplication().isReadAccessAllowed && snapshot.psiModificationCount != getPsiModificationCount()) {
      scheduleRefreshIfPsiChanged(snapshot)
      return false
    }
    return true
  }

  private fun hasSameComponentSelection(snapshot: PropertyValueSnapshot, property: NlPropertyItem): Boolean =
    snapshot.components == property.components

  internal fun getCachedNamespaceResolver(component: NlComponent?): ResourceNamespace.Resolver? {
    if (bypassCacheForCurrentThread.get()) {
      return null
    }
    val snapshot = valueSnapshot ?: return null
    if (component == null || snapshot.components.firstOrNull() != component) {
      return null
    }
    scheduleRefreshIfPsiChanged(snapshot)
    if (ApplicationManager.getApplication().isReadAccessAllowed && snapshot.psiModificationCount != getPsiModificationCount()) {
      return null
    }
    return snapshot.namespaceResolver
  }

  private fun scheduleRefreshIfPsiChanged(snapshot: PropertyValueSnapshot) {
    if (pendingOptimisticWrites.get() > 0) {
      return
    }
    val modCount = getPsiModificationCount()
    if (modCount != snapshot.psiModificationCount && modCount != lastScheduledPsiModCount) {
      scheduleValueSnapshotRefresh(snapshot.components)
    }
  }

  internal fun updateCachedPropertyValue(property: NlPropertyItem, newValue: String?) {
    val snapshot = valueSnapshot ?: return
    if (!hasSameComponentSelection(snapshot, property)) {
      return
    }
    val updated = snapshot.values.toMutableMap()
    if (newValue != null) {
      updated[property] = newValue
    } else {
      updated.remove(property)
    }
    val compatibleAttribute = compatibleMarginAttribute(property)
    if (compatibleAttribute != null) {
      val compatibleProperty = properties.getOrNull(property.namespace, compatibleAttribute)
      if (compatibleProperty != null) {
        if (newValue != null) updated[compatibleProperty] = newValue else updated.remove(compatibleProperty)
      }
    }
    snapshotGeneration.incrementAndGet()
    valueSnapshot = snapshot.copy(values = updated)
  }

  open fun getPropertyValue(property: NlPropertyItem): String? {
    val components = property.components
    if (components.isEmpty()) {
      return null
    }
    if (bypassCacheForCurrentThread.get()) {
      return readPropertyValue(property)
    }
    val app = ApplicationManager.getApplication()
    val snapshot = valueSnapshot
    if (snapshot != null && hasSameComponentSelection(snapshot, property)) {
      scheduleRefreshIfPsiChanged(snapshot)
      if (app.isReadAccessAllowed && snapshot.psiModificationCount != getPsiModificationCount()) {
        return readPropertyValue(property)
      }
      return readLiveValueFromSnapshot(property, snapshot.values[property])
    }
    if (app.isReadAccessAllowed) {
      return readPropertyValue(property)
    }
    if (app.isDispatchThread) {
      // Never acquire a read lock on the EDT (e.g., during paint after deactivate or surface change).
      return readLiveValueWithoutPsi(property)
    }
    return runReadAction { readPropertyValue(property) }
  }

  private fun readLiveValueWithoutPsi(property: NlPropertyItem): String? {
    var prev: String? = null
    for (component in property.components) {
      val snapshotValue = component.getSnapshotAttribute(property.namespace, property.name)
      val transaction = component.attributeTransaction
      val value =
        (if (transaction != null) transaction.getPendingAttributeOrDefault(property.namespace, property.name, snapshotValue)
        else snapshotValue) ?: return null
      prev = prev ?: value
      if (value != prev) return null
    }
    return prev
  }

  protected open fun readPropertyValue(property: NlPropertyItem): String? {
    var prev: String? = null
    for (component in property.components) {
      val value = component.getLiveAttributeWithoutStyleResolution(property.namespace, property.name) ?: return null
      prev = prev ?: value
      if (value != prev) return null
    }
    return prev
  }

  private fun readPsiPropertyValue(property: NlPropertyItem): String? {
    var prev: String? = null
    for (component in property.components) {
      val tag = component.backend.tag
      val value =
        (if (tag != null && tag.isValid) {
          tag.getAttributeValue(property.name, property.namespace)
        } else {
          component.getLiveAttributeWithoutStyleResolution(property.namespace, property.name)
        }) ?: return null
      prev = prev ?: value
      if (value != prev) return null
    }
    return prev
  }

  private fun readPropertyValues(props: PropertiesTable<NlPropertyItem>): Map<NlPropertyItem, String> = buildMap {
    for (property in props.values) {
      val value = readPsiPropertyValue(property) ?: continue
      put(property, value)
    }
  }

  private fun readLiveValueFromSnapshot(property: NlPropertyItem, cachedValue: String?): String? {
    val components = property.components
    if (components.size == 1) {
      val transaction = components[0].attributeTransaction
      return if (transaction != null) transaction.getPendingAttributeOrDefault(property.namespace, property.name, cachedValue)
      else cachedValue
    }
    if (components.none { it.attributeTransaction != null }) {
      return cachedValue
    }
    var prev: String? = null
    for (component in components) {
      val transaction = component.attributeTransaction
      val value =
        (if (transaction != null) transaction.getPendingAttributeOrDefault(property.namespace, property.name, cachedValue) else cachedValue)
          ?: return null
      prev = prev ?: value
      if (value != prev) return null
    }
    return prev
  }

  private fun getPsiModificationCount(): Long {
    if (project.isDisposed) return -1L
    return PsiModificationTracker.getInstance(project).modificationCount
  }

  private fun readValueSnapshot(components: List<NlComponent>, props: PropertiesTable<NlPropertyItem>): PropertyValueSnapshot {
    val psiModCount = getPsiModificationCount()
    if (components.isEmpty()) {
      return PropertyValueSnapshot(emptyList(), emptyMap(), ResourceNamespace.Resolver.EMPTY_RESOLVER, psiModCount)
    }
    val values = readPropertyValues(props)
    val resolver = readNamespaceResolver(components.first())
    return PropertyValueSnapshot(components.toList(), values, resolver, psiModCount)
  }

  private fun readNamespaceResolver(component: NlComponent): ResourceNamespace.Resolver {
    val tag = component.backend.tag
    if (tag == null || !tag.isValid) {
      return ResourceNamespace.Resolver.EMPTY_RESOLVER
    }
    val prefixToUri = mutableMapOf<String, String>()
    val uriToPrefix = mutableMapOf<String, String>()
    var current: XmlTag? = PsiTreeUtil.getParentOfType(tag, XmlTag::class.java, false)
    while (current != null) {
      for ((prefix, uri) in current.localNamespaceDeclarations) {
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

  internal fun scheduleValueSnapshotRefresh(
    components: List<NlComponent> = synchronized(liveComponents) { liveComponents.toList() },
    forceNotify: Boolean = false,
  ) {
    val currentProperties = properties
    if (components.isEmpty() || currentProperties.isEmpty || Disposer.isDisposed(this) || project.isDisposed) {
      return
    }
    if (forceNotify) {
      pendingForceNotify.set(true)
    }
    if (pendingOptimisticWrites.get() > 0) {
      return
    }
    val expectedGeneration = snapshotGeneration.get()
    lastScheduledPsiModCount = getPsiModificationCount()
    ReadAction.nonBlocking<PropertyValueSnapshot?> {
        if (Disposer.isDisposed(this) || project.isDisposed) return@nonBlocking null
        readValueSnapshot(components, currentProperties)
      }
      .coalesceBy(this, VALUE_SNAPSHOT_COALESCE_KEY, expectedGeneration)
      .expireWith(this)
      .finishOnUiThread(ModalityState.defaultModalityState()) { snapshot ->
        if (
          snapshot != null &&
            !properties.isEmpty &&
            expectedGeneration == snapshotGeneration.get() &&
            sameAsTheCurrentLiveListeners(snapshot.components)
        ) {
          val previous = valueSnapshot
          valueSnapshot = snapshot
          val shouldForceNotify = pendingForceNotify.getAndSet(false)
          if (
            shouldForceNotify ||
              previous == null ||
              previous.values != snapshot.values ||
              previous.namespaceResolver != snapshot.namespaceResolver
          ) {
            firePropertyValueChanged()
          }
        } else {
          lastScheduledPsiModCount = -1L
        }
      }
      .submit(AppExecutorUtil.getAppExecutorService())
  }

  open fun setPropertyValue(property: NlPropertyItem, newValue: String?) {
    assert(ApplicationManager.getApplication().isDispatchThread)
    if (property.project.isDisposed || property.components.isEmpty()) {
      return
    }
    val componentName = if (property.components.size == 1) property.components[0].tagName else "Multiple"

    @Suppress("DEPRECATION") property.components.forEach { it.snapshot?.setAttribute(property.name, property.namespace, null, newValue) }
    updateCachedPropertyValue(property, newValue)
    pendingOptimisticWrites.incrementAndGet()

    ApplicationManager.getApplication()
      .invokeLater(
        {
          try {
            NlWriteCommandActionUtil.run(property.components, "Set $componentName.${property.name} to $newValue") {
              property.components.forEach { it.setAttribute(property.namespace, property.name, newValue) }
              val compatibleAttribute = compatibleMarginAttribute(property)
              if (compatibleAttribute != null) {
                property.components.forEach { it.setAttribute(property.namespace, compatibleAttribute, newValue) }
              }
              logPropertyValueChanged(property)
              if (property.namespace == TOOLS_URI) {
                if (newValue != null) {
                  // A tools property may not be in the current set of possible properties. So add
                  // it now:
                  if (properties.isEmpty) {
                    properties = provider.createEmptyTable()
                  }
                  properties.put(property)
                }

                if (property.name == ATTR_PARENT_TAG) {
                  // When the "parentTag" attribute is set on a <merge> tag,
                  // we may have a different set of available properties available,
                  // since the attributes of the "parentTag" are included if set.
                  firePropertiesGenerated()
                }
              }
            }
          } finally {
            pendingOptimisticWrites.decrementAndGet()
          }
          scheduleValueSnapshotRefresh(property.components)
        },
        { Disposer.isDisposed(this) },
      )
  }

  private fun compatibleMarginAttribute(property: NlPropertyItem): String? {
    if (
      property.namespace != ANDROID_URI ||
        StudioAndroidModuleInfo.getInstance(facet).minSdkVersion.apiLevel >= RtlSupportProcessor.RTL_TARGET_SDK_START
    ) {
      return null
    }
    return when (property.name) {
      ATTR_LAYOUT_MARGIN_LEFT -> if (isRTL) ATTR_LAYOUT_MARGIN_END else ATTR_LAYOUT_MARGIN_START
      ATTR_LAYOUT_MARGIN_RIGHT -> if (isRTL) ATTR_LAYOUT_MARGIN_START else ATTR_LAYOUT_MARGIN_END
      else -> null
    }
  }

  private val isRTL: Boolean
    get() = activeSceneView?.scene?.isInRTL ?: false

  private fun useDesignSurface(surface: DesignSurface<*>?) {
    if (surface == null) {
      clearValueSnapshot()
    }
    if (surface != activeSurface) {
      updateDesignSurface(activeSurface, surface)
      activeSurface = surface
      activeSceneView = surface?.focusedSceneView
      activeSceneView?.let { Disposer.register(it, WeakReferenceDisposableWrapper { activeSceneView = null }) }
    }
    makeInitialSelection(surface, activePanel)
  }

  private fun makeInitialSelection(surface: DesignSurface<*>?, panel: AccessoryPanelInterface?) {
    if (panel != null) {
      panel.requestSelection()
    } else if (surface != null) {
      designSurfaceListener.componentSelectionChanged(surface, selection)
    }
  }

  private fun updateDesignSurface(old: DesignSurface<*>?, new: DesignSurface<*>?) {
    old?.model?.removeListener(modelListener)
    new?.model?.addListener(modelListener)
    if (updateOnComponentSelectionChanges) {
      old?.removeListener(designSurfaceListener)
      new?.addListener(designSurfaceListener)
    }
    (old as? NlDesignSurface)?.accessoryPanel?.removeAccessoryPanelListener(accessoryPanelListener)
    (new as? NlDesignSurface)?.accessoryPanel?.addAccessoryPanelListener(accessoryPanelListener)
    cachedResolver = createResolverCache(new)
    useCurrentPanel(new)
  }

  private fun useCurrentPanel(surface: DesignSurface<*>?) {
    usePanel((surface as? NlDesignSurface)?.accessoryPanel?.currentPanel)
  }

  private fun usePanel(panel: AccessoryPanelInterface?) {
    if (panel != activePanel) {
      setAccessorySelectionListener(activePanel, panel)
      activePanel = panel
    }
  }

  private fun setAccessorySelectionListener(old: AccessoryPanelInterface?, new: AccessoryPanelInterface?) {
    old?.removeListener(accessorySelectionListener)
    new?.addListener(accessorySelectionListener)
  }

  private fun scheduleSelectionUpdate(
    surface: DesignSurface<*>?,
    panel: AccessoryPanelInterface?,
    type: Any?,
    accessory: Any?,
    components: List<NlComponent>,
  ) {
    updateLiveListeners(Collections.emptyList())
    updateQueue.queue(
      object : Update(updateIdentity) {
        override fun run() {
          handleSelectionUpdate(surface, panel, type, accessory, components)
        }
      }
    )
  }

  private fun getRootComponent(surface: DesignSurface<*>?): List<NlComponent> {
    return surface?.models?.singleOrNull()?.treeReader?.components?.singleOrNull()?.let { listOf(it) } ?: return emptyList()
  }

  protected open fun wantSelectionUpdate(
    surface: DesignSurface<*>?,
    activeSurface: DesignSurface<*>?,
    accessoryPanel: AccessoryPanelInterface?,
    activePanel: AccessoryPanelInterface?,
    selectedAccessoryType: Any?,
    selectedAccessory: Any?,
  ): Boolean {
    return surface != null &&
      surface == activeSurface &&
      accessoryPanel == accessoryPanel &&
      selectedAccessoryType == null &&
      selectedAccessory == null &&
      !facet.isDisposed
  }

  private fun handleSelectionUpdate(
    surface: DesignSurface<*>?,
    panel: AccessoryPanelInterface?,
    type: Any?,
    accessory: Any?,
    components: List<NlComponent>,
  ) {
    // Obtaining the properties, especially the first time around on a big project
    // can take close to a second, so we do it on a separate thread..
    val wantUpdate = { wantSelectionUpdate(surface, activeSurface, panel, activePanel, type, accessory) }
    loadProperties(type, accessory, components, wantUpdate)
  }

  protected fun updateLiveListeners(components: List<NlComponent>) {
    synchronized(liveComponents) {
      liveComponents.forEach { it.removeLiveChangeListener(liveChangeListener) }
      liveComponents.clear()
      liveComponents.addAll(components)
      liveComponents.forEach { it.addLiveChangeListener(liveChangeListener) }
    }
  }

  private fun sameAsTheCurrentLiveListeners(components: List<NlComponent>): Boolean {
    synchronized(liveComponents) {
      return components == liveComponents
    }
  }

  private fun handlePanelSelectionUpdate(
    panel: AccessoryPanelInterface,
    selectedAccessoryType: Any?,
    selectedAccessory: Any?,
    components: List<NlComponent>,
  ) {
    if (wantSelectionUpdate(activeSurface, activeSurface, panel, activePanel, selectedAccessoryType, selectedAccessory)) {
      scheduleSelectionUpdate(activeSurface, panel, selectedAccessoryType, selectedAccessory, components)
    }
  }

  protected open fun loadProperties(type: Any?, accessory: Any?, components: List<NlComponent>, wantUpdate: () -> Boolean) {
    if (!wantUpdate()) {
      return
    }
    lastUpdateCompleted = false
    val getProperties = Callable {
      val newProperties =
        try {
          bypassCacheForCurrentThread.set(true)
          provider.getProperties(this@NlPropertiesModel, accessory, components)
        } finally {
          bypassCacheForCurrentThread.remove()
        }
      val newSnapshot = readValueSnapshot(components, newProperties)
      defaultValueProvider?.clearCache()
      Pair(newProperties, newSnapshot)
    }
    val notifyUI =
      Consumer<Pair<PropertiesTable<NlPropertyItem>, PropertyValueSnapshot>> { (newProperties, newSnapshot) ->
        try {
          if (wantUpdate()) {
            updateLiveListeners(components)
            properties = newProperties
            snapshotGeneration.incrementAndGet()
            lastScheduledPsiModCount = -1L
            valueSnapshot = newSnapshot
            defaultValueProvider = createDefaultPropertyValueProvider()
            firePropertiesGenerated()
          }
        } finally {
          updateCount++
          lastUpdateCompleted = true
        }
      }
    ReadAction.nonBlocking(getProperties)
      .inSmartMode(project)
      .expireWith(this)
      .finishOnUiThread(ModalityState.defaultModalityState(), notifyUI)
      .submit(AppExecutorUtil.getAppExecutorService())
  }

  fun firePropertiesGenerated() {
    listeners.toTypedArray().forEach { it.propertiesGenerated(this) }
  }

  fun firePropertyValueChanged() {
    listeners.toTypedArray().forEach { it.propertyValuesChanged(this) }
  }

  fun firePropertyValueChangeIfNeeded() {
    val components = selection
    if (components.isEmpty() || !sameAsTheCurrentLiveListeners(components)) {
      // If there are no components currently selected, there is nothing to update.
      // If the currently selected components are different from the components being shown,
      // there must be a pending selection update and therefore no need to update the property
      // values.
      return
    }
    firePropertyValueChanged()
  }

  private fun createDefaultPropertyValueProvider(): DefaultPropertyValueProvider? {
    val view = activeSceneView ?: return null
    return NlDefaultPropertyValueProvider(view.sceneManager)
  }

  open fun browseToValue(property: NlPropertyItem) {
    val tag = property.firstTag ?: return
    val resourceReference = property.resolveValueAsReference(property.value) ?: return
    val folderConfiguration = property.getFolderConfiguration() ?: return
    val targetElement = ResourceRepositoryToPsiResolver.getBestGotoDeclarationTarget(resourceReference, tag, folderConfiguration) ?: return
    if (targetElement is Navigatable) {
      targetElement.navigate(true)
    }
  }

  private inner class PropertiesDesignSurfaceListener : DesignSurfaceListener {
    override fun componentSelectionChanged(surface: DesignSurface<*>, newSelection: List<NlComponent>) {
      val displayedComponents = if (newSelection.isNotEmpty()) newSelection else getRootComponent(surface)
      if (activePanel == null && !sameAsTheCurrentLiveListeners(displayedComponents)) {
        scheduleSelectionUpdate(surface, null, null, null, displayedComponents)
      }
    }
  }

  private inner class NlModelListener : ModelListener {
    override fun modelDerivedDataChanged(model: NlModel) = notifyModelUpdated()

    override fun modelLiveUpdate(model: NlModel) = notifyModelUpdated()

    private fun notifyModelUpdated() {
      // Move the handling onto the event dispatch thread in case this notification is sent from a
      // different thread:
      ApplicationManager.getApplication().invokeLater {
        scheduleValueSnapshotRefresh()
        firePropertyValueChangeIfNeeded()
      }
    }
  }

  companion object {
    internal val EP_NAME =
      ExtensionPointName<NlPropertiesModelProvider>("com.android.tools.idea.uibuilder.property.motionEditorNlPropertiesModelProvider")
  }
}

interface NlPropertiesModelProvider {
  fun create(content: NlPropertiesPanelToolContent, facet: AndroidFacet, updateQueue: MergingUpdateQueue): NlPropertiesModel
}
