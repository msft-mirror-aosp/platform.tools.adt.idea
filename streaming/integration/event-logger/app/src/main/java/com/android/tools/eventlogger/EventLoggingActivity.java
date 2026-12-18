/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.eventlogger;

import static android.view.View.INVISIBLE;
import static android.view.View.VISIBLE;

import android.app.ActionBar;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.window.OnBackInvokedDispatcher;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

public class EventLoggingActivity extends Activity {

  private static final String TAG = "EventLogger";
  // Optional intent extra specifying a loopback TCP port (forwarded to the host via `adb reverse`)
  // to stream events to. Used by integration tests for reliable, lossless event delivery since
  // logd/adb logcat can drop lines under load.
  private static final String EXTRA_PORT = "port";
  // Optional boolean intent extra requesting a text field with input focus.
  private static final String EXTRA_TEXT_INPUT = "text_input";
  // Optional boolean intent extra requesting a 4-quadrant solid color background (red, green, blue, yellow).
  private static final String EXTRA_COLOR_QUADRANTS = "color_quadrants";
  // Optional boolean intent extra requesting logging of clipboard changes while focused.
  private static final String EXTRA_LOG_CLIPBOARD = "log_clipboard";
  // Optional string intent extra specifying text to write to the device clipboard once focused.
  private static final String EXTRA_SET_CLIPBOARD = "set_clipboard";
  private static final String END_OF_STREAM = "\0";
  private static final long POINTER_HIDE_DELAY_MILLIS = 5000;
  private final Runnable pointerHider = () -> this.crosshair.setVisibility(INVISIBLE);
  private FrameLayout layout;
  private ImageView crosshair;
  private Handler scheduler;
  private volatile BlockingQueue<String> eventQueue;
  private boolean textInput;
  private boolean imeVisible;
  private ClipboardManager clipboardManager;
  private ClipboardManager.OnPrimaryClipChangedListener clipboardListener;
  private String pendingClipboardText;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    scheduler = new Handler(Looper.getMainLooper());
    getWindow().requestFeature(Window.FEATURE_ACTION_BAR);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      WindowManager.LayoutParams lp = getWindow().getAttributes();
      lp.layoutInDisplayCutoutMode =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
          ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
          : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
      getWindow().setAttributes(lp);
    }
    ActionBar actionBar = getActionBar();
    if (actionBar != null) {
      actionBar.hide();
    }
    layout = new FrameLayout(this);
    setContentView(layout);
    if (getIntent().getBooleanExtra(EXTRA_COLOR_QUADRANTS, false)) {
      layout.addView(
        new ColorQuadrantsView(this),
        new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }
    crosshair = new ImageView(this);
    crosshair.setImageResource(R.drawable.crosshair);
    crosshair.setScaleType(ImageView.ScaleType.CENTER);
    crosshair.setVisibility(INVISIBLE);
    layout.addView(crosshair);

    // If launched with `--ez text_input true`, show a text field that has input focus. Every change of the contents of the field
    // is logged.
    textInput = getIntent().getBooleanExtra(EXTRA_TEXT_INPUT, false);
    if (textInput) {
      EditText textField = new EditText(this);
      textField.addTextChangedListener(new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

        @Override
        public void onTextChanged(CharSequence text, int start, int before, int count) {}

        @Override
        public void afterTextChanged(Editable text) {
          logEvent("TEXT: " + text);
        }
      });
      layout.addView(textField, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
      textField.requestFocus();
      // Show the soft keyboard and log changes of its visibility. The input method may not process key events until it is shown.
      getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        layout.setOnApplyWindowInsetsListener((view, insets) -> {
          boolean visible = insets.isVisible(WindowInsets.Type.ime());
          if (visible != imeVisible) {
            imeVisible = visible;
            logEvent(visible ? "IME SHOWN" : "IME HIDDEN");
          }
          return view.onApplyWindowInsets(insets);
        });
      }
    } else {
      // Prevent the IME from intercepting or asynchronously reordering key events when no text field is shown.
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    }

    // Apps targeting recent API levels don't receive key events for the Back button.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> logEvent("BACK INVOKED"));
    }

    pendingClipboardText = getIntent().getStringExtra(EXTRA_SET_CLIPBOARD);
    if (getIntent().getBooleanExtra(EXTRA_LOG_CLIPBOARD, false)) {
      clipboardManager = getSystemService(ClipboardManager.class);
      if (clipboardManager != null) {
        clipboardListener = this::logClipboardText;
        clipboardManager.addPrimaryClipChangedListener(clipboardListener);
      }
    }

    // If launched with `--ei port <port>`, stream events over a loopback TCP socket in addition to
    // logcat. Events are queued from the UI thread so they are buffered until the socket connects
    // without blocking the main thread.
    int port = getIntent().getIntExtra(EXTRA_PORT, -1);
    if (port > 0 && port <= 65535) {
      eventQueue = new LinkedBlockingQueue<>();
      Thread senderThread = new Thread(() -> sendEvents(port), "EventLoggerSender");
      senderThread.setDaemon(true);
      senderThread.start();
    } else if (port != -1) {
      Log.e(TAG, "Ignoring invalid port: " + port);
    }
  }

  @Override
  protected void onDestroy() {
    if (clipboardManager != null && clipboardListener != null) {
      clipboardManager.removePrimaryClipChangedListener(clipboardListener);
      clipboardListener = null;
    }
    BlockingQueue<String> queue = eventQueue;
    if (queue != null) {
      queue.offer(END_OF_STREAM);
    }
    super.onDestroy();
  }

  /**
   * Connects to the host test's forwarded loopback TCP socket and writes each queued event as a
   * newline-delimited {@code "EventLogger: <message>"} line until {@link #END_OF_STREAM} is seen.
   */
  private void sendEvents(int port) {
    BlockingQueue<String> queue = eventQueue;
    try (Socket socket = new Socket("127.0.0.1", port);
         BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
      while (true) {
        String event = queue.take();
        if (END_OF_STREAM.equals(event)) {
          break;
        }
        writer.write(TAG);
        writer.write(": ");
        writer.write(event);
        writer.newLine();
        writer.flush();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (IOException e) {
      Log.e(TAG, "Failed to send events to port " + port, e);
    } finally {
      eventQueue = null;
    }
  }

  private void logClipboardText() {
    if (clipboardManager == null) {
      return;
    }
    ClipData clip = clipboardManager.getPrimaryClip();
    if (clip != null && clip.getItemCount() > 0) {
      CharSequence text = clip.getItemAt(0).getText();
      if (text != null) {
        logEvent("CLIPBOARD: " + text);
      }
    }
  }

  private void logEvent(String message) {
    Log.i(TAG, message);
    BlockingQueue<String> queue = eventQueue;
    if (queue != null) {
      queue.offer(message);
    }
  }

  @Override
  public void onAttachedToWindow() {
    super.onAttachedToWindow();
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      getWindow().getDecorView().requestUnbufferedDispatch(InputDevice.SOURCE_ANY);
    }
  }

  @Override
  public void onConfigurationChanged(Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      logEvent("ROTATION: " + getDisplay().getRotation());
    }
  }

  @Override
  public void onResume() {
    super.onResume();
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && getDisplay() != null) {
      logEvent("DISPLAY: " + getDisplay().getDisplayId());
    }
    logEvent("RESUMED");
  }

  @Override
  public void onWindowFocusChanged(boolean hasFocus) {
    super.onWindowFocusChanged(hasFocus);
    if (hasFocus) {
      if (pendingClipboardText != null) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null) {
          cm.setPrimaryClip(ClipData.newPlainText("", pendingClipboardText));
        }
        pendingClipboardText = null;
      }
      logEvent("FOCUSED");
    }
  }

  @Override
  public boolean onKeyDown(int keyCode, KeyEvent event) {
    Log.d(TAG, event.toString());
    logEvent("KEY DOWN: " + keyCode + " meta=0x" + Integer.toHexString(event.getMetaState()));
    return textInput ? super.onKeyDown(keyCode, event) : true;
  }

  @Override
  public boolean onKeyLongPress(int keyCode, KeyEvent event) {
    Log.d(TAG, event.toString());
    logEvent("KEY LONG PRESS: " + keyCode);
    return textInput ? super.onKeyLongPress(keyCode, event) : true;
  }

  @Override
  public boolean onKeyMultiple(int keyCode, int count, KeyEvent event) {
    Log.d(TAG, event.toString());
    logEvent("KEY MULTIPLE: " + keyCode + " (count=" + count + ")");
    return textInput ? super.onKeyMultiple(keyCode, count, event) : true;
  }

  @Override
  public boolean onKeyShortcut(int keyCode, KeyEvent event) {
    Log.d(TAG, event.toString());
    logEvent("KEY SHORTCUT: " + keyCode);
    return textInput ? super.onKeyShortcut(keyCode, event) : true;
  }

  @Override
  public boolean onKeyUp(int keyCode, KeyEvent event) {
    Log.d(TAG, event.toString());
    logEvent("KEY UP: " + keyCode + " meta=0x" + Integer.toHexString(event.getMetaState()));
    return textInput ? super.onKeyUp(keyCode, event) : true;
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    Log.d(TAG, event.toString());
    logEvent("TOUCH EVENT: " + MotionEvent.actionToString(event.getAction()) + pointersToString(event) + motionMetadataToString(event));
    if (event.getAction() == MotionEvent.ACTION_DOWN) {
      crosshair.setImageResource(R.drawable.crosshair_filled);
    }
    if (event.getAction() == MotionEvent.ACTION_UP) {
      crosshair.setImageResource(R.drawable.crosshair);
    }
    // TODO: Show multiple pointers for multitouch events.
    showPointer(event.getX(0), event.getY(0));
    return true;
  }

  @Override
  public boolean onGenericMotionEvent(MotionEvent event) {
    Log.d(TAG, event.toString());
    StringBuilder buf = new StringBuilder("MOTION EVENT: ");
    buf.append(MotionEvent.actionToString(event.getAction()));
    if (event.getAction() == MotionEvent.ACTION_SCROLL) {
      processScrollEvent(event, buf);
    }
    else {
      buf.append(pointersToString(event));
      showPointer(event.getX(0), event.getY(0));
    }
    buf.append(motionMetadataToString(event));
    logEvent(buf.toString());
    return true;
  }

  private void processScrollEvent(MotionEvent event, StringBuilder buf) {
    for (int i = 0; i < event.getPointerCount(); ++i) {
      buf
        // Coordinates of the pointer at the time of the scrolling.
        .append(" (").append(getDisplayX(event, i)).append(",").append(getDisplayY(event, i)).append(")")
        // Vertical scroll component.
        .append(" v=").append(event.getAxisValue(MotionEvent.AXIS_VSCROLL, i))
        // Horizontal scroll component.
        .append(" h=").append(event.getAxisValue(MotionEvent.AXIS_HSCROLL, i));
    }
  }

  private String pointersToString(MotionEvent event) {
    StringBuilder result = new StringBuilder();
    for (int i = 0; i < event.getPointerCount(); ++i) {
      result
        .append(" (").append(getDisplayX(event, i)).append(",").append(getDisplayY(event, i)).append(")")
        .append(" p=").append(event.getPressure(i))
        .append(" t=").append(event.getToolType(i));
    }
    return result.toString();
  }

  private static String motionMetadataToString(MotionEvent event) {
    int actionButton = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? event.getActionButton() : 0;
    return " src=0x" + Integer.toHexString(event.getSource())
      + " btn=0x" + Integer.toHexString(event.getButtonState())
      + " abtn=0x" + Integer.toHexString(actionButton);
  }

  private static float getDisplayX(MotionEvent event, int pointerIndex) {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? event.getRawX(pointerIndex) : event.getX(pointerIndex);
  }

  private static float getDisplayY(MotionEvent event, int pointerIndex) {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? event.getRawY(pointerIndex) : event.getY(pointerIndex);
  }

  private void showPointer(float x, float y) {
    scheduler.removeCallbacks(pointerHider);
    int[] offset = new int[2];
    layout.getLocationInWindow(offset);
    crosshair.setTranslationX(x - offset[0] - layout.getWidth() / 2F);
    crosshair.setTranslationY(y - offset[1] - layout.getHeight() / 2F);
    crosshair.setVisibility(VISIBLE);
    scheduler.postDelayed(pointerHider, POINTER_HIDE_DELAY_MILLIS);
  }

  private static final class ColorQuadrantsView extends View {
    private final Paint paint = new Paint();

    ColorQuadrantsView(Context context) {
      super(context);
    }

    @Override
    protected void onDraw(Canvas canvas) {
      float halfWidth = getWidth() / 2F;
      float halfHeight = getHeight() / 2F;
      paint.setColor(Color.RED);
      canvas.drawRect(0, 0, halfWidth, halfHeight, paint);
      paint.setColor(Color.GREEN);
      canvas.drawRect(halfWidth, 0, getWidth(), halfHeight, paint);
      paint.setColor(Color.BLUE);
      canvas.drawRect(0, halfHeight, halfWidth, getHeight(), paint);
      paint.setColor(Color.YELLOW);
      canvas.drawRect(halfWidth, halfHeight, getWidth(), getHeight(), paint);
    }
  }
}