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
package com.android.tools.idea.publishing.play.wizard.page

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.tools.adtui.compose.LocalProject
import com.android.tools.adtui.compose.WizardAction
import com.android.tools.adtui.compose.WizardPageScope
import com.android.tools.idea.publishing.AppPublishingService
import com.android.tools.idea.publishing.play.PlayPublishingUsageTracker
import com.android.tools.idea.publishing.play.client.NoAppListingException
import com.android.tools.idea.publishing.play.client.PlayPublishingClient
import com.android.tools.idea.publishing.play.client.PlayPublishingException
import com.android.tools.idea.publishing.play.client.playStoreLanguageNamesLower
import com.android.tools.idea.publishing.play.client.type.AppEdit
import com.android.tools.idea.publishing.play.client.type.Bundle
import com.android.tools.idea.publishing.play.client.type.Track
import com.android.tools.idea.publishing.play.wizard.FormField
import com.android.tools.idea.publishing.play.wizard.PlayPublishingWizardHeader
import com.android.tools.idea.publishing.play.wizard.PlayPublishingWizardState
import com.android.tools.idea.publishing.play.wizard.TextWithExternalLinks
import com.google.gct.login2.GoogleLoginService
import com.google.wireless.android.sdk.stats.PlayPublishingEvent.CreateReleaseDetails.CreateReleaseResult
import com.google.wireless.android.sdk.stats.PlayPublishingEvent.CreateReleaseDetails.TrackType
import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import icons.StudioIcons
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.CircularProgressIndicator
import org.jetbrains.jewel.ui.component.InlineErrorBanner
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.ListComboBox
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.ui.component.TextField

private const val RELEASE_NAME_CHAR_LIMIT = 50
private const val RELEASE_NOTES_CHAR_LIMIT = 500
private const val DEFAULT_RELEASE_NOTES_LANGUAGE = "en-US"
private const val RELEASE_NOTES_TEMPLATE_PREFIX = "<$DEFAULT_RELEASE_NOTES_LANGUAGE>\n"
private const val RELEASE_NOTES_TEMPLATE_SUFFIX = "\n</$DEFAULT_RELEASE_NOTES_LANGUAGE>"
private const val RELEASE_NOTES_TEMPLATE = "$RELEASE_NOTES_TEMPLATE_PREFIX$RELEASE_NOTES_TEMPLATE_SUFFIX"
private const val RELEASE_NOTES_PLACEHOLDER = "${RELEASE_NOTES_TEMPLATE_PREFIX}Enter release notes$RELEASE_NOTES_TEMPLATE_SUFFIX"

private const val INTERNAL_TEST_TRACK_NAME = "internal"
private const val ALPHA_TRACK_NAME = "alpha"
private const val BETA_TRACK_NAME = "beta"
private const val PRODUCTION_TRACK_NAME = "production"
private const val TEST_TRACK_REQUIREMENTS_DAC_URL = "https://developer.android.com/r/studio-ui/publish/test-track-requirements"
private const val CREATE_STORE_LISTING_DAC_URL = "https://developer.android.com/r/studio-ui/publish/create-store-listing"

private val trackNameMap =
  mapOf(
    INTERNAL_TEST_TRACK_NAME to "Internal Test Track",
    ALPHA_TRACK_NAME to "Alpha Track",
    BETA_TRACK_NAME to "Beta Track",
    PRODUCTION_TRACK_NAME to "Production Track",
  )

private val VERSION_CODE_USED_REGEX = Regex("version code \\d+ has already been used", RegexOption.IGNORE_CASE)
private val WRONG_KEY_REGEX = Regex("The Android App Bundle was signed with the wrong key", RegexOption.IGNORE_CASE)

private fun String.displayTrackName() = trackNameMap[this] ?: (replaceFirstChar { it.uppercase() } + " Track")

