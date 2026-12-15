/*
 * Copyright (C) 2013 The Android Open Source Project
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
package com.android.tools.idea.model;

import static com.android.tools.idea.model.AndroidManifestIndexQueryUtils.queryMinSdkAndTargetSdkFromManifestIndex;
import static com.android.tools.idea.util.DumbServiceUtilKt.uiSafeRunReadActionInSmartMode;

import com.android.sdklib.AndroidVersion;
import com.android.tools.idea.projectsystem.ProjectSystemUtil;
import com.android.tools.module.AndroidModuleInfo;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.serviceContainer.AlreadyDisposedException;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.android.facet.AndroidFacet;
import org.jetbrains.android.facet.AndroidFacetScopedService;
import com.android.tools.sdk.AndroidPlatform;
import org.jetbrains.android.sdk.AndroidPlatforms;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

/**
 * Studio specific implementation of {@link AndroidModuleInfo} This is derived by querying the gradle model, or the
 * manifest file if the model doesn't exist (not constructed, or not a Gradle project).
 * <p>
 * Note that in some cases you may need to obtain information from the merged manifest file. In such a case,
 * either obtain it from {@link StudioAndroidModuleInfo} if the information is also available in the gradle model
 * (e.g. minSdk, targetSdk, packageName, etc), or use {@link MergedManifestManager#getSnapshot(Module)}.
 */
public class StudioAndroidModuleInfo extends AndroidFacetScopedService implements AndroidModuleInfo {
  @VisibleForTesting
  static final Key<AndroidModuleInfo> KEY = Key.create(AndroidModuleInfo.class.getName());

  private static boolean isFacetOrInfoDisposed(@NotNull AndroidFacet facet, @Nullable AndroidModuleInfo androidModuleInfo) {
    if (facet.isDisposed() || Disposer.isDisposed(facet)) {
      return true;
    }
    return androidModuleInfo instanceof StudioAndroidModuleInfo info && (info.isDisposed() || Disposer.isDisposed(info));
  }

  /**
   * Returns the {@link AndroidModuleInfo} for {@code facet}, creating and caching it on first access.
   * <p>
   * Creation synchronizes on {@code facet} to serialize instantiation and {@link Disposer} registration.
   *
   * @throws AlreadyDisposedException if {@code facet} is already disposed or disposing
   */
  @NotNull
  public static AndroidModuleInfo getInstance(@NotNull AndroidFacet facet) {
    if (facet.isDisposed() || Disposer.isDisposed(facet)) {
      throw new AlreadyDisposedException("AndroidFacet is already disposed: " + facet);
    }
    AndroidModuleInfo androidModuleInfo = facet.getUserData(KEY);
    if (androidModuleInfo != null) {
      if (isFacetOrInfoDisposed(facet, androidModuleInfo)) {
        throw new AlreadyDisposedException("AndroidFacet is already disposed: " + facet);
      }
      return androidModuleInfo;
    }
    synchronized (facet) {
      if (facet.isDisposed() || Disposer.isDisposed(facet)) {
        throw new AlreadyDisposedException("AndroidFacet is already disposed: " + facet);
      }
      androidModuleInfo = facet.getUserData(KEY);
      if (androidModuleInfo != null) {
        if (isFacetOrInfoDisposed(facet, androidModuleInfo)) {
          throw new AlreadyDisposedException("AndroidFacet is already disposed: " + facet);
        }
        return androidModuleInfo;
      }
      StudioAndroidModuleInfo created;
      try {
        created = new StudioAndroidModuleInfo(facet);
      }
      catch (IncorrectOperationException e) {
        if (facet.isDisposed() || Disposer.isDisposed(facet)) {
          throw new AlreadyDisposedException("AndroidFacet is already disposed: " + facet);
        }
        throw e;
      }
      if (isFacetOrInfoDisposed(facet, created)) {
        throw new AlreadyDisposedException("AndroidFacet is already disposed: " + facet);
      }
      facet.putUserData(KEY, created);
      if (isFacetOrInfoDisposed(facet, created)) {
        facet.replace(KEY, created, null);
        throw new AlreadyDisposedException("AndroidFacet is already disposed: " + facet);
      }
      return created;
    }
  }

