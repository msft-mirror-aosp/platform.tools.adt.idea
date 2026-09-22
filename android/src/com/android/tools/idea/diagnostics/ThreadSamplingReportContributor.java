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
package com.android.tools.idea.diagnostics;

import static com.intellij.diagnostic.ThreadDumper.isEDT;

import com.android.annotations.concurrency.GuardedBy;
import com.android.tools.idea.diagnostics.freeze.FreezeSignatureCalculator;
import com.android.tools.idea.diagnostics.freeze.FreezeSnapshotAnalyzer;
import com.android.tools.idea.diagnostics.freeze.ThreadCallTreeSorter;
import com.android.tools.idea.diagnostics.report.FreezeReport;
import com.android.tools.idea.diagnostics.util.FrameInfo;
import com.android.tools.idea.diagnostics.util.ThreadCallTree;
import com.google.common.collect.HashMultiset;
import com.google.common.collect.LinkedHashMultiset;
import com.google.common.collect.Multiset;
import com.google.common.collect.Multisets;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.intellij.diagnostic.ThreadDump;
import com.intellij.diagnostic.ThreadDumper;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.ide.plugins.PluginUtil;
import com.intellij.util.containers.ContainerUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class ThreadSamplingReportContributor implements DiagnosticReportContributor {
  private static final Logger LOG = Logger.getInstance("#com.android.tools.idea.diagnostics.ThreadSamplingReportContributor");
  private static final int MAX_REPORT_LENGTH_BYTES = 200_000;
  public static final int DEBUGDATA_MAX_LIST_ENTRIES = 1_000;
  private static final String NON_PLUGIN_FREEZE = "__NON_PLUGIN_FREEZE__";

  private static final Pattern STACK_TRACE_PATTERN =
    Pattern.compile("at (\\S+)\\.(\\S+)\\(([^:]+):(\\d+)\\)");

  private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1, new ThreadFactoryBuilder().setNameFormat("ThreadSamplingReportContributor-%d").build());
  private final ThreadMXBean myThreadMXBean = ManagementFactory.getThreadMXBean();
  private final Object LOCK = new Object();
  private final Object DEBUGDATA_LOCK = new Object();
  @GuardedBy("mySampledStacks")
  private final List<ThreadInfo[]> mySampledStacks = new ArrayList<>();
  @GuardedBy("LOCK")
  private ScheduledFuture<?> myFutureSampling;
  @GuardedBy("LOCK")
  private ScheduledFuture<?> myFutureFinishSampling;

  private String myAwtStack = "";
  private String myReport = "";
  private String myMainFreezeReasonPluginName = null;
  private String myFreezeReasonPluginsOrdered = null;
  private String mySignature = null;
  private String debugReport = "";

  private DiagnosticReportConfiguration myConfiguration;

  private long collectionStartTimeNs;
  private long collectionStopTimeNs;

  @GuardedBy("DEBUGDATA_LOCK")
  private final IntList samplingOffsetsMs = new IntArrayList();
  @GuardedBy("DEBUGDATA_LOCK")
  private final IntList samplingTimeMs = new IntArrayList();

  private long timeElapsedBeforeCollectionStartedMs = 0;

  @Override
  public void setup(DiagnosticReportConfiguration configuration) {
    myConfiguration = configuration;
  }

  @Override
  public void startCollection(long timeElapsedSoFarMs) {
    timeElapsedBeforeCollectionStartedMs = timeElapsedSoFarMs;
    collectionStartTimeNs = System.nanoTime();
    DiagnosticReportConfiguration configuration = myConfiguration;
    synchronized (LOCK) {
      myFutureSampling = scheduler.scheduleWithFixedDelay(
        this::sampleThreads, 0, configuration.getIntervalMs(), TimeUnit.MILLISECONDS);

      final long samplingTimeMs = configuration.getMaxSamplingTimeMs();
      if (samplingTimeMs > 0) {
        myFutureFinishSampling = scheduler.schedule(this::stop, samplingTimeMs, TimeUnit.MILLISECONDS);
      }
    }
  }

  @Override
  public void stopCollection(long totalDurationMs) {
    collectionStopTimeNs = System.nanoTime();
    stop();
    prepareReport(totalDurationMs);
  }

  @Override
  public String getReport() {
    return myReport;
  }

  @Override
  public void generateReport(BiConsumer<String, String> saveReportCallback) {
    saveReportCallback.accept("hotPathStackTrace", getAWTStack());
    saveReportCallback.accept("profileDiagnostics", getReport());
    if (myMainFreezeReasonPluginName != null) {
      saveReportCallback.accept("plugin.name", myMainFreezeReasonPluginName);
    }
    if (myFreezeReasonPluginsOrdered != null) {
      saveReportCallback.accept("plugin.names.ordered", myFreezeReasonPluginsOrdered);
    }
    if (mySignature != null) {
      saveReportCallback.accept(FreezeReport.KEY_SIGNATURE, mySignature);
    }

    if (!debugReport.isEmpty()) {
      saveReportCallback.accept("freezeReportDebugInfo", debugReport);
    }
  }

  private void stop() {
    synchronized (LOCK) {
      if (myFutureFinishSampling != null) {
        myFutureFinishSampling.cancel(false);
        myFutureFinishSampling = null;
      }
      if (myFutureSampling != null) {
        myFutureSampling.cancel(false);
        myFutureSampling = null;
      }
    }
  }

  private void sampleThreads() {
    long sampleThreadsStart = System.nanoTime();
    try {
      final ThreadInfo[] allThreads = myThreadMXBean.dumpAllThreads(false, false);
      synchronized (mySampledStacks) {
        mySampledStacks.add(allThreads);
      }
    }
    catch (Exception ignored) {
    }
    long sampleThreadsEnd = System.nanoTime();
    synchronized (DEBUGDATA_LOCK) {
      samplingOffsetsMs.add((int)TimeUnit.NANOSECONDS.toMillis(sampleThreadsStart - collectionStartTimeNs));
      samplingTimeMs.add((int)TimeUnit.NANOSECONDS.toMillis(sampleThreadsEnd - sampleThreadsStart));
    }
  }

  /** The plugin and the thread that caused the freeze in a snapshot of all threads, if they are known. */
  private record SnapshotAnalysis(@Nullable PluginId freezeReasonPluginId, @Nullable ThreadInfo freezeCauseThread) {}

  @SuppressWarnings("UnstableApiUsage")
  @NotNull
  private static SnapshotAnalysis analyzeSnapshot(ThreadInfo[] allThreads) {
    ThreadDumper.sort(allThreads);
    StringWriter writer = new StringWriter();
    StackTraceElement[] edtStack = dumpThreadInfos(allThreads, writer);
    List<ThreadInfo> dumpedThreads = Arrays.stream(allThreads).filter(Objects::nonNull).collect(Collectors.toList());

    FreezeSnapshotAnalyzer.Result result =
      FreezeSnapshotAnalyzer.analyze(new ThreadDump(writer.toString(), edtStack, allThreads).getRawDump(), dumpedThreads.size());
    List<PluginId> pluginIds =
      ContainerUtil.mapNotNull(result.getFreezeCausingThreadStacks(), ThreadSamplingReportContributor::analyzeFreezeCausingPlugin);

    PluginId freezeReasonPluginId = pluginIds.stream()
      .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()))
      .entrySet().stream()
      .max(Map.Entry.comparingByValue())
      .map(Map.Entry::getKey)
      .orElse(null);
    Integer causeThreadIndex = result.getCauseThreadIndex();
    ThreadInfo freezeCauseThread = causeThreadIndex != null ? dumpedThreads.get(causeThreadIndex) : null;
    return new SnapshotAnalysis(freezeReasonPluginId, freezeCauseThread);
  }

  @Nullable
  private static StackTraceElement parseStackTraceElement(@Nullable String stackTrace) {
    if (stackTrace == null) {
      return null;
    }

    Matcher matcher = STACK_TRACE_PATTERN.matcher(stackTrace.trim());

    if (matcher.find()) {
      String className = matcher.group(1);
      String methodName = matcher.group(2);
      String fileName = matcher.group(3);
      int lineNumber = Integer.parseInt(matcher.group(4));

      return new StackTraceElement(className, methodName, fileName, lineNumber);
    }

    return null;
  }

  /**
   * Reimplementation of PluginFreezeWatcher.analyzeFreezeCausingPlugin
   */
  @SuppressWarnings("UnstableApiUsage")
  @Nullable
  private static PluginId analyzeFreezeCausingPlugin(@NotNull String threadStackTrace) {
    String[] stackTraceLines = threadStackTrace.split("\\n");
    StackTraceElement[] stackTraceElements = Arrays.stream(stackTraceLines)
      .map(ThreadSamplingReportContributor::parseStackTraceElement)
      .filter(Objects::nonNull)
      .toArray(StackTraceElement[]::new);

    Throwable throwable = new Throwable();
    throwable.setStackTrace(stackTraceElements);
    return PluginUtil.getInstance().findPluginId(throwable);
  }

  /**
   * Reimplementation of {@link ThreadDumper#dumpThreadInfos} because it is a private method.
   * And the similar {@link ThreadDumper#getThreadDumpInfo(ThreadInfo[], boolean)} will do the coroutine dump as well, that we don't need in
   * this case and it will generate the unnecessary overhead.
   */
  @SuppressWarnings("UnstableApiUsage")
  private static StackTraceElement [] dumpThreadInfos(ThreadInfo @NotNull [] threadInfo, @NotNull Writer f) {
    StackTraceElement[] edtStack = null;
    for (ThreadInfo info : threadInfo) {
      if (info != null) {
        String name = info.getThreadName();
        StackTraceElement[] stackTrace = info.getStackTrace();
        if (edtStack == null && isEDT(name)) {
          edtStack = stackTrace;
        }
        ThreadDumper.dumpThreadInfo(info, f);
      }
    }
    return edtStack;
  }

  public String getAWTStack() {
    return myAwtStack;
  }

  private void prepareReport(long totalFreezeDurationMs) {
    final TruncatingStringBuilder sb = new TruncatingStringBuilder(MAX_REPORT_LENGTH_BYTES, "\n...report truncated...");
    final Map<Long, ThreadCallTree> threadMap = new HashMap<>();
    long intervalMs = myConfiguration.getIntervalMs();
    long sampleCount;
    Multiset<String> freezeReasonPluginNames = HashMultiset.create();
    // Ordered by insertion, so that ties go to the thread that caused the freeze first.
    Multiset<Long> freezeCauseThreadIds = LinkedHashMultiset.create();
    // Call trees of the threads that caused the freeze, built only from the samples in which they caused it.
    Map<Long, ThreadCallTree> freezeCauseCallTrees = new HashMap<>();
    synchronized (mySampledStacks) {
      sampleCount = mySampledStacks.size();
      LOG.info("Collected " + sampleCount + " samples");
      for (ThreadInfo[] sampledThreads : mySampledStacks) {
        SnapshotAnalysis snapshotAnalysis = analyzeSnapshot(sampledThreads.clone());
        PluginId freezeReasonPluginId = snapshotAnalysis.freezeReasonPluginId();
        if (freezeReasonPluginId == null) {
          freezeReasonPluginNames.add(NON_PLUGIN_FREEZE);
        }
        else {
          freezeReasonPluginNames.add(freezeReasonPluginId.toString());
        }
        ThreadInfo freezeCauseThread = snapshotAnalysis.freezeCauseThread();
        if (freezeCauseThread != null) {
          freezeCauseThreadIds.add(freezeCauseThread.getThreadId());
          freezeCauseCallTrees
            .computeIfAbsent(freezeCauseThread.getThreadId(), threadId -> new ThreadCallTree(threadId, freezeCauseThread.getThreadName()))
            .addThreadInfo(freezeCauseThread, intervalMs);
        }
        for (ThreadInfo ti : sampledThreads) {
          ThreadCallTree callTree = threadMap.get(ti.getThreadId());
          if (callTree == null) {
            callTree = new ThreadCallTree(ti.getThreadId(), ti.getThreadName());
            threadMap.put(ti.getThreadId(), callTree);
          }
          callTree.addThreadInfo(ti, intervalMs);
        }
      }
    }

    // First, include hot path stack (for AWT thread) in the report.
    final ThreadCallTree awtThread = getAwtThread(threadMap.values());

    myAwtStack = createHotPathStackTrace(awtThread, totalFreezeDurationMs);

    final List<ThreadCallTree> sortedCallTrees = new ThreadCallTreeSorter(threadMap.values()).sort();

    for (ThreadCallTree callTree : sortedCallTrees) {
      sb.append(callTree.getReportString(myConfiguration.getFrameTimeIgnoreThresholdMs()));
      sb.append("\n"); // empty line between threads
    }

    myReport = sb.toString();
    mySignature = calculateSignature(threadMap, awtThread, freezeCauseThreadIds, freezeCauseCallTrees);

    // Find the most common plugin name across all freeze samples.
    // If the majority of samples were not caused by a plugin - don't report it.
    freezeReasonPluginNames.entrySet().stream()
      .max(Comparator.comparingInt(Multiset.Entry::getCount))
      .ifPresent(entry -> {
        if (!NON_PLUGIN_FREEZE.equals(entry.getElement())) {
          myMainFreezeReasonPluginName = entry.getElement();
        }
      });

    myFreezeReasonPluginsOrdered = Multisets.copyHighestCountFirst(freezeReasonPluginNames).entrySet().stream()
      .map(entry -> entry.getElement() + ":" + entry.getCount())
      .collect(Collectors.joining(", "));

    // Setup debug data
    long captureTimeMs = totalFreezeDurationMs - timeElapsedBeforeCollectionStartedMs;
    long timeInAwtThreadMs = awtThread != null ? awtThread.getRootFrame().getTimeSpent() : 0;

    // Add debug data for freezes with at least 5 seconds of capture time and missing at least half of samples fromh that period
    if (captureTimeMs >= 5_000 && timeInAwtThreadMs < captureTimeMs/2) {
      StringBuilder debugSb = new StringBuilder();
      debugSb.append("timeElapsedBeforeCollectionStartedMs=" + timeElapsedBeforeCollectionStartedMs +"\n");
      debugSb.append("collectionTimeMs=" + TimeUnit.NANOSECONDS.toMillis(collectionStopTimeNs - collectionStartTimeNs) +"\n");
      synchronized (DEBUGDATA_LOCK) {
        debugSb.append("sampleCount=" + sampleCount + "\n");

        // No more than first 1000 entries
        debugSb.append("samplingOffsetsMs=" + limitList(samplingOffsetsMs, DEBUGDATA_MAX_LIST_ENTRIES) + "\n");
        debugSb.append("samplingTimeMs=" + limitList(samplingTimeMs, DEBUGDATA_MAX_LIST_ENTRIES) + "\n");
      }
      debugReport = debugSb.toString();
    }
  }

  @NotNull
  private static IntList limitList(@NotNull IntList list, int limit) {
    if (list.size() < limit)
      return list;
    else
      return list.subList(0, limit);
  }

  /**
   * Returns the signature of the freeze, calculated from the thread that caused the freeze in the most samples, with its call tree in
   * those samples. The whole call tree of the EDT is used instead if the EDT caused the freeze or the thread is unknown, like on the freeze
   * triage dashboard. Returns {@code null} if no thread was sampled or the signature can't be calculated.
   */
  @Nullable
  private String calculateSignature(@NotNull Map<Long, ThreadCallTree> threadMap,
                                    @Nullable ThreadCallTree awtThread,
                                    @NotNull Multiset<Long> freezeCauseThreadIds,
                                    @NotNull Map<Long, ThreadCallTree> freezeCauseCallTrees) {
    if (threadMap.isEmpty()) {
      return null;
    }
    Long blamedThreadId = Multisets.copyHighestCountFirst(freezeCauseThreadIds).elementSet().stream().findFirst().orElse(null);
    if (blamedThreadId != null && threadMap.get(blamedThreadId) == awtThread) {
      blamedThreadId = null;
    }
    ThreadCallTree blamedThread = blamedThreadId != null ? freezeCauseCallTrees.get(blamedThreadId) : null;

    // Only the EDT and the blamed thread are needed, and unlike myReport, this profile is never truncated.
    long frameTimeIgnoreThresholdMs = myConfiguration.getFrameTimeIgnoreThresholdMs();
    StringBuilder profile = new StringBuilder();
    if (awtThread != null) {
      profile.append(awtThread.getReportString(frameTimeIgnoreThresholdMs)).append('\n');
    }
    if (blamedThread != null) {
      profile.append(blamedThread.getReportString(frameTimeIgnoreThresholdMs)).append('\n');
    }
    try {
      return FreezeSignatureCalculator.analyzeProfile(profile.toString(), blamedThreadId);
    }
    catch (RuntimeException e) {
      if (e instanceof ControlFlowException) {
        throw e;
      }
      LOG.warn("Failed to calculate the freeze signature", e);
      return null;
    }
  }

  @NotNull
  private String createHotPathStackTrace(@Nullable ThreadCallTree thread, long totalFreezeDurationMs) {
    final StringBuilder sb = new StringBuilder();
    final String threadName = thread != null ? thread.getThreadName() : "MissingAWTThread";
    sb.append("\"").append(threadName).append("\" tid=0x0 runnable\n")
      .append("     java.lang.Thread.State: RUNNABLE\n")
      .append("     Frozen for ")
      .append(TimeUnit.MILLISECONDS.toSeconds(totalFreezeDurationMs))
      .append("secs\n");

    // Special case if there was no AWT thread or it didn't collect any frames.
    FrameInfo frame = thread != null ? thread.getRootFrame() : null;
    if (frame == null) {
      sb.append("\tat ")
        .append(ThreadSamplingReportContributor.class.getName())
        .append(".missingEdtStack(Unknown source)\n");
    }

    // Collect frames to output them in reverse order
    ArrayList<FrameInfo> frames = new ArrayList<>();
    while (frame != null) {
      if (frame.getStackTraceElement() != null) {
        frames.add(frame);
      }
      frame = frame.getHottestSubframe();
      if (frame != null && frame.getTimeSpent() < myConfiguration.getFrameTimeIgnoreThresholdMs()) {
        // Don't include frames below threshold
        break;
      }
    }
    Collections.reverse(frames);

    for (FrameInfo f : frames) {
      sb.append("\tat ");
      f.appendStackTraceForCurrentFrame(sb);
      sb.append('\n');
    }
    return sb.toString();
  }

  @Nullable
  private static ThreadCallTree getAwtThread(@NotNull Collection<ThreadCallTree> threadMap) {
    return threadMap.stream().filter(ThreadCallTree::isAwtThread).findFirst().orElse(null);
  }
}
