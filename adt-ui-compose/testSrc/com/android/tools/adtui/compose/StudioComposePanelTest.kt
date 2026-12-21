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
package com.android.tools.adtui.compose

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.window.WindowExceptionHandler
import com.android.tools.adtui.fakefeature.FakeFeature
import com.android.tools.adtui.fakefeature.FakeWizardFeature
import com.google.common.truth.Truth.assertThat
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.runInEdtAndGet
import javax.swing.JComponent
import javax.swing.JPanel
import org.junit.After
import org.junit.Rule
import org.junit.Test

class StudioComposePanelTest {
  /** Creating a [StudioComposePanel] needs the IDE application. */
  @get:Rule val applicationRule = ApplicationRule()

  @After
  fun removeFailureListener() {
    ComposePanelFailures.getInstance().listener = null
  }

  @Test
  fun explicitNameIsFollowedByANumber() {
    val instanceId = instanceIdOf { StudioComposePanel("avd.AddDeviceWizard") {} }

    assertThat(instanceId).matches("avd\\.AddDeviceWizard#\\d+")
  }

  @Test
  fun eachPanelGetsAHigherNumber() {
    val (first, second, third) = List(3) { numberOf(instanceIdOf { StudioComposePanel("avd.AddDeviceWizard") {} }) }

    assertThat(second).isGreaterThan(first)
    assertThat(third).isGreaterThan(second)
  }

  @Test
  fun panelWithoutNameIsNamedAfterTheClassThatCreatesIt() {
    assertThat(nameOf(instanceIdOf { FakeFeature().panel })).isEqualTo("FakeFeature")
  }

  @Test
  fun nestedClassKeepsItsOwnName() {
    assertThat(nameOf(instanceIdOf { FakeFeature.Dialog().panel })).isEqualTo("FakeFeature\$Dialog")
  }

  @Test
  fun anonymousClassKeepsItsNumber() {
    val owner = runInEdtAndGet { FakeFeature().anonymousOwner() }

    val name = nameOf(checkNotNull(owner.panel.composePanelInstanceId))

    assertThat(name).isEqualTo(owner.javaClass.name.substringAfterLast('.'))
    assertThat(name).matches("FakeFeature\\\$.*\\d")
  }

  @Test
  fun panelCreatedInLambdaIsNamedAfterTheClassAroundIt() {
    val name = nameOf(instanceIdOf { FakeFeature().panelFromLambda() })

    assertThat(name).startsWith("FakeFeature")
    assertThat(name).doesNotContain("/")
  }

  @Test
  fun lambdaSuffixIsRemoved() {
    assertThat(shortClassName("com.example.MyDialog\$\$Lambda/0x00000000a708d9b8")).isEqualTo("MyDialog")
  }

  @Test
  fun panelFromSharedCodeIsNamedAfterTheFeatureThatCalledIt() {
    assertThat(nameOf(instanceIdOf { FakeWizardFeature().open() })).isEqualTo("FakeWizardFeature")
  }

  @Test
  fun otherComponentsHaveNoInstanceId() {
    assertThat(runInEdtAndGet { JPanel().composePanelInstanceId }).isNull()
  }

  @Test
  @OptIn(ExperimentalComposeUiApi::class)
  fun panelCreatedWhileThereIsAFailureListenerReportsItsErrors() {
    val listener = RecordingListener()
    ComposePanelFailures.getInstance().listener = listener
    val (instanceId, exceptionHandler) =
      runInEdtAndGet {
        val panel = StudioComposePanel("avd.AddDeviceWizard") {}
        panel.composePanelInstanceId to exceptionHandlerOf(panel)
      }
    val error = IllegalStateException("from the panel")

    // What Compose does with an error that leaves the panel's code.
    val passedOn = thrownBy { checkNotNull(exceptionHandler).onException(error) }

    assertThat(passedOn).isSameAs(error)
    assertThat(listener.errors).containsExactly(instanceId to error)
  }

  @Test
  @OptIn(ExperimentalComposeUiApi::class)
  fun panelCreatedWithoutFailureListenerHasNoExceptionHandler() {
    val exceptionHandler = runInEdtAndGet { exceptionHandlerOf(StudioComposePanel("avd.AddDeviceWizard") {}) }

    assertThat(exceptionHandler).isNull()
  }

  /** The exception handler of the Compose panel inside a panel that [StudioComposePanel] returned. */
  @OptIn(ExperimentalComposeUiApi::class)
  private fun exceptionHandlerOf(panel: JComponent): WindowExceptionHandler? =
    panel.components.filterIsInstance<ComposePanel>().single().exceptionHandler

  /** Creates a panel on the EDT, the only thread Compose allows that on, and returns its instance ID. */
  private fun instanceIdOf(createPanel: () -> JComponent): String = runInEdtAndGet { checkNotNull(createPanel().composePanelInstanceId) }

  private fun nameOf(instanceId: String): String = instanceId.substringBeforeLast('#')

  private fun numberOf(instanceId: String): Long = instanceId.substringAfterLast('#').toLong()
}

/** Stands in for [ComposeWizard]: code in this package that creates a panel for whichever feature calls it. */
internal fun createPanelInSharedCode(): JComponent = StudioComposePanel {}
