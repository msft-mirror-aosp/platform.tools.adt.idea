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
package com.android.tools.idea.navigator.nodes.apk

import com.android.tools.idea.testing.Facets.createAndAddApkFacet
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.nodes.PsiFileNode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.vfs.LocalFileSystem
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.jetbrains.android.AndroidTestCase
import org.mockito.Mockito.mock

class ApkModuleNodeTest : AndroidTestCase() {

  fun testConstructUnderBackgroundReadActionDoesNotPerformSyncVfsRefresh() {
    val apkFacet = createAndAddApkFacet(myModule)
    val tempDir = Files.createTempDirectory("apk-module-node-test-").toFile()
    try {
      // Load tempDir's children into VFS while it is empty, then write the APK on disk outside VFS
      // (matching ApkReloader.replaceProjectFiles deleting and recreating the APK outside VFS).
      val tempDirVf = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDir))
      assertThat(tempDirVf.children).isEmpty()

      val unindexedApk = File(tempDir, "unindexed.apk")
      ZipOutputStream(FileOutputStream(unindexedApk)).use { zos ->
        zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
        zos.closeEntry()
      }
      apkFacet.configuration.APK_PATH = unindexedApk.absolutePath

      val settings = mock(ViewSettings::class.java)
      ApplicationManager.getApplication()
        .executeOnPooledThread {
          ReadAction.run<RuntimeException> {
            ApkModuleNode(project, myModule, myFacet, apkFacet, settings)
          }
        }
        .get()

      // Once VFS knows about the APK, ApkModuleNode still resolves the APK PSI file node cleanly.
      checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(unindexedApk))
      val node =
        ApplicationManager.getApplication()
          .executeOnPooledThread<ApkModuleNode> {
            ReadAction.compute<ApkModuleNode, RuntimeException> {
              ApkModuleNode(project, myModule, myFacet, apkFacet, settings)
            }
          }
          .get()
      val children = ReadAction.compute<Collection<*>, RuntimeException> { node.children }
      assertThat(children.filterIsInstance<PsiFileNode>().map { it.virtualFile?.name }).contains("unindexed.apk")
    } finally {
      tempDir.deleteRecursively()
    }
  }
}
