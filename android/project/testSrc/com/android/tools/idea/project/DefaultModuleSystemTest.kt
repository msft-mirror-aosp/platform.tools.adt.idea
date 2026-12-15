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
package com.android.tools.idea.project

import com.android.tools.idea.model.MergedManifestModificationListener
import com.android.tools.idea.projectsystem.SourceProviderManager
import com.android.tools.idea.projectsystem.getModuleSystem
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.DumbModeTestUtils
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.jetbrains.android.AndroidTestCase

class DefaultModuleSystemTest : AndroidTestCase() {
  override fun setUp() {
    super.setUp()
    MergedManifestModificationListener.ensureSubscribed(project)
  }

  fun testGetPackageName_noOverrides() {
    val packageName = (myModule.getModuleSystem() as DefaultModuleSystem).getPackageName()
    assertThat(packageName).isEqualTo("p1.p2")
  }

  fun testGetPackageName_offEdtInDumbModeFallsBackToPrimaryManifest() {
    var packageName: String? = null
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      packageName =
        ApplicationManager.getApplication()
          .executeOnPooledThread<String?> {
            assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
            assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
            (myModule.getModuleSystem() as DefaultModuleSystem).getPackageName()
          }
          .get(10, TimeUnit.SECONDS)
    }
    assertThat(packageName).isEqualTo("p1.p2")
  }

  fun testGetPackageName_unsavedManifestEditReflectedInDumbMode() {
    val manifestFile = SourceProviderManager.getInstance(myFacet).mainManifestFile!!
    assertThat(FileDocumentManager.getInstance().getCachedDocument(manifestFile)).isNull()

    var initialPackageName: String? = null
    var firstEditPackageName: String? = null
    var secondEditPackageName: String? = null
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      // Populate PACKAGE_NAME_KEY while no Document is cached yet.
      initialPackageName =
        ApplicationManager.getApplication()
          .executeOnPooledThread<String?> {
            assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
            assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
            (myModule.getModuleSystem() as DefaultModuleSystem).getPackageName()
          }
          .get(10, TimeUnit.SECONDS)

      // Create and edit the Document without saving to disk so VirtualFile.modificationStamp does not change.
      val document = FileDocumentManager.getInstance().getDocument(manifestFile)!!
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(document.text.replace("p1.p2", "com.example.unsaved"))
      }
      assertThat(FileDocumentManager.getInstance().isDocumentUnsaved(document)).isTrue()

      firstEditPackageName =
        ApplicationManager.getApplication()
          .executeOnPooledThread<String?> {
            assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
            assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
            (myModule.getModuleSystem() as DefaultModuleSystem).getPackageName()
          }
          .get(10, TimeUnit.SECONDS)

      // Subsequent unsaved edit on the already-cached Document is also reflected immediately.
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(document.text.replace("com.example.unsaved", "com.example.unsaved2"))
      }
      assertThat(FileDocumentManager.getInstance().isDocumentUnsaved(document)).isTrue()

      secondEditPackageName =
        ApplicationManager.getApplication()
          .executeOnPooledThread<String?> {
            assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
            assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
            (myModule.getModuleSystem() as DefaultModuleSystem).getPackageName()
          }
          .get(10, TimeUnit.SECONDS)
    }
    assertThat(initialPackageName).isEqualTo("p1.p2")
    assertThat(firstEditPackageName).isEqualTo("com.example.unsaved")
    assertThat(secondEditPackageName).isEqualTo("com.example.unsaved2")
  }

  fun testGetPackageName_manifestCreatedAfterNullLookupInDumbMode() {
    val manifestFile = SourceProviderManager.getInstance(myFacet).mainManifestFile!!
    val manifestDir = manifestFile.parent
    val manifestName = manifestFile.name
    WriteAction.run<IOException> { manifestFile.delete(this) }
    assertThat(SourceProviderManager.getInstance(myFacet).mainManifestFile).isNull()

    var absentPackageName: String? = "unexpected"
    var createdPackageName: String? = null
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      absentPackageName =
        ApplicationManager.getApplication()
          .executeOnPooledThread<String?> {
            assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
            assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
            (myModule.getModuleSystem() as DefaultModuleSystem).getPackageName()
          }
          .get(10, TimeUnit.SECONDS)

      WriteAction.run<IOException> {
        val created = manifestDir.createChildData(this, manifestName)
        VfsUtil.saveText(
          created,
          """<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.created"/>""",
        )
      }

      createdPackageName =
        ApplicationManager.getApplication()
          .executeOnPooledThread<String?> {
            assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
            assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
            (myModule.getModuleSystem() as DefaultModuleSystem).getPackageName()
          }
          .get(10, TimeUnit.SECONDS)
    }
    assertThat(absentPackageName).isNull()
    assertThat(createdPackageName).isEqualTo("com.example.created")
  }
}
