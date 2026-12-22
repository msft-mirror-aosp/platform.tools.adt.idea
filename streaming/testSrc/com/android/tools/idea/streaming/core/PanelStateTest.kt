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

import com.android.tools.idea.streaming.core.PanelState.SplitPanelState
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Tests for [PanelState]. */
@RunWith(JUnit4::class)
class PanelStateTest {

  @Test
  fun testEqualStatesHaveEqualHashCodes() {
    assertEqualWithSameHash(PanelState(0), PanelState(0))
    assertEqualWithSameHash(
      SplitPanelState(SplitType.HORIZONTAL, 0.25, PanelState(0), PanelState(1)),
      SplitPanelState(SplitType.HORIZONTAL, 0.25, PanelState(0), PanelState(1)),
    )
    assertEqualWithSameHash(
      PanelState(SplitType.HORIZONTAL, 0.25, PanelState(0), PanelState(1)),
      PanelState(SplitType.HORIZONTAL, 0.25, PanelState(0), PanelState(1)),
    )
  }

  @Test
  fun testDifferentSplitTypeOrProportion() {
    val base = PanelState(SplitType.HORIZONTAL, 0.25, PanelState(0), PanelState(1))
    val vertical = PanelState(SplitType.VERTICAL, 0.25, PanelState(0), PanelState(1))
    val shifted = PanelState(SplitType.HORIZONTAL, 0.75, PanelState(0), PanelState(1))
    assertThat(base).isNotEqualTo(vertical)
    assertThat(base).isNotEqualTo(shifted)
  }

  @Test
  fun testUnequalStates() {
    val display = PanelState(0)
    assertThat(display).isNotEqualTo(PanelState(1))
    assertThat(display).isNotEqualTo(PanelState(SplitType.HORIZONTAL, 0.5, PanelState(0), PanelState(1)))

    val split = SplitPanelState(SplitType.HORIZONTAL, 0.5, PanelState(0), PanelState(1))
    assertThat(split).isNotEqualTo(SplitPanelState(SplitType.HORIZONTAL, 0.5, PanelState(2), PanelState(1)))
    assertThat(split).isNotEqualTo(SplitPanelState(SplitType.HORIZONTAL, 0.5, PanelState(0), PanelState(2)))
  }

  @Test
  fun testEqualsForSameInstanceNullAndDifferentType() {
    val display = PanelState(0)
    val split = SplitPanelState(SplitType.HORIZONTAL, 0.5, PanelState(0), PanelState(1))
    // Call equals directly because Truth skips it when both references are the same.
    assertThat(display.equals(display)).isTrue()
    assertThat(display.equals(null)).isFalse()
    assertThat(display.equals(split)).isFalse()
    assertThat(split.equals(split)).isTrue()
    assertThat(split.equals(null)).isFalse()
    assertThat(split.equals(display)).isFalse()
  }

  private fun assertEqualWithSameHash(first: Any, second: Any) {
    assertThat(first).isEqualTo(second)
    assertThat(first.hashCode()).isEqualTo(second.hashCode())
  }
}
