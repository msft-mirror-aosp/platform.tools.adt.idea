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
package com.android.tools.idea.gradle.project.upgrade

import com.android.tools.idea.projectsystem.NamedIdeaSourceProvider
import com.android.tools.idea.projectsystem.ScopeType
import com.android.tools.idea.projectsystem.SourceProviderManager
import com.google.common.annotations.VisibleForTesting
import com.intellij.lang.properties.IProperty
import com.intellij.lang.properties.psi.PropertiesFile
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiManager
import java.io.File
import org.jetbrains.android.facet.AndroidFacet

internal val List<String>.descriptionText: String
  get() {
    var col = 0
    val sb = StringBuilder()
    val last = this.size - 1
    run done@{
      this.forEachIndexed moduleNames@{ index, name ->
        when (index) {
          0 ->
            name.let {
              col += it.length
              sb.append(it)
            }
          last ->
            name.let {
              if (index != 1) sb.append(",")
              sb.append(" and $it")
            }
          in 1..7 -> {
            sb.append(", ")
            if (col > 72) {
              sb.append("\n")
              col = 0
            }
            col += name.length
            sb.append(name)
          }
          else ->
            this.let {
              sb.append(", and ${it.size - index} other modules")
              return@done
            }
        }
      }
    }
    sb.append(".")
    return sb.toString()
  }

@VisibleForTesting fun computeDescriptionTextForTests(list: List<String>) = list.descriptionText

/**
 * Looks up a property by its unescaped [key] directly from this [PropertiesFile]'s PSI/stubs without consulting `PropertyKeyIndex`.
 *
 * [PropertiesFile.findPropertyByKey] queries `PropertyKeyIndex` whenever the project is not in dumb mode and the file is inside project
 * content. For single-file scopes, `StubIndexEx` sets `failOnMissedKeys = false` and silently returns `null` if `StubUpdatingIndex` has not
 * indexed the file yet (for example, while `UnindexedFilesScanner` is still running asynchronously in smart mode after Gradle sync commits
 * content roots, or in tests with `idea.skip.indices.initialization=true` when `ChangedFilesCollector` was drained before content roots
 * were added).
 */
internal fun PropertiesFile.findPropertyByKeyWithoutIndex(key: String): IProperty? = properties.firstOrNull { it.unescapedKey == key }

/**
 * Looks up the value of [key] in the root project's `gradle.properties` file without consulting `PropertyKeyIndex`, or returns `null` if
 * the file or property does not exist.
 */
internal fun Project.findRootGradlePropertiesValue(key: String): String? {
  val baseDir = guessProjectDir() ?: return null
  val gradlePropertiesVirtualFile = baseDir.findChild("gradle.properties")
  if (gradlePropertiesVirtualFile != null && gradlePropertiesVirtualFile.exists()) {
    val gradlePropertiesPsiFile = PsiManager.getInstance(this).findFile(gradlePropertiesVirtualFile)
    if (gradlePropertiesPsiFile is PropertiesFile) {
      return gradlePropertiesPsiFile.findPropertyByKeyWithoutIndex(key)?.value
    }
  }
  return null
}

/**
 * Returns all source providers across all variants for [ScopeType.MAIN] and [ScopeType.ANDROID_TEST] artifacts (the artifact scopes for
 * which AGP compiles AIDL, RenderScript, and shaders).
 */
internal fun AndroidFacet.mainAndAndroidTestSourceProviders(): List<NamedIdeaSourceProvider> =
  SourceProviderManager.getInstance(this).allVariantAllArtifactsSourceProviders.filter {
    it.scopeType == ScopeType.MAIN || it.scopeType == ScopeType.ANDROID_TEST
  }

/**
 * Returns true if [url] points to an existing non-empty directory, inspecting `file://` URLs directly on disk so unindexed or uncached
 * inactive variant directories are detected without requiring a VFS refresh, and falling back to VFS for non-local filesystems (such as
 * `temp://` in tests).
 */
internal fun isNonEmptySourceDirectoryUrl(url: String): Boolean {
  if (VirtualFileManager.extractProtocol(url) == StandardFileSystems.FILE_PROTOCOL) {
    val dir = File(VfsUtilCore.urlToPath(url))
    return dir.isDirectory && dir.list()?.isNotEmpty() == true
  }
  val virtualFile = VirtualFileManager.getInstance().findFileByUrl(url) ?: return false
  return virtualFile.isDirectory && virtualFile.children.isNotEmpty()
}
