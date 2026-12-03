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
package com.android.tools.idea.compose.preview.util

import com.android.tools.idea.preview.PsiPreviewElement
import com.android.tools.preview.ComposePreviewElementInstance
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiImportStatementBase
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtReferenceExpression

private const val EDGE_RIGHT = "EDGE_RIGHT"
private const val EDGE_LEFT = "EDGE_LEFT"
private const val EDGE_NONE = "EDGE_NONE"
private const val NAVIGATION_EVENT = "NavigationEvent"
private const val NAVIGATION_EVENT_PACKAGE_NAME = "androidx.navigationevent"
private val EDGE_NAVIGATION_CONSTANTS = setOf(EDGE_RIGHT, EDGE_LEFT, EDGE_NONE)
private val FULLY_QUALIFIED_NAME_EDGES = EDGE_NAVIGATION_CONSTANTS.map { "$NAVIGATION_EVENT_PACKAGE_NAME.$NAVIGATION_EVENT.$it" }.toSet()
private val SHORT_FORM_EDGES = EDGE_NAVIGATION_CONSTANTS.map { "$NAVIGATION_EVENT.$it" }.toSet() + EDGE_NAVIGATION_CONSTANTS

/** [PsiFile] containing this PreviewElement. null if there is no source file, like in synthetic preview elements. */
val PsiPreviewElement.containingFile: PsiFile?
  get() = runReadAction { previewBody?.containingFile ?: previewElementDefinition?.containingFile }

/**
 * Evaluates whether the user's source code explicitly implements edge navigation by checking for usage of `NavigationEvent` edge constants
 * in the file containing this [ComposePreviewElementInstance] or in project source files it directly references.
 *
 * @return true if the preview source file or a directly referenced project source file actively references any back navigation edge event,
 *   false otherwise.
 */
suspend fun ComposePreviewElementInstance<*>.isEdgeNavigationImplemented(): Boolean {
  val (isImplementedInPreviewFile, previewProject) =
    readAction {
      val previewSourceFile = findPreviewSourceFile() ?: return@readAction false to null
      // Check the preview's own file first so single-file previews do not wait for smart mode or
      // resolve cross-file references.
      if (previewSourceFile.isEdgeNavigationImplementedInFile()) {
        true to null
      } else {
        false to previewSourceFile.project.takeUnless { project -> project.isDisposed }
      }
    }
  if (isImplementedInPreviewFile) return true
  if (previewProject == null) return false

  // Wait for indices via smartReadAction before resolving cross-file Kotlin references.
  return smartReadAction(previewProject) {
    (findPreviewSourceFile() as? KtFile)?.hasEdgeNavigationInReferencedFiles() == true
  }
}

/** Returns true if this [PsiFile] directly uses any `NavigationEvent` edge constants in its code. */
private fun PsiFile.isEdgeNavigationImplementedInFile(): Boolean {
  val isImported = isNavigationEventImported()
  return hasNavigationEdgeReferences(isImported)
}

/** Returns true if any project source file directly referenced by this file implements edge navigation. */
private fun KtFile.hasEdgeNavigationInReferencedFiles(): Boolean {
  val projectFileIndex = ProjectFileIndex.getInstance(project)
  return analyze(this) {
    PsiTreeUtil.findChildrenOfType(
        this@hasEdgeNavigationInReferencedFiles,
        KtReferenceExpression::class.java,
      )
      .asSequence()
      .filter { referenceExpression ->
        PsiTreeUtil.getParentOfType(
          referenceExpression,
          KtImportDirective::class.java,
          KtPackageDirective::class.java,
        ) == null
      }
      .flatMap { referenceExpression ->
        // Resolving many references can be slow, so let pending write actions cancel this read.
        ProgressManager.checkCanceled()
        referenceExpression.references.filterIsInstance<KtReference>()
      }
      .flatMap { kotlinReference -> kotlinReference.resolveToSymbols() }
      .mapNotNull { resolvedSymbol ->
        resolvedSymbol.toProjectSourceFile(
          this@hasEdgeNavigationInReferencedFiles,
          projectFileIndex,
        )
      }
      .distinct()
      .any { referencedFile -> referencedFile.isEdgeNavigationImplementedInFile() }
  }
}

/** Resolves a [KaSymbol] to its containing project source [PsiFile], skipping packages and libraries. */
private fun KaSymbol.toProjectSourceFile(
  currentFile: PsiFile,
  projectFileIndex: ProjectFileIndex,
): PsiFile? {
  // Skip packages and library symbols before accessing PSI to avoid synthetic elements or
  // unnecessary bytecode decompilation.
  if (this is KaPackageSymbol || origin == KaSymbolOrigin.LIBRARY || origin == KaSymbolOrigin.JAVA_LIBRARY) {
    return null
  }
  val declarationFile = psi?.containingFile?.takeIf { containingFile -> containingFile != currentFile } ?: return null
  val virtualFile = declarationFile.virtualFile ?: return null
  return declarationFile.takeIf { projectFileIndex.isInSourceContent(virtualFile) }
}

/** Finds the source file associated with this [ComposePreviewElementInstance]. */
private fun ComposePreviewElementInstance<*>.findPreviewSourceFile(): PsiFile? {
  return (previewBody as? SmartPsiElementPointer<*>)?.containingFile
    ?: (previewBody as? PsiElement)?.containingFile
    ?: (previewElementDefinition as? SmartPsiElementPointer<*>)?.containingFile
    ?: (previewElementDefinition as? PsiElement)?.containingFile
}

/** Returns true if this file contains an import directive or package declaration for navigation events. */
private fun PsiFile.isNavigationEventImported(): Boolean {
  var isNavigationEventImportFound = false
  accept(
    object : PsiRecursiveElementWalkingVisitor() {
      override fun visitElement(element: PsiElement) {
        if (element is KtImportDirective || element is PsiImportStatementBase) {
          val importText = element.text
          if (
            importText.contains("$NAVIGATION_EVENT_PACKAGE_NAME.*") ||
              importText.contains("$NAVIGATION_EVENT_PACKAGE_NAME.$NAVIGATION_EVENT")
          ) {
            isNavigationEventImportFound = true
            stopWalking()
          }
        }
        super.visitElement(element)
      }
    }
  )
  return isNavigationEventImportFound
}

/**
 * Returns true if this file actively references any of the edge navigation constants.
 *
 * @param isImported true if the navigation events package or classes are imported in this file.
 */
private fun PsiFile.hasNavigationEdgeReferences(isImported: Boolean): Boolean {
  var hasReferences = false
  accept(
    object : PsiRecursiveElementWalkingVisitor() {
      override fun visitElement(element: PsiElement) {
        if (element is PsiComment) return

        if (isEdgeImplementedInCode(element, isImported)) {
          hasReferences = true
          stopWalking()
        }
        super.visitElement(element)
      }
    }
  )
  return hasReferences
}

/** Checks whether this leaf element matches exactly one of the target edge navigation constants. */
private fun isEdgeImplementedInCode(element: PsiElement, isImported: Boolean): Boolean {
  if (element.text in FULLY_QUALIFIED_NAME_EDGES) {
    return true
  }
  return isImported && element.text in SHORT_FORM_EDGES
}
