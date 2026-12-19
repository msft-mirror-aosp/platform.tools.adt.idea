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
package com.android.tools.idea.streaming

import com.android.testutils.waitForCondition
import com.android.tools.asdriver.tests.AndroidSystem
import com.android.tools.testlib.Adb
import com.android.tools.testlib.Emulator
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val ADB_SERVER_PORT = 5037

internal const val PIXEL_10_PRO_XL_WIDTH = 1344
internal const val PIXEL_10_PRO_XL_HEIGHT = 2992
internal const val PIXEL_10_PRO_XL_DENSITY = 480

private val PIXEL_10_PRO_XL_AVD_CONFIG =
  mapOf(
    "hw.audioInput" to "no",
    "hw.cpu.ncore" to "4",
    "hw.device.manufacturer" to "Google",
    "hw.device.name" to "pixel_10_pro_xl",
    "hw.gps" to "no",
    "hw.lcd.density" to PIXEL_10_PRO_XL_DENSITY.toString(),
    "hw.lcd.height" to PIXEL_10_PRO_XL_HEIGHT.toString(),
    "hw.lcd.width" to PIXEL_10_PRO_XL_WIDTH.toString(),
    "hw.ramSize" to "4096",
  )

private fun isAdbPortListening(): Boolean =
  try {
    Socket(InetAddress.getLoopbackAddress(), ADB_SERVER_PORT).use { true }
  } catch (_: IOException) {
    false
  }

/**
 * Starts the ADB server and waits for it to bind port 5037 and generate `~/.android/adbkey` so neither the emulator nor subsequent ADB
 * client commands race with server startup.
 */
internal fun AndroidSystem.startAdbAndWait(timeout: Duration = 60.seconds): Adb {
  val adb = runAdb()
  try {
    val adbKey = fileSystem.home.resolve(".android/adbkey")
    waitForCondition(timeout) { Files.exists(adbKey) && Files.size(adbKey) > 0 && isAdbPortListening() }
  } catch (t: Throwable) {
    runCatching { adb.close() }.onFailure(t::addSuppressed)
    throw t
  }
  return adb
}

/** Stops the running ADB server and waits for the server process to exit and release port 5037. */
internal fun Adb.stopAndWait(timeout: Duration = 30.seconds) {
  runCommand("kill-server") { waitForProcess(timeout) }
  close()
  waitForProcess(timeout)
  waitForCondition(timeout) { !isAdbPortListening() }
}

/**
 * Starts an emulator with the given [systemImage] using a Pixel 10 Pro XL AVD configuration with extra CPU and memory, waits for boot
 * completion, and waits for ADB to see the device.
 */
internal fun AndroidSystem.startEmulator(
  adb: Adb,
  systemImage: Emulator.SystemImage,
  extraFlags: List<String> = emptyList(),
  bootTimeout: Duration = 3.minutes,
  adbTimeout: Duration = 60.seconds,
): Emulator {
  val emulator = runEmulator(systemImage, extraFlags, PIXEL_10_PRO_XL_AVD_CONFIG)
  try {
    emulator.waitForBoot(bootTimeout.inWholeSeconds, TimeUnit.SECONDS)
    adb.waitForDevice(emulator, adbTimeout)
  } catch (t: Throwable) {
    runCatching { emulator.close() }.onFailure(t::addSuppressed)
    throw t
  }
  return emulator
}

/**
 * Starts a `qemu-next` API 37.2 Pixel 10 Pro XL emulator with extra CPU and memory, waits for boot completion, and waits for ADB to see the
 * device.
 */
internal fun AndroidSystem.startQemuNextEmulator(
  adb: Adb,
  extraFlags: List<String> = emptyList(),
  bootTimeout: Duration = 3.minutes,
  adbTimeout: Duration = 60.seconds,
): Emulator = startEmulator(adb, Emulator.SystemImage.API_37_2, extraFlags, bootTimeout, adbTimeout)
