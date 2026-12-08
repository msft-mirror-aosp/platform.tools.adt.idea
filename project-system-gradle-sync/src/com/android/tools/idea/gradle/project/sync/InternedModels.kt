/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.idea.gradle.project.sync

import com.android.builder.model.v2.ide.AndroidLibraryData
import com.android.builder.model.v2.ide.Edge
import com.android.builder.model.v2.ide.Library
import com.android.builder.model.v2.ide.LibraryInfo
import com.android.builder.model.v2.ide.ProjectInfo
import com.android.tools.idea.gradle.model.ClasspathType
import com.android.tools.idea.gradle.model.IdeAndroidLibrary
import com.android.tools.idea.gradle.model.IdeAndroidLibraryImpl
import com.android.tools.idea.gradle.model.IdeArtifactLibrary
import com.android.tools.idea.gradle.model.IdeJavaLibrary
import com.android.tools.idea.gradle.model.IdeJavaLibraryImpl
import com.android.tools.idea.gradle.model.IdePreResolvedModuleLibrary
import com.android.tools.idea.gradle.model.IdeUnresolvedAndroidLibrary
import com.android.tools.idea.gradle.model.IdeUnresolvedJavaLibrary
import com.android.tools.idea.gradle.model.IdeUnresolvedKmpAndroidModuleLibrary
import com.android.tools.idea.gradle.model.IdeUnresolvedLibrary
import com.android.tools.idea.gradle.model.IdeUnresolvedModuleLibrary
import com.android.tools.idea.gradle.model.IdeUnresolvedUnknownLibrary
import com.android.tools.idea.gradle.model.LibraryReference
import com.android.tools.idea.gradle.model.ResolverType
import com.android.tools.idea.gradle.model.impl.IdeDependenciesCoreDirect
import com.android.tools.idea.gradle.model.impl.IdeDependencyCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeModuleSourceSet
import com.android.tools.idea.gradle.model.impl.IdeUnresolvedLibraryTableImpl
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.google.common.cache.CacheLoader
import com.google.common.cache.LoadingCache
import java.io.File
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import org.jetbrains.annotations.VisibleForTesting

/** Small data class to store information for mapping projects to dependencies. */
internal data class ClasspathIdentifier(
  val buildId: BuildId,
  val projectPath: String,
  val artifact: IdeModuleSourceSet,
  val classpathType: ClasspathType,
)

/**
 * Wraps a Tooling API model proxy so it can be used as a cache key using reference identity (`===`) and [System.identityHashCode], avoiding
 * reflective proxy `equals`/`hashCode` invocations and synchronizing per proxy instance in Guava's [LoadingCache].
 */
internal class IdentityKey<out T : Any>(val value: T) {
  override fun equals(other: Any?): Boolean = other is IdentityKey<*> && value === other.value

  override fun hashCode(): Int = System.identityHashCode(value)
}

private fun <K : Any, V : Any> LoadingCache<IdentityKey<K>, V>.getByIdentity(proxy: K): V = get(IdentityKey(proxy))

private fun <K : Any, V : Any> Cache<IdentityKey<K>, V>.getByIdentity(proxy: K, loader: () -> V): V = get(IdentityKey(proxy), loader)

data class LibraryIdentity private constructor(val key: Any) {
  companion object {
    @VisibleForTesting
    fun fromLibrary(library: Library): LibraryIdentity =
      LibraryIdentity(
        run {
          library.libraryInfo?.let { "${it.group}:${it.name}:${it.version}${library.artifact?.absolutePath ?: ""}" }
            ?: library.projectInfo?.let { it.displayName }
            ?: error("Use IDE model as key for project dependencies")
        }
      )

    internal fun fromLibrary(library: CachedAgpModels.Library): LibraryIdentity =
      LibraryIdentity(
        library.libraryInfo?.let { "${it.group}:${it.name}:${it.version}${library.artifact?.absolutePath ?: ""}" }
          ?: library.projectInfo?.displayName
          ?: error("Use IDE model as key for project dependencies")
      )

    internal fun fromFile(file: File) = LibraryIdentity(file.path.toString())

    @VisibleForTesting fun fromIdeModel(library: IdeUnresolvedLibrary) = LibraryIdentity(library)
  }
}

