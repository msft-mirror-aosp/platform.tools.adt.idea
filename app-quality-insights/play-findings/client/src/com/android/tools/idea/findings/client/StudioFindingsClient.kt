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
import com.android.tools.findings.client.PlayFindingsEndpoints
import com.android.tools.idea.findings.model.AffectedScope
import com.android.tools.idea.findings.model.AppFinding
import com.android.tools.idea.findings.model.FindingDetails
import com.android.tools.idea.findings.model.getFindingDescription
import com.android.tools.idea.findings.model.getFindingDisplayName
import com.android.tools.idea.findings.model.toDomain
import com.android.tools.idea.findings.model.toFindingCategory
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.insights.LoadingState
import com.google.gct.login2.fstLoginFeature
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.google.play.androidpublisher.v3.ComputeFindingsResponse as ProtoComputeFindingsResponse
import com.google.play.developer.findings.v2main.Finding as ProtoFinding
import com.google.play.developer.findings.v2main.FindingData as ProtoFindingData
import com.google.play.developer.findings.v2main.InAppLocation as ProtoInAppLocation
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.Message
import com.google.protobuf.util.JsonFormat
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.Disposer
import io.ktor.client.plugins.ResponseException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val LOG = Logger.getInstance(StudioFindingsClient::class.java)

/** Serializes JSON without HTML escaping, so characters such as '=' in URLs are not written as `\u003d`. */
private val UNESCAPED_GSON = GsonBuilder().disableHtmlEscaping().create()

/** Reads JSON into a proto, skipping the fields that Studio's compiled proto does not have. */
private val JSON_PARSER = JsonFormat.parser().ignoringUnknownFields()

/** Writes a proto as JSON on one line. */
private val JSON_PRINTER = JsonFormat.printer().omittingInsignificantWhitespace()

val StudioFlags.PlayFindingsEndpoint.url: String
  get() =
    when (this) {
      StudioFlags.PlayFindingsEndpoint.PRODUCTION -> PlayFindingsEndpoints.PRODUCTION
      StudioFlags.PlayFindingsEndpoint.STAGING -> PlayFindingsEndpoints.STAGING
    }

/**
 * Production implementation of [FindingsClient] that communicates with the Play Developer API over HTTP.
 *
 * Delegates the actual HTTP call to [PlayFindingsClient] and handles parsing and mapping to domain models.
 */
class StudioFindingsClient(private val playClient: PlayFindingsClient, parentDisposable: Disposable) : FindingsClient {

  init {
    Disposer.register(parentDisposable) { playClient.close() }
  }

  companion object {
    /** Creates a production [StudioFindingsClient] by instantiating the underlying [PlayFindingsClient]. */
    fun create(parentDisposable: Disposable): StudioFindingsClient =
      StudioFindingsClient(
        playClient =
          PlayFindingsClient(baseUrl = StudioFlags.PLAY_FINDINGS_ENDPOINT.get().url, tokenProvider = { fstLoginFeature.oAuthToken() }),
        parentDisposable = parentDisposable,
      )
  }

  /** Fetches the findings for the specified application package from the Play Console. Logs any unknown finding types encountered. */
  override suspend fun fetchFindings(request: FetchFindingsRequest): LoadingState.Done<List<AppFinding>> {
    val filterStr = request.filters.toFilterString()

    return withContext(Dispatchers.IO) {
      try {
        val responseBody = playClient.fetchFindings(request.packageName, filterStr.takeIf { it.isNotEmpty() })
        val builder = ProtoComputeFindingsResponse.newBuilder()
        JSON_PARSER.merge(responseBody, builder)
        val responseProto = builder.build()

        val findings = responseProto.findingsList.map { protoFinding -> protoFinding.toDomain() }

        LoadingState.Ready(findings)
      } catch (e: ResponseException) {
        // TODO(b/517599039): Narrow down error categorization and map to more specific LoadingState.Failure subclasses (e.g. Unauthorized,
        // PermissionDenied, ServerFailure) based on the HTTP status code for better error handling and display.
        LoadingState.NetworkFailure("Failed to fetch findings: ${e.response.status.value} ${e.message}", e)
      } catch (e: IOException) {
        // TODO(b/517599039): Handle TokenResponseException to return LoadingState.Unauthorized if token fetching/refresh fails.
        LoadingState.NetworkFailure("Network error fetching findings", e)
      } catch (e: Exception) {
        LoadingState.UnknownFailure("Unknown error fetching findings", e)
      }
    }
  }
}

/**
 * Returns the data of this finding as a typed [ProtoFindingData], or `null` if the finding has no data, its type has no typed message, or
 * the data cannot be read.
 *
 * `finding_data` is the JSON of the typed message for the finding's type, so it is parsed into that message. Keys that the message does not
 * have are ignored.
 */
