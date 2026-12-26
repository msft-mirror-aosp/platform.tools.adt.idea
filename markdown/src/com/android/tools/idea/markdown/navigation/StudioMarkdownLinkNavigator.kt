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
package com.android.tools.idea.markdown.navigation

import com.android.tools.idea.markdown.extensions.StudioMarkdownLinkNavigationHandler
import com.intellij.ide.BrowserUtil
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.navigation.ChooseByNameContributor
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.INativeFileType
import com.intellij.openapi.options.ConfigurableWithId
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.pom.Navigatable
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.util.concurrency.EdtExecutorService
import com.intellij.util.ui.update.UiNotifyConnector
import java.awt.Container
import java.awt.event.InputEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelListener
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.swing.event.ChangeListener
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.invariantSeparatorsPathString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.ui.preview.accessor.MarkdownLinkOpener
import org.intellij.plugins.markdown.ui.preview.accessor.MarkdownSourceLinkNavigator

/**
 * Project-scoped coroutine owner for link navigation initiated from Compose Markdown previews.
 *
 * Navigation must not run inside a Composable's `rememberCoroutineScope()`, because opening a target file in the same editor tab group
 * detaches the source Markdown tab's `ComposePanel` (`removeNotify()`), cancelling its composition scope mid-flight before `openTextEditor`
 * finishes positioning the caret and selecting the target line range.
 */
@Service(Service.Level.PROJECT) internal class StudioMarkdownNavigationService(val coroutineScope: CoroutineScope)

/** Parsed representation of a file path / URL with optional line, line range, and column coordinates. */
data class ParsedFileTarget(
  val path: String,
  val line: Int = -1,
  val endLine: Int? = null,
  val column: Int? = null,
)

/** Resolved relative file link against a base directory, preserving line/fragment suffixes. */
data class ResolvedRelativeLink(val file: Path, val navigationTarget: String)

/** Symbol URL kind for `class://`, `method://`, `field://`, and `symbol://` links. */
enum class MarkdownSymbolKind {
  CLASS,
  METHOD,
  FIELD,
  ANY,
}

/** Parsed symbol URL (`name`, optional `#member`, and [MarkdownSymbolKind]). */
data class ParsedSymbolUrl(val symbol: String, val kind: MarkdownSymbolKind)

private val NON_SLASH_URI_SCHEME_PREFIXES =
  listOf("mailto:", "tel:", "data:", "javascript:", "about:", "jar:", "jrt:", "file:", "urn:", "blob:")

private val COLON_LINE_SUFFIX_REGEX = Regex(""":(\d+)(?::(\d+))?(?:-(\d+)(?::\d+)?)?:?$""")
private val FRAGMENT_LINE_REGEX = Regex("""^L(\d+)(?:[,:](\d+))?(?:-L?(\d+)(?:[,:]\d+)?)?$""", RegexOption.IGNORE_CASE)

private val SYMBOL_URL_SCHEMES =
  listOf(
    "class://" to MarkdownSymbolKind.CLASS,
    "method://" to MarkdownSymbolKind.METHOD,
    "field://" to MarkdownSymbolKind.FIELD,
    "symbol://" to MarkdownSymbolKind.ANY,
  )

private const val FILE_URL_PREFIX = "file://"
private const val SETTINGS_URL_PREFIX = "settings://"

/**
 * Returns `true` when [url] (already trimmed) can represent a relative filesystem path from a document's parent directory rather than an
 * absolute path, in-document `#anchor`, or URI with a scheme.
 */
fun isRelativeLinkCandidate(url: String): Boolean {
  if (url.isEmpty()) return false
  if (url.startsWith('#') || url.startsWith('/') || url.startsWith('\\')) return false
  if ("://" in url) return false
  return !isWindowsDrivePath(url) && NON_SLASH_URI_SCHEME_PREFIXES.none { url.startsWith(it, ignoreCase = true) }
}

private fun isWindowsDrivePath(url: String): Boolean =
  url.length >= 2 && url[0].isLetter() && url[1] == ':' && (url.length == 2 || url[2] == '/' || url[2] == '\\')

/**
 * Resolves a relative Markdown link [url] (already trimmed) against [baseDir], preserving any `#fragment` (e.g. `#L10-L20`) or numeric
 * `:line` suffix (e.g. `:42`, `:42-50`, `:42:8`) for downstream navigation. Returns `null` if [url] is not a relative link candidate or no
 * matching regular file exists on disk.
 */