  @Nullable
  public static AndroidModuleInfo getInstance(@NotNull Module module) {
    AndroidFacet facet = AndroidFacet.getInstance(module);
    return facet != null ? getInstance(facet) : null;
  }

  @Nullable
  static AndroidModuleInfo getInstanceIfCreated(@NotNull AndroidFacet facet) {
    if (facet.isDisposed() || Disposer.isDisposed(facet)) {
      return null;
    }
    AndroidModuleInfo androidModuleInfo = facet.getUserData(KEY);
    if (androidModuleInfo == null || isFacetOrInfoDisposed(facet, androidModuleInfo)) {
      return null;
    }
    return androidModuleInfo;
  }

  @TestOnly
  public static void setInstanceForTest(@NotNull AndroidFacet facet, @Nullable AndroidModuleInfo androidModuleInfo) {
    facet.putUserData(KEY, androidModuleInfo);
  }

  private StudioAndroidModuleInfo(@NotNull AndroidFacet facet) {
    super(facet);
  }

  /**
   * Obtains the applicationId name for the current variant, or if not initialized, from the primary manifest.
   * This method will return the applicationId from gradle, even if the manifest merger fails.
   */
  @Override
  @Nullable
  public String getPackageName() {
    AndroidFacet facet = getFacet();
    AndroidModel androidModel = AndroidModel.get(facet);
    if (androidModel != null) {
      String applicationId = androidModel.getApplicationId();
      if (!AndroidModel.UNINITIALIZED_APPLICATION_ID.equals(applicationId)) {
        return applicationId;
      }
    }

    // Read from the manifest: Not overridden in the configuration
    return ProjectSystemUtil.getModuleSystem(facet).getPackageName();
  }

  /**
   * Returns the minSdkVersion that we pass to the runtime. This is normally the same as
   * {@link #getMinSdkVersion()}, but with preview platforms the minSdkVersion, targetSdkVersion
   * and compileSdkVersion are all coerced to the same preview platform value. This method
   * should be used by launch code for example or packaging code.
   */
  @Override
  @NotNull
  public ListenableFuture<AndroidVersion> getRuntimeMinSdkVersion() {
    AndroidFacet facet = getFacet();
    AndroidModel androidModel = AndroidModel.get(facet);
    if (androidModel != null) {
      return Futures.immediateFuture(androidModel.getRuntimeMinSdkVersion());
    }

    Project project = facet.getModule().getProject();
    return Futures.submit(() -> ReadAction.nonBlocking(() -> queryMinSdkAndTargetSdkFromManifestIndex(facet).getMinSdk())
      .inSmartMode(project).executeSynchronously(), AppExecutorUtil.getAppExecutorService());
  }

  private record SdkLookupState(@NotNull AndroidFacet facet, @NotNull Project project, @Nullable AndroidVersion modelVersion) {}

  @Nullable
  private SdkLookupState readSdkLookupState(boolean targetSdk) {
    AndroidFacet facet = getFacetIfNotDisposed();
    if (facet == null) {
      return null;
    }
    Module module = facet.getModule();
    if (module.isDisposed()) {
      return null;
    }
    Project project = module.getProject();
    if (project.isDisposed()) {
      return null;
    }
    try {
      AndroidModel androidModel = AndroidModel.get(facet);
      AndroidVersion modelVersion = null;
      if (androidModel != null) {
        modelVersion = targetSdk ? androidModel.getTargetSdkVersion() : androidModel.getMinSdkVersion();
      }
      return new SdkLookupState(facet, project, modelVersion);
    }
    catch (AlreadyDisposedException e) {
      return null;
    }
    catch (ProcessCanceledException e) {
      if (getFacetIfNotDisposed() == null ||
          facet.isDisposed() ||
          Disposer.isDisposed(facet) ||
          module.isDisposed() ||
          project.isDisposed()) {
        return null;
      }
      throw e;
    }
  }

