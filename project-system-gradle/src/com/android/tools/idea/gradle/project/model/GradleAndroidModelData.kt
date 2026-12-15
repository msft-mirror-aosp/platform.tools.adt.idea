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
package com.android.tools.idea.gradle.project.model

import com.android.ide.common.repository.AgpVersion
import com.android.tools.idea.gradle.model.IdeArtifactName
import com.android.tools.idea.gradle.model.IdeLibraryModelResolver
import com.android.tools.idea.gradle.model.IdeSourceProvider
import com.android.tools.idea.gradle.model.IdeTestSuiteArtifactName
import com.android.tools.idea.gradle.model.IdeVariantCore
import com.android.tools.idea.gradle.model.WellKnownIdeArtifactName
import com.android.tools.idea.gradle.model.findTestSuite
import com.android.tools.idea.gradle.model.impl.FileImpl
import com.android.tools.idea.gradle.model.impl.IdeAndroidArtifactCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeAndroidProjectImpl
import com.android.tools.idea.gradle.model.impl.IdeDeclaredDependenciesImpl
import com.android.tools.idea.gradle.model.impl.IdeLibraryModelResolverImpl
import com.android.tools.idea.gradle.model.impl.IdeVariantCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeVariantImpl
import com.android.tools.idea.gradle.model.impl.ThrowingIdeDependencies
import com.android.tools.idea.gradle.model.impl.toImpl
import com.android.tools.idea.gradle.model.sourceSetNames
import com.android.tools.idea.gradle.project.sync.idea.data.service.AndroidProjectKeys
import com.android.tools.idea.projectsystem.CommonTestType
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.pom.java.LanguageLevel
import java.io.File
import org.jetbrains.plugins.gradle.model.data.GradleSourceSetData

/** Suffix for the cached sync files version to allow for changes between development versions that have the same version */
private const val ourAndroidSyncVersionSuffix = "2025-09-11/1"

/**
 * Version of the cached sync files, used to ensure caches were written by this version of Studio to avoid untested behavior.
 *
 * Includes the Android Studio (or IDEA) version to force sync when updating Android Studio (or IDEA)
 */
internal val ourAndroidSyncVersion: String = "${ApplicationInfo.getInstance()!!.build} $ourAndroidSyncVersionSuffix"

data class GradleAndroidModelData(
  val androidSyncVersion: String,
  private val moduleNameField: String,
  val rootDirPath: FileImpl,
  val androidProject: IdeAndroidProjectImpl,
  val declaredDependencies: IdeDeclaredDependenciesImpl,
  val variants: List<IdeVariantCoreImpl>,
  val selectedVariantName: String,
) : ModuleModel {
  init {
    require(androidSyncVersion == ourAndroidSyncVersion) {
      "Attempting to deserialize a model of incompatible version '$androidSyncVersion'. Current IDE model version is '$ourAndroidSyncVersion'"
    }
  }

  override fun getModuleName(): String = moduleNameField

  val agpVersion: AgpVersion
    get() = AgpVersion.parse(androidProject.agpVersion)

  fun findVariantCoreByName(variantName: String): IdeVariantCore? {
    // Note, when setting up projects models contain just one variant.
    return variants.find { it.name == variantName }
  }

  val selectedVariantCore: IdeVariantCoreImpl
    get() {
      // Note, when setting up projects models contain just one variant.
      return variants.single { it.name == selectedVariantName }
    }

  fun selectedVariant(resolver: IdeLibraryModelResolver): IdeVariantImpl {
    return IdeVariantImpl(selectedVariantCore, resolver as IdeLibraryModelResolverImpl)
  }

  val mainArtifactCore: IdeAndroidArtifactCoreImpl
    get() = selectedVariantCore.mainArtifact

  /**
   * Returns `true` when the selected variant's dependencies were resolved (i.e. `VariantDependencies` succeeded).
   *
   * `PhasedSyncProjectModelProvider` builds core variants with [ThrowingIdeDependencies] placeholders. In resilient sync, when dependency
   * resolution fails for a module, the resolver still builds a core-only [GradleAndroidModelData] from the fetched core Android models so
   * source-set modules, content roots, facets, and SDK/language levels are preserved while dependency setup is skipped.
   */
  fun hasResolvedDependencies(): Boolean = mainArtifactCore.compileClasspathCore !is ThrowingIdeDependencies

  /** Returns the source set names of the AGP test suites enabled on [variant]. */
  fun getTestSuiteSourceSetNames(variant: IdeVariantCore = selectedVariantCore): Set<String> =
    variant.testSuiteComponents.flatMapTo(linkedSetOf()) { androidProject.findTestSuite(it)?.sourceSetNames.orEmpty() }

  fun getJavaSourceLanguageLevel(): LanguageLevel? {
    val compileOptions = androidProject.javaCompileOptions ?: return null
    val sourceCompatibility = compileOptions.sourceCompatibility
    return LanguageLevel.parse(sourceCompatibility)
  }

  fun getJavaTargetLanguageLevel(): LanguageLevel? {
    val compileOptions = androidProject.javaCompileOptions ?: return null
    val targetCompatibility = compileOptions.targetCompatibility
    return LanguageLevel.parse(targetCompatibility)
  }

  fun getTestSourceProviders(artifactName: IdeArtifactName): List<IdeSourceProvider> {
    return when (artifactName) {
      WellKnownIdeArtifactName.ANDROID_TEST -> deviceTestSourceProviders[CommonTestType.ANDROID_TEST] ?: emptyList()
      WellKnownIdeArtifactName.UNIT_TEST -> hostTestSourceProviders[CommonTestType.UNIT_TEST] ?: emptyList()
      WellKnownIdeArtifactName.MAIN -> emptyList()
      WellKnownIdeArtifactName.TEST_FIXTURES -> emptyList()
      WellKnownIdeArtifactName.SCREENSHOT_TEST -> hostTestSourceProviders[CommonTestType.SCREENSHOT_TEST] ?: emptyList()
      // Test suite sources are matched by their source set name, so assets sources, which have no artifact, also get their source provider.
      is IdeTestSuiteArtifactName ->
        selectedVariantCore.testSuiteComponents
          .mapNotNull { component -> androidProject.findTestSuite(component) }
          .flatMap { suite -> suite.sources.filter { it.name == artifactName.name } }
          .map { it.sourceProvider }
    }
  }

  fun getTestSuiteSourceProviders(suiteName: String): List<IdeSourceProvider> = testSuiteSourceProviders[suiteName] ?: emptyList()

  companion object {
    fun findFromModuleDataNode(dataNode: DataNode<*>): GradleAndroidModelData? {
      return when (dataNode.key) {
        ProjectKeys.MODULE -> ExternalSystemApiUtil.find(dataNode, AndroidProjectKeys.ANDROID_MODEL)?.data
        GradleSourceSetData.KEY -> dataNode.parent?.let { findFromModuleDataNode(it) }
        else -> null
      }
    }

    @JvmStatic
    fun create(
      moduleName: String,
      rootDirPath: File,
      androidProject: IdeAndroidProjectImpl,
      declaredDependencies: IdeDeclaredDependenciesImpl,
      cachedVariants: Collection<IdeVariantCoreImpl>,
      variantName: String,
    ): GradleAndroidModelData {
      return GradleAndroidModelData(
        ourAndroidSyncVersion,
        moduleName,
        rootDirPath.toImpl(),
        androidProject,
        declaredDependencies,
        cachedVariants.toList(),
        variantName,
      )
    }
  }
}
