/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.idea.logcat.hyperlinks

import com.android.sdklib.AndroidApiLevel
import com.android.tools.adtui.swing.popup.JBPopupRule
import com.android.tools.idea.sdk.sources.SdkSourcePositionFinder
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.ApplicationServiceRule
import com.google.common.truth.Truth.assertThat
import com.intellij.debugger.SourcePosition
import com.intellij.debugger.engine.PositionManagerImpl
import com.intellij.execution.filters.FileHyperlinkInfo
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.LazyRangeMarkerFactory
import com.intellij.openapi.fileEditor.FileNavigator
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.registerOrReplaceServiceInstance
import kotlin.test.fail
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.reset
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Tests for [SdkSourceRedirectLinkInfo] */
@RunsInEdt
class SdkSourceRedirectLinkInfoTest {
  private val androidProjectRule = AndroidProjectRule.withSdk()
  private val popupRule = JBPopupRule()

  private val fakeFileNavigator = FakeFileNavigator()

  @get:Rule
  val rule = RuleChain(androidProjectRule, popupRule, ApplicationServiceRule(FileNavigator::class.java, fakeFileNavigator), EdtRule())

  private val project
    get() = androidProjectRule.project

  @Test
  fun navigate_opensSdkFile() {
    val file = getSdkFile("android.view.View")
    val info =
      SdkSourceRedirectLinkInfo(
        project,
        listOf(file.virtualFile),
        OpenFileDescriptor(project, file.virtualFile, 10, 0),
        AndroidApiLevel(27),
      )

    info.navigate(project)

    assertThat(fakeFileNavigator.navigationRequests)
      .containsExactly(NavigationRequest("sources/android-27/android/view/View.java", line = 10, offset = 366, requestFocus = true))
  }

  @Test
  fun navigate_opensNonSdkFile() {
    val file = getNonSdkFile("Foo.java")
    val info =
      SdkSourceRedirectLinkInfo(
        project,
        listOf(file.virtualFile),
        OpenFileDescriptor(project, file.virtualFile, 1, 0),
        apiLevel = AndroidApiLevel(27),
      )

    info.navigate(project)

    assertThat(fakeFileNavigator.navigationRequests)
      .containsExactly(NavigationRequest("/Foo.java", line = 1, offset = 7, requestFocus = true))
  }

  @Test
  fun navigate_multipleFiles_selectFile1() {
    val file1 = getNonSdkFile("Foo.java").virtualFile
    val file2 = getNonSdkFile("Bar.java").virtualFile
    val info = SdkSourceRedirectLinkInfo(project, listOf(file1, file2), OpenFileDescriptor(project, file1, 1, 0), AndroidApiLevel(27))

    info.navigate(project)

    val popup = popupRule.fakePopupFactory.getPopup<VirtualFile>(0)
    assertThat(popup.items).containsExactly(file1, file2).inOrder()
    popup.selectItem(file1)
    assertThat(fakeFileNavigator.navigationRequests)
      .containsExactly(NavigationRequest("/Foo.java", line = 1, offset = 7, requestFocus = true))
  }

  @Test
  fun navigate_multipleFiles_selectFile2() {
    val file1 = getNonSdkFile("Foo.java").virtualFile
    val file2 = getNonSdkFile("Bar.java").virtualFile
    val info = SdkSourceRedirectLinkInfo(project, listOf(file1, file2), OpenFileDescriptor(project, file1, 1, 0), AndroidApiLevel(27))

    info.navigate(project)

    val popup = popupRule.fakePopupFactory.getPopup<VirtualFile>(0)
    assertThat(popup.items).containsExactly(file1, file2).inOrder()
    popup.selectItem(file2)
    assertThat(fakeFileNavigator.navigationRequests)
      .containsExactly(NavigationRequest("/Bar.java", line = 1, offset = 7, requestFocus = true))
  }

  @Test
  fun navigate_descriptorWithOffset() {
    val file = getNonSdkFile("Foo.java")
    val info =
      SdkSourceRedirectLinkInfo(project, listOf(file.virtualFile), OpenFileDescriptor(project, file.virtualFile, 7), AndroidApiLevel(27))

    info.navigate(project)

    assertThat(fakeFileNavigator.navigationRequests)
      .containsExactly(NavigationRequest("/Foo.java", line = -1, offset = 7, requestFocus = true))
  }

