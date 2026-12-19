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
package com.android.tools.tonegenerator;

import android.app.Activity;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/** Minimal activity that plays a looping 48 kHz stereo sine wave at the requested frequency while alive. */
public class ToneGeneratorActivity extends Activity {

  private static final String TAG = "ToneGenerator";
  private static final String EXTRA_FREQUENCY_HZ = "frequency_hz";
  private static final int MAX_START_ATTEMPTS = 50;
  private static final long START_RETRY_DELAY_MILLIS = 100;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private AudioTrack toneTrack;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    startFromIntent(getIntent());
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    stopTone();
    startFromIntent(intent);
  }

  @Override
  protected void onDestroy() {
    stopTone();
    super.onDestroy();
  }

  private void startFromIntent(Intent intent) {
    int frequencyHz = intent.getIntExtra(EXTRA_FREQUENCY_HZ, 0);
    if (frequencyHz > 0) {
      startToneWithRetry(frequencyHz, 1);
    }
  }

  private void stopTone() {
    handler.removeCallbacksAndMessages(null);
    if (toneTrack != null) {
      toneTrack.stop();
      toneTrack.release();
      toneTrack = null;
    }
  }

  private void startToneWithRetry(int frequencyHz, int attempt) {
    try {
      toneTrack = startTone(frequencyHz);
    } catch (UnsupportedOperationException e) {
      // Immediately after `adb install`, AudioService may not yet have processed ACTION_PACKAGE_ADDED
      // and registered this UID with audioserver's NativePermissionController.
      if (attempt >= MAX_START_ATTEMPTS) {
        throw e;
      }
      Log.w(TAG, "AudioTrack creation failed (attempt " + attempt + "), retrying", e);
      handler.postDelayed(() -> startToneWithRetry(frequencyHz, attempt + 1), START_RETRY_DELAY_MILLIS);
    }
  }

  private static AudioTrack startTone(int frequencyHz) {
    int sampleRate = 48000;
    int channelCount = 2;
    int cycles = Math.max(1, (frequencyHz + 5) / 10);
    int numFrames = Math.max(1, (int) Math.round(cycles * (double) sampleRate / frequencyHz));
    short[] samples = new short[numFrames * channelCount];
    double phaseStep = 2.0 * Math.PI * frequencyHz / sampleRate;
    double amplitude = Short.MAX_VALUE * 0.75;
    for (int i = 0; i < numFrames; i++) {
      short value = (short) Math.round(Math.sin(i * phaseStep) * amplitude);
      samples[i * channelCount] = value;
      samples[i * channelCount + 1] = value;
    }
    AudioTrack track =
      new AudioTrack.Builder()
        .setAudioAttributes(
          new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build())
        .setAudioFormat(
          new AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build())
        .setBufferSizeInBytes(samples.length * Short.BYTES)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build();
    track.write(samples, 0, samples.length, AudioTrack.WRITE_BLOCKING);
    track.setLoopPoints(0, numFrames, -1);
    track.play();
    return track;
  }
}
