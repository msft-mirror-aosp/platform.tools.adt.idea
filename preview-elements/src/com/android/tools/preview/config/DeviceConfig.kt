/*
 * Copyright (C) 2021 The Android Open Source Project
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
@file:Suppress("EnumEntryName")

package com.android.tools.preview.config

import com.android.ide.common.util.enumValueOfOrNull
import com.android.resources.Density
import com.android.sdklib.devices.Device
import com.android.tools.configurations.DEVICE_CLASS_DESKTOP_ID
import com.android.tools.configurations.DEVICE_CLASS_FOLDABLE_ID
import com.android.tools.configurations.DEVICE_CLASS_PHONE_ID
import com.android.tools.configurations.DEVICE_CLASS_TABLET_ID
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_CHIN_SIZE_ZERO
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_CUTOUT
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_DPI
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_HEIGHT_DP
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_IS_ROUND
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_NAVIGATION
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_ORIENTATION
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_SHAPE
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_UNIT
import com.android.tools.preview.config.Preview.DeviceSpec.DEFAULT_WIDTH_DP
import com.android.tools.preview.config.Preview.DeviceSpec.OPERATOR
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_CHIN_SIZE
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_CUTOUT
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_DPI
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_EXPAND
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_HAS_CAMERA
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_HAS_MICROPHONE
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_ID
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_IS_ROUND
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_KEYBOARD_KIND
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_MAX_HEIGHT
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_MAX_WIDTH
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_NAVIGATION
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_ORIENTATION
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_PARENT
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_POINTER_PRECISION
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_SCROLL_TO
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_VIEWING_DISTANCE
import com.android.tools.preview.config.Preview.DeviceSpec.PARAMETER_WINDOW_POSTURE
import com.android.tools.preview.config.Preview.DeviceSpec.SEPARATOR
import com.android.tools.res.FrameworkOverlay
import com.google.common.base.Objects
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.properties.ObservableProperty
import kotlin.reflect.KProperty

/**
 * List of the definitions of reference devices in `Device.kt` in the `ui-tooling` library. The devices do not have a consistent device id
 * used in their definitions so this patches the device id so it shows correctly in our metrics.
 *
 * Remember to update the keys in case Devices.kt is changes in future versions
 *
 * TODO(b/571061582): Update reference device spec keys once ui-tooling Devices.kt definitions include media query parameters.
 */
val referenceDeviceIds =
  mapOf(
    REFERENCE_PHONE_SPEC to DEVICE_CLASS_PHONE_ID,
    REFERENCE_FOLDABLE_SPEC to DEVICE_CLASS_FOLDABLE_ID,
    REFERENCE_TABLET_SPEC to DEVICE_CLASS_TABLET_ID,
    REFERENCE_DESKTOP_SPEC to DEVICE_CLASS_DESKTOP_ID,
  )

/**
 * Defines some hardware parameters of a Device. Can be encoded using [deviceSpec] and decoded using [DeviceConfig.toDeviceConfigOrNull].
 *
 * @param deviceId The device ID if any.
 * @param dimUnit Determines the unit of the given [width] and [height]. Ie: For [DimUnit.px] they will be considered as pixels.
 * @param shape Shape of the device screen, may affect how the screen behaves, or it may add a cutout (like with wearables).
 * @param chinSize For round devices only, defines the height of the flat surface on a screen, measured from the bottom.
 * @param expand Axis of the render area that grows to fit scrollable content, null if the render area has a fixed size.
 * @param maxHeight Maximum height, in [dimUnit], of the render area when [expand] is [ExpandAxis.vertical]. Null to use the default.
 * @param maxWidth Maximum width, in [dimUnit], of the render area when [expand] is [ExpandAxis.horizontal]. Null to use the default.
 * @param scrollTo Position to which the vertically scrollable content of the preview is scrolled, null to keep the initial position.
 * @param parentDeviceId ID of the parent device used as template for this configuration.
 * @param parentDevice Optional parent [Device] instance used as template for this configuration when preserving inherent hardware state.
 */
