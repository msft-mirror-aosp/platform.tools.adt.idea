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
package com.android.tools.rendering

import com.android.sdklib.AndroidVersion
import com.android.tools.configurations.Configuration
import com.android.tools.module.AndroidModuleInfo
import com.android.tools.rendering.api.RenderModelModule
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.CheckedDisposable
import com.intellij.openapi.util.Disposer
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.util.IncorrectOperationException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.Mockito.withSettings

class RenderContextTest {
  @Test
  fun sdkVersionsAreResolvedLazily() {
    val moduleInfo = mock(AndroidModuleInfo::class.java)
    `when`(moduleInfo.minSdkVersion).thenReturn(AndroidVersion(24))
    `when`(moduleInfo.targetSdkVersion).thenReturn(AndroidVersion(34))

    val module = mock(RenderModelModule::class.java)
    `when`(module.info).thenReturn(moduleInfo)
    val configuration = mock(Configuration::class.java)

    val context = RenderContext(module, configuration)

    verifyNoInteractions(module, moduleInfo)

    assertThat(context.minSdkVersion).isEqualTo(AndroidVersion(24))
    assertThat(context.minSdkVersion).isEqualTo(AndroidVersion(24))
    assertThat(context.targetSdkVersion).isEqualTo(AndroidVersion(34))
    assertThat(context.targetSdkVersion).isEqualTo(AndroidVersion(34))

    verify(moduleInfo, times(1)).minSdkVersion
    verify(moduleInfo, times(1)).targetSdkVersion
  }

