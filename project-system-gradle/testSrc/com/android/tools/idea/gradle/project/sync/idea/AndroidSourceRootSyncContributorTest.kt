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
package com.android.tools.idea.gradle.project.sync.idea

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.tooling.model.DomainObjectSet
import org.gradle.tooling.model.idea.IdeaContentRoot
import org.gradle.tooling.model.idea.IdeaModule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever

class AndroidSourceRootSyncContributorTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun zeroExcludeDirectoriesPreservesContentRoot() {
    val moduleDir = tempFolder.newFolder("app")
    val module = ideaModule(contentRoot(moduleDir, emptySet()))

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(moduleDir, emptySet<File>())
  }

  @Test
  fun emptyAndNullContentRootsReturnEmptyMap() {
    assertThat(resolveHolderModuleExcludedDirectories(ideaModule())).isEmpty()
    assertThat(resolveHolderModuleExcludedDirectories(mock(IdeaModule::class.java))).isEmpty()
    assertThat(resolveHolderModuleExcludedDirectories(ideaModule(contentRoot(null, setOf(tempFolder.root))))).isEmpty()
  }

  @Test
  fun singleExcludeDirectoryDoesNotShrinkContentRoot() {
    val moduleDir = tempFolder.newFolder("app")
    val buildDir = File(moduleDir, "build")
    val module = ideaModule(contentRoot(moduleDir, setOf(buildDir)))

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(moduleDir, setOf(buildDir))
  }

  @Test
  fun multipleExcludeDirectoriesPreserveContentRoot() {
    val moduleDir = tempFolder.newFolder("app")
    val gradleDir = File(moduleDir, ".gradle")
    val buildDir = File(moduleDir, "build")
    val module = ideaModule(contentRoot(moduleDir, setOf(gradleDir, buildDir)))

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(moduleDir, setOf(gradleDir, buildDir))
  }

  @Test
  fun nestedExcludeDirectoriesDoNotShrinkContentRootToCommonSubdirectory() {
    val moduleDir = tempFolder.newFolder("app")
    val intermediates = File(moduleDir, "build/intermediates")
    val generated = File(moduleDir, "build/generated")
    val module = ideaModule(contentRoot(moduleDir, setOf(intermediates, generated)))

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(moduleDir, setOf(intermediates, generated))
  }

  @Test
  fun excludeDirectoriesOutsideContentRootAreIgnored() {
    val moduleDir = tempFolder.newFolder("app")
    val gradleDir = File(moduleDir, ".gradle")
    val externalBuildDir = File(tempFolder.root, "out/app")
    val module = ideaModule(contentRoot(moduleDir, setOf(gradleDir, externalBuildDir)))

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(moduleDir, setOf(gradleDir))
  }

  @Test
  fun onlyExternalExcludeDirectoryPreservesContentRootWithNoExcludes() {
    val moduleDir = tempFolder.newFolder("app")
    val externalBuildDir = File(tempFolder.root, "out/app")
    val module = ideaModule(contentRoot(moduleDir, setOf(externalBuildDir)))

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(moduleDir, emptySet<File>())
  }

  @Test
  fun duplicateCanonicalContentRootsMergeExcludedDirectories() {
    val moduleDir = tempFolder.newFolder("app")
    val unnormalizedModuleDir = File(moduleDir, "sub/..")
    val gradleDir = File(moduleDir, ".gradle")
    val buildDir = File(moduleDir, "build")
    val module =
      ideaModule(
        contentRoot(moduleDir, setOf(gradleDir)),
        contentRoot(unnormalizedModuleDir, setOf(buildDir)),
      )

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(moduleDir, setOf(gradleDir, buildDir))
  }

  @Test
  fun multipleDistinctContentRootsKeepOwnExcludedDirectories() {
    val rootA = tempFolder.newFolder("rootA")
    val rootB = tempFolder.newFolder("rootB")
    val excludeA = File(rootA, "build")
    val excludeB = File(rootB, "out")
    val module =
      ideaModule(
        contentRoot(rootA, setOf(excludeA, excludeB)),
        contentRoot(rootB, setOf(excludeB)),
      )

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(rootA, setOf(excludeA), rootB, setOf(excludeB))
  }

  @Test
  fun unnormalizedContentRootAppearingFirstIsCanonicalized() {
    val moduleDir = tempFolder.newFolder("app")
    val unnormalizedModuleDir = File(moduleDir, "sub/..")
    val gradleDir = File(moduleDir, ".gradle")
    val buildDir = File(moduleDir, "build")
    val module =
      ideaModule(
        contentRoot(unnormalizedModuleDir, setOf(gradleDir)),
        contentRoot(moduleDir, setOf(buildDir)),
      )

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(moduleDir, setOf(gradleDir, buildDir))
  }

  @Test
  fun unnormalizedAndDuplicateSpellingExcludeDirectoriesAreCanonicalizedAndDeduplicated() {
    val moduleDir = tempFolder.newFolder("app")
    val buildDir = File(moduleDir, "build")
    val unnormalizedBuildDir = File(moduleDir, "sub/../build")
    val dotGradleDir = File(moduleDir, ".gradle")
    val unnormalizedDotGradleDir = File(moduleDir, "./.gradle")
    val module = ideaModule(contentRoot(moduleDir, linkedSetOf(unnormalizedBuildDir, buildDir, unnormalizedDotGradleDir)))

    val result = resolveHolderModuleExcludedDirectories(module)

    assertThat(result).containsExactly(moduleDir, setOf(buildDir, dotGradleDir))
  }

  private fun contentRoot(rootDir: File?, excludeDirs: Set<File>?): IdeaContentRoot =
    mock(IdeaContentRoot::class.java).apply {
      whenever(rootDirectory).thenReturn(rootDir)
      whenever(excludeDirectories).thenReturn(excludeDirs)
    }

  @Suppress("UNCHECKED_CAST")
  private fun ideaModule(vararg contentRoots: IdeaContentRoot?): IdeaModule =
    mock(IdeaModule::class.java).apply {
      val items = contentRoots.toList()
      val domainObjectSet =
        object : LinkedHashSet<IdeaContentRoot?>(items), DomainObjectSet<IdeaContentRoot?> {
          override fun getAt(index: Int): IdeaContentRoot? = items[index]

          override fun getAll(): List<IdeaContentRoot?> = items
        }
          as DomainObjectSet<out IdeaContentRoot>
      whenever(this.contentRoots).thenReturn(domainObjectSet)
    }
}
