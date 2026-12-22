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
import com.android.tools.adtui.model.stdui.EditingErrorCategory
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
import com.android.tools.idea.uibuilder.property.support.readViewHandlerEnumValues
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
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiTreeAnyChangeAbstractAdapter
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.update.MergingUpdateQueue
import com.intellij.util.ui.update.Update
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import javax.swing.Icon
import javax.swing.event.ChangeListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.annotations.TestOnly
import org.jetbrains.concurrency.CancellablePromise

private const val UPDATE_QUEUE_NAME = "propertysheet"
private const val UPDATE_DELAY_MILLI_SECONDS = 250

/**
 * [PropertiesModel] for Nele design surface properties.
 *
 * Threading: property values are read on the EDT from [PropertyValueCache] and never from PSI, because the panel is painted on the EDT
 * where read locks are not allowed. Background threads read live component values directly. Values are written on the EDT with
 * [setPropertyValue].
 */
class NlPropertiesModel(
  parentDisposable: Disposable,
  val facet: AndroidFacet,
  @get:VisibleForTesting val updateQueue: MergingUpdateQueue,
) : PropertiesModel<NlPropertyItem>, Disposable {
  val project: Project = facet.module.project

  private val provider = NlPropertiesProvider(facet)

  private val updateIdentity = Any()
  private val refreshIdentity = Any()
  private val loadGeneration = AtomicInteger(0)
  private val listeners: MutableList<PropertiesModelListener<NlPropertyItem>> = mutableListOf()
  private val designSurfaceListener = PropertiesDesignSurfaceListener()
  private val modelListener = NlModelListener()
  @Volatile private var isDisposed = false
  @Volatile private var activeSurface: DesignSurface<*>? = null
  /** The model that [modelListener] is registered on: the model of [activeSurface]. */
  private val listenedModel = AtomicReference<NlModel?>(null)
  /** Follows model replacements on [activeSurface]. */
  private val surfaceModelsJob = AtomicReference<Job?>(null)
  @Volatile private var activeSceneView: SceneView? = null
  @Volatile private var defaultValueProvider: DefaultPropertyValueProvider? = null
  private val liveComponents = mutableListOf<NlComponent>()
  private val liveChangeListener: ChangeListener = ChangeListener { firePropertyValueChangeIfNeeded() }
  private val valueCache =
    PropertyValueCache(this, onViewHandlerEnumValuesChanged = { firePropertiesGenerated() }) { firePropertyValueChanged() }

  /** [CoroutineScope] to be used by any operations constrained to the lifetime of the model. */
  internal val supervisorScope: CoroutineScope = AndroidCoroutineScope(this)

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
  @Volatile
  var showResolvedValues = false
    set(value) {
      if (field == value) return
      field = value
      val app = ApplicationManager.getApplication()
      if (app.isDispatchThread) {
        firePropertyValueChangeIfNeeded()
      } else {
        app.invokeLater({ firePropertyValueChangeIfNeeded() }, { isDisposed })
      }
    }

  @Volatile private var cachedResolver: LazyCachedValue<ResourceResolver?> = createResolverCache(null)
  val resolver: ResourceResolver?
    get() = cachedResolver.getCachedValueOrUpdate()

  @TestOnly
  fun setResolver(resolver: ResourceResolver) {
    cachedResolver.setValue(resolver)
  }

  @VisibleForTesting
  var updateCount = 0
    private set

  @VisibleForTesting
  var lastUpdateCompleted: Boolean = true
    private set

  init {
    Disposer.register(parentDisposable, this)
    // ProjectPsiTreeChangeListener drops some XML edits (e.g. incomplete references like "@string/" or empty attributes) because they do
    // not need a re-render. Listen to PSI changes on the active layout file directly so the cache still refreshes for those edits.
    PsiManager.getInstance(project)
      .addPsiTreeChangeListener(
        object : PsiTreeAnyChangeAbstractAdapter() {
          override fun onChange(file: PsiFile?) {
            val changedFile = file?.virtualFile ?: return
            if (changedFile == activeSurface?.model?.virtualFile) {
              scheduleRefreshValues()
            }
          }
        },
        this,
      )
  }

  override fun dispose() {
    isDisposed = true
    properties = PropertiesTable.emptyTable()
    useDesignSurface(null)
  }

  override fun deactivate() {
    loadGeneration.incrementAndGet()
    lastUpdateCompleted = true
    valueCache.clear()
    defaultValueProvider = null
    updateLiveListeners(Collections.emptyList())
    properties = PropertiesTable.emptyTable()
  }

  override fun addListener(listener: PropertiesModelListener<NlPropertyItem>) {
    listeners.add(listener)
  }

  override fun removeListener(listener: PropertiesModelListener<NlPropertyItem>) {
    listeners.remove(listener)
  }

  // Volatile: set on the EDT, but also read on background threads, for example by the documentation popup.
  @Volatile
  override var properties: PropertiesTable<NlPropertyItem> = PropertiesTable.emptyTable()
    private set

  @TestOnly
  fun setPropertiesInTest(testProperties: PropertiesTable<NlPropertyItem>) {
    val components = testProperties.first?.components.orEmpty()
    if (components.isNotEmpty() && ApplicationManager.getApplication().isDispatchThread) {
      val (snapshot, valueResolver) =
        runReadAction {
          readValueSnapshotWithoutIcons(components, testProperties, defaultValueProvider, resolver)
        }
      valueCache.show(resolveSnapshotColorIcons(snapshot, valueResolver))
    } else {
      valueCache.clear()
    }
    properties = testProperties
  }

  /** The most recent background refresh of property values, so tests can wait for it. */
  @get:TestOnly
  val lastValueRefresh: CancellablePromise<*>?
    get() = valueCache.lastRefresh

  /** True if the cached property snapshot was computed with a loaded [ResourceResolver]. */
  @get:TestOnly
  internal val hasResolverSnapshot: Boolean
    get() = valueCache.hasResolver

  private fun logPropertyValueChanged(property: NlPropertyItem) {
    NlUsageTracker.getInstance(activeSurface).logPropertyChange(property, -1)
  }

  private fun createResolverCache(surface: DesignSurface<*>?): LazyCachedValue<ResourceResolver?> {
    lateinit var cache: LazyCachedValue<ResourceResolver?>
    cache =
      LazyCachedValue(
        supervisorScope,
        loader = { runInterruptible(Dispatchers.Default) { surface?.model?.configuration?.resourceResolver } },
        onValueLoaded = { _ ->
          withContext(Dispatchers.EDT) {
            if (!isDisposed && cachedResolver === cache && lastUpdateCompleted && !valueCache.hasResolver) {
              // Trigger refresh of all properties due to the resolver being available.
              // If a selection update is in flight, its notifyUI will schedule the refresh after firePropertiesGenerated().
              refreshValues()
            }
          }
        },
        null,
      )
    return cache
  }

  fun provideDefaultValue(property: NlPropertyItem): String? {
    if (ApplicationManager.getApplication().isDispatchThread) {
      return valueCache.defaultValue(property)
    }
    return defaultValueProvider?.provideDefaultValue(property)
  }

  /**
   * Returns the resolved display value of [property].
   *
   * On the EDT the value comes from [PropertyValueCache] and never from PSI. On other threads the live component value is resolved under a
   * read action if needed.
   */
  internal fun getResolvedPropertyValue(property: NlPropertyItem): String? {
    if (property.components.isEmpty()) {
      return null
    }
    return readFromCacheOnEdt(onEdt = { valueCache.resolvedValue(property) }) { property.resolveValue(readLiveValue(property)) }
  }

  /**
   * Returns the color/drawable swatch icon of [property], or null if none is resolved yet.
   *
   * On the EDT the icon comes from [PropertyValueCache] and never reads PSI.
   */
  internal fun getPropertyColorIcon(property: NlPropertyItem): Icon? {
    if (property.components.isEmpty()) {
      return null
    }
    val app = ApplicationManager.getApplication()
    if (app.isDispatchThread) {
      return valueCache.colorIcon(property)
    }
    val readInputs = {
      val firstComponent = property.components.firstOrNull()
      val value = readLiveValue(property) ?: defaultValueProvider?.provideDefaultValue(property)
      val themeOverlay = readThemeOverlay(firstComponent)
      val namespaceResolver = firstComponent?.let(::readNamespaceResolver) ?: ResourceNamespace.Resolver.EMPTY_RESOLVER
      val valueResolver =
        PropertyValueResolver.forComponent(
          component = firstComponent,
          facet = facet,
          namespaceResolver = namespaceResolver,
          resolver = resolver,
          themeOverlayAttribute = { themeOverlay },
        )
      value to valueResolver
    }
    val (value, valueResolver) = if (app.isReadAccessAllowed) readInputs() else runReadAction(readInputs)
    // Resolve swatch icons outside our read action so GutterIconCache cannot deadlock against pending write actions.
    return valueResolver.resolveColorIcon(value)
  }

  /**
   * Returns the value of [property].
   *
   * On the EDT the value comes from [PropertyValueCache] and never from PSI. On other threads the live component value is read, under a
   * read action if needed.
   */
  fun getPropertyValue(property: NlPropertyItem): String? {
    if (property.components.isEmpty()) {
      return null
    }
    return readFromCacheOnEdt(onEdt = { valueCache.value(property) }) { readLiveValue(property) }
  }

  /**
   * Returns the cached enum values from the view handlers of [components] by attribute name (see [readViewHandlerEnumValues]), or an empty
   * map if they are not cached. Must be called on the EDT: the properties panel asks for them while painting, where PSI must not be read.
   */
  @RequiresEdt
  internal fun getViewHandlerEnumValues(components: List<NlComponent>): Map<String, Map<String, String>> =
    if (components.isEmpty()) emptyMap() else valueCache.viewHandlerEnumValues(components) ?: emptyMap()

  /** Re-reads the values of the shown properties (see [refreshValues]) once indexing has finished. Can be called on any thread. */
  internal fun refreshValuesWhenSmart() {
    ApplicationManager.getApplication()
      .invokeLater({ DumbService.getInstance(project).runWhenSmart { if (!isDisposed) refreshValues() } }, { isDisposed })
  }

  /**
   * Returns the result of [onEdt] on the EDT, which must read the [PropertyValueCache] and never PSI. On other threads returns the result
   * of [read], under a read action if needed.
   */
  private inline fun <T> readFromCacheOnEdt(onEdt: () -> T, crossinline read: () -> T): T {
    val app = ApplicationManager.getApplication()
    return when {
      app.isDispatchThread -> onEdt()
      app.isReadAccessAllowed -> read()
      else -> runReadAction { read() }
    }
  }

  /**
   * Returns the cached validation of the saved value of [property] without lint (see [NlPropertyItem.validateWithoutLint]), or null if it
   * is not cached or lint issues decide. Must be called on the EDT.
   */
  @RequiresEdt
  internal fun getCachedValidation(property: NlPropertyItem): Pair<EditingErrorCategory, String>? = valueCache.validation(property)

  /** Returns the cached XML namespace declarations visible from [component], or null if they are not cached. Must be called on the EDT. */
  internal fun getCachedNamespaceResolver(component: NlComponent?): ResourceNamespace.Resolver? = valueCache.namespaceResolver(component)

  /**
   * Re-reads the values of the shown properties on a background thread, and notifies listeners if they changed, or always if [alwaysNotify]
   * is true. Must be called on the EDT.
   */
  internal fun refreshValues(alwaysNotify: Boolean = false) {
    val currentDefaultValueProvider = defaultValueProvider
    valueCache.refresh(properties, alwaysNotify) { components, props ->
      readValueSnapshotWithoutIcons(components, props, currentDefaultValueProvider, resolver)
    }
  }

  fun setPropertyValue(property: NlPropertyItem, newValue: String?) {
    assert(ApplicationManager.getApplication().isDispatchThread)
    if (property.project.isDisposed || property.components.isEmpty()) {
      return
    }
    val componentName = if (property.components.size == 1) property.components[0].tagName else "Multiple"
    val compatibleAttribute = compatibleMarginAttribute(property)
    val compatibleProperty = compatibleAttribute?.let { properties.getOrNull(property.namespace, it) }

    @Suppress("DEPRECATION") property.components.forEach { it.snapshot?.setAttribute(property.name, property.namespace, null, newValue) }
    // The XML is written later, so show the new value until then.
    val pendingWrite = valueCache.beginWrite(listOfNotNull(property, compatibleProperty), property.components, newValue)

    ApplicationManager.getApplication()
      .invokeLater(
        {
          var written = false
          try {
            NlWriteCommandActionUtil.run(property.components, "Set $componentName.${property.name} to $newValue") {
              property.components.forEach { it.setAttribute(property.namespace, property.name, newValue) }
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
              written = true
            }
          } finally {
            valueCache.endWrite(pendingWrite, written)
            // Update all editors: others may show the same property, and a failed write must be undone in the editor that made it.
            refreshValues(alwaysNotify = true)
          }
        },
        { isDisposed },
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
    val targetSurface = if (isDisposed) null else surface
    if (targetSurface == null) {
      loadGeneration.incrementAndGet()
      lastUpdateCompleted = true
      valueCache.clear()
      defaultValueProvider = null
      updateLiveListeners(Collections.emptyList())
    }
    if (targetSurface != activeSurface) {
      val old = activeSurface
      activeSurface = targetSurface
      updateDesignSurface(old, targetSurface)
      updateActiveSceneView(targetSurface)
    }
    targetSurface?.let { active -> designSurfaceListener.componentSelectionChanged(active, selection) }
  }

  private fun updateActiveSceneView(surface: DesignSurface<*>?) {
    val sceneView = surface?.focusedSceneView
    activeSceneView = sceneView
    sceneView?.let { Disposer.register(it, WeakReferenceDisposableWrapper { activeSceneView = null }) }
  }

  private fun updateDesignSurface(old: DesignSurface<*>?, new: DesignSurface<*>?) {
    listenToModel(new?.model, expectedSurface = new)
    // The surface may get its model later, or replace it, while it stays the active surface.
    // Re-check surface.model in onSubscription so a model set while the collector is starting is not missed.
    val newJob = new?.let { surface ->
      supervisorScope.launch {
        surface.modelChanged
          .onSubscription { emit(emptyList()) }
          .collect {
            withContext(Dispatchers.EDT) {
              if (listenToModel(surface.model, expectedSurface = surface)) {
                updateActiveSceneView(surface)
                cachedResolver = createResolverCache(surface)
                // When selection is empty the panel shows the root component, and replacing the model does not fire selectionChanged.
                designSurfaceListener.componentSelectionChanged(surface, selection)
              }
            }
          }
      }
    }
    surfaceModelsJob.getAndSet(newJob)?.cancel()
    old?.removeListener(designSurfaceListener)
    new?.addListener(designSurfaceListener)
    cachedResolver = createResolverCache(new)
  }

  /**
   * Registers [modelListener] on [model] instead of the previous model. Returns true if the listened model changed. The cached values are
   * refreshed on model changes, so the listener must always be on the model of the active surface.
   */
  private fun listenToModel(model: NlModel?, expectedSurface: DesignSurface<*>?): Boolean {
    if (expectedSurface != activeSurface || (model != null && isDisposed)) {
      return false
    }
    if (model == listenedModel.get()) {
      return false
    }
    listenedModel.getAndSet(model)?.removeListener(modelListener)
    if (model != null) {
      model.addListener(modelListener)
      // Re-check in case dispose() or useDesignSurface() raced with attaching the listener.
      if (expectedSurface != activeSurface || isDisposed) {
        listenedModel.compareAndSet(model, null)
        model.removeListener(modelListener)
        return false
      }
    }
    return true
  }

  private fun scheduleRefreshValues() {
    updateQueue.queue(
      object : Update(refreshIdentity) {
        override fun run() {
          if (ApplicationManager.getApplication().isDispatchThread) {
            refreshValues()
          } else {
            ApplicationManager.getApplication().invokeLater({ refreshValues() }, { isDisposed })
          }
        }
      }
    )
  }

  private fun scheduleSelectionUpdate(surface: DesignSurface<*>?, components: List<NlComponent>) {
    updateLiveListeners(Collections.emptyList())
    updateQueue.queue(
      object : Update(updateIdentity) {
        override fun run() {
          handleSelectionUpdate(surface, components)
        }
      }
    )
  }

  private fun getRootComponent(surface: DesignSurface<*>?): List<NlComponent> {
    return surface?.models?.singleOrNull()?.treeReader?.components?.singleOrNull()?.let { listOf(it) } ?: return emptyList()
  }

  private fun wantSelectionUpdate(surface: DesignSurface<*>?): Boolean {
    return surface != null && surface == activeSurface && !facet.isDisposed
  }

  private fun handleSelectionUpdate(surface: DesignSurface<*>?, components: List<NlComponent>) {
    // Obtaining the properties, especially the first time around on a big project
    // can take close to a second, so we do it on a separate thread..
    loadProperties(components) { wantSelectionUpdate(surface) }
  }

  private fun updateLiveListeners(components: List<NlComponent>) {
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

  private fun loadProperties(components: List<NlComponent>, wantUpdate: () -> Boolean) {
    if (!wantUpdate()) {
      return
    }
    lastUpdateCompleted = false
    val currentLoadGeneration = loadGeneration.incrementAndGet()
    val modality = ModalityState.defaultModalityState()
    val newDefaultValueProvider = createDefaultPropertyValueProvider()
    val getProperties = Callable {
      val newProperties = provider.getProperties(this@NlPropertiesModel, components)
      val (newSnapshot, valueResolver) = readValueSnapshotWithoutIcons(components, newProperties, newDefaultValueProvider, resolver)
      Triple(newProperties, newSnapshot, valueResolver)
    }
    val notifyUI =
      Consumer<Triple<PropertiesTable<NlPropertyItem>, PropertyValueSnapshot, PropertyValueResolver?>> {
        (newProperties, newSnapshot, valueResolver) ->
        try {
          if (wantUpdate() && loadGeneration.get() == currentLoadGeneration) {
            updateLiveListeners(components)
            properties = newProperties
            defaultValueProvider = newDefaultValueProvider
            valueCache.show(newSnapshot, valueResolver)
            firePropertiesGenerated()
            if (!newSnapshot.hasResolver && cachedResolver.getCachedValueOrUpdate() != null) {
              refreshValues()
            }
          }
        } finally {
          if (loadGeneration.get() == currentLoadGeneration) {
            updateCount++
            lastUpdateCompleted = true
          }
        }
      }
    ReadAction.nonBlocking(getProperties)
      .inSmartMode(project)
      .coalesceBy(this, updateIdentity)
      .expireWith(this)
      .finishOnUiThread(modality, notifyUI)
      .submit(AppExecutorUtil.getAppExecutorService())
      .onError {
        ApplicationManager.getApplication()
          .invokeLater(
            {
              if (loadGeneration.get() == currentLoadGeneration) {
                lastUpdateCompleted = true
              }
            },
            modality,
            { isDisposed },
          )
      }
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

  fun browseToValue(property: NlPropertyItem) {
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
      if (!sameAsTheCurrentLiveListeners(displayedComponents)) {
        scheduleSelectionUpdate(surface, displayedComponents)
      }
    }
  }

  private inner class NlModelListener : ModelListener {
    // The XML of the model changed. The panel only needs an update if a shown value changed.
    override fun modelChanged(model: NlModel) {
      scheduleRefreshValues()
    }

    override fun modelDerivedDataChanged(model: NlModel) = notifyModelUpdated()

    override fun modelLiveUpdate(model: NlModel) = notifyModelUpdated()

    // Rendering or a live edit may have changed default values or live values, so always update the panel.
    private fun notifyModelUpdated() {
      scheduleRefreshValues()
      // Move the handling onto the event dispatch thread in case this notification is sent from a
      // different thread:
      ApplicationManager.getApplication().invokeLater({ firePropertyValueChangeIfNeeded() }, { isDisposed })
    }
  }
}
