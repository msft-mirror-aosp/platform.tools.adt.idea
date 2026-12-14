/*
 * Copyright (C) 2019 The Android Open Source Project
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
package com.android.tools.idea.transport;

import com.android.ddmlib.IDevice;
import com.android.tools.idea.protobuf.ByteString;
import com.android.tools.profiler.proto.Commands;
import com.android.tools.profiler.proto.Common;
import com.android.tools.profiler.proto.Transport;
import com.android.tools.idea.io.grpc.ManagedChannel;
import com.android.tools.idea.io.grpc.Server;
import com.android.tools.idea.io.grpc.inprocess.InProcessServerBuilder;
import com.android.tools.idea.io.grpc.netty.NettyChannelBuilder;
import com.android.tools.idea.io.netty.channel.EventLoopGroup;
import com.android.tools.idea.io.netty.channel.MultiThreadIoEventLoopGroup;
import com.android.tools.idea.io.netty.channel.nio.NioIoHandler;
import com.android.tools.idea.io.netty.channel.socket.nio.NioSocketChannel;
import com.android.tools.idea.io.netty.util.concurrent.DefaultThreadFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Manages the start/stop of a proxy layer that run services bridging between the transport database and device daemon.
 */
public class TransportProxy {

  public interface ProxyCommandHandler {
    Transport.ExecuteResponse execute(Commands.Command command);

    // Returns true if the registered proxy command handler should handle the command, false if the proxy should delegate to the device.
    default boolean shouldHandle(Commands.Command command) {
      return true;
    }

    /**
     * Populates event queue with a session ended event.
     */
    default void addSessionEndedEvent(BlockingDeque<Common.Event> eventQueue, long timestamp, int pid, long groupId) {
      eventQueue.offer(
        Common.Event.newBuilder().setTimestamp(timestamp).setPid(pid).setGroupId(groupId).setKind(Common.Event.Kind.SESSION)
          .setIsEnded(true).build());
    }
  }

  private Server myProxyServer;
  @NotNull private final IDevice myDevice;
  @NotNull private final ManagedChannel myTransportChannel;
  @NotNull private final EventLoopGroup myEventLoopGroup;
  @NotNull private final TransportServiceProxy myProxyService;
  @NotNull private final LinkedBlockingDeque<Common.Event> myProxyEventQueue = new LinkedBlockingDeque<>();
  // General file/byte cache used in the proxy layer.
  @NotNull private final Map<String, String> myProxyFilePathCache = Collections.synchronizedMap(new HashMap<>());

  /**
   * Creates a {@link TransportProxy} backed by a dedicated single-thread Netty NIO event loop for
   * one daemon connection.
   *
   * <p>The returned proxy owns its {@link ManagedChannel} and {@link EventLoopGroup}; callers must
   * invoke {@link #disconnect()} to release them.
   */
  @NotNull
  public static TransportProxy create(
    @NotNull IDevice ddmlibDevice,
    @NotNull Common.Device transportDevice,
    int localPort,
    int maxMessageSize) {
    EventLoopGroup eventLoopGroup = null;
    ManagedChannel transportChannel = null;
    try {
      // One daemon NIO thread is enough for localhost HTTP/2 framing; gRPC runs deframing and
      // callbacks on its application executor.
      eventLoopGroup = new MultiThreadIoEventLoopGroup(
        1, new DefaultThreadFactory("transport-device-grpc", /* daemon= */ true), NioIoHandler.newFactory());
      // gRPC requires an explicit channel type with a custom EventLoopGroup; use NioSocketChannel
      // to match the NIO group (on Linux studio-grpc otherwise defaults to Epoll).
      transportChannel = NettyChannelBuilder
        .forAddress("localhost", localPort)
        .usePlaintext()
        .maxInboundMessageSize(maxMessageSize)
        .eventLoopGroup(eventLoopGroup)
        .channelType(NioSocketChannel.class, InetSocketAddress.class)
        .build();
      return new TransportProxy(ddmlibDevice, transportDevice, transportChannel, eventLoopGroup);
    }
    catch (Throwable t) {
      try {
        shutdownTransport(transportChannel, eventLoopGroup);
      }
      catch (Throwable shutdownException) {
        t.addSuppressed(shutdownException);
      }
      throw t;
    }
  }

  private TransportProxy(
    @NotNull IDevice ddmlibDevice,
    @NotNull Common.Device transportDevice,
    @NotNull ManagedChannel transportChannel,
    @NotNull EventLoopGroup eventLoopGroup) {
    myDevice = ddmlibDevice;
    myTransportChannel = transportChannel;
    myEventLoopGroup = eventLoopGroup;
    myProxyService = new TransportServiceProxy(ddmlibDevice, transportDevice, transportChannel, myProxyEventQueue, myProxyFilePathCache);
  }

  @NotNull
  public BlockingDeque<Common.Event> getEventQueue() {
    return myProxyEventQueue;
  }

  @NotNull
  public Map<String, String> getFilePathCache() {
    return myProxyFilePathCache;
  }

  /**
   * Registers to handle specific command types in the proxy layer, useful for supporting workflows that are otherwise unavailable
   * from the device directly. e.g. pre-O memory allocation tracking and cpu traces.
   */
  public void registerProxyCommandHandler(Commands.Command.CommandType commandType,
                                          ProxyCommandHandler handler) {
    myProxyService.registerCommandHandler(commandType, handler);
  }

  public void registerEventPreprocessor(TransportEventPreprocessor eventPreprocessor) {
    myProxyService.registerEventPreprocessor(eventPreprocessor);
  }

  public void registerDataPreprocessor(TransportBytesPreprocessor dataPreprocessor) {
    myProxyService.registerDataPreprocessor(dataPreprocessor);
  }

  /**
   * Must be called as the last step of initializing the proxy server, after registering proxy services
   */
  public void initializeProxyServer(String channelName) {
    myProxyServer = InProcessServerBuilder.forName(channelName)
      .addService(myProxyService.getServiceDefinition())
      .build();
  }

  public void connect() throws IOException {
    if (myProxyServer == null) {
      throw new IllegalStateException("Proxy server has not been built");
    }
    myProxyServer.start();
  }

  public void disconnect() {
    if (myProxyServer == null) {
      throw new IllegalStateException("Proxy server has not been built");
    }
    myProxyService.disconnect();
    // Shutdown instead of shutdown now so that the proxy services have a chance to finish sending through their data.
    myProxyServer.shutdown();

    // gRPC wraps caller-supplied EventLoopGroups in FixedObjectPool and never shuts them down,
    // so terminate the channel first and then shut down myEventLoopGroup.
    shutdownTransport(myTransportChannel, myEventLoopGroup);
  }

  private static void shutdownTransport(@Nullable ManagedChannel channel, @Nullable EventLoopGroup eventLoopGroup) {
    try {
      if (channel != null) {
        if (!channel.isShutdown()) {
          channel.shutdown();
        }
        try {
          if (!channel.awaitTermination(2, TimeUnit.SECONDS)) {
            channel.shutdownNow();
            channel.awaitTermination(1, TimeUnit.SECONDS);
          }
        }
        catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          channel.shutdownNow();
        }
      }
    }
    finally {
      if (eventLoopGroup != null) {
        eventLoopGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS);
      }
    }
  }

  @NotNull
  public IDevice getDevice() {
    return myDevice;
  }

  @NotNull
  public ManagedChannel getTransportChannel() {
    return myTransportChannel;
  }
}
