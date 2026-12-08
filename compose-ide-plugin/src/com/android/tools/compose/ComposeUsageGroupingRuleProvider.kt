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
package com.android.tools.compose

import androidx.compose.compiler.plugins.kotlin.ComposeClassIds
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.parentOfType
import com.intellij.usages.PsiElementUsageTarget
import com.intellij.usages.Usage
import com.intellij.usages.UsageGroup
import com.intellij.usages.UsageTarget
import com.intellij.usages.UsageView
import com.intellij.usages.impl.rules.UsageGroupBase
import com.intellij.usages.impl.rules.UsageGroupingRulesDefaultRanks
import com.intellij.usages.rules.PsiElementUsage
import com.intellij.usages.rules.UsageGroupingRule
import com.intellij.usages.rules.UsageGroupingRuleEx
import com.intellij.usages.rules.UsageGroupingRuleProviderEx
import javax.swing.Icon
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtFunctionLiteral

private val PREVIEW_CLASS_IDS =
  setOf(
    ClassId.topLevel(FqName(COMPOSE_PREVIEW_ANNOTATION_FQN)),
    ClassId.topLevel(FqName(COMPOSE_PREVIEW_PARAMETER_ANNOTATION_FQN)),
    ClassId.topLevel(FqName(MULTIPLATFORM_PREVIEW_ANNOTATION_FQN)),
    ClassId.topLevel(FqName(MULTIPLATFORM_PREVIEW_PARAMETER_ANNOTATION_FQN)),
  )

// Kept in sync with preview-designer's AnnotationsGraphFinder.couldBeMultiPreviewAnnotation
// (preview-designer is framework-agnostic and does not depend on compose-common).
private val NON_MULTIPREVIEW_PREFIXES = listOf("android.", "kotlin.", "kotlinx.", "java.")

private fun ClassId.couldBeMultiPreviewAnnotation(): Boolean {
  val fqName = asFqNameString()
  return if (fqName.startsWith("androidx.")) fqName.contains(".preview.") else NON_MULTIPREVIEW_PREFIXES.none(fqName::startsWith)
}

private val IS_COMPOSABLE_KEY = Key.create<CachedValue<Boolean>>("ComposeUsageGroupingRuleProvider.isComposable")
private val IS_COMPOSABLE_PREVIEW_KEY = Key.create<CachedValue<Boolean>>("ComposeUsageGroupingRuleProvider.isComposablePreview")

/** Returns whether a [PsiElement] is used within a `@Composable` Kotlin function annotated with `@Preview` (directly or transitively). */
private tailrec fun PsiElement.isInPreviewFunction(): Boolean {
  val parentFunction = parentOfType<KtFunction>(withSelf = false) ?: return false

  if (parentFunction.isComposablePreviewFunction()) return true

  return parentFunction.isInPreviewFunction()
}

/**
 * Returns whether a named [KtFunction] usage target is annotated with `@Composable` (cached per PSI modification).
 *
 * Intentionally differs from [hasComposableAnnotation] in `ComposePluginUtils.kt`: usage targets here are named functions (never
 * [KtFunctionLiteral]), and [UsageGroupingRule.getParentGroupsFor] runs strictly on a background read action, so this omits
 * `allowAnalysisOnEdt` / `allowAnalysisFromWriteAction` and the lambda-annotation fallback.
 */
private fun KtFunction.isComposableFunction(): Boolean {
  if (this is KtFunctionLiteral || annotationEntries.isEmpty()) return false
  return CachedValuesManager.getManager(project)
    .getCachedValue(
      this,
      IS_COMPOSABLE_KEY,
      {
        CachedValueProvider.Result.create(
          analyze(this) { ComposeClassIds.Composable in symbol.annotations },
          PsiModificationTracker.MODIFICATION_COUNT,
        )
      },
      false,
    )
}

/**
 * Fast-path pre-check before opening a K2 analysis session.
 *
 * `@Composable` cannot meta-annotate an annotation class, so a function carrying both `@Composable` and a direct or transitive `@Preview`
 * annotation must have at least two annotation entries directly on the function. Revisit if [PREVIEW_CLASS_IDS] ever includes an annotation
 * that implies `@Composable` or if this rule is extended to non-`@Composable` previews.
 */
