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
package com.android.tools.idea.res

import com.android.SdkConstants
import com.android.testutils.waitForCondition
import com.android.tools.idea.project.DefaultModuleSystem
import com.android.tools.idea.projectsystem.AndroidModuleSystem
import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.projectsystem.ClassContent
import com.android.tools.idea.projectsystem.ClassFileFinder
import com.android.tools.idea.projectsystem.PROJECT_SYSTEM_BUILD_TOPIC
import com.android.tools.idea.projectsystem.PROJECT_SYSTEM_SYNC_TOPIC
import com.android.tools.idea.projectsystem.ProjectSystemBuildManager
import com.android.tools.idea.projectsystem.ProjectSystemService
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager
import com.android.tools.idea.projectsystem.getModuleSystem
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.AndroidProjectRule.Companion.onDisk
import com.android.tools.idea.testing.JavacUtil
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.intellij.codeInsight.completion.CompletionPhase
import com.intellij.codeInsight.completion.impl.CompletionServiceImpl
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.application.WriteActionListener
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiTreeChangeAdapter
import com.intellij.psi.PsiTreeChangeEvent
import com.intellij.psi.impl.AnyPsiChangeListener
import com.intellij.psi.impl.PsiManagerImpl
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.EDT
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.kotlin.analysis.api.KaPlatformInterface
import org.jetbrains.kotlin.analysis.api.platform.analysisMessageBus
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEventListener
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModuleOutOfBlockModificationEvent
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.util.toKaModulesForModificationEvents
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.AdditionalAnswers.delegatesTo
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock

@RunWith(JUnit4::class)
class ProjectLightResourceClassServiceTest {
  @get:Rule val rule: AndroidProjectRule = onDisk()
  @get:Rule val tempFolder = TemporaryFolder()

  private data class ObservedWriteAction(val ranOnEdt: Boolean)

  private fun getProjectRClass(): PsiClass = runReadAction {
    ProjectLightResourceClassService.getInstance(rule.project).getLightRClassesDefinedByModule(rule.module).single()
  }

  private fun publishSuccessfulBuild() {
    rule.project.messageBus
      .syncPublisher(PROJECT_SYSTEM_BUILD_TOPIC)
      .buildCompleted(
        ProjectSystemBuildManager.BuildResult(
          ProjectSystemBuildManager.BuildMode.COMPILE_OR_ASSEMBLE,
          ProjectSystemBuildManager.BuildStatus.SUCCESS,
        )
      )
  }

  private fun compileRClass(outputDir: File, packageName: String, appNameId: Int, appColorId: Int? = null) {
    val srcDir = tempFolder.newFolder()
    val colorClass =
      if (appColorId != null) {
        """
            public static final class color {
              public static final int app_color = $appColorId;
            }
        """
      } else ""
    val rJava =
      File(srcDir, "R.java").apply {
        writeText(
          """
          package $packageName;

          public final class R {
            public static final class string {
              public static final int app_name = $appNameId;
            }
          $colorClass
          }
          """
            .trimIndent()
        )
      }
    val exitCode = JavacUtil.getJavac().run(null, null, null, "-d", outputDir.path, rJava.path)
    assertThat(exitCode).isEqualTo(0)
  }

  private fun compileRClassBytes(packageName: String, appNameId: Int, appColorId: Int? = null): Map<String, ByteArray> {
    val outputDir = tempFolder.newFolder()
    compileRClass(outputDir, packageName, appNameId, appColorId)
    val pkgDir = File(outputDir, packageName.replace('.', File.separatorChar))
    return buildMap {
      put("$packageName.R", File(pkgDir, "R.class").readBytes())
      put("$packageName.R\$string", File(pkgDir, "R\$string.class").readBytes())
      if (appColorId != null) {
        put("$packageName.R\$color", File(pkgDir, "R\$color.class").readBytes())
      }
    }
  }

  private fun replaceModuleClassFileFinder(finder: ClassFileFinder) {
    val projectSystemService = ProjectSystemService.getInstance(rule.project)
    val originalProjectSystem = projectSystemService.projectSystem
    val originalModuleSystem = rule.module.getModuleSystem()
    val customModuleSystem =
      object : AndroidModuleSystem by originalModuleSystem {
        override val moduleClassFileFinder: ClassFileFinder = finder
      }
    val customProjectSystem =
      object : AndroidProjectSystem by originalProjectSystem {
        override fun getModuleSystem(module: Module): AndroidModuleSystem =
          if (module == rule.module) customModuleSystem else originalProjectSystem.getModuleSystem(module)
      }
    runInEdtAndWait { projectSystemService.replaceProjectSystemForTests(customProjectSystem) }
    IndexingTestUtil.waitUntilIndexesAreReady(rule.project)
  }

