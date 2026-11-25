/*
 * Copyright (C) 2019 The Android Open Source Project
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

import android.graphics.drawable.AnimationDrawable
import android.widget.ImageView
import com.android.SdkConstants
import com.android.annotations.concurrency.UiThread
import com.android.tools.adtui.workbench.WorkBench
import com.android.tools.configurations.ConfigurationListener
import com.android.tools.idea.common.editor.DEFAULT_MODEL_PROVIDER
import com.android.tools.idea.common.editor.DesignToolsSplitEditor
import com.android.tools.idea.common.editor.DesignerEditor
import com.android.tools.idea.common.editor.DesignerEditorPanel
import com.android.tools.idea.common.editor.ModelProvider
import com.android.tools.idea.common.model.ModelListener
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.common.surface.DesignSurface
import com.android.tools.idea.common.surface.DesignSurfaceListener
import com.android.tools.idea.common.surface.DesignSurfaceSettings
import com.android.tools.idea.common.type.DesignerEditorFileType
import com.android.tools.idea.configurations.ConfigurationManager
import com.android.tools.idea.rendering.AndroidBuildTargetReference
import com.android.tools.idea.uibuilder.actions.DrawableScreenViewProvider
import com.android.tools.idea.uibuilder.model.NlComponentRegistrar
import com.android.tools.idea.uibuilder.scene.LayoutlibSceneManager
import com.android.tools.idea.uibuilder.surface.NlDesignSurface
import com.android.tools.idea.uibuilder.surface.NlScreenViewProvider
import com.android.tools.idea.uibuilder.surface.NlSurfaceBuilder
import com.android.tools.idea.uibuilder.type.AdaptiveIconFileType
import com.android.tools.idea.uibuilder.type.AnimatedImageFileType
import com.android.tools.idea.uibuilder.type.AnimatedStateListFileType
import com.android.tools.idea.uibuilder.type.AnimatedStateListTempFileType
import com.android.tools.idea.uibuilder.type.AnimatedVectorFileType
import com.android.tools.idea.uibuilder.type.AnimationListFileType
import com.android.tools.idea.uibuilder.type.DrawableFileType
import com.android.tools.idea.uibuilder.type.getPreviewConfig
import com.android.tools.rendering.RenderResult
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.EdtExecutorService
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer
import javax.swing.JPanel
import org.jetbrains.android.uipreview.AndroidEditorSettings

private const val WORKBENCH_NAME = "DESIGN_FILES_PREVIEW_EDITOR"

const val DESIGN_FILES_PREVIEW_EDITOR_ID = "android-preview-designer"

/**
 * [DesignerEditor] containing a [NlDesignSurface] without a border layer and a [WorkBench] without any tool windows. It should be used as
 * the preview portion of [DesignToolsSplitEditor] and to open non-editable [DesignerEditorFileType] files, such as fonts and drawables.
 */
