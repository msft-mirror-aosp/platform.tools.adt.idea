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
package org.jetbrains.android.actions;

import com.android.resources.ResourceFolderType;
import com.android.sdklib.AndroidVersion;
import com.android.tools.module.AndroidModuleInfo;
import com.intellij.openapi.application.WriteAction;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import java.util.concurrent.atomic.AtomicInteger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.mockito.Mockito;

/** Shared package-private test helpers for create-resource dialog integration tests. */
final class CreateResourceDialogTestUtils {
  static final String[] BCP_47_TARGET_FOLDERS = {
    "values-b+zh+Hant+HK",
    "values-b+zh+Hans+SG",
    "values-b+zh+Hant",
    "values-b+zh+Hans",
    "values-b+yue+Hant+HK",
    "values-yue-rHK",
    "values-cmn-rCN",
    "values-nan-rTW",
    "values-b+zh+Hant+HK-night",
  };

  private CreateResourceDialogTestUtils() {}

  @NotNull
  static AndroidModuleInfo countingModuleInfoWithMinSdk(
      @Nullable AndroidVersion minSdkVersion, @NotNull AtomicInteger lookupCount) {
    AndroidModuleInfo info = Mockito.mock(AndroidModuleInfo.class);
    Mockito.when(info.getMinSdkVersion()).thenAnswer(invocation -> {
      lookupCount.incrementAndGet();
      return minSdkVersion;
    });
    return info;
  }

  @NotNull
  static ElementCreatingValidator createSubdirectoryValidator(
      @NotNull PsiDirectory resourceDirectory,
      @Nullable String fixedSubdirName,
      boolean validateFolderName) {
    return new ElementCreatingValidator() {
      private PsiElement[] myCreated = PsiElement.EMPTY_ARRAY;

      @Override
      public PsiElement[] getCreatedElements() {
        return myCreated;
      }

      @Override
      public boolean checkInput(String inputString) {
        if (validateFolderName) {
          return ResourceFolderType.getFolderType(inputString) != null;
        }
        return inputString != null && !inputString.isEmpty();
      }

      @Override
      public boolean canClose(String inputString) {
        String subdirName = fixedSubdirName != null ? fixedSubdirName : inputString;
        PsiDirectory sub = WriteAction.computeAndWait(() -> {
          PsiDirectory existing = resourceDirectory.findSubdirectory(subdirName);
          return existing != null ? existing : resourceDirectory.createSubdirectory(subdirName);
        });
        myCreated = new PsiElement[] {sub};
        return true;
      }
    };
  }
}
