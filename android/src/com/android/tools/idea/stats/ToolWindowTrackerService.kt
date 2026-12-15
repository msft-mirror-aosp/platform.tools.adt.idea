/*
 * Copyright (C) 2018 The Android Open Source Project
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
package com.android.tools.idea.stats

import com.android.tools.analytics.UsageTracker
import com.android.tools.analytics.withProjectId
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.EventKind
import com.google.wireless.android.sdk.stats.StudioToolWindowActionStats
import com.google.wireless.android.sdk.stats.StudioToolWindowActionStats.EventType
import com.google.wireless.android.sdk.stats.StudioToolWindowUsageStats
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import java.awt.EventQueue
import java.awt.event.InputEvent
import org.jetbrains.annotations.TestOnly

/**
 * Tracks tool window usage by listening to state changes. [ToolWindowManagerListener]'s [stateChanged] method doesn't actually contain
 * which tool window was changed, so we calculate it by tracking all registered tool window states in a state map and checking which tool
 * window(s) state was changed. Note: If a tool window is active and the user opens another tool window in the same group, then the active
 * tool window is closed and the new tool window is opened. This triggers 2 events (1 close and 1 open).
 *
 * Also implements [StudioActivePeriodTracker.Listener] to accumulate time-based visibility and focus statistics per tool window over each
 * Studio active period and log [StudioToolWindowUsageStats] events.
 */
class ToolWindowTrackerService(private val project: Project) : ToolWindowManagerListener, StudioActivePeriodTracker.Listener {
  private val stateMap = HashMap<String, ToolWindowState>()
  private val usageMap = HashMap<String, ToolWindowUsageCounter>()
  private var focusedToolWindowId: String? = null
  override var hasPending = false
    private set

  private var activePeriodTrackerProvider: () -> StudioActivePeriodTracker = { StudioActivePeriodTracker.getInstance() }

  init {
    val toolWindowManager = ToolWindowManager.getInstance(project)
    for (id in toolWindowManager.toolWindowIds) {
      val window = toolWindowManager.getToolWindow(id)
      stateMap[id] = getToolWindowState(window)
      if (window != null) {
        val isFocused = window.isActive
        if (isFocused) {
          focusedToolWindowId = id
        }
        usageMap[id] =
          ToolWindowUsageCounter(
            lastVisible = window.isVisible || isFocused,
            lastFocused = isFocused,
            lastType = getToolWindowType(window),
          )
      }
    }
  }

  companion object {
    @JvmStatic fun getInstance(project: Project) = project.service<ToolWindowTrackerService>()
  }

  override fun toolWindowsRegistered(ids: List<String>, toolWindowManager: ToolWindowManager) {
    if (ids.isEmpty()) return
    // The state used by the legacy STUDIO_TOOL_WINDOW_ACTION_STATS logging is recorded synchronously on the calling thread, which may be
    // a background thread, to keep that logging unchanged.
    for (id in ids) {
      val state = getToolWindowState(toolWindowManager.getToolWindow(id))
      synchronized(stateMap) { stateMap[id] = state }
    }
    val app = ApplicationManager.getApplication()
    if (app == null || app.isDispatchThread) {
      registerUsageCounters(ids, toolWindowManager)
    } else {
      val idsCopy = ids.toList()
      app.invokeLater({ registerUsageCounters(idsCopy, toolWindowManager) }, ModalityState.any(), project.disposed)
    }
  }

  private fun registerUsageCounters(ids: List<String>, toolWindowManager: ToolWindowManager) {
    if (project.isDisposed) return
    activePeriodTrackerProvider().onTick()
    for (id in ids) {
      val window = toolWindowManager.getToolWindow(id)
      if (window != null && id !in usageMap) {
        val isFocused = window.isActive
        if (isFocused) {
          focusedToolWindowId = id
        }
        usageMap[id] =
          ToolWindowUsageCounter(
            lastVisible = window.isVisible || isFocused,
            lastFocused = isFocused,
            lastType = getToolWindowType(window),
          )
      }
    }
  }

  override fun stateChanged() {
    val toolWindowManager = ToolWindowManager.getInstance(project)
    synchronized(stateMap) {
      for ((id, previousState) in stateMap) {
        val window = toolWindowManager.getToolWindow(id)
        val currentState = getToolWindowState(window)

        if (currentState == previousState) {
          continue
        }

        val stats =
          StudioToolWindowActionStats.newBuilder()
            .setToolWindowId(id)
            .setEventType(currentState.eventType)
            .setToolWindowType(getToolWindowType(window))
            .build()

        val builder =
          AndroidStudioEvent.newBuilder().setKind(EventKind.STUDIO_TOOL_WINDOW_ACTION_STATS).setStudioToolWindowActionStats(stats)

        UsageTracker.log(builder)
        stateMap[id] = currentState
      }
    }

    syncUsageStates(toolWindowManager)
  }

