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
package com.android.tools.idea.apk.viewer.resources.proto

import com.android.aapt.Resources.ResourceTable
import com.android.tools.idea.apk.viewer.ApkFileEditorComponent
import com.android.tools.idea.apk.viewer.resources.ResourceTablePanel
import javax.swing.JComponent
import org.jetbrains.annotations.VisibleForTesting

/** Viewer for Android App Bundle proto resource tables (`resources.pb`). */
internal class ProtoResourceTableViewer(content: ByteArray) : ApkFileEditorComponent {
  @VisibleForTesting val resourceTable: ResourceTable = ResourceTable.parseFrom(content)

  private val resourceTablePanel = ResourceTablePanel(ProtoResourceTableData(resourceTable))

  override fun getComponent(): JComponent = resourceTablePanel.panel

  override fun dispose() = Unit
}
