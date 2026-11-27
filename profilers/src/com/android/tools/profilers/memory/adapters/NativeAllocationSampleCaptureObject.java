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
package com.android.tools.profilers.memory.adapters;

import com.android.tools.adtui.model.Range;
import com.android.tools.profiler.proto.Common;
import com.android.tools.profiler.proto.Trace;
import com.android.tools.profilers.IdeProfilerServices;
import com.android.tools.profilers.ProfilerClient;
import com.android.tools.profilers.memory.ClassGrouping;
import com.android.tools.profilers.memory.MemoryProfiler;
import com.android.tools.profilers.memory.adapters.classifiers.ClassifierSet;
import com.android.tools.profilers.memory.adapters.classifiers.HeapSet;
import com.android.tools.profilers.memory.adapters.classifiers.NativeMemoryHeapSet;
import com.android.tools.profilers.perfetto.traceprocessor.TraceProcessorService;
import java.io.File;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * This class represents a heapprofd capture. The {@link NativeAllocationSampleCaptureObject:getStartTime } represents the start of the
 * capture as well as the capture id. To load a capture the {@link NativeAllocationSampleCaptureObject:load} function must be called.
 * This call blocks the current thread and request the data from the datastore. It then caches the bytes to a temp file and uses
 * the trace processor daemon to handle converting the file to profiler objects
 */
public final class NativeAllocationSampleCaptureObject implements CaptureObject {
  private final ClassDb myClassDb;
  private final ProfilerClient myClient;
  private final Common.Session mySession;
  private final long myStartTimeNs;
  private final long myEndTimeNs;
  private final List<HeapSet> myHeapSets;
  private final NativeMemoryHeapSet myDefaultHeapSet;
  private final IdeProfilerServices myIdeProfilerServices;
  private final String myProcessAbi;

  private enum LoadState {
    IDLE,
    PREPARING,
    LOADING_TRACE,
    LOADING_DATA,
    LOADED,
    FAILED,
    UNLOADED
  }

  private final Object myStateLock = new Object();
  private LoadState myLoadState = LoadState.IDLE;
  private boolean myUnloadedDuringDataLoad = false;
  private final Trace.TraceInfo myInfo;

  @NotNull private final Supplier<File> myFileSupplier;

  public NativeAllocationSampleCaptureObject(@NotNull ProfilerClient client,
                                             @NotNull Common.Session session,
                                             @NotNull Trace.TraceInfo info,
                                             @NotNull IdeProfilerServices ideProfilerServices,
                                             @NotNull String processAbi,
                                             @NotNull Supplier<File> fileSupplier) {
    myClassDb = new ClassDb();
    myClient = client;
    mySession = session;
    myInfo = info;
    myStartTimeNs = info.getFromTimestamp();
    myEndTimeNs = info.getToTimestamp();
    myIdeProfilerServices = ideProfilerServices;
    myProcessAbi = processAbi;
    myFileSupplier = fileSupplier;

    myDefaultHeapSet = new NativeMemoryHeapSet(this);
    myHeapSets = new ArrayList<>();
    myHeapSets.add(myDefaultHeapSet);  // default
  }

  @NotNull
  @Override
  public String getName() {
    return "Recorded Native Allocations";
  }

  @NotNull
  public String getAppName() {
    return myInfo.getConfiguration().getAppName();
  }

  @Override
  public boolean isExportable() {
    return true;
  }

  @NotNull
  @Override
  public String getExportableExtension() {
    return "heapprofd";
  }

  @Override
  public void saveToFile(@NotNull OutputStream outputStream) {
    MemoryProfiler.saveHeapProfdSampleToFile(myClient, mySession, myInfo, outputStream);
  }

  @NotNull
  @Override
  public Stream<InstanceObject> getInstances() {
    assert isDoneLoading() && !isError();
    return getHeapSets().stream().map(ClassifierSet::getInstancesStream).flatMap(Function.identity());
  }

  @Override
  public long getStartTimeNs() {
    return myStartTimeNs;
  }

  @Override
  public long getEndTimeNs() {
    return myEndTimeNs;
  }

  @NotNull
  @Override
  public ClassDb getClassDatabase() {
    return myClassDb;
  }

