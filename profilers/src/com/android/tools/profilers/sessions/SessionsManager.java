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
package com.android.tools.profilers.sessions;

import static com.android.tools.profilers.StudioProfilers.buildSessionName;

import com.android.sdklib.AndroidVersion;
import com.android.tools.adtui.model.AspectModel;
import com.android.tools.adtui.model.Range;
import com.android.tools.idea.protobuf.GeneratedMessageV3;
import com.android.tools.idea.transport.EventStreamServer;
import com.android.tools.idea.transport.TransportService;
import com.android.tools.profiler.proto.Commands.BeginSession;
import com.android.tools.profiler.proto.Commands.Command;
import com.android.tools.profiler.proto.Commands.EndSession;
import com.android.tools.profiler.proto.Common;
import com.android.tools.profiler.proto.Common.Device;
import com.android.tools.profiler.proto.Common.Event;
import com.android.tools.profiler.proto.Common.SessionData;
import com.android.tools.profiler.proto.Transport;
import com.android.tools.profiler.proto.Transport.EventGroup;
import com.android.tools.profiler.proto.Transport.GetEventGroupsRequest;
import com.android.tools.profiler.proto.Transport.GetEventGroupsResponse;
import com.android.tools.profilers.LiveViewSessionArtifact;
import com.android.tools.profilers.LogUtils;
import com.android.tools.profilers.StudioProfilers;
import com.android.tools.profilers.cpu.CpuCaptureSessionArtifact;
import com.android.tools.profilers.cpu.ProfilerInEditorUtils;
import com.android.tools.profilers.leakcanary.LeakCanarySessionArtifact;
import com.android.tools.profilers.memory.AllocationSessionArtifact;
import com.android.tools.profilers.memory.HeapProfdSessionArtifact;
import com.android.tools.profilers.memory.HprofSessionArtifact;
import com.android.tools.profilers.tasks.ProfilerTaskType;
import com.android.tools.profilers.tasks.TaskTypeMappingUtils;
import com.google.common.collect.Lists;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.text.StringUtil;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

/**
 * A wrapper class for keeping track of the list of sessions that the profilers have seen, along with their associated artifacts (e.g.
 * memory heap dump, CPU capture)
 */
public class SessionsManager extends AspectModel<SessionAspect> {
  private static Logger getLogger() { return Logger.getInstance(SessionsManager.class); }

  /**
   * An interface for querying artifacts that belong to a session (e.g. heap dump, cpu capture, bookmarks).
   */
  private interface ArtifactFetcher {
    List<SessionArtifact<?>> fetch(@NotNull StudioProfilers profilers,
                                   @NotNull Common.Session session,
                                   @NotNull Common.SessionMetaData sessionMetaData);
  }

  private static final Comparator<SessionItem> SESSION_ITEM_COMPARATOR =
    Comparator.comparingLong((SessionItem item) -> item.getSessionMetaData().getStartTimestampEpochMs())
      .thenComparingLong(item -> item.getSession().getStartTimestamp())
      .thenComparingLong(item -> item.getSession().getSessionId())
      .reversed();

  private static final Comparator<SessionArtifact<?>> CHILD_ARTIFACT_COMPARATOR =
    Comparator.comparingLong((SessionArtifact<?> artifact) -> artifact.getTimestampNs()).reversed();

  @NotNull private final StudioProfilers myProfilers;

  /**
   * A map of Session's Id -> {@link SessionItem}
   */
  @VisibleForTesting
  @NotNull public Map<Long, SessionItem> mySessionItems;

  /**
   * A map of Session's Id -> {@link Common.SessionMetaData}. Background threads read it, e.g. to write the metadata file of a recording
   * that opens in the editor, while the main thread adds sessions, so it's a {@link ConcurrentHashMap}.
   */
  @VisibleForTesting
  @NotNull public Map<Long, Common.SessionMetaData> mySessionMetaDatas;

  /**
   * A reverse-chronologically ordered list of {@link SessionItem}s.
   */
  @NotNull private List<SessionItem> mySortedSessionItems;

  /**
   * Snapshot of session and child artifact protos from the last {@link SessionAspect#SESSIONS} notification, used to detect changes.
   */
  @NotNull private List<GeneratedMessageV3> mySessionArtifactProtos;

  /**
   * The currently selected session.
   */
  @NotNull private Common.Session mySelectedSession;

