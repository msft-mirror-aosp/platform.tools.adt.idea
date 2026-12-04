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
package com.android.tools.idea.automatedupdates

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.android.tools.adtui.compose.StudioComposePanel
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import icons.StudioIconsCompose
import icons.StudioIllustrationsCompose
import javax.swing.JComponent
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.RadioButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.typography

enum class UpdateActionOption {
  INSTALL_NOW,
  SKIP_VERSION,
  REMIND_LATER,
}

// TODO: placeholder values
data class UpdateDialogData(
  val availableVersionShortName: String = "Rabbit 4",
  val availableVersion: String = "Rabbit 4 | 2026.2.4 Canary 4",
  val availableVersionBuild: String = "AI-262.9541.22",
  val currentVersion: String = "Rabbit 1 | 2026.2.1 Canary 1",
  val currentVersionBuild: String = "AI-262.9437.185",
  val patchSize: String = "74",
)

class UpdateDialogState(
  initialAutomatedUpdatesEnabled: Boolean = true,
  initialSelectedAction: UpdateActionOption = UpdateActionOption.INSTALL_NOW,
) {
  var automatedUpdatesEnabled by mutableStateOf(initialAutomatedUpdatesEnabled)
  var selectedAction by mutableStateOf(initialSelectedAction)
}

class UpdateDialog(
  project: Project? = null,
  private val data: UpdateDialogData = UpdateDialogData(),
  private val automatedUpdatesSettings: AutomatedUpdatesSettings = AutomatedUpdatesSettings.getInstance(),
  val state: UpdateDialogState =
    UpdateDialogState(initialAutomatedUpdatesEnabled = initialAutomatedUpdatesEnabled(automatedUpdatesSettings)),
) : DialogWrapper(project) {
  init {
    title = "Android Studio Update"
    init()
  }

  override fun getHelpId(): String = "com.android.update.studio"

  override fun doHelpAction() {
    // TODO: possibly website link
  }

  override fun doOKAction() {
    if (okAction.isEnabled) {
      automatedUpdatesSettings.isAutomatedUpdatesEnabled = state.automatedUpdatesEnabled
    }
    super.doOKAction()
  }

  override fun createCenterPanel(): JComponent {
    return StudioComposePanel { UpdateDialogContent(data = data, state = state) }
  }
}

private fun initialAutomatedUpdatesEnabled(settings: AutomatedUpdatesSettings): Boolean =
  when (settings.preference) {
    AutomatedUpdatesSettings.Preference.UNSET,
    AutomatedUpdatesSettings.Preference.ENABLED -> true
    AutomatedUpdatesSettings.Preference.DISABLED -> false
  }

/** Main Jewel/Compose content for the Android Studio update dialog. */
@VisibleForTesting
@Composable
internal fun UpdateDialogContent(
  data: UpdateDialogData,
  state: UpdateDialogState,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier =
      modifier.width(480.dp).heightIn(max = 700.dp).verticalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 6.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    UpdateAvailableSection(data = data)
    PatchInfoBanner(patchSize = data.patchSize)
    Divider(orientation = Orientation.Horizontal, modifier = Modifier.fillMaxWidth())
    AutomatedUpdatesSection(
      checked = state.automatedUpdatesEnabled,
      onCheckedChange = { state.automatedUpdatesEnabled = it },
    )
    Divider(orientation = Orientation.Horizontal, modifier = Modifier.fillMaxWidth())
    DialogActionSection(
      data = data,
      selectedAction = state.selectedAction,
      onSelectAction = { state.selectedAction = it },
    )
  }
}

@Composable
private fun UpdateAvailableSection(data: UpdateDialogData) {
  val infoTextColor = JewelTheme.globalColors.text.info
  val normalTextColor = JewelTheme.globalColors.text.normal

  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(14.dp),
    verticalAlignment = Alignment.Top,
  ) {
    Icon(
      key = StudioIllustrationsCompose.Common.ProductIcon,
      contentDescription = null,
      modifier = Modifier.padding(top = 2.dp).size(44.dp).testTag("android_studio_icon"),
    )
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(
        text = "Android Studio ${data.availableVersionShortName} is ready to install",
        style = JewelTheme.typography.h3TextStyle,
        fontWeight = FontWeight.Bold,
      )
      Text(
        text =
          buildAnnotatedString {
            withStyle(SpanStyle(color = infoTextColor)) { append("Available: ") }
            withStyle(SpanStyle(color = normalTextColor, fontWeight = FontWeight.SemiBold)) {
              append("Android Studio ${data.availableVersion} (Build #${data.availableVersionBuild})")
            }
          }
      )
      Text(
        text = "Current version: Android Studio ${data.currentVersion} (Build #${data.currentVersionBuild})",
        color = infoTextColor,
        style = JewelTheme.typography.medium,
      )
    }
  }
}

