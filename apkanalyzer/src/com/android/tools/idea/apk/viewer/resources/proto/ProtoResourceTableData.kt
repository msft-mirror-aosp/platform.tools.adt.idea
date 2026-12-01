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
package com.android.tools.idea.apk.viewer.resources.proto

import com.android.aapt.ConfigurationOuterClass.Configuration
import com.android.aapt.ConfigurationOuterClass.Configuration.GrammaticalGender.GRAM_GENDER_FEMININE
import com.android.aapt.ConfigurationOuterClass.Configuration.GrammaticalGender.GRAM_GENDER_MASCULINE
import com.android.aapt.ConfigurationOuterClass.Configuration.GrammaticalGender.GRAM_GENDER_NEUTER
import com.android.aapt.ConfigurationOuterClass.Configuration.Hdr.HDR_HIGHDR
import com.android.aapt.ConfigurationOuterClass.Configuration.Hdr.HDR_LOWDR
import com.android.aapt.ConfigurationOuterClass.Configuration.Keyboard.KEYBOARD_NOKEYS
import com.android.aapt.ConfigurationOuterClass.Configuration.Keyboard.KEYBOARD_QWERTY
import com.android.aapt.ConfigurationOuterClass.Configuration.Keyboard.KEYBOARD_TWELVEKEY
import com.android.aapt.ConfigurationOuterClass.Configuration.KeysHidden.KEYS_HIDDEN_KEYSEXPOSED
import com.android.aapt.ConfigurationOuterClass.Configuration.KeysHidden.KEYS_HIDDEN_KEYSHIDDEN
import com.android.aapt.ConfigurationOuterClass.Configuration.KeysHidden.KEYS_HIDDEN_KEYSSOFT
import com.android.aapt.ConfigurationOuterClass.Configuration.LayoutDirection.LAYOUT_DIRECTION_LTR
import com.android.aapt.ConfigurationOuterClass.Configuration.LayoutDirection.LAYOUT_DIRECTION_RTL
import com.android.aapt.ConfigurationOuterClass.Configuration.NavHidden.NAV_HIDDEN_NAVEXPOSED
import com.android.aapt.ConfigurationOuterClass.Configuration.NavHidden.NAV_HIDDEN_NAVHIDDEN
import com.android.aapt.ConfigurationOuterClass.Configuration.Navigation.NAVIGATION_DPAD
import com.android.aapt.ConfigurationOuterClass.Configuration.Navigation.NAVIGATION_NONAV
import com.android.aapt.ConfigurationOuterClass.Configuration.Navigation.NAVIGATION_TRACKBALL
import com.android.aapt.ConfigurationOuterClass.Configuration.Navigation.NAVIGATION_WHEEL
import com.android.aapt.ConfigurationOuterClass.Configuration.Orientation.ORIENTATION_LAND
import com.android.aapt.ConfigurationOuterClass.Configuration.Orientation.ORIENTATION_PORT
import com.android.aapt.ConfigurationOuterClass.Configuration.Orientation.ORIENTATION_SQUARE
import com.android.aapt.ConfigurationOuterClass.Configuration.ScreenLayoutLong.SCREEN_LAYOUT_LONG_LONG
import com.android.aapt.ConfigurationOuterClass.Configuration.ScreenLayoutLong.SCREEN_LAYOUT_LONG_NOTLONG
import com.android.aapt.ConfigurationOuterClass.Configuration.ScreenLayoutSize.SCREEN_LAYOUT_SIZE_LARGE
import com.android.aapt.ConfigurationOuterClass.Configuration.ScreenLayoutSize.SCREEN_LAYOUT_SIZE_NORMAL
import com.android.aapt.ConfigurationOuterClass.Configuration.ScreenLayoutSize.SCREEN_LAYOUT_SIZE_SMALL
import com.android.aapt.ConfigurationOuterClass.Configuration.ScreenLayoutSize.SCREEN_LAYOUT_SIZE_XLARGE
import com.android.aapt.ConfigurationOuterClass.Configuration.ScreenRound.SCREEN_ROUND_NOTROUND
import com.android.aapt.ConfigurationOuterClass.Configuration.ScreenRound.SCREEN_ROUND_ROUND
import com.android.aapt.ConfigurationOuterClass.Configuration.Touchscreen.TOUCHSCREEN_FINGER
import com.android.aapt.ConfigurationOuterClass.Configuration.Touchscreen.TOUCHSCREEN_NOTOUCH
import com.android.aapt.ConfigurationOuterClass.Configuration.Touchscreen.TOUCHSCREEN_STYLUS
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeNight.UI_MODE_NIGHT_NIGHT
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeNight.UI_MODE_NIGHT_NOTNIGHT
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeType.UI_MODE_TYPE_APPLIANCE
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeType.UI_MODE_TYPE_CAR
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeType.UI_MODE_TYPE_DESK
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeType.UI_MODE_TYPE_TELEVISION
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeType.UI_MODE_TYPE_VRHEADSET
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeType.UI_MODE_TYPE_WATCH
import com.android.aapt.ConfigurationOuterClass.Configuration.WideColorGamut.WIDE_COLOR_GAMUT_NOWIDECG
import com.android.aapt.ConfigurationOuterClass.Configuration.WideColorGamut.WIDE_COLOR_GAMUT_WIDECG
import com.android.aapt.Resources.CompoundValue
import com.android.aapt.Resources.CompoundValue.ValueCase.ARRAY
import com.android.aapt.Resources.CompoundValue.ValueCase.ATTR
import com.android.aapt.Resources.CompoundValue.ValueCase.MACRO
import com.android.aapt.Resources.CompoundValue.ValueCase.PLURAL
import com.android.aapt.Resources.CompoundValue.ValueCase.STYLE
import com.android.aapt.Resources.CompoundValue.ValueCase.STYLEABLE
import com.android.aapt.Resources.Item
import com.android.aapt.Resources.Item.ValueCase.FILE
import com.android.aapt.Resources.Item.ValueCase.ID
import com.android.aapt.Resources.Item.ValueCase.PRIM
import com.android.aapt.Resources.Item.ValueCase.RAW_STR
import com.android.aapt.Resources.Item.ValueCase.REF
import com.android.aapt.Resources.Item.ValueCase.STR
import com.android.aapt.Resources.Item.ValueCase.STYLED_STR
import com.android.aapt.Resources.Package
import com.android.aapt.Resources.Primitive
import com.android.aapt.Resources.Primitive.OneofValueCase
import com.android.aapt.Resources.Primitive.OneofValueCase.BOOLEAN_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.COLOR_ARGB4_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.COLOR_ARGB8_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.COLOR_RGB4_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.COLOR_RGB8_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.DIMENSION_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.EMPTY_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.FLOAT_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.FRACTION_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.INT_DECIMAL_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.INT_HEXADECIMAL_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.NULL_VALUE
import com.android.aapt.Resources.Primitive.OneofValueCase.ONEOFVALUE_NOT_SET
import com.android.aapt.Resources.Reference
import com.android.aapt.Resources.Reference.Type.ATTRIBUTE
import com.android.aapt.Resources.ResourceTable
import com.android.aapt.Resources.Type
import com.android.aapt.Resources.Value
import com.android.aapt.Resources.Value.ValueCase.COMPOUND_VALUE
import com.android.aapt.Resources.Value.ValueCase.ITEM
import com.android.tools.apk.analyzer.BinaryXmlParser
import com.android.tools.idea.apk.viewer.resources.ResourcePackageData
import com.android.tools.idea.apk.viewer.resources.ResourceTableData
import com.android.tools.idea.apk.viewer.resources.ResourceTypeData
import com.google.devrel.gmscore.tools.apk.arsc.ResourceIdentifier
import com.google.devrel.gmscore.tools.apk.arsc.ResourceValue
import com.google.devrel.gmscore.tools.apk.arsc.ResourceValue.Type.DIMENSION
import com.google.devrel.gmscore.tools.apk.arsc.ResourceValue.Type.FRACTION
import com.google.devrel.gmscore.tools.apk.arsc.ResourceValue.Type.INT_COLOR_ARGB4
import com.google.devrel.gmscore.tools.apk.arsc.ResourceValue.Type.INT_COLOR_ARGB8
import com.google.devrel.gmscore.tools.apk.arsc.ResourceValue.Type.INT_COLOR_RGB4
import com.google.devrel.gmscore.tools.apk.arsc.ResourceValue.Type.INT_COLOR_RGB8
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import org.jetbrains.annotations.VisibleForTesting

