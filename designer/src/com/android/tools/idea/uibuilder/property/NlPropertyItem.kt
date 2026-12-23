/*
 * Copyright (C) 2017 The Android Open Source Project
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
package com.android.tools.idea.uibuilder.property

import com.android.SdkConstants
import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_BACKGROUND
import com.android.SdkConstants.ATTR_ID
import com.android.SdkConstants.ATTR_PARENT_TAG
import com.android.SdkConstants.AUTO_URI
import com.android.SdkConstants.NULL_RESOURCE
import com.android.SdkConstants.TOOLS_URI
import com.android.ide.common.rendering.api.AttributeFormat
import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.ide.common.rendering.api.ResourceReference
import com.android.ide.common.rendering.api.ResourceValue
import com.android.ide.common.resources.ResourceItem
import com.android.ide.common.resources.ResourceItemWithVisibility
import com.android.ide.common.resources.ResourceResolver
import com.android.ide.common.resources.ResourceVisitor
import com.android.ide.common.resources.configuration.FolderConfiguration
import com.android.resources.ResourceType
import com.android.resources.ResourceVisibility
import com.android.tools.adtui.model.stdui.EDITOR_NO_ERROR
import com.android.tools.adtui.model.stdui.EditingErrorCategory
import com.android.tools.adtui.model.stdui.EditingSupport
import com.android.tools.adtui.model.stdui.EditorCompletion
import com.android.tools.configurations.Configuration
import com.android.tools.dom.attrs.AttributeDefinition
import com.android.tools.fonts.Fonts.Companion.AVAILABLE_FAMILIES
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlModel
import com.android.tools.idea.psi.TagToClassMapper
import com.android.tools.idea.res.StudioResourceRepositoryManager
import com.android.tools.idea.uibuilder.property.support.ColorSelectionAction
import com.android.tools.idea.uibuilder.property.support.EmptyBrowseActionIconButton
import com.android.tools.idea.uibuilder.property.support.HelpActions
import com.android.tools.idea.uibuilder.property.support.IdEnumSupport
import com.android.tools.idea.uibuilder.property.support.OpenResourceManagerAction
import com.android.tools.idea.uibuilder.property.support.ToggleShowResolvedValueAction
import com.android.tools.property.panel.api.ActionIconButton
import com.android.tools.property.panel.api.HelpSupport
import com.android.tools.property.panel.api.PropertyItem
import com.android.utils.HashCodes
import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlTag
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.text.nullize
import icons.StudioIcons
import java.awt.Color
import javax.swing.Icon
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.android.dom.AndroidDomUtil
import org.jetbrains.annotations.VisibleForTesting

/**
 * [PropertyItem] for Nele layouts, menus, preferences.
 *
 * Enables editing of attributes from an XmlTag that is wrapped in one or more [NlComponent]s. If there are multiple components only common
 * values are shown. Setting the [value] property writes the value back to all components.
 *
 * Resolved values are computed using the [ResourceResolver] from the current [Configuration]. If the user changes the current configuration
 * the properties panel should be updated with potentially different resolved values.
 *
 * The [componentName] if present is the name of the View component that this property was defined on. If it is not present the origin of
 * the property is unknown.
 */
