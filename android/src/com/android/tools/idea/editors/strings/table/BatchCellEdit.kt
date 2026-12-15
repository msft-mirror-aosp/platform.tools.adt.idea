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
package com.android.tools.idea.editors.strings.table

import com.android.SdkConstants
import com.android.ide.common.resources.Locale
import com.android.ide.common.resources.ResourceItem
import com.android.ide.common.resources.configuration.FolderConfiguration
import com.android.ide.common.resources.escape.xml.CharacterDataEscaper
import com.android.resources.ResourceFolderType
import com.android.tools.idea.editors.strings.StringResource
import com.android.tools.idea.editors.strings.StringResourceData
import com.android.tools.idea.editors.strings.model.StringResourceKey
import com.android.tools.idea.res.PsiResourceItem
import com.android.tools.idea.res.getItemPsiFile
import com.android.tools.idea.res.getItemTag
import com.intellij.application.options.CodeStyle
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.xml.XmlChildRole
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import com.intellij.util.DocumentUtil
import com.intellij.util.concurrency.ThreadingAssertions
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap

/** More cells than this applied one by one are logged, as they make the batch slow (see [BatchCellEdit]). */
private const val MAX_CELLS_APPLIED_ONE_BY_ONE = 20

/**
 * A document is edited in bulk mode when a batch has more edits than this for it.
 *
 * Bulk mode spares editors and listeners, but the cost of a batch still grows faster than the number of edits, probably because committing
 * the document updates the smart pointers of the file for each edit: pasting over 3000 strings takes about 0.6 seconds, and over 10000
 * strings about 4 seconds (`PerfgateTranslationsEditorTest`).
 */
private const val MIN_EDITS_IN_BULK_MODE = 100

/**
 * Escapes [value] like `StringResourceWriter` does, or returns null if it must be applied one by one.
 *
 * Like the writer, a value that is invalid XML is written as it is (e.g. `Tom & Jerry`), and the editor shows it as invalid. Without a `<`
 * it can't add tags to the file, so it is written as text. With a `<`, it is applied one by one, so the writer parses it as the content of
 * a tag and it can't add tags to the file (e.g. a value like `x</string><string name="key">y`).
 *
 * The escaped text is checked to be valid XML content too, as the escaper writes decoded attribute values back without escaping them: `<a
 * title="&quot;/&gt;&lt;/string&gt;">` would end the `<string>` tag.
 */
private fun escape(value: String): String? =
  try {
    CharacterDataEscaper.escape(value).also { if (it.contains('<')) CharacterDataEscaper.unescape(it) }
  } catch (_: IllegalArgumentException) {
    value.takeIf { '<' !in it }
  }

/**
 * Applies a batch of cell edits, such as a multi-cell paste or Delete Strings, to a [StringResourceTableModel] as a single global undo
 * step.
 *
 * Editing the XML through the PSI costs time proportional to the size of the file for every edit (smart pointer updates, sub tag caches and
 * reformatting), so editing thousands of cells one by one froze the UI for a minute. Instead, a batch:
 * 1. Plans the change of every cell as a text edit of an XML document, in a read action.
 * 2. Applies the text edits in a write command, with one commit per file. The write command first makes the files writable (e.g. with a VCS
 *    checkout), outside the write lock.
 * 3. Reloads the changed cells from the repository once it has processed the changes.
 *
 * Everything runs in a single global command, so the batch is one undo step.
 *
 * Cells that can't be planned as a text edit (e.g. a value that is invalid XML) are applied one by one through the PSI with
 * [StringResource.writeValue]. Don't apply the cells of a large batch that way: `StringResourceViewPanelTest
 * .testBatchEditsCommitEachDocumentOnce` checks that a batch commits each document once, and a warning is logged when many cells of a batch
 * are applied one by one.
 */
