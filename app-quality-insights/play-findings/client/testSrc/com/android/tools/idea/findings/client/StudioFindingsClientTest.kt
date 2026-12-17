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
package com.android.tools.idea.findings.client

import com.android.tools.findings.client.PlayFindingsClient
import com.android.tools.idea.findings.client.utils.setFindingDataFromTyped
import com.android.tools.idea.findings.client.utils.toFindingJson
import com.android.tools.idea.findings.model.AffectedScope
import com.android.tools.idea.findings.model.AppFinding
import com.android.tools.idea.findings.model.DeviceInfo
import com.android.tools.idea.findings.model.FindingCategory
import com.android.tools.idea.findings.model.FindingDetails
import com.android.tools.idea.findings.model.FindingOccurrence
import com.android.tools.idea.findings.model.FindingSeverity
import com.android.tools.idea.findings.model.StackTrace
import com.android.tools.idea.findings.model.VisualEvidence
import com.android.tools.idea.insights.LoadingState
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.play.androidpublisher.v3.ComputeFindingsResponse
import com.google.play.developer.findings.v2main.AppOptimizationBadBehaviorFindingData
import com.google.play.developer.findings.v2main.AppOptimizationWeakFindingData
import com.google.play.developer.findings.v2main.ChecksState
import com.google.play.developer.findings.v2main.DrmAppCompatFindingData
import com.google.play.developer.findings.v2main.EdgeToEdgeCompatFindingData
import com.google.play.developer.findings.v2main.Finding as ProtoFinding
import com.google.play.developer.findings.v2main.FindingData as ProtoFindingData
import com.google.play.developer.findings.v2main.InAppLocation as ProtoInAppLocation
import com.google.play.developer.findings.v2main.LabCrashNoTelemetryFindingData
import com.google.play.developer.findings.v2main.LabCrashSixteenKbFindingData
import com.google.play.developer.findings.v2main.LargeScreensCameraSidewaysFindingData
import com.google.play.developer.findings.v2main.LargeScreensCameraStretchedFindingData
import com.google.play.developer.findings.v2main.LargeScreensContinuityFindingData
import com.google.play.developer.findings.v2main.LargeScreensContinuityFindingData.ContinuityEvent
import com.google.play.developer.findings.v2main.LargeScreensContinuityFindingData.ContinuityStep
import com.google.play.developer.findings.v2main.LargeScreensContinuityFindingData.StateLossType
import com.google.play.developer.findings.v2main.LargeScreensCrashFindingData
import com.google.play.developer.findings.v2main.LargeScreensDeviceInfo as ProtoLargeScreensDeviceInfo
import com.google.play.developer.findings.v2main.LargeScreensLayoutFindingData
import com.google.play.developer.findings.v2main.LargeScreensScreenCapture
import com.google.play.developer.findings.v2main.LargeScreensVisualEvent
import com.google.play.developer.findings.v2main.VitalsAnomalyFindingData
import com.google.play.developer.findings.v2main.VitalsBadBehaviorFindingData
import com.google.play.developer.findings.v2main.VitalsDeviceBadBehaviorFindingData
import com.google.protobuf.Timestamp
import com.google.protobuf.util.JsonFormat
import com.google.type.Date
import io.ktor.client.plugins.ResponseException
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

/**
 * Unit tests for [StudioFindingsClient].
 * 1. **Verify network contract**: Validates the actual JSON serialization/deserialization logic against mock HTTP payloads.
 * 2. **Network error robustness**: Tests how the client translates HTTP status codes (like 500, non-200) and transport errors (like
 *    [IOException]) into clean domain [LoadingState] objects.
 */
class StudioFindingsClientTest {

  private lateinit var mockPlayClient: PlayFindingsClient
  private lateinit var parentDisposable: com.intellij.openapi.Disposable
  private lateinit var client: StudioFindingsClient

  @Before
  fun setUp() {
    mockPlayClient = mock(PlayFindingsClient::class.java)
    parentDisposable = com.intellij.openapi.util.Disposer.newDisposable()
    client = StudioFindingsClient(mockPlayClient, parentDisposable)
  }

