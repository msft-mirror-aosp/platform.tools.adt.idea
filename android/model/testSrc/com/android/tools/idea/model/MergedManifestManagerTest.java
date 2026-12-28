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

import static com.android.SdkConstants.FN_ANDROID_MANIFEST_XML;
import static com.android.resources.ScreenSize.LARGE;
import static com.android.resources.ScreenSize.NORMAL;
import static com.android.resources.ScreenSize.XLARGE;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.hasItem;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.not;

import com.android.ide.common.rendering.api.ResourceValue;
import com.android.ide.common.xml.XmlFormatPreferences;
import com.android.ide.common.xml.XmlFormatStyle;
import com.android.ide.common.xml.XmlPrettyPrinter;
import com.android.manifmerger.ManifestSystemProperty;
import com.android.manifmerger.MergingReport;
import com.android.resources.ResourceType;
import com.android.sdklib.AndroidVersion;
import com.android.sdklib.BuildToolInfo;
import com.android.sdklib.IAndroidTarget;
import com.android.sdklib.OptionalLibrary;
import com.android.tools.dom.ActivityAttributesSnapshot;
import com.android.tools.idea.projectsystem.ManifestOverrides;
import com.android.tools.idea.projectsystem.TestProjectSystem;
import com.android.tools.idea.res.IdeResourcesUtil;
import com.android.tools.lint.checks.PermissionHolder;
import com.android.utils.concurrency.AsyncSupplier;
import com.google.common.collect.ImmutableMap;
import com.google.common.util.concurrent.Futures;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.Clock;
import com.intellij.openapi.vfs.VirtualFile;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.intellij.lang.annotations.Language;
import org.jetbrains.android.AndroidTestCase;
import org.jetbrains.annotations.NotNull;
import org.w3c.dom.Document;

