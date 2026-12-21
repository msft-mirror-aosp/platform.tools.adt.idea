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
package com.android.tools.adtui.compose

import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.diagnostic.ControlFlowException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import org.junit.Test

class ComposePanelFailuresTest {
  private val listener = RecordingListener()

  /** An instance of its own, so that the tests need no application and leave no listener behind for other tests. */
  private val composePanelFailures = ComposePanelFailures().also { it.listener = listener }
  private var nanoTime = 0L
  private val failures = PanelFailures(composePanelFailures, "test.Panel#1") { nanoTime }

  @Test
  fun panelIsWatchedOnlyWhileThereIsAListener() {
    assertThat(composePanelFailures.ofPanel("test.Panel#1")).isNotNull()

    composePanelFailures.listener = null

    assertThat(composePanelFailures.ofPanel("test.Panel#1")).isNull()
  }

  @Test
  fun errorIsReportedAndPassedOn() {
    val error = IllegalStateException("from the panel")

    val passedOn = thrownBy { failures.onException(error) }

    assertThat(passedOn).isSameAs(error)
    assertThat(listener.errors).containsExactly("test.Panel#1" to error)
  }

  @Test
  fun errorIsPassedOnEvenIfTheListenerFails() {
    composePanelFailures.listener = listenerThatThrows(AssertionError("from the listener"))
    val error = IllegalStateException("from the panel")

    val passedOn = thrownBy { failures.onException(error) }

    assertThat(passedOn).isSameAs(error)
  }

  @Test
  fun errorIsPassedOnEvenIfTheListenerIsCancelled() {
    composePanelFailures.listener = listenerThatThrows(CancellationException("from the listener"))
    val error = IllegalStateException("from the panel")

    val passedOn = thrownBy { failures.onException(error) }

    assertThat(passedOn).isSameAs(error)
  }

  @Test
  fun deathIsReportedWithTheErrorThatCameJustBefore() {
    val error = IllegalStateException("from the panel")
    thrownBy { failures.onException(error) }
    nanoTime += TimeUnit.MILLISECONDS.toNanos(5)

    failures.panelDied()

    assertThat(listener.deaths).containsExactly("test.Panel#1" to error)
  }

  @Test
  fun deathIsReportedWithoutCauseIfThereWasNoError() {
    failures.panelDied()

    assertThat(listener.deaths).containsExactly("test.Panel#1" to null)
  }

  @Test
  fun errorThatThePanelSurvivedIsNotTheCauseOfALaterDeath() {
    thrownBy { failures.onException(IllegalStateException("from the panel")) }
    nanoTime += TimeUnit.MINUTES.toNanos(5)

    failures.panelDied()

    assertThat(listener.deaths).containsExactly("test.Panel#1" to null)
  }

  @Test
  fun listenerThatFailsDoesNotStopTheCodeThatNoticedTheDeath() {
    composePanelFailures.listener = listenerThatThrows(AssertionError("from the listener"))

    assertThat(thrownBy { failures.panelDied() }).isNull()
  }

  @Test
  fun cancellationOfTheListenerReachesTheCodeThatNoticedTheDeath() {
    val cancellation = CancellationException("from the listener")
    composePanelFailures.listener = listenerThatThrows(cancellation)

    assertThat(thrownBy { failures.panelDied() }).isSameAs(cancellation)
  }

  @Test
  fun otherControlFlowExceptionOfTheListenerDoesNotReachTheCodeThatNoticedTheDeath() {
    // The death is noticed at the top of a coroutine. An exception that leaves it there would be logged as an error, which a control-flow
    // exception must never be.
    val controlFlow = object : RuntimeException("from the listener"), ControlFlowException {}
    composePanelFailures.listener = listenerThatThrows(controlFlow)

    assertThat(thrownBy { failures.panelDied() }).isNull()
  }

  @Test
  fun listenerOfAnotherInstanceIsNotTold() {
    // Every application has an instance of its own, so a listener that one test sets is not told about the panels of another test.
    val otherListener = RecordingListener()
    ComposePanelFailures().listener = otherListener

    thrownBy { failures.onException(IllegalStateException("from the panel")) }
    failures.panelDied()

    assertThat(otherListener.errors).isEmpty()
    assertThat(otherListener.deaths).isEmpty()
  }

  @Test
  fun nothingIsReportedOnceTheListenerIsRemoved() {
    composePanelFailures.listener = null
    val error = IllegalStateException("from the panel")

    val passedOn = thrownBy { failures.onException(error) }
    failures.panelDied()

    assertThat(passedOn).isSameAs(error)
    assertThat(listener.errors).isEmpty()
    assertThat(listener.deaths).isEmpty()
  }
}

/** Remembers what it was told, as pairs of the instance ID of the panel and the error. */
internal class RecordingListener : ComposePanelFailureListener {
  val errors = mutableListOf<Pair<String, Throwable>>()
  val deaths = mutableListOf<Pair<String, Throwable?>>()

  override fun errorInPanel(instanceId: String, error: Throwable) {
    errors += instanceId to error
  }

  override fun panelDied(instanceId: String, cause: Throwable?) {
    deaths += instanceId to cause
  }
}

/** A listener that throws [throwable] whatever it is told. */
private fun listenerThatThrows(throwable: Throwable) =
  object : ComposePanelFailureListener {
    override fun errorInPanel(instanceId: String, error: Throwable) = throw throwable

    override fun panelDied(instanceId: String, cause: Throwable?) = throw throwable
  }

/** What [block] throws, or null if it throws nothing. */
internal fun thrownBy(block: () -> Unit): Throwable? =
  try {
    block()
    null
  } catch (t: Throwable) {
    t
  }
