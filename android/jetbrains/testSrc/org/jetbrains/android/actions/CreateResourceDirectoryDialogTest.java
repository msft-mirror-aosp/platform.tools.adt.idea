/*
 * Copyright (C) 2018 The Android Open Source Project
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
import com.intellij.facet.FacetManager;
import com.intellij.facet.ModifiableFacetModel;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.components.JBLabel;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextField;
import org.jetbrains.android.actions.CreateResourceDirectoryDialogBase.ValidatorFactory;
import org.jetbrains.android.facet.AndroidFacet;
import org.jetbrains.android.facet.ResourceFolderManager;
import org.jetbrains.android.uipreview.DeviceConfiguratorPanel;
import org.jetbrains.android.uipreview.DeviceConfiguratorPanel.LocaleWarning;
import org.jetbrains.concurrency.CancellablePromise;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.Mockito;

public final class CreateResourceDirectoryDialogTest {
  @Rule
  public AndroidProjectRule myProjectRule = AndroidProjectRule.withAndroidModels();
  private Module myLib24Module;
  private Module myLibDefaultModule;
  private Module myJavaModule;
  private PsiDirectory myResDirectory;
  private PsiDirectory myLib24ResDirectory;
  private CreateResourceDirectoryDialog myDialog;

  @Before
  public void setUp() throws Throwable {
    ApplicationManager.getApplication().invokeAndWait((Runnable)() -> {
      myProjectRule.setupProjectFrom(
        new AndroidModuleModelBuilder(":", "debug", new AndroidProjectBuilder()),
        new AndroidModuleModelBuilder(":lib24", "debug", new AndroidProjectBuilder().withMinSdk(builder -> 24)),
        new AndroidModuleModelBuilder(":libDefault", "debug", new AndroidProjectBuilder().withMinSdk(builder -> 1)),
        new JavaModuleModelBuilder(":plainjava", true));
    });
    AndroidFacet facet = AndroidFacet.getInstance(Objects.requireNonNull(gradleModule(myProjectRule.getProject(), ":")));
    assertNotNull(facet);
    myLib24Module = Objects.requireNonNull(gradleModule(myProjectRule.getProject(), ":lib24"));
    myLibDefaultModule = Objects.requireNonNull(gradleModule(myProjectRule.getProject(), ":libDefault"));
    myJavaModule = Objects.requireNonNull(gradleModule(myProjectRule.getProject(), ":plainjava"));
    myProjectRule.getFixture().addFileToProject("src/main/res/create", "");
    myProjectRule.getFixture().addFileToProject("lib24/src/main/res/create", "");
    VirtualFile resVirtualFile = Iterables.getOnlyElement(ResourceFolderManager.getInstance(facet).getFolders());
    AndroidFacet lib24Facet = Objects.requireNonNull(AndroidFacet.getInstance(myLib24Module));
    VirtualFile lib24ResVirtualFile = Iterables.getOnlyElement(ResourceFolderManager.getInstance(lib24Facet).getFolders());
    myResDirectory =
      ReadAction.compute((ThrowableComputable<PsiDirectory, Throwable>)() -> PsiManager.getInstance(myProjectRule.getProject())
        .findDirectory(resVirtualFile));
    myLib24ResDirectory =
      ReadAction.compute((ThrowableComputable<PsiDirectory, Throwable>)() -> PsiManager.getInstance(myProjectRule.getProject())
        .findDirectory(lib24ResVirtualFile));
  }

  @After
  public void tearDown() throws Exception {
    if (myDialog != null) {
      ApplicationManager.getApplication().invokeAndWait(() -> Disposer.dispose(myDialog.getDisposable()));
      myDialog = null;
    }
  }

  private void initDialog(boolean forceDirectoryDoesNotExist) {
    Project project = myProjectRule.getProject();
    Application application = ApplicationManager.getApplication();
    ValidatorFactory factory = Mockito.mock(ValidatorFactory.class);

    application.invokeAndWait(() -> myDialog =
      new CreateResourceDirectoryDialog(project, myProjectRule.getModule(), null, myResDirectory, null, factory,
                                        forceDirectoryDoesNotExist));
  }

  @Test
  public void testDoValidateWhenSubdirectoryDoesNotExist() {
    initDialog(false);

    myDialog.getDirectoryNameTextField().setText("layout");
    assertNull(myDialog.doValidate());
  }

  @Test
  public void testDoValidateWhenSubdirectoryExists() throws Throwable {
    initDialog(false);

    ThrowableComputable<PsiFileSystemItem, Throwable> createLayoutSubdirectory = () -> myResDirectory.createSubdirectory("layout");
    PsiFileSystemItem subdirectory = WriteAction.computeAndWait(createLayoutSubdirectory);

    myDialog.getDirectoryNameTextField().setText("layout");

    String expected = subdirectory.getVirtualFile().getPresentableUrl() + " already exists. Use a different qualifier.";
    assertEquals(expected, ReadAction.compute((ThrowableComputable<String, Throwable>)() -> myDialog.doValidate().message));
  }

  @Test
  public void testDoValidateWhenInvalidDirectoryName() throws Throwable {
    initDialog(false);

    myDialog.getDirectoryNameTextField().setText("Xml");

    assertEquals("'Xml' is not a valid resource directory name", ReadAction.compute((ThrowableComputable<String, Throwable>)() -> myDialog.doValidate().message));
  }

  @Test
  public void testCanIgnoreSubdirectoryCreation() throws Throwable {
    initDialog(true);

    ThrowableComputable<PsiFileSystemItem, Throwable> createLayoutSubdirectory = () -> myResDirectory.createSubdirectory("layout");
    PsiFileSystemItem subdirectory = WriteAction.computeAndWait(createLayoutSubdirectory);

    myDialog.getDirectoryNameTextField().setText("layout");
    assertNull(ReadAction.compute((ThrowableComputable<ValidationInfo, Throwable>)() -> myDialog.doValidate()));
  }

  @Test
  public void testSourceSets() {
    myResDirectory = null;
    initDialog(true);

    assertEquals(
      "_main_ (src/main/res), debug (src/debug/res), release (src/release/res), _android_test_ (src/androidTest/res), androidTestDebug (src/androidTestDebug/res)",
      String.join(", ", myDialog.getSourceSets()));
  }

  @Test
  public void testBcp47AndIso639_3DirectoryGenerationValidationAndCreation() throws Throwable {
    Project project = myProjectRule.getProject();
    ValidatorFactory creatingFactory = resourceDirectory -> createSubdirectoryValidator(resourceDirectory, null, true);

    ApplicationManager.getApplication().invokeAndWait(() -> {
      myDialog = new CreateResourceDirectoryDialog(project, myProjectRule.getModule(), null, myResDirectory, null, creatingFactory, false);
      DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
      // Default AndroidProjectBuilder uses minSdk 16; BCP 47 warnings must remain strictly non-blocking.
      assertEquals(16, panel.getMinSdk());

      for (String folder : BCP_47_TARGET_FOLDERS) {
        FolderConfiguration config = FolderConfiguration.getConfigForFolder(folder);
        assertNotNull("Expected valid config for " + folder, config);
        panel.init(config);
        panel.updateAll();
        assertEquals(folder, myDialog.getDirectoryNameTextField().getText());
        assertTrue("OK action should remain enabled for " + folder, myDialog.isOKActionEnabled());
        assertNull("doValidate should not block " + folder, myDialog.doValidate());
        assertEquals(
          "Warning banner should be active at minSdk=16 for " + folder,
          LocaleWarning.Kind.WARNING,
          panel.getDisplayedLocaleWarning().kind());
      }

      // Edit script from Hant -> Hans in MyLocaleEditor and verify directory text field updates cleanly
      FolderConfiguration initial = FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK");
      assertNotNull(initial);
      panel.init(initial);
      panel.updateAll();
      assertEquals("values-b+zh+Hant+HK", myDialog.getDirectoryNameTextField().getText());
      panel.selectLocaleScript("Hans");
      assertEquals("values-b+zh+Hans+HK", myDialog.getDirectoryNameTextField().getText());

      // Actually create the directory through doOKAction()
      myDialog.doOKAction();
      PsiElement[] created = myDialog.getCreatedElements();
      assertEquals(1, created.length);
      assertEquals("values-b+zh+Hans+HK", ((PsiDirectory)created[0]).getName());
    });

    PsiDirectory found = ReadAction.compute(() -> myResDirectory.findSubdirectory("values-b+zh+Hans+HK"));
    assertNotNull(found);
  }

  @Test
  public void testMinSdk24HidesScriptWarnings() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      myDialog = new CreateResourceDirectoryDialog(
        myProjectRule.getProject(), myLib24Module, null, myLib24ResDirectory, null, Mockito.mock(ValidatorFactory.class), false);
      DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
      assertEquals(24, panel.getMinSdk());
      assertNull(myDialog.getMinSdkUpdater().getPendingPromise());
      panel.init(Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK")));
      panel.updateAll();
      assertEquals(LocaleWarning.NONE, panel.getDisplayedLocaleWarning());
    });
  }

  @Test
  public void testConstructionResolvesMinSdkOnce() {
    // Model-backed facet resolves minSdk once synchronously from AndroidModel without touching
    // StudioAndroidModuleInfo on the EDT.
    AndroidFacet lib24ResFacet = Objects.requireNonNull(AndroidFacet.getInstance(myLib24ResDirectory));
    AndroidModuleInfo originalLib24Info = StudioAndroidModuleInfo.getInstance(lib24ResFacet);
    AtomicInteger modelBackedInfoCalls = new AtomicInteger();
    StudioAndroidModuleInfo.setInstanceForTest(
      lib24ResFacet, countingModuleInfoWithMinSdk(new AndroidVersion(24), modelBackedInfoCalls));
    try {
      ApplicationManager.getApplication().invokeAndWait(() -> {
        myDialog = new CreateResourceDirectoryDialog(
          myProjectRule.getProject(), myLib24Module, null, myLib24ResDirectory, null, Mockito.mock(ValidatorFactory.class), false);
        assertEquals(1, myDialog.getMinSdkUpdater().getUpdateCount());
        assertEquals(24, myDialog.getDeviceConfiguratorPanel().getMinSdk());
        assertNull(myDialog.getMinSdkUpdater().getPendingPromise());
        assertEquals(0, modelBackedInfoCalls.get());
      });
    }
    finally {
      StudioAndroidModuleInfo.setInstanceForTest(lib24ResFacet, originalLib24Info);
    }
  }

  @Test
  public void testResDirectoryFacetTakesPrecedenceOverModuleFacet() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      // Root module (:) has minSdk 16, while myLib24ResDirectory belongs to :lib24 (minSdk 24).
      myDialog = new CreateResourceDirectoryDialog(
        myProjectRule.getProject(), myProjectRule.getModule(), null, myLib24ResDirectory, null, Mockito.mock(ValidatorFactory.class), false);
      assertEquals(24, myDialog.getDeviceConfiguratorPanel().getMinSdk());
    });
  }

  @Test
  public void testDefaultMinSdkResolvesToUnknownMinSdk() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      myDialog = new CreateResourceDirectoryDialog(
        myProjectRule.getProject(), myLibDefaultModule, null, null, null, Mockito.mock(ValidatorFactory.class), false);
      DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
      panel.init(Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK")));
      panel.updateAll();
      LocaleWarning warning = panel.getDisplayedLocaleWarning();
      assertEquals(LocaleWarning.Kind.WARNING, warning.kind());
      assertFalse(warning.message().contains("minSdk is 1"));
    });
  }

  @Test
  public void testAsyncMinSdkFallbackUpdatesPanelOffEdt() throws Exception {
    // Temporarily attach an AndroidFacet to :plainjava (which has AndroidModel == null) so
    // CreateResourceDirectoryDialog exercises its end-to-end async MinSdkUpdater wiring.
    AndroidFacet addedFacet = WriteAction.computeAndWait(() -> {
      FacetManager facetManager = FacetManager.getInstance(myJavaModule);
      return facetManager.addFacet(AndroidFacet.getFacetType(), "Android", null);
    });
    CountDownLatch allowLookupToFinish = new CountDownLatch(1);
    try {
      CountDownLatch lookupStarted = new CountDownLatch(1);
      StudioAndroidModuleInfo mockStudioInfo = Mockito.mock(StudioAndroidModuleInfo.class);
      Mockito.when(mockStudioInfo.getMinSdkVersion()).thenAnswer(invocation -> {
        assertFalse(ApplicationManager.getApplication().isDispatchThread());
        lookupStarted.countDown();
        assertTrue(allowLookupToFinish.await(10, TimeUnit.SECONDS));
        return new AndroidVersion(24);
      });
      StudioAndroidModuleInfo.setInstanceForTest(addedFacet, mockStudioInfo);

      CancellablePromise<?>[] promiseHolder = new CancellablePromise<?>[1];
      ApplicationManager.getApplication().invokeAndWait(() -> {
        myDialog = new CreateResourceDirectoryDialog(
          myProjectRule.getProject(),
          myJavaModule,
          null,
          null,
          null,
          Mockito.mock(ValidatorFactory.class),
          false);
        DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
        assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, panel.getMinSdk());
        panel.init(Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK")));
        panel.updateAll();
        assertEquals(LocaleWarning.Kind.WARNING, panel.getDisplayedLocaleWarning().kind());
        promiseHolder[0] = myDialog.getMinSdkUpdater().getPendingPromise();
        assertNotNull("Expected CreateResourceDirectoryDialog to schedule off-EDT minSdk lookup", promiseHolder[0]);
      });

      assertTrue(lookupStarted.await(10, TimeUnit.SECONDS));
      allowLookupToFinish.countDown();
      assertEquals(Integer.valueOf(24), promiseHolder[0].blockingGet(10, TimeUnit.SECONDS));

      ApplicationManager.getApplication().invokeAndWait(() -> {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
        assertEquals(24, panel.getMinSdk());
        assertEquals(LocaleWarning.NONE, panel.getDisplayedLocaleWarning());
      });
    }
    finally {
      allowLookupToFinish.countDown();
      if (myDialog != null) {
        ApplicationManager.getApplication().invokeAndWait(() -> Disposer.dispose(myDialog.getDisposable()));
        myDialog = null;
      }
      WriteAction.runAndWait(() -> {
        ModifiableFacetModel model = FacetManager.getInstance(myJavaModule).createModifiableModel();
        model.removeFacet(addedFacet);
        model.commit();
      });
    }
  }

  @Test
  public void testNullModuleFallsBackToResDirectoryFacetMinSdk() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      myDialog = new CreateResourceDirectoryDialog(
        myProjectRule.getProject(), null, null, myLib24ResDirectory, null, Mockito.mock(ValidatorFactory.class), false);
      DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
      assertEquals(24, panel.getMinSdk());
      panel.init(Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK")));
      panel.updateAll();
      assertEquals(LocaleWarning.NONE, panel.getDisplayedLocaleWarning());
    });
  }

  @Test
  public void testNullModuleFallsBackToDataContextModuleMinSdk() {
    DataContext dataContext = SimpleDataContext.getSimpleContext(PlatformCoreDataKeys.MODULE, myLib24Module);
    ApplicationManager.getApplication().invokeAndWait(() -> {
      myDialog = new CreateResourceDirectoryDialog(
        myProjectRule.getProject(), null, null, null, dataContext, Mockito.mock(ValidatorFactory.class), false);
      DeviceConfiguratorPanel panel = myDialog.getDeviceConfiguratorPanel();
      assertEquals(24, panel.getMinSdk());
      panel.init(Objects.requireNonNull(FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK")));
      panel.updateAll();
      assertEquals(LocaleWarning.NONE, panel.getDisplayedLocaleWarning());
    });
  }

  @Test
  public void testNullModuleAndNullResDirectoryResolvesToUnknownMinSdk() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      myDialog = new CreateResourceDirectoryDialog(
        myProjectRule.getProject(), null, null, null, null, Mockito.mock(ValidatorFactory.class), false);
      assertEquals(DeviceConfiguratorPanel.UNKNOWN_MIN_SDK, myDialog.getDeviceConfiguratorPanel().getMinSdk());
    });
  }

  @Test
  public void testThreeArgBaseOverloadPreservesAswbContract() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      CreateResourceDirectoryDialogBase base = new CreateResourceDirectoryDialogBase(myProjectRule.getProject()) {
        @Override
        public PsiElement[] getCreatedElements() {
          return PsiElement.EMPTY_ARRAY;
        }

        @Override
        protected JComponent createCenterPanel() {
          return null;
        }
      };
      try {
        JComboBox<ResourceFolderType> typeCombo = new JComboBox<>(new ResourceFolderType[] {ResourceFolderType.VALUES});
        JTextField dirField = new JTextField();
        JBLabel errorLabel = new JBLabel();
        // Exact 3-arg signature & parameter order invoked by ASwB BlazeCreateResourceDirectoryDialog
        DeviceConfiguratorPanel panel = base.setupDeviceConfigurationPanel(typeCombo, dirField, errorLabel);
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
