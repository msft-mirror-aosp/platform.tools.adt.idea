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

import com.google.play.androidpublisher.v3.AppOptimizationWeakFindingData.OptimizationFeatureIssue
import com.google.play.androidpublisher.v3.AppOptimizationWeakFindingData.ResourceShrinkingIssue
import com.google.play.androidpublisher.v3.Finding as ProtoFinding
import com.google.play.androidpublisher.v3.FindingData as ProtoFindingData
import com.google.play.androidpublisher.v3.VitalsDeviceBadBehaviorFindingData
import java.util.Locale

private fun formatVitalsMetric(metric: String): String =
  when (metric) {
    "userPerceivedCrashRate" -> "User-perceived crash rate"
    "userPerceivedAnrRate" -> "User-perceived ANR rate"
    else -> metric
  }

/** Returns a human-readable display name for the given [type] and optional [data]. */
internal fun getFindingDisplayName(type: ProtoFinding.Type, data: ProtoFindingData? = null): String {
  return when (type) {
    ProtoFinding.Type.DRM_APP_COMPAT -> "Bad version of your app protection service"
    ProtoFinding.Type.EDGE_TO_EDGE_COMPAT -> "Edge-to-edge display not supported"
    ProtoFinding.Type.VITALS_ANOMALY -> {
      val metric = data?.takeIf { it.hasVitalsAnomaly() }?.vitalsAnomaly?.metric?.let(::formatVitalsMetric)?.takeIf { it.isNotBlank() }
      if (metric != null) "Vitals anomaly detected: $metric" else "Vitals anomaly detected"
    }
    ProtoFinding.Type.VITALS_BAD_BEHAVIOR -> {
      val metric =
        data?.takeIf { it.hasVitalsBadBehavior() }?.vitalsBadBehavior?.metric?.let(::formatVitalsMetric)?.takeIf { it.isNotBlank() }
      if (metric != null) "Vitals bad behavior threshold exceeded: $metric" else "Vitals bad behavior threshold exceeded"
    }
    ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR -> {
      val metric =
        data
          ?.takeIf { it.hasVitalsDeviceBadBehavior() }
          ?.vitalsDeviceBadBehavior
          ?.metric
          ?.let(::formatVitalsMetric)
          ?.takeIf { it.isNotBlank() }
      if (metric != null) "Per-device vitals bad behavior: $metric" else "Per-device vitals bad behavior"
    }
    ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION -> "Some crashes or ANRs have a note from an SDK provider"
    ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY -> "Lab crash detected"
    ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB -> "16 KB page-size compatibility crash"
    ProtoFinding.Type.APP_OPTIMIZATION_NOT_ENABLED -> "App optimization not enabled"
    ProtoFinding.Type.APP_OPTIMIZATION_WEAK -> "Weak app optimization"
    ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR -> "DEX code optimization below threshold"
    ProtoFinding.Type.TYPE_UNSPECIFIED,
    ProtoFinding.Type.UNRECOGNIZED -> "Unknown Finding"
  }
}

/** Generates user-facing description and recommendations for a finding based on its [type] and optional [data]. */
internal fun getFindingDescription(type: ProtoFinding.Type, data: ProtoFindingData? = null): String? {
  return when (type) {
    ProtoFinding.Type.DRM_APP_COMPAT -> {
      data
        ?.takeIf { it.hasDrmAppCompat() }
        ?.drmAppCompat
        ?.run { // TODO(b/517599039): update wording
          val recommended = recommendedDrmVersion.takeIf { it.isNotEmpty() } ?: "N/A"
          "Version $drmVersion of the $drmPackageName app protection service has" +
            " compatibility issues that are known to cause your app to crash or become non-responsive" +
            " (ANR). Protect your app with version $recommended or later, or" +
            " get in touch with your app protection service provider, $drmDisplayName."
        }
    }

    ProtoFinding.Type.EDGE_TO_EDGE_COMPAT -> {
      val customMsg = data?.takeIf { it.hasEdgeToEdgeCompat() }?.edgeToEdgeCompat?.reviewMessage?.takeIf { it.isNotEmpty() }
      customMsg
        ?: "Your app does not support edge-to-edge display properly. Update your app to target Android 15 (API level 35) or higher and configure window insets to draw content edge-to-edge."
    }

    ProtoFinding.Type.VITALS_ANOMALY -> {
      data
        ?.takeIf { it.hasVitalsAnomaly() }
        ?.vitalsAnomaly
        ?.let { anomaly ->
          val metricName = formatVitalsMetric(anomaly.metric).takeIf { it.isNotBlank() } ?: return@let null
          "An anomalous spike in $metricName was detected (${String.format(Locale.US, "%.1f", anomaly.metricValue * 100)}%). Investigate recent releases or configuration changes affecting user experience."
        } ?: "An anomalous vitals spike was detected for this release."
    }

    ProtoFinding.Type.VITALS_BAD_BEHAVIOR -> {
      data
        ?.takeIf { it.hasVitalsBadBehavior() }
        ?.vitalsBadBehavior
        ?.let { badBehavior ->
          val metricName = formatVitalsMetric(badBehavior.metric).takeIf { it.isNotBlank() } ?: return@let null
          "The metric $metricName exceeded the bad behavior threshold of ${String.format(Locale.US, "%.2f", badBehavior.threshold * 100)}% (actual: ${String.format(Locale.US, "%.2f", badBehavior.metricValue * 100)}%). This negatively impacts discovery and user ratings on Google Play."
        } ?: "App vitals exceed the overall bad behavior threshold on Google Play."
    }

    ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR -> {
      data
        ?.takeIf { it.hasVitalsDeviceBadBehavior() }
        ?.vitalsDeviceBadBehavior
        ?.let { deviceBadBehavior ->
          val metricName = formatVitalsMetric(deviceBadBehavior.metric).takeIf { it.isNotBlank() } ?: return@let null
          val isEmerging = deviceBadBehavior.badBehaviorType == VitalsDeviceBadBehaviorFindingData.Type.EMERGING_BAD_BEHAVIOR
          "${deviceBadBehavior.affectedDeviceModelCount} device model(s) exceed the ${if (isEmerging) "emerging " else ""}bad behavior threshold for $metricName. Consider testing on affected device configurations."
        } ?: "App vitals exceed the bad behavior threshold on specific device models."
    }

    ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION -> {
      "User-perceived crashes or ANRs are occurring in a production version of your app. One of your SDK providers has additional information about this issue to help you fix it."
    }

    ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY -> {
      val errorMessage = data?.takeIf { it.hasLabCrashNoTelemetry() }?.labCrashNoTelemetry?.errorMessage?.takeIf { it.isNotEmpty() }
      if (errorMessage != null) {
        "Lab tests identified a crash without telemetry: $errorMessage."
      } else {
        "Lab testing detected crashes on pre-launch test devices."
      }
    }

    ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB -> {
      val errorMessage = data?.takeIf { it.hasLabCrashSixteenKb() }?.labCrashSixteenKb?.errorMessage?.takeIf { it.isNotEmpty() }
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
      val weak = data?.takeIf { it.hasAppOptimizationWeak() }?.appOptimizationWeak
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
      val badBehavior = data?.takeIf { it.hasAppOptimizationBadBehavior() }?.appOptimizationBadBehavior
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