class BatchCellEdit
private constructor(
  private val model: StringResourceTableModel,
  private val data: StringResourceData,
  private val commandName: String,
) {
  /** A new [value] for the cell at [modelRow] and [modelColumn] of the model. An empty value deletes the value of the cell. */
  data class CellEdit(val modelRow: Int, val modelColumn: Int, val value: String)

  companion object {
    /**
     * Applies [edits] in a single global command named [commandName]. Edits that don't change their cell are skipped, and no command is run
     * if none of the edits change anything.
     *
     * Returns false if nothing was applied because the documents kept changing while the batch was applied, so the caller can tell the user
     * to try again.
     */
    @JvmStatic
    fun apply(model: StringResourceTableModel, edits: List<CellEdit>, commandName: String): Boolean {
      ThreadingAssertions.assertEventDispatchThread()
      val data = model.data ?: return true
      val batch = planBatch(model, data, edits, commandName) ?: return true
      var applied = true
      // A single global command makes the batch one undo step. Like the write commands of single-cell edits, its undo doesn't ask for
      // confirmation.
      CommandProcessor.getInstance()
        .executeCommand(
          data.project,
          { applied = batch.run(edits) },
          commandName,
          null,
          UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION,
        )
      return applied
    }

    /** Plans [edits] and returns the batch, or null if none of the edits change anything. */
    private fun planBatch(
      model: StringResourceTableModel,
      data: StringResourceData,
      edits: List<CellEdit>,
      commandName: String,
    ): BatchCellEdit? {
      // The edits are planned from the PSI, which must match the documents (e.g. after typing in an editor of strings.xml).
      PsiDocumentManager.getInstance(data.project).commitAllDocuments()
      val batch = BatchCellEdit(model, data, commandName)
      runReadAction { batch.plan(edits) }
      return batch.takeIf { it.cells.isNotEmpty() }
    }
  }

  /** A cell changed by the batch. [item] is the current value of the cell, or null if it has none. */
  private class Cell(val edit: CellEdit, val resource: StringResource, val locale: Locale?) {
    val item: ResourceItem? = if (locale == null) resource.defaultValueAsResourceItem else resource.getTranslationAsResourceItem(locale)
    /** The new value escaped once, as escaping parses it (see [escape]). */
    val escapedValue: String? by lazy(LazyThreadSafetyMode.NONE) { escape(edit.value) }
    /** The file that a new value is added to, if it exists. */
    var file: XmlFile? = null
    val isDelete: Boolean
      get() = edit.value.isEmpty()
  }

  /** Replaces the text from [start] to [end] with [text], or inserts it if they are equal. [order] keeps inserts at an offset in order. */
  private class TextEdit(val start: Int, val end: Int, val text: String, val order: Int)

  /** An XML file whose text is edited, with its `<string>` tags by name. [stamp] detects changes after the edits were planned. */
  private class EditedXmlFile(val document: Document, val root: XmlTag, val stringTags: Map<String, XmlTag>) {
    val stamp = document.modificationStamp
    val edits = mutableListOf<TextEdit>()

    /**
     * The start of the line of the closing tag of [root], or null if the closing tag is not on a line of its own. Computed once, as the
     * file doesn't change while the batch is planned and finding the closing tag goes through all children of [root].
     */
    val closingTagLineStart: Int? by
      lazy(LazyThreadSafetyMode.NONE) {
        val endTagStart = XmlChildRole.CLOSING_TAG_START_FINDER.findChild(root.node)?.startOffset ?: return@lazy null
        val lineStart = document.getLineStartOffset(document.getLineNumber(endTagStart))
        lineStart.takeIf { isBlank(document.immutableCharSequence, it, endTagStart) }
      }

    /** The indentation of the last tag of [root], or else the indentation of the code style. Computed once, like [closingTagLineStart]. */
    val indentOfLastTag: String by
      lazy(LazyThreadSafetyMode.NONE) {
        val start = root.subTags.lastOrNull()?.textRange?.startOffset
        if (start != null) {
          val lineStart = document.getLineStartOffset(document.getLineNumber(start))
          val chars = document.immutableCharSequence
          if (isBlank(chars, lineStart, start)) return@lazy chars.subSequence(lineStart, start).toString()
        }
        val indentOptions = CodeStyle.getIndentOptions(root.containingFile)
        if (indentOptions.USE_TAB_CHARACTER) "\t" else " ".repeat(indentOptions.INDENT_SIZE)
      }
  }

  private val psiDocumentManager = PsiDocumentManager.getInstance(data.project)
  /** The files whose text is edited. Null for a file that can't be edited as text. */
  private val editedXmlFiles = LinkedHashMap<XmlFile, EditedXmlFile?>()
  /** For each `<string>` tag of a parent tag, the key that a new translation in a locale is inserted before (see [anchorKey]). */
  private val anchorKeys = HashMap<Pair<XmlTag, Locale>, Map<XmlTag, StringResourceKey?>>()
  /** The tags edited as text. Two cells can share a tag (a name in both a regular file and donottranslate.xml). */
  private val editedTags: MutableSet<XmlTag> = Collections.newSetFromMap(IdentityHashMap())
  private val deletedCells = mutableListOf<Cell>()
  /** The updated and added cells, which are reloaded from the repository after the batch. */
  private val cellsToReload = mutableListOf<Cell>()
  private val cellsToApplyOneByOne = mutableListOf<Cell>()
  /** The files of [cellsToApplyOneByOne], which are made writable together with the files of the text edits. */
  private val filesOfCellsToApplyOneByOne = LinkedHashSet<PsiFile>()

  /** A file that doesn't exist yet for new values, in the values directory of [locale] in [resourceDirectory]. */
  private data class NewFile(val resourceDirectory: VirtualFile, val locale: Locale?, val fileName: String)

  /** The [NewFile]s, each with the resource of a cell whose value goes into it, which creates the file. */
  private val newFiles = LinkedHashMap<NewFile, StringResource>()
  private var cells = emptyList<Cell>()
  private var textEditCount = 0
  /**
   * Whether a cell has a value that an earlier batch added, which isn't reloaded yet, and the new value can't be applied as text. Applying
   * it one by one would add the value again, so nothing is applied, and the user is asked to try again once the table shows the value.
   */
  private var hasUnreloadedCell = false

  /**
   * Applies the planned batch. Runs in the global command of the batch, so that files created for new values are part of it.
   *
   * Missing files for new values are created first, and the batch is planned again, so those values are text edits too. The existing files
   * are made writable before that, so declining creates nothing. If a document changed after the edits were planned (e.g. while its file
   * was made writable), the batch is planned again once. If it changed again, or a cell can't be applied before it is reloaded (see
   * [hasUnreloadedCell]), nothing is applied, the created files are deleted, and false is returned.
   */
  private fun run(edits: List<CellEdit>): Boolean {
    // Global, so the batch can be undone from the Translations Editor, which has no document of its own.
    CommandProcessor.getInstance().markCurrentCommandAsGlobal(data.project)
    if (hasUnreloadedCell) {
      thisLogger().warn("\"$commandName\" didn't change anything, as a cell isn't reloaded yet")
      return false
    }
    var batch = this
    var createdFiles = emptyList<VirtualFile>()
    var keepCreatedFiles = false
    try {
      if (newFiles.isNotEmpty()) {
        val existingFiles = filesToMakeWritable().mapNotNull { it.virtualFile }
        if (ReadonlyStatusHandler.getInstance(data.project).ensureFilesWritable(existingFiles).hasReadonlyFiles()) return true
        // Making the files writable (e.g. with a VCS checkout) may have changed them.
        batch = planBatch(model, data, edits, commandName) ?: return true
        createdFiles = batch.createNewFiles()
        batch = planBatch(model, data, edits, commandName) ?: return true
      }
      var result = batch.applyTextEditsIfReloaded()
      if (result == TextEditResult.OUTDATED && !batch.hasUnreloadedCell) {
        batch = planBatch(model, data, edits, commandName) ?: return true
        result = batch.applyTextEditsIfReloaded()
      }
      return when (result) {
        TextEditResult.APPLIED -> {
          keepCreatedFiles = true
          batch.finish()
          true
        }
        TextEditResult.DECLINED -> true
        TextEditResult.OUTDATED -> {
          thisLogger().warn("\"$commandName\" didn't change anything, as the documents changed while it was applied")
          false
        }
      }
    } finally {
      if (!keepCreatedFiles) deleteFiles(createdFiles)
    }
  }

  /** Applies the planned text edits, unless a cell can't be applied before it is reloaded (see [hasUnreloadedCell]). */
  private fun applyTextEditsIfReloaded(): TextEditResult = if (hasUnreloadedCell) TextEditResult.OUTDATED else applyTextEdits()

  /** Creates the [newFiles] and returns the created files and directories, without the files in created directories. */
  private fun createNewFiles(): List<VirtualFile> {
    // Before creating anything, so that a second file in a directory created for the first one isn't listed.
    val existingDirectories =
      newFiles.keys.mapNotNullTo(HashSet()) { newFile ->
        val config = FolderConfiguration().apply { newFile.locale?.let { localeQualifier = it.qualifier } }
        newFile.resourceDirectory.findChild(config.getFolderName(ResourceFolderType.VALUES))
      }
    val created = mutableListOf<VirtualFile>()
    for ((newFile, resource) in newFiles) {
      val file = resource.createXmlFile(newFile.locale, newFile.fileName)?.virtualFile ?: continue
      val createdFile = if (file.parent in existingDirectories) file else file.parent
      if (createdFile !in created) created.add(createdFile)
    }
    return created
  }

  /**
   * Deletes the [files] that the batch created, when it applies nothing.
   *
   * The deletes are part of the global command of the batch, which then has an undo step that only creates and deletes the files, and does
   * nothing. That only happens when the documents keep changing while the batch is applied, or a file isn't made writable after its new
   * files were created, which is rare enough to not avoid it.
   */
  private fun deleteFiles(files: List<VirtualFile>) {
    if (files.isEmpty()) return
    // Global again, in case a modal dialog ended the global command of the batch (see applyTextEdits).
    WriteCommandAction.writeCommandAction(data.project).withName(commandName).withGlobalUndo().run<RuntimeException> {
      for (file in files) {
        if (!file.isValid) continue
        try {
          file.delete(this)
        } catch (exception: IOException) {
          thisLogger().warn("Could not delete ${file.path}", exception)
        }
      }
    }
  }

  /**
   * Updates the model of the deleted cells and applies the cells that must be applied one by one, after the text edits were applied. Runs
   * outside the write lock, so the table and its listeners don't run under it, and cells applied one by one take their own write commands.
   */
  private fun finish() {
    for (cell in deletedCells) {
      cell.resource.onValueDeleted(cell.locale)
      fireCellUpdated(cell)
    }
    if (cellsToApplyOneByOne.size > MAX_CELLS_APPLIED_ONE_BY_ONE) {
      thisLogger().warn("\"$commandName\" applies ${cellsToApplyOneByOne.size} of ${cells.size} cells one by one, which is slow")
    }
    // Cells applied one by one edit the PSI, which requires committed documents.
    if (cellsToApplyOneByOne.isNotEmpty()) psiDocumentManager.commitAllDocuments()
    for (cell in cellsToApplyOneByOne) {
      if (cell.resource.writeValue(cell.locale, cell.edit.value, cell.file) && cell.isDelete) {
        cell.resource.onValueDeleted(cell.locale)
        fireCellUpdated(cell)
      }
    }
    reloadCells()
  }

  /** Plans the cells changed by [edits]. Requires read access. */
  private fun plan(edits: List<CellEdit>) {
    // The text edits of a file are applied at once, so deletes take effect before any value is added: plan them first.
    val changedCells = (edits.filter { it.value.isEmpty() } + edits.filter { it.value.isNotEmpty() }).mapNotNull(::changedCell)
    val unchangedCells = mutableSetOf<Cell>()
    val targetFiles = TargetFiles()
    for (cell in changedCells) {
      // Only new values need the file to add them to, and deleted values change which file later new values go into.
      val file = if (cell.item == null || cell.isDelete) targetFiles.fileOf(cell) else null
      cell.file = file
      val addedTag = if (cell.item == null) file?.let { editedXmlFile(it)?.stringTags?.get(cell.resource.key.name) } else null
      if (addedTag != null) {
        // An earlier batch added the value, and the table doesn't show it until it is reloaded. Update or delete it instead of adding it
        // again, which would duplicate the resource.
        val planned = if (cell.isDelete) planDelete(cell, addedTag) else planUpdate(cell, addedTag)
        if (!planned) hasUnreloadedCell = true
        continue
      }
      if (cell.item == null && cell.isDelete) {
        // There is no value to delete.
        unchangedCells.add(cell)
        continue
      }
      val directory = cell.resource.key.directory
      if (cell.item == null && file == null && directory != null) {
        val fileName = cell.resource.fallbackFileName(cell.locale, targetFiles.isDefaultDeleted(cell))
        newFiles.putIfAbsent(NewFile(directory, cell.locale, fileName), cell.resource)
      }
      if (!planTextEdit(cell, file)) {
        cellsToApplyOneByOne.add(cell)
        (cell.item?.let { tagOf(it)?.containingFile } ?: file)?.let(filesOfCellsToApplyOneByOne::add)
      }
      if (cell.isDelete) targetFiles.onDelete(cell, file)
    }
    cells = changedCells.filter { it !in unchangedCells }
  }

  /** Returns the cell of [edit], or null if [edit] doesn't change it or it can't be edited. */
  private fun changedCell(edit: CellEdit): Cell? {
    if (model.getKey(edit.modelRow).directory == null) return null // A dynamic resource, which isn't defined in an XML file
    val locale = model.getLocale(edit.modelColumn)
    if (locale == null && edit.modelColumn != StringResourceTableModel.DEFAULT_VALUE_COLUMN) return null
    val cell = Cell(edit, model.getStringResourceAt(edit.modelRow), locale)
    val value = if (locale == null) cell.resource.defaultValueAsString else cell.resource.getTranslationAsString(locale)
    val item = cell.item
    val changes =
      when {
        // An empty value may delete a value that an earlier batch added, which the model doesn't show until it is reloaded (see [plan]).
        item == null -> true
        // An earlier batch may have changed the value, and the model shows the old one until it is reloaded. So compare with the tag in the
        // file too: skip a new value that the file already has, and change a value that the file no longer has.
        edit.value != value -> edit.value.isEmpty() || tagOf(item)?.value?.text.let { it == null || it != cell.escapedValue }
        else -> tagOf(item)?.text.let { it != null && it != cell.resource.loadedTagText(locale) }
      }
    return cell.takeIf { changes }
  }

  /**
   * Chooses the file that each cell changes. A new translation goes into the only translation file of its locale, or else into a file named
   * like the file of the default value. The deletes of the batch are taken into account, as they are applied before the new values:
   * deleting the last value in one of two files of a locale leaves a single file for the locale, and deleting the default value of a row
   * makes its new translations go into strings.xml. Files that new values of the batch go into aren't counted as translation files.
   */
  private inner class TargetFiles {
    private val rowsWithDeletedDefault = mutableSetOf<Int>()
    private val localeFileCounts = mutableMapOf<Locale, MutableMap<VirtualFile, Int>>()
    /** Two cells can share an item, which is deleted from its file once. */
    private val deletedItems: MutableSet<ResourceItem> = Collections.newSetFromMap(IdentityHashMap())

    fun isDefaultDeleted(cell: Cell) = cell.edit.modelRow in rowsWithDeletedDefault

    fun fileOf(cell: Cell): XmlFile? =
      cell.resource.getTargetXmlFile(cell.locale, cell.edit.modelRow in rowsWithDeletedDefault) { locale ->
        data.findDefaultLocaleXml(fileCounts(locale).keys)
      }

    fun onDelete(cell: Cell, file: XmlFile?) {
      val locale = cell.locale
      if (locale == null) {
        rowsWithDeletedDefault.add(cell.edit.modelRow)
        return
      }
      val virtualFile = file?.virtualFile ?: return
      if (!deletedItems.add(cell.item ?: return)) return
      fileCounts(locale).computeIfPresent(virtualFile) { _, count -> if (count > 1) count - 1 else null }
    }

    private fun fileCounts(locale: Locale) = localeFileCounts.getOrPut(locale) { data.copyLocaleFileCounts(locale) }
  }

  /** Plans [cell] as a text edit of [file] and returns true, or returns false if it must be applied one by one. */
  private fun planTextEdit(cell: Cell, file: XmlFile?): Boolean {
    val item = cell.item
    return when {
      item == null -> file != null && planAdd(cell, file)
      cell.isDelete -> planDelete(cell, item)
      else -> planUpdate(cell, item)
    }
  }

  private fun planDelete(cell: Cell, item: ResourceItem): Boolean {
    val tag = tagOf(item) ?: return false
    return planDelete(cell, tag)
  }

  private fun planDelete(cell: Cell, tag: XmlTag): Boolean {
    val xml = editedXmlFile(tag.containingFile) ?: return false
    if (editedTags.add(tag)) {
      val document = xml.document
      val range = tag.textRange
      val lineStart = document.getLineStartOffset(document.getLineNumber(range.startOffset))
      val lineEnd = document.getLineEndOffset(document.getLineNumber(range.endOffset))
      // Delete the line of the tag if the tag is alone on it, to not leave an empty line behind.
      val chars = document.immutableCharSequence
      if (isBlank(chars, lineStart, range.startOffset) && isBlank(chars, range.endOffset, lineEnd)) {
        addTextEdit(xml, lineStart, minOf(lineEnd + 1, document.textLength), "")
      } else {
        addTextEdit(xml, range.startOffset, range.endOffset, "")
      }
    }
    deletedCells.add(cell)
    return true
  }

  private fun planUpdate(cell: Cell, item: ResourceItem): Boolean {
    val tag = tagOf(item) ?: return false
    return planUpdate(cell, tag)
  }

  private fun planUpdate(cell: Cell, tag: XmlTag): Boolean {
    if (tag.isEmpty) return false // <string name="key"/> has no value to replace
    val xml = editedXmlFile(tag.containingFile) ?: return false
    val text = cell.escapedValue ?: return false
    if (!editedTags.add(tag)) return false
    val range = tag.value.textRange
    addTextEdit(xml, range.startOffset, range.endOffset, text)
    cellsToReload.add(cell)
    return true
  }

  /** Inserts a new tag before the tag of the [anchorKey], or after the last tag, with the indentation of that tag. */
  private fun planAdd(cell: Cell, file: XmlFile): Boolean {
    val xml = editedXmlFile(file) ?: return false
    val document = xml.document
    val chars = document.immutableCharSequence
    val translatable = if (cell.locale == null && !cell.resource.isTranslatable) " translatable=\"false\"" else ""
    val value = cell.escapedValue ?: return false
    val tag = "<string name=\"${cell.resource.key.name}\"$translatable>$value</string>"
    val anchorTag = cell.locale?.let { anchorKey(cell.resource, it) }?.let { xml.stringTags[it.name] }
    if (anchorTag != null) {
      val start = anchorTag.textRange.startOffset
      val lineStart = document.getLineStartOffset(document.getLineNumber(start))
      if (isBlank(chars, lineStart, start)) {
        addTextEdit(xml, lineStart, lineStart, "${chars.subSequence(lineStart, start)}$tag\n")
      } else {
        addTextEdit(xml, start, start, "$tag ")
      }
    } else {
      val lineStart = xml.closingTagLineStart ?: return false // No </resources>, or it is not on a line of its own
      addTextEdit(xml, lineStart, lineStart, "${xml.indentOfLastTag}$tag\n")
    }
    cellsToReload.add(cell)
    return true
  }

  /**
   * Returns the key that a new [locale] translation of [resource] is inserted before: the next key after [resource] in the file of the
   * default value that has a [locale] translation. Like `StringResource.getAnchor`, but computed for all tags of the file at once.
   */
  private fun anchorKey(resource: StringResource, locale: Locale): StringResourceKey? {
    val tag = (resource.defaultValueAsResourceItem as? PsiResourceItem)?.tag ?: return null
    val parent = tag.parentTag ?: return null
    val keys =
      anchorKeys.getOrPut(parent to locale) {
        val keys = HashMap<XmlTag, StringResourceKey?>()
        var nextKey: StringResourceKey? = null
        for (subTag in parent.subTags.reversed()) {
          keys[subTag] = nextKey
          val name = subTag.takeIf { it.name == SdkConstants.TAG_STRING }?.getAttributeValue(SdkConstants.ATTR_NAME) ?: continue
          val key = StringResourceKey(name, resource.key.directory)
          if (data.containsKey(key) && data.getStringResource(key).getTranslationAsResourceItem(locale) != null) nextKey = key
        }
        keys
      }
    return keys[tag]
  }

  /**
   * Returns the tag of [item]. Like [getItemTag], but an item that isn't a [PsiResourceItem] (e.g. loaded from the repository cache) is
   * looked up by name in its [EditedXmlFile], instead of going through all tags of its file for every cell.
   */
  private fun tagOf(item: ResourceItem): XmlTag? {
    if (item is PsiResourceItem) return item.tag
    val file = getItemPsiFile(data.project, item)
    return editedXmlFile(file)?.stringTags?.get(item.name) ?: getItemTag(data.project, item)
  }

  /** Returns the [EditedXmlFile] of [file], or null if the file can't be edited as text. */
  private fun editedXmlFile(file: PsiFile?): EditedXmlFile? {
    if (file !is XmlFile) return null
    if (file in editedXmlFiles) return editedXmlFiles[file]
    val xml = createEditedXmlFile(file)
    editedXmlFiles[file] = xml
    return xml
  }

  private fun createEditedXmlFile(file: XmlFile): EditedXmlFile? {
    val document = psiDocumentManager.getDocument(file)?.takeIf { psiDocumentManager.isCommitted(it) } ?: return null
    val root = file.rootTag ?: return null
    val stringTags = HashMap<String, XmlTag>()
    for (tag in root.findSubTags(SdkConstants.TAG_STRING, root.namespace)) {
      tag.getAttributeValue(SdkConstants.ATTR_NAME)?.let { stringTags.putIfAbsent(it, tag) }
    }
    return EditedXmlFile(document, root, stringTags)
  }

  private fun addTextEdit(xml: EditedXmlFile, start: Int, end: Int, text: String) {
    xml.edits.add(TextEdit(start, end, text, textEditCount++))
  }

  private enum class TextEditResult {
    /** The planned text edits were applied (or there were none). */
    APPLIED,
    /** A document changed after the edits were planned (or they overlap), so they weren't applied. */
    OUTDATED,
    /** The user didn't make a file writable, so nothing was applied. */
    DECLINED,
  }

  /**
   * The files that the batch changes. The files of the cells applied one by one are made writable together with the files of the text
   * edits, so the user is asked once, and declining changes nothing.
   */
  private fun filesToMakeWritable(): Set<PsiFile> =
    editedXmlFiles.filterValues { it != null && it.edits.isNotEmpty() }.keys + filesOfCellsToApplyOneByOne

  /**
   * Applies the planned text edits in a write command, which is part of the global command of the batch. The write command first makes the
   * files writable (e.g. with a VCS checkout), outside the write lock.
   */
  private fun applyTextEdits(): TextEditResult {
    val editedFiles = editedXmlFiles.filterValues { it != null && it.edits.isNotEmpty() }
    val filesToMakeWritable = filesToMakeWritable()
    if (filesToMakeWritable.isEmpty()) return TextEditResult.APPLIED
    var result = TextEditResult.DECLINED
    // Global again: a modal dialog that makes the files writable (e.g. a VCS checkout) ends the current command while it is shown, and the
    // command that continues afterwards isn't global anymore.
    WriteCommandAction.writeCommandAction(data.project, filesToMakeWritable).withName(commandName).withGlobalUndo().run<RuntimeException> {
      val files = editedFiles.values.filterNotNull()
      files.forEach { psiDocumentManager.doPostponedOperationsAndUnblockDocument(it.document) }
      val sortedEdits = files.associateWith(::sortedEdits)
      if (files.any { it.document.modificationStamp != it.stamp } || sortedEdits.values.any { it == null }) {
        result = TextEditResult.OUTDATED
        return@run
      }
      for ((file, edits) in sortedEdits) {
        replaceText(file.document, edits!!)
        psiDocumentManager.commitDocument(file.document)
      }
      result = TextEditResult.APPLIED
    }
    return result
  }

  /**
   * Returns the edits of [file] in the order to apply them, or null if two of them overlap, which planning should never produce. Inserts at
   * an offset go before an edit that replaces the text after it, in the order they were planned.
   */
  private fun sortedEdits(file: EditedXmlFile): List<TextEdit>? {
    val sorted = file.edits.sortedWith(compareBy({ it.start }, { if (it.start == it.end) 0 else 1 }, { it.order }))
    if (sorted.zipWithNext().any { (previous, next) -> next.start < previous.end }) {
      thisLogger().error("Overlapping edits of ${psiDocumentManager.getPsiFile(file.document)?.name}")
      return null
    }
    return sorted
  }

  /**
   * Applies the [sorted] edits to [document], one by one from the end, so the offsets of the edits before stay valid, and inserts at an
   * offset end up in the planned order.
   *
   * Each edit replaces only the text that changes, so the range markers of the text in between stay valid, including when the batch is
   * undone. Smart pointers rely on them once their elements were garbage collected, e.g. those of the repository items of the untouched
   * tags (`StringResourceViewPanelTest.testRowsBetweenEditsCanBeEditedAfterUndoAndGarbageCollection`). Many edits are applied in bulk mode,
   * so editors and listeners update once.
   */
  private fun replaceText(document: Document, sorted: List<TextEdit>) {
    DocumentUtil.executeInBulk(document, sorted.size > MIN_EDITS_IN_BULK_MODE) {
      sorted.asReversed().forEach { document.replaceString(it.start, it.end, it.text) }
    }
  }

  /**
   * Reloads the changed cells, including those applied one by one, once the repositories of their resource directories have processed the
   * changes. Until then, an added cell still has no value, so a later batch finds its tag in the file when it plans (see [plan]).
   *
   * Deleted cells are reloaded too, although their model is updated right away: the reload of an earlier batch may still be pending, and
   * could load the deleted value again if the repository hadn't processed the delete yet. This reload runs after it, and removes it again.
   */
  private fun reloadCells() {
    val changedCells = (cellsToReload + deletedCells + cellsToApplyOneByOne).map { CellToReload(it.edit, it.resource, it.locale) }
    reloadAfterRepositoryUpdates(model, data, changedCells)
  }

  private fun fireCellUpdated(cell: Cell) = fireCellUpdated(model, cell.edit, cell.resource)
}

