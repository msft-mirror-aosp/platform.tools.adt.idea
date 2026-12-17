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
package com.android.tools.profilers.sessions

import com.android.tools.adtui.model.AspectObserver
import com.android.tools.adtui.model.FakeTimer
import com.android.tools.idea.transport.faketransport.FakeGrpcChannel
import com.android.tools.idea.transport.faketransport.FakeTransportService
import com.android.tools.profiler.proto.Common
import com.android.tools.profiler.proto.Memory.HeapDumpInfo
import com.android.tools.profiler.proto.Trace
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.ProfilersTestData
import com.android.tools.profilers.SessionArtifactUtils
import com.android.tools.profilers.StudioProfilers
import com.android.tools.profilers.Utils.debuggableProcess
import com.android.tools.profilers.Utils.onlineDevice
import com.android.tools.profilers.tasks.ProfilerTaskType
import com.android.tools.profilers.tasks.taskhandlers.ProfilerTaskHandlerFactory
import com.google.common.truth.Truth
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import perfetto.protos.PerfettoConfig

class SessionItemTest {
  private val myTimer = FakeTimer()
  private val myTransportService = FakeTransportService(myTimer, false)

  @get:Rule var myGrpcChannel = FakeGrpcChannel("SessionItemTestChannel", myTransportService)

  private val myIdeServices = FakeIdeProfilerServices()
  private val myProfilers by lazy { StudioProfilers(ProfilerClient(myGrpcChannel.channel), myIdeServices, myTimer) }

  @Before
  fun setup() {
    val taskHandlers = ProfilerTaskHandlerFactory.createTaskHandlers(myProfilers.sessionsManager)
    taskHandlers.forEach { (type, handler) -> myProfilers.addTaskHandler(type, handler) }
  }

  @Test
  fun testImportedHprofSessionChildArtifacts() {
    val device = onlineDevice { deviceId = NEW_DEVICE_ID }
    val process = debuggableProcess {
      deviceId = NEW_DEVICE_ID
      pid = NEW_PROCESS_ID
    }
    generateMemoryCaptureEvents()
    val sessionsManager = myProfilers.sessionsManager
    var sessionsChangedCount = 0
    val observer = AspectObserver()
    sessionsManager.addDependency(observer).onChange(SessionAspect.SESSIONS) { sessionsChangedCount++ }
    Truth.assertThat(sessionsManager.sessionItems.size).isEqualTo(1)
    val sessionItem = sessionsManager.sessionItems[0]
    Truth.assertThat(sessionItem.getChildArtifacts()).isEmpty()

    val heapDumpInfo = HeapDumpInfo.newBuilder().setStartTime(10).setEndTime(Long.MAX_VALUE).build()
    val heapDumpEvent = ProfilersTestData.generateMemoryHeapDumpData(heapDumpInfo.startTime, heapDumpInfo.startTime, heapDumpInfo)
    myTransportService.addEventToStream(device.deviceId, heapDumpEvent.setPid(process.pid).build())
    sessionsManager.update()
    Truth.assertThat(sessionsChangedCount).isEqualTo(1)
    Truth.assertThat(sessionItem.getChildArtifacts()).hasSize(1)
    Truth.assertThat(sessionItem.getChildArtifacts()[0].name).isEqualTo("Heap Dump")
  }

  @Test
  fun `get session name with valid metadata`() {
    val session = Common.Session.newBuilder().build()

    val sessionItem =
      SessionItem(
        myProfilers,
        session,
        Common.SessionMetaData.newBuilder()
          .apply {
            sessionName = "com.google.app (Pixel 3A XL)"
            type = Common.SessionMetaData.SessionType.FULL
          }
          .build(),
      )

    Truth.assertThat(sessionItem.name).isEqualTo("app (Pixel 3A XL)")
  }

  @Test
  fun `get session name uses raw metadata name when parsing fails`() {
    val session = Common.Session.newBuilder().build()

    val sessionItem =
      SessionItem(
        myProfilers,
        session,
        Common.SessionMetaData.newBuilder()
          .apply {
            sessionName = "com.google.app" // the name should have the device name at the end, therefore this is invalid
            type = Common.SessionMetaData.SessionType.FULL
          }
          .build(),
      )

    Truth.assertThat(sessionItem.name).isEqualTo("com.google.app")
  }

