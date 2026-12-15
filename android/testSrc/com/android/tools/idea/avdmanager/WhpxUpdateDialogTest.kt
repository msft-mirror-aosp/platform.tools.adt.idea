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
package com.android.tools.idea.avdmanager

import com.android.prefs.AndroidLocationsSingleton
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.HeadlessDialogRule
import com.android.tools.adtui.swing.createModalDialogAndInteractWithIt
import com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.utils.Environment
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import java.awt.Component
import java.nio.file.Files
import javax.swing.JButton
import javax.swing.JLabel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@RunsInEdt
class WhpxUpdateDialogTest {
  private val projectRule = AndroidProjectRule.inMemory()
  private val tempFolder = TemporaryFolder()

  @get:Rule val chain = RuleChain(tempFolder, projectRule, HeadlessDialogRule(), EdtRule())

  @After
  fun tearDown() {
    Environment.initialize(Environment.SYSTEM)
  }

  @Test
  fun enableButtonEnablesWhpxAndNotifiesRestartLater() {
    var rebootLaterPrompt: String? = null
    var rebootNowPrompt: String? = null
    val dialog =
      WhpxUpdateDialog(
        projectRule.project,
        enableWhpxAction = { WhpxResult.Success },
        rebootNowNotifier = { prompt, _ -> rebootNowPrompt = prompt },
        rebootLaterNotifier = { prompt, _ -> rebootLaterPrompt = prompt },
      )

    createModalDialogAndInteractWithIt(dialogTrigger = { dialog.show() }) { dialogWrapper ->
      assertThat(dialogWrapper.title).isEqualTo("Enable Windows Hypervisor Platform")
      val fakeUi = FakeUi(getRoot(dialogWrapper.contentPane))

      val message =
        checkNotNull(
          fakeUi.findComponent<JLabel> {
            it.text?.contains("Enable Windows Hypervisor Platform (WHPX)") == true
          }
        )
      assertThat(message.text).doesNotContain("Jan 1, 2027")

      val enableButton = checkNotNull(fakeUi.findComponent<JButton> { it.text == "Enable" })
      enableButton.doClick()
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    assertThat(dialog.isOperationSuccessful).isTrue()
    assertThat(rebootNowPrompt).isNull()
    assertThat(rebootLaterPrompt).isEqualTo("Restart your system to complete enabling Windows Hypervisor Platform.")
  }

  @Test
  fun enableAndRestartNowButtonPromptsImmediateRestart() {
    var rebootNowPrompt: String? = null
    val dialog =
      WhpxUpdateDialog(
        projectRule.project,
        enableWhpxAction = { WhpxResult.Success },
        rebootNowNotifier = { prompt, _ -> rebootNowPrompt = prompt },
        rebootLaterNotifier = { _, _ -> },
      )

    createModalDialogAndInteractWithIt(dialogTrigger = { dialog.show() }) { dialogWrapper ->
      val fakeUi = FakeUi(getRoot(dialogWrapper.contentPane))
      val restartButton = checkNotNull(fakeUi.findComponent<JButton> { it.text == "Enable and Restart Now" })
      restartButton.doClick()
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    assertThat(dialog.isOperationSuccessful).isTrue()
    assertThat(rebootNowPrompt).isEqualTo("You must restart your system to complete enabling Windows Hypervisor Platform.")
  }

  @Test
  fun cancelButtonDoesNotEnableWhpx() {
    var enableInvoked = false
    val dialog =
      WhpxUpdateDialog(
        projectRule.project,
        enableWhpxAction = {
          enableInvoked = true
          WhpxResult.Success
        },
      )

    createModalDialogAndInteractWithIt(dialogTrigger = { dialog.show() }) { dialogWrapper ->
      val fakeUi = FakeUi(getRoot(dialogWrapper.contentPane))
      val cancelButton = checkNotNull(fakeUi.findComponent<JButton> { it.text == "Cancel" })
      cancelButton.doClick()
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    assertThat(enableInvoked).isFalse()
    assertThat(dialog.isOperationSuccessful).isFalse()
  }

  @Test
  fun failureShowsErrorDialog() {
    var errorMessage: String? = null
    TestDialogManager.setTestDialog(
      { msg ->
        errorMessage = msg
        Messages.OK
      },
      projectRule.testRootDisposable,
    )
    val dialog =
      WhpxUpdateDialog(
        projectRule.project,
        enableWhpxAction = { WhpxResult.AuthorizationRequired },
      )

    createModalDialogAndInteractWithIt(dialogTrigger = { dialog.show() }) { dialogWrapper ->
      val fakeUi = FakeUi(getRoot(dialogWrapper.contentPane))
      val enableButton = checkNotNull(fakeUi.findComponent<JButton> { it.text == "Enable" })
      enableButton.doClick()
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    assertThat(dialog.isOperationSuccessful).isFalse()
    assertThat(errorMessage).contains("Enabling WHPX requires authorization.")
  }

  @Test
  fun windowsAccelerationErrorsPointToWhpxEnablement() {
    val whpxErrorCodes =
      listOf(
        AccelerationErrorCode.ACCELERATION_NOT_INSTALLED_WIN,
        AccelerationErrorCode.ACCELERATION_OBSOLETE,
        AccelerationErrorCode.DEV_NOT_FOUND_WIN,
        AccelerationErrorCode.DEV_PERMISSION_WIN,
        AccelerationErrorCode.DEV_OPEN_FAILED_WIN,
        AccelerationErrorCode.DEV_IOCTL_FAILED_WIN,
        AccelerationErrorCode.DEV_OBSOLETE_WIN,
      )
    for (code in whpxErrorCodes) {
      assertThat(code.solution).isEqualTo(SolutionCode.ENABLE_WHPX)
      assertThat(code.problem).contains("Windows Hypervisor Platform is not enabled.")
    }
    assertThat(AccelerationErrorCode.NESTED_NOT_SUPPORTED.solutionMessage).doesNotContain("AEHD")
    assertThat(AccelerationErrorCode.INTEL_REQUIRED.solutionMessage).doesNotContain("AEHD")
    assertThat(AccelerationErrorCode.HAXM_REQUIRES_INTEL_CPU.solutionMessage).doesNotContain("AEHD")
  }

  @Test
  fun checkAccelerationRequiresWhpxOnWindows() {
    initializeWindowsEnvironment()
    val sdk = createFakeSdk(includePlatformTools = true)

    val invokedParams = mutableListOf<List<String>>()
    val nonWhpxResult =
      checkAcceleration(sdk) { cmd ->
        invokedParams.add(cmd.parametersList.list)
        if (cmd.parametersList.list == listOf("hyper-v")) 1 else 0
      }
    assertThat(nonWhpxResult).isEqualTo(AccelerationErrorCode.ACCELERATION_NOT_INSTALLED_WIN)
    assertThat(invokedParams).containsExactly(listOf("accel"), listOf("hyper-v")).inOrder()

    val whpxResult = checkAcceleration(sdk) { cmd -> if (cmd.parametersList.list == listOf("hyper-v")) 2 else 0 }
    assertThat(whpxResult).isEqualTo(AccelerationErrorCode.ALREADY_INSTALLED)
  }

  @Test
  fun checkAccelerationEnforcesWhpxBeforeAdvisoryUpdates() {
    initializeWindowsEnvironment()
    val sdkWithoutPlatformTools = createFakeSdk(includePlatformTools = false)

    val nonWhpxResult = checkAcceleration(sdkWithoutPlatformTools) { cmd -> if (cmd.parametersList.list == listOf("hyper-v")) 1 else 0 }
    assertThat(nonWhpxResult).isEqualTo(AccelerationErrorCode.ACCELERATION_NOT_INSTALLED_WIN)

    val whpxResult = checkAcceleration(sdkWithoutPlatformTools) { cmd -> if (cmd.parametersList.list == listOf("hyper-v")) 2 else 0 }
    assertThat(whpxResult).isEqualTo(AccelerationErrorCode.PLATFORM_TOOLS_UPDATE_ADVISED)
  }

  private fun initializeWindowsEnvironment() {
    Environment.initialize(
      object : Environment() {
        override fun getVariable(name: EnvironmentVariable): String? = null

        override fun getSystemProperty(name: SystemProperty): String =
          when (name) {
            SystemProperty.OS_NAME -> "Windows 11"
            SystemProperty.OS_ARCH -> "amd64"
          }

        override val isRosetta: Boolean = false
        override val isWindowsArm64: Boolean = false
      }
    )
  }

  private fun createFakeSdk(includePlatformTools: Boolean): AndroidSdkHandler {
    val sdkDir = tempFolder.newFolder().toPath()
    val emulatorDir = Files.createDirectories(sdkDir.resolve("emulator"))

    Files.createFile(emulatorDir.resolve("emulator"))
    Files.createFile(emulatorDir.resolve("emulator.exe"))
    Files.createFile(emulatorDir.resolve("emulator-check"))
    Files.createFile(emulatorDir.resolve("emulator-check.exe"))

    Files.writeString(
      emulatorDir.resolve("package.xml"),
      """
      <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
      <ns2:repository xmlns:ns2="http://schemas.android.com/repository/android/common/01"
                      xmlns:ns3="http://schemas.android.com/repository/android/generic/01">
        <localPackage path="emulator">
          <type-details xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="ns3:genericDetailsType"/>
          <revision><major>36</major><minor>5</minor><micro>10</micro></revision>
          <display-name>Android Emulator</display-name>
        </localPackage>
      </ns2:repository>
      """
        .trimIndent(),
    )
    if (includePlatformTools) {
      val platformToolsDir = Files.createDirectories(sdkDir.resolve("platform-tools"))
      Files.writeString(
        platformToolsDir.resolve("package.xml"),
        """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <ns2:repository xmlns:ns2="http://schemas.android.com/repository/android/common/01"
                        xmlns:ns3="http://schemas.android.com/repository/android/generic/01">
          <localPackage path="platform-tools">
            <type-details xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="ns3:genericDetailsType"/>
            <revision><major>35</major><minor>0</minor><micro>0</micro></revision>
            <display-name>Android SDK Platform-Tools</display-name>
          </localPackage>
        </ns2:repository>
        """
          .trimIndent(),
      )
    }
    return AndroidSdkHandler.getInstance(AndroidLocationsSingleton, sdkDir)
  }

  private fun getRoot(component: Component): Component {
    var root = component
    while (root.parent != null) {
      root = root.parent
    }
    return root
  }
}
