/*
 * Copyright 2026 The Bazel Authors. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.idea.blaze.base.async;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import com.google.common.base.Throwables;
import com.google.common.util.concurrent.Futures;
import com.google.idea.blaze.base.BlazeTestCase;
import com.google.idea.blaze.base.async.FutureUtil.FutureResult;
import com.google.idea.blaze.base.bazel.BazelExitCodeException;
import com.google.idea.blaze.base.scope.BlazeContext;
import com.google.idea.blaze.base.scope.OutputSink.Propagation;
import com.google.idea.blaze.base.scope.output.IssueOutput;
import com.google.idea.blaze.base.scope.output.StatusOutput;
import com.google.idea.blaze.base.scope.scopes.TimingScope.EventType;
import com.google.idea.blaze.exception.BuildException;
import com.intellij.openapi.progress.ProcessCanceledException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link FutureUtil}. */
@RunWith(JUnit4.class)
public class FutureUtilTest extends BlazeTestCase {

  @Test
  public void waitForFuture_success_returnsResultAndEmitsStatusOutput() {
    BlazeContext context = BlazeContext.create();
    List<String> statuses = new ArrayList<>();
    List<IssueOutput> issues = new ArrayList<>();
    context.addOutputSink(
        StatusOutput.class,
        output -> {
          statuses.add(output.getStatus());
          return Propagation.Continue;
        });
    context.addOutputSink(
        IssueOutput.class,
        output -> {
          issues.add(output);
          return Propagation.Continue;
        });

    FutureResult<String> result =
        FutureUtil.waitForFuture(context, Futures.immediateFuture("ok"))
            .timed("TestInfo", EventType.BlazeInvocation)
            .withProgressMessage("Running info...")
            .onError("Could not run info")
            .run();

    assertThat(result.success()).isTrue();
    assertThat(result.result()).isEqualTo("ok");
    assertThat(result.exception()).isNull();
    assertThat(context.hasErrors()).isFalse();
    assertThat(context.isCancelled()).isFalse();
    assertThat(statuses).containsExactly("Running info...");
    assertThat(issues).isEmpty();
  }

  @Test
  public void waitForFuture_interruptedException_cancelsContextAndRestoresInterruptFlag() {
    BlazeContext context = BlazeContext.create();
    List<IssueOutput> issues = new ArrayList<>();
    context.addOutputSink(
        IssueOutput.class,
        output -> {
          issues.add(output);
          return Propagation.Continue;
        });
    InterruptedException interrupted = new InterruptedException("interrupted");
    Future<String> interruptedFuture =
        new Future<String>() {
          @Override
          public boolean cancel(boolean mayInterruptIfRunning) {
            return false;
          }

          @Override
          public boolean isCancelled() {
            return false;
          }

          @Override
          public boolean isDone() {
            return true;
          }

          @Override
          public String get() throws InterruptedException {
            throw interrupted;
          }

          @Override
          public String get(long timeout, TimeUnit unit) throws InterruptedException {
            throw interrupted;
          }
        };

    try {
      FutureResult<String> result =
          FutureUtil.waitForFuture(context, interruptedFuture).onError("Could not run info").run();

      assertThat(Thread.currentThread().isInterrupted()).isTrue();
      assertThat(result.success()).isFalse();
      assertThat(result.result()).isNull();
      assertThat(result.exception()).isSameInstanceAs(interrupted);
      assertThat(context.isCancelled()).isTrue();
      assertThat(context.hasErrors()).isFalse();
      assertThat(issues).isEmpty();
    } finally {
      // Clear interrupt flag so subsequent tests in the same JVM are unaffected.
      Thread.interrupted();
    }
  }

  @Test
  public void waitForFuture_executionExceptionWithBazelExitCodeException_doesNotLogIdeError() {
    BlazeContext context = BlazeContext.create();
    List<IssueOutput> issues = new ArrayList<>();
    context.addOutputSink(
        IssueOutput.class,
        output -> {
          issues.add(output);
          return Propagation.Continue;
        });
    BazelExitCodeException exitCodeException =
        new BazelExitCodeException("Build command failed with 2.", 2);
    assertThat(exitCodeException.isIdeError()).isFalse();

    FutureResult<String> result =
        FutureUtil.waitForFuture(context, Futures.<String>immediateFailedFuture(exitCodeException))
            .onError("Could not run Bazel info")
            .run();

    assertThat(result.success()).isFalse();
    assertThat(result.result()).isNull();
    assertThat(result.exception()).isInstanceOf(ExecutionException.class);
    assertThat(result.exception()).hasCauseThat().isSameInstanceAs(exitCodeException);
    assertThat(context.hasErrors()).isTrue();
    assertThat(context.isCancelled()).isFalse();
    assertThat(issues).containsExactly(IssueOutput.error("Could not run Bazel info").build());
  }

