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

import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Returns true if the given fenced code block [language] (the full info string following the opening fence) denotes a Mermaid diagram.
 *
 * Only the first word of the info string is considered, since CommonMark allows arbitrary attributes after the language name (for
 * example, ```` ```mermaid title="Flow" ````).
 */
fun isMermaidLanguage(language: String?): Boolean =
  language.orEmpty().trimStart().takeWhile { !it.isWhitespace() }.equals("mermaid", ignoreCase = true)

/**
 * Generates a mermaid.live URL for the given Mermaid code.
 *
 * Note on Privacy/Security: The Mermaid Live URL uses a client-side `#pako:` state representation. Under the HTTP protocol, the fragment
 * portion of a URL (everything following the `#`) is handled entirely by the user's browser and is *never* transmitted to the
 * `mermaid.live` server during the page request. The client-side JavaScript on `mermaid.live` decompresses and renders the diagram locally
 * in the browser.
 *
 * See https://github.com/mermaid-js/mermaid-live-editor/blob/master/src/lib/components/Privacy.svelte: "Your diagrams never leave your
 * browser"
 */
fun generateMermaidLiveUrl(mermaidCode: String): String {
  val state =
    JsonObject().apply {
      addProperty("code", mermaidCode)
      add("mermaid", JsonObject().apply { addProperty("theme", "default") })
      addProperty("updateEditor", true)
      addProperty("autoSync", true)
      addProperty("updateDiagram", true)
    }
  val jsonBytes = state.toString().toByteArray(Charsets.UTF_8)
  val compressed = compressZlib(jsonBytes)
  val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(compressed)
  return "https://mermaid.live/edit#pako:$encoded"
}

private fun compressZlib(input: ByteArray): ByteArray {
  val bos = ByteArrayOutputStream()
  // DeflaterOutputStream doesn't end a caller-supplied Deflater on close, so the outer use {} releases it
  Deflater(Deflater.BEST_COMPRESSION).use { deflater -> DeflaterOutputStream(bos, deflater).use { it.write(input) } }
  return bos.toByteArray()
}
