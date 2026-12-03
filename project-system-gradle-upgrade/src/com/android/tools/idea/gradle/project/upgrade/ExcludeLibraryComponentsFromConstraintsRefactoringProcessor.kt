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
package com.android.tools.idea.gradle.project.upgrade

import com.android.ide.common.repository.AgpVersion
import com.android.tools.idea.gradle.dsl.utils.FN_GRADLE_PROPERTIES
import com.google.wireless.android.sdk.stats.UpgradeAssistantComponentInfo
import com.intellij.lang.properties.psi.PropertiesFile
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.psi.PsiManager
import com.intellij.usageView.UsageInfo

/**
 * Starting with AGP 10.0, the default value of `android.dependency.excludeLibraryComponentsFromConstraints` is `true`. When
 * `android.dependency.useConstraints` is effectively `true` (explicitly `true` in `gradle.properties`, or unset when upgrading from a
 * version lower than 9.0.0-alpha02 where `DependencyConstraintsRefactoringProcessor` preserves its old `true` default) and
 * `android.dependency.excludeLibraryComponentsFromConstraints` is not defined, this refactoring sets
 * `android.dependency.excludeLibraryComponentsFromConstraints=false` to preserve the previous behavior when upgrading from a version lower
 * than 10.0.0-alpha01.
 */
class ExcludeLibraryComponentsFromConstraintsRefactoringProcessor : AbstractBooleanPropertyDefaultRefactoringProcessor {
  constructor(project: Project, current: AgpVersion, new: AgpVersion) : super(project, current, new)

  constructor(processor: AgpUpgradeRefactoringProcessor) : super(processor)

  override val propertyKey = "android.dependency.excludeLibraryComponentsFromConstraints"
  override val oldDefault = false
  @Suppress("DEPRECATION")
  override val upgradeEventKind =
    UpgradeAssistantComponentInfo.UpgradeAssistantComponentKind.EXCLUDE_LIBRARY_COMPONENTS_FROM_CONSTRAINTS_DEFAULT
  override val insertPropertyText = AgpUpgradeBundle.message("excludeLibraryComponentsFromConstraints.enable.usageType")
  override val tooltip = AgpUpgradeBundle.message("excludeLibraryComponentsFromConstraints.tooltipText")
  override val usageViewHeader = AgpUpgradeBundle.message("excludeLibraryComponentsFromConstraints.usageView.header")
  override val necessityInfo = PointNecessity(DEFAULT_CHANGED)
  override val readMoreUrlRedirect = ReadMoreUrlRedirect("exclude-library-constraints-default")

  override fun getRefactoringId() = "com.android.tools.agp.upgrade.excludeLibraryComponentsFromConstraints"

  override fun getCommandName() = AgpUpgradeBundle.message("excludeLibraryComponentsFromConstraints.commandName")

  override fun getShortDescription() = AgpUpgradeBundle.message("excludeLibraryComponentsFromConstraints.shortDescription")

  override fun findComponentUsages(): Array<out UsageInfo> {
    val baseDir = project.guessProjectDir() ?: return UsageInfo.EMPTY_ARRAY
    val gradlePropertiesVirtualFile = baseDir.findChild(FN_GRADLE_PROPERTIES)
    val useConstraintsProperty =
      if (gradlePropertiesVirtualFile != null && gradlePropertiesVirtualFile.exists()) {
        val gradlePropertiesPsiFile = PsiManager.getInstance(project).findFile(gradlePropertiesVirtualFile)
        if (gradlePropertiesPsiFile !is PropertiesFile) {
          return UsageInfo.EMPTY_ARRAY
        }
        gradlePropertiesPsiFile.findPropertyByKeyWithoutIndex(USE_CONSTRAINTS_PROPERTY_KEY)
      } else {
        null
      }
    val useConstraintsEnabled =
      if (useConstraintsProperty != null) {
        useConstraintsProperty.value?.trim()?.equals("true", ignoreCase = true) == true
      } else {
        current < DependencyConstraintsRefactoringProcessor.DEFAULT_CHANGED
      }
    if (!useConstraintsEnabled) {
      return UsageInfo.EMPTY_ARRAY
    }
    return super.findComponentUsages()
  }

  companion object {
    const val USE_CONSTRAINTS_PROPERTY_KEY = "android.dependency.useConstraints"
    val DEFAULT_CHANGED: AgpVersion = AgpVersion.parse("10.0.0-alpha01")
  }
}
