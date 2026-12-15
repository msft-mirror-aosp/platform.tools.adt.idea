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

import com.android.SdkConstants
import com.android.ide.gradle.model.GradlePluginModel
import com.android.ide.gradle.model.builder.AndroidStudioToolingPlugin
import com.android.ide.gradle.model.builder.ExplicitDependencySubstitutionImpl
import com.android.ide.gradle.model.builder.IncludedBuildSubstitutions
import com.android.ide.gradle.model.builder.IncludedBuildSubstitutionsImpl
import com.android.ide.gradle.model.builder.IncludedBuildSubstitutionsModelBuilder
import com.android.tools.idea.gradle.util.GradleProjectSystemUtil
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.io.FileUtil
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.lang.reflect.Proxy
import kotlin.reflect.KType
import kotlin.test.assertFailsWith
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.artifacts.DependencySubstitutions
import org.gradle.api.artifacts.component.ComponentSelector
import org.gradle.api.invocation.Gradle
import org.gradle.api.plugins.PluginManager
import org.gradle.tooling.BuildAction
import org.gradle.tooling.BuildController
import org.gradle.tooling.GradleConnector
import org.gradle.tooling.internal.consumer.DefaultGradleConnector
import org.gradle.tooling.model.gradle.GradleBuild
import org.gradle.tooling.provider.model.ToolingModelBuilder
import org.gradle.tooling.provider.model.ToolingModelBuilderRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentCaptor
import org.mockito.Mockito
import org.mockito.Mockito.`when` as whenever