  fun onFocusOwnerChanged() {
    if (project.isDisposed) return
    val toolWindowManager = ToolWindowManager.getInstance(project)
    if (toolWindowManager.activeToolWindowId == focusedToolWindowId) return
    syncUsageStates(toolWindowManager)
  }

  private fun syncUsageStates(toolWindowManager: ToolWindowManager) {
    val tracker = activePeriodTrackerProvider()
    tracker.onTick()
    if (tracker.isInActivePeriod) {
      updateUsageStates(toolWindowManager, deltaMs = 0L, recordTransitions = true)
      return
    }
    // Record the current states before a new active period possibly starts, so that transitions carried over to that period are counted
    // only for the tool windows that are still shown/focused after the change being processed.
    updateUsageStates(toolWindowManager, deltaMs = 0L, recordTransitions = false)
    if (EventQueue.getCurrentEvent() is InputEvent) {
      tracker.onUserActivity()
    }
  }

  override fun onActiveTime(deltaMs: Long) {
    if (project.isDisposed) return
    updateUsageStates(ToolWindowManager.getInstance(project), deltaMs = deltaMs, recordTransitions = true)
  }

  override fun onCommitPending() {
    if (!hasPending) return
    hasPending = false
    for (counter in usageMap.values) {
      counter.committedVisibleMs += counter.pendingVisibleMs
      counter.committedFocusedMs += counter.pendingFocusedMs
      counter.committedShownCount += counter.pendingShownCount
      counter.committedFocusedCount += counter.pendingFocusedCount
      counter.pendingVisibleMs = 0L
      counter.pendingFocusedMs = 0L
      counter.pendingShownCount = 0
      counter.pendingFocusedCount = 0
    }
  }

  override fun onActivePeriodStarted() {
    // Count the transitions that happened while there was no active period, or whose pending counts were discarded, for the tool windows
    // that are still shown/focused. Without this, a tool window focused by the very click that starts an active period would not be
    // counted, because the focus change is processed before the active period starts.
    for (counter in usageMap.values) {
      if (counter.uncountedShown) {
        counter.uncountedShown = false
        counter.pendingShownCount++
        hasPending = true
      }
      if (counter.uncountedFocused) {
        counter.uncountedFocused = false
        counter.pendingFocusedCount++
        hasPending = true
      }
    }
  }

  override fun onDiscardPending() {
    if (!hasPending) return
    hasPending = false
    for (counter in usageMap.values) {
      // A discarded transition of a tool window that is still shown/focused is carried over to the next active period.
      if (counter.pendingShownCount > 0 && counter.lastVisible) {
        counter.uncountedShown = true
      }
      if (counter.pendingFocusedCount > 0 && counter.lastFocused) {
        counter.uncountedFocused = true
      }
      counter.pendingVisibleMs = 0L
      counter.pendingFocusedMs = 0L
      counter.pendingShownCount = 0
      counter.pendingFocusedCount = 0
    }
  }

  override fun onFlushCommitted(activePeriodIndex: Int) {
    val currentIds = if (project.isDisposed) emptySet() else ToolWindowManager.getInstance(project).toolWindowIds.toSet()
    val statsToLog = ArrayList<StudioToolWindowUsageStats>()
    val iterator = usageMap.entries.iterator()
    while (iterator.hasNext()) {
      val (id, counter) = iterator.next()
      if (counter.committedVisibleMs > 0L) {
        statsToLog.add(
          StudioToolWindowUsageStats.newBuilder()
            .setActivePeriodIndex(activePeriodIndex)
            .setToolWindowId(id)
            .setToolWindowType(counter.lastType)
            .setVisibleDurationMs(counter.committedVisibleMs)
            .setFocusedDurationMs(counter.committedFocusedMs)
            .setShownCount(counter.committedShownCount)
            .setFocusedCount(counter.committedFocusedCount)
            .build()
        )
      }
      counter.committedVisibleMs = 0L
      counter.committedFocusedMs = 0L
      counter.committedShownCount = 0
      counter.committedFocusedCount = 0
      if (id !in currentIds && counter.pendingVisibleMs == 0L && counter.pendingShownCount == 0 && counter.pendingFocusedCount == 0) {
        iterator.remove()
      }
    }
    if (statsToLog.isNotEmpty()) {
      logUsageStats(statsToLog)
    }
  }

  private fun logUsageStats(statsToLog: List<StudioToolWindowUsageStats>) {
    val eventTemplate =
      AndroidStudioEvent.newBuilder()
        .setKind(EventKind.STUDIO_TOOL_WINDOW_USAGE_STATS)
        .withProjectId(if (project.isDisposed) null else project)
    for (usageStats in statsToLog) {
      UsageTracker.log(eventTemplate.clone().setStudioToolWindowUsageStats(usageStats))
    }
  }