  /**
   * The session that is actively being profiled. Note that there can only be one profiling session at a time, but it does not have to be
   * the one that is currently selected (e.g. Users can profile in the background while exploring other sessions history).
   */
  @NotNull private Common.Session myProfilingSession;

  /**
   * The type of task actively being used by the user. Note that there can only be one current task type at a time, as the user is either
   * starting or loading one task at any given time.
   */
  private ProfilerTaskType myCurrentTaskType = ProfilerTaskType.UNSPECIFIED;

  /**
   * A cache of the view ranges that were used by each session before it was unselected. Note that the key represents a Session's id.
   */
  private final Map<Long, Range> mySessionViewRangeMap;

  /**
   * A list of handlers that import sessions based on their file types.
   */
  private final Map<String, Consumer<File>> myImportHandlers = new HashMap<>();

  /**
   * A list of functions that should be called for each {@link Common.Session} for retrieving its data artifacts.
   */
  @NotNull
  private final List<ArtifactFetcher> myArtifactsFetchers;

  /**
   * Cache the EventStreamServers that were created for imported streams so events and bytes can be added at a later time if desired.
   */
  @NotNull private final Map<Long, EventStreamServer> myStreamIdToStreamServerMap = new HashMap<>();

  public SessionsManager(@NotNull StudioProfilers profilers) {
    myProfilers = profilers;
    mySelectedSession = myProfilingSession = Common.Session.getDefaultInstance();
    mySessionItems = new HashMap<>();
    mySessionMetaDatas = new ConcurrentHashMap<>();
    // Always return the SessionMetaData default instance for a Session default instance.
    mySessionMetaDatas.put(Common.Session.getDefaultInstance().getSessionId(), Common.SessionMetaData.getDefaultInstance());
    mySortedSessionItems = Collections.emptyList();
    mySessionArtifactProtos = Collections.emptyList();
    mySessionViewRangeMap = new HashMap<>();

    myArtifactsFetchers = new ArrayList<>();
    // LeakCanary tasks generate their own artifacts, so we skip the standard Hprof artifact to avoid duplicates.
    myArtifactsFetchers.add((studioProfilers, session, sessionMetaData) -> {
      if (sessionMetaData.getTaskType() == Common.ProfilerTaskType.LEAKCANARY) {
        return Collections.emptyList();
      }
      return HprofSessionArtifact.getSessionArtifacts(studioProfilers, session, sessionMetaData);
    });
    myArtifactsFetchers.add(CpuCaptureSessionArtifact::getSessionArtifacts);
    myArtifactsFetchers.add(HeapProfdSessionArtifact::getSessionArtifacts);
    myArtifactsFetchers.add(AllocationSessionArtifact::getSessionArtifacts);
    myArtifactsFetchers.add(LeakCanarySessionArtifact::getSessionArtifacts);
    myArtifactsFetchers.add(LiveViewSessionArtifact::getSessionArtifacts);
  }

  @NotNull
  public StudioProfilers getStudioProfilers() {
    return myProfilers;
  }

  @NotNull
  public Common.Session getSelectedSession() {
    return mySelectedSession;
  }

  @NotNull
  public Common.Session getProfilingSession() {
    return myProfilingSession;
  }

  /**
   * Return the mySessionItems mapping which maps session ids to their respective SessionItem
   */
  public Map<Long, SessionItem> getSessionIdToSessionItems() {
    return mySessionItems;
  }

  /**
   * Return the metadata of current selected session
   */
  @NotNull
  public Common.SessionMetaData getSelectedSessionMetaData() {
    return mySessionMetaDatas.get(mySelectedSession.getSessionId());
  }

  /**
   * Return the metadata of a given session id if it exists
   */
  @Nullable
  public Common.SessionMetaData getSessionMetaData(long sessionId) {
    return mySessionMetaDatas.getOrDefault(sessionId, null);
  }

  public ProfilerTaskType getCurrentTaskType() {
    return myCurrentTaskType;
  }

  public boolean isCurrentTaskStartup() {
    return getSelectedSessionMetaData().getIsStartupTask();
  }

  @NotNull
  @Unmodifiable
  public List<SessionItem> getSessionItems() {
    return mySortedSessionItems;
  }

  public boolean isSessionAlive() {
    return isSessionAlive(mySelectedSession);
  }

  public static boolean isSessionAlive(@NotNull Common.Session session) {
    return session.getEndTimestamp() == Long.MAX_VALUE;
  }

