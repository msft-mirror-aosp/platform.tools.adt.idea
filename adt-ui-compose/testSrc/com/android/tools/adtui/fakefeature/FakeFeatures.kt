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
package com.android.tools.adtui.fakefeature

import com.android.tools.adtui.compose.StudioComposePanel
import com.android.tools.adtui.compose.createPanelInSharedCode
import javax.swing.JComponent

// Stand-ins for feature code that shows Compose UI, used by StudioComposePanelTest. They are outside com.android.tools.adtui.compose
// because StudioComposePanel never names a panel after a class in that package.

/** Creates its panel directly, as most features do. */
class FakeFeature {
  val panel: JComponent = StudioComposePanel {}

  /** Creates its panel from a nested class, whose JVM name is `FakeFeature$Dialog`. */
  class Dialog {
    val panel: JComponent = StudioComposePanel {}
  }

  /** Creates a panel from an anonymous class, whose JVM name ends in a number, as in `FakeFeature$anonymousOwner$1`. */
  fun anonymousOwner(): PanelOwner =
    object : PanelOwner {
      override val panel: JComponent = StudioComposePanel {}
    }

  /** Creates a panel from a lambda. */
  fun panelFromLambda(): JComponent {
    val createPanel: () -> JComponent = { StudioComposePanel {} }
    return createPanel()
  }
}

/** What [FakeFeature.anonymousOwner] returns, so that a test can ask for the class that created the panel. */
interface PanelOwner {
  val panel: JComponent
}

/** Gets its panel from shared code in com.android.tools.adtui.compose, as a feature that opens a ComposeWizard does. */
class FakeWizardFeature {
  fun open(): JComponent = createPanelInSharedCode()
}
