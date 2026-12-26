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
package com.android.tools.idea.markdown.extensions

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.extensions.MarkdownProcessorExtension
import org.jetbrains.jewel.markdown.extensions.MarkdownRendererExtension
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling

/**
 * Extension point allowing plugins (such as AI/Gemini plugins) to contribute additional Jewel [MarkdownProcessorExtension]s and
 * [MarkdownRendererExtension]s to Android Studio's Compose Markdown preview.
 *
 * Implementations receive the [project] and [virtualFile] being previewed so they can scope specialized syntax extensions (for example,
 * carousels) to specific files.
 */
@OptIn(ExperimentalJewelApi::class)
interface StudioMarkdownExtensionProvider {
  fun getProcessorExtensions(project: Project?, virtualFile: VirtualFile?): List<MarkdownProcessorExtension> = emptyList()

  fun getRendererExtensions(
    project: Project?,
    virtualFile: VirtualFile?,
    styling: MarkdownStyling,
  ): List<MarkdownRendererExtension> = emptyList()

  companion object {
    val EP_NAME: ExtensionPointName<StudioMarkdownExtensionProvider> =
      ExtensionPointName.create("com.android.tools.idea.markdown.extensionProvider")
  }
}