  private boolean isAnyDisposed(@NotNull SdkLookupState state) {
    AndroidFacet facet = getFacetIfNotDisposed();
    return facet == null ||
           state.facet().isDisposed() ||
           Disposer.isDisposed(state.facet()) ||
           facet.getModule().isDisposed() ||
           state.project().isDisposed();
  }

  @Override
  @NotNull
  public AndroidVersion getMinSdkVersion() {
    SdkLookupState state = readSdkLookupState(false);
    if (state == null) {
      return AndroidVersion.DEFAULT;
    }
    if (state.modelVersion() != null) {
      return state.modelVersion();
    }
    if (state.project().isDisposed()) {
      return AndroidVersion.DEFAULT;
    }

    try {
      return uiSafeRunReadActionInSmartMode(state.project(), () -> {
        AndroidFacet facet = getFacetIfNotDisposed();
        if (facet == null || facet.getModule().isDisposed() || state.project().isDisposed()) {
          return AndroidVersion.DEFAULT;
        }
        return queryMinSdkAndTargetSdkFromManifestIndex(facet).getMinSdk();
      });
    }
    catch (AlreadyDisposedException e) {
      return AndroidVersion.DEFAULT;
    }
    catch (ProcessCanceledException e) {
      if (isAnyDisposed(state)) {
        return AndroidVersion.DEFAULT;
      }
      throw e;
    }
    catch (IndexNotReadyException e) {
      // TODO(147116755): runReadActionInSmartMode doesn't work if we already have read access.
      //  We need to refactor the callers of this to require a *smart*
      //  read action, at which point we can remove this try-catch.
      AndroidManifestIndexQueryUtils.logManifestIndexQueryError(e);
    }

    return AndroidVersion.DEFAULT;
  }

  @Override
  @NotNull
  public AndroidVersion getTargetSdkVersion() {
    SdkLookupState state = readSdkLookupState(true);
    if (state == null) {
      return AndroidVersion.DEFAULT;
    }
    if (state.modelVersion() != null) {
      return state.modelVersion();
    }
    if (state.project().isDisposed()) {
      return AndroidVersion.DEFAULT;
    }

    try {
      return uiSafeRunReadActionInSmartMode(state.project(), () -> {
        AndroidFacet facet = getFacetIfNotDisposed();
        if (facet == null || facet.getModule().isDisposed() || state.project().isDisposed()) {
          return AndroidVersion.DEFAULT;
        }
        return queryMinSdkAndTargetSdkFromManifestIndex(facet).getTargetSdk();
      });
    }
    catch (AlreadyDisposedException e) {
      return AndroidVersion.DEFAULT;
    }
    catch (ProcessCanceledException e) {
      if (isAnyDisposed(state)) {
        return AndroidVersion.DEFAULT;
      }
      throw e;
    }
    catch (IndexNotReadyException e) {
      // TODO(147116755): runReadActionInSmartMode doesn't work if we already have read access.
      //  We need to refactor the callers of this to require a *smart*
      //  read action, at which point we can remove this try-catch.
      AndroidManifestIndexQueryUtils.logManifestIndexQueryError(e);
    }

    return AndroidVersion.DEFAULT;
  }

  @Override
  @Nullable
  public AndroidVersion getBuildSdkVersion() {
    // TODO: Get this from the model! For now, we take advantage of the fact that
    // the model should have synced the right type of Android SDK to the IntelliJ facet.
    AndroidPlatform platform = AndroidPlatforms.getInstance(getModule());
    if (platform != null) {
      return platform.getApiVersion();
    }

    return null;
  }

  @Override
  protected void onServiceDisposal(@NotNull AndroidFacet facet) {
    facet.replace(KEY, this, null);
  }
}
