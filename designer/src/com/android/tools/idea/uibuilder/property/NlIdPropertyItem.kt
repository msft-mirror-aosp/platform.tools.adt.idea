/*
 * Copyright (C) 2018 The Android Open Source Project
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
package com.android.tools.idea.uibuilder.property

import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_ID
import com.android.SdkConstants.NEW_ID_PREFIX
import com.android.tools.adtui.model.stdui.EDITOR_NO_ERROR
import com.android.tools.adtui.model.stdui.EditingErrorCategory
import com.android.tools.adtui.stdui.CommonTextField
import com.android.tools.dom.attrs.AttributeDefinition
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.lint.detector.api.stripIdPrefix
import com.android.tools.property.panel.impl.model.BasePropertyEditorModel
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.refactoring.actions.RenameElementAction
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.text.nullize
import java.awt.KeyboardFocusManager
import org.jetbrains.android.refactoring.renaming.NEW_NAME_RESOURCE

class NlIdPropertyItem(
  model: NlPropertiesModel,
  definition: AttributeDefinition?,
  componentName: String,
  components: List<NlComponent>,
) :
  NlPropertyItem(
    ANDROID_URI,
    ATTR_ID,
    NlPropertyType.ID,
    definition,
    componentName,
    "",
    model,
    listOf(components.first()),
  ) {

  // An ID is shown as written, without resolving it.
  override val resolvedValue: String?
    get() = rawValue

  override var value: String?
    get() = stripIdPrefix(super.value)
    set(value) {
      val undoManager = UndoManager.getInstance(project)
      if (undoManager.isUndoInProgress || undoManager.isRedoInProgress) {
        // b/134522901: Avoid updating the property during undo/redo
        return
      }
      val newId = stripIdPrefix(value)
      val newValue = toValue(newId)
      val (oldId, xmlValue) =
        runReadAction {
          val attribute = readIdAttribute()
          Pair(stripIdPrefix(attribute?.value), attribute?.valueElement)
        }

      if (!renameRefactoring(xmlValue, oldId, newId, newValue)) {
        super.value = newValue
      } else {
        // Notify even if the XML did not change: after a cancelled or previewed rename, the editor must show the current ID again.
        model.refreshValues(alwaysNotify = true)
      }
    }

  // The base implementation does not generate a meaningful tip for the value. Remove it here.
  override val tooltipForValue: String
    get() = ""

  @RequiresReadLock
  private fun readIdAttribute(): XmlAttribute? {
    val tag = firstTag
    return if (tag != null && tag.isValid) tag.getAttribute(ATTR_ID, ANDROID_URI) else null
  }

  private fun toValue(id: String): String? {
    return if (id.isNotEmpty() && !id.startsWith("@")) NEW_ID_PREFIX + id else id.nullize()
  }

  override fun getCompletionValues(): List<String> {
    return emptyList()
  }

  override fun validate(text: String?): Pair<EditingErrorCategory, String> {
    return lintValidation(text) ?: EDITOR_NO_ERROR
  }

  // An ID is only validated by lint.
  override fun validateWithoutLint(value: String, valueResolverProvider: () -> PropertyValueResolver): Pair<EditingErrorCategory, String>? =
    null

  /**
   * Refactor the id value.
   *
   * @return true if the rename refactoring made the required changes, false if the value must be set
   */
  private fun renameRefactoring(value: XmlAttributeValue?, oldId: String, newId: String, newValue: String?): Boolean {
    if (oldId.isEmpty() || newId.isEmpty() || newValue == null || value == null) {
      return false
    }

    val action = RenameElementAction()
    val simpleContext =
      runReadAction {
        if (!value.isValid) return@runReadAction null

        SimpleDataContext.builder()
          .add(NEW_NAME_RESOURCE, newId)
          .add(CommonDataKeys.PSI_FILE, value.containingFile)
          .add(CommonDataKeys.PSI_ELEMENT, value)
          .add(CommonDataKeys.PROJECT, value.project)
          .build()
      } ?: return false
    val focusOwner =
      (KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner as? CommonTextField<*>)?.takeIf {
        val prop = (it.editorModel as? BasePropertyEditorModel)?.property
        prop === this || (prop as? NlNewPropertyItem)?.delegate === this
      }
    ActionUtil.invokeAction(action, simpleContext, ActionPlaces.UNKNOWN, null, null)
    // CommonTextField preserves the user's typed text while focused (b/341537014). Because the
    // modal rename dialog restores focus to the text field on close, cancelling or previewing
    // would otherwise leave the unapplied ID in the editor. Show the ID from the XML instead: the
    // cached value is only refreshed later, so it would still hold the old ID after a rename.
    if (focusOwner != null && focusOwner.isShowing) {
      val currentId = stripIdPrefix(runReadAction { readIdAttribute()?.value })
      if (focusOwner.text != currentId) {
        focusOwner.text = currentId
      }
    }

    // The RenameProcessor will change the value of the ID here (may happen later if previewing
    // first).
    return true
  }
}
