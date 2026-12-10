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
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AffectedScopeFormattingTest {
  @Test
  fun testFormatAffectedScopeGroups_releasesAndArtifacts() {
    fun release(name: String, vararg versionCodes: String) = AffectedScope.Release(name, versionCodes.toList())
    fun artifact(versionCode: String) = AffectedScope.Artifact(versionCode)

    assertThat(formatAffectedScopeGroups(emptyList())).isEmpty()
    assertThat(formatAffectedScopeGroups(listOf(release("   "), artifact("   ")))).isEmpty()

    assertThat(formatAffectedScopeGroups(listOf(release(" 1.0.0 "))))
      .containsExactly(
        AffectedScopeGroup(
          label = "Release affected:",
          items = listOf(AffectedScopeChip(primaryText = "1.0.0", secondaryText = null, tooltip = "1.0.0")),
          maxCollapsedItems = 3,
        )
      )
    assertThat(formatAffectedScopeGroups(listOf(release("1.2.0", " 101 "))))
      .containsExactly(
        AffectedScopeGroup(
          label = "Release affected:",
          items = listOf(AffectedScopeChip(primaryText = "1.2.0", secondaryText = "101", tooltip = "1.2.0 (version code 101)")),
          maxCollapsedItems = 3,
        )
      )
    assertThat(formatAffectedScopeGroups(listOf(release("1.2.0", "102", "101", "102"))))
      .containsExactly(
        AffectedScopeGroup(
          label = "Release affected:",
          items = listOf(AffectedScopeChip(primaryText = "1.2.0", secondaryText = "102, 101", tooltip = "1.2.0 (version codes 102, 101)")),
          maxCollapsedItems = 3,
        )
      )
    assertThat(formatAffectedScopeGroups(listOf(artifact(" 101 "))))
      .containsExactly(
        AffectedScopeGroup(
          label = "Version affected:",
          items = listOf(AffectedScopeChip(primaryText = "101", tooltip = "Version code 101")),
          maxCollapsedItems = 5,
        )
      )
    assertThat(formatAffectedScopeGroups(listOf(artifact("102"), artifact("101"), artifact("102"))))
      .containsExactly(
        AffectedScopeGroup(
          label = "Versions affected:",
          items =
            listOf(
              AffectedScopeChip(primaryText = "102", tooltip = "Version code 102"),
              AffectedScopeChip(primaryText = "101", tooltip = "Version code 101"),
            ),
          maxCollapsedItems = 5,
        )
      )
    // Identical releases are listed once; releases with the same name but different version codes are listed separately (newest first).
    assertThat(formatAffectedScopeGroups(listOf(release("1.0", "101"), release(" 1.0 ", "102", "101"), release("1.0", "101"))))
      .containsExactly(
        AffectedScopeGroup(
          label = "Releases affected:",
          items =
            listOf(
              AffectedScopeChip(primaryText = "1.0", secondaryText = "102, 101", tooltip = "1.0 (version codes 102, 101)"),
              AffectedScopeChip(primaryText = "1.0", secondaryText = "101", tooltip = "1.0 (version code 101)"),
            ),
          maxCollapsedItems = 3,
        )
      )
    // Standalone version codes are placed in a second group after releases.
    assertThat(formatAffectedScopeGroups(listOf(release("1.0", "101"), artifact("201"))))
      .containsExactly(
        AffectedScopeGroup(
          label = "Release affected:",
          items = listOf(AffectedScopeChip(primaryText = "1.0", secondaryText = "101", tooltip = "1.0 (version code 101)")),
          maxCollapsedItems = 3,
        ),
        AffectedScopeGroup(
          label = "Version affected:",
          items = listOf(AffectedScopeChip(primaryText = "201", tooltip = "Version code 201")),
          maxCollapsedItems = 5,
        ),
      )
      .inOrder()
  }

  @Test
  fun testFormatAffectedScopeGroups_sortsNewestFirst() {
    val scopes =
      listOf(
        AffectedScope.Release("1.0", listOf("20")),
        AffectedScope.Release("alpha"),
        AffectedScope.Release("2.0", listOf("95", "105")),
        AffectedScope.Release("1.5", listOf("101")),
        AffectedScope.Release("beta"),
        AffectedScope.Release("1.6", listOf("101")),
        AffectedScope.Artifact("20"),
        AffectedScope.Artifact("101"),
      )

    val (releasesGroup, artifactsGroup) = formatAffectedScopeGroups(scopes)
    assertThat(releasesGroup.items.map { it.tooltip })
      .containsExactly(
        "2.0 (version codes 105, 95)",
        "1.6 (version code 101)",
        "1.5 (version code 101)",
        "1.0 (version code 20)",
        "beta",
        "alpha",
      )
      .inOrder()
    assertThat(artifactsGroup.items.map { it.primaryText }).containsExactly("101", "20").inOrder()
  }

  @Test
  fun testFormatAffectedScopeGroups_collapsingLimits() {
    fun releases(count: Int) = (count downTo 1).map { AffectedScope.Release("1.$it", listOf("10$it")) }

    val threeReleases = formatAffectedScopeGroups(releases(3)).single()
    assertThat(threeReleases.isCollapsible).isFalse()

    // Duplicate releases do not trigger collapsing; releases with different version codes do.
    assertThat(formatAffectedScopeGroups(releases(3) + AffectedScope.Release("1.3", listOf("103"))).single().isCollapsible).isFalse()
    val fourReleases = formatAffectedScopeGroups(releases(3) + AffectedScope.Release("1.3", listOf("201"))).single()
    assertThat(fourReleases.isCollapsible).isTrue()
    assertThat(fourReleases.expandLabel).isEqualTo("Show all (4)")

    // Up to 5 standalone version codes fit without collapsing; 6+ collapse.
    assertThat(formatAffectedScopeGroups((105 downTo 101).map { AffectedScope.Artifact("$it") }).single().isCollapsible).isFalse()
    val sixArtifacts = formatAffectedScopeGroups((106 downTo 101).map { AffectedScope.Artifact("$it") }).single()
    assertThat(sixArtifacts.isCollapsible).isTrue()
    assertThat(sixArtifacts.expandLabel).isEqualTo("Show all (6)")
  }
}