fun resolveRelativeLink(url: String, baseDir: Path): ResolvedRelativeLink? {
  if (!isRelativeLinkCandidate(url)) return null
  val hashIndex = url.indexOf('#')
  val pathBeforeHash = if (hashIndex != -1) url.substring(0, hashIndex) else url
  val fragmentSuffix = if (hashIndex != -1) url.substring(hashIndex) else ""
  if (pathBeforeHash.isEmpty()) return null

  val lastSep = maxOf(pathBeforeHash.lastIndexOf('/'), pathBeforeHash.lastIndexOf('\\'))
  val colonMatch =
    COLON_LINE_SUFFIX_REGEX.find(pathBeforeHash)?.takeIf { match ->
      match.range.first > lastSep + 1 && pathBeforeHash.indexOf(':', lastSep + 1) == match.range.first
    }

  val candidates = buildList {
    if (colonMatch != null) {
      add(pathBeforeHash.substring(0, colonMatch.range.first) to pathBeforeHash.substring(colonMatch.range.first))
    }
    add(pathBeforeHash to "")
  }

  for ((rawRelativePath, colonSuffix) in candidates) {
    val resolved = resolveExistingRegularFile(baseDir, rawRelativePath) ?: resolveUrlDecodedRegularFile(baseDir, rawRelativePath)
    if (resolved != null) {
      val targetPath = resolved.toAbsolutePath().normalize().invariantSeparatorsPathString
      return ResolvedRelativeLink(file = resolved, navigationTarget = "$targetPath$colonSuffix$fragmentSuffix")
    }
  }
  return null
}

/**
 * Parses a symbol URL such as `class://com.example.Foo`, `method://com.example.Foo#bar`, `field://com.example.Foo#baz`, `symbol://Foo`, or
 * `file://class://com.example.Foo`.
 */
fun parseSymbolUrl(url: String): ParsedSymbolUrl? {
  val stripped = url.removePrefix(FILE_URL_PREFIX)
  for ((prefix, kind) in SYMBOL_URL_SCHEMES) {
    val schemePrefix = prefix.removeSuffix("//")
    if (stripped.startsWith(schemePrefix, ignoreCase = true)) {
      val symbol = stripped.substring(schemePrefix.length).removePrefix("//").trim()
      if (symbol.isNotEmpty()) {
        return ParsedSymbolUrl(symbol, kind)
      }
    }
  }
  return null
}

/** Parses a local path or `file://` URL with optional `#L10`, `#L10-L20`, `#L10,5`, `:10`, `:10-20`, or `:10:5` coordinates. */
fun parseFileTarget(rawUrl: String): ParsedFileTarget {
  val trimmed = rawUrl.trim()
  val hashIndex = trimmed.indexOf('#')
  val beforeHash = if (hashIndex != -1) trimmed.substring(0, hashIndex) else trimmed
  val fragment = if (hashIndex != -1) trimmed.substring(hashIndex + 1) else ""

  var line = -1
  var endLine: Int? = null
  var column: Int? = null

  if (fragment.isNotEmpty()) {
    val match = FRAGMENT_LINE_REGEX.matchEntire(fragment)
    if (match != null) {
      line = match.groupValues[1].toIntOrNull() ?: -1
      column = match.groupValues[2].toIntOrNull()
      endLine = match.groupValues[3].toIntOrNull()
    }
  }

  var pathPart = beforeHash.substringBefore('?')
  val lastSep = maxOf(pathPart.lastIndexOf('/'), pathPart.lastIndexOf('\\'))
  val colonMatch =
    COLON_LINE_SUFFIX_REGEX.find(pathPart)?.takeIf { match ->
      match.range.first > lastSep + 1 && pathPart.indexOf(':', lastSep + 1) == match.range.first
    }
  if (colonMatch != null) {
    pathPart = pathPart.substring(0, colonMatch.range.first)
    if (line == -1) {
      line = colonMatch.groupValues[1].toIntOrNull() ?: -1
      column = colonMatch.groupValues[2].toIntOrNull()
      endLine = colonMatch.groupValues[3].toIntOrNull()
    }
  }

  val decodedPath = decodeFileUriOrPath(pathPart)
  return ParsedFileTarget(path = decodedPath, line = line, endLine = endLine, column = column)
}

