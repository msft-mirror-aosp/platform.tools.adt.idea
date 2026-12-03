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
package com.android.ide.gradle.model.builder

import java.io.Serializable
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.IdentityHashMap
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.artifacts.DependencySubstitutions
import org.gradle.api.artifacts.component.ComponentSelector
import org.gradle.tooling.provider.model.ToolingModelBuilder

/**
 * Collects explicit `dependencySubstitution` rules declared on an included build by replaying its registered
 * `Action<DependencySubstitutions>` (from `GradleInternal.getOwner().getRegisteredDependencySubstitutions()`) against a recording [Proxy].
 * Only reads the current build's own `BuildState`, so it is safe under Project Isolation and does not trigger dependency resolution.
 */
class IncludedBuildSubstitutionsModelBuilder : ToolingModelBuilder {
  override fun canBuild(modelName: String): Boolean = modelName == IncludedBuildSubstitutions::class.java.name

  override fun buildAll(modelName: String, project: Project): Any {
    check(canBuild(modelName)) { "Unexpected model name requested: $modelName" }

    return try {
      // Only IncludedBuildState exposes getRegisteredDependencySubstitutions(). On nested/included builds (gradle.parent != null),
      // fail closed to DYNAMIC_FAILURE_FALLBACK if internal Gradle APIs are missing or return null; on the root build, return empty.
      val fallback = if (project.gradle.parent != null) IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK else EMPTY_SUBSTITUTIONS
      val owner = invokePublicNoArgMethod(project.gradle, "getOwner") ?: return fallback
      val rawAction = invokePublicNoArgMethod(owner, "getRegisteredDependencySubstitutions") ?: return fallback
      val registeredAction = rawAction as? Action<*> ?: return IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK

      recordSubstitutions(registeredAction)
    } catch (_: Throwable) {
      // Never fail sync on reflection or linkage errors for this optional model; disable cross-build propagation for this build.
      IncludedBuildSubstitutionsImpl.DYNAMIC_FAILURE_FALLBACK
    }
  }

  private fun recordSubstitutions(registeredAction: Action<*>): IncludedBuildSubstitutionsImpl {
    val recorder = DependencySubstitutionsRecorder()
    val proxy = recorder.createDependencySubstitutionsProxy()

    @Suppress("UNCHECKED_CAST") val typedAction = registeredAction as Action<DependencySubstitutions>
    return try {
      typedAction.execute(proxy)
      recorder.build()
    } catch (_: Throwable) {
      // Never fail sync if custom imperative code or binary incompatibility in the substitution block throws against the proxy.
      recorder.buildWithDynamicFailureFallback()
    }
  }

  private fun invokePublicNoArgMethod(target: Any, methodName: String): Any? {
    val method = findPublicNoArgMethod(target.javaClass, methodName) ?: return null
    return method.invoke(target)
  }

  // Searches public classes/interfaces to avoid IllegalAccessException on package-private or anonymous runtime types.
  private fun findPublicNoArgMethod(clazz: Class<*>, methodName: String): Method? {
    var current: Class<*>? = clazz
    while (current != null) {
      if (Modifier.isPublic(current.modifiers)) {
        try {
          val method = current.getMethod(methodName)
          if (Modifier.isPublic(method.declaringClass.modifiers)) return method
        } catch (_: NoSuchMethodException) {}
      }
      for (iface in current.interfaces) {
        val found = findPublicNoArgMethod(iface, methodName)
        if (found != null) return found
      }
      current = current.superclass
    }
    return null
  }

  companion object {
    private val EMPTY_SUBSTITUTIONS =
      IncludedBuildSubstitutionsImpl(
        hasExplicitSubstitutions = false,
        explicitSubstitutions = emptyList(),
        hasDynamicRules = false,
      )
  }
}

/** Records calls against [DependencySubstitutions] via dynamic [Proxy] instances to stay binary-compatible across Gradle versions. */
private class DependencySubstitutionsRecorder {
  private sealed class RecordedSelector {
    data class Module(val group: String, val name: String, val version: String?) : RecordedSelector()

    data class Project(val projectPath: String) : RecordedSelector()
  }

  // Identity-keyed so reused selector variables resolve cleanly across multiple rules.
  private val selectors = IdentityHashMap<ComponentSelector, RecordedSelector>()
  private val explicitSubstitutions = ArrayList<ExplicitDependencySubstitution>()
  private var hasExplicitSubstitutions = false
  private var hasDynamicRules = false

