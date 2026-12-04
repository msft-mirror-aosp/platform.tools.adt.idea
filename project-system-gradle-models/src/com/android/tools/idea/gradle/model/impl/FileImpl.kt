/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.gradle.model.impl

import java.io.File
import java.io.FileFilter
import java.io.FilenameFilter
import java.io.IOException
import java.net.URI

/** This is essentially a value class, but we don't want File as the backing field as it's not supported by the workspace model. */
@Suppress("FileEqualsUsage")
data class FileImpl(val pathString: String) : File(pathString) {
  // Workspace Model Kryo deserialization uses Objenesis (skipping constructors) and drops java.io.File's transient `prefixLength` field,
  // leaving it 0 so prefixLength-dependent methods (isAbsolute, getAbsolutePath, getParent, etc.) break after cache load. Reconstruct a
  // properly initialized File from pathString for those operations.
  private fun asFile(): File = File(pathString)

  override fun getName(): String = asFile().name

  override fun getParent(): String? = asFile().parent

  override fun getParentFile(): File? = asFile().parentFile

  override fun isAbsolute(): Boolean = asFile().isAbsolute

  override fun getAbsolutePath(): String = asFile().absolutePath

  override fun getAbsoluteFile(): File = asFile().absoluteFile

  @Throws(IOException::class) override fun getCanonicalPath(): String = asFile().canonicalPath

  @Throws(IOException::class) override fun getCanonicalFile(): File = asFile().canonicalFile

  override fun toURI(): URI = asFile().toURI()

  override fun listFiles(): Array<File>? = asFile().listFiles()

  override fun listFiles(filter: FilenameFilter?): Array<File>? {
    if (filter == null) return asFile().listFiles()
    return asFile().listFiles { _, name -> filter.accept(this, name) }
  }

  override fun listFiles(filter: FileFilter?): Array<File>? = asFile().listFiles(filter)

  override fun toString(): String = super.toString()

  // equals/hashCode is purposely delegated to super so FileImpl equals File.
  // This is to ensure compatibility where a File is used as a key (i.e. in a map) or an identifier.
  override fun equals(other: Any?) = super.equals(other)

  override fun hashCode() = super.hashCode()
}

fun File.toImpl() = FileImpl(path)

fun List<File>.toImpl() = map { it.toImpl() }

fun <T> Map<T, File>.toImpl() = mapValues { (key, value) -> value.toImpl() }
