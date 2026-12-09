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

import com.android.tools.componenttree.treetable.TreeTableModelImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.util.SlowOperations
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.Icon

private val LOG = Logger.getInstance(PaintSnapshot::class.java)

/**
 * A snapshot of the data the component tree shows, so the tree can be painted without taking the read lock.
 *
 * The platform does not allow the read lock during paint ("Read/Write lock is disallowed during paint"), but node types and badge columns
 * may need PSI to compute what they show. A tree built with [ComponentTreeBuilder.withLockFreePainting] gets a snapshot, and the builder
 * wraps all node types, and all badge columns with [BadgeItem.requiresReadLock]. The wrappers compute the structure, the tree column
 * values, and the badge values for all nodes in a single read action, and the methods used while painting only read the snapshot.
 *
 * The snapshot is refreshed on the EDT:
 * - when the tree root is set, or when [ComponentTreeModel.hierarchyChanged] or [ComponentTreeModel.columnDataChanged] is called
 * - when a painted node is missing from the snapshot (once per node until the next refresh caused by a model change)
 * - when the modification count of the [ModificationTracker] has changed since the snapshot was computed
 *
 * Drag and drop and the actions of the badge columns are delegated directly, since they don't run during paint.
 *
 * The snapshot compares nodes with `equals`, so node types should return equal nodes for the same data, e.g. from [NodeType.childrenOf].
 * Otherwise every refresh looks like a structure change, and the tree loses the selection of such nodes. Nodes returned by
 * [NodeType.childrenOf] must also be distinct and each node may have only one parent in the tree. Likewise, [ViewNodeType.iconOf],
 * [BadgeItem.getIcon], and [BadgeItem.getHoverIcon] should return stable/cached [Icon] instances (since icons compare by identity), or
 * every refresh will be treated as a change.
 *
 * Some things are still called during paint, and must not take the read lock:
 * - the [ModificationTracker], which is read for every painted cell
 * - [NodeType.parentOf] of a node that is missing from the snapshot, used to find the path of the node
 * - the renderers of node types that are not a [ViewNodeType]
 * - columns without [BadgeItem.requiresReadLock]
 *
 * A wrapped badge column is painted with its own renderer, and gets the width of the delegate. It gets the empty icon of the delegate if
 * the delegate is an [IconColumn].
 */
