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
package com.android.tools.idea.gradle.project.sync.runsGradleOpenProjectTest

import com.android.SdkConstants.GRADLE_LATEST_VERSION
import com.android.tools.idea.gradle.project.sync.GradleSyncInvoker
import com.android.tools.idea.gradle.project.sync.GradleSyncState
import com.android.tools.idea.gradle.project.sync.idea.isResilientSyncEnabled
import com.android.tools.idea.gradle.project.sync.snapshots.AndroidCoreTestProject
import com.android.tools.idea.gradle.project.sync.snapshots.PreparedTestProject
import com.android.tools.idea.gradle.project.sync.snapshots.TestProject
import com.android.tools.idea.gradle.project.sync.snapshots.TestProjectDefinition.Companion.prepareTestProject
import com.android.tools.idea.gradle.util.GradleWrapper
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager
import com.android.tools.idea.projectsystem.getProjectSystem
import com.android.tools.idea.projectsystem.gradle.getMainModule
import com.android.tools.idea.sdk.AndroidSdks
import com.android.tools.idea.testartifacts.instrumented.AndroidTestRunConfiguration
import com.android.tools.idea.testing.AndroidGradleTests
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.IntegrationTestEnvironmentRule
import com.android.tools.idea.testing.OpenPreparedProjectOptions
import com.android.tools.idea.testing.fileUnderGradleRoot
import com.android.tools.idea.testing.gradleModule
import com.android.tools.idea.testing.requestSyncAndWait
import com.android.tools.idea.testing.saveAndDump
import com.android.tools.idea.testing.verifySyncSkipped
import com.android.tools.idea.testing.verifySyncSuccessful
import com.android.tools.idea.testing.withoutKtsRelatedIndexing
import com.google.common.truth.Expect
import com.google.common.truth.Truth
import com.intellij.execution.RunManagerEx
import com.intellij.execution.configurations.ModuleBasedConfiguration
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.ExternalStorageConfigurationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.doNotEnableExternalStorageByDefaultInTests
import com.intellij.openapi.project.getExternalConfigurationDir
import com.intellij.openapi.project.projectsDataDir
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.JdkOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootManagerEx
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.testFramework.utils.io.deleteRecursively
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheImpl
import java.io.File
import java.nio.file.Path
import org.gradle.util.GradleVersion
import org.jetbrains.android.facet.AndroidFacet
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class OpenProjectIntegrationTest {
  @get:Rule val projectRule: IntegrationTestEnvironmentRule = AndroidProjectRule.withIntegrationTestEnvironment()

  @get:Rule val expect = Expect.createAndEnableStackTrace()!!

  @Before
  fun setUp() {
    WorkspaceModelCacheImpl.forceEnableCaching(projectRule.testRootDisposable)
  }

  @After
  fun tearDown() {
    AndroidGradleTests.restoreJdk()
  }

  @Test
  fun testReopenProject() {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val before = preparedProject.open { project -> project.saveAndDump() }
    val after = preparedProject.open { project ->
      verifySyncSkipped(project, projectRule.testRootDisposable)
      project.saveAndDump()
    }
    Truth.assertThat(after).isEqualTo(before)
  }

  @Test
  fun testReopenProject_kmpWithJs() {
    val preparedProject = projectRule.prepareTestProject(TestProject.KOTLIN_MULTIPLATFORM_WITHJS)
    val before = preparedProject.open { project -> project.saveAndDump() }
    val after = preparedProject.open { project ->
      verifySyncSkipped(project, projectRule.testRootDisposable)
      project.saveAndDump()
    }
    Truth.assertThat(after).isEqualTo(before)
  }

  @Ignore("b/364570943")
  @Test
  fun testReopenProject_kmpWithAndroid() {
    val preparedProject = projectRule.prepareTestProject(TestProject.ANDROID_KOTLIN_MULTIPLATFORM)
    val before =
      preparedProject.open(updateOptions = OpenPreparedProjectOptions::withoutKtsRelatedIndexing) { project -> project.saveAndDump() }
    val after =
      preparedProject.open(updateOptions = OpenPreparedProjectOptions::withoutKtsRelatedIndexing) { project ->
        verifySyncSkipped(project, projectRule.testRootDisposable)
        project.saveAndDump()
      }
    Truth.assertThat(after).isEqualTo(before)
  }

  @Test
  fun testReopenProject_withCustomEntry() {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val before = preparedProject.open { project ->
      runWriteActionAndWait {
        val appMainModule = project.gradleModule(":app")!!.getMainModule()
        val modifieableModule = ModuleRootManagerEx.getInstanceEx(appMainModule).modifiableModel
        val abc = appMainModule.fileUnderGradleRoot("src")!!.createChildDirectory("test", "abc")
        modifieableModule.addContentEntry(abc)
        modifieableModule.commit()
      }
      project.saveAndDump()
    }
    val after = preparedProject.open { project ->
      verifySyncSkipped(project, projectRule.testRootDisposable)
      project.saveAndDump()
    }
    Truth.assertThat(after).isEqualTo(before)
  }

  @Test
  fun testReimportProject() {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val before = preparedProject.open { project -> project.saveAndDump() }
    FileUtil.delete(File(preparedProject.root, ".idea"))
    projectsDataDir.deleteRecursively()

    val after = preparedProject.open { project ->
      // Synced again.
      verifySyncSuccessful(project, projectRule.testRootDisposable)
      project.saveAndDump()
    }
    Truth.assertThat(after).isEqualTo(before)
  }

  @Test
  fun testReopenKaptProject() {
    val preparedProject = projectRule.prepareTestProject(TestProject.KOTLIN_KAPT)
    val before = preparedProject.open { project -> project.saveAndDump() }
    val after = preparedProject.open { project ->
      verifySyncSkipped(project, projectRule.testRootDisposable)
      project.saveAndDump()
    }
    Truth.assertThat(after).isEqualTo(before)
  }

  @Test
  fun testReopenProjectAfterFailedSync() {
    // TODO(IDEA-396700): Re-enable once resilient sync preserves previously synced modules when re-sync fails with no resolved models.
    assumeFalse(
      "Disabled for resilient sync: failed re-sync with no resolved models clears previously synced modules (IDEA-396700)",
      isResilientSyncEnabled(GradleVersion.version(GRADLE_LATEST_VERSION)),
    )
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val buildFile = VfsUtil.findFileByIoFile(preparedProject.root.resolve("app/build.gradle"), true)!!

    val (snapshots, lastSyncFinishedTimestamp) =
      preparedProject.open { project ->
        // Beginning with Gradle 8.11.1, the build dir exists after the project's sync failure below. This behavior is consistent, so we add
        // the build dir to `initial` here to properly test the assertion below that the snapshots are the same
        val buildDir = File(project.getBasePath(), "build")
        buildDir.mkdirs()
        val initial = project.saveAndDump()
        runWriteActionAndWait { buildFile.setBinaryContent("*bad*".toByteArray()) }
        AndroidGradleTests.syncProject(project, GradleSyncInvoker.Request.testRequest()) {
          // Do not check status.
        }
        Truth.assertThat(project.getProjectSystem().getSyncManager().getLastSyncResult())
          .isEqualTo(ProjectSystemSyncManager.SyncResult.FAILURE)
        (initial to project.saveAndDump()) to GradleSyncState.getInstance(project).lastSyncFinishedTimeStamp
      }
    val (initial, before) = snapshots
    val after =
      preparedProject.open(
        updateOptions = {
          it.copy(
            verifyOpened = { project ->
              Truth.assertThat(project.getProjectSystem().getSyncManager().getLastSyncResult())
                .isEqualTo(ProjectSystemSyncManager.SyncResult.FAILURE)
            }
          )
        }
      ) { project ->
        // Make sure we tried to sync.
        Truth.assertThat(GradleSyncState.getInstance(project).lastSyncFinishedTimeStamp).isNotEqualTo(lastSyncFinishedTimestamp)
        project.saveAndDump()
      }
    Truth.assertThat(before).isEqualTo(initial)
    Truth.assertThat(after).isEqualTo(before)
  }

  @Test
  fun testReopenCompositeBuildProject() {
    val preparedProject = projectRule.prepareTestProject(TestProject.COMPOSITE_BUILD)
    val before = preparedProject.open { project -> project.saveAndDump() }
    val after = preparedProject.open { project ->
      verifySyncSkipped(project, projectRule.testRootDisposable)
      project.saveAndDump()
    }
    Truth.assertThat(after).isEqualTo(before)
  }

  @Test
  fun testReopenPsdSampleGroovy() {
    val preparedProject = projectRule.prepareTestProject(TestProject.PSD_SAMPLE_GROOVY)
    val before = preparedProject.open { project -> project.saveAndDump() }
    val after = preparedProject.open { project ->
      verifySyncSkipped(project, projectRule.testRootDisposable)
      project.saveAndDump()
    }
    Truth.assertThat(after).isEqualTo(before)
  }

  @Test
  fun testOpen36Project() {
    AndroidGradleTests.addJdk17ToTableButUseCurrent()
    doNotEnableExternalStorageByDefaultInTests {
      val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.RUN_APP_36)
      preparedProject.open { project ->
        // We now are switching all existing projects to external storage, test it here as RUN_APP_36 is exactly type of the
        // project affected by this problem (b/396390662). Check that setting was set on project load and
        // that project files are not preserved in the end of this test. Note that on this test original .iml files are preserved
        // because they are effectively stale, replaced by different ones in .idea/modules/ during project import.
        Truth.assertThat(ExternalStorageConfigurationManager.getInstance(project).isEnabled).isTrue()

        val androidTestRunConfiguration =
          RunManagerEx.getInstanceEx(project).allConfigurationsList.filterIsInstance<AndroidTestRunConfiguration>().singleOrNull()
        Truth.assertThat(androidTestRunConfiguration?.name).isEqualTo("All Tests Sub 36")

        val runConfigurations = RunManagerEx.getInstanceEx(project).allConfigurationsList.filterIsInstance<ModuleBasedConfiguration<*, *>>()
        // Existing run configuration will not be able to find the modules since we enabled qualified module names and module per source set
        // As such these existing configuration will be mapped to null and a new configuration for the app module created.
        // We don't remove this configuration to avoid losing importing config the user has set up.
        Truth.assertThat(runConfigurations.associate { it.name to it.configurationModule?.module?.name })
          .isEqualTo(mapOf("app" to "My36.app", "app.sub36" to "My36.app.sub36", "sub36" to null, "All Tests Sub 36" to null))
      }
      val projectImlFiles = collectProjectImlFiles(preparedProject)
      Truth.assertThat(projectImlFiles).isEmpty()
    }
  }

  @Test
  fun testOpen36ProjectWithoutModules() {
    runWriteActionAndWait { AndroidGradleTests.addJdk17ToTableButUseCurrent() }
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.RUN_APP_36)
    runWriteActionAndWait {
      val projectRootVirtualFile = VfsUtil.findFileByIoFile(preparedProject.root, false)!!
      projectRootVirtualFile.findFileByRelativePath(".idea/modules.xml")!!.delete("test")
      projectRootVirtualFile.findFileByRelativePath("app/app.iml")!!.delete("test")
      projectRootVirtualFile.findFileByRelativePath("app/sub36/sub36.iml")!!.delete("test")
      projectRootVirtualFile.findFileByRelativePath("My36.iml")!!.delete("test")
    }

    doNotEnableExternalStorageByDefaultInTests {
      preparedProject.open { project ->
        // We now are switching all existing projects to external storage, test it here as RUN_APP_36 is exactly type of the
        // project affected by this problem (b/396390662). Check that setting was set on project load and
        // that project files are not preserved in the end of this test.
        Truth.assertThat(ExternalStorageConfigurationManager.getInstance(project).isEnabled).isTrue()

        val runConfigurations = RunManagerEx.getInstanceEx(project).allConfigurationsList.filterIsInstance<ModuleBasedConfiguration<*, *>>()
        // Existing run configuration will not be able to find the modules since we enabled qualified module names.
        // As such these existing configuration will be mapped to null and a new configuration for the app module created.
        // We don't remove this configuration to avoid losing importing config the user has set up.
        Truth.assertThat(runConfigurations.associate { it.name to it.configurationModule?.module?.name })
          .isEqualTo(mapOf("app" to "My36.app", "app.sub36" to "My36.app.sub36", "sub36" to null, "All Tests Sub 36" to null))
      }

      val projectImlFiles = collectProjectImlFiles(preparedProject)
      Truth.assertThat(projectImlFiles).isEmpty()
    }
  }

  private fun collectProjectImlFiles(preparedProject: PreparedTestProject): List<VirtualFile> {
    return runReadAction {
      // Only look for files in .idea folder here because it contains all files what matters for the test.
      // module.xml is in .idea
      // *.iml created in .idea/modules
      // Existing .iml files outside '.idea' folder become stale on project opening replaced by new .iml files in .idea/modules.
      val projectRootVirtualFile = VfsUtil.findFileByIoFile(preparedProject.root, true)!!.findFileByRelativePath(".idea")!!
      VfsUtil.collectChildrenRecursively(projectRootVirtualFile).filter { it.name == "modules.xml" || it.extension == "iml" }
    }
  }

  @Test
  fun testReopenAndResync() {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val debugBefore = preparedProject.open { project: Project ->
      runWriteActionAndWait {
        // Modify the project build file to ensure the project is synced when opened.
        project.gradleModule(":")!!.fileUnderGradleRoot("build.gradle")!!.also { file ->
          file.setBinaryContent((String(file.contentsToByteArray()) + " // ").toByteArray())
        }
      }
      project.saveAndDump()
    }
    val reopenedDebug = preparedProject.open { project ->
      // TODO(b/146535390): Uncomment when sync required status survives restarts.
      //
      // assertThat(project.getProjectSystem().getSyncManager().getLastSyncResult()).isEqualTo(ProjectSystemSyncManager.SyncResult.SUCCESS)
      project.saveAndDump()
    }
    Truth.assertThat(reopenedDebug).isEqualTo(debugBefore)
  }

  @Test
  fun testResyncPsdDependency() {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.PSD_DEPENDENCY)
    preparedProject.open { project: Project ->
      val firstSync = project.saveAndDump()
      project.requestSyncAndWait()
      val secondSync = project.saveAndDump()
      Truth.assertThat(secondSync).isEqualTo(firstSync)
    }
  }

  @Test
  fun testGradleVersionAfterClose() {
    val preparedProjectA = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION, name = "A")
    val preparedProjectB = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION_PLUGINS_DSL, name = "B")
    val syncResult = preparedProjectA.open { A ->
      preparedProjectB.open { B ->
        runInEdtAndWait { ProjectManager.getInstance().closeAndDispose(A) }
        B.requestSyncAndWait()
        runInEdtAndWait {
          val wrapper = GradleWrapper.find(B)!!
          wrapper.updateDistribution(GradleVersion.version("7.999"))
        }

        AndroidGradleTests.syncProject(B, GradleSyncInvoker.Request.testRequest()) {
          // Do not check status.
        }
        B.getProjectSystem().getSyncManager().getLastSyncResult()
      }
    }
    Truth.assertThat(syncResult).isEqualTo(ProjectSystemSyncManager.SyncResult.FAILURE)
  }

  /** Regression tests for b/300512355. */
  @Test
  fun testReOpenWithCachesButNoModules() {
    val preparedProject = projectRule.prepareTestProject(TestProject.PSD_SAMPLE_GROOVY)
    val (before: String, externalConfigurationDir: Path) =
      preparedProject.open { project ->
        // TODO: b/457664571 - consider removing `ignoreModuleFileAndType = true` when fixed.
        Pair(project.saveAndDump(ignoreModuleFileAndType = true), project.getExternalConfigurationDir())
      }

    // Simulate corrupt external configuration caches
    externalConfigurationDir.deleteRecursively()

    val after = preparedProject.open { project ->
      verifySyncSuccessful(project, projectRule.testRootDisposable)
      project.saveAndDump(ignoreModuleFileAndType = true)
    }
    Truth.assertThat(after).isEqualTo(before)
  }

  /** Regression test for b/539890513. */
  @Test
  fun testReopenProjectWithRemovedAndroidSdk() {
    val preparedProject = projectRule.prepareTestProject(TestProject.SIMPLE_APPLICATION)
    val removedSdk = preparedProject.open { project ->
      val appModule = project.gradleModule(":app")!!
      val sdk = ModuleRootManager.getInstance(appModule).sdk!!
      Truth.assertThat(AndroidSdks.getInstance().isAndroidSdk(sdk)).isTrue()
      project.saveAndDump()
      sdk
    }
    val sdkBackup = removedSdk.clone() as Sdk
    try {
      // Simulate starting with a clean config (jdk.table.xml wiped) while external project caches remain.
      runWriteActionAndWait { ProjectJdkTable.getInstance().removeJdk(removedSdk) }

      preparedProject.open { project ->
        verifySyncSuccessful(project, projectRule.testRootDisposable)
        val appModule = project.gradleModule(":app")!!
        val recoveredSdk = ModuleRootManager.getInstance(appModule).sdk
        Truth.assertThat(recoveredSdk).isNotNull()
        Truth.assertThat(AndroidSdks.getInstance().isAndroidSdk(recoveredSdk!!)).isTrue()
        project.saveAndDump()
      }

      // Second reopen should skip sync now that the SDK has been recovered.
      preparedProject.open { project -> verifySyncSkipped(project, projectRule.testRootDisposable) }
    } finally {
      runWriteActionAndWait {
        val jdkTable = ProjectJdkTable.getInstance()
        if (jdkTable.findJdk(sdkBackup.name) == null) {
          jdkTable.addJdk(sdkBackup)
        }
      }
    }
  }

  /** Regression test for b/539890513: invalid non-Android KMP module SDKs must not cause a reopen sync loop. */
  @Test
  fun testReopenProject_kmpWithInvalidNonAndroidSdk() {
    val preparedProject = projectRule.prepareTestProject(TestProject.KOTLIN_MULTIPLATFORM_WITHJS)
    val nonAndroidModuleName = preparedProject.open { project ->
      val nonAndroidModule =
        ModuleManager.getInstance(project).modules.first {
          AndroidFacet.getInstance(it) == null && it.name.endsWith(".commonMain")
        }
      ModuleRootModificationUtil.updateModel(nonAndroidModule) {
        it.setInvalidSdk("nonexistent-jdk", JavaSdk.getInstance().name)
      }
      project.saveAndDump()
      nonAndroidModule.name
    }

    preparedProject.open { project ->
      verifySyncSkipped(project, projectRule.testRootDisposable)
      val reopenedModule = ModuleManager.getInstance(project).findModuleByName(nonAndroidModuleName)!!
      Truth.assertThat(AndroidFacet.getInstance(reopenedModule)).isNull()
      val jdkEntry = ModuleRootManager.getInstance(reopenedModule).orderEntries.filterIsInstance<JdkOrderEntry>().single()
      Truth.assertThat(jdkEntry.jdk).isNull()
      Truth.assertThat(jdkEntry.jdkName).isEqualTo("nonexistent-jdk")
    }
  }
}
