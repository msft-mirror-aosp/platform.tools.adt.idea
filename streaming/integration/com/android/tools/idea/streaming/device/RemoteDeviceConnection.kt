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

import com.android.tools.idea.streaming.ADB_SERVER_PORT
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import org.jetbrains.annotations.TestOnly

private const val DEFAULT_ANDROID_CLI = "android"
private const val NO_RESERVATIONS_MESSAGE = "No reservations found."
private val CLI_COMMAND_TIMEOUT = 2.minutes
private val CLI_CONNECT_TIMEOUT = 10.minutes
private val ANSI_ESCAPE_REGEX = Regex("""\u001B\[[;\d]*[ -/]*[@-~]""")
private val RESERVATION_ID_REGEX = Regex("""^[a-z0-9]+$""")
private val DEVICE_SPEC_REGEX = Regex("""^[^/\s]+/[^/\s]+$""")
private val NEW_RESERVATION_REGEX = Regex("""(?m)^New reservation created with id ([a-z0-9]+)(?:\.|$)""")
private val CONNECTED_PORT_REGEX = Regex("""(?m)^Device connected on port (\d+)$""")
private val ALREADY_CONNECTED_REGEX = Regex("""(?m)^Reservation ([a-z0-9]+) is already connected on port (\d+)\.$""")

/**
 * Configuration for connecting to a remote physical device via `android device remote`.
 *
 * Specify either [device] (`<codename>/<api>`, e.g. `tokay/34`) to reserve and connect a device, or [reservationId] to connect to an
 * existing reservation.
 */
data class RemoteDeviceSpec(
  val device: String? = null,
  val reservationId: String? = null,
  val project: String? = null,
  val androidCliPath: String = DEFAULT_ANDROID_CLI,
) {
  init {
    require((device != null) xor (reservationId != null)) { "Specify either device or reservationId, not both." }
    if (device != null) {
      require(DEVICE_SPEC_REGEX.matches(device)) { "Invalid remote device '$device'; expected <codename>/<api> (for example tokay/34)." }
    }
    if (reservationId != null) {
      require(RESERVATION_ID_REGEX.matches(reservationId)) {
        "Invalid remote reservation ID '$reservationId'; expected lowercase letters and digits."
      }
    }
    if (project != null) {
      require(project.isNotBlank()) { "Remote project ID must not be blank." }
    }
    require(androidCliPath.isNotBlank()) { "Android CLI path must not be blank." }
  }
}

internal data class CliCommandResult(val exitCode: Int, val stdout: String, val stderr: String)

/**
 * Reserves (when [RemoteDeviceSpec.device] is specified) and connects to a remote physical device using `android device remote`, exposing
 * its `localhost:<port>` ADB serial.
 *
 * [close] disconnects only if this instance established the connection, and removes the reservation only if this instance created it
 * (pre-existing reservations reused by `android device remote create` or passed via [RemoteDeviceSpec.reservationId] are left intact).
 */
