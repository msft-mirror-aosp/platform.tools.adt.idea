/*
 * Copyright (C) 2021 The Android Open Source Project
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
package com.android.tools.componenttree.treetable

import com.android.tools.componenttree.api.ColumnInfo
import com.android.tools.componenttree.api.ComponentTreeModel
import com.android.tools.componenttree.api.NodeType
import com.android.tools.componenttree.api.PaintSnapshot
import com.intellij.ui.tree.BaseTreeModel
import com.intellij.ui.treeStructure.treetable.TreeTableModel
import com.intellij.util.containers.ContainerUtil
import java.awt.Image
import java.awt.datatransfer.Transferable
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.event.TreeModelEvent
import javax.swing.event.TreeModelListener
import javax.swing.tree.TreeCellRenderer
import javax.swing.tree.TreePath

/** Type safe access to generic accessor */
private fun <T> NodeType<T>.parentOf(item: Any): Any? {
  return parentOf(clazz.cast(item))
}

/** Type safe access to generic accessor */
private fun <T> NodeType<T>.childrenOf(item: Any): List<*> {
  return childrenOf(clazz.cast(item))
}

/** Type safe access to generic accessor */
private fun <T> NodeType<T>.toSearchString(item: Any): String {
  return toSearchString(clazz.cast(item))
}

/** Type safe access to generic accessor */
private fun <T> NodeType<T>.canInsert(item: Any, data: Transferable): Boolean {
  return canInsert(clazz.cast(item), data)
}

/** Type safe access to generic accessor */
private fun <T> NodeType<T>.insert(item: Any, data: Transferable, before: Any?, isMove: Boolean, draggedFromTree: List<Any>): Boolean {
  return insert(clazz.cast(item), data, before, isMove, draggedFromTree)
}

/** Type safe access to generic accessor */
private fun <T> NodeType<T>.delete(item: Any) {
  return delete(clazz.cast(item))
}

/** Type safe access to generic accessor */
private fun <T> NodeType<T>.createTransferable(item: Any): Transferable? {
  return createTransferable(clazz.cast(item))
}

/** Type safe access to generic accessor */
private fun <T> NodeType<T>.createDragImage(item: Any): Image? {
  return createDragImage(clazz.cast(item))
}

