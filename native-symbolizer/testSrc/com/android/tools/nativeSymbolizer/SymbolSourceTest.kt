/*
 * Copyright (C) 2021 The Android Open Source Project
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
package com.android.tools.nativeSymbolizer

import com.android.sdklib.devices.Abi
import com.android.tools.idea.projectsystem.NamedIdeaSourceProviderBuilder.Companion.create
import com.android.tools.idea.projectsystem.SourceProviderManager.Companion.replaceForTest
import com.android.tools.idea.testing.AndroidProjectRule.Companion.inMemory
import com.google.common.truth.Truth
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.util.concurrency.AppExecutorUtil
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import org.jetbrains.android.facet.AndroidFacet
import org.junit.Rule
import org.junit.Test

class SymbolSourceTest {

  @Rule @JvmField var projectRule = inMemory().initAndroid(true)

  @Test
  fun dynamicSymbolSourceReturnsDirectoriesPerArch() {
    val armLibraries = File("path/to/arm/libraries")
    val moreArmLibraries = File("path/to/arm/more_libraries")
    val x86Libraries = File("path/to/x86/libraries")
    val moreX86Libraries = File("path/to/x86/more_libraries")

    val source =
      DynamicSymbolSource()
        .add(Abi.ARMEABI.cpuArch, armLibraries)
        .add(Abi.ARMEABI.cpuArch, moreArmLibraries)
        .add(Abi.X86.cpuArch, x86Libraries)
        .add(Abi.X86.cpuArch, moreX86Libraries)

    source.getDirsFor(Abi.ARMEABI).also { Truth.assertThat(it).containsExactly(armLibraries, moreArmLibraries) }

    source.getDirsFor(Abi.X86).also { Truth.assertThat(it).containsExactly(x86Libraries, moreX86Libraries) }

    source.getDirsFor(Abi.MIPS).also { Truth.assertThat(it).isEmpty() }
  }

  @Test
  fun emptyJniLibs() {
    val source = JniSymbolSource(projectRule.module)

    source.getDirsFor(Abi.ARM64_V8A).also { Truth.assertThat(it).isEmpty() }
  }

  @Test
  fun withJniLibs() {
    val source = JniSymbolSource(projectRule.module)

    // Create foo.so file and get the jniLibs URL.
    val jniLibsUrl = projectRule.fixture.addFileToProject("jniLibs/arm64-v8a/foo.so", "hello, world!").virtualFile.parent.parent.url
    Truth.assertThat(jniLibsUrl).endsWith("jniLibs")

    // Create a new source provider that contains the new jniLibsUrl, and inject it for the test.
    replaceForTest(
      AndroidFacet.getInstance(projectRule.module)!!,
      projectRule.fixture.projectDisposable,
      create("main", "AndroidManifest.xml").withJniLibsDirectoryUrls(listOf(jniLibsUrl)).build(),
    )

    source.getDirsFor(Abi.ARM64_V8A).also { Truth.assertThat(it).isNotEmpty() }
  }

  @Test
  fun projectSymbolSourceResolvesLazilyWithReadAccessFromBackgroundThread() {
    // Construct before masking extensions to prove contributors/modules are queried lazily on each call.
    val source = ProjectSymbolSource(projectRule.project)

    val sharedDir = File("path/to/fake/arm64/shared")
    val uniqueDir = File("path/to/fake/arm64/unique")
    val readAccessHeld = AtomicBoolean(false)
    val contributor1 =
      object : ModuleSymbolSourceContributor {
        override fun create(module: Module) =
          object : ModuleSymbolSource(module) {
            override fun getDirsFor(abi: Abi, module: Module): Collection<File> {
              readAccessHeld.set(ApplicationManager.getApplication().isReadAccessAllowed)
              return if (abi == Abi.ARM64_V8A) listOf(sharedDir) else emptyList()
            }
          }
      }
    val contributor2 =
      object : ModuleSymbolSourceContributor {
        override fun create(module: Module) =
          object : ModuleSymbolSource(module) {
            override fun getDirsFor(abi: Abi, module: Module): Collection<File> {
              return if (abi == Abi.ARM64_V8A) listOf(sharedDir, uniqueDir) else emptyList()
            }
          }
      }
    ExtensionTestUtil.maskExtensions(
      ModuleSymbolSourceContributor.EP_NAME,
      listOf(contributor1, contributor2),
      projectRule.fixture.projectDisposable,
    )

    val dirsFromBg =
      AppExecutorUtil.getAppExecutorService()
        .submit(
          Callable {
            Truth.assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
            source.getDirsFor(Abi.ARM64_V8A)
          }
        )
        .get(30, TimeUnit.SECONDS)

    Truth.assertThat(readAccessHeld.get()).isTrue()
    Truth.assertThat(dirsFromBg).containsExactly(sharedDir, uniqueDir)
    Truth.assertThat(source.getDirsFor(Abi.X86)).isEmpty()
  }

  @Test
  fun projectSymbolSourceWorksOnEdtWithoutReadLock() {
    val expectedDir = File("path/to/fake/edt/arm64")
    val readAccessHeld = AtomicBoolean(false)
    val fakeContributor =
      object : ModuleSymbolSourceContributor {
        override fun create(module: Module) =
          object : ModuleSymbolSource(module) {
            override fun getDirsFor(abi: Abi, module: Module): Collection<File> {
              readAccessHeld.set(ApplicationManager.getApplication().isReadAccessAllowed)
              return if (abi == Abi.ARM64_V8A) listOf(expectedDir) else emptyList()
            }
          }
      }
    ExtensionTestUtil.maskExtensions(
      ModuleSymbolSourceContributor.EP_NAME,
      listOf(fakeContributor),
      projectRule.fixture.projectDisposable,
    )

    val source = ProjectSymbolSource(projectRule.project)
    var dirsFromEdt: Collection<File> = emptyList()
    // Use SwingUtilities.invokeAndWait rather than runInEdtAndWait so the EDT runs without a write-intent lock.
    SwingUtilities.invokeAndWait {
      Truth.assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
      dirsFromEdt = source.getDirsFor(Abi.ARM64_V8A)
    }

    Truth.assertThat(readAccessHeld.get()).isTrue()
    Truth.assertThat(dirsFromEdt).containsExactly(expectedDir)
  }

  @Test
  fun projectSymbolSourceReturnsEmptyWhenProjectIsDisposed() {
    val alreadyDisposedProject =
      Proxy.newProxyInstance(Project::class.java.classLoader, arrayOf(Project::class.java)) { _, method, _ ->
        when (method.name) {
          "isDisposed" -> true
          else -> error("Unexpected call on disposed project: ${method.name}")
        }
      } as Project
    Truth.assertThat(ProjectSymbolSource(alreadyDisposedProject).getDirsFor(Abi.ARM64_V8A)).isEmpty()

    // Simulate project becoming disposed between the outer check and acquiring the read lock.
    val disposedChecks = AtomicInteger(0)
    val racingDisposedProject =
      Proxy.newProxyInstance(Project::class.java.classLoader, arrayOf(Project::class.java)) { _, method, _ ->
        when (method.name) {
          "isDisposed" -> disposedChecks.incrementAndGet() > 1
          else -> error("Unexpected call on disposed project: ${method.name}")
        }
      } as Project
    val result =
      AppExecutorUtil.getAppExecutorService()
        .submit(Callable { ProjectSymbolSource(racingDisposedProject).getDirsFor(Abi.ARM64_V8A) })
        .get(30, TimeUnit.SECONDS)
    Truth.assertThat(result).isEmpty()
    Truth.assertThat(disposedChecks.get()).isEqualTo(2)
  }
}
