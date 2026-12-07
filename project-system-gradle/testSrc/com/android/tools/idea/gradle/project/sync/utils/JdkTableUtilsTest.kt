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
package com.android.tools.idea.gradle.project.sync.utils

import com.android.tools.idea.gradle.project.sync.utils.JdkTableUtils.Jdk
import com.android.tools.idea.gradle.project.sync.utils.JdkTableUtils.JdkRootsType.DETACHED
import com.android.tools.idea.gradle.project.sync.utils.JdkTableUtils.JdkRootsType.INVALID
import com.android.tools.idea.gradle.project.sync.utils.JdkTableUtils.JdkRootsType.VALID
import com.android.tools.idea.testing.JdkConstants
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil
import com.intellij.openapi.projectRoots.impl.UnknownSdkType
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RunsInEdt
import java.io.File
import java.io.FileNotFoundException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder

@RunsInEdt
class JdkTableUtilsTest {

  private val projectRule = ProjectRule()

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(projectRule).around(EdtRule())

  @get:Rule val temporaryFolder = TemporaryFolder()

  @Before
  fun setUp() {
    runWriteActionAndWait { JdkTableUtils.removeAllSdkFromJdkTable() }
  }

  @After
  fun tearDown() {
    runWriteActionAndWait { JdkTableUtils.removeAllSdkFromJdkTable() }
  }

