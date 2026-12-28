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
package com.android.tools.idea.compose.pickers.common.editingsupport

import com.android.tools.adtui.model.stdui.EDITOR_NO_ERROR
import com.android.tools.adtui.model.stdui.EditingErrorCategory
import com.android.tools.adtui.model.stdui.EditingValidation
import com.android.tools.idea.compose.preview.message
import com.android.tools.preview.MAX_FONT_SCALE

/** [EditingValidation] instance that validates for positive (>0) float numbers. */
class FloatValidator : EditingValidation {
  override fun invoke(editedValue: String?): Pair<EditingErrorCategory, String> {
    if (editedValue.isNullOrBlank()) return EDITOR_NO_ERROR
    return validateFloat(editedValue = editedValue, validateSuffix = true, canBeZero = false)
  }
}

/**
 * [EditingValidation] instance that validates the fontScale of a preview.
 *
 * A value above [MAX_FONT_SCALE] is only a warning, since the preview is still shown with [MAX_FONT_SCALE].
 */
class FontScaleValidator : EditingValidation {
  private val floatValidator = FloatValidator()

  override fun invoke(editedValue: String?): Pair<EditingErrorCategory, String> {
    val result = floatValidator(editedValue)
    if (result.first == EditingErrorCategory.ERROR) return result
    val fontScale = editedValue?.trim()?.toFloatOrNull() ?: return result
    if (fontScale > MAX_FONT_SCALE) {
      return Pair(EditingErrorCategory.WARNING, message("inspection.preview.font.scale.limit.description", MAX_FONT_SCALE))
    }
    return result
  }
}
