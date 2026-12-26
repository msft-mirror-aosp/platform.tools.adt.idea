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

import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Tests [peleTheme], which derives the diagram colors from the Look and Feel and the color the diagram is drawn on. */
@RunWith(JUnit4::class)
class PeleThemeTest {
  private val lightPanel = Color(0xFFF7F8FA)
  private val darkPanel = Color(0xFF2B2D30)
  private val lightLafText = Color(0xFF000000)
  private val lightLafInfo = Color(0xFF6C707E)
  private val darkLafText = Color(0xFFDFE1E5)
  private val darkLafInfo = Color(0xFF868A91)

  @Test
  fun usesLookAndFeelTextColorsWhenTheBackgroundAgrees() {
    val theme = peleTheme(Color(0xFFFFFFFF), lightPanel, lightLafText, lightLafInfo, isLafDark = false)

    assertThat(theme.background).isEqualTo("#ffffff")
    assertThat(theme.foreground).isEqualTo("#000000")
    assertThat(theme.muted).isEqualTo("#6c707e")
    assertThat(theme.accent).isEqualTo(PeleTheme.LIGHT.accent)
  }

  @Test
  fun followsTheBackgroundWhenTheEditorSchemeIsDarkInALightLookAndFeel() {
    // A light IDE theme with a dark editor color scheme: dark text from the Look and Feel would be unreadable on the editor background.
    val theme = peleTheme(Color(0xFF1E1F22), lightPanel, lightLafText, lightLafInfo, isLafDark = false)

    assertThat(theme.background).isEqualTo("#1e1f22")
    assertThat(theme.foreground).isEqualTo(PeleTheme.DARK.foreground)
    assertThat(theme.muted).isEqualTo(PeleTheme.DARK.muted)
    assertThat(theme.accent).isEqualTo(PeleTheme.DARK.accent)
  }

  @Test
  fun followsTheBackgroundWhenTheEditorSchemeIsLightInADarkLookAndFeel() {
    val theme = peleTheme(Color(0xFFFFFFFF), darkPanel, darkLafText, darkLafInfo, isLafDark = true)

    assertThat(theme.foreground).isEqualTo(PeleTheme.LIGHT.foreground)
    assertThat(theme.muted).isEqualTo(PeleTheme.LIGHT.muted)
    assertThat(theme.accent).isEqualTo(PeleTheme.LIGHT.accent)
  }

  @Test
  fun drawsTranslucentAndUnspecifiedBackgroundsOverThePanel() {
    assertThat(peleTheme(Color.Unspecified, darkPanel, darkLafText, darkLafInfo, isLafDark = true).background).isEqualTo("#2b2d30")
    // Transparent must not turn black on a light panel.
    assertThat(peleTheme(Color.Transparent, lightPanel, lightLafText, lightLafInfo, isLafDark = false).background).isEqualTo("#f7f8fa")
    assertThat(peleTheme(Color.White.copy(alpha = 0.5f), Color.Black, darkLafText, darkLafInfo, isLafDark = true).background)
      .isEqualTo("#808080")
  }
}