class InternedModels(private val buildRootDirectory: File?) {
  private class LibraryEntry(
    val reference: LibraryReference,
    @Volatile var model: IdeUnresolvedLibrary,
    @Volatile var sourceLibrary: CachedAgpModels.Library? = null,
  )

  private val nextLibraryIndex = AtomicInteger()

  private val strings = ConcurrentHashMap<String, String>()
  private val librariesByReference = ConcurrentHashMap<LibraryReference, LibraryEntry>()
  // Map from a [LibraryIdentity] to its library table entry (reference, IDE model, and source AGP model for deterministic
  // naming/tie-breaking).
  private val librariesByIdentity = ConcurrentHashMap<LibraryIdentity, LibraryEntry>()

  private val edgesByProxy: LoadingCache<IdentityKey<Edge>, CachedAgpModels.Edge> =
    CacheBuilder.newBuilder().build(CacheLoader.from { key -> CachedAgpModels.Edge.createFromProxy(key.value) })

  private val projectInfosByProxy: LoadingCache<IdentityKey<ProjectInfo>, CachedAgpModels.ProjectInfo> =
    CacheBuilder.newBuilder().build(CacheLoader.from { key -> CachedAgpModels.ProjectInfo.createFromProxy(key.value) })

  private val libraryInfosByProxy: LoadingCache<IdentityKey<LibraryInfo>, CachedAgpModels.LibraryInfo> =
    CacheBuilder.newBuilder().build(CacheLoader.from { key -> CachedAgpModels.LibraryInfo.createFromProxy(key.value) })

  private val androidLibraryDataByProxy: LoadingCache<IdentityKey<AndroidLibraryData>, CachedAgpModels.AndroidLibraryData> =
    CacheBuilder.newBuilder().build(CacheLoader.from { key -> CachedAgpModels.AndroidLibraryData.createFromProxy(key.value) })

  private val libraryDataByProxy: Cache<IdentityKey<Library>, CachedAgpModels.Library> = CacheBuilder.newBuilder().build()
  // CachedAgpModels.Library uses reference identity for equals/hashCode, so it can key ConcurrentHashMap directly without IdentityKey.
  private val libraryReferencesByLibrary = ConcurrentHashMap<CachedAgpModels.Library, LibraryReference>()
  private val moduleLibraryIdentitiesByLibrary = ConcurrentHashMap<CachedAgpModels.Library, Optional<LibraryIdentity>>()

  private class ArtifactClasspathRef(
    val consumerId: ClasspathIdentifier,
    val consumerVariantName: String,
    val remappedClasspath: Lazy<IdeDependenciesCoreDirect>,
    val dependencyIndex: Int,
  ) : Comparable<ArtifactClasspathRef> {
    override fun compareTo(other: ArtifactClasspathRef): Int =
      compareValuesBy(
        this,
        other,
        { it.consumerId.buildId.asString },
        { it.consumerId.projectPath },
        { it.consumerVariantName },
        { it.consumerId.artifact.sourceSetName },
        { it.consumerId.artifact.canBeConsumed },
        { it.consumerId.classpathType.ordinal },
      )
  }

  private class PreparedLibraryTable(
    val libraryTable: IdeUnresolvedLibraryTableImpl,
    val canonicalReferencesByProvisionalIndex: Array<LibraryReference>,
  )

  @Volatile private var preparedState: PreparedLibraryTable? = null

  var artifactToLibraryReferenceMap: Map<File, LibraryReference>? = null
    private set

  private val projectReferenceToArtifactClasspathMap = ConcurrentHashMap<ClasspathIdentifier, ArtifactClasspathRef>()

  /** Resolves a provisional [LibraryReference] returned by `intern*()` prior to canonical remapping. */
  fun lookup(reference: LibraryReference): IdeUnresolvedLibrary = librariesByReference.getValue(reference).model

  fun intern(string: String) = strings.getOrPut(string) { string }

  fun internAndroidLibrary(key: IdeUnresolvedLibrary, factory: () -> IdeAndroidLibraryImpl) =
    createOrGetLibrary(LibraryIdentity.fromIdeModel(key), modelFactory = factory)

