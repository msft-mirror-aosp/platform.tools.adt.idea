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
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.openapi.wm.impl.InternalDecorator
import com.intellij.ui.ClientProperty
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.Window
import java.util.IdentityHashMap
import javax.swing.JRootPane
import javax.swing.JScrollPane
import javax.swing.JViewport
import javax.swing.SwingUtilities
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Base class for resizing a tool window and/or split panes around a [ZoomablePanel]. */
internal abstract class ToolWindowResizer(protected val displayView: ZoomablePanel) {

  /**
   * Resizes [rootContainer] (via [toolWindow] or its detached window) and adjusts internal [Splitter] proportions along the path from
   * [viewport] to [rootContainer] so [viewport] approaches [desiredSize] without shrinking split siblings below their zoom-preserving
   * bounds or violating [capabilities].
   *
   * Because platform or window bounds can clamp the requested root stretch, sizing proceeds in five stages:
   * 1. Plan desired and capability-clamped widths along the path ([planHorizontalPath]) and snapshot pre-stretch vertical geometry if
   *    [recomputeDesiredHeight] is provided.
   * 2. Plan desired heights and sibling zoom-preserving minimum heights ([planVerticalPath]).
   * 3. Stretch [rootContainer] ([applyTargetRootSize]) and reconcile horizontal splitters top-down from the actual post-stretch width.
   * 4. If width clamping changed the viewport width and [recomputeDesiredHeight] produces a different height, re-plan the vertical path
   *    against the pre-stretch vertical geometry (re-applying root height when adjustable).
   * 5. Reconcile vertical splitters top-down from the actual post-stretch root height.
   */
  protected fun applyDesiredViewportSize(
    toolWindow: ToolWindowEx,
    viewport: Component,
    rootContainer: Component,
    desiredSize: Dimension,
    isDetached: Boolean,
    capabilities: ResizeCapabilities,
    recomputeDesiredHeight: ((actualViewportWidth: Int) -> Int)? = null,
  ) {
    val widthPlan = planHorizontalPath(viewport, rootContainer, desiredSize.width, capabilities)
    val path = widthPlan.path
    val oldHeights = IntArray(path.size) { path[it].height }
    val preStretchState = if (recomputeDesiredHeight != null) PreStretchVerticalState.capture(rootContainer) else null
    val targetRootWidth = widthPlan.desiredWidths[path.lastIndex]

    var verticalPlan = planVerticalPath(path, rootContainer, desiredSize.height, capabilities)
    val initialRootTargetHeight = verticalPlan.desiredHeights[path.lastIndex]

    applyTargetRootSize(
      toolWindow,
      rootContainer,
      Dimension(targetRootWidth, initialRootTargetHeight),
      isDetached,
      capabilities.canShrinkWidth,
      capabilities.canShrinkHeight,
    )

    val (actualWidths, updatedHorizontalSplitter) = reconcileHorizontalPath(widthPlan)
    var updatedAnySplitter = updatedHorizontalSplitter

    if (recomputeDesiredHeight != null && actualWidths[0] != widthPlan.plannedWidths[0]) {
      val replannedDesiredHeight = recomputeDesiredHeight(actualWidths[0])
      if (replannedDesiredHeight != desiredSize.height) {
        verticalPlan = planVerticalPath(path, rootContainer, replannedDesiredHeight, capabilities, preStretchState)
        val replannedRootTargetHeight = verticalPlan.desiredHeights[path.lastIndex]
        if ((isDetached || toolWindow.anchor.isHorizontal) && replannedRootTargetHeight != initialRootTargetHeight) {
          val adjustedRootHeight =
            if (capabilities.canShrinkHeight) replannedRootTargetHeight else max(replannedRootTargetHeight, oldHeights.last())
          if (adjustedRootHeight != rootContainer.height) {
            applyTargetRootSize(
              toolWindow,
              rootContainer,
              Dimension(rootContainer.width, adjustedRootHeight),
              isDetached,
              canShrinkWidth = false,
              canShrinkHeight = true,
            )
          }
        }
      }
    }

    updatedAnySplitter = reconcileVerticalPath(path, oldHeights, widthPlan.oldProportions, verticalPlan) || updatedAnySplitter
    if (updatedAnySplitter) {
      rootContainer.validate()
    }
  }