@Composable
fun WizardPageScope.CreateReleasePage() {
  val state = getOrCreateState<PlayPublishingWizardState> { error("State not initialized") }
  val project = LocalProject.current ?: error("Project cannot be null")

  val releaseNameState = rememberTextFieldState(state.releaseName ?: "")
  val releaseNotesState = rememberTextFieldState(state.releaseNotes)
  val releaseNotesText by remember(releaseNotesState) { derivedStateOf(structuralEqualityPolicy()) { releaseNotesState.text.toString() } }
  val currentReleaseNotesValidation by remember(releaseNotesState) { derivedStateOf { validateReleaseNotes(releaseNotesText) } }
  val releaseNotesError by
    remember(releaseNotesState) {
      derivedStateOf(structuralEqualityPolicy()) { (currentReleaseNotesValidation as? ReleaseNotesValidation.Invalid)?.error }
    }
  val isReleaseNotesInvalid by remember(releaseNotesState) { derivedStateOf { releaseNotesError != null } }

  var errorMessage: String? by remember { mutableStateOf(null) }
  var isLoadingTracks by remember { mutableStateOf(true) }
  var appEdit: AppEdit? by remember { mutableStateOf(null) }
  var tracks: List<Track> by remember { mutableStateOf(emptyList()) }
  var selectedTrack: String? by remember { mutableStateOf(null) }

  // For a new app, we only allow internal test track.
  // For an existing app, we allow all tracks except production
  fun shouldFilterTrack(track: Track) =
    if (state.isAppCreated) track.track == INTERNAL_TEST_TRACK_NAME else track.track != PRODUCTION_TRACK_NAME

  LaunchedEffect(Unit) {
    try {
      state.packageName?.let { packageName ->
        val edit = PlayPublishingClient.getInstance().insertEdit(packageName)
        appEdit = edit
        // We don't support releasing to production from Android Studio.
        tracks = PlayPublishingClient.getInstance().listEditTracks(packageName, edit.id).filter(::shouldFilterTrack)
        selectedTrack =
          if (tracks.isNotEmpty()) {
            if (tracks.any { it.track == INTERNAL_TEST_TRACK_NAME }) {
              INTERNAL_TEST_TRACK_NAME
            } else {
              tracks.first().track
            }
          } else {
            null
          }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      errorMessage = "Failed to load tracks: ${e.message}"
      PlayPublishingUsageTracker.trackCreateRelease(CreateReleaseResult.FAILED_TO_LIST_TRACKS)
    } finally {
      isLoadingTracks = false
    }
  }

  LaunchedEffect(releaseNameState) { snapshotFlow { releaseNameState.text.toString() }.collect { state.releaseName = it } }
  LaunchedEffect(releaseNotesState) {
    snapshotFlow { if (currentReleaseNotesValidation.isEmpty) "" else releaseNotesText }.collect { state.releaseNotes = it }
  }

  Box(modifier = Modifier.fillMaxSize()) {
    Column(modifier = Modifier.fillMaxSize()) {
      PlayPublishingWizardHeader(subtitle = "Create release")

      Column(modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState())) {
        val showTrackRequirementsBanner = selectedTrack != null && selectedTrack != INTERNAL_TEST_TRACK_NAME

        // Form fields
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
          FormField(label = "Publish to:") {
            if (isLoadingTracks) {
              Row(modifier = Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Spacer(modifier = Modifier.width(8.dp))
                Text("Loading tracks...")
              }
            } else if (tracks.isEmpty()) {
              Text("No tracks found.", color = JewelTheme.globalColors.text.disabled, modifier = Modifier.padding(top = 8.dp))
            } else {
              val trackLabels = remember(tracks) { tracks.map { it.track.displayTrackName() } }
              val selectedTrackIndex = remember(tracks, selectedTrack) { tracks.indexOfFirst { it.track == selectedTrack } }
              Column {
                ListComboBox(
                  items = trackLabels,
                  selectedIndex = selectedTrackIndex,
                  onSelectedItemChange = { index -> selectedTrack = tracks[index].track },
                  modifier = Modifier.fillMaxWidth(),
                  itemKeys = { index, _ -> tracks[index].track },
                )
                if (showTrackRequirementsBanner) {
                  Spacer(modifier = Modifier.height(8.dp))
                  InlineInformationBanner(modifier = Modifier.fillMaxWidth()) {
                    TextWithExternalLinks {
                      append("Publishing to this track requires a store listing and completed app setup in Play Console. ")
                      appendExternalLink("Learn more", TEST_TRACK_REQUIREMENTS_DAC_URL)
                    }
                  }
                }
              }
            }
          }

          // Release Name
          FormField(label = "Release name:") {
            Column {
              TextField(
                state = releaseNameState,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(DEFAULT_RELEASE_NAME) },
                inputTransformation = InputTransformation.maxLength(RELEASE_NAME_CHAR_LIMIT),
              )
              Spacer(modifier = Modifier.height(4.dp))
              Text(
                text = "For internal identification. Not shown on Google Play.",
                style = JewelTheme.defaultTextStyle.copy(fontSize = 12.sp, color = JewelTheme.globalColors.text.info),
              )
            }
          }

          // Release Notes
          FormField(label = "Release notes:") {
            var isReleaseNotesFocused by remember { mutableStateOf(false) }
            if (isReleaseNotesFocused) {
              // Insert after focus settles rather than inside onFocusChanged so click pointer handling doesn't overwrite the caret
              // position.
              LaunchedEffect(releaseNotesState) {
                if (isReleaseNotesFocused && releaseNotesState.text.isEmpty()) {
                  releaseNotesState.edit {
                    replace(0, length, RELEASE_NOTES_TEMPLATE)
                    selection = TextRange(RELEASE_NOTES_TEMPLATE_PREFIX.length)
                  }
                }
              }
            }
            Column {
              val showErrorStyling = releaseNotesError != null && !isReleaseNotesFocused
              TextArea(
                state = releaseNotesState,
                modifier =
                  Modifier.fillMaxWidth().height(200.dp).onFocusChanged { focusState ->
                    val focused = focusState.hasFocus
                    if (focused == isReleaseNotesFocused) return@onFocusChanged
                    isReleaseNotesFocused = focused
                    if (!focused && releaseNotesState.text.isNotEmpty() && currentReleaseNotesValidation.isEmpty) {
                      releaseNotesState.clearText()
                    }
                  },
                placeholder = { Text(RELEASE_NOTES_PLACEHOLDER) },
                outline = if (showErrorStyling) Outline.Error else Outline.None,
              )
              Spacer(modifier = Modifier.height(4.dp))
              Text(
                text =
                  releaseNotesError
                    ?: "Enter release notes for each language within the tags. Up to $RELEASE_NOTES_CHAR_LIMIT characters per language.",
                style =
                  JewelTheme.defaultTextStyle.copy(
                    fontSize = 12.sp,
                    color = if (showErrorStyling) JewelTheme.globalColors.text.error else JewelTheme.globalColors.text.info,
                  ),
              )
            }
          }
        }
      }
    }

    if (errorMessage != null) {
      InlineErrorBanner(modifier = Modifier.align(Alignment.BottomEnd).padding(24.dp)) { Text(errorMessage!!) }
    }
  }

  fun shouldDisableNextAction() = isLoadingTracks || tracks.isEmpty() || isReleaseNotesInvalid || selectedTrack == null

  // If the app is created in this dialog, we shouldn't go back. Coming back to this page will call
  // the create app API again and fail since the package name will already exist.
  prevButtonEnabled = !state.isAppCreated
  nextActionName = "Publish app"
  nextAction =
    if (shouldDisableNextAction()) {
      WizardAction.Disabled
    } else
      WizardAction {
        val packageName = state.packageName ?: return@WizardAction
        val editId = appEdit?.id ?: return@WizardAction
        val artifactPath = state.bundlePath ?: return@WizardAction
        val selectedTrackId = selectedTrack ?: return@WizardAction
        val tags =
          when (val currentValidation = currentReleaseNotesValidation) {
            is ReleaseNotesValidation.Valid -> currentValidation.tags
            is ReleaseNotesValidation.Invalid -> return@WizardAction
          }
        val releaseName = releaseNameState.text.toString()
        val appName = state.appName

        AppPublishingService.getInstance(project).coroutineScope.launch {
          withBackgroundProgress(project, "Uploading Build to Google Play...", true) {
            val startTimeMs = System.currentTimeMillis()
            val trackType = selectedTrackId.toTrackType()
            try {
              val responseArtifact = uploadBundleStep(packageName, editId, artifactPath, trackType)
              val uploadTimeMs = (System.currentTimeMillis() - startTimeMs).toInt()

              createReleaseStep(
                packageName,
                editId,
                releaseName,
                tags,
                responseArtifact.versionCode,
                selectedTrackId,
                trackType,
                uploadTimeMs,
              )

              commitEditStep(packageName, editId, trackType, uploadTimeMs)

              PlayPublishingUsageTracker.trackCreateRelease(CreateReleaseResult.SUCCESS, trackType, uploadTimeMs)
              showUploadSuccessfulNotification(project, releaseName, selectedTrackId, appName, packageName)
            } catch (e: PlayPublishingException) {
              val message = e.message ?: "Unknown error"
              showUploadFailedNotification(project, message, showCreateListingAction = e is NoAppListingException)
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              showUploadFailedNotification(project, "Unknown error")
            }
          }
        }
        close()
      }
}

