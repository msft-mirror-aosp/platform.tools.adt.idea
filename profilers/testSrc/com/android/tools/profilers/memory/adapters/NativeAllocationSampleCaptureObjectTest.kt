/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.profilers.memory.adapters

import com.android.tools.adtui.model.FakeTimer
import com.android.tools.idea.protobuf.ByteString
import com.android.tools.idea.transport.TransportServiceUtils
import com.android.tools.idea.transport.faketransport.FakeGrpcChannel
import com.android.tools.idea.transport.faketransport.FakeTransportService
import com.android.tools.profiler.proto.Trace
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.ProfilersTestData
import com.android.tools.profilers.perfetto.traceprocessor.TraceProcessorService
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class NativeAllocationSampleCaptureObjectTest {

  private val timer = FakeTimer()
  private val transportService = FakeTransportService(timer)
  private val ideProfilerServices = FakeIdeProfilerServices()

  @Rule @JvmField var grpcChannel = FakeGrpcChannel("NativeAllocationSampleCaptureObjectTest", transportService)

  @org.junit.Before
  fun setUp() {
    ideProfilerServices.setNativeAllocationsTraceInEditorEnabled(false)
  }

  @Test
  @Throws(Exception::class)
  fun testAccessors() {
    val startTimeNs: Long = 3
    val endTimeNs: Long = 8
    val info = Trace.TraceInfo.newBuilder().setFromTimestamp(startTimeNs).setToTimestamp(endTimeNs).build()
    val capture =
      NativeAllocationSampleCaptureObject(
        ProfilerClient(grpcChannel.channel),
        ProfilersTestData.SESSION_DATA,
        info,
        ideProfilerServices,
        "x86",
      ) {
        File("dummy")
      }
    // Verify values associated with the TraceInfo object.
    assertThat(startTimeNs).isEqualTo(capture.startTimeNs)
    assertThat(endTimeNs).isEqualTo(capture.endTimeNs)
    assertThat(capture.isDoneLoading).isFalse()
    assertThat(capture.isError).isFalse()
  }

  private fun createCapture(
    startTimeNs: Long,
    endTimeNs: Long,
    fileSupplier: () -> File = { File("dummy") },
  ): NativeAllocationSampleCaptureObject {
    val info = Trace.TraceInfo.newBuilder().setFromTimestamp(startTimeNs).setToTimestamp(endTimeNs).build()
    return NativeAllocationSampleCaptureObject(
      ProfilerClient(grpcChannel.channel),
      ProfilersTestData.SESSION_DATA,
      info,
      ideProfilerServices,
      "x86",
      fileSupplier,
    )
  }

  @Test
  @Throws(Exception::class)
  fun testDefaultShows() {
    val startTimeNs: Long = 3
    val todoBytes = ByteString.copyFrom("TODO".toByteArray())
    val traceFile = TransportServiceUtils.createTempFile("native-alloc-sample", "trace", todoBytes)
    traceFile.deleteOnExit()

    val mockTraceProcessorService = mock<TraceProcessorService>()
    whenever(mockTraceProcessorService.loadTrace(any(), any(), any())).thenReturn(true)
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)

    val capture = createCapture(startTimeNs, 8) { traceFile }

    assertThat(capture.load(null, null)).isTrue()
    assertThat(capture.isDoneLoading).isTrue()
    assertThat(capture.isError).isFalse()
    inOrder(mockTraceProcessorService) {
      verify(mockTraceProcessorService).loadTrace(eq(startTimeNs), eq(traceFile.absoluteFile), eq(ideProfilerServices))
      verify(mockTraceProcessorService).loadNativeMemoryData(eq(startTimeNs), eq("x86"), any(), eq(ideProfilerServices))
      verify(mockTraceProcessorService).unloadTrace(startTimeNs)
    }

    // Closing the capture later resets state without invoking unloadTrace a second time.
    capture.unload()
    assertThat(capture.isDoneLoading).isFalse()
    assertThat(capture.isError).isFalse()
    verify(mockTraceProcessorService, times(1)).unloadTrace(startTimeNs)
  }

  @Test
  fun loadFailureStillUnloadsTrace() {
    val startTimeNs: Long = 10
    val mockTraceProcessorService = mock<TraceProcessorService>()
    whenever(mockTraceProcessorService.loadTrace(any(), any(), any())).thenReturn(false)
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)

    val capture = createCapture(startTimeNs, 20)

    assertThat(capture.load(null, null)).isFalse()
    assertThat(capture.isDoneLoading).isTrue()
    assertThat(capture.isError).isTrue()
    verify(mockTraceProcessorService, never()).loadNativeMemoryData(any(), any(), any(), any())
    verify(mockTraceProcessorService, times(1)).unloadTrace(startTimeNs)
  }

  @Test
  fun loadExceptionStillUnloadsTrace() {
    val startTimeNs: Long = 30
    val mockTraceProcessorService = mock<TraceProcessorService>()
    whenever(mockTraceProcessorService.loadTrace(any(), any(), any())).thenReturn(true)
    doThrow(RuntimeException("TPD query failed"))
      .whenever(mockTraceProcessorService)
      .loadNativeMemoryData(any(), any(), any(), any())
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)

    val capture = createCapture(startTimeNs, 40)

    assertThrows(RuntimeException::class.java) { capture.load(null, null) }
    assertThat(capture.isError).isTrue()
    assertThat(capture.isDoneLoading).isTrue()
    inOrder(mockTraceProcessorService) {
      verify(mockTraceProcessorService).loadTrace(eq(startTimeNs), any(), eq(ideProfilerServices))
      verify(mockTraceProcessorService).loadNativeMemoryData(eq(startTimeNs), eq("x86"), any(), eq(ideProfilerServices))
      verify(mockTraceProcessorService).unloadTrace(startTimeNs)
    }
  }

  @Test
  fun unloadBeforeLoadPreventsLoadingAndDoesNotUnloadTrace() {
    val mockTraceProcessorService = mock<TraceProcessorService>()
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)

    var fileSupplierCalled = false
    val capture =
      createCapture(50, 60) {
        fileSupplierCalled = true
        File("dummy")
      }

    capture.unload()
    assertThat(capture.load(null, null)).isFalse()
    assertThat(fileSupplierCalled).isFalse()
    assertThat(capture.isError).isFalse()
    assertThat(capture.isDoneLoading).isFalse()
    verify(mockTraceProcessorService, never()).loadTrace(any(), any(), any())
    verify(mockTraceProcessorService, never()).unloadTrace(any())
  }

  @Test
  fun fileSupplierExceptionMarksErrorAndDoesNotUnloadTrace() {
    val mockTraceProcessorService = mock<TraceProcessorService>()
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)

    val capture = createCapture(70, 80) { throw RuntimeException("supplier failed") }

    assertThrows(RuntimeException::class.java) { capture.load(null, null) }
    assertThat(capture.isError).isTrue()
    assertThat(capture.isDoneLoading).isTrue()
    verify(mockTraceProcessorService, never()).loadTrace(any(), any(), any())
    verify(mockTraceProcessorService, never()).unloadTrace(any())
  }

  @Test
  fun concurrentUnloadDuringLoadTraceStillUnloadsAndPreservesResetFlags() {
    val startTimeNs: Long = 90
    val mockTraceProcessorService = mock<TraceProcessorService>()
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)
    val capture = createCapture(startTimeNs, 100)

    val unloadDone = CountDownLatch(1)
    doAnswer {
      // Simulate unload() running from another thread while loadTrace() is in flight.
      val t = Thread {
        capture.unload()
        unloadDone.countDown()
      }
      t.start()
      assertThat(unloadDone.await(5, TimeUnit.SECONDS)).isTrue()
      t.join(5000)
      true
    }
      .whenever(mockTraceProcessorService)
      .loadTrace(any(), any(), any())

    assertThat(capture.load(null, null)).isFalse()
    assertThat(capture.isDoneLoading).isFalse()
    assertThat(capture.isError).isFalse()
    verify(mockTraceProcessorService, never()).loadNativeMemoryData(any(), any(), any(), any())
    // unloadTrace() is invoked by concurrent unload() and again in load()'s finally block
    // to ensure a trace registered after unload() is still cleaned up.
    inOrder(mockTraceProcessorService) {
      verify(mockTraceProcessorService).loadTrace(eq(startTimeNs), any(), eq(ideProfilerServices))
      verify(mockTraceProcessorService, times(2)).unloadTrace(startTimeNs)
    }
  }

  @Test
  fun concurrentUnloadDuringLoadNativeMemoryDataDoesNotRethrowOrDoubleUnload() {
    val startTimeNs: Long = 110
    val mockTraceProcessorService = mock<TraceProcessorService>()
    whenever(mockTraceProcessorService.loadTrace(any(), any(), any())).thenReturn(true)
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)
    val capture = createCapture(startTimeNs, 120)

    val unloadDone = CountDownLatch(1)
    doAnswer {
      // Simulate unload() disposing the client mid-query so loadNativeMemoryData() throws.
      val t = Thread {
        capture.unload()
        unloadDone.countDown()
      }
      t.start()
      assertThat(unloadDone.await(5, TimeUnit.SECONDS)).isTrue()
      t.join(5000)
      throw RuntimeException("Client disposed")
    }
      .whenever(mockTraceProcessorService)
      .loadNativeMemoryData(any(), any(), any(), any())

    assertThat(capture.load(null, null)).isFalse()
    assertThat(capture.isDoneLoading).isFalse()
    assertThat(capture.isError).isFalse()
    // unload() already unloaded the registered trace; finally must not call unloadTrace() again
    // so a concurrently re-selected capture with the same traceId is unaffected.
    verify(mockTraceProcessorService, times(1)).unloadTrace(startTimeNs)
  }

  @Test
  fun concurrentUnloadWhileLoadTraceThrowsDoesNotRethrow() {
    val startTimeNs: Long = 130
    val mockTraceProcessorService = mock<TraceProcessorService>()
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)
    val capture = createCapture(startTimeNs, 140)

    val unloadDone = CountDownLatch(1)
    doAnswer {
      val t = Thread {
        capture.unload()
        unloadDone.countDown()
      }
      t.start()
      assertThat(unloadDone.await(5, TimeUnit.SECONDS)).isTrue()
      t.join(5000)
      throw RuntimeException("Client disposed")
    }
      .whenever(mockTraceProcessorService)
      .loadTrace(any(), any(), any())

    assertThat(capture.load(null, null)).isFalse()
    assertThat(capture.isDoneLoading).isFalse()
    assertThat(capture.isError).isFalse()
    verify(mockTraceProcessorService, never()).loadNativeMemoryData(any(), any(), any(), any())
    inOrder(mockTraceProcessorService) {
      verify(mockTraceProcessorService).loadTrace(eq(startTimeNs), any(), eq(ideProfilerServices))
      verify(mockTraceProcessorService, times(2)).unloadTrace(startTimeNs)
    }
  }

  @Test
  fun concurrentUnloadDuringPreparingSkipsTpdAndPreservesResetFlags() {
    val mockTraceProcessorService = mock<TraceProcessorService>()
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)

    lateinit var capture: NativeAllocationSampleCaptureObject
    capture =
      createCapture(150, 160) {
        val unloadDone = CountDownLatch(1)
        val t = Thread {
          capture.unload()
          unloadDone.countDown()
        }
        t.start()
        assertThat(unloadDone.await(5, TimeUnit.SECONDS)).isTrue()
        t.join(5000)
        File("dummy")
      }

    assertThat(capture.load(null, null)).isFalse()
    assertThat(capture.isDoneLoading).isFalse()
    assertThat(capture.isError).isFalse()
    verify(mockTraceProcessorService, never()).loadTrace(any(), any(), any())
    verify(mockTraceProcessorService, never()).unloadTrace(any())
  }

  @Test
  fun interruptedBeforeLoadFailsFastWithoutInvokingSupplierOrTpd() {
    val mockTraceProcessorService = mock<TraceProcessorService>()
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)

    var fileSupplierCalled = false
    val capture =
      createCapture(170, 180) {
        fileSupplierCalled = true
        File("dummy")
      }

    try {
      Thread.currentThread().interrupt()
      assertThat(capture.load(null, null)).isFalse()
    } finally {
      Thread.interrupted()
    }
    assertThat(fileSupplierCalled).isFalse()
    assertThat(capture.isError).isTrue()
    assertThat(capture.isDoneLoading).isTrue()
    verify(mockTraceProcessorService, never()).loadTrace(any(), any(), any())
    verify(mockTraceProcessorService, never()).unloadTrace(any())
  }

  @Test
  fun interruptedAfterLoadTraceSkipsDataLoadAndUnloadsTrace() {
    val startTimeNs: Long = 190
    val mockTraceProcessorService = mock<TraceProcessorService>()
    doAnswer {
      Thread.currentThread().interrupt()
      true
    }
      .whenever(mockTraceProcessorService)
      .loadTrace(any(), any(), any())
    ideProfilerServices.setTraceProcessorService(mockTraceProcessorService)

    val capture = createCapture(startTimeNs, 200)
    try {
      assertThat(capture.load(null, null)).isFalse()
    } finally {
      Thread.interrupted()
    }
    assertThat(capture.isError).isTrue()
    assertThat(capture.isDoneLoading).isTrue()
    verify(mockTraceProcessorService, never()).loadNativeMemoryData(any(), any(), any(), any())
    verify(mockTraceProcessorService, times(1)).unloadTrace(startTimeNs)
  }

  @Test
  @Throws(Exception::class)
  fun noContentFailsToLoad() {
    val startTimeNs: Long = 3
    val endTimeNs: Long = 8
    val info = Trace.TraceInfo.newBuilder().setFromTimestamp(startTimeNs).setToTimestamp(endTimeNs).build()
    val capture =
      NativeAllocationSampleCaptureObject(
        ProfilerClient(grpcChannel.channel),
        ProfilersTestData.SESSION_DATA,
        info,
        ideProfilerServices,
        "x86",
      ) {
        File("dummy")
      }
    assertThat(capture.load(null, null)).isFalse()
    assertThat(capture.isError).isTrue()
  }
}
