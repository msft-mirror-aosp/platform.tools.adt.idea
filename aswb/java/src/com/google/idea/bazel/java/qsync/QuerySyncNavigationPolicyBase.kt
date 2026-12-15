/*
 * Copyright 2026 The Bazel Authors. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.idea.bazel.java.qsync

import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNameHelper
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiType
import com.intellij.psi.impl.compiled.ClsClassImpl
import com.intellij.psi.impl.compiled.ClsCustomNavigationPolicy
import com.intellij.psi.impl.compiled.ClsFieldImpl
import com.intellij.psi.impl.compiled.ClsFileImpl
import com.intellij.psi.impl.compiled.ClsMethodImpl
import com.intellij.psi.util.MethodSignatureUtil
import com.intellij.psi.util.TypeConversionUtil

/** Common implementation methods that shared by navigation policies. */
interface QuerySyncNavigationPolicyBase : ClsCustomNavigationPolicy {

  override fun getNavigationElement(clsClass: ClsClassImpl): PsiClass? {
    val containingClass = clsClass.containingClass as? ClsClassImpl
    if (containingClass != null) {
      return getNavigationElement(containingClass)?.findInnerClassByName(clsClass.name, false)
    }

    val clsFileImpl = clsClass.containingFile as? ClsFileImpl ?: return null
    val navElement = getNavigationElement(clsFileImpl)
    return (navElement as? PsiClassOwner)?.classes?.find { it.name == clsClass.name }
  }

  override fun getNavigationElement(clsMethod: ClsMethodImpl): PsiElement? {
    val clsClass = clsMethod.containingClass as? ClsClassImpl ?: return null
    val srcClass = getNavigationElement(clsClass) ?: return null
    val candidates = srcClass.findMethodsByName(clsMethod.name, false)
    if (candidates.size == 1 && MethodSignatureUtil.areParametersErasureEqual(candidates[0], clsMethod)) {
      return candidates[0]
    }
    // areParametersErasureEqual treats unresolved types with the same simple name as equal and rejects
    // out-of-project source types, so with overloads prefer an exact qualified-name match, then a
    // simple-name match, before falling back to it.
    return candidates.firstOrNull { areErasedParametersEquivalent(it, clsMethod, allowSimpleNameMatch = false) }
      ?: candidates.firstOrNull { areErasedParametersEquivalent(it, clsMethod, allowSimpleNameMatch = true) }
      ?: candidates.firstOrNull { MethodSignatureUtil.areParametersErasureEqual(it, clsMethod) }
  }

  override fun getNavigationElement(clsField: ClsFieldImpl): PsiElement? {
    val clsClass = clsField.containingClass as? ClsClassImpl ?: return null
    val srcClass = getNavigationElement(clsClass) ?: return null
    return srcClass.findFieldByName(clsField.name, false)
  }
}

/**
 * Fallback signature match for out-of-project source files whose parameter types resolve to source [PsiClass] declarations (for example,
 * same-file nested or enclosing types). IntelliJ's [MethodSignatureUtil.areParametersErasureEqual] compares resolved classes via
 * `PsiManager.areElementsEquivalent`, which returns false when the source file is outside project and library source roots.
 *
 * When [allowSimpleNameMatch] is true, an unresolved source type also matches a compiled type with the same simple name. Callers try exact
 * qualified-name matches across all candidates first, so this looser match only applies when no overload matches exactly.
 */
private fun areErasedParametersEquivalent(srcMethod: PsiMethod, clsMethod: ClsMethodImpl, allowSimpleNameMatch: Boolean): Boolean {
  if (srcMethod.isConstructor != clsMethod.isConstructor) return false
  val srcParamList = srcMethod.parameterList
  val clsParamList = clsMethod.parameterList
  if (srcParamList.parametersCount != clsParamList.parametersCount) return false
  val srcParams = srcParamList.parameters
  val clsParams = clsParamList.parameters
  return srcParams.indices.all { i -> areErasedTypesEquivalent(srcParams[i].type, clsParams[i].type, allowSimpleNameMatch) }
}

private fun areErasedTypesEquivalent(srcType: PsiType, clsType: PsiType, allowSimpleNameMatch: Boolean): Boolean {
  val erasedSrc = TypeConversionUtil.erasure(srcType) ?: return false
  val erasedCls = TypeConversionUtil.erasure(clsType) ?: return false
  return areCanonicalErasedTypesEqual(erasedSrc, erasedCls, allowSimpleNameMatch)
}

private fun areCanonicalErasedTypesEqual(srcType: PsiType, clsType: PsiType, allowSimpleNameMatch: Boolean): Boolean {
  if (srcType is PsiArrayType || clsType is PsiArrayType) {
    return srcType is PsiArrayType &&
      clsType is PsiArrayType &&
      areCanonicalErasedTypesEqual(srcType.componentType, clsType.componentType, allowSimpleNameMatch)
  }
  if (srcType is PsiPrimitiveType || clsType is PsiPrimitiveType) {
    return srcType == clsType
  }
  if (srcType !is PsiClassType || clsType !is PsiClassType) {
    return srcType == clsType
  }

  val srcResolved = srcType.resolve()
  val clsResolved = clsType.resolve()
  if (srcResolved != null && clsResolved != null) {
    return srcResolved.qualifiedName != null && srcResolved.qualifiedName == clsResolved.qualifiedName
  }

  val srcQName = srcResolved?.qualifiedName ?: PsiNameHelper.getQualifiedClassName(srcType.canonicalText, true)
  val clsQName = clsResolved?.qualifiedName ?: PsiNameHelper.getQualifiedClassName(clsType.canonicalText, true)
  if (srcQName.isEmpty() || clsQName.isEmpty()) return false
  if (srcQName == clsQName) return true

  return allowSimpleNameMatch && srcResolved == null && clsQName.endsWith(".$srcQName")
}
