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
package com.android.tools.idea.sdk

import com.android.tools.idea.util.EmbeddedDistributionPaths
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.replaceService
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.never
import org.mockito.Mockito.spy
import org.mockito.Mockito.verify

class IdeSdksRecreateOrAddJdkInTableTest {
  @get:Rule val projectRule = ProjectRule()

  private lateinit var testDisposable: Disposable
  private lateinit var embeddedJdkPath: String
  private lateinit var suggestedJdkName: String

  @Before
  fun setUp() {
    testDisposable = Disposer.newDisposable()
    embeddedJdkPath = EmbeddedDistributionPaths.getInstance().embeddedJdkPath.toString()
    suggestedJdkName = JavaSdk.getInstance().suggestSdkName(null, embeddedJdkPath)
    cleanJdkTable()
  }

  @After
  fun tearDown() {
    try {
      Disposer.dispose(testDisposable)
    } finally {
      cleanJdkTable()
    }
  }

  @Test
  fun recreateOrAddJdkInTableAddsNewJdkOffEdtAndOutsideWriteAction() {
    val app = ApplicationManager.getApplication()
    assertThat(app.isDispatchThread).isFalse()
    assertThat(app.isWriteAccessAllowed).isFalse()

    val wasOnEdt = AtomicBoolean(true)
    val hadWriteAccess = AtomicBoolean(true)
    val spyIdeSdks = spy(IdeSdks.getInstance())
    doAnswer { invocation ->
        wasOnEdt.set(app.isDispatchThread)
        hadWriteAccess.set(app.isWriteAccessAllowed)
        invocation.callRealMethod()
      }
      .`when`(spyIdeSdks)
      .validateJdkPath(any<Path>())

    spyIdeSdks.recreateOrAddJdkInTable(embeddedJdkPath, suggestedJdkName)

    assertThat(wasOnEdt.get()).isFalse()
    assertThat(hadWriteAccess.get()).isFalse()

    val createdJdk = ProjectJdkTable.getInstance().findJdk(suggestedJdkName)
    assertThat(createdJdk).isNotNull()
    assertThat(createdJdk!!.homePath).isEqualTo(FileUtil.toSystemIndependentName(embeddedJdkPath))
    assertThat(createdJdk.rootProvider.getFiles(OrderRootType.CLASSES)).isNotEmpty()
  }

  @Test
  fun recreateOrAddJdkInTableUpdatesCorruptedJdkOffEdt() {
    val ideSdks = IdeSdks.getInstance()
    ideSdks.recreateOrAddJdkInTable(embeddedJdkPath, suggestedJdkName)
    val originalJdk = ProjectJdkTable.getInstance().findJdk(suggestedJdkName)!!
    val originalClassRoots = originalJdk.rootProvider.getFiles(OrderRootType.CLASSES)
    assertThat(originalClassRoots).isNotEmpty()

    val modifiedClone = originalJdk.clone() as Sdk
    val modificator = modifiedClone.sdkModificator
    modificator.removeRoot(originalClassRoots[0], OrderRootType.CLASSES)
    WriteAction.runAndWait<RuntimeException> {
      modificator.commitChanges()
      ProjectJdkTable.getInstance().updateJdk(originalJdk, modifiedClone)
    }
    if (modifiedClone is Disposable) {
      Disposer.dispose(modifiedClone)
    }
    assertThat(originalJdk.rootProvider.getFiles(OrderRootType.CLASSES)).hasLength(originalClassRoots.size - 1)

    val app = ApplicationManager.getApplication()
    val wasOnEdt = AtomicBoolean(true)
    val hadWriteAccess = AtomicBoolean(true)
    val spyIdeSdks = spy(ideSdks)
    doAnswer { invocation ->
        wasOnEdt.set(app.isDispatchThread)
        hadWriteAccess.set(app.isWriteAccessAllowed)
        invocation.callRealMethod()
      }
      .`when`(spyIdeSdks)
      .validateJdkPath(any<Path>())

    spyIdeSdks.recreateOrAddJdkInTable(embeddedJdkPath, suggestedJdkName)

    assertThat(wasOnEdt.get()).isFalse()
    assertThat(hadWriteAccess.get()).isFalse()
    val recreatedJdk = ProjectJdkTable.getInstance().findJdk(suggestedJdkName)
    assertThat(recreatedJdk).isSameAs(originalJdk)
    assertThat(recreatedJdk!!.rootProvider.getFiles(OrderRootType.CLASSES)).isEqualTo(originalClassRoots)
  }

