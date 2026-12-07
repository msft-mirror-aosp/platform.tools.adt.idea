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
package com.android.tools.idea.profilers.perfetto.traceprocessor

import com.android.testutils.TestUtils
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.profiler.proto.Common
import com.android.tools.profiler.proto.Trace
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.memory.adapters.FakeCaptureObject
import com.android.tools.profilers.memory.adapters.InstanceObject
import com.android.tools.profilers.memory.adapters.NativeAllocationSampleCaptureObject
import com.android.tools.profilers.memory.adapters.classifiers.NativeMemoryHeapSet
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock

/**
 * End-to-end Native Allocations tests running [TraceProcessorShellService] against the real bundled `trace_processor_shell` binary across
 * raw `.heapprofd`, TAR, deobfuscated TAR, and [NativeAllocationSampleCaptureObject].
 */
class TraceProcessorShellNativeAllocationsTest {
  @get:Rule val appRule = ApplicationRule()
  @get:Rule val disposableRule = DisposableRule()

  private lateinit var shellService: TraceProcessorShellService
  private lateinit var ideServices: FakeIdeProfilerServices

  @Before
  fun setUp() {
    StudioFlags.PROFILER_TRACE_PROCESSOR_SHELL.override(true)
    shellService = TraceProcessorShellService()
    Disposer.register(disposableRule.disposable, shellService)
    ideServices = FakeIdeProfilerServices()
  }

  @After
  fun tearDown() {
    StudioFlags.PROFILER_TRACE_PROCESSOR_SHELL.clearOverride()
  }

  private fun traceFile(relativePath: String): File {
    val file = TestUtils.resolveWorkspacePath(relativePath).toFile()
    require(file.exists()) { "Trace file not found: $relativePath" }
    return file
  }

  @Test
  fun `raw heapprofd populates totals, callstacks, and demangled frame names`() {
    val heapSet = loadHeapSet(traceId = 201L, file = traceFile("tools/adt/idea/profilers/testData/heapprofd/unity.heapprofd"))

    assertThat(heapSet.instancesCount).isEqualTo(473)
    assertThat(heapSet.deltaAllocationCount).isEqualTo(3_802)
    assertThat(heapSet.deltaDeallocationCount).isEqualTo(3_778)
    assertThat(heapSet.allocationSize).isEqualTo(17_423_348L)
    assertThat(heapSet.deallocationSize).isEqualTo(17_303_499L)
    assertThat(heapSet.totalRemainingSize).isEqualTo(119_849L)

    val instances = heapSet.instancesStream.toList()
    assertThat(instances).hasSize(473)
    assertThat(instances.all { it.callStackDepth > 0 }).isTrue()

    // Verify all mangled C++ names were demangled by Perfetto SQL demangle().
    val allFrameNames = collectAllFrameNames(heapSet)
    assertThat(allFrameNames).isNotEmpty()
    assertThat(allFrameNames.none { it.startsWith("_Z") }).isTrue()
  }

  @Test
  fun `tar heapprofd archive produces identical totals, callstacks, and frames as raw heapprofd`() {
    val rawSet = loadHeapSet(traceId = 201L, file = traceFile("tools/adt/idea/profilers/testData/heapprofd/unity.heapprofd"))
    val tarSet = loadHeapSet(traceId = 202L, file = traceFile("tools/adt/idea/profilers/testData/heapprofd/unity.tar"))

    assertThat(tarSet.instancesCount).isEqualTo(473)
    assertHeapSetsMatch(tarSet, rawSet)
  }

  @Test
  fun `deobfuscated tar with heapprofd extension resolves deobfuscated frame names`() {
    val heapSet = loadHeapSet(traceId = 203L, file = traceFile("tools/adt/idea/profilers/testData/heapprofd/deobfuscated.heapprofd"))

    assertThat(heapSet.instancesCount).isEqualTo(2)
    assertThat(heapSet.deltaAllocationCount).isEqualTo(2)
    assertThat(heapSet.deltaDeallocationCount).isEqualTo(1)
    assertThat(heapSet.allocationSize).isEqualTo(2_000L)
    assertThat(heapSet.deallocationSize).isEqualTo(1_000L)
    assertThat(heapSet.totalRemainingSize).isEqualTo(1_000L)

    val names = collectAllFrameNames(heapSet)
    assertThat(names).contains("Bar.function1")
    assertThat(names).doesNotContain("a.f1")
  }