private fun KtFunction.canHaveComposableAndPreviewAnnotations(): Boolean = this !is KtFunctionLiteral && annotationEntries.size >= 2

/** Returns whether a [KtFunction] is annotated with both `@Composable` and `@Preview` directly or transitively via MultiPreview. */
private fun KtFunction.isComposablePreviewFunction(): Boolean {
  if (!canHaveComposableAndPreviewAnnotations()) return false
  return CachedValuesManager.getManager(project)
    .getCachedValue(
      this,
      IS_COMPOSABLE_PREVIEW_KEY,
      { CachedValueProvider.Result.create(computeIsComposablePreviewFunction(), PsiModificationTracker.MODIFICATION_COUNT) },
      false,
    )
}

private fun KtFunction.computeIsComposablePreviewFunction(): Boolean =
  analyze(this) {
    val classIds = symbol.annotations.classIds
    if (ComposeClassIds.Composable !in classIds) return@analyze false
    val visited = HashSet<ClassId>()
    val queue = ArrayDeque<ClassId>()
    for (classId in classIds) {
      if (classId in PREVIEW_CLASS_IDS) return@analyze true
      if (visited.add(classId) && classId.couldBeMultiPreviewAnnotation()) queue.addLast(classId)
    }
    while (queue.isNotEmpty()) {
      ProgressManager.checkCanceled()
      val annotationClass = findClass(queue.removeFirst()) ?: continue
      for (metaClassId in annotationClass.annotations.classIds) {
        if (metaClassId in PREVIEW_CLASS_IDS) return@analyze true
        if (visited.add(metaClassId) && metaClassId.couldBeMultiPreviewAnnotation()) queue.addLast(metaClassId)
      }
    }
    false
  }

/** Returns whether any of the [UsageTarget]s represent @Composable functions. */
private fun Array<out UsageTarget>.containsComposable(): Boolean =
  asSequence().filterIsInstance<PsiElementUsageTarget>().mapNotNull { it.element as? KtFunction }.any(KtFunction::isComposableFunction)

class ComposeUsageGroupingRuleProvider : UsageGroupingRuleProviderEx {
  override fun getActiveRules(project: Project): Array<UsageGroupingRule> = arrayOf(PreviewUsageGroupingRule)

  override fun getAllRules(project: Project, usageView: UsageView?): Array<UsageGroupingRule> = arrayOf(PreviewUsageGroupingRule)
}

private object PreviewUsageGroupingRule : UsageGroupingRuleEx {
  // TODO(b/279446921): Replace with @Preview icon when available.
  override fun getIcon() = null

  override fun getRank() = UsageGroupingRulesDefaultRanks.BEFORE_USAGE_TYPE.absoluteRank

  override fun getTitle() = ComposeBundle.message("separate.preview.usages")

  override fun getParentGroupsFor(usage: Usage, targets: Array<out UsageTarget>): List<UsageGroup> {
    // This block exists to facilitate end-to-end testing for ShowUsages. When ShowUsages is
    // invoked, irrespective of whether anything
    // related to compose is happening, this code will execute for each Usage seen, logging
    // something to idea.log we can look for in our
    // end-to-end test, provided we turn on debugging for this class.
    if (java.lang.Boolean.getBoolean("studio.run.under.integration.test")) {
      Logger.getInstance(ComposeUsageGroupingRuleProvider::class.java).debug("Saw usage: ${usage.presentation.plainText.trim()}")
    }

    val element = (usage as? PsiElementUsage)?.element ?: return emptyList()
    return when {
      !targets.containsComposable() -> emptyList()
      element.isInPreviewFunction() -> listOf(PreviewUsageGroup)
      else -> listOf(ProductionUsageGroup)
    }
  }
}

internal object PreviewUsageGroup : UsageGroupBase(1) {
  // TODO(b/279446921): Replace with @Preview icon when available.
  override fun getIcon(): Icon? = null

  override fun getPresentableGroupText() = ComposeBundle.message("usage.group.in.preview.function")
}

internal object ProductionUsageGroup : UsageGroupBase(0) {
  override fun getIcon(): Icon? = null

  override fun getPresentableGroupText() = ComposeBundle.message("usage.group.in.nonpreview.function")
}