  @Test
  fun navigate_preservesDescriptorFlags_sdkRedirect() {
    val file = getSdkFile("android.view.View")
    val descriptor = OpenFileDescriptor(project, file.virtualFile, 10, 0).setUseCurrentWindow(true).setUsePreviewTab(true)
    val info = SdkSourceRedirectLinkInfo(project, listOf(file.virtualFile), descriptor, AndroidApiLevel(27))

    info.navigate(project)

    assertThat(fakeFileNavigator.navigationRequests)
      .containsExactly(NavigationRequest("sources/android-27/android/view/View.java", line = 10, offset = 366, requestFocus = true))
    val navigatedDescriptor = fakeFileNavigator.descriptors.single()
    assertThat(navigatedDescriptor.isUseCurrentWindow).isTrue()
    assertThat(navigatedDescriptor.isUsePreviewTab).isTrue()
  }

  @Test
  fun navigate_disposedProject_doesNothing() {
    val file = getNonSdkFile("Foo.java")
    val disposedProject: Project = mock()
    whenever(disposedProject.isDisposed).thenReturn(true)
    whenever(disposedProject.getService(any<Class<*>>())).thenThrow(AssertionError("Must not access services on disposed project"))
    val descriptor = OpenFileDescriptor(project, file.virtualFile, 1, 0)
    val info = SdkSourceRedirectLinkInfo(project, listOf(file.virtualFile), descriptor, AndroidApiLevel(27))

    val disposedDescriptorProject: Project = mock()
    whenever(disposedDescriptorProject.isDisposed).thenReturn(false)
    whenever(disposedDescriptorProject.getService(LazyRangeMarkerFactory::class.java))
      .thenReturn(LazyRangeMarkerFactory.getInstance(project))
    val disposedDescriptor = OpenFileDescriptor(disposedDescriptorProject, file.virtualFile, 1, 0)
    reset(disposedDescriptorProject)
    whenever(disposedDescriptorProject.isDisposed).thenReturn(true)
    whenever(disposedDescriptorProject.getService(any<Class<*>>()))
      .thenThrow(AssertionError("Must not access services on disposed project"))

    info.navigate(disposedProject)
    SdkSourceRedirectLinkInfo(disposedProject, listOf(file.virtualFile), descriptor, AndroidApiLevel(27)).navigate(project)
    SdkSourceRedirectLinkInfo(project, listOf(file.virtualFile), disposedDescriptor, AndroidApiLevel(27)).navigate(project)

    assertThat(fakeFileNavigator.navigationRequests).isEmpty()
  }

  @Test
  fun navigate_deletedFile_doesNothing() {
    val psiFile = androidProjectRule.fixture.addFileToProject("Deleted.java", "class Deleted {}")
    val virtualFile = psiFile.virtualFile
    val info = SdkSourceRedirectLinkInfo(project, listOf(virtualFile), OpenFileDescriptor(project, virtualFile, 0, 0), AndroidApiLevel(27))
    runWriteAction { virtualFile.delete(this) }
    assertThat(virtualFile.isValid).isFalse()

    info.navigate(project)

    assertThat(fakeFileNavigator.navigationRequests).isEmpty()
  }

  @Test
  fun navigate_multipleFiles_firstFileDeleted_opensRemainingFileWithUpdatedDescriptor() {
    val file1 = androidProjectRule.fixture.addFileToProject("DeletedFirst.java", "Line 1\nLine 2").virtualFile
    val file2 = androidProjectRule.fixture.addFileToProject("RemainingSecond.java", "Line 1\nLine 2").virtualFile
    val descriptor = OpenFileDescriptor(project, file1, 1, 2).setUseCurrentWindow(true).setUsePreviewTab(true)
    val info = SdkSourceRedirectLinkInfo(project, listOf(file1, file2), descriptor, AndroidApiLevel(27))
    runWriteAction { file1.delete(this) }
    assertThat(file1.isValid).isFalse()

    info.navigate(project)

    assertThat(fakeFileNavigator.navigationRequests).hasSize(1)
    val navigatedDescriptor = fakeFileNavigator.descriptors.single()
    assertThat(navigatedDescriptor.file).isEqualTo(file2)
    assertThat(navigatedDescriptor.line).isEqualTo(1)
    assertThat(navigatedDescriptor.column).isEqualTo(2)
    assertThat(navigatedDescriptor.isUseCurrentWindow).isTrue()
    assertThat(navigatedDescriptor.isUsePreviewTab).isTrue()
  }

  @Test
  fun navigate_multipleFiles_fileDeletedBeforePopupSelection_doesNothing() {
    val file1 = androidProjectRule.fixture.addFileToProject("MultiFile1.java", "class MultiFile1 {}").virtualFile
    val file2 = androidProjectRule.fixture.addFileToProject("MultiFile2.java", "class MultiFile2 {}").virtualFile
    val info = SdkSourceRedirectLinkInfo(project, listOf(file1, file2), OpenFileDescriptor(project, file1, 0, 0), AndroidApiLevel(27))

    info.navigate(project)
    val popup = popupRule.fakePopupFactory.getPopup<VirtualFile>(0)
    runWriteAction { file2.delete(this) }
    assertThat(file2.isValid).isFalse()

    popup.selectItem(file2)

    assertThat(fakeFileNavigator.navigationRequests).isEmpty()
  }

