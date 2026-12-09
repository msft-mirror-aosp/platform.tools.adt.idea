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
package com.android.tools.idea.editors.strings

import com.android.ide.common.resources.Locale
import com.android.tools.idea.editors.strings.table.FrozenColumnTable
import com.intellij.openapi.actionSystem.DataKey

/** [DataKey]s provided to the actions of the Translations Editor popup menus. */
internal object PopupDataKeys {
  /** The panel the popup menu was opened on. */
  @JvmField val PANEL = DataKey.create<StringResourceViewPanel>("Android.TranslationsEditor.Panel")

  /** The table the popup menu was opened on. Always the table of [PANEL] (`PANEL.table`); provided for actions that only need a table. */
  @JvmField val TABLE = DataKey.create<FrozenColumnTable<*>>("Android.TranslationsEditor.Table")

  /**
   * The locales that the actions of a locale header popup menu apply to, computed once when the popup opens (see
   * [StringResourceViewPanel.getHeaderPopupLocales]), so that all its actions act on the same locales.
   */
  @JvmField val LOCALES = DataKey.create<List<Locale>>("Android.TranslationsEditor.Locales")
}
