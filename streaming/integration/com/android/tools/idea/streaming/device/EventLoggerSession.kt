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
package com.android.tools.idea.streaming.device

import com.android.adblib.AdbFailResponseException
import com.android.adblib.DeviceSelector
import com.android.adblib.SocketSpec
import com.android.adblib.withErrorTimeout
import com.android.tools.idea.adblib.AdbLibApplicationService
import com.android.tools.testlib.TestLogger
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.toJavaDuration
import kotlinx.coroutines.runBlocking

private const val APP_PKG = "com.android.tools.eventlogger"
private const val ACTIVITY = "EventLoggingActivity"
private const val NO_ANIMATIONS = 65536 // Intent.FLAG_ACTIVITY_NO_ANIMATION
private const val STOP_COMMAND = "am force-stop $APP_PKG"
private const val EVENT_LOGGER_START_MAX_RETRIES = 3

/** Long timeout for longer device operations like app installation. */
internal val LONG_DEVICE_OPERATION_TIMEOUT = 30.seconds

/** Short timeout for fast device operations like clearing cache. */
internal val SHORT_DEVICE_OPERATION_TIMEOUT = 10.seconds

/**
 * Starts the event logger app on the device identified by [deviceSerial], runs [block] against the stream of events logged by the app, and
 * then stops the app.
 *
 * @param textInput if true, the app shows a text field that has input focus, and logs the contents of the field every time it changes
 * @param colorQuadrants if true, the app paints four solid-color quadrants (red, green, blue, yellow) filling the screen
 * @param logClipboard if true, the app logs clipboard text whenever the device clipboard changes while the app is focused
 * @param setClipboard if non-null, the app writes this text to the device clipboard once focused
 * @param displayId if non-null, launches the activity on the specified display via `am start --display`
 * @param useExplicitReversePort if true, passes the host's ephemeral port instead of `tcp:0` as the device-side reverse-forward port
 *   (Direct Access's `adb-proxy` `ReverseForwardStream` echoes `"0"` for `tcp:0` instead of the port assigned by `ServerSocket(0)`)
 */
internal fun runEventLogger(
  deviceSerial: String,
  textInput: Boolean = false,
  colorQuadrants: Boolean = false,
  logClipboard: Boolean = false,
  setClipboard: String? = null,
  displayId: Int? = null,
  useExplicitReversePort: Boolean = false,
  block: EventLogStream.() -> Unit,
) {
  val extras = buildString {
    if (textInput) append(" --ez text_input true")
    if (colorQuadrants) append(" --ez color_quadrants true")
    if (logClipboard) append(" --ez log_clipboard true")
    if (setClipboard != null) append(" --es set_clipboard '$setClipboard'")
  }
  val priorFailures = mutableListOf<Throwable>()
  var attempt = 1
  while (true) {
    var started = false
    try {
      runEventLoggerOnce(deviceSerial, extras, displayId, useExplicitReversePort) {
        started = true
        block()
      }
      return
    } catch (e: Exception) {
      val failure =
        when (e) {
          is InterruptedException,
          is TimeoutException -> e
          is ReverseForwardSetupException -> e.cause
          else -> throw e
        }
      // Retry transient launch stalls (e.g. launching on a freshly added display while its home transition is still pending).
      if (started || attempt >= EVENT_LOGGER_START_MAX_RETRIES) {
        if (!started) {
          priorFailures.forEach(failure::addSuppressed)
        }
        throw failure
      }
      TestLogger.log(
        "EventLogger start attempt %d/%d failed (displayId=%s): %s",
        attempt,
        EVENT_LOGGER_START_MAX_RETRIES,
        displayId,
        failure.message,
      )
      priorFailures.add(failure)
      attempt++
    }
  }
}