  @Test
  fun testFetchFindings_Success() = runBlocking {
    val responseProto =
      ComputeFindingsResponse.newBuilder()
        .setChecksState(ChecksState.newBuilder().setCompletionState(ChecksState.CompletionState.COMPLETE))
        .addFindings(
          createDrmFinding(
            name = "applications/com.example.app/findings/1",
            severity = ProtoFinding.Severity.WARNING,
            recommendedVersion = "1.1",
            learnMoreUrl = "https://example.com/drm?token=abc&sig=123",
            inAppLocations = listOf(createArtifactLocation("101")),
          )
        )
        .addFindings(
          createDrmFinding(
            name = "applications/com.example.app/findings/2",
            severity = ProtoFinding.Severity.INFO,
            inAppLocations = listOf(createReleaseLocation("release-v2.0")),
          )
        )
        .build()

    val jsonResponse = JsonFormat.printer().print(responseProto)

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(jsonResponse)

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(2)

    val finding1 = findings[0]
    assertThat(finding1.name).isEqualTo("applications/com.example.app/findings/1")
    assertThat(finding1.category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(finding1.severity).isEqualTo(FindingSeverity.WARNING)
    assertThat(finding1.displayName).isEqualTo("Bad version of your app protection service")
    assertThat(finding1.description).contains("Version 1.0 of the com.bad.sdk app protection service")
    assertThat(finding1.description).contains("version 1.1 or later")
    assertThat(finding1.rawFindingJson).contains("\"drmPackageName\":\"com.bad.sdk\"")
    assertThat(finding1.rawFindingJson).contains("\"recommendedDrmVersion\":\"1.1\"")
    // JSON payload keeps URLs unescaped ('=' and '&' are not written as \u003d / \u0026).
    assertThat(finding1.rawFindingJson).contains("\"learnMoreUrl\":\"https://example.com/drm?token=abc&sig=123\"")
    assertThat(finding1.affectedScopes).hasSize(1)
    val location1 = finding1.affectedScopes[0]
    assertThat(location1).isInstanceOf(AffectedScope.Artifact::class.java)
    assertThat((location1 as AffectedScope.Artifact).versionCode).isEqualTo("101")

    val finding2 = findings[1]
    assertThat(finding2.name).isEqualTo("applications/com.example.app/findings/2")
    assertThat(finding2.category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(finding2.severity).isEqualTo(FindingSeverity.INFO)
    assertThat(finding2.affectedScopes).hasSize(1)
    val location2 = finding2.affectedScopes[0]
    assertThat(location2).isInstanceOf(AffectedScope.Release::class.java)
    assertThat((location2 as AffectedScope.Release).releaseName).isEqualTo("release-v2.0")
  }

  @Test
  fun testFetchFindings_EdgeToEdgeCompat() = runBlocking {
    val responseProto =
      ComputeFindingsResponse.newBuilder()
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/e2e")
            .setFindingType(ProtoFinding.Type.EDGE_TO_EDGE_COMPAT)
            .setFindingSeverity(ProtoFinding.Severity.WARNING)
            .setFindingDataFromTyped(
              ProtoFindingData.newBuilder()
                .setEdgeToEdgeCompat(EdgeToEdgeCompatFindingData.newBuilder().setReviewMessage("Draw edge to edge"))
            )
            .addInAppLocations(createArtifactLocation("105"))
        )
        .build()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(JsonFormat.printer().print(responseProto))

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))
    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(1)
    assertThat(findings[0].category).isEqualTo(FindingCategory.USER_EXPERIENCE)
    assertThat(findings[0].severity).isEqualTo(FindingSeverity.WARNING)
    assertThat(findings[0].description).isEqualTo("Draw edge to edge")
    assertThat(findings[0].rawFindingJson).contains("\"reviewMessage\":\"Draw edge to edge\"")
  }

  @Test
  fun testFetchFindings_VitalsAnomaly() = runBlocking {
    val responseProto =
      ComputeFindingsResponse.newBuilder()
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/anomaly-hourly")
            .setFindingType(ProtoFinding.Type.VITALS_ANOMALY)
            .setFindingSeverity(ProtoFinding.Severity.INFO)
            .setFindingDataFromTyped(
              ProtoFindingData.newBuilder()
                .setVitalsAnomaly(
                  VitalsAnomalyFindingData.newBuilder()
                    .setMetricSet("vitals.crashrate")
                    .setMetric("userPerceivedCrashRate")
                    .setHourlyTime(Timestamp.newBuilder().setSeconds(1700000000L))
                    .setMetricValue(0.045)
                )
            )
        )
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/anomaly-daily")
            .setFindingType(ProtoFinding.Type.VITALS_ANOMALY)
            .setFindingSeverity(ProtoFinding.Severity.INFO)
            .setFindingDataFromTyped(
              ProtoFindingData.newBuilder()
                .setVitalsAnomaly(
                  VitalsAnomalyFindingData.newBuilder()
                    .setMetricSet("vitals.anrrate")
                    .setMetric("userPerceivedAnrRate")
                    .setDailyDate(Date.newBuilder().setYear(2026).setMonth(10).setDay(1))
                    .setMetricValue(0.012)
                )
            )
        )
        .build()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(JsonFormat.printer().print(responseProto))

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))
    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(2)

    assertThat(findings[0].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[0].displayName).isEqualTo("Spike in user-perceived crash rate")
    assertThat(findings[0].description).contains("4.50%")
    assertThat(findings[0].description).contains("on Nov 14, 2023 at 22:13 UTC")

    assertThat(findings[1].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[1].displayName).isEqualTo("Spike in user-perceived ANR rate")
    assertThat(findings[1].description).contains("1.20%")
    assertThat(findings[1].description).contains("on Oct 1, 2026")
  }

  @Test
  fun testFetchFindings_VitalsBadBehavior() = runBlocking {
    val responseProto =
      ComputeFindingsResponse.newBuilder()
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/bad-behavior")
            .setFindingType(ProtoFinding.Type.VITALS_BAD_BEHAVIOR)
            .setFindingSeverity(ProtoFinding.Severity.SEVERE)
            .setFindingDataFromTyped(
              ProtoFindingData.newBuilder()
                .setVitalsBadBehavior(
                  VitalsBadBehaviorFindingData.newBuilder()
                    .setMetricSet("vitals.crashrate")
                    .setMetric("userPerceivedCrashRate")
                    .setThreshold(0.0109)
                    .setMetricValue(0.032)
                )
            )
        )
        .build()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(JsonFormat.printer().print(responseProto))

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))
    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(1)
    assertThat(findings[0].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[0].severity).isEqualTo(FindingSeverity.SEVERE)
    assertThat(findings[0].displayName).isEqualTo("User-perceived crash rate exceeds threshold")
    assertThat(findings[0].description).contains("threshold of 1.09% (actual: 3.20%)")
  }

  @Test
  fun testFetchFindings_VitalsDeviceBadBehavior() = runBlocking {
    val responseProto =
      ComputeFindingsResponse.newBuilder()
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/device-bad-behavior")
            .setFindingType(ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR)
            .setFindingSeverity(ProtoFinding.Severity.SEVERE)
            .setFindingDataFromTyped(
              ProtoFindingData.newBuilder()
                .setVitalsDeviceBadBehavior(
                  VitalsDeviceBadBehaviorFindingData.newBuilder()
                    .setMetricSet("vitals.crashrate")
                    .setMetric("userPerceivedCrashRate")
                    .setThreshold(0.02)
                    .setAffectedDeviceModelCount(4)
                    .setBadBehaviorType(VitalsDeviceBadBehaviorFindingData.Type.EMERGING_BAD_BEHAVIOR)
                    .setAffectedInstallsRatio(0.07)
                )
            )
        )
        .build()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(JsonFormat.printer().print(responseProto))

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))
    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(1)
    assertThat(findings[0].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[0].severity).isEqualTo(FindingSeverity.SEVERE)
    assertThat(findings[0].displayName).isEqualTo("User-perceived crash rate exceeds threshold on some devices")
    assertThat(findings[0].description)
      .contains(
        "4 device models exceed the emerging bad behavior threshold of 2.00% for user-perceived crash rate, affecting 7.00% of installs."
      )
  }

  @Test
  fun testFetchFindings_SdkHasCrashAnnotation() = runBlocking {
    val responseProto =
      ComputeFindingsResponse.newBuilder()
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/sdk-crash-annotation")
            .setFindingType(ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION)
            .setFindingSeverity(ProtoFinding.Severity.INFO)
            .addInAppLocations(createReleaseLocation("release-v1.0"))
        )
        .build()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(JsonFormat.printer().print(responseProto))

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))
    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(1)
    assertThat(findings[0].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[0].severity).isEqualTo(FindingSeverity.INFO)
    assertThat(findings[0].details).isEqualTo(FindingDetails.EMPTY)
  }

  @Test
  fun testFetchFindings_LabCrash(): Unit = runBlocking {
    val responseProto =
      ComputeFindingsResponse.newBuilder()
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/lab-crash-no-telemetry")
            .setFindingType(ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY)
            .setFindingSeverity(ProtoFinding.Severity.SEVERE)
            .setFindingDataFromTyped(
              ProtoFindingData.newBuilder()
                .setLabCrashNoTelemetry(
                  LabCrashNoTelemetryFindingData.newBuilder().setErrorMessage("java.lang.NullPointerException: crash in lab")
                )
            )
            .addInAppLocations(createArtifactLocation("101"))
        )
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/lab-crash-16kb")
            .setFindingType(ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB)
            .setFindingSeverity(ProtoFinding.Severity.BLOCKING)
            .setFindingDataFromTyped(
              ProtoFindingData.newBuilder()
                .setLabCrashSixteenKb(
                  LabCrashSixteenKbFindingData.newBuilder().setErrorMessage("dlopen failed: alignment error in libnative.so")
                )
            )
            .addInAppLocations(createArtifactLocation("102"))
        )
        .build()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(JsonFormat.printer().print(responseProto))

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))
    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(2)

    assertThat(findings[0].name).isEqualTo("applications/com.example.app/findings/lab-crash-no-telemetry")
    assertThat(findings[0].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[0].severity).isEqualTo(FindingSeverity.SEVERE)
    assertThat(findings[0].displayName).isEqualTo("Lab crash detected")
    assertThat(findings[0].description)
      .isEqualTo("Lab tests identified a crash without telemetry: java.lang.NullPointerException: crash in lab.")
    assertThat(findings[0].details).isEqualTo(FindingDetails.EMPTY)
    assertThat(findings[0].affectedScopes).containsExactly(AffectedScope.Artifact("101"))

    assertThat(findings[1].name).isEqualTo("applications/com.example.app/findings/lab-crash-16kb")
    assertThat(findings[1].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[1].severity).isEqualTo(FindingSeverity.BLOCKING)
    assertThat(findings[1].displayName).isEqualTo("16 KB page-size compatibility crash")
    assertThat(findings[1].description)
      .isEqualTo(
        "Lab test failed on 16 KB page size device: dlopen failed: alignment error in libnative.so. Recompile native libraries with 16 KB alignment support."
      )
    assertThat(findings[1].details).isEqualTo(FindingDetails.EMPTY)
    assertThat(findings[1].affectedScopes).containsExactly(AffectedScope.Artifact("102"))
  }

  @Test
  fun testFetchFindings_AppOptimization(): Unit = runBlocking {
    val responseProto =
      ComputeFindingsResponse.newBuilder()
        .setChecksState(ChecksState.newBuilder().setCompletionState(ChecksState.CompletionState.COMPLETE))
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/r8-not-enabled")
            .setFindingType(ProtoFinding.Type.APP_OPTIMIZATION_NOT_ENABLED)
            .setFindingSeverity(ProtoFinding.Severity.WARNING)
            .addInAppLocations(createArtifactLocation("101"))
        )
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/r8-weak")
            .setFindingType(ProtoFinding.Type.APP_OPTIMIZATION_WEAK)
            .setFindingSeverity(ProtoFinding.Severity.WARNING)
            .setFindingDataFromTyped(
              ProtoFindingData.newBuilder()
                .setAppOptimizationWeak(
                  AppOptimizationWeakFindingData.newBuilder()
                    .setCompatibilityMode(true)
                    .setOptimizationIssue(AppOptimizationWeakFindingData.OptimizationFeatureIssue.newBuilder().setLowScorePercent(40))
                    .setResourceShrinkingIssue(AppOptimizationWeakFindingData.ResourceShrinkingIssue.newBuilder().setNotEnabled(true))
                )
            )
            .addInAppLocations(createArtifactLocation("101"))
        )
        .addFindings(
          ProtoFinding.newBuilder()
            .setName("applications/com.example.app/findings/r8-bad-behavior")
            .setFindingType(ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR)
            .setFindingSeverity(ProtoFinding.Severity.SEVERE)
            .setFindingDataFromTyped(
              ProtoFindingData.newBuilder()
                .setAppOptimizationBadBehavior(
                  AppOptimizationBadBehaviorFindingData.newBuilder().setOptimizationScorePercent(12).setShrinkingScorePercent(18)
                )
            )
            .addInAppLocations(createArtifactLocation("102"))
        )
        .build()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(JsonFormat.printer().print(responseProto))

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))
    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(3)

    assertThat(findings[0].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[0].displayName).isEqualTo("App optimization not enabled")
    assertThat(findings[0].details).isEqualTo(FindingDetails.EMPTY)

    assertThat(findings[1].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[1].displayName).isEqualTo("Weak app optimization")
    assertThat(findings[1].description).contains("R8 is running in compatibility mode")
    assertThat(findings[1].description).contains("code optimization score is low (40%)")
    assertThat(findings[1].description).contains("resource shrinking is not enabled")

    assertThat(findings[2].category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(findings[2].displayName).isEqualTo("DEX code optimization below threshold")
    assertThat(findings[2].description).contains("code optimization (12%)")
    assertThat(findings[2].description).contains("code shrinking (18%)")
  }

  /** Fetches a single Large Screens finding of [type] that the server sends with [data]. */
  private suspend fun fetchLargeScreensFinding(type: ProtoFinding.Type, data: ProtoFindingData.Builder): AppFinding {
    val response = ComputeFindingsResponse.newBuilder().addFindings(largeScreensFinding(type, data)).build()
    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(JsonFormat.printer().print(response))
    return (client.fetchFindings(FetchFindingsRequest("com.example.app")) as LoadingState.Ready).value.single()
  }

  @Test
  fun testFetchFindings_LargeScreensLayout(): Unit = runBlocking {
    val finding =
      fetchLargeScreensFinding(
        ProtoFinding.Type.LARGE_SCREENS_LAYOUT,
        ProtoFindingData.newBuilder()
          .setLargeScreensLayout(
            LargeScreensLayoutFindingData.newBuilder()
              .setLayoutIssueType(LargeScreensLayoutFindingData.LayoutIssueType.DOES_NOT_USE_ENTIRE_SCREEN)
              .addEvents(
                LargeScreensVisualEvent.newBuilder()
                  .setDeviceInfo(PROTO_DEVICE)
                  .addCaptures(
                    capture(
                      "https://lh3.googleusercontent.com/layout-screenshot=s0",
                      uiHierarchyUrl = "https://lh3.googleusercontent.com/layout-hierarchy.xml?token=abc&sig=123",
                    )
                  )
                  .addCaptures(capture("https://lh3.googleusercontent.com/layout-screenshot-2"))
              )
          ),
      )

    assertThat(finding.category).isEqualTo(FindingCategory.USER_EXPERIENCE)
    assertThat(finding.displayName).isEqualTo("App does not use the entire screen")
    assertThat(finding.description)
      .isEqualTo("App content does not fill the available screen area. Optimize your layouts for tablets, foldables, and desktop devices.")
    assertThat(finding.details.occurrences)
      .containsExactly(
        FindingOccurrence(
          deviceInfo = DEVICE,
          visualEvidences =
            listOf(
              VisualEvidence(
                url = "https://lh3.googleusercontent.com/layout-screenshot=s0",
                uiHierarchyUrl = "https://lh3.googleusercontent.com/layout-hierarchy.xml?token=abc&sig=123",
              ),
              VisualEvidence(url = "https://lh3.googleusercontent.com/layout-screenshot-2"),
            ),
        )
      )
    // The JSON payload keeps asset URLs unescaped ('=' is not written as \u003d) so they match VisualEvidence.
    assertThat(finding.rawFindingJson).contains("\"https://lh3.googleusercontent.com/layout-screenshot=s0\"")
    assertThat(finding.rawFindingJson).contains("https://lh3.googleusercontent.com/layout-hierarchy.xml?token=abc&sig=123")
  }

  @Test
  fun testFetchFindings_LargeScreensCamera(): Unit = runBlocking {
    val event = LargeScreensVisualEvent.newBuilder().setDeviceInfo(PROTO_DEVICE).addCaptures(capture("https://example.com/camera.png"))
    val dataByType =
      mapOf(
        ProtoFinding.Type.LARGE_SCREENS_CAMERA_STRETCHED to
          ProtoFindingData.newBuilder()
            .setLargeScreensCameraStretched(LargeScreensCameraStretchedFindingData.newBuilder().addEvents(event)),
        ProtoFinding.Type.LARGE_SCREENS_CAMERA_SIDEWAYS to
          ProtoFindingData.newBuilder().setLargeScreensCameraSideways(LargeScreensCameraSidewaysFindingData.newBuilder().addEvents(event)),
      )

    for ((type, data) in dataByType) {
      val finding = fetchLargeScreensFinding(type, data)

      assertWithMessage(type.name).that(finding.category).isEqualTo(FindingCategory.USER_EXPERIENCE)
      assertWithMessage(type.name)
        .that(finding.details.occurrences)
        .containsExactly(
          FindingOccurrence(deviceInfo = DEVICE, visualEvidences = listOf(VisualEvidence(url = "https://example.com/camera.png")))
        )
    }
  }

  @Test
  fun testFetchFindings_LargeScreensContinuity(): Unit = runBlocking {
    val finding =
      fetchLargeScreensFinding(
        ProtoFinding.Type.LARGE_SCREENS_CONTINUITY,
        ProtoFindingData.newBuilder()
          .setLargeScreensContinuity(
            LargeScreensContinuityFindingData.newBuilder()
              .setStateLossType(StateLossType.SELECTION)
              .addEvents(
                ContinuityEvent.newBuilder()
                  .setDeviceInfo(PROTO_DEVICE)
                  .addSteps(
                    ContinuityStep.newBuilder()
                      .setCapture(capture("https://example.com/folded.png", uiHierarchyUrl = "https://example.com/folded.xml"))
                  )
                  .addSteps(
                    ContinuityStep.newBuilder()
                      .setConfigChange(ContinuityStep.ConfigChange.UNFOLD)
                      .setCapture(capture("https://example.com/unfolded.png"))
                  )
              )
          ),
      )

    assertThat(finding.category).isEqualTo(FindingCategory.USER_EXPERIENCE)
    assertThat(finding.displayName).isEqualTo("Selection lost on configuration change")
    assertThat(finding.details.occurrences)
      .containsExactly(
        FindingOccurrence(
          deviceInfo = DEVICE,
          visualEvidences =
            listOf(
              VisualEvidence(
                url = "https://example.com/folded.png",
                label = "1. Initial screen",
                uiHierarchyUrl = "https://example.com/folded.xml",
              ),
              VisualEvidence(url = "https://example.com/unfolded.png", label = "2. After unfolding (Issue detected)", highlighted = true),
            ),
        )
      )
  }

  @Test
  fun testFetchFindings_LargeScreensCrash(): Unit = runBlocking {
    val finding =
      fetchLargeScreensFinding(
        ProtoFinding.Type.LARGE_SCREENS_CRASH,
        ProtoFindingData.newBuilder()
          .setLargeScreensCrash(
            LargeScreensCrashFindingData.newBuilder()
              .addEvents(
                LargeScreensCrashFindingData.CrashEvent.newBuilder()
                  .setStackTrace("java.lang.IllegalStateException: Crash on fold")
                  .setDeviceInfo(PROTO_DEVICE)
              )
          ),
      )

    assertThat(finding.category).isEqualTo(FindingCategory.TECHNICAL_QUALITY)
    assertThat(finding.displayName).isEqualTo("App crash on large screens")
    assertThat(finding.details.occurrences)
      .containsExactly(
        FindingOccurrence(deviceInfo = DEVICE, stackTrace = StackTrace(raw = "java.lang.IllegalStateException: Crash on fold"))
      )
  }

  @Test
  fun testToDomain_continuityStepLabelsAndHighlight() {
    fun step(change: ContinuityStep.ConfigChange, url: String) =
      ContinuityStep.newBuilder().setConfigChange(change).setCapture(LargeScreensScreenCapture.newBuilder().setScreenshotUrl(url))

    val finding =
      ProtoFinding.newBuilder()
        .setName("applications/com.example.app/findings/ls-continuity-steps")
        .setFindingType(ProtoFinding.Type.LARGE_SCREENS_CONTINUITY)
        .setFindingDataFromTyped(
          ProtoFindingData.newBuilder()
            .setLargeScreensContinuity(
              LargeScreensContinuityFindingData.newBuilder()
                .addEvents(
                  ContinuityEvent.newBuilder()
                    .addSteps(
                      ContinuityStep.newBuilder()
                        .setCapture(LargeScreensScreenCapture.newBuilder().setScreenshotUrl("https://example.com/0"))
                    )
                    .addSteps(step(ContinuityStep.ConfigChange.FOLD, "https://example.com/1"))
                    .addSteps(step(ContinuityStep.ConfigChange.ROTATE, "https://example.com/2"))
                    .addSteps(step(ContinuityStep.ConfigChange.RESIZE, "https://example.com/3"))
                    .addSteps(step(ContinuityStep.ConfigChange.CONFIG_CHANGE_UNSPECIFIED, "https://example.com/4"))
                )
            )
        )
        .build()
        .toDomain()

    assertThat(finding.details.occurrences.single().visualEvidences)
      .containsExactly(
        VisualEvidence(url = "https://example.com/0", label = "1. Initial screen"),
        VisualEvidence(url = "https://example.com/1", label = "2. After folding"),
        VisualEvidence(url = "https://example.com/2", label = "3. After rotating"),
        VisualEvidence(url = "https://example.com/3", label = "4. After resizing"),
        VisualEvidence(url = "https://example.com/4", label = "5. After configuration change (Issue detected)", highlighted = true),
      )
      .inOrder()
  }

  @Test
  fun testToDomain_emptyDeviceInfoAndMissingSdkVersion() {
    val finding =
      ProtoFinding.newBuilder()
        .setName("applications/com.example.app/findings/ls-device-edge-cases")
        .setFindingType(ProtoFinding.Type.LARGE_SCREENS_LAYOUT)
        .setFindingDataFromTyped(
          ProtoFindingData.newBuilder()
            .setLargeScreensLayout(
              LargeScreensLayoutFindingData.newBuilder()
                // Device without optional android_sdk_version -> androidSdkVersion is null.
                .addEvents(
                  LargeScreensVisualEvent.newBuilder()
                    .setDeviceInfo(
                      ProtoLargeScreensDeviceInfo.newBuilder()
                        .setDeviceBrand("google")
                        .setDeviceModel("pixel_tablet")
                        .setAndroidVersion("15")
                    )
                    .addCaptures(LargeScreensScreenCapture.newBuilder().setScreenshotUrl("https://example.com/1.png"))
                )
                // Empty device_info with a capture -> occurrence kept with deviceInfo = null.
                .addEvents(
                  LargeScreensVisualEvent.newBuilder()
                    .setDeviceInfo(ProtoLargeScreensDeviceInfo.getDefaultInstance())
                    .addCaptures(LargeScreensScreenCapture.newBuilder().setScreenshotUrl("https://example.com/2.png"))
                )
                // Empty device_info with no captures -> empty occurrence is filtered out.
                .addEvents(LargeScreensVisualEvent.newBuilder().setDeviceInfo(ProtoLargeScreensDeviceInfo.getDefaultInstance()))
            )
        )
        .build()
        .toDomain()

    assertThat(finding.details.occurrences)
      .containsExactly(
        FindingOccurrence(
          deviceInfo =
            DeviceInfo(
              deviceBrandName = "google",
              deviceModel = "pixel_tablet",
              androidVersion = "15",
              androidSdkVersion = null,
            ),
          visualEvidences = listOf(VisualEvidence(url = "https://example.com/1.png")),
        ),
        FindingOccurrence(
          deviceInfo = null,
          visualEvidences = listOf(VisualEvidence(url = "https://example.com/2.png")),
        ),
      )
      .inOrder()
  }

  @Test
  fun testToDomain_largeScreensEventsWithMissingParts() {
    val layout =
      largeScreensFinding(
          ProtoFinding.Type.LARGE_SCREENS_LAYOUT,
          ProtoFindingData.newBuilder()
            .setLargeScreensLayout(
              LargeScreensLayoutFindingData.newBuilder()
                // A capture without a screenshot URL is left out.
                .addEvents(
                  LargeScreensVisualEvent.newBuilder()
                    .setDeviceInfo(PROTO_DEVICE)
                    .addCaptures(LargeScreensScreenCapture.newBuilder().setUiHierarchyDownloadUrl("https://example.com/0.xml"))
                    .addCaptures(capture("https://example.com/1.png"))
                )
                // An event with only a device is kept.
                .addEvents(LargeScreensVisualEvent.newBuilder().setDeviceInfo(PROTO_DEVICE))
            ),
        )
        .build()
        .toDomain()

    assertThat(layout.details.occurrences)
      .containsExactly(
        FindingOccurrence(deviceInfo = DEVICE, visualEvidences = listOf(VisualEvidence(url = "https://example.com/1.png"))),
        FindingOccurrence(deviceInfo = DEVICE),
      )
      .inOrder()

    val crash =
      largeScreensFinding(
          ProtoFinding.Type.LARGE_SCREENS_CRASH,
          ProtoFindingData.newBuilder()
            .setLargeScreensCrash(
              LargeScreensCrashFindingData.newBuilder()
                // A crash without a stack trace is kept for its device, and one without a device for its stack trace.
                .addEvents(LargeScreensCrashFindingData.CrashEvent.newBuilder().setDeviceInfo(PROTO_DEVICE))
                .addEvents(LargeScreensCrashFindingData.CrashEvent.newBuilder().setStackTrace("java.lang.IllegalStateException: boom"))
                // An event with neither is left out.
                .addEvents(LargeScreensCrashFindingData.CrashEvent.getDefaultInstance())
            ),
        )
        .build()
        .toDomain()

    assertThat(crash.details.occurrences)
      .containsExactly(
        FindingOccurrence(deviceInfo = DEVICE),
        FindingOccurrence(stackTrace = StackTrace(raw = "java.lang.IllegalStateException: boom")),
      )
      .inOrder()
  }

  @Test
  fun testFetchFindings_LargeScreensFindingDataJson(): Unit = runBlocking {
    // The JSON is written as the Play Developer API documents finding_data for this type, and not made from the typed messages.
    val jsonResponse =
      """
      {
        "findings": [
          {
            "name": "applications/com.example.app/findings/layout",
            "findingType": "LARGE_SCREENS_LAYOUT",
            "findingSeverity": "WARNING",
            "findingData": {
              "layoutIssueType": "OVERLAPPING",
              "events": [
                {
                  "deviceInfo": { "deviceBrand": "google", "deviceModel": "pixel_tablet", "androidVersion": "15", "androidSdkVersion": 35 },
                  "captures": [
                    { "screenshotUrl": "https://example.com/1.png", "uiHierarchyDownloadUrl": "https://example.com/1.xml" },
                    { "screenshotUrl": "https://example.com/2.png" }
                  ]
                }
              ]
            }
          }
        ]
      }
      """
        .trimIndent()
    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(jsonResponse)

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    val finding = (result as LoadingState.Ready).value.single()
    assertThat(finding.displayName).isEqualTo("UI components overlap each other")
    assertThat(finding.details.occurrences)
      .containsExactly(
        FindingOccurrence(
          deviceInfo = DeviceInfo(deviceBrandName = "google", deviceModel = "pixel_tablet", androidVersion = "15", androidSdkVersion = 35),
          visualEvidences =
            listOf(
              VisualEvidence(url = "https://example.com/1.png", uiHierarchyUrl = "https://example.com/1.xml"),
              VisualEvidence(url = "https://example.com/2.png"),
            ),
        )
      )
  }

  @Test
  fun testFetchFindings_LargeScreensFindingDataJsonWithUnknownEnumValues(): Unit = runBlocking {
    // The enums of the Large Screens data can get new values. A value that Studio's compiled proto does not have is read as not set, and
    // the events are still kept.
    val jsonResponse =
      """
      {
        "findings": [
          {
            "name": "applications/com.example.app/findings/layout",
            "findingType": "LARGE_SCREENS_LAYOUT",
            "findingSeverity": "WARNING",
            "findingData": {
              "layoutIssueType": "SOME_FUTURE_TYPE",
              "events": [ { "captures": [ { "screenshotUrl": "https://example.com/layout.png" } ] } ]
            }
          },
          {
            "name": "applications/com.example.app/findings/continuity",
            "findingType": "LARGE_SCREENS_CONTINUITY",
            "findingSeverity": "WARNING",
            "findingData": {
              "stateLossType": "SOME_FUTURE_TYPE",
              "events": [
                {
                  "steps": [
                    { "capture": { "screenshotUrl": "https://example.com/0.png" } },
                    { "configChange": "SOME_FUTURE_CHANGE", "capture": { "screenshotUrl": "https://example.com/1.png" } },
                    { "configChange": "FOLD", "capture": { "screenshotUrl": "https://example.com/2.png" } }
                  ]
                }
              ]
            }
          }
        ]
      }
      """
        .trimIndent()
    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(jsonResponse)

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    val (layout, continuity) = (result as LoadingState.Ready).value
    assertThat(layout.displayName).isEqualTo("Large screens layout issue")
    assertThat(layout.details.occurrences)
      .containsExactly(FindingOccurrence(visualEvidences = listOf(VisualEvidence(url = "https://example.com/layout.png"))))
    assertThat(continuity.displayName).isEqualTo("Large screens continuity issue")
    assertThat(continuity.details.occurrences.single().visualEvidences)
      .containsExactly(
        VisualEvidence(url = "https://example.com/0.png", label = "1. Initial screen"),
        VisualEvidence(url = "https://example.com/1.png", label = "2. After configuration change"),
        VisualEvidence(url = "https://example.com/2.png", label = "3. After folding (Issue detected)", highlighted = true),
      )
      .inOrder()
  }

  @Test
  fun testFetchFindings_Non200() = runBlocking {
    val mockResponse = mock(HttpResponse::class.java)
    whenever(mockResponse.status).thenReturn(HttpStatusCode.InternalServerError)
    val mockException = object : ResponseException(mockResponse, "Internal Server Error") {}
    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenThrow(mockException)

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    assertThat(result).isInstanceOf(LoadingState.NetworkFailure::class.java)
    val failure = result as LoadingState.NetworkFailure
    assertThat(failure.message).contains("500")
  }

  @Test
  fun testFetchFindings_NetworkError() = runBlocking {
    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenThrow(IOException("Network down"))

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    assertThat(result).isInstanceOf(LoadingState.NetworkFailure::class.java)
    val failure = result as LoadingState.NetworkFailure
    assertThat(failure.cause).isInstanceOf(IOException::class.java)
  }

  @Test
  fun testFetchFindings_ReadsFindingDataObject(): Unit = runBlocking {
    val jsonResponse =
      """
      {
        "findings": [
          {
            "name": "applications/com.example.app/findings/object",
            "findingType": "EDGE_TO_EDGE_COMPAT",
            "findingSeverity": "WARNING",
            "findingData": { "reviewMessage": "From the object", "futureKey": "ignored" }
          },
          {
            "name": "applications/com.example.app/findings/unreadable-object",
            "findingType": "EDGE_TO_EDGE_COMPAT",
            "findingSeverity": "WARNING",
            "findingData": { "reviewMessage": { "unexpected": "object" } }
          }
        ]
      }
      """
        .trimIndent()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(jsonResponse)

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(2)
    val descriptionWithoutData = "Your app does not support edge-to-edge display properly."

    // The object is read as the data of the finding's type, ignoring keys that Studio does not know.
    assertThat(findings[0].description).isEqualTo("From the object")

    // A finding is shown without its data if Studio cannot read the object.
    assertThat(findings[1].description).startsWith(descriptionWithoutData)
  }

  @Test
  fun testFetchFindings_UnknownTypePreserved() = runBlocking {
    val jsonResponse =
      """
      {
        "findings": [
          {
            "name": "applications/com.example.app/findings/1",
            "findingType": "NEW_UNKNOWN_TYPE",
            "findingSeverity": "INFO",
            "findingData": {
              "someNewData": {
                "someKey": "someValue"
              }
            }
          }
        ]
      }
      """
        .trimIndent()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(jsonResponse)

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(1)
    val finding = findings[0]
    assertThat(finding.name).isEqualTo("applications/com.example.app/findings/1")
    assertThat(finding.category).isEqualTo(FindingCategory.OTHER)
    assertThat(finding.displayName).isEqualTo("Unknown Finding")
    assertThat(finding.details).isEqualTo(FindingDetails.EMPTY)
    // The JSON payload is the finding as sent by the server, so data unknown to Studio's compiled proto is kept for AI context.
    assertThat(finding.rawFindingJson).contains("\"findingType\":\"NEW_UNKNOWN_TYPE\"")
    assertThat(finding.rawFindingJson).contains("\"someNewData\":{\"someKey\":\"someValue\"}")
  }

  @Test
  fun testFetchFindings_MalformedResponseRobustness() = runBlocking {
    val jsonResponse =
      """
      {
        "findings": [
          {
            "findingType": "TYPE_UNSPECIFIED",
            "findingSeverity": "SEVERITY_UNSPECIFIED"
          }
        ]
      }
      """
        .trimIndent()

    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(jsonResponse)

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    assertThat(result).isInstanceOf(LoadingState.Ready::class.java)
    val findings = (result as LoadingState.Ready).value
    assertThat(findings).hasSize(1)
    val finding = findings[0]
    assertThat(finding.name).isEmpty()
    assertThat(finding.category).isEqualTo(FindingCategory.OTHER)
    assertThat(finding.severity).isEqualTo(FindingSeverity.INFO)
    assertThat(finding.details).isEqualTo(FindingDetails.EMPTY)
    assertThat(finding.affectedScopes).isEmpty()
  }

  @Test
  fun testFetchFindings_KnownTypeWithUnknownFields(): Unit = runBlocking {
    val jsonResponse =
      """
      {
        "findings": [
          {
            "name": "applications/com.example.app/findings/1",
            "findingType": "EDGE_TO_EDGE_COMPAT",
            "findingSeverity": "WARNING",
            "futureField": { "key": "value" },
            "findingData": { "reviewMessage": "Review message", "futureKey": "future value" }
          }
        ]
      }
      """
        .trimIndent()
    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(jsonResponse)

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    val finding = (result as LoadingState.Ready).value.single()
    // What Studio knows of the finding is shown, and what it does not know is kept in the JSON for Ask AI.
    assertThat(finding.severity).isEqualTo(FindingSeverity.WARNING)
    assertThat(finding.description).isEqualTo("Review message")
    assertThat(finding.rawFindingJson).contains("\"futureField\":{\"key\":\"value\"}")
    assertThat(finding.rawFindingJson).contains("\"futureKey\":\"future value\"")
  }

  @Test
  fun testFetchFindings_DeprecatedFieldsAreLeftOutOfRawJson(): Unit = runBlocking {
    val jsonResponse =
      """
      {
        "findings": [
          {
            "name": "applications/com.example.app/findings/1",
            "findingType": "EDGE_TO_EDGE_COMPAT",
            "findingSeverity": "WARNING",
            "deprecatedFindingData": { "edgeToEdgeCompat": { "reviewMessage": "Review message" } },
            "findingData": { "reviewMessage": "Review message" }
          }
        ]
      }
      """
        .trimIndent()
    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(jsonResponse)

    val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

    val finding = (result as LoadingState.Ready).value.single()
    assertThat(finding.description).isEqualTo("Review message")
    assertThat(finding.rawFindingJson)
      .isEqualTo(
        """{"name":"applications/com.example.app/findings/1","findingType":"EDGE_TO_EDGE_COMPAT","findingSeverity":"WARNING",""" +
          """"findingData":{"reviewMessage":"Review message"}}"""
      )
  }

  @Test
  fun testFetchFindings_NoFindings(): Unit = runBlocking {
    // The server leaves out the findings field when there are no findings.
    for (responseBody in listOf("{}", """{ "checksState": {} }""", """{ "findings": null }""", """{ "findings": [] }""")) {
      whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(responseBody)

      val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

      assertWithMessage(responseBody).that(result).isEqualTo(LoadingState.Ready(emptyList<AppFinding>()))
    }
  }

  @Test
  fun testFetchFindings_UnreadableResponse(): Unit = runBlocking {
    val responseBodies =
      listOf(
        "not JSON",
        "",
        "[]",
        """{ "findings": {} }""",
        """{ "findings": [null] }""",
        // A finding that is JSON, but cannot be read as the proto.
        """{ "findings": [{ "findingData": "not an object" }] }""",
      )
    for (responseBody in responseBodies) {
      whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn(responseBody)

      val result = client.fetchFindings(FetchFindingsRequest("com.example.app"))

      // A response that cannot be read is not reported as a network failure.
      assertWithMessage(responseBody).that(result).isInstanceOf(LoadingState.UnknownFailure::class.java)
    }
  }

  @Test
  fun testFetchFindings_WithFilters() = runBlocking {
    whenever(mockPlayClient.fetchFindings(any(), anyOrNull())).thenReturn("""{ "findings": [] }""")

    val filters = FindingsFilters(severities = setOf(FindingSeverity.WARNING))
    client.fetchFindings(FetchFindingsRequest("com.example.app", filters))

    val filterCaptor = ArgumentCaptor.forClass(String::class.java)
    verify(mockPlayClient).fetchFindings(eq("com.example.app"), filterCaptor.capture())
    assertThat(filterCaptor.value).isEqualTo("(finding_severity = \"WARNING\")")
  }
}

