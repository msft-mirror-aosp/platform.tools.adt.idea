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
package com.android.tools.idea.run

import com.android.tools.idea.gradle.model.IdeAndroidProjectType
import com.android.tools.idea.gradle.model.impl.IdeSigningConfigImpl
import com.android.tools.idea.testing.AndroidModuleModelBuilder
import com.android.tools.idea.testing.AndroidProjectBuilder
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.EdtAndroidProjectRule
import com.android.tools.idea.testing.JavaModuleModelBuilder
import com.android.tools.idea.testing.buildAndroidProjectStub
import com.android.tools.idea.testing.buildAndroidTestArtifactStub
import com.android.tools.idea.testing.buildMainArtifactStub
import com.android.tools.idea.testing.gradleModule
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.RunsInEdt
import java.io.File
import org.jetbrains.android.facet.AndroidFacet
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
@RunsInEdt
class GradleApkProviderValidateTest {

  @get:Rule val projectRule: EdtAndroidProjectRule = AndroidProjectRule.withAndroidModels().onEdt()

  @After
  fun tearDown() {
    UnsignedApkQuickFix.unsignedApkQuickFix = null
  }

  @Test
  fun `no errors when selected variant has complete signing config`() {
    setupAppProject(
      selectedVariant = "release",
      isMainSigned = true,
      mainSigningConfigName = "release",
      signingConfigs = listOf(signingConfig("release", isSigningReady = true)),
    )

    assertThat(validate()).isEmpty()
  }

  @Test
  fun `fatal error with quick fix when selected variant has no signing config`() {
    setupAppProject(
      selectedVariant = "release",
      isMainSigned = false,
      mainSigningConfigName = null,
      signingConfigs = listOf(signingConfig("debug", isSigningReady = true)),
    )

    val errors = validate()
    assertThat(errors).hasSize(1)
    assertThat(errors.single().isFatal).isTrue()
    assertThat(errors.single().message)
      .isEqualTo(
        "The apk for your currently selected variant cannot be signed. " +
          "Please specify a signing configuration for this variant (release)."
      )
    assertThat(errors.single().quickfix).isInstanceOf(UnsignedApkQuickFix::class.java)
  }

  @Test
  fun `fatal error without quick fix when selected variant signing config is incomplete`() {
    setupAppProject(
      selectedVariant = "release",
      isMainSigned = true,
      mainSigningConfigName = "release",
      signingConfigs =
        listOf(
          signingConfig("debug", isSigningReady = true),
          signingConfig("release", isSigningReady = false),
        ),
    )

    val errors = validate()
    assertThat(errors).hasSize(1)
    assertThat(errors.single().isFatal).isTrue()
    assertThat(errors.single().message)
      .isEqualTo(
        "The apk for your currently selected variant cannot be signed. " +
          "Signing configuration \"release\" for this variant (release) is incomplete."
      )
    assertThat(errors.single().quickfix).isNull()
  }

  @Test
  fun `no errors when variant is signed via lazy provider without named DSL signing config`() {
    setupAppProject(
      selectedVariant = "release",
      isMainSigned = true,
      mainSigningConfigName = null,
      signingConfigs = listOf(signingConfig("release", isSigningReady = false)),
    )

    assertThat(validate()).isEmpty()
  }

  @Test
  fun `no signing error when deploying APK from bundle even if signing config is incomplete`() {
    setupAppProject(
      selectedVariant = "release",
      isMainSigned = true,
      mainSigningConfigName = "release",
      signingConfigs = listOf(signingConfig("release", isSigningReady = false)),
    )

    assertThat(validate(alwaysDeployApkFromBundle = true)).isEmpty()
  }

  @Test
  fun `validates androidTest artifact signing config when isTest is true`() {
    projectRule.setupProjectFrom(
      JavaModuleModelBuilder.rootModuleBuilder,
      AndroidModuleModelBuilder(
        ":lib",
        "debug",
        AndroidProjectBuilder(
          projectType = { IdeAndroidProjectType.PROJECT_TYPE_LIBRARY },
          mainArtifactStub = { variant ->
            buildMainArtifactStub(variant).copy(signingConfigName = null, isSigned = false)
          },
          deviceTestArtifactsStub = { variant, applicationId ->
            listOf(buildAndroidTestArtifactStub(variant, applicationId).copy(signingConfigName = "customTestSigning", isSigned = true))
          },
          androidProject = {
            buildAndroidProjectStub().copy(signingConfigs = listOf(signingConfig("customTestSigning", isSigningReady = false)))
          },
        ),
      ),
    )

    val facet = AndroidFacet.getInstance(projectRule.project.gradleModule(":lib")!!)!!
    val errors = GradleApkProvider.doValidate(facet, /* isTest= */ true, false, null)
    assertThat(errors).hasSize(1)
    assertThat(errors.single().isFatal).isTrue()
    assertThat(errors.single().message)
      .isEqualTo(
        "The apk for your currently selected variant cannot be signed. " +
          "Signing configuration \"customTestSigning\" for this variant (debug) is incomplete."
      )
    assertThat(errors.single().quickfix).isNull()
  }