@Composable
private fun PatchInfoBanner(patchSize: String) {
  val shape = RoundedCornerShape(8.dp)

  Row(
    modifier =
      Modifier.fillMaxWidth()
        .clip(shape)
        .background(JewelTheme.globalColors.panelBackground)
        .border(1.dp, JewelTheme.globalColors.borders.normal, shape)
        .padding(horizontal = 12.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      key = StudioIconsCompose.Common.SuccessInline,
      contentDescription = null,
      modifier = Modifier.testTag("patch_available_icon"),
    )
    Spacer(modifier = Modifier.width(8.dp))
    Text(text = "Incremental Patch Available ($patchSize MB)", fontWeight = FontWeight.Medium)
  }
}

@Composable
private fun AutomatedUpdatesSection(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
  Column(modifier = Modifier.fillMaxWidth()) {
    CheckboxRow(
      checked = checked,
      onCheckedChange = onCheckedChange,
      modifier = Modifier.testTag("automated_updates_checkbox"),
    ) {
      Text(text = "Enable Automated Updates", fontWeight = FontWeight.SemiBold)
    }
    Text(
      text = "Updates will be downloaded automatically in the background and applied after restart.",
      color = JewelTheme.globalColors.text.info,
      modifier = Modifier.padding(start = 24.dp, top = 4.dp),
    )
  }
}

@Composable
private fun DialogActionSection(
  data: UpdateDialogData,
  selectedAction: UpdateActionOption,
  onSelectAction: (UpdateActionOption) -> Unit,
) {
  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      text = "CHOOSE AN ACTION:",
      color = JewelTheme.globalColors.text.info,
      style = JewelTheme.typography.small,
      fontWeight = FontWeight.Bold,
    )
    Column(
      modifier = Modifier.fillMaxWidth().selectableGroup(),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      ActionOptionCard(
        title = "Install Android Studio ${data.availableVersionShortName}",
        description = "Download patch (${data.patchSize} MB) and update this installation now.",
        selected = selectedAction == UpdateActionOption.INSTALL_NOW,
        onSelect = { onSelectAction(UpdateActionOption.INSTALL_NOW) },
        testTag = "action_install_now",
      )
      ActionOptionCard(
        title = "Skip this version",
        description = "Ignore this update and do not notify me again for ${data.availableVersionShortName}.",
        selected = selectedAction == UpdateActionOption.SKIP_VERSION,
        onSelect = { onSelectAction(UpdateActionOption.SKIP_VERSION) },
        testTag = "action_skip_version",
      )
      ActionOptionCard(
        title = "Remind me later",
        description = "Keep current version and remind me about this update later.",
        selected = selectedAction == UpdateActionOption.REMIND_LATER,
        onSelect = { onSelectAction(UpdateActionOption.REMIND_LATER) },
        testTag = "action_remind_later",
      )
      Spacer(Modifier.size(5.dp))
    }
  }
}

@Composable
private fun ActionOptionCard(
  title: String,
  description: String,
  selected: Boolean,
  onSelect: () -> Unit,
  testTag: String,
) {
  val activeAccent = JewelTheme.globalColors.outlines.focused
  val selectedBackground = activeAccent.copy(alpha = 0.12f)
  val unselectedBackground = JewelTheme.globalColors.panelBackground
  val shape = RoundedCornerShape(8.dp)
  val interactionSource = remember { MutableInteractionSource() }

  Row(
    modifier =
      Modifier.fillMaxWidth()
        .clip(shape)
        .background(if (selected) selectedBackground else unselectedBackground)
        .border(
          width = if (selected) 1.5.dp else 1.dp,
          color = if (selected) activeAccent else JewelTheme.globalColors.borders.normal,
          shape = shape,
        )
        .selectable(
          selected = selected,
          interactionSource = interactionSource,
          indication = null,
          role = Role.RadioButton,
          onClick = onSelect,
        )
        .testTag(testTag)
        .padding(horizontal = 14.dp, vertical = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    verticalAlignment = Alignment.Top,
  ) {
    Box(modifier = Modifier.padding(top = 1.dp)) {
      RadioButton(selected = selected, onClick = onSelect, interactionSource = interactionSource)
    }
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(text = title, fontWeight = FontWeight.Bold)
      Text(text = description, color = JewelTheme.globalColors.text.info)
    }
  }
}