  /**
   * Plans desired widths bottom-up from [startComponent] to [stopAncestor] and then reconciles capability-clamped widths top-down without
   * mutating any [Splitter] proportions.
   */
  private fun planHorizontalPath(
    startComponent: Component,
    stopAncestor: Component,
    startWidth: Int,
    capabilities: ResizeCapabilities,
  ): HorizontalPathPlan {
    val path = ArrayList<Component>()
    var curr: Component = startComponent
    path.add(curr)
    while (curr !== stopAncestor) {
      val p = curr.parent ?: break
      path.add(p)
      curr = p
    }
    val oldWidths = IntArray(path.size) { path[it].width }
    val oldProportions = FloatArray(path.size) { (path[it] as? Splitter)?.proportion ?: 0f }
    val minOtherWidths = IntArray(path.size)
    val desiredWidths = IntArray(path.size)
    val maxWidthSizes = computeMaxComponentSizes(startComponent, stopAncestor, capabilities.canExpandWidth, isVertical = false)
    desiredWidths[0] = startWidth
    for (i in 1..path.lastIndex) {
      val c = path[i - 1]
      val p = path[i]
      if (p is Splitter && !p.isVertical) {
        val other = if (c === p.firstComponent) p.secondComponent else p.firstComponent
        if (other != null && other.isVisible) {
          minOtherWidths[i] = max(computeMinZoomPreservingSize(other, isVertical = false), getMinimumChildSize(p, other))
        }
      }
      desiredWidths[i] =
        if (desiredWidths[i - 1] == oldWidths[i - 1]) {
          oldWidths[i]
        } else if (p is Splitter && !p.isVertical) {
          val hasOuterSplitter = hasSplitterAncestor(p, stopAncestor, isVertical = false)
          val maxSplitterWidth = maxWidthSizes[p] ?: oldWidths[i]
          computeSplitterSizeAndUpdateProportion(
            p,
            c === p.firstComponent,
            desiredWidths[i - 1],
            updateSplitter = false,
            canExpandRoot = maxSplitterWidth == Int.MAX_VALUE,
            canShrinkRoot = capabilities.canShrinkWidth || hasOuterSplitter,
            maxSplitterSize = maxSplitterWidth,
          )
        } else {
          desiredWidths[i - 1] + (oldWidths[i] - oldWidths[i - 1])
        }
    }

    val plannedWidths = IntArray(path.size)
    var plannedWidth = capabilities.clampWidth(desiredWidths[path.lastIndex], oldWidths[path.lastIndex])
    plannedWidths[path.lastIndex] = plannedWidth
    for (i in path.lastIndex downTo 1) {
      val p = path[i]
      val c = path[i - 1]
      plannedWidth =
        if (p is Splitter && !p.isVertical) {
          reconcileSplitterChildSize(
              p,
              c,
              plannedWidth,
              oldWidths[i - 1],
              oldProportions[i],
              desiredWidths[i - 1],
              minOtherWidths[i],
              updateSplitter = false,
            )
            .first
        } else {
          (plannedWidth - (oldWidths[i] - oldWidths[i - 1])).coerceAtLeast(0)
        }
      plannedWidths[i - 1] = plannedWidth
    }
    return HorizontalPathPlan(path, oldWidths, oldProportions, minOtherWidths, desiredWidths, plannedWidths)
  }

  /**
   * Plans desired heights and sibling zoom-preserving minimum heights along [path], reading pre-stretch component heights from
   * [preStretchState] when provided so it remains accurate even if called after [applyTargetRootSize].
   */
  private fun planVerticalPath(
    path: List<Component>,
    rootContainer: Component,
    startHeight: Int,
    capabilities: ResizeCapabilities,
    preStretchState: PreStretchVerticalState? = null,
  ): VerticalPathPlan {
    val viewport = path.first()
    val minOtherHeights = IntArray(path.size)
    val desiredHeights = IntArray(path.size)
    val maxHeightSizes = computeMaxComponentSizes(viewport, rootContainer, capabilities.canExpandHeight, isVertical = true, preStretchState)
    desiredHeights[0] = startHeight
    for (i in 1..path.lastIndex) {
      val c = path[i - 1]
      val p = path[i]
      val oldChildHeight = preStretchState?.height(c) ?: c.height
      val oldParentHeight = preStretchState?.height(p) ?: p.height
      var oldOtherHeight = 0
      if (p is Splitter && p.isVertical) {
        val other = if (c === p.firstComponent) p.secondComponent else p.firstComponent
        if (other != null && other.isVisible) {
          oldOtherHeight = preStretchState?.height(other) ?: other.height
          minOtherHeights[i] = max(computeMinZoomPreservingSize(other, isVertical = true, preStretchState), getMinimumChildSize(p, other))
        }
      }
      desiredHeights[i] =
        if (desiredHeights[i - 1] == oldChildHeight && minOtherHeights[i] <= oldOtherHeight) {
          oldParentHeight
        } else if (p is Splitter && p.isVertical) {
          val hasOuterSplitter = hasSplitterAncestor(p, rootContainer, isVertical = true)
          val maxSplitterHeight = maxHeightSizes[p] ?: oldParentHeight
          computeSplitterSizeAndUpdateProportion(
            p,
            c === p.firstComponent,
            desiredHeights[i - 1],
            updateSplitter = false,
            canExpandRoot = maxSplitterHeight == Int.MAX_VALUE,
            canShrinkRoot = capabilities.canShrinkHeight || hasOuterSplitter,
            maxSplitterSize = maxSplitterHeight,
            minOtherZoomSize = minOtherHeights[i],
            preStretchState = preStretchState,
          )
        } else {
          desiredHeights[i - 1] + (oldParentHeight - oldChildHeight)
        }
    }
    return VerticalPathPlan(desiredHeights, minOtherHeights)
  }

