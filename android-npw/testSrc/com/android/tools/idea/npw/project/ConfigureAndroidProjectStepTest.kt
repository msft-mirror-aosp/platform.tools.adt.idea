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
package com.android.tools.idea.npw.project

import com.android.tools.adtui.device.FormFactor
import com.android.tools.idea.npw.model.NewProjectModel
import com.android.tools.idea.npw.model.NewProjectModuleModel
import com.android.tools.idea.npw.module.AndroidApiLevelComboBox
import com.android.tools.idea.npw.module.DEFAULT_RECOMMENDED_MIN_SDK
import com.android.tools.idea.npw.module.RECOMMENDED_MIN_SDK_SERVER_FLAG_NAME
import com.android.tools.idea.npw.module.getPropertiesComponentMinSdkKey
import com.android.tools.idea.npw.platform.AndroidVersionsInfo
import com.android.tools.idea.observable.BatchInvoker
import com.android.tools.idea.observable.TestInvokeStrategy
import com.android.tools.idea.serverflags.ServerFlagService
import com.android.tools.idea.wizard.model.ModelWizard
import com.android.tools.idea.wizard.template.Template
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.replaceService
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.UIUtil
import java.awt.GridBagLayout
import org.jetbrains.android.util.AndroidBundle.message
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito

@RunsInEdt
class ConfigureAndroidProjectStepTest {
  @get:Rule val applicationRule = ApplicationRule()
  @get:Rule val edtRule = EdtRule()
  @get:Rule val disposableRule = DisposableRule()

  private val invokeStrategy = TestInvokeStrategy()

  @Before
  fun setUp() {
    BatchInvoker.setOverrideStrategy(invokeStrategy)
    PropertiesComponent.getInstance().unsetValue(getPropertiesComponentMinSdkKey(FormFactor.MOBILE))
  }

  @After
  fun tearDown() {
    BatchInvoker.clearOverrideStrategy()
    PropertiesComponent.getInstance().unsetValue(getPropertiesComponentMinSdkKey(FormFactor.MOBILE))
  }

  @Test
  fun testPackageNameAutoSyncsWithApplicationNameWhenDefault() {
    val projectModel = NewProjectModel()
    val moduleModel = NewProjectModuleModel(projectModel)
    moduleModel.newRenderTemplate.setValue(Template.NoActivity)

    val step = ConfigureAndroidProjectStep(moduleModel, projectModel)
    Disposer.register(disposableRule.disposable, step)
    val facade = Mockito.mock(ModelWizard.Facade::class.java)

    step.onWizardStarting(facade)
    step.onEntering()
    invokeStrategy.updateAllSteps()

    val basePackage = NewProjectModel.getSuggestedProjectPackage()
    assertThat(projectModel.packageName.get()).isEqualTo("$basePackage.myapplication")

    projectModel.applicationName.set("Awesome App")
    invokeStrategy.updateAllSteps()

    assertThat(projectModel.packageName.get()).isEqualTo("$basePackage.awesomeapp")
  }

  @Test
  fun testPreSetPackageNameIsRespectedAndDoesNotDesyncOnAppChange() {
    val projectModel = NewProjectModel()
    projectModel.packageName.set("com.custom.preset")

    val moduleModel = NewProjectModuleModel(projectModel)
    moduleModel.newRenderTemplate.setValue(Template.NoActivity)

    val step = ConfigureAndroidProjectStep(moduleModel, projectModel)
    Disposer.register(disposableRule.disposable, step)
    val facade = Mockito.mock(ModelWizard.Facade::class.java)

    step.onWizardStarting(facade)
    step.onEntering()
    invokeStrategy.updateAllSteps()

    assertThat(projectModel.packageName.get()).isEqualTo("com.custom.preset")

    // Modifying applicationName should NOT overwrite custom preset package name
    projectModel.applicationName.set("New App Name")
    invokeStrategy.updateAllSteps()

    assertThat(projectModel.packageName.get()).isEqualTo("com.custom.preset")
  }

  @Test
  fun testStepReentryRespectsPackageNameUpdatedByPrecedingStep() {
    val projectModel = NewProjectModel()
    val moduleModel = NewProjectModuleModel(projectModel)
    moduleModel.newRenderTemplate.setValue(Template.NoActivity)

    val step = ConfigureAndroidProjectStep(moduleModel, projectModel)
    Disposer.register(disposableRule.disposable, step)
    val facade = Mockito.mock(ModelWizard.Facade::class.java)

    // Initial wizard starting with default package
    step.onWizardStarting(facade)
    step.onEntering()
    invokeStrategy.updateAllSteps()

    val basePackage = NewProjectModel.getSuggestedProjectPackage()
    assertThat(projectModel.packageName.get()).isEqualTo("$basePackage.myapplication")

    // External controller or preceding step updates packageName reactively
    projectModel.packageName.set("com.imported.app")
    invokeStrategy.updateAllSteps()

    assertThat(projectModel.packageName.get()).isEqualTo("com.imported.app")

    // Modifying applicationName should now NOT overwrite the newly entered package name
    projectModel.applicationName.set("Updated Name")
    invokeStrategy.updateAllSteps()

    assertThat(projectModel.packageName.get()).isEqualTo("com.imported.app")
  }

