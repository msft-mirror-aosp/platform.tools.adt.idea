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
package com.google.idea.blaze.base.qsync

import com.google.common.collect.ImmutableCollection
import com.google.common.collect.ImmutableMap
import com.google.common.collect.ImmutableSet
import com.google.common.io.ByteSource
import com.google.common.io.MoreFiles
import com.google.common.util.concurrent.Uninterruptibles
import com.google.idea.blaze.base.async.executor.BlazeExecutor
import com.google.idea.blaze.base.bazel.BuildSystem
import com.google.idea.blaze.base.command.info.BlazeInfo
import com.google.idea.blaze.base.logging.utils.querysync.BuildDepsStatsScope
import com.google.idea.blaze.base.model.primitives.WorkspaceRoot
import com.google.idea.blaze.base.plugin.BuildSystemVersionChecker
import com.google.idea.blaze.base.scope.BlazeContext
import com.google.idea.blaze.base.settings.BuildSystemName
import com.google.idea.blaze.base.sync.projectview.WorkspaceLanguageSettings
import com.google.idea.blaze.base.sync.workspace.WorkspacePathResolver
import com.google.idea.blaze.base.util.SaveUtil
import com.google.idea.blaze.base.vcs.BlazeVcsHandlerProvider.BlazeVcsHandler
import com.google.idea.blaze.common.Context
import com.google.idea.blaze.common.Label
import com.google.idea.blaze.common.PrintOutput
import com.google.idea.blaze.common.artifact.BuildArtifactCache
import com.google.idea.blaze.common.vcs.VcsState
import com.google.idea.blaze.exception.BuildException
import com.google.idea.blaze.qsync.BazelSubincludeFileResolver
import com.google.idea.blaze.qsync.BlazeQueryParser
import com.google.idea.blaze.qsync.BlazeSubincludeFileResolver
import com.google.idea.blaze.qsync.CachingFileMtimeReader
import com.google.idea.blaze.qsync.ProjectBuilder
import com.google.idea.blaze.qsync.ProjectStructureReader
import com.google.idea.blaze.qsync.RefreshParameters
import com.google.idea.blaze.qsync.deps.ArtifactTracker
import com.google.idea.blaze.qsync.project.BuildGraphData
import com.google.idea.blaze.qsync.project.PostQuerySyncData
import com.google.idea.blaze.qsync.project.ProjectDefinition
import com.google.idea.blaze.qsync.project.ProjectPath
import com.google.idea.blaze.qsync.project.ProjectProto
import com.google.idea.blaze.qsync.project.ProjectStructureData
import com.google.idea.blaze.qsync.project.update.ProjectProtoUpdateOperation
import com.intellij.openapi.project.Project
import java.io.IOException
import java.nio.file.Path
import java.util.Optional
import java.util.concurrent.ExecutionException
import kotlin.jvm.optionals.getOrNull

/**
 * Encapsulates a loaded query sync project and it's dependencies for readonly consumers.
 *
 * This class also maintains a [QuerySyncProjectData] instance whose job is to expose project state to the rest of the plugin and IDE.
 */
interface ReadonlyQuerySyncProject {
  val buildSystem: BuildSystem
  val projectDefinition: ProjectDefinition
  val languageSettings: QuerySyncLanguageSettings
  val workspaceRoot: WorkspaceRoot
  val projectPathResolver: ProjectPath.Resolver
  val projectData: QuerySyncProjectData

  fun getWorkingSet(create: BlazeContext): Set<Path>

  fun dependsOnAnyOf_DO_NOT_USE_BROKEN(target: Label, deps: Set<Label>): Boolean

  fun containsPath(absolutePath: Path): Boolean

  fun explicitlyExcludesPath(absolutePath: Path): Boolean

  fun getBugreportFiles(): Map<String, ByteSource>
}

/**
 * Encapsulates a loaded querysync project and it's dependencies.
 *
 * This class also maintains a [QuerySyncProjectData] instance whose job is to expose project state to the rest of the plugin and IDE.
 */
