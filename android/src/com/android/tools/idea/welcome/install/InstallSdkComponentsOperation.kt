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
package com.android.tools.idea.welcome.install

import com.android.repository.api.RemotePackage
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.idea.sdk.StudioDownloader
import com.android.tools.idea.sdk.wizard.SdkQuickfixUtils.PackageResolutionException
import com.android.tools.idea.util.formatElementListString
import com.google.common.annotations.VisibleForTesting
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.text.StringUtil
import java.util.concurrent.atomic.AtomicBoolean

/** Install or updates SDK components if needed. */
class InstallSdkComponentsOperation(
  private val context: InstallContext,
  private val sdkHandler: AndroidSdkHandler,
  private val components: Collection<InstallableSdkComponentTreeNode>,
  private val sdkComponentInstaller: SdkComponentInstaller,
  private val progressRatio: Double,
) {
  @Throws(WizardException::class, InstallationCancelledException::class)
  fun execute() {
    context.run(::perform, progressRatio)
  }

  @Throws(WizardException::class, InstallationCancelledException::class)
  private fun perform(indicator: ProgressIndicator) {
    indicator.text = "Checking for updated SDK components"
    var packages: List<RemotePackage> =
      try {
        sdkComponentInstaller.getPackagesToInstall(sdkHandler, components)
      } catch (e: PackageResolutionException) {
        throw WizardException("Failed to determine required packages", e)
      }
    while (packages.isNotEmpty()) {
      indicator.fraction = 0.0
      val logger = SdkManagerProgressIndicatorIntegration(indicator, context)
      sdkComponentInstaller.installPackages(sdkHandler, packages, StudioDownloader(), logger)
      // If we didn't set remote information on the installer we assume we weren't expecting
      // updates. So set false for
      // defaultUpdateAvailable so we don't think everything failed to install.
      packages =
        try {
          sdkComponentInstaller.getPackagesToInstall(sdkHandler, components)
        } catch (e: PackageResolutionException) {
          throw WizardException("Failed to determine required packages", e)
        }
      getRetryMessage(packages)?.let { message -> promptToRetry(message, logger.errors) }
    }
    context.print("Android SDK is up to date.\n", ConsoleViewContentType.SYSTEM_OUTPUT)
    indicator.fraction = 1.0 // 100%
  }

  /** Shows a retry prompt. Throws an exception to stop the setup process if the user presses cancel or returns normally otherwise. */
  @Throws(InstallationCancelledException::class)
  private fun promptToRetry(prompt: String, failureDescription: String) {
    val response = AtomicBoolean(false)
    val application = ApplicationManager.getApplication()
    application.invokeAndWait(
      {
        val wrappedPrompt = prompt.replace("(\\p{Print}{30,50}([\\h\\n]|$))".toRegex(), "$1\n")
        val wrappedFailure =
          failureDescription.replace("(\\p{Print}{30,50}([\\h\\n]|$))".toRegex(), "$1\n").replace("(\\p{Print}{30,50}/)".toRegex(), "$1\n")
        val i =
          Messages.showDialog(
            null,
            wrappedPrompt,
            "Android Studio Setup",
            wrappedFailure,
            arrayOf("Retry", "Cancel"),
            0,
            0,
            Messages.getErrorIcon(),
          )
        response.set(i == Messages.YES)
      },
      ModalityState.any(),
    )
    if (!response.get()) {
      throw InstallationCancelledException()
    } else {
      context.print(failureDescription + "\n", ConsoleViewContentType.ERROR_OUTPUT)
    }
  }

  companion object {
    @VisibleForTesting
    internal fun getRetryMessage(packages: Collection<RemotePackage>): String? {
      if (packages.isEmpty()) {
        return null
      }
      return formatElementListString(
        packages.map { StringUtil.escapeXmlEntities(it.displayName) },
        "The following SDK component was not installed: %s",
        "The following SDK components were not installed: %1\$s and %2\$s",
        "The following SDK components were not installed: %1\$s and %2\$s more",
      )
    }
  }
}
