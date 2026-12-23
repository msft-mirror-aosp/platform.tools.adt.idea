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
package com.android.tools.idea.streaming.device

import com.android.testutils.waitForCondition
import com.android.tools.idea.concurrency.createCoroutineScope
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.replaceService
import java.io.EOFException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions

/** Tests for [AudioDecoder] and [AudioDecoder.AudioPlayer]. */
class AudioDecoderTest {
  private val applicationRule = ApplicationRule()
  private val disposableRule = DisposableRule()
  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(applicationRule).around(disposableRule)

  @Test
  fun audioPlayerStopInterruptsAndJoinsIdleThread() {
    val started = CountDownLatch(1)
    val flushed = AtomicBoolean(false)
    val closed = AtomicBoolean(false)
    val line = createFakeSourceDataLine(onStart = { started.countDown() }, onFlush = { flushed.set(true) }, onClose = { closed.set(true) })
    val service = createFakeAudioSystemService { line }

    val player = AudioDecoder.AudioPlayer(2, 48_000, 16, service)
    player.start()
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()

    player.stop()
    assertThat(player.stopped).isTrue()
    assertThat(flushed.get()).isTrue()
    assertThat(closed.get()).isTrue()
  }

  @Test
  fun audioPlayerStopBeforeStartDoesNotRequestLine() {
    val lineRequests = AtomicInteger(0)
    val service = createFakeAudioSystemService {
      lineRequests.incrementAndGet()
      createFakeSourceDataLine()
    }

    val player = AudioDecoder.AudioPlayer(2, 48_000, 16, service)
    player.stop()
    player.start()
    player.stop() // Waits for the player's thread to terminate.
    assertThat(lineRequests.get()).isEqualTo(0)
  }

  @Test
  fun audioPlayerStopBeforeOpenDoesNotOpenLine() {
    val inGetLine = CountDownLatch(1)
    val releaseGetLine = CountDownLatch(1)
    val opened = AtomicBoolean(false)
    val line = createFakeSourceDataLine(onOpen = { opened.set(true) })
    val service = createFakeAudioSystemService {
      inGetLine.countDown()
      runCatching { releaseGetLine.await(5, TimeUnit.SECONDS) }
      line
    }

    val player = AudioDecoder.AudioPlayer(2, 48_000, 16, service)
    player.start()
    assertThat(inGetLine.await(5, TimeUnit.SECONDS)).isTrue()

    val stopper = Thread { player.stop() }.apply { start() }
    waitForCondition(5.seconds) { player.stopped }
    releaseGetLine.countDown()
    stopper.join(5_000)
    assertThat(stopper.isAlive).isFalse()
    assertThat(opened.get()).isFalse()
  }

  @Test
  fun audioPlayerClosesLineWhenStoppedDuringWrite() {
    val inWrite = CountDownLatch(1)
    val releaseWrite = CountDownLatch(1)
    val closed = AtomicBoolean(false)
    val line =
      createFakeSourceDataLine(
        onWrite = {
          inWrite.countDown()
          runCatching { releaseWrite.await(5, TimeUnit.SECONDS) }
        },
        onClose = { closed.set(true) },
      )
    val service = createFakeAudioSystemService { line }

    val player = AudioDecoder.AudioPlayer(2, 48_000, 16, service)
    player.start()
    player.play(checkNotNull(player.getBuffer()))
    assertThat(inWrite.await(5, TimeUnit.SECONDS)).isTrue()

    val stopper = Thread { player.stop() }.apply { start() }
    waitForCondition(5.seconds) { player.stopped }
    releaseWrite.countDown()
    stopper.join(5_000)
    assertThat(stopper.isAlive).isFalse()
    assertThat(closed.get()).isTrue()
  }

