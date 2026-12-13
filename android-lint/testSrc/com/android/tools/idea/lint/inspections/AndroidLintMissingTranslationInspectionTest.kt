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
package com.android.tools.idea.lint.inspections

import com.android.tools.idea.lint.common.AndroidQuickfixContexts
import com.android.tools.idea.lint.common.DefaultLintQuickFix
import com.android.tools.idea.lint.common.LintIdeQuickFix
import com.android.tools.idea.lint.common.LintIdeQuickFixProvider
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.onEdt
import com.android.tools.lint.checks.TranslationDetector
import com.android.tools.lint.detector.api.Incident
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.LintFix
import com.google.common.truth.Truth.assertThat
import com.intellij.psi.PsiElement
import com.intellij.testFramework.RunsInEdt
import org.junit.Rule
import org.junit.Test

/** Tests for [AndroidLintMissingTranslationInspection]. */
@RunsInEdt
class AndroidLintMissingTranslationInspectionTest {

  @get:Rule val projectRule = AndroidProjectRule.inMemory().onEdt()

  private val inspection = AndroidLintMissingTranslationInspection()

  private val providerFix =
    object : DefaultLintQuickFix("Translate with AI") {
      override fun apply(startElement: PsiElement, endElement: PsiElement, context: AndroidQuickfixContexts.Context) {}
    }

  private val provider =
    object : LintIdeQuickFixProvider {
      override fun getQuickFixes(
        issue: Issue,
        startElement: PsiElement,
        endElement: PsiElement,
        message: String,
        fixData: LintFix?,
      ): Array<LintIdeQuickFix> = if (issue == TranslationDetector.MISSING) arrayOf(providerFix) else LintIdeQuickFix.EMPTY_ARRAY
    }

  private val emptyProvider =
    object : LintIdeQuickFixProvider {
      override fun getQuickFixes(
        issue: Issue,
        startElement: PsiElement,
        endElement: PsiElement,
        message: String,
        fixData: LintFix?,
      ): Array<LintIdeQuickFix> = LintIdeQuickFix.EMPTY_ARRAY
    }

  @Test
  fun getAllFixesConsultsQuickFixProvidersForXmlFiles() {
    val element = stringElement()

    val fixes = getAllFixes(element, provider)

    assertThat(fixes.map { it.name }).contains("Translate with AI")
    // The provider fixes come before the fixes of the inspection:
    assertThat(fixes.first()).isSameAs(providerFix)
    assertThat(fixes.drop(1).map { it.name }).isEqualTo(getAllFixes(element).map { it.name })
  }

  @Test
  fun getAllFixesWithProviderWithoutFixesReturnsInspectionFixes() {
    val element = stringElement()

    assertThat(getAllFixes(element, emptyProvider).map { it.name }).isEqualTo(getAllFixes(element).map { it.name })
  }

  @Test
  fun getAllFixesSkipsQuickFixProvidersWhenElementHasNoContainingFile() {
    val dir = stringElement().containingFile.parent!!

    assertThat(getAllFixes(dir, provider)).asList().doesNotContain(providerFix)
  }

  private fun stringElement(): PsiElement {
    val stringsFile =
      projectRule.fixture.addFileToProject("res/values/strings.xml", """<resources><string name="close">Close</string></resources>""")
    return stringsFile.findElementAt(stringsFile.text.indexOf("close"))!!
  }

  private fun getAllFixes(element: PsiElement, vararg providers: LintIdeQuickFixProvider): Array<LintIdeQuickFix> =
    inspection.getAllFixes(
      element,
      element,
      Incident(),
      "\"close\" is not translated in \"fr\"",
      null,
      arrayOf(*providers),
      TranslationDetector.MISSING,
    )
}
