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

import com.android.builder.model.v2.ide.AndroidLibraryData as AgpAndroidLibraryData
import com.android.builder.model.v2.ide.Edge as AgpEdge
import com.android.builder.model.v2.ide.Library as AgpLibrary
import com.android.builder.model.v2.ide.LibraryInfo as AgpLibraryInfo
import com.android.builder.model.v2.ide.LibraryType
import com.android.builder.model.v2.ide.ProjectInfo as AgpProjectInfo
import java.io.File

/**
 * Immutable cached analogues of AGP V2 Tooling API model proxies, populated once per proxy instance in [InternedModels] so concurrent sync
 * threads never read the underlying unsynchronized Gradle Tooling API proxies concurrently.
 */
internal object CachedAgpModels {
  data class Edge(val from: String, val to: String) {
    companion object {
      @JvmStatic fun createFromProxy(proxy: AgpEdge): Edge = Edge(from = proxy.from, to = proxy.to)
    }
  }

  data class ProjectInfo(
    val buildId: String,
    val projectPath: String,
    val buildType: String?,
    val productFlavors: Map<String, String>,
    val attributes: Map<String, String>,
    val isTestFixtures: Boolean,
  ) {
    val buildTreePath: String = if (buildId.startsWith(":")) buildId else ":$buildId"
    val displayName: String = "$projectPath ($buildTreePath)"

    companion object {
      @JvmStatic
      fun createFromProxy(proxy: AgpProjectInfo): ProjectInfo =
        ProjectInfo(
          buildId = proxy.buildId,
          projectPath = proxy.projectPath,
          buildType = proxy.buildType,
          productFlavors = proxy.productFlavors,
          attributes = proxy.attributes,
          isTestFixtures = proxy.isTestFixtures,
        )
    }
  }

  data class LibraryInfo(
    val group: String,
    val name: String,
    val version: String,
    val capabilities: List<String>,
    val attributes: Map<String, String>,
  ) {
    val sortedCapabilities: List<String> = capabilities.sorted()
    val sortedAttributes: List<Map.Entry<String, String>> = attributes.entries.sortedBy { it.key }

    companion object {
      @JvmStatic
      fun createFromProxy(proxy: AgpLibraryInfo): LibraryInfo =
        LibraryInfo(
          group = proxy.group,
          name = proxy.name,
          version = proxy.version,
          capabilities = proxy.capabilities,
          attributes = proxy.attributes,
        )
    }
  }

  class AndroidLibraryData(
    val manifest: String,
    val compileJarFiles: List<String>,
    val runtimeJarFiles: List<String>,
    val resFolder: File,
    val resStaticLibrary: File,
    val assetsFolder: String,
    val jniFolder: String,
    val aidlFolder: String,
    val renderscriptFolder: String,
    val proguardRules: String,
    val externalAnnotations: String,
    val publicResources: String,
    val symbolFile: String,
  ) {
    val extractedFolder: String? = resFolder.parentFile?.path?.toString()

    companion object {
      @JvmStatic
      fun createFromProxy(proxy: AgpAndroidLibraryData): AndroidLibraryData =
        AndroidLibraryData(
          manifest = proxy.manifest.path ?: "",
          compileJarFiles = proxy.compileJarFiles.map { it.path },
          runtimeJarFiles = proxy.runtimeJarFiles.map { it.path },
          resFolder = proxy.resFolder,
          resStaticLibrary = proxy.resStaticLibrary,
          assetsFolder = proxy.assetsFolder.path ?: "",
          jniFolder = proxy.jniFolder.path ?: "",
          aidlFolder = proxy.aidlFolder.path ?: "",
          renderscriptFolder = proxy.renderscriptFolder.path ?: "",
          proguardRules = proxy.proguardRules.path ?: "",
          externalAnnotations = proxy.externalAnnotations.path ?: "",
          publicResources = proxy.publicResources.path ?: "",
          symbolFile = proxy.symbolFile.path,
        )
    }
  }

  class Library(
    val key: String,
    val type: LibraryType,
    val libraryInfo: LibraryInfo?,
    val projectInfo: ProjectInfo?,
    val androidLibraryData: AndroidLibraryData?,
    val artifact: File?,
    val lintJar: File?,
    val srcJars: List<File>,
    val docJar: File?,
  ) {
    companion object {
      @JvmStatic
      fun createFromProxy(
        proxy: AgpLibrary,
        hasSourcesAndJavadoc: Boolean,
        getLibraryInfo: (AgpLibraryInfo) -> LibraryInfo,
        getProjectInfo: (AgpProjectInfo) -> ProjectInfo,
        getAndroidLibraryData: (AgpAndroidLibraryData) -> AndroidLibraryData,
      ): Library {
        val type = proxy.type
        val key = proxy.key
        return when (type) {
          LibraryType.ANDROID_LIBRARY ->
            Library(
              key = key,
              type = type,
              libraryInfo = proxy.libraryInfo?.let(getLibraryInfo),
              projectInfo = null,
              androidLibraryData = proxy.androidLibraryData?.let(getAndroidLibraryData),
              artifact = proxy.artifact,
              lintJar = proxy.lintJar,
              srcJars = if (hasSourcesAndJavadoc) proxy.srcJars else emptyList(),
              docJar = if (hasSourcesAndJavadoc) proxy.docJar else null,
            )
          LibraryType.JAVA_LIBRARY ->
            Library(
              key = key,
              type = type,
              libraryInfo = proxy.libraryInfo?.let(getLibraryInfo),
              projectInfo = null,
              androidLibraryData = null,
              artifact = proxy.artifact,
              lintJar = null,
              srcJars = if (hasSourcesAndJavadoc) proxy.srcJars else emptyList(),
              docJar = if (hasSourcesAndJavadoc) proxy.docJar else null,
            )
          LibraryType.PROJECT ->
            Library(
              key = key,
              type = type,
              libraryInfo = null,
              projectInfo = proxy.projectInfo?.let(getProjectInfo),
              androidLibraryData = null,
              artifact = proxy.artifact,
              lintJar = proxy.lintJar,
              srcJars = emptyList(),
              docJar = null,
            )
          LibraryType.RELOCATED,
          LibraryType.NO_ARTIFACT_FILE -> {
            val libraryInfo = proxy.libraryInfo?.let(getLibraryInfo)
            Library(
              key = key,
              type = type,
              libraryInfo = libraryInfo,
              projectInfo = if (libraryInfo == null) proxy.projectInfo?.let(getProjectInfo) else null,
              androidLibraryData = null,
              artifact = if (libraryInfo != null) proxy.artifact else null,
              lintJar = null,
              srcJars = emptyList(),
              docJar = null,
            )
          }
        }
      }
    }
  }
}