  @Test
  fun sdkVersionsDefaultWhenModuleInfoIsNull() {
    val module = mock(RenderModelModule::class.java)
    `when`(module.info).thenReturn(null)
    val configuration = mock(Configuration::class.java)

    val context = RenderContext(module, configuration)

    assertThat(context.minSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
    assertThat(context.targetSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
  }

  @Test
  fun sdkVersionsDefaultWhenModuleIsDisposed() {
    val module = mock(RenderModelModule::class.java)
    `when`(module.isDisposed).thenReturn(true)
    val configuration = mock(Configuration::class.java)

    val context = RenderContext(module, configuration)

    assertThat(context.minSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
    assertThat(context.targetSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
    verify(module, never()).info
  }

  @Test
  fun sdkVersionsDefaultOnAlreadyDisposedException() {
    val module = mock(RenderModelModule::class.java)
    `when`(module.info).thenThrow(AlreadyDisposedException("Facet is disposed"))
    val configuration = mock(Configuration::class.java)

    val context = RenderContext(module, configuration)

    assertThat(context.minSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
    assertThat(context.targetSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
  }

  @Test
  fun sdkVersionsDefaultOnConcurrentDisposalExceptions() {
    val exceptions: List<Throwable> =
      listOf(
        IllegalStateException("disposed"),
        IncorrectOperationException("disposed"),
        AssertionError("disposed"),
      )
    for (exception in exceptions) {
      val minDisposed = AtomicBoolean(false)
      val minModule = mock(RenderModelModule::class.java)
      `when`(minModule.isDisposed).thenAnswer { minDisposed.get() }
      `when`(minModule.info).thenAnswer {
        minDisposed.set(true)
        throw exception
      }
      val minContext = RenderContext(minModule, mock(Configuration::class.java))
      assertThat(minContext.minSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
      verify(minModule, times(1)).info

      val targetDisposed = AtomicBoolean(false)
      val targetModule = mock(RenderModelModule::class.java)
      `when`(targetModule.isDisposed).thenAnswer { targetDisposed.get() }
      `when`(targetModule.info).thenAnswer {
        targetDisposed.set(true)
        throw exception
      }
      val targetContext = RenderContext(targetModule, mock(Configuration::class.java))
      assertThat(targetContext.targetSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
      verify(targetModule, times(1)).info
    }
  }

  @Test
  fun sdkVersionsPropagateExceptionsWhenModuleNotDisposed() {
    val exceptions: List<Pair<Class<out Throwable>, Throwable>> =
      listOf(
        IllegalStateException::class.java to IllegalStateException("boom"),
        IncorrectOperationException::class.java to IncorrectOperationException("boom"),
        AssertionError::class.java to AssertionError("boom"),
        ProcessCanceledException::class.java to ProcessCanceledException(),
      )
    for ((expectedType, exception) in exceptions) {
      val module = mock(RenderModelModule::class.java)
      `when`(module.isDisposed).thenReturn(false)
      `when`(module.info).thenThrow(exception)
      val context = RenderContext(module, mock(Configuration::class.java))

      assertThrows(expectedType) { context.minSdkVersion }
      assertThrows(expectedType) { context.targetSdkVersion }
    }
  }

  @Test
  fun sdkVersionsDefaultWhenModuleInfoDisposableIsDisposed() {
    val moduleInfo = mock(AndroidModuleInfo::class.java, withSettings().extraInterfaces(Disposable::class.java))
    Disposer.dispose(moduleInfo as Disposable)

    val module = mock(RenderModelModule::class.java)
    `when`(module.isDisposed).thenReturn(false)
    `when`(module.info).thenReturn(moduleInfo)
    val context = RenderContext(module, mock(Configuration::class.java))

    assertThat(context.minSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
    assertThat(context.targetSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
    verify(moduleInfo, never()).minSdkVersion
    verify(moduleInfo, never()).targetSdkVersion
  }

  @Test
  fun sdkVersionsDefaultWhenModuleInfoCheckedDisposableIsDisposed() {
    val moduleInfo = mock(AndroidModuleInfo::class.java, withSettings().extraInterfaces(CheckedDisposable::class.java))
    `when`((moduleInfo as CheckedDisposable).isDisposed).thenReturn(true)

    val module = mock(RenderModelModule::class.java)
    `when`(module.isDisposed).thenReturn(false)
    `when`(module.info).thenReturn(moduleInfo)
    val context = RenderContext(module, mock(Configuration::class.java))

    assertThat(context.minSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
    assertThat(context.targetSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
    verify(moduleInfo, never()).minSdkVersion
    verify(moduleInfo, never()).targetSdkVersion
  }

  @Test
  fun sdkVersionsDefaultOnConcurrentModuleInfoDisposalExceptions() {
    val exceptions: List<Throwable> =
      listOf(
        IllegalStateException("service is disposed"),
        IncorrectOperationException("service is disposed"),
        AssertionError("facet is disposed"),
      )
    for (exception in exceptions) {
      val minModuleInfo = mock(AndroidModuleInfo::class.java, withSettings().extraInterfaces(Disposable::class.java))
      `when`(minModuleInfo.minSdkVersion).thenAnswer {
        Disposer.dispose(minModuleInfo as Disposable)
        throw exception
      }
      val minModule = mock(RenderModelModule::class.java)
      `when`(minModule.isDisposed).thenReturn(false)
      `when`(minModule.info).thenReturn(minModuleInfo)
      val minContext = RenderContext(minModule, mock(Configuration::class.java))
      assertThat(minContext.minSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
      verify(minModuleInfo, times(1)).minSdkVersion

      val targetModuleInfo = mock(AndroidModuleInfo::class.java, withSettings().extraInterfaces(Disposable::class.java))
      `when`(targetModuleInfo.targetSdkVersion).thenAnswer {
        Disposer.dispose(targetModuleInfo as Disposable)
        throw exception
      }
      val targetModule = mock(RenderModelModule::class.java)
      `when`(targetModule.isDisposed).thenReturn(false)
      `when`(targetModule.info).thenReturn(targetModuleInfo)
      val targetContext = RenderContext(targetModule, mock(Configuration::class.java))
      assertThat(targetContext.targetSdkVersion).isEqualTo(AndroidVersion.DEFAULT)
      verify(targetModuleInfo, times(1)).targetSdkVersion
    }
  }

  @Test
  fun sdkVersionsRethrowCancellationExceptionsEvenWhenDisposed() {
    val exceptions: List<Pair<Class<out Throwable>, () -> Throwable>> =
      listOf(
        ProcessCanceledException::class.java to { ProcessCanceledException() },
        CancellationException::class.java to { CancellationException("cancelled") },
      )
    for ((expectedType, exceptionFactory) in exceptions) {
      // Concurrent module disposal during module.info
      val minDisposed = AtomicBoolean(false)
      val minModule = mock(RenderModelModule::class.java)
      `when`(minModule.isDisposed).thenAnswer { minDisposed.get() }
      `when`(minModule.info).thenAnswer {
        minDisposed.set(true)
        throw exceptionFactory()
      }
      val minContext = RenderContext(minModule, mock(Configuration::class.java))
      assertThrows(expectedType) { minContext.minSdkVersion }

      val targetDisposed = AtomicBoolean(false)
      val targetModule = mock(RenderModelModule::class.java)
      `when`(targetModule.isDisposed).thenAnswer { targetDisposed.get() }
      `when`(targetModule.info).thenAnswer {
        targetDisposed.set(true)
        throw exceptionFactory()
      }
      val targetContext = RenderContext(targetModule, mock(Configuration::class.java))
      assertThrows(expectedType) { targetContext.targetSdkVersion }

      // Concurrent moduleInfo disposal during minSdkVersion/targetSdkVersion
      val minModuleInfo = mock(AndroidModuleInfo::class.java, withSettings().extraInterfaces(Disposable::class.java))
      `when`(minModuleInfo.minSdkVersion).thenAnswer {
        Disposer.dispose(minModuleInfo as Disposable)
        throw exceptionFactory()
      }
      val minInfoModule = mock(RenderModelModule::class.java)
      `when`(minInfoModule.isDisposed).thenReturn(false)
      `when`(minInfoModule.info).thenReturn(minModuleInfo)
      val minInfoContext = RenderContext(minInfoModule, mock(Configuration::class.java))
      assertThrows(expectedType) { minInfoContext.minSdkVersion }

      val targetModuleInfo = mock(AndroidModuleInfo::class.java, withSettings().extraInterfaces(Disposable::class.java))
      `when`(targetModuleInfo.targetSdkVersion).thenAnswer {
        Disposer.dispose(targetModuleInfo as Disposable)
        throw exceptionFactory()
      }
      val targetInfoModule = mock(RenderModelModule::class.java)
      `when`(targetInfoModule.isDisposed).thenReturn(false)
      `when`(targetInfoModule.info).thenReturn(targetModuleInfo)
      val targetInfoContext = RenderContext(targetInfoModule, mock(Configuration::class.java))
      assertThrows(expectedType) { targetInfoContext.targetSdkVersion }

      // Cancellation does not cache AndroidVersion.DEFAULT in the lazy delegates
      val retryInfo = mock(AndroidModuleInfo::class.java)
      `when`(retryInfo.minSdkVersion).thenThrow(exceptionFactory()).thenReturn(AndroidVersion(26))
      `when`(retryInfo.targetSdkVersion).thenThrow(exceptionFactory()).thenReturn(AndroidVersion(35))
      val retryModule = mock(RenderModelModule::class.java)
      `when`(retryModule.isDisposed).thenReturn(false)
      `when`(retryModule.info).thenReturn(retryInfo)
      val retryContext = RenderContext(retryModule, mock(Configuration::class.java))
      assertThrows(expectedType) { retryContext.minSdkVersion }
      assertThat(retryContext.minSdkVersion).isEqualTo(AndroidVersion(26))
      assertThrows(expectedType) { retryContext.targetSdkVersion }
      assertThat(retryContext.targetSdkVersion).isEqualTo(AndroidVersion(35))
    }
  }

  @Test
  fun sdkVersionsPropagateModuleInfoExceptionsWhenNotDisposed() {
    val exceptions: List<Pair<Class<out Throwable>, Throwable>> =
      listOf(
        IllegalStateException::class.java to IllegalStateException("boom"),
        IncorrectOperationException::class.java to IncorrectOperationException("boom"),
        AssertionError::class.java to AssertionError("boom"),
        ProcessCanceledException::class.java to ProcessCanceledException(),
      )
    for ((expectedType, exception) in exceptions) {
      val moduleInfo = mock(AndroidModuleInfo::class.java, withSettings().extraInterfaces(Disposable::class.java))
      `when`(moduleInfo.minSdkVersion).thenThrow(exception)
      `when`(moduleInfo.targetSdkVersion).thenThrow(exception)
      val module = mock(RenderModelModule::class.java)
      `when`(module.isDisposed).thenReturn(false)
      `when`(module.info).thenReturn(moduleInfo)
      val context = RenderContext(module, mock(Configuration::class.java))

      assertThrows(expectedType) { context.minSdkVersion }
      assertThrows(expectedType) { context.targetSdkVersion }
    }
  }
}