class IncludedBuildSubstitutionsModelBuilderTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private val builder = IncludedBuildSubstitutionsModelBuilder()

  @Test
  fun `canBuild matches only IncludedBuildSubstitutions`() {
    assertThat(builder.canBuild(IncludedBuildSubstitutions::class.java.name)).isTrue()
    assertThat(builder.canBuild("com.example.OtherModel")).isFalse()
  }

  @Test
  fun `buildAll rejects unexpected model name`() {
    val project = mockProjectWithOwner(FakeRootBuildOwner())
    assertFailsWith<IllegalStateException> { builder.buildAll("com.example.OtherModel", project) }
  }

  @Test
  fun `buildAll returns empty model for root build without getRegisteredDependencySubstitutions`() {
    val project = mockProjectWithOwner(FakeRootBuildOwner())

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result)
      .isEqualTo(
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = false,
          explicitSubstitutions = emptyList(),
          hasDynamicRules = false,
        )
      )
  }

  @Test
  fun `buildAll returns empty model when included build has no substitutions`() {
    val project = mockProjectWithIncludedSubstitutions {}

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result)
      .isEqualTo(
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = false,
          explicitSubstitutions = emptyList(),
          hasDynamicRules = false,
        )
      )
  }

  @Test
  fun `buildAll records versionless, versioned, group-less, trailing-colon, and root-project substitutions`() {
    val project = mockProjectWithIncludedSubstitutions {
      substitute(module("org.sample:number-utils")).using(project(":lib"))
      substitute(module("org.sample:pinned-utils:1.2.3")).using(project(":pinned"))
      substitute(module(":groupless-versioned:2.0")).using(project(":groupless"))
      substitute(module(":groupless-any")).using(project(":"))
      substitute(module("org.sample:empty-version:")).using(project(":nested:api"))
      substitute(module(" org.sample : trimmed-utils : 1.0 ")).using(project(":trimmed"))
      substitute(module("org.sample:blank-version:   ")).using(project(":blank-ver"))
      // Malformed notations are ignored without crashing.
      substitute(module("invalid-no-colon")).using(project(":ignored"))
      substitute(module("org.sample:")).using(project(":ignored"))
      substitute(module("org.sample:   ")).using(project(":ignored"))
      substitute(module("a:b:c:d")).using(project(":ignored"))
    }

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result)
      .isEqualTo(
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = true,
          explicitSubstitutions =
            listOf(
              ExplicitDependencySubstitutionImpl("org.sample", "number-utils", null, ":lib"),
              ExplicitDependencySubstitutionImpl("org.sample", "pinned-utils", "1.2.3", ":pinned"),
              ExplicitDependencySubstitutionImpl("", "groupless-versioned", "2.0", ":groupless"),
              ExplicitDependencySubstitutionImpl("", "groupless-any", null, ":"),
              ExplicitDependencySubstitutionImpl("org.sample", "empty-version", null, ":nested:api"),
              ExplicitDependencySubstitutionImpl("org.sample", "trimmed-utils", "1.0", ":trimmed"),
              ExplicitDependencySubstitutionImpl("org.sample", "blank-version", null, ":blank-ver"),
            ),
          hasDynamicRules = false,
        )
      )
  }

  @Test
  fun `buildAll unwraps variant and platform selectors and supports reused selector variables`() {
    val project = mockProjectWithIncludedSubstitutions {
      val sharedLib = project(":lib")
      substitute(module("org.sample:lib-fixtures"))
        .using(variant(sharedLib) { details -> details.capabilities { caps -> caps.requireCapability("org.sample:lib-test-fixtures") } })
      substitute(variant(module("org.sample:lib-attr:3.0")) { details -> details.library() }).using(sharedLib)
      substitute(platform(module("org.sample:my-bom"))).using(platform(project(":bom")))
      substitute(variant(platform(module("org.sample:nested-bom:1.0"))) { details -> details.enforcedPlatform() })
        .using(variant(platform(project(":bom"))) { details -> details.platform() })
    }

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result)
      .isEqualTo(
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = true,
          explicitSubstitutions =
            listOf(
              ExplicitDependencySubstitutionImpl("org.sample", "lib-fixtures", null, ":lib"),
              ExplicitDependencySubstitutionImpl("org.sample", "lib-attr", "3.0", ":lib"),
              ExplicitDependencySubstitutionImpl("org.sample", "my-bom", null, ":bom"),
              ExplicitDependencySubstitutionImpl("org.sample", "nested-bom", "1.0", ":bom"),
            ),
          hasDynamicRules = false,
        )
      )
  }

  @Test
  fun `buildAll handles fluent modifiers in any order and legacy with alias`() {
    val project = mockProjectWithIncludedSubstitutions {
      substitute(module("org.sample:after-using"))
        .using(project(":a"))
        .because("local dev")
        .withClassifier("tests")
        .withoutClassifier()
        .withoutArtifactSelectors()

      substitute(module("org.sample:before-using")).because("reason before using").withoutArtifactSelectors().using(project(":b"))

      // Simulate legacy Gradle < 8.0 void Substitution.with(ComponentSelector) directly against the proxy's InvocationHandler.
      val legacySubstitution = substitute(module("org.sample:legacy-with:1.0"))
      val legacyWithMethod = FakeLegacySubstitution::class.java.getMethod("with", ComponentSelector::class.java)
      val legacyResult =
        Proxy.getInvocationHandler(legacySubstitution).invoke(legacySubstitution, legacyWithMethod, arrayOf(project(":legacy")))
      assertThat(legacyResult).isNull()
    }

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result)
      .isEqualTo(
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = true,
          explicitSubstitutions =
            listOf(
              ExplicitDependencySubstitutionImpl("org.sample", "after-using", null, ":a"),
              ExplicitDependencySubstitutionImpl("org.sample", "before-using", null, ":b"),
              ExplicitDependencySubstitutionImpl("org.sample", "legacy-with", "1.0", ":legacy"),
            ),
          hasDynamicRules = false,
        )
      )
  }

  @Test
  fun `buildAll matches Gradle rulesMayAddProjectDependency for non-module-to-project rules`() {
    // module -> module does NOT involve a project, so Gradle keeps default auto-substitution.
    val moduleOnlyProject = mockProjectWithIncludedSubstitutions {
      substitute(module("org.old:foo")).using(module("org.new:bar:2.0"))
    }
    val moduleOnlyResult = builder.buildAll(IncludedBuildSubstitutions::class.java.name, moduleOnlyProject) as IncludedBuildSubstitutions
    assertThat(moduleOnlyResult)
      .isEqualTo(
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = false,
          explicitSubstitutions = emptyList(),
          hasDynamicRules = false,
        )
      )

    // project -> module DOES involve a project, so Gradle disables default auto-substitution even though no module -> project mapping is
    // added.
    val projectToModuleProject = mockProjectWithIncludedSubstitutions {
      substitute(project(":legacy")).using(module("org.sample:legacy:1.0"))
    }
    val projectToModuleResult =
      builder.buildAll(IncludedBuildSubstitutions::class.java.name, projectToModuleProject) as IncludedBuildSubstitutions
    assertThat(projectToModuleResult)
      .isEqualTo(
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = true,
          explicitSubstitutions = emptyList(),
          hasDynamicRules = false,
        )
      )
  }

  @Test
  fun `buildAll marks hasDynamicRules and preserves static rules when all is used`() {
    val project = mockProjectWithIncludedSubstitutions {
      substitute(module("org.sample:static-lib")).using(project(":static"))
      all { /* imperative rule evaluated at resolution time */ }
    }

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result)
      .isEqualTo(
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = true,
          explicitSubstitutions = listOf(ExplicitDependencySubstitutionImpl("org.sample", "static-lib", null, ":static")),
          hasDynamicRules = true,
        )
      )
  }

  @Test
  fun `buildAll falls back safely to dynamic rules when substitution action throws`() {
    val project = mockProjectWithIncludedSubstitutions {
      substitute(module("org.sample:before-boom")).using(project(":ok"))
      error("Unexpected imperative logic in settings script")
    }

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result)
      .isEqualTo(
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = true,
          explicitSubstitutions = listOf(ExplicitDependencySubstitutionImpl("org.sample", "before-boom", null, ":ok")),
          hasDynamicRules = true,
        )
      )
  }

  @Test
  fun `buildAll falls back safely when substitution action throws LinkageError`() {
    val project = mockProjectWithIncludedSubstitutions { throw NoSuchMethodError("Simulated Gradle binary mismatch") }

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result).isEqualTo(IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK)
  }

  @Test
  fun `buildAll falls back safely when getRegisteredDependencySubstitutions throws`() {
    val project = mockProjectWithOwner(FakeThrowingIncludedBuildOwner())

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result).isEqualTo(IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK)
  }

  @Test
  fun `buildAll falls back safely when getOwner is missing on a nested build`() {
    val parentGradle = Mockito.mock(Gradle::class.java)
    val nestedGradle = Mockito.mock(Gradle::class.java)
    whenever(nestedGradle.parent).thenReturn(parentGradle)
    val project = Mockito.mock(Project::class.java)
    whenever(project.gradle).thenReturn(nestedGradle)

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result).isEqualTo(IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK)
  }

  @Test
  fun `buildAll falls back safely when getRegisteredDependencySubstitutions returns non-Action`() {
    val project = mockProjectWithOwner(FakeNonActionIncludedBuildOwner())

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result).isEqualTo(IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK)
  }

  @Test
  fun `buildAll falls back safely when getRegisteredDependencySubstitutions is missing on a nested build`() {
    val project = mockProjectWithOwner(FakeRootBuildOwner(), parentGradle = Mockito.mock(Gradle::class.java))

    val result = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutions

    assertThat(result).isEqualTo(IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK)
  }

  @Test
  fun `buildAll result survives Java serialization round-trip`() {
    val project = mockProjectWithIncludedSubstitutions {
      substitute(module("org.sample:lib")).using(project(":lib"))
      substitute(module("org.sample:pinned:1.0")).using(project(":pinned"))
    }

    val model = builder.buildAll(IncludedBuildSubstitutions::class.java.name, project) as IncludedBuildSubstitutionsImpl
    val bytes =
      ByteArrayOutputStream().use { out ->
        ObjectOutputStream(out).use { it.writeObject(model) }
        out.toByteArray()
      }
    val deserialized = ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() } as IncludedBuildSubstitutionsImpl

    assertThat(deserialized).isEqualTo(model)
  }

  @Test
  fun `AndroidStudioToolingPlugin registers IncludedBuildSubstitutionsModelBuilder`() {
    val registry = Mockito.mock(ToolingModelBuilderRegistry::class.java)
    val project = Mockito.mock(Project::class.java)
    whenever(project.pluginManager).thenReturn(Mockito.mock(PluginManager::class.java))

    val constructor = AndroidStudioToolingPlugin::class.java.getDeclaredConstructor(ToolingModelBuilderRegistry::class.java)
    constructor.isAccessible = true
    val plugin = constructor.newInstance(registry)
    plugin.apply(project)

    val captor = ArgumentCaptor.forClass(ToolingModelBuilder::class.java)
    Mockito.verify(registry, Mockito.atLeastOnce()).register(captor.capture())
    assertThat(captor.allValues.any { it is IncludedBuildSubstitutionsModelBuilder }).isTrue()
  }

  @Test
  fun `collects IncludedBuildSubstitutions across Groovy DSL composite build with project isolation`() {
    val rootBuildDir = tempFolder.newFolder("groovyRootBuild")
    val defaultIncludedDir = tempFolder.newFolder("defaultIncluded")
    val nestedIncludedDir = tempFolder.newFolder("nestedIncluded")
    val explicitIncludedDir = tempFolder.newFolder("explicitIncluded")
    val dynamicIncludedDir = tempFolder.newFolder("dynamicIncluded")

    File(rootBuildDir, "settings.gradle")
      .writeText(
        """
        import org.gradle.api.artifacts.component.ModuleComponentSelector

        rootProject.name = 'groovy-composite-root'
        include(':app')

        // Included build with default auto-substitution (no dependencySubstitution block).
        includeBuild('../defaultIncluded')

        // Included build with explicit declarative substitutions (Groovy DSL).
        includeBuild('../explicitIncluded') {
          dependencySubstitution {
            substitute module('com.alias:renamed-lib') using project(':lib')
            substitute(module('com.alias:pinned-lib:1.0')).using(project(':pinned')).because('pinned local override')
            substitute(module('com.alias:root-sdk')).using(project(':')).withoutArtifactSelectors()
            substitute(platform(module('com.alias:my-bom'))).using(platform(project(':bom')))
            substitute(module('com.alias:lib-fixtures')).using(variant(project(':lib')) {
              capabilities {
                requireCapability('com.alias:lib-test-fixtures')
              }
            })
          }
        }

        // Included build with an imperative dynamic `all { ... }` substitution rule.
        includeBuild('../dynamicIncluded') {
          dependencySubstitution {
            all { details ->
              if (details.requested instanceof ModuleComponentSelector && details.requested.group == 'com.dynamic') {
                details.useTarget project(":${'$'}{details.requested.module}")
              }
            }
          }
        }
        """
          .trimIndent()
      )
    File(rootBuildDir, "app").mkdirs()
    File(rootBuildDir, "app/build.gradle").writeText("")

    // Default included build that also declares a nested included build with its own substitution.
    File(defaultIncludedDir, "settings.gradle")
      .writeText(
        """
        rootProject.name = 'default-included'
        include(':auto-lib')
        includeBuild('../nestedIncluded') {
          dependencySubstitution {
            substitute module('com.nested:core') using project(':core')
          }
        }
        """
          .trimIndent()
      )
    File(defaultIncludedDir, "auto-lib").mkdirs()
    File(defaultIncludedDir, "auto-lib/build.gradle").writeText("")

    File(nestedIncludedDir, "settings.gradle")
      .writeText(
        """
        rootProject.name = 'nested-included'
        include(':core')
        """
          .trimIndent()
      )
    File(nestedIncludedDir, "core").mkdirs()
    File(nestedIncludedDir, "core/build.gradle").writeText("")

    File(explicitIncludedDir, "settings.gradle")
      .writeText(
        """
        rootProject.name = 'explicit-included'
        include(':lib', ':pinned', ':bom')
        """
          .trimIndent()
      )
    listOf("lib", "pinned", "bom").forEach { sub ->
      File(explicitIncludedDir, sub).mkdirs()
      File(explicitIncludedDir, "$sub/build.gradle").writeText("")
    }

    File(dynamicIncludedDir, "settings.gradle")
      .writeText(
        """
        rootProject.name = 'dynamic-included'
        include(':dyn-a')
        """
          .trimIndent()
      )
    File(dynamicIncludedDir, "dyn-a").mkdirs()
    File(dynamicIncludedDir, "dyn-a/build.gradle").writeText("")

    val collected = runCollectSubstitutionsAction(rootBuildDir)

    assertThat(collected)
      .containsExactlyEntriesIn(
        mapOf(
          "groovy-composite-root" to
            IncludedBuildSubstitutionsImpl(
              hasExplicitSubstitutions = false,
              explicitSubstitutions = emptyList(),
              hasDynamicRules = false,
            ),
          "default-included" to
            IncludedBuildSubstitutionsImpl(
              hasExplicitSubstitutions = false,
              explicitSubstitutions = emptyList(),
              hasDynamicRules = false,
            ),
          "nested-included" to
            IncludedBuildSubstitutionsImpl(
              hasExplicitSubstitutions = true,
              explicitSubstitutions = listOf(ExplicitDependencySubstitutionImpl("com.nested", "core", null, ":core")),
              hasDynamicRules = false,
            ),
          "explicit-included" to
            IncludedBuildSubstitutionsImpl(
              hasExplicitSubstitutions = true,
              explicitSubstitutions =
                listOf(
                  ExplicitDependencySubstitutionImpl("com.alias", "renamed-lib", null, ":lib"),
                  ExplicitDependencySubstitutionImpl("com.alias", "pinned-lib", "1.0", ":pinned"),
                  ExplicitDependencySubstitutionImpl("com.alias", "root-sdk", null, ":"),
                  ExplicitDependencySubstitutionImpl("com.alias", "my-bom", null, ":bom"),
                  ExplicitDependencySubstitutionImpl("com.alias", "lib-fixtures", null, ":lib"),
                ),
              hasDynamicRules = false,
            ),
          "dynamic-included" to
            IncludedBuildSubstitutionsImpl(
              hasExplicitSubstitutions = true,
              explicitSubstitutions = emptyList(),
              hasDynamicRules = true,
            ),
        )
      )
  }

  @Test
  fun `collects IncludedBuildSubstitutions across Kotlin DSL composite build with project isolation`() {
    val rootBuildDir = tempFolder.newFolder("ktsRootBuild")
    val ktsExplicitDir = tempFolder.newFolder("ktsExplicitIncluded")
    val ktsDynamicDir = tempFolder.newFolder("ktsDynamicIncluded")

    File(rootBuildDir, "settings.gradle.kts")
      .writeText(
        """
        import org.gradle.api.artifacts.component.ModuleComponentSelector

        rootProject.name = "kts-composite-root"
        include(":app")

        includeBuild("../ktsExplicitIncluded") {
          dependencySubstitution {
            substitute(module("com.kts:aliased")).using(project(":lib")).because("kotlin dsl alias")
            substitute(platform(module("com.kts:bom:2.0"))).using(platform(project(":bom")))
          }
        }

        includeBuild("../ktsDynamicIncluded") {
          dependencySubstitution {
            all {
              val req = requested
              if (req is ModuleComponentSelector && req.group == "com.kts.dyn") {
                useTarget(project(":${'$'}{req.module}"))
              }
            }
          }
        }
        """
          .trimIndent()
      )
    File(rootBuildDir, "app").mkdirs()
    File(rootBuildDir, "app/build.gradle.kts").writeText("")

    File(ktsExplicitDir, "settings.gradle.kts")
      .writeText(
        """
        rootProject.name = "kts-explicit"
        include(":lib", ":bom")
        """
          .trimIndent()
      )
    listOf("lib", "bom").forEach { sub ->
      File(ktsExplicitDir, sub).mkdirs()
      File(ktsExplicitDir, "$sub/build.gradle.kts").writeText("")
    }

    File(ktsDynamicDir, "settings.gradle.kts")
      .writeText(
        """
        rootProject.name = "kts-dynamic"
        include(":mod")
        """
          .trimIndent()
      )
    File(ktsDynamicDir, "mod").mkdirs()
    File(ktsDynamicDir, "mod/build.gradle.kts").writeText("")

    val collected = runCollectSubstitutionsAction(rootBuildDir)

    assertThat(collected)
      .containsExactlyEntriesIn(
        mapOf(
          "kts-composite-root" to
            IncludedBuildSubstitutionsImpl(
              hasExplicitSubstitutions = false,
              explicitSubstitutions = emptyList(),
              hasDynamicRules = false,
            ),
          "kts-explicit" to
            IncludedBuildSubstitutionsImpl(
              hasExplicitSubstitutions = true,
              explicitSubstitutions =
                listOf(
                  ExplicitDependencySubstitutionImpl("com.kts", "aliased", null, ":lib"),
                  ExplicitDependencySubstitutionImpl("com.kts", "bom", "2.0", ":bom"),
                ),
              hasDynamicRules = false,
            ),
          "kts-dynamic" to
            IncludedBuildSubstitutionsImpl(
              hasExplicitSubstitutions = true,
              explicitSubstitutions = emptyList(),
              hasDynamicRules = true,
            ),
        )
      )
  }

  private fun runCollectSubstitutionsAction(rootBuildDir: File): Map<String, IncludedBuildSubstitutionsImpl> {
    val gradleDist =
      checkNotNull(GradleProjectSystemUtil.findEmbeddedGradleDistributionFile(SdkConstants.GRADLE_LATEST_VERSION)) {
        "Embedded Gradle distribution not found for ${SdkConstants.GRADLE_LATEST_VERSION}"
      }
    val toolingJars =
      listOf(GradlePluginModel::class.java, AndroidStudioToolingPlugin::class.java, KType::class.java).mapNotNull {
        PathManager.getJarPathForClass(it)?.let(FileUtil::toCanonicalPath)
      }
    val initScript =
      File(tempFolder.newFolder(), "studio-tooling-init.gradle").apply {
        writeText(
          """
          initscript {
            dependencies {
              classpath files([${toolingJars.joinToString(", ") { "'$it'" }}])
            }
          }
          lifecycle.beforeProject {
            apply plugin: ${AndroidStudioToolingPlugin::class.java.name}
          }
          """
            .trimIndent()
        )
      }
    val args = listOf("--offline", "-Dorg.gradle.unsafe.isolated-projects=true", "--init-script", initScript.absolutePath)

    val gradleUserHome =
      System.getProperty("gradle.user.home")?.takeIf { it.isNotBlank() }?.let(::File) ?: tempFolder.newFolder("gradleUserHome")

    val connector =
      GradleConnector.newConnector()
        .forProjectDirectory(rootBuildDir)
        .useDistribution(gradleDist.toURI())
        .useGradleUserHomeDir(gradleUserHome)

    return try {
      connector.connect().use { connection ->
        connection
          .action(CollectIncludedBuildSubstitutionsAction())
          .withArguments(args)
          .setJavaHome(File(System.getProperty("java.home")))
          .run()
      }
    } finally {
      DefaultGradleConnector.close()
    }
  }

  private fun mockProjectWithIncludedSubstitutions(block: DependencySubstitutions.() -> Unit): Project =
    mockProjectWithOwner(FakeIncludedBuildOwner(Action { substitutions -> substitutions.block() }))

  private fun mockProjectWithOwner(owner: Any, parentGradle: Gradle? = null): Project {
    val gradle = Mockito.mock(FakeGradleWithOwner::class.java)
    whenever(gradle.getOwner()).thenReturn(owner)
    whenever(gradle.parent).thenReturn(parentGradle)
    val project = Mockito.mock(Project::class.java)
    whenever(project.gradle).thenReturn(gradle)
    return project
  }

  internal interface FakeGradleWithOwner : Gradle {
    fun getOwner(): Any
  }

  internal class FakeRootBuildOwner

  internal class FakeIncludedBuildOwner(private val action: Action<DependencySubstitutions>) {
    @Suppress("unused") fun getRegisteredDependencySubstitutions(): Action<DependencySubstitutions> = action
  }

  internal class FakeThrowingIncludedBuildOwner {
    @Suppress("unused")
    fun getRegisteredDependencySubstitutions(): Action<DependencySubstitutions> {
      throw IllegalStateException("Unexpected Gradle internal state")
    }
  }

  internal class FakeNonActionIncludedBuildOwner {
    @Suppress("unused") fun getRegisteredDependencySubstitutions(): Any = "unexpected-type"
  }

  private interface FakeLegacySubstitution {
    fun with(notation: ComponentSelector)
  }
}

