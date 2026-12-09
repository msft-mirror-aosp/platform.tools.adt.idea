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
package com.android.tools.profilers

import com.android.tools.adtui.model.AspectObserver
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingOptionsModelTest {
  val observer = AspectObserver()
  val model = RecordingOptionsModel(BuiltIns)

  @Test
  fun `cannot start concurrent recordings`() {
    assertThat(model.canStart()).isFalse()
    model.selectBuiltInOption(model.builtInOptions[0])
    assertThat(model.canStart()).isTrue()
    model.start()
    assertThat(model.isRecording).isTrue()
    assertThat(model.canStart()).isFalse()
  }

  @Test
  fun `cannot manually stop ongoing recording by default`() {
    model.selectBuiltInOption(model.builtInOptions[1])
    model.start()
    assertThat(model.isRecording).isTrue()
    assertThat(model.canStop()).isFalse()
  }

  @Test
  fun `can stop recording that has specific stop action`() {
    model.selectBuiltInOption(model.builtInOptions[2])
    model.start()
    assertThat(model.isRecording).isTrue()
    assertThat(model.canStop()).isTrue()
    model.stop()
    // Because setFinished() (which sets isRecording to false) is only called when the TraceStopStatus event
    // is received, isRecording should still be true.
    assertThat(model.isRecording).isTrue()
    // The value will eventually be false once a trace stop status even is received. This is verified by
    // other tests such as MainMemoryProfilerStageTest's testToggleNativeAllocationRecordingChangesIsRecordingState()
    // test as well as CpuProfilerStageTest's receivingTraceStopStatusEventSetsRecordingToFinished() test.
  }

  @Test
  fun `selecting builtin option updates current selection`() =
    model.builtInOptions.forEach {
      model.selectBuiltInOption(it)
      assertThat(model.selectedOption).isEqualTo(it)
    }

  @Test
  fun `starting and stopping recording performs the actions`() {
    var state = ""
    var recording = false
    val option = RecordingOption("My option", "My option desc", { state = "Recording" }, { state = "Attempted to stop" })
    model.addBuiltInOptions(option)
    model.selectBuiltInOption(option)
    model.addDependency(observer).onChange(RecordingOptionsModel.Aspect.RECORDING_CHANGED) { recording = model.isRecording }

    assertThat(state).isEqualTo("")
    model.start()
    assertThat(state).isEqualTo("Recording")
    assertThat(recording).isTrue()
    model.stop()
    assertThat(state).isEqualTo("Attempted to stop")
    // Because setFinished() (which sets isRecording to false) is only called when the TraceStopStatus event
    // is received, isRecording should still be true.
    assertThat(recording).isTrue()
    // The value will eventually be false once a trace stop status even is received. This is verified by
    // other tests such as MainMemoryProfilerStageTest's testToggleNativeAllocationRecordingChangesIsRecordingState()
    // test as well as CpuProfilerStageTest's receivingTraceStopStatusEventSetsRecordingToFinished() test.
  }

  @Test
  fun `setting recording finished triggers observers`() {
    var recording = false
    model.selectBuiltInOption(model.builtInOptions[0])
    model.addDependency(observer).onChange(RecordingOptionsModel.Aspect.RECORDING_CHANGED) { recording = model.isRecording }

    assertThat(recording).isFalse()
    model.start()
    assertThat(recording).isTrue()
    model.setFinished()
    assertThat(recording).isFalse()
  }

  companion object {
    val BuiltIns =
      arrayOf(
        RecordingOption("Built in 1", "Description 1", {}),
        RecordingOption("Built in 2", "Description 2", {}),
        RecordingOption("Built in 3", "Description 3", {}, {}),
      )
  }
}
