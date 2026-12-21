/*
 * Copyright (C) 2024 The Android Open Source Project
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
package com.android.tools.idea.common.error

import com.android.SdkConstants
import com.android.tools.idea.common.fixtures.ComponentDescriptor
import com.android.tools.idea.common.lint.LintAnnotationsModel
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.lint.common.AndroidLintInspectionBase
import com.android.tools.idea.lint.common.ModCommandLintQuickFix
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.uibuilder.NlModelBuilderUtil
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Incident
import com.android.tools.lint.detector.api.Issue as LintIssue
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.intention.AbstractIntentionAction
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandAction
import com.intellij.modcommand.Presentation
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import com.intellij.testFramework.IndexingTestUtil.Companion.waitUntilIndexesAreReady
import com.intellij.testFramework.runInEdtAndWait
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito

class LintIssueProviderTest {
  @JvmField @Rule val projectRule = AndroidProjectRule.inMemory()

  @Test
  fun testQuickFixCreation() {
    val action =
      object : ModCommandAction {
        override fun getPresentation(context: ActionContext): Presentation {
          return Presentation.of("presentation")
        }

        override fun perform(context: ActionContext): ModCommand {
          return ModCommand.psiUpdate(context) {}
        }

        override fun getFamilyName(): @IntentionFamilyName String {
          return "familyName"
        }
      }
    val modQuickFix = ModCommandLintQuickFix(action)
    val lintAnnotationsModel = LintAnnotationsModel()
    val nlModel =
      NlModelBuilderUtil.model(projectRule, SdkConstants.FD_RES_LAYOUT, "model.xml", ComponentDescriptor("LinearLayout")).build()
    MockIssueFactory.addLintIssue(lintAnnotationsModel, HighlightDisplayLevel.ERROR, NlComponent(nlModel, 0))
    waitUntilIndexesAreReady(projectRule.project)
    val wrapper = LintIssueProvider.LintIssueWrapper(lintAnnotationsModel.issues[0])
    val fix = wrapper.createQuickFixPair(modQuickFix)
    assertNotNull(fix)
    assertEquals("presentation", fix.description)
  }

  @Test
  fun testUnavailableModCommandQuickFixReturnsNull() {
    val unavailableAction =
      object : ModCommandAction {
        override fun getPresentation(context: ActionContext): Presentation? = null

        override fun perform(context: ActionContext): ModCommand = ModCommand.nop()

        override fun getFamilyName(): @IntentionFamilyName String = "familyName"
      }
    val modQuickFix = ModCommandLintQuickFix(unavailableAction)
    val lintAnnotationsModel = LintAnnotationsModel()
    val nlModel =
      NlModelBuilderUtil.model(projectRule, SdkConstants.FD_RES_LAYOUT, "model.xml", ComponentDescriptor("LinearLayout")).build()
    MockIssueFactory.addLintIssue(lintAnnotationsModel, HighlightDisplayLevel.ERROR, NlComponent(nlModel, 0))
    waitUntilIndexesAreReady(projectRule.project)
    val wrapper = LintIssueProvider.LintIssueWrapper(lintAnnotationsModel.issues[0])
    val fix = runReadAction { wrapper.createQuickFixPair(modQuickFix) }
    assertNull(fix)
  }

  @Test
  fun testIntentionActionFilteredByIsAvailable() {
    val availableAction =
      object : AbstractIntentionAction() {
        override fun getText(): String = "Available Intention"

        override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = true

        override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {}
      }
    val unavailableAction =
      object : AbstractIntentionAction() {
        override fun getText(): String = "Unavailable Intention"

        override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = false

        override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {}
      }

    val nlModel =
      NlModelBuilderUtil.model(projectRule, SdkConstants.FD_RES_LAYOUT, "model.xml", ComponentDescriptor("LinearLayout")).build()
    val wrapper = createLintIssueWrapperWithIntentions(nlModel, arrayOf(availableAction, unavailableAction))

    val fixes = runReadAction { wrapper.fixes.toList() }
    assertEquals(listOf("Available Intention"), fixes.map { it.description })
  }

  @Test
  fun testIntentionActionNotInvokedWhenNoLongerAvailable() {
    var available = true
    var invoked = false
    val staleAction =
      object : AbstractIntentionAction() {
        override fun getText(): String = "Stale Intention"

        override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = available

        override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
          invoked = true
        }
      }

    val nlModel =
      NlModelBuilderUtil.model(projectRule, SdkConstants.FD_RES_LAYOUT, "model.xml", ComponentDescriptor("LinearLayout")).build()
    runInEdtAndWait { projectRule.fixture.openFileInEditor(nlModel.file.virtualFile) }
    val wrapper = createLintIssueWrapperWithIntentions(nlModel, arrayOf(staleAction))

    val fix = runReadAction { wrapper.fixes.toList() }.single()
    available = false

    runInEdtAndWait { fix.action.run() }
    assertFalse(invoked, "IntentionAction.invoke should not be called when isAvailable returns false")
  }

  private fun createLintIssueWrapperWithIntentions(
    nlModel: NlModel,
    intentions: Array<IntentionAction>,
  ): LintIssueProvider.LintIssueWrapper {
    val implementation = Mockito.mock(Implementation::class.java)
    Mockito.`when`(implementation.scope).thenReturn(Scope.RESOURCE_FILE_SCOPE)
    val lintIssue = LintIssue.create("TestIssue", "Brief", "Explanation", Category.LINT, 10, Severity.ERROR, implementation)
    val inspection =
      object : AndroidLintInspectionBase("Mock Issue", lintIssue) {
        override fun getIntentions(startElement: PsiElement, endElement: PsiElement): Array<IntentionAction> = intentions
      }
    val pointer = runReadAction {
      SmartPointerManager.getInstance(projectRule.project).createSmartPsiElementPointer<PsiElement>(nlModel.file.rootTag!!)
    }
    val lintAnnotationsModel = LintAnnotationsModel()
    lintAnnotationsModel.addIssue(
      NlComponent(nlModel, 0),
      null,
      Incident(),
      lintIssue,
      "",
      inspection,
      HighlightDisplayLevel.ERROR,
      pointer,
      pointer,
      null,
    )
    waitUntilIndexesAreReady(projectRule.project)
    return LintIssueProvider.LintIssueWrapper(lintAnnotationsModel.issues[0])
  }
}
