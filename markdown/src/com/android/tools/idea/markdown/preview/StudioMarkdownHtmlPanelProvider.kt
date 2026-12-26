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
import com.intellij.idea.AppMode
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanel
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanelProvider
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/**
 * Android Studio's Compose-based [MarkdownHtmlPanelProvider].
 *
 * Active only in Android Studio monolith mode when [StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW] is enabled (leaving IntelliJ IDEA's JCEF
 * preview untouched, and falling back to JetBrains' Compose Markdown preview when the flag is disabled). Inherits
 * [org.intellij.plugins.markdown.ui.preview.SourceTextPreprocessor.default] so raw Markdown text is delivered directly to
 * [StudioMarkdownComposePanel].
 */
@OptIn(ExperimentalJewelApi::class)
class StudioMarkdownHtmlPanelProvider : MarkdownHtmlPanelProvider() {
  override fun createHtmlPanel(): MarkdownHtmlPanel = StudioMarkdownComposePanel()

  override fun createHtmlPanel(project: Project, virtualFile: VirtualFile): MarkdownHtmlPanel =
    StudioMarkdownComposePanel(project, virtualFile)

  override fun isAvailable(): AvailabilityInfo {
    return if (
      StudioFlags.EDITOR_ENHANCED_MARKDOWN_PREVIEW.get() &&
        IdeInfo.getInstance().isAndroidStudio &&
        AppMode.isMonolith()
    ) {
      AvailabilityInfo.AVAILABLE
    } else {
      AvailabilityInfo.UNAVAILABLE
    }
  }

  override fun getProviderInfo(): ProviderInfo = PROVIDER_INFO

  companion object {
    val PROVIDER_INFO: ProviderInfo = ProviderInfo("Android Studio Compose", StudioMarkdownHtmlPanelProvider::class.java.name)
  }
}