  @Test
  fun `validates mainArtifact incomplete signing config when isTest is true for app module`() {
    setupAppProject(
      selectedVariant = "release",
      isMainSigned = true,
      mainSigningConfigName = "release",
      isAndroidTestSigned = true,
      androidTestSigningConfigName = "debug",
      signingConfigs =
        listOf(
          signingConfig("debug", isSigningReady = true),
          signingConfig("release", isSigningReady = false),
        ),
    )

    val errors = validate(isTest = true)
    assertThat(errors).hasSize(1)
    assertThat(errors.single().isFatal).isTrue()
    assertThat(errors.single().message)
      .isEqualTo(
        "The apk for your currently selected variant cannot be signed. " +
          "Signing configuration \"release\" for this variant (release) is incomplete."
      )
    assertThat(errors.single().quickfix).isNull()
  }

  @Test
  fun `validates mainArtifact missing signing config when isTest is true for app module`() {
    setupAppProject(
      selectedVariant = "release",
      isMainSigned = false,
      mainSigningConfigName = null,
      isAndroidTestSigned = true,
      androidTestSigningConfigName = "debug",
      signingConfigs = listOf(signingConfig("debug", isSigningReady = true)),
    )

    val errors = validate(isTest = true)
    assertThat(errors).hasSize(1)
    assertThat(errors.single().isFatal).isTrue()
    assertThat(errors.single().message)
      .isEqualTo(
        "The apk for your currently selected variant cannot be signed. " +
          "Please specify a signing configuration for this variant (release)."
      )
    assertThat(errors.single().quickfix).isInstanceOf(UnsignedApkQuickFix::class.java)
  }

  @Test
  fun `no errors when isTest is true for app module and both artifacts have complete signing configs`() {
    setupAppProject(
      selectedVariant = "debug",
      isMainSigned = true,
      mainSigningConfigName = "debug",
      isAndroidTestSigned = true,
      androidTestSigningConfigName = "debug",
      signingConfigs = listOf(signingConfig("debug", isSigningReady = true)),
    )

    assertThat(validate(isTest = true)).isEmpty()
  }

  private fun setupAppProject(
    selectedVariant: String,
    isMainSigned: Boolean,
    mainSigningConfigName: String?,
    signingConfigs: List<IdeSigningConfigImpl>,
    isAndroidTestSigned: Boolean? = null,
    androidTestSigningConfigName: String? = null,
  ) {
    projectRule.setupProjectFrom(
      JavaModuleModelBuilder.rootModuleBuilder,
      AndroidModuleModelBuilder(
        ":app",
        selectedVariant,
        AndroidProjectBuilder(
          mainArtifactStub = { variant ->
            buildMainArtifactStub(variant).copy(signingConfigName = mainSigningConfigName, isSigned = isMainSigned)
          },
          deviceTestArtifactsStub = { variant, applicationId ->
            if (isAndroidTestSigned != null) {
              listOf(
                buildAndroidTestArtifactStub(variant, applicationId)
                  .copy(signingConfigName = androidTestSigningConfigName, isSigned = isAndroidTestSigned)
              )
            } else {
              listOf(buildAndroidTestArtifactStub(variant, applicationId))
            }
          },
          androidProject = { buildAndroidProjectStub().copy(signingConfigs = signingConfigs) },
        ),
      ),
    )
  }

  private fun validate(
    isTest: Boolean = false,
    alwaysDeployApkFromBundle: Boolean = false,
  ): List<ValidationError> {
    val facet = AndroidFacet.getInstance(projectRule.project.gradleModule(":app")!!)!!
    return GradleApkProvider.doValidate(facet, isTest, alwaysDeployApkFromBundle, null)
  }

  private fun signingConfig(name: String, isSigningReady: Boolean) =
    IdeSigningConfigImpl(
      name = name,
      storeFile = File("/tmp/debug.keystore").takeIf { isSigningReady },
      storePassword = null,
      keyAlias = "debug".takeIf { isSigningReady },
      isSigningReady = isSigningReady,
    )
}
