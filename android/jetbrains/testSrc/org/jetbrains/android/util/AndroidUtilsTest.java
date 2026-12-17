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
package org.jetbrains.android.util;

import static com.google.common.base.Strings.repeat;
import static com.google.common.truth.Truth.assertThat;
import static org.jetbrains.android.util.AndroidUtils.isValidAndroidPackageName;
import static org.jetbrains.android.util.AndroidUtils.isValidJavaPackageName;
import static org.jetbrains.android.util.AndroidUtils.validateAndroidPackageName;

import com.android.tools.idea.run.AndroidRunConfigurationType;
import com.intellij.execution.RunManager;
import com.intellij.psi.xml.XmlFile;
import org.jetbrains.android.AndroidTestCase;

public class AndroidUtilsTest extends AndroidTestCase {
  public void testIsValidJavaPackageName() {
    assertFalse(isValidJavaPackageName(""));
    assertFalse(isValidJavaPackageName("."));
    assertFalse(isValidJavaPackageName("foo.1bar"));
    assertFalse(isValidJavaPackageName("foo.if"));
    assertFalse(isValidJavaPackageName("foo.new"));

    assertTrue(isValidJavaPackageName("foo"));
    assertTrue(isValidJavaPackageName("foo.bar"));
    assertTrue(isValidJavaPackageName("foo._bar"));
    assertTrue(isValidJavaPackageName("my.p\u00f8"));
    assertTrue(isValidJavaPackageName("foo.f$"));
    assertTrue(isValidJavaPackageName("f_o.ba1r.baz"));
    assertTrue(isValidJavaPackageName("com.example"));
  }

  public void testIsValidAndroidJavaPackage() {
    assertFalse(isValidAndroidPackageName(""));
    assertFalse(isValidAndroidPackageName("foo"));
    assertFalse(isValidAndroidPackageName("if"));
    assertTrue(isValidAndroidPackageName("foo.bar"));
  }

  public void testValidateAndroidPackageName() {
    assertEquals("Package name is missing", validateAndroidPackageName(""));
    assertEquals("The package must have at least one '.' separator", validateAndroidPackageName("if"));
    assertEquals("Package names cannot contain Java keywords like 'if'", validateAndroidPackageName("if.then"));
    assertEquals("The character '_' cannot be the first character in a package segment", validateAndroidPackageName("foo._bar"));
    assertEquals("A digit cannot be the first character in a package segment", validateAndroidPackageName("foo.1bar"));
    assertEquals("The character '\u00f8' is not allowed in Android application package names", validateAndroidPackageName("my.p\u00f8"));
    assertEquals("The character '$' is not allowed in Android application package names", validateAndroidPackageName("foo.bar$"));
    assertEquals("Package segments must be of non-zero length", validateAndroidPackageName(".foo.bar"));
    assertNull(validateAndroidPackageName("foo.bar"));
    assertNull(validateAndroidPackageName("foo.b1.ar_"));
    assertNull(validateAndroidPackageName("Foo.Bar"));
  }

  public void testFormatExceptionHeaderWithoutPluginClassLoaderIsUnchanged() {
    String header = "java.lang.IllegalStateException: a, b (c)";
    assertThat(AndroidUtils.formatExceptionHeader(header)).isEqualTo(header);
  }

  public void testFormatExceptionHeaderSplitsPluginClassLoader() {
    String header = "java.lang.ClassNotFoundException: com.example.Foo PluginClassLoader(state=active, " +
                    "plugin=PluginMainDescriptor(name=Design, id=com.android.tools.design), packagePrefix=null, " +
                    "parents=module intellij.java, plugin 'Kotlin' (org.jetbrains.kotlin, 1.0), module intellij.xml.dom)" +
                    " trailing";
    assertThat(AndroidUtils.formatExceptionHeader(header)).isEqualTo(
      "java.lang.ClassNotFoundException: com.example.Foo\n" +
      "PluginClassLoader(\n" +
      "  state=active,\n" +
      "  plugin=PluginMainDescriptor(name=Design, id=com.android.tools.design),\n" +
      "  packagePrefix=null,\n" +
      "  parents=\n" +
      "    module intellij.java,\n" +
      "    plugin 'Kotlin' (org.jetbrains.kotlin, 1.0),\n" +
      "    module intellij.xml.dom\n" +
      ") trailing");
  }

