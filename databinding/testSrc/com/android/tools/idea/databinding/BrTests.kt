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
package com.android.tools.idea.databinding

import com.android.tools.idea.databinding.cache.BrShortNamesCache
import com.android.tools.idea.databinding.index.BindingXmlIndex
import com.android.tools.idea.databinding.module.LayoutBindingModuleCache
import com.android.tools.idea.databinding.util.DataBindingUtil
import com.android.tools.idea.res.StudioResourceRepositoryManager
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.caret
import com.google.common.truth.Truth.assertThat
import com.intellij.facet.FacetManager
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.util.indexing.DumbModeAccessType
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.kotlin.idea.base.util.projectScope
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Misc. tests that target [LightBrClass], [BrShortNamesCache], and potentially other classes related to verifying / covering code around
 * light BR classes.
 */
@RunsInEdt
@RunWith(Parameterized::class)
class BrTests(private val mode: DataBindingMode) {
  companion object {
    @Suppress("unused") // Used by JUnit via reflection
    @JvmStatic
    @get:Parameterized.Parameters(name = "{0}")
    val modes = listOf(DataBindingMode.SUPPORT, DataBindingMode.ANDROIDX)
  }

  private val projectRule = AndroidProjectRule.withSdk()

  // We want to run tests on the EDT thread, but we also need to make sure the project rule is not
  // initialized on the EDT.
  @get:Rule val ruleChain = RuleChain.outerRule(projectRule).around(EdtRule())!!

  /**
   * Expose the underlying project rule fixture directly.
   *
   * We know that the underlying fixture is a [JavaCodeInsightTestFixture] because our [AndroidProjectRule] is initialized to use the disk.
   *
   * In some cases, using the specific subclass provides us with additional methods we can use to inspect the state of our parsed files. In
   * other cases, it's just fewer characters to type.
   */
  private val fixture: JavaCodeInsightTestFixture
    get() = projectRule.fixture as JavaCodeInsightTestFixture

  private val androidFacet
    get() = FacetManager.getInstance(projectRule.module).getFacetByType(AndroidFacet.ID)!!

  @Before
  fun setUp() {
    val fixture = fixture

    fixture.testDataPath = TestDataPaths.TEST_DATA_ROOT
    fixture.addFileToProject(
      "AndroidManifest.xml",
      """
      <?xml version="1.0" encoding="utf-8"?>
      <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="test.db">
        <application />
      </manifest>
      """
        .trimIndent(),
    )

    LayoutBindingModuleCache.getInstance(androidFacet).dataBindingMode = mode
  }

  @Test
  fun brClassReferenceAndImportIsFoundWithoutWarnings_Java() {
    fixture.addFileToProject(
      "res/layout/variables_layout.xml",
      """
      <?xml version="1.0" encoding="utf-8"?>
      <layout xmlns:android="http://schemas.android.com/apk/res/android">
        <data>
          <variable name="aStr" type="String" />
        </data>
      </layout>
      """
        .trimIndent(),
    )

    val activityWithBr =
      fixture.addClass(
        // language=java
        """
        package test.db;

        import android.app.Activity;
        import android.os.Bundle;
        import test.db.BR;

        public class MainActivity extends Activity {
          @Override
          protected void onCreate(Bundle savedInstanceState) {
            int brValue = BR.aStr;
          }
        }
        """
          .trimIndent()
      )

    fixture.configureFromExistingVirtualFile(activityWithBr.containingFile.virtualFile)
    fixture.checkHighlighting() // If BR is found, there will be no "Cannot resolve symbol" warning
  }

  @Test
  fun brClassReferenceAndImportIsFoundWithoutWarnings_Kotlin() {
    fixture.addFileToProject(
      "res/layout/variables_layout.xml",
      """
      <?xml version="1.0" encoding="utf-8"?>
      <layout xmlns:android="http://schemas.android.com/apk/res/android">
        <data>
          <variable name="aStr" type="String" />
        </data>
      </layout>
      """
        .trimIndent(),
    )

    val activityWithBr =
      fixture.addFileToProject(
        "src/test/db/MainActivity.kt",
        // language=kotlin
        """
        package test.db

        import android.app.Activity
        import android.os.Bundle
        import test.db.BR

        class MainActivity : Activity() {
          override fun onCreate(savedInstanceState: Bundle?) {
            BR.aStr
          }
        }
        """
          .trimIndent(),
      )

    fixture.configureFromExistingVirtualFile(activityWithBr.containingFile.virtualFile)
    fixture.checkHighlighting() // If BR is found, there will be no "Cannot resolve symbol" warning
  }

