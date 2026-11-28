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
package com.android.tools.idea.streaming.core

import com.android.SdkConstants.PRIMARY_DISPLAY_ID
import com.android.mockito.kotlin.whenever
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.idea.streaming.xr.AbstractXrInputController
import com.android.tools.idea.testing.mockStatic
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.RunsInEdt
import java.awt.Dimension
import java.awt.Graphics2D
import java.awt.MouseInfo
import java.awt.Point
import java.awt.PointerInfo
import java.awt.Rectangle
import java.awt.image.BufferedImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Tests for shared multi-touch logic in [AbstractDisplayView]. */
@RunsInEdt
class AbstractDisplayViewTest {

  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()

  @get:Rule val ruleChain = RuleChain(projectRule, disposableRule, EdtRule())

  private lateinit var view: TestDisplayView
  private lateinit var fakeUi: FakeUi
  private val mousePosition = Point(25, 50)

  private val testRootDisposable
    get() = disposableRule.disposable

  @Before
  fun setUp() {
    val pointerInfo = mock<PointerInfo>().also { whenever(it.location).thenAnswer { Point(mousePosition) } }
    val mouseInfoMock = mockStatic<MouseInfo>(testRootDisposable)
    mouseInfoMock.whenever<Any?> { MouseInfo.getPointerInfo() }.thenReturn(pointerInfo)
  }

  private fun createView(width: Int, height: Int, displayRect: Rectangle) {
    view = TestDisplayView(projectRule.project, testRootDisposable)
    view.size = Dimension(width, height)
    view.setDisplayRect(displayRect)
    fakeUi = FakeUi(view, parentDisposable = testRootDisposable)
  }

  @Test
  fun testDrawMultiTouchFeedbackPreservesIncomingClip() {
    val displayRect = Rectangle(0, 0, 100, 200)
    createView(width = 100, height = 200, displayRect = displayRect)
    val viewportClip = Rectangle(0, 0, 50, 100)

    mousePosition.setLocation(25, 50)
    val image = BufferedImage(100, 200, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      g.clip = viewportClip
      view.drawFeedback(g, displayRect, dragging = true)
    } finally {
      g.dispose()
    }
    assertThat(hasNonTransparentPixelOutside(image, viewportClip)).isFalse()
    assertThat(image.getRGB(25, 50)).isNotEqualTo(0)
  }

  @Test
  fun testDrawMultiTouchFeedbackEmptyAndSmallDisplay() {
    val smallRect = Rectangle(0, 0, 20, 30)
    createView(width = 30, height = 30, displayRect = smallRect)
    mousePosition.setLocation(10, 15)

    val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      view.drawFeedback(g, smallRect, dragging = true)
      view.drawFeedback(g, Rectangle(0, 0, 0, 0), dragging = true)
      view.drawFeedback(g, Rectangle(5, 5, 0, 30), dragging = true)
      view.drawFeedback(g, Rectangle(5, 5, 20, 0), dragging = true)
    } finally {
      g.dispose()
    }
  }

  private class TestDisplayView(project: Project, parentDisposable: Disposable) :
    AbstractDisplayView(project, PRIMARY_DISPLAY_ID, "TestContextMenu") {

    override val deviceId: StreamingDeviceId = StreamingDeviceId.ofPhysicalDevice("test-serial")
    override val deviceType: DeviceType = DeviceType.HANDHELD
    override val apiLevel: Int = 34
    override val deviceDisplaySize: Dimension = Dimension(1080, 2340)
    override var displayOrientationQuadrants: Int = 0
    override val hardwareInput: HardwareInput = HardwareInput()
    override val xrInputController: AbstractXrInputController? = null
    override val isConnected: Boolean = true

    init {
      Disposer.register(parentDisposable, this)
    }

    fun setDisplayRect(rect: Rectangle) {
      projectionRectangle = rect
    }

    fun drawFeedback(graphics: Graphics2D, displayRectangle: Rectangle, dragging: Boolean) {
      drawMultiTouchFeedback(graphics, displayRectangle, dragging)
    }

    override fun sendTypedText(text: String) {}

    override fun computeActualSize(framing: Framing): Dimension = deviceDisplaySize

    override fun canZoom(): Boolean = true
  }
}

private fun hasNonTransparentPixelOutside(image: BufferedImage, allowed: Rectangle): Boolean {
  for (y in 0 until image.height) {
    for (x in 0 until image.width) {
      if (!allowed.contains(x, y) && image.getRGB(x, y) != 0) {
        return true
      }
    }
  }
  return false
}
