/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.compose.preview.resize

import com.android.SdkConstants
import com.android.flags.junit.FlagRule
import com.android.resources.Density
import com.android.resources.NightMode
import com.android.sdklib.SystemImageTags
import com.android.sdklib.devices.Device
import com.android.tools.adtui.stdui.OUTLINE_PROPERTY
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.findAllDescendants
import com.android.tools.adtui.swing.findDescendant
import com.android.tools.adtui.swing.popup.PopupRule
import com.android.tools.configurations.Configuration
import com.android.tools.configurations.ConfigurationListener
import com.android.tools.configurations.ConversionUtil
import com.android.tools.configurations.DeviceSize
import com.android.tools.configurations.UiModeState
import com.android.tools.configurations.deviceSizeDp
import com.android.tools.configurations.deviceSizePx
import com.android.tools.configurations.dpi
import com.android.tools.configurations.updateScreenSize
import com.android.tools.idea.actions.SetDeviceAction
import com.android.tools.idea.common.fixtures.ComponentDescriptor
import com.android.tools.idea.common.model.NlDataProvider
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.common.surface.DesignSurface
import com.android.tools.idea.compose.preview.PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE
import com.android.tools.idea.configurations.isReferenceDevice
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.NlModelBuilderUtil
import com.android.tools.idea.uibuilder.scene.LayoutlibSceneManager
import com.android.tools.idea.uibuilder.surface.NlSurfaceBuilder
import com.android.tools.preview.MAX_DIMENSION_DP
import com.android.tools.preview.MIN_DIMENSION_DP
import com.android.tools.preview.PreviewConfiguration
import com.android.tools.preview.SingleComposePreviewElementInstance
import com.android.tools.preview.UNSET_UI_MODE_VALUE
import com.android.tools.preview.config.DimUnit
import com.android.tools.preview.getUiModeForDevice
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.DataManager
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.ide.ui.laf.darcula.ui.DarculaTextFieldUI
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.EdtNoGetDataProvider
import com.intellij.openapi.actionSystem.impl.ActionButtonWithText
import com.intellij.openapi.actionSystem.impl.ActionMenuItem
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.components.fields.IntegerField
import java.awt.Dimension
import java.awt.event.ActionEvent
import java.awt.event.FocusEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextField
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@Suppress("OverrideOnly")
@RunWith(JUnit4::class)
class ResizePanelTest {
  private val projectRule = AndroidProjectRule.withSdk()
  private val popupRule = PopupRule()
  private val flagRule = FlagRule(StudioFlags.AI_GLASSES_DEVICE_SUPPORT_ENABLED, true)

  @get:Rule val rule = RuleChain(projectRule, popupRule, flagRule)

  private lateinit var resizePanel: ResizePanel
  private lateinit var fakeUi: FakeUi
  private lateinit var configuration: Configuration
  private lateinit var sceneManager: LayoutlibSceneManager
  private lateinit var model: NlModel
  private lateinit var surface: DesignSurface<LayoutlibSceneManager>

  @Before
  fun setUp() = runBlocking {
    // The unit is remembered across panels, don't let it leak between tests.
    PropertiesComponent.getInstance().unsetValue(RESIZE_PANEL_UNIT_PROPERTY)
    model =
      NlModelBuilderUtil.model(projectRule, "layout", "layout.xml", ComponentDescriptor(SdkConstants.CLASS_COMPOSE_VIEW_ADAPTER)).build()
    val previewElement = SingleComposePreviewElementInstance.forTesting<Unit>("PreviewMethod")
    model.dataProvider =
      object : NlDataProvider(PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE) {
        override fun getData(dataId: String) = previewElement.takeIf { dataId == PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE.name }
      }
    configuration = model.configuration

    surface = NlSurfaceBuilder.builder(projectRule.project, projectRule.testRootDisposable).build()
    sceneManager = surface.addModelsWithoutRender(listOf(model)).single()

    runInEdtAndGet {
      val (panel, ui) = createPanel()
      resizePanel = panel
      fakeUi = ui
    }

    val provider = EdtNoGetDataProvider { sink -> DataSink.uiDataSnapshot(sink, resizePanel) }
    (DataManager.getInstance() as HeadlessDataManager).setTestDataProvider(provider, projectRule.testRootDisposable)
  }

  /** Creates a [ResizePanel] shown in a [FakeUi]. Must be called on the UI thread. */
  private fun createPanel(): Pair<ResizePanel, FakeUi> {
    val resizePanel = ResizePanel(projectRule.fixture.testRootDisposable)
    val panel =
      JPanel().apply {
        size = Dimension(500, 100)
        add(resizePanel)
      }
    return resizePanel to FakeUi(panel, parentDisposable = projectRule.testRootDisposable)
  }

  @After
  fun tearDown() {
    Disposer.dispose(surface)
    PropertiesComponent.getInstance().unsetValue(RESIZE_PANEL_UNIT_PROPERTY)
  }

  @Test fun `panel is initially visible`() = runInEdtAndGet { assertTrue(resizePanel.isVisible) }

  @Test
  fun `setting scene manager keeps panel visible`() = runInEdtAndGet {
    resizePanel.setSceneManager(sceneManager)
    assertTrue(resizePanel.isVisible)
  }

  @Test
  fun `external device change keeps panel visible`() = runInEdtAndGet {
    val initialDevice = configuration.device
    resizePanel.setSceneManager(sceneManager)
    assertTrue(resizePanel.isVisible)

    val newDevice = findDifferentDevice(initialDevice)
    configuration.setDevice(newDevice, true)

    assertTrue(resizePanel.hasBeenResized)
    assertTrue(resizePanel.isVisible)
  }

  @Test
  fun `selecting device from dropdown updates configuration`() = runInEdtAndGet {
    setupAndShowPanel()
    val selectedDevice = setDifferentDevice()
    assertEquals(selectedDevice.id, configuration.device!!.id)
  }

  @Test
  fun `changing text fields updates configuration`() = runInEdtAndGet {
    setupAndShowPanel()

    val oldWidth = widthTextField.value
    val oldHeight = heightTextField.value

    changeWidthTextField(500)
    changeHeightTextField(800)

    assertNotEquals(oldWidth, configuration.device?.getScreenSize(configuration.deviceState!!.orientation)?.width)
    assertNotEquals(oldHeight, configuration.device?.getScreenSize(configuration.deviceState!!.orientation)?.height)
  }

  @Test
  fun `text fields show the maximum value completely`() = runInEdtAndGet {
    setupAndShowPanel()
    changeWidthTextField(MAX_DIMENSION_DP)
    changeHeightTextField(MAX_DIMENSION_DP)

    for (field in listOf(widthTextField, heightTextField)) {
      assertEquals(MAX_DIMENSION_DP.toString(), field.text)
      // The UI of the IDE keeps text margins inside the border, unlike the Metal UI of headless tests.
      field.setUI(DarculaTextFieldUI())
      // The width must not depend on the text, or the toolbar would jump while resizing.
      val widths =
        listOf("1", "123456789", MAX_DIMENSION_DP.toString()).map { text ->
          field.text = text
          field.preferredSize.width
        }
      assertEquals("Preferred width depends on the text: $widths", 1, widths.distinct().size)
      field.size = field.preferredSize
      // Text positions inside the area the text field UI paints text in, i.e. without the border insets and the text margins.
      val textStart = field.modelToView2D(0).x
      val textEnd = field.modelToView2D(field.document.length).x
      val insets = field.insets
      val margin = field.margin
      val layout = "text $textStart..$textEnd, width ${field.width}, insets $insets, margin $margin"
      assertTrue("Start of '${field.text}' is cut off: $layout", textStart >= insets.left + margin.left)
      // One more pixel for the caret after the last digit.
      assertTrue("End of '${field.text}' is cut off: $layout", textEnd + 1 <= field.width - insets.right - margin.right)
    }
  }

  @Test
  fun `dimension fields are in dp by default`() = runInEdtAndGet {
    setupAndShowPanel()
    assertEquals(SdkConstants.UNIT_DP, unitComboBox.selectedItem.toString())
    assertEquals(configuration.deviceSizeDp(), DeviceSize(widthTextField.value, heightTextField.value))
  }

