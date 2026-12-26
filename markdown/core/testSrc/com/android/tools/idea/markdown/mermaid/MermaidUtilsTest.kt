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

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.InflaterInputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class MermaidUtilsTest {
  @Test
  fun testGenerateMermaidLiveUrl() {
    val mermaidCode =
      """
      graph TD
          A --> B
      """
        .trimIndent()
    val url = generateMermaidLiveUrl(mermaidCode)
    assertThat(url).startsWith("https://mermaid.live/edit#pako:")

    val decompressedJson = decodeState(url)
    assertThat(decompressedJson).contains("graph TD")
    assertThat(decompressedJson).contains("A --> B")
    assertThat(decompressedJson).contains("\"theme\":\"default\"")

    val state = JsonParser.parseString(decompressedJson).asJsonObject
    assertThat(state.keySet()).containsExactly("code", "mermaid", "updateEditor", "autoSync", "updateDiagram")
    assertThat(state["code"].asString).isEqualTo(mermaidCode)
    assertThat(state["updateEditor"].asBoolean).isTrue()
    assertThat(state["autoSync"].asBoolean).isTrue()
    assertThat(state["updateDiagram"].asBoolean).isTrue()
  }

  @Test
  fun testGenerateMermaidLiveUrl_withSpecialCharacters() {
    val mermaidCode =
      """
      graph TD
          A["Node with \"Quotes\" & \Backslashes\"]
      """
        .trimIndent()
    val url = generateMermaidLiveUrl(mermaidCode)
    assertThat(url).startsWith("https://mermaid.live/edit#pako:")

    val decompressedJson = decodeState(url)
    assertThat(decompressedJson).contains("""Node with \\\"Quotes\\\" & \\Backslashes\\\"""")
    assertThat(JsonParser.parseString(decompressedJson).asJsonObject["code"].asString).isEqualTo(mermaidCode)
  }

  @Test
  fun testGenerateMermaidLiveUrl_withControlAndNonAsciiCharacters() {
    val mermaidCode = "graph TD\r\n\tA[\"Bell\u0007 Null\u0000 Unit\u001F\"] --> B[\"Æøå ✓ \uD83D\uDE00\"]"
    val decompressedJson = decodeState(generateMermaidLiveUrl(mermaidCode))

    // Control characters must be escaped to produce valid JSON
    assertThat(decompressedJson.any { it.code < 0x20 }).isFalse()
    assertThat(JsonParser.parseString(decompressedJson).asJsonObject["code"].asString).isEqualTo(mermaidCode)
  }

  @Test
  fun testIsMermaidLanguage() {
    assertThat(isMermaidLanguage("mermaid")).isTrue()
    assertThat(isMermaidLanguage("Mermaid")).isTrue()
    assertThat(isMermaidLanguage("MERMAID")).isTrue()
    assertThat(isMermaidLanguage(" mermaid ")).isTrue()
    assertThat(isMermaidLanguage("mermaid title=\"Flow\"")).isTrue()
    assertThat(isMermaidLanguage("mermaid\tfoo")).isTrue()

    assertThat(isMermaidLanguage(null)).isFalse()
    assertThat(isMermaidLanguage("")).isFalse()
    assertThat(isMermaidLanguage("kotlin")).isFalse()
    assertThat(isMermaidLanguage("mermaidjs")).isFalse()
    assertThat(isMermaidLanguage("text mermaid")).isFalse()
  }

  /** Decompresses the `#pako:` fragment of a mermaid.live [url] back into its JSON state. */
  private fun decodeState(url: String): String {
    val compressedBytes = Base64.getUrlDecoder().decode(url.substringAfter("#pako:"))
    return InflaterInputStream(ByteArrayInputStream(compressedBytes)).use { it.readBytes() }.toString(Charsets.UTF_8)
  }
}
