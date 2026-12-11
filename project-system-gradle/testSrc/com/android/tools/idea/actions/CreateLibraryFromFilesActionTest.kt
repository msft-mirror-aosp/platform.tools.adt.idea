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
package com.android.tools.idea.actions

import com.android.tools.adtui.swing.HeadlessDialogRule
import com.android.tools.adtui.swing.createModalDialogAndInteractWithIt
import com.android.tools.idea.gradle.project.sync.snapshots.LightGradleTestProjects
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.gradleModule
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.intellij.application.options.ModulesComboBox
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.TestActionEvent
import com.intellij.util.ui.UIUtil
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Unit tests for [CreateLibraryFromFilesAction]. */
@RunWith(JUnit4::class)
@RunsInEdt
class CreateLibraryFromFilesActionTest {
  private val projectRule = AndroidProjectRule.testProject(LightGradleTestProjects.SIMPLE_APPLICATION).onEdt()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(projectRule).around(HeadlessDialogRule())

  private fun createDummyJarFile(relativePath: String = "libs/sample.jar"): VirtualFile {
    val jarFile = File(projectRule.project.basePath, relativePath)
    jarFile.parentFile.mkdirs()
    // Include a real .class entry so RootDetectionUtil.detectRoots auto-detects a CLASSES root
    // without prompting ChooseElementsDialog.
    val classEntryPath = "${CreateLibraryFromFilesActionTest::class.java.name.replace('.', '/')}.class"
    val classBytes =
      requireNotNull(CreateLibraryFromFilesActionTest::class.java.classLoader.getResourceAsStream(classEntryPath)).use {
        it.readBytes()
      }
    ZipOutputStream(FileOutputStream(jarFile)).use { zos ->
      zos.putNextEntry(ZipEntry(classEntryPath))
      zos.write(classBytes)
      zos.closeEntry()
    }
    return requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(jarFile))
  }

  private fun createEvent(vararg files: VirtualFile) =
    TestActionEvent.createTestEvent(
      SimpleDataContext.builder().add(CommonDataKeys.PROJECT, projectRule.project).add(CommonDataKeys.VIRTUAL_FILE_ARRAY, files).build()
    )

  @Test
  fun actionPerformedOpensDialogWithGradleModulesPopulated() {
    // Placing the JAR under app/libs lets CreateGradleLibraryFromFilesDialog.findModule select :app.
    val jarFile = createDummyJarFile("app/libs/sample.jar")
    val appModule = requireNotNull(projectRule.project.gradleModule(":app"))

    val action = CreateLibraryFromFilesAction()
    createModalDialogAndInteractWithIt({ action.actionPerformed(createEvent(jarFile)) }) { dialog ->
      assertThat(dialog.title).isEqualTo("Create Library")
      val modulesComboBox = requireNotNull(UIUtil.findComponentOfType(dialog.contentPanel, ModulesComboBox::class.java))
      val listedModuleSuffixes =
        (0 until modulesComboBox.itemCount).mapNotNull { modulesComboBox.getItemAt(it)?.name?.removePrefix(projectRule.project.name) }
      assertThat(listedModuleSuffixes).containsExactly(".app", ".app.androidTest", ".app.main", ".app.unitTest")
      assertThat(modulesComboBox.selectedModule).isEqualTo(appModule)
      dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
    }
  }

  @Test
  fun updateEnablesActionForJarFileAndDisablesForEmptySelection() {
    val jarFile = createDummyJarFile("libs/sample.jar")
    val action = CreateLibraryFromFilesAction()

    val jarEvent = createEvent(jarFile)
    action.update(jarEvent)
    assertThat(jarEvent.presentation.isEnabledAndVisible).isTrue()

    val emptyEvent = createEvent()
    action.update(emptyEvent)
    assertThat(emptyEvent.presentation.isEnabledAndVisible).isFalse()
  }
}
