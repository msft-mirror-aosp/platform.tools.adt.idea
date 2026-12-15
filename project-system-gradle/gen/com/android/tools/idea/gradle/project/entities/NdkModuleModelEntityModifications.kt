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
@file:JvmName("NdkModuleModelEntityModifications")

package com.android.tools.idea.gradle.project.entities

import com.android.tools.idea.gradle.project.entities.impl.NdkModuleModelEntityImpl
import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.intellij.platform.workspace.jps.entities.ModuleEntityBuilder
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityType
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder

@GeneratedCodeApiVersion(3)
interface NdkModuleModelEntityBuilder : WorkspaceEntityBuilder<NdkModuleModelEntity> {
  override var entitySource: EntitySource
  var module: ModuleEntityBuilder
  var ndkModuleModel: NdkModuleModel
}

internal object NdkModuleModelEntityType : EntityType<NdkModuleModelEntity, NdkModuleModelEntityBuilder>() {
  override val entityImplClass: Class<*>
    get() = NdkModuleModelEntityImpl::class.java

  override val entityImplBuilderClass: Class<*>
    get() = NdkModuleModelEntityImpl.Builder::class.java

  operator fun invoke(
    ndkModuleModel: NdkModuleModel,
    entitySource: EntitySource,
    init: (NdkModuleModelEntityBuilder.() -> Unit)? = null,
  ): NdkModuleModelEntityBuilder {
    val builder = builder()
    builder.ndkModuleModel = ndkModuleModel
    builder.entitySource = entitySource
    init?.invoke(builder)
    return builder
  }
}

fun MutableEntityStorage.modifyNdkModuleModelEntity(
  entity: NdkModuleModelEntity,
  modification: NdkModuleModelEntityBuilder.() -> Unit,
): NdkModuleModelEntity = modifyEntity(NdkModuleModelEntityBuilder::class.java, entity, modification)

var ModuleEntityBuilder.ndkModuleModel: NdkModuleModelEntityBuilder? by WorkspaceEntity.extensionBuilder(NdkModuleModelEntity::class.java)

@JvmOverloads
@JvmName("createNdkModuleModelEntity")
fun NdkModuleModelEntity(
  ndkModuleModel: NdkModuleModel,
  entitySource: EntitySource,
  init: (NdkModuleModelEntityBuilder.() -> Unit)? = null,
): NdkModuleModelEntityBuilder = NdkModuleModelEntityType(ndkModuleModel, entitySource, init)