class QuerySyncProject(
  val ideProject: Project,
  private val snapshotHolder: SnapshotHolder,
  override val workspaceRoot: WorkspaceRoot,
  val artifactTracker: ArtifactTracker<*>,
  val buildArtifactCache: BuildArtifactCache,
  val dependencyBuilder: DependencyBuilder,
  val dependencyTracker: DependencyTracker,
  private val appInspectorTracker: AppInspectorTracker,
  private val projectQuerier: ProjectQuerier,
  private val projectBuilder: ProjectBuilder,
  override val projectDefinition: ProjectDefinition,
  override val languageSettings: QuerySyncLanguageSettings,
  // TODO(mathewi) only one of these two should strictly be necessary:
  val workspacePathResolver: WorkspacePathResolver,
  override val projectPathResolver: ProjectPath.Resolver,
  val workspaceLanguageSettings: WorkspaceLanguageSettings,
  val sourceToTargetMap: QuerySyncSourceToTargetMap,
  override val buildSystem: BuildSystem,
  val projectProtoUpdateOperations: Collection<ProjectProtoUpdateOperation>,
  val handledRuleKinds: Set<String>,
  val protoRules: BuildGraphData.ProtoRules,
  private val projectStructureReader: ProjectStructureReader,
  val vcsHandler: BlazeVcsHandler?,
  val bazelInfoProvider: BazelInfoProvider,
) : ReadonlyQuerySyncProject {
  override val projectData: QuerySyncProjectData
    get() {
      var projectData = QuerySyncProjectData(workspacePathResolver, workspaceLanguageSettings)
      val snapshot = this.snapshotHolder.current.getOrNull()
      if (snapshot != null) {
        projectData = projectData.withSnapshot(snapshot)
      }
      return projectData
    }

  @JvmRecord data class QueryCoreSyncResult(val postQuerySyncData: PostQuerySyncData, val graph: BuildGraphData)

  @Throws(BuildException::class)
  fun syncQueryCore(context: BlazeContext, postQuerySyncData: PostQuerySyncData): QueryCoreSyncResult {
    val graph = buildGraphData(postQuerySyncData, context)
    return QueryCoreSyncResult(postQuerySyncData, graph)
  }

  fun getBazelVersion(context: BlazeContext): String? {
    return try {
      bazelInfoProvider.getBazelVersion(context).orElse(null)
    } catch (e: BuildException) {
      context.handleExceptionAsWarning("Could not get bazel version", e)
      null
    }
  }

  fun getVcsState(context: BlazeContext): VcsState? {
    val stateFuture = vcsHandler?.getVcsState(context, BlazeExecutor.getInstance().executor) ?: return null
    if (stateFuture.isEmpty()) {
      return null
    }
    return try {
      Uninterruptibles.getUninterruptibly(stateFuture.get())
    } catch (e: ExecutionException) {
      context.handleExceptionAsWarning("WARNING: Could not get VCS state, future updates may be suboptimal", e.cause)
      null
    }
  }

  fun runQueryAndComputePostQuerySyncData(
    context: BlazeContext,
    lastQuery: PostQuerySyncData?,
    vcsState: VcsState?,
    bazelVersion: String?,
    projectStructureData: ProjectStructureData,
    requestedPackages: Set<Path>?,
  ): PostQuerySyncData {
    val queryDataToReuse =
      when {
        lastQuery == null -> PostQuerySyncData.EMPTY
        // Query data written by an older IDE may not merge with a new query.
        !lastQuery.querySummary().isCompatibleWithCurrentPluginVersion -> {
          context.output(PrintOutput.output("IDE has updated since last sync: querying the requested packages from scratch"))
          PostQuerySyncData.EMPTY
        }
        !hasUpstreamRevisionOrBazelVersionChanged(context, vcsState, bazelVersion) -> lastQuery
        // The packages that aren't requested keep their data until they are.
        else -> {
          context.output(PrintOutput.output("Querying the requested packages from scratch, and the others when they're requested"))
          lastQuery.withAllPackagesStale()
        }
      }
    val refreshParameters =
      RefreshParameters(
        queryDataToReuse,
        projectDefinition,
        projectStructureData,
        requestedPackages = requestedPackages,
        mtimeReader = createMtimeReader(context),
        canPassQueryInFile = canPassQueryInFile(),
      )
    val postQuerySyncData = projectQuerier.update(refreshParameters, context)
    return postQuerySyncData
  }

  /**
   * Returns whether the query can be passed in a file (`--query_file`), as [BazelQueryRunner] then does, so that its length doesn't matter.
   */
  private fun canPassQueryInFile(): Boolean =
    buildSystem
      .getBuildInvoker(ideProject, emptySet())
      .map { BuildSystem.BuildInvoker.Capability.SUPPORT_QUERY_FILE in it.capabilities }
      .orElse(true)

  /**
   * Returns the reader of the files that packages load, for one sync. Blaze projects only load files from the main repository. Bazel
   * projects can also load files from local repositories, which needs the directories that `bazel info` gives. They come from
   * [bazelInfoProvider], which keeps the output of the `bazel info` that sync ran for the Bazel version, so it doesn't run again.
   */
  private fun createMtimeReader(context: BlazeContext): CachingFileMtimeReader {
    val subincludeFileResolver =
      when (buildSystem.name) {
        BuildSystemName.Blaze -> BlazeSubincludeFileResolver(workspaceRoot.path())
        BuildSystemName.Bazel -> {
          val blazeInfo = runCatching {
            bazelInfoProvider.getBlazeInfo(context)
          }
            .onFailure {
              context.output(PrintOutput.log("Could not get bazel info, so changes to files in other repositories are not detected"))
            }
            .getOrNull()
          BazelSubincludeFileResolver(
            workspaceRoot.path(),
            outputBase = blazeInfo?.outputBase?.toPath(),
            installBase = blazeInfo?.pathOf(BlazeInfo.INSTALL_BASE_KEY),
            repositoryCache = blazeInfo?.pathOf(BlazeInfo.REPOSITORY_CACHE_KEY),
          )
        }
      }
    return CachingFileMtimeReader(subincludeFileResolver)
  }

  /** Returns the path that `bazel info` gives for [key], or null if it gives none. */
  private fun BlazeInfo.pathOf(key: String): Path? = get(key)?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }

  /**
   * Returns whether the upstream revision or the Bazel version changed since the last sync. Query data from before such a change is out of
   * date.
   */
  private fun hasUpstreamRevisionOrBazelVersionChanged(
    context: Context<*>,
    latestVcsState: VcsState?,
    latestBazelVersion: String?,
  ): Boolean {
    val currentSnapshot = snapshotHolder.current.getOrNull()
    val snapshotVcsState = currentSnapshot?.vcsState
    val snapshotBazelVersion = currentSnapshot?.bazelVersion

    if (snapshotVcsState != null && latestVcsState != null && snapshotVcsState.upstreamRevision != latestVcsState.upstreamRevision) {
      context.output(
        PrintOutput.output(
          "Upstream revision has changed %s -> %s",
          snapshotVcsState.upstreamRevision,
          latestVcsState.upstreamRevision,
        )
      )
      return true
    }
    // As with the VCS state, an unknown version, e.g. when `bazel info` failed, isn't a change.
    if (snapshotBazelVersion != null && latestBazelVersion != null && snapshotBazelVersion != latestBazelVersion) {
      context.output(
        PrintOutput.output(
          "Bazel version has changed %s -> %s",
          snapshotBazelVersion,
          latestBazelVersion,
        )
      )
      return true
    }
    return false
  }

  fun computeProjectStructureData(context: BlazeContext, lastProjectStructureData: ProjectStructureData?): ProjectStructureData {
    return lastProjectStructureData ?: readProjectStructureFromDirectory(context)
  }

  fun readProjectStructureFromDirectory(context: Context<*>): ProjectStructureData =
    projectStructureReader.read(context, workspaceRoot.path(), projectDefinition)

  /** Returns the set of targets with direct dependencies on `targets`. */
  fun getTargetsDependingOn(targets: Set<Label>): Set<Label> {
    val snapshot = snapshotHolder.current.orElseThrow()
    return snapshot.staleGraph.getSameLanguageTargetsDependingOn(targets)
  }

  /** Returns workspace-relative paths of modified files, according to the VCS */
  @Throws(BuildException::class)
  override fun getWorkingSet(context: BlazeContext): Set<Path> {
    SaveUtil.saveAllFiles()
    val vcsState: VcsState
    val computed = getVcsState(context)
    if (computed != null) {
      vcsState = computed
    } else {
      context.output(PrintOutput("Failed to compute working set. Falling back on sync data"))
      val snapshot = snapshotHolder.current.orElseThrow()
      vcsState = snapshot.vcsState ?: throw BuildException("No VCS state, cannot calculate affected targets")
    }
    return vcsState.modifiedFiles()
  }

  fun buildDependencies(context: BlazeContext, request: DependencyTracker.DependencyBuildRequest): Boolean {
    BlazeContext.create(context).use { context ->
      try {
        context.push(BuildDepsStatsScope())
        if (BuildSystemVersionChecker.verifyVersionSupported(ideProject, context, projectData.getBlazeVersionData())) {
          return this.dependencyTracker.buildDependenciesForTargets(context, request)
        }
        throw BuildException(String.format("Failed to build dependencies - %s version not supported", buildSystem.name))
      } catch (e: IOException) {
        throw BuildException("Failed to build dependencies", e)
      }
    }
  }

  private fun buildGraphData(postQuerySyncData: PostQuerySyncData, context: Context<*>): BuildGraphData {
    return BlazeQueryParser(
        projectDefinition.effectiveTargetPatterns,
        postQuerySyncData.querySummary(),
        context,
        ImmutableSet.copyOf(handledRuleKinds),
        HandledRulesProvider.getNotHandledRuleKinds(handledRuleKinds),
        protoRules,
      )
      .parse()
  }

  @Throws(IOException::class, BuildException::class)
  fun buildAppInspector(parentContext: BlazeContext, inspector: Label): ImmutableCollection<Path> {
    BlazeContext.create(parentContext).use { context ->
      context.push(BuildDepsStatsScope())
      return appInspectorTracker.buildAppInspector(context, inspector)
    }
  }

  fun isReadyForAnalysis(path: Path): Boolean {
    if (!path.startsWith(workspaceRoot.path())) {
      // Not in the workspace.
      // p == null can occur if the file is a zip entry.
      return true
    }

    val snapshot = snapshotHolder() ?: return true
    val workspaceRelativePath = workspaceRoot.relativize(path)
    // A file of a package that hasn't been queried has no known targets, so nothing looks pending. It isn't ready until its package is
    // queried and its dependencies are built.
    return !snapshot.isInUnqueriedPackage(workspaceRelativePath) && snapshot.getPendingTargets(workspaceRelativePath).isEmpty()
  }

  class CreateProjectStructureResult(val projectStructure: ProjectProto.Project, val artifactState: ArtifactTracker.State)

  fun createProjectStructure(
    context: BlazeContext,
    graph: BuildGraphData,
    projectStructureData: ProjectStructureData,
  ): CreateProjectStructureResult {
    val artifactTrackerState = artifactTracker.getStateSnapshot()
    val newProjectStructure =
      projectBuilder.createBlazeProjectStructure(
        context,
        projectDefinition,
        graph,
        projectStructureData,
        artifactTrackerState,
        projectProtoUpdateOperations,
      )
    return CreateProjectStructureResult(newProjectStructure, artifactTrackerState)
  }

  /** Returns true if `absolutePath` is in a project include */
  override fun containsPath(absolutePath: Path): Boolean {
    if (!workspaceRoot.isInWorkspace(absolutePath.toFile())) {
      return false
    }
    val workspaceRelative = workspaceRoot.path().relativize(absolutePath)
    return projectDefinition.isIncluded(workspaceRelative)
  }

  /**
   * Returns true if `absolutePath` is specified in a project exclude.
   *
   * A path not added or excluded the project definition will return false for both `containsPath` and `explicitlyExcludesPath`
   */
  override fun explicitlyExcludesPath(absolutePath: Path): Boolean {
    if (!workspaceRoot.isInWorkspace(absolutePath.toFile())) {
      return false
    }
    val workspaceRelative = workspaceRoot.path().relativize(absolutePath)
    return projectDefinition.isExcluded(workspaceRelative)
  }

  /**
   * Returns true if the file is in the project and has been added to the workspace since the last IDE sync operation (Sync Project with
   * BUILD files), return false otherwise, or an empty [ ] if this information cannot be determined.
   *
   * Newly added files are determined by the following conditions:
   * * They are in a project source root
   * * They don't exist as a known source file for a target.
   * * They don't exist at the vcs snapshot at the most recent sync
   */
  fun projectFileAddedSinceSync(absolutePath: Path): Optional<Boolean> {
    if (!workspaceRoot.isInWorkspace(absolutePath.toFile())) {
      return Optional.of<Boolean>(false)
    }

    if (!containsPath(absolutePath)) {
      return Optional.of<Boolean>(false)
    }

    // Check known source files.
    val workspaceRelative = workspaceRoot.path().relativize(absolutePath)
    if (snapshotHolder()?.staleGraph?.sourceFileToLabel(workspaceRelative) != null) {
      return Optional.of<Boolean>(false)
    }

    val snapshotPath = snapshotHolder.current.map { it.vcsState }.flatMap { it?.workspaceSnapshotPath }

    return snapshotPath.map { !it.resolve(workspaceRelative).toFile().exists() }
  }

  override fun getBugreportFiles(): Map<String, ByteSource> {
    val snapshotFilePath = getSnapshotFilePath(ideProject)
    return ImmutableMap.builder<String, ByteSource>()
      .put(snapshotFilePath.fileName.toString(), MoreFiles.asByteSource(snapshotFilePath))
      .putAll(artifactTracker.getBugreportFiles())
      .putAll(snapshotHolder.getBugreportFiles())
      .putAll(buildArtifactCache.getBugreportFiles())
      .build()
  }

  // TODO: b/397649793 - Remove this method when fixed.
  override fun dependsOnAnyOf_DO_NOT_USE_BROKEN(target: Label, deps: Set<Label>): Boolean {
    return snapshotHolder.current.map { it.staleGraph }.map { it.dependsOnAnyOf_DO_NOT_USE_BROKEN(target, deps) }.orElse(false)
  }
}

fun getSnapshotFilePath(project: Project): Path {
  return Path.of(project.basePath).resolve("qsyncdata.gz")
}