open class DeviceConfig(
  val deviceId: String? = null,
  open val width: Float = DEFAULT_WIDTH_DP.toFloat(),
  open val height: Float = DEFAULT_HEIGHT_DP.toFloat(),
  open val dimUnit: DimUnit = DEFAULT_UNIT,
  open val dpi: Int = DEFAULT_DPI,
  open val shape: Shape = DEFAULT_SHAPE,
  open val chinSize: Float = DEFAULT_CHIN_SIZE_ZERO.toFloat(),
  open val orientation: Orientation = DEFAULT_ORIENTATION,
  open val cutout: Cutout = DEFAULT_CUTOUT,
  open val navigation: Navigation = DEFAULT_NAVIGATION,
  open val windowPosture: WindowPosture = WindowPosture.flat,
  open val pointerPrecision: PointerPrecision = PointerPrecision.coarse,
  open val keyboardKind: KeyboardKind = KeyboardKind.virtual,
  open val hasCamera: Boolean = true,
  open val hasMicrophone: Boolean = true,
  open val viewingDistance: ViewingDistance = ViewingDistance.near,
  open val expand: ExpandAxis? = null,
  open val maxHeight: Float? = null,
  open val maxWidth: Float? = null,
  open val scrollTo: ScrollTarget? = null,
  open val parentDeviceId: String? = null,
  open val parentDevice: Device? = null,
) {
  /**
   * String representation of the width as it is used in DeviceSpec Language.
   *
   * @see convertToDeviceSpecDimension
   */
  val widthString: String
    get() = formatDimension(width)

  /**
   * String representation of the height as it is used in DeviceSpec Language.
   *
   * @see convertToDeviceSpecDimension
   */
  val heightString: String
    get() = formatDimension(height)

  /**
   * String representation of the chinSize as it is used in DeviceSpec Language.
   *
   * @see convertToDeviceSpecDimension
   */
  val chinSizeString: String
    get() = formatDimension(chinSize)

  /**
   * String representation of the maxHeight as it is used in DeviceSpec Language, null if [maxHeight] is not set.
   *
   * @see convertToDeviceSpecDimension
   */
  val maxHeightString: String?
    get() = maxHeight?.let { formatDimension(it) }

  /**
   * String representation of the maxWidth as it is used in DeviceSpec Language, null if [maxWidth] is not set.
   *
   * @see convertToDeviceSpecDimension
   */
  val maxWidthString: String?
    get() = maxWidth?.let { formatDimension(it) }

  /**
   * Formats a dimension value for DeviceSpec strings and the Preview Configuration Picker. Pixel dimensions are rounded to the nearest
   * integer to avoid precision loss when converting between [DimUnit.px] and [DimUnit.dp].
   */
  private fun formatDimension(dimensionValue: Float): String =
    when (dimUnit) {
      DimUnit.px -> dimensionValue.roundToInt().toString()
      DimUnit.dp -> convertToDeviceSpecDimension(dimensionValue).toString()
    }

  open val isRound: Boolean
    get() = shape == Shape.Round

  /** Returns a string that defines the Device in the current state of [DeviceConfig] */
  fun deviceSpec(): String {
    if (deviceId != null) {
      // In case we have a device class device we don't need to rebuild any string,
      // we can just take the key from the reference device id map
      referenceDeviceIds.entries
        .firstOrNull { (_, deviceClassId) -> deviceClassId == deviceId }
        ?.key
        ?.let { referenceString ->
          return referenceString
        }
    }
    if (
      parentDeviceId != null &&
        orientation == getDeviceDefaultOrientation() &&
        navigation == DEFAULT_NAVIGATION &&
        cutout == DEFAULT_CUTOUT &&
        windowPosture == WindowPosture.flat &&
        pointerPrecision == PointerPrecision.coarse &&
        keyboardKind == KeyboardKind.virtual &&
        hasCamera &&
        hasMicrophone &&
        viewingDistance == ViewingDistance.near &&
        expand == null &&
        maxHeight == null &&
        maxWidth == null &&
        scrollTo == null
    ) {
      // If the spec value has a parent but none of orientation, navigation, cutout, media query, expand and scrollTo attributes are
      // different from default value, return id:<device-id>
      return "$DEVICE_BY_ID_PREFIX$parentDeviceId"
    }
    val builder = StringBuilder(DEVICE_BY_SPEC_PREFIX)
    if (parentDeviceId != null) {
      // When there's a backing Device ID, only print the parameters that are not inherent to a
      // device, e.g: orientation
      builder.appendParamValue(PARAMETER_PARENT, parentDeviceId.toString())
      builder.addOrientationIfNeeded()
      if (cutout != DEFAULT_CUTOUT) {
        builder.appendSeparator()
        builder.appendParamValue(PARAMETER_CUTOUT, cutout.name)
      }
      if (navigation != DEFAULT_NAVIGATION) {
        builder.appendSeparator()
        builder.appendParamValue(PARAMETER_NAVIGATION, navigation.name)
      }
      if (windowPosture != WindowPosture.flat) {
        builder.appendSeparator()
        builder.appendParamValue(PARAMETER_WINDOW_POSTURE, windowPosture.name)
      }
      if (pointerPrecision != PointerPrecision.coarse) {
        builder.appendSeparator()
        builder.appendParamValue(PARAMETER_POINTER_PRECISION, pointerPrecision.name)
      }
      if (keyboardKind != KeyboardKind.virtual) {
        builder.appendSeparator()
        builder.appendParamValue(PARAMETER_KEYBOARD_KIND, keyboardKind.name)
      }
      if (!hasCamera) {
        builder.appendSeparator()
        builder.appendParamValue(PARAMETER_HAS_CAMERA, hasCamera.toString())
      }
      if (!hasMicrophone) {
        builder.appendSeparator()
        builder.appendParamValue(PARAMETER_HAS_MICROPHONE, hasMicrophone.toString())
      }
      if (viewingDistance != ViewingDistance.near) {
        builder.appendSeparator()
        builder.appendParamValue(PARAMETER_VIEWING_DISTANCE, viewingDistance.name)
      }
      builder.addExpandAndScrollToIfNeeded()
      return builder.toString()
    }
    builder.appendParamValue(PARAMETER_WIDTH, widthString + dimUnit.name)
    builder.appendSeparator()
    builder.appendParamValue(PARAMETER_HEIGHT, heightString + dimUnit.name)
    if (dpi != DEFAULT_DPI) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_DPI, dpi.toString())
    }
    if (isRound) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_IS_ROUND, isRound.toString())
      if (chinSize.roundToInt() != DEFAULT_CHIN_SIZE_ZERO) {
        // ChinSize is only applicable to round devices, see
        // com.android.sdklib.devices.Screen#getChin
        builder.appendSeparator()
        builder.appendParamValue(PARAMETER_CHIN_SIZE, chinSizeString + dimUnit.name)
      }
    }
    builder.addOrientationIfNeeded()
    if (cutout != DEFAULT_CUTOUT) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_CUTOUT, cutout.name)
    }
    if (navigation != DEFAULT_NAVIGATION) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_NAVIGATION, navigation.name)
    }
    if (windowPosture != WindowPosture.flat) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_WINDOW_POSTURE, windowPosture.name)
    }
    if (pointerPrecision != PointerPrecision.coarse) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_POINTER_PRECISION, pointerPrecision.name)
    }
    if (keyboardKind != KeyboardKind.virtual) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_KEYBOARD_KIND, keyboardKind.name)
    }
    if (!hasCamera) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_HAS_CAMERA, hasCamera.toString())
    }
    if (!hasMicrophone) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_HAS_MICROPHONE, hasMicrophone.toString())
    }
    if (viewingDistance != ViewingDistance.near) {
      builder.appendSeparator()
      builder.appendParamValue(PARAMETER_VIEWING_DISTANCE, viewingDistance.name)
    }
    builder.addExpandAndScrollToIfNeeded()
    return builder.toString()
  }

  /** Adds the [expand], [maxHeight], [maxWidth] and [scrollTo] parameters if they are set. */
  private fun StringBuilder.addExpandAndScrollToIfNeeded() {
    expand?.let {
      appendSeparator()
      appendParamValue(PARAMETER_EXPAND, it.name)
    }
    maxHeightString?.let {
      appendSeparator()
      appendParamValue(PARAMETER_MAX_HEIGHT, it + dimUnit.name)
    }
    maxWidthString?.let {
      appendSeparator()
      appendParamValue(PARAMETER_MAX_WIDTH, it + dimUnit.name)
    }
    scrollTo?.let {
      appendSeparator()
      appendParamValue(PARAMETER_SCROLL_TO, it.specValue)
    }
  }

  /**
   * Adds the Orientation parameter if it's relevant. That means, that the orientation value doesn't match the implicit orientation from the
   * width and height.
   */
  private fun StringBuilder.addOrientationIfNeeded() {
    if (orientation != getDeviceDefaultOrientation()) {
      appendSeparator()
      appendParamValue(PARAMETER_ORIENTATION, orientation.name)
    }
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is DeviceConfig) return false
    return deviceId == other.deviceId &&
      width == other.width &&
      height == other.height &&
      dimUnit == other.dimUnit &&
      dpi == other.dpi &&
      shape == other.shape &&
      chinSize == other.chinSize &&
      orientation == other.orientation &&
      cutout == other.cutout &&
      navigation == other.navigation &&
      windowPosture == other.windowPosture &&
      pointerPrecision == other.pointerPrecision &&
      keyboardKind == other.keyboardKind &&
      hasCamera == other.hasCamera &&
      hasMicrophone == other.hasMicrophone &&
      viewingDistance == other.viewingDistance &&
      expand == other.expand &&
      maxHeight == other.maxHeight &&
      maxWidth == other.maxWidth &&
      scrollTo == other.scrollTo &&
      parentDeviceId == other.parentDeviceId
  }

  override fun hashCode(): Int {
    return Objects.hashCode(
      deviceId,
      width,
      height,
      dimUnit,
      dpi,
      shape,
      chinSize,
      orientation,
      cutout,
      navigation,
      windowPosture,
      pointerPrecision,
      keyboardKind,
      hasCamera,
      hasMicrophone,
      viewingDistance,
      expand,
      maxHeight,
      maxWidth,
      scrollTo,
      parentDeviceId,
    )
  }

  private fun getDeviceDefaultOrientation(): Orientation {
    return if (width > height) {
      Orientation.landscape
    } else {
      Orientation.portrait
    }
  }

  companion object {
    /**
     * Parses [serialized] into a mutable [DeviceConfig] instance. It may specify a custom Device by its properties, such as Width and
     * Height, or it may specify an existing Device with a slight modification, in which case, [availableDevices] should not be empty.
     *
     * @see [DeviceConfig.deviceSpec]
     */
    fun toMutableDeviceConfigOrNull(serialized: String?, availableDevices: Collection<Device>): MutableDeviceConfig? {
      return toDeviceConfigOrNull(serialized, availableDevices)?.toMutableConfig()
    }

    /**
     * Parses [serialized] into a [DeviceConfig] instance. It may specify a custom Device by its properties, such as Width and Height, or it
     * may specify an existing Device with a slight modification, in which case, [availableDevices] should not be empty.
     *
     * @see [DeviceConfig.deviceSpec]
     */
    fun toDeviceConfigOrNull(serialized: String?, availableDevices: Collection<Device>): DeviceConfig? {
      if (serialized == null || !serialized.startsWith(DEVICE_BY_SPEC_PREFIX)) return null
      val configString = serialized.substringAfter(DEVICE_BY_SPEC_PREFIX)
      // Find if the given spec belongs to a reference device and if it does, use that as device id.
      val referenceDeviceId = referenceDeviceIds[serialized]
      val deviceIdMap = referenceDeviceId?.let { mapOf(PARAMETER_ID to it) } ?: emptyMap()
      val paramsMap = deviceIdMap + parseDeviceSpecParameters(configString)
      return parseDeviceSpecLanguage(paramsMap, availableDevices)
    }

    /**
     * Parse the DeviceSpec as defined by the DeviceSpec Language.
     *
     * There are two supported formats:
     * - Based on an existing [Device], given by the [PARAMETER_PARENT], with an optional [PARAMETER_ORIENTATION].
     * - Fully custom device, requires at least [PARAMETER_WIDTH] and [PARAMETER_HEIGHT], with all other screen related parameters being
     *   optional.
     *
     * May return null if the required parameters aren't found or if there's an issue parsing any found parameter.
     *
     * @param params Name-value map of the parameters to parse
     * @param availableDevices Collection used to find the [Device] referenced by [PARAMETER_PARENT] (if it's present)
     */
    private fun parseDeviceSpecLanguage(params: Map<String, String>, availableDevices: Collection<Device>): DeviceConfig? {
      val parentId = params[PARAMETER_PARENT]
      if (parentId != null) {
        val matchingDevice = availableDevices.firstOrNull { it.id == parentId } ?: return null
        return parseFromExistingDeviceWithDeviceSpecLanguage(matchingDevice, params)
      } else {
        return parseFromCustomDeviceSpecLanguage(params)
      }
    }

    private fun parseFromExistingDeviceWithDeviceSpecLanguage(device: Device, params: Map<String, String>): DeviceConfig? {
      val initialConfig = device.toDeviceConfig()
      val orientation =
        if (params[PARAMETER_ORIENTATION] != null) {
          enumValueOfOrNull<Orientation>(params.getOrDefault(PARAMETER_ORIENTATION, "")) ?: return null
        } else {
          null
        }

      val navigation =
        if (params[PARAMETER_NAVIGATION] != null) {
          enumValueOfOrNull<Navigation>(params.getOrDefault(PARAMETER_NAVIGATION, "")) ?: return null
        } else {
          null
        }

      val cutout =
        if (params[PARAMETER_CUTOUT] != null) {
          enumValueOfOrNull<Cutout>(params.getOrDefault(PARAMETER_CUTOUT, "")) ?: return null
        } else {
          null
        }

      val windowPosture =
        if (params[PARAMETER_WINDOW_POSTURE] != null) {
          enumValueOfOrNull<WindowPosture>(params.getOrDefault(PARAMETER_WINDOW_POSTURE, "")) ?: return null
        } else {
          null
        }

      val pointerPrecision =
        if (params[PARAMETER_POINTER_PRECISION] != null) {
          enumValueOfOrNull<PointerPrecision>(params.getOrDefault(PARAMETER_POINTER_PRECISION, "")) ?: return null
        } else {
          null
        }

      val keyboardKind =
        if (params[PARAMETER_KEYBOARD_KIND] != null) {
          enumValueOfOrNull<KeyboardKind>(params.getOrDefault(PARAMETER_KEYBOARD_KIND, "")) ?: return null
        } else {
          null
        }

      val hasCamera =
        if (params[PARAMETER_HAS_CAMERA] != null) {
          params[PARAMETER_HAS_CAMERA]?.toBooleanStrictOrNull() ?: return null
        } else {
          null
        }

      val hasMicrophone =
        if (params[PARAMETER_HAS_MICROPHONE] != null) {
          params[PARAMETER_HAS_MICROPHONE]?.toBooleanStrictOrNull() ?: return null
        } else {
          null
        }

      val viewingDistance =
        if (params[PARAMETER_VIEWING_DISTANCE] != null) {
          enumValueOfOrNull<ViewingDistance>(params.getOrDefault(PARAMETER_VIEWING_DISTANCE, "")) ?: return null
        } else {
          null
        }

      val expand =
        if (params[PARAMETER_EXPAND] != null) {
          ExpandAxis.fromSpecValue(params.getOrDefault(PARAMETER_EXPAND, "")) ?: return null
        } else {
          null
        }

      // Unlike custom specs (where width, height, and chinSize are specified in the spec and must all
      // share the same unit), a parent spec inherits width, height, chinSize, dimUnit (px), and dpi
      // from the parent Device (`initialConfig`). maxHeight and maxWidth are the only dimension
      // parameters allowed alongside `parent`, and accept either dp or px as long as they match each
      // other.
      val maxHeightDimension =
        if (params[PARAMETER_MAX_HEIGHT] != null) {
          parseMaxSizeOrNull(params[PARAMETER_MAX_HEIGHT]) ?: return null
        } else {
          null
        }

      val maxWidthDimension =
        if (params[PARAMETER_MAX_WIDTH] != null) {
          parseMaxSizeOrNull(params[PARAMETER_MAX_WIDTH]) ?: return null
        } else {
          null
        }

      if (maxHeightDimension != null && maxWidthDimension != null && maxHeightDimension.unit != maxWidthDimension.unit) {
        return null
      }

      // DeviceConfig stores all dimensions in a single `dimUnit`, so convert maxHeight and maxWidth to
      // the parent configuration's unit (`initialConfig.dimUnit`) using the parent device's density.
      val maxHeight = maxHeightDimension?.toUnit(initialConfig.dimUnit, initialConfig.dpi)
      val maxWidth = maxWidthDimension?.toUnit(initialConfig.dimUnit, initialConfig.dpi)

      val scrollTo =
        if (params[PARAMETER_SCROLL_TO] != null) {
          ScrollTarget.fromSpecValue(params.getOrDefault(PARAMETER_SCROLL_TO, "")) ?: return null
        } else {
          null
        }

      if (
        orientation != null ||
          navigation != null ||
          cutout != null ||
          windowPosture != null ||
          pointerPrecision != null ||
          keyboardKind != null ||
          hasCamera != null ||
          hasMicrophone != null ||
          viewingDistance != null ||
          expand != null ||
          maxHeight != null ||
          maxWidth != null ||
          scrollTo != null
      ) {
        return initialConfig
          .toMutableConfig()
          .apply {
            orientation?.let { this.orientation = it }
            navigation?.let { this.navigation = it }
            cutout?.let { this.cutout = it }
            windowPosture?.let { this.windowPosture = it }
            pointerPrecision?.let { this.pointerPrecision = it }
            keyboardKind?.let { this.keyboardKind = it }
            hasCamera?.let { this.hasCamera = it }
            hasMicrophone?.let { this.hasMicrophone = it }
            viewingDistance?.let { this.viewingDistance = it }
            expand?.let { this.expand = it }
            maxHeight?.let { this.maxHeight = it }
            maxWidth?.let { this.maxWidth = it }
            scrollTo?.let { this.scrollTo = it }
          }
          .toImmutableConfig()
      }
      return initialConfig
    }

    private fun parseFromCustomDeviceSpecLanguage(params: Map<String, String>): DeviceConfig? {
      // Width & height are required
      val width = parseAndroidNumberOrNull(params[PARAMETER_WIDTH]) ?: return null
      val height = parseAndroidNumberOrNull(params[PARAMETER_HEIGHT]) ?: return null
      val chinSize = parseAndroidNumberOrNull(params[PARAMETER_CHIN_SIZE]) // Chin size is optional
      val maxHeight = parseMaxSizeOrNull(params[PARAMETER_MAX_HEIGHT]) // Max height is optional
      val maxWidth = parseMaxSizeOrNull(params[PARAMETER_MAX_WIDTH]) // Max width is optional
      if (width.unit != height.unit) {
        // We currently require the units of all dimensions to match
        return null
      } else if (params[PARAMETER_CHIN_SIZE] != null && (chinSize == null || chinSize.unit != width.unit)) {
        // If chinSize is present, but parsing failed (chinSize == null) or it doesn't match the
        // width & height unit
        return null
      } else if (params[PARAMETER_MAX_HEIGHT] != null && (maxHeight == null || maxHeight.unit != width.unit)) {
        // If maxHeight is present, but parsing failed (maxHeight == null) or it doesn't match the
        // width & height unit
        return null
      } else if (params[PARAMETER_MAX_WIDTH] != null && (maxWidth == null || maxWidth.unit != width.unit)) {
        // If maxWidth is present, but parsing failed (maxWidth == null) or it doesn't match the
        // width & height unit
        return null
      }

      val dimUnit = width.unit
      val dpi =
        if (params[PARAMETER_DPI] != null) {
          // Only return null if the parsing itself failed
          params[PARAMETER_DPI]?.toIntOrNull() ?: return null
        } else {
          // Default value for optional parameter
          DEFAULT_DPI
        }
      val isRound =
        if (params[PARAMETER_IS_ROUND] != null) {
          // Only return null if the parsing itself failed
          params[PARAMETER_IS_ROUND]?.toBooleanStrictOrNull() ?: return null
        } else {
          // Default value for optional parameter
          DEFAULT_IS_ROUND
        }
      val chinSizeValue =
        if (params[PARAMETER_CHIN_SIZE] != null) {
          // Only return null if the parsing itself failed
          chinSize?.value ?: return null
        } else {
          // Default value for optional parameter
          DEFAULT_CHIN_SIZE_ZERO.toFloat()
        }

      val orientation =
        if (params[PARAMETER_ORIENTATION] != null) {
          enumValueOfOrNull<Orientation>(params.getOrDefault(PARAMETER_ORIENTATION, "")) ?: return null
        } else {
          if (width.value > height.value) {
            Orientation.landscape
          } else {
            Orientation.portrait
          }
        }

      val cutout =
        if (params[PARAMETER_CUTOUT] != null) {
          enumValueOfOrNull<Cutout>(params.getOrDefault(PARAMETER_CUTOUT, "")) ?: return null
        } else {
          DEFAULT_CUTOUT
        }

      val navigation =
        if (params[PARAMETER_NAVIGATION] != null) {
          enumValueOfOrNull<Navigation>(params.getOrDefault(PARAMETER_NAVIGATION, "")) ?: return null
        } else {
          DEFAULT_NAVIGATION
        }

      val windowPosture =
        if (params[PARAMETER_WINDOW_POSTURE] != null) {
          enumValueOfOrNull<WindowPosture>(params.getOrDefault(PARAMETER_WINDOW_POSTURE, "")) ?: return null
        } else {
          WindowPosture.flat
        }

      val pointerPrecision =
        if (params[PARAMETER_POINTER_PRECISION] != null) {
          enumValueOfOrNull<PointerPrecision>(params.getOrDefault(PARAMETER_POINTER_PRECISION, "")) ?: return null
        } else {
          PointerPrecision.coarse
        }

      val keyboardKind =
        if (params[PARAMETER_KEYBOARD_KIND] != null) {
          enumValueOfOrNull<KeyboardKind>(params.getOrDefault(PARAMETER_KEYBOARD_KIND, "")) ?: return null
        } else {
          KeyboardKind.virtual
        }

      val hasCamera =
        if (params[PARAMETER_HAS_CAMERA] != null) {
          params[PARAMETER_HAS_CAMERA]?.toBooleanStrictOrNull() ?: return null
        } else {
          true
        }

      val hasMicrophone =
        if (params[PARAMETER_HAS_MICROPHONE] != null) {
          params[PARAMETER_HAS_MICROPHONE]?.toBooleanStrictOrNull() ?: return null
        } else {
          true
        }

      val viewingDistance =
        if (params[PARAMETER_VIEWING_DISTANCE] != null) {
          enumValueOfOrNull<ViewingDistance>(params.getOrDefault(PARAMETER_VIEWING_DISTANCE, "")) ?: return null
        } else {
          ViewingDistance.near
        }

      val expand =
        if (params[PARAMETER_EXPAND] != null) {
          ExpandAxis.fromSpecValue(params.getOrDefault(PARAMETER_EXPAND, "")) ?: return null
        } else {
          null
        }

      val scrollTo =
        if (params[PARAMETER_SCROLL_TO] != null) {
          ScrollTarget.fromSpecValue(params.getOrDefault(PARAMETER_SCROLL_TO, "")) ?: return null
        } else {
          null
        }

      return DeviceConfig(
        deviceId = params[PARAMETER_ID],
        width = width.value,
        height = height.value,
        dimUnit = dimUnit,
        dpi = dpi,
        shape = if (isRound || chinSizeValue > 0) Shape.Round else Shape.Normal,
        chinSize = chinSizeValue,
        orientation = orientation,
        cutout = cutout,
        navigation = navigation,
        windowPosture = windowPosture,
        pointerPrecision = pointerPrecision,
        keyboardKind = keyboardKind,
        hasCamera = hasCamera,
        hasMicrophone = hasMicrophone,
        viewingDistance = viewingDistance,
        expand = expand,
        maxHeight = maxHeight?.value,
        maxWidth = maxWidth?.value,
        scrollTo = scrollTo,
        parentDeviceId = null, // Not supported when explicitly declaring width, height, dpi, chinSize
      )
    }
  }
}