  @Test
  fun audioPlayerUsesCapturedAudioSystemServiceAfterGlobalReplacement() {
    val inStart = CountDownLatch(1)
    val releaseStart = CountDownLatch(1)
    val usedService = AtomicReference<String>()
    val initialService = createFakeAudioSystemService {
      inStart.countDown()
      runCatching { releaseStart.await(5, TimeUnit.SECONDS) }
      usedService.set("initial")
      createFakeSourceDataLine()
    }
    val replacementService = createFakeAudioSystemService {
      usedService.set("replacement")
      createFakeSourceDataLine()
    }
    ApplicationManager.getApplication().replaceService(AudioSystemService::class.java, initialService, disposableRule.disposable)

    val player = AudioDecoder.AudioPlayer(2, 48_000, 16, initialService)
    ApplicationManager.getApplication().replaceService(AudioSystemService::class.java, replacementService, disposableRule.disposable)
    player.start()
    assertThat(inStart.await(5, TimeUnit.SECONDS)).isTrue()
    releaseStart.countDown()
    player.stop()
    assertThat(usedService.get()).isEqualTo("initial")
  }

  @Test
  fun audioPlayerStopsAndUnblocksGetBufferWhenGetSourceDataLineThrows() {
    val inGetLine = CountDownLatch(1)
    val releaseFailure = CountDownLatch(1)
    val service = createFakeAudioSystemService {
      inGetLine.countDown()
      runCatching { releaseFailure.await(5, TimeUnit.SECONDS) }
      throw LineUnavailableException("Audio line unavailable")
    }

    val player = AudioDecoder.AudioPlayer(2, 48_000, 16, service)
    player.start()
    assertThat(inGetLine.await(5, TimeUnit.SECONDS)).isTrue()
    player.play(checkNotNull(player.getBuffer()))
    player.play(checkNotNull(player.getBuffer()))

    val thirdBuffer = AtomicReference<ByteArray?>(ByteArray(1))
    val reader = Thread { thirdBuffer.set(player.getBuffer()) }.apply { start() }
    // Make sure that getBuffer() is blocked before the failure.
    waitForCondition(5.seconds) { reader.state == Thread.State.WAITING }

    releaseFailure.countDown()
    reader.join(5_000)
    assertThat(reader.isAlive).isFalse()
    assertThat(thirdBuffer.get()).isNull()
    assertThat(player.stopped).isTrue()
    assertThat(player.getBuffer()).isNull()
    player.stop()
  }

  @Test
  fun audioPlayerStopsAndUnblocksGetBufferWhenOpenThrows() {
    val inOpen = CountDownLatch(1)
    val releaseFailure = CountDownLatch(1)
    val closed = AtomicBoolean(false)
    val line =
      createFakeSourceDataLine(
        onOpen = {
          inOpen.countDown()
          runCatching { releaseFailure.await(5, TimeUnit.SECONDS) }
          throw LineUnavailableException("Cannot open audio line")
        },
        onClose = { closed.set(true) },
      )
    val service = createFakeAudioSystemService { line }

    val player = AudioDecoder.AudioPlayer(2, 48_000, 16, service)
    player.start()
    assertThat(inOpen.await(5, TimeUnit.SECONDS)).isTrue()
    player.play(checkNotNull(player.getBuffer()))
    player.play(checkNotNull(player.getBuffer()))

    val thirdBuffer = AtomicReference<ByteArray?>(ByteArray(1))
    val reader = Thread { thirdBuffer.set(player.getBuffer()) }.apply { start() }
    // Make sure that getBuffer() is blocked before the failure.
    waitForCondition(5.seconds) { reader.state == Thread.State.WAITING }

    releaseFailure.countDown()
    reader.join(5_000)
    assertThat(reader.isAlive).isFalse()
    assertThat(thirdBuffer.get()).isNull()
    assertThat(player.stopped).isTrue()
    assertThat(closed.get()).isFalse()
    assertThat(player.getBuffer()).isNull()
    player.stop()
  }

