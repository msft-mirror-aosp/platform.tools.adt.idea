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
package com.android.tools.idea.startup

import com.android.tools.idea.IdeInfo
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.tests.IdeaTestSuiteBase
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.workspaceModel.ide.OptionalExclusionContributor
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Suite

/**
 * Suite entry point for `//tools/adt/idea/android:AndroidStudioOptionalExclusionTest`, which runs [AndroidStudioOptionalExclusionTest] with
 * the bundled CIDR plugins on the runtime classpath without adding CIDR plugins to `intellij.android.core.tests`.
 */
@RunWith(Suite::class)
@Suite.SuiteClasses(AndroidStudioOptionalExclusionTest::class)
class AndroidStudioOptionalExclusionTestSuite : IdeaTestSuiteBase()

/**
 * Ensures `CidrOptionalExclusionContributor` is unregistered in Android Studio so that "Mark Directory As -> Excluded" and "Cancel
 * Exclusion" work on project directories (b/590985080).
 *
 * Run via `//tools/adt/idea/android:AndroidStudioOptionalExclusionTest` so `com.intellij.cidr.base` is loaded on the runtime classpath.
 *
 * Note: This test relies on [AndroidStudioInitializer] having already run at application startup and does not mutate application-level
 * extension points.
 */
class AndroidStudioOptionalExclusionTest {
  @get:Rule val projectRule = AndroidProjectRule.onDisk()

  @Test
  fun testMarkDirectoryAsExcludedAndCancelExclusion() {
    Assume.assumeTrue(IdeInfo.getInstance().isAndroidStudio)
    assertWithMessage("Expected com.intellij.cidr.base to be loaded so CidrOptionalExclusionContributor unregistration is exercised")
      .that(PluginManagerCore.isLoaded(PluginId.getId("com.intellij.cidr.base")))
      .isTrue()

    val ep = ExtensionPointName<OptionalExclusionContributor>("com.intellij.workspaceModel.optionalExclusionContributor")
    assertThat(ep.extensionList.map { it.javaClass.name }).doesNotContain("com.jetbrains.cidr.project.CidrOptionalExclusionContributor")

    val module = projectRule.module
    val project = projectRule.project
    val contentRoot = ModuleRootManager.getInstance(module).contentRoots.first()
    val excludedDir = runWriteActionAndWait { contentRoot.createChildDirectory(this, "excludedSubDir") }

    val dataContext =
      SimpleDataContext.builder()
        .add(CommonDataKeys.PROJECT, project)
        .add(PlatformCoreDataKeys.MODULE, module)
        .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(excludedDir))
        .build()

    verifyExcludeAndCancel(excludedDir, module, dataContext)
  }

  @Test
  fun testMarkDirectoryAsExcludedAcrossGradleModuleHierarchy() {
    Assume.assumeTrue(IdeInfo.getInstance().isAndroidStudio)
    assertWithMessage("Expected com.intellij.cidr.base to be loaded so CidrOptionalExclusionContributor unregistration is exercised")
      .that(PluginManagerCore.isLoaded(PluginId.getId("com.intellij.cidr.base")))
      .isTrue()

    val project = projectRule.project
    val rootModule = projectRule.module
    val rootContentDir = ModuleRootManager.getInstance(rootModule).contentRoots.first()

    lateinit var holderModule: Module
    lateinit var mainSourceSetModule: Module
    lateinit var rootFoo: VirtualFile
    lateinit var appFoo: VirtualFile
    lateinit var mainFoo: VirtualFile

    runWriteActionAndWait {
      rootFoo = rootContentDir.createChildDirectory(this, "foo")
      val appDir = rootContentDir.createChildDirectory(this, "app")
      appFoo = appDir.createChildDirectory(this, "foo")
      val srcDir = appDir.createChildDirectory(this, "src")
      val mainDir = srcDir.createChildDirectory(this, "main")
      mainFoo = mainDir.createChildDirectory(this, "foo")

      val moduleManager = ModuleManager.getInstance(project)
      val moduleTypeId = JavaModuleType.getModuleType().id
      holderModule = moduleManager.newModule("${rootContentDir.path}/app.iml", moduleTypeId)
      mainSourceSetModule = moduleManager.newModule("${rootContentDir.path}/app.main.iml", moduleTypeId)
    }

    ModuleRootModificationUtil.addContentRoot(holderModule, appFoo.parent)
    ModuleRootModificationUtil.addContentRoot(mainSourceSetModule, mainFoo.parent)

    // Simulate ProjectViewPane (no explicit MODULE in DataContext; resolved via ProjectFileIndex).
    for ((dir, expectedModule) in listOf(rootFoo to rootModule, appFoo to holderModule, mainFoo to mainSourceSetModule)) {
      val dataContext =
        SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(dir)).build()
      verifyExcludeAndCancel(dir, expectedModule, dataContext)
    }
  }

  private fun verifyExcludeAndCancel(targetDir: VirtualFile, expectedOwnerModule: Module, dataContext: DataContext) {
    val project = projectRule.project
    val actionManager = ActionManager.getInstance()
    val markExclude = actionManager.getAction("MarkExcludeRoot")
    val unmarkRoot = actionManager.getAction("UnmarkRoot")

    val excludePresentation = Presentation()
    val excludeEvent =
      AnActionEvent.createEvent(markExclude, dataContext, excludePresentation, ActionPlaces.PROJECT_VIEW_POPUP, ActionUiKind.POPUP, null)
    runReadAction { markExclude.update(excludeEvent) }
    assertThat(excludePresentation.isEnabledAndVisible).isTrue()

    ApplicationManager.getApplication().invokeAndWait {
      markExclude.actionPerformed(excludeEvent)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    assertThat(runReadAction { ProjectFileIndex.getInstance(project).isExcluded(targetDir) }).isTrue()
    assertThat(ModuleRootManager.getInstance(expectedOwnerModule).excludeRoots).asList().contains(targetDir)

    val unmarkPresentation = Presentation()
    val unmarkEvent =
      AnActionEvent.createEvent(unmarkRoot, dataContext, unmarkPresentation, ActionPlaces.PROJECT_VIEW_POPUP, ActionUiKind.POPUP, null)
    runReadAction { unmarkRoot.update(unmarkEvent) }
    assertThat(unmarkPresentation.isEnabledAndVisible).isTrue()

    ApplicationManager.getApplication().invokeAndWait {
      unmarkRoot.actionPerformed(unmarkEvent)
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    assertThat(runReadAction { ProjectFileIndex.getInstance(project).isExcluded(targetDir) }).isFalse()
    assertThat(ModuleRootManager.getInstance(expectedOwnerModule).excludeRoots).asList().doesNotContain(targetDir)
  }
}
