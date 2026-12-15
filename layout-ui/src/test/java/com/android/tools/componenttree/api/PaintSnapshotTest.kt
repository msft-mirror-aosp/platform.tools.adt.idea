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

import com.android.SdkConstants.FQCN_BUTTON
import com.android.SdkConstants.FQCN_LINEAR_LAYOUT
import com.android.SdkConstants.FQCN_TEXT_VIEW
import com.android.tools.adtui.swing.laf.HeadlessTableUI
import com.android.tools.adtui.swing.laf.HeadlessTreeUI
import com.android.tools.componenttree.treetable.BadgeRenderer
import com.android.tools.componenttree.treetable.TreeTableImpl
import com.android.tools.componenttree.treetable.TreeTableModelImplAdapter
import com.android.tools.componenttree.treetable.ViewTreeCellRenderer.ColoredViewRenderer
import com.android.tools.componenttree.util.Item
import com.android.tools.componenttree.util.ItemNodeType
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.UIUtil
import icons.StudioIcons
import java.awt.Image
import java.awt.datatransfer.Transferable
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import javax.swing.Icon
import javax.swing.JTable
import javax.swing.event.TreeModelEvent
import javax.swing.event.TreeModelListener
import javax.swing.table.TableCellRenderer
import org.junit.Assert.assertThrows
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

@RunsInEdt
class PaintSnapshotTest {
  companion object {
    @JvmField @ClassRule val rule = ApplicationRule()
  }

  private val disposableRule = DisposableRule()

  @get:Rule val chain = RuleChain.outerRule(EdtRule()).around(disposableRule)!!

  private val nodeType = CountingNodeType()
  private val badge = CountingBadge()
  private val modificationTracker = SimpleModificationTracker()
  private val root = Item(FQCN_LINEAR_LAYOUT, "root")
  private val text = Item(FQCN_TEXT_VIEW, "text", "Hello")
  private val button = Item(FQCN_BUTTON, "button")

  init {
    root.add(text, button)
    text.badge1 = StudioIcons.LayoutEditor.Properties.VISIBLE
  }

  @Test
  fun testPaintOnlyReadsSnapshot() {
    val (_, table) = createTree()
    nodeType.reset()
    badge.reset()

    assertThat(render(table, root)).isEqualTo("LinearLayout root")
    assertThat(render(table, text)).isEqualTo("TextView text Hello")
    assertThat(render(table, button)).isEqualTo("Button button")
    assertThat(badgeIcon(table, text)).isSameAs(StudioIcons.LayoutEditor.Properties.VISIBLE)
    assertThat(nodeType.calls).isEqualTo(0)
    assertThat(badge.calls).isEqualTo(0)
  }

  @Test
  fun testChangesAreShownAfterHierarchyChanged() {
    val (tree, table) = createTree()
    text.badge1 = StudioIcons.LayoutEditor.Properties.GONE
    val newChild = Item(FQCN_BUTTON, "new")
    root.add(newChild)

    // The snapshot is not updated until the tree is notified:
    assertThat(badgeIcon(table, text)).isSameAs(StudioIcons.LayoutEditor.Properties.VISIBLE)
    assertThat(tree.paintSnapshotChildren(root)).containsExactly(text, button).inOrder()

    tree.model.hierarchyChanged(root)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(badgeIcon(table, text)).isSameAs(StudioIcons.LayoutEditor.Properties.GONE)
    assertThat(tree.paintSnapshotChildren(root)).containsExactly(text, button, newChild).inOrder()
    assertThat(render(table, newChild)).isEqualTo("Button new")
    assertThat(table.tree.rowCount).isEqualTo(4)
  }

