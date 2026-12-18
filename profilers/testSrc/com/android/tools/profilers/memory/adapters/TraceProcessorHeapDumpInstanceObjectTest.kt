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
package com.android.tools.profilers.memory.adapters

import com.android.tools.idea.protobuf.ByteString
import com.android.tools.profiler.perfetto.proto.TraceProcessor
import com.android.tools.profilers.memory.adapters.ClassDb.ClassEntry
import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.anyBoolean
import org.mockito.Mockito.anyList
import org.mockito.Mockito.anyLong
import org.mockito.Mockito.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class TraceProcessorHeapDumpInstanceObjectTest {

  private lateinit var mockCaptureObject: HeapDumpCaptureObject
  private lateinit var sampleClassEntry: ClassEntry

  @Before
  fun setUp() {
    mockCaptureObject = mock(HeapDumpCaptureObject::class.java)
    `when`(mockCaptureObject.fileExtension).thenReturn("hprof")
    `when`(mockCaptureObject.isARTHeapDump).thenReturn(true)
    `when`(mockCaptureObject.getReferencesBulk(anyList(), anyBoolean(), anyBoolean()))
      .thenReturn(TraceProcessor.GetReferencesResult.getDefaultInstance())
    sampleClassEntry = ClassEntry(10L, 0L, "android.graphics.Bitmap", 1)
  }

  @Test
  fun testLazyFieldResolutionAndCaching() {
    val instanceId = 100L
    val instanceData =
      TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder()
        .setId(instanceId)
        .setTypeId(10L)
        .setHeapName("app")
        .setSelfSize(32)
        .setRetainedSize(640032)
        .setDepth(2)
        .setHasPrimitiveFields(true)
        .build()

    val fieldWidth =
      TraceProcessor.GetPrimitiveFieldsResult.PrimitiveField.newBuilder()
        .setName("android.graphics.Bitmap.mWidth")
        .setTypeName("int")
        .setValue("800")
        .build()
    val fieldHeight =
      TraceProcessor.GetPrimitiveFieldsResult.PrimitiveField.newBuilder()
        .setName("android.graphics.Bitmap.mHeight")
        .setTypeName("int")
        .setValue("800")
        .build()
    val fieldRecycled =
      TraceProcessor.GetPrimitiveFieldsResult.PrimitiveField.newBuilder()
        .setName("android.graphics.Bitmap.mRecycled")
        .setTypeName("boolean")
        .setValue("0")
        .build()

    val instancePrimitiveFields =
      TraceProcessor.GetPrimitiveFieldsResult.InstancePrimitiveFields.newBuilder()
        .setInstanceId(instanceId)
        .addField(fieldWidth)
        .addField(fieldHeight)
        .addField(fieldRecycled)
        .build()

    val primitiveFieldsResult = TraceProcessor.GetPrimitiveFieldsResult.newBuilder().addInstances(instancePrimitiveFields).build()

    `when`(mockCaptureObject.getPrimitiveFields(instanceId)).thenReturn(primitiveFieldsResult)

    val instanceObject =
      TraceProcessorHeapDumpInstanceObject(sampleClassEntry, instanceData, ValueObject.ValueType.OBJECT, mockCaptureObject)

    assertThat(instanceObject.depth).isEqualTo(2)
    assertThat(instanceObject.shallowSize).isEqualTo(32)
    assertThat(instanceObject.retainedSize).isEqualTo(640032L)
    assertThat(instanceObject.heapId).isEqualTo("app".standardHeapId())

    // First call triggers resolution via captureObject.getPrimitiveFields
    val fields = instanceObject.fields
    assertThat(fields).hasSize(3)

    val widthField = fields[0]
    assertThat(widthField.fieldName).isEqualTo("mWidth")
    assertThat(widthField.valueType).isEqualTo(ValueObject.ValueType.INT)
    assertThat(widthField.valueText).isEqualTo("800")
    assertThat(widthField.value).isEqualTo(800)

    val heightField = fields[1]
    assertThat(heightField.fieldName).isEqualTo("mHeight")
    assertThat(heightField.valueType).isEqualTo(ValueObject.ValueType.INT)
    assertThat(heightField.valueText).isEqualTo("800")
    assertThat(heightField.value).isEqualTo(800)

    val recycledField = fields[2]
    assertThat(recycledField.fieldName).isEqualTo("mRecycled")
    assertThat(recycledField.valueType).isEqualTo(ValueObject.ValueType.BOOLEAN)
    assertThat(recycledField.valueText).isEqualTo("false")
    assertThat(recycledField.value).isEqualTo(false)

    verify(mockCaptureObject, times(1)).getPrimitiveFields(instanceId)

    // Second call should use cached fields and not invoke getPrimitiveFields again
    val cachedFields = instanceObject.fields
    assertThat(cachedFields === fields).isTrue()
    verify(mockCaptureObject, times(1)).getPrimitiveFields(instanceId)
  }

  @Test
  fun testLazyReferenceChainResolution() {
    val ownerId = 200L
    val ownedId = 300L

    val ownedInstanceData =
      TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder()
        .setId(ownedId)
        .setTypeId(10L)
        .setHeapName("app")
        .setHasReferences(true)
        .build()

    val ownerInstanceData =
      TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder().setId(ownerId).setTypeId(10L).setHeapName("app").build()

    val ownerInstanceObject =
      TraceProcessorHeapDumpInstanceObject(sampleClassEntry, ownerInstanceData, ValueObject.ValueType.OBJECT, mockCaptureObject)

    val reverseReference =
      TraceProcessor.GetReferencesResult.ReferenceData.newBuilder().setOwnerId(ownerId).setOwnedId(ownedId).setFieldName("mChild").build()

    val referencesResult = TraceProcessor.GetReferencesResult.newBuilder().addReference(reverseReference).build()

    `when`(mockCaptureObject.findInstanceObjectByIdCached(ownerId)).thenReturn(ownerInstanceObject)
    `when`(mockCaptureObject.getReferencesBulk(anyList(), eq(false), eq(true))).thenReturn(referencesResult)

    val ownedInstanceObject =
      TraceProcessorHeapDumpInstanceObject(sampleClassEntry, ownedInstanceData, ValueObject.ValueType.OBJECT, mockCaptureObject)

    val references = ownedInstanceObject.references
    assertThat(references).hasSize(1)

    val refObject = references[0]
    assertThat(refObject.referenceInstance).isEqualTo(ownerInstanceObject)
    assertThat(refObject.referenceFieldNames).containsExactly("mChild")
  }

  @Test
  fun testArrayFieldResolutionAndDecoding() {
    val arrayId = 500L
    val arrayClassEntry = ClassEntry(20L, 0L, "int[]", 1)
    val arrayInstanceData =
      TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder()
        .setId(arrayId)
        .setTypeId(20L)
        .setHeapName("app")
        .setArrayLength(3)
        .setHasPrimitiveFields(true)
        .build()

    // Create a 12-byte little-endian byte buffer with 3 integer values: 100, 200, 300
    val byteBuffer = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
    byteBuffer.putInt(100)
    byteBuffer.putInt(200)
    byteBuffer.putInt(300)
    byteBuffer.flip()

    val arrayFields =
      TraceProcessor.GetPrimitiveFieldsResult.InstancePrimitiveFields.newBuilder()
        .setInstanceId(arrayId)
        .setArrayType("int")
        .setArrayBlob(ByteString.copyFrom(byteBuffer))
        .build()

    val primitiveFieldsResult = TraceProcessor.GetPrimitiveFieldsResult.newBuilder().addInstances(arrayFields).build()

    `when`(mockCaptureObject.getPrimitiveFields(arrayId)).thenReturn(primitiveFieldsResult)

    val arrayInstanceObject =
      TraceProcessorHeapDumpInstanceObject(arrayClassEntry, arrayInstanceData, ValueObject.ValueType.ARRAY, mockCaptureObject)

    val fields = arrayInstanceObject.fields
    assertThat(fields).hasSize(3)

    assertThat(fields[0].fieldName).isEqualTo("0")
    assertThat(fields[0].valueType).isEqualTo(ValueObject.ValueType.INT)
    assertThat(fields[0].valueText).isEqualTo("100")
    assertThat(fields[0].value).isEqualTo(100)

    assertThat(fields[1].fieldName).isEqualTo("1")
    assertThat(fields[1].valueText).isEqualTo("200")
    assertThat(fields[1].value).isEqualTo(200)

    assertThat(fields[2].fieldName).isEqualTo("2")
    assertThat(fields[2].valueText).isEqualTo("300")
    assertThat(fields[2].value).isEqualTo(300)
  }

  /** Builds an array instance holding [refs] as its elements, and returns the label shown for each element. */
  private fun arrayElementLabels(vararg refs: TraceProcessor.GetReferencesResult.ReferenceData): List<String> {
    val arrayClassEntry = ClassEntry(30L, 0L, "java.lang.Object[]", 1)
    val arrayInstanceData =
      TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder()
        .setId(700L)
        .setTypeId(30L)
        .setHeapName("app")
        .setArrayLength(refs.size.toLong())
        .build()

    `when`(mockCaptureObject.getInstancesByIds(anyList())).thenReturn(emptyList())

    val arrayInstanceObject =
      TraceProcessorHeapDumpInstanceObject(
        arrayClassEntry,
        arrayInstanceData,
        ValueObject.ValueType.ARRAY,
        mockCaptureObject,
        forwardReferences = refs.toList(),
      )
    return arrayInstanceObject.fields.map { it.fieldName }
  }

  private fun arrayElement(ownedId: Long, fieldName: String, arrayIndex: Long) =
    TraceProcessor.GetReferencesResult.ReferenceData.newBuilder()
      .setOwnerId(700L)
      .setOwnedId(ownedId)
      .setFieldName(fieldName)
      .setArrayIndex(arrayIndex)
      .build()

  @Test
  fun testArrayElementsLabelledByReportedIndex() {
    // Elements arrive unnamed and out of order, each carrying its own slot.
    val labels =
      arrayElementLabels(
        arrayElement(ownedId = 12L, fieldName = "", arrayIndex = 2),
        arrayElement(ownedId = 10L, fieldName = "", arrayIndex = 0),
        arrayElement(ownedId = 11L, fieldName = "", arrayIndex = 1),
      )

    assertThat(labels).containsExactly("0", "1", "2").inOrder()
  }

  @Test
  fun testArrayElementsLabelledByIndexNotationInFieldName() {
    // Elements arrive named with index notation and without a reported slot.
    val labels =
      arrayElementLabels(
        arrayElement(ownedId = 12L, fieldName = "[2]", arrayIndex = -1),
        arrayElement(ownedId = 10L, fieldName = "[0]", arrayIndex = -1),
        arrayElement(ownedId = 11L, fieldName = "[1]", arrayIndex = -1),
      )

    assertThat(labels).containsExactly("0", "1", "2").inOrder()
  }

  @Test
  fun testPrimitiveArrayPagedSlicingAndReverse() {
    val arrayId = 800L
    val arrayClassEntry = ClassEntry(40L, 0L, "byte[]", 1)
    val arrayInstanceData =
      TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder()
        .setId(arrayId)
        .setTypeId(40L)
        .setHeapName("app")
        .setArrayLength(10)
        .build()

    val fullBytes = ByteArray(10) { (it + 10).toByte() }
    val fullResult =
      TraceProcessor.GetPrimitiveFieldsResult.newBuilder()
        .addInstances(
          TraceProcessor.GetPrimitiveFieldsResult.InstancePrimitiveFields.newBuilder()
            .setInstanceId(arrayId)
            .setArrayType("byte")
            .setArrayBlob(ByteString.copyFrom(fullBytes))
        )
        .build()
    `when`(mockCaptureObject.getPrimitiveFields(arrayId)).thenReturn(fullResult)

    val arrayObj = TraceProcessorHeapDumpInstanceObject(arrayClassEntry, arrayInstanceData, ValueObject.ValueType.ARRAY, mockCaptureObject)

    assertThat(arrayObj.hasPagedFields()).isTrue()
    assertThat(arrayObj.fieldCount).isEqualTo(10)

    val page1 = arrayObj.getFields(0, 3, CaptureObject.InstanceAttribute.RETAINED_SIZE, true)
    assertThat(page1.map { it.fieldName to it.valueText }).containsExactly("0" to "10", "1" to "11", "2" to "12").inOrder()

    val page2 = arrayObj.getFields(3, 3, CaptureObject.InstanceAttribute.RETAINED_SIZE, true)
    assertThat(page2.map { it.fieldName to it.valueText }).containsExactly("3" to "13", "4" to "14", "5" to "15").inOrder()

    val descPage = arrayObj.getFields(0, 3, CaptureObject.InstanceAttribute.LABEL, true)
    assertThat(descPage.map { it.fieldName to it.valueText }).containsExactly("9" to "19", "8" to "18", "7" to "17").inOrder()

    // Paged primitive array reads must never populate fetchedFieldsList or query forward references.
    assertThat(arrayObj.fetchedFieldsList).isNull()
    verify(mockCaptureObject, never()).getReferencesBulk(anyList(), anyBoolean(), anyBoolean())
  }

  @Test
  fun testObjectArrayPagedAndAllNullSafety() {
    val arrayId = 900L
    val arrayClassEntry = ClassEntry(30L, 0L, "java.lang.Object[]", 1)

    // All-null Object[10_000_000] (hasReferences = false) must report 0 fields and never materialize placeholders.
    val allNullData =
      TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder()
        .setId(arrayId + 1)
        .setTypeId(30L)
        .setHeapName("app")
        .setArrayLength(10_000_000L)
        .setHasReferences(false)
        .build()
    val allNullObj = TraceProcessorHeapDumpInstanceObject(arrayClassEntry, allNullData, ValueObject.ValueType.ARRAY, mockCaptureObject)
    assertThat(allNullObj.fieldCount).isEqualTo(0)
    assertThat(allNullObj.getFields(0, 100, CaptureObject.InstanceAttribute.RETAINED_SIZE, true)).isEmpty()
    assertThat(allNullObj.fields).isEmpty()

    // Non-empty Object[] paginates and sorts without mutating fetchedForwardReferences or issuing N+1 lookups.
    val arrayData =
      TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder()
        .setId(arrayId)
        .setTypeId(30L)
        .setHeapName("app")
        .setHasReferences(true)
        .build()
    val smallTarget =
      TraceProcessorHeapDumpInstanceObject(
        sampleClassEntry,
        TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder().setId(2001L).setTypeId(10L).setRetainedSize(10L).build(),
        ValueObject.ValueType.OBJECT,
        mockCaptureObject,
      )
    val largeTarget =
      TraceProcessorHeapDumpInstanceObject(
        sampleClassEntry,
        TraceProcessor.HeapDumpInstancesResult.InstanceData.newBuilder().setId(2002L).setTypeId(10L).setRetainedSize(999L).build(),
        ValueObject.ValueType.OBJECT,
        mockCaptureObject,
      )
    `when`(mockCaptureObject.findInstanceObjectByIdCached(2001L)).thenReturn(smallTarget)
    `when`(mockCaptureObject.findInstanceObjectByIdCached(2002L)).thenReturn(largeTarget)
    val refsResult =
      TraceProcessor.GetReferencesResult.newBuilder()
        .addReference(
          TraceProcessor.GetReferencesResult.ReferenceData.newBuilder().setOwnerId(arrayId).setOwnedId(2001L).setFieldName("[0]").setArrayIndex(-1)
        )
        .addReference(
          TraceProcessor.GetReferencesResult.ReferenceData.newBuilder().setOwnerId(arrayId).setOwnedId(2002L).setFieldName("[1]").setArrayIndex(-1)
        )
        .addReference(
          TraceProcessor.GetReferencesResult.ReferenceData.newBuilder().setOwnerId(arrayId).setOwnedId(1003L).setFieldName("[2]").setArrayIndex(-1)
        )
        .build()
    `when`(mockCaptureObject.getReferencesBulk(listOf(arrayId), true, false)).thenReturn(refsResult)
    `when`(mockCaptureObject.getInstancesByIds(anyList())).thenReturn(emptyList())

    val arrayObj = TraceProcessorHeapDumpInstanceObject(arrayClassEntry, arrayData, ValueObject.ValueType.ARRAY, mockCaptureObject)
    assertThat(arrayObj.hasPagedFields()).isTrue()
    assertThat(arrayObj.fieldCount).isEqualTo(1) // sentinel before first page fetch

    val retainedPage = arrayObj.getFields(0, 2, CaptureObject.InstanceAttribute.RETAINED_SIZE, true)
    assertThat(retainedPage.map { it.fieldName to it.retainedSize }).containsExactly("1" to 999L, "0" to 10L).inOrder()
    assertThat(arrayObj.fieldCount).isEqualTo(3)

    val labelDescPage = arrayObj.getFields(0, 2, CaptureObject.InstanceAttribute.LABEL, true)
    assertThat(labelDescPage.map { it.fieldName }).containsExactly("2", "1").inOrder()

    assertThat(arrayObj.fetchedForwardReferences).isFalse()
    assertThat(arrayObj.fetchedFieldsList).isNull()
    // Unresolved owned IDs must not trigger N+1 findInstanceObjectById calls.
    verify(mockCaptureObject, never()).findInstanceObjectById(anyLong())
  }
}
