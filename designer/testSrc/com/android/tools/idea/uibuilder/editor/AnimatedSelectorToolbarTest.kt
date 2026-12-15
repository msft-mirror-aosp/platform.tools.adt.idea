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

import com.android.SdkConstants
import com.android.tools.adtui.TreeWalker
import com.android.tools.idea.configurations.ConfigurationManager
import com.android.tools.idea.rendering.AndroidBuildTargetReference
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.loadNewFile
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndGet
import org.intellij.lang.annotations.Language
import org.jetbrains.android.facet.AndroidFacet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.mock

class AnimatedSelectorToolbarTest {

  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  @Language("XML")
  private val animatedSelectorContent =
    """
    <animated-selector xmlns:android="http://schemas.android.com/apk/res/android">
        <item android:id="@+id/state_off" android:drawable="@drawable/ic_off" android:state_selected="false" />
        <item android:id="@+id/state_on" android:drawable="@drawable/ic_on" android:state_selected="true" />
        <transition
            android:fromId="@id/state_off"
            android:toId="@id/state_on">
            <animated-vector android:drawable="@drawable/ic_off">
                <target
                    android:name="path"
                    android:animation="@anim/rotation" />
            </animated-vector>
        </transition>
        <transition
            android:fromId="@id/state_on"
            android:toId="@id/state_off">
            <animation-list android:oneshot="true">
                <item android:drawable="@drawable/ic_on" android:duration="100" />
                <item android:drawable="@drawable/ic_off" android:duration="100" />
            </animation-list>
        </transition>
    </animated-selector>
    """
      .trimIndent()

  @Test
  fun testAnimatedSelectorModelAndToolbarOnEdt() {
    val file = projectRule.fixture.loadNewFile("res/drawable/my_selector.xml", animatedSelectorContent)
    val virtualFile = file.virtualFile
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val buildTarget = AndroidBuildTargetReference.gradleOnly(facet)
    val config = ConfigurationManager.getOrCreateInstance(projectRule.module).getConfiguration(virtualFile)

    val model =
      WriteCommandAction.runWriteCommandAction(
        projectRule.project,
        Computable {
          AnimatedSelectorModel(
            virtualFile,
            projectRule.testRootDisposable,
            projectRule.project,
            buildTarget,
            {},
            config,
          )
        },
      )

    val options = model.getPreviewOption()
    assertEquals(setOf("Select Transition...", "state_off to state_on", "state_on to state_off"), options)
    assertEquals(SdkConstants.TAG_ANIMATED_VECTOR, model.getPreviewOptionTagName("state_off to state_on"))
    assertEquals(SdkConstants.TAG_ANIMATION_LIST, model.getPreviewOptionTagName("state_on to state_off"))

    val toolbar = runInEdtAndGet {
      AnimatedSelectorToolbar.createToolbar(
        projectRule.testRootDisposable,
        model,
        mock(),
        16L,
        0L,
      )
    }

    // Changing preview option on EDT should succeed without requiring read action
    runInEdtAndGet {
      val comboBox = TreeWalker(toolbar).descendants().filterIsInstance<ComboBox<*>>().firstOrNull()
      assertNotNull(comboBox)
      comboBox!!.selectedItem = "state_off to state_on"
      assertEquals("state_off to state_on", comboBox.selectedItem)
      assertTrue(toolbar.isTransitionSelected())
      assertEquals(-1L, toolbar.getMaxTimeMs())

      comboBox.selectedItem = "state_on to state_off"
      assertEquals("state_on to state_off", comboBox.selectedItem)
      assertTrue(toolbar.isTransitionSelected())
      assertEquals(0L, toolbar.getMaxTimeMs())

      toolbar.setNoTransition()
      assertEquals("Select Transition...", comboBox.selectedItem)
      assertEquals(-1L, toolbar.getMaxTimeMs())
    }
  }

