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
package com.android.screenshottest.run

import com.android.screenshottest.producers.isScreenshotTestSupportedForVariant
import com.android.tools.idea.projectsystem.getProjectSystem
import com.android.tools.idea.projectsystem.gradle.GradleProjectSystem
import com.intellij.openapi.module.Module

class GradleScreenshotTestRunnabilityProvider : ScreenshotTestRunnabilityProvider {
  override fun isScreenshotTestRunnable(module: Module): Boolean? {
    if (module.project.getProjectSystem() !is GradleProjectSystem) return null
    return isScreenshotTestSupportedForVariant(module)
  }
}
