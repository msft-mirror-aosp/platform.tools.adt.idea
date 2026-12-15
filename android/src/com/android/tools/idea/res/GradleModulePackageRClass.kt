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

import com.android.tools.idea.projectsystem.ScopeType
import com.android.tools.idea.projectsystem.getModuleSystem
import com.android.tools.idea.res.ModuleRClass.SourceSet.MAIN
import com.android.tools.idea.res.ModuleRClass.SourceSet.TEST
import com.android.tools.idea.res.ResourceRepositoryRClass.Transitivity.NON_TRANSITIVE
import com.android.tools.idea.res.ResourceRepositoryRClass.Transitivity.TRANSITIVE
import com.android.tools.res.CacheableResourceRepository
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.ModulePointerManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.util.ModificationTracker
import com.intellij.psi.PsiManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.jetbrains.android.AndroidResolveScopeEnlarger.Companion.FILE_SOURCE_SET_KEY
import org.jetbrains.android.AndroidResolveScopeEnlarger.Companion.LIGHT_CLASS_KEY
import org.jetbrains.android.AndroidResolveScopeEnlarger.Companion.MODULE_POINTER_KEY
import org.jetbrains.android.AndroidResolveScopeEnlarger.Companion.TRANSITIVITY_KEY
import org.jetbrains.android.augment.AndroidLightField
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.annotations.VisibleForTesting

private val BACKING_CLASS_LOAD_ABORTED = Any()

