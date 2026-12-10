/*
 * Copyright (C) 2024 The Android Open Source Project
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
package com.android.tools.profilers.leakcanary

import com.android.sdklib.AndroidVersion
import com.android.tools.adtui.model.FakeTimer
import com.android.tools.adtui.model.Range
import com.android.tools.idea.transport.faketransport.FakeGrpcChannel
import com.android.tools.idea.transport.faketransport.FakeTransportService
import com.android.tools.idea.transport.faketransport.commands.CommandHandler
import com.android.tools.profiler.proto.Commands
import com.android.tools.profiler.proto.Common
import com.android.tools.profiler.proto.LeakCanary
import com.android.tools.profilers.FakeFeatureTracker
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.SessionArtifactUtils
import com.android.tools.profilers.StudioProfilers
import com.android.tools.profilers.WithFakeTimer
import com.android.tools.profilers.sessions.SessionItem
import com.android.tools.profilers.taskbased.home.StartTaskSelectionError.StartTaskSelectionErrorCode
import com.android.tools.profilers.tasks.ProfilerTaskType
import com.android.tools.profilers.tasks.analytics.LeakCanaryPreStartCheckResult
import com.android.tools.profilers.tasks.analytics.LeakCanaryStartErrorCode
import com.android.tools.profilers.tasks.analytics.LeakCanaryUiAction
import com.android.tools.profilers.tasks.analytics.TaskAttachmentPoint
import com.android.tools.profilers.tasks.analytics.TaskFinishedState
import com.android.tools.profilers.tasks.args.singleartifact.cpu.CpuTaskArgs
import com.android.tools.profilers.tasks.args.singleartifact.leakcanary.LeakCanaryTaskArgs
import com.android.tools.profilers.tasks.taskhandlers.TaskHandlerTestUtils
import com.google.common.truth.Truth
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.LoggedErrorProcessor
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.doReturn

class LeakCanaryTaskHandlerTest : WithFakeTimer {
  @get:org.junit.Rule val applicationRule = ApplicationRule()

  override val timer = FakeTimer()
  private val transportService = FakeTransportService(timer)

  /**
   * Executes a blocking block of code (like stage.startListening() or leakCanaryTaskHandler.startTask()) on a background thread while
   * continuously polling the FakeTimer and transportPoller on the main thread. This prevents deadlocks when the background task awaits a
   * transport event.
   */
  private fun runWithPolling(block: () -> Unit) {
    val executor = Executors.newSingleThreadExecutor()
    val future = executor.submit { block() }
    while (!future.isDone) {
      timer.tick(FakeTimer.ONE_SECOND_IN_NS)
      profilers.transportPoller.poll()
      Thread.sleep(10)
    }
    future.get()
    executor.shutdown()
  }

  @Rule @JvmField val grpcChannel = FakeGrpcChannel("LeakCanaryTaskHandlerTestChannel", transportService)
  private lateinit var profilers: StudioProfilers
  private lateinit var ideProfilerServices: FakeIdeProfilerServices
  private lateinit var leakCanaryTaskHandler: LeakCanaryTaskHandler

  @Before
  fun setup() {
    ideProfilerServices = FakeIdeProfilerServices().apply { enableLeakCanaryOccurrences(true) }
    profilers = StudioProfilers(ProfilerClient(grpcChannel.channel), ideProfilerServices, timer)

    // Spy on profilers to mock the current process, required by the
    // LeakCanaryTaskHandler to attach the JVMTI agent during startup.
    profilers = org.mockito.Mockito.spy(profilers)
    org.mockito.Mockito.`when`(profilers.process).thenReturn(FakeTransportService.FAKE_PROCESS)

    val mockSession =
      Common.Session.newBuilder()
        .setStartTimestamp(System.currentTimeMillis())
        .setPid(FakeTransportService.FAKE_PROCESS.pid)
        .setSessionId(FakeTransportService.FAKE_PROCESS.pid.toLong())
        .setStreamId(FakeTransportService.FAKE_DEVICE_ID)
        .setEndTimestamp(System.currentTimeMillis() + 10000000)
        .build()

    org.mockito.Mockito.`when`(profilers.session).thenReturn(mockSession)

    val mockSessionMetadata = Common.SessionMetaData.newBuilder().setType(Common.SessionMetaData.SessionType.FULL).build()

    // Spy on the sessions manager to return our spied profilers and mock session.
    // This ensures the task handler uses the correct mocked environment.
    val sessionsManager = org.mockito.Mockito.spy(profilers.sessionsManager)
    org.mockito.Mockito.`when`(sessionsManager.studioProfilers).thenReturn(profilers)
    org.mockito.Mockito.`when`(sessionsManager.selectedSession).thenReturn(mockSession)
    org.mockito.Mockito.`when`(profilers.sessionsManager).thenReturn(sessionsManager)

    val sessionItem = SessionItem(profilers, mockSession, mockSessionMetadata)
    leakCanaryTaskHandler = LeakCanaryTaskHandler(sessionsManager)
    profilers.addTaskHandler(ProfilerTaskType.LEAKCANARY, leakCanaryTaskHandler)
    profilers.sessionsManager.currentTaskType = ProfilerTaskType.LEAKCANARY
    profilers.sessionsManager.mySessionItems[mockSession.sessionId] = sessionItem
    profilers.sessionsManager.mySessionMetaDatas[mockSession.sessionId] = mockSessionMetadata
    profilers.sessionsManager.setSession(mockSession)

    // Register default command handlers for the JVMTI agent attachment sequence
    // and device mode setup to prevent tests from failing during task startup.
    val handler = FakeLeakCanaryCommandHandler(timer, profilers, listOf(), 0)
    transportService.setCommandHandler(Commands.Command.CommandType.ATTACH_AGENT, handler)
    transportService.setCommandHandler(Commands.Command.CommandType.SET_STUDIO_LEAKCANARY_MODE, handler)
    transportService.setCommandHandler(Commands.Command.CommandType.FORCE_DUMP_LEAKCANARY_ON_DEVICE, handler)
    // Stopping a recording always sends this command, and FakeTransportService fails a command that has no handler.
    transportService.setCommandHandler(Commands.Command.CommandType.STOP_LEAKCANARY_OBJECT_COUNT_TRACKING, handler)
  }

  @Test
  fun `setUpStage - check stage is not null and its of LeakCanaryModel type`() {
    leakCanaryTaskHandler.setupStage()
    assertNotNull(leakCanaryTaskHandler.stage)
    assertNotNull(leakCanaryTaskHandler.stage as LeakCanaryModel)
    // By default, no leaks exist
    assertEquals(0, (leakCanaryTaskHandler.stage as LeakCanaryModel).leaks.value.size)
    assertSame(leakCanaryTaskHandler.stage as LeakCanaryModel, profilers.stage as LeakCanaryModel)
  }

  @Test
  fun `startCapture and stopCapture - starting LeakCanary and fetching events till stop`() {
    val startTime = System.currentTimeMillis()
    transportService.setCommandHandler(
      Commands.Command.CommandType.START_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(
        timer,
        profilers,
        listOf("SingleApplicationLeak.txt", "SingleApplicationLeakAnalyzeCmd.txt", "MultiApplicationLeak.txt", "NoLeak.txt"),
        startTime,
      ),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.GET_LEAKCANARY_THRESHOLD,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.STOP_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    leakCanaryTaskHandler.setupStage()
    val stage = leakCanaryTaskHandler.stage as LeakCanaryModel
    runWithPolling { leakCanaryTaskHandler.startTask(LeakCanaryTaskArgs(false, null)) }
    // Wait for listener to receive events
    timer.tick(FakeTimer.ONE_SECOND_IN_NS)
    // Verify leak events
    assertEquals(4, stage.leaks.value.size) // 4 events are sent
    leakCanaryTaskHandler.stopTask()
    // After stage exit we get all events
    assertEquals(4, stage.leaks.value.size) // 4 events are sent
    // Leaving the task while no analysis runs is a normal finish, not a Stop click.
    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(1, tracker.getTaskFinishedCount(TaskFinishedState.COMPLETED))
    assertEquals(0, tracker.getTaskFinishedCount(TaskFinishedState.USER_CANCELLED))
    assertEquals(0, tracker.getLeakCanaryUiActionCount(LeakCanaryUiAction.STOP_RECORDING_CLICKED))

    val infoEvents =
      LeakCanaryModel.getLeakCanaryAnalysisInfo(
        profilers.client,
        profilers.session,
        Range(Long.MIN_VALUE.toDouble(), Long.MAX_VALUE.toDouble()),
      )
    assertEquals(1, infoEvents.size)
    assertEquals(Common.Event.Kind.LEAKCANARY_ANALYSIS_STATUS, infoEvents[0].kind)
  }

  @Test
  fun `startCapture, stopCapture and load test - send events stop and reload the recording`() {
    val startTime = System.currentTimeMillis()
    transportService.setCommandHandler(
      Commands.Command.CommandType.START_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(
        timer,
        profilers,
        listOf("SingleApplicationLeak.txt", "SingleApplicationLeakAnalyzeCmd.txt", "MultiApplicationLeak.txt", "NoLeak.txt"),
        startTime,
      ),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.GET_LEAKCANARY_THRESHOLD,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.STOP_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    leakCanaryTaskHandler.setupStage()
    val stage = leakCanaryTaskHandler.stage as LeakCanaryModel
    runWithPolling { leakCanaryTaskHandler.startTask(LeakCanaryTaskArgs(false, null)) }
    timer.tick(FakeTimer.ONE_SECOND_IN_NS)
    leakCanaryTaskHandler.stopTask()
    // After stage exit we get all events
    assertEquals(4, stage.leaks.value.size) // 4 events are sent

    // Verify one info event is there
    val infoEvents =
      LeakCanaryModel.getLeakCanaryAnalysisInfo(
        profilers.client,
        profilers.session,
        Range(profilers.session.startTimestamp.toDouble(), profilers.session.endTimestamp.toDouble()),
      )

    assertEquals(1, infoEvents.size)
    assertEquals(Common.Event.Kind.LEAKCANARY_ANALYSIS_STATUS, infoEvents[0].kind)

    stage.clearLeaks()
    assertEquals(0, stage.leaks.value.size) // 0 events are clear

    val leakCanarySessionArtifact =
      LeakCanarySessionArtifact.getSessionArtifacts(profilers, profilers.session, Common.SessionMetaData.getDefaultInstance())

    assertEquals(1, leakCanarySessionArtifact.size)
    val result = leakCanaryTaskHandler.loadTask(LeakCanaryTaskArgs(false, leakCanarySessionArtifact[0] as LeakCanarySessionArtifact))

    assertTrue(result)
    assertEquals(4, stage.leaks.value.size) // 4 leaks after load
  }

  @Test
  fun `library version is saved with the flag on`() {
    leakCanaryTaskHandler.saveLibraryVersion(streamId = 1, pid = 10, thresholdEvent(version = "1.1.0"))

    assertEquals("1.1.0", loadStudioLeakCanaryVersion(ideProfilerServices.temporaryProfilerPreferences, streamId = 1, pid = 10))
  }

  @Test
  fun `library version is not saved with the flag off`() {
    ideProfilerServices.enableLeakCanaryOccurrences(false)

    leakCanaryTaskHandler.saveLibraryVersion(streamId = 1, pid = 10, thresholdEvent(version = "1.1.0"))

    assertEquals(null, loadStudioLeakCanaryVersion(ideProfilerServices.temporaryProfilerPreferences, streamId = 1, pid = 10))
  }

  @Test
  fun `isProjectProcess matches the project app and its sub-processes`() {
    assertTrue(isProjectProcess("com.app", "com.app"))
    assertTrue(isProjectProcess("com.app", "com.app:leakcanary"))
    assertFalse(isProjectProcess("com.app", "com.other.app"))
    assertFalse(isProjectProcess(null, "com.app"))
    assertFalse(isProjectProcess("", "com.app"))
  }

  @Test
  fun `check before recording saves the library version`() {
    val streamId = FakeTransportService.FAKE_DEVICE_ID
    val pid = FakeTransportService.FAKE_PROCESS.pid
    val preferences = ideProfilerServices.temporaryProfilerPreferences

    runPreStartCheck(threshold = 5, version = "1.1.0", isDone = { loadStudioLeakCanaryVersion(preferences, streamId, pid) != null })

    assertEquals("1.1.0", loadStudioLeakCanaryVersion(preferences, streamId, pid))
  }

  @Test
  fun `check that passes sends PASSED and no start failure`() {
    runPreStartCheck(threshold = 5)

    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(listOf(LeakCanaryPreStartCheckResult.PASSED), tracker.leakCanaryPreStartChecks)
    assertEquals(0, tracker.taskStartFailedCount)
  }

  @Test
  fun `check without the library sends LIBRARY_NOT_INSTALLED_TIMEOUT and no start failure`() {
    runPreStartCheck(threshold = 0)

    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(listOf(LeakCanaryPreStartCheckResult.LIBRARY_NOT_INSTALLED_TIMEOUT), tracker.leakCanaryPreStartChecks)
    assertEquals(0, tracker.taskStartFailedCount)
  }

  @Test
  fun `check with reflection failure sends LIBRARY_REFLECTION_FAILED and no start failure`() {
    runPreStartCheck(threshold = -1)

    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(listOf(LeakCanaryPreStartCheckResult.LIBRARY_REFLECTION_FAILED), tracker.leakCanaryPreStartChecks)
    assertEquals(0, tracker.taskStartFailedCount)
  }

  @Test
  fun `check with a failed command send sends COMMAND_SEND_FAILED and no start failure`() {
    runPreStartCheck(threshold = null)

    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(listOf(LeakCanaryPreStartCheckResult.COMMAND_SEND_FAILED), tracker.leakCanaryPreStartChecks)
    assertEquals(0, tracker.taskStartFailedCount)
  }

  @Test
  fun `each check sends one result, also when another process is selected before it finishes`() {
    // The same pid with another name is another process for the check, and the fake events still match it.
    // The second check starts before the first one gets its reply.
    val otherProcess = FakeTransportService.FAKE_PROCESS.toBuilder().setName("com.other.app").build()

    runPreStartCheck(threshold = 5, processes = listOf(FakeTransportService.FAKE_PROCESS, otherProcess))

    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(listOf(LeakCanaryPreStartCheckResult.PASSED, LeakCanaryPreStartCheckResult.PASSED), tracker.leakCanaryPreStartChecks)
    assertEquals(0, tracker.taskStartFailedCount)
  }

  @Test
  fun `failed process start sends one task entered and one start failure with the real task`() {
    val session = useStartupSession()

    enterStartupTask(threshold = 0)

    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(1, tracker.taskEnteredCount)
    assertEquals(1, tracker.taskStartFailedCount)
    assertEquals(LeakCanaryStartErrorCode.LIBRARY_NOT_INSTALLED_TIMEOUT, tracker.lastTaskStartFailedMetadata?.leakCanaryStartStatus)
    assertEquals(session.sessionId, tracker.lastTaskMetadata?.taskId)
    assertEquals(TaskAttachmentPoint.NEW_PROCESS, tracker.lastTaskMetadata?.taskAttachmentPoint)
    assertEquals(ProfilerTaskType.LEAKCANARY, tracker.lastTaskMetadata?.taskType)
  }

  @Test
  fun `failed process start with reflection failure sends LIBRARY_REFLECTION_FAILED`() {
    useStartupSession()

    enterStartupTask(threshold = -1)

    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(LeakCanaryStartErrorCode.LIBRARY_REFLECTION_FAILED, tracker.lastTaskStartFailedMetadata?.leakCanaryStartStatus)
  }

  @Test
  fun `failed process start with a failed command send sends COMMAND_SEND_FAILED`() {
    useStartupSession()

    enterStartupTask(threshold = null)

    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(1, tracker.taskEnteredCount)
    assertEquals(1, tracker.taskStartFailedCount)
    assertEquals(LeakCanaryStartErrorCode.COMMAND_SEND_FAILED, tracker.lastTaskStartFailedMetadata?.leakCanaryStartStatus)
  }

  @Test
  fun `successful process start sends one task entered and no start failure`() {
    useStartupSession()
    val handler = FakeLeakCanaryCommandHandler(timer, profilers, listOf(), 0)
    transportService.setCommandHandler(Commands.Command.CommandType.START_LEAKCANARY_TASK, handler)
    transportService.setCommandHandler(Commands.Command.CommandType.STOP_LEAKCANARY_TASK, handler)

    enterStartupTask(threshold = 5)

    val tracker = ideProfilerServices.featureTracker as FakeFeatureTracker
    assertEquals(1, tracker.taskEnteredCount)
    assertEquals(0, tracker.taskStartFailedCount)
  }

  /**
   * Runs the check that happens when a process is selected, for each process in turn, and waits for all results.
   *
   * All checks run first, then the app replies to each one. So every check has sent its command before its reply comes, and a check never
   * misses its reply. A null [threshold] makes the command send fail.
   */
  private fun runPreStartCheck(
    threshold: Int?,
    version: String = "",
    processes: List<Common.Process> = listOf(FakeTransportService.FAKE_PROCESS),
    isDone: () -> Boolean = { (ideProfilerServices.featureTracker as FakeFeatureTracker).leakCanaryPreStartChecks.size >= processes.size },
  ) {
    val recorder = RecordingCommandHandler(timer)
    transportService.setCommandHandler(
      Commands.Command.CommandType.GET_LEAKCANARY_THRESHOLD,
      if (threshold == null) FailingCommandHandler(timer) else recorder,
    )
    val device = FakeTransportService.FAKE_DEVICE
    doReturn(FakeTransportService.FAKE_DEVICE_ID).`when`(profilers).getStreamId(device)

    runWithPolling {
      // The pool executor runs inline, so each command is sent when this returns.
      processes.forEach { leakCanaryTaskHandler.checkSupportForDeviceAndProcess(device, it) }
      if (threshold != null) {
        var replyTimestamp = System.currentTimeMillis()
        recorder.commandIds.toList().forEach { commandId ->
          // Each reply needs a newer timestamp, or the poller can skip it.
          replyTimestamp = maxOf(System.currentTimeMillis(), replyTimestamp + 1)
          val reply = thresholdReply(commandId, threshold, version, replyTimestamp)
          transportService.addEventToStream(FakeTransportService.FAKE_DEVICE_ID, reply)
        }
      }
      val deadline = System.currentTimeMillis() + 10_000
      while (!isDone() && System.currentTimeMillis() < deadline) {
        Thread.sleep(10)
      }
    }
  }

  private fun thresholdReply(commandId: Int, threshold: Int, version: String, timestamp: Long): Common.Event =
    Common.Event.newBuilder()
      .setPid(profilers.session.pid)
      .setCommandId(commandId)
      .setTimestamp(timestamp)
      .setKind(Common.Event.Kind.LEAKCANARY_THRESHOLD)
      .setLeakcanaryThreshold(Common.LeakCanaryThresholdData.newBuilder().setThreshold(threshold).setStudioLeakcanaryVersion(version))
      .build()

  /** Saves the id of each command and sends no reply. */
  private class RecordingCommandHandler(timer: FakeTimer) : CommandHandler(timer) {
    val commandIds: MutableList<Int> = Collections.synchronizedList(mutableListOf())

    override fun handleCommand(command: Commands.Command, events: MutableList<Common.Event>) {
      commandIds.add(command.commandId)
    }
  }

  /** Fails every command, like a command that could not be sent. */
  private class FailingCommandHandler(timer: FakeTimer) : CommandHandler(timer) {
    override fun handleCommand(command: Commands.Command, events: MutableList<Common.Event>) {
      throw RuntimeException("Command send failed in test")
    }
  }

  /** Makes the selected session a live Process start session, and returns it. */
  private fun useStartupSession(): Common.Session {
    val session =
      Common.Session.newBuilder()
        .setStartTimestamp(System.currentTimeMillis())
        .setPid(FakeTransportService.FAKE_PROCESS.pid)
        .setSessionId(FakeTransportService.FAKE_PROCESS.pid.toLong())
        .setStreamId(FakeTransportService.FAKE_DEVICE_ID)
        .setEndTimestamp(Long.MAX_VALUE)
        .build()
    val metadata = Common.SessionMetaData.newBuilder().setType(Common.SessionMetaData.SessionType.FULL).setIsStartupTask(true).build()
    // Read the spied sessions manager before stubbing, so no call on a spy happens in the middle of a stubbing.
    val sessionsManager = profilers.sessionsManager
    doReturn(session).`when`(profilers).session
    doReturn(session).`when`(sessionsManager).selectedSession
    doReturn(true).`when`(sessionsManager).isSessionAlive
    sessionsManager.mySessionMetaDatas[session.sessionId] = metadata
    return session
  }

  /**
   * Enters the LeakCanary task as a Process start, with the app answering the threshold check with [threshold]. A null [threshold] makes
   * the command send fail.
   */
  private fun enterStartupTask(threshold: Int?) {
    transportService.setCommandHandler(
      Commands.Command.CommandType.GET_LEAKCANARY_THRESHOLD,
      if (threshold == null) FailingCommandHandler(timer)
      else FakeLeakCanaryCommandHandler(timer, profilers, listOf(), 0, retainedObjectThreshold = threshold),
    )
    // A failed start logs an error. A logged error fails the test unless it is caught here.
    LoggedErrorProcessor.executeWith<RuntimeException>(
      object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> = Action.NONE
      }
    ) {
      runWithPolling { leakCanaryTaskHandler.enter(LeakCanaryTaskArgs(true, null)) }
    }
  }

  private fun thresholdEvent(version: String): Common.Event =
    Common.Event.newBuilder()
      .setKind(Common.Event.Kind.LEAKCANARY_THRESHOLD)
      .setLeakcanaryThreshold(Common.LeakCanaryThresholdData.newBuilder().setThreshold(5).setStudioLeakcanaryVersion(version))
      .build()

  @Test
  fun testCheckSupportForDeviceAndProcess() {
    // LeakCanary task only checks the process support in call to checkSupportForDeviceAndProcess.
    val device = TaskHandlerTestUtils.createDevice(AndroidVersion.VersionCodes.JELLY_BEAN)
    val profileableProcess = TaskHandlerTestUtils.createProcess(isProfileable = true)
    val debuggableProcess = TaskHandlerTestUtils.createProcess(isProfileable = false)

    assertNotNull(leakCanaryTaskHandler.checkSupportForDeviceAndProcess(device, profileableProcess))
    assertEquals(
      leakCanaryTaskHandler.checkSupportForDeviceAndProcess(device, profileableProcess)!!.startTaskSelectionErrorCode,
      StartTaskSelectionErrorCode.TASK_REQUIRES_DEBUGGABLE_PROCESS,
    )
    assertEquals(
      leakCanaryTaskHandler.checkSupportForDeviceAndProcess(device, debuggableProcess)!!.startTaskSelectionErrorCode,
      StartTaskSelectionErrorCode.LEAKCANARY_CHECK_IN_PROGRESS,
    )

    ideProfilerServices.setDebuggerAttached(true)
    assertNotNull(leakCanaryTaskHandler.checkSupportForDeviceAndProcess(device, debuggableProcess))
    assertEquals(
      leakCanaryTaskHandler.checkSupportForDeviceAndProcess(device, debuggableProcess)!!.startTaskSelectionErrorCode,
      StartTaskSelectionErrorCode.TASK_HAS_DEBUGGER_ATTACHED,
    )

    ideProfilerServices.setDebuggerAttached(false)
    val pccProcess = TaskHandlerTestUtils.createProcess(isProfileable = false).toBuilder().setUid(35000).build()
    assertNotNull(leakCanaryTaskHandler.checkSupportForDeviceAndProcess(device, pccProcess))
    assertEquals(
      leakCanaryTaskHandler.checkSupportForDeviceAndProcess(device, pccProcess)!!.startTaskSelectionErrorCode,
      StartTaskSelectionErrorCode.LEAKCANARY_NOT_SUPPORTED_FOR_PCC,
    )
  }

  @Test
  fun `testArgs - session ended`() {
    val selectedSession = Common.Session.newBuilder().setSessionId(1).setEndTimestamp(100).build()
    val sessionIdToSessionItems =
      mapOf(
        1L to
          SessionArtifactUtils.createSessionItem(
            profilers,
            selectedSession,
            1,
            listOf(
              SessionArtifactUtils.createLeakCanarySessionArtifact(
                profilers,
                selectedSession,
                LeakCanary.LeakCanaryAnalysisStatus.getDefaultInstance(),
              )
            ),
          )
      )
    val leakCanaryTaskHandlerTaskArgs = leakCanaryTaskHandler.createArgs(false, sessionIdToSessionItems, selectedSession)
    Truth.assertThat(leakCanaryTaskHandlerTaskArgs).isNotNull()
    Truth.assertThat(leakCanaryTaskHandlerTaskArgs).isInstanceOf(LeakCanaryTaskArgs::class.java)
    leakCanaryTaskHandlerTaskArgs as LeakCanaryTaskArgs
    Truth.assertThat(leakCanaryTaskHandlerTaskArgs.getLeakCanaryArtifact()).isNotNull()
  }

  @Test
  fun `testArgs - session ongoing`() {
    val selectedSession = Common.Session.newBuilder().setSessionId(1).setEndTimestamp(Long.MAX_VALUE).build()
    val sessionIdToSessionItems =
      mapOf(
        1L to
          SessionArtifactUtils.createSessionItem(
            profilers,
            selectedSession,
            1,
            listOf(
              SessionArtifactUtils.createLeakCanarySessionArtifact(
                profilers,
                selectedSession,
                LeakCanary.LeakCanaryAnalysisStatus.getDefaultInstance(),
              )
            ),
          )
      )
    val leakCanaryTaskHandlerTaskArgs = leakCanaryTaskHandler.createArgs(false, sessionIdToSessionItems, selectedSession)
    Truth.assertThat(leakCanaryTaskHandlerTaskArgs).isNotNull()
    Truth.assertThat(leakCanaryTaskHandlerTaskArgs).isInstanceOf(LeakCanaryTaskArgs::class.java)
    leakCanaryTaskHandlerTaskArgs as LeakCanaryTaskArgs
    // For start task, artifact is not set
    Truth.assertThat(leakCanaryTaskHandlerTaskArgs.getLeakCanaryArtifact()).isNull()
  }

  @Test
  fun `testTaskName`() {
    assertEquals("LeakCanary", leakCanaryTaskHandler.getTaskName())
  }

  @Test(expected = Throwable::class)
  fun `loadTaskTest - Not LeakCanaryArgs type`() {
    val selectedSession = Common.Session.newBuilder().setSessionId(1).setEndTimestamp(Long.MAX_VALUE - 10).build()
    val result =
      leakCanaryTaskHandler.loadTask(
        CpuTaskArgs(false, SessionArtifactUtils.createCpuCaptureSessionArtifact(profilers, selectedSession, 1, 10))
      )
    assertFalse(result)
  }

  @Test(expected = Throwable::class)
  fun `loadTaskTest - no task args`() {
    val result = leakCanaryTaskHandler.loadTask(CpuTaskArgs(false, null))
    assertFalse(result)
  }

  @Test
  fun `loadTaskTest - LeakCanaryArgs type`() {
    val result =
      leakCanaryTaskHandler.loadTask(
        LeakCanaryTaskArgs(
          false,
          SessionArtifactUtils.createLeakCanarySessionArtifact(
            profilers,
            profilers.session,
            LeakCanary.LeakCanaryAnalysisStatus.getDefaultInstance(),
          ),
        )
      )
    assertTrue(result)
  }

  @Test
  fun `verify LeakCanary detects destroyed Activity instances leak`() {
    val startTime = System.currentTimeMillis()
    transportService.setCommandHandler(
      Commands.Command.CommandType.START_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf("ActivityLeak.txt"), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.GET_LEAKCANARY_THRESHOLD,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.STOP_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    leakCanaryTaskHandler.setupStage()
    val stage = leakCanaryTaskHandler.stage as LeakCanaryModel

    runWithPolling { stage.startListening() } // Start LeakCanary, send logcat message, and wait
    timer.tick(FakeTimer.ONE_SECOND_IN_NS) // Wait for listener to receive events
    assertThat(stage.leaks.value).isNotEmpty() // Check if at least one leak is detected
    assertThat(stage.leaks.value.size).isEqualTo(1) // Check whether 1 leak detected as per log file
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[0]))
      .isEqualTo("GlobalLeakingObject.leakedActivity5") // Check if leak report contains the activity class name.
    stage.stopListening(LeakCanaryModel.StopReason.BUTTON)

    val infoEvents =
      LeakCanaryModel.getLeakCanaryAnalysisInfo(
        profilers.client,
        profilers.session,
        Range(Long.MIN_VALUE.toDouble(), Long.MAX_VALUE.toDouble()),
      )
    assertThat(infoEvents.size).isEqualTo(1)
    assertThat(infoEvents[0].kind).isEqualTo(Common.Event.Kind.LEAKCANARY_ANALYSIS_STATUS)
  }

  @Test
  fun `verify LeakCanary detects destroyed Fragment instances leak`() {
    val startTime = System.currentTimeMillis()
    transportService.setCommandHandler(
      Commands.Command.CommandType.START_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf("FragmentLeak.txt"), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.GET_LEAKCANARY_THRESHOLD,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.STOP_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    leakCanaryTaskHandler.setupStage()
    val stage = leakCanaryTaskHandler.stage as LeakCanaryModel

    runWithPolling { stage.startListening() } // Start LeakCanary, send logcat message, and wait
    timer.tick(FakeTimer.ONE_SECOND_IN_NS) // Wait for listener to receive events
    assertThat(stage.leaks.value).isNotEmpty() // Check if at least one leak is detected
    assertThat(stage.leaks.value.size).isEqualTo(5) // Check whether 5 leaks detected as per log file
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[0]))
      .isEqualTo("GlobalLeakingObject.leakedFragment1") // Check if leak report contains the fragment class name.
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[1])).isEqualTo("GlobalLeakingObject.leakedFragment2")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[2])).isEqualTo("GlobalLeakingObject.leakedFragment3")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[3])).isEqualTo("GlobalLeakingObject.leakedFragment4")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[4])).isEqualTo("GlobalLeakingObject.leakedFragment5")
    stage.stopListening(LeakCanaryModel.StopReason.BUTTON)

    val infoEvents =
      LeakCanaryModel.getLeakCanaryAnalysisInfo(
        profilers.client,
        profilers.session,
        Range(Long.MIN_VALUE.toDouble(), Long.MAX_VALUE.toDouble()),
      )
    assertThat(infoEvents.size).isEqualTo(1)
    assertThat(infoEvents[0].kind).isEqualTo(Common.Event.Kind.LEAKCANARY_ANALYSIS_STATUS)
  }

  @Test
  fun `verify LeakCanary detects destroyed fragment View instances leak`() {
    val startTime = System.currentTimeMillis()
    transportService.setCommandHandler(
      Commands.Command.CommandType.START_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf("FragmentViewLeak.txt"), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.GET_LEAKCANARY_THRESHOLD,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.STOP_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    leakCanaryTaskHandler.setupStage()
    val stage = leakCanaryTaskHandler.stage as LeakCanaryModel

    runWithPolling { stage.startListening() } // Start LeakCanary, send logcat message, and wait
    timer.tick(FakeTimer.ONE_SECOND_IN_NS) // Wait for listener to receive events
    assertThat(stage.leaks.value).isNotEmpty() // Check if at least one leak is detected
    assertThat(stage.leaks.value.size).isEqualTo(5) // Check whether 5 leaks detected as per log file
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[0]))
      .isEqualTo("GlobalLeakingObject.leakedFragmentView1") // Check if leak report contains the view class name.
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[1])).isEqualTo("GlobalLeakingObject.leakedFragmentView2")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[2])).isEqualTo("GlobalLeakingObject.leakedFragmentView3")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[3])).isEqualTo("GlobalLeakingObject.leakedFragmentView4")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[4])).isEqualTo("GlobalLeakingObject.leakedFragmentView5")
    stage.stopListening(LeakCanaryModel.StopReason.BUTTON)

    val infoEvents =
      LeakCanaryModel.getLeakCanaryAnalysisInfo(
        profilers.client,
        profilers.session,
        Range(Long.MIN_VALUE.toDouble(), Long.MAX_VALUE.toDouble()),
      )
    assertThat(infoEvents.size).isEqualTo(1)
    assertThat(infoEvents[0].kind).isEqualTo(Common.Event.Kind.LEAKCANARY_ANALYSIS_STATUS)
  }

  @Test
  fun `verify LeakCanary detects cleared ViewModel instances leak`() {
    val startTime = System.currentTimeMillis()
    transportService.setCommandHandler(
      Commands.Command.CommandType.START_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf("ViewModelLeak.txt"), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.GET_LEAKCANARY_THRESHOLD,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.STOP_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    leakCanaryTaskHandler.setupStage()
    val stage = leakCanaryTaskHandler.stage as LeakCanaryModel

    runWithPolling { stage.startListening() } // Start LeakCanary, send logcat message, and wait
    timer.tick(FakeTimer.ONE_SECOND_IN_NS) // Wait for listener to receive events
    assertThat(stage.leaks.value).isNotEmpty() // Check if at least one leak is detected
    assertThat(stage.leaks.value.size).isEqualTo(5) // Check whether 5 leaks detected as per log file
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[0]))
      .isEqualTo("GlobalLeakingObject.leakedViewModel1") // Check if leak report contains the viewModel class name.
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[1])).isEqualTo("GlobalLeakingObject.leakedViewModel2")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[2])).isEqualTo("GlobalLeakingObject.leakedViewModel3")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[3])).isEqualTo("GlobalLeakingObject.leakedViewModel4")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[4])).isEqualTo("GlobalLeakingObject.leakedViewModel5")
    stage.stopListening(LeakCanaryModel.StopReason.BUTTON)

    val infoEvents =
      LeakCanaryModel.getLeakCanaryAnalysisInfo(
        profilers.client,
        profilers.session,
        Range(Long.MIN_VALUE.toDouble(), Long.MAX_VALUE.toDouble()),
      )
    assertThat(infoEvents.size).isEqualTo(1)
    assertThat(infoEvents[0].kind).isEqualTo(Common.Event.Kind.LEAKCANARY_ANALYSIS_STATUS)
  }

  @Test
  fun `verify LeakCanary detects destroyed Service instance leak`() {
    val startTime = System.currentTimeMillis()
    transportService.setCommandHandler(
      Commands.Command.CommandType.START_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf("ServiceLeak.txt"), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.GET_LEAKCANARY_THRESHOLD,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    transportService.setCommandHandler(
      Commands.Command.CommandType.STOP_LEAKCANARY_TASK,
      FakeLeakCanaryCommandHandler(timer, profilers, listOf(), startTime),
    )
    leakCanaryTaskHandler.setupStage()
    val stage = leakCanaryTaskHandler.stage as LeakCanaryModel

    runWithPolling { stage.startListening() } // Start LeakCanary, send logcat message, and wait
    timer.tick(FakeTimer.ONE_SECOND_IN_NS) // Wait for listener to receive events
    assertThat(stage.leaks.value).isNotEmpty() // Check if at least one leak is detected
    assertThat(stage.leaks.value.size).isEqualTo(5) // Check whether 5 leaks detected as per log file
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[0]))
      .isEqualTo("GlobalLeakingObject.leakedService1") // Check if leak report contains the service class name.
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[1])).isEqualTo("GlobalLeakingObject.leakedService2")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[2])).isEqualTo("GlobalLeakingObject.leakedService3")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[3])).isEqualTo("GlobalLeakingObject.leakedService4")
    assertThat(LeakCanaryModel.getLeakClassName(stage.leaks.value[4])).isEqualTo("GlobalLeakingObject.leakedService5")
    stage.stopListening(LeakCanaryModel.StopReason.BUTTON)

    val infoEvents =
      LeakCanaryModel.getLeakCanaryAnalysisInfo(
        profilers.client,
        profilers.session,
        Range(Long.MIN_VALUE.toDouble(), Long.MAX_VALUE.toDouble()),
      )
    assertThat(infoEvents.size).isEqualTo(1)
    assertThat(infoEvents[0].kind).isEqualTo(Common.Event.Kind.LEAKCANARY_ANALYSIS_STATUS)
  }
}
