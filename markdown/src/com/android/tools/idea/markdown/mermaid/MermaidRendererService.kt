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
package com.android.tools.idea.markdown.mermaid

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceOrNull

/** The application-wide [MermaidRenderer], so that all surfaces share one cache. */
@Service(Service.Level.APP)
class MermaidRendererService : MermaidRenderer by DefaultMermaidRenderer() {
  companion object {
    @JvmStatic fun getInstance(): MermaidRenderer = service<MermaidRendererService>()

    @JvmStatic
    fun getInstanceOrNull(): MermaidRenderer? =
      ApplicationManager.getApplication()?.takeIf { !it.isDisposed }?.serviceOrNull<MermaidRendererService>()
  }
}