  fun build(): IncludedBuildSubstitutionsImpl =
    IncludedBuildSubstitutionsImpl(
      hasExplicitSubstitutions = hasExplicitSubstitutions,
      explicitSubstitutions = ArrayList(explicitSubstitutions),
      hasDynamicRules = hasDynamicRules,
    )

  fun buildWithDynamicFailureFallback(): IncludedBuildSubstitutionsImpl =
    IncludedBuildSubstitutionsImpl(
      hasExplicitSubstitutions = true,
      explicitSubstitutions = ArrayList(explicitSubstitutions),
      hasDynamicRules = true,
    )

  fun createDependencySubstitutionsProxy(): DependencySubstitutions {
    val handler = InvocationHandler { proxy, method, args ->
      when (method.name) {
        "equals" -> proxy === args?.getOrNull(0)
        "hashCode" -> System.identityHashCode(proxy)
        "toString" -> "IncludedBuildSubstitutionsRecorder"
        // module("group:name[:version]"): records external Maven coordinates (version optional, group may be empty).
        "module" -> {
          val notation = args?.getOrNull(0)?.toString().orEmpty()
          val selectorProxy = createSelectorProxy("module($notation)")
          parseModuleNotation(notation)?.let { selectors[selectorProxy] = it }
          selectorProxy
        }
        // project(":path"): records a Gradle project path within this included build (e.g. ":" or ":lib").
        "project" -> {
          val projectPath = args?.getOrNull(0)?.toString().orEmpty()
          val selectorProxy = createSelectorProxy("project($projectPath)")
          if (projectPath.isNotEmpty()) {
            selectors[selectorProxy] = RecordedSelector.Project(projectPath)
          }
          selectorProxy
        }
        // variant(selector) { ... }: unwrap to preserve the inner module/project selector without running the details lambda.
        "variant" -> (args?.getOrNull(0) as? ComponentSelector) ?: createSelectorProxy("variant")
        // platform(selector): shorthand for variant(selector) { platform() } (BOMs); unwrap to preserve the inner selector.
        "platform" -> (args?.getOrNull(0) as? ComponentSelector) ?: createSelectorProxy("platform")
        // substitute(source): starts a declarative rule; returns a fluent Substitution proxy for .using(...) / modifiers.
        "substitute" -> {
          val sourceSelector = (args?.getOrNull(0) as? ComponentSelector)?.let(selectors::get)
          createSubstitutionProxy(sourceSelector)
        }
        // all { ... }: imperative rule; cannot be statically enumerated and always disables default auto-substitution in Gradle.
        "all" -> {
          hasExplicitSubstitutions = true
          hasDynamicRules = true
          proxy
        }
        else -> defaultReturnValue(method, proxy)
      }
    }
    return Proxy.newProxyInstance(
      DependencySubstitutions::class.java.classLoader,
      arrayOf(DependencySubstitutions::class.java),
      handler,
    ) as DependencySubstitutions
  }

  private fun createSubstitutionProxy(sourceSelector: RecordedSelector?): DependencySubstitutions.Substitution {
    val handler = InvocationHandler { proxy, method, args ->
      when (method.name) {
        "equals" -> proxy === args?.getOrNull(0)
        "hashCode" -> System.identityHashCode(proxy)
        "toString" -> "SubstitutionRecorder($sourceSelector)"
        // .using(target) / legacy .with(target) (Gradle < 8.0) — matches Gradle's rulesMayAddProjectDependency():
        // - module -> project: disables default auto-substitution and records the explicit mapping.
        // - project -> module / project -> project: disables default auto-substitution (no module -> project mapping).
        // - module -> module: no project involved, so default auto-substitution stays enabled.
        "using",
        "with" -> {
          val targetSelector = (args?.getOrNull(0) as? ComponentSelector)?.let(selectors::get)
          val projectInvolved = sourceSelector is RecordedSelector.Project || targetSelector is RecordedSelector.Project
          if (projectInvolved) {
            hasExplicitSubstitutions = true
          }
          if (sourceSelector is RecordedSelector.Module && targetSelector is RecordedSelector.Project) {
            explicitSubstitutions.add(
              ExplicitDependencySubstitutionImpl(
                group = sourceSelector.group,
                name = sourceSelector.name,
                version = sourceSelector.version,
                targetProjectPath = targetSelector.projectPath,
              )
            )
          }
          if (method.returnType == Void.TYPE) null else proxy
        }
        // Fluent modifiers (can be chained before or after .using(...)).
        "because",
        "withClassifier",
        "withoutClassifier",
        "withoutArtifactSelectors" -> proxy
        else -> defaultReturnValue(method, proxy)
      }
    }
    return Proxy.newProxyInstance(
      DependencySubstitutions.Substitution::class.java.classLoader,
      arrayOf(DependencySubstitutions.Substitution::class.java),
      handler,
    ) as DependencySubstitutions.Substitution
  }

