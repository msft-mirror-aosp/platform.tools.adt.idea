/*
 * Copyright (C) 2018 The Android Open Source Project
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
package com.android.tools.idea.uibuilder.editor

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.BUTTON
import com.android.SdkConstants.LINEAR_LAYOUT
import com.android.SdkConstants.TAG_NAVIGATION
import com.android.testutils.delayUntilCondition
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.common.SyncNlModel
import com.android.tools.idea.common.api.InsertType
import com.android.tools.idea.common.command.NlWriteCommandActionUtil
import com.android.tools.idea.common.editor.DesignToolsSplitEditor
import com.android.tools.idea.common.fixtures.ComponentDescriptor
import com.android.tools.idea.common.type.DesignerTypeRegistrar
import com.android.tools.idea.rendering.AndroidBuildTargetReference
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.waitForResourceRepositoryUpdates
import com.android.tools.idea.uibuilder.model.NlComponentRegistrar
import com.android.tools.idea.uibuilder.model.createChild
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.util.PsiNavigationSupport
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.PlatformTestUtil
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.swing.JViewport
import javax.swing.SwingUtilities
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language
import org.jetbrains.android.facet.AndroidFacet
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NlEditorProviderTest {

  @get:Rule val projectRule = AndroidProjectRule.withSdk()

  private val provider = NlEditorProvider()
  private val createdEditors = CopyOnWriteArrayList<DesignToolsSplitEditor>()

  @After
  fun tearDown(): Unit = runBlocking {
    val remaining = createdEditors.toList()
    createdEditors.clear()
    try {
      closeProjectEditorsAndWaitForTrafficLight(
        projectRule.project,
        remaining.map { editor -> { provider.disposeEditor(editor) } },
      )
    } finally {
      DesignerTypeRegistrar.clearRegisteredTypes()
    }
  }

  @Test
  fun testAcceptLayoutFile() {
    val file = projectRule.fixture.addFileToProject("res/layout/my_layout.xml", layoutContent())
    assertTrue(provider.accept(projectRule.project, file.virtualFile))
  }

  @Test
  fun testDoNotAcceptNonLayoutFile() {
    val file = projectRule.fixture.addFileToProject("src/SomeFile.kt", "")
    assertFalse(provider.accept(projectRule.project, file.virtualFile))
  }

  @Test
  fun testDoNotAcceptNavigationFile() {
    val file = projectRule.fixture.addFileToProject("res/navigation/my_nav.xml", navigationContent())
    assertFalse(provider.accept(projectRule.project, file.virtualFile))
  }

  @Test
  fun testSplitViewComponentSelectionAndNavigation() = runBlocking {
    val file = projectRule.fixture.addFileToProject("res/layout/my_layout.xml", splitViewLayoutContent()) as XmlFile

    projectRule.fixture.configureFromExistingVirtualFile(file.virtualFile)
    waitForResourceRepositoryUpdates(projectRule.module)

    val editor = provider.createFileEditor(projectRule.project, file.virtualFile, null, this) as DesignToolsSplitEditor
    Disposer.register(projectRule.testRootDisposable, editor)
    createdEditors.add(editor)

    val surface =
      withContext(Dispatchers.EDT) {
        editor.selectSplitMode(userExplicitlyTriggered = false)
        assertTrue(editor.isSplitMode())
        editor.designerEditor.component.surface
      }
    val model = waitForAndReplaceWithSyncedModel(editor, file)

    withContext(Dispatchers.EDT) {
      val textViewComponent = model.treeReader.find("textView")!!
      val buttonComponent = model.treeReader.find("button")!!

      val text = editor.textEditor.editor.document.text
      val textViewOffset = text.indexOf("<TextView") + 1
      val buttonOffset = text.indexOf("<Button") + 1

      // XML -> Design Surface
      editor.textEditor.editor.caretModel.moveToOffset(textViewOffset)
      assertThat(surface.selectionModel.selection).containsExactly(textViewComponent)

      editor.textEditor.editor.caretModel.moveToOffset(buttonOffset)
      assertThat(surface.selectionModel.selection).containsExactly(buttonComponent)

      // Design Surface -> XML (also switches from Design mode to Split mode so XML is visible)
      editor.selectDesignMode(userExplicitlyTriggered = false)
      assertThat(editor.isDesignMode()).isTrue()
      val descriptor = PsiNavigationSupport.getInstance().getDescriptor(textViewComponent.tagDeprecated)!!
      editor.navigateTo(descriptor)
      assertThat(editor.isSplitMode()).isTrue()
      assertThat(editor.textEditor.editor.caretModel.offset).isEqualTo(textViewComponent.tagDeprecated.textOffset)
    }
  }

  @Test
  fun testSplitViewCaretMoveWithoutReadLock(): Unit = runBlocking {
    val file = projectRule.fixture.addFileToProject("res/layout/my_layout_ui.xml", splitViewLayoutContent()) as XmlFile

    projectRule.fixture.configureFromExistingVirtualFile(file.virtualFile)
    waitForResourceRepositoryUpdates(projectRule.module)

    val editor = provider.createFileEditor(projectRule.project, file.virtualFile, null, this) as DesignToolsSplitEditor
    Disposer.register(projectRule.testRootDisposable, editor)
    createdEditors.add(editor)

    val surface =
      withContext(Dispatchers.EDT) {
        editor.selectSplitMode(userExplicitlyTriggered = false)
        editor.designerEditor.component.surface
      }
    val model = waitForAndReplaceWithSyncedModel(editor, file)
    val (buttonComponent, buttonOffset) =
      withContext(Dispatchers.EDT) {
        model.treeReader.find("button")!! to editor.textEditor.editor.document.text.indexOf("<Button") + 1
      }

    // Use raw SwingUtilities.invokeLater instead of withContext(Dispatchers.EDT) (which grants
    // read access via WriteIntentReadAction) or Dispatchers.UI (which forbids runReadAction).
    // This matches production AWT/key-event EDT dispatch and guards the no-read-lock precondition.
    val done = CompletableFuture<Unit>()
    SwingUtilities.invokeLater {
      try {
        assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
        editor.textEditor.editor.caretModel.moveToOffset(buttonOffset)
        assertThat(surface.selectionModel.selection).containsExactly(buttonComponent)
        done.complete(Unit)
      } catch (t: Throwable) {
        done.completeExceptionally(t)
      }
    }
    done.get(10, TimeUnit.SECONDS)
  }

  @Test
  fun testNavigateFromDesignModeValidatesLayoutAndScrollsToTargetView() = runBlocking {
    val repeatedViews =
      (1..40).joinToString("\n") {
        """
        <TextView
            android:id="@+id/spacer_$it"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content" />
        """
          .trimIndent()
      }
    @Language("XML")
    val fileContents =
      """
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="match_parent"
          android:orientation="vertical">
          <androidx.appcompat.widget.Toolbar
              android:id="@+id/toolbar"
              android:layout_width="match_parent"
              android:layout_height="wrap_content" />
      $repeatedViews
          <Button
              android:id="@+id/bottomButton"
              android:layout_width="wrap_content"
              android:layout_height="wrap_content" />
      </LinearLayout>
      """
        .trimIndent()
    val file = projectRule.fixture.addFileToProject("res/layout/scroll_layout.xml", fileContents) as XmlFile

    projectRule.fixture.configureFromExistingVirtualFile(file.virtualFile)
    waitForResourceRepositoryUpdates(projectRule.module)

    val editor = provider.createFileEditor(projectRule.project, file.virtualFile, null, this) as DesignToolsSplitEditor
    Disposer.register(projectRule.testRootDisposable, editor)
    createdEditors.add(editor)

    withContext(Dispatchers.EDT) {
      // Simulate EditorComposite laying out the split editor while it starts in Design mode.
      assertThat(editor.isDesignMode()).isTrue()
      val scrollPane = (editor.textEditor.editor as EditorEx).scrollPane
      scrollPane.viewport.scrollMode = JViewport.SIMPLE_SCROLL_MODE
      scrollPane.rowHeader?.scrollMode = JViewport.SIMPLE_SCROLL_MODE
      scrollPane.columnHeader?.scrollMode = JViewport.SIMPLE_SCROLL_MODE
      editor.component.setBounds(0, 0, 800, 600)
      FakeUi(editor.component, projectRule.testRootDisposable)
      assertThat(editor.textEditor.editor.scrollingModel.visibleArea.height).isAtMost(0)

      // Restore state while in Design mode (which registers deferred scroll restoration listeners).
      editor.setState(editor.getState(FileEditorStateLevel.FULL))

      val text = editor.textEditor.editor.document.text
      val toolbarOffset = text.indexOf("<androidx.appcompat.widget.Toolbar")
      val bottomButtonOffset = text.indexOf("<Button")

      // Navigating to a view near the top (e.g. Toolbar) from Design mode should validate the
      // split layout first and keep verticalScrollOffset at 0 so the top of the view is not hidden.
      editor.navigateTo(OpenFileDescriptor(projectRule.project, file.virtualFile, toolbarOffset))
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(editor.isSplitMode()).isTrue()
      val scrollingModel = editor.textEditor.editor.scrollingModel
      assertThat(scrollingModel.visibleArea.height).isGreaterThan(0)
      assertThat(scrollingModel.verticalScrollOffset).isEqualTo(0)

      // Navigating from Design mode to a view far down in the XML should scroll the viewport so
      // the target view is visible.
      editor.selectDesignMode(userExplicitlyTriggered = false)
      assertThat(editor.isDesignMode()).isTrue()
      editor.setState(editor.getState(FileEditorStateLevel.FULL))
      editor.navigateTo(OpenFileDescriptor(projectRule.project, file.virtualFile, bottomButtonOffset))
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(editor.isSplitMode()).isTrue()
      val caretY = editor.textEditor.editor.visualLineToY(editor.textEditor.editor.caretModel.visualPosition.line)
      val visibleArea = scrollingModel.visibleArea
      assertThat(scrollingModel.verticalScrollOffset).isGreaterThan(0)
      assertThat(caretY).isAtLeast(visibleArea.y)
      assertThat(caretY).isLessThan(visibleArea.y + visibleArea.height)
    }
  }

  @Test
  fun testBasicLayoutEditingAndModeSwitching() = runBlocking {
    projectRule.fixture.addFileToProject(
      "res/values/strings.xml",
      """
      <resources>
          <string name="app_name">MyTestApp</string>
      </resources>
      """
        .trimIndent(),
    )

    @Language("XML")
    val fileContents =
      """
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="match_parent"
          android:orientation="vertical">
      </LinearLayout>
      """
        .trimIndent()
    val file = projectRule.fixture.addFileToProject("res/layout/basic_layout.xml", fileContents) as XmlFile

    projectRule.fixture.configureFromExistingVirtualFile(file.virtualFile)
    waitForResourceRepositoryUpdates(projectRule.module)

    val editor = provider.createFileEditor(projectRule.project, file.virtualFile, null, this) as DesignToolsSplitEditor
    Disposer.register(projectRule.testRootDisposable, editor)
    createdEditors.add(editor)

    withContext(Dispatchers.EDT) {
      // Verify mode switching
      editor.selectDesignMode(userExplicitlyTriggered = false)
      assertTrue(editor.isDesignMode())
      assertFalse(editor.isSplitMode())
      assertFalse(editor.isTextMode())

      editor.selectSplitMode(userExplicitlyTriggered = false)
      assertTrue(editor.isSplitMode())
      assertFalse(editor.isDesignMode())
      assertFalse(editor.isTextMode())

      editor.selectTextMode(userExplicitlyTriggered = false)
      assertTrue(editor.isTextMode())
      assertFalse(editor.isDesignMode())
      assertFalse(editor.isSplitMode())
    }
    val model = waitForAndReplaceWithSyncedModel(editor, file)

    withContext(Dispatchers.EDT) {
      val rootComponent = model.treeReader.components.first()
      NlWriteCommandActionUtil.run(rootComponent, "Add Button") {
        val button = rootComponent.createChild(BUTTON, null, InsertType.CREATE)
        button?.setAttribute(ANDROID_URI, ATTR_TEXT, "@string/app_name")
      }
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()

      val documentText = editor.textEditor.editor.document.text
      assertThat(documentText).contains("<Button")
      assertThat(documentText).contains("android:text=\"@string/app_name\"")
    }
  }

  /**
   * Waits for [DesignToolsSplitEditor]'s async model initialization before replacing it with a [SyncNlModel] that does not depend on
   * RenderExecutor, so the surface has a single synced model.
   */
  private suspend fun waitForAndReplaceWithSyncedModel(editor: DesignToolsSplitEditor, file: XmlFile): SyncNlModel {
    val surface = editor.designerEditor.component.surface
    delayUntilCondition(delayPerIterationMs = 50, timeout = 30.seconds) {
      withContext(Dispatchers.EDT) { surface.models.isNotEmpty() }
    }
    return withContext(Dispatchers.EDT) {
      surface.removeModels(surface.models)
      attachSyncedModelToSurface(editor, file)
    }
  }

  private suspend fun attachSyncedModelToSurface(editor: DesignToolsSplitEditor, file: XmlFile): SyncNlModel {
    val model =
      SyncNlModel.create(
        projectRule.testRootDisposable,
        NlComponentRegistrar,
        AndroidBuildTargetReference.gradleOnly(AndroidFacet.getInstance(projectRule.module)!!),
        file.virtualFile,
      )
    model.syncWithPsi(file.rootTag!!, emptyList())
    editor.designerEditor.component.surface.addModelsWithoutRender(listOf(model))
    return model
  }

  @Language("XML")
  private fun splitViewLayoutContent(): String =
    """
    <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:orientation="vertical">
        <TextView
            android:id="@+id/textView"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:text="Hello World" />
        <Button
            android:id="@+id/button"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:text="Click Me" />
    </LinearLayout>
    """
      .trimIndent()

  @Language("XML")
  private fun layoutContent(): String {
    val layout = ComponentDescriptor(LINEAR_LAYOUT).withBounds(0, 0, 1000, 1000).matchParentWidth().matchParentHeight()
    val sb = StringBuilder(1000)
    layout.appendXml(sb, 0)
    return sb.toString()
  }

  @Language("XML")
  private fun navigationContent(): String {
    val nav = ComponentDescriptor(TAG_NAVIGATION).id("mynav")
    val sb = StringBuilder()
    nav.appendXml(sb, 0)
    return sb.toString()
  }
}
