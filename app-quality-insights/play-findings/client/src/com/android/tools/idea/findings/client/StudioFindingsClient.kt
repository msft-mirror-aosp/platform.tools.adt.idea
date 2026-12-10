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
import com.android.tools.idea.findings.model.DeviceInfo
import com.android.tools.idea.findings.model.FindingDetails
import com.android.tools.idea.findings.model.FindingOccurrence
import com.android.tools.idea.findings.model.StackTrace
import com.android.tools.idea.findings.model.VisualEvidence
import com.android.tools.idea.findings.model.getFindingDescription
import com.android.tools.idea.findings.model.getFindingDisplayName
import com.android.tools.idea.findings.model.toDomain
import com.android.tools.idea.findings.model.toFindingCategory
import com.android.tools.idea.findings.proto.AppOptimizationBadBehaviorFindingData
import com.android.tools.idea.findings.proto.AppOptimizationWeakFindingData
import com.android.tools.idea.findings.proto.DrmAppCompatFindingData
import com.android.tools.idea.findings.proto.EdgeToEdgeCompatFindingData
import com.android.tools.idea.findings.proto.LabCrashFindingData
import com.android.tools.idea.findings.proto.LargeScreensCameraFindingData
import com.android.tools.idea.findings.proto.LargeScreensContinuityFindingData
import com.android.tools.idea.findings.proto.LargeScreensContinuityFindingData.ContinuityStep as ProtoContinuityStep
import com.android.tools.idea.findings.proto.LargeScreensCrashFindingData
import com.android.tools.idea.findings.proto.LargeScreensDeviceInfo as ProtoLargeScreensDeviceInfo
import com.android.tools.idea.findings.proto.LargeScreensLayoutFindingData
import com.android.tools.idea.findings.proto.LargeScreensScreenCapture as ProtoLargeScreensScreenCapture
import com.android.tools.idea.findings.proto.LargeScreensVisualEvent as ProtoLargeScreensVisualEvent
import com.android.tools.idea.findings.proto.VitalsAnomalyFindingData
import com.android.tools.idea.findings.proto.VitalsBadBehaviorFindingData
import com.android.tools.idea.findings.proto.VitalsDeviceBadBehaviorFindingData
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.insights.LoadingState
import com.google.gct.login2.fstLoginFeature
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.play.androidpublisher.v3.ComputeFindingsResponse as ProtoComputeFindingsResponse
import com.google.play.developer.findings.v2main.Finding as ProtoFinding
import com.google.protobuf.Descriptors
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
import org.jetbrains.annotations.VisibleForTesting

private val LOG = Logger.getInstance(StudioFindingsClient::class.java)

// JSON names of the proto fields that are read from the response as JSON, taken from the protos so that they follow proto changes.
private val FINDINGS_JSON_NAME = ProtoComputeFindingsResponse.getDescriptor().jsonName(ProtoComputeFindingsResponse.FINDINGS_FIELD_NUMBER)
private val FINDING_NAME_JSON_NAME = ProtoFinding.getDescriptor().jsonName(ProtoFinding.NAME_FIELD_NUMBER)
private val FINDING_LOCATIONS_JSON_NAME = ProtoFinding.getDescriptor().jsonName(ProtoFinding.IN_APP_LOCATIONS_FIELD_NUMBER)

// JSON names of the fields of a finding that are deprecated in the API, taken from the proto so that they follow proto changes.
private val DEPRECATED_FINDING_JSON_NAMES = ProtoFinding.getDescriptor().fields.filter { it.options.deprecated }.map { it.jsonName }

