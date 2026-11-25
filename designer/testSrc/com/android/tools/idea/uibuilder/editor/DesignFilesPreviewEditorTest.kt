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
package com.android.tools.idea.uibuilder.editor

import com.android.testutils.delayUntilCondition
import com.android.tools.adtui.TreeWalker
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.common.editor.DesignerEditorPanel
import com.android.tools.idea.common.model.ChangeType
import com.android.tools.idea.common.type.DesignerEditorFileType
import com.android.tools.idea.common.type.DesignerTypeRegistrar
import com.android.tools.idea.rendering.RenderTestRule
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.scene.LayoutlibSceneManager
import com.android.tools.idea.uibuilder.type.AnimatedStateListFileType
import com.android.tools.idea.uibuilder.type.AnimationListFileType
import com.android.tools.rendering.imagepool.RecyclableImageDisposer.runWithDisposeLock
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.LeakHunter
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import javax.swing.JButton
import javax.swing.JSlider
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.android.uipreview.AndroidEditorSettings
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

class DesignFilesPreviewEditorTest {
  private val projectRule = AndroidProjectRule.withSdk()

  @get:Rule val chain: RuleChain = RuleChain.outerRule(projectRule).around(RenderTestRule())

  private lateinit var provider: DesignFilesPreviewEditorProvider
  private lateinit var testDisposable: Disposable
  private var previousEditorMode: AndroidEditorSettings.EditorMode? = null

  @Before
  fun setUp() {
    testDisposable = Disposer.newDisposable(projectRule.testRootDisposable, "DesignFilesPreviewEditorTest")
    previousEditorMode = AndroidEditorSettings.getInstance().globalState.preferredResourcesEditorMode
    provider = DesignFilesPreviewEditorProvider()
  }

