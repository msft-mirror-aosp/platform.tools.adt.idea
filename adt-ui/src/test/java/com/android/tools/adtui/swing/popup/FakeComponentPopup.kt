/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.adtui.swing.popup

import java.awt.Dimension
import javax.swing.JComponent

/** Fake custom component popup for tests to verify content. */
class FakeComponentPopup(
  val contentPanel: JComponent,
  val preferableFocusComponent: JComponent?,
  focusable: Boolean,
  requestFocus: Boolean,
  minSize: Dimension? = null,
) : FakeJBPopup<Unit>(emptyList(), isRequestFocus = requestFocus) {
  private var currentSize: Dimension? = null

  init {
    minimumSize = minSize
  }

  override fun onShow() {
    if (currentSize == null) {
      currentSize = computePreferredSize()
    }
  }

  override fun getContent() = contentPanel

  override fun getComponent(): JComponent = contentPanel

  override fun getSize(): Dimension = currentSize?.let(::Dimension) ?: computePreferredSize()

  override fun setSize(size: Dimension) {
    currentSize = Dimension(size)
  }

  override fun pack(width: Boolean, height: Boolean) {
    if (!isVisible || (!width && !height)) return
    val pref = computePreferredSize()
    val next = size
    if (width) next.width = pref.width
    if (height) next.height = pref.height
    currentSize = next
  }

  private fun computePreferredSize(): Dimension {
    val pref = contentPanel.preferredSize
    val min = minimumSize
    return Dimension(maxOf(pref.width, min?.width ?: 0), maxOf(pref.height, min?.height ?: 0))
  }
}