  private fun createSelectorProxy(displayName: String): ComponentSelector {
    val handler = InvocationHandler { proxy, method, args ->
      when (method.name) {
        "equals" -> proxy === args?.getOrNull(0)
        "hashCode" -> System.identityHashCode(proxy)
        "toString",
        "getDisplayName" -> displayName
        "matchesStrictly" -> false
        // @NonNull collection getters on ComponentSelector.
        "getRequestedCapabilities" -> emptyList<Any>()
        "getCapabilitySelectors" -> emptySet<Any>()
        else -> defaultReturnValue(method, proxy)
      }
    }
    return Proxy.newProxyInstance(
      ComponentSelector::class.java.classLoader,
      arrayOf(ComponentSelector::class.java),
      handler,
    ) as ComponentSelector
  }

  // Parses "group:name[:version]" (allowing empty group or trailing colon).
  private fun parseModuleNotation(notation: String): RecordedSelector.Module? {
    val parts = notation.split(':')
    if (parts.size !in 2..3) return null
    val group = parts[0].trim()
    val name = parts[1].trim()
    if (name.isEmpty()) return null
    val version = parts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
    return RecordedSelector.Module(group = group, name = name, version = version)
  }

  // Returns selfProxy for fluent methods and zero/false defaults for primitives to avoid unboxing NPEs.
  private fun defaultReturnValue(method: Method, selfProxy: Any): Any? {
    val returnType = method.returnType
    return when {
      returnType == Void.TYPE -> null
      returnType.isInstance(selfProxy) -> selfProxy
      returnType == Boolean::class.javaPrimitiveType -> false
      returnType == Int::class.javaPrimitiveType -> 0
      returnType == Long::class.javaPrimitiveType -> 0L
      returnType == Double::class.javaPrimitiveType -> 0.0
      returnType == Float::class.javaPrimitiveType -> 0f
      returnType == Short::class.javaPrimitiveType -> 0.toShort()
      returnType == Byte::class.javaPrimitiveType -> 0.toByte()
      returnType == Char::class.javaPrimitiveType -> '\u0000'
      else -> null
    }
  }
}

/** Explicit `dependencySubstitution` rules declared on an included build. */
interface IncludedBuildSubstitutions {
  /**
   * Whether this build declared any substitution involving `project(...)` or an `all { ... }` rule (matching Gradle's
   * `rulesMayAddProjectDependency()`). When `true`, Gradle disables default `(group, name)` auto-substitution for the entire included
   * build.
   */
  val hasExplicitSubstitutions: Boolean

  /** Static `module(...)` -> `project(...)` substitutions declared on this build. */
  val explicitSubstitutions: List<ExplicitDependencySubstitution>

  /** Whether an imperative `all { ... }` rule was registered, or replay failed unexpectedly. */
  val hasDynamicRules: Boolean
}

/** A single static `module("group:name[:version]")` -> `project(":path")` substitution rule. */
interface ExplicitDependencySubstitution {
  val group: String
  val name: String

  /** Exact version constraint, or `null` when versionless. */
  val version: String?

  /** Target Gradle project path within this included build (e.g. `":"` or `":lib"`). */
  val targetProjectPath: String
}

data class IncludedBuildSubstitutionsImpl(
  override val hasExplicitSubstitutions: Boolean,
  override val explicitSubstitutions: List<ExplicitDependencySubstitution>,
  override val hasDynamicRules: Boolean,
) : IncludedBuildSubstitutions, Serializable {
  companion object {
    /**
     * Fallback returned when querying or replaying [IncludedBuildSubstitutions] fails unexpectedly. Marks the included build as having
     * dynamic explicit substitutions with no static mappings, disabling cross-build variant propagation so its libraries fall back to their
     * default variants without failing sync.
     */
    val DYNAMIC_FAILURE_FALLBACK: IncludedBuildSubstitutions =
      IncludedBuildSubstitutionsImpl(
        hasExplicitSubstitutions = true,
        explicitSubstitutions = emptyList(),
        hasDynamicRules = true,
      )
  }
}

data class ExplicitDependencySubstitutionImpl(
  override val group: String,
  override val name: String,
  override val version: String?,
  override val targetProjectPath: String,
) : ExplicitDependencySubstitution, Serializable
