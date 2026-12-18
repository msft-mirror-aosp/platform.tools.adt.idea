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
package com.android.tools.profilers.tasks

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProfilerTaskTypeTest {

  @Test
  fun testDisplayNameAndShortNameForHomeTabV2() {
    val expectedDisplayNames =
      mapOf(
        ProfilerTaskType.SYSTEM_TRACE to "System Trace",
        ProfilerTaskType.LIVE_VIEW to "Live Telemetry",
        ProfilerTaskType.JAVA_KOTLIN_METHOD_RECORDING to "Method Trace",
        ProfilerTaskType.CALLSTACK_SAMPLE to "Stack Sampling",
        ProfilerTaskType.HEAP_DUMP to "Heap Dump",
        ProfilerTaskType.LEAKCANARY to "LeakCanary",
        ProfilerTaskType.JAVA_KOTLIN_ALLOCATIONS to "Java/Kotlin Allocations",
        ProfilerTaskType.NATIVE_ALLOCATIONS to "Native Allocations",
        ProfilerTaskType.UNSPECIFIED to "Unspecified",
      )

    assertThat(expectedDisplayNames.keys).containsExactlyElementsIn(ProfilerTaskType.entries)

    for ((taskType, expectedName) in expectedDisplayNames) {
      assertThat(taskType.getDisplayName(isProfilerHomeTabV2Enabled = true)).isEqualTo(expectedName)
      val expectedShortName = if (taskType == ProfilerTaskType.UNSPECIFIED) "" else expectedName
      assertThat(taskType.getShortName(isProfilerHomeTabV2Enabled = true)).isEqualTo(expectedShortName)
    }
  }
}