internal class RemoteDeviceConnection
private constructor(
  private val spec: RemoteDeviceSpec,
  private val runCommand: (args: List<String>, timeout: Duration) -> CliCommandResult,
) : AutoCloseable {
  constructor(spec: RemoteDeviceSpec) : this(spec, { args, timeout -> runAndroidCliCommand(spec.androidCliPath, args, timeout) })

  private var reservationId: String? = null
  private var createdByConnection: Boolean = false
  private var connectedByConnection: Boolean = false
  private var closed: Boolean = false

  fun connect(): String {
    check(reservationId == null && !closed) { "RemoteDeviceConnection has already been used." }
    val id =
      if (spec.reservationId != null) {
        spec.reservationId
      } else {
        val device = checkNotNull(spec.device)
        val existingIds = listReservationIds()
        val createdId = createReservation(device)
        createdByConnection = createdId !in existingIds
        createdId
      }
    // Record immediately after creating/selecting so close() cleans up a newly created reservation even if connect fails.
    reservationId = id
    val (port, connected) = connectReservation(id)
    connectedByConnection = connected
    return "localhost:$port"
  }

  override fun close() {
    if (closed) {
      return
    }
    closed = true
    val id = reservationId ?: return
    val failures = mutableListOf<Throwable>()
    if (connectedByConnection) {
      connectedByConnection = false
      runCatching { disconnectReservation(id) }.onFailure(failures::add)
    }
    if (createdByConnection) {
      createdByConnection = false
      runCatching { removeReservation(id) }.onFailure(failures::add)
    }
    if (failures.isNotEmpty()) {
      val first = failures.first()
      failures.drop(1).forEach(first::addSuppressed)
      throw first
    }
  }

  private fun buildRemoteArgs(vararg subcommandArgs: String): List<String> = buildList {
    add("device")
    add("remote")
    addAll(subcommandArgs)
    spec.project?.let { add("--project=$it") }
  }

  private fun listReservationIds(): Set<String> {
    val result = runCommand(buildRemoteArgs("list", "--short"), CLI_COMMAND_TIMEOUT)
    val stdout = stripAnsi(result.stdout)
    if (result.exitCode == 0) {
      return stdout.lineSequence().map(String::trim).filter(RESERVATION_ID_REGEX::matches).toSet()
    }
    if (result.exitCode == 1 && NO_RESERVATIONS_MESSAGE in stdout) {
      return emptySet()
    }
    error(formatFailure("list remote device reservations", result))
  }

  private fun createReservation(device: String): String {
    val result = runCommand(buildRemoteArgs("create", device, "--connect=false"), CLI_COMMAND_TIMEOUT)
    val stdout = stripAnsi(result.stdout)
    check(result.exitCode == 0) { formatFailure("create remote device reservation for '$device'", result) }
    return NEW_RESERVATION_REGEX.find(stdout)?.groupValues?.get(1)
      ?: error("Could not parse reservation ID from 'android device remote create' output:\n${formatOutput(result)}")
  }

  private fun connectReservation(id: String): Pair<Int, Boolean> {
    val result = runCommand(buildRemoteArgs("connect", id), CLI_CONNECT_TIMEOUT)
    val stdout = stripAnsi(result.stdout)
    if (result.exitCode == 0) {
      val portText =
        CONNECTED_PORT_REGEX.find(stdout)?.groupValues?.get(1)
          ?: error("Could not parse connected port from 'android device remote connect' output:\n${formatOutput(result)}")
      return parsePort(portText, result) to true
    }
    val alreadyConnected = ALREADY_CONNECTED_REGEX.find(stdout)
    if (alreadyConnected != null && alreadyConnected.groupValues[1] == id) {
      return parsePort(alreadyConnected.groupValues[2], result) to false
    }
    error(formatFailure("connect to remote device reservation '$id'", result))
  }

  private fun disconnectReservation(id: String) {
    val result = runCommand(buildRemoteArgs("disconnect", id), CLI_COMMAND_TIMEOUT)
    check(result.exitCode == 0) { formatFailure("disconnect remote device reservation '$id'", result) }
  }

  private fun removeReservation(id: String) {
    val result = runCommand(buildRemoteArgs("remove", id), CLI_COMMAND_TIMEOUT)
    check(result.exitCode == 0) { formatFailure("remove remote device reservation '$id'", result) }
  }

  companion object {
    @TestOnly
    internal fun createForTest(
      spec: RemoteDeviceSpec,
      runCommand: (args: List<String>, timeout: Duration) -> CliCommandResult,
    ): RemoteDeviceConnection = RemoteDeviceConnection(spec, runCommand)
  }
}

internal fun resolveUserHome(env: Map<String, String>, testTmpDir: String?, userHomeProperty: String?): String? {
  val currentHome = env["HOME"]?.trim().orEmpty()
  val normalizedTmpDir = testTmpDir?.trim()?.takeIf { it.isNotEmpty() }?.let { Path.of(it).toAbsolutePath().normalize() }
  val isBazelTmpHome = currentHome.isEmpty() || currentHome == "\$TEST_TMPDIR" || isSameOrUnder(currentHome, normalizedTmpDir)
  if (!isBazelTmpHome) {
    return currentHome
  }
  val propertyHome = userHomeProperty?.trim().orEmpty()
  if (propertyHome.isNotEmpty() && !isSameOrUnder(propertyHome, normalizedTmpDir) && Files.isDirectory(Path.of(propertyHome))) {
    return propertyHome
  }
  return null
}

private fun isSameOrUnder(candidate: String, root: Path?): Boolean {
  if (root == null) {
    return false
  }
  return Path.of(candidate).toAbsolutePath().normalize().startsWith(root)
}

