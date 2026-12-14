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
package org.jetbrains.android.uipreview;

import static com.android.ide.common.resources.configuration.LocaleQualifier.FAKE_VALUE;
import static org.jetbrains.android.uipreview.DeviceConfiguratorPanel.LocaleWarning;
import static org.jetbrains.android.uipreview.DeviceConfiguratorPanel.UNKNOWN_MIN_SDK;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.android.ide.common.resources.LocaleManager;
import com.android.ide.common.resources.configuration.FolderConfiguration;
import com.android.ide.common.resources.configuration.LocaleQualifier;
import com.android.resources.ResourceFolderType;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.testFramework.ApplicationRule;
import com.intellij.testFramework.EdtRule;
import com.intellij.testFramework.RunsInEdt;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.speedSearch.ListWithFilter;
import com.intellij.ui.speedSearch.SpeedSearch;
import com.intellij.ui.speedSearch.SpeedSearchSupply;
import java.util.ArrayList;
import java.util.List;
import javax.swing.ButtonModel;
import javax.swing.ComboBoxModel;
import javax.swing.JLabel;
import javax.swing.ListCellRenderer;
import javax.swing.ListModel;
import javax.swing.SwingUtilities;
import org.jetbrains.annotations.Nullable;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;

/**
 * Hermetic Swing/EDT tests for {@link DeviceConfiguratorPanel}'s {@code MyLocaleEditor}:
 * BCP 47 script/region selection, re-entrancy-safe {@code init}/{@code reset}, sequential reset
 * cleanup, Show All toggle preservation, hover/armed safety, empty-filter null-safety, SpeedSearch,
 * and dynamic {@code setMinSdk(int)} updates.
 */
@RunsInEdt
public final class DeviceConfiguratorPanelTest {
  @ClassRule
  public static final ApplicationRule app = new ApplicationRule();

  @Rule
  public final EdtRule edtRule = new EdtRule();

  private static final class TestDeviceConfiguratorPanel extends DeviceConfiguratorPanel {
    int applyEditorsCalls;
    String lastError;

    TestDeviceConfiguratorPanel() {
      super();
    }

    TestDeviceConfiguratorPanel(int minSdk) {
      super();
      setMinSdk(minSdk);
    }

    @Override
    public void applyEditors() {
      applyEditorsCalls++;
      try {
        doApplyEditors();
        lastError = null;
      }
      catch (InvalidOptionValueException e) {
        lastError = e.getMessage();
      }
    }
  }

  private static TestDeviceConfiguratorPanel createPanelWithLocaleQualifier(int minSdk) {
    TestDeviceConfiguratorPanel panel = new TestDeviceConfiguratorPanel(minSdk);
    FolderConfiguration config = new FolderConfiguration();
    config.setLocaleQualifier(new LocaleQualifier());
    panel.init(config);
    panel.updateAll();
    return panel;
  }

  private static void selectLanguage(DeviceConfiguratorPanel panel, String languageCode) {
    JBList<String> list = panel.getLocaleLanguageList();
    assertNotNull(list);
    ListModel<String> model = list.getModel();
    for (int i = 0; i < model.getSize(); i++) {
      if (languageCode.equals(model.getElementAt(i))) {
        list.setSelectedIndex(i);
        return;
      }
    }
    throw new AssertionError("Language not found in list: " + languageCode);
  }

  private static void selectScript(DeviceConfiguratorPanel panel, String scriptCode) {
    ComboBox<String> combo = panel.getLocaleScriptCombo();
    assertNotNull(combo);
    ComboBoxModel<String> model = combo.getModel();
    for (int i = 0; i < model.getSize(); i++) {
      if (scriptCode.equals(model.getElementAt(i))) {
        combo.setSelectedIndex(i);
        return;
      }
    }
    throw new AssertionError("Script not found in combo: " + scriptCode);
  }