  @Test
  fun audioDecoderTerminatesAfterMuteAndCancel() = runBlocking {
    val service = createFakeAudioSystemService { createFakeSourceDataLine() }
    ApplicationManager.getApplication().replaceService(AudioSystemService::class.java, service, disposableRule.disposable)

    val reading = CompletableDeferred<Unit>()
    val channel =
      mock<SuspendingSocketChannel> {
        onBlocking { readFully(any(), any(), any()) } doSuspendableAnswer
          {
            reading.complete(Unit)
            CompletableDeferred<Unit>().await()
          }
      }
    val scope = disposableRule.disposable.createCoroutineScope(Dispatchers.IO)
    val decoder = AudioDecoder(channel, scope)
    decoder.start(playAudio = true)
    withTimeout(5.seconds) { reading.await() }

    assertThat(decoder.mute()).isTrue()
    assertThat(decoder.mute()).isFalse()
    scope.cancel()
    withTimeout(5.seconds) { scope.joinChildren() }

    val cancelledChannel = mock<SuspendingSocketChannel>()
    val cancelledDecoder = AudioDecoder(cancelledChannel, scope)
    cancelledDecoder.start(playAudio = true)
    assertThat(cancelledDecoder.mute()).isFalse()
    verifyNoInteractions(cancelledChannel)
  }

  @Test
  fun audioDecoderUnmuteIsIgnoredAfterEndOfStream() = runBlocking {
    val service = createFakeAudioSystemService { createFakeSourceDataLine() }
    ApplicationManager.getApplication().replaceService(AudioSystemService::class.java, service, disposableRule.disposable)

    val channel =
      mock<SuspendingSocketChannel> { onBlocking { readFully(any(), any(), any()) } doSuspendableAnswer { throw EOFException() } }
    // The scope remains active, so only the end of the stream can prevent playback from being activated.
    val scope = disposableRule.disposable.createCoroutineScope(Dispatchers.IO)
    val decoder = AudioDecoder(channel, scope)
    decoder.start(playAudio = false)
    withTimeout(5.seconds) { scope.joinChildren() }

    assertThat(decoder.unmute()).isFalse()
    assertThat(decoder.mute()).isFalse()
  }

  @Test
  fun audioDecoderUnmuteIsIgnoredAfterScopeCancellation() = runBlocking {
    val service = createFakeAudioSystemService { createFakeSourceDataLine() }
    ApplicationManager.getApplication().replaceService(AudioSystemService::class.java, service, disposableRule.disposable)

    val reading = CompletableDeferred<Unit>()
    val channel =
      mock<SuspendingSocketChannel> {
        onBlocking { readFully(any(), any(), any()) } doSuspendableAnswer
          {
            reading.complete(Unit)
            CompletableDeferred<Unit>().await()
          }
      }
    val scope = disposableRule.disposable.createCoroutineScope(Dispatchers.IO)
    val decoder = AudioDecoder(channel, scope)
    decoder.start(playAudio = false)
    withTimeout(5.seconds) { reading.await() }
    assertThat(decoder.unmute()).isTrue()
    assertThat(decoder.mute()).isTrue()

    scope.cancel()
    assertThat(decoder.unmute()).isFalse()
    assertThat(decoder.mute()).isFalse()
    withTimeout(5.seconds) { scope.joinChildren() }
  }
}

private fun createFakeAudioSystemService(provider: (AudioFormat) -> SourceDataLine): AudioSystemService =
  object : AudioSystemService() {
    override fun getSourceDataLine(audioFormat: AudioFormat): SourceDataLine = provider(audioFormat)
  }

private fun createFakeSourceDataLine(
  onOpen: () -> Unit = {},
  onStart: () -> Unit = {},
  onWrite: () -> Unit = {},
  onFlush: () -> Unit = {},
  onClose: () -> Unit = {},
): SourceDataLine =
  Proxy.newProxyInstance(SourceDataLine::class.java.classLoader, arrayOf(SourceDataLine::class.java)) { proxy, method, args ->
    when (method.name) {
      "open" -> {
        onOpen()
        null
      }
      "start" -> {
        onStart()
        null
      }
      "write" -> {
        onWrite()
        args[2] as Int
      }
      "flush" -> {
        onFlush()
        null
      }
      "close" -> {
        onClose()
        null
      }
      "stop",
      "drain" -> null
      "isOpen" -> true
      "toString" -> "FakeSourceDataLine"
      "hashCode" -> System.identityHashCode(proxy)
      "equals" -> proxy === args[0]
      else -> throw UnsupportedOperationException("Unexpected SourceDataLine call: ${method.name}")
    }
  } as SourceDataLine

private suspend fun CoroutineScope.joinChildren() = coroutineContext.job.children.forEach { it.join() }