  public void testFormatExceptionHeaderWithOnlyPluginClassLoader() {
    assertThat(AndroidUtils.formatExceptionHeader("PluginClassLoader(state=active, parents=module intellij.java)")).isEqualTo(
      "PluginClassLoader(\n" +
      "  state=active,\n" +
      "  parents=\n" +
      "    module intellij.java\n" +
      ")");
  }

  public void testBuildStackTraceHtml() {
    Exception first = new Exception("<first> & more");
    first.setStackTrace(new StackTraceElement[]{
      new StackTraceElement("com.example.Foo", "bar", "Foo.kt", 12),
      new StackTraceElement("com.example.Native", "run", null, -2),
    });
    Exception second = new Exception("second");
    second.setStackTrace(new StackTraceElement[0]);

    String html = AndroidUtils.buildStackTraceHtml(new Throwable[]{first, second});

    assertThat(html).isEqualTo(
      "<html><body>" +
      "<pre class=\"exception-header\">\njava.lang.Exception: &lt;first> &amp; more</pre>\n" +
      "<hr/><pre class=\"stack-frames\">\n" +
      "  at com.example.Foo.bar(<A HREF=\"open:com.example.Foo#bar;Foo.kt:12\">Foo.kt:12</A>)\n" +
      "  at com.example.Native.run\n" +
      "</pre>\n" +
      "<hr/><pre class=\"exception-header\">\njava.lang.Exception: second</pre>\n" +
      "</body></html>");
  }

  public void testGetUnqualifiedName() {
    assertEquals("View", AndroidUtils.getUnqualifiedName("android.view.View"));
    assertNull(AndroidUtils.getUnqualifiedName("android.view."));
    assertNull(AndroidUtils.getUnqualifiedName("StringWithoutDots"));
  }

  public void testGetDeclaredContextFqcnWithoutContext() throws Exception {
    XmlFile file = (XmlFile)myFixture.addFileToProject("layout/simple.xml", "<root></root>");
    String context = AndroidUtils.getDeclaredContextFqcn(myModule, file);
    assertThat(context).isNull();
  }

  public void testGetDeclaredContextFqcnWithRelativeContext() throws Exception {
    XmlFile file = (XmlFile)myFixture.addFileToProject("a.xml", "<root " +
                                                                "  xmlns:tools=\"http://schemas.android.com/tools\" " +
                                                                "  tools:context=\".MainActivity\">" +
                                                                "</root>");
    String context = AndroidUtils.getDeclaredContextFqcn(myModule, file);
    assertThat(context).isEqualTo("p1.p2.MainActivity");
  }

  public void testGetDeclaredContextFqcnWithFullyQualifiedContext() throws Exception {
    XmlFile file = (XmlFile)myFixture.addFileToProject("a.xml", "<root " +
                                                                "  xmlns:tools=\"http://schemas.android.com/tools\" " +
                                                                "  tools:context=\"com.example.android.MainActivity\">" +
                                                                "</root>");
    String context = AndroidUtils.getDeclaredContextFqcn(myModule, file);
    assertThat(context).isEqualTo("com.example.android.MainActivity");
  }

  public void testValidatePackageNameWithNullPackage() {
    assertThat(AndroidUtils.validatePackageName(null)).isEqualTo("Package name is missing");
  }

  public void testValidatePackageNameWithLongPackage() {
    assertThat(AndroidUtils.validatePackageName(repeat("A", 200))).isEqualTo("Package name is too long");
  }

  public void testGetDefaultTargetSelectionModeWithNullAlternativeType() {
    AndroidRunConfigurationType runConfigurationType = AndroidRunConfigurationType.getInstance();
    assertThat(RunManager.getInstance(getProject()).getConfigurationsList(runConfigurationType)).isEmpty();
    assertThat(AndroidUtils.getDefaultTargetSelectionMode(getProject(), runConfigurationType, null)).isNull();
  }
}
