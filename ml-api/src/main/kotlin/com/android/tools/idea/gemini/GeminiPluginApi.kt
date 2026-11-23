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
package com.android.tools.idea.gemini

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * [GeminiPluginApi] is a gateway from the android plugin to access functionality provided by the Gemini plugin. There are a few things to
 * note when using this API:
 * 1. The gemini plugin itself may be disabled by some users, and many users may not have logged in to Gemini. Use [isAvailable] to check if
 *    the gemini plugin is in a usable state.
 * 2. The Gemini plugin provides two privacy options for users: a) A project level setting that controls whether the user has opted in to
 *    sharing context. Use [isContextAllowed] if you want to automatically collect and use context while creating a prompt to send to
 *    Gemini. b) A gitignore style .aiexclude file that allows users to opt some files out the context sharing mode. Use [isFileExcluded] to
 *    check whether a given file is impacted.
 */
interface GeminiPluginApi {
  /**
   * The maximum number of characters a query can contain before it starts getting cut off starting from the end. This is an approximate
   * value derived from the number of tokens supported by the current model.
   */
  val MAX_QUERY_CHARS: Int

  /** Returns whether Gemini is available (user has logged in and onboarded). */
  fun isAvailable(): Boolean = false

  /** Returns whether the user has opted into sharing context from [project] in Studio Bot queries. */
  fun isContextAllowed(project: Project): Boolean = false

  /**
   * Returns `true` if one or more `.aiexclude` files in [project] block [file], if [file] is not part of [project], or if the file's
   * exclusion cannot currently be ruled out.
   */
  fun isFileExcluded(project: Project, file: VirtualFile): Boolean = true

  /**
   * Launches the New Project agent with the given prompt in the given project, which should already contain at least a skeleton. It runs on
   * the ACP agent [agentId] if set, otherwise on the built-in agent with [modelId].
   */
  fun launchNewProjectAgent(
    project: Project,
    prompt: String,
    imageAttachments: Collection<VirtualFile>,
    modelId: String? = null,
    agentId: String? = null,
  ) {}

  /** Launches the Import Project agent with the given prompt in the given project, which should already contain at least a skeleton. */
  fun launchImportProjectAgent(
    project: Project,
    prompt: String,
    imageAttachments: Collection<VirtualFile>,
    displayText: String?,
    modelId: String?,
  ) {}

  companion object {
    val EP_NAME = ExtensionPointName.create<GeminiPluginApi>("com.android.tools.idea.gemini.geminiPluginApi")

    const val PROPERTIES_MIGRATION_SOURCE_KEY = "GEMINI_MIGRATION_SOURCE_PROJECT_TYPE"
    const val PROPERTIES_MIGRATION_TARGET_KEY = "GEMINI_MIGRATION_TARGET_PROJECT_TYPE"

    private val geminiUnavailable =
      object : GeminiPluginApi {
        override val MAX_QUERY_CHARS: Int = Int.MAX_VALUE
      }

    fun getInstance(): GeminiPluginApi {
      return EP_NAME.extensionList.firstOrNull() ?: geminiUnavailable
    }
  }

  /** Used for gathering metrics, like how many queries come from each part of Android Studio. */
  enum class RequestSource {
    SYNC,
    BUILD,
    DESIGN_TOOLS,
    EDITOR,
    PLAY_VITALS,
    CRASHLYTICS,
    LOGCAT,
    PROMPT_LIBRARY,
    OTHER,
  }
}

enum class SourceProjectType {
  IOS,
  REACT_NATIVE,
  FLUTTER,
  UNKNOWN,
}

enum class TargetProjectType {
  ANDROID,
  KMP,
}
