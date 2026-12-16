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
package com.android.tools.idea.compose.preview

import com.android.annotations.concurrency.UiThread
import com.android.tools.adtui.compose.StudioComposePanel
import com.android.tools.environment.Logger
import com.android.tools.idea.compose.preview.interactive.NavigationControlsContent
import com.android.tools.idea.compose.preview.interactive.NavigationItemInfo
import com.android.tools.idea.compose.preview.interactive.getReflectedProperty
import com.android.tools.idea.compose.preview.interactive.hasNavigationScene
import com.android.tools.idea.compose.preview.interactive.isNonDestinationNavigationEventInfo
import com.android.tools.idea.compose.preview.scene.InteractivePreviewBackNavigationUpdater
import com.android.tools.idea.compose.preview.util.isEdgeNavigationImplemented
import com.android.tools.idea.preview.analytics.InteractivePreviewUsageTracker
import com.android.tools.preview.ComposePreviewElementInstance
import com.android.tools.rendering.classloading.loaders.DelegatingClassLoader
import com.intellij.openapi.actionSystem.DataKey
import java.lang.reflect.Method
import javax.swing.JComponent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.jetbrains.annotations.TestOnly

/** Enum representing the edge from which a back navigation gesture can be initiated. */
enum class BackNavigationEdge(val visibleName: String) {
  /** Represents a back gesture initiated from the left edge of the screen. */
  EDGE_LEFT("Swipe Left"),

  /** Represents a back gesture initiated from the right edge of the screen. */
  EDGE_RIGHT("Swipe Right"),

  /** Represents no specific edge for the back gesture. */
  EDGE_NONE("None"),
}

/**
 * Controller for showing and hiding the navigation panel when [Interactive] mode is enabled.
 *
 * @param onAfterPanelUpdate A callback invoked immediately after the controller's visibility state changes (i.e., after a show/hide call).
 * @param executeInRenderSessionAsync A function to dispatch reflection invocations to a sandboxed render session.
 */