  @Test
  fun codeCompletionOnBrClassesWorks() {
    fixture.addFileToProject(
      "res/layout/variables_layout.xml",
      """
      <?xml version="1.0" encoding="utf-8"?>
      <layout xmlns:android="http://schemas.android.com/apk/res/android">
        <data>
          <variable name="aStr" type="String" />
          <variable name="anInt" type="Integer" />
          <variable name="anObject" type="Object" />
        </data>
      </layout>
      """
        .trimIndent(),
    )

    val activityWithBr =
      fixture.addClass(
        """
      package test.db;

      import test.db.BR;
      import android.app.Activity;
      import android.os.Bundle;

      public class MainActivity extends Activity {
        @Override
        protected void onCreate(Bundle savedInstanceState) {
          BR.${caret}
        }
      }
    """
          .trimIndent()
      )

    fixture.configureFromExistingVirtualFile(activityWithBr.containingFile.virtualFile)
    fixture.completeBasic()

    assertThat(fixture.lookupElementStrings!!).containsAllOf("_all", "aStr", "anInt", "anObject")
  }

  @Test
  fun fieldsCanBeFoundThroughShortNamesCache() {
    fixture.addFileToProject(
      "res/layout/variables_layout.xml",
      """
      <?xml version="1.0" encoding="utf-8"?>
      <layout xmlns:android="http://schemas.android.com/apk/res/android">
        <data>
          <variable name="aStr" type="String" />
          <variable name="anInt" type="Integer" />
          <variable name="anObject" type="Object" />
        </data>
      </layout>
      """
        .trimIndent(),
    )

    // This has to be called to explicitly fetch resources as a side-effect, which are used by the
    // BrShortNamesCache class.
    StudioResourceRepositoryManager.getInstance(androidFacet).moduleResources

    val projectScope = projectRule.project.projectScope()
    val invalidScope = GlobalSearchScope.EMPTY_SCOPE
    val cache = PsiShortNamesCache.getInstance(projectRule.project) // Powered behind the scenes by BrShortNamesCache

    assertThat(cache.allFieldNames.asIterable()).containsAllOf("_all", "aStr", "anInt", "anObject")
    assertThat(cache.getFieldsByName("anInt", projectScope).map { it.name }).containsExactly("anInt")
    assertThat(cache.getFieldsByName("anInt", invalidScope)).isEmpty()
    assertThat(cache.getFieldsByNameIfNotMoreThan("aStr", projectScope, 10).map { it.name }).containsExactly("aStr")
    assertThat(cache.getFieldsByNameIfNotMoreThan("aStr", projectScope, 0).asIterable()).isEmpty()
    assertThat(cache.allClassNames.asIterable()).contains(DataBindingUtil.BR)
  }

  @Test
  fun userBindablesAreFoundInModuleScope() {
    fixture.addClass(
      """
      package ${mode.packageName};

      import java.lang.annotation.ElementType;
      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Target({ElementType.FIELD, ElementType.METHOD})
      @Retention(RetentionPolicy.RUNTIME)
      public @interface Bindable {}
      """
        .trimIndent()
    )

    fixture.addClass(
      """
      package test.db;

      import ${mode.bindable};

      public class UserBindableModel {
        @Bindable
        public String getName() {
          return "";
        }
      }
      """
        .trimIndent()
    )

    fixture.addClass(
      """
      package test.db;

      import ${mode.bindable};

      public interface UserBindableInterface {
        @Bindable
        String getInterfaceProp();
      }
      """
        .trimIndent()
    )

    val brClass = LayoutBindingModuleCache.getInstance(androidFacet).lightBrClass!!
    assertThat(brClass.allFieldNames).asList().containsAllOf("name", "interfaceProp")
  }

