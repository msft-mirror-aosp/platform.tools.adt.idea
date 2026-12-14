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
import static org.jetbrains.android.uipreview.DeviceConfiguratorPanel.computeLocaleWarning;
import static org.junit.Assert.assertEquals;

import org.jetbrains.annotations.Nullable;
import org.junit.Test;

/**
 * Pure, Swing-free and IDE-fixture-free unit tests for {@link
 * DeviceConfiguratorPanel#computeLocaleWarning}.
 */
public final class DeviceConfiguratorPanelWarningTest {
  private static final int[] MIN_SDK_BOUNDARIES = {-1, 0, 19, 21, 23, 24, 34};

  private static final LocaleWarning UNKNOWN_BCP47_WARNING = new LocaleWarning(
    LocaleWarning.Kind.WARNING,
    "BCP 47 tags (3-letter languages, regions, or scripts) require API 21+ (script matching requires API 24+)");

  private static final LocaleWarning ZH_SCRIPT_INFO_HINT = new LocaleWarning(
    LocaleWarning.Kind.INFO,
    "Tip: Select a script (Hans or Hant) to create b+zh+Hans or b+zh+Hant for API 24+");

  private static LocaleWarning bcp47NoScriptLowApiWarning(int minSdk) {
    return new LocaleWarning(
      LocaleWarning.Kind.WARNING,
      "BCP 47 tags (3-letter languages or regions) require API 21+ (current minSdk is " + minSdk + ")");
  }

  private static LocaleWarning scriptLowApiWarning(int minSdk) {
    return new LocaleWarning(
      LocaleWarning.Kind.WARNING,
      "Script-based BCP 47 tags require API 24+ (3-letter BCP 47 tags require API 21+; current minSdk is " + minSdk + ")");
  }

  private static LocaleWarning scriptMidApiWarning(int minSdk) {
    return new LocaleWarning(
      LocaleWarning.Kind.WARNING,
      "Script-based BCP 47 resource matching requires API 24+ (current minSdk is " + minSdk + ")");
  }

  private static void assertWarning(
      @Nullable String language,
      @Nullable String script,
      @Nullable String region,
      int minSdk,
      LocaleWarning expected) {
    assertEquals(
      String.format("computeLocaleWarning(lang=%s, script=%s, region=%s, minSdk=%d)", language, script, region, minSdk),
      expected,
      computeLocaleWarning(language, script, region, minSdk));
  }

  @Test
  public void nullEmptyOrFakeLanguageAlwaysReturnsNone() {
    for (int minSdk : MIN_SDK_BOUNDARIES) {
      assertWarning(null, null, null, minSdk, LocaleWarning.NONE);
      assertWarning("", "Hant", "HK", minSdk, LocaleWarning.NONE);
      assertWarning(FAKE_VALUE, "Hant", "HK", minSdk, LocaleWarning.NONE);
    }
  }

  @Test
  public void legacyTwoLetterNonZhAndZhWithRegionNeverWarn() {
    for (int minSdk : MIN_SDK_BOUNDARIES) {
      assertWarning("en", null, null, minSdk, LocaleWarning.NONE);
      assertWarning("en", FAKE_VALUE, FAKE_VALUE, minSdk, LocaleWarning.NONE);
      assertWarning("en", null, "US", minSdk, LocaleWarning.NONE);
      assertWarning("zh", null, "HK", minSdk, LocaleWarning.NONE);
      assertWarning("zh", FAKE_VALUE, "TW", minSdk, LocaleWarning.NONE);
    }
  }

  @Test
  public void threeLetterLanguageOrM49RegionWithoutScriptMatrix() {
    String[][] cases = {
      {"yue", null, null},
      {"yue", FAKE_VALUE, "HK"},
      {"cmn", null, "CN"},
      {"nan", null, "TW"},
      {"es", null, "419"},
    };

    for (String[] c : cases) {
      String lang = c[0];
      String script = c[1];
      String region = c[2];

      assertWarning(lang, script, region, -1, UNKNOWN_BCP47_WARNING);
      assertWarning(lang, script, region, 0, UNKNOWN_BCP47_WARNING);
      assertWarning(lang, script, region, 19, bcp47NoScriptLowApiWarning(19));
      assertWarning(lang, script, region, 21, LocaleWarning.NONE);
      assertWarning(lang, script, region, 23, LocaleWarning.NONE);
      assertWarning(lang, script, region, 24, LocaleWarning.NONE);
      assertWarning(lang, script, region, 34, LocaleWarning.NONE);
    }
  }

  @Test
  public void scriptQualifiedLocalesMatrix() {
    String[][] cases = {
      {"zh", "Hant", null},
      {"zh", "Hans", "SG"},
      {"zh", "Hant", "HK"},
      {"yue", "Hant", "HK"},
      {"es", "Latn", "419"},
    };

    for (String[] c : cases) {
      String lang = c[0];
      String script = c[1];
      String region = c[2];

      assertWarning(lang, script, region, -1, UNKNOWN_BCP47_WARNING);
      assertWarning(lang, script, region, 0, UNKNOWN_BCP47_WARNING);
      assertWarning(lang, script, region, 19, scriptLowApiWarning(19));
      assertWarning(lang, script, region, 21, scriptMidApiWarning(21));
      assertWarning(lang, script, region, 23, scriptMidApiWarning(23));
      assertWarning(lang, script, region, 24, LocaleWarning.NONE);
      assertWarning(lang, script, region, 34, LocaleWarning.NONE);
    }
  }

  @Test
  public void zhWithoutScriptOrRegionShowsInfoHintOnlyWhenMinSdkUnknownOrAtLeast24() {
    for (int infoMinSdk : new int[] {-1, 0, 24, 34}) {
      assertWarning("zh", null, null, infoMinSdk, ZH_SCRIPT_INFO_HINT);
      assertWarning("zh", FAKE_VALUE, FAKE_VALUE, infoMinSdk, ZH_SCRIPT_INFO_HINT);
    }

    for (int lowMinSdk : new int[] {19, 21, 23}) {
      assertWarning("zh", null, null, lowMinSdk, LocaleWarning.NONE);
    }
  }
}
