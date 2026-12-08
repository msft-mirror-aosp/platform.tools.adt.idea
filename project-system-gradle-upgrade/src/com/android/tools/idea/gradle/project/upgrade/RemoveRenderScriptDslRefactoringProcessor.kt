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
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel
import com.android.tools.idea.gradle.dsl.api.ext.GradlePropertyModel.BOOLEAN_TYPE
import com.android.tools.idea.gradle.dsl.model.android.android
import com.android.tools.idea.projectsystem.gradle.isMainModule
import com.android.tools.idea.util.androidFacet
import com.google.wireless.android.sdk.stats.UpgradeAssistantComponentInfo
import com.google.wireless.android.sdk.stats.UpgradeAssistantComponentInfo.UpgradeAssistantComponentKind
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.refactoring.ui.UsageViewDescriptorAdapter
import com.intellij.usageView.UsageInfo
import com.intellij.usageView.UsageViewDescriptor
import com.intellij.usages.impl.rules.UsageType

/**
 * Starting with AGP 10.0.0-alpha01, RenderScript support and its DSL properties are removed. This processor blocks upgrades to AGP
 * 10.0.0-alpha01 or newer if RenderScript is enabled in the project; otherwise, it removes obsolete RenderScript DSL declarations from
 * build files.
 */
class RemoveRenderScriptDslRefactoringProcessor : AgpUpgradeComponentRefactoringProcessor {
  constructor(project: Project, current: AgpVersion, new: AgpVersion) : super(project, current, new)

  constructor(processor: AgpUpgradeRefactoringProcessor) : super(processor)

  override val necessityInfo = PointNecessity(REMOVED_VERSION)

  object RenderScriptUsed :
    BlockReason(
      shortDescription = "RenderScript is no longer supported starting in AGP 10.0.0-alpha01.",
      description =
        "Migrate away from RenderScript, remove or disable RenderScript in your project's build configuration, " +
          "and make sure your project builds correctly before continuing.",
    )

  @Volatile private var _isRenderScriptEnabledCache: Boolean? = null

  private val isRenderScriptEnabled: Boolean
    get() {
      return _isRenderScriptEnabledCache ?: runReadAction { isRenderScriptEnabledNoCache() }.also { _isRenderScriptEnabledCache = it }
    }

  override fun initializeComponentExtraCaches() {
    super.initializeComponentExtraCaches()
    _isRenderScriptEnabledCache = isRenderScriptEnabledNoCache()
  }

  override fun blockProcessorReasons(): List<BlockReason> =
    listOfNotNull(RenderScriptUsed.takeIf { current < REMOVED_VERSION && new >= REMOVED_VERSION && isRenderScriptEnabled })

  private fun isRenderScriptEnabledNoCache(): Boolean {
    val enabledInDsl =
      projectBuildModel.allIncludedBuildModels.any { buildModel ->
        val renderScriptModel = buildModel.android().buildFeatures().renderScript()
        renderScriptModel.valueType != GradlePropertyModel.ValueType.NONE && renderScriptModel.getValue(BOOLEAN_TYPE) != false
      }
    if (enabledInDsl) return true

    val explicitDefaultPropertyValue = project.findRootGradlePropertiesValue("android.defaults.buildfeatures.renderscript")?.trim()
    val defaultRenderScriptEnabled =
      when {
        explicitDefaultPropertyValue != null ->
          current < AgpVersion.parse("9.0.0-alpha01") && explicitDefaultPropertyValue.equals("true", ignoreCase = true)
        else -> current < RenderScriptDefaultRefactoringProcessor.DEFAULT_CHANGED
      }
    if (!defaultRenderScriptEnabled) return false

    val modules = ModuleManager.getInstance(project).modules.filter { it.isMainModule() }
    return modules.any { module ->
      val facet = module.androidFacet ?: return@any false
      val isRenderScriptUsed =
        facet.mainAndAndroidTestSourceProviders().any { provider ->
          provider.renderscriptDirectoryUrls.any(::isNonEmptySourceDirectoryUrl)
        }
      if (!isRenderScriptUsed) return@any false
      val buildModel = projectBuildModel.getModuleBuildModel(module)
      val renderScriptDisabledInModule = buildModel?.android()?.buildFeatures()?.renderScript()?.getValue(BOOLEAN_TYPE) == false
      !renderScriptDisabledInModule
    }
  }

  override fun findComponentUsages(): Array<out UsageInfo> {
    val usages = ArrayList<UsageInfo>()
    projectBuildModel.allIncludedBuildModels.forEach { buildModel ->
      usages.addAll(REMOVE_RENDER_SCRIPT_PROPERTIES_INFO.findBuildModelUsages(this, buildModel))
    }
    return usages.toArray(UsageInfo.EMPTY_ARRAY)
  }

  override fun completeComponentInfo(builder: UpgradeAssistantComponentInfo.Builder): UpgradeAssistantComponentInfo.Builder =
    builder.setKind(UpgradeAssistantComponentKind.REMOVE_RENDER_SCRIPT_DSL)

  override fun getCommandName(): String = AgpUpgradeBundle.message("removeRenderScriptDslRefactoringProcessor.commandName")

  override fun getShortDescription(): String =
    """
    Support for RenderScript and its build configuration DSL has been removed
    in Android Gradle Plugin 10.0.  Upgrading will be blocked if RenderScript
    is enabled; otherwise, obsolete RenderScript DSL declarations will be
    removed from build files.
    """
      .trimIndent()

  override fun getRefactoringId(): String = "com.android.tools.agp.upgrade.removeRenderScriptDsl"

  override fun createUsageViewDescriptor(usages: Array<out UsageInfo>): UsageViewDescriptor {
    return object : UsageViewDescriptorAdapter() {
      override fun getElements(): Array<PsiElement> = PsiElement.EMPTY_ARRAY

      override fun getProcessedElementsHeader(): String =
        AgpUpgradeBundle.message("removeRenderScriptDslRefactoringProcessor.usageView.header")
    }
  }

  companion object {
    val REMOVED_VERSION: AgpVersion = AgpVersion.parse("10.0.0-alpha01")

    val REMOVE_RENDER_SCRIPT_DSL_USAGE_TYPE =
      UsageType(AgpUpgradeBundle.messagePointer("removeRenderScriptDslRefactoringProcessor.remove.usageType"))

    val REMOVE_RENDER_SCRIPT_PROPERTIES_INFO =
      RemovePropertiesInfo(
        propertyModelListGetter = {
          val android = android()
          val flavors = listOf(android.defaultConfig()) + android.productFlavors()
          listOf(android.buildFeatures().renderScript()) +
            flavors.flatMap { flavor ->
              listOf(
                flavor.renderscriptTargetApi(),
                flavor.renderscriptSupportModeEnabled(),
                flavor.renderscriptSupportModelBlasEnabled(),
                flavor.renderscriptNdkModeEnabled(),
              )
            } +
            android.buildTypes().flatMap { buildType ->
              listOf(buildType.renderscriptDebuggable(), buildType.renderscriptOptimLevel())
            } +
            android.sourceSets().map { sourceSet -> sourceSet.renderscript() }
        },
        tooltipTextSupplier = AgpUpgradeBundle.messagePointer("removeRenderScriptDslRefactoringProcessor.remove.tooltipText"),
        usageType = REMOVE_RENDER_SCRIPT_DSL_USAGE_TYPE,
      )
  }
}
