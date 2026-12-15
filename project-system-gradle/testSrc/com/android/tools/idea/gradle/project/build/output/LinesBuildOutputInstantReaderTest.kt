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
package com.android.tools.idea.gradle.project.build.output

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LinesBuildOutputInstantReaderTest {

  @Test
  fun readsLinesInOrderAndReturnsNullAtEof() {
    val reader = LinesBuildOutputInstantReader(listOf("a", "b", "c"), "parentId")

    assertThat(reader.parentEventId).isEqualTo("parentId")
    assertThat(reader.currentIndex).isEqualTo(-1)
    assertThat(reader.readLine()).isEqualTo("a")
    assertThat(reader.currentIndex).isEqualTo(0)
    assertThat(reader.readLine()).isEqualTo("b")
    assertThat(reader.currentIndex).isEqualTo(1)
    assertThat(reader.readLine()).isEqualTo("c")
    assertThat(reader.currentIndex).isEqualTo(2)
    assertThat(reader.readLine()).isNull()
    assertThat(reader.currentIndex).isEqualTo(2)
    assertThat(reader.readLine()).isNull()
    assertThat(reader.currentIndex).isEqualTo(2)
  }

  @Test
  fun pushBackAfterEofReplaysLastLine() {
    val reader = LinesBuildOutputInstantReader(listOf("a", "b"), "parentId")

    assertThat(reader.readLine()).isEqualTo("a")
    assertThat(reader.readLine()).isEqualTo("b")
    assertThat(reader.readLine()).isNull()

    reader.pushBack()

    assertThat(reader.readLine()).isEqualTo("b")
    assertThat(reader.readLine()).isNull()
  }

  @Test
  fun pushBackAfterMultipleEofReadsStillReplaysLastLines() {
    val reader = LinesBuildOutputInstantReader(listOf("a", "b"), "parentId")

    assertThat(reader.readLine()).isEqualTo("a")
    assertThat(reader.readLine()).isEqualTo("b")
    assertThat(reader.readLine()).isNull()
    assertThat(reader.readLine()).isNull()
    assertThat(reader.readLine()).isNull()

    reader.pushBack(2)

    assertThat(reader.readLine()).isEqualTo("a")
    assertThat(reader.readLine()).isEqualTo("b")
    assertThat(reader.readLine()).isNull()
  }

  @Test
  fun pushBackMidStreamAndZeroIsNoOp() {
    val reader = LinesBuildOutputInstantReader(listOf("a", "b", "c"), "parentId")

    assertThat(reader.readLine()).isEqualTo("a")
    assertThat(reader.readLine()).isEqualTo("b")

    reader.pushBack(0)
    reader.pushBack(-1)
    assertThat(reader.readLine()).isEqualTo("c")

    reader.pushBack(2)
    assertThat(reader.readLine()).isEqualTo("b")
    assertThat(reader.readLine()).isEqualTo("c")
    assertThat(reader.readLine()).isNull()
  }

  @Test
  fun pushBackPastStartClampsToBeginning() {
    val reader = LinesBuildOutputInstantReader(listOf("a", "b"), "parentId")

    reader.pushBack()
    assertThat(reader.currentIndex).isEqualTo(-1)
    assertThat(reader.readLine()).isEqualTo("a")

    reader.pushBack(10)
    assertThat(reader.currentIndex).isEqualTo(-1)
    assertThat(reader.readLine()).isEqualTo("a")
    assertThat(reader.readLine()).isEqualTo("b")
  }

  @Test
  fun emptyInputHandlesReadLineAndPushBack() {
    val reader = LinesBuildOutputInstantReader(emptyList(), "parentId")

    assertThat(reader.readLine()).isNull()
    assertThat(reader.currentIndex).isEqualTo(-1)

    reader.pushBack()
    assertThat(reader.currentIndex).isEqualTo(-1)
    assertThat(reader.readLine()).isNull()
  }

  @Test
  fun stringConstructorSplitsLinesOmittingEmptyStrings() {
    val reader = LinesBuildOutputInstantReader("first\n\nsecond\n", "parentId")

    assertThat(reader.readLine()).isEqualTo("first")
    assertThat(reader.readLine()).isEqualTo("second")
    assertThat(reader.readLine()).isNull()

    reader.pushBack()
    assertThat(reader.readLine()).isEqualTo("second")
    assertThat(reader.readLine()).isNull()
  }
}
