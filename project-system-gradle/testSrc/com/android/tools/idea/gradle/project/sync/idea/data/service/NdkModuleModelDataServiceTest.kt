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
package com.android.tools.idea.gradle.project.sync.idea.data.service

import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.project.entities.getNdkModuleModel
import com.android.tools.idea.gradle.project.facet.ndk.NdkFacet
import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.android.tools.idea.projectsystem.gradle.getMainModule
import com.android.tools.idea.testing.AndroidModuleModelBuilder
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.Facets
import com.android.tools.idea.testing.JavaModuleModelBuilder
import com.android.tools.idea.testing.buildNdkModelStub
import com.android.tools.idea.testing.gradleModule
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProviderImpl
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.After
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class NdkModuleModelDataServiceTest {
  private val projectRule = AndroidProjectRule.withAndroidModels()

  @get:Rule val rule = RuleChain(projectRule, EdtRule())

  private val project
    get() = projectRule.project

  @After
  fun tearDown() {
    project.gradleModule(":app")?.let { Facets.deleteNdkFacetIfExists(it) }
  }

  @Test
  fun testGetResolvesHolderAndMainModulesAndRemoveDataClearsEntity() {
    projectRule.setupProjectFrom(
      JavaModuleModelBuilder.rootModuleBuilder,
      AndroidModuleModelBuilder(
        ":app",
        "debug",
        AndroidProjectBuilder(
          projectType = { IdeAndroidProjectType.PROJECT_TYPE_APP },
          ndkModel = { buildNdkModelStub() },
        ),
      ),
    )

    val holderModule = project.gradleModule(":app")!!
    val mainModule = holderModule.getMainModule()
    assertThat(mainModule).isNotEqualTo(holderModule)

    val modelFromHolder = NdkModuleModel.get(holderModule)
    val modelFromMain = NdkModuleModel.get(mainModule)
    assertThat(modelFromHolder).isNotNull()
    assertThat(modelFromMain).isEqualTo(modelFromHolder)
    assertThat(NdkFacet.getInstance(holderModule)?.ndkModuleModel).isEqualTo(modelFromHolder)

    val dataService = NdkModuleModelDataService()
    val modelsProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(project)
    val projectData = ProjectData(GradleConstants.SYSTEM_ID, project.name, project.basePath!!, project.basePath!!)
    dataService.removeData({ listOf(holderModule) }, emptyList(), projectData, project, modelsProvider)
    runWriteAction { modelsProvider.commit() }

    assertThat(NdkFacet.getInstance(holderModule)).isNull()
    assertThat(NdkModuleModel.get(holderModule)).isNull()
    assertThat(NdkModuleModel.get(mainModule)).isNull()
  }

  @Test
  fun testDeleteNdkFacetIfExistsAlsoRemovesNdkModuleModelEntity() {
    projectRule.setupProjectFrom(
      JavaModuleModelBuilder.rootModuleBuilder,
      AndroidModuleModelBuilder(
        ":app",
        "debug",
        AndroidProjectBuilder(
          projectType = { IdeAndroidProjectType.PROJECT_TYPE_APP },
          ndkModel = { buildNdkModelStub() },
        ),
      ),
    )

    val holderModule = project.gradleModule(":app")!!
    val mainModule = holderModule.getMainModule()
    assertThat(NdkModuleModel.get(holderModule)).isNotNull()
    assertThat(NdkModuleModel.get(mainModule)).isNotNull()

    Facets.deleteNdkFacetIfExists(holderModule)

    assertThat(NdkFacet.getInstance(holderModule)).isNull()
    assertThat(NdkModuleModel.get(holderModule)).isNull()
    assertThat(NdkModuleModel.get(mainModule)).isNull()
  }

  @Test
  fun testGetNdkModuleModelReadsUncommittedStorageBeforeCommit() {
    projectRule.setupProjectFrom(
      JavaModuleModelBuilder.rootModuleBuilder,
      AndroidModuleModelBuilder(
        ":app",
        "debug",
        AndroidProjectBuilder(
          projectType = { IdeAndroidProjectType.PROJECT_TYPE_APP },
          ndkModel = { buildNdkModelStub() },
        ),
      ),
    )

    val holderModule = project.gradleModule(":app")!!
    val mainModule = holderModule.getMainModule()
    val originalModel = NdkModuleModel.get(holderModule)!!

    // Clear committed state so the committed snapshot has no NdkModuleModel.
    Facets.deleteNdkFacetIfExists(holderModule)
    assertThat(NdkModuleModel.get(holderModule)).isNull()

    val dataService = NdkModuleModelDataService()
    val modelsProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(project)
    val node = DataNode(AndroidProjectKeys.NDK_MODEL, originalModel, null)
    dataService.importData(listOf(node), project, modelsProvider, mapOf(holderModule.name to node))

    // Before commit(), committed snapshot reads still return null while EntityStorage.getNdkModuleModel reads the uncommitted builder.
    val uncommittedStorage = (modelsProvider as IdeModifiableModelsProviderImpl).actualStorageBuilder
    assertThat(NdkModuleModel.get(holderModule)).isNull()
    assertThat(uncommittedStorage.getNdkModuleModel(holderModule)).isEqualTo(originalModel)
    assertThat(uncommittedStorage.getNdkModuleModel(mainModule)).isEqualTo(originalModel)

    runWriteAction { modelsProvider.commit() }
    assertThat(NdkModuleModel.get(holderModule)).isEqualTo(originalModel)
    assertThat(NdkModuleModel.get(mainModule)).isEqualTo(originalModel)
  }
}