/**
 * Mutable equivalent of [DeviceConfig].
 *
 * Note that modifying [MutableDeviceConfig.dimUnit] or [MutableDeviceConfig.orientation] will also change the width and height values.
 */
class MutableDeviceConfig(
  id: String = "",
  initialWidth: Float = DEFAULT_WIDTH_DP.toFloat(),
  initialHeight: Float = DEFAULT_HEIGHT_DP.toFloat(),
  initialDimUnit: DimUnit = DEFAULT_UNIT,
  initialDpi: Int = DEFAULT_DPI,
  initialShape: Shape = DEFAULT_SHAPE,
  initialChinSize: Float = DEFAULT_CHIN_SIZE_ZERO.toFloat(),
  initialOrientation: Orientation = DEFAULT_ORIENTATION,
  initialCutout: Cutout = DEFAULT_CUTOUT,
  initialNavigation: Navigation = DEFAULT_NAVIGATION,
  initialWindowPosture: WindowPosture = WindowPosture.flat,
  initialPointerPrecision: PointerPrecision = PointerPrecision.coarse,
  initialKeyboardKind: KeyboardKind = KeyboardKind.virtual,
  initialHasCamera: Boolean = true,
  initialHasMicrophone: Boolean = true,
  initialViewingDistance: ViewingDistance = ViewingDistance.near,
  initialExpand: ExpandAxis? = null,
  initialMaxHeight: Float? = null,
  initialMaxWidth: Float? = null,
  initialScrollTo: ScrollTarget? = null,
  initialBackingDeviceId: String? = null,
  initialParentDevice: Device? = null,
) :
  DeviceConfig(
    id,
    initialWidth,
    initialHeight,
    initialDimUnit,
    initialDpi,
    initialShape,
    initialChinSize,
    initialOrientation,
    initialCutout,
    initialNavigation,
    initialWindowPosture,
    initialPointerPrecision,
    initialKeyboardKind,
    initialHasCamera,
    initialHasMicrophone,
    initialViewingDistance,
    initialExpand,
    initialMaxHeight,
    initialMaxWidth,
    initialScrollTo,
    initialBackingDeviceId,
    initialParentDevice,
  ) {

  /**
   * ID of the device this configuration represents, null if it's a custom device.
   *
   * This means that changes on other device properties may nullify this property.
   */
  override var parentDeviceId: String? = initialBackingDeviceId
    set(newValue) {
      field = newValue
      // Clear the backing parent device if the parent ID no longer matches it
      if (newValue != parentDevice?.id) {
        parentDevice = null
      }
    }

  /**
   * Backing [Device] instance this configuration represents, or null if it is a custom device.
   *
   * Changes to hardware properties that invalidate [parentDeviceId] also nullify this reference.
   */
  override var parentDevice: Device? = initialParentDevice
    set(newValue) {
      val previousDeviceId = field?.id
      field = newValue
      // Synchronize parentDeviceId when a parent device is assigned or directly cleared
      if (newValue != null) {
        parentDeviceId = newValue.id
      } else if (parentDeviceId != null && parentDeviceId == previousDeviceId) {
        parentDeviceId = null
      }
    }

  /** Changes to this property nullifies [parentDeviceId]. */
  override var width: Float by invalidateIdOnPropertyChangeDelegate(initialWidth)

  /** Changes to this property nullifies [parentDeviceId]. */
  override var height: Float by invalidateIdOnPropertyChangeDelegate(initialHeight)

  /** Changes to this property nullifies [parentDeviceId]. */
  override var chinSize: Float by invalidateIdOnPropertyChangeDelegate(initialChinSize)

  /** Changes to this property nullifies [parentDeviceId]. */
  override var dpi: Int by invalidateIdOnPropertyChangeDelegate(initialDpi)

  /** Changes to this property nullifies [parentDeviceId]. */
  override var shape: Shape by invalidateIdOnPropertyChangeDelegate(initialShape)

  /** Changes to this property nullifies [parentDeviceId]. */
  override var cutout: Cutout by invalidateIdOnPropertyChangeDelegate(initialCutout)

  /** Defines the unit in which [width] and [height] should be considered. Modifying this property also changes [width] and [height]. */
  override var dimUnit: DimUnit = initialDimUnit
    set(newValue) {
      if (newValue != field) {
        field = newValue
        val baseDpi = Density.MEDIUM.dpiValue
        val dpiFactor =
          when (newValue) {
            DimUnit.px -> 1.0f * dpi / baseDpi
            DimUnit.dp -> 1.0f * baseDpi / dpi
          }
        width *= dpiFactor
        height *= dpiFactor
        chinSize *= dpiFactor
        maxHeight = maxHeight?.times(dpiFactor)
        maxWidth = maxWidth?.times(dpiFactor)
      }
    }

  override var orientation: Orientation = initialOrientation

  override var navigation: Navigation = initialNavigation

  override var windowPosture: WindowPosture = initialWindowPosture

  override var pointerPrecision: PointerPrecision = initialPointerPrecision

  override var keyboardKind: KeyboardKind = initialKeyboardKind

  override var hasCamera: Boolean = initialHasCamera

  override var hasMicrophone: Boolean = initialHasMicrophone

  override var viewingDistance: ViewingDistance = initialViewingDistance

  override var expand: ExpandAxis? = initialExpand

  override var maxHeight: Float? = initialMaxHeight

  override var maxWidth: Float? = initialMaxWidth

  override var scrollTo: ScrollTarget? = initialScrollTo

  /** Returns a property delegate that nullifies [parentDeviceId] and [parentDevice] whenever the property sees a different value. */
  private fun <T> invalidateIdOnPropertyChangeDelegate(initialValue: T) =
    object : ObservableProperty<T>(initialValue) {
      override fun afterChange(property: KProperty<*>, oldValue: T, newValue: T) {
        if (newValue != oldValue) {
          parentDeviceId = null
        }
      }
    }
}