  private fun reconcileHorizontalPath(widthPlan: HorizontalPathPlan): Pair<IntArray, Boolean> {
    val path = widthPlan.path
    var updatedAnySplitter = false
    var actualWidth = path.last().width
    val actualWidths = IntArray(path.size)
    actualWidths[path.lastIndex] = actualWidth
    for (i in path.lastIndex downTo 1) {
      val p = path[i]
      val c = path[i - 1]
      if (p is Splitter && !p.isVertical) {
        val (childWidth, updated) =
          reconcileSplitterChildSize(
            p,
            c,
            actualWidth,
            widthPlan.oldWidths[i - 1],
            widthPlan.oldProportions[i],
            widthPlan.desiredWidths[i - 1],
            widthPlan.minOtherWidths[i],
          )
        actualWidth = childWidth
        updatedAnySplitter = updatedAnySplitter || updated
      } else {
        actualWidth = (actualWidth - (widthPlan.oldWidths[i] - widthPlan.oldWidths[i - 1])).coerceAtLeast(0)
      }
      actualWidths[i - 1] = actualWidth
    }
    return Pair(actualWidths, updatedAnySplitter)
  }

  private fun reconcileVerticalPath(
    path: List<Component>,
    oldHeights: IntArray,
    oldProportions: FloatArray,
    verticalPlan: VerticalPathPlan,
  ): Boolean {
    var updatedAnySplitter = false
    var actualHeight = path.last().height
    for (i in path.lastIndex downTo 1) {
      val p = path[i]
      val c = path[i - 1]
      if (p is Splitter && p.isVertical) {
        val (childHeight, updated) =
          reconcileSplitterChildSize(
            p,
            c,
            actualHeight,
            oldHeights[i - 1],
            oldProportions[i],
            verticalPlan.desiredHeights[i - 1],
            verticalPlan.minOtherHeights[i],
          )
        actualHeight = childHeight
        updatedAnySplitter = updatedAnySplitter || updated
      } else {
        actualHeight = (actualHeight - (oldHeights[i] - oldHeights[i - 1])).coerceAtLeast(0)
      }
    }
    return updatedAnySplitter
  }

  private class HorizontalPathPlan(
    val path: List<Component>,
    val oldWidths: IntArray,
    val oldProportions: FloatArray,
    val minOtherWidths: IntArray,
    val desiredWidths: IntArray,
    val plannedWidths: IntArray,
  )

  private class VerticalPathPlan(val desiredHeights: IntArray, val minOtherHeights: IntArray)

  private fun reconcileSplitterChildSize(
    splitter: Splitter,
    child: Component,
    actualSplitterSize: Int,
    oldChildSize: Int,
    oldProportion: Float,
    desiredChildSize: Int,
    minOtherSize: Int,
    updateSplitter: Boolean = true,
  ): Pair<Int, Boolean> {
    val other = if (child === splitter.firstComponent) splitter.secondComponent else splitter.firstComponent
    if (other == null || !other.isVisible) {
      return Pair(actualSplitterSize.coerceAtLeast(0), false)
    }
    val actualTotal = (actualSplitterSize - splitter.dividerWidth).coerceAtLeast(0)
    val isFirst = child === splitter.firstComponent
    var effectiveProportion = splitter.proportion
    var updated = false
    if (actualTotal > 0) {
      val oldShare = if (isFirst) oldProportion.toDouble() else 1.0 - oldProportion.toDouble()
      val unreconciledChild = (actualTotal * oldShare).roundToInt()
      if (desiredChildSize != oldChildSize || actualTotal - unreconciledChild < minOtherSize) {
        val effectiveDesiredChild = max(desiredChildSize, getMinimumChildSize(splitter, child))
        val baselineChild = min(oldChildSize, unreconciledChild)
        val allocatedChild =
          if (effectiveDesiredChild >= baselineChild) {
            min(effectiveDesiredChild, (actualTotal - minOtherSize).coerceAtLeast(baselineChild))
          } else {
            effectiveDesiredChild
          }
        val desiredFirst = if (isFirst) allocatedChild else actualTotal - allocatedChild
        val newProportion = (desiredFirst.toFloat() / actualTotal).coerceIn(splitter.minimumProportion, splitter.maximumProportion)
        effectiveProportion = newProportion
        if (updateSplitter && splitter.proportion != newProportion) {
          splitter.proportion = newProportion
          updated = true
        }
      }
    }
    val firstSize = (actualTotal * effectiveProportion.toDouble()).roundToInt()
    val actualChildSize = if (isFirst) firstSize else (actualTotal - firstSize).coerceAtLeast(0)
    return Pair(actualChildSize, updated)
  }

