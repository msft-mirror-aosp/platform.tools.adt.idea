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
import com.google.common.truth.Truth.assertWithMessage
import com.google.play.developer.findings.v2main.AppOptimizationBadBehaviorFindingData
import com.google.play.developer.findings.v2main.AppOptimizationWeakFindingData
import com.google.play.developer.findings.v2main.DrmAppCompatFindingData
import com.google.play.developer.findings.v2main.EdgeToEdgeCompatFindingData
import com.google.play.developer.findings.v2main.Finding as ProtoFinding
import com.google.play.developer.findings.v2main.FindingData as ProtoFindingData
import com.google.play.developer.findings.v2main.LabCrashNoTelemetryFindingData
import com.google.play.developer.findings.v2main.LabCrashSixteenKbFindingData
import com.google.play.developer.findings.v2main.LargeScreensContinuityFindingData
import com.google.play.developer.findings.v2main.LargeScreensContinuityFindingData.StateLossType
import com.google.play.developer.findings.v2main.LargeScreensLayoutFindingData
import com.google.play.developer.findings.v2main.LargeScreensLayoutFindingData.LayoutIssueType
import com.google.play.developer.findings.v2main.VitalsAnomalyFindingData
import com.google.play.developer.findings.v2main.VitalsBadBehaviorFindingData
import com.google.play.developer.findings.v2main.VitalsDeviceBadBehaviorFindingData
import com.google.protobuf.Timestamp
import com.google.type.Date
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

    val minimalDrmData =
      ProtoFindingData.newBuilder()
        .setDrmAppCompat(
          DrmAppCompatFindingData.newBuilder().setDrmPackageName("com.bad.sdk").setDrmDisplayName("Bad SDK Provider").setDrmVersion("1.0.0")
        )
        .build()
    assertThat(getFindingDescription(ProtoFinding.Type.DRM_APP_COMPAT, minimalDrmData))
      .isEqualTo(
        "Version 1.0.0 of the com.bad.sdk app protection service has compatibility issues that are known to cause your app to crash or become non-responsive (ANR). Get in touch with your app protection service provider, Bad SDK Provider, to resolve this issue."
      )
    assertThat(getFindingDescription(ProtoFinding.Type.DRM_APP_COMPAT))
      .isEqualTo("Your app uses a version of an app protection service with known compatibility issues that may cause crashes or ANRs.")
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
    assertThat(vitalsFinding.displayName).isEqualTo("User-perceived crash rate exceeds threshold")
    assertThat(vitalsFinding.description)
      .isEqualTo(
        "Your app's user-perceived crash rate exceeded the bad behavior threshold of 1.09% (actual: 2.50%). This negatively impacts discovery and user ratings on Google Play."
      )
    assertThat(getFindingDisplayName(ProtoFinding.Type.VITALS_BAD_BEHAVIOR)).isEqualTo("Vitals metric exceeds threshold")

    val badBehaviorWithoutValue =
      ProtoFindingData.newBuilder()
        .setVitalsBadBehavior(VitalsBadBehaviorFindingData.newBuilder().setMetric("userPerceivedAnrRate").setThreshold(0.0047))
        .build()
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_BAD_BEHAVIOR, badBehaviorWithoutValue))
      .isEqualTo(
        "Your app's user-perceived ANR rate exceeded the bad behavior threshold of 0.47%. This negatively impacts discovery and user ratings on Google Play."
      )

    val badBehaviorBlankMetric =
      ProtoFindingData.newBuilder().setVitalsBadBehavior(VitalsBadBehaviorFindingData.newBuilder().setThreshold(0.0109)).build()
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_BAD_BEHAVIOR, badBehaviorBlankMetric))
      .isEqualTo(
        "Your app's vitals exceeded the bad behavior threshold of 1.09%. This negatively impacts discovery and user ratings on Google Play."
      )

    val vitalsAnomalyData =
      ProtoFindingData.newBuilder()
        .setVitalsAnomaly(
          VitalsAnomalyFindingData.newBuilder()
            .setMetric("userPerceivedAnrRate")
            .setMetricValue(0.042)
            .setDailyDate(Date.newBuilder().setYear(2026).setMonth(11).setDay(30))
        )
        .build()
    assertThat(getFindingDisplayName(ProtoFinding.Type.VITALS_ANOMALY, vitalsAnomalyData)).isEqualTo("Spike in user-perceived ANR rate")
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_ANOMALY, vitalsAnomalyData))
      .isEqualTo(
        "An anomalous spike in user-perceived ANR rate (4.20%) was detected on Nov 30, 2026. Investigate recent releases or configuration changes affecting user experience."
      )

    val hourlyAnomalyData =
      ProtoFindingData.newBuilder()
        .setVitalsAnomaly(
          VitalsAnomalyFindingData.newBuilder()
            .setMetric("userPerceivedCrashRate")
            .setHourlyTime(Timestamp.newBuilder().setSeconds(1700000000L))
        )
        .build()
    assertThat(getFindingDisplayName(ProtoFinding.Type.VITALS_ANOMALY, hourlyAnomalyData)).isEqualTo("Spike in user-perceived crash rate")
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_ANOMALY, hourlyAnomalyData))
      .isEqualTo(
        "An anomalous spike in user-perceived crash rate was detected on Nov 14, 2023 at 22:13 UTC. Investigate recent releases or configuration changes affecting user experience."
      )

    val invalidTimeAnomalyData =
      ProtoFindingData.newBuilder()
        .setVitalsAnomaly(VitalsAnomalyFindingData.newBuilder().setMetric("LMKRate").setDailyDate(Date.getDefaultInstance()))
        .build()
    assertThat(getFindingDisplayName(ProtoFinding.Type.VITALS_ANOMALY, invalidTimeAnomalyData)).isEqualTo("Spike in LMKRate")
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_ANOMALY, invalidTimeAnomalyData))
      .isEqualTo(
        "An anomalous spike in LMKRate was detected. Investigate recent releases or configuration changes affecting user experience."
      )

    val outOfRangeHourlyAnomaly =
      ProtoFindingData.newBuilder()
        .setVitalsAnomaly(VitalsAnomalyFindingData.newBuilder().setHourlyTime(Timestamp.newBuilder().setSeconds(Long.MAX_VALUE)))
        .build()
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_ANOMALY, outOfRangeHourlyAnomaly))
      .isEqualTo("An anomalous vitals spike was detected. Investigate recent releases or configuration changes affecting user experience.")
    assertThat(getFindingDisplayName(ProtoFinding.Type.VITALS_ANOMALY)).isEqualTo("Unexpected vitals spike")
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_ANOMALY))
      .isEqualTo("An anomalous vitals spike was detected. Investigate recent releases or configuration changes affecting user experience.")

    val vitalsDeviceData =
      ProtoFindingData.newBuilder()
        .setVitalsDeviceBadBehavior(
          VitalsDeviceBadBehaviorFindingData.newBuilder()
            .setMetric("otherVitalsMetric")
            .setThreshold(0.08)
            .setAffectedDeviceModelCount(3)
            .setAffectedInstallsRatio(0.05)
        )
        .build()
    assertThat(getFindingDisplayName(ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR, vitalsDeviceData))
      .isEqualTo("OtherVitalsMetric exceeds threshold on some devices")
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR, vitalsDeviceData))
      .isEqualTo(
        "3 device models exceed the bad behavior threshold of 8.00% for otherVitalsMetric, affecting 5.00% of installs. Consider testing on affected device configurations."
      )

    val singleDeviceEmergingData =
      ProtoFindingData.newBuilder()
        .setVitalsDeviceBadBehavior(
          VitalsDeviceBadBehaviorFindingData.newBuilder()
            .setMetric("userPerceivedCrashRate")
            .setThreshold(0.08)
            .setAffectedDeviceModelCount(1)
            .setBadBehaviorType(VitalsDeviceBadBehaviorFindingData.Type.EMERGING_BAD_BEHAVIOR)
        )
        .build()
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR, singleDeviceEmergingData))
      .isEqualTo(
        "1 device model exceeds the emerging bad behavior threshold of 8.00% for user-perceived crash rate. Consider testing on affected device configurations."
      )
    assertThat(getFindingDisplayName(ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR))
      .isEqualTo("Vitals metric exceeds threshold on some devices")
    assertThat(getFindingDescription(ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR))
      .isEqualTo("App vitals exceed the bad behavior threshold on specific device models.")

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
  fun testLargeScreensLayoutDisplayNameAndDescription() {
    val type = ProtoFinding.Type.LARGE_SCREENS_LAYOUT
    // The title and the first sentence of the description of each layout issue type.
    val wordings =
      mapOf(
        LayoutIssueType.EXCESSIVE_WHITE_SPACE to ("Excessive empty or unused space" to "Layout contains excessive empty or unused space."),
        LayoutIssueType.DOES_NOT_USE_ENTIRE_SCREEN to
          ("App does not use the entire screen" to "App content does not fill the available screen area."),
        LayoutIssueType.OVERLAPPING to ("UI components overlap each other" to "UI elements or text overlap with each other."),
        LayoutIssueType.IMAGES_OR_TEXT_ARE_TOO_LARGE_OR_BLOWN_UP to
          ("Images or text scaled disproportionately large" to "Images or text appear disproportionately large or scaled up."),
        LayoutIssueType.PIXELS_LOOK_BLURRED_OR_STRETCHED to
          ("Low-resolution or blurry visual assets" to "Images or visual assets appear blurry or low-resolution."),
        LayoutIssueType.CONTENT_CUT_OFF_ON_SCREEN to
          ("Content is cut off on screen" to "Text or UI elements are cut off or clipped at screen edges."),
        LayoutIssueType.BUTTONS_OR_CONTROLS_PLACEMENTS_ARE_NOT_UNIFORM to
          ("Misaligned buttons or interactive controls" to "Buttons or interactive controls are inconsistently aligned."),
        LayoutIssueType.IMAGES_OR_TEXT_ARE_STRETCHED to
          ("Stretched images or distorted aspect ratios" to "Images or text appear stretched with distorted aspect ratios."),
        LayoutIssueType.SUBNAVS_LOOK_CRUNCHED_OR_SQUISHED to
          ("Cramped navigation bars or sub-menus" to "Navigation bars or sub-menus appear cramped or compressed."),
        LayoutIssueType.BUTTONS_OR_CONTROLS_ARE_TOO_BIG to
          ("Oversized buttons or interactive controls" to "Buttons or controls are oversized for large screen layouts."),
        LayoutIssueType.EDGE_TO_EDGE to
          ("Content or controls overlap system bars or display cutouts" to
            "Content or controls overlap system bars, display cutouts, or navigation bars."),
        LayoutIssueType.LAYOUT_ISSUE_TYPE_UNSPECIFIED to
          ("Large screens layout issue" to "Layout issues detected on large screen devices."),
      )
    assertThat(wordings.keys).containsExactlyElementsIn(LayoutIssueType.values().toList() - LayoutIssueType.UNRECOGNIZED)

    for ((issueType, wording) in wordings) {
      val (title, summary) = wording
      val data =
        ProtoFindingData.newBuilder()
          .setLargeScreensLayout(LargeScreensLayoutFindingData.newBuilder().setLayoutIssueType(issueType))
          .build()
      assertWithMessage(issueType.name).that(getFindingDisplayName(type, data)).isEqualTo(title)
      assertWithMessage(issueType.name)
        .that(getFindingDescription(type, data))
        .isEqualTo("$summary Optimize your layouts for tablets, foldables, and desktop devices.")
    }

    // A finding without data is worded like one whose issue type is not specified.
    assertThat(getFindingDisplayName(type)).isEqualTo("Large screens layout issue")
    assertThat(getFindingDescription(type))
      .isEqualTo("Layout issues detected on large screen devices. Optimize your layouts for tablets, foldables, and desktop devices.")
    assertThat(type.toFindingCategory()).isEqualTo(FindingCategory.USER_EXPERIENCE)
  }

  @Test
  fun testLargeScreensContinuityDisplayNameAndDescription() {
    val type = ProtoFinding.Type.LARGE_SCREENS_CONTINUITY
    // The title and the first sentence of the description of each state loss type.
    val wordings =
      mapOf(
        StateLossType.TEXT_INPUT to
          ("Entered text lost on configuration change" to "Text entered by the user is cleared across configuration changes."),
        StateLossType.SELECTION to
          ("Selection lost on configuration change" to
            "User selections (such as checkboxes, switches, or selected items) are reset across configuration changes."),
        StateLossType.SCROLL_POSITION to
          ("Scroll position lost on configuration change" to "The scroll position is reset across configuration changes."),
        StateLossType.MEDIA_POSITION to
          ("Media playback state lost on configuration change" to
            "Media playback position or state is reset across configuration changes."),
        StateLossType.NAVIGATION to
          ("Navigation state lost on configuration change" to "The current screen or back stack is lost across configuration changes."),
        StateLossType.APP_RELAUNCHED to
          ("App relaunched on configuration change" to
            "The app restarts and returns to its launch screen across configuration changes, losing its state."),
        StateLossType.STATE_LOSS_TYPE_UNSPECIFIED to
          ("Large screens continuity issue" to
            "App state is lost across configuration changes such as folding, unfolding, rotating, or resizing."),
      )
    assertThat(wordings.keys).containsExactlyElementsIn(StateLossType.values().toList() - StateLossType.UNRECOGNIZED)

    for ((stateLossType, wording) in wordings) {
      val (title, summary) = wording
      val data =
        ProtoFindingData.newBuilder()
          .setLargeScreensContinuity(LargeScreensContinuityFindingData.newBuilder().setStateLossType(stateLossType))
          .build()
      assertWithMessage(stateLossType.name).that(getFindingDisplayName(type, data)).isEqualTo(title)
      assertWithMessage(stateLossType.name)
        .that(getFindingDescription(type, data))
        .isEqualTo("$summary Preserve UI and app state across configuration changes and display resizing.")
    }

    // A finding without data is worded like one whose state loss type is not specified.
    assertThat(getFindingDisplayName(type)).isEqualTo("Large screens continuity issue")
    assertThat(getFindingDescription(type))
      .isEqualTo(
        "App state is lost across configuration changes such as folding, unfolding, rotating, or resizing. Preserve UI and app state across configuration changes and display resizing."
      )
    assertThat(type.toFindingCategory()).isEqualTo(FindingCategory.USER_EXPERIENCE)
  }

  @Test
  fun testLargeScreensCameraAndCrashDisplayNameAndDescription() {
    assertThat(ProtoFinding.Type.LARGE_SCREENS_CAMERA_STRETCHED.toFindingCategory()).isEqualTo(FindingCategory.USER_EXPERIENCE)
    assertThat(getFindingDisplayName(ProtoFinding.Type.LARGE_SCREENS_CAMERA_STRETCHED))
      .isEqualTo("Camera preview stretched on large screens")
    assertThat(getFindingDescription(ProtoFinding.Type.LARGE_SCREENS_CAMERA_STRETCHED))
      .isEqualTo(
        "Camera preview appears stretched or distorted on large screens or foldables. Use CameraX or configure proper aspect ratio handling for multi-window and large screen environments."
      )

    assertThat(ProtoFinding.Type.LARGE_SCREENS_CAMERA_SIDEWAYS.toFindingCategory()).isEqualTo(FindingCategory.USER_EXPERIENCE)
    assertThat(getFindingDisplayName(ProtoFinding.Type.LARGE_SCREENS_CAMERA_SIDEWAYS)).isEqualTo("Camera preview sideways on large screens")
    assertThat(getFindingDescription(ProtoFinding.Type.LARGE_SCREENS_CAMERA_SIDEWAYS))
      .isEqualTo(
        "Camera preview is oriented sideways or rotated incorrectly on large screen devices. Ensure your camera display rotation accounts for device and display orientation."
      )

    // The stack traces are shown in the details panel as they are; the description does not name an exception.
    assertThat(ProtoFinding.Type.LARGE_SCREENS_CRASH.toFindingCategory()).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(getFindingDisplayName(ProtoFinding.Type.LARGE_SCREENS_CRASH)).isEqualTo("App crash on large screens")
    assertThat(getFindingDescription(ProtoFinding.Type.LARGE_SCREENS_CRASH))
      .isEqualTo("App crashed during testing on large screen devices.")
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