/** [ResourceTableData] backed by an AAB proto [ResourceTable] (`resources.pb`). */
internal class ProtoResourceTableData(resourceTable: ResourceTable) : ResourceTableData {
  override val packages: List<ResourcePackageData> = resourceTable.packageList.map { ProtoResourcePackageData(it) }

  companion object {
    private val DECIMAL_FORMAT = ThreadLocal.withInitial { DecimalFormat("0.######", DecimalFormatSymbols.getInstance(Locale.ROOT)) }

    private const val DENSITY_DPI_LDPI = 120
    private const val DENSITY_DPI_MDPI = 160
    private const val DENSITY_DPI_TVDPI = 213
    private const val DENSITY_DPI_HDPI = 240
    private const val DENSITY_DPI_XHDPI = 320
    private const val DENSITY_DPI_XXHDPI = 480
    private const val DENSITY_DPI_XXXHDPI = 640
    private const val DENSITY_DPI_ANY = 0xFFFE
    private const val DENSITY_DPI_NONE = 0xFFFF

    @VisibleForTesting
    internal fun formatConfiguration(config: Configuration): String {
      if (config == Configuration.getDefaultInstance()) {
        return "default"
      }
      val parts = mutableListOf<String>()
      if (config.mcc != 0) parts += "mcc${config.mcc}"
      if (config.mnc != 0) parts += "mnc${config.mnc}"
      if (config.locale.isNotEmpty()) parts += config.locale
      when (config.grammaticalGender) {
        GRAM_GENDER_NEUTER -> parts += "neuter"
        GRAM_GENDER_FEMININE -> parts += "feminine"
        GRAM_GENDER_MASCULINE -> parts += "masculine"
        else -> Unit
      }
      when (config.layoutDirection) {
        LAYOUT_DIRECTION_LTR -> parts += "ldltr"
        LAYOUT_DIRECTION_RTL -> parts += "ldrtl"
        else -> Unit
      }
      if (config.smallestScreenWidthDp != 0) parts += "sw${config.smallestScreenWidthDp}dp"
      if (config.screenWidthDp != 0) parts += "w${config.screenWidthDp}dp"
      if (config.screenHeightDp != 0) parts += "h${config.screenHeightDp}dp"
      when (config.screenLayoutSize) {
        SCREEN_LAYOUT_SIZE_SMALL -> parts += "small"
        SCREEN_LAYOUT_SIZE_NORMAL -> parts += "normal"
        SCREEN_LAYOUT_SIZE_LARGE -> parts += "large"
        SCREEN_LAYOUT_SIZE_XLARGE -> parts += "xlarge"
        else -> Unit
      }
      when (config.screenLayoutLong) {
        SCREEN_LAYOUT_LONG_LONG -> parts += "long"
        SCREEN_LAYOUT_LONG_NOTLONG -> parts += "notlong"
        else -> Unit
      }
      when (config.screenRound) {
        SCREEN_ROUND_ROUND -> parts += "round"
        SCREEN_ROUND_NOTROUND -> parts += "notround"
        else -> Unit
      }
      when (config.wideColorGamut) {
        WIDE_COLOR_GAMUT_WIDECG -> parts += "widecg"
        WIDE_COLOR_GAMUT_NOWIDECG -> parts += "nowidecg"
        else -> Unit
      }
      when (config.hdr) {
        HDR_HIGHDR -> parts += "highdr"
        HDR_LOWDR -> parts += "lowdr"
        else -> Unit
      }
      when (config.orientation) {
        ORIENTATION_PORT -> parts += "port"
        ORIENTATION_LAND -> parts += "land"
        ORIENTATION_SQUARE -> parts += "square"
        else -> Unit
      }
      when (config.uiModeType) {
        UI_MODE_TYPE_DESK -> parts += "desk"
        UI_MODE_TYPE_CAR -> parts += "car"
        UI_MODE_TYPE_TELEVISION -> parts += "television"
        UI_MODE_TYPE_APPLIANCE -> parts += "appliance"
        UI_MODE_TYPE_WATCH -> parts += "watch"
        UI_MODE_TYPE_VRHEADSET -> parts += "vrheadset"
        else -> Unit
      }
      when (config.uiModeNight) {
        UI_MODE_NIGHT_NIGHT -> parts += "night"
        UI_MODE_NIGHT_NOTNIGHT -> parts += "notnight"
        else -> Unit
      }
      if (config.density != 0) {
        parts +=
          when (config.density) {
            DENSITY_DPI_LDPI -> "ldpi"
            DENSITY_DPI_MDPI -> "mdpi"
            DENSITY_DPI_TVDPI -> "tvdpi"
            DENSITY_DPI_HDPI -> "hdpi"
            DENSITY_DPI_XHDPI -> "xhdpi"
            DENSITY_DPI_XXHDPI -> "xxhdpi"
            DENSITY_DPI_XXXHDPI -> "xxxhdpi"
            DENSITY_DPI_ANY -> "anydpi"
            DENSITY_DPI_NONE -> "nodpi"
            else -> "${config.density}dpi"
          }
      }
      when (config.touchscreen) {
        TOUCHSCREEN_NOTOUCH -> parts += "notouch"
        TOUCHSCREEN_STYLUS -> parts += "stylus"
        TOUCHSCREEN_FINGER -> parts += "finger"
        else -> Unit
      }
      when (config.keysHidden) {
        KEYS_HIDDEN_KEYSEXPOSED -> parts += "keysexposed"
        KEYS_HIDDEN_KEYSHIDDEN -> parts += "keyshidden"
        KEYS_HIDDEN_KEYSSOFT -> parts += "keyssoft"
        else -> Unit
      }
      when (config.keyboard) {
        KEYBOARD_NOKEYS -> parts += "nokeys"
        KEYBOARD_QWERTY -> parts += "qwerty"
        KEYBOARD_TWELVEKEY -> parts += "12key"
        else -> Unit
      }
      when (config.navHidden) {
        NAV_HIDDEN_NAVEXPOSED -> parts += "navexposed"
        NAV_HIDDEN_NAVHIDDEN -> parts += "navhidden"
        else -> Unit
      }
      when (config.navigation) {
        NAVIGATION_NONAV -> parts += "nonav"
        NAVIGATION_DPAD -> parts += "dpad"
        NAVIGATION_TRACKBALL -> parts += "trackball"
        NAVIGATION_WHEEL -> parts += "wheel"
        else -> Unit
      }
      if (config.screenWidth != 0 || config.screenHeight != 0) {
        parts += "${config.screenWidth}x${config.screenHeight}"
      }
      if (config.sdkVersion != 0) parts += "v${config.sdkVersion}"
      if (config.product.isNotEmpty()) parts += config.product

      return when (parts.isEmpty()) {
        true -> "default"
        false -> parts.joinToString("-")
      }
    }

    @VisibleForTesting
    internal fun formatProtoValue(value: Value): String =
      when (value.valueCase) {
        ITEM -> formatItem(value.item)
        COMPOUND_VALUE -> formatCompoundValue(value.compoundValue)
        Value.ValueCase.VALUE_NOT_SET,
        null -> ""
      }

    private fun formatItem(item: Item): String =
      when (item.valueCase) {
        REF -> formatReference(item.ref)
        STR -> item.str.value
        RAW_STR -> item.rawStr.value
        STYLED_STR -> item.styledStr.value
        FILE -> item.file.path
        ID -> ""
        PRIM -> formatPrimitive(item.prim)
        Item.ValueCase.VALUE_NOT_SET,
        null -> ""
      }

    private fun formatReference(ref: Reference): String {
      val prefix = buildString {
        append(if (ref.type == ATTRIBUTE) "?" else "@")
        if (ref.private) append("*")
      }
      return when {
        ref.name.isNotEmpty() -> "$prefix${ref.name}"
        ref.id != 0 -> "$prefix${String.format("0x%08x", ref.id)}"
        else -> "@null"
      }
    }

    private fun formatPrimitive(prim: Primitive): String =
      when (prim.oneofValueCase) {
        NULL_VALUE -> "@null"
        EMPTY_VALUE -> "@empty"
        FLOAT_VALUE -> DECIMAL_FORMAT.get().format(prim.floatValue)
        DIMENSION_VALUE -> formatBinaryResourceValue(DIMENSION, prim.dimensionValue)
        FRACTION_VALUE -> formatBinaryResourceValue(FRACTION, prim.fractionValue)
        @Suppress("DEPRECATION") OneofValueCase.DIMENSION_VALUE_DEPRECATED ->
          formatBinaryResourceValue(DIMENSION, @Suppress("DEPRECATION") prim.dimensionValueDeprecated.toRawBits())
        @Suppress("DEPRECATION") OneofValueCase.FRACTION_VALUE_DEPRECATED ->
          formatBinaryResourceValue(FRACTION, @Suppress("DEPRECATION") prim.fractionValueDeprecated.toRawBits())
        INT_DECIMAL_VALUE -> prim.intDecimalValue.toString()
        INT_HEXADECIMAL_VALUE -> "0x${Integer.toHexString(prim.intHexadecimalValue)}"
        BOOLEAN_VALUE -> prim.booleanValue.toString()
        COLOR_ARGB8_VALUE -> formatBinaryResourceValue(INT_COLOR_ARGB8, prim.colorArgb8Value)
        COLOR_RGB8_VALUE -> formatBinaryResourceValue(INT_COLOR_RGB8, prim.colorRgb8Value)
        COLOR_ARGB4_VALUE -> formatBinaryResourceValue(INT_COLOR_ARGB4, prim.colorArgb4Value)
        COLOR_RGB4_VALUE -> formatBinaryResourceValue(INT_COLOR_RGB4, prim.colorRgb4Value)
        ONEOFVALUE_NOT_SET,
        null -> ""
      }

    private fun formatBinaryResourceValue(type: ResourceValue.Type, data: Int): String =
      BinaryXmlParser.formatValue(
        ResourceValue.builder().size(ResourceValue.SIZE).type(type).data(data).build(),
        null,
      )

    private fun formatCompoundValue(compound: CompoundValue): String =
      when (compound.valueCase) {
        STYLE -> {
          val style = compound.style
          val items = mutableListOf<String>()
          if (style.hasParent() && (style.parent.name.isNotEmpty() || style.parent.id != 0)) {
            items += "parent=${formatReference(style.parent)}"
          }
          for (entry in style.entryList) {
            items += "${formatReference(entry.key)}=${formatItem(entry.item)}"
          }
          items.joinToString(", ")
        }
        ARRAY -> compound.array.elementList.joinToString(", ") { formatItem(it.item) }
        PLURAL -> compound.plural.entryList.joinToString(", ") { "${it.arity.name.lowercase()}=${formatItem(it.item)}" }
        ATTR -> {
          val attr = compound.attr
          when (attr.symbolList.isNotEmpty()) {
            true -> attr.symbolList.joinToString(", ") { "${formatReference(it.name)}=${it.value}" }
            false -> "format=0x${Integer.toHexString(attr.formatFlags)}"
          }
        }
        STYLEABLE -> compound.styleable.entryList.joinToString(", ") { formatReference(it.attr) }
        MACRO -> compound.macro.rawString
        CompoundValue.ValueCase.VALUE_NOT_SET,
        null -> ""
      }
  }
}