/** Returns an immutable copy of this [MutableDeviceConfig] instance. */
internal fun MutableDeviceConfig.toImmutableConfig(): DeviceConfig =
  DeviceConfig(
    shape = this.shape,
    width = this.width,
    height = this.height,
    dimUnit = this.dimUnit,
    dpi = this.dpi,
    chinSize = this.chinSize,
    orientation = this.orientation,
    cutout = this.cutout,
    navigation = this.navigation,
    windowPosture = this.windowPosture,
    pointerPrecision = this.pointerPrecision,
    keyboardKind = this.keyboardKind,
    hasCamera = this.hasCamera,
    hasMicrophone = this.hasMicrophone,
    viewingDistance = this.viewingDistance,
    expand = this.expand,
    maxHeight = this.maxHeight,
    maxWidth = this.maxWidth,
    scrollTo = this.scrollTo,
    parentDeviceId = this.parentDeviceId,
    parentDevice = this.parentDevice,
  )

/** Returns a mutable copy of this [DeviceConfig] instance. */
fun DeviceConfig.toMutableConfig(): MutableDeviceConfig =
  MutableDeviceConfig(
    initialShape = this.shape,
    initialWidth = this.width,
    initialHeight = this.height,
    initialDimUnit = this.dimUnit,
    initialDpi = this.dpi,
    initialChinSize = this.chinSize,
    initialOrientation = this.orientation,
    initialCutout = this.cutout,
    initialNavigation = this.navigation,
    initialWindowPosture = this.windowPosture,
    initialPointerPrecision = this.pointerPrecision,
    initialKeyboardKind = this.keyboardKind,
    initialHasCamera = this.hasCamera,
    initialHasMicrophone = this.hasMicrophone,
    initialViewingDistance = this.viewingDistance,
    initialExpand = this.expand,
    initialMaxHeight = this.maxHeight,
    initialMaxWidth = this.maxWidth,
    initialScrollTo = this.scrollTo,
    initialBackingDeviceId = this.parentDeviceId,
    initialParentDevice = this.parentDevice,
  )