private fun createDrmFinding(
  name: String,
  severity: ProtoFinding.Severity,
  packageName: String = "com.bad.sdk",
  displayName: String = "Bad SDK",
  version: String = "1.0",
  recommendedVersion: String? = null,
  learnMoreUrl: String? = null,
  inAppLocations: List<ProtoInAppLocation> = emptyList(),
): ProtoFinding {
  val drmDataBuilder =
    DrmAppCompatFindingData.newBuilder().apply {
      drmPackageName = packageName
      drmDisplayName = displayName
      drmVersion = version
      recommendedVersion?.let { recommendedDrmVersion = it }
      learnMoreUrl?.let { this.learnMoreUrl = it }
    }

  return ProtoFinding.newBuilder()
    .apply {
      setName(name)
      setFindingType(ProtoFinding.Type.DRM_APP_COMPAT)
      setFindingSeverity(severity)
      setFindingDataFromTyped(ProtoFindingData.newBuilder().setDrmAppCompat(drmDataBuilder))
      addAllInAppLocations(inAppLocations)
    }
    .build()
}

private fun createArtifactLocation(versionCode: String): ProtoInAppLocation {
  return ProtoInAppLocation.newBuilder().setArtifact(ProtoInAppLocation.Artifact.newBuilder().setVersionCode(versionCode.toLong())).build()
}

