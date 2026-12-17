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
package com.android.tools.idea.welcome.wizard

import com.android.annotations.concurrency.Slow
import com.android.prefs.AndroidLocationsSingleton
import com.android.repository.api.RemotePackage
import com.android.repository.api.RepoManager
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.idea.avdmanager.HardwareAccelerationCheck.isChromeOSAndIsNotHWAccelerated
import com.android.tools.idea.observable.ObservableValue
import com.android.tools.idea.observable.core.ObjectValueProperty
import com.android.tools.idea.progress.StudioLoggerProgressIndicator
import com.android.tools.idea.sdk.StudioDownloader
import com.android.tools.idea.sdk.StudioSettingsController
import com.android.tools.idea.sdk.wizard.SdkQuickfixUtils
import com.android.tools.idea.welcome.config.FirstRunWizardMode
import com.android.tools.idea.welcome.install.AndroidPlatformSdkComponentTreeNode
import com.android.tools.idea.welcome.install.AndroidSdkComponentTreeNode
import com.android.tools.idea.welcome.install.AndroidVirtualDeviceSdkComponentTreeNode
import com.android.tools.idea.welcome.install.InstallContext
import com.android.tools.idea.welcome.install.InstallableSdkComponentTreeNode
import com.android.tools.idea.welcome.install.SdkComponentCategoryTreeNode
import com.android.tools.idea.welcome.install.SdkComponentInstaller
import com.android.tools.idea.welcome.install.SdkComponentTreeNode
import com.android.tools.idea.welcome.install.WizardException
import com.android.tools.idea.wizard.model.WizardModel
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.util.containers.orNull
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.Optional
import java.util.function.Supplier
import kotlin.io.path.isDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Contains all the data which Studio should collect in the First Run Wizard
class FirstRunWizardModel(
  private val mode: FirstRunWizardMode,
  initialSdkLocation: Path,
  installUpdates: Boolean,
  private val sdkComponentInstaller: SdkComponentInstaller,
  private val tracker: FirstRunWizardTracker,
) : WizardModel() {
  enum class InstallationType {
    STANDARD,
    CUSTOM,
  }

  val isStandardInstallSupported = initialSdkLocation.toString().isNotEmpty()
  var installationType: InstallationType? = null

  val localHandlerProperty: ObjectValueProperty<AndroidSdkHandler> =
    ObjectValueProperty(AndroidSdkHandler.getInstance(AndroidLocationsSingleton, initialSdkLocation))
  private val localHandler
    get() = localHandlerProperty.get()

  val sdkInstallLocationProperty: ObservableValue<Optional<Path>> = localHandlerProperty.transform { Optional.ofNullable(it.location) }
  val sdkInstallLocation: Path?
    get() = sdkInstallLocationProperty.get().orNull()

  /** Should store the root node of the component tree. */
  val componentTree: SdkComponentTreeNode

  val initialSdkExists: Boolean

  init {
    val handler = localHandler
    val createAvd = !isChromeOSAndIsNotHWAccelerated() && mode.shouldCreateAvd()
    val (tree, sdkExists) =
      runOffEdt("Finding Available SDK Components") {
        val progress = StudioLoggerProgressIndicator(javaClass)
        handler
          .getRepoManager(progress)
          .loadSynchronously(
            cacheExpirationMs = RepoManager.DEFAULT_EXPIRATION_PERIOD_MS,
            progress = progress,
            downloader = StudioDownloader(),
            settings = StudioSettingsController.getInstance(),
          )
        val root = createComponentTree(handler, createAvd, installUpdates)
        root.updateState(handler)
        val exists = initialSdkLocation.isDirectory() && handler.getRepoManager(progress).packages.localPackages.isNotEmpty()
        root to exists
      }
    componentTree = tree
    initialSdkExists = sdkExists
  }

  fun getPackagesToInstallSupplier(): Supplier<Collection<RemotePackage>?> = Supplier {
    val handler = localHandler
    val components: Iterable<InstallableSdkComponentTreeNode> = componentTree.childrenToInstall
    try {
      runOffEdt("Fetching packages to install") { sdkComponentInstaller.getPackagesToInstall(handler, components) }
    } catch (e: SdkQuickfixUtils.PackageResolutionException) {
      logger<StudioFirstRunWelcomeScreen>().warn(e)
      null
    }
  }

  private fun <T> runOffEdt(title: String, action: () -> T): T {
    return if (ApplicationManager.getApplication().isDispatchThread) {
      runWithModalProgressBlocking(
        owner = ModalTaskOwner.guess(),
        title = title,
        cancellation = TaskCancellation.nonCancellable(),
      ) {
        withContext(Dispatchers.IO) { action() }
      }
    } else {
      action()
    }
  }

  @Slow
  private fun createComponentTree(handler: AndroidSdkHandler, createAvd: Boolean, installUpdates: Boolean): SdkComponentTreeNode {
    val components: MutableList<SdkComponentTreeNode> =
      mutableListOf(
        AndroidSdkComponentTreeNode(installUpdates),
        AndroidPlatformSdkComponentTreeNode.createSubtree(installUpdates),
      )

    if (createAvd) {
      val avdSdkComponent = AndroidVirtualDeviceSdkComponentTreeNode(installUpdates)
      if (avdSdkComponent.isAvdCreationNeeded(handler)) {
        components.add(avdSdkComponent)
      }
    }
    return SdkComponentCategoryTreeNode("Root", "Root node that is not supposed to appear in the UI", components)
  }

  /**
   * Installs all components in the `componentTree` that are configured to be installed. Once the components have been installed, the SDK
   * path and installer timestamp are stored in preferences.
   *
   * @param progressStep used to provide feedback on installation progress
   */
  @Throws(WizardException::class)
  fun installComponents(progressStep: InstallComponentsProgressStep) {
    val sdkHandler = localHandler

    tracker.trackSdkComponentsToInstall(componentTree.childrenToInstall.map { it.sdkComponentsMetricKind() })

    sdkComponentInstaller.installComponents(
      componentTree.childrenToInstall,
      InstallContext(createTempDir(), progressStep),
      mode.installerTimestamp,
      ModalityState.stateForComponent(progressStep.component),
      sdkHandler,
      getDestination(),
    )
  }

  @Throws(WizardException::class)
  private fun getDestination(): File {
    val destinationPath = sdkInstallLocation ?: throw WizardException("SDK install path is null")

    val destination = destinationPath.toFile()
    if (destination.isFile) {
      throw WizardException("Path $destinationPath does not point to a directory")
    }
    return destination
  }

  override fun handleFinished() {}
}

fun createTempDir(): File {
  val tempDirectory: File
  try {
    tempDirectory = FileUtil.createTempDirectory("AndroidStudio", "FirstRun", true)
  } catch (e: IOException) {
    throw WizardException("Unable to create temporary folder: " + e.message, e)
  }
  return tempDirectory
}