private fun showUploadSuccessfulNotification(
  project: Project,
  releaseName: String?,
  selectedTrack: String?,
  appName: String?,
  packageName: String?,
) {
  val content =
    "Your release ${if(releaseName.isNullOrEmpty()) "" else "\"${releaseName}\" "}has been successfully uploaded to ${selectedTrack?.displayTrackName()}${if (appName.isNullOrEmpty()) "." else " for \"${appName}\"."}"
  val notification =
    NotificationGroupManager.getInstance()
      .getNotificationGroup("Play Publishing")
      .createNotification("Publishing successful", content, NotificationType.INFORMATION)
      .setIcon(StudioIcons.Common.SUCCESS)

  val email = GoogleLoginService.instance.getEmail()
  if (email != null) {
    notification.addAction(
      NotificationAction.createSimpleExpiring("Open Play Console \u2197") {
        val packagePath = packageName?.let { "package/$it" } ?: ""
        val url = playConsoleViaAccountChooserUrl(email, "https://play.google.com/console/$packagePath")
        BrowserUtil.browse(url)
      }
    )
  }

  notification.notify(project)
}

private fun showUploadFailedNotification(project: Project, errorMessage: String, showCreateListingAction: Boolean = false) {
  val notification =
    NotificationGroupManager.getInstance()
      .getNotificationGroup("Play Publishing")
      .createNotification("Publishing failed", errorMessage, NotificationType.ERROR)

  if (showCreateListingAction) {
    notification.addAction(NotificationAction.createSimple("Learn more \u2197") { BrowserUtil.browse(CREATE_STORE_LISTING_DAC_URL) })
  }

  notification.notify(project)
}