  @Test
  fun testRemovedNodeIsPaintedFromPreviousSnapshotUntilTreeIsUpdated() {
    val (tree, table) = createTree()
    root.children.remove(button)
    nodeType.reset()

    // The snapshot is refreshed right away on the EDT, and the tree is updated later:
    tree.model.hierarchyChanged(root)
    assertThat(tree.paintSnapshotChildren(root)).containsExactly(text)
    assertThat(table.tree.rowCount).isEqualTo(3)
    val calls = nodeType.calls

    // A row of the removed node is still painted, without causing another refresh:
    assertThat(render(table, button)).isEqualTo("Button button")
    UIUtil.dispatchAllInvocationEvents()
    assertThat(nodeType.calls).isEqualTo(calls)
    assertThat(table.tree.rowCount).isEqualTo(2)
  }

  @Test
  fun testRemovedNodesArePaintedUntilTreeIsUpdatedAfterSeveralRefreshes() {
    val (tree, table) = createTree()

    // Two refreshes before the tree is updated:
    root.children.remove(button)
    tree.model.hierarchyChanged(root)
    root.children.remove(text)
    tree.model.hierarchyChanged(root)
    assertThat(tree.paintSnapshotChildren(root)).isEmpty()
    assertThat(table.tree.rowCount).isEqualTo(3)
    val calls = nodeType.calls

    // The rows of both removed nodes are still painted, without causing another refresh:
    assertThat(render(table, button)).isEqualTo("Button button")
    assertThat(render(table, text)).isEqualTo("TextView text Hello")
    UIUtil.dispatchAllInvocationEvents()
    assertThat(nodeType.calls).isEqualTo(calls)
    assertThat(table.tree.rowCount).isEqualTo(1)
  }

  @Test
  fun testStructureChangeOutsideOfChangedNodeUpdatesWholeTree() {
    val (tree, table) = createTree()
    val newChild = Item(FQCN_BUTTON, "new")
    root.add(newChild)

    // The change is reported for another node, but the snapshot is refreshed for the whole tree:
    tree.model.hierarchyChanged(text)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(table.tree.rowCount).isEqualTo(4)
    assertThat(render(table, newChild)).isEqualTo("Button new")
  }

  @Test
  fun testModificationCountStructureChangeUpdatesTree() {
    val (_, table) = createTree()
    val newChild = Item(FQCN_BUTTON, "new")
    root.add(newChild)
    modificationTracker.incModificationCount()

    // Rendering after a ModificationTracker change should pick up the new child and update the tree:
    render(table, text)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(table.tree.rowCount).isEqualTo(4)
    assertThat(render(table, newChild)).isEqualTo("Button new")
  }

  @Test
  fun testModificationCountReorderUpdatesTree() {
    val (_, table) = createTree()
    var treeEvents = 0
    table.tree.model.addTreeModelListener(
      object : TreeModelListener {
        override fun treeNodesChanged(event: TreeModelEvent) {}

        override fun treeNodesInserted(event: TreeModelEvent) {}

        override fun treeNodesRemoved(event: TreeModelEvent) {}

        override fun treeStructureChanged(event: TreeModelEvent) {
          treeEvents++
        }
      }
    )

    // Reorder children without changing the set of nodes:
    root.children.clear()
    root.add(button)
    root.add(text)
    modificationTracker.incModificationCount()

    render(table, text)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(treeEvents).isEqualTo(1)
    assertThat(table.tree.getPathForRow(1).lastPathComponent).isSameAs(button)
    assertThat(table.tree.getPathForRow(2).lastPathComponent).isSameAs(text)
  }

  @Test
  fun testFailingBadgeDoesNotHideOtherValues() {
    badge.failFor = text
    val (_, table) = createTree()

    assertThat(render(table, text)).isEqualTo("TextView text Hello")
    assertThat(badgeIcon(table, text)).isNull()
    assertThat(render(table, button)).isEqualTo("Button button")
  }

  @Test
  fun testCancelledRefreshIsRetriedOnNextPaint() {
    val (_, table) = createTree()
    nodeType.cancelFor = text
    text.enabled = false

    // The requested refresh is cancelled, which should not throw from the queued runnable:
    modificationTracker.incModificationCount()
    renderer(table, text)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(renderer(table, text).enabledValue).isTrue()

    // The snapshot is still outdated, so the next paint requests another refresh:
    nodeType.cancelFor = null
    renderer(table, text)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(renderer(table, text).enabledValue).isFalse()
  }

