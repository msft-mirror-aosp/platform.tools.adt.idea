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

import com.android.emulation.control.incubating.ActiveCalls
import com.android.emulation.control.incubating.Call
import com.android.emulation.control.incubating.Call.CallState
import com.android.emulation.control.incubating.SmsMessage
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.tools.idea.io.grpc.Status
import com.android.tools.idea.io.grpc.StatusRuntimeException
import com.android.tools.idea.streaming.StreamingBundle.message
import com.android.tools.idea.streaming.core.EdtAnyModality
import com.android.tools.idea.streaming.emulator.EmulatorController
import com.android.utils.throwIfCancellation
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.rows
import com.intellij.ui.layout.ValidationInfoBuilder
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import java.awt.Component
import java.awt.Dimension
import java.awt.Insets
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JTextField
import javax.swing.border.LineBorder
import javax.swing.event.DocumentEvent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.NonNls

/** Dialog for simulating incoming phone calls and SMS messages on the emulator, similar to the Phone page in extended controls. */
internal class PhoneDialog(emulator: EmulatorController) :
  AbstractExtendedControlsDialog(emulator, message("phone.dialog.title", emulator.emulatorId.avdName), ::PhoneDialog) {

  private var activeCall: Call = Call.getDefaultInstance()
  private var callGeneration: Int = 0
  private var callsInitialized: Boolean = false
  private var callOperationInProgress: Boolean = false
  private val numberComboBoxModel = DefaultComboBoxModel(getInitialPhoneNumbers())

  private lateinit var numberComboBox: Cell<ComboBox<String>>
  private lateinit var holdCallButton: Cell<JButton>
  private lateinit var callButton: Cell<JButton>
  private lateinit var smsMessageArea: Cell<JBTextArea>
  private lateinit var sendSmsButton: Cell<JButton>

  private val isSmsSupported: Boolean
    get() = emulator.emulatorConfig.deviceType != DeviceType.AUTOMOTIVE

  private val currentPhoneNumberText: String
    get() {
      if (!::numberComboBox.isInitialized) return numberComboBoxModel.selectedItem as? String ?: DEFAULT_PHONE_NUMBERS[0]
      return getComboBoxText(numberComboBox.component)
    }

  init {
    val phoneEventsJob = coroutineScope.launch {
      try {
        emulator.callWithRetry {
          kotlinx.coroutines.coroutineScope {
            var pendingCalls: ActiveCalls? = null
            val streamJob =
              launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                  receivePhoneEvents().collect { event ->
                    if (event.hasActive()) {
                      withContext(Dispatchers.EdtAnyModality) {
                        if (callsInitialized) {
                          applyActiveCalls(event.active)
                        } else {
                          pendingCalls = event.active
                        }
                      }
                    }
                  }
                } catch (e: EmulatorController.RetryException) {
                  throw e
                } catch (t: Throwable) {
                  t.throwIfCancellation()
                  // Error is already logged by EmulatorController.
                }
              }

            val (generationBefore, operationInProgressBefore) =
              withContext(Dispatchers.EdtAnyModality) { callGeneration to callOperationInProgress }
            val activeCalls = listCalls()
            withContext(Dispatchers.EdtAnyModality) {
              val isInitialLoad = !callsInitialized
              callsInitialized = true
              if (!operationInProgressBefore && !callOperationInProgress && callGeneration == generationBefore) {
                if (isInitialLoad && activeCall.state == CallState.CALL_STATE_UNSPECIFIED && activeCalls.callsCount > 0) {
                  activeCall = normalizeCall(activeCalls.getCalls(0))
                  callGeneration++
                } else if (activeCall.state != CallState.CALL_STATE_UNSPECIFIED) {
                  applyActiveCalls(activeCalls)
                }
              }
              pendingCalls?.let {
                pendingCalls = null
                applyActiveCalls(it)
              }
              updateUiFromState()
            }
            streamJob.join()
          }
        }
      } catch (e: Exception) {
        e.throwIfCancellation()
        withContext(Dispatchers.EdtAnyModality) {
          showError(e)
        }
      }
    }
    onDispose { phoneEventsJob.cancel() }
  }

  private fun applyActiveCalls(activeCalls: ActiveCalls) {
    if (activeCall.state == CallState.CALL_STATE_UNSPECIFIED) return
    val updatedCall = activeCalls.callsList.find { it.number == activeCall.number }
    val newCall =
      when {
        updatedCall == null -> Call.getDefaultInstance()
        updatedCall.state == CallState.CALL_STATE_UNSPECIFIED -> activeCall
        else -> normalizeCall(updatedCall)
      }
    if (newCall.state != activeCall.state) {
      activeCall = newCall
      callGeneration++
      if (newCall.state == CallState.CALL_STATE_UNSPECIFIED) {
        clearError()
      }
      updateUiFromState()
    }
  }

  private fun normalizeCall(call: Call): Call {
    // Workaround for b/594381519: classic QEMU never transitions incoming calls to CALL_STATE_ACTIVE when answered.
    // TODO: Remove this workaround together with PhoneDialogTest.testClassicQemuWorkaroundForB594381519 when b/594381519 is fixed.
    return if (emulator.emulatorId.isClassicQemu && call.state == CallState.CALL_STATE_INCOMING) {
      call.toBuilder().setState(CallState.CALL_STATE_ACTIVE).build()
    } else {
      call
    }
  }

  /** Creates contents of the dialog. */
  override fun createPanel(): DialogPanel {
    val inputChangeListener =
      object : DocumentAdapter() {
        override fun textChanged(e: DocumentEvent) {
          if (callsInitialized) {
            clearError()
            updateUiFromState()
          }
        }
      }

    return panel {
      row {
          val label = message("phone.dialog.label.from")
          numberComboBox =
            comboBox(numberComboBoxModel)
              .label(label, LabelPosition.TOP)
              .accessibleName(label.removeSuffix(":"))
              .align(AlignX.FILL)
              .validationOnInput { validatePhoneNumber(it) }
              .applyToComponent {
                name = "numberComboBox"
                isEditable = true
                selectedItem = numberComboBoxModel.getElementAt(0)
                setMinimumAndPreferredWidth(JBUIScale.scale(FIELD_WIDTH))
                addActionListener {
                  if (callsInitialized) {
                    clearError()
                    updateUiFromState()
                  }
                }
                (editor.editorComponent as? JTextField)?.document?.addDocumentListener(inputChangeListener)
              }
        }
        .layout(RowLayout.PARENT_GRID)

      row {
          holdCallButton =
            cell(EqualWidthButton(message("phone.dialog.button.hold.call"))).align(AlignX.FILL).resizableColumn().applyToComponent {
              name = "holdCallButton"
              isEnabled = false
              addActionListener { toggleHoldCall() }
            }

          callButton =
            cell(EqualWidthButton(message("phone.dialog.button.call.device"))).align(AlignX.FILL).resizableColumn().applyToComponent {
              name = "callButton"
              addActionListener { startOrEndCall() }
            }
        }
        .layout(RowLayout.PARENT_GRID)

      row {
          val label = message("phone.dialog.label.sms.message")
          smsMessageArea =
            textArea()
              .label(label, LabelPosition.TOP)
              .accessibleName(label.removeSuffix(":"))
              .rows(5)
              .align(Align.FILL)
              .validationOnInput { validateSmsMessage(it) }
              .applyToComponent {
                name = "smsMessageArea"
                text = DEFAULT_SMS_MESSAGE
                lineWrap = true
                wrapStyleWord = true
                val smsAllowed = callsInitialized && isSmsSupported
                isEditable = smsAllowed
                isEnabled = smsAllowed
                background = JBTextField().background
                border = TextAreaBorder()
                document.addDocumentListener(inputChangeListener)
              }
        }
        .layout(RowLayout.PARENT_GRID)
        .resizableRow()

      row {
          placeholder().resizableColumn()

          sendSmsButton =
            cell(EqualWidthButton(message("phone.dialog.button.send.message"))).align(AlignX.FILL).resizableColumn().applyToComponent {
              name = "sendSmsButton"
              isEnabled = callsInitialized && isSmsSupported
              addActionListener { sendSms() }
            }
        }
        .layout(RowLayout.PARENT_GRID)
    }
      .apply { updateUiFromState() }
  }

  private fun ValidationInfoBuilder.validatePhoneNumber(comboBox: ComboBox<String>): ValidationInfo? {
    if (!comboBox.isEnabled) return null
    val rawNumber = getComboBoxText(comboBox).trim()
    // The field is shared by calls and SMS messages. It is flagged only when its contents cannot be used for either of them.
    // A value that is valid only as an SMS sender disables the Call Device button, which then explains why in its tooltip.
    return when {
      !isSmsSupported -> if (isValidCallNumber(rawNumber)) null else error(message("phone.dialog.error.invalid.number"))
      isValidSmsSender(rawNumber) -> null
      else -> error(message("phone.dialog.error.invalid.sender"))
    }
  }

  private fun ValidationInfoBuilder.validateSmsMessage(textArea: JBTextArea): ValidationInfo? {
    if (!textArea.isEditable) return null
    val text = textArea.text
    return when {
      text.isEmpty() -> error(message("phone.dialog.error.empty.message"))
      text.toByteArray(Charsets.UTF_8).size > MAX_SMS_MSG_SIZE -> error(message("phone.dialog.error.message.too.long", MAX_SMS_MSG_SIZE))
      else -> null
    }
  }

  private fun startOrEndCall() {
    if (callOperationInProgress) return
    clearError()
    if (activeCall.state == CallState.CALL_STATE_UNSPECIFIED) {
      val rawNumber = currentPhoneNumberText.trim()
      if (!isValidCallNumber(rawNumber)) {
        showError(message("phone.dialog.error.invalid.number"))
        return
      }
      recordRecentNumber(rawNumber)
      val cleanNumber = cleanPhoneNumber(rawNumber)
      val call = Call.newBuilder().setNumber(cleanNumber).build()
      launchCallOperation({ it.createCall(call) }) { createdCall ->
        val state = createdCall.state.takeUnless { it == CallState.CALL_STATE_UNSPECIFIED } ?: CallState.CALL_STATE_ACTIVE
        activeCall = normalizeCall(createdCall.toBuilder().setNumber(createdCall.number.ifEmpty { cleanNumber }).setState(state).build())
      }
    } else {
      endCall()
    }
  }

  private fun endCall() {
    val callToEnd = activeCall
    launchCallOperation(
      action = {
        try {
          it.deleteCall(callToEnd)
        } catch (e: StatusRuntimeException) {
          // The call may have already been ended on the device before the PhoneEvent arrived.
          if (e.status.code != Status.Code.NOT_FOUND) throw e
        }
      },
      ignoreStaleResult = false,
    ) {
      activeCall = Call.getDefaultInstance()
    }
  }

  private fun toggleHoldCall() {
    if (callOperationInProgress) return
    clearError()
    val newState =
      when (activeCall.state) {
        CallState.CALL_STATE_ACTIVE -> CallState.CALL_STATE_HELD
        CallState.CALL_STATE_HELD -> CallState.CALL_STATE_ACTIVE
        else -> return
      }
    val updatedRequest = activeCall.toBuilder().setState(newState).build()
    launchCallOperation({
      try {
        it.updateCall(updatedRequest)
        updatedRequest
      } catch (e: StatusRuntimeException) {
        // The call may have already been ended on the device before the PhoneEvent arrived.
        if (e.status.code != Status.Code.NOT_FOUND) throw e
        Call.getDefaultInstance()
      }
    }) { resultingCall ->
      activeCall = resultingCall
    }
  }

  private fun <T> launchCallOperation(
    action: suspend (EmulatorController) -> T,
    ignoreStaleResult: Boolean = true,
    onSuccess: (T) -> Unit,
  ) {
    if (callOperationInProgress) return
    val generation = ++callGeneration
    callOperationInProgress = true
    updateUiFromState()
    launchGrpcCall(
      action,
      onFinally = {
        callOperationInProgress = false
        updateUiFromState()
      },
    ) { result ->
      if (!ignoreStaleResult || callGeneration == generation) {
        onSuccess(result)
      }
    }
  }

  private fun sendSms() {
    clearError()
    val rawNumber = currentPhoneNumberText.trim()
    if (!isValidSmsSender(rawNumber)) {
      showError(message("phone.dialog.error.invalid.sender"))
      return
    }
    val messageText = if (::smsMessageArea.isInitialized) smsMessageArea.component.text else ""
    if (messageText.isEmpty()) {
      showError(message("phone.dialog.error.empty.message"))
      return
    }
    if (messageText.toByteArray(Charsets.UTF_8).size > MAX_SMS_MSG_SIZE) {
      showError(message("phone.dialog.error.message.too.long", MAX_SMS_MSG_SIZE))
      return
    }

    recordRecentNumber(rawNumber)
    val cleanNumber = cleanPhoneNumber(rawNumber)
    val sms = SmsMessage.newBuilder().setNumber(cleanNumber).setText(messageText).build()
    launchGrpcCall({ it.receiveSms(sms) })
  }

  private fun recordRecentNumber(number: String) {
    val existingIndex = numberComboBoxModel.getIndexOf(number)
    if (existingIndex != 0) {
      if (existingIndex > 0) {
        numberComboBoxModel.removeElementAt(existingIndex)
      }
      numberComboBoxModel.insertElementAt(number, 0)
      while (numberComboBoxModel.size > MAX_RECENT_NUMBERS) {
        numberComboBoxModel.removeElementAt(numberComboBoxModel.size - 1)
      }
    }
    numberComboBoxModel.selectedItem = number
    if (::numberComboBox.isInitialized) {
      numberComboBox.component.editor.item = number
    }
    val numbers = List(numberComboBoxModel.size) { numberComboBoxModel.getElementAt(it) }
    PropertiesComponent.getInstance().setList(RECENT_NUMBERS_PROPERTY, numbers)
  }

  private fun updateUiFromState() {
    val state = activeCall.state
    val numberText = currentPhoneNumberText.trim()
    val isCallNumberValid = isValidCallNumber(numberText)
    val isSmsSenderValid = isValidSmsSender(numberText)
    val callControlsEnabled = callsInitialized && !callOperationInProgress
    if (::numberComboBox.isInitialized) {
      val numberComponent = numberComboBox.component
      numberComponent.isEnabled = callControlsEnabled && state == CallState.CALL_STATE_UNSPECIFIED
      if (state != CallState.CALL_STATE_UNSPECIFIED && activeCall.number.isNotEmpty() && currentPhoneNumberText.isEmpty()) {
        numberComponent.selectedItem = activeCall.number
      }
    }
    if (::holdCallButton.isInitialized) {
      holdCallButton.component.isEnabled =
        callControlsEnabled && (state == CallState.CALL_STATE_ACTIVE || state == CallState.CALL_STATE_HELD)
      holdCallButton.component.text =
        if (state == CallState.CALL_STATE_HELD) {
          message("phone.dialog.button.resume.call")
        } else {
          message("phone.dialog.button.hold.call")
        }
    }
    if (::callButton.isInitialized) {
      callButton.component.isEnabled = callControlsEnabled && (state != CallState.CALL_STATE_UNSPECIFIED || isCallNumberValid)
      callButton.component.toolTipText =
        if (state == CallState.CALL_STATE_UNSPECIFIED && !isCallNumberValid && isSmsSenderValid && isSmsSupported) {
          message("phone.dialog.tooltip.call.requires.number")
        } else {
          null
        }
      callButton.component.text =
        if (state == CallState.CALL_STATE_UNSPECIFIED) {
          message("phone.dialog.button.call.device")
        } else {
          message("phone.dialog.button.end.call")
        }
    }
    if (::sendSmsButton.isInitialized && ::smsMessageArea.isInitialized) {
      val smsAllowed = callsInitialized && isSmsSupported
      smsMessageArea.component.isEditable = smsAllowed
      smsMessageArea.component.isEnabled = smsAllowed
      val messageText = smsMessageArea.component.text
      val isMessageValid = messageText.isNotEmpty() && messageText.toByteArray(Charsets.UTF_8).size <= MAX_SMS_MSG_SIZE
      sendSmsButton.component.isEnabled = smsAllowed && isSmsSenderValid && isMessageValid
    }
  }

  private class TextAreaBorder : LineBorder(JBColor.border(), 1) {
    override fun getBorderInsets(c: Component, insets: Insets): Insets {
      val left = JBUI.scale(6)
      val top = JBUI.scale(3)
      insets.set(top, left, top, left)
      return insets
    }
  }

  private class EqualWidthButton(text: String) : JButton(text) {
    override fun getPreferredSize(): Dimension {
      val size = super.getPreferredSize()
      return Dimension(JBUIScale.scale(BUTTON_WIDTH).coerceAtLeast(size.width), size.height)
    }

    override fun getMinimumSize(): Dimension = preferredSize
  }

  companion object {
    @NonNls internal const val RECENT_NUMBERS_PROPERTY = "com.android.tools.idea.streaming.phone.dialog.recent.numbers"
    private const val MAX_RECENT_NUMBERS = 8
    private const val FIELD_WIDTH = 280
    private const val BUTTON_WIDTH = 132
    internal const val MAX_SMS_MSG_SIZE = 1024
    private const val MAX_DIGITS = 16
    private const val MAX_DIGITAL_LENGTH = 31
    private const val MAX_ALPHANUMERIC_LENGTH = 11
    private const val ACCEPTABLE_NON_DIGITS = "-.()/ +"
    /** Non-alphanumeric characters that the emulator is able to encode in an alphanumeric SMS sender address. */
    private const val SENDER_ID_SPECIAL_CHARS = "@_ !\"#%&'()*+,-./:;<=>?"
    private val NON_DIGIT_OR_PLUS_REGEX = Regex("[^+0-9]")

    @NonNls private val DEFAULT_PHONE_NUMBERS = arrayOf("(650) 555-1212", "+1 650 555-6789")
    @NonNls private const val DEFAULT_SMS_MESSAGE = "Android is always a sweet treat!"

    private fun getInitialPhoneNumbers(): Array<String> {
      val savedNumbers = PropertiesComponent.getInstance().getList(RECENT_NUMBERS_PROPERTY)
      return if (savedNumbers.isNullOrEmpty()) DEFAULT_PHONE_NUMBERS.clone() else savedNumbers.take(MAX_RECENT_NUMBERS).toTypedArray()
    }

    private fun getComboBoxText(comboBox: ComboBox<String>): String {
      return (comboBox.editor.editorComponent as? JTextField)?.text
        ?: (comboBox.editor.item as? String)
        ?: (comboBox.selectedItem as? String)
        ?: ""
    }

    /**
     * Checks if the given string can be used as the number of an incoming call. A caller is always identified by a telephone number: up to
     * [MAX_DIGITS] digits, optionally preceded by '+' and interspersed with formatting punctuation.
     */
    internal fun isValidCallNumber(input: String): Boolean = isValidDigitalNumber(input)

    /**
     * Checks if the given string can be used as the sender of an incoming SMS message. Unlike a caller, the sender of an SMS message may be
     * identified either by a telephone number or by an alphanumeric sender ID, e.g. "Google".
     */
    internal fun isValidSmsSender(input: String): Boolean = isValidDigitalNumber(input) || isValidAlphanumericSenderId(input)

    private fun isValidDigitalNumber(input: String): Boolean {
      if (input.isEmpty() || input.length > MAX_DIGITAL_LENGTH) {
        return false
      }
      var numDigits = 0
      for (i in input.indices) {
        when (input[i]) {
          in '0'..'9' -> {
            numDigits++
            if (numDigits > MAX_DIGITS) {
              return false
            }
          }

          '+' if i != 0 -> return false
          !in ACCEPTABLE_NON_DIGITS -> return false
        }
      }
      return numDigits > 0
    }

    /**
     * An alphanumeric sender ID is a name consisting of up to [MAX_ALPHANUMERIC_LENGTH] characters supported by the emulator. It has to
     * contain at least one letter, otherwise it is either a malformed telephone number or a meaningless string of punctuation.
     */
    private fun isValidAlphanumericSenderId(input: String): Boolean =
      input.length <= MAX_ALPHANUMERIC_LENGTH && input.any { isAsciiLetter(it) } && input.all { isSenderIdChar(it) }

    private fun isAsciiLetter(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z'

    private fun isSenderIdChar(c: Char): Boolean = isAsciiLetter(c) || c in '0'..'9' || c in SENDER_ID_SPECIAL_CHARS

    /** Strips formatting punctuation from digital phone numbers while preserving alphanumeric sender IDs. */
    internal fun cleanPhoneNumber(input: String): String =
      if (isValidDigitalNumber(input)) input.replace(NON_DIGIT_OR_PLUS_REGEX, "") else input
  }
}
