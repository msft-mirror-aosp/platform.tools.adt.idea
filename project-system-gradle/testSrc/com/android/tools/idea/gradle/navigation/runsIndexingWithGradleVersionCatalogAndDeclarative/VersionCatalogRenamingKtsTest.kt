/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.gradle.navigation.runsIndexingWithGradleVersionCatalogAndDeclarative

import com.android.tools.idea.testing.AndroidGradleProjectRule
import com.android.tools.idea.testing.TestProjectPaths.SIMPLE_APPLICATION_VERSION_CATALOG_KTS
import com.android.tools.idea.testing.disableKtsIndexing
import com.android.tools.idea.testing.findAppModule
import com.android.tools.idea.testing.moveCaret
import com.android.tools.idea.testing.onEdt
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessModuleDir
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore.loadText
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.findFile
import com.intellij.testFramework.RunsInEdt
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@RunsInEdt
class VersionCatalogRenamingKtsTest {
  @get:Rule val projectRule = AndroidGradleProjectRule().onEdt()

  private val fixture
    get() = projectRule.fixture

  private val project
    get() = projectRule.project

  @Before
  fun removeKtsIndexing() {
    disableKtsIndexing(project, fixture.testRootDisposable)
  }

  @Test
  fun testRenameDependencyInMainCatalog() {
    projectRule.loadProject(SIMPLE_APPLICATION_VERSION_CATALOG_KTS)
    fixture.configureFromExistingVirtualFile(project.findPrimaryCatalog())

    val editor = fixture.editor
    val catalogSnapshot = editor.document.text
    val buildFileSnapshot = loadText(project.findAppGradleBuild())

    fixture.moveCaret("[libraries]\nconstraint-lay|out")
    fixture.renameElementAtCaret("my-constraint-layout")

    runWriteAction { FileDocumentManager.getInstance().saveAllDocuments() }

    // Check expected results
    assertEquals(
      catalogSnapshot
        .replaceFirst("[libraries]\nconstraint-layout", "[libraries]\nmy-constraint-layout")
        .replaceFirst("both = [\"constraint-layout\"", "both = [\"my-constraint-layout\""),
      loadText(project.findPrimaryCatalog()),
    )
    assertEquals(
      buildFileSnapshot.replaceFirst("libs.constraint.layout", "libs.my.constraint.layout"),
      loadText(project.findAppGradleBuild()),
    )
  }

  @Test
  fun testRenameDependencyInTestCatalog() {
    projectRule.loadProject(SIMPLE_APPLICATION_VERSION_CATALOG_KTS)
    fixture.configureFromExistingVirtualFile(project.findTestCatalog())

    val editor = fixture.editor
    val catalogSnapshot = editor.document.text
    val buildFileSnapshot = loadText(project.findAppGradleBuild())

    fixture.moveCaret("[libraries]\nju|nit")
    fixture.renameElementAtCaret("junit4")

    runWriteAction { FileDocumentManager.getInstance().saveAllDocuments() }

    // Check expected results
    assertEquals(catalogSnapshot.replaceFirst("[libraries]\njunit", "[libraries]\njunit4"), loadText(project.findTestCatalog()))
    assertEquals(buildFileSnapshot.replaceFirst("junit", "junit4"), loadText(project.findAppGradleBuild()))
  }

  @Test
  fun testRenamePluginInCatalog() {
    projectRule.loadProject(SIMPLE_APPLICATION_VERSION_CATALOG_KTS)
    fixture.configureFromExistingVirtualFile(project.findPrimaryCatalog())

    val editor = fixture.editor
    val catalogSnapshot = editor.document.text
    val buildFileSnapshot = loadText(project.findAppGradleBuild())
    val projectBuildFileSnapshot = loadText(findGradleBuild())

    fixture.moveCaret("android-appl|ication")
    fixture.renameElementAtCaret("android-application-new")

    runWriteAction { FileDocumentManager.getInstance().saveAllDocuments() }

    // Check expected results
    assertEquals(catalogSnapshot.replaceFirst("android-application", "android-application-new"), loadText(project.findPrimaryCatalog()))
    assertEquals(
      buildFileSnapshot.replaceFirst("libs.plugins.android.application", "libs.plugins.android.application.new"),
      loadText(project.findAppGradleBuild()),
    )
    assertEquals(
      projectBuildFileSnapshot.replaceFirst("libs.plugins.android.application", "libs.plugins.android.application.new"),
      loadText(findGradleBuild()),
    )
  }

  @Test
  fun testRenameVersionInCatalog() {
    projectRule.loadProject(SIMPLE_APPLICATION_VERSION_CATALOG_KTS)
    // Versions are usually referenced outside of call arguments, e.g. in assignments or string templates.
    val appBuildFile = project.findAppGradleBuild()
    runWriteAction { VfsUtil.saveText(appBuildFile, loadText(appBuildFile) + "\nval guavaVersion = libs.versions.guava.get()\n") }
    fixture.configureFromExistingVirtualFile(project.findPrimaryCatalog())

    val editor = fixture.editor
    val catalogSnapshot = editor.document.text
    val buildFileSnapshot = loadText(appBuildFile)

    fixture.moveCaret("[versions]\nconstraint-layout = \"1.0.2\"\ngu|ava")
    fixture.renameElementAtCaret("guava-version")

    runWriteAction { FileDocumentManager.getInstance().saveAllDocuments() }

    // Check expected results
    assertEquals(
      catalogSnapshot
        .replaceFirst("[versions]\nconstraint-layout = \"1.0.2\"\nguava", "[versions]\nconstraint-layout = \"1.0.2\"\nguava-version")
        .replace("version.ref = \"guava\"", "version.ref = \"guava-version\""),
      loadText(project.findPrimaryCatalog()),
    )
    assertEquals(
      buildFileSnapshot.replaceFirst("libs.versions.guava.get()", "libs.versions.guava.version.get()"),
      loadText(appBuildFile),
    )
  }

