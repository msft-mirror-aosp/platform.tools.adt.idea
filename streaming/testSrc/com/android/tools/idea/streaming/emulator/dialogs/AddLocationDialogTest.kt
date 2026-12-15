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

import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.HeadlessDialogRule
import com.android.tools.adtui.swing.createModalDialogAndInteractWithIt
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBTextField
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import org.junit.Rule
import org.junit.Test

/** Tests for [AddLocationDialog]. */
@RunsInEdt
class AddLocationDialogTest {

  private val projectRule = ProjectRule()
  @get:Rule val ruleChain = RuleChain(projectRule, EdtRule(), HeadlessDialogRule())

  @Test
  fun testCoordinatesAndValidation() {
    val dialog = AddLocationDialog(emptyList())
    val dialogWrapper = dialog.createWrapper()
    createModalDialogAndInteractWithIt(dialogWrapper::show) { dlg ->
      val ui = FakeUi(dlg.rootPane, dlg.disposable)
      ui.layoutAndDispatchEvents()
      val citySearchField = ui.getComponent<JBTextField> { it.name == "citySearchField" }
      val latField = ui.getComponent<JBTextField> { it.name == "latitudeField" }
      val lonField = ui.getComponent<JBTextField> { it.name == "longitudeField" }
      val eleField = ui.getComponent<JBTextField> { it.name == "elevationField" }
      val okButton = dlg.rootPane.defaultButton

      // OK is disabled while coordinates are empty, and pressing Enter in the search field does nothing.
      assertThat(okButton.isEnabled).isFalse()
      ui.keyboard.setFocus(citySearchField)
      ui.keyboard.pressAndRelease(KeyEvent.VK_ENTER)
      assertThat(dlg.isShowing).isTrue()
      assertThat(okButton.isEnabled).isFalse()

      // Entering only latitude keeps OK disabled while longitude is still empty.
      latField.text = "37.4220"
      assertThat(okButton.isEnabled).isFalse()

      // Out-of-range latitude and invalid elevation keep OK disabled.
      latField.text = "95.0"
      lonField.text = "-122.0840"
      eleField.text = "not-a-number"
      assertThat(okButton.isEnabled).isFalse()

      // Out-of-range longitude keeps OK disabled.
      latField.text = "37.4220"
      lonField.text = "-181.0"
      eleField.text = "12.5"
      assertThat(okButton.isEnabled).isFalse()

      // Valid coordinates enable OK; invalid or out-of-range elevation disables it; blank and boundary elevations are valid.
      lonField.text = "-122.0840"
      assertThat(okButton.isEnabled).isTrue()
      for (invalidElevation in listOf("not-a-number", "-12001", "400000001", "1e300")) {
        eleField.text = invalidElevation
        assertThat(okButton.isEnabled).isFalse()
      }
      for (validElevation in listOf("", "-12000", "400000000")) {
        eleField.text = validElevation
        assertThat(okButton.isEnabled).isTrue()
      }

      // Clearing a required coordinate disables OK again.
      latField.text = ""
      assertThat(okButton.isEnabled).isFalse()

      // Valid coordinates with blank name succeed and default name to formatted coordinates.
      latField.text = "37.4220"
      eleField.text = "12.5"
      assertThat(okButton.isEnabled).isTrue()
      ui.clickOn(okButton)
    }

    assertThat(dialogWrapper.isOK).isTrue()
    val item = dialog.toSavedRouteItem()
    assertThat(item.name).isEqualTo("37.4220, -122.0840")
    assertThat(item.description).isEqualTo("37.4220, -122.0840")
    assertThat(item.durationSeconds).isEqualTo(0)
    assertThat(item.points).containsExactly(RoutePoint(37.4220, -122.0840, 12.5))
  }

