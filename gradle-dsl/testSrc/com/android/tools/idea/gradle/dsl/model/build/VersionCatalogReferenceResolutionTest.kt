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
package com.android.tools.idea.gradle.dsl.model.build

import com.android.tools.idea.gradle.dsl.TestFileNameImpl
import com.android.tools.idea.gradle.dsl.api.android.CompileSdkPreviewModel
import com.android.tools.idea.gradle.dsl.api.android.CompileSdkReleaseModel
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel
import com.android.tools.idea.gradle.dsl.model.GradleFileModelTestCase
import com.android.tools.idea.gradle.dsl.model.android.CompileSdkPropertyModelImpl.Companion.asCompileSdkString
import com.android.tools.idea.gradle.dsl.model.android.android
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.readText
import java.math.BigDecimal
import kotlin.jvm.java
import org.junit.Test

class VersionCatalogReferenceResolutionTest : GradleFileModelTestCase() {
  @Test
  @Throws(Exception::class)
  fun testResolveCatalogReference() {
    writeToVersionCatalogFile(
      """
      [versions]
      version = "Tiramisu"
      """
        .trimIndent()
    )
    writeToBuildFile(TestFileNameImpl.REFERENCE_RESOLUTION_FROM_VERSION_CATALOG)

    // test reading
    val projectModel = getProjectBuildModel()
    val gradleModel = projectModel.projectBuildModel!!
    val android = gradleModel.android()
    assertNotNull(android)
    val propertyModel = android.compileSdkVersion()
    assertThat(propertyModel.toCompileSdkConfig()).isNotNull()
    val version = propertyModel.toCompileSdkConfig()!!.getVersion()
    assertThat(version).isInstanceOf(CompileSdkPreviewModel::class.java)
    val preview = (version as CompileSdkPreviewModel)
    assertThat(preview.getVersion().valueType).isEqualTo(GradlePropertyModel.ValueType.STRING)
    assertThat(preview.getVersion().getValue(GradlePropertyModel.STRING_TYPE)).isEqualTo("Tiramisu")

    // update value
    preview.getVersion().setValue("xyz")
    assertThat(preview.getVersion().getValue(GradlePropertyModel.STRING_TYPE)).isEqualTo("xyz")
    WriteCommandAction.runWriteCommandAction(project) { projectModel.applyChanges() }
    // reread value again
    val newAndroid = getGradleBuildModel().android()
    assertNotNull(newAndroid)
    val newPropertyModel = newAndroid.compileSdkVersion()
    assertThat(newPropertyModel.toCompileSdkConfig()).isNotNull()
    val newVersion = newPropertyModel.toCompileSdkConfig()!!.getVersion()
    val newPreview = (newVersion as CompileSdkPreviewModel)
    assertThat(newPreview.getVersion().getValue(GradlePropertyModel.STRING_TYPE)).isEqualTo("xyz")

    assertThat(myVersionCatalogFile.readText().replace(" ", "")).contains("version=\"xyz\"")
  }

  @Test
  @Throws(Exception::class)
  fun testResolveCatalogReferenceWithToInteger() {
    writeToVersionCatalogFile(
      """
      [versions]
      version = "1"
      """
        .trimIndent()
    )
    writeToBuildFile(TestFileNameImpl.REFERENCE_RESOLUTION_FROM_VERSION_CATALOG_TO_INT)

    val projectModel = getProjectBuildModel()
    val gradleModel = projectModel.projectBuildModel!!
    val android = gradleModel.android()
    assertNotNull(android)
    val propertyModel = android.compileSdkVersion()
    assertThat(propertyModel.toCompileSdkConfig()).isNotNull()
    val version = propertyModel.toCompileSdkConfig()!!.getVersion()
    assertThat(version).isInstanceOf(CompileSdkReleaseModel::class.java)
    val release = (version as CompileSdkReleaseModel)
    assertThat(release.getVersion().valueType).isEqualTo(GradlePropertyModel.ValueType.INTEGER)
    assertThat(release.getVersion().getValue(GradlePropertyModel.INTEGER_TYPE)).isEqualTo(1)

    release.getVersion().setValue(2)
    assertThat(release.getVersion().getValue(GradlePropertyModel.INTEGER_TYPE)).isEqualTo(2)

    WriteCommandAction.runWriteCommandAction(project) { projectModel.applyChanges() }
    val newAndroid = getGradleBuildModel().android()
    assertNotNull(newAndroid)
    val newPropertyModel = newAndroid.compileSdkVersion()
    assertThat(newPropertyModel.toCompileSdkConfig()).isNotNull()
    val newVersion = newPropertyModel.toCompileSdkConfig()!!.getVersion()
    val newRelease = (newVersion as CompileSdkReleaseModel)
    assertThat(newRelease.getVersion().getValue(GradlePropertyModel.INTEGER_TYPE)).isEqualTo(2)

    assertThat(myVersionCatalogFile.readText().replace(" ", "")).contains("version=\"2\"")
  }

