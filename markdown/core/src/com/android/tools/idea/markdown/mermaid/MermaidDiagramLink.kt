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
package com.android.tools.idea.markdown.mermaid

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.ExternalLink

/** Label of the link shown on Mermaid fenced code blocks when diagrams are not rendered in place. */
const val VIEW_MERMAID_DIAGRAM_LABEL = "View Diagram"

/** Label of the link shown on Mermaid fenced code blocks when diagrams are rendered in place. */
const val OPEN_IN_MERMAID_LIVE_LABEL = "Open in Mermaid Live"

/**
 * A link which opens the given [mermaidCode] in the Mermaid Live editor in the browser.
 *
 * The URL is opened via [LocalUriHandler], which inside the IDE is Jewel's bridge handler delegating to the IDE's browser launcher. The
 * link's context menu also offers copying the URL.
 */
@Composable
fun MermaidDiagramLink(
  mermaidCode: String,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  textStyle: TextStyle = JewelTheme.defaultTextStyle,
  label: String = VIEW_MERMAID_DIAGRAM_LABEL,
) {
  val url = remember(mermaidCode) { generateMermaidLiveUrl(mermaidCode) }
  ExternalLink(text = label, uri = url, modifier = modifier, enabled = enabled, textStyle = textStyle)
}