/** Convenience class to define an Android dimension by its number [value] and [unit]. */
private class AndroidDimension(val value: Float, val unit: DimUnit) {
  /** Returns the [value] converted to [targetUnit], using [dpi] as the screen density. */
  fun toUnit(targetUnit: DimUnit, dpi: Int): Float =
    when {
      unit == targetUnit -> value
      targetUnit == DimUnit.px -> value * dpi / Density.MEDIUM.dpiValue
      else -> value * Density.MEDIUM.dpiValue / dpi
    }
}

private fun parseAndroidNumberOrNull(text: String?): AndroidDimension? {
  if (text == null) return null
  val unit = text.takeLast(2)
  val dimUnit = enumValueOfOrNull<DimUnit>(unit) ?: return null
  val value = text.dropLast(2).toFloatOrNull() ?: return null
  return AndroidDimension(value = value, unit = dimUnit)
}

/** Parses the value of [PARAMETER_MAX_HEIGHT] or [PARAMETER_MAX_WIDTH]. Returns null if it's not a valid, positive dimension. */
private fun parseMaxSizeOrNull(text: String?): AndroidDimension? =
  parseAndroidNumberOrNull(text?.lowercase(Locale.US))?.takeIf { it.value.isFinite() && it.value.roundToInt() >= 1 }

