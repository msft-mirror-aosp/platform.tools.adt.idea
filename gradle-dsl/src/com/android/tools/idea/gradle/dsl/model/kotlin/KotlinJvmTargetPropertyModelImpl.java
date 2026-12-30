/*
 * Copyright (C) 2024 The Android Open Source Project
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
package com.android.tools.idea.gradle.dsl.model.kotlin;

import com.android.tools.idea.gradle.dsl.api.ext.RawText;
import com.android.tools.idea.gradle.dsl.model.ext.GradlePropertyModelImpl;
import com.android.tools.idea.gradle.dsl.model.java.LanguageLevelPropertyModelImpl;
import com.intellij.pom.java.LanguageLevel;
import org.jetbrains.annotations.NotNull;

public class KotlinJvmTargetPropertyModelImpl extends LanguageLevelPropertyModelImpl {

  public KotlinJvmTargetPropertyModelImpl(@NotNull GradlePropertyModelImpl realModel) {
    super(realModel);
  }

  @Override
  public void setLanguageLevel(@NotNull LanguageLevel languageLevel) {
    String underscoreVersion = languageLevel.name().substring("JDK_".length());
    setValue(new RawText(
      "org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_" + underscoreVersion,
      "org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_" + underscoreVersion
    ));
  }
}
