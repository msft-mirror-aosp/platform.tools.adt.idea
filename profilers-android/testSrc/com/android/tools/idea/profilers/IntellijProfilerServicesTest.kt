/*
 * Copyright (C) 2023 The Android Open Source Project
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
import com.android.ide.common.repository.GoogleMavenArtifactId
import com.android.tools.idea.execution.common.AndroidSessionInfo
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.profilers.perfetto.traceprocessor.TraceProcessorServiceImpl
import com.android.tools.idea.profilers.perfetto.traceprocessor.TraceProcessorShellService
import com.android.tools.idea.project.AndroidNotification
import com.android.tools.idea.project.hyperlink.NotificationHyperlink
import com.android.tools.idea.projectsystem.AndroidModuleSystem
import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.projectsystem.DependencyType
import com.android.tools.idea.projectsystem.ProjectSystemService
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager
import com.android.tools.idea.projectsystem.RegisteredDependencyCompatibilityResult
import com.android.tools.idea.projectsystem.RegisteredDependencyId
import com.android.tools.idea.projectsystem.RegisteredDependencyQueryId
import com.android.tools.idea.projectsystem.RegisteringModuleSystem
import com.android.tools.idea.run.AndroidRunConfigurationBase
import com.android.tools.idea.run.AndroidRunConfigurationModule
import com.android.tools.idea.run.profiler.CpuProfilerConfig
import com.android.tools.idea.run.profiler.CpuProfilerConfigsState
import com.android.tools.nativeSymbolizer.SymbolFilesLocator
import com.android.tools.profilers.tasks.ProfilerTaskType
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.ide.actions.RevealFileAction
import com.intellij.mock.MockProjectEx
import com.intellij.mock.MockPsiManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.EmptyModuleManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiManager
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.PlatformTestUtil
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.function.LongSupplier
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doCallRealMethod
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class IntellijProfilerServicesTest {

  private lateinit var project: Project
  private lateinit var intellijProfilerServices: IntellijProfilerServices

  @get:Rule val applicationRule = ApplicationRule()

  @get:Rule val disposableRule = DisposableRule()

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val spiesToDispose = mutableListOf<IntellijProfilerServices>()

  @After
  fun tearDownAfterTest() {
    Disposer.dispose(intellijProfilerServices)
    for (spy in spiesToDispose) {
      Disposer.dispose(spy)
    }
  }

  @Before
  fun before() {
    StudioFlags.PROFILER_LEAKCANARY.override(false)
    project = Mockito.spy(MockProjectEx(disposableRule.disposable))
    mockProjectAttributes(project)
    intellijProfilerServices = IntellijProfilerServices(project, Mockito.mock(SymbolFilesLocator::class.java))
    Disposer.register(disposableRule.disposable, intellijProfilerServices)
  }

  @After
  fun after() {
    StudioFlags.PROFILER_TRACEBOX.clearOverride()
    StudioFlags.PROFILER_LEAKCANARY.clearOverride()
    StudioFlags.PROFILER_SYSTEM_TRACE_IN_EDITOR.clearOverride()
    StudioFlags.PROFILER_METHOD_TRACE_IN_EDITOR.clearOverride()
    StudioFlags.PROFILER_TRACE_PROCESSOR_SHELL.clearOverride()
    Disposer.dispose(intellijProfilerServices)
  }

  @Test
  fun featureFlagConfigTraceBoxEnabled() {
    StudioFlags.PROFILER_TRACEBOX.override(true)
    assertTrue(IntellijProfilerServices.FeatureConfigProd().isTraceboxEnabled)
  }

  @Test
  fun featureFlagConfigTraceBoxDisabled() {
    StudioFlags.PROFILER_TRACEBOX.override(false)
    assertFalse(IntellijProfilerServices.FeatureConfigProd().isTraceboxEnabled)
  }

  @Test
  fun featureFlagConfigLeakCanaryEnabled() {
    StudioFlags.PROFILER_LEAKCANARY.override(true)
    assertTrue(IntellijProfilerServices.FeatureConfigProd().isLeakCanaryEnabled)
  }

  @Test
  fun featureFlagConfigLeakCanaryDisabled() {
    StudioFlags.PROFILER_LEAKCANARY.override(false)
    assertFalse(IntellijProfilerServices.FeatureConfigProd().isLeakCanaryEnabled)
  }

  @Test
  fun featureFlagSystemTraceInEditorDisabled() {
    StudioFlags.PROFILER_SYSTEM_TRACE_IN_EDITOR.override(false)
    assertFalse(IntellijProfilerServices.FeatureConfigProd().isSystemTraceInEditorEnabled)
  }

  @Test
  fun featureFlagMethodTraceInEditorDisabled() {
    StudioFlags.PROFILER_METHOD_TRACE_IN_EDITOR.override(false)
    assertFalse(IntellijProfilerServices.FeatureConfigProd().isMethodTraceInEditorEnabled)
  }

  @Test
  fun testGetTaskCpuProfilerConfigs() {
    val result = intellijProfilerServices.getTaskCpuProfilerConfigs(8)
    assertThat(result.size).isEqualTo(4)
    assertThat(result[0].name).isEqualTo("Callstack Sample")
    assertThat(result[1].name).isEqualTo("Java/Kotlin Method Trace")
    assertThat(result[2].name).isEqualTo("Native Allocations")
    assertThat(result[3].name).isEqualTo("System Trace")
  }

  @Test
  fun testGetTaskCpuProfilerConfigsWhenProjectStateChanged() {
    val result = intellijProfilerServices.getTaskCpuProfilerConfigs(9)
    assertThat(result.size).isEqualTo(4)
    assertThat(result[0].name).isEqualTo("Callstack Sample")
    assertThat(result[1].name).isEqualTo("Java/Kotlin Method Trace")
    assertThat(result[2].name).isEqualTo("Native Allocations")
    assertThat(result[3].name).isEqualTo("System Trace")

    val configsToSave: ArrayList<CpuProfilerConfig> = ArrayList()
    configsToSave.add(CpuProfilerConfig("HelloTest1", CpuProfilerConfig.Technology.INSTRUMENTED_JAVA))
    configsToSave.add(CpuProfilerConfig("HelloTest2", CpuProfilerConfig.Technology.SAMPLED_NATIVE))
    // Update configs
    CpuProfilerConfigsState.getInstance(project).taskConfigs = configsToSave

    // Updated config should be reflected
    val resultNew = intellijProfilerServices.getTaskCpuProfilerConfigs(9)
    assertThat(resultNew.size).isEqualTo(2)
    assertThat(resultNew[0].name).isEqualTo("HelloTest1")
    assertThat(resultNew[1].name).isEqualTo("HelloTest2")
  }

  @Test
  fun testGetNativeMemorySamplingRateForCurrentConfig() {
    project = Mockito.spy(MockProjectEx(disposableRule.disposable))
    mockProjectAttributes(project)
    val intellijProfilerServicesNow = IntellijProfilerServices(project, Mockito.mock(SymbolFilesLocator::class.java))
    Disposer.register(disposableRule.disposable, intellijProfilerServicesNow)
    try {
      val result = intellijProfilerServicesNow.getTaskCpuProfilerConfigs(9)
      assertThat(result.size).isEqualTo(4)
      assertThat(result[0].name).isEqualTo("Callstack Sample")
      assertThat(result[1].name).isEqualTo("Java/Kotlin Method Trace")
      assertThat(result[2].name).isEqualTo("Native Allocations")
      assertThat(result[3].name).isEqualTo("System Trace")

      // 2048 is default samplingRateBytes value for native memory
      assertEquals(intellijProfilerServicesNow.nativeAllocationsMemorySamplingRate, 2048)
    } finally {
      Disposer.dispose(intellijProfilerServicesNow)
    }
  }

  @Test
  fun testIsTaskSupportedOnStartup() {
    // The following tasks are supported on startup.
    assertThat(intellijProfilerServices.isTaskSupportedOnStartup(ProfilerTaskType.NATIVE_ALLOCATIONS)).isTrue()
    assertThat(intellijProfilerServices.isTaskSupportedOnStartup(ProfilerTaskType.CALLSTACK_SAMPLE)).isTrue()
    assertThat(intellijProfilerServices.isTaskSupportedOnStartup(ProfilerTaskType.JAVA_KOTLIN_METHOD_RECORDING)).isTrue()
    // The following tasks are NOT supported on startup.
    assertThat(intellijProfilerServices.isTaskSupportedOnStartup(ProfilerTaskType.HEAP_DUMP)).isFalse()
    assertThat(intellijProfilerServices.isTaskSupportedOnStartup(ProfilerTaskType.JAVA_KOTLIN_ALLOCATIONS)).isFalse()
    assertThat(intellijProfilerServices.isTaskSupportedOnStartup(ProfilerTaskType.LIVE_VIEW)).isFalse()
    assertThat(intellijProfilerServices.isTaskSupportedOnStartup(ProfilerTaskType.UNSPECIFIED)).isFalse()
  }

  @Test
  fun testAddDependencyDoesNothingIfDependencyAlreadyExists() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    doReturn(false).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(true)

    mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    verify(mocks.services, never()).showConfirmationDialog(any(), any(), any(), anyOrNull())
    verify(mocks.registeringModuleSystem, never()).registerDependency(any<GoogleMavenArtifactId>(), any())
  }

  @Test
  fun testAddDependencyAbortsForLeakCanaryIfGoogleMavenHasNoStableVersion() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(false).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())

    // Also what happens when offline with nothing cached, or when the build system has no token (like Bazel).
    val unresolvedId = FakeDependencyId("$artifact:+")
    mockLeakCanaryOnGoogleMaven(mocks, unresolvedId, null)

    val future = mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    assertLeakCanaryInjectionAborted(mocks, future)
  }

  @Test
  fun testAddDependencyAddsDependencyAndSyncsIfDialogConfirmed() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(true).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())
    whenever(mocks.syncManager.requestSyncProject(any())).thenReturn(mock())

    // Google Maven has a stable version.
    val unresolvedId = FakeDependencyId("$artifact:+")
    val resolvedId = FakeDependencyId("$artifact:1.0.0")
    mockLeakCanaryOnGoogleMaven(mocks, unresolvedId, resolvedId)

    mocks.services.addDependency(artifact, DependencyType.IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    verify(mocks.services).showConfirmationDialog(any(), eq(artifact), eq(DependencyType.IMPLEMENTATION), eq("$artifact:1.0.0"))
    verify(mocks.registeringModuleSystem).registerDependency(eq(resolvedId), eq(DependencyType.IMPLEMENTATION))
    verify(mocks.syncManager).requestSyncProject(ProjectSystemSyncManager.SyncReason.PROJECT_MODIFIED)
  }

  @Test
  fun testAddDependencyAbortsForLeakCanaryIfResolvedToDynamicVersion() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(true).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())

    val unresolvedId = FakeDependencyId("$artifact:+")
    val resolvedId = FakeDependencyId("$artifact:+")
    mockLeakCanaryOnGoogleMaven(mocks, unresolvedId, resolvedId)

    val future = mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    assertLeakCanaryInjectionAborted(mocks, future)
  }

  @Test
  fun testAddDependencyAbortsForLeakCanaryIfResolvedToPreviewVersion() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(true).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())

    val unresolvedId = FakeDependencyId("$artifact:+")
    val resolvedId = FakeDependencyId("$artifact:1.1.0-alpha01")
    mockLeakCanaryOnGoogleMaven(mocks, unresolvedId, resolvedId)

    val future = mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    assertLeakCanaryInjectionAborted(mocks, future)
  }

  @Test
  fun testAddDependencyAbortsForLeakCanaryIfVersionResolutionFails() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(true).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())

    val unresolvedId = FakeDependencyId("$artifact:+")
    whenever(mocks.registeringModuleSystem.getRegisteredDependencyId(artifact)).thenReturn(unresolvedId)
    doThrow(RuntimeException("Network failure")).whenever(mocks.services).findNewestStableDependencyId(any(), eq(artifact))

    val future = mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    assertLeakCanaryInjectionAborted(mocks, future)
  }

  @Test
  fun testAddDependencyKeepsExistingBehaviorForNonLeakCanaryArtifact() {
    // The stable version check is only for LeakCanary. Other artifacts keep the '+' fallback.
    val artifact = GoogleMavenArtifactId.ANDROIDX_APPCOMPAT
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(false).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())

    val unresolvedId = FakeDependencyId("$artifact:+")
    whenever(mocks.registeringModuleSystem.getRegisteredDependencyId(artifact)).thenReturn(unresolvedId)
    whenever(mocks.registeringModuleSystem.analyzeDependencyCompatibility(any())).thenReturn(null)

    mocks.services.addDependency(artifact, DependencyType.IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    verify(mocks.services).showConfirmationDialog(any(), eq(artifact), eq(DependencyType.IMPLEMENTATION), eq("$artifact:+"))
    verify(mocks.registeringModuleSystem, never()).registerDependency(any<RegisteredDependencyId>(), any())
    verify(mocks.services, never()).findNewestStableDependencyId(any(), any())
  }

  @Test
  fun testAddDependencyDoesNotCacheFailedLeakCanaryLookup() {
    // A failed lookup is not remembered, so the next try asks Google Maven again.
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(false).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())

    val unresolvedId = FakeDependencyId("$artifact:+")
    whenever(mocks.registeringModuleSystem.getRegisteredDependencyId(artifact)).thenReturn(unresolvedId)
    doThrow(RuntimeException("Network failure"))
      .doReturn(FakeDependencyId("$artifact:1.0.0"))
      .whenever(mocks.services)
      .findNewestStableDependencyId(any(), eq(artifact))

    val future = mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    assertLeakCanaryInjectionAborted(mocks, future)
    assertThat(mocks.services.dependencyVersionResolver.getCached(leakCanaryKey())).isNull()

    mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    verify(mocks.services).showConfirmationDialog(any(), eq(artifact), eq(DependencyType.DEBUG_IMPLEMENTATION), eq("$artifact:1.0.0"))
  }

  @Test
  fun testAddDependencyShowsLeakCanaryDialogOnFirstTryEvenIfRepositorySearchHangs() {
    // b/593281775: LeakCanary asks only Google Maven, so a slow search of all repositories can't make the first try fail.
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(false).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())
    whenever(mocks.registeringModuleSystem.analyzeDependencyCompatibility(any()))
      .thenReturn(SettableFuture.create<RegisteredDependencyCompatibilityResult<RegisteredDependencyId>>())

    val unresolvedId = FakeDependencyId("$artifact:+")
    mockLeakCanaryOnGoogleMaven(mocks, unresolvedId, FakeDependencyId("$artifact:1.1.0"))
    // Use the real background thread here. There is only one try, so nothing can race.
    doCallRealMethod().whenever(mocks.services).googleMavenLookupExecutor

    mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    verify(mocks.services).showConfirmationDialog(any(), eq(artifact), eq(DependencyType.DEBUG_IMPLEMENTATION), eq("$artifact:1.1.0"))
    verify(mocks.registeringModuleSystem, never()).analyzeDependencyCompatibility(any())
  }

  @Test
  fun testAddDependencyReusesRecentlyResolvedVersion() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(false).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())

    val unresolvedId = FakeDependencyId("$artifact:+")
    mockLeakCanaryOnGoogleMaven(mocks, unresolvedId, FakeDependencyId("$artifact:1.0.0"))

    repeat(2) {
      mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
      ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }
    }

    // The second try uses the cached version, no new lookup.
    verify(mocks.services, times(1)).findNewestStableDependencyId(any(), eq(artifact))
    verify(mocks.services, times(2))
      .showConfirmationDialog(any(), eq(artifact), eq(DependencyType.DEBUG_IMPLEMENTATION), eq("$artifact:1.0.0"))
  }

  @Test
  fun testAddDependencyLooksUpVersionAgainAfterCacheExpires() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    var nowNs = 1_000L
    val mocks = setupDependencyMocks(DependencyVersionResolver(LongSupplier { nowNs }, TimeUnit.SECONDS.toMillis(20)))
    whenever(mocks.androidModuleSystem.hasResolvedDependency(any())).thenReturn(false)
    doReturn(false).whenever(mocks.services).showConfirmationDialog(any(), any(), any(), anyOrNull())

    val unresolvedId = FakeDependencyId("$artifact:+")
    mockLeakCanaryOnGoogleMaven(mocks, unresolvedId, FakeDependencyId("$artifact:1.0.0"))

    mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    nowNs += DependencyVersionResolver.CACHE_TTL_NS + 1
    mocks.services.addDependency(artifact, DependencyType.DEBUG_IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    verify(mocks.services, times(2)).findNewestStableDependencyId(any(), eq(artifact))
  }

  @Test
  fun testDisposeDisposesDependencyVersionResolver() {
    val resolver = DependencyVersionResolver()
    val services = IntellijProfilerServices(project, mock<SymbolFilesLocator>(), resolver)
    assertThat(resolver.cache(leakCanaryKey(), FakeDependencyId("${GoogleMavenArtifactId.LEAKCANARY}:1.0.0"))).isTrue()

    Disposer.dispose(services)

    assertThat(resolver.getCached(leakCanaryKey())).isNull()
  }

  @Test
  fun testAddDependencyReturnsFalseIfModuleIsNull() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.configurationModule.module).thenReturn(null)

    val future = mocks.services.addDependency(artifact, DependencyType.IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    assertThat(future.get()).isFalse()
    verify(mocks.services, never()).showConfirmationDialog(any(), any(), any(), anyOrNull())
  }

  @Test
  fun testAddDependencyReturnsFalseIfRegisteringModuleSystemIsNull() {
    val artifact = GoogleMavenArtifactId.LEAKCANARY
    val mocks = setupDependencyMocks()
    whenever(mocks.androidModuleSystem.getRegisteringModuleSystem()).thenReturn(null)

    val future = mocks.services.addDependency(artifact, DependencyType.IMPLEMENTATION)
    ApplicationManager.getApplication().invokeAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    assertThat(future.get()).isFalse()
    verify(mocks.services, never()).showConfirmationDialog(any(), any(), any(), anyOrNull())
  }

  private data class DependencyMocks(
    val services: IntellijProfilerServices,
    val androidModuleSystem: AndroidModuleSystem,
    val registeringModuleSystem: RegisteringModuleSystem<RegisteredDependencyQueryId, RegisteredDependencyId>,
    val syncManager: ProjectSystemSyncManager,
    val runManager: RunManager,
    val configurationModule: AndroidRunConfigurationModule,
  )

  private fun setupDependencyMocks(resolver: DependencyVersionResolver = DependencyVersionResolver()): DependencyMocks {
    val projectSystemService = mock<ProjectSystemService>()
    val androidProjectSystem = mock<AndroidProjectSystem>()
    val androidModuleSystem = mock<AndroidModuleSystem>()
    val registeringModuleSystem = mock<RegisteringModuleSystem<RegisteredDependencyQueryId, RegisteredDependencyId>>()
    val syncManager = mock<ProjectSystemSyncManager>()
    val runManager = mock<RunManager>()
    val configurationSettings = mock<RunnerAndConfigurationSettings>()
    val androidConfiguration = mock<AndroidRunConfigurationBase>()
    val configurationModule = mock<AndroidRunConfigurationModule>()
    val module = mock<Module>()
    val featureTracker = mock<com.android.tools.profilers.analytics.FeatureTracker>()

    // Register services on the project so static helpers like ProjectSystemUtil can find them
    (project as MockProjectEx).registerService(ProjectSystemService::class.java, projectSystemService)
    (project as MockProjectEx).registerService(RunManager::class.java, runManager)

    whenever(projectSystemService.projectSystem).thenReturn(androidProjectSystem)
    whenever(androidProjectSystem.getModuleSystem(any())).thenReturn(androidModuleSystem)
    whenever(androidProjectSystem.getSyncManager()).thenReturn(syncManager)
    whenever(androidModuleSystem.getRegisteringModuleSystem()).thenReturn(registeringModuleSystem)

    whenever(runManager.selectedConfiguration).thenReturn(configurationSettings)
    whenever(configurationSettings.configuration).thenReturn(androidConfiguration)
    whenever(androidConfiguration.configurationModule).thenReturn(configurationModule)
    whenever(configurationModule.module).thenReturn(module)
    whenever(module.name).thenReturn("app")
    whenever(module.project).thenReturn(project)

    // Re-create services as a spy for this test
    val actualInstance = IntellijProfilerServices(project, mock<SymbolFilesLocator>(), resolver)
    Disposer.register(disposableRule.disposable, actualInstance)
    val servicesSpy = spy(actualInstance)
    doReturn(featureTracker).whenever(servicesSpy).featureTracker
    // Run the Google Maven lookup right away, so each try is fully done before the next one starts.
    doReturn(MoreExecutors.directExecutor()).whenever(servicesSpy).googleMavenLookupExecutor
    spiesToDispose.add(actualInstance)

    return DependencyMocks(servicesSpy, androidModuleSystem, registeringModuleSystem, syncManager, runManager, configurationModule)
  }

  /** A [RegisteredDependencyId] whose [toString] returns a Gradle coordinate, mirroring `GradleRegisteredDependencyId`. */
  private class FakeDependencyId(private val coordinate: String) : RegisteredDependencyId {
    override fun toString(): String = coordinate
  }

  /** The lookup key for LeakCanary in the "app" module used by [setupDependencyMocks]. */
  private fun leakCanaryKey() = DependencyVersionResolver.Key("app", GoogleMavenArtifactId.LEAKCANARY)

  /** Makes the Google Maven lookup for LeakCanary return [pinnedId]. Null means no stable version, or no build system token. */
  private fun mockLeakCanaryOnGoogleMaven(mocks: DependencyMocks, unresolvedId: RegisteredDependencyId, pinnedId: RegisteredDependencyId?) {
    whenever(mocks.registeringModuleSystem.getRegisteredDependencyId(GoogleMavenArtifactId.LEAKCANARY)).thenReturn(unresolvedId)
    doReturn(pinnedId).whenever(mocks.services).findNewestStableDependencyId(any(), eq(GoogleMavenArtifactId.LEAKCANARY))
  }

  private fun assertLeakCanaryInjectionAborted(mocks: DependencyMocks, future: CompletableFuture<Boolean>) {
    assertThat(future.get()).isFalse()
    verify(mocks.services, never()).showConfirmationDialog(any(), any(), any(), anyOrNull())
    verify(mocks.registeringModuleSystem, never()).registerDependency(any<RegisteredDependencyId>(), any())
    verify(project.getService(AndroidNotification::class.java))
      .showBalloon(
        eq("LeakCanary"),
        eq(IntellijProfilerServices.LEAKCANARY_VERSION_NOT_RESOLVED_MESSAGE),
        eq(NotificationType.WARNING),
      )
  }

  private fun mockProjectAttributes(project: Project) {
    val moduleManager = EmptyModuleManager(project)
    val psiManger = MockPsiManager(project)
    val cpuProfilerStateSpy = Mockito.spy(CpuProfilerConfigsState())
    val androidNotification = mock<AndroidNotification>()
    whenever(project.getService(CpuProfilerConfigsState::class.java)).thenReturn(cpuProfilerStateSpy)
    whenever(project.getService(ModuleManager::class.java)).thenReturn(moduleManager)
    whenever(project.getService(PsiManager::class.java)).thenReturn(psiManger)
    whenever(project.getService(AndroidNotification::class.java)).thenReturn(androidNotification)
  }

  @Test
  fun writeFileShowsSuccessNotification() {
    val androidNotification = project.getService(AndroidNotification::class.java)
    val tempFile = File.createTempFile("test_recording", ".trace")
    tempFile.deleteOnExit()

    intellijProfilerServices.writeFile(
      tempFile,
      { fos -> fos.write("test_data".toByteArray()) },
      null,
      EmptyProgressIndicator(),
    )

    assertTrue(tempFile.exists())
    assertEquals("test_data", tempFile.readText())
    if (RevealFileAction.isSupported()) {
      verify(androidNotification)
        .showBalloon(
          eq("Export Successful"),
          eq("Exported recording to ${tempFile.name}"),
          eq(NotificationType.INFORMATION),
          eq(AndroidNotification.BALLOON_GROUP),
          eq(true),
          any<NotificationHyperlink>(),
        )
    } else {
      verify(androidNotification)
        .showBalloon(
          eq("Export Successful"),
          eq("Exported recording to ${tempFile.name}"),
          eq(NotificationType.INFORMATION),
          eq(AndroidNotification.BALLOON_GROUP),
        )
    }
  }

  @Test
  fun writeFileShowsErrorNotificationOnFailure() {
    val androidNotification = project.getService(AndroidNotification::class.java)
    val parentAsFile = File.createTempFile("fake_dir", ".tmp")
    parentAsFile.deleteOnExit()
    val uncreatableDir = File(parentAsFile, "uncreatable_dir")
    val nonExistentDirFile = File(uncreatableDir, "test.trace")

    intellijProfilerServices.writeFile(
      nonExistentDirFile,
      { fos -> fos.write("data".toByteArray()) },
      null,
      EmptyProgressIndicator(),
    )

    verify(androidNotification)
      .showBalloon(
        eq("Export Failed"),
        eq("Could not create directory: ${uncreatableDir.path}"),
        eq(NotificationType.ERROR),
        eq(AndroidNotification.BALLOON_GROUP),
      )
  }

  @Test
  fun revealHyperlinkUsesStableIdentifier() {
    val tempFile = File.createTempFile("test recording & more", ".trace")
    tempFile.deleteOnExit()

    val hyperlink = intellijProfilerServices.createRevealHyperlink(tempFile)

    // The id is embedded into an HTML href and compared back verbatim, so it must not depend on the file path.
    assertEquals(IntellijProfilerServices.REVEAL_FILE_HYPERLINK_ID, hyperlink.url)
    assertThat(hyperlink.toHtml()).contains(RevealFileAction.getActionName())
  }

  @Test
  fun writeFileShowsErrorNotificationOnWriteFailure() {
    val androidNotification = project.getService(AndroidNotification::class.java)
    val tempFile = File.createTempFile("test_recording", ".trace")
    tempFile.deleteOnExit()

    intellijProfilerServices.writeFile(tempFile, { throw IOException("disk full") }, null, EmptyProgressIndicator())

    // Opening the stream truncates the file, so a failed write must not leave an empty one behind.
    assertFalse(tempFile.exists())
    verify(androidNotification)
      .showBalloon(
        eq("Export Failed"),
        eq("Failed to export recording to ${tempFile.name}: disk full"),
        eq(NotificationType.ERROR),
        eq(AndroidNotification.BALLOON_GROUP),
      )
  }

  @Test
  fun writeFileRethrowsCancellationWithoutNotification() {
    val androidNotification = project.getService(AndroidNotification::class.java)
    val tempFile = File.createTempFile("test_recording", ".trace")
    tempFile.deleteOnExit()

    assertFailsWith<ProcessCanceledException> {
      intellijProfilerServices.writeFile(tempFile, { throw ProcessCanceledException() }, null, EmptyProgressIndicator())
    }

    // A cancelled export is not a failure, so no balloon should be shown. The partly written file is removed.
    assertFalse(tempFile.exists())
    verifyNoInteractions(androidNotification)
  }

  @Test
  fun writeFileDeletesFileWhenUserCancels() {
    val androidNotification = project.getService(AndroidNotification::class.java)
    val tempFile = File.createTempFile("test_recording", ".trace")
    tempFile.deleteOnExit()
    val indicator = EmptyProgressIndicator()

    // The user clicks Cancel while the writer runs. The writer can't stop, so it still finishes.
    assertFailsWith<ProcessCanceledException> {
      intellijProfilerServices.writeFile(
        tempFile,
        { fos ->
          indicator.cancel()
          fos.write("test_data".toByteArray())
        },
        null,
        indicator,
      )
    }

    // The finished file is thrown away and no "Export Successful" balloon is shown.
    assertFalse(tempFile.exists())
    verifyNoInteractions(androidNotification)
  }

  @Test
  fun writeFileDoesNothingWhenCancelledBeforeStart() {
    val androidNotification = project.getService(AndroidNotification::class.java)
    val existingFile = File.createTempFile("test_recording", ".trace")
    existingFile.deleteOnExit()
    existingFile.writeText("old_data")
    val indicator = EmptyProgressIndicator()
    indicator.cancel()
    var writeCalled = false

    assertFailsWith<ProcessCanceledException> {
      intellijProfilerServices.writeFile(existingFile, { writeCalled = true }, null, indicator)
    }

    // The existing file the user chose to replace must be left as it was.
    assertFalse(writeCalled)
    assertEquals("old_data", existingFile.readText())
    verifyNoInteractions(androidNotification)
  }

  @Test
  fun saveFileWritesInCancellableBackgroundTask() {
    val tempFile = File.createTempFile("test_recording", ".trace")
    tempFile.deleteOnExit()
    val services = spy(intellijProfilerServices)
    var task: Task.Backgroundable? = null
    doAnswer { invocation ->
        task = invocation.getArgument(0)
        null
      }
      .whenever(services)
      .runExportTask(any())
    var writeCalled = false

    ApplicationManager.getApplication().invokeAndWait {
      services.saveFile(
        tempFile,
        { fos ->
          writeCalled = true
          fos.write("test_data".toByteArray())
        },
        null,
      )
    }

    // saveFile must hand the write to a task and return, so a slow export does not freeze the UI.
    val exportTask = task!!
    assertThat(writeCalled).isFalse()
    assertThat(exportTask.isCancellable).isTrue()
    assertThat(exportTask.title).isEqualTo("Exporting ${tempFile.name}")

    // The progress manager runs the task on a background thread.
    ApplicationManager.getApplication().executeOnPooledThread { exportTask.run(EmptyProgressIndicator()) }.get(10, TimeUnit.SECONDS)

    assertThat(writeCalled).isTrue()
    assertEquals("test_data", tempFile.readText())
  }

  @Test
  fun saveFileWritesFileThroughProgressManager() {
    val tempFile = File.createTempFile("test_recording", ".trace")
    tempFile.deleteOnExit()

    // In unit test mode the progress manager runs the task right away, on the calling thread.
    intellijProfilerServices.saveFile(tempFile, { fos -> fos.write("test_data".toByteArray()) }, null)

    assertEquals("test_data", tempFile.readText())
  }

  @Test
  fun testGetProguardMappingForAppReturnsNullWhenNotDeployed() {
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-1", "com.example.app")).isNull()
  }

  @Test
  fun testGetProguardMappingForAppUsesDeployedVariantMappingRegardlessOfDropdownChanges() {
    val mappingPath = temporaryFolder.newFile("mapping.txt").absolutePath
    val mockLocator = mock<MappingFilesLocator>()
    val sessionInfo = createSessionInfo("device-1")

    // 1. Deploy "debug" (unobfuscated) -> switching dropdown to "release" without redeploying still returns null
    whenever(mockLocator.getMappings()).thenReturn(emptyMap())
    ProfilerExecutionListener.recordDeployment(project, sessionInfo, mockLocator)
    whenever(mockLocator.getMappings()).thenReturn(mapOf("com.example.app" to mappingPath))
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-1", "com.example.app")).isNull()

    // 2. Deploy "release" (obfuscated) -> switching dropdown to "debug" without redeploying still returns "release" mapping
    ProfilerExecutionListener.recordDeployment(project, sessionInfo, mockLocator)
    whenever(mockLocator.getMappings()).thenReturn(emptyMap())
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-1", "com.example.app")).isEqualTo(mappingPath)

    // 3. Redeploy "debug" (unobfuscated) -> overwrites record to null
    ProfilerExecutionListener.recordDeployment(project, sessionInfo, mockLocator)
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-1", "com.example.app")).isNull()
  }

  @Test
  fun testGetProguardMappingForAppReturnsNullWhenMappingModifiedOrDeletedAfterDeploy() {
    val mappingFile = temporaryFolder.newFile("mapping.txt")
    val mappingPath = mappingFile.absolutePath
    val mockLocator = mock<MappingFilesLocator>()
    whenever(mockLocator.getMappings()).thenReturn(mapOf("com.example.app" to mappingPath))
    val sessionInfo = createSessionInfo("device-1")

    // Rebuild without redeploying (mapping.txt modified on disk) -> returns null
    ProfilerExecutionListener.recordDeployment(project, sessionInfo, mockLocator)
    mappingFile.setLastModified(mappingFile.lastModified() + 10_000L)
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-1", "com.example.app")).isNull()

    // Redeploy with updated mapping, then delete mapping.txt from disk -> returns null
    ProfilerExecutionListener.recordDeployment(project, sessionInfo, mockLocator)
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-1", "com.example.app")).isEqualTo(mappingPath)
    assertTrue(mappingFile.delete())
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-1", "com.example.app")).isNull()
  }

  @Test
  fun testGetProguardMappingForAppRecordsMultiDeviceDeployViaProcessStarted() {
    val mappingPath = temporaryFolder.newFile("mapping.txt").absolutePath
    val mockLocator = mock<MappingFilesLocator>()
    whenever(mockLocator.getMappings()).thenReturn(mapOf("com.example.app" to mappingPath))
    val handler = NopProcessHandler()
    createSessionInfo("device-1", "device-2", handler = handler)
    val env = mock<ExecutionEnvironment>()
    whenever(env.project).thenReturn(project)

    ProfilerExecutionListener({ mockLocator }, MoreExecutors.directExecutor()).processStarted("Run", env, handler)

    assertThat(intellijProfilerServices.getProguardMappingForApp("device-1", "com.example.app")).isEqualTo(mappingPath)
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-2", "com.example.app")).isEqualTo(mappingPath)
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-3", "com.example.app")).isNull()
    assertThat(intellijProfilerServices.getProguardMappingForApp("device-1", "com.other.app")).isNull()
  }

  @Test
  fun testGetTraceProcessorServiceFollowsShellFlagAndLegacyAlwaysUsesTpd() {
    StudioFlags.PROFILER_TRACE_PROCESSOR_SHELL.override(true)
    assertThat(intellijProfilerServices.traceProcessorService).isInstanceOf(TraceProcessorShellService::class.java)
    assertThat(intellijProfilerServices.legacyTraceProcessorService).isInstanceOf(TraceProcessorServiceImpl::class.java)

    StudioFlags.PROFILER_TRACE_PROCESSOR_SHELL.override(false)
    assertThat(intellijProfilerServices.traceProcessorService).isInstanceOf(TraceProcessorServiceImpl::class.java)
    assertThat(intellijProfilerServices.legacyTraceProcessorService).isInstanceOf(TraceProcessorServiceImpl::class.java)
  }

  private fun createSessionInfo(
    vararg deviceSerials: String,
    handler: NopProcessHandler = NopProcessHandler(),
  ): AndroidSessionInfo {
    val devices = deviceSerials.map { serial ->
      mock<IDevice>().also { whenever(it.serialNumber).thenReturn(serial) }
    }
    return AndroidSessionInfo.create(handler, devices, "com.example.app")
  }
}
