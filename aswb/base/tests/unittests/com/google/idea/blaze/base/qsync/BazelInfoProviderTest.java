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
package com.google.idea.blaze.base.qsync;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.idea.blaze.base.BlazeTestCase;
import com.google.idea.blaze.base.bazel.BazelExitCodeException;
import com.google.idea.blaze.base.bazel.BuildSystem;
import com.google.idea.blaze.base.bazel.BuildSystem.BuildInvoker;
import com.google.idea.blaze.base.bazel.FakeBuildSystem;
import com.google.idea.blaze.base.command.info.BlazeInfo;
import com.google.idea.blaze.base.scope.BlazeContext;
import com.google.idea.blaze.base.scope.OutputSink.Propagation;
import com.google.idea.blaze.base.settings.BuildSystemName;
import com.google.idea.blaze.base.sync.SyncScope.SyncFailedException;
import com.google.idea.blaze.common.PrintOutput;
import com.google.idea.blaze.exception.BuildException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link BazelInfoProvider}. */
@RunWith(JUnit4.class)
public class BazelInfoProviderTest extends BlazeTestCase {

  private static final BlazeInfo MOCK_BLAZE_INFO =
      BlazeInfo.createMockBlazeInfo(
          "/workspace/output_base",
          "/workspace/execroot",
          "/workspace/execroot/bazel-out/k8-fastbuild/bin",
          "/workspace/execroot/bazel-out/k8-fastbuild/genfiles",
          "/workspace/execroot/bazel-out/k8-fastbuild/testlogs");

  @Test
  public void getBlazeInfo_success_returnsBlazeInfo() throws Exception {
    BuildSystem buildSystem =
        FakeBuildSystem.builder(BuildSystemName.Bazel)
            .setBazelVersionString(Optional.of("8.0.0"))
            .build();
    BuildInvoker invoker = mock(BuildInvoker.class);
    BlazeContext context = BlazeContext.create();
    when(invoker.getBlazeInfo(context)).thenReturn(MOCK_BLAZE_INFO);

    BazelInfoProvider provider = new BazelInfoProvider(buildSystem, invoker);

    assertThat(provider.getBlazeInfo(context)).isSameInstanceAs(MOCK_BLAZE_INFO);
  }

  @Test
  public void getBazelVersion_success_returnsVersionFromBuildSystem() throws Exception {
    BuildSystem buildSystem =
        FakeBuildSystem.builder(BuildSystemName.Bazel)
            .setBazelVersionString(Optional.of("8.0.0"))
            .build();
    BuildInvoker invoker = mock(BuildInvoker.class);
    BlazeContext context = BlazeContext.create();
    when(invoker.getBlazeInfo(context)).thenReturn(MOCK_BLAZE_INFO);

    BazelInfoProvider provider = new BazelInfoProvider(buildSystem, invoker);

    assertThat(provider.getBazelVersion(context)).isEqualTo(Optional.of("8.0.0"));
  }

  @Test
  public void getBlazeInfo_syncFailedWithBazelExitCodeException_unwrapsNonIdeBuildException()
      throws Exception {
    BuildSystem buildSystem =
        FakeBuildSystem.builder(BuildSystemName.Bazel)
            .setBazelVersionString(Optional.empty())
            .build();
    BuildInvoker invoker = mock(BuildInvoker.class);
    BlazeContext context = BlazeContext.create();
    List<String> outputs = new ArrayList<>();
    context.addOutputSink(
        PrintOutput.class,
        output -> {
          outputs.add(output.getText());
          return Propagation.Continue;
        });
    BazelExitCodeException exitCodeException =
        new BazelExitCodeException("Build command failed with 2.", 2);
    SyncFailedException syncFailed =
        new SyncFailedException(
            "Failed to run `[bazel] info`", new ExecutionException(exitCodeException));
    when(invoker.getBlazeInfo(context)).thenThrow(syncFailed);
    BazelInfoProvider provider = new BazelInfoProvider(buildSystem, invoker);

    BuildException thrown =
        assertThrows(BuildException.class, () -> provider.getBlazeInfo(context));
    context.handleExceptionAsWarning("Could not get bazel version", thrown);

    assertThat(thrown).isSameInstanceAs(exitCodeException);
    assertThat(thrown.isIdeError()).isFalse();
    assertThat(context.hasWarnings()).isTrue();
    assertThat(context.hasErrors()).isFalse();
    assertThat(outputs).containsExactly("Build command failed with 2.");
  }