  @Test
  fun testCancelledSynchronousRefreshRetriesAndNotifiesTree() {
    val (tree, table) = createTree()
    val newChild = Item(FQCN_BUTTON, "new")
    root.add(newChild)
    nodeType.cancelFor = text

    // A cancelled refresh during hierarchyChanged should not throw, and should schedule a retry:
    tree.model.hierarchyChanged(root)
    assertThat(table.tree.rowCount).isEqualTo(3)

    nodeType.cancelFor = null
    UIUtil.dispatchAllInvocationEvents()
    assertThat(table.tree.rowCount).isEqualTo(4)
    assertThat(render(table, newChild)).isEqualTo("Button new")
  }

  @Test
  fun testCancelledRetryWithoutModificationCountChangeIsRetriedOnNextPaint() {
    val (tree, table) = createTree()
    text.enabled = false
    nodeType.cancelFor = text

    // Both the synchronous refresh and its queued retry are cancelled, without changing modificationCount:
    tree.model.columnDataChanged()
    UIUtil.dispatchAllInvocationEvents()
    assertThat(renderer(table, text).enabledValue).isTrue()

    // The next paint must still schedule a retry even though modificationCount is unchanged:
    nodeType.cancelFor = null
    renderer(table, text)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(renderer(table, text).enabledValue).isFalse()
  }

  @Test
  fun testCancelledRootChangePreservesRootChangedOnRetry() {
    val (tree, table) = createTree { withExpandAllOnRootChange() }
    val newChild = Item(FQCN_BUTTON, "child")
    val newRoot = Item(FQCN_LINEAR_LAYOUT, "newRoot").apply { add(newChild) }
    nodeType.cancelFor = newChild

    tree.model.treeRoot = newRoot
    UIUtil.dispatchAllInvocationEvents()

    // Once the retry succeeds, rootChanged = true must still be delivered so expandAllOnRootChange expands newRoot:
    nodeType.cancelFor = null
    renderer(table, newRoot)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(table.tree.rowCount).isEqualTo(2)
  }

  @Test
  fun testModificationCountBadgeOnlyChangeFiresColumnDataChanged() {
    val (_, table) = createTree()
    var columnDataEvents = 0
    var treeEvents = 0
    table.tableModel.addTreeModelListener(
      object : TreeTableModelImplAdapter() {
        override fun columnDataChanged() {
          columnDataEvents++
        }

        override fun treeChanged(event: TreeModelEvent) {
          treeEvents++
        }
      }
    )

    text.badge1 = StudioIcons.Common.WARNING
    modificationTracker.incModificationCount()
    render(table, text)
    UIUtil.dispatchAllInvocationEvents()

    assertThat(columnDataEvents).isEqualTo(1)
    assertThat(treeEvents).isEqualTo(0)
    assertThat(badgeIcon(table, text)).isSameAs(StudioIcons.Common.WARNING)
  }

  @Test
  fun testFailingNodeDoesNotBreakTheTree() {
    nodeType.failFor = text
    val (_, table) = createTree()

    assertThat(render(table, root)).isEqualTo("LinearLayout root")
    assertThat(render(table, text)).isEmpty()
    assertThat(render(table, button)).isEqualTo("Button button")
  }

  @Test
  fun testColumnDataChangedWithStructureChangeUpdatesTree() {
    val (tree, table) = createTree()
    val newChild = Item(FQCN_BUTTON, "new")
    root.add(newChild)

    tree.model.columnDataChanged()
    UIUtil.dispatchAllInvocationEvents()
    assertThat(table.tree.rowCount).isEqualTo(4)
    assertThat(render(table, newChild)).isEqualTo("Button new")
  }

  @Test
  fun testColumnDataChangedRefreshesValues() {
    val (tree, table) = createTree()
    text.badge1 = StudioIcons.LayoutEditor.Properties.GONE
    text.enabled = false

    tree.model.columnDataChanged()
    assertThat(badgeIcon(table, text)).isSameAs(StudioIcons.LayoutEditor.Properties.GONE)
    assertThat(renderer(table, text).enabledValue).isFalse()
  }

