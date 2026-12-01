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
import com.android.aapt.ConfigurationOuterClass.Configuration.LayoutDirection.LAYOUT_DIRECTION_RTL
import com.android.aapt.ConfigurationOuterClass.Configuration.Orientation.ORIENTATION_LAND
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeNight.UI_MODE_NIGHT_NIGHT
import com.android.aapt.ConfigurationOuterClass.Configuration.UiModeType.UI_MODE_TYPE_NORMAL
import com.android.aapt.Resources
import com.android.aapt.Resources.CompoundValue
import com.android.aapt.Resources.ConfigValue
import com.android.aapt.Resources.Entry
import com.android.aapt.Resources.EntryId
import com.android.aapt.Resources.FileReference
import com.android.aapt.Resources.Item
import com.android.aapt.Resources.Package
import com.android.aapt.Resources.PackageId
import com.android.aapt.Resources.Plural
import com.android.aapt.Resources.Plural.Arity.ONE
import com.android.aapt.Resources.Plural.Arity.OTHER
import com.android.aapt.Resources.Primitive
import com.android.aapt.Resources.Reference
import com.android.aapt.Resources.Reference.Type.ATTRIBUTE
import com.android.aapt.Resources.ResourceTable
import com.android.aapt.Resources.Type
import com.android.aapt.Resources.TypeId
import com.android.aapt.Resources.Value
import com.android.tools.idea.apk.viewer.resources.ResourceTypeTableModel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProtoResourceTableDataTest {

  @Test
  fun tableModel_formatsIdsNamesConfigsAndValues() {
    val defaultConfig = Configuration.getDefaultInstance()
    val frConfig = Configuration.newBuilder().setLocale("fr").build()
    val nightXhdpiConfig = Configuration.newBuilder().setUiModeNight(UI_MODE_NIGHT_NIGHT).setDensity(320).build()

    val table =
      ResourceTable.newBuilder()
        .addPackage(
          Package.newBuilder()
            .setPackageId(PackageId.newBuilder().setId(0x7f))
            .setPackageName("com.example.app")
            .addType(
              Type.newBuilder()
                .setTypeId(TypeId.newBuilder().setId(0x02))
                .setName("string")
                .addEntry(
                  Entry.newBuilder()
                    .setEntryId(EntryId.newBuilder().setId(0x0001))
                    .setName("app_name")
                    .addConfigValue(ConfigValue.newBuilder().setConfig(frConfig).setValue(stringValue("Mon App")))
                    .addConfigValue(ConfigValue.newBuilder().setConfig(defaultConfig).setValue(stringValue("My App")))
                )
                .addEntry(
                  Entry.newBuilder()
                    .setEntryId(EntryId.newBuilder().setId(0x0002))
                    .setName("only_default")
                    .addConfigValue(ConfigValue.newBuilder().setConfig(defaultConfig).setValue(stringValue("Hello")))
                )
            )
            .addType(
              Type.newBuilder()
                .setTypeId(TypeId.newBuilder().setId(0x03))
                .setName("color")
                .addEntry(
                  Entry.newBuilder()
                    .setEntryId(EntryId.newBuilder().setId(0x0000))
                    .setName("bg")
                    .addConfigValue(
                      ConfigValue.newBuilder()
                        .setConfig(nightXhdpiConfig)
                        .setValue(
                          Value.newBuilder()
                            .setItem(Item.newBuilder().setPrim(Primitive.newBuilder().setColorArgb8Value(0xFF112233.toInt())))
                        )
                    )
                )
            )
        )
        .build()

    val data = ProtoResourceTableData(table)
    assertThat(data.packages).hasSize(1)
    val pkg = data.packages[0]
    assertThat(pkg.name).isEqualTo("com.example.app")
    assertThat(pkg.types.map { it.name }).containsExactly("string", "color").inOrder()

    val stringType = pkg.types[0]
    assertThat(stringType.resourceCount).isEqualTo(2)
    assertThat(stringType.configurations).containsExactly("default", "fr").inOrder()
    val stringModel = ResourceTypeTableModel(stringType)
    assertThat(stringModel.columnCount).isEqualTo(4)
    assertThat(stringModel.getColumnName(0)).isEqualTo("ID")
    assertThat(stringModel.getColumnName(1)).isEqualTo("Name")
    // Default configuration is placed first even if encountered second.
    assertThat(stringModel.getColumnName(2)).isEqualTo("default")
    assertThat(stringModel.getColumnName(3)).isEqualTo("fr")

    assertThat(stringModel.rowCount).isEqualTo(2)
    assertThat(stringModel.getValueAt(0, 0)).isEqualTo("0x7f020001")
    assertThat(stringModel.getValueAt(0, 1)).isEqualTo("app_name")
    assertThat(stringModel.getValueAt(0, 2)).isEqualTo("My App")
    assertThat(stringModel.getValueAt(0, 3)).isEqualTo("Mon App")

    assertThat(stringModel.getValueAt(1, 0)).isEqualTo("0x7f020002")
    assertThat(stringModel.getValueAt(1, 1)).isEqualTo("only_default")
    assertThat(stringModel.getValueAt(1, 2)).isEqualTo("Hello")
    assertThat(stringModel.getValueAt(1, 3)).isEqualTo("")

    val colorType = pkg.types[1]
    val colorModel = ResourceTypeTableModel(colorType)
    assertThat(colorModel.getColumnName(2)).isEqualTo("night-xhdpi")
    assertThat(colorModel.getValueAt(0, 0)).isEqualTo("0x7f030000")
    assertThat(colorModel.getValueAt(0, 2)).isEqualTo("#FF112233")
  }

  @Test
  fun formatConfiguration_qualifiers() {
    assertThat(ProtoResourceTableData.formatConfiguration(Configuration.getDefaultInstance())).isEqualTo("default")
    assertThat(ProtoResourceTableData.formatConfiguration(Configuration.newBuilder().setUiModeType(UI_MODE_TYPE_NORMAL).build()))
      .isEqualTo("default")

    val config =
      Configuration.newBuilder()
        .setMcc(310)
        .setMnc(410)
        .setLocale("en-US")
        .setLayoutDirection(LAYOUT_DIRECTION_RTL)
        .setSmallestScreenWidthDp(600)
        .setOrientation(ORIENTATION_LAND)
        .setUiModeNight(UI_MODE_NIGHT_NIGHT)
        .setDensity(480)
        .setSdkVersion(34)
        .build()

    assertThat(ProtoResourceTableData.formatConfiguration(config)).isEqualTo("mcc310-mnc410-en-US-ldrtl-sw600dp-land-night-xxhdpi-v34")
  }

  @Test
  fun formatProtoValue_allCommonTypes() {
    val refValue = Value.newBuilder().setItem(Item.newBuilder().setRef(Reference.newBuilder().setName("string/app_name"))).build()
    assertThat(ProtoResourceTableData.formatProtoValue(refValue)).isEqualTo("@string/app_name")

    val attrRefValue =
      Value.newBuilder()
        .setItem(Item.newBuilder().setRef(Reference.newBuilder().setType(ATTRIBUTE).setName("android:attr/colorPrimary")))
        .build()
    assertThat(ProtoResourceTableData.formatProtoValue(attrRefValue)).isEqualTo("?android:attr/colorPrimary")

    val fileValue =
      Value.newBuilder().setItem(Item.newBuilder().setFile(FileReference.newBuilder().setPath("res/layout/activity_main.xml"))).build()
    assertThat(ProtoResourceTableData.formatProtoValue(fileValue)).isEqualTo("res/layout/activity_main.xml")

    val boolValue = Value.newBuilder().setItem(Item.newBuilder().setPrim(Primitive.newBuilder().setBooleanValue(true))).build()
    assertThat(ProtoResourceTableData.formatProtoValue(boolValue)).isEqualTo("true")

    val intValue = Value.newBuilder().setItem(Item.newBuilder().setPrim(Primitive.newBuilder().setIntDecimalValue(42))).build()
    assertThat(ProtoResourceTableData.formatProtoValue(intValue)).isEqualTo("42")

    // 16dp: mantissa=16 (<< 8), radix=0 (23p0), unit=1 (dp) -> 0x00001001
    val dimenValue = Value.newBuilder().setItem(Item.newBuilder().setPrim(Primitive.newBuilder().setDimensionValue(0x00001001))).build()
    assertThat(ProtoResourceTableData.formatProtoValue(dimenValue)).isEqualTo("16dp")

    val deprecatedDimenValue =
      Value.newBuilder()
        .setItem(
          Item.newBuilder().setPrim(@Suppress("DEPRECATION") Primitive.newBuilder().setDimensionValueDeprecated(Float.fromBits(0x00001001)))
        )
        .build()
    assertThat(ProtoResourceTableData.formatProtoValue(deprecatedDimenValue)).isEqualTo("16dp")

    val floatValue = Value.newBuilder().setItem(Item.newBuilder().setPrim(Primitive.newBuilder().setFloatValue(1.5f))).build()
    assertThat(ProtoResourceTableData.formatProtoValue(floatValue)).isEqualTo("1.5")

    val arrayValue =
      Value.newBuilder()
        .setCompoundValue(
          CompoundValue.newBuilder()
            .setArray(
              Resources.Array.newBuilder()
                .addElement(Resources.Array.Element.newBuilder().setItem(stringItem("a")))
                .addElement(Resources.Array.Element.newBuilder().setItem(stringItem("b")))
            )
        )
        .build()
    assertThat(ProtoResourceTableData.formatProtoValue(arrayValue)).isEqualTo("a, b")

    val pluralValue =
      Value.newBuilder()
        .setCompoundValue(
          CompoundValue.newBuilder()
            .setPlural(
              Plural.newBuilder()
                .addEntry(Plural.Entry.newBuilder().setArity(ONE).setItem(stringItem("1 item")))
                .addEntry(Plural.Entry.newBuilder().setArity(OTHER).setItem(stringItem("%d items")))
            )
        )
        .build()
    assertThat(ProtoResourceTableData.formatProtoValue(pluralValue)).isEqualTo("one=1 item, other=%d items")
  }

  private fun stringItem(value: String): Item = Item.newBuilder().setStr(Resources.String.newBuilder().setValue(value)).build()

  private fun stringValue(value: String): Value = Value.newBuilder().setItem(stringItem(value)).build()
}
