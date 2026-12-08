/*
 * Copyright (C) 2021 The Android Open Source Project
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

import com.android.builder.model.v2.dsl.BuildType
import com.android.builder.model.v2.dsl.ProductFlavor
import com.android.builder.model.v2.ide.BasicArtifact
import com.android.builder.model.v2.ide.BasicVariant
import com.android.builder.model.v2.ide.ProjectInfo
import com.android.builder.model.v2.ide.ProjectType
import com.android.builder.model.v2.ide.SourceProvider
import com.android.builder.model.v2.ide.SourceSetContainer
import com.android.builder.model.v2.ide.SyncIssue
import com.android.builder.model.v2.ide.TestedTargetVariant
import com.android.builder.model.v2.ide.Variant
import com.android.builder.model.v2.models.AndroidDsl
import com.android.builder.model.v2.models.AndroidProject
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.ProjectGraph
import com.android.builder.model.v2.models.ProjectSyncIssues
import com.android.builder.model.v2.models.Versions
import com.android.builder.model.v2.models.kmp.KotlinMultiplatformAndroidDependencySelection
import com.android.ide.common.repository.AgpVersion
import com.android.ide.gradle.model.GradlePluginModel
import com.android.ide.gradle.model.builder.ExplicitDependencySubstitutionImpl
import com.android.ide.gradle.model.builder.IncludedBuildSubstitutions
import com.android.ide.gradle.model.builder.IncludedBuildSubstitutionsImpl
import com.android.ide.gradle.model.builder.ProjectMavenCoordinates
import com.android.ide.gradle.model.builder.ProjectMavenCoordinatesImpl
import com.android.ide.gradle.model.dependencies.Coordinates
import com.android.ide.gradle.model.dependencies.CoordinatesImpl
import com.android.ide.gradle.model.dependencies.DeclaredDependencies
import com.android.ide.gradle.model.impl.LegacyAndroidGradlePluginPropertiesImpl
import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.model.IdeSyncIssue
import com.android.tools.idea.gradle.model.impl.BuildFolderPaths
import com.android.tools.idea.gradle.model.impl.IdeAndroidArtifactCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeAndroidProjectImpl
import com.android.tools.idea.gradle.model.impl.IdeBuildImpl
import com.android.tools.idea.gradle.model.impl.IdeCompositeBuildMapImpl
import com.android.tools.idea.gradle.model.impl.IdeDependenciesCoreDirect
import com.android.tools.idea.gradle.model.impl.IdeMultiVariantDataImpl
import com.android.tools.idea.gradle.model.impl.IdeVariantCoreImpl
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.assertFailsWith
import org.gradle.api.Action
import org.gradle.tooling.BuildAction
import org.gradle.tooling.BuildController
import org.gradle.tooling.model.BuildIdentifier
import org.gradle.tooling.model.Model
import org.gradle.tooling.model.ProjectIdentifier
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.jetbrains.plugins.gradle.model.GradleTaskModel
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider.GradleModelConsumer
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.`when` as whenever
import org.mockito.MockitoAnnotations

class PhasedSyncVariantNameResolutionTest {

  @Mock private lateinit var syncOptions: SingleVariantSyncActionOptions
  @Mock private lateinit var switchVariantRequest: SwitchVariantRequest
  @Mock private lateinit var modelConsumer: GradleModelConsumer

  @Before
  fun setup() {
    MockitoAnnotations.initMocks(this)
    whenever(syncOptions.switchVariantRequest).thenReturn(switchVariantRequest)
  }

  @Test
  fun `projects data sorted according to topological layering`() {
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib2", ":lib4"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = emptyList(),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = emptyList(),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib1"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = emptyList(),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib3",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib1"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = emptyList(),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib4",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = emptyList(),
          productFlavors = emptyList(),
        ),
      )

    // Setup: lib3 is the switch target.
    setSwitchVariantRequest(":lib3", "")

    val nodes = projects.map { project ->
      val params = createMocksForProject(project)
      val mappingNode =
        AndroidProjectDataMappingNode(
          modelVersions = params.modelVersions,
          basicAndroidProject = params.basicAndroidProject,
          androidProject = params.androidProject,
          androidDsl = params.androidDsl,
          declaredDependencies = params.declaredDependencies,
          selectedVariantName = project.defaultVariant,
          legacyAndroidGradlePluginProperties = params.legacyAndroidGradlePluginPropertiesImpl,
          moduleId = params.basicGradleProject.moduleId(),
        )
      params.basicGradleProject to mappingNode
    }

    val sortedBatches = sortProjectsByPriority(nodes, syncOptions)

    // Expected Layers:
    // Batch 0: :lib3 (Switch target)
    // Batch 1: :app (App module)
    // Batch 2: :lib2, :lib4 (Direct dependencies of :app)
    // Batch 3: :lib1 (Transitive dependency of :lib2 and :lib3)

    assertThat(sortedBatches[0]!!.map { it.first.path }).containsExactly(":lib3")
    assertThat(sortedBatches[1]!!.map { it.first.path }).containsExactly(":app")
    assertThat(sortedBatches[2]!!.map { it.first.path }).containsExactly(":lib2", ":lib4")
    assertThat(sortedBatches[3]!!.map { it.first.path }).containsExactly(":lib1")
  }

  @Test
  fun `projects variant selected and propagated based on priority`() {
    // Setup:
    // :app (Priority 1) -> :lib2, :lib4
    // :lib2 (Priority 2) -> :lib1
    // :lib3 (Priority 2) -> :lib1
    // :lib4 (Priority 2)
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib2", ":lib4"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release", "special"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("special"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib1"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib3",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib1"),
          defaultVariant = "release",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib4",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release", "special"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("special"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
        ),
      )

    setSwitchVariantRequest(":lib3", "release")
    val selectedLib3Variants = sortProjectsAndGetSelectedVariants(projects)
    assertThat(selectedLib3Variants[":lib3"]).isEqualTo("release")
    assertThat(selectedLib3Variants[":app"]).isEqualTo("debug")
    assertThat(selectedLib3Variants[":lib2"]).isEqualTo("debug")
    assertThat(selectedLib3Variants[":lib4"]).isEqualTo("debug")
    assertThat(selectedLib3Variants[":lib1"]).isEqualTo("release")

    setSwitchVariantRequest(":app", "release")
    val selectedVariants = sortProjectsAndGetSelectedVariants(projects)
    assertThat(selectedVariants[":app"]).isEqualTo("release")
    assertThat(selectedVariants[":lib1"]).isEqualTo("release")
    assertThat(selectedVariants[":lib2"]).isEqualTo("release")
    assertThat(selectedVariants[":lib3"]).isEqualTo("release")
    assertThat(selectedVariants[":lib4"]).isEqualTo("release")
  }

  @Test
  fun `variant selection uses buildType matchingFallbacks`() {
    // Setup:
    // :app (Priority 1) -> :lib
    // :app has a qa buildType that defines release as a fallback
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          defaultVariant = "debug",
          variants = listOf("debug", "qa"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("qa", listOf("release"))),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
        ),
      )

    // Request 'qa' for app, which should propagate to lib and use matchingFallbacks
    setSwitchVariantRequest(":app", "qa")

    val selectedVariants = sortProjectsAndGetSelectedVariants(projects)

    assertThat(selectedVariants[":app"]).isEqualTo("qa")
    assertThat(selectedVariants[":lib"]).isEqualTo("release")

    setSwitchVariantRequest(":app", "debug") // Requesting 'debug' for app
    val changedVariants = sortProjectsAndGetSelectedVariants(projects)

    assertThat(changedVariants[":app"]).isEqualTo("debug")
    assertThat(changedVariants[":lib"]).isEqualTo("debug")
  }

  @Test
  fun `variant selection uses productFlavor matchingFallbacks`() {
    // Setup:
    // :app -> :lib1, :lib2
    // :lib2 -> :lib1
    // :app has a 'free' productFlavor that defines 'prod' as a fallback, and 'member' productFlavor with 'demo' as a fallback
    val appFlavors =
      listOf(
        TestProductFlavor("paid", "pricing", emptyList()),
        TestProductFlavor("free", "pricing", listOf("prod")),
        TestProductFlavor("member", "pricing", listOf("demo")),
      )
    val lib1Flavors =
      listOf(
        TestProductFlavor("demo", "pricing", listOf("paid", "abc")),
        TestProductFlavor("prod", "pricing"),
        TestProductFlavor("paid", "pricing"),
      ) // lib1 now has a direct match for 'paid'
    val lib2Flavors = listOf(TestProductFlavor("demo", "pricing", listOf("paid", "random")), TestProductFlavor("prod", "pricing"))

    val appBuildTypes =
      listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release"), TestAndroidBuildType("qa", listOf("debug", "release")))
    val lib1BuildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release"))
    val lib2BuildTypes =
      listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release"), TestAndroidBuildType("qa", listOf("release")))

    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib1", ":lib2"),
          defaultVariant = "paidDebug",
          variants =
            listOf("paidDebug", "paidRelease", "paidQa", "freeDebug", "freeRelease", "freeQa", "memberDebug", "memberRelease", "memberQa"),
          buildTypes = appBuildTypes,
          productFlavors = appFlavors,
        ),
        ProjectSetup(
          moduleId = ":lib1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "demoRelease",
          variants = listOf("demoDebug", "demoRelease", "prodDebug", "prodRelease", "paidDebug"), // lib1 has paidDebug variant
          buildTypes = lib1BuildTypes,
          productFlavors = lib1Flavors,
        ),
        ProjectSetup(
          moduleId = ":lib2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib1"),
          defaultVariant = "demoRelease",
          variants = listOf("demoDebug", "demoRelease", "demoQa", "prodDebug", "prodRelease", "prodQa"),
          buildTypes = lib2BuildTypes,
          productFlavors = lib2Flavors,
        ),
        ProjectSetup(
          moduleId = ":app2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release", "qa"),
          buildTypes =
            listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release"), TestAndroidBuildType("qa", listOf("release"))),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib3",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib4"),
          defaultVariant = "debug",
          variants = listOf("debug", "release", "qa"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release"), TestAndroidBuildType("qa", listOf("debug"))),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib4",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
        ),
      )
    setSwitchVariantRequest(":app", "paidRelease") // App is the switched module using default variant here.

    // Check that we indeed failed to resolve lib2 because there was no matchingFallback specified for paid by APP.
    val exception = assertFailsWith(Exception::class) { sortProjectsAndGetSelectedVariants(projects) }
    assertThat(exception)
      .hasMessageThat()
      .contains(
        "Variant Conflict: Unresolved variant \"paidRelease\".\n" + "Cause: Could not resolve ProductFlavors ambiguity for project: :lib2."
      )

    // Now, select a variant that will propagate back to the dependencies correctly.
    setSwitchVariantRequest(":app", "freeDebug")
    val switchedVariantsMatching = sortProjectsAndGetSelectedVariants(projects)

    assertThat(switchedVariantsMatching[":app"]).isEqualTo("freeDebug")
    // This is the matching variant that resolves using matchingFallbacks resolution.
    assertThat(switchedVariantsMatching[":lib1"]).isEqualTo("prodDebug")
    assertThat(switchedVariantsMatching[":lib2"]).isEqualTo("prodDebug")

    // Now, switch variant for lib2. Expectation is that the variant propagation goes to lib1, while app variant is not changed.
    setSwitchVariantRequest(":lib2", "prodRelease")

    val lib2SelectedVariants = sortProjectsAndGetSelectedVariants(projects)
    assertThat(lib2SelectedVariants[":app"]).isEqualTo("paidDebug")
    // App has debug and release as fallbacks for qa, but lib2 has release only, so we pick release and get no variant conflict at all
    assertThat(lib2SelectedVariants[":lib1"]).isEqualTo("prodRelease")
    // (unlike what happens in non-phased Sync)
    assertThat(lib2SelectedVariants[":lib2"]).isEqualTo("prodRelease")

    // Now: we  test that we are doing the buildType fallbacks correctly, i.e. prioritizing the fallbacks based on the initial request.
    // If App requests the variant switching, then we prioritize its fallback requests and resolve according to variant switching source,
    // not according to how common they are or other projects dependencies.
    setSwitchVariantRequest(":app", "freeQa")

    val sortedFallbacksSelectedVariants = sortProjectsAndGetSelectedVariants(projects)
    assertThat(sortedFallbacksSelectedVariants[":app"]).isEqualTo("freeQa")
    assertThat(sortedFallbacksSelectedVariants[":lib1"]).isEqualTo("prodDebug")
    assertThat(sortedFallbacksSelectedVariants[":lib2"]).isEqualTo("prodQa")

    // Again, test the same as above, but this time we switch lib2 variant, which should propagate to lib1, but not to app.
    setSwitchVariantRequest(":lib2", "demoQa")

    val lib2FallbacksSelectedVariants = sortProjectsAndGetSelectedVariants(projects)
    // This is the default variant because in this unit test we do not preserve the state of the projects between each of the switching
    // requests because we reconstruct the variants each time.
    assertThat(lib2FallbacksSelectedVariants[":app"]).isEqualTo("paidDebug")
    assertThat(lib2FallbacksSelectedVariants[":lib1"]).isEqualTo("demoRelease")
    assertThat(lib2FallbacksSelectedVariants[":lib2"]).isEqualTo("demoQa")

    // Now, Switch Variant for Lib3 and expect that the matchingFallbacks strategy used would be from Lib3 and not from App2 (that gets
    // resolved first).
    setSwitchVariantRequest(":lib3", "qa")

    val lib3FallbacksSelectedVariants = sortProjectsAndGetSelectedVariants(projects.filter { it.moduleId != ":lib2" })
    assertThat(lib3FallbacksSelectedVariants[":lib3"]).isEqualTo("qa")
    assertThat(lib3FallbacksSelectedVariants[":lib4"]).isEqualTo("debug")
  }

  @Test
  fun `verify that we do not pass intermediate projects missingDimensionStrategy attributes through the dependency graph`() {
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib2", ":lib1"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib5"),
          defaultVariant = "release",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
          missingDimensionStrategy = mapOf("dim5" to listOf("flav51")),
        ),
        ProjectSetup(
          moduleId = ":lib5",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "flav52Debug",
          variants = listOf("flav51Debug", "flav51Release", "flav52Debug", "flav52Release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = listOf(TestProductFlavor("flav51", "dim5"), TestProductFlavor("flav52", "dim5")),
        ),
      )

    setSwitchVariantRequest(":app", "release")
    val newException = assertFailsWith(Exception::class) { sortProjectsAndGetSelectedVariants(projects) }
    assertThat(newException)
      .hasMessageThat()
      .contains(
        "Variant Conflict: Unresolved variant \"release\".\n" + "Cause: Could not resolve ProductFlavors ambiguity for project: :lib5."
      )
  }

  @Test
  fun `verify that we do not pass intermediate projects flavors attributes through the dependency graph`() {
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib2", ":lib1"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib3"),
          defaultVariant = "flav11Release",
          variants = listOf("flav11Debug", "flav11Release"), // lib1 has paidDebug variant
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = listOf(TestProductFlavor("flav11", "dim1")),
        ),
        ProjectSetup(
          moduleId = ":lib3",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "flav11Release",
          variants = listOf("flav11Debug", "flav11Release", "flav12Debug", "flav12Release"), // lib1 has paidDebug variant
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = listOf(TestProductFlavor("flav11", "dim1"), TestProductFlavor("flav12", "dim1")),
        ),
      )

    setSwitchVariantRequest(":app", "release")
    val newException = assertFailsWith(Exception::class) { sortProjectsAndGetSelectedVariants(projects) }
    assertThat(newException)
      .hasMessageThat()
      .contains(
        "Variant Conflict: Unresolved variant \"flav11Release\".\n" +
          "Cause: Could not resolve ProductFlavors ambiguity for project: :lib3."
      )
  }

  @Test
  fun `verify that we do handle the corner cases correctly`() {
    // Setup:
    // :app -> :lib
    // :lib -> :lib2, :lib3
    // App has productFlavors, but library doesn't. The expected behavior is to resolve correctly and not fail.
    val appFlavors =
      listOf(TestProductFlavor("paid", "pricing", listOf("member")), TestProductFlavor("free", "pricing", listOf("demo", "member")))

    val libBuildTypes =
      listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release"), TestAndroidBuildType("blob", listOf("release")))
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          defaultVariant = "paidDebug",
          variants = listOf("paidDebug", "freeDebug", "paidRelease", "freeRelease", "paidQa", "freeQa"),
          buildTypes =
            listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release"), TestAndroidBuildType("qa", listOf("blob", "release"))),
          productFlavors = appFlavors,
        ),
        ProjectSetup(
          moduleId = ":lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib2", ":lib3"),
          defaultVariant = "debug",
          variants = listOf("debug", "release", "blob"),
          buildTypes = libBuildTypes,
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib3",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "memberDebug",
          variants = listOf("memberDebug", "memberRelease", "memberBlob"),
          buildTypes = libBuildTypes,
          productFlavors = listOf(TestProductFlavor("member", "pricing")),
        ),
        ProjectSetup(
          moduleId = ":lib2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "demoDebug",
          variants = listOf("demoDebug", "memberDebug", "demoRelease", "memberRelease"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = listOf(TestProductFlavor("demo", "pricing"), TestProductFlavor("member", "pricing")),
        ),
      )

    verifyThatSwitchingAppVariantMatchesEachProjectAccordingToItsAttributes(projects)
    verifyThatLib2ResolutionFailsWhenSwitchingProjectDoesNotSpecifyStrategiesToUse(projects)
  }

  @Test
  fun `variants resolution uses attributes matching to validate variant matching`() {
    // New case: Name matches but attributes don't match.
    // App: variant 'specialDebug', no flavors.
    // Lib: variant 'specialDebug', flavor 'extra' in dimension 'other'.
    val lib4Flavors = listOf(TestProductFlavor("extra", "other"))
    // Note: lib:specialDebug variant will have NO flavors in our mock because lib only has 'extra' flavor,
    // but its variant setup 'extraDebug' has 'extra'.
    // Wait, let's make it more explicit.
    val projects3 =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          defaultVariant = "specialDebug",
          variants = listOf("specialDebug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("specialDebug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = lib4Flavors,
        ),
      )
    setSwitchVariantRequest(":app", "specialDebug")

    // It should fail in resolveVariantAttributes because name match failed attribute check (Lib has dimension 'other', App doesn't),
    // and resolution failed because no strategy was provided for 'other'.
    val newException = assertFailsWith(Exception::class) { sortProjectsAndGetSelectedVariants(projects3) }
    assertThat(newException).hasMessageThat().contains("Variant Conflict: Unable to find a variant to Sync for project: :lib.")
  }

  @Test
  fun `missingDimensionStrategy is project specific and does not leak`() {
    // Setup:
    // :app1 -> :lib1 (Strategy: color -> red)
    // :app2 -> :lib2 (Strategy: color -> green)
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib1"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug", listOf("faq"))),
          productFlavors = emptyList(),
          missingDimensionStrategy = mapOf("color" to listOf("red")),
        ),
        ProjectSetup(
          moduleId = ":app2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib2"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug", listOf("qa"))),
          productFlavors = emptyList(),
          missingDimensionStrategy = mapOf("color" to listOf("green")),
        ),
        ProjectSetup(
          moduleId = ":lib1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "blueQa",
          variants = listOf("blueFaq", "redFaq", "blueQa", "redQa"),
          buildTypes = listOf(TestAndroidBuildType("faq"), TestAndroidBuildType("qa")),
          productFlavors = listOf(TestProductFlavor("blue", "color"), TestProductFlavor("red", "color")),
        ),
        ProjectSetup(
          moduleId = ":lib2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "blueFaq",
          variants = listOf("blueQa", "greenQa", "blueFaq", "greenFaq"),
          buildTypes = listOf(TestAndroidBuildType("faq"), TestAndroidBuildType("qa")),
          productFlavors = listOf(TestProductFlavor("blue", "color"), TestProductFlavor("green", "color")),
        ),
      )

    setSwitchVariantRequest(":app1", "debug")

    val selectedVariants = sortProjectsAndGetSelectedVariants(projects)

    assertThat(selectedVariants[":lib1"]).isEqualTo("redFaq")
    assertThat(selectedVariants[":lib2"]).isEqualTo("greenQa")
  }

  @Test
  fun `missingDimensionStrategy prioritises fallbacks when multiple consumers exist`() {
    // Setup:
    // :app1 -> :lib (Strategy: color -> red)
    // :app2 -> :lib (Strategy: color -> blue)
    val libFlavors = listOf(TestProductFlavor("blue", "color"), TestProductFlavor("red", "color"), TestProductFlavor("green", "color"))

    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = emptyList(),
          missingDimensionStrategy = mapOf("color" to listOf("red")),
        ),
        ProjectSetup(
          moduleId = ":app2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = emptyList(),
          missingDimensionStrategy = mapOf("color" to listOf("blue")),
        ),
        ProjectSetup(
          moduleId = ":lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "greenDebug",
          variants = listOf("blueDebug", "redDebug", "greenDebug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = libFlavors,
        ),
      )

    setSwitchVariantRequest(":app1", "debug")
    val selectedVariants = sortProjectsAndGetSelectedVariants(projects)

    // In our implementation, the first consumer defines the variant and the strategies.
    // App1 processed -> :lib gets color -> [red]
    // :lib processed -> picks redDebug because red is App1 fallback.
    assertThat(selectedVariants[":lib"]).isEqualTo("redDebug")

    // Now, switch App2 variant.
    setSwitchVariantRequest(":app2", "debug")
    val selectedApp2Variants = sortProjectsAndGetSelectedVariants(projects)

    // App2 processed -> :lib gets color -> [blue]
    // :lib processed -> picks redDebug because red is App1 fallback.
    assertThat(selectedApp2Variants[":lib"]).isEqualTo("blueDebug")
  }

  @Test
  fun `comprehensive missingDimensionStrategy propagation and switching`() {
    // Setup:
    // :app1 -> :lib -> :lib-internal
    // :app2 -> :lib -> :lib-internal
    // Complex flavor-level strategies

    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = emptyList(),
          missingDimensionStrategy = mapOf("api" to listOf("api24")), // Only defaultConfig
        ),
        ProjectSetup(
          moduleId = ":app2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          defaultVariant = "paidDebug",
          variants = listOf("paidDebug", "freeDebug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors =
            listOf(
              TestProductFlavor("paid", "tier", missingDimensionStrategy = mapOf("api" to listOf("api28"))),
              TestProductFlavor("free", "tier", missingDimensionStrategy = mapOf("api" to listOf("api21"))),
            ),
          missingDimensionStrategy = mapOf("api" to listOf("api21")), // defaultConfig
        ),
        ProjectSetup(
          moduleId = ":lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib-internal"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = emptyList(),
          missingDimensionStrategy = mapOf("api" to emptyList()),
        ),
        ProjectSetup(
          moduleId = ":lib-internal",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "api21Debug",
          variants = listOf("api21Debug", "api24Debug", "api28Debug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = listOf(TestProductFlavor("api21", "api"), TestProductFlavor("api24", "api"), TestProductFlavor("api28", "api")),
        ),
      )

    // Scenario 1: User switches to :app1 debug.
    setSwitchVariantRequest(":app1", "debug")
    val res1 = sortProjectsAndGetSelectedVariants(projects)
    assertThat(res1[":lib-internal"]).isEqualTo("api24Debug")

    // Scenario 2: User switches to :app2 paidDebug.
    setSwitchVariantRequest(":app2", "paidDebug")
    val res2 = sortProjectsAndGetSelectedVariants(projects)
    // :app2 productFlavor strategy (28) should override its defaultConfig strategy (21)
    assertThat(res2[":lib-internal"]).isEqualTo("api28Debug")

    // Scenario 3: User switches to :app2 freeDebug
    setSwitchVariantRequest(":app2", "freeDebug")
    val res3 = sortProjectsAndGetSelectedVariants(projects)
    // :app2 freeDebug strategy (21)
    assertThat(res3[":lib-internal"]).isEqualTo("api21Debug")
  }

  @Test
  fun `priority aware resolution in shared dependency with complex attributes`() {
    // Setup:
    // App1 (Switched) -> Lib1 -> SharedLib (transitive path, priority 0)
    // App2 (Normal) -> SharedLib (direct path, priority 1)

    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib1"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug", listOf("minified"))),
          missingDimensionStrategy = mapOf("api" to listOf("v28")), // Wants v28
        ),
        ProjectSetup(
          moduleId = ":app2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":shared-lib"),
          defaultVariant = "qa",
          variants = listOf("qa", "faq"),
          buildTypes = listOf(TestAndroidBuildType("qa", listOf("minified")), TestAndroidBuildType("faq")),
          missingDimensionStrategy = mapOf("api" to listOf("v21")), // Wants v21
        ),
        ProjectSetup(
          moduleId = ":lib1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":shared-lib"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug", listOf("minified"))),
          missingDimensionStrategy = emptyMap(),
        ),
        ProjectSetup(
          moduleId = ":shared-lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "v21Minified",
          variants = listOf("v21Minified", "v28Minified"),
          buildTypes = listOf(TestAndroidBuildType("minified")),
          productFlavors = listOf(TestProductFlavor("v21", "api"), TestProductFlavor("v28", "api")),
        ),
      )

    // Scenario 1: User switches App1 to 'debug'.
    // Result: SharedLib MUST pick v28Minified because App1's strategy (28) and fallback (minified)
    // are higher priority (0) than App2's (1).
    setSwitchVariantRequest(":app1", "debug")

    val res1 = sortProjectsAndGetSelectedVariants(projects)
    assertThat(res1[":shared-lib"]).isEqualTo("v28Minified")

    // Scenario 2: User switches App2 to 'qa'.
    // Result: SharedLib should pick v21Minified because App2 is now the switch source (Priority 0).
    setSwitchVariantRequest(":app2", "qa")

    val res2 = sortProjectsAndGetSelectedVariants(projects)
    assertThat(res2[":shared-lib"]).isEqualTo("v21Minified")

    // Now, switch variant for App2, which will fail to resolve shared-lib because there is no buildType specified for it as a
    // matchingFallbacks.
    setSwitchVariantRequest(":app2", "faq")

    val exception = assertFailsWith(Exception::class) { sortProjectsAndGetSelectedVariants(projects) }
    assertThat(exception)
      .hasMessageThat()
      .contains(
        "Variant Conflict: Unresolved variant \"faq\".\n" + "Cause: Could not resolve BuildTypes ambiguity for project: :shared-lib."
      )
  }

  @Test
  fun `resolution engine handles graph cycles gracefully`() {
    // Setup: libA -> libB -> libA (Circular dependency)
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":libA"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":libA",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":libB"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":libB",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":libA"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = emptyList(),
        ),
      )

    val nodes = projects.map { project ->
      val params = createMocksForProject(project)
      val mappingNode =
        AndroidProjectDataMappingNode(
          modelVersions = params.modelVersions,
          basicAndroidProject = params.basicAndroidProject,
          androidProject = params.androidProject,
          androidDsl = params.androidDsl,
          declaredDependencies = params.declaredDependencies,
          selectedVariantName = project.defaultVariant,
          legacyAndroidGradlePluginProperties = params.legacyAndroidGradlePluginPropertiesImpl,
          moduleId = params.basicGradleProject.moduleId(),
        )
      params.basicGradleProject to mappingNode
    }

    // This should not throw or loop infinitely
    val sortedBatches = sortProjectsByPriority(nodes, syncOptions)

    // Both libA and libB should end up in the fallback Batch 1000
    assertThat(sortedBatches[1000]!!.map { it.first.path }).containsAllOf(":libA", ":libB")
  }

  @Test
  fun `missingDimensionStrategy dominance and cross-propagation`() {
    // app -> lib1 -> lib2
    //        lib1 -> lib3
    // app: D1 -> [red]
    // lib1: D1 -> [invalid], D2 -> [blue]
    // lib2: has D1. Must resolve to red.
    // lib3: has D2. Must resolve to blue.

    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib1"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          missingDimensionStrategy = mapOf("D1" to listOf("red"), "D2" to listOf("yellow")),
        ),
        ProjectSetup(
          moduleId = ":lib1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":lib2", ":lib3"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          // lib1 has a local strategy for D1 that is "invalid", and a valid one for D2.
          missingDimensionStrategy = mapOf("D1" to listOf("green"), "D2" to listOf("blue")),
        ),
        ProjectSetup(
          moduleId = ":lib2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "greenDebug",
          variants = listOf("redDebug", "greenDebug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = listOf(TestProductFlavor("red", "D1"), TestProductFlavor("green", "D1")),
        ),
        ProjectSetup(
          moduleId = ":lib3",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "yellowDebug",
          variants = listOf("blueDebug", "yellowDebug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors = listOf(TestProductFlavor("blue", "D2"), TestProductFlavor("yellow", "D2")),
        ),
      )

    setSwitchVariantRequest(":app", "debug")
    val selected = sortProjectsAndGetSelectedVariants(projects)

    // 1. lib2 uses App's strategy for D1 (Dominance)
    assertThat(selected[":lib2"]).isEqualTo("redDebug")

    // 2. lib3 uses lib1's strategy for D2 (Augmentation)
    assertThat(selected[":lib3"]).isEqualTo("yellowDebug")
  }

  @Test
  fun `resolves variants when product flavor has null dimension and flavorDimensions is empty`() {
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          defaultVariant = "exampleDebug",
          variants = listOf("exampleDebug", "exampleRelease"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = listOf(TestProductFlavor("example", null)),
        ),
        ProjectSetup(
          moduleId = ":lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "release",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    val selected = sortProjectsAndGetSelectedVariants(projects)
    assertThat(selected[":app"]).isEqualTo("exampleDebug")
    assertThat(selected[":lib"]).isEqualTo("debug")
  }

  @Test
  fun `test project synchronizes with its target app variant when possible`() {
    // Setup:
    // App (:app) -> Root App
    // Library (:lib1)
    // Test Project (:test-project) -> targets :app

    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release", "qa"),
          buildTypes =
            listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release"), TestAndroidBuildType("qa", listOf("release"))),
        ),
        ProjectSetup(
          moduleId = ":lib1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "qa", "quiz"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("qa"), TestAndroidBuildType("quiz")),
        ),
        ProjectSetup(
          moduleId = ":test-project",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_TEST,
          dependencies = listOf(":app", ":lib1"),
          defaultVariant = "debug",
          variants = listOf("debug", "release", "faq", "quiz"),
          buildTypes =
            listOf(
              TestAndroidBuildType("debug"),
              TestAndroidBuildType("release", listOf("qa")),
              TestAndroidBuildType("faq", listOf("release", "qa")),
              TestAndroidBuildType("quiz"),
            ),
          testedTargetProject = ":app", // Special link
        ),
      )

    // Scenario: User switches App to 'release'.
    // Even though :lib1 (Priority 2) might want :test-project:release,
    // the target App must ensure it mirrors :app.
    setSwitchVariantRequest(":app", "release")

    val selected = sortProjectsAndGetSelectedVariants(projects)

    assertThat(selected[":app"]).isEqualTo("release")
    assertThat(selected[":test-project"]).isEqualTo("release")

    setSwitchVariantRequest(":test-project", "faq")
    val selectedFromTet1 = sortProjectsAndGetSelectedVariants(projects)
    assertThat(selectedFromTet1[":lib1"]).isEqualTo("qa")
    // The variant resolved here for the test project is debug as it doesn't know anything about the custom APP variants.
    assertThat(selectedFromTet1[":test-project"]).isEqualTo("faq")
    assertThat(selectedFromTet1[":app"]).isEqualTo("release")

    // Now switch APP to something that doesn't match directly with TEST. TODO: should we warn here or what ?
    setSwitchVariantRequest(":app", "qa")
    val selectedFromApp = sortProjectsAndGetSelectedVariants(projects)
    assertThat(selectedFromApp[":test-project"]).isEqualTo("debug")
    assertThat(selectedFromApp[":app"]).isEqualTo("qa")

    // Now switch Test to something that won't resolve in APP
    setSwitchVariantRequest(":test-project", "quiz")
    val exception = assertFailsWith(Exception::class) { sortProjectsAndGetSelectedVariants(projects) }
    assertThat(exception)
      .hasMessageThat()
      .contains("Variant Conflict: Unresolved variant \"quiz\".\n" + "Cause: Could not resolve BuildTypes ambiguity for project: :app.")
  }

  @Test
  fun `test project matches variant like library projects when attributes are defined`() {
    val appFlavors =
      listOf(
        TestProductFlavor("paid", "pricing", emptyList()),
        TestProductFlavor("free", "pricing", listOf("prod")),
        TestProductFlavor("member", "pricing", listOf("demo")),
      )

    val testFlavors = listOf(TestProductFlavor("demo", "pricing", listOf("paid", "random")), TestProductFlavor("prod", "pricing"))

    val appBuildTypes =
      // We test with qa that the fallback to release won't be picked up by test_project and that we will fallback to debug.
      listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release"), TestAndroidBuildType("qa", listOf("release")))
    val testBuildTypes = listOf(TestAndroidBuildType("debug"))

    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib1", ":lib2"),
          defaultVariant = "paidDebug",
          variants =
            listOf("paidDebug", "paidRelease", "paidQa", "freeDebug", "freeRelease", "freeQa", "memberDebug", "memberRelease", "memberQa"),
          buildTypes = appBuildTypes,
          productFlavors = appFlavors,
        ),
        ProjectSetup(
          moduleId = ":test-project",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_TEST,
          dependencies = listOf(":app"),
          defaultVariant = "demoDebug",
          variants = listOf("demoDebug", "prodDebug"),
          buildTypes = testBuildTypes,
          productFlavors = testFlavors,
          testedTargetProject = ":app", // Special link
        ),
      )

    // Scenario: User switches App to 'release'.
    setSwitchVariantRequest(":app", "paidRelease")

    val selected = sortProjectsAndGetSelectedVariants(projects)

    assertThat(selected[":app"]).isEqualTo("paidRelease")
    // We don't propagate from App to Test for the buildTypes here so having test select its suitable variant is fine.
    assertThat(selected[":test-project"]).isEqualTo("demoDebug")
  }

  @Test
  fun `dynamic feature synchronizes with its base app variant`() {
    // Setup:
    // Dynamic Feature (:feature) -> :app
    // Logical Flow: :feature must match :app variant selection.

    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          // PN: normally APP do not have a dependency on the DF projects explicitly, but these are automatically marked as
          // declared dependencies in the real world (see [VariantSelection.generateDynamicFeatureDependencie]), so the best way to
          // replicate that is through here.
          dependencies = listOf(":feature"),
          defaultVariant = "debug",
          variants = listOf("debug", "release", "prod", "qa"),
          buildTypes =
            listOf(
              TestAndroidBuildType("debug"),
              TestAndroidBuildType("release"),
              TestAndroidBuildType("qa"),
              TestAndroidBuildType("prod", listOf("faq")),
            ),
        ),
        ProjectSetup(
          moduleId = ":feature",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_DYNAMIC_FEATURE,
          dependencies = listOf(":app"),
          defaultVariant = "debug",
          variants = listOf("debug", "release", "faq", "qa"),
          buildTypes =
            listOf(
              TestAndroidBuildType("debug"),
              TestAndroidBuildType("release"),
              TestAndroidBuildType("qa"),
              TestAndroidBuildType("faq", listOf("debug")),
            ),
        ),
      )

    // User switches App to 'release'.
    setSwitchVariantRequest(":app", "release")

    val selected = sortProjectsAndGetSelectedVariants(projects)

    // Verify: Does the feature module mirror the app despite the technical dependency?
    assertThat(selected[":app"]).isEqualTo("release")
    assertThat(selected[":feature"]).isEqualTo("release")

    // Do another change for APP that will not have a direct variant match for the dynamic feature project.
    setSwitchVariantRequest(":app", "prod")

    val exception = assertFailsWith(Exception::class) { sortProjectsAndGetSelectedVariants(projects) }
    assertThat(exception).hasMessageThat().contains("Variant conflict: Unable to find variant \"prod\" to Sync for project: :feature.")

    // Now change variant for Dynamic feature project.
    setSwitchVariantRequest(":feature", "qa")

    val selectedFromFeature1 = sortProjectsAndGetSelectedVariants(projects)

    assertThat(selectedFromFeature1[":app"]).isEqualTo("qa")
    assertThat(selectedFromFeature1[":feature"]).isEqualTo("qa")
  }

  @Test
  fun testVariantPropagationFilteredByActiveConfigurations() {
    // App depends on lib via "debugImplementation" configuration.
    // If we switch App to "debug" variant, the active configurations include "debugImplementation",
    // so variant propagation SHOULD happen (lib is synced with debug).
    // If we switch App to "release" variant, the active configurations does not include "debugImplementation",
    // so variant propagation SHOULD NOT happen.

    val setup =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          dependenciesToConfigurations = mapOf(":lib" to setOf("debugImplementation")),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          buildTypeConfigs = mapOf("debug" to setOf("implementation"), "release" to setOf("implementation")),
          mainConfigs = setOf("implementation", "api"),
        ),
        ProjectSetup(
          moduleId = ":lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    // Case 1: Switch to "debug". Propagation happens, so both get "debug"
    setSwitchVariantRequest(":app", "debug")
    val selectedDebug = sortProjectsAndGetSelectedVariants(setup)
    assertThat(selectedDebug[":app"]).isEqualTo("debug")
    assertThat(selectedDebug[":lib"]).isEqualTo("debug")

    // Case 2: Switch to "release". Since "debugImplementation" is not active, propagation does NOT happen,
    // so Lib stays at its default/initial variant "debug", while App switches to "release".
    setSwitchVariantRequest(":app", "release")
    val selectedRelease = sortProjectsAndGetSelectedVariants(setup)
    assertThat(selectedRelease[":app"]).isEqualTo("release")
    assertThat(selectedRelease[":lib"]).isEqualTo("debug") // No propagation!
  }

  @Test
  fun testVariantPropagationWithProductFlavorsAndBuildTypes() {
    // App has:
    // - productFlavors: "free", "paid"
    // - buildTypes: "debug", "release"
    // - variants: "freeDebug", "freeRelease", "paidDebug", "paidRelease"
    // App depends on lib via "freeDebugImplementation" configuration, and on lib2 via "implementation", and on lib3 ia "runtimeOnly".
    //
    // Case 1: Switch App to "freeDebug". Propagation SHOULD happen to lib1 and lib2, but NOT to lib3.
    // Case 2: Switch App to "paidDebug". Propagation SHOULD happen to lib1 and lib2, but NOT to lib3. (lib and lib2 remains debug).
    // Case 3: Switch App to "freeRelease". Propagation SHOULD NOT happen to lib1, nor to lib3, but SHOULD happen to lib2.

    val setup =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          dependenciesToConfigurations =
            mapOf(":lib" to setOf("freeDebugImplementation"), ":lib2" to setOf("implementation"), ":lib3" to setOf("runtimeOnly")),
          defaultVariant = "freeDebug",
          variants = listOf("freeDebug", "freeRelease", "paidDebug", "paidRelease"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = listOf(TestProductFlavor("free", "brand"), TestProductFlavor("paid", "brand")),
          buildTypeConfigs = mapOf("debug" to setOf("implementation"), "release" to setOf("implementation")),
          productFlavorConfigs = mapOf("free" to setOf("implementation"), "paid" to setOf("implementation")),
          mainConfigs = setOf("implementation", "api"),
        ),
        ProjectSetup(
          moduleId = ":lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":lib2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":lib3",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    // Case 1: Switch to "freeDebug"
    setSwitchVariantRequest(":app", "freeDebug")
    val selectedFreeDebug = sortProjectsAndGetSelectedVariants(setup)
    assertThat(selectedFreeDebug[":app"]).isEqualTo("freeDebug")
    assertThat(selectedFreeDebug[":lib"]).isEqualTo("debug")
    assertThat(selectedFreeDebug[":lib2"]).isEqualTo("debug")
    assertThat(selectedFreeDebug[":lib3"]).isEqualTo("debug")

    // Case 2: Switch to "paidDebug".
    setSwitchVariantRequest(":app", "paidDebug")
    val selectedPaidDebug = sortProjectsAndGetSelectedVariants(setup)
    assertThat(selectedPaidDebug[":app"]).isEqualTo("paidDebug")
    assertThat(selectedPaidDebug[":lib"]).isEqualTo("debug") // No propagation
    assertThat(selectedPaidDebug[":lib2"]).isEqualTo("debug") // Propagation as expected
    assertThat(selectedFreeDebug[":lib3"]).isEqualTo("debug") // No propagation

    // Case 3: Switch to "freeRelease".
    setSwitchVariantRequest(":app", "freeRelease")
    val selectedFreeRelease = sortProjectsAndGetSelectedVariants(setup)
    assertThat(selectedFreeRelease[":app"]).isEqualTo("freeRelease")
    assertThat(selectedFreeRelease[":lib"]).isEqualTo("debug") // No propagation
    assertThat(selectedFreeRelease[":lib2"]).isEqualTo("release") // Propagation as expected
    assertThat(selectedFreeDebug[":lib3"]).isEqualTo("debug") // No propagation
  }

  @Test
  fun testTopologicalOrderWithMixedPriorityEntryPoints() {
    // This test enforces the sorting logic (found when a a bug was introduced) where a P2 project (LibA) gets processed before a P1 project
    // (App) could cause a shared dep (LibB) to be incorrectly assigned to a lower batch.
    // Dependencies tree:
    // App (P1) -> LibB
    // LibA (P2) -> LibB
    // LibB should be in Batch 3 (App[1] -> LibA[2] -> LibB[3]).

    val setup =
      listOf(
        // LibA with no incoming deps but is P2.
        ProjectSetup(
          moduleId = ":libA",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":libB"),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = emptyList(),
        ),
        // App project is P1.
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":libB"), // APP -> libB.
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = emptyList(),
        ),
        ProjectSetup(
          moduleId = ":libB",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug"),
          buildTypes = emptyList(),
        ),
      )

    val projects = setup.map { createMocksForProject(it) }
    val projectsWithNodes = projects.map { params ->
      val setupProject = setup.first { it.moduleId == params.basicGradleProject.path }
      val mappingNode =
        AndroidProjectDataMappingNode(
          modelVersions = params.modelVersions,
          basicAndroidProject = params.basicAndroidProject,
          androidProject = params.androidProject,
          androidDsl = params.androidDsl,
          declaredDependencies = params.declaredDependencies,
          selectedVariantName = setupProject.defaultVariant,
          legacyAndroidGradlePluginProperties = params.legacyAndroidGradlePluginPropertiesImpl,
          moduleId = params.basicGradleProject.moduleId(),
        )
      params.basicGradleProject to mappingNode
    }

    val batches = sortProjectsByPriority(projectsWithNodes, syncOptions)

    // Find the batch number for each project.
    val batchByProject = mutableMapOf<String, Int>()
    batches.forEach { (batch, list) -> list.forEach { batchByProject[it.first.path] = batch } }

    val libABatch = batchByProject[":libA"]!!
    val libBBatch = batchByProject[":libB"]!!

    // Since LibB depends on LibA, it MUST be in a strictly higher batch.
    assertThat(libBBatch).isGreaterThan(libABatch)
  }

  @Test
  fun `composite build propagates variants across builds via Maven coordinates with fallbacks and missingDimensionStrategy`() {
    val rootDir = File("/root")
    val includedDir = File("/included1")
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          buildRootDir = rootDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          externalDependencies = mapOf("implementation" to listOf(CoordinatesImpl("com.included1", "lib", "1.0"))),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.root", "app", "1.0"),
          defaultVariant = "freeRelease",
          variants = listOf("freeDebug", "freeRelease", "paidDebug", "paidRelease"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release", matchingFallbacks = listOf("qa"))),
          productFlavors = listOf(TestProductFlavor("free", "tier"), TestProductFlavor("paid", "tier")),
          missingDimensionStrategy = mapOf("env" to listOf("staging")),
        ),
        ProjectSetup(
          moduleId = ":lib",
          buildRootDir = includedDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.included1", "lib", "1.0"),
          defaultVariant = "paidProdDebug",
          variants = listOf("freeStagingDebug", "freeStagingQa", "paidProdDebug", "paidProdQa"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("qa")),
          productFlavors =
            listOf(
              TestProductFlavor("free", "tier"),
              TestProductFlavor("paid", "tier"),
              TestProductFlavor("staging", "env"),
              TestProductFlavor("prod", "env"),
            ),
        ),
      )

    setCompositeSwitchVariantRequest(rootDir, ":app", "freeRelease")
    val (selectedVariants, _) = sortCompositeProjectsAndGetSelectedVariants(projects)

    assertThat(selectedVariants[Modules.createUniqueModuleId(rootDir, ":app")]).isEqualTo("freeRelease")
    assertThat(selectedVariants[Modules.createUniqueModuleId(includedDir, ":lib")]).isEqualTo("freeStagingQa")
  }

  @Test
  fun `composite build multi-hop chain sorts topologically and propagates across included builds`() {
    val rootDir = File("/root")
    val included1Dir = File("/included1")
    val included2Dir = File("/included2")
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          buildRootDir = rootDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          externalDependencies = mapOf("implementation" to listOf(CoordinatesImpl("com.included1", "lib", "1.0"))),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.root", "app", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":lib",
          buildRootDir = included1Dir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          // Versionless coordinate (common in composite builds) while target has version "2.5.0".
          externalDependencies = mapOf("api" to listOf(CoordinatesImpl("com.included2", "lib", null))),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.included1", "lib", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          mainConfigs = setOf("implementation", "api"),
        ),
        ProjectSetup(
          moduleId = ":lib",
          buildRootDir = included2Dir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.included2", "lib", "2.5.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    setCompositeSwitchVariantRequest(rootDir, ":app", "release")
    val nodes = projects.map { project ->
      val params = createMocksForProject(project)
      params.basicGradleProject to
        AndroidProjectDataMappingNode(
          modelVersions = params.modelVersions,
          basicAndroidProject = params.basicAndroidProject,
          androidProject = params.androidProject,
          androidDsl = params.androidDsl,
          declaredDependencies = params.declaredDependencies,
          selectedVariantName = project.defaultVariant,
          legacyAndroidGradlePluginProperties = params.legacyAndroidGradlePluginPropertiesImpl,
          moduleId = params.basicGradleProject.moduleId(),
          mavenCoordinates = project.mavenCoordinates,
        )
    }

    val sortedBatches = sortProjectsByPriority(nodes, syncOptions)
    assertThat(sortedBatches[0]!!.map { it.second.moduleId }).containsExactly(Modules.createUniqueModuleId(rootDir, ":app"))
    assertThat(sortedBatches[1]!!.map { it.second.moduleId }).containsExactly(Modules.createUniqueModuleId(included1Dir, ":lib"))
    assertThat(sortedBatches[2]!!.map { it.second.moduleId }).containsExactly(Modules.createUniqueModuleId(included2Dir, ":lib"))

    val (selectedVariants, cachedModels) = sortCompositeProjectsAndGetSelectedVariants(projects)
    val rootAppId = Modules.createUniqueModuleId(rootDir, ":app")
    val included1LibId = Modules.createUniqueModuleId(included1Dir, ":lib")
    val included2LibId = Modules.createUniqueModuleId(included2Dir, ":lib")

    assertThat(selectedVariants[rootAppId]).isEqualTo("release")
    assertThat(selectedVariants[included1LibId]).isEqualTo("release")
    assertThat(selectedVariants[included2LibId]).isEqualTo("release")

    // Verify CachedAndroidProjectData records resolved outgoing moduleIds across builds for inbound-dependency tracking.
    val outgoingByModuleId = cachedModels.data.entries.associate { (proj, data) -> proj.moduleId() to data.allOutgoingProjectDependencies }
    assertThat(outgoingByModuleId[rootAppId]).containsExactly(included1LibId)
    assertThat(outgoingByModuleId[included1LibId]).containsExactly(included2LibId)
    assertThat(outgoingByModuleId[included2LibId]).isEmpty()
  }

  @Test
  fun `composite build merges same-build path consumers and cross-build coordinate consumers by priority`() {
    val rootDir = File("/root")
    val includedDir = File("/included")
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          buildRootDir = rootDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          externalDependencies = mapOf("implementation" to listOf(CoordinatesImpl("com.included", "lib", "1.0"))),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.root", "app", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":app",
          buildRootDir = includedDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          // Same-build project dependency on :lib inside /included.
          dependencies = listOf(":lib"),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.included", "app", "unspecified"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":lib",
          buildRootDir = includedDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.included", "lib", "unspecified"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    // 1. Switch root :app (Priority 0) to release -> beats included :app (Priority 1, debug) on included :lib.
    setCompositeSwitchVariantRequest(rootDir, ":app", "release")
    val (selectedWhenRootSwitched, _) = sortCompositeProjectsAndGetSelectedVariants(projects)
    assertThat(selectedWhenRootSwitched[Modules.createUniqueModuleId(rootDir, ":app")]).isEqualTo("release")
    assertThat(selectedWhenRootSwitched[Modules.createUniqueModuleId(includedDir, ":app")]).isEqualTo("debug")
    assertThat(selectedWhenRootSwitched[Modules.createUniqueModuleId(includedDir, ":lib")]).isEqualTo("release")

    // 2. Switch included :lib directly (Priority 0) to release while both apps default to debug -> stays release.
    setCompositeSwitchVariantRequest(includedDir, ":lib", "release")
    val (selectedWhenIncludedLibSwitched, _) = sortCompositeProjectsAndGetSelectedVariants(projects)
    assertThat(selectedWhenIncludedLibSwitched[Modules.createUniqueModuleId(includedDir, ":lib")]).isEqualTo("release")
    assertThat(selectedWhenIncludedLibSwitched[Modules.createUniqueModuleId(rootDir, ":app")]).isEqualTo("debug")
    assertThat(selectedWhenIncludedLibSwitched[Modules.createUniqueModuleId(includedDir, ":app")]).isEqualTo("debug")
  }

  @Test
  fun `composite build matches cross-build projects sharing same group and ignores same-build coordinate matches`() {
    val rootDir = File("/root")
    val includedDir = File("/included")
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          buildRootDir = rootDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          // Declares external Maven coordinates rather than project(":sibling-lib").
          externalDependencies =
            mapOf(
              "implementation" to
                listOf(
                  CoordinatesImpl("com.mycorp", "shared-lib", "1.0"),
                  CoordinatesImpl("com.mycorp", "sibling-lib", "1.0"),
                )
            ),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.mycorp", "app", "1.0"),
          defaultVariant = "release",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":sibling-lib",
          buildRootDir = rootDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.mycorp", "sibling-lib", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":shared-lib",
          buildRootDir = includedDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          // Shares the exact same group ("com.mycorp") as root :app, but lives in a different build.
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.mycorp", "shared-lib", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    setCompositeSwitchVariantRequest(rootDir, ":app", "release")
    val (selectedVariants, _) = sortCompositeProjectsAndGetSelectedVariants(projects)

    // Included build's :shared-lib matches (producerBuildRoot != consumerBuildRoot, even with same group).
    assertThat(selectedVariants[Modules.createUniqueModuleId(includedDir, ":shared-lib")]).isEqualTo("release")
    // Same-build :sibling-lib does NOT match external Maven coordinates (must use project(":sibling-lib") for same-build).
    assertThat(selectedVariants[Modules.createUniqueModuleId(rootDir, ":sibling-lib")]).isEqualTo("debug")
  }

  @Test
  fun `composite build only propagates cross-build coordinates from active configurations`() {
    val rootDir = File("/root")
    val includedDir = File("/included")
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          buildRootDir = rootDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          externalDependencies =
            mapOf(
              "implementation" to listOf(CoordinatesImpl("com.included", "common-lib", "1.0")),
              "releaseImplementation" to listOf(CoordinatesImpl("com.included", "release-only-lib", "1.0")),
            ),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.root", "app", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          buildTypeConfigs = mapOf("debug" to setOf("implementation"), "release" to setOf("implementation")),
        ),
        ProjectSetup(
          moduleId = ":common-lib",
          buildRootDir = includedDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.included", "common-lib", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":release-only-lib",
          buildRootDir = includedDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.included", "release-only-lib", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    // When :app is on debug, releaseImplementation is inactive so :release-only-lib stays on debug.
    setCompositeSwitchVariantRequest(rootDir, ":app", "debug")
    val (debugSelected, _) = sortCompositeProjectsAndGetSelectedVariants(projects)
    assertThat(debugSelected[Modules.createUniqueModuleId(includedDir, ":common-lib")]).isEqualTo("debug")
    assertThat(debugSelected[Modules.createUniqueModuleId(includedDir, ":release-only-lib")]).isEqualTo("debug")

    // When :app switches to release, releaseImplementation becomes active and propagates release to :release-only-lib.
    setCompositeSwitchVariantRequest(rootDir, ":app", "release")
    val (releaseSelected, _) = sortCompositeProjectsAndGetSelectedVariants(projects)
    assertThat(releaseSelected[Modules.createUniqueModuleId(includedDir, ":common-lib")]).isEqualTo("release")
    assertThat(releaseSelected[Modules.createUniqueModuleId(includedDir, ":release-only-lib")]).isEqualTo("release")
  }

  @Test
  fun `composite build matches empty-group root project coordinates and ignores unmatched external coordinates`() {
    val rootDir = File("/root")
    val includedDir = File("/included")
    val unreferencedIncludedDir = File("/unreferencedIncluded")
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          buildRootDir = rootDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          externalDependencies =
            mapOf(
              "implementation" to
                listOf(
                  // Gradle parses ":includedRoot:1.0" with group == null and normalizes null -> "" when matching ungrouped root projects.
                  CoordinatesImpl(null, "includedRoot", "1.0"),
                  CoordinatesImpl("androidx.core", "core-ktx", "1.12.0"),
                )
            ),
          mavenCoordinates = ProjectMavenCoordinatesImpl("", "root", "unspecified"),
          defaultVariant = "release",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":",
          buildRootDir = includedDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          mavenCoordinates = ProjectMavenCoordinatesImpl("", "includedRoot", "unspecified"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":",
          buildRootDir = unreferencedIncludedDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          mavenCoordinates = ProjectMavenCoordinatesImpl("", "otherRoot", "unspecified"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    setCompositeSwitchVariantRequest(rootDir, ":app", "release")
    val (selectedVariants, _) = sortCompositeProjectsAndGetSelectedVariants(projects)

    assertThat(selectedVariants[Modules.createUniqueModuleId(rootDir, ":app")]).isEqualTo("release")
    assertThat(selectedVariants[Modules.createUniqueModuleId(includedDir, ":")]).isEqualTo("release")
    assertThat(selectedVariants[Modules.createUniqueModuleId(unreferencedIncludedDir, ":")]).isEqualTo("debug")
  }

  @Test
  fun `resolveVariantsForRegularSync resolves cross-build composite dependencies via AndroidModule mavenCoordinates`() {
    val rootDir = File("/root")
    val includedDir = File("/included")
    val appSetup =
      ProjectSetup(
        moduleId = ":app",
        buildRootDir = rootDir,
        projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
        dependencies = emptyList(),
        externalDependencies = mapOf("implementation" to listOf(CoordinatesImpl("com.included", "lib", "1.0"))),
        mavenCoordinates = ProjectMavenCoordinatesImpl("com.root", "app", "1.0"),
        defaultVariant = "release",
        variants = listOf("debug", "release"),
        buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
      )
    val libSetup =
      ProjectSetup(
        moduleId = ":lib",
        buildRootDir = includedDir,
        projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
        dependencies = emptyList(),
        mavenCoordinates = ProjectMavenCoordinatesImpl("com.included", "lib", "1.0"),
        defaultVariant = "debug",
        variants = listOf("debug", "release"),
        buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
      )

    val projectsData =
      listOf(appSetup, libSetup).map { setup ->
        val params = createMocksForProject(setup)
        val module =
          AndroidModule.V2(
            modelVersions = params.modelVersions,
            buildPathMap = emptyMap(),
            gradleProject = params.basicGradleProject,
            androidProject = params.ideAndroidProject,
            allVariantNames = setup.variants.toSet(),
            defaultVariantName = setup.defaultVariant,
            variantFetcher = { _, _, _, _ -> error("Not used") },
            androidVariantResolver = Mockito.mock(AndroidVariantResolver::class.java),
            nativeModule = null,
            legacyAndroidGradlePluginProperties = params.legacyAndroidGradlePluginPropertiesImpl,
            basicAndroidProject = params.basicAndroidProject,
            androidProjectV2 = params.androidProject,
            androidDsl = params.androidDsl,
            declaredDependencies = params.declaredDependencies,
            mavenCoordinates = setup.mavenCoordinates,
          )
        params.basicGradleProject to (module as AndroidModule to setup.defaultVariant)
      }

    setCompositeSwitchVariantRequest(rootDir, ":app", "release")
    val syncIssues = mutableMapOf<BasicGradleProject, Throwable>()
    val batches = resolveVariantsForRegularSync(projectsData, syncOptions, syncIssues)

    assertThat(syncIssues).isEmpty()
    val resolvedByModuleId = batches.values.flatten().associate { (module, variant) -> module.id to variant }
    assertThat(resolvedByModuleId)
      .containsExactly(
        Modules.createUniqueModuleId(rootDir, ":app"),
        "release",
        Modules.createUniqueModuleId(includedDir, ":lib"),
        "release",
      )
  }

  @Test
  fun `composite build explicit substitutions override default coordinates, check versions, and default dynamic builds`() {
    val rootDir = File("/root")
    val explicitIncludedDir = File("/includedExplicit")
    val dynamicIncludedDir = File("/includedDynamic")

    fun libSetup(path: String, buildDir: File, group: String, name: String) =
      ProjectSetup(
        moduleId = path,
        buildRootDir = buildDir,
        projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
        dependencies = emptyList(),
        mavenCoordinates = ProjectMavenCoordinatesImpl(group, name, "1.0"),
        defaultVariant = "debug",
        variants = listOf("debug", "release"),
        buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
      )

    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          buildRootDir = rootDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          externalDependencies =
            mapOf(
              "implementation" to
                listOf(
                  CoordinatesImpl("com.alias", "renamed-lib", "1.0"),
                  CoordinatesImpl("com.alias", "pinned", "1.0"),
                  CoordinatesImpl("com.alias", "mismatch", "2.0"),
                  CoordinatesImpl("com.internal", "unmentioned-lib", "1.0"),
                  CoordinatesImpl("com.dynamic", "dynamic-lib", "1.0"),
                )
            ),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.root", "app", "1.0"),
          defaultVariant = "release",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        libSetup(":lib", explicitIncludedDir, "com.internal", "lib"),
        libSetup(":pinned", explicitIncludedDir, "com.internal", "pinned"),
        libSetup(":mismatch", explicitIncludedDir, "com.internal", "mismatch"),
        libSetup(":unmentioned-lib", explicitIncludedDir, "com.internal", "unmentioned-lib"),
        libSetup(":dynamic-lib", dynamicIncludedDir, "com.dynamic", "dynamic-lib"),
      )

    val substitutions =
      mapOf<BuildId, IncludedBuildSubstitutions>(
        BuildId(explicitIncludedDir) to
          IncludedBuildSubstitutionsImpl(
            hasExplicitSubstitutions = true,
            explicitSubstitutions =
              listOf(
                ExplicitDependencySubstitutionImpl("com.alias", "renamed-lib", null, ":lib"),
                ExplicitDependencySubstitutionImpl("com.alias", "pinned", "1.0", ":pinned"),
                ExplicitDependencySubstitutionImpl("com.alias", "mismatch", "1.0", ":mismatch"),
                // Missing / non-Android target project path is ignored safely.
                ExplicitDependencySubstitutionImpl("com.alias", "non-android", null, ":java-only"),
              ),
            hasDynamicRules = false,
          ),
        BuildId(dynamicIncludedDir) to
          IncludedBuildSubstitutionsImpl(
            hasExplicitSubstitutions = true,
            explicitSubstitutions = emptyList(),
            hasDynamicRules = true,
          ),
      )

    setCompositeSwitchVariantRequest(rootDir, ":app", "release")
    val (selectedVariants, _) = sortCompositeProjectsAndGetSelectedVariants(projects, includedBuildSubstitutions = substitutions)

    assertThat(selectedVariants[Modules.createUniqueModuleId(explicitIncludedDir, ":lib")]).isEqualTo("release")
    assertThat(selectedVariants[Modules.createUniqueModuleId(explicitIncludedDir, ":pinned")]).isEqualTo("release")
    // Version mismatch, unmentioned subproject in explicit build, and dynamic-only build stay on their default variant.
    assertThat(selectedVariants[Modules.createUniqueModuleId(explicitIncludedDir, ":mismatch")]).isEqualTo("debug")
    assertThat(selectedVariants[Modules.createUniqueModuleId(explicitIncludedDir, ":unmentioned-lib")]).isEqualTo("debug")
    assertThat(selectedVariants[Modules.createUniqueModuleId(dynamicIncludedDir, ":dynamic-lib")]).isEqualTo("debug")
  }

  @Test
  fun `VariantDiscovery fetches IncludedBuildSubstitutions only when new variant resolution is enabled`() {
    val rootDir = File("/root")
    val includedDir = File("/included")
    val appSetup =
      ProjectSetup(
        moduleId = ":app",
        buildRootDir = rootDir,
        projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
        dependencies = emptyList(),
        externalDependencies =
          mapOf(
            "implementation" to
              listOf(
                CoordinatesImpl("com.alias", "sdk", "1.0"),
                // Matches :unmentioned-lib's default Maven coordinates, which must NOT substitute when explicit rules exist.
                CoordinatesImpl("com.internal", "unmentioned-lib", "1.0"),
              )
          ),
        mavenCoordinates = ProjectMavenCoordinatesImpl("com.root", "app", "1.0"),
        defaultVariant = "release",
        variants = listOf("debug", "release"),
        buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
      )
    val libSetup =
      ProjectSetup(
        moduleId = ":lib",
        buildRootDir = includedDir,
        projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
        dependencies = emptyList(),
        mavenCoordinates = ProjectMavenCoordinatesImpl("com.internal", "lib", "1.0"),
        defaultVariant = "debug",
        variants = listOf("debug", "release"),
        buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
      )
    val unmentionedLibSetup =
      ProjectSetup(
        moduleId = ":unmentioned-lib",
        buildRootDir = includedDir,
        projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
        dependencies = emptyList(),
        mavenCoordinates = ProjectMavenCoordinatesImpl("com.internal", "unmentioned-lib", "1.0"),
        defaultVariant = "debug",
        variants = listOf("debug", "release"),
        buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
      )

    val expectedSubstitutions =
      IncludedBuildSubstitutionsImpl(
        hasExplicitSubstitutions = true,
        explicitSubstitutions = listOf(ExplicitDependencySubstitutionImpl("com.alias", "sdk", null, ":lib")),
        hasDynamicRules = false,
      )

    data class DiscoveryResult(
      val variantsById: Map<String, String>,
      val isRootById: Map<String, Boolean>,
      val queriedBuildDirs: List<File>,
    )

    fun runDiscovery(useNewVariantResolution: Boolean, substitutionsFailure: Throwable? = null): DiscoveryResult {
      val isRootById = mutableMapOf<String, Boolean>()
      val variantFetcher: IdeVariantFetcher = { _, _, _, config ->
        isRootById[config.id] = config.isRoot
        val mainArtifact = Mockito.mock(IdeAndroidArtifactCoreImpl::class.java)
        whenever(mainArtifact.unresolvedDependencies).thenReturn(emptyList())
        whenever(mainArtifact.compileClasspathCore).thenReturn(IdeDependenciesCoreDirect(emptyList()))
        val ideVariant = Mockito.mock(IdeVariantCoreImpl::class.java)
        whenever(ideVariant.name).thenReturn(config.variant)
        whenever(ideVariant.mainArtifact).thenReturn(mainArtifact)
        whenever(ideVariant.deviceTestArtifacts).thenReturn(emptyList())
        whenever(ideVariant.testFixturesArtifact).thenReturn(null)
        whenever(ideVariant.hostTestArtifacts).thenReturn(emptyList())
        ModelResult.create { IdeVariantWithPostProcessor(ideVariant) }
      }
      val buildPathMap = mapOf(":" to BuildId(rootDir), ":included" to BuildId(includedDir))
      val modules =
        listOf(appSetup, libSetup, unmentionedLibSetup).map { setup ->
          val params = createMocksForProject(setup)
          whenever(params.ideAndroidProject.projectType).thenReturn(setup.projectType)
          whenever(params.ideAndroidProject.multiVariantData).thenReturn(Mockito.mock(IdeMultiVariantDataImpl::class.java))
          AndroidModule.V2(
            modelVersions = params.modelVersions,
            buildPathMap = buildPathMap,
            gradleProject = params.basicGradleProject,
            androidProject = params.ideAndroidProject,
            allVariantNames = setup.variants.toSet(),
            defaultVariantName = setup.defaultVariant,
            variantFetcher = variantFetcher,
            androidVariantResolver = AndroidVariantResolver.NONE,
            nativeModule = null,
            legacyAndroidGradlePluginProperties = params.legacyAndroidGradlePluginPropertiesImpl,
            basicAndroidProject = params.basicAndroidProject,
            androidProjectV2 = params.androidProject,
            androidDsl = params.androidDsl,
            declaredDependencies = params.declaredDependencies,
            mavenCoordinates = setup.mavenCoordinates,
          )
        }
      val (appModule, libModule) = modules
      fun mockGradleBuild(root: File, rootProject: BasicGradleProject): GradleBuild {
        val buildIdentifier = Mockito.mock(BuildIdentifier::class.java).apply { whenever(this.rootDir).thenReturn(root) }
        return Mockito.mock(GradleBuild::class.java).apply {
          whenever(this.buildIdentifier).thenReturn(buildIdentifier)
          whenever(this.rootProject).thenReturn(rootProject)
        }
      }
      val buildSrcDir = File("/root/buildSrc")
      val buildSrcRootProject = Mockito.mock(BasicGradleProject::class.java)
      val rootBuild = mockGradleBuild(rootDir, appModule.gradleProject)
      val includedBuild = mockGradleBuild(includedDir, libModule.gradleProject)
      val buildSrcBuild = mockGradleBuild(buildSrcDir, buildSrcRootProject)
      val buildInfo =
        BuildInfo(
          listOf(rootBuild, includedBuild, buildSrcBuild),
          IdeCompositeBuildMapImpl(
            builds = listOf(IdeBuildImpl(":", rootDir), IdeBuildImpl(":included", includedDir), IdeBuildImpl(":buildSrc", buildSrcDir)),
            gradleSupportsDirectTaskInvocation = true,
          ),
          BuildFolderPaths(),
        )

      val queriedBuildDirs = mutableListOf<File>()
      val controller =
        Mockito.mock(BuildController::class.java).apply {
          whenever(findModel(appModule.gradleProject, IncludedBuildSubstitutions::class.java)).thenAnswer {
            queriedBuildDirs += rootDir
            IncludedBuildSubstitutionsImpl(false, emptyList(), false)
          }
          whenever(findModel(libModule.gradleProject, IncludedBuildSubstitutions::class.java)).thenAnswer {
            queriedBuildDirs += includedDir
            if (substitutionsFailure != null) throw substitutionsFailure
            expectedSubstitutions
          }
          whenever(findModel(buildSrcRootProject, IncludedBuildSubstitutions::class.java)).thenAnswer {
            queriedBuildDirs += buildSrcDir
            IncludedBuildSubstitutionsImpl(false, emptyList(), false)
          }
        }
      val flags =
        Mockito.mock(GradleSyncStudioFlags::class.java).apply {
          whenever(studioFlagUsedPhasedSyncVariantResolution).thenReturn(useNewVariantResolution)
        }
      whenever(syncOptions.flags).thenReturn(flags)
      whenever(syncOptions.selectedVariants).thenReturn(SelectedVariants(emptyMap()))
      whenever(syncOptions.switchVariantRequest).thenReturn(null)

      val actionRunner = SyncActionRunner.create(controller, SyncCounters(), parallelActionsSupported = false)
      VariantDiscovery(
          actionRunner,
          modules.associateBy { it.id },
          syncOptions,
          buildInfo,
          InternedModels(rootDir),
          androidProjectPathResolver = { _, _ -> null },
        )
        .discoverVariantsAndSync(shouldUseProjectGraph = false)

      return DiscoveryResult(
        variantsById = modules.associate { it.id to it.syncedVariant!!.name },
        isRootById = isRootById,
        queriedBuildDirs = queriedBuildDirs,
      )
    }

    val appId = Modules.createUniqueModuleId(rootDir, ":app")
    val libId = Modules.createUniqueModuleId(includedDir, ":lib")
    val unmentionedLibId = Modules.createUniqueModuleId(includedDir, ":unmentioned-lib")

    // With new variant resolution enabled: queries ONLY the included Android build (skips root and non-Android buildSrc), propagates
    // release to aliased :lib (isRoot = false), and leaves :unmentioned-lib as standalone root (isRoot = true, debug).
    val newRes = runDiscovery(useNewVariantResolution = true)
    assertThat(newRes.queriedBuildDirs).containsExactly(includedDir)
    assertThat(newRes.variantsById).containsExactly(appId, "release", libId, "release", unmentionedLibId, "debug")
    assertThat(newRes.isRootById).containsExactly(appId, true, libId, false, unmentionedLibId, true)

    // With new variant resolution disabled: must NOT fetch IncludedBuildSubstitutions and must keep standalone included libs as isRoot.
    val legacyRes = runDiscovery(useNewVariantResolution = false)
    assertThat(legacyRes.queriedBuildDirs).isEmpty()
    assertThat(legacyRes.isRootById).containsExactly(appId, true, libId, true, unmentionedLibId, true)

    // When fetching IncludedBuildSubstitutions throws: sync must not crash and must disable cross-build propagation for that build so
    // its libraries fall back to their default variants (debug, isRoot = true) even when ProjectMavenCoordinates would otherwise match.
    val failureRes = runDiscovery(useNewVariantResolution = true, substitutionsFailure = RuntimeException("Model fetch failed"))
    assertThat(failureRes.queriedBuildDirs).containsExactly(includedDir)
    assertThat(failureRes.variantsById).containsExactly(appId, "release", libId, "debug", unmentionedLibId, "debug")
    assertThat(failureRes.isRootById).containsExactly(appId, true, libId, true, unmentionedLibId, true)
  }

  @Test
  fun `fetchIncludedBuildSubstitutions falls back on per-build failure, null model, and batch failure`() {
    val rootDir = File("/root")
    val goodDir = File("/includedGood")
    val failingDir = File("/includedFailing")
    val nullModelDir = File("/includedNull")
    val nonAndroidDir = File("/buildSrc")

    fun mockBuild(dir: File, projectName: String): GradleBuild {
      val buildIdentifier = Mockito.mock(BuildIdentifier::class.java).apply { whenever(this.rootDir).thenReturn(dir) }
      val rootProject = Mockito.mock(BasicGradleProject::class.java).apply { whenever(this.name).thenReturn(projectName) }
      return Mockito.mock(GradleBuild::class.java).apply {
        whenever(this.buildIdentifier).thenReturn(buildIdentifier)
        whenever(this.rootProject).thenReturn(rootProject)
      }
    }

    val rootBuild = mockBuild(rootDir, "root")
    val goodBuild = mockBuild(goodDir, "includedGood")
    val failingBuild = mockBuild(failingDir, "includedFailing")
    val nullModelBuild = mockBuild(nullModelDir, "includedNull")
    val nonAndroidBuild = mockBuild(nonAndroidDir, "buildSrc")
    val allBuilds = listOf(rootBuild, goodBuild, failingBuild, nullModelBuild, nonAndroidBuild)
    val androidBuildIds = setOf(BuildId(rootDir), BuildId(goodDir), BuildId(failingDir), BuildId(nullModelDir))

    val goodSubstitutions =
      IncludedBuildSubstitutionsImpl(
        hasExplicitSubstitutions = true,
        explicitSubstitutions = listOf(ExplicitDependencySubstitutionImpl("com.alias", "good", null, ":lib")),
        hasDynamicRules = false,
      )

    // 1. Per-build failure and null model fail closed for those builds while preserving healthy builds.
    val perBuildController =
      Mockito.mock(BuildController::class.java).apply {
        whenever(findModel(goodBuild.rootProject, IncludedBuildSubstitutions::class.java)).thenReturn(goodSubstitutions)
        whenever(findModel(failingBuild.rootProject, IncludedBuildSubstitutions::class.java))
          .thenThrow(NoSuchMethodError("Simulated Gradle mismatch"))
        whenever(findModel(nullModelBuild.rootProject, IncludedBuildSubstitutions::class.java)).thenReturn(null)
      }
    val queriedBuilds = mutableListOf<GradleBuild>()
    val perBuildResult =
      fetchIncludedBuildSubstitutions(allBuilds, rootDir, androidBuildIds) { builds, fetch ->
        queriedBuilds.addAll(builds)
        builds.map { fetch(it, perBuildController) }
      }
    assertThat(queriedBuilds).containsExactly(goodBuild, failingBuild, nullModelBuild)
    assertThat(perBuildResult)
      .containsExactly(
        BuildId(goodDir),
        goodSubstitutions,
        BuildId(failingDir),
        IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK,
        BuildId(nullModelDir),
        IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK,
      )

    // 2. Outer batch failure falls back every queried included Android build.
    val batchFailureResult =
      fetchIncludedBuildSubstitutions(allBuilds, rootDir, androidBuildIds) { _, _ -> throw RuntimeException("Batch execution failed") }
    assertThat(batchFailureResult)
      .containsExactly(
        BuildId(goodDir),
        IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK,
        BuildId(failingDir),
        IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK,
        BuildId(nullModelDir),
        IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK,
      )
  }

  @Test
  fun `VariantDiscovery skips new resolution when a non-Android module in the build has Kotlin Multiplatform`() {
    val rootDir = File("/root")
    // Simulate :app -> :kmpFirstLib (non-Android JavaModule with com.android.kotlin.multiplatform.library) -> :androidLib,
    // where :androidLib defaults to typeoneModeoneDebug in isolation, while Gradle's ProjectGraph resolves it to typeoneModetwoDebug.
    val appSetup =
      ProjectSetup(
        moduleId = ":app",
        buildRootDir = rootDir,
        projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
        dependencies = listOf(":kmpFirstLib"),
        defaultVariant = "debug",
        variants = listOf("debug"),
        buildTypes = listOf(TestAndroidBuildType("debug")),
      )
    val androidLibSetup =
      ProjectSetup(
        moduleId = ":androidLib",
        buildRootDir = rootDir,
        projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
        dependencies = emptyList(),
        defaultVariant = "typeoneModeoneDebug",
        variants = listOf("typeoneModeoneDebug", "typeoneModetwoDebug"),
        buildTypes = listOf(TestAndroidBuildType("debug")),
      )

    fun runVariantDiscovery(nonAndroidModuleHasKmp: Boolean): Map<String, String> {
      val appParams = createMocksForProject(appSetup)
      val libParams = createMocksForProject(androidLibSetup)
      val preAgp9ModelVersions =
        ModelVersions(agp = AgpVersion.parse("8.13.0"), modelVersion = ModelVersion(17, 0), minimumModelConsumer = null)
      whenever(appParams.ideAndroidProject.projectType).thenReturn(IdeAndroidProjectType.PROJECT_TYPE_APP)
      whenever(libParams.ideAndroidProject.projectType).thenReturn(IdeAndroidProjectType.PROJECT_TYPE_LIBRARY)
      whenever(appParams.ideAndroidProject.multiVariantData).thenReturn(Mockito.mock(IdeMultiVariantDataImpl::class.java))
      whenever(libParams.ideAndroidProject.multiVariantData).thenReturn(Mockito.mock(IdeMultiVariantDataImpl::class.java))
      whenever(appParams.ideAndroidProject.flavorDimensions).thenReturn(emptyList())
      whenever(libParams.ideAndroidProject.flavorDimensions).thenReturn(listOf("type", "mode"))

      val buildPathMap = mapOf(":" to BuildId(rootDir))
      val variantFetcher: IdeVariantFetcher = { _, _, _, config ->
        ModelResult.create {
          val mainArtifact = Mockito.mock(IdeAndroidArtifactCoreImpl::class.java)
          whenever(mainArtifact.unresolvedDependencies).thenReturn(emptyList())
          whenever(mainArtifact.compileClasspathCore).thenReturn(IdeDependenciesCoreDirect(emptyList()))
          val ideVariant = Mockito.mock(IdeVariantCoreImpl::class.java)
          whenever(ideVariant.name).thenReturn(config.variant)
          whenever(ideVariant.mainArtifact).thenReturn(mainArtifact)
          whenever(ideVariant.deviceTestArtifacts).thenReturn(emptyList())
          whenever(ideVariant.testFixturesArtifact).thenReturn(null)
          whenever(ideVariant.hostTestArtifacts).thenReturn(emptyList())
          IdeVariantWithPostProcessor(ideVariant)
        }
      }

      val appModule =
        AndroidModule.V2(
          modelVersions = preAgp9ModelVersions,
          buildPathMap = buildPathMap,
          gradleProject = appParams.basicGradleProject,
          androidProject = appParams.ideAndroidProject,
          allVariantNames = appSetup.variants.toSet(),
          defaultVariantName = appSetup.defaultVariant,
          variantFetcher = variantFetcher,
          androidVariantResolver = Mockito.mock(AndroidVariantResolver::class.java),
          nativeModule = null,
          legacyAndroidGradlePluginProperties = appParams.legacyAndroidGradlePluginPropertiesImpl,
          basicAndroidProject = appParams.basicAndroidProject,
          androidProjectV2 = appParams.androidProject,
          androidDsl = appParams.androidDsl,
          declaredDependencies = appParams.declaredDependencies,
          hasKotlinMultiPlatform = false,
        )
      val androidLibModule =
        AndroidModule.V2(
          modelVersions = preAgp9ModelVersions,
          buildPathMap = buildPathMap,
          gradleProject = libParams.basicGradleProject,
          androidProject = libParams.ideAndroidProject,
          allVariantNames = androidLibSetup.variants.toSet(),
          defaultVariantName = androidLibSetup.defaultVariant,
          variantFetcher = variantFetcher,
          androidVariantResolver = Mockito.mock(AndroidVariantResolver::class.java),
          nativeModule = null,
          legacyAndroidGradlePluginProperties = libParams.legacyAndroidGradlePluginPropertiesImpl,
          basicAndroidProject = libParams.basicAndroidProject,
          androidProjectV2 = libParams.androidProject,
          androidDsl = libParams.androidDsl,
          declaredDependencies = libParams.declaredDependencies,
          hasKotlinMultiPlatform = false,
        )

      val kmpGradleProject = Mockito.mock(BasicGradleProject::class.java)
      val kmpProjectId = Mockito.mock(ProjectIdentifier::class.java)
      val buildId = Mockito.mock(BuildIdentifier::class.java)
      whenever(buildId.rootDir).thenReturn(rootDir)
      whenever(kmpProjectId.buildIdentifier).thenReturn(buildId)
      whenever(kmpProjectId.projectPath).thenReturn(":kmpFirstLib")
      whenever(kmpGradleProject.path).thenReturn(":kmpFirstLib")
      whenever(kmpGradleProject.projectIdentifier).thenReturn(kmpProjectId)

      val kmpPluginModel = Mockito.mock(GradlePluginModel::class.java)
      whenever(kmpPluginModel.hasKotlinMultiPlatform()).thenReturn(nonAndroidModuleHasKmp)

      val libProjectInfo = Mockito.mock(ProjectInfo::class.java)
      whenever(libProjectInfo.projectPath).thenReturn(":androidLib")
      whenever(libProjectInfo.buildId).thenReturn(":")
      val appProjectGraph = Mockito.mock(ProjectGraph::class.java)
      whenever(appProjectGraph.resolvedVariantsWithProjectInfo).thenReturn(mapOf(libProjectInfo to "typeoneModetwoDebug"))

      val models =
        mapOf<Pair<Model, Class<*>>, Any?>(
          (kmpGradleProject to GradlePluginModel::class.java) to kmpPluginModel,
          (appParams.basicGradleProject to ProjectGraph::class.java) to appProjectGraph,
        )
      val controller =
        Proxy.newProxyInstance(BuildController::class.java.classLoader, arrayOf(BuildController::class.java)) { proxy, method, args ->
          when (method.name) {
            "run" -> {
              @Suppress("UNCHECKED_CAST") val actions = args[0] as Collection<BuildAction<Any?>>
              actions.map { it.execute(proxy as BuildController) }
            }
            "findModel" -> {
              val target = args[0] as Model
              val modelType = args[1] as Class<*>
              if (args.size == 4) {
                val paramType = args[2] as Class<*>
                @Suppress("UNCHECKED_CAST") val action = args[3] as Action<Any>
                action.execute(Mockito.mock(paramType))
              }
              models[target to modelType]
            }
            else -> throw UnsupportedOperationException("Unexpected BuildController call: ${method.name}")
          }
        } as BuildController

      val flags =
        GradleSyncStudioFlags(
          modelConsumerVersion = ModelConsumerVersion(1, 0, "test"),
          studioLatestKnownAgpVersion = "9.0.0",
          studioFlagParallelSyncEnabled = false,
          studioFlagParallelSyncPrefetchVariantsEnabled = false,
          studioFlagUseV2BuilderModels = true,
          studioFlagDisableForcedUpgrades = false,
          studioFlagSyncStatsOutputDirectory = "",
          studioHprofOutputDirectory = "",
          studioHeapAnalysisOutputDirectory = "",
          studioHeapAnalysisLightweightMode = false,
          studioFlagMultiVariantAdditionalArtifactSupport = false,
          studioFlagSkipRuntimeClasspathForLibraries = false,
          studioFlagBuildRuntimeClasspathForLibraryUnitTests = false,
          studioFlagBuildRuntimeClasspathForLibraryScreenshotTests = false,
          studioFlagSupportFutureAgpVersions = false,
          studioFlagFetchKotlinModelsInParallel = false,
          studioFlagUsedPhasedSyncVariantResolution = true,
        )
      val discoverySyncOptions =
        SingleVariantSyncActionOptions(
          flags = flags,
          syncTestMode = SyncTestMode.PRODUCTION,
          selectedVariants = SelectedVariants(emptyMap()),
          switchVariantRequest = null,
          additionalClassifierArtifactsAction = AdditionalClassifierArtifactsActionOptions(emptyList()),
        )
      val gradleBuild = Mockito.mock(GradleBuild::class.java)
      val buildInfo =
        BuildInfo(
          listOf(gradleBuild),
          IdeCompositeBuildMapImpl(builds = listOf(IdeBuildImpl(":", rootDir)), gradleSupportsDirectTaskInvocation = true),
          BuildFolderPaths(),
        )
      val internedModels = InternedModels(rootDir)
      val actionRunner = SyncActionRunner.create(controller, SyncCounters(), parallelActionsSupported = false)
      val nonAndroidModule =
        actionRunner
          .runActions(listOf(BasicNonAndroidIncompleteGradleModule(kmpGradleProject, ":").getGradleModuleAction(internedModels, buildInfo)))
          .single()

      val allModules: List<GradleModule> = listOf(appModule, nonAndroidModule, androidLibModule)
      val androidModulesById = allModules.filterIsInstance<AndroidModule>().associateBy { it.id }
      val byProjectPath =
        androidModulesById.values.associateBy {
          BuildId(it.gradleProject.projectIdentifier.buildIdentifier.rootDir) to it.gradleProject.path
        }

      VariantDiscovery(
          actionRunner = actionRunner,
          androidModulesById = androidModulesById,
          syncOptions = discoverySyncOptions,
          buildInfo = buildInfo,
          internedModels = internedModels,
          androidProjectPathResolver = { bId, path -> byProjectPath[bId to path] },
          javaModules = allModules.filterIsInstance<JavaModule>(),
        )
        .discoverVariantsAndSync(shouldUseProjectGraph = true)

      return androidModulesById.values.associate { it.gradleProject.path to it.syncedVariant!!.name }
    }

    // With a KMP non-Android module in the build on AGP < 9.0, VariantDiscovery falls back to ProjectGraph traversal.
    assertThat(runVariantDiscovery(nonAndroidModuleHasKmp = true)).containsExactly(":app", "debug", ":androidLib", "typeoneModetwoDebug")

    // Without KMP in the build, VariantDiscovery uses the new resolution path (where :androidLib has no Android consumers).
    assertThat(runVariantDiscovery(nonAndroidModuleHasKmp = false)).containsExactly(":app", "debug", ":androidLib", "typeoneModeoneDebug")
  }

  @Test
  fun `standalone KMP Android library matches single buildType and single flavor without ambiguity`() {
    val androidProjects =
      listOf(
        ProjectSetup(
          moduleId = ":androidLib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "onlytypeCustom",
          variants = listOf("onlytypeCustom"),
          buildTypes = listOf(TestAndroidBuildType("custom")),
          productFlavors = listOf(TestProductFlavor("onlytype", "type")),
        )
      )
    val kmpProjects =
      listOf(
        KmpProjectSetup(
          moduleId = ":kmpLib",
          dependenciesToConfigurations = mapOf(":androidLib" to setOf("androidMainImplementation")),
          selectBuildTypeFrom = listOf("release"),
          productFlavorSelection = mapOf("type" to listOf("nonexistent")),
        )
      )

    val selectedVariants = sortProjectsAndGetSelectedVariants(androidProjects, kmpProjects)
    assertThat(selectedVariants).containsExactly(":androidLib", "onlytypeCustom")
  }

  @Test
  fun `standalone KMP Android library propagates localDependencySelection across multi-hop Android libraries`() {
    val androidProjects =
      listOf(
        ProjectSetup(
          moduleId = ":androidLib1",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = listOf(":androidLib2"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":androidLib2",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "onlytypeRelease",
          variants = listOf("onlytypeStaging", "onlytypeRelease"),
          buildTypes = listOf(TestAndroidBuildType("staging"), TestAndroidBuildType("release")),
          productFlavors = listOf(TestProductFlavor("onlytype", "type")),
        ),
      )
    val kmpProjects =
      listOf(
        KmpProjectSetup(
          moduleId = ":kmpLib",
          dependenciesToConfigurations = mapOf(":androidLib1" to setOf("androidMainImplementation")),
          selectBuildTypeFrom = listOf("staging", "release"),
          productFlavorSelection = mapOf("type" to listOf("nonexistent")),
        )
      )

    // :androidLib1 falls back to release, while :androidLib2 still resolves against :kmpLib's selectBuildTypeFrom (staging)
    // and keeps KMP single-flavor matching (onlytype) instead of inheriting :androidLib1's release variant.
    val selectedVariants = sortProjectsAndGetSelectedVariants(androidProjects, kmpProjects)
    assertThat(selectedVariants).containsExactly(":androidLib1", "release", ":androidLib2", "onlytypeStaging")
  }

  @Test
  fun `intermediate KMP Android library does not leak localDependencySelection when upstream app is consumer`() {
    val androidProjects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":kmpLib"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          // :app specifies "type" -> "typeone" but does not specify "mode".
          missingDimensionStrategy = mapOf("type" to listOf("typeone")),
        ),
        ProjectSetup(
          moduleId = ":androidLib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "typetwoModeoneRelease",
          variants =
            listOf(
              "typeoneModeoneDebug",
              "typeoneModetwoDebug",
              "typetwoModeoneDebug",
              "typetwoModetwoDebug",
              "typetwoModeoneRelease",
            ),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors =
            listOf(
              TestProductFlavor("typeone", "type"),
              TestProductFlavor("typetwo", "type"),
              TestProductFlavor("modeone", "mode"),
              TestProductFlavor("modetwo", "mode"),
            ),
        ),
      )
    val kmpProjects =
      listOf(
        KmpProjectSetup(
          moduleId = ":kmpLib",
          dependenciesToConfigurations = mapOf(":androidLib" to setOf("androidMainApi")),
          selectBuildTypeFrom = listOf("release"),
          // :kmpLib defines localDependencySelection for both "type" and "mode", but when :app is the upstream consumer,
          // Gradle resolves :app's classpath using only :app's attributes/strategies (not :kmpLib's localDependencySelection).
          productFlavorSelection = mapOf("type" to listOf("typetwo"), "mode" to listOf("modetwo")),
        )
      )

    val exception = assertFailsWith<IllegalStateException> { sortProjectsAndGetSelectedVariants(androidProjects, kmpProjects) }
    assertThat(exception)
      .hasMessageThat()
      .contains(
        "Variant Conflict: Unresolved variant \"debug\".\nCause: Could not resolve ProductFlavors ambiguity for project: :androidLib."
      )
  }

  @Test
  fun `KMP Android library participates in cross-build composite variant propagation`() {
    val rootDir = File("/root")
    val includedKmpDir = File("/includedKmp")
    val includedLibDir = File("/includedLib")

    val androidProjects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          buildRootDir = rootDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = emptyList(),
          externalDependencies = mapOf("implementation" to listOf(CoordinatesImpl("com.included", "kmp-lib", "1.0"))),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.root", "app", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":androidLib",
          buildRootDir = includedLibDir,
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.included.lib", "android-lib", "1.0"),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )
    val kmpProjects =
      listOf(
        KmpProjectSetup(
          moduleId = ":kmpLib",
          buildRootDir = includedKmpDir,
          externalDependencies = mapOf("androidMainApi" to listOf(CoordinatesImpl("com.included.lib", "android-lib", "1.0"))),
          mavenCoordinates = ProjectMavenCoordinatesImpl("com.included", "kmp-lib", "1.0"),
          selectBuildTypeFrom = listOf("debug"),
        )
      )

    setCompositeSwitchVariantRequest(rootDir, ":app", "release")
    val (selectedVariants, _) = sortCompositeProjectsAndGetSelectedVariants(androidProjects, kmpProjects)

    assertThat(selectedVariants)
      .containsExactly(
        Modules.createUniqueModuleId(rootDir, ":app"),
        "release",
        Modules.createUniqueModuleId(includedLibDir, ":androidLib"),
        "release",
      )
  }

  @Test
  fun `productFlavor matchingFallbacks filters by flavor dimension`() {
    // Producer :lib has two dimensions:
    // - "tier": free, paid
    // - "env": staging, prod
    // Consumer :app has flavor "custom" in "tier" with matchingFallbacks = ["staging", "paid"].
    // "staging" belongs to "env", not "tier", so resolving "tier" must skip "staging" and match "paid".
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":lib"),
          defaultVariant = "customStagingDebug",
          variants = listOf("customStagingDebug", "customProdDebug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors =
            listOf(
              TestProductFlavor("custom", "tier", matchingFallbacks = listOf("staging", "paid")),
              TestProductFlavor("staging", "env"),
              TestProductFlavor("prod", "env"),
            ),
        ),
        ProjectSetup(
          moduleId = ":lib",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "freeStagingDebug",
          variants = listOf("freeStagingDebug", "paidStagingDebug", "freeProdDebug", "paidProdDebug"),
          buildTypes = listOf(TestAndroidBuildType("debug")),
          productFlavors =
            listOf(
              TestProductFlavor("free", "tier"),
              TestProductFlavor("paid", "tier"),
              TestProductFlavor("staging", "env"),
              TestProductFlavor("prod", "env"),
            ),
        ),
      )

    setSwitchVariantRequest(":app", "customStagingDebug")
    val stagingSelected = sortProjectsAndGetSelectedVariants(projects)
    assertThat(stagingSelected[":lib"]).isEqualTo("paidStagingDebug")

    setSwitchVariantRequest(":app", "customProdDebug")
    val prodSelected = sortProjectsAndGetSelectedVariants(projects)
    assertThat(prodSelected[":lib"]).isEqualTo("paidProdDebug")
  }

  @Test
  fun `variant-specific and multi-flavor configurations propagate variant requirements`() {
    val projects =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":libVariant", ":libMultiFlavor", ":libOtherVariant"),
          dependenciesToConfigurations =
            mapOf(
              ":libVariant" to setOf("freeStagingReleaseImplementation"),
              ":libMultiFlavor" to setOf("freeStagingImplementation"),
              ":libOtherVariant" to setOf("paidStagingReleaseImplementation"),
            ),
          defaultVariant = "freeStagingDebug",
          variants = listOf("freeStagingDebug", "freeStagingRelease", "paidStagingRelease"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors =
            listOf(
              TestProductFlavor("free", "tier"),
              TestProductFlavor("paid", "tier"),
              TestProductFlavor("staging", "env"),
            ),
          variantConfigs =
            mapOf(
              "freeStagingRelease" to setOf("implementation"),
              "paidStagingRelease" to setOf("implementation"),
            ),
          multiFlavorConfigs =
            mapOf(
              "freeStagingDebug" to ("freeStaging" to setOf("implementation")),
              "freeStagingRelease" to ("freeStaging" to setOf("implementation")),
            ),
        ),
        ProjectSetup(
          moduleId = ":libVariant",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":libMultiFlavor",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":libOtherVariant",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    setSwitchVariantRequest(":app", "freeStagingRelease")
    val selected = sortProjectsAndGetSelectedVariants(projects)
    assertThat(selected[":libVariant"]).isEqualTo("release")
    assertThat(selected[":libMultiFlavor"]).isEqualTo("release")
    assertThat(selected[":libOtherVariant"]).isEqualTo("debug")
  }

  @Test
  fun `compileOnly and compileOnlyApi configurations propagate variant requirements on new and legacy AGP`() {
    fun buildProjects(useLegacyAgp: Boolean) =
      listOf(
        ProjectSetup(
          moduleId = ":app",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
          dependencies = listOf(":libCompileOnly", ":libCompileOnlyApi", ":libVariantCompileOnly"),
          dependenciesToConfigurations =
            mapOf(
              ":libCompileOnly" to setOf("compileOnly"),
              ":libCompileOnlyApi" to setOf("compileOnlyApi"),
              ":libVariantCompileOnly" to setOf("freeReleaseCompileOnly"),
            ),
          defaultVariant = "freeDebug",
          variants = listOf("freeDebug", "freeRelease"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          productFlavors = listOf(TestProductFlavor("free", "tier")),
          mainConfigs = setOf("implementation", "compileOnly", "compileOnlyApi"),
          variantConfigs = mapOf("freeRelease" to setOf("compileOnly")),
          useLegacyAgpConfigNames = useLegacyAgp,
        ),
        ProjectSetup(
          moduleId = ":libCompileOnly",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":libCompileOnlyApi",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
        ProjectSetup(
          moduleId = ":libVariantCompileOnly",
          projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
          dependencies = emptyList(),
          defaultVariant = "debug",
          variants = listOf("debug", "release"),
          buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
        ),
      )

    setSwitchVariantRequest(":app", "freeRelease")
    for (useLegacyAgp in listOf(false, true)) {
      val selected = sortProjectsAndGetSelectedVariants(buildProjects(useLegacyAgp))
      assertThat(selected[":libCompileOnly"]).isEqualTo("release")
      assertThat(selected[":libCompileOnlyApi"]).isEqualTo("release")
      assertThat(selected[":libVariantCompileOnly"]).isEqualTo("release")
    }
  }

  private fun setSwitchVariantRequest(moduleId: String, variantName: String) {
    whenever(switchVariantRequest.moduleId).thenReturn(":" + moduleId)
    whenever(switchVariantRequest.variantName).thenReturn(variantName)
  }

  private fun setCompositeSwitchVariantRequest(buildRootDir: File, projectPath: String, variantName: String) {
    whenever(switchVariantRequest.moduleId).thenReturn(Modules.createUniqueModuleId(buildRootDir, projectPath))
    whenever(switchVariantRequest.variantName).thenReturn(variantName)
  }

  private fun sortCompositeProjectsAndGetSelectedVariants(
    projectsSetups: List<ProjectSetup>,
    kmpProjectsSetups: List<KmpProjectSetup> = emptyList(),
    includedBuildSubstitutions: Map<BuildId, IncludedBuildSubstitutions> = emptyMap(),
  ): Pair<Map<String, String>, ModelProviderCachedData> {
    val projectDataList = projectsSetups.map { projectSetup ->
      val projectParamsMock = createMocksForProject(projectSetup)
      val androidProjectData =
        AndroidProjectData(
          versions = Mockito.mock(Versions::class.java),
          modelVersions = projectParamsMock.modelVersions,
          basicAndroidProject = projectParamsMock.basicAndroidProject,
          androidProject = projectParamsMock.androidProject,
          androidDsl = projectParamsMock.androidDsl,
          declaredDependencies = projectParamsMock.declaredDependencies,
          gradlePluginModel = Mockito.mock(GradlePluginModel::class.java),
          gradleTaskModel = Mockito.mock(GradleTaskModel::class.java),
          ideAndroidProject =
            Mockito.mock(IdeAndroidProjectImpl::class.java).apply { whenever(projectType).thenReturn(projectSetup.projectType) },
          selectedVariantName =
            switchVariantRequest.takeIf { it.moduleId == projectParamsMock.basicGradleProject.moduleId() }?.variantName
              ?: projectSetup.defaultVariant,
          shouldSkipRuntimeClassPathForLibraries = false,
          legacyAndroidGradlePluginProperties = projectParamsMock.legacyAndroidGradlePluginPropertiesImpl,
          mavenCoordinates = projectSetup.mavenCoordinates,
        )
      projectParamsMock.basicGradleProject to androidProjectData
    }
    val kmpProjectDataList = kmpProjectsSetups.map { createMocksForKmpProject(it) }

    val cachedModels = ModelProviderCachedData()
    val variantsResolutionIssues = mutableMapOf<BasicGradleProject, Throwable>()
    setupProjectsVariantsAndConsume(
      projectDataList,
      syncOptions,
      modelConsumer,
      cachedModels,
      variantsResolutionIssues,
      kmpProjectDataList,
      includedBuildSubstitutions,
    )

    variantsResolutionIssues.values.firstOrNull()?.let { throw it }

    return projectDataList.associate { it.first.moduleId() to it.second.selectedVariantName } to cachedModels
  }

  private fun verifyThatSwitchingAppVariantMatchesEachProjectAccordingToItsAttributes(projects: List<ProjectSetup>) {
    setSwitchVariantRequest(":app", "freeRelease") // Switch App variant.
    // Request free productFlavor for app, which should propagate to lib that doesn't have any productFlavors, and lib2 by using the correct
    // matchingFallbacks.

    val selectedVariants = sortProjectsAndGetSelectedVariants(projects)

    assertThat(selectedVariants[":app"]).isEqualTo("freeRelease")
    assertThat(selectedVariants[":lib"]).isEqualTo("release")
    assertThat(selectedVariants[":lib2"]).isEqualTo("demoRelease") // Check transitive propagation to lib2
    assertThat(selectedVariants[":lib3"]).isEqualTo("memberRelease") // Check transitive propagation to lib3

    setSwitchVariantRequest(":app", "paidQa") // Requesting 'qa' for app
    val changedVariants = sortProjectsAndGetSelectedVariants(projects)

    assertThat(changedVariants[":app"]).isEqualTo("paidQa")
    // we propagate to blob for lib, which is the first in the list of matchingFallback
    assertThat(changedVariants[":lib"]).isEqualTo("blob")
    // We propagate to release buildType, which is the second in the list, but the only match for lib2.
    assertThat(changedVariants[":lib2"]).isEqualTo("memberRelease")
    assertThat(changedVariants[":lib3"]).isEqualTo("memberBlob")
  }

  private fun verifyThatLib2ResolutionFailsWhenSwitchingProjectDoesNotSpecifyStrategiesToUse(projects: List<ProjectSetup>) {
    // Check that propagation from lib to lib2 also works by failing to resolve lib2 due to ambiguity.
    setSwitchVariantRequest(":lib", "release")

    val exception = assertFailsWith(Exception::class) { sortProjectsAndGetSelectedVariants(projects) }
    assertThat(exception)
      .hasMessageThat()
      .contains(
        "Variant Conflict: Unresolved variant \"release\".\n" + "Cause: Could not resolve ProductFlavors ambiguity for project: :lib2."
      )
  }

  @Test
  fun `VariantDiscovery with new resolution collects variant resolution issues`() {
    val modules =
      listOf(
          ProjectSetup(
            moduleId = ":app",
            projectType = IdeAndroidProjectType.PROJECT_TYPE_APP,
            dependencies = listOf(":lib"),
            defaultVariant = "release",
            variants = listOf("debug", "release"),
            buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
          ),
          ProjectSetup(
            moduleId = ":lib",
            projectType = IdeAndroidProjectType.PROJECT_TYPE_LIBRARY,
            dependencies = emptyList(),
            defaultVariant = "freeDebug",
            variants = listOf("freeDebug", "paidDebug", "freeRelease", "paidRelease"),
            buildTypes = listOf(TestAndroidBuildType("debug"), TestAndroidBuildType("release")),
            productFlavors = listOf(TestProductFlavor("free", "tier"), TestProductFlavor("paid", "tier")),
          ),
        )
        .map { setup ->
          val mocks = createMocksForProject(setup)
          whenever(mocks.ideAndroidProject.projectType).thenReturn(setup.projectType)
          AndroidModule.V2(
            modelVersions = mocks.modelVersions,
            buildPathMap = mapOf(":" to BuildId(File(""))),
            gradleProject = mocks.basicGradleProject,
            androidProject = mocks.ideAndroidProject,
            allVariantNames = setup.variants.toSet(),
            defaultVariantName = setup.defaultVariant,
            variantFetcher = { _, _, _, config ->
              val variant =
                Mockito.mock(IdeVariantCoreImpl::class.java).apply {
                  whenever(name).thenReturn(config.variant)
                  whenever(mainArtifact).thenReturn(Mockito.mock(IdeAndroidArtifactCoreImpl::class.java))
                }
              ModelResult.create { IdeVariantWithPostProcessor(variant) }
            },
            androidVariantResolver = AndroidVariantResolver.NONE,
            nativeModule = null,
            legacyAndroidGradlePluginProperties = mocks.legacyAndroidGradlePluginPropertiesImpl,
            basicAndroidProject = mocks.basicAndroidProject,
            androidProjectV2 = mocks.androidProject,
            androidDsl = mocks.androidDsl,
            declaredDependencies = mocks.declaredDependencies,
          )
        }
    val (appModule, libModule) = modules

    val flags =
      Mockito.mock(GradleSyncStudioFlags::class.java).apply {
        whenever(studioFlagUsedPhasedSyncVariantResolution).thenReturn(true)
      }
    whenever(syncOptions.flags).thenReturn(flags)
    whenever(syncOptions.selectedVariants).thenReturn(SelectedVariants(emptyMap()))
    whenever(syncOptions.switchVariantRequest).thenReturn(null)

    val agpIssue = Mockito.mock(SyncIssue::class.java).apply { whenever(message).thenReturn("AGP sync issue") }
    val libSyncIssues = Mockito.mock(ProjectSyncIssues::class.java).apply { whenever(syncIssues).thenReturn(listOf(agpIssue)) }
    val controller =
      Mockito.mock(BuildController::class.java).apply {
        whenever(findModel(libModule.gradleProject, ProjectSyncIssues::class.java)).thenReturn(libSyncIssues)
      }
    val buildInfo = Mockito.mock(BuildInfo::class.java).apply { whenever(buildIdMap).thenReturn(mapOf(BuildId(File("")) to ":")) }
    val actionRunner = SyncActionRunner.create(controller, SyncCounters(), parallelActionsSupported = false)

    VariantDiscovery(
        actionRunner,
        modules.associateBy { it.id },
        syncOptions,
        buildInfo,
        InternedModels(File("")),
        androidProjectPathResolver = { _, _ -> null },
      )
      .discoverVariantsAndSync(shouldUseProjectGraph = false)
    actionRunner.runActions(modules.mapNotNull { it.getFetchSyncIssuesAction() })

    assertThat(appModule.projectSyncIssues).isEmpty()
    assertThat(libModule.projectSyncIssues).hasSize(2)
    assertThat(libModule.projectSyncIssues[0].message).isEqualTo("AGP sync issue")
    assertThat(libModule.projectSyncIssues[1].severity).isEqualTo(IdeSyncIssue.SEVERITY_WARNING)
    assertThat(libModule.projectSyncIssues[1].message).contains("Could not resolve ProductFlavors ambiguity for project: :lib.")
  }

  private fun sortProjectsAndGetSelectedVariants(
    projectsSetups: List<ProjectSetup>,
    kmpProjectsSetups: List<KmpProjectSetup> = emptyList(),
  ): Map<String, String> {
    val projectDataList = projectsSetups.map { projectSetup ->
      val projectParamsMock = createMocksForProject(projectSetup)
      val androidProjectData =
        AndroidProjectData(
          versions = Mockito.mock(Versions::class.java),
          modelVersions = projectParamsMock.modelVersions,
          basicAndroidProject = projectParamsMock.basicAndroidProject,
          androidProject = projectParamsMock.androidProject,
          androidDsl = projectParamsMock.androidDsl,
          declaredDependencies = projectParamsMock.declaredDependencies,
          gradlePluginModel = Mockito.mock(GradlePluginModel::class.java),
          gradleTaskModel = Mockito.mock(GradleTaskModel::class.java),
          ideAndroidProject =
            Mockito.mock(IdeAndroidProjectImpl::class.java).apply { whenever(projectType).thenReturn(projectSetup.projectType) },
          selectedVariantName =
            switchVariantRequest.takeIf { it.moduleId == projectParamsMock.basicGradleProject.moduleId() }?.variantName
              ?: projectSetup.defaultVariant,
          shouldSkipRuntimeClassPathForLibraries = false,
          legacyAndroidGradlePluginProperties = projectParamsMock.legacyAndroidGradlePluginPropertiesImpl,
        )
      projectParamsMock.basicGradleProject to androidProjectData
    }
    val kmpProjectDataList = kmpProjectsSetups.map { createMocksForKmpProject(it) }

    val cachedModels = ModelProviderCachedData()

    val variantsResolutionIssues = mutableMapOf<BasicGradleProject, Throwable>()
    setupProjectsVariantsAndConsume(projectDataList, syncOptions, modelConsumer, cachedModels, variantsResolutionIssues, kmpProjectDataList)

    // Re-throw any captured issues so that assertFailsWith works correctly.
    variantsResolutionIssues.values.firstOrNull()?.let { throw it }

    return projectDataList.associate { it.first.path to it.second.selectedVariantName }
  }

  private fun createMocksForKmpProject(project: KmpProjectSetup): Pair<BasicGradleProject, KmpAndroidProjectData> {
    val gradleProject = Mockito.mock(BasicGradleProject::class.java)
    val projectIdentifier = Mockito.mock(ProjectIdentifier::class.java)
    val buildIdentifier = Mockito.mock(BuildIdentifier::class.java)
    val declaredDependencies = Mockito.mock(DeclaredDependencies::class.java)
    val dependencySelection = Mockito.mock(KotlinMultiplatformAndroidDependencySelection::class.java)

    whenever(gradleProject.path).thenReturn(project.moduleId)
    whenever(gradleProject.projectIdentifier).thenReturn(projectIdentifier)
    whenever(projectIdentifier.buildIdentifier).thenReturn(buildIdentifier)
    whenever(projectIdentifier.projectPath).thenReturn(project.moduleId)
    whenever(buildIdentifier.rootDir).thenReturn(project.buildRootDir)
    whenever(declaredDependencies.allOutgoingProjectsDependenciesToConfigurations).thenReturn(project.dependenciesToConfigurations)
    whenever(declaredDependencies.allOutgoingExternalModuleDependencies).thenReturn(project.externalDependencies)
    whenever(dependencySelection.selectBuildTypeFrom).thenReturn(project.selectBuildTypeFrom)
    whenever(dependencySelection.productFlavorSelection).thenReturn(project.productFlavorSelection)

    return gradleProject to KmpAndroidProjectData(dependencySelection, declaredDependencies, project.mavenCoordinates)
  }

  private fun createMocksForProject(project: ProjectSetup): Parameters {
    val gradleProject = Mockito.mock(BasicGradleProject::class.java)
    val projectIdentifier = Mockito.mock(ProjectIdentifier::class.java)
    val buildIdentifier = Mockito.mock(BuildIdentifier::class.java)
    val basicAndroidProject = Mockito.mock(BasicAndroidProject::class.java)
    val androidProject = Mockito.mock(AndroidProject::class.java)
    val ideAndroidProject = Mockito.mock(IdeAndroidProjectImpl::class.java)
    val androidDsl = Mockito.mock(AndroidDsl::class.java)
    val declaredDependencies = Mockito.mock(DeclaredDependencies::class.java)
    val modelVersions =
      if (project.useLegacyAgpConfigNames) {
        ModelVersions(agp = AgpVersion.parse("8.13.0"), modelVersion = ModelVersion(23, 0), minimumModelConsumer = null)
      } else {
        ModelVersions(agp = AgpVersion.parse("9.0.0"), modelVersion = ModelVersion(24, 0), minimumModelConsumer = null)
      }
    val legacySourceProviderConfigs = mutableMapOf<String, Map<String, String?>>()

    fun registerProviderConfigs(provider: SourceProvider, providerName: String, prefix: String, configs: Set<String>) {
      whenever(provider.name).thenReturn(providerName)
      fun configName(baseName: String): String =
        if (prefix.isEmpty()) baseName else prefix + baseName.replaceFirstChar { it.uppercaseChar() }

      val legacyMap = mutableMapOf<String, String?>()
      if (configs.contains("implementation")) {
        val name = configName("implementation")
        if (project.useLegacyAgpConfigNames) legacyMap["implementationConfigurationName"] = name
        else whenever(provider.implementationConfigurationName).thenReturn(name)
      }
      if (configs.contains("api")) {
        val name = configName("api")
        if (project.useLegacyAgpConfigNames) legacyMap["apiConfigurationName"] = name
        else whenever(provider.apiConfigurationName).thenReturn(name)
      }
      if (configs.contains("compileOnly")) {
        val name = configName("compileOnly")
        if (project.useLegacyAgpConfigNames) legacyMap["compileOnlyConfigurationName"] = name
        else whenever(provider.compileOnlyConfigurationName).thenReturn(name)
      }
      if (configs.contains("compileOnlyApi")) {
        val name = configName("compileOnlyApi")
        if (project.useLegacyAgpConfigNames) legacyMap["compileOnlyApiConfigurationName"] = name
        else whenever(provider.compileOnlyApiConfigurationName).thenReturn(name)
      }
      if (configs.contains("annotationProcessor")) {
        val name = configName("annotationProcessor")
        if (project.useLegacyAgpConfigNames) legacyMap["annotationProcessorConfigurationName"] = name
        else whenever(provider.annotationProcessorConfigurationName).thenReturn(name)
      }
      if (configs.contains("kapt")) {
        val name = configName("kapt")
        if (project.useLegacyAgpConfigNames) legacyMap["kaptConfigurationName"] = name
        else whenever(provider.kaptConfigurationName).thenReturn(name)
      }
      if (project.useLegacyAgpConfigNames) {
        legacySourceProviderConfigs[providerName] = legacyMap
      }
    }

    val defaultConfig = Mockito.mock(ProductFlavor::class.java)
    whenever(androidDsl.defaultConfig).thenReturn(defaultConfig)
    whenever(defaultConfig.missingDimensionStrategy).thenReturn(project.missingDimensionStrategy)

    val variants =
      project.variants.map { variantName ->
        val variant = Mockito.mock(BasicVariant::class.java)
        whenever(variant.name).thenReturn(variantName)
        whenever(variant.buildType)
          .thenReturn(project.buildTypes.firstOrNull { variantName.lowercase().endsWith(it.name) }?.name ?: variantName)
        whenever(variant.productFlavors)
          .thenReturn(project.productFlavors.filter { variantName.lowercase().contains(it.name) }.map { it.name })
        val mainArtifact = Mockito.mock(BasicArtifact::class.java)
        val variantConfigKinds = project.variantConfigs[variantName].orEmpty()
        if (variantConfigKinds.isNotEmpty()) {
          val variantProvider = Mockito.mock(SourceProvider::class.java)
          registerProviderConfigs(variantProvider, variantName, variantName, variantConfigKinds)
          whenever(mainArtifact.variantSourceProvider).thenReturn(variantProvider)
        }
        project.multiFlavorConfigs[variantName]?.let { (multiFlavorName, multiFlavorKinds) ->
          val multiFlavorProvider = Mockito.mock(SourceProvider::class.java)
          registerProviderConfigs(multiFlavorProvider, multiFlavorName, multiFlavorName, multiFlavorKinds)
          whenever(mainArtifact.multiFlavorSourceProvider).thenReturn(multiFlavorProvider)
        }
        whenever(variant.mainArtifact).thenReturn(mainArtifact)
        variant
      }

    val androidProjectVariants =
      project.variants.map { variantName ->
        val variant = Mockito.mock(Variant::class.java)
        if (project.testedTargetProject != null) {
          val ttv = Mockito.mock(TestedTargetVariant::class.java)
          whenever(ttv.targetProjectPath).thenReturn(project.testedTargetProject)
          whenever(variant.testedTargetVariant).thenReturn(ttv)
        }
        variant
      }
    whenever(androidProject.variants).thenReturn(androidProjectVariants)

    val coreIdeVariants =
      project.variants.map { variantName ->
        val variant = Mockito.mock(IdeVariantCoreImpl::class.java)
        whenever(variant.name).thenReturn(variantName)
        variant
      }
    whenever(ideAndroidProject.coreVariants).thenReturn(coreIdeVariants)

    val buildTypes =
      project.buildTypes.map { testBuildType ->
        val buildType = Mockito.mock(BuildType::class.java)
        whenever(buildType.name).thenReturn(testBuildType.name)
        whenever(buildType.matchingFallbacks).thenReturn(testBuildType.matchingFallbacks)
        buildType
      }

    val dimensions = mutableListOf<String>()
    val productFlavors =
      project.productFlavors.map { testProductFlavor ->
        testProductFlavor.dimension?.let { dimensions.add(it) }
        val flavor = Mockito.mock(ProductFlavor::class.java)
        whenever(flavor.name).thenReturn(testProductFlavor.name)
        whenever(flavor.dimension).thenReturn(testProductFlavor.dimension)
        whenever(flavor.matchingFallbacks).thenReturn(testProductFlavor.matchingFallbacks)
        whenever(flavor.missingDimensionStrategy).thenReturn(testProductFlavor.missingDimensionStrategy)
        flavor
      }

    if (project.mainConfigs.isNotEmpty()) { // TODO: make tests use these
      val mainSourceSet = Mockito.mock(SourceSetContainer::class.java)
      val mainSourceProvider = Mockito.mock(SourceProvider::class.java)
      whenever(basicAndroidProject.mainSourceSet).thenReturn(mainSourceSet)
      whenever(mainSourceSet.sourceProvider).thenReturn(mainSourceProvider)
      registerProviderConfigs(mainSourceProvider, "main", "", project.mainConfigs)
    }

    if (project.buildTypeConfigs.isNotEmpty()) {
      val buildTypeSourceSets =
        project.buildTypes.map { testBuildType ->
          val container = Mockito.mock(SourceSetContainer::class.java)
          val provider = Mockito.mock(SourceProvider::class.java)
          whenever(container.sourceProvider).thenReturn(provider)
          val configs = project.buildTypeConfigs[testBuildType.name].orEmpty()
          registerProviderConfigs(provider, testBuildType.name, testBuildType.name, configs)
          container
        }
      whenever(basicAndroidProject.buildTypeSourceSets).thenReturn(buildTypeSourceSets)
    }

    if (project.productFlavorConfigs.isNotEmpty()) {
      val productFlavorSourceSets =
        project.productFlavors.map { testFlavor ->
          val container = Mockito.mock(SourceSetContainer::class.java)
          val provider = Mockito.mock(SourceProvider::class.java)
          whenever(container.sourceProvider).thenReturn(provider)
          val configs = project.productFlavorConfigs[testFlavor.name].orEmpty()
          registerProviderConfigs(provider, testFlavor.name, testFlavor.name, configs)
          container
        }
      whenever(basicAndroidProject.productFlavorSourceSets).thenReturn(productFlavorSourceSets)
    }

    val legacyAndroidGradlePluginPropertiesImpl =
      LegacyAndroidGradlePluginPropertiesImpl(
        emptyMap(),
        null,
        null,
        false,
        emptyList(),
        emptyMap(),
        emptyMap(),
        emptyMap(),
        emptyMap(),
        legacySourceProviderConfigs,
      )

    whenever(gradleProject.path).thenReturn(project.moduleId)
    whenever(gradleProject.projectIdentifier).thenReturn(projectIdentifier)
    whenever(projectIdentifier.buildIdentifier).thenReturn(buildIdentifier)
    whenever(projectIdentifier.projectPath).thenReturn(project.moduleId)
    whenever(buildIdentifier.rootDir).thenReturn(project.buildRootDir)
    whenever(basicAndroidProject.variants).thenReturn(variants)
    whenever(basicAndroidProject.projectType)
      .thenReturn(
        when (project.projectType) {
          IdeAndroidProjectType.PROJECT_TYPE_TEST -> ProjectType.TEST
          IdeAndroidProjectType.PROJECT_TYPE_DYNAMIC_FEATURE -> ProjectType.DYNAMIC_FEATURE
          IdeAndroidProjectType.PROJECT_TYPE_APP -> ProjectType.APPLICATION
          else -> ProjectType.LIBRARY
        }
      )
    whenever(androidDsl.buildTypes).thenReturn(buildTypes)
    whenever(androidDsl.productFlavors).thenReturn(productFlavors)
    whenever(androidDsl.flavorDimensions).thenReturn(dimensions)
    whenever(declaredDependencies.allOutgoingProjectsDependenciesToConfigurations)
      .thenReturn(project.dependenciesToConfigurations ?: project.dependencies.associateWith { setOf("implementation") })
    whenever(declaredDependencies.allOutgoingExternalModuleDependencies).thenReturn(project.externalDependencies)

    return Parameters(
      gradleProject,
      basicAndroidProject,
      androidProject,
      androidDsl,
      declaredDependencies,
      legacyAndroidGradlePluginPropertiesImpl,
      modelVersions,
      ideAndroidProject,
    )
  }

  private data class ProjectSetup(
    val moduleId: String,
    val projectType: IdeAndroidProjectType,
    val dependencies: List<String>,
    val defaultVariant: String,
    val variants: List<String>,
    val buildTypes: List<TestAndroidBuildType>,
    val productFlavors: List<TestProductFlavor> = emptyList(),
    val missingDimensionStrategy: Map<String, List<String>> = emptyMap(),
    val testedTargetProject: String? = null,
    val dependenciesToConfigurations: Map<String, Set<String>>? = null,
    val mainConfigs: Set<String> = setOf("implementation"),
    val buildTypeConfigs: Map<String, Set<String>> = emptyMap(),
    val productFlavorConfigs: Map<String, Set<String>> = emptyMap(),
    val variantConfigs: Map<String, Set<String>> = emptyMap(),
    val multiFlavorConfigs: Map<String, Pair<String, Set<String>>> = emptyMap(),
    val useLegacyAgpConfigNames: Boolean = false,
    val buildRootDir: File = File(""),
    val mavenCoordinates: ProjectMavenCoordinates? = null,
    val externalDependencies: Map<String, List<Coordinates>> = emptyMap(),
  )

  private data class TestAndroidBuildType(val name: String, val matchingFallbacks: List<String> = emptyList())

  private data class TestProductFlavor(
    val name: String,
    val dimension: String?,
    val matchingFallbacks: List<String> = emptyList(),
    val missingDimensionStrategy: Map<String, List<String>> = emptyMap(),
  )

  private data class KmpProjectSetup(
    val moduleId: String,
    val buildRootDir: File = File(""),
    val dependenciesToConfigurations: Map<String, Set<String>> = emptyMap(),
    val externalDependencies: Map<String, List<Coordinates>> = emptyMap(),
    val mavenCoordinates: ProjectMavenCoordinates? = null,
    val selectBuildTypeFrom: List<String> = listOf("release"),
    val productFlavorSelection: Map<String, List<String>> = emptyMap(),
  )

  private data class Parameters(
    val basicGradleProject: BasicGradleProject,
    val basicAndroidProject: BasicAndroidProject,
    val androidProject: AndroidProject,
    val androidDsl: AndroidDsl,
    val declaredDependencies: DeclaredDependencies,
    val legacyAndroidGradlePluginPropertiesImpl: LegacyAndroidGradlePluginPropertiesImpl,
    val modelVersions: ModelVersions,
    val ideAndroidProject: IdeAndroidProjectImpl,
  )
}
