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
package com.android.tools.idea.markdown.preview

import com.android.tools.idea.IdeInfo
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.markdown.extensions.StudioMarkdownFileLayoutProvider
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileEditor.impl.EditorHistoryManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.CancellationException
import org.intellij.plugins.markdown.lang.MarkdownFileType
import org.intellij.plugins.markdown.settings.MarkdownSettings
import org.intellij.plugins.markdown.ui.preview.MarkdownEditorWithPreview

private val INITIAL_LAYOUT_APPLIED_KEY = Key.create<Boolean>("StudioMarkdownFileEditorListener.initialLayoutApplied")
private val FILES_WITH_SAVED_HISTORY_KEY = Key.create<MutableSet<VirtualFile>>("StudioMarkdownFileEditorListener.filesWithSavedHistory")
internal const val ENHANCED_PROVIDER_SELECTED_KEY = "studio.markdown.enhanced.provider.selected"
internal const val JETBRAINS_COMPOSE_PROVIDER_CLASS = "com.intellij.markdown.compose.preview.ComposePanelProvider"

private fun Project.filesWithSavedHistory(): MutableSet<VirtualFile> =
  getUserData(FILES_WITH_SAVED_HISTORY_KEY)
    ?: Collections.newSetFromMap(WeakHashMap<VirtualFile, Boolean>()).also { putUserData(FILES_WITH_SAVED_HISTORY_KEY, it) }

/**
 * Ensures users upgrading from builds that persisted JetBrains' `ComposePanelProvider` in [MarkdownSettings] are switched to
 * [StudioMarkdownHtmlPanelProvider] once when [StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW] is enabled, while still honoring any later
 * explicit selection in Markdown settings. When the flag is disabled, clears the marker so re-enabling the flag switches back.
 */
internal fun syncPreferredMarkdownProviderIfNeeded(
  isEnhancedEnabled: Boolean = StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW.get(),
  properties: PropertiesComponent = PropertiesComponent.getInstance(),
  settings: MarkdownSettings = MarkdownSettings.getInstance(),
) {
  if (!isEnhancedEnabled) {
    if (properties.getBoolean(ENHANCED_PROVIDER_SELECTED_KEY, false)) {
      properties.setValue(ENHANCED_PROVIDER_SELECTED_KEY, false)
    }
    return
  }
  if (!properties.getBoolean(ENHANCED_PROVIDER_SELECTED_KEY, false)) {
    properties.setValue(ENHANCED_PROVIDER_SELECTED_KEY, true)
    if (settings.previewPanelProviderInfo.className == JETBRAINS_COMPOSE_PROVIDER_CLASS) {
      settings.previewPanelProviderInfo = StudioMarkdownHtmlPanelProvider.PROVIDER_INFO
    }
  }
}

/**
 * Records files that already have saved per-file editor history before [EditorHistoryManager] adds newly opened files on `fileOpened`, so
 * [StudioMarkdownFileEditorListener] only applies preferred initial layouts to first-time opens and preserves the user's chosen layout on
 * reopen.
 */
internal class StudioMarkdownBeforeFileOpenedListener : FileEditorManagerListener.Before {
  override fun beforeFileOpened(source: FileEditorManager, file: VirtualFile) {
    if (!IdeInfo.getInstance().isAndroidStudio) return
    val isEnhancedEnabled = StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW.get()
    if (file.fileType == MarkdownFileType.INSTANCE) {
      syncPreferredMarkdownProviderIfNeeded(isEnhancedEnabled = isEnhancedEnabled)
    }
    if (!isEnhancedEnabled) return
    val project = source.project
    if (project.isDisposed) return
    if (EditorHistoryManager.getInstance(project).hasBeenOpen(file)) {
      project.filesWithSavedHistory().add(file)
    } else {
      project.getUserData(FILES_WITH_SAVED_HISTORY_KEY)?.remove(file)
    }
  }
}

/**
 * Applies preferred initial [TextEditorWithPreview.Layout] hints contributed by [StudioMarkdownFileLayoutProvider] extensions (for example,
 * opening agent-written `.md` files in [TextEditorWithPreview.Layout.SHOW_PREVIEW]).
 *
 * Uses [TextEditorWithPreview.setState] rather than [TextEditorWithPreview.setLayout] so the preferred layout applies only to the opened
 * editor without overwriting the user's global Markdown split-layout preference in `PropertiesComponent`.
 */
internal class StudioMarkdownFileEditorListener(private val layoutProviders: () -> List<StudioMarkdownFileLayoutProvider>) :
  FileEditorManagerListener {
  constructor() : this({ StudioMarkdownFileLayoutProvider.EP_NAME.extensionList })

  private val logger = thisLogger()

  override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
    if (!IdeInfo.getInstance().isAndroidStudio || !StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW.get()) return
    val project = source.project
    if (project.getUserData(FILES_WITH_SAVED_HISTORY_KEY)?.remove(file) == true) return
    applyPreferredInitialLayout(project, file, source.getAllEditors(file))
  }

  internal fun applyPreferredInitialLayout(project: Project, file: VirtualFile, editors: Array<FileEditor>) {
    val markdownEditors =
      editors.filterIsInstance<MarkdownEditorWithPreview>().filter { it.getUserData(INITIAL_LAYOUT_APPLIED_KEY) != true }
    if (markdownEditors.isEmpty()) return

    val preferredLayout = resolvePreferredLayout(project, file) ?: return
    for (editor in markdownEditors) {
      editor.putUserData(INITIAL_LAYOUT_APPLIED_KEY, true)
      editor.setState(
        TextEditorWithPreview.MyFileEditorState(
          splitLayout = preferredLayout,
          firstState = null,
          secondState = null,
          isVerticalSplit = editor.isVerticalSplit(),
        )
      )
    }
  }

  private fun resolvePreferredLayout(
    project: Project,
    file: VirtualFile,
  ): TextEditorWithPreview.Layout? {
    if (project.isDisposed) return null
    for (provider in layoutProviders()) {
      val layout =
        try {
          provider.getPreferredInitialLayout(project, file)
        } catch (e: Exception) {
          if (e is CancellationException || e is ControlFlowException) throw e
          logger.warn("StudioMarkdownFileLayoutProvider failed for '${file.path}'", e)
          null
        }
      if (layout != null) return layout
    }
    return null
  }
}
