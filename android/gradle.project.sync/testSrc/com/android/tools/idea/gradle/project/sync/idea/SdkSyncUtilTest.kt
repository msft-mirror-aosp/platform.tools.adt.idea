/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.idea.gradle.project.sync.idea

import com.android.repository.api.RepoManager
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.idea.sdk.AndroidSdks
import com.android.tools.idea.sdk.IdeSdks
import com.android.tools.idea.testing.AndroidGradleProjectRule
import com.android.tools.idea.testing.TestProjectPaths
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.RootProvider
import com.intellij.testFramework.replaceService
import java.io.File
import org.jetbrains.android.sdk.AndroidSdkAdditionalData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SdkSyncUtilTest {
  private val androidSdks = mock<AndroidSdks>()
  private val sdk = mock<Sdk>()
  private val ideSdks = mock<IdeSdks>()

  @get:Rule val projectRule = AndroidGradleProjectRule()
  val project by lazy { projectRule.project }

  @Before
  fun setup() {
    projectRule.loadProject(TestProjectPaths.SIMPLE_APPLICATION)

    whenever(sdk.name).thenReturn("WantedSdkName")
    whenever(ideSdks.androidSdkPath).thenReturn(File("some/sdk/path/for/test"))
  }

  @Test
  fun testComputeSdkRepoReloads() {
    val callingThread = Thread.currentThread()
    assertFalse(ApplicationManager.getApplication().isDispatchThread)
    val repoManager = mock<RepoManager>()
    val sdkHandler = AndroidSdkHandler(null, null, repoManager)
    whenever(androidSdks.findSuitableAndroidSdk("WantedCompileTarget")).thenReturn(null)
    whenever(androidSdks.tryToChooseSdkHandler()).thenReturn(sdkHandler)
    whenever(repoManager.reloadLocalIfNeeded(any())).thenAnswer {
      assertEquals(callingThread, Thread.currentThread())
    }
    whenever(androidSdks.tryToCreate(any(), any())).thenAnswer {
      assertEquals(callingThread, Thread.currentThread())
      assertFalse(ApplicationManager.getApplication().isDispatchThread)
      assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed)
      sdk
    }

    assertEquals(sdk, androidSdks.computeSdkReloadingAsNeeded(project, "ModuleName", "WatchedCompileTarget", listOf(), ideSdks))

    verify(repoManager).reloadLocalIfNeeded(any())
  }

  @Test
  fun testComputeSdkRepoReloadsFromEdt() {
    val repoManager = mock<RepoManager>()
    val sdkHandler = AndroidSdkHandler(null, null, repoManager)
    whenever(androidSdks.findSuitableAndroidSdk("WantedCompileTarget")).thenReturn(null)
    whenever(androidSdks.tryToChooseSdkHandler()).thenReturn(sdkHandler)
    whenever(repoManager.reloadLocalIfNeeded(any())).thenAnswer {
      assertFalse(ApplicationManager.getApplication().isDispatchThread)
    }
    whenever(androidSdks.tryToCreate(any(), any())).thenAnswer {
      assertFalse(ApplicationManager.getApplication().isDispatchThread)
      assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed)
      sdk
    }

    var result: Sdk? = null
    ApplicationManager.getApplication().invokeAndWait {
      result = androidSdks.computeSdkReloadingAsNeeded(project, "ModuleName", "WatchedCompileTarget", listOf(), ideSdks)
    }

    assertEquals(sdk, result)
    verify(repoManager).reloadLocalIfNeeded(any())
  }

  @Test
  fun testComputeSdkRepoReloadsNoRoots() {
    val compileTarget = "WantedCompileTarget"
    val repoManager = mock<RepoManager>()
    val sdkHandler = AndroidSdkHandler(null, null, repoManager)
    whenever(androidSdks.findSuitableAndroidSdk(eq(compileTarget))).thenReturn(sdk)
    val rootProvider = mock<RootProvider>()
    whenever(rootProvider.getFiles(any())).thenReturn(arrayOf())
    whenever(sdk.rootProvider).thenReturn(rootProvider)
    whenever(androidSdks.tryToChooseSdkHandler()).thenReturn(sdkHandler)
    whenever(androidSdks.tryToCreate(any(), any())).thenAnswer {
      assertFalse(ApplicationManager.getApplication().isDispatchThread)
      assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed)
      sdk
    }

    val mockTable = spy(ProjectJdkTable.getInstance())
    doNothing().whenever(mockTable).removeJdk(any())
    ApplicationManager.getApplication().replaceService(ProjectJdkTable::class.java, mockTable, project)

    assertEquals(sdk, androidSdks.computeSdkReloadingAsNeeded(project, "ModuleName", compileTarget, listOf(), ideSdks))

    verify(mockTable).removeJdk(eq(sdk))
    verify(repoManager).reloadLocalIfNeeded(any())
  }

  @Test
  fun testInvalidSdkSetup() {
    val repoManager = mock<RepoManager>()
    val sdkHandler = AndroidSdkHandler(null, null, repoManager)
    whenever(androidSdks.findSuitableAndroidSdk(eq("WantedCompileTarget"))).thenReturn(null)
    whenever(androidSdks.tryToChooseSdkHandler()).thenReturn(sdkHandler)
    whenever(androidSdks.tryToCreate(any(), any())).thenAnswer { null }

    assertEquals(
      null,
      androidSdks.computeSdkReloadingAsNeeded(
        project,
        "ModuleName",
        "WatchedCompileTarget",
        listOf("android.jar", "foo.jar"), // need bootclasspath with at least 2 elements
        ideSdks,
      ),
    )
  }

  @Test
  fun testComputeSdkCreatesMissingAndroidSdkWithRealAndroidSdks() {
    val realAndroidSdks = AndroidSdks.getInstance()
    val realIdeSdks = IdeSdks.getInstance()
    val existingSdk = realAndroidSdks.allAndroidSdks.first()
    val compileTarget = AndroidSdkAdditionalData.from(existingSdk)!!.buildTargetHashString!!
    val removedSdks = realAndroidSdks.allAndroidSdks.filter { AndroidSdkAdditionalData.from(it)?.buildTargetHashString == compileTarget }

    WriteAction.runAndWait<RuntimeException> { removedSdks.forEach { ProjectJdkTable.getInstance().removeJdk(it) } }
    assertNull(realAndroidSdks.findSuitableAndroidSdk(compileTarget))

    val createdSdk = realAndroidSdks.computeSdkReloadingAsNeeded(project, "ModuleName", compileTarget, listOf(), realIdeSdks)

    assertNotNull(createdSdk)
    assertEquals(compileTarget, AndroidSdkAdditionalData.from(createdSdk!!)?.buildTargetHashString)
    assertTrue(createdSdk.rootProvider.getFiles(OrderRootType.CLASSES).isNotEmpty())
    assertEquals(createdSdk, realAndroidSdks.findSuitableAndroidSdk(compileTarget))
  }
}