  @After
  fun tearDown() {
    try {
      // Dispose editors and scenes before RenderTestRule.after() shuts down RenderExecutor
      if (::testDisposable.isInitialized) {
        ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(testDisposable) }
      }
    } finally {
      try {
        DesignerTypeRegistrar.clearRegisteredTypes()
      } finally {
        previousEditorMode?.let { AndroidEditorSettings.getInstance().globalState.preferredResourcesEditorMode = it }
      }
    }
  }

  @Test
  fun testPlayClickedInDesignTabBeforeInitialRenderFinishes() = runBlocking {
    val animFile = createTwoPngAnimFile(durationMs = 250, oneShot = true)
    AndroidEditorSettings.getInstance().globalState.preferredResourcesEditorMode = AndroidEditorSettings.EditorMode.CODE

    // Open in Code mode (DEACTIVATED), switch to Design mode (FULL), and click Play immediately in the same EDT turn toolbar appears
    val (_, _, sceneManager, toolbar) =
      openAndAwaitPreview(
        animFile.virtualFile,
        switchToDesign = true,
        waitForRender = false,
        onToolbarReadyOnEdt = {
          TreeWalker(it).descendants().filterIsInstance<JButton>().first { btn -> btn.name == "Play" }.doClick()
        },
      )

    // Once initial inflation and playback finish, the preview must advance to the second frame (blue) and complete cleanly
    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x000000FF && withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.COMPLETE }
    }

    // Clicking Stop (Reset) must return the preview to the first frame (red)
    withContext(Dispatchers.EDT) {
      TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Stop" }.doClick()
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x00FF0000
    }
  }

  @Test
  fun testSliderDragReplayFromEndAndToolbarDisposalCleanup() = runBlocking {
    val animFile = createTwoPngAnimFile(durationMs = 300, oneShot = true)
    val (editor, _, sceneManager, toolbar) = openAndAwaitPreview(animFile.virtualFile, switchToDesign = false, waitForRender = true)

    // Metadata (maxTimeMs = 600, looping = false for oneshot="true") must be populated automatically once initial render completes
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getMaxTimeMs() == 600L && !toolbar.isLooping() }
    }

    // Scrubbing the slider to 75% before ever clicking Play must render the second frame (blue)
    val timeSlider =
      withContext(Dispatchers.EDT) {
        TreeWalker(toolbar).descendants().filterIsInstance<JSlider>().first { it.maximum == 100 }
      }
    withContext(Dispatchers.EDT) { timeSlider.value = 75 }

    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x000000FF
    }

    // Scrubbing back to 0%, then to 100%, and clicking Play must restart from frame 0 and play through to COMPLETE on frame 2
    withContext(Dispatchers.EDT) { timeSlider.value = 0 }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x00FF0000
    }
    withContext(Dispatchers.EDT) {
      timeSlider.value = 100
      TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" }.doClick()
      assertThat(toolbar.getFrameMs()).isEqualTo(0L)
      assertThat(toolbar.getPlayStatus()).isEqualTo(PlayStatus.PLAY)
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x000000FF && withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.COMPLETE }
    }

    // Firing CFG_THEME off EDT must marshal toolbar.setFrameMs(0) onto EDT and reset back to frame 0
    val model = sceneManager.model
    val configuration = model.configuration
    val previousTheme = configuration.theme
    val frameResetOnEdt = CopyOnWriteArrayList<Boolean>()
    withContext(Dispatchers.EDT) {
      toolbar.registerAnimationControllerListener(
        object : AnimationControllerListener {
          override fun onCurrentFrameMsChanged(newFrameMs: Long) {
            if (newFrameMs == 0L) {
              frameResetOnEdt.add(ApplicationManager.getApplication().isDispatchThread)
            }
          }
        }
      )
    }
    try {
      withContext(Dispatchers.Default) { configuration.setTheme("@android:style/Theme.Material.Light") }
      delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
        val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
        (centerRgb(image) and 0x00FFFFFF) == 0x00FF0000 &&
          frameResetOnEdt.isNotEmpty() &&
          withContext(Dispatchers.EDT) { toolbar.getFrameMs() == 0L }
      }
      assertThat(frameResetOnEdt).isNotEmpty()
      assertThat(frameResetOnEdt).doesNotContain(false)
    } finally {
      withContext(Dispatchers.Default) { configuration.setTheme(previousTheme) }
    }

    // Clearing the model must dispose the toolbar and unregister both ModelListener and ConfigurationListener without leaks
    withContext(Dispatchers.EDT) {
      editor.component.surface.requestFocusInWindow()
      editor.component.surface.setModel(null)
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) { Disposer.isDisposed(toolbar) }
    withContext(Dispatchers.EDT) {
      LeakHunter.checkLeak(model, AnimationToolbar::class.java)
      LeakHunter.checkLeak(configuration, AnimationToolbar::class.java)
      Disposer.dispose(editor)
    }
  }

  @Test
  fun testEmptyAnimationListStopsCleanlyWhenPlayed() = runBlocking {
    val emptyAnimFile =
      projectRule.fixture.addFileToProject(
        "res/drawable/empty_anim.xml",
        // language=XML
        """
        <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true" />
        """
          .trimIndent(),
      )
    val (_, _, _, toolbar) = openAndAwaitPreview(emptyAnimFile.virtualFile, switchToDesign = false, waitForRender = true)

    withContext(Dispatchers.EDT) {
      TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" }.doClick()
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.STOP }
    }
    assertThat(withContext(Dispatchers.EDT) { toolbar.getMaxTimeMs() }).isEqualTo(0L)
  }

  @Test
  fun testFailedAnimationListInflationStopsCleanlyWhenPlayed() = runBlocking {
    val invalidAnimFile =
      projectRule.fixture.addFileToProject(
        "res/drawable/invalid_anim.xml",
        // language=XML
        """
        <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true">
            <item android:duration="100" />
        </animation-list>
        """
          .trimIndent(),
      )
    AndroidEditorSettings.getInstance().globalState.preferredResourcesEditorMode = AndroidEditorSettings.EditorMode.CODE

    // Clicking Play before initial inflation fails must stop cleanly once the error RenderResult is published
    lateinit var playButton: JButton
    val (_, _, sceneManager, toolbar) =
      openAndAwaitPreview(
        invalidAnimFile.virtualFile,
        switchToDesign = true,
        waitForRender = false,
        onToolbarReadyOnEdt = {
          playButton = TreeWalker(it).descendants().filterIsInstance<JButton>().first { btn -> btn.name == "Play" }
          playButton.doClick()
        },
      )

    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      sceneManager.renderResult != null && withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.STOP }
    }

    // Clicking Play again after the failed render is already present must stop immediately without polling
    withContext(Dispatchers.EDT) {
      playButton.doClick()
      assertThat(toolbar.getPlayStatus()).isEqualTo(PlayStatus.STOP)
      assertThat(toolbar.getMaxTimeMs()).isEqualTo(0L)
    }

    // Fixing the broken XML and clicking Play immediately while re-inflation is pending must poll and play through to COMPLETE
    val redPng = createSolidPng(Color.RED)
    val bluePng = createSolidPng(Color.BLUE)
    val fixedFrame1 = projectRule.fixture.addFileToProject("res/drawable-xxhdpi/fixed_01.png", "")
    val fixedFrame2 = projectRule.fixture.addFileToProject("res/drawable-xxhdpi/fixed_02.png", "")
    withContext(Dispatchers.EDT) {
      runWriteAction {
        fixedFrame1.virtualFile.setBinaryContent(redPng)
        fixedFrame2.virtualFile.setBinaryContent(bluePng)
        VfsUtil.saveText(
          invalidAnimFile.virtualFile,
          """
          <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true">
              <item android:drawable="@drawable/fixed_01" android:duration="200" />
              <item android:drawable="@drawable/fixed_02" android:duration="200" />
          </animation-list>
          """
            .trimIndent(),
        )
        PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()
      }
      sceneManager.model.notifyModified(ChangeType.EDIT)
      playButton.doClick()
      assertThat(toolbar.getPlayStatus()).isEqualTo(PlayStatus.PLAY)
    }

    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x000000FF &&
        withContext(Dispatchers.EDT) { toolbar.getMaxTimeMs() == 400L && toolbar.getPlayStatus() == PlayStatus.COMPLETE }
    }
  }

  @Test
  fun testAnimatedSelectorSwitchingBetweenAnimationListTransitions() = runBlocking {
    val redPng = createSolidPng(Color.RED)
    val bluePng = createSolidPng(Color.BLUE)
    val greenPng = createSolidPng(Color.GREEN)
    val fRed = projectRule.fixture.addFileToProject("res/drawable-xxhdpi/sel_red.png", "")
    val fBlue = projectRule.fixture.addFileToProject("res/drawable-xxhdpi/sel_blue.png", "")
    val fGreen = projectRule.fixture.addFileToProject("res/drawable-xxhdpi/sel_green.png", "")
    withContext(Dispatchers.EDT) {
      runWriteAction {
        fRed.virtualFile.setBinaryContent(redPng)
        fBlue.virtualFile.setBinaryContent(bluePng)
        fGreen.virtualFile.setBinaryContent(greenPng)
      }
    }
    val selectorFile =
      projectRule.fixture.addFileToProject(
        "res/drawable/two_list_selector.xml",
        // language=XML
        """
        <animated-selector xmlns:android="http://schemas.android.com/apk/res/android">
            <item android:id="@+id/state_a" android:drawable="@drawable/sel_red" android:state_selected="false" />
            <item android:id="@+id/state_b" android:drawable="@drawable/sel_green" android:state_selected="true" />
            <transition android:fromId="@id/state_a" android:toId="@id/state_b">
                <animation-list android:oneshot="true">
                    <item android:drawable="@drawable/sel_red" android:duration="150" />
                    <item android:drawable="@drawable/sel_blue" android:duration="150" />
                </animation-list>
            </transition>
            <transition android:fromId="@id/state_b" android:toId="@id/state_a">
                <animation-list android:oneshot="false">
                    <item android:drawable="@drawable/sel_blue" android:duration="250" />
                    <item android:drawable="@drawable/sel_green" android:duration="250" />
                </animation-list>
            </transition>
        </animated-selector>
        """
          .trimIndent(),
      )

    val (editor, _, sceneManager, toolbar) =
      openAndAwaitPreview(
        selectorFile.virtualFile,
        switchToDesign = false,
        waitForRender = true,
        fileType = AnimatedStateListFileType,
      )
    val comboBox = withContext(Dispatchers.EDT) { TreeWalker(toolbar).descendants().filterIsInstance<ComboBox<*>>().first() }
    val playButton =
      withContext(Dispatchers.EDT) { TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" } }

    withContext(Dispatchers.EDT) { comboBox.selectedItem = "state_a to state_b" }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getMaxTimeMs() == 300L && !toolbar.isLooping() }
    }

    // Switch directly to the second <animation-list> transition and click Play immediately before invokeLater / re-inflation completes
    withContext(Dispatchers.EDT) {
      comboBox.selectedItem = "state_b to state_a"
      assertThat(toolbar.getMaxTimeMs()).isEqualTo(0L)
      assertThat(toolbar.isLooping()).isTrue()
      playButton.doClick()
    }

    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x0000FF00 &&
        withContext(Dispatchers.EDT) {
          toolbar.getMaxTimeMs() == 500L && toolbar.isLooping() && toolbar.getPlayStatus() == PlayStatus.PLAY
        }
    }

    withContext(Dispatchers.EDT) {
      sceneManager.sceneRenderConfiguration.elapsedFrameTimeMs = 250L
      (toolbar as AnimatedSelectorToolbar).setNoTransition()
      assertThat(sceneManager.sceneRenderConfiguration.elapsedFrameTimeMs).isEqualTo(0L)
      assertThat(toolbar.getMaxTimeMs()).isEqualTo(-1L)
      Disposer.dispose(editor)
    }
  }

  @Test
  fun testNonPlayingFrameResyncedAndCompleteStoppedAcrossReinflation() = runBlocking {
    val animFile = createTwoPngAnimFile(durationMs = 300, oneShot = true)
    val (_, _, sceneManager, toolbar) = openAndAwaitPreview(animFile.virtualFile, switchToDesign = false, waitForRender = true)

    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getMaxTimeMs() == 600L && !toolbar.isLooping() }
    }

    // Scrub to frame 2 (blue) at 450ms while stopped, then shorten the XML duration to 100ms/frame (200ms total)
    val timeSlider =
      withContext(Dispatchers.EDT) {
        TreeWalker(toolbar).descendants().filterIsInstance<JSlider>().first { it.maximum == 100 }
      }
    withContext(Dispatchers.EDT) { timeSlider.value = 75 }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x000000FF
    }

    withContext(Dispatchers.EDT) {
      runWriteAction {
        VfsUtil.saveText(
          animFile.virtualFile,
          """
          <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true">
              <item android:drawable="@drawable/cat_couch_01" android:duration="100" />
              <item android:drawable="@drawable/cat_couch_02" android:duration="100" />
          </animation-list>
          """
            .trimIndent(),
        )
        PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()
      }
      sceneManager.model.notifyModified(ChangeType.EDIT)
      assertThat(toolbar.getMaxTimeMs()).isEqualTo(0L)
      assertThat(toolbar.isLooping()).isTrue()
    }

    // Re-inflation must clamp frameMs to 200ms and re-apply it to the new AnimationDrawable so frame 2 (blue) renders
    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x000000FF &&
        withContext(Dispatchers.EDT) { toolbar.getMaxTimeMs() == 200L && toolbar.getFrameMs() == 200L }
    }

    // Play through to PlayStatus.COMPLETE at frameMs == 200ms, then edit to an empty <animation-list>
    withContext(Dispatchers.EDT) {
      toolbar.setFrameMs(0L)
      TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" }.doClick()
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.COMPLETE }
    }

    withContext(Dispatchers.EDT) {
      runWriteAction {
        VfsUtil.saveText(
          animFile.virtualFile,
          """<animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true" />""",
        )
        PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()
      }
      sceneManager.model.notifyModified(ChangeType.EDIT)
      assertThat(toolbar.getMaxTimeMs()).isEqualTo(0L)
      assertThat(toolbar.isLooping()).isTrue()
    }

    // A 0ms re-inflation while in PlayStatus.COMPLETE must call stop() so Play is re-enabled and frameMs resets to 0
    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      withContext(Dispatchers.EDT) {
        toolbar.getMaxTimeMs() == 0L && toolbar.getPlayStatus() == PlayStatus.STOP && toolbar.getFrameMs() == 0L
      }
    }

    // Also verify PlayStatus.COMPLETE -> failed inflation stops cleanly via stopMissingAnimationOnEdt
    withContext(Dispatchers.EDT) {
      runWriteAction {
        VfsUtil.saveText(
          animFile.virtualFile,
          """
          <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true">
              <item android:drawable="@drawable/cat_couch_01" android:duration="100" />
              <item android:drawable="@drawable/cat_couch_02" android:duration="100" />
          </animation-list>
          """
            .trimIndent(),
        )
        PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()
      }
      sceneManager.model.notifyModified(ChangeType.EDIT)
      assertThat(toolbar.getMaxTimeMs()).isEqualTo(0L)
      assertThat(toolbar.isLooping()).isTrue()
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getMaxTimeMs() == 200L }
    }
    withContext(Dispatchers.EDT) {
      TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" }.doClick()
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.COMPLETE }
    }

    // Extending duration while in PlayStatus.COMPLETE must exit COMPLETE to PAUSE so Play is re-enabled at the preserved frameMs
    withContext(Dispatchers.EDT) {
      runWriteAction {
        VfsUtil.saveText(
          animFile.virtualFile,
          """
          <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true">
              <item android:drawable="@drawable/cat_couch_01" android:duration="250" />
              <item android:drawable="@drawable/cat_couch_02" android:duration="250" />
          </animation-list>
          """
            .trimIndent(),
        )
        PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()
      }
      sceneManager.model.notifyModified(ChangeType.EDIT)
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      withContext(Dispatchers.EDT) {
        val playButton = TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" }
        toolbar.getMaxTimeMs() == 500L &&
          toolbar.getFrameMs() == 200L &&
          toolbar.getPlayStatus() == PlayStatus.PAUSE &&
          playButton.isEnabled &&
          playButton.isVisible
      }
    }
    withContext(Dispatchers.EDT) {
      TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" }.doClick()
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.COMPLETE }
    }

    withContext(Dispatchers.EDT) {
      runWriteAction {
        VfsUtil.saveText(
          animFile.virtualFile,
          """
          <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true">
              <item android:duration="100" />
          </animation-list>
          """
            .trimIndent(),
        )
        PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()
      }
      sceneManager.model.notifyModified(ChangeType.EDIT)
      assertThat(toolbar.getMaxTimeMs()).isEqualTo(0L)
      assertThat(toolbar.isLooping()).isTrue()
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      withContext(Dispatchers.EDT) {
        toolbar.getMaxTimeMs() == 0L && toolbar.getPlayStatus() == PlayStatus.STOP && toolbar.getFrameMs() == 0L
      }
    }

    // Also verify PlayStatus.COMPLETE -> true inflation failure (where modelDerivedDataChanged does not fire) stops cleanly
    withContext(Dispatchers.EDT) {
      runWriteAction {
        VfsUtil.saveText(
          animFile.virtualFile,
          """
          <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true">
              <item android:drawable="@drawable/cat_couch_01" android:duration="100" />
              <item android:drawable="@drawable/cat_couch_02" android:duration="100" />
          </animation-list>
          """
            .trimIndent(),
        )
        PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()
      }
      sceneManager.model.notifyModified(ChangeType.EDIT)
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getMaxTimeMs() == 200L }
    }
    withContext(Dispatchers.EDT) {
      TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" }.doClick()
    }
    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getPlayStatus() == PlayStatus.COMPLETE }
    }

    try {
      sceneManager.sceneRenderConfiguration.setRenderTaskBuilderWrapperForTest {
        throw RuntimeException("Simulated inflation failure")
      }
      withContext(Dispatchers.EDT) {
        sceneManager.sceneRenderConfiguration.needsInflation.set(true)
        sceneManager.model.notifyModified(ChangeType.EDIT)
        assertThat(toolbar.getMaxTimeMs()).isEqualTo(0L)
        assertThat(toolbar.isLooping()).isTrue()
      }
      delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
        sceneManager.isRenderSessionUnavailable() &&
          withContext(Dispatchers.EDT) {
            toolbar.getMaxTimeMs() == 0L && toolbar.getPlayStatus() == PlayStatus.STOP && toolbar.getFrameMs() == 0L
          }
      }
    } finally {
      sceneManager.sceneRenderConfiguration.setRenderTaskBuilderWrapperForTest { it }
    }
  }

  @Test
  fun testStandaloneAnimationListInPlaceEditResetsMetadataDuringReinflation() = runBlocking {
    val animFile = createTwoPngAnimFile(durationMs = 10, oneShot = true)
    val (_, _, sceneManager, toolbar) = openAndAwaitPreview(animFile.virtualFile, switchToDesign = false, waitForRender = true)

    delayUntilCondition(delayPerIterationMs = 50, timeout = 5.seconds) {
      withContext(Dispatchers.EDT) { toolbar.getMaxTimeMs() == 20L && !toolbar.isLooping() }
    }

    // Editing a short one-shot <animation-list> and immediately clicking Play while re-inflation is pending must reset
    // maxTimeMs/isLooping and poll at 0L rather than completing against the stale 20ms duration.
    withContext(Dispatchers.EDT) {
      runWriteAction {
        VfsUtil.saveText(
          animFile.virtualFile,
          """
          <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="false">
              <item android:drawable="@drawable/cat_couch_01" android:duration="200" />
              <item android:drawable="@drawable/cat_couch_02" android:duration="200" />
          </animation-list>
          """
            .trimIndent(),
        )
        PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()
      }
      sceneManager.model.notifyModified(ChangeType.EDIT)
      assertThat(toolbar.getMaxTimeMs()).isEqualTo(0L)
      assertThat(toolbar.isLooping()).isTrue()
      TreeWalker(toolbar).descendants().filterIsInstance<JButton>().first { it.name == "Play" }.doClick()
      assertThat(toolbar.getPlayStatus()).isEqualTo(PlayStatus.PLAY)
    }

    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      val image = sceneManager.copyRenderedImage() ?: return@delayUntilCondition false
      (centerRgb(image) and 0x00FFFFFF) == 0x000000FF &&
        withContext(Dispatchers.EDT) {
          toolbar.getMaxTimeMs() == 400L &&
            toolbar.isLooping() &&
            toolbar.getPlayStatus() == PlayStatus.PLAY &&
            toolbar.getFrameMs() >= 200L
        }
    }

    // Editing while actively playing at frameMs >= 200ms to a shorter 100ms one-shot must reset frameMs to 0
    // instead of clamping into immediate COMPLETE.
    withContext(Dispatchers.EDT) {
      runWriteAction {
        VfsUtil.saveText(
          animFile.virtualFile,
          """
          <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="true">
              <item android:drawable="@drawable/cat_couch_01" android:duration="50" />
              <item android:drawable="@drawable/cat_couch_02" android:duration="50" />
          </animation-list>
          """
            .trimIndent(),
        )
        PsiDocumentManager.getInstance(projectRule.project).commitAllDocuments()
      }
      sceneManager.model.notifyModified(ChangeType.EDIT)
      assertThat(toolbar.getMaxTimeMs()).isEqualTo(0L)
      assertThat(toolbar.getFrameMs()).isEqualTo(0L)
      assertThat(toolbar.getPlayStatus()).isEqualTo(PlayStatus.PLAY)
    }

    delayUntilCondition(delayPerIterationMs = 50, timeout = 15.seconds) {
      withContext(Dispatchers.EDT) {
        toolbar.getMaxTimeMs() == 100L && !toolbar.isLooping() && toolbar.getPlayStatus() == PlayStatus.COMPLETE
      }
    }
  }

  private data class OpenedPreview(
    val editor: DesignFilesPreviewEditor,
    val fakeUi: FakeUi,
    val sceneManager: LayoutlibSceneManager,
    val toolbar: AnimationToolbar,
  )

  private suspend fun openAndAwaitPreview(
    vFile: VirtualFile,
    switchToDesign: Boolean,
    waitForRender: Boolean,
    fileType: DesignerEditorFileType = AnimationListFileType,
    onToolbarReadyOnEdt: ((AnimationToolbar) -> Unit)? = null,
  ): OpenedPreview {
    assertThat(provider.accept(projectRule.project, vFile)).isTrue()
    val editor =
      withContext(Dispatchers.EDT) {
        provider.createDesignEditor(projectRule.project, vFile, fileType).also {
          Disposer.register(testDisposable, it)
          it.component.activate()
        }
      }
    val fakeUi =
      withContext(Dispatchers.EDT) {
        editor.component.setSize(800, 600)
        FakeUi(editor.component, testDisposable).apply { layoutAndDispatchEvents() }
      }
    if (switchToDesign) {
      withContext(Dispatchers.EDT) {
        editor.component.setState(DesignerEditorPanel.State.FULL)
        fakeUi.layoutAndDispatchEvents()
      }
    }
    var sceneManager: LayoutlibSceneManager? = null
    var toolbar: AnimationToolbar? = null
    var readyCallbackInvoked = false
    delayUntilCondition(delayPerIterationMs = 20, timeout = 15.seconds) {
      val designPanel = editor.component
      val (manager, foundToolbar) =
        withContext(Dispatchers.EDT) {
          fakeUi.layoutAndDispatchEvents()
          val currentManager = designPanel.surface.sceneManagers.firstOrNull() as? LayoutlibSceneManager
          val currentToolbar = TreeWalker(designPanel).descendants().filterIsInstance<AnimationToolbar>().firstOrNull()
          if (!readyCallbackInvoked && currentManager != null && currentToolbar != null && !waitForRender) {
            readyCallbackInvoked = true
            onToolbarReadyOnEdt?.invoke(currentToolbar)
          }
          currentManager to currentToolbar
        }
      sceneManager = manager
      toolbar = foundToolbar
      manager != null && foundToolbar != null && (!waitForRender || manager.copyRenderedImage() != null)
    }
    return OpenedPreview(editor, fakeUi, sceneManager!!, toolbar!!)
  }

  private fun LayoutlibSceneManager.copyRenderedImage(): BufferedImage? {
    var copied: BufferedImage? = null
    renderResult?.renderedImage?.runWithDisposeLock {
      if (isValid) {
        copied = copy
      }
    }
    return copied
  }

  private suspend fun createTwoPngAnimFile(durationMs: Int, oneShot: Boolean): PsiFile {
    val redPng = createSolidPng(Color.RED)
    val bluePng = createSolidPng(Color.BLUE)
    val frame1 = projectRule.fixture.addFileToProject("res/drawable-xxhdpi/cat_couch_01.png", "")
    val frame2 = projectRule.fixture.addFileToProject("res/drawable-xxhdpi/cat_couch_02.png", "")
    withContext(Dispatchers.EDT) {
      runWriteAction {
        frame1.virtualFile.setBinaryContent(redPng)
        frame2.virtualFile.setBinaryContent(bluePng)
      }
    }
    return projectRule.fixture.addFileToProject(
      "res/drawable/cat_couch.xml",
      // language=XML
      """
      <animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="$oneShot">
          <item android:drawable="@drawable/cat_couch_01" android:duration="$durationMs" />
          <item android:drawable="@drawable/cat_couch_02" android:duration="$durationMs" />
      </animation-list>
      """
        .trimIndent(),
    )
  }

  private fun createSolidPng(color: Color): ByteArray {
    val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      g.color = color
      g.fillRect(0, 0, 64, 64)
    } finally {
      g.dispose()
    }
    return ByteArrayOutputStream().also { ImageIO.write(image, "PNG", it) }.toByteArray()
  }

  private fun centerRgb(image: BufferedImage): Int = image.getRGB(image.width / 2, image.height / 2)
}
