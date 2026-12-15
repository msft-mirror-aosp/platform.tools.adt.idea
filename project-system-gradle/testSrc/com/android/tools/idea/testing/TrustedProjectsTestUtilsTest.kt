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
package com.android.tools.idea.testing

import com.google.common.truth.Truth.assertThat
import com.intellij.ide.impl.TrustedPaths
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.project.Project
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.util.ThreeState
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

@Suppress("UnstableApiUsage")
class TrustedProjectsTestUtilsTest {

  @get:Rule val projectRule = AndroidProjectRule.onDisk().initAndroid(false)

  private val project: Project
    get() = projectRule.project

  @Test
  fun setsProjectTrustReturnsValueAndRestoresState() {
    val initialState = TrustedPaths.getInstance().state
    assertThat(TrustedProjects.isTrustedCheckDisabled()).isTrue()
    assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()

    val untrustedResult =
      runWithProjectTrust(project, trusted = false) {
        assertThat(TrustedProjects.isTrustedCheckDisabled()).isFalse()
        assertThat(TrustedProjects.isProjectTrusted(project)).isFalse()
        "untrusted"
      }

    assertThat(untrustedResult).isEqualTo("untrusted")
    assertThat(TrustedProjects.isTrustedCheckDisabled()).isTrue()
    assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()
    assertThat(TrustedPaths.getInstance().state).isEqualTo(initialState)

    val nullResult: String? =
      runWithProjectTrust(project, trusted = true) {
        assertThat(TrustedProjects.isTrustedCheckDisabled()).isFalse()
        assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()
        null
      }

    assertThat(nullResult).isNull()
    assertThat(TrustedProjects.isTrustedCheckDisabled()).isTrue()
    assertThat(TrustedPaths.getInstance().state).isEqualTo(initialState)
  }

  @Test
  fun nestedTrueInsideFalseRestoresUntrustedState() {
    val initialState = TrustedPaths.getInstance().state

    runWithProjectTrust(project, trusted = false) {
      assertThat(TrustedProjects.isProjectTrusted(project)).isFalse()

      runWithProjectTrust(project, trusted = true) {
        assertThat(TrustedProjects.isTrustedCheckDisabled()).isFalse()
        assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()
      }

      assertThat(TrustedProjects.isTrustedCheckDisabled()).isFalse()
      assertThat(TrustedProjects.isProjectTrusted(project)).isFalse()
    }

    assertThat(TrustedProjects.isTrustedCheckDisabled()).isTrue()
    assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()
    assertThat(TrustedPaths.getInstance().state).isEqualTo(initialState)
  }

  @Test
  fun nestedFalseInsideTrueRestoresTrustedState() {
    val initialState = TrustedPaths.getInstance().state

    runWithProjectTrust(project, trusted = true) {
      assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()

      runWithProjectTrust(project, trusted = false) {
        assertThat(TrustedProjects.isTrustedCheckDisabled()).isFalse()
        assertThat(TrustedProjects.isProjectTrusted(project)).isFalse()
      }

      assertThat(TrustedProjects.isTrustedCheckDisabled()).isFalse()
      assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()
    }

    assertThat(TrustedProjects.isTrustedCheckDisabled()).isTrue()
    assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()
    assertThat(TrustedPaths.getInstance().state).isEqualTo(initialState)
  }

  @Test
  fun restoresStateWhenActionThrows() {
    val initialState = TrustedPaths.getInstance().state

    runWithProjectTrust(project, trusted = false) {
      assertThrows(IllegalStateException::class.java) {
        runWithProjectTrust(project, trusted = true) {
          assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()
          throw IllegalStateException("inner failure")
        }
      }
      assertThat(TrustedProjects.isTrustedCheckDisabled()).isFalse()
      assertThat(TrustedProjects.isProjectTrusted(project)).isFalse()
    }

    assertThrows(IllegalStateException::class.java) {
      runWithProjectTrust(project, trusted = false) { throw IllegalStateException("outer failure") }
    }

    assertThat(TrustedProjects.isTrustedCheckDisabled()).isTrue()
    assertThat(TrustedProjects.isProjectTrusted(project)).isTrue()
    assertThat(TrustedPaths.getInstance().state).isEqualTo(initialState)
  }

  @Test
  fun preservesUnsureStateWhenNestedInsideCheckEnabledScope() {
    val trustedPaths = TrustedPaths.getInstance()
    val initialState = trustedPaths.state
    try {
      trustedPaths.loadState(TrustedPaths.State())
      TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled {
        assertThat(TrustedProjects.getProjectTrustedState(project)).isEqualTo(ThreeState.UNSURE)

        runWithProjectTrust(project, trusted = true) {
          assertThat(TrustedProjects.getProjectTrustedState(project)).isEqualTo(ThreeState.YES)
        }

        assertThat(TrustedProjects.getProjectTrustedState(project)).isEqualTo(ThreeState.UNSURE)
      }
    } finally {
      trustedPaths.loadState(initialState)
    }

    assertThat(TrustedProjects.isTrustedCheckDisabled()).isTrue()
    assertThat(trustedPaths.state).isEqualTo(initialState)
  }
}
