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
package com.android.tools.idea.streaming.core

import com.android.tools.adtui.util.scaled
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.wm.ex.ToolWindowEx
import java.awt.Component
import java.awt.Dimension
import javax.swing.JScrollPane
import javax.swing.JViewport
import kotlin.math.max
import kotlin.math.min

/** Optimizes the size of the tool window and/or split panes to remove or minimize empty space around a [ZoomablePanel]. */
internal class ToolWindowSizeOptimizer(displayView: ZoomablePanel) : ToolWindowResizer(displayView) {

  fun resizeToolWindowToRemoveEmptySpace() {
    val toolWindow = DataManager.getInstance().getDataContext(displayView).getData(PlatformDataKeys.TOOL_WINDOW) as? ToolWindowEx ?: return
    if (isLayoutInspectorActive(toolWindow)) {
      return
    }
    val currentScale = displayView.scale
    val scrollPane = (displayView.parent as? JViewport)?.parent as? JScrollPane
    if (currentScale <= 1.0) {
      displayView.resetZoom()
      scrollPane?.validate()
    }
    val viewport = scrollPane ?: (displayView.parent as? JViewport) ?: displayView
    val availableWidth = viewport.width
    val availableHeight = viewport.height
    if (availableWidth <= 0 || availableHeight <= 0) {
      return
    }
    val actualSize = displayView.computeActualSize(displayView.framing)
    if (actualSize.width <= 0 || actualSize.height <= 0) {
      return
    }

    val rootContainer = findRootContainer()
    val isDetached = toolWindow.isDetached
    val canExpandToolWindowWidth = isDetached || !toolWindow.anchor.isHorizontal
    val canShrinkToolWindowWidth = canExpandToolWindowWidth && (isDetached || !isWidthTiedToAnotherToolWindow(rootContainer))
    val canExpandToolWindowHeight = isDetached || toolWindow.anchor.isHorizontal
    val canShrinkToolWindowHeight = canExpandToolWindowHeight && (isDetached || !isHeightTiedToAnotherToolWindow(rootContainer))
    val toolWindowCapabilities =
      ResizeCapabilities(
        canExpandWidth = canExpandToolWindowWidth,
        canExpandHeight = canExpandToolWindowHeight,
        canShrinkWidth = canShrinkToolWindowWidth,
        canShrinkHeight = canShrinkToolWindowHeight,
      )
    val hasHorizontalSplitter = hasSplitterAncestor(viewport, rootContainer, isVertical = false)
    val hasVerticalSplitter = hasSplitterAncestor(viewport, rootContainer, isVertical = true)
    val canShrinkWidth = canShrinkToolWindowWidth || hasHorizontalSplitter
    val canShrinkHeight = canShrinkToolWindowHeight || hasVerticalSplitter
    val maxWidth =
      computeMaxComponentSizes(viewport, rootContainer, canExpandToolWindowWidth, isVertical = false)
        .getValue(viewport)
        .coerceAtLeast(availableWidth)
    val maxHeight =
      computeMaxComponentSizes(viewport, rootContainer, canExpandToolWindowHeight, isVertical = true)
        .getValue(viewport)
        .coerceAtLeast(availableHeight)
    val desiredSize =
      computeDesiredSize(
        scrollPane,
        actualSize,
        currentScale,
        availableWidth,
        availableHeight,
        maxWidth,
        maxHeight,
        canShrinkWidth,
        canShrinkHeight,
      )
    if (desiredSize.width == availableWidth && desiredSize.height == availableHeight) {
      return
    }

    applyDesiredViewportSize(
      toolWindow = toolWindow,
      viewport = viewport,
      rootContainer = rootContainer,
      desiredSize = desiredSize,
      isDetached = isDetached,
      capabilities = toolWindowCapabilities,
      recomputeDesiredHeight =
        // Horizontal clamping can only change desired height when expanding a zoomed-in view forces a horizontal scrollbar.
        if (currentScale > 1.0 && desiredSize.width > availableWidth) {
          { actualViewportWidth ->
            val effectiveMaxWidth = min(maxWidth, actualViewportWidth.coerceAtLeast(availableWidth))
            computeDesiredSize(
                scrollPane,
                actualSize,
                currentScale,
                availableWidth,
                availableHeight,
                effectiveMaxWidth,
                maxHeight,
                canShrinkWidth,
                canShrinkHeight,
              )
              .height
          }
        } else {
          null
        },
    )
    restoreScaleIfNeeded(actualSize, currentScale, scrollPane)
    toolWindow.component.revalidate()
    toolWindow.component.repaint()
  }

