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

import com.android.tools.idea.gradle.model.impl.IdeModuleWellKnownSourceSet
import com.android.tools.idea.gradle.project.entities.GradleProjectPathEntity
import com.android.tools.idea.gradle.project.entities.GradleProjectPathEntitySource
import com.android.tools.idea.gradle.project.entities.gradleProjectPath
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.ExternalSystemModuleDataIndex
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsDataStorage
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Key
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.externalSystem.impl.workspaceModel.ExternalProjectEntityId
import com.intellij.platform.workspace.jps.entities.ExternalSystemModuleOptionsEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.exModuleOptions
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.testFramework.RunsInEdt
import org.jetbrains.plugins.gradle.execution.build.CachedModuleDataFinder
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntityId
import org.jetbrains.plugins.gradle.model.projectModel.GradleModuleEntity
import org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntityId
import org.jetbrains.plugins.gradle.model.projectModel.gradleModuleEntity
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.gradleIdentityPath
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class GradleIdentityPathTest {

  @get:Rule val projectRule = AndroidProjectRule.onDisk().onEdt()

  private val project
    get() = projectRule.project

  // Reflective access to private ExternalSystemModuleDataIndex.MODULE_NODE_KEY; fails loudly with NoSuchFieldException if renamed.
  @Suppress("UNCHECKED_CAST")
  private val moduleNodeCacheKey: Key<CachedValue<Map<String, DataNode<out ModuleData>>>>
    get() {
      val field = ExternalSystemModuleDataIndex::class.java.getDeclaredField("MODULE_NODE_KEY")
      field.isAccessible = true
      return field.get(ExternalSystemModuleDataIndex) as Key<CachedValue<Map<String, DataNode<out ModuleData>>>>
    }

  private fun createExtraModule(name: String): Module = runWriteAction {
    ModuleManager.getInstance(project).newModule(project.basePath + "/$name.iml", JavaModuleType.getModuleType().id)
  }

  private fun attachGradleProjectPath(module: Module, path: GradleProjectPath) {
    runWriteAction {
      WorkspaceModel.getInstance(project).updateProjectModel("Attach GradleProjectPath") { storage ->
        val moduleEntity = storage.resolve(ModuleId(module.name))!!
        storage.modifyModuleEntity(moduleEntity) {
          this.gradleProjectPath = GradleProjectPathEntity(path, GradleProjectPathEntitySource)
        }
      }
    }
  }

  private fun attachGradleModuleEntity(
    module: Module,
    rootProjectPath: String,
    buildUrlPath: String,
    identityPath: String,
  ) {
    val workspaceModel = WorkspaceModel.getInstance(project)
    val buildUrl = workspaceModel.getVirtualFileUrlManager().fromPath(buildUrlPath)
    val projectId =
      GradleProjectEntityId(
        buildId = GradleBuildEntityId(ExternalProjectEntityId(rootProjectPath), buildUrl),
        identityPath = identityPath,
      )
    runWriteAction {
      workspaceModel.updateProjectModel("Attach GradleModuleEntity") { storage ->
        val moduleEntity = storage.resolve(ModuleId(module.name))!!
        storage.modifyModuleEntity(moduleEntity) {
          this.gradleModuleEntity = GradleModuleEntity(projectId, moduleEntity.entitySource)
        }
      }
    }
  }

  private fun attachExternalSystemOptions(
    module: Module,
    rootProjectPath: String,
    linkedProjectPath: String,
    linkedProjectId: String,
    moduleType: String? = null,
  ) {
    runWriteAction {
      WorkspaceModel.getInstance(project).updateProjectModel("Attach ExternalSystemModuleOptions") { storage ->
        val moduleEntity = storage.resolve(ModuleId(module.name))!!
        storage.modifyModuleEntity(moduleEntity) {
          this.exModuleOptions =
            ExternalSystemModuleOptionsEntity(moduleEntity.entitySource) {
              externalSystem = GradleConstants.SYSTEM_ID.id
              this.rootProjectPath = rootProjectPath
              this.linkedProjectPath = linkedProjectPath
              this.linkedProjectId = linkedProjectId
              this.externalSystemModuleType = moduleType
            }
        }
      }
    }
  }

  private fun populateExternalProjectsDataStorage(
    rootProjectPath: String,
    moduleId: String,
    moduleName: String,
    moduleProjectPath: String,
    identityPath: String,
  ) {
    val projectData = ProjectData(GradleConstants.SYSTEM_ID, "project", rootProjectPath, rootProjectPath)
    val projectNode = DataNode(ProjectKeys.PROJECT, projectData, null)
    val moduleData =
      ModuleData(
          moduleId,
          GradleConstants.SYSTEM_ID,
          JavaModuleType.getModuleType().id,
          moduleName,
          moduleProjectPath,
          moduleProjectPath,
        )
        .apply { gradleIdentityPath = identityPath }
    projectNode.createChild(ProjectKeys.MODULE, moduleData)
    ExternalProjectsDataStorage.getInstance(project)
      .update(InternalExternalProjectInfo(GradleConstants.SYSTEM_ID, rootProjectPath, projectNode))
  }

  @Test
  fun testHolderResolvesFromWorkspaceModelWhenDataStorageEmptyOrIndexPoisoned() {
    val rootProjectPath = "/project"
    val holder = createExtraModule("root")
    attachExternalSystemOptions(holder, rootProjectPath, rootProjectPath, "root")
    attachGradleModuleEntity(holder, rootProjectPath, rootProjectPath, ":")

    // Verify WorkspaceModel path resolves with empty ExternalProjectsDataStorage and does not touch ExternalSystemModuleDataIndex.
    assertThat(project.getUserData(moduleNodeCacheKey)).isNull()
    assertThat(holder.getGradleIdentityPath()).isEqualTo(":")
    assertThat(project.getUserData(moduleNodeCacheKey)).isNull()

    // Simulate ExternalSystemModuleDataIndex poisoned with an empty map stamped at the post-update modification count.
    populateExternalProjectsDataStorage(rootProjectPath, "root", "root", rootProjectPath, ":")
    val poisonedCache =
      CachedValuesManager.getManager(project)
        .createCachedValue(
          {
            CachedValueProvider.Result.create(
              emptyMap<String, DataNode<out ModuleData>>(),
              ExternalProjectsDataStorage.getInstance(project),
            )
          },
          false,
        )
    project.putUserData(moduleNodeCacheKey, poisonedCache)
    poisonedCache.value // stamp with current ExternalProjectsDataStorage modification count

    // Confirm CachedModuleDataFinder sees the poisoned empty cache, while getGradleIdentityPath() still succeeds via WorkspaceModel.
    assertThat(CachedModuleDataFinder.getGradleModuleData(holder)).isNull()
    assertThat(holder.getGradleIdentityPath()).isEqualTo(":")
  }

  @Test
  fun testSourceSetModulesResolveViaHolderGradleModuleEntityAcrossCompositeAndMultiRoot() {
    // Pure Java source set in an included build of project1 (no LinkedAndroidGradleModuleGroup).
    val root1 = "/project1"
    val includedBuild1 = "/project1/includedLib1"
    val includedHolder1 = createExtraModule("includedLib1.app")
    val includedMain1 = createExtraModule("includedLib1.app.main")
    val includedTest1 = createExtraModule("includedLib1.app.test")
    val holderPath1 = GradleHolderProjectPath(includedBuild1, ":app")

    attachGradleModuleEntity(includedHolder1, root1, includedBuild1, ":includedLib1:app")
    attachGradleProjectPath(includedHolder1, holderPath1)
    attachGradleProjectPath(includedMain1, holderPath1.toSourceSetPath(IdeModuleWellKnownSourceSet.MAIN))
    attachGradleProjectPath(includedTest1, holderPath1.toSourceSetPath(IdeModuleWellKnownSourceSet.UNIT_TEST))
    attachExternalSystemOptions(
      includedMain1,
      root1,
      "$includedBuild1/app",
      ":includedLib1:app:main",
      GradleConstants.GRADLE_SOURCE_SET_MODULE_TYPE_KEY,
    )

    // Second linked Gradle root with colliding Gradle project path ":app" and source set "main", disambiguated by buildRoot.
    val root2 = "/project2"
    val includedBuild2 = "/project2/includedLib2"
    val includedHolder2 = createExtraModule("includedLib2.app")
    val includedMain2 = createExtraModule("includedLib2.app.main")
    val holderPath2 = GradleHolderProjectPath(includedBuild2, ":app")

    attachGradleModuleEntity(includedHolder2, root2, includedBuild2, ":includedLib2:app")
    attachGradleProjectPath(includedHolder2, holderPath2)
    attachGradleProjectPath(includedMain2, holderPath2.toSourceSetPath(IdeModuleWellKnownSourceSet.MAIN))
    attachExternalSystemOptions(
      includedMain2,
      root2,
      "$includedBuild2/app",
      ":includedLib2:app:main",
      GradleConstants.GRADLE_SOURCE_SET_MODULE_TYPE_KEY,
    )

    assertThat(project.getUserData(moduleNodeCacheKey)).isNull()
    assertThat(includedHolder1.getGradleIdentityPath()).isEqualTo(":includedLib1:app")
    assertThat(includedMain1.getGradleIdentityPath()).isEqualTo(":includedLib1:app")
    assertThat(includedTest1.getGradleIdentityPath()).isEqualTo(":includedLib1:app")
    assertThat(includedHolder2.getGradleIdentityPath()).isEqualTo(":includedLib2:app")
    assertThat(includedMain2.getGradleIdentityPath()).isEqualTo(":includedLib2:app")
    assertThat(project.getUserData(moduleNodeCacheKey)).isNull()
  }

  @Test
  fun testFallbackToCachedModuleDataFinderWhenGradleModuleEntityAbsent() {
    val rootProjectPath = "/legacyProject"
    val buildSrcPath = "$rootProjectPath/buildSrc"
    val buildSrcHolder = createExtraModule("buildSrc")
    val buildSrcMain = createExtraModule("buildSrc.main")

    // Neither module has GradleModuleEntity (simulating non-phased sync / buildSrc).
    val buildSrcHolderPath = GradleHolderProjectPath(buildSrcPath, ":")
    attachGradleProjectPath(buildSrcHolder, buildSrcHolderPath)
    attachGradleProjectPath(buildSrcMain, buildSrcHolderPath.toSourceSetPath(IdeModuleWellKnownSourceSet.MAIN))
    attachExternalSystemOptions(buildSrcHolder, rootProjectPath, buildSrcPath, "project:buildSrc")
    attachExternalSystemOptions(
      buildSrcMain,
      rootProjectPath,
      buildSrcPath,
      "project:buildSrc:main",
      GradleConstants.GRADLE_SOURCE_SET_MODULE_TYPE_KEY,
    )
    populateExternalProjectsDataStorage(rootProjectPath, "project:buildSrc", "buildSrc", buildSrcPath, ":buildSrc")

    assertThat(buildSrcHolder.getGradleIdentityPath()).isEqualTo(":buildSrc")
    assertThat(buildSrcMain.getGradleIdentityPath()).isEqualTo(":buildSrc")
  }

  @Test
  fun testNonGradleAndDisposedModulesReturnNull() {
    val plainModule = createExtraModule("plain")
    assertThat(plainModule.getGradleIdentityPath()).isNull()

    val tempModule = createExtraModule("temp")
    attachGradleModuleEntity(tempModule, "/project", "/project", ":temp")
    attachGradleProjectPath(tempModule, GradleHolderProjectPath("/project", ":temp"))
    assertThat(tempModule.getGradleIdentityPath()).isEqualTo(":temp")

    runWriteAction { ModuleManager.getInstance(project).disposeModule(tempModule) }
    assertThat(tempModule.getGradleIdentityPath()).isNull()
  }
}