  @Test
  fun `populateJdkTableWith creates valid entry for existing JDK path without extra temp dirs`() {
    val tempDir = temporaryFolder.newFolder("jdk-table-temp")

    JdkTableUtils.populateJdkTableWith(Jdk("valid-jdk", JdkConstants.JDK_EMBEDDED_PATH, VALID), tempDir)

    val expectedHomePath = FileUtil.toSystemIndependentName(JdkConstants.JDK_EMBEDDED_PATH)
    assertEquals(expectedHomePath, JdkTableUtils.getJdkPathFromJdkTable("valid-jdk"))
    assertTrue(JdkTableUtils.containsValidJdkTableEntry("valid-jdk"))
    val createdSdk = ProjectJdkTable.getInstance().findJdk("valid-jdk")!!
    assertTrue(createdSdk.rootProvider.getFiles(OrderRootType.CLASSES).isNotEmpty())
    assertTrue(tempDir.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `populateJdkTableWith handles non-existent Windows and Unix paths without creating mirrors in tempDir`() {
    val tempDir = temporaryFolder.newFolder("jdk-table-temp")
    val windowsBackslashPath = "C:\\botcode\\w\\prebuilts\\studio\\jdk\\jbr25\\win-invalid-path"
    val windowsForwardPath = "C:/botcode/w/prebuilts/studio/jdk/jbr25/win-invalid-path"
    val windowsUncPath = "\\\\server\\share\\studio\\jdk\\win-invalid-path"
    val unixAbsolutePath = "/nonexistent/studio/jdk/jbr25/linux-invalid-path"
    val illegalCharsPath = "C:\\invalid<dir>\\jdk"
    val nulCharPath = "C:\\invalid\u0000dir\\jdk"

    runWriteActionAndWait {
      JdkTableUtils.populateJdkTableWith(
        listOf(
          Jdk("win-backslash", windowsBackslashPath),
          Jdk("win-forward", windowsForwardPath),
          Jdk("win-unc", windowsUncPath),
          Jdk("invalid-const", JdkConstants.JDK_INVALID_PATH),
          Jdk("unix-invalid", unixAbsolutePath),
          Jdk("illegal-chars", illegalCharsPath),
          Jdk("nul-char", nulCharPath),
        ),
        tempDir,
      )
    }

    assertEquals(
      "C:/botcode/w/prebuilts/studio/jdk/jbr25/win-invalid-path",
      JdkTableUtils.getJdkPathFromJdkTable("win-backslash"),
    )
    assertEquals(
      "C:/botcode/w/prebuilts/studio/jdk/jbr25/win-invalid-path",
      JdkTableUtils.getJdkPathFromJdkTable("win-forward"),
    )
    assertEquals(
      "//server/share/studio/jdk/win-invalid-path",
      JdkTableUtils.getJdkPathFromJdkTable("win-unc"),
    )
    assertEquals(
      FileUtil.toSystemIndependentName(JdkConstants.JDK_INVALID_PATH),
      JdkTableUtils.getJdkPathFromJdkTable("invalid-const"),
    )
    assertEquals(unixAbsolutePath, JdkTableUtils.getJdkPathFromJdkTable("unix-invalid"))
    assertEquals("C:/invalid<dir>/jdk", JdkTableUtils.getJdkPathFromJdkTable("illegal-chars"))
    assertEquals("C:/invalid\u0000dir/jdk", JdkTableUtils.getJdkPathFromJdkTable("nul-char"))

    assertFalse(JdkTableUtils.containsValidJdkTableEntry("win-backslash"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("win-unc"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("invalid-const"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("illegal-chars"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("nul-char"))
    assertEquals(listOf("jdk-empty"), tempDir.list()?.toList())
  }

  @Test
  fun `populateJdkTableWith handles null empty blank relative and regular file paths`() {
    val tempDir = temporaryFolder.newFolder("jdk-table-temp")
    val regularFile = temporaryFolder.newFile("not-a-jdk-dir")

    JdkTableUtils.populateJdkTableWith(
      listOf(
        Jdk("null-path", null),
        Jdk("empty-path", ""),
        Jdk("blank-path", "   "),
        Jdk("relative-win-path", "relative\\jdk-invalid-path"),
        Jdk("regular-file-path", regularFile.path),
      ),
      tempDir,
    )

    assertNull(JdkTableUtils.getJdkPathFromJdkTable("null-path"))
    assertEquals("", JdkTableUtils.getJdkPathFromJdkTable("empty-path"))
    assertEquals("   ", JdkTableUtils.getJdkPathFromJdkTable("blank-path"))
    assertEquals("relative/jdk-invalid-path", JdkTableUtils.getJdkPathFromJdkTable("relative-win-path"))
    assertEquals(
      FileUtil.toSystemIndependentName(regularFile.path),
      JdkTableUtils.getJdkPathFromJdkTable("regular-file-path"),
    )
    assertNull(JdkTableUtils.getJdkPathFromJdkTable("non-existent-entry"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("null-path"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("empty-path"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("regular-file-path"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("non-existent-entry"))
    assertEquals(listOf("jdk-empty"), tempDir.list()?.toList())
  }

  @Test
  fun `populateJdkTableWith supports multiple INVALID and DETACHED root entries in same tempDir`() {
    val tempDir = temporaryFolder.newFolder("jdk-table-temp")

    JdkTableUtils.populateJdkTableWith(
      listOf(
        Jdk("corrupted-1", JdkConstants.JDK_EMBEDDED_PATH, INVALID),
        Jdk("corrupted-2", JdkConstants.JDK_EMBEDDED_PATH, INVALID),
        Jdk("detached", JdkConstants.JDK_EMBEDDED_PATH, DETACHED),
      ),
      tempDir,
    )

    assertFalse(JdkTableUtils.containsValidJdkTableEntry("corrupted-1"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("corrupted-2"))
    assertFalse(JdkTableUtils.containsValidJdkTableEntry("detached"))

    val corruptedSdk1 = ProjectJdkTable.getInstance().findJdk("corrupted-1")!!
    val corruptedSdk2 = ProjectJdkTable.getInstance().findJdk("corrupted-2")!!
    val detachedSdk = ProjectJdkTable.getInstance().findJdk("detached")!!

    val expectedCorruptedDir = VfsUtil.findFile(File(tempDir, "jdk-corrupted").toPath(), true)!!
    val corruptedClasses1 = corruptedSdk1.rootProvider.getFiles(OrderRootType.CLASSES)
    val corruptedClasses2 = corruptedSdk2.rootProvider.getFiles(OrderRootType.CLASSES)
    assertTrue(corruptedClasses1.isNotEmpty())
    assertTrue(corruptedClasses2.isNotEmpty())
    assertTrue(corruptedClasses1.all { it.parent == expectedCorruptedDir })
    assertTrue(corruptedClasses2.all { it.parent == expectedCorruptedDir })
    assertTrue(detachedSdk.rootProvider.getFiles(OrderRootType.CLASSES).isEmpty())
    assertTrue(detachedSdk.rootProvider.getFiles(OrderRootType.SOURCES).isEmpty())
  }

  @Test(expected = FileNotFoundException::class)
  fun `populateJdkTableWith throws FileNotFoundException when tempDir does not exist for null path`() {
    val missingTempDir = File(temporaryFolder.root, "missing-dir")
    JdkTableUtils.populateJdkTableWith(Jdk("null-path", null), missingTempDir)
  }

  @Test
  fun `removeAllJavaSdkFromJdkTable only removes JavaSdks while removeAllSdkFromJdkTable removes all SDKs`() {
    val tempDir = temporaryFolder.newFolder("jdk-table-temp")
    JdkTableUtils.populateJdkTableWith(Jdk("java-jdk", JdkConstants.JDK_EMBEDDED_PATH), tempDir)
    val customSdk = ProjectJdkTable.getInstance().createSdk("custom-sdk", UnknownSdkType.getInstance("custom-type"))
    SdkConfigurationUtil.addSdk(customSdk)

    JdkTableUtils.removeAllJavaSdkFromJdkTable()

    assertNull(ProjectJdkTable.getInstance().findJdk("java-jdk"))
    assertNotNull(ProjectJdkTable.getInstance().findJdk("custom-sdk"))

    JdkTableUtils.removeAllSdkFromJdkTable()

    assertNull(ProjectJdkTable.getInstance().findJdk("custom-sdk"))
  }
}
