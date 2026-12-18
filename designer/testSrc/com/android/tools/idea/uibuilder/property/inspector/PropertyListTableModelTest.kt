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
package com.android.tools.idea.uibuilder.property.inspector

import com.android.SdkConstants.ANDROID_URI
import com.android.tools.idea.uibuilder.property.NlFlagsPropertyGroupItem
import com.android.tools.idea.uibuilder.property.NlPropertiesModel
import com.android.tools.idea.uibuilder.property.NlPropertyItem
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.property.panel.api.FlagPropertyItem
import com.android.tools.property.ptable.PTableColumn
import com.android.tools.property.ptable.PTableGroupItem
import com.android.tools.property.ptable.PTableItem
import com.android.tools.property.ptable.PTableModelUpdateListener
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class PropertyListTableModelTest {

  @Test
  fun testRefreshModelChangedAndEditedItem() {
    val item1: NlPropertyItem = mock()
    val item2: NlPropertyItem = mock()
    val item3: NlPropertyItem = mock()
    var current = listOf(item1, item2)
    val model = PropertyListTableModel { current }

    val updates = mutableListOf<Pair<Boolean, PTableItem?>>()
    model.addListener(
      object : PTableModelUpdateListener {
        override fun itemsUpdated(modelChanged: Boolean, nextEditedItem: PTableItem?) {
          updates.add(modelChanged to nextEditedItem)
        }
      }
    )

    // Unchanged list -> modelChanged = false, editedItem preserved
    model.editedItem = item1
    model.refresh()
    assertThat(updates).containsExactly(false to item1)
    assertThat(model.items).containsExactly(item1, item2).inOrder()

    // Same list with childElementChanges = true -> modelChanged = true
    updates.clear()
    model.refresh(childElementChanges = true)
    assertThat(updates).containsExactly(true to item1)

    // List changed, editedItem still present -> modelChanged = true, editedItem preserved
    updates.clear()
    current = listOf(item1, item3)
    model.refresh()
    assertThat(updates).containsExactly(true to item1)
    assertThat(model.items).containsExactly(item1, item3).inOrder()

    // List changed, editedItem removed -> modelChanged = true, nextEditedItem = null
    updates.clear()
    model.editedItem = item3
    current = listOf(item1)
    model.refresh()
    assertThat(updates).containsExactly(true to null)
    assertThat(model.items).containsExactly(item1)
  }

  @Test
  fun testGroupItemEditableAndChildFlagPreservedOnRefresh() {
    val group: NlFlagsPropertyGroupItem = mock()
    val childFlag: FlagPropertyItem = mock()
    whenever(childFlag.flags).thenReturn(group)
    val plainItem: NlPropertyItem = mock()

    var current = listOf<NlPropertyItem>(group, plainItem)
    val model = PropertyListTableModel { current }

    assertThat(model.isCellEditable(group, PTableColumn.NAME)).isTrue()
    assertThat(model.isCellEditable(group, PTableColumn.VALUE)).isTrue()
    assertThat(model.isCellEditable(plainItem, PTableColumn.NAME)).isFalse()
    assertThat(model.isCellEditable(plainItem, PTableColumn.VALUE)).isTrue()

    val updates = mutableListOf<Pair<Boolean, PTableItem?>>()
    model.addListener(
      object : PTableModelUpdateListener {
        override fun itemsUpdated(modelChanged: Boolean, nextEditedItem: PTableItem?) {
          updates.add(modelChanged to nextEditedItem)
        }
      }
    )

    model.editedItem = childFlag
    current = listOf(group)
    model.refresh()
    assertThat(updates).containsExactly(true to childFlag)

    updates.clear()
    current = listOf(plainItem)
    model.refresh()
    assertThat(updates).containsExactly(true to null)
  }

  @Test
  fun testGroupChildPreservedOnRefresh() {
    val childItem: NlPropertyItem = mock()
    val plainItem: NlPropertyItem = mock()
    val group: NlPropertyItem = mock(extraInterfaces = arrayOf(PTableGroupItem::class))
    whenever((group as PTableGroupItem).children).thenReturn(listOf(childItem))

    var current = listOf(group, plainItem)
    val model = PropertyListTableModel { current }

    val updates = mutableListOf<Pair<Boolean, PTableItem?>>()
    model.addListener(
      object : PTableModelUpdateListener {
        override fun itemsUpdated(modelChanged: Boolean, nextEditedItem: PTableItem?) {
          updates.add(modelChanged to nextEditedItem)
        }
      }
    )

    // Child inside a PTableGroupItem is preserved across refresh
    model.editedItem = childItem
    current = listOf(group)
    model.refresh()
    assertThat(updates).containsExactly(true to childItem)

    // Once the parent group is removed, nextEditedItem becomes null
    updates.clear()
    current = listOf(plainItem)
    model.refresh()
    assertThat(updates).containsExactly(true to null)
  }

  @Test
  fun testNextEditedResolvesToNewInstanceWhenItemsRecreated() {
    val nlModel: NlPropertiesModel = mock()
    whenever(nlModel.supervisorScope).thenReturn(mock())
    val original = NlPropertyItem(ANDROID_URI, "text", NlPropertyType.STRING, null, "", "", nlModel, emptyList())
    val replacement = NlPropertyItem(ANDROID_URI, "text", NlPropertyType.STRING, null, "", "", nlModel, emptyList())
    val other = NlPropertyItem(ANDROID_URI, "alpha", NlPropertyType.FLOAT, null, "", "", nlModel, emptyList())
    assertThat(original).isEqualTo(replacement)
    assertThat(original).isNotSameAs(replacement)

    var current = listOf(original, other)
    val model = PropertyListTableModel { current }
    val updates = mutableListOf<Pair<Boolean, PTableItem?>>()
    model.addListener(
      object : PTableModelUpdateListener {
        override fun itemsUpdated(modelChanged: Boolean, nextEditedItem: PTableItem?) {
          updates.add(modelChanged to nextEditedItem)
        }
      }
    )

    model.editedItem = original
    // Replace list with a different size/contents containing a freshly allocated equal item instance
    current = listOf(replacement)
    model.refresh()
    assertThat(updates).hasSize(1)
    assertThat(updates.single().first).isTrue()
    assertThat(updates.single().second).isSameAs(replacement)
  }
}