private fun createReleaseLocation(releaseName: String): ProtoInAppLocation {
  return ProtoInAppLocation.newBuilder().setRelease(ProtoInAppLocation.Release.newBuilder().setDisplayName(releaseName)).build()
}

private val PROTO_DEVICE: ProtoLargeScreensDeviceInfo =
  ProtoLargeScreensDeviceInfo.newBuilder()
    .setDeviceBrand("samsung")
    .setDeviceModel("sm-f946b")
    .setAndroidVersion("14")
    .setAndroidSdkVersion(34)
    .build()

/** [PROTO_DEVICE] in the client model. */
private val DEVICE = DeviceInfo(deviceBrandName = "samsung", deviceModel = "sm-f946b", androidVersion = "14", androidSdkVersion = 34)

private fun largeScreensFinding(type: ProtoFinding.Type, data: ProtoFindingData.Builder): ProtoFinding.Builder =
  ProtoFinding.newBuilder()
    .setName("applications/com.example.app/findings/large-screens")
    .setFindingType(type)
    .setFindingSeverity(ProtoFinding.Severity.WARNING)
    .setFindingDataFromTyped(data)

private fun capture(screenshotUrl: String, uiHierarchyUrl: String? = null): LargeScreensScreenCapture.Builder =
  LargeScreensScreenCapture.newBuilder().setScreenshotUrl(screenshotUrl).apply { uiHierarchyUrl?.let { setUiHierarchyDownloadUrl(it) } }

/** Converts this finding the way the client converts a finding from the server: from its JSON. */
private fun ProtoFinding.toDomain(): AppFinding = toFindingJson().toDomain()
