/*
 * Copyright (C) 2019 The Android Open Source Project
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
@file:JvmName("MigrateToAndroidxUtil")

package org.jetbrains.android.refactoring

import com.android.SdkConstants
import com.android.support.AndroidxName
import com.android.tools.idea.projectsystem.cacheInvalidatingOnSyncModifications
import com.android.tools.idea.projectsystem.getAndroidFacets
import com.android.tools.idea.projectsystem.getModuleSystem
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.InvalidVirtualFileAccessException
import com.intellij.serviceContainer.AlreadyDisposedException
import java.io.IOException
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.util.Properties

const val USE_ANDROIDX_PROPERTY = "android.useAndroidX"
const val ENABLE_JETIFIER_PROPERTY = "android.enableJetifier"

fun Project.setAndroidxProperties(value: String = "true") {
  // Add gradle properties to enable the androidx handling
  getProjectProperties(true)?.let {
    it.findPropertyByKey(USE_ANDROIDX_PROPERTY)?.setValue(value) ?: it.addProperty(USE_ANDROIDX_PROPERTY, value)
    it.findPropertyByKey(ENABLE_JETIFIER_PROPERTY)?.setValue(value) ?: it.addProperty(ENABLE_JETIFIER_PROPERTY, value)
  }
}

/** Returns the value of [USE_ANDROIDX_PROPERTY]. */
@Suppress("DeprecatedCallableAddReplaceWith")
@Deprecated("Migrate to AndroidModuleSystem.useAndroidX")
fun Project.isAndroidx(): Boolean = cacheInvalidatingOnSyncModifications {
  getAndroidFacets().firstOrNull()?.getModuleSystem()?.useAndroidX ?: false
}

/**
 * Checks that the "enableJetifier" property is set to true.
 *
 * Reads `gradle.properties` directly without acquiring a read lock or querying PSI/StubIndex so it
 * is safe to call from any thread without blocking pending write actions. May observe slightly
 * stale VFS content when not open in an editor document. Returns `false` if the project is disposed
 * or if `gradle.properties` is missing, invalid, or malformed.
 */
fun Project.isEnableJetifier(): Boolean {
  if (isDisposed) return false
  return try {
    val gradlePropertiesFile =
        guessProjectDir()?.findChild(SdkConstants.FN_GRADLE_PROPERTIES) ?: return false
    if (!gradlePropertiesFile.isValid || gradlePropertiesFile.isDirectory) return false

    val properties = Properties()
    val cachedDocument = FileDocumentManager.getInstance().getCachedDocument(gradlePropertiesFile)
    if (cachedDocument != null) {
      StringReader(cachedDocument.text).use(properties::load)
    } else {
      gradlePropertiesFile.inputStream.bufferedReader(StandardCharsets.UTF_8).use(properties::load)
    }
    properties.getProperty(ENABLE_JETIFIER_PROPERTY)?.trim()?.toBoolean() ?: false
  } catch (_: AlreadyDisposedException) {
    false
  } catch (_: InvalidVirtualFileAccessException) {
    false
  } catch (_: IOException) {
    false
  } catch (_: IllegalArgumentException) {
    false
  }
}

/**
 * Returns the actual name of an [AndroidxName] class to be used in a given [Project], based on the AndroidX properties set by the project.
 */
fun AndroidxName.getNameInProject(project: Project): String = runReadAction { if (project.isAndroidx()) newName() else oldName() }