  @Test
  public void
      waitForFuture_executionExceptionWhenContextCancelledWithBuildException_cancelsWithoutLoggingIdeError() {
    BlazeContext context = BlazeContext.create();
    List<IssueOutput> issues = new ArrayList<>();
    context.addOutputSink(
        IssueOutput.class,
        output -> {
          issues.add(output);
          return Propagation.Continue;
        });
    context.setCancelled();
    BuildException buildException = new BuildException("Build interrupted after cancellation");

    FutureResult<String> result =
        FutureUtil.waitForFuture(context, Futures.<String>immediateFailedFuture(buildException))
            .onError("Could not run Bazel info")
            .run();

    assertThat(result.success()).isFalse();
    assertThat(result.result()).isNull();
    assertThat(result.exception()).isInstanceOf(ExecutionException.class);
    assertThat(result.exception()).hasCauseThat().isSameInstanceAs(buildException);
    assertThat(context.isCancelled()).isTrue();
    assertThat(context.hasErrors()).isFalse();
    assertThat(issues).isEmpty();
  }

  @Test
  public void
      waitForFuture_executionExceptionWithCancellationException_cancelsWithoutLoggingIdeError() {
    BlazeContext context = BlazeContext.create();
    List<IssueOutput> issues = new ArrayList<>();
    context.addOutputSink(
        IssueOutput.class,
        output -> {
          issues.add(output);
          return Propagation.Continue;
        });
    CancellationException cancellationException = new CancellationException("cancelled");

    FutureResult<String> result =
        FutureUtil.waitForFuture(
                context, Futures.<String>immediateFailedFuture(cancellationException))
            .onError("Could not run Bazel info")
            .run();

    assertThat(result.success()).isFalse();
    assertThat(result.result()).isNull();
    assertThat(result.exception()).isInstanceOf(ExecutionException.class);
    assertThat(result.exception()).hasCauseThat().isSameInstanceAs(cancellationException);
    assertThat(context.isCancelled()).isTrue();
    assertThat(context.hasErrors()).isFalse();
    assertThat(issues).isEmpty();
  }

  @Test
  public void
      waitForFuture_executionExceptionWithProcessCanceledException_cancelsWithoutLoggingIdeError() {
    BlazeContext context = BlazeContext.create();
    List<IssueOutput> issues = new ArrayList<>();
    context.addOutputSink(
        IssueOutput.class,
        output -> {
          issues.add(output);
          return Propagation.Continue;
        });
    ProcessCanceledException processCanceledException = new ProcessCanceledException();

    FutureResult<String> result =
        FutureUtil.waitForFuture(
                context, Futures.<String>immediateFailedFuture(processCanceledException))
            .onError("Could not run Bazel info")
            .run();

    assertThat(result.success()).isFalse();
    assertThat(result.result()).isNull();
    assertThat(result.exception()).isInstanceOf(ExecutionException.class);
    assertThat(result.exception()).hasCauseThat().isSameInstanceAs(processCanceledException);
    assertThat(context.isCancelled()).isTrue();
    assertThat(context.hasErrors()).isFalse();
    assertThat(issues).isEmpty();
  }

  @Test
  public void waitForFuture_executionExceptionWithIdeBuildException_logsIdeError() {
    BlazeContext context = BlazeContext.create();
    BuildException ideException = new BuildException("Unexpected I/O failure");
    assertThat(ideException.isIdeError()).isTrue();

    AssertionError error =
        assertThrows(
            AssertionError.class,
            () ->
                FutureUtil.waitForFuture(context, Futures.immediateFailedFuture(ideException))
                    .onError("Could not run Bazel info")
                    .run());

    assertThat(Throwables.getRootCause(error)).isSameInstanceAs(ideException);
  }

  @Test
  public void waitForFuture_executionExceptionWithRuntimeException_logsIdeError() {
    BlazeContext context = BlazeContext.create();
    IllegalStateException runtimeException = new IllegalStateException("Unexpected failure");

    AssertionError error =
        assertThrows(
            AssertionError.class,
            () ->
                FutureUtil.waitForFuture(context, Futures.immediateFailedFuture(runtimeException))
                    .onError("Could not run Bazel info")
                    .run());

    assertThat(Throwables.getRootCause(error)).isSameInstanceAs(runtimeException);
  }
}