/**
 * A cell to reload after a batch, without the PSI and documents of the batch, which the callbacks of [reloadAfterRepositoryUpdates] keep in
 * memory.
 */
private class CellToReload(val edit: BatchCellEdit.CellEdit, val resource: StringResource, val locale: Locale?)

/** Reloads [cells] once the repositories of their resource directories have processed the changes. */
private fun reloadAfterRepositoryUpdates(model: StringResourceTableModel, data: StringResourceData, cells: List<CellToReload>) {
  if (cells.isEmpty()) return
  val keysByDirectory = cells.map { it.resource.key }.distinctBy { it.directory }
  var pendingDirectories = keysByDirectory.size
  for (key in keysByDirectory) {
    data.repository.invokeAfterPendingUpdatesFinish(key) {
      if (--pendingDirectories > 0) return@invokeAfterPendingUpdatesFinish
      if (data.project.isDisposed) return@invokeAfterPendingUpdatesFinish
      for (cell in cells) {
        // Skip a resource that was replaced in the meantime (e.g. by renaming its key).
        val resourceKey = cell.resource.key
        if (!data.containsKey(resourceKey) || data.getStringResource(resourceKey) !== cell.resource) continue
        cell.resource.reloadValue(cell.locale)
        fireCellUpdated(model, cell.edit, cell.resource)
      }
    }
  }
}

private fun fireCellUpdated(model: StringResourceTableModel, edit: BatchCellEdit.CellEdit, resource: StringResource) {
  // The model may have been reloaded before the repository finished.
  val row = edit.modelRow
  if (row < model.rowCount && model.getStringResourceAt(row) === resource) {
    model.fireTableCellUpdated(row, edit.modelColumn)
  }
}

private fun isBlank(chars: CharSequence, start: Int, end: Int) = (start until end).all { chars[it] == ' ' || chars[it] == '\t' }
