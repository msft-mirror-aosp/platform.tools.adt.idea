/*
 * Copyright (C) 2021 The Android Open Source Project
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

#pragma once

#include <android/native_window.h>

#include <optional>
#include <vector>

#include "accessors/display_info.h"
#include "accessors/virtual_display.h"
#include "concurrent_list.h"
#include "jvm.h"

namespace screensharing {

// Provides access to the android.hardware.display.IDisplayManager.getDisplayInfo method.
class DisplayManager {
public:
  struct DisplayListener {
    virtual void OnDisplayAdded(int32_t display_id) = 0;
    virtual void OnDisplayRemoved(int32_t display_id) = 0;
    virtual void OnDisplayChanged(int32_t display_id) = 0;
    virtual ~DisplayListener() = default;
  };

  // If the requested display does not exist or the query fails, returns a DisplayInfo with zero logical_size.
  static DisplayInfo GetDisplayInfo(Jni jni, int32_t display_id);
  // Returns std::nullopt if the display-ID query fails.
  static std::optional<std::vector<int32_t>> GetDisplayIds(Jni jni);
  // Returns true if DisplayManagerService may defer DisplayListener callbacks for SHELL_UID,
  // requiring periodic display polling and bypassing DisplayManagerGlobal's display-ID cache (b/597878155).
  static bool NeedsDisplayPolling();
  static void AddDisplayListener(Jni jni, DisplayListener* listener);
  static void RemoveDisplayListener(DisplayListener* listener);
  static void RemoveAllDisplayListeners();

  static void OnDisplayAdded(Jni jni, int32_t display_id);
  static void OnDisplayChanged(Jni jni, int32_t display_id);
  static void OnDisplayRemoved(Jni jni, int32_t display_id);

  // Requires API 34+.
  static VirtualDisplay CreateVirtualDisplay(
      Jni jni, const char* name, int32_t width, int32_t height, int32_t display_id, ANativeWindow* surface);

  DisplayManager() = delete;

private:
  static void InitializeStatics(Jni jni);

  // DisplayManagerGlobal class.
  static JClass display_manager_global_class_;
  static JObject display_manager_global_;
  static JObject display_manager_service_;
  static jmethodID get_display_info_method_;
  static jmethodID get_display_ids_method_;
  // DisplayInfo class.
  static jfieldID logical_width_field_;
  static jfieldID logical_height_field_;
  static jfieldID logical_density_dpi_field_;
  static jfieldID rotation_field_;
  static jfieldID layer_stack_field_;
  static jfieldID flags_field_;
  static jfieldID type_field_;
  static jfieldID state_field_;
  // DisplayManager class.
  static JClass display_manager_class_;
  static jmethodID create_virtual_display_method_;

  // List of display listeners.
  static ConcurrentList<DisplayListener> display_listeners_;

  DISALLOW_COPY_AND_ASSIGN(DisplayManager);
};

}  // namespace screensharing
