/*
 * Copyright (C) 2016 The Android Open Source Project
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
package com.android.tools.idea.res

import com.android.annotations.concurrency.Slow
import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.ide.common.resources.SingleNamespaceResourceRepository
import com.android.resources.ResourceType
import com.android.tools.idea.model.AndroidModel
import com.android.tools.idea.projectsystem.getModuleSystem
import com.android.tools.res.LocalResourceRepository
import com.android.tools.res.LocalResourceRepository.EmptyRepository
import com.android.utils.TraceUtils.simpleId
import com.google.common.base.MoreObjects
import com.intellij.codeInsight.completion.CompletionPhase
import com.intellij.codeInsight.completion.CompletionPhaseListener
import com.intellij.codeInsight.completion.impl.CompletionServiceImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.readAndBackgroundWriteAction
import com.intellij.openapi.client.ClientSessionsManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.android.facet.ResourceFolderManager
import org.jetbrains.android.facet.ResourceFolderManager.ResourceFolderListener
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.kotlin.analysis.api.KaPlatformInterface
import org.jetbrains.kotlin.analysis.api.platform.modification.publishModuleOutOfBlockModificationEvent
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.util.toKaModulesForModificationEvents

/** @see StudioResourceRepositoryManager.getModuleResources */
@VisibleForTesting
class ModuleResourceRepository
private constructor(
  private val facet: AndroidFacet,
  parentDisposable: Disposable,
  addDynamicResources: Boolean,
  delegates: List<LocalResourceRepository<VirtualFile>>? = null,
) : MemoryTrackingMultiResourceRepository(parentDisposable, facet.module.name), SingleNamespaceResourceRepository {

  private val registry = ResourceFolderRegistry.getInstance(facet.module.project)
  private val kotlinCacheInvalidator = ModuleResourceKotlinCacheInvalidator.getInstance(facet.module.project)
  private val _isLoaded = AtomicBoolean(false)
  @get:TestOnly
  val project: Project?
    get() = if (facet.isDisposed) null else facet.module.project.takeUnless(Project::isDisposed)

  /** Returns `true` after [ensureLoaded] has been called. */
  val isLoaded
    get() = _isLoaded.get()

  init {
    val childRepositories = delegates ?: computeChildRepositories()

    val dynamicResources: List<LocalResourceRepository<VirtualFile>> =
      if (addDynamicResources) {
        listOf(DynamicValueResourceRepository.create(facet, this))
      } else {
        emptyList()
      }

    setChildren(dynamicResources + childRepositories, emptyList(), emptyList())

    val resourceFolderListener = ResourceFolderListener { facet, folders ->
      if (facet.module === this.facet.module) {
        refreshChildren(folders)
      }
    }

    // We subscribe to EARLY_TOPIC and not TOPIC to ensure that our listeners execute and update the
    // resources before
    // any other ResourceFolderManager listener executes.
    facet.module.project.messageBus.connect(this).subscribe(ResourceFolderManager.EARLY_TOPIC, resourceFolderListener)
  }

  /**
   * Returns repositories for the resource directories in the given `facet` in the right order.
   *
   * Resource directories are fetched from [ResourceFolderManager] and are assumed to be in the order returned from
   * [SourceProviderManager.getCurrentSourceProviders], which is the inverse of what we need. The code in [MultiResourceRepository.getMap]
   * gives priority to child repositories which are earlier in the list, so after creating repositories for every folder, we add them in
   * reverse to the list.
   *
   * @param facet [AndroidFacet] that repositories will correspond to
   */
  private fun computeChildRepositories() = ResourceFolderManager.getInstance(facet).folders.asReversed().map { registry[facet, it, false] }

  override fun refreshChildren() {
    // There are no current scenarios where this function will be called on
    // ModuleResourceRepository.
    // If such a scenario needs to be implemented in the future, it is possible to fetch the current
    // list of folders from `ResourceFolderManager`.
    throw NotImplementedError()
  }

  @VisibleForTesting
  fun refreshChildren(resourceDirectories: List<VirtualFile>) {
    ResourceUpdateTracer.logDirect {
      "$simpleId.refreshChildren(${ResourceUpdateTracer.getInstance().pathsForLogging(resourceDirectories, facet.module.project)})"
    }

    // Non-folder repositories to put in front of the list.
    val other: MutableList<LocalResourceRepository<VirtualFile>> = mutableListOf()

    // Compute current roots.
    val map: MutableMap<VirtualFile, ResourceFolderRepository> = mutableMapOf()
    for (repository in localResources) {
      when (repository) {
        is ResourceFolderRepository -> map[repository.resourceDir] = repository
        is DynamicValueResourceRepository -> other.add(repository)
        else -> throw IllegalStateException("Unrecognized repository: $repository")
      }
    }

    // Compute new resource directories (it's possible for just the order to differ, or
    // for resource dirs to have been added and/or removed).
    val resources: MutableList<LocalResourceRepository<VirtualFile>> = ArrayList(resourceDirectories.size + other.size)
    resources.addAll(other)

    for (dir in resourceDirectories) {
      val repository = map.remove(dir) ?: registry[facet, dir]
      resources.add(repository)
    }

    if (resources == children) {
      // Nothing changed (including order); nothing to do
      assert(map.isEmpty()) // shouldn't have created any new ones
      return
    }

    for (removed in map.values) {
      removed.removeParent(this)
    }

    setChildren(resources, emptyList(), emptyList())
  }

  override fun getNamespace() = ResourceNamespace.RES_AUTO

  override fun getPackageName() = facet.getModuleSystem().getPackageName()

  override fun toString() = MoreObjects.toStringHelper(this).toString()

  override fun getNamespaces(): MutableSet<ResourceNamespace> = super<MemoryTrackingMultiResourceRepository>.getNamespaces()

  override fun getLeafResourceRepositories(): MutableCollection<SingleNamespaceResourceRepository> =
    super<MemoryTrackingMultiResourceRepository>.getLeafResourceRepositories()

  override fun invalidateCache(repository: SingleNamespaceResourceRepository, vararg types: ResourceType) {
    super.invalidateCache(repository, *types)
    scheduleKotlinCacheInvalidation()
  }

  override fun invalidateCache() {
    super.invalidateCache()
    scheduleKotlinCacheInvalidation()
  }

  private fun scheduleKotlinCacheInvalidation() {
    val module = facet.module
    if (facet.isDisposed || module.isDisposed || module.project.isDisposed) return
    kotlinCacheInvalidator.schedule(module)
  }

  /**
   * This method ensures any children repositories are loaded. This method is separated from the constructor to ensure we don't hold on to
   * any locks during expensive IO operations.
   */
  @Slow
  fun ensureLoaded() {
    children.forEach { (it as? ResourceFolderRepository)?.ensureLoaded() }
    _isLoaded.set(true)
  }

  companion object {
    /**
     * Creates a new resource repository for the given module, **not** including its dependent modules.
     *
     * The returned repository needs to be registered with a [com.intellij.openapi.Disposable] parent.
     *
     * @param facet the facet for the module
     * @return the resource repository
     */
    @JvmStatic
    fun forMainResources(facet: AndroidFacet, parentDisposable: Disposable) =
      createIfNotEmpty(facet, parentDisposable, addDynamicResources = AndroidModel.isRequired(facet))

    /**
     * Creates a new resource repository for the given module, **not** including its dependent modules.
     *
     * The returned repository needs to be registered with a [com.intellij.openapi.Disposable] parent.
     *
     * @param facet the facet for the module
     * @return the resource repository
     */
    @JvmStatic
    fun forTestResources(facet: AndroidFacet, parentDisposable: Disposable) =
      createIfNotEmpty(facet, parentDisposable, addDynamicResources = false)

    private fun createIfNotEmpty(
      facet: AndroidFacet,
      parentDisposable: Disposable,
      addDynamicResources: Boolean,
    ): LocalResourceRepository<VirtualFile> =
      if (!AndroidModel.isRequired(facet) && ResourceFolderManager.getInstance(facet).folders.isEmpty()) EmptyRepository()
      else ModuleResourceRepository(facet, parentDisposable, addDynamicResources)

    @TestOnly
    @JvmOverloads
    @JvmStatic
    fun createForTest(
      facet: AndroidFacet,
      resourceDirectories: Collection<VirtualFile>,
      dynamicResourceValueRepository: DynamicValueResourceRepository? = null,
    ): ModuleResourceRepository {
      assert(ApplicationManager.getApplication().isUnitTestMode)
      val delegates: MutableList<LocalResourceRepository<VirtualFile>> = mutableListOf()

      if (dynamicResourceValueRepository != null) delegates.add(dynamicResourceValueRepository)

      val resourceFolderRegistry = ResourceFolderRegistry.getInstance(facet.module.project)
      for (dir in resourceDirectories) {
        delegates.add(resourceFolderRegistry[facet, dir])
      }

      return ModuleResourceRepository(facet, parentDisposable = facet, addDynamicResources = false, delegates)
    }
  }
}

