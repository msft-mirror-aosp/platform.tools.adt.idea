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
import com.android.tools.idea.testing.disposable
import com.android.tools.idea.testing.flags.overrideForTest
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.ActivityTracker
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.updateSettings.impl.PlatformUpdates
import com.intellij.openapi.updateSettings.impl.UpdateChain
import com.intellij.openapi.updateSettings.impl.UpdateOptions
import com.intellij.openapi.updateSettings.impl.UpdateSettings
import com.intellij.openapi.updateSettings.impl.parseUpdateData
import com.intellij.openapi.util.BuildNumber
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.runInEdtAndWait
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Delayed
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class AndroidStudioUpdateCheckerServiceTest {
  @get:Rule val projectRule = ProjectRule()

  private val originalUpdateOptions = UpdateOptions()
  private lateinit var backgroundExecutor: ExecutorService

  @Before
  fun setUp() {
    originalUpdateOptions.copyFrom(UpdateSettings.getInstance().state)
    backgroundExecutor = Executors.newSingleThreadExecutor()
    StudioFlags.AUTOMATED_UPDATES_FLOW.overrideForTest(true, projectRule.disposable)
  }

  @After
  fun tearDown() {
    backgroundExecutor.shutdownNow()
    backgroundExecutor.awaitTermination(5, TimeUnit.SECONDS)
    UpdateSettings.getInstance().state.copyFrom(originalUpdateOptions)
  }

  @Test
  fun queueNextCheck_cancelsPreviouslyScheduledCheck() {
    val scheduler = RecordingScheduledExecutorService(backgroundExecutor)
    val service = createService(scheduledExecutor = scheduler)

    service.queueNextCheck()
    service.queueNextCheck()

    assertThat(scheduler.scheduledTasks).hasSize(2)
    assertThat(scheduler.scheduledTasks[0].isCancelled).isTrue()
    assertThat(scheduler.scheduledTasks[1].isCancelled).isFalse()
  }

  @Test
  fun cancelChecks_cancelsScheduledCheck() {
    val scheduler = RecordingScheduledExecutorService(backgroundExecutor)
    val service = createService(scheduledExecutor = scheduler)

    service.queueNextCheck()
    service.cancelChecks()

    assertThat(scheduler.scheduledTasks).hasSize(1)
    assertThat(scheduler.scheduledTasks.single().isCancelled).isTrue()
  }

  @Test
  fun scheduledCheck_whenCheckDisabledInFlight_doesNotMarkUpdateAvailableOrReschedule() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = true
    settings.state.lastTimeChecked = 0L

    val scheduler = RecordingScheduledExecutorService(backgroundExecutor)
    val checkStarted = CountDownLatch(1)
    val releaseCheck = CountDownLatch(1)
    val dialogCount = AtomicInteger(0)

    val service =
      createService(
        scheduledExecutor = scheduler,
        getPlatformUpdates = { _, _ ->
          checkStarted.countDown()
          releaseCheck.await(5, TimeUnit.SECONDS)
          createFakeLoadedUpdate()
        },
        showDialog = { dialogCount.incrementAndGet() },
      )

    service.scheduleFirstCheck(settings)
    assertThat(checkStarted.await(5, TimeUnit.SECONDS)).isTrue()

    settings.isCheckNeeded = false
    service.cancelChecks()

    releaseCheck.countDown()
    backgroundExecutor.submit {}.get(5, TimeUnit.SECONDS)

    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(scheduler.scheduledTasks).hasSize(1)
    assertThat(scheduler.scheduledTasks.single().getDelay(TimeUnit.MILLISECONDS)).isEqualTo(0L)
    assertThat(service.isUpdateAvailable).isFalse()
    assertThat(dialogCount.get()).isEqualTo(0)
  }

  @Test
  fun scheduledCheck_whenUpdateFound_marksUpdateAvailableWithoutShowingDialog() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = true
    settings.state.lastTimeChecked = 0L

    val scheduler = RecordingScheduledExecutorService(backgroundExecutor)
    val dialogCount = AtomicInteger(0)
    val service =
      createService(
        scheduledExecutor = scheduler,
        getPlatformUpdates = { _, _ -> createFakeLoadedUpdate() },
        showDialog = { dialogCount.incrementAndGet() },
      )
    assertThat(service.isUpdateAvailable).isFalse()

    val initialActivityCount = ActivityTracker.getInstance().count
    service.scheduleFirstCheck(settings)
    backgroundExecutor.submit {}.get(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(service.isUpdateAvailable).isTrue()
    assertThat(ActivityTracker.getInstance().count).isGreaterThan(initialActivityCount)
    assertThat(dialogCount.get()).isEqualTo(0)
    assertThat(scheduler.scheduledTasks).hasSize(2)
    assertThat(scheduler.scheduledTasks[0].getDelay(TimeUnit.MILLISECONDS)).isEqualTo(0L)
    assertThat(scheduler.scheduledTasks[1].getDelay(TimeUnit.MILLISECONDS)).isGreaterThan(0L)
  }

  @Test
  fun scheduledCheck_whenNoUpdateFound_doesNotMarkUpdateAvailableOrShowDialog() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = true
    settings.state.lastTimeChecked = 0L

    val scheduler = RecordingScheduledExecutorService(backgroundExecutor)
    val dialogCount = AtomicInteger(0)
    val service =
      createService(
        scheduledExecutor = scheduler,
        getPlatformUpdates = { _, _ -> PlatformUpdates.Empty },
        showDialog = { dialogCount.incrementAndGet() },
      )

    service.scheduleFirstCheck(settings)
    backgroundExecutor.submit {}.get(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(service.isUpdateAvailable).isFalse()
    assertThat(dialogCount.get()).isEqualTo(0)
    assertThat(scheduler.scheduledTasks).hasSize(2)
  }

  @Test
  fun triggerScheduledCheck_marksUpdateAvailableWithoutShowingDialogSavingOrRescheduling() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = false
    settings.state.lastTimeChecked = 0L

    val scheduler = RecordingScheduledExecutorService(backgroundExecutor)
    val dialogCount = AtomicInteger(0)
    val service = createService(scheduledExecutor = scheduler, showDialog = { dialogCount.incrementAndGet() })

    val initialActivityCount = ActivityTracker.getInstance().count
    service.triggerScheduledCheck(getPlatformUpdates = { _, _ -> createFakeLoadedUpdate() })
    backgroundExecutor.submit {}.get(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(service.isUpdateAvailable).isTrue()
    assertThat(ActivityTracker.getInstance().count).isGreaterThan(initialActivityCount)
    assertThat(dialogCount.get()).isEqualTo(0)
    assertThat(settings.lastTimeChecked).isEqualTo(0L)
    assertThat(settings.isCheckNeeded).isFalse()
    assertThat(scheduler.scheduledTasks).isEmpty()
  }

  @Test
  fun scheduledCheck_whenOnlyPluginsCheckNeeded_skipsFetchAndLastCheckedUpdate() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = false
    settings.isPluginsCheckNeeded = true
    settings.state.lastTimeChecked = 0L

    val scheduler = RecordingScheduledExecutorService(backgroundExecutor)
    val fetchCount = AtomicInteger(0)

    val service =
      createService(
        scheduledExecutor = scheduler,
        getPlatformUpdates = { _, _ ->
          fetchCount.incrementAndGet()
          PlatformUpdates.Empty
        },
      )

    // scheduleFirstCheck should not schedule or run anything.
    service.scheduleFirstCheck(settings)
    assertThat(scheduler.scheduledTasks).isEmpty()

    // Even if queueNextCheck() is triggered externally, firing it must not fetch platform updates or save last checked info.
    service.queueNextCheck()
    assertThat(scheduler.scheduledTasks).hasSize(1)
    scheduler.scheduledTasks.single().run()
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(fetchCount.get()).isEqualTo(0)
    assertThat(settings.lastTimeChecked).isEqualTo(0L)
    assertThat(scheduler.scheduledTasks).hasSize(1)
  }

  @Test
  fun updateAndShowResult_whenCancelledAfterLoaded_doesNotSaveLastCheckedInfoOrShowDialog() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = true
    settings.state.lastTimeChecked = 0L
    val dialogCount = AtomicInteger(0)

    val service =
      createService(
        getPlatformUpdates = { _, indicator ->
          indicator?.cancel()
          createFakeLoadedUpdate()
        },
        showDialog = { dialogCount.incrementAndGet() },
      )

    runInEdtAndWait { service.updateAndShowResult(projectRule.project, settings) }

    assertThat(settings.lastTimeChecked).isEqualTo(0L)
    assertThat(service.isUpdateAvailable).isFalse()
    assertThat(dialogCount.get()).isEqualTo(0)
  }

  @Test
  fun updateAndShowResult_whenCancelledAfterEmpty_doesNotSaveLastCheckedInfo() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = true
    settings.state.lastTimeChecked = 0L

    val service =
      createService(
        getPlatformUpdates = { _, indicator ->
          indicator?.cancel()
          PlatformUpdates.Empty
        }
      )

    runInEdtAndWait { service.updateAndShowResult(projectRule.project, settings) }

    assertThat(settings.lastTimeChecked).isEqualTo(0L)
    assertThat(service.isUpdateAvailable).isFalse()
  }

  @Test
  fun updateAndShowResult_whenNoUpdateFound_doesNotMarkUpdateAvailableOrShowDialog() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = true
    val dialogCount = AtomicInteger(0)
    val service =
      createService(
        getPlatformUpdates = { _, _ -> PlatformUpdates.Empty },
        showDialog = { dialogCount.incrementAndGet() },
      )

    runInEdtAndWait { service.updateAndShowResult(projectRule.project, settings) }

    assertThat(service.isUpdateAvailable).isFalse()
    assertThat(dialogCount.get()).isEqualTo(0)
  }

  @Test
  fun updateAndShowResult_deduplicatesAlreadyOpenDialog() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = true
    val dialogCount = AtomicInteger(0)
    lateinit var service: AndroidStudioUpdateCheckerService

    service =
      createService(
        getPlatformUpdates = { _, _ -> createFakeLoadedUpdate() },
        showDialog = { project ->
          if (dialogCount.incrementAndGet() == 1) {
            // Simulate a second trigger while the first UpdateDialog is still open.
            service.updateAndShowResult(project, settings)
          }
        },
      )

    runInEdtAndWait { service.updateAndShowResult(projectRule.project, settings) }

    assertThat(dialogCount.get()).isEqualTo(1)

    // Once the first dialog closes, a subsequent check can show the dialog again.
    runInEdtAndWait { service.updateAndShowResult(projectRule.project, settings) }
    assertThat(dialogCount.get()).isEqualTo(2)
  }

  @Test
  fun updateAndShowResult_withDefaultSettingsAndAutoCheckDisabled_stillChecksAndShowsDialog() {
    val settings = UpdateSettings.getInstance()
    settings.isCheckNeeded = false
    val dialogCount = AtomicInteger(0)
    var receivedCheckNeeded: Boolean? = null

    val service =
      createService(
        getPlatformUpdates = { checkedSettings, _ ->
          receivedCheckNeeded = checkedSettings.isCheckNeeded
          createFakeLoadedUpdate()
        },
        showDialog = { dialogCount.incrementAndGet() },
      )
    assertThat(service.isUpdateAvailable).isFalse()

    val initialActivityCount = ActivityTracker.getInstance().count
    runInEdtAndWait { service.updateAndShowResult(projectRule.project) }

    assertThat(receivedCheckNeeded).isTrue()
    assertThat(service.isUpdateAvailable).isTrue()
    assertThat(ActivityTracker.getInstance().count).isGreaterThan(initialActivityCount)
    assertThat(dialogCount.get()).isEqualTo(1)
    assertThat(settings.isCheckNeeded).isFalse()
  }

  private fun createService(
    scheduledExecutor: ScheduledExecutorService = RecordingScheduledExecutorService(backgroundExecutor),
    getPlatformUpdates: (UpdateSettings, ProgressIndicator?) -> PlatformUpdates = { _, _ -> PlatformUpdates.Empty },
    showDialog: (Project?) -> Unit = {},
  ): AndroidStudioUpdateCheckerService =
    AndroidStudioUpdateCheckerService(
        scheduledExecutor = scheduledExecutor,
        getPlatformUpdates = getPlatformUpdates,
        showDialog = showDialog,
      )
      .also { Disposer.register(projectRule.disposable, it) }

  private fun createFakeLoadedUpdate(): PlatformUpdates.Loaded {
    val currentBuild = ApplicationInfo.getInstance().build
    val productCode = currentBuild.productCode
    val nextComponents =
      currentBuild.components.map { if (it == BuildNumber.SNAPSHOT_VALUE) 1 else it }.toIntArray().also { it[it.lastIndex] += 1 }
    val nextBuildNumber = BuildNumber(productCode, *nextComponents)
    val xml =
      """
      <products>
        <product name="Android Studio">
          <code>$productCode</code>
          <channel id="$productCode-test" status="release">
            <build number="${nextBuildNumber.asString()}" version="Test Version"/>
          </channel>
        </product>
      </products>
      """
        .trimIndent()
    val product = checkNotNull(parseUpdateData(xml, productCode))
    val channel = product.channels.single()
    val build = channel.builds.single()
    return PlatformUpdates.Loaded(
      newBuild = build,
      updatedChannel = channel,
      patches = UpdateChain(listOf(currentBuild, build.number), null),
    )
  }

  private class RecordingScheduledExecutorService(private val executor: ExecutorService) :
    ScheduledExecutorService, ExecutorService by executor {
    val scheduledTasks = mutableListOf<ManualScheduledFuture<*>>()

    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
      ManualScheduledFuture<Any?>(command, unit.toMillis(delay)).also { task ->
        scheduledTasks.add(task)
        if (delay == 0L) {
          executor.execute(task)
        }
      }

    override fun <V> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> =
      throw UnsupportedOperationException()

    override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*> =
      throw UnsupportedOperationException()

    override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
      throw UnsupportedOperationException()
  }

  private class ManualScheduledFuture<V>(runnable: Runnable, private val delayMs: Long) :
    FutureTask<V>(runnable, null), ScheduledFuture<V> {
    override fun getDelay(unit: TimeUnit): Long = unit.convert(delayMs, TimeUnit.MILLISECONDS)

    override fun compareTo(other: Delayed): Int = delayMs.compareTo(other.getDelay(TimeUnit.MILLISECONDS))
  }
}