  private fun updateUsageStates(toolWindowManager: ToolWindowManager, deltaMs: Long, recordTransitions: Boolean) {
    val currentIds = toolWindowManager.toolWindowIds
    val seenIds = HashSet<String>(currentIds.size)
    var newFocusedId: String? = null
    for (id in currentIds) {
      seenIds.add(id)
      val window = toolWindowManager.getToolWindow(id) ?: continue
      val isFocused = window.isActive
      if (isFocused) {
        newFocusedId = id
      }
      val isVisible = window.isVisible || isFocused
      val type = getToolWindowType(window)

      val counter = usageMap[id]
      if (counter == null) {
        // A tool window seen here for the first time is counted as shown/focused if it is visible/focused. This may overcount by one for
        // a tool window that was visible in the previous Studio run and was restored rather than shown by the user, because the two cases
        // are indistinguishable at this point.
        val newCounter = ToolWindowUsageCounter(lastVisible = isVisible, lastFocused = isFocused, lastType = type)
        if (recordTransitions) {
          if (isVisible) {
            newCounter.pendingShownCount++
            hasPending = true
          }
          if (isFocused) {
            newCounter.pendingFocusedCount++
            hasPending = true
          }
        } else {
          newCounter.uncountedShown = isVisible
          newCounter.uncountedFocused = isFocused
        }
        usageMap[id] = newCounter
      } else {
        if (deltaMs > 0L && counter.lastVisible) {
          counter.pendingVisibleMs += deltaMs
          if (counter.lastFocused) {
            counter.pendingFocusedMs += deltaMs
          }
          hasPending = true
        }
        if (!counter.lastVisible && isVisible) {
          if (recordTransitions) {
            counter.pendingShownCount++
            hasPending = true
          } else {
            counter.uncountedShown = true
          }
        }
        if (!counter.lastFocused && isFocused) {
          if (recordTransitions) {
            counter.pendingFocusedCount++
            hasPending = true
          } else {
            counter.uncountedFocused = true
          }
        }
        if (!isVisible) {
          counter.uncountedShown = false
        }
        if (!isFocused) {
          counter.uncountedFocused = false
        }
        counter.lastVisible = isVisible
        counter.lastFocused = isFocused
        counter.lastType = type
      }
    }

    for ((id, counter) in usageMap) {
      if (id !in seenIds) {
        if (deltaMs > 0L && counter.lastVisible) {
          counter.pendingVisibleMs += deltaMs
          if (counter.lastFocused) {
            counter.pendingFocusedMs += deltaMs
          }
          hasPending = true
        }
        counter.lastVisible = false
        counter.lastFocused = false
        counter.uncountedShown = false
        counter.uncountedFocused = false
      }
    }
    focusedToolWindowId = newFocusedId
  }

  @TestOnly
  fun setActivePeriodTrackerForTest(tracker: StudioActivePeriodTracker) {
    activePeriodTrackerProvider = { tracker }
  }
}

private class ToolWindowUsageCounter(
  var lastVisible: Boolean,
  var lastFocused: Boolean,
  var lastType: StudioToolWindowActionStats.ToolWindowType,
  var committedVisibleMs: Long = 0L,
  var committedFocusedMs: Long = 0L,
  var committedShownCount: Int = 0,
  var committedFocusedCount: Int = 0,
  var pendingVisibleMs: Long = 0L,
  var pendingFocusedMs: Long = 0L,
  var pendingShownCount: Int = 0,
  var pendingFocusedCount: Int = 0,
  /** The tool window was shown at a time that is not counted as part of an active period, and is still visible. */
  var uncountedShown: Boolean = false,
  /** The tool window received focus at a time that is not counted as part of an active period, and is still focused. */
  var uncountedFocused: Boolean = false,
)

private sealed class ToolWindowState(val eventType: EventType) {
  object UNKNOWN : ToolWindowState(EventType.UNKNOWN_EVENT_TYPE)

  object OPENED : ToolWindowState(EventType.OPEN_EVENT_TYPE)

  object CLOSED : ToolWindowState(EventType.CLOSED_EVENT_TYPE)
}

private fun getToolWindowState(window: ToolWindow?): ToolWindowState {
  return when {
    window == null -> ToolWindowState.UNKNOWN
    window.isActive -> ToolWindowState.OPENED
    else -> ToolWindowState.CLOSED
  }
}

private fun getToolWindowType(window: ToolWindow?): StudioToolWindowActionStats.ToolWindowType {
  if (window == null) {
    return StudioToolWindowActionStats.ToolWindowType.UNKNOWN_TOOL_WINDOW_TYPE
  }

  return when (window.type) {
    ToolWindowType.DOCKED -> StudioToolWindowActionStats.ToolWindowType.DOCKED_TOOL_WINDOW_TYPE
    ToolWindowType.FLOATING -> StudioToolWindowActionStats.ToolWindowType.FLOATING_TOOL_WINDOW_TYPE
    ToolWindowType.SLIDING -> StudioToolWindowActionStats.ToolWindowType.SLIDING_TOOL_WINDOW_TYPE
    ToolWindowType.WINDOWED -> StudioToolWindowActionStats.ToolWindowType.WINDOWED_TOOL_WINDOW_TYPE
  }
}
