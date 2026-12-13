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
package com.android.tools.idea.projectsystem

import com.android.tools.idea.testing.AndroidProjectRule
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.testFramework.runInEdtAndWait
import java.nio.file.Path
import java.util.EnumSet
import java.util.concurrent.CancellationException
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceSetModuleClassFileFinderTest {
  @get:Rule val projectRule = AndroidProjectRule.inMemory()
  @get:Rule val tempFolder = TemporaryFolder()

  private fun assertPropagatesUnwrapped(exceptionToThrow: RuntimeException) {
    val jarPath = tempFolder.newFile("test.jar").toPath()
    val modificationTracker = SimpleModificationTracker()
    val finder =
      object : SourceSetModuleClassFileFinder(projectRule.module, CompileRootsScope.MAIN) {
        override fun getModuleCompileOutputs(module: Module, scopes: EnumSet<ScopeType>): List<Path> = listOf(jarPath)

        override fun getModificationTracker(module: Module): ModificationTracker = modificationTracker

        override fun validateModule(module: Module) {}

        override fun loadClassFileFromJar(project: Project, jarPath: Path, entryPath: String): ByteArray? {
          throw exceptionToThrow
        }
      }
    val projectSystemService = ProjectSystemService.getInstance(projectRule.project)
    val previousProjectSystem = projectSystemService.projectSystem
    val previousModuleSystem = previousProjectSystem.getModuleSystem(projectRule.module)
    val moduleSystem =
      object : AndroidModuleSystem by previousModuleSystem {
        override fun createModuleClassFileFinder(scopes: EnumSet<ScopeType>): ClassFileFinder = finder
      }
    val projectSystem =
      object : AndroidProjectSystem by previousProjectSystem {
        override fun getModuleSystem(module: Module): AndroidModuleSystem =
          if (module == projectRule.module) moduleSystem else previousProjectSystem.getModuleSystem(module)
      }
    // Ensure ProjectSyncModificationTracker is subscribed before bumping it so any cached CompileRoots from prior tests are invalidated.
    ProjectSyncModificationTracker.getInstance(projectRule.project)
    runInEdtAndWait { projectSystemService.replaceProjectSystemForTests(projectSystem) }
    projectRule.project.messageBus.syncPublisher(PROJECT_SYSTEM_SYNC_TOPIC).syncEnded(ProjectSystemSyncManager.SyncResult.SUCCESS)
    try {
      val thrown = assertThrows(exceptionToThrow.javaClass) { finder.findClassFile("com.example.Test") }
      assertSame(exceptionToThrow, thrown)
    } finally {
      modificationTracker.incModificationCount()
      runInEdtAndWait { projectSystemService.replaceProjectSystemForTests(previousProjectSystem) }
      projectRule.project.messageBus.syncPublisher(PROJECT_SYSTEM_SYNC_TOPIC).syncEnded(ProjectSystemSyncManager.SyncResult.SUCCESS)
    }
  }

  @Test
  fun `findClassFile propagates CannotReadException unwrapped`() {
    assertPropagatesUnwrapped(ReadAction.CannotReadException())
  }

  @Test
  fun `findClassFile propagates ProcessCanceledException unwrapped`() {
    assertPropagatesUnwrapped(ProcessCanceledException())
  }

  @Test
  fun `findClassFile propagates CancellationException unwrapped`() {
    assertPropagatesUnwrapped(CancellationException("cancelled"))
  }
}