private fun ProtoFinding.toTypedFindingData(): ProtoFindingData? {
  if (!hasFindingData()) return null
  val dataBuilder = ProtoFindingData.newBuilder()
  // The builder of the typed message for each finding type. The types in the last branch have no data, or are not known to Studio.
  val messageBuilder: Message.Builder =
    when (findingType) {
      ProtoFinding.Type.DRM_APP_COMPAT -> dataBuilder.drmAppCompatBuilder
      ProtoFinding.Type.EDGE_TO_EDGE_COMPAT -> dataBuilder.edgeToEdgeCompatBuilder
      ProtoFinding.Type.VITALS_ANOMALY -> dataBuilder.vitalsAnomalyBuilder
      ProtoFinding.Type.VITALS_BAD_BEHAVIOR -> dataBuilder.vitalsBadBehaviorBuilder
      ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR -> dataBuilder.vitalsDeviceBadBehaviorBuilder
      ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY -> dataBuilder.labCrashNoTelemetryBuilder
      ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB -> dataBuilder.labCrashSixteenKbBuilder
      ProtoFinding.Type.APP_OPTIMIZATION_WEAK -> dataBuilder.appOptimizationWeakBuilder
      ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR -> dataBuilder.appOptimizationBadBehaviorBuilder
      ProtoFinding.Type.LARGE_SCREENS_LAYOUT -> dataBuilder.largeScreensLayoutBuilder
      ProtoFinding.Type.LARGE_SCREENS_CAMERA_STRETCHED -> dataBuilder.largeScreensCameraStretchedBuilder
      ProtoFinding.Type.LARGE_SCREENS_CAMERA_SIDEWAYS -> dataBuilder.largeScreensCameraSidewaysBuilder
      ProtoFinding.Type.LARGE_SCREENS_CONTINUITY -> dataBuilder.largeScreensContinuityBuilder
      ProtoFinding.Type.LARGE_SCREENS_CRASH -> dataBuilder.largeScreensCrashBuilder
      ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION,
      ProtoFinding.Type.APP_OPTIMIZATION_NOT_ENABLED,
      ProtoFinding.Type.TYPE_UNSPECIFIED,
      ProtoFinding.Type.UNRECOGNIZED -> return null
    }
  return try {
    JSON_PARSER.merge(JSON_PRINTER.print(findingData), messageBuilder)
    dataBuilder.build()
  } catch (e: InvalidProtocolBufferException) {
    LOG.warn("Failed to read the data of finding $name of type $findingType", e)
    null
  }
}

/**
 * Converts a Protobuf [ProtoFinding] to its domain [AppFinding] counterpart.
 *
 * The display name, description and details of the finding are made from its `finding_data`.
 */
internal fun ProtoFinding.toDomain(): AppFinding {
  val typedData = toTypedFindingData()
  // TODO(b/517599039): Because the HTTP response is parsed into ProtoComputeFindingsResponse with
  //  ignoringUnknownFields(), re-serializing ProtoFinding here drops any new fields not yet in
  //  Studio's compiled proto. Revisit how to better support forward-compatibility for new API
  //  finding types/details.
  val jsonPayload = runCatching {
    val json = JSON_PRINTER.print(this)
    // Protobuf's JSON printer HTML-escapes characters such as '=' (as \u003d); re-serialize without that escaping so asset URLs
    // (e.g. screenshot URLs ending in "=s0") stay intact and readable in prompts.
    UNESCAPED_GSON.toJson(JsonParser.parseString(json))
  }
    .getOrDefault("")

  return AppFinding(
    name = name,
    category = findingType.toFindingCategory(),
    severity = findingSeverity.toDomain(),
    displayName = getFindingDisplayName(findingType, typedData),
    description = getFindingDescription(findingType, typedData) ?: "",
    affectedScopes = inAppLocationsList.mapNotNull { it.toDomain() },
    details = typedData?.toFindingDetails() ?: FindingDetails.EMPTY,
    jsonPayload = jsonPayload,
  )
}

private fun ProtoFindingData.toFindingDetails(): FindingDetails {
  // TODO(b/579509763): Populate FindingDetails for Vitals findings (VITALS_ANOMALY, VITALS_BAD_BEHAVIOR,
  //  VITALS_DEVICE_BAD_BEHAVIOR) to either fetch device breakdowns and top crash/ANR stack traces via the
  //  Play Developer Reporting API, or navigate the user to the Android Vitals tab with matching filters.
  return FindingDetails.EMPTY
}

private fun ProtoInAppLocation.toDomain(): AffectedScope? =
  when (locationTypeCase) {
    // A version code that is not set reads as 0, which is not a version code.
    ProtoInAppLocation.LocationTypeCase.ARTIFACT -> artifact.versionCode.takeIf { it > 0 }?.let { AffectedScope.Artifact(it.toString()) }
    ProtoInAppLocation.LocationTypeCase.RELEASE -> AffectedScope.Release(release.displayName)
    else -> {
      LOG.warn("Encountered unknown location type: $locationTypeCase")
      null
    }
  }
