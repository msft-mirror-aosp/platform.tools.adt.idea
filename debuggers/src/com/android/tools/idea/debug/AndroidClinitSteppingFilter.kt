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

import com.intellij.debugger.engine.DebuggerUtils
import com.intellij.debugger.engine.ExtraSteppingFilter
import com.intellij.debugger.engine.SuspendContext
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.impl.DebuggerUtilsEx
import com.sun.jdi.request.StepRequest

/**
 * Skips implicit class initialization (`<clinit>` and constructors called from `<clinit>`) when stepping on ART.
 *
 * Unlike HotSpot JVM, ART fires JDWP `StepEvent`s inside `<clinit>` (and `<init>` invoked by `<clinit>`) when a static field access
 * triggers class initialization during `STEP_INTO` (for example, the first call to a Kotlin `object` or `companion object` method).
 *
 * Trade-off: [ExtraSteppingFilter.isApplicable] does not receive the originating `RequestHint`, so when paused at an explicit breakpoint
 * inside `<clinit>`, steps that fall through to `processSteppingFilters` (such as stepping into a constructor, stepping out of a helper
 * back into `<clinit>`, or stepping into an inline function in another file) will also step out of `<clinit>`. Force Step Into bypasses
 * this filter.
 */
class AndroidClinitSteppingFilter : ExtraSteppingFilter {
  override fun isApplicable(context: SuspendContext?): Boolean {
    val frame = context?.frameProxy ?: return false
    val thread = context.thread ?: return false
    return try {
      val location = frame.location() ?: return false
      if (!DebuggerUtils.isAndroidVM(location.virtualMachine())) return false
      val method = DebuggerUtilsEx.getMethod(location) ?: return false
      if (method.isStaticInitializer) return true
      if (!method.isConstructor) return false

      val frameCount = thread.frameCount()
      for (i in 1 until frameCount) {
        val caller = thread.frame(i)?.location()?.let(DebuggerUtilsEx::getMethod) ?: return false
        if (caller.isStaticInitializer) return true
        if (!caller.isConstructor) return false
      }
      false
    } catch (_: EvaluateException) {
      false
    }
  }

  override fun getStepRequestDepth(context: SuspendContext?): Int = StepRequest.STEP_OUT
}