private fun Descriptors.Descriptor.jsonName(fieldNumber: Int): String = findFieldByNumber(fieldNumber).jsonName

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

  /**
   * Fetches findings for the specified application package from the Play Console.
   *
   * Each finding is kept in two forms:
   * - The server JSON, used for grouping duplicates across scopes and passed (with deprecated fields stripped) to Ask AI so fields/types
   *   unknown to Studio's compiled proto are preserved.
   * - The parsed [ProtoFinding], used to render UI fields and affected scopes.
   */
  override suspend fun fetchFindings(request: FetchFindingsRequest): LoadingState.Done<List<AppFinding>> {
    val filterStr = request.filters.toFilterString()

    return withContext(Dispatchers.IO) {
      try {
        val responseBody = playClient.fetchFindings(request.packageName, filterStr.takeIf { it.isNotEmpty() })
        val findings = responseBody.toFindingJsons().toDeduplicatedAppFindings()

        LoadingState.Ready(findings)
      } catch (e: ResponseException) {
        // TODO(b/517599039): Narrow down error categorization and map to more specific LoadingState.Failure subclasses (e.g. Unauthorized,
        // PermissionDenied, ServerFailure) based on the HTTP status code for better error handling and display.
        LoadingState.NetworkFailure("Failed to fetch findings: ${e.response.status.value} ${e.message}", e)
      } catch (e: InvalidProtocolBufferException) {
        // This is an IOException, but a finding that cannot be read as the proto is not a network failure.
        LoadingState.UnknownFailure("Failed to read the findings response", e)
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
 * Splits this ComputeFindings response body into its findings, each as the JSON object that the server sent.
 *
 * The response is read as JSON and not as the generated proto, so that fields and finding types that Studio's compiled proto does not know
 * are kept.
 */
private fun String.toFindingJsons(): List<JsonObject> {
  val findings = JsonParser.parseString(this).asJsonObject.get(FINDINGS_JSON_NAME)
  return if (findings == null || findings.isJsonNull) emptyList() else findings.asJsonArray.map { it.asJsonObject }
}

/**
 * Returns a copy of this finding JSON without fields listed in [deprecatedFieldNames], or this object if none are present.
 *
 * Stripping deprecated fields only from the JSON kept for Ask AI avoids sending duplicate payload data alongside replacement fields while
 * still letting [toProtoFinding] read deprecated fields normally until Studio UI migrates off them.
 */
@VisibleForTesting
internal fun JsonObject.withoutDeprecatedFields(deprecatedFieldNames: Collection<String> = DEPRECATED_FINDING_JSON_NAMES): JsonObject =
  if (deprecatedFieldNames.none(::has)) this else deepCopy().apply { deprecatedFieldNames.forEach(::remove) }

/**
 * Converts finding JSON objects into [AppFinding]s in first-seen order, merging entries whose raw JSON is identical aside from `name` and
 * `inAppLocations`.
 *
 * Comparing raw JSON avoids merging distinct issues that differ only in fields unknown to Studio's proto. Entries without `inAppLocations`
 * are never merged, since app-level findings without locations can be distinct issues with identical JSON.
 */
private fun List<JsonObject>.toDeduplicatedAppFindings(): List<AppFinding> {
  val groups = mutableListOf<MutableList<JsonObject>>()
  val groupsByContent = mutableMapOf<JsonObject, MutableList<JsonObject>>()
  for (finding in this) {
    if (finding.inAppLocations().isEmpty()) {
      groups += mutableListOf(finding)
      continue
    }
    val contentKey =
      finding.deepCopy().apply {
        remove(FINDING_NAME_JSON_NAME)
        remove(FINDING_LOCATIONS_JSON_NAME)
      }
    val existing = groupsByContent[contentKey]
    if (existing != null) {
      existing += finding
    } else {
      val newGroup = mutableListOf(finding)
      groups += newGroup
      groupsByContent[contentKey] = newGroup
    }
  }

  // Keeps the first entry's fields while combining deduplicated affectedScopes (parsed per entry so each release stays paired with its own
  // artifact version codes) and inAppLocations in rawFindingJson.
  fun mergeGroup(group: List<JsonObject>): AppFinding {
    val primary = group.first().toDomain()
    if (group.size == 1) return primary

    val extraScopes = group.drop(1).flatMap { it.toString().toProtoFinding().toAffectedScopes() }
    val mergedLocations = JsonArray().apply { group.flatMap { it.inAppLocations() }.distinct().forEach(::add) }
    val mergedRawJson =
      group.first().deepCopy().apply { add(FINDING_LOCATIONS_JSON_NAME, mergedLocations) }.withoutDeprecatedFields().toString()
    return primary.copy(affectedScopes = (primary.affectedScopes + extraScopes).distinct(), rawFindingJson = mergedRawJson)
  }

  return groups.map(::mergeGroup)
}

private fun JsonObject.inAppLocations(): List<JsonElement> = (get(FINDING_LOCATIONS_JSON_NAME) as? JsonArray)?.toList().orEmpty()

/**
 * Parses this JSON of a single finding into the generated proto.
 *
 * Fields that Studio's compiled proto does not have are ignored, and a finding type that it does not know is not kept.
 */
private fun String.toProtoFinding(): ProtoFinding = ProtoFinding.newBuilder().also { JSON_PARSER.merge(this, it) }.build()

/**
 * Returns the data of this finding as its typed proto [Message], or `null` if the finding has no data, its type has no typed message, or
 * the data cannot be read.
 *
 * `finding_data` is the JSON of the typed message for the finding's type, so it is parsed into that message. Keys that the message does not
 * have are ignored.
 */
private fun ProtoFinding.toTypedFindingData(): Message? {
  if (!hasFindingData()) return null
  // The builder of the typed message for each finding type. The types in the last branch have no data, or are not known to Studio.
  val messageBuilder: Message.Builder =
    when (findingType) {
      ProtoFinding.Type.DRM_APP_COMPAT -> DrmAppCompatFindingData.newBuilder()
      ProtoFinding.Type.EDGE_TO_EDGE_COMPAT -> EdgeToEdgeCompatFindingData.newBuilder()
      ProtoFinding.Type.VITALS_ANOMALY -> VitalsAnomalyFindingData.newBuilder()
      ProtoFinding.Type.VITALS_BAD_BEHAVIOR -> VitalsBadBehaviorFindingData.newBuilder()
      ProtoFinding.Type.VITALS_DEVICE_BAD_BEHAVIOR -> VitalsDeviceBadBehaviorFindingData.newBuilder()
      ProtoFinding.Type.LAB_CRASH_NO_TELEMETRY,
      ProtoFinding.Type.LAB_CRASH_SIXTEEN_KB -> LabCrashFindingData.newBuilder()
      ProtoFinding.Type.APP_OPTIMIZATION_WEAK -> AppOptimizationWeakFindingData.newBuilder()
      ProtoFinding.Type.APP_OPTIMIZATION_BAD_BEHAVIOR -> AppOptimizationBadBehaviorFindingData.newBuilder()
      ProtoFinding.Type.LARGE_SCREENS_LAYOUT -> LargeScreensLayoutFindingData.newBuilder()
      ProtoFinding.Type.LARGE_SCREENS_CAMERA_STRETCHED,
      ProtoFinding.Type.LARGE_SCREENS_CAMERA_SIDEWAYS -> LargeScreensCameraFindingData.newBuilder()
      ProtoFinding.Type.LARGE_SCREENS_CONTINUITY -> LargeScreensContinuityFindingData.newBuilder()
      ProtoFinding.Type.LARGE_SCREENS_CRASH -> LargeScreensCrashFindingData.newBuilder()
      ProtoFinding.Type.SDK_HAS_CRASH_ANNOTATION,
      ProtoFinding.Type.APP_OPTIMIZATION_NOT_ENABLED,
      ProtoFinding.Type.TYPE_UNSPECIFIED,
      ProtoFinding.Type.UNRECOGNIZED -> return null
    }
  return try {
    JSON_PARSER.merge(JSON_PRINTER.print(findingData), messageBuilder)
    messageBuilder.build()
  } catch (e: InvalidProtocolBufferException) {
    LOG.warn("Failed to read the data of finding $name of type $findingType", e)
    null
  }
}

/**
 * Converts this finding, as the JSON object that the server sent, to its domain [AppFinding] counterpart.
 *
 * The JSON is passed on as the JSON payload for Ask AI (with deprecated API fields stripped), so that fields and finding types unknown to
 * Studio's compiled proto still reach the agent. [JsonObject.toString] does not escape HTML characters, so characters such as '=' in asset
 * URLs are not written as `\u003d`.
 *
 * What is shown is made from the generated proto parsed from the full server JSON (before stripping deprecated fields). The display name,
 * description and details of the finding are made from its `finding_data`.
 */
internal fun JsonObject.toDomain(): AppFinding {
  val protoFinding = toString().toProtoFinding()
  val typedData = protoFinding.toTypedFindingData()
  return AppFinding(
    name = protoFinding.name,
    category = protoFinding.findingType.toFindingCategory(),
    severity = protoFinding.findingSeverity.toDomain(),
    displayName = getFindingDisplayName(protoFinding.findingType, typedData),
    description = getFindingDescription(protoFinding.findingType, typedData) ?: "",
    affectedScopes = protoFinding.toAffectedScopes(),
    details = typedData?.toFindingDetails() ?: FindingDetails.EMPTY,
    rawFindingJson = withoutDeprecatedFields().toString(),
  )
}

private fun Message.toFindingDetails(): FindingDetails =
  when (this) {
    is LargeScreensLayoutFindingData -> eventsList.toVisualFindingDetails()
    is LargeScreensCameraFindingData -> eventsList.toVisualFindingDetails()
    is LargeScreensContinuityFindingData ->
      FindingDetails(
        occurrences =
          eventsList.mapNotNull { event ->
            // The first step is the initial screen before any configuration change; the state is lost after the last step.
            val lastStepIndex = event.stepsList.lastIndex
            val visualEvidences =
              event.stepsList.mapIndexedNotNull { stepIndex, step ->
                val isIssueStep = stepIndex > 0 && stepIndex == lastStepIndex
                step.capture.toVisualEvidence(
                  label = formatContinuityStepLabel(stepIndex, step, isIssueStep),
                  highlighted = isIssueStep,
                )
              }
            val device = if (event.hasDeviceInfo()) event.deviceInfo.toDomain() else null
            if (visualEvidences.isEmpty() && device == null) {
              null
            } else {
              FindingOccurrence(deviceInfo = device, visualEvidences = visualEvidences)
            }
          }
      )
    is LargeScreensCrashFindingData ->
      FindingDetails(
        occurrences =
          eventsList.mapNotNull { event ->
            val stackTrace = event.stackTrace.takeIf { it.isNotBlank() }?.let { StackTrace(raw = it) }
            val device = if (event.hasDeviceInfo()) event.deviceInfo.toDomain() else null
            if (stackTrace == null && device == null) {
              null
            } else {
              FindingOccurrence(deviceInfo = device, stackTrace = stackTrace)
            }
          }
      )
    // TODO(b/579509763): Populate FindingDetails for Vitals findings (VITALS_ANOMALY, VITALS_BAD_BEHAVIOR,
    //  VITALS_DEVICE_BAD_BEHAVIOR) to either fetch device breakdowns and top crash/ANR stack traces via the
    //  Play Developer Reporting API, or navigate the user to the Android Vitals tab with matching filters.
    else -> FindingDetails.EMPTY
  }

private fun List<ProtoLargeScreensVisualEvent>.toVisualFindingDetails(): FindingDetails =
  FindingDetails(
    occurrences =
      mapNotNull { event ->
        val visualEvidences = event.capturesList.mapNotNull { capture -> capture.toVisualEvidence() }
        val device = if (event.hasDeviceInfo()) event.deviceInfo.toDomain() else null
        if (visualEvidences.isEmpty() && device == null) {
          null
        } else {
          FindingOccurrence(deviceInfo = device, visualEvidences = visualEvidences)
        }
      }
  )

private fun ProtoLargeScreensScreenCapture.toVisualEvidence(label: String? = null, highlighted: Boolean = false): VisualEvidence? =
  screenshotUrl
    .takeIf { it.isNotBlank() }
    ?.let { url ->
      VisualEvidence(
        url = url,
        label = label,
        uiHierarchyUrl = uiHierarchyDownloadUrl.takeIf { it.isNotBlank() },
        highlighted = highlighted,
      )
    }

private fun formatContinuityStepLabel(stepIndex: Int, step: ProtoContinuityStep, isIssueStep: Boolean): String {
  val description =
    if (stepIndex == 0) {
      "Initial screen"
    } else {
      when (step.configChange) {
        ProtoContinuityStep.ConfigChange.FOLD -> "After folding"
        ProtoContinuityStep.ConfigChange.UNFOLD -> "After unfolding"
        ProtoContinuityStep.ConfigChange.ROTATE -> "After rotating"
        ProtoContinuityStep.ConfigChange.RESIZE -> "After resizing"
        ProtoContinuityStep.ConfigChange.CONFIG_CHANGE_UNSPECIFIED,
        ProtoContinuityStep.ConfigChange.UNRECOGNIZED -> "After configuration change"
      }
    }
  val base = "${stepIndex + 1}. $description"
  return if (isIssueStep) "$base (Issue detected)" else base
}

private fun ProtoLargeScreensDeviceInfo.toDomain(): DeviceInfo? =
  DeviceInfo(
      deviceBrandName = deviceBrand,
      deviceModel = deviceModel,
      androidVersion = androidVersion,
      androidSdkVersion = if (hasAndroidSdkVersion()) androidSdkVersion else null,
    )
    .takeIf { it.displayName.isNotBlank() || it.androidVersionDisplayText.isNotBlank() }

/**
 * Extracts the affected scopes from this finding's `in_app_locations`:
 * - Release-specific (has a named release and optional artifacts): each release paired with those artifact version codes.
 * - Artifact-specific (only artifacts, or only unnamed releases): one [AffectedScope.Artifact] per valid version code.
 * - App-specific (no locations): empty list.
 *
 * Location types unknown to Studio's compiled proto are logged and ignored.
 */
private fun ProtoFinding.toAffectedScopes(): List<AffectedScope> {
  inAppLocationsList
    .filterNot { it.hasArtifact() || it.hasRelease() }
    .forEach { LOG.warn("Encountered unknown location type: ${it.locationTypeCase}") }

  // A version code that is not set reads as 0, which is not a version code. Sort numerically descending (newest first) for a stable
  // display order and so identical releases with artifacts in different response orders deduplicate cleanly.
  val versionCodes =
    inAppLocationsList
      .filter { it.hasArtifact() && it.artifact.versionCode > 0 }
      .map { it.artifact.versionCode }
      .distinct()
      .sortedDescending()
      .map { it.toString() }
  // A release without a name is left out, so that the version codes are shown on their own instead of with a release that cannot be shown.
  val releases =
    inAppLocationsList
      .filter { it.hasRelease() && it.release.displayName.isNotBlank() }
      .map { AffectedScope.Release(it.release.displayName, versionCodes) }
  return releases.ifEmpty { versionCodes.map { AffectedScope.Artifact(it) } }.distinct()
}