  @Test
  fun `get session name uses raw metadata when session type is not FULL`() {
    val session = Common.Session.newBuilder().build()

    val sessionItem =
      SessionItem(
        myProfilers,
        session,
        Common.SessionMetaData.newBuilder()
          .apply {
            sessionName = "com.google.app (Pixel 3A XL)"
            type = Common.SessionMetaData.SessionType.UNSPECIFIED
          }
          .build(),
      )

    Truth.assertThat(sessionItem.name).isEqualTo("com.google.app (Pixel 3A XL)")
  }

  @Test
  fun `system trace task recording shows correct supported tasks`() {
    val sessionId = 1L
    val traceId = 1L
    val session = Common.Session.newBuilder().setSessionId(sessionId).build()
    val systemTraceArtifact =
      SessionArtifactUtils.createCpuCaptureSessionArtifactWithConfig(
        myProfilers,
        session,
        sessionId,
        traceId,
        Trace.TraceConfiguration.newBuilder().setPerfettoOptions(PerfettoConfig.TraceConfig.getDefaultInstance()).build(),
      )
    val sessionItem =
      SessionArtifactUtils.createSessionItem(myProfilers, session, sessionId, ProfilerTaskType.SYSTEM_TRACE, listOf(systemTraceArtifact))
    val supportedTask = sessionItem.getTaskType()
    Truth.assertThat(supportedTask).isEqualTo(ProfilerTaskType.SYSTEM_TRACE)
  }

  @Test
  fun `callstack sample task recording shows correct supported tasks`() {
    val sessionId = 1L
    val traceId = 1L
    val session = Common.Session.newBuilder().setSessionId(sessionId).build()
    val callstackSampleArtifact =
      SessionArtifactUtils.createCpuCaptureSessionArtifactWithConfig(
        myProfilers,
        session,
        sessionId,
        traceId,
        Trace.TraceConfiguration.newBuilder().setSimpleperfOptions(Trace.SimpleperfOptions.getDefaultInstance()).build(),
      )
    val sessionItem =
      SessionArtifactUtils.createSessionItem(
        myProfilers,
        session,
        sessionId,
        ProfilerTaskType.CALLSTACK_SAMPLE,
        listOf(callstackSampleArtifact),
      )
    val supportedTask = sessionItem.getTaskType()
    Truth.assertThat(supportedTask).isEqualTo(ProfilerTaskType.CALLSTACK_SAMPLE)
  }

  @Test
  fun `java kotlin method recording shows correct supported tasks`() {
    val sessionId = 1L
    val traceId = 1L
    val session = Common.Session.newBuilder().setSessionId(sessionId).build()
    val javaKotlinMethodArtifact =
      SessionArtifactUtils.createCpuCaptureSessionArtifactWithConfig(
        myProfilers,
        session,
        sessionId,
        traceId,
        Trace.TraceConfiguration.newBuilder().setArtOptions(Trace.ArtOptions.getDefaultInstance()).build(),
      )
    val sessionItem =
      SessionArtifactUtils.createSessionItem(
        myProfilers,
        session,
        sessionId,
        ProfilerTaskType.JAVA_KOTLIN_METHOD_RECORDING,
        listOf(javaKotlinMethodArtifact),
      )
    val supportedTask = sessionItem.getTaskType()
    Truth.assertThat(supportedTask).isEqualTo(ProfilerTaskType.JAVA_KOTLIN_METHOD_RECORDING)
  }

  @Test
  fun `heap dump task recording shows correct supported tasks`() {
    val sessionId = 1L
    val session = Common.Session.newBuilder().setSessionId(sessionId).build()
    val heapDumpArtifact = SessionArtifactUtils.createHprofSessionArtifact(myProfilers, session, 0L, 1L)
    val sessionItem =
      SessionArtifactUtils.createSessionItem(myProfilers, session, sessionId, ProfilerTaskType.HEAP_DUMP, listOf(heapDumpArtifact))
    val supportedTask = sessionItem.getTaskType()
    Truth.assertThat(supportedTask).isEqualTo(ProfilerTaskType.HEAP_DUMP)
  }

