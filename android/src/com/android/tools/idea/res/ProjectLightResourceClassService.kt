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
package com.android.tools.idea.res

import com.android.ide.common.resources.AndroidManifestPackageNameUtils
import com.android.projectmodel.ExternalAndroidLibrary
import com.android.tools.idea.findAllLibrariesWithResources
import com.android.tools.idea.findDependenciesWithResources
import com.android.tools.idea.projectsystem.LightResourceClassService
import com.android.tools.idea.projectsystem.PROJECT_SYSTEM_BUILD_TOPIC
import com.android.tools.idea.projectsystem.PROJECT_SYSTEM_SYNC_TOPIC
import com.android.tools.idea.projectsystem.ProjectSystemBuildManager
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager
import com.android.tools.idea.projectsystem.getModuleSystem
import com.android.tools.idea.projectsystem.getProjectSystem
import com.android.tools.idea.res.ModuleRClass.SourceSet
import com.android.tools.idea.res.ResourceRepositoryRClass.Transitivity
import com.android.tools.idea.util.androidFacet
import com.android.utils.concurrency.getAndUnwrap
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.google.common.collect.Multimap
import com.google.common.collect.Multimaps
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.facet.ProjectFacetManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiPackage
import com.intellij.psi.impl.PsiModificationTrackerImpl
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchScopeUtil
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.containers.TreeTraversal
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Optional
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.android.augment.AndroidLightField.FieldModifier
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.caches.project.CachedValue

/**
 * A [LightResourceClassService] that provides R classes for local modules by finding manifests of all Android modules in the project. This
 * implementation of [LightResourceClassService] is intended for use with the Gradle build system.
 */
