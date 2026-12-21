/*
 * Copyright (C) 2017 The Android Open Source Project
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
package com.android.tools.idea.startup;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;

import com.android.tools.idea.flags.StudioFlags;
import com.android.tools.idea.gradle.actions.AndroidTemplateProjectStructureAction;
import com.android.tools.idea.gradle.project.sync.idea.AndroidExtraModelProviderConfiguratorKt;
import com.android.tools.idea.testing.AndroidGradleProjectRule;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.registry.RegistryManager;
import java.io.File;
import java.util.Collections;
import java.util.List;
import org.gradle.tooling.GradleConnector;
import org.gradle.tooling.model.BuildIdentifier;
import org.gradle.tooling.model.build.BuildEnvironment;
import org.gradle.tooling.model.build.GradleEnvironment;
import org.gradle.tooling.model.build.JavaEnvironment;
import org.gradle.util.GradleVersion;
import org.jetbrains.plugins.gradle.service.project.CommonGradleProjectResolverExtension;
import org.jetbrains.plugins.gradle.service.project.DefaultProjectResolverContext;
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverIndicator;
import org.jetbrains.plugins.gradle.settings.GradleExecutionSettings;
import org.jetbrains.plugins.gradle.util.GradleConstants;
import org.junit.Rule;
import org.junit.Test;

/**
 * Tests for {@link GradleSpecificInitializer}
 */
public class GradleSpecificInitializerTest {
  @Rule
  public AndroidGradleProjectRule projectRule = new AndroidGradleProjectRule();

  /**
   * Verify {@link AndroidTemplateProjectStructureAction} is used in Welcome dialog
   */
  @Test
  public void testAndroidTemplateProjectStructureActionInWelcomeDialog() {
    AnAction configureProjectStructureAction = ActionManager.getInstance().getAction("WelcomeScreen.Configure.ProjectStructure");
    assertThat(configureProjectStructureAction).isInstanceOf(AndroidTemplateProjectStructureAction.class);
  }

  @Test
  public void testRefreshProjectsActionIsHidden() {
    AnAction refreshProjectsAction = ActionManager.getInstance().getAction("ExternalSystem.RefreshAllProjects");
    assertThat(refreshProjectsAction).isInstanceOf(DumbAwareEmptyAction.class);
  }

  @Test
  public void testSelectProjectToImportActionIsHidden() {
    AnAction selectProjectToImportAction = ActionManager.getInstance().getAction("ExternalSystem.SelectProjectDataToImport");
    assertThat(selectProjectToImportAction).isInstanceOf(DumbAwareEmptyAction.class);
  }

  @Test
  public void testGroovyResourceActionsAreHidden() {
    AnAction rebuildResourcesAction = ActionManager.getInstance().getAction("Groovy.CheckResources.Rebuild");
    assertThat(rebuildResourcesAction).isInstanceOf(DumbAwareEmptyAction.class);

    AnAction buildResourcesAction = ActionManager.getInstance().getAction("Groovy.CheckResources.Make");
    assertThat(buildResourcesAction).isInstanceOf(DumbAwareEmptyAction.class);
  }

  @Test
  public void testJetBrainsVersionCatalogActivation() {
    assertThat(Registry.get(CommonGradleProjectResolverExtension.GRADLE_VERSION_CATALOGS_DYNAMIC_SUPPORT).asBoolean()).isTrue();
  }

