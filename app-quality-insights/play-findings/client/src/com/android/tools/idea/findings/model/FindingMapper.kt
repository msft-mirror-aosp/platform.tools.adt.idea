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

import com.android.tools.idea.findings.proto.AppOptimizationBadBehaviorFindingData
import com.android.tools.idea.findings.proto.AppOptimizationWeakFindingData
import com.android.tools.idea.findings.proto.AppOptimizationWeakFindingData.OptimizationFeatureIssue
import com.android.tools.idea.findings.proto.AppOptimizationWeakFindingData.ResourceShrinkingIssue
import com.android.tools.idea.findings.proto.DrmAppCompatFindingData
import com.android.tools.idea.findings.proto.EdgeToEdgeCompatFindingData
import com.android.tools.idea.findings.proto.LabCrashFindingData
import com.android.tools.idea.findings.proto.LargeScreensContinuityFindingData
import com.android.tools.idea.findings.proto.LargeScreensContinuityFindingData.StateLossType
import com.android.tools.idea.findings.proto.LargeScreensLayoutFindingData
import com.android.tools.idea.findings.proto.LargeScreensLayoutFindingData.LayoutIssueType
import com.android.tools.idea.findings.proto.VitalsAnomalyFindingData
import com.android.tools.idea.findings.proto.VitalsBadBehaviorFindingData
import com.android.tools.idea.findings.proto.VitalsDeviceBadBehaviorFindingData
import com.google.play.developer.findings.v2main.Finding as ProtoFinding
import com.google.protobuf.Message
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ANOMALY_DATE_FORMATTER = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
private val ANOMALY_HOUR_FORMATTER = DateTimeFormatter.ofPattern("MMM d, yyyy 'at' HH:mm 'UTC'", Locale.US).withZone(ZoneOffset.UTC)

private fun formatVitalsMetric(metric: String): String? =
  when (metric) {
    "userPerceivedCrashRate" -> "user-perceived crash rate"
    "userPerceivedAnrRate" -> "user-perceived ANR rate"
    else -> metric.takeIf { it.isNotBlank() }
  }

private fun formatPercent(ratio: Double): String = String.format(Locale.US, "%.2f%%", ratio * 100)

private fun formatAnomalyTime(anomaly: VitalsAnomalyFindingData): String? =
  try {
    when (anomaly.anomalyTimeCase) {
      VitalsAnomalyFindingData.AnomalyTimeCase.DAILY_DATE ->
        LocalDate.of(anomaly.dailyDate.year, anomaly.dailyDate.month, anomaly.dailyDate.day).format(ANOMALY_DATE_FORMATTER)
      VitalsAnomalyFindingData.AnomalyTimeCase.HOURLY_TIME ->
        ANOMALY_HOUR_FORMATTER.format(Instant.ofEpochSecond(anomaly.hourlyTime.seconds))
      else -> null
    }
  } catch (_: DateTimeException) {
    null
  }