private class ProtoResourcePackageData(private val pkg: Package) : ResourcePackageData {
  override val name: String
    get() = pkg.packageName

  override val types: List<ResourceTypeData> by lazy {
    val packageId = pkg.packageId.id
    pkg.typeList.map { ProtoResourceTypeData(packageId, it) }
  }
}

private class ProtoResourceTypeData(
  private val packageId: Int,
  private val type: Type,
) : ResourceTypeData {
  private val configs: List<Configuration> by lazy {
    val allConfigs = LinkedHashSet<Configuration>()
    for (entry in type.entryList) {
      for (configValue in entry.configValueList) {
        allConfigs.add(configValue.config)
      }
    }
    val defaultConfig = Configuration.getDefaultInstance()
    when (allConfigs.remove(defaultConfig)) {
      true -> listOf(defaultConfig) + allConfigs
      false -> allConfigs.toList()
    }
  }

  private val valuesByEntry: List<Map<Configuration, Value>> by lazy {
    type.entryList.map { entry -> entry.configValueList.associate { it.config to it.value } }
  }

  override val name: String
    get() = type.name

  override val resourceCount: Int
    get() = type.entryCount

  override val configurations: List<String> by lazy { configs.map { ProtoResourceTableData.formatConfiguration(it) } }

  override fun getResourceId(resourceIndex: Int): String =
    ResourceIdentifier.create(packageId, type.typeId.id, type.getEntry(resourceIndex).entryId.id).asHexString()

  override fun getResourceName(resourceIndex: Int): String = type.getEntry(resourceIndex).name

  override fun getValue(resourceIndex: Int, configIndex: Int): String {
    val value = valuesByEntry[resourceIndex][configs[configIndex]] ?: return ""
    return ProtoResourceTableData.formatProtoValue(value)
  }
}
