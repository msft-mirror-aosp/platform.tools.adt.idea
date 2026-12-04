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

import com.android.ide.common.repository.GoogleMavenArtifactId
import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.projectsystem.RegisteredDependencyId
import com.android.tools.idea.projectsystem.Token
import com.android.tools.idea.projectsystem.getProjectSystem
import com.android.tools.idea.projectsystem.getTokenOrNull
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.module.Module

/** Finds the newest stable version of a library and makes an id with it, for build systems that support it. */
interface ProfilerDependencyToken<P : AndroidProjectSystem> : Token {
  /**
   * Returns an id for [artifact] with its newest stable version on Google Maven, ready to add to [module]. Returns null if no stable
   * version is found (for example, offline with nothing cached). It may use the network, so call it on a background thread.
   */
  fun findNewestStableDependencyId(projectSystem: P, module: Module, artifact: GoogleMavenArtifactId): RegisteredDependencyId?

  companion object {
    val EP_NAME =
      ExtensionPointName<ProfilerDependencyToken<AndroidProjectSystem>>("com.android.tools.idea.profilers.profilerDependencyToken")

    /** Returns the id from the token for [module]'s build system, or null if there is no token (for example, Bazel). */
    @JvmStatic
    fun findNewestStableDependencyId(module: Module, artifact: GoogleMavenArtifactId): RegisteredDependencyId? {
      if (module.isDisposed) {
        return null
      }
      val projectSystem = module.project.getProjectSystem()
      return projectSystem.getTokenOrNull(EP_NAME)?.findNewestStableDependencyId(projectSystem, module, artifact)
    }
  }
}
