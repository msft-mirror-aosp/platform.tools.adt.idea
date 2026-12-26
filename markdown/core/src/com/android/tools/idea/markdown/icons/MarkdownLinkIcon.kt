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
package com.android.tools.idea.markdown.icons

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.intellij.ide.plugins.PluginManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.fileTypes.PlainTextLikeFileType
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.DeferredIcon
import com.intellij.ui.RetrievableIcon
import com.intellij.ui.icons.CachedImageIcon
import com.intellij.ui.icons.CompositeIcon
import com.intellij.ui.icons.IconPathProvider
import com.intellij.ui.icons.IconWrapperWithToolTipComposite
import com.intellij.ui.icons.RowIcon
import com.intellij.util.IconUtil
import javax.swing.Icon
import kotlinx.coroutines.CancellationException
import org.jetbrains.jewel.bridge.icon.fromPlatformIcon
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon as JewelIcon
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icon.IntelliJIconKey
import org.jetbrains.jewel.ui.icon.newUiChecker
import org.jetbrains.jewel.ui.painter.PainterHint
import org.jetbrains.jewel.ui.painter.PainterProvider
import org.jetbrains.jewel.ui.painter.ResourcePainterProvider

/**
 * Icon representation rendered inline in Markdown links or task lists.
 *
 * Encapsulates either platform [IconKey]s with explicit [ClassLoader]s, arbitrary [ImageBitmap]s, or a horizontal sequence of icons.
 */
sealed interface MarkdownLinkIcon {
  data class Keyed(
    val iconKey: IconKey,
    val classLoader: ClassLoader = iconKey.iconClass.classLoader,
  ) : MarkdownLinkIcon

  @JvmInline value class Bitmap(val imageBitmap: ImageBitmap) : MarkdownLinkIcon

  data class Row(val icons: List<MarkdownLinkIcon>) : MarkdownLinkIcon {
    constructor(vararg icons: MarkdownLinkIcon) : this(icons.toList())
  }
}

/** Total number of leaf icons rendered horizontally by this [MarkdownLinkIcon]. */
val MarkdownLinkIcon.iconCount: Int
  get() =
    when (this) {
      is MarkdownLinkIcon.Row -> icons.sumOf { it.iconCount }
      is MarkdownLinkIcon.Keyed,
      is MarkdownLinkIcon.Bitmap -> 1
    }

/** Renders a [MarkdownLinkIcon] in Compose using Jewel's painter pipeline. */
@Composable
fun MarkdownLinkIconView(
  icon: MarkdownLinkIcon,
  modifier: Modifier = Modifier,
  contentDescription: String? = null,
) {
  if (icon is MarkdownLinkIcon.Row) {
    Row(
      modifier = modifier,
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      icon.icons.forEachIndexed { index, subIcon ->
        MarkdownLinkIconView(
          icon = subIcon,
          modifier = Modifier.size(14.dp).testTag("MarkdownLinkRowIconSlot_$index"),
          contentDescription = if (index == 0) contentDescription else null,
        )
      }
    }
    return
  }

  val isNewUi = JewelTheme.newUiChecker.isNewUi()
  val painterProvider: PainterProvider =
    remember(icon, isNewUi) {
      when (icon) {
        is MarkdownLinkIcon.Keyed -> ResourcePainterProvider(basePath = icon.iconKey.path(isNewUi), icon.classLoader)
        is MarkdownLinkIcon.Bitmap ->
          object : PainterProvider {
            @Composable
            override fun getPainter(vararg hints: PainterHint): State<Painter> =
              remember(icon) { mutableStateOf(BitmapPainter(icon.imageBitmap)) }
          }
        is MarkdownLinkIcon.Row -> error("Handled above")
      }
    }

  val painter by painterProvider.getPainter()
  JewelIcon(painter = painter, contentDescription = contentDescription, modifier = modifier)
}

/** Resolves the IDE [Icon] for a file with the given [fileName] (or path) without performing disk I/O. */
fun resolveFileIconByName(fileName: String, includeUnknown: Boolean = true): Icon? {
  val name = fileName.substringAfterLast('/').substringAfterLast('\\')
  if (name.isEmpty()) return null
  val fileType = FileTypeRegistry.getInstance().getFileTypeByFileName(name)
  if (fileType !== UnknownFileType.INSTANCE && fileType !is PlainTextLikeFileType) {
    return fileType.icon
  }
  val lightFile = LightVirtualFile(name, PlainTextFileType.INSTANCE, "")
  val computed =
    if (ApplicationManager.getApplication() != null) {
      ReadAction.compute<Icon, Exception> { IconUtil.computeFileIcon(lightFile, 0, null) }
    } else {
      IconUtil.computeFileIcon(lightFile, 0, null)
    }
  if (computed != PlainTextFileType.INSTANCE.icon) {
    return computed
  }
  return fileType.takeIf { includeUnknown || it !== UnknownFileType.INSTANCE }?.icon
}

/** Converts a Swing [Icon] (including a [RowIcon] or [RetrievableIcon]) into a [MarkdownLinkIcon] if possible. */
@Suppress("UnstableApiUsage")
fun Icon.toMarkdownLinkIconOrNull(fallbackIconClass: Class<*>): MarkdownLinkIcon? = toMarkdownLinkIconOrNull(fallbackIconClass, depth = 0)