private fun runEventLoggerOnce(
  deviceSerial: String,
  extras: String,
  displayId: Int?,
  useExplicitReversePort: Boolean,
  block: EventLogStream.() -> Unit,
) {
  EventLogStream().use { eventStream ->
    val session = AdbLibApplicationService.instance.session
    val device = DeviceSelector.fromSerialNumber(deviceSerial)
    val hostPort = eventStream.port
    val devicePort = runBlocking {
      session.withErrorTimeout(SHORT_DEVICE_OPERATION_TIMEOUT.toJavaDuration()) {
        if (useExplicitReversePort) {
          // Direct Access's adb-proxy ReverseForwardStream binds tcp:0 but echoes "0" instead of the assigned port. Pass the host's
          // ephemeral port explicitly; retries in runEventLogger allocate a fresh hostPort if it happens to be busy.
          val returned =
            try {
              session.deviceServices.reverseForward(device, SocketSpec.Tcp(hostPort), SocketSpec.Tcp(hostPort), rebind = true)
            } catch (e: AdbFailResponseException) {
              throw ReverseForwardSetupException(e)
            }
          check(returned == null || returned == hostPort.toString()) {
            "Unexpected ADB reverse forward port '$returned' for requested port $hostPort on $deviceSerial"
          }
          hostPort
        } else {
          // Pass rebind = true (matching `adb reverse` without `--no-rebind`): the ADB host server keys reverse forwards by the literal
          // "tcp:0" string, so a second `norebind` call skips allowlisting the new local port while adbd still opens it, crashing the
          // server.
          val returned =
            checkNotNull(session.deviceServices.reverseForward(device, SocketSpec.Tcp(0), SocketSpec.Tcp(hostPort), rebind = true)) {
              "ADB reverse forward did not return a device port on $deviceSerial"
            }
          val port = returned.toIntOrNull()
          check(port != null && port in 1..65535) {
            "ADB reverse forward returned invalid device port '$returned' on $deviceSerial " +
              "(if targeting a remote device, use SCREEN_SHARING_AGENT_TEST_REMOTE_DEVICE or SCREEN_SHARING_AGENT_TEST_REMOTE_RESERVATION)."
          }
          port
        }
      }
    }
    var primaryFailure: Throwable? = null
    try {
      val displayOption = if (displayId != null) "--display $displayId " else ""
      val expectedLine = "Starting: Intent { flg=0x${NO_ANIMATIONS.toString(16)} cmp=$APP_PKG/.$ACTIVITY (has extras) }"
      val startOutput =
        runCheckedAdbShellCommand(
          deviceSerial,
          "am start $displayOption-n $APP_PKG/.$ACTIVITY -f $NO_ANIMATIONS --ei port $devicePort$extras",
          LONG_DEVICE_OPERATION_TIMEOUT,
        )
      check(startOutput.lineSequence().any { it.trim() == expectedLine }) {
        "Unexpected 'am start' output for $APP_PKG/.$ACTIVITY on $deviceSerial: ${startOutput.trim()}"
      }
      if (displayId != null) {
        eventStream.waitForLog(".*: DISPLAY: $displayId", SHORT_DEVICE_OPERATION_TIMEOUT)
      }
      eventStream.waitForLog(".*: FOCUSED", SHORT_DEVICE_OPERATION_TIMEOUT)
      eventStream.block()
    } catch (t: Throwable) {
      primaryFailure = t
      throw t
    } finally {
      val stopFailure = runCatching {
        runCheckedAdbShellCommand(deviceSerial, STOP_COMMAND, SHORT_DEVICE_OPERATION_TIMEOUT)
      }
        .exceptionOrNull()
      val reverseFailure = runCatching {
        runBlocking {
          session.withErrorTimeout(SHORT_DEVICE_OPERATION_TIMEOUT.toJavaDuration()) {
            session.deviceServices.reverseKillForward(device, SocketSpec.Tcp(devicePort))
          }
        }
      }
        .exceptionOrNull()
      val teardownFailures = listOfNotNull(stopFailure, reverseFailure)
      if (primaryFailure != null) {
        teardownFailures.forEach(primaryFailure::addSuppressed)
      } else if (teardownFailures.isNotEmpty()) {
        val first = teardownFailures.first()
        teardownFailures.drop(1).forEach(first::addSuppressed)
        throw first
      }
    }
  }
}

private class ReverseForwardSetupException(override val cause: AdbFailResponseException) : Exception(cause)

