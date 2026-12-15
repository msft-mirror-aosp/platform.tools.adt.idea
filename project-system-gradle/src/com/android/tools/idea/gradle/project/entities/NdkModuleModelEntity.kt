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
package com.android.tools.idea.gradle.project.entities

import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.android.tools.idea.projectsystem.gradle.getHolderModule
import com.intellij.openapi.module.Module
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityWithSymbolicId
import com.intellij.platform.workspace.storage.annotations.Parent
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity

data class NdkModuleModelEntityId(val moduleId: ModuleId) : SymbolicEntityId<NdkModuleModelEntity> {
  override val presentableName: String
    get() = "NdkModuleModelEntity for ${moduleId.presentableName}"
}

/**
 * Workspace Model entity storing [NdkModuleModel] on the holder [ModuleEntity] so it participates in phased sync storage updates and
 * persists across project reopens.
 */
interface NdkModuleModelEntity : WorkspaceEntityWithSymbolicId {
  override val symbolicId: NdkModuleModelEntityId
    get() = NdkModuleModelEntityId(module.symbolicId)

  @Parent val module: ModuleEntity
  val ndkModuleModel: NdkModuleModel
}

fun setNdkModuleModelFromDataNode(storage: MutableEntityStorage, module: Module, model: NdkModuleModel) {
  val moduleEntity = checkNotNull(storage.resolve(ModuleId(module.name))) { "Can't find module entity for ${module.name}" }
  val existing = moduleEntity.ndkModuleModel
  if (existing != null) {
    if (existing.ndkModuleModel != model) {
      // Modify in place so an existing entity keeps its original entitySource.
      storage.modifyNdkModuleModelEntity(existing) {
        ndkModuleModel = model
      }
    }
  } else {
    storage.modifyModuleEntity(moduleEntity) {
      this.ndkModuleModel =
        NdkModuleModelEntity(
          ndkModuleModel = model,
          entitySource = this@modifyModuleEntity.entitySource,
        )
    }
  }
}

fun removeNdkModuleModelFromStorage(storage: MutableEntityStorage, module: Module) {
  val moduleId = ModuleId(module.name)
  val entity = storage.resolve(moduleId)?.ndkModuleModel ?: storage.resolve(NdkModuleModelEntityId(moduleId))
  entity?.let { storage.removeEntity(it) }
}

val ModuleEntity.ndkModuleModel: NdkModuleModelEntity? by WorkspaceEntity.extension()

/**
 * Looks up the [NdkModuleModel] attached to [module]'s holder module in [this] [EntityStorage].
 *
 * Prefer this over [NdkModuleModel.get] when reading from an uncommitted storage builder during `DataService.importData` (e.g.,
 * `modelsProvider.actualStorageBuilder`).
 */
fun EntityStorage.getNdkModuleModel(module: Module): NdkModuleModel? {
  if (module.isDisposed) return null
  val holderModule = module.getHolderModule(this)
  if (holderModule.isDisposed) return null
  return (holderModule.findModuleEntity(this) ?: resolve(ModuleId(holderModule.name)))?.ndkModuleModel?.ndkModuleModel
}
