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
package com.android.tools.adtui.stdui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.android.tools.adtui.model.DefaultTimeline;
import com.android.tools.adtui.model.FakeTimer;
import com.android.tools.adtui.model.Range;
import com.android.tools.adtui.model.StreamingTimeline;
import com.android.tools.adtui.model.updater.Updater;
import com.android.tools.adtui.swing.FakeKeyboard;
import com.android.tools.adtui.swing.FakeUi;
import com.intellij.openapi.client.ClientSystemInfo;
import java.awt.BorderLayout;
import java.awt.Graphics;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import org.junit.Before;
import org.junit.Test;

public class TimelineScrollbarTest {

  public static final float EPSILON = 0.0001f;
  private StreamingTimeline myTimeline;
  private TimelineScrollbar myScrollbar;
  private JPanel myPanel;
  private FakeUi myUi;
  private FakeTimer myTimer;

  @Before
  public void setUp() {
    myTimer = new FakeTimer();
    Updater updater = new Updater(myTimer);
    myTimeline = new StreamingTimeline(updater);
    myPanel = new JPanel();
    myPanel.setSize(100, 100);
    myScrollbar = new TimelineScrollbar(myTimeline, myPanel);
    myScrollbar.setSize(100, 10);
    JPanel panel = new JPanel(new BorderLayout());
    panel.add(myPanel, BorderLayout.CENTER);
    panel.add(myScrollbar, BorderLayout.SOUTH);
    panel.setSize(100, 110);
    myUi = new FakeUi(panel);
    myTimeline.getViewRange().set(0, 5000);
    myTimer.tick(TimeUnit.MICROSECONDS.toNanos(10000));
    myTimeline.setIsPaused(true); // Set paused so we don't update data time in future updates.
  }

  @Test
  public void testInitialization() {
    TimelineScrollbar scrollbar = new TimelineScrollbar(myTimeline, myPanel);

    // Scrollbar's model should be correct without an explicit update.
    // Note: model units are kept in 1000th of a range unit
    assertEquals(0, scrollbar.getModel().getMinimum());
    assertEquals(10, scrollbar.getModel().getMaximum());
    assertEquals(0, scrollbar.getModel().getValue());
    assertEquals(5, scrollbar.getModel().getExtent());
  }

  @Test
  public void testInitialization_emptyDefaultTimeline() {
    TimelineScrollbar scrollbar = new TimelineScrollbar(new DefaultTimeline(), myPanel);

    assertEquals(0, scrollbar.getModel().getMinimum());
    assertEquals(0, scrollbar.getModel().getMaximum());
    assertEquals(0, scrollbar.getModel().getValue());
    assertEquals(0, scrollbar.getModel().getExtent());
  }

  @Test
  public void testModelChanged() {
    // Note: model units are kept in 1000th of a range unit
    assertEquals(0, myScrollbar.getModel().getMinimum());
    assertEquals(10, myScrollbar.getModel().getMaximum());
    assertEquals(0, myScrollbar.getModel().getValue());
    assertEquals(5, myScrollbar.getModel().getExtent());

    // Update view range.
    myTimeline.getViewRange().set(1000, 4000);
    assertEquals(0, myScrollbar.getModel().getMinimum());
    assertEquals(10, myScrollbar.getModel().getMaximum());
    assertEquals(1, myScrollbar.getModel().getValue());
    assertEquals(3, myScrollbar.getModel().getExtent());

    // Update data range.
    myTimeline.getDataRange().set(0, 20000);
    assertEquals(0, myScrollbar.getModel().getMinimum());
    assertEquals(20, myScrollbar.getModel().getMaximum());
    assertEquals(1, myScrollbar.getModel().getValue());
    assertEquals(3, myScrollbar.getModel().getExtent());
  }

  @Test
  public void testZoom() {
    // Zoom in
    double delta = myTimeline.getZoomWheelDelta();
    myUi.keyboard.press(FakeKeyboard.MENU_KEY_CODE); // Menu+wheel == zoom

    myUi.mouse.wheel(50, 50, -1);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0 + delta * 0.5, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 - delta * 0.5, myTimeline.getViewRange().getMax(), EPSILON);