/**
 * Rich link navigator for Android Studio's Markdown preview.
 *
 * Resolution order:
 * 1. Registered [StudioMarkdownLinkNavigationHandler] extensions (for plugin-specific schemes or nested editors).
 * 2. In-document `#anchor` links (via [onAnchorClick]).
 * 3. `settings://` IDE settings URLs.
 * 4. `source://` platform Markdown source links.
 * 5. `http://` / `https://` web URLs.
 * 6. `class://`, `method://`, `field://`, and `symbol://` IDE symbol links.
 * 7. Relative links resolved against [sourceFile]'s parent directory, `file://` URLs, absolute paths, and project-relative paths with
 *    `#L10-L20` / `:line` support.
 */
object StudioMarkdownLinkNavigator {
  private val logger = thisLogger()

  suspend fun navigate(
    project: Project?,
    url: String,
    sourceFile: VirtualFile? = null,
    dataContext: DataContext? = null,
    onAnchorClick: ((String) -> Boolean)? = null,
    edtDispatcher: CoroutineContext = Dispatchers.EDT,
  ): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return false

    // 1. Plugin-contributed link navigation interceptors.
    if (project != null && !project.isDisposed) {
      for (handler in StudioMarkdownLinkNavigationHandler.EP_NAME.extensionsIfPointIsRegistered) {
        val handled =
          try {
            handler.navigate(project, trimmed, sourceFile, dataContext)
          } catch (e: Exception) {
            if (e is CancellationException || e is ControlFlowException) throw e
            logger.warn("StudioMarkdownLinkNavigationHandler failed for '$trimmed'", e)
            false
          }
        if (handled) return true
      }
    }

    // 2. In-document #anchor navigation.
    if (trimmed.startsWith('#')) {
      val anchor = trimmed.removePrefix("#")
      if (onAnchorClick != null && onAnchorClick(anchor)) {
        return true
      }
      if (sourceFile == null) {
        return false
      }
    }

    // 3. Settings URLs.
    if (trimmed.startsWith(SETTINGS_URL_PREFIX, ignoreCase = true)) {
      if (project == null || project.isDisposed) return false
      val target = trimmed.substring(SETTINGS_URL_PREFIX.length)
      withContext(edtDispatcher + ModalityState.any().asContextElement()) {
        if (project.isDisposed) return@withContext
        @Suppress("UnstableApiUsage")
        WriteIntentReadAction.run {
          if (project.isDisposed) return@run
          val showSettingsUtil = ShowSettingsUtil.getInstance()
          val handled =
            try {
              showSettingsUtil.showSettingsDialog(project, { (it as? ConfigurableWithId)?.id == target }, null)
              true
            } catch (_: IllegalStateException) {
              false
            }
          if (!handled && !project.isDisposed) {
            showSettingsUtil.showSettingsDialog(project, target)
          }
        }
      }
      return true
    }

    // 4. Platform source:// links.
    if (
      trimmed.startsWith("source://", ignoreCase = true) &&
        readAction { MarkdownSourceLinkNavigator.navigate(project, trimmed, sourceFile) }
    ) {
      return true
    }

