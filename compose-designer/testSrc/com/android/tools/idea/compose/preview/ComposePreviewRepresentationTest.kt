/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.idea.compose.preview

import com.android.ide.common.rendering.api.Bridge
import com.android.ide.common.rendering.api.SessionParams.RenderingMode
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.android.sdklib.devices.Device
import com.android.sdklib.devices.Hardware
import com.android.sdklib.devices.Screen
import com.android.sdklib.devices.Software
import com.android.sdklib.devices.State
import com.android.testutils.delayUntilCondition
import com.android.testutils.waitForCondition
import com.android.tools.adtui.swing.findDescendant
import com.android.tools.analytics.AnalyticsSettings
import com.android.tools.configurations.ConfigurationListener
import com.android.tools.idea.common.error.DesignerCommonIssuePanel
import com.android.tools.idea.common.error.IssueProviderListener
import com.android.tools.idea.common.error.SharedIssuePanelProvider
import com.android.tools.idea.common.surface.DesignSurfaceZoomController
import com.android.tools.idea.common.surface.getDesignSurface
import com.android.tools.idea.compose.ComposeProjectRule
import com.android.tools.idea.compose.PsiComposePreviewElementInstance
import com.android.tools.idea.compose.preview.actions.ReRunUiCheckModeAction
import com.android.tools.idea.compose.preview.actions.UiCheckReopenTabAction
import com.android.tools.idea.compose.preview.animation.ComposeAnimationSubscriber
import com.android.tools.idea.compose.preview.resize.ResizePanel
import com.android.tools.idea.compose.preview.util.previewElement
import com.android.tools.idea.concurrency.FlowableCollection
import com.android.tools.idea.concurrency.asCollection
import com.android.tools.idea.concurrency.awaitStatus
import com.android.tools.idea.concurrency.coroutineScope
import com.android.tools.idea.editors.build.RenderingBuildStatus
import com.android.tools.idea.editors.fast.FastPreviewManager
import com.android.tools.idea.preview.PreviewInvalidationManager
import com.android.tools.idea.preview.PreviewRefreshManager
import com.android.tools.idea.preview.RenderQualityManager
import com.android.tools.idea.preview.actions.getPreviewManager
import com.android.tools.idea.preview.analytics.PreviewRefreshTracker
import com.android.tools.idea.preview.analytics.PreviewRefreshTrackerForTest
import com.android.tools.idea.preview.fast.FastPreviewSurface
import com.android.tools.idea.preview.flow.PreviewFlowManager
import com.android.tools.idea.preview.groups.PreviewGroupManager
import com.android.tools.idea.preview.modes.DEFAULT_LAYOUT_OPTION
import com.android.tools.idea.preview.modes.PreviewMode
import com.android.tools.idea.preview.modes.PreviewModeManager
import com.android.tools.idea.preview.modes.UI_CHECK_LAYOUT_OPTION
import com.android.tools.idea.preview.modes.UiCheckInstance
import com.android.tools.idea.preview.mvvm.PREVIEW_VIEW_MODEL_STATUS
import com.android.tools.idea.preview.uicheck.UiCheckModeFilter
import com.android.tools.idea.projectsystem.ProjectSystemBuildManager
import com.android.tools.idea.projectsystem.ProjectSystemService
import com.android.tools.idea.projectsystem.TestProjectSystem
import com.android.tools.idea.rendering.BuildTargetReference
import com.android.tools.idea.rendering.tokens.FakeBuildSystemFilePreviewServices
import com.android.tools.idea.run.configuration.execution.findElementByText
import com.android.tools.idea.testing.addFileToProjectAndInvalidate
import com.android.tools.idea.testing.ui.createFakeToolWindow
import com.android.tools.idea.uibuilder.editor.multirepresentation.TextEditorWithMultiRepresentationPreview
import com.android.tools.idea.uibuilder.editor.multirepresentation.sourcecode.SourceCodeEditorProvider
import com.android.tools.idea.uibuilder.options.NlOptionsConfigurable
import com.android.tools.idea.uibuilder.scene.LayoutlibSceneManager
import com.android.tools.idea.uibuilder.scene.RealTimeSessionClock
import com.android.tools.idea.uibuilder.scene.SteppingSessionClock
import com.android.tools.idea.uibuilder.surface.NlDesignSurface
import com.android.tools.idea.uibuilder.surface.NlSurfaceBuilder
import com.android.tools.idea.uibuilder.visual.visuallint.VisualLintRenderIssue
import com.android.tools.idea.uibuilder.visual.visuallint.VisualLintService
import com.android.tools.preview.PreviewDisplaySettings
import com.android.tools.preview.PreviewDisplaySettings.Background
import com.android.tools.rendering.RenderAsyncActionExecutor
import com.android.tools.rendering.RenderLogger
import com.android.tools.rendering.RenderTask
import com.android.tools.uicheck.UiCheckErrorType
import com.android.utils.HtmlBuilder
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.PreviewRefreshEvent
import com.intellij.analysis.problemsView.toolWindow.ProblemsView
import com.intellij.analysis.problemsView.toolWindow.ProblemsViewToolWindowUtils
import com.intellij.ide.DataManager
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.EdtNoGetDataProvider
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction
import com.intellij.openapi.diagnostic.LogLevel
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.assertInstanceOf
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.android.uipreview.AndroidEditorSettings
import org.jetbrains.android.uipreview.ModuleClassLoaderOverlays
import org.jetbrains.annotations.TestOnly
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.never
import org.mockito.Mockito.spy
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

/**
 * Utility method for tests that shows the string by splitting [background] into two separate components as it is defined in the `Preview`
 * annotation.
 */
@TestOnly
private fun PreviewDisplaySettings.asTestDisplayString(): String {
  val backgroundString =
    when (background) {
      is Background.Color -> "showBackground=true, backgroundColor=${(background as PreviewDisplaySettings.Background.Color).color}"
      is Background.Default -> "showBackground=true, backgroundColor=null"
      is Background.None -> "showBackground=false, backgroundColor=null"
      is Background.Image -> "" // Images are not represented as part of the annotation
    }
  return "PreviewDisplaySettings(name=$name, baseName=$baseName, parameterName=$parameterName, group=$group, showDecoration=$showDecoration, $backgroundString, displayPositioning=$displayPositioning, organizationGroup=$organizationGroup, organizationName=$organizationName)"
}

class ComposePreviewRepresentationTest {
  private val logger = Logger.getInstance(ComposePreviewRepresentationTest::class.java)

  @get:Rule val projectRule = ComposeProjectRule()

  private val project
    get() = projectRule.project

  private val fixture
    get() = projectRule.fixture

  private var composePreviewEssentialsModeEnabled: Boolean = false
    set(value) {
      if (field == value && AndroidEditorSettings.getInstance().globalState.isPreviewEssentialsModeEnabled == value) return
      runWriteActionAndWait {
        AndroidEditorSettings.getInstance().globalState.isPreviewEssentialsModeEnabled = value
        ApplicationManager.getApplication().messageBus.syncPublisher(NlOptionsConfigurable.Listener.TOPIC).onOptionsChanged()
      }
      field = value
    }

  @Before
  fun setup() {
    logger.setLevel(LogLevel.ALL)
    Logger.getInstance(ComposePreviewRepresentation::class.java).setLevel(LogLevel.ALL)
    Logger.getInstance(FastPreviewManager::class.java).setLevel(LogLevel.ALL)
    Logger.getInstance(RenderingBuildStatus::class.java).setLevel(LogLevel.ALL)
    logger.info("setup")
    val testProjectSystem = TestProjectSystem(project).apply { usesCompose = true }
    runInEdtAndWait { testProjectSystem.useInTests() }
    logger.info("setup complete")
    createFakeToolWindow(project, fixture.testRootDisposable, ProblemsView.ID).apply { isAvailable = false }
  }

  @After
  fun tearDown() {
    composePreviewEssentialsModeEnabled = false
  }

  @Test
  fun testUpdateVisibilityAndNotificationsCalledOnBuildFailureWithoutRender() = runComposePreviewRepresentationTest {
    val preview =
      ComposePreviewRepresentation(previewPsiFile) { _, _, _, provider, _, _ ->
        uiDataProvider = provider
        composeView = TestComposePreviewView(mainSurface)
        composeView
      }
    Disposer.register(fixture.testRootDisposable, preview)

    withContext(Dispatchers.Default) {
      preview.onActivate()
      delayWhileRefreshingOrDumb(preview)

      val countBefore = composeView.visibilityAndNotificationsCount
      buildSystemServices.simulateArtifactBuild(ProjectSystemBuildManager.BuildStatus.FAILED)

      waitForCondition(5.seconds) { composeView.visibilityAndNotificationsCount > countBefore }
    }
  }

  @Test
  fun testPreviewInitialization() = runComposePreviewRepresentationTest {
    val preview = createPreviewAndCompile()
    mainSurface.models.forEach { assertTrue(preview.navigationHandler.defaultNavigationMap.contains(it)) }

    // Animation should be disabled in Default and Focus modes
    mainSurface.sceneManagers.forEach { assertTrue(it.sceneRenderConfiguration.disableAnimation) }

    assertThat(preview.composePreviewFlowManager.availableGroupsFlow.value.map { it.displayName }).containsExactly("groupA")

    val status = preview.status()
    val debugStatus = preview.debugStatusForTesting()
    assertFalse(debugStatus.toString(), status.isOutOfDate)
    // Ensure the only warning message is the missing Android SDK message
    assertTrue(debugStatus.renderResult.flatMap { it.logger.messages }.none { !it.html.contains("No Android SDK found.") })
  }

  @Test
  fun testPreviewRefreshMetricsAreTracked() = runComposePreviewRepresentationTest {
    try {
      AnalyticsSettings.optedIn = true
      var refreshTrackerFailed = false
      var successEventCount = 0
      val refreshTracker = PreviewRefreshTrackerForTest {
        if (it.result != PreviewRefreshEvent.RefreshResult.SUCCESS || it.previewRendersList.isEmpty()) {
          return@PreviewRefreshTrackerForTest
        }
        try {
          assertTrue(it.hasInQueueTimeMillis())
          assertTrue(it.hasRefreshTimeMillis())
          assertTrue(it.hasType())
          assertTrue(it.hasResult())
          assertTrue(it.hasPreviewsCount())
          assertTrue(it.hasPreviewsToRefresh())
          assertTrue(it.previewRendersList.isNotEmpty())
          assertTrue(
            it.previewRendersList.all { render ->
              render.hasResult()
              render.hasRenderTimeMillis()
              render.hasRenderQuality()
              render.hasInflate()
            }
          )
          successEventCount++
        } catch (t: Throwable) {
          refreshTrackerFailed = true
        }
      }
      PreviewRefreshTracker.setInstanceForTest(mainSurface, refreshTracker)
      createPreviewAndCompile()

      waitForCondition(5.seconds) { successEventCount > 0 }
      assertFalse(refreshTrackerFailed)
    } finally {
      PreviewRefreshTracker.cleanAfterTesting(mainSurface)
      AnalyticsSettings.optedIn = false
    }
  }

  @Test
  fun testUiCheckMode() = runComposePreviewRepresentationTest {
    val originalScale = 0.6
    mainSurface.zoomController.setScale(originalScale)
    val preview = createPreviewAndCompile()
    assertInstanceOf<UiCheckModeFilter.Disabled<PsiComposePreviewElementInstance>>(preview.uiCheckFilterFlow.value)

    val previewElements = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }
    val uiCheckElement = previewElements.single { it.methodFqn == "TestKt.Preview1" }
    val problemsView = ProblemsView.getToolWindow(project)!!

    val contentManager =
      withContext(Dispatchers.EDT) {
        val contentManager = problemsView.contentManager
        ProblemsViewToolWindowUtils.addTab(project, SharedIssuePanelProvider(project))
        assertEquals(1, contentManager.contents.size)
        contentManager
      }

    // Start UI Check mode
    setModeAndWaitForRefresh(PreviewMode.UiCheck(UiCheckInstance(uiCheckElement, isWearPreview = false)))

    // Animation should be enabled in not Default and not Focus modes
    mainSurface.sceneManagers.forEach { assertFalse(it.sceneRenderConfiguration.disableAnimation) }

    assertInstanceOf<UiCheckModeFilter.Enabled<PsiComposePreviewElementInstance>>(preview.uiCheckFilterFlow.value)
    delayUntilCondition(250) { UI_CHECK_LAYOUT_OPTION == mainSurface.layoutManagerSwitcher?.currentLayoutOption?.value }

