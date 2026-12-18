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

import com.android.tools.profiler.perfetto.proto.TraceProcessor
import java.nio.ByteOrder
import java.util.AbstractList
import java.util.Locale

/** Represents an individual heap object instance fetched lazily on demand from Perfetto Trace Processor Daemon. */
class TraceProcessorHeapDumpInstanceObject(
  private val classEntry: ClassDb.ClassEntry,
  private val instance: TraceProcessor.HeapDumpInstancesResult.InstanceData,
  private val valueType: ValueObject.ValueType = ValueObject.ValueType.OBJECT,
  private val captureObject: HeapDumpCaptureObject,
  private val reverseReferences: List<TraceProcessor.GetReferencesResult.ReferenceData> = emptyList(),
  private val forwardReferences: List<TraceProcessor.GetReferencesResult.ReferenceData> = emptyList(),
) : InstanceObject {
  override fun getHeapId() = instance.heapName.standardHeapId()

  override fun getClassEntry() = classEntry

  override fun getName(): String {
    return ""
  }

  override fun getValueText(): String {
    val name =
      captureObject.getRepresentedClassId(instance.id)?.let { representedClassId ->
        "${captureObject.classDatabase.getEntry(representedClassId).simpleClassName}.class"
      } ?: classEntry.simpleClassName
    return String.format(Locale.US, "%s@%d (0x%x)", name, instance.id, instance.id)
  }

  override fun getToStringText() =
    when (valueType) {
      ValueObject.ValueType.STRING -> if (!instance.stringValue.isEmpty) "\"${instance.stringValue.toStringUtf8()}\"" else ""
      else -> ""
    }

  override fun getDepth() = instance.depth.toInt()

  override fun getNativeSize() = instance.nativeSize

  override fun getShallowSize() = instance.selfSize.toInt()

  override fun getRetainedNativeSize() = instance.retainedNativeSize

  override fun getRetainedSize() = instance.retainedSize

  override fun getValueType(): ValueObject.ValueType {
    if (captureObject.getRepresentedClassId(instance.id) != null) {
      return ValueObject.ValueType.CLASS
    }
    return valueType
  }

  internal var fetchedForwardReferences = false
  internal var fetchedReverseReferences = false
  internal val fetchedReferences: Boolean
    get() = fetchedForwardReferences && fetchedReverseReferences

  private val reverseReferencesList = mutableListOf<TraceProcessor.GetReferencesResult.ReferenceData>()
  private val forwardReferencesList = mutableListOf<TraceProcessor.GetReferencesResult.ReferenceData>()

  internal fun setReferences(
    forward: List<TraceProcessor.GetReferencesResult.ReferenceData>,
    reverse: List<TraceProcessor.GetReferencesResult.ReferenceData>,
  ) {
    forwardReferencesList.clear()
    forwardReferencesList.addAll(forward)
    reverseReferencesList.clear()
    reverseReferencesList.addAll(reverse)
    fetchedForwardReferences = true
    fetchedReverseReferences = true
  }

  internal fun setReverseReferences(reverse: List<TraceProcessor.GetReferencesResult.ReferenceData>) {
    reverseReferencesList.clear()
    reverseReferencesList.addAll(reverse)
    fetchedReverseReferences = true
  }

  private fun ensureForwardReferencesFetched() {
    if (fetchedForwardReferences) return
    fetchedForwardReferences = true

    if (forwardReferences.isNotEmpty()) {
      forwardReferencesList.addAll(forwardReferences)
      return
    }

    val result = captureObject.getReferencesBulk(listOf(instance.id), fetchForward = true, fetchReverse = false)

    result.referenceList.forEach { ref ->
      if (ref.ownerId == instance.id) {
        forwardReferencesList.add(ref)
      }
    }
  }

  private fun ensureReverseReferencesFetched() {
    if (fetchedReverseReferences) return
    fetchedReverseReferences = true

    if (reverseReferences.isNotEmpty()) {
      reverseReferencesList.addAll(reverseReferences)
      return
    }

    val result = captureObject.getReferencesBulk(listOf(instance.id), fetchForward = false, fetchReverse = true)

    result.referenceList.forEach { ref ->
      if (ref.ownedId == instance.id) {
        reverseReferencesList.add(ref)
      }
    }
  }

  private fun resolveMissingInstances(missingIds: List<Long>) {
    if (missingIds.isEmpty()) return
    val fetchedInstances = captureObject.getInstancesByIds(missingIds)
    fetchedInstances.forEach { inst ->
      if (captureObject.classDatabase.hasEntry(inst.typeId)) {
        val cls = captureObject.classDatabase.getEntry(inst.typeId)
        captureObject.getOrCreateTraceProcessorHeapDumpInstance(cls, inst)
      } else {
        val representedId = captureObject.syntheticToRepresentedClassMap[inst.typeId]
        if (representedId != null) {
          val representedEntry = captureObject.classDatabase.getEntry(representedId)
          captureObject.getOrCreateTraceProcessorHeapDumpInstance(representedEntry, inst)
        }
      }
    }
  }

  override fun getReferences(): List<ReferenceObject> {
    if (isRoot) return listOf()
    ensureReverseReferencesFetched()

    return object : AbstractList<ReferenceObject>() {
      private val groups by lazy { reverseReferencesList.groupBy { it.ownerId }.values.toList() }
      private val resolvedList: List<ReferenceObject> by lazy {
        val missingIds = groups.map { it.first().ownerId }.filter { captureObject.findInstanceObjectByIdCached(it) == null }
        resolveMissingInstances(missingIds)

        val prefetchedInstances = mutableListOf<TraceProcessorHeapDumpInstanceObject>()
        groups.forEach { refs ->
          (captureObject.findInstanceObjectByIdCached(refs.first().ownerId) as? TraceProcessorHeapDumpInstanceObject)?.let {
            prefetchedInstances.add(it)
          }
        }
        if (prefetchedInstances.isNotEmpty()) {
          captureObject.prefetchReverseReferences(prefetchedInstances)
        }

        groups.map { refs ->
          val ownerInst = captureObject.findInstanceObjectByIdCached(refs.first().ownerId)
          if (ownerInst != null) {
            val fieldNames = refs.map { ref ->
              if (ownerInst.valueType == ValueObject.ValueType.ARRAY) {
                ref.arrayIndexLabel()
              } else {
                ref.fieldName.substringAfterLast('.')
              }
            }
            ReferenceObject(fieldNames, ownerInst)
          } else {
            val placeholderEntry =
              if (captureObject.classDatabase.hasEntry(0)) captureObject.classDatabase.getEntry(0)
              else captureObject.classDatabase.registerClass(0, "Unknown")
            val placeholderInst = TraceProcessorHeapDumpInstance(captureObject, placeholderEntry, false, 0, 0)
            ReferenceObject(refs.map { it.fieldName }, placeholderInst)
          }
        }
      }

      override val size: Int
        get() = groups.size

      override fun get(index: Int): ReferenceObject {
        return resolvedList[index]
      }
    }
  }

  @Volatile var fetchedFieldsList: List<FieldObject>? = null
  @Volatile var preloadedPrimitiveFields: TraceProcessor.GetPrimitiveFieldsResult.InstancePrimitiveFields? = null
  @Volatile private var knownReferenceFieldCount: Int? = null

  val instanceId: Long
    get() = instance.id

  private val isPrimitiveArray: Boolean
    get() = valueType == ValueObject.ValueType.ARRAY && TraceProcessorMemoryUtil.isPrimitiveArray(classEntry.className)

  private val isObjectArray: Boolean
    get() = valueType == ValueObject.ValueType.ARRAY && !TraceProcessorMemoryUtil.isPrimitiveArray(classEntry.className)

  override fun hasPagedFields(): Boolean =
    fetchedFieldsList == null && (isPrimitiveArray || (isObjectArray && !fetchedForwardReferences && forwardReferences.isEmpty()))

  override fun getFieldCount(): Int {
    fetchedFieldsList?.let {
      return it.size
    }
    if (isPrimitiveArray) {
      return instance.arrayLength.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
    knownReferenceFieldCount?.let {
      return it
    }
    if (isObjectArray && forwardReferences.isNotEmpty()) {
      return forwardReferences.size
    }
    if (fetchedForwardReferences && isObjectArray) {
      return forwardReferencesList.size
    }
    val hasAny =
      instance.hasReferences ||
        (instance.hasPrimitiveFields && captureObject.isARTHeapDump) ||
        forwardReferences.isNotEmpty() ||
        forwardReferencesList.isNotEmpty()
    return if (hasAny) 1 else 0
  }

  private inner class PrimitiveFieldObject(
    private val fieldName: String,
    private val valType: ValueObject.ValueType,
    private val valText: String,
    private val size: Int,
    private val rawValue: Any? = null,
  ) : FieldObject {
    override fun getFieldName() = fieldName

    override fun getAsInstance() = null

    override fun getValue() = rawValue

    override fun getName() = fieldName

    override fun getValueType() = valType

    override fun getValueText() = valText

    override fun getToStringText() = ""

    override fun getDepth() = this@TraceProcessorHeapDumpInstanceObject.depth

    override fun getNativeSize() = 0L

    override fun getShallowSize() = size

    override fun getRetainedSize() = size.toLong()

    override fun getRetainedNativeSize() = 0L
  }

  private fun buildPlaceholderArrayFields(startIndex: Int, count: Int): MutableList<FieldObject> {
    val typeName = classEntry.className.substringBeforeLast("[]")
    val valType = TraceProcessorMemoryUtil.getValueType(typeName)
    val size = TraceProcessorMemoryUtil.getSize(typeName)
    val defaultValue = TraceProcessorMemoryUtil.getDefaultValue(typeName)
    val rawValue = TraceProcessorMemoryUtil.parseRawValue(typeName, defaultValue)
    val fields = ArrayList<FieldObject>(count)
    for (i in 0 until count) {
      fields.add(PrimitiveFieldObject("${startIndex + i}", valType, defaultValue, size, rawValue))
    }
    return fields
  }

  private fun decodePrimitiveArrayRange(
    instResult: TraceProcessor.GetPrimitiveFieldsResult.InstancePrimitiveFields?,
    startIndex: Int,
    count: Int,
  ): MutableList<FieldObject> {
    if (count <= 0) return mutableListOf()
    if (instResult == null || instResult.arrayBlob.isEmpty) {
      return buildPlaceholderArrayFields(startIndex, count)
    }
    val typeName = instResult.arrayType.ifEmpty { classEntry.className.substringBeforeLast("[]") }
    val valType = TraceProcessorMemoryUtil.getValueType(typeName)
    val elemSize = TraceProcessorMemoryUtil.getSize(typeName)
    val blobSize = instResult.arrayBlob.size().toLong()
    val byteStart = startIndex.toLong() * elemSize
    if (byteStart >= blobSize) return mutableListOf()
    val byteEnd = minOf(blobSize, byteStart + count.toLong() * elemSize)
    val buffer = instResult.arrayBlob.asReadOnlyByteBuffer().order(ByteOrder.LITTLE_ENDIAN)
    buffer.position(byteStart.toInt())
    buffer.limit(byteEnd.toInt())
    val elemCount = ((byteEnd - byteStart) / elemSize).toInt()
    val fields = ArrayList<FieldObject>(elemCount)
    var i = 0
    while (buffer.remaining() >= elemSize) {
      val (valueStr, rawValue) = TraceProcessorMemoryUtil.readPrimitiveElementFromBuffer(typeName, buffer)
      fields.add(PrimitiveFieldObject("${startIndex + i}", valType, valueStr, elemSize, rawValue))
      i++
    }
    return fields
  }

  private fun buildReferenceFieldObjects(refs: List<TraceProcessor.GetReferencesResult.ReferenceData>): List<FieldObject> {
    if (refs.isEmpty()) return emptyList()
    val missingIds = refs.map { it.ownedId }.filter { it >= 0L && captureObject.findInstanceObjectByIdCached(it) == null }.distinct()
    resolveMissingInstances(missingIds)

    val fields = ArrayList<FieldObject>(refs.size)
    refs.forEach { ref ->
      val targetInstance = if (ref.ownedId >= 0L) captureObject.findInstanceObjectByIdCached(ref.ownedId) else null
      val simpleName =
        if (valueType == ValueObject.ValueType.ARRAY) {
          ref.arrayIndexLabel()
        } else {
          ref.fieldName.substringAfterLast(".")
        }

      if (targetInstance != null) {
        fields.add(
          object : FieldObject {
            override fun getFieldName() = simpleName

            override fun getAsInstance() = targetInstance

            override fun getValue() = targetInstance

            override fun getName() = simpleName

            override fun getValueType() = targetInstance.valueType

            override fun getValueText() = "{${targetInstance.classEntry.simpleClassName}}"

            override fun getToStringText() = targetInstance.toStringText

            override fun getDepth() = targetInstance.depth

            override fun getNativeSize() = targetInstance.nativeSize

            override fun getShallowSize() = targetInstance.shallowSize

            override fun getRetainedSize() = targetInstance.retainedSize

            override fun getRetainedNativeSize() = targetInstance.retainedNativeSize
          }
        )
      } else {
        // Fallback for unresolved references to ensure fields.size matches getFieldCount().
        fields.add(PrimitiveFieldObject(simpleName, ValueObject.ValueType.OBJECT, "null", 0, null))
      }
    }
    return fields
  }

  // TODO(b/598420264): Push primitive array slicing and forward-reference pagination into trace_processor_shell SQL so subsequent pages
  // and sort toggles do not re-fetch full arrays from Trace Processor.
  override fun getFields(
    offset: Int,
    limit: Int,
    sortAttribute: CaptureObject.InstanceAttribute?,
    sortDescending: Boolean,
  ): List<FieldObject> {
    if (offset < 0 || limit <= 0) return emptyList()
    fetchedFieldsList?.let { cached ->
      if (offset >= cached.size) return emptyList()
      return cached.subList(offset, offset + minOf(limit, cached.size - offset))
    }

    if (isPrimitiveArray) {
      val totalLength = instance.arrayLength.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
      if (offset >= totalLength) return emptyList()
      val count = minOf(limit, totalLength - offset)
      val reverse = sortAttribute == CaptureObject.InstanceAttribute.LABEL && sortDescending
      val sliceStart = if (reverse) totalLength - offset - count else offset
      val instResult =
        preloadedPrimitiveFields
          ?: if (captureObject.isARTHeapDump) {
            captureObject.getPrimitiveFields(instance.id).instancesList.firstOrNull()
          } else {
            null
          }
      val fields = decodePrimitiveArrayRange(instResult, sliceStart, count)
      if (reverse) {
        fields.reverse()
      }
      return fields
    }

    if (isObjectArray && !fetchedForwardReferences && forwardReferences.isEmpty()) {
      if (!instance.hasReferences) {
        knownReferenceFieldCount = 0
        return emptyList()
      }
      val result = captureObject.getReferencesBulk(listOf(instance.id), fetchForward = true, fetchReverse = false)
      val allRefs = result.referenceList.filter { it.ownerId == instance.id }
      knownReferenceFieldCount = allRefs.size
      if (offset >= allRefs.size) return emptyList()
      if (sortAttribute == CaptureObject.InstanceAttribute.LABEL) {
        val sortedRefs =
          allRefs
            .sortedBy { ref -> ref.arrayIndexLabel().toIntOrNull() ?: 0 }
            .let { sorted -> if (sortDescending) sorted.reversed() else sorted }
        return buildReferenceFieldObjects(sortedRefs.drop(offset).take(limit))
      }
      val comparator =
        when (sortAttribute) {
          CaptureObject.InstanceAttribute.SHALLOW_SIZE -> compareBy<FieldObject> { it.shallowSize }
          CaptureObject.InstanceAttribute.NATIVE_SIZE -> compareBy { it.nativeSize }
          CaptureObject.InstanceAttribute.RETAINED_NATIVE_SIZE -> compareBy { it.retainedNativeSize }
          CaptureObject.InstanceAttribute.DEPTH -> compareBy { it.depth }
          else -> compareBy { it.retainedSize }
        }.let { if (sortDescending) it.reversed() else it }.thenBy { it.fieldName.toIntOrNull() ?: 0 }
      return buildReferenceFieldObjects(allRefs).sortedWith(comparator).drop(offset).take(limit)
    }

    return super.getFields(offset, limit, sortAttribute, sortDescending)
  }

  override fun getFields(): List<FieldObject> {
    fetchedFieldsList?.let {
      return it
    }
    if (!isPrimitiveArray) {
      ensureForwardReferencesFetched()
    } else {
      fetchedForwardReferences = true
    }
    val fields = mutableListOf<FieldObject>()

    val isARTHeapDump = captureObject.isARTHeapDump

    val primitiveFieldsResult =
      if (preloadedPrimitiveFields == null && isARTHeapDump) captureObject.getPrimitiveFields(instance.id) else null
    val instResult = preloadedPrimitiveFields ?: primitiveFieldsResult?.instancesList?.firstOrNull()

    if (instResult != null) {
      instResult.fieldList.forEach { primitiveField ->
        val simpleName = primitiveField.name.substringAfterLast(".")
        val typeName = primitiveField.typeName
        val valType = TraceProcessorMemoryUtil.getValueType(typeName)
        val valText = TraceProcessorMemoryUtil.getPrimitiveFieldText(typeName, primitiveField.value)
        val size = TraceProcessorMemoryUtil.getSize(typeName)
        val rawValue = TraceProcessorMemoryUtil.parseRawValue(typeName, primitiveField.value)
        fields.add(PrimitiveFieldObject(simpleName, valType, valText, size, rawValue))
      }

      if (!instResult.arrayBlob.isEmpty) {
        val totalCount =
          if (instance.arrayLength > 0) {
            instance.arrayLength.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
          } else {
            Int.MAX_VALUE
          }
        fields.addAll(decodePrimitiveArrayRange(instResult, 0, totalCount))
      } else if (isPrimitiveArray && instance.arrayLength > 0) {
        fields.addAll(buildPlaceholderArrayFields(0, instance.arrayLength.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()))
      }
    } else if (isPrimitiveArray && instance.arrayLength > 0) {
      fields.addAll(buildPlaceholderArrayFields(0, instance.arrayLength.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()))
    }

    val refsToProcess =
      if (valueType == ValueObject.ValueType.ARRAY) {
        // List elements in slot order rather than the order the daemon returned them.
        forwardReferencesList.sortedBy { ref -> ref.arrayIndexLabel().toIntOrNull() ?: 0 }
      } else {
        forwardReferencesList
      }

    fields.addAll(buildReferenceFieldObjects(refsToProcess))

    fetchedFieldsList = fields
    return fields
  }

  override fun getArrayObject(): ArrayObject? {
    if (valueType == ValueObject.ValueType.ARRAY && TraceProcessorMemoryUtil.isPrimitiveArray(classEntry.className)) {
      val primitiveFieldsResult = if (preloadedPrimitiveFields == null) captureObject.getPrimitiveFields(instance.id) else null
      val instResult = preloadedPrimitiveFields ?: primitiveFieldsResult?.instancesList?.firstOrNull() ?: return null
      if (instResult.arrayBlob.isEmpty) return null

      return object : ArrayObject {
        override fun getArrayElementType(): ValueObject.ValueType {
          // If it's a primitive array, valueType is ARRAY, but we need to return the element type
          val typeName = instResult.arrayType
          return TraceProcessorMemoryUtil.getValueType(typeName)
        }

        override fun getArrayLength(): Int = instance.arrayLength.toInt()

        override fun getAsByteArray(): ByteArray {
          val buffer = instResult.arrayBlob.asReadOnlyByteBuffer()
          // HPROF data in TraceProcessor primitive array blob is Big Endian
          buffer.order(ByteOrder.BIG_ENDIAN)
          val bytes = ByteArray(buffer.remaining())
          buffer.get(bytes)
          return bytes
        }

        override fun getAsCharArray(): CharArray {
          val buffer = instResult.arrayBlob.asReadOnlyByteBuffer()
          buffer.order(ByteOrder.BIG_ENDIAN)
          val chars = CharArray(buffer.remaining() / 2)
          buffer.asCharBuffer().get(chars)
          return chars
        }

        override fun getAsArray(): Array<Any>? = null
      }
    }
    return null
  }
}

/**
 * The slot this reference occupies in its owning array, as shown in the Fields and References tabs.
 *
 * Falls back to the index notation carried in the field name, e.g. "[0]", when the reference does not report an index of its own. A field
 * name without that notation is returned unchanged.
 */
private fun TraceProcessor.GetReferencesResult.ReferenceData.arrayIndexLabel(): String =
  if (arrayIndex >= 0) arrayIndex.toString() else fieldName.substringAfter("[").substringBefore("]")