    // Zoom in twice
    double delta2 = myTimeline.getZoomWheelDelta() * 2;
    myUi.mouse.wheel(50, 50, -2);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0 + (delta + delta2) * 0.5, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 - (delta + delta2) * 0.5, myTimeline.getViewRange().getMax(), EPSILON);

    // Zoom out
    double delta3 = myTimeline.getZoomWheelDelta();
    myUi.mouse.wheel(50, 50, 1);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0 + (delta + delta2 - delta3) * 0.5, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 - (delta + delta2 - delta3) * 0.5, myTimeline.getViewRange().getMax(), EPSILON);
  }

  @Test
  public void testCanZoomWhenNotScrollable() {
    int initialMax = 10000;
    myTimeline.getViewRange().set(0, initialMax);
    // Zoom in
    double delta = myTimeline.getZoomWheelDelta();
    myUi.keyboard.press(FakeKeyboard.MENU_KEY_CODE); // Menu+wheel == zoom

    assertTrue(myScrollbar.isScrollable());
    myUi.mouse.wheel(50, 50, -1);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0 + delta * 0.5, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(initialMax - delta * 0.5, myTimeline.getViewRange().getMax(), EPSILON);

    // Set our data min large enough that when we zoom in it moves our view min.
    myTimeline.getDataRange().setMin(myTimeline.getViewRange().getMin() + 2000);
    assertFalse(myScrollbar.isScrollable());
    // Zoom in again
    double delta2 = myTimeline.getZoomWheelDelta() * 2;
    myUi.mouse.wheel(50, 50, -2);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0 + (delta + delta2) * 0.5, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(initialMax, myTimeline.getViewRange().getMax(), EPSILON);
  }

  @Test
  public void testPan() {
    double panScale = ClientSystemInfo.isMac() ? 1.0 : TimelineScrollbar.NON_MAC_STREAMING_PAN_MULTIPLIER;
    double delta = myTimeline.getPanWheelDelta() * panScale;
    myUi.keyboard.press(KeyEvent.VK_SHIFT); // Shift+wheel == pan
    myUi.mouse.wheel(50, 50, 1);
    // Advance the timer so that the StreamingTimeline update method is called, handling the stored scroll wheel events.
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0 + delta, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 + delta, myTimeline.getViewRange().getMax(), EPSILON);

    myUi.mouse.wheel(50, 50, 2);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0 + delta * 3, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 + delta * 3, myTimeline.getViewRange().getMax(), EPSILON);

    myUi.mouse.wheel(50, 50, -3);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000, myTimeline.getViewRange().getMax(), EPSILON);
  }

  @Test
  public void testZoom_defaultTimeline() {
    JPanel panel = new JPanel();
    panel.setSize(100, 100);
    DefaultTimeline timeline = new DefaultTimeline();
    TimelineScrollbar scrollbar = new TimelineScrollbar(timeline, panel);
    scrollbar.setSize(100, 10);
    JPanel root = new JPanel(new BorderLayout());
    root.add(panel, BorderLayout.CENTER);
    root.add(scrollbar, BorderLayout.SOUTH);
    root.setSize(100, 110);
    FakeUi fakeUi = new FakeUi(root);
    timeline.getViewRange().set(0, 5000);
    timeline.getDataRange().set(0, 5000);

    // Zoom in
    fakeUi.keyboard.press(FakeKeyboard.MENU_KEY_CODE); // Menu+wheel == zoom

    fakeUi.mouse.wheel(50, 50, -1);
    assertTrue(timeline.getViewRange().isSameAs(new Range(625.0, 4375.0)));

    // Zoom in twice
    fakeUi.mouse.wheel(50, 50, -2);
    assertTrue(timeline.getViewRange().isSameAs(new Range(1445.3125, 3554.6875)));

    // Zoom out 3 times
    fakeUi.mouse.wheel(50, 50, 3);
    assertTrue(timeline.getViewRange().isSameAs(new Range(0.0, 5000.0)));
  }

  @Test
  public void testPan_defaultTimeline() {
    JPanel panel = new JPanel();
    panel.setSize(100, 100);
    DefaultTimeline timeline = new DefaultTimeline();
    TimelineScrollbar scrollbar = new TimelineScrollbar(timeline, panel);
    scrollbar.setSize(100, 10);
    JPanel root = new JPanel(new BorderLayout());
    root.add(panel, BorderLayout.CENTER);
    root.add(scrollbar, BorderLayout.SOUTH);
    root.setSize(100, 110);
    FakeUi fakeUi = new FakeUi(root);
    timeline.getViewRange().set(0, 500);
    timeline.getDataRange().set(0, 5000);
    fakeUi.keyboard.press(KeyEvent.VK_SHIFT); // Shift+wheel == pan

    // Pan right 1 click
    fakeUi.mouse.wheel(50, 50, 1);
    assertTrue(timeline.getViewRange().isSameAs(new Range(500.0, 1000.0)));

    // Pan right 2 clicks
    fakeUi.mouse.wheel(50, 50, 2);
    assertTrue(timeline.getViewRange().isSameAs(new Range(1500.0, 2000.0)));

    // Pan left 3 clicks
    fakeUi.mouse.wheel(50, 50, -3);
    assertTrue(timeline.getViewRange().isSameAs(new Range(0.0, 500.0)));
  }

  @Test
  public void testAdjust() {
    // Disable paused so we get proper streaming states.
    myTimeline.setIsPaused(false);
    assertEquals(0, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000, myTimeline.getViewRange().getMax(), EPSILON);

    myUi.mouse.press(5, 100);

    assertEquals(0, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000, myTimeline.getViewRange().getMax(), EPSILON);

    myUi.mouse.dragTo(10, 100);

    assertEquals(1000, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(6000, myTimeline.getViewRange().getMax(), EPSILON);

    myUi.mouse.release();

    assertEquals(1000, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(6000, myTimeline.getViewRange().getMax(), EPSILON);

    // Scroll to the end, and check streaming
    assertFalse(myTimeline.isStreaming());
    myUi.mouse.press(10, 100);
    assertFalse(myTimeline.isStreaming());
    myUi.mouse.dragTo(40, 100);
    assertFalse(myTimeline.isStreaming());
    myUi.mouse.release();

    assertEquals(4000, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(9000, myTimeline.getViewRange().getMax(), EPSILON);

    BufferedImage image = new BufferedImage(100, 10, BufferedImage.TYPE_INT_ARGB);
    Graphics graphics = image.getGraphics();
    graphics.setClip(0, 0, 100, 10);
    myScrollbar.paintComponent(graphics);
    assertTrue(myTimeline.isStreaming());
  }

  @Test
  public void testBlockIncrement() {
    assertEquals(5, myScrollbar.getBlockIncrement(), EPSILON);

    // Click on the non-thumb region on the scrollbar should advance the time by a block.
    myUi.mouse.click(75, 105);
    assertEquals(5000, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(10000, myTimeline.getViewRange().getMax(), EPSILON);

    // Updating the view range should update the block increment
    myTimeline.getViewRange().set(5000, 6000);
    assertEquals(1, myScrollbar.getBlockIncrement(), EPSILON);

    myUi.mouse.click(5, 105);
    assertEquals(4000, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000, myTimeline.getViewRange().getMax(), EPSILON);

    myUi.mouse.click(95, 105);
    assertEquals(5000, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(6000, myTimeline.getViewRange().getMax(), EPSILON);
  }

  @Test
  public void testScrollableAtMaxRange() {
    myTimeline.getViewRange().set(0, 10000);

    double delta = myTimeline.getZoomWheelDelta();
    myUi.keyboard.press(FakeKeyboard.MENU_KEY_CODE); // Menu+wheel == zoom

    // Zoom out should work but does nothing.
    myUi.mouse.wheel(50, 50, 1);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(10000, myTimeline.getViewRange().getMax(), EPSILON);

    // Zoom in should still work
    myUi.mouse.wheel(50, 50, -1);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0 + delta * 0.5, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(10000 - delta * 0.5, myTimeline.getViewRange().getMax(), EPSILON);
  }

  @Test
  public void testNotScrollableIfViewRangeGreaterThatDataRange() {
    myTimeline.getDataRange().set(0, 100);
    myTimeline.getViewRange().set(-100, 200);

    assertFalse(myScrollbar.isScrollable());

    // We should not be able to pan if we are not scrollable.
    myUi.keyboard.press(KeyEvent.VK_SHIFT); // Shift+wheel == pan
    myUi.mouse.wheel(50, 50, 1);
    assertEquals(-100, myTimeline.getViewRange().getMin(), EPSILON);
    // View range should never be greater than data range.
    assertEquals(200, myTimeline.getViewRange().getMax(), EPSILON);
  }

  @Test
  public void testVerticalWheelDoesNotPan() {
    myUi.mouse.wheel(50, 50, 1);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000, myTimeline.getViewRange().getMax(), EPSILON);
  }

  @Test
  public void testVerticalWheelGoesToOuterScrollPane() {
    List<MouseWheelEvent> outerScrollPaneEvents = new ArrayList<>();
    new JScrollPane(myPanel).addMouseWheelListener(outerScrollPaneEvents::add);

    myPanel.dispatchEvent(
      new MouseWheelEvent(myPanel, MouseWheelEvent.MOUSE_WHEEL, 0, 0, 50, 50, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 1));

    assertEquals(1, outerScrollPaneEvents.size());
    assertEquals(1, outerScrollPaneEvents.get(0).getWheelRotation());
  }

  @Test
  public void testHorizontalWheelDoesNotZoom() {
    myUi.keyboard.press(FakeKeyboard.MENU_KEY_CODE);
    myUi.keyboard.press(KeyEvent.VK_SHIFT); // Shift+wheel == horizontal wheel

    myUi.mouse.wheel(50, 50, -1);
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));
    assertEquals(0, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000, myTimeline.getViewRange().getMax(), EPSILON);
  }

  private static MouseWheelEvent horizontalWheelEvent(
    JPanel source, int scrollType, int scrollAmount, int wheelRotation, double preciseWheelRotation) {
    return new MouseWheelEvent(
      source, MouseWheelEvent.MOUSE_WHEEL, 0, InputEvent.SHIFT_DOWN_MASK, 50, 50, 0, 0, 0, false,
      scrollType, scrollAmount, wheelRotation, preciseWheelRotation);
  }

  @Test
  public void testPanOnNonMacScalesStreamingTimelineWithScrollAmount() {
    JPanel panel = new JPanel();
    panel.setSize(100, 100);
    new TimelineScrollbar(myTimeline, panel, /* isMac= */ false);
    double delta = myTimeline.getPanWheelDelta();

    panel.dispatchEvent(horizontalWheelEvent(panel, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 1, 1.0));
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));

    double expectedShift = delta * 3 * TimelineScrollbar.NON_MAC_STREAMING_PAN_MULTIPLIER;
    assertEquals(expectedShift, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 + expectedShift, myTimeline.getViewRange().getMax(), EPSILON);

    // Fractional preciseWheelRotation (e.g. smooth touchpad with wheelRotation == 0) is preserved.
    panel.dispatchEvent(horizontalWheelEvent(panel, MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 0, 0.25));
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));

    expectedShift += delta * 0.25 * TimelineScrollbar.NON_MAC_STREAMING_PAN_MULTIPLIER;
    assertEquals(expectedShift, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 + expectedShift, myTimeline.getViewRange().getMax(), EPSILON);

    // scrollAmount is ignored when scrollType is not WHEEL_UNIT_SCROLL.
    panel.dispatchEvent(horizontalWheelEvent(panel, MouseWheelEvent.WHEEL_BLOCK_SCROLL, 3, 1, 1.0));
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));

    expectedShift += delta * TimelineScrollbar.NON_MAC_STREAMING_PAN_MULTIPLIER;
    assertEquals(expectedShift, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 + expectedShift, myTimeline.getViewRange().getMax(), EPSILON);

    // Non-positive scrollAmount is clamped to 1 so panning never becomes a no-op.
    panel.dispatchEvent(horizontalWheelEvent(panel, MouseWheelEvent.WHEEL_UNIT_SCROLL, 0, 1, 1.0));
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));

    expectedShift += delta * TimelineScrollbar.NON_MAC_STREAMING_PAN_MULTIPLIER;
    assertEquals(expectedShift, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 + expectedShift, myTimeline.getViewRange().getMax(), EPSILON);
  }

  @Test
  public void testPanOnMacDoesNotScaleStreamingTimeline() {
    JPanel panel = new JPanel();
    panel.setSize(100, 100);
    new TimelineScrollbar(myTimeline, panel, /* isMac= */ true);
    double delta = myTimeline.getPanWheelDelta();

    panel.dispatchEvent(horizontalWheelEvent(panel, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 1, 1.0));
    myTimer.tick(TimeUnit.SECONDS.toNanos(5));

    assertEquals(delta, myTimeline.getViewRange().getMin(), EPSILON);
    assertEquals(5000 + delta, myTimeline.getViewRange().getMax(), EPSILON);
  }

  @Test
  public void testPanOnNonMacDoesNotScaleDefaultTimeline() {
    JPanel panel = new JPanel();
    panel.setSize(100, 100);
    DefaultTimeline timeline = new DefaultTimeline();
    timeline.getViewRange().set(0, 500);
    timeline.getDataRange().set(0, 5000);
    new TimelineScrollbar(timeline, panel, /* isMac= */ false);

    panel.dispatchEvent(horizontalWheelEvent(panel, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 1, 1.0));

    assertTrue(timeline.getViewRange().isSameAs(new Range(500.0, 1000.0)));
  }
}
