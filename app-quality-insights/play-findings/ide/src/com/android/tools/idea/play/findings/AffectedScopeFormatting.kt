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
package com.android.tools.idea.play.findings

import com.android.tools.idea.findings.model.AffectedScope

/** Maximum number of affected releases shown before truncating with a "Show all" toggle. */
private const val MAX_INLINE_AFFECTED_RELEASES = 3

/** Maximum number of standalone artifact version codes shown before truncating with a "Show all" toggle. */
private const val MAX_INLINE_AFFECTED_VERSION_CODES = 5

/** A compact pill displayed in the details panel for an affected release or standalone artifact version code. */
internal data class AffectedScopeChip(
  val primaryText: String,
  val secondaryText: String? = null,
  val tooltip: String,
)

/** A labeled row of affected-scope pills (releases or standalone version codes) with its collapsed item limit. */
internal data class AffectedScopeGroup(
  val label: String,
  val items: List<AffectedScopeChip>,
  val maxCollapsedItems: Int,
) {
  val isCollapsible: Boolean
    get() = items.size > maxCollapsedItems

  val expandLabel: String
    get() = "Show all (${items.size})"
}

/**
 * Returns compact pills for the releases in this list with their version codes, sorted newest first (highest numeric version code
 * descending, releases without version codes last, ties broken by release name descending).
 *
 * Each release is listed with its own version codes. Release names are not unique: releases in different tracks can have the same name, and
 * a location does not say which track its release is in. Releases with the same name but different version codes are therefore listed
 * separately, and only releases with the same name and version codes are listed once.
 */
private fun List<AffectedScope>.releaseChips(): List<AffectedScopeChip> =
  filterIsInstance<AffectedScope.Release>()
    .filter { it.releaseName.isNotBlank() }
    .map { release ->
      release.releaseName.trim() to
        release.versionCodes.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sortedByDescending(String::versionCodeSortKey)
    }
    .distinct()
    .sortedWith(
      compareByDescending<Pair<String, List<String>>> { (_, versionCodes) ->
          versionCodes.firstOrNull()?.versionCodeSortKey() ?: Long.MIN_VALUE
        }
        .thenByDescending { (releaseName, _) -> releaseName }
    )
    .map { (releaseName, versionCodes) ->
      val tooltip =
        when (versionCodes.size) {
          0 -> releaseName
          1 -> "$releaseName (version code ${versionCodes.single()})"
          else -> "$releaseName (version codes ${versionCodes.joinToString(", ")})"
        }
      AffectedScopeChip(
        primaryText = releaseName,
        secondaryText = versionCodes.takeIf { it.isNotEmpty() }?.joinToString(", "),
        tooltip = tooltip,
      )
    }

/** Returns the version codes of the artifacts in this list that are not part of a release, sorted numerically descending. */
private fun List<AffectedScope>.artifactVersionCodes(): List<String> =
  filterIsInstance<AffectedScope.Artifact>()
    .map { it.versionCode.trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .sortedByDescending(String::versionCodeSortKey)

private fun String.versionCodeSortKey(): Long = toLongOrNull() ?: Long.MIN_VALUE

/**
 * Groups [affectedScopes] into labeled pill rows for the details panel: releases with their version codes first, followed by any standalone
 * artifact version codes. Returns an empty list if there are neither.
 */
internal fun formatAffectedScopeGroups(affectedScopes: List<AffectedScope>): List<AffectedScopeGroup> = buildList {
  val releases = affectedScopes.releaseChips()
  if (releases.isNotEmpty()) {
    add(
      AffectedScopeGroup(
        label = if (releases.size == 1) "Release affected:" else "Releases affected:",
        items = releases,
        maxCollapsedItems = MAX_INLINE_AFFECTED_RELEASES,
      )
    )
  }
  val versionCodes = affectedScopes.artifactVersionCodes()
  if (versionCodes.isNotEmpty()) {
    add(
      AffectedScopeGroup(
        label = if (versionCodes.size == 1) "Version affected:" else "Versions affected:",
        items = versionCodes.map { AffectedScopeChip(primaryText = it, tooltip = "Version code $it") },
        maxCollapsedItems = MAX_INLINE_AFFECTED_VERSION_CODES,
      )
    )
  }
}