  @Test
  fun navigate_multipleFiles_descriptorProjectDisposedBeforePopupSelection_doesNothing() {
    val file1 = getNonSdkFile("Foo.java").virtualFile
    val file2 = getNonSdkFile("Bar.java").virtualFile
    val descriptorProject: Project = mock()
    whenever(descriptorProject.isDisposed).thenReturn(false)
    whenever(descriptorProject.getService(LazyRangeMarkerFactory::class.java)).thenReturn(LazyRangeMarkerFactory.getInstance(project))
    val descriptor = OpenFileDescriptor(descriptorProject, file1, 1, 0)
    val info = SdkSourceRedirectLinkInfo(project, listOf(file1, file2), descriptor, AndroidApiLevel(27))

    info.navigate(project)
    val popup = popupRule.fakePopupFactory.getPopup<VirtualFile>(0)
    reset(descriptorProject)
    whenever(descriptorProject.isDisposed).thenReturn(true)
    whenever(descriptorProject.getService(any<Class<*>>())).thenThrow(AssertionError("Must not access services on disposed project"))

    popup.selectItem(file2)

    assertThat(fakeFileNavigator.navigationRequests).isEmpty()
  }

  @Test
  fun navigate_sdkRedirectReturnsInvalidFile_doesNothing() {
    val sdkFile = getSdkFile("android.view.View")
    val deletedRedirect = androidProjectRule.fixture.addFileToProject("DeletedSdkRedirect.java", "class DeletedSdkRedirect {}")
    val deletedVirtualFile = deletedRedirect.virtualFile
    val invalidPosition = SourcePosition.createFromLine(deletedRedirect, -1)
    runWriteAction { deletedVirtualFile.delete(this) }
    assertThat(deletedVirtualFile.isValid).isFalse()

    val mockFinder: SdkSourcePositionFinder = mock()
    whenever(mockFinder.getSourcePosition(eq(AndroidApiLevel(27)), any(), eq(-1))).thenReturn(invalidPosition)
    val testDisposable = Disposer.newDisposable("invalidSdkRedirectTest")
    try {
      project.registerOrReplaceServiceInstance(SdkSourcePositionFinder::class.java, mockFinder, testDisposable)
      val info =
        SdkSourceRedirectLinkInfo(
          project,
          listOf(sdkFile.virtualFile),
          OpenFileDescriptor(project, sdkFile.virtualFile, 10, 0),
          AndroidApiLevel(27),
        )

      info.navigate(project)

      verify(mockFinder).getSourcePosition(eq(AndroidApiLevel(27)), any(), eq(-1))
      assertThat(fakeFileNavigator.navigationRequests).isEmpty()
    } finally {
      Disposer.dispose(testDisposable)
    }
  }

  /** [SdkSourceRedirectLinkInfo] must be a [FileHyperlinkInfo] in order for `LogcatOccurrenceNavigator` to work. */
  @Test
  fun isFileHyperlinkInfo() {
    assertThat(FileHyperlinkInfo::class.java.isAssignableFrom(SdkSourceRedirectLinkInfo::class.java)).isTrue()
  }

  @Suppress("SameParameterValue")
  private fun getSdkFile(name: String): PsiFile {
    val psiClass = PositionManagerImpl.findClass(project, name, GlobalSearchScope.allScope(project), true)
    return psiClass?.containingFile ?: fail("Failed to get file for $name")
  }

  @Suppress("SameParameterValue")
  private fun getNonSdkFile(name: String): PsiFile =
    PsiFileFactory.getInstance(project)
      .createFileFromText(
        name,
        JavaLanguage.INSTANCE,
        """
        Line 1
        Line 2
        """
          .trimIndent(),
      )

  private data class NavigationRequest(val file: String, val line: Int, val offset: Int, val requestFocus: Boolean)

  private class FakeFileNavigator : FileNavigator {
    val navigationRequests = mutableListOf<NavigationRequest>()
    val descriptors = mutableListOf<OpenFileDescriptor>()

    override fun navigate(descriptor: OpenFileDescriptor, requestFocus: Boolean) {
      descriptors.add(descriptor)
      val path = descriptor.file.path
      val trim = path.lastIndexOf("sources/")
      navigationRequests.add(
        NavigationRequest(if (trim < 0) path else path.substring(trim), descriptor.line, descriptor.offset, requestFocus)
      )
    }

    override fun navigateInEditor(descriptor: OpenFileDescriptor, requestFocus: Boolean): Boolean {
      navigate(descriptor, requestFocus)
      return true
    }
  }
}
