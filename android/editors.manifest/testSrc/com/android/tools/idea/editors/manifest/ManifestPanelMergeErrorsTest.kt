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
package com.android.tools.idea.editors.manifest

import com.android.SdkConstants.FN_ANDROID_MANIFEST_XML
import com.android.tools.idea.model.MergedManifestManager
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.util.androidFacet
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.runInEdtAndGet
import java.util.concurrent.TimeUnit
import org.intellij.lang.annotations.Language
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Tests for the merge errors shown by [ManifestPanel] when the merged manifest could not be computed. */
@RunWith(JUnit4::class)
class ManifestPanelMergeErrorsTest {
  @get:Rule val projectRule = AndroidProjectRule.onDisk()

  @Test
  fun mergeErrorsShownForManifestWithoutPackage() {
    @Language("xml")
    val manifest =
      """
      <manifest xmlns:android="http://schemas.android.com/apk/res/android">
          <application android:label="MinApp">
              <activity />
          </application>
      </manifest>
      """
        .trimIndent()
    val manifestFile = projectRule.fixture.addFileToProject(FN_ANDROID_MANIFEST_XML, manifest).virtualFile
    val facet = projectRule.module.androidFacet ?: error("Missing Android facet")

    val snapshot = MergedManifestManager.getMergedManifestSupplier(projectRule.module).get().get(10, TimeUnit.SECONDS)
    assertThat(snapshot.document).isNull()
    assertThat(snapshot.`package`).isNull()

    val details = runInEdtAndGet {
      val panel = ManifestPanel(facet, projectRule.testRootDisposable)
      panel.showManifest(snapshot, manifestFile, false)
      assertThat(panel.tree.model).isNull()
      // JEditorPane wraps long lines of its HTML text, so normalize whitespace before matching.
      panel.detailsPane.text.replace(Regex("\\s+"), " ")
    }

    assertThat(details).contains("Merge Errors")
    assertThat(details).contains("manifest:package attribute is not declared")
    assertThat(details).contains("Missing 'name' key attribute on element activity")
  }
}
