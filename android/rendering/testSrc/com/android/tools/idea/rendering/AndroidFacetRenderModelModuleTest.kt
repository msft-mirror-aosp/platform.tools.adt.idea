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
package com.android.tools.idea.rendering

import com.android.SdkConstants.FN_ANDROID_MANIFEST_XML
import com.android.tools.idea.model.StudioAndroidModuleInfo
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.executeCapturingLoggedErrors
import com.android.tools.idea.util.androidFacet
import com.android.tools.rendering.api.RenderModelManifest
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.StandardProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.SlowOperations
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.jetbrains.android.facet.AndroidFacet
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class AndroidFacetRenderModelModuleTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  @Test
  fun testManifestOnBackgroundThreadDoesNotTriggerSlowOperations() {
    val manifestFile =
      projectRule.fixture
        .addFileToProject(
          FN_ANDROID_MANIFEST_XML,
          """
          <?xml version='1.0' encoding='utf-8'?>
          <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'>
            <application android:supportsRtl='true' android:label='@string/app_name'>
              <activity android:name='.MainActivity' android:theme='@style/AppTheme'/>
            </application>
          </manifest>
          """
            .trimIndent(),
        )
        .virtualFile
    val project = projectRule.project
    val facet = projectRule.module.androidFacet!!
    runInEdtAndWait { CodeInsightTestFixtureImpl.ensureIndexesUpToDate(project) }

    Registry.get("ide.slow.operations.assertion").setValue(true, projectRule.testRootDisposable)
    Registry.get("ide.slow.operations.assertion.other").setValue(true, projectRule.testRootDisposable)
    Registry.get("ide.slow.operations.assertion.known-issues").setValue(true, projectRule.testRootDisposable)

    val renderModelModule = AndroidFacetRenderModelModule(AndroidBuildTargetReference.from(facet, manifestFile))
    Disposer.register(projectRule.testRootDisposable) { renderModelModule.dispose() }

    PlatformTestUtil.withSystemProperty<RuntimeException>(SlowOperations.FORBID_SLOW_OPS_PROPERTY, "true") {
      val bgtErrors =
        ApplicationManager.getApplication()
          .executeOnPooledThread<List<String>> {
            executeCapturingLoggedErrors {
              val manifest = renderModelModule.manifest
              assertThat(manifest).isNotNull()
              assertThat(manifest!!.isRtlSupported).isTrue()
              assertThat(manifest.applicationLabel?.value).isEqualTo("@string/app_name")
              assertThat(manifest.getActivityAttributes(".MainActivity")?.theme).isEqualTo("@style/AppTheme")
            }
          }
          .get(30, TimeUnit.SECONDS)
      assertThat(bgtErrors).isEmpty()
    }
  }

  @Test
  fun testInfoReturnsNullWhenFacetDisposed() {
    val manifestFile =
      projectRule.fixture
        .addFileToProject(
          FN_ANDROID_MANIFEST_XML,
          """
          <?xml version='1.0' encoding='utf-8'?>
          <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'/>
          """
            .trimIndent(),
        )
        .virtualFile
    val facet = projectRule.module.androidFacet!!
    val renderModelModule = AndroidFacetRenderModelModule(AndroidBuildTargetReference.from(facet, manifestFile))
    Disposer.register(projectRule.testRootDisposable) { renderModelModule.dispose() }

    assertThat(renderModelModule.isDisposed).isFalse()
    assertThat(renderModelModule.info).isNotNull()
    Disposer.dispose(facet)
    assertThat(renderModelModule.isDisposed).isTrue()
    assertThat(renderModelModule.info).isNull()
    val errors = executeCapturingLoggedErrors { assertThat(renderModelModule.manifest).isNull() }
    assertThat(errors).isEmpty()
  }

  @Test
  fun testInfoReturnsNullWhenStudioAndroidModuleInfoDisposed() {
    val manifestFile =
      projectRule.fixture
        .addFileToProject(
          FN_ANDROID_MANIFEST_XML,
          """
          <?xml version='1.0' encoding='utf-8'?>
          <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'/>
          """
            .trimIndent(),
        )
        .virtualFile
    val facet = projectRule.module.androidFacet!!
    val renderModelModule = AndroidFacetRenderModelModule(AndroidBuildTargetReference.from(facet, manifestFile))
    Disposer.register(projectRule.testRootDisposable) { renderModelModule.dispose() }

    val moduleInfo = StudioAndroidModuleInfo.getInstance(facet)
    Disposer.dispose(moduleInfo as Disposable)
    try {
      StudioAndroidModuleInfo.setInstanceForTest(facet, moduleInfo)
      assertThat(renderModelModule.isDisposed).isFalse()
      assertThat(renderModelModule.info).isNull()
    } finally {
      StudioAndroidModuleInfo.setInstanceForTest(facet, null)
    }
  }

  @Test
  fun testInfoAndManifestReturnNullWhenRenderModelModuleDisposed() {
    val manifestFile =
      projectRule.fixture
        .addFileToProject(
          FN_ANDROID_MANIFEST_XML,
          """
          <?xml version='1.0' encoding='utf-8'?>
          <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'/>
          """
            .trimIndent(),
        )
        .virtualFile
    val facet = projectRule.module.androidFacet!!
    val renderModelModule = AndroidFacetRenderModelModule(AndroidBuildTargetReference.from(facet, manifestFile))

    assertThat(renderModelModule.info).isNotNull()
    renderModelModule.dispose()
    assertThat(renderModelModule.info).isNull()
    val errors = executeCapturingLoggedErrors { assertThat(renderModelModule.manifest).isNull() }
    assertThat(errors).isEmpty()
  }

  @Test
  fun testManifestRethrowsProcessCanceledExceptionWhenNotDisposed() {
    val manifestFile =
      projectRule.fixture
        .addFileToProject(
          FN_ANDROID_MANIFEST_XML,
          """
          <?xml version='1.0' encoding='utf-8'?>
          <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'/>
          """
            .trimIndent(),
        )
        .virtualFile
    val project = projectRule.project
    val facet = projectRule.module.androidFacet!!
    runInEdtAndWait { CodeInsightTestFixtureImpl.ensureIndexesUpToDate(project) }

    val renderModelModule = AndroidFacetRenderModelModule(AndroidBuildTargetReference.from(facet, manifestFile))
    Disposer.register(projectRule.testRootDisposable) { renderModelModule.dispose() }

    val canceledIndicator = EmptyProgressIndicator().apply { cancel() }
    ApplicationManager.getApplication()
      .executeOnPooledThread {
        assertThrows(ProcessCanceledException::class.java) {
          ProgressManager.getInstance().executeProcessUnderProgress({ renderModelModule.manifest }, canceledIndicator)
        }
      }
      .get(30, TimeUnit.SECONDS)
  }

  @Test
  fun testManifestReturnsNullWhenFacetDisposedInWriteActionWithCanceledIndicator() {
    val manifestFile =
      projectRule.fixture
        .addFileToProject(
          FN_ANDROID_MANIFEST_XML,
          """
          <?xml version='1.0' encoding='utf-8'?>
          <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'/>
          """
            .trimIndent(),
        )
        .virtualFile
    val project = projectRule.project
    val facet = projectRule.module.androidFacet!!
    runInEdtAndWait { CodeInsightTestFixtureImpl.ensureIndexesUpToDate(project) }

    val realTarget = AndroidBuildTargetReference.from(facet, manifestFile)
    val watchManifestRead = AtomicBoolean(false)
    val enteredManifestReadAction = CountDownLatch(1)
    val observingTarget =
      object : AndroidBuildTargetReference {
        override val facet: AndroidFacet
          get() {
            if (watchManifestRead.get() && ApplicationManager.getApplication().isReadAccessAllowed) {
              enteredManifestReadAction.countDown()
            }
            return realTarget.facet
          }

        override val buildTarget: BuildTargetReference
          get() = realTarget.buildTarget
      }
    val renderModelModule = AndroidFacetRenderModelModule(observingTarget)
    Disposer.register(projectRule.testRootDisposable) { renderModelModule.dispose() }

    val dumbTask = DumbModeTestUtils.startEternalDumbModeTask(project)
    try {
      watchManifestRead.set(true)
      val delegateIndicator = EmptyProgressIndicator()
      val cancelObserved = CountDownLatch(1)
      val indicator =
        object : StandardProgressIndicator by delegateIndicator {
          override fun cancel() {
            delegateIndicator.cancel()
            ProgressManager.canceled(this)
          }

          override fun checkCanceled() {
            if (isCanceled) {
              cancelObserved.countDown()
            }
            delegateIndicator.checkCanceled()
          }
        }
      val future =
        ApplicationManager.getApplication().executeOnPooledThread<RenderModelManifest?> {
          ProgressManager.getInstance().runProcess(Computable { renderModelModule.manifest }, indicator)
        }
      assertThat(enteredManifestReadAction.await(10, TimeUnit.SECONDS)).isTrue()
      runInEdtAndWait {
        ApplicationManager.getApplication().runWriteAction {
          indicator.cancel()
          assertThat(cancelObserved.await(10, TimeUnit.SECONDS)).isTrue()
          Disposer.dispose(facet)
        }
      }
      assertThat(future.get(30, TimeUnit.SECONDS)).isNull()
      assertThat(renderModelModule.isDisposed).isTrue()
    } finally {
      dumbTask.close()
    }
  }

  @Test
  fun testManifestReturnsNullWithoutLoggingErrorWhenRenderIndexedManifestThrowsAlreadyDisposed() {
    val manifestFile =
      projectRule.fixture
        .addFileToProject(
          FN_ANDROID_MANIFEST_XML,
          """
          <?xml version='1.0' encoding='utf-8'?>
          <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'/>
          """
            .trimIndent(),
        )
        .virtualFile
    val project = projectRule.project
    val facet = projectRule.module.androidFacet!!
    runInEdtAndWait { CodeInsightTestFixtureImpl.ensureIndexesUpToDate(project) }

    val renderModelModule =
      AndroidFacetRenderModelModule.createForTest(AndroidBuildTargetReference.from(facet, manifestFile)) {
        throw AlreadyDisposedException("Facet disposed during manifest read")
      }
    Disposer.register(projectRule.testRootDisposable) { renderModelModule.dispose() }

    val errors =
      ApplicationManager.getApplication()
        .executeOnPooledThread<List<String>> {
          executeCapturingLoggedErrors { assertThat(renderModelModule.manifest).isNull() }
        }
        .get(30, TimeUnit.SECONDS)
    assertThat(errors).isEmpty()
  }

  @Test
  fun testInfoAndManifestReturnNullWhenProjectDisposed() {
    val manifestFile =
      projectRule.fixture
        .addFileToProject(
          FN_ANDROID_MANIFEST_XML,
          """
          <?xml version='1.0' encoding='utf-8'?>
          <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'/>
          """
            .trimIndent(),
        )
        .virtualFile
    val realFacet = projectRule.module.androidFacet!!
    val realBuildTarget = AndroidBuildTargetReference.from(realFacet, manifestFile)
    val disposedProject = mock(Project::class.java).apply { `when`(isDisposed).thenReturn(true) }
    val moduleWithDisposedProject =
      mock(Module::class.java).apply {
        `when`(isDisposed).thenReturn(false)
        `when`(project).thenReturn(disposedProject)
      }
    val facetWithDisposedProject =
      mock(AndroidFacet::class.java).apply {
        `when`(isDisposed).thenReturn(false)
        `when`(module).thenReturn(moduleWithDisposedProject)
      }
    val buildTargetWithDisposedProject =
      mock(BuildTargetReference::class.java).apply { `when`(moduleIfNotDisposed).thenReturn(moduleWithDisposedProject) }

    var simulateProjectDisposed = false
    val delegatingTarget =
      object : AndroidBuildTargetReference {
        override val facet: AndroidFacet
          get() = if (simulateProjectDisposed) facetWithDisposedProject else realBuildTarget.facet

        override val buildTarget: BuildTargetReference
          get() = if (simulateProjectDisposed) buildTargetWithDisposedProject else realBuildTarget.buildTarget
      }

    val renderModelModule = AndroidFacetRenderModelModule(delegatingTarget)
    Disposer.register(projectRule.testRootDisposable) { renderModelModule.dispose() }

    assertThat(renderModelModule.isDisposed).isFalse()
    assertThat(renderModelModule.info).isNotNull()

    simulateProjectDisposed = true
    assertThat(renderModelModule.isDisposed).isTrue()
    assertThat(renderModelModule.info).isNull()
    val errors = executeCapturingLoggedErrors { assertThat(renderModelModule.manifest).isNull() }
    assertThat(errors).isEmpty()
  }
}