  protected fun applyTargetRootSize(
    toolWindow: ToolWindowEx,
    rootContainer: Component,
    targetSize: Dimension,
    isDetached: Boolean,
    canShrinkWidth: Boolean = true,
    canShrinkHeight: Boolean = true,
  ) {
    val rawDeltaWidth = targetSize.width - rootContainer.width
    val rawDeltaHeight = targetSize.height - rootContainer.height
    val deltaWidth = if (canShrinkWidth) rawDeltaWidth else rawDeltaWidth.coerceAtLeast(0)
    val deltaHeight = if (canShrinkHeight) rawDeltaHeight else rawDeltaHeight.coerceAtLeast(0)

    if (isDetached) {
      val oldWidth = rootContainer.width
      val oldHeight = rootContainer.height
      if (deltaWidth != 0) {
        toolWindow.stretchWidth(deltaWidth)
      }
      if (deltaHeight != 0) {
        toolWindow.stretchHeight(deltaHeight)
      }
      val remainingDeltaWidth = if (rootContainer.width == oldWidth) deltaWidth else 0
      val remainingDeltaHeight = if (rootContainer.height == oldHeight) deltaHeight else 0
      if (remainingDeltaWidth != 0 || remainingDeltaHeight != 0) {
        SwingUtilities.getWindowAncestor(rootContainer)?.let { window ->
          val minSize = window.minimumSize
          val minWidth = (minSize?.width ?: 0).coerceAtLeast(1)
          val minHeight = (minSize?.height ?: 0).coerceAtLeast(1)
          val targetWidth = (window.width + remainingDeltaWidth).coerceAtLeast(minWidth)
          val targetHeight = (window.height + remainingDeltaHeight).coerceAtLeast(minHeight)
          window.setSize(targetWidth, targetHeight)
          syncExternalDecoratorBounds(window)
          window.validate()
        }
      }
    } else if (!toolWindow.anchor.isHorizontal) {
      if (deltaWidth != 0) {
        stretchDockedToolWindowWidth(toolWindow, rootContainer, deltaWidth)
      }
    } else {
      if (deltaHeight != 0) {
        toolWindow.stretchHeight(deltaHeight)
        (rootContainer.parent as? Splitter)?.doLayout()
      }
    }
    rootContainer.validate()
  }

  private fun stretchDockedToolWindowWidth(toolWindow: ToolWindowEx, rootContainer: Component, deltaWidth: Int) {
    val parentSplitter = rootContainer.parent as? Splitter
    val other =
      if (parentSplitter != null && !parentSplitter.isVertical) {
        if (rootContainer === parentSplitter.firstComponent) parentSplitter.secondComponent else parentSplitter.firstComponent
      } else {
        null
      }
    if (parentSplitter != null && other != null && other.isVisible) {
      val isFirstComponent = rootContainer === parentSplitter.firstComponent
      val oldChildWidth = rootContainer.width
      val targetChildWidth = oldChildWidth + deltaWidth
      val effectiveChildWidth = max(targetChildWidth, getMinimumChildSize(parentSplitter, rootContainer))
      val otherWidth = max(other.width, getMinimumChildSize(parentSplitter, other))
      val oldParentWidth = parentSplitter.width
      val targetParentWidth =
        computeSplitterSizeAndUpdateProportion(
          parentSplitter,
          isFirstComponent,
          targetChildWidth,
          updateSplitter = false,
          canExpandRoot = true,
        )
      val parentDelta = targetParentWidth - oldParentWidth
      if (parentDelta != 0) {
        toolWindow.stretchWidth(parentDelta)
      }
      val actualTotal = parentSplitter.width - parentSplitter.dividerWidth
      if (actualTotal > 0) {
        val allocatedChildWidth =
          if (effectiveChildWidth >= oldChildWidth) {
            min(effectiveChildWidth, (actualTotal - otherWidth).coerceAtLeast(oldChildWidth))
          } else {
            max(effectiveChildWidth, (actualTotal - otherWidth).coerceAtMost(oldChildWidth))
          }
        val desiredFirstWidth = if (isFirstComponent) allocatedChildWidth else actualTotal - allocatedChildWidth
        parentSplitter.proportion =
          (desiredFirstWidth.toFloat() / actualTotal).coerceIn(parentSplitter.minimumProportion, parentSplitter.maximumProportion)
        parentSplitter.doLayout()
        parentSplitter.validate()
      }
    } else {
      toolWindow.stretchWidth(deltaWidth)
      (rootContainer.parent as? Splitter)?.doLayout()
    }
  }

  protected fun hasSplitterAncestor(startComponent: Component, stopAncestor: Component, isVertical: Boolean): Boolean {
    var c: Component = startComponent
    while (c !== stopAncestor) {
      val p = c.parent ?: break
      if (p is Splitter && p.isVertical == isVertical) {
        val other = if (c === p.firstComponent) p.secondComponent else p.firstComponent
        if (other != null && other.isVisible) {
          return true
        }
      }
      c = p
    }
    return false
  }

  protected fun computeSplitterSizeAndUpdateProportion(
    splitter: Splitter,
    isFirstComponent: Boolean,
    targetChildSize: Int,
    updateSplitter: Boolean,
    canExpandRoot: Boolean,
    canShrinkRoot: Boolean = canExpandRoot,
    maxSplitterSize: Int = if (canExpandRoot) Int.MAX_VALUE else -1,
  ): Int =
    computeSplitterSizeAndUpdateProportion(
      splitter = splitter,
      isFirstComponent = isFirstComponent,
      targetChildSize = targetChildSize,
      updateSplitter = updateSplitter,
      canExpandRoot = canExpandRoot,
      canShrinkRoot = canShrinkRoot,
      maxSplitterSize = maxSplitterSize,
      preStretchState = null,
    )

