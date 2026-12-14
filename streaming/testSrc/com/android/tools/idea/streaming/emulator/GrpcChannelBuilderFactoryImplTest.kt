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
package com.android.tools.idea.streaming.emulator

import com.android.tools.idea.io.grpc.ManagedChannel
import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class GrpcChannelBuilderFactoryImplTest {
  @get:Rule val timeout: Timeout = Timeout.seconds(60)

  @Test
  fun newInstance_startsNoEventLoopThreads() {
    val threadsBefore = studioGrpcEventLoopThreads()
    GrpcChannelBuilderFactoryImpl()
    assertThat(studioGrpcEventLoopThreads() - threadsBefore).isEmpty()
  }

  @Test
  fun repeatedReconnects_useBoundedEventLoopAndAvoidDefaultPool() {
    val threadsBefore = studioGrpcEventLoopThreads()
    val pooledBytesBefore = defaultStudioGrpcAllocatorUsedBytes()
    val factory = GrpcChannelBuilderFactoryImpl()
    var channel: ManagedChannel? = null
    ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { socket ->
      try {
        channel = factory.newGrpcChannelBuilder(socket.inetAddress.hostAddress, socket.localPort).usePlaintext().build()
        triggerReconnects(channel!!, socket, targetAccepts = 10)
        val newThreads = studioGrpcEventLoopThreads() - threadsBefore
        assertThat(newThreads).isNotEmpty()
        assertThat(newThreads.size).isAtMost(2)
        for (thread in newThreads) {
          assertThat(thread.name).startsWith("Netty emulator-grpc")
          assertThat(thread.isDaemon).isTrue()
        }
        assertThat(defaultStudioGrpcAllocatorUsedBytes() - pooledBytesBefore).isEqualTo(0L)
      } finally {
        channel?.shutdownNow()
        channel?.awaitTermination(5, TimeUnit.SECONDS)
      }
    }
  }

  /**
   * Drives [targetAccepts] real TCP connects against [serverSocket], waiting on a latch so the test verifies actual reconnects completed
   * rather than relying on blind sleeps.
   */
  private fun triggerReconnects(channel: ManagedChannel, serverSocket: ServerSocket, targetAccepts: Int) {
    val accepted = CountDownLatch(targetAccepts)
    val stop = AtomicBoolean(false)
    val acceptor = Thread {
      while (!serverSocket.isClosed && !stop.get()) {
        runCatching {
          serverSocket.accept().close()
          accepted.countDown()
        }
      }
    }
      .apply {
        isDaemon = true
        start()
      }

    try {
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
      while (System.nanoTime() < deadline && accepted.count > 0) {
        channel.getState(/* requestConnection= */ true)
        channel.resetConnectBackoff()
        accepted.await(25, TimeUnit.MILLISECONDS)
      }
      assertThat(accepted.count).isEqualTo(0L)
    } finally {
      stop.set(true)
      serverSocket.close()
      acceptor.join(1_000)
    }
  }

  /**
   * Lists Netty event-loop threads in `studio-grpc`, excluding Netty's transient 1s `globalEventExecutor` thread spawned asynchronously
   * during group shutdown notifications.
   */
  private fun studioGrpcEventLoopThreads(): Set<Thread> =
    Thread.getAllStackTraces().keys.filterTo(mutableSetOf()) {
      it.javaClass.name.startsWith("com.android.tools.idea.io.netty.") && !it.name.startsWith("globalEventExecutor")
    }

  /**
   * Reads studio-grpc's package-private default PooledByteBufAllocator metric (gRPC 1.85.1 `Utils.getByteBufAllocator`) to verify
   * GrpcChannelBuilderFactoryImpl's ChannelOption.ALLOCATOR override prevents pinning chunks in the shared pool.
   */
  private fun defaultStudioGrpcAllocatorUsedBytes(): Long {
    val utils = Class.forName("com.android.tools.idea.io.grpc.netty.Utils")
    val allocator =
      utils.getMethod("getByteBufAllocator", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(null, false)
    val metric = allocator.javaClass.getMethod("metric").invoke(allocator)
    val direct = metric.javaClass.getMethod("usedDirectMemory").invoke(metric) as Long
    val heap = metric.javaClass.getMethod("usedHeapMemory").invoke(metric) as Long
    return direct + heap
  }
}