  @Test
  fun buildRefreshesFinalRClassBackingIdsWithoutDroppingGlobalPsiCaches() {
    rule.fixture.addFileToProject(
      "AndroidManifest.xml",
      "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"com.example\"/>",
    )
    rule.fixture.addFileToProject(
      "res/values/strings.xml",
      "<resources><string name=\"app_name\">My App</string></resources>",
    )
    val compilerOutputDir = tempFolder.newFolder()
    ModuleRootModificationUtil.updateModel(rule.module) { model ->
      val ext = model.getModuleExtension(CompilerModuleExtension::class.java)
      ext.inheritCompilerOutputPath(false)
      ext.setCompilerOutputPath(VfsUtilCore.pathToUrl(compilerOutputDir.path))
    }

    val packageName = rule.module.getModuleSystem().getPackageName()!!
    compileRClass(compilerOutputDir, packageName, appNameId = 0x7f010001)

    val javaFile =
      rule.fixture.addFileToProject(
        "src/com/example/UseR.java",
        """
        package com.example;
        public class UseR {
          public static final int APP_NAME = $packageName.R.string.app_name;
        }
        """
          .trimIndent(),
      ) as PsiJavaFile

    val rClass = getProjectRClass()
    assertThat(rClass.name).isEqualTo("R")
    assertWithMessage("Before a build, the same R class should be returned").that(getProjectRClass()).isSameAs(rClass)

    val idBeforeBuild = runReadAction {
      rClass.findInnerClassByName("string", false)!!.findFieldByName("app_name", false)!!.computeConstantValue()
    }
    assertThat(idBeforeBuild).isEqualTo(0x7f010001)
    val javaConstantBeforeBuild = runReadAction {
      val initializer = javaFile.classes.single().findFieldByName("APP_NAME", false)!!.initializer!!
      JavaPsiFacade.getInstance(rule.project).constantEvaluationHelper.computeConstantExpression(initializer)
    }
    assertThat(javaConstantBeforeBuild).isEqualTo(0x7f010001)

    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val observedWriteActions = CopyOnWriteArrayList<ObservedWriteAction>()
    val resolveCacheDrops = AtomicInteger(0)
    val unloadedPsiEvents = AtomicInteger(0)
    ApplicationManagerEx.getApplicationEx()
      .addWriteActionListener(
        object : WriteActionListener {
          override fun writeActionStarted(action: Class<*>) {
            if (action.name.startsWith("com.android.tools.idea.res.ProjectLightResourceClassService$")) {
              observedWriteActions.add(ObservedWriteAction(EDT.isCurrentThreadEdt()))
            }
          }
        },
        rule.testRootDisposable,
      )
    rule.project.messageBus
      .connect(rule.testRootDisposable)
      .subscribe(
        PsiManagerImpl.ANY_PSI_CHANGE_TOPIC,
        object : AnyPsiChangeListener {
          override fun beforePsiChanged(isPhysical: Boolean) {
            resolveCacheDrops.incrementAndGet()
          }
        },
      )
    PsiManager.getInstance(rule.project)
      .addPsiTreeChangeListener(
        object : PsiTreeChangeAdapter() {
          override fun propertyChanged(event: PsiTreeChangeEvent) {
            if (event.propertyName == PsiTreeChangeEvent.PROP_UNLOADED_PSI) {
              unloadedPsiEvents.incrementAndGet()
            }
          }
        },
        rule.testRootDisposable,
      )

    val javaLangModCountBefore = PsiModificationTracker.getInstance(rule.project).forLanguage(JavaLanguage.INSTANCE).modificationCount

    compileRClass(compilerOutputDir, packageName, appNameId = 0x7f010002)
    runInEdtAndWait { publishSuccessfulBuild() }

    waitForCondition(5, TimeUnit.SECONDS) { resolveCacheDrops.get() > 0 }
    ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val idAfterBuild = runReadAction {
      getProjectRClass().findInnerClassByName("string", false)!!.findFieldByName("app_name", false)!!.computeConstantValue()
    }
    assertThat(idAfterBuild).isEqualTo(0x7f010002)
    val javaConstantAfterBuild = runReadAction {
      val initializer = javaFile.classes.single().findFieldByName("APP_NAME", false)!!.initializer!!
      JavaPsiFacade.getInstance(rule.project).constantEvaluationHelper.computeConstantExpression(initializer)
    }
    assertWithMessage("JavaConstantExpressionEvaluator cache should refresh after build").that(javaConstantAfterBuild).isEqualTo(0x7f010002)
    assertThat(getProjectRClass()).isSameAs(rClass)
    assertWithMessage("Build should not fire PROP_UNLOADED_PSI (global dropPsiCaches())").that(unloadedPsiEvents.get()).isEqualTo(0)
    assertWithMessage("Build should not advance all-languages modification tracker")
      .that(PsiModificationTracker.getInstance(rule.project).forLanguage(JavaLanguage.INSTANCE).modificationCount)
      .isEqualTo(javaLangModCountBefore)
    assertThat(observedWriteActions).isNotEmpty()
    assertThat(observedWriteActions.none(ObservedWriteAction::ranOnEdt)).isTrue()
  }

