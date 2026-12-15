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
package com.android.tools.idea.gradle.project.upgrade

import com.android.ide.common.repository.AgpVersion
import com.android.tools.idea.gradle.project.upgrade.AgpUpgradeComponentNecessity.IRRELEVANT_FUTURE
import com.android.tools.idea.gradle.project.upgrade.AgpUpgradeComponentNecessity.IRRELEVANT_PAST
import com.android.tools.idea.gradle.project.upgrade.AgpUpgradeComponentNecessity.MANDATORY_CODEPENDENT
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.RunsInEdt
import org.junit.Assert.assertEquals
import org.junit.Test

@RunsInEdt
class ExcludeLibraryComponentsFromConstraintsRefactoringProcessorTest : UpgradeGradleFileModelTestCase() {
  override val projectRule = AndroidProjectRule.onDisk()
  private val useConstraintsKey = "android.dependency.useConstraints"
  private val excludeLibrariesKey = "android.dependency.excludeLibraryComponentsFromConstraints"

  @Test
  fun `Read More Url is correct`() {
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        projectRule.project,
        AgpVersion.parse("9.0.0"),
        AgpVersion.parse("10.0.0"),
      )
    assertEquals(
      "https://developer.android.com/r/tools/upgrade-assistant/exclude-library-constraints-default",
      processor.getReadMoreUrl(),
    )
  }

  @Test
  fun testNecessities() {
    val expectedNecessitiesMap =
      mapOf(
        ("8.0.0" to "9.0.0") to IRRELEVANT_FUTURE,
        ("9.0.0" to "9.6.0") to IRRELEVANT_FUTURE,
        ("9.0.0" to "10.0.0-alpha01") to MANDATORY_CODEPENDENT,
        ("9.6.0-alpha08" to "10.0.0") to MANDATORY_CODEPENDENT,
        ("8.0.0" to "10.0.0-alpha01") to MANDATORY_CODEPENDENT,
        ("10.0.0-alpha01" to "10.0.0-alpha02") to IRRELEVANT_PAST,
        ("10.0.0" to "10.1.0") to IRRELEVANT_PAST,
      )
    expectedNecessitiesMap.forEach { (t, u) ->
      val processor =
        ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
          projectRule.project,
          AgpVersion.parse(t.first),
          AgpVersion.parse(t.second),
        )
      assertThat(processor.necessity()).named("${t.first} to ${t.second}").isEqualTo(u)
      assertThat(processor.isEnabled).named("isEnabled for ${t.first} to ${t.second}").isEqualTo(u == MANDATORY_CODEPENDENT)
    }
  }

  @Test
  fun `Property added as false when useConstraints is true and excludeLibraryComponentsFromConstraints is unset`() {
    val project = projectRule.project
    projectRule.fixture.addFileToProject("gradle.properties", "$useConstraintsKey=true\n")
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("9.0.0"),
        AgpVersion.parse("10.0.0-alpha01"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isFalse()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).contains("$useConstraintsKey=true")
    assertThat(text).contains("$excludeLibrariesKey=false")
  }

  @Test
  fun `Property added when useConstraints is case-insensitive true with whitespace`() {
    val project = projectRule.project
    projectRule.fixture.addFileToProject("gradle.properties", "$useConstraintsKey = TRUE \n")
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("9.0.0"),
        AgpVersion.parse("10.0.0"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isFalse()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).contains("$excludeLibrariesKey=false")
  }

  @Test
  fun `No-op when useConstraints is true and excludeLibraryComponentsFromConstraints is already true`() {
    val project = projectRule.project
    projectRule.fixture.addFileToProject("gradle.properties", "$useConstraintsKey=true\n$excludeLibrariesKey=true\n")
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("9.0.0"),
        AgpVersion.parse("10.0.0"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).contains("$excludeLibrariesKey=true")
    assertThat(text).doesNotContain("$excludeLibrariesKey=false")
  }

  @Test
  fun `No-op when useConstraints is true and excludeLibraryComponentsFromConstraints is already false`() {
    val project = projectRule.project
    val initialContent = "$useConstraintsKey=true\n$excludeLibrariesKey=false\n"
    projectRule.fixture.addFileToProject("gradle.properties", initialContent)
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("9.0.0"),
        AgpVersion.parse("10.0.0"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).isEqualTo(initialContent)
  }

  @Test
  fun `No-op when useConstraints is false`() {
    val project = projectRule.project
    val initialContent = "$useConstraintsKey=false\n"
    projectRule.fixture.addFileToProject("gradle.properties", initialContent)
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("9.0.0"),
        AgpVersion.parse("10.0.0"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).isEqualTo(initialContent)
  }

  @Test
  fun `No-op when useConstraints is unset in existing gradle properties`() {
    val project = projectRule.project
    val initialContent = "android.useAndroidX=true\n"
    projectRule.fixture.addFileToProject("gradle.properties", initialContent)
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("9.0.0"),
        AgpVersion.parse("10.0.0"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).isEqualTo(initialContent)
  }

  @Test
  fun `No-op and gradle properties not created when file does not exist`() {
    val project = projectRule.project
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("9.0.0"),
        AgpVersion.parse("10.0.0"),
      )
    assertThat(project.findGradleProperties()).isNull()
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    assertThat(project.findGradleProperties()).isNull()
  }

  @Test
  fun `Property file created with false when upgrading from pre-9_0_0-alpha02 and gradle properties absent`() {
    val project = projectRule.project
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("8.0.0"),
        AgpVersion.parse("10.0.0-alpha01"),
      )
    assertThat(project.findGradleProperties()).isNull()
    assertThat(processor.isAlwaysNoOpForProject).isFalse()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).contains("$excludeLibrariesKey=false")
  }

  @Test
  fun `Property file created when upgrading from 9_0_0-alpha01 with unset useConstraints`() {
    val project = projectRule.project
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("9.0.0-alpha01"),
        AgpVersion.parse("10.0.0-alpha01"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isFalse()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).contains("$excludeLibrariesKey=false")
  }

  @Test
  fun `No-op when upgrading from 9_0_0-alpha02 with absent gradle properties`() {
    val project = projectRule.project
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("9.0.0-alpha02"),
        AgpVersion.parse("10.0.0-alpha01"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    assertThat(project.findGradleProperties()).isNull()
  }

  @Test
  fun `Property added as false when upgrading from pre-9_0_0-alpha02 and useConstraints is unset`() {
    val project = projectRule.project
    projectRule.fixture.addFileToProject("gradle.properties", "android.useAndroidX=true\n")
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("8.0.0"),
        AgpVersion.parse("10.0.0-alpha01"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isFalse()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).contains("android.useAndroidX=true")
    assertThat(text).contains("$excludeLibrariesKey=false")
  }

  @Test
  fun `No-op when upgrading from pre-9_0_0-alpha02 and useConstraints is explicitly false`() {
    val project = projectRule.project
    val initialContent = "$useConstraintsKey=false\n"
    projectRule.fixture.addFileToProject("gradle.properties", initialContent)
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("8.0.0"),
        AgpVersion.parse("10.0.0-alpha01"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).isEqualTo(initialContent)
  }

  @Test
  fun `No-op when upgrading from pre-9_0_0-alpha02 and useConstraints is empty`() {
    val project = projectRule.project
    val initialContent = "$useConstraintsKey=\n"
    projectRule.fixture.addFileToProject("gradle.properties", initialContent)
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("8.0.0"),
        AgpVersion.parse("10.0.0-alpha01"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).isEqualTo(initialContent)
  }

  @Test
  fun `No-op when upgrading from pre-9_0_0-alpha02 and excludeLibraryComponentsFromConstraints is already true`() {
    val project = projectRule.project
    val initialContent = "$excludeLibrariesKey=true\n"
    projectRule.fixture.addFileToProject("gradle.properties", initialContent)
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("8.0.0"),
        AgpVersion.parse("10.0.0-alpha01"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).isEqualTo(initialContent)
  }

  @Test
  fun `No-op when upgrading from pre-9_0_0-alpha02 and excludeLibraryComponentsFromConstraints is already false`() {
    val project = projectRule.project
    val initialContent = "$excludeLibrariesKey=false\n"
    projectRule.fixture.addFileToProject("gradle.properties", initialContent)
    val processor =
      ExcludeLibraryComponentsFromConstraintsRefactoringProcessor(
        project,
        AgpVersion.parse("8.0.0"),
        AgpVersion.parse("10.0.0-alpha01"),
      )
    assertThat(processor.isAlwaysNoOpForProject).isTrue()
    processor.run()
    val text = VfsUtilCore.loadText(project.findGradleProperties()!!.also { it.refresh(false, false) })
    assertThat(text).isEqualTo(initialContent)
  }

  private fun Project.findGradleProperties(): VirtualFile? = guessProjectDir()?.findChild("gradle.properties")
}