  private fun restoreScaleIfNeeded(actualSize: Dimension, currentScale: Double, scrollPane: JScrollPane?) {
    if (currentScale > 1.0 && displayView.scale != currentScale) {
      displayView.preferredSize =
        Dimension(
          computeLogicalSizeForScale(actualSize.width, currentScale),
          computeLogicalSizeForScale(actualSize.height, currentScale),
        )
      scrollPane?.validate()
    }
  }

  private fun computeDesiredSize(
    scrollPane: JScrollPane?,
    actualSize: Dimension,
    currentScale: Double,
    availableWidth: Int,
    availableHeight: Int,
    maxWidth: Int,
    maxHeight: Int,
    canShrinkWidth: Boolean,
    canShrinkHeight: Boolean,
  ): Dimension {
    if (currentScale > 1.0) {
      val imageWidth = computeLogicalSizeForScale(actualSize.width, currentScale)
      val imageHeight = computeLogicalSizeForScale(actualSize.height, currentScale)
      val hBarPrefHeight = scrollPane?.horizontalScrollBar?.preferredSize?.height ?: 0
      val vBarPrefWidth = scrollPane?.verticalScrollBar?.preferredSize?.width ?: 0
      var needHBar = imageWidth > maxWidth
      var needVBar = imageHeight + (if (needHBar) hBarPrefHeight else 0) > maxHeight
      if (needVBar && !needHBar && imageWidth + vBarPrefWidth > maxWidth) {
        needHBar = true
        needVBar = imageHeight + hBarPrefHeight > maxHeight
      }
      val desiredWidth = imageWidth + (if (needVBar) vBarPrefWidth else 0)
      val width =
        when {
          desiredWidth > availableWidth -> desiredWidth.coerceAtMost(maxWidth)
          desiredWidth < availableWidth -> if (canShrinkWidth) desiredWidth else availableWidth
          else -> availableWidth
        }
      val desiredHeight = imageHeight + (if (needHBar) hBarPrefHeight else 0)
      val height =
        when {
          desiredHeight > availableHeight -> desiredHeight.coerceAtMost(maxHeight).coerceAtLeast(availableHeight)
          desiredHeight < availableHeight -> if (canShrinkHeight) desiredHeight else availableHeight
          else -> availableHeight
        }
      return Dimension(width, height)
    }
    val screenScalingFactor = displayView.screenScalingFactor
    val availablePhysicalWidth = availableWidth.scaled(screenScalingFactor)
    val maxScaleX = roundDownToNaturalNumberOrNearestSmallFraction(availablePhysicalWidth.toDouble() / actualSize.width)
    val physicalHeight = availableHeight.scaled(screenScalingFactor)
    val maxScaleY = roundDownToNaturalNumberOrNearestSmallFraction(physicalHeight.toDouble() / actualSize.height)
    val fitScale = min(maxScaleX, maxScaleY)
    val imageWidth =
      if (fitScale < 1.0 && maxScaleX <= maxScaleY) availableWidth
      else computeLogicalSizeForScale(actualSize.width, fitScale).coerceAtMost(availableWidth)
    val imageHeight =
      if (fitScale < 1.0 && maxScaleY <= maxScaleX) availableHeight
      else computeLogicalSizeForScale(actualSize.height, fitScale).coerceAtMost(availableHeight)
    val width =
      when {
        !canShrinkHeight ->
          computeExpandedDimensionOrNull(actualSize.width, maxScaleY, fitScale, availableWidth, maxWidth)
            ?: if (canShrinkWidth && imageWidth < availableWidth) imageWidth else availableWidth
        canShrinkWidth && imageWidth < availableWidth -> imageWidth
        else -> availableWidth
      }
    val height =
      when {
        !canShrinkWidth ->
          computeExpandedDimensionOrNull(actualSize.height, maxScaleX, fitScale, availableHeight, maxHeight)
            ?: if (canShrinkHeight && imageHeight < availableHeight) imageHeight else availableHeight
        canShrinkHeight && imageHeight < availableHeight -> imageHeight
        else -> availableHeight
      }
    return Dimension(width, height)
  }

