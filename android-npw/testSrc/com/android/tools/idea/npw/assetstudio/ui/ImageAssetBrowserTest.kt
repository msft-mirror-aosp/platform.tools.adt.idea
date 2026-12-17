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
package com.android.tools.idea.npw.assetstudio.ui

import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.PathChooserDialog
import com.intellij.openapi.fileChooser.impl.FileChooserUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.replaceService
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Tests for [ImageAssetBrowser]. */
@RunsInEdt
class ImageAssetBrowserTest {
  private val disposableRule = DisposableRule()
  private val tempFolder = TemporaryFolder()

  @get:Rule val ruleChain = RuleChain(ApplicationRule(), disposableRule, tempFolder, EdtRule())

  @Test
  fun testFileChooserAcceptsOnlyImageFiles() {
    val browser = ImageAssetBrowser()
    Disposer.register(disposableRule.disposable, browser)
    // Let the initial synchronization between the text field and the asset finish.
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

    val pngFile = createFile("icon.PNG")
    val svgFile = createFile("icon.svg")
    val xmlFile = createFile("drawable.xml")
    val txtFile = createFile("notes.txt")
    val extensionlessFile = createFile("png")

    // The fake file chooser offers a text file and an image file. Only the image file passes the filters of the descriptor.
    var capturedDescriptor: FileChooserDescriptor? = null
    val fileChooserFactory = mock<FileChooserFactory>()
    whenever(fileChooserFactory.createPathChooser(any(), anyOrNull(), anyOrNull())).thenAnswer { invocation ->
      val descriptor = invocation.getArgument<FileChooserDescriptor>(0)
      capturedDescriptor = descriptor
      PathChooserDialog { _, callback -> callback.consume(FileChooserUtil.getChosenFiles(descriptor, listOf(txtFile, pngFile))) }
    }
    ApplicationManager.getApplication().replaceService(FileChooserFactory::class.java, fileChooserFactory, disposableRule.disposable)

    browser.button.doClick()
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

    assertThat(browser.text).isEqualTo(pngFile.presentableUrl)
    assertThat(browser.asset.imagePath().valueOrNull?.toPath()).isEqualTo(pngFile.toNioPath())

    val descriptor = checkNotNull(capturedDescriptor)
    @Suppress("UnstableApiUsage") val extensions = checkNotNull(descriptor.extensionFilter).second
    assertThat(extensions).containsAllOf("svg", "xml", "png")
    assertThat(extensions).containsNoDuplicates()
    assertThat(extensions).doesNotContain("")

    assertThat(FileChooserUtil.getChosenFiles(descriptor, listOf(svgFile))).containsExactly(svgFile)
    assertThat(FileChooserUtil.getChosenFiles(descriptor, listOf(xmlFile))).containsExactly(xmlFile)
    assertThat(FileChooserUtil.getChosenFiles(descriptor, listOf(txtFile))).isEmpty()
    assertThat(FileChooserUtil.getChosenFiles(descriptor, listOf(extensionlessFile))).isEmpty()
  }

  private fun createFile(name: String): VirtualFile =
    checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(tempFolder.newFile(name).toPath())) {
      "Missing VirtualFile for $name"
    }
}
