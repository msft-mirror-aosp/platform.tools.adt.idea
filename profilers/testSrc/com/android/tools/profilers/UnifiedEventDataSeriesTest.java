/*
 * Copyright (C) 2018 The Android Open Source Project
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
package com.android.tools.profilers;

import com.android.tools.adtui.model.FakeTimer;
import com.android.tools.adtui.model.Range;
import com.android.tools.adtui.model.SeriesData;
import com.android.tools.idea.transport.faketransport.FakeGrpcChannel;
import com.android.tools.idea.transport.faketransport.FakeTransportService;
import com.android.tools.profiler.proto.Common;
import com.android.tools.profiler.proto.Cpu;
import com.google.common.truth.Truth;
import com.intellij.util.containers.ContainerUtil;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;

public class UnifiedEventDataSeriesTest {
  // Use an arbitrary stream id because we don't care in the data series.
  private static final int STREAM_ID = 1;
  private static final int GROUP_ID_1 = 1;
  private static final int GROUP_ID_2 = 2;

  private final FakeTransportService myService = new FakeTransportService(new FakeTimer());
  @Rule public FakeGrpcChannel myGrpcChannel = new FakeGrpcChannel("UnifiedEventDataSeriesTest", myService);

  private static Common.Event generateEvent(long timestampUs, long groupId, long value) {
    return Common.Event.newBuilder()
      .setTimestamp(TimeUnit.MICROSECONDS.toNanos(timestampUs))
      .setKind(Common.Event.Kind.CPU_USAGE)
      .setGroupId(groupId)
      .setCpuUsage(Cpu.CpuUsageData.newBuilder().setAppCpuTimeInMillisec(value))
      .build();
  }

  @Test
  public void testGetDataForXRange() {
    myService.addEventToStream(STREAM_ID, generateEvent(3, GROUP_ID_1, 30));
    myService.addEventToStream(STREAM_ID, generateEvent(1, GROUP_ID_1, 10));
    myService.addEventToStream(STREAM_ID, generateEvent(5, GROUP_ID_1, 50));
    myService.addEventToStream(STREAM_ID, generateEvent(2, GROUP_ID_2, 20));
    myService.addEventToStream(STREAM_ID, generateEvent(4, GROUP_ID_2, 40));
    myService.addEventToStream(STREAM_ID, generateEvent(6, GROUP_ID_2, 60));

    UnifiedEventDataSeries<Long> series1 = new UnifiedEventDataSeries<>(new ProfilerClient(myGrpcChannel.getChannel()).getTransportClient(),
                                                                        STREAM_ID,
                                                                        0,
                                                                        Common.Event.Kind.CPU_USAGE,
                                                                        GROUP_ID_1,
                                                                        UnifiedEventDataSeries.fromFieldToDataExtractor(
                                                                          event -> event.getCpuUsage().getAppCpuTimeInMillisec()));
    List<SeriesData<Long>> data1 = series1.getDataForRange(new Range(Integer.MIN_VALUE, Integer.MAX_VALUE));
    Truth.assertThat(ContainerUtil.map(data1, data -> data.x)).containsExactly(1L, 3L, 5L);
    Truth.assertThat(ContainerUtil.map(data1, data -> data.value)).containsExactly(10L, 30L, 50L);

    UnifiedEventDataSeries<Long> series2 = new UnifiedEventDataSeries<>(new ProfilerClient(myGrpcChannel.getChannel()).getTransportClient(),
                                                                        STREAM_ID,
                                                                        0,
                                                                        Common.Event.Kind.CPU_USAGE,
                                                                        GROUP_ID_2,
                                                                        UnifiedEventDataSeries.fromFieldToDataExtractor(
                                                                          event -> event.getCpuUsage().getAppCpuTimeInMillisec()));
    List<SeriesData<Long>> data2 = series2.getDataForRange(new Range(Integer.MIN_VALUE, Integer.MAX_VALUE));
    Truth.assertThat(ContainerUtil.map(data2, data -> data.x)).containsExactly(2L, 4L, 6L);
    Truth.assertThat(ContainerUtil.map(data2, data -> data.value)).containsExactly(20L, 40L, 60L);
  }

  @Test(expected = AssertionError.class)
  public void testAssertOnMultipleGroupData() {
    myService.addEventToStream(STREAM_ID, generateEvent(1, GROUP_ID_1, 10));
    myService.addEventToStream(STREAM_ID, generateEvent(2, GROUP_ID_2, 20));

    // Querying a multiple-group data kind without a group id triggers an assert.
    UnifiedEventDataSeries<Long> series1 = new UnifiedEventDataSeries<>(new ProfilerClient(myGrpcChannel.getChannel()).getTransportClient(),
                                                                        STREAM_ID,
                                                                        0,
                                                                        Common.Event.Kind.CPU_USAGE,
                                                                        UnifiedEventDataSeries.DEFAULT_GROUP_ID,
                                                                        UnifiedEventDataSeries.fromFieldToDataExtractor(
                                                                          event -> event.getCpuUsage().getAppCpuTimeInMillisec()));
    series1.getDataForRange(new Range(Integer.MIN_VALUE, Integer.MAX_VALUE));
  }
}