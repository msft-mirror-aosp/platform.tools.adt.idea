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

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.WindowExceptionHandler
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException

/** Is told about the failures of the panels that [StudioComposePanel] creates. */
interface ComposePanelFailureListener {
  /**
   * An error left the Compose code of the panel with [instanceId]: a composable function, an effect, a coroutine or an event handler threw
   * it. The panel may still work afterwards.
   *
   * This is called before the error is passed on, on the thread where the error surfaced.
   */
  fun errorInPanel(instanceId: String, error: Throwable)

  /**
   * The panel with [instanceId] no longer updates, because its Recomposer stopped while the panel is in a window. This is called on the
   * EDT.
   *
   * @param cause the error that left the panel just before, or null if there was none
   */
  fun panelDied(instanceId: String, cause: Throwable?)
}

/**
 * Detects the failures of the panels that [StudioComposePanel] creates, and reports them to the [listener].
 *
 * It is a service of the application, so every application has its own listener, and a test can create an instance of its own.
 */
@Service(Service.Level.APP)
class ComposePanelFailures {
  /**
   * Is told about the failures of every panel that is created while this is set. A panel that is created while this is null is not watched,
   * and works exactly as it does without this class.
   */
  @Volatile var listener: ComposePanelFailureListener? = null

  /** Detects the failures of the panel with [instanceId], or null if there is no [listener] to report them to. */
  internal fun ofPanel(instanceId: String): PanelFailures? = if (listener != null) PanelFailures(this, instanceId) else null

  companion object {
    /** The instance of the application. */
    @JvmStatic fun getInstance(): ComposePanelFailures = service()
  }
}

/**
 * Reports the failures of one panel to the listener of [composePanelFailures].
 *
 * As the [WindowExceptionHandler] of the panel, it gets every error that leaves the panel's Compose code.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal class PanelFailures(
  private val composePanelFailures: ComposePanelFailures,
  private val instanceId: String,
  private val nanoTime: () -> Long = System::nanoTime,
) : WindowExceptionHandler {
  private class TimedError(val error: Throwable, val nanoTime: Long)

  /** The last error that left the panel. An error can leave the panel on any thread, and the death of the panel is reported on the EDT. */
  private val lastError = AtomicReference<TimedError?>()

  override fun onException(throwable: Throwable) {
    lastError.set(TimedError(throwable, nanoTime()))
    try {
      tellListener { it.errorInPanel(instanceId, throwable) }
    } finally {
      // Compose throws the error itself when a panel has no exception handler. Throwing it here, whatever the listener did, leaves the
      // handling of the error as it is. That includes a cancellation of the listener, which must not hide the panel's error.
      throw throwable
    }
  }

  /** Reports that the panel no longer updates. The cause is the last error that left the panel, unless that was too long ago. */
  fun panelDied() {
    // Takes the error and forgets it in one step, so that an error that leaves the panel at the same moment is not lost in between.
    val cause = lastError.getAndSet(null)?.takeIf { nanoTime() - it.nanoTime <= MAX_CAUSE_AGE_NANOS }?.error
    tellListener { it.panelDied(instanceId, cause) }
  }

  private inline fun tellListener(tell: (ComposePanelFailureListener) -> Unit) {
    val listener = composePanelFailures.listener ?: return
    try {
      tell(listener)
    } catch (t: Throwable) {
      // A cancellation is not a failure of the listener. It goes on to the code that is being cancelled.
      if (t is CancellationException) throw t
      // Whatever else goes wrong in the listener must not replace the panel's own error, or stop the code that noticed the failure.
      // Another control-flow exception ends here without a trace: it must not be logged, and the code that noticed the failure has no
      // use for it.
      if (t !is ControlFlowException) thisLogger().warn("Could not report a failure of Compose panel $instanceId", t)
    }
  }

  private companion object {
    /**
     * A panel that dies of an error does so right after the error. An older error is one that the panel survived, so it doesn't explain why
     * the panel died. The limit is generous because the death is noticed on the EDT, which can be busy.
     */
    val MAX_CAUSE_AGE_NANOS = TimeUnit.SECONDS.toNanos(10)
  }
}
