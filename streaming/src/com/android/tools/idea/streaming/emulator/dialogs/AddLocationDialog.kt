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

import com.android.tools.idea.streaming.StreamingBundle.message
import com.android.tools.idea.streaming.emulator.dialogs.OfflineWorldMap.WorldCity
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.layout.ValidationInfoBuilder
import com.intellij.util.ui.JBUI
import java.awt.Component
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.text.Normalizer
import java.util.Locale
import javax.swing.DefaultListModel
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent

/** Dialog for adding an individual location by searching for a city or entering coordinates. */
internal class AddLocationDialog(cities: List<WorldCity>) {

  var locationName: String = ""
  var latitudeText: String = ""
  var longitudeText: String = ""
  var elevationText: String = DEFAULT_ELEVATION_TEXT

  private var searchableCities: List<SearchableCity> = indexCities(cities)
  private val cityListModel = DefaultListModel<WorldCity>()
  private lateinit var citySearchField: JBTextField
  private lateinit var cityList: JBList<WorldCity>
  private lateinit var latitudeField: JBTextField
  private lateinit var longitudeField: JBTextField
  private lateinit var elevationField: JBTextField
  private lateinit var nameField: JBTextField
  private var dialogWrapper: DialogWrapper? = null

  private var isUpdatingFields = false
  private var nameEditedByUser = false
  private var nameAutoFilledFromCity = false