  @Test
  fun testCoordinatePairPaste() {
    val dialog = AddLocationDialog(emptyList())
    val dialogWrapper = dialog.createWrapper()
    createModalDialogAndInteractWithIt(dialogWrapper::show) { dlg ->
      val ui = FakeUi(dlg.rootPane, dlg.disposable)
      ui.layoutAndDispatchEvents()
      val latField = ui.getComponent<JBTextField> { it.name == "latitudeField" }
      val lonField = ui.getComponent<JBTextField> { it.name == "longitudeField" }
      val nameField = ui.getComponent<JBTextField> { it.name == "nameField" }
      val okButton = dlg.rootPane.defaultButton

      // Invalid coordinate pairs do not split and keep OK disabled.
      for (invalidPair in listOf("91.0, 0.0", "0.0, 181.0", "1, 2, 3", "1 2 3", "NaN, 0.0")) {
        lonField.text = ""
        latField.text = invalidPair
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertThat(lonField.text).isEmpty()
        assertThat(okButton.isEnabled).isFalse()
      }

      // Typing a coordinate pair character-by-character does not split and keeps OK disabled.
      latField.text = ""
      lonField.text = ""
      for (ch in "37.4, -122.0") {
        latField.document.insertString(latField.document.length, ch.toString(), null)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      }
      assertThat(latField.text).isEqualTo("37.4, -122.0")
      assertThat(lonField.text).isEmpty()
      assertThat(okButton.isEnabled).isFalse()

      // Whitespace-separated coordinate pair also splits automatically on paste.
      lonField.text = ""
      latField.text = "37.4220  -122.0840"
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(latField.text).isEqualTo("37.4220")
      assertThat(lonField.text).isEqualTo("-122.0840")
      assertThat(okButton.isEnabled).isTrue()

      // Valid "lat, lon" pair splits automatically into both fields on paste, preserving full precision and custom name.
      latField.text = "48.8566143, 2.3522219"
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(latField.text).isEqualTo("48.8566143")
      assertThat(lonField.text).isEqualTo("2.3522219")
      assertThat(okButton.isEnabled).isTrue()
      nameField.text = "Eiffel Tower"
      ui.clickOn(okButton)
    }

    assertThat(dialogWrapper.isOK).isTrue()
    val item = dialog.toSavedRouteItem()
    assertThat(item.name).isEqualTo("Eiffel Tower")
    assertThat(item.description).isEqualTo("48.8566, 2.3522")
    assertThat(item.points).containsExactly(RoutePoint(48.8566143, 2.3522219, 0.0))
  }