  internal fun internAndroidLibraryV2(v2Library: CachedAgpModels.Library, factory: () -> IdeAndroidLibraryImpl): LibraryReference {
    check(preparedState == null) { "Cannot intern libraries after prepare() has been called" }
    return libraryReferencesByLibrary.computeIfAbsent(v2Library) {
      val identity = LibraryIdentity.fromLibrary(v2Library)
      librariesByIdentity
        .compute(identity) { _, existing ->
          if (existing == null) {
            createEntry(factory(), v2Library)
          } else {
            // For Android libraries, when the build script classpath differs across projects/builds, the same artifact transform can run
            // multiple times into different AAR extraction folders. Always keep the lexicographically smallest folder for determinism.
            val oldFolder = existing.sourceLibrary?.androidLibraryData?.extractedFolder
            val newFolder = v2Library.androidLibraryData?.extractedFolder
            if (oldFolder != null && newFolder != null && newFolder < oldFolder) {
              val newModel = factory()
              existing.sourceLibrary = v2Library
              existing.model = newModel
            }
            existing
          }
        }!!
        .reference
    }
  }

  @VisibleForTesting
  fun internAndroidLibraryV2(v2Library: Library, factory: () -> IdeAndroidLibraryImpl): LibraryReference =
    internAndroidLibraryV2(getOrCreateLibraryData(v2Library, hasSourcesAndJavadoc = false), factory)

  fun internJavaLibrary(key: LibraryIdentity, factory: () -> IdeJavaLibraryImpl) = createOrGetLibrary(key, modelFactory = factory)

  internal fun internJavaLibraryV2(library: CachedAgpModels.Library, factory: () -> IdeJavaLibraryImpl): LibraryReference =
    internV2Library(library, factory)

  @VisibleForTesting
  fun internJavaLibraryV2(library: Library, factory: () -> IdeJavaLibraryImpl): LibraryReference =
    internJavaLibraryV2(getOrCreateLibraryData(library, hasSourcesAndJavadoc = false), factory)

  fun internModuleLibrary(key: LibraryIdentity, factory: () -> IdeUnresolvedLibrary) = createOrGetLibrary(key, modelFactory = factory)

  internal fun internModuleLibraryV2(library: CachedAgpModels.Library, factory: () -> IdeUnresolvedLibrary?): LibraryIdentity? {
    check(preparedState == null) { "Cannot intern libraries after prepare() has been called" }
    return moduleLibraryIdentitiesByLibrary
      .computeIfAbsent(library) {
        val ideModel = factory() ?: return@computeIfAbsent Optional.empty()
        val identity = LibraryIdentity.fromIdeModel(ideModel)
        internModuleLibrary(identity) { ideModel }
        Optional.of(identity)
      }
      .orElse(null)
  }

  internal fun internUnknownLibraryV2(library: CachedAgpModels.Library, factory: () -> IdeUnresolvedUnknownLibrary): LibraryReference =
    internV2Library(library, factory)

  @VisibleForTesting
  fun internUnknownLibraryV2(library: Library, factory: () -> IdeUnresolvedUnknownLibrary): LibraryReference =
    internUnknownLibraryV2(getOrCreateLibraryData(library, hasSourcesAndJavadoc = false), factory)

  internal fun getOrCreateEdge(edge: Edge): CachedAgpModels.Edge = edgesByProxy.getByIdentity(edge)

  internal fun getOrCreateProjectInfo(projectInfo: ProjectInfo): CachedAgpModels.ProjectInfo =
    projectInfosByProxy.getByIdentity(projectInfo)

  internal fun getOrCreateLibraryInfo(libraryInfo: LibraryInfo): CachedAgpModels.LibraryInfo =
    libraryInfosByProxy.getByIdentity(libraryInfo)

  internal fun getOrCreateAndroidLibraryData(data: AndroidLibraryData): CachedAgpModels.AndroidLibraryData =
    androidLibraryDataByProxy.getByIdentity(data)

  internal fun getOrCreateLibraryData(library: Library, hasSourcesAndJavadoc: Boolean): CachedAgpModels.Library =
    libraryDataByProxy.getByIdentity(library) {
      CachedAgpModels.Library.createFromProxy(
        proxy = library,
        hasSourcesAndJavadoc = hasSourcesAndJavadoc,
        getLibraryInfo = ::getOrCreateLibraryInfo,
        getProjectInfo = ::getOrCreateProjectInfo,
        getAndroidLibraryData = ::getOrCreateAndroidLibraryData,
      )
    }

