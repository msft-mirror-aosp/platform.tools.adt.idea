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
package com.android.tools.idea.gradle.structure.configurables

import com.android.tools.idea.gradle.structure.model.PsPath
import com.android.tools.idea.gradle.structure.model.TestPath
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.kotlin.mock

/** Unit tests for [PsPathRendererImpl]. */
@RunWith(JUnit4::class)
class PsPathRendererImplTest {

  @Test
  fun renderNavigationWithSpecificPlaceHref() {
    val expectedContext = mock<PsContext>()
    var receivedContext: PsContext? = null
    val renderer = PsPathRendererImpl().apply { context = expectedContext }
    val receiverPath = TestPath("debug", hyperlinkDestination = "psd://receiver")
    val specificPlace =
      object : PsPath {
        override val parent: PsPath? = null

        override fun getHyperlinkDestination(context: PsContext): String {
          receivedContext = context
          return "psd://app/buildTypes/debug"
        }

        override fun toString(): String = "buildTypes"
      }

    val rendered = with(renderer) { receiverPath.renderNavigation(specificPlace) }

    assertThat(receivedContext).isSameAs(expectedContext)
    assertThat(rendered).isEqualTo("""<a href="psd://app/buildTypes/debug">debug</a>""")
  }

  @Test
  fun renderNavigationWithNullHrefUsesEmptyString() {
    val renderer = PsPathRendererImpl().apply { context = mock() }
    val path = TestPath("release", hyperlinkDestination = null)

    val rendered = with(renderer) { path.renderNavigation() }

    assertThat(rendered).isEqualTo("""<a href="">release</a>""")
  }

  @Test
  fun renderNavigationDefaultSpecificPlaceUsesReceiver() {
    val renderer = PsPathRendererImpl().apply { context = mock() }
    val path = TestPath("app", hyperlinkDestination = "psd://app")

    val rendered = with(renderer) { path.renderNavigation() }

    assertThat(rendered).isEqualTo("""<a href="psd://app">app</a>""")
  }

  @Test
  fun renderNavigationThrowsWhenContextNotSet() {
    val renderer = PsPathRendererImpl()
    val path = TestPath("app", hyperlinkDestination = "psd://app")

    assertThrows(NullPointerException::class.java) { with(renderer) { path.renderNavigation() } }
  }
}
