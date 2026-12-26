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
package com.android.tools.idea.markdown.ui

import com.android.tools.idea.markdown.icons.MarkdownLinkIcon
import org.jetbrains.jewel.ui.icon.IntelliJIconKey

/** Icon keys bundled with `intellij.android.markdown` for task-list items. */
object StudioMarkdownIcons {
  val TaskListItemChecked: MarkdownLinkIcon.Keyed = keyedIcon("task-list-item-checked.svg")
  val TaskListItemUnchecked: MarkdownLinkIcon.Keyed = keyedIcon("task-list-item-unchecked.svg")
  val TaskListItemInProgress: MarkdownLinkIcon.Keyed = keyedIcon("task-list-item-in-progress.svg")

  private const val RESOURCE_PATH = "icons/markdown"

  private fun keyedIcon(resourceName: String): MarkdownLinkIcon.Keyed =
    MarkdownLinkIcon.Keyed(IntelliJIconKey("$RESOURCE_PATH/$resourceName", "$RESOURCE_PATH/$resourceName", StudioMarkdownIcons::class.java))
}
