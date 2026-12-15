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
package com.android.tools.idea.gradle.model.impl

import com.android.tools.idea.gradle.model.IdeDependencyCore
import com.android.tools.idea.gradle.model.IdeLibrary
import com.android.tools.idea.gradle.model.IdeLibraryModelResolver
import com.android.tools.idea.gradle.model.IdeUnresolvedLibrary
import com.android.tools.idea.gradle.model.LibraryReference
import com.android.tools.idea.gradle.model.ResolverType
import java.io.Serializable
import java.util.WeakHashMap
import kotlin.collections.asSequence
import org.jetbrains.annotations.VisibleForTesting

class IdeLibraryModelResolverImpl
@VisibleForTesting
constructor(
  private val globalLibraryTable: IdeResolvedLibraryTableImpl?,
  private val kmpLibraryTable: KotlinMultiplatformIdeLibraryTable?,
) : IdeLibraryModelResolver {

  override fun resolve(unresolved: IdeDependencyCore, lenient: Boolean): Sequence<IdeLibrary> {
    val table =
      if (unresolved.target.resolverType == ResolverType.KMP_ANDROID) {
        kmpLibraryTable!!.libraries
      } else {
        globalLibraryTable!!.libraries
      }
    return when {
      unresolved.target.libraryIndex < table.size -> table[unresolved.target.libraryIndex].asSequence()
      lenient -> emptySequence()
      else -> throw IndexOutOfBoundsException("Index ${unresolved.target.libraryIndex} out of bounds, size: ${table.size} ")
    }
  }

  /**
   * Returns whether every reference in [dependencies] resolves to equal library lists in `this` and [other].
   *
   * Per-index results for a pair of resolvers are memoized lazily in [comparisonCache] so comparing thousands of artifacts across two sync
   * snapshots compares each referenced library table entry at most once while leaving unreferenced entries untouched.
   */
  internal fun hasSameResolvedLibraries(other: IdeLibraryModelResolverImpl, dependencies: List<IdeDependencyCoreImpl>): Boolean {
    if (this === other || dependencies.isEmpty()) return true
    if (globalLibraryTable === other.globalLibraryTable && kmpLibraryTable === other.kmpLibraryTable) return true
    val comparison = getOrCreateComparison(this, other)
    return dependencies.all { comparison.areEqual(this, other, it.target) }
  }

  /**
   * Returns the libraries [target] resolves to, or an empty list if the corresponding library table is not available or does not contain
   * it. Unlike [resolve] this never throws and does not allocate, so it is safe to use from equality checks.
   */
  private fun resolveOrEmpty(target: LibraryReference): List<IdeLibrary> {
    val table = if (target.resolverType == ResolverType.KMP_ANDROID) kmpLibraryTable else globalLibraryTable
    return table?.libraries?.getOrNull(target.libraryIndex).orEmpty()
  }

  private class TableComparison(globalSize: Int?, kmpSize: Int?) {
    // 0 = uncomputed, 1 = equal, -1 = not equal. Holds no references to resolvers or tables so WeakHashMap entries stay collectible.
    private val globalResults = globalSize?.let(::ByteArray)
    private val kmpResults = kmpSize?.let(::ByteArray)

    fun areEqual(first: IdeLibraryModelResolverImpl, second: IdeLibraryModelResolverImpl, target: LibraryReference): Boolean {
      val cache = (if (target.resolverType == ResolverType.KMP_ANDROID) kmpResults else globalResults) ?: return true
      val index = target.libraryIndex
      if (index !in cache.indices) {
        return first.resolveOrEmpty(target) == second.resolveOrEmpty(target)
      }
      val cached = cache[index].toInt()
      if (cached != 0) return cached > 0
      val equal = first.resolveOrEmpty(target) == second.resolveOrEmpty(target)
      cache[index] = if (equal) 1 else -1
      return equal
    }
  }

  companion object {
    // Kept out of instance fields so Workspace Model metadata and Kryo/Objenesis deserialization of resolvers remain unchanged.
    private val comparisonCache = WeakHashMap<IdeLibraryModelResolverImpl, WeakHashMap<IdeLibraryModelResolverImpl, TableComparison>>()

    private fun getOrCreateComparison(first: IdeLibraryModelResolverImpl, second: IdeLibraryModelResolverImpl): TableComparison {
      val (primary, secondary) = if (System.identityHashCode(first) <= System.identityHashCode(second)) first to second else second to first
      synchronized(comparisonCache) {
        comparisonCache[primary]?.get(secondary)?.let {
          return it
        }
      }
      val globalSize =
        if (primary.globalLibraryTable === secondary.globalLibraryTable) null
        else maxOf(primary.globalLibraryTable?.libraries?.size ?: 0, secondary.globalLibraryTable?.libraries?.size ?: 0)
      val kmpSize =
        if (primary.kmpLibraryTable === secondary.kmpLibraryTable) null
        else maxOf(primary.kmpLibraryTable?.libraries?.size ?: 0, secondary.kmpLibraryTable?.libraries?.size ?: 0)
      val created = TableComparison(globalSize, kmpSize)
      synchronized(comparisonCache) {
        return comparisonCache.computeIfAbsent(primary) { WeakHashMap() }.computeIfAbsent(secondary) { created }
      }
    }

    @JvmStatic
    fun fromLibraryTables(globalLibraryTable: IdeResolvedLibraryTableImpl?, kmpLibraryTable: KotlinMultiplatformIdeLibraryTable?) =
      IdeLibraryModelResolverImpl(globalLibraryTable, kmpLibraryTable)
  }
}

interface IdeUnresolvedLibraryTable {
  val libraries: List<IdeUnresolvedLibrary>
}

interface IdeResolvedLibraryTable {
  val libraries: List<List<IdeLibrary>>
}

sealed interface KotlinMultiplatformIdeLibraryTable : IdeResolvedLibraryTable

data class IdeUnresolvedLibraryTableImpl(override val libraries: List<IdeUnresolvedLibrary>) : IdeUnresolvedLibraryTable, Serializable

data class IdeResolvedLibraryTableImpl(override val libraries: List<List<IdeLibrary>>) :
  IdeResolvedLibraryTable, KotlinMultiplatformIdeLibraryTable, Serializable
