/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.idea.streaming.emulator

import com.android.tools.idea.io.grpc.ManagedChannelBuilder
import com.android.tools.idea.io.grpc.netty.NettyChannelBuilder
import com.android.tools.idea.io.netty.buffer.PooledByteBufAllocator
import com.android.tools.idea.io.netty.channel.ChannelOption
import com.android.tools.idea.io.netty.channel.EventLoopGroup
import com.android.tools.idea.io.netty.channel.MultiThreadIoEventLoopGroup
import com.android.tools.idea.io.netty.channel.nio.NioIoHandler
import com.android.tools.idea.io.netty.channel.socket.nio.NioSocketChannel
import com.android.tools.idea.io.netty.util.concurrent.DefaultThreadFactory
import java.net.InetSocketAddress

/**
 * Default implementation of [GrpcChannelBuilderFactory].
 *
 * Uses a lazily created 2-thread daemon Netty NIO event loop group and a shared 1-arena direct pooled allocator instead of studio-grpc's
 * CPU-scaled defaults.
 */
class GrpcChannelBuilderFactoryImpl : GrpcChannelBuilderFactory {

  private val eventLoopGroup: EventLoopGroup by lazy {
    // Two daemon NIO threads (started lazily on channel registration) keep dual-emulator sessions
    // independent while handling localhost HTTP/2 framing; gRPC runs deframing and callbacks on
    // its application executor.
    // Not shut down via Disposable on this application service: IntelliJ disposes lazily created
    // services before RunningEmulatorCatalog's child EmulatorControllers (LIFO), which would close
    // sockets before setVmState(SHUTDOWN) flushes on IDE exit. The "Netty " prefix matches
    // ThreadLeakTracker's allowlist for app-lifetime Netty loops.
    MultiThreadIoEventLoopGroup(
      2,
      DefaultThreadFactory("Netty emulator-grpc", /* daemon= */ true),
      NioIoHandler.newFactory(),
    )
  }

  override fun newGrpcChannelBuilder(host: String, port: Int): ManagedChannelBuilder<*> {
    // gRPC requires an explicit channel type with a custom EventLoopGroup; use NioSocketChannel
    // to match the NIO group (on Linux studio-grpc otherwise defaults to Epoll).
    return NettyChannelBuilder.forAddress(host, port)
      .eventLoopGroup(eventLoopGroup)
      .channelType(NioSocketChannel::class.java, InetSocketAddress::class.java)
      .withOption(ChannelOption.ALLOCATOR, AllocatorHolder.instance)
  }

  private object AllocatorHolder {
    // Shared across GrpcChannelBuilderFactoryImpl instances so long-lived caller threads do not
    // pin separate 2 MiB direct chunks and FastThreadLocal slots via PoolThreadLocalCache.
    // With nHeapArena=0 and nDirectArena=1, ioBuffer() uses the single pooled direct arena
    // (2 MiB chunks: 8 KiB << 8) while heap requests fall back to unpooled heap buffers.
    val instance =
      PooledByteBufAllocator(
        PooledByteBufAllocator.defaultPreferDirect(),
        /* nHeapArena= */ 0,
        /* nDirectArena= */ 1,
        PooledByteBufAllocator.defaultPageSize(),
        /* maxOrder= */ 8,
        PooledByteBufAllocator.defaultSmallCacheSize(),
        PooledByteBufAllocator.defaultNormalCacheSize(),
        PooledByteBufAllocator.defaultUseCacheForAllThreads(),
      )
  }
}
