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
package com.android.tools.idea.markdown

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposePanel
import com.android.flags.junit.FlagRule
import com.android.tools.idea.IdeInfo
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.markdown.extensions.StudioMarkdownFileLayoutProvider
import com.android.tools.idea.markdown.navigation.StudioMarkdownLinkNavigator
import com.android.tools.idea.markdown.navigation.ensureCaretSelectionAndScroll
import com.android.tools.idea.markdown.preview.ENHANCED_PROVIDER_SELECTED_KEY
import com.android.tools.idea.markdown.preview.JETBRAINS_COMPOSE_PROVIDER_CLASS
import com.android.tools.idea.markdown.preview.StudioMarkdownFileEditorListener
import com.android.tools.idea.markdown.preview.StudioMarkdownHtmlPanelProvider
import com.android.tools.idea.markdown.preview.syncPreferredMarkdownProviderIfNeeded
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileEditor.TextEditorWithPreviewProvider
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.UIUtil
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.settings.MarkdownSettings
import org.intellij.plugins.markdown.ui.preview.MarkdownEditorWithPreview
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanelProvider
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StudioMarkdownPreviewProviderTest {
  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()
  private val enhancedFlagRule = FlagRule(StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW)
  private val tempFolder = TemporaryFolder()

  @get:Rule val ruleChain = RuleChain(projectRule, EdtRule(), disposableRule, enhancedFlagRule, tempFolder)

  @Test
  @RunsInEdt
  fun providerAvailabilityFollowsEnhancedFlag() {
    Assume.assumeTrue(IdeInfo.getInstance().isAndroidStudio)
    val provider = StudioMarkdownHtmlPanelProvider()
    val file = LightVirtualFile("sample.md", "# Title\n\n```mermaid\ngraph TD\nA --> B\n```")

    StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW.override(true)
    assertThat(provider.isAvailable()).isEqualTo(MarkdownHtmlPanelProvider.AvailabilityInfo.AVAILABLE)
    val enhancedPanel = provider.createHtmlPanel(projectRule.project, file)
    Disposer.register(disposableRule.disposable, enhancedPanel)
    assertThat(enhancedPanel.component).isNotNull()

    StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW.override(false)
    assertThat(provider.isAvailable()).isEqualTo(MarkdownHtmlPanelProvider.AvailabilityInfo.UNAVAILABLE)
    val fallbackPanel = provider.createHtmlPanel(projectRule.project, file)
    Disposer.register(disposableRule.disposable, fallbackPanel)
    assertThat(fallbackPanel.component).isNotNull()
  }

  @Test
  @RunsInEdt
  fun syncPreferredProviderMigratesPersistedJetBrainsProviderOncePerEnable() {
    val props = PropertiesComponent.getInstance()
    val settings = MarkdownSettings.getInstance()
    val previousMarker = props.getValue(ENHANCED_PROVIDER_SELECTED_KEY)
    val previousProviderInfo = settings.previewPanelProviderInfo
    val jetBrainsComposeInfo = MarkdownHtmlPanelProvider.ProviderInfo("Compose (experimental)", JETBRAINS_COMPOSE_PROVIDER_CLASS)

    try {
      props.unsetValue(ENHANCED_PROVIDER_SELECTED_KEY)
      settings.previewPanelProviderInfo = jetBrainsComposeInfo

      // Enabling migrates persisted JetBrains Compose provider to Studio provider once.
      syncPreferredMarkdownProviderIfNeeded(isEnhancedEnabled = true, properties = props, settings = settings)
      assertThat(settings.previewPanelProviderInfo).isEqualTo(StudioMarkdownHtmlPanelProvider.PROVIDER_INFO)

      // A subsequent explicit switch back to JetBrains Compose in Settings is preserved.
      settings.previewPanelProviderInfo = jetBrainsComposeInfo
      syncPreferredMarkdownProviderIfNeeded(isEnhancedEnabled = true, properties = props, settings = settings)
      assertThat(settings.previewPanelProviderInfo).isEqualTo(jetBrainsComposeInfo)

      // Disabling clears the marker so re-enabling switches back to Studio provider.
      syncPreferredMarkdownProviderIfNeeded(isEnhancedEnabled = false, properties = props, settings = settings)
      syncPreferredMarkdownProviderIfNeeded(isEnhancedEnabled = true, properties = props, settings = settings)
      assertThat(settings.previewPanelProviderInfo).isEqualTo(StudioMarkdownHtmlPanelProvider.PROVIDER_INFO)
    } finally {
      if (previousMarker == null) {
        props.unsetValue(ENHANCED_PROVIDER_SELECTED_KEY)
      } else {
        props.setValue(ENHANCED_PROVIDER_SELECTED_KEY, previousMarker)
      }
      settings.previewPanelProviderInfo = previousProviderInfo
    }
  }

  @Test
  @RunsInEdt
  @OptIn(ExperimentalComposeUiApi::class)
  fun previewPanelDoesNotRedispatchUnconsumedMouseWheelEvents() {
    Assume.assumeTrue(IdeInfo.getInstance().isAndroidStudio)
    val provider = StudioMarkdownHtmlPanelProvider()
    val file = LightVirtualFile("scroll.md", "# Scroll\n\nContent.")

    val panel = provider.createHtmlPanel(projectRule.project, file)
    Disposer.register(disposableRule.disposable, panel)

    val composePanel = UIUtil.findComponentOfType(panel.component, ComposePanel::class.java)
    assertThat(composePanel).isNotNull()
    assertThat(composePanel!!.redispatchUnconsumedMouseWheelEvents).isFalse()
  }

  @Test
  @RunsInEdt
  fun layoutListenerSetsPreviewOnlyWithoutMutatingGlobalLayoutPreference() {
    Assume.assumeTrue(IdeInfo.getInstance().isAndroidStudio)
    val project = projectRule.project
    val file = LightVirtualFile("agent_plan.md", "# Plan\n\nSome content.")

    val provider =
      object : StudioMarkdownFileLayoutProvider {
        override fun getPreferredInitialLayout(project: Project, file: VirtualFile): TextEditorWithPreview.Layout? =
          if (file.name == "agent_plan.md") TextEditorWithPreview.Layout.SHOW_PREVIEW else null
      }

    val props = PropertiesComponent.getInstance()
    val layoutKey = "MarkdownEditorWithPreviewLayout"
    val previousGlobalLayout = props.getValue(layoutKey)

    ExtensionTestUtil.maskExtensions(
      MarkdownHtmlPanelProvider.EP_NAME,
      listOf(StudioMarkdownHtmlPanelProvider()),
      disposableRule.disposable,
    )

    val splitProvider =
      FileEditorProviderManager.getInstance().getProviderList(project, file).filterIsInstance<TextEditorWithPreviewProvider>().firstOrNull()
    assertThat(splitProvider).isNotNull()

    val createdEditor = splitProvider!!.createEditor(project, file)
    Disposer.register(disposableRule.disposable, createdEditor)
    assertThat(createdEditor).isInstanceOf(MarkdownEditorWithPreview::class.java)
    val editor = createdEditor as MarkdownEditorWithPreview

    val listener = StudioMarkdownFileEditorListener { listOf(provider) }
    listener.applyPreferredInitialLayout(project, file, arrayOf(editor))
    assertThat(editor.getLayout()).isEqualTo(TextEditorWithPreview.Layout.SHOW_PREVIEW)
    assertThat(props.getValue(layoutKey)).isEqualTo(previousGlobalLayout)

    // Switching layout manually must not be overwritten if fileOpened fires again (e.g. second split).
    editor.setState(
      TextEditorWithPreview.MyFileEditorState(
        splitLayout = TextEditorWithPreview.Layout.SHOW_EDITOR,
        firstState = null,
        secondState = null,
        isVerticalSplit = editor.isVerticalSplit(),
      )
    )
    listener.applyPreferredInitialLayout(project, file, arrayOf(editor))
    assertThat(editor.getLayout()).isEqualTo(TextEditorWithPreview.Layout.SHOW_EDITOR)
  }

  @Test
  fun navigateFileUrlWithLineRangeMovesCaretAndSelectsLines() = runTest {
    val project = projectRule.project
    val filePath = tempFolder.root.toPath().resolve("CrossChangeLinker.kt")
    val content = (1..250).joinToString("\n") { "val line$it = $it // sample kotlin code" }
    Files.writeString(filePath, content)
    val virtualFile = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(filePath))

    try {
      val handled = StudioMarkdownLinkNavigator.navigate(project = project, url = "${filePath.toUri()}#L182-L232")
      assertThat(handled).isTrue()

      withContext(Dispatchers.EDT) {
        val textEditor = FileEditorManager.getInstance(project).getAllEditors(virtualFile).filterIsInstance<TextEditor>().first()
        val editor = textEditor.editor
        assertThat(editor.caretModel.logicalPosition.line).isEqualTo(181)
        assertThat(editor.selectionModel.hasSelection()).isTrue()
        assertThat(editor.selectionModel.selectionStart).isEqualTo(editor.document.getLineStartOffset(181))
        assertThat(editor.selectionModel.selectionEnd).isEqualTo(editor.document.getLineEndOffset(231))
      }

      // Navigating to a single line with column clears the prior selection and moves the caret.
      val singleHandled = StudioMarkdownLinkNavigator.navigate(project = project, url = "${filePath.toUri()}#L50,5")
      assertThat(singleHandled).isTrue()

      withContext(Dispatchers.EDT) {
        val textEditor = FileEditorManager.getInstance(project).getAllEditors(virtualFile).filterIsInstance<TextEditor>().first()
        val editor = textEditor.editor
        assertThat(editor.caretModel.logicalPosition.line).isEqualTo(49)
        assertThat(editor.caretModel.logicalPosition.column).isEqualTo(4)
        assertThat(editor.selectionModel.hasSelection()).isFalse()
      }
    } finally {
      withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).closeFile(virtualFile) }
    }
  }

  @Test
  fun navigateCompletesCaretAndSelectionWhenCallerScopeCancelsDuringTabSwitch() = runTest {
    val project = projectRule.project
    val filePath = tempFolder.root.toPath().resolve("DiffNarrator.kt")
    val content = (1..250).joinToString("\n") { "fun step$it() = $it" }
    Files.writeString(filePath, content)
    val virtualFile = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(filePath))

    val listenerDisposable = Disposer.newDisposable("cancelOnOpen")
    Disposer.register(disposableRule.disposable, listenerDisposable)

    try {
      var navigationJob: Job? = null
      project.messageBus
        .connect(listenerDisposable)
        .subscribe(
          FileEditorManagerListener.FILE_EDITOR_MANAGER,
          object : FileEditorManagerListener {
            override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
              if (file == virtualFile) {
                // Simulate ComposePanel.removeNotify() cancelling rememberCoroutineScope() as the new tab opens.
                navigationJob?.cancel()
              }
            }
          },
        )

      navigationJob = launch {
        StudioMarkdownLinkNavigator.navigate(project = project, url = "${filePath.toUri()}#L182-L232")
      }
      navigationJob.join()

      withContext(Dispatchers.EDT) {
        val textEditor = FileEditorManager.getInstance(project).getAllEditors(virtualFile).filterIsInstance<TextEditor>().first()
        val editor = textEditor.editor
        assertThat(editor.caretModel.logicalPosition.line).isEqualTo(181)
        assertThat(editor.selectionModel.hasSelection()).isTrue()
        assertThat(editor.selectionModel.selectionStart).isEqualTo(editor.document.getLineStartOffset(181))
        assertThat(editor.selectionModel.selectionEnd).isEqualTo(editor.document.getLineEndOffset(231))
      }
    } finally {
      Disposer.dispose(listenerDisposable)
      withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).closeFile(virtualFile) }
    }
  }

  @Test
  @RunsInEdt
  fun ensureCaretSelectionAndScrollUnfoldsCollapsedTargetRange() {
    val project = projectRule.project
    val content = (1..250).joinToString("\n") { "fun line$it() = $it" }
    val file = LightVirtualFile("FoldedTarget.kt", content)
    val manager = FileEditorManager.getInstance(project)
    val editors = manager.openFile(file, true)
    try {
      val editor = editors.filterIsInstance<TextEditor>().first().editor
      val foldStart = editor.document.getLineStartOffset(179)
      val foldEnd = editor.document.getLineEndOffset(239)
      var foldRegion: FoldRegion? = null
      editor.foldingModel.runBatchFoldingOperation {
        foldRegion = editor.foldingModel.addFoldRegion(foldStart, foldEnd, "...")
        foldRegion?.isExpanded = false
      }
      assertThat(foldRegion?.isExpanded).isFalse()

      ensureCaretSelectionAndScroll(project, editor, startLineOneBased = 182, endLineOneBased = 232, columnZeroBased = 0)

      assertThat(foldRegion?.isExpanded).isTrue()
      assertThat(editor.caretModel.logicalPosition.line).isEqualTo(181)
      assertThat(editor.selectionModel.hasSelection()).isTrue()
      assertThat(editor.selectionModel.selectionStart).isEqualTo(editor.document.getLineStartOffset(181))
      assertThat(editor.selectionModel.selectionEnd).isEqualTo(editor.document.getLineEndOffset(231))
    } finally {
      manager.closeFile(file)
    }
  }
}