internal fun resolveAndroidCliExecutable(androidCliPath: String, pathEnv: String?, userHome: String?): String {
  if (androidCliPath != DEFAULT_ANDROID_CLI) {
    return androidCliPath
  }
  if (!pathEnv.isNullOrBlank()) {
    for (entry in pathEnv.split(File.pathSeparatorChar)) {
      if (entry.isBlank()) {
        continue
      }
      val candidate = Path.of(entry, DEFAULT_ANDROID_CLI)
      if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
        return candidate.toString()
      }
    }
  }
  if (!userHome.isNullOrBlank()) {
    val localInstall = Path.of(userHome, ".local", "bin", DEFAULT_ANDROID_CLI)
    if (Files.isRegularFile(localInstall) && Files.isExecutable(localInstall)) {
      return localInstall.toString()
    }
  }
  return androidCliPath
}

private fun runAndroidCliCommand(androidCliPath: String, args: List<String>, timeout: Duration): CliCommandResult {
  val processBuilder = ProcessBuilder()
  val env = processBuilder.environment()
  env["NO_COLOR"] = "1"
  env["ANDROID_ADB_SERVER_PORT"] = ADB_SERVER_PORT.toString()
  val effectiveHome =
    resolveUserHome(env, System.getenv("TEST_TMPDIR"), System.getProperty("user.home"))
      ?: error(
        "HOME is unset or under TEST_TMPDIR; pass --test_env=HOME so the android CLI can be located and read its configuration and login " +
          "credentials."
      )
  env["HOME"] = effectiveHome
  val executable = resolveAndroidCliExecutable(androidCliPath, env["PATH"], effectiveHome)
  processBuilder.command(listOf(executable) + args)
  val process =
    try {
      processBuilder.start()
    } catch (e: IOException) {
      throw IllegalStateException(
        "Failed to launch Android CLI '$executable'. Install it (for example via 'bazel run //tools/vendor/google/android-cli:install') " +
          "or pass SCREEN_SHARING_AGENT_TEST_ANDROID_CLI=<path>.",
        e,
      )
    }
  process.outputStream.close()
  val stdoutBuffer = ByteArrayOutputStream()
  val stderrBuffer = ByteArrayOutputStream()
  val stdoutThread = startStreamReader(process.inputStream, stdoutBuffer, "android-cli-stdout")
  val stderrThread = startStreamReader(process.errorStream, stderrBuffer, "android-cli-stderr")
  val finished = process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
  if (!finished) {
    process.destroyForcibly()
    process.waitFor(5, TimeUnit.SECONDS)
    stdoutThread.join(1_000)
    stderrThread.join(1_000)
    val partial = CliCommandResult(-1, stdoutBuffer.toString(StandardCharsets.UTF_8), stderrBuffer.toString(StandardCharsets.UTF_8))
    throw TimeoutException("Timed out after $timeout running '$executable ${args.joinToString(" ")}':\n${formatOutput(partial)}")
  }
  stdoutThread.join(5_000)
  stderrThread.join(5_000)
  return CliCommandResult(
    process.exitValue(),
    stdoutBuffer.toString(StandardCharsets.UTF_8),
    stderrBuffer.toString(StandardCharsets.UTF_8),
  )
}

internal fun startStreamReader(stream: InputStream, target: ByteArrayOutputStream, name: String): Thread =
  Thread(
      {
        runCatching {
          stream.use { input ->
            val chunk = ByteArray(4096)
            while (true) {
              val bytesRead = input.read(chunk)
              if (bytesRead < 0) {
                break
              }
              target.write(chunk, 0, bytesRead)
            }
          }
        }
      },
      name,
    )
    .apply {
      isDaemon = true
      start()
    }

private fun stripAnsi(text: String): String = ANSI_ESCAPE_REGEX.replace(text, "")

private fun parsePort(portText: String, result: CliCommandResult): Int {
  val port = portText.toIntOrNull()
  check(port != null && port in 1..65535) { "Invalid port '$portText' reported by android CLI:\n${formatOutput(result)}" }
  return port
}

private fun formatFailure(action: String, result: CliCommandResult): String =
  "Failed to $action (exit ${result.exitCode}):\n${formatOutput(result)}"

private fun formatOutput(result: CliCommandResult): String {
  val stdout = stripAnsi(result.stdout).trim()
  val stderr = stripAnsi(result.stderr).trim()
  return buildString {
    if (stdout.isNotEmpty()) {
      appendLine("stdout:\n$stdout")
    }
    if (stderr.isNotEmpty()) {
      appendLine("stderr:\n$stderr")
    }
    if (isEmpty()) {
      append("(no output)")
    }
  }
    .trimEnd()
}
