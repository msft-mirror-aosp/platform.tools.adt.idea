/*
 * Copyright (C) 2026 The Android Open Source Project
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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.android.tools.testlib.AndroidSdk;
import com.android.tools.testlib.Display;
import com.android.tools.testlib.TestFileSystem;
import com.intellij.openapi.util.SystemInfo;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class AndroidSystemTest {

  @Rule public TemporaryFolder tempFolder = new TemporaryFolder();

  private static Display createTrackingDisplay(AtomicBoolean closed) {
    return new Display() {
      @Override
      public String getDisplay() {
        return null;
      }

      @Override
      public void close() {
        closed.set(true);
      }
    };
  }

  @Test
  public void close_handlesNullSdkAndDeletesRoot() throws Exception {
    Path root = tempFolder.newFolder("root_null_sdk").toPath();
    Files.writeString(root.resolve("marker.txt"), "data", StandardCharsets.UTF_8);
    AtomicBoolean displayClosed = new AtomicBoolean();
    AndroidSystem system =
        new AndroidSystem(new TestFileSystem(root), createTrackingDisplay(displayClosed), null);

    system.close();

    assertTrue(displayClosed.get());
    assertFalse(Files.exists(root));
  }

  @Test
  public void close_stopsRunningAdbServerAndDeletesRootOnUnix() throws Exception {
    Assume.assumeFalse(SystemInfo.isWindows);
    Assume.assumeTrue(Files.isExecutable(Path.of("/bin/sh")));

    Path root = tempFolder.newFolder("root_adb").toPath();
    Path sdkDir = tempFolder.newFolder("fake_sdk").toPath();
    Path platformTools = Files.createDirectories(sdkDir.resolve("platform-tools"));
    Path adbScript = platformTools.resolve("adb");
    Path logFile = tempFolder.newFile("adb_invocations.log").toPath();
    Path pidFile = tempFolder.newFile("adb_daemon.pid").toPath();

    String script =
        "#!/bin/sh\n"
            + "echo \"$1 HOME=$HOME\" >> \""
            + logFile
            + "\"\n"
            + "if [ \"$1\" = \"start-server\" ]; then\n"
            + "  sleep 60 &\n"
            + "  CHILD=$!\n"
            + "  trap 'kill $CHILD 2>/dev/null; exit 0' TERM INT\n"
            + "  echo READY\n"
            + "  wait $CHILD\n"
            + "elif [ \"$1\" = \"kill-server\" ]; then\n"
            + "  if [ -s \""
            + pidFile
            + "\" ]; then\n"
            + "    kill $(cat \""
            + pidFile
            + "\") 2>/dev/null || true\n"
            + "  fi\n"
            + "fi\n";
    Files.writeString(adbScript, script, StandardCharsets.UTF_8);
    assertTrue(adbScript.toFile().setExecutable(true));

    TestFileSystem fs = new TestFileSystem(root);
    AtomicBoolean displayClosed = new AtomicBoolean();
    AndroidSystem system =
        new AndroidSystem(fs, createTrackingDisplay(displayClosed), new AndroidSdk(sdkDir));

    Process daemon = new ProcessBuilder(adbScript.toString(), "start-server").start();
    Files.writeString(pidFile, Long.toString(daemon.pid()), StandardCharsets.UTF_8);
    try (var reader =
        new BufferedReader(
            new InputStreamReader(daemon.getInputStream(), StandardCharsets.UTF_8))) {
      assertEquals("READY", reader.readLine());
      assertTrue(daemon.isAlive());

      system.close();

      assertTrue(displayClosed.get());
      assertTrue(daemon.waitFor(5, TimeUnit.SECONDS));
      assertFalse(daemon.isAlive());
      assertFalse(Files.exists(root));
      String invocations = Files.readString(logFile, StandardCharsets.UTF_8);
      assertTrue("Expected kill-server in: " + invocations, invocations.contains("kill-server"));
      assertTrue(invocations.contains("HOME=" + fs.getHome()));
    } finally {
      daemon.destroy();
      if (!daemon.waitFor(2, TimeUnit.SECONDS)) {
        daemon.destroyForcibly();
        daemon.waitFor(5, TimeUnit.SECONDS);
      }
    }
  }
}