/** Receives events logged by the event logger app through a loopback TCP socket. */
internal class EventLogStream : AutoCloseable {
  // Use the default backlog so a recreated activity can connect before the previous instance's socket closes.
  private val serverSocket = ServerSocket(0, 0, InetAddress.getLoopbackAddress())
  private val queue = LinkedBlockingQueue<String>()
  @Volatile private var closed = false
  @Volatile private var clientSocket: Socket? = null
  private val readerThread =
    Thread(
        {
          try {
            // Keep accepting until close() so activity recreation (e.g. asynchronous runtime resource overlay updates) can reconnect.
            while (!closed) {
              val socket = serverSocket.accept()
              clientSocket = socket
              if (closed) {
                socket.close()
                return@Thread
              }
              try {
                socket.use { accepted ->
                  BufferedReader(InputStreamReader(accepted.getInputStream(), Charsets.UTF_8)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                      queue.put(line)
                      line = reader.readLine()
                    }
                  }
                }
              } catch (_: IOException) {
                // Connection reset or closed; accept a reconnected instance if the stream is still open.
              } finally {
                clientSocket = null
              }
            }
          } catch (_: IOException) {
            // Server socket closed during teardown.
          } finally {
            queue.offer(END_OF_STREAM)
          }
        },
        "EventLogStreamReader",
      )
      .apply {
        isDaemon = true
        start()
      }

  val port: Int
    get() = serverSocket.localPort

  /** Waits for a line matching [expectedRegex] skipping all lines preceding it. */
  fun waitForLog(expectedRegex: String, timeout: Duration) {
    waitForLogUntil(expectedRegex, TimeSource.Monotonic.markNow() + timeout, timeout)
  }

  /** Waits for lines matching [expectedRegexes] in the given order skipping all other lines, returning all consumed lines. */
  fun waitForLogs(expectedRegexes: Iterable<String>, timeout: Duration): List<String> {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    val consumed = mutableListOf<String>()
    for (regex in expectedRegexes) {
      waitForLogUntil(regex, deadline, timeout, consumed = consumed)
    }
    return consumed
  }

  /**
   * Waits for lines matching [expectedRegexes] in the given order. Unlike [waitForLogs], fails if any other line is encountered. Intended
   * for checking that no unexpected events were logged since the previous call to one of the wait methods.
   */
  fun waitForNextLogs(expectedRegexes: Iterable<String>, timeout: Duration) {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    for (regex in expectedRegexes) {
      waitForLogUntil(regex, deadline, timeout, skipOtherLines = false)
    }
  }

  private fun waitForLogUntil(
    expectedRegex: String,
    deadline: TimeSource.Monotonic.ValueTimeMark,
    timeout: Duration,
    skipOtherLines: Boolean = true,
    consumed: MutableList<String>? = null,
  ) {
    val pattern = Pattern.compile(expectedRegex)
    val seen = mutableListOf<String>()
    while (true) {
      val remaining = deadline - TimeSource.Monotonic.markNow()
      val line =
        if (remaining > Duration.ZERO) {
          queue.poll(remaining.inWholeMilliseconds.coerceAtLeast(1), TimeUnit.MILLISECONDS)
        } else {
          queue.poll()
        }
      if (line == null) {
        if (deadline - TimeSource.Monotonic.markNow() <= Duration.ZERO) {
          throw InterruptedException(
            "Time out after $timeout while waiting for line matching '$expectedRegex' in:\n${seen.joinToString("\n")}"
          )
        }
        continue
      }
      if (line == END_OF_STREAM) {
        queue.offer(END_OF_STREAM)
        throw IOException("EventLogStream closed while waiting for line matching '$expectedRegex' in:\n${seen.joinToString("\n")}")
      }
      if (pattern.matcher(line).matches()) {
        consumed?.add(line)
        return
      }
      if (!skipOtherLines) {
        throw AssertionError("Expected a line matching '$expectedRegex' but got '$line'")
      }
      consumed?.add(line)
      seen.add(line)
    }
  }

  override fun close() {
    closed = true
    try {
      serverSocket.close()
    } catch (_: IOException) {}
    try {
      clientSocket?.close()
    } catch (_: IOException) {}
  }

  companion object {
    private const val END_OF_STREAM = "\u0000"
  }
}
