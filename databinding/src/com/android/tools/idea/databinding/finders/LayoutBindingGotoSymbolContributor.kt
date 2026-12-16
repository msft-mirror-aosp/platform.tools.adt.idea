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
package com.android.tools.idea.databinding.finders

import com.android.tools.idea.databinding.cache.LayoutBindingShortNamesCache
import com.android.tools.idea.databinding.psiclass.LightBindingClass
import com.intellij.navigation.ChooseByNameContributorEx
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiMember
import com.intellij.psi.codeStyle.NameUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchScopeUtil
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.psi.util.PsiUtil
import com.intellij.util.Processor
import com.intellij.util.indexing.FindSymbolParameters
import com.intellij.util.indexing.IdFilter

/**
 * Exposes [LightBindingClass.LightDataBindingField] entries to Go to Symbol and symbol search queries (e.g.
 * [com.intellij.navigation.ChooseByNameRegistry.symbolModelContributors]).
 *
 * Because [LightBindingClass.LightDataBindingField.getContainingFile] returns its enclosing [LightBindingClass]'s synthetic in-memory
 * backing file (which has no physical `VirtualFile` and is excluded from [GlobalSearchScope.projectScope]), IntelliJ's default Java field
 * navigation contributor skips it. This contributor resolves matching fields against [GlobalSearchScope] using either the backing file or
 * the underlying layout XML file.
 */
class LayoutBindingGotoSymbolContributor : ChooseByNameContributorEx {
  override fun processNames(processor: Processor<in String>, scope: GlobalSearchScope, filter: IdFilter?) {
    val project = scope.project ?: return
    if (DumbService.isDumb(project)) return
    val cache = findCache(project) ?: return
    cache.processFieldNamesForSymbolSearch(scope, processor)
  }

  override fun processElementsWithName(name: String, processor: Processor<in NavigationItem>, parameters: FindSymbolParameters) {
    val scope = parameters.searchScope
    val project = scope.project ?: return
    if (DumbService.isDumb(project)) return
    val cache = findCache(project) ?: return
    val qualifiedMatcher = createQualifiedNameMatcher(parameters.completePattern)
    for (field in cache.getFieldsByNameForSymbolSearch(name, scope)) {
      ProgressManager.checkCanceled()
      // Avoid duplicates if IntelliJ's default field contributor would also emit this field.
      if (field.containingFile?.virtualFile != null && PsiSearchScopeUtil.isInScope(scope, field)) continue
      if (qualifiedMatcher(field) && !processor.process(field)) {
        return
      }
    }
  }

  private fun findCache(project: Project): LayoutBindingShortNamesCache? =
    PsiShortNamesCache.EP_NAME.getExtensionsIfPointIsRegistered(project).filterIsInstance<LayoutBindingShortNamesCache>().firstOrNull()

  private fun createQualifiedNameMatcher(completePattern: String): (PsiMember) -> Boolean {
    if (completePattern.contains('#') && completePattern.endsWith(')')) {
      return { false }
    }
    if (completePattern.contains('.') || completePattern.contains('#') || completePattern.contains('$')) {
      val normalized = completePattern.replace("#", ".*").replace(".", ".*").replace("$", ".*")
      val matcher = NameUtil.buildMatcher("*$normalized").build()
      return { member ->
        val qualifiedName = PsiUtil.getMemberQualifiedName(member)
        qualifiedName != null && matcher.matches(qualifiedName)
      }
    }
    return { true }
  }
}
