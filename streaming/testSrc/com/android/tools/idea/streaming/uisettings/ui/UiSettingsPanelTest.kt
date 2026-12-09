/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.idea.streaming.uisettings.ui

import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.testutils.waitForCondition
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.findDescendant
import com.android.tools.adtui.swing.getDescendant
import com.android.tools.idea.streaming.uisettings.binding.ChangeListener
import com.android.tools.idea.streaming.uisettings.data.DEFAULT_LANGUAGE
import com.android.tools.idea.streaming.uisettings.testutil.DANISH_LANGUAGE
import com.android.tools.idea.streaming.uisettings.testutil.RUSSIAN_LANGUAGE
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import java.awt.Dimension
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JSlider
import kotlin.time.Duration.Companion.seconds
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName

@RunsInEdt
class UiSettingsPanelTest {
  private val nameRule = TestName()
  private val disposableRule = DisposableRule()

  @get:Rule val ruleChain = RuleChain(nameRule, disposableRule, EdtRule())

  private lateinit var model: UiSettingsModel
  private lateinit var panel: UiSettingsPanel
  private lateinit var ui: FakeUi
  private var lastCommand: String = ""
  private val deviceTypeFromTestName: DeviceType
    get() =
      when {
        nameRule.methodName.endsWith("Automotive") -> DeviceType.AUTOMOTIVE
        nameRule.methodName.endsWith("Desktop") -> DeviceType.DESKTOP
        nameRule.methodName.endsWith("Tv") -> DeviceType.TV
        nameRule.methodName.endsWith("Wear") -> DeviceType.WEAR
        nameRule.methodName.endsWith("Xr") -> DeviceType.XR_HEADSET
        else -> DeviceType.HANDHELD
      }

  @Before
  fun before() {
    model = createModel()
    panel = UiSettingsPanel(model, deviceTypeFromTestName)
    ui = FakeUi(panel, parentDisposable = disposableRule.disposable)
  }

  private fun createModel(): UiSettingsModel {
    val deviceType = deviceTypeFromTestName
    val model = UiSettingsModel(Dimension(1344, 2992), 480, 34, deviceType)
    model.appLanguage.addElement(DEFAULT_LANGUAGE)
    model.appLanguage.addElement(DANISH_LANGUAGE)
    model.appLanguage.addElement(RUSSIAN_LANGUAGE)
    model.appLanguage.selection.setFromController(DEFAULT_LANGUAGE)
    model.fontScaleSettable.setFromController(true)
    model.screenDensitySettable.setFromController(true)
    model.gestureOverlayInstalled.setFromController(true)
    model.talkBackInstalled.setFromController(true)

    model.inDarkMode.uiChangeListener = ChangeListener { lastCommand = "dark=$it" }
    model.gestureNavigation.uiChangeListener = ChangeListener { lastCommand = "gestures=$it" }
    model.appLanguage.selection.uiChangeListener = ChangeListener { lastCommand = "locale=${it?.tag}" }
    model.talkBackOn.uiChangeListener = ChangeListener { lastCommand = "talkBackOn=$it" }
    model.selectToSpeakOn.uiChangeListener = ChangeListener { lastCommand = "selectToSpeakOn=$it" }
    model.fontScaleInPercent.uiChangeListener = ChangeListener { lastCommand = "fontScale=$it" }
    model.screenDensity.uiChangeListener = ChangeListener { lastCommand = "density=$it" }
    model.debugLayout.uiChangeListener = ChangeListener { lastCommand = "debugLayout=$it" }
    model.resetAction = { lastCommand = "reset" }
    return model
  }

  @Test
  fun testSetDarkModeFromUi() {
    val checkBox = panel.getDescendant<JCheckBox> { it.name == DARK_THEME_TITLE }
    assertThat(checkBox.accessibleContext.accessibleName).isEqualTo(DARK_THEME_TITLE)
    assertThat(checkBox.isShowing).isTrue()
    assertThat(checkBox.isSelected).isFalse()

    checkBox.doClick()
    waitForCondition(1.seconds) { lastCommand == "dark=true" }

    checkBox.doClick()
    waitForCondition(1.seconds) { lastCommand == "dark=false" }
  }

  @Test
  fun testGestureOverlayNotInstalled() {
    model.gestureOverlayInstalled.setFromController(false)
    val comboBox = panel.getDescendant<JComboBox<*>> { it.name == GESTURE_NAVIGATION_TITLE }
    assertThat(comboBox.accessibleContext.accessibleName).isEqualTo(GESTURE_NAVIGATION_TITLE)
    assertThat(comboBox.isShowing).isFalse()
  }

