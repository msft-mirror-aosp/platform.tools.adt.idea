/*
 * Copyright (C) 2016 The Android Open Source Project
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

import com.android.SdkConstants
import com.android.prefs.AndroidLocationsSingleton
import com.android.sdklib.IAndroidTarget
import com.android.sdklib.OptionalLibrary
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.idea.IdeInfo
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.io.FilePaths
import com.android.tools.idea.progress.StudioLoggerProgressIndicator
import com.android.tools.idea.sdk.AndroidSdks.PreparedSdk
import com.android.tools.idea.startup.ExternalAnnotationsSupport
import com.android.tools.sdk.AndroidSdkData
import com.android.tools.sdk.CompatibilityRenderTarget
import com.android.tools.sdk.EmbeddedRenderTarget
import com.android.tools.sdk.needsAnnotationsJarInClasspath
import com.google.common.annotations.VisibleForTesting
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkModificator
import com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil
import com.intellij.openapi.roots.JavadocOrderRootType
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.libraries.ui.OrderRoot
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiElement
import com.intellij.serviceContainer.NonInjectable
import java.io.File
import java.nio.file.Path
import org.jetbrains.android.sdk.AndroidSdkAdditionalData
import org.jetbrains.android.sdk.AndroidSdkType
import org.jetbrains.android.sdk.getInstance as getAndroidPlatform
import org.jetbrains.android.util.AndroidBuildCommonUtils

open class AndroidSdksImpl @NonInjectable @VisibleForTesting constructor(private val ideInfo: IdeInfo) : AndroidSdks {
  @Volatile private var sdkData: AndroidSdkData? = null

  constructor() : this(IdeInfo.getInstance())

  override fun findSuitableAndroidSdk(targetHash: String): Sdk? = allAndroidSdks.firstOrNull {
    AndroidSdkAdditionalData.from(it)?.buildTargetHashString == targetHash
  }

  override fun setSdkData(data: AndroidSdkData?) {
    sdkData = data
  }

  override fun tryToChooseSdkHandler(): AndroidSdkHandler =
    tryToChooseAndroidSdk()?.sdkHandler ?: AndroidSdkHandler.getInstance(AndroidLocationsSingleton, null)

  override fun tryToChooseAndroidSdk(): AndroidSdkData? {
    if (sdkData == null) {
      if (ideInfo.isAndroidStudio || ideInfo.isGameTools) {
        val path = AndroidSdkPathStore.getInstance().androidSdkPathIfValid
        if (path != null) {
          sdkData = AndroidSdkData.getSdkData(path)
          if (sdkData != null) {
            return sdkData
          }
        }
      }

      for (path in getAndroidSdkPathsFromExistingPlatforms()) {
        sdkData = AndroidSdkData.getSdkData(path)
        if (sdkData != null) {
          break
        }
      }
    }
    return sdkData
  }

  private fun getAndroidSdkPathsFromExistingPlatforms(): List<Path> {
    val result = mutableListOf<Path>()
    for (androidSdk in allAndroidSdks) {
      val androidPlatform = getAndroidPlatform(androidSdk) ?: continue
      // Put default platforms in the list before non-default ones so they'll be looked at first.
      val sdkPath = androidPlatform.sdkData.location
      if (sdkPath in result) {
        continue
      }
      if (androidSdk.name.startsWith(AndroidSdks.SDK_NAME_PREFIX)) {
        result.add(0, sdkPath)
      } else {
        result.add(sdkPath)
      }
    }
    return result
  }

  override fun getAllAndroidSdks(): List<Sdk> =
    ReadAction.nonBlocking<List<Sdk>> { ProjectJdkTable.getInstance().getSdksOfType(AndroidSdkType.getInstance()) }.executeSynchronously()

  override fun tryToCreate(sdkPath: File, targetHashString: String): Sdk? {
    val sdkData = AndroidSdkData.getSdkData(sdkPath) ?: return null
    sdkData.sdkHandler.getRepoManager(StudioLoggerProgressIndicator(AndroidSdks::class.java)).markInvalid()
    val target = sdkData.findTargetByHashString(targetHashString) ?: return null
    return create(target, sdkData.locationFile, addRoots = true)
  }

  override fun create(target: IAndroidTarget, sdkPath: File, addRoots: Boolean): Sdk? =
    create(target, sdkPath, chooseNameForNewLibrary(target), addRoots)

  override fun create(target: IAndroidTarget, sdkPath: File, sdkName: String, addRoots: Boolean): Sdk? {
    val preparedSdk = prepareSdk(target, sdkPath, sdkName, addRoots) ?: return null
    return WriteAction.computeAndWait<Sdk, RuntimeException> { preparedSdk.commit() }
  }

  override fun prepareSdk(target: IAndroidTarget, sdkPath: File, sdkName: String, addRoots: Boolean): PreparedSdk? {
    val androidPlatformToAutocreate = StudioFlags.ANDROID_PLATFORM_TO_AUTOCREATE.get()
    if (androidPlatformToAutocreate > 0) {
      val actualLevel = target.version.androidApiLevel.majorVersion
      check(actualLevel == androidPlatformToAutocreate) {
        "Created an Android platform with API-level==$actualLevel, but expected to create one with API-level==$androidPlatformToAutocreate. " +
          "This could mean that you need to manifest an additional dependency."
      }
    }

    if (target.additionalLibraries.isNotEmpty()) {
      // Do not create an IntelliJ SDK for add-ons. Add-ons should be handled as module-level library dependencies.
      // Instead, create the add-on parent, if missing.
      val parentHashString = target.parent?.hashString()
      if (parentHashString != null && findSuitableAndroidSdk(parentHashString) == null) {
        tryToCreate(sdkPath, parentHashString)
      }
      return null
    }

    val table = ProjectJdkTable.getInstance()
    val tempName = SdkConfigurationUtil.createUniqueSdkName(AndroidSdkType.SDK_NAME, table.allJdks.asList())
    val sdk = table.createSdk(tempName, AndroidSdkType.getInstance())
    val sdkModificator = getAndInitialiseSdkModificator(sdk, target)
    sdkModificator.homePath = FileUtil.toSystemIndependentName(sdkPath.path)
    if (addRoots) {
      setUpSdkRootsAndAnnotations(target, sdkModificator)
    }
    return PreparedSdk(target, sdk, sdkModificator, sdkName)
  }

  override fun setUpSdk(androidSdk: Sdk, target: IAndroidTarget, sdkName: String, allSdks: Collection<Sdk>) {
    val sdkModificator = getAndInitialiseSdkModificator(androidSdk, target)
    sdkModificator.name = SdkConfigurationUtil.createUniqueSdkName(sdkName, allSdks)
    setUpSdkRootsAndAnnotations(target, sdkModificator)
    WriteAction.runAndWait<RuntimeException> { sdkModificator.commitChanges() }
  }

  private fun setUpSdkRootsAndAnnotations(target: IAndroidTarget, sdkModificator: SdkModificator) {
    val newRoots = getLibraryRootsForTarget(target, FilePaths.stringToFile(sdkModificator.homePath), addPlatformAndAddOnJars = true)
    sdkModificator.removeAllRoots()
    for (orderRoot in newRoots) {
      sdkModificator.addRoot(orderRoot.file, orderRoot.type)
    }
    findAndSetPlatformSources(target, sdkModificator)

    // TODO move this method to Jdks.
    ExternalAnnotationsSupport.attachJdkAnnotations(sdkModificator)
  }

  override fun findAndSetPlatformSources(target: IAndroidTarget, sdkModificator: SdkModificator) {
    val sources = findPlatformSources(target) ?: return
    val virtualFile = VfsUtil.findFileByIoFile(sources, true) ?: return
    if (virtualFile !in sdkModificator.getRoots(OrderRootType.SOURCES)) {
      sdkModificator.addRoot(virtualFile, OrderRootType.SOURCES)
    }
  }

  override fun findPlatformSources(target: IAndroidTarget): File? {
    val realTarget = if (target is CompatibilityRenderTarget) target.realTarget else target
    if (realTarget == null || realTarget is EmbeddedRenderTarget) {
      return null
    }
    return File(realTarget.getPath(IAndroidTarget.SOURCES).toString()).takeIf { it.isDirectory }
  }

  override fun getLibraryRootsForTarget(target: IAndroidTarget, sdkPath: File?, addPlatformAndAddOnJars: Boolean): List<OrderRoot> {
    val result = mutableListOf<OrderRoot>()

    if (addPlatformAndAddOnJars) {
      for (file in getPlatformAndAddOnJars(target)) {
        result.add(OrderRoot(file, OrderRootType.CLASSES))
      }
    }
    val platformFolder = getPlatformFolder(target) ?: return result

    val targetDir = if (target.isPlatform) platformFolder else findFileInLocalFileSystem(target.location)
    var docsOrSourcesFound = targetDir != null && addJavaDocAndSources(result, targetDir)

    val sdkDir = sdkPath?.let(ExternalSystemUtil::refreshAndFindFileByIoFile)
    val sourcesDir = sdkDir?.let {
      docsOrSourcesFound = addJavaDocAndSources(result, sdkDir) || docsOrSourcesFound
      VfsUtil.refreshAndFindChild(sdkDir, SdkConstants.FD_PKG_SOURCES)
    }

    // todo: replace it by target.getPath(SOURCES) when it'll be up to date
    if (sourcesDir != null && sourcesDir.isDirectory) {
      val platformSourcesDir = VfsUtil.refreshAndFindChild(sourcesDir, platformFolder.name)
      if (platformSourcesDir != null && platformSourcesDir.isDirectory) {
        result.add(OrderRoot(platformSourcesDir, OrderRootType.SOURCES))
        docsOrSourcesFound = true
      }
    }

    if (!docsOrSourcesFound) {
      VirtualFileManager.getInstance().findFileByUrl(AndroidSdkType.DEFAULT_EXTERNAL_DOCUMENTATION_URL)?.let {
        result.add(OrderRoot(it, JavadocOrderRootType.getInstance()))
      }
    }

    val resFolderPath = target.getPath(IAndroidTarget.RESOURCES).toString()
    findFileInLocalFileSystem(resFolderPath)?.let { result.add(OrderRoot(it, OrderRootType.CLASSES)) }

    // Explicitly add annotations.jar unless the target platform already provides it (API16+).
    if (sdkPath != null && target.needsAnnotationsJarInClasspath()) {
      val annotationsJarPath = File(sdkPath, FileUtil.toSystemDependentName(AndroidBuildCommonUtils.ANNOTATIONS_JAR_RELATIVE_PATH))
      findFileInJarFileSystem(annotationsJarPath.path)?.let { result.add(OrderRoot(it, OrderRootType.CLASSES)) }
    }

    return result
  }

  private fun getPlatformAndAddOnJars(target: IAndroidTarget): List<VirtualFile> {
    val platformFolder = getPlatformFolder(target) ?: return emptyList()
    val androidJar = VfsUtil.refreshAndFindChild(platformFolder, SdkConstants.FN_FRAMEWORK_LIBRARY) ?: return emptyList()
    return buildList {
      findFileInJarFileSystem(androidJar.toNioPath().toString())?.let(::add)
      for (library in target.additionalLibraries) {
        getRoot(library)?.let(::add)
      }
    }
  }

  private fun getRoot(library: OptionalLibrary): VirtualFile? = library.jar?.let { findFileInJarFileSystem(it.toString()) }

  override fun chooseNameForNewLibrary(target: IAndroidTarget): String {
    if (target.isPlatform) {
      return "${AndroidSdks.SDK_NAME_PREFIX}${target.version} Platform"
    }
    val parentPrefix = target.parent?.let { "${it.versionName} " }.orEmpty()
    return "${AndroidSdks.SDK_NAME_PREFIX}$parentPrefix${target.name}"
  }

  override fun isAndroidSdk(sdk: Sdk): Boolean = sdk.sdkType === AndroidSdkType.getInstance()

  @VisibleForTesting
  override fun replaceLibraries(sdk: Sdk, libraries: Array<VirtualFile>) {
    val sdkModificator = sdk.sdkModificator
    sdkModificator.removeRoots(OrderRootType.CLASSES)
    for (library in libraries) {
      sdkModificator.addRoot(library, OrderRootType.CLASSES)
    }
    WriteAction.run<RuntimeException> { sdkModificator.commitChanges() }
  }

  override fun isInAndroidSdk(element: PsiElement): Boolean {
    val file = element.containingFile?.virtualFile ?: return false
    return isInAndroidSdk(element.project, file)
  }

  override fun isInAndroidSdk(project: Project, file: VirtualFile): Boolean {
    val projectFileIndex = ProjectRootManager.getInstance(project).fileIndex
    return projectFileIndex.findContainingSdks(file).any { sdkEntity ->
      val sdk = ProjectJdkTable.getInstance().findJdk(sdkEntity.name, sdkEntity.type)
      sdk?.sdkType is AndroidSdkType
    }
  }

  companion object {
    private fun getAndInitialiseSdkModificator(androidSdk: Sdk, target: IAndroidTarget): SdkModificator =
      androidSdk.sdkModificator.apply { sdkAdditionalData = AndroidSdkAdditionalData(androidSdk).apply { setBuildTarget(target) } }

    private fun getPlatformPath(target: IAndroidTarget): String = if (target.isPlatform) target.location else target.parent!!.location

    private fun getPlatformFolder(target: IAndroidTarget): VirtualFile? {
      return LocalFileSystem.getInstance().refreshAndFindFileByPath(FileUtil.toSystemIndependentName(getPlatformPath(target)))
    }

    private fun addJavaDocAndSources(orderRoots: MutableList<OrderRoot>, sdkFolder: VirtualFile): Boolean {
      var found = false

      val javadocFolder = findJavadocFolder(sdkFolder)
      if (javadocFolder != null) {
        orderRoots.add(OrderRoot(javadocFolder, JavadocOrderRootType.getInstance()))
        found = true
      }

      val sourcesFolder = VfsUtil.refreshAndFindChild(sdkFolder, SdkConstants.FD_SOURCES)
      if (sourcesFolder != null) {
        orderRoots.add(OrderRoot(sourcesFolder, OrderRootType.SOURCES))
        found = true
      }
      return found
    }

    private fun findJavadocFolder(folder: VirtualFile): VirtualFile? =
      VfsUtil.refreshAndFindChild(folder, SdkConstants.FD_DOCS)?.let { VfsUtil.refreshAndFindChild(it, SdkConstants.FD_DOCS_REFERENCE) }

    private fun findFileInLocalFileSystem(path: String): VirtualFile? = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(path))

    private fun findFileInJarFileSystem(path: String): VirtualFile? {
      val canonicalPath = FileUtil.toCanonicalPath(path)
      return JarFileSystem.getInstance().refreshAndFindFileByPath(canonicalPath + JarFileSystem.JAR_SEPARATOR)
    }
  }
}
