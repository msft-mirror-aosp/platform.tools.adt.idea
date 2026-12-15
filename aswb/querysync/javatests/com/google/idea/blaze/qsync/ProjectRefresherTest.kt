/*
 * Copyright 2023 The Bazel Authors. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.idea.blaze.qsync

import com.google.common.base.Suppliers
import com.google.common.truth.Truth
import com.google.idea.blaze.common.Label
import com.google.idea.blaze.qsync.project.BuildPackage
import com.google.idea.blaze.qsync.project.PostQuerySyncData
import com.google.idea.blaze.qsync.project.ProjectDefinition
import com.google.idea.blaze.qsync.project.ProjectStructureData
import com.google.idea.blaze.qsync.project.ProjectStructureRoot
import com.google.idea.blaze.qsync.project.QuerySyncLanguage
import com.google.idea.blaze.qsync.query.QueryData
import com.google.idea.blaze.qsync.query.QuerySpec
import com.google.idea.blaze.qsync.query.QuerySummary
import com.google.idea.blaze.qsync.query.QuerySummaryImpl
import com.google.idea.blaze.qsync.query.QuerySummaryTestUtil
import com.google.idea.common.experiments.ExperimentService
import com.google.idea.common.experiments.MockExperimentService
import com.google.idea.testing.IntellijRule
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.Optional
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class ProjectRefresherTest {
  @get:Rule val tempDir = TemporaryFolder()
  @get:Rule val intellij: IntellijRule = IntellijRule()

  /** Sets the experiments that RefreshParameters reads, e.g. the thresholds for querying the whole project. */
  private val experiments = MockExperimentService()

  @Before
  fun setUp() {
    intellij.registerApplicationService(ExperimentService::class.java, experiments)
  }

  /** The mtime of the .bzl file in the subinclude tests, long before the tests run, in whole seconds. */
  private val defsBzlMtimeMs = 1_700_000_000_000L

  private fun createRefresher(existingSnapshot: QuerySyncProjectSnapshot? = QuerySyncProjectSnapshot.EMPTY): ProjectRefresher {
    return ProjectRefresher(
      Path.of("/"),
      QuerySpec.QueryStrategy.PLAIN,
      Suppliers.ofInstance(Optional.ofNullable(existingSnapshot)),
    )
  }

  private val projectDef =
    ProjectDefinition(
      projectIncludes = setOf(Path.of("package")),
      projectExcludes = emptySet(),
      deriveTargetsFromDirectories = false,
      targetPatterns = emptyList(),
      isAndroidWorkspace = false,
      languageClasses = setOf(QuerySyncLanguage.JVM),
      testSources = emptySet(),
      systemExcludes = emptySet(),
      supportsNestedWorkspaces = true,
    )

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_wholeProjectWithNoQueryData_returnsFullUpdate() {
    val project = PostQuerySyncData.EMPTY
    val update =
      createRefresher()
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = ProjectDefinition.EMPTY,
            projectStructureData = ProjectStructureData.EMPTY,
            requestedPackages = null,
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )
    Truth.assertThat(update).isInstanceOf(FullProjectUpdate::class.java)
  }

  /**
   * Starts a refresh of [requestedPackages] in a project whose packages have the stamps in [packageStamps]: by default only package/path,
   * with stamp 2. The thresholds for querying the whole project are the experiments' values: their defaults are never reached here.
   */
  private fun startRefreshOfPackagePath(
    lastQuery: PostQuerySyncData,
    requestedPackages: Set<Path>?,
    packageStamps: Map<String, Long> = mapOf("package/path" to 2L),
    canPassQueryInFile: Boolean = true,
  ): RefreshOperation {
    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            packageStamps.entries.associate { (path, stamp) -> Path.of(path) to BuildPackage(Path.of(path), emptyList(), stamp = stamp) },
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )
    return createRefresher(QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef))
      .startPartialRefresh(
        RefreshParameters(
          lastQuery = lastQuery,
          projectDefinition = projectDef,
          projectStructureData = projectStructureData,
          requestedPackages = requestedPackages,
          mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
          canPassQueryInFile = canPassQueryInFile,
        ),
        QuerySyncTestUtils.LOGGING_CONTEXT,
      )
  }

  @Test
  fun testStartPartialRefresh_wholeProjectWithQueryData_queriesModifiedPackages() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(
          QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/path:rule", "//package/other:rule")).buildPackages
        )
        .putPackageStamp(Label.of("//package/path:path"), 1L)
        .putPackageStamp(Label.of("//package/other:other"), 3L)
        .build()
    val lastQuery = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build()

    val update =
      startRefreshOfPackagePath(lastQuery, requestedPackages = null, packageStamps = mapOf("package/path" to 2L, "package/other" to 3L))

    // The earlier query data is reused, so only the modified package is queried, not the unchanged one.
    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    Truth.assertThat((update as PartialProjectRefresh).modifiedPackages).containsExactly(Path.of("package/path"))
  }

  @Test
  fun testStartPartialRefresh_wholeProjectWithStalePackages_returnsFullUpdate() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/path:rule")).buildPackages)
        .putPackageStamp(Label.of("//package/path:path"), 2L)
        .build()
    // After an upstream revision or Bazel version change, every package is marked stale.
    val lastQuery = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build().withAllPackagesStale()

    val update = startRefreshOfPackagePath(lastQuery, requestedPackages = null)

    // Every package needs a query, so the refresh of the whole project queries the project's directories rather than listing them.
    Truth.assertThat(update).isInstanceOf(FullProjectUpdate::class.java)
  }

  /** The stamps of a project with three packages, none of which was queried in the tests below. */
  private val threePackages = mapOf("package/a" to 1L, "package/b" to 1L, "package/c" to 1L)

  @Test
  fun testStartPartialRefresh_enoughPackagesNeedAQuery_returnsFullUpdate() {
    experiments.setExperimentInt(fullQueryMinPackages, 2)
    experiments.setExperimentInt(fullQueryPercent, 50)
    val update =
      startRefreshOfPackagePath(
        PostQuerySyncData.EMPTY,
        requestedPackages = setOf(Path.of("package/a"), Path.of("package/b")),
        packageStamps = threePackages,
      )

    // Two of the three packages need a query: at least two packages, and at least half of the project's. So the whole project is queried,
    // even though not every package was requested.
    Truth.assertThat(update).isInstanceOf(FullProjectUpdate::class.java)
  }

  @Test
  fun testStartPartialRefresh_tooSmallAShareOfPackagesNeedsAQuery_queriesThem() {
    experiments.setExperimentInt(fullQueryMinPackages, 1)
    experiments.setExperimentInt(fullQueryPercent, 50)
    val update =
      startRefreshOfPackagePath(PostQuerySyncData.EMPTY, requestedPackages = setOf(Path.of("package/a")), packageStamps = threePackages)

    // One of the three packages is less than half of the project's.
    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    Truth.assertThat((update as PartialProjectRefresh).modifiedPackages).containsExactly(Path.of("package/a"))
  }

  @Test
  fun testStartPartialRefresh_fewerPackagesThanTheMinimumNeedAQuery_queriesThem() {
    experiments.setExperimentInt(fullQueryMinPackages, 3)
    experiments.setExperimentInt(fullQueryPercent, 50)
    val update =
      startRefreshOfPackagePath(
        PostQuerySyncData.EMPTY,
        requestedPackages = setOf(Path.of("package/a"), Path.of("package/b")),
        packageStamps = threePackages,
      )

    // Two packages are fewer than the minimum of three, so a small project is still only queried as needed.
    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    Truth.assertThat((update as PartialProjectRefresh).modifiedPackages).containsExactly(Path.of("package/a"), Path.of("package/b"))
  }

  @Test
  fun testStartPartialRefresh_listOfPackagesTooLong_returnsFullUpdate() {
    experiments.setExperimentInt(fullQueryMaxExpressionLength, 15)
    val update =
      startRefreshOfPackagePath(
        PostQuerySyncData.EMPTY,
        requestedPackages = setOf(Path.of("package/a")),
        packageStamps = threePackages,
        canPassQueryInFile = false,
      )

    // Listing package/a takes about 16 characters ("//package/a:* + "), more than the 15 that the expression can have, e.g. on a command
    // line. So the whole project is queried instead, whose expression only lists the project's directories.
    Truth.assertThat(update).isInstanceOf(FullProjectUpdate::class.java)
  }

  @Test
  fun testStartPartialRefresh_listOfPackagesShortEnough_queriesThem() {
    experiments.setExperimentInt(fullQueryMaxExpressionLength, 16)
    val update =
      startRefreshOfPackagePath(
        PostQuerySyncData.EMPTY,
        requestedPackages = setOf(Path.of("package/a")),
        packageStamps = threePackages,
        canPassQueryInFile = false,
      )

    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    Truth.assertThat((update as PartialProjectRefresh).modifiedPackages).containsExactly(Path.of("package/a"))
  }

  @Test
  fun testStartPartialRefresh_longListOfPackagesInAFile_queriesThem() {
    experiments.setExperimentInt(fullQueryMaxExpressionLength, 15)
    val update =
      startRefreshOfPackagePath(PostQuerySyncData.EMPTY, requestedPackages = setOf(Path.of("package/a")), packageStamps = threePackages)

    // The query is passed in a file, so the length of its expression doesn't matter.
    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    Truth.assertThat((update as PartialProjectRefresh).modifiedPackages).containsExactly(Path.of("package/a"))
  }

  @Test
  fun testStartPartialRefresh_requestedPackagesWithNoQueryData_queriesThem() {
    val update = startRefreshOfPackagePath(PostQuerySyncData.EMPTY, requestedPackages = setOf(Path.of("package/path")))

    // Only the requested package is queried, from scratch.
    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    Truth.assertThat((update as PartialProjectRefresh).modifiedPackages).containsExactly(Path.of("package/path"))
  }

  @Test
  fun testStartPartialRefresh_stalePackages_queriesOnlyRequestedOnes() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(
          QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/parent:rule", "//package/parent/child:rule"))
            .buildPackages
        )
        .putPackageStamp(Label.of("//package/parent:parent"), 50L)
        .putPackageStamp(Label.of("//package/parent/child:child"), 100L)
        .build()
    // After an upstream revision or Bazel version change, every package is marked stale.
    val lastQuery = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build().withAllPackagesStale()
    Truth.assertThat(lastQuery.querySummary().buildPackages.map { it.stamp }).containsExactly(0L, 0L)
    Truth.assertThat(lastQuery.querySummary().packages.asPathSet())
      .containsExactly(Path.of("package/parent"), Path.of("package/parent/child"))

    // Neither package changed since it was queried.
    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            mapOf(
              Path.of("package/parent") to BuildPackage(Path.of("package/parent"), emptyList(), stamp = 50L),
              Path.of("package/parent/child") to BuildPackage(Path.of("package/parent/child"), emptyList(), stamp = 100L),
            ),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )
    val update =
      createRefresher(QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef))
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = lastQuery,
            projectDefinition = projectDef,
            projectStructureData = projectStructureData,
            requestedPackages = setOf(Path.of("package/parent/child")),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )

    // The requested package is queried again. Its parent package isn't, and keeps its data until it's requested.
    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    val partialQuery = update as PartialProjectRefresh
    Truth.assertThat(partialQuery.deletedPackages).isEmpty()
    Truth.assertThat(partialQuery.modifiedPackages).containsExactly(Path.of("package/parent/child"))
  }

  @Test
  fun testStartPartialRefresh_nothingToQuery_returnsTheQueryDataItStartedFrom() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/path:rule")).buildPackages)
        .putPackageStamp(Label.of("//package/path:path"), 1L)
        .build()
    val lastQuery = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build().withAllPackagesStale()

    val update = startRefreshOfPackagePath(lastQuery, requestedPackages = emptySet())

    // The snapshot has no query data. A refresh that queries nothing returns the data that it started from, so that packages marked
    // stale stay marked.
    Truth.assertThat(update).isInstanceOf(NoopProjectRefresh::class.java)
    Truth.assertThat(update.createPostQuerySyncData(QuerySummary.EMPTY)).isSameInstanceAs(lastQuery)
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_noChanges() {
    val project: PostQuerySyncData = PostQuerySyncData.EMPTY
    val existingProject = QuerySyncProjectSnapshot.EMPTY
    val update =
      createRefresher(existingProject)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = ProjectDefinition.EMPTY,
            projectStructureData = ProjectStructureData.EMPTY,
            requestedPackages = emptySet(),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )
    Truth.assertThat(update).isInstanceOf(NoopProjectRefresh::class.java)
    Truth.assertThat(update.createPostQuerySyncData(QuerySummary.EMPTY)).isEqualTo(existingProject.queryData)
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_noChanges_noExistingProjectSnapshot() {
    val project = PostQuerySyncData.EMPTY
    val update =
      createRefresher(existingSnapshot = null)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = ProjectDefinition.EMPTY,
            projectStructureData = ProjectStructureData.EMPTY,
            requestedPackages = emptySet(),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )
    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    val partialQuery = update as PartialProjectRefresh
    Truth.assertThat(partialQuery.deletedPackages).isEmpty()
    Truth.assertThat(partialQuery.modifiedPackages).isEmpty()
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_packageModified() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/path:rule")).buildPackages)
        .putPackageStamp(Label.of("//package/path:path"), 1L)
        .build()
    val project = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build()

    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            mapOf(Path.of("package/path") to BuildPackage(Path.of("package/path"), emptyList(), stamp = 2L)),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )

    val existingSnapshot = QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef)
    val update =
      createRefresher(existingSnapshot)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = projectDef,
            projectStructureData = projectStructureData,
            requestedPackages = setOf(Path.of("package/path")),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )

    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    val partialQuery = update as PartialProjectRefresh
    Truth.assertThat(partialQuery.deletedPackages).isEmpty()
    Truth.assertThat(partialQuery.modifiedPackages).containsExactly(Path.of("package/path"))
  }

  /**
   * Starts a partial refresh that requests package/path, whose BUILD file is unchanged and loads //defs:defs.bzl. The last query recorded
   * the subinclude stamp that [subincludeStamp] returns for the package.
   */
  private fun startRefreshOfPackageLoadingDefsBzl(subincludeStamp: (QuerySummary.BuildPackage) -> Long): RefreshOperation {
    val defsBzl = tempDir.root.toPath().resolve("defs/defs.bzl")
    Files.createDirectories(defsBzl.parent)
    Files.writeString(defsBzl, "")
    Files.setLastModifiedTime(defsBzl, FileTime.fromMillis(defsBzlMtimeMs))
    val buildFile = Label.of("//package/path:BUILD")
    val queried = QuerySummaryImpl.newBuilder().putSourceFiles(QueryData.SourceFile(buildFile, listOf(Label.of("//defs:defs.bzl")))).build()
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(queried.buildPackages)
        .putPackageStamp(buildFile, 1L)
        .putSubincludeStamp(buildFile, subincludeStamp(queried.getBuildPackage(buildFile)!!))
        .build()
    val project = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build()

    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            mapOf(Path.of("package/path") to BuildPackage(Path.of("package/path"), emptyList(), stamp = 1L)),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )

    val existingSnapshot = QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef)
    return createRefresher(existingSnapshot)
      .startPartialRefresh(
        RefreshParameters(
          lastQuery = project,
          projectDefinition = projectDef,
          projectStructureData = projectStructureData,
          requestedPackages = setOf(Path.of("package/path")),
          mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(tempDir.root.toPath())),
          canPassQueryInFile = true,
        ),
        QuerySyncTestUtils.LOGGING_CONTEXT,
      )
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_subincludesChanged_packageModified() {
    // The last query saw an older version of defs.bzl.
    val update = startRefreshOfPackageLoadingDefsBzl { it.calculateSubincludeStamp { defsBzlMtimeMs - 60_000L } }

    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    val partialQuery = update as PartialProjectRefresh
    Truth.assertThat(partialQuery.deletedPackages).isEmpty()
    Truth.assertThat(partialQuery.modifiedPackages).containsExactly(Path.of("package/path"))
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_subincludesUnchanged_returnsNoop() {
    val update = startRefreshOfPackageLoadingDefsBzl { it.calculateSubincludeStamp { defsBzlMtimeMs } }

    Truth.assertThat(update).isInstanceOf(NoopProjectRefresh::class.java)
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_packageAdded() {
    val project = PostQuerySyncData.EMPTY

    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            mapOf(Path.of("package/newpkg") to BuildPackage(Path.of("package/newpkg"), emptyList(), stamp = 100L)),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )

    val existingSnapshot = QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef)
    val update =
      createRefresher(existingSnapshot)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = projectDef,
            projectStructureData = projectStructureData,
            requestedPackages = setOf(Path.of("package/newpkg")),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )

    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    val partialQuery = update as PartialProjectRefresh
    Truth.assertThat(partialQuery.deletedPackages).isEmpty()
    Truth.assertThat(partialQuery.modifiedPackages).containsExactly(Path.of("package/newpkg"))
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_packageAdded_withParentPackage() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/parent:rule")).buildPackages)
        .putPackageStamp(Label.of("//package/parent:parent"), 50L)
        .build()
    val project = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build()

    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            mapOf(
              Path.of("package/parent") to BuildPackage(Path.of("package/parent"), emptyList(), stamp = 50L),
              Path.of("package/parent/child") to BuildPackage(Path.of("package/parent/child"), emptyList(), stamp = 100L),
            ),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )

    val existingSnapshot = QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef)
    val update =
      createRefresher(existingSnapshot)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = projectDef,
            projectStructureData = projectStructureData,
            requestedPackages = setOf(Path.of("package/parent/child")),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )

    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    val partialQuery = update as PartialProjectRefresh
    Truth.assertThat(partialQuery.deletedPackages).isEmpty()
    Truth.assertThat(partialQuery.modifiedPackages).containsExactly(Path.of("package/parent/child"), Path.of("package/parent"))
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_packageDeleted() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/deleted:rule")).buildPackages)
        .putPackageStamp(Label.of("//package/deleted:deleted"), 100L)
        .build()
    val project = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build()

    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            emptyMap(),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )

    val existingSnapshot = QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef)
    val update =
      createRefresher(existingSnapshot)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = projectDef,
            projectStructureData = projectStructureData,
            requestedPackages = emptySet(),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )

    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    val partialQuery = update as PartialProjectRefresh
    Truth.assertThat(partialQuery.deletedPackages).containsExactly(Path.of("package/deleted"))
    Truth.assertThat(partialQuery.modifiedPackages).isEmpty()
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_packagesModifiedAndDeleted() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(
          QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/mod:rule", "//package/del:rule")).buildPackages
        )
        .putPackageStamp(Label.of("//package/mod:mod"), 100L)
        .putPackageStamp(Label.of("//package/del:del"), 100L)
        .build()
    val project = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build()

    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            mapOf(Path.of("package/mod") to BuildPackage(Path.of("package/mod"), emptyList(), stamp = 200L)),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )

    val existingSnapshot = QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef)
    val update =
      createRefresher(existingSnapshot)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = projectDef,
            projectStructureData = projectStructureData,
            requestedPackages = setOf(Path.of("package/mod")),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )

    Truth.assertThat(update).isInstanceOf(PartialProjectRefresh::class.java)
    val partialQuery = update as PartialProjectRefresh
    Truth.assertThat(partialQuery.modifiedPackages).containsExactly(Path.of("package/mod"))
    Truth.assertThat(partialQuery.deletedPackages).containsExactly(Path.of("package/del"))
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_packageOutsideProjectScope_ignored() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//other/package:rule")).buildPackages)
        .putPackageStamp(Label.of("//other/package:package"), 100L)
        .build()
    val project = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build()

    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("other"),
            mapOf(Path.of("other/package") to BuildPackage(Path.of("other/package"), emptyList(), stamp = 200L)),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )

    val existingSnapshot = QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef)
    val update =
      createRefresher(existingSnapshot)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = projectDef,
            projectStructureData = projectStructureData,
            requestedPackages = setOf(Path.of("other/package")),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )

    Truth.assertThat(update).isInstanceOf(NoopProjectRefresh::class.java)
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_packageUnchanged_returnsNoop() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/path:rule")).buildPackages)
        .putPackageStamp(Label.of("//package/path:path"), 100L)
        .build()
    val project = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build()

    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            mapOf(Path.of("package/path") to BuildPackage(Path.of("package/path"), emptyList(), stamp = 100L)),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )

    val existingSnapshot = QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef)
    val update =
      createRefresher(existingSnapshot)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = projectDef,
            projectStructureData = projectStructureData,
            requestedPackages = setOf(Path.of("package/path")),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )

    Truth.assertThat(update).isInstanceOf(NoopProjectRefresh::class.java)
  }

  @Test
  @Throws(Exception::class)
  fun testStartPartialRefresh_userRequiredPackageNotInProjectStructure_ignored() {
    val project = PostQuerySyncData.EMPTY
    val projectStructureData = ProjectStructureData.EMPTY
    val existingSnapshot = QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef)
    val update =
      createRefresher(existingSnapshot)
        .startPartialRefresh(
          RefreshParameters(
            lastQuery = project,
            projectDefinition = projectDef,
            projectStructureData = projectStructureData,
            requestedPackages = setOf(Path.of("package/nonexistent")),
            mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
            canPassQueryInFile = true,
          ),
          QuerySyncTestUtils.LOGGING_CONTEXT,
        )

    Truth.assertThat(update).isInstanceOf(NoopProjectRefresh::class.java)
  }

  /** Starts a refresh of `package/path`, which changed since [lastQuery], with `PLAIN_WITH_SAFE_FILTERS` configured. */
  private fun startRefreshWithSafeFiltersConfigured(lastQuery: PostQuerySyncData): RefreshOperation {
    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            mapOf(Path.of("package/path") to BuildPackage(Path.of("package/path"), emptyList(), stamp = 2L)),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )
    val refresher =
      ProjectRefresher(
        Path.of("/"),
        QuerySpec.QueryStrategy.PLAIN_WITH_SAFE_FILTERS,
        Suppliers.ofInstance(Optional.of(QuerySyncProjectSnapshot.EMPTY.withProjectDefinition(projectDef))),
      )
    return refresher.startPartialRefresh(
      RefreshParameters(
        lastQuery = lastQuery,
        projectDefinition = projectDef,
        projectStructureData = projectStructureData,
        requestedPackages = setOf(Path.of("package/path")),
        mtimeReader = CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
        canPassQueryInFile = true,
      ),
      QuerySyncTestUtils.LOGGING_CONTEXT,
    )
  }

  @Test
  fun testStartPartialRefresh_noEarlierQueryData_usesConfiguredStrategy() {
    // PostQuerySyncData.EMPTY records PLAIN, but it has no packages.
    val update = startRefreshWithSafeFiltersConfigured(lastQuery = PostQuerySyncData.EMPTY)

    Truth.assertThat(update.querySpec.get().queryStrategy()).isEqualTo(QuerySpec.QueryStrategy.PLAIN_WITH_SAFE_FILTERS)
    val queryOutput = QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/path:rule"))
    Truth.assertThat(update.createPostQuerySyncData(queryOutput).querySummary().queryStrategy)
      .isEqualTo(QuerySpec.QueryStrategy.PLAIN_WITH_SAFE_FILTERS)
  }

  @Test
  fun testStartPartialRefresh_earlierQueryData_keepsItsStrategy() {
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putAllPackages(QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/path:rule")).buildPackages)
        .putPackageStamp(Label.of("//package/path:path"), 1L)
        .setQueryStrategy(QuerySpec.QueryStrategy.FILTERING_TO_KNOWN_AND_USED_TARGETS)
        .build()
    val update =
      startRefreshWithSafeFiltersConfigured(lastQuery = PostQuerySyncData.EMPTY.toBuilder().setQuerySummary(querySummary).build())

    Truth.assertThat(update.querySpec.get().queryStrategy()).isEqualTo(QuerySpec.QueryStrategy.FILTERING_TO_KNOWN_AND_USED_TARGETS)
    val queryOutput = QuerySummaryImpl.create(QuerySummaryTestUtil.createProtoForPackages("//package/path:rule"))
    Truth.assertThat(update.createPostQuerySyncData(queryOutput).querySummary().queryStrategy)
      .isEqualTo(QuerySpec.QueryStrategy.FILTERING_TO_KNOWN_AND_USED_TARGETS)
  }

  @Test
  fun testFullProjectUpdate_preservesAndUpdatesPackageStamps() {
    val projectStructureData =
      ProjectStructureData.create(
        listOf(
          ProjectStructureRoot(
            Path.of("package"),
            mapOf(Path.of("package/path") to BuildPackage(Path.of("package/path"), emptyList(), stamp = 12345L)),
          )
        ),
        setOf(QuerySyncLanguage.JVM),
      )

    val update =
      createRefresher()
        .startFullUpdate(
          QuerySyncTestUtils.LOGGING_CONTEXT,
          projectDef,
          projectStructureData,
          CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
        )
    Truth.assertThat(update).isInstanceOf(FullProjectUpdate::class.java)

    val querySummary = QuerySummaryTestUtil.createProtoForPackages("//package/path:rule")
    val postQuerySyncData = update.createPostQuerySyncData(QuerySummaryImpl.create(querySummary))
    val pkg = postQuerySyncData.querySummary().getBuildPackage(Label.of("//package/path:path"))
    Truth.assertThat(pkg?.stamp).isEqualTo(12345L)
  }

  @Test
  fun testFullProjectUpdate_stampsSubincludes() {
    val update =
      createRefresher()
        .startFullUpdate(
          QuerySyncTestUtils.LOGGING_CONTEXT,
          projectDef,
          ProjectStructureData.EMPTY,
          CachingFileMtimeReader(BlazeSubincludeFileResolver(Path.of("/"))),
        )
    val querySummary =
      QuerySummaryImpl.newBuilder()
        .putSourceFiles(QueryData.SourceFile(Label.of("//package/path:BUILD"), listOf(Label.of("//defs:defs.bzl"))))
        .build()

    val postQuerySyncData = update.createPostQuerySyncData(querySummary)

    // defs.bzl doesn't exist under the workspace root, so it's hashed as missing.
    val pkg = postQuerySyncData.querySummary().getBuildPackage(Label.of("//package/path:BUILD"))!!
    Truth.assertThat(pkg.subincludeStamp).isNotEqualTo(0L)
    Truth.assertThat(pkg.subincludeStamp).isEqualTo(pkg.calculateSubincludeStamp { MISSING_MTIME })
  }
}