  @Test
  fun testSetGestureNavigationFromUi() {
    model.gestureOverlayInstalled.setFromController(true)
    val comboBox = panel.getDescendant<JComboBox<*>> { it.name == GESTURE_NAVIGATION_TITLE }
    assertThat(comboBox.isShowing).isTrue()
    assertThat(comboBox.selectedItem).isEqualTo(false)

    comboBox.selectedItem = true
    waitForCondition(1.seconds) { lastCommand == "gestures=true" }

    comboBox.selectedItem = false
    waitForCondition(1.seconds) { lastCommand == "gestures=false" }
  }

  @Test
  fun testChangeLanguageFromUi() {
    val comboBox = panel.getDescendant<JComboBox<*>> { it.name == APP_LANGUAGE_TITLE }
    assertThat(comboBox.accessibleContext.accessibleName).isEqualTo(APP_LANGUAGE_TITLE)
    assertThat(comboBox.isShowing).isTrue()
    assertThat(comboBox.selectedIndex).isEqualTo(0)

    comboBox.selectedIndex = 1
    waitForCondition(1.seconds) { lastCommand == "locale=da" }

    comboBox.selectedIndex = 2
    waitForCondition(1.seconds) { lastCommand == "locale=ru" }

    comboBox.selectedIndex = 0
    waitForCondition(1.seconds) { lastCommand == "locale=" }
  }

  @Test
  fun testSetTalkBackFromUi() {
    val checkBox = panel.getDescendant<JCheckBox> { it.name == TALKBACK_TITLE }
    assertThat(checkBox.accessibleContext.accessibleName).isEqualTo(TALKBACK_TITLE)
    model.talkBackInstalled.setFromController(false)
    assertThat(checkBox.isShowing).isFalse()
    model.talkBackInstalled.setFromController(true)
    assertThat(checkBox.isShowing).isTrue()

    assertThat(checkBox.isSelected).isFalse()

    checkBox.doClick()
    waitForCondition(1.seconds) { lastCommand == "talkBackOn=true" }

    checkBox.doClick()
    waitForCondition(1.seconds) { lastCommand == "talkBackOn=false" }
  }

  @Test
  fun testSetSelectToSpeakFromUi() {
    val checkBox = panel.getDescendant<JCheckBox> { it.name == SELECT_TO_SPEAK_TITLE }
    assertThat(checkBox.accessibleContext.accessibleName).isEqualTo(SELECT_TO_SPEAK_TITLE)
    model.talkBackInstalled.setFromController(false)
    assertThat(checkBox.isShowing).isFalse()
    model.talkBackInstalled.setFromController(true)
    assertThat(checkBox.isShowing).isTrue()

    assertThat(checkBox.isSelected).isFalse()

    checkBox.doClick()
    waitForCondition(1.seconds) { lastCommand == "selectToSpeakOn=true" }

    checkBox.doClick()
    waitForCondition(1.seconds) { lastCommand == "selectToSpeakOn=false" }
  }

  @Test
  fun testSetFontScaleFromUi() {
    val slider = panel.getDescendant<JSlider> { it.name == FONT_SCALE_TITLE }
    assertThat(slider.isShowing).isTrue()
    assertThat(slider.accessibleContext.accessibleName).isEqualTo(FONT_SCALE_TITLE)
    assertThat(slider.value).isEqualTo(FontScale.NORMAL.ordinal)

    slider.value = FontScale.entries.size - 1
    waitForCondition(1.seconds) { lastCommand == "fontScale=200" }

    slider.value = 0
    waitForCondition(1.seconds) { lastCommand == "fontScale=85" }
  }

  @Test
  fun testSetDensityFromUi() {
    val slider = panel.getDescendant<JSlider> { it.name == DENSITY_TITLE }
    assertThat(slider.isShowing).isTrue()
    assertThat(slider.accessibleContext.accessibleName).isEqualTo(DENSITY_TITLE)
    assertThat(slider.value).isEqualTo(1)

    val densities = GoogleDensityRange.computeDensityRange(Dimension(1344, 2992), 480)
    slider.value = densities.lastIndex
    waitForCondition(1.seconds) { lastCommand == "density=672" }

    slider.value = 0
    waitForCondition(1.seconds) { lastCommand == "density=408" }
  }

