/*
 * Copyright (C) 2019 The Android Open Source Project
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
package com.android.tools.idea.databinding.viewbinding

import com.android.tools.idea.databinding.cache.LayoutBindingShortNamesCache
import com.android.tools.idea.databinding.index.BindingXmlIndex
import com.android.tools.idea.gradle.model.impl.IdeViewBindingOptionsImpl
import com.android.tools.idea.res.StudioResourceRepositoryManager
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.facet.FacetManager
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.util.indexing.DumbModeAccessType
import org.jetbrains.android.facet.AndroidFacet
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

@RunsInEdt
class ViewBindingShortNameCacheTest {
  private val projectRule =
    AndroidProjectRule.withAndroidModel(
      AndroidProjectBuilder(namespace = { "test.db" }, viewBindingOptions = { IdeViewBindingOptionsImpl(enabled = true) })
    )

  // The tests need to run on the EDT thread but we must initialize the project rule off of it
  @get:Rule val ruleChain = RuleChain.outerRule(projectRule).around(EdtRule())!!

  private val facet
    get() = FacetManager.getInstance(projectRule.module).getFacetByType(AndroidFacet.ID)!!

  private val fixture
    get() = projectRule.fixture

  @Test
  fun shortNameCacheContainsViewBindingClassesAndFields() {
    fixture.addFileToProject(
      "src/main/res/layout/activity_main.xml",
      """
      <?xml version="1.0" encoding="utf-8"?>
        <androidx.constraintlayout.widget.ConstraintLayout xmlns:android="http://schemas.android.com/apk/res/android">
            <TextView android:id="@+id/testId"/>
        </androidx.constraintlayout.widget.ConstraintLayout>
      """
        .trimIndent(),
    )

    // initialize module resources
    StudioResourceRepositoryManager.getInstance(facet).moduleResources

    val cache = PsiShortNamesCache.getInstance(projectRule.project)

    assertThat(cache.allClassNames.asIterable()).contains("ActivityMainBinding")
    assertThat(cache.allFieldNames.asIterable()).contains("testId")
  }

  @Test
  fun shortNameCacheReturnsEmptyInDumbMode() {
    val layoutFile =
      fixture.addFileToProject(
        "src/main/res/layout/activity_main.xml",
        """
        <?xml version="1.0" encoding="utf-8"?>
          <androidx.constraintlayout.widget.ConstraintLayout xmlns:android="http://schemas.android.com/apk/res/android">
              <TextView android:id="@+id/dumbModeViewId"/>
          </androidx.constraintlayout.widget.ConstraintLayout>
        """
          .trimIndent(),
      )
    val contextFile =
      fixture.addFileToProject(
        "src/main/java/test/db/MainActivity.java",
        """
        package test.db;

        public class MainActivity {}
        """
          .trimIndent(),
      )

    // initialize module resources
    StudioResourceRepositoryManager.getInstance(facet).moduleResources

    val project = projectRule.project
    val contextScope = contextFile.resolveScope
    val cache = PsiShortNamesCache.getInstance(project)
    val layoutCache = PsiShortNamesCache.EP_NAME.getExtensionList(project).filterIsInstance<LayoutBindingShortNamesCache>().single()

    // Ensure the layout is indexed before entering dumb mode (without warming the short names cache)
    // so that dumb-mode queries exercise the LayoutBindingShortNamesCache guards.
    assertThat(BindingXmlIndex.getDataForFile(layoutFile)).isNotNull()

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      DumbModeAccessType.RAW_INDEX_DATA_ACCEPTABLE.ignoreDumbMode {
        assertThat(cache.allClassNames.asIterable()).doesNotContain("ActivityMainBinding")
        assertThat(cache.allFieldNames.asIterable()).doesNotContain("dumbModeViewId")
        assertThat(cache.processAllMethodNames({ true }, contextScope, null)).isTrue()

        assertThat(layoutCache.allClassNames).isEmpty()
        assertThat(layoutCache.allMethodNames).isEmpty()
        assertThat(layoutCache.allFieldNames).isEmpty()
      }

      DumbModeAccessType.RELIABLE_DATA_ONLY.ignoreDumbMode {
        assertThat(cache.getClassesByName("ActivityMainBinding", contextScope)).isEmpty()
        assertThat(cache.getFieldsByName("dumbModeViewId", contextScope)).isEmpty()
        assertThat(layoutCache.getClassesByName("ActivityMainBinding", contextScope)).isEmpty()
        assertThat(layoutCache.getMethodsByName("inflate", contextScope)).isEmpty()
        assertThat(layoutCache.getMethodsByName("getRoot", contextScope)).isEmpty()
        assertThat(layoutCache.getFieldsByName("dumbModeViewId", contextScope)).isEmpty()
      }
    }

    assertThat(cache.allClassNames.asIterable()).contains("ActivityMainBinding")
    assertThat(cache.getClassesByName("ActivityMainBinding", contextScope).map { it.name }).contains("ActivityMainBinding")
    assertThat(cache.allMethodNames.asIterable()).containsAllOf("getRoot", "inflate", "bind")
    assertThat(layoutCache.getMethodsByName("getRoot", contextScope).map { it.name }).contains("getRoot")
    assertThat(layoutCache.getMethodsByName("inflate", contextScope).map { it.name }).contains("inflate")
    assertThat(cache.allFieldNames.asIterable()).contains("dumbModeViewId")
    assertThat(cache.getFieldsByName("dumbModeViewId", contextScope).map { it.name }).contains("dumbModeViewId")
  }
}