class DesignFilesPreviewEditor(file: VirtualFile, project: Project, fileType: DesignerEditorFileType) :
  DesignerEditor(file, project, fileType) {

  // Used when previewing animated selector file, to provide the required data for
  // AnimatedSelectorToolbar.
  private var animatedSelectorModel: AnimatedSelectorModel? = null
  private var currentAnimationToolbar: AnimationToolbar? = null

  override fun getEditorId() = DESIGN_FILES_PREVIEW_EDITOR_ID

  @UiThread
  override fun createEditorPanel(): DesignerEditorPanel {
    val workBench = WorkBench<DesignSurface<*>>(myProject, WORKBENCH_NAME, this, this)
    val surface: (panel: DesignerEditorPanel) -> DesignSurface<*> = {
      NlSurfaceBuilder.builder(myProject, this)
        .setActionManagerProvider { surface -> PreviewEditorActionManagerProvider(surface as NlDesignSurface, fileType) }
        .build()
        .apply {
          val screenViewProvider =
            when (fileType) {
              is AdaptiveIconFileType,
              is DrawableFileType -> {
                val lastBackgroundType = DesignSurfaceSettings.getInstance(project).surfaceState.loadDrawableBackgroundType(project, file!!)
                DrawableScreenViewProvider(lastBackgroundType)
              }
              else -> NlScreenViewProvider.RENDER
            }
          setScreenViewProvider(screenViewProvider, false)
        }
    }

    val modelProvider = if (fileType is AnimatedStateListFileType) MyAnimatedSelectorModelProvider() else DEFAULT_MODEL_PROVIDER

    return DesignerEditorPanel(
      this,
      myProject,
      myFile,
      workBench,
      surface,
      NlComponentRegistrar,
      modelProvider,
      { emptyList() },
      { panel, model -> addAnimationToolbar(panel, model) },
      AndroidEditorSettings.getInstance().globalState.preferredDrawableSurfaceState(),
    )
  }

  private inner class MyAnimatedSelectorModelProvider : ModelProvider {
    override fun createModel(
      parentDisposable: Disposable,
      project: Project,
      buildTarget: AndroidBuildTargetReference,
      componentRegistrar: Consumer<NlComponent>,
      file: VirtualFile,
    ): NlModel {
      val config = ConfigurationManager.getOrCreateInstance(buildTarget.module).getPreviewConfig(file)
      animatedSelectorModel =
        WriteCommandAction.runWriteCommandAction(
          project,
          Computable { AnimatedSelectorModel(file, parentDisposable, project, buildTarget, componentRegistrar, config) },
        )
      return animatedSelectorModel!!.getNlModel()
    }
  }

  private fun addAnimationToolbar(panel: DesignerEditorPanel, model: NlModel?): JPanel? {
    currentAnimationToolbar?.let { Disposer.dispose(it) }
    currentAnimationToolbar = null
    panel.setAnimationToolbar(null)

    val surface = panel.surface
    var animationListListener: AnimationListListener? = null
    val selectorModel = if (model?.type is AnimatedStateListTempFileType) animatedSelectorModel else null
    val toolbar =
      if (selectorModel != null) {
        val selectorListener = AnimatedSelectorListener(surface, selectorModel)
        animationListListener = selectorListener.animationListDelegate
        AnimatedSelectorToolbar.createToolbar(this, selectorModel, selectorListener, 16, 0L)
      } else if (model?.type is AnimatedVectorFileType || model?.type is AnimatedImageFileType) {
        // If opening an animated vector or image, add an unlimited animation bar
        AnimationToolbar.createUnlimitedAnimationToolbar(this, AnimatedDrawableListener(surface), 16, 0L)
      } else if (model?.type is AnimationListFileType) {
        // If opening an animation list, add an animation bar with progress.
        // modelsChanged fires before the initial render finishes, so duration and oneShot metadata
        // are synced asynchronously via ModelListener once inflation completes.
        val listener = AnimationListListener(surface)
        animationListListener = listener
        AnimationToolbar.createAnimationToolbar(this, listener, 16, 0, 0L)
      } else {
        null
      }
    panel.setAnimationToolbar(toolbar)
    if (toolbar != null) {
      currentAnimationToolbar = toolbar
      Disposer.register(toolbar) {
        if (currentAnimationToolbar === toolbar) {
          currentAnimationToolbar = null
          panel.setAnimationToolbar(null)
        }
      }
      if (animationListListener != null && model != null) {
        val syncMetadata = {
          val isAnimationList =
            !toolbar.isDisposed &&
              !model.isDisposed &&
              !model.project.isDisposed &&
              (selectorModel == null || selectorModel.getCurrentPreviewOptionTagName() == SdkConstants.TAG_ANIMATION_LIST)
          if (isAnimationList) {
            animationListListener.syncDrawableMetadata(toolbar)
          }
        }
        if (selectorModel != null) {
          selectorModel.setOptionWriteListener(onBeforeUnlock = { animationListListener.invalidatePendingRender() }) {
            (surface.model?.let { surface.getSceneManager(it) } as? LayoutlibSceneManager)?.let {
              if (it.renderResult == null || it.sceneRenderConfiguration.needsInflation.get()) {
                it.requestRender()
              } else {
                // If inflation finished before pendingOptionWrites decremented, sync metadata now.
                syncMetadata()
              }
            }
          }
          Disposer.register(toolbar) { selectorModel.setOptionWriteListener(null, null) }
        }
        val modelListener =
          object : ModelListener {
            override fun modelChanged(model: NlModel) {
              animationListListener.onModelChanged(toolbar, resetToolbarMetadata = selectorModel == null)
            }

            override fun modelDerivedDataChanged(model: NlModel) {
              syncMetadata()
            }
          }
        model.addListener(modelListener)
        Disposer.register(toolbar) { model.removeListener(modelListener) }
        val surfaceListener =
          object : DesignSurfaceListener {
            override fun modelRendered(surface: DesignSurface<*>) {
              val sceneManager = surface.model?.let { surface.getSceneManager(it) } as? LayoutlibSceneManager ?: return
              // modelDerivedDataChanged only fires on successful inflation; sync failed renders so Play/COMPLETE resets cleanly.
              if (sceneManager.isRenderSessionUnavailable() || sceneManager.renderResult?.renderResult?.isSuccess != true) {
                syncMetadata()
              }
            }
          }
        surface.addListener(surfaceListener)
        Disposer.register(toolbar) { surface.removeListener(surfaceListener) }
        syncMetadata()
      }
      myProject.messageBus
        .connect(toolbar)
        .subscribe(
          FileEditorManagerListener.FILE_EDITOR_MANAGER,
          object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) {
              if ((event.oldEditor as? DesignToolsSplitEditor)?.designerEditor == this@DesignFilesPreviewEditor) {
                // pause the animation when this editor loses the focus.
                if (toolbar.getPlayStatus() == PlayStatus.PLAY) {
                  toolbar.pause()
                }
              } else if ((event.newEditor as? DesignToolsSplitEditor)?.designerEditor == this@DesignFilesPreviewEditor) {
                // Needs to reinflate when grabbing the focus back. This makes sure the elapsed
                // frame time is correct when animation resuming.
                toolbar.forceElapsedReset = true
              }
            }
          },
        )
      val configurationChangeListener = ConfigurationListener { flags ->
        if ((flags and ConfigurationListener.CFG_THEME) > 0) {
          // Reset the toolbar on configuration change (may be fired off EDT by NlModel.updateTheme)
          val resetTask = Runnable {
            if (!toolbar.isDisposed) {
              toolbar.setFrameMs(0)
            }
          }
          if (ApplicationManager.getApplication().isDispatchThread) {
            resetTask.run()
          } else {
            EdtExecutorService.getInstance().execute(resetTask)
          }
        }
        return@ConfigurationListener true
      }
      surface.configurations.firstOrNull()?.let {
        it.addListener(configurationChangeListener)
        // Remove the listener when disposing the toolbar, so neither the configuration nor the toolbar leaks
        Disposer.register(toolbar) { it.removeListener(configurationChangeListener) }
      }
    }
    return toolbar
  }

  override fun getName() = "Design"
}

