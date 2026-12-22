/*
 * Copyright (C) 2024 The Android Open Source Project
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

import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ProjectRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

class ProfilerProgramRunnerTest {

  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()
  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(projectRule).around(disposableRule)

  @Test
  fun `test buildProfileableRequirementMessage`() {
    for (projectSupported in listOf(false, true)) {
      for (apiLevelSupported in listOf(false, true)) {
        for (systemSupported in listOf(false, true)) {
          if (projectSupported && apiLevelSupported && systemSupported) continue
          verifyProfileableRequirementMessage(projectSupported, apiLevelSupported, systemSupported)
        }
      }
    }
  }

  @Test(expected = java.lang.AssertionError::class)
  fun `test buildProfileableRequirementMessage should not be called if all criteria are met`() {
    verifyProfileableRequirementMessage(true, true, true)
  }

  @Test
  fun `test getProfileableBuildRequirement returns a generic text if the build system does not provide one`() {
    val token =
      object : ProfilerProgramRunnerToken<AndroidProjectSystem> {
        override fun isApplicable(projectSystem: AndroidProjectSystem) = true

        override fun isProfileableBuildSupported(projectSystem: AndroidProjectSystem) = false
      }
    ExtensionTestUtil.maskExtensions(ProfilerProgramRunnerToken.EP_NAME, listOf(token), disposableRule.disposable)

    assertThat(ProfilerProgramRunner.getProfileableBuildRequirement(projectRule.project))
      .isEqualTo("a build system version that supports profileable builds")
  }

  private fun verifyProfileableRequirementMessage(isProjectSupported: Boolean, isApiLevelSupported: Boolean, isSystemSupported: Boolean) {
    val projectRequirement = "Fake Build System 1.2 or higher"
    val actual =
      ProfilerProgramRunner.buildProfileableRequirementMessage(
        if (isProjectSupported) null else projectRequirement,
        isApiLevelSupported,
        isSystemSupported,
      )

    if (isProjectSupported) {
      assertThat(actual).doesNotContain(projectRequirement)
    } else {
      assertThat(actual).contains(projectRequirement)
    }
    if (isApiLevelSupported) assertThat(actual).doesNotContain("API") else assertThat(actual).contains("API")
    if (isSystemSupported) assertThat(actual).doesNotContain("a system that is not debuggable")
    else assertThat(actual).contains("a system that is not debuggable")

    assertThat(actual).startsWith("<html>“Run as profileable (low overhead)” is not available because it requires")
    assertThat(actual)
      .endsWith(
        "<br><br>To proceed, either choose a device or emulator that meets the requirements above or run the " +
          "app with \"Profiler: Run as debuggable (complete data)\". " +
          "<a href=\"https://d.android.com/r/studio-ui/profiler/profileable\">More Info</a></html>"
      )
  }
}
