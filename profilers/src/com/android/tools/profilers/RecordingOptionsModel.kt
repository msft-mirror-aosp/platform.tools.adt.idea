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

import com.android.tools.adtui.model.AspectModel
import java.util.Collections

class RecordingOptionsModel : AspectModel<RecordingOptionsModel.Aspect>() {
  var isRecording = false
    private set

  var selectedOption: RecordingOption? = null
    private set

  // 'builtInOptionList' contains the built-in task configurations.
  private val builtInOptionList = mutableListOf<RecordingOption>()
  val builtInOptions: List<RecordingOption>
    get() = Collections.unmodifiableList(builtInOptionList)

  // Map each option that's not currently ready to a message explaining why
  // This is also the source of truth regarding whether option is ready
  private val notReadyOptions = mutableMapOf<RecordingOption, String>()

  fun selectBuiltInOption(opt: RecordingOption) {
    require(opt in builtInOptionList)
    if (opt != selectedOption) {
      require(!isRecording)
      selectedOption = opt
    }
  }

  fun canStop() = isRecording && selectedOption?.stopAction != null

  fun canStart() = !isRecording && selectedOption != null && selectedOption !in notReadyOptions

  fun start() {
    require(canStart()) { "Cannot record while another session is on-going" }
    selectedOption!!.startAction.run()
    setRecording()
  }

  fun stop() {
    if (canStop()) {
      selectedOption?.stopAction?.run()
    }
  }

  fun setRecording() {
    if (!isRecording) {
      isRecording = true
      changed(Aspect.RECORDING_CHANGED)
    }
  }

  fun setFinished() {
    if (isRecording) {
      isRecording = false
      changed(Aspect.RECORDING_CHANGED)
    }
  }

  fun addBuiltInOptions(vararg options: RecordingOption) {
    builtInOptionList.addAll(options)
  }

  fun setOptionNotReady(opt: RecordingOption, message: String) {
    require(opt in builtInOptions) { "Option must be added with addBuiltInOptions() before marking it not ready" }
    notReadyOptions[opt] = message
  }

  enum class Aspect {
    RECORDING_CHANGED
  }

  companion object {
    operator fun invoke(builtInRecordings: Array<RecordingOption>) = RecordingOptionsModel().apply { addBuiltInOptions(*builtInRecordings) }
  }
}

open class RecordingOption
@JvmOverloads
constructor(val title: String, val description: String, val startAction: Runnable, val stopAction: Runnable? = null) {
  override fun toString() = title
}