// Top-level BuildAction (not nested in IncludedBuildSubstitutionsModelBuilderTest) so Gradle's ClasspathInferer does not walk IntelliJ test
// dependencies referenced by the outer test class.
private class CollectIncludedBuildSubstitutionsAction : BuildAction<Map<String, IncludedBuildSubstitutionsImpl>>, Serializable {
  override fun execute(controller: BuildController): Map<String, IncludedBuildSubstitutionsImpl> {
    val result = LinkedHashMap<String, IncludedBuildSubstitutionsImpl>()
    val visited = HashSet<File>()

    fun visit(build: GradleBuild) {
      if (!visited.add(build.buildIdentifier.rootDir)) return
      val model =
        controller.findModel(build.rootProject, IncludedBuildSubstitutions::class.java)
          ?: throw IllegalStateException("Missing IncludedBuildSubstitutions for ${build.rootProject.name}")
      // Copy out of Gradle Tooling API's dynamic model proxy into Serializable impl instances before returning across the daemon boundary.
      result[build.rootProject.name] =
        IncludedBuildSubstitutionsImpl(
          hasExplicitSubstitutions = model.hasExplicitSubstitutions,
          explicitSubstitutions =
            ArrayList(
              model.explicitSubstitutions.map {
                ExplicitDependencySubstitutionImpl(it.group, it.name, it.version, it.targetProjectPath)
              }
            ),
          hasDynamicRules = model.hasDynamicRules,
        )
      for (included in build.includedBuilds.all) {
        visit(included)
      }
    }

    visit(controller.buildModel)
    return result
  }
}
