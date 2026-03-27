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
package com.android.tools.idea.assistant.view

import com.android.tools.idea.assistant.DefaultTutorialBundle
import com.android.tools.idea.assistant.datamodel.ActionData
import com.android.tools.idea.assistant.datamodel.AnalyticsProvider
import com.android.tools.idea.assistant.datamodel.FeatureData
import com.android.tools.idea.assistant.datamodel.StepData
import com.android.tools.idea.assistant.datamodel.StepElementData
import com.android.tools.idea.assistant.datamodel.StepElementType
import com.android.tools.idea.assistant.datamodel.TutorialData
import com.android.tools.idea.rendering.HtmlBuilderHelper
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.ui.laf.darcula.ui.DarculaButtonUI
import com.intellij.openapi.fileTypes.FileType
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.ui.BrowserHyperlinkListener
import com.intellij.ui.EditorTextField
import com.intellij.ui.components.JBLabel
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.IJSwingUtilities
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Container
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.Icon
import javax.swing.JPanel
import javax.swing.JTextPane
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.border.Border
import javax.swing.plaf.BorderUIResource
import javax.swing.plaf.FontUIResource
import javax.swing.text.html.CSS
import javax.swing.text.html.HTMLDocument
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/** Tests that the assistant components reflect the current theme after a UI update. */
@RunsInEdt
class UpdateUiTest {
  private val projectRule = ProjectRule()

  @get:Rule val rules: RuleChain = RuleChain.outerRule(projectRule).around(EdtRule())

  private val originalUiDefaults = mutableMapOf<String, Any?>()
  private var originalScale = 1f

  @Before
  fun setUp() {
    originalScale = JBUIScale.scale(1f)
    putUiDefault("Label.font", FontUIResource(Font.SANS_SERIF, Font.PLAIN, 12))
  }

  @After
  fun tearDown() {
    originalUiDefaults.forEach { (key, value) -> UIManager.put(key, value) }
    JBUIScale.setUserScaleFactorForTest(originalScale)
  }

  @Test
  fun htmlPaneUpdatesFontAndCss() {
    var color = "red"
    val pane = HtmlPane("content") { ".test { color: $color; }" }
    assertThat(pane.css("body", CSS.Attribute.FONT_FAMILY)).isEqualTo(UIUtil.getLabelFont().family)
    assertThat(pane.css(".test", CSS.Attribute.COLOR)).isEqualTo("red")

    color = "blue"
    putUiDefault("Label.font", FontUIResource(Font.SERIF, Font.PLAIN, 12))
    pane.updateUI()

    assertThat(UIUtil.getLabelFont().family).isEqualTo(Font.SERIF)
    assertThat(pane.css("body", CSS.Attribute.FONT_FAMILY)).isEqualTo(Font.SERIF)
    assertThat(pane.css(".test", CSS.Attribute.COLOR)).isEqualTo("blue")
  }

  @Test
  fun htmlPaneUpdatesResultColors() {
    putUiDefault("Label.errorForeground", Color(1, 2, 3))
    putUiDefault("Label.successForeground", Color(4, 5, 6))
    val pane = HtmlPane("content") { "" }
    assertThat(pane.css(".${HtmlPane.FAILURE_CLASS}", CSS.Attribute.COLOR)).isEqualTo("rgb(1, 2, 3)")
    assertThat(pane.css(".${HtmlPane.SUCCESS_CLASS}", CSS.Attribute.COLOR)).isEqualTo("rgb(4, 5, 6)")

    putUiDefault("Label.errorForeground", Color(11, 12, 13))
    putUiDefault("Label.successForeground", Color(14, 15, 16))
    pane.updateUI()

    assertThat(pane.css(".${HtmlPane.FAILURE_CLASS}", CSS.Attribute.COLOR)).isEqualTo("rgb(11, 12, 13)")
    assertThat(pane.css(".${HtmlPane.SUCCESS_CLASS}", CSS.Attribute.COLOR)).isEqualTo("rgb(14, 15, 16)")
  }