/** Navigate to play console via the account chooser link. This will direct the user to the right */
fun playConsoleViaAccountChooserUrl(email: String, continuationUrl: String): String {
  val encodedEmail = URLEncoder.encode(email, StandardCharsets.UTF_8)
  val encodedUrl = URLEncoder.encode(continuationUrl, StandardCharsets.UTF_8)
  return "https://accounts.google.com/AccountChooser?Email=$encodedEmail&continue=$encodedUrl"
}

private const val INVALID_RELEASE_NOTES_FORMAT_ERROR =
  "Invalid format. Release notes must be enclosed in language tags, e.g., <en-US>Release notes</en-US>"
private const val NESTED_RELEASE_NOTES_FORMAT_ERROR = "Invalid format. Language tags cannot be nested."

private val TAG_TOKEN_REGEX = "<(/?)([a-zA-Z0-9_.-]++)>".toRegex()

private sealed interface ReleaseNotesValidation {
  val isEmpty: Boolean
    get() = false

  data class Valid(val tags: Map<String, String>) : ReleaseNotesValidation {
    override val isEmpty: Boolean
      get() = tags.isEmpty()
  }

  data class Invalid(val error: String) : ReleaseNotesValidation
}

private fun validateReleaseNotes(text: String): ReleaseNotesValidation {
  return when (val validationResult = extractAndValidateTags(text)) {
    is TagValidationResult.InvalidFormat -> ReleaseNotesValidation.Invalid(INVALID_RELEASE_NOTES_FORMAT_ERROR)
    is TagValidationResult.DuplicateTags ->
      ReleaseNotesValidation.Invalid("Duplicate language tag(s): ${validationResult.duplicates.joinToString(", ")}")
    is TagValidationResult.Success -> {
      val tags = validationResult.tags
      val unsupported = tags.keys.filter { it.lowercase(Locale.US) !in playStoreLanguageNamesLower }
      if (unsupported.isNotEmpty()) {
        return ReleaseNotesValidation.Invalid("Unsupported language tag(s): ${unsupported.joinToString(", ")}")
      }
      if (hasNestedLanguageTag(tags.values)) {
        return ReleaseNotesValidation.Invalid(NESTED_RELEASE_NOTES_FORMAT_ERROR)
      }
      if (tags.isEmpty() || tags.isBlankDefaultReleaseNotes()) {
        return ReleaseNotesValidation.Valid(emptyMap())
      }
      val emptyNotes = tags.filterValues { it.isEmpty() }.keys
      if (emptyNotes.isNotEmpty()) {
        return ReleaseNotesValidation.Invalid("Release notes cannot be empty for: ${emptyNotes.joinToString(", ")}")
      }
      val overLimit = tags.entries.filter { (_, note) -> note.length > RELEASE_NOTES_CHAR_LIMIT }
      if (overLimit.isNotEmpty()) {
        val details = overLimit.joinToString(", ") { (tag, note) -> "$tag (${note.length}/$RELEASE_NOTES_CHAR_LIMIT)" }
        return ReleaseNotesValidation.Invalid("Release notes exceed $RELEASE_NOTES_CHAR_LIMIT characters for: $details")
      }
      ReleaseNotesValidation.Valid(tags)
    }
  }
}

