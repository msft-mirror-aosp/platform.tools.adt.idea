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
package com.android.tools.idea.profilers.eventpreprocessor;

import com.android.tools.idea.flags.StudioFlags;
import com.android.tools.idea.profilers.MappingFilesLocator;
import com.android.tools.idea.protobuf.ByteString;
import com.android.tools.idea.transport.TransportBytesPreprocessor;
import com.android.tools.idea.transport.TransportEventPreprocessor;
import com.android.tools.profiler.proto.Common;
import com.android.tools.profiler.proto.Trace;
import com.android.tools.profiler.proto.Transport;
import com.android.tools.profilers.cpu.TracePreProcessor;
import com.android.tools.profilers.cpu.config.ProfilingConfiguration.TraceType;
import com.intellij.openapi.diagnostic.Logger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jetbrains.annotations.NotNull;

/**
 * Class to preprocess simple perf traces before they are inserted into the datastore.
 */
public class SimpleperfPipelinePreprocessor implements TransportEventPreprocessor, TransportBytesPreprocessor {

  private static final class TraceOptions {
    final Trace.SimpleperfOptions simpleperfOptions;
    final Map<String, Long> mappingFileLastModifiedMillis;

    TraceOptions(@NotNull Trace.SimpleperfOptions simpleperfOptions, @NotNull Map<String, Long> mappingFileLastModifiedMillis) {
      this.simpleperfOptions = simpleperfOptions;
      this.mappingFileLastModifiedMillis = Map.copyOf(mappingFileLastModifiedMillis);
    }
  }

  // Written by preprocessEvent and read/removed by shouldPreprocess/preprocessBytes on different threads.
  private final Map<String, TraceOptions> myTraceIdsToOptions = new ConcurrentHashMap<>();
  private final TracePreProcessor myPreProcessor;

  public SimpleperfPipelinePreprocessor(@NotNull TracePreProcessor preProcessor) {
    myPreProcessor = preProcessor;
  }

  private static Logger getLogger() {
    return Logger.getInstance(SimpleperfPipelinePreprocessor.class);
  }

  /**
   * Only run the preprocessor on CpuTraceEvents that are of type simple perf.
   */
  @Override
  public boolean shouldPreprocess(Common.Event event) {
    return event.hasTraceData() &&
           event.getTraceData().hasTraceStarted() &&
           TraceType.from(event.getTraceData().getTraceStarted().getTraceInfo().getConfiguration()) ==
           TraceType.SIMPLEPERF;
  }

  /**
   * Stores the trace options and mapping file timestamps keyed by trace id so {@link #preprocessBytes} can preprocess the trace bytes
   * and skip any mapping files modified or deleted during the recording.
   */
  @Override
  @NotNull
  public Iterable<Common.Event> preprocessEvent(Common.Event event) {
    Trace.TraceConfiguration config = event.getTraceData().getTraceStarted().getTraceInfo().getConfiguration();
    if (config.hasSimpleperfOptions()) {
      Trace.SimpleperfOptions options = config.getSimpleperfOptions();
      Map<String, Long> mappingMtimes = new HashMap<>();
      if (StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.get()) {
        for (String path : options.getProguardMappingFilesList()) {
          Long mtime = MappingFilesLocator.getLastModifiedMillis(path);
          if (mtime != null) {
            mappingMtimes.put(path, mtime);
          }
        }
      }
      myTraceIdsToOptions.putIfAbsent(String.valueOf(event.getTraceData().getTraceStarted().getTraceInfo().getTraceId()),
                                      new TraceOptions(options, mappingMtimes));
    }
    return Collections.emptyList();
  }

  @Override
  public boolean shouldPreprocess(Transport.BytesRequest request) {
    return myTraceIdsToOptions.containsKey(request.getId());
  }

  @Override
  @NotNull
  public ByteString preprocessBytes(String id, ByteString data) {
    TraceOptions traceOptions = myTraceIdsToOptions.remove(id);
    assert traceOptions != null; // Was "preprocessEvent / shouldPreprocess" called before calling this?
    List<String> validMappingFiles = new ArrayList<>();
    if (StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.get()) {
      for (String path : traceOptions.simpleperfOptions.getProguardMappingFilesList()) {
        Long recordedMtime = traceOptions.mappingFileLastModifiedMillis.get(path);
        Long currentMtime = MappingFilesLocator.getLastModifiedMillis(path);
        if (recordedMtime != null && recordedMtime.equals(currentMtime)) {
          validMappingFiles.add(path);
        }
        else {
          getLogger().info("Skipping R8 mapping file that was modified or missing during recording: " + path);
        }
      }
    }
    return myPreProcessor.preProcessTrace(data, traceOptions.simpleperfOptions.getSymbolDirsList(), validMappingFiles);
  }
}
