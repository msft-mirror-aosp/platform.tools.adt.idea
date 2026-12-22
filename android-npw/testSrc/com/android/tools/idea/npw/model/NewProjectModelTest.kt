/*
 * Copyright (C) 2016 The Android Open Source Project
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
package com.android.tools.idea.npw.model

import com.android.sdklib.AndroidApiLevel
import com.android.sdklib.AndroidMajorVersion
import com.android.sdklib.AndroidVersion
import com.android.tools.adtui.workbench.PropertiesComponentMock
import com.android.tools.analytics.UsageTrackerRule
import com.android.tools.idea.gemini.GeminiPluginApi
import com.android.tools.idea.gemini.SourceProjectType
import com.android.tools.idea.gemini.TargetProjectType
import com.android.tools.idea.gradle.plugin.AgpVersions
import com.android.tools.idea.npw.model.NewProjectModel.Companion.PROPERTIES_ANDROID_PACKAGE_KEY
import com.android.tools.idea.npw.model.NewProjectModel.Companion.PROPERTIES_KOTLIN_SUPPORT_KEY
import com.android.tools.idea.npw.model.NewProjectModel.Companion.PROPERTIES_NPW_ASKED_LANGUAGE_KEY
import com.android.tools.idea.npw.model.NewProjectModel.Companion.PROPERTIES_NPW_LANGUAGE_KEY
import com.android.tools.idea.npw.model.NewProjectModel.Companion.nameToJavaPackage
import com.android.tools.idea.npw.module.ModuleModel
import com.android.tools.idea.npw.platform.AndroidVersionsInfo
import com.android.tools.idea.npw.project.GradleAndroidModuleTemplate
import com.android.tools.idea.observable.core.ObjectValueProperty
import com.android.tools.idea.projectsystem.ProjectSystemService
import com.android.tools.idea.projectsystem.gradle.GradleProjectSystem
import com.android.tools.idea.templates.recipe.RenderingContext
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.wizard.template.Category
import com.android.tools.idea.wizard.template.DslLanguage
import com.android.tools.idea.wizard.template.FormFactor
import com.android.tools.idea.wizard.template.Language
import com.android.tools.idea.wizard.template.Language.Java
import com.android.tools.idea.wizard.template.Language.Kotlin
import com.android.tools.idea.wizard.template.ProjectTemplateData
import com.android.tools.idea.wizard.template.Recipe
import com.android.tools.idea.wizard.template.RecipeExecutor
import com.android.tools.idea.wizard.template.Template
import com.android.tools.idea.wizard.template.TemplateConstraint
import com.android.tools.idea.wizard.template.TemplateFlag
import com.android.tools.idea.wizard.template.Thumb
import com.android.tools.idea.wizard.template.Widget
import com.android.tools.idea.wizard.template.WizardUiContext
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.EventKind.WIZARD_TEMPLATES_USAGE
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.TemplatesUsage
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.TemplatesUsage.TemplateComponent
import com.google.wireless.android.sdk.stats.AndroidStudioEvent.TemplatesUsage.TemplateModule
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.ui.components.JBLabel
import java.io.File
import javax.swing.JComponent
import org.gradle.util.GradleVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class NewProjectModelTest {
  @get:Rule val projectRule = AndroidProjectRule.onDisk()
  @get:Rule val disposableRule = DisposableRule()
  @get:Rule val usageTrackerRule = UsageTrackerRule()
  @get:Rule val tempFolder = TemporaryFolder()

  private val project = mock<Project>()
  private val geminiPluginApi = mock<GeminiPluginApi>()

  @Test
  fun nameToPackageReturnsSanitizedPackageName() {
    assertEquals("", nameToJavaPackage("#"))
    assertEquals("aswitch", nameToJavaPackage("switch"))
    assertEquals("aswitch", nameToJavaPackage("Switch"))
    assertEquals("myapplication", nameToJavaPackage("#My \$AppLICATION"))
    assertEquals("myapplication", nameToJavaPackage("My..\u2603..APPLICATION"))
  }

  @Test
  fun nameToPackageIgnoresParentModule() {
    assertEquals("lib", nameToJavaPackage(":lib"))
    assertEquals("lib", nameToJavaPackage("libs:lib"))
    assertEquals("lib", nameToJavaPackage(":libs:lib"))
    assertEquals("lib", nameToJavaPackage("::libs:lib"))
  }

  @Test
  fun initialLanguage() {
    // We have 3 variables, with values:
    // Already saved Language => {Kotlin, Java, null}
    // Old Kotlin checkBox selected? => {true, false}
    // Is a new User? => {true, false}

    // There are 3x2x2=12 combinations:
    testInitialLanguage(Kotlin, false, false, Kotlin)
    testInitialLanguage(Kotlin, false, true, Kotlin)
    testInitialLanguage(Kotlin, true, false, Kotlin)
    testInitialLanguage(Kotlin, true, true, Kotlin)

    testInitialLanguage(Java, false, false, Java)
    testInitialLanguage(Java, false, true, Java)
    testInitialLanguage(Java, true, false, Java)
    testInitialLanguage(Java, true, true, Java)

    testInitialLanguage(null, false, false, Java)
    testInitialLanguage(null, false, true, Kotlin)
    testInitialLanguage(null, true, false, Kotlin)
    testInitialLanguage(null, true, true, Kotlin)
  }

  @Test
  fun initialLanguageAndAskedUser() {
    val props = PropertiesComponentMock()

    props.setValue(PROPERTIES_NPW_LANGUAGE_KEY, Kotlin.toString())
    var language = NewProjectModel.calculateInitialLanguage(props)
    assertTrue(language.isPresent)
    assertEquals(Kotlin, language.get())

    props.setValue(PROPERTIES_NPW_LANGUAGE_KEY, Java.toString())
    language = NewProjectModel.calculateInitialLanguage(props)
    assertFalse(language.isPresent)
  }

  @Test
  fun launchNewProjectAgent_passesPickedModelAndAgent() {
    ExtensionTestUtil.maskExtensions(GeminiPluginApi.EP_NAME, listOf(geminiPluginApi), disposableRule.disposable)
    val model =
      NewProjectModel().apply {
        prompt.set("Build a notes app")
        modelId.set("gemini-model")
        agentId.set("claude-acp")
      }

    model.launchNewProjectAgent(project)

    verify(geminiPluginApi)
      .launchNewProjectAgent(project, "Build a notes app", emptyList(), modelId = "gemini-model", agentId = "claude-acp")
  }

  @Test
  fun launchAgent_withMigrationImport_passesPickedModelAndAgentToImportAgent() {
    ExtensionTestUtil.maskExtensions(GeminiPluginApi.EP_NAME, listOf(geminiPluginApi), disposableRule.disposable)
    val model =
      NewProjectModel().apply {
        prompt.set("Migration instructions")
        displayText.set("Port project")
        modelId.set("gemini-model")
        agentId.set("claude-acp")
        migrationImportConfig.value = MigrationImportConfig(SourceProjectType.FLUTTER, TargetProjectType.ANDROID, "/flutter")
      }

    model.launchAgent(project)

    verify(geminiPluginApi)
      .launchImportProjectAgent(
        project,
        "Migration instructions",
        emptyList(),
        "Port project",
        modelId = "gemini-model",
        agentId = "claude-acp",
      )
  }

  @Test
  fun launchAgent_withoutMigrationImport_launchesNewProjectAgent() {
    ExtensionTestUtil.maskExtensions(GeminiPluginApi.EP_NAME, listOf(geminiPluginApi), disposableRule.disposable)
    val model = NewProjectModel().apply { prompt.set("Build a notes app") }

    model.launchAgent(project)

    verify(geminiPluginApi).launchNewProjectAgent(project, "Build a notes app", emptyList(), modelId = null, agentId = null)
  }

  @Test
  fun launchNewProjectAgent_withBlankModelAndAgent_passesNull() {
    ExtensionTestUtil.maskExtensions(GeminiPluginApi.EP_NAME, listOf(geminiPluginApi), disposableRule.disposable)
    val model =
      NewProjectModel().apply {
        prompt.set("Build a notes app")
        modelId.set(" ")
        agentId.set("")
      }

    model.launchNewProjectAgent(project)

    verify(geminiPluginApi).launchNewProjectAgent(project, "Build a notes app", emptyList(), modelId = null, agentId = null)
  }

  private fun testInitialLanguage(savedLang: Language?, oldKotlinFlag: Boolean, newUser: Boolean, expectRes: Language) {
    val props = PropertiesComponentMock()
    // After 3.5, we may get "empty" value, if the saved value is not "Kotlin" and we didn't asked the user.
    // This test is only checking saved values, so we set "asked user" flag to true.
    props.setValue(PROPERTIES_NPW_ASKED_LANGUAGE_KEY, true)

    if (savedLang != null) {
      props.setValue(PROPERTIES_NPW_LANGUAGE_KEY, savedLang.toString())
    }
    props.setValue(PROPERTIES_KOTLIN_SUPPORT_KEY, oldKotlinFlag)
    if (!newUser) {
      props.setValue(PROPERTIES_ANDROID_PACKAGE_KEY, "com.example.java")
    }

    // We never expect "Option.empty", if we get one, .get() will throw an exception and the test will fail.
    val actualRes = NewProjectModel.calculateInitialLanguage(props)
    assertTrue(actualRes.isPresent)
    assertEquals(expectRes, actualRes.get())
    assertEquals(props.getValue(PROPERTIES_NPW_LANGUAGE_KEY), actualRes.get().toString())
    assertFalse(savedLang == null && props.isValueSet(PROPERTIES_KOTLIN_SUPPORT_KEY))
  }

  @Test
  fun logRenderingDelegatesToTemplateRendererStrategy() {
    val projectData = createProjectTemplateData(DslLanguage.KTS)
    val strategy = createFakeStrategy("custom") { it.usesLightbuild = true }
    val metrics =
      TemplateMetrics(
        templateType = TemplateComponent.TemplateType.COMPOSE_EMPTY_ACTIVITY,
        wizardContext = TemplateComponent.WizardUiContext.NEW_PROJECT,
        moduleType = TemplateModule.ModuleType.PHONE_TABLET,
        minSdk = AndroidMajorVersion(24),
        targetSdk = AndroidMajorVersion(35),
        bytecodeLevel = null,
        dslLanguage = DslLanguage.KTS,
        useAppCompat = false,
        templateRendererStrategy = strategy,
      )

    logRendering(projectData, projectRule.project, metrics)

    val event = usageTrackerRule.usages.single { it.studioEvent.kind == WIZARD_TEMPLATES_USAGE }.studioEvent
    val templateProject = event.templateUsage.templateProject
    assertThat(templateProject.usesLightbuild).isTrue()
    assertThat(templateProject.usesBuildGradleKts).isFalse()
  }

  @Test
  fun logRenderingReportsKtsWhenNoTemplateRendererStrategy() {
    val projectData = createProjectTemplateData(DslLanguage.KTS)
    val metrics =
      TemplateMetrics(
        templateType = TemplateComponent.TemplateType.COMPOSE_EMPTY_ACTIVITY,
        wizardContext = TemplateComponent.WizardUiContext.NEW_PROJECT,
        moduleType = TemplateModule.ModuleType.PHONE_TABLET,
        minSdk = AndroidMajorVersion(24),
        targetSdk = AndroidMajorVersion(35),
        bytecodeLevel = null,
        dslLanguage = DslLanguage.KTS,
        useAppCompat = false,
      )

    logRendering(projectData, projectRule.project, metrics)

    val event = usageTrackerRule.usages.single { it.studioEvent.kind == WIZARD_TEMPLATES_USAGE }.studioEvent
    val templateProject = event.templateUsage.templateProject
    assertThat(templateProject.usesLightbuild).isFalse()
    assertThat(templateProject.usesBuildGradleKts).isTrue()
  }

  @Test
  fun logRenderingWithDefaultStrategyHookClearsKtsWithoutSettingLightbuild() {
    val projectData = createProjectTemplateData(DslLanguage.KTS)
    val defaultStrategy = createFakeStrategy("other")
    val metrics =
      TemplateMetrics(
        templateType = TemplateComponent.TemplateType.COMPOSE_EMPTY_ACTIVITY,
        wizardContext = TemplateComponent.WizardUiContext.NEW_PROJECT,
        moduleType = TemplateModule.ModuleType.PHONE_TABLET,
        minSdk = AndroidMajorVersion(24),
        targetSdk = AndroidMajorVersion(35),
        bytecodeLevel = null,
        dslLanguage = DslLanguage.KTS,
        useAppCompat = false,
        templateRendererStrategy = defaultStrategy,
      )

    logRendering(projectData, projectRule.project, metrics)

    val event = usageTrackerRule.usages.single { it.studioEvent.kind == WIZARD_TEMPLATES_USAGE }.studioEvent
    val templateProject = event.templateUsage.templateProject
    assertThat(templateProject.usesLightbuild).isFalse()
    assertThat(templateProject.usesBuildGradleKts).isFalse()
  }

  @Test
  fun renderTemplateModelDelegatesTemplateMetricsToStrategy() {
    val strategy = createFakeStrategy("custom") { it.usesLightbuild = true }
    ExtensionTestUtil.maskExtensions(TemplateRendererStrategy.EP_NAME, listOf(strategy), projectRule.testRootDisposable)

    val moduleModel = createTestModuleModel(strategy)
    val renderTemplateModel = RenderTemplateModel.fromModuleModel(moduleModel)
    renderTemplateModel.newTemplate = createFakeActivityTemplate()

    moduleModel.renderer.init()
    moduleModel.multiTemplateRenderer.skipRender()
    renderTemplateModel.handleFinished()

    val event = usageTrackerRule.usages.single { it.studioEvent.kind == WIZARD_TEMPLATES_USAGE }.studioEvent
    val templateProject = event.templateUsage.templateProject
    assertThat(templateProject.usesLightbuild).isTrue()
    assertThat(templateProject.usesBuildGradleKts).isFalse()
  }

  @Test
  fun renderTemplateModelDoesNotReportLightbuildForDefaultStrategy() {
    val otherStrategy = createFakeStrategy("other")
    ExtensionTestUtil.maskExtensions(TemplateRendererStrategy.EP_NAME, listOf(otherStrategy), projectRule.testRootDisposable)

    val moduleModel = createTestModuleModel(otherStrategy)
    val renderTemplateModel = RenderTemplateModel.fromModuleModel(moduleModel)
    renderTemplateModel.newTemplate = createFakeActivityTemplate()

    moduleModel.renderer.init()
    moduleModel.multiTemplateRenderer.skipRender()
    renderTemplateModel.handleFinished()

    val event = usageTrackerRule.usages.single { it.studioEvent.kind == WIZARD_TEMPLATES_USAGE }.studioEvent
    val templateProject = event.templateUsage.templateProject
    assertThat(templateProject.usesLightbuild).isFalse()
    assertThat(templateProject.usesBuildGradleKts).isFalse()
  }

  @Test
  fun renderTemplateModelDelegatesTemplateMetricsForExistingProjectWhenTemplateNotApplicable() {
    val strategy = createFakeStrategy("custom", templateApplicable = false) { it.usesLightbuild = true }
    ExtensionTestUtil.maskExtensions(TemplateRendererStrategy.EP_NAME, listOf(strategy), projectRule.testRootDisposable)

    val projectModel = createExistingProjectModelData()
    val moduleRoot = File(tempFolder.newFolder(), "app").apply { mkdirs() }
    val moduleModel =
      NewAndroidModuleModel(
          projectModelData = projectModel,
          template = GradleAndroidModuleTemplate.createDefaultTemplateAt(moduleRoot),
          moduleParent = ":",
          formFactor = ObjectValueProperty(FormFactor.Mobile),
          category = ObjectValueProperty(Category.Activity),
          wizardContext = TemplateComponent.WizardUiContext.MENU_GALLERY,
          recommendedBuildSdk = AndroidVersion(AndroidApiLevel(35)),
        )
        .apply {
          moduleName.set("app")
          androidSdkInfo.value = AndroidVersionsInfo.VersionItem.fromStableVersion(35)
        }
    val renderTemplateModel = RenderTemplateModel.fromModuleModel(moduleModel)
    renderTemplateModel.newTemplate = createFakeActivityTemplate()

    moduleModel.renderer.init()
    moduleModel.multiTemplateRenderer.skipRender()
    renderTemplateModel.handleFinished()

    val event = usageTrackerRule.usages.single { it.studioEvent.kind == WIZARD_TEMPLATES_USAGE }.studioEvent
    val templateProject = event.templateUsage.templateProject
    assertThat(templateProject.usesLightbuild).isTrue()
    assertThat(templateProject.usesBuildGradleKts).isFalse()
  }

  @Test
  fun moduleModelNoActivityDelegatesTemplateMetricsToStrategy() {
    val strategy = createFakeStrategy("custom") { it.usesLightbuild = true }
    ExtensionTestUtil.maskExtensions(TemplateRendererStrategy.EP_NAME, listOf(strategy), projectRule.testRootDisposable)

    val moduleModel = createTestModuleModel(strategy)
    moduleModel.sendModuleMetrics.set(true)

    moduleModel.renderer.init()
    moduleModel.renderer.render()

    val event = usageTrackerRule.usages.single { it.studioEvent.kind == WIZARD_TEMPLATES_USAGE }.studioEvent
    val templateProject = event.templateUsage.templateProject
    assertThat(templateProject.usesLightbuild).isTrue()
    assertThat(templateProject.usesBuildGradleKts).isFalse()
  }

  @Test
  fun moduleModelNoActivityDelegatesTemplateMetricsForExistingProject() {
    val strategy = createFakeStrategy("custom") { it.usesLightbuild = true }
    ExtensionTestUtil.maskExtensions(TemplateRendererStrategy.EP_NAME, listOf(strategy), projectRule.testRootDisposable)

    val projectModel = createExistingProjectModelData()
    val moduleRoot = File(tempFolder.newFolder(), "app").apply { mkdirs() }
    val moduleModel =
      object :
          ModuleModel(
            name = "app",
            isLibrary = false,
            projectModelData = projectModel,
            _template = GradleAndroidModuleTemplate.createDefaultTemplateAt(moduleRoot),
            moduleParent = ":",
            wizardContext = TemplateComponent.WizardUiContext.NEW_MODULE,
          ) {
          override val loggingEvent = AndroidStudioEvent.TemplateRenderer.ANDROID_MODULE
          override val renderer =
            object : ModuleTemplateRenderer() {
              override val recipe: Recipe = {}
            }
        }
        .apply { androidSdkInfo.value = AndroidVersionsInfo.VersionItem.fromStableVersion(35) }

    moduleModel.renderer.init()
    moduleModel.renderer.render()

    val event = usageTrackerRule.usages.single { it.studioEvent.kind == WIZARD_TEMPLATES_USAGE }.studioEvent
    val templateProject = event.templateUsage.templateProject
    assertThat(templateProject.usesLightbuild).isTrue()
    assertThat(templateProject.usesBuildGradleKts).isFalse()
  }

  private fun createExistingProjectModelData(): ExistingProjectModelData {
    ProjectSystemService.getInstance(projectRule.project).replaceProjectSystemForTests(GradleProjectSystem(projectRule.project))
    return ExistingProjectModelData(
        projectRule.project,
        object : ProjectSyncInvoker {
          override fun syncProject(project: Project) {}
        },
      )
      .apply {
        packageName.set("com.example.app")
        dslLanguage.set(DslLanguage.KTS)
        language.value = Kotlin
        projectTemplateDataBuilder.apply {
          androidXSupport = true
          agpVersion = AgpVersions.newProject
          topOut = tempFolder.root
          language = Kotlin
          kotlinVersion = "2.1.0"
        }
      }
  }

  private fun createTestModuleModel(
    strategy: TemplateRendererStrategy<TemplateRendererStrategy.AdditionalUserSettings>
  ): NewAndroidModuleModel {
    val projectDir = tempFolder.newFolder()
    val moduleRoot = File(projectDir, "app").apply { mkdirs() }
    val multiTemplateRenderer = MultiTemplateRenderer { renderer ->
      object : Task.Modal(projectRule.project, "Test render", false) {
          override fun run(indicator: ProgressIndicator) {
            renderer(projectRule.project)
          }
        }
        .queue()
    }
    val projectModel = spy(NewProjectModel()).apply { doReturn(multiTemplateRenderer).whenever(this).multiTemplateRenderer }
    projectModel.project = projectRule.project
    projectModel.projectLocation.set(projectDir.absolutePath)
    projectModel.packageName.set("com.example.app")
    projectModel.language.value = Kotlin
    projectModel.dslLanguage.set(DslLanguage.KTS)
    projectModel.templateRendererStrategy.setNullableValue(strategy)
    projectModel.projectTemplateDataBuilder.apply {
      androidXSupport = true
      agpVersion = AgpVersions.newProject
      topOut = projectDir
      language = Kotlin
      kotlinVersion = "2.1.0"
    }

    return NewAndroidModuleModel(
        projectModelData = projectModel,
        template = GradleAndroidModuleTemplate.createDefaultTemplateAt(moduleRoot),
        moduleParent = ":",
        formFactor = ObjectValueProperty(FormFactor.Mobile),
        category = ObjectValueProperty(Category.Activity),
        wizardContext = TemplateComponent.WizardUiContext.NEW_PROJECT,
        recommendedBuildSdk = AndroidVersion(AndroidApiLevel(35)),
      )
      .apply {
        moduleName.set("app")
        androidSdkInfo.value = AndroidVersionsInfo.VersionItem.fromStableVersion(35)
      }
  }

  private fun createProjectTemplateData(dslLanguage: DslLanguage): ProjectTemplateData =
    ProjectTemplateData(
      true,
      AgpVersions.newProject,
      GradleVersion.version("8.11.1"),
      emptyList(),
      null,
      Kotlin,
      "2.1.0",
      tempFolder.root,
      "com.example.app",
      emptyMap(),
      null,
      true,
      true,
      dslLanguage = dslLanguage,
    )

  private fun createFakeStrategy(
    strategyId: String,
    templateApplicable: Boolean = true,
    configureMetrics: ((TemplatesUsage.TemplateProject.Builder) -> Unit)? = null,
  ): TemplateRendererStrategy<TemplateRendererStrategy.AdditionalUserSettings> =
    object : TemplateRendererStrategy<TemplateRendererStrategy.AdditionalUserSettings> {
      override val id: String = strategyId
      override val displayName: String = strategyId

      override fun createRecipeExecutor(
        context: RenderingContext,
        additionalUserSettings: TemplateRendererStrategy.AdditionalUserSettings,
      ): RecipeExecutor = mock<RecipeExecutor>()

      override fun createProject(projectName: String, projectBaseDirectory: File): Project = projectRule.project

      override fun initializeProject(project: Project) {}

      override fun syncProject(project: Project) {}

      override fun isProjectApplicable(project: Project): Boolean = true

      override fun isTemplateApplicable(template: Template): Boolean = templateApplicable

      override fun configureTemplateProjectMetrics(builder: TemplatesUsage.TemplateProject.Builder) {
        if (configureMetrics != null) {
          configureMetrics(builder)
        } else {
          super.configureTemplateProjectMetrics(builder)
        }
      }

      override fun createAdditionalUserSettings(): TemplateRendererStrategy.AdditionalUserSettings =
        object : TemplateRendererStrategy.AdditionalUserSettings {
          override val labeledComponents: List<Pair<JBLabel, JComponent>> = emptyList()

          override fun backgroundInitialize() {}
        }
    }

  private fun createFakeActivityTemplate(recipe: Recipe = {}): Template =
    object : Template {
      override val name = "Empty Activity"
      override val description = "Description"
      override val documentationUrl = null

      override fun thumb() = Thumb.NoThumb

      override val widgets = emptyList<Widget<*>>()
      override val recipe = recipe
      override val uiContexts = listOf(WizardUiContext.NewProject)
      override val minSdk = 24
      override val category = Category.Activity
      override val formFactor = FormFactor.Mobile
      override val constraints = emptyList<TemplateConstraint>()
      override val flags = emptyList<TemplateFlag>()
      override val useGenericInstrumentedTests = false
      override val useGenericLocalTests = false
    }
}