internal class PaintSnapshot(
  parentDisposable: Disposable,
  /** Changes when the data shown in the tree may have changed. Read for every painted cell, so it must be cheap. */
  private val modificationTracker: ModificationTracker,
) : Disposable {
  /** The tree using this snapshot, set by [ComponentTreeBuilder.build]. Read from the threads that paint or search the tree. */
  @Volatile private var tree: Tree? = null
  private val nodeTypes = mutableMapOf<Class<*>, SnapshotNodeSupport<*>>()
  private val badges = mutableListOf<SnapshotBadgeColumn>()

  @Volatile private var data = Data(emptyMap(), modificationCount = Long.MIN_VALUE)

  /**
   * The nodes of the snapshots computed since the tree was last notified of a structure change.
   *
   * The tree is notified of a structure change after the snapshot is refreshed. Until then the tree may paint nodes that were removed, and
   * they are painted from this data. There may be several refreshes before the tree is notified.
   */
  @Volatile private var previousNodes: Map<Any, NodeData> = emptyMap()
  private val refreshRequested = AtomicBoolean(false)
  private val requestedMisses: MutableSet<Any> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

  /** True if a painted node was missing from the snapshot since the last refresh. */
  private val missSinceRefresh = AtomicBoolean(false)

  /** Nodes that already failed to compute, so a node that keeps failing is only reported once. */
  private val reportedFailures: MutableSet<Any> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
  @Volatile private var isDisposed = false
  private val publishLock = Any()

  init {
    Disposer.register(parentDisposable, this)
  }

  override fun dispose() {
    // The parent may be disposed on a background thread while a refresh publishes on the EDT:
    synchronized(publishLock) {
      isDisposed = true
      // Release the nodes:
      data = Data(emptyMap(), modificationCount = Long.MIN_VALUE)
      previousNodes = emptyMap()
    }
    requestedMisses.clear()
    reportedFailures.clear()
  }

  /** Requests a refresh of the snapshot later on the EDT. Can be called while painting. Multiple requests are merged. */
  private fun requestRefresh() {
    val tree = tree ?: return
    if (isDisposed || !refreshRequested.compareAndSet(false, true)) {
      return
    }
    tree.invokeLater(
      Runnable {
        refreshRequested.set(false)
        // Skip the refresh if the snapshot was refreshed since the request, e.g. by a model change:
        if (isDisposed || (modificationTracker.modificationCount == data.modificationCount && !missSinceRefresh.get())) {
          return@Runnable
        }
        val oldData = data
        val newData =
          try {
            compute()
          } catch (exception: Exception) {
            // Allow the missing nodes to request another refresh:
            requestedMisses.clear()
            if (exception is ControlFlowException || exception is CancellationException) {
              // The refresh was cancelled. If no visible rows are in the snapshot yet, no paint will trigger another refresh:
              if (tree.model.treeRoot != null && !hasVisibleRows(tree)) {
                requestRefresh()
              }
              return@Runnable
            }
            throw exception
          }
        publish(newData)
        when {
          isTreeUpdatePending || tree.model.hasPendingTreeChange -> tree.model.fireTreeChangeFromSnapshot()
          oldData.nodes != newData.nodes -> tree.model.fireColumnDataChangeFromSnapshot()
        }
      }
    )
  }

  /** Recomputes the snapshot now. Must be called on the EDT. Returns [isTreeUpdatePending]. */
  fun refresh(): Boolean {
    ApplicationManager.getApplication().assertIsDispatchThread()
    if (isDisposed) {
      return false
    }
    requestedMisses.clear()
    val newData =
      try {
        compute()
      } catch (exception: Exception) {
        if (exception is ControlFlowException || exception is CancellationException) {
          missSinceRefresh.set(true)
          requestRefresh()
          return isTreeUpdatePending
        }
        throw exception
      }
    publish(newData)
    return isTreeUpdatePending
  }

  /** True if a refresh failed or missed a painted node and is waiting to be retried. */
  val isRefreshPending: Boolean
    get() = missSinceRefresh.get()

  /**
   * True if the tree must be notified of a change from its root, because the structure or the values shown in the tree column changed since
   * the tree was last notified. A tree change also recomputes the sizes of the rows.
   */
  @Volatile
  var isTreeUpdatePending = false
    private set

  private fun publish(newData: Data) {
    synchronized(publishLock) {
      if (isDisposed) {
        return
      }
      val oldData = data
      // Keep the nodes the tree may still show until it is notified:
      previousNodes = (previousNodes + oldData.nodes) - newData.nodes.keys
      data = newData
      missSinceRefresh.set(false)
      if (oldData.requiresTreeUpdate(newData)) {
        isTreeUpdatePending = true
      }
    }
  }

  /** Called when the tree was notified of a structure change, so it no longer shows nodes of older snapshots. Called on the EDT. */
  fun treeUpdated() {
    isTreeUpdatePending = false
    previousNodes = emptyMap()
  }

  /** Connects this snapshot to the [model] of the tree that uses it. */
  fun attach(model: TreeTableModelImpl, invokeLater: (Runnable) -> Unit, isRootVisible: Boolean = true) {
    tree = Tree(model, invokeLater, isRootVisible)
  }

  private fun hasVisibleRows(tree: Tree): Boolean = if (tree.isRootVisible) data.nodes.isNotEmpty() else data.nodes.size > 1

  fun <T : Any> wrap(nodeType: NodeType<T>): NodeType<T> {
    val support = SnapshotNodeSupport(nodeType, this)
    nodeTypes[nodeType.clazz] = support
    return if (nodeType is ViewNodeType<T>) SnapshotViewNodeType(nodeType, support) else SnapshotNodeType(support)
  }

  fun wrap(column: ColumnInfo): ColumnInfo =
    if (column is BadgeItem && column.requiresReadLock) SnapshotBadgeColumn(column, badges.size, this).also { badges.add(it) } else column

  /** Returns true if [node] is in the current snapshot (excluding [previousNodes]) without triggering a refresh. */
  operator fun contains(node: Any): Boolean = !isDisposed && node in data.nodes

  /**
   * Returns the snapshot data for [node], or null if [node] is not in the snapshot.
   *
   * A painted node that is missing from the snapshot requests a refresh. Use [recordMiss] = false for other lookups, e.g. the parent of a
   * node that was removed.
   */
  fun nodeData(node: Any, recordMiss: Boolean = true): NodeData? {
    if (isDisposed) {
      return null
    }
    val current = data
    if (modificationTracker.modificationCount != current.modificationCount || (recordMiss && missSinceRefresh.get())) {
      requestRefresh()
    }
    val nodeData = current.nodes[node] ?: previousNodes[node]
    if (nodeData == null && recordMiss && requestedMisses.add(node)) {
      missSinceRefresh.set(true)
      requestRefresh()
    }
    return nodeData
  }

  private fun compute(): Data {
    // Read the modification count first: a change while computing must cause another refresh.
    val count = modificationTracker.modificationCount
    val root = tree?.model?.treeRoot ?: return Data(emptyMap(), count)
    // The node types may do slow operations like reading PSI. This was done during paint before the snapshot was introduced:
    val nodes = SlowOperations.knownIssue("b/322464063").use { runReadAction { computeNodes(root) } }
    return Data(nodes, count)
  }

  private fun computeNodes(root: Any): Map<Any, NodeData> {
    val nodes = LinkedHashMap<Any, NodeData>()
    val stack = ArrayDeque<Pair<Any, Any?>>().apply { add(root to null) }
    while (stack.isNotEmpty()) {
      val (node, parent) = stack.removeLast()
      if (nodes.containsKey(node)) continue
      val support = supportOf(node) ?: continue
      // A node type that fails for one node should not break the rest of the tree, as when the cells were computed during paint:
      val children = computeSafely(node, fallback = emptyList()) { support.computeChildren(node) }
      // Compute each value separately, so a failing value does not hide the others:
      val searchString = computeSafely(node, fallback = "") { support.computeSearchString(node) }
      val viewData = computeSafely(node, fallback = null) { support.computeViewData(node) }
      val badgeData = badges.map { badge -> computeSafely(node, fallback = BadgeData(null, null, null, false)) { badge.compute(node) } }
      nodes[node] = NodeData(parent, children, searchString, viewData, badgeData)
      children.asReversed().forEach { stack.add(it to node) }
    }
    return nodes
  }

  private inline fun <R> computeSafely(node: Any, fallback: R, compute: () -> R): R =
    try {
      compute()
    } catch (exception: Exception) {
      if (exception is ControlFlowException || exception is CancellationException) throw exception
      if (reportedFailures.add(node)) {
        LOG.warn("Failed to compute the component tree data of $node", exception)
      } else {
        LOG.debug("Failed to compute the component tree data of $node", exception)
      }
      fallback
    }

  private fun supportOf(node: Any): SnapshotNodeSupport<*>? = nodeTypes.entries.firstOrNull { it.key.isInstance(node) }?.value

  /** The tree that uses a snapshot: its [model], the [invokeLater] implementation, and whether its root is visible. */
  private class Tree(val model: TreeTableModelImpl, val invokeLater: (Runnable) -> Unit, val isRootVisible: Boolean)

  /**
   * The immutable data of a snapshot.
   *
   * @property nodes the data of each node in the tree, keyed by the node
   * @property modificationCount the modification count read before the data was computed
   */
  private class Data(val nodes: Map<Any, NodeData>, val modificationCount: Long) {
    /** Returns true if [other] has different nodes, or if a node has a different parent, children or tree column values. */
    fun requiresTreeUpdate(other: Data): Boolean =
      nodes.keys != other.nodes.keys ||
        nodes.any { (node, nodeData) ->
          val otherData = other.nodes[node]
          otherData == null ||
            otherData.parent != nodeData.parent ||
            otherData.children != nodeData.children ||
            otherData.viewData != nodeData.viewData
        }
  }

  /**
   * The data of a node in a snapshot.
   *
   * @property parent the parent of the node in the tree, or null for the root
   * @property children the children of the node, from [NodeType.childrenOf]
   * @property searchString the speed search string of the node, from [NodeType.toSearchString]
   * @property viewData the values shown in the tree column, or null if the node type is not a [ViewNodeType]
   * @property badges the values of each wrapped badge column, in the order the columns were added
   */
  data class NodeData(
    val parent: Any?,
    val children: List<Any>,
    val searchString: String,
    val viewData: ViewData?,
    val badges: List<BadgeData>,
  )

  /**
   * The values a [ViewNodeType] shows in the tree column for a node.
   *
   * Each property holds the result of the [ViewNodeType] method with the same name.
   */
  data class ViewData(
    val tagName: String,
    val id: String?,
    val textValue: String?,
    val icon: Icon?,
    val isEnabled: Boolean,
    val isDeEmphasized: Boolean,
  )

  /**
   * The values a [BadgeItem] shows for a node.
   *
   * @property icon the result of [BadgeItem.getIcon]
   * @property hoverIcon the result of [BadgeItem.getHoverIcon]
   * @property tooltip the result of [BadgeItem.getTooltipText]
   * @property isActionEnabled the result of [BadgeItem.isActionEnabled]
   */
  data class BadgeData(val icon: Icon?, val hoverIcon: Icon?, val tooltip: String?, val isActionEnabled: Boolean)
}
