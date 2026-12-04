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
package com.android.tools.idea.profilers

import com.android.ide.common.repository.GoogleMavenArtifactId.LEAKCANARY
import com.android.ide.common.repository.StubGoogleMavenRepository
import com.android.tools.idea.gradle.repositories.RepositoryUrlManager
import com.android.tools.idea.projectsystem.RegisteredDependencyId
import com.android.tools.idea.projectsystem.getProjectSystem
import com.android.tools.idea.projectsystem.gradle.GradleProjectSystem
import com.android.tools.idea.projectsystem.gradle.GradleRegisteredDependencyId
import com.android.tools.idea.testing.AndroidModuleModelBuilder
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.EdtAndroidProjectRule
import com.android.tools.idea.testing.JavaModuleModelBuilder
import com.android.tools.idea.testing.gradleModule
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.Module
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.replaceService
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
@RunsInEdt
class ProfilerDependencyGradleTokenTest {

  @get:Rule val projectRule: EdtAndroidProjectRule = AndroidProjectRule.withAndroidModels().onEdt()

  private val token = ProfilerDependencyGradleToken()

  @Test
  fun findNewestStableDependencyIdSkipsPreviews() {
    setUpProject(leakCanaryVersions = "1.0.0,1.1.0,1.2.0-alpha01")

    // The same id the old lookup made, so the build file gets the same line.
    val expected = GradleRegisteredDependencyId(LEAKCANARY.getDependency("1.1.0"))
    assertThat(findOnBackgroundThread { projectSystem, module -> token.findNewestStableDependencyId(projectSystem, module, LEAKCANARY) })
      .isEqualTo(expected)
    // Studio finds this token for a Gradle project.
    assertThat(findOnBackgroundThread { _, module -> ProfilerDependencyToken.findNewestStableDependencyId(module, LEAKCANARY) })
      .isEqualTo(expected)
  }

  @Test
  fun findNewestStableDependencyIdReturnsNullWithoutStableVersion() {
    setUpProject(leakCanaryVersions = "1.2.0-alpha01")

    assertThat(findOnBackgroundThread { projectSystem, module -> token.findNewestStableDependencyId(projectSystem, module, LEAKCANARY) })
      .isNull()
  }

  /**
   * Sets up a Gradle app project, and a fake Google Maven (no network) that has [leakCanaryVersions]. The UI thread copy is empty, so the
   * lookup only works on a background thread, like in Studio.
   */
  private fun setUpProject(leakCanaryVersions: String) {
    projectRule.setupProjectFrom(
      JavaModuleModelBuilder.rootModuleBuilder,
      AndroidModuleModelBuilder(gradlePath = ":app", selectedBuildVariant = "debug", projectBuilder = AndroidProjectBuilder()),
    )
    val googleMaven =
      StubGoogleMavenRepository(
        mapOf(
          "master-index.xml" to
            """
            <?xml version='1.0' encoding='UTF-8'?>
            <metadata>
              <com.android.tools.studio.leakcanary/>
            </metadata>
            """
              .trimIndent(),
          "com/android/tools/studio/leakcanary/group-index.xml" to
            """
            <?xml version='1.0' encoding='UTF-8'?>
            <com.android.tools.studio.leakcanary>
              <leakcanary versions="$leakCanaryVersions"/>
            </com.android.tools.studio.leakcanary>
            """
              .trimIndent(),
        )
      )
    ApplicationManager.getApplication()
      .replaceService(
        RepositoryUrlManager::class.java,
        RepositoryUrlManager(googleMaven, StubGoogleMavenRepository(), false),
        projectRule.testRootDisposable,
      )
  }

  /** Calls [find] on a background thread, like Studio does, with the project system and the app module. */
  private fun findOnBackgroundThread(find: (GradleProjectSystem, Module) -> RegisteredDependencyId?): RegisteredDependencyId? {
    val projectSystem = projectRule.project.getProjectSystem() as GradleProjectSystem
    val module = projectRule.project.gradleModule(":app")!!
    return ApplicationManager.getApplication().executeOnPooledThread<RegisteredDependencyId?> { find(projectSystem, module) }.get()
  }
}
