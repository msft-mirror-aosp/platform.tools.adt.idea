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
package com.android.tools.idea.gradle.structure.model.android

import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.model.WellKnownIdeArtifactName
import com.android.tools.idea.gradle.model.impl.IdeAndroidProjectImpl
import com.android.tools.idea.gradle.model.impl.IdeVariantImpl
import com.android.tools.idea.gradle.project.model.GradleAndroidDependencyModelImpl
import com.android.tools.idea.gradle.structure.model.PsProject
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class PsResolvedVariantCollectionUnitTest {

  @Test
  fun includesVariantWithNullBuildType() {
    val kmpVariant =
      mock<IdeVariantImpl>().apply {
        whenever(name).thenReturn("androidMain")
        whenever(buildType).thenReturn(null)
        whenever(productFlavors).thenReturn(emptyList())
      }
    val androidProject =
      mock<IdeAndroidProjectImpl>().apply {
        whenever(projectType).thenReturn(IdeAndroidProjectType.PROJECT_TYPE_KOTLIN_MULTIPLATFORM)
      }
    val gradleAndroidModel =
      mock<GradleAndroidDependencyModelImpl>().apply {
        whenever(this.androidProject).thenReturn(androidProject)
        whenever(variantsWithDependencies).thenReturn(listOf(kmpVariant))
      }
    val module =
      PsAndroidModule(mock<PsProject>(), ":kmpLib").apply {
        init("kmpLib", null, gradleAndroidModel, null, null, null)
      }

    val expectedKey = PsVariantKey(buildType = null, productFlavors = emptyList(), name = "androidMain")
    assertThat(module.isKmpModule).isTrue()
    assertThat(module.resolvedVariants.map { it.key }).containsExactly(expectedKey)

    val variant = module.findVariant(expectedKey)!!
    assertThat(variant.name).isEqualTo("androidMain")
    assertThat(variant.buildTypeName).isNull()
    assertThat(variant.buildType).isNull()
    assertThat(variant.resolvedModel).isSameAs(kmpVariant)

    val mainArtifact = PsAndroidArtifact(variant, WellKnownIdeArtifactName.MAIN)
    assertThat(mainArtifact.possibleConfigurationNames).containsExactly("compile", "api", "implementation")
  }
}