  @Test
  public void testKotlinCompilerReferenceIndexFollowsStudioFlag() {
    RegistryManager registryManager = RegistryManager.getInstance();
    try {
      registryManager.get("kotlin.cri.bta.support.enabled").resetToDefault();
      assertThat(registryManager.get("kotlin.cri.bta.support.enabled").asBoolean()).isFalse();

      StudioFlags.KOTLIN_COMPILER_REFERENCE_INDEX_ENABLED.clearOverride();
      assertThat(StudioFlags.KOTLIN_COMPILER_REFERENCE_INDEX_ENABLED.get()).isFalse();
      GradleSpecificInitializer.initializeKotlinCompilerReferenceIndex();
      assertThat(registryManager.get("kotlin.cri.bta.support.enabled").asBoolean()).isFalse();

      StudioFlags.KOTLIN_COMPILER_REFERENCE_INDEX_ENABLED.override(true);
      GradleSpecificInitializer.initializeKotlinCompilerReferenceIndex();
      assertThat(registryManager.get("kotlin.cri.bta.support.enabled").asBoolean()).isTrue();

      StudioFlags.KOTLIN_COMPILER_REFERENCE_INDEX_ENABLED.override(false);
      GradleSpecificInitializer.initializeKotlinCompilerReferenceIndex();
      assertThat(registryManager.get("kotlin.cri.bta.support.enabled").asBoolean()).isFalse();
    }
    finally {
      StudioFlags.KOTLIN_COMPILER_REFERENCE_INDEX_ENABLED.clearOverride();
      registryManager.get("kotlin.cri.bta.support.enabled").resetToDefault();
      GradleSpecificInitializer.initializeKotlinCompilerReferenceIndex();
    }
  }

  @Test
  public void testResilientModelFetchRequiresPhasedSync() {
    RegistryManager registryManager = RegistryManager.getInstance();
    try {
      StudioFlags.PHASED_SYNC_ENABLED.override(false);
      StudioFlags.RESILIENT_MODEL_FETCH_ENABLED.override(true);
      GradleSpecificInitializer.initializePhasedSync();
      assertThat(registryManager.get("gradle.phased.sync.enabled").asBoolean()).isFalse();
      assertThat(registryManager.get("gradle.use.resilient.model.fetch").asBoolean()).isFalse();
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(GradleVersion.version("9.7"))).isFalse();

      // Even if the resilient Registry key is flipped directly, resilient sync stays off without gradle.phased.sync.enabled
      // because IntelliJ's GradleModelFetchActionRunner does not attach StreamedValueListener when streaming is disabled.
      registryManager.get("gradle.use.resilient.model.fetch").setValue(true);
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(GradleVersion.version("9.7"))).isFalse();

