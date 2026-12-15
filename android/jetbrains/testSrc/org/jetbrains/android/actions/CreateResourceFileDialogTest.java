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

import static com.android.tools.idea.testing.AndroidGradleTestUtilsKt.gradleModule;
import static org.jetbrains.android.actions.CreateResourceDialogTestUtils.BCP_47_TARGET_FOLDERS;
import static org.jetbrains.android.actions.CreateResourceDialogTestUtils.countingModuleInfoWithMinSdk;
import static org.jetbrains.android.actions.CreateResourceDialogTestUtils.createSubdirectoryValidator;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.android.ide.common.resources.configuration.FolderConfiguration;
import com.android.resources.ResourceFolderType;
import com.android.sdklib.AndroidVersion;
import com.android.tools.idea.model.StudioAndroidModuleInfo;
import com.android.tools.idea.testing.AndroidModuleModelBuilder;
import com.android.tools.idea.testing.AndroidProjectBuilder;
import com.android.tools.idea.testing.AndroidProjectRule;
import com.android.tools.idea.testing.JavaModuleModelBuilder;
import com.android.tools.module.AndroidModuleInfo;
import com.google.common.collect.Iterables;
import com.intellij.ide.actions.TemplateKindCombo;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.components.JBLabel;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JComponent;
import javax.swing.JTextField;
import org.jetbrains.android.actions.CreateResourceFileDialogBase.ValidatorFactory;
import org.jetbrains.android.facet.AndroidFacet;
import org.jetbrains.android.facet.AndroidFacetConfiguration;
import org.jetbrains.android.facet.ResourceFolderManager;
import org.jetbrains.android.uipreview.DeviceConfiguratorPanel;
import org.jetbrains.android.uipreview.DeviceConfiguratorPanel.LocaleWarning;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.CancellablePromise;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.Mockito;

/**
 * Component integration tests for {@link CreateResourceFileDialog}, {@link
 * CreateResourceFileDialogBase}, and {@link CreateResourceDialogUtils.MinSdkUpdater}.
 */
public final class CreateResourceFileDialogTest {
  @Rule
  public AndroidProjectRule myProjectRule = AndroidProjectRule.withAndroidModels();

  private Module myAppModule;
  private Module myLib21Module;
  private Module myLib24Module;
  private Module myLibDefaultModule;
  private Module myJavaModule;
  private PsiDirectory myResDirectory;
  private PsiDirectory myLib21ResDirectory;
  private CreateResourceFileDialog myDialog;