  @Test
  fun htmlPaneStylesHeadings() {
    val pane = HtmlPane("content") { "" }

    assertThat(pane.css(".${HtmlPane.HEADING_CLASS}", CSS.Attribute.FONT_WEIGHT)).isEqualTo("bold")
    assertThat(pane.css(".${HtmlPane.HEADING_CLASS}", CSS.Attribute.COLOR)).isEqualTo(HtmlBuilderHelper.getHeaderFontColor())
  }

  @Test
  fun htmlPaneHasSingleBrowserListenerAfterUpdates() {
    val pane = HtmlPane("content") { "" }

    pane.updateUI()
    pane.updateUI()

    assertThat(pane.hyperlinkListeners.count { it === BrowserHyperlinkListener.INSTANCE }).isEqualTo(1)
  }

  @Test
  fun htmlPaneRecoversFromCollapsedHeight() {
    val pane = HtmlPane("Some long text that wraps. ".repeat(10)) { "" }
    pane.border = BorderFactory.createEmptyBorder(0, 0, 5, 10)
    val panel = JPanel(BorderLayout())
    panel.add(pane, BorderLayout.NORTH)
    panel.setSize(300, 800)
    repeat(3) { panel.doLayout() }
    val expectedHeight = pane.height
    assertThat(expectedHeight).isGreaterThan(3 * pane.getFontMetrics(pane.font).height)

    // Simulate a layout where the pane only got room for its border.
    pane.setSize(300, 5)
    pane.updateUI()
    repeat(3) { panel.doLayout() }

    assertThat(pane.height).isEqualTo(expectedHeight)
  }

  @Test
  fun featureIsNotClippedInNarrowPanelAfterUpdate() {
    val feature = FeatureEntryPoint(TestFeature(), {}, object : AnalyticsProvider {}, projectRule.project)
    // GridBagLayout uses the minimum sizes when there isn't room for the preferred width, i.e. the text on a single line.
    val panel = JPanel(GridBagLayout())
    val constraints = GridBagConstraints()
    constraints.weightx = 1.0
    constraints.fill = GridBagConstraints.HORIZONTAL
    panel.add(feature, constraints)
    panel.setSize(300, 800)
    repeat(3) { layoutTree(panel) }
    val expectedHeight = feature.height
    val description = UIUtil.findComponentOfType(feature, HtmlPane::class.java)!!
    assertThat(expectedHeight).isGreaterThan(3 * description.getFontMetrics(description.font).height)

    IJSwingUtilities.updateComponentTreeUI(panel)
    layoutTree(panel)

    assertThat(feature.height).isEqualTo(expectedHeight)
  }

  @Test
  fun htmlPaneKeepsCaretAtStart() {
    val pane = HtmlPane("content") { "" }
    assertThat(pane.caretPosition).isEqualTo(0)

    pane.updateUI()

    assertThat(pane.caretPosition).isEqualTo(0)
  }

  @Test
  fun tutorialButtonUpdatesFont() {
    val button = TutorialButton("label", "key") {}

    putUiDefault("Label.font", FontUIResource(Font.SERIF, Font.PLAIN, 12))
    button.updateUI()

    assertThat(button.text).contains("font-family: ${Font.SERIF};")
    assertThat(button.text).contains("label")
  }

  @Test
  fun linkButtonsKeepBorderAndIconGap() {
    putUiDefault("ButtonUI", DarculaButtonUI::class.java.name)
    putUiDefault("Button.border", BorderUIResource.EmptyBorderUIResource(7, 7, 7, 7))
    val tutorialButton = TutorialButton("label", "key") {}
    val bundle = TutorialCardTest.TestTutorialBundleData()
    val featuresPanel = FeaturesPanel(bundle, projectRule.project, TutorialCardTest.TestAnalyticsProvider(), null)
    val card = TutorialCard(featuresPanel, TutorialCardTest.TestTutorialData(), TutorialCardTest.TestFeatureData(), false, bundle)
    val backButtons = UIUtil.findComponentsOfType(card, NavigationButton::class.java)
    assertThat(backButtons).hasSize(2)

    tutorialButton.updateUI()
    SwingUtilities.updateComponentTreeUI(card)

    assertThat(tutorialButton.ui).isInstanceOf(DarculaButtonUI::class.java)
    assertThat(tutorialButton.iconTextGap).isEqualTo(5)
    (backButtons + tutorialButton).forEach { assertThat(it.insets).isEqualTo(Insets(0, 0, 0, 0)) }
  }

