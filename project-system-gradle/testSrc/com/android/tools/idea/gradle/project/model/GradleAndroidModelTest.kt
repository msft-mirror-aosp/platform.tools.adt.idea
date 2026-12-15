/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.idea.gradle.project.model

import com.android.projectmodel.DynamicResourceValue
import com.android.resources.ResourceType
import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.model.impl.IdeBasicVariantImpl
import com.android.tools.idea.gradle.model.impl.IdeClassFieldImpl
import com.android.tools.idea.gradle.project.sync.InternedModels
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class GradleAndroidModelTest {

  @get:Rule val applicationRule = ApplicationRule()

  @Test
  fun testClassFieldsToDynamicResourceValues() {
    val input =
      mapOf(
        "foo" to IdeClassFieldImpl(type = ResourceType.STRING.getName(), name = "foo", value = "baz"),
        "foo2" to IdeClassFieldImpl(type = ResourceType.INTEGER.getName(), name = "foo2", value = "123"),
      )
    val output = classFieldsToDynamicResourceValues(input)

    val expectedOutput =
      mapOf("foo" to DynamicResourceValue(ResourceType.STRING, "baz"), "foo2" to DynamicResourceValue(ResourceType.INTEGER, "123"))

    assertThat(output).isEqualTo(expectedOutput)
  }

  @Test
  fun testKmpModelWithNullBuildType() {
    val model = createModelWithNullBuildType(IdeAndroidProjectType.PROJECT_TYPE_KOTLIN_MULTIPLATFORM, variantName = "androidMain")

    assertThat(model.selectedVariant.buildType).isNull()
    assertThat(model.selectedBasicVariant.buildType).isNull()
    assertThat(model.getBuildType(model.selectedBasicVariant)).isNull()
    assertThat(model.isDebuggable).isTrue()
    assertThat(model.filteredDebuggableVariants).containsExactly("androidMain")
    assertThat(model.activeSourceProviders).isNotEmpty()
  }

  @Test
  fun testNonKmpModelWithNullBuildType() {
    val model = createModelWithNullBuildType(IdeAndroidProjectType.PROJECT_TYPE_LIBRARY, variantName = "main")

    assertThat(model.selectedVariant.buildType).isNull()
    assertThat(model.selectedBasicVariant.buildType).isNull()
    assertThat(model.getBuildType(model.selectedBasicVariant)).isNull()
    assertThat(model.isDebuggable).isFalse()
    assertThat(model.filteredDebuggableVariants).isEmpty()
    assertThat(model.activeSourceProviders).isNotEmpty()
  }

  private fun createModelWithNullBuildType(projectType: IdeAndroidProjectType, variantName: String): GradleAndroidModel {
    val rootDir = File("/tmp/project")
    val moduleDir = File(rootDir, "lib")
    val built =
      AndroidProjectBuilder(projectType = { projectType })
        .build()
        .invoke("projectName", ":lib", rootDir, moduleDir, "9.0.0", InternedModels(buildRootDirectory = null))
    val variant = built.variants.first().copy(name = variantName, displayName = variantName, buildType = null)
    val basicVariant = IdeBasicVariantImpl(name = variantName, applicationId = null, testApplicationId = null, buildType = null, hideInStudio = false)
    val androidProject =
      built.androidProject.copy(
        multiVariantData = built.androidProject.multiVariantData?.copy(buildTypes = emptyList()),
        basicVariants = listOf(basicVariant),
        coreVariants = listOf(variant),
        defaultVariantName = variantName,
      )
    return GradleAndroidModel.create(
      GradleAndroidModelData.create(
        moduleName = "lib",
        rootDirPath = moduleDir,
        androidProject = androidProject,
        declaredDependencies = built.declaredDependencies,
        cachedVariants = listOf(variant),
        variantName = variantName,
      )
    )
  }
}
