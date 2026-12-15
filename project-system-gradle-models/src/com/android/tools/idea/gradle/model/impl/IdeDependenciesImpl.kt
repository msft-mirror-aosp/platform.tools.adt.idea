/*
 * Copyright (C) 2020 The Android Open Source Project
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

import com.android.tools.idea.gradle.model.IdeDependenciesCore
import com.android.tools.idea.gradle.model.IdeDependencyCore
import java.io.Serializable

/**
 * We need a sealed interface so that the model classes pass validation, we can't use the [IdeDependenciesCore] interface as this is in a
 * different package. We still need other references to this interface within com.android.tools.idea.gradle.model
 */
sealed interface IdeDependenciesCoreImpl : IdeDependenciesCore, Serializable {
  override val dependencies: List<IdeDependencyCoreImpl>
}

data object ThrowingIdeDependencies : IdeDependenciesCoreImpl {
  override fun lookup(ref: Int): IdeDependencyCoreImpl {
    error("Should not be called")
  }

  override val dependencies: List<IdeDependencyCoreImpl>
    get() {
      error("Should not be called")
    }

  // Make sure the serialization always returns this singleton
  private fun readResolve(): Any = ThrowingIdeDependencies
}

data class IdeDependenciesCoreDirect(override val dependencies: List<IdeDependencyCoreImpl>) : IdeDependenciesCoreImpl, Serializable {
  // Transient and lazily computed so hash codes derived from JVM-specific enum identity hashes are never serialized across JVMs.
  @Transient private var cachedHashCode: Int = 0

  private fun computeHashCode() = dependencies.hashCode()

  override fun lookup(ref: Int): IdeDependencyCoreImpl = dependencies[ref]

  override fun hashCode(): Int {
    var result = cachedHashCode
    if (result == 0) {
      result = computeHashCode()
      cachedHashCode = result
    }
    return result
  }
}

fun IdeDependenciesCore.lookupAll(indexes: List<Int>?): List<IdeDependencyCoreImpl>? {
  return indexes?.map { this.lookup(it) as IdeDependencyCoreImpl }
}

data class IdeDependenciesCoreRef(
  val referee: IdeDependenciesCoreDirect,
  val index: Int,
  override val dependencies: List<IdeDependencyCoreImpl> = transitiveClosure(referee.lookup(index), referee),
) : IdeDependenciesCoreImpl, Serializable {
  // Transient and lazily computed so hash codes derived from JVM-specific enum identity hashes are never serialized across JVMs.
  @Transient private var cachedHashCode: Int = 0

  // Just use dependencies as the other two fields are used to derive it
  private fun computeHashCode() = dependencies.hashCode()

  override fun lookup(ref: Int): IdeDependencyCoreImpl = referee.lookup(ref)

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false

    other as IdeDependenciesCoreRef

    return dependencies == other.dependencies
  }

  override fun hashCode(): Int {
    var result = cachedHashCode
    if (result == 0) {
      result = computeHashCode()
      cachedHashCode = result
    }
    return result
  }
}

fun transitiveClosure(rootDependency: IdeDependencyCore, classpath: IdeDependenciesCoreDirect): List<IdeDependencyCoreImpl> {
  val result = LinkedHashSet<IdeDependencyCoreImpl>()
  val queue = ArrayDeque(classpath.lookupAll(rootDependency.dependencies).orEmpty())
  while (queue.isNotEmpty()) {
    val value = queue.removeFirst()
    if (result.contains(value)) continue
    result.add(value)
    queue.addAll(classpath.lookupAll(value.dependencies).orEmpty())
  }

  return result.toList()
}

fun throwingIdeDependencies(): IdeDependenciesCoreImpl {
  return ThrowingIdeDependencies
}
