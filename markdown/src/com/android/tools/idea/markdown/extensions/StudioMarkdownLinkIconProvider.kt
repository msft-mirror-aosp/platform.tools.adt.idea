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

import com.android.tools.idea.markdown.icons.MarkdownLinkIcon
import com.intellij.openapi.extensions.ExtensionPointName

/**
 * Extension point allowing plugins to supply custom inline link icons and rewritten link titles for specialized Markdown link destinations
 * (such as `conversation://` links or `*.artifact.md` files).
 */
interface StudioMarkdownLinkIconProvider {
  /**
   * Returns a [MarkdownLinkIcon] to render before links targeting [destination], or `null` to fall back to the next provider or standard
   * file-type icon resolution.
   */
  fun resolveIcon(destination: String): MarkdownLinkIcon? = null

  /** Optionally rewrites the visible title of a link targeting [destination], or returns `null` to keep the original link text. */
  fun rewriteLinkTitle(destination: String): String? = null

  companion object {
    val EP_NAME: ExtensionPointName<StudioMarkdownLinkIconProvider> =
      ExtensionPointName.create("com.android.tools.idea.markdown.linkIconProvider")
  }
}
