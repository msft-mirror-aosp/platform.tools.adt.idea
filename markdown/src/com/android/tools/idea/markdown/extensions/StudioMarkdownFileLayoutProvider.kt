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
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * Extension point allowing plugins to hint the preferred initial [TextEditorWithPreview.Layout] when a Markdown file opens in
 * `MarkdownEditorWithPreview` (for example, opening agent-written plan/walkthrough `.md` files in
 * [TextEditorWithPreview.Layout.SHOW_PREVIEW] without changing the user's global split preference for regular `.md` files).
 */
interface StudioMarkdownFileLayoutProvider {
  /** Returns the preferred initial layout for [file], or `null` to keep the IDE's default layout. */
  fun getPreferredInitialLayout(project: Project, file: VirtualFile): TextEditorWithPreview.Layout?

  companion object {
    val EP_NAME: ExtensionPointName<StudioMarkdownFileLayoutProvider> =
      ExtensionPointName.create("com.android.tools.idea.markdown.fileLayoutProvider")
  }
}