  @Test
  fun testMissingNodeRequestsOneRefresh() {
    val (_, table) = createTree()
    val newChild = Item(FQCN_BUTTON, "new")
    root.add(newChild)

    // A node missing from the snapshot is shown without data, and causes a refresh:
    assertThat(render(table, newChild)).isEmpty()
    UIUtil.dispatchAllInvocationEvents()
    assertThat(render(table, newChild)).isEqualTo("Button new")
    assertThat(table.tree.rowCount).isEqualTo(4)
  }

  @Test
  fun testUnreachableNodeDoesNotCauseRepeatedRefreshes() {
    val (_, table) = createTree()
    val orphan = Item(FQCN_BUTTON, "orphan")

    assertThat(render(table, orphan)).isEmpty()
    UIUtil.dispatchAllInvocationEvents()
    nodeType.reset()

    // The orphan is still not in the snapshot, but it was already requested once:
    assertThat(render(table, orphan)).isEmpty()
    UIUtil.dispatchAllInvocationEvents()
    assertThat(nodeType.calls).isEqualTo(0)
  }

  @Test
  fun testModificationCountChangeCausesRefresh() {
    val (_, table) = createTree()
    text.enabled = false
    assertThat(renderer(table, text).enabledValue).isTrue()

    modificationTracker.incModificationCount()
    renderer(table, text)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(renderer(table, text).enabledValue).isFalse()
  }

  @Test
  fun testRequestedRefreshIsSkippedAfterModelChange() {
    val (tree, table) = createTree()
    text.enabled = false

    // A paint after a change of the modification count requests a refresh, but the tree model is notified before it runs:
    modificationTracker.incModificationCount()
    renderer(table, text)
    tree.model.hierarchyChanged(root)
    assertThat(renderer(table, text).enabledValue).isFalse()
    nodeType.reset()
    UIUtil.dispatchAllInvocationEvents()
    assertThat(nodeType.calls).isEqualTo(0)
  }

  @Test
  fun testChangedTreeColumnValueUpdatesTree() {
    val (_, table) = createTree()
    var treeEvents = 0
    table.tree.model.addTreeModelListener(
      object : TreeModelListener {
        override fun treeNodesChanged(event: TreeModelEvent) {}

        override fun treeNodesInserted(event: TreeModelEvent) {}

        override fun treeNodesRemoved(event: TreeModelEvent) {}

        override fun treeStructureChanged(event: TreeModelEvent) {
          treeEvents++
        }
      }
    )

    // A value shown in the tree column changed, which may change the size of the row:
    text.enabled = false
    modificationTracker.incModificationCount()
    renderer(table, text)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(renderer(table, text).enabledValue).isFalse()
    assertThat(treeEvents).isGreaterThan(0)
  }

  @Test
  fun testRemovingSelectedNodeDoesNotCauseAnotherRefresh() {
    val (tree, table) = createTree()
    table.setRowSelectionInterval(2, 2)
    assertThat(table.tree.getPathForRow(2).lastPathComponent).isSameAs(button)

    root.children.remove(button)
    tree.model.hierarchyChanged(root)
    val calls = nodeType.calls

    // The selection of the removed node is restored after the tree is updated, which looks up its parent:
    UIUtil.dispatchAllInvocationEvents()
    UIUtil.dispatchAllInvocationEvents()
    assertThat(nodeType.calls).isEqualTo(calls)
  }

  @Test
  fun testHierarchyChangedFromBackgroundThread() {
    val (tree, table) = createTree()
    val newChild = Item(FQCN_BUTTON, "new")
    root.add(newChild)
    text.badge1 = StudioIcons.LayoutEditor.Properties.GONE

    ApplicationManager.getApplication().executeOnPooledThread { tree.model.hierarchyChanged(root) }.get(10, TimeUnit.SECONDS)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(badgeIcon(table, text)).isSameAs(StudioIcons.LayoutEditor.Properties.GONE)
    assertThat(render(table, newChild)).isEqualTo("Button new")
    assertThat(table.tree.rowCount).isEqualTo(4)
  }