  @Test
  fun testRenameDependencyWithHardKeywordInCatalog() {
    projectRule.loadProject(SIMPLE_APPLICATION_VERSION_CATALOG_KTS)
    // Kotlin hard keywords have to be escaped in accessors, e.g. libs.guava.`in`.core for guava-in-core.
    val catalog = project.findPrimaryCatalog()
    val appBuildFile = project.findAppGradleBuild()
    runWriteAction {
      VfsUtil.saveText(
        catalog,
        loadText(catalog).replace("[libraries]\n", "[libraries]\nguava-in-core = \"com.google.guava:guava:19.0\"\n"),
      )
      VfsUtil.saveText(appBuildFile, loadText(appBuildFile).replace("api(libs.guava)\n", "api(libs.guava)\n  api(libs.guava.`in`.core)\n"))
    }
    fixture.configureFromExistingVirtualFile(catalog)

    val editor = fixture.editor
    val catalogSnapshot = editor.document.text
    val buildFileSnapshot = loadText(appBuildFile)

    fixture.moveCaret("guava-in-c|ore")
    fixture.renameElementAtCaret("guava-in-core-new")

    runWriteAction { FileDocumentManager.getInstance().saveAllDocuments() }

    // Check expected results
    assertEquals(catalogSnapshot.replaceFirst("guava-in-core", "guava-in-core-new"), loadText(catalog))
    assertEquals(buildFileSnapshot.replaceFirst("libs.guava.`in`.core", "libs.guava.`in`.core.new"), loadText(appBuildFile))
  }

  @Test
  fun testRenamePluginWithHardKeywordInCatalog() {
    projectRule.loadProject(SIMPLE_APPLICATION_VERSION_CATALOG_KTS)
    // Kotlin hard keywords have to be escaped in accessors, e.g. libs.plugins.kotlin.`in`.app for kotlin-in-app.
    val catalog = project.findPrimaryCatalog()
    val appBuildFile = project.findAppGradleBuild()
    runWriteAction {
      VfsUtil.saveText(
        catalog,
        loadText(catalog).replace("[plugins]\n", "[plugins]\nkotlin-in-app = { id = \"com.example.inapp\", version = \"1.0\" }\n"),
      )
      VfsUtil.saveText(
        appBuildFile,
        loadText(appBuildFile)
          .replace(
            "alias(libs.plugins.android.application)\n",
            "alias(libs.plugins.android.application)\n  alias(libs.plugins.kotlin.`in`.app)\n",
          ),
      )
    }
    fixture.configureFromExistingVirtualFile(catalog)

    val editor = fixture.editor
    val catalogSnapshot = editor.document.text
    val buildFileSnapshot = loadText(appBuildFile)

    fixture.moveCaret("kotlin-in-a|pp")
    fixture.renameElementAtCaret("kotlin-in-app-new")

    runWriteAction { FileDocumentManager.getInstance().saveAllDocuments() }

    // Check expected results
    assertEquals(catalogSnapshot.replaceFirst("kotlin-in-app", "kotlin-in-app-new"), loadText(catalog))
    assertEquals(
      buildFileSnapshot.replaceFirst("libs.plugins.kotlin.`in`.app", "libs.plugins.kotlin.`in`.app.new"),
      loadText(appBuildFile),
    )
  }

  @Test
  fun testRenameDependencyWithCapitalizedSegmentInCatalog() {
    projectRule.loadProject(SIMPLE_APPLICATION_VERSION_CATALOG_KTS)
    val catalog = project.findPrimaryCatalog()
    val appBuildFile = project.findAppGradleBuild()
    fixture.configureFromExistingVirtualFile(catalog)

    val editor = fixture.editor
    val catalogSnapshot = editor.document.text
    val buildFileSnapshot = loadText(appBuildFile)

    fixture.moveCaret("guava-Com|mon")
    fixture.renameElementAtCaret("guava-Common-new")

    runWriteAction { FileDocumentManager.getInstance().saveAllDocuments() }

    // Check expected results
    assertEquals(catalogSnapshot.replaceFirst("guava-Common", "guava-Common-new"), loadText(catalog))
    assertEquals(buildFileSnapshot.replaceFirst("libs.guava.common", "libs.guava.common.new"), loadText(appBuildFile))
  }

  private fun Project.findAppGradleBuild(): VirtualFile = findAppModule().guessModuleDir()!!.findChild("build.gradle.kts")!!

  private fun Project.findPrimaryCatalog(): VirtualFile = guessProjectDir()!!.findFile("gradle/libs.versions.toml")!!

  private fun Project.findTestCatalog(): VirtualFile = guessProjectDir()!!.findFile("gradle/libsTest.versions.toml")!!

  private fun findGradleBuild(): VirtualFile = VfsUtil.findFileByIoFile(File(project.basePath).resolve("build.gradle.kts"), true)!!
}
