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
package com.android.tools.idea.gradle.project.model

import com.android.tools.idea.gradle.model.IdeDependencies
import com.android.tools.idea.gradle.model.IdeLibrary
import com.android.tools.idea.gradle.model.IdeModuleLibraryImpl
import com.android.tools.idea.gradle.model.IdeTestSuiteArtifactName
import com.android.tools.idea.gradle.model.LibraryReference
import com.android.tools.idea.gradle.model.ResolverType
import com.android.tools.idea.gradle.model.impl.IdeAndroidArtifactImpl
import com.android.tools.idea.gradle.model.impl.IdeAndroidProjectImpl
import com.android.tools.idea.gradle.model.impl.IdeApiVersionImpl
import com.android.tools.idea.gradle.model.impl.IdeDependenciesCoreDirect
import com.android.tools.idea.gradle.model.impl.IdeDependenciesCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeDependenciesCoreRef
import com.android.tools.idea.gradle.model.impl.IdeDependencyCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeJavaArtifactImpl
import com.android.tools.idea.gradle.model.impl.IdeLibraryModelResolverImpl
import com.android.tools.idea.gradle.model.impl.IdeModuleWellKnownSourceSet
import com.android.tools.idea.gradle.model.impl.IdeResolvedLibraryTableImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteComponentCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteComponentImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteDeviceArtifactCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteDeviceArtifactImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteHostArtifactCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteHostArtifactImpl
import com.android.tools.idea.gradle.model.impl.IdeTestSuiteTargetImpl
import com.android.tools.idea.gradle.model.impl.IdeVariantCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeVariantImpl
import com.android.tools.idea.gradle.project.sync.InternedModels
import com.android.tools.idea.testing.AndroidModuleDependency
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import nl.jqno.equalsverifier.EqualsVerifier
import nl.jqno.equalsverifier.Warning
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class ModelEqualityTest {
  val example =
    AndroidProjectBuilder()
      .build()
      .invoke("projectName", ":", File("root"), File("root/module"), "9.0.0", InternedModels(buildRootDirectory = null))

  /** A variant whose main, device test, host test and test suite artifacts all depend on the `:lib` module. */
  private val variantWithLibDependency: IdeVariantCoreImpl =
    AndroidProjectBuilder(
        androidModuleDependencyList = { listOf(AndroidModuleDependency(":lib", "debug")) },
        testSuiteComponentsStub = { variant ->
          val dependencies = mainArtifact(variant).compileClasspathCore
          listOf(
            IdeTestSuiteComponentCoreImpl(
              suiteName = "suite",
              targets = listOf(IdeTestSuiteTargetImpl("t1", "testSuiteT1Debug", emptyList())),
              hostTestSuiteArtifacts = listOf(testSuiteHostArtifactCore(dependencies)),
              deviceTestSuiteArtifacts = listOf(testSuiteDeviceArtifactCore(dependencies)),
            )
          )
        },
      )
      .build()
      .invoke("projectName", ":app", File("root"), File("root/app"), "9.0.0", InternedModels(buildRootDirectory = null))
      .variants
      .first()

  /** Index of the `:lib` dependency in the library table. */
  private val libIndex: Int = variantWithLibDependency.mainArtifact.compileClasspathCore.dependencies.single().target.libraryIndex

  /** Size of the library table referenced by [variantWithLibDependency]. */
  private val libraryTableSize: Int =
    (listOf(variantWithLibDependency.mainArtifact) + variantWithLibDependency.deviceTestArtifacts)
      .flatMap { it.compileClasspathCore.dependencies + it.runtimeClasspathCore.dependencies }
      .plus(
        variantWithLibDependency.hostTestArtifacts.flatMap { it.compileClasspathCore.dependencies + it.runtimeClasspathCore.dependencies }
      )
      .plus(
        variantWithLibDependency.testSuiteComponents
          .flatMap { it.hostTestSuiteArtifacts + it.deviceTestSuiteArtifacts }
          .flatMap { it.compileClasspathCore.dependencies + it.runtimeClasspathCore.dependencies }
      )
      .maxOf { it.target.libraryIndex } + 1

  private val classpathReferencingLibrary0 =
    IdeDependenciesCoreDirect(listOf(IdeDependencyCoreImpl(LibraryReference(0), dependencies = listOf())))

  @Test
  fun testIdeAndroidProjectImpl() {
    EqualsVerifier.forClass(IdeAndroidProjectImpl::class.java)
      .withCachedHashCode("cachedHashCode", "computeHashCode", example.androidProject)
      .verify()
  }

  @Test
  fun testIdeAndroidArtifactImpl() {
    EqualsVerifier.forClass(IdeAndroidArtifactImpl::class.java)
      .withPrefabValues(
        IdeDependencies::class.java,
        IdeDependencies(classpathReferencingLibrary0, resolverOf(listOf(listOf(moduleLibrary(":red"))))),
        IdeDependencies(classpathReferencingLibrary0, resolverOf(listOf(listOf(moduleLibrary(":blue"))))),
      )
      // Delegates equality check to core and the libraries its classpaths resolve to, the rest of the fields are derived from core.
      .withOnlyTheseFields("core", "compileClasspath", "runtimeClasspath")
      // hashCode intentionally only uses core to avoid resolving libraries.
      .suppress(Warning.STRICT_HASHCODE)
      .verify()
  }

  @Test
  fun testIdeJavaArtifactImpl() {
    EqualsVerifier.forClass(IdeJavaArtifactImpl::class.java)
      .withPrefabValues(
        IdeDependencies::class.java,
        IdeDependencies(classpathReferencingLibrary0, resolverOf(listOf(listOf(moduleLibrary(":red"))))),
        IdeDependencies(classpathReferencingLibrary0, resolverOf(listOf(listOf(moduleLibrary(":blue"))))),
      )
      // Delegates equality check to core and the libraries its classpaths resolve to, the rest of the fields are derived from core.
      .withOnlyTheseFields("core", "compileClasspath", "runtimeClasspath")
      // hashCode intentionally only uses core to avoid resolving libraries.
      .suppress(Warning.STRICT_HASHCODE)
      .verify()
  }

  @Test
  fun testIdeTestSuiteHostArtifactImpl() {
    EqualsVerifier.forClass(IdeTestSuiteHostArtifactImpl::class.java)
      .withPrefabValues(
        IdeDependencies::class.java,
        IdeDependencies(classpathReferencingLibrary0, resolverOf(listOf(listOf(moduleLibrary(":red"))))),
        IdeDependencies(classpathReferencingLibrary0, resolverOf(listOf(listOf(moduleLibrary(":blue"))))),
      )
      // Delegates equality check to core and the libraries its classpaths resolve to, the rest of the fields are derived from core.
      .withOnlyTheseFields("core", "compileClasspath", "runtimeClasspath")
      // hashCode intentionally only uses core to avoid resolving libraries.
      .suppress(Warning.STRICT_HASHCODE)
      .verify()
  }

  @Test
  fun testIdeTestSuiteDeviceArtifactImpl() {
    EqualsVerifier.forClass(IdeTestSuiteDeviceArtifactImpl::class.java)
      .withPrefabValues(
        IdeDependencies::class.java,
        IdeDependencies(classpathReferencingLibrary0, resolverOf(listOf(listOf(moduleLibrary(":red"))))),
        IdeDependencies(classpathReferencingLibrary0, resolverOf(listOf(listOf(moduleLibrary(":blue"))))),
      )
      // Delegates equality check to core and the libraries its classpaths resolve to, the rest of the fields are derived from core.
      .withOnlyTheseFields("core", "compileClasspath", "runtimeClasspath")
      // hashCode intentionally only uses core to avoid resolving libraries.
      .suppress(Warning.STRICT_HASHCODE)
      .verify()
  }

  @Test
  fun testIdeDependencies() {
    val dependencies = listOf(IdeDependencyCoreImpl(LibraryReference(0), dependencies = listOf(1, 2, 3, 4, 5)))
    val direct = IdeDependenciesCoreDirect(dependencies)
    val ref = IdeDependenciesCoreRef(direct, 1, dependencies)

    EqualsVerifier.forClass(IdeDependenciesCoreDirect::class.java).withCachedHashCode("cachedHashCode", "computeHashCode", direct).verify()
    EqualsVerifier.forClass(IdeDependenciesCoreRef::class.java)
      .withOnlyTheseFields("dependencies") // delegates equality check to dependencies, rest of the fields are used to derive it
      .withCachedHashCode("cachedHashCode", "computeHashCode", ref)
      .verify()
  }

  @Test
  fun testIdeVariantImpl() {
    val mainArtifactCore =
      example.variants
        .first()
        .mainArtifact
        .copy(
          compileClasspathCore = classpathReferencingLibrary0,
          runtimeClasspathCore = classpathReferencingLibrary0,
        )
    val hostTestArtifactCore =
      example.variants
        .first()
        .hostTestArtifacts
        .first()
        .copy(
          compileClasspathCore = classpathReferencingLibrary0,
          runtimeClasspathCore = classpathReferencingLibrary0,
        )
    val testSuiteComponentCore =
      IdeTestSuiteComponentCoreImpl(
        suiteName = "suite",
        targets = emptyList(),
        hostTestSuiteArtifacts = listOf(testSuiteHostArtifactCore(classpathReferencingLibrary0)),
        deviceTestSuiteArtifacts = listOf(testSuiteDeviceArtifactCore(classpathReferencingLibrary0)),
      )
    val redResolver = resolverOf(listOf(listOf(moduleLibrary(":red"))))
    val blueResolver = resolverOf(listOf(listOf(moduleLibrary(":blue"))))
    EqualsVerifier.forClass(IdeVariantImpl::class.java)
      .withPrefabValues(
        IdeAndroidArtifactImpl::class.java,
        IdeAndroidArtifactImpl(mainArtifactCore, redResolver),
        IdeAndroidArtifactImpl(mainArtifactCore, blueResolver),
      )
      .withPrefabValues(
        IdeJavaArtifactImpl::class.java,
        IdeJavaArtifactImpl(hostTestArtifactCore, redResolver),
        IdeJavaArtifactImpl(hostTestArtifactCore, blueResolver),
      )
      .withPrefabValues(
        IdeTestSuiteComponentImpl::class.java,
        IdeTestSuiteComponentImpl(testSuiteComponentCore, redResolver),
        IdeTestSuiteComponentImpl(testSuiteComponentCore, blueResolver),
      )
      // Delegates equality check to core and the resolved dependencies of its artifacts, the rest of the fields are derived from core.
      .withOnlyTheseFields(
        "core",
        "mainArtifact",
        "deviceTestArtifacts",
        "hostTestArtifacts",
        "testSuiteComponents",
        "testFixturesArtifact",
      )
      // hashCode intentionally only uses core to avoid resolving libraries.
      .suppress(Warning.STRICT_HASHCODE)
      .verify()
  }

  @Test
  fun testResolvedModelsDifferWhenReferencedLibraryResolvesDifferently() {
    // Mimics Phased Sync, which could not resolve `:lib` and resolves it to nothing, followed by a full sync which resolves it.
    val unresolvedLibResolver = resolverOf(libraryTable { index -> if (index == libIndex) emptyList() else otherLibrary(index) })
    val resolvedLibResolver =
      resolverOf(libraryTable { index -> if (index == libIndex) listOf(moduleLibrary(":lib")) else otherLibrary(index) })

    val unresolved = IdeVariantImpl(variantWithLibDependency, unresolvedLibResolver)
    val resolved = IdeVariantImpl(variantWithLibDependency, resolvedLibResolver)

    assertThat(unresolved).isNotEqualTo(resolved)
    assertThat(unresolved.mainArtifact).isNotEqualTo(resolved.mainArtifact)
    assertThat(unresolved.deviceTestArtifacts.single()).isNotEqualTo(resolved.deviceTestArtifacts.single())
    assertThat(unresolved.hostTestArtifacts.single()).isNotEqualTo(resolved.hostTestArtifacts.single())
    assertThat(unresolved.testSuiteComponents.single()).isNotEqualTo(resolved.testSuiteComponents.single())
    assertThat(unresolved.testSuiteComponents.single().hostTestSuiteArtifacts.single())
      .isNotEqualTo(resolved.testSuiteComponents.single().hostTestSuiteArtifacts.single())
    assertThat(unresolved.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
      .isNotEqualTo(resolved.testSuiteComponents.single().deviceTestSuiteArtifacts.single())

    // Also verify IdeVariantImpl differs when ONLY a host or ONLY a device test suite artifact's resolved dependency differs
    // (exercising both branches of IdeTestSuiteComponentImpl.hasSameResolvedDependencies without short-circuiting).
    for (onlyTestSuiteComponent in
      listOf(
        IdeTestSuiteComponentCoreImpl(
          suiteName = "suite",
          targets = emptyList(),
          hostTestSuiteArtifacts = listOf(testSuiteHostArtifactCore(classpathReferencingLibrary0)),
        ),
        IdeTestSuiteComponentCoreImpl(
          suiteName = "suite",
          targets = emptyList(),
          deviceTestSuiteArtifacts = listOf(testSuiteDeviceArtifactCore(classpathReferencingLibrary0)),
        ),
      )) {
      val variantWithOnlyTestSuiteLibDependency =
        AndroidProjectBuilder(testSuiteComponentsStub = { listOf(onlyTestSuiteComponent) })
          .build()
          .invoke("projectName", ":app", File("root"), File("root/app"), "9.0.0", InternedModels(buildRootDirectory = null))
          .variants
          .first()
      val onlySuiteBefore =
        IdeVariantImpl(
          variantWithOnlyTestSuiteLibDependency,
          resolverOf(libraryTable { index -> if (index == 0) emptyList() else otherLibrary(index) }),
        )
      val onlySuiteAfter =
        IdeVariantImpl(
          variantWithOnlyTestSuiteLibDependency,
          resolverOf(libraryTable { index -> if (index == 0) listOf(moduleLibrary(":lib")) else otherLibrary(index) }),
        )
      assertThat(onlySuiteBefore).isNotEqualTo(onlySuiteAfter)
    }
  }

  @Test
  fun testResolvedModelsDifferWhenReferencedLibraryChanges() {
    // The library index stays the same while the library it refers to changes, e.g. because its version changed.
    val before = IdeVariantImpl(variantWithLibDependency, resolverOf(libraryTable { index -> otherLibrary(index) }))
    val after =
      IdeVariantImpl(
        variantWithLibDependency,
        resolverOf(libraryTable { index -> if (index == libIndex) listOf(moduleLibrary(":lib")) else otherLibrary(index) }),
      )

    assertThat(before).isNotEqualTo(after)
    assertThat(before.mainArtifact).isNotEqualTo(after.mainArtifact)
    assertThat(before.testSuiteComponents.single()).isNotEqualTo(after.testSuiteComponents.single())
  }

  @Test
  fun testResolvedModelsAreEqualWhenUnreferencedLibraryChanges() {
    // Library table entries which are not referenced by the variant, e.g. dependencies of other modules in the build, change between syncs.
    val before =
      IdeVariantImpl(
        variantWithLibDependency,
        resolverOf(libraryTable { index -> otherLibrary(index) } + listOf(listOf(moduleLibrary(":x")))),
      )
    val after =
      IdeVariantImpl(
        variantWithLibDependency,
        resolverOf(libraryTable { index -> otherLibrary(index) } + listOf(listOf(moduleLibrary(":y")))),
      )

    assertThat(before).isEqualTo(after)
    assertThat(before.hashCode()).isEqualTo(after.hashCode())
    assertThat(before.mainArtifact).isEqualTo(after.mainArtifact)
    assertThat(before.deviceTestArtifacts.single()).isEqualTo(after.deviceTestArtifacts.single())
    assertThat(before.hostTestArtifacts.single()).isEqualTo(after.hostTestArtifacts.single())
    assertThat(before.testSuiteComponents.single()).isEqualTo(after.testSuiteComponents.single())
    assertThat(before.testSuiteComponents.single().hostTestSuiteArtifacts.single())
      .isEqualTo(after.testSuiteComponents.single().hostTestSuiteArtifacts.single())
    assertThat(before.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
      .isEqualTo(after.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
  }

  @Test
  fun testResolvedModelsCompareKmpLibrariesWithoutThrowing() {
    val kmpClasspath =
      IdeDependenciesCoreDirect(listOf(IdeDependencyCoreImpl(LibraryReference(0, ResolverType.KMP_ANDROID), dependencies = listOf())))
    val artifactCore = example.variants.first().mainArtifact.copy(compileClasspathCore = kmpClasspath, runtimeClasspathCore = kmpClasspath)
    val hostSuiteCore = testSuiteHostArtifactCore(kmpClasspath)
    val deviceSuiteCore = testSuiteDeviceArtifactCore(kmpClasspath)
    val withoutKmpTable = IdeLibraryModelResolverImpl(IdeResolvedLibraryTableImpl(emptyList()), null)
    val withKmpTable =
      IdeLibraryModelResolverImpl(
        IdeResolvedLibraryTableImpl(emptyList()),
        IdeResolvedLibraryTableImpl(listOf(listOf(moduleLibrary(":kmp")))),
      )
    val nullTables = IdeLibraryModelResolverImpl(null, null)

    assertThat(IdeAndroidArtifactImpl(artifactCore, withoutKmpTable)).isNotEqualTo(IdeAndroidArtifactImpl(artifactCore, withKmpTable))
    assertThat(IdeAndroidArtifactImpl(artifactCore, withoutKmpTable)).isEqualTo(IdeAndroidArtifactImpl(artifactCore, nullTables))

    assertThat(IdeTestSuiteHostArtifactImpl(hostSuiteCore, withoutKmpTable))
      .isNotEqualTo(IdeTestSuiteHostArtifactImpl(hostSuiteCore, withKmpTable))
    assertThat(IdeTestSuiteHostArtifactImpl(hostSuiteCore, withoutKmpTable))
      .isEqualTo(IdeTestSuiteHostArtifactImpl(hostSuiteCore, nullTables))

    assertThat(IdeTestSuiteDeviceArtifactImpl(deviceSuiteCore, withoutKmpTable))
      .isNotEqualTo(IdeTestSuiteDeviceArtifactImpl(deviceSuiteCore, withKmpTable))
    assertThat(IdeTestSuiteDeviceArtifactImpl(deviceSuiteCore, withoutKmpTable))
      .isEqualTo(IdeTestSuiteDeviceArtifactImpl(deviceSuiteCore, nullTables))
  }

  @Test
  fun testHashCodeAndSharedResolverEqualityDoNotAccessLibraryTable() {
    val throwingLibraryTable =
      object : AbstractList<List<IdeLibrary>>() {
        override val size: Int
          get() = error("The library table should not be accessed")

        override fun get(index: Int): List<IdeLibrary> = error("The library table should not be accessed")
      }
    val resolver = resolverOf(throwingLibraryTable)
    val variant = IdeVariantImpl(variantWithLibDependency, resolver)

    assertThat(variant.hashCode()).isEqualTo(variantWithLibDependency.hashCode())
    assertThat(variant.mainArtifact.hashCode()).isEqualTo(variantWithLibDependency.mainArtifact.hashCode())
    assertThat(variant.hostTestArtifacts.single().hashCode()).isEqualTo(variantWithLibDependency.hostTestArtifacts.single().hashCode())
    assertThat(variant.testSuiteComponents.single().hashCode()).isEqualTo(variantWithLibDependency.testSuiteComponents.single().hashCode())
    assertThat(variant.testSuiteComponents.single().hostTestSuiteArtifacts.single().hashCode())
      .isEqualTo(variantWithLibDependency.testSuiteComponents.single().hostTestSuiteArtifacts.single().hashCode())
    assertThat(variant.testSuiteComponents.single().deviceTestSuiteArtifacts.single().hashCode())
      .isEqualTo(variantWithLibDependency.testSuiteComponents.single().deviceTestSuiteArtifacts.single().hashCode())
    assertThat(variant).isEqualTo(IdeVariantImpl(variantWithLibDependency, resolver))
  }

  @Test
  fun testResolvedLibraryEqualityIsMemoizedPerResolverPair() {
    class CountingLibraryTable(valueAtLibIndex: IdeLibrary) : AbstractList<List<IdeLibrary>>() {
      private val backing = libraryTable { index -> if (index == libIndex) listOf(valueAtLibIndex) else otherLibrary(index) }
      var reads = 0
        private set

      override val size: Int = backing.size

      override fun get(index: Int): List<IdeLibrary> {
        reads++
        return backing[index]
      }
    }

    val referencedLibraryIndices =
      (listOf(variantWithLibDependency.mainArtifact) + variantWithLibDependency.deviceTestArtifacts)
        .flatMap { it.compileClasspathCore.dependencies + it.runtimeClasspathCore.dependencies }
        .plus(
          variantWithLibDependency.hostTestArtifacts.flatMap { it.compileClasspathCore.dependencies + it.runtimeClasspathCore.dependencies }
        )
        .plus(
          variantWithLibDependency.testSuiteComponents
            .flatMap { it.hostTestSuiteArtifacts + it.deviceTestSuiteArtifacts }
            .flatMap { it.compileClasspathCore.dependencies + it.runtimeClasspathCore.dependencies }
        )
        .mapTo(mutableSetOf()) { it.target.libraryIndex }

    val firstTable = CountingLibraryTable(moduleLibrary(":lib"))
    val equalTable = CountingLibraryTable(moduleLibrary(":lib"))
    val firstResolver = resolverOf(firstTable)
    val equalResolver = resolverOf(equalTable)
    val firstVariant = IdeVariantImpl(variantWithLibDependency, firstResolver)
    val equalVariant = IdeVariantImpl(variantWithLibDependency, equalResolver)

    // Each referenced index across all artifacts and classpaths of the variant should be read once from each resolver's table.
    assertThat(firstVariant).isEqualTo(equalVariant)
    assertThat(firstTable.reads).isEqualTo(referencedLibraryIndices.size)
    assertThat(equalTable.reads).isEqualTo(referencedLibraryIndices.size)

    // Repeating variant or direct artifact comparisons in either order or on fresh wrappers must reuse cached entry results.
    assertThat(equalVariant).isEqualTo(firstVariant)
    assertThat(IdeVariantImpl(variantWithLibDependency, firstResolver)).isEqualTo(IdeVariantImpl(variantWithLibDependency, equalResolver))
    assertThat(firstVariant.mainArtifact).isEqualTo(equalVariant.mainArtifact)
    assertThat(equalVariant.mainArtifact).isEqualTo(firstVariant.mainArtifact)
    assertThat(firstVariant.deviceTestArtifacts.single()).isEqualTo(equalVariant.deviceTestArtifacts.single())
    assertThat(firstVariant.hostTestArtifacts.single()).isEqualTo(equalVariant.hostTestArtifacts.single())
    assertThat(firstVariant.testSuiteComponents.single()).isEqualTo(equalVariant.testSuiteComponents.single())
    assertThat(firstVariant.testSuiteComponents.single().hostTestSuiteArtifacts.single())
      .isEqualTo(equalVariant.testSuiteComponents.single().hostTestSuiteArtifacts.single())
    assertThat(firstVariant.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
      .isEqualTo(equalVariant.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
    assertThat(firstTable.reads).isEqualTo(referencedLibraryIndices.size)
    assertThat(equalTable.reads).isEqualTo(referencedLibraryIndices.size)

    // Also verify memoization when comparing artifacts directly first on a fresh pair of resolvers.
    val artifactFirstTable = CountingLibraryTable(moduleLibrary(":lib"))
    val artifactEqualTable = CountingLibraryTable(moduleLibrary(":lib"))
    val artifactFirstVariant = IdeVariantImpl(variantWithLibDependency, resolverOf(artifactFirstTable))
    val artifactEqualVariant = IdeVariantImpl(variantWithLibDependency, resolverOf(artifactEqualTable))
    assertThat(artifactFirstVariant.mainArtifact).isEqualTo(artifactEqualVariant.mainArtifact)
    assertThat(artifactFirstVariant.deviceTestArtifacts.single()).isEqualTo(artifactEqualVariant.deviceTestArtifacts.single())
    assertThat(artifactFirstVariant.hostTestArtifacts.single()).isEqualTo(artifactEqualVariant.hostTestArtifacts.single())
    assertThat(artifactFirstVariant.testSuiteComponents.single()).isEqualTo(artifactEqualVariant.testSuiteComponents.single())
    assertThat(artifactFirstVariant.testSuiteComponents.single().hostTestSuiteArtifacts.single())
      .isEqualTo(artifactEqualVariant.testSuiteComponents.single().hostTestSuiteArtifacts.single())
    assertThat(artifactFirstVariant.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
      .isEqualTo(artifactEqualVariant.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
    assertThat(artifactFirstVariant).isEqualTo(artifactEqualVariant)
    assertThat(artifactFirstTable.reads).isEqualTo(referencedLibraryIndices.size)
    assertThat(artifactEqualTable.reads).isEqualTo(referencedLibraryIndices.size)

    val differentTable = CountingLibraryTable(moduleLibrary(":other-lib"))
    val differentVariant = IdeVariantImpl(variantWithLibDependency, resolverOf(differentTable))
    assertThat(firstVariant).isNotEqualTo(differentVariant)
    assertThat(firstVariant.mainArtifact).isNotEqualTo(differentVariant.mainArtifact)
    assertThat(firstVariant.deviceTestArtifacts.single()).isNotEqualTo(differentVariant.deviceTestArtifacts.single())
    assertThat(firstVariant.hostTestArtifacts.single()).isNotEqualTo(differentVariant.hostTestArtifacts.single())
    assertThat(firstVariant.testSuiteComponents.single()).isNotEqualTo(differentVariant.testSuiteComponents.single())
    assertThat(firstVariant.testSuiteComponents.single().hostTestSuiteArtifacts.single())
      .isNotEqualTo(differentVariant.testSuiteComponents.single().hostTestSuiteArtifacts.single())
    assertThat(firstVariant.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
      .isNotEqualTo(differentVariant.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
    val firstReadsAfterInequality = firstTable.reads
    val differentReadsAfterInequality = differentTable.reads
    assertThat(differentVariant).isNotEqualTo(firstVariant)
    assertThat(differentVariant.mainArtifact).isNotEqualTo(firstVariant.mainArtifact)
    assertThat(differentVariant.deviceTestArtifacts.single()).isNotEqualTo(firstVariant.deviceTestArtifacts.single())
    assertThat(differentVariant.hostTestArtifacts.single()).isNotEqualTo(firstVariant.hostTestArtifacts.single())
    assertThat(differentVariant.testSuiteComponents.single()).isNotEqualTo(firstVariant.testSuiteComponents.single())
    assertThat(differentVariant.testSuiteComponents.single().hostTestSuiteArtifacts.single())
      .isNotEqualTo(firstVariant.testSuiteComponents.single().hostTestSuiteArtifacts.single())
    assertThat(differentVariant.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
      .isNotEqualTo(firstVariant.testSuiteComponents.single().deviceTestSuiteArtifacts.single())
    assertThat(firstTable.reads).isEqualTo(firstReadsAfterInequality)
    assertThat(differentTable.reads).isEqualTo(differentReadsAfterInequality)
  }

  @Test
  fun testIdeVariantCoreImpl() {
    EqualsVerifier.forClass(IdeVariantCoreImpl::class.java)
      .withCachedHashCode("cachedHashCode", "computeHashCode", example.variants.first())
      .verify()
  }

  @Test
  fun testCachedHashCodeIsTransientAcrossJavaSerialization() {
    val dependencies = listOf(IdeDependencyCoreImpl(LibraryReference(0), dependencies = listOf(1, 2, 3, 4, 5)))
    val direct = IdeDependenciesCoreDirect(dependencies)
    val ref = IdeDependenciesCoreRef(direct, 1, dependencies)

    for (model in listOf<Any>(example.androidProject, example.variants.first(), direct, ref)) {
      val hashField = model.javaClass.getDeclaredField("cachedHashCode").apply { isAccessible = true }
      val expectedHash = model.hashCode()
      assertThat(hashField.getInt(model)).isEqualTo(expectedHash)

      // Serialize a copy whose cached hashCode simulates a different JVM's enum identity hash codes.
      val serializedBytes =
        ByteArrayOutputStream().use { out ->
          val copyFromOtherJvm = javaRoundTrip(model)
          hashField.setInt(copyFromOtherJvm, expectedHash xor 0x5A5A5A5A)
          ObjectOutputStream(out).use { it.writeObject(copyFromOtherJvm) }
          out.toByteArray()
        }

      val deserialized = ObjectInputStream(ByteArrayInputStream(serializedBytes)).use { it.readObject() }
      assertThat(hashField.getInt(deserialized)).isEqualTo(0)
      assertThat(deserialized).isEqualTo(model)
      assertThat(model).isEqualTo(deserialized)
      assertThat(deserialized.hashCode()).isEqualTo(expectedHash)
      assertThat(hashField.getInt(deserialized)).isEqualTo(expectedHash)
    }
  }

  @Test
  fun testCopyDoesNotReuseStaleCachedHashCode() {
    val project = example.androidProject
    val projectHash = project.hashCode()
    val modifiedProject = project.copy(agpVersion = "${project.agpVersion}-modified")
    assertThat(modifiedProject).isNotEqualTo(project)
    assertThat(modifiedProject.hashCode()).isNotEqualTo(projectHash)

    val variant = example.variants.first()
    val variantHash = variant.hashCode()
    val modifiedVariant = variant.copy(name = "${variant.name}-modified")
    assertThat(modifiedVariant).isNotEqualTo(variant)
    assertThat(modifiedVariant.hashCode()).isNotEqualTo(variantHash)

    val direct = IdeDependenciesCoreDirect(listOf(IdeDependencyCoreImpl(LibraryReference(0), dependencies = emptyList())))
    val directHash = direct.hashCode()
    val modifiedDirect = direct.copy(dependencies = emptyList())
    assertThat(modifiedDirect).isNotEqualTo(direct)
    assertThat(modifiedDirect.hashCode()).isNotEqualTo(directHash)

    val ref = IdeDependenciesCoreRef(direct, 0, direct.dependencies)
    val refHash = ref.hashCode()
    val modifiedRef = ref.copy(dependencies = emptyList())
    assertThat(modifiedRef).isNotEqualTo(ref)
    assertThat(modifiedRef.hashCode()).isNotEqualTo(refHash)
  }

  private fun <T> javaRoundTrip(value: T): T {
    val bytes =
      ByteArrayOutputStream().use { out ->
        ObjectOutputStream(out).use { it.writeObject(value) }
        out.toByteArray()
      }
    @Suppress("UNCHECKED_CAST")
    return ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() as T }
  }

  @Test
  fun testGradleAndroidModelData() {
    EqualsVerifier.forClass(GradleAndroidModelData::class.java).verify()
  }

  @Test
  fun testIdeTestSuiteTargetImpl() {
    EqualsVerifier.forClass(IdeTestSuiteTargetImpl::class.java).verify()
  }

  @Test
  fun testIdeTestSuiteComponentCoreImpl() {
    EqualsVerifier.forClass(IdeTestSuiteComponentCoreImpl::class.java).verify()
  }

  @Test
  fun testIdeTestSuiteComponentImpl() {
    val hostArtifactCore = testSuiteHostArtifactCore(classpathReferencingLibrary0)
    val deviceArtifactCore = testSuiteDeviceArtifactCore(classpathReferencingLibrary0)
    val redResolver = resolverOf(listOf(listOf(moduleLibrary(":red"))))
    val blueResolver = resolverOf(listOf(listOf(moduleLibrary(":blue"))))
    EqualsVerifier.forClass(IdeTestSuiteComponentImpl::class.java)
      .withPrefabValues(
        IdeTestSuiteHostArtifactImpl::class.java,
        IdeTestSuiteHostArtifactImpl(hostArtifactCore, redResolver),
        IdeTestSuiteHostArtifactImpl(hostArtifactCore, blueResolver),
      )
      .withPrefabValues(
        IdeTestSuiteDeviceArtifactImpl::class.java,
        IdeTestSuiteDeviceArtifactImpl(deviceArtifactCore, redResolver),
        IdeTestSuiteDeviceArtifactImpl(deviceArtifactCore, blueResolver),
      )
      // Artifact hashCode intentionally only uses core to avoid resolving libraries.
      .suppress(Warning.STRICT_HASHCODE)
      .verify()
  }

  private fun testSuiteHostArtifactCore(dependencies: IdeDependenciesCoreImpl) =
    IdeTestSuiteHostArtifactCoreImpl(
      name = IdeTestSuiteArtifactName("suiteTest"),
      sourceSetIdentifier = "debugSuiteTest",
      compileTaskName = "compileDebugSuiteTestKotlin",
      assembleTaskName = null,
      classesFolder = emptyList(),
      variantSourceProvider = null,
      multiFlavorSourceProvider = null,
      ideSetupTaskNames = emptyList(),
      generatedSourceFolders = emptyList(),
      isTestArtifact = true,
      compileClasspathCore = dependencies,
      runtimeClasspathCore = dependencies,
      unresolvedDependencies = emptyList(),
      generatedClassPaths = emptyMap(),
      bytecodeTransforms = null,
    )

  private fun testSuiteDeviceArtifactCore(dependencies: IdeDependenciesCoreImpl) =
    IdeTestSuiteDeviceArtifactCoreImpl(
      name = IdeTestSuiteArtifactName("suiteAndroidTest"),
      sourceSetIdentifier = "debugSuiteAndroidTest",
      compileTaskName = "compileDebugSuiteAndroidTestKotlin",
      assembleTaskName = "assembleDebugSuiteAndroidTest",
      classesFolder = emptyList(),
      variantSourceProvider = null,
      multiFlavorSourceProvider = null,
      ideSetupTaskNames = emptyList(),
      generatedSourceFolders = emptyList(),
      isTestArtifact = true,
      compileClasspathCore = dependencies,
      runtimeClasspathCore = dependencies,
      unresolvedDependencies = emptyList(),
      generatedClassPaths = emptyMap(),
      bytecodeTransforms = null,
      applicationId = "com.example.test",
      minSdkVersion = IdeApiVersionImpl(16, null, "16"),
      isSigned = true,
      signingConfigName = "debug",
      assembleTaskOutputListingFile = null,
    )

  /** Returns a library table of [libraryTableSize] entries, created anew on each call to mimic separate syncs. */
  private fun libraryTable(librariesAt: (Int) -> List<IdeLibrary>): List<List<IdeLibrary>> = List(libraryTableSize, librariesAt)

  private fun resolverOf(libraries: List<List<IdeLibrary>>) =
    IdeLibraryModelResolverImpl.fromLibraryTables(IdeResolvedLibraryTableImpl(libraries), null)

  private fun otherLibrary(index: Int): List<IdeLibrary> = listOf(moduleLibrary(":other$index"))

  private fun moduleLibrary(projectPath: String) =
    IdeModuleLibraryImpl(
      buildId = "/root",
      projectPath = projectPath,
      variant = "debug",
      lintJar = null as File?,
      sourceSet = IdeModuleWellKnownSourceSet.MAIN,
    )
}