  private fun computeSplitterSizeAndUpdateProportion(
    splitter: Splitter,
    isFirstComponent: Boolean,
    targetChildSize: Int,
    updateSplitter: Boolean,
    canExpandRoot: Boolean,
    canShrinkRoot: Boolean = canExpandRoot,
    maxSplitterSize: Int = if (canExpandRoot) Int.MAX_VALUE else -1,
    minOtherZoomSize: Int = 0,
    preStretchState: PreStretchVerticalState? = null,
  ): Int {
    val currentSplitterSize = if (splitter.isVertical) (preStretchState?.height(splitter) ?: splitter.height) else splitter.width
    val effectiveMaxSplitterSize = if (maxSplitterSize < 0) currentSplitterSize else maxSplitterSize
    val child = if (isFirstComponent) splitter.firstComponent else splitter.secondComponent
    val other = if (isFirstComponent) splitter.secondComponent else splitter.firstComponent
    val otherVisible = other != null && other.isVisible
    if (!otherVisible) {
      val newSize =
        when {
          targetChildSize > currentSplitterSize -> min(targetChildSize, effectiveMaxSplitterSize.coerceAtLeast(currentSplitterSize))
          targetChildSize < currentSplitterSize -> if (canShrinkRoot) targetChildSize else currentSplitterSize
          else -> currentSplitterSize
        }
      return newSize.coerceAtLeast(0)
    }
    val minChildSize = getMinimumChildSize(splitter, child)
    val minOtherSize = max(getMinimumChildSize(splitter, other), minOtherZoomSize)
    val effectiveChildSize = max(targetChildSize, minChildSize)
    val otherCurrentDim = if (splitter.isVertical) (preStretchState?.height(other) ?: other.height) else other.width
    val otherSize = max(otherCurrentDim, minOtherSize)
    val dividerWidth = splitter.dividerWidth
    val currentTotal = currentSplitterSize - dividerWidth
    val maxTotal =
      if (effectiveMaxSplitterSize == Int.MAX_VALUE) Int.MAX_VALUE
      else (effectiveMaxSplitterSize - dividerWidth).coerceAtLeast(currentTotal)
    val desiredTotal = otherSize + effectiveChildSize
    var newTotal =
      when {
        desiredTotal > currentTotal -> min(desiredTotal, maxTotal)
        desiredTotal < currentTotal -> if (canShrinkRoot) desiredTotal else currentTotal
        else -> currentTotal
      }
    if (newTotal > 0) {
      val desiredFirstSize = if (isFirstComponent) effectiveChildSize else newTotal - effectiveChildSize
      val rawProportion = desiredFirstSize.toFloat() / newTotal
      val newProportion = rawProportion.coerceIn(splitter.minimumProportion, splitter.maximumProportion)
      if (newProportion != rawProportion) {
        val capTotal = if (desiredTotal < currentTotal) currentTotal else maxTotal
        if (newTotal < capTotal) {
          val prop = newProportion.toDouble()
          val childShare = if (isFirstComponent) prop else 1.0 - prop
          val otherShare = 1.0 - childShare
          var requiredTotal = newTotal
          if (childShare > 0.0 && effectiveChildSize > 0) {
            requiredTotal = max(requiredTotal, ceil((effectiveChildSize - 0.5) / childShare).toInt())
          }
          if (otherShare > 0.0 && otherSize > 0) {
            requiredTotal = max(requiredTotal, ceil((otherSize - 0.5) / otherShare).toInt())
          }
          requiredTotal = requiredTotal.coerceAtMost(capTotal)
          while (requiredTotal < capTotal) {
            val firstSize = (requiredTotal * prop).roundToInt()
            val actualChildSize = if (isFirstComponent) firstSize else requiredTotal - firstSize
            val actualOtherSize = requiredTotal - actualChildSize
            if ((childShare <= 0.0 || actualChildSize >= effectiveChildSize) && (otherShare <= 0.0 || actualOtherSize >= otherSize)) {
              break
            }
            requiredTotal++
          }
          newTotal = max(newTotal, requiredTotal)
        }
      }
      if (updateSplitter) {
        splitter.proportion = newProportion
      }
    }
    return (newTotal + dividerWidth).coerceAtLeast(0)
  }

  protected fun computeMaxComponentSizes(
    startComponent: Component,
    stopAncestor: Component,
    canExpandRoot: Boolean,
    isVertical: Boolean,
  ): Map<Component, Int> =
    computeMaxComponentSizes(
      startComponent = startComponent,
      stopAncestor = stopAncestor,
      canExpandRoot = canExpandRoot,
      isVertical = isVertical,
      preStretchState = null,
    )

