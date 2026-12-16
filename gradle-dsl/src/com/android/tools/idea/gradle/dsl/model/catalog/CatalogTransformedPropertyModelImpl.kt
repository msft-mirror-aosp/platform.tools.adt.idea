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
package com.android.tools.idea.gradle.dsl.model.catalog

import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel.ValueType.BIG_DECIMAL
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel.ValueType.BOOLEAN
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel.ValueType.INTEGER
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel.ValueType.NONE
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel.ValueType.REFERENCE
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel.ValueType.STRING
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel.ValueType.UNKNOWN
import com.android.tools.idea.gradle.dsl.api.util.TypeReference
import com.android.tools.idea.gradle.dsl.model.ext.GradlePropertyModelImpl
import com.android.tools.idea.gradle.dsl.model.ext.ResolvedPropertyModelImpl
import java.math.BigDecimal

/**
 * Wrap and reference with transformed result type like: libs.versions.version.get().toInteger() that reference to version = "34" Is used
 * for catalog references. Referenced element always has string type so need to transform result according to suffix (ie `toInteger()`)
 */
class CatalogTransformedPropertyModelImpl(realModel: GradlePropertyModelImpl, val realType: GradlePropertyModel.ValueType) :
  ResolvedPropertyModelImpl(realModel) {
  val supportedTypes = listOf(STRING, INTEGER, BIG_DECIMAL, BOOLEAN)

  init {
    require(realType in supportedTypes)
  }

  /**
   * Returns [realType] only if the catalog reference resolves to a value that can be converted to [realType]. An unresolved reference
   * reports [REFERENCE] (or [UNKNOWN]), and a value that cannot be converted (e.g. `"abc".toInt()`) reports [NONE].
   */
  override fun getValueType(): GradlePropertyModel.ValueType {
    val resolvedModel = resolveModel()
    return when {
      convertResolvedValue(resolvedModel) != null -> realType
      resolvedModel.valueType == REFERENCE || resolvedModel.valueType == UNKNOWN -> resolvedModel.valueType
      else -> NONE
    }
  }

  override fun setValue(value: Any) {
    resolveModel().setValue(value.toString())
  }

  override fun <T> getValue(typeReference: TypeReference<T>): T? {
    val result = convertResolvedValue(resolveModel()) ?: return null
    return typeReference.castTo(result) ?: if (typeReference.type == String::class.java) typeReference.castTo(result.toString()) else null
  }

  /**
   * Converts the value of the resolved catalog entry to [realType]. Returns null if the reference could not be resolved to a simple value
   * (in which case [resolvedModel] still holds the reference text rather than a value) or if the conversion fails.
   */
  private fun convertResolvedValue(resolvedModel: GradlePropertyModelImpl): Any? {
    if (resolvedModel.valueType !in supportedTypes) return null
    val strValue: String = resolvedModel.getValue(STRING_TYPE) ?: return null
    return when (realType) {
      INTEGER -> strValue.toIntOrNull()
      BIG_DECIMAL -> strValue.toBigDecimalOrNull()
      BOOLEAN -> strValue.toBooleanStrictOrNull()
      STRING -> strValue
      else -> null
    }
  }

  override fun valueAsString(): String? {
    return getValue(STRING_TYPE)
  }

  override fun toInt(): Int? {
    return getValue(INTEGER_TYPE)
  }

  override fun toBigDecimal(): BigDecimal? {
    return getValue(BIG_DECIMAL_TYPE)
  }

  override fun toBoolean(): Boolean? {
    return getValue(BOOLEAN_TYPE)
  }

  override fun toString(): String? {
    return getValue(STRING_TYPE)
  }

  /**
   * Returns the converted value as a String. Unresolved references keep returning the reference text (as for any other unresolved
   * [com.android.tools.idea.gradle.dsl.api.ext.ResolvedPropertyModel]), while values that cannot be converted to [realType] are rejected.
   */
  override fun forceString(): String {
    val type = valueType
    if (type == REFERENCE || type == UNKNOWN) return super.forceString()
    return checkNotNull(toString()) { "Value of $fullyQualifiedName cannot be converted to $realType" }
  }
}
