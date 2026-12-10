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
import com.android.tools.idea.findings.model.AffectedScope
import com.android.tools.idea.findings.model.FindingCategory
import com.android.tools.idea.findings.model.FindingDetails
import com.android.tools.idea.findings.model.FindingSeverity
import com.android.tools.idea.insights.LoadingState
import com.google.common.truth.Truth.assertThat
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
    assertThat(finding1.jsonPayload).contains("\"drmPackageName\":\"com.bad.sdk\"")
    assertThat(finding1.jsonPayload).contains("\"recommendedDrmVersion\":\"1.1\"")
    // JSON payload keeps URLs unescaped ('=' and '&' are not written as \u003d / \u0026).
    assertThat(finding1.jsonPayload).contains("\"learnMoreUrl\":\"https://example.com/drm?token=abc&sig=123\"")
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
    assertThat(findings[0].jsonPayload).contains("\"reviewMessage\":\"Draw edge to edge\"")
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
