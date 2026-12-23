/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.databinding

import com.android.tools.idea.databinding.module.LayoutBindingModuleCache
import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.res.StudioResourceRepositoryManager
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.util.androidFacet
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.Module
import com.intellij.testFramework.ExtensionTestUtil
import kotlin.test.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LayoutBindingModuleCacheTest {
  @get:Rule val projectRule = AndroidProjectRule.withAndroidModel(AndroidProjectBuilder(namespace = { "com.example.test" }))

  @Test
  fun ensureSearchScopeDoesNotRecurseInfinitely() {
    // Regression test for b/408194178
    val recursiveBindingLayoutToken =
      object : BindingLayoutToken<AndroidProjectSystem> {
        override fun isTestModule(projectSystem: AndroidProjectSystem, module: Module) = false

        override fun additionalModulesForLightBindingScope(projectSystem: AndroidProjectSystem, module: Module): List<Module> =
          listOf(module)

        override fun isApplicable(projectSystem: AndroidProjectSystem) = true
      }

    ExtensionTestUtil.maskExtensions(BindingLayoutToken.EP_NAME, listOf(recursiveBindingLayoutToken), projectRule.testRootDisposable)

    val androidFacet = assertNotNull(projectRule.module.androidFacet)
    val moduleCache = LayoutBindingModuleCache.getInstance(androidFacet)

    // Simply invoking `lightBindingClassSearchScope` is enough to ensure it doesn't enter an
    // infinite recursion.
    assertThat(moduleCache.lightBindingClassSearchScope).isNotNull()
  }

  @Test
  fun getLightBindingClassesAfterResourceRepositoryReset() {
    // Regression test for b/599866181
    val androidFacet = assertNotNull(projectRule.module.androidFacet)
    val moduleCache = LayoutBindingModuleCache.getInstance(androidFacet)
    moduleCache.dataBindingMode = DataBindingMode.ANDROIDX
    val repositoryManager = StudioResourceRepositoryManager.getInstance(androidFacet)

    assertThat(runReadAction { moduleCache.getLightBindingClasses() }).isEmpty()
    val initialRepository = assertNotNull(repositoryManager.cachedModuleResources)

    repositoryManager.resetResources()
    assertThat(repositoryManager.cachedModuleResources).isNull()

    // Re-querying after resetResources() must invalidate the cached value, rebuild from the new
    // module resource repository, and pass CachedValueStabilityChecker without PluginException.
    assertThat(runReadAction { moduleCache.getLightBindingClasses() }).isEmpty()
    val repositoryAfterReset = assertNotNull(repositoryManager.cachedModuleResources)
    assertThat(repositoryAfterReset).isNotSameAs(initialRepository)

    // Also verify that after a reset and adding a new layout, the rebuilt cache picks up the
    // new light binding class without triggering CachedValueStabilityChecker.
    repositoryManager.resetResources()
    projectRule.fixture.addFileToProject(
      "src/main/res/layout/activity_main.xml",
      """
      <?xml version="1.0" encoding="utf-8"?>
      <layout xmlns:android="http://schemas.android.com/apk/res/android">
        <LinearLayout android:layout_width="match_parent" android:layout_height="match_parent"/>
      </layout>
      """
        .trimIndent(),
    )

    val classesAfterReset = runReadAction { moduleCache.getLightBindingClasses() }
    assertThat(classesAfterReset.map { it.qualifiedName }).containsExactly("com.example.test.databinding.ActivityMainBinding")
    val repositoryAfterSecondReset = assertNotNull(repositoryManager.cachedModuleResources)
    assertThat(repositoryAfterSecondReset).isNotSameAs(repositoryAfterReset)
  }

  @Test
  fun modificationTrackerInvalidatesWhenObservedRepositoryIsReplaced() {
    val androidFacet = assertNotNull(projectRule.module.androidFacet)
    val repositoryManager = StudioResourceRepositoryManager.getInstance(androidFacet)
    val observedRepository = repositoryManager.moduleResources
    val tracker = LayoutBindingModuleCache.ModuleResourceModificationTracker(androidFacet, observedRepository)

    assertThat(tracker.modificationCount).isEqualTo(observedRepository.modificationCount)

    // Simulate a concurrent resetResources() followed by another thread recreating moduleResources
    // before CachedValuesManager stamps or checks the tracker.
    repositoryManager.resetResources()
    val replacementRepository = repositoryManager.moduleResources
    assertThat(replacementRepository).isNotSameAs(observedRepository)

    val countAfterReplacement1 = tracker.modificationCount
    val countAfterReplacement2 = tracker.modificationCount
    assertThat(countAfterReplacement1).isNotEqualTo(replacementRepository.modificationCount)
    assertThat(countAfterReplacement2).isNotEqualTo(countAfterReplacement1)
  }
}