  private fun internV2Library(library: CachedAgpModels.Library, factory: () -> IdeUnresolvedLibrary): LibraryReference =
    libraryReferencesByLibrary.computeIfAbsent(library) { createOrGetLibrary(LibraryIdentity.fromLibrary(library), library, factory) }

  /**
   * Finds an existing or creates a new library instance that match [key]. When creating a new library generates a unique library name based
   * on its artifact address.
   */
  private fun createOrGetLibrary(
    key: LibraryIdentity,
    sourceLibrary: CachedAgpModels.Library? = null,
    modelFactory: () -> IdeUnresolvedLibrary,
  ): LibraryReference {
    check(preparedState == null) { "Cannot intern libraries after prepare() has been called" }
    return librariesByIdentity.computeIfAbsent(key) { createEntry(modelFactory(), sourceLibrary) }.reference
  }

  private fun createEntry(model: IdeUnresolvedLibrary, sourceLibrary: CachedAgpModels.Library?): LibraryEntry {
    check(preparedState == null) { "Cannot intern libraries after prepare() has been called" }
    val reference = LibraryReference(nextLibraryIndex.getAndIncrement())
    return LibraryEntry(reference, model, sourceLibrary).also { librariesByReference[reference] = it }
  }

  // Note: Naming mechanism is going to change in the future when dependencies and libraries are separated. We will try to assign more
  // meaningful names to libraries representing different artifact variants under the same Gradle coordinates.
  private fun nameLibraries() {
    (0 until librariesByReference.size)
      .asSequence()
      .map { librariesByReference.getValue(LibraryReference(it)) }
      .filter { it.model is IdeArtifactLibrary }
      .groupBy { convertToLibraryName((it.model as IdeArtifactLibrary).artifactAddress, buildRootDirectory) }
      .forEach { (libraryName, unnamedLibrariesWithSameName) ->
        var counter = 0
        unnamedLibrariesWithSameName.sortedWith(libraryEntryComparator).forEach { entry ->
          val name = if (counter > 0) "$libraryName ($counter)" else libraryName
          val namedLibrary =
            when (val library = entry.model) {
              is IdeAndroidLibraryImpl -> library.copy(name = name)
              is IdeJavaLibraryImpl -> library.copy(name = name)
              else -> null
            }
          if (namedLibrary != null) {
            entry.model = namedLibrary
            counter++
          }
        }
      }
  }

  /**
   * Returns the library table. When [prepare] has been called, returns libraries in deterministic canonical order matching
   * [remapDependencies]; otherwise (e.g. test stub builders that do not run post-processors) preserves provisional indices so un-remapped
   * references remain aligned.
   */
  fun createLibraryTable(): IdeUnresolvedLibraryTableImpl {
    preparedState?.let {
      return it.libraryTable
    }
    nameLibraries()
    return IdeUnresolvedLibraryTableImpl(List(librariesByReference.size) { librariesByReference.getValue(LibraryReference(it)).model })
  }

  /**
   * Prepares [ModelCache] for running any post-processors previously returned in [IdeModelWithPostProcessor] instances by finalizing
   * library names and assigning deterministic canonical indices independent of concurrent interning order.
   */
  fun prepare() {
    if (preparedState != null) return
    // Assign deterministic display names first so every IdeArtifactLibrary has a unique name before canonical sorting.
    nameLibraries()

    val libraryCount = librariesByReference.size
    val sortedEntries =
      ArrayList<LibraryEntry>(libraryCount).apply {
        for (provisionalIndex in 0 until libraryCount) {
          add(librariesByReference.getValue(LibraryReference(provisionalIndex)))
        }
        sortWith(canonicalLibraryEntryComparator)
      }

    // Pre-allocate one shared canonical LibraryReference per unique library so materializing classpaths reuses them without per-edge
    // copies.
    val canonicalLibraries = ArrayList<IdeUnresolvedLibrary>(libraryCount)
    val provisionalToCanonicalReferences = arrayOfNulls<LibraryReference>(libraryCount)
    for (canonicalIndex in 0 until libraryCount) {
      val entry = sortedEntries[canonicalIndex]
      canonicalLibraries.add(entry.model)
      val provisionalIndex = entry.reference.libraryIndex
      provisionalToCanonicalReferences[provisionalIndex] =
        if (provisionalIndex == canonicalIndex) entry.reference else LibraryReference(canonicalIndex)
    }
    @Suppress("UNCHECKED_CAST") val canonicalReferencesByProvisionalIndex = provisionalToCanonicalReferences as Array<LibraryReference>
    val libraryTable = IdeUnresolvedLibraryTableImpl(canonicalLibraries)
    preparedState = PreparedLibraryTable(libraryTable, canonicalReferencesByProvisionalIndex)

    artifactToLibraryReferenceMap = buildMap {
      for (canonicalIndex in 0 until libraryCount) {
        val entry = sortedEntries[canonicalIndex]
        val canonicalReference = canonicalReferencesByProvisionalIndex[entry.reference.libraryIndex]
        when (val ideLibrary = entry.model) {
          is IdeAndroidLibrary -> ideLibrary.runtimeJarFiles.forEach { put(it, canonicalReference) }
          is IdeJavaLibrary -> put(ideLibrary.artifact, canonicalReference)
          else -> Unit
        }
      }
    }
  }