/**
 * Coalesces Kotlin out-of-block modification events triggered by [ModuleResourceRepository.invalidateCache] and executes them in a
 * suspending background [writeAction] instead of flooding the EDT with blocking write actions.
 */
@VisibleForTesting
@Service(Service.Level.PROJECT)
class ModuleResourceKotlinCacheInvalidator(
  private val project: Project,
  private val coroutineScope: CoroutineScope,
) {
  private val lock = Object()
  private val pendingModules = mutableSetOf<Module>()
  private var flushScheduled = false

  fun schedule(module: Module) {
    if (project.isDisposed || module.isDisposed) return
    synchronized(lock) {
      if (project.isDisposed || module.isDisposed || !coroutineScope.isActive) return
      pendingModules.add(module)
      if (!flushScheduled) {
        flushScheduled = true
        launchFlushLocked()
      }
    }
  }

  private fun launchFlushLocked() {
    val job = coroutineScope.launch { flush() }
    job.invokeOnCompletion { cause ->
      synchronized(lock) {
        if (cause == null && !project.isDisposed && coroutineScope.isActive && pendingModules.isNotEmpty()) {
          launchFlushLocked()
        } else {
          if (cause != null || project.isDisposed || !coroutineScope.isActive) {
            pendingModules.clear()
          }
          flushScheduled = false
          lock.notifyAll()
        }
      }
    }
  }

  @OptIn(KaPlatformInterface::class)
  private suspend fun flush() {
    while (true) {
      synchronized(lock) {
        if (pendingModules.isEmpty() || project.isDisposed) {
          return
        }
      }

      runBackgroundWriteActionWhenCompletionIdle(project) {
        val batch = synchronized(lock) { pendingModules.toList().also { pendingModules.clear() } }
        publishKotlinOutOfBlockModifications(batch, thisLogger())
      }
    }
  }

  @TestOnly fun hasPendingInvalidations(): Boolean = synchronized(lock) { flushScheduled || pendingModules.isNotEmpty() }

  /**
   * Blocks until all currently queued invalidations finish flushing. Callers on the EDT holding a write-intent lock must release it first
   * (see `AndroidTestUtils.waitForPendingInvalidations`).
   */
  @TestOnly
  fun awaitPendingInvalidations(timeout: Long, unit: TimeUnit) {
    val deadlineNanos = System.nanoTime() + unit.toNanos(timeout)
    synchronized(lock) {
      while (flushScheduled || pendingModules.isNotEmpty()) {
        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
        if (remainingMs <= 0) {
          throw TimeoutException("Timed out waiting for pending ModuleResourceKotlinCacheInvalidator flushes")
        }
        lock.wait(remainingMs)
      }
    }
  }

  companion object {
    @JvmStatic fun getInstance(project: Project): ModuleResourceKotlinCacheInvalidator = project.service()

    @JvmStatic fun getInstanceIfCreated(project: Project): ModuleResourceKotlinCacheInvalidator? = project.serviceIfCreated()
  }
}

