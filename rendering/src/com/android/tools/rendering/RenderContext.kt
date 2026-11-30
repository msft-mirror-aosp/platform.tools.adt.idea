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
package com.android.tools.rendering

import com.android.resources.ResourceFolderType
import com.android.sdklib.AndroidVersion
import com.android.tools.configurations.Configuration
import com.android.tools.module.AndroidModuleInfo
import com.android.tools.rendering.api.RenderModelModule
import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.CheckedDisposable
import com.intellij.openapi.util.Disposer
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.util.IncorrectOperationException
import java.util.concurrent.CancellationException

/** Information required for rendering. Currently, this is [RenderModelModule] and [Configuration]. */
class RenderContext(val module: RenderModelModule, val configuration: Configuration) {
  val minSdkVersion: AndroidVersion by lazy { resolveSdkVersion { it.minSdkVersion } }
  val targetSdkVersion: AndroidVersion by lazy { resolveSdkVersion { it.targetSdkVersion } }
  /** Specifies the type of the resource if rendering is for resource file or null if it not for a resource file. */
  var folderType: ResourceFolderType? = null

  private fun resolveSdkVersion(getter: (AndroidModuleInfo) -> AndroidVersion): AndroidVersion {
    if (module.isDisposed) {
      return AndroidVersion.DEFAULT
    }
    var moduleInfo: AndroidModuleInfo? = null
    return try {
      moduleInfo = module.info ?: return AndroidVersion.DEFAULT
      if (isDisposed(moduleInfo)) {
        return AndroidVersion.DEFAULT
      }
      getter(moduleInfo)
    } catch (_: AlreadyDisposedException) {
      AndroidVersion.DEFAULT
    } catch (e: RuntimeException) {
      if (e is CancellationException || e is ProcessCanceledException) {
        throw e
      }
      if ((e is IllegalStateException || e is IncorrectOperationException) && isDisposed(moduleInfo)) {
        AndroidVersion.DEFAULT
      } else {
        throw e
      }
    } catch (e: AssertionError) {
      if (isDisposed(moduleInfo)) {
        AndroidVersion.DEFAULT
      } else {
        throw e
      }
    }
  }

  private fun isDisposed(moduleInfo: AndroidModuleInfo?): Boolean =
    module.isDisposed ||
      (moduleInfo as? CheckedDisposable)?.isDisposed == true ||
      (moduleInfo as? Disposable)?.let(Disposer::isDisposed) == true
}
