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
package com.android.tools.idea.automatedupdates

import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service

/** Persistent application-level settings for Android Studio automated updates. */
@Service
@State(
  name = "AutomatedUpdatesSettings",
  storages = [Storage("automatedUpdates.xml", roamingType = RoamingType.DISABLED)],
)
class AutomatedUpdatesSettings : SimplePersistentStateComponent<AutomatedUpdatesSettings.State>(State()) {
  var isAutomatedUpdatesEnabled: Boolean
    get() = state.isAutomatedUpdatesEnabled
    set(value) {
      state.isAutomatedUpdatesEnabled = value
    }

  class State : BaseState() {
    var isAutomatedUpdatesEnabled: Boolean by property(false)
  }

  companion object {
    @JvmStatic fun getInstance(): AutomatedUpdatesSettings = service()
  }
}