  @Test
  fun `native allocations task recording shows correct supported tasks`() {
    val sessionId = 1L
    val session = Common.Session.newBuilder().setSessionId(sessionId).build()
    val nativeAllocationsArtifact = SessionArtifactUtils.createHeapProfdSessionArtifact(myProfilers, session, 0L, 1L)
    val sessionItem =
      SessionArtifactUtils.createSessionItem(
        myProfilers,
        session,
        sessionId,
        ProfilerTaskType.NATIVE_ALLOCATIONS,
        listOf(nativeAllocationsArtifact),
      )
    val supportedTask = sessionItem.getTaskType()
    Truth.assertThat(supportedTask).isEqualTo(ProfilerTaskType.NATIVE_ALLOCATIONS)
  }

  @Test
  fun `java kotlin allocations task (non-legacy) recording shows correct supported tasks`() {
    val sessionId = 1L
    val session = Common.Session.newBuilder().setSessionId(sessionId).build()
    val javaKotlinAllocationsArtifact = SessionArtifactUtils.createAllocationSessionArtifact(myProfilers, session, 0L, 1L)
    val sessionItem =
      SessionArtifactUtils.createSessionItem(
        myProfilers,
        session,
        sessionId,
        ProfilerTaskType.JAVA_KOTLIN_ALLOCATIONS,
        listOf(javaKotlinAllocationsArtifact),
      )
    val supportedTask = sessionItem.getTaskType()
    Truth.assertThat(supportedTask).isEqualTo(ProfilerTaskType.JAVA_KOTLIN_ALLOCATIONS)
  }

  @Test
  fun `java kotlin allocations task (legacy) recording shows correct supported tasks`() {
    val sessionId = 1L
    val session = Common.Session.newBuilder().setSessionId(sessionId).build()
    val legacyJavaKotlinAllocationsArtifact = SessionArtifactUtils.createLegacyAllocationsSessionArtifact(myProfilers, session, 0L, 1L)
    val sessionItem =
      SessionArtifactUtils.createSessionItem(
        myProfilers,
        session,
        sessionId,
        ProfilerTaskType.JAVA_KOTLIN_ALLOCATIONS,
        listOf(legacyJavaKotlinAllocationsArtifact),
      )
    val supportedTask = sessionItem.getTaskType()
    Truth.assertThat(supportedTask).isEqualTo(ProfilerTaskType.JAVA_KOTLIN_ALLOCATIONS)
  }

  @Test
  fun `recording with no artifacts shows unspecified task available`() {
    val sessionId = 1L
    val session = Common.Session.newBuilder().setSessionId(sessionId).build()
    // A recording without artifacts has no data for any specific task to handle. Therefore, its type is UNSPECIFIED,
    // regardless of the intended task type from metadata.
    val sessionItem = SessionArtifactUtils.createSessionItem(myProfilers, session, sessionId, ProfilerTaskType.LIVE_VIEW, listOf())
    val supportedTask = sessionItem.getTaskType()
    Truth.assertThat(supportedTask).isEqualTo(ProfilerTaskType.UNSPECIFIED)
  }

  @Test
  fun `mismatch in intended task and supported task`() {
    val sessionId = 1L
    val session = Common.Session.newBuilder().setSessionId(sessionId).build()
    // The task was intended to be a system trace (indicated by the session metadata), but has no artifacts that would indicate it was a
    // system trace recording.
    val sessionItem = SessionArtifactUtils.createSessionItem(myProfilers, session, sessionId, ProfilerTaskType.SYSTEM_TRACE, listOf())
    val supportedTask = sessionItem.getTaskType()
    // Because there is a mismatch in intended and actual task type, UNSPECIFIED task type should be returned.
    Truth.assertThat(supportedTask).isEqualTo(ProfilerTaskType.UNSPECIFIED)
  }

  private fun generateMemoryCaptureEvents() {
    myTransportService.addEventToStream(
      1,
      ProfilersTestData.generateSessionStartEvent(1, 2, 0, Common.SessionData.SessionStarted.SessionType.MEMORY_CAPTURE, 0).build(),
    )
    myTransportService.addEventToStream(1, ProfilersTestData.generateSessionEndEvent(1, 2, 0).build())
    myProfilers.sessionsManager.update()
  }

  private fun startSession(device: Common.Device, process: Common.Process) {
    myTransportService.addDevice(device)
    myTransportService.addProcess(device, process)
    myTimer.tick(FakeTimer.ONE_SECOND_IN_NS)
    myProfilers.setProcess(device, process)
    myTimer.tick(FakeTimer.ONE_SECOND_IN_NS)
  }

  companion object {
    const val NEW_DEVICE_ID = 1L
    const val NEW_PROCESS_ID = 2
  }
}