/**
 * The [com.android.tools.idea.common.editor.ActionManager] for [DesignFilesPreviewEditor]. This gives the chance to have different actions
 * depends on the give [fileType].
 */
class PreviewEditorActionManagerProvider(surface: NlDesignSurface, private val fileType: DesignerEditorFileType?) :
  NlActionManager(surface) {
  override fun getSceneViewContextToolbarOverflowActions(): List<AnAction> {
    return when (fileType) {
      is AnimatedImageFileType,
      is AnimatedStateListFileType,
      is AnimatedStateListTempFileType,
      is AnimatedVectorFileType,
      is AnimationListFileType -> emptyList()
      else -> super.getSceneViewContextToolbarOverflowActions()
    }
  }
}

/** Animation listener for <animated-vector> or <animated-image>. */
private class AnimatedDrawableListener(val surface: DesignSurface<*>) : AnimationListener {
  override fun animateTo(controller: AnimationController, framePositionMs: Long) {
    (surface.model?.let { surface.getSceneManager(it) } as? LayoutlibSceneManager)?.let {
      // Some frames may be dropped as consequence of the queueing/scheduling logic in the render
      // pipeline, but this is acceptable when playing the animation.
      it.sceneRenderConfiguration.elapsedFrameTimeMs = framePositionMs.coerceAtLeast(0L)
      if (framePositionMs <= 0L || controller.forceElapsedReset) {
        it.sceneRenderConfiguration.needsInflation.set(true)
        if (framePositionMs > 0L) controller.forceElapsedReset = false
      }
      it.requestRender()
    }
  }
}