  /**
   * Remaps provisional [LibraryReference] targets in [dependenciesCore] to the canonical indices assigned by [prepare], reusing the shared
   * canonical [LibraryReference] instances and preserving existing objects when indices are already canonical.
   */
  internal fun remapDependencies(dependenciesCore: IdeDependenciesCoreDirect): IdeDependenciesCoreDirect {
    val canonicalReferences =
      checkNotNull(preparedState) { "InternedModels.prepare() must be called before remapping dependencies" }
        .canonicalReferencesByProvisionalIndex
    val provisionalDependencies = dependenciesCore.dependencies
    if (provisionalDependencies.isEmpty()) return dependenciesCore
    var anyReferenceChanged = false
    val remappedDependencies =
      ArrayList<IdeDependencyCoreImpl>(provisionalDependencies.size).apply {
        for (dependency in provisionalDependencies) {
          val provisionalReference = dependency.target
          val canonicalReference =
            if (provisionalReference.resolverType == ResolverType.GLOBAL) {
              canonicalReferences[provisionalReference.libraryIndex]
            } else {
              provisionalReference
            }
          if (canonicalReference !== provisionalReference) {
            anyReferenceChanged = true
            add(IdeDependencyCoreImpl(canonicalReference, dependency.dependencies))
          } else {
            add(dependency)
          }
        }
      }
    return if (anyReferenceChanged) IdeDependenciesCoreDirect(remappedDependencies) else dependenciesCore
  }

  @VisibleForTesting
  fun canonicalReference(provisionalReference: LibraryReference): LibraryReference {
    if (provisionalReference.resolverType != ResolverType.GLOBAL) return provisionalReference
    return checkNotNull(preparedState) { "InternedModels.prepare() must be called before resolving canonical references" }
      .canonicalReferencesByProvisionalIndex[provisionalReference.libraryIndex]
  }

  internal fun addProjectReferenceToArtifactClasspath(
    targetId: ClasspathIdentifier,
    consumerId: ClasspathIdentifier,
    consumerVariantName: String,
    remappedClasspath: Lazy<IdeDependenciesCoreDirect>,
    dependencyIndex: Int,
  ) {
    check(preparedState == null) { "Cannot register classpath references after prepare() has been called" }
    val candidate = ArtifactClasspathRef(consumerId, consumerVariantName, remappedClasspath, dependencyIndex)
    // Keep the smallest consumer ref so IdeDependenciesCoreRef picks the same referee regardless of thread arrival order.
    projectReferenceToArtifactClasspathMap.compute(targetId) { _, existingReference ->
      if (existingReference == null || candidate < existingReference) candidate else existingReference
    }
  }

  internal fun getProjectReferenceToArtifactClasspath(classpathId: ClasspathIdentifier): Pair<IdeDependenciesCoreDirect, Int>? {
    val classpathReference = projectReferenceToArtifactClasspathMap[classpathId] ?: return null
    // Evaluating the shared Lazy guarantees IdeDependenciesCoreRef shares the exact canonical IdeDependenciesCoreDirect with its owner.
    return classpathReference.remappedClasspath.value to classpathReference.dependencyIndex
  }

  @VisibleForTesting fun getLibraryByKey(libraryIdentity: LibraryIdentity) = librariesByIdentity[libraryIdentity]?.reference

