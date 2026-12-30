/*
 * Copyright (C) 2019 The Android Open Source Project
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

import static com.android.tools.idea.projectsystem.ProjectSystemSyncUtil.PROJECT_SYSTEM_SYNC_TOPIC;
import static com.android.tools.idea.testing.ProjectFiles.createFolderInProjectRoot;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.android.ide.common.util.PathString;
import com.android.tools.idea.projectsystem.AndroidModuleSystem;
import com.android.tools.idea.projectsystem.AndroidProjectSystem;
import com.android.tools.idea.projectsystem.ProjectSyncModificationTracker;
import com.android.tools.idea.projectsystem.ProjectSystemService;
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteActionListener;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.application.impl.TestOnlyThreading;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jetbrains.android.facet.AndroidFacet;
import org.jetbrains.android.facet.AndroidFacetConfiguration;
import org.jetbrains.annotations.NotNull;
import org.mockito.AdditionalAnswers;
import org.mockito.stubbing.Answer;

public class MergedManifestModificationTrackerTest extends HeavyPlatformTestCase {
  public void testWhenProjectSync() {
    // Load service on demand
    ProjectSyncModificationTracker projectSyncTracker = ProjectSyncModificationTracker.getInstance(myProject);
    long baseProjectSyncTrackerCount = projectSyncTracker.getModificationCount();

    MergedManifestModificationTracker mergedManifestTracker = MergedManifestModificationTracker.getInstance(myModule);
    long baseMergedManifestTrackerCount = mergedManifestTracker.getModificationCount();

    projectSync();

    assertThat(projectSyncTracker.getModificationCount()).isEqualTo(baseProjectSyncTrackerCount + 1);
    assertThat(mergedManifestTracker.getModificationCount()).isEqualTo(baseMergedManifestTrackerCount + 1);
  }

  public void testWhenManifestChanged() throws Exception {
    PathString stringPath = mock(PathString.class);
    AndroidFacetConfiguration androidFacetConfiguration = mock(AndroidFacetConfiguration.class);
    MergedManifestModificationListener modificationListener = new MergedManifestModificationListener(myProject);
    AndroidFacet androidFacet = new AndroidFacet(myModule, "App", androidFacetConfiguration);

    // Load service on demand
    MergedManifestModificationTracker mergedManifestTracker = MergedManifestModificationTracker.getInstance(myModule);
    long baseMergedManifestTrackerCount = mergedManifestTracker.getModificationCount();

    updateManifestAndWaitWithTimeout(modificationListener, stringPath, androidFacet);
    assertThat(mergedManifestTracker.getModificationCount()).isEqualTo(baseMergedManifestTrackerCount + 1);
  }

  public void testWhenManifestChangedActively() throws Exception {
    // Introduce "dependencyModule": "myModule" depends on "dependencyModule".
    Path path = createFolderInProjectRoot(myProject, "app").toNioPath();
    Module dependencyModule = createModuleAt("app", myProject, JavaModuleType.getModuleType(), path);
    ModuleRootModificationUtil.addDependency(myModule, dependencyModule);

    AndroidModuleSystem moduleSystemMock = spy(AndroidModuleSystem.class);
    AndroidModuleSystem myModuleSystemMock = spy(AndroidModuleSystem.class);

    doAnswer(AdditionalAnswers.answersWithDelay(1000, (Answer<List<Module>>)invocation -> Collections.singletonList(myModule)))
      .when(moduleSystemMock).getDirectResourceModuleDependents();
    doAnswer((Answer<List<Module>>)invocation -> Collections.emptyList())
      .when(myModuleSystemMock).getDirectResourceModuleDependents();

    AndroidProjectSystem projectSystemMock = mock(AndroidProjectSystem.class);
    when(projectSystemMock.getModuleSystem(dependencyModule)).thenReturn(moduleSystemMock);
    when(projectSystemMock.getModuleSystem(myModule)).thenReturn(myModuleSystemMock);

    ProjectSystemService projectSystemService = mock(ProjectSystemService.class);
    when(projectSystemService.getProjectSystem()).thenReturn(projectSystemMock);
    ServiceContainerUtil.replaceService(dependencyModule.getProject(),
                                        ProjectSystemService.class,
                                        projectSystemService,
                                        getTestRootDisposable()
    );

    AndroidFacetConfiguration androidFacetConfiguration = mock(AndroidFacetConfiguration.class);
    MergedManifestModificationListener modificationListener = new MergedManifestModificationListener(myProject);
    AndroidFacet androidFacet = new AndroidFacet(dependencyModule, "App", androidFacetConfiguration);
    PathString stringPath = mock(PathString.class);

    MergedManifestModificationTracker myModuleTracker = MergedManifestModificationTracker.getInstance(myModule);
    MergedManifestModificationTracker dependencyModuleTracker = MergedManifestModificationTracker.getInstance(dependencyModule);

    for (int i = 0; i < 20; i++) {
      // Since "myModule" depends on "dependencyModule", manifest file updates in "dependencyModule" will increment
      // the tracker of "myModule".
      long startingDependencyCount = dependencyModuleTracker.getModificationCount();
      long startingModuleCount = myModuleTracker.getModificationCount();
      updateManifest(modificationListener, stringPath, androidFacet);
      modificationListener.waitAllUpdatesCompletedWithTimeout(2, TimeUnit.SECONDS);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

      assertThat(dependencyModuleTracker.getModificationCount()).isEqualTo(startingDependencyCount + 1);
      assertThat(myModuleTracker.getModificationCount()).isEqualTo(startingModuleCount + 1);
    }
  }

  public void testIsPossiblyRelevantFiltersNonManifestXmlFiles() {
    MergedManifestModificationListener modificationListener = new MergedManifestModificationListener(myProject);

    VirtualFile directory = mock(VirtualFile.class);
    when(directory.isDirectory()).thenReturn(true);
    when(directory.getName()).thenReturn("res");

    VirtualFile manifestFile = mock(VirtualFile.class);
    when(manifestFile.isDirectory()).thenReturn(false);
    when(manifestFile.getName()).thenReturn("AndroidManifest.xml");

    VirtualFile stringsXml = mock(VirtualFile.class);
    when(stringsXml.isDirectory()).thenReturn(false);
    when(stringsXml.getName()).thenReturn("strings.xml");

    assertThat(modificationListener.isPossiblyRelevant(directory)).isTrue();
    assertThat(modificationListener.isPossiblyRelevant(manifestFile)).isTrue();
    assertThat(modificationListener.isPossiblyRelevant(stringsXml)).isFalse();
  }

  public void testWhenMultipleManifestsChangedConcurrently() throws Exception {
    // Introduce "lib1" and "lib2": "myModule" depends on both "lib1" and "lib2".
    Path lib1Path = createFolderInProjectRoot(myProject, "lib1").toNioPath();
    Path lib2Path = createFolderInProjectRoot(myProject, "lib2").toNioPath();
    Module lib1Module = createModuleAt("lib1", myProject, JavaModuleType.getModuleType(), lib1Path);
    Module lib2Module = createModuleAt("lib2", myProject, JavaModuleType.getModuleType(), lib2Path);
    ModuleRootModificationUtil.addDependency(myModule, lib1Module);
    ModuleRootModificationUtil.addDependency(myModule, lib2Module);

    AndroidModuleSystem lib1ModuleSystemMock = spy(AndroidModuleSystem.class);
    AndroidModuleSystem lib2ModuleSystemMock = spy(AndroidModuleSystem.class);
    AndroidModuleSystem appModuleSystemMock = spy(AndroidModuleSystem.class);

    doAnswer(AdditionalAnswers.answersWithDelay(200, (Answer<List<Module>>)invocation -> Collections.singletonList(myModule)))
      .when(lib1ModuleSystemMock).getDirectResourceModuleDependents();
    doAnswer((Answer<List<Module>>)invocation -> Collections.singletonList(myModule))
      .when(lib2ModuleSystemMock).getDirectResourceModuleDependents();
    doAnswer((Answer<List<Module>>)invocation -> Collections.emptyList())
      .when(appModuleSystemMock).getDirectResourceModuleDependents();

    AndroidProjectSystem projectSystemMock = mock(AndroidProjectSystem.class);
    when(projectSystemMock.getModuleSystem(lib1Module)).thenReturn(lib1ModuleSystemMock);
    when(projectSystemMock.getModuleSystem(lib2Module)).thenReturn(lib2ModuleSystemMock);
    when(projectSystemMock.getModuleSystem(myModule)).thenReturn(appModuleSystemMock);

    ProjectSystemService projectSystemService = mock(ProjectSystemService.class);
    when(projectSystemService.getProjectSystem()).thenReturn(projectSystemMock);
    ServiceContainerUtil.replaceService(myProject,
                                        ProjectSystemService.class,
                                        projectSystemService,
                                        getTestRootDisposable()
    );

    AndroidFacetConfiguration androidFacetConfiguration = mock(AndroidFacetConfiguration.class);
    MergedManifestModificationListener modificationListener = new MergedManifestModificationListener(myProject);
    AndroidFacet lib1Facet = new AndroidFacet(lib1Module, "Lib1", androidFacetConfiguration);
    AndroidFacet lib2Facet = new AndroidFacet(lib2Module, "Lib2", androidFacetConfiguration);
    PathString stringPath = mock(PathString.class);

    MergedManifestModificationTracker myModuleTracker = MergedManifestModificationTracker.getInstance(myModule);
    MergedManifestModificationTracker lib1Tracker = MergedManifestModificationTracker.getInstance(lib1Module);
    MergedManifestModificationTracker lib2Tracker = MergedManifestModificationTracker.getInstance(lib2Module);

    long startingAppCount = myModuleTracker.getModificationCount();
    long startingLib1Count = lib1Tracker.getModificationCount();
    long startingLib2Count = lib2Tracker.getModificationCount();

    // Simulate a burst of manifest updates across multiple modules (e.g. during a branch switch).
    updateManifest(modificationListener, stringPath, lib1Facet);
    updateManifest(modificationListener, stringPath, lib2Facet);
    modificationListener.waitAllUpdatesCompletedWithTimeout(5, TimeUnit.SECONDS);
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

    assertThat(lib1Tracker.getModificationCount()).isEqualTo(startingLib1Count + 1);
    assertThat(lib2Tracker.getModificationCount()).isEqualTo(startingLib2Count + 1);
    assertThat(myModuleTracker.getModificationCount()).isEqualTo(startingAppCount + 1);
  }

  public void testWriteActionCancelsFlushCachesAndRetriesWithoutDoubleIncrement() throws Exception {
    Path path = createFolderInProjectRoot(myProject, "dep").toNioPath();
    Module dependencyModule = createModuleAt("dep", myProject, JavaModuleType.getModuleType(), path);
    ModuleRootModificationUtil.addDependency(myModule, dependencyModule);

    CountDownLatch enteredFirstReadAttempt = new CountDownLatch(1);
    CountDownLatch writeActionPending = new CountDownLatch(1);
    AtomicInteger dependencyLookupAttempts = new AtomicInteger(0);
    AtomicBoolean writeActionPendingObserved = new AtomicBoolean(false);
    AtomicBoolean myModuleVisitedDuringCanceledAttempt = new AtomicBoolean(false);
    AtomicBoolean writeActionCompleted = new AtomicBoolean(false);

    AndroidModuleSystem dependencyModuleSystemMock = spy(AndroidModuleSystem.class);
    AndroidModuleSystem myModuleSystemMock = spy(AndroidModuleSystem.class);

    doAnswer((Answer<List<Module>>)invocation -> {
      if (dependencyLookupAttempts.incrementAndGet() == 1) {
        enteredFirstReadAttempt.countDown();
        writeActionPendingObserved.set(writeActionPending.await(5, TimeUnit.SECONDS));
      }
      return Collections.singletonList(myModule);
    }).when(dependencyModuleSystemMock).getDirectResourceModuleDependents();

    doAnswer((Answer<List<Module>>)invocation -> {
      if (dependencyLookupAttempts.get() == 1) {
        myModuleVisitedDuringCanceledAttempt.set(true);
      }
      return Collections.emptyList();
    }).when(myModuleSystemMock).getDirectResourceModuleDependents();

    AndroidProjectSystem projectSystemMock = mock(AndroidProjectSystem.class);
    when(projectSystemMock.getModuleSystem(dependencyModule)).thenReturn(dependencyModuleSystemMock);
    when(projectSystemMock.getModuleSystem(myModule)).thenReturn(myModuleSystemMock);

    ProjectSystemService projectSystemService = mock(ProjectSystemService.class);
    when(projectSystemService.getProjectSystem()).thenReturn(projectSystemMock);
    ServiceContainerUtil.replaceService(myProject,
                                        ProjectSystemService.class,
                                        projectSystemService,
                                        getTestRootDisposable());

    AndroidFacetConfiguration androidFacetConfiguration = mock(AndroidFacetConfiguration.class);
    MergedManifestModificationListener modificationListener = new MergedManifestModificationListener(myProject);
    AndroidFacet dependencyFacet = new AndroidFacet(dependencyModule, "Dep", androidFacetConfiguration);
    PathString stringPath = mock(PathString.class);

    MergedManifestModificationTracker myModuleTracker = MergedManifestModificationTracker.getInstance(myModule);
    MergedManifestModificationTracker dependencyModuleTracker = MergedManifestModificationTracker.getInstance(dependencyModule);

    long startingDependencyCount = dependencyModuleTracker.getModificationCount();
    long startingModuleCount = myModuleTracker.getModificationCount();

    Disposable listenerDisposable = Disposer.newDisposable(getTestRootDisposable(), "testWriteActionCancelsFlushCaches");
    ApplicationManagerEx.getApplicationEx().addWriteActionListener(new WriteActionListener() {
      @Override
      public void beforeWriteActionStart(@NotNull Class<?> action) {
        if (enteredFirstReadAttempt.getCount() == 0) {
          writeActionPending.countDown();
        }
      }
    }, listenerDisposable);

    try {
      updateManifest(modificationListener, stringPath, dependencyFacet);

      AtomicBoolean enteredInTime = new AtomicBoolean(false);
      TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack(() -> {
        try {
          enteredInTime.set(enteredFirstReadAttempt.await(5, TimeUnit.SECONDS));
        }
        catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new RuntimeException(e);
        }
      });
      assertThat(enteredInTime.get()).isTrue();

      // A pending write action must cancel the in-flight read action before traversal continues,
      // then let flushCaches retry and increment each tracker exactly once.
      ApplicationManager.getApplication().runWriteAction(() -> writeActionCompleted.set(true));
    }
    finally {
      Disposer.dispose(listenerDisposable);
    }

    modificationListener.waitAllUpdatesCompletedWithTimeout(5, TimeUnit.SECONDS);
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

    assertThat(writeActionCompleted.get()).isTrue();
    assertThat(writeActionPendingObserved.get()).isTrue();
    assertThat(myModuleVisitedDuringCanceledAttempt.get()).isFalse();
    assertThat(dependencyLookupAttempts.get()).isAtLeast(2);
    assertThat(dependencyModuleTracker.getModificationCount()).isEqualTo(startingDependencyCount + 1);
    assertThat(myModuleTracker.getModificationCount()).isEqualTo(startingModuleCount + 1);
  }

  public void testCombinationCases() throws Exception {
    PathString stringPath = mock(PathString.class);
    AndroidFacetConfiguration androidFacetConfiguration = mock(AndroidFacetConfiguration.class);
    MergedManifestModificationListener modificationListener = new MergedManifestModificationListener(myProject);

    AndroidFacet androidFacet = new AndroidFacet(myModule, "App", androidFacetConfiguration);

    // Load service on demand
    ProjectSyncModificationTracker projectSyncTracker = ProjectSyncModificationTracker.getInstance(myProject);
    long baseProjectSyncTrackerCount = projectSyncTracker.getModificationCount();

    MergedManifestModificationTracker mergedManifestTracker = MergedManifestModificationTracker.getInstance(myModule);
    long baseMergedManifestTrackerCount = mergedManifestTracker.getModificationCount();

    // update manifest
    updateManifestAndWaitWithTimeout(modificationListener, stringPath, androidFacet);
    assertThat(mergedManifestTracker.getModificationCount()).isEqualTo(baseMergedManifestTrackerCount + 1);

    // sync
    projectSync();
    assertThat(projectSyncTracker.getModificationCount()).isEqualTo(baseProjectSyncTrackerCount + 1);
    assertThat(mergedManifestTracker.getModificationCount()).isEqualTo(baseMergedManifestTrackerCount + 2);

    // update manifest
    updateManifestAndWaitWithTimeout(modificationListener, stringPath, androidFacet);
    assertThat(mergedManifestTracker.getModificationCount()).isEqualTo(baseMergedManifestTrackerCount + 3);

    // sync
    projectSync();
    assertThat(projectSyncTracker.getModificationCount()).isEqualTo(baseProjectSyncTrackerCount + 2);
    assertThat(mergedManifestTracker.getModificationCount()).isEqualTo(baseMergedManifestTrackerCount + 4);

    // sync
    projectSync();
    assertThat(projectSyncTracker.getModificationCount()).isEqualTo(baseProjectSyncTrackerCount + 3);
    assertThat(mergedManifestTracker.getModificationCount()).isEqualTo(baseMergedManifestTrackerCount + 5);
  }


  private void projectSync() {
    myProject.getMessageBus().syncPublisher(PROJECT_SYSTEM_SYNC_TOPIC).syncEnded(ProjectSystemSyncManager.SyncResult.SUCCESS);
  }

  private static void updateManifest(MergedManifestModificationListener modificationListener,
                                     PathString stringPath,
                                     AndroidFacet androidFacet) {
    modificationListener.fileChanged(stringPath, androidFacet);
  }

  private static void updateManifestAndWaitWithTimeout(@NotNull MergedManifestModificationListener modificationListener,
                                                       PathString stringPath,
                                                       AndroidFacet androidFacet) throws Exception {
    modificationListener.fileChanged(stringPath, androidFacet);
    modificationListener.waitAllUpdatesCompletedWithTimeout(3, TimeUnit.SECONDS);
  }
}