/**
 * Publishes deduplicated K2 [KaModule.publishModuleOutOfBlockModificationEvent] notifications for [modules], isolating non-cancellation
 * exceptions per module and per [KaModule] so a failure in one module does not skip invalidating the rest of the batch.
 */
@OptIn(KaPlatformInterface::class)
internal fun publishKotlinOutOfBlockModifications(modules: Iterable<Module>, logger: Logger) {
  val kaModules = LinkedHashSet<KaModule>()
  for (module in modules) {
    try {
      if (module.isDisposed) continue
      kaModules.addAll(module.toKaModulesForModificationEvents())
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (e is ControlFlowException) throw e
      logger.error("Failed to resolve KaModules for module '${module.name}'", e)
    }
  }
  for (kaModule in kaModules) {
    try {
      kaModule.publishModuleOutOfBlockModificationEvent()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (e is ControlFlowException) throw e
      logger.error("Failed to publish Kotlin out-of-block modification event for $kaModule", e)
    }
  }
}

/**
 * Runs [action] inside a suspending [readAndBackgroundWriteAction] once code completion is not actively committing documents or calculating
 * candidates.
 *
 * Uses [readAndBackgroundWriteAction] rather than bare `writeAction` so IntelliJ's `NestedLocksThreadingSupport` acquires the write-intent
 * permit before marking a write action pending (`startPendingWaEarly = false`), preventing 3-way deadlocks with EDT code joining background
 * read/render tasks. Defers while completion is actively running to work around an IntelliJ Platform race in
 * `CompletionPhase.BgCalculation.doRestartBecauseOfWriteAction`, where an off-EDT `beforeWriteActionStart` cancels the completion indicator
 * before posting `invokeLater { indicator.scheduleRestart() }`, allowing `CompletionProgressIndicator.stop()` to hide the lookup and expire
 * the restart.
 *
 * Note: treating `runningPhase === exitedPhase` as idle relies on the implicit IntelliJ Platform invariant that
 * `CompletionServiceImpl.setCompletionPhase` runs on the EDT under the write-intent lock from publishing [CompletionPhaseListener.TOPIC]
 * through `Disposer.dispose(oldPhase)`, preventing the background write action from acquiring the write lock before `oldPhase`'s
 * `beforeWriteActionStart` listener is detached. (`ClientCompletionService.completionPhase` itself only asserts EDT.) Revisit this bypass
 * if a future IntelliJ Platform upgrade drops implicit EDT write-intent locks for callbacks that transition completion phases (e.g. Swing
 * focus listeners such as `BgCalculation.cancelOnEditorLoseFocus`).
 */