  companion object {
    private fun <T> lexicographicalComparator(elementComparator: Comparator<T>): Comparator<List<T>> = Comparator { list1, list2 ->
      for (i in 0 until min(list1.size, list2.size)) {
        val comparison = elementComparator.compare(list1[i], list2[i])
        if (comparison != 0) return@Comparator comparison
      }
      list1.size - list2.size
    }

    // Comparing length first makes sure test fixtures come after a main library, purely for "cosmetic" reasons.
    private val sortedCapabilitiesComparator = lexicographicalComparator(compareBy<String> { it.length }.thenBy { it })

    private val sortedAttributesComparator = lexicographicalComparator(compareBy<Map.Entry<String, String>> { it.key }.thenBy { it.value })

    /**
     * Sorts library entries sharing a display name deterministically across syncs by their sorted capabilities, sorted attributes, and
     * artifact path, falling back to IDE model fields when [LibraryEntry.sourceLibrary] is absent (e.g. optional bootclasspath SDK jars).
     */
    private val libraryEntryComparator: Comparator<LibraryEntry> =
      compareBy<LibraryEntry, List<String>>(sortedCapabilitiesComparator) {
          it.sourceLibrary?.libraryInfo?.sortedCapabilities.orEmpty()
        }
        .thenBy(sortedAttributesComparator) {
          it.sourceLibrary?.libraryInfo?.sortedAttributes.orEmpty()
        }
        .thenBy {
          it.sourceLibrary?.artifact?.absolutePath
            ?: when (val library = it.model) {
              is IdeAndroidLibrary -> library.artifact?.path
              is IdeJavaLibrary -> library.artifact.path
              else -> null
            }
        }
        .thenBy { (it.model as? IdeAndroidLibrary)?.folder?.path }
        .thenBy { (it.model as? IdeArtifactLibrary)?.artifactAddress }

    private fun IdeUnresolvedLibrary.typeOrder(): Int =
      when (this) {
        is IdeUnresolvedAndroidLibrary -> 0
        is IdeUnresolvedJavaLibrary -> 1
        is IdePreResolvedModuleLibrary -> 2
        is IdeUnresolvedModuleLibrary -> 3
        is IdeUnresolvedKmpAndroidModuleLibrary -> 4
        is IdeUnresolvedUnknownLibrary -> 5
      }

    /**
     * Strict total order over finalized [LibraryEntry] instances used by [prepare] (after [nameLibraries]) to assign canonical indices
     * independent of concurrent thread arrival order. Exhaustive over the sealed [IdeUnresolvedLibrary] hierarchy.
     */
    private val canonicalLibraryEntryComparator: Comparator<LibraryEntry> =
      compareBy<LibraryEntry> { it.model.typeOrder() }
        .thenComparator { firstEntry, secondEntry ->
          val secondModel = secondEntry.model
          when (val firstModel = firstEntry.model) {
            is IdeUnresolvedAndroidLibrary ->
              compareValuesBy(
                firstModel,
                secondModel as IdeUnresolvedAndroidLibrary,
                { it.name },
                { it.artifactAddress },
                { it.artifact?.path },
                { it.folder?.path },
              )
            is IdeUnresolvedJavaLibrary ->
              compareValuesBy(
                firstModel,
                secondModel as IdeUnresolvedJavaLibrary,
                { it.name },
                { it.artifactAddress },
                { it.artifact.path },
              )
            is IdePreResolvedModuleLibrary ->
              compareValuesBy(
                firstModel,
                secondModel as IdePreResolvedModuleLibrary,
                { it.buildId },
                { it.projectPath },
                { it.variant },
                { it.sourceSet.sourceSetName },
                { it.sourceSet.canBeConsumed },
                { it.lintJar?.path },
              )
            is IdeUnresolvedModuleLibrary ->
              compareValuesBy(
                firstModel,
                secondModel as IdeUnresolvedModuleLibrary,
                { it.buildId },
                { it.projectPath },
                { it.variant },
                { it.artifact.path },
                { it.lintJar?.path },
              )
            is IdeUnresolvedKmpAndroidModuleLibrary ->
              compareValuesBy(
                firstModel,
                secondModel as IdeUnresolvedKmpAndroidModuleLibrary,
                { it.buildId },
                { it.projectPath },
                { it.lintJar?.path },
              )
            is IdeUnresolvedUnknownLibrary -> compareValues(firstModel.key, (secondModel as IdeUnresolvedUnknownLibrary).key)
          }
        }
        .then(libraryEntryComparator)
  }
}