@Suppress("UnstableApiUsage")
private fun Icon.toMarkdownLinkIconOrNull(fallbackIconClass: Class<*>, depth: Int): MarkdownLinkIcon? {
  if (depth >= MAX_ICON_RETRIEVE_DEPTH) return null
  if (ApplicationManager.getApplication()?.isUnitTestMode != false) return null
  if (this is RetrievableIcon) {
    val retrieved = ReadAction.compute<Icon?, Exception> { retrieveIcon() }
    if (retrieved != null && retrieved !== this) {
      return retrieved.toMarkdownLinkIconOrNull(fallbackIconClass, depth + 1)
    }
  }
  if (this is RowIcon) {
    val subIcons =
      (0..<iconCount)
        .mapNotNull { index -> getIcon(index)?.toMarkdownLinkIconOrNull(fallbackIconClass, depth + 1) }
        .flatMap { if (it is MarkdownLinkIcon.Row) it.icons else listOf(it) }
    return when (subIcons.size) {
      0 -> null
      1 -> subIcons.single()
      else -> MarkdownLinkIcon.Row(subIcons)
    }
  }
  return toKeyedLinkIconOrNull(fallbackIconClass)
}

/** Attempts to convert this Swing [Icon] into a [MarkdownLinkIcon.Keyed]. */
@Suppress("UnstableApiUsage")
fun Icon.toKeyedLinkIconOrNull(fallbackIconClass: Class<*>): MarkdownLinkIcon.Keyed? {
  if (ApplicationManager.getApplication()?.isUnitTestMode != false) return null
  val iconPathProvider = asIconPathProviderOrNull() ?: return null
  val iconKey = IntelliJIconKey.fromPlatformIcon(iconPathProvider)
  val classLoader = (iconPathProvider as? CachedImageIcon)?.findClassLoaderOrNull() ?: fallbackIconClass.classLoader
  return MarkdownLinkIcon.Keyed(iconKey, classLoader)
}

@Suppress("UnstableApiUsage")
private fun CachedImageIcon.findClassLoaderOrNull(): ClassLoader? {
  @Suppress("UNNECESSARY_SAFE_CALL")
  return originalLoader?.getCoords()?.second ?: findClassLoaderFromPluginListOrNull()
}

@Suppress("UnstableApiUsage")
private fun CachedImageIcon.findClassLoaderFromPluginListOrNull(): ClassLoader? {
  val plugins =
    try {
      PluginManager.getPlugins()
    } catch (e: Exception) {
      if (e is CancellationException || e is ControlFlowException) throw e
      return null
    }
  val pluginSource = plugins.firstOrNull {
    @Suppress("UNNECESSARY_SAFE_CALL")
    originalLoader?.isMyClassLoader(it.classLoader) == true
  }
  return pluginSource?.classLoader
}

private fun Icon?.hasResourceIconPath(): Boolean = this is IconPathProvider && originalPath != null

internal fun Icon.asIconPathProviderOrNull(): Icon? {
  if (hasResourceIconPath()) return this

  val retrievedIcon =
    if (this is RetrievableIcon) {
      if (ApplicationManager.getApplication() != null) {
        ReadAction.compute<Icon?, Exception> { this.retrieveIcon() }
      } else {
        this.retrieveIcon()
      }
    } else {
      this
    }

  if (retrievedIcon.hasResourceIconPath()) return retrievedIcon

  val subIcons =
    if (retrievedIcon !is CompositeIcon) {
      emptyList()
    } else {
      (0..<retrievedIcon.iconCount).map { index -> retrievedIcon.getIcon(index) }
    }

  val subSubIcons = subIcons.flatMap { subIcon ->
    if (subIcon !is CompositeIcon) emptyList() else (0..<subIcon.iconCount).map { index -> subIcon.getIcon(index) }
  }

  for (nextIcon in listOf(retrievedIcon) + subIcons + subSubIcons) {
    if (nextIcon.hasResourceIconPath()) return nextIcon
    if (nextIcon is DeferredIcon) {
      val baseIcon = nextIcon.baseIcon
      if (baseIcon.hasResourceIconPath()) return baseIcon
    }
    if (nextIcon is RetrievableIcon) {
      val resolved = retrieveIconDeep(nextIcon)
      if (resolved != null) return resolved
    }
  }
  return null
}

private const val MAX_ICON_RETRIEVE_DEPTH = 8

private fun retrieveIconDeep(retrievable: RetrievableIcon, depth: Int = 0): Icon? {
  if (depth >= MAX_ICON_RETRIEVE_DEPTH) return null
  val retrieved =
    if (ApplicationManager.getApplication() != null) {
      ReadAction.compute<Icon?, Exception> { retrievable.retrieveIcon() }
    } else {
      retrievable.retrieveIcon()
    }
  if (retrieved == null || retrieved === retrievable) return null
  if (retrieved.hasResourceIconPath()) return retrieved
  if (retrieved is IconWrapperWithToolTipComposite) return retrieveIconDeep(retrieved, depth + 1)
  return null
}
