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

#include "controller.h"

#include <algorithm>
#include <android/keycodes.h>
#include <poll.h>
#include <regex>
#include <sys/socket.h>

#include "accessors/device_state_manager.h"
#include "accessors/display_control.h"
#include "accessors/key_event.h"
#include "accessors/motion_event.h"
#include "accessors/surface_control.h"
#include "accessors/xr_simulated_input_event_manager.h"
#include "agent.h"
#include "flags.h"
#include "jvm.h"
#include "log.h"
#include "settings.h"
#include "shell_command_executor.h"
#include "socket_reader.h"
#include "string_util.h"

namespace screensharing {

using namespace std;
using namespace std::chrono;

namespace {

constexpr int BUFFER_SIZE = 4096;
constexpr int UTF8_MAX_BYTES_PER_CHARACTER = 4;

constexpr duration SOCKET_RECEIVE_POLL_TIMEOUT = 250ms;
constexpr duration SOCKET_READ_TIMEOUT = 5s;
constexpr duration SOCKET_WRITE_TIMEOUT = 10s;
constexpr duration DISPLAY_POLLING_DURATION = 500ms;
constexpr duration DISPLAY_POLLING_INTERVAL = 500ms;

constexpr int FINGER_TOUCH_SIZE = 1;

nanoseconds UptimeNanos() {
  timespec t = { 0, 0 };
  clock_gettime(CLOCK_MONOTONIC, &t);
  return duration_cast<nanoseconds>(seconds(t.tv_sec)) + nanoseconds(t.tv_nsec);
}

// Returns the number of Unicode code points contained in the given UTF-8 string.
int Utf8CharacterCount(const string& str) {
  int count = 0;
  for (auto c : str) {
    if ((c & 0xC0) != 0x80) {
      ++count;
    }
  }
  return count;
}

bool UnicodeCompositionSupported() {
  static int state = -1;
  if (state < 0) {
    state = 0;
    if (Settings::Get(Settings::Table::SECURE, "default_input_method").rfind("com.google.android.inputmethod.latin", 0) == 0) {
      state = 1;
    }
  }
  return state != 0;
}

Point AdjustedDisplayCoordinates(int32_t x, int32_t y, const DisplayInfo& display_info) {
  auto size = display_info.NaturalSize();
  switch (display_info.rotation) {
    case 1:
      return { y, size.width - x };

    case 2:
      return { size.width - x, size.height - y };

    case 3:
      return { size.height - y, x };

    default:
      return { x, y };
  }
}

// Waits for incoming data on a socket. Returns true if new data is available, or false otherwise.
template <class T>
bool WaitForIncomingData(T timeout, int socket_fd) {
  struct pollfd fds = { socket_fd, POLLIN, 0 };
  return poll(&fds, 1, duration_cast<milliseconds>(timeout).count()) > 0;
}

bool CheckVideoSize(Size video_resolution) {
  if (video_resolution.width > 0 && video_resolution.height > 0) {
    return true;
  }
  Log::E("An attempt to set an invalid video resolution: %dx%d", video_resolution.width, video_resolution.height);
  return false;
}

mutex display_power_mutex;
vector<JObject> tokens_of_displays_turned_off;  // GUARDED_BY(display_power_mutex)

bool SetDisplayPowerMode(Jni jni, JObject&& display_token, DisplayPowerMode power_mode) {
  SurfaceControl::SetDisplayPowerMode(jni, display_token, power_mode);
  JThrowable exception = jni.GetAndClearException();
  if (exception.IsNotNull()) {
    Log::W(std::move(exception), "Unable to turn display %s", power_mode == DisplayPowerMode::POWER_MODE_OFF ? "off" : "on");
    return false;
  }
  if (power_mode == DisplayPowerMode::POWER_MODE_OFF) {
    bool already_present = false;
    for (const JObject& token : tokens_of_displays_turned_off) {
      if (jni->IsSameObject(token.ref(), display_token.ref())) {
        already_present = true;
        break;
      }
    }
    if (!already_present) {
      tokens_of_displays_turned_off.push_back(std::move(display_token).ToGlobal());
    }
  }
  Log::I("Turned display %s", power_mode == DisplayPowerMode::POWER_MODE_OFF ? "off" : "on");
  return true;
}

bool IsMirrorableDisplay(int32_t display_id, const DisplayInfo& display_info) {
  return display_info.IsValid() &&
      (display_id == PRIMARY_DISPLAY_ID || (display_info.IsOn() && (display_info.flags & DisplayInfo::FLAG_PRIVATE) == 0));
}

int32_t hover_move_count = 0;

}  // namespace

Controller::Controller(int socket_fd)
    : socket_fd_(socket_fd),
      input_stream_(SocketReader(socket_fd, duration_cast<milliseconds>(SOCKET_READ_TIMEOUT).count()), BUFFER_SIZE),
      output_stream_(SocketWriter(socket_fd, "control", duration_cast<milliseconds>(SOCKET_WRITE_TIMEOUT).count()), BUFFER_SIZE) {
  try {
    output_stream_.WriteByte('C');
    output_stream_.Flush();
  } catch (EndOfFile& e) {
    Log::D("Disconnected while writing command channel marker");
  } catch (IoException& e) {
    Log::Fatal(SOCKET_IO_ERROR, "%s", "Timed out while writing command channel marker");
  }
}

Controller::~Controller() {
  StopReceivingCommands();
  Shutdown();
  input_stream_.Close();
  output_stream_.Close();
  delete pointer_helper_;
  delete key_character_map_;
  delete virtual_keyboard_;
}

void Controller::StopReceivingCommands() {
  stopping_ = true;
}

void Controller::Shutdown() {
  if (jni_ != nullptr) {
    ControlDisplayPower(jni_, DisplayPowerMode::POWER_MODE_NORMAL);
  }
  if (device_supports_multiple_states_) {
    DeviceStateManager::RemoveDeviceStateListener(this);
  }
  if (Agent::device_type() == DeviceType::XR) {
    XrSimulatedInputManager::RemoveEnvironmentListener(this);
  }
  KeyguardManager::RemoveKeyguardLockedStateListener(this);
  // Reset the UI settings back to the state they were before any changes were made by UI settings commands.
  ui_settings_.Reset(nullptr);
}

void Controller::Initialize() {
  jni_ = Jvm::GetJni();
  pointer_helper_ = new PointerHelper(jni_);
  pointer_properties_ = pointer_helper_->NewPointerPropertiesArray(MotionEventMessage::MAX_POINTERS);
  pointer_coordinates_ = pointer_helper_->NewPointerCoordsArray(MotionEventMessage::MAX_POINTERS);

  for (int i = 0; i < MotionEventMessage::MAX_POINTERS; ++i) {
    JObject properties = pointer_helper_->NewPointerProperties();
    pointer_properties_.SetElement(i, properties);
    JObject coords = pointer_helper_->NewPointerCoords();
    pointer_coordinates_.SetElement(i, coords);
  }

  key_character_map_ = new KeyCharacterMap(jni_);

  pointer_properties_.MakeGlobal();
  pointer_coordinates_.MakeGlobal();
  if ((Agent::flags() & START_VIDEO_STREAM) != 0 && (Agent::flags() & TURN_OFF_DISPLAY_WHILE_MIRRORING) == 0) {
    WakeUpDevice();
  }

  const vector<DeviceState>& device_states = DeviceStateManager::GetSupportedDeviceStates(jni_);
  if (!device_states.empty()) {
    device_supports_multiple_states_ = true;
    DeviceStateManager::AddDeviceStateListener(this);
    int32_t device_state_identifier = DeviceStateManager::GetDeviceStateIdentifier(jni_);
    Log::D("Controller::Initialize: device_state_identifier=%d", device_state_identifier);
    SendControlMessage(SupportedDeviceStatesNotification(device_states, device_state_identifier));
    device_state_identifier_ = device_state_identifier;
  }

  DisplayManager::AddDisplayListener(jni_, this);
  if (auto displays = GetDisplays()) {
    current_displays_ = std::move(*displays);
  }
  if (DisplayManager::NeedsDisplayPolling()) {
    next_display_poll_time_ = steady_clock::now() + DISPLAY_POLLING_INTERVAL;
  }

  KeyguardManager::AddKeyguardLockedStateListener(jni_, this);

  if (Agent::device_type() == DeviceType::XR) {
    auto status = XrSimulatedInputManager::Initialize(jni_);
    xr_input_available_ = status == XrSimulatedInputManager::Status::OK;
    if (xr_input_available_) {
      XrSimulatedInputManager::AddEnvironmentListener(jni_, this);
    } else {
      SendControlMessage(XrInputUnavailableNotification(status));
    }
  }

  Agent::InitializeSessionEnvironment();
}

void Controller::InitializeVirtualKeyboard() {
  if (virtual_keyboard_ == nullptr) {
    virtual_keyboard_ = new VirtualKeyboard();
    if (!virtual_keyboard_->IsValid()) {
      Log::E("Failed to create a virtual keyboard");
    }
  }
}

VirtualTablet& Controller::GetVirtualTablet(int32_t display_id, int32_t width, int32_t height) {
  auto iter = virtual_tablets_.find(display_id);
  if (iter == virtual_tablets_.end() || iter->second->screen_width() != width || iter->second->screen_height() != height) {
    if (iter != virtual_tablets_.end()) {
      InputManager::RemovePortAssociation(jni_, iter->second->phys());
    }
    iter = virtual_tablets_.insert_or_assign(display_id, make_unique<VirtualTablet>(width, height)).first;
    InputManager::AddPortAssociation(jni_, iter->second->phys(), display_id);
  }
  return *iter->second;
}

void Controller::SendControlMessage(const ControlMessage& message) {
  message.Serialize(output_stream_);
  output_stream_.Flush();
}

void Controller::Run() {
  Log::D("Controller::Run");

  try {
    Initialize();

    while (!stopping_) {
      auto socket_timeout = SOCKET_RECEIVE_POLL_TIMEOUT;
      if (!stopping_) {
        if (max_synced_clipboard_length_ != 0) {
          SendClipboardChangedNotification();
        }
        if (device_supports_multiple_states_) {
          SendDeviceStateNotification();
        }
        if (Agent::device_type() == DeviceType::XR) {
          SendXrEnvironmentNotification();
        }
        SendLockScreenStateNotification();

        SendPendingDisplayEvents();
        if (poll_displays_until_ != steady_clock::time_point() || steady_clock::now() >= next_display_poll_time_) {
          PollDisplays();
          SendPendingDisplayEvents();
          if (poll_displays_until_ != steady_clock::time_point()) {
            socket_timeout /= 5;  // Reduce socket timeout to increase polling frequency.
          }
        }
      }

      if (input_stream_.BufferedBytesAvailable() == 0 && !WaitForIncomingData(socket_timeout, socket_fd_)) {
        continue;
      }

      int32_t message_type;
      try {
        message_type = input_stream_.ReadInt32();
      } catch (IoTimeout& e) {
        continue;
      }
      unique_ptr<ControlMessage> message = ControlMessage::Deserialize(message_type, input_stream_);
      if (!stopping_) {
        ProcessMessage(*message);
      }
    }
  } catch (EndOfFile& e) {
    Log::D("Controller::Run: End of command stream");
  } catch (IoException& e) {
    if (!stopping_) {
      Log::Fatal(SOCKET_IO_ERROR, "Error reading from command socket channel - %s", e.GetMessage().c_str());
    }
  }

  Log::D("Stopping controller");
}

void Controller::ProcessMessage(const ControlMessage& message) {
  if (message.type() != MotionEventMessage::TYPE) { // Exclude motion events from logging.
    Log::I("Controller::ProcessMessage %d", message.type());
  }
  switch (message.type()) {
    case MotionEventMessage::TYPE:
      ProcessMotionEvent((const MotionEventMessage&) message);
      break;

    case KeyEventMessage::TYPE:
      ProcessKeyboardEvent((const KeyEventMessage&) message);
      break;

    case TextInputMessage::TYPE:
      ProcessTextInput((const TextInputMessage&) message);
      break;

    case SetDeviceOrientationMessage::TYPE:
      ProcessSetDeviceOrientation((const SetDeviceOrientationMessage&) message);
      break;

    case SetMaxVideoResolutionMessage::TYPE:
      ProcessSetMaxVideoResolution((const SetMaxVideoResolutionMessage&) message);
      break;

    case StartVideoStreamMessage::TYPE:
      StartVideoStream((const StartVideoStreamMessage&) message);
      break;

    case StopVideoStreamMessage::TYPE:
      StopVideoStream((const StopVideoStreamMessage&) message);
      break;

    case StartAudioStreamMessage::TYPE:
      StartAudioStream((const StartAudioStreamMessage&) message);
      break;

    case StopAudioStreamMessage::TYPE:
      StopAudioStream((const StopAudioStreamMessage&) message);
      break;

    case StartClipboardSyncMessage::TYPE:
      StartClipboardSync((const StartClipboardSyncMessage&) message);
      break;

    case StopClipboardSyncMessage::TYPE:
      StopClipboardSync();
      break;

    case RequestDeviceStateMessage::TYPE:
      RequestDeviceState((const RequestDeviceStateMessage&) message);
      break;

    case XrRotationMessage::TYPE:
      ProcessXrRotation((const XrRotationMessage&) message);
      break;

    case XrTranslationMessage::TYPE:
      ProcessXrTranslation((const XrTranslationMessage&) message);
      break;

    case XrAngularVelocityMessage::TYPE:
      ProcessXrAngularVelocity((const XrAngularVelocityMessage&) message);
      break;

    case XrVelocityMessage::TYPE:
      ProcessXrVelocity((const XrVelocityMessage&) message);
      break;

    case XrRecenterMessage::TYPE:
      XrRecenter((const XrRecenterMessage&) message);
      break;

    case XrSetPassthroughCoefficientMessage::TYPE:
      XrSetPassthroughCoefficient((const XrSetPassthroughCoefficientMessage&) message);
      break;

    case XrSetEnvironmentMessage::TYPE:
      XrSetEnvironment((const XrSetEnvironmentMessage&) message);
      break;

    case DisplayConfigurationRequest::TYPE:
      SendDisplayConfigurations((const DisplayConfigurationRequest&) message);
      break;

    case UiSettingsRequest::TYPE:
      SendUiSettings((const UiSettingsRequest&) message);
      break;

    case UiSettingsChangeRequest::TYPE:
      ChangeUiSetting((const UiSettingsChangeRequest&) message);
      break;

    case ResetUiSettingsRequest::TYPE:
      ResetUiSettings((const ResetUiSettingsRequest&) message);
      break;

    default:
      Log::Fatal(INVALID_CONTROL_MESSAGE, "Unexpected message type %d", message.type());
  }
}

void Controller::ProcessMotionEvent(const MotionEventMessage& message) {
  nanoseconds event_time = UptimeNanos();
  int32_t action = message.action();
  int32_t display_id = message.display_id();
  if (action == AMOTION_EVENT_ACTION_HOVER_MOVE && ++hover_move_count > 3) {
    Log::V("Controller::ProcessMotionEvent action:%d action_button:%d button_state:%d num_pointers:%zu is_mouse:%s display_id:%d",
           action, message.action_button(), message.button_state(), message.pointers().size(), message.is_mouse() ? "true" : "false",
           message.display_id());
  } else {
    Log::D("Controller::ProcessMotionEvent action:%d action_button:%d button_state:%d num_pointers:%zu is_mouse:%s display_id:%d",
           action, message.action_button(), message.button_state(), message.pointers().size(), message.is_mouse() ? "true" : "false",
           message.display_id());
    if (action != AMOTION_EVENT_ACTION_HOVER_MOVE) {
      hover_move_count = 0;
    }
  }

  DisplayInfo display_info = Agent::GetDisplayInfo(display_id);
  if (!display_info.IsValid()) {
    return;
  }

  // Wake up the device if the display was turned off.
  if (action == AMOTION_EVENT_ACTION_DOWN) {
    WakeUpDevice();
  }

  int32_t tool = message.is_mouse() ? AMOTION_EVENT_TOOL_TYPE_STYLUS : AMOTION_EVENT_TOOL_TYPE_FINGER;

  if ((Agent::flags() & USE_UINPUT || input_event_injection_disabled_) && Agent::feature_level() > 36) {
    // Inject event using a virtual drawing tablet.
    auto& tablet = GetVirtualTablet(display_id, display_info.logical_size.width, display_info.logical_size.height);
    switch (action) {
      case AMOTION_EVENT_ACTION_HOVER_MOVE:
        for (auto& pointer : message.pointers()) {
          bool success = tablet.WriteMotionEvent(
              pointer.pointer_id, AMOTION_EVENT_TOOL_TYPE_STYLUS, AMOTION_EVENT_ACTION_MOVE, pointer.x, pointer.y, event_time);
          if (!success) {
            Log::E("Error writing hover move event");
          }
        }
        break;
      case AMOTION_EVENT_ACTION_HOVER_ENTER:
        tablet.StartHovering(event_time);
        break;
      case AMOTION_EVENT_ACTION_HOVER_EXIT:
        tablet.StopHovering(event_time);
        break;
      case AMOTION_EVENT_ACTION_DOWN:
      case AMOTION_EVENT_ACTION_UP:
      case AMOTION_EVENT_ACTION_MOVE:
        {
          int32_t pressure = action == AMOTION_EVENT_ACTION_UP ? 0 : VirtualInputDevice::MAX_PRESSURE;
          int32_t major_axis_size = pressure == 0 ? 0 : FINGER_TOUCH_SIZE;
          for (auto& pointer: message.pointers()) {
            bool success = tablet.WriteTouchEvent(pointer.pointer_id, AMOTION_EVENT_TOOL_TYPE_STYLUS, action, pointer.x, pointer.y,
                                                  pressure, major_axis_size, event_time);
            if (!success) {
              Log::E("Error writing touch event");
            }
          }
        }
        break;
      case AMOTION_EVENT_ACTION_SCROLL:
        if (!message.pointers().empty()) {
          auto& pointer = message.pointers()[0];
          for (const auto& entry: pointer.axis_values) {
            if (entry.first == AMOTION_EVENT_AXIS_VSCROLL) {
              float amount = entry.second;
              if (amount != 0) {
                bool success = tablet.WriteVerticalScrollEvent(amount, event_time);
                if (!success) {
                  Log::E("Error writing tablet vertical scroll event");
                }
              }
            } else if (entry.first == AMOTION_EVENT_AXIS_HSCROLL) {
              float amount = entry.second;
              if (amount != 0) {
                bool success = tablet.WriteHorizontalScrollEvent(amount, event_time);
                if (!success) {
                  Log::E("Error writing tablet horizontal scroll event");
                }
              }
            }
          }
        }
        break;
      default:
        {
          auto action_code = action & AMOTION_EVENT_ACTION_MASK;
          if (action_code == AMOTION_EVENT_ACTION_POINTER_DOWN || action_code == AMOTION_EVENT_ACTION_POINTER_UP) {
            auto pointer_id = action >> AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT;
            action = action_code == AMOTION_EVENT_ACTION_POINTER_DOWN ? AMOTION_EVENT_ACTION_DOWN : AMOTION_EVENT_ACTION_UP;
            int32_t pressure = action == AMOTION_EVENT_ACTION_UP ? 0 : VirtualInputDevice::MAX_PRESSURE;
            int32_t major_axis_size = pressure == 0 ? 0 : FINGER_TOUCH_SIZE;
            for (auto& pointer : message.pointers()) {
              if (pointer.pointer_id == pointer_id) {
                bool success = tablet.WriteTouchEvent(pointer_id, AMOTION_EVENT_TOOL_TYPE_STYLUS, action, pointer.x, pointer.y,
                                                      pressure, major_axis_size, event_time);
                if (!success) {
                  Log::E("Error writing touch event");
                }
                break;
              }
            }
          }
        }
      break;
    }
  } else {
    // Inject event using InputManager.
    MotionEvent event(jni_);
    event.display_id = display_id;
    event.action = action;
    event.button_state = message.button_state();
    event.event_time_millis = duration_cast<milliseconds>(event_time).count();
    if (message.is_mouse() || action == AMOTION_EVENT_ACTION_HOVER_MOVE || message.action_button() != 0 || message.button_state() != 0) {
      // AINPUT_SOURCE_MOUSE
      // - when action_button() is non-zero, as the Android framework has special handling for mouse in performButtonActionOnTouchDown(),
      //   which opens the context menu on right click.
      // - when message.button_state() is non-zero, otherwise drag operations initiated by touch down with AINPUT_SOURCE_MOUSE will not
      //   receive mouse move events.
      event.source = AINPUT_SOURCE_MOUSE;
    } else {
      event.source = AINPUT_SOURCE_STYLUS | AINPUT_SOURCE_TOUCHSCREEN;
    }
    if (action != AMOTION_EVENT_ACTION_HOVER_MOVE && action != AMOTION_EVENT_ACTION_HOVER_ENTER &&
        action != AMOTION_EVENT_ACTION_HOVER_EXIT && action != AMOTION_EVENT_ACTION_SCROLL) {
      if (action == AMOTION_EVENT_ACTION_DOWN) {
        event.down_time_millis = event.event_time_millis;
      } else if (motion_event_start_time_ != 0 && motion_event_display_id_ == display_id) {
        event.down_time_millis = motion_event_start_time_;
      } else {
        Log::E("Motion event started with action %d instead of expected %d", action, AMOTION_EVENT_ACTION_DOWN);
        event.down_time_millis = event.event_time_millis;
      }
    }

    auto action_code = action & AMOTION_EVENT_ACTION_MASK;
    for (auto& pointer: message.pointers()) {
      JObject properties = pointer_properties_.GetElement(jni_, event.pointer_count);
      pointer_helper_->SetPointerId(properties, pointer.pointer_id);
      pointer_helper_->SetPointerToolType(properties, tool);
      JObject coordinates = pointer_coordinates_.GetElement(jni_, event.pointer_count);
      // We must clear first so that axis information from previous runs is not reused.
      pointer_helper_->ClearPointerCoords(coordinates);
      Point point = AdjustedDisplayCoordinates(pointer.x, pointer.y, display_info);
      pointer_helper_->SetPointerCoords(coordinates, point.x, point.y);
      float pressure =
          action_code == AMOTION_EVENT_ACTION_DOWN || action_code == AMOTION_EVENT_ACTION_POINTER_DOWN ||
          action_code == AMOTION_EVENT_ACTION_MOVE || action_code == AMOTION_EVENT_ACTION_UP ||
          (action_code == AMOTION_EVENT_ACTION_POINTER_UP && event.pointer_count != action >> AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT) ||
          action_code == AMOTION_EVENT_ACTION_BUTTON_PRESS || action_code == AMOTION_EVENT_ACTION_BUTTON_RELEASE ? 1 : 0;
      pointer_helper_->SetPointerPressure(coordinates, pressure);
      for (auto const& [axis, value]: pointer.axis_values) {
        pointer_helper_->SetAxisValue(coordinates, axis, value);
      }
      event.pointer_count++;
    }

    event.pointer_properties = pointer_properties_;
    event.pointer_coordinates = pointer_coordinates_;
    // InputManager doesn't allow ACTION_DOWN and ACTION_UP events with multiple pointers.
    // They have to be converted to a sequence of pointer-specific events.
    if (action == AMOTION_EVENT_ACTION_DOWN) {
      if (message.action_button()) {
        if (!InjectMotionEvent(event)) {
          return;
        }
        event.action = AMOTION_EVENT_ACTION_BUTTON_PRESS;
        event.action_button = message.action_button();
      } else {
        for (int i = 1; event.pointer_count = i, i < message.pointers().size(); i++) {
          if (!InjectMotionEvent(event)) {
            return;
          }
          event.action = AMOTION_EVENT_ACTION_POINTER_DOWN | (i << AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT);
        }
      }
    } else if (action == AMOTION_EVENT_ACTION_UP) {
      if (message.action_button()) {
        event.action = AMOTION_EVENT_ACTION_BUTTON_RELEASE;
        event.action_button = message.action_button();
        if (!InjectMotionEvent(event)) {
          return;
        }
        event.action = AMOTION_EVENT_ACTION_UP;
        event.action_button = 0;
      } else {
        for (int i = event.pointer_count; --i > 0;) {
          event.action = AMOTION_EVENT_ACTION_POINTER_UP | (i << AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT);
          pointer_helper_->SetPointerPressure(pointer_coordinates_.GetElement(jni_, i), 0);
          if (!InjectMotionEvent(event)) {
            return;
          }
          event.pointer_count = i;
        }
        event.action = AMOTION_EVENT_ACTION_UP;
      }
    }
    InjectMotionEvent(event);
  }

  if (action == AMOTION_EVENT_ACTION_UP) {
    // This event may have started an app. Update the app-level display orientation.
    Agent::SetVideoOrientation(display_id, DisplayStreamer::CURRENT_VIDEO_ORIENTATION);
  }
}

void Controller::ProcessKeyboardEvent(Jni jni, const KeyEventMessage& message) {
  InjectKeyEvent(message.action(), message.keycode(), message.meta_state(), message.display_id());
}

void Controller::ProcessTextInput(const TextInputMessage& message) {
  if (UseUInputForKeyEvents()) {
    InitializeVirtualKeyboard();
  }
  const u16string& text = message.text();
  for (uint16_t c: text) {
    JObjectArray event_array = key_character_map_->GetEvents(&c, 1);
    if (event_array.IsNull()) {
      if (UnicodeCompositionSupported()) {
        InjectUnicodeCharacter(c);
        continue;
      }
      Log::W(jni_.GetAndClearException(), "Unable to map character '\\u%04X' to key events", c);
      continue;
    }
    auto len = event_array.GetLength();
    for (int i = 0; i < len; i++) {
      JObject key_event = event_array.GetElement(i);
      if (UseUInputForKeyEvents()) {
        virtual_keyboard_->WriteKeyEvent(KeyEvent::GetKeyCode(key_event), KeyEvent::GetAction(key_event), UptimeNanos());
      } else {
        if (Log::IsEnabled(Log::Level::DEBUG)) {
          Log::D("key_event: %s", key_event.ToString().c_str());
        }
        InjectInputEvent(key_event, InputEventInjectionSync::WAIT_FOR_FINISHED);
      }
    }
  }
}

void Controller::InjectUnicodeCharacter(uint16_t c) {
  Log::D("InjectUnicodeCharacter('\\u%04X')", c);
  // Activate Unicode composition.
  InjectKeyEvent(AKEY_EVENT_ACTION_DOWN, AKEYCODE_CTRL_LEFT, AMETA_CTRL_ON, UNSPECIFIED_DISPLAY_ID);
  InjectKeyEvent(AKEY_EVENT_ACTION_DOWN, AKEYCODE_SHIFT_LEFT, AMETA_CTRL_ON | AMETA_SHIFT_ON, UNSPECIFIED_DISPLAY_ID);
  if (Agent::feature_level() >= 32) {
    // Use silent Unicode composition.
    InjectKeyEvent(AKEY_EVENT_ACTION_DOWN, AKEYCODE_ALT_LEFT, AMETA_CTRL_ON | AMETA_SHIFT_ON | AMETA_ALT_ON, UNSPECIFIED_DISPLAY_ID);
    InjectKeyEvent(KeyEventMessage::ACTION_DOWN_AND_UP, AKEYCODE_U, AMETA_CTRL_ON | AMETA_SHIFT_ON | AMETA_ALT_ON, UNSPECIFIED_DISPLAY_ID);
    InjectKeyEvent(AKEY_EVENT_ACTION_UP, AKEYCODE_ALT_LEFT, AMETA_CTRL_ON | AMETA_SHIFT_ON, UNSPECIFIED_DISPLAY_ID);
  } else {
    // Cannot use silent Unicode composition due to b/531563251.
    InjectKeyEvent(KeyEventMessage::ACTION_DOWN_AND_UP, AKEYCODE_U, AMETA_CTRL_ON | AMETA_SHIFT_ON, UNSPECIFIED_DISPLAY_ID);
  }
  InjectKeyEvent(AKEY_EVENT_ACTION_UP, AKEYCODE_SHIFT_LEFT, AMETA_CTRL_ON, UNSPECIFIED_DISPLAY_ID);
  InjectKeyEvent(AKEY_EVENT_ACTION_UP, AKEYCODE_CTRL_LEFT, 0, UNSPECIFIED_DISPLAY_ID);
  // Enter hexadecimal code of the character.
  bool significant = false;
  for (int i = 12; i >= 0; i -= 4) {
    int d = (c >> i) & 0xF;
    if (d == 0 && !significant) {
      continue;
    }
    significant = true;
    int keycode = d < 10 ? AKEYCODE_0 + d : AKEYCODE_A + d - 10;
    InjectKeyEvent(KeyEventMessage::ACTION_DOWN_AND_UP, keycode, 0, UNSPECIFIED_DISPLAY_ID);
  }
  // Finish unicode composition.
  InjectKeyEvent(KeyEventMessage::ACTION_DOWN_AND_UP, AKEYCODE_ENTER, 0, UNSPECIFIED_DISPLAY_ID);
}

void Controller::InjectKeyEvent(int32_t action, int32_t keycode, int32_t meta_state, int32_t display_id) {
  if (UseUInputForKeyEvents()) {
    InitializeVirtualKeyboard();
    nanoseconds event_time = UptimeNanos();
    virtual_keyboard_->WriteKeyEvent(keycode, action == KeyEventMessage::ACTION_DOWN_AND_UP ? AKEY_EVENT_ACTION_DOWN : action, event_time);
    if (action == KeyEventMessage::ACTION_DOWN_AND_UP) {
      virtual_keyboard_->WriteKeyEvent(keycode, AKEY_EVENT_ACTION_UP, event_time);
    }
  } else {
    KeyEvent event(jni_);
    event.event_time_millis = duration_cast<milliseconds>(UptimeNanos()).count();
    event.down_time_millis = event.event_time_millis;
    event.action = action == KeyEventMessage::ACTION_DOWN_AND_UP ? AKEY_EVENT_ACTION_DOWN : action;
    event.code = keycode;
    event.meta_state = meta_state;
    event.source = KeyCharacterMap::VIRTUAL_KEYBOARD;
    event.display_id = display_id;
    InjectKeyEvent(event);
    if (action == KeyEventMessage::ACTION_DOWN_AND_UP) {
      event.action = AKEY_EVENT_ACTION_UP;
      InjectKeyEvent(event);
    }
  }
}

void Controller::InjectKeyEvent(const KeyEvent& event) {
  JObject key_event = event.ToJava();
  if (Log::IsEnabled(Log::Level::DEBUG)) {
    Log::D("key_event: %s", key_event.ToString().c_str());
  }
  InjectInputEvent(key_event, InputEventInjectionSync::WAIT_FOR_FINISHED);
}

bool Controller::UseUInputForKeyEvents() const {
  return (Agent::flags() & USE_UINPUT || input_event_injection_disabled_) && Agent::feature_level() >= 29;
}

bool Controller::InjectMotionEvent(const MotionEvent& event) {
  JObject motion_event = event.ToJava();
  if (motion_event.IsNull()) {
    return false;  // The error has already been logged.
  }
  if (event.action == AMOTION_EVENT_ACTION_HOVER_MOVE && hover_move_count > 3 && Log::IsEnabled(Log::Level::VERBOSE)) {
    Log::V("motion_event: %s", motion_event.ToString().c_str());
  } else if (Log::IsEnabled(Log::Level::DEBUG)) {
    Log::D("motion_event: %s", motion_event.ToString().c_str());
  }

  auto action_code = event.action & AMOTION_EVENT_ACTION_MASK;
  if (Agent::device_type() == DeviceType::XR) {
    InjectXrMotionEvent(motion_event);
  } else {
    bool is_gesture_event = action_code != AMOTION_EVENT_ACTION_HOVER_MOVE &&
                            action_code != AMOTION_EVENT_ACTION_HOVER_ENTER &&
                            action_code != AMOTION_EVENT_ACTION_HOVER_EXIT &&
                            action_code != AMOTION_EVENT_ACTION_SCROLL;
    if (!InjectInputEvent(motion_event, InputEventInjectionSync::NONE, is_gesture_event ? event.display_id : -1)) {
      return false;
    }
  }
  if (action_code == AMOTION_EVENT_ACTION_DOWN) {
    motion_event_start_time_ = event.down_time_millis;
    motion_event_display_id_ = event.display_id;
    motion_event_source_ = event.source;
    motion_event_tool_type_ = event.pointer_count > 0
        ? pointer_helper_->GetPointerToolType(pointer_properties_.GetElement(jni_, 0))
        : AMOTION_EVENT_TOOL_TYPE_FINGER;
    motion_event_button_state_ = event.button_state;
    active_pointer_ids_.clear();
    for (int i = 0; i < event.pointer_count; i++) {
      active_pointer_ids_.push_back(pointer_helper_->GetPointerId(pointer_properties_.GetElement(jni_, i)));
    }
  } else if (motion_event_display_id_ == event.display_id) {
    if (action_code == AMOTION_EVENT_ACTION_POINTER_DOWN) {
      motion_event_button_state_ = event.button_state;
      int pointer_index = event.action >> AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT;
      if (pointer_index >= 0 && pointer_index < event.pointer_count) {
        int32_t pointer_id = pointer_helper_->GetPointerId(pointer_properties_.GetElement(jni_, pointer_index));
        if (std::find(active_pointer_ids_.begin(), active_pointer_ids_.end(), pointer_id) == active_pointer_ids_.end()) {
          active_pointer_ids_.push_back(pointer_id);
        }
      }
    } else if (action_code == AMOTION_EVENT_ACTION_POINTER_UP) {
      motion_event_button_state_ = event.button_state;
      int pointer_index = event.action >> AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT;
      if (pointer_index >= 0 && pointer_index < event.pointer_count) {
        int32_t pointer_id = pointer_helper_->GetPointerId(pointer_properties_.GetElement(jni_, pointer_index));
        active_pointer_ids_.erase(
            std::remove(active_pointer_ids_.begin(), active_pointer_ids_.end(), pointer_id),
            active_pointer_ids_.end());
      }
    } else if (action_code == AMOTION_EVENT_ACTION_MOVE ||
               action_code == AMOTION_EVENT_ACTION_BUTTON_PRESS ||
               action_code == AMOTION_EVENT_ACTION_BUTTON_RELEASE) {
      motion_event_button_state_ = event.button_state;
    } else if (action_code == AMOTION_EVENT_ACTION_UP || action_code == AMOTION_EVENT_ACTION_CANCEL) {
      motion_event_start_time_ = 0;
      motion_event_display_id_ = -1;
      motion_event_source_ = 0;
      motion_event_tool_type_ = 0;
      motion_event_button_state_ = 0;
      active_pointer_ids_.clear();
    }
  }
  return true;
}

void Controller::InjectCancelMotionEvent(int32_t display_id) {
  if (motion_event_start_time_ == 0 || active_pointer_ids_.empty() || motion_event_display_id_ != display_id) {
    return;
  }
  MotionEvent event(jni_);
  event.display_id = display_id;
  event.action = AMOTION_EVENT_ACTION_CANCEL;
  event.down_time_millis = motion_event_start_time_;
  event.event_time_millis = duration_cast<milliseconds>(UptimeNanos()).count();
  event.source = motion_event_source_;
  event.button_state = motion_event_button_state_;
  int32_t pointer_count = std::min<int32_t>(active_pointer_ids_.size(), MotionEventMessage::MAX_POINTERS);
  for (int i = 0; i < pointer_count; i++) {
    JObject properties = pointer_properties_.GetElement(jni_, i);
    pointer_helper_->SetPointerId(properties, active_pointer_ids_[i]);
    pointer_helper_->SetPointerToolType(properties, motion_event_tool_type_);
    JObject coordinates = pointer_coordinates_.GetElement(jni_, i);
    pointer_helper_->ClearPointerCoords(coordinates);
  }
  event.pointer_count = pointer_count;
  event.pointer_properties = pointer_properties_;
  event.pointer_coordinates = pointer_coordinates_;
  motion_event_start_time_ = 0;
  motion_event_display_id_ = -1;
  motion_event_source_ = 0;
  motion_event_tool_type_ = 0;
  motion_event_button_state_ = 0;
  active_pointer_ids_.clear();
  JObject motion_event = event.ToJava();
  if (motion_event.IsNotNull()) {
    // Pass display_id = -1 to avoid recursive cancellation if injection fails.
    InjectInputEvent(motion_event, InputEventInjectionSync::WAIT_FOR_FINISHED, -1);
  }
}

bool Controller::InjectInputEvent(const JObject& input_event, InputEventInjectionSync mode, int32_t display_id) {
  if (input_event_injection_disabled_) {
    return false;
  }
  if (!InputManager::InjectInputEvent(jni_, input_event, mode)) {
    JThrowable exception = jni_.GetAndClearException();
    if (exception.IsNotNull()) {
      Log::E("Unable to inject an input event - %s", JString::ValueOf(exception).c_str());
      // Some phones, e.g. Xiaomi Redmi Note 13 Pro, don't allow shell process to inject events.
      if (exception.GetClass().GetName(jni_) == "java.lang.SecurityException") {
        input_event_injection_disabled_ = true;
      }
    } else {
      Log::E("Unable to inject an input event %s", JString::ValueOf(input_event).c_str());
      if (display_id >= 0) {
        InjectCancelMotionEvent(display_id);  // Terminate the current gesture to prevent rejection of subsequent motion events.
      }
    }
    return false;
  }
  return true;
}

void Controller::ProcessSetDeviceOrientation(const SetDeviceOrientationMessage& message) {
  int orientation = message.orientation();
  if (orientation < 0 || orientation >= 4) {
    Log::E("An attempt to set an invalid device orientation: %d", orientation);
    return;
  }
  Agent::SetVideoOrientation(PRIMARY_DISPLAY_ID, orientation);
}

void Controller::ProcessSetMaxVideoResolution(const SetMaxVideoResolutionMessage& message) {
  if (CheckVideoSize(message.max_video_size())) {
    Agent::SetMaxVideoResolution(message.display_id(), message.max_video_size());
  }
}

void Controller::StartVideoStream(const StartVideoStreamMessage& message) {
  if (CheckVideoSize(message.max_video_size())) {
    Agent::StartVideoStream(message.display_id(), message.max_video_size());
    if ((Agent::flags() & TURN_OFF_DISPLAY_WHILE_MIRRORING) == 0) {
      WakeUpDevice();
    }
  }
}

void Controller::StopVideoStream(const StopVideoStreamMessage& message) {
  Agent::StopVideoStream(message.display_id());
}

void Controller::StartAudioStream([[maybe_unused]] const StartAudioStreamMessage& message) {
  Agent::StartAudioStream();
}

void Controller::StopAudioStream([[maybe_unused]] const StopAudioStreamMessage& message) {
  Agent::StopAudioStream();
}

void Controller::WakeUpDevice() {
  ProcessKeyboardEvent(Jvm::GetJni(), KeyEventMessage(KeyEventMessage::ACTION_DOWN_AND_UP, AKEYCODE_WAKEUP, 0, UNSPECIFIED_DISPLAY_ID));
}

bool Controller::ControlDisplayPower(Jni jni, DisplayPowerMode power_mode) {
  scoped_lock lock(display_power_mutex);
  if (power_mode == DisplayPowerMode::POWER_MODE_NORMAL) {
    while (!tokens_of_displays_turned_off.empty()) {
      JObject display_token = std::move(tokens_of_displays_turned_off.back());
      tokens_of_displays_turned_off.pop_back();
      if (!SetDisplayPowerMode(jni, std::move(display_token), power_mode)) {
        return false;
      }
    }
  } else {
    vector<int64_t> display_ids;
    if (Agent::feature_level() >= 29) {
      display_ids = DisplayControl::GetPhysicalDisplayIds(jni);
    }
    if (display_ids.empty()) {
      JObject display_token = SurfaceControl::GetInternalDisplayToken(jni);
      if (display_token.IsNull()) {
        Log::W(jni.GetAndClearException(), "Unable to find the primary display to turn it off");
        return false;
      }
      return SetDisplayPowerMode(jni, std::move(display_token), power_mode);
    } else {
      for (int64_t display_id : display_ids) {
        JObject display_token = DisplayControl::GetPhysicalDisplayToken(jni, display_id);
        if (display_token.IsNull()) {
          Log::W(jni.GetAndClearException(), "Unable to get token for display %" PRIx64, display_id);
          continue;
        }
        if (!SetDisplayPowerMode(jni, std::move(display_token), power_mode)) {
          return false;
        }
      }
    }
  }
  return true;
}

void Controller::StartClipboardSync(const StartClipboardSyncMessage& message) {
  ClipboardManager* clipboard_manager = ClipboardManager::GetInstance(jni_);
  if (Agent::flags() & TRACE_CLIPBOARD_SYNCHRONIZATION) {
    Log::D("Controller::StartClipboardSync: message.text=\"%s\" last_clipboard_text_=\"%s\" generation=%d",
           message.text().c_str(), last_clipboard_text_.c_str(), message.generation());
  }
  if (message.text() != last_clipboard_text_) {
    last_clipboard_text_ = message.text();
    clipboard_manager->SetText(last_clipboard_text_);
  }
  clipboard_generation_ = message.generation();
  bool was_stopped = max_synced_clipboard_length_ == 0;
  max_synced_clipboard_length_ = message.max_synced_length();
  if (was_stopped) {
    clipboard_changed_ = false;
    clipboard_manager->AddClipboardListener(this);
  }
}

void Controller::StopClipboardSync() {
  if (Agent::flags() & TRACE_CLIPBOARD_SYNCHRONIZATION) {
    Log::D("Controller::StopClipboardSync");
  }
  if (max_synced_clipboard_length_ != 0) {
    ClipboardManager* clipboard_manager = ClipboardManager::GetInstance(jni_);
    clipboard_manager->RemoveClipboardListener(this);
    max_synced_clipboard_length_ = 0;
    clipboard_generation_ = 0;
    last_clipboard_text_.resize(0);
  }
}

void Controller::OnPrimaryClipChanged() {
  Log::D("Controller::OnPrimaryClipChanged");
  clipboard_changed_ = true;
}

void Controller::SendClipboardChangedNotification() {
  if (!clipboard_changed_.exchange(false)) {
    return;
  }
  ClipboardManager* clipboard_manager = ClipboardManager::GetInstance(jni_);
  string text = clipboard_manager->GetText();
  if (Agent::flags() & TRACE_CLIPBOARD_SYNCHRONIZATION) {
    Log::D("Controller::SendClipboardChangedNotification: text=\"%s\" last_clipboard_text_=\"%s\" generation=%d",
           text.c_str(), last_clipboard_text_.c_str(), clipboard_generation_);
  } else {
    Log::D("Controller::SendClipboardChangedNotification");
  }
  if (text.empty() || text == last_clipboard_text_) {
    return;
  }
  int max_length = max_synced_clipboard_length_;
  if (text.size() > max_length * UTF8_MAX_BYTES_PER_CHARACTER || Utf8CharacterCount(text) > max_length) {
    return;
  }
  last_clipboard_text_ = text;

  SendControlMessage(ClipboardChangedNotification(std::move(text), clipboard_generation_));
}

void Controller::ProcessXrRotation(const XrRotationMessage& message) {
  if (xr_input_available_) {
    float data[3] = {message.x(), message.y(), 0};
    XrSimulatedInputManager::InjectHeadRotation(jni_, data);
  }
}

void Controller::ProcessXrTranslation(const XrTranslationMessage& message) {
  if (xr_input_available_) {
    float data[3] = {message.x(), message.y(), message.z()};
    XrSimulatedInputManager::InjectHeadMovement(jni_, data);
  }
}

void Controller::ProcessXrAngularVelocity(const XrAngularVelocityMessage& message) {
  if (xr_input_available_) {
    float data[3] = {message.x(), message.y(), 0};
    XrSimulatedInputManager::InjectHeadAngularVelocity(jni_, data);
  }
}

void Controller::ProcessXrVelocity(const XrVelocityMessage& message) {
  if (xr_input_available_) {
    float data[3] = {message.x(), message.y(), message.z()};
    XrSimulatedInputManager::InjectHeadMovementVelocity(jni_, data);
  }
}

void Controller::XrRecenter(const XrRecenterMessage& message) {  //nolint:unparam
  if (xr_input_available_) {
    XrSimulatedInputManager::Recenter(jni_);
  }
}

void Controller::XrSetPassthroughCoefficient(const XrSetPassthroughCoefficientMessage& message) {
  if (xr_input_available_) {
    XrSimulatedInputManager::SetPassthroughCoefficient(jni_, message.passthrough_coefficient());
  }
}

void Controller::XrSetEnvironment(const XrSetEnvironmentMessage& message) {
  if (xr_input_available_) {
    XrSimulatedInputManager::SetEnvironment(jni_, message.environment());
  }
}

void Controller::OnPassthroughCoefficientChanged(float passthrough_coefficient) {
  xr_passthrough_coefficient_ = passthrough_coefficient;
}

void Controller::OnEnvironmentChanged(int32_t environment) {
  xr_environment_ = environment;
}

void Controller::SendXrEnvironmentNotification() {
  float passthrough_coefficient = xr_passthrough_coefficient_;
  if (passthrough_coefficient != sent_xr_passthrough_coefficient_) {
    Log::D("Sending XrPassthroughCoefficientChangedNotification(%.3g)", passthrough_coefficient);
    SendControlMessage(XrPassthroughCoefficientChangedNotification(passthrough_coefficient));
    sent_xr_passthrough_coefficient_ = passthrough_coefficient;
  }

  int32_t environment = xr_environment_;
  if (environment != sent_xr_environment_) {
    Log::D("Sending XrEnvironmentChangedNotification(%d)", environment);
    SendControlMessage(XrEnvironmentChangedNotification(environment));
    sent_xr_environment_ = environment;
  }
}

void Controller::InjectXrMotionEvent(const JObject& motion_event) {
  if (xr_input_available_) {
    XrSimulatedInputEventManager::InjectMotionEvent(jni_, motion_event);
    JThrowable exception = jni_.GetAndClearException();
    if (exception.IsNotNull()) {
      Log::E("Unable to inject an XR motion event - %s", exception.Describe().c_str());
    }
  }
}

void Controller::RequestDeviceState(const RequestDeviceStateMessage& message) {
  DeviceStateManager::RequestState(jni_, message.state_id(), 0);
}

void Controller::OnDeviceStateChanged(int32_t device_state) {
  Log::D("Controller::OnDeviceStateChanged(%d)", device_state);
  int32_t previous_state = device_state_identifier_.exchange(device_state);
  if (previous_state != device_state) {
    Agent::SetVideoOrientation(PRIMARY_DISPLAY_ID, DisplayStreamer::CURRENT_DISPLAY_ORIENTATION);
  }
}

void Controller::SendDeviceStateNotification() {
  int32_t device_state = device_state_identifier_;
  if (device_state != sent_device_state_) {
    Log::D("Sending DeviceStateNotification(%d)", device_state);
    SendControlMessage(DeviceStateNotification(device_state));
    sent_device_state_ = device_state;
    // Many OEMs don't produce QPR releases, so their phones may be affected by b/303684492
    // that was fixed in Android 14 QPR1.
    if (Agent::feature_level() == 34 && Agent::device_manufacturer() != GOOGLE) {
      StartDisplayPolling();  // Workaround for b/303684492.
    }
  }
}

void Controller::SendDisplayConfigurations(const DisplayConfigurationRequest& request) {
  if (auto displays = GetDisplays()) {
    current_displays_ = std::move(*displays);
  }
  auto displays = current_displays_;
  if (Log::IsEnabled(Log::Level::DEBUG)) {
    Log::D("Returning display configuration: %s", DisplayInfo::ToDebugString(displays).c_str());
  }
  SendControlMessage(DisplayConfigurationResponse(request.request_id(), std::move(displays)));
}

void Controller::SendUiSettings(const UiSettingsRequest& message) {
  UiSettingsResponse response(message.request_id());
  ui_settings_.Get(&response);
  SendControlMessage(response);
}

void Controller::ChangeUiSetting(const UiSettingsChangeRequest& request) {
  UiSettingsChangeResponse response(request.request_id());
  switch (request.command()) {
    case UiSettingsChangeRequest::DARK_MODE:
      ui_settings_.SetDarkMode(request.dark_mode(), &response);
      break;

    case UiSettingsChangeRequest::FONT_SCALE:
      ui_settings_.SetFontScale(request.font_scale(), &response);
      break;

    case UiSettingsChangeRequest::DENSITY:
      ui_settings_.SetScreenDensity(request.density(), &response);
      break;

    case UiSettingsChangeRequest::TALKBACK:
      ui_settings_.SetTalkBack(request.talkback(), &response);
      break;

    case UiSettingsChangeRequest::SELECT_TO_SPEAK:
      ui_settings_.SetSelectToSpeak(request.select_to_speak(), &response);
      break;

    case UiSettingsChangeRequest::GESTURE_NAVIGATION:
      ui_settings_.SetGestureNavigation(request.gesture_navigation(), &response);
      break;

    case UiSettingsChangeRequest::DEBUG_LAYOUT:
      ui_settings_.SetDebugLayout(request.debug_layout(), &response);
      break;

    case UiSettingsChangeRequest::APP_LOCALE:
      ui_settings_.SetAppLanguage(request.application_id(), request.locale(), &response);
      break;
  }
  SendControlMessage(response);
}

void Controller::ResetUiSettings(const ResetUiSettingsRequest& request) {
  UiSettingsResponse response(request.request_id());
  ui_settings_.Reset(&response);
  SendControlMessage(response);
}

void Controller::OnKeyguardLockedStateChanged(bool is_keyguard_locked) {
  Log::D("Controller::OnKeyguardLockedStateChanged(%s)", is_keyguard_locked ? "true" : "false");
  keyguard_locked_ = is_keyguard_locked;
}

void Controller::SendLockScreenStateNotification() {
  bool locked = keyguard_locked_;
  if (locked != sent_keyguard_locked_) {
    Log::D("Sending LockScreenStateNotification(%s)", locked ? "true" : "false");
    SendControlMessage(LockScreenStateNotification(locked));
    sent_keyguard_locked_ = locked;
  }
}

void Controller::OnDisplayAdded(int32_t display_id) {
  unique_lock lock(display_events_mutex_);
  pending_display_events_.emplace_back(display_id, DisplayEvent::Type::ADDED);
}

void Controller::OnDisplayRemoved(int32_t display_id) {
  unique_lock lock(display_events_mutex_);
  pending_display_events_.emplace_back(display_id, DisplayEvent::Type::REMOVED);
}

void Controller::OnDisplayChanged(int32_t display_id) {
  unique_lock lock(display_events_mutex_);
  pending_display_events_.emplace_back(display_id, DisplayEvent::Type::CHANGED);
}

void Controller::SendPendingDisplayEvents() {
  vector<DisplayEvent> display_events;
  {
    unique_lock lock(display_events_mutex_);
    swap(display_events, pending_display_events_);
  }

  for (DisplayEvent event : display_events) {
    int32_t display_id = event.display_id;
    if (event.type == DisplayEvent::Type::REMOVED) {
      if (display_id != PRIMARY_DISPLAY_ID && current_displays_.erase(display_id) > 0) {
        SendControlMessage(DisplayRemovedNotification(display_id));
        Log::D("Sent DisplayRemovedNotification(%d)", display_id);
      }
    } else {
      DisplayInfo display_info = DisplayManager::GetDisplayInfo(jni_, display_id);
      if (IsMirrorableDisplay(display_id, display_info)) {
        if ((Agent::flags() & TURN_OFF_DISPLAY_WHILE_MIRRORING) != 0 && display_info.IsOn()) {
          // Turn the display off if it was turned on for whatever reason.
          Log::D("Display %d turned on. Turning it off again.", display_id);
          ControlDisplayPower(jni_, DisplayPowerMode::POWER_MODE_OFF);
        }
        auto it = current_displays_.find(display_id);
        bool significant_change = it == current_displays_.end() || it->second.logical_size != display_info.logical_size ||
            it->second.rotation != display_info.rotation || it->second.type != display_info.type;
        current_displays_.insert_or_assign(display_id, display_info);
        if (significant_change) {
          DisplayAddedOrChangedNotification notification(
              display_id, display_info.logical_size, display_info.rotation, display_info.type);
          SendControlMessage(notification);
          if (Log::IsEnabled(Log::Level::DEBUG)) {
            Log::D("Sent %s", notification.ToDebugString().c_str());
          }
        }
      } else if (display_id != PRIMARY_DISPLAY_ID && current_displays_.erase(display_id) > 0) {
        SendControlMessage(DisplayRemovedNotification(display_id));
        Log::D("Sent DisplayRemovedNotification(%d)", display_id);
      }
    }
  }
}

void Controller::StartDisplayPolling() {
  Log::D("Controller::StartDisplayPolling current_displays_: %s", DisplayInfo::ToDebugString(current_displays_).c_str());
  auto now = steady_clock::now();
  poll_displays_until_ = now + DISPLAY_POLLING_DURATION;
  next_display_poll_time_ = now;
}

void Controller::StopDisplayPolling() {
  Log::D("Controller::StopDisplayPolling");
  poll_displays_until_ = steady_clock::time_point();
}

void Controller::PollDisplays() {
  if (auto new_displays = GetDisplays()) {
    if (*new_displays != current_displays_) {
      Log::D("Controller::PollDisplays: displays: %s", DisplayInfo::ToDebugString(*new_displays).c_str());
      for (auto d1 = new_displays->begin(), d2 = current_displays_.begin();
           d1 != new_displays->end() || d2 != current_displays_.end();) {
        if (d2 == current_displays_.end() || (d1 != new_displays->end() && d1->first < d2->first)) {
          // Due to uncertain timing of events we have to assume that the display was both added and changed.
          DisplayManager::OnDisplayAdded(jni_, d1->first);
          DisplayManager::OnDisplayChanged(jni_, d1->first);
          ++d1;
        } else if (d1 == new_displays->end() || d1->first > d2->first) {
          DisplayManager::OnDisplayRemoved(jni_, d2->first);
          ++d2;
        } else {
          if (d1->second != d2->second) {
            DisplayManager::OnDisplayChanged(jni_, d1->first);
          }
          ++d1;
          ++d2;
        }
      }
    }
  }

  auto now = steady_clock::now();
  if (poll_displays_until_ != steady_clock::time_point() && now > poll_displays_until_) {
    StopDisplayPolling();
  }
  if (poll_displays_until_ != steady_clock::time_point()) {
    next_display_poll_time_ = now;
  } else if (DisplayManager::NeedsDisplayPolling()) {
    next_display_poll_time_ = now + DISPLAY_POLLING_INTERVAL;
  } else {
    next_display_poll_time_ = steady_clock::time_point::max();
  }
}

optional<map<int32_t, DisplayInfo>> Controller::GetDisplays() {
  optional<vector<int32_t>> display_ids = DisplayManager::GetDisplayIds(jni_);
  if (!display_ids) {
    return nullopt;
  }
  map<int32_t, DisplayInfo> displays;
  bool primary_queried = false;
  for (auto display_id: *display_ids) {
    DisplayInfo display_info = DisplayManager::GetDisplayInfo(jni_, display_id);
    if (display_id == PRIMARY_DISPLAY_ID) {
      primary_queried = true;
    }
    if (IsMirrorableDisplay(display_id, display_info)) {
      displays[display_id] = display_info;
    }
  }
  if (displays.find(PRIMARY_DISPLAY_ID) == displays.end()) {
    // Always include the primary display (e.g., while turned off or omitted transiently from getDisplayIds()).
    DisplayInfo primary_info = primary_queried ? DisplayInfo() : DisplayManager::GetDisplayInfo(jni_, PRIMARY_DISPLAY_ID);
    if (primary_info.IsValid()) {
      displays.emplace(PRIMARY_DISPLAY_ID, primary_info);
    } else {
      auto primary_it = current_displays_.find(PRIMARY_DISPLAY_ID);
      if (primary_it != current_displays_.end()) {
        displays.emplace(PRIMARY_DISPLAY_ID, primary_it->second);
      }
    }
  }
  return displays;
}

}  // namespace screensharing