  @Before
  public void setUp() throws Throwable {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      myProjectRule.setupProjectFrom(
        JavaModuleModelBuilder.getRootModuleBuilder(),
        new AndroidModuleModelBuilder(":app", "debug", new AndroidProjectBuilder().withMinSdk(builder -> 19)),
        new AndroidModuleModelBuilder(":lib21", "debug", new AndroidProjectBuilder().withMinSdk(builder -> 21)),
        new AndroidModuleModelBuilder(":lib24", "debug", new AndroidProjectBuilder().withMinSdk(builder -> 24)),
        new AndroidModuleModelBuilder(":libDefault", "debug", new AndroidProjectBuilder().withMinSdk(builder -> 1)),
        new JavaModuleModelBuilder(":plainjava", true));
    });

    myAppModule = Objects.requireNonNull(gradleModule(myProjectRule.getProject(), ":app"));
    myLib21Module = Objects.requireNonNull(gradleModule(myProjectRule.getProject(), ":lib21"));
    myLib24Module = Objects.requireNonNull(gradleModule(myProjectRule.getProject(), ":lib24"));
    myLibDefaultModule = Objects.requireNonNull(gradleModule(myProjectRule.getProject(), ":libDefault"));
    myJavaModule = Objects.requireNonNull(gradleModule(myProjectRule.getProject(), ":plainjava"));

    AndroidFacet appFacet = Objects.requireNonNull(AndroidFacet.getInstance(myAppModule));
    AndroidFacet lib21Facet = Objects.requireNonNull(AndroidFacet.getInstance(myLib21Module));
    myProjectRule.getFixture().addFileToProject("app/src/main/res/create", "");
    myProjectRule.getFixture().addFileToProject("lib21/src/main/res/create", "");
    VirtualFile resVirtualFile = Iterables.getOnlyElement(ResourceFolderManager.getInstance(appFacet).getFolders());
    VirtualFile lib21ResVirtualFile = Iterables.getOnlyElement(ResourceFolderManager.getInstance(lib21Facet).getFolders());
    myResDirectory = ReadAction.compute(
      (ThrowableComputable<PsiDirectory, Throwable>)() ->
        PsiManager.getInstance(myProjectRule.getProject()).findDirectory(resVirtualFile));
    myLib21ResDirectory = ReadAction.compute(
      (ThrowableComputable<PsiDirectory, Throwable>)() ->
        PsiManager.getInstance(myProjectRule.getProject()).findDirectory(lib21ResVirtualFile));
  }

  @After
  public void tearDown() {
    if (myDialog != null) {
      ApplicationManager.getApplication().invokeAndWait(() -> Disposer.dispose(myDialog.getDisposable()));
      myDialog = null;
    }
  }

  private static CreateTypedResourceFileAction createValuesAction() {
    return new CreateTypedResourceFileAction("Values", ResourceFolderType.VALUES, true, false);
  }

  private CreateResourceFileDialog createValuesFileDialog(
      @NotNull AndroidFacet facet,
      @Nullable FolderConfiguration initialConfig,
      @Nullable PsiDirectory resDirectory,
      boolean chooseModule) {
    return new CreateResourceFileDialog(
      facet,
      Collections.singletonList(createValuesAction()),
      ResourceFolderType.VALUES,
      "strings.xml",
      "resources",
      initialConfig,
      true,
      chooseModule,
      resDirectory,
      Mockito.mock(ValidatorFactory.class));
  }

  @Test
  public void testMinSdkUpdaterHandlesNullDefaultNonAndroidDisposedAndConcreteVersions() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      DeviceConfiguratorPanel panel = new DeviceConfiguratorPanel() {
        @Override
        public void applyEditors() {}
      };
      CreateResourceDialogUtils.MinSdkUpdater updater =
        new CreateResourceDialogUtils.MinSdkUpdater(myProjectRule.getTestRootDisposable(), panel);

      updater.update(null);
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());

      assertNull(AndroidFacet.getInstance(myJavaModule));
      updater.update(AndroidFacet.getInstance(myJavaModule));
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());

      // Real AndroidModel-backed modules resolve synchronously without scheduling async lookups.
      updater.update(AndroidFacet.getInstance(myAppModule));
      assertEquals(19, panel.getMinSdk());
      assertNull(updater.getPendingPromise());
      updater.update(AndroidFacet.getInstance(myLib21Module));
      assertEquals(21, panel.getMinSdk());
      assertNull(updater.getPendingPromise());
      updater.update(AndroidFacet.getInstance(myLib24Module));
      assertEquals(24, panel.getMinSdk());
      assertNull(updater.getPendingPromise());
      updater.update(AndroidFacet.getInstance(myLibDefaultModule));
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
      assertNull(updater.getPendingPromise());

      // Real disposed facet and a Disposer-disposed mock facet (where isDisposed() returns false)
      // both resolve safely to UNKNOWN_MIN_SDK without throwing AlreadyDisposedException
      AndroidFacet realDisposedFacet = new AndroidFacet(myJavaModule, "Android", new AndroidFacetConfiguration());
      Disposer.dispose(realDisposedFacet);
      assertTrue(Disposer.isDisposed(realDisposedFacet));
      updater.update(realDisposedFacet);
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
      assertNull(updater.getPendingPromise());

      AndroidFacet disposerOnlyFacet = Mockito.mock(AndroidFacet.class);
      Mockito.when(disposerOnlyFacet.isDisposed()).thenReturn(false);
      Disposer.dispose(disposerOnlyFacet);
      assertTrue(Disposer.isDisposed(disposerOnlyFacet));
      updater.update(disposerOnlyFacet);
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
      assertNull(updater.getPendingPromise());
    });
  }

  @Test
  public void testToMinSdkApiLevelHandlesPreviewsAndUnknownVersions() {
    record Case(@Nullable AndroidVersion version, int expected) {}
    for (Case tc : List.of(
      new Case(null, DeviceConfiguratorPanel.UNKNOWN_MIN_SDK),
      new Case(AndroidVersion.DEFAULT, DeviceConfiguratorPanel.UNKNOWN_MIN_SDK),
      new Case(new AndroidVersion(0, "X"), DeviceConfiguratorPanel.UNKNOWN_MIN_SDK),
      new Case(new AndroidVersion(0, null), DeviceConfiguratorPanel.UNKNOWN_MIN_SDK),
      new Case(new AndroidVersion(20, "L"), 21),
      new Case(new AndroidVersion(23, "N"), 24),
      new Case(new AndroidVersion(21), 21))) {
      assertEquals("Unexpected minSdk for " + tc.version(),
                   tc.expected(), CreateResourceDialogUtils.toMinSdkApiLevel(tc.version()));
    }
  }

  private void assertAsyncMinSdkUpdate(@Nullable AndroidVersion version, int expectedApi) throws Exception {
    AndroidFacet facet = new AndroidFacet(myJavaModule, "Android", new AndroidFacetConfiguration());
    Disposer.register(myProjectRule.getTestRootDisposable(), facet);
    AtomicInteger asyncCalls = new AtomicInteger();
    StudioAndroidModuleInfo.setInstanceForTest(facet, countingModuleInfoWithMinSdk(version, asyncCalls));

    AtomicReference<DeviceConfiguratorPanel> panelRef = new AtomicReference<>();
    AtomicReference<CancellablePromise<Integer>> promiseRef = new AtomicReference<>();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      DeviceConfiguratorPanel panel = new DeviceConfiguratorPanel() {
        @Override
        public void applyEditors() {}
      };
      // Seed a distinct non-sentinel value so UNKNOWN_MIN_SDK assertions prove an actual update.
      panel.setMinSdk(99);
      CreateResourceDialogUtils.MinSdkUpdater updater =
        new CreateResourceDialogUtils.MinSdkUpdater(myProjectRule.getTestRootDisposable(), panel);
      updater.update(facet);
      panelRef.set(panel);
      promiseRef.set(updater.getPendingPromise());
      assertNotNull("Expected async promise for " + version, promiseRef.get());
    });

    assertEquals("Unexpected promise result for " + version,
                 Integer.valueOf(expectedApi), promiseRef.get().blockingGet(10, TimeUnit.SECONDS));
    assertTrue("Expected async AndroidModuleInfo.getMinSdkVersion() to execute for " + version,
               asyncCalls.get() >= 1);
    ApplicationManager.getApplication().invokeAndWait(() -> {
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
      assertEquals("Unexpected panel minSdk for " + version, expectedApi, panelRef.get().getMinSdk());
    });
  }

  @Test
  public void testMinSdkUpdaterResolvesAsyncNullMinSdkToUnknownOffEdt() throws Exception {
    assertAsyncMinSdkUpdate(null, DeviceConfiguratorPanel.UNKNOWN_MIN_SDK);
  }

  @Test
  public void testMinSdkUpdaterUsesFeatureLevelForPreviewSdks() throws Exception {
    assertAsyncMinSdkUpdate(new AndroidVersion(23, "N"), 24);
    assertAsyncMinSdkUpdate(new AndroidVersion(0, "X"), DeviceConfiguratorPanel.UNKNOWN_MIN_SDK);
  }

  @Test
  public void testConstructionResolvesMinSdkOnce() {
    // Model-backed facet resolves minSdk once synchronously from AndroidModel without touching
    // StudioAndroidModuleInfo on the EDT.
    AndroidFacet appFacet = Objects.requireNonNull(AndroidFacet.getInstance(myAppModule));
    AndroidModuleInfo originalAppInfo = StudioAndroidModuleInfo.getInstance(appFacet);
    AtomicInteger modelBackedInfoCalls = new AtomicInteger();
    StudioAndroidModuleInfo.setInstanceForTest(
      appFacet, countingModuleInfoWithMinSdk(new AndroidVersion(19), modelBackedInfoCalls));
    FolderConfiguration initialConfig = Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK"));
    try {
      ApplicationManager.getApplication().invokeAndWait(() -> {
        myDialog = createValuesFileDialog(appFacet, initialConfig, null, true);
        assertEquals(1, myDialog.getMinSdkUpdater().getUpdateCount());
        assertEquals(19, myDialog.getDeviceConfiguratorPanel().getMinSdk());
        assertNull(myDialog.getMinSdkUpdater().getPendingPromise());
        assertEquals(0, modelBackedInfoCalls.get());
      });
    }
    finally {
      StudioAndroidModuleInfo.setInstanceForTest(appFacet, originalAppInfo);
    }
  }

  @Test
  public void testDialogAsyncMinSdkResolutionUpdatesPanelOffEdt() throws Exception {
    // Facet backed by :plainjava has AndroidModel.get(facet) == null, mirroring manifest-only projects.
    AndroidFacet manifestOnlyFacet = new AndroidFacet(myJavaModule, "Android", new AndroidFacetConfiguration());
    Disposer.register(myProjectRule.getTestRootDisposable(), manifestOnlyFacet);

    CountDownLatch lookupStarted = new CountDownLatch(1);
    CountDownLatch allowLookupToFinish = new CountDownLatch(1);
    AtomicBoolean invokedOffEdt = new AtomicBoolean(false);
    StudioAndroidModuleInfo mockStudioInfo = Mockito.mock(StudioAndroidModuleInfo.class);
    Mockito.when(mockStudioInfo.getMinSdkVersion()).thenAnswer(invocation -> {
      invokedOffEdt.set(!ApplicationManager.getApplication().isDispatchThread());
      lookupStarted.countDown();
      assertTrue(allowLookupToFinish.await(10, TimeUnit.SECONDS));
      return new AndroidVersion(24);
    });
    StudioAndroidModuleInfo.setInstanceForTest(manifestOnlyFacet, mockStudioInfo);

    FolderConfiguration initialConfig = Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK"));
    CancellablePromise<?>[] promiseHolder = new CancellablePromise<?>[1];
    try {
      ApplicationManager.getApplication().invokeAndWait(() -> {
        myDialog = createValuesFileDialog(manifestOnlyFacet, initialConfig, null, false);
        DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
        assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
        assertEquals(LocaleWarning.Kind.WARNING, panel.getDisplayedLocaleWarning().kind());
        promiseHolder[0] = myDialog.getMinSdkUpdater().getPendingPromise();
        assertNotNull("Expected dialog to schedule off-EDT minSdk lookup", promiseHolder[0]);
      });

      assertTrue("Expected async minSdk lookup to start off-EDT", lookupStarted.await(10, TimeUnit.SECONDS));
    }
    finally {
      allowLookupToFinish.countDown();
    }
    assertEquals(Integer.valueOf(24), promiseHolder[0].blockingGet(10, TimeUnit.SECONDS));
    assertTrue("StudioAndroidModuleInfo.getMinSdkVersion() must execute off-EDT", invokedOffEdt.get());

    ApplicationManager.getApplication().invokeAndWait(() -> {
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
      DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
      assertEquals(24, panel.getMinSdk());
      assertEquals(LocaleWarning.NONE, panel.getDisplayedLocaleWarning());
    });
  }

  @Test
  public void testModuleSwitchCancelsInFlightAsyncMinSdkAndIgnoresStaleResult() throws Exception {
    AndroidFacet manifestOnlyFacet = new AndroidFacet(myJavaModule, "Android", new AndroidFacetConfiguration());
    Disposer.register(myProjectRule.getTestRootDisposable(), manifestOnlyFacet);

    CountDownLatch lookupStarted = new CountDownLatch(1);
    CountDownLatch allowLookupToFinish = new CountDownLatch(1);
    CountDownLatch lookupFinished = new CountDownLatch(1);
    StudioAndroidModuleInfo slowStudioInfo = Mockito.mock(StudioAndroidModuleInfo.class);
    Mockito.when(slowStudioInfo.getMinSdkVersion()).thenAnswer(invocation -> {
      lookupStarted.countDown();
      try {
        assertTrue(allowLookupToFinish.await(10, TimeUnit.SECONDS));
        return new AndroidVersion(19);
      }
      finally {
        lookupFinished.countDown();
      }
    });
    StudioAndroidModuleInfo.setInstanceForTest(manifestOnlyFacet, slowStudioInfo);

    FolderConfiguration initialConfig = Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK"));
    try {
      ApplicationManager.getApplication().invokeAndWait(() -> {
        myDialog = createValuesFileDialog(manifestOnlyFacet, initialConfig, null, true);
        assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, myDialog.getDeviceConfiguratorPanel().getMinSdk());
        myDialog.getModuleCombo().setModules(Arrays.asList(myJavaModule, myLib24Module));
      });

      assertTrue(lookupStarted.await(10, TimeUnit.SECONDS));
      ApplicationManager.getApplication().invokeAndWait(() -> {
        // Switch to :lib24 (minSdk=24) while the manifest-only lookup (returning 19) is still in flight.
        myDialog.getModuleCombo().setSelectedModule(myLib24Module);
        assertEquals(24, myDialog.getDeviceConfiguratorPanel().getMinSdk());
        assertNull(myDialog.getMinSdkUpdater().getPendingPromise());
      });
    }
    finally {
      allowLookupToFinish.countDown();
    }
    assertTrue(lookupFinished.await(10, TimeUnit.SECONDS));
    ApplicationManager.getApplication().invokeAndWait(() -> {
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
      assertEquals(24, myDialog.getDeviceConfiguratorPanel().getMinSdk());
      assertEquals(LocaleWarning.NONE, myDialog.getDeviceConfiguratorPanel().getDisplayedLocaleWarning());
    });
  }

  @Test
  public void testDialogDisposalCancelsInFlightAsyncMinSdk() throws Exception {
    AndroidFacet manifestOnlyFacet = new AndroidFacet(myJavaModule, "Android", new AndroidFacetConfiguration());
    Disposer.register(myProjectRule.getTestRootDisposable(), manifestOnlyFacet);

    CountDownLatch lookupStarted = new CountDownLatch(1);
    CountDownLatch allowLookupToFinish = new CountDownLatch(1);
    CountDownLatch lookupFinished = new CountDownLatch(1);
    StudioAndroidModuleInfo slowStudioInfo = Mockito.mock(StudioAndroidModuleInfo.class);
    Mockito.when(slowStudioInfo.getMinSdkVersion()).thenAnswer(invocation -> {
      lookupStarted.countDown();
      try {
        assertTrue(allowLookupToFinish.await(10, TimeUnit.SECONDS));
        return new AndroidVersion(24);
      }
      finally {
        lookupFinished.countDown();
      }
    });
    StudioAndroidModuleInfo.setInstanceForTest(manifestOnlyFacet, slowStudioInfo);

    DeviceConfiguratorPanel[] panelHolder = new DeviceConfiguratorPanel[1];
    try {
      ApplicationManager.getApplication().invokeAndWait(() -> {
        myDialog = createValuesFileDialog(
          manifestOnlyFacet, FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK"), null, false);
        panelHolder[0] = myDialog.getDeviceConfiguratorPanel();
        assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panelHolder[0].getMinSdk());
      });

      assertTrue(lookupStarted.await(10, TimeUnit.SECONDS));
      ApplicationManager.getApplication().invokeAndWait(() -> {
        Disposer.dispose(myDialog.getDisposable());
        myDialog = null;
      });
    }
    finally {
      allowLookupToFinish.countDown();
    }
    assertTrue(lookupFinished.await(10, TimeUnit.SECONDS));
    ApplicationManager.getApplication().invokeAndWait(() -> {
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panelHolder[0].getMinSdk());
    });
  }

  @Test
  public void testInitialMinSdkAndModuleComboSwitchingUpdatesWarningsDynamically() {
    AndroidFacet appFacet = Objects.requireNonNull(AndroidFacet.getInstance(myAppModule));
    FolderConfiguration initialConfig = Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK"));

    ApplicationManager.getApplication().invokeAndWait(() -> {
      myDialog = createValuesFileDialog(appFacet, initialConfig, null, true);

      DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();

      // Initial open immediately applies :app's minSdk = 19 and preserves b+zh+Hant+HK
      assertEquals(19, panel.getMinSdk());
      assertEquals("values-b+zh+Hant+HK", myDialog.getDirectoryNameTextField().getText());
      LocaleWarning warning19 = panel.getDisplayedLocaleWarning();
      assertEquals(LocaleWarning.Kind.WARNING, warning19.kind());
      assertTrue(warning19.message().contains("API 24+"));
      assertTrue(warning19.message().contains("API 21+"));
      assertTrue(warning19.message().contains("current minSdk is 19"));
      // Warnings are strictly non-blocking
      assertTrue(myDialog.isOKActionEnabled());

      // Populate myModuleCombo with all 5 modules (19, 21, 24, DEFAULT, non-Android) and switch through them
      myDialog.getModuleCombo().setModules(
        Arrays.asList(myAppModule, myLib21Module, myLib24Module, myLibDefaultModule, myJavaModule));

      // Switch to minSdk 21
      myDialog.getModuleCombo().setSelectedModule(myLib21Module);
      assertEquals(21, panel.getMinSdk());
      LocaleWarning warning21 = panel.getDisplayedLocaleWarning();
      assertEquals(LocaleWarning.Kind.WARNING, warning21.kind());
      assertTrue(warning21.message().contains("API 24+"));
      assertTrue(warning21.message().contains("current minSdk is 21"));

      // Switch to minSdk 24 -> warning hides
      myDialog.getModuleCombo().setSelectedModule(myLib24Module);
      assertEquals(24, panel.getMinSdk());
      assertEquals(LocaleWarning.NONE, panel.getDisplayedLocaleWarning());

      // Switch to AndroidVersion.DEFAULT -> resets to -1 (generic BCP 47 warning, never "minSdk is 1")
      myDialog.getModuleCombo().setSelectedModule(myLibDefaultModule);
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
      LocaleWarning warningDefault = panel.getDisplayedLocaleWarning();
      assertEquals(LocaleWarning.Kind.WARNING, warningDefault.kind());
      assertTrue(warningDefault.message().contains("API 21+"));
      assertFalse(warningDefault.message().contains("minSdk is 1"));

      // Switch back to minSdk 24, then to non-Android module -> resets to -1 (does not retain stale 24)
      myDialog.getModuleCombo().setSelectedModule(myLib24Module);
      assertEquals(LocaleWarning.NONE, panel.getDisplayedLocaleWarning());
      myDialog.getModuleCombo().setSelectedModule(myJavaModule);
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
      LocaleWarning warningNonAndroid = panel.getDisplayedLocaleWarning();
      assertEquals(LocaleWarning.Kind.WARNING, warningNonAndroid.kind());
      assertTrue(warningNonAndroid.message().contains("API 21+"));

      // Switch back to minSdk 24, then clear module selection (null) -> resets to -1 without AssertionError
      myDialog.getModuleCombo().setSelectedModule(myLib24Module);
      assertEquals(24, panel.getMinSdk());
      myDialog.getModuleCombo().setSelectedModule(null);
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
    });
  }

  @Test
  public void testFixedResDirectoryUsesDirectoryFacetAndIgnoresModuleComboSwitch() {
    AndroidFacet appFacet = Objects.requireNonNull(AndroidFacet.getInstance(myAppModule));
    FolderConfiguration initialConfig = Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK"));

    ApplicationManager.getApplication().invokeAndWait(() -> {
      // appFacet has minSdk 19, while myLib21ResDirectory belongs to :lib21 (minSdk 21); fixed resDirectory wins.
      myDialog = createValuesFileDialog(appFacet, initialConfig, myLib21ResDirectory, true);

      DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
      assertEquals(21, panel.getMinSdk());
      assertEquals(LocaleWarning.Kind.WARNING, panel.getDisplayedLocaleWarning().kind());

      // When myResDirectory is fixed, switching myModuleCombo must not override minSdk because
      // getResourceDirectory() unconditionally returns myResDirectory.
      myDialog.getModuleCombo().setModules(Arrays.asList(myAppModule, myLib24Module));
      myDialog.getModuleCombo().setSelectedModule(myLib24Module);
      assertEquals(21, panel.getMinSdk());
      assertEquals(LocaleWarning.Kind.WARNING, panel.getDisplayedLocaleWarning().kind());
    });
  }

  @Test
  public void testScriptEditUpdatesDirectoryFieldAndCreatesResourceSubdirectory() throws Throwable {
    AndroidFacet appFacet = Objects.requireNonNull(AndroidFacet.getInstance(myAppModule));
    ValidatorFactory creatingFactory =
      (resourceDirectory, subdirName, rootElement) -> createSubdirectoryValidator(resourceDirectory, subdirName, false);

    ApplicationManager.getApplication().invokeAndWait(() -> {
      myDialog = new CreateResourceFileDialog(
        appFacet,
        Collections.singletonList(createValuesAction()),
        ResourceFolderType.VALUES,
        "strings.xml",
        "resources",
        FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK"),
        true,
        false,
        myResDirectory,
        creatingFactory);

      DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
      assertEquals("values-b+zh+Hant+HK", myDialog.getDirectoryNameTextField().getText());

      // Changing script Hant -> Hans updates directory name field accurately
      panel.selectLocaleScript("Hans");
      assertEquals("values-b+zh+Hans+HK", myDialog.getDirectoryNameTextField().getText());

      for (String folder : BCP_47_TARGET_FOLDERS) {
        panel.init(Objects.requireNonNull(FolderConfiguration.getConfigForFolder(folder)));
        panel.updateAll();
        assertEquals(folder, myDialog.getDirectoryNameTextField().getText());
        assertTrue("OK action must remain enabled for " + folder, myDialog.isOKActionEnabled());
      }

      // Confirm creating a file directory via doOKAction() for values-b+zh+Hant+HK-night
      myDialog.doOKAction();
      PsiElement[] created = myDialog.getCreatedElements();
      assertEquals(1, created.length);
      assertEquals("values-b+zh+Hant+HK-night", ((PsiDirectory)created[0]).getName());
    });

    PsiDirectory found = ReadAction.compute(() -> myResDirectory.findSubdirectory("values-b+zh+Hant+HK-night"));
    assertNotNull(found);
  }

  @Test
  public void testThreeArgBaseOverloadPreservesAswbContract() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      CreateResourceFileDialogBase base = new CreateResourceFileDialogBase(myProjectRule.getProject()) {
        @Override
        public PsiElement[] getCreatedElements() {
          return PsiElement.EMPTY_ARRAY;
        }

        @Override
        public String getFileName() {
          return "strings.xml";
        }

        @Override
        protected void updateOkAction() {}

        @Override
        protected JComponent createCenterPanel() {
          return null;
        }
      };
      try {
        JTextField dirField = new JTextField();
        TemplateKindCombo typeCombo = new TemplateKindCombo();
        JBLabel errorLabel = new JBLabel();
        base.setupSubActions(Collections.singletonList(createValuesAction()), typeCombo, ResourceFolderType.VALUES);
        typeCombo.setSelectedName(ResourceFolderType.VALUES.getName());

        // Exact 3-arg signature & parameter order invoked by ASwB BlazeCreateResourceFileDialog
        DeviceConfiguratorPanel panel = base.setupDeviceConfigurationPanel(dirField, typeCombo, errorLabel);
        assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
        panel.init(Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK")));
        panel.updateAll();
        assertEquals("values-b+zh+Hant+HK", dirField.getText());
        LocaleWarning warning = panel.getDisplayedLocaleWarning();
        assertEquals(LocaleWarning.Kind.WARNING, warning.kind());
        assertTrue(warning.message().contains("API 21+"));
        assertTrue(warning.message().contains("API 24+"));
      }
      finally {
        Disposer.dispose(base.getDisposable());
      }
    });
  }
}