/** Animation listener for <animation-list>. */
private class AnimationListListener(
  val surface: DesignSurface<*>,
  private val isPreviewUpdatePending: () -> Boolean = { false },
) : AnimationListener {
  private class CachedDrawableState(
    val drawableRef: WeakReference<AnimationDrawable>,
    val frameEndTimesMs: LongArray,
    val totalDurationMs: Long,
    val isOneShot: Boolean,
    @Volatile var lastRequestedIndex: Int,
    @Volatile var isMetadataSynced: Boolean = false,
  )

  @Volatile private var cachedState: CachedDrawableState? = null
  private val requestSequence = AtomicLong(0L)

  fun clearCache() {
    cachedState = null
  }

  fun onModelChanged(controller: AnimationController, resetToolbarMetadata: Boolean) {
    clearCache()
    if (!resetToolbarMetadata) return
    runOnEdt(controller) {
      if (cachedState == null) {
        if (controller.getMaxTimeMs() > 0L) {
          controller.setMaxTimeMs(0L)
        }
        if (!controller.isLooping()) {
          controller.setLooping(true)
        }
        if (controller.getPlayStatus() == PlayStatus.PLAY && controller.getFrameMs() > 0L) {
          controller.setFrameMs(0L)
        }
      }
    }
  }

  fun invalidatePendingRender() {
    cachedState = null
    (surface.model?.let { surface.getSceneManager(it) } as? LayoutlibSceneManager)?.let {
      it.sceneRenderConfiguration.needsInflation.set(true)
      it.invalidateCachedResponse()
    }
  }

  private fun isRenderPending(sceneManager: LayoutlibSceneManager): Boolean {
    if (isPreviewUpdatePending()) return true
    if (sceneManager.renderResult == null) return true
    return sceneManager.isInflatingOrInflationQueued()
  }

  @UiThread
  private fun stopMissingAnimationOnEdt(controller: AnimationController) {
    cachedState = null
    if (controller.getMaxTimeMs() == -1L) return
    if (controller.getMaxTimeMs() != 0L) {
      controller.setMaxTimeMs(0L)
    }
    if (controller.getPlayStatus() != PlayStatus.STOP || controller.getFrameMs() != 0L) {
      controller.stop()
    }
  }

  private fun isControllerDisposed(controller: AnimationController): Boolean = (controller as? AnimationToolbar)?.isDisposed == true

  private fun runOnEdt(controller: AnimationController, block: () -> Unit) {
    val task = Runnable {
      if (isControllerDisposed(controller)) return@Runnable
      block()
    }
    if (ApplicationManager.getApplication().isDispatchThread) {
      task.run()
    } else {
      EdtExecutorService.getInstance().execute(task)
    }
  }

  private fun stopMissingAnimation(
    controller: AnimationController,
    sceneManager: LayoutlibSceneManager,
    clearCacheImmediately: Boolean = true,
    requireSessionUnavailable: Boolean = false,
    beforeStopOnEdt: () -> Unit = {},
  ) {
    if (clearCacheImmediately) {
      cachedState = null
    }
    runOnEdt(controller) {
      beforeStopOnEdt()
      if (
        !isRenderPending(sceneManager) &&
          (findAnimationDrawable(sceneManager) == null || sceneManager.isRenderSessionUnavailable()) &&
          (!requireSessionUnavailable || sceneManager.isRenderSessionUnavailable())
      ) {
        stopMissingAnimationOnEdt(controller)
      }
    }
  }

  private fun resolveActiveDrawableOrStop(controller: AnimationController, sceneManager: LayoutlibSceneManager): AnimationDrawable? {
    val animationDrawable = findAnimationDrawable(sceneManager)
    if (animationDrawable == null) {
      if (!isRenderPending(sceneManager)) {
        stopMissingAnimation(controller, sceneManager)
      }
      return null
    }
    if (sceneManager.isRenderSessionUnavailable()) {
      stopMissingAnimation(controller, sceneManager)
      return null
    }
    return animationDrawable
  }

  fun syncDrawableMetadata(toolbar: AnimationToolbar) {
    val sceneManager = surface.model?.let { surface.getSceneManager(it) } as? LayoutlibSceneManager ?: return
    if (isRenderPending(sceneManager)) return
    resolveActiveDrawableOrStop(toolbar, sceneManager) ?: return
    val didRunBlock = AtomicBoolean(false)
    sceneManager
      .executeInRenderSessionAsync(
        {
          if (isRenderPending(sceneManager)) {
            didRunBlock.set(true)
            return@executeInRenderSessionAsync
          }
          val animationDrawable = findAnimationDrawable(sceneManager)
          if (animationDrawable == null) {
            didRunBlock.set(true)
            stopMissingAnimation(toolbar, sceneManager)
            return@executeInRenderSessionAsync
          }
          val state = getOrExtractStateOnRenderThread(animationDrawable, sceneManager)
          runOnEdt(toolbar) {
            if (!isRenderPending(sceneManager)) {
              applyMetadataToController(toolbar, state)
            }
          }
          didRunBlock.set(true)
        },
        0,
        TimeUnit.SECONDS,
      )
      .whenComplete { _, throwable ->
        if (throwable != null || !didRunBlock.get()) {
          stopMissingAnimation(toolbar, sceneManager, clearCacheImmediately = false, requireSessionUnavailable = true)
        }
      }
  }

  override fun animateTo(controller: AnimationController, framePositionMs: Long) {
    val sceneManager = surface.model?.let { surface.getSceneManager(it) } as? LayoutlibSceneManager ?: return
    if (isRenderPending(sceneManager)) return
    val animationDrawable = resolveActiveDrawableOrStop(controller, sceneManager) ?: return

    val existingState = cachedState
    var matchedCachedDrawable = false
    var requestedIndex = -1
    if (existingState != null) {
      val cachedDrawable = existingState.drawableRef.get()
      if (
        cachedDrawable != null &&
          animationDrawable === cachedDrawable &&
          controller.getMaxTimeMs() == existingState.totalDurationMs &&
          controller.isLooping() != existingState.isOneShot
      ) {
        if (existingState.totalDurationMs <= 0L) {
          runOnEdt(controller) {
            if (controller.getPlayStatus() == PlayStatus.PLAY) {
              controller.stop()
            }
          }
          return
        }
        val candidateIndex = findTargetFrameIndex(existingState.frameEndTimesMs, framePositionMs)
        if (candidateIndex < 0 || candidateIndex == existingState.lastRequestedIndex) {
          return
        }
        matchedCachedDrawable = true
        requestedIndex = candidateIndex
      }
    }

    val seq = requestSequence.incrementAndGet()
    if (matchedCachedDrawable && existingState != null) {
      existingState.lastRequestedIndex = requestedIndex
    } else {
      existingState?.lastRequestedIndex = -1
    }
    val didRunBlock = AtomicBoolean(false)
    val didChangeFrame = AtomicBoolean(false)
    sceneManager
      .executeInRenderSessionAsync(
        {
          if (isRenderPending(sceneManager)) {
            didRunBlock.set(true)
            return@executeInRenderSessionAsync
          }
          val animationDrawable = findAnimationDrawable(sceneManager)
          if (animationDrawable == null) {
            didRunBlock.set(true)
            stopMissingAnimation(controller, sceneManager)
            return@executeInRenderSessionAsync
          }
          val previousDrawable = cachedState?.drawableRef?.get()
          val state = getOrExtractStateOnRenderThread(animationDrawable, sceneManager)
          if (
            !isRenderPending(sceneManager) &&
              (previousDrawable !== animationDrawable || !state.isMetadataSynced || state.totalDurationMs <= 0L)
          ) {
            runOnEdt(controller) { applyMetadataToController(controller, state) }
          }

          if (seq != requestSequence.get()) {
            didRunBlock.set(true)
            return@executeInRenderSessionAsync
          }

          val targetImageIndex = findTargetFrameIndex(state.frameEndTimesMs, framePositionMs)
          if (targetImageIndex >= 0) {
            if (!matchedCachedDrawable || state !== existingState) {
              EdtExecutorService.getInstance().execute {
                if (seq == requestSequence.get()) {
                  state.lastRequestedIndex = targetImageIndex
                }
              }
            }
            if (animationDrawable.currentIndex != targetImageIndex) {
              animationDrawable.currentIndex = targetImageIndex
              didChangeFrame.set(true)
            }
          }
          didRunBlock.set(true)
        },
        0,
        TimeUnit.SECONDS,
      )
      .whenComplete { _, throwable ->
        if ((throwable != null || !didRunBlock.get()) && seq == requestSequence.get()) {
          stopMissingAnimation(controller, sceneManager, clearCacheImmediately = false, requireSessionUnavailable = true) {
            if (seq == requestSequence.get()) {
              cachedState?.lastRequestedIndex = -1
            }
          }
        }
        if (throwable == null && didChangeFrame.get()) {
          sceneManager.requestRender()
        }
      }
  }

  private fun getOrExtractStateOnRenderThread(
    animationDrawable: AnimationDrawable,
    sceneManager: LayoutlibSceneManager,
  ): CachedDrawableState {
    cachedState?.let { existing ->
      if (existing.drawableRef.get() === animationDrawable) {
        return existing
      }
    }
    val frameCount = animationDrawable.numberOfFrames
    val endTimes = LongArray(frameCount)
    var durationSum = 0L
    for (index in 0 until frameCount) {
      durationSum += animationDrawable.getDuration(index).coerceAtLeast(0)
      endTimes[index] = durationSum
    }
    return CachedDrawableState(
        drawableRef = WeakReference(animationDrawable),
        frameEndTimesMs = endTimes,
        totalDurationMs = durationSum,
        isOneShot = animationDrawable.isOneShot,
        lastRequestedIndex = -1,
      )
      .also { state -> cachedState = if (isRenderPending(sceneManager)) null else state }
  }

  @UiThread
  private fun applyMetadataToController(controller: AnimationController, state: CachedDrawableState) {
    if (cachedState !== state || controller.getMaxTimeMs() == -1L) return
    val sceneManager = surface.model?.let { surface.getSceneManager(it) } as? LayoutlibSceneManager ?: return
    if (isRenderPending(sceneManager)) return
    if (controller.isLooping() == state.isOneShot) {
      controller.setLooping(!state.isOneShot)
    }
    if (controller.getMaxTimeMs() != state.totalDurationMs) {
      controller.setMaxTimeMs(state.totalDurationMs)
    }
    state.isMetadataSynced = true
    if (state.totalDurationMs <= 0L) {
      if (controller.getPlayStatus() != PlayStatus.STOP || controller.getFrameMs() != 0L) {
        controller.stop()
      }
    } else if (controller.getPlayStatus() == PlayStatus.PLAY) {
      if (controller.getFrameMs() > state.totalDurationMs) {
        controller.setFrameMs(0L)
      }
    } else {
      val clampedFrameMs = controller.getFrameMs().coerceIn(0L, state.totalDurationMs)
      if (controller.getPlayStatus() == PlayStatus.COMPLETE && (controller.isLooping() || clampedFrameMs < state.totalDurationMs)) {
        // Exit COMPLETE so Play is re-enabled after editing to looping or a longer duration.
        if (clampedFrameMs > 0L) controller.pause() else controller.stop()
      }
      if (
        (state.lastRequestedIndex == -1 || controller.getFrameMs() != clampedFrameMs) &&
          (clampedFrameMs > 0L || controller.getFrameMs() != clampedFrameMs)
      ) {
        controller.setFrameMs(clampedFrameMs)
      }
    }
  }

  /**
   * Finds the target frame index `i` such that `endTimesMs[i - 1] <= framePositionMs < endTimesMs[i]`, clamping to `endTimesMs.lastIndex`
   * once [framePositionMs] reaches or exceeds the total duration because [AnimationDrawable] stays on its last frame when finished.
   */
  private fun findTargetFrameIndex(endTimesMs: LongArray, framePositionMs: Long): Int {
    if (endTimesMs.isEmpty()) return -1
    val clampedTime = framePositionMs.coerceAtLeast(0L)
    var low = 0
    var high = endTimesMs.lastIndex
    while (low < high) {
      val mid = (low + high) ushr 1
      if (endTimesMs[mid] <= clampedTime) {
        low = mid + 1
      } else {
        high = mid
      }
    }
    return low
  }
}

