package org.jetbrains.android.dom;

import com.intellij.codeInspection.htmlInspections.HtmlUnknownTagInspection;
import com.intellij.psi.PsiFile;
import com.intellij.psi.xml.XmlFile;
import com.intellij.xml.HtmlXmlExtension;
import com.intellij.xml.XmlExtension;
import org.jetbrains.android.AndroidXmlSchemaProvider;

public class AndroidRawResourcesDomTest extends AndroidDomTestCase {
  public AndroidRawResourcesDomTest() {
    super("dom/raw");
  }

  @Override
  protected String getPathToCopy(String testFileName) {
    return "res/raw/" + testFileName;
  }

  public void testRootTagCompletion() throws Throwable {
    doTestCompletionVariants("rawRootTagCompletion.xml", "resources", "WatchFace");
  }

  public void testRawTagCompletion() throws Throwable {
    toTestCompletion("rawCompletion.xml", "rawCompletionAfter.xml");
  }

  public void testRawFileHighlighting() throws Throwable {
    doTestHighlighting(copyFileToProject("myRawResource.xml"));
  }

  public void testShrinkModeValueCompletion() throws Throwable {
    doTestCompletionVariants("shrinkModeCompletion.xml", "safe", "strict");
  }

  public void testResourceShrinkingAttributesCompletion() throws Throwable {
    doTestCompletionVariants("keep.xml", "tools:keep", "tools:discard", "tools:shrinkMode");
  }

  public void testValidHtmlInRawHighlightingWithoutDoctype() {
    myFixture.enableInspections(HtmlUnknownTagInspection.class);
    PsiFile file = myFixture.addFileToProject(
      "res/raw/valid.html",
      "<html>\n" +
      "<head><title>Title</title></head>\n" +
      "<body>\n" +
      "  <p>Hello world</p>\n" +
      "</body>\n" +
      "</html>\n");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());
    myFixture.checkHighlighting(true, false, false);
  }

  public void testUnknownHtmlTagInRawHighlighting() {
    myFixture.enableInspections(HtmlUnknownTagInspection.class);
    PsiFile file = myFixture.addFileToProject(
      "res/raw/unknown_tag.html",
      "<html>\n" +
      "<body>\n" +
      "  <<warning descr=\"Unknown html tag notarealtag\">notarealtag</warning>>Hello</<warning descr=\"Unknown html tag notarealtag\">notarealtag</warning>>\n" +
      "</body>\n" +
      "</html>\n");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());
    myFixture.checkHighlighting(true, false, false);
  }

  public void testValidXhtmlInRawHighlighting() {
    myFixture.enableInspections(HtmlUnknownTagInspection.class);
    PsiFile file = myFixture.addFileToProject(
      "res/raw/valid.xhtml",
      "<html xmlns=\"http://www.w3.org/1999/xhtml\">\n" +
      "<head><title>Title</title></head>\n" +
      "<body>\n" +
      "  <p>Hello world</p>\n" +
      "</body>\n" +
      "</html>\n");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());
    myFixture.checkHighlighting(true, false, false);
  }

  public void testHtmlAndXhtmlInRawExcludedFromAndroidXmlProviderAndExtension() {
    XmlFile htmlFile = (XmlFile)myFixture.addFileToProject("res/raw/page.html", "<html><body><p>Hi</p></body></html>");
    XmlFile xhtmlFile = (XmlFile)myFixture.addFileToProject(
      "res/raw/page.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Hi</p></body></html>");
    XmlFile xmlFile = (XmlFile)myFixture.addFileToProject("res/raw/keep.xml", "<resources/>");

    AndroidXmlSchemaProvider schemaProvider = new AndroidXmlSchemaProvider();
    assertFalse(schemaProvider.isAvailable(htmlFile));
    assertFalse(schemaProvider.isAvailable(xhtmlFile));
    assertTrue(schemaProvider.isAvailable(xmlFile));

    AndroidXmlExtension xmlExtension = new AndroidXmlExtension();
    assertFalse(xmlExtension.isAvailable(htmlFile));
    assertFalse(xmlExtension.isAvailable(xhtmlFile));
    assertTrue(xmlExtension.isAvailable(xmlFile));
    assertInstanceOf(XmlExtension.getExtension(htmlFile), HtmlXmlExtension.class);
    assertFalse(XmlExtension.getExtension(xhtmlFile) instanceof AndroidXmlExtension);
    assertInstanceOf(XmlExtension.getExtension(xmlFile), AndroidXmlExtension.class);
  }
}
