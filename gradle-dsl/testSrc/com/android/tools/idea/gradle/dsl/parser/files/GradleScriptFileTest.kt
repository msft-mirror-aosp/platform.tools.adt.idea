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
package com.android.tools.idea.gradle.dsl.parser.files

import com.android.tools.idea.gradle.dsl.model.GradleBuildModelImpl
import com.android.tools.idea.gradle.dsl.model.GradleFileModelTestCase
import com.android.tools.idea.gradle.dsl.parser.apply.ApplyDslElement
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GradleScriptFileTest : GradleFileModelTestCase() {
  @Test
  fun testTransitivelyAppliesWithCycle() {
    fun applyScript(name: String) =
      if (isKotlinScript) "apply(from = \"$name$myTestDataExtension\")" else "apply from: '$name$myTestDataExtension'"
    writeToSettingsFile(subModuleSettingsText)
    writeToBuildFile(applyScript("a"))
    writeToSubModuleBuildFile("")
    runWriteAction<Unit, Exception> {
      saveFileUnderWrite(myProjectBasePath.createChildData(this, "a$myTestDataExtension"), applyScript("b"))
      myProjectBasePath.createChildData(this, "b$myTestDataExtension")
    }
    val model = projectBuildModel
    val root = (model.projectBuildModel!! as GradleBuildModelImpl).dslFile as GradleScriptFile
    val sub = (model.getModuleBuildModel(mySubModule)!! as GradleBuildModelImpl).dslFile as GradleScriptFile
    val a = root.applyDslElement.single()
    val b = a.applyDslElement.single()

    assertThat(root.transitivelyApplies(root)).isTrue()
    assertThat(root.transitivelyApplies(a)).isTrue()
    assertThat(root.transitivelyApplies(b)).isTrue()
    assertThat(b.transitivelyApplies(a)).isFalse()

    // Add the back edge after parsing so the traversal sees a real object cycle.
    ApplyDslElement(b, b).appliedDslFiles.add(a)
    assertThat(b.transitivelyApplies(a)).isTrue()
    assertThat(root.transitivelyApplies(sub)).isFalse()
    assertThat(b.transitivelyApplies(root)).isFalse()
  }
}