internal suspend inline fun runBackgroundWriteActionWhenCompletionIdle(project: Project, crossinline action: () -> Unit) {
  while (!project.isDisposed) {
    val exitedPhase = awaitCompletionIdle(project)
    if (project.isDisposed) return
    val executed = readAndBackgroundWriteAction {
      if (project.isDisposed) return@readAndBackgroundWriteAction value(true)
      val runningPhase = currentRunningCompletionPhase()
      if (runningPhase != null && runningPhase !== exitedPhase) return@readAndBackgroundWriteAction value(false)
      writeAction {
        if (!project.isDisposed) {
          action()
        }
        true
      }
    }
    if (executed) return
  }
}

@Suppress("UnstableApiUsage")
internal fun currentRunningCompletionPhase(): CompletionPhase? {
  val app = ApplicationManager.getApplication() ?: return null
  if (app.isDisposed || app.getServiceIfCreated(ClientSessionsManager::class.java) == null) return null
  val phase = CompletionServiceImpl.completionPhase
  return when (phase) {
    is CompletionPhase.CommittingDocuments,
    is CompletionPhase.Synchronous,
    is CompletionPhase.BgCalculation -> phase
    else -> null
  }
}

/**
 * Suspends until code completion leaves its active running phases (`CommittingDocuments`, `Synchronous`, `BgCalculation`), returning the
 * exiting [CompletionPhase] if woken synchronously from [CompletionPhaseListener.completionPhaseChanged] (which IntelliJ fires just before
 * disposing `oldPhase` and updating `CompletionServiceImpl.completionPhase`), or `null` if completion was already idle.
 *
 * Resumes synchronously rather than deferring via `invokeLater` so callers that synchronously wait for pending invalidations on the EDT
 * immediately after `setCompletionPhase` do not deadlock waiting for a subsequent EDT turn; see
 * [runBackgroundWriteActionWhenCompletionIdle] for the write-intent lock invariant this relies on.
 */
internal suspend fun awaitCompletionIdle(project: Project): CompletionPhase? {
  if (project.isDisposed || currentRunningCompletionPhase() == null) return null
  val app = ApplicationManager.getApplication() ?: return null
  if (app.isDisposed) return null
  return suspendCancellableCoroutine { cont ->
    val resumed = AtomicBoolean(false)
    val connection = app.messageBus.connect()
    fun finish(exitedPhase: CompletionPhase?) {
      if (resumed.compareAndSet(false, true)) {
        connection.disconnect()
        cont.resume(exitedPhase)
      }
    }
    cont.invokeOnCancellation {
      if (resumed.compareAndSet(false, true)) {
        connection.disconnect()
      }
    }
    try {
      connection.subscribe(
        CompletionPhaseListener.TOPIC,
        CompletionPhaseListener { isRunning ->
          if (!isRunning) {
            finish(CompletionServiceImpl.completionPhase)
          }
        },
      )
      if (app.isDisposed || project.isDisposed || currentRunningCompletionPhase() == null) {
        finish(null)
      } else {
        // Re-check on the next EDT turn to close the window where subscribing raced between
        // CompletionPhaseListener broadcast and completionPhaseHolder assignment.
        app.invokeLater(
          { if (app.isDisposed || project.isDisposed || currentRunningCompletionPhase() == null) finish(null) },
          ModalityState.any(),
        )
      }
    } catch (t: Throwable) {
      if (resumed.compareAndSet(false, true)) {
        connection.disconnect()
      }
      throw t
    }
  }
}
