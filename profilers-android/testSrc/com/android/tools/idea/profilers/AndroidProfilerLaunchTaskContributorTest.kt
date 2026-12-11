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
package com.android.tools.idea.profilers

import com.android.ddmlib.IDevice
import com.android.sdklib.AndroidVersion
import com.android.sdklib.devices.Abi
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.run.editor.ProfilerState
import com.android.tools.idea.transport.TransportFileManager
import com.android.tools.nativeSymbolizer.DynamicSymbolSource
import com.android.tools.nativeSymbolizer.SymbolFilesLocator
import com.android.tools.nativeSymbolizer.SymbolSource
import com.android.tools.profiler.proto.Trace
import com.android.tools.profilers.cpu.config.ArtSampledConfigurationLegacy
import com.android.tools.profilers.cpu.config.ProfilingConfiguration.AdditionalOptions
import com.android.tools.profilers.cpu.config.SimpleperfConfiguration
import com.google.common.truth.Truth.assertThat
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.testFramework.ProjectRule
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever

class AndroidProfilerLaunchTaskContributorTest {
  @get:Rule val projectRule = ProjectRule()
  @get:Rule val temporaryFolder = TemporaryFolder()

  private val emptySymbolLocator = SymbolFilesLocator(DynamicSymbolSource())
  private val emptyMappingLocator = MappingFilesLocator { emptyList() }

