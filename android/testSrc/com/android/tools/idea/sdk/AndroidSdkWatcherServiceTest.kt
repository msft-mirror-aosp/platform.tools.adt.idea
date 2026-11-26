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
package com.android.tools.idea.sdk

import com.android.repository.impl.manager.LocalRepoLoaderImpl
import com.android.sdklib.repository.targets.SystemImageManager
import com.android.testutils.waitForCondition
import com.android.tools.idea.progress.StudioLoggerProgressIndicator
import com.android.tools.sdk.AndroidSdkData
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ProjectRule
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class AndroidSdkWatcherServiceTest {
  @get:Rule val projectRule = ProjectRule()
  @get:Rule val disposableRule = DisposableRule()

  private lateinit var testScope: CoroutineScope

  private fun createPackageXml(path: String, displayName: String, apiLevel: Int) =
    """
    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
    <ns2:sdk-repository xmlns:ns2="http://schemas.android.com/sdk/android/repo/repository2/01" xmlns:ns3="http://schemas.android.com/sdk/android/repo/sys-img2/01" xmlns:ns4="http://schemas.android.com/repository/android/common/01" xmlns:ns5="http://schemas.android.com/sdk/android/repo/addon2/01">
      <localPackage path="$path" obsolete="false">
        <type-details xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="ns2:platformDetailsType">
          <api-level>$apiLevel</api-level>
          <layoutlib api="4"/>
        </type-details>
        <revision><major>1</major></revision>
        <display-name>$displayName</display-name>
      </localPackage>
    </ns2:sdk-repository>
  """
      .trimIndent()

  @Before
  fun setUp() {
    testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  }

  @After
  fun tearDown() {
    testScope.cancel()
  }

  @Test
  fun testWatcherDetectsPackageCreationAndTriggersListeners() {
    val sdkDir = FileUtil.createTempDirectory("sdk", null).canonicalFile.toPath()
    Files.createDirectories(sdkDir.resolve("platforms"))

    val watcherService = AndroidSdkWatcherService(testScope)
    disposableRule.register { watcherService.dispose() }
    watcherService.registerProject(projectRule.project, sdkDir)

    val sdkHandler = AndroidSdkData.getSdkData(sdkDir)!!.sdkHandler
    val repoManager = sdkHandler.getRepoManager(StudioLoggerProgressIndicator(AndroidSdkWatcherServiceTest::class.java))

    val listenerFired = AtomicBoolean(false)
    repoManager.addLocalChangeListener { listenerFired.set(true) }

    // Create a new package directory with valid package.xml
    val pkgDir = Files.createDirectories(sdkDir.resolve("platforms").resolve("android-34"))
    Files.writeString(
      pkgDir.resolve(LocalRepoLoaderImpl.PACKAGE_XML_FN),
      createPackageXml("platforms;android-34", "Android SDK Platform 34", 34),
    )

    // Verify watcher service detects disk change and notifies RepoManager listeners
    waitForCondition(10.seconds) { listenerFired.get() }
  }

  @Test
  fun testWatcherUpdatesSystemImageFlow() {
    val sdkDir = FileUtil.createTempDirectory("sdk", null).canonicalFile.toPath()
    Files.createDirectories(sdkDir.resolve("platforms"))

    val watcherService = AndroidSdkWatcherService(testScope)
    disposableRule.register { watcherService.dispose() }
    watcherService.registerProject(projectRule.project, sdkDir)

    val sdkHandler = AndroidSdkData.getSdkData(sdkDir)!!.sdkHandler
    val systemImageManager = sdkHandler.getSystemImageManager(StudioLoggerProgressIndicator(AndroidSdkWatcherServiceTest::class.java))
    assertThat(systemImageManager.systemImageFlow.value).isEmpty()

    // Create package with a system image on disk to trigger file watcher -> RepoManager -> SystemImageManager
    val pkgDir = Files.createDirectories(sdkDir.resolve("platforms").resolve("android-35"))
    Files.createFile(pkgDir.resolve(SystemImageManager.SYS_IMG_NAME))
    Files.writeString(
      pkgDir.resolve(LocalRepoLoaderImpl.PACKAGE_XML_FN),
      createPackageXml("platforms;android-35", "Android SDK Platform 35", 35),
    )

    waitForCondition(10.seconds) { systemImageManager.systemImageFlow.value.containsKey(pkgDir) }
  }

  @Test
  fun testRegistrationIsRetriedAfterUnusableSdkPath() {
    val sdkDir = FileUtil.createTempDirectory("sdk", null).canonicalFile.toPath().resolve("not-created-yet")

    val watcherService = AndroidSdkWatcherService(testScope)
    disposableRule.register { watcherService.dispose() }

    // There's no SDK here yet, so there's nothing to watch.
    watcherService.registerProject(projectRule.project, sdkDir)

    Files.createDirectories(sdkDir.resolve("platforms"))
    watcherService.registerProject(projectRule.project, sdkDir)

    val sdkHandler = AndroidSdkData.getSdkData(sdkDir)!!.sdkHandler
    val repoManager = sdkHandler.getRepoManager(StudioLoggerProgressIndicator(AndroidSdkWatcherServiceTest::class.java))
    val listenerFired = AtomicBoolean(false)
    repoManager.addLocalChangeListener { listenerFired.set(true) }

    val pkgDir = Files.createDirectories(sdkDir.resolve("platforms").resolve("android-34"))
    Files.writeString(
      pkgDir.resolve(LocalRepoLoaderImpl.PACKAGE_XML_FN),
      createPackageXml("platforms;android-34", "Android SDK Platform 34", 34),
    )

    waitForCondition(10.seconds) { listenerFired.get() }
  }
}