/**
 * Parses the parameters of a DeviceSpec Language string (without the `spec:` prefix) into a name-value map. Malformed parameters are
 * ignored.
 */
private fun parseDeviceSpecParameters(configString: String, ignoreKeyCase: Boolean = false): Map<String, String> =
  configString
    .split(SEPARATOR)
    .filter { it.length >= 3 && it.contains(OPERATOR) }
    .associate { paramString ->
      val key = paramString.substringBefore(OPERATOR).trim().let { if (ignoreKeyCase) it.lowercase(Locale.US) else it }
      Pair(key, paramString.substringAfter(OPERATOR).trim())
    }

private fun Map<String, String>.specParam(parameterName: String): String? = this[parameterName.lowercase(Locale.US)]

/**
 * Parses the [ExpandSettings] of the given [deviceSpec]. Returns null if the [deviceSpec] is not a DeviceSpec Language string (`spec:...`),
 * if it doesn't have a valid [PARAMETER_EXPAND] parameter, or if its max size parameters are invalid.
 *
 * Unlike [DeviceConfig.toDeviceConfigOrNull], this does not need the list of available devices, so it can be used to configure the render
 * of a preview. Only the max size parameter matching the axis ([PARAMETER_MAX_HEIGHT] for [ExpandAxis.vertical] and [PARAMETER_MAX_WIDTH]
 * for [ExpandAxis.horizontal]) is returned in [ExpandSettings].
 */
