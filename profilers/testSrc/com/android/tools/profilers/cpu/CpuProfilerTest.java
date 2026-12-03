/*
 * Copyright (C) 2016 The Android Open Source Project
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
package com.android.tools.profilers.cpu;

import static com.android.tools.profilers.cpu.CpuProfilerTestUtils.importSessionFromFile;
import static com.google.common.truth.Truth.assertThat;

import com.android.testutils.TestUtils;
import com.android.tools.adtui.model.FakeTimer;
import com.android.tools.idea.protobuf.ByteString;
import com.android.tools.idea.transport.TransportService;
import com.android.tools.idea.transport.faketransport.FakeGrpcChannel;
import com.android.tools.idea.transport.faketransport.FakeTransportService;
import com.android.tools.idea.transport.faketransport.TransportServiceTestImpl;
import com.android.tools.idea.transport.faketransport.commands.StopTrace;
import com.android.tools.profiler.proto.Commands;
import com.android.tools.profiler.proto.Common;
import com.android.tools.profiler.proto.Trace;
import com.android.tools.profiler.proto.Transport;
import com.android.tools.profilers.FakeIdeProfilerServices;
import com.android.tools.profilers.ProfilerClient;
import com.android.tools.profilers.StudioProfilers;
import com.android.tools.profilers.sessions.SessionArtifact;
import com.android.tools.profilers.sessions.SessionItem;
import com.android.tools.profilers.sessions.SessionsManager;
import com.android.tools.profilers.taskbased.home.selections.recordings.RecordingListModel;
import com.android.tools.profilers.tasks.ProfilerTaskType;
import com.android.tools.profilers.tasks.taskhandlers.singleartifact.cpu.JavaKotlinMethodRecordingTaskHandler;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.testFramework.ApplicationRule;
import com.intellij.testFramework.ServiceContainerUtil;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.junit.rules.TemporaryFolder;

public final class CpuProfilerTest {
  private static final int FAKE_PID = 1234;
  private static final Common.Session FAKE_SESSION = Common.Session.newBuilder().setSessionId(4321).setPid(FAKE_PID).build();

  /** A Java heap dump of ProfilerTester recorded by Perfetto. */
  private static final String HEAP_DUMP_TRACE =
    "tools/base/profiler/native/trace_processor_daemon/testdata/profilertester.perfetto-java-heap-dump";

  /** A real `traceconv bundle` TAR archive holding a Perfetto Java heap dump and `deobfuscation.pb`, gzipped. */
  private static final String DEOBFUSCATED_HEAP_DUMP_TRACE =
    "tools/base/profiler/native/trace_processor_daemon/testdata/deobfuscated.perfetto-java-heap-dump.gz";

  private final FakeTimer myTimer = new FakeTimer();
  private final FakeTransportService myTransportService = new FakeTransportService(myTimer);

  private final FakeIdeProfilerServices myIdeProfilerServices = new FakeIdeProfilerServices();

  @Rule
  public FakeGrpcChannel myGrpcChannel = new FakeGrpcChannel("CpuProfilerTest", myTransportService);

  @Rule public final ExpectedException myExpectedException = ExpectedException.none();
  @Rule public final ApplicationRule myApplicationRule = new ApplicationRule();
  @Rule public final TemporaryFolder myTemporaryFolder = new TemporaryFolder();

  private CpuProfiler myCpuProfiler;

  private StudioProfilers myProfilers;

  @Before
  public void setUp() {
    ServiceContainerUtil.registerServiceInstance(ApplicationManager.getApplication(), TransportService.class,
                                                 new TransportServiceTestImpl(myTransportService));
    myProfilers = new StudioProfilers(new ProfilerClient(myGrpcChannel.getChannel()), myIdeProfilerServices, myTimer);
  }

  @Test
  public void stopMonitoringStopsOngoingTraces() {
    myCpuProfiler = new CpuProfiler(myProfilers);

    myCpuProfiler.stopProfiling(FAKE_SESSION);
    StopTrace stopCpuTrace = (StopTrace)myTransportService.getRegisteredCommand(Commands.Command.CommandType.STOP_TRACE);
    assertThat(stopCpuTrace.getLastTraceInfo()).isEqualTo(Trace.TraceInfo.getDefaultInstance());

    myTransportService.addEventToStream(
      FAKE_SESSION.getStreamId(),
      Common.Event.newBuilder()
        .setTimestamp(1).setGroupId(1).setPid(FAKE_SESSION.getPid()).setKind(Common.Event.Kind.CPU_TRACE)
        .setTraceData(Trace.TraceData.newBuilder().setTraceStarted(
          Trace.TraceData.TraceStarted.newBuilder().setTraceInfo(Trace.TraceInfo.newBuilder().setTraceId(1).setToTimestamp(-1))))
        .build());
    myCpuProfiler.stopProfiling(FAKE_SESSION);
    assertThat(stopCpuTrace.getLastTraceInfo()).isNotEqualTo(Trace.TraceInfo.getDefaultInstance());
  }

  @Test
  public void testImportSimpleperfFileWithTaskBasedUxEnabled() {
    // Importing a trace inserts a CPU_TRACE event at import time without automatically entering CpuCaptureStage.
    importSessionFromFile(myProfilers, myTimer, "simpleperf.trace");
    assertThat(myProfilers.getStage()).isNotInstanceOf(CpuCaptureStage.class);
    List<SessionArtifact> sessionArtifacts = myProfilers.getSessionsManager().getSessionArtifacts();
    assertThat(sessionArtifacts).hasSize(1);
    SessionArtifact sessionArtifact = sessionArtifacts.get(0);
    assertThat(sessionArtifact).isInstanceOf(SessionItem.class);
    assertThat(((SessionItem)sessionArtifact).getChildArtifacts()).hasSize(1);
    SessionArtifact childArtifact = ((SessionItem)sessionArtifact).getChildArtifacts().get(0);
    assertThat(childArtifact).isInstanceOf(CpuCaptureSessionArtifact.class);
    // Check that the imported event respective artifact has a Simpleperf configuration.
    assertThat(((CpuCaptureSessionArtifact)(childArtifact)).getArtifactProto().getConfiguration().hasSimpleperfOptions()).isTrue();
  }

  @Test
  public void testImportArtFileWithTaskBasedUxEnabled() {
    // Importing a trace inserts a CPU_TRACE event at import time without automatically entering CpuCaptureStage.
    importSessionFromFile(myProfilers, myTimer, "art_streaming.trace");
    assertThat(myProfilers.getStage()).isNotInstanceOf(CpuCaptureStage.class);
    List<SessionArtifact> sessionArtifacts = myProfilers.getSessionsManager().getSessionArtifacts();
    assertThat(sessionArtifacts).hasSize(1);
    SessionArtifact sessionArtifact = sessionArtifacts.get(0);
    assertThat(sessionArtifact).isInstanceOf(SessionItem.class);
    assertThat(((SessionItem)sessionArtifact).getChildArtifacts()).hasSize(1);
    SessionArtifact childArtifact = ((SessionItem)sessionArtifact).getChildArtifacts().get(0);
    assertThat(childArtifact).isInstanceOf(CpuCaptureSessionArtifact.class);
    // Check that the imported event respective artifact has a ART configuration.
    assertThat(((CpuCaptureSessionArtifact)(childArtifact)).getArtifactProto().getConfiguration().hasArtOptions()).isTrue();
  }

  @Test
  public void testImportPerfettoFileWithTaskBasedUxEnabled() {
    // Importing a trace inserts a CPU_TRACE event at import time without automatically entering CpuCaptureStage.
    importSessionFromFile(myProfilers, myTimer, "perfetto.trace");
    assertThat(myProfilers.getStage()).isNotInstanceOf(CpuCaptureStage.class);
    List<SessionArtifact> sessionArtifacts = myProfilers.getSessionsManager().getSessionArtifacts();
    assertThat(sessionArtifacts).hasSize(1);
    SessionArtifact sessionArtifact = sessionArtifacts.get(0);
    assertThat(sessionArtifact).isInstanceOf(SessionItem.class);
    assertThat(((SessionItem)sessionArtifact).getChildArtifacts()).hasSize(1);
    SessionArtifact childArtifact = ((SessionItem)sessionArtifact).getChildArtifacts().get(0);
    assertThat(childArtifact).isInstanceOf(CpuCaptureSessionArtifact.class);
    // Check that the imported event respective artifact has a Perfetto configuration.
    assertThat(((CpuCaptureSessionArtifact)(childArtifact)).getArtifactProto().getConfiguration().hasPerfettoOptions()).isTrue();
  }

  @Test
  public void testImportATraceFileWithTaskBasedUxEnabled() {
    // Importing a trace inserts a CPU_TRACE event at import time without automatically entering CpuCaptureStage.
    importSessionFromFile(myProfilers, myTimer, "atrace.trace");
    assertThat(myProfilers.getStage()).isNotInstanceOf(CpuCaptureStage.class);
    List<SessionArtifact> sessionArtifacts = myProfilers.getSessionsManager().getSessionArtifacts();
    assertThat(sessionArtifacts).hasSize(1);
    SessionArtifact sessionArtifact = sessionArtifacts.get(0);
    assertThat(sessionArtifact).isInstanceOf(SessionItem.class);
    assertThat(((SessionItem)sessionArtifact).getChildArtifacts()).hasSize(1);
    SessionArtifact childArtifact = ((SessionItem)sessionArtifact).getChildArtifacts().get(0);
    assertThat(childArtifact).isInstanceOf(CpuCaptureSessionArtifact.class);
    // Check that the imported event respective artifact has a ATrace configuration.
    assertThat(((CpuCaptureSessionArtifact)(childArtifact)).getArtifactProto().getConfiguration().hasAtraceOptions()).isTrue();
  }

  @Test
  public void testImportEmptyFileWithTaskBasedUxEnabled() {
    myCpuProfiler = new CpuProfiler(myProfilers);
    File trace = CpuProfilerTestUtils.getTraceFile("empty_trace.trace");
    SessionsManager sessionsManager = myProfilers.getSessionsManager();

    // In the Task-Based UX, the insertion of a CPU_TRACE event is done at import-time rather than after entering the CpuCaptureStage.
    // This means it will call to determine the trace type at import-time as well. If the result of the call to getTraceType is null or
    // UNSPECIFIED, it will throw an IllegalStateException. The error is caught and handled by returning false from importSessionFromFile
    // indicating failure to import the session.
    assertThat(sessionsManager.importSessionFromFile(trace)).isFalse();
  }

  @Test
  public void testImportPerfettoHeapDump() throws IOException {
    // A Perfetto trace that records only a Java heap dump, saved with an extension that also names System Traces.
    File trace = copyToPerfettoFile(TestUtils.resolveWorkspacePath(HEAP_DUMP_TRACE).toFile());
    SessionsManager sessionsManager = myProfilers.getSessionsManager();

    assertThat(sessionsManager.importSessionFromFile(trace)).isTrue();
    myTimer.tick(FakeTimer.ONE_SECOND_IN_NS);
    List<SessionArtifact> sessionArtifacts = sessionsManager.getSessionArtifacts();
    assertThat(sessionArtifacts).hasSize(1);
    assertThat(sessionArtifacts.get(0).getSessionMetaData().getType()).isEqualTo(Common.SessionMetaData.SessionType.MEMORY_CAPTURE);
  }

  @Test
  public void testImportPerfettoSystemTrace() throws IOException {
    File trace = copyToPerfettoFile(CpuProfilerTestUtils.getTraceFile("perfetto.trace"));
    SessionsManager sessionsManager = myProfilers.getSessionsManager();

    assertThat(sessionsManager.importSessionFromFile(trace)).isTrue();
    myTimer.tick(FakeTimer.ONE_SECOND_IN_NS);
    List<SessionArtifact> sessionArtifacts = sessionsManager.getSessionArtifacts();
    assertThat(sessionArtifacts).hasSize(1);
    assertThat(sessionArtifacts.get(0).getSessionMetaData().getType()).isEqualTo(Common.SessionMetaData.SessionType.CPU_CAPTURE);
  }

  @Test
  public void testImportTarBundledPerfettoHeapDump() throws IOException {
    File trace = new File(myTemporaryFolder.getRoot(), "deobfuscated.perfetto");
    try (InputStream gzip = new GZIPInputStream(Files.newInputStream(TestUtils.resolveWorkspacePath(DEOBFUSCATED_HEAP_DUMP_TRACE)))) {
      Files.copy(gzip, trace.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }
    SessionsManager sessionsManager = myProfilers.getSessionsManager();

    assertThat(sessionsManager.importSessionFromFile(trace)).isTrue();
    myTimer.tick(FakeTimer.ONE_SECOND_IN_NS);
    List<SessionArtifact> sessionArtifacts = sessionsManager.getSessionArtifacts();
    assertThat(sessionArtifacts).hasSize(1);
    assertThat(sessionArtifacts.get(0).getSessionMetaData().getType()).isEqualTo(Common.SessionMetaData.SessionType.MEMORY_CAPTURE);
  }

  /** Copies {@code source} to a {@code .perfetto} file, which only its content tells to import as a heap dump or a System Trace. */
  private File copyToPerfettoFile(File source) throws IOException {
    File trace = new File(myTemporaryFolder.getRoot(), "trace.perfetto");
    Files.copy(source.toPath(), trace.toPath());
    return trace;
  }

  @Test
  public void referenceToTraceFilesAreSavedPerSession() throws IOException {
    myCpuProfiler = new CpuProfiler(myProfilers);
    File trace1 = CpuProfilerTestUtils.getTraceFile("valid_trace.trace");
    SessionsManager sessionsManager = myProfilers.getSessionsManager();
    // Imported sessions are not auto-selected, so look them up from the session items.
    assertThat(sessionsManager.importSessionFromFile(trace1)).isTrue();
    myTimer.tick(FakeTimer.ONE_SECOND_IN_NS);
    assertThat(sessionsManager.getSessionIdToSessionItems()).hasSize(1);
    Common.Session session1 = sessionsManager.getSessionIdToSessionItems().values().iterator().next().getSession();

    File trace2 = CpuProfilerTestUtils.getTraceFile("art_non_streaming.trace");
    assertThat(sessionsManager.importSessionFromFile(trace2)).isTrue();
    myTimer.tick(FakeTimer.ONE_SECOND_IN_NS);
    assertThat(sessionsManager.getSessionIdToSessionItems()).hasSize(2);
    Common.Session session2 = sessionsManager.getSessionIdToSessionItems().values().stream()
      .map(SessionItem::getSession)
      .filter(session -> session.getSessionId() != session1.getSessionId())
      .findFirst().orElseThrow();

    // Session 1 references trace 1.
    String session1Path = myProfilers.getClient().getTransportClient().getFile(
      Transport.BytesRequest.newBuilder()
        .setStreamId(session1.getStreamId())
        .setId(String.valueOf(session1.getStartTimestamp()))
        .build()
    ).getFilePath();
    ByteString trace1Bytes = ByteString.copyFrom(Files.readAllBytes(new File(session1Path).toPath()));
    assertThat(trace1Bytes).isEqualTo(ByteString.copyFrom(Files.readAllBytes(trace1.toPath())));

    // Session 2 references trace 2.
    String session2Path = myProfilers.getClient().getTransportClient().getFile(
      Transport.BytesRequest.newBuilder()
        .setStreamId(session2.getStreamId())
        .setId(String.valueOf(session2.getStartTimestamp()))
        .build()
    ).getFilePath();
    ByteString trace2Bytes = ByteString.copyFrom(Files.readAllBytes(new File(session2Path).toPath()));
    assertThat(trace2Bytes).isEqualTo(ByteString.copyFrom(Files.readAllBytes(trace2.toPath())));
  }

  @Test
  public void testGetTraceInfoFromSession() {
    Common.Session session = myProfilers.getSession();

    // Insert a completed CpuTraceInfo.
    Trace.TraceInfo info1 = Trace.TraceInfo.newBuilder()
      .setTraceId(1).setFromTimestamp(1).setToTimestamp(2)
      .setStartStatus(Trace.TraceStartStatus.newBuilder().setStatus(Trace.TraceStartStatus.Status.SUCCESS))
      .setStopStatus(Trace.TraceStopStatus.newBuilder().setStatus(Trace.TraceStopStatus.Status.SUCCESS))
      .build();
    myTransportService.addEventToStream(
      session.getStreamId(),
      Common.Event.newBuilder().setGroupId(1).setPid(session.getPid())
        .setIsEnded(true).setKind(Common.Event.Kind.CPU_TRACE).setTimestamp(1)
        .setTraceData(Trace.TraceData.newBuilder().setTraceEnded(Trace.TraceData.TraceEnded.newBuilder().setTraceInfo(info1))).build());

    List<Trace.TraceInfo> infos = CpuProfiler.getTraceInfoFromSession(myProfilers.getClient(), session);
    assertThat(infos).containsExactly(info1);

    // Insert a not yet completed info followed up by a generic end event.
    Trace.TraceInfo info2 = Trace.TraceInfo.newBuilder()
      .setTraceId(5).setFromTimestamp(5).setToTimestamp(-1)
      .setStartStatus(Trace.TraceStartStatus.newBuilder().setStatus(Trace.TraceStartStatus.Status.SUCCESS))
      .build();
    myTransportService.addEventToStream(
      session.getStreamId(),
      Common.Event.newBuilder().setGroupId(5).setPid(session.getPid()).setKind(Common.Event.Kind.CPU_TRACE).setTimestamp(5)
        .setTraceData(Trace.TraceData.newBuilder().setTraceStarted(Trace.TraceData.TraceStarted.newBuilder().setTraceInfo(info2)))
        .build());
    myTransportService.addEventToStream(
      session.getStreamId(),
      Common.Event.newBuilder()
        .setTimestamp(10).setGroupId(5).setKind(Common.Event.Kind.CPU_TRACE).setPid(session.getPid()).setIsEnded(true).build());
    infos = CpuProfiler.getTraceInfoFromSession(myProfilers.getClient(), session);
    assertThat(infos)
      .containsExactly(info1, info2.toBuilder().setToTimestamp(session.getEndTimestamp())
        .setStopStatus(Trace.TraceStopStatus.newBuilder().setStatus(Trace.TraceStopStatus.Status.APP_PROCESS_DIED)).build());
  }

  @Test
  public void testGetTraceStatusEventFromId() {
    Common.Session session = myProfilers.getSession();
    int TRACE_ID = 123;

    // Insert a start status.
    Trace.TraceStatusData status1 = Trace.TraceStatusData.newBuilder()
      .setTraceStartStatus(Trace.TraceStartStatus.newBuilder().setStatus(Trace.TraceStartStatus.Status.SUCCESS))
      .build();
    Common.Event event1 =
      Common.Event.newBuilder().setGroupId(TRACE_ID).setPid(session.getPid()).setKind(Common.Event.Kind.TRACE_STATUS).setTimestamp(1)
        .setTraceStatus(status1).build();
    myTransportService.addEventToStream(session.getStreamId(), event1);

    Common.Event event = CpuProfiler.getTraceStatusEventFromId(myProfilers, TRACE_ID);
    assertThat(event).isEqualTo(event1);

    // Insert a stop status.
    Trace.TraceStatusData status2 = Trace.TraceStatusData.newBuilder()
      .setTraceStopStatus(Trace.TraceStopStatus.newBuilder().setStatus(Trace.TraceStopStatus.Status.WAIT_TIMEOUT).setErrorCode(123))
      .build();
    Common.Event event2 =
      Common.Event.newBuilder().setGroupId(TRACE_ID).setPid(session.getPid()).setKind(Common.Event.Kind.TRACE_STATUS).setTimestamp(5)
        .setTraceStatus(status2).build();
    myTransportService.addEventToStream(session.getStreamId(), event2);
    // Insert an event from another TRACE_ID.
    Common.Event event3 = event2.toBuilder().setGroupId(TRACE_ID + 100).build();
    myTransportService.addEventToStream(session.getStreamId(), event3);

    event = CpuProfiler.getTraceStatusEventFromId(myProfilers, TRACE_ID);
    assertThat(event).isEqualTo(event2);
    assertThat(event).isNotEqualTo(event3);
  }

  @Test
  public void reimportTraceReopensExistingSession() {
    SessionsManager sessionsManager = myProfilers.getSessionsManager();
    myProfilers.addTaskHandler(ProfilerTaskType.JAVA_KOTLIN_METHOD_RECORDING,
                               new JavaKotlinMethodRecordingTaskHandler(sessionsManager));
    myCpuProfiler = new CpuProfiler(myProfilers);
    File trace = CpuProfilerTestUtils.getTraceFile("valid_trace.trace");
    RecordingListModel recordingListModel = myProfilers.getPastRecordingsTabModel().getRecordingListModel();

    assertThat(sessionsManager.importSessionFromFile(trace)).isTrue();
    myTimer.tick(FakeTimer.ONE_SECOND_IN_NS);
    assertThat(sessionsManager.getSessionIdToSessionItems()).hasSize(1);
    SessionItem importedItem = sessionsManager.getSessionIdToSessionItems().values().iterator().next();
    assertThat(recordingListModel.getSelectedRecording().getValue()).isEqualTo(importedItem);
    assertThat(myIdeProfilerServices.getOpenedFile()).isEqualTo(trace);

    // Clear the current recording selection before re-importing the same trace file.
    recordingListModel.onRecordingSelection(null);
    assertThat(recordingListModel.getSelectedRecording().getValue()).isNull();

    // Re-importing the same trace file deduplicates the session and reopens the existing recording.
    assertThat(sessionsManager.importSessionFromFile(trace)).isTrue();
    myTimer.tick(FakeTimer.ONE_SECOND_IN_NS);
    assertThat(sessionsManager.getSessionIdToSessionItems()).hasSize(1);
    assertThat(recordingListModel.getSelectedRecording().getValue()).isEqualTo(importedItem);
  }
}