    assertThat(preview.composePreviewFlowManager.availableGroupsFlow.value.map { it.displayName })
      .containsExactly("Screen sizes", "Font scales", "System UI", "Light/Dark", "Colorblind filters")
      .inOrder()
    preview.renderedPreviewElementsInstancesFlowForTest().awaitStatus("Failed set uiCheckMode", 25.seconds) { it.asCollection().size > 2 }
    fun PsiComposePreviewElementInstance.print(): String {
      val configurationDeviceSpecText =
        configuration.deviceSpec.takeIf { str -> str.isNotBlank() && str != "Devices.DEFAULT" }?.let { "$it\n" } ?: ""
      return "${methodFqn}\n$configurationDeviceSpecText${displaySettings.asTestDisplayString()}\n"
    }
    assertEquals(
      """
      TestKt.Preview1
      spec:width=411dp,height=891dp
      PreviewDisplaySettings(name=Medium Phone - Preview1, baseName=Preview1, parameterName=Medium Phone, group=Screen sizes, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Screen sizes, organizationName=Screen sizes - Preview1)

      TestKt.Preview1
      spec:width=673dp,height=841dp
      PreviewDisplaySettings(name=Unfolded Foldable - Preview1, baseName=Preview1, parameterName=Unfolded Foldable, group=Screen sizes, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Screen sizes, organizationName=Screen sizes - Preview1)

      TestKt.Preview1
      spec:width=1280dp,height=800dp,dpi=240
      PreviewDisplaySettings(name=Medium Tablet - Preview1, baseName=Preview1, parameterName=Medium Tablet, group=Screen sizes, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Screen sizes, organizationName=Screen sizes - Preview1)

      TestKt.Preview1
      spec:width=1920dp,height=1080dp,dpi=160
      PreviewDisplaySettings(name=Desktop - Preview1, baseName=Preview1, parameterName=Desktop, group=Screen sizes, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Screen sizes, organizationName=Screen sizes - Preview1)

      TestKt.Preview1
      spec:parent=_device_class_phone,orientation=landscape
      PreviewDisplaySettings(name=Medium Phone-Landscape - Preview1, baseName=Preview1, parameterName=Medium Phone-Landscape, group=Screen sizes, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Screen sizes, organizationName=Screen sizes - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=85% - Preview1, baseName=Preview1, parameterName=85%, group=Font scales, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Font scales, organizationName=Font scales - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=100% - Preview1, baseName=Preview1, parameterName=100%, group=Font scales, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Font scales, organizationName=Font scales - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=115% - Preview1, baseName=Preview1, parameterName=115%, group=Font scales, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Font scales, organizationName=Font scales - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=130% - Preview1, baseName=Preview1, parameterName=130%, group=Font scales, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Font scales, organizationName=Font scales - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=180% - Preview1, baseName=Preview1, parameterName=180%, group=Font scales, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Font scales, organizationName=Font scales - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=200% - Preview1, baseName=Preview1, parameterName=200%, group=Font scales, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Font scales, organizationName=Font scales - Preview1)

      TestKt.Preview1
      spec:parent=_device_class_phone,navigation=buttons,cutout=corner
      PreviewDisplaySettings(name=3-button Navigation with Corner Cutout - Preview1, baseName=Preview1, parameterName=3-button Navigation with Corner Cutout, group=System UI, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1System UI, organizationName=System UI - Preview1)

      TestKt.Preview1
      spec:parent=_device_class_phone,navigation=gesture,cutout=tall
      PreviewDisplaySettings(name=Gesture Navigation with Tall Cutout - Preview1, baseName=Preview1, parameterName=Gesture Navigation with Tall Cutout, group=System UI, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1System UI, organizationName=System UI - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=Light - Preview1, baseName=Preview1, parameterName=Light, group=Light/Dark, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Light/Dark, organizationName=Light/Dark - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=Dark - Preview1, baseName=Preview1, parameterName=Dark, group=Light/Dark, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Light/Dark, organizationName=Light/Dark - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=Original - Preview1, baseName=Preview1, parameterName=Original, group=Colorblind filters, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Colorblind filters, organizationName=Colorblind filters - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=Protanopes - Preview1, baseName=Preview1, parameterName=Protanopes, group=Colorblind filters, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Colorblind filters, organizationName=Colorblind filters - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=Protanomaly - Preview1, baseName=Preview1, parameterName=Protanomaly, group=Colorblind filters, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Colorblind filters, organizationName=Colorblind filters - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=Deuteranopes - Preview1, baseName=Preview1, parameterName=Deuteranopes, group=Colorblind filters, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Colorblind filters, organizationName=Colorblind filters - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=Deuteranomaly - Preview1, baseName=Preview1, parameterName=Deuteranomaly, group=Colorblind filters, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Colorblind filters, organizationName=Colorblind filters - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=Tritanopes - Preview1, baseName=Preview1, parameterName=Tritanopes, group=Colorblind filters, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Colorblind filters, organizationName=Colorblind filters - Preview1)

      TestKt.Preview1
      PreviewDisplaySettings(name=Tritanomaly - Preview1, baseName=Preview1, parameterName=Tritanomaly, group=Colorblind filters, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1Colorblind filters, organizationName=Colorblind filters - Preview1)

      """
        .trimIndent(),
      preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection().joinToString("\n") { it.print() },
    )

    // Change the scale of the surface
    val scaleUpdate = originalScale + 0.5
    mainSurface.zoomController.setScale(scaleUpdate)

    // Check that the UI Check tab has been created
    assertEquals(2, contentManager.contents.size)
    assertEquals(uiCheckElement.instanceId, contentManager.selectedContent?.tabName)

    // Stop UI Check mode
    setModeAndWaitForRefresh(PreviewMode.Default())

    assertInstanceOf<UiCheckModeFilter.Disabled<PsiComposePreviewElementInstance>>(preview.uiCheckFilterFlow.value)
    delayUntilCondition(250) { DEFAULT_LAYOUT_OPTION == mainSurface.layoutManagerSwitcher?.currentLayoutOption?.value }

    // Check that the surface zoom stays unchanged when exiting UI check mode.
    assertEquals(scaleUpdate, mainSurface.zoomController.scale, 0.001)

    preview.renderedPreviewElementsInstancesFlowForTest().awaitStatus("Failed stop uiCheckMode", 25.seconds) { it.asCollection().size == 2 }
    assertEquals(
      """
      TestKt.Preview1
      PreviewDisplaySettings(name=Preview1, baseName=Preview1, parameterName=null, group=null, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview1, organizationName=Preview1)

      TestKt.Preview2
      PreviewDisplaySettings(name=preview2 - Preview2, baseName=Preview2, parameterName=preview2, group=groupA, showDecoration=false, showBackground=true, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview2, organizationName=Preview2)

      """
        .trimIndent(),
      preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection().joinToString("\n") { it.print() },
    )

    // Check that the UI Check tab is still present
    assertEquals(2, contentManager.contents.size)
    assertEquals(uiCheckElement.instanceId, contentManager.selectedContent?.tabName)

    // Restart UI Check mode on the same preview
    setModeAndWaitForRefresh(PreviewMode.UiCheck(UiCheckInstance(uiCheckElement, isWearPreview = false))) {
      UI_CHECK_LAYOUT_OPTION == mainSurface.layoutManagerSwitcher?.currentLayoutOption?.value
    }

    // Check that the UI Check tab is being reused
    assertEquals(2, contentManager.contents.size)
    assertEquals(uiCheckElement.instanceId, contentManager.selectedContent?.tabName)

    withContext(Dispatchers.EDT) { problemsView.show() }
    val reopenTabAction = UiCheckReopenTabAction(preview)
    // Check that UiCheckReopenTabAction is disabled when the UI Check tab is visible and selected
    run {
      val actionEvent = withContext(Dispatchers.EDT) { TestActionEvent.createTestEvent() }
      reopenTabAction.update(actionEvent)
      assertFalse(actionEvent.presentation.isEnabled)
    }

    // Check that UiCheckReopenTabAction is enabled when the UI Check tab is not selected
    contentManager.setSelectedContent(contentManager.getContent(0)!!)
    assertNotEquals(uiCheckElement.instanceId, contentManager.selectedContent?.tabName)
    run {
      val actionEvent = withContext(Dispatchers.EDT) { TestActionEvent.createTestEvent() }
      reopenTabAction.update(actionEvent)
      assertTrue(actionEvent.presentation.isEnabled)
    }

    // Check that performing UiCheckReopenTabAction selects the UI Check tab
    withContext(Dispatchers.EDT) {
      val actionEvent = TestActionEvent.createTestEvent()
      reopenTabAction.actionPerformed(actionEvent)
      assertEquals(uiCheckElement.instanceId, contentManager.selectedContent?.tabName)
    }

    // Check that UiCheckReopenTabAction is enabled when the UI Check tab has been closed
    withContext(Dispatchers.EDT) { ProblemsViewToolWindowUtils.removeTab(project, uiCheckElement.instanceId) }
    assertEquals(1, contentManager.contents.size)
    run {
      val actionEvent = withContext(Dispatchers.EDT) { TestActionEvent.createTestEvent() }
      reopenTabAction.update(actionEvent)
      assertTrue(actionEvent.presentation.isEnabled)
    }

    // Check that performing UiCheckReopenTabAction recreates the UI Check tab
    withContext(Dispatchers.EDT) {
      val actionEvent = TestActionEvent.createTestEvent()
      reopenTabAction.actionPerformed(actionEvent)
    }

    // We set the modality state here because we're removing and recreating the tab using the
    // APIs from ProblemsViewToolWindowUtils, which use invokeLater when creating the components.
    // By setting the modality state to the problems view component, we'll make sure the runnable
    // below will execute only after the component is ready.
    withContext(Dispatchers.EDT + ModalityState.stateForComponent(problemsView.component).asContextElement()) {
      assertEquals(2, contentManager.contents.size)
      assertEquals(uiCheckElement.instanceId, contentManager.selectedContent?.tabName)
    }

