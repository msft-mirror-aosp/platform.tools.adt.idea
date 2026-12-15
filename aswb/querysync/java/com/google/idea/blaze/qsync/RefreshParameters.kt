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

import com.google.common.collect.Maps
import com.google.idea.blaze.common.Context
import com.google.idea.blaze.common.PrintOutput
import com.google.idea.blaze.qsync.project.PostQuerySyncData
import com.google.idea.blaze.qsync.project.ProjectDefinition
import com.google.idea.blaze.qsync.project.ProjectStructureData
import com.google.idea.common.experiments.IntExperiment
import java.nio.file.Path

/**
 * The fewest packages to query that make a refresh query the whole project, with [fullQueryPercent], so that small projects are only
 * queried as needed. See [RefreshParameters.queriesWholeProject].
 */
val fullQueryMinPackages = IntExperiment("query.sync.full.query.min.packages", 100)

/** The share of the project's packages, in percent, to query that makes a refresh query the whole project, with [fullQueryMinPackages]. */
val fullQueryPercent = IntExperiment("query.sync.full.query.percent", 90)

/**
 * The longest list of packages, in characters of query expression, that a refresh queries rather than the whole project, when the query
 * can't be passed in a file ([RefreshParameters.canPassQueryInFile]). Local Bazel and Blaze pass it in a file, so its length doesn't matter
 * there. The Build API, MDProxy and remote gLinux invokers can't: the whole expression is then one command-line argument, whose length is
 * limited to 128 KiB per argument and 2 MiB for all of them on Linux, and to 1 MiB for all of them on macOS. The default is about 1,000
 * google3 packages.
 */
val fullQueryMaxExpressionLength = IntExperiment("query.sync.full.query.max.expression.length", 100_000)

/**
 * Input parameters to a project refresh, and logic to determine what sort of refresh is required.
 *
 * [mtimeReader] is stateful and not thread-safe: it caches the mtimes that it reads for the whole sync.
 */
class RefreshParameters(
  @JvmField val lastQuery: PostQuerySyncData,
  @JvmField val projectDefinition: ProjectDefinition,
  @JvmField val projectStructureData: ProjectStructureData,
  /** The packages to refresh, or null for every package in the project structure. */
  @JvmField val requestedPackages: Set<Path>?,
  /** Reads the mtimes of subincluded files for this refresh. */
  @JvmField val mtimeReader: CachingFileMtimeReader,
  /** Whether the query is passed in a file (`--query_file`), so that its length doesn't matter: see [fullQueryMaxExpressionLength]. */
  @JvmField val canPassQueryInFile: Boolean,
) {

  /**
   * Returns the packages to query and to drop. A requested package is queried if its BUILD file changed, or if the files that it loads have
   * changed since it was last queried, which this checks by reading their mtimes with [mtimeReader].
   */
  fun calculateAffectedPackages(context: Context<*>): AffectedPackages {
    val projectStamps =
      projectStructureData.roots.asSequence().flatMap { it.buildPackages.values }.associate { pkg -> pkg.path to pkg.stamp }

    val lastQueryPackages = lastQuery.querySummary().buildPackages.associateBy { it.packageLabel.getBuildPackagePath() }
    var checked = 0
    var changed = 0
    val startNanos = System.nanoTime()
    val affected =
      calculatePackageStampAffectedPackages(
        latestProjectDataPackageStamp = projectStamps,
        // A view of lastQueryPackages, not a copy.
        latestBuildGraphDataPackageStamp = Maps.transformValues(lastQueryPackages) { it.stamp },
        packagesToUpdate = requestedPackages ?: projectStamps.keys,
        projectScope = { projectDefinition.isIncluded(it) },
        haveSubincludesChanged = { path ->
          // Only called for a package whose stamp is unchanged, so it's in lastQueryPackages.
          val pkg = lastQueryPackages.getValue(path)
          checked++
          (mtimeReader.subincludeStampOf(pkg) != pkg.subincludeStamp).also { if (it) changed++ }
        },
      )
    if (checked > 0) {
      context.output(
        PrintOutput.log(
          "Checked the loaded files of %d packages in %d ms (%d files read): %d changed",
          checked,
          (System.nanoTime() - startNanos) / 1_000_000,
          mtimeReader.filesRead,
          changed,
        )
      )
    }
    return affected
  }

  /**
   * Returns whether a refresh with [affected] queries the whole project, i.e. the project's directories rather than a list of packages:
   * - every package is requested, and every package of the project structure needs a query, e.g. with no query data to reuse or after every
   *   package was marked stale;
   * - or the packages that need a query are at least [fullQueryMinPackages], and at least [fullQueryPercent] percent of the project's.
   *   Listing that many costs about as much as querying the whole project, whose expression stays short, and which refreshes every package.
   * - or the query can't be passed in a file, and listing them would make the query expression longer than [fullQueryMaxExpressionLength].
   *   Such a query is on the command line, whose length is limited.
   */
  fun queriesWholeProject(affected: AffectedPackages): Boolean {
    if (requestedPackages == null && projectStructureData.roots.all { affected.modifiedPackages.containsAll(it.buildPackages.keys) }) {
      return true
    }
    val packagesToQuery = affected.modifiedPackages.size
    return packagesToQuery > 0 &&
      (packagesToQuery >= maxOf(fullQueryMinPackages.value.toLong(), (fullQueryPercent.value.toLong() * projectPackageCount + 99) / 100) ||
        (!canPassQueryInFile && expressionLengthOf(affected.modifiedPackages) > fullQueryMaxExpressionLength.value))
  }

  /** The number of packages in the project structure. */
  val projectPackageCount: Int
    get() = projectStructureData.roots.sumOf { it.buildPackages.size }

  /** Returns about how long the expression of a query that lists [packages] is: `//<path>:* + ` for each package. */
  private fun expressionLengthOf(packages: Collection<Path>): Long = packages.sumOf { it.toString().length + 7L }
}
