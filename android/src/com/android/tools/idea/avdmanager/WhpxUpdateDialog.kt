/*
 * Copyright (C) 2025 The Android Open Source Project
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

import com.android.tools.idea.sdk.AndroidSdks
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.JBUI.CurrentTheme.Banner.WARNING_BORDER_COLOR
import icons.StudioIcons
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A dialog that prompts the user to enable the Windows Hypervisor Platform (WHPX). */
class WhpxUpdateDialog
@JvmOverloads
constructor(
  private val project: Project?,
  private val enableWhpxAction: () -> WhpxResult = {
    switchWhpx(AndroidSdks.getInstance().tryToChooseSdkHandler(), enable = true)
  },
  private val rebootNowNotifier: (String, Project?) -> Unit = ::notifyAndReboot,
  private val rebootLaterNotifier: (String, Project?) -> Unit = ::balloonNotifyReboot,
) : DialogWrapper(project) {
  var isOperationSuccessful: Boolean = false
    private set

  init {
    title = "Enable Windows Hypervisor Platform"
    isResizable = false
    init()
  }

  override fun createCenterPanel(): JComponent {
    val panel = JPanel(BorderLayout(0, JBUI.scale(20)))
    panel.border = JBUI.Borders.empty(15)

    // Main Message
    val messageLabel =
      JBLabel("<html>Enable Windows Hypervisor Platform (WHPX) to ensure the Android Emulator remains compatible with your system.</html>")
    panel.add(messageLabel, BorderLayout.NORTH)

    val warningBanner = RebootWarningPanel("Changes will not take effect until after a system restart")
    val warningWrapper =
      JPanel(FlowLayout(FlowLayout.CENTER, 0, 0)).apply {
        isOpaque = false
        add(warningBanner)
      }
    panel.add(warningWrapper, BorderLayout.SOUTH)

    panel.preferredSize = JBUI.size(490, 100)
    return panel
  }

  private fun enableWhpxAndReboot(rebootNow: Boolean) {
    val taskOwner = owner?.let(ModalTaskOwner::component) ?: project?.let(ModalTaskOwner::project) ?: ModalTaskOwner.guess()
    val result =
      runWithModalProgressBlocking(
        owner = taskOwner,
        title = "Enable WHPX",
        cancellation = TaskCancellation.nonCancellable(),
      ) {
        withContext(Dispatchers.IO) { enableWhpxAction() }
      }

    if (result is WhpxResult.Success) {
      isOperationSuccessful = true

      if (rebootNow) {
        rebootNowNotifier("You must restart your system to complete enabling Windows Hypervisor Platform.", project)
      } else {
        rebootLaterNotifier("Restart your system to complete enabling Windows Hypervisor Platform.", project)
      }
    } else {
      logger<WhpxUpdateDialog>().warn("Operation enableWHPX failed: ${result.description}.")
      isOperationSuccessful = false

      when (result) {
        is WhpxResult.AuthorizationRequired -> {
          Messages.showErrorDialog(
            "Enabling WHPX requires authorization. " +
              "Please retry the operation and click \"Yes\" to allow emulator-check.exe to make changes.",
            "Authorization Needed",
          )
        }
        is WhpxResult.EmulatorUpdateNeeded -> {
          Messages.showErrorDialog(
            "Enabling WHPX requires a newer version of the Android Emulator. " +
              "Please update the Android Emulator to version 36.5.7 or higher and retry the operation.",
            "Emulator Update Needed",
          )
        }
        else -> {
          Messages.showErrorDialog(
            "Failed to enable WHPX: ${result.description}. Please consult the IDE log (Help | Show Log).",
            "Operation Failed",
          )
        }
      }
    }
  }

  override fun createActions(): Array<Action> {
    val enableAndRestartAction =
      object : AbstractAction("Enable and Restart Now") {
        override fun actionPerformed(e: ActionEvent?) {
          close(UPDATE_AND_RESTART_EXIT_CODE)
          enableWhpxAndReboot(true)
        }
      }

    // Set OK button as "Enable"
    okAction.putValue(Action.NAME, "Enable")

    return arrayOf(helpAction, cancelAction, enableAndRestartAction, okAction)
  }

  override fun doHelpAction() {
    BrowserUtil.browse("https://developer.android.com/studio/run/emulator-acceleration#vm-windows")
  }

  /* Action when user clicks "Enable" */
  override fun doOKAction() {
    super.doOKAction()
    enableWhpxAndReboot(false)
  }

  private inner class RebootWarningPanel(warningText: String) : EditorNotificationPanel(Status.Warning) {
    init {
      myTextLabel.horizontalAlignment = SwingConstants.CENTER
      myTextLabel.horizontalTextPosition = SwingConstants.RIGHT
      icon(StudioIcons.Common.WARNING)
      text = warningText
      myTextLabel.border = JBUI.Borders.empty()
      border =
        JBUI.Borders.compound(
          JBUI.Borders.customLine(WARNING_BORDER_COLOR, 1),
          JBUI.Borders.empty(12, 16, 12, 16),
        )
    }
  }

  companion object {
    const val UPDATE_AND_RESTART_EXIT_CODE = 101
  }
}
