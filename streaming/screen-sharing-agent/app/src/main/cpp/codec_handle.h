/*
 * Copyright (C) 2023 The Android Open Source Project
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

#include <atomic>
#include <mutex>

#include "common.h"
#include "ndk_types.h"

namespace screensharing {

// Streams audio to a socket.
class CodecHandle {
public:
  CodecHandle(MediaCodec&& codec, std::string&& log_prefix);
  ~CodecHandle();

  // Starts the codec unless a stop has been requested. Returns true if the codec was started.
  [[nodiscard]] bool Start();
  // Signals the codec to stop without calling AMediaCodec_stop(). Safe to call from any thread
  // while other threads may still be dequeuing or queuing buffers.
  void RequestStop();
  // Stops the codec if it is running. Must only be called after all threads have stopped calling
  // AMediaCodec_* functions on codec().
  void Stop();
  // Returns true if RequestStop() or Stop() has been called.
  [[nodiscard]] bool IsStopRequested() const;

  AMediaCodec* codec() { return codec_.Get(); }

private:
  std::string log_prefix_;
  std::recursive_mutex mutex_;
  MediaCodec codec_;  // GUARDED_BY(mutex_)
  bool running_ = false;  // GUARDED_BY(mutex_)
  std::atomic<bool> stop_requested_{false};

  DISALLOW_COPY_AND_ASSIGN(CodecHandle);
};

}  // namespace screensharing
