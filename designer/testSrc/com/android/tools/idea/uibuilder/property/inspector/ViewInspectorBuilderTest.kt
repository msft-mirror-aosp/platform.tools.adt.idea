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
package com.android.tools.idea.uibuilder.property.inspector

import com.android.AndroidXConstants.BOTTOM_NAVIGATION_VIEW
import com.android.AndroidXConstants.FLOATING_ACTION_BUTTON
import com.android.AndroidXConstants.TAB_LAYOUT
import com.android.AndroidXConstants.TEXT_INPUT_LAYOUT
import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_ADDITIONAL_PADDING_END_FOR_ICON
import com.android.SdkConstants.ATTR_ADDITIONAL_PADDING_START_FOR_ICON
import com.android.SdkConstants.ATTR_ADJUST_VIEW_BOUNDS
import com.android.SdkConstants.ATTR_BACKGROUND
import com.android.SdkConstants.ATTR_BACKGROUND_TINT
import com.android.SdkConstants.ATTR_BACKGROUND_TINT_MODE
import com.android.SdkConstants.ATTR_BORDER_WIDTH
import com.android.SdkConstants.ATTR_BOX_BACKGROUND_COLOR
import com.android.SdkConstants.ATTR_BOX_BACKGROUND_MODE
import com.android.SdkConstants.ATTR_BOX_COLLAPSED_PADDING_TOP
import com.android.SdkConstants.ATTR_BOX_STROKE_COLOR
import com.android.SdkConstants.ATTR_BOX_STROKE_WIDTH
import com.android.SdkConstants.ATTR_CHECKABLE
import com.android.SdkConstants.ATTR_CHECKED_CHIP
import com.android.SdkConstants.ATTR_CHECKED_ICON
import com.android.SdkConstants.ATTR_CHECKED_ICON_VISIBLE
import com.android.SdkConstants.ATTR_CHIP_ICON
import com.android.SdkConstants.ATTR_CHIP_ICON_VISIBLE
import com.android.SdkConstants.ATTR_CHIP_SPACING
import com.android.SdkConstants.ATTR_CHIP_SPACING_HORIZONTAL
import com.android.SdkConstants.ATTR_CHIP_SPACING_VERTICAL
import com.android.SdkConstants.ATTR_CLOSE_ICON
import com.android.SdkConstants.ATTR_CLOSE_ICON_VISIBLE
import com.android.SdkConstants.ATTR_COMPAT_PADDING
import com.android.SdkConstants.ATTR_CONTENT_DESCRIPTION
import com.android.SdkConstants.ATTR_CORNER_RADIUS
import com.android.SdkConstants.ATTR_COUNTER_ENABLED
import com.android.SdkConstants.ATTR_COUNTER_MAX_LENGTH
import com.android.SdkConstants.ATTR_COUNTER_OVERFLOW_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_COUNTER_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_CROP_TO_PADDING
import com.android.SdkConstants.ATTR_ELEVATION
import com.android.SdkConstants.ATTR_ERROR_ENABLED
import com.android.SdkConstants.ATTR_ERROR_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_FAB_ALIGNMENT_MODE
import com.android.SdkConstants.ATTR_FAB_ANIMATION_MODE
import com.android.SdkConstants.ATTR_FAB_CRADLE_MARGIN
import com.android.SdkConstants.ATTR_FAB_CRADLE_ROUNDED_CORNER_RADIUS
import com.android.SdkConstants.ATTR_FAB_CRADLE_VERTICAL_OFFSET
import com.android.SdkConstants.ATTR_FAB_CUSTOM_SIZE
import com.android.SdkConstants.ATTR_FAB_SIZE
import com.android.SdkConstants.ATTR_HELPER_TEXT
import com.android.SdkConstants.ATTR_HELPER_TEXT_ENABLED
import com.android.SdkConstants.ATTR_HELPER_TEXT_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_HIDE_MOTION_SPEC
import com.android.SdkConstants.ATTR_HINT
import com.android.SdkConstants.ATTR_HINT_ANIMATION_ENABLED
import com.android.SdkConstants.ATTR_HINT_ENABLED
import com.android.SdkConstants.ATTR_HINT_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_HOVERED_FOCUSED_TRANSLATION_Z
import com.android.SdkConstants.ATTR_ICON
import com.android.SdkConstants.ATTR_ICON_PADDING
import com.android.SdkConstants.ATTR_ICON_TINT
import com.android.SdkConstants.ATTR_ICON_TINT_MODE
import com.android.SdkConstants.ATTR_INSET_BOTTOM
import com.android.SdkConstants.ATTR_INSET_LEFT
import com.android.SdkConstants.ATTR_INSET_RIGHT
import com.android.SdkConstants.ATTR_INSET_TOP
import com.android.SdkConstants.ATTR_ITEM_BACKGROUND
import com.android.SdkConstants.ATTR_ITEM_HORIZONTAL_TRANSLATION_ENABLED
import com.android.SdkConstants.ATTR_ITEM_ICON_TINT
import com.android.SdkConstants.ATTR_ITEM_TEXT_COLOR
import com.android.SdkConstants.ATTR_LABEL_VISIBILITY_MODE
import com.android.SdkConstants.ATTR_MAX_IMAGE_SIZE
import com.android.SdkConstants.ATTR_MENU
import com.android.SdkConstants.ATTR_ON_CLICK
import com.android.SdkConstants.ATTR_PASSWORD_TOGGLE_CONTENT_DESCRIPTION
import com.android.SdkConstants.ATTR_PASSWORD_TOGGLE_DRAWABLE
import com.android.SdkConstants.ATTR_PASSWORD_TOGGLE_ENABLED
import com.android.SdkConstants.ATTR_PASSWORD_TOGGLE_TINT
import com.android.SdkConstants.ATTR_PASSWORD_TOGGLE_TINT_MODE
import com.android.SdkConstants.ATTR_PRESSED_TRANSLATION_Z
import com.android.SdkConstants.ATTR_RIPPLE_COLOR
import com.android.SdkConstants.ATTR_SCALE_TYPE
import com.android.SdkConstants.ATTR_SHOW_MOTION_SPEC
import com.android.SdkConstants.ATTR_SINGLE_LINE
import com.android.SdkConstants.ATTR_SINGLE_SELECTION
import com.android.SdkConstants.ATTR_SRC
import com.android.SdkConstants.ATTR_SRC_COMPAT
import com.android.SdkConstants.ATTR_STATE_LIST_ANIMATOR
import com.android.SdkConstants.ATTR_STROKE_COLOR
import com.android.SdkConstants.ATTR_STROKE_WIDTH
import com.android.SdkConstants.ATTR_STYLE
import com.android.SdkConstants.ATTR_TAB_BACKGROUND
import com.android.SdkConstants.ATTR_TAB_CONTENT_START
import com.android.SdkConstants.ATTR_TAB_GRAVITY
import com.android.SdkConstants.ATTR_TAB_ICON_TINT
import com.android.SdkConstants.ATTR_TAB_ICON_TINT_MODE
import com.android.SdkConstants.ATTR_TAB_INDICATOR
import com.android.SdkConstants.ATTR_TAB_INDICATOR_ANIMATION_DURATION
import com.android.SdkConstants.ATTR_TAB_INDICATOR_COLOR
import com.android.SdkConstants.ATTR_TAB_INDICATOR_FULL_WIDTH
import com.android.SdkConstants.ATTR_TAB_INDICATOR_GRAVITY
import com.android.SdkConstants.ATTR_TAB_INDICATOR_HEIGHT
import com.android.SdkConstants.ATTR_TAB_INLINE_LABEL
import com.android.SdkConstants.ATTR_TAB_MAX_WIDTH
import com.android.SdkConstants.ATTR_TAB_MIN_WIDTH
import com.android.SdkConstants.ATTR_TAB_MODE
import com.android.SdkConstants.ATTR_TAB_PADDING
import com.android.SdkConstants.ATTR_TAB_PADDING_BOTTOM
import com.android.SdkConstants.ATTR_TAB_PADDING_END
import com.android.SdkConstants.ATTR_TAB_PADDING_START
import com.android.SdkConstants.ATTR_TAB_PADDING_TOP
import com.android.SdkConstants.ATTR_TAB_RIPPLE_COLOR
import com.android.SdkConstants.ATTR_TAB_SELECTED_TEXT_COLOR
import com.android.SdkConstants.ATTR_TAB_TEXT_APPEARANCE
import com.android.SdkConstants.ATTR_TAB_TEXT_COLOR
import com.android.SdkConstants.ATTR_TAB_UNBOUNDED_RIPPLE
import com.android.SdkConstants.ATTR_TEXT
import com.android.SdkConstants.ATTR_TEXT_COLOR_HINT
import com.android.SdkConstants.ATTR_THEME
import com.android.SdkConstants.ATTR_TINT
import com.android.SdkConstants.ATTR_VISIBILITY
import com.android.SdkConstants.AUTO_URI
import com.android.SdkConstants.BOTTOM_APP_BAR
import com.android.SdkConstants.BUTTON
import com.android.SdkConstants.CHIP
import com.android.SdkConstants.CHIP_GROUP
import com.android.SdkConstants.IMAGE_VIEW
import com.android.SdkConstants.LINEAR_LAYOUT
import com.android.SdkConstants.MATERIAL_BUTTON
import com.android.SdkConstants.TOOLS_URI
import com.android.testutils.TestUtils.resolveWorkspacePath
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.addManifest
import com.android.tools.idea.uibuilder.property.NlPropertyType
import com.android.tools.idea.uibuilder.property.testutils.InspectorTestUtil
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.runReadAction
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ViewInspectorBuilderTest {

  @get:Rule val projectRule = AndroidProjectRule.withSdk()

  @Before
  fun setUp() {
    projectRule.fixture.testDataPath = resolveWorkspacePath("tools/adt/idea/designer/testData/property/").toString()
    addManifest(projectRule.fixture)
  }

  private fun attachViewInspector(
    builder: ViewInspectorBuilder,
    util: InspectorTestUtil,
    generator: CommonAttributesInspectorBuilder.TitleGenerator,
  ) = attachCommonSubBuilder(util, generator) { builder.attachToInspector(util.inspector, util.properties, it) { generator.title } }

  @Test
  fun testAllButtonProperties() {
    val util = InspectorTestUtil(projectRule, BUTTON)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      ANDROID_URI to ATTR_STATE_LIST_ANIMATOR,
      ANDROID_URI to ATTR_ON_CLICK,
      ANDROID_URI to ATTR_ELEVATION,
      ANDROID_URI to ATTR_BACKGROUND,
      ANDROID_URI to ATTR_BACKGROUND_TINT,
      ANDROID_URI to ATTR_BACKGROUND_TINT_MODE,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testButtonWithSomeMissingProperties() {
    val util = InspectorTestUtil(projectRule, BUTTON)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    util.removeProperty(ANDROID_URI, ATTR_BACKGROUND)
    util.removeProperty(ANDROID_URI, ATTR_BACKGROUND_TINT)
    util.removeProperty(ANDROID_URI, ATTR_ON_CLICK)
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      ANDROID_URI to ATTR_STATE_LIST_ANIMATOR,
      ANDROID_URI to ATTR_ELEVATION,
      ANDROID_URI to ATTR_BACKGROUND_TINT_MODE,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testImageViewWithAppCompatProperties() {
    val util = InspectorTestUtil(projectRule, IMAGE_VIEW)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addImageViewProperties(util, true)
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      AUTO_URI to ATTR_SRC_COMPAT,
      TOOLS_URI to ATTR_SRC_COMPAT,
      ANDROID_URI to ATTR_CONTENT_DESCRIPTION,
      ANDROID_URI to ATTR_BACKGROUND,
      ANDROID_URI to ATTR_SCALE_TYPE,
      ANDROID_URI to ATTR_ADJUST_VIEW_BOUNDS,
      ANDROID_URI to ATTR_CROP_TO_PADDING,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testImageViewWithoutAppCompatProperties() {
    val util = InspectorTestUtil(projectRule, IMAGE_VIEW)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    addImageViewProperties(util, false)
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_SRC,
      TOOLS_URI to ATTR_SRC,
      ANDROID_URI to ATTR_CONTENT_DESCRIPTION,
      ANDROID_URI to ATTR_BACKGROUND,
      ANDROID_URI to ATTR_SCALE_TYPE,
      ANDROID_URI to ATTR_ADJUST_VIEW_BOUNDS,
      ANDROID_URI to ATTR_CROP_TO_PADDING,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testBottomAppBar() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject("BottomAppBar.java", "src/java/com/google/android/material/bottomappbar/BottomAppBar.java")
    val util = InspectorTestUtil(projectRule, BOTTOM_APP_BAR, parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      AUTO_URI to ATTR_BACKGROUND_TINT,
      AUTO_URI to ATTR_FAB_ALIGNMENT_MODE,
      AUTO_URI to ATTR_FAB_ANIMATION_MODE,
      AUTO_URI to ATTR_FAB_CRADLE_MARGIN,
      AUTO_URI to ATTR_FAB_CRADLE_ROUNDED_CORNER_RADIUS,
      AUTO_URI to ATTR_FAB_CRADLE_VERTICAL_OFFSET,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testMaterialButton() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject("AppCompatButton.java", "src/java/android/support/v7/widget/MaterialButton.java")
    projectRule.fixture.copyFileToProject("MaterialButton.java", "src/java/com/google/android/material/button/MaterialButton.java")
    val util = InspectorTestUtil(projectRule, MATERIAL_BUTTON, parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    assertThat(util.inspector.lines).hasSize(2)
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      ANDROID_URI to ATTR_STATE_LIST_ANIMATOR,
      ANDROID_URI to ATTR_ON_CLICK,
      ANDROID_URI to ATTR_ELEVATION,
      ANDROID_URI to ATTR_INSET_LEFT,
      ANDROID_URI to ATTR_INSET_RIGHT,
      ANDROID_URI to ATTR_INSET_TOP,
      ANDROID_URI to ATTR_INSET_BOTTOM,
      ANDROID_URI to ATTR_BACKGROUND,
      AUTO_URI to ATTR_BACKGROUND_TINT,
      AUTO_URI to ATTR_BACKGROUND_TINT_MODE,
      AUTO_URI to ATTR_ICON,
      AUTO_URI to ATTR_ICON_PADDING,
      AUTO_URI to ATTR_ICON_TINT,
      AUTO_URI to ATTR_ICON_TINT_MODE,
      AUTO_URI to ATTR_ADDITIONAL_PADDING_START_FOR_ICON,
      AUTO_URI to ATTR_ADDITIONAL_PADDING_END_FOR_ICON,
      AUTO_URI to ATTR_STROKE_COLOR,
      AUTO_URI to ATTR_STROKE_WIDTH,
      AUTO_URI to ATTR_CORNER_RADIUS,
      AUTO_URI to ATTR_RIPPLE_COLOR,
    )
  }

  @Test
  fun testChipGroup() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject("ChipGroup.java", "src/java/com/google/android/material/chip/ChipGroup.java")
    val util = InspectorTestUtil(projectRule, CHIP_GROUP, parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      AUTO_URI to ATTR_CHIP_SPACING,
      AUTO_URI to ATTR_CHIP_SPACING_HORIZONTAL,
      AUTO_URI to ATTR_CHIP_SPACING_VERTICAL,
      AUTO_URI to ATTR_SINGLE_LINE,
      AUTO_URI to ATTR_SINGLE_SELECTION,
      AUTO_URI to ATTR_CHECKED_CHIP,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testChip() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject("AppCompatCheckBox.java", "src/java/android/support/v7/widget/AppCompatCheckBox.java")
    projectRule.fixture.copyFileToProject("Chip.java", "src/java/com/google/android/material/chip/Chip.java")
    projectRule.fixture.copyFileToProject("ChipGroup.java", "src/java/com/google/android/material/chip/ChipGroup.java")
    val util = InspectorTestUtil(projectRule, CHIP, parentTag = CHIP_GROUP)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      ANDROID_URI to ATTR_CHECKABLE,
      ANDROID_URI to ATTR_TEXT,
      AUTO_URI to ATTR_CHIP_ICON,
      AUTO_URI to ATTR_CHIP_ICON_VISIBLE,
      AUTO_URI to ATTR_CHECKED_ICON,
      AUTO_URI to ATTR_CHECKED_ICON_VISIBLE,
      AUTO_URI to ATTR_CLOSE_ICON,
      AUTO_URI to ATTR_CLOSE_ICON_VISIBLE,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testBottomNavigationView() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject("BottomNavigationView.java", "src/java/android/support/design/widget/BottomNavigationView.java")
    val util = InspectorTestUtil(projectRule, BOTTOM_NAVIGATION_VIEW.oldName(), parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      AUTO_URI to ATTR_ITEM_HORIZONTAL_TRANSLATION_ENABLED,
      AUTO_URI to ATTR_LABEL_VISIBILITY_MODE,
      AUTO_URI to ATTR_ITEM_ICON_TINT,
      AUTO_URI to ATTR_MENU,
      AUTO_URI to ATTR_ITEM_BACKGROUND,
      AUTO_URI to ATTR_ITEM_TEXT_COLOR,
      AUTO_URI to ATTR_ELEVATION,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testBottomNavigationViewX() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject(
      "BottomNavigationViewX.java",
      "src/java/com/google/android/material/bottomnavigation/BottomNavigationView.java",
    )
    val util = InspectorTestUtil(projectRule, BOTTOM_NAVIGATION_VIEW.newName(), parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      AUTO_URI to ATTR_ITEM_HORIZONTAL_TRANSLATION_ENABLED,
      AUTO_URI to ATTR_LABEL_VISIBILITY_MODE,
      AUTO_URI to ATTR_ITEM_ICON_TINT,
      AUTO_URI to ATTR_MENU,
      AUTO_URI to ATTR_ITEM_BACKGROUND,
      AUTO_URI to ATTR_ITEM_TEXT_COLOR,
      AUTO_URI to ATTR_ELEVATION,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testFloatingActionButton() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject(
      "FloatingActionButton.java",
      "src/java/android/support/design/floatingactionbutton/FloatingActionButton.java",
    )
    val util = InspectorTestUtil(projectRule, FLOATING_ACTION_BUTTON.oldName(), parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_SRC,
      "" to ATTR_STYLE,
      AUTO_URI to ATTR_BACKGROUND_TINT,
      AUTO_URI to ATTR_BACKGROUND_TINT_MODE,
      AUTO_URI to ATTR_RIPPLE_COLOR,
      ANDROID_URI to ATTR_TINT,
      AUTO_URI to ATTR_FAB_SIZE,
      AUTO_URI to ATTR_FAB_CUSTOM_SIZE,
      AUTO_URI to ATTR_ELEVATION,
      AUTO_URI to ATTR_HOVERED_FOCUSED_TRANSLATION_Z,
      AUTO_URI to ATTR_PRESSED_TRANSLATION_Z,
      AUTO_URI to ATTR_BORDER_WIDTH,
      AUTO_URI to ATTR_COMPAT_PADDING,
      AUTO_URI to ATTR_MAX_IMAGE_SIZE,
      AUTO_URI to ATTR_SHOW_MOTION_SPEC,
      AUTO_URI to ATTR_HIDE_MOTION_SPEC,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testFloatingActionButtonX() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject(
      "FloatingActionButtonX.java",
      "src/java/com/google/android/material/floatingactionbutton/FloatingActionButton.java",
    )
    val util = InspectorTestUtil(projectRule, FLOATING_ACTION_BUTTON.newName(), parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_SRC,
      "" to ATTR_STYLE,
      AUTO_URI to ATTR_BACKGROUND_TINT,
      AUTO_URI to ATTR_BACKGROUND_TINT_MODE,
      AUTO_URI to ATTR_RIPPLE_COLOR,
      ANDROID_URI to ATTR_TINT,
      AUTO_URI to ATTR_FAB_SIZE,
      AUTO_URI to ATTR_FAB_CUSTOM_SIZE,
      AUTO_URI to ATTR_ELEVATION,
      AUTO_URI to ATTR_HOVERED_FOCUSED_TRANSLATION_Z,
      AUTO_URI to ATTR_PRESSED_TRANSLATION_Z,
      AUTO_URI to ATTR_BORDER_WIDTH,
      AUTO_URI to ATTR_COMPAT_PADDING,
      AUTO_URI to ATTR_MAX_IMAGE_SIZE,
      AUTO_URI to ATTR_SHOW_MOTION_SPEC,
      AUTO_URI to ATTR_HIDE_MOTION_SPEC,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testTabLayout() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject("TabLayout.java", "src/java/android/support/design/TabLayout.java")
    val util = InspectorTestUtil(projectRule, TAB_LAYOUT.oldName(), parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      AUTO_URI to ATTR_TAB_INDICATOR_COLOR,
      AUTO_URI to ATTR_TAB_INDICATOR_HEIGHT,
      AUTO_URI to ATTR_TAB_CONTENT_START,
      AUTO_URI to ATTR_TAB_BACKGROUND,
      AUTO_URI to ATTR_TAB_INDICATOR,
      AUTO_URI to ATTR_TAB_INDICATOR_GRAVITY,
      AUTO_URI to ATTR_TAB_INDICATOR_ANIMATION_DURATION,
      AUTO_URI to ATTR_TAB_INDICATOR_FULL_WIDTH,
      AUTO_URI to ATTR_TAB_MODE,
      AUTO_URI to ATTR_TAB_GRAVITY,
      AUTO_URI to ATTR_TAB_INLINE_LABEL,
      AUTO_URI to ATTR_TAB_MIN_WIDTH,
      AUTO_URI to ATTR_TAB_MAX_WIDTH,
      AUTO_URI to ATTR_TAB_TEXT_APPEARANCE,
      AUTO_URI to ATTR_TAB_TEXT_COLOR,
      AUTO_URI to ATTR_TAB_SELECTED_TEXT_COLOR,
      AUTO_URI to ATTR_TAB_PADDING,
      AUTO_URI to ATTR_TAB_PADDING_START,
      AUTO_URI to ATTR_TAB_PADDING_END,
      AUTO_URI to ATTR_TAB_PADDING_TOP,
      AUTO_URI to ATTR_TAB_PADDING_BOTTOM,
      AUTO_URI to ATTR_TAB_ICON_TINT,
      AUTO_URI to ATTR_TAB_ICON_TINT_MODE,
      AUTO_URI to ATTR_TAB_RIPPLE_COLOR,
      AUTO_URI to ATTR_TAB_UNBOUNDED_RIPPLE,
      ANDROID_URI to ATTR_THEME,
      ANDROID_URI to ATTR_BACKGROUND,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testTabLayoutX() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject("TabLayoutX.java", "src/java/com/google/android/material/tabs/TabLayout.java")
    val util = InspectorTestUtil(projectRule, TAB_LAYOUT.newName(), parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      "" to ATTR_STYLE,
      AUTO_URI to ATTR_TAB_INDICATOR_COLOR,
      AUTO_URI to ATTR_TAB_INDICATOR_HEIGHT,
      AUTO_URI to ATTR_TAB_CONTENT_START,
      AUTO_URI to ATTR_TAB_BACKGROUND,
      AUTO_URI to ATTR_TAB_INDICATOR,
      AUTO_URI to ATTR_TAB_INDICATOR_GRAVITY,
      AUTO_URI to ATTR_TAB_INDICATOR_ANIMATION_DURATION,
      AUTO_URI to ATTR_TAB_INDICATOR_FULL_WIDTH,
      AUTO_URI to ATTR_TAB_MODE,
      AUTO_URI to ATTR_TAB_GRAVITY,
      AUTO_URI to ATTR_TAB_INLINE_LABEL,
      AUTO_URI to ATTR_TAB_MIN_WIDTH,
      AUTO_URI to ATTR_TAB_MAX_WIDTH,
      AUTO_URI to ATTR_TAB_TEXT_APPEARANCE,
      AUTO_URI to ATTR_TAB_TEXT_COLOR,
      AUTO_URI to ATTR_TAB_SELECTED_TEXT_COLOR,
      AUTO_URI to ATTR_TAB_PADDING,
      AUTO_URI to ATTR_TAB_PADDING_START,
      AUTO_URI to ATTR_TAB_PADDING_END,
      AUTO_URI to ATTR_TAB_PADDING_TOP,
      AUTO_URI to ATTR_TAB_PADDING_BOTTOM,
      AUTO_URI to ATTR_TAB_ICON_TINT,
      AUTO_URI to ATTR_TAB_ICON_TINT_MODE,
      AUTO_URI to ATTR_TAB_RIPPLE_COLOR,
      AUTO_URI to ATTR_TAB_UNBOUNDED_RIPPLE,
      ANDROID_URI to ATTR_THEME,
      ANDROID_URI to ATTR_BACKGROUND,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testTextInputLayout() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject("TextInputLayout.java", "src/java/android/support/design/text/TextInputLayout.java")
    val util = InspectorTestUtil(projectRule, TEXT_INPUT_LAYOUT.oldName(), parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_TEXT_COLOR_HINT,
      ANDROID_URI to ATTR_HINT,
      AUTO_URI to ATTR_HINT_ENABLED,
      AUTO_URI to ATTR_HINT_ANIMATION_ENABLED,
      AUTO_URI to ATTR_HINT_TEXT_APPEARANCE,
      AUTO_URI to ATTR_HELPER_TEXT,
      AUTO_URI to ATTR_HELPER_TEXT_ENABLED,
      AUTO_URI to ATTR_HELPER_TEXT_TEXT_APPEARANCE,
      AUTO_URI to ATTR_ERROR_ENABLED,
      AUTO_URI to ATTR_ERROR_TEXT_APPEARANCE,
      AUTO_URI to ATTR_COUNTER_ENABLED,
      AUTO_URI to ATTR_COUNTER_MAX_LENGTH,
      AUTO_URI to ATTR_COUNTER_TEXT_APPEARANCE,
      AUTO_URI to ATTR_COUNTER_OVERFLOW_TEXT_APPEARANCE,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_ENABLED,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_DRAWABLE,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_CONTENT_DESCRIPTION,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_TINT,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_TINT_MODE,
      AUTO_URI to ATTR_BOX_BACKGROUND_MODE,
      AUTO_URI to ATTR_BOX_COLLAPSED_PADDING_TOP,
      AUTO_URI to ATTR_BOX_STROKE_COLOR,
      AUTO_URI to ATTR_BOX_BACKGROUND_COLOR,
      AUTO_URI to ATTR_BOX_STROKE_WIDTH,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  @Test
  fun testTextInputLayoutX() {
    projectRule.fixture.copyFileToProject("material.xml", "res/values/material.xml")
    projectRule.fixture.copyFileToProject("TextInputLayoutX.java", "src/java/com/google/android/material/textfield/TextInputLayout.java")
    val util = InspectorTestUtil(projectRule, TEXT_INPUT_LAYOUT.newName(), parentTag = LINEAR_LAYOUT)
    val builder = ViewInspectorBuilder(projectRule.project)
    val generator = CommonAttributesInspectorBuilder.TitleGenerator(util.inspector)
    util.loadProperties()
    runReadAction { attachViewInspector(builder, util, generator) }
    util.checkTitle(0, InspectorSection.COMMON.title)
    util.checkTableItems(
      1,
      ANDROID_URI to ATTR_TEXT_COLOR_HINT,
      ANDROID_URI to ATTR_HINT,
      AUTO_URI to ATTR_HINT_ENABLED,
      AUTO_URI to ATTR_HINT_ANIMATION_ENABLED,
      AUTO_URI to ATTR_HINT_TEXT_APPEARANCE,
      AUTO_URI to ATTR_HELPER_TEXT,
      AUTO_URI to ATTR_HELPER_TEXT_ENABLED,
      AUTO_URI to ATTR_HELPER_TEXT_TEXT_APPEARANCE,
      AUTO_URI to ATTR_ERROR_ENABLED,
      AUTO_URI to ATTR_ERROR_TEXT_APPEARANCE,
      AUTO_URI to ATTR_COUNTER_ENABLED,
      AUTO_URI to ATTR_COUNTER_MAX_LENGTH,
      AUTO_URI to ATTR_COUNTER_TEXT_APPEARANCE,
      AUTO_URI to ATTR_COUNTER_OVERFLOW_TEXT_APPEARANCE,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_ENABLED,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_DRAWABLE,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_CONTENT_DESCRIPTION,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_TINT,
      AUTO_URI to ATTR_PASSWORD_TOGGLE_TINT_MODE,
      AUTO_URI to ATTR_BOX_BACKGROUND_MODE,
      AUTO_URI to ATTR_BOX_COLLAPSED_PADDING_TOP,
      AUTO_URI to ATTR_BOX_STROKE_COLOR,
      AUTO_URI to ATTR_BOX_BACKGROUND_COLOR,
      AUTO_URI to ATTR_BOX_STROKE_WIDTH,
    )
    assertThat(util.inspector.lines).hasSize(2)
  }

  private fun addImageViewProperties(util: InspectorTestUtil, withAppCompat: Boolean) {
    if (withAppCompat) {
      util.addProperty(AUTO_URI, ATTR_SRC_COMPAT, NlPropertyType.DRAWABLE)
    } else {
      util.addProperty(ANDROID_URI, ATTR_SRC, NlPropertyType.DRAWABLE)
    }
    util.addProperty(ANDROID_URI, ATTR_CONTENT_DESCRIPTION, NlPropertyType.STRING)
    util.addProperty(ANDROID_URI, ATTR_BACKGROUND, NlPropertyType.DRAWABLE)
    util.addProperty(ANDROID_URI, ATTR_SCALE_TYPE, NlPropertyType.INTEGER)
    util.addProperty(ANDROID_URI, ATTR_ADJUST_VIEW_BOUNDS, NlPropertyType.THREE_STATE_BOOLEAN)
    util.addProperty(ANDROID_URI, ATTR_CROP_TO_PADDING, NlPropertyType.THREE_STATE_BOOLEAN)
    util.addProperty(ANDROID_URI, ATTR_VISIBILITY, NlPropertyType.ENUM)
  }
}
