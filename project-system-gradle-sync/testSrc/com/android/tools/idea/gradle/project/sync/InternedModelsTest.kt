/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.idea.gradle.project.sync

import com.android.builder.model.v2.ide.AndroidLibraryData
import com.android.builder.model.v2.ide.Edge
import com.android.builder.model.v2.ide.Library
import com.android.builder.model.v2.ide.LibraryInfo
import com.android.builder.model.v2.ide.LibraryType
import com.android.builder.model.v2.ide.ProjectInfo
import com.android.ide.common.gradle.Component
import com.android.ide.common.repository.AgpVersion
import com.android.tools.idea.gradle.model.ClasspathType
import com.android.tools.idea.gradle.model.IdeAndroidLibraryImpl
import com.android.tools.idea.gradle.model.IdeArtifactLibrary
import com.android.tools.idea.gradle.model.IdeJavaLibraryImpl
import com.android.tools.idea.gradle.model.IdePreResolvedModuleLibraryImpl
import com.android.tools.idea.gradle.model.IdeUnknownLibraryImpl
import com.android.tools.idea.gradle.model.IdeUnresolvedKmpAndroidModuleLibraryImpl
import com.android.tools.idea.gradle.model.IdeUnresolvedLibrary
import com.android.tools.idea.gradle.model.IdeUnresolvedModuleLibraryImpl
import com.android.tools.idea.gradle.model.LibraryReference
import com.android.tools.idea.gradle.model.impl.IdeDependenciesCoreDirect
import com.android.tools.idea.gradle.model.impl.IdeDependencyCoreImpl
import com.android.tools.idea.gradle.model.impl.IdeModuleSourceSetImpl
import com.android.tools.idea.gradle.model.impl.IdeModuleWellKnownSourceSet
import com.android.tools.idea.gradle.model.impl.toImpl
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.gradle.tooling.internal.adapter.ProtocolToModelAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val BUILD_ROOT = "/tmp/abc"

class InternedModelsTest {

  private val internedModels = InternedModels(File(BUILD_ROOT))

  private fun LibraryReference.lookup(): IdeArtifactLibrary = internedModels.lookup(this) as IdeArtifactLibrary

  @Test
  fun `intern string`() {
    val s1 = "123123".substring(0..2)
    val s2 = "123123".substring(3..5)
    val i1 = internedModels.intern(s1)
    val i2 = internedModels.intern(s2)
    assertTrue(s1 !== s2)
    assertTrue(i1 === i2)
  }

  @Test
  fun `create android library`() {
    val libRoot = "/tmp/libs/lib"
    val artifact = "$libRoot/artifactFile"
    val unnamed = ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifact)

    val ref = internedModels.internAndroidLibrary(unnamed) { unnamed }
    internedModels.prepare()
    val named = ref.lookup()