  @Test
  @Throws(Exception::class)
  fun testResolveCatalogReferenceInAssignment() {
    writeToVersionCatalogFile(
      """
      [versions]
      version = "Tiramisu"
      """
        .trimIndent()
    )
    writeToBuildFile(TestFileNameImpl.REFERENCE_RESOLUTION_FROM_VERSION_CATALOG_ASSIGNMENT)

    val android = getGradleBuildModel().android()
    assertNotNull(android)
    val propertyModel = android.compileSdkVersion()
    assertThat(propertyModel).isNotNull()
    assertThat(propertyModel.valueType).isEqualTo(GradlePropertyModel.ValueType.STRING)
    assertThat(propertyModel.toString()).isEqualTo("Tiramisu")
  }

  @Test
  @Throws(Exception::class)
  fun testResolveCatalogReferenceWithInAssignmentInt() {
    writeToVersionCatalogFile(
      """
      [versions]
      version = "1"
      """
        .trimIndent()
    )
    writeToBuildFile(TestFileNameImpl.REFERENCE_RESOLUTION_FROM_VERSION_CATALOG_ASSIGNMENT_INT)

    val android = getGradleBuildModel().android()
    assertNotNull(android)
    val propertyModel = android.compileSdkVersion()
    assertThat(propertyModel).isNotNull()
    assertThat(propertyModel.valueType).isEqualTo(GradlePropertyModel.ValueType.INTEGER)
    assertThat(propertyModel.toInt()).isEqualTo(1)
  }

  @Test
  @Throws(Exception::class)
  fun testResolveCatalogReferenceWithInterpolate() {
    writeToVersionCatalogFile(
      """
      [versions]
      version = "34"
      """
        .trimIndent()
    )
    writeToBuildFile(TestFileNameImpl.REFERENCE_RESOLUTION_FROM_VERSION_CATALOG_ASSIGNMENT_INTERPOLATE)

    val android = getGradleBuildModel().android()
    assertNotNull(android)
    val propertyModel = android.compileSdkVersion()
    assertThat(propertyModel).isNotNull()
    assertThat(propertyModel.valueType).isEqualTo(GradlePropertyModel.ValueType.INTERPOLATED)
    assertThat(propertyModel.toString()).isEqualTo("android-34")
  }

  @Test
  @Throws(Exception::class)
  fun testResolveMultilineCatalogReferenceInAssignmentInt() {
    writeToVersionCatalogFile(
      """
      [versions]
      compileSdk = "36"
      """
        .trimIndent()
    )
    writeToBuildFile(
      if (isGroovy) {
        """
        android {
          compileSdk =
              libs.versions.compileSdk
                  .get /* inline comment */ ()
                  // line comment
                  .toInteger()
        }
        """
          .trimIndent()
      } else {
        """
        android {
          compileSdk =
              libs.versions.compileSdk
                  .get()
                  /* block comment */
                  .toInt()
        }
        """
          .trimIndent()
      }
    )

    val expectedReferenceText = if (isGroovy) "libs.versions.compileSdk.get().toInteger()" else "libs.versions.compileSdk.get().toInt()"

    val android = getGradleBuildModel().android()
    assertNotNull(android)
    val propertyModel = android.compileSdkVersion()
    assertThat(propertyModel).isNotNull()
    assertThat(propertyModel.valueType).isEqualTo(GradlePropertyModel.ValueType.INTEGER)
    assertThat(propertyModel.toInt()).isEqualTo(36)
    assertThat(propertyModel.getRawValue(GradlePropertyModel.OBJECT_TYPE)?.toString()).isEqualTo(expectedReferenceText)
    assertThat(propertyModel.unresolvedModel.valueType).isEqualTo(GradlePropertyModel.ValueType.REFERENCE)
    assertThat(propertyModel.unresolvedModel.getValue(GradlePropertyModel.STRING_TYPE)).isEqualTo(expectedReferenceText)
  }

  @Test
  @Throws(Exception::class)
  fun testResolveCatalogReferenceInAssignmentIntAsStringAndWithMinor() {
    writeToVersionCatalogFile(
      """
      [versions]
      compileSdk = "36"
      compileSdkMinor = "2"
      """
        .trimIndent()
    )
    writeToBuildFile(
      if (isGroovy) {
        """
        android {
          compileSdk = libs.versions.compileSdk.get().toInteger()
          compileSdkMinor = 2
        }
        """
          .trimIndent()
      } else {
        """
        android {
          compileSdk = libs.versions.compileSdk.get().toInt()
          compileSdkMinor = 2
        }
        """
          .trimIndent()
      }
    )

    val android = getGradleBuildModel().android()
    assertNotNull(android)
    val propertyModel = android.compileSdkVersion()
    assertThat(propertyModel.valueType).isEqualTo(GradlePropertyModel.ValueType.INTEGER)
    assertThat(propertyModel.getValue(GradlePropertyModel.INTEGER_TYPE)).isNull()
    assertThat(propertyModel.getValue(GradlePropertyModel.STRING_TYPE)).isEqualTo("android-36.2")
    assertThat(propertyModel.asCompileSdkString()).isEqualTo("android-36.2")
  }

