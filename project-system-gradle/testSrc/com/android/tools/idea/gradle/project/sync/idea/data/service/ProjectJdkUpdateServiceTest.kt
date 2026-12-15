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

import com.android.tools.idea.gradle.project.sync.idea.data.model.ProjectJdkUpdateData
import com.android.tools.idea.gradle.project.sync.idea.data.service.AndroidProjectKeys.PROJECT_JDK_UPDATE
import com.android.tools.idea.gradle.project.sync.jdk.ProjectJdkUtils
import com.android.tools.idea.sdk.IdeSdks
import com.android.tools.idea.testing.JdkConstants
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightPlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.util.application
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.mockito.kotlin.any
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

class ProjectJdkUpdateServiceTest : LightPlatformTestCase() {

  private var initialProjectSdk: Sdk? = null
  private var initialJdks: Set<Sdk> = emptySet()

  override fun runInDispatchThread() = false

  override fun setUp() {
    super.setUp()
    initialProjectSdk = ProjectRootManager.getInstance(project).projectSdk
    initialJdks = ProjectJdkTable.getInstance().allJdks.toSet()
  }

  override fun tearDown() {
    try {
      runWriteActionAndWait {
        ProjectRootManager.getInstance(project).projectSdk = initialProjectSdk
        // Only remove JDKs added by this test so shared light-project SDKs are not disposed.
        val jdkTable = ProjectJdkTable.getInstance()
        jdkTable.allJdks.filterNot { it in initialJdks }.forEach { jdkTable.removeJdk(it) }
      }
      IndexingTestUtil.waitUntilIndexesAreReady(project)
    } catch (e: Throwable) {
      addSuppressedException(e)
    } finally {
      super.tearDown()
    }
  }

  fun `test importData recreates JDK off EDT and outside write action while updating project SDK`() {
    assertFalse(application.isDispatchThread)
    assertFalse(application.isWriteAccessAllowed)
    runWriteActionAndWait { ProjectRootManager.getInstance(project).projectSdk = null }

    val wasOnEdt = AtomicBoolean(true)
    val hadWriteAccess = AtomicBoolean(true)
    val spyIdeSdks = spy(IdeSdks.getInstance())
    doAnswer { invocation ->
        wasOnEdt.set(application.isDispatchThread)
        hadWriteAccess.set(application.isWriteAccessAllowed)
        invocation.callRealMethod()
      }
      .`when`(spyIdeSdks)
      .validateJdkPath(any<Path>())
    application.replaceService(IdeSdks::class.java, spyIdeSdks, testRootDisposable)

    val projectData = ProjectData(GradleConstants.SYSTEM_ID, "testProject", "/tmp/project", "/tmp/project")
    val dataNode = DataNode(PROJECT_JDK_UPDATE, ProjectJdkUpdateData(JdkConstants.JDK_21_PATH), null)
    val modelsProvider = mock(IdeModifiableModelsProvider::class.java)

    val service = ProjectJdkUpdateService()
    assertEquals(PROJECT_JDK_UPDATE, service.targetDataKey)
    service.importData(listOf(dataNode), projectData, project, modelsProvider)

    assertFalse("Expected JDK validation/recreation to run off EDT", wasOnEdt.get())
    assertFalse("Expected JDK validation/recreation to run outside write action", hadWriteAccess.get())

    val configuredSdk = ProjectRootManager.getInstance(project).projectSdk
    assertNotNull(configuredSdk)
    assertEquals(FileUtil.toSystemIndependentName(JdkConstants.JDK_21_PATH), configuredSdk?.homePath)

    // Calling importData again with the same JDK keeps the same configured SDK.
    service.importData(listOf(dataNode), projectData, project, modelsProvider)
    assertSame(configuredSdk, ProjectRootManager.getInstance(project).projectSdk)

    // Importing a different valid JDK replaces the existing non-null project SDK.
    val embeddedNode = DataNode(PROJECT_JDK_UPDATE, ProjectJdkUpdateData(JdkConstants.JDK_EMBEDDED_PATH), null)
    service.importData(listOf(embeddedNode), projectData, project, modelsProvider)
    assertEquals(
      FileUtil.toSystemIndependentName(JdkConstants.JDK_EMBEDDED_PATH),
      ProjectRootManager.getInstance(project).projectSdk?.homePath,
    )
  }