  @Test
  fun featureUpdatesFont() {
    val feature = FeatureEntryPoint(TestFeature(), {}, object : AnalyticsProvider {}, projectRule.project)

    putUiDefault("Label.font", FontUIResource(Font.SERIF, Font.PLAIN, 12))
    SwingUtilities.updateComponentTreeUI(feature)

    val label = UIUtil.findComponentsOfType(feature, JBLabel::class.java).single { it.text == "Feature" }
    assertThat(label.font.family).isEqualTo(Font.SERIF)
    assertThat(label.font.isBold).isTrue()
  }

  @Test
  fun tutorialCardUpdatesTitle() {
    val bundle = TutorialCardTest.TestTutorialBundleData()
    val featuresPanel = FeaturesPanel(bundle, projectRule.project, TutorialCardTest.TestAnalyticsProvider(), null)
    val tutorial = TutorialCardTest.TestTutorialData()
    val card = TutorialCard(featuresPanel, tutorial, TutorialCardTest.TestFeatureData(), true, bundle)
    val title = UIUtil.findComponentsOfType(card, JBLabel::class.java).single { it.text == tutorial.label }
    val oldFontSize = title.font.size

    putUiDefault("Label.font", FontUIResource(Font.SERIF, Font.PLAIN, 12))
    JBUIScale.setUserScaleFactorForTest(originalScale * 2)
    SwingUtilities.updateComponentTreeUI(card)

    assertThat(title.font.family).isEqualTo(Font.SERIF)
    assertThat(title.font.size).isGreaterThan(oldFontSize)
    assertThat(title.font.size).isEqualTo(JBUIScale.scaleFontSize(24f))
    assertThat(title.insets.left).isEqualTo(JBUIScale.scale(10))
  }

  @Test
  fun tutorialStepUpdatesFonts() {
    val step = createStep()

    putUiDefault("Label.font", FontUIResource(Font.SERIF, Font.PLAIN, 12))
    SwingUtilities.updateComponentTreeUI(step)

    val label = UIUtil.findComponentsOfType(step, JBLabel::class.java).single { it.text == "Step label" }
    assertThat(label.font.family).isEqualTo(Font.SERIF)
    assertThat(label.font.size).isEqualTo(JBUIScale.scaleFontSize(18f))
    val number = UIUtil.findComponentsOfType(step, JTextPane::class.java).single()
    assertThat(number.font.family).isEqualTo(Font.SERIF)
    assertThat(number.font.isBold).isTrue()
  }

  @Test
  fun stepNumberIsResizedWhenFontSizeChanges() {
    val step = createStep()
    val number = UIUtil.findComponentsOfType(step, JTextPane::class.java).single()
    assertThat(number.preferredSize).isEqualTo(JBUI.size(21, 21))

    JBUIScale.setUserScaleFactorForTest(originalScale * 2)
    SwingUtilities.updateComponentTreeUI(step)

    assertThat(number.preferredSize).isEqualTo(JBUI.size(21, 21))
    assertThat(number.minimumSize).isEqualTo(number.preferredSize)
    assertThat(number.maximumSize).isEqualTo(number.preferredSize)
    // The number must fit inside the circle:
    val insets = number.insets
    val available = number.preferredSize.height - insets.top - insets.bottom
    assertThat(number.getFontMetrics(number.font).height).isAtMost(available)
  }

  @Test
  fun codePaneIsResizedWhenFontSizeChanges() {
    val step = createStep()
    val code = UIUtil.findComponentsOfType(step, EditorTextField::class.java).single()
    val oldFontSize = code.font.size
    val oldHeight = code.minimumSize.height

    JBUIScale.setUserScaleFactorForTest(originalScale * 2)
    SwingUtilities.updateComponentTreeUI(step)

    assertThat(code.font.size).isGreaterThan(oldFontSize)
    assertThat(code.minimumSize.height).isGreaterThan(oldHeight)
    assertThat(code.preferredSize.height).isEqualTo(code.minimumSize.height)
  }

