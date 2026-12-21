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
package com.android.tools.idea.testartifacts.instrumented.testsuite.adapter

import com.android.ddmlib.IDevice
import com.android.ddmlib.IShellOutputReceiver
import com.android.sdklib.AndroidVersion
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidDevice
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidDeviceType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Unit tests for [convertIDeviceToAndroidDevice] in DdmlibUtils.kt. */
@RunWith(JUnit4::class)
class DdmlibUtilsTest {

  @Test
  fun emulatorIsConvertedWithItsAvdName() {
    val device = mockDevice(serialNumber = "emulator-5554", avdName = "Pixel_8_API_34", isEmulator = true)

    assertThat(convertIDeviceToAndroidDevice(device))
      .isEqualTo(
        AndroidDevice(
          id = "emulator-5554",
          deviceName = "Pixel_8_API_34",
          avdName = "Pixel_8_API_34",
          deviceType = AndroidDeviceType.LOCAL_EMULATOR,
          version = AndroidVersion(34),
          additionalInfo = mutableMapOf("SerialNumber" to "emulator-5554"),
        )
      )
  }

  @Test
  fun physicalDeviceWithoutAvdNameGetsEmptyNames() {
    val device = mockDevice(serialNumber = "0A1B2C3D", avdName = null, isEmulator = false)

    assertThat(convertIDeviceToAndroidDevice(device))
      .isEqualTo(
        AndroidDevice(
          id = "0A1B2C3D",
          deviceName = "",
          avdName = "",
          deviceType = AndroidDeviceType.LOCAL_PHYSICAL_DEVICE,
          version = AndroidVersion(34),
          additionalInfo = mutableMapOf("SerialNumber" to "0A1B2C3D"),
        )
      )
  }

  @Test
  fun ramIsMemTotalInDecimalGigabytes() {
    val meminfo = lines("MemFree:         1000000 kB", "MemTotal:        3884180 kB", "MemAvailable:    2000000 kB")
    val device = mockDevice(shellOutputs = mapOf("cat /proc/meminfo" to meminfo))

    assertThat(convertIDeviceToAndroidDevice(device).additionalInfo).containsEntry("RAM", "3.9 GB")
  }

  @Test
  fun ramIsOmittedWhenMemTotalIsNotInKilobytes() {
    val device = mockDevice(shellOutputs = mapOf("cat /proc/meminfo" to lines("MemTotal:        4 GB")))

    assertThat(convertIDeviceToAndroidDevice(device).additionalInfo).doesNotContainKey("RAM")
  }

  @Test
  fun ramIsOmittedWhenMemTotalIsNotANumber() {
    val device = mockDevice(shellOutputs = mapOf("cat /proc/meminfo" to lines("MemTotal:        unknown kB")))

    assertThat(convertIDeviceToAndroidDevice(device).additionalInfo).doesNotContainKey("RAM")
  }

  @Test
  fun processorListsEachModelNameOnceInFirstSeenOrder() {
    val cpuinfo =
      lines(
        "processor\t: 0",
        "model name\t: Intel(R) Xeon(R) CPU @ 2.20GHz",
        "processor\t: 1",
        "model name\t: Intel(R) Xeon(R) CPU @ 2.20GHz",
        "processor\t: 2",
        "model name\t: Intel(R) Core(TM) i7-8700 CPU @ 3.20GHz",
      )
    val device = mockDevice(shellOutputs = mapOf("cat /proc/cpuinfo" to cpuinfo))

    assertThat(convertIDeviceToAndroidDevice(device).additionalInfo)
      .containsEntry("Processor", "Intel(R) Xeon(R) CPU @ 2.20GHz\nIntel(R) Core(TM) i7-8700 CPU @ 3.20GHz")
  }

  @Test
  fun processorIsOmittedWhenCpuinfoHasNoModelName() {
    val cpuinfo = lines("Processor\t: AArch64 Processor rev 4 (aarch64)", "processor\t: 0", "Hardware\t: Qualcomm Technologies, Inc SM8150")
    val device = mockDevice(shellOutputs = mapOf("cat /proc/cpuinfo" to cpuinfo))

    assertThat(convertIDeviceToAndroidDevice(device).additionalInfo).doesNotContainKey("Processor")
  }

  @Test
  fun manufacturerAndModelComeFromSystemProperties() {
    val device =
      mockDevice(shellOutputs = mapOf("getprop ro.product.manufacturer" to lines("Google"), "getprop ro.product.model" to lines("Pixel 8")))

    val additionalInfo = convertIDeviceToAndroidDevice(device).additionalInfo

    assertThat(additionalInfo).containsEntry("Manufacturer", "Google")
    assertThat(additionalInfo).containsEntry("Model", "Pixel 8")
  }

  /** Returns a mock device whose shell prints [shellOutputs] for the given commands and nothing for other commands. */
  private fun mockDevice(
    serialNumber: String = "serial",
    avdName: String? = null,
    isEmulator: Boolean = false,
    shellOutputs: Map<String, String> = emptyMap(),
  ): IDevice {
    val device = mock<IDevice>()
    whenever(device.serialNumber).thenReturn(serialNumber)
    whenever(device.avdName).thenReturn(avdName)
    whenever(device.isEmulator).thenReturn(isEmulator)
    whenever(device.version).thenReturn(AndroidVersion(34))
    whenever(device.executeShellCommand(any(), any(), any(), any())).thenAnswer { invocation ->
      // Like ddmlib, pass the output to the receiver as raw bytes, then flush it.
      val receiver = invocation.getArgument<IShellOutputReceiver>(1)
      shellOutputs[invocation.getArgument<String>(0)]?.toByteArray(Charsets.UTF_8)?.let { receiver.addOutput(it, 0, it.size) }
      receiver.flush()
    }
    return device
  }

  private fun lines(vararg lines: String) = lines.joinToString(separator = "\n", postfix = "\n")
}
