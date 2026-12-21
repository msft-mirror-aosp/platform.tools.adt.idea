/*
 * Copyright (C) 2024 The Android Open Source Project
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
package com.android.tools.adtui.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import com.intellij.openapi.components.serviceOrNull
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JComponent
import org.jetbrains.jewel.bridge.JewelComposeNoThemePanel
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.enableNewSwingCompositing

/**
 * Creates a Swing component that shows [content] in the Studio theme.
 *
 * Every panel gets an instance ID, readable through [composePanelInstanceId], that says which panel it is: [panelId] followed by a number
 * that no other panel gets in this Studio process, as in `avd.AddDeviceWizard#3`. While the panel is in a window, its Recomposer is in
 * [ComposePanelRecomposers] under that ID.
 *
 * If the [ComposePanelFailures] of the application has a listener, that is told about the errors that leave the panel's Compose code, and
 * when the panel stops updating.
 *
 * @param panelId a name for what this panel shows, such as `avd.AddDeviceWizard`. It should be the same on every run and different for
 *   every panel a feature has. When null, the panel is named after the class that creates it, so several panels created by one class share
 *   a name.
 */
@Suppress("FunctionName", "UnstableApiUsage")
@OptIn(ExperimentalJewelApi::class, ExperimentalComposeUiApi::class)
fun StudioComposePanel(panelId: String? = null, content: @Composable () -> Unit): JComponent {
  enableNewSwingCompositing()
  val instanceId = "${panelId ?: callerClassName()}#${panelCounter.incrementAndGet()}"
  val failures = serviceOrNull<ComposePanelFailures>()?.ofPanel(instanceId)
  val panel =
    JewelComposeNoThemePanel(focusOnClickInside = true, config = { if (failures != null) exceptionHandler = failures }) {
      StudioTheme(content)
    }
  panel.putClientProperty(INSTANCE_ID_KEY, instanceId)
  ComposePanelRecomposers.track(panel, instanceId, onDied = failures?.let { it::panelDied })
  return panel
}

/** The instance ID of a panel created by [StudioComposePanel], such as `avd.AddDeviceWizard#3`, or null for any other component. */
val JComponent.composePanelInstanceId: String?
  get() = getClientProperty(INSTANCE_ID_KEY) as? String

private const val INSTANCE_ID_KEY = "com.android.tools.adtui.compose.panelInstanceId"

/** Counts panels across the whole process. It restarts with Studio, so instance IDs are unique within one session only. */
private val panelCounter = AtomicLong()

/**
 * Packages whose classes can be on the call stack between a feature and [StudioComposePanel] without being the feature: shared helpers in
 * this module such as [ComposeWizard], the UI frameworks, and the language runtimes.
 */
private val PLUMBING_PACKAGES =
  listOf(
    "com.android.tools.adtui.compose.",
    "androidx.compose.",
    "org.jetbrains.jewel.",
    "org.jetbrains.skiko.",
    "com.intellij.",
    "kotlin.",
    "kotlinx.",
    "java.",
    "javax.",
    "jdk.",
    "sun.",
  )

/**
 * The name, without the package, of the nearest class on the call stack that is outside [PLUMBING_PACKAGES].
 *
 * A nested or anonymous class keeps the `$` part of its name, as in `MyDialog$Buttons` or `MyDialog$1`. That part tells such classes apart,
 * and it is the same on every run.
 */
private fun callerClassName(): String {
  val className =
    StackWalker.getInstance().walk { frames ->
      frames.map { it.className }.filter { name -> PLUMBING_PACKAGES.none { name.startsWith(it) } }.findFirst().orElse("")
    }
  return shortClassName(className).ifEmpty { "unknown" }
}

/**
 * [className] without its package, and without the suffix that the JVM gives a lambda class, as in `MyDialog$$Lambda/0x00000000a708d9b8`.
 * The suffix doesn't say which lambda it is, and its address is different on every run.
 */
internal fun shortClassName(className: String): String = className.substringBefore("\$\$Lambda").substringAfterLast('.')
