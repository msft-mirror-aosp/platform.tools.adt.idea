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
package com.android.tools.idea.lint.intentions

import com.android.tools.idea.lint.AbstractAndroidLintTest
import com.android.tools.idea.projectsystem.AndroidModuleSystem
import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.projectsystem.ProjectSystemService
import com.android.tools.idea.testing.moveCaret
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.Module
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory

class AndroidAddStringResourceQuickFixTest : AbstractAndroidLintTest() {

  private data class LayoutQuickFixFixture(
    val file: PsiFile,
    val startElement: PsiElement,
    val quickFix: AndroidAddStringResourceQuickFix,
  )

  private fun createLayoutQuickFix(caretPattern: String = "android:text=\"Hel|lo\""): LayoutQuickFixFixture {
    val layoutFile =
      myFixture.addFileToProject(
        "res/layout/layout.xml",
        """
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
          <TextView android:text="Hello" />
        </LinearLayout>
        """
          .trimIndent(),
      )
    myFixture.configureFromExistingVirtualFile(layoutFile.virtualFile)
    myFixture.moveCaret(caretPattern)
    val startElement = layoutFile.findElementAt(myFixture.caretOffset)!!
    return LayoutQuickFixFixture(layoutFile, startElement, AndroidAddStringResourceQuickFix(startElement))
  }

  fun testIsAvailableFalseWithoutAndroidFacet() {
    val (layoutFile, _, quickFix) = createLayoutQuickFix()
    assertThat(quickFix.isAvailable(project, myFixture.editor, layoutFile)).isTrue()

    val detachedFile = PsiFileFactory.getInstance(project).createFileFromText("detached.xml", layoutFile.fileType, layoutFile.text)
    assertThat(quickFix.isAvailable(project, myFixture.editor, detachedFile)).isFalse()
  }

  fun testInvokeNoOpWhenAttributeBecomesReference() {
    // Anchor on the attribute name token so startElement stays valid when only the value is edited.
    val (layoutFile, startElement, quickFix) = createLayoutQuickFix("android:te|xt=\"Hello\"")
    assertThat(quickFix.isAvailable(project, myFixture.editor, layoutFile)).isTrue()

    WriteCommandAction.runWriteCommandAction(project) {
      val document = myFixture.editor.document
      val start = document.text.indexOf("Hello")
      document.replaceString(start, start + "Hello".length, "@string/already_extracted")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    assertThat(startElement.isValid).isTrue()
    assertThat(quickFix.isAvailable(project, myFixture.editor, layoutFile)).isFalse()
    // Should safely no-op rather than throwing AssertionError.
    quickFix.invoke(project, myFixture.editor, layoutFile)
    quickFix.invokeIntention(project, myFixture.editor, layoutFile, "hello")
  }

  fun testInvokeNoOpWhenStartElementInvalidated() {
    val (layoutFile, startElement, quickFix) = createLayoutQuickFix()
    assertThat(quickFix.isAvailable(project, myFixture.editor, layoutFile)).isTrue()

    WriteCommandAction.runWriteCommandAction(project) {
      myFixture.editor.document.setText(
        """
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android" />
        """
          .trimIndent()
      )
      PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    assertThat(startElement.isValid).isFalse()
    assertThat(quickFix.isAvailable(project, myFixture.editor, layoutFile)).isFalse()
    // Should safely no-op rather than throwing PsiInvalidElementAccessException or AssertionError.
    quickFix.invoke(project, myFixture.editor, layoutFile)
    quickFix.invokeIntention(project, myFixture.editor, layoutFile, "hello")
  }

  fun testInvokeNoOpWithoutAndroidFacet() {
    val (layoutFile, _, quickFix) = createLayoutQuickFix()

    val detachedFile = PsiFileFactory.getInstance(project).createFileFromText("detached.xml", layoutFile.fileType, layoutFile.text)
    // Should safely no-op rather than throwing AssertionError on null facet.
    quickFix.invoke(project, myFixture.editor, detachedFile)
    quickFix.invokeIntention(project, myFixture.editor, detachedFile, "hello")
  }

  fun testUnavailableAndNoOpWhenAndroidResourcesUnsupported() {
    val (layoutFile, _, quickFix) = createLayoutQuickFix()
    assertThat(quickFix.isAvailable(project, myFixture.editor, layoutFile)).isTrue()

    val projectSystemService = ProjectSystemService.getInstance(project)
    val previousProjectSystem = projectSystemService.projectSystem
    val previousModuleSystem = previousProjectSystem.getModuleSystem(myModule)
    val moduleSystem =
      object : AndroidModuleSystem by previousModuleSystem {
        override val supportsAndroidResources: Boolean = false
      }
    val projectSystem =
      object : AndroidProjectSystem by previousProjectSystem {
        override fun getModuleSystem(module: Module): AndroidModuleSystem =
          if (module == myModule) moduleSystem else previousProjectSystem.getModuleSystem(module)
      }
    projectSystemService.replaceProjectSystemForTests(projectSystem)
    try {
      assertThat(quickFix.isAvailable(project, myFixture.editor, layoutFile)).isFalse()
      // Should safely no-op without reaching doInvoke or logging an error.
      quickFix.invoke(project, myFixture.editor, layoutFile)
      quickFix.invokeIntention(project, myFixture.editor, layoutFile, "hello")
    } finally {
      projectSystemService.replaceProjectSystemForTests(previousProjectSystem)
    }
  }
}