  @Test
  fun shortNamesCacheReturnsEmptyInDumbMode() {
    val layoutFile =
      fixture.addFileToProject(
        "res/layout/variables_layout.xml",
        """
        <?xml version="1.0" encoding="utf-8"?>
        <layout xmlns:android="http://schemas.android.com/apk/res/android">
          <data>
            <variable name="dumbModeLayoutVar" type="String" />
          </data>
        </layout>
        """
          .trimIndent(),
      )

    fixture.addClass(
      """
      package ${mode.packageName.removeSuffix(".")};

      import java.lang.annotation.ElementType;
      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      @Target({ElementType.FIELD, ElementType.METHOD})
      @Retention(RetentionPolicy.RUNTIME)
      public @interface Bindable {}
      """
        .trimIndent()
    )

    fixture.addClass(
      """
      package test.db;

      import ${mode.bindable};

      public class UserBindableModel {
        @Bindable
        public String getDumbModeBindableProp() {
          return "";
        }
      }
      """
        .trimIndent()
    )

    // This has to be called to explicitly fetch resources as a side-effect, which are used by the
    // BrShortNamesCache class.
    StudioResourceRepositoryManager.getInstance(androidFacet).moduleResources

    val project = projectRule.project
    val projectScope = project.projectScope()
    val cache = PsiShortNamesCache.getInstance(project)
    val brCache = PsiShortNamesCache.EP_NAME.getExtensionList(project).filterIsInstance<BrShortNamesCache>().single()

    // Ensure the layout and @Bindable classes are indexed before entering dumb mode (without
    // warming BrShortNamesCache or LightBrClass) so dumb-mode queries exercise the cache guards.
    assertThat(BindingXmlIndex.getDataForFile(layoutFile)).isNotNull()
    val javaPsiFacade = JavaPsiFacade.getInstance(project)
    assertThat(javaPsiFacade.findClass(mode.bindable, projectScope)).isNotNull()
    assertThat(javaPsiFacade.findClass("test.db.UserBindableModel", projectScope)).isNotNull()

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      DumbModeAccessType.RAW_INDEX_DATA_ACCEPTABLE.ignoreDumbMode {
        assertThat(cache.allClassNames.asIterable()).doesNotContain(DataBindingUtil.BR)
        assertThat(cache.allFieldNames.asIterable()).containsNoneOf("dumbModeLayoutVar", "dumbModeBindableProp")

        val classNames = mutableListOf<String>()
        cache.processAllClassNames({ classNames.add(it) }, projectScope, null)
        assertThat(classNames).doesNotContain(DataBindingUtil.BR)

        val fieldNames = mutableListOf<String>()
        cache.processAllFieldNames({ fieldNames.add(it) }, projectScope, null)
        assertThat(fieldNames).containsNoneOf("_all", "dumbModeLayoutVar", "dumbModeBindableProp")

        assertThat(brCache.allClassNames).isEmpty()
        assertThat(brCache.allFieldNames).isEmpty()
      }

      DumbModeAccessType.RELIABLE_DATA_ONLY.ignoreDumbMode {
        assertThat(cache.getClassesByName(DataBindingUtil.BR, projectScope)).isEmpty()
        assertThat(cache.getFieldsByName("dumbModeLayoutVar", projectScope)).isEmpty()
        assertThat(cache.getFieldsByName("dumbModeBindableProp", projectScope)).isEmpty()
        assertThat(cache.getFieldsByNameIfNotMoreThan("dumbModeLayoutVar", projectScope, 10)).isEmpty()

        assertThat(brCache.getClassesByName(DataBindingUtil.BR, projectScope)).isEmpty()
        assertThat(brCache.getFieldsByName("dumbModeLayoutVar", projectScope)).isEmpty()
        assertThat(brCache.getFieldsByName("dumbModeBindableProp", projectScope)).isEmpty()
      }
    }

    assertThat(cache.allClassNames.asIterable()).contains(DataBindingUtil.BR)
    assertThat(cache.getClassesByName(DataBindingUtil.BR, projectScope).map { it.name }).containsExactly(DataBindingUtil.BR)
    assertThat(cache.allFieldNames.asIterable()).containsAllOf("_all", "dumbModeLayoutVar", "dumbModeBindableProp")
    assertThat(cache.getFieldsByName("dumbModeLayoutVar", projectScope).map { it.name }).containsExactly("dumbModeLayoutVar")
    assertThat(cache.getFieldsByName("dumbModeBindableProp", projectScope).map { it.name }).containsExactly("dumbModeBindableProp")
  }
}