fun parseExpandSettings(deviceSpec: String): ExpandSettings? {
  val trimmed = deviceSpec.trim()
  if (!trimmed.startsWith(DEVICE_BY_SPEC_PREFIX, ignoreCase = true) || !trimmed.contains(PARAMETER_EXPAND, ignoreCase = true)) {
    return null
  }
  val params = parseDeviceSpecParameters(trimmed.substring(DEVICE_BY_SPEC_PREFIX.length), ignoreKeyCase = true)
  return parseExpandSettings(params)
}

private fun parseExpandSettings(params: Map<String, String>): ExpandSettings? {
  val axis = params.specParam(PARAMETER_EXPAND)?.let(ExpandAxis::fromSpecValue) ?: return null
  val maxHeight =
    if (params.specParam(PARAMETER_MAX_HEIGHT) != null) {
      parseMaxSizeOrNull(params.specParam(PARAMETER_MAX_HEIGHT)) ?: return null
    } else {
      null
    }
  val maxWidth =
    if (params.specParam(PARAMETER_MAX_WIDTH) != null) {
      parseMaxSizeOrNull(params.specParam(PARAMETER_MAX_WIDTH)) ?: return null
    } else {
      null
    }
  if (maxHeight != null && maxWidth != null && maxHeight.unit != maxWidth.unit) {
    return null
  }
  if (params.specParam(PARAMETER_PARENT) == null) {
    val width = parseAndroidNumberOrNull(params.specParam(PARAMETER_WIDTH)) ?: return null
    val height = parseAndroidNumberOrNull(params.specParam(PARAMETER_HEIGHT)) ?: return null
    if (
      width.unit != height.unit || (maxHeight != null && maxHeight.unit != width.unit) || (maxWidth != null && maxWidth.unit != width.unit)
    ) {
      return null
    }
  }
  val maxSize =
    when (axis) {
      ExpandAxis.vertical -> maxHeight
      ExpandAxis.horizontal -> maxWidth
    }
  return ExpandSettings(axis = axis, maxSize = maxSize?.value, unit = maxSize?.unit)
}

