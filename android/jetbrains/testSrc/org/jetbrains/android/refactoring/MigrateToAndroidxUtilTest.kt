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
package org.jetbrains.android.refactoring

import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.onEdt
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.RunsInEdt
import java.util.concurrent.Callable
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class MigrateToAndroidxUtilTest {
  @get:Rule val projectRule = AndroidProjectRule.onDisk().onEdt()

  @Test
  fun isEnableJetifierReturnsFalseWhenFileMissing() {
    assertThat(projectRule.project.isEnableJetifier()).isFalse()
  }

  @Test
  fun isEnableJetifierReturnsTrueWhenEnabled() {
    runWriteAction {
      val file = projectRule.fixture.tempDirFixture.createFile("gradle.properties")
      VfsUtil.saveText(file, "android.enableJetifier=true\n")
    }
    assertThat(projectRule.project.isEnableJetifier()).isTrue()
  }

  @Test
  fun isEnableJetifierReturnsFalseWhenDisabled() {
    runWriteAction {
      val file = projectRule.fixture.tempDirFixture.createFile("gradle.properties")
      VfsUtil.saveText(file, "android.enableJetifier=false\n")
    }
    assertThat(projectRule.project.isEnableJetifier()).isFalse()
  }

  @Test
  fun isEnableJetifierReturnsFalseWhenPropertyAbsent() {
    runWriteAction {
      val file = projectRule.fixture.tempDirFixture.createFile("gradle.properties")
      VfsUtil.saveText(file, "android.useAndroidX=true\n")
    }
    assertThat(projectRule.project.isEnableJetifier()).isFalse()
  }

  @Test
  fun isEnableJetifierReadsUnsavedDocumentChanges() {
    val file = runWriteAction {
      projectRule.fixture.tempDirFixture.createFile("gradle.properties").also {
        VfsUtil.saveText(it, "android.enableJetifier=false\n")
      }
    }
    val document = FileDocumentManager.getInstance().getDocument(file)!!
    runWriteAction { document.setText("android.enableJetifier=true\n") }

    assertThat(projectRule.project.isEnableJetifier()).isTrue()
  }

  @Test
  fun isEnableJetifierReturnsFalseOnMalformedProperties() {
    runWriteAction {
      val file = projectRule.fixture.tempDirFixture.createFile("gradle.properties")
      VfsUtil.saveText(file, "foo=\\uZZZZ\nandroid.enableJetifier=true\n")
    }
    assertThat(projectRule.project.isEnableJetifier()).isFalse()
  }

  @Test
  fun isEnableJetifierDoesNotRequireReadLock() {
    runWriteAction {
      val file = projectRule.fixture.tempDirFixture.createFile("gradle.properties")
      VfsUtil.saveText(file, "android.enableJetifier=true\n")
    }
    // Warm up class loading and VFS content access before timing inside the write action.
    assertThat(projectRule.project.isEnableJetifier()).isTrue()

    lateinit var future: Future<Boolean>
    val resultWhileWriteLockHeld = runWriteAction {
      future = ApplicationManager.getApplication().executeOnPooledThread(Callable { projectRule.project.isEnableJetifier() })
      runCatching { future.get(10, TimeUnit.SECONDS) }
    }
    // Ensure the background task completes cleanly after releasing the write lock.
    future.get(10, TimeUnit.SECONDS)

    assertWithMessage("isEnableJetifier() must not block waiting for a read lock while a write action is active")
      .that(resultWhileWriteLockHeld.isSuccess)
      .isTrue()
    assertThat(resultWhileWriteLockHeld.getOrThrow()).isTrue()
  }

  @Test
  fun isEnableJetifierDoesNotRequireReadLockWithCachedDocument() {
    val file = runWriteAction {
      projectRule.fixture.tempDirFixture.createFile("gradle.properties").also {
        VfsUtil.saveText(it, "android.enableJetifier=false\n")
      }
    }
    val document = FileDocumentManager.getInstance().getDocument(file)!!
    runWriteAction { document.setText("android.enableJetifier=true\n") }
    // Warm up class loading and cached-document access before timing inside the write action.
    assertThat(projectRule.project.isEnableJetifier()).isTrue()

    lateinit var future: Future<Boolean>
    val resultWhileWriteLockHeld = runWriteAction {
      future = ApplicationManager.getApplication().executeOnPooledThread(Callable { projectRule.project.isEnableJetifier() })
      runCatching { future.get(10, TimeUnit.SECONDS) }
    }
    // Ensure the background task completes cleanly after releasing the write lock.
    future.get(10, TimeUnit.SECONDS)

    assertWithMessage("isEnableJetifier() with a cached Document must not block waiting for a read lock while a write action is active")
      .that(resultWhileWriteLockHeld.isSuccess)
      .isTrue()
    assertThat(resultWhileWriteLockHeld.getOrThrow()).isTrue()
  }
}
