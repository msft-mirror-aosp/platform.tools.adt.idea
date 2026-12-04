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
package com.android.tools.idea.streaming.emulator.dialogs

import com.android.tools.idea.concurrency.createCoroutineScope
import com.android.tools.idea.streaming.core.CloseDialogAction
import com.android.tools.idea.streaming.core.EdtAnyModality
import com.android.tools.idea.streaming.core.formatErrorMessage
import com.android.tools.idea.streaming.emulator.EmulatorController
import com.android.utils.throwIfCancellation
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.DialogWrapper.IdeModalityType
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.DimensionService
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.EnumComboBoxModel
import com.intellij.ui.components.DialogManager
import com.intellij.ui.components.dialog
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.scale.JBUIScale
import java.awt.Component
import java.awt.event.ItemEvent
import javax.swing.JTextField
import kotlin.reflect.KMutableProperty0
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.TestOnly

/** Base class for emulator extended controls dialogs. */
internal abstract class AbstractExtendedControlsDialog(
  protected val emulator: EmulatorController,
  private val title: @NlsContexts.DialogTitle String,
  private val dialogCreator: (EmulatorController) -> AbstractExtendedControlsDialog,
) {
  protected val coroutineScope: CoroutineScope = emulator.createCoroutineScope()

  protected var stateModified: Boolean = false
  protected var isUpdatingUi: Boolean = false
    private set

  private val uiUpdaters = mutableListOf<() -> Unit>()
  private val disposeCallbacks = mutableListOf<() -> Unit>()

  /** An invisible text field used to trigger clearing of the error messages. See the [clearError] function. */
  private val validationText = JTextField()
  private var pendingErrorMessage: @Nls String? = null
  @get:TestOnly
  internal val errorMessage: String?
    get() = pendingErrorMessage ?: validationText.text.ifEmpty { null }

  var dialogWrapper: DialogWrapper? = null
    private set

  var project: Project? = null
    private set

  var parent: Component? = null
    private set

  protected open val resizable: Boolean
    get() = true

  protected open val dimensionServiceKey: String
    get() = "#${this::class.qualifiedName}"

  /** Creates contents of the dialog. */
  protected abstract fun createPanel(): DialogPanel

  /** Updates registered UI components and executes [block] while suppressing change listeners that check [isUpdatingUi]. */
  protected fun updateUi(block: () -> Unit = {}) {
    isUpdatingUi = true
    try {
      for (updater in uiUpdaters) {
        updater()
      }
      block()
    } finally {
      isUpdatingUi = false
    }
  }

  /** Registers an action to be executed when the dialog is disposed. */
  protected fun onDispose(callback: () -> Unit) {
    disposeCallbacks.add(callback)
  }

  /**
   * Starts a coroutine that loads the initial state from the emulator using [getState] and applies it on the EDT via [onStateLoaded]
   * (unless [stateModified] is already true), then forwards subsequent state updates sent to the returned [SendChannel] to the emulator
   * using [setState]. Non-cancellation exceptions from [getState] or [setState] are reported using [showError].
   */
  protected fun <S> createStateChannel(
    getState: suspend (EmulatorController) -> S,
    onStateLoaded: (S) -> Unit,
    setState: suspend (EmulatorController, S) -> Unit,
  ): SendChannel<S> {
    val channel = Channel<S>(Channel.CONFLATED)
    val initialStateJob = coroutineScope.launch {
      try {
        val state = emulator.callWithRetry(getState)
        withContext(Dispatchers.EdtAnyModality) {
          if (!stateModified) {
            onStateLoaded(state)
          }
        }
      } catch (e: Exception) {
        e.throwIfCancellation()
        withContext(Dispatchers.EdtAnyModality) {
          showError(e)
        }
      }
    }
    onDispose {
      initialStateJob.cancel()
      channel.close()
    }
    coroutineScope.launch {
      initialStateJob.join()
      for (state in channel) {
        try {
          emulator.callWithRetry { setState(this, state) }
        } catch (e: Exception) {
          e.throwIfCancellation()
          withContext(Dispatchers.EdtAnyModality) {
            showError(e)
          }
        }
      }
    }
    return channel
  }

  /**
   * Launches a coroutine that executes [action] and invokes [onSuccess] on the EDT with the result. If [action] throws a non-cancellation
   * exception, its message is displayed using [showError]. [onFinally], if provided, is invoked on the EDT after [onSuccess] or [showError]
   * when the call finishes without cancellation.
   */
  protected fun <T> launchGrpcCall(
    action: suspend (EmulatorController) -> T,
    onFinally: () -> Unit = {},
    onSuccess: (T) -> Unit = {},
  ) {
    coroutineScope.launch {
      try {
        val result = emulator.callWithRetry(action)
        withContext(Dispatchers.EdtAnyModality) {
          try {
            onSuccess(result)
          } finally {
            onFinally()
          }
        }
      } catch (e: Exception) {
        e.throwIfCancellation()
        withContext(Dispatchers.EdtAnyModality) {
          try {
            showError(e)
          } finally {
            onFinally()
          }
        }
      }
    }
  }

  /** Creates a combo box bound to an enum [property] that automatically updates the property on selection and refreshes on [updateUi]. */
  protected inline fun <reified T : Enum<T>> Row.enumComboBox(
    label: @NlsContexts.Label String,
    property: KMutableProperty0<T>,
    width: Int,
    crossinline enabled: () -> Boolean = { true },
    crossinline displayText: (T) -> String = { it.toString() },
  ): Cell<ComboBox<T>> {
    return comboBox(EnumComboBoxModel(T::class.java), renderer = textListCellRenderer { it?.let(displayText) ?: "" })
      .label(label, LabelPosition.TOP)
      .align(AlignX.FILL)
      .applyToComponent {
        name = "${property.name}ComboBox"
        selectedItem = property.get()
        isEnabled = enabled()
        setMinimumAndPreferredWidth(JBUIScale.scale(width))
        addItemListener {
          if (!isUpdatingUi && enabled() && it.stateChange == ItemEvent.SELECTED) {
            (it.item as? T)?.let { value -> property.set(value) }
          }
        }
        registerUiUpdater {
          isEnabled = enabled()
          val value = property.get()
          if (selectedItem != value) {
            selectedItem = value
          }
        }
      }
  }

  @PublishedApi
  internal fun registerUiUpdater(updater: () -> Unit) {
    uiUpdaters.add(updater)
  }

  /** Shows a red error message at the bottom of the dialog for [throwable]. */
  protected fun showError(throwable: Throwable) {
    showError(formatErrorMessage(throwable))
  }

  /** Shows a red error message at the bottom of the dialog. */
  protected fun showError(@Nls message: String) {
    val manager = dialogWrapper as? DialogManager
    if (manager != null) {
      pendingErrorMessage = null
      manager.performAction {
        validationText.text = message
        listOf(ValidationInfo(message), ValidationInfo(message, validationText))
      }
    } else {
      pendingErrorMessage = message
    }
  }

  /** Clears the error message at the bottom of the dialog. */
  protected fun clearError() {
    pendingErrorMessage = null
    validationText.text = ""
  }

  /** Creates the dialog wrapper. */
  open fun createWrapper(project: Project? = null, parent: Component? = null): DialogWrapper {
    openDialogs[emulator]?.takeIf { it !== this }?.close()
    this.project = project
    this.parent = parent
    uiUpdaters.clear()
    val dialogPanel = createPanel()
    return dialog(
        title = title,
        resizable = resizable,
        panel = dialogPanel,
        project = project,
        parent = parent,
        modality = IdeModalityType.MODELESS,
        createActions = { listOf(CloseDialogAction(dialogPanel)) },
      )
      .apply {
        isModal = false
        dialogWrapper = this
        openDialogs[emulator] = this@AbstractExtendedControlsDialog
        pendingErrorMessage?.let { showError(it) }

        setInitialLocationCallback {
          val dimensionService = DimensionService.getInstance()
          if (resizable) {
            val savedSize = dimensionService.getSize(dimensionServiceKey, project)
            if (savedSize != null) {
              setSize(savedSize.width, savedSize.height)
            }
          }
          return@setInitialLocationCallback dimensionService.getLocation(dimensionServiceKey, project)
        }

        Disposer.register(disposable) {
          openDialogs.remove(emulator, this@AbstractExtendedControlsDialog)
          dialogWrapper = null
          pendingErrorMessage = null
          for (callback in disposeCallbacks.asReversed()) {
            callback()
          }
          val dimensionService = DimensionService.getInstance()
          dimensionService.setLocation(dimensionServiceKey, location, project)
          if (resizable) {
            dimensionService.setSize(dimensionServiceKey, size, project)
          }
        }
      }
  }

  /** Creates and shows the dialog. */
  fun show(project: Project? = null, parent: Component? = null): DialogWrapper = createWrapper(project, parent).apply { show() }

  /** Closes the dialog if it is currently open. */
  fun close() {
    dialogWrapper?.close(DialogWrapper.CLOSE_EXIT_CODE)
  }

  /** Returns a callback that creates and shows a fresh copy of this dialog without retaining a reference to this instance. */
  fun createRestorer(): () -> Unit {
    val creator = dialogCreator
    val emulator = this.emulator
    val project = this.project
    return { creator(emulator).show(project) }
  }

  companion object {
    private val openDialogs = mutableMapOf<EmulatorController, AbstractExtendedControlsDialog>()

    /** Returns the currently open extended controls dialog for [emulator], or null if none is open. */
    fun findOpenDialog(emulator: EmulatorController): AbstractExtendedControlsDialog? = openDialogs[emulator]

    /**
     * Shows an extended controls dialog of type [T] for [emulator]. If a dialog of the same type and [project] is already open for
     * [emulator], brings it to the front instead of creating a new one; otherwise closes any other open extended controls dialog for
     * [emulator] and opens a new one created by [dialogCreator].
     */
    internal inline fun <reified T : AbstractExtendedControlsDialog> showDialog(
      emulator: EmulatorController,
      project: Project? = null,
      parent: Component? = null,
      dialogCreator: (EmulatorController) -> T,
    ): DialogWrapper {
      val existingDialog = findOpenDialog(emulator)
      if (existingDialog is T && existingDialog.project == project) {
        val existingWrapper = existingDialog.dialogWrapper
        if (existingWrapper != null && existingWrapper.isShowing) {
          existingWrapper.toFront()
          return existingWrapper
        }
      }
      existingDialog?.close()
      return dialogCreator(emulator).show(project, parent)
    }

    /** Executes [action], automatically retrying if the gRPC channel was recreated while the call was in flight. */
    suspend fun <T> EmulatorController.callWithRetry(action: suspend EmulatorController.() -> T): T {
      while (true) {
        try {
          return action()
        } catch (_: EmulatorController.RetryException) {
          currentCoroutineContext().ensureActive()
        }
      }
    }
  }
}
