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
package com.android.tools.idea.projectsystem.gradle

import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.model.IdeBuildType
import com.android.tools.idea.gradle.model.IdeBuildTypeContainer
import com.android.tools.idea.gradle.model.impl.IdeAndroidProjectImpl
import com.android.tools.idea.gradle.model.impl.IdeBasicVariantImpl
import com.android.tools.idea.gradle.project.model.GradleAndroidModelImpl
import com.android.tools.idea.projectsystem.PseudoLocalesToken.PseudoLocalesState
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@RunWith(JUnit4::class)
class GradlePseudoLocalesTokenTest {

  private val token = GradlePseudoLocalesToken()

  @Test
  fun kmpVariantWithNullBuildTypeReturnsDisabledForMatchingApplicationId() {
    val variant =
      mock<IdeBasicVariantImpl>().apply {
        whenever(applicationId).thenReturn(null)
        whenever(testApplicationId).thenReturn("com.example.kmp.test")
        whenever(buildType).thenReturn(null)
      }
    val androidProject =
      mock<IdeAndroidProjectImpl>().apply {
        whenever(projectType).thenReturn(IdeAndroidProjectType.PROJECT_TYPE_KOTLIN_MULTIPLATFORM)
        whenever(basicVariants).thenReturn(listOf(variant))
      }
    val model =
      mock<GradleAndroidModelImpl>().apply {
        whenever(this.androidProject).thenReturn(androidProject)
        whenever(getBuildType(variant)).thenReturn(null)
      }

    assertThat(token.isPseudoLocalesEnabled(model, "com.example.kmp.test", "kmpLib")).isEqualTo(PseudoLocalesState.DISABLED)
    assertThat(token.isPseudoLocalesEnabled(model, "com.example.unmatched", "kmpLib")).isEqualTo(PseudoLocalesState.UNKNOWN)
  }

  @Test
  fun nonKmpVariantWithBuildTypeReturnsEnabledOrDisabled() {
    val debugVariant =
      mock<IdeBasicVariantImpl>().apply {
        whenever(applicationId).thenReturn("com.example.app")
        whenever(buildType).thenReturn("debug")
      }
    val releaseVariant =
      mock<IdeBasicVariantImpl>().apply {
        whenever(applicationId).thenReturn("com.example.app.release")
        whenever(buildType).thenReturn("release")
      }
    val debugBuildType = mock<IdeBuildType>().apply { whenever(isPseudoLocalesEnabled).thenReturn(true) }
    val releaseBuildType = mock<IdeBuildType>().apply { whenever(isPseudoLocalesEnabled).thenReturn(false) }
    val debugContainer = mock<IdeBuildTypeContainer>().apply { whenever(buildType).thenReturn(debugBuildType) }
    val releaseContainer = mock<IdeBuildTypeContainer>().apply { whenever(buildType).thenReturn(releaseBuildType) }
    val androidProject =
      mock<IdeAndroidProjectImpl>().apply {
        whenever(projectType).thenReturn(IdeAndroidProjectType.PROJECT_TYPE_APP)
        whenever(basicVariants).thenReturn(listOf(debugVariant, releaseVariant))
      }
    val model =
      mock<GradleAndroidModelImpl>().apply {
        whenever(this.androidProject).thenReturn(androidProject)
        whenever(getBuildType(debugVariant)).thenReturn(debugContainer)
        whenever(getBuildType(releaseVariant)).thenReturn(releaseContainer)
      }

    assertThat(token.isPseudoLocalesEnabled(model, "com.example.app", "app")).isEqualTo(PseudoLocalesState.ENABLED)
    assertThat(token.isPseudoLocalesEnabled(model, "com.example.app.release", "app")).isEqualTo(PseudoLocalesState.DISABLED)
  }
}