  @Test
  fun buildSkipsInvalidationForNonFinalRClass() {
    (rule.module.getModuleSystem() as DefaultModuleSystem).applicationRClassConstantIds = false
    val rClass = getProjectRClass()
    assertThat(rClass.name).isEqualTo("R")

    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val resolveCacheDrops = AtomicInteger(0)
    rule.project.messageBus
      .connect(rule.testRootDisposable)
      .subscribe(
        PsiManagerImpl.ANY_PSI_CHANGE_TOPIC,
        object : AnyPsiChangeListener {
          override fun beforePsiChanged(isPhysical: Boolean) {
            resolveCacheDrops.incrementAndGet()
          }
        },
      )

    runInEdtAndWait { publishSuccessfulBuild() }
    ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(resolveCacheDrops.get()).isEqualTo(0)
    assertThat(getProjectRClass()).isSameAs(rClass)
  }

  @Test
  fun buildSkipsInvalidationWhenNoModuleRClassCached() {
    // Ensure the service is initialized without populating moduleClassesCache.
    ProjectLightResourceClassService.getInstance(rule.project)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val resolveCacheDrops = AtomicInteger(0)
    rule.project.messageBus
      .connect(rule.testRootDisposable)
      .subscribe(
        PsiManagerImpl.ANY_PSI_CHANGE_TOPIC,
        object : AnyPsiChangeListener {
          override fun beforePsiChanged(isPhysical: Boolean) {
            resolveCacheDrops.incrementAndGet()
          }
        },
      )

    runInEdtAndWait { publishSuccessfulBuild() }
    ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(resolveCacheDrops.get()).isEqualTo(0)
  }

  @Test
  fun burstBuildsCoalesceIntoSingleBackgroundWriteAction() {
    getProjectRClass()
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val observedWriteActions = CopyOnWriteArrayList<ObservedWriteAction>()
    ApplicationManagerEx.getApplicationEx()
      .addWriteActionListener(
        object : WriteActionListener {
          override fun writeActionStarted(action: Class<*>) {
            if (action.name.startsWith("com.android.tools.idea.res.ProjectLightResourceClassService$")) {
              observedWriteActions.add(ObservedWriteAction(EDT.isCurrentThreadEdt()))
            }
          }
        },
        rule.testRootDisposable,
      )

    // Hold a read lock while firing multiple build completions so no write action can start until all are queued.
    runReadAction { repeat(5) { publishSuccessfulBuild() } }

    waitForCondition(5, TimeUnit.SECONDS) { observedWriteActions.isNotEmpty() }
    ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(observedWriteActions).hasSize(1)
    assertThat(observedWriteActions.single().ranOnEdt).isFalse()
  }

  @Test
  fun syncInvalidatesRClassAndDropsPsiCachesOffEdt() {
    val rClass = getProjectRClass()
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val observedWriteActions = CopyOnWriteArrayList<ObservedWriteAction>()
    ApplicationManagerEx.getApplicationEx()
      .addWriteActionListener(
        object : WriteActionListener {
          override fun writeActionStarted(action: Class<*>) {
            if (action.name.startsWith("com.android.tools.idea.res.ProjectLightResourceClassService$")) {
              observedWriteActions.add(ObservedWriteAction(EDT.isCurrentThreadEdt()))
            }
          }
        },
        rule.testRootDisposable,
      )
    val psiModCountBefore = PsiModificationTracker.getInstance(rule.project).modificationCount

    runInEdtAndWait {
      rule.project.messageBus.syncPublisher(PROJECT_SYSTEM_SYNC_TOPIC).syncEnded(ProjectSystemSyncManager.SyncResult.SUCCESS)
    }

    assertWithMessage("After a sync, R class should re-generate").that(getProjectRClass()).isNotSameAs(rClass)
    waitForCondition(5, TimeUnit.SECONDS) {
      PsiModificationTracker.getInstance(rule.project).modificationCount > psiModCountBefore
    }
    ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(observedWriteActions).isNotEmpty()
    assertThat(observedWriteActions.none(ObservedWriteAction::ranOnEdt)).isTrue()
  }

  @Test
  fun buildDefersBackingClassInvalidationUntilWriteAction() {
    rule.fixture.addFileToProject(
      "AndroidManifest.xml",
      "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"com.example\"/>",
    )
    rule.fixture.addFileToProject(
      "res/values/strings.xml",
      "<resources><string name=\"app_name\">My App</string></resources>",
    )
    val compilerOutputDir = tempFolder.newFolder()
    ModuleRootModificationUtil.updateModel(rule.module) { model ->
      val ext = model.getModuleExtension(CompilerModuleExtension::class.java)
      ext.inheritCompilerOutputPath(false)
      ext.setCompilerOutputPath(VfsUtilCore.pathToUrl(compilerOutputDir.path))
    }

    val packageName = rule.module.getModuleSystem().getPackageName()!!
    compileRClass(compilerOutputDir, packageName, appNameId = 0x7f010001)

    val rClass = getProjectRClass()
    val idBeforeBuild = runReadAction {
      rClass.findInnerClassByName("string", false)!!.findFieldByName("app_name", false)!!.computeConstantValue()
    }
    assertThat(idBeforeBuild).isEqualTo(0x7f010001)

    // Hold a read lock across buildCompleted so the background write action cannot start yet.
    // Backing class invalidation must not happen before the write action runs.
    val idDuringReadAction = runReadAction {
      compileRClass(compilerOutputDir, packageName, appNameId = 0x7f010002)
      publishSuccessfulBuild()
      rClass.findInnerClassByName("string", false)!!.findFieldByName("app_name", false)!!.computeConstantValue()
    }
    assertThat(idDuringReadAction).isEqualTo(0x7f010001)

    ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val idAfterWriteAction = runReadAction {
      rClass.findInnerClassByName("string", false)!!.findFieldByName("app_name", false)!!.computeConstantValue()
    }
    assertThat(idAfterWriteAction).isEqualTo(0x7f010002)
  }

