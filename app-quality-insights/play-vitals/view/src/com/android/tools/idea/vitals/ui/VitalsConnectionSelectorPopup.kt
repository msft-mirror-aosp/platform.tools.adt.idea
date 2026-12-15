/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.idea.vitals.ui

import com.android.tools.idea.insights.Selection
import com.android.tools.idea.insights.ui.ConnectionSelectorPopup
import com.android.tools.idea.vitals.datamodel.VitalsConnection
import kotlinx.coroutines.CoroutineScope

class VitalsConnectionSelectorPopup(
  selection: Selection<VitalsConnection>,
  private val scope: CoroutineScope,
  onSelect: (VitalsConnection) -> Unit,
) :
  ConnectionSelectorPopup<VitalsConnection>(
    items = selection.items,
    isSuggested = { it.isPreferred },
    itemDisplayName = { it.displayName },
    itemAppId = { it.appId },
    noAppsBannerText = "Your Play Console account does not have access to Android Vitals for any app.",
    onSelect = onSelect,
  )
