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
package com.google.idea.blaze.base.run.filter;

import static com.google.common.truth.Truth.assertThat;

import com.google.idea.blaze.base.BlazeTestCase;
import com.google.idea.blaze.base.io.VirtualFileSystemProvider;
import com.google.idea.blaze.base.model.BlazeProjectData;
import com.google.idea.blaze.base.model.MockBlazeProjectDataBuilder;
import com.google.idea.blaze.base.model.MockBlazeProjectDataManager;
import com.google.idea.blaze.base.model.primitives.WorkspaceRoot;
import com.google.idea.blaze.base.sync.data.BlazeProjectDataManager;
import com.intellij.execution.filters.Filter.Result;
import com.intellij.mock.MockLocalFileSystem;
import java.io.File;
import javax.annotation.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Unit tests for {@link StandardFileResolver}, on its own and through the console filters that
 * resolve paths with it.
 */
@RunWith(JUnit4.class)
public class StandardFileResolverTest extends BlazeTestCase {

  @Override
  protected void initTest(Container applicationServices, Container projectServices) {
    BlazeProjectData projectData =
        MockBlazeProjectDataBuilder.builder(new WorkspaceRoot(new File("/workspace"))).build();
    projectServices.register(
        BlazeProjectDataManager.class, new MockBlazeProjectDataManager(projectData));
    registerExtensionPoint(FileResolver.EP_NAME, FileResolver.class)
        .registerExtension(new StandardFileResolver());
    // This file system has a file for every path, so a filter finds no link only when the
    // resolver returns nothing.
    applicationServices.register(VirtualFileSystemProvider.class, MockLocalFileSystem::new);
  }

  @Test
  public void testResolvesAbsolutePathOutsideWorkspace() {
    File file = resolve("/outputbase/execroot/bazel-out/k8-fastbuild/testlogs/foo/test.log");

    assertThat(file)
        .isEqualTo(new File("/outputbase/execroot/bazel-out/k8-fastbuild/testlogs/foo/test.log"));
  }

  @Test
  public void testResolvesWorkspaceRelativePath() {
    File file = resolve("java/com/foo/Bar.java");

    assertThat(file).isEqualTo(new File("/workspace/java/com/foo/Bar.java"));
  }

  @Test
  public void testDoesNotResolveUncPathWithBackslashes() {
    assertThat(resolve("\\\\evil.host\\share\\Bar.java")).isNull();
  }

  @Test
  public void testDoesNotResolveUncPathWithForwardSlashes() {
    assertThat(resolve("//evil.host/share/Bar.java")).isNull();
  }

  @Test
  public void testDoesNotResolveUncPathWithBackslashThenSlash() {
    assertThat(resolve("\\/evil.host/share/Bar.java")).isNull();
  }

  @Test
  public void testDoesNotResolveUncPathWithSlashThenBackslash() {
    assertThat(resolve("/\\evil.host\\share\\Bar.java")).isNull();
  }

  @Test
  public void testGenericFileMessageFilterLinksAbsolutePath() {
    assertThat(applyGenericFileMessageFilter("/absolute/path/Bar.java:10:50: error")).isNotNull();
  }

  @Test
  public void testGenericFileMessageFilterDoesNotLinkUncPathWithBackslashes() {
    assertThat(applyGenericFileMessageFilter("\\\\evil.host\\share\\Bar.java:10:50: error"))
        .isNull();
  }

  @Test
  public void testGenericFileMessageFilterDoesNotLinkUncPathWithForwardSlashes() {
    assertThat(applyGenericFileMessageFilter("//evil.host/share/Bar.java:10:50: error")).isNull();
  }

  @Test
  public void testTestLogFilterLinksAbsolutePath() {
    assertThat(applyTestLogFilter("/absolute/path/testlogs/foo/test.log")).isNotNull();
  }

  @Test
  public void testTestLogFilterDoesNotLinkUncPath() {
    assertThat(applyTestLogFilter("//evil.host/share/testlogs/foo/test.log")).isNull();
  }

  @Test
  public void testTestLogFilterDoesNotLinkUncPathWithMixedSeparators() {
    assertThat(applyTestLogFilter("/\\evil.host/share/testlogs/foo/test.log")).isNull();
  }

  @Test
  public void testTestLogFilterDoesNotLinkUncPathInFailureLine() {
    assertThat(
            applyTestLogFilter(
                "FAIL: //foo:foo_test (see //evil.host/share/testlogs/foo/test.log)"))
        .isNull();
  }

  @Nullable
  private File resolve(String fileString) {
    return new StandardFileResolver().resolve(project, fileString);
  }

  @Nullable
  private Result applyGenericFileMessageFilter(String line) {
    return new GenericFileMessageFilter(project).applyFilter(line, line.length());
  }

  @Nullable
  private Result applyTestLogFilter(String line) {
    return new TestLogFilter(project).applyFilter(line, line.length());
  }
}
