/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.profilers.cpu.config

import com.android.sdklib.AndroidVersion
import com.android.tools.adtui.model.AspectObserver
import com.android.tools.adtui.model.FakeTimer
import com.android.tools.idea.transport.faketransport.FakeGrpcChannel
import com.android.tools.idea.transport.faketransport.FakeTransportService
import com.android.tools.profiler.proto.Common.Device
import com.android.tools.profilers.FakeIdeProfilerServices
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.StudioProfilers
import com.android.tools.profilers.cpu.CpuProfilerAspect
import com.android.tools.profilers.cpu.CpuProfilerStage
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class CpuProfilerConfigModelTest {
  private val myTimer = FakeTimer()
  private val myServices = FakeIdeProfilerServices()
  private var myProfilers: StudioProfilers? = null
  private var myProfilerStage: CpuProfilerStage? = null
  private var model: CpuProfilerConfigModel? = null

  @get:Rule var myGrpcChannel = FakeGrpcChannel("CpuProfilerConfigModelTest", FakeTransportService(myTimer))

  @Before
  fun setup() {
    myProfilers = StudioProfilers(ProfilerClient(myGrpcChannel.channel), myServices, myTimer)
    myProfilerStage = CpuProfilerStage(myProfilers!!)
    model = CpuProfilerConfigModel(myProfilers!!, myProfilerStage!!)
  }

  @Test
  fun taskProfilingConfigValueAfterUpdateProfilingConfigForP() {
    setDevice(AndroidVersion.VersionCodes.P)
    // Before updateProfilingConfigurations
    assertThat(model!!.taskProfilingConfigurations).hasSize(0)

    // After updateProfilingConfigurations
    model!!.updateProfilingConfigurations()
    assertThat(model!!.taskProfilingConfigurations).hasSize(4)
    assertThat(model!!.taskProfilingConfigurations[0].name).isEqualTo(FakeIdeProfilerServices.ART_INSTRUMENTED_CONFIG.name)
    assertThat(model!!.taskProfilingConfigurations[1].name).isEqualTo(FakeIdeProfilerServices.SIMPLEPERF_CONFIG.name)
    assertThat(model!!.taskProfilingConfigurations[2].name).isEqualTo(FakeIdeProfilerServices.PERFETTO_NATIVE_ALLOCATIONS_CONFIG.name)
    assertThat(model!!.taskProfilingConfigurations[3].name).isEqualTo(FakeIdeProfilerServices.PERFETTO_SYSTEM_TRACE_CONFIG.name)
  }

  @Test
  fun taskProfilingConfigValueAfterUpdateProfilingConfigForM() {
    setDevice(AndroidVersion.VersionCodes.M)
    // Before updateProfilingConfigurations
    assertThat(model!!.taskProfilingConfigurations).hasSize(0)

    // After updateProfilingConfigurations
    model!!.updateProfilingConfigurations()
    assertThat(model!!.taskProfilingConfigurations).hasSize(4)
    assertThat(model!!.taskProfilingConfigurations[0].name).isEqualTo(FakeIdeProfilerServices.ART_INSTRUMENTED_CONFIG.name)
    assertThat(model!!.taskProfilingConfigurations[1].name).isEqualTo(FakeIdeProfilerServices.SIMPLEPERF_CONFIG.name)
    assertThat(model!!.taskProfilingConfigurations[2].name).isEqualTo(FakeIdeProfilerServices.PERFETTO_NATIVE_ALLOCATIONS_CONFIG.name)
    assertThat(model!!.taskProfilingConfigurations[3].name).isEqualTo(FakeIdeProfilerServices.ATRACE_CONFIG.name)
  }

  @Test
  fun profilingConfigIsNotPickedByUpdate() {
    setDevice(AndroidVersion.VersionCodes.O)
    model!!.updateProfilingConfigurations()
    assertFailsWith<NullPointerException> { model!!.profilingConfiguration }
  }

  @Test
  fun aspectFiredWhenSettingProfilingConfig() {
    val observer = AspectObserver()
    var aspectCalled = false
    myProfilerStage!!.aspect.addDependency(observer).onChange(CpuProfilerAspect.PROFILING_CONFIGURATION, { aspectCalled = true })
    model!!.profilingConfiguration = ArtInstrumentedConfigurationLegacy("cfg")
    assertThat(aspectCalled).isTrue()
  }

  private fun setDevice(featureLevel: Int) {
    val device = Device.newBuilder().setFeatureLevel(featureLevel).setSerial("TestSerial").setState(Device.State.ONLINE).build()
    myProfilers?.setProcess(device, null)
  }
}
