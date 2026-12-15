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
package com.android.tools.profilers

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TraceDeobfuscatorTest {

  @Test
  fun resolveProguardMapReturnsMappingWhenDeployedByStudio() {
    val services =
      FakeIdeProfilerServices().apply {
        setAppDeployedByStudio(true)
        setProguardMappings(mapOf("com.example.app" to "/path/to/mapping.txt"))
      }

    val mappings = TraceDeobfuscator.resolveProguardMap(services, "com.example.app", "device-1")

    assertThat(mappings).containsExactly("com.example.app", "/path/to/mapping.txt")
    assertThat(services.lastRequestedProguardMappingDeviceSerial).isEqualTo("device-1")
    assertThat(services.lastRequestedProguardMappingPackageName).isEqualTo("com.example.app")
  }

  @Test
  fun resolveProguardMapStripsSubprocessSuffix() {
    val services =
      FakeIdeProfilerServices().apply {
        setAppDeployedByStudio(true)
        setProguardMappings(mapOf("com.example.app" to "/path/to/mapping.txt"))
      }

    val mappings = TraceDeobfuscator.resolveProguardMap(services, "com.example.app:remote", "device-1")

    assertThat(mappings).containsExactly("com.example.app", "/path/to/mapping.txt")
    assertThat(services.lastRequestedProguardMappingPackageName).isEqualTo("com.example.app")
  }

  @Test
  fun resolveProguardMapReturnsEmptyWhenNotDeployedByStudio() {
    val services =
      FakeIdeProfilerServices().apply {
        setAppDeployedByStudio(false)
        setProguardMappings(mapOf("com.example.app" to "/path/to/mapping.txt"))
      }

    assertThat(TraceDeobfuscator.resolveProguardMap(services, "com.example.app", "device-1")).isEmpty()
  }

  @Test
  fun resolveProguardMapReturnsEmptyWhenDeployedWithoutMinification() {
    val services =
      FakeIdeProfilerServices().apply {
        setAppDeployedByStudio(true)
        setProguardMappings(emptyMap())
      }

    assertThat(TraceDeobfuscator.resolveProguardMap(services, "com.example.app", "device-1")).isEmpty()
  }

  @Test
  fun resolveProguardMapStripsMultiColonSubprocessSuffix() {
    val services =
      FakeIdeProfilerServices().apply {
        setAppDeployedByStudio(true)
        setProguardMappings(mapOf("com.example.app" to "/path/to/mapping.txt"))
      }

    val mappings = TraceDeobfuscator.resolveProguardMap(services, "com.example.app:a:b", "device-1")

    assertThat(mappings).containsExactly("com.example.app", "/path/to/mapping.txt")
    assertThat(services.lastRequestedProguardMappingPackageName).isEqualTo("com.example.app")
  }

  @Test
  fun resolveProguardMapReturnsEmptyForEmptyAppNameOrDeviceSerial() {
    val services =
      FakeIdeProfilerServices().apply {
        setAppDeployedByStudio(true)
        setProguardMappings(mapOf("com.example.app" to "/path/to/mapping.txt"))
      }

    assertThat(TraceDeobfuscator.resolveProguardMap(services, "", "device-1")).isEmpty()
    assertThat(TraceDeobfuscator.resolveProguardMap(services, ":remote", "device-1")).isEmpty()
    assertThat(TraceDeobfuscator.resolveProguardMap(services, "com.example.app", "")).isEmpty()
    assertThat(services.lastRequestedProguardMappingPackageName).isNull()
  }
}
