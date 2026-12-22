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

import com.android.emulation.control.incubating.Call
import com.android.emulation.control.incubating.ModemGrpc
import com.android.testutils.waitForCondition
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.HeadlessDialogRule
import com.android.tools.adtui.swing.PortableUiFontRule
import com.android.tools.idea.io.grpc.Status
import com.android.tools.idea.streaming.core.ClipboardSynchronizationDisablementRule
import com.android.tools.idea.streaming.emulator.EmulatorController
import com.android.tools.idea.streaming.emulator.FakeEmulator
import com.android.tools.idea.streaming.emulator.FakeEmulatorRule
import com.android.tools.idea.streaming.emulator.RunningEmulatorCatalog
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.ui.ComboBox
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.ui.components.JBTextArea
import java.nio.file.Path
import javax.swing.JButton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Tests for [PhoneDialog]. */
@RunsInEdt
class PhoneDialogTest {

  private val projectRule = ProjectRule()
  private val emulatorRule = FakeEmulatorRule()
  @get:Rule
  val ruleChain =
    RuleChain(
      projectRule,
      ClipboardSynchronizationDisablementRule(),
      emulatorRule,
      EdtRule(),
      PortableUiFontRule(),
      HeadlessDialogRule(),
    )

  private lateinit var fakeEmulator: FakeEmulator
  private lateinit var emulatorController: EmulatorController

  @Before
  fun setUp() {
    // The recent numbers are stored as a list, which is not cleared by PropertiesComponent.unsetValue.
    PropertiesComponent.getInstance().setList(PhoneDialog.RECENT_NUMBERS_PROPERTY, null)
    createAndStartEmulator { FakeEmulator.createPhoneAvd(it) }
  }

  @Test
  fun testInitialState() {
    fakeEmulator.pauseGrpc()
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }
    val smsMessageArea = ui.getComponent<JBTextArea> { it.name == "smsMessageArea" }
    val sendSmsButton = ui.getComponent<JButton> { it.name == "sendSmsButton" }

    assertThat(numberBox.isEnabled).isFalse()
    assertThat(holdCallButton.isEnabled).isFalse()
    assertThat(callButton.isEnabled).isFalse()
    assertThat(smsMessageArea.isEditable).isFalse()
    assertThat(smsMessageArea.isEnabled).isFalse()
    assertThat(sendSmsButton.isEnabled).isFalse()

    fakeEmulator.resumeGrpc()
    waitForCondition(5.seconds) { numberBox.isEnabled && callButton.isEnabled && sendSmsButton.isEnabled }

    assertThat(numberBox.isEditable).isTrue()
    assertThat(numberBox.selectedItem).isEqualTo("(650) 555-1212")
    assertThat(holdCallButton.isEnabled).isFalse()
    assertThat(holdCallButton.text).isEqualTo("Hold Call")
    assertThat(callButton.text).isEqualTo("Call Device")
    assertThat(smsMessageArea.text).isEqualTo("Android is always a sweet treat!")
    assertThat(smsMessageArea.isEditable).isTrue()
    assertThat(smsMessageArea.isEnabled).isTrue()
    assertThat(sendSmsButton.isEnabled).isTrue()
    assertThat(sendSmsButton.text).isEqualTo("Send Message")
    assertThat(callButton.width).isGreaterThan(0)
    assertThat(callButton.width).isEqualTo(holdCallButton.width)
    assertThat(sendSmsButton.width).isEqualTo(callButton.width)
    assertThat(numberBox.width).isGreaterThan(callButton.width)
    assertThat(smsMessageArea.width).isGreaterThan(callButton.width)

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testInitialStateWithExistingActiveCall() {
    fakeEmulator.setActiveCalls(
      listOf(
        Call.newBuilder()
          .setNumber("6505559999")
          .setDirection(Call.CallDirection.CALL_DIRECTION_INBOUND)
          .setState(Call.CallState.CALL_STATE_HELD)
          .build()
      )
    )

    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) {
      !numberBox.isEnabled && holdCallButton.isEnabled && holdCallButton.text == "Resume Call" && callButton.text == "End Call"
    }

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testInitialStateWithExistingIncomingCall() {
    fakeEmulator.setActiveCalls(
      listOf(
        Call.newBuilder()
          .setNumber("6505559999")
          .setDirection(Call.CallDirection.CALL_DIRECTION_INBOUND)
          .setState(Call.CallState.CALL_STATE_INCOMING)
          .build()
      )
    )

    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) {
      !numberBox.isEnabled && callButton.isEnabled && callButton.text == "End Call" && fakeEmulator.hasPhoneEventStream
    }
    assertThat(holdCallButton.isEnabled).isFalse()
    assertThat(holdCallButton.text).isEqualTo("Hold Call")