  @Test
  fun testCitySearchAndSelection() {
    val dialog = AddLocationDialog(OfflineWorldMap.loadedMapData.cities)
    val dialogWrapper = dialog.createWrapper()
    createModalDialogAndInteractWithIt(dialogWrapper::show) { dlg ->
      val ui = FakeUi(dlg.rootPane, dlg.disposable)
      ui.layoutAndDispatchEvents()
      val citySearchField = ui.getComponent<JBTextField> { it.name == "citySearchField" }
      @Suppress("UNCHECKED_CAST") val cityList = ui.getComponent<JBList<OfflineWorldMap.WorldCity>> { it.name == "cityList" }
      val latField = ui.getComponent<JBTextField> { it.name == "latitudeField" }
      val lonField = ui.getComponent<JBTextField> { it.name == "longitudeField" }
      val nameField = ui.getComponent<JBTextField> { it.name == "nameField" }
      val okButton = dlg.rootPane.defaultButton

      // Initial list shows top major world cities.
      assertThat(cityList.model.size).isEqualTo(100)

      // Exact match prioritizes London, UK over London, Canada.
      citySearchField.text = "London"
      assertThat(cityList.model.getElementAt(0).name).isEqualTo("London")
      assertThat(cityList.model.getElementAt(0).region).isEqualTo("UK")

      // Region-qualified query disambiguates cities with the same name.
      citySearchField.text = "Springfield, IL"
      assertThat(cityList.model.getElementAt(0).name).isEqualTo("Springfield")
      assertThat(cityList.model.getElementAt(0).region).isEqualTo("IL, USA")

      // Accent-insensitive matching normalizes diacritics.
      citySearchField.text = "Zürich"
      assertThat(cityList.model.size).isAtLeast(1)
      assertThat(cityList.model.getElementAt(0).name).isEqualTo("Zurich")

      // Keyboard navigation in search field selects cities and populates fields.
      citySearchField.text = "Mountain View"
      assertThat(cityList.model.size).isAtLeast(1)
      assertThat(cityList.model.getElementAt(0).name).isEqualTo("Mountain View")
      assertThat(okButton.isEnabled).isFalse()
      ui.keyboard.setFocus(citySearchField)
      ui.keyboard.pressAndRelease(KeyEvent.VK_ENTER)
      assertThat(dlg.isShowing).isTrue()
      assertThat(okButton.isEnabled).isFalse()
      ui.keyboard.pressAndRelease(KeyEvent.VK_DOWN)
      assertThat(cityList.selectedIndex).isEqualTo(0)
      assertThat(nameField.text).isEqualTo("Mountain View, CA, USA")
      assertThat(latField.text).isEqualTo("37.3861")
      assertThat(lonField.text).isEqualTo("-122.0839")
      assertThat(okButton.isEnabled).isTrue()

      // Manually editing coordinates clears the autofilled city name.
      latField.text = "37.4000"
      assertThat(nameField.text).isEmpty()

      // Re-selecting the city re-populates coordinates and name.
      cityList.selectedIndex = 0
      assertThat(nameField.text).isEqualTo("Mountain View, CA, USA")
      assertThat(latField.text).isEqualTo("37.3861")

      // A custom user-entered name is preserved when selecting another city.
      nameField.text = "My Office"
      citySearchField.text = "Paris"
      cityList.selectedIndex = 0
      assertThat(nameField.text).isEqualTo("My Office")
      assertThat(latField.text).isEqualTo("48.8566")
      assertThat(lonField.text).isEqualTo("2.3522")

      ui.clickOn(okButton)
    }

    assertThat(dialogWrapper.isOK).isTrue()
    val item = dialog.toSavedRouteItem()
    assertThat(item.name).isEqualTo("My Office")
    assertThat(item.points).containsExactly(RoutePoint(48.8566, 2.3522, 0.0))
  }

  @Test
  fun testAccentInsensitiveCityNamesAndDoubleClickConfirm() {
    val customCities =
      listOf(
        OfflineWorldMap.WorldCity("São Paulo", "Brazil", -23.5505, -46.6333),
        OfflineWorldMap.WorldCity("Zürich", "Switzerland", 47.3769, 8.5417),
      )
    val dialog = AddLocationDialog(cities = emptyList())
    val dialogWrapper = dialog.createWrapper()
    createModalDialogAndInteractWithIt(dialogWrapper::show) { dlg ->
      val ui = FakeUi(dlg.rootPane, dlg.disposable)
      ui.layoutAndDispatchEvents()
      val citySearchField = ui.getComponent<JBTextField> { it.name == "citySearchField" }
      @Suppress("UNCHECKED_CAST") val cityList = ui.getComponent<JBList<OfflineWorldMap.WorldCity>> { it.name == "cityList" }

      citySearchField.text = "sao paulo"
      assertThat(cityList.model.size).isEqualTo(0)

      // Populating cities asynchronously preserves the current search query.
      dialog.setCities(customCities)
      assertThat(cityList.model.size).isEqualTo(1)
      assertThat(cityList.model.getElementAt(0).name).isEqualTo("São Paulo")

      val cellBounds = cityList.getCellBounds(0, 0)
      cityList.dispatchEvent(
        MouseEvent(
          cityList,
          MouseEvent.MOUSE_CLICKED,
          System.currentTimeMillis(),
          0,
          cellBounds.centerX.toInt(),
          cellBounds.centerY.toInt(),
          2,
          false,
          MouseEvent.BUTTON1,
        )
      )
    }

    assertThat(dialogWrapper.isOK).isTrue()
    val item = dialog.toSavedRouteItem()
    assertThat(item.name).isEqualTo("São Paulo, Brazil")
    assertThat(item.points).containsExactly(RoutePoint(-23.5505, -46.6333, 0.0))
  }
}