  @Test
  fun `NativeAllocationSampleCaptureObject loads heap set through TraceProcessorShellService`() {
    val file = traceFile("tools/adt/idea/profilers/testData/heapprofd/unity.heapprofd")
    val directSet = loadHeapSet(traceId = 204L, file = file)
    val shellIde = FakeIdeProfilerServices().apply { setTraceProcessorService(shellService) }

    val capture =
      NativeAllocationSampleCaptureObject(
        mock(ProfilerClient::class.java),
        Common.Session.getDefaultInstance(),
        Trace.TraceInfo.newBuilder().setFromTimestamp(205L).setToTimestamp(305L).build(),
        shellIde,
        "arm64",
      ) {
        file
      }

    try {
      assertThat(capture.load(null, null)).isTrue()
      assertThat(capture.isError).isFalse()
      assertThat(capture.isDoneLoading).isTrue()

      val captureHeapSet = capture.heapSets.single() as NativeMemoryHeapSet
      assertThat(captureHeapSet.instancesCount).isEqualTo(473)
      assertHeapSetsMatch(captureHeapSet, directSet)
    } finally {
      capture.unload()
    }
  }

  private fun loadHeapSet(traceId: Long, file: File): NativeMemoryHeapSet {
    assertThat(shellService.loadTrace(traceId, file, ideServices)).isTrue()
    val heapSet = NativeMemoryHeapSet(FakeCaptureObject.Builder().build())
    shellService.loadNativeMemoryData(traceId, "arm64", heapSet, ideServices)
    return heapSet
  }

  private fun assertHeapSetsMatch(actual: NativeMemoryHeapSet, expected: NativeMemoryHeapSet) {
    assertThat(actual.instancesCount).isEqualTo(expected.instancesCount)
    assertThat(actual.deltaAllocationCount).isEqualTo(expected.deltaAllocationCount)
    assertThat(actual.deltaDeallocationCount).isEqualTo(expected.deltaDeallocationCount)
    assertThat(actual.allocationSize).isEqualTo(expected.allocationSize)
    assertThat(actual.deallocationSize).isEqualTo(expected.deallocationSize)
    assertThat(actual.totalRemainingSize).isEqualTo(expected.totalRemainingSize)

    val actualInstances = actual.instancesStream.toList()
    val expectedInstances = expected.instancesStream.toList()
    assertThat(actualInstances).hasSize(expectedInstances.size)
    actualInstances.zip(expectedInstances).forEach { (actualInstance, expectedInstance) ->
      assertInstanceMatches(actualInstance, expectedInstance)
    }
  }

  private fun assertInstanceMatches(actual: InstanceObject, expected: InstanceObject) {
    assertThat(actual.name).isEqualTo(expected.name)
    assertThat(actual.shallowSize).isEqualTo(expected.shallowSize)
    assertThat(actual.nativeSize).isEqualTo(expected.nativeSize)
    assertThat(actual.instanceCount).isEqualTo(expected.instanceCount)
    assertThat(actual.hasAllocTime()).isEqualTo(expected.hasAllocTime())
    assertThat(actual.callStackDepth).isEqualTo(expected.callStackDepth)

    val actualFrames = actual.allocationCallStack?.fullStack?.framesList.orEmpty()
    val expectedFrames = expected.allocationCallStack?.fullStack?.framesList.orEmpty()
    assertThat(actualFrames).hasSize(expectedFrames.size)
    actualFrames.zip(expectedFrames).forEach { (actualFrame, expectedFrame) ->
      assertThat(actualFrame.methodName).isEqualTo(expectedFrame.methodName)
      assertThat(actualFrame.moduleName).isEqualTo(expectedFrame.moduleName)
      assertThat(actualFrame.fileName).isEqualTo(expectedFrame.fileName)
      assertThat(actualFrame.lineNumber).isEqualTo(expectedFrame.lineNumber)
    }
  }

  private fun collectAllFrameNames(heapSet: NativeMemoryHeapSet): Set<String> =
    buildSet {
      heapSet.instancesStream.forEach { instance ->
        add(instance.name)
        instance.allocationCallStack?.fullStack?.framesList?.forEach { frame -> add(frame.methodName) }
      }
    }
}