    // 5. Web URLs.
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
      if (!Registry.`is`("markdown.open.link.in.external.browser", true)) return false
      withContext(edtDispatcher) {
        if (project != null && project.isDisposed) return@withContext
        BrowserUtil.browse(trimmed, project)
      }
      return true
    }

    // 6. Symbol URLs (class://, method://, field://, symbol://).
    val parsedSymbol = parseSymbolUrl(trimmed)
    if (parsedSymbol != null) {
      if (project == null || project.isDisposed) return false
      return navigateToSymbol(project, parsedSymbol, edtDispatcher)
    }

    // 7. Relative paths against sourceFile.parent, file:// URLs, absolute paths, and project-relative paths.
    if (project != null && !project.isDisposed) {
      val baseDir = sourceFile?.takeIf { it.isInLocalFileSystem }?.fileSystem?.getNioPath(sourceFile)?.parent
      val isRelative = baseDir != null && isRelativeLinkCandidate(trimmed)
      val effectiveTarget =
        if (isRelative) {
          val resolved = withContext(Dispatchers.IO) { resolveRelativeLink(trimmed, baseDir) }
          resolved?.navigationTarget ?: trimmed
        } else {
          trimmed
        }

      if (navigateToFileTarget(project, effectiveTarget, edtDispatcher, deferMarkdownFragment = isRelative)) {
        return true
      }
    }

    // 8. Platform Markdown link opener fallback.
    withContext(edtDispatcher) {
      if (project != null && project.isDisposed) return@withContext
      WriteIntentReadAction.run {
        if (project != null && project.isDisposed) return@run
        @Suppress("UnstableApiUsage") MarkdownLinkOpener.getInstance().openLink(project, trimmed, sourceFile)
      }
    }
    return true
  }

  private suspend fun navigateToSymbol(
    project: Project,
    parsed: ParsedSymbolUrl,
    edtDispatcher: CoroutineContext,
  ): Boolean {
    val resolved =
      readAction {
        if (project.isDisposed || DumbService.isDumb(project)) return@readAction null
        val target =
          try {
            resolveSymbolNavigatable(project, parsed)
          } catch (_: IndexNotReadyException) {
            null
          } ?: return@readAction null
        if (target is PsiElement) {
          SmartPointerManager.getInstance(project).createSmartPsiElementPointer(target)
        } else {
          target
        }
      } ?: return false

    return withContext(edtDispatcher + NonCancellable) {
      if (project.isDisposed) return@withContext false
      @Suppress("UnstableApiUsage")
      WriteIntentReadAction.compute<Boolean> {
        if (project.isDisposed) return@compute false
        val navigatable =
          when (resolved) {
            is Navigatable -> resolved
            is SmartPsiElementPointer<*> -> resolved.element as? Navigatable
            else -> null
          } ?: return@compute false
        if (navigatable is PsiElement && !navigatable.isValid) return@compute false
        if (navigatable.canNavigate()) {
          navigatable.navigate(true)
          true
        } else {
          false
        }
      }
    }
  }

  private fun resolveSymbolNavigatable(project: Project, parsed: ParsedSymbolUrl): Navigatable? {
    val scope = GlobalSearchScope.allScope(project)
    val projectScope = GlobalSearchScope.projectScope(project)
    val hashIdx = parsed.symbol.indexOf('#')
    val classPart = if (hashIdx != -1) parsed.symbol.substring(0, hashIdx) else parsed.symbol
    val memberPart = if (hashIdx != -1) parsed.symbol.substring(hashIdx + 1).substringBefore('(') else null

    val facade = JavaPsiFacade.getInstance(project)
    val shortNamesCache = PsiShortNamesCache.getInstance(project)

    // Try exact FQN lookup first.
    val targetClass =
      facade.findClass(classPart, projectScope)
        ?: facade.findClass(classPart, scope)
        ?: shortNamesCache.getClassesByName(classPart.substringAfterLast('.'), projectScope).firstOrNull()
        ?: shortNamesCache.getClassesByName(classPart.substringAfterLast('.'), scope).firstOrNull()

    if (targetClass != null) {
      if (memberPart != null) {
        val member: Navigatable? =
          when (parsed.kind) {
            MarkdownSymbolKind.METHOD -> targetClass.findMethodsByName(memberPart, true).firstOrNull() as? Navigatable
            MarkdownSymbolKind.FIELD -> targetClass.findFieldByName(memberPart, true) as? Navigatable
            else ->
              (targetClass.findMethodsByName(memberPart, true).firstOrNull() ?: targetClass.findFieldByName(memberPart, true))
                as? Navigatable
          }
        if (member != null && member.canNavigate()) return member
      }
      if (parsed.kind == MarkdownSymbolKind.CLASS || parsed.kind == MarkdownSymbolKind.ANY || memberPart == null) {
        return (targetClass as? Navigatable)?.takeIf { it.canNavigate() }
      }
    }

    // Fallback: lookup by method/field short name or general ChooseByNameContributor.
    val shortName = (memberPart ?: classPart).substringAfterLast('.')
    when (parsed.kind) {
      MarkdownSymbolKind.METHOD -> {
        val method =
          shortNamesCache.getMethodsByName(shortName, projectScope).firstOrNull()
            ?: shortNamesCache.getMethodsByName(shortName, scope).firstOrNull()
        if (method is Navigatable && method.canNavigate()) return method
      }
      MarkdownSymbolKind.FIELD -> {
        val field =
          shortNamesCache.getFieldsByName(shortName, projectScope).firstOrNull()
            ?: shortNamesCache.getFieldsByName(shortName, scope).firstOrNull()
        if (field is Navigatable && field.canNavigate()) return field
      }
      else -> Unit
    }

    for (contributor in ChooseByNameContributor.SYMBOL_EP_NAME.extensionList) {
      val items =
        try {
          contributor.getItemsByName(shortName, shortName, project, false)
        } catch (e: Exception) {
          if (e is CancellationException || e is ControlFlowException) throw e
          emptyArray()
        }
      val nav = items.firstOrNull { it is Navigatable && it.canNavigate() } as? Navigatable
      if (nav != null) return nav
    }
    return null
  }

  private suspend fun navigateToFileTarget(
    project: Project,
    target: String,
    edtDispatcher: CoroutineContext,
    deferMarkdownFragment: Boolean = false,
  ): Boolean {
    val parsed = parseFileTarget(target)
    if (parsed.path.isEmpty()) return false

    val virtualFile = findVirtualFile(project, parsed.path) ?: return false
    if (virtualFile.isDirectory) return false

    if (deferMarkdownFragment && parsed.line < 1 && hasNonEmptyFragment(target) && virtualFile.name.endsWith(".md", ignoreCase = true)) {
      return false
    }

    if (!TrustedProjects.isProjectTrusted(project) && readAction { virtualFile.fileType } is INativeFileType) {
      logger.warn("Blocked opening ${virtualFile.name} in external application from untrusted project")
      return true
    }

    val colZeroBased = if (parsed.column != null && parsed.column >= 1) parsed.column - 1 else 0
    val descriptor =
      readAction {
        if (project.isDisposed || !virtualFile.isValid) return@readAction null
        if (parsed.line >= 1) OpenFileDescriptor(project, virtualFile, parsed.line - 1, colZeroBased)
        else OpenFileDescriptor(project, virtualFile)
      } ?: return false

    // Use NonCancellable once we begin opening the editor: switching tabs inside the same editor pane detaches the
    // source ComposePanel and would otherwise cancel a Compose-owned caller scope mid-flight before OpenFileDescriptor
    // navigation, line-range selection, and scroll positioning finish.
    return withContext(NonCancellable) {
      if (project.isDisposed) return@withContext false
      val fileEditorManager = FileEditorManager.getInstance(project)
      @Suppress("UnstableApiUsage")
      val editor =
        fileEditorManager.openTextEditor(
          descriptor,
          FileEditorOpenRequest.fromDescriptor(descriptor).withRequestFocus(true),
        )
      if (project.isDisposed) return@withContext false

      if (editor == null) {
        return@withContext withContext(edtDispatcher) {
          if (project.isDisposed) return@withContext false
          @Suppress("UnstableApiUsage")
          WriteIntentReadAction.compute<Boolean> {
            if (project.isDisposed || !virtualFile.isValid) return@compute false
            fileEditorManager.openFile(virtualFile, true).isNotEmpty()
          }
        }
      }

      if (parsed.line >= 1) {
        withContext(edtDispatcher) {
          if (project.isDisposed || editor.isDisposed) return@withContext
          @Suppress("UnstableApiUsage")
          WriteIntentReadAction.run {
            if (project.isDisposed || editor.isDisposed) return@run
            ensureCaretSelectionAndScroll(
              project = project,
              editor = editor,
              startLineOneBased = parsed.line,
              endLineOneBased = parsed.endLine,
              columnZeroBased = colZeroBased,
            )
          }
        }
      }
      true
    }
  }

  private suspend fun findVirtualFile(project: Project, path: String): VirtualFile? {
    findVirtualFileDirect(project, path)?.let {
      return it
    }
    if ('%' in path) {
      val decoded = decodePercentEncoding(path)
      if (decoded != path) {
        return findVirtualFileDirect(project, decoded)
      }
    }
    return null
  }

  private suspend fun findVirtualFileDirect(project: Project, path: String): VirtualFile? {
    if (path.isEmpty() || path.startsWith("//") || path.startsWith("\\\\")) return null
    val foundOnDisk =
      withContext(Dispatchers.IO) {
        if ("://" in path) {
          VirtualFileManager.getInstance().findFileByUrl(path)?.let {
            return@withContext it
          }
        }
        val localFs = LocalFileSystem.getInstance()
        try {
          val nioPath = Path.of(path)
          if (nioPath.isAbsolute && Files.exists(nioPath)) {
            localFs.refreshAndFindFileByNioFile(nioPath)?.let {
              return@withContext it
            }
          }
        } catch (_: InvalidPathException) {
          // Fall through to project-relative lookup.
        }

        val basePath = project.basePath
        if (basePath != null) {
          try {
            val candidate = Path.of(basePath).resolve(path).normalize()
            if (Files.exists(candidate)) {
              localFs.refreshAndFindFileByNioFile(candidate)?.let {
                return@withContext it
              }
            }
          } catch (_: InvalidPathException) {
            // Ignore invalid path.
          }
        }
        null
      }
    if (foundOnDisk != null) return foundOnDisk

    return readAction {
      if (project.isDisposed) return@readAction null
      ProjectRootManager.getInstance(project).contentRoots.asSequence().firstNotNullOfOrNull { root ->
        root.findFileByRelativePath(path)
      }
    }
  }
}