open class NlPropertyItem
@VisibleForTesting
internal constructor(
  override val namespace: String,
  override val name: String,
  open val type: NlPropertyType,
  open val definition: AttributeDefinition?,
  open val componentName: String,
  open val libraryName: String,
  val model: NlPropertiesModel,
  open val components: List<NlComponent>,
  val supervisorScope: CoroutineScope,
) : PropertyItem {
  constructor(
    namespace: String,
    name: String,
    type: NlPropertyType,
    definition: AttributeDefinition?,
    componentName: String,
    libraryName: String,
    model: NlPropertiesModel,
    components: List<NlComponent>,
  ) : this(
    namespace,
    name,
    type,
    definition,
    componentName,
    libraryName,
    model,
    components,
    model.supervisorScope,
  )

  override fun toString(): String {
    return "$namespace:$name=\"$value\""
  }

  override var value: String?
    get() = if (model.showResolvedValues) model.getResolvedPropertyValue(this) else rawValue
    set(value) {
      val undoManager = UndoManager.getInstance(project)
      if (undoManager.isUndoInProgress || undoManager.isRedoInProgress) {
        // b/134522901: Avoid updating the property during undo/redo
        return
      }

      model.setPropertyValue(this, value)
    }

  override val defaultValue: String?
    get() = model.provideDefaultValue(this)

  fun resolveDefaultValue(defValue: ResourceValue?): String? = createValueResolver().resolveDefaultValue(defValue)

  override val namespaceIcon: Icon?
    get() =
      when (namespace) {
        "",
        ANDROID_URI,
        AUTO_URI -> null
        TOOLS_URI -> StudioIcons.LayoutEditor.Properties.TOOLS_ATTRIBUTE
        else -> StudioIcons.LayoutEditor.Toolbar.INSERT_VERT_CHAIN
      }

  override val tooltipForValue: String
    get() = computeTooltipForValue()

  override val isReference: Boolean
    get() = isReferenceValue(rawValue)

  open val rawValue: String?
    get() = model.getPropertyValue(this)

  override val resolvedValue: String?
    get() = model.getResolvedPropertyValue(this)

  open val delegate: NlPropertyItem?
    get() = this

  // TODO: Change the namespace property above to be of type ResourceReference
  val asReference: ResourceReference?
    get() {
      val ns = ResourceNamespace.fromNamespaceUri(namespace) ?: return null
      return ResourceReference.attr(ns, name)
    }

  // Resolves XML namespace prefixes from the tag, since IdeResourcesUtil.getNamespaceResolver
  // returns TOOLS_ONLY. This property can be accessed from a non UI thread.
  val namespaceResolver: ResourceNamespace.Resolver
    get() {
      val app = ApplicationManager.getApplication()
      if (app.isDispatchThread) {
        // Never read PSI on the EDT; use the namespaces cached with the property values.
        return model.getCachedNamespaceResolver(firstComponent) ?: ResourceNamespace.Resolver.EMPTY_RESOLVER
      }
      val element = firstTag ?: return ResourceNamespace.Resolver.EMPTY_RESOLVER

      fun withTag(compute: (XmlTag) -> String?): String? {
        return ReadAction.compute<String, RuntimeException> {
          if (!element.isValid) {
            null
          } else {
            val tag = PsiTreeUtil.getParentOfType(element, XmlTag::class.java, false)
            tag?.let(compute).let(StringUtil::nullize)
          }
        }
      }

      return object : ResourceNamespace.Resolver {
        override fun uriToPrefix(namespaceUri: String): String? = withTag { tag -> tag.getPrefixByNamespace(namespaceUri) }

        override fun prefixToUri(namespacePrefix: String): String? = withTag { tag -> tag.getNamespaceByPrefix(namespacePrefix).nullize() }
      }
    }

  override val helpSupport =
    object : HelpSupport {
      override val help = HelpActions.help
      override val secondaryHelp = HelpActions.secondaryHelp

      override fun browse() {
        model.browseToValue(this@NlPropertyItem)
      }
    }

  override val editingSupport =
    object : EditingSupport {
      override val completion: EditorCompletion = { getCompletionValues() }
      override val allowCustomValues: Boolean
        get() = type.allowCustomValues

      override val validation = { text: String? -> if (text == null) cachedValidation() else validate(text) }
      override val execution = { runnable: Runnable -> ApplicationManager.getApplication().executeOnPooledThread(runnable) }
      override val uiExecution = { runnable: Runnable -> ApplicationManager.getApplication().invokeLater(runnable) }
    }

  val designProperty: NlPropertyItem
    get() =
      if (namespace == TOOLS_URI) this else NlPropertyItem(TOOLS_URI, name, type, definition, componentName, libraryName, model, components)

  override fun equals(other: Any?) =
    when (other) {
      is NlPropertyItem -> namespace == other.namespace && name == other.name
      else -> false
    }

  override fun hashCode() = HashCodes.mix(namespace.hashCode(), name.hashCode())

  internal fun createValueResolver(resolver: ResourceResolver? = model.resolver): PropertyValueResolver =
    PropertyValueResolver.forComponent(firstComponent, model.facet, namespaceResolver, resolver)

  internal fun resolveValue(value: String?): String? = createValueResolver().resolveValue(value)

  fun resolveValueAsReference(value: String?): ResourceReference? = createValueResolver(resolver = null).resolveValueAsReference(value)

  fun resolveValueAsColor(value: String?): Color? = createValueResolver().resolveValueAsColor(value)

  fun getFolderConfiguration(): FolderConfiguration? {
    return nlModel?.configuration?.fullConfig
  }

  val tagName: String
    get() {
      val tagName = firstComponent?.tagName ?: return ""
      for (component in components) {
        if (component.tagName != tagName) {
          return ""
        }
      }
      return tagName
    }

  protected open val firstComponent: NlComponent?
    get() = components.firstOrNull()

  val project: Project
    get() = model.facet.module.project

  internal val firstTag: XmlTag?
    get() = ReadAction.compute<XmlTag?, RuntimeException> { firstComponent?.backend?.tag }

  private val nlModel: NlModel?
    get() = firstComponent?.model

  private fun computeTooltipForValue(): String {
    val currentValue = rawValue
    val defaultValue = defaultValue
    val resolvedValue = resolvedValue
    val actualValue = resolvedValue ?: defaultValue
    if (currentValue == actualValue) return ""
    val defaultText = if (currentValue == null) "[default] " else ""
    val keyStroke = KeymapUtil.getShortcutText(ToggleShowResolvedValueAction.SHORTCUT)
    val resolvedText = if (resolvedValue != currentValue) " = \"$resolvedValue\" ($keyStroke)" else ""
    return "$defaultText\"${currentValue?:defaultValue}\"$resolvedText"
  }

  // Note: This can be called from a non UI thread.
  open fun getCompletionValues(): List<String> {
    if (namespace == TOOLS_URI && name == ATTR_PARENT_TAG) {
      val tags =
        ReadAction.compute<Collection<String>, RuntimeException> {
            AndroidDomUtil.removeUnambiguousNames(
              TagToClassMapper.getInstance(model.facet.module).getClassMap(SdkConstants.CLASS_VIEWGROUP)
            )
          }
          .toMutableList()
      tags.sort()
      return tags
    }
    if (type == NlPropertyType.ID) {
      return IdEnumSupport(this).values.mapNotNull { it.value }
    }
    val values = mutableListOf<String>()
    val attrDefinition = definition
    if (attrDefinition != null && attrDefinition.values.isNotEmpty()) {
      values.addAll(attrDefinition.values)
    }
    val repositoryManager = StudioResourceRepositoryManager.getInstance(model.facet)
    val localRepository = repositoryManager.appResources
    val frameworkRepository = repositoryManager.getFrameworkResources(emptySet())
    val types = type.resourceTypes
    val toName = { item: ResourceItem ->
      item.referenceToSelf.getRelativeResourceUrl(ResourceNamespace.RES_AUTO, namespaceResolver).toString()
    }
    if (types.isNotEmpty()) {
      // Resources may contain multiple entries for the same name
      val valueSet = mutableSetOf<String>()

      // Local resources.
      for (type in types) {
        localRepository.getResources(ResourceNamespace.RES_AUTO, type).values().filter { it.libraryName == null }.mapTo(valueSet, toName)
      }

      // Sort and add to the result list:
      values.addAll(valueSet.sorted())
      valueSet.clear()

      val publicResources = mutableSetOf<ResourceItem>()
      // AAR resources.
      localRepository.accept(
        object : ResourceVisitor {
          override fun visit(resourceItem: ResourceItem): ResourceVisitor.VisitResult {
            if (
              resourceItem is ResourceItemWithVisibility &&
                resourceItem.visibility == ResourceVisibility.PUBLIC &&
                resourceItem.libraryName != null
            ) {
              publicResources.add(resourceItem)
            }
            return ResourceVisitor.VisitResult.CONTINUE
          }

          override fun shouldVisitResourceType(resourceType: ResourceType): Boolean {
            return types.contains(resourceType)
          }
        }
      )

      // Sort and add to the result list:
      values.addAll(publicResources.map(toName).sorted())
      valueSet.clear()

      // Framework resources.
      for (type in types) {
        frameworkRepository?.getPublicResources(ResourceNamespace.ANDROID, type)?.mapTo(valueSet, toName)
      }

      // Sort and add to the result list:
      values.addAll(valueSet.sorted())
    }
    if (type == NlPropertyType.FONT) {
      values.addAll(AVAILABLE_FAMILIES)
    }
    return values
  }

  /**
   * Returns the validation of the saved value, computed on a background thread when the property values were read.
   *
   * This is used when painting, where PSI must not be read. Must be called on the EDT: the result comes from [PropertyValueCache]. Lint
   * issues are always looked up live (in memory), since they may arrive or disappear after the values were read.
   */
  @RequiresEdt
  open fun cachedValidation(): Pair<EditingErrorCategory, String> {
    val currentValue = rawValue.nullize() ?: return EDITOR_NO_ERROR
    return model.getCachedValidation(this) ?: lintValidation(currentValue) ?: EDITOR_NO_ERROR
  }

  /**
   * Validates [text], or the saved value if [text] is null.
   *
   * This may read PSI and resolve resources, so it must not be called while painting. Use [cachedValidation] instead.
   */
  open fun validate(text: String?): Pair<EditingErrorCategory, String> {
    val value = (text ?: rawValue).nullize() ?: return EDITOR_NO_ERROR
    return validateWithoutLint(value) { createValueResolver() } ?: lintValidation(value) ?: EDITOR_NO_ERROR
  }

  /**
   * Validates [value] without lint: returns an error or warning, [EDITOR_NO_ERROR] if the value is valid and lint issues should not be
   * shown, or null if lint issues decide. This is the part of [validate] that is cached, since it may read PSI.
   *
   * [valueResolverProvider] provides the resolver for references, and is only called if [value] must be resolved. Unresolved references are
   * not reported if that resolver has no resources yet. When reading a snapshot, it must provide the resolver of the snapshot rather than a
   * new one from [createValueResolver]: the resources of the model may be loaded or reset while the snapshot is read.
   */
  internal open fun validateWithoutLint(
    value: String,
    valueResolverProvider: () -> PropertyValueResolver,
  ): Pair<EditingErrorCategory, String>? =
    when {
      value.startsWith("@") -> validateResourceReference(value, valueResolverProvider)
      value.startsWith("?") -> validateThemeReference(value, valueResolverProvider())
      else -> validateExplicitValue(value)
    }

  /** Validates the resource reference [text]. See [validateWithoutLint] for [valueResolverProvider]. */
  internal fun validateResourceReference(
    text: String,
    valueResolverProvider: () -> PropertyValueResolver,
  ): Pair<EditingErrorCategory, String>? {
    if (text == NULL_RESOURCE) {
      return EDITOR_NO_ERROR
    }
    val parsed =
      org.jetbrains.android.dom.resources.ResourceValue.parse(text, true, true, false)
        ?: return Pair(EditingErrorCategory.ERROR, "Invalid syntax")
    val error = parsed.errorMessage
    if (error != null) {
      return Pair(EditingErrorCategory.ERROR, error)
    }
    // Only the exact text "@null" is a null reference. With a package (e.g. "@android:null") it is invalid, but has no error message.
    val parsedType = parsed.type ?: return Pair(EditingErrorCategory.ERROR, "Invalid syntax")
    if (parsedType == ResourceType.SAMPLE_DATA) {
      // TODO: Check the syntax and type of the sample data
      return EDITOR_NO_ERROR
    }
    val allowedResourceTypes =
      if (type == NlPropertyType.ENUM && definition?.formats?.contains(AttributeFormat.INTEGER) == true) {
        type.resourceTypes + ResourceType.INTEGER
      } else {
        type.resourceTypes
      }
    if (!allowedResourceTypes.contains(parsedType)) {
      val expected = allowedResourceTypes.joinToString { it.getName() }
      val message =
        when {
          allowedResourceTypes.size > 1 -> "Unexpected resource type: '${parsedType.getName()}' expected one of: $expected"
          else -> "Unexpected resource type: '${parsedType.getName()}' expected: $expected"
        }
      return Pair(EditingErrorCategory.ERROR, message)
    }
    val valueResolver = valueResolverProvider()
    if (!valueResolver.hasResolver) {
      // If the resolver is not ready: Do not report unresolved symbols.
      return null
    }
    val value = valueResolver.asResourceValue(text)
    return if (value == null) Pair(EditingErrorCategory.ERROR, "Cannot resolve symbol: '${parsed.resourceName}'") else null
  }

  private fun validateThemeReference(text: String, valueResolver: PropertyValueResolver): Pair<EditingErrorCategory, String>? {
    if (!valueResolver.hasResolver) {
      // If the resolver is not ready: Do not report unresolved symbols.
      return null
    }
    val value = valueResolver.asResourceValue(text)
    return if (value == null) Pair(EditingErrorCategory.ERROR, "Cannot resolve theme reference: '${text.substring(1)}'") else null
  }

  private fun validateExplicitValue(text: String): Pair<EditingErrorCategory, String>? {
    if (definition?.values?.contains(text) == true) return null
    if (type == NlPropertyType.ENUM && definition?.formats?.contains(AttributeFormat.INTEGER) == true) {
      if (NlPropertyType.INTEGER.validateLiteral(text) == null) return null
    }
    val message = type.validateLiteral(text) ?: return null
    return Pair(EditingErrorCategory.ERROR, message)
  }

  protected fun lintValidation(value: String?): Pair<EditingErrorCategory, String>? {
    if (value != rawValue) {
      // Only show lint errors when the value is equal to the saved value.
      // Otherwise, if there is a lint error, it will be shown after the user corrected the problem.
      return null
    }
    val component = firstComponent ?: return null
    val issue = nlModel?.lintAnnotationsModel?.findIssue(component, namespace, name) ?: return null
    return when (issue.level) {
      HighlightDisplayLevel.ERROR -> Pair(EditingErrorCategory.ERROR, issue.message)
      else -> Pair(EditingErrorCategory.WARNING, issue.message)
    }
  }

  override val browseButton: ActionIconButton? = createBrowseButton()

  override val colorButton: ActionIconButton? = createColorButton()

  // region Implementation of browseButton

  private fun createBrowseButton(): ActionIconButton {
    if (name == ATTR_ID || type == NlPropertyType.DESTINATION || type.resourceTypes.isEmpty()) {
      return EmptyBrowseActionIconButton
    }
    return BrowseActionIconButton()
  }

  private inner class BrowseActionIconButton : ActionIconButton {
    override val actionButtonFocusable
      get() = true

    override val actionIcon: Icon
      get() = if (isReferenceValue(rawValue)) StudioIcons.Common.PROPERTY_BOUND else StudioIcons.Common.PROPERTY_UNBOUND

    override val action: AnAction
      get() = OpenResourceManagerAction
  }

  // endregion

  // region Implementation of colorButton

  private fun createColorButton(): ActionIconButton? {
    if (!type.resourceTypes.contains(ResourceType.COLOR) && !type.resourceTypes.contains(ResourceType.DRAWABLE)) {
      return null
    }
    return ColorActionIconButton()
  }

  private inner class ColorActionIconButton : ActionIconButton {
    override val actionButtonFocusable
      get() = true

    override val actionIcon: Icon
      get() = model.getPropertyColorIcon(this@NlPropertyItem) ?: getActionIconFromUnfinishedValue(rawValue ?: defaultValue)

    private fun getActionIconFromUnfinishedValue(value: String?): Icon =
      if (isColor(value)) StudioIcons.LayoutEditor.Extras.PIPETTE else StudioIcons.LayoutEditor.Properties.IMAGE_PICKER

    private fun isColor(value: String?): Boolean {
      val parsed = org.jetbrains.android.dom.resources.ResourceValue.parse(value, true, true, false)
      return when {
        parsed?.type == ResourceType.COLOR -> true
        parsed?.type == ResourceType.DRAWABLE -> false
        name == ATTR_BACKGROUND -> true
        type == NlPropertyType.DRAWABLE -> false
        type.resourceTypes.contains(ResourceType.COLOR) -> true
        type.resourceTypes.contains(ResourceType.DRAWABLE) -> false
        else -> true
      }
    }

    override val action: AnAction
      get() {
        val value = rawValue
        return if (isColor(value)) ColorSelectionAction else OpenResourceManagerAction
      }
  }

  // endregion
}
