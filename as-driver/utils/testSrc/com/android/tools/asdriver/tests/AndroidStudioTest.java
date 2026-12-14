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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.Test;

public class AndroidStudioTest {

  @Test
  public void collectDescendantsSkipsExitedRoot() {
    StubProcessHandle exitedRoot = new StubProcessHandle(100L, false, List.of());
    Set<ProcessHandle> out = new LinkedHashSet<>();

    AndroidStudio.collectDescendants(exitedRoot, out);

    assertTrue(out.isEmpty());
  }

  @Test
  public void collectDescendantsTraversesLiveChildrenWithoutUsingDescendantsApi() {
    StubProcessHandle liveGrandchild = new StubProcessHandle(103L, true, List.of());
    StubProcessHandle liveChild = new StubProcessHandle(101L, true, List.of(liveGrandchild));
    StubProcessHandle exitedChild = new StubProcessHandle(102L, false, List.of());
    StubProcessHandle root = new StubProcessHandle(100L, true, List.of(liveChild, exitedChild));
    Set<ProcessHandle> out = new LinkedHashSet<>();

    AndroidStudio.collectDescendants(root, out);

    assertEquals(Set.of(liveChild, liveGrandchild), out);
  }

  @Test
  public void collectDescendantsRescansExistingLiveDescendant() {
    StubProcessHandle newGrandchild = new StubProcessHandle(102L, true, List.of());
    StubProcessHandle existingChild = new StubProcessHandle(101L, true, List.of(newGrandchild));
    Set<ProcessHandle> out = new LinkedHashSet<>(List.of(existingChild));

    AndroidStudio.collectDescendants(existingChild, out);

    assertEquals(Set.of(existingChild, newGrandchild), out);
  }

  private static final class StubProcessHandle implements ProcessHandle {
    private final long pid;
    private final boolean alive;
    private final List<ProcessHandle> children;

    private StubProcessHandle(long pid, boolean alive, List<ProcessHandle> children) {
      this.pid = pid;
      this.alive = alive;
      this.children = children;
    }

    @Override
    public long pid() {
      return pid;
    }

    @Override
    public boolean isAlive() {
      return alive;
    }

    @Override
    public Stream<ProcessHandle> children() {
      if (!alive) {
        throw new AssertionError("children() must not be called on exited process " + pid);
      }
      return children.stream();
    }

    @Override
    public Stream<ProcessHandle> descendants() {
      throw new AssertionError("descendants() must not be called");
    }

    @Override
    public Optional<ProcessHandle> parent() {
      return Optional.empty();
    }

    @Override
    public Info info() {
      throw new UnsupportedOperationException();
    }

    @Override
    public CompletableFuture<ProcessHandle> onExit() {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean supportsNormalTermination() {
      return false;
    }

    @Override
    public boolean destroy() {
      return false;
    }

    @Override
    public boolean destroyForcibly() {
      return false;
    }

    @Override
    public int compareTo(ProcessHandle other) {
      return Long.compare(pid, other.pid());
    }
  }
}
