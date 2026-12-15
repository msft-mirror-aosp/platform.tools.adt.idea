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
package com.android.tools.componenttree.api

import com.android.tools.componenttree.api.PaintSnapshot.BadgeData
import com.android.tools.componenttree.api.PaintSnapshot.NodeData
import com.android.tools.componenttree.api.PaintSnapshot.ViewData
import com.android.tools.componenttree.treetable.BadgeRenderer
import com.intellij.util.ui.EmptyIcon
import java.awt.Image
import java.awt.datatransfer.Transferable
import javax.swing.Icon

/** Computes the snapshot values of a node type, and reads them back. */
internal class SnapshotNodeSupport<T : Any>(val delegate: NodeType<T>, private val snapshot: PaintSnapshot) {

  /** The snapshot data of [node], or null if [node] is not in the snapshot. */
  fun nodeData(node: T, recordMiss: Boolean = true): NodeData? = snapshot.nodeData(node, recordMiss)

  fun computeChildren(node: Any): List<Any> = delegate.childrenOf(cast(node)).filterNotNull()

  fun computeSearchString(node: Any): String = delegate.toSearchString(cast(node))

  fun computeViewData(node: Any): ViewData? {
    val viewType = delegate as? ViewNodeType<T> ?: return null
    val item = cast(node)
    return ViewData(
      tagName = viewType.tagNameOf(item),
      id = viewType.idOf(item),
      textValue = viewType.textValueOf(item),
      icon = viewType.iconOf(item),
      isEnabled = viewType.isEnabled(item),
      isDeEmphasized = viewType.isDeEmphasized(item),
    )
  }

  private fun cast(node: Any): T = delegate.clazz.cast(node)
}

/**
 * A [NodeType] that reads the structure and the search string from a [PaintSnapshot].
 *
 * A node that is missing from the snapshot gets its parent from the delegate, which is used to find the path of a selected node, and no
 * children until the snapshot is refreshed.
 *
 * Members that are not overridden are forwarded to the delegate. A member that is called during paint must be overridden here to read the
 * snapshot, see the list in [PaintSnapshot].
 */
internal open class SnapshotNodeType<T : Any>(private val support: SnapshotNodeSupport<T>) : NodeType<T> by support.delegate {
  override fun parentOf(node: T): Any? {
    // The parent of a removed node is requested when the selection is restored, so don't request a refresh for it:
    val nodeData = support.nodeData(node, recordMiss = false)
    return if (nodeData != null) nodeData.parent else support.delegate.parentOf(node)
  }

  override fun childrenOf(node: T): List<*> = support.nodeData(node)?.children ?: emptyList<Any>()

  override fun toSearchString(node: T): String = support.nodeData(node)?.searchString ?: ""
}

/**
 * A [ViewNodeType] that reads the values shown in the tree from a [PaintSnapshot].
 *
 * A node that is missing from the snapshot is shown without a tag name, id, text or icon until the snapshot is refreshed. Custom
 * [ViewNodeType.createRenderer] implementations are not delegated because the renderer must read from this snapshot.
 */
internal class SnapshotViewNodeType<T : Any>(private val delegate: ViewNodeType<T>, private val support: SnapshotNodeSupport<T>) :
  ViewNodeType<T>() {
  private val structure = SnapshotNodeType(support)

  private fun viewData(node: T): ViewData? = support.nodeData(node)?.viewData

  override val clazz: Class<T>
    get() = delegate.clazz

  override fun tagNameOf(node: T): String = viewData(node)?.tagName ?: ""

  override fun idOf(node: T): String? = viewData(node)?.id

  override fun textValueOf(node: T): String? = viewData(node)?.textValue

  override fun iconOf(node: T): Icon? = viewData(node)?.icon

  override fun isEnabled(node: T): Boolean = viewData(node)?.isEnabled ?: true

  override fun isDeEmphasized(node: T): Boolean = viewData(node)?.isDeEmphasized ?: false

  override fun parentOf(node: T): Any? = structure.parentOf(node)

  override fun childrenOf(node: T): List<*> = structure.childrenOf(node)

  override fun toSearchString(node: T): String = structure.toSearchString(node)

  override val leftMargin: Int
    get() = delegate.leftMargin

  override fun canInsert(node: T, data: Transferable): Boolean = delegate.canInsert(node, data)

  override fun insert(node: T, data: Transferable, before: Any?, isMove: Boolean, draggedFromTree: List<Any>): Boolean =
    delegate.insert(node, data, before, isMove, draggedFromTree)

  override fun delete(node: T) = delegate.delete(node)

  override fun createTransferable(node: T): Transferable? = delegate.createTransferable(node)

  override fun createDragImage(node: T): Image? = delegate.createDragImage(node)
}

/**
 * A [BadgeItem] that reads the icons and the tooltip of [delegate] from a [PaintSnapshot].
 *
 * The actions and popups are delegated, since they run on a user action and not while painting. Members that are not overridden are
 * forwarded to the delegate, so a member that is called during paint must be overridden here to read the snapshot.
 */
internal class SnapshotBadgeColumn(
  private val delegate: BadgeItem,
  private val index: Int,
  private val snapshot: PaintSnapshot,
) : BadgeItem by delegate {
  private val emptyIcon: Icon = (delegate as? IconColumn)?.emptyIcon ?: EmptyIcon.ICON_16

  override var renderer: BadgeRenderer? = null
    private set

  init {
    updateRenderer()
  }

  fun compute(node: Any): BadgeData =
    BadgeData(
      icon = delegate.getIcon(node),
      hoverIcon = delegate.getHoverIcon(node),
      tooltip = delegate.getTooltipText(node),
      isActionEnabled = delegate.isActionEnabled(node),
    )

  private fun badgeData(item: Any): BadgeData? = snapshot.nodeData(item)?.badges?.getOrNull(index)

  override fun getIcon(item: Any): Icon? = badgeData(item)?.icon

  override fun getHoverIcon(item: Any): Icon? = badgeData(item)?.hoverIcon

  override fun getTooltipText(item: Any): String? = badgeData(item)?.tooltip

  override fun isActionEnabled(item: Any): Boolean = badgeData(item)?.isActionEnabled ?: false

  override fun updateUI() {
    delegate.updateUI()
    updateRenderer()
  }

  private fun updateRenderer() {
    // Paint with this badge, so the values are read from the snapshot:
    renderer = BadgeRenderer(this, emptyIcon)
  }
}