  private fun computeExpandedDimensionOrNull(
    actualDim: Int,
    orthogonalMaxScale: Double,
    currentFitScale: Double,
    minDim: Int,
    maxDim: Int,
  ): Int? {
    if (maxDim <= minDim || orthogonalMaxScale <= currentFitScale) {
      return null
    }
    if (maxDim == Int.MAX_VALUE) {
      return computeLogicalSizeForScale(actualDim, orthogonalMaxScale).coerceAtLeast(minDim)
    }
    val achievableScale =
      roundDownToNaturalNumberOrNearestSmallFraction(maxDim.scaled(displayView.screenScalingFactor).toDouble() / actualDim)
    val targetScale = min(orthogonalMaxScale, achievableScale)
    if (targetScale <= currentFitScale) {
      return null
    }
    return if (targetScale < 1.0 && achievableScale < orthogonalMaxScale) {
      maxDim
    } else {
      computeLogicalSizeForScale(actualDim, targetScale).coerceIn(minDim, maxDim)
    }
  }

  private fun isWidthTiedToAnotherToolWindow(rootContainer: Component): Boolean {
    val splitter = rootContainer.parent as? Splitter ?: return false
    val other = if (rootContainer === splitter.firstComponent) splitter.secondComponent else splitter.firstComponent
    return other != null && other.isVisible && splitter.isVertical
  }

  private fun isHeightTiedToAnotherToolWindow(rootContainer: Component): Boolean {
    val splitter = rootContainer.parent as? Splitter ?: return false
    val other = if (rootContainer === splitter.firstComponent) splitter.secondComponent else splitter.firstComponent
    return other != null && other.isVisible && !splitter.isVertical
  }

  private fun computeTargetWidth(
    rootContainer: Component,
    targetsByViewport: Map<Component, ViewTarget>,
    activeChildren: Map<Component, List<Component>>,
    canResizeToolWindowWidth: Boolean,
    component: Component = rootContainer,
  ): Int {
    targetsByViewport[component]?.let { target ->
      return target.desiredSize.width
    }
    val children = activeChildren[component] ?: return component.width
    return if (children.size == 1) {
      val child = children[0]
      val childWidth = computeTargetWidth(rootContainer, targetsByViewport, activeChildren, canResizeToolWindowWidth, child)
      if (childWidth == child.width) {
        component.width
      } else if (component is Splitter && !component.isVertical) {
        val canResizeSplitter = canResizeToolWindowWidth || hasSplitterAncestor(component, rootContainer, isVertical = false)
        computeSplitterSizeAndUpdateProportion(
          component,
          child === component.firstComponent,
          childWidth,
          updateSplitter = true,
          canExpandRoot = canResizeSplitter,
        )
      } else {
        childWidth + (component.width - child.width)
      }
    } else {
      val first = children[0]
      val second = children[1]
      val w1 = computeTargetWidth(rootContainer, targetsByViewport, activeChildren, canResizeToolWindowWidth, first)
      val w2 = computeTargetWidth(rootContainer, targetsByViewport, activeChildren, canResizeToolWindowWidth, second)
      if (component is Splitter && !component.isVertical) {
        if (w1 == first.width && w2 == second.width) {
          component.width
        } else {
          val canResizeSplitter = canResizeToolWindowWidth || hasSplitterAncestor(component, rootContainer, isVertical = false)
          computeTwoChildSplitterSizeAndUpdateProportion(component, w1, w2, canResizeSplitter)
        }
      } else {
        max(w1, w2)
      }
    }
  }

