/*
 * Copyright (C) 2024 The Android Open Source Project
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

import java.util.concurrent.ConcurrentHashMap

/**
 * Records the classes whose code ran, as reported by [CodeExecutionTrackerTransform].
 *
 * User code can run on several threads at the same time (for example the render thread and coroutine dispatchers), so the classes are kept
 * in concurrent collections. [trackClass] runs at every method call and field access of user code, so it does not lock once a class is
 * recorded.
 */
object ClassesTracker {
  /**
   * Keeps track of used classes. Since [ClassesTracker] is a global object we need a way to distinguish usage of classes in different
   * classloaders. The key allows to do that given every classloader passes a unique reference value as a key.
   */
  private val refToClasses = ConcurrentHashMap<String, ConcurrentHashMap.KeySetView<String, Boolean>>()

  /** Records usage of class [className] by the reference [ref]. */
  @JvmStatic
  fun trackClass(ref: String, className: String) {
    if (refToClasses[ref]?.contains(className) == true) return
    // compute is atomic with clear, so a class is never added to the set of a reference that was just cleared.
    refToClasses.compute(ref) { _, classes -> (classes ?: ConcurrentHashMap.newKeySet()).apply { add(className) } }
  }

  /** Returns a copy of the classes recorded for [ref], which later calls to [trackClass] and [clear] do not change. */
  @JvmStatic
  fun getClasses(ref: String): Set<String> {
    // Copy with the HashSet constructor, which iterates over the whole set, unlike `toSet()` that reads a single element when the size is
    // 1, which may not be the first one any more if another class was added meanwhile.
    return refToClasses[ref]?.let { HashSet(it) } ?: emptySet()
  }

  @JvmStatic
  fun clear(ref: String) {
    refToClasses.remove(ref)
  }
}