  @Test
  fun testTypingAppNameKeepsPackageNameSyncedAcrossMultipleEdits() {
    val projectModel = NewProjectModel()
    val moduleModel = NewProjectModuleModel(projectModel)
    moduleModel.newRenderTemplate.setValue(Template.NoActivity)

    val step = ConfigureAndroidProjectStep(moduleModel, projectModel)
    Disposer.register(disposableRule.disposable, step)
    val facade = Mockito.mock(ModelWizard.Facade::class.java)

    step.onWizardStarting(facade)
    step.onEntering()
    invokeStrategy.updateAllSteps()

    val basePackage = NewProjectModel.getSuggestedProjectPackage()
    assertThat(projectModel.packageName.get()).isEqualTo("$basePackage.myapplication")

    projectModel.applicationName.set("Edit One")
    invokeStrategy.updateAllSteps()
    assertThat(projectModel.packageName.get()).isEqualTo("$basePackage.editone")

    projectModel.applicationName.set("Edit Two")
    invokeStrategy.updateAllSteps()
    assertThat(projectModel.packageName.get()).isEqualTo("$basePackage.edittwo")

    projectModel.applicationName.set("Edit Three")
    invokeStrategy.updateAllSteps()
    assertThat(projectModel.packageName.get()).isEqualTo("$basePackage.editthree")
  }

  @Test
  fun testEmptyModelPackageNameRestoresSync() {
    val projectModel = NewProjectModel()
    projectModel.packageName.set("com.custom.preset")

    val moduleModel = NewProjectModuleModel(projectModel)
    moduleModel.newRenderTemplate.setValue(Template.NoActivity)

    val step = ConfigureAndroidProjectStep(moduleModel, projectModel)
    Disposer.register(disposableRule.disposable, step)
    val facade = Mockito.mock(ModelWizard.Facade::class.java)

    step.onWizardStarting(facade)
    step.onEntering()
    invokeStrategy.updateAllSteps()

    assertThat(projectModel.packageName.get()).isEqualTo("com.custom.preset")

    // Reset/clear package name in model reactively (without needing step reentry)
    projectModel.packageName.set("")
    invokeStrategy.updateAllSteps()

    val basePackage = NewProjectModel.getSuggestedProjectPackage()
    assertThat(projectModel.packageName.get()).isEqualTo("$basePackage.myapplication")

    // Modifying application name should now auto-sync with the package name
    projectModel.applicationName.set("Subsequent App")
    invokeStrategy.updateAllSteps()
    assertThat(projectModel.packageName.get()).isEqualTo("$basePackage.subsequentapp")
  }

  @Test
  fun testLowApiLevelWarningVisibilityAndRowCollapse() {
    val projectModel = NewProjectModel()
    val moduleModel = NewProjectModuleModel(projectModel)
    moduleModel.newRenderTemplate.setValue(Template.NoActivity)

    val step = ConfigureAndroidProjectStep(moduleModel, projectModel)
    Disposer.register(disposableRule.disposable, step)
    val facade = Mockito.mock(ModelWizard.Facade::class.java)

    step.onWizardStarting(facade)
    step.onEntering()
    invokeStrategy.updateAllSteps()

    val minSdkCombo = UIUtil.findComponentOfType(step.component, AndroidApiLevelComboBox::class.java)!!
    val expectedWarningText =
      "<html>" + message("android.wizard.project.help.api.recommended.level", DEFAULT_RECOMMENDED_MIN_SDK) + "</html>"
    val warningLabel = UIUtil.findComponentsOfType(step.component, JBLabel::class.java).first { it.text == expectedWarningText }
    val controlsRoot = warningLabel.parent.parent
    val formPanel = controlsRoot.parent
    val formLayout = formPanel.layout as GridBagLayout
    val controlsRow = formLayout.getConstraints(controlsRoot).gridy
    val emptyLabel =
      formPanel.components.first { component ->
        val constraints = formLayout.getConstraints(component)
        constraints.gridx == 0 && constraints.gridy == controlsRow
      }

    // Initial state after onEntering(): defaults to DEFAULT_RECOMMENDED_MIN_SDK with warning hidden and row collapsed
    assertThat(minSdkCombo.selectedItem).isEqualTo(AndroidVersionsInfo.VersionItem.fromStableVersion(DEFAULT_RECOMMENDED_MIN_SDK))
    assertThat(warningLabel.isVisible).isFalse()
    assertThat(controlsRoot.isVisible).isFalse()
    assertThat(emptyLabel.isVisible).isFalse()
    assertThat(minSdkCombo.getClientProperty("JComponent.outline")).isNull()

    // Selecting an API level below DEFAULT_RECOMMENDED_MIN_SDK shows the warning and expands the row
    minSdkCombo.selectedItem = AndroidVersionsInfo.VersionItem.fromStableVersion(DEFAULT_RECOMMENDED_MIN_SDK - 1)
    invokeStrategy.updateAllSteps()

    assertThat(warningLabel.isVisible).isTrue()
    assertThat(controlsRoot.isVisible).isTrue()
    assertThat(emptyLabel.isVisible).isTrue()
    assertThat(minSdkCombo.getClientProperty("JComponent.outline")).isEqualTo("warning")

    // Raising the API level back to DEFAULT_RECOMMENDED_MIN_SDK hides the warning and collapses the row again
    minSdkCombo.selectedItem = AndroidVersionsInfo.VersionItem.fromStableVersion(DEFAULT_RECOMMENDED_MIN_SDK)
    invokeStrategy.updateAllSteps()

    assertThat(warningLabel.isVisible).isFalse()
    assertThat(controlsRoot.isVisible).isFalse()
    assertThat(emptyLabel.isVisible).isFalse()
    assertThat(minSdkCombo.getClientProperty("JComponent.outline")).isNull()
  }