/** Animation listener for <animated-selector> file. <animated-selector> may have embedded <animated-vector> and/or <animation-list>. */
private class AnimatedSelectorListener(
  val surface: DesignSurface<*>,
  private val animatedSelectorModel: AnimatedSelectorModel,
) : AnimationListener {
  private val animatedVectorDelegate = AnimatedDrawableListener(surface)
  val animationListDelegate = AnimationListListener(surface, animatedSelectorModel::hasPendingOptionWrite)

  override fun onTransitionChanged() {
    animationListDelegate.invalidatePendingRender()
  }

  override fun animateTo(controller: AnimationController, framePositionMs: Long) {
    (surface.model?.let { surface.getSceneManager(it) } as? LayoutlibSceneManager)?.let {
      if (it.model.isDisposed || it.model.project.isDisposed) {
        animationListDelegate.clearCache()
        return
      }
      val rootTagName =
        animatedSelectorModel.getCurrentPreviewOptionTagName()
          ?: runReadAction { if (!it.model.isDisposed && !it.model.project.isDisposed) it.model.file.rootTag?.name else null }
      if (rootTagName != SdkConstants.TAG_ANIMATION_LIST) {
        animationListDelegate.clearCache()
      }
      if (animatedSelectorModel.hasPendingOptionWrite()) {
        if (rootTagName != SdkConstants.TAG_ANIMATION_LIST) {
          it.sceneRenderConfiguration.elapsedFrameTimeMs = framePositionMs.coerceAtLeast(0L)
          it.sceneRenderConfiguration.needsInflation.set(true)
        }
        return
      }
      when (rootTagName) {
        SdkConstants.TAG_ANIMATED_VECTOR -> {
          animatedVectorDelegate.animateTo(controller, framePositionMs)
        }
        SdkConstants.TAG_ANIMATION_LIST -> animationListDelegate.animateTo(controller, framePositionMs)
        else -> {
          it.sceneRenderConfiguration.elapsedFrameTimeMs = framePositionMs
          it.requestRender()
        }
      }
    }
  }
}

