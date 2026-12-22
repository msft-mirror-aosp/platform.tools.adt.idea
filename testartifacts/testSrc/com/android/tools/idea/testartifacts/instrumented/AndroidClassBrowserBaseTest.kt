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
package com.android.tools.idea.testartifacts.instrumented

import com.android.tools.idea.testartifacts.AndroidTestBundle
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.execution.ui.ConfigurationModuleSelector
import com.intellij.ide.util.ClassFilter
import com.intellij.ide.util.TreeClassChooser
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import java.awt.event.ActionEvent
import javax.swing.JTextField
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunWith(JUnit4::class)
@RunsInEdt
class AndroidClassBrowserBaseTest {
  private val projectRule = AndroidProjectRule.inMemory()

  @get:Rule val rules: RuleChain = RuleChain.outerRule(projectRule).around(EdtRule())

  private val moduleSelector = mock<ConfigurationModuleSelector>()
  private lateinit var textField: TextFieldWithBrowseButton
  private lateinit var concreteClass: PsiClass
  private lateinit var libraryClass: PsiClass

  @Before
  fun setUp() {
    whenever(moduleSelector.module).thenReturn(projectRule.module)
    textField = TextFieldWithBrowseButton().apply { text = "p.Old" }
    concreteClass = addClass("p/Concrete.java", "package p; public class Concrete {}")
    libraryClass = checkNotNull(concreteClass.superClass) // java.lang.Object, from the project's mock JDK.
  }

  @Test
  fun chosenClassReplacesFieldTextWithItsQualifiedName() {
    val chooser = mock<TreeClassChooser>()
    whenever(chooser.selected).thenReturn(concreteClass)
    val browser = createBrowser(chooser = chooser)

    browser.browse()

    verify(chooser).showDialog()
    assertThat(textField.text).isEqualTo("p.Concrete")
  }

  @Test
  fun cancelledChooserLeavesFieldTextUnchanged() {
    val chooser = mock<TreeClassChooser>() // getSelected() returns null, as when the user cancels.
    val browser = createBrowser(chooser = chooser)

    browser.browse()

    verify(chooser).showDialog()
    assertThat(textField.text).isEqualTo("p.Old")
  }

  @Test
  fun missingChooserLeavesFieldTextUnchanged() {
    val browser = createBrowser(chooser = null)

    browser.browse()

    assertThat(browser.chooserRequests).isEqualTo(1)
    assertThat(textField.text).isEqualTo("p.Old")
  }

  @Test
  fun missingModuleShowsErrorInsteadOfChooser() {
    whenever(moduleSelector.module).thenReturn(null)
    val messages = mutableListOf<String>()
    TestDialogManager.setTestDialog(
      TestDialog {
        messages.add(it)
        Messages.OK
      },
      projectRule.testRootDisposable,
    )
    val browser = createBrowser()

    browser.browse()

    assertThat(messages).containsExactly(AndroidTestBundle.message("module.not.specified.error.text"))
    assertThat(browser.chooserRequests).isEqualTo(0)
    assertThat(textField.text).isEqualTo("p.Old")
  }

  @Test
  fun libraryClassesAreExcludedUnlessRequested() {
    val browser = createBrowser(includeLibraryClasses = false)
    textField.text = "java.lang.Object"

    browser.browse()

    val scope = checkNotNull(browser.scope)
    assertThat(scope.contains(concreteClass.containingFile.virtualFile)).isTrue()
    assertThat(scope.contains(libraryClass.containingFile.virtualFile)).isFalse()
    assertThat(browser.initialSelection).isNull()
  }

  @Test
  fun libraryClassesAreIncludedWhenRequested() {
    val browser = createBrowser(includeLibraryClasses = true)
    textField.text = "java.lang.Object"

    browser.browse()

    val scope = checkNotNull(browser.scope)
    assertThat(scope.contains(concreteClass.containingFile.virtualFile)).isTrue()
    assertThat(scope.contains(libraryClass.containingFile.virtualFile)).isTrue()
    assertThat(browser.initialSelection?.qualifiedName).isEqualTo("java.lang.Object")
  }

  @Test
  fun initialSelectionIsClassNamedInField() {
    val browser = createBrowser()
    textField.text = "p.Concrete"

    browser.browse()

    assertThat(browser.initialSelection).isEqualTo(concreteClass)
  }

  @Test
  fun classFilterAcceptsOnlyConcreteClasses() {
    val anInterface = addClass("p/AnInterface.java", "package p; public interface AnInterface {}")
    val abstractClass = addClass("p/AbstractClass.java", "package p; public abstract class AbstractClass {}")
    val browser = createBrowser()

    browser.browse()

    val classFilter = checkNotNull(browser.classFilter)
    assertThat(classFilter.isAccepted(concreteClass)).isTrue()
    assertThat(classFilter.isAccepted(anInterface)).isFalse()
    assertThat(classFilter.isAccepted(abstractClass)).isFalse()
  }

  private fun createBrowser(includeLibraryClasses: Boolean = false, chooser: TreeClassChooser? = null) =
    RecordingClassBrowser(includeLibraryClasses, chooser).apply { setField(textField) }

  private fun addClass(path: String, text: String): PsiClass =
    (projectRule.fixture.addFileToProject(path, text) as PsiJavaFile).classes.single()

  /** Records what [AndroidClassBrowserBase] passes to [createTreeClassChooser], and returns [chooser]. */
  private inner class RecordingClassBrowser(includeLibraryClasses: Boolean, private val chooser: TreeClassChooser?) :
    AndroidClassBrowserBase<JTextField>(projectRule.project, moduleSelector, "Choose Class", includeLibraryClasses) {
    var chooserRequests = 0
    var scope: GlobalSearchScope? = null
    var initialSelection: PsiClass? = null
    var classFilter: ClassFilter? = null

    fun browse() = actionPerformed(ActionEvent(textField, ActionEvent.ACTION_PERFORMED, ""))

    override fun createTreeClassChooser(
      project: Project,
      scope: GlobalSearchScope,
      initialSelection: PsiClass?,
      classFilter: ClassFilter,
    ): TreeClassChooser? {
      chooserRequests++
      this.scope = scope
      this.initialSelection = initialSelection
      this.classFilter = classFilter
      return chooser
    }
  }
}
