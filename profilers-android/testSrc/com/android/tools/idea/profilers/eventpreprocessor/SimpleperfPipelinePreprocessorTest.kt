/*
 * Copyright (C) 2019 The Android Open Source Project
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
package com.android.tools.idea.profilers.eventpreprocessor

import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.protobuf.ByteString
import com.android.tools.profiler.proto.Common
import com.android.tools.profiler.proto.Trace
import com.android.tools.profiler.proto.Transport
import com.android.tools.profilers.cpu.FakeTracePreProcessor
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.io.FileUtil
import org.junit.After
import org.junit.Test

class SimpleperfPipelinePreprocessorTest {
  companion object {
    const val TRACE_ID = 1234L
  }

  @After
  fun tearDown() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.clearOverride()
  }

  private val validEvent =
    Common.Event.newBuilder()
      .setTraceData(
        Trace.TraceData.newBuilder()
          .setTraceStarted(
            Trace.TraceData.TraceStarted.newBuilder()
              .setTraceInfo(
                Trace.TraceInfo.newBuilder()
                  .setTraceId(TRACE_ID)
                  .setConfiguration(
                    Trace.TraceConfiguration.newBuilder().setSimpleperfOptions(Trace.SimpleperfOptions.newBuilder().addSymbolDirs("/path"))
                  )
              )
          )
      )
      .build()

  @Test
  fun filterOnStartTraceCaptures() {
    val preprocessor = SimpleperfPipelinePreprocessor(FakeTracePreProcessor())
    val event = Common.Event.newBuilder()
    assertThat(preprocessor.shouldPreprocess(event.build())).isFalse()
    event.traceData = Trace.TraceData.getDefaultInstance()
    assertThat(preprocessor.shouldPreprocess(event.build())).isFalse()
    event.traceDataBuilder.traceStarted = Trace.TraceData.TraceStarted.getDefaultInstance()
    assertThat(preprocessor.shouldPreprocess(event.build())).isFalse()
    event.traceDataBuilder.traceStartedBuilder.traceInfo = Trace.TraceInfo.getDefaultInstance()
    assertThat(preprocessor.shouldPreprocess(event.build())).isFalse()
    event.traceDataBuilder.traceStartedBuilder.traceInfoBuilder.configuration = Trace.TraceConfiguration.getDefaultInstance()
    assertThat(preprocessor.shouldPreprocess(event.build())).isFalse()
    assertThat(preprocessor.shouldPreprocess(event.build())).isFalse()
    event.traceDataBuilder.traceStartedBuilder.traceInfoBuilder.configurationBuilder.simpleperfOptions =
      Trace.SimpleperfOptions.getDefaultInstance()
    assertThat(preprocessor.shouldPreprocess(event.build())).isTrue()
    assertThat(preprocessor.shouldPreprocess(validEvent)).isTrue()
  }

  @Test
  fun traceIdIsUsedForDataFilter() {
    val preprocessor = SimpleperfPipelinePreprocessor(FakeTracePreProcessor())
    val request = Transport.BytesRequest.newBuilder()
    assertThat(preprocessor.shouldPreprocess(request.build())).isFalse()
    request.setId(TRACE_ID.toString())
    assertThat(preprocessor.shouldPreprocess(request.build())).isFalse()
    preprocessor.preprocessEvent(validEvent)
    assertThat(preprocessor.shouldPreprocess(request.build())).isTrue()
  }

  @Test
  fun traceIsPreprocessed() {
    val fakePreprocessor = FakeTracePreProcessor()
    val pipelinePreprocessor = SimpleperfPipelinePreprocessor(fakePreprocessor)
    val data = ByteString.copyFromUtf8("DATA")
    pipelinePreprocessor.preprocessEvent(validEvent)
    pipelinePreprocessor.preprocessBytes(TRACE_ID.toString(), data)
    assertThat(fakePreprocessor.isTracePreProcessed).isTrue()
    val bytesRequest = Transport.BytesRequest.newBuilder().setId(TRACE_ID.toString()).build()
    assertThat(pipelinePreprocessor.shouldPreprocess(bytesRequest)).isFalse()
  }

  private fun traceStartEventWithMapping(mappingPath: String): Common.Event =
    Common.Event.newBuilder()
      .setTraceData(
        Trace.TraceData.newBuilder()
          .setTraceStarted(
            Trace.TraceData.TraceStarted.newBuilder()
              .setTraceInfo(
                Trace.TraceInfo.newBuilder()
                  .setTraceId(TRACE_ID)
                  .setConfiguration(
                    Trace.TraceConfiguration.newBuilder()
                      .setSimpleperfOptions(
                        Trace.SimpleperfOptions.newBuilder().addSymbolDirs("/sym/dir").addProguardMappingFiles(mappingPath)
                      )
                  )
              )
          )
      )
      .build()

  @Test
  fun proguardMappingFilesAndSymbolDirsAreForwardedToPreProcessor() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.override(true)
    val mappingFile = FileUtil.createTempFile("mapping", ".txt", true)
    val fakePreprocessor = FakeTracePreProcessor()
    val pipelinePreprocessor = SimpleperfPipelinePreprocessor(fakePreprocessor)
    pipelinePreprocessor.preprocessEvent(traceStartEventWithMapping(mappingFile.absolutePath))
    pipelinePreprocessor.preprocessBytes(TRACE_ID.toString(), ByteString.copyFromUtf8("DATA"))
    assertThat(fakePreprocessor.isTracePreProcessed).isTrue()
    assertThat(fakePreprocessor.symbolDirs).containsExactly("/sym/dir")
    assertThat(fakePreprocessor.proguardMappingFiles).containsExactly(mappingFile.absolutePath)
  }

  @Test
  fun proguardMappingFilesAreIgnoredWhenFlagDisabled() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.override(false)
    val mappingFile = FileUtil.createTempFile("mapping", ".txt", true)
    val fakePreprocessor = FakeTracePreProcessor()
    val pipelinePreprocessor = SimpleperfPipelinePreprocessor(fakePreprocessor)
    pipelinePreprocessor.preprocessEvent(traceStartEventWithMapping(mappingFile.absolutePath))
    pipelinePreprocessor.preprocessBytes(TRACE_ID.toString(), ByteString.copyFromUtf8("DATA"))
    assertThat(fakePreprocessor.isTracePreProcessed).isTrue()
    assertThat(fakePreprocessor.symbolDirs).containsExactly("/sym/dir")
    assertThat(fakePreprocessor.proguardMappingFiles).isEmpty()
  }

  @Test
  fun modifiedProguardMappingFileDuringRecordingIsSkipped() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.override(true)
    val mappingFile = FileUtil.createTempFile("mapping", ".txt", true)
    val fakePreprocessor = FakeTracePreProcessor()
    val pipelinePreprocessor = SimpleperfPipelinePreprocessor(fakePreprocessor)
    pipelinePreprocessor.preprocessEvent(traceStartEventWithMapping(mappingFile.absolutePath))

    // Simulate a rebuild overwriting mapping.txt while recording is in progress.
    mappingFile.writeText("com.example.New -> a:\n")
    assertThat(mappingFile.setLastModified(mappingFile.lastModified() + 5_000L)).isTrue()

    pipelinePreprocessor.preprocessBytes(TRACE_ID.toString(), ByteString.copyFromUtf8("DATA"))
    assertThat(fakePreprocessor.isTracePreProcessed).isTrue()
    assertThat(fakePreprocessor.symbolDirs).containsExactly("/sym/dir")
    assertThat(fakePreprocessor.proguardMappingFiles).isEmpty()
  }

  @Test
  fun deletedProguardMappingFileDuringRecordingIsSkipped() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.override(true)
    val mappingFile = FileUtil.createTempFile("mapping", ".txt", true)
    val fakePreprocessor = FakeTracePreProcessor()
    val pipelinePreprocessor = SimpleperfPipelinePreprocessor(fakePreprocessor)
    pipelinePreprocessor.preprocessEvent(traceStartEventWithMapping(mappingFile.absolutePath))

    assertThat(mappingFile.delete()).isTrue()

    pipelinePreprocessor.preprocessBytes(TRACE_ID.toString(), ByteString.copyFromUtf8("DATA"))
    assertThat(fakePreprocessor.isTracePreProcessed).isTrue()
    assertThat(fakePreprocessor.symbolDirs).containsExactly("/sym/dir")
    assertThat(fakePreprocessor.proguardMappingFiles).isEmpty()
  }
}