  @Test
  fun `switching the unit shows the size in that unit`() = runInEdtAndGet {
    setupAndShowPanel()
    // Make sure that dp and px differ.
    assertNotEquals(160, configuration.dpi())

    selectUnit(SdkConstants.UNIT_PX)
    assertEquals(configuration.deviceSizePx(), DeviceSize(widthTextField.value, heightTextField.value))

    selectUnit(SdkConstants.UNIT_DP)
    assertEquals(configuration.deviceSizeDp(), DeviceSize(widthTextField.value, heightTextField.value))
  }

  @Test
  fun `px values are applied exactly`() = runInEdtAndGet {
    setupAndShowPanel()
    selectUnit(SdkConstants.UNIT_PX)

    // Odd px values cannot be reached by typing dp values at densities above mdpi.
    changeWidthTextField(1001)
    changeHeightTextField(2001)

    assertEquals(DeviceSize(1001, 2001), configuration.deviceSizePx())
    assertEquals(Configuration.CUSTOM_DEVICE_ID, configuration.cachedDevice?.id)
    assertTrue(resizePanel.isCustomSized)
    assertEquals("1001", widthTextField.text)
    assertEquals("2001", heightTextField.text)
  }

  @Test
  fun `px fields accept the dp size limits converted with the density`() = runInEdtAndGet {
    setupAndShowPanel()
    selectUnit(SdkConstants.UNIT_PX)
    val dpi = configuration.dpi()
    val maxPx = ConversionUtil.dpToPx(MAX_DIMENSION_DP, dpi)

    // A value above the dp limit, but within the px limit, is valid.
    changeWidthTextField(MAX_DIMENSION_DP + 1)
    assertEquals(MAX_DIMENSION_DP + 1, configuration.deviceSizePx().width)

    changeWidthTextField(maxPx)
    assertEquals(maxPx, configuration.deviceSizePx().width)
    assertEquals(MAX_DIMENSION_DP, configuration.deviceSizeDp().width)

    // A value above the px limit is an error.
    widthTextField.text = (maxPx + 1).toString()
    pressEnter(widthTextField)
    assertEquals("error", widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertEquals(maxPx, configuration.deviceSizePx().width)

    // The dp limits apply again in dp.
    selectUnit(SdkConstants.UNIT_DP)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertEquals(MAX_DIMENSION_DP, widthTextField.value)
    widthTextField.text = (MAX_DIMENSION_DP + 1).toString()
    pressEnter(widthTextField)
    assertEquals("error", widthTextField.getClientProperty(OUTLINE_PROPERTY))
  }

  @Test
  fun `px fields follow the size of a selected device`() = runInEdtAndGet {
    setupAndShowPanel()
    selectUnit(SdkConstants.UNIT_PX)

    setDifferentDevice()
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertEquals(configuration.deviceSizePx(), DeviceSize(widthTextField.value, heightTextField.value))
  }

  @Test
  fun `px limits follow the density of a selected device`() = runInEdtAndGet {
    setupAndShowPanel()
    selectUnit(SdkConstants.UNIT_PX)
    val otherDpiDevice = configuration.settings.devices.first { it.dpi() != null && it.dpi() != configuration.dpi() }
    val otherDpi = otherDpiDevice.dpi()!!

    configuration.setDevice(otherDpiDevice, true)
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertEquals(otherDpi, configuration.dpi())
    for (field in listOf(widthTextField, heightTextField)) {
      assertEquals(maxOf(1, ConversionUtil.dpToPx(1, otherDpi)), field.minValue)
      assertEquals(ConversionUtil.dpToPx(MAX_DIMENSION_DP, otherDpi), field.maxValue)
    }
    assertEquals(configuration.deviceSizePx(), DeviceSize(widthTextField.value, heightTextField.value))
  }

  @Test
  fun `switching the unit drops invalid input`() = runInEdtAndGet {
    setupAndShowPanel()
    heightTextField.text = "0"
    pressEnter(heightTextField)
    assertEquals("error", heightTextField.getClientProperty(OUTLINE_PROPERTY))

    selectUnit(SdkConstants.UNIT_PX)

    assertNull(heightTextField.getClientProperty(OUTLINE_PROPERTY))
    assertEquals(configuration.deviceSizePx(), DeviceSize(widthTextField.value, heightTextField.value))
    assertFalse(resizePanel.hasBeenResized)
  }

  @Test
  fun `switching the unit does not resize the preview`() = runInEdtAndGet {
    setupAndShowPanel()
    val device = configuration.cachedDevice
    val sizePx = configuration.deviceSizePx()

    selectUnit(SdkConstants.UNIT_PX)
    loseFocus(widthTextField)
    loseFocus(heightTextField)
    selectUnit(SdkConstants.UNIT_DP)
    loseFocus(widthTextField)

    assertEquals(device, configuration.cachedDevice)
    assertEquals(sizePx, configuration.deviceSizePx())
    assertFalse(resizePanel.hasBeenResized)
  }

  @Test
  fun `values typed before switching the unit are applied`() = runInEdtAndGet {
    setupAndShowPanel()
    val dpi = configuration.dpi()

    // Typed values are committed when the field loses focus to the unit combo box, before the unit changes.
    widthTextField.text = "500"
    loseFocus(widthTextField)
    selectUnit(SdkConstants.UNIT_PX)

    assertEquals(500, configuration.deviceSizeDp().width)
    assertEquals(ConversionUtil.dpToPx(500, dpi), widthTextField.value)
    assertTrue(resizePanel.hasBeenResized)
  }

  @Test
  fun `the unit is remembered by new panels`() = runInEdtAndGet {
    setupAndShowPanel()
    selectUnit(SdkConstants.UNIT_PX)
    assertEquals(DimUnit.px.name, PropertiesComponent.getInstance().getValue(RESIZE_PANEL_UNIT_PROPERTY))

    val (newPanel, newFakeUi) = createPanel()
    newPanel.setSceneManager(sceneManager)
    newPanel.isVisible = true
    @Suppress("DEPRECATION") newFakeUi.updateToolbars()
    newFakeUi.layoutAndDispatchEvents()

    assertEquals(SdkConstants.UNIT_PX, newFakeUi.getComponent<JComboBox<*>>().selectedItem.toString())
    val newFields = newFakeUi.findAllComponents<IntegerField>()
    assertEquals(configuration.deviceSizePx(), DeviceSize(newFields[0].value, newFields[1].value))

    // Back to the default, which is not stored.
    selectUnit(SdkConstants.UNIT_DP)
    assertNull(PropertiesComponent.getInstance().getValue(RESIZE_PANEL_UNIT_PROPERTY))
  }

  @Test
  fun `px limits follow the density while a field has an error`() = runInEdtAndGet {
    setupAndShowPanel()
    selectUnit(SdkConstants.UNIT_PX)
    val dpi = configuration.dpi()
    val higherDpiDevice = configuration.settings.devices.first { (it.dpi() ?: 0) > dpi }
    val higherDpi = higherDpiDevice.dpi()!!
    val maxPx = ConversionUtil.dpToPx(MAX_DIMENSION_DP, dpi)

    // Above the px limit of the current device, but within the limit of the denser device.
    widthTextField.text = (maxPx + 1).toString()
    pressEnter(widthTextField)
    assertEquals("error", widthTextField.getClientProperty(OUTLINE_PROPERTY))

    // The fields are not overwritten while they have errors, but their limits follow the configuration.
    configuration.setDevice(higherDpiDevice, true)
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertEquals(higherDpi, configuration.dpi())
    for (field in listOf(widthTextField, heightTextField)) {
      assertEquals(ConversionUtil.dpToPx(MAX_DIMENSION_DP, higherDpi), field.maxValue)
    }
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
  }

  @Test
  fun `revert in px shows the original size in px`() = runInEdtAndGet {
    setupAndShowPanel()
    val originalPx = configuration.deviceSizePx()
    selectUnit(SdkConstants.UNIT_PX)
    changeWidthTextField(1001)
    assertEquals(1001, configuration.deviceSizePx().width)

    revert()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertFalse(resizePanel.hasBeenResized)
    assertEquals(originalPx, configuration.deviceSizePx())
    assertEquals(originalPx, DeviceSize(widthTextField.value, heightTextField.value))
    assertEquals(SdkConstants.UNIT_PX, unitComboBox.selectedItem.toString())
  }

  @Test
  fun `px fields show sizes changed outside the panel`() = runInEdtAndGet {
    setupAndShowPanel()
    selectUnit(SdkConstants.UNIT_PX)

    // E.g. dragging the resize handle of the preview.
    configuration.updateScreenSize(777, 1333)
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertEquals(DeviceSize(777, 1333), DeviceSize(widthTextField.value, heightTextField.value))
  }

  @Test
  fun `px fields accept rounded minimum size and keep updating on later resizes`() = runInEdtAndGet {
    setupAndShowPanel()
    val roundingDevice =
      configuration.settings.devices.first { device ->
        val dpi = device.dpi() ?: return@first false
        ConversionUtil.dpToPx(MIN_DIMENSION_DP, dpi) > maxOf(1, MIN_DIMENSION_DP * dpi / Density.DEFAULT_DENSITY)
      }
    configuration.setDevice(roundingDevice, true)
    selectUnit(SdkConstants.UNIT_PX)
    val minPx = maxOf(1, ConversionUtil.dpToPx(MIN_DIMENSION_DP, configuration.dpi()))

    configuration.updateScreenSize(minPx, minPx)
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertEquals(DeviceSize(minPx, minPx), DeviceSize(widthTextField.value, heightTextField.value))
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertNull(heightTextField.getClientProperty(OUTLINE_PROPERTY))

    configuration.updateScreenSize(200, 400)
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertEquals(DeviceSize(200, 400), DeviceSize(widthTextField.value, heightTextField.value))
  }

  @Test
  fun `landscape px sizes keep width and height`() = runInEdtAndGet {
    setupAndShowPanel()
    selectUnit(SdkConstants.UNIT_PX)
    val heightPx = configuration.deviceSizePx().height

    changeWidthTextField(heightPx + 101)

    assertEquals(DeviceSize(heightPx + 101, heightPx), configuration.deviceSizePx())
    assertEquals(DeviceSize(heightPx + 101, heightPx), DeviceSize(widthTextField.value, heightTextField.value))
  }

  @Test
  fun `commitPendingEdits applies typed px values`() = runInEdtAndGet {
    setupAndShowPanel()
    selectUnit(SdkConstants.UNIT_PX)

    widthTextField.text = "999"
    assertTrue(resizePanel.commitPendingEdits())
    assertEquals(999, configuration.deviceSizePx().width)

    widthTextField.text = ""
    assertFalse(resizePanel.commitPendingEdits())
    assertEquals(999, configuration.deviceSizePx().width)
  }

  @Test
  fun `px fields of a high density device show the maximum value completely`() = runInEdtAndGet {
    setupAndShowPanel()
    // A density at which the px limit has five digits.
    val highDensityDevice =
      configuration.settings.devices.first {
        ConversionUtil.dpToPx(MAX_DIMENSION_DP, it.dpi() ?: 0) >= 10000
      }
    configuration.setDevice(highDensityDevice, true)
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    selectUnit(SdkConstants.UNIT_PX)
    fakeUi.layoutAndDispatchEvents()
    val maxPx = ConversionUtil.dpToPx(MAX_DIMENSION_DP, configuration.dpi())
    assertEquals(maxPx, widthTextField.maxValue)

    val field = widthTextField
    field.setUI(DarculaTextFieldUI())
    field.text = maxPx.toString()
    field.size = field.preferredSize
    val textEnd = field.modelToView2D(field.document.length).x
    val layout = "text end $textEnd, width ${field.width}, insets ${field.insets}, margin ${field.margin}"
    assertTrue("End of '${field.text}' is cut off: $layout", textEnd + 1 <= field.width - field.insets.right - field.margin.right)
  }

  private fun findAndPerformDeviceMenuAction(predicate: (AnAction) -> Boolean) {
    fakeUi.clickOn(devicePicker)
    fakeUi.layoutAndDispatchEvents()
    val popupMenu = popupRule.popupContents
    assertNotNull("Popup menu not found", popupMenu)
    val actionMenuItem = popupMenu!!.findDescendant<ActionMenuItem> { predicate(it.anAction) }
    assertNotNull("Action not found in popup", actionMenuItem)
    performAction(actionMenuItem!!.anAction)
    popupRule.mockPopup.hide()
    // JBPopupMenu has a Timer that is stopped when made invisible. If not stopped,
    // checkJavaSwingTimersAreDisposed() will throw in some
    // other test.
    popupMenu.isVisible = false
  }

  private fun performAction(action: AnAction) {
    val dataContext = DataManager.getInstance().getDataContext(resizePanel)
    val event = TestActionEvent.createTestEvent(dataContext)
    action.actionPerformed(event)
  }

  private fun setDifferentDevice(deviceToAvoid: Device? = null): Device {
    val currentDevice = deviceToAvoid ?: configuration.device!!
    var selectedDevice: Device? = null
    findAndPerformDeviceMenuAction { action ->
      val setDeviceAction = action as? SetDeviceAction
      if (setDeviceAction != null && setDeviceAction.device.id != currentDevice.id) {
        selectedDevice = setDeviceAction.device
        true
      } else {
        false
      }
    }
    return selectedDevice!!
  }

  @Test
  fun `revert button reverts changes and keeps panel visible`() = runInEdtAndGet {
    val initialDevice = configuration.device!!
    val initialDeviceState = configuration.deviceState!!
    setupAndShowPanel()
    setDifferentDevice(initialDevice)
    assertTrue(resizePanel.hasBeenResized)
    assertNotEquals(initialDevice, configuration.device)

    revert()

    assertTrue(resizePanel.isVisible)
    assertFalse(resizePanel.hasBeenResized)
    assertEquals(initialDevice, configuration.device)
    assertEquals(initialDeviceState, configuration.deviceState)
  }

  @Test
  fun `reverting to original from dropdown reverts changes`() = runInEdtAndGet {
    val initialDevice = configuration.device!!
    setupAndShowPanel()
    setDifferentDevice(initialDevice)
    revertToOriginal()
    assertFalse(resizePanel.hasBeenResized)
    assertEquals(initialDevice, configuration.device)
  }

  @Test
  fun `selecting device from dropdown sets needsInflation`() = runInEdtAndGet {
    setupAndShowPanel()
    sceneManager.sceneRenderConfiguration.needsInflation.set(false)
    assertFalse(sceneManager.sceneRenderConfiguration.needsInflation.get())
    setDifferentDevice()
    assertTrue(sceneManager.sceneRenderConfiguration.needsInflation.get())
  }

  @Test
  fun `reverting to original sets needsInflation`() = runInEdtAndGet {
    setupAndShowPanel()
    setDifferentDevice()
    sceneManager.sceneRenderConfiguration.needsInflation.set(false)
    assertFalse(sceneManager.sceneRenderConfiguration.needsInflation.get())
    revertToOriginal()
    assertTrue(sceneManager.sceneRenderConfiguration.needsInflation.get())
  }

  @Test
  fun `changing dimensions sets device to custom`() = runInEdtAndGet {
    val newDevice = setupAndShowPanel()
    assertDevicePickerText(newDevice.displayName)

    changeWidthTextField(widthTextField.value + 1)

    assertEquals("Custom", configuration.device!!.displayName)
    assertDevicePickerText("Custom")
  }

  @Test
  fun `device to custom to device`() = runInEdtAndGet {
    val initialDevice = setupAndShowPanel()

    // 1. Select a device
    val firstDevice = setDifferentDevice()
    assertEquals(firstDevice.id, configuration.device!!.id)
    assertNotEquals(initialDevice.id, configuration.device!!.id)

    // 2. Change dimensions (should set device to "Custom")
    changeWidthTextField(widthTextField.value + 10)
    assertEquals("Custom", configuration.device!!.displayName)

    // 3. Select another device
    val secondDevice = setDifferentDevice(firstDevice)
    assertEquals(secondDevice.id, configuration.device!!.id)
    assertNotEquals(firstDevice.id, configuration.device!!.id)
  }

  @Test
  fun `custom dimensions then revert`() = runInEdtAndGet {
    val initialDevice = setupAndShowPanel()
    changeWidthTextField(widthTextField.value + 10)
    assertNotEquals(initialDevice.id, configuration.device?.id)
    assertEquals("Custom", configuration.device!!.displayName)

    revert()

    assertTrue(resizePanel.isVisible)
    assertFalse(resizePanel.hasBeenResized)
    assertEquals(initialDevice.id, configuration.device!!.id)
  }

  @Test
  fun `device to custom then revert`() = runInEdtAndGet {
    val initialDevice = setupAndShowPanel()
    setDifferentDevice()
    changeWidthTextField(widthTextField.value + 10)
    assertNotEquals(initialDevice.id, configuration.device?.id)
    assertEquals("Custom", configuration.device!!.displayName)

    revert()

    assertTrue(resizePanel.isVisible)
    assertFalse(resizePanel.hasBeenResized)
    assertEquals(initialDevice.id, configuration.device!!.id)
  }

  @Test
  fun `invalid then valid dimensions`() = runInEdtAndGet {
    setupAndShowPanel()
    val initialWidth = widthTextField.value
    val initialHeight = heightTextField.value

    // Set invalid width
    widthTextField.text = "0"
    loseFocus(widthTextField)
    // Should revert
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertNull(heightTextField.getClientProperty(OUTLINE_PROPERTY))
    assertEquals(initialWidth, configuration.deviceSizeDp().width)
    assertEquals(initialHeight, configuration.deviceSizeDp().height)

    // Set invalid height
    heightTextField.text = "9999"
    loseFocus(heightTextField)
    // Should revert
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertNull(heightTextField.getClientProperty(OUTLINE_PROPERTY))
    assertEquals(initialWidth, configuration.deviceSizeDp().width)
    assertEquals(initialHeight, configuration.deviceSizeDp().height)

    // Set valid width
    val newWidth = initialWidth + 50
    changeWidthTextField(newWidth)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))