  public static boolean isSessionImported(Common.Session session) {
    return session.getPid() == 0;
  }

  @NotNull
  public Range getSessionPreferredViewRange(@NotNull Common.Session session) {
    double viewRangeMin = TimeUnit.NANOSECONDS.toMicros(session.getStartTimestamp());
    double viewRangeMax = TimeUnit.NANOSECONDS.toMicros(session.getEndTimestamp());
    // If there is a cached view range, use it instead of showing the full range.
    if (mySessionViewRangeMap.containsKey(session.getSessionId())) {
      Range cachedRange = mySessionViewRangeMap.get(session.getSessionId());
      // The previous view range could contain the initial empty space if the data range is short, just clamp the view range's min to the
      // data range's min in that case.
      viewRangeMin = Math.max(viewRangeMin, cachedRange.getMin());
      // If a device is disconnected (e.g. unplugged, the update loop could have put the view range's max over the session's end time,
      // which is determined by the timestamp of the last TimeResponse we received from the device, simply clamp the max here to be the
      // session's end time when that happens.
      viewRangeMax = Math.min(viewRangeMax, cachedRange.getMax());
    }

    return new Range(viewRangeMin, viewRangeMax);
  }

  /**
   * Perform an update to retrieve all session instances.
   */
  public void update() {
    GetEventGroupsRequest request = GetEventGroupsRequest.newBuilder().setKind(Event.Kind.SESSION).build();
    GetEventGroupsResponse response = myProfilers.getClient().getTransportClient().getEventGroups(request);
    updateSessionItemsByGroup(response.getGroupsList());
  }

  /**
   * Update or add to the list of {@link SessionItem} based on the queried {@link EventGroup}.
   */
  private void updateSessionItemsByGroup(List<EventGroup> groups) {
    List<SessionItem> sessionItems = new ArrayList<>(groups.size());

    // Note: we only add to a growing list of sessions at the moment.
    // If there are multiple groups being updated (e.g., one session ends and another one starts), we want to
    // process the new session at last. The last one being processed will be the selected session.
    List<EventGroup> sortedGroups = Lists.newArrayList(groups);
    // Process completed sessions before ongoing sessions so the new/active session is processed and selected last.
    // Within each bucket, sort ascending by start epoch timestamp so on project reload the latest imported session is last.
    // Check explicit isEnded flags rather than exact event counts so legacy/duplicate end events still classify as ended.
    Collections.sort(sortedGroups, Comparator.comparing((EventGroup g) -> findSessionEndTimestamp(g) != Long.MAX_VALUE,
                                                        Comparator.reverseOrder())
      .thenComparingLong(g -> {
        Common.Event start = findSessionStartEvent(g);
        return start != null ? start.getSession().getSessionStarted().getStartTimestampEpochMs() : 0;
      }));
    sortedGroups.forEach(group -> {
      SessionItem sessionItem = mySessionItems.get(group.getGroupId());
      boolean newSessionFound = false;
      boolean sessionNewlyEnded = false;
      Common.Event startEvent = findSessionStartEvent(group);
      if (startEvent == null) {
        return;
      }
      long endTimestamp = findSessionEndTimestamp(group);
      // For non-full sessions (e.g. import), we expect to receive both the BEGIN_SESSION and END_SESSION events first before
      // processing them, otherwise the profiler model might think that it is an ongoing session for a brief moment if all the events
      // have not been streamed to the database.
      if (startEvent.getSession().getSessionStarted().getType() != SessionData.SessionStarted.SessionType.FULL &&
          endTimestamp == Long.MAX_VALUE) {
        return;
      }

      // We found a new session we process it and update our internal state.
      if (sessionItem == null) {
        sessionItem = processSessionStarted(startEvent);
        newSessionFound = true;
        LogUtils.log(this.getClass(), "Session started (" + sessionItem.getName() + "), support level =" +
                                      myProfilers.getSupportLevelForSession(sessionItem.getSession()));
      }
      // If we ended a session we process that end here.
      if (endTimestamp != Long.MAX_VALUE) {
        if (sessionItem.isOngoing()) {
          Common.Session session = sessionItem.getSession().toBuilder().setEndTimestamp(endTimestamp).build();
          sessionItem.setSession(session);
          sessionNewlyEnded = true;
          LogUtils.log(this.getClass(), "Session stopped (" + sessionItem.getName() + "), support level =" +
                                        myProfilers.getSupportLevelForSession(sessionItem.getSession()));
        }
        else if (endTimestamp > sessionItem.getSession().getEndTimestamp()) {
          Common.Session session = sessionItem.getSession().toBuilder().setEndTimestamp(endTimestamp).build();
          sessionItem.setSession(session);
          if (!Common.Session.getDefaultInstance().equals(mySelectedSession) &&
              mySelectedSession.getSessionId() == session.getSessionId() &&
              !isSessionAlive(mySelectedSession)) {
            mySelectedSession = session;
            myProfilers.updateEndedSelectedSession(session);
          }
        }
      }

      boolean shouldSetSession = shouldAutoSelectSession(newSessionFound, sessionNewlyEnded, sessionItem.getSession());
      if (shouldSetSession) {
        setSessionInternal(sessionItem.getSession());
        if (sessionItem.isOngoing()) {
          setProfilingSession(sessionItem.getSession());
        }
        setSessionInternal(sessionItem.getSession());
      }

      if (!newSessionFound && sessionNewlyEnded) {
        changed(SessionAspect.ONGOING_SESSION_NEWLY_ENDED);
      }

      final SessionItem item = sessionItem;
      sessionItems.add(item);
      fetchAndSetChildArtifacts(item);
    });

    updateSessionItemsState(sessionItems);
  }

