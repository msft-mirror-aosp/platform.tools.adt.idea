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
package com.android.tools.idea.wear.preview

import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.surface.DesignSurface
import com.android.tools.idea.preview.actions.CommonPreviewActionManager
import com.android.tools.idea.preview.actions.visibleOnlyInStaticPreview
import com.android.tools.idea.uibuilder.scene.LayoutlibSceneManager
import com.android.tools.idea.uibuilder.surface.NavigationHandler
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import java.awt.Component
import java.awt.Point
import kotlin.coroutines.cancellation.CancellationException

/** [CommonPreviewActionManager] for Wear Tile previews. */
internal class WearTilePreviewActionManager(
  surface: DesignSurface<LayoutlibSceneManager>,
  navigationHandler: NavigationHandler,
) : CommonPreviewActionManager(surface, navigationHandler) {

  override fun getPopupMenuActions(leafComponent: NlComponent?, source: Component, point: Point): DefaultActionGroup =
    super.getPopupMenuActions(leafComponent, source, point).apply {
      val aiActions =
        WearTilePreviewAiActionProvider.EP_NAME.extensionList.flatMap { provider ->
          try {
            provider.getContextMenuActions()
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            if (e is ControlFlowException) throw e
            thisLogger().warn("Failed to collect Wear Tile preview AI actions from ${provider.javaClass.name}", e)
            emptyList()
          }
        }
      if (aiActions.isNotEmpty()) {
        add((listOf(Separator()) + aiActions).visibleOnlyInStaticPreview())
      }
    }
}