  private fun computeTargetHeight(
    rootContainer: Component,
    targetsByViewport: Map<Component, ViewTarget>,
    activeChildren: Map<Component, List<Component>>,
    canResizeToolWindowHeight: Boolean,
    c: Component = rootContainer,
  ): Int {
    targetsByViewport[c]?.let { target ->
      return target.desiredSize.height
    }
    val children = activeChildren[c] ?: return c.height
    return if (children.size == 1) {
      val child = children[0]
      val childHeight = computeTargetHeight(rootContainer, targetsByViewport, activeChildren, canResizeToolWindowHeight, child)
      if (childHeight == child.height) {
        c.height
      } else if (c is Splitter && c.isVertical) {
        val canResizeSplitter = canResizeToolWindowHeight || hasSplitterAncestor(c, rootContainer, isVertical = true)
        computeSplitterSizeAndUpdateProportion(
          c,
          child === c.firstComponent,
          childHeight,
          updateSplitter = true,
          canExpandRoot = canResizeSplitter,
        )
      } else {
        childHeight + (c.height - child.height)
      }
    } else {
      val first = children[0]
      val second = children[1]
      val h1 = computeTargetHeight(rootContainer, targetsByViewport, activeChildren, canResizeToolWindowHeight, first)
      val h2 = computeTargetHeight(rootContainer, targetsByViewport, activeChildren, canResizeToolWindowHeight, second)
      if (c is Splitter && c.isVertical) {
        if (h1 == first.height && h2 == second.height) {
          c.height
        } else {
          val canResizeSplitter = canResizeToolWindowHeight || hasSplitterAncestor(c, rootContainer, isVertical = true)
          computeTwoChildSplitterSizeAndUpdateProportion(c, h1, h2, canResizeSplitter)
        }
      } else {
        max(h1, h2)
      }
    }
  }

  private class ViewTarget(
    val optimizer: ToolWindowSizeOptimizer,
    val scrollPane: JScrollPane?,
    val viewport: Component,
    val actualSize: Dimension,
    val currentScale: Double,
    val desiredSize: Dimension,
  )