private fun Map<String, String>.isBlankDefaultReleaseNotes(): Boolean =
  size == 1 && entries.single().let { (tag, note) -> tag.equals(DEFAULT_RELEASE_NOTES_LANGUAGE, ignoreCase = true) && note.isEmpty() }

private fun hasNestedLanguageTag(notes: Collection<String>): Boolean {
  for (note in notes) {
    if ('<' !in note) continue
    val openLanguages = mutableSetOf<String>()
    for (match in TAG_TOKEN_REGEX.findAll(note)) {
      val (slash, tagName) = match.destructured
      val tagLower = tagName.lowercase(Locale.US)
      if (tagLower !in playStoreLanguageNamesLower) continue
      // Only treat matched open/close Play Store language tag pairs as nested tags so unpaired
      // placeholders/mentions such as <fr-FR> or <id> stay literal prose.
      if (slash.isEmpty()) {
        openLanguages.add(tagLower)
      } else if (tagLower in openLanguages) {
        return true
      }
    }
  }
  return false
}

private sealed class TagValidationResult {
  data class Success(val tags: Map<String, String>) : TagValidationResult()

  data object InvalidFormat : TagValidationResult()

  data class DuplicateTags(val duplicates: Set<String>) : TagValidationResult()
}

/**
 * We want the release notes to be in this format: <lang1> Notes ... </lang1> <lang2> Notes2 ... </lang2>
 *
 * This function extracts the tags and the release notes content.
 *
 * @return A [TagValidationResult] representing the outcome of parsing and validating the tags.
 */