/** Returns a human-readable display name for the given [type] and optional [data]. */
internal fun getFindingDisplayName(type: ProtoFinding.Type, data: Message? = null): String {
  return when (type) {
    ProtoFinding.Type.DRM_APP_COMPAT -> "Bad version of your app protection service"
    ProtoFinding.Type.EDGE_TO_EDGE_COMPAT -> "Edge-to-edge display not supported"
    ProtoFinding.Type.VITALS_ANOMALY -> {
      val metric = (data as? VitalsAnomalyFindingData)?.let { formatVitalsMetric(it.metric) }
      if (metric != null) "Spike in $metric" else "Unexpected vitals spike"
    }
    ProtoFinding.Type.VITALS_BAD_BEHAVIOR -> {
      val metric = (data as? VitalsBadBehaviorFindingData)?.let { formatVitalsMetric(it.metric) }
      if (metric != null) "$metric exceeds threshold".replaceFirstChar { it.uppercase(Locale.US) } else "Vitals metric exceeds threshold"
    }
    ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR -> {
      val metric = (data as? VitalsDeviceBadBehaviorFindingData)?.let { formatVitalsMetric(it.metric) }
      if (metric != null) "$metric exceeds threshold on some devices".replaceFirstChar { it.uppercase(Locale.US) }
      else "Vitals metric exceeds threshold on some devices"
    }
    ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION -> "Some crashes or ANRs have a note from an SDK provider"
    ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY -> "Lab crash detected"
    ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB -> "16 KB page-size compatibility crash"
    ProtoFinding.Type.APP_OPTIMIZATION_NOT_ENABLED -> "App optimization not enabled"
    ProtoFinding.Type.APP_OPTIMIZATION_WEAK -> "Weak app optimization"
    ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR -> "DEX code optimization below threshold"
    ProtoFinding.Type.LARGE_SCREENS_LAYOUT -> {
      val issueType = (data as? LargeScreensLayoutFindingData)?.layoutIssueType
      when (issueType) {
        LayoutIssueType.EXCESSIVE_WHITE_SPACE -> "Excessive empty or unused space"
        LayoutIssueType.DOES_NOT_USE_ENTIRE_SCREEN -> "App does not use the entire screen"
        LayoutIssueType.OVERLAPPING -> "UI components overlap each other"
        LayoutIssueType.IMAGES_OR_TEXT_ARE_TOO_LARGE_OR_BLOWN_UP -> "Images or text scaled disproportionately large"
        LayoutIssueType.PIXELS_LOOK_BLURRED_OR_STRETCHED -> "Low-resolution or blurry visual assets"
        LayoutIssueType.CONTENT_CUT_OFF_ON_SCREEN -> "Content is cut off on screen"
        LayoutIssueType.BUTTONS_OR_CONTROLS_PLACEMENTS_ARE_NOT_UNIFORM -> "Misaligned buttons or interactive controls"
        LayoutIssueType.IMAGES_OR_TEXT_ARE_STRETCHED -> "Stretched images or distorted aspect ratios"
        LayoutIssueType.SUBNAVS_LOOK_CRUNCHED_OR_SQUISHED -> "Cramped navigation bars or sub-menus"
        LayoutIssueType.BUTTONS_OR_CONTROLS_ARE_TOO_BIG -> "Oversized buttons or interactive controls"
        LayoutIssueType.EDGE_TO_EDGE -> "Content or controls overlap system bars or display cutouts"
        null,
        LayoutIssueType.LAYOUT_ISSUE_TYPE_UNSPECIFIED,
        LayoutIssueType.UNRECOGNIZED -> "Large screens layout issue"
      }
    }
    ProtoFinding.Type.LARGE_SCREENS_CAMERA_STRETCHED -> "Camera preview stretched on large screens"
    ProtoFinding.Type.LARGE_SCREENS_CAMERA_SIDEWAYS -> "Camera preview sideways on large screens"
    ProtoFinding.Type.LARGE_SCREENS_CONTINUITY -> {
      val stateLossType = (data as? LargeScreensContinuityFindingData)?.stateLossType
      when (stateLossType) {
        StateLossType.TEXT_INPUT -> "Entered text lost on configuration change"
        StateLossType.SELECTION -> "Selection lost on configuration change"
        StateLossType.SCROLL_POSITION -> "Scroll position lost on configuration change"
        StateLossType.MEDIA_POSITION -> "Media playback state lost on configuration change"
        StateLossType.NAVIGATION -> "Navigation state lost on configuration change"
        StateLossType.APP_RELAUNCHED -> "App relaunched on configuration change"
        null,
        StateLossType.STATE_LOSS_TYPE_UNSPECIFIED,
        StateLossType.UNRECOGNIZED -> "Large screens continuity issue"
      }
    }
    ProtoFinding.Type.LARGE_SCREENS_CRASH -> "App crash on large screens"
    ProtoFinding.Type.TYPE_UNSPECIFIED,
    ProtoFinding.Type.UNRECOGNIZED -> "Unknown Finding"
  }
}