  private void fetchAndSetChildArtifacts(@NotNull SessionItem item) {
    List<SessionArtifact<?>> artifacts = new ArrayList<>();
    myArtifactsFetchers.forEach(fetcher -> artifacts.addAll(fetcher.fetch(myProfilers, item.getSession(), item.getSessionMetaData())));
    if (artifacts.size() > 1) {
      artifacts.sort(CHILD_ARTIFACT_COMPARATOR);
    }
    item.setChildArtifacts(artifacts);
  }

  private void updateSessionItemsState(@NotNull List<SessionItem> sessionItems) {
    sessionItems.sort(SESSION_ITEM_COMPARATOR);
    List<GeneratedMessageV3> newArtifactProtos = collectArtifactProtos(sessionItems);
    if (!mySessionArtifactProtos.equals(newArtifactProtos)) {
      mySortedSessionItems = Collections.unmodifiableList(sessionItems);
      mySessionArtifactProtos = newArtifactProtos;
      changed(SessionAspect.SESSIONS);
    }
  }

  @NotNull
  private static List<GeneratedMessageV3> collectArtifactProtos(@NotNull List<SessionItem> sessionItems) {
    List<GeneratedMessageV3> protos = new ArrayList<>(sessionItems.size() * 2);
    for (SessionItem item : sessionItems) {
      protos.add(item.getSession());
      for (SessionArtifact<?> artifact : item.getChildArtifacts()) {
        protos.add(artifact.getArtifactProto());
      }
    }
    return protos;
  }

  /**
   * Determines whether each session being processed in updateSessionItemsByGroup should be selected or not.
   */
  private boolean shouldAutoSelectSession(boolean newSessionFound, boolean sessionNewlyEnded, Common.Session session) {
    // There are two specific instances where selection of the session should be made:
    // (1) A new session was found, and it is ongoing.
    // (2) An existing session was found, it has completed, and it is the currently selected session with a matching task type.
    // Both cases (1) and (2) require that there be a non-UNSPECIFIED `currentTaskType` set and that the session was not imported.
    //
    // Note: A newly found and complete session is not auto-selected to prevent Studio from auto-selecting a task recording after soft
    // restarting Studio. Also, an ending session that is no longer the selected session should not hijack selection.
    Common.SessionMetaData metaData = getSessionMetaData(session.getSessionId());
    boolean taskTypeMatches = metaData != null &&
                              TaskTypeMappingUtils.convertTaskType(metaData.getTaskType()) == myCurrentTaskType;
    boolean isCurrentSessionEnding = !newSessionFound && sessionNewlyEnded &&
                                     mySelectedSession.getSessionId() == session.getSessionId() &&
                                     taskTypeMatches;
    return !isSessionImported(session) &&
           myCurrentTaskType != ProfilerTaskType.UNSPECIFIED &&
           ((newSessionFound && !sessionNewlyEnded) || isCurrentSessionEnding);
  }

