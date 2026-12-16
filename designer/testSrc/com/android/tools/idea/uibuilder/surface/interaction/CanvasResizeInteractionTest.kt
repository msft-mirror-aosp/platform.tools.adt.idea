/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.uibuilder.surface.interaction

import com.android.SdkConstants
import com.android.resources.Density
import com.android.tools.configurations.ConversionUtil
import com.android.tools.idea.common.fixtures.ModelBuilder
import com.android.tools.idea.common.fixtures.MouseEventBuilder
import com.android.tools.idea.common.scene.SceneManager
import com.android.tools.idea.common.surface.InteractionInformation
import com.android.tools.idea.common.surface.MouseDraggedEvent
import com.android.tools.idea.common.surface.MousePressedEvent
import com.android.tools.idea.common.surface.MouseReleasedEvent
import com.android.tools.idea.uibuilder.analytics.ResizeTracker
import com.android.tools.idea.uibuilder.scene.SceneTest
import com.android.tools.idea.uibuilder.surface.NlDesignSurface
import com.intellij.testFramework.ExtensionTestUtil
import java.awt.Dimension
import org.mockito.kotlin.whenever

class CanvasResizeInteractionTest : SceneTest() {
  override fun createModel(): ModelBuilder =
    model(
      "linear.xml",
      component(SdkConstants.LINEAR_LAYOUT).withMockView().withBounds(0, 0, 90, 90).matchParentWidth().matchParentHeight(),
    )

  fun testCanvasClickWithoutDragKeepsStartingSize() {
    var resizeReported = false
    ExtensionTestUtil.maskExtensions(
      ResizeTracker.EP_NAME,
      listOf(
        object : ResizeTracker {
          override fun isApplicable(sceneManager: SceneManager): Boolean = true

          override fun reportResizeStopped(sceneManager: SceneManager, widthDp: Int, heightDp: Int, dpi: Int) {
            assertTrue(widthDp != 0)
            assertTrue(heightDp != 0)
            resizeReported = true
          }
        }
      ),
      myFixture.testRootDisposable,
    )

    val configuration = mySceneManager.model.configuration
    val canvasResizeInteraction = CanvasResizeInteraction(myScene.designSurface as NlDesignSurface, myScreen.screen, configuration)

    val mouseEvent = MouseReleasedEvent(MouseEventBuilder(90, 90).build(), InteractionInformation(90, 90, 0))
    canvasResizeInteraction.commit(mouseEvent)
    assertFalse("Resize should not happen if the mouse is not dragged", resizeReported)
  }

  fun testResizeCappedAtMax() {
    val configuration = mySceneManager.model.configuration
    // Current limit is 3000dp
    val expectedMaxDp = 3000
    val roundingDevice =
      configuration.settings.devices.first { device ->
        val dpi = device.defaultHardware.screen?.pixelDensity?.dpiValue ?: return@first false
        ConversionUtil.dpToPx(expectedMaxDp, dpi) > expectedMaxDp * dpi / Density.DEFAULT_DENSITY
      }
    configuration.setDevice(roundingDevice, true)
    val dpi = configuration.density.dpiValue
    val scale = dpi.toDouble() / Density.DEFAULT_DENSITY
    val expectedMaxPx = ConversionUtil.dpToPx(expectedMaxDp, dpi)
    assertTrue(
      "Expected a density where dpToPx($expectedMaxDp, $dpi) rounds above truncation",
      expectedMaxPx > expectedMaxDp * dpi / Density.DEFAULT_DENSITY,
    )

    // Drag target > 3000dp. e.g. 5000dp
    val targetDp = 5000
    val targetPx = (targetDp * scale).toInt()

    val surface = myScene.designSurface as NlDesignSurface
    whenever(surface.viewSize).thenReturn(Dimension(1000, 1000))
    val interaction = CanvasResizeInteraction(surface, myScreen.screen, configuration)

    val startX = 0
    val startY = 0
    interaction.begin(MousePressedEvent(MouseEventBuilder(startX, startY).build(), InteractionInformation(startX, startY, 0)))

    val dragEvent = MouseDraggedEvent(MouseEventBuilder(targetPx, targetPx).build(), InteractionInformation(startX, startY, 0))
    interaction.update(dragEvent)

    interaction.commit(dragEvent)

    val screenSize = configuration.device!!.getScreenSize(configuration.deviceState!!.orientation)!!
    assertEquals(expectedMaxPx, screenSize.width)
    assertEquals(expectedMaxPx, screenSize.height)
  }

  fun testResizeCappedAtMin() {
    val configuration = mySceneManager.model.configuration
    val roundingDevice =
      configuration.settings.devices.first { device ->
        val dpi = device.defaultHardware.screen?.pixelDensity?.dpiValue ?: return@first false
        ConversionUtil.dpToPx(1, dpi) > maxOf(1, dpi / Density.DEFAULT_DENSITY)
      }
    configuration.setDevice(roundingDevice, true)
    val dpi = configuration.density.dpiValue
    val expectedMinPx = maxOf(1, ConversionUtil.dpToPx(1, dpi))
    assertTrue(
      "Expected a density where dpToPx(1, $dpi) rounds above truncation",
      expectedMinPx > maxOf(1, dpi / Density.DEFAULT_DENSITY),
    )

    val surface = myScene.designSurface as NlDesignSurface
    whenever(surface.viewSize).thenReturn(Dimension(1000, 1000))
    val interaction = CanvasResizeInteraction(surface, myScreen.screen, configuration)
    val startInfo = InteractionInformation(0, 0, 0)
    interaction.begin(MousePressedEvent(MouseEventBuilder(0, 0).build(), startInfo))
    val dragEvent = MouseDraggedEvent(MouseEventBuilder(-1000, -1000).build(), startInfo)
    interaction.update(dragEvent)
    interaction.commit(dragEvent)

    val screenSize = configuration.device!!.getScreenSize(configuration.deviceState!!.orientation)!!
    assertEquals(expectedMinPx, screenSize.width)
    assertEquals(expectedMinPx, screenSize.height)
  }
}