private fun decodeFileUriOrPath(pathPart: String): String {
  if (pathPart.startsWith("file:", ignoreCase = true)) {
    try {
      val uri = URI(pathPart)
      if (uri.scheme.equals("file", ignoreCase = true) && uri.path != null) {
        val authority = uri.authority
        if (!authority.isNullOrEmpty() && !authority.equals("localhost", ignoreCase = true)) {
          return ""
        }
        val localUri =
          if (authority.equals("localhost", ignoreCase = true)) {
            URI("file", null, uri.path, null)
          } else {
            uri
          }
        return Path.of(localUri).invariantSeparatorsPathString
      }
    } catch (_: Exception) {
      // Fall back to stripping file:// prefix for local paths only.
    }
    var stripped =
      when {
        pathPart.startsWith(FILE_URL_PREFIX, ignoreCase = true) -> {
          val afterPrefix = pathPart.substring(FILE_URL_PREFIX.length)
          if (afterPrefix.startsWith("localhost/", ignoreCase = true)) {
            afterPrefix.substring("localhost".length)
          } else if (afterPrefix.startsWith("/")) {
            afterPrefix
          } else {
            return ""
          }
        }
        else -> pathPart.substring("file:".length)
      }
    val normalized =
      if (stripped.length >= 3 && stripped[0] == '/' && stripped[1].isLetter() && stripped[2] == ':') {
        stripped.substring(1)
      } else {
        stripped
      }
    return decodePercentEncoding(normalized)
  }
  return pathPart
}

