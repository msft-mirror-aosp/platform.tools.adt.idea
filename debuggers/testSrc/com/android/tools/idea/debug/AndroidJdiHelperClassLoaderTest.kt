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
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.DebugProcessListener
import com.intellij.debugger.engine.JVMNameUtil
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.jdi.VirtualMachineProxyImpl
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.util.UserDataHolderBase
import com.sun.jdi.ArrayReference
import com.sun.jdi.ArrayType
import com.sun.jdi.ByteValue
import com.sun.jdi.ClassLoaderReference
import com.sun.jdi.ClassType
import com.sun.jdi.Method
import com.sun.jdi.ObjectCollectedException
import com.sun.jdi.ObjectReference
import com.sun.jdi.VMDisconnectedException
import com.sun.jdi.Value
import com.sun.jdi.VirtualMachine
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class AndroidJdiHelperClassLoaderTest {
  private class DummyHelper

  private class AnotherDummyHelper

  private val loader = AndroidJdiHelperClassLoader()
  private val userData = UserDataHolderBase()
  private val listeners = mutableListOf<DebugProcessListener>()
  private val keptInSuspendContext = mutableListOf<ObjectReference>()

  private lateinit var vm: VirtualMachine
  private lateinit var vmProxy: VirtualMachineProxyImpl
  private lateinit var debugProcess: DebugProcessImpl
  private lateinit var context: EvaluationContextImpl
  private lateinit var inMemoryClassLoaderType: ClassType
  private lateinit var inMemoryCtor: Method
  private lateinit var byteBufferType: ClassType
  private lateinit var byteBufferWrapMethod: Method
  private lateinit var byteBufferRef: ObjectReference
  private lateinit var byteArrayType: ArrayType
  private lateinit var byteArrayRef: ArrayReference

  @Before
  fun setUp() {
    vm = mock()
    whenever(vm.mirrorOf(any<Byte>())).thenReturn(mock<ByteValue>())

    vmProxy = mock()
    whenever(vmProxy.virtualMachine).thenReturn(vm)
    whenever(vmProxy.getUserData(any<Key<Any>>())).thenAnswer { inv ->
      userData.getUserData(inv.getArgument<Key<Any>>(0))
    }
    doAnswer { inv ->
        userData.putUserData(inv.getArgument<Key<Any>>(0), inv.getArgument(1))
      }
      .whenever(vmProxy)
      .putUserData(any<Key<Any>>(), anyOrNull())
    whenever(vmProxy.putUserDataIfAbsent(any<Key<Any>>(), any())).thenAnswer { inv ->
      userData.putUserDataIfAbsent(inv.getArgument<Key<Any>>(0), inv.getArgument(1))
    }

    debugProcess = mock()
    doAnswer { inv ->
        listeners.add(inv.getArgument(0))
      }
      .whenever(debugProcess)
      .addDebugProcessListener(any())
    doAnswer { inv ->
        listeners.remove(inv.getArgument(0))
      }
      .whenever(debugProcess)
      .removeDebugProcessListener(any())

    context = mock()
    whenever(context.virtualMachineProxy).thenReturn(vmProxy)
    whenever(context.debugProcess).thenReturn(debugProcess)
    whenever(context.withAutoLoadClasses(true)).thenReturn(context)
    doAnswer { inv ->
        val value = inv.getArgument<Value?>(0)
        if (value is ObjectReference) {
          value.disableCollection()
          keptInSuspendContext.add(value)
        }
      }
      .whenever(context)
      .keep(anyOrNull())
    whenever(context.computeAndKeep(any<ThrowableComputable<Value, EvaluateException>>())).thenAnswer { inv ->
      val computable = inv.getArgument<ThrowableComputable<Value, EvaluateException>>(0)
      val value = computable.compute()
      context.keep(value)
      value
    }

    inMemoryCtor = mock()
    inMemoryClassLoaderType = mock()
    whenever(
        inMemoryClassLoaderType.concreteMethodByName(
          JVMNameUtil.CONSTRUCTOR_NAME,
          "(Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V",
        )
      )
      .thenReturn(inMemoryCtor)

    byteBufferWrapMethod = mock()
    byteBufferType = mock()
    whenever(byteBufferType.concreteMethodByName("wrap", "([B)Ljava/nio/ByteBuffer;")).thenReturn(byteBufferWrapMethod)
    byteBufferRef = mock()

    byteArrayType = mock()
    byteArrayRef = mock()
    whenever(byteArrayRef.virtualMachine()).thenReturn(vm)

    whenever(debugProcess.findClass(eq(context), eq("dalvik.system.InMemoryDexClassLoader"), anyOrNull()))
      .thenReturn(inMemoryClassLoaderType)
    whenever(debugProcess.findClass(eq(context), eq("byte[]"), anyOrNull())).thenReturn(byteArrayType)
    whenever(debugProcess.newInstance(eq(byteArrayType), any())).thenReturn(byteArrayRef)
    whenever(debugProcess.findClass(eq(context), eq("java.nio.ByteBuffer"), anyOrNull())).thenReturn(byteBufferType)
    whenever(debugProcess.invokeMethod(eq(context), eq(byteBufferType), eq(byteBufferWrapMethod), any(), eq(true)))
      .thenReturn(byteBufferRef)
  }

  private fun mockTrackedClassLoader(): Pair<ClassLoaderReference, IntArray> {
    val gcDisableCount = intArrayOf(0)
    val classLoader = mock<ClassLoaderReference>()
    doAnswer { gcDisableCount[0]++ }.whenever(classLoader).disableCollection()
    doAnswer { gcDisableCount[0]-- }.whenever(classLoader).enableCollection()
    return classLoader to gcDisableCount
  }

  private fun simulateSuspendContextResume() {
    for (ref in keptInSuspendContext) {
      ref.enableCollection()
    }
    keptInSuspendContext.clear()
  }

  @Test
  fun pinsClassLoaderAcrossSuspendResume() {
    val (classLoader, gcDisableCount) = mockTrackedClassLoader()
    val helperClassType = mock<ClassType>()
    whenever(debugProcess.newInstance(eq(context), eq(inMemoryClassLoaderType), eq(inMemoryCtor), any(), eq(0), eq(true)))
      .thenReturn(classLoader)
    whenever(debugProcess.findClass(eq(context), eq(DummyHelper::class.java.name), eq(classLoader))).thenReturn(helperClassType)

    val result = loader.getHelperClass(DummyHelper::class.java, context)

    assertSame(helperClassType, result)
    // Kept by both SuspendContext (via computeAndKeep) and session cache (via disableCollection).
    assertThat(gcDisableCount[0]).isEqualTo(2)
    assertThat(keptInSuspendContext).contains(byteBufferRef)
    assertThat(keptInSuspendContext).contains(classLoader)

    // Resuming the SuspendContext releases only the context-scoped pin, keeping the loader pinned for the session.
    simulateSuspendContextResume()
    assertThat(gcDisableCount[0]).isEqualTo(1)
  }

  @Test
  fun returnsCachedClassTypeWithoutReloading() {
    val (classLoader, gcDisableCount) = mockTrackedClassLoader()
    val helperClassType = mock<ClassType>()
    whenever(debugProcess.newInstance(eq(context), eq(inMemoryClassLoaderType), eq(inMemoryCtor), any(), eq(0), eq(true)))
      .thenReturn(classLoader)
    whenever(debugProcess.findClass(eq(context), eq(DummyHelper::class.java.name), eq(classLoader))).thenReturn(helperClassType)

    val first = loader.getHelperClass(DummyHelper::class.java, context)
    simulateSuspendContextResume()
    val second = loader.getHelperClass(DummyHelper::class.java, context)

    assertSame(helperClassType, first)
    assertSame(helperClassType, second)
    assertThat(gcDisableCount[0]).isEqualTo(1)
    verify(debugProcess, times(1)).newInstance(eq(context), eq(inMemoryClassLoaderType), eq(inMemoryCtor), any(), eq(0), eq(true))
  }

  @Test
  fun deduplicatesConcurrentLoadDuringDmtFork() {
    val (outerClassLoader, outerGcDisableCount) = mockTrackedClassLoader()
    val (innerClassLoader, innerGcDisableCount) = mockTrackedClassLoader()
    val outerClassType = mock<ClassType>()
    val innerClassType = mock<ClassType>()

    whenever(debugProcess.findClass(eq(context), eq(DummyHelper::class.java.name), eq(outerClassLoader))).thenReturn(outerClassType)
    whenever(debugProcess.findClass(eq(context), eq(DummyHelper::class.java.name), eq(innerClassLoader))).thenReturn(innerClassType)

    var invocationCount = 0
    whenever(debugProcess.newInstance(eq(context), eq(inMemoryClassLoaderType), eq(inMemoryCtor), any(), eq(0), eq(true))).thenAnswer {
      invocationCount++
      if (invocationCount == 1) {
        // Simulate a DMT fork completing a concurrent load before the outer call returns.
        val innerResult = loader.getHelperClass(DummyHelper::class.java, context)
        assertSame(innerClassType, innerResult)
        outerClassLoader
      } else {
        innerClassLoader
      }
    }

    val outerResult = loader.getHelperClass(DummyHelper::class.java, context)
    simulateSuspendContextResume()

    // Both callers receive the winning cached ClassType; only the winner stays session-pinned.
    assertSame(innerClassType, outerResult)
    assertThat(innerGcDisableCount[0]).isEqualTo(1)
    assertThat(outerGcDisableCount[0]).isEqualTo(0)
  }

  @Test
  fun releasesClassLoadersAndRemovesListenerOnProcessDetached() {
    val (classLoader, gcDisableCount) = mockTrackedClassLoader()
    val helperClassType = mock<ClassType>()
    whenever(debugProcess.newInstance(eq(context), eq(inMemoryClassLoaderType), eq(inMemoryCtor), any(), eq(0), eq(true)))
      .thenReturn(classLoader)
    whenever(debugProcess.findClass(eq(context), eq(DummyHelper::class.java.name), eq(classLoader))).thenReturn(helperClassType)

    loader.getHelperClass(DummyHelper::class.java, context)
    simulateSuspendContextResume()
    assertThat(gcDisableCount[0]).isEqualTo(1)
    assertThat(listeners).hasSize(1)

    val listener = listeners.single()
    listener.processDetached(debugProcess, true)

    assertThat(gcDisableCount[0]).isEqualTo(0)
    assertThat(listeners).isEmpty()
    verify(debugProcess).removeDebugProcessListener(listener)
  }

  @Test
  fun processDetachedIgnoresCollectedAndDisconnectedExceptions() {
    val classLoader1 = mock<ClassLoaderReference>()
    val classLoader2 = mock<ClassLoaderReference>()
    val classType1 = mock<ClassType>()
    val classType2 = mock<ClassType>()

    whenever(debugProcess.newInstance(eq(context), eq(inMemoryClassLoaderType), eq(inMemoryCtor), any(), eq(0), eq(true)))
      .thenReturn(classLoader1, classLoader2)
    whenever(debugProcess.findClass(eq(context), eq(DummyHelper::class.java.name), eq(classLoader1))).thenReturn(classType1)
    whenever(debugProcess.findClass(eq(context), eq(AnotherDummyHelper::class.java.name), eq(classLoader2))).thenReturn(classType2)

    loader.getHelperClass(DummyHelper::class.java, context)
    loader.getHelperClass(AnotherDummyHelper::class.java, context)

    doAnswer { throw ObjectCollectedException() }.whenever(classLoader1).enableCollection()
    doAnswer { throw VMDisconnectedException() }.whenever(classLoader2).enableCollection()

    val listener = listeners.single()
    listener.processDetached(debugProcess, false)

    verify(classLoader1).enableCollection()
    verify(classLoader2).enableCollection()
    verify(debugProcess).removeDebugProcessListener(listener)
  }

  @Test
  fun returnsNullWhenWrapToByteBufferReturnsNull() {
    whenever(debugProcess.invokeMethod(eq(context), eq(byteBufferType), eq(byteBufferWrapMethod), any(), eq(true))).thenReturn(null)

    val result = loader.getHelperClass(DummyHelper::class.java, context)

    assertThat(result).isNull()
    verify(debugProcess, never()).newInstance(eq(context), eq(inMemoryClassLoaderType), eq(inMemoryCtor), any(), eq(0), eq(true))
  }

  @Test
  fun doesNotCacheWhenDisableCollectionThrows() {
    val collectedClassLoader = mock<ClassLoaderReference>()
    var disableCalls = 0
    doAnswer {
        disableCalls++
        if (disableCalls > 1) {
          throw ObjectCollectedException()
        }
      }
      .whenever(collectedClassLoader)
      .disableCollection()
    val staleClassType = mock<ClassType>()

    val (freshClassLoader, freshGcDisableCount) = mockTrackedClassLoader()
    val freshClassType = mock<ClassType>()

    whenever(debugProcess.newInstance(eq(context), eq(inMemoryClassLoaderType), eq(inMemoryCtor), any(), eq(0), eq(true)))
      .thenReturn(collectedClassLoader, freshClassLoader)
    whenever(debugProcess.findClass(eq(context), eq(DummyHelper::class.java.name), eq(collectedClassLoader))).thenReturn(staleClassType)
    whenever(debugProcess.findClass(eq(context), eq(DummyHelper::class.java.name), eq(freshClassLoader))).thenReturn(freshClassType)

    // First call fails while pinning for the session and must not poison the cache.
    assertThat(loader.getHelperClass(DummyHelper::class.java, context)).isNull()

    // Subsequent call loads and caches a fresh class cleanly.
    val secondResult = loader.getHelperClass(DummyHelper::class.java, context)
    assertSame(freshClassType, secondResult)
    simulateSuspendContextResume()
    assertThat(freshGcDisableCount[0]).isEqualTo(1)
  }

  @Test
  fun usesWithAutoLoadClassesContextForClassLookup() {
    val nonAutoLoadContext = mock<EvaluationContextImpl>()
    whenever(nonAutoLoadContext.virtualMachineProxy).thenReturn(vmProxy)
    whenever(nonAutoLoadContext.debugProcess).thenReturn(debugProcess)
    whenever(nonAutoLoadContext.withAutoLoadClasses(true)).thenReturn(context)

    val (classLoader, _) = mockTrackedClassLoader()
    val helperClassType = mock<ClassType>()
    whenever(debugProcess.newInstance(eq(context), eq(inMemoryClassLoaderType), eq(inMemoryCtor), any(), eq(0), eq(true)))
      .thenReturn(classLoader)
    whenever(debugProcess.findClass(eq(context), eq(DummyHelper::class.java.name), eq(classLoader))).thenReturn(helperClassType)

    val result = loader.getHelperClass(DummyHelper::class.java, nonAutoLoadContext)

    assertSame(helperClassType, result)
    verify(nonAutoLoadContext).withAutoLoadClasses(true)
  }
}