    // Answering the call on the device enables the Hold Call button.
    fakeEmulator.updateCallStateOnDevice("6505559999", Call.CallState.CALL_STATE_ACTIVE)
    waitForCondition(5.seconds) { holdCallButton.isEnabled && holdCallButton.text == "Hold Call" }

    // Putting the call on hold on the device updates the button text to Resume Call.
    fakeEmulator.updateCallStateOnDevice("6505559999", Call.CallState.CALL_STATE_HELD)
    waitForCondition(5.seconds) { holdCallButton.isEnabled && holdCallButton.text == "Resume Call" }

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testCallHoldResumeAndEnd() {
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) { callButton.isEnabled && fakeEmulator.hasPhoneEventStream }
    numberBox.editor.item = "+1 (650) 555-6789"
    ui.clickOn(callButton)

    // Hold Call remains disabled while the incoming call is ringing.
    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.size == 1 &&
        fakeEmulator.activeCalls[0].number == "+16505556789" &&
        !numberBox.isEnabled &&
        callButton.isEnabled &&
        callButton.text == "End Call"
    }
    assertThat(holdCallButton.isEnabled).isFalse()
    assertThat(holdCallButton.text).isEqualTo("Hold Call")

    // Answer the call on the device.
    fakeEmulator.updateCallStateOnDevice("+16505556789", Call.CallState.CALL_STATE_ACTIVE)
    waitForCondition(5.seconds) { holdCallButton.isEnabled && holdCallButton.text == "Hold Call" }

    // Hold the call.
    ui.clickOn(holdCallButton)

    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.singleOrNull()?.state == Call.CallState.CALL_STATE_HELD &&
        holdCallButton.isEnabled &&
        holdCallButton.text == "Resume Call"
    }

    // Resume the call.
    ui.clickOn(holdCallButton)

    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.singleOrNull()?.state == Call.CallState.CALL_STATE_ACTIVE &&
        holdCallButton.isEnabled &&
        holdCallButton.text == "Hold Call" &&
        callButton.isEnabled
    }

    // End the call.
    ui.clickOn(callButton)

    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.isEmpty() &&
        numberBox.isEnabled &&
        !holdCallButton.isEnabled &&
        holdCallButton.text == "Hold Call" &&
        callButton.isEnabled &&
        callButton.text == "Call Device"
    }

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testRemoteHangupUpdatesUi() {
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) { callButton.isEnabled && fakeEmulator.hasPhoneEventStream }
    ui.clickOn(callButton)

    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.size == 1 && callButton.isEnabled && callButton.text == "End Call"
    }
    assertThat(holdCallButton.isEnabled).isFalse()

    fakeEmulator.endAllCallsOnDevice()

    waitForCondition(5.seconds) {
      numberBox.isEnabled && !holdCallButton.isEnabled && callButton.text == "Call Device"
    }
    assertThat(fakeEmulator.grpcCallLog.none { it.methodName == ModemGrpc.getDeleteCallMethod().fullMethodName }).isTrue()
    assertThat(hasValidationError(ui, "Unable to find call")).isFalse()

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testEndCallWhenAlreadyEndedOnDevice() {
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) { callButton.isEnabled }
    ui.clickOn(callButton)

    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.size == 1 && callButton.isEnabled && callButton.text == "End Call"
    }
    assertThat(holdCallButton.isEnabled).isFalse()

    // Simulate the call ending on the device before the PhoneEvent arrives.
    fakeEmulator.setActiveCalls(emptyList())
    ui.clickOn(callButton)

    waitForCondition(5.seconds) {
      numberBox.isEnabled && !holdCallButton.isEnabled && callButton.text == "Call Device"
    }
    assertThat(fakeEmulator.grpcCallLog.any { it.methodName == ModemGrpc.getDeleteCallMethod().fullMethodName }).isTrue()
    assertThat(hasValidationError(ui, "Unable to find call")).isFalse()

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testHoldCallWhenAlreadyEndedOnDevice() {
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) { callButton.isEnabled && fakeEmulator.hasPhoneEventStream }
    ui.clickOn(callButton)

    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.size == 1 && callButton.isEnabled && callButton.text == "End Call"
    }
    fakeEmulator.updateCallStateOnDevice("6505551212", Call.CallState.CALL_STATE_ACTIVE)
    waitForCondition(5.seconds) { holdCallButton.isEnabled }

    // Simulate the call ending on the device before the PhoneEvent arrives.
    fakeEmulator.setActiveCalls(emptyList())
    ui.clickOn(holdCallButton)

    waitForCondition(5.seconds) {
      numberBox.isEnabled && !holdCallButton.isEnabled && callButton.text == "Call Device"
    }
    assertThat(fakeEmulator.grpcCallLog.any { it.methodName == ModemGrpc.getUpdateCallMethod().fullMethodName }).isTrue()
    assertThat(hasValidationError(ui, "Unable to find call")).isFalse()

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testDeleteCallInternalErrorShowsError() {
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) { callButton.isEnabled && fakeEmulator.hasPhoneEventStream }
    ui.clickOn(callButton)

    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.size == 1 && callButton.isEnabled && callButton.text == "End Call"
    }
    fakeEmulator.updateCallStateOnDevice("6505551212", Call.CallState.CALL_STATE_ACTIVE)
    waitForCondition(5.seconds) { holdCallButton.isEnabled }

    fakeEmulator.failGrpcCall(ModemGrpc.getDeleteCallMethod(), Status.INTERNAL.withDescription("deleteCall failed"))
    ui.clickOn(callButton)

    waitForCondition(5.seconds) { hasValidationError(ui, "deleteCall failed") }
    assertThat(numberBox.isEnabled).isFalse()
    assertThat(holdCallButton.isEnabled).isTrue()
    assertThat(callButton.isEnabled).isTrue()
    assertThat(callButton.text).isEqualTo("End Call")

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testCallControlsDisabledWhileCreateCallInFlight() {
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) { callButton.isEnabled }
    fakeEmulator.pauseGrpc()
    ui.clickOn(callButton)

    assertThat(numberBox.isEnabled).isFalse()
    assertThat(holdCallButton.isEnabled).isFalse()
    assertThat(callButton.isEnabled).isFalse()

    // Clicking again while createCall is in flight does not issue a duplicate RPC.
    ui.clickOn(callButton)

    fakeEmulator.resumeGrpc()
    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.size == 1 && callButton.isEnabled && callButton.text == "End Call"
    }
    assertThat(holdCallButton.isEnabled).isFalse()
    assertThat(fakeEmulator.grpcCallLog.count { it.methodName == ModemGrpc.getCreateCallMethod().fullMethodName }).isEqualTo(1)

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testSendSms() {
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val smsMessageArea = ui.getComponent<JBTextArea> { it.name == "smsMessageArea" }
    val sendSmsButton = ui.getComponent<JButton> { it.name == "sendSmsButton" }

    waitForCondition(5.seconds) { sendSmsButton.isEnabled }
    numberBox.editor.item = "(650) 555-1212"
    smsMessageArea.text = "Hello from Android Studio!"
    ui.clickOn(sendSmsButton)

    waitForCondition(5.seconds) { fakeEmulator.receivedSms.size == 1 }
    assertThat(fakeEmulator.receivedSms[0].number).isEqualTo("6505551212")
    assertThat(fakeEmulator.receivedSms[0].text).isEqualTo("Hello from Android Studio!")

    // Alphanumeric sender ID.
    numberBox.editor.item = "Android"
    smsMessageArea.text = "Verification code: 1234"
    ui.clickOn(sendSmsButton)

    waitForCondition(5.seconds) { fakeEmulator.receivedSms.size == 2 }
    assertThat(fakeEmulator.receivedSms[1].number).isEqualTo("Android")
    assertThat(fakeEmulator.receivedSms[1].text).isEqualTo("Verification code: 1234")

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testValidationErrors() {
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }
    val smsMessageArea = ui.getComponent<JBTextArea> { it.name == "smsMessageArea" }
    val sendSmsButton = ui.getComponent<JButton> { it.name == "sendSmsButton" }

    waitForCondition(5.seconds) { callButton.isEnabled }
    assertThat(sendSmsButton.isEnabled).isTrue()

    // Invalid phone number disables both Call Device and Send Message buttons.
    numberBox.editor.item = "123+456$%^"
    assertThat(callButton.isEnabled).isFalse()
    assertThat(sendSmsButton.isEnabled).isFalse()
    assertThat(callButton.toolTipText).isNull()

    // A string of punctuation is neither a phone number nor a sender ID.
    numberBox.editor.item = "@#!%&*"
    assertThat(callButton.isEnabled).isFalse()
    assertThat(sendSmsButton.isEnabled).isFalse()
    assertThat(callButton.toolTipText).isNull()

    // An alphanumeric sender ID is accepted for SMS messages but not for calls.
    numberBox.editor.item = "Android"
    assertThat(callButton.isEnabled).isFalse()
    assertThat(callButton.toolTipText).isEqualTo("A call requires a phone number. Sender IDs can be used only for SMS messages.")
    assertThat(sendSmsButton.isEnabled).isTrue()

    // Fix phone number and test empty SMS message disables Send Message button.
    numberBox.editor.item = "(650) 555-1212"
    assertThat(callButton.isEnabled).isTrue()
    assertThat(callButton.toolTipText).isNull()
    assertThat(sendSmsButton.isEnabled).isTrue()

    smsMessageArea.text = ""
    assertThat(callButton.isEnabled).isTrue()
    assertThat(sendSmsButton.isEnabled).isFalse()

    // Message exceeding MAX_SMS_MSG_SIZE disables Send Message button.
    smsMessageArea.text = "a".repeat(PhoneDialog.MAX_SMS_MSG_SIZE + 1)
    assertThat(callButton.isEnabled).isTrue()
    assertThat(sendSmsButton.isEnabled).isFalse()

    // Valid message re-enables Send Message button.
    smsMessageArea.text = "a".repeat(PhoneDialog.MAX_SMS_MSG_SIZE)
    assertThat(sendSmsButton.isEnabled).isTrue()

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testAutomotiveDisablesSms() {
    createAndStartEmulator { FakeEmulator.createAutomotiveAvd(it) }
    val dialog = PhoneDialog(emulatorController).show()
    val rootPane = dialog.rootPane
    val ui = FakeUi(rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }
    val smsMessageArea = ui.getComponent<JBTextArea> { it.name == "smsMessageArea" }
    val sendSmsButton = ui.getComponent<JButton> { it.name == "sendSmsButton" }

    waitForCondition(5.seconds) { callButton.isEnabled }
    assertThat(smsMessageArea.isEditable).isFalse()
    assertThat(smsMessageArea.isEnabled).isFalse()
    assertThat(sendSmsButton.isEnabled).isFalse()

    // A sender ID is not usable without SMS support, and the Call Device button doesn't refer to SMS messages in its tooltip.
    numberBox.editor.item = "Android"
    assertThat(callButton.isEnabled).isFalse()
    assertThat(callButton.toolTipText).isNull()
    assertThat(sendSmsButton.isEnabled).isFalse()

    numberBox.editor.item = "(650) 555-1212"
    assertThat(callButton.isEnabled).isTrue()
    assertThat(callButton.toolTipText).isNull()

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  @Test
  fun testPhoneNumberValidationAndCleaning() {
    assertThat(PhoneDialog.isValidCallNumber("(650) 555-1212")).isTrue()
    assertThat(PhoneDialog.isValidCallNumber("+1 650 555-6789")).isTrue()
    assertThat(PhoneDialog.isValidCallNumber("1234567890123456")).isTrue()
    assertThat(PhoneDialog.isValidCallNumber("12345678901234567")).isFalse() // > 16 digits
    assertThat(PhoneDialog.isValidCallNumber("1+650")).isFalse() // '+' not at the beginning
    assertThat(PhoneDialog.isValidCallNumber("()")).isFalse() // No digits
    assertThat(PhoneDialog.isValidCallNumber("Android")).isFalse() // Sender IDs are not accepted for calls
    assertThat(PhoneDialog.isValidCallNumber("@#!%&*")).isFalse()
    assertThat(PhoneDialog.isValidCallNumber("")).isFalse()
    assertThat(PhoneDialog.isValidCallNumber("123$456")).isFalse()

    assertThat(PhoneDialog.isValidSmsSender("(650) 555-1212")).isTrue()
    assertThat(PhoneDialog.isValidSmsSender("+1 650 555-6789")).isTrue()
    assertThat(PhoneDialog.isValidSmsSender("1234567890123456")).isTrue()
    assertThat(PhoneDialog.isValidSmsSender("12345678901234567")).isFalse() // > 16 digits
    assertThat(PhoneDialog.isValidSmsSender("1+650")).isFalse() // Neither a phone number nor a sender ID
    assertThat(PhoneDialog.isValidSmsSender("Android")).isTrue()
    assertThat(PhoneDialog.isValidSmsSender("AT&T")).isTrue()
    assertThat(PhoneDialog.isValidSmsSender("Bank 24/7")).isTrue()
    assertThat(PhoneDialog.isValidSmsSender("TooLongAlpha")).isFalse() // > 11 chars
    assertThat(PhoneDialog.isValidSmsSender("@#!%&*")).isFalse() // No letters
    assertThat(PhoneDialog.isValidSmsSender("Cash$")).isFalse() // Unsupported character
    assertThat(PhoneDialog.isValidSmsSender("A^B")).isFalse() // Unsupported character
    assertThat(PhoneDialog.isValidSmsSender("")).isFalse()
    assertThat(PhoneDialog.isValidSmsSender("123$456")).isFalse()

    assertThat(PhoneDialog.cleanPhoneNumber("(650) 555-1212")).isEqualTo("6505551212")
    assertThat(PhoneDialog.cleanPhoneNumber("+1 650 555-6789")).isEqualTo("+16505556789")
    assertThat(PhoneDialog.cleanPhoneNumber("Android")).isEqualTo("Android")
  }

  @Test
  fun testRecentPhoneNumbers() {
    val dlg1 = PhoneDialog(emulatorController).show()
    val rootPane1 = dlg1.rootPane
    val ui1 = FakeUi(rootPane1)

    val numberBox1 = ui1.getComponent<ComboBox<String>> { it.name == "numberComboBox" }
    val sendSmsButton1 = ui1.getComponent<JButton> { it.name == "sendSmsButton" }

    fun items(): List<String> = List(numberBox1.itemCount) { numberBox1.getItemAt(it) }

    waitForCondition(5.seconds) { sendSmsButton1.isEnabled }
    assertThat(items()).containsExactly("(650) 555-1212", "+1 650 555-6789").inOrder()

    // Selecting the second number and sending a message moves it to the top.
    numberBox1.selectedItem = "+1 650 555-6789"
    ui1.clickOn(sendSmsButton1)
    assertThat(items()).containsExactly("+1 650 555-6789", "(650) 555-1212").inOrder()
    assertThat(numberBox1.selectedItem).isEqualTo("+1 650 555-6789")

    // Using 7 new numbers keeps only the 8 most recently used numbers in decreasing recency order.
    for (i in 1..7) {
      numberBox1.editor.item = "800-555-000$i"
      ui1.clickOn(sendSmsButton1)
    }

    val expectedNumbers =
      listOf(
        "800-555-0007",
        "800-555-0006",
        "800-555-0005",
        "800-555-0004",
        "800-555-0003",
        "800-555-0002",
        "800-555-0001",
        "+1 650 555-6789",
      )
    assertThat(items()).containsExactlyElementsIn(expectedNumbers).inOrder()

    // Re-using an existing number moves it to the top without changing the size.
    numberBox1.editor.item = "800-555-0003"
    ui1.clickOn(sendSmsButton1)

    val expectedAfterReuse =
      listOf(
        "800-555-0003",
        "800-555-0007",
        "800-555-0006",
        "800-555-0005",
        "800-555-0004",
        "800-555-0002",
        "800-555-0001",
        "+1 650 555-6789",
      )
    assertThat(items()).containsExactlyElementsIn(expectedAfterReuse).inOrder()

    ui1.clickOn(ui1.getComponent<JButton> { it.text == "Close" })
    assertThat(dlg1.isShowing).isFalse()

    // Reopening the dialog preserves the 8 recently used numbers.
    val dlg2 = PhoneDialog(emulatorController).show()
    val rootPane2 = dlg2.rootPane
    val ui2 = FakeUi(rootPane2)

    val numberBox2 = ui2.getComponent<ComboBox<String>> { it.name == "numberComboBox" }
    val items2 = List(numberBox2.itemCount) { numberBox2.getItemAt(it) }

    assertThat(items2)
      .containsExactly(
        "800-555-0003",
        "800-555-0007",
        "800-555-0006",
        "800-555-0005",
        "800-555-0004",
        "800-555-0002",
        "800-555-0001",
        "+1 650 555-6789",
      )
      .inOrder()
    assertThat(numberBox2.selectedItem).isEqualTo("800-555-0003")

    ui2.clickOn(ui2.getComponent<JButton> { it.text == "Close" })
    assertThat(dlg2.isShowing).isFalse()
  }

  @Test
  fun testListCallsFailure() {
    fakeEmulator.failGrpcCall(ModemGrpc.getListCallsMethod(), Status.UNIMPLEMENTED.withDescription("listCalls unimplemented"))
    val dialog = PhoneDialog(emulatorController).show()
    val ui = FakeUi(dialog.rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }
    val smsMessageArea = ui.getComponent<JBTextArea> { it.name == "smsMessageArea" }
    val sendSmsButton = ui.getComponent<JButton> { it.name == "sendSmsButton" }

    waitForCondition(5.seconds) { hasValidationError(ui, "listCalls unimplemented") }
    assertThat(numberBox.isEnabled).isFalse()
    assertThat(holdCallButton.isEnabled).isFalse()
    assertThat(callButton.isEnabled).isFalse()
    assertThat(smsMessageArea.isEditable).isFalse()
    assertThat(smsMessageArea.isEnabled).isFalse()
    assertThat(sendSmsButton.isEnabled).isFalse()

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  // TODO: Remove this test together with the workaround in PhoneDialog.normalizeCall when b/594381519 is fixed.
  @Test
  fun testClassicQemuWorkaroundForB594381519() {
    createAndStartEmulator(classicQemu = true) { FakeEmulator.createPhoneAvd(it) }
    assertThat(emulatorController.emulatorId.isClassicQemu).isTrue()

    val dialog = PhoneDialog(emulatorController).show()
    val ui = FakeUi(dialog.rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) { callButton.isEnabled && fakeEmulator.hasPhoneEventStream }
    ui.clickOn(callButton)

    // On classic QEMU (b/594381519), Hold Call is enabled immediately even though createCall returns CALL_STATE_INCOMING.
    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.size == 1 &&
        !numberBox.isEnabled &&
        holdCallButton.isEnabled &&
        holdCallButton.text == "Hold Call" &&
        callButton.isEnabled &&
        callButton.text == "End Call"
    }

    // Hold, resume, and end the call.
    ui.clickOn(holdCallButton)
    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.singleOrNull()?.state == Call.CallState.CALL_STATE_HELD &&
        holdCallButton.isEnabled &&
        holdCallButton.text == "Resume Call"
    }

    ui.clickOn(holdCallButton)
    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.singleOrNull()?.state == Call.CallState.CALL_STATE_ACTIVE &&
        holdCallButton.isEnabled &&
        holdCallButton.text == "Hold Call" &&
        callButton.isEnabled
    }

    ui.clickOn(callButton)
    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.isEmpty() && numberBox.isEnabled && !holdCallButton.isEnabled && callButton.text == "Call Device"
    }

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()

    // Reopening the dialog while an incoming call already exists also enables Hold Call on classic QEMU.
    fakeEmulator.setActiveCalls(
      listOf(
        Call.newBuilder()
          .setNumber("6505559999")
          .setDirection(Call.CallDirection.CALL_DIRECTION_INBOUND)
          .setState(Call.CallState.CALL_STATE_INCOMING)
          .build()
      )
    )
    val dialog2 = PhoneDialog(emulatorController).show()
    val ui2 = FakeUi(dialog2.rootPane)
    val holdCallButton2 = ui2.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton2 = ui2.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) { holdCallButton2.isEnabled && holdCallButton2.text == "Hold Call" && callButton2.text == "End Call" }

    ui2.clickOn(ui2.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog2.isShowing).isFalse()
  }

  @Test
  fun testReceivePhoneEventsRetriesAndResyncsOnRetryException() {
    val dialog = PhoneDialog(emulatorController).show()
    val ui = FakeUi(dialog.rootPane)

    val numberBox = ui.getComponent<ComboBox<*>> { it.name == "numberComboBox" }
    val holdCallButton = ui.getComponent<JButton> { it.name == "holdCallButton" }
    val callButton = ui.getComponent<JButton> { it.name == "callButton" }

    waitForCondition(5.seconds) { callButton.isEnabled && fakeEmulator.hasPhoneEventStream }
    ui.clickOn(callButton)

    waitForCondition(5.seconds) {
      fakeEmulator.activeCalls.size == 1 && callButton.isEnabled && callButton.text == "End Call"
    }
    assertThat(holdCallButton.isEnabled).isFalse()

    // Simulate the call being answered silently before channel recreation, then fail the stream with RESOURCE_EXHAUSTED.
    fakeEmulator.setActiveCalls(
      listOf(
        Call.newBuilder()
          .setNumber("6505551212")
          .setDirection(Call.CallDirection.CALL_DIRECTION_INBOUND)
          .setState(Call.CallState.CALL_STATE_ACTIVE)
          .build()
      )
    )
    fakeEmulator.failPhoneEventStream(Status.RESOURCE_EXHAUSTED)

    // Dialog must re-subscribe to phone events and reissue listCalls, enabling Hold Call.
    waitForCondition(5.seconds) {
      fakeEmulator.hasPhoneEventStream &&
        fakeEmulator.grpcCallLog.count { it.methodName == ModemGrpc.getReceivePhoneEventsMethod().fullMethodName } == 2 &&
        fakeEmulator.grpcCallLog.count { it.methodName == ModemGrpc.getListCallsMethod().fullMethodName } == 2 &&
        holdCallButton.isEnabled &&
        holdCallButton.text == "Hold Call"
    }

    // Live PhoneEvent updates must continue working on the recreated stream.
    fakeEmulator.updateCallStateOnDevice("6505551212", Call.CallState.CALL_STATE_HELD)
    waitForCondition(5.seconds) { holdCallButton.isEnabled && holdCallButton.text == "Resume Call" }

    fakeEmulator.endAllCallsOnDevice()
    waitForCondition(5.seconds) { numberBox.isEnabled && !holdCallButton.isEnabled && callButton.text == "Call Device" }

    ui.clickOn(ui.getComponent<JButton> { it.text == "Close" })
    assertThat(dialog.isShowing).isFalse()
  }

  private fun createAndStartEmulator(classicQemu: Boolean = false, avdCreator: (Path) -> Path) {
    val testAvdFolder = avdCreator(emulatorRule.avdRoot)
    fakeEmulator = emulatorRule.newEmulator(testAvdFolder).apply { this.classicQemu = classicQemu }
    fakeEmulator.start()
    val catalog = RunningEmulatorCatalog.getInstance()
    val emulators = runBlocking { catalog.updateNow().await() }
    emulatorController = emulators.first { it.emulatorId.grpcPort == fakeEmulator.grpcPort }
    waitForCondition(5.seconds) { emulatorController.connectionState == EmulatorController.ConnectionState.CONNECTED }
  }
}
