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
import com.intellij.CommonBundle
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import org.jetbrains.android.util.AndroidBundle

/**
 * Removes the locale of the Translations Editor column header that the popup menu was opened on, or all selected locales if several locale
 * columns are selected and the header is one of them.
 *
 * The locales are [PopupDataKeys.LOCALES] of the popup data context, computed from the selection when the popup opens (see
 * [StringResourceViewPanel.getHeaderPopupLocales]), the same ones as the popup's [TranslationDataKeys.KEY_LOCALES].
 *
 * Invoked from elsewhere (a keyboard shortcut or Find Action), the action removes the locales of the selected columns, always after a
 * confirmation.
 */
class RemoveLocaleAction : AnAction(), DumbAware {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val locales = getLocales(e)
    e.presentation.isEnabledAndVisible = locales.isNotEmpty()
    if (locales.isNotEmpty()) {
      e.presentation.text = getText(locales)
    }
  }

  private fun getText(locales: List<Locale>): String =
    if (locales.size > 1) AndroidBundle.message("android.translations.editor.remove.locales", locales.size) else templatePresentation.text

  override fun actionPerformed(e: AnActionEvent) {
    val panel = e.getData(PopupDataKeys.PANEL) ?: return
    val locales = getLocales(e)
    if (locales.isEmpty()) return
    val title = getText(locales)
    if (panel.isDisposed || panel.project.isDisposed || panel.facet.isDisposed) return
    // Removing one locale from the popup of its header needs no confirmation: the user pointed at it.
    val isFromHeaderPopup = e.getData(PopupDataKeys.LOCALES) != null
    if ((locales.size > 1 || !isFromHeaderPopup) && !confirmRemoval(panel.project, locales, title)) return
    // The modal confirmation pumps events, so the panel, project or facet may have been disposed meanwhile.
    if (panel.isDisposed || panel.project.isDisposed || panel.facet.isDisposed) return
    val writer = panel.stringResourceWriter
    // Always one global command, so that 1 and N locales are undone the same way, in one step. For one locale, use the same command name
    // as StringResourceWriter.removeLocale (both from android.translations.editor.remove.locale.command).
    val commandName =
      if (locales.size == 1) AndroidBundle.message("android.translations.editor.remove.locale.command", locales.single()) else title
    CommandProcessor.getInstance()
      .executeCommand(
        panel.project,
        {
          CommandProcessor.getInstance().markCurrentCommandAsGlobal(panel.project)
          locales.forEach { writer.removeLocale(it, panel.facet, this) }
        },
        commandName,
        null,
      )
    panel.reloadData()
  }

  /** Asks the user to confirm removing [locales], since that deletes all their values-* folders at once. */
  private fun confirmRemoval(project: Project, locales: List<Locale>, title: String): Boolean {
    // List at most 10 locales, so that the message stays readable after e.g. Select All on many locales.
    var names = locales.take(10).joinToString()
    if (locales.size > 10) {
      names = AndroidBundle.message("android.translations.editor.remove.locales.more", names, locales.size - 10)
    }
    val message = AndroidBundle.message("android.translations.editor.remove.locales.confirm", locales.size, names)
    val removeButton = AndroidBundle.message("android.translations.editor.remove.locales.button")
    return Messages.showYesNoDialog(project, message, title, removeButton, CommonBundle.getCancelButtonText(), Messages.getWarningIcon()) ==
      Messages.YES
  }

  /** The locales of the header popup, or else the locales of the selected columns. */
  private fun getLocales(e: AnActionEvent): List<Locale> {
    val popupLocales = e.getData(PopupDataKeys.LOCALES)
    if (popupLocales != null) return popupLocales
    val table = e.getData(PopupDataKeys.PANEL)?.table ?: return emptyList()
    if (!table.hasSelectedCell()) return emptyList()
    val model = table.model
    return table.selectedModelColumns.asList().mapNotNull(model::getLocale)
  }
}
