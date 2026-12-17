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
package com.android.tools.idea.compose.meshgradient.components

import androidx.compose.runtime.compositionLocalOf
import com.intellij.util.ui.accessibility.AccessibleAnnouncerUtil
import java.awt.KeyboardFocusManager
import javax.accessibility.Accessible
import kotlin.time.Duration.Companion.milliseconds

/** Delay before announcing an active input validation error to screen readers, avoiding per-keystroke chatter while typing. */
internal val ERROR_ANNOUNCEMENT_DELAY = 700.milliseconds

/**
 * Announces transient status updates and validation errors to the platform screen reader. Tests override this local to capture spoken
 * messages without requiring an active OS assistive technology client.
 */
internal val LocalAccessibilityAnnouncer = compositionLocalOf<(String) -> Unit> { ::announceWithPlatformScreenReader }

private fun announceWithPlatformScreenReader(message: String) {
  if (message.isBlank() || !AccessibleAnnouncerUtil.isAnnouncingAvailable()) return
  val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager()?.focusOwner as? Accessible
  AccessibleAnnouncerUtil.announce(owner, message, /* interruptCurrentOutput= */ false)
}
