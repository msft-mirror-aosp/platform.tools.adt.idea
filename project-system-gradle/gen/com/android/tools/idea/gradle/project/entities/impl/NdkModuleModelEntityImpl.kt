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
@file:OptIn(EntityStorageInstrumentationApi::class)

package com.android.tools.idea.gradle.project.entities.impl

import com.android.tools.idea.gradle.project.entities.NdkModuleModelEntity
import com.android.tools.idea.gradle.project.entities.NdkModuleModelEntityBuilder
import com.android.tools.idea.gradle.project.entities.NdkModuleModelEntityId
import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntityBuilder
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.GeneratedCodeImplVersion
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.impl.EntityLink
import com.intellij.platform.workspace.storage.impl.ModifiableWorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.SoftLinkable
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityData
import com.intellij.platform.workspace.storage.impl.indices.WorkspaceMutableIndex
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.instrumentation.instrumentation
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class NdkModuleModelEntityImpl(private val dataSource: NdkModuleModelEntityData) :
  NdkModuleModelEntity, WorkspaceEntityBase(dataSource) {
  private companion object {
    internal val MODULE_CONNECTION_ID: ConnectionId =
      ConnectionId.create(ModuleEntity::class.java, NdkModuleModelEntity::class.java, ConnectionId.ConnectionType.ONE_TO_ONE, false)
    private val connections = listOf<ConnectionId>(MODULE_CONNECTION_ID)
  }

  override val symbolicId: NdkModuleModelEntityId = NdkModuleModelEntityId(dataSource.moduleSymbolicId_Synthetic)

  override val module: ModuleEntity
    get() =
      snapshot.instrumentation.getParent(MODULE_CONNECTION_ID, this) as? ModuleEntity
        ?: error("Parent module not found for NdkModuleModelEntity")

  override val ndkModuleModel: NdkModuleModel
    get() {
      readField("ndkModuleModel")
      return dataSource.ndkModuleModel
    }

  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  override fun connectionIdList(): List<ConnectionId> {
    return connections
  }

  internal class Builder(result: NdkModuleModelEntityData?) :
    ModifiableWorkspaceEntityBase<NdkModuleModelEntity, NdkModuleModelEntityData>(result), NdkModuleModelEntityBuilder {
    internal constructor() : this(NdkModuleModelEntityData())

    override fun checkInitialization() {
      val _diff = diff
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (_diff != null) {
        if (_diff.instrumentation.getParentBuilder(MODULE_CONNECTION_ID, this) == null) {
          error("Field NdkModuleModelEntity#module should be initialized")
        }
      } else {
        if (this.entityLinks[EntityLink(false, MODULE_CONNECTION_ID)] == null) {
          error("Field NdkModuleModelEntity#module should be initialized")
        }
      }
      if (!getEntityData().isNdkModuleModelInitialized()) {
        error("Field NdkModuleModelEntity#ndkModuleModel should be initialized")
      }
      if (!getEntityData().isModuleSymbolicId_SyntheticInitialized()) {
        error("Field NdkModuleModelEntity#module should be initialized")
      }
    }

    override fun connectionIdList(): List<ConnectionId> {
      return connections
    }

    // Relabeling code, move information from dataSource to this builder
    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as NdkModuleModelEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.ndkModuleModel != dataSource.ndkModuleModel) this.ndkModuleModel = dataSource.ndkModuleModel
      updateChildToParentReferences(parents)
    }

    override var entitySource: EntitySource
      get() = getEntityData().entitySource
      set(value) {
        checkModificationAllowed()
        getEntityData(true).entitySource = value
        changedProperty.add("entitySource")
      }

    override var module: ModuleEntityBuilder
      get() = getParent(MODULE_CONNECTION_ID) as? ModuleEntityBuilder ?: error("module is null for NdkModuleModelEntity")
      set(value) {
        changeParent(value, MODULE_CONNECTION_ID)
        changedProperty.add("module")
        updateSymbolicId(value, MODULE_CONNECTION_ID)
      }

    override var ndkModuleModel: NdkModuleModel
      get() = getEntityData().ndkModuleModel
      set(value) {
        checkModificationAllowed()
        getEntityData(true).ndkModuleModel = value
        changedProperty.add("ndkModuleModel")
      }

    override fun getEntityClass(): Class<NdkModuleModelEntity> = NdkModuleModelEntity::class.java

    override fun updateSymbolicId(parent: WorkspaceEntityBuilder<*>, connectionId: ConnectionId) {
      if (connectionId == MODULE_CONNECTION_ID) {
        parent as ModuleEntityBuilder
        getEntityData(true).moduleSymbolicId_Synthetic = ModuleId(parent.name)
        changedProperty.add("moduleSymbolicId_Synthetic")
      }
    }
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class NdkModuleModelEntityData : WorkspaceEntityData<NdkModuleModelEntity>(), SoftLinkable {
  lateinit var ndkModuleModel: NdkModuleModel
  lateinit var moduleSymbolicId_Synthetic: ModuleId

  internal fun isNdkModuleModelInitialized(): Boolean = ::ndkModuleModel.isInitialized

  internal fun isModuleSymbolicId_SyntheticInitialized(): Boolean = ::moduleSymbolicId_Synthetic.isInitialized

  override fun getLinks(): Set<SymbolicEntityId<*>> {
    val result = HashSet<SymbolicEntityId<*>>()
    result.add(moduleSymbolicId_Synthetic)
    return result
  }

  override fun index(index: WorkspaceMutableIndex<SymbolicEntityId<*>>) {
    index.index(this, moduleSymbolicId_Synthetic)
  }

  override fun updateLinksIndex(prev: Set<SymbolicEntityId<*>>, index: WorkspaceMutableIndex<SymbolicEntityId<*>>) {
    val mutablePreviousSet = HashSet(prev)
    val removedItem_moduleSymbolicId_Synthetic = mutablePreviousSet.remove(moduleSymbolicId_Synthetic)
    if (!removedItem_moduleSymbolicId_Synthetic) {
      index.index(this, moduleSymbolicId_Synthetic)
    }
    for (removed in mutablePreviousSet) {
      index.remove(this, removed)
    }
  }

  override fun updateLink(oldLink: SymbolicEntityId<*>, newLink: SymbolicEntityId<*>): Boolean {
    var changed = false
    val moduleSymbolicId_Synthetic_data =
      if (moduleSymbolicId_Synthetic == oldLink) {
        changed = true
        newLink as ModuleId
      } else {
        null
      }
    if (moduleSymbolicId_Synthetic_data != null) {
      moduleSymbolicId_Synthetic = moduleSymbolicId_Synthetic_data
    }
    return changed
  }

  override fun newInstance(): NdkModuleModelEntity = NdkModuleModelEntityImpl(this)

  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<NdkModuleModelEntity, *> = NdkModuleModelEntityImpl.Builder(null)

  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.android.tools.idea.gradle.project.entities.NdkModuleModelEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return NdkModuleModelEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return NdkModuleModelEntity(ndkModuleModel, entitySource) {
      parents.filterIsInstance<ModuleEntityBuilder>().singleOrNull()?.let { this.module = it }
    }
  }

  override fun getRequiredParents(): List<Class<out WorkspaceEntity>> {
    val res = mutableListOf<Class<out WorkspaceEntity>>()
    res.add(ModuleEntity::class.java)
    return res
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as NdkModuleModelEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.ndkModuleModel != other.ndkModuleModel) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as NdkModuleModelEntityData
    if (this.ndkModuleModel != other.ndkModuleModel) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + ndkModuleModel.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + ndkModuleModel.hashCode()
    return result
  }
}