  @Test
  @Throws(Exception::class)
  fun testResolveCatalogReferenceForBothCompileSdkAndCompileSdkMinor() {
    writeToVersionCatalogFile(
      """
      [versions]
      compileSdk = "36"
      compileSdkMinor = "2"
      """
        .trimIndent()
    )
    writeToBuildFile(
      if (isGroovy) {
        """
        android {
          compileSdk = libs.versions.compileSdk.get().toInteger()
          compileSdkMinor = libs.versions.compileSdkMinor.get().toInteger()
        }
        """
          .trimIndent()
      } else {
        """
        android {
          compileSdk = libs.versions.compileSdk.get().toInt()
          compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()
        }
        """
          .trimIndent()
      }
    )

    val android = getGradleBuildModel().android()
    val catalogBothModel = android.compileSdkVersion()
    assertThat(catalogBothModel.valueType).isEqualTo(GradlePropertyModel.ValueType.INTEGER)
    assertThat(catalogBothModel.getValue(GradlePropertyModel.STRING_TYPE)).isEqualTo("android-36.2")
    assertThat(catalogBothModel.asCompileSdkString()).isEqualTo("android-36.2")
    assertThat(android.compileSdkMinor().valueAsString()).isEqualTo("2")
  }

  @Test
  @Throws(Exception::class)
  fun testUnresolvedCatalogReferenceWithMinorDoesNotProduceAndroidNull() {
    writeToVersionCatalogFile(
      """
      [versions]
      notAnInt = "invalid"
      """
        .trimIndent()
    )
    writeToBuildFile(
      if (isGroovy) {
        """
        android {
          compileSdk = libs.versions.notAnInt.get().toInteger()
          compileSdkMinor = 2
        }
        """
          .trimIndent()
      } else {
        """
        android {
          compileSdk = libs.versions.notAnInt.get().toInt()
          compileSdkMinor = 2
        }
        """
          .trimIndent()
      }
    )

    val propertyModel = getGradleBuildModel().android().compileSdkVersion()
    assertThat(propertyModel.valueType).isEqualTo(GradlePropertyModel.ValueType.NONE)
    assertThat(propertyModel.getValue(GradlePropertyModel.INTEGER_TYPE)).isNull()
    assertThat(propertyModel.getValue(GradlePropertyModel.STRING_TYPE)).isNull()
    assertThat(propertyModel.asCompileSdkString()).isNull()
  }

  @Test
  @Throws(Exception::class)
  fun testUnresolvedStringCatalogReferenceWithCompileSdkMinor() {
    checkUnresolvedStringCatalogCompileSdk("libs.versions.unknownSdk.get()", withCompileSdkMinor = true)
  }

  @Test
  @Throws(Exception::class)
  fun testUnresolvedStringCatalogReferenceWithoutCompileSdkMinor() {
    checkUnresolvedStringCatalogCompileSdk("libs.versions.unknownSdk.get()", withCompileSdkMinor = false)
  }

  @Test
  @Throws(Exception::class)
  fun testUnresolvedToStringCatalogReferenceWithCompileSdkMinor() {
    checkUnresolvedStringCatalogCompileSdk("libs.versions.unknownSdk.get().toString()", withCompileSdkMinor = true)
  }

  @Test
  @Throws(Exception::class)
  fun testUnresolvedToStringCatalogReferenceWithoutCompileSdkMinor() {
    checkUnresolvedStringCatalogCompileSdk("libs.versions.unknownSdk.get().toString()", withCompileSdkMinor = false)
  }

