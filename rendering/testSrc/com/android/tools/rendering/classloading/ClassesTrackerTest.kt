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
package com.android.tools.rendering.classloading

import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Test

class ClassesTrackerTest {
  @After
  fun tearDown() {
    ClassesTracker.clear(REF)
    ClassesTracker.clear(OTHER_REF)
  }

  @Test
  fun getClassesReturnsSnapshotThatLaterChangesDoNotAffect() {
    ClassesTracker.trackClass(REF, "com/example/A")
    val beforeTrack = ClassesTracker.getClasses(REF)
    ClassesTracker.trackClass(REF, "com/example/B")
    val beforeClear = ClassesTracker.getClasses(REF)

    ClassesTracker.clear(REF)
    ClassesTracker.trackClass(REF, "com/example/C")

    assertThat(beforeTrack).containsExactly("com/example/A")
    assertThat(beforeClear).containsExactly("com/example/A", "com/example/B")
    assertThat(ClassesTracker.getClasses(REF)).containsExactly("com/example/C")
  }

  @Test
  fun clearOnlyRemovesClassesOfItsReference() {
    ClassesTracker.trackClass(REF, "com/example/A")
    ClassesTracker.trackClass(OTHER_REF, "com/example/B")

    ClassesTracker.clear(REF)

    assertThat(ClassesTracker.getClasses(REF)).isEmpty()
    assertThat(ClassesTracker.getClasses(OTHER_REF)).containsExactly("com/example/B")
  }

  @Test
  fun concurrentTrackingRecordsEveryClass() {
    val threads = 8
    val classesPerThread = 2_000
    val executor = Executors.newFixedThreadPool(threads)
    val start = CountDownLatch(1)
    try {
      val futures =
        (0 until threads).map { thread ->
          executor.submit {
            start.await()
            for (i in 0 until classesPerThread) {
              ClassesTracker.trackClass(REF, "com/example/C${thread}_$i")
              // Readers and other references must not corrupt the tracked classes or throw ConcurrentModificationException.
              if (i % 50 == 0) ClassesTracker.getClasses(REF)
              ClassesTracker.trackClass(OTHER_REF, "com/example/D$i")
              ClassesTracker.clear(OTHER_REF)
            }
          }
        }
      start.countDown()
      futures.forEach { it.get(30, TimeUnit.SECONDS) }
    } finally {
      executor.shutdownNow()
    }

    assertThat(ClassesTracker.getClasses(REF)).hasSize(threads * classesPerThread)
  }

  private companion object {
    const val REF = "ClassesTrackerTest"
    const val OTHER_REF = "ClassesTrackerTest.other"
  }
}