  /**
   * Returns the first non-ended event with {@link SessionData#hasSessionStarted()} in {@code group}, or {@code null} if none exists.
   */
  @Nullable
  private static Common.Event findSessionStartEvent(@NotNull EventGroup group) {
    for (int i = 0; i < group.getEventsCount(); i++) {
      Common.Event event = group.getEvents(i);
      if (!event.getIsEnded() && event.getSession().hasSessionStarted()) {
        return event;
      }
    }
    return null;
  }

  /**
   * Returns the maximum timestamp among ended events in {@code group}, or {@link Long#MAX_VALUE} if none exist.
   * Using the maximum ensures {@link #deleteSession} covers any duplicate end events.
   */
  private static long findSessionEndTimestamp(@NotNull EventGroup group) {
    long maxEndTimestamp = Long.MIN_VALUE;
    boolean found = false;
    for (int i = 0; i < group.getEventsCount(); i++) {
      Common.Event event = group.getEvents(i);
      if (event.getIsEnded()) {
        if (!found || event.getTimestamp() > maxEndTimestamp) {
          maxEndTimestamp = event.getTimestamp();
          found = true;
        }
      }
    }
    return found ? maxEndTimestamp : Long.MAX_VALUE;
  }

  /**
   * Create a {@link Common.Session}, {@link Common.SessionMetaData}, and {@link SessionItem} for a given event with
   * {@link Common.SessionData.SessionStarted} data.
   */
  private SessionItem processSessionStarted(Event event) {
    SessionData.SessionStarted sessionData = event.getSession().getSessionStarted();
    Common.Session session = Common.Session.newBuilder()
      .setSessionId(sessionData.getSessionId())
      .setPid(sessionData.getPid())
      .setStartTimestamp(event.getTimestamp())
      .setEndTimestamp(Long.MAX_VALUE)
      .setStreamId(sessionData.getStreamId())
      .build();
    Common.SessionMetaData metadata = Common.SessionMetaData.newBuilder()
      .setSessionId(session.getSessionId())
      .setType(Common.SessionMetaData.SessionType.forNumber(sessionData.getType().getNumber()))
      .setStartTimestampEpochMs(sessionData.getStartTimestampEpochMs())
      .setProcessAbi(sessionData.getProcessAbi())
      .setJvmtiEnabled(sessionData.getJvmtiEnabled())
      .setSessionName(sessionData.getSessionName())
      .setTaskType(sessionData.getTaskType())
      .setIsStartupTask(sessionData.getIsStartupTask())
      .setExposureLevel(sessionData.getExposureLevel())
      .build();
    SessionItem sessionItem = new SessionItem(myProfilers, session, metadata);
    mySessionItems.put(session.getSessionId(), sessionItem);
    mySessionMetaDatas.put(session.getSessionId(), metadata);
    // Do not overwrite the current task type for imported sessions so that an active live session's task type is preserved.
    if (!isSessionImported(session)) {
      myCurrentTaskType = TaskTypeMappingUtils.convertTaskType(sessionData.getTaskType());
    }
    return sessionItem;
  }

  /**
   * Change the current selected session explicitly, such as when importing an old session or captured files, or the user manually navigate
   * to a different session via the past recordings tab.
   */
  public void setSession(@NotNull Common.Session session) {
    setSessionInternal(session);
  }

  private void setSessionInternal(@NotNull Common.Session session) {
    SessionItem sessionItem = mySessionItems.get(session.getSessionId());
    if (sessionItem != null) {
      session = sessionItem.getSession();
    }

    if (mySelectedSession.equals(session)) {
      ProfilerTaskType taskType = sessionItem != null ? sessionItem.getTaskType() : ProfilerTaskType.UNSPECIFIED;
      if (taskType == ProfilerTaskType.UNSPECIFIED && sessionItem != null) {
        taskType = TaskTypeMappingUtils.convertTaskType(sessionItem.getSessionMetaData().getTaskType());
      }
      boolean isLegacyAllocations = sessionItem != null && sessionItem.isLegacyAllocations();
      boolean openInEditor = sessionItem != null && ProfilerInEditorUtils.isEditorEnabled(
        myProfilers.getIdeServices().getFeatureConfig(), taskType, isLegacyAllocations);
      boolean isLiveTask = sessionItem != null && ProfilerInEditorUtils.isLiveTaskInEditorEnabled(
        myProfilers.getIdeServices().getFeatureConfig(), taskType, isLegacyAllocations);

      // When a profiler task is editor enabled, although a session is selected, its editor tab may be hidden because
      // the user has shifted to another tab or closed it, so we need to reselect it to bring it to focus even if it's already selected.
      if (openInEditor) {
        if (isLiveTask) {
          myProfilers.openTaskTab();
        } else {
          myProfilers.bringSelectedEditorToFront();
        }
      }
      return;
    }

    assert Common.Session.getDefaultInstance().equals(session) ||
           mySessionItems.containsKey(session.getSessionId());

    // First cache the view range associated with the previous session.
    if (!Common.Session.getDefaultInstance().equals(mySelectedSession)) {
      mySessionViewRangeMap.put(mySelectedSession.getSessionId(), new Range(myProfilers.getTimeline().getViewRange()));
    }

    mySelectedSession = session;
    changed(SessionAspect.SELECTED_SESSION);
  }