    assertThat(named).isEqualTo(unnamed.copy(name = "com.example:lib:1.0"))
  }

  @Test
  fun `get android library`() {
    val libRoot = "/tmp/libs/lib"
    val artifact = "$libRoot/artifactFile"
    val unnamed = ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifact)

    val unnamedCopy = unnamed.copy()
    val namedRef = internedModels.internAndroidLibrary(unnamed) { unnamed }
    val namedCopyRef = internedModels.internAndroidLibrary(unnamedCopy) { unnamedCopy }

    internedModels.prepare()

    assertTrue(unnamed !== unnamedCopy)
    assertTrue(unnamed == unnamedCopy)
    assertTrue(namedRef == namedCopyRef)
    assertTrue(namedRef.lookup() === namedCopyRef.lookup())
  }

  @Test
  fun `distinct keys with same artifact are collapsed into one, and is picked deterministically`() {
    val libRoot = "/tmp/libs/lib"
    val artifact = "$libRoot/artifactFile"
    val unnamed = ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifact)
    val libraryInfo = FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0")

    val unnamedCopy = unnamed.copy()
    val library1 = FakeLibrary(File(artifact), libraryInfo = libraryInfo)
    val library2 = FakeLibrary(File(artifact), libraryInfo = libraryInfo)

    internedModels.internAndroidLibraryV2(library1) { unnamed }
    internedModels.internAndroidLibraryV2(library2) { unnamedCopy }

    val internedModels2 = InternedModels(File(BUILD_ROOT))
    internedModels2.internAndroidLibraryV2(library2) { unnamedCopy }
    internedModels2.internAndroidLibraryV2(library1) { unnamed }

    val named = unnamed.copy(name = "com.example:lib:1.0")

    assertThat(internedModels.createLibraryTable().libraries).containsExactly(named)
    assertThat(internedModels2.createLibraryTable().libraries).containsExactly(named)
  }

  @Test
  fun `libraries - same keys with same artifact, but different folders are collapsed into one, and is picked deterministically`() {
    val libRoot = "/tmp/libs/lib"
    val artifact = "$libRoot/artifactFile"
    val unnamed = ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifact).copy(folder = File("extractFolder1").toImpl())
    val androidLibraryData1 = FakeLibrary.FakeAndroidLibraryData(File("extractFolder1").resolve("res"))
    val androidLibraryData2 = FakeLibrary.FakeAndroidLibraryData(File("extractFolder2").resolve("res"))
    val libraryInfo = FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0")

    val unnamedCopy = unnamed.copy(folder = File("extractFolder2").toImpl())
    val library1 = FakeLibrary(File(artifact), androidLibraryData1, libraryInfo)
    val library2 = FakeLibrary(File(artifact), androidLibraryData2, libraryInfo)

    internedModels.internAndroidLibraryV2(library1) { unnamed }
    internedModels.internAndroidLibraryV2(library2) { unnamedCopy }

    val internedModels2 = InternedModels(File(BUILD_ROOT))
    internedModels2.internAndroidLibraryV2(library2) { unnamedCopy }
    internedModels2.internAndroidLibraryV2(library1) { unnamed }

    val named = unnamed.copy(name = "com.example:lib:1.0")

    assertThat(internedModels.createLibraryTable().libraries).containsExactly(named)
    assertThat(internedModels2.createLibraryTable().libraries).containsExactly(named)
  }

  @Test
  fun `libraries - distinct keys with same artifact are collaped into one, and can be queried from each key`() {
    val libRoot = "/tmp/libs/lib"
    val artifact = "$libRoot/artifactFile"
    val unnamed = ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifact)
    val unnamedCopy = unnamed.copy()
    val libraryInfo = FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0")

    val library1 = FakeLibrary(File(artifact), libraryInfo = libraryInfo)
    val library2 = FakeLibrary(File(artifact), libraryInfo = libraryInfo)

    internedModels.internAndroidLibraryV2(library1) { unnamed }
    internedModels.internAndroidLibraryV2(library2) { unnamedCopy }

    val named = unnamed.copy(name = "com.example:lib:1.0")
    assertThat(internedModels.createLibraryTable().libraries).containsExactly(named)

    val ref1 = internedModels.getLibraryByKey(LibraryIdentity.fromLibrary(library1))
    val ref2 = internedModels.getLibraryByKey(LibraryIdentity.fromLibrary(library2))

    assertThat(ref1).isNotNull()
    assertThat(internedModels.lookup(ref1!!)).isEqualTo(named)

    assertThat(ref2).isNotNull()
    assertThat(internedModels.lookup(ref2!!)).isEqualTo(named)

    assertThat(ref1).isEqualTo(ref2)
  }

  @Test
  fun `different artifacts with same name are named deterministically`() {
    val libRoot = "/tmp/libs/lib"
    val artifact = "$libRoot/artifactFile"
    val artifactWithCapability = "$libRoot/artifactFileWithCapability"
    val unnamed = ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifact)
    val unnamedWithCapability = ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifactWithCapability)
    val libraryInfo = FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0")
    val libraryInfoWithCapabilities = FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0", capabilities = listOf("cap1"))

    val library1 = FakeLibrary(File(artifact), libraryInfo = libraryInfo)
    val library2 = FakeLibrary(File(artifactWithCapability), libraryInfo = libraryInfoWithCapabilities)

    internedModels.internAndroidLibraryV2(library1) { unnamed }
    internedModels.internAndroidLibraryV2(library2) { unnamedWithCapability }

    val internedModels2 = InternedModels(File(BUILD_ROOT))
    internedModels2.internAndroidLibraryV2(library2) { unnamedWithCapability }
    internedModels2.internAndroidLibraryV2(library1) { unnamed }

    val named = unnamed.copy(name = "com.example:lib:1.0")
    val namedWithCapability = unnamedWithCapability.copy(name = "com.example:lib:1.0 (1)")

    assertThat(internedModels.createLibraryTable().libraries).containsExactly(named, namedWithCapability)
    assertThat(internedModels2.createLibraryTable().libraries).containsExactly(named, namedWithCapability)
  }

  @Test
  fun `create java library`() {
    val libRoot = "/tmp/libs/lib"
    val unnamed =
      IdeJavaLibraryImpl(
        artifactAddress = "com.example:lib:1.0",
        component = Component.parse("com.example:lib:1.0"),
        name = "",
        artifact = File("$libRoot/artifactFile"),
        srcJars = listOf(),
        docJar = null,
      )

    val ref = internedModels.internJavaLibrary(LibraryIdentity.fromIdeModel(unnamed)) { unnamed }
    internedModels.prepare()
    val named = ref.lookup()

    assertTrue(named == unnamed.copy(name = "com.example:lib:1.0"))
  }

  @Test
  fun `get java library`() {
    val libRoot = "/tmp/libs/lib"
    val unnamed =
      IdeJavaLibraryImpl(
        artifactAddress = "com.example:lib:1.0",
        component = Component.parse("com.example:lib:1.0"),
        name = "",
        artifact = File("$libRoot/artifactFile"),
        srcJars = listOf(),
        docJar = null,
      )

    val unnamedCopy = unnamed.copy()
    val namedRef = internedModels.internJavaLibrary(LibraryIdentity.fromIdeModel(unnamed)) { unnamed }
    val namedCopyRef = internedModels.internJavaLibrary(LibraryIdentity.fromIdeModel(unnamedCopy)) { unnamedCopy }

    internedModels.prepare()

    assertTrue(unnamed !== unnamedCopy)
    assertTrue(unnamed == unnamedCopy)
    assertTrue(namedRef == namedCopyRef)
    assertTrue(namedRef.lookup() === namedCopyRef.lookup())
  }

  @Test
  fun `get module library`() {
    val module =
      IdePreResolvedModuleLibraryImpl(
        buildId = "/tmp/build",
        projectPath = ":app",
        variant = "debug",
        lintJar = null,
        sourceSet = IdeModuleWellKnownSourceSet.MAIN,
      )

    val copy = module.copy()
    val module1 = internedModels.internModuleLibrary(LibraryIdentity.fromIdeModel(module)) { module }
    val module2 = internedModels.internModuleLibrary(LibraryIdentity.fromIdeModel(copy)) { copy }

    assertTrue(module !== copy)
    assertTrue(module == copy)
    assertTrue(module1 === module2)
  }

  @Test
  fun `get unresolved module library`() {
    val module =
      IdeUnresolvedModuleLibraryImpl(
        buildId = "/tmp/build",
        projectPath = ":app",
        variant = "debug",
        lintJar = null,
        artifact = File("/tmp/a.jar"),
      )

    val copy = module.copy()
    val module1 = internedModels.internModuleLibrary(LibraryIdentity.fromIdeModel(module)) { module }
    val module2 = internedModels.internModuleLibrary(LibraryIdentity.fromIdeModel(copy)) { copy }

    assertTrue(module !== copy)
    assertTrue(module == copy)
    assertTrue(module1 === module2)
  }

  @Test
  fun `name library with matching artifact name`() {
    val unnamed1 = let {
      val libRoot = "/tmp/libs/lib1"
      val artifact = "$libRoot/artifactFile"
      ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifact)
    }

    val unnamed2 = let {
      val libRoot = "/tmp/libs/lib2" // A different directory.
      val artifact = "$libRoot/artifactFile"
      ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifact)
    }

    val ref1 = internedModels.internAndroidLibrary(unnamed1) { unnamed1 }
    val ref2 = internedModels.internAndroidLibrary(unnamed2) { unnamed2 }

    internedModels.prepare()

    val named1 = ref1.lookup()
    val named2 = ref2.lookup()

    assertTrue(unnamed1.artifactAddress == unnamed2.artifactAddress)
    assertTrue(named1.artifactAddress == named2.artifactAddress)
    assertTrue(named1.name != named2.name)

    assertEquals("com.example:lib:1.0", named1.name)
    assertEquals("com.example:lib:1.0 (1)", named2.name)
  }

  @Test
  fun `name local aar library`() {
    val unnamed = let {
      val libRoot = "$BUILD_ROOT/app/libs"
      val artifact = "$libRoot/artifactFile"
      ideAndroidLibrary(libRoot, "${ModelCache.LOCAL_AARS}:$artifact", artifact, component = null)
    }

    val ref = internedModels.internAndroidLibrary(unnamed) { unnamed }
    internedModels.prepare()
    val named = ref.lookup()

    assertTrue(named.artifactAddress == unnamed.artifactAddress)
    assertEquals("./app/libs/artifactFile", named.name)
  }

  @Test
  fun `concurrent string and library interning is deterministic`() {
    val threadCount = 8
    val libraryCount = 100
    val startLatch = CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(threadCount)
    try {
      val tasks =
        (0 until threadCount).map { threadIndex ->
          Callable {
            startLatch.await()
            val refs = ArrayList<LibraryReference>(libraryCount)
            val indices = if (threadIndex % 2 == 0) (0 until libraryCount) else (libraryCount - 1 downTo 0)
            for (i in indices) {
              val address = internedModels.intern("com.example:lib-$i:1.0")
              val folderIndex = (threadIndex + i) % 3 + 1
              val extractFolder = "extractFolder$folderIndex"
              val artifactPath = "/tmp/libs/lib-$i/artifact.aar"
              val library =
                FakeLibrary(
                  artifact = File(artifactPath),
                  androidLibraryData = FakeLibrary.FakeAndroidLibraryData(File(extractFolder).resolve("res")),
                  libraryInfo = FakeLibrary.FakeLibraryInfo("com.example", "lib-$i", "1.0"),
                )
              val unnamed = ideAndroidLibrary(extractFolder, address, artifactPath)
              refs.add(internedModels.internAndroidLibraryV2(library) { unnamed })
            }
            refs
          }
        }
      val futures = tasks.map { executor.submit(it) }
      startLatch.countDown()
      futures.forEach { it.get() }
    } finally {
      executor.shutdownNow()
    }

    val table = internedModels.createLibraryTable()
    assertThat(table.libraries).hasSize(libraryCount)
    for (i in 0 until libraryCount) {
      val address = "com.example:lib-$i:1.0"
      val artifactPath = "/tmp/libs/lib-$i/artifact.aar"
      val key =
        LibraryIdentity.fromLibrary(
          FakeLibrary(
            artifact = File(artifactPath),
            libraryInfo = FakeLibrary.FakeLibraryInfo("com.example", "lib-$i", "1.0"),
          )
        )
      val ref = internedModels.getLibraryByKey(key)
      assertThat(ref).isNotNull()
      val resolved = internedModels.lookup(ref!!) as IdeAndroidLibraryImpl
      assertThat(resolved.name).isEqualTo(address)
      assertThat(resolved.folder).isEqualTo(File("extractFolder1").toImpl())
    }
  }

  @Test
  fun `concurrent naming of distinct V2 artifacts sharing a display name is deterministic`() {
    val libRoot = "/tmp/libs/lib"
    val variants =
      listOf(
        Triple("$libRoot/artifactA", FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0"), "com.example:lib:1.0"),
        Triple("$libRoot/artifactB", FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0"), "com.example:lib:1.0 (1)"),
        Triple(
          "$libRoot/artifactC",
          FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0", attributes = mapOf("k" to "v")),
          "com.example:lib:1.0 (2)",
        ),
        Triple(
          "$libRoot/artifactD",
          FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0", capabilities = listOf("cap")),
          "com.example:lib:1.0 (3)",
        ),
      )

    repeat(10) { runIndex ->
      val models = InternedModels(File(BUILD_ROOT))
      val orderedVariants = if (runIndex % 2 == 0) variants else variants.asReversed()
      val startLatch = CountDownLatch(1)
      val executor = Executors.newFixedThreadPool(orderedVariants.size)
      try {
        val futures = orderedVariants.map { (artifactPath, info, _) ->
          executor.submit(
            Callable {
              startLatch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
              val library = FakeLibrary(artifact = File(artifactPath), libraryInfo = info)
              val unnamed = ideAndroidLibrary(libRoot, "com.example:lib:1.0", artifactPath)
              models.internAndroidLibraryV2(library) { unnamed }
            }
          )
        }
        startLatch.countDown()
        futures.forEach { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
      } finally {
        executor.shutdownNow()
      }

      models.prepare()
      val table = models.createLibraryTable()
      assertThat(table.libraries).hasSize(variants.size)
      for ((artifactPath, info, expectedName) in variants) {
        val key = LibraryIdentity.fromLibrary(FakeLibrary(artifact = File(artifactPath), libraryInfo = info))
        val ref = models.getLibraryByKey(key)!!
        assertEquals(expectedName, (models.lookup(ref) as IdeAndroidLibraryImpl).name)
      }
    }
  }

  @Test
  fun `throwing factory while replacing winning android library preserves existing entry state`() {
    val artifact = "/tmp/libs/lib/artifactFile"
    val libraryInfo = FakeLibrary.FakeLibraryInfo("com.example", "lib", "1.0")
    val lib3 = FakeLibrary(File(artifact), FakeLibrary.FakeAndroidLibraryData(File("extractFolder3").resolve("res")), libraryInfo)
    val lib1 = FakeLibrary(File(artifact), FakeLibrary.FakeAndroidLibraryData(File("extractFolder1").resolve("res")), libraryInfo)
    val lib2 = FakeLibrary(File(artifact), FakeLibrary.FakeAndroidLibraryData(File("extractFolder2").resolve("res")), libraryInfo)

    val model3 = ideAndroidLibrary("extractFolder3", "com.example:lib:1.0", artifact)
    val model2 = ideAndroidLibrary("extractFolder2", "com.example:lib:1.0", artifact)
    val ref = internedModels.internAndroidLibraryV2(lib3) { model3 }

    try {
      internedModels.internAndroidLibraryV2(lib1) { error("factory failed") }
      error("Expected factory failure")
    } catch (e: IllegalStateException) {
      assertEquals("factory failed", e.message)
    }

    assertEquals(File("extractFolder3").toImpl(), (internedModels.lookup(ref) as IdeAndroidLibraryImpl).folder)
    // Because existing.sourceLibrary was not prematurely updated to extractFolder1, extractFolder2 still beats extractFolder3.
    assertEquals(ref, internedModels.internAndroidLibraryV2(lib2) { model2 })
    assertEquals(File("extractFolder2").toImpl(), (internedModels.lookup(ref) as IdeAndroidLibraryImpl).folder)
  }

  private fun ideAndroidLibrary(libRoot: String, address: String, artifact: String, component: Component? = Component.parse(address)) =
    IdeAndroidLibraryImpl.create(
      artifactAddress = address,
      component = component,
      name = "",
      folder = File(libRoot),
      manifest = "$libRoot/AndroidManifest.xml",
      compileJarFiles = listOf("$libRoot/file.jar"),
      runtimeJarFiles = listOf("$libRoot/api.jar"),
      resFolder = "$libRoot/res",
      resStaticLibrary = File("$libRoot/res.apk"),
      assetsFolder = "$libRoot/assets",
      jniFolder = "$libRoot/jni",
      aidlFolder = "$libRoot/aidl",
      renderscriptFolder = "$libRoot/renderscriptFolder",
      proguardRules = "$libRoot/proguardRules",
      lintJar = "$libRoot/lint.jar",
      srcJars = listOf("$libRoot/srcJar.jar"),
      docJar = "$libRoot/docJar.jar",
      externalAnnotations = "$libRoot/externalAnnotations",
      publicResources = "$libRoot/publicResources",
      artifact = File(artifact),
      symbolFile = "$libRoot/symbolFile",
      deduplicate = internedModels::intern,
    )

  @Test
  fun `caches IDE models by proxy identity and avoids repeated proxy invocations`() {
    val edgeCalls = AtomicInteger()
    val projectInfoCalls = AtomicInteger()
    val libraryCalls = AtomicInteger()
    val factoryCalls = AtomicInteger()

    val graph = ProtocolToModelAdapter().newGraph()
    val edge =
      graph.adapt(
        Edge::class.java,
        object {
          val from: String
            get() = "libA".also { edgeCalls.incrementAndGet() }

          val to: String
            get() = "libB".also { edgeCalls.incrementAndGet() }
        },
      )!!
    val projectInfo =
      graph.adapt(
        ProjectInfo::class.java,
        object {
          val projectPath: String
            get() = ":lib".also { projectInfoCalls.incrementAndGet() }

          val buildId: String
            get() = ":".also { projectInfoCalls.incrementAndGet() }

          val buildType: String?
            get() = "debug".also { projectInfoCalls.incrementAndGet() }

          val productFlavors: Map<String, String>
            get() = emptyMap<String, String>().also { projectInfoCalls.incrementAndGet() }

          val attributes: Map<String, String>
            get() = emptyMap<String, String>().also { projectInfoCalls.incrementAndGet() }

          val capabilities: List<String>
            get() = emptyList()

          val isTestFixtures: Boolean
            get() = false.also { projectInfoCalls.incrementAndGet() }
        },
      )!!
    val javaLibrary =
      graph.adapt(
        Library::class.java,
        object {
          val key: String
            get() = "com.example:lib:1.0".also { libraryCalls.incrementAndGet() }

          val type: LibraryType
            get() = LibraryType.JAVA_LIBRARY.also { libraryCalls.incrementAndGet() }

          val artifact: File?
            get() = File("/tmp/libs/lib.jar").also { libraryCalls.incrementAndGet() }

          val projectInfo: Any?
            get() = null

          val libraryInfo: Any
            get() =
              object {
                val group = "com.example"
                val name = "lib"
                val version = "1.0"
                val attributes = emptyMap<String, String>()
                val capabilities = emptyList<String>()
              }
        },
      )!!

    val ideEdge1 = internedModels.getOrCreateEdge(edge)
    val ideEdge2 = internedModels.getOrCreateEdge(edge)
    assertEquals(CachedAgpModels.Edge("libA", "libB"), ideEdge1)
    assertSame(ideEdge1, ideEdge2)
    assertEquals(2, edgeCalls.get())

    val ideProject1 = internedModels.getOrCreateProjectInfo(projectInfo)
    val callsAfterFirstProjectInfo = projectInfoCalls.get()
    val ideProject2 = internedModels.getOrCreateProjectInfo(projectInfo)
    assertEquals(":lib", ideProject1.projectPath)
    assertEquals(":", ideProject1.buildTreePath)
    assertSame(ideProject1, ideProject2)
    assertEquals(callsAfterFirstProjectInfo, projectInfoCalls.get())

    val modelVersions = ModelVersions(AgpVersion.parse("9.0.0"), ModelVersion(24, 0), minimumModelConsumer = null)
    val modelFactory = IdeModelFactoryV2(modelVersions)
    val cachedLib1 = internedModels.getOrCreateLibraryData(javaLibrary, hasSourcesAndJavadoc = false)
    val callsAfterFirstCreate = libraryCalls.get()
    val cachedLib2 = internedModels.getOrCreateLibraryData(javaLibrary, hasSourcesAndJavadoc = false)
    val factory = {
      factoryCalls.incrementAndGet()
      modelFactory.javaLibraryFrom(cachedLib1)
    }
    val ideModel1 = internedModels.internJavaLibraryV2(cachedLib1, factory)
    val ideModel2 = internedModels.internJavaLibraryV2(cachedLib2, factory)

    assertSame(cachedLib1, cachedLib2)
    assertSame(ideModel1, ideModel2)
    assertEquals(LibraryType.JAVA_LIBRARY, cachedLib2.type)
    assertEquals(1, factoryCalls.get())
    assertEquals(callsAfterFirstCreate, libraryCalls.get())
  }

  @Test
  fun `concurrent reads of a view with an unsynchronized cache race directly but are serialized by Guava loading cache`() {
    val rawView = UnsafeCachingEdgeView()
    val firstRawRead = FutureTask { rawView.edge.from }
    Thread(firstRawRead).start()
    assertTrue(rawView.firstComputationStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))

    // Without Guava's loading cache, a second concurrent read observes the null placeholder (b/371925845).
    val secondRawReadResult: String? = rawView.edge.from
    rawView.finishComputation.countDown()
    assertNull(secondRawReadResult)
    assertEquals("fromNode", firstRawRead.get(TIMEOUT_SECONDS, TimeUnit.SECONDS))

    // Through InternedModels's Guava LoadingCache, concurrent reads for the same IdentityKey wait on the single loading entry.
    val syncedView = UnsafeCachingEdgeView()
    val firstRead = FutureTask { internedModels.getOrCreateEdge(syncedView.edge) }
    Thread(firstRead).start()
    assertTrue(syncedView.firstComputationStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))

    val secondRead = FutureTask { internedModels.getOrCreateEdge(syncedView.edge) }
    val secondThread = Thread(secondRead).apply { start() }
    waitFor("the second read to park on Guava's LoadingValueReference") {
      secondThread.state == Thread.State.WAITING || secondThread.state == Thread.State.BLOCKED
    }
    syncedView.finishComputation.countDown()

    val result1 = firstRead.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    val result2 = secondRead.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    assertEquals(CachedAgpModels.Edge("fromNode", "toNode"), result1)
    assertSame(result1, result2)
    assertEquals(1, syncedView.fromComputations.get())
  }

  @Test
  fun `concurrent reads of distinct Library proxies sharing nested LibraryInfo and AndroidLibraryData proxies are serialized`() {
    val modelVersions = ModelVersions(AgpVersion.parse("9.0.0"), ModelVersion(24, 0), minimumModelConsumer = null)
    val modelFactory = IdeModelFactoryV2(modelVersions)

    val sharedLibraryInfo =
      racilyCachingProxy(
        LibraryInfo::class.java,
        mapOf(
          "getGroup" to { "com.example" },
          "getName" to { "shared-aar" },
          "getVersion" to { "1.0.0" },
          "getAttributes" to { mapOf("attr" to "val") },
          "getCapabilities" to { listOf("cap") },
        ),
      )
    val resFolder = File("/tmp/extracted/aar/res")
    val sharedAndroidData =
      racilyCachingProxy(
        AndroidLibraryData::class.java,
        mapOf(
          "getResFolder" to { resFolder },
          "getManifest" to { File("/tmp/extracted/aar/AndroidManifest.xml") },
          "getCompileJarFiles" to { listOf(File("/tmp/extracted/aar/classes.jar")) },
          "getRuntimeJarFiles" to { listOf(File("/tmp/extracted/aar/classes.jar")) },
          "getResStaticLibrary" to { File("/tmp/extracted/aar/res.apk") },
          "getAssetsFolder" to { File("/tmp/extracted/aar/assets") },
          "getJniFolder" to { File("/tmp/extracted/aar/jni") },
          "getAidlFolder" to { File("/tmp/extracted/aar/aidl") },
          "getRenderscriptFolder" to { File("/tmp/extracted/aar/rs") },
          "getProguardRules" to { File("/tmp/extracted/aar/proguard.txt") },
          "getExternalAnnotations" to { File("/tmp/extracted/aar/annotations.zip") },
          "getPublicResources" to { File("/tmp/extracted/aar/public.txt") },
          "getSymbolFile" to { File("/tmp/extracted/aar/R.txt") },
        ),
      )

    val threads = 8
    val distinctLibraries =
      (1..threads).map { idx ->
        racilyCachingProxy(
          Library::class.java,
          mapOf(
            "getKey" to { "lib-$idx" },
            "getType" to { LibraryType.ANDROID_LIBRARY },
            "getLibraryInfo" to { sharedLibraryInfo },
            "getAndroidLibraryData" to { sharedAndroidData },
            "getArtifact" to { File("/tmp/extracted/aar/artifact.aar") },
            "getLintJar" to { File("/tmp/extracted/aar/lint.jar") },
            "getSrcJars" to { listOf(File("/tmp/extracted/aar/src.jar")) },
            "getDocJar" to { File("/tmp/extracted/aar/doc.jar") },
          ),
        )
      }

    val startLatch = CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(threads)
    try {
      val futures = distinctLibraries.map { library ->
        executor.submit(
          Callable {
            startLatch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            val cachedLib = internedModels.getOrCreateLibraryData(library, hasSourcesAndJavadoc = true)
            internedModels.internAndroidLibraryV2(cachedLib) {
              modelFactory.androidLibraryFrom(cachedLib, internedModels::intern)
            }
          }
        )
      }
      startLatch.countDown()
      val results = futures.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
      assertThat(results.distinct()).hasSize(1)
      val table = internedModels.createLibraryTable()
      assertThat(table.libraries).hasSize(1)
      val ideLib = table.libraries.single() as IdeAndroidLibraryImpl
      assertEquals("com.example:shared-aar:1.0.0@aar", ideLib.artifactAddress)
    } finally {
      executor.shutdownNow()
    }
  }

  @Test
  fun `concurrent threads sharing Library, Edge, and ProjectInfo proxies compute IDE models safely and once`() {
    val modelVersions = ModelVersions(AgpVersion.parse("9.0.0"), ModelVersion(24, 0), minimumModelConsumer = null)
    val modelFactory = IdeModelFactoryV2(modelVersions)

    val sharedJavaLibInfo =
      racilyCachingProxy(
        LibraryInfo::class.java,
        mapOf(
          "getGroup" to { "com.example" },
          "getName" to { "core" },
          "getVersion" to { "2.0" },
          "getAttributes" to { emptyMap<String, String>() },
          "getCapabilities" to { emptyList<String>() },
        ),
      )
    val sharedJavaLib =
      racilyCachingProxy(
        Library::class.java,
        mapOf(
          "getKey" to { "java-lib" },
          "getType" to { LibraryType.JAVA_LIBRARY },
          "getLibraryInfo" to { sharedJavaLibInfo },
          "getArtifact" to { File("/tmp/core-2.0.jar") },
          "getSrcJars" to { emptyList<File>() },
          "getDocJar" to { null },
        ),
      )
    val sharedProjectInfo =
      racilyCachingProxy(
        ProjectInfo::class.java,
        mapOf(
          "getProjectPath" to { ":sub" },
          "getBuildId" to { ":" },
          "getBuildType" to { null },
          "getProductFlavors" to { emptyMap<String, String>() },
          "getAttributes" to { emptyMap<String, String>() },
          "isTestFixtures" to { false },
        ),
      )
    val sharedModuleLib =
      racilyCachingProxy(
        Library::class.java,
        mapOf(
          "getKey" to { "module-lib" },
          "getType" to { LibraryType.PROJECT },
          "getProjectInfo" to { sharedProjectInfo },
          "getArtifact" to { File("/tmp/sub.jar") },
          "getLintJar" to { null },
        ),
      )
    val sharedEdge =
      racilyCachingProxy(
        Edge::class.java,
        mapOf(
          "getFrom" to { "module-lib" },
          "getTo" to { "java-lib" },
        ),
      )

    val buildPathMap = mapOf(":" to BuildId(File("/tmp/root")))
    val pathResolver = AndroidProjectPathResolver { _, _ -> null }

    val threads = 8
    val startLatch = CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(threads)
    try {
      val futures =
        (1..threads).map {
          executor.submit(
            Callable {
              startLatch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
              val cachedEdge = internedModels.getOrCreateEdge(sharedEdge)
              val cachedJavaLib = internedModels.getOrCreateLibraryData(sharedJavaLib, hasSourcesAndJavadoc = true)
              val javaLibRef = internedModels.internJavaLibraryV2(cachedJavaLib) { modelFactory.javaLibraryFrom(cachedJavaLib) }
              val cachedModuleLib = internedModels.getOrCreateLibraryData(sharedModuleLib, hasSourcesAndJavadoc = true)
              val moduleLibIdentity =
                internedModels.internModuleLibraryV2(cachedModuleLib) {
                  modelFactory.moduleLibraryFrom(cachedModuleLib, pathResolver, buildPathMap)
                }!!
              val ideProjectInfo = internedModels.getOrCreateProjectInfo(sharedProjectInfo)
              listOf(cachedEdge, cachedJavaLib, javaLibRef, cachedModuleLib, moduleLibIdentity, ideProjectInfo)
            }
          )
        }
      startLatch.countDown()
      val results = futures.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
      val first = results.first()
      results.forEach { result ->
        for (i in first.indices) {
          assertSame(first[i], result[i])
        }
      }
      assertEquals(CachedAgpModels.Edge("module-lib", "java-lib"), first[0])
      assertEquals(":sub", (first[5] as CachedAgpModels.ProjectInfo).projectPath)
    } finally {
      executor.shutdownNow()
    }
  }

  @Test
  fun `prepare assigns identical canonical library table order and classpath indices regardless of insertion order`() {
    fun buildScenario(reverse: Boolean): Pair<List<IdeUnresolvedLibrary>, IdeDependenciesCoreDirect> {
      val models = InternedModels(File(BUILD_ROOT))
      val androidA = ideAndroidLibrary("/tmp/libs/a", "com.example:a:1.0", "/tmp/libs/a/a.aar")
      val androidB = ideAndroidLibrary("/tmp/libs/b", "com.example:b:1.0", "/tmp/libs/b/b.aar")
      val javaLib =
        IdeJavaLibraryImpl(
          artifactAddress = "com.example:j:1.0",
          component = Component.parse("com.example:j:1.0"),
          name = "",
          artifact = File("/tmp/libs/j.jar"),
          srcJars = emptyList(),
          docJar = null,
        )
      val preResolvedMain =
        IdePreResolvedModuleLibraryImpl(
          buildId = "/tmp/build",
          projectPath = ":lib",
          variant = "debug",
          lintJar = null,
          sourceSet = IdeModuleWellKnownSourceSet.MAIN,
        )
      val preResolvedCustom =
        IdePreResolvedModuleLibraryImpl(
          buildId = "/tmp/build",
          projectPath = ":lib",
          variant = "debug",
          lintJar = null,
          sourceSet = IdeModuleSourceSetImpl("custom", canBeConsumed = true),
        )
      val unresolvedModule =
        IdeUnresolvedModuleLibraryImpl(
          buildId = "/tmp/build",
          projectPath = ":javaLib",
          variant = null,
          lintJar = null,
          artifact = File("/tmp/javaLib.jar"),
        )
      val kmpModule = IdeUnresolvedKmpAndroidModuleLibraryImpl(buildId = "/tmp/build", projectPath = ":kmp", lintJar = null)
      val unknownLib = IdeUnknownLibraryImpl("unknown:key:1.0")

      val entries: List<Pair<String, () -> LibraryReference>> =
        listOf(
          "androidA" to { models.internAndroidLibrary(androidA) { androidA } },
          "androidB" to { models.internAndroidLibrary(androidB) { androidB } },
          "javaLib" to { models.internJavaLibrary(LibraryIdentity.fromIdeModel(javaLib)) { javaLib } },
          "preResolvedCustom" to { models.internModuleLibrary(LibraryIdentity.fromIdeModel(preResolvedCustom)) { preResolvedCustom } },
          "preResolvedMain" to { models.internModuleLibrary(LibraryIdentity.fromIdeModel(preResolvedMain)) { preResolvedMain } },
          "unresolvedModule" to { models.internModuleLibrary(LibraryIdentity.fromIdeModel(unresolvedModule)) { unresolvedModule } },
          "kmpModule" to { models.internModuleLibrary(LibraryIdentity.fromIdeModel(kmpModule)) { kmpModule } },
          "unknownLib" to
            {
              models.internUnknownLibraryV2(
                FakeLibrary(artifact = File("/tmp/u"), libraryInfo = FakeLibrary.FakeLibraryInfo("u", "k", "1"))
              ) {
                unknownLib
              }
            },
        )

      val ordered = if (reverse) entries.asReversed() else entries
      val refsByLabel = ordered.associate { (label, internFn) -> label to internFn() }

      // Build provisional classpaths referencing the libraries in a fixed per-module order using provisional references.
      val moduleOrderLabels = entries.map { it.first }
      val provisionalClasspath1 =
        IdeDependenciesCoreDirect(
          List(moduleOrderLabels.size) { dependencyIndex ->
            IdeDependencyCoreImpl(
              refsByLabel.getValue(moduleOrderLabels[dependencyIndex]),
              if (dependencyIndex == 0) listOf(1, 2) else emptyList(),
            )
          }
        )
      val provisionalClasspath2 = IdeDependenciesCoreDirect(listOf(IdeDependencyCoreImpl(refsByLabel.getValue("androidB"), emptyList())))

      // Before prepare(), lookup resolves provisional references while remapDependencies fails fast.
      assertThrows(IllegalStateException::class.java) { models.remapDependencies(provisionalClasspath1) }
      assertThat(provisionalClasspath1.dependencies.map { models.lookup(it.target) })
        .containsExactly(androidA, androidB, javaLib, preResolvedCustom, preResolvedMain, unresolvedModule, kmpModule, unknownLib)
        .inOrder()

      models.prepare()
      // Idempotent prepare() and post-prepare interning guard.
      models.prepare()
      assertThrows(IllegalStateException::class.java) {
        models.internAndroidLibrary(ideAndroidLibrary("/tmp/libs/c", "com.example:c:1.0", "/tmp/libs/c/c.aar")) {
          ideAndroidLibrary("/tmp/libs/c", "com.example:c:1.0", "/tmp/libs/c/c.aar")
        }
      }

      val table = models.createLibraryTable()
      val canonical1 = models.remapDependencies(provisionalClasspath1)
      val canonical2 = models.remapDependencies(provisionalClasspath2)

      // Canonical LibraryReference instances are shared across classpaths (zero per-edge duplication).
      assertSame(canonical1.dependencies[1].target, canonical2.dependencies[0].target)
      // Every canonical reference resolves to the expected finalized library in the table.
      assertEquals(androidA.copy(name = "com.example:a:1.0"), table.libraries[canonical1.dependencies[0].target.libraryIndex])
      assertEquals(androidB.copy(name = "com.example:b:1.0"), table.libraries[canonical1.dependencies[1].target.libraryIndex])
      assertEquals(javaLib.copy(name = "com.example:j:1.0"), table.libraries[canonical1.dependencies[2].target.libraryIndex])
      assertEquals(preResolvedCustom, table.libraries[canonical1.dependencies[3].target.libraryIndex])
      assertEquals(preResolvedMain, table.libraries[canonical1.dependencies[4].target.libraryIndex])
      assertEquals(unresolvedModule, table.libraries[canonical1.dependencies[5].target.libraryIndex])
      assertEquals(kmpModule, table.libraries[canonical1.dependencies[6].target.libraryIndex])
      assertEquals(unknownLib, table.libraries[canonical1.dependencies[7].target.libraryIndex])
      // Intra-classpath dependency indices are preserved unchanged.
      assertEquals(listOf(1, 2), canonical1.dependencies[0].dependencies)
      // When insertion order already matches canonical order, remapDependencies reuses the existing instance.
      if (!reverse) {
        assertSame(provisionalClasspath1, canonical1)
      }

      return table.libraries to canonical1
    }

    val (tableForward, classpathForward) = buildScenario(reverse = false)
    val (tableReverse, classpathReverse) = buildScenario(reverse = true)
    assertThat(tableForward).containsExactlyElementsIn(tableReverse).inOrder()
    assertEquals(classpathForward, classpathReverse)
  }

  @Test
  fun `concurrent interning produces identical canonical library table and remapped indices across runs`() {
    val threadCount = 8
    val libraryCount = 60

    fun runConcurrent(reverseThreads: Boolean): Pair<List<IdeUnresolvedLibrary>, List<LibraryReference>> {
      val models = InternedModels(File(BUILD_ROOT))
      val startLatch = CountDownLatch(1)
      val executor = Executors.newFixedThreadPool(threadCount)
      try {
        val futures =
          (0 until threadCount).map { threadIndex ->
            executor.submit(
              Callable {
                startLatch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                val order = if ((threadIndex % 2 == 0) xor reverseThreads) (0 until libraryCount) else (libraryCount - 1 downTo 0)
                for (i in order) {
                  val address = "com.example:lib-$i:1.0"
                  val artifactPath = "/tmp/libs/lib-$i/artifact.aar"
                  val extractFolder = "extractFolder${(threadIndex + i) % 3 + 1}"
                  val library =
                    FakeLibrary(
                      artifact = File(artifactPath),
                      androidLibraryData = FakeLibrary.FakeAndroidLibraryData(File(extractFolder).resolve("res")),
                      libraryInfo = FakeLibrary.FakeLibraryInfo("com.example", "lib-$i", "1.0"),
                    )
                  models.internAndroidLibraryV2(library) { ideAndroidLibrary(extractFolder, address, artifactPath) }
                }
              }
            )
          }
        startLatch.countDown()
        futures.forEach { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
      } finally {
        executor.shutdownNow()
      }

      models.prepare()
      val table = models.createLibraryTable()
      val canonicalRefs =
        (0 until libraryCount).map { i ->
          val key =
            LibraryIdentity.fromLibrary(
              FakeLibrary(
                artifact = File("/tmp/libs/lib-$i/artifact.aar"),
                libraryInfo = FakeLibrary.FakeLibraryInfo("com.example", "lib-$i", "1.0"),
              )
            )
          models.canonicalReference(models.getLibraryByKey(key)!!)
        }
      return table.libraries to canonicalRefs
    }

    val (baselineTable, baselineRefs) = runConcurrent(reverseThreads = false)
    repeat(5) { attempt ->
      val (table, refs) = runConcurrent(reverseThreads = attempt % 2 == 1)
      assertThat(table).containsExactlyElementsIn(baselineTable).inOrder()
      assertEquals(baselineRefs, refs)
    }
  }

  @Test
  fun `projectReferenceToArtifactClasspathMap picks deterministic consumer and shares canonical classpath`() {
    val buildId = BuildId(File(BUILD_ROOT))
    val targetLibId = ClasspathIdentifier(buildId, ":lib", IdeModuleWellKnownSourceSet.MAIN, ClasspathType.RUNTIME)

    fun runWithConsumerOrder(appBFirst: Boolean): Pair<IdeDependenciesCoreDirect, Int> {
      val models = InternedModels(File(BUILD_ROOT))
      val libA = ideAndroidLibrary("/tmp/libs/a", "com.example:a:1.0", "/tmp/libs/a/a.aar")
      val libB = ideAndroidLibrary("/tmp/libs/b", "com.example:b:1.0", "/tmp/libs/b/b.aar")
      val refA = models.internAndroidLibrary(libA) { libA }
      val refB = models.internAndroidLibrary(libB) { libB }

      val appAClasspath =
        IdeDependenciesCoreDirect(listOf(IdeDependencyCoreImpl(refA, listOf(1)), IdeDependencyCoreImpl(refB, emptyList())))
      val appBClasspath = IdeDependenciesCoreDirect(listOf(IdeDependencyCoreImpl(refB, emptyList())))
      val remappedAppAClasspath = lazy { models.remapDependencies(appAClasspath) }
      val remappedAppBClasspath = lazy { models.remapDependencies(appBClasspath) }
      val appAClasspathId = ClasspathIdentifier(buildId, ":appA", IdeModuleWellKnownSourceSet.MAIN, ClasspathType.RUNTIME)
      val appBClasspathId = ClasspathIdentifier(buildId, ":appB", IdeModuleWellKnownSourceSet.MAIN, ClasspathType.RUNTIME)

      if (appBFirst) {
        models.addProjectReferenceToArtifactClasspath(targetLibId, appBClasspathId, "debug", remappedAppBClasspath, dependencyIndex = 0)
        models.addProjectReferenceToArtifactClasspath(targetLibId, appAClasspathId, "debug", remappedAppAClasspath, dependencyIndex = 0)
      } else {
        models.addProjectReferenceToArtifactClasspath(targetLibId, appAClasspathId, "debug", remappedAppAClasspath, dependencyIndex = 0)
        models.addProjectReferenceToArtifactClasspath(targetLibId, appBClasspathId, "debug", remappedAppBClasspath, dependencyIndex = 0)
      }

      models.prepare()
      val resolved = models.getProjectReferenceToArtifactClasspath(targetLibId)!!
      val ownerCanonical = remappedAppAClasspath.value
      // Consumer and IdeDependenciesCoreRef share the exact same canonical IdeDependenciesCoreDirect instance.
      assertSame(ownerCanonical, resolved.first)
      return resolved
    }

    val first = runWithConsumerOrder(appBFirst = false)
    val second = runWithConsumerOrder(appBFirst = true)
    assertEquals(first, second)
    assertThat(first.first.dependencies).hasSize(2)
  }

  @Test
  fun `createLibraryTable without prepare keeps provisional indices aligned for stub callers`() {
    val models = InternedModels(File(BUILD_ROOT))
    val libZ = ideAndroidLibrary("/tmp/libs/z", "com.example:z:1.0", "/tmp/libs/z/z.aar")
    val libA = ideAndroidLibrary("/tmp/libs/a", "com.example:a:1.0", "/tmp/libs/a/a.aar")

    val refZ = models.internAndroidLibrary(libZ) { libZ }
    val refA = models.internAndroidLibrary(libA) { libA }
    val table = models.createLibraryTable()

    assertEquals(libZ.copy(name = "com.example:z:1.0"), table.libraries[refZ.libraryIndex])
    assertEquals(libA.copy(name = "com.example:a:1.0"), table.libraries[refA.libraryIndex])
  }

  @Test
  fun `prepare breaks display name collisions deterministically when sourceLibrary is null`() {
    val sdkJarA = File("C:\\sdk\\a.jar")
    val sdkJarB = File("C:\\sdk\\b.jar")
    // Both addresses collapse to the same display name ("C") in convertToLibraryName via substringBefore(":").
    val javaLibA =
      IdeJavaLibraryImpl(
        artifactAddress = "${ModelCache.LOCAL_JARS}:${sdkJarA.path}:unspecified",
        component = null,
        name = "",
        artifact = sdkJarA,
        srcJars = emptyList(),
        docJar = null,
      )
    val javaLibB =
      IdeJavaLibraryImpl(
        artifactAddress = "${ModelCache.LOCAL_JARS}:${sdkJarB.path}:unspecified",
        component = null,
        name = "",
        artifact = sdkJarB,
        srcJars = emptyList(),
        docJar = null,
      )
    val androidLibA = ideAndroidLibrary("/tmp/extract/a", "com.example:dup:1.0", "/tmp/dup.aar")
    val androidLibB = ideAndroidLibrary("/tmp/extract/b", "com.example:dup:1.0", "/tmp/dup.aar")

    fun buildTable(reverse: Boolean): List<IdeUnresolvedLibrary> {
      val models = InternedModels(File(BUILD_ROOT))
      val internCalls =
        listOf(
          { models.internJavaLibrary(LibraryIdentity.fromFile(sdkJarA)) { javaLibA } },
          { models.internJavaLibrary(LibraryIdentity.fromFile(sdkJarB)) { javaLibB } },
          { models.internAndroidLibrary(androidLibA) { androidLibA } },
          { models.internAndroidLibrary(androidLibB) { androidLibB } },
        )
      (if (reverse) internCalls.asReversed() else internCalls).forEach { it() }
      models.prepare()
      return models.createLibraryTable().libraries
    }

    val forward = buildTable(reverse = false)
    val reversed = buildTable(reverse = true)
    assertThat(forward).containsExactlyElementsIn(reversed).inOrder()
    assertThat(forward.map { (it as IdeArtifactLibrary).name })
      .containsExactly("com.example:dup:1.0", "com.example:dup:1.0 (1)", "C", "C (1)")
      .inOrder()
  }

  private class UnsafeCachingEdgeView : InvocationHandler {
    val firstComputationStarted = CountDownLatch(1)
    val finishComputation = CountDownLatch(1)
    val fromComputations = AtomicInteger()
    private val cache = HashMap<String, Any?>()

    val edge: Edge = Proxy.newProxyInstance(Edge::class.java.classLoader, arrayOf(Edge::class.java), this) as Edge

    override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
      when (method.name) {
        "equals" -> return proxy === args!![0]
        "hashCode" -> return System.identityHashCode(proxy)
        "toString" -> return "UnsafeCachingEdgeView"
      }
      if (cache.containsKey(method.name)) return cache[method.name]
      cache[method.name] = null
      if (method.name == "getFrom") {
        fromComputations.incrementAndGet()
        firstComputationStarted.countDown()
        finishComputation.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        return "fromNode".also { cache[method.name] = it }
      }
      return "toNode".also { cache[method.name] = it }
    }
  }

  private fun <T> racilyCachingProxy(iface: Class<T>, getters: Map<String, () -> Any?>): T {
    val cache = HashMap<String, Any?>()
    val handler = InvocationHandler { proxy, method, args ->
      when (method.name) {
        "equals" -> return@InvocationHandler proxy === args!![0]
        "hashCode" -> return@InvocationHandler System.identityHashCode(proxy)
        "toString" -> return@InvocationHandler "RacilyCachingProxy(${iface.simpleName})"
      }
      if (cache.containsKey(method.name)) return@InvocationHandler cache[method.name]
      // Store null placeholder before computing value without synchronization, reproducing PropertyCachingMethodInvoker's race.
      cache[method.name] = null
      Thread.yield()
      val supplier = getters[method.name] ?: error("Unexpected method ${method.name} on ${iface.simpleName}")
      supplier().also { cache[method.name] = it }
    }
    @Suppress("UNCHECKED_CAST")
    return Proxy.newProxyInstance(iface.classLoader, arrayOf(iface), handler) as T
  }

  class FakeLibrary(
    override val artifact: File? = null,
    override val androidLibraryData: AndroidLibraryData? = null,
    override val libraryInfo: LibraryInfo? = null,
  ) : Library {
    override val key: String = ""

    override val type: LibraryType = if (androidLibraryData != null) LibraryType.ANDROID_LIBRARY else LibraryType.JAVA_LIBRARY
    override val projectInfo: ProjectInfo? = null

    override val lintJar: File? = null

    override val srcJar: File
      get() = error("unused")

    override val srcJars: List<File> = emptyList()

    override val docJar: File? = null

    override val samplesJar
      get() = error("unused")

    class FakeAndroidLibraryData(override val resFolder: File) : AndroidLibraryData {
      override val manifest: File = File("")
      override val compileJarFiles: List<File> = emptyList()
      override val runtimeJarFiles: List<File> = emptyList()
      override val resStaticLibrary: File = File("")
      override val assetsFolder: File = File("")
      override val jniFolder: File = File("")
      override val aidlFolder: File = File("")
      override val renderscriptFolder: File = File("")
      override val proguardRules: File = File("")
      override val externalAnnotations: File = File("")
      override val publicResources: File = File("")
      override val symbolFile: File = File("")
    }

    class FakeLibraryInfo(
      override val group: String,
      override val name: String,
      override val version: String,
      override val attributes: Map<String, String> = emptyMap(),
      override val capabilities: List<String> = emptyList(),
    ) : LibraryInfo {
      override val buildType: String
        get() = error("unused")

      override val productFlavors: Map<String, String>
        get() = error("unused")

      override val isTestFixtures: Boolean
        get() = error("unused")
    }
  }
}

private const val TIMEOUT_SECONDS = 30L

private fun waitFor(description: String, condition: () -> Boolean) {
  val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
  while (!condition()) {
    if (System.nanoTime() > deadline) throw AssertionError("Timed out waiting for $description")
    Thread.sleep(1)
  }
}
