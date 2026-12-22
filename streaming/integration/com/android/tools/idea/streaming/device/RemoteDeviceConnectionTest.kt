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
package com.android.tools.idea.streaming.device

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class RemoteDeviceConnectionTest {
  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun createConnectDisconnectAndRemoveNewReservation() {
    val calls = mutableListOf<List<String>>()
    val connection =
      RemoteDeviceConnection.createForTest(RemoteDeviceSpec(device = "tokay/34", project = "my-proj")) { args, _ ->
        calls.add(args)
        when (args[2]) {
          "list" -> CliCommandResult(1, "No reservations found.\n", "")
          "create" ->
            CliCommandResult(
              0,
              "New reservation created with id \u001B[32;1mabc123\u001B[0m. Reservation ends at 5:00 PM\n" +
                "Run \"android device remote connect abc123 --project=my-proj\" to connect\n",
              "",
            )
          "connect" ->
            CliCommandResult(
              0,
              "Waiting for reservation to activate...\nReservation is ACTIVE\n" +
                "Device connected on port \u001B[32;1m41234\u001B[0m\nConnection process started in background.\n",
              "",
            )
          "disconnect" -> CliCommandResult(0, "Disconnected.\n", "")
          "remove" -> CliCommandResult(0, "Reservation cancelled successfully.\n", "")
          else -> error("Unexpected args: $args")
        }
      }

    assertThat(connection.connect()).isEqualTo("localhost:41234")
    connection.close()
    connection.close() // Idempotent.

    assertThat(calls)
      .containsExactly(
        listOf("device", "remote", "list", "--short", "--project=my-proj"),
        listOf("device", "remote", "create", "tokay/34", "--connect=false", "--project=my-proj"),
        listOf("device", "remote", "connect", "abc123", "--project=my-proj"),
        listOf("device", "remote", "disconnect", "abc123", "--project=my-proj"),
        listOf("device", "remote", "remove", "abc123", "--project=my-proj"),
      )
      .inOrder()
  }

  @Test
  fun reusesExistingReservationWithoutRemoving() {
    val calls = mutableListOf<List<String>>()
    val connection =
      RemoteDeviceConnection.createForTest(RemoteDeviceSpec(device = "tokay/34")) { args, _ ->
        calls.add(args)
        when (args[2]) {
          "list" -> CliCommandResult(0, "abc123\nother9\n", "Picked up _JAVA_OPTIONS\n")
          "create" -> CliCommandResult(0, "New reservation created with id abc123\n", "")
          "connect" -> CliCommandResult(0, "Device connected on port 42000\n", "")
          "disconnect" -> CliCommandResult(0, "Disconnected.\n", "")
          else -> error("Unexpected args: $args")
        }
      }

    assertThat(connection.connect()).isEqualTo("localhost:42000")
    connection.close()

    assertThat(calls)
      .containsExactly(
        listOf("device", "remote", "list", "--short"),
        listOf("device", "remote", "create", "tokay/34", "--connect=false"),
        listOf("device", "remote", "connect", "abc123"),
        listOf("device", "remote", "disconnect", "abc123"),
      )
      .inOrder()
  }

  @Test
  fun reusesAlreadyConnectedReservationWithoutDisconnectingOrRemoving() {
    val calls = mutableListOf<List<String>>()
    val connection =
      RemoteDeviceConnection.createForTest(RemoteDeviceSpec(reservationId = "abc123", project = "p")) { args, _ ->
        calls.add(args)
        when (args[2]) {
          "connect" -> CliCommandResult(1, "Reservation abc123 is already connected on port 43000.\n", "")
          else -> error("Unexpected args: $args")
        }
      }

    assertThat(connection.connect()).isEqualTo("localhost:43000")
    connection.close()

    assertThat(calls).containsExactly(listOf("device", "remote", "connect", "abc123", "--project=p"))
  }

  @Test
  fun removesNewlyCreatedReservationWhenConnectFails() {
    val calls = mutableListOf<List<String>>()
    val connection =
      RemoteDeviceConnection.createForTest(RemoteDeviceSpec(device = "tokay/34")) { args, _ ->
        calls.add(args)
        when (args[2]) {
          "list" -> CliCommandResult(1, "No reservations found.\n", "")
          "create" -> CliCommandResult(0, "New reservation created with id new789\n", "")
          "connect" -> CliCommandResult(1, "Reservation new789 expired or was closed while connecting\n", "")
          "remove" -> CliCommandResult(0, "Reservation cancelled successfully.\n", "")
          else -> error("Unexpected args: $args")
        }
      }

    assertFailsWith<IllegalStateException> { connection.connect() }
    connection.close()

    assertThat(calls)
      .containsExactly(
        listOf("device", "remote", "list", "--short"),
        listOf("device", "remote", "create", "tokay/34", "--connect=false"),
        listOf("device", "remote", "connect", "new789"),
        listOf("device", "remote", "remove", "new789"),
      )
      .inOrder()
  }

  @Test
  fun listFailurePropagatesError() {
    val connection =
      RemoteDeviceConnection.createForTest(RemoteDeviceSpec(device = "tokay/34")) { _, _ ->
        CliCommandResult(1, "", "Not logged in. Run 'android auth login' to log in.\n")
      }

    val error = assertFailsWith<IllegalStateException> { connection.connect() }
    assertThat(error.message).contains("android auth login")
  }

  @Test
  fun specValidation() {
    assertFailsWith<IllegalArgumentException> { RemoteDeviceSpec() }
    assertFailsWith<IllegalArgumentException> { RemoteDeviceSpec(device = "tokay/34", reservationId = "abc123") }
    assertFailsWith<IllegalArgumentException> { RemoteDeviceSpec(device = "tokay") }
    assertFailsWith<IllegalArgumentException> { RemoteDeviceSpec(device = "tokay/34/extra") }
    assertFailsWith<IllegalArgumentException> { RemoteDeviceSpec(reservationId = "BAD-ID") }
  }

  @Test
  fun resolveUserHomeAndExecutable() {
    val realHome = tempFolder.newFolder("home").toPath()
    val tmpDir = tempFolder.newFolder("tmp").toPath()
    val tmpSubDir = Files.createDirectories(tmpDir.resolve("nested-home"))
    val siblingTmpDir = tempFolder.newFolder("tmp2").toPath()
    assertThat(resolveUserHome(mapOf("HOME" to realHome.toString()), tmpDir.toString(), null)).isEqualTo(realHome.toString())
    assertThat(resolveUserHome(mapOf("HOME" to tmpDir.toString()), tmpDir.toString(), realHome.toString())).isEqualTo(realHome.toString())
    assertThat(resolveUserHome(mapOf("HOME" to "$tmpDir/"), tmpDir.toString(), realHome.toString())).isEqualTo(realHome.toString())
    assertThat(resolveUserHome(mapOf("HOME" to tmpDir.toString()), "$tmpDir/", realHome.toString())).isEqualTo(realHome.toString())
    assertThat(resolveUserHome(mapOf("HOME" to "$tmpDir/nested-home/.."), tmpDir.toString(), realHome.toString()))
      .isEqualTo(realHome.toString())
    assertThat(resolveUserHome(mapOf("HOME" to "\$TEST_TMPDIR"), tmpDir.toString(), realHome.toString())).isEqualTo(realHome.toString())
    assertThat(resolveUserHome(mapOf("HOME" to tmpDir.toString()), tmpDir.toString(), tmpDir.toString())).isNull()
    assertThat(resolveUserHome(mapOf("HOME" to tmpDir.toString()), tmpDir.toString(), "$tmpDir/")).isNull()
    assertThat(resolveUserHome(mapOf("HOME" to tmpSubDir.toString()), tmpDir.toString(), tmpSubDir.toString())).isNull()
    assertThat(resolveUserHome(mapOf("HOME" to siblingTmpDir.toString()), tmpDir.toString(), null)).isEqualTo(siblingTmpDir.toString())
    assertThat(resolveUserHome(mapOf("HOME" to tmpDir.toString()), tmpDir.toString(), siblingTmpDir.toString()))
      .isEqualTo(siblingTmpDir.toString())

    val localBin = Files.createDirectories(realHome.resolve(".local/bin"))
    val androidBin = Files.createFile(localBin.resolve("android"))
    Files.setPosixFilePermissions(androidBin, setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE))
    assertThat(resolveAndroidCliExecutable("android", "/nonexistent", realHome.toString())).isEqualTo(androidBin.toString())
    assertThat(resolveAndroidCliExecutable("/custom/android", null, null)).isEqualTo("/custom/android")
  }

  @Test
  fun startStreamReaderPreservesPartialOutput() {
    val firstChunkConsumed = CountDownLatch(1)
    val releaseStream = CountDownLatch(1)
    val utf8Chunks = listOf("hello ".toByteArray(StandardCharsets.UTF_8), byteArrayOf(0xC3.toByte()), byteArrayOf(0xA9.toByte()))
    var index = 0
    val blockingStream =
      object : InputStream() {
        override fun read(): Int = error("Unexpected single-byte read")

        override fun read(b: ByteArray, off: Int, len: Int): Int {
          if (index == 1) {
            firstChunkConsumed.countDown()
            assertThat(releaseStream.await(5, TimeUnit.SECONDS)).isTrue()
          }
          if (index >= utf8Chunks.size) {
            return -1
          }
          val chunk = utf8Chunks[index++]
          chunk.copyInto(b, off)
          return chunk.size
        }
      }
    val buffer = ByteArrayOutputStream()
    val thread = startStreamReader(blockingStream, buffer, "test-blocking-reader")
    assertThat(firstChunkConsumed.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(buffer.toString(StandardCharsets.UTF_8)).isEqualTo("hello ")
    releaseStream.countDown()
    thread.join(5_000)
    assertThat(thread.isAlive).isFalse()
    assertThat(buffer.toString(StandardCharsets.UTF_8)).isEqualTo("hello é")

    var failed = false
    val failingStream =
      object : InputStream() {
        override fun read(): Int = error("Unexpected single-byte read")

        override fun read(b: ByteArray, off: Int, len: Int): Int {
          if (failed) {
            throw IOException("boom")
          }
          failed = true
          val chunk = "partial output".toByteArray(StandardCharsets.UTF_8)
          chunk.copyInto(b, off)
          return chunk.size
        }
      }
    val failingBuffer = ByteArrayOutputStream()
    val failingThread = startStreamReader(failingStream, failingBuffer, "test-failing-reader")
    failingThread.join(5_000)
    assertThat(failingThread.isAlive).isFalse()
    assertThat(failingBuffer.toString(StandardCharsets.UTF_8)).isEqualTo("partial output")
  }
}