@SuppressWarnings("javadoc")
public class MergedManifestManagerTest extends AndroidTestCase {
  private static final String MISSING_PACKAGE_ERROR = "manifest:package attribute is not declared";
  private static final String MISSING_EXPORTED_ERROR = "android:exported needs to be explicitly specified for element <activity#";
  private static final String MISSING_NAME_ERROR = "Missing 'name' key attribute on element activity";

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    MergedManifestModificationListener.ensureSubscribed(myFixture.getProject());
  }

  @Override
  protected void tearDown() throws Exception {
    try {
      Clock.reset();
    } finally {
      super.tearDown();
    }

  }

  public void testDuplicateActivities() throws Exception {
    MergedManifestSnapshot manifest = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                    "    package='com.android.unittest'>\n" +
                                                    "    <application\n" +
                                                    "        android:label='@string/app_name'\n" +
                                                    "        android:name='.app.TestApp' android:icon='@drawable/app_icon'>\n" +
                                                    "\n" +
                                                    "        <activity\n" +
                                                    "            android:name='.MainActivity'/>\n" +
                                                    "\n" +
                                                        "        <activity\n" +
                                                        "            android:name='.MainActivity'/>\n" +
                                                    "    </application>\n" +
                                                    "</manifest>\n" +
                                                    "");
    assertNotNull(manifest.findActivity("com.android.unittest.MainActivity"));
  }

  public void testGetActivityThemes1() throws Exception {
    MergedManifestSnapshot info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                   "    package='com.android.unittest'>\n" +
                                                   "    <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='4'/>\n" +
                                                   "</manifest>\n");
    Map<String, ActivityAttributesSnapshot> map = info.getActivityAttributesMap();
    assertEquals(map.toString(), 0, map.size());
    assertEquals("com.android.unittest", info.getPackage());
    assertEquals("Theme", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, NORMAL, null)));
    assertEquals("@android:style/Theme", info.getDefaultTheme(null, null, null));
    assertEquals("Theme", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, XLARGE, null)));
  }

  public void testGetActivityThemes2() throws Exception {
    MergedManifestSnapshot info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                   "    package='com.android.unittest'>\n" +
                                                   "    <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='11'/>\n" +
                                                   "</manifest>\n");
    Map<String, ActivityAttributesSnapshot> map = info.getActivityAttributesMap();
    assertEquals(map.toString(), 0, map.size());
    assertEquals("com.android.unittest", info.getPackage());
    assertEquals("Theme.Holo", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, XLARGE, null)));
    assertEquals("Theme", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, LARGE, null)));
  }

  public void testGetActivityThemes3() throws Exception {
    MergedManifestSnapshot info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                   "    package='com.android.unittest'>\n" +
                                                   "    <uses-sdk android:minSdkVersion='11'/>\n" +
                                                   "</manifest>\n");
    Map<String, ActivityAttributesSnapshot> map = info.getActivityAttributesMap();
    assertEquals(map.toString(), 0, map.size());
    assertEquals("com.android.unittest", info.getPackage());
    assertEquals("Theme.Holo", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, XLARGE, null)));
    assertEquals("Theme", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, NORMAL, null)));
  }

  public void testGetActivityThemes4() throws Exception {
    MergedManifestSnapshot info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                   "    package='com.android.unittest'>\n" +
                                                   "    <application\n" +
                                                   "        android:label='@string/app_name'\n" +
                                                   "        android:name='.app.TestApp' android:icon='@drawable/app_icon'>\n" +
                                                   "\n" +
                                                   "        <activity\n" +
                                                   "            android:name='.prefs.PrefsActivity'\n" +
                                                   "            android:label='@string/prefs_title' />\n" +
                                                   "\n" +
                                                   "        <activity\n" +
                                                   "            android:name='.app.IntroActivity'\n" +
                                                   "            android:label='@string/intro_title'\n" +
                                                   "            android:theme='@android:style/Theme.Dialog' />\n" +
                                                   "    </application>\n" +
                                                   "    <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='4'/>\n" +
                                                   "</manifest>\n" +
                                                   "");
    assertEquals("com.android.unittest", info.getPackage());
    assertEquals("Theme", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, XLARGE, null)));

    Map<String, ActivityAttributesSnapshot> map = info.getActivityAttributesMap();
    assertEquals(map.toString(), 2, map.size());
    assertNull(map.get("com.android.unittest.prefs.PrefsActivity").getTheme());
    assertEquals("@android:style/Theme.Dialog", map.get("com.android.unittest.app.IntroActivity").getTheme());
  }

  public void testGetActivityThemes5() throws Exception {
    MergedManifestSnapshot info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                   "    package='com.android.unittest'>\n" +
                                                   "    <application\n" +
                                                   "        android:label='@string/app_name'\n" +
                                                   "        android:theme='@style/NoBackground'\n" +
                                                   "        android:name='.app.TestApp' android:icon='@drawable/app_icon'>\n" +
                                                   "\n" +
                                                   "        <activity\n" +
                                                   "            android:name='.prefs.PrefsActivity'\n" +
                                                   "            android:label='@string/prefs_title' />\n" +
                                                   "\n" +
                                                   "        <activity\n" +
                                                   "            android:name='.app.IntroActivity'\n" +
                                                   "            android:label='@string/intro_title'\n" +
                                                   "            android:theme='@android:style/Theme.Dialog' />\n" +
                                                   "    </application>\n" +
                                                   "    <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='4'/>\n" +
                                                   "</manifest>\n" +
                                                   "");

    assertEquals("@style/NoBackground", info.getDefaultTheme(null, XLARGE, null));
    assertEquals("@style/NoBackground", info.getDefaultTheme(null, NORMAL, null));
    assertEquals("NoBackground", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, NORMAL, null)));

    Map<String, ActivityAttributesSnapshot> map = info.getActivityAttributesMap();
    assertEquals(map.toString(), 2, map.size());
    assertNull(map.get("com.android.unittest.prefs.PrefsActivity").getTheme());
    assertEquals("@android:style/Theme.Dialog", map.get("com.android.unittest.app.IntroActivity").getTheme());
  }

  public void testGetActivityThemes6() throws Exception {
    // Ensures that when the *rendering* target is less than version 11, we don't
    // use Holo even though the manifest SDK version calls for it.
    MergedManifestSnapshot info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                   "    package='com.android.unittest'>\n" +
                                                   "    <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='11'/>\n" +
                                                   "</manifest>\n");
    Map<String, ActivityAttributesSnapshot> map = info.getActivityAttributesMap();
    assertEquals(map.toString(), 0, map.size());
    assertEquals("com.android.unittest", info.getPackage());
    assertEquals("Theme.Holo", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, XLARGE, null)));

    // Here's the check
    IAndroidTarget olderVersion = new TestAndroidTarget(4);
    assertEquals("Theme", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(olderVersion, XLARGE, null)));

  }

  public void testGetApplicationLabelAndIcon() throws Exception {
    MergedManifestSnapshot info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                   "    package='com.android.unittest'>\n" +
                                                   "    <application android:icon=\"@drawable/icon\"\n" +
                                                   "                 android:label=\"@string/app_name\">\n" +
                                                   "    </application>\n" +
                                                   "" +
                                                   "</manifest>\n");
    Map<String, ActivityAttributesSnapshot> map = info.getActivityAttributesMap();
    assertEquals(map.toString(), 0, map.size());
    assertEquals("com.android.unittest", info.getPackage());

    assertEquals("Theme", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, NORMAL, null)));
    ResourceValue appIcon = info.getApplicationIcon();
    assertNotNull(appIcon);
    assertEquals(ResourceType.DRAWABLE, appIcon.getResourceType());
    assertEquals("@drawable/icon", appIcon.getValue());
    ResourceValue appLabel = info.getApplicationLabel();
    assertNotNull(appLabel);
    assertEquals(ResourceType.STRING, appLabel.getResourceType());
    assertEquals("@string/app_name", appLabel.getValue());
  }

  public void testGetApplicationNoLabelOrIcon() throws Exception {
    MergedManifestSnapshot info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                   "    package='com.android.unittest'>\n" +
                                                   "    <application>\n" +
                                                   "    </application>\n" +
                                                   "" +
                                                   "</manifest>\n");
    Map<String, ActivityAttributesSnapshot> map = info.getActivityAttributesMap();
    assertEquals(map.toString(), 0, map.size());
    assertEquals("com.android.unittest", info.getPackage());

    assertEquals("Theme", IdeResourcesUtil.styleToTheme(info.getDefaultTheme(null, NORMAL, null)));
    assertNull(info.getApplicationIcon());
    assertNull(info.getApplicationLabel());
  }

  private void updateManifestContents(String manifestContents) {
    final VirtualFile manifest = myFixture.findFileInTempDir(FN_ANDROID_MANIFEST_XML);
    ApplicationManager.getApplication().runWriteAction(new Runnable() {
      @Override
      public void run() {
        if (manifest != null) {
          try {
            manifest.delete(this);
          }
          catch (IOException e) {
            fail("Could not delete manifest");
          }
        }
      }
    });

    myFixture.addFileToProject(FN_ANDROID_MANIFEST_XML, manifestContents);
  }

  private MergedManifestSnapshot getMergedManifest(String manifestContents) throws Exception {
    updateManifestContents(manifestContents);
    return MergedManifestManager.getMergedManifest(myModule).get();
  }

  @SuppressWarnings("SpellCheckingInspection")
  public void testGetMinSdkVersionName() throws Exception {
    MergedManifestSnapshot info;

    info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                             "    package='com.android.unittest'>\n" +
                             "    <uses-sdk android:minSdkVersion='3' android:targetSdkVersion='4'/>\n" +
                             "</manifest>\n");
    assertEquals(3, info.getMinSdkVersion().getApiLevel());
    assertEquals("3", info.getMinSdkVersion().getApiString());
    assertEquals(4, info.getTargetSdkVersion().getApiLevel());
    assertNull(info.getMinSdkVersion().getCodename());

    info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                             "    package='com.android.unittest'>\n" +
                             "    <uses-sdk android:targetSdkVersion='4'/>\n" +
                             "</manifest>\n");
    assertEquals("1", info.getMinSdkVersion().getApiString());
    assertEquals(1, info.getMinSdkVersion().getApiLevel());
    assertEquals(4, info.getTargetSdkVersion().getApiLevel());
    assertNull(info.getMinSdkVersion().getCodename());

    info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                             "    package='com.android.unittest'>\n" +
                             "    <uses-sdk android:minSdkVersion='JellyBean' />\n" +
                             "</manifest>\n");
    assertEquals("JellyBean", info.getMinSdkVersion().getApiString());
    assertEquals("JellyBean", info.getMinSdkVersion().getCodename());
  }

  public void testGetPermissionHolder() throws Exception {
    MergedManifestSnapshot info = getMergedManifest("<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                   "    package='com.android.unittest'>\n" +
                                                   "    <uses-sdk android:minSdkVersion='9' android:targetSdkVersion='24'/>\n" +
                                                   "    <uses-permission android:name=\"android.permission.BLUETOOTH\" />\n" +
                                                   "    <uses-permission\n" +
                                                   "        android:name=\"android.permission.WRITE_EXTERNAL_STORAGE\" />\n" +
                                                   "    <permission\n" +
                                                   "        android:name=\"com.android.unittest.permission.DEADLY\"\n" +
                                                   "        android:protectionLevel=\"dangerous\" />\n" +
                                                   "</manifest>\n");

    PermissionHolder permissionHolder = info.getPermissionHolder();
    assertNotNull(permissionHolder);
    assertTrue(permissionHolder.hasPermission("android.permission.BLUETOOTH"));
    assertTrue(permissionHolder.hasPermission("android.permission.WRITE_EXTERNAL_STORAGE"));
    assertTrue(permissionHolder.isRevocable("com.android.unittest.permission.DEADLY"));
  }

  public void testCaching() throws Exception {
    @Language("xml")
    final String originalContent = "<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                     "    package='com.android.unittest'>\n" +
                                     "    <uses-sdk android:minSdkVersion='9' android:targetSdkVersion='24'/>\n" +
                                     "    <uses-permission android:name=\"android.permission.BLUETOOTH\" />\n" +
                                     "    <uses-permission\n" +
                                     "        android:name=\"android.permission.WRITE_EXTERNAL_STORAGE\" />\n" +
                                     "    <permission\n" +
                                     "        android:name=\"com.android.unittest.permission.DEADLY\"\n" +
                                     "        android:protectionLevel=\"dangerous\" />\n" +
                                     "</manifest>\n";
    updateManifestContents(originalContent);
    AsyncSupplier<MergedManifestSnapshot> supplier = MergedManifestManager.getMergedManifestSupplier(myModule);

    // We've never loaded a snapshot so that must return null
    assertNull(supplier.getNow());

    assertSame(Futures.getUnchecked(supplier.get()), supplier.getNow());
    assertEquals("com.android.unittest", supplier.getNow().getPackage());

    // Since the file has changed, we should get a new snapshot.
    updateManifestContents(originalContent.replace("unittest", "unittest2"));
    assertSame(Futures.getUnchecked(supplier.get()), supplier.getNow());
    assertEquals("com.android.unittest2", supplier.getNow().getPackage());
  }

  public void testUnparsableManifest() throws Exception {
    @Language("xml") final String originalContent = "<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                    "    <uses-sdk android:minSdkVersion='9' android:targetSdkVersion='24'/>\n" +
                                                    "    <uses-permission android:name=\"android.permission.BLUETOOTH\" />\n" +
                                                    "    <uses-permission\n" +
                                                    "        android:name=\"android.permission.WRITE_EXTERNAL_STORAGE\" />\n" +
                                                    "    <permission\n" +
                                                    "        android:name=\"com.android.unittest.permission.DEADLY\"\n" +
                                                    "        android:protectionLevel=\"dangerous\" />\n" +
                                                    "</manifest>\n";
    updateManifestContents(originalContent);
    AsyncSupplier<MergedManifestSnapshot> supplier = MergedManifestManager.getMergedManifestSupplier(myModule);

    MergedManifestSnapshot snapshot = supplier.get().get();
    assertNotNull(snapshot);
    assertNotNull(snapshot.getException());
    assertThat(snapshot.getException().getClass().getName(), containsString("MergedManifestException$ParsingError"));
    assertNull(snapshot.getPackage());
    assertNull(snapshot.getDocument());
  }

  public void testUnparsableApplicationManifest() throws Exception {
    @Language("xml") final String originalContent = "<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                                    "  package='com.example' android:enabled='true'>\n" +
                                                    "  <application android:theme='@style/Theme.AppCompat' android:debuggable='true'>\n" +
                                                    "    <  > />" +
                                                    "</manifest>";
    updateManifestContents(originalContent);
    AsyncSupplier<MergedManifestSnapshot> supplier = MergedManifestManager.getMergedManifestSupplier(myModule);

    MergedManifestSnapshot snapshot = supplier.get().get();
    assertNotNull(snapshot);
    assertNotNull(snapshot.getException());
    // still want MergedManifestException to be internal class so compare names here
    assertThat(snapshot.getException().getClass().getName(), containsString("MergedManifestException$ParsingError"));
    assertNull(snapshot.getPackage());
    assertNull(snapshot.getDocument());
  }

  public void testMissingAttributeApplicationManifest() throws Exception {
    @Language("xml") final String originalContent = "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n" +
                                                    // missing package
                                                    "    <application android:label=\"MinApp\">\n" +
                                                    "        <activity android:name=\".MainActivity\" android:exported=\"true\">\n" +
                                                    "            <intent-filter>\n" +
                                                    "                <action android:name=\"android.intent.action.MAIN\" />\n" +
                                                    "                <category android:name=\"android.intent.category.LAUNCHER\" />\n" +
                                                    "            </intent-filter>\n" +
                                                    "        </activity>\n" +
                                                    "    </application>\n" +
                                                    "</manifest>";
    updateManifestContents(originalContent);
    AsyncSupplier<MergedManifestSnapshot> supplier = MergedManifestManager.getMergedManifestSupplier(myModule);

    MergedManifestSnapshot snapshot = supplier.get().get();
    assertNotNull(snapshot);
    assertThat(snapshot.getException(), instanceOf(MergedManifestException.MissingAttribute.class));
    assertThat(snapshot.getException().getMessage(), containsString("Element \"manifest\" missing attribute \"package\""));

    assertNull(snapshot.getPackage());
    assertNull(snapshot.getDocument());
    assertFalse(snapshot.isValid());
    // The manifest merger's error for the missing package is preserved so that it can be shown in the Merged Manifest editor.
    List<String> errors = getErrorMessages(snapshot);
    assertThat(errors.toString(), errors, hasItem(containsString(MISSING_PACKAGE_ERROR)));
  }

  public void testMissingAttributeApplicationManifestPreservesMergeErrors() throws Exception {
    @Language("xml") final String contentWithoutPackage = "<manifest xmlns:android='http://schemas.android.com/apk/res/android'>\n" +
                                                          // missing package
                                                          "    <uses-sdk android:minSdkVersion='21' android:targetSdkVersion='31' />\n" +
                                                          "    <application android:label='MinApp'>\n" +
                                                          // missing android:exported
                                                          "        <activity android:name='.MainActivity'>\n" +
                                                          "            <intent-filter>\n" +
                                                          "                <action android:name='android.intent.action.MAIN' />\n" +
                                                          "                <category android:name='android.intent.category.LAUNCHER' />\n" +
                                                          "            </intent-filter>\n" +
                                                          "        </activity>\n" +
                                                          // missing android:name
                                                          "        <activity />\n" +
                                                          "    </application>\n" +
                                                          "</manifest>\n";
    updateManifestContents(contentWithoutPackage);
    AsyncSupplier<MergedManifestSnapshot> supplier = MergedManifestManager.getMergedManifestSupplier(myModule);

    MergedManifestSnapshot snapshot = supplier.get().get();
    assertThat(snapshot.getException(), instanceOf(MergedManifestException.MissingAttribute.class));
    assertNull(snapshot.getPackage());
    assertNull(snapshot.getDocument());
    assertFalse(snapshot.isValid());
    // The manifest merger's errors are preserved so that they can be shown in the Merged Manifest editor.
    List<String> errors = getErrorMessages(snapshot);
    assertThat(errors.toString(), errors, hasItem(containsString(MISSING_PACKAGE_ERROR)));
    assertThat(errors.toString(), errors, hasItem(containsString(MISSING_EXPORTED_ERROR)));
    assertThat(errors.toString(), errors, hasItem(containsString(MISSING_NAME_ERROR)));

    // Once the package is added back, a new valid snapshot is computed with the remaining merger errors.
    updateManifestContents(contentWithoutPackage.replace("<manifest ", "<manifest package='com.android.unittest' "));
    MergedManifestSnapshot fixedSnapshot = supplier.get().get();
    assertNotSame(snapshot, fixedSnapshot);
    assertSame(fixedSnapshot, supplier.getNow());
    assertNull(fixedSnapshot.getException());
    assertTrue(fixedSnapshot.isValid());
    assertEquals("com.android.unittest", fixedSnapshot.getPackage());
    assertNotNull(fixedSnapshot.getDocument());
    errors = getErrorMessages(fixedSnapshot);
    assertThat(errors.toString(), errors, not(hasItem(containsString(MISSING_PACKAGE_ERROR))));
    assertThat(errors.toString(), errors, hasItem(containsString(MISSING_EXPORTED_ERROR)));
    assertThat(errors.toString(), errors, hasItem(containsString(MISSING_NAME_ERROR)));
  }

  public void testEmptySnapshotForMissingElementPreservesMergeErrors() throws Exception {
    updateManifestContents("<manifest xmlns:android='http://schemas.android.com/apk/res/android'>\n" +
                           "    <application android:label='MinApp'>\n" +
                           "        <activity />\n" +
                           "    </application>\n" +
                           "</manifest>\n");
    MergedManifestInfo info = ReadAction.compute(
      () -> MergedManifestInfo.create(myFacet, module -> { throw new IllegalStateException("recursively called"); }));
    assertNotNull(info.getXmlDocument());

    MergedManifestException exception = new MergedManifestException.MissingElement("manifest", info);
    assertThat(exception.getMessage(), containsString("Missing element \"manifest\"\n"));
    assertThat(exception.getMessage(), containsString("<manifest"));
    // The exception keeps only the merger's logging records, not the MergedManifestInfo.
    assertEquals(info.getLoggingRecords(), exception.getLoggingRecords());

    MergedManifestSnapshot snapshot = MergedManifestSnapshotFactory.createEmptyMergedManifestSnapshot(myModule, myFacet, exception);

    assertSame(exception, snapshot.getException());
    assertNull(snapshot.getPackage());
    assertNull(snapshot.getDocument());
    assertFalse(snapshot.isValid());
    assertEquals(info.getLoggingRecords(), snapshot.getLoggingRecords());
    List<String> errors = getErrorMessages(snapshot);
    assertThat(errors.toString(), errors, hasItem(containsString(MISSING_NAME_ERROR)));
    // Like other empty snapshots, it is never considered up to date, so it is recomputed on the next request.
    assertFalse(ReadAction.compute(() -> MergedManifestManager.getInstance(myModule).getSupplier().snapshotUpToDate(snapshot)));

    // Without a facet there is no MergedManifestInfo to hold the records, as for any other empty snapshot.
    MergedManifestSnapshot snapshotWithoutFacet = MergedManifestSnapshotFactory.createEmptyMergedManifestSnapshot(myModule, null, exception);
    assertSame(exception, snapshotWithoutFacet.getException());
    assertNull(snapshotWithoutFacet.getDocument());
    assertFalse(snapshotWithoutFacet.isValid());
    assertEmpty(snapshotWithoutFacet.getLoggingRecords());
  }

  public void testMissingElementMessageWithoutDocument() {
    MergedManifestInfo info = ReadAction.compute(() -> MergedManifestInfo.createEmpty(myFacet));
    assertNull(info.getXmlDocument());

    MergedManifestException exception = new MergedManifestException.MissingElement("manifest", info);

    assertEquals("Error parsing the merged manifest for module \"" + myModule.getName() + "\": Missing element \"manifest\"",
                 exception.getMessage());
  }

  public void testMissingPrimaryManifestDoesNotRecordOrLogMissingElement() throws Exception {
    // Regression test for b/594591434: modules without an AndroidManifest.xml (e.g. KMP androidMain)
    // should return an empty snapshot without throwing/logging MergedManifestException$MissingElement.
    final VirtualFile manifest = myFixture.findFileInTempDir(FN_ANDROID_MANIFEST_XML);
    assertNotNull(manifest);
    ApplicationManager.getApplication().runWriteAction(() -> {
      try {
        manifest.delete(this);
      }
      catch (IOException e) {
        fail("Could not delete manifest");
      }
    });

    Logger logger = Logger.getLogger("#" + MergedManifestManager.class.getName());
    List<Throwable> loggedThrowables = Collections.synchronizedList(new ArrayList<>());
    Handler handler = new Handler() {
      @Override
      public void publish(LogRecord record) {
        if (record.getThrown() != null) {
          loggedThrowables.add(record.getThrown());
        }
      }

      @Override
      public void flush() {}

      @Override
      public void close() {}
    };
    logger.addHandler(handler);
    MergedManifestSnapshot snapshot;
    try {
      snapshot = MergedManifestManager.getMergedManifestSupplier(myModule).get().get();
    }
    finally {
      logger.removeHandler(handler);
    }

    assertNotNull(snapshot);
    assertNull(snapshot.getDocument());
    assertNull("Expected no exception when primary manifest is absent, got: " + snapshot.getException(),
               snapshot.getException());
    assertEmpty(loggedThrowables);
  }

  public void testEmptySnapshotWithoutMergeResultHasNoLoggingRecords() throws Exception {
    updateManifestContents("<manifest xmlns:android='http://schemas.android.com/apk/res/android' package='com.android.unittest' />\n");
    List<Exception> exceptions = new ArrayList<>();
    exceptions.add(null);
    exceptions.add(new IllegalStateException("not a MergedManifestException"));
    exceptions.add(new MergedManifestException.MergingError(myModule, new IllegalStateException("merge failed")));
    exceptions.add(new MergedManifestException.ParsingError(new IllegalStateException("parsing failed")));

    for (Exception exception : exceptions) {
      MergedManifestSnapshot snapshot = MergedManifestSnapshotFactory.createEmptyMergedManifestSnapshot(myModule, myFacet, exception);
      assertSame(exception, snapshot.getException());
      assertNull(snapshot.getPackage());
      assertNull(snapshot.getDocument());
      assertFalse(snapshot.isValid());
      assertEmpty(snapshot.getLoggingRecords());
    }
  }

  @NotNull
  private static List<String> getErrorMessages(@NotNull MergedManifestSnapshot snapshot) {
    List<String> errors = new ArrayList<>();
    for (MergingReport.Record record : snapshot.getLoggingRecords()) {
      if (record.getSeverity() == MergingReport.Record.Severity.ERROR) {
        errors.add(record.getMessage());
      }
    }
    return errors;
  }

  public void testActivityWithMissingName() throws Exception {
    checkActivityWithInvalidNameIsSkipped("<activity />");
  }

  public void testActivityWithEmptyName() throws Exception {
    checkActivityWithInvalidNameIsSkipped("<activity android:name='' />");
  }

  /**
   * Checks that an {@code <activity>} with an invalid {@code android:name} does not cause the merged manifest snapshot to be
   * discarded: the partial merged document, the valid activity and the manifest merger's error must all be preserved.
   */
  private void checkActivityWithInvalidNameIsSkipped(@NotNull String invalidActivity) throws Exception {
    @Language("xml")
    final String originalContent = "<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                   "    package='com.android.unittest'>\n" +
                                   "    <application android:label='MinApp'>\n" +
                                   "        <activity android:name='.MainActivity' android:exported='true'>\n" +
                                   "            <intent-filter>\n" +
                                   "                <action android:name='android.intent.action.MAIN' />\n" +
                                   "                <category android:name='android.intent.category.LAUNCHER' />\n" +
                                   "            </intent-filter>\n" +
                                   "        </activity>\n" +
                                   "        " + invalidActivity + "\n" +
                                   "    </application>\n" +
                                   "</manifest>\n";
    updateManifestContents(originalContent);
    AsyncSupplier<MergedManifestSnapshot> supplier = MergedManifestManager.getMergedManifestSupplier(myModule);

    MergedManifestSnapshot snapshot = supplier.get().get();
    assertNotNull(snapshot);
    assertNull(snapshot.getException());
    assertEquals("com.android.unittest", snapshot.getPackage());
    Document document = snapshot.getDocument();
    assertNotNull(document);
    // The invalid activity is still part of the merged document shown in the Merged Manifest editor.
    assertEquals(2, document.getElementsByTagName("activity").getLength());

    // Only the valid activity is exposed through activities and activityAttributesMap.
    Map<String, ActivityAttributesSnapshot> map = snapshot.getActivityAttributesMap();
    assertEquals(map.toString(), Collections.singleton("com.android.unittest.MainActivity"), map.keySet());
    assertEquals(1, snapshot.getActivities().size());
    assertNotNull(snapshot.findActivity("com.android.unittest.MainActivity"));

    // The manifest merger's error for the missing name is preserved.
    List<String> errors = new ArrayList<>();
    for (MergingReport.Record record : snapshot.getLoggingRecords()) {
      if (record.getSeverity() == MergingReport.Record.Severity.ERROR) {
        errors.add(record.getMessage());
      }
    }
    assertTrue(errors.toString(),
               errors.stream().anyMatch(message -> message.contains("Missing 'name' key attribute on element activity")));
  }

  public void testCachingWithBadManifest() throws Exception {
    @Language("xml")
    final String originalContent = "<manifest xmlns:android='http://schemas.android.com/apk/res/android'\n" +
                                   " $placeholder$ " +
                                   "    <uses-sdk android:minSdkVersion='9' android:targetSdkVersion='24'/>\n" +
                                   "    <uses-permission android:name=\"android.permission.BLUETOOTH\" />\n" +
                                   "    <uses-permission\n" +
                                   "        android:name=\"android.permission.WRITE_EXTERNAL_STORAGE\" />\n" +
                                   "    <permission\n" +
                                   "        android:name=\"com.android.unittest.permission.DEADLY\"\n" +
                                   "        android:protectionLevel=\"dangerous\" />\n" +
                                   "</manifest>\n";
    updateManifestContents(originalContent);
    AsyncSupplier<MergedManifestSnapshot> supplier = MergedManifestManager.getMergedManifestSupplier(myModule);

    // We've never loaded a snapshot so that must return null
    assertNull(supplier.getNow());

    assertSame(Futures.getUnchecked(supplier.get()), supplier.getNow());
    assertNull(supplier.getNow().getPackage());
    assertEquals(supplier.getNow(), supplier.getNow()); // check that cache works for failed try
    assertFalse(supplier.getNow().isValid());
    assertNotNull(supplier.getNow().getException());


    // check failed to failed
    updateManifestContents(originalContent.replace("unittest", "unittest2"));
    assertSame(Futures.getUnchecked(supplier.get()), supplier.getNow());
    assertNull(supplier.getNow().getPackage());

    // check failed to merged
    updateManifestContents(originalContent.replace("$placeholder$", " package='com.android.unittest'>"));
    assertSame(Futures.getUnchecked(supplier.get()), supplier.getNow());
    assertEquals("com.android.unittest", supplier.getNow().getPackage());
    assertNull(supplier.getNow().getException());
  }

  public void testNamespaceAndApplicationIdFromProjectSystem() throws Exception {

    TestProjectSystem projectSystem = new TestProjectSystem(getProject());
    projectSystem.setNamespace("com.example.namespace.from.project.system");
    projectSystem.setManifestOverrides(new ManifestOverrides(ImmutableMap.of(
      ManifestSystemProperty.Document.PACKAGE, "com.example.application.id"
    ), ImmutableMap.of()));
    projectSystem.useInTests();

    @Language("xml")
    final String manifestWithoutPackageName = "<manifest xmlns:android='http://schemas.android.com/apk/res/android'>\n" +
                                   "    <uses-sdk android:minSdkVersion='9' android:targetSdkVersion='24'/>\n" +
                                  "        <activity\n" +
                                  "            android:name='.prefs.PrefsActivity'\n" +
                                  "            android:label='@string/prefs_title' />\n" +
                                   "</manifest>\n";
    updateManifestContents(manifestWithoutPackageName);
    AsyncSupplier<MergedManifestSnapshot> supplier = MergedManifestManager.getMergedManifestSupplier(myModule);

    // We've never loaded a snapshot so that must return null
    assertNull(supplier.getNow());

    // Once the snapshot is loaded it should be cached.
    assertSame(Futures.getUnchecked(supplier.get()), supplier.getNow());
    Document document = supplier.getNow().getDocument();
    assertNotNull(document);

    assertEquals(
      "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
      "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n" +
      "    package=\"com.example.application.id\" >\n" +
      "\n" +
      "    <uses-sdk\n" +
      "        android:minSdkVersion=\"9\"\n" +
      "        android:targetSdkVersion=\"24\" />\n" +
      "\n" +
      "    <activity\n" +
      "        android:name=\"com.example.namespace.from.project.system.prefs.PrefsActivity\"\n" +
      "        android:label=\"@string/prefs_title\" />\n" +
      "\n" +
      "    <application />\n" +
      "\n" +
      "</manifest>\n" +
      "",
      XmlPrettyPrinter.prettyPrint(document, XmlFormatPreferences.defaults(), XmlFormatStyle.get(document), "\n", true)
    );

    assertEquals("com.example.namespace.from.project.system", supplier.getNow().getPackage());
  }

  @SuppressWarnings("ConstantConditions")
  private static class TestAndroidTarget implements IAndroidTarget {
    private final int mApiLevel;

    TestAndroidTarget(int apiLevel) {
      mApiLevel = apiLevel;
    }

    @Override
    public boolean canRunOn(IAndroidTarget target) {
      return false;
    }

    @Override
    public String getClasspathName() {
      return null;
    }

    @Override
    public Path getDefaultSkin() {
      return null;
    }

    @Override
    public String getFullName() {
      return null;
    }

    @Override
    @NotNull
    public String getLocation() {
      throw new UnsupportedOperationException();
    }

    @Override
    public String getName() {
      return null;
    }

    @Override
    @NotNull
    public List<OptionalLibrary> getOptionalLibraries() {
      return Collections.emptyList();
    }

    @Override
    @NotNull
    public List<OptionalLibrary> getAdditionalLibraries() {
      return Collections.emptyList();
    }

    @Override
    public IAndroidTarget getParent() {
      return null;
    }

    @Override
    @NotNull
    public Path getPath(int pathId) {
      throw new UnsupportedOperationException();
    }

    @Override
    public BuildToolInfo getBuildToolInfo() {
      return null;
    }

    @Override
    public String[] getPlatformLibraries() {
      return null;
    }

    @Override
    public Map<String, String> getProperties() {
      return null;
    }

    @Override
    public String getProperty(String name) {
      return null;
    }

    @Override
    public int getRevision() {
      return 0;
    }

    @Override
    public List<Path> getSkins() {
      return null;
    }

    @Override
    public String getVendor() {
      return null;
    }

    @Override
    @NotNull
    public AndroidVersion getVersion() {
      return new AndroidVersion(mApiLevel, null);
    }

    @Override
    public String getVersionName() {
      return null;
    }

    @Override
    public String hashString() {
      return null;
    }

    @Override
    public boolean isPlatform() {
      return false;
    }

    @Override
    public int compareTo(@NotNull IAndroidTarget o) {
      return 0;
    }

    @Override
    public boolean hasRenderingLibrary() {
      return false;
    }

    @Override
    public String getShortClasspathName() {
      return null;
    }

    @Override
    @NotNull
    public List<String> getBootClasspath() {
      return new ArrayList<>();
    }
  }
}
