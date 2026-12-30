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
import com.android.resources.ScreenSize
import com.android.sdklib.AndroidVersion
import com.android.tools.idea.configurations.getDeviceDefaultTheme
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.executeCapturingLoggedErrors
import com.android.tools.idea.util.androidFacet
import com.android.tools.module.AndroidModuleInfo
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.SlowOperations
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class MergedManifestSnapshotThemeTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  @Test
  fun getDefaultThemeOnEdtDoesNotTriggerSlowOperations() {
    projectRule.fixture.addFileToProject(
      FN_ANDROID_MANIFEST_XML,
      """
      <?xml version='1.0' encoding='utf-8'?>
      <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'>
        <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='11'/>
      </manifest>
      """
        .trimIndent(),
    )
    val project = projectRule.project
    val module = projectRule.module
    runInEdtAndWait { CodeInsightTestFixtureImpl.ensureIndexesUpToDate(project) }

    val snapshot =
      ApplicationManager.getApplication()
        .executeOnPooledThread<MergedManifestSnapshot> {
          MergedManifestManager.getMergedManifest(module).get(30, TimeUnit.SECONDS)
        }
        .get(30, TimeUnit.SECONDS)

    Registry.get("ide.slow.operations.assertion").setValue(true, projectRule.testRootDisposable)
    Registry.get("ide.slow.operations.assertion.other").setValue(true, projectRule.testRootDisposable)
    Registry.get("ide.slow.operations.assertion.known-issues").setValue(true, projectRule.testRootDisposable)

    PlatformTestUtil.withSystemProperty<RuntimeException>(SlowOperations.FORBID_SLOW_OPS_PROPERTY, "true") {
      runInEdtAndWait {
        val errors = executeCapturingLoggedErrors {
          assertThat(snapshot.getDefaultTheme(null, ScreenSize.XLARGE, null)).isEqualTo("@android:style/Theme.Holo")
          assertThat(snapshot.getDefaultTheme(null, ScreenSize.NORMAL, null)).isEqualTo("@android:style/Theme")
        }
        assertThat(errors).isEmpty()
      }
    }
    assertThat(module.androidFacet!!.getUserData(StudioAndroidModuleInfo.KEY)).isNull()
  }

  @Test
  fun getDefaultThemeHonorsTestAndroidModuleInfoOverride() {
    projectRule.fixture.addFileToProject(
      FN_ANDROID_MANIFEST_XML,
      """
      <?xml version='1.0' encoding='utf-8'?>
      <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'>
        <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='4'/>
      </manifest>
      """
        .trimIndent(),
    )
    val project = projectRule.project
    val module = projectRule.module
    val facet = module.androidFacet!!
    runInEdtAndWait { CodeInsightTestFixtureImpl.ensureIndexesUpToDate(project) }

    val snapshot =
      ApplicationManager.getApplication()
        .executeOnPooledThread<MergedManifestSnapshot> {
          MergedManifestManager.getMergedManifest(module).get(30, TimeUnit.SECONDS)
        }
        .get(30, TimeUnit.SECONDS)

    val customInfo = mock(AndroidModuleInfo::class.java)
    `when`(customInfo.minSdkVersion).thenReturn(AndroidVersion(21))
    `when`(customInfo.targetSdkVersion).thenReturn(AndroidVersion(21))
    StudioAndroidModuleInfo.setInstanceForTest(facet, customInfo)
    Disposer.register(projectRule.testRootDisposable) { StudioAndroidModuleInfo.setInstanceForTest(facet, null) }

    assertThat(snapshot.getDefaultTheme(null, ScreenSize.NORMAL, null)).isEqualTo("@android:style/Theme.Material.Light.NoActionBar")
  }

  @Test
  fun getDefaultThemeWithInvalidSnapshotReturnsMaterialDefault() {
    val module = projectRule.module
    val facet = module.androidFacet!!
    val invalidSnapshot = MergedManifestSnapshotFactory.createEmptyMergedManifestSnapshot(module, facet, null)

    assertThat(invalidSnapshot.isValid).isFalse()
    assertThat(invalidSnapshot.getDefaultTheme(null, ScreenSize.NORMAL, null)).isEqualTo("@android:style/Theme.Material.Light.NoActionBar")
  }

  @Test
  fun getDefaultThemeWithInvalidSnapshotAndModelMinSdkOnlyUsesMinSdk() {
    val module = projectRule.module
    val facet = module.androidFacet!!
    val androidModel = mock(AndroidModel::class.java)
    `when`(androidModel.minSdkVersion).thenReturn(AndroidVersion(11))
    `when`(androidModel.targetSdkVersion).thenReturn(null)
    AndroidModel.setForTests(facet, androidModel)

    val invalidSnapshot = MergedManifestSnapshotFactory.createEmptyMergedManifestSnapshot(module, facet, null)

    assertThat(invalidSnapshot.isValid).isFalse()
    assertThat(invalidSnapshot.getDefaultTheme(null, ScreenSize.XLARGE, null)).isEqualTo("@android:style/Theme.Holo")
    assertThat(invalidSnapshot.getDefaultTheme(null, ScreenSize.NORMAL, null)).isEqualTo("@android:style/Theme")
  }

  @Test
  fun getDeviceDefaultThemeCoalescesNullTargetSdkToMinSdk() {
    assertThat(
        getDeviceDefaultTheme(
          minSdkApiLevel = 11,
          targetSdkApiLevel = null,
          renderingTarget = null,
          screenSize = ScreenSize.XLARGE,
          device = null,
        )
      )
      .isEqualTo("@android:style/Theme.Holo")
    assertThat(
        getDeviceDefaultTheme(
          minSdkApiLevel = 11,
          targetSdkApiLevel = null,
          renderingTarget = null,
          screenSize = ScreenSize.NORMAL,
          device = null,
        )
      )
      .isEqualTo("@android:style/Theme")
    assertThat(
        getDeviceDefaultTheme(
          minSdkApiLevel = null,
          targetSdkApiLevel = null,
          renderingTarget = null,
          screenSize = ScreenSize.NORMAL,
          device = null,
        )
      )
      .isEqualTo("@android:style/Theme.Material.Light.NoActionBar")
  }

  @Test
  fun getDefaultThemeWithDisposedFacetDoesNotReRegisterModuleInfo() {
    projectRule.fixture.addFileToProject(
      FN_ANDROID_MANIFEST_XML,
      """
      <?xml version='1.0' encoding='utf-8'?>
      <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'>
        <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='4'/>
      </manifest>
      """
        .trimIndent(),
    )
    val project = projectRule.project
    val module = projectRule.module
    val facet = module.androidFacet!!
    runInEdtAndWait { CodeInsightTestFixtureImpl.ensureIndexesUpToDate(project) }

    val snapshot =
      ApplicationManager.getApplication()
        .executeOnPooledThread<MergedManifestSnapshot> {
          MergedManifestManager.getMergedManifest(module).get(30, TimeUnit.SECONDS)
        }
        .get(30, TimeUnit.SECONDS)

    StudioAndroidModuleInfo.getInstance(facet)
    Disposer.dispose(facet)
    assertThat(facet.isDisposed).isTrue()
    assertThat(facet.getUserData(StudioAndroidModuleInfo.KEY)).isNull()

    assertThat(snapshot.getDefaultTheme(null, ScreenSize.NORMAL, null)).isEqualTo("@android:style/Theme.Material.Light.NoActionBar")
    assertThat(facet.getUserData(StudioAndroidModuleInfo.KEY)).isNull()
  }

  @Test
  fun getDefaultThemeDuringFacetDisposalUsesFallbackTheme() {
    projectRule.fixture.addFileToProject(
      FN_ANDROID_MANIFEST_XML,
      """
      <?xml version='1.0' encoding='utf-8'?>
      <manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.example'>
        <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='4'/>
      </manifest>
      """
        .trimIndent(),
    )
    val project = projectRule.project
    val module = projectRule.module
    val facet = module.androidFacet!!
    runInEdtAndWait { CodeInsightTestFixtureImpl.ensureIndexesUpToDate(project) }

    val snapshot =
      ApplicationManager.getApplication()
        .executeOnPooledThread<MergedManifestSnapshot> {
          MergedManifestManager.getMergedManifest(module).get(30, TimeUnit.SECONDS)
        }
        .get(30, TimeUnit.SECONDS)

    var facetIsDisposedDuringChildDispose = true
    var disposerIsDisposedDuringChildDispose = false
    var themeDuringDisposal: String? = null
    Disposer.register(facet) {
      facetIsDisposedDuringChildDispose = facet.isDisposed
      disposerIsDisposedDuringChildDispose = Disposer.isDisposed(facet)
      themeDuringDisposal = snapshot.getDefaultTheme(null, ScreenSize.NORMAL, null)
    }

    Disposer.dispose(facet)

    assertThat(facetIsDisposedDuringChildDispose).isFalse()
    assertThat(disposerIsDisposedDuringChildDispose).isTrue()
    assertThat(themeDuringDisposal).isEqualTo("@android:style/Theme.Material.Light.NoActionBar")
  }
}
