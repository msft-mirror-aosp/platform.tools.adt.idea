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
package com.android.tools.idea.gradle.project.sync.jdk

import com.android.tools.idea.gradle.project.sync.GradleSyncInvoker
import com.android.tools.idea.gradle.project.sync.quickFixes.UpdateGradleJdkConfigurationCompatibleGradleVersionQuickFix
import com.android.tools.idea.gradle.util.GradleConfigProperties
import com.android.tools.idea.testing.JdkConstants
import com.android.tools.idea.testing.awaitGradleStartupActivity
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.impl.jdkDownloader.JdkListDownloader
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.LightPlatformTestCase
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.replaceService
import com.intellij.util.application
import com.intellij.util.lang.JavaVersion
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.USE_GRADLE_LOCAL_JAVA_HOME
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class GradleJdkConfigurationUtilsTest : LightPlatformTestCase() {

  private lateinit var gradleRootFile: File
  private lateinit var gradleRootPath: String
  private lateinit var linkedSettings: GradleProjectSettings

  override fun runInDispatchThread() = false

  override fun setUp() {
    super.setUp()
    awaitGradleStartupActivity(project)
    gradleRootFile = FileUtil.createTempDirectory("gradle-jdk-config-test", null)
    gradleRootPath = FileUtil.toSystemIndependentName(gradleRootFile.absolutePath)
    linkedSettings =
      GradleProjectSettings().apply {
        externalProjectPath = gradleRootPath
        gradleJvm = "old-jdk"
      }
    GradleSettings.getInstance(project).linkedProjectsSettings = listOf(linkedSettings)
    TestDialogManager.setTestDialog({ Messages.OK }, testRootDisposable)
  }

  override fun tearDown() {
    try {
      runWriteActionAndWait {
        val jdkTable = ProjectJdkTable.getInstance()
        jdkTable.allJdks.forEach { jdkTable.removeJdk(it) }
      }
      GradleSettings.getInstance(project).linkedProjectsSettings = emptyList()
      FileUtil.delete(gradleRootFile)
    } finally {
      super.tearDown()
    }
  }

  fun `test Given JDK in table under custom name When tryConfigureGradleJdkWithVersion on background thread Then dedicated JDK entry is added and gradleJvm updated`() =
    timeoutRunBlocking {
      val customJdk21 = JavaSdk.getInstance().createJdk("custom-jdk-21", JdkConstants.JDK_21_PATH, false)
      runWriteActionAndWait { ProjectJdkTable.getInstance().addJdk(customJdk21) }
      val expectedDedicatedName = JavaSdk.getInstance().suggestSdkName(null, JdkConstants.JDK_21_PATH)
      val callbackCount = AtomicInteger(0)
      val callbackHeldWriteLock = AtomicBoolean(true)

      withContext(Dispatchers.Default) {
        GradleJdkConfigurationUtils.tryConfigureGradleJdkWithVersion(project, gradleRootPath, 21) {
          callbackCount.incrementAndGet()
          callbackHeldWriteLock.set(ApplicationManager.getApplication().isWriteAccessAllowed)
        }
      }

      assertEquals(1, callbackCount.get())
      assertFalse(callbackHeldWriteLock.get())
      assertEquals(expectedDedicatedName, linkedSettings.gradleJvm)
      assertNotNull(ProjectJdkTable.getInstance().findJdk(expectedDedicatedName))
    }

  fun `test Given corrupted dedicated JDK in table When tryConfigureGradleJdkWithVersion on background thread Then dedicated JDK entry is recreated`() =
    timeoutRunBlocking {
      val expectedDedicatedName = JavaSdk.getInstance().suggestSdkName(null, JdkConstants.JDK_21_PATH)
      val dedicatedJdk21 = JavaSdk.getInstance().createJdk(expectedDedicatedName, JdkConstants.JDK_21_PATH, false)
      runWriteActionAndWait {
        ProjectJdkTable.getInstance().addJdk(dedicatedJdk21)
        val modificator = dedicatedJdk21.sdkModificator
        modificator.removeAllRoots()
        modificator.commitChanges()
      }
      // Also register a valid JDK 21 under another name so findProjectTableJdkWithVersion(21) resolves it
      val validJdk21 = JavaSdk.getInstance().createJdk("valid-jdk-21", JdkConstants.JDK_21_PATH, false)
      runWriteActionAndWait { ProjectJdkTable.getInstance().addJdk(validJdk21) }
      val callbackCount = AtomicInteger(0)

      withContext(Dispatchers.Default) {
        GradleJdkConfigurationUtils.tryConfigureGradleJdkWithVersion(project, gradleRootPath, 21) {
          callbackCount.incrementAndGet()
        }
      }

      assertEquals(1, callbackCount.get())
      assertEquals(expectedDedicatedName, linkedSettings.gradleJvm)
      val recreatedJdk = ProjectJdkTable.getInstance().findJdk(expectedDedicatedName)
      assertNotNull(recreatedJdk)
      assertTrue(recreatedJdk!!.rootProvider.getFiles(OrderRootType.CLASSES).isNotEmpty())
    }

  fun `test Given project using USE_GRADLE_LOCAL_JAVA_HOME When tryConfigureGradleJdkWithVersion on background thread Then config properties javaHome is updated`() =
    timeoutRunBlocking {
      linkedSettings.gradleJvm = USE_GRADLE_LOCAL_JAVA_HOME
      val validJdk21 = JavaSdk.getInstance().createJdk("valid-jdk-21", JdkConstants.JDK_21_PATH, false)
      runWriteActionAndWait { ProjectJdkTable.getInstance().addJdk(validJdk21) }
      val callbackCount = AtomicInteger(0)

      withContext(Dispatchers.Default) {
        GradleJdkConfigurationUtils.tryConfigureGradleJdkWithVersion(project, gradleRootPath, 21) {
          callbackCount.incrementAndGet()
        }
      }

      assertEquals(1, callbackCount.get())
      assertEquals(USE_GRADLE_LOCAL_JAVA_HOME, linkedSettings.gradleJvm)
      assertEquals(File(JdkConstants.JDK_21_PATH), GradleConfigProperties(gradleRootFile).javaHome)
    }

  fun `test Given JDK version not found and download fails When tryConfigureGradleJdkWithVersion on background thread Then callback is not invoked`() =
    timeoutRunBlocking {
      val jdkListDownloader =
        mock<JdkListDownloader>().apply {
          whenever(downloadModelForJdkInstaller(anyOrNull(), any())).thenReturn(emptyList())
        }
      application.replaceService(JdkListDownloader::class.java, jdkListDownloader, testRootDisposable)
      val callbackCount = AtomicInteger(0)

      withContext(Dispatchers.Default) {
        GradleJdkConfigurationUtils.tryConfigureGradleJdkWithVersion(project, gradleRootPath, 99) {
          callbackCount.incrementAndGet()
        }
      }

      assertEquals(0, callbackCount.get())
      assertEquals("old-jdk", linkedSettings.gradleJvm)
    }

  fun `test Given disposed project When tryConfigureGradleJdkWithVersion on background thread Then configuration is skipped and callback is not invoked`() =
    timeoutRunBlocking {
      val validJdk21 = JavaSdk.getInstance().createJdk("valid-jdk-21", JdkConstants.JDK_21_PATH, false)
      runWriteActionAndWait { ProjectJdkTable.getInstance().addJdk(validJdk21) }
      val disposedProject = mock<Project>().apply { whenever(isDisposed).thenReturn(true) }
      val callbackCount = AtomicInteger(0)

      withContext(Dispatchers.Default) {
        GradleJdkConfigurationUtils.tryConfigureGradleJdkWithVersion(disposedProject, gradleRootPath, 21) {
          callbackCount.incrementAndGet()
        }
      }

      assertEquals(0, callbackCount.get())
      assertEquals("old-jdk", linkedSettings.gradleJvm)
    }

  fun `test Given UpdateGradleJdkConfigurationCompatibleGradleVersionQuickFix When runQuickFix Then future completes without ThreadAccessException`() =
    timeoutRunBlocking {
      application.replaceService(
        GradleSyncInvoker::class.java,
        GradleSyncInvoker.FakeInvoker(),
        testRootDisposable,
      )
      val customJdk21 = JavaSdk.getInstance().createJdk("custom-jdk-21", JdkConstants.JDK_21_PATH, false)
      runWriteActionAndWait { ProjectJdkTable.getInstance().addJdk(customJdk21) }
      val expectedDedicatedName = JavaSdk.getInstance().suggestSdkName(null, JdkConstants.JDK_21_PATH)
      val quickFix =
        UpdateGradleJdkConfigurationCompatibleGradleVersionQuickFix(gradleRootPath) {
          JavaVersion.compose(21)
        }

      quickFix.runQuickFix(project, DataContext.EMPTY_CONTEXT).get(30, TimeUnit.SECONDS)

      assertEquals(expectedDedicatedName, linkedSettings.gradleJvm)
      assertNotNull(ProjectJdkTable.getInstance().findJdk(expectedDedicatedName))
    }
}