  private static void selectRegion(DeviceConfiguratorPanel panel, String regionCode) {
    JBList<String> list = panel.getLocaleRegionList();
    assertNotNull(list);
    ListModel<String> model = list.getModel();
    for (int i = 0; i < model.getSize(); i++) {
      if (regionCode.equals(model.getElementAt(i))) {
        list.setSelectedIndex(i);
        return;
      }
    }
    throw new AssertionError("Region not found in list: " + regionCode);
  }

  private static void assertIsolatedLocaleSelection(
      String lang, @Nullable String script, @Nullable String region, String expectedFolder) {
    TestDeviceConfiguratorPanel panel = createPanelWithLocaleQualifier(24);
    selectLanguage(panel, lang);
    assertFalse("Show All Scripts should start unchecked for " + expectedFolder, panel.getLocaleShowAllScriptsCheckBox().isSelected());
    assertFalse("Show All Regions should start unchecked for " + expectedFolder, panel.getLocaleShowAllRegionsCheckBox().isSelected());
    if (script != null) {
      selectScript(panel, script);
    }
    if (region != null) {
      selectRegion(panel, region);
    }
    assertNull("Unexpected validation error for " + expectedFolder, panel.lastError);
    assertEquals(expectedFolder, panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));
  }

  @Test
  public void localeEditorDisplaysLocalizedScriptLabels() {
    TestDeviceConfiguratorPanel panel = createPanelWithLocaleQualifier(24);
    assertEquals("Show All Scripts", panel.getLocaleShowAllScriptsCheckBox().getText());
    Object labeledBy = panel.getLocaleScriptCombo().getClientProperty("labeledBy");
    assertTrue("Expected script combo to be labeled by a JLabel", labeledBy instanceof JLabel);
    assertEquals("Specific Script Only:", ((JLabel)labeledBy).getText());
  }

  @Test
  public void selectingTargetLocaleCombinationsProducesExpectedFolderNames() {
    assertIsolatedLocaleSelection("zh", "Hant", "HK", "values-b+zh+Hant+HK");
    assertIsolatedLocaleSelection("zh", "Hans", "SG", "values-b+zh+Hans+SG");
    assertIsolatedLocaleSelection("zh", "Hant", null, "values-b+zh+Hant");
    assertIsolatedLocaleSelection("zh", "Hans", null, "values-b+zh+Hans");
    assertIsolatedLocaleSelection("yue", null, "HK", "values-yue-rHK");
    assertIsolatedLocaleSelection("yue", "Hant", "HK", "values-b+yue+Hant+HK");
    assertIsolatedLocaleSelection("cmn", null, "CN", "values-cmn-rCN");
    assertIsolatedLocaleSelection("nan", null, "TW", "values-nan-rTW");
  }

  private static List<String> getScriptComboItems(DeviceConfiguratorPanel panel) {
    ComboBoxModel<String> model = panel.getLocaleScriptCombo().getModel();
    List<String> items = new ArrayList<>(model.getSize());
    for (int i = 0; i < model.getSize(); i++) {
      items.add(model.getElementAt(i));
    }
    return items;
  }

  @Test
  public void relevantScriptComboPreservesLikelyScriptOrder() {
    TestDeviceConfiguratorPanel panel = createPanelWithLocaleQualifier(24);

    selectLanguage(panel, "yue");
    assertEquals(List.of(FAKE_VALUE, "Hant", "Hans"), getScriptComboItems(panel));

    selectLanguage(panel, "uz");
    assertEquals(List.of(FAKE_VALUE, "Latn", "Arab", "Cyrl"), getScriptComboItems(panel));

    selectLanguage(panel, "pa");
    assertEquals(List.of(FAKE_VALUE, "Guru", "Arab"), getScriptComboItems(panel));

    panel.getLocaleShowAllScriptsCheckBox().doClick();
    List<String> expectedAll = new ArrayList<>();
    expectedAll.add(FAKE_VALUE);
    expectedAll.addAll(LocaleManager.getScriptCodes());
    assertEquals(expectedAll, getScriptComboItems(panel));
  }

  @Test
  public void initResetRoundTripsRelevantScriptedLocaleWithoutReentrancy() {
    TestDeviceConfiguratorPanel panel = new TestDeviceConfiguratorPanel(24);
    FolderConfiguration zhHantHk = FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK");
    assertNotNull(zhHantHk);
    panel.applyEditorsCalls = 0;
    panel.init(zhHantHk);
    // Re-entrancy guard must prevent any intermediate applyEditors() call during init/reset
    assertEquals(0, panel.applyEditorsCalls);
    assertEquals("zh", panel.getLocaleLanguageList().getSelectedValue());
    assertEquals("Hant", panel.getLocaleScriptCombo().getSelectedItem());
    assertEquals("HK", panel.getLocaleRegionList().getSelectedValue());
    assertFalse(panel.getLocaleShowAllScriptsCheckBox().isSelected());
    assertFalse(panel.getLocaleShowAllRegionsCheckBox().isSelected());
    panel.updateAll();
    assertEquals("values-b+zh+Hant+HK", panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));
  }

  @Test
  public void initResetAutoEnablesShowAllForNonRelevantScriptAndRegion() {
    TestDeviceConfiguratorPanel scriptPanel = new TestDeviceConfiguratorPanel(24);
    FolderConfiguration enCyrl = FolderConfiguration.getConfigForFolder("values-b+en+Cyrl");
    assertNotNull(enCyrl);
    scriptPanel.init(enCyrl);
    assertEquals(0, scriptPanel.applyEditorsCalls);
    assertTrue(scriptPanel.getLocaleShowAllScriptsCheckBox().isSelected());
    assertEquals("en", scriptPanel.getLocaleLanguageList().getSelectedValue());
    assertEquals("Cyrl", scriptPanel.getLocaleScriptCombo().getSelectedItem());
    scriptPanel.updateAll();
    assertEquals("values-b+en+Cyrl", scriptPanel.getConfiguration().getFolderName(ResourceFolderType.VALUES));

    TestDeviceConfiguratorPanel regionPanel = new TestDeviceConfiguratorPanel(24);
    FolderConfiguration zhUs = FolderConfiguration.getConfigForFolder("values-zh-rUS");
    assertNotNull(zhUs);
    regionPanel.init(zhUs);
    assertEquals(0, regionPanel.applyEditorsCalls);
    assertTrue(regionPanel.getLocaleShowAllRegionsCheckBox().isSelected());
    assertEquals("zh", regionPanel.getLocaleLanguageList().getSelectedValue());
    assertEquals("US", regionPanel.getLocaleRegionList().getSelectedValue());
    regionPanel.updateAll();
    assertEquals("values-zh-rUS", regionPanel.getConfiguration().getFolderName(ResourceFolderType.VALUES));
  }

  @Test
  public void initResetRetainsUnrecognizedScriptAndRegion() {
    TestDeviceConfiguratorPanel scriptPanel = new TestDeviceConfiguratorPanel(24);
    FolderConfiguration unknownScript = FolderConfiguration.getConfigForFolder("values-b+zh+Xxxx+HK");
    assertNotNull(unknownScript);
    scriptPanel.init(unknownScript);
    assertEquals(0, scriptPanel.applyEditorsCalls);
    assertTrue(scriptPanel.getLocaleShowAllScriptsCheckBox().isSelected());
    assertEquals("Xxxx", scriptPanel.getLocaleScriptCombo().getSelectedItem());
    assertEquals("HK", scriptPanel.getLocaleRegionList().getSelectedValue());
    scriptPanel.updateAll();
    assertEquals("values-b+zh+Xxxx+HK", scriptPanel.getConfiguration().getFolderName(ResourceFolderType.VALUES));

    TestDeviceConfiguratorPanel regionPanel = new TestDeviceConfiguratorPanel(24);
    FolderConfiguration unknownRegion = FolderConfiguration.getConfigForFolder("values-b+zh+Hant+999");
    assertNotNull(unknownRegion);
    regionPanel.init(unknownRegion);
    assertEquals(0, regionPanel.applyEditorsCalls);
    assertTrue(regionPanel.getLocaleShowAllRegionsCheckBox().isSelected());
    assertEquals("Hant", regionPanel.getLocaleScriptCombo().getSelectedItem());
    assertEquals("999", regionPanel.getLocaleRegionList().getSelectedValue());
    regionPanel.updateAll();
    assertEquals("values-b+zh+Hant+999", regionPanel.getConfiguration().getFolderName(ResourceFolderType.VALUES));
  }

  @Test
  public void sequentialResetsClearStaleLanguageAndResetActiveLanguageFilter() {
    TestDeviceConfiguratorPanel panel = new TestDeviceConfiguratorPanel(24);
    FolderConfiguration zhHantHk = FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK");
    assertNotNull(zhHantHk);

    // 1. Initialize with zh + Hant + HK
    panel.init(zhHantHk);
    assertEquals("zh", panel.getLocaleLanguageList().getSelectedValue());
    assertEquals("Hant", panel.getLocaleScriptCombo().getSelectedItem());
    assertEquals("HK", panel.getLocaleRegionList().getSelectedValue());

    // 2. Sequential reset to blank LocaleQualifier clears selection and does not retain "zh"
    FolderConfiguration blank = new FolderConfiguration();
    blank.setLocaleQualifier(new LocaleQualifier());
    panel.init(blank);
    assertNull(panel.getLocaleLanguageList().getSelectedValue());
    assertEquals(FAKE_VALUE, panel.getLocaleScriptCombo().getSelectedItem());
    assertNull(panel.getLocaleRegionList().getSelectedValue());
    assertFalse(panel.getLocaleWarningsLabel().isVisible());
    assertEquals(LocaleWarning.NONE, panel.getDisplayedLocaleWarning());
    panel.applyEditors();
    assertEquals("Select a language tag", panel.lastError);

    // 3. Re-select zh, then reset to FAKE_VALUE qualifier -> clears selection
    panel.init(zhHantHk);
    assertEquals("zh", panel.getLocaleLanguageList().getSelectedValue());
    FolderConfiguration fakeConfig = new FolderConfiguration();
    fakeConfig.setLocaleQualifier(new LocaleQualifier(FAKE_VALUE));
    panel.init(fakeConfig);
    assertNull(panel.getLocaleLanguageList().getSelectedValue());
    assertFalse(panel.getLocaleWarningsLabel().isVisible());

    // 4. Re-select zh, then reset to unrecognized languages (b+qaa+Latn, zho) -> clears selection
    //    AND keeps ListWithFilter's SpeedSearch predicate intact so type-to-filter keeps working.
    ListWithFilter<?> languagePane =
      (ListWithFilter<?>)SwingUtilities.getAncestorOfClass(ListWithFilter.class, panel.getLocaleLanguageList());
    assertNotNull(languagePane);
    SpeedSearch speedSearch = languagePane.getSpeedSearch();
    int unfilteredLanguageCount = panel.getLocaleLanguageList().getModel().getSize();
    for (String unknownFolder : new String[] {"values-b+qaa+Latn", "values-zho"}) {
      panel.init(zhHantHk);
      assertEquals("zh", panel.getLocaleLanguageList().getSelectedValue());
      FolderConfiguration unknownLang = FolderConfiguration.getConfigForFolder(unknownFolder);
      assertNotNull(unknownLang);
      panel.init(unknownLang);
      assertNull(panel.getLocaleLanguageList().getSelectedValue());
      panel.applyEditors();
      assertEquals("Select a language tag", panel.lastError);

      speedSearch.updatePattern("Cantonese");
      speedSearch.update();
      int filteredCount = panel.getLocaleLanguageList().getModel().getSize();
      assertTrue("SpeedSearch must still filter after reset(" + unknownFolder + ")",
                 filteredCount > 0 && filteredCount < unfilteredLanguageCount);
      speedSearch.reset();
      assertEquals(unfilteredLanguageCount, panel.getLocaleLanguageList().getModel().getSize());
    }

    // 5. Filter language list via SpeedSearch to hide "zh", then init(values-b+zh+Hant+HK) -> resets filter and locates "zh"
    speedSearch.updatePattern("Cantonese");
    speedSearch.update();
    assertTrue(panel.getLocaleLanguageList().getModel().getSize() < unfilteredLanguageCount);
    panel.init(zhHantHk);
    assertFalse(speedSearch.isHoldingFilter());
    assertEquals("zh", panel.getLocaleLanguageList().getSelectedValue());
    assertEquals("Hant", panel.getLocaleScriptCombo().getSelectedItem());
    assertEquals("HK", panel.getLocaleRegionList().getSelectedValue());
    panel.updateAll();
    assertEquals("values-b+zh+Hant+HK", panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));
  }

  @Test
  public void malformedRegionSubtagsDoNotEnterModelOrFailCellRenderer() {
    // Malformed 2- or 3-char region subtags accepted by LocaleQualifier.parseBcp47 must not be
    // added to regionModel (which would trigger AssertionError in LocaleManager.getRegionName).
    for (String malformedFolder : new String[] {
      "values-b+zh+Hant+12",
      "values-b+zh+Hant+9a9",
      "values-b+zh+Hant+a9",
      "values-b+zh+Hant+1a2",
    }) {
      TestDeviceConfiguratorPanel panel = new TestDeviceConfiguratorPanel(24);
      FolderConfiguration config = FolderConfiguration.getConfigForFolder(malformedFolder);
      assertNotNull("Expected parser to return config for " + malformedFolder, config);
      panel.init(config);
      assertEquals("zh", panel.getLocaleLanguageList().getSelectedValue());
      assertEquals("Hant", panel.getLocaleScriptCombo().getSelectedItem());
      assertFalse("Show All Regions should stay unchecked for " + malformedFolder,
                  panel.getLocaleShowAllRegionsCheckBox().isSelected());
      assertEquals("Malformed region should fall back to FAKE_VALUE for " + malformedFolder,
                   FAKE_VALUE, panel.getLocaleRegionList().getSelectedValue());

      JBList<String> regionList = panel.getLocaleRegionList();
      ListModel<String> regionModel = regionList.getModel();
      @SuppressWarnings("unchecked")
      ListCellRenderer<String> renderer = (ListCellRenderer<String>)regionList.getCellRenderer();
      String malformedRegion = config.getLocaleQualifier().getRegion();
      for (int i = 0; i < regionModel.getSize(); i++) {
        String code = regionModel.getElementAt(i);
        assertFalse("Malformed region should not appear in model: " + malformedRegion,
                    malformedRegion.equals(code));
        assertNotNull(renderer.getListCellRendererComponent(regionList, code, i, false, false));
      }
    }

    // Valid unrecognized region syntaxes (3-digit UN M.49, 2 uppercase ASCII, 3 ASCII letters)
    // remain retained and render cleanly without AssertionError.
    for (String[] testCase : new String[][] {
      {"values-b+zh+Hant+999", "999"},
      {"values-b+zh+Hant+ZZ", "ZZ"},
      {"values-b+zh+Hant+ZZZ", "zzz"},
    }) {
      String folder = testCase[0];
      String expectedRegion = testCase[1];
      TestDeviceConfiguratorPanel panel = new TestDeviceConfiguratorPanel(24);
      FolderConfiguration config = FolderConfiguration.getConfigForFolder(folder);
      assertNotNull("Expected parser to return config for " + folder, config);
      panel.init(config);
      JBList<String> regionList = panel.getLocaleRegionList();
      assertEquals("Expected region for " + folder, expectedRegion, regionList.getSelectedValue());
      assertTrue("Expected Show All Regions enabled for " + folder,
                 panel.getLocaleShowAllRegionsCheckBox().isSelected());
      @SuppressWarnings("unchecked")
      ListCellRenderer<String> renderer = (ListCellRenderer<String>)regionList.getCellRenderer();
      assertNotNull(renderer.getListCellRendererComponent(regionList, expectedRegion, regionList.getSelectedIndex(), true, false));
    }
  }

  @Test
  public void sequentialResetsClearPriorShowAllCheckboxes() {
    TestDeviceConfiguratorPanel panel = new TestDeviceConfiguratorPanel(24);
    FolderConfiguration enCyrl = FolderConfiguration.getConfigForFolder("values-b+en+Cyrl");
    FolderConfiguration zhUs = FolderConfiguration.getConfigForFolder("values-zh-rUS");
    FolderConfiguration zhHantHk = FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK");
    assertNotNull(enCyrl);
    assertNotNull(zhUs);
    assertNotNull(zhHantHk);

    // 1. Non-relevant script auto-enables Show All Scripts
    panel.init(enCyrl);
    assertTrue(panel.getLocaleShowAllScriptsCheckBox().isSelected());
    assertFalse(panel.getLocaleShowAllRegionsCheckBox().isSelected());
    assertEquals("Cyrl", panel.getLocaleScriptCombo().getSelectedItem());

    // 2. Subsequent init with non-relevant region clears Show All Scripts and enables only Show All Regions
    panel.init(zhUs);
    assertFalse(panel.getLocaleShowAllScriptsCheckBox().isSelected());
    assertTrue(panel.getLocaleShowAllRegionsCheckBox().isSelected());
    assertEquals("US", panel.getLocaleRegionList().getSelectedValue());

    // 3. Subsequent init with language-relevant script & region resets both Show All checkboxes
    panel.init(zhHantHk);
    assertFalse(panel.getLocaleShowAllScriptsCheckBox().isSelected());
    assertFalse(panel.getLocaleShowAllRegionsCheckBox().isSelected());
    assertEquals("Hant", panel.getLocaleScriptCombo().getSelectedItem());
    assertEquals("HK", panel.getLocaleRegionList().getSelectedValue());
    panel.updateAll();
    assertEquals("values-b+zh+Hant+HK", panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));

    // 4. Manual Show All toggles also reset when re-initialized with a blank LocaleQualifier
    panel.getLocaleShowAllScriptsCheckBox().setSelected(true);
    panel.getLocaleShowAllRegionsCheckBox().setSelected(true);
    FolderConfiguration blank = new FolderConfiguration();
    blank.setLocaleQualifier(new LocaleQualifier());
    panel.init(blank);
    assertFalse(panel.getLocaleShowAllScriptsCheckBox().isSelected());
    assertFalse(panel.getLocaleShowAllRegionsCheckBox().isSelected());
  }

  @Test
  public void showAllTogglesPreserveRelevantSelectionAndFallBackWhenRemovingNonRelevant() {
    TestDeviceConfiguratorPanel panel = createPanelWithLocaleQualifier(24);
    JBCheckBox showAllScripts = panel.getLocaleShowAllScriptsCheckBox();
    JBCheckBox showAllRegions = panel.getLocaleShowAllRegionsCheckBox();
    ComboBox<String> scriptCombo = panel.getLocaleScriptCombo();
    JBList<String> regionList = panel.getLocaleRegionList();

    selectLanguage(panel, "zh");
    selectScript(panel, "Hant");
    selectRegion(panel, "HK");

    // Checking Show All Scripts preserves "Hant"
    showAllScripts.setSelected(true);
    assertEquals("Hant", scriptCombo.getSelectedItem());
    assertEquals("values-b+zh+Hant+HK", panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));

    // Unchecking Show All Scripts still preserves relevant "Hant"
    showAllScripts.setSelected(false);
    assertEquals("Hant", scriptCombo.getSelectedItem());

    // Selecting non-relevant "Cyrl" then unchecking Show All Scripts falls back to FAKE_VALUE ("Any Script")
    showAllScripts.setSelected(true);
    selectScript(panel, "Cyrl");
    assertEquals("values-b+zh+Cyrl+HK", panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));
    showAllScripts.setSelected(false);
    assertEquals(FAKE_VALUE, scriptCombo.getSelectedItem());
    assertEquals("values-zh-rHK", panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));

    // Checking Show All Regions preserves "HK"; selecting non-relevant "US" then unchecking falls back to FAKE_VALUE
    showAllRegions.setSelected(true);
    assertEquals("HK", regionList.getSelectedValue());
    selectRegion(panel, "US");
    assertEquals("values-zh-rUS", panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));
    showAllRegions.setSelected(false);
    assertEquals(FAKE_VALUE, regionList.getSelectedValue());
    assertEquals("values-zh", panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));
  }

  @Test
  public void hoveringOrArmingShowAllCheckboxesDoesNotResetSelections() {
    TestDeviceConfiguratorPanel panel = createPanelWithLocaleQualifier(24);
    selectLanguage(panel, "zh");
    selectScript(panel, "Hant");
    selectRegion(panel, "HK");

    int callsBeforeHover = panel.applyEditorsCalls;
    for (JBCheckBox box : new JBCheckBox[] {panel.getLocaleShowAllScriptsCheckBox(), panel.getLocaleShowAllRegionsCheckBox()}) {
      // Simulate mouse hover, press, and drag-off cancel (unarm before release, so no click occurs).
      // A ChangeListener would fire on rollover/armed/pressed transitions; ItemListener must not.
      ButtonModel model = box.getModel();
      model.setRollover(true);
      model.setArmed(true);
      model.setPressed(true);
      model.setArmed(false);
      model.setPressed(false);
      model.setRollover(false);
    }

    assertFalse(panel.getLocaleShowAllScriptsCheckBox().isSelected());
    assertFalse(panel.getLocaleShowAllRegionsCheckBox().isSelected());
    assertEquals("Hant", panel.getLocaleScriptCombo().getSelectedItem());
    assertEquals("HK", panel.getLocaleRegionList().getSelectedValue());
    assertEquals("values-b+zh+Hant+HK", panel.getConfiguration().getFolderName(ResourceFolderType.VALUES));
    assertEquals(callsBeforeHover, panel.applyEditorsCalls);
  }

  @Test
  public void unmatchedLanguageFilterProducesNoNpeAndClearsWarning() {
    TestDeviceConfiguratorPanel panel = createPanelWithLocaleQualifier(19);
    selectLanguage(panel, "zh");
    selectScript(panel, "Hant");
    assertTrue(panel.getLocaleWarningsLabel().isVisible());

    JBList<String> languageList = panel.getLocaleLanguageList();
    ListWithFilter<?> languagePane =
      (ListWithFilter<?>)SwingUtilities.getAncestorOfClass(ListWithFilter.class, languageList);
    assertNotNull(languagePane);
    SpeedSearch speedSearch = languagePane.getSpeedSearch();
    speedSearch.updatePattern("zzzzzz_no_match");
    speedSearch.update();

    assertEquals(0, languageList.getModel().getSize());
    assertNull(languageList.getSelectedValue());
    // Triggering applyEditors and checkbox toggles with null selectedLanguage must not NPE
    panel.applyEditors();
    assertEquals("Select a language tag", panel.lastError);
    assertFalse(panel.getLocaleWarningsLabel().isVisible());

    panel.getLocaleShowAllScriptsCheckBox().setSelected(true);
    panel.getLocaleShowAllRegionsCheckBox().setSelected(true);
    assertNull(languageList.getSelectedValue());
  }

  @Test
  public void scriptComboSpeedSearchMatchesDisplayNamesAndCodes() {
    TestDeviceConfiguratorPanel panel = createPanelWithLocaleQualifier(24);
    selectLanguage(panel, "zh");

    ComboBox<String> scriptCombo = panel.getLocaleScriptCombo();
    SpeedSearchSupply supply = SpeedSearchSupply.getSupply(scriptCombo, true);
    assertNotNull("Expected ComboboxSpeedSearch installed on myScriptCombo", supply);

    supply.findAndSelectElement("Traditional");
    assertEquals("Hant", scriptCombo.getSelectedItem());

    supply.findAndSelectElement("Simplified");
    assertEquals("Hans", scriptCombo.getSelectedItem());

    supply.findAndSelectElement("Hant");
    assertEquals("Hant", scriptCombo.getSelectedItem());
  }

  @Test
  public void dynamicSetMinSdkWorksBeforeAndAfterLocaleSelection() {
    // Zero-arg constructor defaults to UNKNOWN_MIN_SDK
    TestDeviceConfiguratorPanel defaultPanel = new TestDeviceConfiguratorPanel();
    assertEquals(UNKNOWN_MIN_SDK, defaultPanel.getMinSdk());

    // Calling setMinSdk BEFORE Locale is added or selected must be null-safe and keep warnings hidden
    defaultPanel.setMinSdk(24);
    assertEquals(24, defaultPanel.getMinSdk());
    JBLabel warningLabel = defaultPanel.getLocaleWarningsLabel();
    assertNotNull(warningLabel);
    assertFalse(warningLabel.isVisible());

    // Load b+zh+Hant+HK at minSdk = 19
    TestDeviceConfiguratorPanel panel = new TestDeviceConfiguratorPanel(19);
    FolderConfiguration config = FolderConfiguration.getConfigForFolder("values-b+zh+Hant+HK");
    assertNotNull(config);
    panel.init(config);
    panel.updateAll();

    JBLabel label = panel.getLocaleWarningsLabel();
    String expected19 = "Script-based BCP 47 tags require API 24+ (3-letter BCP 47 tags require API 21+; current minSdk is 19)";
    assertTrue(label.isVisible());
    assertEquals(AllIcons.General.BalloonWarning, label.getIcon());
    assertEquals("<html>" + expected19 + "</html>", label.getText());
    assertEquals(expected19, label.getToolTipText());
    assertEquals(new LocaleWarning(LocaleWarning.Kind.WARNING, expected19), panel.getDisplayedLocaleWarning());

    // Transition minSdk 19 -> 21 -> 24 -> 0 -> -1
    panel.setMinSdk(21);
    String expected21 = "Script-based BCP 47 resource matching requires API 24+ (current minSdk is 21)";
    assertTrue(label.isVisible());
    assertEquals(AllIcons.General.BalloonWarning, label.getIcon());
    assertEquals("<html>" + expected21 + "</html>", label.getText());
    assertEquals(expected21, label.getToolTipText());

    panel.setMinSdk(24);
    assertFalse(label.isVisible());
    assertEquals("", label.getText());
    assertNull(label.getToolTipText());
    assertEquals(LocaleWarning.NONE, panel.getDisplayedLocaleWarning());

    panel.setMinSdk(0);
    String expectedUnknown = "BCP 47 tags (3-letter languages, regions, or scripts) require API 21+ (script matching requires API 24+)";
    assertTrue(label.isVisible());
    assertEquals(AllIcons.General.BalloonWarning, label.getIcon());
    assertEquals("<html>" + expectedUnknown + "</html>", label.getText());
    assertEquals(expectedUnknown, label.getToolTipText());

    panel.setMinSdk(UNKNOWN_MIN_SDK);
    assertTrue(label.isVisible());
    assertEquals(AllIcons.General.BalloonWarning, label.getIcon());
    assertEquals(expectedUnknown, label.getToolTipText());

    // Select zh without script or region -> INFO tip shown at minSdk 24 and -1, hidden at 21
    selectScript(panel, FAKE_VALUE);
    selectRegion(panel, FAKE_VALUE);
    String expectedInfo = "Tip: Select a script (Hans or Hant) to create b+zh+Hans or b+zh+Hant for API 24+";
    assertTrue(label.isVisible());
    assertEquals(AllIcons.General.BalloonInformation, label.getIcon());
    assertEquals("<html>" + expectedInfo + "</html>", label.getText());
    assertEquals(expectedInfo, label.getToolTipText());

    panel.setMinSdk(21);
    assertFalse(label.isVisible());

    panel.setMinSdk(24);
    assertTrue(label.isVisible());
    assertEquals(AllIcons.General.BalloonInformation, label.getIcon());
    assertEquals("<html>" + expectedInfo + "</html>", label.getText());
  }
}
