/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.tools.idea.streaming.actions

import com.android.tools.idea.flags.StudioFlags
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup

/** This group is enabled when StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO is disabled. */
internal class EmulatorToolbarTailOrderingLegacy : DefaultActionGroup() {

  override fun update(event: AnActionEvent) {
    event.presentation.isEnabledAndVisible = !StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.get()
  }

  override fun getActionUpdateThread() = ActionUpdateThread.BGT
}
