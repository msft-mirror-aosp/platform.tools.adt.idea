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
package com.android.tools.idea.diagnostics.hprof

import java.io.DataOutputStream
import java.io.OutputStream
import java.lang.ref.Reference
import java.lang.ref.WeakReference
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HProfBuilderTest {

  /**
   * After a GC, cleared references stay linked through `Reference.discovered` until the reference handler thread processes them. The link
   * can lead to unrelated references anywhere in the JVM (e.g. `jdk.internal.util.WeakReferenceKey`), so the builder must not follow it.
   */
  @Test
  fun testReferenceDiscoveredFieldIsNotFollowed() {
    val target = Any()
    val discoveredTarget = Any()
    val ref = WeakReference(target)
    val discoveredRef = WeakReference(discoveredTarget)

    val discoveredField = Reference::class.java.getDeclaredField("discovered").apply { isAccessible = true }
    discoveredField.set(ref, discoveredRef)
    try {
      var targetVisited = false
      var discoveredVisited = false
      HProfBuilder(DataOutputStream(OutputStream.nullOutputStream())) { null }
        .apply {
          setObjectFilter { o ->
            if (o === target) targetVisited = true
            if (o === discoveredRef) discoveredVisited = true
            HProfBuilder.FilterResult.INCLUDE_REFERENCES_AND_INSTANCE
          }
          addObject(ref)
        }
      assertTrue("HProfBuilder should still visit Reference.referent", targetVisited)
      assertFalse("HProfBuilder must not follow Reference.discovered", discoveredVisited)
    } finally {
      discoveredField.set(ref, null)
      Reference.reachabilityFence(target)
      Reference.reachabilityFence(discoveredTarget)
    }
  }
}
