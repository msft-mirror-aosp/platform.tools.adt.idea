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

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * Extension point allowing plugins to intercept link clicks in Android Studio's Markdown preview (for example, to handle plugin-specific
 * URL schemes like `conversation://` or host-specific navigation such as nested editors).
 */
interface StudioMarkdownLinkNavigationHandler {
  /**
   * Attempts to handle navigation for [url] clicked in [sourceFile].
   *
   * @return `true` if navigation was handled and no further handlers or default navigation should run.
   */
  suspend fun navigate(
    project: Project,
    url: String,
    sourceFile: VirtualFile?,
    dataContext: DataContext?,
  ): Boolean

  companion object {
    val EP_NAME: ExtensionPointName<StudioMarkdownLinkNavigationHandler> =
      ExtensionPointName.create("com.android.tools.idea.markdown.linkNavigationHandler")
  }
}