class ModuleRClass
private constructor(
  val facet: AndroidFacet,
  psiManager: PsiManager,
  private val sourceSet: SourceSet,
  transitivity: Transitivity,
  private val resourcesSource: ModuleResourcesSource,
) :
  ResourceRepositoryRClass(
    psiManager,
    resourcesSource,
    AndroidLightClassModuleInfo.from(
      facet.module,
      when (sourceSet) {
        MAIN -> false
        TEST -> true
      },
    ),
  ) {

  constructor(
    facet: AndroidFacet,
    psiManager: PsiManager,
    sourceSet: SourceSet,
    transitivity: Transitivity,
    fieldModifier: AndroidLightField.FieldModifier,
  ) : this(facet, psiManager, sourceSet, transitivity, ModuleResourcesSource(facet, sourceSet, transitivity, fieldModifier))

  enum class SourceSet {
    MAIN,
    TEST,
  }

  init {
    val lightVirtualFile = containingFile.viewProvider.virtualFile
    lightVirtualFile.putUserData(MODULE_POINTER_KEY, ModulePointerManager.getInstance(project).create(facet.module))
    lightVirtualFile.putUserData(LIGHT_CLASS_KEY, ModuleRClass::class.java)
    lightVirtualFile.putUserData(TRANSITIVITY_KEY, transitivity)
    lightVirtualFile.putUserData(FILE_SOURCE_SET_KEY, sourceSet)
  }

  /** Returns whether this class uses [AndroidLightField.FieldModifier.FINAL] and therefore reads compiled backing IDs. */
  internal val usesBackingClass: Boolean
    get() = resourcesSource.usesBackingClass

  /**
   * Marks compiled R-class backing IDs as stale so inner R classes lazily reload them on next access. Must be called under the write lock
   * so no concurrent read action can cache pre-build fields under the incremented generation.
   */
  @VisibleForTesting fun invalidateBackingClass() = resourcesSource.invalidateBackingClass()

  override val scopeType: ScopeType
    get() =
      when (sourceSet) {
        MAIN -> ScopeType.MAIN
        TEST -> ScopeType.ANDROID_TEST
      }

  private class ModuleResourcesSource(
    val facet: AndroidFacet,
    val sourceSet: SourceSet,
    private val transitivity: Transitivity,
    val _fieldModifier: AndroidLightField.FieldModifier,
  ) : ResourcesSource {
    private sealed interface BackingClassState {
      val generation: Long
    }

    private class BackingClassSnapshot(override val generation: Long, val resources: RClassResources?) : BackingClassState

    private class InFlightBackingClassLoad(override val generation: Long) : BackingClassState {
      val future = CompletableFuture<Any?>()
    }

    private val backingClassGeneration = AtomicLong(0)
    private val backingClassModificationTracker = ModificationTracker { backingClassGeneration.get() }
    private val backingClassSnapshot = AtomicReference<BackingClassState?>(null)

    val usesBackingClass: Boolean
      get() = _fieldModifier == AndroidLightField.FieldModifier.FINAL

    fun invalidateBackingClass() {
      ApplicationManager.getApplication().assertWriteAccessAllowed()
      if (!usesBackingClass) return
      backingClassGeneration.incrementAndGet()
    }

    override fun getBackingClassModificationTracker(): ModificationTracker = backingClassModificationTracker

    override fun getBackingClassResources(): RClassResources? {
      if (!usesBackingClass) return null
      while (true) {
        if (facet.isDisposed || facet.module.isDisposed) return null
        val current = backingClassSnapshot.get()
        val targetGen = backingClassGeneration.get()
        if (current != null && current.generation == targetGen) {
          when (current) {
            is BackingClassSnapshot -> return current.resources
            is InFlightBackingClassLoad -> {
              val result = ProgressIndicatorUtils.awaitWithCheckCanceled(current.future)
              if (result !== BACKING_CLASS_LOAD_ABORTED && backingClassGeneration.get() == targetGen) {
                @Suppress("UNCHECKED_CAST")
                return result as RClassResources?
              }
              continue
            }
          }
        }
        ProgressManager.checkCanceled()
        val load = InFlightBackingClassLoad(targetGen)
        if (!backingClassSnapshot.compareAndSet(current, load)) continue
        var published = false
        var result: Any? = BACKING_CLASS_LOAD_ABORTED
        try {
          // If the R fields are final, we try to find the actual physical R class to use real values.
          // This ensures that if the values used by the Light R class are inlined by the Live Edit
          // compiler, they remain valid and map to the values from the last compilation.
          // Load outside any monitor so concurrent read actions (including EDT paths) remain
          // cancellable during disk I/O, while deduplicating concurrent readers via a
          // generation-checked single-flight holder.
          val backingClass = getRClassResources(packageName) { facet.getModuleSystem().moduleClassFileFinder.findClassFile(it)?.content }
          if (facet.isDisposed || facet.module.isDisposed) return null
          if (backingClassGeneration.get() != targetGen) continue
          if (backingClassSnapshot.compareAndSet(load, BackingClassSnapshot(targetGen, backingClass))) {
            published = true
            result = backingClass
            return backingClass
          }
        } finally {
          if (!published) {
            backingClassSnapshot.compareAndSet(load, null)
          }
          load.future.complete(result)
        }
      }
    }

    override fun getFieldModifier() = _fieldModifier

    override fun getPackageName() =
      when (sourceSet) {
        MAIN -> facet.getModuleSystem().getPackageName()
        TEST -> facet.getModuleSystem().getTestPackageName()
      }

    override fun getResourceRepositoryManager(): StudioResourceRepositoryManager {
      return StudioResourceRepositoryManager.getInstance(facet)
    }

    override fun getResourceRepository(): CacheableResourceRepository {
      val repoManager = StudioResourceRepositoryManager.getInstance(facet)
      return when (sourceSet) {
        MAIN ->
          when (transitivity) {
            TRANSITIVE -> repoManager.appResources
            NON_TRANSITIVE -> repoManager.moduleResources
          }
        TEST ->
          when (transitivity) {
            TRANSITIVE -> repoManager.testAppResources
            NON_TRANSITIVE -> repoManager.testModuleResources
          }
      }
    }

    override fun getTransitivity(): Transitivity {
      return transitivity
    }
  }
}