@Service(Service.Level.PROJECT)
class ProjectLightResourceClassService(
  private val project: Project,
  private val coroutineScope: CoroutineScope,
) : LightResourceClassService {
  companion object {
    private const val MAX_FLUSH_RETRIES = 1

    @JvmStatic fun getInstance(project: Project) = project.getService(ProjectLightResourceClassService::class.java)!!
  }

  /** Cache of created classes for a given AAR. */
  private val aarClassesCache: Cache<ExternalAndroidLibrary, Optional<PsiClass>> = CacheBuilder.newBuilder().build()

  /** Cache of created classes for a given module. */
  private val moduleClassesCache: Cache<AndroidFacet, Optional<PsiClass>> = CacheBuilder.newBuilder().build()

  /** Cache for information that should be updated whenever the set of AAR dependencies changes. */
  private var aarInfo: CachedValue<AARInfo> =
    CachedValue(project) { CachedValueProvider.Result(AARInfo(project), ProjectRootManager.getInstance(project)) }

  private val invalidationLock = Object()
  private var flushScheduled = false
  private var pendingDropPsiCaches = false
  private var pendingAarInvalidation = false
  private val pendingBuildRClasses: MutableSet<ModuleRClass> = Collections.newSetFromMap(IdentityHashMap())

  init {
    val connection = project.messageBus.connect(coroutineScope)

    // Sync can remove facets or change configuration of modules in a way that affects R classes,
    // e.g. make them non-transitive.
    connection.subscribe(
      PROJECT_SYSTEM_SYNC_TOPIC,
      ProjectSystemSyncManager.SyncResultListener {
        moduleClassesCache.invalidateAll()
        scheduleInvalidation(dropPsiCaches = true)
      },
    )

    connection.subscribe(
      PROJECT_SYSTEM_BUILD_TOPIC,
      object : ProjectSystemBuildManager.BuildListener {
        override fun buildCompleted(result: ProjectSystemBuildManager.BuildResult) {
          if (result.mode != ProjectSystemBuildManager.BuildMode.CLEAN && result.status == ProjectSystemBuildManager.BuildStatus.SUCCESS) {
            // The light R classes with final fields might use the actual IDs when available. If the
            // project is successfully compiled, new IDs might have been generated. Refresh their
            // backing IDs lazily in place and invalidate only the affected modules off the EDT
            // rather than dropping global PSI/K2 caches on every build.
            val affectedRClasses =
              moduleClassesCache
                .asMap()
                .values
                .asSequence()
                .mapNotNull { it.orElse(null) as? ModuleRClass }
                .filter(ModuleRClass::usesBackingClass)
                .filterNot { it.facet.isDisposed || it.facet.module.isDisposed }
                .toList()
            if (affectedRClasses.isNotEmpty()) {
              scheduleInvalidation(buildRClasses = affectedRClasses)
            }
          }
        }
      },
    )

    // Light classes for AARs store a reference to the Library in UserData. These Library instances
    // can become stale during sync, which confuses Kotlin (consumer of the information in
    // UserData). Invalidate the AAR R classes cache when the library table changes.
    connection.subscribe(
      WorkspaceModelTopics.CHANGED,
      object : WorkspaceModelChangeListener {
        override fun beforeChanged(event: VersionedStorageChange) {
          // There are already plenty of cache invalidation handlers listening on workspace model
          // change events even in base IntelliJ, and they have ordering interdependencies, so
          // don't try to dropPsiCaches until the state has settled. Otherwise, invalidating
          // some cache could make it access another cache that has already been invalidated
          // by the event that we're handling right now.
          if (aarClassesCache.size() == 0L) return
          // TODO? can actually extract affected libraries from the event for more granularity.
          //   It's easier to do by listening on `LibraryInfoListener.TOPIC` instead, which is
          //   emitted when LibraryInfoCache is partially invalidated, and contains a list of
          //   invalidated `LibraryInfo`s - just have to reverse `findIdeaLibrary` on them.
          scheduleInvalidation(invalidateAars = true)
        }
      },
    )
  }

  private fun scheduleInvalidation(
    dropPsiCaches: Boolean = false,
    invalidateAars: Boolean = false,
    buildRClasses: Collection<ModuleRClass> = emptyList(),
  ) {
    if (project.isDisposed) return
    synchronized(invalidationLock) {
      if (project.isDisposed || !coroutineScope.isActive) return
      if (dropPsiCaches) pendingDropPsiCaches = true
      if (invalidateAars) pendingAarInvalidation = true
      pendingBuildRClasses.addAll(buildRClasses)
      if (!flushScheduled) {
        flushScheduled = true
        launchFlushLocked()
      }
    }
  }

  private fun launchFlushLocked() {
    val job = coroutineScope.launch { flushPendingInvalidations() }
    job.invokeOnCompletion { cause ->
      synchronized(invalidationLock) {
        if (cause == null && !project.isDisposed && coroutineScope.isActive && hasPendingWorkLocked()) {
          launchFlushLocked()
        } else {
          if (cause != null || project.isDisposed || !coroutineScope.isActive) {
            clearPendingWorkLocked()
          }
          flushScheduled = false
          invalidationLock.notifyAll()
        }
      }
    }
  }

  private fun hasPendingWorkLocked(): Boolean = pendingDropPsiCaches || pendingAarInvalidation || pendingBuildRClasses.isNotEmpty()

  private fun clearPendingWorkLocked() {
    pendingDropPsiCaches = false
    pendingAarInvalidation = false
    pendingBuildRClasses.clear()
  }

  private suspend fun flushPendingInvalidations() {
    var consecutiveFailures = 0
    while (true) {
      synchronized(invalidationLock) {
        if (project.isDisposed || !hasPendingWorkLocked()) {
          return
        }
      }

      var snapshotted = false
      var dropPsiCaches = false
      var invalidateAars = false
      var buildRClasses: List<ModuleRClass> = emptyList()
      try {
        runBackgroundWriteActionWhenCompletionIdle(project) {
          synchronized(invalidationLock) {
            dropPsiCaches = pendingDropPsiCaches
            invalidateAars = pendingAarInvalidation
            buildRClasses = pendingBuildRClasses.toList()
            clearPendingWorkLocked()
            snapshotted = true
          }

          // Bump backing class generations under the write lock so no concurrent read action in
          // InnerRClassBase.getFields() can cache pre-build fields under the incremented generation.
          buildRClasses.forEach(ModuleRClass::invalidateBackingClass)

          if (invalidateAars && aarClassesCache.size() > 0L) {
            aarClassesCache.invalidateAll()
            dropPsiCaches = true
          }

          if (dropPsiCaches) {
            PsiManager.getInstance(project).dropPsiCaches()
          } else if (buildRClasses.isNotEmpty()) {
            PsiManager.getInstance(project).dropResolveCaches()
            // Advance PsiModificationTracker.MODIFICATION_COUNT so project-scoped Java constant
            // evaluation caches (JavaConstantExpressionEvaluator) refresh updated R-field IDs,
            // without firing PROP_UNLOADED_PSI (which triggers a global K2 session cache wipe).
            @Suppress("DEPRECATION", "UnstableApiUsage")
            (PsiModificationTracker.getInstance(project) as? PsiModificationTrackerImpl)?.incCounter()
            // Compute affected modules under the write lock so the module dependency graph and
            // KaModule resolution stay consistent with any concurrent workspace model changes.
            // Only FieldModifier.FINAL (application/leaf) R classes take this path, so the
            // dependent set is small and this runs off the EDT.
            val affectedModules =
              buildRClasses
                .asSequence()
                .filterNot { it.facet.isDisposed }
                .map { it.facet.module }
                .filterNot(Module::isDisposed)
                .toList()
                .getTransitiveResourceDependents()
            publishKotlinOutOfBlockModifications(affectedModules, thisLogger())
            DaemonCodeAnalyzer.getInstance(project).restart(this@ProjectLightResourceClassService)
          }
        }
        consecutiveFailures = 0
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (e is ControlFlowException) throw e
        thisLogger().error("Failed to flush ProjectLightResourceClassService invalidations", e)
        consecutiveFailures++
        if (consecutiveFailures <= MAX_FLUSH_RETRIES) {
          if (snapshotted) {
            synchronized(invalidationLock) {
              if (!project.isDisposed && coroutineScope.isActive) {
                if (dropPsiCaches) pendingDropPsiCaches = true
                if (invalidateAars) pendingAarInvalidation = true
                pendingBuildRClasses.addAll(buildRClasses)
              }
            }
          }
        } else {
          // Only clear pending work if the failure occurred before taking a snapshot; otherwise
          // preserve any newer invalidations queued concurrently after the failed batch.
          if (!snapshotted) {
            synchronized(invalidationLock) { clearPendingWorkLocked() }
          }
          return
        }
      }
    }
  }

  /**
   * Blocks until all currently queued invalidations finish flushing. Must not be called while holding a read, write, or write-intent lock.
   */
  @TestOnly
  @Throws(TimeoutException::class)
  fun awaitPendingInvalidations(timeout: Long, unit: TimeUnit) {
    val deadlineNanos = System.nanoTime() + unit.toNanos(timeout)
    synchronized(invalidationLock) {
      while (flushScheduled || hasPendingWorkLocked()) {
        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
        if (remainingMs <= 0) {
          throw TimeoutException("Timed out waiting for pending ProjectLightResourceClassService invalidations")
        }
        invalidationLock.wait(remainingMs)
      }
    }
  }

  override fun getLightRClasses(qualifiedName: String, scope: GlobalSearchScope): List<PsiClass> {
    val packageName = qualifiedName.dropLast(2)
    return (getModuleRClasses(packageName) + getAarRClasses(packageName))
      .filter { it.qualifiedName == qualifiedName && PsiSearchScopeUtil.isInScope(scope, it) }
      .toList()
  }

  override fun getLightRClassesAccessibleFromModule(module: Module): Collection<PsiClass> {
    val androidFacet = module.androidFacet ?: return emptySet()

    val result = mutableListOf<PsiClass>()

    getModuleRClass(androidFacet)?.let(result::add)

    // Dependencies and libraries are sorted, but the actual order doesn't matter; this is to ensure
    // stability and prevent bugs like b/313521550.
    for (dependency in AndroidDependenciesCache.getAllAndroidDependencies(module, false).sortedBy(AndroidFacet::getName)) {
      getModuleRClass(dependency)?.let(result::add)
    }

    for (aarLibrary in findDependenciesWithResources(module).values.sortedBy(ExternalAndroidLibrary::libraryName)) {
      val packageName = aarLibrary.packageName ?: aarInfo.value.packageNames[aarLibrary] ?: continue
      getAarRClass(aarLibrary, packageName)?.let(result::add)
    }

    return result
  }

  override fun getLightRClassesDefinedByModule(module: Module): Collection<PsiClass> {
    val facet = module.androidFacet ?: return emptyList()
    return listOfNotNull(getModuleRClass(facet))
  }

  override fun getLightRClassesContainingModuleResources(module: Module): Collection<PsiClass> {
    if (module.androidFacet == null) return emptyList()
    val modules = HashSet<Module>().also { ModuleUtilCore.collectModulesDependsOn(module, it) }
    return modules.asSequence().mapNotNull { it.androidFacet }.mapNotNull(::getModuleRClass).toSet()
  }

  private fun getModuleRClasses(packageName: String): Sequence<PsiClass> {
    return findAndroidFacetsWithPackageName(packageName).asSequence().mapNotNull(::getModuleRClass)
  }

  private fun getModuleRClass(facet: AndroidFacet): PsiClass? {
    return moduleClassesCache
      .getAndUnwrap(facet) {
        val psiManager = PsiManager.getInstance(project)
        // TODO: get this from the model
        val isLibraryProject = facet.configuration.isLibraryProject

        val module = facet.module
        val moduleSystem = module.getModuleSystem()
        if (!moduleSystem.supportsAndroidResources) return@getAndUnwrap Optional.empty()

        val transitivity = if (moduleSystem.isRClassTransitive) Transitivity.TRANSITIVE else Transitivity.NON_TRANSITIVE

        val sourceSet = ResourceClassToken.getSourceSet(module)

        val useConstantIds =
          when (sourceSet) {
            SourceSet.MAIN -> moduleSystem.applicationRClassConstantIds
            SourceSet.TEST -> moduleSystem.testRClassConstantIds
          }

        val fieldModifier = if (isLibraryProject || !useConstantIds) FieldModifier.NON_FINAL else FieldModifier.FINAL

        Optional.of(ModuleRClass(facet, psiManager, sourceSet, transitivity, fieldModifier))
      }
      .orElse(null)
  }

  private fun getAarRClasses(packageName: String): Sequence<PsiClass> {
    return aarInfo.value.librariesByPackage[packageName].asSequence().mapNotNull { aarLibrary -> getAarRClass(aarLibrary, packageName) }
  }

  private fun getAarRClass(aarLibrary: ExternalAndroidLibrary, packageName: String): PsiClass? {
    val ideaLibrary = findIdeaLibrary(aarLibrary) ?: return null

    // Build the class from what is currently on disk. It may be null if the necessary files are
    // not there.
    return aarClassesCache
      .getAndUnwrap(aarLibrary) {
        val psiManager = PsiManager.getInstance(project)

        Optional.ofNullable(
          aarLibrary.symbolFile
            ?.toFile()
            ?.takeIf { it.exists() }
            ?.let { symbolFile -> TransitiveAarRClass(psiManager, ideaLibrary, packageName, symbolFile, aarLibrary.address) }
        )
      }
      .orElse(null)
  }

  private fun findIdeaLibrary(modelLibrary: ExternalAndroidLibrary): Library? {
    // TODO(b/118485835): Store this mapping at sync time and use it here.
    return LibraryTablesRegistrar.getInstance().getLibraryTable(project).libraries.firstOrNull {
      it.name?.endsWith(modelLibrary.libraryName()) == true
    }
  }

  override fun findRClassPackage(packageName: String): PsiPackage? {
    return if (packageName in aarInfo.value.packagesAndParents || project.getProjectSystem().isNamespaceOrParentPackage(packageName)) {
      AndroidLightPackage.withName(packageName, project)
    } else {
      null
    }
  }

  override fun getAllLightRClasses(): Collection<PsiClass> {
    // The classes are sorted, but the actual order doesn't matter; this is to ensure stability and
    // prevent bugs like b/313521550.
    val libraryClasses =
      aarInfo.value.librariesByPackage
        .entries()
        .sortedBy { (_, library) -> library.libraryName() }
        .asSequence()
        .mapNotNull { (packageName, library) -> getAarRClass(library, packageName) }
    val moduleClasses =
      ProjectFacetManager.getInstance(project).getFacets(AndroidFacet.ID).sortedBy(AndroidFacet::getName).asSequence().mapNotNull {
        getModuleRClass(it)
      }

    return (libraryClasses + moduleClasses).toList()
  }

  private fun findAndroidFacetsWithPackageName(packageName: String): Collection<AndroidFacet> {
    val facetsInferredFromPackageName = findAndroidFacetsWithExactPackageName(packageName)
    return if (packageName.endsWith(".test")) {
      facetsInferredFromPackageName + findAndroidFacetsWithExactPackageName(packageName.substringBeforeLast('.'))
    } else {
      facetsInferredFromPackageName
    }
  }

  private fun findAndroidFacetsWithExactPackageName(packageName: String): Collection<AndroidFacet> {
    // The facets are sorted, but the actual order doesn't matter; this is to ensure stability and
    // prevent bugs like b/313521550.
    return project.getProjectSystem().getAndroidFacetsWithPackageName(packageName).sortedBy(AndroidFacet::getName)
  }

  class AARInfo(project: Project) {
    /** All AAR dependencies in a project, indexed by their package name. */
    val librariesByPackage: Multimap<String, ExternalAndroidLibrary>

    /** In-memory cache of AAR package names that have been read from manifest files. */
    val packageNames: Map<ExternalAndroidLibrary, String>

    /** Names of all packages that have resource classes in AARs, directly or in subpackages. */
    val packagesAndParents: Set<String>

    init {
      val libsWithResources = findAllLibrariesWithResources(project).values
      val packageNames = mutableMapOf<ExternalAndroidLibrary, String>()
      librariesByPackage =
        Multimaps.index(libsWithResources) { aarLibrary ->
          aarLibrary.packageName ?: aarLibrary.readPackageNameFromManifest().also { packageName -> packageNames[aarLibrary] = packageName }
        }

      this.packageNames = packageNames
      packagesAndParents = buildSet {
        for (packageName in librariesByPackage.keys()) {
          var prefix = packageName
          while (prefix.isNotEmpty() && add(prefix)) {
            prefix = prefix.substringBeforeLast('.', missingDelimiterValue = "")
          }
        }
      }
    }

    private fun ExternalAndroidLibrary.readPackageNameFromManifest(): String {
      return try {
        manifestFile?.let(AndroidManifestPackageNameUtils::getPackageNameFromManifestFile)
      } catch (e: IOException) {
        null
      } ?: ""
    }
  }
}

private fun Iterable<Module>.getTransitiveResourceDependents() =
  TreeTraversal.PLAIN_BFS.unique().traversal<Module>(this) {
    if (it.isDisposed) emptyList() else it.getModuleSystem().getDirectResourceModuleDependents()
  }