  @Test
  fun showingCodePaneIsResizedWhenFontSizeChanges() {
    val step = createStep()
    val code = UIUtil.findComponentsOfType(step, EditorTextField::class.java).single()
    // The editor is only kept while the component is in a hierarchy.
    step.addNotify()
    try {
      val editor = code.getEditor(false)!!
      val oldHeight = code.minimumSize.height
      assertThat(oldHeight).isEqualTo(expectedCodeHeight(code))

      JBUIScale.setUserScaleFactorForTest(originalScale * 2)
      SwingUtilities.updateComponentTreeUI(step)

      assertThat(code.getEditor(false)).isSameAs(editor)
      assertThat(code.minimumSize.height).isGreaterThan(oldHeight)
      assertThat(code.minimumSize.height).isEqualTo(expectedCodeHeight(code))
      assertThat(code.preferredSize.height).isEqualTo(code.minimumSize.height)

      JBUIScale.setUserScaleFactorForTest(originalScale)
      SwingUtilities.updateComponentTreeUI(step)

      assertThat(code.minimumSize.height).isEqualTo(oldHeight)
      assertThat(code.preferredSize.height).isEqualTo(oldHeight)
    } finally {
      step.removeNotify()
      // The editor is released in an invokeLater.
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
  }

  /** The height of the text, the padding of 5 above and below it, and the horizontal scrollbar with a margin of 2. */
  private fun expectedCodeHeight(code: EditorTextField): Int {
    val textHeight = code.getFontMetrics(code.font).height * code.document.lineCount
    return textHeight + 2 * 5 + code.getEditor(false)!!.scrollPane.horizontalScrollBar.preferredSize.height + 2
  }

  /** Overrides a UI default until the end of the test. */
  private fun putUiDefault(key: String, value: Any) {
    // Use the value returned by put(): it is null if there was no override, unlike get() which falls back to the look and feel defaults.
    // Restoring a value from get() would hide the defaults of the look and feel in later tests.
    val original = UIManager.put(key, value)
    if (key !in originalUiDefaults) {
      originalUiDefaults[key] = original
    }
  }

  private fun layoutTree(container: Container) {
    // Clear the sizes cached by the layout managers, like a revalidate would do for a visible component.
    UIUtil.uiTraverser(container).forEach { it.invalidate() }
    doLayoutTree(container)
  }

  private fun doLayoutTree(container: Container) {
    container.doLayout()
    container.components.filterIsInstance<Container>().forEach { doLayoutTree(it) }
  }

  private fun createStep() = TutorialStep(TestStep(), 0, {}, projectRule.project, false, false, UpdateUiTest::class.java)

  private fun HtmlPane.css(selector: String, attribute: CSS.Attribute): String =
    (document as HTMLDocument).styleSheet.getRule(selector).getAttribute(attribute).toString()

  private class TestFeature : FeatureData {
    override fun getName(): String = "Feature"

    override fun getIcon(): Icon? = null

    override fun getDescription(): String = "Some long text that wraps. ".repeat(10)

    override fun getTutorials(): List<TutorialData> = listOf()

    override fun setResourceClass(clazz: Class<*>) {}
  }

  private class TestStep : StepData {
    override fun getStepElements(): List<StepElementData> = listOf(CodeElement())

    override fun getLabel(): String = "Step label"

    override fun getBorder(): Border = BorderFactory.createEmptyBorder()
  }

  private class CodeElement : StepElementData {
    override fun getType(): StepElementType = StepElementType.CODE

    override fun getCode(): String = "int a = 1;\nint b = 2;\nint c = 3;"

    override fun getCodeType(): FileType? = null

    override fun getSection(): String? = null

    override fun getAction(): ActionData? = null

    override fun getImage(): DefaultTutorialBundle.Image? = null

    override fun getPanel(): DefaultTutorialBundle.Panel? = null
  }
}