    setModeAndWaitForRefresh(PreviewMode.Default()) {
      DEFAULT_LAYOUT_OPTION == mainSurface.layoutManagerSwitcher?.currentLayoutOption?.value
    }
  }

  @Test
  fun testPreviewManagersShouldBeRegisteredInDataProvider() = runComposePreviewRepresentationTest {
    createPreviewAndCompile()
    val context =
      DataManager.getInstance()
        .customizeDataContext(DataContext.EMPTY_CONTEXT, EdtNoGetDataProvider { sink -> DataSink.uiDataSnapshot(sink, uiDataProvider) })

    assertNotNull(context.getData(PreviewModeManager.KEY))
    assertNotNull(context.getData(PreviewGroupManager.KEY))
    assertNotNull(context.getData(PreviewFlowManager.KEY))
    assertNotNull(context.getData(PREVIEW_VIEW_MODEL_STATUS))
    assertNotNull(context.getData(FastPreviewSurface.KEY))
    assertNotNull(context.getData(PreviewInvalidationManager.KEY))
  }

  @Test
  fun testExitingAnimationModeClearsComposeAnimationSubscriber() = runComposePreviewRepresentationTest {
    val composePreviewRepresentation = createPreviewAndCompile()
    assertThat(ComposeAnimationSubscriber.getHandlerForTests()).isNull()

    val previewElements = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }
    val animationElement = previewElements[1]

    composePreviewRepresentation.setMode(PreviewMode.AnimationInspection(animationElement))
    delayUntilCondition(200) { ComposeAnimationSubscriber.getHandlerForTests() != null }
    assertThat(ComposeAnimationSubscriber.getHandlerForTests()).isNotNull()
    composePreviewRepresentation.setMode(PreviewMode.Default())
    delayUntilCondition(200) { ComposeAnimationSubscriber.getHandlerForTests() == null }
    assertThat(ComposeAnimationSubscriber.getHandlerForTests()).isNull()
  }

  @Test
  fun testActivationDoesNotCleanOverlayClassLoader() =
    runBlocking(Dispatchers.Default) {
      val composeTest = runWriteActionAndWait {
        fixture.addFileToProjectAndInvalidate(
          "Test.kt",
          // language=kotlin
          """
          import androidx.compose.ui.tooling.preview.Preview
          import androidx.compose.runtime.Composable

          @Composable
          @Preview
          fun Preview1() {
          }
          """
            .trimIndent(),
        )
      }
      val mainSurface: NlDesignSurface = NlSurfaceBuilder.builder(fixture.project, fixture.testRootDisposable, false).build()
      val composeView = TestComposePreviewView(mainSurface)
      val previewRepresentation = ComposePreviewRepresentation(composeTest) { _, _, _, _, _, _ -> composeView }
      Disposer.register(fixture.testRootDisposable, previewRepresentation)
      Disposer.register(fixture.testRootDisposable, mainSurface)

      // Compile the project so that 'buildSucceeded' is called during build listener setup
      ProjectSystemService.getInstance(project).projectSystem.getBuildManager().compileProject()

      val job = launch {
        while (!previewRepresentation.hasBuildListenerSetupFinished()) {
          delay(500)
        }
      }

      val overlayClassLoader = ModuleClassLoaderOverlays.getInstance(BuildTargetReference.gradleOnly(fixture.module))
      assertTrue(overlayClassLoader.state.paths.isEmpty())
      overlayClassLoader.pushOverlayPath(Path.of("/tmp/test"))
      assertFalse(overlayClassLoader.state.paths.isEmpty())
      assertFalse(previewRepresentation.hasBuildListenerSetupFinished())
      previewRepresentation.onActivate()
      job.join()
      assertTrue(previewRepresentation.hasBuildListenerSetupFinished())
      assertFalse(overlayClassLoader.state.paths.isEmpty())
    }

  @Test
  fun testRerunUiCheckAction() {
    // Use the real FileEditorManager
    project.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true)
    project.replaceService(
      FileEditorManager::class.java,
      FileEditorManagerImpl(project, project.coroutineScope),
      projectRule.fixture.testRootDisposable,
    )
    HeadlessDataManager.fallbackToProductionDataManager(projectRule.fixture.testRootDisposable)

    val testPsiFile = runWriteActionAndWait {
      // Do not use addFileToProjectAndInvalidate(..) here. It generates/caches a document with null
      // virtual file, which results in the inconsistency with the document for the PSI virtual file
      // after updating PSI. See b/381432038 for further information.
      fixture.addFileToProject(
        "Test.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Devices
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        @Preview(name = "preview2", apiLevel = 12, group = "groupA", showBackground = true)
        fun Preview() {
        }
        """
          .trimIndent(),
      )
    }
    testPsiFile.putUserData(FileEditorProvider.KEY, SourceCodeEditorProvider())

    val editor =
      runBlocking(Dispatchers.EDT) {
        val editor =
          withContext(Dispatchers.EDT) {
            val editors = FileEditorManager.getInstance(project).openFile(testPsiFile.virtualFile, true, true)
            (editors[0] as TextEditorWithMultiRepresentationPreview<*>)
          }
        delayUntilCondition(250) { editor.getPreviewManager<ComposePreviewManager>() != null }
        editor
      }

    val mainSurface = runBlocking(Dispatchers.EDT) { editor.getDesignSurface() as NlDesignSurface }

    runComposePreviewRepresentationTest(testPsiFile, mainSurface) {
      val preview = editor.getPreviewManager<ComposePreviewManager>() as ComposePreviewRepresentation
      createPreviewAndCompile(preview)

      // Start UI Check mode
      val previewElements = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }
      val uiCheckElement = previewElements[1]

      run {
        waitForAllRefreshesToFinish(30.seconds)
        preview.setMode(PreviewMode.UiCheck(UiCheckInstance(uiCheckElement, isWearPreview = false)))
        delayUntilCondition(250) { preview.uiCheckFilterFlow.value is UiCheckModeFilter.Enabled }
      }

      val contentManager =
        withContext(Dispatchers.EDT) { ToolWindowManager.getInstance(project).getToolWindow(ProblemsView.ID)!!.contentManager }
      delayUntilCondition(250) { contentManager.selectedContent?.tabName == uiCheckElement.instanceId }
      val tab = contentManager.selectedContent!!
      val dataContext =
        withContext(Dispatchers.EDT) { ((tab.component as DesignerCommonIssuePanel).toolbar as ActionToolbarImpl).toolbarDataContext }

      // Check that the rerun action is disabled
      val rerunAction = ReRunUiCheckModeAction()
      run {
        val actionEvent = TestActionEvent.createTestEvent(dataContext)
        rerunAction.update(actionEvent)
        assertTrue(actionEvent.presentation.isVisible)
        assertFalse(actionEvent.presentation.isEnabled)
      }

      // Stop UI Check mode
      run {
        waitForAllRefreshesToFinish(30.seconds)
        preview.setMode(PreviewMode.Default())
        delayUntilCondition(250) { preview.uiCheckFilterFlow.value is UiCheckModeFilter.Disabled }
      }

      // Check that the rerun action is enabled
      run {
        val actionEvent = TestActionEvent.createTestEvent(dataContext)
        rerunAction.update(actionEvent)
        assertTrue(actionEvent.presentation.isEnabledAndVisible)
      }

      // Rerun UI check with the problems panel action
      withContext(Dispatchers.EDT) { rerunAction.actionPerformed(TestActionEvent.createTestEvent(dataContext)) }
      delayUntilCondition(250) { (preview.uiCheckFilterFlow.value as? UiCheckModeFilter.Enabled)?.basePreviewInstance == uiCheckElement }

      // Check that the rerun action is disabled
      run {
        val actionEvent = TestActionEvent.createTestEvent(dataContext)
        rerunAction.update(actionEvent)
        assertTrue(actionEvent.presentation.isVisible)
        assertFalse(actionEvent.presentation.isEnabled)
      }

      // Stop UI Check mode
      run {
        waitForAllRefreshesToFinish(30.seconds)
        preview.setMode(PreviewMode.Default())
        delayUntilCondition(250) { preview.uiCheckFilterFlow.value is UiCheckModeFilter.Disabled }
      }

      // Check that the rerun action is enabled
      run {
        val actionEvent = TestActionEvent.createTestEvent(dataContext)
        rerunAction.update(actionEvent)
        assertTrue(actionEvent.presentation.isEnabledAndVisible)
      }

      // Delete the preview annotation that is linked with the UI check
      runWriteCommandAction(project) {
        testPsiFile.findElementByText("@Preview(name = \"preview2\", apiLevel = 12, group = \"groupA\", showBackground = true)").delete()
      }

      // Check that the rerun action is hidden
      run {
        val actionEvent = TestActionEvent.createTestEvent(dataContext)
        rerunAction.update(actionEvent)
        assertFalse(actionEvent.presentation.isVisible)
      }

      waitForAllRefreshesToFinish(30.seconds)
      withContext(Dispatchers.EDT) { FileEditorManagerEx.getInstanceEx(project).closeAllFiles() }
    }
  }

  // Test for b/381975273
  @Test
  fun hideAndShowPreview() {
    // Use the real FileEditorManager
    project.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true)
    project.replaceService(
      FileEditorManager::class.java,
      FileEditorManagerImpl(project, project.coroutineScope),
      projectRule.fixture.testRootDisposable,
    )
    HeadlessDataManager.fallbackToProductionDataManager(projectRule.fixture.testRootDisposable)

    val testPsiFile = runWriteActionAndWait {
      // Do not use addFileToProjectAndInvalidate(..) here. It generates/caches a document with null
      // virtual file, which results in the inconsistency with the document for the PSI virtual file
      // after updating PSI. See b/381432038 for further information.
      fixture.addFileToProject(
        "Test.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Devices
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        @Preview(name = "preview2", apiLevel = 12, group = "groupA", showBackground = true)
        fun Preview() {
        }
        """
          .trimIndent(),
      )
    }
    testPsiFile.putUserData(FileEditorProvider.KEY, SourceCodeEditorProvider())

    val editor =
      runBlocking(Dispatchers.EDT) {
        val editor =
          withContext(Dispatchers.EDT) {
            val editors = FileEditorManager.getInstance(project).openFile(testPsiFile.virtualFile, true, true)
            (editors[0] as TextEditorWithMultiRepresentationPreview<*>)
          }
        delayUntilCondition(250) { editor.getPreviewManager<ComposePreviewManager>() != null }
        editor
      }

    val mainSurface = runBlocking(Dispatchers.EDT) { editor.getDesignSurface() as NlDesignSurface }

    runComposePreviewRepresentationTest(testPsiFile, mainSurface) {
      delayUntilCondition(2000) { editor.preview.previewIsActive }

      editor.preview.component.isVisible = false
      delayUntilCondition(2000) { !editor.preview.previewIsActive }

      withContext(Dispatchers.EDT) { FileEditorManagerEx.getInstanceEx(project).closeAllFiles() }
    }
  }

  @Test
  fun testInteractivePreviewManagerFpsLimitIsInitializedWhenEssentialsModeIsDisabled() = runComposePreviewRepresentationTest {
    val preview = createPreviewAndCompile()

    assertEquals(30, preview.interactiveManager.fpsLimit)
  }

  @Test
  fun testInteractivePreviewManagerFpsLimitIsInitializedWhenEssentialsModeIsEnabled() = runComposePreviewRepresentationTest {
    composePreviewEssentialsModeEnabled = true

    // Only one preview/model is shown in focus mode
    val preview = createPreviewAndCompile(expectedModelCount = 1)

    assertEquals(10, preview.interactiveManager.fpsLimit)
  }

  @Test
  fun testInteractivePreviewNavigationPanelShow() {
    val testFile = runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "SinglePreview.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        fun SinglePreview() {
        }
        """
          .trimIndent(),
      )
    }
    testCanExpandPredictiveBackNavigationPanel(testFile)
  }

  @Test
  fun testInteractivePreviewNavigationPanelShowWithRenderError() {
    val testFileWithRenderErrorPreview = runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "SinglePreview.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        fun SinglePreview() {
          error("render error")
        }
        """
          .trimIndent(),
      )
    }
    testCanExpandPredictiveBackNavigationPanel(testFileWithRenderErrorPreview)
  }

  private fun testCanExpandPredictiveBackNavigationPanel(testFile: PsiFile) {
    runComposePreviewRepresentationTest(testFile) {
      val representation = createPreviewAndCompile(expectedModelCount = 1)
      val previewElements = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }
      assertThat(mainSurface.models.size).isEqualTo(1)
      val singleElement = previewElements.single()

      setModeAndWaitForRefresh(PreviewMode.Interactive(singleElement))

      // By default the bottom panel is hidden
      assertThat(representation.getBottomPanelForTestOnly()).isNull()
      val controller = representation.getInteractiveNavigationControllerForTestOnly()
      withContext(Dispatchers.EDT) { controller.showNavigationControls(singleElement) }
      val bottomPanel = representation.getBottomPanelForTestOnly()
      assertThat(bottomPanel).isNotNull()
    }
  }

  @Test
  fun testInteractivePreviewNavigationPanelAndZoomToFitState() = runComposePreviewRepresentationTest {
    val composePreviewRepresentation = createPreviewAndCompile(expectedModelCount = 2)
    val previewElements = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }
    val selectedPreviewElement = previewElements.first()
    val interactiveNavigationController = composePreviewRepresentation.getInteractiveNavigationControllerForTestOnly()

    // When interactivePreviewNavigationController.canShowNavigationPanel() is true, starting Interactive Preview mode should automatically
    // display the bottom navigation panel
    val composeViewAdapterWithNavigationDisplay = TestComposeViewAdapterViewObj(onBackPressProgressCallback = { _, _ -> })
    interactiveNavigationController.updateObjects(
      currentNavigationEventDispatcherOwnerObj = null,
      currentComposeViewAdapterObj = composeViewAdapterWithNavigationDisplay,
      hasNavDisplay = true,
    )
    assertThat(interactiveNavigationController.canShowNavigationPanel()).isTrue()

    setModeAndWaitForRefresh(PreviewMode.Interactive(selectedPreviewElement))

    assertThat(interactiveNavigationController.canShowNavigationPanel()).isTrue()
    assertThat(composePreviewRepresentation.getBottomPanelForTestOnly()).isNotNull()

    // Ensure the view to zoom-to-fit (canZoomToFit is false).
    assertThat(mainSurface.zoomController.canZoomToFit()).isFalse()

    // Switch back to Default mode.
    setModeAndWaitForRefresh(PreviewMode.Default())

    // When interactivePreviewNavigationController.canShowNavigationPanel() is false starting Interactive Preview mode should keep the
    // bottom navigation panel null.
    val composeViewAdapterWithoutNavigationDisplay = TestComposeViewAdapterViewObj(onBackPressProgressCallback = { _, _ -> })
    interactiveNavigationController.updateObjects(
      currentNavigationEventDispatcherOwnerObj = null,
      currentComposeViewAdapterObj = composeViewAdapterWithoutNavigationDisplay,
      hasNavDisplay = false,
    )
    assertThat(interactiveNavigationController.canShowNavigationPanel()).isFalse()

    setModeAndWaitForRefresh(PreviewMode.Interactive(selectedPreviewElement))

    assertThat(interactiveNavigationController.canShowNavigationPanel()).isFalse()
    assertThat(composePreviewRepresentation.getBottomPanelForTestOnly()).isNull()

    // Ensure the view is in zoom-to-fit (canZoomToFit is false).
    assertThat(mainSurface.zoomController.canZoomToFit()).isFalse()
  }

  // Regression test for b/581521066
  @Test
  fun testInteractivePreviewNavigationPanelShownOnSinglePreviewWhenRefreshFollowsModeChange() {
    val singlePreviewFile = runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "SinglePreview.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        fun SinglePreview() {
        }
        """
          .trimIndent(),
      )
    }

    runComposePreviewRepresentationTest(singlePreviewFile) {
      // Compile and render the single preview in static mode first
      val composePreviewRepresentation = createPreviewAndCompile(expectedModelCount = 1)
      val singlePreviewElement = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }.single()
      val interactiveNavigationController = composePreviewRepresentation.getInteractiveNavigationControllerForTestOnly()

      // Start Interactive Mode while navigation controls are not yet available during the initial refresh
      setModeAndWaitForRefresh(PreviewMode.Interactive(singlePreviewElement))
      assertThat(composePreviewRepresentation.getBottomPanelForTestOnly()).isNull()

      // Switch back to Default mode and populate navigation objects as updated during interactive rendering
      setModeAndWaitForRefresh(PreviewMode.Default())
      val composeViewAdapterWithNavigationDisplay = TestComposeViewAdapterViewObj(onBackPressProgressCallback = { _, _ -> })
      interactiveNavigationController.updateObjects(
        currentNavigationEventDispatcherOwnerObj = null,
        currentComposeViewAdapterObj = composeViewAdapterWithNavigationDisplay,
        hasNavDisplay = true,
      )

      // Enter Interactive Mode on the single-preview file and verify the navigation panel is shown and zoomed to fit
      setModeAndWaitForRefresh(PreviewMode.Interactive(singlePreviewElement))
      delayUntilCondition(100) { composePreviewRepresentation.getBottomPanelForTestOnly() != null }
      assertThat(interactiveNavigationController.canShowNavigationPanel()).isTrue()
      assertThat(composePreviewRepresentation.getBottomPanelForTestOnly()).isNotNull()
      assertThat(mainSurface.zoomController.canZoomToFit()).isFalse()

      // Simulate the initial surface resize from attaching the bottom panel, then verify manual zoom is preserved across subsequent resizes
      val designSurfaceZoomController = mainSurface.zoomController as DesignSurfaceZoomController
      withContext(Dispatchers.EDT) {
        designSurfaceZoomController.notifyDesignSurfaceResized(width = 500, height = 500, isShowing = true)
        designSurfaceZoomController.setScale(2.0)
        assertThat(designSurfaceZoomController.scale).isEqualTo(2.0)
        designSurfaceZoomController.notifyDesignSurfaceResized(width = 600, height = 600, isShowing = true)
        assertThat(designSurfaceZoomController.scale).isEqualTo(2.0)
      }
    }
  }

  @Test
  fun testResizePanelIsCreatedInFocusMode() = runComposePreviewRepresentationTest {
    createPreviewAndCompile()

    val previewElements = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }
    val focusElement = previewElements[0]

    setModeAndWaitForRefresh(PreviewMode.Focus(focusElement)) { composeView.focusMode != null }

    assertThat(composeView.focusMode!!.component.components[1] as? ResizePanel).isNotNull()

    setModeAndWaitForRefresh(PreviewMode.Default()) { composeView.focusMode == null }
  }

  @Test
  fun testResizePanelIsWorkingForFileWithSinglePreview() {
    val testFile = runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "SinglePreview.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        fun SinglePreview() {
        }
        """
          .trimIndent(),
      )
    }

    return runComposePreviewRepresentationTest(testFile) {
      createPreviewAndCompile(expectedModelCount = 1)

      val previewElements = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }
      assertThat(mainSurface.models.size).isEqualTo(1)
      val singleElement = previewElements.single()

      // Don't wait for refresh as it's not going to happen when we switch form grid with one
      // element to Focus mode
      setModeAndWaitForRefresh(PreviewMode.Focus(singleElement), waitForRefresh = false) { composeView.focusMode != null }

      val resizePanel = composeView.focusMode!!.component.findDescendant<ResizePanel>()!!
      assertThat(resizePanel.getCurrentPreviewElementForTest()).isEqualTo(singleElement)

      setModeAndWaitForRefresh(PreviewMode.Default()) { composeView.focusMode == null }

      // Don't wait for refresh as it's not going to happen when we switch form grid with one
      // element to Focus mode
      setModeAndWaitForRefresh(PreviewMode.Focus(singleElement), waitForRefresh = false) { composeView.focusMode != null }
      val resizePanel2 = composeView.focusMode!!.component.findDescendant<ResizePanel>()!!
      assertThat(resizePanel2.getCurrentPreviewElementForTest()).isEqualTo(singleElement)
    }
  }

  // Regression test for b/488754133
  @Test
  fun testDeviceSelectionPreservedAcrossRefreshesInFocusMode() {
    val testFile = runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "SinglePreview.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        fun SinglePreview() {
        }
        """
          .trimIndent(),
      )
    }

    return runComposePreviewRepresentationTest(testFile) {
      val previewRep = createPreviewAndCompile(expectedModelCount = 1)

      val previewElements = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }
      assertThat(mainSurface.models.size).isEqualTo(1)
      val singleElement = previewElements.single()

      setModeAndWaitForRefresh(PreviewMode.Focus(singleElement), waitForRefresh = false) { composeView.focusMode != null }

      val resizePanel = composeView.focusMode!!.component.findDescendant<ResizePanel>()!!
      assertThat(resizePanel.getCurrentPreviewElementForTest()).isEqualTo(singleElement)

      val initialDeviceId = mainSurface.models.single().configuration.cachedDevice?.id
      val newDevice = createTestDesktopDevice()

      withContext(Dispatchers.EDT) { resizePanel.selectDeviceForTest(newDevice) }

      assertEquals(newDevice.id, mainSurface.models.single().configuration.cachedDevice?.id)
      assertTrue(resizePanel.hasBeenResized)

      val refreshDone = AtomicBoolean(false)
      composeView.refreshCompletedListeners.add { refreshDone.set(true) }
      previewRep.invalidate()
      previewRep.requestRefreshForTest()
      delayUntilCondition(250, timeout = 10.seconds) { refreshDone.get() }
      delayWhileRefreshingOrDumb(previewRep)
      waitForAllRefreshesToFinish(30.seconds)

      val currentModel = mainSurface.models.single()
      assertEquals(newDevice.id, currentModel.configuration.cachedDevice?.id)
      val currentResizePanel = composeView.focusMode!!.component.findDescendant<ResizePanel>()!!
      assertTrue(currentResizePanel.hasBeenResized)

      // Revert after the invalidated refresh and verify the device is back to the annotation default
      withContext(Dispatchers.EDT) {
        currentResizePanel.RevertAction().actionPerformed(TestActionEvent.createTestEvent())
      }
      waitForAllRefreshesToFinish(30.seconds)
      assertEquals(initialDeviceId, currentModel.configuration.cachedDevice?.id)
      assertFalse(currentResizePanel.hasBeenResized)
    }
  }

  @Test
  fun testQualityRefreshWhileResizedDoesNotSendDeviceChangeEvent() {
    val testFile = runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "SinglePreview.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        fun SinglePreview() {
        }
        """
          .trimIndent(),
      )
    }

    return runComposePreviewRepresentationTest(testFile) {
      val previewRep = createPreviewAndCompile(expectedModelCount = 1)

      val singleElement = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }.single()
      setModeAndWaitForRefresh(PreviewMode.Focus(singleElement), waitForRefresh = false) { composeView.focusMode != null }

      val resizePanel = composeView.focusMode!!.component.findDescendant<ResizePanel>()!!
      val newDevice = createTestDesktopDevice()

      withContext(Dispatchers.EDT) { resizePanel.selectDeviceForTest(newDevice) }
      assertTrue(resizePanel.hasBeenResized)

      val currentModel = mainSurface.models.single()
      val deviceChangeFired = AtomicBoolean(false)
      val listener = ConfigurationListener { flags ->
        if ((flags and ConfigurationListener.CFG_DEVICE) != 0) {
          deviceChangeFired.set(true)
        }
        true
      }
      currentModel.configuration.addListener(listener)

      val refreshDone = AtomicBoolean(false)
      composeView.refreshCompletedListeners.add { refreshDone.set(true) }
      // Without invalidate(), requestRefreshForTest takes the existing-previews refresh path.
      previewRep.requestRefreshForTest()
      delayUntilCondition(250, timeout = 10.seconds) { refreshDone.get() }
      delayWhileRefreshingOrDumb(previewRep)
      waitForAllRefreshesToFinish(30.seconds)

      assertFalse("Quality/existing refresh should not fire CFG_DEVICE", deviceChangeFired.get())
    }
  }

  @Test
  fun testRefreshWhileResizedInFocusModeDoesNotCallZoomToFit() {
    val testFile = runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "SinglePreview.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        fun SinglePreview() {
        }
        """
          .trimIndent(),
      )
    }

    val surface = NlSurfaceBuilder.builder(fixture.project, fixture.testRootDisposable, false).build()
    val surfaceSpy = spy(surface)
    Disposer.register(fixture.testRootDisposable, surfaceSpy)

    val zoomControllerSpy = spy(surface.zoomController)
    whenever(surfaceSpy.zoomController).thenReturn(zoomControllerSpy)

    return runComposePreviewRepresentationTest(testFile, mainSurface = surfaceSpy) {
      val previewRep = createPreviewAndCompile(expectedModelCount = 1)

      val singleElement = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }.single()
      setModeAndWaitForRefresh(PreviewMode.Focus(singleElement), waitForRefresh = false) { composeView.focusMode != null }

      val resizePanel = composeView.focusMode!!.component.findDescendant<ResizePanel>()!!
      val newDevice = createTestDesktopDevice()

      withContext(Dispatchers.EDT) { resizePanel.selectDeviceForTest(newDevice) }
      assertTrue(resizePanel.hasBeenResized)

      clearInvocations(zoomControllerSpy)

      val refreshDone = AtomicBoolean(false)
      composeView.refreshCompletedListeners.add { refreshDone.set(true) }
      previewRep.invalidate()
      previewRep.requestRefreshForTest()
      delayUntilCondition(250, timeout = 10.seconds) { refreshDone.get() }
      delayWhileRefreshingOrDumb(previewRep)
      waitForAllRefreshesToFinish(30.seconds)

      verify(zoomControllerSpy, never()).zoomToFit()
    }
  }

  private fun createTestDesktopDevice(): Device =
    Device.Builder()
      .apply {
        setTagId("")
        setName("Test Desktop")
        setId("test_desktop")
        setManufacturer("Google")
        addSoftware(Software())
        addState(
          State().apply {
            name = "default"
            isDefaultState = true
            orientation = ScreenOrientation.LANDSCAPE
            hardware =
              Hardware().apply {
                screen =
                  Screen().apply {
                    xDimension = 1920
                    yDimension = 1080
                    pixelDensity = Density.MEDIUM
                  }
              }
          }
        )
      }
      .build()

  @Test
  fun testEnterFocusModeDoesRefreshWhenNeeded() {
    val testFile = runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "SinglePreview.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        fun SinglePreview() {
        }
        """
          .trimIndent(),
      )
    }

    return runComposePreviewRepresentationTest(testFile) {
      createPreviewAndCompile(expectedModelCount = 1)

      val previewElements = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }
      assertThat(mainSurface.models.size).isEqualTo(1)
      val singleElement = previewElements.single()

      // Grid -> Focus shouldn't refresh when single preview (i.e. wait should time out)
      assertFails { setModeAndWaitForRefresh(PreviewMode.Focus(singleElement), waitForRefresh = true) { composeView.focusMode != null } }

      // Focus -> Interactive should refresh (i.e. wait should not time out)
      setModeAndWaitForRefresh(PreviewMode.Interactive(singleElement), waitForRefresh = true) { composeView.focusMode == null }
      // Interactive -> Focus should refresh (i.e. wait should not time out)
      setModeAndWaitForRefresh(PreviewMode.Focus(singleElement), waitForRefresh = true) { composeView.focusMode != null }

      // Focus -> Animation should refresh (i.e. wait should not time out)
      setModeAndWaitForRefresh(PreviewMode.AnimationInspection(singleElement), waitForRefresh = true) { composeView.focusMode == null }
      // Animation -> Focus should refresh (i.e. wait should not time out)
      setModeAndWaitForRefresh(PreviewMode.Focus(singleElement), waitForRefresh = true) { composeView.focusMode != null }
    }
  }

  @Test
  fun testInteractivePreviewManagerFpsLimitIsUpdatedWhenEssentialsModeChanges() = runComposePreviewRepresentationTest {
    val preview = createPreviewAndCompile()

    assertEquals(30, preview.interactiveManager.fpsLimit)

    composePreviewEssentialsModeEnabled = true
    delayUntilCondition(delayPerIterationMs = 500) { preview.interactiveManager.fpsLimit == 10 }

    composePreviewEssentialsModeEnabled = false
    delayUntilCondition(delayPerIterationMs = 500) { preview.interactiveManager.fpsLimit == 30 }
  }

  @Test
  fun testLookaheadVisualizationRefreshesPreview() = runComposePreviewRepresentationTest {
    val preview = createPreviewAndCompile()
    var refreshCount = 0
    composeView.refreshCompletedListeners.add { refreshCount++ }

    preview.isLookaheadAnimationVisualDebuggingEnabled = true
    delayUntilCondition(delayPerIterationMs = 500) { refreshCount == 1 }

    preview.isLookaheadAnimationVisualDebuggingKeyLabelEnabled = true
    delayUntilCondition(delayPerIterationMs = 500) { refreshCount == 2 }

    preview.isLookaheadAnimationVisualDebuggingEnabled = false
    delayUntilCondition(delayPerIterationMs = 500) { refreshCount == 3 }

    preview.isLookaheadAnimationVisualDebuggingKeyLabelEnabled = false
    delayUntilCondition(delayPerIterationMs = 500) { refreshCount == 4 }
  }

  @Test
  fun testLookaheadVisualizationXml() = runComposePreviewRepresentationTest {
    val preview = createPreviewAndCompile(expectedModelCount = 1)
    val previewElement = preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection().first()

    val adapter = preview.previewElementModelAdapterForTest

    // Default mode (not interactive)
    adapter.toXml(previewElement).also { xml ->
      assertThat(xml).doesNotContain("lookaheadAnimationVisualDebuggingEnabled")
      assertThat(xml).doesNotContain("lookaheadAnimationVisualDebuggingKeyLabelEnabled")
    }

    // Interactive mode
    setModeAndWaitForRefresh(PreviewMode.Interactive(previewElement))
    preview.isLookaheadAnimationVisualDebuggingEnabled = true
    preview.isLookaheadAnimationVisualDebuggingKeyLabelEnabled = true

    adapter.toXml(previewElement).also { xml ->
      assertThat(xml).contains("tools:lookaheadAnimationVisualDebuggingEnabled=\"true\"")
      assertThat(xml).contains("tools:lookaheadAnimationVisualDebuggingKeyLabelEnabled=\"true\"")
    }

    preview.isLookaheadAnimationVisualDebuggingEnabled = false
    preview.isLookaheadAnimationVisualDebuggingKeyLabelEnabled = false

    adapter.toXml(previewElement).also { xml ->
      assertThat(xml).contains("tools:lookaheadAnimationVisualDebuggingEnabled=\"false\"")
      assertThat(xml).contains("tools:lookaheadAnimationVisualDebuggingKeyLabelEnabled=\"false\"")
    }
  }

  @Test
  fun testWearUiCheckMode() {
    val testPsiFile = runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "Test.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Devices
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview(device = "id:wearos_small_round")
        fun Preview() {
        }
        """
          .trimIndent(),
      )
    }

    runComposePreviewRepresentationTest(testPsiFile) {
      // The file above contains only 1 preview/model
      val preview = createPreviewAndCompile(expectedModelCount = 1)
      assertInstanceOf<UiCheckModeFilter.Disabled<PsiComposePreviewElementInstance>>(preview.uiCheckFilterFlow.value)

      val uiCheckElement = mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }[0]
      val problemsView = ProblemsView.getToolWindow(project)!!

      val contentManager = runBlocking(Dispatchers.EDT) { problemsView.contentManager }
      withContext(Dispatchers.EDT) {
        ProblemsViewToolWindowUtils.addTab(project, SharedIssuePanelProvider(project))
        assertEquals(1, contentManager.contents.size)
      }

      // Start UI Check mode
      setModeAndWaitForRefresh(PreviewMode.UiCheck(UiCheckInstance(uiCheckElement, isWearPreview = true)))

      assertInstanceOf<UiCheckModeFilter.Enabled<PsiComposePreviewElementInstance>>(preview.uiCheckFilterFlow.value)
      delayUntilCondition(250) { UI_CHECK_LAYOUT_OPTION == mainSurface.layoutManagerSwitcher?.currentLayoutOption?.value }

      assertThat(preview.composePreviewFlowManager.availableGroupsFlow.value.map { it.displayName })
        .containsExactly("Wear OS Devices", "Font scales", "Colorblind filters")
      preview.renderedPreviewElementsInstancesFlowForTest().awaitStatus("Failed set uiCheckMode", 25.seconds) {
        it.asCollection().size == 15
      }
      assertEquals(
        """
        TestKt.Preview
        id:wearos_large_round
        PreviewDisplaySettings(name=Wear OS Large Round - Preview, baseName=Preview, parameterName=Wear OS Large Round, group=Wear OS Devices, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewWear OS Devices, organizationName=Wear OS Devices - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Wear OS Small Round - Preview, baseName=Preview, parameterName=Wear OS Small Round, group=Wear OS Devices, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewWear OS Devices, organizationName=Wear OS Devices - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Small - Preview, baseName=Preview, parameterName=Small, group=Font scales, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewFont scales, organizationName=Font scales - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Normal - Preview, baseName=Preview, parameterName=Normal, group=Font scales, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewFont scales, organizationName=Font scales - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Medium - Preview, baseName=Preview, parameterName=Medium, group=Font scales, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewFont scales, organizationName=Font scales - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Large - Preview, baseName=Preview, parameterName=Large, group=Font scales, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewFont scales, organizationName=Font scales - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Larger - Preview, baseName=Preview, parameterName=Larger, group=Font scales, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewFont scales, organizationName=Font scales - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Largest - Preview, baseName=Preview, parameterName=Largest, group=Font scales, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewFont scales, organizationName=Font scales - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Original - Preview, baseName=Preview, parameterName=Original, group=Colorblind filters, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewColorblind filters, organizationName=Colorblind filters - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Protanopes - Preview, baseName=Preview, parameterName=Protanopes, group=Colorblind filters, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewColorblind filters, organizationName=Colorblind filters - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Protanomaly - Preview, baseName=Preview, parameterName=Protanomaly, group=Colorblind filters, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewColorblind filters, organizationName=Colorblind filters - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Deuteranopes - Preview, baseName=Preview, parameterName=Deuteranopes, group=Colorblind filters, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewColorblind filters, organizationName=Colorblind filters - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Deuteranomaly - Preview, baseName=Preview, parameterName=Deuteranomaly, group=Colorblind filters, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewColorblind filters, organizationName=Colorblind filters - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Tritanopes - Preview, baseName=Preview, parameterName=Tritanopes, group=Colorblind filters, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewColorblind filters, organizationName=Colorblind filters - Preview)

        TestKt.Preview
        id:wearos_small_round
        PreviewDisplaySettings(name=Tritanomaly - Preview, baseName=Preview, parameterName=Tritanomaly, group=Colorblind filters, showDecoration=true, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.PreviewColorblind filters, organizationName=Colorblind filters - Preview)

        """
          .trimIndent(),
        preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection().joinToString("\n") {
          val configurationDeviceSpecText = "${it.configuration.deviceSpec}\n".takeIf { str -> str.isNotBlank() } ?: ""
          "${it.methodFqn}\n$configurationDeviceSpecText${it.displaySettings.asTestDisplayString()}\n"
        },
      )

      // Check that the UI Check tab has been created
      assertEquals(2, contentManager.contents.size)
      assertEquals(uiCheckElement.instanceId, contentManager.selectedContent?.tabName)

      // Stop UI Check mode
      setModeAndWaitForRefresh(PreviewMode.Default())

      assertInstanceOf<UiCheckModeFilter.Disabled<PsiComposePreviewElementInstance>>(preview.uiCheckFilterFlow.value)
    }
  }

  // Regression test for b/353458840
  @Test
  fun multiPreviewsAreOrderedByNameWhenNotInUICheckMode() {
    val testPsiFile =
      fixture.addFileToProjectAndInvalidate(
        "Test.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Devices
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Preview(name = "1", group = "2")
        @Preview(name = "2", group = "2")
        @Preview(name = "3", group = "3")
        @Preview(name = "4", group = "3")
        @Preview(name = "5", group = "1")
        @Preview(name = "6", group = "1")
        annotation class MyMultiPreview

        @Composable
        @Preview
        fun Preview() {
        }

        @Composable
        @MyMultiPreview
        fun MultiPreview() {
        }
        """
          .trimIndent(),
      )

    runComposePreviewRepresentationTest(testPsiFile) {
      val preview = createPreviewAndCompile()

      assertEquals(
        """
        TestKt.Preview
        PreviewDisplaySettings(name=Preview, baseName=Preview, parameterName=null, group=null, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.Preview, organizationName=Preview)

        TestKt.MultiPreview
        PreviewDisplaySettings(name=1 - MultiPreview, baseName=MultiPreview, parameterName=1, group=2, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.MultiPreview, organizationName=MultiPreview)

        TestKt.MultiPreview
        PreviewDisplaySettings(name=2 - MultiPreview, baseName=MultiPreview, parameterName=2, group=2, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.MultiPreview, organizationName=MultiPreview)

        TestKt.MultiPreview
        PreviewDisplaySettings(name=3 - MultiPreview, baseName=MultiPreview, parameterName=3, group=3, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.MultiPreview, organizationName=MultiPreview)

        TestKt.MultiPreview
        PreviewDisplaySettings(name=4 - MultiPreview, baseName=MultiPreview, parameterName=4, group=3, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.MultiPreview, organizationName=MultiPreview)

        TestKt.MultiPreview
        PreviewDisplaySettings(name=5 - MultiPreview, baseName=MultiPreview, parameterName=5, group=1, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.MultiPreview, organizationName=MultiPreview)

        TestKt.MultiPreview
        PreviewDisplaySettings(name=6 - MultiPreview, baseName=MultiPreview, parameterName=6, group=1, showDecoration=false, showBackground=false, backgroundColor=null, displayPositioning=NORMAL, organizationGroup=TestKt.MultiPreview, organizationName=MultiPreview)

        """
          .trimIndent(),
        preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection().joinToString("\n") {
          "${it.methodFqn}\n${it.displaySettings.asTestDisplayString()}\n"
        },
      )
    }
  }

  // Regression test for b/448050227
  @Test
  fun composeViewShouldAlwaysHaveContentIfThereArePreviews() {
    runComposePreviewRepresentationTest {
      createPreviewAndCompile(
        onRefreshCompletedCallback = {
          // if there is no content, the empty panel is shown, which should not happen when there
          // are previews in the file
          assertTrue(composeView.hasContent)
        }
      )
    }
  }

  // Regression test for b/414550996
  @Test
  fun testUiCheckZoomToFitOnIssueUpdate() {
    val surface = NlSurfaceBuilder.builder(fixture.project, fixture.testRootDisposable, false).build()

    // Use a Mockito spy to keep real DesignSurface behavior, but intercept the zoomController.
    // A spy is needed here because mocking the entire NlDesignSurface is too complex and would break most of its internal state flows and
    // lifecycle management required by the preview representation.
    val surfaceSpy = spy(surface)

    // Register the spy with Disposer to avoid undisposed resource leaks.
    Disposer.register(fixture.testRootDisposable, surfaceSpy)

    // A Mockito spy is needed for zoomController to verify zoomToFit() call without overriding other zoom behaviors or state transitions of
    // the real ZoomController.
    val zoomControllerSpy = spy(surface.zoomController)
    whenever(surfaceSpy.zoomController).thenReturn(zoomControllerSpy)

    runComposePreviewRepresentationTest(mainSurface = surfaceSpy) {
      createPreviewAndCompile()
      val previewElements = surfaceSpy.models.mapNotNull { it.dataProvider?.previewElement() }
      val uiCheckElement = previewElements.first()

      // Start UI Check mode
      setModeAndWaitForRefresh(PreviewMode.UiCheck(UiCheckInstance(uiCheckElement, isWearPreview = false)))

      // Clear invocations on the zoomControllerSpy from setting up UI check mode
      clearInvocations(zoomControllerSpy)

      val model = surfaceSpy.models.first()
      val issue =
        VisualLintRenderIssue.builder()
          .model(model)
          .summary("Test Visual Lint Issue")
          .severity(HighlightSeverity.WARNING)
          .contentDescriptionProvider { HtmlBuilder() }
          .components(mutableListOf())
          .type(UiCheckErrorType.BOUNDS)
          .build()

      surfaceSpy.visualLintIssueProvider.addAllIssues(listOf(issue))

      val issueModel = VisualLintService.getInstance(project).issueModel

      // Associate the issue with the Composable instance ID so the notification is not filtered out.
      issueModel.uiCheckInstanceId = uiCheckElement.instanceId

      // Trigger issue update notification
      project.messageBus.syncPublisher(IssueProviderListener.UI_CHECK).issueUpdated(issueModel, listOf(issue))

      // Wait for EDT to process the invokeLater in postIssueUpdateListenerForUiCheck
      delayUntilCondition(100) {
        try {
          verify(zoomControllerSpy).zoomToFit()
          true
        } catch (_: Throwable) {
          false
        }
      }
    }
  }

  // Regression test for b/487104573
  @Test
  fun configureLayoutlibSceneManagerDoesNotSetNeedsInflationWhenOnlyQualityChanges() = runComposePreviewRepresentationTest {
    createPreviewAndCompile()
    val sceneManager = mainSurface.sceneManagers.first()
    sceneManager.sceneRenderConfiguration.needsInflation.set(false)

    // Reconfiguring with a different quality (as happens on zoom changes) should not force re-inflation.
    configureLayoutlibSceneManager(
      sceneManager = sceneManager,
      showDecorations = false,
      previewMode = PreviewMode.Default(),
      requestPrivateClassLoader = false,
      runVisualAnalysis = false,
      quality = 0.5f,
      disableAnimation = true,
    )

    assertEquals(0.5f, sceneManager.sceneRenderConfiguration.quality)
    assertFalse(sceneManager.sceneRenderConfiguration.needsInflation.get())

    // Changing showDecorations should still mark needsInflation as true.
    configureLayoutlibSceneManager(
      sceneManager = sceneManager,
      showDecorations = true,
      previewMode = PreviewMode.Default(),
      requestPrivateClassLoader = false,
      runVisualAnalysis = false,
      quality = 0.5f,
      disableAnimation = true,
    )
    assertTrue(sceneManager.sceneRenderConfiguration.needsInflation.get())
  }

  // Verifies session clock selection per PreviewMode (b/593738241)
  @Test
  fun configureLayoutlibSceneManagerSelectsSessionClockByPreviewMode() = runComposePreviewRepresentationTest {
    createPreviewAndCompile()
    val sceneManager = mainSurface.sceneManagers.first()
    val previewElement = sceneManager.model.dataProvider?.previewElement()!!

    fun configureWithMode(mode: PreviewMode) {
      configureLayoutlibSceneManager(
        sceneManager = sceneManager,
        showDecorations = false,
        previewMode = mode,
        requestPrivateClassLoader = false,
        runVisualAnalysis = mode is PreviewMode.UiCheck,
        quality = 1f,
        disableAnimation = mode.isNormal,
      )
    }

    configureWithMode(PreviewMode.Default())
    assertInstanceOf<SteppingSessionClock>(sceneManager.sceneRenderConfiguration.sessionClockProvider())

    configureWithMode(PreviewMode.Focus(previewElement))
    assertInstanceOf<SteppingSessionClock>(sceneManager.sceneRenderConfiguration.sessionClockProvider())

    configureWithMode(PreviewMode.UiCheck(UiCheckInstance(previewElement, isWearPreview = false)))
    assertInstanceOf<SteppingSessionClock>(sceneManager.sceneRenderConfiguration.sessionClockProvider())

    configureWithMode(PreviewMode.Interactive(previewElement))
    assertInstanceOf<RealTimeSessionClock>(sceneManager.sceneRenderConfiguration.sessionClockProvider())

    configureWithMode(PreviewMode.AnimationInspection(previewElement))
    assertInstanceOf<RealTimeSessionClock>(sceneManager.sceneRenderConfiguration.sessionClockProvider())
  }

  // Regression test for b/383596974
  @Test
  fun fullRefreshTriggeredWhenRenderedPreviewsDifferEvenIfNotInvalidated() = runComposePreviewRepresentationTest {
    val preview = createPreviewAndCompile()
    assertThat(preview.isInvalid()).isFalse()
    assertThat(preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection()).hasSize(2)

    // Simulate a racing refresh having consumed the invalidated flag while rendering a stale/partial list of previews.
    preview.composePreviewFlowManager.updateRenderedPreviews(emptyList())
    assertThat(preview.isInvalid()).isFalse()
    assertThat(preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection()).isEmpty()

    val refreshDeferred = kotlinx.coroutines.CompletableDeferred<Unit>()
    preview.requestRefreshForTest(completableDeferred = refreshDeferred)
    refreshDeferred.await()

    assertThat(preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection()).hasSize(2)
  }

  private suspend fun flushInitialSetupAndClearPending(
    preview: ComposePreviewRepresentation,
    refreshManager: PreviewRefreshManager,
  ) {
    delayUntilCondition(100, timeout = 10.seconds) {
      preview.hasBuildListenerSetupFinished() &&
        preview.composePreviewFlowManager.toRenderPreviewElementsFlow.value is FlowableCollection.Present &&
        preview.needsRefreshWhenBuildReadyForTest() &&
        refreshManager.getTotalRequestsInQueueForTest() == 0 &&
        refreshManager.refreshingTypeFlow.value == null
    }
    withContext(Dispatchers.EDT) {}
    IndexingTestUtil.waitUntilIndexesAreReady(fixture.project)
    val initialRefresh = CompletableDeferred<Unit>()
    preview.requestRefreshForTest(completableDeferred = initialRefresh)
    withContext(Dispatchers.Default) { withTimeout(10.seconds) { initialRefresh.join() } }
    delayUntilCondition(100, timeout = 10.seconds) {
      refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
    }
    preview.clearNeedsRefreshWhenBuildReadyForTest()
    assertThat(preview.needsRefreshWhenBuildReadyForTest()).isFalse()
  }

  // Regression test for b/598045880
  @Test
  fun refreshSkippedWhileNeedsBuildRecoversWhenBuildStatusBecomesReady() = runTest {
    IndexingTestUtil.waitUntilIndexesAreReady(fixture.project)
    val previewPsiFile = createPreviewPsiFile()
    val mainSurface = NlSurfaceBuilder.builder(fixture.project, fixture.testRootDisposable, false).build()
    val previewComposeView = TestComposePreviewView(mainSurface)
    val preview = ComposePreviewRepresentation(previewPsiFile) { _, _, _, _, _, _ -> previewComposeView }
    val refreshManager = PreviewRefreshManager.getInstance(RenderAsyncActionExecutor.RenderingTopic.COMPOSE_PREVIEW)
    Disposer.register(fixture.testRootDisposable, preview)
    Disposer.register(fixture.testRootDisposable, mainSurface)
    try {
      delayUntilCondition(100, timeout = 10.seconds) {
        preview.renderingBuildStatusFlowForTest().value == RenderingBuildStatus.NeedsBuild
      }
      preview.onActivate()
      flushInitialSetupAndClearPending(preview, refreshManager)

      // Request a refresh while NeedsBuild; it should skip and arm pendingBuildRefresh.
      val skippedRefresh = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(completableDeferred = skippedRefresh)
      withContext(Dispatchers.Default) { withTimeout(10.seconds) { skippedRefresh.await() } }
      assertThat(preview.needsRefreshWhenBuildReadyForTest()).isTrue()
      assertThat(preview.isInvalid()).isTrue()
      assertThat(preview.renderedPreviewElementsInstancesFlowForTest().value).isEqualTo(FlowableCollection.Uninitialized)

      // Transition statusFlow directly to Ready without PreviewBuildListenersManager firing
      // buildSucceeded(), isolating statusFlow recovery of the deferred refresh.
      preview.renderingBuildStatusFlowForTest().value = RenderingBuildStatus.Ready
      delayUntilCondition(100, timeout = 30.seconds) {
        preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection().size == 2 &&
          !preview.isInvalid() &&
          !preview.needsRefreshWhenBuildReadyForTest()
      }
      assertThat(preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection()).hasSize(2)
      assertThat(preview.needsRefreshWhenBuildReadyForTest()).isFalse()
      assertThat(preview.isInvalid()).isFalse()
    } finally {
      preview.onDeactivate()
    }
  }

  @Test
  fun refreshDefersBuildingAndQuickAndHandlesNativeCrashWithoutLeakingPending() = runTest {
    IndexingTestUtil.waitUntilIndexesAreReady(fixture.project)
    val previewPsiFile = createPreviewPsiFile()
    val mainSurface = NlSurfaceBuilder.builder(fixture.project, fixture.testRootDisposable, false).build()
    val delegatePreviewView = TestComposePreviewView(mainSurface)
    val nativeCrashReportedCount = AtomicInteger(0)
    val previewComposeView =
      object : ComposePreviewView by delegatePreviewView {
        override fun onLayoutlibNativeCrash(onLayoutlibReEnable: () -> Unit) {
          nativeCrashReportedCount.incrementAndGet()
        }
      }
    val preview = ComposePreviewRepresentation(previewPsiFile) { _, _, _, _, _, _ -> previewComposeView }
    val refreshManager = PreviewRefreshManager.getInstance(RenderAsyncActionExecutor.RenderingTopic.COMPOSE_PREVIEW)
    Disposer.register(fixture.testRootDisposable, preview)
    Disposer.register(fixture.testRootDisposable, mainSurface)
    try {
      delayUntilCondition(100, timeout = 10.seconds) {
        preview.renderingBuildStatusFlowForTest().value == RenderingBuildStatus.NeedsBuild
      }
      preview.onActivate()
      flushInitialSetupAndClearPending(preview, refreshManager)

      // Refresh while Building should defer and skip rendering.
      preview.renderingBuildStatusFlowForTest().value = RenderingBuildStatus.Building
      val buildingRefresh = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(completableDeferred = buildingRefresh)
      withContext(Dispatchers.Default) { withTimeout(10.seconds) { buildingRefresh.await() } }
      assertThat(preview.needsRefreshWhenBuildReadyForTest()).isTrue()
      assertThat(preview.renderedPreviewElementsInstancesFlowForTest().value).isEqualTo(FlowableCollection.Uninitialized)

      // Native crash on Ready must report the crash, pause rendering, and leave pending cleared.
      Bridge.setNativeCrash(true)
      try {
        preview.renderingBuildStatusFlowForTest().value = RenderingBuildStatus.Ready
        delayUntilCondition(100, timeout = 10.seconds) {
          nativeCrashReportedCount.get() >= 1 &&
            !preview.needsRefreshWhenBuildReadyForTest() &&
            refreshManager.getTotalRequestsInQueueForTest() == 0 &&
            refreshManager.refreshingTypeFlow.value == null
        }
        assertThat(preview.needsRefreshWhenBuildReadyForTest()).isFalse()
        assertThat(preview.renderedPreviewElementsInstancesFlowForTest().value).isEqualTo(FlowableCollection.Uninitialized)

        // statusFlow is already Ready (no status edge), so prepareRefresh() must consume pending
        // before Bridge.hasNativeCrash() returns early.
        val crashCountBeforeAlreadyReady = nativeCrashReportedCount.get()
        preview.markNeedsRefreshWhenBuildReadyForTest()
        assertThat(preview.needsRefreshWhenBuildReadyForTest()).isTrue()

        val crashQuickRefresh = CompletableDeferred<Unit>()
        preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = crashQuickRefresh)
        withContext(Dispatchers.Default) { withTimeout(10.seconds) { crashQuickRefresh.await() } }
        assertThat(nativeCrashReportedCount.get()).isGreaterThan(crashCountBeforeAlreadyReady)
        assertThat(preview.needsRefreshWhenBuildReadyForTest()).isFalse()
        assertThat(preview.renderedPreviewElementsInstancesFlowForTest().value).isEqualTo(FlowableCollection.Uninitialized)
      } finally {
        Bridge.setNativeCrash(false)
      }

      // QUICK refresh while NeedsBuild defers, then recovers and renders once statusFlow becomes Ready.
      preview.renderingBuildStatusFlowForTest().value = RenderingBuildStatus.NeedsBuild
      val skippedQuick = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = skippedQuick)
      withContext(Dispatchers.Default) { withTimeout(10.seconds) { skippedQuick.await() } }
      assertThat(preview.needsRefreshWhenBuildReadyForTest()).isTrue()

      preview.renderingBuildStatusFlowForTest().value = RenderingBuildStatus.Ready
      delayUntilCondition(100, timeout = 30.seconds) {
        preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection().size == 2 &&
          !preview.isInvalid() &&
          !preview.needsRefreshWhenBuildReadyForTest() &&
          refreshManager.getTotalRequestsInQueueForTest() == 0 &&
          refreshManager.refreshingTypeFlow.value == null
      }
      assertThat(preview.renderedPreviewElementsInstancesFlowForTest().value.asCollection()).hasSize(2)
      assertThat(preview.needsRefreshWhenBuildReadyForTest()).isFalse()
      assertThat(preview.isInvalid()).isFalse()

      // Suppress debounced QUALITY renders while tracking the QUICK control/recovery events.
      preview.setQualityManagerForTest(
        object : RenderQualityManager {
          override fun getTargetQuality(sceneManager: LayoutlibSceneManager) = 1f

          override fun needsQualityChange(sceneManager: LayoutlibSceneManager) = false

          override fun needsQualityChange(surface: NlDesignSurface) = false
        }
      )
      delayUntilCondition(50, timeout = 10.seconds) {
        refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
      }

      // Consuming pendingBuildRefresh on a QUICK refresh while Ready must still force reinflation.
      val wasOptedIn = AnalyticsSettings.optedIn
      val loggedEvents = CopyOnWriteArrayList<PreviewRefreshEvent>()
      try {
        AnalyticsSettings.optedIn = true
        PreviewRefreshTracker.setInstanceForTest(
          mainSurface,
          PreviewRefreshTrackerForTest {
            if (it.result == PreviewRefreshEvent.RefreshResult.SUCCESS && it.previewRendersList.isNotEmpty()) {
              loggedEvents.add(it)
            }
          },
        )
        assertThat(mainSurface.sceneManagers).hasSize(2)
        mainSurface.sceneManagers.forEach { it.sceneRenderConfiguration.needsInflation.set(false) }

        // Control: QUICK refresh without a pending build refresh skips reinflation on reused models.
        preview.invalidate()
        val quickWithoutPending = CompletableDeferred<Unit>()
        preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = quickWithoutPending)
        withContext(Dispatchers.Default) { withTimeout(30.seconds) { quickWithoutPending.await() } }
        delayUntilCondition(50, timeout = 10.seconds) {
          loggedEvents.isNotEmpty() &&
            refreshManager.getTotalRequestsInQueueForTest() == 0 &&
            refreshManager.refreshingTypeFlow.value == null
        }
        val controlEvent = loggedEvents.single()
        assertThat(controlEvent.previewRendersList).hasSize(2)
        assertThat(controlEvent.previewRendersList.none { it.inflate }).isTrue()
        loggedEvents.clear()

        mainSurface.sceneManagers.forEach { it.sceneRenderConfiguration.needsInflation.set(false) }
        preview.markNeedsRefreshWhenBuildReadyForTest()
        assertThat(preview.needsRefreshWhenBuildReadyForTest()).isTrue()

        val quickRecovery = CompletableDeferred<Unit>()
        preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = quickRecovery)
        withContext(Dispatchers.Default) { withTimeout(30.seconds) { quickRecovery.await() } }
        delayUntilCondition(100, timeout = 10.seconds) {
          refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
        }
        assertThat(preview.needsRefreshWhenBuildReadyForTest()).isFalse()
        assertThat(preview.isInvalid()).isFalse()
        delayUntilCondition(50, timeout = 5.seconds) { loggedEvents.isNotEmpty() }
        val quickRecoveryEvent = loggedEvents.single()
        assertThat(quickRecoveryEvent.type).isEqualTo(PreviewRefreshEvent.PreviewType.COMPOSE)
        assertThat(quickRecoveryEvent.previewRendersList).hasSize(2)
        assertThat(quickRecoveryEvent.previewRendersList.all { it.inflate }).isTrue()
      } finally {
        PreviewRefreshTracker.cleanAfterTesting(mainSurface)
        AnalyticsSettings.optedIn = wasOptedIn
      }

      // QUALITY refresh while NeedsBuild (with needsQualityChange = true) must enter refresh(),
      // return early before Bridge.hasNativeCrash(), and not arm pendingBuildRefresh.
      preview.renderingBuildStatusFlowForTest().value = RenderingBuildStatus.NeedsBuild
      preview.setQualityManagerForTest(
        object : RenderQualityManager {
          override fun getTargetQuality(sceneManager: LayoutlibSceneManager) = 1f

          override fun needsQualityChange(sceneManager: LayoutlibSceneManager) = true

          override fun needsQualityChange(surface: NlDesignSurface) = true
        }
      )
      delayUntilCondition(50, timeout = 10.seconds) {
        refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
      }
      val qualityRefreshEntered = AtomicBoolean(false)
      val crashCountBeforeQuality = nativeCrashReportedCount.get()
      preview.updateRefreshIndicatorCallbackForTests { qualityRefreshEntered.set(true) }
      Bridge.setNativeCrash(true)
      try {
        val qualityWhileNeedsBuild = CompletableDeferred<Unit>()
        preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUALITY, completableDeferred = qualityWhileNeedsBuild)
        withContext(Dispatchers.Default) { withTimeout(10.seconds) { qualityWhileNeedsBuild.join() } }
        delayUntilCondition(50, timeout = 10.seconds) {
          qualityRefreshEntered.get() &&
            refreshManager.getTotalRequestsInQueueForTest() == 0 &&
            refreshManager.refreshingTypeFlow.value == null
        }
        assertThat(qualityRefreshEntered.get()).isTrue()
        assertThat(nativeCrashReportedCount.get()).isEqualTo(crashCountBeforeQuality)
        assertThat(preview.needsRefreshWhenBuildReadyForTest()).isFalse()
      } finally {
        Bridge.setNativeCrash(false)
        preview.updateRefreshIndicatorCallbackForTests {}
      }
    } finally {
      preview.onDeactivate()
    }
  }

  @Test
  fun quickRefreshStillReinflatesAfterAbortedPendingBuildRefresh() = runTest {
    IndexingTestUtil.waitUntilIndexesAreReady(fixture.project)
    val previewPsiFile = createPreviewPsiFile()
    val rawSurface = NlSurfaceBuilder.builder(fixture.project, fixture.testRootDisposable, false).build()
    val surfaceSpy = spy(rawSurface)
    val cancelBeforeReinflate = AtomicBoolean(false)
    val skipRemoveModelsOnce = AtomicBoolean(false)
    doAnswer { invocation ->
        if (cancelBeforeReinflate.compareAndSet(true, false)) {
          throw CancellationException("Simulated cancellation before reinflate")
        }
        if (skipRemoveModelsOnce.compareAndSet(true, false)) {
          return@doAnswer Unit
        }
        invocation.callRealMethod()
      }
      .whenever(surfaceSpy)
      .removeModels(any())
    val delegatePreviewView = TestComposePreviewView(surfaceSpy)
    val nativeCrashReportedCount = AtomicInteger(0)
    val previewComposeView =
      object : ComposePreviewView by delegatePreviewView {
        override fun onLayoutlibNativeCrash(onLayoutlibReEnable: () -> Unit) {
          nativeCrashReportedCount.incrementAndGet()
        }
      }
    val preview = ComposePreviewRepresentation(previewPsiFile) { _, _, _, _, _, _ -> previewComposeView }
    val refreshManager = PreviewRefreshManager.getInstance(RenderAsyncActionExecutor.RenderingTopic.COMPOSE_PREVIEW)
    Disposer.register(fixture.testRootDisposable, preview)
    Disposer.register(fixture.testRootDisposable, surfaceSpy)
    val needsQualityChange = AtomicBoolean(false)
    val wasOptedIn = AnalyticsSettings.optedIn
    val loggedEvents = CopyOnWriteArrayList<PreviewRefreshEvent>()
    try {
      preview.setQualityManagerForTest(
        object : RenderQualityManager {
          override fun getTargetQuality(sceneManager: LayoutlibSceneManager) = 1f

          override fun needsQualityChange(sceneManager: LayoutlibSceneManager) = needsQualityChange.get()

          override fun needsQualityChange(surface: NlDesignSurface) = needsQualityChange.get()
        }
      )
      delayUntilCondition(100, timeout = 10.seconds) {
        preview.renderingBuildStatusFlowForTest().value == RenderingBuildStatus.NeedsBuild
      }
      preview.onActivate()
      flushInitialSetupAndClearPending(preview, refreshManager)

      // Render initial models while Ready.
      preview.renderingBuildStatusFlowForTest().value = RenderingBuildStatus.Ready
      val initialRender = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(completableDeferred = initialRender)
      withContext(Dispatchers.Default) { withTimeout(30.seconds) { initialRender.await() } }
      delayUntilCondition(50, timeout = 10.seconds) {
        surfaceSpy.sceneManagers.size == 2 &&
          refreshManager.getTotalRequestsInQueueForTest() == 0 &&
          refreshManager.refreshingTypeFlow.value == null
      }

      AnalyticsSettings.optedIn = true
      PreviewRefreshTracker.setInstanceForTest(
        surfaceSpy,
        PreviewRefreshTrackerForTest {
          if (it.result == PreviewRefreshEvent.RefreshResult.SUCCESS && it.previewRendersList.isNotEmpty()) {
            loggedEvents.add(it)
          }
        },
      )

      // 1. PROCEED_AND_INVALIDATE followed by Bridge.hasNativeCrash() early return and a QUALITY
      // refresh must preserve the reinflation requirement for the next QUICK refresh.
      surfaceSpy.sceneManagers.forEach { it.sceneRenderConfiguration.needsInflation.set(false) }
      preview.markNeedsRefreshWhenBuildReadyForTest()
      val crashCountBefore = nativeCrashReportedCount.get()
      Bridge.setNativeCrash(true)
      try {
        val crashRefresh = CompletableDeferred<Unit>()
        preview.requestRefreshForTest(completableDeferred = crashRefresh)
        withContext(Dispatchers.Default) { withTimeout(10.seconds) { crashRefresh.await() } }
        assertThat(nativeCrashReportedCount.get()).isGreaterThan(crashCountBefore)
        assertThat(preview.needsRefreshWhenBuildReadyForTest()).isFalse()
      } finally {
        Bridge.setNativeCrash(false)
      }

      needsQualityChange.set(true)
      val qualityRefresh = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUALITY, completableDeferred = qualityRefresh)
      withContext(Dispatchers.Default) { withTimeout(10.seconds) { qualityRefresh.join() } }
      delayUntilCondition(50, timeout = 10.seconds) {
        refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
      }
      needsQualityChange.set(false)
      loggedEvents.clear()

      val quickAfterCrash = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = quickAfterCrash)
      withContext(Dispatchers.Default) { withTimeout(30.seconds) { quickAfterCrash.await() } }
      delayUntilCondition(50, timeout = 10.seconds) {
        loggedEvents.isNotEmpty() && refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
      }
      val afterCrashEvent = loggedEvents.single()
      assertThat(afterCrashEvent.previewRendersList).hasSize(2)
      assertThat(afterCrashEvent.previewRendersList.all { it.inflate }).isTrue()
      loggedEvents.clear()

      // 2. Cancellation inside doRefreshSync before SurfacePreviewsUpdate sets needsInflation must
      // restore the reinflation flag so the next QUICK refresh still reinflates.
      surfaceSpy.sceneManagers.forEach { it.sceneRenderConfiguration.needsInflation.set(false) }
      preview.markNeedsRefreshWhenBuildReadyForTest()
      cancelBeforeReinflate.set(true)
      val cancelledRefresh = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = cancelledRefresh)
      withContext(Dispatchers.Default) { withTimeout(10.seconds) { cancelledRefresh.join() } }
      delayUntilCondition(50, timeout = 10.seconds) {
        refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
      }
      assertThat(cancelBeforeReinflate.get()).isFalse()
      assertThat(loggedEvents).isEmpty()
      assertThat(surfaceSpy.sceneManagers.none { it.sceneRenderConfiguration.needsInflation.get() }).isTrue()

      val quickAfterCancel = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = quickAfterCancel)
      withContext(Dispatchers.Default) { withTimeout(30.seconds) { quickAfterCancel.await() } }
      delayUntilCondition(50, timeout = 10.seconds) {
        loggedEvents.isNotEmpty() && refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
      }
      val afterCancelEvent = loggedEvents.single()
      assertThat(afterCancelEvent.previewRendersList).hasSize(2)
      assertThat(afterCancelEvent.previewRendersList.all { it.inflate }).isTrue()
      loggedEvents.clear()

      // 3. consumeIfReady (NeedsBuild -> Ready) followed by Bridge.hasNativeCrash() early return
      // must also preserve reinflation for the next QUICK refresh.
      surfaceSpy.sceneManagers.forEach { it.sceneRenderConfiguration.needsInflation.set(false) }
      preview.renderingBuildStatusFlowForTest().value = RenderingBuildStatus.NeedsBuild
      val deferredQuick = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = deferredQuick)
      withContext(Dispatchers.Default) { withTimeout(10.seconds) { deferredQuick.await() } }
      assertThat(preview.needsRefreshWhenBuildReadyForTest()).isTrue()

      val crashCountBeforeEdge = nativeCrashReportedCount.get()
      Bridge.setNativeCrash(true)
      try {
        preview.renderingBuildStatusFlowForTest().value = RenderingBuildStatus.Ready
        delayUntilCondition(50, timeout = 10.seconds) {
          nativeCrashReportedCount.get() > crashCountBeforeEdge &&
            !preview.needsRefreshWhenBuildReadyForTest() &&
            refreshManager.getTotalRequestsInQueueForTest() == 0 &&
            refreshManager.refreshingTypeFlow.value == null
        }
      } finally {
        Bridge.setNativeCrash(false)
      }

      val quickAfterConsumeIfReadyAbort = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = quickAfterConsumeIfReadyAbort)
      withContext(Dispatchers.Default) { withTimeout(30.seconds) { quickAfterConsumeIfReadyAbort.await() } }
      delayUntilCondition(50, timeout = 10.seconds) {
        loggedEvents.isNotEmpty() && refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
      }
      val afterEdgeAbortEvent = loggedEvents.single()
      assertThat(afterEdgeAbortEvent.previewRendersList).hasSize(2)
      assertThat(afterEdgeAbortEvent.previewRendersList.all { it.inflate }).isTrue()
      loggedEvents.clear()

      // Control: a subsequent QUICK refresh with no consumed pending build refresh skips reinflation.
      surfaceSpy.sceneManagers.forEach { it.sceneRenderConfiguration.needsInflation.set(false) }
      preview.invalidate()
      val quickControl = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(type = ComposePreviewRefreshType.QUICK, completableDeferred = quickControl)
      withContext(Dispatchers.Default) { withTimeout(30.seconds) { quickControl.await() } }
      delayUntilCondition(50, timeout = 10.seconds) {
        loggedEvents.isNotEmpty() && refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
      }
      val controlEvent = loggedEvents.single()
      assertThat(controlEvent.previewRendersList).hasSize(2)
      assertThat(controlEvent.previewRendersList.none { it.inflate }).isTrue()

      // 4. Incomplete doRefreshSync returning false normally (0 elements while models remain on
      // surface) must restore invalidated alongside needsReinflateAfterBuild so a subsequent
      // non-invalidating refresh still runs needsFullRefresh and cleans up stale models.
      preview.markNeedsRefreshWhenBuildReadyForTest()
      skipRemoveModelsOnce.set(true)
      preview.composePreviewFlowManager.toRenderPreviewElementsFlowForTest().value = FlowableCollection.Present(emptyList())
      delayUntilCondition(50, timeout = 10.seconds) {
        !skipRemoveModelsOnce.get() &&
          preview.renderedPreviewElementsInstancesFlowForTest().value ==
            FlowableCollection.Present(emptyList<PsiComposePreviewElementInstance>()) &&
          refreshManager.getTotalRequestsInQueueForTest() == 0 &&
          refreshManager.refreshingTypeFlow.value == null
      }
      assertThat(surfaceSpy.models).hasSize(2)
      assertThat(preview.isInvalid()).isTrue()

      val cleanupRefresh = CompletableDeferred<Unit>()
      preview.requestRefreshForTest(type = ComposePreviewRefreshType.NORMAL, completableDeferred = cleanupRefresh)
      withContext(Dispatchers.Default) { withTimeout(30.seconds) { cleanupRefresh.await() } }
      delayUntilCondition(50, timeout = 10.seconds) {
        refreshManager.getTotalRequestsInQueueForTest() == 0 && refreshManager.refreshingTypeFlow.value == null
      }
      assertThat(surfaceSpy.models).isEmpty()
      assertThat(preview.isInvalid()).isFalse()
    } finally {
      cancelBeforeReinflate.set(false)
      skipRemoveModelsOnce.set(false)
      PreviewRefreshTracker.cleanAfterTesting(surfaceSpy)
      AnalyticsSettings.optedIn = wasOptedIn
      preview.onDeactivate()
    }
  }

  // Regression test for b/585465669
  @Test
  fun enterFocusModeWithMultiplePreviewsCallsZoomToFitOnlyAfterFiltering() {
    // Spy on the design surface and its zoom controller to observe when zoomToFit is invoked.
    val surface = NlSurfaceBuilder.builder(fixture.project, fixture.testRootDisposable, false).build()
    val surfaceSpy = spy(surface)
    Disposer.register(fixture.testRootDisposable, surfaceSpy)

    val zoomControllerSpy = spy(surface.zoomController)
    whenever(surfaceSpy.zoomController).thenReturn(zoomControllerSpy)

    // Record the scene manager count each time zoomToFit is called.
    val sceneManagerCountsAtZoomToFit = CopyOnWriteArrayList<Int>()
    runComposePreviewRepresentationTest(mainSurface = surfaceSpy) {
      // Compile and render both previews in Default mode.
      val preview = createPreviewAndCompile(expectedModelCount = 2)
      assertThat(surfaceSpy.sceneManagers).hasSize(2)

      // Select the first preview element to focus and flush the EDT so the initial Default-mode zoomToFit finishes before recording.
      val focusedElement = surfaceSpy.models.mapNotNull { model -> model.dataProvider?.previewElement() }.first()
      waitForAllRefreshesToFinish(30.seconds)
      withContext(Dispatchers.EDT) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }
      composeView.hasRendered = false
      val hasRenderedStatesAtZoomToFit = CopyOnWriteArrayList<Boolean>()
      whenever(zoomControllerSpy.zoomToFit()).thenAnswer { invocation ->
        hasRenderedStatesAtZoomToFit.add(composeView.hasRendered)
        sceneManagerCountsAtZoomToFit.add(surfaceSpy.sceneManagers.size)
        invocation.callRealMethod()
      }
      clearInvocations(zoomControllerSpy)
      sceneManagerCountsAtZoomToFit.clear()

      // Pause addModelsWithoutRender in the Focus-mode filtering refresh (which runs on Dispatchers.Default after removeModels has
      // already shrunk surface.sceneManagers to 1, but before rendering and onAfterRender complete) until onEnter(PreviewMode.Focus)
      // has shown Focus mode on the EDT.
      doAnswer { invocation ->
          runBlocking { delayUntilCondition(50, timeout = 5.seconds) { composeView.focusMode != null } }
          invocation.callRealMethod()
        }
        .whenever(surfaceSpy)
        .addModelsWithoutRender(any())

      // Enter Focus mode while 2 previews are rendered and wait for the filtering refresh to complete.
      setModeAndWaitForRefresh(PreviewMode.Focus(focusedElement), waitForRefresh = true) {
        composeView.focusMode != null && surfaceSpy.sceneManagers.size == 1 && sceneManagerCountsAtZoomToFit.isNotEmpty()
      }
      waitForAllRefreshesToFinish(30.seconds)
      withContext(Dispatchers.EDT) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

      assertThat(sceneManagerCountsAtZoomToFit).doesNotContain(2)
      assertThat(hasRenderedStatesAtZoomToFit).doesNotContain(false)
      assertThat(hasRenderedStatesAtZoomToFit.toSet()).containsExactly(true)
      assertThat(sceneManagerCountsAtZoomToFit.toSet()).containsExactly(1)
      verify(zoomControllerSpy, atLeastOnce()).zoomToFit()
      val resizePanel = assertNotNull(composeView.focusMode?.component?.findDescendant<ResizePanel>())
      assertThat(resizePanel.getCurrentPreviewElementForTest()).isEqualTo(focusedElement)
    }
  }

  @Test
  fun previewsWithExpandInDeviceSpecAreRenderedExpanded() {
    runComposePreviewRepresentationTest(createExpandPreviewPsiFile()) {
      val loggedEvents = CopyOnWriteArrayList<PreviewRefreshEvent>()
      try {
        AnalyticsSettings.optedIn = true
        PreviewRefreshTracker.setInstanceForTest(
          mainSurface,
          PreviewRefreshTrackerForTest {
            if (it.result == PreviewRefreshEvent.RefreshResult.SUCCESS && it.previewRendersList.isNotEmpty()) {
              loggedEvents.add(it)
            }
          },
        )
        createPreviewAndCompile(expectedModelCount = 4)

        val renderingModeByPreview =
          mainSurface.sceneManagers.associate {
            it.model.dataProvider?.previewElement()?.methodFqn?.substringAfterLast('.') to it.sceneRenderConfiguration.renderingMode
          }
        assertThat(renderingModeByPreview)
          .containsExactlyEntriesIn(
            mapOf(
              "PreviewNotExpanded" to RenderingMode.SHRINK,
              "PreviewExpandedVertically" to RenderingMode.V_SCROLL,
              "PreviewExpandedHorizontally" to RenderingMode.H_SCROLL,
              "PreviewWithWindowPosture" to RenderingMode.SHRINK,
            )
          )
        waitForAllRefreshesToFinish(30.seconds)
        waitForCondition(5.seconds) { loggedEvents.isNotEmpty() }
        val initialExpandAxes =
          loggedEvents.first().previewRendersList.filter { it.hasDeviceSpecRenderInfo() }.map { it.deviceSpecRenderInfo.expandAxis }
        assertThat(initialExpandAxes)
          .containsExactly(
            PreviewRefreshEvent.SinglePreviewRender.DeviceSpecRenderInfo.ExpandAxis.VERTICAL,
            PreviewRefreshEvent.SinglePreviewRender.DeviceSpecRenderInfo.ExpandAxis.HORIZONTAL,
          )
        fun sceneManager(previewName: String) =
          mainSurface.sceneManagers.single { it.model.dataProvider?.previewElement()?.methodFqn == "TestKt.$previewName" }
        val expandedSceneManager = sceneManager("PreviewExpandedVertically")
        val uiToolingWithoutPreviewDeviceSpec = object : ClassLoader(null) {}

        // With a ui-tooling that does not support expand, the preview is not expanded and a warning is logged.
        onRenderTaskCreated(expandedSceneManager, uiToolingWithoutPreviewDeviceSpec).let { (task, logger) ->
          verify(task).setRenderingMode(RenderingMode.SHRINK)
          assertThat(logger.messages.single().html)
            .contains(
              "expand, maxHeight in the device spec require a newer version of androidx.compose.ui:ui-tooling; rendering at device size."
            )
        }
        // Previews with decorations fall back to the device size.
        onRenderTaskCreated(sceneManager("PreviewExpandedHorizontally"), uiToolingWithoutPreviewDeviceSpec).let { (task, logger) ->
          verify(task).setRenderingMode(RenderingMode.NORMAL)
          assertThat(logger.messages.single().html)
            .contains("expand in the device spec requires a newer version of androidx.compose.ui:ui-tooling; rendering at device size.")
        }
        // With a ui-tooling that supports expand, the preview is expanded. Parameter names are matched ignoring case.
        onRenderTaskCreated(expandedSceneManager, uiToolingClassLoader("EXPAND,maxHeight")).let { (task, logger) ->
          verify(task).setRenderingMode(RenderingMode.V_SCROLL)
          assertThat(logger.messages).isEmpty()
        }
        // Other unsupported parameters are reported, and do not prevent expanding.
        onRenderTaskCreated(expandedSceneManager, uiToolingClassLoader("expand")).let { (task, logger) ->
          verify(task).setRenderingMode(RenderingMode.V_SCROLL)
          assertThat(logger.messages.single().html)
            .contains("maxHeight in the device spec requires a newer version of androidx.compose.ui:ui-tooling and will be ignored.")
        }
        onRenderTaskCreated(sceneManager("PreviewWithWindowPosture"), uiToolingClassLoader("expand")).let { (task, logger) ->
          verify(task).setRenderingMode(RenderingMode.SHRINK)
          assertThat(logger.messages.single().html)
            .contains("windowPosture in the device spec requires a newer version of androidx.compose.ui:ui-tooling and will be ignored.")
        }
        // The supported parameters are not queried for device specs without ui-tooling parameters.
        onRenderTaskCreated(sceneManager("PreviewNotExpanded"), uiToolingWithoutPreviewDeviceSpec).let { (task, logger) ->
          verify(task, never()).classLoader
          verify(task).setRenderingMode(RenderingMode.SHRINK)
          assertThat(logger.messages).isEmpty()
        }

        val expandedElement =
          mainSurface.models.mapNotNull { it.dataProvider?.previewElement() }.single { it.methodFqn == "TestKt.PreviewExpandedVertically" }
        assertThat(runReadAction { expandedSceneManager.model.file.text })
          .contains("tools:device=\"spec:width=411dp,height=891dp,expand=vertical,maxHeight=2000dp\"")

        waitForAllRefreshesToFinish(30.seconds)
        loggedEvents.clear()
        setModeAndWaitForRefresh(PreviewMode.Interactive(expandedElement))
        val interactiveSceneManager = mainSurface.sceneManagers.single()
        assertThat(interactiveSceneManager.sceneRenderConfiguration.renderingMode).isEqualTo(RenderingMode.SHRINK)
        val interactiveXml = runReadAction { interactiveSceneManager.model.file.text }
        assertThat(interactiveXml).contains("tools:device=\"spec:width=411dp,height=891dp\"")
        assertThat(interactiveXml).doesNotContain("expand=")
        assertThat(interactiveXml).doesNotContain("maxHeight=")
        waitForCondition(5.seconds) { loggedEvents.isNotEmpty() }
        // Interactive previews strip expand/maxHeight, so DeviceSpecRenderInfo must not report expand metrics.
        assertThat(loggedEvents.flatMap { it.previewRendersList }.any { it.hasDeviceSpecRenderInfo() }).isFalse()
        // Interactive previews are not expanded, so there is nothing to fall back from or to warn about.
        onRenderTaskCreated(interactiveSceneManager, uiToolingWithoutPreviewDeviceSpec).let { (task, logger) ->
          verify(task, never()).classLoader
          verify(task).setRenderingMode(RenderingMode.SHRINK)
          assertThat(logger.messages).isEmpty()
        }

        setModeAndWaitForRefresh(PreviewMode.Default())
        val restoredSceneManager = sceneManager("PreviewExpandedVertically")
        assertThat(restoredSceneManager.sceneRenderConfiguration.renderingMode).isEqualTo(RenderingMode.V_SCROLL)
        assertThat(runReadAction { restoredSceneManager.model.file.text })
          .contains("tools:device=\"spec:width=411dp,height=891dp,expand=vertical,maxHeight=2000dp\"")
      } finally {
        PreviewRefreshTracker.cleanAfterTesting(mainSurface)
        AnalyticsSettings.optedIn = false
      }
    }
  }

  /**
   * Calls the `onRenderTaskCreated` of [sceneManager] with a [RenderTask] using [classLoader] and a new [RenderLogger], and returns both.
   */
  private fun onRenderTaskCreated(sceneManager: LayoutlibSceneManager, classLoader: ClassLoader): Pair<RenderTask, RenderLogger> {
    val task = mock<RenderTask>()
    whenever(task.classLoader).thenReturn(classLoader)
    val logger = RenderLogger()
    sceneManager.sceneRenderConfiguration.onRenderTaskCreated!!.invoke(task, logger)
    return task to logger
  }

  /**
   * Returns a [ClassLoader] with an `androidx.compose.ui.tooling.PreviewDeviceSpec` class declaring [supportedParameters] in its
   * `SUPPORTED_PARAMETERS` constant, equivalent to:
   * ```java
   * package androidx.compose.ui.tooling;
   *
   * public final class PreviewDeviceSpec {
   *   public static final String SUPPORTED_PARAMETERS = "<supportedParameters>";
   * }
   * ```
   */
  private fun uiToolingClassLoader(supportedParameters: String): ClassLoader {
    val classWriter = ClassWriter(0)
    classWriter.visit(
      Opcodes.V17,
      Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER,
      "androidx/compose/ui/tooling/PreviewDeviceSpec",
      null,
      "java/lang/Object",
      null,
    )
    classWriter
      .visitField(
        Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_STATIC,
        "SUPPORTED_PARAMETERS",
        "Ljava/lang/String;",
        null,
        supportedParameters,
      )
      .visitEnd()
    classWriter.visitEnd()
    val classBytes = classWriter.toByteArray()
    return object : ClassLoader(null) {
      override fun getResourceAsStream(name: String?): InputStream? =
        if (name == "androidx/compose/ui/tooling/PreviewDeviceSpec.class") ByteArrayInputStream(classBytes) else null
    }
  }

  @Test
  fun testWithoutExpandParameters() {
    assertThat(withoutExpandParameters("")).isEqualTo("")
    assertThat(withoutExpandParameters("id:pixel_7")).isEqualTo("id:pixel_7")
    assertThat(withoutExpandParameters("spec:width=411dp,height=891dp")).isEqualTo("spec:width=411dp,height=891dp")
    assertThat(withoutExpandParameters(" SPEC:width=411dp,height=891dp ")).isEqualTo(" SPEC:width=411dp,height=891dp ")
    assertThat(withoutExpandParameters("spec:width=227dp,height=227dp,isRound=true,expand=vertical"))
      .isEqualTo("spec:width=227dp,height=227dp,isRound=true")
    assertThat(withoutExpandParameters(" SPEC:parent=pixel_7,windowPosture=tabletop,EXPAND=horizontal,MaxWidth=1200dp,maxHeight=2000dp "))
      .isEqualTo("spec:parent=pixel_7,windowPosture=tabletop")
  }

  private fun createExpandPreviewPsiFile(): PsiFile = runWriteActionAndWait {
    fixture.addFileToProjectAndInvalidate(
      "Test.kt",
      // language=kotlin
      """
      import androidx.compose.ui.tooling.preview.Preview
      import androidx.compose.runtime.Composable

      @Composable
      @Preview(device = "spec:width=411dp,height=891dp")
      fun PreviewNotExpanded() {
      }

      @Composable
      @Preview(device = "spec:width=411dp,height=891dp,expand=vertical,maxHeight=2000dp")
      fun PreviewExpandedVertically() {
      }

      @Composable
      @Preview(showSystemUi = true, device = "spec:width=411dp,height=891dp,expand=horizontal")
      fun PreviewExpandedHorizontally() {
      }

      @Composable
      @Preview(device = "spec:width=411dp,height=891dp,windowPosture=tabletop")
      fun PreviewWithWindowPosture() {
      }
      """
        .trimIndent(),
    )
  }

  private fun runComposePreviewRepresentationTest(
    previewPsiFile: PsiFile = createPreviewPsiFile(),
    mainSurface: NlDesignSurface = NlSurfaceBuilder.builder(fixture.project, fixture.testRootDisposable, false).build(),
    block: suspend ComposePreviewRepresentationTestContext.() -> Unit,
  ) = runTest {
    val context =
      ComposePreviewRepresentationTestContext(
        scope = backgroundScope,
        previewPsiFile,
        mainSurface,
        fixture,
        logger,
        projectRule.buildSystemServices,
      )
    try {
      context.block()
    } finally {
      context.cleanup()
    }
  }

  private fun createPreviewPsiFile(): PsiFile {
    return runWriteActionAndWait {
      fixture.addFileToProjectAndInvalidate(
        "Test.kt",
        // language=kotlin
        """
        import androidx.compose.ui.tooling.preview.Devices
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.runtime.Composable

        @Composable
        @Preview
        fun Preview1() {
        }

        @Composable
        @Preview(name = "preview2", apiLevel = 12, group = "groupA", showBackground = true)
        fun Preview2() {
        }
        """
          .trimIndent(),
      )
    }
  }

  /** Wrapper class to perform operations and expose properties that are common to most tests in this test class. */
  private class ComposePreviewRepresentationTestContext(
    val scope: CoroutineScope,
    val previewPsiFile: PsiFile,
    val mainSurface: NlDesignSurface,
    private val fixture: CodeInsightTestFixture,
    private val logger: Logger,
    val buildSystemServices: FakeBuildSystemFilePreviewServices,
  ) {

    private lateinit var preview: ComposePreviewRepresentation

    lateinit var composeView: TestComposePreviewView

    lateinit var uiDataProvider: UiDataProvider

    private lateinit var newModelAddedLatch: CountDownLatch

    init {
      scope.launch {
        mainSurface.modelChanged.collect { models ->
          val id = UUID.randomUUID().toString().substring(0, 5)
          logger.info("modelChanged ($id)")
          repeat(models.size) { newModelAddedLatch.countDown() }
        }
      }
    }

    suspend fun createPreviewAndCompile(
      previewOverride: ComposePreviewRepresentation? = null,
      expectedModelCount: Int = 2,
      onRefreshCompletedCallback: () -> Unit = {},
    ): ComposePreviewRepresentation {
      newModelAddedLatch = CountDownLatch(expectedModelCount)
      composeView = TestComposePreviewView(mainSurface, onRefreshCompletedCallback)
      preview =
        previewOverride
          ?: ComposePreviewRepresentation(previewPsiFile) { _, _, _, provider, _, _ ->
            uiDataProvider = provider
            composeView
          }
      Disposer.register(fixture.testRootDisposable, preview)
      withContext(Dispatchers.Default) {
        logger.info("compile")
        buildSystemServices.simulateArtifactBuild(ProjectSystemBuildManager.BuildStatus.SUCCESS)
        logger.info("activate")
        preview.onActivate()

        newModelAddedLatch.await()
        delayWhileRefreshingOrDumb(preview)
      }
      return preview
    }

    suspend fun setModeAndWaitForRefresh(
      previewMode: PreviewMode,
      waitForRefresh: Boolean = true,
      // In addition to refresh, we can wait for another condition before returning.
      additionalCondition: () -> Boolean = { true },
    ) {
      waitForAllRefreshesToFinish(30.seconds)
      var refresh = !waitForRefresh
      if (waitForRefresh) {
        composeView.refreshCompletedListeners.add { refresh = true }
      }
      preview.setMode(previewMode)
      delayUntilCondition(250, timeout = 5.seconds) { refresh && additionalCondition() }
    }

    suspend fun delayWhileRefreshingOrDumb(preview: ComposePreviewRepresentation) {
      delayUntilCondition(250) { !(preview.status().isRefreshing || DumbService.getInstance(fixture.project).isDumb) }
    }

    fun cleanup() {
      if (::preview.isInitialized) {
        preview.onDeactivate()
      }
    }
  }
}
