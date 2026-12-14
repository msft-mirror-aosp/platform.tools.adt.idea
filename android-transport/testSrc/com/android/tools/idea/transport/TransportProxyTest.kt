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
package com.android.tools.idea.transport

import com.android.ddmlib.IDevice
import com.android.sdklib.AndroidVersion
import com.android.tools.idea.io.grpc.ManagedChannel
import com.android.tools.profiler.proto.Common
import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class TransportProxyTest {
  @get:Rule val timeout: Timeout = Timeout.seconds(60)

  @Test
  fun repeatedReconnects_useSingleBoundedEventLoop() {
    val threadsBefore = studioGrpcEventLoopThreads()
    ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { socket ->
      val proxy = createInitializedProxy(socket.localPort)
      try {
        triggerReconnects(proxy.transportChannel, socket, targetAccepts = 10)
        val newThreads = studioGrpcEventLoopThreads() - threadsBefore
        assertThat(newThreads).hasSize(1)
        assertThat(newThreads.single().name).startsWith("transport-device-grpc")
        assertThat(newThreads.single().isDaemon).isTrue()
      } finally {
        proxy.disconnect()
        waitUntil { (studioGrpcEventLoopThreads() - threadsBefore).isEmpty() }
        assertThat(studioGrpcEventLoopThreads() - threadsBefore).isEmpty()
      }
    }
  }

  @Test
  fun disconnect_shutsDownChannelAndTerminatesEventLoop() {
    val threadsBefore = studioGrpcEventLoopThreads()
    ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { socket ->
      val proxy = createInitializedProxy(socket.localPort)
      try {
        triggerReconnects(proxy.transportChannel, socket, targetAccepts = 1)
        val newThreads = studioGrpcEventLoopThreads() - threadsBefore
        assertThat(newThreads).hasSize(1)
        assertThat(newThreads.single().name).startsWith("transport-device-grpc")

        proxy.disconnect()
        assertThat(proxy.transportChannel.isShutdown).isTrue()
        assertThat(proxy.transportChannel.isTerminated).isTrue()
        waitUntil { (studioGrpcEventLoopThreads() - threadsBefore).isEmpty() }
        assertThat(studioGrpcEventLoopThreads() - threadsBefore).isEmpty()
      } finally {
        proxy.disconnect()
      }
    }
  }

  private fun mockDevice(): IDevice =
    mock<IDevice>().apply {
      whenever(clients).thenReturn(emptyArray())
      whenever(profileableClients).thenReturn(emptyArray())
      whenever(serialNumber).thenReturn("test-serial")
      whenever(version).thenReturn(AndroidVersion(30))
    }

  private fun createInitializedProxy(port: Int): TransportProxy {
    val proxy = TransportProxy.create(mockDevice(), Common.Device.getDefaultInstance(), port, 4 * 1024 * 1024)
    proxy.initializeProxyServer("test-transport-proxy-$port")
    try {
      proxy.connect()
    } catch (t: Throwable) {
      proxy.disconnect()
      throw t
    }
    return proxy
  }

  /**
   * Drives [targetAccepts] real TCP connects against [serverSocket], waiting on a latch so the test verifies actual reconnects completed
   * rather than relying on blind sleeps.
   */
  private fun triggerReconnects(
    channel: ManagedChannel,
    serverSocket: ServerSocket,
    targetAccepts: Int,
  ) {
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

  private fun waitUntil(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (System.nanoTime() < deadline && !condition()) {
      Thread.sleep(20)
    }
  }
}