  private void setProfilingSession(@NotNull Common.Session session) {
    if (session.equals(myProfilingSession)) {
      return;
    }

    myProfilingSession = session;
    changed(SessionAspect.PROFILING_SESSION);
  }

  public void resetSessionSelection() {
    setSession(Common.Session.getDefaultInstance());
  }

  public void setCurrentTaskType(ProfilerTaskType taskType) {
    myCurrentTaskType = taskType;
  }

  @VisibleForTesting
  public void beginSession(long streamId, @NotNull Common.Device device, @NotNull Common.Process process) {
    beginSession(streamId, device, process, Common.ProfilerTaskType.UNSPECIFIED_TASK, false);
  }

  /**
   * Overloaded beginSession that allows for the BeginSession request to be built with a task type.
   */
  public void beginSession(long streamId,
                           @NotNull Common.Device device,
                           @NotNull Common.Process process,
                           @NotNull Common.ProfilerTaskType taskType,
                           boolean isStartupTask) {
    BeginSession.Builder requestBuilder = BeginSession.newBuilder()
      .setSessionName(buildSessionName(device, process))
      .setRequestTimeEpochMs(System.currentTimeMillis())
      .setProcessAbi(process.getAbiCpuArch())
      .setTaskType(taskType)
      .setIsStartupTask(isStartupTask)
      .setExposureLevel(process.getExposureLevel());
    // Attach agent for advanced profiling if JVMTI is enabled and the process is debuggable
    doBeginSession(streamId, device, process, requestBuilder);
  }

  private void doBeginSession(long streamId,
                              @NotNull Common.Device device,
                              @NotNull Common.Process process,
                              @NotNull BeginSession.Builder beginSession) {

    // We currently don't support more than one profiling session at a time.
    assert Common.Session.getDefaultInstance().equals(myProfilingSession);
    assert device.getState() == Device.State.ONLINE;
    assert process.getState() == Common.Process.State.ALIVE;
    assert streamId != 0;

    if (device.getFeatureLevel() >= AndroidVersion.VersionCodes.O &&
        process.getExposureLevel() == Common.Process.ExposureLevel.DEBUGGABLE) {
      // If an agent has been previously attached, Perfd will only re-notify the existing agent of the updated grpc target instead
      // of re-attaching an agent. See ProfilerService::AttachAgent on the Perfd side for more details.
      beginSession.setJvmtiConfig(
        BeginSession.JvmtiConfig.newBuilder()
          .setAttachAgent(true)
          .setAgentLibFileName(String.format("libjvmtiagent_%s.so", process.getAbiCpuArch()))
          // TODO remove hard-coded path by sharing what's used in TransportFileManager
          .setAgentConfigPath("/data/local/tmp/perfd/agent.config")
          .setPackageName(process.getPackageName())
          .build());
    }

    Command command = Command.newBuilder()
      .setStreamId(streamId)
      .setPid(process.getPid())
      .setBeginSession(beginSession)
      .setType(Command.CommandType.BEGIN_SESSION)
      .build();
    myProfilers.getClient().executeAsync(command, myProfilers.getIdeServices().getPoolExecutor());
  }

  /**
   * Request to end the currently profiling session if there is one.
   */
  public void endCurrentSession() {
    if (Common.Session.getDefaultInstance().equals(myProfilingSession)) {
      return;
    }
    Common.Session profilingSession = myProfilingSession;
    setProfilingSession(Common.Session.getDefaultInstance());

    endSession(profilingSession);
  }