class InteractivePreviewNavigationController(
  private val usageTrackerProvider: () -> InteractivePreviewUsageTracker,
  private val onAfterPanelUpdate: () -> Unit = {},
  fpsUpdater: SharedFlow<Unit>,
  var executeInRenderSessionAsync: (Runnable) -> Unit = { it.run() },
) {

  private val _backPressCompletedFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val backPressCompletedFlow = _backPressCompletedFlow.asSharedFlow()

  @Volatile
  var isBackGestureInProgress: Boolean = false
    private set

  private val showNavigationControlsProvider: (ComposePreviewElementInstance<*>) -> JComponent = { instance ->
    StudioComposePanel {
      NavigationControlsContent(
        interactivePreviewNavigationController = this,
        fpsUpdater = fpsUpdater,
        isEdgeNavigationImplemented = { instance.isEdgeNavigationImplemented() },
      )
    }
  }

  /** The currently active [JComponent] for back navigation controls, or null if controls are hidden. */
  private var activeBackNavigationPanelInInteractiveMode: JComponent? = null
  private var backPressDispatcherOwner: Any? = null

  /** A lambda to validate that the navigation event dispatcher owner object is trusted. */
  private var isTrustedNavigationEventDispatcherOwner: (Any) -> Boolean = {
    val isTrusted =
      it.javaClass.name == EXPECTED_NAVIGATION_EVENT_DISPATCHER_OWNER_CLASS_NAME && it.javaClass.classLoader is DelegatingClassLoader
    if (!isTrusted) {
      logger.warn("Untrusted navigation event dispatcher owner provided: $it")
    }
    isTrusted
  }

  private var canBackPressMethod: Method? = null
  private var onBackPressStartedMethod: Method? = null
  private var onBackPressProgressMethod: Method? = null
  private var onBackPressCompletedMethod: Method? = null
  private var onBackPressCancelledMethod: Method? = null
  private var hasNavDisplayInViewTree: Boolean = false
  private var navigationHistory: Method? = null

  private val logger = Logger.getInstance(InteractivePreviewNavigationController::class.java)

  /**
   * Updates the objects needed to resolve the back press dispatcher and resets cached reflection methods.
   *
   * NOTE: This method should be called whenever the underlying navigation dispatcher owner might have changed. To optimize efficiency, this
   * method only resolves the [backPressDispatcherOwner] and resets the cached [Method] properties to null. Reflection is then used lazily
   * to resolve each method only when it is first needed.
   *
   * @param currentNavigationEventDispatcherOwnerObj The local object [LocalNavigationEventDispatcherOwner] loaded from
   *   [LocalNavigationEventTransform].
   * @param currentComposeViewAdapterObj The object of the actual `androidx.compose.ui.tooling.ComposeViewAdapter`.
   * @param hasNavDisplay Whether a `NavDisplay` component exists in the preview hierarchy.
   */
  fun updateObjects(currentNavigationEventDispatcherOwnerObj: Any?, currentComposeViewAdapterObj: Any, hasNavDisplay: Boolean) {
    resetCachedMethods()
    backPressDispatcherOwner = getBackPressDispatcherOwner(currentNavigationEventDispatcherOwnerObj, currentComposeViewAdapterObj)
    isBackGestureInProgress = false
    hasNavDisplayInViewTree = hasNavDisplay
  }

  private fun resetCachedMethods() {
    canBackPressMethod = null
    onBackPressStartedMethod = null
    onBackPressProgressMethod = null
    onBackPressCompletedMethod = null
    onBackPressCancelledMethod = null
    navigationHistory = null
  }

  /**
   * Clears references to the rendered preview's dispatcher owner and cached reflection methods to avoid retaining the preview's
   * [ClassLoader] after interactive mode stops.
   */
  fun clear() {
    // Clear the cached dispatcher owner for this preview's ClassLoader before nulling out backPressDispatcherOwner
    backPressDispatcherOwner?.javaClass?.classLoader?.let {
      InteractivePreviewBackNavigationUpdater.clearForClassLoader(it)
    }
    backPressDispatcherOwner = null
    isBackGestureInProgress = false
    hasNavDisplayInViewTree = false
    executeInRenderSessionAsync = { it.run() }
    resetCachedMethods()
  }

  /** Loads the dispatcher owner field used to perform back navigation when using androidx.navigation3. */
  private fun getBackPressDispatcherOwner(navigationEventDispatcherOwnerObj: Any?, composeViewAdapterObj: Any?): Any? {
    val trustedNavigationEventDispatcherOwner = navigationEventDispatcherOwnerObj?.takeIf { isTrustedNavigationEventDispatcherOwner(it) }

    return trustedNavigationEventDispatcherOwner
      ?: composeViewAdapterObj?.let { obj ->
        obj::class
          .java
          .declaredFields
          .singleOrNull { it.name == "FakeOnBackPressedDispatcherOwner" }
          .also { it?.isAccessible = true }
          ?.get(obj)
      }
  }

  private fun Any?.findMethod(methodName: String): Method? =
    this?.let {
      it::class
        .java
        .declaredMethods
        .singleOrNull { method -> method.name == methodName }
        .also { method ->
          if (method == null) {
            logger.debug("Could not find method $methodName via reflection.")
          }
        }
    }

  /**
   * Checks if there are views in the navigation stacks where we can navigate back.
   *
   * @return true if there are views in the back navigation stack and a [backPressCompleted] can be performed, false otherwise.
   */
  fun canBackPress(): Boolean {
    val owner = backPressDispatcherOwner ?: return false
    val resolvedMethod = canBackPressMethod ?: owner.findMethod(CAN_BACK_PRESS).also { canBackPressMethod = it }
    if (resolvedMethod?.invoke(owner) as? Boolean == true) {
      return true
    }

    // At the root destination (where history.currentIndex == 0), owner.canBackPress() returns false
    // even if a screen-level BackHandler(enabled = true) or PredictiveBackHandler is active on top of NavDisplay.
    return getRegisteredNavigationHandlers(owner).any { handler ->
      val isEnabled = getReflectedProperty(handler, IS_BACK_ENABLED_PROPERTY) as? Boolean == true
      if (!isEnabled) return@any false
      val currentInfo = getReflectedProperty(handler, CURRENT_INFO_PROPERTY)
      val backInfo = getReflectedProperty(handler, BACK_INFO_PROPERTY) as? Collection<*>
      isNonDestinationNavigationEventInfo(currentInfo) || !backInfo.isNullOrEmpty()
    }
  }

  /**
   * Simulates the start of an interactive back gesture.
   *
   * @param edge The [BackNavigationEdge] of the device on which the progress is performed.
   */
  fun backPressStart(edge: BackNavigationEdge = BackNavigationEdge.EDGE_NONE) {
    isBackGestureInProgress = true
    val owner = backPressDispatcherOwner ?: return
    val resolvedMethod = onBackPressStartedMethod ?: owner.findMethod(ON_BACK_PRESS_STARTED).also { onBackPressStartedMethod = it }
    executeSandboxedAction {
      resolvedMethod?.invoke(owner, edge.name)
    }
  }

  /**
   * Simulates the progress of an interactive back gesture.
   *
   * @param progress The progress of the gesture, from 0.0 to 1.0.
   * @param edge The [BackNavigationEdge] of the device on which the progress is performed.
   */
  fun backPressProgress(progress: Float, edge: BackNavigationEdge = BackNavigationEdge.EDGE_NONE) {
    // If we move progress back, to 0f we cancel the back press
    if (progress <= 0.0f) {
      backPressCancelled()
    } else {
      val owner = backPressDispatcherOwner ?: return
      val resolvedMethod = onBackPressProgressMethod ?: owner.findMethod(ON_BACK_PRESS_PROGRESS).also { onBackPressProgressMethod = it }
      executeSandboxedAction {
        resolvedMethod?.invoke(owner, progress.coerceIn(0.0f, 1.0f), edge.name)
      }
    }
  }

  /**
   * Completes the back press, triggering the navigation action.
   *
   * It uses the interactive back press completion method identified during [updateObjects].
   */
  fun backPressCompleted() {
    isBackGestureInProgress = false
    val owner = backPressDispatcherOwner ?: return
    val resolvedMethod = onBackPressCompletedMethod ?: owner.findMethod(ON_BACK_PRESS_COMPLETED).also { onBackPressCompletedMethod = it }
    executeSandboxedAction {
      resolvedMethod?.invoke(owner) ?: logger.debug("Can't perform back press, reflected method invocation should not be null")
    }
    _backPressCompletedFlow.tryEmit(Unit)
  }

  /** Cancels the back press. If a back press is in progress, stops the interactive back gesture simulation. */
  fun backPressCancelled() {
    isBackGestureInProgress = false
    val owner = backPressDispatcherOwner ?: return
    val resolvedMethod = onBackPressCancelledMethod ?: owner.findMethod(ON_BACK_PRESS_CANCELLED).also { onBackPressCancelledMethod = it }
    executeSandboxedAction {
      resolvedMethod?.invoke(owner) ?: logger.debug("Can't call back press cancelled, reflected method invocation should not be null")
    }
    _backPressCompletedFlow.tryEmit(Unit)
  }

  /**
   * Checks, via reflection, if back navigation can be performed. This method supports the new (navigation3) back press APIs.
   *
   * @return true if [backPressCompleted] can be called, false otherwise.
   */
  fun canPerformBackNavigation(): Boolean =
    (onBackPressCompletedMethod ?: backPressDispatcherOwner.findMethod(ON_BACK_PRESS_COMPLETED).also { onBackPressCompletedMethod = it }) !=
      null

  /** Retrieves the current navigation history from the back press dispatcher owner via reflection. */
  fun getNavigationHistory(): List<Any> {
    val owner = backPressDispatcherOwner ?: return emptyList()

    // androidx leaves disabled handlers out of its history, so a NavDisplay showing a single entry would be missing from it
    // (b/475131638). Rebuild the destination stack in outer-to-inner order from the registered handlers instead.
    val destinationHandlers = getRegisteredNavigationHandlers(owner).filter(::isVisibleDestinationHandler)
    if (destinationHandlers.isNotEmpty()) {
      return destinationHandlers.asReversed().flatMap { handler ->
        val backDestinations =
          snapshotElements(getReflectedProperty(handler, BACK_INFO_PROPERTY)).filterNot(::isNonDestinationNavigationEventInfo)
        val currentDestination = getReflectedProperty(handler, CURRENT_INFO_PROPERTY)?.takeUnless(::isNonDestinationNavigationEventInfo)
        if (currentDestination != null) {
          backDestinations + currentDestination
        } else {
          backDestinations
        }
      }
    }

    val resolvedMethod = navigationHistory ?: owner.findMethod(GET_BACK_HISTORY).also { navigationHistory = it }
    val rawHistory = (resolvedMethod?.invoke(owner) as? List<*>)?.filterNotNull().orEmpty()
    return rawHistory.filterNot(::isNonDestinationNavigationEventInfo)
  }

  /**
   * Returns `true` if [handler] shows a destination that belongs in the navigation stack: an enabled handler, or a disabled one whose info
   * wraps a `NavDisplay` scene. Handlers under a disabled dispatcher are not on screen, and other disabled handlers are custom ones.
   */
  private fun isVisibleDestinationHandler(handler: Any): Boolean {
    val currentInfo = getReflectedProperty(handler, CURRENT_INFO_PROPERTY) ?: return false
    if (isNonDestinationNavigationEventInfo(currentInfo)) return false
    val dispatcher = getReflectedProperty(handler, DISPATCHER_PROPERTY)
    if (dispatcher != null && getReflectedProperty(dispatcher, IS_ENABLED_PROPERTY) as? Boolean == false) return false
    if (getReflectedProperty(handler, IS_BACK_ENABLED_PROPERTY) as? Boolean == true) return true
    return hasNavigationScene(currentInfo)
  }

  /**
   * Returns all registered `NavigationEventHandler` instances from [owner]'s `NavigationEventDispatcher.sharedProcessor` in dispatch
   * priority order (`overlayHandlers` followed by `defaultHandlers`).
   */
  private fun getRegisteredNavigationHandlers(owner: Any): List<Any> {
    val dispatcher = getReflectedProperty(owner, NAVIGATION_EVENT_DISPATCHER_PROPERTY) ?: return emptyList()
    val processor = getReflectedProperty(dispatcher, SHARED_PROCESSOR_PROPERTY) ?: return emptyList()
    val overlayHandlers = snapshotElements(getReflectedProperty(processor, OVERLAY_HANDLERS_PROPERTY))
    val defaultHandlers = snapshotElements(getReflectedProperty(processor, DEFAULT_HANDLERS_PROPERTY))
    return overlayHandlers + defaultHandlers
  }

  /**
   * Takes a thread-safe snapshot of a collection or iterable so EDT reads do not fail if the render thread mutates handlers concurrently.
   */
  private fun snapshotElements(collectionOrIterable: Any?): List<Any> = runCatching {
    when (collectionOrIterable) {
      is Collection<*> -> collectionOrIterable.toTypedArray().filterNotNull()
      is Iterable<*> -> collectionOrIterable.toList().filterNotNull()
      else -> emptyList()
    }
  }
    .getOrDefault(emptyList())

  /**
   * Parses a navigation history item into [NavigationItemInfo] entries inside the active render session so reflection and `toString()`
   * calls execute under the render sandbox off the EDT.
   */
  fun parseNavigationItem(navigationInfoItem: Any, onParsed: (List<NavigationItemInfo>) -> Unit) {
    executeSandboxedAction {
      // Catch any exception thrown by reflection or user toString() so onParsed is always invoked
      val parsedItems =
        try {
          com.android.tools.idea.compose.preview.interactive.parseNavigationItem(navigationInfoItem)
        } catch (throwable: Throwable) {
          logger.warn("Failed to parse navigation item in render session", throwable)
          emptyList()
        }
      onParsed(parsedItems)
    }
  }

  /**
   * Checks, via reflection, if it is possible to show the navigation panel.
   *
   * This is possible if predictive back navigation can be performed and if `NavDisplay` is implemented in code. This method only supports
   * the new (navigation3) back press API.
   *
   * @return true if [backPressProgress] can be called and `NavDisplay` is implemented in code, false otherwise.
   */
  fun canShowNavigationPanel(): Boolean {
    val isPredictiveBackReady =
      (onBackPressProgressMethod ?: backPressDispatcherOwner.findMethod(ON_BACK_PRESS_PROGRESS).also { onBackPressProgressMethod = it }) !=
        null
    return isPredictiveBackReady && hasNavDisplayInViewTree
  }

  /**
   * Shows the navigation controls for the given [instance].
   *
   * If the controller is not already enabled, it retrieves the navigation component from the [showNavigationControlsProvider] and triggers
   * [onAfterPanelUpdate].
   *
   * @param instance The [ComposePreviewElementInstance] for which to show the navigation controls.
   */
  @UiThread
  fun showNavigationControls(instance: ComposePreviewElementInstance<*>) {
    if (activeBackNavigationPanelInInteractiveMode == null) {
      activeBackNavigationPanelInInteractiveMode = showNavigationControlsProvider(instance)
      onAfterPanelUpdate()
      usageTrackerProvider().trackNavigationPanelVisibilityChange(isShown = true)
    }
  }

  /**
   * Hides the navigation controls.
   *
   * If the controller is currently enabled, it clears the active navigation panel and triggers [onAfterPanelUpdate] while keeping the
   * dispatcher owner and navigation state intact so the panel can be shown again during the active interactive session.
   */
  @UiThread
  fun hideNavigationControls() {
    // Cancel any ongoing predictive back gesture before collapsing the bottom panel
    if (isBackGestureInProgress) {
      backPressCancelled()
    }
    if (activeBackNavigationPanelInInteractiveMode != null) {
      activeBackNavigationPanelInInteractiveMode = null
      onAfterPanelUpdate()
      usageTrackerProvider().trackNavigationPanelVisibilityChange(isShown = false)
    }
  }

  /**
   * Returns the currently active navigation panel [JComponent] or null if the navigation controls are not visible.
   *
   * @return The active navigation component or null.
   */
  fun getBottomPanelComponent() = activeBackNavigationPanelInInteractiveMode

  /**
   * Returns `true` if the navigation controls are currently enabled and visible, `false` otherwise.
   *
   * @return True if navigation controls are enabled.
   */
  fun isNavigationControlsShown(): Boolean = activeBackNavigationPanelInInteractiveMode != null

  fun trackNavigationProgressPress() = usageTrackerProvider().trackNavigationPanelProgressPress()

  fun trackNavigationBackPress() = usageTrackerProvider().trackNavigationPanelBackPress()

  fun trackEdgeDropdownPress() = usageTrackerProvider().trackNavigationPanelEdgeDropdownPress()

  @TestOnly
  fun setIsTrustedNavigationEventDispatcherOwnerForTestOnly(isTrusted: (Any) -> Boolean) {
    isTrustedNavigationEventDispatcherOwner = isTrusted
  }

  /**
   * Executes the given [action] in the active render session asynchronously to guarantee execution within a sandboxed context where
   * [com.android.tools.rendering.security.RenderSecurityManager] or the render sandbox is enforced.
   *
   * @param action The block containing the reflection invocation to execute on the render thread.
   */
  private fun executeSandboxedAction(action: () -> Unit) {
    executeInRenderSessionAsync(Runnable { action() })
  }

  companion object {
    private const val CAN_BACK_PRESS = "canBackPress"
    private const val ON_BACK_PRESS_STARTED = "onBackPressStarted"
    private const val ON_BACK_PRESS_PROGRESS = "onBackPressProgress"
    private const val ON_BACK_PRESS_COMPLETED = "onBackPressCompleted"
    private const val ON_BACK_PRESS_CANCELLED = "onBackPressCancelled"
    private const val GET_BACK_HISTORY = "getHistory"
    private const val NAVIGATION_EVENT_DISPATCHER_PROPERTY = "navigationEventDispatcher"
    private const val SHARED_PROCESSOR_PROPERTY = "sharedProcessor"
    private const val OVERLAY_HANDLERS_PROPERTY = "overlayHandlers"
    private const val DEFAULT_HANDLERS_PROPERTY = "defaultHandlers"
    private const val IS_BACK_ENABLED_PROPERTY = "isBackEnabled"
    private const val CURRENT_INFO_PROPERTY = "currentInfo"
    private const val BACK_INFO_PROPERTY = "backInfo"
    private const val DISPATCHER_PROPERTY = "dispatcher"
    private const val IS_ENABLED_PROPERTY = "isEnabled"
    private const val EXPECTED_NAVIGATION_EVENT_DISPATCHER_OWNER_CLASS_NAME =
      "androidx.navigationevent.compose.FakeNavigationEventDispatcherOwner"

    /**
     * The [DataKey] used to access the [InteractivePreviewNavigationController] from the [com.intellij.openapi.actionSystem.DataContext].
     */
    val KEY = DataKey.create<InteractivePreviewNavigationController>(InteractivePreviewNavigationController::class.java.name)
  }
}