  @Test
  fun testSliderFlushWhenAdjusting() {
    // Non-Wayland panels do not install the workaround and do not commit mid-drag when dragging outside the slider.
    panel.size = Dimension(400, 300)
    ui.layout()
    val nonWaylandSlider = panel.getDescendant<JSlider> { it.name == FONT_SCALE_TITLE }
    nonWaylandSlider.valueIsAdjusting = true
    nonWaylandSlider.value = FontScale.entries.size - 1
    nonWaylandSlider.dispatchEvent(
      MouseEvent(nonWaylandSlider, MouseEvent.MOUSE_DRAGGED, 0L, InputEvent.BUTTON1_DOWN_MASK, nonWaylandSlider.width / 2, -2, 0, false)
    )
    assertThat(lastCommand).isEmpty()
    nonWaylandSlider.valueIsAdjusting = false

    val waylandModel = createModel()
    val waylandPanel = UiSettingsPanel(waylandModel, deviceTypeFromTestName, isWaylandToolkit = true)
    val waylandUi = FakeUi(waylandPanel, parentDisposable = disposableRule.disposable)
    waylandPanel.size = Dimension(400, 300)
    waylandUi.layout()
    lastCommand = ""
    val fontSlider = waylandPanel.getDescendant<JSlider> { it.name == FONT_SCALE_TITLE }
    val densitySlider = waylandPanel.getDescendant<JSlider> { it.name == DENSITY_TITLE }
    val densities = GoogleDensityRange.computeDensityRange(Dimension(1344, 2992), 480)

    // Moving while button 1 is pressed does not flush; moving with button 1 released flushes and clears valueIsAdjusting.
    fontSlider.valueIsAdjusting = true
    fontSlider.value = FontScale.entries.size - 1
    assertThat(lastCommand).isEmpty()
    val pressedMove = MouseEvent(fontSlider, MouseEvent.MOUSE_MOVED, 0L, InputEvent.BUTTON1_DOWN_MASK, 0, 0, 0, false)
    fontSlider.dispatchEvent(pressedMove)
    assertThat(lastCommand).isEmpty()
    assertThat(fontSlider.valueIsAdjusting).isTrue()
    fontSlider.dispatchEvent(MouseEvent(fontSlider, MouseEvent.MOUSE_MOVED, 0L, 0, 0, 0, 0, false))
    assertThat(lastCommand).isEqualTo("fontScale=200")
    assertThat(fontSlider.valueIsAdjusting).isFalse()

    // mouseEntered and mouseExited with button 1 released flush and clear valueIsAdjusting.
    lastCommand = ""
    fontSlider.valueIsAdjusting = true
    fontSlider.value = 0
    fontSlider.dispatchEvent(MouseEvent(fontSlider, MouseEvent.MOUSE_ENTERED, 0L, 0, 0, 0, 0, false))
    assertThat(lastCommand).isEqualTo("fontScale=85")
    assertThat(fontSlider.valueIsAdjusting).isFalse()

    lastCommand = ""
    fontSlider.valueIsAdjusting = true
    fontSlider.value = FontScale.entries.size - 1
    fontSlider.dispatchEvent(MouseEvent(fontSlider, MouseEvent.MOUSE_EXITED, 0L, 0, 0, 0, 0, false))
    assertThat(lastCommand).isEqualTo("fontScale=200")
    assertThat(fontSlider.valueIsAdjusting).isFalse()

    // Dragging inside the slider does not commit yet; dragging or exiting outside while button 1 is down commits immediately.
    lastCommand = ""
    fontSlider.valueIsAdjusting = true
    fontSlider.value = 0
    fontSlider.dispatchEvent(
      MouseEvent(
        fontSlider,
        MouseEvent.MOUSE_DRAGGED,
        0L,
        InputEvent.BUTTON1_DOWN_MASK,
        fontSlider.width / 2,
        fontSlider.height / 2,
        0,
        false,
      )
    )
    assertThat(lastCommand).isEmpty()
    fontSlider.dispatchEvent(
      MouseEvent(fontSlider, MouseEvent.MOUSE_DRAGGED, 0L, InputEvent.BUTTON1_DOWN_MASK, fontSlider.width / 2, -2, 0, false)
    )
    assertThat(lastCommand).isEqualTo("fontScale=85")
    assertThat(fontSlider.valueIsAdjusting).isTrue()
    // Subsequent value changes while dragged outside commit through the change listener:
    fontSlider.value = FontScale.entries.size - 1
    assertThat(lastCommand).isEqualTo("fontScale=200")
    // Dragging back inside clears dragOutside; mouseExited with button 1 down sets it again so subsequent value changes commit:
    lastCommand = ""
    fontSlider.dispatchEvent(
      MouseEvent(
        fontSlider,
        MouseEvent.MOUSE_DRAGGED,
        0L,
        InputEvent.BUTTON1_DOWN_MASK,
        fontSlider.width / 2,
        fontSlider.height / 2,
        0,
        false,
      )
    )
    fontSlider.value = 0
    assertThat(lastCommand).isEmpty()
    fontSlider.dispatchEvent(
      MouseEvent(fontSlider, MouseEvent.MOUSE_EXITED, 0L, InputEvent.BUTTON1_DOWN_MASK, -2, fontSlider.height / 2, 0, false)
    )
    assertThat(lastCommand).isEqualTo("fontScale=85")
    fontSlider.value = FontScale.entries.size - 1
    assertThat(lastCommand).isEqualTo("fontScale=200")
    assertThat(fontSlider.valueIsAdjusting).isTrue()
    fontSlider.valueIsAdjusting = false

    // Flushing after a dropped mouseReleased clears the UI's internal drag state (not just valueIsAdjusting).
    fontSlider.value = 0
    lastCommand = ""
    val sliderPos = waylandUi.getPosition(fontSlider)
    val centerY = sliderPos.y + fontSlider.height / 2
    waylandUi.mouse.press(sliderPos.x + 2, centerY)
    waylandUi.mouse.dragTo(sliderPos.x + fontSlider.width - 2, centerY)
    assertThat(fontSlider.valueIsAdjusting).isTrue()
    assertThat(fontSlider.value).isGreaterThan(0)
    // Drop mouseReleased and flush via mouseMoved with no buttons down:
    waylandUi.mouse.moveTo(sliderPos.x + fontSlider.width / 2, centerY)
    assertThat(fontSlider.valueIsAdjusting).isFalse()
    assertThat(lastCommand).isEqualTo("fontScale=${FontScale.scaleMap[fontSlider.value]}")
    // Resetting the slider and sending another drag must not move it (proving the UI is no longer dragging):
    fontSlider.value = 0
    waylandUi.mouse.dragTo(sliderPos.x + fontSlider.width - 2, centerY)
    assertThat(fontSlider.value).isEqualTo(0)
    waylandUi.mouse.release()

    // Temporary focus loss does not flush; permanent focus loss does.
    lastCommand = ""
    densitySlider.valueIsAdjusting = true
    densitySlider.value = densities.lastIndex
    densitySlider.focusListeners.forEach { it.focusLost(FocusEvent(densitySlider, FocusEvent.FOCUS_LOST, true)) }
    assertThat(lastCommand).isEmpty()
    assertThat(densitySlider.valueIsAdjusting).isTrue()
    densitySlider.focusListeners.forEach { it.focusLost(FocusEvent(densitySlider, FocusEvent.FOCUS_LOST)) }
    assertThat(lastCommand).isEqualTo("density=672")
    assertThat(densitySlider.valueIsAdjusting).isFalse()

    // Disabled slider fallback: BasicSliderUI ignores mouseReleased when disabled, so valueIsAdjusting must still be cleared.
    lastCommand = ""
    fontSlider.isEnabled = false
    fontSlider.valueIsAdjusting = true
    fontSlider.value = FontScale.entries.size - 1
    fontSlider.mouseMotionListeners.forEach {
      it.mouseMoved(MouseEvent(fontSlider, MouseEvent.MOUSE_MOVED, 0L, 0, 0, 0, 0, false))
    }
    assertThat(lastCommand).isEqualTo("fontScale=200")
    assertThat(fontSlider.valueIsAdjusting).isFalse()
    fontSlider.isEnabled = true

    // Removing the panel (e.g. closing the popup) flushes any pending adjustment.
    lastCommand = ""
    fontSlider.valueIsAdjusting = true
    fontSlider.value = 0
    waylandPanel.parent.remove(waylandPanel)
    assertThat(lastCommand).isEqualTo("fontScale=85")
    assertThat(fontSlider.valueIsAdjusting).isFalse()
  }