  /**
   * Terminates the selected session, rather than the profiling session (as done by `endCurrentSession`).
   * <p>
   * In the Task-Based UX, if a session is started it is noticed quickly enough that is faulty (before it is set as the profiling session,
   * but after it is set as the selected session), this method is utilized to end the session.
   */
  public void endSelectedSession() {
    endSession(mySelectedSession);
  }

  private void endSession(Common.Session session) {
    Command command = Command.newBuilder()
      .setStreamId(session.getStreamId())
      .setPid(session.getPid())
      .setEndSession(EndSession.newBuilder().setSessionId(session.getSessionId()))
      .setType(Command.CommandType.END_SESSION)
      .build();
    myProfilers.getClient().executeAsync(command, myProfilers.getIdeServices().getPoolExecutor());
  }

  public void deleteSession(@NotNull Common.Session session) {
    assert mySessionItems.containsKey(session.getSessionId()) && mySessionItems.get(session.getSessionId()).getSession().equals(session);

    if (myProfilingSession.equals(session)) {
      // Route to StudioProfiler to set a null device + process, which will stop the session properly.
      myProfilers.setProcess(null, null);
    }

    // Note: The selected session/task remains selected even if it is deleted.

    Transport.DeleteEventsRequest deleteRequest = Transport.DeleteEventsRequest.newBuilder()
      .setStreamId(session.getStreamId())
      .setPid(session.getPid())
      .setGroupId(session.getSessionId())
      .setKind(Event.Kind.SESSION)
      .setFromTimestamp(session.getStartTimestamp())
      .setToTimestamp(session.getEndTimestamp())
      .build();
    // TODO(b/150503095)
    Transport.DeleteEventsResponse response = myProfilers.getClient().getTransportClient().deleteEvents(deleteRequest);

    // TODO b/141261422 the main update loop does not handle removing items at the moment. For now we manually remove the SessionItem and
    // force an update so any artifacts (e.g. heap dump, cpu captures) are also removed from being displayed.
    mySessionItems.remove(session.getSessionId());
    List<SessionItem> sessionItems = new ArrayList<>(mySessionItems.values());
    sessionItems.forEach(this::fetchAndSetChildArtifacts);
    updateSessionItemsState(sessionItems);
  }

  /**
   * @return the EventStreamServer corresponding to a particular stream id.
   */
  @Nullable
  public EventStreamServer getEventStreamServer(long streamId) {
    return myStreamIdToStreamServerMap.get(streamId);
  }

  /**
   * Create and a new session with a specific type. Note that this function will generate the corresponding session begin and end event
   * pair, so the caller does not have to include those into the input events list.
   *
   * @param sessionName           the name of the session to be created.
   * @param sessionType           the type of the session (e.g. HPROF, CPU_CAPTURE).
   * @param startTimestampEpochMs epoch timestamp of the session - this is used for ordering in the past recordings list.
   * @param filePathCacheMap      A map of artifact ID to the absolute path of the file on disk.
   * @param events                the list of events which can be queried for the session.
   */
  public void createImportedSession(@NotNull String sessionName,
                                    @NotNull SessionData.SessionStarted.SessionType sessionType,
                                    long startTimestampNs,
                                    long endTimestampNs,
                                    long startTimestampEpochMs,
                                    Map<String, String> filePathCacheMap,
                                    Common.Event... events) {

    long streamId = createImportedSessionStream(startTimestampEpochMs);
    if (streamId == 0L) {
      return;
    }

    EventStreamServer streamServer = getEventStreamServer(streamId);
    if (streamServer == null) {
      getLogger().error("Failed to retrieve EventStreamServer for streamId: " + streamId);
      return;
    }

    populateImportedSession(startTimestampNs, endTimestampNs, startTimestampEpochMs, streamId, streamServer, sessionName,
                            sessionType,
                            filePathCacheMap,
                            false,
                            Common.Process.ExposureLevel.UNKNOWN,
                            events);
  }

  /**
   * Creates and registers an {@link EventStreamServer} for an imported session.
   * This is the first step of importing a session and should be called to obtain a stream ID
   * before any session data is created.
   *
   * @param startTimestampEpochMs The epoch timestamp used to uniquely identify the stream server.
   * @return The new stream ID, or 0L if creation fails.
   */
  public long createImportedSessionStream(long startTimestampEpochMs) {
    EventStreamServer streamServer = new EventStreamServer(Long.toString(startTimestampEpochMs));
    try {
      streamServer.start();
    }
    catch (IOException exception) {
      getLogger().error("Failed to create an event server for imported session.", exception);
      return 0;
    }
    Common.Stream stream = TransportService.getInstance().registerStreamServer(Common.Stream.Type.FILE, streamServer);
    myStreamIdToStreamServerMap.put(stream.getStreamId(), streamServer);
    return stream.getStreamId();
  }

