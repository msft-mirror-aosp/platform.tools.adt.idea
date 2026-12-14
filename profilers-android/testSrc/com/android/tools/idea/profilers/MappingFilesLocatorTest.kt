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
package com.android.tools.idea.profilers

import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.util.concurrency.AppExecutorUtil
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito

class MappingFilesLocatorTest {

  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()
  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(projectRule).around(disposableRule)
  @get:Rule val temporaryFolder = TemporaryFolder()

  @Test
  fun getMappingsReturnsExistingFilesWithApplicationId() {
    val map1 = temporaryFolder.newFile("mapping1.txt")
    val map2 = temporaryFolder.newFile("mapping2.txt")
    val nonExistentMap = temporaryFolder.root.toPath().resolve("non_existent_mapping.txt")

    val dynamicSource =
      DynamicR8MappingSource()
        .add(text = map1.toPath(), applicationId = "com.example.app1")
        .add(text = map2.toPath(), applicationId = "com.example.app2")
        .add(text = nonExistentMap, applicationId = "com.example.app3")

    val locator = MappingFilesLocator(dynamicSource)
    val mappings = locator.getMappings()

    assertThat(mappings).hasSize(2)
    assertThat(mappings["com.example.app1"]).isEqualTo(map1.absolutePath)
    assertThat(mappings["com.example.app2"]).isEqualTo(map2.absolutePath)
    assertThat(mappings.containsKey("com.example.app3")).isFalse()
  }

  @Test
  fun getMappingsIgnoresNullOrEmptyApplicationId() {
    val map1 = temporaryFolder.newFile("global_mapping.txt")
    val map2 = temporaryFolder.newFile("empty_id_mapping.txt")

    val dynamicSource =
      DynamicR8MappingSource().add(text = map1.toPath(), applicationId = null).add(text = map2.toPath(), applicationId = "")

    val locator = MappingFilesLocator(dynamicSource)
    val mappings = locator.getMappings()

    assertThat(mappings).isEmpty()
  }

  @Test
  fun getMappingsPicksMostRecentlyModifiedForSamePackage() {
    val olderMap = temporaryFolder.newFile("older_mapping.txt")
    val newerMap = temporaryFolder.newFile("newer_mapping.txt")

    olderMap.setLastModified(1000000L)
    newerMap.setLastModified(2000000L)

    val dynamicSource =
      DynamicR8MappingSource()
        .add(text = olderMap.toPath(), applicationId = "com.example.app")
        .add(text = newerMap.toPath(), applicationId = "com.example.app")

    val locator = MappingFilesLocator(dynamicSource)
    val mappings = locator.getMappings()

    assertThat(mappings).hasSize(1)
    assertThat(mappings["com.example.app"]).isEqualTo(newerMap.absolutePath)
  }

  @Test
  fun testProjectR8MappingSourceReturnsEmptyWhenProjectIsDisposed() {
    val alreadyDisposed = Mockito.mock(Project::class.java)
    Mockito.`when`(alreadyDisposed.isDisposed).thenReturn(true)

    assertThat(ProjectR8MappingSource(alreadyDisposed).getMappings()).isEmpty()
    Mockito.verify(alreadyDisposed, Mockito.times(1)).isDisposed
    Mockito.verifyNoMoreInteractions(alreadyDisposed)

    // Simulate project becoming disposed between the outer check and acquiring the read lock.
    val racingDisposed = Mockito.mock(Project::class.java)
    Mockito.`when`(racingDisposed.isDisposed).thenReturn(false, true)
    val result =
      AppExecutorUtil.getAppExecutorService()
        .submit(Callable { ProjectR8MappingSource(racingDisposed).getMappings() })
        .get(30, TimeUnit.SECONDS)
    assertThat(result).isEmpty()
    Mockito.verify(racingDisposed, Mockito.times(2)).isDisposed
    Mockito.verifyNoMoreInteractions(racingDisposed)
  }

