/*
 * Copyright (C) 2016 The Android Open Source Project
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

import com.android.SdkConstants
import com.android.ide.common.resources.Locale
import com.android.ide.common.resources.ResourceItem
import com.android.ide.common.resources.configuration.FolderConfiguration
import com.android.ide.common.resources.escape.xml.CharacterDataEscaper
import com.android.resources.ResourceFolderType
import com.android.tools.idea.editors.strings.model.StringResourceKey
import com.android.tools.idea.res.DEFAULT_STRING_RESOURCE_FILE_NAME
import com.android.tools.idea.res.DynamicValueResourceItem
import com.android.tools.idea.res.PsiResourceItem
import com.android.tools.idea.res.StringResourceWriter
import com.android.tools.idea.res.getItemTag
import com.android.tools.idea.res.getSourceAsVirtualFile
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import com.intellij.util.concurrency.SameThreadExecutor
import com.intellij.util.concurrency.ThreadingAssertions

/** Represents a single entry in the translations editor. */
class StringResource
internal constructor(
  val key: StringResourceKey,
  val data: StringResourceData,
  private val stringResourceWriter: StringResourceWriter = StringResourceWriter.INSTANCE,
) {

  private val localeToTranslationMap: MutableMap<Locale, ResourceItemEntry> = mutableMapOf()

  var isTranslatable: Boolean = !key.isFromDoNotTranslateFile

  /** Holds the String default value we're in the process of assigning, to prevent duplicates. */
  private var tentativeDefaultValue: String? = null
  private var defaultValue: ResourceItemEntry? = null

  init {
    ApplicationManager.getApplication().assertReadAccessAllowed()

    for (item in data.repository.getItems(key)) {
      if (item !is PsiResourceItem && item !is DynamicValueResourceItem) {
        LOGGER.warn(item.toString() + " has an unexpected class " + item.javaClass.name)
      }

      val tag = getItemTag(data.project, item)
      if (tag?.getAttributeValue(SdkConstants.ATTR_TRANSLATABLE) == "false") isTranslatable = false

      val resourceItemEntry = ResourceItemEntry.create(item, tag)
      val qualifier = item.configuration.localeQualifier
      if (qualifier == null) {
        defaultValue = resourceItemEntry
      } else {
        val locale = Locale.create(qualifier)
        putTranslationEntry(locale, resourceItemEntry)
      }
    }
  }

  private fun createEntry(item: ResourceItem): ResourceItemEntry = runReadAction {
    ResourceItemEntry.create(item, getItemTag(data.project, item))
  }

  /**
   * Known gap: when a name is in both a regular file and donottranslate.xml, two resources share the same item. If one of them replaces the
   * item (the repository returns a new instance after an edit), the other one still holds the old instance, so deleting the translation
   * through the other resource leaves the new instance registered. The file still exists, so the only effect is that
   * [StringResourceData.getDefaultLocaleXml] may keep counting it. Similarly, renaming one of the resources unregisters the shared item
   * while the other resource still holds it, so the file may no longer be counted. Both cases are unlikely, and the next reload fixes them.
   */
  private fun putTranslationEntry(locale: Locale, entry: ResourceItemEntry) {
    localeToTranslationMap.put(locale, entry)?.let { unregisterEntry(locale, it) }
    entry.virtualFile?.let { data.addLocaleFile(locale, it, entry.resourceItem) }
  }

  private fun removeTranslationEntry(locale: Locale) {
    localeToTranslationMap.remove(locale)?.let { unregisterEntry(locale, it) }
  }

  /** Unregisters the translation files of this resource from [StringResourceData], before it is removed from it. */
  internal fun unregisterTranslationFiles() {
    for ((locale, entry) in localeToTranslationMap) {
      unregisterEntry(locale, entry)
    }
  }

  private fun unregisterEntry(locale: Locale, entry: ResourceItemEntry) {
    entry.virtualFile?.let { data.removeLocaleFile(locale, it, entry.resourceItem) }
  }

  fun getTagText(locale: Locale?): String {
    val resourceItemEntry = if (locale != null) localeToTranslationMap[locale] else defaultValue
    return resourceItemEntry?.tagText ?: ""
  }

  val defaultValueAsResourceItem: ResourceItem?
    get() = defaultValue?.resourceItem

  val defaultValueAsString: String
    get() = defaultValue?.string ?: ""

  fun setDefaultValue(defaultValue: String): ListenableFuture<Boolean> {
    if (this.defaultValue == null) {
      if (defaultValue == tentativeDefaultValue) {
        return Futures.immediateFuture(false)
      }
      tentativeDefaultValue = defaultValue
      val futureItem = createDefaultValue(defaultValue)
      val result =
        Futures.transformAsync(
          futureItem,
          { item ->
            if (item == null) {
              Futures.immediateFuture(false)
            } else {
              this.defaultValue = createEntry(item)
              Futures.immediateFuture(true)
            }
          },
          SameThreadExecutor.INSTANCE,
        )
      result.addListener({ tentativeDefaultValue = null }, SameThreadExecutor.INSTANCE)
      return result
    }

    if (this.defaultValue!!.string == defaultValue) return Futures.immediateFuture(false)

    val changed = stringResourceWriter.setItemText(data.project, this.defaultValue!!.resourceItem, defaultValue)
    if (!changed) return Futures.immediateFuture(false)

    if (defaultValue.isEmpty()) {
      this.defaultValue = null
      return Futures.immediateFuture(true)
    }

    val item = requireNotNull(data.repository.getDefaultValue(key))
    this.defaultValue = createEntry(item)
    return Futures.immediateFuture(true)
  }

  /** Change the value of the translatable attribute and update the default resource item to reflect this change in the model. */
  fun changeTranslatable(translatable: Boolean): ListenableFuture<Boolean> {
    val item = defaultValueAsResourceItem ?: return Futures.immediateFuture(false)

    if (
      !stringResourceWriter.setAttribute(
        project = data.project,
        attribute = SdkConstants.ATTR_TRANSLATABLE,
        value = if (translatable) null else SdkConstants.VALUE_FALSE,
        item = item,
      )
    ) {
      return Futures.immediateFuture(false)
    }

    isTranslatable = translatable
    this.defaultValue = createEntry(item)
    return Futures.immediateFuture(true)
  }

  private fun createDefaultValue(value: String): ListenableFuture<ResourceItem?> {
    if (value.isEmpty()) return Futures.immediateFuture(null)

    stringResourceWriter.addDefault(data.project, key, value, isTranslatable)

    val futureItem = SettableFuture.create<ResourceItem?>()
    val stringRepository = data.repository
    stringRepository.invokeAfterPendingUpdatesFinish(key) { futureItem.set(stringRepository.getDefaultValue(key)) }

    return futureItem
  }

  fun validateDefaultValue(): String? {
    val localDefaultValue = defaultValue
    return when {
      localDefaultValue == null -> "Key \"${key.name}\" is missing its default value"
      !localDefaultValue.stringValid -> "Invalid XML"
      else -> null
    }
  }

  /** Updates the model after a batch edit deleted the [locale] translation, or the default value if [locale] is null, from its file. */
  internal fun onValueDeleted(locale: Locale?) {
    if (locale == null) defaultValue = null else removeTranslationEntry(locale)
  }

  /**
   * Writes [value] as the [locale] translation, or as the default value for a null [locale], to its XML file, and returns whether it was
   * written. An existing value is updated, a missing one is added, and an empty [value] deletes it. A new translation goes into [file], by
   * default into a file named like the file of the default value.
   *
   * A batch edit (`BatchCellEdit`) uses this for the cells it can't apply as text edits, such as an empty `<string name="key"/>`. Unlike
   * [putTranslation] and [setDefaultValue], it doesn't update the model, as the repository may still be rescanning the file: the batch
   * reloads the value with [reloadValue] once the repository is done.
   */
  internal fun writeValue(locale: Locale?, value: String, file: XmlFile?): Boolean {
    val project = data.project
    val item = if (locale == null) defaultValueAsResourceItem else getTranslationAsResourceItem(locale)
    return when {
      item != null -> stringResourceWriter.setItemText(project, item, value)
      value.isEmpty() -> false
      locale == null -> stringResourceWriter.addDefault(project, key, value, isTranslatable)
      file != null -> stringResourceWriter.addTranslationToFile(project, file, key, value, getAnchor(locale))
      else -> stringResourceWriter.addTranslation(project, key, value, locale, getDefaultValueFileName(), getAnchor(locale))
    }
  }

  /** The text of the tag of the [locale] translation, or of the default value if [locale] is null, when it was loaded into the model. */
  internal fun loadedTagText(locale: Locale?): String? = (if (locale == null) defaultValue else localeToTranslationMap[locale])?.tagText

  /** Reloads the [locale] translation, or the default value if [locale] is null, from the repository after a batch edit changed it. */
  internal fun reloadValue(locale: Locale?) {
    if (locale == null) {
      defaultValue = data.repository.getDefaultValue(key)?.let(::createEntry)
      return
    }
    val item = data.repository.getTranslation(key, locale)
    if (item == null) removeTranslationEntry(locale) else putTranslationEntry(locale, createEntry(item))
  }

  fun getTranslationAsResourceItem(locale: Locale) = localeToTranslationMap[locale]?.resourceItem

  fun getTranslationAsString(locale: Locale) = localeToTranslationMap[locale]?.string ?: ""

  fun putTranslation(locale: Locale, translation: String): ListenableFuture<Boolean> {
    if (getTranslationAsResourceItem(locale) == null) {
      val futureItem = createTranslationBefore(locale, translation, getAnchor(locale))
      return Futures.transformAsync(
        futureItem,
        { item ->
          if (item == null) {
            Futures.immediateFuture(false)
          } else {
            putTranslationEntry(locale, createEntry(item))
            Futures.immediateFuture(true)
          }
        },
        SameThreadExecutor.INSTANCE,
      )
    }

    if (getTranslationAsString(locale) == translation) return Futures.immediateFuture(false)

    var item = checkNotNull(getTranslationAsResourceItem(locale))

    val changed = stringResourceWriter.setItemText(data.project, item, translation)
    if (!changed) return Futures.immediateFuture(false)

    if (translation.isEmpty()) {
      removeTranslationEntry(locale)
      return Futures.immediateFuture(true)
    }

    item = checkNotNull(data.repository.getTranslation(key, locale))
    putTranslationEntry(locale, createEntry(item))
    return Futures.immediateFuture(true)
  }

  private fun getAnchor(locale: Locale): StringResourceKey? = runReadAction {
    val item = defaultValueAsResourceItem as? PsiResourceItem ?: return@runReadAction null
    val tag = item.tag ?: return@runReadAction null
    val resources = tag.parentTag ?: return@runReadAction null
    val items = resources.subTags
    val index = items.indexOf(tag)
    for (nextIndex in (index + 1) until items.size) {
      val next = items[nextIndex]
      if (next.name != SdkConstants.TAG_STRING) continue
      val name = next.getAttributeValue(SdkConstants.ATTR_NAME) ?: continue
      val nextKey = StringResourceKey(name, key.directory)
      if (!data.containsKey(nextKey)) continue
      val nextResource = data.getStringResource(nextKey)
      // Check if this resource exists in the given Locale file.
      if (nextResource.getTranslationAsResourceItem(locale) != null) return@runReadAction nextKey
    }
    return@runReadAction null
  }

  private fun createTranslationBefore(locale: Locale, value: String, anchor: StringResourceKey?): ListenableFuture<ResourceItem?> {
    if (value.isEmpty()) return Futures.immediateFuture(null)

    if (key.directory == null) return Futures.immediateFuture(null)

    val project = data.project
    // If there is only one file that all translations of string resources are in, get that
    // file.
    val file = data.getDefaultLocaleXml(locale)
    if (file != null) {
      stringResourceWriter.addTranslationToFile(project, file, key, value, anchor)
    } else {
      stringResourceWriter.addTranslation(project, key, value, locale, getDefaultValueFileName(), anchor)
    }

    val futureItem = SettableFuture.create<ResourceItem?>()
    val stringRepository = data.repository
    stringRepository.invokeAfterPendingUpdatesFinish(key) { futureItem.set(stringRepository.getTranslation(key, locale)) }
    return futureItem
  }

  fun validateTranslation(locale: Locale): String? {
    return when {
      localeToTranslationMap[locale]?.stringValid == false -> "Invalid XML"

      isTranslatable && isTranslationMissing(locale) ->
        "Key \"${key.name}\" is missing its ${Locale.getLocaleLabel(locale, false)} translation"

      !isTranslatable && !isTranslationMissing(locale) ->
        "Key \"${key.name}\" is untranslatable and should not be translated to ${Locale.getLocaleLabel(locale, false)}"

      else -> null
    }
  }

  val translatedLocales: Collection<Locale>
    get() = localeToTranslationMap.keys

  fun isTranslationMissing(locale: Locale): Boolean {
    val item = localeToTranslationMap[locale]
    return if (isTranslationMissing(item) && locale.hasRegion()) {
      // qualifiers from Locale objects have the language set.
      val language = checkNotNull(locale.qualifier.language)
      isTranslationMissing(localeToTranslationMap[Locale.create(language)])
    } else {
      isTranslationMissing(item)
    }
  }

  /**
   * Returns the existing [XmlFile] that writing a value for [locale] (or the default value when [locale] is `null`) will modify, or `null`
   * if no existing file would be modified (e.g. a new resource file will be created or this is a dynamic resource). EDT only: the
   * translation entries and the locale files of [data] are not thread-safe.
   */
  internal fun getTargetXmlFile(
    locale: Locale?,
    defaultCleared: Boolean = false,
    defaultLocaleXmlLookup: (Locale) -> XmlFile? = data::getDefaultLocaleXml,
  ): XmlFile? = runReadAction {
    ThreadingAssertions.assertEventDispatchThread()
    if (key.directory == null || data.project.isDisposed) return@runReadAction null
    if (locale == null) {
      val existingEntry = defaultValue
      if (existingEntry != null) {
        return@runReadAction resolveEntryXmlFile(existingEntry)
      }
      return@runReadAction findExistingResourceFile(locale = null, DEFAULT_STRING_RESOURCE_FILE_NAME)
    }

    val existingEntry = localeToTranslationMap[locale]
    if (existingEntry != null) {
      return@runReadAction resolveEntryXmlFile(existingEntry)
    }

    defaultLocaleXmlLookup(locale) ?: findExistingResourceFile(locale, fallbackFileName(locale, defaultCleared))
  }

  /** The name of the file that [getTargetXmlFile] falls back to. [defaultCleared] is like for [getTargetXmlFile]. */
  internal fun fallbackFileName(locale: Locale?, defaultCleared: Boolean): String =
    if (locale == null || defaultCleared) DEFAULT_STRING_RESOURCE_FILE_NAME else getDefaultValueFileName()

  /** Creates the [fileName] file of [locale] if it doesn't exist, and returns it, or null if it couldn't be created. */
  internal fun createXmlFile(locale: Locale?, fileName: String): XmlFile? {
    val directory = key.directory ?: return null
    return stringResourceWriter.getStringResourceFile(data.project, directory, locale, fileName)
  }

  private fun resolveEntryXmlFile(entry: ResourceItemEntry): XmlFile? {
    val virtualFile = entry.virtualFile?.takeIf { it.isValid }
    if (virtualFile != null) {
      (PsiManager.getInstance(data.project).findFile(virtualFile) as? XmlFile)?.let {
        return it
      }
    }
    return getItemTag(data.project, entry.resourceItem)?.containingFile as? XmlFile
  }

  private fun findExistingResourceFile(locale: Locale?, fileName: String): XmlFile? {
    val resourceDirectory = key.directory?.takeIf { it.isValid } ?: return null
    val config = FolderConfiguration().apply { if (locale != null) localeQualifier = locale.qualifier }
    val valuesDirectory = resourceDirectory.findChild(config.getFolderName(ResourceFolderType.VALUES)) ?: return null
    val xmlFile = valuesDirectory.findChild(fileName)?.takeIf { it.isValid } ?: return null
    return PsiManager.getInstance(data.project).findFile(xmlFile) as? XmlFile
  }

  private fun hasSameDefaultValueFile(other: StringResource) = getDefaultValueFileName() == other.getDefaultValueFileName()

  private fun getDefaultValueFileName(): String =
    defaultValueAsResourceItem?.originalSource?.fileName?.let { fileName ->
      assert(fileName.isNotEmpty()) // Only empty if pathString is a file system root.
      fileName
    } ?: DEFAULT_STRING_RESOURCE_FILE_NAME

  private class ResourceItemEntry
  private constructor(
    val resourceItem: ResourceItem,
    val virtualFile: VirtualFile?,
    val tagText: String,
    val string: String,
    val stringValid: Boolean,
  ) {

    companion object {
      fun create(resourceItem: ResourceItem, tag: XmlTag?): ResourceItemEntry {
        // From the item rather than its tag, so the file is known even if the tag doesn't resolve at the moment.
        val virtualFile = resourceItem.getSourceAsVirtualFile() ?: tag?.containingFile?.virtualFile
        val tagText = getTextOfTag(tag)
        val value = resourceItem.resourceValue
        if (value == null) return ResourceItemEntry(resourceItem, virtualFile, tagText, string = "", stringValid = true)

        val rawString = checkNotNull(value.rawXmlValue)
        return try {
          val unescapedString = CharacterDataEscaper.unescape(rawString)
          ResourceItemEntry(resourceItem, virtualFile, tagText, string = unescapedString, stringValid = true)
        } catch (_: IllegalArgumentException) {
          ResourceItemEntry(resourceItem, virtualFile, tagText, string = rawString, stringValid = false)
        }
      }
    }
  }

  companion object {
    private val LOGGER = Logger.getInstance(StringResource::class.java)

    private fun isTranslationMissing(item: ResourceItemEntry?) = item == null || item.string.isEmpty()

    private fun getTextOfTag(tag: XmlTag?) = tag?.text ?: ""
  }
}
