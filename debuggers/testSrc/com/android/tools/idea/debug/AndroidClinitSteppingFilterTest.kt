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

package com.android.tools.idea.debug

import com.google.common.truth.Truth.assertThat
import com.intellij.debugger.engine.SuspendContext
import com.intellij.debugger.engine.jdi.StackFrameProxy
import com.intellij.debugger.engine.jdi.ThreadReferenceProxy
import com.sun.jdi.Location
import com.sun.jdi.Method
import com.sun.jdi.VirtualMachine
import com.sun.jdi.request.StepRequest
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class AndroidClinitSteppingFilterTest {
  private val filter = AndroidClinitSteppingFilter()

  @Test
  fun clinitOnAndroidVm() {
    val context = mockContext(vmName = "Dalvik", frames = listOf(clinitMethod(), regularMethod()))

    assertThat(filter.isApplicable(context)).isTrue()
    assertThat(filter.getStepRequestDepth(context)).isEqualTo(StepRequest.STEP_OUT)
  }

  @Test
  fun constructorCalledFromClinitOnAndroidVm() {
    val context = mockContext(vmName = "Dalvik", frames = listOf(initMethod(), clinitMethod(), regularMethod()))

    assertThat(filter.isApplicable(context)).isTrue()
  }

  @Test
  fun nestedConstructorCalledFromClinitOnAndroidVm() {
    val context =
      mockContext(
        vmName = "Dalvik",
        frames = listOf(initMethod(), initMethod(), clinitMethod(), regularMethod()),
      )

    assertThat(filter.isApplicable(context)).isTrue()
  }

  @Test
  fun normalConstructorNotInClinit() {
    val context = mockContext(vmName = "Dalvik", frames = listOf(initMethod(), regularMethod()))

    assertThat(filter.isApplicable(context)).isFalse()
  }

  @Test
  fun regularMethodCalledFromClinit() {
    val context = mockContext(vmName = "Dalvik", frames = listOf(regularMethod(), clinitMethod(), regularMethod()))

    assertThat(filter.isApplicable(context)).isFalse()
  }

  @Test
  fun regularMethodCalledFromConstructorInClinit() {
    val context =
      mockContext(
        vmName = "Dalvik",
        frames = listOf(regularMethod(), initMethod(), clinitMethod(), regularMethod()),
      )

    assertThat(filter.isApplicable(context)).isFalse()
  }

  @Test
  fun nonAndroidVm() {
    val context =
      mockContext(
        vmName = "Java HotSpot(TM) 64-Bit Server VM",
        frames = listOf(initMethod(), clinitMethod(), regularMethod()),
      )

    assertThat(filter.isApplicable(context)).isFalse()
  }

  @Test
  fun nullContext() {
    assertThat(filter.isApplicable(null)).isFalse()
  }

  @Test
  fun nullCallerFrameReturnsFalse() {
    val vm = mock<VirtualMachine>()
    whenever(vm.name()).thenReturn("Dalvik")

    val method = initMethod()
    val location = mock<Location>()
    whenever(location.virtualMachine()).thenReturn(vm)
    whenever(location.method()).thenReturn(method)

    val topFrame = mock<StackFrameProxy>()
    whenever(topFrame.location()).thenReturn(location)

    val thread = mock<ThreadReferenceProxy>()
    whenever(thread.frameCount()).thenReturn(2)
    whenever(thread.frame(0)).thenReturn(topFrame)
    whenever(thread.frame(1)).thenReturn(null)

    val context = mock<SuspendContext>()
    whenever(context.frameProxy).thenReturn(topFrame)
    whenever(context.thread).thenReturn(thread)

    assertThat(filter.isApplicable(context)).isFalse()
  }

  @Test
  fun invalidMethodIdReturnsFalse() {
    val vm = mock<VirtualMachine>()
    whenever(vm.name()).thenReturn("Dalvik")

    val location = mock<Location>()
    whenever(location.virtualMachine()).thenReturn(vm)
    whenever(location.method()).thenThrow(IllegalArgumentException("Invalid method id"))

    val topFrame = mock<StackFrameProxy>()
    whenever(topFrame.location()).thenReturn(location)

    val thread = mock<ThreadReferenceProxy>()
    whenever(thread.frameCount()).thenReturn(1)

    val context = mock<SuspendContext>()
    whenever(context.frameProxy).thenReturn(topFrame)
    whenever(context.thread).thenReturn(thread)

    assertThat(filter.isApplicable(context)).isFalse()
  }

  private fun mockContext(vmName: String, frames: List<Method>): SuspendContext {
    val vm = mock<VirtualMachine>()
    whenever(vm.name()).thenReturn(vmName)

    val stackFrames = frames.map { method ->
      val location = mock<Location>()
      whenever(location.virtualMachine()).thenReturn(vm)
      whenever(location.method()).thenReturn(method)
      val frame = mock<StackFrameProxy>()
      whenever(frame.location()).thenReturn(location)
      frame
    }

    val thread = mock<ThreadReferenceProxy>()
    whenever(thread.frameCount()).thenReturn(stackFrames.size)
    stackFrames.forEachIndexed { index, frame -> whenever(thread.frame(index)).thenReturn(frame) }

    val context = mock<SuspendContext>()
    whenever(context.frameProxy).thenReturn(stackFrames.firstOrNull())
    whenever(context.thread).thenReturn(thread)
    return context
  }

  private fun clinitMethod(): Method = mock<Method>().also { whenever(it.isStaticInitializer).thenReturn(true) }

  private fun initMethod(): Method = mock<Method>().also { whenever(it.isConstructor).thenReturn(true) }

  private fun regularMethod(): Method = mock()
}