  /**
   * Populates an imported session stream with session metadata and artifact events.
   * This is the final step of importing a session.
   */
  public void populateImportedSession(long startTimestampNs,
                                      long endTimestampNs,
                                      long startTimestampEpochMs,
                                      long streamId,
                                      @NotNull EventStreamServer streamServer,
                                      @NotNull String sessionName,
                                      @NotNull SessionData.SessionStarted.SessionType sessionType,
                                      @NotNull Map<String, String> filePathCacheMap,
                                      boolean jmvtiEnabled,
                                      Common.Process.ExposureLevel exposureLevel,
                                      Common.Event... events) {
    streamServer.getFilePathCache().putAll(filePathCacheMap);
    BlockingDeque<Event> deque = streamServer.getEventDeque();
    for (Event event : events) {
      deque.offer(event);
    }
    // inserts the pair of Session begin + end events.
    deque.offer(Common.Event.newBuilder()
                  .setKind(Common.Event.Kind.SESSION)
                  .setGroupId(startTimestampNs)
                  .setTimestamp(startTimestampNs)
                  .setSession(Common.SessionData.newBuilder()
                                .setSessionStarted(Common.SessionData.SessionStarted.newBuilder()
                                                     .setStreamId(streamId)
                                                     .setSessionId(startTimestampNs)
                                                     .setType(sessionType)
                                                     .setStartTimestampEpochMs(startTimestampEpochMs)
                                                     .setSessionName(sessionName)
                                                     .setJvmtiEnabled(jmvtiEnabled)
                                                     .setExposureLevel(exposureLevel)))
                  .build());
    deque.offer(Common.Event.newBuilder()
                  .setKind(Common.Event.Kind.SESSION)
                  .setGroupId(startTimestampNs)
                  .setTimestamp(endTimestampNs)
                  .setIsEnded(true)
                  .build());
  }

  /**
   * Register the import handler for a specific extension
   *
   * @param extension extension of the file
   * @param handler   handles the file imported
   */
  public void registerImportHandler(@NotNull String extension, @NotNull Consumer<File> handler) {
    myImportHandlers.put(extension, handler);
  }

  /**
   * Import session from file base on its extension
   *
   * @param file where the session is imported from
   * @return true if import was successful, or false otherwise.
   */
  public boolean importSessionFromFile(@NotNull File file) {
    int indexOfDot = file.getName().lastIndexOf('.');
    if (indexOfDot == -1) {
      return false;
    }
    String extension = StringUtil.toLowerCase(file.getName().substring(indexOfDot + 1));
    if (myImportHandlers.get(extension) == null) {
      return false;
    }
    try {
      myImportHandlers.get(extension).accept(file);
    }
    catch (IllegalStateException exception) {
      getLogger().info("There was an error handling the imported file.");
      return false;
    }
    return true;
  }

  /**
   * For a given session, looks up the corresponding database file and tells transport to associate it with the task.
   */
  public void setTaskDb(@NotNull Common.Session session) {
    // The events are in the associated file. The file ID is the session's start timestamp.
    Transport.BytesRequest request = Transport.BytesRequest.newBuilder()
      .setStreamId(session.getStreamId())
      .setId(Long.toString(session.getStartTimestamp()))
      .build();
    String filePath = myProfilers.getClient().getTransportClient().getFile(request).getFilePath();
    if (!filePath.isEmpty() && new File(filePath).exists()) {
      myProfilers.getClient().getTransportClient().setTaskDb(Transport.SetTaskDbRequest.newBuilder()
                                                               .setSessionId(session.getSessionId())
                                                               .setDbPath(filePath).build());
    }
  }

  /**
   * For a given session, tells transport to disconnect the associated task database.
   */
  public void unsetTaskDb(@NotNull Common.Session session) {
    myProfilers.getClient().getTransportClient().unsetTaskDb(Transport.UnsetTaskDbRequest.newBuilder()
                                                             .setSessionId(session.getSessionId())
                                                             .build());
  }
}
