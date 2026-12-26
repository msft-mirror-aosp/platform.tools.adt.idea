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

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.android.tools.adtui.compose.StudioTestTheme
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import java.lang.reflect.Proxy
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import org.jetbrains.jewel.ui.component.Text
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
@Suppress("OPT_IN_USAGE", "UnstableApiUsage")
class MermaidCodeBlockTest {
  @get:Rule val composeTestRule = createComposeRule()

  /** Renders sources containing "-->" as a 120x60 diagram and fails anything else. */
  private object FakeRenderer : MermaidRenderer {
    override fun getCached(request: MermaidRenderRequest): MermaidRenderResult? = null

    override suspend fun render(request: MermaidRenderRequest): MermaidRenderResult =
      if (request.source.contains("-->")) MermaidRenderResult.Success(ImageBitmap(120, 60), 120f, 60f, "flowchart")
      else MermaidRenderResult.Failure("Parse error on line 1")
  }

  @Before
  fun setUp() {
    // On Windows, compose test fails with java.lang.IllegalStateException: Could not load font
    assumeFalse(SystemInfo.isWindows)
  }

  private fun awaitDiagram() {
    composeTestRule.waitUntil(5_000) {
      composeTestRule.onAllNodesWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).fetchSemanticsNodes().isNotEmpty()
    }
  }

  @Test
  fun overlayBlockTogglesBetweenDiagramAndSource() {
    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalMermaidRenderer provides FakeRenderer) {
          MermaidFencedCodeBlock(code = "flowchart TD\n    A --> B", background = Color.White, enabled = true, onCopy = {}) {
            Text("SOURCE")
          }
        }
      }
    }

    awaitDiagram()
    composeTestRule.onNodeWithText("mermaid").assertIsDisplayed()
    composeTestRule.onNodeWithText("SOURCE").assertDoesNotExist()
    composeTestRule.onNodeWithText(OPEN_IN_MERMAID_LIVE_LABEL).assertIsDisplayed()
    composeTestRule.onNodeWithContentDescription("Copy", useUnmergedTree = true).assertIsDisplayed()

    composeTestRule.onNodeWithText(VIEW_MERMAID_SOURCE_LABEL).performClick()
    composeTestRule.onNodeWithText("mermaid").assertIsDisplayed()
    composeTestRule.onNodeWithText("SOURCE").assertIsDisplayed()
    composeTestRule.onNodeWithText(SHOW_MERMAID_DIAGRAM_LABEL).assertIsDisplayed()
  }

  @Test
  fun overlayBlockShowsErrorWhenDiagramBreaksWhileViewingSource() {
    var code by mutableStateOf("flowchart TD\n    A --> B")
    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalMermaidRenderer provides FakeRenderer) {
          MermaidFencedCodeBlock(code = code, background = Color.White, enabled = true, onCopy = {}) { Text("SOURCE") }
        }
      }
    }
    awaitDiagram()
    composeTestRule.onNodeWithText(VIEW_MERMAID_SOURCE_LABEL).performClick()

    // The diagram breaks while its source is shown: the error must not be hidden along with the (now unavailable) toggle.
    code = "flowchart TD\n    A -"
    composeTestRule.waitUntil(5_000) {
      composeTestRule.onAllNodesWithText("Couldn't render diagram: Parse error on line 1").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithText("SOURCE").assertIsDisplayed()
    composeTestRule.onNodeWithTag(MERMAID_SOURCE_TOGGLE_TEST_TAG).assertDoesNotExist()

    // Once fixed, the source stays up as requested, with the toggle back to show the diagram.
    code = "flowchart TD\n    A --> C"
    composeTestRule.waitUntil(5_000) { composeTestRule.onAllNodesWithText(SHOW_MERMAID_DIAGRAM_LABEL).fetchSemanticsNodes().isNotEmpty() }
    composeTestRule.onNodeWithText("SOURCE").assertIsDisplayed()
    composeTestRule.onNodeWithTag(MERMAID_STATUS_TEST_TAG).assertDoesNotExist()
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).assertDoesNotExist()
  }

  @Test
  fun mermaidRenderingKeepsAnAlreadyProvidedRenderer() {
    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalMermaidRenderer provides FakeRenderer) {
          // As in a host whose flag is off, wrapped by a test that provides a fake renderer.
          CompositionLocalProvider(mermaidRendering(enabled = false)) {
            MermaidFencedCodeBlock(code = "flowchart TD\n    A --> B", background = Color.White, enabled = true, onCopy = {}) {
              Text("SOURCE")
            }
          }
        }
      }
    }

    awaitDiagram()
    composeTestRule.onNodeWithText("SOURCE").assertDoesNotExist()
  }

  @Test
  fun overlayBlockWithoutRendererShowsSourceAndViewDiagramLink() {
    composeTestRule.setContent {
      StudioTestTheme {
        MermaidFencedCodeBlock(code = "flowchart TD\n    A --> B", background = Color.White, enabled = true, onCopy = {}) { Text("SOURCE") }
      }
    }

    composeTestRule.onNodeWithText("mermaid").assertIsDisplayed()
    composeTestRule.onNodeWithText("SOURCE").assertIsDisplayed()
    composeTestRule.onNodeWithText(VIEW_MERMAID_DIAGRAM_LABEL).assertIsDisplayed()
    composeTestRule.onNodeWithTag(MERMAID_SOURCE_TOGGLE_TEST_TAG).assertDoesNotExist()
  }

  @Test
  fun fencedCodeBlockShowsCustomLanguageHeaderAndInvokesCopyHandler() {
    var copied = false
    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalMermaidRenderer provides FakeRenderer) {
          MermaidFencedCodeBlock(
            code = "flowchart TD\n    A --> B",
            background = Color.White,
            enabled = true,
            language = "mermaid title=\"Flow\"",
            onCopy = { copied = true },
          ) {
            Text("SOURCE")
          }
        }
      }
    }

    awaitDiagram()
    composeTestRule.onNodeWithText("mermaid title=\"Flow\"").assertIsDisplayed()
    composeTestRule.onNodeWithContentDescription("Copy", useUnmergedTree = true).performClick()
    assertThat(copied).isTrue()
  }

  @Test
  fun fencedCodeBlockDisablesHeaderActionsWhenDisabled() {
    var copied = false
    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalMermaidRenderer provides FakeRenderer) {
          MermaidFencedCodeBlock(
            code = "flowchart TD\n    A --> B",
            background = Color.White,
            enabled = false,
            onCopy = { copied = true },
          ) {
            Text("SOURCE")
          }
        }
      }
    }

    awaitDiagram()
    composeTestRule.onNodeWithContentDescription("Copy").assertIsNotEnabled()
    composeTestRule.onNodeWithContentDescription("Copy").performClick()
    composeTestRule.onNodeWithTag(MERMAID_SOURCE_TOGGLE_TEST_TAG).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(MERMAID_SOURCE_TOGGLE_TEST_TAG).performClick()
    composeTestRule.onNodeWithText("SOURCE").assertDoesNotExist()
    composeTestRule.onNodeWithText(OPEN_IN_MERMAID_LIVE_LABEL).assertIsNotEnabled()
    assertThat(copied).isFalse()
  }

  @Test
  fun expandedDialogRendersAtDialogWidthCopiesImageTogglesSourceAndClosesOnEscape() {
    val code = "flowchart LR\n    A --> B --> C"
    var lastRequest: MermaidRenderRequest? = null
    val recordingRenderer =
      object : MermaidRenderer {
        override fun getCached(request: MermaidRenderRequest): MermaidRenderResult? = null

        override suspend fun render(request: MermaidRenderRequest): MermaidRenderResult {
          lastRequest = request
          return MermaidRenderResult.Success(ImageBitmap(800, 400), 400f, 200f, "flowchart")
        }
      }
    var copiedImages = 0
    var copiedCode: String? = null
    var closed = 0

    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalMermaidRenderer provides recordingRenderer) {
          ExpandedMermaidDiagramContent(
            code = code,
            modifier = Modifier.size(640.dp, 480.dp),
            onCopyImage = { _, _ -> copiedImages++ },
            onCopyCode = { copiedCode = it },
            onClose = { closed++ },
          )
        }
      }
    }

    awaitDiagram()
    // Re-laid out for the dialog's 640dp - 32dp padding = 608dp bucketed width, at 2x raster scale, with zoom controls always shown.
    assertThat(lastRequest?.maxWidth).isEqualTo(608)
    assertThat(lastRequest?.scale).isGreaterThan(1f)
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_IN_TEST_TAG).assertIsEnabled()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_EXPAND_TEST_TAG).assertDoesNotExist()

    // Keyboard zoom works immediately after opening the dialog without clicking the diagram first.
    composeTestRule.onNodeWithTag(EXPANDED_MERMAID_DIALOG_TEST_TAG).performKeyInput { pressKey(Key.Equals) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsEnabled()
    composeTestRule.onNodeWithTag(EXPANDED_MERMAID_DIALOG_TEST_TAG).performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG).assertIsNotEnabled()
    assertThat(closed).isEqualTo(0)

    // Copy Image & Copy code actions work.
    composeTestRule.onNodeWithText(COPY_MERMAID_IMAGE_LABEL).performClick()
    assertThat(copiedImages).isEqualTo(1)
    composeTestRule.onNodeWithText(COPIED_MERMAID_IMAGE_LABEL).assertIsDisplayed()
    composeTestRule.onNodeWithContentDescription("Copy code").performClick()
    assertThat(copiedCode).isEqualTo(code)

    // View Source / Show Diagram toggles in the expanded dialog and restores keyboard focus to the diagram.
    composeTestRule.onNodeWithText(VIEW_MERMAID_SOURCE_LABEL).performClick()
    composeTestRule.onNodeWithText("A --> B --> C", substring = true).assertIsDisplayed()
    composeTestRule.onNodeWithText(SHOW_MERMAID_DIAGRAM_LABEL).performClick()
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_IMAGE_TEST_TAG).assertIsDisplayed()

    // First Escape while zoomed (even when a zoom toolbar button holds focus) resets zoom and keeps focus inside the dialog; second Escape
    // at rest closes the dialog.
    composeTestRule.onNodeWithTag(EXPANDED_MERMAID_DIALOG_TEST_TAG).performKeyInput { pressKey(Key.Equals) }
    composeTestRule.waitForIdle()
    val resetButton = composeTestRule.onNodeWithTag(MERMAID_ZOOM_RESET_TEST_TAG)
    resetButton.assertIsEnabled()
    resetButton.requestFocus()
    composeTestRule.waitForIdle()

    resetButton.performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()
    resetButton.assertIsNotEnabled()
    assertThat(closed).isEqualTo(0)

    composeTestRule.onNodeWithTag(EXPANDED_MERMAID_DIALOG_TEST_TAG).performKeyInput { pressKey(Key.Escape) }
    composeTestRule.waitForIdle()
    assertThat(closed).isEqualTo(1)
  }

  @Test
  fun overlayBlockPassesBackgroundBrightnessToDiagramExpander() {
    val code = "flowchart TD\n    A --> B"
    var expandedIsDark: Boolean? = null
    var expandedInitialResult: MermaidRenderResult.Success? = null
    val tallRenderer =
      object : MermaidRenderer {
        override fun getCached(request: MermaidRenderRequest): MermaidRenderResult? = null

        override suspend fun render(request: MermaidRenderRequest): MermaidRenderResult =
          MermaidRenderResult.Success(ImageBitmap(480, 240), 240f, 120f, "flowchart")
      }

    // StudioTestTheme uses a light Look and Feel, while bridged Markdown surfaces can pass a dark editor color scheme background.
    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(
          LocalMermaidRenderer provides tallRenderer,
          LocalMermaidDiagramExpander provides
            MermaidDiagramExpander { _, initialResult, initialIsDark ->
              expandedInitialResult = initialResult
              expandedIsDark = initialIsDark
            },
        ) {
          MermaidFencedCodeBlock(code = code, background = Color(0xFF1E1F22), enabled = true, onCopy = {}) { Text("SOURCE") }
        }
      }
    }

    awaitDiagram()
    composeTestRule.onNodeWithTag(MERMAID_DIAGRAM_VIEWPORT_TEST_TAG).performMouseInput { enter(center) }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(MERMAID_ZOOM_EXPAND_TEST_TAG).performClick()
    assertThat(expandedIsDark).isTrue()
    assertThat(expandedInitialResult).isNotNull()
  }

  @Test
  fun expandedDialogRunsAsyncCopyImageAndShowsCopiedFeedbackWhenComplete() {
    val code = "flowchart LR\n    A --> B"
    val copyGate = CompletableDeferred<Unit>()
    var copyStarted = 0

    composeTestRule.setContent {
      StudioTestTheme {
        CompositionLocalProvider(LocalMermaidRenderer provides FakeRenderer) {
          ExpandedMermaidDiagramContent(
            code = code,
            modifier = Modifier.size(640.dp, 480.dp),
            onCopyImage = { _, _ ->
              copyStarted++
              copyGate.await()
            },
            onClose = {},
          )
        }
      }
    }

    awaitDiagram()
    composeTestRule.onNodeWithText(COPY_MERMAID_IMAGE_LABEL).performClick()
    composeTestRule.waitForIdle()
    assertThat(copyStarted).isEqualTo(1)
    composeTestRule.onNodeWithText(COPY_MERMAID_IMAGE_LABEL).assertIsDisplayed()

    copyGate.complete(Unit)
    composeTestRule.waitUntil(5_000) {
      composeTestRule.onAllNodesWithText(COPIED_MERMAID_IMAGE_LABEL).fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithText(COPIED_MERMAID_IMAGE_LABEL).assertIsDisplayed()
  }

  @Test
  fun dialogLifecycleBindingDisposesWithParentAndUnregistersOnEarlyClose() {
    val parent = Disposer.newDisposable("projectScope")
    val dialog = Disposer.newDisposable("dialog")
    var closedOnParentDispose = 0

    assertThat(bindDialogToParentDisposable(parent, dialog) { closedOnParentDispose++ }).isTrue()
    Disposer.dispose(parent)
    assertThat(closedOnParentDispose).isEqualTo(1)
    Disposer.dispose(dialog)

    // Registering against an already-disposed parent fails and immediately runs the cleanup callback so a racing dialog does not open.
    val lateDialog = Disposer.newDisposable("lateDialog")
    assertThat(bindDialogToParentDisposable(parent, lateDialog) { closedOnParentDispose++ }).isFalse()
    assertThat(closedOnParentDispose).isEqualTo(2)
    Disposer.dispose(lateDialog)

    // Closing the dialog before the parent is disposed unregisters its listener so long-lived projects do not accumulate closed dialogs.
    val longLivedParent = Disposer.newDisposable("longLivedProjectScope")
    val closedEarlyDialog = Disposer.newDisposable("closedEarlyDialog")
    var earlyClosedCallbacks = 0
    assertThat(bindDialogToParentDisposable(longLivedParent, closedEarlyDialog) { earlyClosedCallbacks++ }).isTrue()
    Disposer.dispose(closedEarlyDialog)
    Disposer.dispose(longLivedParent)
    assertThat(earlyClosedCallbacks).isEqualTo(0)
  }

  @Test
  fun projectLifecycleBindingHandlesDisposedProjectUnloadingPluginAndLookupFailure() {
    fun fakeProject(isDisposed: Boolean = false, getService: () -> MermaidDiagramDialogProjectScope?): Project =
      Proxy.newProxyInstance(Project::class.java.classLoader, arrayOf(Project::class.java)) { proxy, method, args ->
        when (method.name) {
          "isDisposed" -> isDisposed
          "getService" -> if (args?.firstOrNull() == MermaidDiagramDialogProjectScope::class.java) getService() else null
          "toString" -> "FakeProject"
          "hashCode" -> System.identityHashCode(proxy)
          "equals" -> proxy === args?.firstOrNull()
          else -> null
        }
      } as Project

    // A project that is already disposed immediately closes the dialog and leaves tryRegister as a clean false rather than throwing.
    val disposedDialog = Disposer.newDisposable("disposedProjectDialog")
    var closed = 0
    assertThat(
        bindDialogToProject(fakeProject(isDisposed = true) { error("must not look up service") }, disposedDialog) {
          closed++
          Disposer.dispose(disposedDialog)
        }
      )
      .isFalse()
    assertThat(closed).isEqualTo(1)
    assertThat(Disposer.tryRegister(disposedDialog) {}).isFalse()

    // When the plugin classloader is unloading, `serviceOrNull` returns null; the dialog closes cleanly without throwing.
    val unloadingDialog = Disposer.newDisposable("unloadingPluginDialog")
    assertThat(
        bindDialogToProject(fakeProject { null }, unloadingDialog) {
          closed++
          Disposer.dispose(unloadingDialog)
        }
      )
      .isFalse()
    assertThat(closed).isEqualTo(2)

    // If `getService` throws (e.g. `ProcessCanceledException` / `AlreadyDisposedException` mid-dispose), cleanup still runs before rethrow.
    val throwingDialog = Disposer.newDisposable("throwingServiceDialog")
    assertFailsWith<ProcessCanceledException> {
      bindDialogToProject(fakeProject { throw ProcessCanceledException() }, throwingDialog) {
        closed++
        Disposer.dispose(throwingDialog)
      }
    }
    assertThat(closed).isEqualTo(3)
  }
}
