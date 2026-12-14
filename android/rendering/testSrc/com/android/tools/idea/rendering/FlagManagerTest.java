/*
 * Copyright (C) 2013 The Android Open Source Project
 *
 * Licensed under the Eclipse Public License, Version 1.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.eclipse.org/org/documents/epl-v10.php
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.tools.idea.rendering;

import static com.android.SdkConstants.DOT_PNG;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

import com.android.ide.common.resources.LocaleManager;
import com.android.ide.common.resources.configuration.LocaleQualifier;
import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.Multimap;
import com.google.common.collect.Sets;
import com.intellij.openapi.util.IconLoader;
import com.intellij.testFramework.ApplicationRule;
import com.intellij.util.Function;
import icons.StudioIcons;
import java.awt.Component;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.ListCellRenderer;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

public class FlagManagerTest {
  @ClassRule
  public static final ApplicationRule app = new ApplicationRule();

  @Before
  public void setUp(){
    IconLoader.activate();
  }

  @After
  public void tearDown() {
    IconLoader.deactivate();
    IconLoader.INSTANCE.clearCacheInTests();
  }

  @Test
  public void testGetFlagImage() {
    FlagManager manager = FlagManager.get();
    Icon us = manager.getFlag("US");
    Icon gb = manager.getFlag("GB");
    Icon ca = manager.getFlag("CA");
    Icon es = manager.getFlag("ES");
    Icon br = manager.getFlag("BR");
    Icon pt = manager.getFlag("PT");
    assertSame(us, manager.getFlag("en", "US"));
    assertSame(gb, manager.getFlag("en", "GB"));
    assertSame(ca, manager.getFlag("en", "CA"));

    assertSame(us, manager.getFlagForFolderName("values-en-rUS"));
    assertSame(gb, manager.getFlagForFolderName("values-en-rGB"));
  }

  @Test
  public void testNonIso3166DefaultLocale() {
    // Regression test for https://code.google.com/p/android/issues/detail?id=91988
    Locale previous = Locale.getDefault();
    try {
      Locale.setDefault(new Locale("es", "419"));
      FlagManager.get().getFlag("es", null);
      Locale.setDefault(new Locale("es", "es"));
      FlagManager.get().getFlag("es", null);
    } finally {
      Locale.setDefault(previous);
    }
  }

  @Test
  public void testAvailableIcons() {
    // Icons we have from WindowBuilder (which are really the famfamfam icons;
    // see http://www.famfamfam.com/lab/icons/flags)
    String[] icons =
      new String[]{
        "ad", "ae", "af", "ag", "ai", "al", "am", "ao", "ar", "as", "at", "au", "aw", "ax", "az", "ba", "bb", "bd", "be", "bf",
        "bg", "bh", "bi", "bj", "bm", "bn", "bo", "br", "bs", "bt", "bv", "bw", "by", "bz", "ca", "catalonia", "cc", "cd", "cf", "cg", "ch",
        "ci", "ck", "cl", "cm", "cn", "co", "cr", "cu", "cv", "cx", "cy", "cz", "de", "dj", "dk", "dm", "do", "dz", "ec", "ee", "eg", "eh",
        "england", "er", "es", "et", "fi", "fj", "fk", "fm", "fo", "fr", "ga", "gb", "gd", "ge", "gf", "gg", "gh", "gi", "gl", "gm", "gn",
        "gp", "gq", "gr", "gs", "gt", "gu", "gw", "gy", "hk", "hm", "hn", "hr", "ht", "hu", "id", "ie", "il", "im", "in", "io", "iq", "ir",
        "is", "it", "jm", "jo", "jp", "ke", "kg", "kh", "ki", "km", "kn", "kp", "kr", "kw", "ky", "kz", "la", "lb", "lc", "li", "lk", "lr",
        "ls", "lt", "lu", "lv", "ly", "ma", "mc", "md", "me", "mg", "mh", "mk", "ml", "mm", "mn", "mo", "mp", "mq", "mr", "ms", "mt", "mu",
        "mv", "mw", "mx", "my", "mz", "na", "nc", "ne", "nf", "ng", "ni", "nl", "no", "np", "nr", "nu", "nz", "om", "pa", "pe", "pf", "pg",
        "ph", "pk", "pl", "pm", "pn", "pr", "ps", "pt", "pw", "py", "qa", "re", "ro", "rs", "ru", "rw", "sa", "sb", "sc", "scotland", "sd",
        "se", "sg", "sh", "si", "sj", "sk", "sl", "sm", "sn", "so", "sr", "ss", "st", "sv", "sy", "sz", "tc", "td", "tf", "tg", "th", "tj",
        "tk", "tl", "tm", "tn", "to", "tr", "tt", "tv", "tw", "tz", "ua", "ug", "um", "us", "uy", "uz", "va", "vc", "ve", "vg", "vi", "vn",
        "vu", "wales", "wf", "ws", "ye", "yt", "za", "zm", "zw"
      };

    Set<String> sIcons = new HashSet<>(100);
    for (String code : icons) {
      if (code.length() > 2) {
        continue;
      }
      code = code.toUpperCase(Locale.US);
      sIcons.add(code);

      if (!LocaleManager.isValidRegionCode(code)) {
        System.out.println("No region name found for region code " + code);
      }
    }

    Set<String> unused = Sets.newHashSet(LocaleManager.getRegionCodes(false));
    Set<String> reachable = Sets.newHashSet();
    Multimap<String,String> regionToLanguages = ArrayListMultimap.create();
    for (String language : LocaleManager.getLanguageCodes(false)) {
      for (String region : LocaleManager.getRelevantRegions(language)) {
        reachable.add(region);
        regionToLanguages.put(region, language);
      }
    }
    unused.removeAll(reachable);

    for (String region : reachable) {
      if (!sIcons.contains(region)) {
        StringBuilder sb = new StringBuilder();

        sb.append("No icon found for region ").append(region).append("  ").append(LocaleManager.getRegionName(region));
        sb.append(", used for languages ");

        for (String language : regionToLanguages.get(region)) {
          sb.append(language).append("(").append(LocaleManager.getLanguageName(language)).append(") ");
        }
        System.out.println(sb.toString());
      }
    }

    // Known regions that we don't have language to region mappings for
    unused.remove("AQ");
    unused.remove("VA");
    unused.remove("GS");
    unused.remove("TF");
    unused.remove("BV");
    unused.remove("HM");

    if (!unused.isEmpty()) {
      StringBuilder sb = new StringBuilder();
      sb.append("The following icons are not referenced by any of the " + "language to country bindings:");
      for (String code : unused) {
        sb.append(code.toLowerCase(Locale.US)).append(DOT_PNG).append(" (");
        sb.append(LocaleManager.getRegionName(code)).append(") ");
      }
      System.out.println(sb.toString());
    }
  }

  @Test
  public void testLanguageNameMapper() {
    Function<Object,String> mapper = FlagManager.getLanguageNameMapper();
    assertEquals("en: English", mapper.fun("en"));
    assertEquals("es: Spanish", mapper.fun("es"));
    assertEquals("Any Language", mapper.fun(LocaleQualifier.FAKE_VALUE));
    assertEquals("", mapper.fun(null));
    // Newly added ISO 639-3 languages
    assertEquals("yue: Cantonese", mapper.fun("yue"));
    assertEquals("cmn: Mandarin Chinese", mapper.fun("cmn"));
    assertEquals("nan: Min Nan Chinese", mapper.fun("nan"));
    // Exact 30-char language name is not truncated
    assertEquals("crh: Crimean Tatar; Crimean Turkish", mapper.fun("crh"));
  }

  @Test
  public void testRegionNameMapper() {
    Function<Object,String> mapper = FlagManager.getRegionNameMapper();
    assertEquals("US: United States", mapper.fun("US"));
    assertEquals("MX: Mexico", mapper.fun("MX"));
    assertEquals("Any Region", mapper.fun(LocaleQualifier.FAKE_VALUE));
    assertEquals("", mapper.fun(null));
    // Exact 30-char region name is not truncated
    assertEquals("IO: British Indian Ocean Territory", mapper.fun("IO"));
  }

  @Test
  public void testScriptNameMapperAndCellRenderer() {
    Function<Object, String> mapper = FlagManager.getScriptNameMapper();
    assertEquals("Any Script", mapper.fun(LocaleQualifier.FAKE_VALUE));
    assertEquals("", mapper.fun(null));
    assertEquals("Hant: Traditional Han", mapper.fun("Hant"));
    assertEquals("Hans: Simplified Han", mapper.fun("Hans"));
    assertEquals("Latn: Latin", mapper.fun("Latn"));
    // Unknown script code falls back to raw code (never "Xxxx: null")
    assertEquals("Xxxx", mapper.fun("Xxxx"));
    // Long script display name (> 30 chars) is truncated to 27 chars + "..."
    assertEquals("Cans: Unified Canadian Aboriginal...", mapper.fun("Cans"));

    // Exact 30-char vs 31-char truncation boundary
    String exact30 = "123456789012345678901234567890";
    String exact31 = exact30 + "1";
    assertEquals("Test: " + exact30, FlagManager.formatLocalizedCode("Test", exact30));
    assertEquals("Test: 123456789012345678901234567...", FlagManager.formatLocalizedCode("Test", exact31));
    assertEquals("Test", FlagManager.formatLocalizedCode("Test", null));

    // Typed ListCellRenderer<String> safely renders null, FAKE_VALUE, known, and unknown scripts
    ListCellRenderer<String> renderer = FlagManager.get().getScriptCodeCellRenderer();
    JList<String> list = new JList<>();
    Component nullComp = renderer.getListCellRendererComponent(list, null, 0, false, false);
    assertNotNull(nullComp);
    assertEquals("", getRenderedText(nullComp));

    Component anyComp = renderer.getListCellRendererComponent(list, LocaleQualifier.FAKE_VALUE, 0, false, false);
    assertEquals("Any Script", getRenderedText(anyComp));

    Component hantComp = renderer.getListCellRendererComponent(list, "Hant", 1, false, false);
    assertEquals("Hant: Traditional Han", getRenderedText(hantComp));

    Component unknownComp = renderer.getListCellRendererComponent(list, "Xxxx", 2, false, false);
    assertEquals("Xxxx", getRenderedText(unknownComp));
  }

  private static String getRenderedText(Component component) {
    if (component instanceof JLabel) {
      return ((JLabel)component).getText();
    }
    String accessibleName = component.getAccessibleContext() != null
                            ? component.getAccessibleContext().getAccessibleName()
                            : null;
    return accessibleName != null ? accessibleName : "";
  }

  @Test
  public void testFlagsForThreeLetterAndScriptedLocales() {
    FlagManager manager = FlagManager.get();
    Icon hk = manager.getFlag("HK");
    Icon cn = manager.getFlag("CN");
    Icon tw = manager.getFlag("TW");

    assertSame(hk, manager.getFlag("yue", "HK"));
    assertSame(cn, manager.getFlag("cmn", "CN"));
    assertSame(tw, manager.getFlag("nan", "TW"));
    assertEquals(null, manager.getFlag("yue", null));

    assertSame(hk, manager.getFlagForFolderName("values-b+zh+Hant+HK"));
    assertSame(hk, manager.getFlagForFolderName("values-b+yue+Hant+HK"));
    assertSame(hk, manager.getFlagForFolderName("values-yue-rHK"));
    assertSame(cn, manager.getFlagForFolderName("values-cmn-rCN"));
    assertSame(tw, manager.getFlagForFolderName("values-nan-rTW"));
  }

  @Test
  public void testMissingFlag() {
    Icon icon = FlagManager.get().getFlag("AQ");
    assertNotNull(icon);
    assertSame(StudioIcons.LayoutEditor.Toolbar.EMPTY_FLAG, icon);

    icon = FlagManager.get().getFlag("AQ");
    assertNotNull(icon);
    assertSame(StudioIcons.LayoutEditor.Toolbar.EMPTY_FLAG, icon);

    icon = FlagManager.get().getFlag("WO"); // Not used in ISO 3166-1
    assertNotNull(icon);
    assertSame(StudioIcons.LayoutEditor.Toolbar.EMPTY_FLAG, icon);
  }

  @Test
  public void testKnownFlag() {
    Icon icon = FlagManager.get().getFlag("US");
    assertNotNull(icon);
    assertNotSame(StudioIcons.LayoutEditor.Toolbar.EMPTY_FLAG, icon);
  }
}
