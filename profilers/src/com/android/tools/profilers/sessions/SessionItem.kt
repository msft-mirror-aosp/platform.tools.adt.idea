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

import com.android.tools.profiler.proto.Common
import com.android.tools.profiler.proto.Common.SessionMetaData
import com.android.tools.profilers.StudioProfilers
import com.android.tools.profilers.tasks.ProfilerTaskType
import com.android.tools.profilers.tasks.TaskSupportUtils
import com.android.tools.profilers.tasks.TaskTypeMappingUtils
import java.io.OutputStream

/** A model corresponding to a [Common.Session]. */
class SessionItem(override val profilers: StudioProfilers, initialSession: Common.Session, override val sessionMetaData: SessionMetaData) :
  SessionArtifact<Common.Session> {

  private var activeSession: Common.Session = initialSession

  /** The list of artifacts (e.g. cpu capture, hprof, etc) that belongs to this session. */
  private val childArtifacts = mutableListOf<SessionArtifact<*>>()

  override val name = parseName(sessionMetaData)

  override val session
    get() = activeSession

  override val artifactProto
    get() = activeSession

  override val timestampNs = 0L

  override val isOngoing
    get() = SessionsManager.isSessionAlive(activeSession)

  override val canExport
    get() = true

  override fun export(outputStream: OutputStream) {
    assert(childArtifacts.size == 1)
    val artifact = childArtifacts.first()
    artifact.export(outputStream)
  }

  /**
   * Update the [Common.Session] object. Note that while the content within the session can change, the new session instance should
   * correspond to the same one as identified by the session's id.
   */
  fun setSession(session: Common.Session) {
    assert(activeSession.sessionId == session.sessionId)
    activeSession = session
  }

  override fun doSelect() {
    // Navigate to the new session
    profilers.sessionsManager.setSession(activeSession)
    profilers.ideServices.featureTracker.trackSessionArtifactSelected(this, profilers.sessionsManager.isSessionAlive)
  }

  fun deleteSession() {
    profilers.sessionsManager.deleteSession(activeSession)
  }

  fun getChildArtifacts(): List<SessionArtifact<*>> {
    return childArtifacts.toList()
  }

  fun setChildArtifacts(artifacts: List<SessionArtifact<*>>) {
    childArtifacts.clear()
    childArtifacts.addAll(artifacts)
  }

  /** Indicates whether this session contains a legacy allocation recording rather than a live/streaming allocation tracking session. */
  val isLegacyAllocations: Boolean
    get() {
      val currentTaskType =
        if (getTaskType() != ProfilerTaskType.UNSPECIFIED) getTaskType() else TaskTypeMappingUtils.convertTaskType(sessionMetaData.taskType)
      return currentTaskType == ProfilerTaskType.JAVA_KOTLIN_ALLOCATIONS && !sessionMetaData.jvmtiEnabled
    }

  fun containsExactlyOneArtifact() = childArtifacts.size == 1

  /**
   * Returns the task or viewer that can be launched for a given recording.
   *
   * Note: A "viewer" is essentially the same as a task, but it specifies the context in which the task is used when opening an imported or
   * past recording. This method assumes a one-to-one mapping between each recording or artifact and each corresponding task or viewer.
   */
  fun getTaskType(): ProfilerTaskType {
    // Attempt to find the supported task type.
    val supportedTaskTypes =
      profilers.taskHandlers.filter { (taskType, taskHandler) -> TaskSupportUtils.isTaskSupportedByRecording(taskHandler, this) }.keys

    // Assumes each SessionItem/recording only has one associated task type.
    if (supportedTaskTypes.size != 1) {
      return ProfilerTaskType.UNSPECIFIED
    }
    val supportedTaskType = supportedTaskTypes.single()
    // If the task is newly recorded (not imported), it is verified whether the supported task type aligns with the intended task the user
    // wants to initiate. This verification is crucial for identifying failed tasks. For instance, a startup task failing to gather an
    // artifact shares the same structure as a live view task (both lack a child artifact). Hence, cross-checking with the intended task
    // prevents misrepresentation of a live view recording.
    if (
      !SessionsManager.isSessionImported(this.session) &&
        TaskTypeMappingUtils.convertTaskType(sessionMetaData.taskType) != supportedTaskType
    ) {
      return ProfilerTaskType.UNSPECIFIED
    }

    return supportedTaskType
  }

  companion object {
    private fun parseName(metaData: SessionMetaData): String {
      val nameRegex = "(?<package>.+) \\((?<device>.+)\\)".toRegex()

      if (metaData.type != SessionMetaData.SessionType.FULL) {
        return metaData.sessionName
      }

      val match = nameRegex.matchEntire(metaData.sessionName)

      if (match != null) {
        val appName = match.groups["package"]!!.value.split('.').last()
        val deviceName = match.groups["device"]!!.value
        return "$appName ($deviceName)"
      }

      return metaData.sessionName
    }
  }
}