  @Test
  fun testColumnDataChangedFromBackgroundThread() {
    val (tree, table) = createTree()
    text.badge1 = StudioIcons.LayoutEditor.Properties.GONE
    text.enabled = false

    ApplicationManager.getApplication().executeOnPooledThread { tree.model.columnDataChanged() }.get(10, TimeUnit.SECONDS)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(badgeIcon(table, text)).isSameAs(StudioIcons.LayoutEditor.Properties.GONE)
    assertThat(renderer(table, text).enabledValue).isFalse()
  }

  @Test
  fun testColumnThatDoesNotRequireReadLockIsUsedDirectly() {
    val liveBadge = LiveBadge()
    val (_, table) = createTree { withBadgeSupport(liveBadge) }
    assertThat(table.tableModel.columns.last()).isSameAs(liveBadge)

    // The column shows the current value without a refresh:
    text.badge2 = StudioIcons.LayoutEditor.Properties.GONE
    val renderer = table.getCellRenderer(0, 2).getTableCellRendererComponent(table, text, false, false, 0, 2) as BadgeRenderer
    assertThat(renderer.icon).isSameAs(StudioIcons.LayoutEditor.Properties.GONE)
  }

  @Test
  fun testDynamicWidthIsDelegated() {
    val dynamicBadge = DynamicWidthBadge()
    val (_, table) = createTree { withBadgeSupport(dynamicBadge) }
    val wrapped = table.tableModel.columns.last()
    assertThat(wrapped).isNotSameAs(dynamicBadge)
    assertThat(wrapped.width).isEqualTo(-1)
    assertThat(wrapped.computeWidth(table, emptySequence<Any>())).isEqualTo(42)
  }

  @Test
  fun testNoRefreshAfterDispose() {
    val disposable = Disposer.newDisposable(disposableRule.disposable, "tree")
    val (tree, table) = createTree(disposable)
    text.badge1 = StudioIcons.LayoutEditor.Properties.GONE
    Disposer.dispose(disposable)
    nodeType.reset()

    tree.model.hierarchyChanged(root)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(nodeType.calls).isEqualTo(0)

    // The nodes are released when the snapshot is disposed:
    assertThat(badgeIcon(table, text)).isNull()
    assertThat(render(table, text)).isEmpty()
  }

  @Test
  fun testDragAndDropIsDelegated() {
    val (_, table) = createTree()
    val transferable = table.tableModel.createTransferable(text)
    assertThat(transferable).isNotNull()
    assertThat(table.tableModel.canInsert(root, transferable!!)).isTrue()
    assertThat(table.tableModel.insert(root, transferable, null, false, emptyList())).isTrue()
    assertThat(root.insertions).hasSize(1)
  }

  @Test
  fun testColumnThatRequiresReadLockNeedsSnapshot() {
    val builder = ComponentTreeBuilder().withNodeType(ItemNodeType()).withBadgeSupport(badge).withoutTreeSearch()
    val exception = assertThrows(IllegalStateException::class.java) { builder.build() }
    assertThat(exception).hasMessageThat().contains("withLockFreePainting")
  }

  private fun createTree(
    disposable: Disposable = disposableRule.disposable,
    customChange: ComponentTreeBuilder.() -> ComponentTreeBuilder = { this },
  ): Pair<ComponentTreeBuildResult, TreeTableImpl> {
    val result =
      ComponentTreeBuilder()
        .withNodeType(nodeType)
        .withBadgeSupport(badge)
        .withoutTreeSearch()
        .withLockFreePainting(disposable, modificationTracker)
        .customChange()
        .build()
    val table = result.focusComponent as TreeTableImpl
    table.setUI(HeadlessTableUI())
    table.tree.setUI(HeadlessTreeUI())
    result.model.treeRoot = root
    UIUtil.dispatchAllInvocationEvents()
    table.tree.expandRow(0)
    assertThat(table.tree.rowCount).isEqualTo(3)
    return result to table
  }

