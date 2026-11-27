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
@file:JvmName("TrustedProjectsTestUtils")

package com.android.tools.idea.testing

import com.intellij.ide.impl.TrustedPaths
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.project.Project
import com.intellij.testFramework.TrustedProjectsTestUtil

/**
 * Runs [action] with the trusted-projects check enabled and [project] trust set to [trusted], restoring both the prior [TrustedPaths] state
 * and the trusted-projects check setting before returning. Safe to nest.
 */
@Suppress("UnstableApiUsage")
fun <T> runWithProjectTrust(project: Project, trusted: Boolean, action: () -> T): T {
  val trustedPaths = TrustedPaths.getInstance()
  val previousState = trustedPaths.state
  var result: T? = null
  TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled {
    try {
      TrustedProjects.setProjectTrusted(project, trusted)
      result = action()
    } finally {
      trustedPaths.loadState(previousState)
    }
  }
  @Suppress("UNCHECKED_CAST")
  return result as T
}