  private fun checkUnresolvedStringCatalogCompileSdk(reference: String, withCompileSdkMinor: Boolean) {
    writeToVersionCatalogFile(
      """
      [versions]
      compileSdk = "36"
      """
        .trimIndent()
    )
    val minorLine = if (withCompileSdkMinor) "\n  compileSdkMinor = 2" else ""
    writeToBuildFile("android {\n  namespace = libs.versions.unknownNamespace.get()\n  compileSdk = $reference$minorLine\n}\n")

    val android = getGradleBuildModel().android()
    val compileSdk = android.compileSdkVersion()
    assertThat(compileSdk.valueType).isEqualTo(GradlePropertyModel.ValueType.REFERENCE)
    assertThat(compileSdk.getValue(GradlePropertyModel.STRING_TYPE)).isNull()
    assertThat(compileSdk.getValue(GradlePropertyModel.INTEGER_TYPE)).isNull()
    assertThat(compileSdk.asCompileSdkString()).isNull()
    // The reference text itself is still available so that it can be displayed (e.g. in the Project Structure Dialog).
    assertThat(compileSdk.getRawValue(GradlePropertyModel.STRING_TYPE)).isEqualTo(reference)

    val namespace = android.namespace()
    assertThat(namespace.valueType).isEqualTo(GradlePropertyModel.ValueType.REFERENCE)
    assertThat(namespace.getValue(GradlePropertyModel.STRING_TYPE)).isNull()
    assertThat(namespace.valueAsString()).isNull()
    assertThat(namespace.toString()).isNull()
    assertThat(namespace.getRawValue(GradlePropertyModel.STRING_TYPE)).isEqualTo("libs.versions.unknownNamespace.get()")
    // Unresolved references keep falling back to the reference text.
    assertThat(namespace.forceString()).isEqualTo("libs.versions.unknownNamespace.get()")
  }

  @Test
  @Throws(Exception::class)
  fun testFailedCatalogTypeConversionsReportNoneValueType() {
    writeToVersionCatalogFile(
      """
      [versions]
      notANumber = "abc"
      notABoolean = "maybe"
      """
        .trimIndent()
    )
    val toInt = if (isGroovy) "toInteger" else "toInt"
    writeToBuildFile(
      """
      android {
        defaultConfig {
          versionCode = libs.versions.notANumber.get().$toInt()
          versionName = libs.versions.notANumber.get().toBigDecimal()
          multiDexEnabled = libs.versions.notABoolean.get().toBoolean()
        }
      }
      """
        .trimIndent()
    )

    val defaultConfig = getGradleBuildModel().android().defaultConfig()
    for (model in listOf(defaultConfig.versionCode(), defaultConfig.versionName(), defaultConfig.multiDexEnabled())) {
      assertThat(model.valueType).isEqualTo(GradlePropertyModel.ValueType.NONE)
      assertThat(model.getValue(GradlePropertyModel.OBJECT_TYPE)).isNull()
      assertThat(model.getValue(GradlePropertyModel.STRING_TYPE)).isNull()
      assertThat(model.valueAsString()).isNull()
      assertThrows(IllegalStateException::class.java) { model.forceString() }
    }
    assertThat(defaultConfig.versionCode().toInt()).isNull()
    assertThat(defaultConfig.versionName().toBigDecimal()).isNull()
    assertThat(defaultConfig.multiDexEnabled().toBoolean()).isNull()
  }

  @Test
  @Throws(Exception::class)
  fun testCatalogTypeConversionsReportConvertedValueType() {
    writeToVersionCatalogFile(
      """
      [versions]
      appId = "com.example.app"
      number = "7"
      decimal = "1.5"
      flag = "true"
      """
        .trimIndent()
    )
    val toInt = if (isGroovy) "toInteger" else "toInt"
    writeToBuildFile(
      """
      android {
        defaultConfig {
          applicationId = libs.versions.appId.get()
          versionCode = libs.versions.number.get().$toInt()
          versionName = libs.versions.decimal.get().toBigDecimal()
          multiDexEnabled = libs.versions.flag.get().toBoolean()
        }
      }
      """
        .trimIndent()
    )

    val defaultConfig = getGradleBuildModel().android().defaultConfig()
    val applicationId = defaultConfig.applicationId()
    assertThat(applicationId.valueType).isEqualTo(GradlePropertyModel.ValueType.STRING)
    assertThat(applicationId.valueAsString()).isEqualTo("com.example.app")
    assertThat(applicationId.forceString()).isEqualTo("com.example.app")

    val versionCode = defaultConfig.versionCode()
    assertThat(versionCode.valueType).isEqualTo(GradlePropertyModel.ValueType.INTEGER)
    assertThat(versionCode.toInt()).isEqualTo(7)
    assertThat(versionCode.valueAsString()).isEqualTo("7")
    assertThat(versionCode.forceString()).isEqualTo("7")

    val versionName = defaultConfig.versionName()
    assertThat(versionName.valueType).isEqualTo(GradlePropertyModel.ValueType.BIG_DECIMAL)
    assertThat(versionName.toBigDecimal()).isEqualTo(BigDecimal("1.5"))
    assertThat(versionName.forceString()).isEqualTo("1.5")

    val multiDexEnabled = defaultConfig.multiDexEnabled()
    assertThat(multiDexEnabled.valueType).isEqualTo(GradlePropertyModel.ValueType.BOOLEAN)
    assertThat(multiDexEnabled.toBoolean()).isTrue()
    assertThat(multiDexEnabled.forceString()).isEqualTo("true")
  }
}