/** Implementation of the tree model specified in the [com.android.tools.componenttree.api.ComponentTreeBuilder]. */
class TreeTableModelImpl
internal constructor(
  val columns: List<ColumnInfo>,
  private val nodeTypeLookupMap: Map<Class<*>, NodeType<*>>,
  private val invokeLater: (Runnable) -> Unit,
  private val paintSnapshot: PaintSnapshot?,
) : ComponentTreeModel, TreeTableModel, BaseTreeModel<Any>() {

  constructor(
    columns: List<ColumnInfo>,
    nodeTypeLookupMap: Map<Class<*>, NodeType<*>>,
    invokeLater: (Runnable) -> Unit,
  ) : this(columns, nodeTypeLookupMap, invokeLater, null)

  private val rendererCache: MutableMap<Class<*>, TreeCellRenderer> = mutableMapOf()
  private val modelListeners: MutableList<TreeModelListener> = ContainerUtil.createConcurrentList()
  // EDT-only pending tree-change state, recorded before snapshot.refresh() and flushed once the snapshot is up to date:
  private var pendingRootChanged = false
  private val pendingToExpand = LinkedHashSet<Any?>()
  private var isTreeChangePending = false
  private val rootVersion = AtomicLong(0)

  // region ComponentTreeModel implementation
  @Volatile private var _treeRoot: Any? = null

  override var treeRoot: Any?
    get() = _treeRoot
    set(value) {
      val oldRoot = _treeRoot
      _treeRoot = value
      val rootChanged = value != oldRoot
      if (rootChanged) {
        rootVersion.incrementAndGet()
      }
      hierarchyChanged(value, rootChanged, emptyList())
    }

  override fun hierarchyChanged(changedNode: Any?, toExpand: List<Any?>) {
    hierarchyChanged(changedNode, false, toExpand)
  }

  private fun hierarchyChanged(changedNode: Any?, rootChanged: Boolean, toExpand: List<Any?>) {
    val snapshot = paintSnapshot
    if (snapshot == null) {
      invokeLater.invoke(Runnable { fireTreeChange(changedNode, rootChanged, toExpand) })
      return
    }
    val version = rootVersion.get()
    // On the EDT, refresh the snapshot inline so subsequent paints see the updated snapshot before the queued runnable runs.
    // Off-EDT callers refresh on the queued EDT runnable instead.
    val refreshedNow = SwingUtilities.isEventDispatchThread()
    if (refreshedNow) {
      recordPendingTreeChange(rootChanged, toExpand)
      snapshot.refresh()
    }
    invokeLater.invoke(
      Runnable {
        if (rootVersion.get() != version) {
          return@Runnable
        }
        if (!refreshedNow) {
          recordPendingTreeChange(rootChanged, toExpand)
          snapshot.refresh()
        }
        flushPendingTreeChange(changedNode)
      }
    )
  }

  override fun columnDataChanged() {
    if (paintSnapshot == null) {
      fireColumnDataChanged()
    } else if (SwingUtilities.isEventDispatchThread()) {
      refreshSnapshotAndFireColumnDataChanged()
    } else {
      invokeLater.invoke(Runnable { refreshSnapshotAndFireColumnDataChanged() })
    }
  }

  private fun refreshSnapshotAndFireColumnDataChanged() {
    val snapshot = paintSnapshot
    if (snapshot != null && (snapshot.refresh() || hasPendingTreeChange) && !snapshot.isRefreshPending) {
      // The structure changed as well:
      invokeLater.invoke(Runnable { fireTreeChangeFromSnapshot() })
    }
    fireColumnDataChanged()
  }

  internal val hasPendingTreeChange: Boolean
    get() = pendingRootChanged || pendingToExpand.isNotEmpty() || isTreeChangePending

  private fun recordPendingTreeChange(rootChanged: Boolean, toExpand: List<Any?>) {
    if (rootChanged) {
      pendingRootChanged = true
      pendingToExpand.clear()
    }
    pendingToExpand.addAll(toExpand)
    isTreeChangePending = true
  }

  /** Flushes any pending tree change once [paintSnapshot] is no longer waiting on a retry. Must be called on the EDT. */
  private fun flushPendingTreeChange(changedNode: Any?) {
    val snapshot = paintSnapshot ?: return
    if (snapshot.isRefreshPending || (!snapshot.isTreeUpdatePending && !hasPendingTreeChange)) {
      return
    }
    val rootChanged = pendingRootChanged
    val toExpand = pendingToExpand.filter { it != null && it in snapshot }
    pendingRootChanged = false
    pendingToExpand.clear()
    isTreeChangePending = false
    // The whole snapshot was refreshed, so a change outside of changedNode must be sent from the root:
    val node = if (snapshot.isTreeUpdatePending || changedNode == null || changedNode !in snapshot) treeRoot else changedNode
    fireTreeChange(node, rootChanged, toExpand)
  }

  /** Notifies the tree that the [paintSnapshot] was refreshed with a changed structure. */
  internal fun fireTreeChangeFromSnapshot() = flushPendingTreeChange(treeRoot)

  /** Notifies the tree that the [paintSnapshot] was refreshed with changed values. */
  internal fun fireColumnDataChangeFromSnapshot() = fireColumnDataChanged()

  // endregion

  // region TreeTableModel implementation
  override fun getRoot() = treeRoot

  override fun getChildren(parent: Any): List<*> = children(parent)

  override fun valueForPathChanged(path: TreePath?, newValue: Any?) {}

  override fun addTreeModelListener(listener: TreeModelListener) {
    super.addTreeModelListener(listener)
    modelListeners.add(listener)
  }

  override fun removeTreeModelListener(listener: TreeModelListener) {
    modelListeners.remove(listener)
  }

  override fun getColumnCount(): Int = 1 + columns.size

  override fun getColumnName(column: Int): String =
    when (column) {
      0 -> "Tree"
      else -> columns[column - 1].name
    }

  override fun getColumnClass(column: Int): Class<*> =
    when (column) {
      0 -> com.intellij.ui.treeStructure.treetable.TreeTableModel::class.java
      else -> columns[column - 1].javaClass
    }

  override fun getValueAt(node: Any?, column: Int): Any? = node

  override fun isCellEditable(node: Any?, column: Int): Boolean = false

  override fun setValueAt(aValue: Any?, node: Any?, column: Int) {}

  override fun setTree(tree: JTree?) {}

  // endregion

  /** Find the parent node of the given [node] using the relevant [NodeType]. */
  fun parent(node: Any): Any? {
    return typeOf(node).parentOf(node)
  }

  /** Find the children of the given [node] using the relevant [NodeType]. */
  fun children(node: Any): List<*> {
    return typeOf(node).childrenOf(node)
  }

  /** Produce a sequence of all nodes in the model. */
  val allNodes: Sequence<*>
    get() = treeRoot?.flatten() ?: emptySequence<Nothing>()

  private fun Any.flatten(): Sequence<*> = children(this).asSequence().filterNotNull().flatMap { it.flatten() }.plus(this)

  /** Return true if this [node] can accept [data] being inserted into [node]. */
  fun canInsert(node: Any?, data: Transferable): Boolean {
    return node?.let { typeOf(it).canInsert(it, data) } ?: false
  }

  /** Insert [data] into [node] either before [before] or at the end if [before] is null. */
  fun insert(node: Any?, data: Transferable, before: Any? = null, isMove: Boolean, draggedFromTree: List<Any>): Boolean {
    return node?.let { typeOf(it).insert(it, data, before, isMove, draggedFromTree) } ?: false
  }

  /** Delete this [node] after a successful DnD move operation. */
  fun delete(node: Any?) {
    node?.let { typeOf(it).delete(it) }
  }

  /** Create a [Transferable] for [node]. */
  fun createTransferable(node: Any?): Transferable? {
    return node?.let { typeOf(it).createTransferable(it) }
  }

  /** Create a drag [Image] for [node]. */
  fun createDragImage(node: Any?): Image? {
    return node?.let { typeOf(it).createDragImage(it) }
  }

  /** Compute a search string (for SpeedSearch) using the relevant [NodeType] for the specified tree [node]. */
  fun toSearchString(node: Any?): String {
    return node?.let { typeOf(node).toSearchString(node) } ?: ""
  }

  /** Find the [TreeCellRenderer] using the relevant [NodeType] for the specified [node]. */
  fun rendererOf(node: Any): TreeCellRenderer {
    val type = typeOf(node)
    return rendererCache.getOrPut(type.clazz) { type.createRenderer() }
  }

  /** Clear the renderer cache. */
  fun clearRendererCache() {
    rendererCache.clear()
  }

  /** Lookup the [NodeType] of a specified [node]. */
  private fun typeOf(node: Any): NodeType<*> {
    val entry =
      nodeTypeLookupMap.entries.firstOrNull { (clazz, _) -> clazz.isInstance(node) }
        ?: throw RuntimeException("Please add a NodeType for ${node::class.java.name}")
    return entry.value
  }

  /**
   * Compute the depth of the specified [node]
   *
   * Do not use Tree.getPathForRow(row) since it may return null on first draw.
   */
  fun computeDepth(node: Any): Int = generateSequence(node) { parent(it) }.count()

  private fun fireTreeChange(changedNode: Any?, rootChanged: Boolean, toExpand: List<Any?>) {
    val event = TreeTableModelEvent(this, toPath(changedNode), rootChanged, toExpand.mapNotNull { toPath(it) })
    modelListeners.forEach { (it as? TreeTableModelImplListener)?.treeChanged(event) }
    paintSnapshot?.treeUpdated()
  }

  private fun toPath(node: Any?): TreePath? = node?.let {
    TreePath(generateSequence(node) { parent(it) }.toList().asReversed().toTypedArray())
  }

  private fun fireColumnDataChanged() = modelListeners.forEach { (it as? TreeTableModelImplListener)?.columnDataChanged() }

  fun fireTreeStructureChange(newRoot: Any?) {
    val path = newRoot?.let { TreePath(newRoot) }
    val event = TreeModelEvent(this, path)
    modelListeners.forEach { it.treeStructureChanged(event) }
  }
}
