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
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.IntegrationTestEnvironmentRule
import com.google.common.truth.Expect
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheImpl
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * End-to-end verification on AGP 9.0 (pre-modelVersion 26.0, where `KotlinMultiplatformAndroidDependencySelection` is unavailable) that
 * Studio reflects `localDependencySelection` via `LegacyAndroidGradlePluginProperties` and resolves the downstream Android library variant
 * accordingly.
 */
@OldAgpTest(agpVersions = ["9.0.0"], gradleVersions = ["9.1.0"])
class KmpDependencySelectionOldAgpTest {
  @get:Rule val projectRule: IntegrationTestEnvironmentRule = AndroidProjectRule.withIntegrationTestEnvironment()

  @get:Rule val expect: Expect = Expect.createAndEnableStackTrace()

  @Before
  fun setUp() {
    WorkspaceModelCacheImpl.forceEnableCaching(projectRule.testRootDisposable)
  }

  @Test
  fun testStandaloneNewKmpLibraryResolvesAndroidLibViaLegacyProperties() {
    BuildVariantsIntegrationTest.verifyStandaloneNewKmpLibraryResolvesAndroidLibFromLocalDependencySelection(
      projectRule,
      expect,
      AgpVersionSoftwareEnvironmentDescriptor.AGP_9_0,
    )
  }
}
