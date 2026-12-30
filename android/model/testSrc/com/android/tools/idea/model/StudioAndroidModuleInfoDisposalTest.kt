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
package com.android.tools.idea.model

import com.android.SdkConstants.FN_ANDROID_MANIFEST_XML
import com.android.sdklib.AndroidVersion
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.util.androidFacet
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.Disposer
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.runInEdtAndWait
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

class StudioAndroidModuleInfoDisposalTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  @Test
  fun getInstanceIfCreatedDoesNotInstantiateBeforeFirstGetInstance() {
    val facet = projectRule.module.androidFacet!!
    assertThat(StudioAndroidModuleInfo.getInstanceIfCreated(facet)).isNull()

    val info = StudioAndroidModuleInfo.getInstance(facet)
    assertThat(StudioAndroidModuleInfo.getInstanceIfCreated(facet)).isSameAs(info)
  }

  @Test
  fun getInstanceIfCreatedReturnsNullAfterFacetDisposal() {
    val facet = projectRule.module.androidFacet!!
    val info = StudioAndroidModuleInfo.getInstance(facet)
    assertThat(StudioAndroidModuleInfo.getInstanceIfCreated(facet)).isSameAs(info)
    Disposer.dispose(facet)

    assertThat(StudioAndroidModuleInfo.getInstanceIfCreated(facet)).isNull()
  }

  @Test
  fun sdkVersionsReturnDefaultAfterFacetDisposal() {
    val facet = projectRule.module.androidFacet!!
    val moduleInfo = StudioAndroidModuleInfo.getInstance(facet)
    Disposer.dispose(facet)

    assertThat(facet.getUserData(StudioAndroidModuleInfo.KEY)).isNull()
    assertThat(moduleInfo.minSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
    assertThat(moduleInfo.targetSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
  }

  @Test
  fun getInstanceThrowsAlreadyDisposedExceptionOnDisposedFacetWithoutCaching() {
    val facet = projectRule.module.androidFacet!!
    Disposer.dispose(facet)

    assertThrows(AlreadyDisposedException::class.java) { StudioAndroidModuleInfo.getInstance(facet) }
    assertThat(facet.getUserData(StudioAndroidModuleInfo.KEY)).isNull()
  }

  @Test
  fun sdkVersionsRethrowProcessCanceledExceptionWhenNotDisposed() {
    projectRule.fixture.addFileToProject(
      FN_ANDROID_MANIFEST_XML,
      """
      <?xml version='1.0' encoding='utf-8'?>
      <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'>
        <uses-sdk android:minSdkVersion='21' android:targetSdkVersion='34'/>
      </manifest>
      """
        .trimIndent(),
    )
    val project = projectRule.project
    val facet = projectRule.module.androidFacet!!
    runInEdtAndWait { CodeInsightTestFixtureImpl.ensureIndexesUpToDate(project) }
    val moduleInfo = StudioAndroidModuleInfo.getInstance(facet)

    val canceledIndicator = EmptyProgressIndicator().apply { cancel() }
    ApplicationManager.getApplication()
      .executeOnPooledThread {
        assertThrows(ProcessCanceledException::class.java) {
          ProgressManager.getInstance().executeProcessUnderProgress({ moduleInfo.minSdkVersion }, canceledIndicator)
        }
        assertThrows(ProcessCanceledException::class.java) {
          ProgressManager.getInstance().executeProcessUnderProgress({ moduleInfo.targetSdkVersion }, canceledIndicator)
        }
      }
      .get(30, TimeUnit.SECONDS)
  }
}