  @Test
  fun testRecommendedMinSdkFromServerFlag() {
    val customRecommendedSdk = 30
    val mockServerFlagService = Mockito.mock(ServerFlagService::class.java)
    Mockito.`when`(mockServerFlagService.getInt(RECOMMENDED_MIN_SDK_SERVER_FLAG_NAME, DEFAULT_RECOMMENDED_MIN_SDK))
      .thenReturn(customRecommendedSdk)
    ApplicationManager.getApplication().replaceService(ServerFlagService::class.java, mockServerFlagService, disposableRule.disposable)

    val projectModel = NewProjectModel()
    val moduleModel = NewProjectModuleModel(projectModel)
    moduleModel.newRenderTemplate.setValue(Template.NoActivity)

    val step = ConfigureAndroidProjectStep(moduleModel, projectModel)
    Disposer.register(disposableRule.disposable, step)
    val facade = Mockito.mock(ModelWizard.Facade::class.java)

    step.onWizardStarting(facade)
    step.onEntering()
    invokeStrategy.updateAllSteps()

    val minSdkCombo = UIUtil.findComponentOfType(step.component, AndroidApiLevelComboBox::class.java)!!
    val expectedWarningText = "<html>" + message("android.wizard.project.help.api.recommended.level", customRecommendedSdk) + "</html>"
    val warningLabel = UIUtil.findComponentsOfType(step.component, JBLabel::class.java).first { it.text == expectedWarningText }

    assertThat(minSdkCombo.selectedItem).isEqualTo(AndroidVersionsInfo.VersionItem.fromStableVersion(customRecommendedSdk))
    assertThat(warningLabel.isVisible).isFalse()

    minSdkCombo.selectedItem = AndroidVersionsInfo.VersionItem.fromStableVersion(customRecommendedSdk - 1)
    invokeStrategy.updateAllSteps()

    assertThat(warningLabel.isVisible).isTrue()
    assertThat(minSdkCombo.getClientProperty("JComponent.outline")).isEqualTo("warning")
  }

  @Test
  fun testOutOfBoundsRecommendedMinSdkFromServerFlagFallsBackToDefault() {
    val mockServerFlagService = Mockito.mock(ServerFlagService::class.java)
    Mockito.`when`(mockServerFlagService.getInt(RECOMMENDED_MIN_SDK_SERVER_FLAG_NAME, DEFAULT_RECOMMENDED_MIN_SDK)).thenReturn(999)
    ApplicationManager.getApplication().replaceService(ServerFlagService::class.java, mockServerFlagService, disposableRule.disposable)

    val projectModel = NewProjectModel()
    val moduleModel = NewProjectModuleModel(projectModel)
    moduleModel.newRenderTemplate.setValue(Template.NoActivity)

    val step = ConfigureAndroidProjectStep(moduleModel, projectModel)
    Disposer.register(disposableRule.disposable, step)
    val facade = Mockito.mock(ModelWizard.Facade::class.java)

    step.onWizardStarting(facade)
    step.onEntering()
    invokeStrategy.updateAllSteps()

    val minSdkCombo = UIUtil.findComponentOfType(step.component, AndroidApiLevelComboBox::class.java)!!
    val expectedWarningText =
      "<html>" + message("android.wizard.project.help.api.recommended.level", DEFAULT_RECOMMENDED_MIN_SDK) + "</html>"
    val warningLabel = UIUtil.findComponentsOfType(step.component, JBLabel::class.java).first { it.text == expectedWarningText }

    assertThat(minSdkCombo.selectedItem).isEqualTo(AndroidVersionsInfo.VersionItem.fromStableVersion(DEFAULT_RECOMMENDED_MIN_SDK))
    assertThat(warningLabel.isVisible).isFalse()
  }
}