  /**
   * Loads the native allocation trace into memory and releases the Trace Processor daemon once
   * done. Each capture object is single-use: subsequent {@code load()} calls after completion or
   * {@link #unload()} return {@code false}.
   */
  @Override
  public boolean load(@Nullable Range queryRange, @Nullable Executor queryJoiner) {
    synchronized (myStateLock) {
      if (myLoadState != LoadState.IDLE) {
        return false;
      }
      if (Thread.currentThread().isInterrupted()) {
        myLoadState = LoadState.FAILED;
        return false;
      }
      myLoadState = LoadState.PREPARING;
    }

    long traceId = myStartTimeNs;
    TraceProcessorService service = null;
    boolean traceLoadAttempted = false;
    try {
      service = myIdeProfilerServices.getTraceProcessorService();
      File trace = myFileSupplier.get();
      if (trace == null || trace.getPath().isEmpty() || Thread.currentThread().isInterrupted()) {
        markLoadFailedIfActive();
        return false;
      }
      synchronized (myStateLock) {
        if (myLoadState != LoadState.PREPARING) {
          return false;
        }
        myLoadState = LoadState.LOADING_TRACE;
        traceLoadAttempted = true;
      }

      if (!service.loadTrace(traceId, trace.getAbsoluteFile(), myIdeProfilerServices)) {
        markLoadFailedIfActive();
        return false;
      }
      synchronized (myStateLock) {
        if (myLoadState != LoadState.LOADING_TRACE) {
          return false;
        }
        if (Thread.currentThread().isInterrupted()) {
          myLoadState = LoadState.FAILED;
          return false;
        }
        myLoadState = LoadState.LOADING_DATA;
      }

      service.loadNativeMemoryData(traceId, myProcessAbi, myDefaultHeapSet, myIdeProfilerServices);
      synchronized (myStateLock) {
        if (myLoadState != LoadState.LOADING_DATA) {
          return false;
        }
        myLoadState = LoadState.LOADED;
        return true;
      }
    }
    catch (RuntimeException e) {
      if (markLoadFailedIfActive() == LoadState.UNLOADED) {
        return false;
      }
      throw e;
    }
    finally {
      boolean shouldUnloadTrace;
      synchronized (myStateLock) {
        if (isActiveLoadState(myLoadState)) {
          myLoadState = LoadState.FAILED;
        }
        // Unload if loadTrace() was attempted, unless unload() already ran during LOADING_DATA
        // (after loadTrace() registered traceId and unload() already called unloadTrace()),
        // skipping a redundant unloadTrace() in that case.
        shouldUnloadTrace = traceLoadAttempted && service != null && !myUnloadedDuringDataLoad;
      }
      if (shouldUnloadTrace) {
        // All native allocation data is eagerly copied into myDefaultHeapSet above, so the
        // daemon is no longer needed once loading finishes (or fails).
        service.unloadTrace(traceId);
      }
    }
  }

  private static boolean isActiveLoadState(LoadState state) {
    return state == LoadState.PREPARING || state == LoadState.LOADING_TRACE || state == LoadState.LOADING_DATA;
  }

  private LoadState markLoadFailedIfActive() {
    synchronized (myStateLock) {
      LoadState previous = myLoadState;
      if (isActiveLoadState(previous)) {
        myLoadState = LoadState.FAILED;
      }
      return previous;
    }
  }

  @Override
  public boolean isDoneLoading() {
    synchronized (myStateLock) {
      return myLoadState == LoadState.LOADED || myLoadState == LoadState.FAILED;
    }
  }

  @Override
  public boolean isError() {
    synchronized (myStateLock) {
      return myLoadState == LoadState.FAILED;
    }
  }

  @Override
  public void unload() {
    boolean shouldUnloadTrace;
    synchronized (myStateLock) {
      shouldUnloadTrace = (myLoadState == LoadState.LOADING_TRACE || myLoadState == LoadState.LOADING_DATA);
      if (myLoadState == LoadState.LOADING_DATA) {
        myUnloadedDuringDataLoad = true;
      }
      myLoadState = LoadState.UNLOADED;
    }
    if (shouldUnloadTrace) {
      myIdeProfilerServices.getTraceProcessorService().unloadTrace(myStartTimeNs);
    }
  }

  @Override
  @NotNull
  public List<ClassifierAttribute> getClassifierAttributes() {
    return Arrays
      .asList(ClassifierAttribute.LABEL, ClassifierAttribute.MODULE, ClassifierAttribute.ALLOCATIONS, ClassifierAttribute.DEALLOCATIONS,
              ClassifierAttribute.ALLOCATIONS_SIZE, ClassifierAttribute.DEALLOCATIONS_SIZE, ClassifierAttribute.TOTAL_COUNT,
              ClassifierAttribute.REMAINING_SIZE);
  }

  @NotNull
  @Override
  public List<CaptureObject.InstanceAttribute> getInstanceAttributes() {
    return Arrays.asList(CaptureObject.InstanceAttribute.LABEL, InstanceAttribute.NATIVE_SIZE);
  }

  @NotNull
  @Override
  public Collection<HeapSet> getHeapSets() {
    return myHeapSets;
  }

  @Override
  @Nullable
  public HeapSet getHeapSet(int heapId) {
    assert heapId == DEFAULT_HEAP_ID;
    return myHeapSets.get(heapId);
  }

  @Override
  public boolean isGroupingSupported(ClassGrouping grouping) {
    switch (grouping) {
      case NATIVE_ARRANGE_BY_ALLOCATION_METHOD:
      case NATIVE_ARRANGE_BY_CALLSTACK:
        return true;
      case ARRANGE_BY_CLASS:
      case ARRANGE_BY_PACKAGE:
      case ARRANGE_BY_CALLSTACK:
      default:
        return false;
    }
  }
}