  private fun computeMaxComponentSizes(
    startComponent: Component,
    stopAncestor: Component,
    canExpandRoot: Boolean,
    isVertical: Boolean,
    preStretchState: PreStretchVerticalState? = null,
  ): Map<Component, Int> {
    val path = ArrayList<Component>()
    var curr: Component = startComponent
    path.add(curr)
    while (curr !== stopAncestor) {
      val p = curr.parent ?: break
      path.add(p)
      curr = p
    }
    val state = if (isVertical) preStretchState else null
    val maxSizes = IdentityHashMap<Component, Int>(path.size)
    val top = path.last()
    maxSizes[top] = if (canExpandRoot) Int.MAX_VALUE else if (isVertical) (state?.height(top) ?: top.height) else top.width
    for (i in path.lastIndex downTo 1) {
      val p = path[i]
      val c = path[i - 1]
      val maxP = maxSizes.getValue(p)
      if (maxP == Int.MAX_VALUE) {
        maxSizes[c] = Int.MAX_VALUE
      } else if (p is Splitter && p.isVertical == isVertical) {
        val other = if (c === p.firstComponent) p.secondComponent else p.firstComponent
        if (other == null || !other.isVisible) {
          maxSizes[c] = maxP.coerceAtLeast(0)
        } else {
          val total = (maxP - p.dividerWidth).coerceAtLeast(0)
          val minOther = max(computeMinZoomPreservingSize(other, isVertical, state), getMinimumChildSize(p, other))
          val maxByOther = total - minOther
          val maxByProportion =
            if (c === p.firstComponent) (total * p.maximumProportion.toDouble()).roundToInt()
            else total - (total * p.minimumProportion.toDouble()).roundToInt()
          maxSizes[c] = min(maxByOther, maxByProportion).coerceAtLeast(0)
        }
      } else {
        val parentDim = if (isVertical) (state?.height(p) ?: p.height) else p.width
        val childDim = if (isVertical) (state?.height(c) ?: c.height) else c.width
        maxSizes[c] = (maxP - (parentDim - childDim)).coerceAtLeast(0)
      }
    }
    return maxSizes
  }

  private fun computeMinZoomPreservingSize(
    component: Component,
    isVertical: Boolean,
    preStretchState: PreStretchVerticalState? = null,
  ): Int {
    val state = if (isVertical) preStretchState else null
    return computeMinZoomPreservingSizeOrNull(component, isVertical, state)
      ?: if (isVertical) (state?.height(component) ?: component.height) else component.width
  }

  private fun computeMinZoomPreservingSizeOrNull(
    comp: Component,
    isVertical: Boolean,
    preStretchState: PreStretchVerticalState?,
  ): Int? {
    if (!comp.isVisible) {
      return null
    }
    val state = if (isVertical) preStretchState else null
    val currentSize = if (isVertical) (state?.height(comp) ?: comp.height) else comp.width
    if (isZoomableLeaf(comp)) {
      if (state != null && state.hasLeafMinHeight(comp)) {
        return state.leafMinHeight(comp)
      }
      return computeLeafMinZoomPreservingSizeOrNull(comp, isVertical)
    }
    if (comp is Splitter) {
      if (currentSize <= 0) {
        return 0
      }
      val first = comp.firstComponent?.takeIf { it.isVisible }
      val second = comp.secondComponent?.takeIf { it.isVisible }
      val firstMinOrNull = first?.let { computeMinZoomPreservingSizeOrNull(it, isVertical, state) }
      val secondMinOrNull = second?.let { computeMinZoomPreservingSizeOrNull(it, isVertical, state) }
      if (firstMinOrNull == null && secondMinOrNull == null) {
        return null
      }
      if (first == null) {
        return secondMinOrNull!!.coerceAtMost(currentSize)
      }
      if (second == null) {
        return firstMinOrNull!!.coerceAtMost(currentSize)
      }
      val firstDim = if (isVertical) (state?.height(first) ?: first.height) else first.width
      val secondDim = if (isVertical) (state?.height(second) ?: second.height) else second.width
      val minFirst =
        max(
          firstMinOrNull ?: firstDim,
          if (comp.isVertical == isVertical) getMinimumChildSize(comp, first) else 0,
        )
      val minSecond =
        max(
          secondMinOrNull ?: secondDim,
          if (comp.isVertical == isVertical) getMinimumChildSize(comp, second) else 0,
        )
      if (comp.isVertical != isVertical) {
        return max(minFirst, minSecond).coerceIn(0, currentSize)
      }
      val currentTotal = (currentSize - comp.dividerWidth).coerceAtLeast(0)
      if (minFirst.toLong() + minSecond.toLong() >= currentTotal) {
        return currentSize
      }
      val prop = ((if (isVertical) state?.proportion(comp) else null) ?: comp.proportion).toDouble()
      var subTotal =
        max(
            if (prop > 0.0) ceil(minFirst / prop).toInt() else currentTotal,
            if (prop < 1.0) ceil(minSecond / (1.0 - prop)).toInt() else currentTotal,
          )
          .coerceIn(minFirst + minSecond, currentTotal)
      while (subTotal < currentTotal) {
        val firstAllocated = (prop * subTotal).roundToInt()
        if (firstAllocated >= minFirst && subTotal - firstAllocated >= minSecond) {
          break
        }
        subTotal++
      }
      return (subTotal + comp.dividerWidth).coerceAtMost(currentSize)
    }
    if (comp is Container) {
      var required: Int? = null
      for (child in comp.components) {
        val childHeight = state?.height(child) ?: child.height
        if (!child.isVisible || child.width <= 0 || childHeight <= 0) {
          continue
        }
        val childMin = computeMinZoomPreservingSizeOrNull(child, isVertical, state) ?: continue
        if (currentSize <= 0) {
          return 0
        }
        val childCurrent = if (isVertical) childHeight else child.width
        val needed = (childMin + (currentSize - childCurrent)).coerceAtLeast(0)
        required = if (required == null) needed else max(required, needed)
      }
      return required
    }
    return null
  }

