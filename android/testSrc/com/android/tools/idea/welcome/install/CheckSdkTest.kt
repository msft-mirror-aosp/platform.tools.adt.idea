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
package com.android.tools.idea.welcome.install

import com.android.SdkConstants
import com.android.repository.impl.meta.RepositoryPackages
import com.android.repository.testframework.FakePackage.FakeLocalPackage
import com.android.repository.testframework.FakeRepoManager
import com.android.sdklib.internal.avd.EmulatorPackage
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.idea.avdmanager.HardwareAccelerationCheck
import com.android.tools.idea.testing.TestMessagesDialog
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.ApplicationRule
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CheckSdkTest {
  @get:Rule val appRule = ApplicationRule()
  @get:Rule val tempFolder = TemporaryFolder()

  private val packages = mutableListOf<FakeLocalPackage>()

  @Before
  fun setUp() {
    assumeFalse(HardwareAccelerationCheck.isChromeOSAndIsNotHWAccelerated())
    TestDialogManager.setTestDialog(TestMessagesDialog(Messages.CANCEL))
  }

  @After
  fun tearDown() {
    TestDialogManager.setTestDialog(TestDialog.DEFAULT)
  }

  @Test
  fun throwsWhenNoEmulatorInstalled() {
    val e = assertThrows(WizardException::class.java) { checkSdk() }
    assertThat(e).hasMessageThat().contains("emulator")
  }

  @Test
  fun throwsWhenMkSdCardMissing() {
    addEmulator(EmulatorPackage.QEMU_NEXT_PACKAGE_PATH, exitCode = null)

    val e = assertThrows(WizardException::class.java) { checkSdk() }
    assertThat(e).hasMessageThat().contains(SdkConstants.mkSdCardCmdName())
  }

  @Test
  fun succeedsWithOnlyQemuNextInstalled() {
    addEmulator(EmulatorPackage.QEMU_NEXT_PACKAGE_PATH, exitCode = 1)

    checkSdk()
  }

  @Test
  fun succeedsWithOnlyLegacyEmulatorInstalled() {
    addEmulator(SdkConstants.FD_EMULATOR, exitCode = 1)

    checkSdk()
  }

  @Test
  fun prefersQemuNextWhenBothEmulatorsInstalled() {
    addEmulator(SdkConstants.FD_EMULATOR, exitCode = 2)
    addEmulator(EmulatorPackage.QEMU_NEXT_PACKAGE_PATH, exitCode = 1)

    checkSdk()
  }

  @Test
  fun throwsWhenToolCannotRun() {
    val dialog = TestMessagesDialog(Messages.CANCEL)
    TestDialogManager.setTestDialog(dialog)
    addEmulator(EmulatorPackage.QEMU_NEXT_PACKAGE_PATH, exitCode = 2)

    val e = assertThrows(WizardException::class.java) { checkSdk() }
    assertThat(e).hasMessageThat().contains("Unable to run")
    assertThat(dialog.displayedMessage).contains(SdkConstants.mkSdCardCmdName())
  }

  @Test
  fun retriesWhenUserClicksRetry() {
    val dir = addEmulator(EmulatorPackage.QEMU_NEXT_PACKAGE_PATH, exitCode = 2)
    var attempts = 0
    TestDialogManager.setTestDialog {
      attempts++
      dir.resolve(SdkConstants.mkSdCardCmdName()).writeText("#!/bin/sh\nexit 1\n")
      Messages.OK
    }

    checkSdk()
    assertThat(attempts).isEqualTo(1)
  }

  private fun addEmulator(path: String, exitCode: Int?): Path {
    val dir = tempFolder.root.toPath().resolve(path.replace(';', '/')).createDirectories()
    if (exitCode != null) {
      assumeFalse(SystemInfo.isWindows)
      val mkSdCard = dir.resolve(SdkConstants.mkSdCardCmdName())
      mkSdCard.writeText("#!/bin/sh\nexit $exitCode\n")
      mkSdCard.toFile().setExecutable(true)
    }
    packages.add(FakeLocalPackage(path).apply { setInstalledPath(dir) })
    return dir
  }

  private fun checkSdk() {
    val repoManager = FakeRepoManager(tempFolder.root.toPath(), RepositoryPackages(packages, emptyList()))
    val sdkHandler = AndroidSdkHandler(tempFolder.root.toPath(), null, repoManager)
    CheckSdk.check(sdkHandler)
  }
}