  @After
  fun tearDown() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.clearOverride()
  }

  private fun symbolLocator(block: (Abi) -> Collection<File>): SymbolFilesLocator =
    SymbolFilesLocator(
      object : SymbolSource {
        override fun getDirsFor(abi: Abi): Collection<File> = block(abi)
      }
    )

  @Test
  fun testIsProfilerLaunch() {
    // Should return true for the legacy profile executor.
    val profileExecutor = ProfileRunExecutor.getInstance()!!
    assertThat(AndroidProfilerLaunchTaskContributor.isProfilerLaunch(profileExecutor)).isTrue()

    // Should return true for the profileable executor group.
    val profileableExecutor = ProfileRunExecutorGroup.getInstance()!!.childExecutors()[0]
    assertThat(AndroidProfilerLaunchTaskContributor.isProfilerLaunch(profileableExecutor)).isTrue()

    // Should return false otherwise.
    val defaultRunExecutor = DefaultRunExecutor.getRunExecutorInstance()
    assertThat(AndroidProfilerLaunchTaskContributor.isProfilerLaunch(defaultRunExecutor)).isFalse()
  }

  @Test
  fun testEmptyAmStartOptions() {
    val device = mock<IDevice>()
    val profilerState = ProfilerState()

    // Empty string for non-profiler executors.
    val defaultRunExecutor = DefaultRunExecutor.getRunExecutorInstance()
    assertThat(
        AndroidProfilerLaunchTaskContributor.getAmStartOptions(projectRule.project, "app", profilerState, device, defaultRunExecutor)
      )
      .isEmpty()

    // Empty string for null ProfilerState.
    val profileExecutor = ProfileRunExecutor.getInstance()!!
    assertThat(AndroidProfilerLaunchTaskContributor.getAmStartOptions(projectRule.project, "app", null, device, profileExecutor)).isEmpty()
  }

  @Test
  fun testAgentConfigIsEmptyForProfileable() {
    val device = mock<IDevice>()
    whenever(device.version).thenReturn(AndroidVersion(AndroidVersion.VersionCodes.O_MR1))
    val fileManager = TransportFileManager(device)

    val result = fileManager.configureStartupAgent("com.example.app", "foo", ProfileRunExecutorGroup.getInstance()!!.childExecutors()[0].id)
    assertThat(result).isEmpty()
  }

  @Test
  fun testStartupSimpleperfOptionsCollectSymbolDirsAcrossCandidateArches() {
    val arm64Dir = temporaryFolder.newFolder("syms_arm64").also { File(it, "libapp.so").writeText("elf") }
    val arm32Dir = temporaryFolder.newFolder("syms_arm").also { File(it, "libapp.so").writeText("elf") }
    val x86Dir = temporaryFolder.newFolder("syms_x86_64").also { File(it, "libapp.so").writeText("elf") }
    val symbolLocator =
      SymbolFilesLocator(DynamicSymbolSource().add("arm64", arm64Dir).add("arm", arm32Dir).add("arm", arm64Dir).add("x86_64", x86Dir))

    val config = SimpleperfConfiguration("Callstack Sample")
    val additionalOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        config,
        "com.example.app",
        listOf("arm64-v8a", "armeabi-v7a"),
        symbolLocator,
        emptyMappingLocator,
      )

    val configBuilder = Trace.TraceConfiguration.newBuilder()
    config.addOptions(configBuilder, additionalOptions)
    assertThat(configBuilder.build().simpleperfOptions.symbolDirsList).containsExactly(arm64Dir.absolutePath, arm32Dir.absolutePath)
  }

  @Test
  fun testStartupSimpleperfOptionsDeduplicateAbisAndIgnoreUnknownAbis() {
    val arm32Dir = temporaryFolder.newFolder("syms_arm").also { File(it, "libapp.so").writeText("elf") }
    val queriedAbis = mutableListOf<Abi>()
    val symbolLocator = symbolLocator { abi ->
      queriedAbis.add(abi)
      if (abi == Abi.ARMEABI_V7A) listOf(arm32Dir) else emptyList()
    }

    val additionalOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        listOf("unknown-abi", "arm64-v8a", "armeabi-v7a", "armeabi"),
        symbolLocator,
        emptyMappingLocator,
      )

    assertThat(additionalOptions[AdditionalOptions.SYMBOL_DIRS]).isEqualTo(listOf(arm32Dir.absolutePath))
    // arm (ARMEABI + ARMEABI_V7A) queried only once despite both armeabi-v7a and armeabi in deviceAbis.
    assertThat(queriedAbis).containsExactly(Abi.ARM64_V8A, Abi.ARMEABI, Abi.ARMEABI_V7A)
  }

  @Test
  fun testStartupSimpleperfOptionsOmitSymbolDirsWhenNonePresentOrEmptyArches() {
    val emptyDir = temporaryFolder.newFolder("no_so_files")
    val noSymbolsOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        listOf("arm64-v8a"),
        SymbolFilesLocator(DynamicSymbolSource().add("arm64", emptyDir)),
        emptyMappingLocator,
      )
    assertThat(noSymbolsOptions).containsExactly(AdditionalOptions.APP_PKG_NAME, "com.example.app")

    var queried = false
    val trackingLocator = symbolLocator {
      queried = true
      emptyList()
    }
    val emptyArchOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        listOf("unknown-abi"),
        trackingLocator,
        emptyMappingLocator,
      )
    assertThat(queried).isFalse()
    assertThat(emptyArchOptions).containsExactly(AdditionalOptions.APP_PKG_NAME, "com.example.app")
  }

  @Test
  fun testStartupSimpleperfOptionsHandleSymbolLookupErrorsAndCancellation() {
    val failingSymbolLocator = symbolLocator { throw IllegalStateException("simulated symbol failure") }
    val fallbackOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        listOf("arm64-v8a"),
        failingSymbolLocator,
        emptyMappingLocator,
      )
    assertThat(fallbackOptions).containsExactly(AdditionalOptions.APP_PKG_NAME, "com.example.app")

    val pceSymbolLocator = symbolLocator { throw ProcessCanceledException() }
    assertThrows(ProcessCanceledException::class.java) {
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        listOf("arm64-v8a"),
        pceSymbolLocator,
        emptyMappingLocator,
      )
    }

    val cancelledSymbolLocator = symbolLocator { throw CancellationException("cancelled") }
    assertThrows(CancellationException::class.java) {
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        listOf("arm64-v8a"),
        cancelledSymbolLocator,
        emptyMappingLocator,
      )
    }
  }

  @Test
  fun testStartupSimpleperfOptionsIncludeMatchingProguardMappingWhenFlagEnabled() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.override(true)
    val otherMappingFile = temporaryFolder.newFile("other_mapping.txt")
    val appMappingFile = temporaryFolder.newFile("app_mapping.txt")

    val mappingLocator = MappingFilesLocator {
      listOf(
        ProfilerR8MappingToken.R8Mapping(otherMappingFile.toPath(), "com.example.other"),
        ProfilerR8MappingToken.R8Mapping(appMappingFile.toPath(), "com.example.app"),
      )
    }

    val config = SimpleperfConfiguration("Callstack Sample")
    val additionalOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        config,
        "com.example.app",
        emptyList(),
        emptySymbolLocator,
        mappingLocator,
      )

    val configBuilder = Trace.TraceConfiguration.newBuilder()
    config.addOptions(configBuilder, additionalOptions)
    assertThat(configBuilder.build().simpleperfOptions.proguardMappingFilesList).containsExactly(appMappingFile.absolutePath)
  }

  @Test
  fun testStartupSimpleperfOptionsSkipProguardMappingWhenFlagDisabled() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.override(false)
    val appMappingFile = temporaryFolder.newFile("app_mapping.txt")
    var mappingQueried = false
    val mappingLocator = MappingFilesLocator {
      mappingQueried = true
      listOf(ProfilerR8MappingToken.R8Mapping(appMappingFile.toPath(), "com.example.app"))
    }

    val additionalOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        emptyList(),
        emptySymbolLocator,
        mappingLocator,
      )

    assertThat(mappingQueried).isFalse()
    assertThat(additionalOptions).containsExactly(AdditionalOptions.APP_PKG_NAME, "com.example.app")
  }

  @Test
  fun testStartupSimpleperfOptionsIgnoreUnmatchedPackageAndEmptyPackage() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.override(true)
    val otherMappingFile = temporaryFolder.newFile("other_mapping.txt")
    val mappingLocator = MappingFilesLocator {
      listOf(ProfilerR8MappingToken.R8Mapping(otherMappingFile.toPath(), "com.example.other"))
    }

    val unmatchedOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        emptyList(),
        emptySymbolLocator,
        mappingLocator,
      )
    assertThat(unmatchedOptions).containsExactly(AdditionalOptions.APP_PKG_NAME, "com.example.app")

    var queriedForEmptyPackage = false
    val trackingLocator = MappingFilesLocator {
      queriedForEmptyPackage = true
      emptyList()
    }
    val emptyPkgOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "",
        emptyList(),
        emptySymbolLocator,
        trackingLocator,
      )
    assertThat(queriedForEmptyPackage).isFalse()
    assertThat(emptyPkgOptions).containsExactly(AdditionalOptions.APP_PKG_NAME, "")
  }

  @Test
  fun testStartupSimpleperfOptionsHandleMappingLookupErrorsAndCancellation() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.override(true)
    val failingLocator = MappingFilesLocator { throw IllegalStateException("simulated lookup failure") }
    val additionalOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        emptyList(),
        emptySymbolLocator,
        failingLocator,
      )
    assertThat(additionalOptions).containsExactly(AdditionalOptions.APP_PKG_NAME, "com.example.app")

    val pceLocator = MappingFilesLocator { throw ProcessCanceledException() }
    assertThrows(ProcessCanceledException::class.java) {
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        emptyList(),
        emptySymbolLocator,
        pceLocator,
      )
    }

    val cancelledLocator = MappingFilesLocator { throw CancellationException("cancelled") }
    assertThrows(CancellationException::class.java) {
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        SimpleperfConfiguration("Callstack Sample"),
        "com.example.app",
        emptyList(),
        emptySymbolLocator,
        cancelledLocator,
      )
    }
  }

  @Test
  fun testCreateProjectSymbolLocatorHandlesLiveAndDisposedProject() {
    val liveLocator = AndroidProfilerLaunchTaskContributor.createProjectSymbolLocator(projectRule.project)
    assertThat(liveLocator.getDirectories("arm64")).isEmpty()

    val disposedProject = mock<Project>()
    whenever(disposedProject.isDisposed).thenReturn(true)

    val disposedLocator = AndroidProfilerLaunchTaskContributor.createProjectSymbolLocator(disposedProject)
    assertThat(disposedLocator.getDirectories("arm64")).isEmpty()
  }

  @Test
  fun testStartupNonSimpleperfOptionsSkipSymbolAndMappingLookups() {
    StudioFlags.PROFILER_DEOBFUSCATION_FOR_CALLSTACK_SAMPLE.override(true)
    var symbolQueried = false
    val symbolLocator = symbolLocator {
      symbolQueried = true
      emptyList()
    }
    var mappingQueried = false
    val mappingLocator = MappingFilesLocator {
      mappingQueried = true
      emptyList()
    }

    val additionalOptions =
      AndroidProfilerLaunchTaskContributor.buildStartupAdditionalOptions(
        ArtSampledConfigurationLegacy("Java/Kotlin Method Sample"),
        "com.example.app",
        listOf("arm64-v8a"),
        symbolLocator,
        mappingLocator,
      )

    assertThat(symbolQueried).isFalse()
    assertThat(mappingQueried).isFalse()
    assertThat(additionalOptions).containsExactly(AdditionalOptions.APP_PKG_NAME, "com.example.app")
  }
}
