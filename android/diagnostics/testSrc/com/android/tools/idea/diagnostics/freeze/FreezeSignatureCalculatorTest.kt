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
package com.android.tools.idea.diagnostics.freeze

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FreezeSignatureCalculatorTest {

  @Test
  fun `hottest call path of the blamed thread is hashed instead of the EDT`() {
    val profile = EDT_WAITING_FOR_WRITE_LOCK + "\n\n" + readActionThread("ApplicationImpl pooled thread 2", tid = 81)

    assertThat(FreezeSignatureCalculator.analyzeProfile(profile, blamedThreadId = 81)).isEqualTo(READ_ACTION_SIGNATURE)
  }

  @Test
  fun `EDT is hashed when the blamed thread is unknown or not in the profile`() {
    val profile = EDT_WAITING_FOR_WRITE_LOCK + "\n\n" + readActionThread("ApplicationImpl pooled thread 2", tid = 81)

    assertThat(FreezeSignatureCalculator.analyzeProfile(profile)).isEqualTo(EDT_SIGNATURE)
    assertThat(FreezeSignatureCalculator.analyzeProfile(profile, blamedThreadId = 99)).isEqualTo(EDT_SIGNATURE)
  }

  @Test
  fun `EDT is hashed when no frame of the blamed thread was sampled long enough`() {
    val shortReadAction =
      """
      ApplicationImpl pooled thread 2, TID: 81 [1500ms]
      java.base@17.0.7/java.lang.Thread.run(Thread.java:833) [1500ms]
      com.android.tools.idea.run.deployment.Worker.perform(Worker.kt:120) [1500ms]
      """
        .trimIndent()
    val profile = EDT_WAITING_FOR_WRITE_LOCK + "\n\n" + shortReadAction

    assertThat(FreezeSignatureCalculator.analyzeProfile(profile, blamedThreadId = 81)).isEqualTo(EDT_SIGNATURE)
  }

  @Test
  fun `blamed thread is matched by TID and not by name prefix`() {
    // "ApplicationImpl pooled thread 15" comes first and starts with the name of the blamed "ApplicationImpl pooled thread 1".
    val profile =
      EDT_WAITING_FOR_WRITE_LOCK +
        "\n\n" +
        """
        ApplicationImpl pooled thread 15, TID: 95 [59200ms]
        java.base@17.0.7/java.lang.Thread.run(Thread.java:833) [59200ms]
        com.android.tools.idea.unrelated.Poller.poll(Poller.kt:42) [59200ms]
        """
          .trimIndent() +
        "\n\n" +
        readActionThread("ApplicationImpl pooled thread 1", tid = 81)

    assertThat(FreezeSignatureCalculator.analyzeProfile(profile, blamedThreadId = 81)).isEqualTo(READ_ACTION_SIGNATURE)
  }

  @Test
  fun `signature of recursive frames hashes the context of the innermost frame`() {
    val profile =
      """
      AWT-EventQueue-0, TID: 80 [10000ms]
      java.desktop@21.0.10/java.awt.EventDispatchThread.pumpEventsForFilter(Unknown Source) [10000ms]
      java.desktop@21.0.10/java.awt.EventQueue.dispatchEvent(Unknown Source) [10000ms]
      com.android.tools.idea.recursion.Tree.render(Tree.kt:5) [10000ms]
      com.android.tools.idea.recursion.Tree.visit(Tree.kt:10) [10000ms]
      com.android.tools.idea.recursion.Tree.visit(Tree.kt:10) [10000ms]
      com.android.tools.idea.recursion.Tree.visit(Tree.kt:10) [10000ms]
      com.android.tools.idea.recursion.Tree.visit(Tree.kt:10) [10000ms]
      java.base@21.0.10/java.lang.Thread.sleep(Native Method) [10000ms]
      """
        .trimIndent()

    // Same signature as the dashboard, which hashes Tree.visit x4 and Thread.sleep around the innermost Tree.visit.
    assertThat(FreezeSignatureCalculator.analyzeProfile(profile)).isEqualTo("freeze:com.android.tools.idea.recursion.Tree.visit-7f13d288")
  }

  @Test
  fun `class loading frames do not take the blame from the code that triggered the class loading`() {
    // Same profiles and signatures as the class_loading_triggered_by_* cases of the dashboard tests.
    assertThat(FreezeSignatureCalculator.analyzeProfile(classLoadingProfile(PLATFORM_CALLER)))
      .isEqualTo("freeze:com.intellij.ide.plugins.cl.PluginClassLoader.loadClassInsideSelf-e796215c")
    assertThat(FreezeSignatureCalculator.analyzeProfile(classLoadingProfile(PLUGIN_CALLER)))
      .isEqualTo("freeze:org.example.thirdparty.plugin.SomeAction.actionPerformed-10ce4ef3")
  }

  @Test
  fun `profiles without enough data get the dashboard placeholder signatures`() {
    val noEdt =
      """
      ApplicationImpl pooled thread 2, TID: 81 [5000ms]
      java.base@17.0.7/java.lang.Thread.run(Thread.java:833) [5000ms]
      """
        .trimIndent()
    val shortEdt =
      """
      AWT-EventQueue-0, TID: 80 [1000ms]
      com.android.tools.idea.Foo.bar(Foo.kt:1) [1000ms]
      """
        .trimIndent()

    assertThat(FreezeSignatureCalculator.analyzeProfile(noEdt)).isEqualTo("freeze:noEdtThread-00000000")
    assertThat(FreezeSignatureCalculator.analyzeProfile(shortEdt)).isEqualTo("freeze:notEnoughSamples-00000000")
  }

  @Test
  fun `class loader prefixes and session dependent class names are normalized`() {
    fun callString(line: String) = FreezeSignatureCalculator.parseLine("$line [100ms]").callString

    assertThat(callString("app//com.intellij.util.lang.ClassPath.findClass(ClassPath.java:190)"))
      .isEqualTo("com.intellij.util.lang.ClassPath.findClass(ClassPath.java:190)")
    assertThat(callString("java.base@21.0.10/java.lang.Thread.run(Unknown Source)")).isEqualTo("java.lang.Thread.run(Unknown Source)")
    assertThat(callString("jdk.proxy1/jdk.proxy1.\$Proxy268.before(Unknown Source)"))
      .isEqualTo("jdk.proxy0.\$Proxy0.before(Unknown Source)")
    assertThat(callString("java.base@17.0.8/java.lang.invoke.LambdaForm\$MH/0x00000008003c8c00.invokeExact_MT(LambdaForm\$MH)"))
      .isEqualTo("java.lang.invoke.LambdaForm\$MH/0x0.invokeExact_MT(LambdaForm\$MH)")
    assertThat(callString("com.intellij.openapi.vfs.PersistentFSImpl\$\$Lambda\$5444/0x00000008033ead08.run(Unknown Source)"))
      .isEqualTo("com.intellij.openapi.vfs.PersistentFSImpl\$\$Lambda\$0/0x0.run(Unknown Source)")
    assertThat(callString("com.android.tools.idea.Foo\$\$Lambda/0x00000008047a0000.run(Unknown Source)"))
      .isEqualTo("com.android.tools.idea.Foo\$\$Lambda/0x0.run(Unknown Source)")
    assertThat(callString("com.android.tools.idea.Foo.bar(Foo.kt:12)")).isEqualTo("com.android.tools.idea.Foo.bar(Foo.kt:12)")
  }

  companion object {
    private const val READ_ACTION_SIGNATURE = "freeze:com.android.tools.idea.run.deployment.Worker.perform-d5eb669d"
    private const val EDT_SIGNATURE = "freeze:com.intellij.openapi.application.impl.ReadMostlyRWLock.writeLock-4e6cb68d"

    private val EDT_WAITING_FOR_WRITE_LOCK =
      """
      AWT-EventQueue-0, TID: 80 [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.run(EventDispatchThread.java:92) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpEvents(EventDispatchThread.java:105) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpEvents(EventDispatchThread.java:113) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpEventsForHierarchy(EventDispatchThread.java:117) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpEventsForFilter(EventDispatchThread.java:128) [59200ms]
      java.desktop@17.0.7/java.awt.EventDispatchThread.pumpOneEventForFilters(EventDispatchThread.java:207) [59200ms]
      com.intellij.ide.IdeEventQueue.dispatchEvent(IdeEventQueue.kt:385) [59200ms]
      com.intellij.openapi.application.impl.ApplicationImpl.runIntendedWriteActionOnCurrentThread(ApplicationImpl.java:831) [59200ms]
      com.intellij.openapi.application.impl.ReadMostlyRWLock.writeLock(ReadMostlyRWLock.java:100) [59200ms]
      """
        .trimIndent()

    private fun readActionThread(name: String, tid: Int): String =
      """
      $name, TID: $tid [59200ms]
      java.base@17.0.7/java.lang.Thread.run(Thread.java:833) [59200ms]
      com.intellij.openapi.application.impl.ApplicationImpl.runReadAction(ApplicationImpl.java:950) [59200ms]
      com.intellij.openapi.application.ReadAction.compute(ReadAction.java:50) [59200ms]
      com.android.tools.idea.run.deployment.Worker.perform(Worker.kt:120) [59200ms]
      """
        .trimIndent()

    private const val PLATFORM_CALLER =
      "com.intellij.codeInsight.completion.CompletionContributor.forLanguage(CompletionContributor.java:236) [10000ms]"
    private const val PLUGIN_CALLER = "org.example.thirdparty.plugin.SomeAction.actionPerformed(SomeAction.kt:10) [10000ms]"

    /** An EDT freeze in class loading, triggered by [caller]. */
    private fun classLoadingProfile(caller: String): String =
      """
      AWT-EventQueue-0, TID: 80 [10000ms]
      java.desktop@21.0.10/java.awt.EventDispatchThread.run(Unknown Source) [10000ms]
      java.desktop@21.0.10/java.awt.EventDispatchThread.pumpEventsForFilter(Unknown Source) [10000ms]
      com.intellij.ide.IdeEventQueue.dispatchEvent(IdeEventQueue.kt:385) [10000ms]
      java.desktop@21.0.10/java.awt.EventQueue.dispatchEvent(Unknown Source) [10000ms]
      $caller
      com.intellij.serviceContainer.ComponentManagerImpl.instantiateClass(ComponentManagerImpl.kt:944) [10000ms]
      java.base@21.0.10/java.lang.ClassLoader.loadClass(Unknown Source) [10000ms]
      com.intellij.ide.plugins.cl.PluginClassLoader.loadClass(PluginClassLoader.kt:152) [10000ms]
      com.intellij.ide.plugins.cl.PluginClassLoader.loadClassInsideSelf(PluginClassLoader.kt:328) [10000ms]
      app//com.intellij.util.lang.ClassPath.findClass(ClassPath.java:190) [10000ms]
      app//com.intellij.util.lang.ClassPath.findClassInLoader(ClassPath.java:240) [10000ms]
      app//com.intellij.util.lang.JarLoader.findClass(JarLoader.java:58) [10000ms]
      app//com.intellij.util.lang.ZipResourceFile.findClass(ZipResourceFile.java:115) [10000ms]
      java.base@21.0.10/java.util.zip.Inflater.inflateBytesBytes(Native Method) [10000ms]
      """
        .trimIndent()
  }
}