  fun `test importData ignores invalid JDK path and preserves existing project SDK`() {
    ProjectJdkUtils.setUpEmbeddedJdkAsProjectJdk(project)
    val existingSdk = ProjectRootManager.getInstance(project).projectSdk
    assertNotNull(existingSdk)

    val projectData = ProjectData(GradleConstants.SYSTEM_ID, "testProject", "/tmp/project", "/tmp/project")
    val invalidNode = DataNode(PROJECT_JDK_UPDATE, ProjectJdkUpdateData(JdkConstants.JDK_INVALID_PATH), null)
    val modelsProvider = mock(IdeModifiableModelsProvider::class.java)

    ProjectJdkUpdateService().importData(listOf(invalidNode), projectData, project, modelsProvider)

    assertSame(existingSdk, ProjectRootManager.getInstance(project).projectSdk)
  }

  fun `test importData handles empty nodes null projectData and rejects multiple nodes`() {
    runWriteActionAndWait { ProjectRootManager.getInstance(project).projectSdk = null }

    val projectData = ProjectData(GradleConstants.SYSTEM_ID, "testProject", "/tmp/project", "/tmp/project")
    val validNode = DataNode(PROJECT_JDK_UPDATE, ProjectJdkUpdateData(JdkConstants.JDK_21_PATH), null)
    val modelsProvider = mock(IdeModifiableModelsProvider::class.java)
    val service = ProjectJdkUpdateService()

    service.importData(emptyList(), projectData, project, modelsProvider)
    assertNull(ProjectRootManager.getInstance(project).projectSdk)

    service.importData(listOf(validNode), null, project, modelsProvider)
    assertNull(ProjectRootManager.getInstance(project).projectSdk)

    assertThrows(IllegalArgumentException::class.java) {
      service.importData(listOf(validNode, validNode), projectData, project, modelsProvider)
    }
  }

  fun `test setUpEmbeddedJdkAsProjectJdk recreates embedded JDK off EDT and respects disposed project`() {
    val wasOnEdt = AtomicBoolean(true)
    val hadWriteAccess = AtomicBoolean(true)
    val spyIdeSdks = spy(IdeSdks.getInstance())
    doAnswer { invocation ->
        wasOnEdt.set(application.isDispatchThread)
        hadWriteAccess.set(application.isWriteAccessAllowed)
        invocation.callRealMethod()
      }
      .`when`(spyIdeSdks)
      .validateJdkPath(any<Path>())
    application.replaceService(IdeSdks::class.java, spyIdeSdks, testRootDisposable)

    ProjectJdkUtils.setUpEmbeddedJdkAsProjectJdk(project)

    assertFalse("Expected embedded JDK validation/recreation to run off EDT", wasOnEdt.get())
    assertFalse("Expected embedded JDK validation/recreation to run outside write action", hadWriteAccess.get())
    val configuredSdk = ProjectRootManager.getInstance(project).projectSdk
    assertNotNull(configuredSdk)
    assertEquals(FileUtil.toSystemIndependentName(JdkConstants.JDK_EMBEDDED_PATH), configuredSdk?.homePath)

    val disposedProject = mock(Project::class.java)
    whenever(disposedProject.isDisposed).thenReturn(true)
    ProjectJdkUtils.updateProjectJdkWithPath(disposedProject, JdkConstants.JDK_21_PATH)
    ProjectJdkUtils.setUpEmbeddedJdkAsProjectJdk(disposedProject)
    verify(disposedProject, times(2)).isDisposed
    verifyNoMoreInteractions(disposedProject)

    // Also verify project disposal occurring while JDK table setup runs off EDT before WriteAction.
    val disposedBeforeWriteProject = mock(Project::class.java)
    whenever(disposedBeforeWriteProject.isDisposed).thenReturn(false, true, false, true)
    ProjectJdkUtils.updateProjectJdkWithPath(disposedBeforeWriteProject, JdkConstants.JDK_21_PATH)
    ProjectJdkUtils.setUpEmbeddedJdkAsProjectJdk(disposedBeforeWriteProject)
    verify(disposedBeforeWriteProject, times(4)).isDisposed
    verifyNoMoreInteractions(disposedBeforeWriteProject)
  }
}