private fun decodePercentEncoding(path: String): String {
  if ('%' !in path) return path
  return try {
    URLDecoder.decode(path.replace("+", "%2B"), Charsets.UTF_8)
  } catch (_: IllegalArgumentException) {
    path
  }
}

private fun resolveExistingRegularFile(baseDir: Path, relativePath: String): Path? {
  if (relativePath.isEmpty()) return null
  return try {
    val candidate = baseDir.resolve(relativePath).toAbsolutePath().normalize()
    candidate.takeIf { Files.isRegularFile(it) }
  } catch (_: InvalidPathException) {
    null
  } catch (_: SecurityException) {
    null
  }
}

private fun resolveUrlDecodedRegularFile(baseDir: Path, relativePath: String): Path? {
  if ('%' !in relativePath) return null
  val decoded =
    try {
      URLDecoder.decode(relativePath.replace("+", "%2B"), Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
      return null
    }
  return if (decoded != relativePath) resolveExistingRegularFile(baseDir, decoded) else null
}

private val ACTIVE_NAVIGATION_GUARD_KEY = Key.create<() -> Unit>("StudioMarkdownLinkNavigator.activeScrollGuard")

private data class NavigationTargetOffsets(
  val caretOffset: Int,
  val lineStart: Int,
  val lineEnd: Int,
  val selectionRange: IntRange?,
)

/**
 * Moves the caret, applies any line-range selection, unfolds collapsed regions intersecting the target, and centers the viewport once async
 * editor loading, state restoration, and Swing viewport layout have completed.
 */
internal fun ensureCaretSelectionAndScroll(
  project: Project,
  editor: Editor,
  startLineOneBased: Int,
  endLineOneBased: Int?,
  columnZeroBased: Int,
) {
  var inApplyPosition = false

  fun computeTarget(): NavigationTargetOffsets? {
    val lineCount = editor.document.lineCount
    if (lineCount <= 0) return null
    val startLineZero = (startLineOneBased - 1).coerceIn(0, lineCount - 1)
    val lineStart = editor.document.getLineStartOffset(startLineZero)
    val lineEnd = editor.document.getLineEndOffset(startLineZero)
    val caretOffset = if (columnZeroBased > 0) (lineStart + columnZeroBased).coerceAtMost(lineEnd) else lineStart
    val selectionRange =
      if (endLineOneBased != null && endLineOneBased >= startLineOneBased) {
        val endLineZero = (endLineOneBased - 1).coerceIn(startLineZero, lineCount - 1)
        lineStart..editor.document.getLineEndOffset(endLineZero)
      } else {
        null
      }
    return NavigationTargetOffsets(
      caretOffset = caretOffset,
      lineStart = lineStart,
      lineEnd = lineEnd,
      selectionRange = selectionRange,
    )
  }

  fun applyPositionAndScroll() {
    if (inApplyPosition || project.isDisposed || editor.isDisposed) return
    val target = computeTarget() ?: return
    inApplyPosition = true
    try {
      applyCaretSelectionAndCenterScroll(editor, target)
    } finally {
      inApplyPosition = false
    }
  }

  fun isPositionedAndVisible(): Boolean {
    if (project.isDisposed || editor.isDisposed) return true
    val target = computeTarget() ?: return true
    if (editor.caretModel.offset != target.caretOffset) return false
    val selectionRange = target.selectionRange
    if (selectionRange != null) {
      val selection = editor.selectionModel
      if (!selection.hasSelection() || selection.selectionStart != selectionRange.first || selection.selectionEnd != selectionRange.last) {
        return false
      }
    }
    val visibleArea = editor.scrollingModel.visibleArea
    if (visibleArea.height <= 0 || visibleArea.width <= 0) return false
    val caretY = editor.visualLineToY(editor.caretModel.visualPosition.line)
    val lineHeight = editor.lineHeight
    return caretY >= visibleArea.y && (caretY + lineHeight) <= (visibleArea.y + visibleArea.height)
  }

  FileEditorManager.getInstance(project).runWhenLoaded(editor) {
    if (project.isDisposed || editor.isDisposed) return@runWhenLoaded
    editor.getUserData(ACTIVE_NAVIGATION_GUARD_KEY)?.invoke()
    applyPositionAndScroll()
    if (editor is EditorEx) {
      installAsyncEditorNavigationGuard(
        editor = editor,
        isInApply = { inApplyPosition },
        isPositionedAndVisible = ::isPositionedAndVisible,
        applyPositionAndScroll = ::applyPositionAndScroll,
      )
    }
  }
}

private fun applyCaretSelectionAndCenterScroll(editor: Editor, target: NavigationTargetOffsets) {
  val validateRoot = generateSequence<Container>(editor.component) { it.parent }.firstOrNull { it.isValidateRoot }
  (validateRoot ?: editor.component).validate()

  val scrollingModel = editor.scrollingModel
  scrollingModel.disableAnimation()
  try {
    editor.caretModel.removeSecondaryCarets()
    editor.caretModel.moveToOffset(target.caretOffset.coerceIn(0, editor.document.textLength))

    val unfoldRange = TextRange(target.lineStart, target.selectionRange?.last ?: target.lineEnd)
    val foldRegions = editor.foldingModel.allFoldRegions
    if (foldRegions.any { it.isValid && !it.isExpanded && unfoldRange.intersects(it) }) {
      editor.foldingModel.runBatchFoldingOperation {
        for (region in foldRegions) {
          if (region.isValid && !region.isExpanded && unfoldRange.intersects(region)) {
            region.isExpanded = true
          }
        }
      }
    }

    val selectionRange = target.selectionRange
    if (selectionRange != null) {
      editor.selectionModel.setSelection(selectionRange.first, selectionRange.last)
    } else {
      editor.selectionModel.removeSelection()
    }

    scrollingModel.scrollToCaret(ScrollType.CENTER)
  } finally {
    scrollingModel.enableAnimation()
  }
}

@Suppress("UnstableApiUsage")
private fun installAsyncEditorNavigationGuard(
  editor: EditorEx,
  isInApply: () -> Boolean,
  isPositionedAndVisible: () -> Boolean,
  applyPositionAndScroll: () -> Unit,
) {
  val guardDisposable =
    if (editor is EditorImpl) {
      Disposer.newDisposable("StudioMarkdownLinkNavigator.navigationGuard").also { EditorUtil.disposeWithEditor(editor, it) }
    } else {
      EditorUtil.runWhenViewportReady(editor) { applyPositionAndScroll() }
      return
    }

  var guardActive = true
  var timeoutFuture: ScheduledFuture<*>? = null
  val viewport = editor.scrollPane.viewport
  lateinit var disposeGuard: () -> Unit

  val viewportListener = ChangeListener {
    if (!guardActive || isInApply()) return@ChangeListener
    if (isUserInputEventInProgress()) {
      disposeGuard()
    } else if (!isPositionedAndVisible()) {
      applyPositionAndScroll()
    }
  }
  val cancelOnUserInput = {
    if (guardActive) {
      disposeGuard()
    }
  }
  val wheelListener = MouseWheelListener { cancelOnUserInput() }
  val mouseListener =
    object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) = cancelOnUserInput()
    }
  val keyListener =
    object : KeyAdapter() {
      override fun keyPressed(e: KeyEvent) = cancelOnUserInput()
    }
  val caretListener =
    object : CaretListener {
      override fun caretPositionChanged(event: CaretEvent) {
        if (guardActive && !isInApply()) disposeGuard()
      }
    }
  val selectionListener =
    object : SelectionListener {
      override fun selectionChanged(e: SelectionEvent) {
        if (guardActive && !isInApply()) disposeGuard()
      }
    }

  val detachListeners = {
    if (guardActive) {
      guardActive = false
      timeoutFuture?.cancel(false)
      timeoutFuture = null
      if (editor.getUserData(ACTIVE_NAVIGATION_GUARD_KEY) === disposeGuard) {
        editor.putUserData(ACTIVE_NAVIGATION_GUARD_KEY, null)
      }
      viewport.removeChangeListener(viewportListener)
      editor.scrollPane.removeMouseWheelListener(wheelListener)
      editor.contentComponent.removeMouseListener(mouseListener)
      editor.contentComponent.removeKeyListener(keyListener)
    }
  }

  disposeGuard = {
    if (guardActive) {
      detachListeners()
      Disposer.dispose(guardDisposable)
    }
  }
  editor.putUserData(ACTIVE_NAVIGATION_GUARD_KEY, disposeGuard)

  viewport.addChangeListener(viewportListener)
  editor.scrollPane.addMouseWheelListener(wheelListener)
  editor.contentComponent.addMouseListener(mouseListener)
  editor.contentComponent.addKeyListener(keyListener)
  editor.caretModel.addCaretListener(caretListener, guardDisposable)
  editor.selectionModel.addSelectionListener(selectionListener, guardDisposable)
  Disposer.register(guardDisposable) { detachListeners() }
  if (!ApplicationManager.getApplication().isUnitTestMode) {
    timeoutFuture =
      EdtExecutorService.getScheduledExecutorInstance()
        .schedule(
          { disposeGuard() },
          2000,
          TimeUnit.MILLISECONDS,
        )
  }

  EditorUtil.runWhenViewportReady(editor) {
    if (guardActive) {
      applyPositionAndScroll()
    }
  }
  UiNotifyConnector.doWhenFirstShown(
    editor.contentComponent,
    {
      if (guardActive) {
        applyPositionAndScroll()
        ApplicationManager.getApplication()
          .invokeLater(
            {
              if (guardActive && !isPositionedAndVisible()) {
                applyPositionAndScroll()
              }
            },
            ModalityState.any(),
          )
      }
    },
    guardDisposable,
  )
}

private fun hasNonEmptyFragment(target: String): Boolean {
  val lastSep = maxOf(target.lastIndexOf('/'), target.lastIndexOf('\\'))
  val hashIdx = target.indexOf('#', startIndex = (lastSep + 1).coerceAtLeast(0))
  return hashIdx != -1 && hashIdx + 1 < target.length
}

private fun isUserInputEventInProgress(): Boolean = IdeEventQueue.getInstance().trueCurrentEvent is InputEvent