  @Test
  fun recreateOrAddJdkInTableSkipsUpdateWhenUnchanged() {
    val ideSdks = IdeSdks.getInstance()
    ideSdks.recreateOrAddJdkInTable(embeddedJdkPath, suggestedJdkName)
    val existingJdk = ProjectJdkTable.getInstance().findJdk(suggestedJdkName)!!

    val spyJdkTable = spy(ProjectJdkTable.getInstance())
    ApplicationManager.getApplication().replaceService(ProjectJdkTable::class.java, spyJdkTable, testDisposable)

    ideSdks.recreateOrAddJdkInTable(embeddedJdkPath, suggestedJdkName)

    verify(spyJdkTable, never()).updateJdk(any(), any())
    assertThat(ProjectJdkTable.getInstance().findJdk(suggestedJdkName)).isSameAs(existingJdk)
  }

  @Test
  fun recreateOrAddJdkInTableRemovesExistingJdkWhenPathInvalid() {
    val ideSdks = IdeSdks.getInstance()
    ideSdks.recreateOrAddJdkInTable(embeddedJdkPath, suggestedJdkName)
    assertThat(ProjectJdkTable.getInstance().findJdk(suggestedJdkName)).isNotNull()

    ideSdks.recreateOrAddJdkInTable("$embeddedJdkPath-nonexistent", suggestedJdkName)
    assertThat(ProjectJdkTable.getInstance().findJdk(suggestedJdkName)).isNull()

    // Calling again when already absent should be a safe no-op.
    ideSdks.recreateOrAddJdkInTable("$embeddedJdkPath-nonexistent", suggestedJdkName)
    assertThat(ProjectJdkTable.getInstance().findJdk(suggestedJdkName)).isNull()
  }

  @Test
  fun recreateOrAddJdkInTableWorksInsideExistingWriteAction() {
    WriteAction.runAndWait<RuntimeException> {
      IdeSdks.getInstance().recreateOrAddJdkInTable(embeddedJdkPath, suggestedJdkName)
    }

    assertThat(ProjectJdkTable.getInstance().findJdk(suggestedJdkName)).isNotNull()
  }

  @Test
  fun recreateOrAddJdkInTableDisposesCreatedJdkWhenTableAddFails() {
    var capturedJdk: Sdk? = null
    val wasJdkDisposed = AtomicBoolean(false)
    val spyJdkTable = spy(ProjectJdkTable.getInstance())
    doAnswer { invocation ->
        val jdk = invocation.getArgument<Sdk>(0)
        capturedJdk = jdk
        Disposer.register(jdk as Disposable) { wasJdkDisposed.set(true) }
        throw IllegalStateException("Simulated addJdk failure")
      }
      .`when`(spyJdkTable)
      .addJdk(any())
    ApplicationManager.getApplication().replaceService(ProjectJdkTable::class.java, spyJdkTable, testDisposable)

    assertThrows(IllegalStateException::class.java) {
      IdeSdks.getInstance().recreateOrAddJdkInTable(embeddedJdkPath, suggestedJdkName)
    }
    assertThat(capturedJdk).isNotNull()
    assertThat(wasJdkDisposed.get()).isTrue()
    assertThat(ProjectJdkTable.getInstance().findJdk(suggestedJdkName)).isNull()
  }

  private fun cleanJdkTable() {
    WriteAction.runAndWait<RuntimeException> {
      val jdkTable = ProjectJdkTable.getInstance()
      jdkTable.allJdks.forEach { jdkTable.removeJdk(it) }
    }
  }
}