  @Test
  fun cancelledScopeBeforeFlushStartsCleansUpAndUnblocksWaiters() {
    val queuedTasks = CopyOnWriteArrayList<Runnable>()
    val pausedDispatcher =
      object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
          queuedTasks.add(block)
        }
      }
    val scope = CoroutineScope(SupervisorJob() + pausedDispatcher)
    val service = ProjectLightResourceClassService(rule.project, scope)

    // Populate moduleClassesCache so buildCompleted schedules a flush.
    runReadAction { service.getLightRClassesDefinedByModule(rule.module) }
    runInEdtAndWait { publishSuccessfulBuild() }
    assertThat(queuedTasks).hasSize(1)

    // Cancel before the dispatched coroutine body starts; running the task completes the cancelled Job without entering
    // flushPendingInvalidations().
    scope.cancel()
    queuedTasks.forEach(Runnable::run)

    service.awaitPendingInvalidations(5, TimeUnit.SECONDS)
  }

  @Suppress("UnstableApiUsage")
  @Test
  fun buildInvalidationDefersWhileCompletionIsRunningAndFlushesWhenIdle() {
    val resFile =
      rule.fixture.addFileToProject(
        "res/values/strings.xml",
        "<resources><string name=\"app_name\">My App</string></resources>",
      )
    rule.fixture.configureFromExistingVirtualFile(resFile.virtualFile)
    getProjectRClass()
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val observedWriteActions = CopyOnWriteArrayList<ObservedWriteAction>()
    ApplicationManagerEx.getApplicationEx()
      .addWriteActionListener(
        object : WriteActionListener {
          override fun writeActionStarted(action: Class<*>) {
            if (action.name.startsWith("com.android.tools.idea.res.ProjectLightResourceClassService$")) {
              observedWriteActions.add(ObservedWriteAction(EDT.isCurrentThreadEdt()))
            }
          }
        },
        rule.testRootDisposable,
      )

    try {
      runInEdtAndWait {
        CompletionServiceImpl.setCompletionPhase(CompletionPhase.CommittingDocuments.create(rule.fixture.editor, null))
      }

      runInEdtAndWait { publishSuccessfulBuild() }
      assertThrows(TimeoutException::class.java) {
        ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(100, TimeUnit.MILLISECONDS)
      }
      runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

      assertThat(observedWriteActions).isEmpty()

      runInEdtAndWait { CompletionServiceImpl.setCompletionPhase(CompletionPhase.NoCompletion) }

      ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
      runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

      assertThat(observedWriteActions).hasSize(1)
      assertThat(observedWriteActions.single().ranOnEdt).isFalse()
    } finally {
      runInEdtAndWait { CompletionServiceImpl.setCompletionPhase(CompletionPhase.NoCompletion) }
    }
  }

  @Test
  fun workspaceModelChangeInvalidatesCachedAarRClassesOffEdtAndSkipsWhenEmpty() {
    val service = ProjectLightResourceClassService.getInstance(rule.project)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val observedWriteActions = CopyOnWriteArrayList<ObservedWriteAction>()
    val inServiceOffEdtWriteAction = AtomicBoolean(false)
    val serviceUnloadedPsiEvents = AtomicInteger(0)
    ApplicationManagerEx.getApplicationEx()
      .addWriteActionListener(
        object : WriteActionListener {
          override fun writeActionStarted(action: Class<*>) {
            if (action.name.startsWith("com.android.tools.idea.res.ProjectLightResourceClassService$")) {
              val ranOnEdt = EDT.isCurrentThreadEdt()
              observedWriteActions.add(ObservedWriteAction(ranOnEdt))
              if (!ranOnEdt) inServiceOffEdtWriteAction.set(true)
            }
          }

          override fun writeActionFinished(action: Class<*>) {
            if (action.name.startsWith("com.android.tools.idea.res.ProjectLightResourceClassService$")) {
              inServiceOffEdtWriteAction.set(false)
            }
          }
        },
        rule.testRootDisposable,
      )
    PsiManager.getInstance(rule.project)
      .addPsiTreeChangeListener(
        object : PsiTreeChangeAdapter() {
          override fun propertyChanged(event: PsiTreeChangeEvent) {
            if (event.propertyName == PsiTreeChangeEvent.PROP_UNLOADED_PSI && inServiceOffEdtWriteAction.get()) {
              serviceUnloadedPsiEvents.incrementAndGet()
            }
          }
        },
        rule.testRootDisposable,
      )

    fun triggerWorkspaceModelChange(libraryName: String) {
      runInEdtAndWait {
        runWriteAction {
          val model = LibraryTablesRegistrar.getInstance().getLibraryTable(rule.project).modifiableModel
          model.createLibrary(libraryName)
          model.commit()
        }
      }
    }

    // With no cached AAR R classes, WorkspaceModelTopics.CHANGED must not schedule an invalidation.
    triggerWorkspaceModelChange("unrelated-lib-empty-cache")
    service.awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(observedWriteActions).isEmpty()
    assertThat(serviceUnloadedPsiEvents.get()).isEqualTo(0)

    // Populate aarClassesCache with an AAR R class, then verify WorkspaceModelTopics.CHANGED invalidates it off-EDT.
    addAarDependency(rule.fixture, rule.module, "aarLib", "com.example.aarLib") { resDir ->
      resDir.parentFile.resolve(SdkConstants.FN_RESOURCE_TEXT).writeText("int string aar_string 0x7f010001\n")
    }
    val aarRClassBefore = runReadAction {
      service.getLightRClassesAccessibleFromModule(rule.module).filterIsInstance<TransitiveAarRClass>().single()
    }
    assertThat(aarRClassBefore.qualifiedName).isEqualTo("com.example.aarLib.R")

    service.awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
    observedWriteActions.clear()
    serviceUnloadedPsiEvents.set(0)

    triggerWorkspaceModelChange("unrelated-lib-populated-cache")
    waitForCondition(5, TimeUnit.SECONDS) { serviceUnloadedPsiEvents.get() > 0 }
    service.awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(observedWriteActions).isNotEmpty()
    assertThat(observedWriteActions.none(ObservedWriteAction::ranOnEdt)).isTrue()
    val aarRClassAfter = runReadAction {
      service.getLightRClassesAccessibleFromModule(rule.module).filterIsInstance<TransitiveAarRClass>().single()
    }
    assertThat(aarRClassAfter).isNotSameAs(aarRClassBefore)
  }

  @OptIn(KaPlatformInterface::class)
  @Test
  fun buildPublishesKotlinOutOfBlockModificationsForModuleAndDependents() {
    val dependentContentRoot = rule.fixture.tempDirFixture.findOrCreateDir("dependent")
    val dependentSrcRoot = rule.fixture.tempDirFixture.findOrCreateDir("dependent/src")
    val dependentModule = PsiTestUtil.addModule(rule.project, JavaModuleType.getModuleType(), "dependent", dependentContentRoot)
    PsiTestUtil.addSourceRoot(dependentModule, dependentSrcRoot)
    ModuleRootModificationUtil.addDependency(dependentModule, rule.module)

    val expectedOwnerKaModules = runReadAction { rule.module.toKaModulesForModificationEvents().distinct() }
    val expectedDependentKaModules = runReadAction { dependentModule.toKaModulesForModificationEvents().distinct() }
    assertThat(expectedOwnerKaModules).isNotEmpty()
    assertThat(expectedDependentKaModules).isNotEmpty()
    assertThat(rule.module.getModuleSystem().getDirectResourceModuleDependents()).contains(dependentModule)

    // Populate moduleClassesCache so buildCompleted schedules a build invalidation.
    getProjectRClass()
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val publishedKaModules = CopyOnWriteArrayList<KaModule>()
    rule.project.analysisMessageBus
      .connect(rule.testRootDisposable)
      .subscribe(
        KotlinModificationEvent.TOPIC,
        KotlinModificationEventListener { event ->
          if (event is KotlinModuleOutOfBlockModificationEvent) {
            publishedKaModules.add(event.module)
          }
        },
      )

    runInEdtAndWait { publishSuccessfulBuild() }
    ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    assertThat(publishedKaModules).containsExactlyElementsIn((expectedOwnerKaModules + expectedDependentKaModules).distinct())
  }

  @Test
  fun transientFlushFailureRestoresPendingWorkAndRetries() {
    getProjectRClass()
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val service = ProjectLightResourceClassService.getInstance(rule.project)
    val realDaemon = DaemonCodeAnalyzer.getInstance(rule.project) as DaemonCodeAnalyzerEx
    val restartAttempts = AtomicInteger(0)
    val flakyDaemon = mock(DaemonCodeAnalyzerEx::class.java, delegatesTo<Any?>(realDaemon))
    doAnswer { invocation ->
        val reason = invocation.arguments[0]
        if (reason !== service) {
          realDaemon.restart(reason)
          return@doAnswer null
        }
        val attempt = restartAttempts.incrementAndGet()
        if (attempt == 1) {
          throw IllegalStateException("simulated transient flush failure")
        }
        realDaemon.restart(reason)
      }
      .`when`(flakyDaemon)
      .restart(any(Any::class.java))

    val serviceDisposable = Disposer.newDisposable()
    rule.project.replaceService(DaemonCodeAnalyzer::class.java, flakyDaemon, serviceDisposable)
    try {
      val loggedThrowables = CopyOnWriteArrayList<Throwable>()
      LoggedErrorProcessor.executeWith<RuntimeException>(
        object : LoggedErrorProcessor() {
          override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
            t?.let(loggedThrowables::add)
            return Action.NONE
          }
        }
      ) {
        runInEdtAndWait { publishSuccessfulBuild() }
        ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
      }

      assertThat(restartAttempts.get()).isEqualTo(2)
      assertThat(loggedThrowables).hasSize(1)
      assertThat(loggedThrowables.single()).isInstanceOf(IllegalStateException::class.java)
    } finally {
      Disposer.dispose(serviceDisposable)
    }
  }

  @Test
  fun persistentFlushFailureStopsAfterRetryLimitAndPreservesNewerWork() {
    getProjectRClass()
    runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }

    val unloadedPsiEvents = AtomicInteger(0)
    PsiManager.getInstance(rule.project)
      .addPsiTreeChangeListener(
        object : PsiTreeChangeAdapter() {
          override fun propertyChanged(event: PsiTreeChangeEvent) {
            if (event.propertyName == PsiTreeChangeEvent.PROP_UNLOADED_PSI) {
              unloadedPsiEvents.incrementAndGet()
            }
          }
        },
        rule.testRootDisposable,
      )

    val service = ProjectLightResourceClassService.getInstance(rule.project)
    val realDaemon = DaemonCodeAnalyzer.getInstance(rule.project) as DaemonCodeAnalyzerEx
    val restartAttempts = AtomicInteger(0)
    val failingDaemon = mock(DaemonCodeAnalyzerEx::class.java, delegatesTo<Any?>(realDaemon))
    doAnswer { invocation ->
        val reason = invocation.arguments[0]
        if (reason !== service) {
          realDaemon.restart(reason)
          return@doAnswer null
        }
        val attempt = restartAttempts.incrementAndGet()
        if (attempt == 2) {
          // Queue a newer sync invalidation before the final failed attempt unwinds.
          rule.project.messageBus.syncPublisher(PROJECT_SYSTEM_SYNC_TOPIC).syncEnded(ProjectSystemSyncManager.SyncResult.SUCCESS)
        }
        throw IllegalStateException("simulated persistent flush failure #$attempt")
      }
      .`when`(failingDaemon)
      .restart(any(Any::class.java))

    val serviceDisposable = Disposer.newDisposable()
    rule.project.replaceService(DaemonCodeAnalyzer::class.java, failingDaemon, serviceDisposable)
    try {
      val loggedThrowables = CopyOnWriteArrayList<Throwable>()
      LoggedErrorProcessor.executeWith<RuntimeException>(
        object : LoggedErrorProcessor() {
          override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
            t?.let(loggedThrowables::add)
            return Action.NONE
          }
        }
      ) {
        runInEdtAndWait { publishSuccessfulBuild() }
        ProjectLightResourceClassService.getInstance(rule.project).awaitPendingInvalidations(5, TimeUnit.SECONDS)
      }

      assertThat(restartAttempts.get()).isEqualTo(2)
      assertThat(loggedThrowables).hasSize(2)
      assertThat(loggedThrowables.all { it is IllegalStateException }).isTrue()
      assertWithMessage("Sync invalidation queued concurrently during a failing flush must not be dropped")
        .that(unloadedPsiEvents.get())
        .isGreaterThan(0)
    } finally {
      Disposer.dispose(serviceDisposable)
    }
  }

  @Test
  fun invalidateBackingClassRequiresWriteAccess() {
    val rClass = getProjectRClass() as ModuleRClass

    assertThrows(RuntimeException::class.java) { rClass.invalidateBackingClass() }
    assertThrows(RuntimeException::class.java) { runReadAction { rClass.invalidateBackingClass() } }
    runInEdtAndWait { runWriteAction { rClass.invalidateBackingClass() } }
  }

  @Test
  fun backingClassReloadsWhenInvalidatedMidLoad() {
    rule.fixture.addFileToProject(
      "AndroidManifest.xml",
      "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"com.example\"/>",
    )
    rule.fixture.addFileToProject(
      "res/values/strings.xml",
      "<resources><string name=\"app_name\">My App</string></resources>",
    )

    val packageName = rule.module.getModuleSystem().getPackageName()!!
    val v1Bytes = compileRClassBytes(packageName, appNameId = 0x7f010001)
    val v2Bytes = compileRClassBytes(packageName, appNameId = 0x7f010002)

    val rClassRef = AtomicReference<ModuleRClass>()
    val rLoadAttempts = AtomicInteger(0)
    replaceModuleClassFileFinder(
      object : ClassFileFinder {
        override fun findClassFile(fqcn: String): ClassContent? {
          if (fqcn == "$packageName.R") {
            val attempt = rLoadAttempts.incrementAndGet()
            if (attempt == 1) {
              // Simulate a build invalidating the backing class mid-load before returning stale v1 bytes.
              rClassRef.get().invalidateBackingClass()
              return v1Bytes[fqcn]?.let(ClassContent::forTests)
            }
          }
          val bytes = if (rLoadAttempts.get() == 1) v1Bytes[fqcn] else v2Bytes[fqcn]
          return bytes?.let(ClassContent::forTests)
        }
      }
    )

    val rClass = getProjectRClass() as ModuleRClass
    rClassRef.set(rClass)

    // Run inside a write action (which also holds read access) so invalidateBackingClass() can bump the generation mid-load.
    var resolvedId: Any? = null
    runInEdtAndWait {
      runWriteAction {
        resolvedId = rClass.findInnerClassByName("string", false)!!.findFieldByName("app_name", false)!!.computeConstantValue()
      }
    }

    assertThat(rLoadAttempts.get()).isEqualTo(2)
    assertThat(resolvedId).isEqualTo(0x7f010002)

    // Subsequent read must use the cached v2 snapshot without reloading.
    val cachedId = runReadAction {
      rClass.findInnerClassByName("string", false)!!.findFieldByName("app_name", false)!!.computeConstantValue()
    }
    assertThat(cachedId).isEqualTo(0x7f010002)
    assertThat(rLoadAttempts.get()).isEqualTo(2)
  }

  @Test
  fun concurrentBackingClassLoadsAreDeduplicated() {
    rule.fixture.addFileToProject(
      "AndroidManifest.xml",
      "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"com.example\"/>",
    )
    rule.fixture.addFileToProject(
      "res/values/strings.xml",
      "<resources><string name=\"app_name\">My App</string></resources>",
    )
    rule.fixture.addFileToProject(
      "res/values/colors.xml",
      "<resources><color name=\"app_color\">#ffffff</color></resources>",
    )

    val packageName = rule.module.getModuleSystem().getPackageName()!!
    val v1Bytes = compileRClassBytes(packageName, appNameId = 0x7f010001, appColorId = 0x7f020001)
    val v2Bytes = compileRClassBytes(packageName, appNameId = 0x7f010002, appColorId = 0x7f020002)

    val blockingEnabled = AtomicBoolean(false)
    val rLoadAttempts = AtomicInteger(0)
    val firstLoadStarted = CountDownLatch(1)
    val releaseFirstLoad = CountDownLatch(1)
    replaceModuleClassFileFinder(
      object : ClassFileFinder {
        override fun findClassFile(fqcn: String): ClassContent? {
          val bytes = if (blockingEnabled.get()) v2Bytes else v1Bytes
          if (blockingEnabled.get() && fqcn == "$packageName.R" && rLoadAttempts.incrementAndGet() == 1) {
            firstLoadStarted.countDown()
            assertThat(releaseFirstLoad.await(5, TimeUnit.SECONDS)).isTrue()
          }
          return bytes[fqcn]?.let(ClassContent::forTests)
        }
      }
    )

    // Warm up inner classes and resource repositories before testing concurrent backing-class reload.
    val rClass = getProjectRClass() as ModuleRClass
    val stringClass = runReadAction { rClass.findInnerClassByName("string", false)!! }
    val colorClass = runReadAction { rClass.findInnerClassByName("color", false)!! }
    assertThat(runReadAction { stringClass.findFieldByName("app_name", false)!!.computeConstantValue() }).isEqualTo(0x7f010001)
    assertThat(runReadAction { colorClass.findFieldByName("app_color", false)!!.computeConstantValue() }).isEqualTo(0x7f020001)

    blockingEnabled.set(true)
    runInEdtAndWait { runWriteAction { rClass.invalidateBackingClass() } }

    val executor = Executors.newFixedThreadPool(2)
    try {
      val firstReader =
        executor.submit<Any?> {
          runReadAction { stringClass.findFieldByName("app_name", false)!!.computeConstantValue() }
        }
      assertThat(firstLoadStarted.await(5, TimeUnit.SECONDS)).isTrue()

      val secondReaderThread = AtomicReference<Thread>()
      val secondReaderStarted = CountDownLatch(1)
      val secondReader =
        executor.submit<Any?> {
          secondReaderThread.set(Thread.currentThread())
          secondReaderStarted.countDown()
          runReadAction { colorClass.findFieldByName("app_color", false)!!.computeConstantValue() }
        }
      assertThat(secondReaderStarted.await(5, TimeUnit.SECONDS)).isTrue()
      waitForCondition(5, TimeUnit.SECONDS) {
        val thread = secondReaderThread.get()
        rLoadAttempts.get() > 1 ||
          secondReader.isDone ||
          ((thread.state == Thread.State.TIMED_WAITING || thread.state == Thread.State.WAITING) &&
            thread.stackTrace.any { it.methodName == "getBackingClassResources" })
      }

      releaseFirstLoad.countDown()
      assertThat(firstReader.get(5, TimeUnit.SECONDS)).isEqualTo(0x7f010002)
      assertThat(secondReader.get(5, TimeUnit.SECONDS)).isEqualTo(0x7f020002)
      assertThat(rLoadAttempts.get()).isEqualTo(1)
    } finally {
      releaseFirstLoad.countDown()
      executor.shutdownNow()
    }
  }

  @Test
  fun cancelledBackingClassLoaderAllowsWaitingReaderToTakeOver() {
    rule.fixture.addFileToProject(
      "AndroidManifest.xml",
      "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"com.example\"/>",
    )
    rule.fixture.addFileToProject(
      "res/values/strings.xml",
      "<resources><string name=\"app_name\">My App</string></resources>",
    )
    rule.fixture.addFileToProject(
      "res/values/colors.xml",
      "<resources><color name=\"app_color\">#ffffff</color></resources>",
    )

    val packageName = rule.module.getModuleSystem().getPackageName()!!
    val v1Bytes = compileRClassBytes(packageName, appNameId = 0x7f010001, appColorId = 0x7f020001)
    val v2Bytes = compileRClassBytes(packageName, appNameId = 0x7f010002, appColorId = 0x7f020002)

    val blockingEnabled = AtomicBoolean(false)
    val rLoadAttempts = AtomicInteger(0)
    val firstLoadStarted = CountDownLatch(1)
    val releaseFirstLoad = CountDownLatch(1)
    replaceModuleClassFileFinder(
      object : ClassFileFinder {
        override fun findClassFile(fqcn: String): ClassContent? {
          val bytes = if (blockingEnabled.get()) v2Bytes else v1Bytes
          if (blockingEnabled.get() && fqcn == "$packageName.R" && rLoadAttempts.incrementAndGet() == 1) {
            firstLoadStarted.countDown()
            while (!releaseFirstLoad.await(10, TimeUnit.MILLISECONDS)) {
              ProgressManager.checkCanceled()
            }
          }
          return bytes[fqcn]?.let(ClassContent::forTests)
        }
      }
    )

    // Warm up inner classes and resource repositories before testing cancellation handoff.
    val rClass = getProjectRClass() as ModuleRClass
    val stringClass = runReadAction { rClass.findInnerClassByName("string", false)!! }
    val colorClass = runReadAction { rClass.findInnerClassByName("color", false)!! }
    assertThat(runReadAction { stringClass.findFieldByName("app_name", false)!!.computeConstantValue() }).isEqualTo(0x7f010001)
    assertThat(runReadAction { colorClass.findFieldByName("app_color", false)!!.computeConstantValue() }).isEqualTo(0x7f020001)

    blockingEnabled.set(true)
    runInEdtAndWait { runWriteAction { rClass.invalidateBackingClass() } }

    val loaderIndicator = EmptyProgressIndicator()
    val cancelledWaiterIndicator = EmptyProgressIndicator()
    val executor = Executors.newFixedThreadPool(3)
    try {
      val firstReader =
        executor.submit<Any?> {
          ProgressManager.getInstance()
            .runProcess(
              Computable<Any?> { runReadAction { stringClass.findFieldByName("app_name", false)!!.computeConstantValue() } },
              loaderIndicator,
            )
        }
      assertThat(firstLoadStarted.await(5, TimeUnit.SECONDS)).isTrue()

      // A cancelled waiter must throw ProcessCanceledException promptly without aborting the active loader.
      val cancelledWaiterThread = AtomicReference<Thread>()
      val cancelledWaiterStarted = CountDownLatch(1)
      val cancelledWaiter =
        executor.submit<Any?> {
          cancelledWaiterThread.set(Thread.currentThread())
          cancelledWaiterStarted.countDown()
          ProgressManager.getInstance()
            .runProcess(
              Computable<Any?> { runReadAction { colorClass.findFieldByName("app_color", false)!!.computeConstantValue() } },
              cancelledWaiterIndicator,
            )
        }
      assertThat(cancelledWaiterStarted.await(5, TimeUnit.SECONDS)).isTrue()
      waitForCondition(5, TimeUnit.SECONDS) {
        val thread = cancelledWaiterThread.get()
        cancelledWaiter.isDone ||
          ((thread.state == Thread.State.TIMED_WAITING || thread.state == Thread.State.WAITING) &&
            thread.stackTrace.any { it.methodName == "getBackingClassResources" })
      }
      cancelledWaiterIndicator.cancel()
      val waiterFailure = assertThrows(ExecutionException::class.java) { cancelledWaiter.get(5, TimeUnit.SECONDS) }
      assertThat(waiterFailure.cause).isInstanceOf(ProcessCanceledException::class.java)
      assertThat(firstReader.isDone).isFalse()

      // A live waiter must take over loading when the initial loader is cancelled.
      val liveWaiterThread = AtomicReference<Thread>()
      val liveWaiterStarted = CountDownLatch(1)
      val liveWaiter =
        executor.submit<Any?> {
          liveWaiterThread.set(Thread.currentThread())
          liveWaiterStarted.countDown()
          runReadAction { colorClass.findFieldByName("app_color", false)!!.computeConstantValue() }
        }
      assertThat(liveWaiterStarted.await(5, TimeUnit.SECONDS)).isTrue()
      waitForCondition(5, TimeUnit.SECONDS) {
        val thread = liveWaiterThread.get()
        liveWaiter.isDone ||
          ((thread.state == Thread.State.TIMED_WAITING || thread.state == Thread.State.WAITING) &&
            thread.stackTrace.any { it.methodName == "getBackingClassResources" })
      }

      loaderIndicator.cancel()
      val loaderFailure = assertThrows(ExecutionException::class.java) { firstReader.get(5, TimeUnit.SECONDS) }
      assertThat(loaderFailure.cause).isInstanceOf(ProcessCanceledException::class.java)
      assertThat(liveWaiter.get(5, TimeUnit.SECONDS)).isEqualTo(0x7f020002)
      assertThat(rLoadAttempts.get()).isEqualTo(2)
    } finally {
      releaseFirstLoad.countDown()
      executor.shutdownNow()
    }
  }
}