  companion object {
    /** Optimizes the size of [toolWindow] and its split panes to remove or minimize empty space around all visible device displays. */
    fun optimizeSize(toolWindow: ToolWindowEx, preDetachedSize: Dimension? = null) {
      if (isLayoutInspectorActive(toolWindow)) {
        return
      }
      val contentManager = toolWindow.contentManagerIfCreated ?: return
      val displayViews =
        contentManager.contentsRecursively
          .asSequence()
          .filter { it.isSelected }
          .mapNotNull { it.component as? AbstractDevicePanel<*> }
          .flatMap { it.displayPanels }
          .map { it.displayView }
          .filter { it.isVisible && it.width > 0 && it.height > 0 }
          .toList()
      if (displayViews.isEmpty()) {
        return
      }
      val firstOptimizer = ToolWindowSizeOptimizer(displayViews.first())
      val rootContainer = firstOptimizer.findRootContainer()
      if (toolWindow.isDetached && preDetachedSize != null && preDetachedSize.width > 0 && preDetachedSize.height > 0) {
        if (rootContainer.size != preDetachedSize) {
          firstOptimizer.applyTargetRootSize(toolWindow, rootContainer, preDetachedSize, isDetached = true)
        } else {
          rootContainer.validate()
        }
      }

      if (displayViews.size == 1) {
        firstOptimizer.resizeToolWindowToRemoveEmptySpace()
        return
      }
      optimizeMultipleViews(toolWindow, displayViews, firstOptimizer, rootContainer)
    }

    private fun optimizeMultipleViews(
      toolWindow: ToolWindowEx,
      displayViews: List<ZoomablePanel>,
      firstOptimizer: ToolWindowSizeOptimizer,
      rootContainer: Component,
    ) {
      val isDetached = toolWindow.isDetached
      val canResizeToolWindowWidth = isDetached || !toolWindow.anchor.isHorizontal
      val canResizeToolWindowHeight = isDetached || toolWindow.anchor.isHorizontal

      val targets = createViewTargets(displayViews, rootContainer, canResizeToolWindowWidth, canResizeToolWindowHeight)
      if (targets.isEmpty()) {
        return
      }

      val targetsByViewport = targets.associateBy { it.viewport }
      val activeChildren = collectActiveChildren(targets, rootContainer)

      val targetRootWidth = firstOptimizer.computeTargetWidth(rootContainer, targetsByViewport, activeChildren, canResizeToolWindowWidth)
      val targetRootHeight = firstOptimizer.computeTargetHeight(rootContainer, targetsByViewport, activeChildren, canResizeToolWindowHeight)

      firstOptimizer.applyTargetRootSize(toolWindow, rootContainer, Dimension(targetRootWidth, targetRootHeight), isDetached)
      for (target in targets) {
        target.optimizer.restoreScaleIfNeeded(target.actualSize, target.currentScale, target.scrollPane)
      }
      toolWindow.component.revalidate()
      toolWindow.component.repaint()
    }

    private fun createViewTargets(
      displayViews: List<ZoomablePanel>,
      rootContainer: Component,
      canResizeToolWindowWidth: Boolean,
      canResizeToolWindowHeight: Boolean,
    ): List<ViewTarget> {
      val targets = mutableListOf<ViewTarget>()
      for (displayView in displayViews) {
        val optimizer = ToolWindowSizeOptimizer(displayView)
        val currentScale = displayView.scale
        val scrollPane = (displayView.parent as? JViewport)?.parent as? JScrollPane
        if (currentScale <= 1.0) {
          displayView.resetZoom()
          scrollPane?.validate()
        }
        val viewport = scrollPane ?: (displayView.parent as? JViewport) ?: displayView
        val availableWidth = viewport.width
        val availableHeight = viewport.height
        if (availableWidth <= 0 || availableHeight <= 0) {
          continue
        }
        val actualSize = displayView.computeActualSize(displayView.framing)
        if (actualSize.width <= 0 || actualSize.height <= 0) {
          continue
        }
        val hasHorizontalSplitter = optimizer.hasSplitterAncestor(viewport, rootContainer, isVertical = false)
        val hasVerticalSplitter = optimizer.hasSplitterAncestor(viewport, rootContainer, isVertical = true)
        val desiredSize =
          optimizer.computeDesiredSize(
            scrollPane,
            actualSize,
            currentScale,
            availableWidth,
            availableHeight,
            maxWidth = if (canResizeToolWindowWidth) Int.MAX_VALUE else availableWidth,
            maxHeight = if (canResizeToolWindowHeight) Int.MAX_VALUE else availableHeight,
            canShrinkWidth = canResizeToolWindowWidth || hasHorizontalSplitter,
            canShrinkHeight = canResizeToolWindowHeight || hasVerticalSplitter,
          )
        targets.add(ViewTarget(optimizer, scrollPane, viewport, actualSize, currentScale, desiredSize))
      }
      return targets
    }

    private fun collectActiveChildren(
      targets: List<ViewTarget>,
      rootContainer: Component,
    ): Map<Component, List<Component>> {
      val activeChildren = LinkedHashMap<Component, MutableList<Component>>()
      for (target in targets) {
        var c: Component = target.viewport
        while (c !== rootContainer) {
          val p = c.parent ?: break
          val children = activeChildren.getOrPut(p) { mutableListOf() }
          if (c !in children) {
            if (p is Splitter && c === p.firstComponent && children.isNotEmpty()) {
              children.add(0, c)
            } else {
              children.add(c)
            }
          }
          c = p
        }
      }
      return activeChildren
    }
  }
}
