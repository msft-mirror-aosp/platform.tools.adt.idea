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
package com.android.tools.idea.gradle.navigation

import com.android.tools.idea.gradle.catalog.isEndOfDotExpression
import com.android.tools.idea.gradle.util.findCatalogKey
import com.android.tools.idea.gradle.util.findVersionCatalog
import com.android.tools.idea.projectsystem.gradle.isHolderModule
import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.RequestResultProcessor
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.parentOfType
import com.intellij.util.Processor
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.toml.lang.psi.TomlKeySegment
import org.toml.lang.psi.TomlKeyValue

/**
 * Finds usages of version catalog entries in build.gradle.kts files when their Kotlin accessors differ from the text the Kotlin plugin's
 * `KotlinGradleTomlVersionCatalogReferencesSearcher` searches for, namely entries whose segments need escaping (e.g.
 * ``libs.groovy.`for`.core`` for `groovy-for-core`) or have capitalized initials that Gradle lowercases (e.g. `libs.groovy.core.ext` for
 * `groovy-Core-ext`).
 *
 * `KotlinGradleTomlVersionCatalogReferencesSearcher` searches case-sensitively for the entry name with `-` and `_` replaced by `.`, without
 * lowercasing segment initials or escaping identifiers. Gating on whether the normalized escaped accessor differs from that string keeps
 * the two searchers strictly disjoint. This searcher can be removed once the platform one handles both.
 */
class GradleKtsEscapedVersionCatalogReferencesSearcher :
  QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(/* requireReadAction= */ true) {

  override fun processQuery(queryParameters: ReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>) {
    val segment = queryParameters.elementToSearch as? TomlKeySegment ?: return
    val rawName = segment.name ?: return
    val nameParts = rawName.toAccessorParts()
    if (nameParts.any { it.isEmpty() }) return
    val accessor = nameParts.toEscapedAccessor()
    // KotlinGradleTomlVersionCatalogReferencesSearcher searches case-sensitively for split('_', '-').joinToString(".")
    // without lowercasing segment initials or escaping identifiers.
    if (accessor == rawName.split('_', '-').joinToString(".")) return
    if (!isInVersionCatalogFile(segment)) return
    val entry = segment.parentOfType<TomlKeyValue>() ?: return
    queryParameters.optimizer.searchWord(
      accessor,
      queryParameters.effectiveSearchScope.intersectWith(GradleKtsBuildscriptSearchScope(segment.project)),
      UsageSearchContext.IN_CODE,
      /* caseSensitive = */ true,
      segment,
      EscapedUsageProcessor(entry),
    )
  }

  private class EscapedUsageProcessor(private val entry: TomlKeyValue) : RequestResultProcessor() {
    override fun processTextOccurrence(element: PsiElement, offsetInElement: Int, consumer: Processor<in PsiReference>): Boolean {
      // The whole accessor, e.g. libs.groovy.`for`.core, rather than a part of it or libs.groovy.`for`.core.get().
      if (element !is KtDotQualifiedExpression || !element.isEndOfDotExpression()) return true
      val catalog = findVersionCatalog(element.text, element) ?: return true
      if (findCatalogKey(catalog, element.text.substringAfter(".")) != entry) return true
      return consumer.process(EscapedVersionCatalogReference(element, entry))
    }
  }

  private class EscapedVersionCatalogReference(expression: KtDotQualifiedExpression, private val entry: TomlKeyValue) :
    PsiReferenceBase<KtDotQualifiedExpression>(expression) {

    override fun resolve(): PsiElement = entry

    override fun handleElementRename(newElementName: String): PsiElement {
      // The innermost expression is the catalog name followed by the section, e.g. libs.plugins, or by the first part of a library name.
      val innermost = generateSequence(element) { it.receiverExpression as? KtDotQualifiedExpression }.last()
      val prefix = if (innermost.selectorExpression?.text in SECTIONS) innermost.text else innermost.receiverExpression.text
      val newText = prefix + "." + newElementName.toAccessorParts().toEscapedAccessor()
      return element.replace(KtPsiFactory(element.project).createExpression(newText))
    }
  }

  /** build.gradle.kts files, which belong to holder modules. */
  private class GradleKtsBuildscriptSearchScope(project: Project) : GlobalSearchScope(project) {
    override fun contains(file: VirtualFile): Boolean = file.name.endsWith(GradleConstants.KOTLIN_DSL_SCRIPT_EXTENSION)

    override fun isSearchInModuleContent(aModule: Module): Boolean = aModule.isHolderModule()

    override fun isSearchInLibraries(): Boolean = false
  }
}

/** Sections of version catalogs that are a part of accessors. Libraries are accessed without a section. */
private val SECTIONS = setOf("bundles", "plugins", "versions")

/**
 * Splits a catalog entry name into the parts of its accessor, whose first characters Gradle lowercases, e.g. `groovy`, `for` and `core` for
 * `groovy-For-core`.
 */
private fun String.toAccessorParts(): List<String> = split('-', '_', '.').map { part -> part.replaceFirstChar { it.lowercaseChar() } }

/** Joins the parts of a catalog entry name into an accessor, escaping segments that are not plain Kotlin identifiers. */
private fun List<String>.toEscapedAccessor(): String = joinToString(".") { it.quoteIfNeeded() }