    // Set valid height
    val newHeight = initialHeight + 50
    changeHeightTextField(newHeight)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertNull(heightTextField.getClientProperty(OUTLINE_PROPERTY))
    assertEquals(newWidth, configuration.deviceSizeDp().width)
    assertEquals(newHeight, configuration.deviceSizeDp().height)
  }

  @Test
  fun `verify custom dimensions applied`() = runInEdtAndGet {
    setupAndShowPanel()
    val newWidth = 1600
    val newHeight = 400
    changeWidthTextField(newWidth)
    changeHeightTextField(newHeight)

    val (width, height) = configuration.deviceSizeDp()
    assertEquals(newWidth, width)
    assertEquals(newHeight, height)
  }

  @Test
  fun `select reference device`() = runInEdtAndGet {
    setupAndShowPanel()
    // Find a reference device to select
    val referenceDevice = configuration.settings.devices.first { isReferenceDevice(it) }
    findAndPerformDeviceMenuAction { action -> (action as? SetDeviceAction)?.device?.id == referenceDevice.id }

    assertEquals(referenceDevice.id, configuration.device!!.id)
    assertDevicePickerText(referenceDevice.displayName)
  }

  @Test
  fun `clearing dimension fields reverts on focus lost`() = runInEdtAndGet {
    setupAndShowPanel()
    val initialWidth = widthTextField.value
    val initialHeight = heightTextField.value

    widthTextField.text = ""
    loseFocus(widthTextField)
    assertEquals(initialWidth.toString(), widthTextField.text)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertEquals(initialWidth, configuration.deviceSizeDp().width)
    assertEquals(initialHeight, configuration.deviceSizeDp().height)

    heightTextField.text = ""
    loseFocus(heightTextField)
    assertEquals(initialHeight.toString(), heightTextField.text)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertNull(heightTextField.getClientProperty(OUTLINE_PROPERTY))
    // Configuration should not have changed
    assertEquals(initialWidth, configuration.deviceSizeDp().width)
    assertEquals(initialHeight, configuration.deviceSizeDp().height)
  }

  @Test
  fun `device to custom to same device`() = runInEdtAndGet {
    setupAndShowPanel()

    // Change to a different device first
    val firstDevice = setDifferentDevice()
    assertDevicePickerText(firstDevice.displayName)

    // Now change the dimensions, which should set the device to "Custom"
    changeWidthTextField(widthTextField.value + 1)
    assertDevicePickerText("Custom")

    // Now, select the same device as before
    findAndPerformDeviceMenuAction { action -> (action as? SetDeviceAction)?.device?.id == firstDevice.id }

    // Check that the device is now back to the selected device
    assertEquals(firstDevice.id, configuration.device!!.id)
    assertDevicePickerText(firstDevice.displayName)
  }

  @Test
  fun `invalid value is reverted on focus lost`() = runInEdtAndGet {
    setupAndShowPanel()
    val invalidValue = "9999" // Larger than MAXIMUM_SIZE_DP
    widthTextField.text = invalidValue
    loseFocus(widthTextField)
    val (initialWidth, _) = configuration.deviceSizeDp()
    assertEquals(initialWidth.toString(), widthTextField.text)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
  }

  @Test
  fun `ui does not update from config if field has error`() = runInEdtAndGet {
    setupAndShowPanel()
    val invalidValue = "99999"
    widthTextField.text = invalidValue
    loseFocus(widthTextField)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))

    // Simulate an external change to the configuration
    val newDevice = findDifferentDevice(configuration.device)
    configuration.setDevice(newDevice, false)

    assertNotEquals(invalidValue, widthTextField.text)
  }

  @Test
  fun `invalid value is kept on press enter`() = runInEdtAndGet {
    setupAndShowPanel()
    val invalidValue = "0" // Smaller than MINIMUM_SIZE_DP
    heightTextField.text = invalidValue
    pressEnter(heightTextField)
    assertEquals(invalidValue, heightTextField.text)
    assertEquals("error", heightTextField.getClientProperty(OUTLINE_PROPERTY))
  }

  @Test
  fun `dimension fields only accept digits`() = runInEdtAndGet {
    setupAndShowPanel()
    val initialWidth = widthTextField.text

    // Test inserting non-digits
    widthTextField.document.insertString(0, "abc", null)
    assertEquals(initialWidth, widthTextField.text)

    // Test inserting digits
    widthTextField.text = "" // Clear it first
    widthTextField.document.insertString(0, "123", null)
    assertEquals("123", widthTextField.text)
  }

  @Test
  fun `fields with errors are reverted on focus lost`() = runInEdtAndGet {
    setupAndShowPanel()
    val (initialWidth, initialHeight) = configuration.deviceSizeDp()
    val unrelatedComponent = JButton()
    (fakeUi.root as JPanel).add(unrelatedComponent)

    // Test width field
    widthTextField.text = ""
    loseFocus(widthTextField)
    assertEquals(initialWidth.toString(), widthTextField.text)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))

    // Test height field
    heightTextField.text = "0"
    loseFocus(heightTextField)
    assertEquals(initialHeight.toString(), heightTextField.text)
    assertNull(heightTextField.getClientProperty(OUTLINE_PROPERTY))

    // Test both fields, losing focus from width
    widthTextField.text = ""
    heightTextField.text = ""
    loseFocus(widthTextField)
    assertEquals(initialWidth.toString(), widthTextField.text)
    assertEquals(initialHeight.toString(), heightTextField.text)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertNull(heightTextField.getClientProperty(OUTLINE_PROPERTY))

    // Test both fields, losing focus from height
    widthTextField.text = ""
    heightTextField.text = ""
    loseFocus(heightTextField)
    assertEquals(initialWidth.toString(), widthTextField.text)
    assertEquals(initialHeight.toString(), heightTextField.text)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
    assertNull(heightTextField.getClientProperty(OUTLINE_PROPERTY))
  }

  private fun Device.dpi(): Int? = defaultHardware.screen?.pixelDensity?.dpiValue

  private fun findDifferentDevice(device: Device?): Device {
    return configuration.settings.devices.first { it.id != device?.id }
  }

  private val devicePicker: ActionButtonWithText
    get() = fakeUi.getComponent { it.action is ResizePanel.DevicePickerAction }

  private val widthTextField: IntegerField
    get() = fakeUi.findAllComponents<IntegerField>()[0]

  private val heightTextField: IntegerField
    get() = fakeUi.findAllComponents<IntegerField>()[1]

  private val unitComboBox: JComboBox<*>
    get() = fakeUi.getComponent<JComboBox<*>>()

  private fun selectUnit(unit: String) {
    val comboBox = unitComboBox
    comboBox.selectedIndex = (0 until comboBox.itemCount).single { comboBox.getItemAt(it).toString() == unit }
  }

  private fun assertDevicePickerText(expected: String) {
    val dataContext = DataManager.getInstance().getDataContext(resizePanel)
    val event = TestActionEvent.createTestEvent(dataContext)
    devicePicker.action.update(event)
    assertEquals(expected, event.presentation.text)
  }

  private fun loseFocus(component: JComponent) {
    val focusEvent = FocusEvent(component, FocusEvent.FOCUS_LOST, false, null)
    component.focusListeners.forEach { it.focusLost(focusEvent) }
  }

  private fun pressEnter(component: JTextField) {
    val actionEvent = ActionEvent(component, ActionEvent.ACTION_PERFORMED, null)
    component.actionListeners.forEach { it.actionPerformed(actionEvent) }
  }

  private fun changeWidthTextField(newValue: Int) {
    widthTextField.value = newValue
    loseFocus(widthTextField)
  }

  private fun changeHeightTextField(newValue: Int) {
    heightTextField.value = newValue
    loseFocus(heightTextField)
  }

  private fun revertToOriginal() {
    findAndPerformDeviceMenuAction { it.templateText == "Original" }
  }

  private fun revert() {
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()
    val revertToolbar = fakeUi.findComponent<ActionToolbar> { it.actions.firstOrNull() is ResizePanel.RevertAction }
    assertNotNull(revertToolbar)
    revertToolbar!!.actions.single().actionPerformed(TestActionEvent.createTestEvent())
  }

  private fun setupAndShowPanel(): Device {
    resizePanel.setSceneManager(sceneManager)
    // Make panel visible by changing device
    val initialDevice = configuration.device!!
    resizePanel.isVisible = true

    // Update the toolbars to ensure the components are created and visible
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()
    return initialDevice
  }

  @Test
  fun `hasBeenResized flag is correctly managed`() = runInEdtAndGet {
    setupAndShowPanel()
    assertFalse(resizePanel.hasBeenResized)
    assertFalse(resizePanel.isCustomSized)

    // Resize by changing device
    setDifferentDevice()
    assertTrue(resizePanel.hasBeenResized)
    assertFalse(resizePanel.isCustomSized)

    // Revert and check
    revert()
    assertFalse(resizePanel.hasBeenResized)
    assertFalse(resizePanel.isCustomSized)

    // Resize by changing width
    changeWidthTextField(widthTextField.value + 10)
    assertTrue(resizePanel.hasBeenResized)
    assertTrue(resizePanel.isCustomSized)

    // Selecting a preset device after custom dimensions clears isCustomSized while keeping hasBeenResized
    setDifferentDevice()
    assertTrue(resizePanel.hasBeenResized)
    assertFalse(resizePanel.isCustomSized)

    // Revert and check
    revert()
    assertFalse(resizePanel.hasBeenResized)
    assertFalse(resizePanel.isCustomSized)

    // Resize by changing height
    changeHeightTextField(heightTextField.value + 10)
    assertTrue(resizePanel.hasBeenResized)
    assertTrue(resizePanel.isCustomSized)
  }

  @Test
  fun `dimension inputs are hidden while the panel is cleared`() = runInEdtAndGet {
    setupAndShowPanel()
    assertTrue(resizePanel.isEnabled)
    assertTrue(fakeUi.findAllComponents<IntegerField>().any { fakeUi.isShowing(it) })

    // A preview refresh clears the panel until the new render finishes.
    resizePanel.clear()
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertFalse(resizePanel.isEnabled)
    assertTrue(fakeUi.findAllComponents<IntegerField>().none { fakeUi.isShowing(it) })

    // After the render, the scene manager is set again and the inputs come back.
    resizePanel.setSceneManager(sceneManager)
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertTrue(resizePanel.isEnabled)
    assertTrue(fakeUi.findAllComponents<IntegerField>().any { fakeUi.isShowing(it) })
    assertEquals(configuration.deviceSizeDp().width, widthTextField.value)
  }

  @Test
  fun `commitPendingEdits applies typed dimensions`() = runInEdtAndGet {
    setupAndShowPanel()
    val originalWidth = configuration.deviceSizeDp().width
    val newWidth = if (originalWidth == 321) 322 else 321

    // Type a value without pressing Enter or moving the focus away.
    widthTextField.text = newWidth.toString()
    assertEquals(originalWidth, configuration.deviceSizeDp().width)

    assertTrue(resizePanel.commitPendingEdits())
    assertEquals(newWidth, configuration.deviceSizeDp().width)

    // Invalid values are not applied.
    widthTextField.text = ""
    assertFalse(resizePanel.commitPendingEdits())
    assertEquals(newWidth, configuration.deviceSizeDp().width)
  }

  @Test
  fun `automotive ultrawide width is correctly set`() = runInEdtAndGet {
    setupAndShowPanel()

    // Width > 2000 (Automotive Ultrawide is ~2603 dp)
    val ultrawideDevice =
      configuration.settings.devices.find { it.id == "automotive_ultrawide" }
        ?: throw AssertionError("Automotive Ultrawide device not found. Available: ${configuration.settings.devices.map { it.id }}")

    configuration.setDevice(ultrawideDevice, true)
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertEquals(2603, widthTextField.value)
  }

  @Test
  fun `verify leading zeros are removed`() = runInEdtAndGet {
    setupAndShowPanel()

    // Step 1: Enter "01" (valid, 1 dp)
    widthTextField.text = "01"
    pressEnter(widthTextField)

    // Verify it updated to 1
    assertEquals(1, configuration.deviceSizeDp().width)
    assertEquals("1", widthTextField.text)
    assertNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))

    // Step 2: Delete "1"
    widthTextField.document.remove(0, 1)
    assertEquals("", widthTextField.text)

    pressEnter(widthTextField)
    assertNotEquals(0, configuration.deviceSizeDp().width)
  }

  @Test
  fun `panel is enabled even when cachedDeviceState is initially null`() {
    val resizePanel = ResizePanel(projectRule.testRootDisposable)
    configuration.startBulkEditing()
    configuration.setEffectiveDevice(null, null)
    assertNull(configuration.cachedDevice)
    assertNull(configuration.cachedDeviceState)

    resizePanel.setSceneManager(sceneManager)
    configuration.finishBulkEditing()
    // The panel state is updated on the EDT.
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertNotNull(configuration.cachedDeviceState)
    assertTrue(resizePanel.isEnabled)
  }

  @Test
  fun `selecting tv or automotive device clears phone cutout and updates uiMode`() = runInEdtAndGet {
    val pixel9 = configuration.settings.devices.first { it.id == "pixel_9" }
    val customPixel9 =
      Device.Builder(pixel9)
        .apply {
          setId(Configuration.CUSTOM_DEVICE_ID)
          setName("Custom")
        }
        .build()
    configuration.setDevice(customPixel9, false)
    configuration.useDeviceForCutout("pixel_9")
    configuration.cutoutOverlay = com.android.tools.res.FrameworkOverlay.CUTOUT_HOLE
    configuration.uiMode = com.android.resources.UiMode.NORMAL

    setupAndShowPanel()
    assertTrue(configuration.overlays.contains(com.android.tools.res.FrameworkOverlay.PIXEL_9))
    assertEquals(com.android.tools.res.FrameworkOverlay.CUTOUT_HOLE, configuration.cutoutOverlay)
    assertEquals(com.android.resources.UiMode.NORMAL, configuration.uiMode)

    // Switch from Phone (Pixel 9) to Television
    sceneManager.sceneRenderConfiguration.needsInflation.set(false)
    val tvDevice = configuration.settings.devices.first { Device.isTv(it) }
    findAndPerformDeviceMenuAction { action -> (action as? SetDeviceAction)?.device?.id == tvDevice.id }

    assertTrue(sceneManager.sceneRenderConfiguration.needsInflation.get())
    assertEquals(tvDevice.id, configuration.device!!.id)
    assertEquals(com.android.tools.res.FrameworkOverlay.CUTOUT_NONE, configuration.cutoutOverlay)
    assertFalse(configuration.overlays.contains(com.android.tools.res.FrameworkOverlay.PIXEL_9))
    assertEquals(com.android.resources.UiMode.TELEVISION, configuration.uiMode)
    assertEquals(com.android.resources.UiMode.TELEVISION, configuration.fullConfig.uiModeQualifier?.value)
    assertTrue(resizePanel.hasBeenResized)

    // Switch to Automotive
    sceneManager.sceneRenderConfiguration.needsInflation.set(false)
    val autoDevice = configuration.settings.devices.first { Device.isAutomotive(it) }
    findAndPerformDeviceMenuAction { action -> (action as? SetDeviceAction)?.device?.id == autoDevice.id }

    assertTrue(sceneManager.sceneRenderConfiguration.needsInflation.get())
    assertEquals(autoDevice.id, configuration.device!!.id)
    assertEquals(com.android.tools.res.FrameworkOverlay.CUTOUT_NONE, configuration.cutoutOverlay)
    assertFalse(configuration.overlays.contains(com.android.tools.res.FrameworkOverlay.PIXEL_9))
    assertEquals(com.android.resources.UiMode.CAR, configuration.uiMode)
    assertEquals(com.android.resources.UiMode.CAR, configuration.fullConfig.uiModeQualifier?.value)
    assertTrue(resizePanel.hasBeenResized)

    // Revert to Original (Custom Pixel 9) and verify cutout and uiMode are restored
    sceneManager.sceneRenderConfiguration.needsInflation.set(false)
    revert()
    assertTrue(sceneManager.sceneRenderConfiguration.needsInflation.get())
    assertEquals(Configuration.CUSTOM_DEVICE_ID, configuration.device!!.id)
    assertEquals(com.android.tools.res.FrameworkOverlay.CUTOUT_HOLE, configuration.cutoutOverlay)
    assertTrue(configuration.overlays.contains(com.android.tools.res.FrameworkOverlay.PIXEL_9))
    assertEquals(com.android.resources.UiMode.NORMAL, configuration.uiMode)
    assertEquals(com.android.resources.UiMode.NORMAL, configuration.fullConfig.uiModeQualifier?.value)
    assertFalse(resizePanel.hasBeenResized)
  }

  @Test
  fun `concurrent setSceneManager calls attach the listeners once`() {
    // E.g. Focus mode binds the panel while a refresh that just finished binds it too, both on background threads.
    runInEdtAndWait { resizePanel.setSceneManager(sceneManager) }
    val expectedListeners = configuration.listeners()
    assertEquals(1, expectedListeners.count { it is ConfigurationResizeListener })

    val replacedListeners = mutableListOf<ConfigurationResizeListener>()
    repeat(50) { round ->
      if (round % 2 == 0) {
        // Exercises the !isSameElement branch.
        runInEdtAndWait { resizePanel.clear() }
      } else {
        // Exercises the isSameElement == true (detachListeners) branch and tracks the listener being replaced.
        replacedListeners += configuration.listeners().filterIsInstance<ConfigurationResizeListener>().single()
      }
      val start = CountDownLatch(1)
      val error = AtomicReference<Throwable>()
      val threads =
        List(2) {
          thread {
            try {
              start.await()
              resizePanel.setSceneManager(sceneManager)
            } catch (t: Throwable) {
              error.compareAndSet(null, t)
            }
          }
        }
      start.countDown()
      threads.forEach { it.join() }
      error.get()?.let { throw it }

      val listeners = configuration.listeners()
      val activeResizeListener = listeners.filterIsInstance<ConfigurationResizeListener>().single()
      assertFalse("Active listener in round $round should not be disposed", activeResizeListener.isDisposed())
      assertEquals("Resize listeners in round $round", 1, listeners.count { it is ConfigurationResizeListener })
      assertEquals("All listeners in round $round", expectedListeners.size, listeners.size)
    }

    assertTrue("Replaced listeners should all be disposed", replacedListeners.all { it.isDisposed() })

    // Verify clear() and dispose() leave the panel disabled and detached even after draining queued EDT updates.
    runInEdtAndWait {
      resizePanel.clear()
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
    assertFalse(resizePanel.isEnabled)
    assertEquals(0, configuration.listeners().count { it is ConfigurationResizeListener })

    runInEdtAndWait { Disposer.dispose(resizePanel) }
    resizePanel.setSceneManager(sceneManager)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
    assertFalse(resizePanel.isEnabled)
    assertEquals(0, configuration.listeners().count { it is ConfigurationResizeListener })
  }

  /** The listeners attached to this [Configuration]. */
  private fun Configuration.listeners(): List<ConfigurationListener> {
    val listeners = Configuration::class.java.getDeclaredField("myListeners").apply { isAccessible = true }.get(this)
    val list = listeners.javaClass.getDeclaredField("listeners").apply { isAccessible = true }.get(listeners) as List<*>
    return list.filterIsInstance<ConfigurationListener>()
  }

  @Test
  fun `selecting a tv device renders at night unless the preview sets night bits`() = runInEdtAndGet {
    configuration.nightMode = NightMode.NOTNIGHT
    setupAndShowPanel()
    val tvDevice = configuration.settings.devices.first { Device.isTv(it) }
    val phoneDevice = configuration.settings.devices.first { it.id == "pixel_9" }

    // Like PreviewConfiguration.applyTo, TVs use the dark theme by default.
    resizePanel.selectDeviceForTest(tvDevice)
    assertEquals(NightMode.NIGHT, configuration.nightMode)
    // Other devices go back to the night mode of the original preview.
    resizePanel.selectDeviceForTest(phoneDevice)
    assertEquals(NightMode.NOTNIGHT, configuration.nightMode)

    resizePanel.selectDeviceForTest(tvDevice)
    revert()
    assertEquals(NightMode.NOTNIGHT, configuration.nightMode)
  }

  @Test
  fun `selecting a tv device keeps the night mode set by the preview`() = runInEdtAndGet {
    setPreviewElementConfiguration(PreviewConfiguration.cleanAndGet(uiMode = UiModeState.UI_MODE_NIGHT_NO))
    configuration.nightMode = NightMode.NOTNIGHT
    setupAndShowPanel()

    resizePanel.selectDeviceForTest(configuration.settings.devices.first { Device.isTv(it) })

    assertEquals(NightMode.NOTNIGHT, configuration.nightMode)
  }

  @Test
  fun `selecting a phone for a tv preview at night by default renders it with the light theme`() = runInEdtAndGet {
    val tvDevice = configuration.settings.devices.first { Device.isTv(it) }
    configuration.setDevice(tvDevice, false)
    configuration.uiMode = com.android.resources.UiMode.TELEVISION
    configuration.nightMode = NightMode.NIGHT
    setupAndShowPanel()

    resizePanel.selectDeviceForTest(configuration.settings.devices.first { it.id == "pixel_9" })
    assertEquals(NightMode.NOTNIGHT, configuration.nightMode)

    revert()
    assertEquals(NightMode.NIGHT, configuration.nightMode)
  }

  @Test
  fun `refreshing a preview resized to a tv keeps the night mode its edited uiMode sets`() = runInEdtAndGet {
    configuration.nightMode = NightMode.NOTNIGHT
    val initialDevice = setupAndShowPanel()
    val tvDevice = configuration.settings.devices.first { Device.isTv(it) }
    resizePanel.selectDeviceForTest(tvDevice)
    assertEquals(NightMode.NIGHT, configuration.nightMode)

    // The @Preview is edited to UI_MODE_NIGHT_NO, which overrides the night default of TVs.
    val refreshedConfiguration = refreshPreview(initialDevice, UiModeState.UI_MODE_NIGHT_NO, NightMode.NOTNIGHT)

    assertEquals(tvDevice.id, refreshedConfiguration.cachedDevice?.id)
    assertEquals(NightMode.NOTNIGHT, refreshedConfiguration.nightMode)
    // The night mode of the @Preview is kept on other devices too.
    resizePanel.selectDeviceForTest(configuration.settings.devices.first { it.id == "pixel_9" })
    assertEquals(NightMode.NOTNIGHT, refreshedConfiguration.nightMode)
    resizePanel.selectDeviceForTest(tvDevice)
    assertEquals(NightMode.NOTNIGHT, refreshedConfiguration.nightMode)
  }

  @Test
  fun `refreshing a resized preview edited to UI_MODE_NIGHT_YES renders it at night`() = runInEdtAndGet {
    configuration.nightMode = NightMode.NOTNIGHT
    val initialDevice = setupAndShowPanel()
    resizePanel.selectDeviceForTest(configuration.settings.devices.first { it.id == "pixel_9" })
    assertTrue(resizePanel.hasBeenResized)
    assertEquals(NightMode.NOTNIGHT, configuration.nightMode)

    val refreshedConfiguration = refreshPreview(initialDevice, UiModeState.UI_MODE_NIGHT_YES, NightMode.NIGHT)

    assertEquals("pixel_9", refreshedConfiguration.cachedDevice?.id)
    assertEquals(NightMode.NIGHT, refreshedConfiguration.nightMode)
  }

  @Test
  fun `refreshing a preview resized to a tv edited to remove its night bits renders it at night`() = runInEdtAndGet {
    setPreviewElementConfiguration(PreviewConfiguration.cleanAndGet(uiMode = UiModeState.UI_MODE_NIGHT_NO))
    configuration.nightMode = NightMode.NOTNIGHT
    val initialDevice = setupAndShowPanel()
    resizePanel.selectDeviceForTest(configuration.settings.devices.first { Device.isTv(it) })
    assertEquals(NightMode.NOTNIGHT, configuration.nightMode)

    // Without night bits, the TV default applies again.
    val refreshedConfiguration = refreshPreview(initialDevice, UNSET_UI_MODE_VALUE, NightMode.NOTNIGHT)

    assertEquals(NightMode.NIGHT, refreshedConfiguration.nightMode)
  }

  @Test
  fun `refreshing a tv preview resized to a phone edited to remove its night bits keeps the light theme`() = runInEdtAndGet {
    setPreviewElementConfiguration(PreviewConfiguration.cleanAndGet(uiMode = UiModeState.UI_MODE_NIGHT_NO))
    configuration.setDevice(configuration.settings.devices.first { Device.isTv(it) }, false)
    configuration.uiMode = com.android.resources.UiMode.TELEVISION
    configuration.nightMode = NightMode.NOTNIGHT
    val initialDevice = setupAndShowPanel()
    resizePanel.selectDeviceForTest(configuration.settings.devices.first { it.id == "pixel_9" })
    assertEquals(NightMode.NOTNIGHT, configuration.nightMode)

    // Without night bits, the TV preview is at night by default, but only because it is on a TV, so the phone keeps the light theme.
    val refreshedConfiguration = refreshPreview(initialDevice, UNSET_UI_MODE_VALUE, NightMode.NIGHT)

    assertEquals("pixel_9", refreshedConfiguration.cachedDevice?.id)
    assertEquals(NightMode.NOTNIGHT, refreshedConfiguration.nightMode)
    revert()
    assertEquals(NightMode.NIGHT, refreshedConfiguration.nightMode)
  }

  /**
   * Refreshes the preview as if its @Preview was edited to the `uiMode` value [previewUiMode]: like a refresh, the configuration of the new
   * model is on [baselineDevice], with its UI mode type and the night mode of the @Preview, [nightMode], then the resize overrides are
   * applied to it and the panel is bound to it.
   *
   * @return the configuration of the new model.
   */
  private fun refreshPreview(baselineDevice: Device, previewUiMode: Int, nightMode: NightMode): Configuration {
    val previewElement =
      SingleComposePreviewElementInstance.forTesting<Unit>(
        "PreviewMethod",
        configuration = PreviewConfiguration.cleanAndGet(uiMode = previewUiMode),
      )
    val refreshedModel =
      NlModelBuilderUtil.model(projectRule, "layout", "layout4.xml", ComponentDescriptor(SdkConstants.CLASS_COMPOSE_VIEW_ADAPTER)).build()
    refreshedModel.dataProvider =
      object : NlDataProvider(PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE) {
        override fun getData(dataId: String) = previewElement.takeIf { dataId == PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE.name }
      }
    val refreshedConfiguration = refreshedModel.configuration
    refreshedConfiguration.setDevice(baselineDevice, false)
    refreshedConfiguration.uiMode = getUiModeForDevice(baselineDevice)
    refreshedConfiguration.nightMode = nightMode
    val refreshedSceneManager = surface.addModelsWithoutRender(listOf(refreshedModel)).single()

    resizePanel.applyOverrides(refreshedSceneManager)
    resizePanel.setSceneManager(refreshedSceneManager)
    return refreshedConfiguration
  }

  /** Makes the model show a preview with the given [previewConfiguration], as if the @Preview declared it. */
  private fun setPreviewElementConfiguration(previewConfiguration: PreviewConfiguration) {
    val previewElement = SingleComposePreviewElementInstance.forTesting<Unit>("PreviewMethod", configuration = previewConfiguration)
    model.dataProvider =
      object : NlDataProvider(PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE) {
        override fun getData(dataId: String) = previewElement.takeIf { dataId == PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE.name }
      }
  }

  @Test
  fun `onBeforeRender disables panel but preserves resized state`() = runInEdtAndGet {
    val initialDevice = configuration.device!!
    setupAndShowPanel()
    val newDevice = setDifferentDevice(initialDevice)
    assertTrue(resizePanel.hasBeenResized)
    assertTrue(resizePanel.isEnabled)

    resizePanel.onBeforeRender()

    assertFalse(resizePanel.isEnabled)
    assertTrue(resizePanel.hasBeenResized)
    assertEquals(newDevice.id, configuration.device!!.id)
  }

  @Test
  fun `onAfterRenderCompleted does not enable panel if currentConfiguration is null`() = runInEdtAndGet {
    val unconfiguredPanel = ResizePanel(projectRule.testRootDisposable)
    assertFalse(unconfiguredPanel.isEnabled)

    unconfiguredPanel.onAfterRenderCompleted()
    assertFalse(unconfiguredPanel.isEnabled)

    // Also verify after clear()
    setupAndShowPanel()
    assertTrue(resizePanel.isEnabled)
    resizePanel.clear()
    assertFalse(resizePanel.isEnabled)

    resizePanel.onAfterRenderCompleted()
    assertFalse(resizePanel.isEnabled)
  }

  @Test
  fun `updateBaselineFromConfiguration and applyToConfiguration preserve user overrides`() = runInEdtAndGet {
    val initialDevice = configuration.device!!
    setupAndShowPanel()
    val newDevice = setDifferentDevice(initialDevice)
    configuration.cutoutOverlay = com.android.tools.res.FrameworkOverlay.CUTOUT_NONE
    configuration.uiMode = com.android.resources.UiMode.TELEVISION
    configuration.setTheme("@style/MyTestTheme")
    assertTrue(resizePanel.hasBeenResized)

    val previewElement = SingleComposePreviewElementInstance.forTesting<Unit>("PreviewMethod")
    val newModel =
      NlModelBuilderUtil.model(projectRule, "layout", "layout2.xml", ComponentDescriptor(SdkConstants.CLASS_COMPOSE_VIEW_ADAPTER)).build()
    newModel.dataProvider =
      object : NlDataProvider(PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE) {
        override fun getData(dataId: String) = previewElement.takeIf { dataId == PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE.name }
      }
    val newConfiguration = newModel.configuration
    val baselineDevice = newConfiguration.device!!
    val baselineTheme = newConfiguration.theme

    resizePanel.updateBaselineFromConfiguration(newConfiguration)
    resizePanel.applyToConfiguration(newConfiguration)

    assertEquals(newDevice.id, newConfiguration.device!!.id)
    assertEquals(com.android.tools.res.FrameworkOverlay.CUTOUT_NONE, newConfiguration.cutoutOverlay)
    assertEquals(com.android.resources.UiMode.TELEVISION, newConfiguration.uiMode)
    assertEquals("@style/MyTestTheme", newConfiguration.theme)

    val newSceneManager = surface.addModelsWithoutRender(listOf(newModel)).single()
    resizePanel.setSceneManager(newSceneManager)

    assertTrue(resizePanel.hasBeenResized)
    assertEquals(newDevice.id, newConfiguration.device!!.id)
    assertEquals(com.android.tools.res.FrameworkOverlay.CUTOUT_NONE, newConfiguration.cutoutOverlay)
    assertEquals(com.android.resources.UiMode.TELEVISION, newConfiguration.uiMode)
    assertEquals("@style/MyTestTheme", newConfiguration.theme)

    revert()
    assertFalse(resizePanel.hasBeenResized)
    assertEquals(baselineDevice.id, newConfiguration.device!!.id)
    assertEquals(baselineTheme, newConfiguration.theme)
  }

  @Test
  fun `setSceneManager clears state when preview element differs`() = runInEdtAndGet {
    val initialDevice = configuration.device!!
    setupAndShowPanel()
    setDifferentDevice(initialDevice)
    assertTrue(resizePanel.hasBeenResized)

    val differentElement = SingleComposePreviewElementInstance.forTesting<Unit>("DifferentMethod")
    val newModel =
      NlModelBuilderUtil.model(projectRule, "layout", "layout3.xml", ComponentDescriptor(SdkConstants.CLASS_COMPOSE_VIEW_ADAPTER)).build()
    newModel.dataProvider =
      object : NlDataProvider(PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE) {
        override fun getData(dataId: String) = differentElement.takeIf { dataId == PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE.name }
      }
    val newSceneManager = surface.addModelsWithoutRender(listOf(newModel)).single()
    resizePanel.setSceneManager(newSceneManager)

    assertFalse(resizePanel.hasBeenResized)
  }

  @Test
  fun `dimension fields are synced by the toolbar update, not by setSceneManager`() = runInEdtAndGet {
    setupAndShowPanel()
    val oldSize = configuration.deviceSizeDp()
    assertEquals(oldSize.width, widthTextField.value)
    assertEquals(oldSize.height, heightTextField.value)

    // Simulate a refresh of the same preview whose new configuration has a different size.
    val newSceneManager = createSceneManagerForSamePreviewWithDifferentSize("layout_refresh.xml")
    val newSize = newSceneManager.model.configuration.deviceSizeDp()
    resizePanel.onBeforeRender()
    resizePanel.setSceneManager(newSceneManager)
    resizePanel.onAfterRenderCompleted()

    // setSceneManager does not write the text fields itself.
    assertEquals(oldSize.width, widthTextField.value)
    assertEquals(oldSize.height, heightTextField.value)

    // The next toolbar update syncs them through DimensionInputsAction.updateCustomComponent.
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertEquals(newSize.width, widthTextField.value)
    assertEquals(newSize.height, heightTextField.value)
  }

  @Test
  fun `refreshing the same preview does not overwrite invalid input being edited`() = runInEdtAndGet {
    setupAndShowPanel()
    // Type an invalid value without committing it (no Enter, no focus lost), as if the user is still editing.
    val invalidValue = (MAX_DIMENSION_DP + 1).toString()
    widthTextField.text = invalidValue
    assertNotNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))

    val newSceneManager = createSceneManagerForSamePreviewWithDifferentSize("layout_refresh_editing.xml")
    resizePanel.onBeforeRender()
    resizePanel.setSceneManager(newSceneManager)
    resizePanel.onAfterRenderCompleted()
    @Suppress("DEPRECATION") fakeUi.updateToolbars()
    fakeUi.layoutAndDispatchEvents()

    assertEquals(invalidValue, widthTextField.text)
    assertNotNull(widthTextField.getClientProperty(OUTLINE_PROPERTY))
  }

  /**
   * Creates a [LayoutlibSceneManager] for the same preview element used in [setUp] (so [ResizePanel.setSceneManager] treats it as a refresh
   * of the focused preview) whose configuration uses a device with a different size than [configuration].
   */
  private fun createSceneManagerForSamePreviewWithDifferentSize(fileName: String): LayoutlibSceneManager {
    val previewElement = SingleComposePreviewElementInstance.forTesting<Unit>("PreviewMethod")
    val newModel =
      NlModelBuilderUtil.model(projectRule, "layout", fileName, ComponentDescriptor(SdkConstants.CLASS_COMPOSE_VIEW_ADAPTER)).build()
    newModel.dataProvider =
      object : NlDataProvider(PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE) {
        override fun getData(dataId: String) = previewElement.takeIf { dataId == PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE.name }
      }
    val newConfiguration = newModel.configuration
    val currentSize = configuration.deviceSizeDp()
    for (device in newConfiguration.settings.devices) {
      newConfiguration.setDevice(device, false)
      if (newConfiguration.deviceSizeDp() != currentSize) break
    }
    assertNotEquals(currentSize, newConfiguration.deviceSizeDp())
    return surface.addModelsWithoutRender(listOf(newModel)).single()
  }

  @Test
  fun `updateBaselineFromConfiguration and applyToConfiguration return early when same instance`() = runInEdtAndGet {
    setupAndShowPanel()
    setDifferentDevice()
    assertTrue(resizePanel.hasBeenResized)

    var deviceChangeFired = false
    val listener = ConfigurationListener { flags ->
      if ((flags and ConfigurationListener.CFG_DEVICE) != 0) {
        deviceChangeFired = true
      }
      true
    }
    configuration.addListener(listener)

    resizePanel.updateBaselineFromConfiguration(configuration)
    resizePanel.applyToConfiguration(configuration)

    assertFalse("Should return early on same configuration instance and not fire CFG_DEVICE", deviceChangeFired)
  }

  @Test
  fun `revert action is disabled when panel is not enabled`() = runInEdtAndGet {
    setupAndShowPanel()
    setDifferentDevice()
    assertTrue(resizePanel.hasBeenResized)

    val revertAction = resizePanel.RevertAction()
    val event = TestActionEvent.createTestEvent(DataManager.getInstance().getDataContext(resizePanel))
    revertAction.update(event)
    assertTrue(event.presentation.isEnabledAndVisible)

    resizePanel.onBeforeRender()
    revertAction.update(event)
    assertFalse(event.presentation.isEnabled)
  }

  @Test
  fun `applyOverrides applies user overrides and sets needsInflation when device changed`() = runInEdtAndGet {
    val initialDevice = configuration.device!!
    setupAndShowPanel()
    val newDevice = setDifferentDevice(initialDevice)
    assertTrue(resizePanel.hasBeenResized)

    val previewElement = SingleComposePreviewElementInstance.forTesting<Unit>("PreviewMethod")
    val refreshedModel =
      NlModelBuilderUtil.model(projectRule, "layout", "layout4.xml", ComponentDescriptor(SdkConstants.CLASS_COMPOSE_VIEW_ADAPTER)).build()
    refreshedModel.dataProvider =
      object : NlDataProvider(PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE) {
        override fun getData(dataId: String) = previewElement.takeIf { dataId == PSI_COMPOSE_PREVIEW_ELEMENT_INSTANCE.name }
      }
    val refreshedSceneManager = surface.addModelsWithoutRender(listOf(refreshedModel)).single()
    refreshedSceneManager.sceneRenderConfiguration.needsInflation.set(false)

    resizePanel.applyOverrides(refreshedSceneManager)

    assertEquals(newDevice.id, refreshedSceneManager.model.configuration.cachedDevice?.id)
    assertTrue(refreshedSceneManager.sceneRenderConfiguration.needsInflation.get())
  }

  @Test
  fun `device picker dropdown excludes AI Glasses for non-AI-Glasses previews and excludes non-glasses devices when baseline is AI Glasses`() =
    runInEdtAndGet {
      setupAndShowPanel()
      assertThat(Device.isAiGlasses(configuration.device)).isFalse()

      // 1. For a standard phone preview, open device dropdown and verify Display Glasses is not present
      fakeUi.clickOn(devicePicker)
      fakeUi.layoutAndDispatchEvents()
      val phonePopupMenu = popupRule.popupContents
      assertThat(phonePopupMenu).named("Popup menu not found").isNotNull()
      val phoneMenuItems = phonePopupMenu!!.findAllDescendants<ActionMenuItem>().map { it.text }.toList()
      popupRule.mockPopup.hide()
      phonePopupMenu.isVisible = false

      assertThat(phoneMenuItems.any { it.contains("Display Glasses") }).isFalse()
      assertThat(phoneMenuItems.any { it.contains("Medium Phone") || it.contains("Pixel") }).isTrue()

      // 2. Set an AI Glasses device as the baseline preview device and set the scene manager
      val aiGlassesDevice = createAiGlassesDevice()
      configuration.setEffectiveDevice(aiGlassesDevice, aiGlassesDevice.defaultState)
      resizePanel.clear()
      resizePanel.setSceneManager(sceneManager)

      // Open device dropdown for AI Glasses preview and verify Display Glasses is offered, but non-glasses devices are excluded
      fakeUi.clickOn(devicePicker)
      fakeUi.layoutAndDispatchEvents()
      val glassesPopupMenu = popupRule.popupContents
      assertThat(glassesPopupMenu).named("Popup menu not found").isNotNull()
      val glassesMenuItems = glassesPopupMenu!!.findAllDescendants<ActionMenuItem>().map { it.text }.toList()
      popupRule.mockPopup.hide()
      glassesPopupMenu.isVisible = false

      assertThat(glassesMenuItems.any { it.contains("Display Glasses") }).isTrue()
      assertThat(glassesMenuItems.any { it.contains("Medium Phone") || it.contains("Pixel") }).isFalse()
    }

  private fun createAiGlassesDevice(): Device {
    val baseDevice = configuration.settings.devices.first()
    return Device.Builder(baseDevice)
      .apply {
        setId("ai_glasses_device")
        setName("Display Glasses")
        setTagId(SystemImageTags.AI_GLASSES_TAG.id)
      }
      .build()
  }
}