private fun extractAndValidateTags(xmlString: String): TagValidationResult {
  val result = mutableMapOf<String, String>()
  val duplicates = mutableSetOf<String>()
  val seenTags = mutableSetOf<String>()
  var lastEnd = 0
  var openTagName: String? = null
  var openTagContentStart = 0
  var openTagDepth = 0

  for (match in TAG_TOKEN_REGEX.findAll(xmlString)) {
    val (slash, tagName) = match.destructured
    val isClosing = slash.isNotEmpty()

    if (openTagName == null) {
      // If there is text between 2 languages or an unmatched closing tag, return InvalidFormat.
      if (isClosing || xmlString.subSequence(lastEnd, match.range.first).isNotBlank()) {
        return TagValidationResult.InvalidFormat
      }
      openTagName = tagName
      openTagContentStart = match.range.last + 1
      openTagDepth = 1
    } else if (tagName == openTagName) {
      if (isClosing) {
        openTagDepth--
        if (openTagDepth == 0) {
          val tagNameLower = openTagName.lowercase(Locale.US)
          if (!seenTags.add(tagNameLower)) {
            duplicates.add(openTagName)
          }
          result[openTagName] = xmlString.substring(openTagContentStart, match.range.first).trim()
          lastEnd = match.range.last + 1
          openTagName = null
        }
      } else {
        openTagDepth++
      }
    }
  }

  // If a top-level tag is unclosed or there is text after the last language, return InvalidFormat.
  if (openTagName != null || xmlString.subSequence(lastEnd, xmlString.length).isNotBlank()) {
    return TagValidationResult.InvalidFormat
  }

  if (duplicates.isNotEmpty()) {
    return TagValidationResult.DuplicateTags(duplicates)
  }

  return TagValidationResult.Success(result)
}

private fun String.toTrackType(): TrackType =
  when (this) {
    INTERNAL_TEST_TRACK_NAME -> TrackType.INTERNAL_TESTING
    ALPHA_TRACK_NAME -> TrackType.ALPHA
    BETA_TRACK_NAME -> TrackType.BETA
    PRODUCTION_TRACK_NAME -> TrackType.PRODUCTION
    else -> TrackType.CUSTOM
  }

private suspend fun <T> runPublishingStep(
  trackType: TrackType,
  uploadTimeMs: Int? = null,
  mapException: (Exception) -> CreateReleaseResult,
  block: suspend () -> T,
): T {
  try {
    return block()
  } catch (e: CancellationException) {
    PlayPublishingUsageTracker.trackCreateRelease(CreateReleaseResult.FAILED_USER_CANCELLED, trackType, uploadTimeMs)
    throw e
  } catch (e: Exception) {
    PlayPublishingUsageTracker.trackCreateRelease(mapException(e), trackType, uploadTimeMs)
    throw e
  }
}

private suspend fun uploadBundleStep(packageName: String, editId: String, artifactPath: String, trackType: TrackType): Bundle {
  return runPublishingStep(
    trackType,
    mapException = { e ->
      val msg = e.message ?: ""
      when {
        e !is PlayPublishingException -> CreateReleaseResult.FAILED_TO_UPLOAD_BUNDLE
        msg.contains(VERSION_CODE_USED_REGEX) -> CreateReleaseResult.FAILED_VERSION_CODE_ALREADY_EXISTS
        msg.contains(WRONG_KEY_REGEX) -> CreateReleaseResult.FAILED_BUNDLE_SIGNED_WITH_WRONG_KEY
        else -> CreateReleaseResult.FAILED_TO_UPLOAD_BUNDLE
      }
    },
  ) {
    PlayPublishingClient.getInstance().uploadBundle(packageName, editId, artifactPath)
  }
}

private suspend fun createReleaseStep(
  packageName: String,
  editId: String,
  releaseName: String,
  tags: Map<String, String>,
  versionCode: Int,
  selectedTrackId: String,
  trackType: TrackType,
  uploadTimeMs: Int,
) {
  runPublishingStep(
    trackType,
    uploadTimeMs,
    mapException = { e ->
      if (e is NoAppListingException) {
        CreateReleaseResult.FAILED_RELEASE_NOT_ALLOWED_ON_TRACK
      } else {
        CreateReleaseResult.FAILED_TO_CREATE_RELEASE
      }
    },
  ) {
    PlayPublishingClient.getInstance().createRelease(packageName, editId, releaseName, tags, versionCode, selectedTrackId)
  }
}

private suspend fun commitEditStep(packageName: String, editId: String, trackType: TrackType, uploadTimeMs: Int) {
  runPublishingStep(
    trackType,
    uploadTimeMs,
    mapException = { e ->
      if (e is NoAppListingException) {
        CreateReleaseResult.FAILED_RELEASE_NOT_ALLOWED_ON_TRACK
      } else {
        CreateReleaseResult.FAILED_TO_COMMIT_RELEASE
      }
    },
  ) {
    PlayPublishingClient.getInstance().commitEdit(packageName, editId)
  }
}