  @Test
  public void getBlazeInfo_syncFailedWithDirectBazelExitCodeException_unwrapsNonIdeBuildException()
      throws Exception {
    BuildSystem buildSystem =
        FakeBuildSystem.builder(BuildSystemName.Bazel)
            .setBazelVersionString(Optional.empty())
            .build();
    BuildInvoker invoker = mock(BuildInvoker.class);
    BlazeContext context = BlazeContext.create();
    BazelExitCodeException exitCodeException =
        new BazelExitCodeException("Build command failed with 2.", 2);
    SyncFailedException syncFailed =
        new SyncFailedException("Failed to run `[bazel] info`", exitCodeException);
    when(invoker.getBlazeInfo(context)).thenThrow(syncFailed);
    BazelInfoProvider provider = new BazelInfoProvider(buildSystem, invoker);

    BuildException thrown =
        assertThrows(BuildException.class, () -> provider.getBlazeInfo(context));

    assertThat(thrown).isSameInstanceAs(exitCodeException);
    assertThat(thrown.isIdeError()).isFalse();
  }

  @Test
  public void getBlazeInfo_syncFailedWithIdeBuildException_throwsIdeErrorBuildException()
      throws Exception {
    BuildSystem buildSystem =
        FakeBuildSystem.builder(BuildSystemName.Bazel)
            .setBazelVersionString(Optional.empty())
            .build();
    BuildInvoker invoker = mock(BuildInvoker.class);
    BlazeContext context = BlazeContext.create();
    BuildException ideException =
        new BuildException("Failed to run blaze info", new IOException("broken pipe"));
    SyncFailedException syncFailed =
        new SyncFailedException(
            "Failed to run `[bazel] info`", new ExecutionException(ideException));
    when(invoker.getBlazeInfo(context)).thenThrow(syncFailed);
    BazelInfoProvider provider = new BazelInfoProvider(buildSystem, invoker);

    BuildException thrown =
        assertThrows(BuildException.class, () -> provider.getBlazeInfo(context));

    assertThat(thrown).isSameInstanceAs(ideException);
    assertThat(thrown.isIdeError()).isTrue();
    assertThrows(
        AssertionError.class,
        () -> context.handleExceptionAsWarning("Could not get bazel version", thrown));
  }

  @Test
  public void getBlazeInfo_syncFailedWithRuntimeException_wrapsInIdeErrorBuildException()
      throws Exception {
    BuildSystem buildSystem =
        FakeBuildSystem.builder(BuildSystemName.Bazel)
            .setBazelVersionString(Optional.empty())
            .build();
    BuildInvoker invoker = mock(BuildInvoker.class);
    BlazeContext context = BlazeContext.create();
    SyncFailedException syncFailed =
        new SyncFailedException(
            "Failed to run `[bazel] info`",
            new ExecutionException(new IllegalStateException("unexpected")));
    when(invoker.getBlazeInfo(context)).thenThrow(syncFailed);
    BazelInfoProvider provider = new BazelInfoProvider(buildSystem, invoker);

    BuildException thrown =
        assertThrows(BuildException.class, () -> provider.getBlazeInfo(context));

    assertThat(thrown.isIdeError()).isTrue();
    assertThat(thrown).hasMessageThat().isEqualTo("Could not get bazel info");
    assertThat(thrown).hasCauseThat().isSameInstanceAs(syncFailed);
  }

  @Test
  public void getBlazeInfo_syncFailedWhenCancelled_handledAsCancellationByBlazeContext()
      throws Exception {
    BuildSystem buildSystem =
        FakeBuildSystem.builder(BuildSystemName.Bazel)
            .setBazelVersionString(Optional.empty())
            .build();
    BuildInvoker invoker = mock(BuildInvoker.class);
    BlazeContext context = BlazeContext.create();
    context.setCancelled();
    SyncFailedException syncFailed =
        new SyncFailedException(
            "Failed to run `[bazel] info`", new InterruptedException("cancelled"));
    when(invoker.getBlazeInfo(context)).thenThrow(syncFailed);
    BazelInfoProvider provider = new BazelInfoProvider(buildSystem, invoker);

    BuildException thrown =
        assertThrows(BuildException.class, () -> provider.getBlazeInfo(context));
    context.handleExceptionAsWarning("Could not get bazel version", thrown);

    assertThat(context.isCancelled()).isTrue();
    assertThat(context.hasWarnings()).isFalse();
  }
}