/** Generates user-facing description and recommendations for a finding based on its [type] and optional [data]. */
internal fun getFindingDescription(type: ProtoFinding.Type, data: Message? = null): String? {
  return when (type) {
    ProtoFinding.Type.DRM_APP_COMPAT -> {
      val drm = data as? DrmAppCompatFindingData
      if (drm == null) {
        "Your app uses a version of an app protection service with known compatibility issues that may cause crashes or ANRs."
      } else {
        val remediation =
          if (drm.recommendedDrmVersion.isNotEmpty()) {
            "Protect your app with version ${drm.recommendedDrmVersion} or later, or get in touch with your app protection service provider, ${drm.drmDisplayName}."
          } else {
            "Get in touch with your app protection service provider, ${drm.drmDisplayName}, to resolve this issue."
          }
        "Version ${drm.drmVersion} of the ${drm.drmPackageName} app protection service has" +
          " compatibility issues that are known to cause your app to crash or become non-responsive" +
          " (ANR). $remediation"
      }
    }

    ProtoFinding.Type.EDGE_TO_EDGE_COMPAT -> {
      val customMsg = (data as? EdgeToEdgeCompatFindingData)?.reviewMessage?.takeIf { it.isNotEmpty() }
      customMsg
        ?: "Your app does not support edge-to-edge display properly. Update your app to target Android 15 (API level 35) or higher and configure window insets to draw content edge-to-edge."
    }

    ProtoFinding.Type.VITALS_ANOMALY -> {
      val anomaly = data as? VitalsAnomalyFindingData
      if (anomaly == null) {
        "An anomalous vitals spike was detected. Investigate recent releases or configuration changes affecting user experience."
      } else {
        val metric = formatVitalsMetric(anomaly.metric)
        val subject = if (metric != null) "An anomalous spike in $metric" else "An anomalous vitals spike"
        val rate = if (anomaly.metricValue > 0.0) " (${formatPercent(anomaly.metricValue)})" else ""
        val whenDetected = formatAnomalyTime(anomaly)?.let { " on $it" } ?: ""
        "$subject$rate was detected$whenDetected. Investigate recent releases or configuration changes affecting user experience."
      }
    }

    ProtoFinding.Type.VITALS_BAD_BEHAVIOR -> {
      val badBehavior = data as? VitalsBadBehaviorFindingData
      if (badBehavior == null) {
        "App vitals exceed the overall bad behavior threshold on Google Play."
      } else {
        val metric = formatVitalsMetric(badBehavior.metric) ?: "vitals"
        val actual = if (badBehavior.metricValue > 0.0) " (actual: ${formatPercent(badBehavior.metricValue)})" else ""
        "Your app's $metric exceeded the bad behavior threshold of ${formatPercent(badBehavior.threshold)}$actual. This negatively impacts discovery and user ratings on Google Play."
      }
    }

    ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR -> {
      val device = data as? VitalsDeviceBadBehaviorFindingData
      if (device == null) {
        "App vitals exceed the bad behavior threshold on specific device models."
      } else {
        val count = device.affectedDeviceModelCount
        val devices = if (count == 1L) "1 device model exceeds" else "$count device models exceed"
        val kind =
          if (device.badBehaviorType == VitalsDeviceBadBehaviorFindingData.Type.EMERGING_BAD_BEHAVIOR) {
            "emerging bad behavior"
          } else {
            "bad behavior"
          }
        val metric = formatVitalsMetric(device.metric)?.let { " for $it" } ?: ""
        val installs =
          if (device.affectedInstallsRatio > 0.0) ", affecting ${formatPercent(device.affectedInstallsRatio)} of installs" else ""
        "$devices the $kind threshold of ${formatPercent(device.threshold)}$metric$installs. Consider testing on affected device configurations."
      }
    }

    ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION -> {
      "User-perceived crashes or ANRs are occurring in a production version of your app. One of your SDK providers has additional information about this issue to help you fix it."
    }

    ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY -> {
      val errorMessage = (data as? LabCrashFindingData)?.errorMessage?.takeIf { it.isNotEmpty() }
      if (errorMessage != null) {
        "Lab tests identified a crash without telemetry: $errorMessage."
      } else {
        "Lab testing detected crashes on pre-launch test devices."
      }
    }

    ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB -> {
      val errorMessage = (data as? LabCrashFindingData)?.errorMessage?.takeIf { it.isNotEmpty() }
      if (errorMessage != null) {
        "Lab test failed on 16 KB page size device: $errorMessage. Recompile native libraries with 16 KB alignment support."
      } else {
        "Lab test failed on 16 KB page size devices. Native libraries must be aligned to 16 KB boundaries."
      }
    }

    ProtoFinding.Type.APP_OPTIMIZATION_NOT_ENABLED -> {
      "Your app is not optimized. Enabling an optimization tool, such as R8, increases performance, reduces memory usage, and improves user experience."
    }

    ProtoFinding.Type.APP_OPTIMIZATION_WEAK -> {
      val weak = data as? AppOptimizationWeakFindingData
      val details = buildList {
        if (weak != null) {
          if (weak.compatibilityMode) add("R8 is running in compatibility mode")
          if (weak.hasOptimizationIssue()) formatOptimizationFeatureIssue("code optimization", weak.optimizationIssue)?.let(::add)
          if (weak.hasObfuscationIssue()) formatOptimizationFeatureIssue("code obfuscation", weak.obfuscationIssue)?.let(::add)
          if (weak.hasShrinkingIssue()) formatOptimizationFeatureIssue("code shrinking", weak.shrinkingIssue)?.let(::add)
          if (weak.hasResourceShrinkingIssue()) formatResourceShrinkingIssue(weak.resourceShrinkingIssue)?.let(::add)
          if (weak.agpUpgradeRecommended) add("Android Gradle plugin upgrade is recommended")
        }
      }
      if (details.isNotEmpty()) {
        "Your app's optimization configuration could be improved: ${details.joinToString("; ")}."
      } else {
        "Your app's optimization configuration (such as R8) could be causing higher memory usage and lower performance."
      }
    }

    ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR -> {
      // The 25% bad behavior threshold is defined by AppOptimizationBadBehaviorFindingData's API contract (not sent as a field).
      val badBehavior = data as? AppOptimizationBadBehaviorFindingData
      val scores = buildList {
        if (badBehavior != null) {
          if (badBehavior.hasOptimizationScorePercent()) add("code optimization" to badBehavior.optimizationScorePercent)
          if (badBehavior.hasObfuscationScorePercent()) add("code obfuscation" to badBehavior.obfuscationScorePercent)
          if (badBehavior.hasShrinkingScorePercent()) add("code shrinking" to badBehavior.shrinkingScorePercent)
        }
      }
      val summary =
        when (scores.size) {
          0 -> "Your app's code optimization, obfuscation, or shrinking score is below the 25% bad behavior threshold."
          1 -> {
            val (name, percent) = scores.single()
            "Your app's $name score ($percent%) is below the 25% bad behavior threshold."
          }
          else -> {
            val formatted = scores.map { (name, percent) -> "$name ($percent%)" }
            val joined =
              if (formatted.size == 2) {
                "${formatted[0]} and ${formatted[1]}"
              } else {
                "${formatted.dropLast(1).joinToString(", ")}, and ${formatted.last()}"
              }
            "Your app's $joined scores are below the 25% bad behavior threshold."
          }
        }
      "$summary Scores under 25% may impact visibility and publishing capabilities on Google Play."
    }

    ProtoFinding.Type.LARGE_SCREENS_LAYOUT -> {
      val issueType = (data as? LargeScreensLayoutFindingData)?.layoutIssueType
      val issueDesc =
        when (issueType) {
          LayoutIssueType.EXCESSIVE_WHITE_SPACE -> "Layout contains excessive empty or unused space."
          LayoutIssueType.DOES_NOT_USE_ENTIRE_SCREEN -> "App content does not fill the available screen area."
          LayoutIssueType.OVERLAPPING -> "UI elements or text overlap with each other."
          LayoutIssueType.IMAGES_OR_TEXT_ARE_TOO_LARGE_OR_BLOWN_UP -> "Images or text appear disproportionately large or scaled up."
          LayoutIssueType.PIXELS_LOOK_BLURRED_OR_STRETCHED -> "Images or visual assets appear blurry or low-resolution."
          LayoutIssueType.CONTENT_CUT_OFF_ON_SCREEN -> "Text or UI elements are cut off or clipped at screen edges."
          LayoutIssueType.BUTTONS_OR_CONTROLS_PLACEMENTS_ARE_NOT_UNIFORM -> "Buttons or interactive controls are inconsistently aligned."
          LayoutIssueType.IMAGES_OR_TEXT_ARE_STRETCHED -> "Images or text appear stretched with distorted aspect ratios."
          LayoutIssueType.SUBNAVS_LOOK_CRUNCHED_OR_SQUISHED -> "Navigation bars or sub-menus appear cramped or compressed."
          LayoutIssueType.BUTTONS_OR_CONTROLS_ARE_TOO_BIG -> "Buttons or controls are oversized for large screen layouts."
          LayoutIssueType.EDGE_TO_EDGE -> "Content or controls overlap system bars, display cutouts, or navigation bars."
          null,
          LayoutIssueType.LAYOUT_ISSUE_TYPE_UNSPECIFIED,
          LayoutIssueType.UNRECOGNIZED -> "Layout issues detected on large screen devices."
        }
      "$issueDesc Optimize your layouts for tablets, foldables, and desktop devices."
    }

    ProtoFinding.Type.LARGE_SCREENS_CAMERA_STRETCHED -> {
      "Camera preview appears stretched or distorted on large screens or foldables. Use CameraX or configure proper aspect ratio handling for multi-window and large screen environments."
    }

    ProtoFinding.Type.LARGE_SCREENS_CAMERA_SIDEWAYS -> {
      "Camera preview is oriented sideways or rotated incorrectly on large screen devices. Ensure your camera display rotation accounts for device and display orientation."
    }

    ProtoFinding.Type.LARGE_SCREENS_CONTINUITY -> {
      val stateLossType = (data as? LargeScreensContinuityFindingData)?.stateLossType
      val stateLossDesc =
        when (stateLossType) {
          StateLossType.TEXT_INPUT -> "Text entered by the user is cleared across configuration changes."
          StateLossType.SELECTION ->
            "User selections (such as checkboxes, switches, or selected items) are reset across configuration changes."
          StateLossType.SCROLL_POSITION -> "The scroll position is reset across configuration changes."
          StateLossType.MEDIA_POSITION -> "Media playback position or state is reset across configuration changes."
          StateLossType.NAVIGATION -> "The current screen or back stack is lost across configuration changes."
          StateLossType.APP_RELAUNCHED ->
            "The app restarts and returns to its launch screen across configuration changes, losing its state."
          null,
          StateLossType.STATE_LOSS_TYPE_UNSPECIFIED,
          StateLossType.UNRECOGNIZED -> "App state is lost across configuration changes such as folding, unfolding, rotating, or resizing."
        }
      "$stateLossDesc Preserve UI and app state across configuration changes and display resizing."
    }

    ProtoFinding.Type.LARGE_SCREENS_CRASH -> "App crashed during testing on large screen devices."

    ProtoFinding.Type.TYPE_UNSPECIFIED,
    ProtoFinding.Type.UNRECOGNIZED -> null
  }
}

private fun formatOptimizationFeatureIssue(featureName: String, issue: OptimizationFeatureIssue): String? =
  when (issue.issueTypeCase) {
    OptimizationFeatureIssue.IssueTypeCase.NOT_ENABLED -> "$featureName is not enabled"
    OptimizationFeatureIssue.IssueTypeCase.LOW_SCORE_PERCENT -> "$featureName score is low (${issue.lowScorePercent}%)"
    OptimizationFeatureIssue.IssueTypeCase.ISSUETYPE_NOT_SET -> null
  }

private fun formatResourceShrinkingIssue(issue: ResourceShrinkingIssue): String? =
  when (issue.issueTypeCase) {
    ResourceShrinkingIssue.IssueTypeCase.NOT_ENABLED -> "resource shrinking is not enabled"
    ResourceShrinkingIssue.IssueTypeCase.OPTIMIZED_SHRINKING_NOT_ENABLED -> "optimized resource shrinking is not enabled"
    ResourceShrinkingIssue.IssueTypeCase.ISSUETYPE_NOT_SET -> null
  }
