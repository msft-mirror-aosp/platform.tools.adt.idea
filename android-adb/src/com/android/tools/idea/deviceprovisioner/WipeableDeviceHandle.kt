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
package com.android.tools.idea.deviceprovisioner

import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.intellij.openapi.project.Project

/** A DeviceHandle whose user data can be wiped. */
interface WipeableDeviceHandle : DeviceHandle {
  /** Indicates if wiping user data is enabled. */
  fun isWipeDataEnabled(): Boolean

  /**
   * Wipes the user data and snapshots of the device.
   *
   * @param project the Project to use as the root for any needed UI operations
   */
  suspend fun wipeData(project: Project? = null)
}
