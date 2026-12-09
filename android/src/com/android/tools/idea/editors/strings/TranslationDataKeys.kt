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

import com.intellij.openapi.actionSystem.DataKey

/**
 * [DataKey]s describing what a Translations Editor action applies to.
 *
 * Key names identify `<string>` resources by name only. The same name can exist in several resource directories (see the Resource Folder
 * column of the Translations Editor), and a selection of one of those rows provides the name without its directory, so consumers must treat
 * a name as possibly referring to all of them.
 *
 * An absent key means no restriction: all keys (for [KEY_STRING_KEYS]) or all locales (for [KEY_LOCALES]). The consumer decides whether to
 * skip existing translations, and which keys it can translate at all.
 *
 * Actions can be contributed to these Translations Editor action groups, which provide these keys:
 * - [CELL_POPUP_GROUP_ID] (the cell popup menu) and the table itself: [KEY_STRING_KEYS] and [KEY_LOCALES] of the selection.
 * - [LOCALE_HEADER_POPUP_GROUP_ID] (the locale column header popup menu): only [KEY_LOCALES], the locales the menu applies to; no
 *   [KEY_STRING_KEYS], i.e. no key restriction.
 * - [TOOLBAR_GROUP_ID] (the toolbar, whose place is [TOOLBAR_PLACE]): none of these keys when a toolbar button (or an item of a popup group
 *   in the toolbar) is clicked, i.e. no key or locale restriction, regardless of the selection. An action of this group that is invoked
 *   from a shortcut or Find Action while the table has focus gets the keys of the table's selection instead.
 */
object TranslationDataKeys {
  /** ID of the action group of the Translations Editor cell popup menu. */
  const val CELL_POPUP_GROUP_ID = "TranslationsEditor.CellPopupGroup"

  /** ID of the action group of the Translations Editor locale column header popup menu. */
  const val LOCALE_HEADER_POPUP_GROUP_ID = "TranslationsEditor.LocaleHeaderPopupGroup"

  /** ID of the action group of the Translations Editor toolbar. */
  const val TOOLBAR_GROUP_ID = "TranslationsEditor.ToolbarGroup"

  /** The action place of the Translations Editor toolbar. */
  const val TOOLBAR_PLACE = "TranslationsEditorToolbar"

  /**
   * Names of the string resource keys an action applies to, e.g. the selected rows of the Translations Editor; absent = no key restriction.
   * The names are not filtered: they may include keys that are untranslatable (`translatable="false"`, `donottranslate.xml`) or not
   * editable (e.g. dynamic Gradle resources), which a consumer that writes translations must skip.
   */
  @JvmField val KEY_STRING_KEYS = DataKey.create<List<String>>("Android.Translation.StringKeys")

  /** Target locales in resource-qualifier form (e.g. "fr", "pt-rBR"), e.g. the selected locale columns; absent = no locale restriction. */
  @JvmField val KEY_LOCALES = DataKey.create<List<String>>("Android.Translation.Locales")
}
