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
@file:Suppress("UnstableApiUsage")

package com.android.tools.idea.automatedupdates

import com.android.tools.idea.flags.StudioFlags
import com.intellij.ide.ActivityTracker
import com.intellij.ide.IdeBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.updateSettings.impl.PlatformUpdates
import com.intellij.openapi.updateSettings.impl.UpdateChecker
import com.intellij.openapi.updateSettings.impl.UpdateCheckerService
import com.intellij.openapi.updateSettings.impl.UpdateSettings
import com.intellij.openapi.util.BuildNumber
import com.intellij.serviceContainer.NonInjectable
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresEdt
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit.DAYS
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.MINUTES
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Android Studio update checker service overriding IntelliJ's [UpdateCheckerService]. We leave out "maintenance" tasks such as removing old
 * ignored build numbers and handling failed updates, because [UpdateCheckerProjectActivity] will call [UpdateCheckerService] for those
 * already.
 */
class AndroidStudioUpdateCheckerService
@NonInjectable
internal constructor(
  private val scheduledExecutor: ScheduledExecutorService,
  private val getPlatformUpdates: (UpdateSettings, ProgressIndicator?) -> PlatformUpdates,
  private val showDialog: (Project?) -> Unit,
) : UpdateCheckerService(), Disposable {
  // Needed by IntelliJ's service container
  @Suppress("unused")
  constructor() :
    this(
      scheduledExecutor = AppExecutorUtil.getAppScheduledExecutorService(),
      getPlatformUpdates = UpdateChecker::getPlatformUpdates,
      showDialog = { project -> UpdateDialog(project).show() },
    )

  private var scheduledCheck: ScheduledFuture<*>? = null
  private var isDisposed = false
  private var isDialogShowing = false
  private val _isUpdateAvailable = AtomicBoolean(false)

  val isUpdateAvailable: Boolean
    get() = _isUpdateAvailable.get()

  override fun queueNextCheck() {
    if (!StudioFlags.AUTOMATED_UPDATES_FLOW.get()) {
      super.queueNextCheck()
      return
    }
    queueNextCheck(CHECK_INTERVAL_MS)
  }

  @Synchronized
  override fun cancelChecks() {
    super.cancelChecks()
    scheduledCheck?.cancel(false)
    scheduledCheck = null
  }

  @Synchronized
  override fun dispose() {
    isDisposed = true
    cancelChecks()
  }

  /**
   * Runs an immediate update check if this is a new build or the check interval has elapsed; otherwise schedules a check for the remaining
   * interval.
   */
  override fun scheduleFirstCheck(settings: UpdateSettings) {
    if (!StudioFlags.AUTOMATED_UPDATES_FLOW.get()) {
      // If Studio-specific automated updates aren't enabled, just run the IntelliJ one since we're overriding it
      super.scheduleFirstCheck(settings)
      return
    }
    // TODO(b/579027849): check plugins
    if (!settings.isCheckNeeded) return

    val currentBuild = ApplicationInfo.getInstance().build
    val lastBuildChecked = BuildNumber.fromString(settings.lastBuildChecked)
    val timeSinceLastCheck = max(System.currentTimeMillis() - settings.lastTimeChecked, 0L)
    val delay =
      if (lastBuildChecked == null || currentBuild > lastBuildChecked || timeSinceLastCheck >= CHECK_INTERVAL_MS) {
        0L
      } else {
        CHECK_INTERVAL_MS - timeSinceLastCheck
      }
    queueNextCheck(delay)
  }

  @Synchronized
  private fun queueNextCheck(delay: Long) {
    if (isDisposed) return
    scheduledCheck?.cancel(false)
    scheduledCheck = scheduledExecutor.schedule({ checkUpdates() }, delay, MILLISECONDS)
    LOG.info("Next update check scheduled for ${MILLISECONDS.toMinutes(delay)} minutes")
  }

  /**
   * Runs a user-initiated update check (for example, from Settings > Updates), marks an update as available (showing the toolbar button),
   * and opens [UpdateDialog] if an update is found.
   */
  @RequiresEdt
  fun updateAndShowResult(project: Project?, customSettings: UpdateSettings? = null) {
    updateAndShowResult(project, customSettings, getPlatformUpdates)
  }

  /** For use with [TriggerFakeUpdateCheckAction]. Fake updates can be injected. */
  @RequiresEdt
  internal fun updateAndShowResult(
    project: Project?,
    customSettings: UpdateSettings? = null,
    getPlatformUpdates: (UpdateSettings, ProgressIndicator?) -> PlatformUpdates,
    saveLastCheckedInfo: Boolean = true,
  ) {
    ThreadingAssertions.assertEventDispatchThread()
    val settingsToCheck =
      customSettings
        ?: UpdateSettings().apply {
          state.copyFrom(UpdateSettings.getInstance().state)
          isCheckNeeded = true // ensure always checking since this would be called manually
        }
    var updateFound = false
    ProgressManager.getInstance()
      .run(
        object : Task.Modal(project, IdeBundle.message("updates.checking.progress"), true) {
          override fun run(indicator: ProgressIndicator) {
            updateFound =
              fetchPlatformUpdates(settingsToCheck, indicator, getPlatformUpdates, saveLastCheckedInfo) != null && !indicator.isCanceled
          }
        }
      )
    val app = ApplicationManager.getApplication()
    if (updateFound && !app.isDisposed) {
      markUpdateAvailable()
      if (project?.isDisposed != true) {
        showUpdateDialog(project)
      }
    } else {
      // TODO(b/579027849): show no-updates or error UI for user-initiated checks
    }
  }

  /** For use with [TriggerFakeUpdateCheckAction]. Runs a one-off background check with injected updates without rescheduling. */
  @Synchronized
  internal fun triggerScheduledCheck(getPlatformUpdates: (UpdateSettings, ProgressIndicator?) -> PlatformUpdates) {
    if (isDisposed) return
    scheduledExecutor.execute {
      checkUpdates(
        getPlatformUpdates = getPlatformUpdates,
        saveLastCheckedInfo = false,
        ignoreCheckNeededSetting = true,
        reschedule = false,
      )
    }
  }

  /** Triggers an update check and queues the next periodic check */
  private fun checkUpdates(
    getPlatformUpdates: (UpdateSettings, ProgressIndicator?) -> PlatformUpdates = this.getPlatformUpdates,
    saveLastCheckedInfo: Boolean = true,
    ignoreCheckNeededSetting: Boolean = false,
    reschedule: Boolean = true,
  ) {
    val settings = UpdateSettings.getInstance()
    val app = ApplicationManager.getApplication()
    try {
      var settingsSnapshot: UpdateSettings? = null
      app.invokeAndWait(
        {
          // Make a copy here because the ignored build numbers can be edited from settings on EDT. This is inside the invokeAndWait because
          // checkUpdates happens in the background
          if (!app.isDisposed && (ignoreCheckNeededSetting || settings.isCheckNeeded)) {
            settingsSnapshot =
              UpdateSettings().apply {
                state.copyFrom(settings.state)
                isCheckNeeded = true
              }
          }
        },
        ModalityState.any(),
      )
      val snapshot = settingsSnapshot ?: return
      val updateFound =
        fetchPlatformUpdates(snapshot, getPlatformUpdates = getPlatformUpdates, saveLastCheckedInfo = saveLastCheckedInfo) != null
      if (updateFound && !app.isDisposed) {
        // Re-check settings.isCheckNeeded on the EDT to avoid a cross-thread data race, since it is mutated from Settings on the EDT and
        // automatic checks could have been disabled while the fetch was in flight.
        app.invokeLater(
          {
            if (ignoreCheckNeededSetting || settings.isCheckNeeded) {
              markUpdateAvailable()
            }
          },
          app.disposed,
        )
      }
    } finally {
      // TODO(b/579027849): check plugins
      if (reschedule && !app.isDisposed) {
        // EDT check for same reason as above
        app.invokeLater(
          {
            if (settings.isCheckNeeded) {
              queueNextCheck()
            }
          },
          app.disposed,
        )
      }
    }
  }

  private fun markUpdateAvailable() {
    if (_isUpdateAvailable.compareAndSet(false, true)) {
      ActivityTracker.getInstance().inc()
    }
  }

  @RequiresEdt
  private fun showUpdateDialog(project: Project?) {
    if (isDialogShowing) {
      return
    }
    isDialogShowing = true
    try {
      showDialog(project)
    } finally {
      isDialogShowing = false
    }
  }

  private fun fetchPlatformUpdates(
    settings: UpdateSettings,
    indicator: ProgressIndicator? = null,
    getPlatformUpdates: (UpdateSettings, ProgressIndicator?) -> PlatformUpdates = this.getPlatformUpdates,
    saveLastCheckedInfo: Boolean = true,
  ): PlatformUpdates.Loaded? {
    // TODO(b/579027849): check plugins
    if (!settings.isCheckNeeded || indicator?.isCanceled == true) return null
    LOG.info("Checking for Android Studio updates")
    return try {
      val platformUpdates = getPlatformUpdates(settings, indicator)
      if (indicator?.isCanceled == true) return null
      when (platformUpdates) {
        is PlatformUpdates.Loaded -> {
          if (saveLastCheckedInfo) {
            UpdateSettings.getInstance().saveLastCheckedInfo()
          }
          LOG.info("Android Studio update found: ${platformUpdates.newBuild.number}")
          platformUpdates
        }
        is PlatformUpdates.Empty -> {
          if (saveLastCheckedInfo) {
            UpdateSettings.getInstance().saveLastCheckedInfo()
          }
          LOG.info("No Android Studio updates found")
          null
        }
        is PlatformUpdates.ConnectionError -> {
          LOG.info("Failed to check for Android Studio updates: ${platformUpdates.error.message}")
          null
        }
      }
    } finally {
      LOG.info("Finished checking for Android Studio updates")
    }
  }

  companion object {
    @JvmStatic
    fun getInstance(): AndroidStudioUpdateCheckerService? = serviceOrNull<UpdateCheckerService>() as? AndroidStudioUpdateCheckerService

    private val LOG = Logger.getInstance(AndroidStudioUpdateCheckerService::class.java)

    private val CHECK_INTERVAL_MS = MINUTES.toMillis(java.lang.Long.getLong("ide.updates.check.interval.minutes", DAYS.toMinutes(1)))
  }
}