  @Test
  fun testProjectR8MappingSourceAcquiresReadAccessFromBackgroundThread() {
    val expectedMapping = ProfilerR8MappingToken.R8Mapping(temporaryFolder.newFile("r8_map.txt").toPath(), "com.example.app")
    val readAccessHeld = AtomicBoolean(false)
    val fakeToken =
      object : ProfilerR8MappingToken<AndroidProjectSystem> {
        override fun isApplicable(projectSystem: AndroidProjectSystem): Boolean = true

        override fun getR8Mappings(projectSystem: AndroidProjectSystem): List<ProfilerR8MappingToken.R8Mapping> {
          readAccessHeld.set(ApplicationManager.getApplication().isReadAccessAllowed)
          return listOf(expectedMapping)
        }
      }
    ExtensionTestUtil.maskExtensions(ProfilerR8MappingToken.EP_NAME, listOf(fakeToken), disposableRule.disposable)

    val source = ProjectR8MappingSource(projectRule.project)
    val mappings =
      AppExecutorUtil.getAppExecutorService()
        .submit(
          Callable {
            assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
            source.getMappings()
          }
        )
        .get(30, TimeUnit.SECONDS)

    assertThat(readAccessHeld.get()).isTrue()
    assertThat(mappings).containsExactly(expectedMapping)
  }

  @Test
  fun testProjectR8MappingSourceWorksOnEdtWithoutReadLock() {
    val expectedMapping = ProfilerR8MappingToken.R8Mapping(temporaryFolder.newFile("r8_edt_map.txt").toPath(), "com.example.app")
    val readAccessHeld = AtomicBoolean(false)
    val fakeToken =
      object : ProfilerR8MappingToken<AndroidProjectSystem> {
        override fun isApplicable(projectSystem: AndroidProjectSystem): Boolean = true

        override fun getR8Mappings(projectSystem: AndroidProjectSystem): List<ProfilerR8MappingToken.R8Mapping> {
          readAccessHeld.set(ApplicationManager.getApplication().isReadAccessAllowed)
          return listOf(expectedMapping)
        }
      }
    ExtensionTestUtil.maskExtensions(ProfilerR8MappingToken.EP_NAME, listOf(fakeToken), disposableRule.disposable)

    val source = ProjectR8MappingSource(projectRule.project)
    var mappings: List<ProfilerR8MappingToken.R8Mapping> = emptyList()
    // Use SwingUtilities.invokeAndWait rather than runInEdtAndWait so the EDT runs without a write-intent lock.
    SwingUtilities.invokeAndWait {
      assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
      mappings = source.getMappings()
    }

    assertThat(readAccessHeld.get()).isTrue()
    assertThat(mappings).containsExactly(expectedMapping)
  }

  @Test
  fun getLastModifiedMillisReturnsTimestampForRegularFile() {
    val mapFile = temporaryFolder.newFile("mapping.txt")
    mapFile.setLastModified(1234000L)

    assertThat(MappingFilesLocator.getLastModifiedMillis(mapFile.absolutePath)).isEqualTo(mapFile.lastModified())
  }

  @Test
  fun getLastModifiedMillisReturnsNullForInvalidPaths() {
    val dir = temporaryFolder.newFolder("mapping_dir")
    val missingPath = temporaryFolder.root.toPath().resolve("nonexistent.txt").toString()

    assertThat(MappingFilesLocator.getLastModifiedMillis("")).isNull()
    assertThat(MappingFilesLocator.getLastModifiedMillis(dir.absolutePath)).isNull()
    assertThat(MappingFilesLocator.getLastModifiedMillis(missingPath)).isNull()
    assertThat(MappingFilesLocator.getLastModifiedMillis("invalid\u0000path")).isNull()
  }

  /** Helper to supply mapping files for testing. */
  private class DynamicR8MappingSource : R8MappingSource {
    private val mappings = mutableListOf<ProfilerR8MappingToken.R8Mapping>()

    fun add(
      text: Path,
      applicationId: String? = null,
    ): DynamicR8MappingSource {
      mappings.add(ProfilerR8MappingToken.R8Mapping(text, applicationId))
      return this
    }

    override fun getMappings(): List<ProfilerR8MappingToken.R8Mapping> = mappings
  }
}