  /**
   * Snapshot of component heights, splitter proportions, and leaf [ZoomablePanel] zoom-preserving vertical minimums captured prior to
   * [applyTargetRootSize] so vertical constraints can be re-evaluated accurately if root stretching is clamped.
   */
  private class PreStretchVerticalState(
    private val heights: IdentityHashMap<Component, Int>,
    private val proportions: IdentityHashMap<Splitter, Float>,
    private val leafMinHeights: IdentityHashMap<Component, Int>,
  ) {
    fun height(component: Component): Int = heights[component] ?: component.height

    fun proportion(splitter: Splitter): Float = proportions[splitter] ?: splitter.proportion

    fun hasLeafMinHeight(component: Component): Boolean = leafMinHeights.containsKey(component)

    fun leafMinHeight(component: Component): Int? = leafMinHeights[component]?.takeIf { it >= 0 }

    companion object {
      fun capture(root: Component): PreStretchVerticalState {
        val heights = IdentityHashMap<Component, Int>()
        val proportions = IdentityHashMap<Splitter, Float>()
        val leafMinHeights = IdentityHashMap<Component, Int>()
        captureSubtree(root, heights, proportions, leafMinHeights)
        return PreStretchVerticalState(heights, proportions, leafMinHeights)
      }

      private fun captureSubtree(
        comp: Component,
        heights: IdentityHashMap<Component, Int>,
        proportions: IdentityHashMap<Splitter, Float>,
        leafMinHeights: IdentityHashMap<Component, Int>,
      ) {
        heights[comp] = comp.height
        if (comp is Splitter) {
          proportions[comp] = comp.proportion
        }
        if (isZoomableLeaf(comp)) {
          leafMinHeights[comp] = computeLeafMinZoomPreservingSizeOrNull(comp, isVertical = true) ?: -1
        }
        if (comp is Container) {
          for (child in comp.components) {
            captureSubtree(child, heights, proportions, leafMinHeights)
          }
        }
      }
    }
  }

  protected fun computeTwoChildSplitterSizeAndUpdateProportion(
    splitter: Splitter,
    targetFirstSize: Int,
    targetSecondSize: Int,
    canResizeRoot: Boolean,
  ): Int {
    val currentSplitterSize = if (splitter.isVertical) splitter.height else splitter.width
    val first = splitter.firstComponent
    val second = splitter.secondComponent
    val firstVisible = first != null && first.isVisible
    val secondVisible = second != null && second.isVisible
    if (!firstVisible && !secondVisible) {
      return currentSplitterSize.coerceAtLeast(0)
    }
    if (!firstVisible) {
      return (if (canResizeRoot) targetSecondSize else currentSplitterSize).coerceAtLeast(0)
    }
    if (!secondVisible) {
      return (if (canResizeRoot) targetFirstSize else currentSplitterSize).coerceAtLeast(0)
    }
    val minFirst = getMinimumChildSize(splitter, first)
    val minSecond = getMinimumChildSize(splitter, second)
    val effectiveFirst = max(targetFirstSize, minFirst)
    val effectiveSecond = max(targetSecondSize, minSecond)
    val dividerWidth = splitter.dividerWidth
    var newTotal = if (canResizeRoot) effectiveFirst + effectiveSecond else currentSplitterSize - dividerWidth
    if (newTotal > 0) {
      val totalDesired = effectiveFirst + effectiveSecond
      val rawProportion =
        if (canResizeRoot) {
          effectiveFirst.toFloat() / newTotal
        } else if (totalDesired > 0) {
          effectiveFirst.toFloat() / totalDesired
        } else {
          splitter.proportion
        }
      val newProportion = rawProportion.coerceIn(splitter.minimumProportion, splitter.maximumProportion)
      if (canResizeRoot) {
        if (newProportion > 0f) {
          newTotal = max(newTotal, (effectiveFirst / newProportion.toDouble()).roundToInt())
        }
        if (newProportion < 1f) {
          newTotal = max(newTotal, (effectiveSecond / (1.0 - newProportion.toDouble())).roundToInt())
        }
        val firstSize = (newTotal * newProportion.toDouble()).roundToInt()
        if (firstSize < effectiveFirst || newTotal - firstSize < effectiveSecond) {
          newTotal++
        }
      }
      splitter.proportion = newProportion
    }
    return (newTotal + dividerWidth).coerceAtLeast(0)
  }

  protected fun computeLogicalSizeForScale(actualSize: Int, targetScale: Double): Int {
    val screenScalingFactor = displayView.screenScalingFactor
    var size = ceil(actualSize * targetScale / screenScalingFactor).toInt()
    while (true) {
      val rawScale = size.scaled(screenScalingFactor).toDouble() / actualSize
      val effectiveScale = if (targetScale >= 1.0) rawScale else roundDownToNaturalNumberOrNearestSmallFraction(rawScale)
      if (effectiveScale >= targetScale) {
        break
      }
      size++
    }
    return size
  }

  protected fun findRootContainer(): Component {
    var topDecorator: InternalDecorator? = null
    var root: Component = (displayView.parent as? JViewport) ?: displayView
    while (true) {
      val p = root.parent
      if (p == null || p is Window || p is JRootPane) {
        break
      }
      if (p is InternalDecorator) {
        topDecorator = p
      }
      root = p
    }
    return topDecorator ?: root
  }

