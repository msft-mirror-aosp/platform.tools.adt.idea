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
package com.android.tools.idea.avdmanager

import com.android.sdklib.deviceprovisioner.AbstractAvdScanner
import com.android.sdklib.internal.avd.AvdInfo
import com.android.tools.idea.progress.StudioLoggerProgressIndicator
import com.android.tools.idea.sdk.IdeSdks
import com.android.tools.sdk.AndroidSdkData
import com.google.common.annotations.VisibleForTesting
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.serviceContainer.NonInjectable
import java.io.File
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

@Service(Service.Level.APP)
class AvdScannerService
@NonInjectable
@VisibleForTesting
internal constructor(
  coroutineScope: CoroutineScope,
  dispatcher: CoroutineDispatcher,
  initialSdkPath: () -> Path? = { IdeSdks.getInstance().androidSdkPath?.toPath() },
  getSystemImageFlow: (Path) -> Flow<*>? = ::defaultSystemImageFlow,
  private val scan: () -> List<AvdInfo> = { AvdManagerConnection.getDefaultAvdManagerConnection().getAvds(true) },
  rescanPeriod: Duration = 10.seconds,
) : AbstractAvdScanner(coroutineScope, rescanPeriod) {
  @Suppress("unused") // Used by IntelliJ service container.
  constructor(coroutineScope: CoroutineScope) : this(coroutineScope = coroutineScope, dispatcher = Dispatchers.IO)

  private val sdkPathFlow = MutableSharedFlow<Path>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  companion object {
    @JvmStatic
    val instance: AvdScannerService
      get() = service()

    private fun defaultSystemImageFlow(sdkPath: Path): Flow<*>? {
      val progress = StudioLoggerProgressIndicator(AvdScannerService::class.java)
      return AndroidSdkData.getSdkData(sdkPath)?.sdkHandler?.getSystemImageManager(progress)?.systemImageFlow
    }
  }

  init {
    coroutineScope.launch(dispatcher) {
      sdkPathFlow
        .onStart {
          // Setup listener for the current SDK, unless onSdkPathChanged already set a newer path.
          if (sdkPathFlow.replayCache.isEmpty()) {
            initialSdkPath()?.let { emit(it) }
          }
        }
        .collectLatest { sdkPath ->
          try {
            val systemImageFlow = getSystemImageFlow(sdkPath)
            if (systemImageFlow != null) {
              systemImageFlow.drop(1).collect {
                thisLogger().debug("SDK system images changed, rescanning AVDs")
                rescanAsync()
              }
            } else {
              thisLogger().warn("Could not get SdkData for $sdkPath, AVD scanner won't receive SDK updates")
            }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            logError("Failed to observe SDK system images at $sdkPath", e)
          }
        }
    }
  }

  fun onSdkPathChanged(newSdkPath: Path) {
    sdkPathFlow.tryEmit(newSdkPath)
    rescanAsync()
  }

  override fun scanAvds(): List<AvdInfo> = scan()

  override fun logError(message: String, exception: Throwable) {
    thisLogger().error(message, exception)
  }
}

class AvdScannerSdkEventListener : IdeSdks.AndroidSdkEventListener {
  override fun afterSdkPathChange(sdkPath: File, project: Project) {
    AvdScannerService.instance.onSdkPathChanged(sdkPath.toPath())
  }
}
