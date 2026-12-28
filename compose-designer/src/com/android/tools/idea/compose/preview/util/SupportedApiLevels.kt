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
package com.android.tools.idea.compose.preview.util

import com.android.sdklib.SdkVersionInfo
import com.android.tools.idea.configurations.ConfigurationManager
import com.android.tools.layoutlib.isLayoutLibTarget
import com.intellij.openapi.module.Module

/** Returns the range of values allowed for the `apiLevel` parameter of a `@Preview` in the given [module]. */
internal fun getSupportedApiLevels(module: Module?): IntRange {
  val apiLevels =
    module
      ?.let { ConfigurationManager.findExistingInstance(it) }
      ?.targets
      ?.filter { it.isLayoutLibTarget }
      ?.map { it.version.apiLevel }
      ?.takeIf { it.isNotEmpty() } ?: listOf(SdkVersionInfo.LOWEST_COMPILE_SDK_VERSION, SdkVersionInfo.HIGHEST_SUPPORTED_API)
  return apiLevels.min()..apiLevels.max()
}
