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
package com.android.tools.idea.gradle.project.sync

import com.android.testutils.junit4.OldAgpTest
import com.android.tools.idea.gradle.variant.runsIndexingWithGradleVariant.BuildVariantsIntegrationTest
import com.android.tools.idea.testing.AgpVersionSoftwareEnvironmentDescriptor
import com.android.tools.idea.testing.AgpVersionSoftwareEnvironmentDescriptor.AGP_72
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.IntegrationTestEnvironmentRule
import com.android.tools.idea.testing.applicableAgpVersions
import com.google.common.truth.Expect
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheImpl
import org.jetbrains.annotations.Contract
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * End-to-end verification across all V2-compatible older Gradle/AGP versions (`>= AGP 7.2` / Gradle 7.3.3 through 9.3.1) that
 * `IncludedBuildSubstitutionsModelBuilder` extracts explicit `dependencySubstitution` rules from Gradle's `IncludedBuildState` and
 * propagates variant switches across aliased composite coordinates.
 */
@OldAgpTest
@RunWith(Parameterized::class)
class IncludedBuildSubstitutionsOldAgpTest(private val agpVersion: AgpVersionSoftwareEnvironmentDescriptor) {
  @get:Rule val projectRule: IntegrationTestEnvironmentRule = AndroidProjectRule.withIntegrationTestEnvironment()

  @get:Rule val expect: Expect = Expect.createAndEnableStackTrace()

  companion object {
    @Suppress("unused")
    @Contract(pure = true)
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun testParameters(): Collection<*> {
      return applicableAgpVersions().filter { it >= AGP_72 }.map { arrayOf(it) }
    }
  }

  @Before
  fun setUp() {
    WorkspaceModelCacheImpl.forceEnableCaching(projectRule.testRootDisposable)
  }

  @Test
  fun testSwitchVariantsInCompositeBuildWithDependencySubstitution() {
    // Exercise the deprecated Gradle < 8.0 `with` alias on Gradle 7.3.3 (AGP 7.2) and `using` on all newer Gradle versions.
    BuildVariantsIntegrationTest.verifySwitchVariantsInCompositeBuildWithDependencySubstitution(
      projectRule,
      expect,
      agpVersion,
      useLegacyWithSyntax = agpVersion == AGP_72,
    )
  }
}
