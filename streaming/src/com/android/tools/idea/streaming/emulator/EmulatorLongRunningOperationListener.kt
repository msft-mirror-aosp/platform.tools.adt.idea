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
package com.android.tools.idea.streaming.emulator

import com.android.annotations.concurrency.UiThread
import com.intellij.util.messages.Topic
import com.intellij.util.messages.Topic.BroadcastDirection
import java.util.EventListener
import org.jetbrains.annotations.Nls

/** Listener for long-running operation indicator updates targeting an emulator. */
internal fun interface EmulatorLongRunningOperationListener : EventListener {

  /**
   * Called on the UI thread when a long-running operation starts or finishes for [emulator]. A non-null [text] shows the indicator with
   * that text; each non-null call must be paired with a null call when the operation finishes, and the indicator is hidden once all active
   * operations finish.
   */
  @UiThread fun longRunningOperationStateChanged(emulator: EmulatorController, @Nls text: String?)

  companion object {
    @Topic.AppLevel
    val TOPIC = Topic.create("Emulator long-running operation", EmulatorLongRunningOperationListener::class.java, BroadcastDirection.NONE)
  }
}