      StudioFlags.PHASED_SYNC_ENABLED.override(true);
      registryManager.get("gradle.use.resilient.model.fetch.unstable").setValue(true);
      GradleSpecificInitializer.initializePhasedSync();
      assertThat(registryManager.get("gradle.phased.sync.enabled").asBoolean()).isTrue();
      assertThat(registryManager.get("gradle.use.resilient.model.fetch").asBoolean()).isTrue();
      assertThat(registryManager.get("gradle.use.resilient.model.fetch.unstable").asBoolean()).isFalse();
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled((GradleVersion) null)).isFalse();
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(GradleVersion.version("9.7"))).isTrue();
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(GradleVersion.version("9.6"))).isFalse();

      // Registry is the single source of truth once populated: toggling Registry directly takes effect immediately.
      registryManager.get("gradle.use.resilient.model.fetch").setValue(false);
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(GradleVersion.version("9.7"))).isFalse();

      StudioFlags.RESILIENT_MODEL_FETCH_ENABLED.override(false);
      registryManager.get("gradle.use.resilient.model.fetch.unstable").setValue(true);
      GradleSpecificInitializer.initializePhasedSync();
      assertThat(registryManager.get("gradle.phased.sync.enabled").asBoolean()).isTrue();
      assertThat(registryManager.get("gradle.use.resilient.model.fetch").asBoolean()).isFalse();
      assertThat(registryManager.get("gradle.use.resilient.model.fetch.unstable").asBoolean()).isFalse();
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(GradleVersion.version("9.7"))).isFalse();

      // Enabling via Registry directly (e.g., manual toggle or IntelliJ IDEA without StudioFlags) still enables resilient sync,
      // including when both stable (9.7+) and unstable (9.3+) Registry keys are enabled simultaneously.
      registryManager.get("gradle.use.resilient.model.fetch.unstable").setValue(true);
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(GradleVersion.version("9.3"))).isTrue();
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(GradleVersion.version("9.2"))).isFalse();
      registryManager.get("gradle.use.resilient.model.fetch").setValue(true);
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(GradleVersion.version("9.3"))).isTrue();
    }
    finally {
      registryManager.get("gradle.use.resilient.model.fetch.unstable").resetToDefault();
      StudioFlags.RESILIENT_MODEL_FETCH_ENABLED.clearOverride();
      StudioFlags.PHASED_SYNC_ENABLED.clearOverride();
      GradleSpecificInitializer.initializePhasedSync();
    }
  }

  /**
   * Verifies the IntelliJ platform assumption that streaming model fetching (needed for resilient sync's
   * {@code StreamedValueListener}) is gated on {@code gradle.phased.sync.enabled}. If IntelliJ later
   * decouples streaming from phased sync, this test will fail so we can re-evaluate dropping the phased-sync
   * gate in {@link GradleSpecificInitializer} and {@code isResilientSyncEnabled}.
   */
  @Test
  public void testStreamingModelFetchingCoupledToPhasedSync() {
    RegistryManager registryManager = RegistryManager.getInstance();
    try {
      registryManager.get("gradle.phased.sync.enabled").setValue(false);
      registryManager.get("gradle.use.resilient.model.fetch").setValue(true);
      DefaultProjectResolverContext phasedOffContext = createResolverContext("9.7");
      assertWithMessage(
        "IntelliJ decoupled DefaultProjectResolverContext.isStreamingModelFetchingEnabled() from gradle.phased.sync.enabled; " +
        "re-evaluate removing the phased-sync gate from GradleSpecificInitializer and isResilientSyncEnabled()"
      ).that(phasedOffContext.isStreamingModelFetchingEnabled()).isFalse();
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(phasedOffContext)).isFalse();

      registryManager.get("gradle.phased.sync.enabled").setValue(true);
      DefaultProjectResolverContext phasedOnContext = createResolverContext("9.7");
      assertThat(phasedOnContext.isStreamingModelFetchingEnabled()).isTrue();
      assertThat(AndroidExtraModelProviderConfiguratorKt.isResilientSyncEnabled(phasedOnContext)).isTrue();
    }
    finally {
      registryManager.get("gradle.phased.sync.enabled").resetToDefault();
      registryManager.get("gradle.use.resilient.model.fetch").resetToDefault();
      GradleSpecificInitializer.initializePhasedSync();
    }
  }

  private DefaultProjectResolverContext createResolverContext(String gradleVersion) {
    String projectPath = projectRule.getProject().getBasePath();
    assertThat(projectPath).isNotNull();
    ExternalSystemTaskId taskId = ExternalSystemTaskId.create(
      GradleConstants.SYSTEM_ID,
      ExternalSystemTaskType.RESOLVE_PROJECT,
      projectRule.getProject()
    );
    GradleProjectResolverIndicator indicator =
      new GradleProjectResolverIndicator(new EmptyProgressIndicator(), GradleConnector.newCancellationTokenSource());
    DefaultProjectResolverContext context = new DefaultProjectResolverContext(
      projectPath,
      taskId,
      projectPath,
      new GradleExecutionSettings(),
      ExternalSystemTaskNotificationListener.NULL_OBJECT,
      null,
      indicator,
      false
    );
    File rootDir = new File(projectPath);
    context.setBuildEnvironment(new BuildEnvironment() {
      @Override
      public BuildIdentifier getBuildIdentifier() {
        return () -> rootDir;
      }

      @Override
      public GradleEnvironment getGradle() {
        return new GradleEnvironment() {
          @Override
          public File getGradleUserHome() {
            return rootDir;
          }

          @Override
          public String getGradleVersion() {
            return gradleVersion;
          }
        };
      }

      @Override
      public JavaEnvironment getJava() {
        return new JavaEnvironment() {
          @Override
          public File getJavaHome() {
            return new File(System.getProperty("java.home"));
          }

          @Override
          public List<String> getJvmArguments() {
            return Collections.emptyList();
          }
        };
      }

      @Override
      public String getVersionInfo() {
        return gradleVersion;
      }
    });
    return context;
  }
}