  @Test
  fun testControlsForWear() {
    assertThat(panel.findDescendant<JCheckBox> { it.name == DARK_THEME_TITLE }).isNull()
    assertThat(panel.findDescendant<JComboBox<*>> { it.name == APP_LANGUAGE_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == TALKBACK_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JSlider> { it.name == FONT_SCALE_TITLE }).isNotNull()

    assertThat(panel.findDescendant<JComboBox<*>> { it.name == GESTURE_NAVIGATION_TITLE }).isNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == SELECT_TO_SPEAK_TITLE }).isNull()
    assertThat(panel.findDescendant<JSlider> { it.name == DENSITY_TITLE }).isNull()
  }

  @Test
  fun testControlsForAutomotive() {
    assertThat(panel.findDescendant<JCheckBox> { it.name == DARK_THEME_TITLE }).isNull()
    assertThat(panel.findDescendant<JComboBox<*>> { it.name == APP_LANGUAGE_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == TALKBACK_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JSlider> { it.name == FONT_SCALE_TITLE }).isNotNull()

    assertThat(panel.findDescendant<JComboBox<*>> { it.name == GESTURE_NAVIGATION_TITLE }).isNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == SELECT_TO_SPEAK_TITLE }).isNull()
    assertThat(panel.findDescendant<JSlider> { it.name == DENSITY_TITLE }).isNull()
  }

  @Test
  fun testControlsForDesktop() {
    assertThat(panel.findDescendant<JCheckBox> { it.name == DARK_THEME_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JComboBox<*>> { it.name == APP_LANGUAGE_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == TALKBACK_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == SELECT_TO_SPEAK_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JSlider> { it.name == FONT_SCALE_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JSlider> { it.name == DENSITY_TITLE }).isNotNull()

    assertThat(panel.findDescendant<JComboBox<*>> { it.name == GESTURE_NAVIGATION_TITLE }).isNull()
  }

  @Test
  fun testControlsForTv() {
    assertThat(panel.findDescendant<JCheckBox> { it.name == DARK_THEME_TITLE }).isNull()
    assertThat(panel.findDescendant<JComboBox<*>> { it.name == APP_LANGUAGE_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == TALKBACK_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JSlider> { it.name == FONT_SCALE_TITLE }).isNotNull()

    assertThat(panel.findDescendant<JComboBox<*>> { it.name == GESTURE_NAVIGATION_TITLE }).isNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == SELECT_TO_SPEAK_TITLE }).isNull()
    assertThat(panel.findDescendant<JSlider> { it.name == DENSITY_TITLE }).isNull()
  }

  @Test
  fun testControlsForXr() {
    assertThat(panel.findDescendant<JCheckBox> { it.name == DARK_THEME_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JComboBox<*>> { it.name == APP_LANGUAGE_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == TALKBACK_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JCheckBox> { it.name == SELECT_TO_SPEAK_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JSlider> { it.name == FONT_SCALE_TITLE }).isNotNull()
    assertThat(panel.findDescendant<JSlider> { it.name == DENSITY_TITLE }).isNotNull()

    assertThat(panel.findDescendant<JComboBox<*>> { it.name == GESTURE_NAVIGATION_TITLE }).isNull()
  }

  @Test
  fun testControlsForOemWithPermissionMonitoring() {
    model.gestureOverlayInstalled.setFromController(true)
    model.talkBackInstalled.setFromController(true)

    // Simulate Permission Monitoring enabled:
    model.fontScaleSettable.setFromController(false)
    model.gestureOverlayInstalled.setFromController(true)
    assertThat(panel.getDescendant<JCheckBox> { it.name == DARK_THEME_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JComboBox<*>> { it.name == GESTURE_NAVIGATION_TITLE }.isShowing).isFalse()
    assertThat(panel.getDescendant<JComboBox<*>> { it.name == APP_LANGUAGE_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JCheckBox> { it.name == TALKBACK_TITLE }.isShowing).isFalse()
    assertThat(panel.getDescendant<JCheckBox> { it.name == SELECT_TO_SPEAK_TITLE }.isShowing).isFalse()
    assertThat(panel.getDescendant<JSlider> { it.name == FONT_SCALE_TITLE }.isShowing).isFalse()
    assertThat(panel.getDescendant<JSlider> { it.name == DENSITY_TITLE }.isShowing).isFalse()
    assertThat(panel.getDescendant<JCheckBox> { it.name == DEBUG_LAYOUT_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JLabel> { it.text == PERMISSION_HINT_LINE1 }.isShowing).isTrue()
    assertThat(panel.getDescendant<JLabel> { it.text == PERMISSION_HINT_LINE2 }.isShowing).isTrue()

    // Simulate Permission Monitoring disabled:
    model.fontScaleSettable.setFromController(true)
    assertThat(panel.getDescendant<JCheckBox> { it.name == DARK_THEME_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JComboBox<*>> { it.name == GESTURE_NAVIGATION_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JComboBox<*>> { it.name == APP_LANGUAGE_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JCheckBox> { it.name == TALKBACK_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JCheckBox> { it.name == SELECT_TO_SPEAK_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JSlider> { it.name == FONT_SCALE_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JSlider> { it.name == DENSITY_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JCheckBox> { it.name == DEBUG_LAYOUT_TITLE }.isShowing).isTrue()
    assertThat(panel.getDescendant<JLabel> { it.text == PERMISSION_HINT_LINE1 }.isShowing).isFalse()
    assertThat(panel.getDescendant<JLabel> { it.text == PERMISSION_HINT_LINE2 }.isShowing).isFalse()
  }
}
