/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.asdriver.tests;

import com.android.annotations.Nullable;
import com.android.tools.asdriver.proto.ASDriver;
import com.android.tools.asdriver.tests.base.Ide;
import com.android.tools.idea.io.grpc.StatusRuntimeException;
import com.android.tools.perflogger.Benchmark;
import com.android.tools.testlib.TestLogger;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.SystemInfo;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AndroidStudio extends Ide {

  private static final String INDEXING_FINISHED_REGEX = ".*Unindexed files update took ([^;]*);.*";

  /** How long {@link #close()} waits for the descendants of Studio that it killed to exit. */
  private static final long KILLED_PROCESSES_EXIT_TIMEOUT_SECONDS = 10;

  /** How long {@link #waitForIndex()} keeps reading idea.log on a relaunch for an indexing pass whose line may not be written yet. */
  private static final long RELAUNCH_INDEXING_LOG_TIMEOUT_SECONDS = 2;

  private final AndroidStudioInstallation install;

  /** Size of idea.log when this Studio instance was launched. It is non-zero when the installation has been launched before. */
  private final long ideaLogLaunchOffset;

  private final String PAST_DEADLINE = "Studio quitting thread is still alive at deadline in quit().";

  private Benchmark benchmark = null;

  public AndroidStudio(AndroidStudioInstallation install, ProcessHandle process, int port) {
    super(process, port);
    this.install = install;
    this.ideaLogLaunchOffset = install.getIdeaLogLaunchOffset();
  }

  @Override
  public void close() throws Exception {
    Set<ProcessHandle> descendants = new LinkedHashSet<>();
    if (process != null) {
      collectDescendants(process, descendants);
    }
    try {
      createVideos();
      quitAndWaitForShutdown();
    } finally {
      if (process != null) {
        List<ProcessHandle> previous = new ArrayList<>(descendants);
        collectDescendants(process, descendants);
        for (ProcessHandle existing : previous) {
          collectDescendants(existing, descendants);
        }
        Set<Long> ancestors = currentProcessAncestors();
        // Kill all the descendants before waiting for any of them, so that a slow one does not delay killing the others.
        List<ProcessHandle> killed = new ArrayList<>();
        descendants.forEach(d -> {
          String cmd = d.info().command().orElse("").toLowerCase();
          if (!ancestors.contains(d.pid()) && !cmd.contains("restarter") && !cmd.contains("studio")) {
            d.destroyForcibly();
            killed.add(d);
          }
        });
        waitForKilledProcesses(killed);
        process.destroyForcibly();
        waitForProcess();
      }
    }
  }

  /**
   * Recursively adds live descendants of a still-alive {@code root} via {@link ProcessHandle#children()}.
   * Avoids {@link ProcessHandle#descendants()}, whose OpenJDK implementation falls back to {@code ppStart = 0} once
   * {@code root} exits and can match unrelated older Windows processes whose dead parent PID was reused by {@code root}.
   */
  static void collectDescendants(ProcessHandle root, Set<ProcessHandle> out) {
    if (!root.isAlive()) {
      return;
    }
    for (ProcessHandle child : root.children().toList()) {
      if (child.isAlive() && out.add(child)) {
        collectDescendants(child, out);
      }
    }
  }

  private static Set<Long> currentProcessAncestors() {
    Set<Long> pids = new HashSet<>();
    for (ProcessHandle handle = ProcessHandle.current(); handle != null; handle = handle.parent().orElse(null)) {
      if (!pids.add(handle.pid())) {
        break;
      }
    }
    return pids;
  }

  /** Waits for the given processes, which have already been killed, to exit. The timeout applies to all of them together. */
  private static void waitForKilledProcesses(List<ProcessHandle> killed) {
    CompletableFuture<?>[] exits = killed.stream().map(ProcessHandle::onExit).toArray(CompletableFuture<?>[]::new);
    try {
      CompletableFuture.allOf(exits).get(KILLED_PROCESSES_EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
    catch (InterruptedException e) {
      // Stop waiting and leave the interrupt for the caller to handle.
      Thread.currentThread().interrupt();
    }
    catch (ExecutionException | TimeoutException e) {
      List<Long> alive = killed.stream().filter(ProcessHandle::isAlive).map(ProcessHandle::pid).toList();
      TestLogger.log("Failed to wait for the killed processes to exit: %s. Still alive: %s", e, alive);
    }
  }

  public void addBenchmark(Benchmark benchmark){
    this.benchmark = benchmark;
  }

  /**
   * @param force true to kill Studio right away, false to gracefully exit. Note that killing Studio will not allow it to run
   *              cleanup processes, such as stopping Gradle, which would let Gradle to continue writing to the filesystem.
   */
  public void quit(boolean force) {
    ASDriver.QuitRequest rq = ASDriver.QuitRequest.newBuilder().setForce(force).build();

    // gRPC may not return from the call when Studio shuts down. So we need to place a timer on the shutdown and check the state
    // of shutdown using alternative methods in case the gRPC call doesn't return by the deadline.
    Ref<Throwable> throwableRef = new Ref<>(null);
    Thread thread = new Thread(() -> {
      try {
        ASDriver.QuitResponse ignore = ide.quit(rq);
      }
      catch (StatusRuntimeException ignored) {
        // This is normally what gRPC will throw when the other end disconnects.
      }
      catch (Throwable t) {
        throwableRef.set(t);
      }
    }, "gRPC Studio Shutdown");
    thread.start();

    try {
      thread.join(TimeUnit.SECONDS.toMillis(30));
      if (thread.isAlive()) {
        throw new RuntimeException(PAST_DEADLINE);
      }
      Throwable t = throwableRef.get();
      if (t != null) {
        TestLogger.log("Studio quitting has thrown an error: %s", t.getMessage());
        throw new RuntimeException(t);
      }
    }
    catch (InterruptedException e) {
      thread.interrupt();
      Thread.currentThread().interrupt();
      TestLogger.log("Quitting Studio was interrupted.");
      throw new RuntimeException("Quitting Studio was interrupted.", e);
    }
  }

  /**
   * Works around b/253431062 and b/256687010, which occur on Windows when Android Studio tries to
   * initialize a class despite already being in the shutdown process. The specific failure is:
   * "Sorry but parent [...] has already been disposed [...] so the child [...] will never be
   * disposed".
   *
   * We hit this specifically when a test only needs to verify that Android Studio started
   * correctly, which means we close Android Studio so quickly that we didn't give initialization
   * time to finish.
   *
   * This is not intended to be a permanent solution. However, at least the impact is minimal;
   * we end up waiting ~5 extra seconds for initialization to complete before quitting.
   */
  private void waitToWorkAroundWindowsIssue() throws InterruptedException {
    if (!SystemInfo.isWindows) {
      return;
    }

    Duration elapsedTime = Duration.between(creationTime, Instant.now());
    Duration minimumTimeToStayOpen = Duration.ofSeconds(10);
    if (elapsedTime.compareTo(minimumTimeToStayOpen) < 0) {
      long msToWait = Math.max(Duration.ofSeconds(1).toMillis(), minimumTimeToStayOpen.toMillis() - elapsedTime.toMillis());
      System.out.printf("This AndroidStudio instance was only created %dms ago, so waiting for %dms until quitting.%n", elapsedTime.toMillis(), msToWait);
      Thread.sleep(msToWait);
      System.out.println("Done waiting");
    }
  }

  /**
   * Quit Studio such that Gradle and other Studio-owned processes are properly disposed of.
   */
  private void quitAndWaitForShutdown() throws IOException, InterruptedException {
    TestLogger.log("Quitting Studio...");
    waitToWorkAroundWindowsIssue();
    try {
      quit(false);
      try {
        install.getIdeaLog().waitForMatchingLine(".*PersistentFSImpl - VFS (dispose|disconnect) completed.*", 30, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        // Sometimes, it just doesn't print the shutdown.
        TestLogger.log("VFS dispose did not occur/complete during shutdown.");
      }
    }
    catch (Throwable t) {
      if (t.getMessage() == PAST_DEADLINE) {
        try {
          install.getStdout().waitForMatchingLine(".*Exiting Studio.", 10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          TestLogger.log("Timed out waiting for 'Exiting Studio.'. Proceeding to forcefully kill processes.");
        }
        return;
      }
      throw t;
    }
  }

  public void executeAction(String action) {
    executeAction(action, DataContextSource.DEFAULT, false, Map.of());
  }

  public void executeAction(String action, DataContextSource dataContextSource) {
    executeAction(action, dataContextSource, false, Map.of());
  }

  public void executeActionWhenSmart(String action) {
    executeAction(action, DataContextSource.DEFAULT, true, Map.of());
  }

  public void executeAction(String action, DataContextSource dataContextSource, Boolean whenSmart, Map<String,String> extraActionData) {
    ASDriver.ExecuteActionRequest rq =
      ASDriver.ExecuteActionRequest.newBuilder()
        .setActionId(action)
        .setDataContextSource(dataContextSource.dataContextSource)
        .putAllExtraData(extraActionData)
        .setRunWhenSmart(whenSmart)
        .build();
    ASDriver.ExecuteActionResponse response;
    response = ide.executeAction(rq);

    switch (response.getResult()) {
      case OK -> {
      }
      case ACTION_NOT_FOUND -> throw new NoSuchElementException(String.format("No action found by this ID: %s", action));
      case ERROR -> throw new IllegalStateException(String.format("Failed to execute action: %s. %s",
                                                                  action, formatErrorMessage(response.getErrorMessage())));
      default -> throw new IllegalStateException(String.format("Unhandled response: %s", response.getResult()));
    }
  }

  public void waitForIndex() throws IOException, InterruptedException {
    benchmarkLog("calling_waitForIndex");
    TestLogger.log("Waiting for indexing to complete");
    ASDriver.WaitForIndexRequest rq = ASDriver.WaitForIndexRequest.newBuilder().build();
    ASDriver.WaitForIndexResponse ignore = ide.waitForIndex(rq);
    String indexingDuration;
    if (ideaLogLaunchOffset == 0) {
      install.getIdeaLog().reset(); //Log position can be moved past if used after waitForBuild
      Matcher matcher = install.getIdeaLog().waitForMatchingLine(INDEXING_FINISHED_REGEX, 300, TimeUnit.SECONDS);
      indexingDuration = matcher.group(1);
    }
    else {
      // idea.log already holds the output of an earlier launch of this installation, so only the lines logged by this launch count.
      // An indexing pass is not required here: when the indexes are up to date, none is logged.
      indexingDuration = waitForIndexingDurationSinceLaunch();
    }
    if (indexingDuration == null) {
      TestLogger.log("No indexing pass has been logged since this Studio instance was launched");
    }
    else {
      TestLogger.log("Indexing took %s", indexingDuration);
    }
    benchmarkLog("after_waitForIndex");
  }

  /**
   * Returns the duration reported by the first indexing pass logged since this Studio instance was launched, or null if none shows
   * up in idea.log. Studio writes its log asynchronously, so the line of a pass that has just finished may not be in the file yet.
   * The log is therefore read again for a short time before giving up.
   */
  @Nullable
  private String waitForIndexingDurationSinceLaunch() throws IOException, InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(RELAUNCH_INDEXING_LOG_TIMEOUT_SECONDS);
    while (true) {
      String indexingDuration = findIndexingDurationSinceLaunch();
      if (indexingDuration != null || System.nanoTime() >= deadline) {
        return indexingDuration;
      }
      Thread.sleep(100);
    }
  }

  /**
   * Returns the duration reported by the first indexing pass logged since this Studio instance was launched, or null if no indexing
   * pass has been logged since then.
   */
  @Nullable
  private String findIndexingDurationSinceLaunch() throws IOException {
    Pattern pattern = Pattern.compile(INDEXING_FINISHED_REGEX);
    try (SeekableByteChannel channel = Files.newByteChannel(install.getIdeaLog().getPath())) {
      // A log that is shorter than it was at launch has been rotated since then, so all of its lines come from this launch.
      if (channel.size() >= ideaLogLaunchOffset) {
        channel.position(ideaLogLaunchOffset);
      }
      BufferedReader reader = new BufferedReader(new InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8));
      for (String line = reader.readLine(); line != null; line = reader.readLine()) {
        Matcher matcher = pattern.matcher(line);
        if (matcher.matches()) {
          return matcher.group(1);
        }
      }
    }
    return null;
  }

  public void waitForNativeBreakpointHit() throws IOException, InterruptedException {
    System.out.println("Waiting for native breakpoint to hit");
    install.getIdeaLog().waitForMatchingLine(".*Native breakpoint hit.*", 3, TimeUnit.MINUTES);
  }

  public void waitForGlobalInspections() throws IOException, InterruptedException {
    waitForGlobalInspections(1, TimeUnit.HOURS);
  }

  public void waitForGlobalInspections(long timeout, TimeUnit unit) throws IOException, InterruptedException {
    TestLogger.log("Waiting up to %d %s for global inspections run", timeout, unit);
    Matcher matcher = install.getIdeaLog()
      .waitForMatchingLine(".*GlobalInspectionContextImpl - Code inspection finished. Took (.*) ms", timeout, unit);
    TestLogger.log("Global inspections took %sms", matcher.group(1));
  }

  public void waitForBuild() throws IOException, InterruptedException {
    // "Infinite" timeout
    waitForBuild(1, TimeUnit.DAYS);
  }

  public void waitForBuild(long timeout, TimeUnit unit) throws IOException, InterruptedException {
    TestLogger.log("Waiting up to %d %s for Gradle build", timeout, unit);
    Matcher matcher = install.getIdeaLog()
      .waitForMatchingLine(".*Gradle build finished in (.*)",
                           "(.*org\\.gradle\\.tooling\\.\\w+Exception.*)|" +
                           "(.*Gradle build failed in (.*))", timeout, unit);
    TestLogger.log("Build took %s", matcher.group(1));
  }

  public void waitForSync() throws IOException, InterruptedException {
    benchmarkLog("calling_waitForSync");
    waitForSync(15, TimeUnit.MINUTES);
    benchmarkLog("after_waitForSync");
  }

  public void waitForSync(long timeout, TimeUnit unit) throws IOException, InterruptedException {
    TestLogger.log("Waiting up to %d %s for Gradle sync", timeout, unit);
    Matcher matcher = install.getIdeaLog()
      .waitForMatchingLine(".*(?:Gradle sync finished in (.*)|Up-to-date models found in the cache\\. Not invoking Gradle sync.*)",
                           "(.*org\\.gradle\\.tooling\\.\\w+Exception.*)|" +
                           "(.*Gradle sync failed in (.*))", timeout, unit);
    if (matcher.group(1) != null) {
      TestLogger.log("Sync took %s", matcher.group(1));
    } else {
      TestLogger.log("Sync was skipped (Up-to-date models found in cache)");
    }
  }

  private void benchmarkLog(String name){
    if (benchmark != null){
      benchmark.log(name, System.currentTimeMillis());
    }
  }

  /**
   * Triggers basic completion in the editor at the current caret position and checks that the specified completion variants were showed.
   * The implementation of the command can be found here: com.jetbrains.performancePlugin.commands.CompletionCommand and
   * com.jetbrains.performancePlugin.commands.AssertCompletionCommand
   * @param isWarmup should the metric entries describing this call be marked as warmup
   * @param variants expected completion variants
   */
  public void completeCode(boolean isWarmup, String... variants) {
    StringBuilder builder = new StringBuilder().append("%doComplete");
    if (isWarmup) {
      builder.append(" WARMUP");
    }
    executeCommand(builder.toString(), null);

    if (variants.length == 0) {
      return;
    }
    builder = new StringBuilder().append("%assertCompletionCommand CONTAINS");
    for (String variant : variants) {
      builder.append(" ").append(variant);
    }
    executeCommand(builder.toString(), null);
    pressKey(Keys.ESCAPE, null);
  }

  public enum Keys { ENTER, ESCAPE, BACKSPACE }

  public void pressKey(Keys key, @Nullable String project) {
    executeCommand("%pressKey " + key.name(), project);
  }

  /**
   * Describes from which component an action should obtain its {@code DataContext}. By default, a minimal {@code DataContext} is
   * constructed with only the {@code Project} and the {@code Editor} specified.
   */
  public enum DataContextSource {
    DEFAULT(ASDriver.ExecuteActionRequest.DataContextSource.DEFAULT),
    SELECTED_TEXT_EDITOR(ASDriver.ExecuteActionRequest.DataContextSource.SELECTED_TEXT_EDITOR),
    ACTIVE_TOOL_WINDOW(ASDriver.ExecuteActionRequest.DataContextSource.ACTIVE_TOOL_WINDOW);

    // This is the underlying proto enum that we do not want to expose as part of the API.
    private final ASDriver.ExecuteActionRequest.DataContextSource dataContextSource;

    DataContextSource(ASDriver.ExecuteActionRequest.DataContextSource dataContextSource) {
      this.dataContextSource = dataContextSource;
    }
  }
}