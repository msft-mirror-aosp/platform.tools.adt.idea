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
package com.android.tools.idea.apk.viewer.resources.arsc

import com.android.tools.apk.analyzer.BinaryXmlParser
import com.android.tools.idea.apk.viewer.resources.ResourcePackageData
import com.android.tools.idea.apk.viewer.resources.ResourceTableData
import com.android.tools.idea.apk.viewer.resources.ResourceTypeData
import com.google.devrel.gmscore.tools.apk.arsc.PackageChunk
import com.google.devrel.gmscore.tools.apk.arsc.ResourceFile
import com.google.devrel.gmscore.tools.apk.arsc.ResourceIdentifier
import com.google.devrel.gmscore.tools.apk.arsc.ResourceTableChunk
import com.google.devrel.gmscore.tools.apk.arsc.ResourceValue
import com.google.devrel.gmscore.tools.apk.arsc.ResourceValue.Type.STRING
import com.google.devrel.gmscore.tools.apk.arsc.StringPoolChunk
import com.google.devrel.gmscore.tools.apk.arsc.TypeChunk
import com.google.devrel.gmscore.tools.apk.arsc.TypeSpecChunk

/** [ResourceTableData] backed by a binary [ResourceFile] (`resources.arsc`). */
internal class ArscResourceTableData private constructor(override val packages: List<ResourcePackageData>) : ResourceTableData {
  companion object {
    @JvmStatic
    fun from(resourceFile: ResourceFile): ArscResourceTableData {
      val chunks = resourceFile.chunks
      require(chunks.isNotEmpty()) { "no chunks" }
      val resourceTableChunk = chunks[0] as? ResourceTableChunk ?: throw IllegalArgumentException("no res table chunk")
      val stringPool = resourceTableChunk.stringPool
      val packages = resourceTableChunk.packages.map { ArscResourcePackageData(it, stringPool) }
      return ArscResourceTableData(packages)
    }
  }
}

private class ArscResourcePackageData(
  private val packageChunk: PackageChunk,
  private val stringPool: StringPoolChunk,
) : ResourcePackageData {
  override val name: String
    get() = packageChunk.packageName

  override val types: List<ResourceTypeData> by lazy {
    packageChunk.typeSpecChunks.map { ArscResourceTypeData(stringPool, packageChunk, it) }
  }
}

private class ArscResourceTypeData(
  private val stringPool: StringPoolChunk,
  private val packageChunk: PackageChunk,
  private val typeSpecChunk: TypeSpecChunk,
) : ResourceTypeData {
  private val types: List<TypeChunk> by lazy { packageChunk.getTypeChunks(typeSpecChunk.id).toList() }

  override val name: String
    get() = typeSpecChunk.typeName

  override val resourceCount: Int
    get() = typeSpecChunk.resourceCount

  override val configurations: List<String> by lazy { types.map { it.configuration.toString() } }

  override fun getResourceId(resourceIndex: Int): String =
    ResourceIdentifier.create(packageChunk.id, typeSpecChunk.id, resourceIndex).asHexString()

  override fun getResourceName(resourceIndex: Int): String = types.firstNotNullOfOrNull { it.entries[resourceIndex]?.key() } ?: "unknown"

  override fun getValue(resourceIndex: Int, configIndex: Int): String {
    val entry = types[configIndex].entries[resourceIndex] ?: return ""
    entry.value()?.let {
      return formatValue(it)
    }
    entry.values()?.let { values ->
      return values.values.joinToString(", ") { formatValue(it) }
    }
    return "?"
  }

  private fun formatValue(value: ResourceValue): String =
    when (value.type() == STRING) {
      true -> stringPool.getString(value.data())
      false -> BinaryXmlParser.formatValue(value, stringPool)
    }
}