  /** Creates contents of the dialog. */
  private fun createPanel(): DialogPanel {
    updateCityList("")

    cityList =
      JBList(cityListModel).apply {
        name = "cityList"
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        visibleRowCount = CITY_LIST_VISIBLE_ROWS
        emptyText.text = message("location.dialog.add.city.empty")
        cellRenderer = CityListCellRenderer()
        addListSelectionListener { event ->
          if (!event.valueIsAdjusting && !isUpdatingFields) {
            selectedValue?.let { applySelectedCity(it) }
          }
        }
        addMouseListener(
          object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
              if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1) {
                val index = locationToIndex(e.point)
                if (index in 0 until cityListModel.size && getCellBounds(index, index)?.contains(e.point) == true) {
                  applySelectedCity(cityListModel.getElementAt(index))
                  dialogWrapper?.rootPane?.defaultButton?.doClick()
                }
              }
            }
          }
        )
      }

    val cityScrollPane =
      JBScrollPane(cityList).apply {
        preferredSize = JBUI.size(DIALOG_WIDTH, CITY_LIST_HEIGHT)
      }

    return panel {
      row {
        textField().label(message("location.dialog.add.city.label"), LabelPosition.TOP).align(AlignX.FILL).focused().applyToComponent {
          name = "citySearchField"
          citySearchField = this
          emptyText.text = message("location.dialog.add.city.placeholder")
          document.addDocumentListener(
            object : DocumentAdapter() {
              override fun textChanged(e: DocumentEvent) {
                updateCityList(text)
              }
            }
          )
          addKeyListener(
            object : KeyAdapter() {
              override fun keyPressed(e: KeyEvent) {
                handleCitySearchKeyPressed(e)
              }
            }
          )
        }
      }
      row {
        cell(cityScrollPane).align(Align.FILL)
      }
        .resizableRow()
      row {
          textField()
            .label(message("location.dialog.add.latitude.label"), LabelPosition.TOP)
            .bindText(::latitudeText)
            .align(AlignX.FILL)
            .resizableColumn()
            .validationOnInput { validateLatitude(it) }
            .applyToComponent {
              name = "latitudeField"
              latitudeField = this
              document.addDocumentListener(
                object : DocumentAdapter() {
                  override fun textChanged(e: DocumentEvent) {
                    onLatitudeFieldChanged(e)
                  }
                }
              )
            }
          textField()
            .label(message("location.dialog.add.longitude.label"), LabelPosition.TOP)
            .bindText(::longitudeText)
            .align(AlignX.FILL)
            .resizableColumn()
            .validationOnInput { validateLongitude(it) }
            .applyToComponent {
              name = "longitudeField"
              longitudeField = this
              document.addDocumentListener(
                object : DocumentAdapter() {
                  override fun textChanged(e: DocumentEvent) {
                    onLongitudeFieldChanged()
                  }
                }
              )
            }
          textField()
            .label(message("location.dialog.add.elevation.label"), LabelPosition.TOP)
            .bindText(::elevationText)
            .align(AlignX.FILL)
            .resizableColumn()
            .validationOnInput { validateElevation(it) }
            .applyToComponent {
              name = "elevationField"
              elevationField = this
              document.addDocumentListener(
                object : DocumentAdapter() {
                  override fun textChanged(e: DocumentEvent) {
                    updateOkActionState()
                  }
                }
              )
            }
        }
        .layout(RowLayout.PARENT_GRID)
      row {
        textField()
          .label(message("location.dialog.add.name.label"), LabelPosition.TOP)
          .bindText(::locationName)
          .align(AlignX.FILL)
          .applyToComponent {
            name = "nameField"
            nameField = this
            emptyText.text = message("location.dialog.add.name.placeholder")
            document.addDocumentListener(
              object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) {
                  if (!isUpdatingFields) {
                    nameEditedByUser = text.isNotBlank()
                    nameAutoFilledFromCity = false
                  }
                }
              }
            )
          }
      }
    }
      .apply { preferredSize = JBUI.size(DIALOG_WIDTH, DIALOG_HEIGHT) }
  }

  /** Updates the list of searchable cities (e.g. once offline map data finishes loading). */
  fun setCities(cities: List<WorldCity>) {
    searchableCities = indexCities(cities)
    updateCityList(if (::citySearchField.isInitialized) citySearchField.text else "")
  }

  private fun updateCityList(query: String) {
    val matches = filterCities(searchableCities, query)
    isUpdatingFields = true
    try {
      cityListModel.clear()
      for (city in matches) {
        cityListModel.addElement(city)
      }
      if (::cityList.isInitialized) {
        cityList.clearSelection()
      }
    } finally {
      isUpdatingFields = false
    }
  }

  private fun handleCitySearchKeyPressed(e: KeyEvent) {
    val size = cityListModel.size
    if (size == 0) return
    when (e.keyCode) {
      KeyEvent.VK_DOWN -> {
        val next = (cityList.selectedIndex + 1).coerceAtMost(size - 1)
        cityList.selectedIndex = next
        cityList.ensureIndexIsVisible(next)
        e.consume()
      }
      KeyEvent.VK_UP -> {
        val prev = if (cityList.selectedIndex <= 0) 0 else cityList.selectedIndex - 1
        cityList.selectedIndex = prev
        cityList.ensureIndexIsVisible(prev)
        e.consume()
      }
    }
  }

  private fun applySelectedCity(city: WorldCity) {
    isUpdatingFields = true
    try {
      latitudeField.text = formatCoordinateValue(city.latitude)
      longitudeField.text = formatCoordinateValue(city.longitude)
      if (!nameEditedByUser) {
        nameField.text = formatCityDisplayName(city)
        nameAutoFilledFromCity = true
      }
    } finally {
      isUpdatingFields = false
    }
    updateOkActionState()
  }

  private fun onLatitudeFieldChanged(e: DocumentEvent) {
    if (isUpdatingFields) return
    val text = latitudeField.text
    onManualCoordinateEdited()
    val pair = if (e.type == DocumentEvent.EventType.INSERT && e.length > 1) splitCoordinatePair(text) else null
    if (pair != null) {
      SwingUtilities.invokeLater {
        if (latitudeField.text == text) {
          isUpdatingFields = true
          try {
            latitudeField.text = pair.first
            longitudeField.text = pair.second
          } finally {
            isUpdatingFields = false
          }
          updateOkActionState()
        }
      }
    }
    updateOkActionState()
  }

  private fun onLongitudeFieldChanged() {
    if (isUpdatingFields) return
    onManualCoordinateEdited()
    updateOkActionState()
  }

  private fun onManualCoordinateEdited() {
    if (isUpdatingFields) return
    isUpdatingFields = true
    try {
      cityList.clearSelection()
      clearAutoFilledCityName()
    } finally {
      isUpdatingFields = false
    }
  }

  private fun clearAutoFilledCityName() {
    if (nameAutoFilledFromCity && !nameEditedByUser) {
      nameField.text = ""
      nameAutoFilledFromCity = false
    }
  }

  private fun updateOkActionState() {
    dialogWrapper?.isOKActionEnabled = areAllFieldsValid()
  }

  private fun areAllFieldsValid(): Boolean =
    isLatitudeValid(latitudeField.text) && isLongitudeValid(longitudeField.text) && isElevationValid(elevationField.text)

  private fun isLatitudeValid(text: String): Boolean {
    val value = text.trim().toDoubleOrNull()
    return value != null && value.isFinite() && value in GeoPoint.MIN_LATITUDE..GeoPoint.MAX_LATITUDE
  }

  private fun isLongitudeValid(text: String): Boolean {
    val value = text.trim().toDoubleOrNull()
    return value != null && value.isFinite() && value in GeoPoint.MIN_LONGITUDE..GeoPoint.MAX_LONGITUDE
  }

  private fun isElevationValid(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return true
    val value = trimmed.toDoubleOrNull()
    return value != null && value.isFinite() && value in GeoPoint.MIN_ELEVATION..GeoPoint.MAX_ELEVATION
  }

  private fun ValidationInfoBuilder.validateLatitude(field: JBTextField): ValidationInfo? {
    val trimmed = field.text.trim()
    if (trimmed.isNotEmpty() && !isLatitudeValid(trimmed)) {
      return error(message("location.dialog.add.error.latitude.range"))
    }
    return null
  }

  private fun ValidationInfoBuilder.validateLongitude(field: JBTextField): ValidationInfo? {
    val trimmed = field.text.trim()
    if (trimmed.isNotEmpty() && !isLongitudeValid(trimmed)) {
      return error(message("location.dialog.add.error.longitude.range"))
    }
    return null
  }

  private fun ValidationInfoBuilder.validateElevation(field: JBTextField): ValidationInfo? {
    if (!isElevationValid(field.text)) {
      return error(message("location.dialog.add.error.elevation.range"))
    }
    return null
  }

  /** Creates the dialog wrapper. */
  fun createWrapper(project: Project? = null, parent: Component? = null): DialogWrapper {
    return AddLocationDialogWrapper(project, parent).also { dialogWrapper = it }
  }

  private inner class AddLocationDialogWrapper(project: Project?, parent: Component?) :
    DialogWrapper(project, parent, true, IdeModalityType.IDE) {

    private val dialogPanel: DialogPanel = createPanel()

    init {
      title = message("location.dialog.add.title")
      isResizable = true
      init()
      dialogPanel.registerValidators(disposable) { updateOkActionState() }
      isOKActionEnabled = areAllFieldsValid()
    }

    override fun createCenterPanel(): DialogPanel = dialogPanel

    override fun getPreferredFocusedComponent(): JComponent? = dialogPanel.preferredFocusedComponent

    override fun doOKAction() {
      if (isOKActionEnabled) {
        dialogPanel.apply()
        super.doOKAction()
      }
    }
  }

  /** Builds a single-point [SavedRouteItem] from the entered values. */
  fun toSavedRouteItem(): SavedRouteItem {
    val lat = latitudeText.trim().toDouble()
    val lon = longitudeText.trim().toDouble()
    val ele = elevationText.trim().takeIf { it.isNotEmpty() }?.toDouble() ?: 0.0
    val geoPoint = GeoPoint(lat, lon, ele)
    val coordinates = geoPoint.formatCoordinates()
    val resolvedName = locationName.trim().ifEmpty { coordinates }
    return SavedRouteItem(
      name = resolvedName,
      description = coordinates,
      durationSeconds = 0,
      points = listOf(RoutePoint(lat, lon, ele)),
    )
  }

  private class SearchableCity(val city: WorldCity, val normalizedName: String, val normalizedFull: String)

  private class CityListCellRenderer : ColoredListCellRenderer<WorldCity>() {

    override fun customizeCellRenderer(
      list: JList<out WorldCity>,
      value: WorldCity?,
      index: Int,
      selected: Boolean,
      hasFocus: Boolean,
    ) {
      if (value == null) return
      append(value.name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
      if (value.region.isNotBlank()) {
        append(", ${value.region}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
      }
      val coords = GeoPoint(value.latitude, value.longitude).formatCoordinates()
      append("  ($coords)", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
    }
  }

  companion object {
    private const val DIALOG_WIDTH = 420
    private const val DIALOG_HEIGHT = 340
    private const val CITY_LIST_HEIGHT = 140
    private const val CITY_LIST_VISIBLE_ROWS = 6
    private const val MAX_CITY_RESULTS = 100
    private const val DEFAULT_ELEVATION_TEXT = "0.0"
    private val COMBINING_DIACRITICAL_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val COORDINATE_PAIR_SEPARATOR = Regex("\\s*,\\s*|\\s+")

    private fun formatCityDisplayName(city: WorldCity): String = if (city.region.isNotBlank()) "${city.name}, ${city.region}" else city.name

    private fun formatCoordinateValue(value: Double): String = String.format(Locale.ROOT, "%.4f", value)

    private fun normalizeForSearch(text: String): String {
      val decomposed = Normalizer.normalize(text.trim(), Normalizer.Form.NFD)
      return COMBINING_DIACRITICAL_MARKS.replace(decomposed, "").lowercase(Locale.ROOT)
    }

    private fun indexCities(cities: List<WorldCity>): List<SearchableCity> = cities.map { city ->
      val normalizedName = normalizeForSearch(city.name)
      val normalizedFull = if (city.region.isNotBlank()) "$normalizedName, ${normalizeForSearch(city.region)}" else normalizedName
      SearchableCity(city, normalizedName, normalizedFull)
    }

    /** Filters [cities] matching [query], prioritizing exact/prefix matches while preserving input order within each tier. */
    private fun filterCities(cities: List<SearchableCity>, query: String, maxResults: Int = MAX_CITY_RESULTS): List<WorldCity> {
      val normalizedQuery = normalizeForSearch(query)
      if (normalizedQuery.isEmpty()) {
        return cities.take(maxResults).map { it.city }
      }
      val exactName = mutableListOf<WorldCity>()
      val prefixName = mutableListOf<WorldCity>()
      val prefixFull = mutableListOf<WorldCity>()
      val containsName = mutableListOf<WorldCity>()
      val containsFull = mutableListOf<WorldCity>()

      for (entry in cities) {
        when {
          entry.normalizedName == normalizedQuery -> exactName.add(entry.city)
          entry.normalizedName.startsWith(normalizedQuery) -> prefixName.add(entry.city)
          entry.normalizedFull.startsWith(normalizedQuery) -> prefixFull.add(entry.city)
          entry.normalizedName.contains(normalizedQuery) -> containsName.add(entry.city)
          entry.normalizedFull.contains(normalizedQuery) -> containsFull.add(entry.city)
        }
      }

      val result = ArrayList<WorldCity>(maxResults)
      for (bucket in listOf(exactName, prefixName, prefixFull, containsName, containsFull)) {
        for (city in bucket) {
          result.add(city)
          if (result.size >= maxResults) return result
        }
      }
      return result
    }

    /**
     * Splits a comma- or whitespace-separated `"latitude, longitude"` / `"latitude longitude"` pair into trimmed text parts if both values
     * are finite and within valid coordinate bounds.
     */
    private fun splitCoordinatePair(text: String): Pair<String, String>? {
      val parts = text.trim().split(COORDINATE_PAIR_SEPARATOR)
      if (parts.size != 2) return null
      val lat = parts[0].toDoubleOrNull() ?: return null
      val lon = parts[1].toDoubleOrNull() ?: return null
      if (!lat.isFinite() || !lon.isFinite()) return null
      if (lat !in GeoPoint.MIN_LATITUDE..GeoPoint.MAX_LATITUDE) return null
      if (lon !in GeoPoint.MIN_LONGITUDE..GeoPoint.MAX_LONGITUDE) return null
      return parts[0] to parts[1]
    }
  }
}