/** Parsed expand/scrollTo device spec parameters used for telemetry. */
data class DeviceSpecExpandMetrics(
  val expandAxis: ExpandAxis?,
  val hasCustomMaxSize: Boolean,
  val scrollTo: ScrollTarget?,
  val expandSettings: ExpandSettings?,
)

/**
 * Parses the `expand`, `maxHeight`/`maxWidth`, and `scrollTo` parameters from [deviceSpec] for telemetry, or returns `null` if none of them
 * are present.
 */
fun parseDeviceSpecExpandMetrics(deviceSpec: String?): DeviceSpecExpandMetrics? {
  if (deviceSpec.isNullOrBlank()) return null
  val trimmed = deviceSpec.trim()
  if (!trimmed.startsWith(DEVICE_BY_SPEC_PREFIX, ignoreCase = true)) return null
  val params = parseDeviceSpecParameters(trimmed.substring(DEVICE_BY_SPEC_PREFIX.length), ignoreKeyCase = true)
  val expandAxis = params.specParam(PARAMETER_EXPAND)?.let(ExpandAxis::fromSpecValue)
  val hasCustomMaxSize = params.specParam(PARAMETER_MAX_HEIGHT) != null || params.specParam(PARAMETER_MAX_WIDTH) != null
  val scrollTo = params.specParam(PARAMETER_SCROLL_TO)?.let(ScrollTarget::fromSpecValue)
  if (expandAxis == null && !hasCustomMaxSize && scrollTo == null) return null
  return DeviceSpecExpandMetrics(
    expandAxis = expandAxis,
    hasCustomMaxSize = hasCustomMaxSize,
    scrollTo = scrollTo,
    expandSettings = parseExpandSettings(params),
  )
}

private fun StringBuilder.appendParamValue(parameterName: String, value: String): StringBuilder = append("$parameterName$OPERATOR$value")

private fun StringBuilder.appendSeparator(): StringBuilder = append(SEPARATOR)

/** The visual shape of the Device, usually applied as cutout. */
enum class Shape {
  Normal,
  Round,
}

/** Unit for the Device's width and height. */
enum class DimUnit {
  px,
  dp,
}

enum class Orientation {
  portrait,
  landscape,
}

enum class Cutout(val overlay: FrameworkOverlay) {
  none(FrameworkOverlay.CUTOUT_NONE),
  corner(FrameworkOverlay.CUTOUT_CORNER),
  double(FrameworkOverlay.CUTOUT_DOUBLE),
  punch_hole(FrameworkOverlay.CUTOUT_HOLE),
  tall(FrameworkOverlay.CUTOUT_TALL),
}

enum class Navigation {
  buttons,
  gesture,
}

enum class WindowPosture {
  flat,
  tabletop,
  book,
}

enum class PointerPrecision {
  coarse,
  fine,
  blunt,
  none,
}

enum class KeyboardKind {
  virtual,
  physical,
  none,
}

enum class ViewingDistance {
  near,
  medium,
  far,
}

/** Axis of the render area that grows to fit scrollable content, set with [PARAMETER_EXPAND]. */
enum class ExpandAxis {
  vertical,
  horizontal;

  companion object {
    /** Parses a [PARAMETER_EXPAND] value, or returns null if it's not a supported axis. */
    fun fromSpecValue(value: String): ExpandAxis? = enumValueOfOrNull<ExpandAxis>(value.lowercase(Locale.US))
  }
}

/** Where the vertically scrollable content of a preview is scrolled to, set with [PARAMETER_SCROLL_TO]. */
sealed interface ScrollTarget {
  /** Serialized value used in the device spec. */
  val specValue: String

  /** `scrollTo=end`: the content is scrolled to its end. */
  data object End : ScrollTarget {
    override val specValue = "end"
  }

  companion object {
    /** Targets that are written as a fixed keyword in the device spec. */
    val keywordTargets: List<ScrollTarget> = listOf(End)

    /** Parses a [PARAMETER_SCROLL_TO] value, or returns null if it's not a supported target. */
    fun fromSpecValue(value: String): ScrollTarget? = keywordTargets.firstOrNull { it.specValue == value.lowercase(Locale.US) }
  }
}
