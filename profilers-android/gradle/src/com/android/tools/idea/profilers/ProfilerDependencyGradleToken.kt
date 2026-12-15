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
import com.android.tools.idea.gradle.repositories.RepositoryUrlManager
import com.android.tools.idea.projectsystem.GradleToken
import com.android.tools.idea.projectsystem.RegisteredDependencyId
import com.android.tools.idea.projectsystem.gradle.GradleProjectSystem
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.Module

class ProfilerDependencyGradleToken : ProfilerDependencyToken<GradleProjectSystem>, GradleToken {
  override fun findNewestStableDependencyId(
    projectSystem: GradleProjectSystem,
    module: Module,
    artifact: GoogleMavenArtifactId,
  ): RegisteredDependencyId? {
    // Ask only Google Maven. Asking all the project's repositories can take more than 20 seconds.
    val component = RepositoryUrlManager.get().getArtifactComponent(artifact, /* preview= */ false) ?: return null
    return runReadAction { projectSystem.getModuleSystem(module).getRegisteredDependencyId(component) }
  }
}