  private fun getMinimumChildSize(splitter: Splitter, child: Component?): Int {
    if (!splitter.isHonorMinimumSize || child == null) {
      return 0
    }
    return (if (splitter.isVertical) child.minimumSize.height else child.minimumSize.width).coerceAtLeast(0)
  }

  /**
   * Synchronizes the expected bounds tracked by IntelliJ's `ToolWindowExternalDecoratorBoundsHelper` with the current bounds of [window].
   *
   * Both `WindowedDecorator` and `FloatingDecorator` attach a `ToolWindowExternalDecoratorBoundsHelper` listener to their [Window] to guard
   * against unexpected OS/window-manager move or resize events during the first 100ms after the window is shown
   * (`ide.tool.window.prevent.move.resize.timeout`). During that window, any `componentShown` or `componentResized` event whose bounds
   * differ from the helper's stored bounds causes the helper to reset `visibleWindowBounds` back to the initial unoptimized bounds set
   * before the window was shown.
   *
   * Calling [Window.setSize] directly does not update the helper's stored bounds; only `ToolWindowExternalDecorator.setVisibleWindowBounds`
   * updates them. Since `ToolWindowExternalDecorator` has `internal` visibility in `intellij.platform.ide.impl`, reflection is used to read
   * and re-apply `visibleWindowBounds` after resizing [window].
   */
  private fun syncExternalDecoratorBounds(window: Window) {
    try {
      val decoratorClass = Class.forName("com.intellij.openapi.wm.impl.ToolWindowExternalDecorator")
      val key = decoratorClass.getField("DECORATOR_PROPERTY").get(null) as? Key<*> ?: return
      val externalDecorator = ClientProperty.get(window, key) ?: return
      val bounds = decoratorClass.getMethod("getVisibleWindowBounds").invoke(externalDecorator) as Rectangle
      decoratorClass.getMethod("setVisibleWindowBounds", Rectangle::class.java).invoke(externalDecorator, bounds)
    } catch (_: ReflectiveOperationException) {}
  }

  protected class ResizeCapabilities(
    val canExpandWidth: Boolean,
    val canExpandHeight: Boolean,
    val canShrinkWidth: Boolean = canExpandWidth,
    val canShrinkHeight: Boolean = canExpandHeight,
  ) {
    fun clampWidth(targetWidth: Int, currentWidth: Int): Int =
      when {
        targetWidth > currentWidth -> if (canExpandWidth) targetWidth else currentWidth
        targetWidth < currentWidth -> if (canShrinkWidth) targetWidth else currentWidth
        else -> currentWidth
      }

    companion object {
      val UNRESTRICTED = ResizeCapabilities(canExpandWidth = true, canExpandHeight = true)
    }
  }

  companion object {
    internal fun isLayoutInspectorActive(toolWindow: ToolWindow): Boolean {
      return toolWindow.contentManagerIfCreated?.contentsRecursively?.any {
        it.isSelected && (it.component as? AbstractDevicePanel<*>)?.isLayoutInspectorActive == true
      } == true
    }

    private fun isZoomableLeaf(comp: Component): Boolean =
      comp is JScrollPane && comp.viewport?.view is ZoomablePanel ||
        comp is JViewport && comp.view is ZoomablePanel ||
        comp is ZoomablePanel

    private fun computeLeafMinZoomPreservingSizeOrNull(comp: Component, isVertical: Boolean): Int? {
      if (!comp.isVisible) {
        return null
      }
      val currentSize = if (isVertical) comp.height else comp.width
      val scrollPane = comp as? JScrollPane
      val view =
        when (comp) {
          is JScrollPane -> comp.viewport.view as ZoomablePanel
          is JViewport -> comp.view as ZoomablePanel
          else -> comp as ZoomablePanel
        }
      if (!view.isVisible) {
        return null
      }
      if (currentSize <= 0) {
        return 0
      }
      val actualSize = view.computeActualSize(view.framing)
      if (actualSize.width <= 0 || actualSize.height <= 0) {
        return currentSize
      }
      if (view.isPreferredSizeSet) {
        val prefSize = view.preferredSize
        return if (isVertical) {
          val hBarHeight = if (scrollPane?.horizontalScrollBar?.isVisible == true) scrollPane.horizontalScrollBar.height else 0
          (prefSize.height + hBarHeight).coerceIn(0, currentSize)
        } else {
          val vBarWidth = if (scrollPane?.verticalScrollBar?.isVisible == true) scrollPane.verticalScrollBar.width else 0
          (prefSize.width + vBarWidth).coerceIn(0, currentSize)
        }
      }
      val scale = view.scale
      val actualDim = if (isVertical) actualSize.height else actualSize.width
      val ssf = view.screenScalingFactor
      var minDim = ceil(actualDim * scale / ssf).toInt().coerceAtLeast(1)
      while (minDim < currentSize && minDim.scaled(ssf).toDouble() / actualDim < scale) {
        minDim++
      }
      return minDim.coerceAtMost(currentSize)
    }
  }
}