  private fun ComponentTreeBuildResult.paintSnapshotChildren(node: Any): List<*> =
    (focusComponent as TreeTableImpl).tableModel.children(node)

  private fun renderer(table: TreeTableImpl, node: Item): ColoredViewRenderer =
    table.tree.cellRenderer.getTreeCellRendererComponent(table.tree, node, false, true, false, 0, false) as ColoredViewRenderer

  private fun render(table: TreeTableImpl, node: Item): String {
    val renderer = renderer(table, node)
    return listOfNotNull(renderer.tagName.ifEmpty { null }, renderer.id, renderer.textValue).joinToString(" ")
  }

  private fun badgeIcon(table: TreeTableImpl, node: Item): Icon? {
    val renderer = table.getCellRenderer(0, 1).getTableCellRendererComponent(table, node, false, false, 0, 1) as BadgeRenderer
    return renderer.icon.takeIf { it !== EmptyIcon.ICON_16 }
  }

  /** A node type for [Item]s that counts the calls to the methods that compute data. */
  private class CountingNodeType : ViewNodeType<Item>() {
    private val delegate = ItemNodeType()
    var calls = 0
      private set

    /** A node that fails to compute its tag name. */
    var failFor: Item? = null

    /** A node whose computation is cancelled. */
    var cancelFor: Item? = null

    fun reset() {
      calls = 0
    }

    private fun <R> count(compute: () -> R): R {
      calls++
      return compute()
    }

    override val clazz = Item::class.java

    override fun tagNameOf(node: Item) = count {
      check(node !== failFor) { "Failure for $node" }
      if (node === cancelFor) throw CancellationException()
      delegate.tagNameOf(node)
    }

    override fun idOf(node: Item) = count { delegate.idOf(node) }

    override fun textValueOf(node: Item) = count { delegate.textValueOf(node) }

    override fun iconOf(node: Item) = count { delegate.iconOf(node) }

    override fun isEnabled(node: Item) = count { delegate.isEnabled(node) }

    override fun isDeEmphasized(node: Item) = count { delegate.isDeEmphasized(node) }

    // Not counted: a node missing from the snapshot gets its parent from the delegate.
    override fun parentOf(node: Item) = delegate.parentOf(node)

    override fun childrenOf(node: Item) = count { delegate.childrenOf(node) }

    override fun canInsert(node: Item, data: Transferable) = delegate.canInsert(node, data)

    override fun insert(node: Item, data: Transferable, before: Any?, isMove: Boolean, draggedFromTree: List<Any>) =
      delegate.insert(node, data, before, isMove, draggedFromTree)

    override fun createTransferable(node: Item) = delegate.createTransferable(node)

    override fun createDragImage(node: Item): Image = delegate.createDragImage(node)
  }

  /** A badge showing [Item.badge2] that does not require the read lock. */
  private class LiveBadge : IconColumn("Live") {
    override fun getIcon(item: Any): Icon? = (item as? Item)?.badge2
  }

  /** A badge that computes its width dynamically. */
  private class DynamicWidthBadge : BadgeItem {
    override val name = "Dynamic"
    override val requiresReadLock = true
    override val width = -1
    override val renderer: TableCellRenderer? = null

    override fun getIcon(item: Any): Icon? = null

    override fun computeWidth(table: JTable, data: Sequence<*>): Int = 42
  }

  /** A badge showing [Item.badge1] that counts the calls to the methods that compute data. */
  private class CountingBadge : IconColumn("Badge") {
    override val requiresReadLock = true

    /** A node that fails to compute its icon. */
    var failFor: Item? = null

    var calls = 0
      private set

    fun reset() {
      calls = 0
    }

    override fun getIcon(item: Any): Icon? {
      calls++
      check(item !== failFor) { "Failure for $item" }
      return (item as? Item)?.badge1
    }

    override fun getTooltipText(item: Any): String? {
      calls++
      return (item as? Item)?.id
    }
  }
}
