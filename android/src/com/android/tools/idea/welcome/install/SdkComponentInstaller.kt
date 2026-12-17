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

import com.android.annotations.concurrency.Slow
import com.android.repository.api.Downloader
import com.android.repository.api.ProgressIndicator
import com.android.repository.api.RemotePackage
import com.android.repository.api.RepoManager
import com.android.repository.impl.installer.BasicInstallerFactory
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.idea.progress.StudioLoggerProgressIndicator
import com.android.tools.idea.progress.ThrottledProgressWrapper
import com.android.tools.idea.sdk.IdeSdks
import com.android.tools.idea.sdk.wizard.SdkQuickfixUtils
import com.android.tools.idea.sdk.wizard.SdkQuickfixUtils.PackageResolutionException
import com.android.tools.idea.ui.ApplicationUtils
import com.android.tools.idea.welcome.config.AndroidFirstRunPersistentData
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.application.ModalityState
import java.io.File

/** Installs SDK components. */
class SdkComponentInstaller {
  @Slow
  @Throws(PackageResolutionException::class)
  fun getPackagesToInstall(sdkHandler: AndroidSdkHandler, components: Iterable<InstallableSdkComponentTreeNode>): List<RemotePackage> {
    // TODO: Prompt about connection in handoff case?
    val progress = StudioLoggerProgressIndicator(javaClass)
    val sdkManager = sdkHandler.getRepoManagerAndLoadSynchronously(progress)
    val requests = components.flatMap { it.packagesToInstall }
    return SdkQuickfixUtils.resolve(requests, sdkManager.packages).map { it.remote!! }
  }

  /**
   * Installs all components in the `componentTree` that are configured to be installed. Once the components have been installed, the SDK
   * path and installer timestamp are stored in preferences.
   *
   * @param installableSdkComponents The SDK components to install
   * @param installContext Used to track installation progress
   * @param installerTimestamp Stored in preferences when installation is complete
   * @param modalityState Used when updating preferences
   * @param localHandler Used when running the `configure` step after components are installed
   * @param destination The directory to save the SDK components in
   */
  @Throws(WizardException::class)
  fun installComponents(
    installableSdkComponents: Collection<InstallableSdkComponentTreeNode>,
    installContext: InstallContext,
    installerTimestamp: String?,
    modalityState: ModalityState,
    localHandler: AndroidSdkHandler,
    destination: File,
  ) {
    if (installableSdkComponents.isEmpty()) {
      installContext.print("Nothing to do!", ConsoleViewContentType.NORMAL_OUTPUT)
    }

    val INSTALL_COMPONENTS_OPERATION_PROGRESS_SHARE = 1.0
    try {
      InstallSdkComponentsOperation(
          installContext,
          localHandler,
          installableSdkComponents,
          this,
          INSTALL_COMPONENTS_OPERATION_PROGRESS_SHARE,
        )
        .execute()

      installContext.checkCanceled()
      IdeSdks.getInstance().setAndroidSdkPath(destination)
      ApplicationUtils.invokeWriteActionAndWait(modalityState) {
        AndroidFirstRunPersistentData.getInstance().markSdkUpToDate(installerTimestamp)
      }

      installContext.checkCanceled()
      for (component in installableSdkComponents) {
        component.configure(installContext, localHandler)
      }

      installContext.checkCanceled()
      CheckSdk.check(localHandler)
    } catch (e: InstallationCancelledException) {
      installContext.print("Android Studio setup was canceled", ConsoleViewContentType.ERROR_OUTPUT)
    }
  }

  @Slow
  fun installPackages(sdkHandler: AndroidSdkHandler, packages: List<RemotePackage>, downloader: Downloader, progress: ProgressIndicator) {
    val sdkManager = sdkHandler.getRepoManagerAndLoadSynchronously(StudioLoggerProgressIndicator(this::class.java))
    val throttledProgress = ThrottledProgressWrapper(progress)
    var progressMax = 0.0
    val progressIncrement = 0.9 / (packages.size * 2.0)
    val factory = BasicInstallerFactory()

    packages
      .map { factory.createInstaller(it, sdkManager, downloader) }
      .forEach { installer ->
        progressMax += progressIncrement
        if (installer.prepare(throttledProgress.createSubProgress(progressMax))) {
          installer.complete(throttledProgress.createSubProgress(progressMax + progressIncrement))
        }
        progressMax += progressIncrement
        throttledProgress.fraction = progressMax
      }

    sdkManager.loadSynchronously(RepoManager.DEFAULT_EXPIRATION_PERIOD_MS, throttledProgress.createSubProgress(1.0), null, null)
  }
}
