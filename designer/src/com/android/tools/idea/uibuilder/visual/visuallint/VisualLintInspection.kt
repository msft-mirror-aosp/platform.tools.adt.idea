/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.idea.uibuilder.visual.visuallint

import com.android.tools.idea.uibuilder.visual.analytics.VisualLintUsageTracker
import com.android.tools.uicheck.UiCheckErrorType
import com.intellij.codeInspection.GlobalInspectionTool
import com.intellij.codeInspection.options.OptPane
import com.intellij.codeInspection.options.OptPane.checkbox
import com.intellij.codeInspection.options.OptPane.pane
import com.intellij.codeInspection.options.OptionController

abstract class VisualLintInspection(val type: UiCheckErrorType) : GlobalInspectionTool() {
  var runInBackground = true

  override fun worksInBatchModeOnly() = false

  override fun getShortName() = type.shortName

  override fun getOptionsPane(): OptPane = pane(checkbox(this::runInBackground.name, "Run in background"))

  override fun getOptionController(): OptionController {
    return super.getOptionController().onValueSet(this::runInBackground.name) {
      VisualLintUsageTracker.getInstance().trackBackgroundRuleStatusChanged(type, it as Boolean)
    }
  }
}

class AtfAnalyzerInspection : VisualLintInspection(UiCheckErrorType.ATF)

class BottomAppBarAnalyzerInspection : VisualLintInspection(UiCheckErrorType.BOTTOM_APP_BAR)

class BottomNavAnalyzerInspection : VisualLintInspection(UiCheckErrorType.BOTTOM_NAV)

class BoundsAnalyzerInspection : VisualLintInspection(UiCheckErrorType.BOUNDS)

class ButtonSizeAnalyzerInspection : VisualLintInspection(UiCheckErrorType.BUTTON_SIZE)

class LocaleAnalyzerInspection : VisualLintInspection(UiCheckErrorType.LOCALE_TEXT)

class LongTextAnalyzerInspection : VisualLintInspection(UiCheckErrorType.LONG_TEXT)

class OverlapAnalyzerInspection : VisualLintInspection(UiCheckErrorType.OVERLAP)

class SystemUiAnalyzerInspection : VisualLintInspection(UiCheckErrorType.SYSTEM_UI)

class TextFieldSizeAnalyzerInspection : VisualLintInspection(UiCheckErrorType.TEXT_FIELD_SIZE)

class WearMarginAnalyzerInspection : VisualLintInspection(UiCheckErrorType.WEAR_MARGIN)
