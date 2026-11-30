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
package com.android.tools.idea.findings.model

import com.google.common.truth.Truth.assertThat
import com.google.play.androidpublisher.v3.AppOptimizationBadBehaviorFindingData
import com.google.play.androidpublisher.v3.AppOptimizationWeakFindingData
import com.google.play.androidpublisher.v3.DrmAppCompatFindingData
import com.google.play.androidpublisher.v3.EdgeToEdgeCompatFindingData
import com.google.play.androidpublisher.v3.Finding as ProtoFinding
import com.google.play.androidpublisher.v3.FindingData as ProtoFindingData
import com.google.play.androidpublisher.v3.LabCrashNoTelemetryFindingData
import com.google.play.androidpublisher.v3.LabCrashSixteenKbFindingData
import com.google.play.androidpublisher.v3.VitalsAnomalyFindingData
import com.google.play.androidpublisher.v3.VitalsBadBehaviorFindingData
import com.google.play.androidpublisher.v3.VitalsDeviceBadBehaviorFindingData
import org.junit.Test

class FindingMapperTest {

  @Test
  fun testDrmAppCompatDisplayNameAndDescription() {
    val protoData =
      ProtoFindingData.newBuilder()
        .setDrmAppCompat(
          DrmAppCompatFindingData.newBuilder()
            .setDrmPackageName("com.bad.sdk")
            .setDrmDisplayName("Bad SDK Provider")
            .setDrmVersion("1.0.0")
            .setRecommendedDrmVersion("1.1.0")
            .setLearnMoreUrl("https://example.com/learn-more")
        )
        .build()
    val finding =
      AppFinding(
        name = "applications/com.example.app/findings/1",
        category = ProtoFinding.Type.DRM_APP_COMPAT.toFindingCategory(),
        severity = FindingSeverity.WARNING,
        displayName = getFindingDisplayName(ProtoFinding.Type.DRM_APP_COMPAT, protoData),
        description = getFindingDescription(ProtoFinding.Type.DRM_APP_COMPAT, protoData) ?: "",
      )

    assertThat(finding.category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(finding.displayName).isEqualTo("Bad version of your app protection service")
    assertThat(finding.description)
      .isEqualTo(
        "Version 1.0.0 of the com.bad.sdk app protection service has compatibility issues that are known to cause your app to crash or become non-responsive (ANR). Protect your app with version 1.1.0 or later, or get in touch with your app protection service provider, Bad SDK Provider."
      )
  }

  @Test
  fun testEdgeToEdgeDisplayNameAndDescription() {
    val customData =
      ProtoFindingData.newBuilder()
        .setEdgeToEdgeCompat(EdgeToEdgeCompatFindingData.newBuilder().setReviewMessage("Custom review note"))
        .build()
    val customFinding =
      AppFinding(
        name = "applications/com.example.app/findings/2",
        category = ProtoFinding.Type.EDGE_TO_EDGE_COMPAT.toFindingCategory(),
        severity = FindingSeverity.WARNING,
        displayName = getFindingDisplayName(ProtoFinding.Type.EDGE_TO_EDGE_COMPAT, customData),
        description = getFindingDescription(ProtoFinding.Type.EDGE_TO_EDGE_COMPAT, customData) ?: "",
      )
    assertThat(customFinding.category).isEqualTo(FindingCategory.USER_EXPERIENCE)
    assertThat(customFinding.displayName).isEqualTo("Edge-to-edge display not supported")
    assertThat(customFinding.description).isEqualTo("Custom review note")

    assertThat(getFindingDescription(ProtoFinding.Type.EDGE_TO_EDGE_COMPAT))
      .isEqualTo(
        "Your app does not support edge-to-edge display properly. Update your app to target Android 15 (API level 35) or higher and configure window insets to draw content edge-to-edge."
      )
  }

  @Test
  fun testVitalsAndSdkCrashAnnotationDescription() {
    val vitalsBadBehaviorData =
      ProtoFindingData.newBuilder()
        .setVitalsBadBehavior(
          VitalsBadBehaviorFindingData.newBuilder().setMetric("userPerceivedCrashRate").setMetricValue(0.025).setThreshold(0.0109)
        )
        .build()
    val vitalsFinding =
      AppFinding(
        name = "applications/com.example.app/findings/4",
        category = ProtoFinding.Type.VITALS_BAD_BEHAVIOR.toFindingCategory(),
        severity = FindingSeverity.SEVERE,
        displayName = getFindingDisplayName(ProtoFinding.Type.VITALS_BAD_BEHAVIOR, vitalsBadBehaviorData),
        description = getFindingDescription(ProtoFinding.Type.VITALS_BAD_BEHAVIOR, vitalsBadBehaviorData) ?: "",
      )
    assertThat(vitalsFinding.category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(vitalsFinding.displayName).isEqualTo("Vitals bad behavior threshold exceeded: User-perceived crash rate")
    assertThat(vitalsFinding.description)
      .isEqualTo(
        "The metric User-perceived crash rate exceeded the bad behavior threshold of 1.09% (actual: 2.50%). This negatively impacts discovery and user ratings on Google Play."
      )

    val vitalsAnomalyData =
      ProtoFindingData.newBuilder()
        .setVitalsAnomaly(VitalsAnomalyFindingData.newBuilder().setMetric("userPerceivedAnrRate").setMetricValue(0.042))
        .build()
    assertThat(getFindingDisplayName(ProtoFinding.Type.VITALS_ANOMALY, vitalsAnomalyData))
      .isEqualTo("Vitals anomaly detected: User-perceived ANR rate")

    val vitalsDeviceData =
      ProtoFindingData.newBuilder()
        .setVitalsDeviceBadBehavior(
          VitalsDeviceBadBehaviorFindingData.newBuilder().setMetric("otherVitalsMetric").setThreshold(0.08).setAffectedDeviceModelCount(3)
        )
        .build()
    assertThat(getFindingDisplayName(ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR, vitalsDeviceData))
      .isEqualTo("Per-device vitals bad behavior: otherVitalsMetric")

    val sdkAnnotationFinding =
      AppFinding(
        name = "applications/com.example.app/findings/5",
        category = ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION.toFindingCategory(),
        severity = FindingSeverity.INFO,
        displayName = getFindingDisplayName(ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION),
        description = getFindingDescription(ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION) ?: "",
      )
    assertThat(sdkAnnotationFinding.category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(sdkAnnotationFinding.displayName).isEqualTo("Some crashes or ANRs have a note from an SDK provider")
    assertThat(sdkAnnotationFinding.description)
      .isEqualTo(
        "User-perceived crashes or ANRs are occurring in a production version of your app. One of your SDK providers has additional information about this issue to help you fix it."
      )
  }

  @Test
  fun testAppOptimizationDisplayNameAndDescription() {
    assertThat(ProtoFinding.Type.APP_OPTIMIZATION_NOT_ENABLED.toFindingCategory()).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(getFindingDisplayName(ProtoFinding.Type.APP_OPTIMIZATION_NOT_ENABLED)).isEqualTo("App optimization not enabled")
    assertThat(getFindingDescription(ProtoFinding.Type.APP_OPTIMIZATION_NOT_ENABLED)).contains("Enabling an optimization tool, such as R8")

    val weakData =
      ProtoFindingData.newBuilder()
        .setAppOptimizationWeak(
          AppOptimizationWeakFindingData.newBuilder()
            .setCompatibilityMode(true)
            .setOptimizationIssue(AppOptimizationWeakFindingData.OptimizationFeatureIssue.newBuilder().setLowScorePercent(40))
            .setObfuscationIssue(AppOptimizationWeakFindingData.OptimizationFeatureIssue.newBuilder().setNotEnabled(true))
            .setShrinkingIssue(AppOptimizationWeakFindingData.OptimizationFeatureIssue.newBuilder().setNotEnabled(true))
            .setResourceShrinkingIssue(
              AppOptimizationWeakFindingData.ResourceShrinkingIssue.newBuilder().setOptimizedShrinkingNotEnabled(true)
            )
            .setAgpUpgradeRecommended(true)
        )
        .build()
    assertThat(ProtoFinding.Type.APP_OPTIMIZATION_WEAK.toFindingCategory()).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(getFindingDisplayName(ProtoFinding.Type.APP_OPTIMIZATION_WEAK, weakData)).isEqualTo("Weak app optimization")
    assertThat(getFindingDescription(ProtoFinding.Type.APP_OPTIMIZATION_WEAK, weakData))
      .isEqualTo(
        "Your app's optimization configuration could be improved: R8 is running in compatibility mode; " +
          "code optimization score is low (40%); code obfuscation is not enabled; code shrinking is not enabled; " +
          "optimized resource shrinking is not enabled; Android Gradle plugin upgrade is recommended."
      )
    assertThat(getFindingDescription(ProtoFinding.Type.APP_OPTIMIZATION_WEAK))
      .isEqualTo("Your app's optimization configuration (such as R8) could be causing higher memory usage and lower performance.")

    val singleBadBehaviorData =
      ProtoFindingData.newBuilder()
        .setAppOptimizationBadBehavior(AppOptimizationBadBehaviorFindingData.newBuilder().setObfuscationScorePercent(0))
        .build()
    assertThat(ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR.toFindingCategory()).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(getFindingDisplayName(ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR, singleBadBehaviorData))
      .isEqualTo("DEX code optimization below threshold")
    assertThat(getFindingDescription(ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR, singleBadBehaviorData))
      .isEqualTo(
        "Your app's code obfuscation score (0%) is below the 25% bad behavior threshold. " +
          "Scores under 25% may impact visibility and publishing capabilities on Google Play."
      )

    val twoBadBehaviorData =
      ProtoFindingData.newBuilder()
        .setAppOptimizationBadBehavior(
          AppOptimizationBadBehaviorFindingData.newBuilder().setOptimizationScorePercent(12).setObfuscationScorePercent(15)
        )
        .build()
    assertThat(getFindingDescription(ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR, twoBadBehaviorData))
      .isEqualTo(
        "Your app's code optimization (12%) and code obfuscation (15%) scores are below the 25% bad behavior threshold. " +
          "Scores under 25% may impact visibility and publishing capabilities on Google Play."
      )

    val threeBadBehaviorData =
      ProtoFindingData.newBuilder()
        .setAppOptimizationBadBehavior(
          AppOptimizationBadBehaviorFindingData.newBuilder()
            .setOptimizationScorePercent(12)
            .setObfuscationScorePercent(15)
            .setShrinkingScorePercent(20)
        )
        .build()
    assertThat(getFindingDescription(ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR, threeBadBehaviorData))
      .isEqualTo(
        "Your app's code optimization (12%), code obfuscation (15%), and code shrinking (20%) scores are below the 25% bad behavior threshold. " +
          "Scores under 25% may impact visibility and publishing capabilities on Google Play."
      )
    assertThat(getFindingDescription(ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR))
      .isEqualTo(
        "Your app's code optimization, obfuscation, or shrinking score is below the 25% bad behavior threshold. " +
          "Scores under 25% may impact visibility and publishing capabilities on Google Play."
      )
  }

  @Test
  fun testLabCrashDisplayNameAndDescription() {
    val noTelemetryData =
      ProtoFindingData.newBuilder()
        .setLabCrashNoTelemetry(LabCrashNoTelemetryFindingData.newBuilder().setErrorMessage("java.lang.NullPointerException: crash in lab"))
        .build()
    val noTelemetryFinding =
      AppFinding(
        name = "applications/com.example.app/findings/8",
        category = ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY.toFindingCategory(),
        severity = FindingSeverity.SEVERE,
        displayName = getFindingDisplayName(ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY, noTelemetryData),
        description = getFindingDescription(ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY, noTelemetryData) ?: "",
      )
    assertThat(noTelemetryFinding.category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(noTelemetryFinding.displayName).isEqualTo("Lab crash detected")
    assertThat(noTelemetryFinding.description)
      .isEqualTo("Lab tests identified a crash without telemetry: java.lang.NullPointerException: crash in lab.")

    val sixteenKbData =
      ProtoFindingData.newBuilder()
        .setLabCrashSixteenKb(LabCrashSixteenKbFindingData.newBuilder().setErrorMessage("dlopen failed: alignment error"))
        .build()
    val sixteenKbFinding =
      AppFinding(
        name = "applications/com.example.app/findings/9",
        category = ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB.toFindingCategory(),
        severity = FindingSeverity.BLOCKING,
        displayName = getFindingDisplayName(ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB, sixteenKbData),
        description = getFindingDescription(ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB, sixteenKbData) ?: "",
      )
    assertThat(sixteenKbFinding.category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(sixteenKbFinding.displayName).isEqualTo("16 KB page-size compatibility crash")
    assertThat(sixteenKbFinding.description)
      .isEqualTo(
        "Lab test failed on 16 KB page size device: dlopen failed: alignment error. Recompile native libraries with 16 KB alignment support."
      )
  }
}