  @Test
  fun testSwitchingBetweenAnimationListTransitionsResetsMetadataAndCache() {
    @Language("XML")
    val twoAnimationListSelectorContent =
      """
      <animated-selector xmlns:android="http://schemas.android.com/apk/res/android">
          <item android:id="@+id/state_a" android:drawable="@drawable/ic_a" android:state_selected="false" />
          <item android:id="@+id/state_b" android:drawable="@drawable/ic_b" android:state_selected="true" />
          <transition
              android:fromId="@id/state_a"
              android:toId="@id/state_b">
              <animation-list android:oneshot="true">
                  <item android:drawable="@drawable/ic_a" android:duration="100" />
                  <item android:drawable="@drawable/ic_b" android:duration="100" />
              </animation-list>
          </transition>
          <transition
              android:fromId="@id/state_b"
              android:toId="@id/state_a">
              <animation-list android:oneshot="false">
                  <item android:drawable="@drawable/ic_b" android:duration="250" />
                  <item android:drawable="@drawable/ic_a" android:duration="250" />
              </animation-list>
          </transition>
      </animated-selector>
      """
        .trimIndent()

    val file = projectRule.fixture.loadNewFile("res/drawable/two_anim_lists.xml", twoAnimationListSelectorContent)
    val virtualFile = file.virtualFile
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val buildTarget = AndroidBuildTargetReference.gradleOnly(facet)
    val config = ConfigurationManager.getOrCreateInstance(projectRule.module).getConfiguration(virtualFile)

    val model =
      WriteCommandAction.runWriteCommandAction(
        projectRule.project,
        Computable {
          AnimatedSelectorModel(
            virtualFile,
            projectRule.testRootDisposable,
            projectRule.project,
            buildTarget,
            {},
            config,
          )
        },
      )

    val listener = mock<AnimationListener>()
    val toolbar = runInEdtAndGet {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      AnimatedSelectorToolbar.createToolbar(
        projectRule.testRootDisposable,
        model,
        listener,
        16L,
        0L,
      )
    }

    assertFalse(model.hasPendingOptionWrite())
    val beforeUnlockPendingStates = mutableListOf<Boolean>()
    val beforeUnlockWriteAccess = mutableListOf<Boolean>()
    val afterWritePendingStates = mutableListOf<Boolean>()
    val writtenTempContents = mutableListOf<String>()
    model.setOptionWriteListener(
      onBeforeUnlock = {
        beforeUnlockPendingStates.add(model.hasPendingOptionWrite())
        beforeUnlockWriteAccess.add(ApplicationManager.getApplication().isWriteAccessAllowed)
      }
    ) {
      afterWritePendingStates.add(model.hasPendingOptionWrite())
      writtenTempContents.add(VfsUtilCore.loadText(model.getNlModel().virtualFile))
    }

    runInEdtAndGet {
      val comboBox = TreeWalker(toolbar).descendants().filterIsInstance<ComboBox<*>>().firstOrNull()
      assertNotNull(comboBox)

      comboBox!!.selectedItem = "state_a to state_b"
      assertEquals(0L, toolbar.getMaxTimeMs())
      assertTrue(toolbar.isLooping())
      assertTrue(model.hasPendingOptionWrite())
      assertEquals(SdkConstants.TAG_ANIMATION_LIST, model.getCurrentPreviewOptionTagName())
      Mockito.verify(listener, Mockito.times(1)).onTransitionChanged()

      // Simulate synced metadata for the first <animation-list> transition
      toolbar.setMaxTimeMs(200L)
      toolbar.setLooping(false)

      // Re-selecting the same transition must keep existing synced metadata intact
      comboBox.selectedItem = "state_a to state_b"
      assertEquals(200L, toolbar.getMaxTimeMs())
      assertFalse(toolbar.isLooping())
      Mockito.verify(listener, Mockito.times(1)).onTransitionChanged()

      // Switching directly to a second <animation-list> transition before invokeLater flushes must reset metadata and coalesce writes
      comboBox.selectedItem = "state_b to state_a"
      assertEquals(0L, toolbar.getMaxTimeMs())
      assertTrue(toolbar.isLooping())
      assertTrue(model.hasPendingOptionWrite())
      Mockito.verify(listener, Mockito.times(2)).onTransitionChanged()
    }

    runInEdtAndGet { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
    assertFalse(model.hasPendingOptionWrite())
    assertEquals(listOf(true), beforeUnlockPendingStates)
    assertEquals(listOf(false), beforeUnlockWriteAccess)
    assertEquals(listOf(false), afterWritePendingStates)
    assertEquals(1, writtenTempContents.size)
    assertTrue(writtenTempContents.single().contains("android:duration=\"250\""))
  }

  @Test
  fun testMissingOptionReturnsFalseAndEditingSelectedTransitionUpdatesTempFileAndToolbar() {
    val file = projectRule.fixture.loadNewFile("res/drawable/editable_selector.xml", animatedSelectorContent)
    val virtualFile = file.virtualFile
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val buildTarget = AndroidBuildTargetReference.gradleOnly(facet)
    val config = ConfigurationManager.getOrCreateInstance(projectRule.module).getConfiguration(virtualFile)

    val model =
      WriteCommandAction.runWriteCommandAction(
        projectRule.project,
        Computable {
          AnimatedSelectorModel(
            virtualFile,
            projectRule.testRootDisposable,
            projectRule.project,
            buildTarget,
            {},
            config,
          )
        },
      )

    val listener = mock<AnimationListener>()
    val toolbar = runInEdtAndGet {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      AnimatedSelectorToolbar.createToolbar(projectRule.testRootDisposable, model, listener, 16L, 0L)
    }

    // Missing option must return false without scheduling a write
    assertFalse(model.setPreviewOption("nonexistent to transition"))
    assertFalse(model.hasPendingOptionWrite())

    // Select the <animated-vector> transition first
    runInEdtAndGet {
      val comboBox = TreeWalker(toolbar).descendants().filterIsInstance<ComboBox<*>>().first()
      comboBox.selectedItem = "state_off to state_on"
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertEquals(-1L, toolbar.getMaxTimeMs())
      assertEquals(SdkConstants.TAG_ANIMATED_VECTOR, model.getCurrentPreviewOptionTagName())
    }

    val writtenTempContents = mutableListOf<String>()
    model.setOptionWriteListener { writtenTempContents.add(VfsUtilCore.loadText(model.getNlModel().virtualFile)) }

    // Editing the selected transition from <animated-vector> to <animation-list> must rewrite tempModelFile and show the slider
    runInEdtAndGet {
      runWriteAction {
        val document = FileDocumentManager.getInstance().getDocument(virtualFile)!!
        document.setText(
          """
          <animated-selector xmlns:android="http://schemas.android.com/apk/res/android">
              <item android:id="@+id/state_off" android:drawable="@drawable/ic_off" android:state_selected="false" />
              <item android:id="@+id/state_on" android:drawable="@drawable/ic_on" android:state_selected="true" />
              <transition android:fromId="@id/state_off" android:toId="@id/state_on">
                  <animation-list android:oneshot="true">
                      <item android:drawable="@drawable/ic_off" android:duration="120" />
                      <item android:drawable="@drawable/ic_on" android:duration="120" />
                  </animation-list>
              </transition>
          </animated-selector>
          """
            .trimIndent()
        )
        PsiDocumentManager.getInstance(projectRule.project).commitDocument(document)
        FileDocumentManager.getInstance().saveDocument(document)
      }
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertEquals(SdkConstants.TAG_ANIMATION_LIST, model.getCurrentPreviewOptionTagName())
      assertEquals(0L, toolbar.getMaxTimeMs())
      assertTrue(writtenTempContents.last().contains("android:duration=\"120\""))
      assertTrue(toolbar.isFrameControlEnabledForTest)

      // In-place XML edits of an active <animation-list> must reset stale duration/looping metadata and stop playback
      toolbar.setMaxTimeMs(240L)
      toolbar.setLooping(false)
      toolbar.play()
      runWriteAction {
        val document = FileDocumentManager.getInstance().getDocument(virtualFile)!!
        document.setText(
          """
          <animated-selector xmlns:android="http://schemas.android.com/apk/res/android">
              <item android:id="@+id/state_off" android:drawable="@drawable/ic_off" android:state_selected="false" />
              <item android:id="@+id/state_on" android:drawable="@drawable/ic_on" android:state_selected="true" />
              <transition android:fromId="@id/state_off" android:toId="@id/state_on">
                  <animation-list android:oneshot="false">
                      <item android:drawable="@drawable/ic_off" android:duration="200" />
                      <item android:drawable="@drawable/ic_on" android:duration="200" />
                  </animation-list>
              </transition>
          </animated-selector>
          """
            .trimIndent()
        )
        PsiDocumentManager.getInstance(projectRule.project).commitDocument(document)
        FileDocumentManager.getInstance().saveDocument(document)
      }
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertEquals(0L, toolbar.getMaxTimeMs())
      assertTrue(toolbar.isLooping())
      assertEquals(PlayStatus.STOP, toolbar.getPlayStatus())
      assertTrue(toolbar.isFrameControlEnabledForTest)

      // Selecting a transition that was removed from XML must return false and preserve the active <animation-list> state
      assertFalse(model.setPreviewOption("state_on to state_off"))
      assertFalse(model.hasPendingOptionWrite())
      assertEquals(SdkConstants.TAG_ANIMATION_LIST, model.getCurrentPreviewOptionTagName())
      assertEquals(0L, toolbar.getMaxTimeMs())
    }
  }

  @Test
  fun testCoalescedContentsChangedPreservesTagChangeNotification() {
    val file = projectRule.fixture.loadNewFile("res/drawable/coalesced_selector.xml", animatedSelectorContent)
    val virtualFile = file.virtualFile
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    val buildTarget = AndroidBuildTargetReference.gradleOnly(facet)
    val config = ConfigurationManager.getOrCreateInstance(projectRule.module).getConfiguration(virtualFile)

    val model =
      WriteCommandAction.runWriteCommandAction(
        projectRule.project,
        Computable {
          AnimatedSelectorModel(
            virtualFile,
            projectRule.testRootDisposable,
            projectRule.project,
            buildTarget,
            {},
            config,
          )
        },
      )

    val toolbar = runInEdtAndGet {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      AnimatedSelectorToolbar.createToolbar(projectRule.testRootDisposable, model, mock(), 16L, 0L)
    }

    runInEdtAndGet {
      val comboBox = TreeWalker(toolbar).descendants().filterIsInstance<ComboBox<*>>().first()
      comboBox.selectedItem = "state_off to state_on"
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertEquals(-1L, toolbar.getMaxTimeMs())
    }

    val writtenTempContents = mutableListOf<String>()
    model.setOptionWriteListener { writtenTempContents.add(VfsUtilCore.loadText(model.getNlModel().virtualFile)) }

    // Two edits before invokeLater flushes: <animated-vector> -> <animation-list>, then an attribute edit in <animation-list>
    runInEdtAndGet {
      runWriteAction {
        val document = FileDocumentManager.getInstance().getDocument(virtualFile)!!
        val documentManager = PsiDocumentManager.getInstance(projectRule.project)
        val fileDocManager = FileDocumentManager.getInstance()
        document.setText(
          """
          <animated-selector xmlns:android="http://schemas.android.com/apk/res/android">
              <item android:id="@+id/state_off" android:drawable="@drawable/ic_off" android:state_selected="false" />
              <item android:id="@+id/state_on" android:drawable="@drawable/ic_on" android:state_selected="true" />
              <transition android:fromId="@id/state_off" android:toId="@id/state_on">
                  <animation-list android:oneshot="true">
                      <item android:drawable="@drawable/ic_off" android:duration="120" />
                  </animation-list>
              </transition>
          </animated-selector>
          """
            .trimIndent()
        )
        documentManager.commitDocument(document)
        fileDocManager.saveDocument(document)

        document.setText(
          """
          <animated-selector xmlns:android="http://schemas.android.com/apk/res/android">
              <item android:id="@+id/state_off" android:drawable="@drawable/ic_off" android:state_selected="false" />
              <item android:id="@+id/state_on" android:drawable="@drawable/ic_on" android:state_selected="true" />
              <transition android:fromId="@id/state_off" android:toId="@id/state_on">
                  <animation-list android:oneshot="true">
                      <item android:drawable="@drawable/ic_off" android:duration="350" />
                  </animation-list>
              </transition>
          </animated-selector>
          """
            .trimIndent()
        )
        documentManager.commitDocument(document)
        fileDocManager.saveDocument(document)
      }
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertEquals(0L, toolbar.getMaxTimeMs())
      assertEquals(1, writtenTempContents.size)
      assertTrue(writtenTempContents.single().contains("android:duration=\"350\""))
    }
  }
}
