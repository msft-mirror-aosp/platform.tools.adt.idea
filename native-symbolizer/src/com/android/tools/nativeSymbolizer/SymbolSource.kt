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
package com.android.tools.nativeSymbolizer

import com.android.sdklib.devices.Abi
import com.android.tools.idea.apk.ApkFacet
import com.android.tools.idea.projectsystem.SourceProviders
import com.android.tools.idea.util.androidFacet
import com.android.tools.idea.util.toIoFile
import com.android.utils.FileUtils
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import java.io.File
import java.lang.ref.WeakReference

/**
 * The interface for gathering symbol directories for a given ABI. Each implementation will handle collecting symbol directories from
 * different sources.
 */
interface SymbolSource {
  fun getDirsFor(abi: Abi): Collection<File>
}

/** Allows us to manually add/remove symbol directories programmatically. */
class DynamicSymbolSource : SymbolSource {
  private val dirsByAbi = HashMap<String, HashSet<File>>()

  fun add(cpuArch: String, path: File): DynamicSymbolSource {
    dirsByAbi.computeIfAbsent(cpuArch) { HashSet() }.add(path)
    return this
  }

  override fun getDirsFor(abi: Abi): Collection<File> {
    return dirsByAbi.getOrDefault(abi.cpuArch, emptyList())
  }
}

abstract class ModuleSymbolSource(module: Module) : SymbolSource {
  // Use a weak reference so that we don't keep holding onto the module after it has been disposed of. If the module has not been freed, we
  // check if it has been disposed so we stop using it.
  private val moduleRef = WeakReference(module)

  final override fun getDirsFor(abi: Abi): Collection<File> {
    val module = moduleRef.get()?.takeIf { !it.isDisposed } ?: return emptySet()
    return getDirsFor(abi, module)
  }

  /** Implement [getDirsFor] for a known-live (non-Disposed non-freed) [module] */
  abstract fun getDirsFor(abi: Abi, module: Module): Collection<File>
}

interface ModuleSymbolSourceContributor {
  companion object {
    val EP_NAME = ExtensionPointName<ModuleSymbolSourceContributor>("com.android.tools.nativeSymbolizer.moduleSymbolSourceContributor")
  }

  fun create(module: Module): ModuleSymbolSource
}

/**
 * A [SymbolSource] that collects native symbol directories from all modules in a [Project].
 *
 * Resolves modules lazily under a read action with a disposal guard so module changes after construction are reflected automatically.
 * Background callers use a non-blocking read action that yields to write actions; callers already holding read access run inline, and
 * lock-free EDT callers fall back to a blocking read action.
 */
class ProjectSymbolSource(project: Project) : SymbolSource {
  private val projectRef = WeakReference(project)

  override fun getDirsFor(abi: Abi): Collection<File> {
    val project = projectRef.get()?.takeIf { !it.isDisposed } ?: return emptySet()
    val compute: () -> Collection<File> = {
      if (project.isDisposed) {
        emptySet()
      } else {
        val dirs = mutableSetOf<File>()
        val contributors = ModuleSymbolSourceContributor.EP_NAME.extensionList
        for (module in ModuleManager.getInstance(project).modules) {
          for (contributor in contributors) {
            ProgressManager.checkCanceled()
            dirs.addAll(contributor.create(module).getDirsFor(abi))
          }
        }
        dirs
      }
    }
    val app = ApplicationManager.getApplication()
    return when {
      app.isReadAccessAllowed -> compute()
      app.isDispatchThread -> runReadActionBlocking(compute)
      else -> ReadAction.nonBlocking<Collection<File>>(compute).executeSynchronously()
    }
  }
}

/** Gets symbol directories from an APK's debug directory. */
class ApkSymbolSource(module: Module) : ModuleSymbolSource(module) {
  override fun getDirsFor(abi: Abi, module: Module): Collection<File> {
    val apkFacet = ApkFacet.getInstance(module) ?: return emptySet()

    val folders = apkFacet.configuration.getDebugSymbolFolderPaths(listOf(abi))
    return folders.map { File(FileUtils.toSystemDependentPath(it)) }
  }
}

class ApkSymbolSourceContributor : ModuleSymbolSourceContributor {
  override fun create(module: Module) = ApkSymbolSource(module)
}

/** Gets symbol directories from a module's Gradle file. */
class JniSymbolSource(module: Module) : ModuleSymbolSource(module) {
  override fun getDirsFor(abi: Abi, module: Module): Collection<File> {
    return module.androidFacet
      ?.let { SourceProviders.getInstance(it) }
      ?.sources
      ?.jniLibsDirectories
      ?.map { it.findChild(abi.toString())?.toIoFile() }
      .orEmpty()
      .filterNotNull()
  }
}

class JniSymbolSourceContributor : ModuleSymbolSourceContributor {
  override fun create(module: Module) = JniSymbolSource(module)
}
