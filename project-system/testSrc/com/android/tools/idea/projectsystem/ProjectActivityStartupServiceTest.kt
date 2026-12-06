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
package com.android.tools.idea.projectsystem

import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.progress.ProcessCanceledException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.junit.Test

/** Tests for [ProjectActivityStartupService]. */
class ProjectActivityStartupServiceTest {

  private class TestStartupService<T> : ProjectActivityStartupService<T>() {
    suspend fun executeInitialization(action: suspend () -> T): T = runInitialization(action)
  }

  @Test
  fun awaitInitialization_suspendsUntilRunInitializationCompletes(): Unit = runBlocking {
    val service = TestStartupService<String>()
    val started = CompletableDeferred<Unit>()
    val gate = CompletableDeferred<String>()

    val firstAwaiter = async(start = CoroutineStart.UNDISPATCHED) { service.awaitInitialization() }
    val secondAwaiter = async(start = CoroutineStart.UNDISPATCHED) { service.awaitInitialization() }
    assertThat(firstAwaiter.isCompleted).isFalse()
    assertThat(secondAwaiter.isCompleted).isFalse()

    val runner =
      async(start = CoroutineStart.UNDISPATCHED) {
        service.executeInitialization {
          started.complete(Unit)
          gate.await()
        }
      }
    started.await()
    assertThat(firstAwaiter.isCompleted).isFalse()
    assertThat(secondAwaiter.isCompleted).isFalse()
    assertThat(runner.isCompleted).isFalse()

    gate.complete("initialized")

    assertThat(runner.await()).isEqualTo("initialized")
    assertThat(firstAwaiter.await()).isEqualTo("initialized")
    assertThat(secondAwaiter.await()).isEqualTo("initialized")
  }

  @Test
  fun awaitInitialization_afterCompletion_returnsImmediatelyWithoutReRunning(): Unit = runBlocking {
    val service = TestStartupService<Int>()
    var invocations = 0

    val result = service.executeInitialization {
      invocations++
      42
    }

    assertThat(result).isEqualTo(42)
    assertThat(service.awaitInitialization()).isEqualTo(42)
    assertThat(service.awaitInitialization()).isEqualTo(42)
    assertThat(invocations).isEqualTo(1)
  }

  @Test
  fun runInitialization_exception_propagatesToRunnerAndAwaiters(): Unit = runBlocking {
    supervisorScope {
      val service = TestStartupService<Unit>()
      val awaiter = async(start = CoroutineStart.UNDISPATCHED) { service.awaitInitialization() }

      val runnerError =
        assertThrows<IllegalStateException> {
          service.executeInitialization { throw IllegalStateException("startup failure") }
        }
      assertThat(runnerError).hasMessageThat().isEqualTo("startup failure")

      val concurrentAwaiterError = assertThrows<IllegalStateException> { awaiter.await() }
      assertThat(concurrentAwaiterError).hasMessageThat().isEqualTo("startup failure")

      val subsequentAwaiterError = assertThrows<IllegalStateException> { service.awaitInitialization() }
      assertThat(subsequentAwaiterError).hasMessageThat().isEqualTo("startup failure")
    }
  }

  @Test
  fun runInitialization_cancellation_propagatesToAwaiters(): Unit = runBlocking {
    val service = TestStartupService<Unit>()
    val started = CompletableDeferred<Unit>()
    val neverCompletes = CompletableDeferred<Unit>()
    val awaiter = async(start = CoroutineStart.UNDISPATCHED) { service.awaitInitialization() }

    val runner =
      async(start = CoroutineStart.UNDISPATCHED) {
        service.executeInitialization {
          started.complete(Unit)
          neverCompletes.await()
        }
      }
    started.await()
    runner.cancel(CancellationException("cancelled"))

    val concurrentAwaiterError = assertThrows<CancellationException> { awaiter.await() }
    assertThat(concurrentAwaiterError).hasMessageThat().isEqualTo("cancelled")
    assertThat(runner.isCancelled).isTrue()

    val subsequentAwaiterError = assertThrows<CancellationException> { service.awaitInitialization() }
    assertThat(subsequentAwaiterError).hasMessageThat().isEqualTo("cancelled")
  }

  @Test
  fun runInitialization_calledTwice_preservesInitialResult(): Unit = runBlocking {
    val service = TestStartupService<String>()
    val first = service.executeInitialization { "first" }
    var secondActionExecuted = false
    val second = service.executeInitialization {
      secondActionExecuted = true
      "second"
    }

    assertThat(first).isEqualTo("first")
    assertThat(secondActionExecuted).isTrue()
    assertThat(second).isEqualTo("first")
    assertThat(service.awaitInitialization()).isEqualTo("first")
  }

  @Test
  fun runInitialization_calledTwice_rethrowsCancellationWithoutOverwritingResult(): Unit = runBlocking {
    val service = TestStartupService<String>()
    assertThat(service.executeInitialization { "first" }).isEqualTo("first")

    val cancellationError =
      assertThrows<CancellationException> {
        service.executeInitialization { throw CancellationException("second cancelled") }
      }
    assertThat(cancellationError).hasMessageThat().isEqualTo("second cancelled")

    assertThrows<ProcessCanceledException> {
      service.executeInitialization { throw ProcessCanceledException() }
    }

    assertThat(service.awaitInitialization()).isEqualTo("first")
  }

  private suspend inline fun <reified T : Throwable> assertThrows(block: suspend () -> Unit): T {
    try {
      block()
    } catch (e: Throwable) {
      if (e is T) return e
      throw AssertionError("Expected ${T::class.java.name} but caught $e", e)
    }
    throw AssertionError("Expected ${T::class.java.name} to be thrown")
  }
}
