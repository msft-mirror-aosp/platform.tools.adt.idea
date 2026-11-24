/*
 * Copyright (C) 2014 The Android Open Source Project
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
import com.android.tools.idea.editors.strings.model.StringResourceKey
import com.android.tools.idea.editors.strings.model.StringResourceRepository
import com.android.tools.idea.res.StringResourceWriter
import com.android.tools.idea.res.getItemTag
import com.google.common.annotations.VisibleForTesting
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.xml.XmlFile
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.util.concurrency.ThreadingAssertions

class StringResourceData
private constructor(
  val project: Project,
  val repository: StringResourceRepository,
  private val stringResourceWriter: StringResourceWriter = StringResourceWriter.INSTANCE,
) {

  // Per-locale XML files that hold translations, each with the ResourceItems that StringResources registered in it. Items are tracked
  // instead of counted because two StringResources can load the same items (a name in both a regular file and donottranslate.xml
  // yields two keys), and deleting a translation through either one must drop it. Not thread-safe: like the rest of this class it
  // is only accessed on the EDT once constructed (repository update callbacks are delivered on the EDT), see [assertCanUpdateLocaleFiles].
  // Must be declared before keyToResourceMap, whose initializer creates StringResources that register their items here.
  private val localeFileItems: MutableMap<Locale, MutableMap<VirtualFile, MutableSet<ResourceItem>>> = mutableMapOf()

  /** False while the constructor runs, which may happen on a background thread. */
  private var isConstructed = false

  /** Remove or replace resources only with [replaceInMap], which unregisters their translation files. */
  private val keyToResourceMap: MutableMap<StringResourceKey, StringResource> =
    repository.getKeys().associateWith { runReadAction { StringResource(it, this) } }.toMutableMap()

  init {
    isConstructed = true
  }

  fun setKeyName(key: StringResourceKey, name: String): ListenableFuture<Boolean> {
    if (key.name == name || keyToResourceMap.keys.any { it.name == name }) return Futures.immediateFuture(false)

    val nameAttributeValue =
      runReadAction {
        val value = getStringResource(key).defaultValueAsResourceItem ?: return@runReadAction null
        val stringElement = getItemTag(project, value) ?: return@runReadAction null
        val nameAttribute = stringElement.getAttribute(SdkConstants.ATTR_NAME) ?: return@runReadAction null
        nameAttribute.valueElement
      } ?: return Futures.immediateFuture(false)

    RenameProcessor(project, nameAttributeValue, name, /* isSearchInComments= */ false, /* isSearchTextOccurrences= */ false).run()

    val futureItem = SettableFuture.create<Boolean>()
    val newKey = StringResourceKey(name, key.directory)
    repository.invokeAfterPendingUpdatesFinish(newKey) {
      replaceInMap(key) { runReadAction { StringResource(newKey, this) } }
      futureItem.set(true)
    }
    return futureItem
  }

  /**
   * Replaces the resource of [old] in [keyToResourceMap] with the one created by [createNew], and prevents fly-away.
   *
   * The translation files of the old resource are unregistered before [createNew] runs: the new resource registers its items when it is
   * created, and the repository may have reused the same ResourceItem instances, so unregistering afterwards would remove them again.
   *
   * This essentially does:
   * - keyToResourceMap.remove(old)
   * - keyToResourceMap[new.key] = new
   *
   * But start would insert the new key at the end of the iteration order. This function tried to maintain the order from before the change.
   */
  private fun replaceInMap(old: StringResourceKey, createNew: () -> StringResource) {
    keyToResourceMap[old]?.unregisterTranslationFiles()
    val new = createNew()
    val values = keyToResourceMap.values.toList()
    var newAdded = false
    keyToResourceMap.clear()
    values.forEach { value ->
      if (value.key == old) {
        keyToResourceMap[new.key] = new
        newAdded = true
      } else {
        keyToResourceMap[value.key] = value
      }
    }
    if (!newAdded) {
      keyToResourceMap[new.key] = new
    }
  }

  fun validateKey(key: StringResourceKey): String? {
    require(keyToResourceMap.containsKey(key)) { "Key $key does not exist." }

    val stringResource = getStringResource(key)
    if (!stringResource.isTranslatable) {
      val localesWithTranslation = stringResource.translatedLocales
      if (!localesWithTranslation.isEmpty()) {
        return "Key '${key.name}' is marked as non translatable, but is translated in " +
          "${StringUtil.pluralize("locale", localesWithTranslation.size)} ${summarizeLocales(localesWithTranslation)}"
      }
    } else { // translatable key
      if (stringResource.defaultValueAsResourceItem == null) {
        return "Key '${key.name}' missing default value"
      }
      val missingTranslations = getMissingTranslations(key)
      if (!missingTranslations.isEmpty()) {
        return "Key '${key.name}' has translations missing for " +
          "${StringUtil.pluralize("locale", missingTranslations.size)} ${summarizeLocales(missingTranslations)}"
      }
    }

    return null
  }

  @VisibleForTesting
  fun getMissingTranslations(key: StringResourceKey): Set<Locale> {
    val stringResource = getStringResource(key)
    return localeSet.filter { stringResource.isTranslationMissing(it) }.toSet()
  }

  fun containsKey(key: StringResourceKey) = keyToResourceMap.containsKey(key)

  fun getStringResource(key: StringResourceKey) = requireNotNull(keyToResourceMap[key]) { key.toString() }

  val resources: Collection<StringResource>
    get() = keyToResourceMap.values

  val keys: List<StringResourceKey>
    get() = keyToResourceMap.keys.toList()

  val localeList: List<Locale>
    get() = localeSet.sortedWith(Locale.LANGUAGE_NAME_COMPARATOR).toList()

  val localeSet: Set<Locale>
    get() = repository.getTranslatedLocales()

  internal fun addLocaleFile(locale: Locale, virtualFile: VirtualFile, item: ResourceItem) {
    assertCanUpdateLocaleFiles()
    localeFileItems.getOrPut(locale) { mutableMapOf() }.getOrPut(virtualFile) { mutableSetOf() }.add(item)
  }

  internal fun removeLocaleFile(locale: Locale, virtualFile: VirtualFile, item: ResourceItem) {
    assertCanUpdateLocaleFiles()
    val files = localeFileItems[locale] ?: return
    val items = files[virtualFile] ?: return
    items.remove(item)
    if (items.isEmpty()) {
      files.remove(virtualFile)
      if (files.isEmpty()) {
        localeFileItems.remove(locale)
      }
    }
  }

  private fun assertCanUpdateLocaleFiles() {
    if (isConstructed) ThreadingAssertions.assertEventDispatchThread()
  }

  /**
   * Returns the number of items in each file of [locale]. For the planning of `BatchCellEdit`, which updates the copy. EDT only:
   * [localeFileItems] is not thread-safe.
   */
  internal fun copyLocaleFileCounts(locale: Locale): MutableMap<VirtualFile, Int> {
    ThreadingAssertions.assertEventDispatchThread()
    return localeFileItems[locale]?.filterKeys { it.isValid }?.mapValuesTo(mutableMapOf()) { it.value.size } ?: mutableMapOf()
  }

  /**
   * Returns the single valid file among [files], or null if there are none or several. For the planning of `BatchCellEdit`, which passes
   * its simulated files from [copyLocaleFileCounts].
   */
  internal fun findDefaultLocaleXml(files: Collection<VirtualFile>): XmlFile? = runReadAction {
    if (project.isDisposed) return@runReadAction null
    val virtualFile = files.singleOrNull(VirtualFile::isValid) ?: return@runReadAction null
    PsiManager.getInstance(project).findFile(virtualFile) as? XmlFile
  }

  /**
   * Finds the single XML file responsible for all the translations.
   *
   * EDT only: the files of each locale are tracked in [localeFileItems], which is not thread-safe.
   *
   * @param locale The target language of the translation update.
   * @return the [XmlFile] to which subsequent write operations should target, or null if there are either no files or multiple files
   */
  fun getDefaultLocaleXml(locale: Locale): XmlFile? {
    ThreadingAssertions.assertEventDispatchThread()
    val files = localeFileItems[locale]?.keys ?: return null
    return findDefaultLocaleXml(files)
  }

  companion object {
    private const val MAX_LOCALE_LABEL_COUNT = 3

    @JvmStatic fun create(project: Project, repository: StringResourceRepository) = StringResourceData(project, repository)

    @VisibleForTesting
    @JvmStatic
    fun summarizeLocales(locales: Collection<Locale>): String {
      if (locales.isEmpty()) return ""

      val size = locales.size
      if (size == 1) return locales.first().getLabel()

      val sorted = locales.getLowest()
      return if (size <= MAX_LOCALE_LABEL_COUNT) {
        "${sorted.subList(0, size - 1).getLabels()} and ${sorted[size - 1].getLabel()}"
      } else {
        "${sorted.getLabels()} and ${size - MAX_LOCALE_LABEL_COUNT} more"
      }
    }

    private fun Collection<Locale>.getLowest(): List<Locale> = take(MAX_LOCALE_LABEL_COUNT).sortedBy { it.getLabel() }

    private fun Collection<Locale>.getLabels(): String = joinToString(separator = ", ") { it.getLabel() }

    private fun Locale.getLabel(): String = Locale.getLocaleLabel(this, false)
  }
}
