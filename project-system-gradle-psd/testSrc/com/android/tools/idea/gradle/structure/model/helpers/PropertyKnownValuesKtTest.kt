/*
 * Copyright (C) 2018 The Android Open Source Project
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
package com.android.tools.idea.gradle.structure.model.helpers

import com.android.ide.common.gradle.Version
import com.android.ide.common.repository.AgpVersion
import com.android.tools.idea.gradle.dsl.api.ProjectBuildModel
import com.android.tools.idea.gradle.dsl.model.BuildModelContext
import com.android.tools.idea.gradle.dsl.parser.semantics.AndroidGradlePluginVersion
import com.android.tools.idea.gradle.plugin.AgpVersions
import com.android.tools.idea.gradle.project.model.GradleAndroidDependencyModelImpl
import com.android.tools.idea.gradle.project.sync.snapshots.AndroidCoreTestProject
import com.android.tools.idea.gradle.project.sync.snapshots.TestProjectDefinition.Companion.prepareTestProject
import com.android.tools.idea.gradle.repositories.search.ArtifactRepositorySearchService
import com.android.tools.idea.gradle.repositories.search.FoundArtifact
import com.android.tools.idea.gradle.repositories.search.RepositorySearchFactory
import com.android.tools.idea.gradle.repositories.search.SearchRequest
import com.android.tools.idea.gradle.repositories.search.SearchResult
import com.android.tools.idea.gradle.repositories.search.SingleModuleSearchQuery
import com.android.tools.idea.gradle.repositories.search.combine
import com.android.tools.idea.gradle.structure.model.PsProject
import com.android.tools.idea.gradle.structure.model.PsProjectImpl
import com.android.tools.idea.gradle.structure.model.android.PsAndroidModule
import com.android.tools.idea.gradle.structure.model.android.asParsed
import com.android.tools.idea.gradle.structure.model.meta.ParsedValue
import com.android.tools.idea.gradle.structure.model.meta.ValueDescriptor
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.IntegrationTestEnvironmentRule
import com.google.common.util.concurrent.Futures
import com.intellij.testFramework.RunsInEdt
import org.hamcrest.CoreMatchers.equalTo
import org.hamcrest.core.IsEqual
import org.junit.Assert.assertThat
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@RunsInEdt
class PropertyKnownValuesKtTest {

  @get:Rule val projectRule: IntegrationTestEnvironmentRule = AndroidProjectRule.withIntegrationTestEnvironment()

  @Test
  fun testBuildTypeMatchingFallbackValuesCore() {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.PSD_SAMPLE_GROOVY, "p")
    preparedProject.open { resolvedProject ->
      val project = PsProjectImpl(resolvedProject)

      assertThat(
        buildTypeMatchingFallbackValuesCore(project),
        equalTo(listOf(ValueDescriptor("debug"), ValueDescriptor("release"), ValueDescriptor("specialRelease"))),
      )
    }
  }

  @Test
  fun testProductFlavorMatchingFallbackValuesCore() {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.PSD_SAMPLE_GROOVY, "p")
    preparedProject.open { resolvedProject ->
      val project = PsProjectImpl(resolvedProject)

      assertThat(
        productFlavorMatchingFallbackValuesCore(project, "foo"),
        equalTo(listOf(ValueDescriptor("basic"), ValueDescriptor("paid"))),
      )
      assertThat(
        productFlavorMatchingFallbackValuesCore(project, "bar"),
        equalTo(listOf(ValueDescriptor("bar"), ValueDescriptor("otherBar"))),
      )
    }
  }

  @Test
  fun testToVersionValueDescriptors() {
    val searchResults =
      listOf(
          SearchResult(listOf(FoundArtifact("rep1", "group", "name", listOf(Version.parse("1.0"), Version.parse("1.1"))))),
          SearchResult(listOf(FoundArtifact("rep2", "group", "name", listOf(Version.parse("1.0"), Version.parse("0.9"))))),
          SearchResult(listOf(), listOf(Exception("1"), Exception("2"))),
        )
        .combine()

    assertThat(
      searchResults.toVersionValueDescriptors(),
      IsEqual.equalTo(listOf(ValueDescriptor("1.1"), ValueDescriptor("1.0"), ValueDescriptor("0.9"))),
    )
  }

  @Test
  fun testToVersionValueDescriptorsWithMinimum() {
    val searchResults =
      listOf(
          SearchResult(listOf(FoundArtifact("rep1", "group", "name", listOf(Version.parse("1.0"), Version.parse("1.1"))))),
          SearchResult(listOf(FoundArtifact("rep2", "group", "name", listOf(Version.parse("1.0"), Version.parse("0.9"))))),
          SearchResult(listOf(), listOf(Exception("1"), Exception("2"))),
        )
        .combine()

    assertThat(
      searchResults.toVersionValueDescriptors { it >= Version.parse("1.0") },
      IsEqual.equalTo(listOf(ValueDescriptor("1.1"), ValueDescriptor("1.0"))),
    )
  }

  @Test
  fun testAndroidGradlePluginVersionValues() {
    val latestKnown = AgpVersions.latestKnown.toString()
    var capturedRequest: SearchRequest? = null
    val searchService =
      object : ArtifactRepositorySearchService {
        override fun search(request: SearchRequest) =
          Futures.immediateFuture(
              SearchResult(
                listOf(
                  FoundArtifact(
                    "google",
                    "com.android.tools.build",
                    "gradle",
                    listOf(Version.parse("3.0.0"), Version.parse(latestKnown), Version.parse("not-an-agp-version")),
                  )
                )
              )
            )
            .also { capturedRequest = request }
      }
    val psProject = mock<PsProject>()
    whenever(psProject.getPluginArtifactRepositories()).thenReturn(emptyList())
    whenever(psProject.repositorySearchFactory)
      .thenReturn(
        object : RepositorySearchFactory {
          override fun create(repositories: Collection<ArtifactRepositorySearchService>) = searchService
        }
      )

    val values = androidGradlePluginVersionValues(psProject).get()

    assertThat(capturedRequest?.query, equalTo(SingleModuleSearchQuery("com.android.tools.build", "gradle")))
    assertThat(values, equalTo(listOf(ValueDescriptor(latestKnown))))
  }

  @Test
  fun testAgpVersionExtraction() {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.PSD_SAMPLE_GROOVY, "p")
    preparedProject.open { resolvedProject ->
      val project = PsProjectImpl(resolvedProject)
      project.androidGradlePluginVersion = "8.5.0".asParsed()

      val appModule = project.findModuleByName("app") as PsAndroidModule
      assertThat(appModule.agpVersion(), equalTo(AgpVersion.parse("8.5.0")))
    }
  }

  @Test
  fun testAgpVersionFallbackToResolvedModelAndContext() {
    val psProject = mock<PsProject>()
    whenever(psProject.androidGradlePluginVersion).thenReturn(ParsedValue.NotSet)
    val resolvedModel = mock<GradleAndroidDependencyModelImpl>()
    whenever(resolvedModel.agpVersion).thenReturn(AgpVersion.parse("8.5.0"))
    val module = mock<PsAndroidModule>()
    whenever(module.parent).thenReturn(psProject)
    whenever(module.resolvedModel).thenReturn(resolvedModel)

    assertThat(module.agpVersion(), equalTo(AgpVersion.parse("8.5.0")))

    whenever(module.resolvedModel).thenReturn(null)
    val parsedModel = mock<ProjectBuildModel>()
    val context = mock<BuildModelContext>()
    whenever(context.agpVersion).thenReturn(AndroidGradlePluginVersion.parse("8.6.0"))
    whenever(parsedModel.context).thenReturn(context)
    whenever(psProject.parsedModel).thenReturn(parsedModel)

    assertThat(module.agpVersion(), equalTo(AgpVersion.parse("8.6.0")))
  }
}
