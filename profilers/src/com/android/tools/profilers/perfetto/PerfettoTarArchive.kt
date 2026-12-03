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
package com.android.tools.profilers.perfetto

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Objects
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.archivers.tar.TarFile
import org.apache.commons.compress.archivers.tar.TarUtils

/**
 * Helpers for reading POSIX/GNU TAR archives produced by Perfetto `traceconv bundle`, which packages a trace alongside `deobfuscation.pb`
 * and/or `symbols.pb`.
 */
internal object PerfettoTarArchive {
  private const val TAR_BLOCK_SIZE = 512

  /**
   * Returns true if [channel] starts with a valid POSIX/GNU TAR header (8-byte ustar magic and valid header checksum). Uses positional
   * reads so [channel]'s position stays untouched at 0 for non-TAR callers.
   */
  fun isTarHeader(channel: FileChannel): Boolean {
    if (channel.size() < TAR_BLOCK_SIZE) return false
    val header = ByteArray(TAR_BLOCK_SIZE)
    val buffer = ByteBuffer.wrap(header)
    var offset = 0L
    while (buffer.hasRemaining()) {
      val bytesRead = channel.read(buffer, offset)
      if (bytesRead < 0) return false
      offset += bytesRead
    }
    return TarArchiveInputStream.matches(header, header.size) && hasValidChecksum(header)
  }

  /**
   * Opens the TAR archive backed by [channel] and passes a lazy [Sequence] of O(1)-seekable bounded [InputStream]s for each non-empty,
   * non-hidden regular file entry to [block]. Closes [channel] via [TarFile.use].
   */
  fun <R> useRegularEntries(channel: FileChannel, block: (Sequence<InputStream>) -> R): R {
    val tarFile =
      try {
        TarFile(channel)
      } catch (e: IllegalArgumentException) {
        throw IOException("Invalid TAR archive", e)
      }
    return tarFile.use { archive ->
      val fileSize = channel.size()
      val entries =
        archive.entries
          .asSequence()
          .filter { isRegularFile(it) && it.size > 0L && !isHiddenArchivePath(it.name) }
          .map { entry ->
            val offset = entry.dataOffset
            val size = entry.size
            if (offset < 0L || offset > fileSize - size) {
              throw IOException("Truncated TAR entry: ${entry.name}")
            }
            SeekableBoundedInputStream(channel, offset, size)
          }
      block(entries)
    }
  }

  private fun hasValidChecksum(header: ByteArray): Boolean =
    try {
      TarUtils.verifyCheckSum(header)
    } catch (_: IllegalArgumentException) {
      false
    }

  /**
   * Returns true if [entry] is a regular non-sparse file. [TarArchiveEntry.isFile] also returns true for symlinks, hardlinks, FIFOs,
   * device nodes, and sparse files.
   */
  private fun isRegularFile(entry: TarArchiveEntry): Boolean =
    (entry.linkFlag == TarConstants.LF_NORMAL || entry.linkFlag == TarConstants.LF_OLDNORM) && !entry.isSparse

  /** Returns true if any `/`-separated segment of [name] starts with `.` (excluding `.` and `..`), matching Perfetto's archive reader. */
  private fun isHiddenArchivePath(name: String): Boolean =
    name.split('/').any { segment -> segment.startsWith(".") && segment != "." && segment != ".." }

  /**
   * Bounded [InputStream] over `[offset, offset + size)` of [channel] using positional reads so [skip] runs in O(1) without mutating
   * [channel]'s position or closing [channel].
   */
  private class SeekableBoundedInputStream(private val channel: FileChannel, offset: Long, size: Long) : InputStream() {
    private var position = offset
    private val end = offset + size
    private val singleByte = ByteArray(1)

    override fun read(): Int = if (read(singleByte, 0, 1) == -1) -1 else singleByte[0].toInt() and 0xFF

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      Objects.checkFromIndexSize(off, len, b.size)
      if (len == 0) return 0
      if (position >= end) return -1
      val toRead = minOf(len.toLong(), end - position).toInt()
      val bytesRead = channel.read(ByteBuffer.wrap(b, off, toRead), position)
      if (bytesRead > 0) {
        position += bytesRead
      }
      return bytesRead
    }

    override fun skip(n: Long): Long {
      if (n <= 0L || position >= end) return 0L
      val skipped = minOf(n, end - position)
      position += skipped
      return skipped
    }
  }
}