private fun extractAnimationDrawable(renderResult: RenderResult): AnimationDrawable? {
  return (renderResult.rootViews.firstOrNull()?.viewObject as? ImageView)?.drawable as? AnimationDrawable
}

private fun findAnimationDrawable(sceneManager: LayoutlibSceneManager): AnimationDrawable? {
  // Re-sample if the observed RenderResult was concurrently replaced and disposed outside renderResultLock.
  var previous: RenderResult? = null
  repeat(3) {
    val current = sceneManager.renderResult ?: return null
    val drawable = extractAnimationDrawable(current)
    if (drawable != null) return drawable
    if (current === previous) return null
    previous = current
  }
  return sceneManager.renderResult?.let(::extractAnimationDrawable)
}

fun AndroidEditorSettings.GlobalState.preferredDrawableSurfaceState() =
  when (preferredResourcesEditorMode) {
    AndroidEditorSettings.EditorMode.CODE -> DesignerEditorPanel.State.DEACTIVATED
    AndroidEditorSettings.EditorMode.SPLIT -> DesignerEditorPanel.State.SPLIT
    AndroidEditorSettings.EditorMode.DESIGN -> DesignerEditorPanel.State.FULL
    null -> throw IllegalStateException("preferredResourcesEditorMode should not be null")
  }
